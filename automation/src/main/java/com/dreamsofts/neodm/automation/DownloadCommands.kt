package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.PostDownloadFileOps
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.engine.PublishedFileOps
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import java.net.URLConnection
import javax.crypto.BadPaddingException
import javax.crypto.IllegalBlockSizeException
import kotlinx.coroutines.flow.Flow

/**
 * The single write path for UI (Phase 3, contracts §8.2, T006): every
 * download mutation the UI performs goes through here. No UI file may
 * import the engine or Room write paths directly (architecture test).
 * Reads come from the engine (live summaries) or the repository
 * (stored rows); writes go through the engine + repository.
 *
 * No settings access (contracts §8.3): no command reads or writes a
 * setting — the engine reads its own settings internally, and the
 * command layer never sees them. The architecture test greps for it.
 *
 * `startQueue`/`stopQueue` have no engine method by design (contracts
 * §8.2): they are implemented here via queue promotion control — the
 * repository's promotion snapshot plus the engine's pause/resume of
 * the queue's items. `startQueue` resumes each QUEUED row in
 * promotion order; the engine routes a QUEUED resume through
 * promotion, so the queue cap is enforced per call and rows beyond
 * the cap stay QUEUED until a slot frees. `stopQueue` pauses the
 * queue's active rows (RUNNING / RETRY_WAIT / WAITING_NETWORK — the
 * statuses `pause()` acts on); a PROBING row cannot be paused by the
 * engine and a parked WAITING_LIMIT row is already not transferring.
 * Neither is a latched stop: a later enqueue or completion may
 * promote a QUEUED row again. A persistent stopped flag is a spec
 * gap, not something this layer invents.
 */
interface DownloadCommands {
    /** Live summaries (rate, status, queue, category) — the Downloads tab's list. */
    fun list(): Flow<List<DownloadSummary>>

    /**
     * Stored rows for a branch (the Downloads list) — a Room query
     * flow, never an in-memory list (gate fix 2026-11-28: the list
     * ViewModel read this straight from the repository, which the
     * architecture test forbids in UI — the read belongs here, next
     * to the writes). A null [statuses] is all rows.
     */
    fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        /** Spec 025 UX-13: reverse the sort's default order. */
        reversed: Boolean = false,
    ): Flow<List<DownloadEntity>>

    /** Probes a URL without creating a row (the add sheet's probe card). */
    suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride? = null,
        ftpCredentialRef: CredentialRef? = null,
    ): ProbeResult

    /** Enqueues a download; returns the row id. */
    suspend fun add(request: EnqueueRequest): Long

    suspend fun pause(id: Long)
    suspend fun resume(id: Long)

    /**
     * Removes a download: pauses it first when running, cancels it
     * (deletes the `.part` + pending entry), then deletes the row.
     * The published file is deleted only when [deleteFiles] is true
     * (contracts §8.4, FR-3.8-06); the default keeps files. An
     * unknown id is a no-op. The published-file deletion runs through
     * the injected deleter (a MediaStore delete needs a
     * ContentResolver, which this module does not own); null means
     * "no published-file deletion available" and `deleteFiles = true`
     * then deletes only the row + `.part`.
     */
    suspend fun remove(id: Long, deleteFiles: Boolean = false)

    /** Starts a queue: promotes its QUEUED rows up to the queue cap. */
    suspend fun startQueue(queueId: Long?)

    /** Stops a queue: pauses its active rows. */
    suspend fun stopQueue(queueId: Long?)

    /**
     * Spec 025 UX-15: the per-download scheduler — the row menu's
     * "Schedule…" dialog reads/writes one row per download (the
     * runner evaluates it against the clock + network). A disabled
     * row is kept (not deleted) so the user's window survives a
     * toggle; [clearSchedule] removes it entirely. [observeSchedules]
     * feeds the list's "Scheduled" indicator.
     */
    fun observeSchedules(): Flow<List<DownloadScheduleEntity>>
    suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity?
    suspend fun setSchedule(entity: DownloadScheduleEntity)
    suspend fun clearSchedule(downloadId: Long)

    /**
     * Spec 025 UX-16: decrypts a finished download's published file
     * (AES/CBC, base64 key + IV from the dialog) into
     * `<name>.decrypted` in the same folder. The original is kept.
     */
    suspend fun decryptFile(id: Long, keyB64: String, ivB64: String): FileOpResult

    /**
     * Spec 025 UX-16: merges a finished download's split files
     * (`<base>.001`, `.002`, …) into `<base>` in the same folder.
     * Without [force] the run must be contiguous from 001 (a gap
     * returns [FileOpResult.IncompleteParts]); [force] merges
     * everything that exists and warns about the missing numbers.
     * The parts are kept.
     */
    suspend fun mergeSplitFiles(id: Long, force: Boolean = false): FileOpResult

    /**
     * Spec 025 UX-13: removes every terminal row (COMPLETED /
     * FAILED / CANCELLED / ERROR) from the list. Files are kept
     * (the row is removed, not the download — `remove(id, true)` is
     * the file-deleting path).
     */
    suspend fun removeFinished()

    /**
     * Spec 025 UX-13: deletes orphaned `.part` files (no row
     * references them) and returns how many were removed.
     */
    suspend fun removeLeftoverParts(): Int

    /**
     * Spec 025 UX-13: swaps two rows' priorities (the move up /
     * down in the list). The caller passes the row and its neighbour
     * in the current MANUAL order; the promotion query orders by
     * priority, so the swap is the reorder. Unknown ids are a no-op.
     */
    suspend fun swapPriority(a: Long, b: Long)

    /** Spec 025 UX-14: starts a download now, bypassing the queue cap. */
    suspend fun forceStart(id: Long)

    /**
     * Spec 025 UX-14: re-verifies a finished download's published
     * file — the bytes are re-read and the size is compared to the
     * row's `totalBytes`, and when the row carries an `expectedHash`
     * the hash is recomputed and compared too. A mismatch is a
     * [FileOpResult.Failed] with the reason (the file is corrupt or
     * changed); a match is [FileOpResult.Done]. Non-finished rows
     * cannot be rechecked.
     */
    suspend fun recheck(id: Long): FileOpResult

    /**
     * Spec 025 UX-14: renames a finished download's published file
     * (the MediaStore DISPLAY_NAME) and the row's file name. The
     * name must be a plain file name (no `/`); an empty name fails.
     */
    suspend fun renameFile(id: Long, newName: String): FileOpResult

    /**
     * Spec 025 UX-14: copies a finished download's published file
     * into the same folder under a collision-resolved name. The row
     * keeps pointing at the original — the copy is a new file, not
     * a new download.
     */
    suspend fun copyFile(id: Long): FileOpResult

    /**
     * Spec 025 UX-14: moves a finished download's published file
     * into [destinationFolder] (a MediaStore relative path, e.g.
     * `Download/Video/`) and re-points the row at the new file.
     * The original is deleted after the copy.
     */
    suspend fun moveFile(id: Long, destinationFolder: String): FileOpResult

    /**
     * Spec 025 UX-18: the export rows for [ids] — (file name, URL)
     * pairs, in the given order. The VM builds the `name|url` text
     * (1DM's export format) from these. Unknown ids are skipped.
     */
    suspend fun exportLinks(ids: List<Long>): List<Pair<String, String>>

    /**
     * Spec 025 §26 (`fileMissing`): scans the finished rows'
     * published files and flags the ones deleted outside the app.
     * Only COMPLETED rows with a `publishedUri` are checked (a row
     * still downloading has no published file yet). Returns how many
     * rows were newly flagged missing. A flagged row whose file is
     * back is recovered (the flag clears). Without published-file
     * access (`publishedFileOps` null) this is a no-op returning 0 —
     * it never guesses from a failed lookup. The decision of which
     * rows flip lives in [FileMissingScanner] (pure, unit-tested).
     */
    suspend fun scanMissingFiles(): Int

    /**
     * Spec 025 §10: the expired-link refresh's confirm — replaces
     * the URL on the SAME row (old folder + filename kept, the new
     * URL + a fresh probe) and resumes it. Returns false when the
     * row is gone. The engine re-probes the new URL and validates
     * name + size + ETag against the stored row (match → resume at
     * the same offset, mismatch → restart with
     * `REFRESHED_FILE_CHANGED`).
     *
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): [swPrepared]
     * is the service-worker drain for a worker-served refreshed
     * link — the engine holds it and the resumed worker drains it
     * instead of fetching over HTTP. Null = a plain HTTP refresh.
     */
    suspend fun replaceUrlAndResume(
        id: Long,
        newUrl: String,
        fileName: String,
        folder: String?,
        swPrepared: SwPreparedDrain? = null,
    ): Boolean

    /**
     * Spec 025 Batch G1 (§10): the stored row for the manual refresh
     * (the referer tab opens with the row's DownloadInfo attached).
     * Null when the row is gone — the refresh has nothing to open.
     */
    suspend fun get(id: Long): DownloadEntity?
}

/** The outcome of a post-download file op (spec 025 UX-16) — the UI shows the reason, never a stack trace. */
sealed interface FileOpResult {
    /** The op wrote a new published file ([warning] = a force-merge gap note, else null). */
    data class Done(val fileName: String, val uri: String, val warning: String? = null) : FileOpResult
    /** No row, or the row has no published file (nothing to operate on). */
    data object NotFound : FileOpResult
    /** No MediaStore access in this build (the ops seam is null). */
    data object Unavailable : FileOpResult
    /** No split parts were found for this file. */
    data object NoSplitParts : FileOpResult
    /** Parts exist but the run is not contiguous — merge with force, or fetch the [missing] parts first. */
    data class IncompleteParts(val missing: List<Int>) : FileOpResult
    /** The op failed — human-readable reason (bad key, corrupt file, IO error). */
    data class Failed(val reason: String) : FileOpResult
}

class DefaultDownloadCommands(
    private val engine: DownloadEngine,
    private val repository: DownloadRepository,
    /** Deletes a published file by MediaStore URI (injected by :app). Null = unavailable. */
    private val deletePublishedFile: (suspend (String) -> Unit)? = null,
    /** The MediaStore file ops (injected by :app via EngineModule). Null = unavailable. */
    private val publishedFileOps: PublishedFileOps? = null,
    /** Renames a published file by MediaStore URI (injected by :app). Null = unavailable. */
    private val renamePublishedFile: ((String, String) -> Boolean)? = null,
    /**
     * Spec 025 §9.1 (re-audit R-5, 2026-12-03): the credential store
     * behind the row's session-cookie alias. Every browser download
     * mints a fresh `browser-cookie-<uuid>` alias at enqueue (one
     * alias per row — see [remove]), so the alias is deleted with the
     * row. Null = no store wired (tests); the row is still deleted.
     */
    private val credentialStore: CredentialStore? = null,
) : DownloadCommands {

    override fun list(): Flow<List<DownloadSummary>> = engine.observeAll()

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        reversed: Boolean,
    ): Flow<List<DownloadEntity>> = repository.observeBranch(statuses, sort, groupByQueue, reversed)

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult = engine.probe(url, proxyOverride, ftpCredentialRef)

    override suspend fun add(request: EnqueueRequest): Long = engine.enqueue(request)

    override suspend fun pause(id: Long) {
        engine.pause(id)
    }

    override suspend fun resume(id: Long) {
        engine.resume(id)
    }

    override suspend fun remove(id: Long, deleteFiles: Boolean) {
        val row: DownloadEntity = repository.get(id) ?: return
        // Contracts §8.4: pause first (a no-op when not running), so
        // no worker writes to the `.part` while it is being removed.
        engine.pause(id)
        engine.cancel(id)
        repository.delete(id)
        // Spec 025 §9.1 (re-audit R-5, 2026-12-03): the row's
        // session-cookie alias dies with the row — otherwise every
        // browser download leaks one Keystore entry forever. The
        // alias is per-row (one `browser-cookie-<uuid>` minted per
        // enqueue, one row per enqueue — EngineImpl enqueue /
        // enqueuePlaylist; no path copies an alias onto another row),
        // so no other row can still need it. Best-effort: a store
        // failure never fails the remove. The row's FTP / proxy refs
        // are NOT removed here — those are user-owned shared
        // credentials, not per-row aliases.
        row.cookieRef?.takeIf { it.isNotBlank() }?.let { alias ->
            runCatching { credentialStore?.remove(CredentialRef(alias)) }
        }
        if (deleteFiles) {
            row.publishedUri?.let { uri ->
                runCatching { deletePublishedFile?.invoke(uri) }
            }
        }
    }

    override suspend fun startQueue(queueId: Long?) {
        // One consistent snapshot: the QUEUED rows in promotion order.
        // Each resume re-checks the row and routes a QUEUED row through
        // promotion, so the cap is enforced per call — the first
        // (cap − running) resumes start workers, the rest stay QUEUED.
        val snapshot = repository.getPromotionSnapshot(queueId)
        for (row in snapshot.queued) {
            engine.resume(row.id)
        }
    }

    override suspend fun stopQueue(queueId: Long?) {
        // The active statuses pause() acts on (see the KDoc above for
        // the PROBING / WAITING_LIMIT / REFRESHING_LINK edges).
        val active = repository.getByQueueAndStatuses(
            queueId,
            listOf(
                DownloadStatus.RUNNING,
                DownloadStatus.RETRY_WAIT,
                DownloadStatus.WAITING_NETWORK,
            ),
        )
        for (row in active) {
            engine.pause(row.id)
        }
    }

    override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> =
        repository.observeSchedules()

    override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
        repository.getSchedule(downloadId)

    override suspend fun setSchedule(entity: DownloadScheduleEntity) {
        repository.upsertSchedule(entity.copy(updatedAt = System.currentTimeMillis()))
    }

    override suspend fun clearSchedule(downloadId: Long) {
        repository.deleteSchedule(downloadId)
    }

    override suspend fun decryptFile(id: Long, keyB64: String, ivB64: String): FileOpResult {
        val ops = publishedFileOps ?: return FileOpResult.Unavailable
        val row = repository.get(id) ?: return FileOpResult.NotFound
        val uri = row.publishedUri ?: return FileOpResult.NotFound
        val key = PostDownloadFileOps.decodeAesKeyOrIv(keyB64, isKey = true)
            ?: return FileOpResult.Failed("Invalid key — enter the base64 AES key (16, 24 or 32 bytes)")
        val iv = PostDownloadFileOps.decodeAesKeyOrIv(ivB64, isKey = false)
            ?: return FileOpResult.Failed("Invalid IV — enter the base64 IV (16 bytes)")
        val info = ops.queryPublished(uri) ?: return FileOpResult.NotFound
        val outName = ops.resolveCollision("${info.displayName}.decrypted", info.relativePath)
        val input = ops.openInput(uri) ?: return FileOpResult.Failed("Could not open the file")
        return try {
            val outUri = ops.insertStream(info.relativePath, outName, "application/octet-stream") { out ->
                PostDownloadFileOps.decryptAesCbc(input, out, key, iv)
            } ?: return FileOpResult.Failed("Could not save the decrypted file")
            FileOpResult.Done(outName, outUri)
        } catch (e: Exception) {
            when (e) {
                is BadPaddingException, is IllegalBlockSizeException ->
                    FileOpResult.Failed("Decryption failed — the key or IV is wrong, or the file is corrupt")
                else -> FileOpResult.Failed("Could not decrypt the file")
            }
        } finally {
            runCatching { input.close() }
        }
    }

    override suspend fun mergeSplitFiles(id: Long, force: Boolean): FileOpResult {
        val ops = publishedFileOps ?: return FileOpResult.Unavailable
        val row = repository.get(id) ?: return FileOpResult.NotFound
        val uri = row.publishedUri ?: return FileOpResult.NotFound
        val info = ops.queryPublished(uri) ?: return FileOpResult.NotFound
        val base = PostDownloadFileOps.splitBaseName(info.displayName)
        val siblings = ops.listPublished(info.relativePath)
        val names = siblings.map { it.displayName }
        val missing = PostDownloadFileOps.missingSplitParts(base, names)
        val parts = if (force) {
            PostDownloadFileOps.findAllSplitParts(base, names)
        } else {
            PostDownloadFileOps.findSplitParts(base, names)
        }
        if (parts.isEmpty()) return FileOpResult.NoSplitParts
        if (!force && missing.isNotEmpty()) return FileOpResult.IncompleteParts(missing)
        if (!force && parts.size < 2) return FileOpResult.NoSplitParts
        val byName = siblings.associateBy { it.displayName }
        val inputs = parts.mapNotNull { name -> byName[name]?.let { ops.openInput(it.uri) } }
        if (inputs.size != parts.size) {
            inputs.forEach { runCatching { it.close() } }
            return FileOpResult.Failed("Could not open all split parts")
        }
        val outName = ops.resolveCollision(base, info.relativePath)
        val warning = if (force && missing.isNotEmpty()) {
            "Merged without part ${missing.joinToString(", ")}"
        } else {
            null
        }
        return try {
            val mime = URLConnection.guessContentTypeFromName(base) ?: "application/octet-stream"
            val outUri = ops.insertStream(info.relativePath, outName, mime) { out ->
                PostDownloadFileOps.mergeStreams(inputs, out)
            } ?: return FileOpResult.Failed("Could not save the merged file")
            FileOpResult.Done(outName, outUri, warning)
        } catch (_: Exception) {
            FileOpResult.Failed("Could not merge the split files")
        } finally {
            inputs.forEach { runCatching { it.close() } }
        }
    }

    override suspend fun removeFinished() {
        val terminal = repository.getByStatuses(
            listOf(
                DownloadStatus.COMPLETED,
                DownloadStatus.FAILED,
                DownloadStatus.CANCELLED,
                DownloadStatus.ERROR,
            ),
        )
        for (row in terminal) {
            remove(row.id, deleteFiles = false)
        }
    }

    override suspend fun removeLeftoverParts(): Int = engine.removeLeftoverParts()

    override suspend fun swapPriority(a: Long, b: Long) {
        if (a == b) return
        val rowA = repository.get(a) ?: return
        val rowB = repository.get(b) ?: return
        val now = System.currentTimeMillis()
        repository.setPriority(a, rowB.priority, now)
        repository.setPriority(b, rowA.priority, now)
    }

    override suspend fun forceStart(id: Long) {
        engine.forceStart(id)
    }

    override suspend fun recheck(id: Long): FileOpResult {
        val ops = publishedFileOps ?: return FileOpResult.Unavailable
        val row = repository.get(id) ?: return FileOpResult.NotFound
        if (row.status != DownloadStatus.COMPLETED) {
            return FileOpResult.Failed("Only a finished download can be rechecked")
        }
        val uri = row.publishedUri ?: return FileOpResult.NotFound
        val input = ops.openInput(uri) ?: return FileOpResult.NotFound
        // One pass: count the bytes and hash them (the stored hash
        // is MD5 / SHA-1 / SHA-256 by length — DownloadValidation
        // names the algorithm; an unknown format skips the hash
        // check and the size check still applies).
        val algorithm = row.expectedHash?.let { com.dreamsofts.neodm.data.DownloadValidation.algorithmFor(it) }
        val digest = algorithm?.let { runCatching { java.security.MessageDigest.getInstance(it) }.getOrNull() }
        var bytes = 0L
        val buffer = ByteArray(64 * 1024)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest?.update(buffer, 0, read)
                bytes += read
            }
        } catch (_: Exception) {
            return FileOpResult.Failed("Could not read the file")
        } finally {
            runCatching { input.close() }
        }
        if (row.totalBytes != null && bytes != row.totalBytes) {
            return FileOpResult.Failed(
                "Size mismatch — expected ${row.totalBytes} bytes, found $bytes",
            )
        }
        val expected = row.expectedHash
        if (expected != null && digest != null) {
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected.lowercase()) {
                return FileOpResult.Failed("Hash mismatch — the file is corrupt or changed")
            }
        }
        return FileOpResult.Done(row.fileName, uri)
    }

    override suspend fun renameFile(id: Long, newName: String): FileOpResult {
        val row = repository.get(id) ?: return FileOpResult.NotFound
        if (row.status != DownloadStatus.COMPLETED) {
            return FileOpResult.Failed("Only a finished download can be renamed")
        }
        val uri = row.publishedUri ?: return FileOpResult.NotFound
        val rename = renamePublishedFile ?: return FileOpResult.Unavailable
        val clean = newName.trim()
        if (clean.isEmpty() || clean.contains('/')) {
            return FileOpResult.Failed("Invalid name — enter a plain file name")
        }
        if (clean == row.fileName) return FileOpResult.Done(clean, uri)
        if (!runCatching { rename(uri, clean) }.getOrDefault(false)) {
            return FileOpResult.Failed("Could not rename the file")
        }
        repository.update(row.copy(fileName = clean, updatedAt = System.currentTimeMillis()))
        return FileOpResult.Done(clean, uri)
    }

    override suspend fun copyFile(id: Long): FileOpResult {
        val ops = publishedFileOps ?: return FileOpResult.Unavailable
        val row = repository.get(id) ?: return FileOpResult.NotFound
        if (row.status != DownloadStatus.COMPLETED) {
            return FileOpResult.Failed("Only a finished download can be copied")
        }
        val uri = row.publishedUri ?: return FileOpResult.NotFound
        val info = ops.queryPublished(uri) ?: return FileOpResult.NotFound
        val outName = ops.resolveCollision(info.displayName, info.relativePath)
        val input = ops.openInput(uri) ?: return FileOpResult.Failed("Could not open the file")
        return try {
            val mime = URLConnection.guessContentTypeFromName(info.displayName) ?: "application/octet-stream"
            val outUri = ops.insertStream(info.relativePath, outName, mime) { out ->
                input.copyTo(out)
            } ?: return FileOpResult.Failed("Could not save the copy")
            FileOpResult.Done(outName, outUri)
        } catch (_: Exception) {
            FileOpResult.Failed("Could not copy the file")
        } finally {
            runCatching { input.close() }
        }
    }

    override suspend fun moveFile(id: Long, destinationFolder: String): FileOpResult {
        val ops = publishedFileOps ?: return FileOpResult.Unavailable
        val row = repository.get(id) ?: return FileOpResult.NotFound
        if (row.status != DownloadStatus.COMPLETED) {
            return FileOpResult.Failed("Only a finished download can be moved")
        }
        val uri = row.publishedUri ?: return FileOpResult.NotFound
        val info = ops.queryPublished(uri) ?: return FileOpResult.NotFound
        val folder = destinationFolder.trim()
        if (folder.isEmpty()) return FileOpResult.Failed("Pick a destination folder")
        if (folder == info.relativePath) return FileOpResult.Done(info.displayName, uri)
        val outName = ops.resolveCollision(info.displayName, folder)
        val input = ops.openInput(uri) ?: return FileOpResult.Failed("Could not open the file")
        return try {
            val mime = URLConnection.guessContentTypeFromName(info.displayName) ?: "application/octet-stream"
            val outUri = ops.insertStream(folder, outName, mime) { out ->
                input.copyTo(out)
            } ?: return FileOpResult.Failed("Could not save the file in the destination folder")
            runCatching { deletePublishedFile?.invoke(uri) }
            repository.update(
                row.copy(
                    publishedUri = outUri,
                    destination = folder,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            FileOpResult.Done(outName, outUri)
        } catch (_: Exception) {
            FileOpResult.Failed("Could not move the file")
        } finally {
            runCatching { input.close() }
        }
    }

    override suspend fun exportLinks(ids: List<Long>): List<Pair<String, String>> =
        ids.mapNotNull { id ->
            repository.get(id)?.let { row -> row.fileName to row.url }
        }

    override suspend fun scanMissingFiles(): Int {
        val ops = publishedFileOps ?: return 0
        val rows = repository.getByStatuses(listOf(DownloadStatus.COMPLETED))
        val now = System.currentTimeMillis()
        val result = FileMissingScanner.scan(rows) { uri -> ops.queryPublished(uri) != null }
        for (id in result.missingIds) {
            repository.get(id)?.let { row ->
                repository.update(row.copy(fileMissing = true, updatedAt = now))
            }
        }
        for (id in result.recoveredIds) {
            repository.get(id)?.let { row ->
                repository.update(row.copy(fileMissing = false, updatedAt = now))
            }
        }
        return result.missingIds.size
    }

    override suspend fun replaceUrlAndResume(
        id: Long,
        newUrl: String,
        fileName: String,
        folder: String?,
        swPrepared: SwPreparedDrain?,
    ): Boolean {
        val row = repository.get(id) ?: return false
        val cleanUrl = newUrl.trim()
        if (cleanUrl.isEmpty()) return false
        val now = System.currentTimeMillis()
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): a
        // worker-served refreshed link resumes from the drain,
        // not HTTP — hand it to the engine BEFORE the resume, so
        // the worker takes it. The row was read first, so a drain
        // is never stored for a row that no longer exists (a false
        // return above leaves the drain with the caller, which
        // closes it). A playlist row cannot use a drain
        // (runPlaylist runs before the drain take) — close it
        // instead of stranding it in the engine's map.
        if (swPrepared != null) {
            if (row.transferKind == TransferKind.PLAYLIST) swPrepared.close()
            else engine.attachSwDrain(id, swPrepared)
        }
        // The new URL replaces the old one on the SAME row (the old
        // folder + filename are kept); the probe evidence belongs to
        // the old URL, so it is cleared — the engine re-probes the
        // new URL and validates name + size + ETag against the stored
        // row (match → resume at the same offset, mismatch → restart
        // with REFRESHED_FILE_CHANGED).
        repository.update(
            row.copy(
                url = cleanUrl,
                fileName = fileName.trim().ifBlank { row.fileName },
                destination = folder?.trim()?.takeIf { it.isNotBlank() } ?: row.destination,
                finalUrl = null,
                etag = null,
                etagWeak = null,
                lastModified = null,
                updatedAt = now,
            ),
        )
        repository.setStatus(id, DownloadStatus.QUEUED, now)
        engine.resume(id)
        return true
    }

    override suspend fun get(id: Long): DownloadEntity? = repository.get(id)
}
