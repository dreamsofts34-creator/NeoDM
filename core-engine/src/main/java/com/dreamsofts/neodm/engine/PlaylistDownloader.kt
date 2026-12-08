package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.PlaylistSegmentDao
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.Source
import okio.buffer
import okio.source

/**
 * The playlist row encoding (Phase 5.3, data-model §1.2): the v4
 * schema is frozen — no migration in Phase 5 — so the two values a
 * segment needs beyond the entity's columns ride inside the two
 * TEXT reference columns, newline-separated. A URI never contains a
 * literal newline, so the split is unambiguous.
 *
 * - `keyRef`: `"<keyUri>\n<keyIvHex>"` when the segment is encrypted
 *   (the IV hex is always present when a key URI is — the parser
 *   derives the sequence IV when the manifest states none), null
 *   when clear. The VALUE is never the key bytes: the key is fetched
 *   per segment and held in memory only (G-9).
 * - `initSegmentRef`: `"<initUrl>"` normally, `"<initUrl>\n<start>-<end>"`
 *   when the manifest serves the init segment as a byte range
 *   (HLS `EXT-X-MAP` `BYTERANGE`).
 *
 * The alternative (a v4→v5 migration adding `keyIvHex` /
 * `initSegmentByteRange` columns) is recorded in `logs/compile-5-3.md`:
 * it would collide with spec 011's planned v4→v5 migration, and the
 * spec's own wording calls `keyRef` an "opaque reference". If a later
 * phase takes the v5 slot for other reasons, this encoding can move
 * into real columns without changing the downloader's behaviour.
 */
internal object PlaylistSegmentCodec {

    fun encodeKey(keyUri: String, keyIvHex: String): String = "$keyUri\n$keyIvHex"

    /** Returns (keyUri, keyIvHex?) — the IV is null only for a bare legacy value. */
    fun decodeKey(keyRef: String?): Pair<String, String?>? {
        if (keyRef == null) return null
        val parts = keyRef.split("\n", limit = 2)
        return parts[0] to parts.getOrNull(1)
    }

    fun encodeInit(url: String, range: LongRange?): String =
        if (range == null) url else "$url\n${range.first}-${range.last}"

    /** Returns (initUrl, range?) — the range is null for a plain URL. */
    fun decodeInit(initRef: String?): Pair<String, LongRange?>? {
        if (initRef == null) return null
        val parts = initRef.split("\n", limit = 2)
        val range = parts.getOrNull(1)?.let { spec ->
            val bounds = spec.split("-", limit = 2)
            val start = bounds.getOrNull(0)?.toLongOrNull() ?: return null
            val end = bounds.getOrNull(1)?.toLongOrNull() ?: return null
            if (start > end) return null
            LongRange(start, end)
        }
        return parts[0] to range
    }

    /** Parses the entity's `byteRange` column (`"start-end"`) to a range. */
    fun decodeByteRange(byteRange: String?): LongRange? {
        if (byteRange == null) return null
        val bounds = byteRange.split("-", limit = 2)
        val start = bounds.getOrNull(0)?.toLongOrNull() ?: return null
        val end = bounds.getOrNull(1)?.toLongOrNull() ?: return null
        if (start > end) return null
        return LongRange(start, end)
    }

    fun encodeByteRange(range: LongRange): String = "${range.first}-${range.last}"
}

/** The engine side of the playlist seam (implemented by `EngineImpl`). */
interface PlaylistHost {

    /** Wraps a segment body in the engine's throttled read path (2.5). */
    fun throttled(source: Source, downloadId: Long): okio.BufferedSource

    /** The row's headers for a segment fetch (Referer / UA / Cookie / auth). */
    suspend fun headersFor(row: DownloadEntity): Map<String, String>

    /** True once a pause was requested for this download. */
    fun isPaused(downloadId: Long): Boolean

    /** True once a cancel was requested for this download. */
    fun isCancelled(downloadId: Long): Boolean

    /** True once the network policy asked this run to park. */
    fun isNetworkWait(downloadId: Long): Boolean

    /** The park reason the policy attached, if any. */
    fun networkWaitReason(downloadId: Long): NetworkWaitReason?

    /** Records bytes flowing, for the stall watchdog's liveness clock. */
    fun noteBytes(downloadId: Long)

    /** Emits a [DownloadEvent] for this download. */
    suspend fun emit(downloadId: Long, event: DownloadEvent)

    /** Records one host-limit evidence event (−1 connection, floor 1). */
    suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String)

    /**
     * CI-fix-38 (Fix 1c): registers (or clears, with null) an
     * in-flight segment open attempt — the run-5 `pendingCall` for
     * the playlist path, which previously never registered one, so a
     * segment stalled in its blocking open could not be woken by a
     * pause. The engine holds it on the worker handle, where
     * `pause()` cancels it alongside the single-stream attempt.
     */
    fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?)
}

/** The outcome of one playlist run, mapped by the engine to its finalizers. */
sealed interface PlaylistOutcome {
    /**
     * Every segment is DONE and the `.part` is joined — publish may run.
     * [remuxed] is true when the `.part` is the remuxed MP4 (Phase 5.4);
     * false keeps the original container, with [remuxReason] naming why.
     */
    data class AllDone(
        val remuxed: Boolean = false,
        val remuxReason: String? = null,
    ) : PlaylistOutcome

    /** Paused (user, or disk-full with [reason] `OUT_OF_SPACE`). */
    data class Paused(val reason: String? = null) : PlaylistOutcome

    /** Cancelled by the user. */
    data object Cancelled : PlaylistOutcome

    /** The network policy parked this run. */
    data class NetworkWait(val reason: NetworkWaitReason?) : PlaylistOutcome

    /** Terminal failure with the engine's reason string. */
    data class Failed(val reason: String) : PlaylistOutcome

    /** The retry episode is exhausted — queue end, not FAILED (2.4). */
    data class EpisodeExhausted(val reason: String) : PlaylistOutcome

    /** A segment URL expired (410) — the refresh flow owns the link now. */
    data object LinkExpired : PlaylistOutcome
}

/**
 * Playlist download coordinator (Phase 5.3, FR-518–FR-526,
 * contracts §10, T115/T116/T118/T119/T120). One download = one
 * segment list from `playlist_segments` (the single source of truth,
 * §10.2); finished segments are never re-fetched; resume is
 * segment-level.
 *
 * - Parallelism is capped by `DeviceProfile.hlsParallelSegments`
 *   (LOW 3 / MID 6 / HIGH 8, §10.3) via a semaphore.
 * - Segment reads go through the engine's throttled read path
 *   (§10.5, T118) and the run happens inside the worker, so the 2.8
 *   execution ladder governs when playlist work runs.
 * - Preflight (T119, FR-524, G-8): the run-time check is the 512 MiB
 *   floor (the estimate-based ~3× check runs at enqueue, where the
 *   estimate exists); free space is re-checked before every segment,
 *   and a low-water mark (max(64 MiB, 10% of the floor)) pauses with
 *   `OUT_OF_SPACE` — the 2.12 auto-resume watches for space returning.
 * - Segment retry follows the 2.4 taxonomy (T120): retryable vs
 *   fatal, `Retry-After` honoured, a fatally failed segment fails the
 *   download with the reason.
 * - Durability follows the 2.3 rule (G-12): bytes → `force()` (fsync)
 *   → only then the DAO `DONE` commit. A segment is fetched whole
 *   (no partial resume inside a segment): a partial temp file is
 *   simply re-fetched on the next attempt.
 * - Live recording (FR-511): the row's `liveRecording` flag is set at
 *   enqueue and never changed here. This chunk downloads the window
 *   listed at enqueue; continuous re-extraction (new segments as the
 *   playlist grows) rides the 5.5 refresh mechanism — see
 *   `logs/compile-5-3.md`. The flag is honoured as "record the listed
 *   window", never silently extended.
 *
 * The downloader never touches the engine's private state: every
 * engine capability arrives through [PlaylistHost] / [PlaylistSegmentSource].
 */
class PlaylistDownloader(
    private val playlistDao: PlaylistSegmentDao,
    private val partDir: File,
    private val deviceProfile: DeviceProfile,
    private val spacePreflight: SpacePreflight,
    private val bufferPool: BufferPool,
    private val source: PlaylistSegmentSource,
    private val host: PlaylistHost,
    /**
     * Phase 5.4 (T124–T127): the remux step, run after the join.
     * Null = no remux wired (tests that do not construct one): the
     * joined `.part` publishes as-is. Production wires the
     * `MediaExtractor` → `MediaMuxer` step via the engine.
     */
    private val remuxStep: RemuxStep? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    private val random: () -> Double = Math::random,
) {

    companion object {
        /** Run-time preflight floor (G-8): 512 MiB when no estimate exists. */
        const val PREFLIGHT_FLOOR_BYTES: Long = 512L * 1024 * 1024

        /** Low-water pause margin: max(64 MiB, 10% of the floor). */
        const val LOW_WATER_MIN_BYTES: Long = 64L * 1024 * 1024
    }

    /**
     * Runs one playlist download to completion (or its outcome).
     * The row must already be RUNNING; the caller (the engine's
     * worker) owns the status transitions around this call.
     */
    suspend fun run(row: DownloadEntity): PlaylistOutcome {
        val id = row.id
        val segments = playlistDao.getSegments(id)
        if (segments.isEmpty()) return PlaylistOutcome.Failed("SEGMENT_MISSING")

        // Crash reconcile: a RUNNING segment was mid-flight when the
        // process died — its temp file may be partial, so it re-fetches
        // whole. A DONE segment whose temp file is gone re-fetches too
        // (its bytes are not on disk any more).
        for (segment in segments) {
            val temp = File(segment.tempFile)
            if (segment.state == SegmentState.RUNNING ||
                (segment.state == SegmentState.DONE && !temp.exists())
            ) {
                playlistDao.update(segment.copy(state = SegmentState.PENDING))
                // CI-fix-38 (Fix 1c): a RUNNING segment may belong to
                // a still-live worker (a pause zombie) writing that
                // temp right now — deleting it under that worker
                // corrupts its join (its copy reads a deleted file).
                // The temp is deleted anyway by streamToTemp when
                // THIS run fetches the segment, so only delete when
                // the segment was DONE (its temp is already gone, so
                // the delete is a no-op there).
                if (segment.state == SegmentState.DONE) {
                    runCatching { temp.delete() }
                }
            }
        }
        val reconciled = playlistDao.getSegments(id)

        // Preflight (T119): the floor check at run start — space may
        // have shrunk between enqueue and this run.
        if (spacePreflight.availableBytes(partDir) < PREFLIGHT_FLOOR_BYTES) {
            return PlaylistOutcome.Paused("OUT_OF_SPACE")
        }

        val progress = PlaylistProgress(
            intervalMs = deviceProfile.progressTickIntervalMs,
            totalSegments = reconciled.size,
            doneBytesAtStart = reconciled
                .filter { it.state == SegmentState.DONE }
                .sumOf { File(it.tempFile).length() },
        )
        val pending = reconciled.filter { it.state != SegmentState.DONE }
        val semaphore = Semaphore(deviceProfile.hlsParallelSegments)
        val outcomes = coroutineScope {
            pending.map { segment ->
                async {
                    semaphore.withPermit {
                        fetchSegmentWithRetry(row, segment, progress)
                    }
                }
            }.map { it.await() }
        }
        // The first decisive outcome wins, in this precedence: a user
        // decision (cancel / pause / network park) beats a failure;
        // a link expiry beats a plain failure (the refresh flow owns
        // it); an exhausted episode beats a failure (queue end, 2.4).
        if (outcomes.any { it is SegmentRunOutcome.Cancelled }) {
            return PlaylistOutcome.Cancelled
        }
        if (outcomes.any { it is SegmentRunOutcome.Paused }) {
            val reason = outcomes.filterIsInstance<SegmentRunOutcome.Paused>()
                .firstNotNullOfOrNull { it.reason }
            return PlaylistOutcome.Paused(reason)
        }
        if (outcomes.any { it is SegmentRunOutcome.NetworkWait }) {
            return PlaylistOutcome.NetworkWait(host.networkWaitReason(id))
        }
        if (outcomes.any { it is SegmentRunOutcome.LinkExpired }) {
            return PlaylistOutcome.LinkExpired
        }
        val terminal = outcomes.filterIsInstance<SegmentRunOutcome.Failed>().firstOrNull()
        if (terminal != null) return PlaylistOutcome.Failed(terminal.reason)
        if (outcomes.any { it is SegmentRunOutcome.EpisodeExhausted }) {
            val reason = outcomes.filterIsInstance<SegmentRunOutcome.EpisodeExhausted>()
                .first().reason
            return PlaylistOutcome.EpisodeExhausted(reason)
        }

        // All segments DONE — join into the `.part` (distinct inits
        // first, then the segment temps in index order), then remux it
        // (Phase 5.4) before handing the file to the engine's publish
        // step.
        return when (val joined = joinSegments(row)) {
            is JoinOutcome.Ok -> remuxJoined(row)
            is JoinOutcome.Paused -> PlaylistOutcome.Paused(joined.reason)
            is JoinOutcome.Cancelled -> PlaylistOutcome.Cancelled
            is JoinOutcome.NetworkWait -> PlaylistOutcome.NetworkWait(joined.reason)
            is JoinOutcome.Failed -> PlaylistOutcome.Failed(joined.reason)
        }
    }

    /**
     * Phase 5.4 (FR-527–FR-531, T124–T127): the remux after the join.
     * The `Remuxing` event is emitted first, so the UI shows the
     * "remuxing…" state; the step's outcome decides the run's
     * outcome — a remuxed file or a kept original both complete
     * (publish runs either way); `NeedsSpace` pauses with
     * `OUT_OF_SPACE` (a resume re-runs the join, idempotent, + the
     * remux). No remux wired = the joined file publishes as-is.
     */
    private suspend fun remuxJoined(row: DownloadEntity): PlaylistOutcome {
        val step = remuxStep ?: return PlaylistOutcome.AllDone()
        host.emit(row.id, DownloadEvent.Remuxing)
        return when (val remuxed = step.remux(File(row.partPath))) {
            is RemuxResult.Remuxed -> PlaylistOutcome.AllDone(remuxed = true)
            is RemuxResult.KeptOriginal -> PlaylistOutcome.AllDone(
                remuxed = false,
                remuxReason = remuxed.reason,
            )
            is RemuxResult.NeedsSpace -> PlaylistOutcome.Paused("OUT_OF_SPACE")
        }
    }

    /**
     * Deletes a download's segment temp files + DAO rows (cancel /
     * publish success). The engine calls this only once the download
     * no longer needs its segments — never on pause or failure, where
     * a resume reuses the DONE temps.
     */
    suspend fun deleteAll(downloadId: Long) {
        for (segment in playlistDao.getSegments(downloadId)) {
            runCatching { File(segment.tempFile).delete() }
        }
        playlistDao.deleteForDownload(downloadId)
    }

    // ---- Segment fetching ----

    private sealed interface SegmentRunOutcome {
        data object Done : SegmentRunOutcome
        data class Paused(val reason: String? = null) : SegmentRunOutcome
        data object Cancelled : SegmentRunOutcome
        data object NetworkWait : SegmentRunOutcome
        data class Failed(val reason: String) : SegmentRunOutcome
        data class EpisodeExhausted(val reason: String) : SegmentRunOutcome
        data object LinkExpired : SegmentRunOutcome

        /** Retryable: back off (per [retryAfterHeader] when present), then try again. */
        data class Retryable(
            val reason: String,
            val status: Int?,
            val retryAfterHeader: String?,
        ) : SegmentRunOutcome
    }

    private suspend fun fetchSegmentWithRetry(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        progress: PlaylistProgress,
    ): SegmentRunOutcome {
        var attempts = 0
        while (true) {
            if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
            if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
            if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
            // Low-water check before every attempt (G-8).
            if (spacePreflight.availableBytes(partDir) < lowWaterBytes()) {
                return SegmentRunOutcome.Paused("OUT_OF_SPACE")
            }
            when (val outcome = fetchSegmentOnce(row, segment, progress)) {
                is SegmentRunOutcome.Done -> return outcome
                is SegmentRunOutcome.Paused,
                is SegmentRunOutcome.Cancelled,
                is SegmentRunOutcome.NetworkWait,
                is SegmentRunOutcome.Failed,
                is SegmentRunOutcome.LinkExpired,
                -> return outcome
                is SegmentRunOutcome.Retryable -> {
                    attempts++
                    // Spec 025 G2 (§26): the episode cap is the row's
                    // `maxRetries` (default 5 = the old constant).
                    if (attempts > row.maxRetries) {
                        return SegmentRunOutcome.EpisodeExhausted(outcome.reason)
                    }
                    val delay = ErrorClassifier.retryDelayMs(
                        outcome.status, outcome.retryAfterHeader, attempts - 1, nowMs(), random,
                        maxAttempts = row.maxRetries,
                    ) ?: return SegmentRunOutcome.EpisodeExhausted(outcome.reason)
                    try {
                        delayMs(delay)
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
                        if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
                        if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
                        return SegmentRunOutcome.Paused()
                    }
                }
                is SegmentRunOutcome.EpisodeExhausted -> return outcome
            }
        }
    }

    private suspend fun fetchSegmentOnce(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        progress: PlaylistProgress,
    ): SegmentRunOutcome {
        val id = row.id
        val range = PlaylistSegmentCodec.decodeByteRange(segment.byteRange)
        val (keyUri, keyIvHex) = PlaylistSegmentCodec.decodeKey(segment.keyRef)
            ?: (null to null)
        val headers = host.headersFor(row)
        val connection = try {
            playlistDao.update(segment.copy(state = SegmentState.RUNNING))
            // CI-fix-38 (Fix 1c): register the pre-open attempt with
            // the engine (the run-5 pendingCall wiring) — a segment
            // stalled in its blocking open is now cancellable by a
            // pause, like the byte-range and single-stream paths.
            source.openSegment(
                row, segment.url, range, headers,
                onAttemptStarted = { host.registerOpenAttempt(id, it) },
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            host.registerOpenAttempt(id, null)
            throw e
        } catch (e: Exception) {
            host.registerOpenAttempt(id, null)
            return classifyOpenFailure(row, e)
        }
        // The open returned — the connection owns the transfer now.
        host.registerOpenAttempt(id, null)
        return try {
            connection.use { conn ->
                when (conn.status) {
                    410 -> return SegmentRunOutcome.LinkExpired
                    404 -> return SegmentRunOutcome.Failed("NOT_FOUND")
                    429, 503 -> {
                        val signal = "HTTP_${conn.status}"
                        val hostName = HostWaitRegistry.hostOf(segment.url)
                        if (hostName != null) {
                            host.noteHostLimitEvidence(id, hostName, signal)
                        }
                        return SegmentRunOutcome.Retryable(
                            reasonForStatus(conn.status),
                            conn.status,
                            conn.header("Retry-After"),
                        )
                    }
                    in 400..499 -> return SegmentRunOutcome.Failed(reasonForStatus(conn.status))
                    in 500..599 -> return SegmentRunOutcome.Retryable(
                        reasonForStatus(conn.status),
                        conn.status,
                        conn.header("Retry-After"),
                    )
                    200, 206 -> Unit
                    else -> return SegmentRunOutcome.Failed("HTTP_${conn.status}")
                }
                // A 200 for a ranged request means the server ignored
                // the range — slice the requested range out of the
                // whole body instead of failing (the byterange
                // fallback: the body IS the file the range names).
                val slice = if (conn.status == 200 && range != null) {
                    Slice(range.first, range.last - range.first + 1)
                } else {
                    null
                }
                val plain = decryptStream(conn, keyUri, keyIvHex, row)
                    ?: return when {
                        // B-6: a key fetch cancelled by a pause (or a
                        // cancel / network park) lands as that user
                        // decision — the same precedence classifyOpenFailure
                        // gives a cancelled segment open — never as a
                        // DECRYPT_FAILED on a download the user paused.
                        host.isCancelled(row.id) -> SegmentRunOutcome.Cancelled
                        host.isPaused(row.id) -> SegmentRunOutcome.Paused()
                        host.isNetworkWait(row.id) -> SegmentRunOutcome.NetworkWait
                        else -> SegmentRunOutcome.Failed("DECRYPT_FAILED")
                    }
                // A Content-Length, when the server sends one, is the
                // integrity check for a segment: a body that ends early
                // is a truncated segment, retried — never silently
                // joined as if complete (the playlist has no expected
                // hash to catch it at publish time).
                // Gate fix 2026-11-28: the Content-Length is the
                // CIPHERTEXT length, but streamToTemp reads the
                // DECRYPTED stream — AES-CBC + PKCS5 padding makes the
                // plaintext shorter than the ciphertext (192-byte
                // ciphertext → 188-byte plaintext in the harness AES
                // leg), so the check would fail every encrypted
                // segment as TRUNCATED forever. Skip the check when
                // decrypting; the decrypt itself (padding) + the
                // publish hash are the integrity proof there.
                val expectedLength = if (keyUri == null) {
                    conn.header("Content-Length")?.toLongOrNull()
                } else {
                    null
                }
                val written = streamToTemp(
                    row = row,
                    segment = segment,
                    input = plain,
                    slice = slice,
                    expectedLength = expectedLength,
                    progress = progress,
                )
                when (written) {
                    is WriteOutcome.Done -> {
                        // Durability (G-12): bytes → force → commit.
                        SegmentWriter(File(segment.tempFile)).apply {
                            open()
                            try { force() } finally { close() }
                        }
                        playlistDao.update(segment.copy(state = SegmentState.DONE))
                        SegmentRunOutcome.Done
                    }
                    is WriteOutcome.Paused -> SegmentRunOutcome.Paused(written.reason)
                    is WriteOutcome.Cancelled -> SegmentRunOutcome.Cancelled
                    is WriteOutcome.NetworkWait -> SegmentRunOutcome.NetworkWait
                    is WriteOutcome.OutOfSpace -> SegmentRunOutcome.Paused("OUT_OF_SPACE")
                    is WriteOutcome.Truncated -> SegmentRunOutcome.Retryable(
                        "TRUNCATED",
                        null,
                        null,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            classifyOpenFailure(row, e)
        }
    }

    private fun reasonForStatus(status: Int): String =
        ErrorClassifier.reasonForStatus(status)

    private fun classifyOpenFailure(row: DownloadEntity, e: Exception): SegmentRunOutcome {
        if (e is kotlinx.coroutines.CancellationException) throw e
        if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
        if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
        if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
        return when (ErrorClassifier.classifyException(e)) {
            FailureClass.NEVER_RETRY -> SegmentRunOutcome.Failed(
                ErrorClassifier.reasonForException(e),
            )
            FailureClass.RETRYABLE -> SegmentRunOutcome.Retryable(
                ErrorClassifier.reasonForException(e),
                null,
                null,
            )
        }
    }

    /** A byte slice of a whole-body response (the 200-for-range fallback). */
    private data class Slice(val offset: Long, val length: Long)

    /**
     * Wraps a connection body in the AES-128 decryptor when the
     * segment is encrypted. Returns null when the key cannot be used
     * (fetch failed is retryable at the caller's level — this returns
     * the stream only on success; a null key fetch is reported as a
     * failed outcome by the caller via [decryptStream]'s null).
     */
    private suspend fun decryptStream(
        conn: com.dreamsofts.neodm.runtime.TransportConnection,
        keyUri: String?,
        keyIvHex: String?,
        row: DownloadEntity,
    ): java.io.InputStream? {
        if (keyUri == null) return conn.body
        // B-6: the key fetch registers its pre-open attempt with the
        // engine (the run-5 pendingCall wiring, like the segment open
        // in fetchSegmentOnce) — a pause during a stalled key fetch
        // cancels it immediately instead of waiting for the response.
        val key = try {
            source.fetchKey(keyUri, row, onAttemptStarted = { host.registerOpenAttempt(row.id, it) })
        } finally {
            host.registerOpenAttempt(row.id, null)
        } ?: return null
        if (key.size != 16) return null
        // The manifest IV wins; when the manifest states none, the
        // stored IV from the HLS key list (UX-28) is the fallback —
        // without an IV the segment cannot decrypt at all.
        val iv: ByteArray? = keyIvHex?.let { hex ->
            runCatching {
                hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            }.getOrNull()?.takeIf { it.size == 16 }
        } ?: source.fetchKeyIv(keyUri, row)
        if (iv == null) return null
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                IvParameterSpec(iv),
            )
            CipherInputStream(conn.body, cipher)
        } catch (_: Exception) {
            null
        }
    }

    private sealed interface WriteOutcome {
        data object Done : WriteOutcome
        data class Paused(val reason: String? = null) : WriteOutcome
        data object Cancelled : WriteOutcome
        data object NetworkWait : WriteOutcome
        data object OutOfSpace : WriteOutcome
        /** The body ended before its declared Content-Length. */
        data object Truncated : WriteOutcome
    }

    /**
     * Streams one segment body into its temp file (fresh each attempt
     * — the previous attempt's partial temp is deleted first, so a
     * shorter retry can never leave stale tail bytes behind; a
     * partial temp is re-fetched whole, never resumed mid-file).
     * Reads go through the engine's throttled source; every chunk
     * checks pause / cancel / network-wait; ENOSPC pauses with
     * `OUT_OF_SPACE`. When [expectedLength] is known, the bytes read
     * must match it, or the segment is `Truncated`.
     */
    private suspend fun streamToTemp(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        input: java.io.InputStream,
        slice: Slice?,
        expectedLength: Long?,
        progress: PlaylistProgress,
    ): WriteOutcome {
        val id = row.id
        val tempFile = File(segment.tempFile)
        tempFile.parentFile?.mkdirs()
        // Fresh file per attempt: SegmentWriter.open() creates without
        // truncating, so a leftover partial temp would keep stale tail
        // bytes past a shorter retry's content.
        tempFile.delete()
        val writer = SegmentWriter(tempFile)
        writer.open()
        val buffer = bufferPool.acquire()
        var written = 0L
        var readTotal = 0L
        var skipped = 0L
        try {
            // Gate fix 2026-11-28: NO `.buffer()` here — `host.throttled`
            // already returns a BufferedSource, and calling the member
            // `BufferedSource.buffer()` on it returns the source's
            // internal (empty) okio.Buffer, so every segment read EOF
            // at once (readTotal 0 != Content-Length → TRUNCATED on
            // every attempt). The `.buffer()` extension only wraps a
            // plain Source; on a BufferedSource the member wins.
            val throttled = host.throttled(input.source(), id)
            while (true) {
                if (host.isCancelled(id)) return WriteOutcome.Cancelled
                if (host.isPaused(id)) return WriteOutcome.Paused()
                if (host.isNetworkWait(id)) return WriteOutcome.NetworkWait
                val read = try {
                    throttled.read(buffer, 0, buffer.size)
                } catch (e: java.io.IOException) {
                    if (isOutOfSpace(e)) return WriteOutcome.OutOfSpace
                    throw e
                }
                if (read == -1) break
                readTotal += read
                // The 200-for-range fallback: skip to the slice, then
                // write only the slice length.
                var offset = 0
                var length = read
                if (slice != null) {
                    val remaining = slice.length - written
                    if (remaining <= 0) break
                    val skip = slice.offset - skipped
                    if (skip > 0) {
                        val skipNow = minOf(skip, read.toLong()).toInt()
                        offset += skipNow
                        length -= skipNow
                        skipped += skipNow
                        if (length <= 0) continue
                    }
                    length = minOf(length, remaining.toInt())
                }
                try {
                    writer.write(buffer, offset, length, written)
                } catch (e: java.io.IOException) {
                    if (isOutOfSpace(e)) return WriteOutcome.OutOfSpace
                    throw e
                }
                written += length
                host.noteBytes(id)
                progress.addBytes(id, length.toLong(), host)
            }
            // The integrity check: the body must deliver its declared
            // length (a slice reads the whole body and writes only the
            // slice, so the check is on the bytes read, not written).
            if (expectedLength != null && readTotal != expectedLength) {
                return WriteOutcome.Truncated
            }
            return WriteOutcome.Done
        } catch (e: java.io.IOException) {
            if (isOutOfSpace(e)) return WriteOutcome.OutOfSpace
            throw e
        } finally {
            runCatching { writer.close() }
            bufferPool.release(buffer)
        }
    }

    // ---- Join ----

    private sealed interface JoinOutcome {
        data object Ok : JoinOutcome
        data class Paused(val reason: String? = null) : JoinOutcome
        data object Cancelled : JoinOutcome
        data class NetworkWait(val reason: NetworkWaitReason?) : JoinOutcome
        data class Failed(val reason: String) : JoinOutcome
    }

    /**
     * Joins the finished segments into the `.part`: each distinct init
     * segment first (fetched once, in first-use order), then the
     * segment temps in index order. For TS this is the original
     * container; for fMP4 the init + media segments form the
     * fragmented MP4. The remux step (Chunk 3) replaces this join with
     * a `MediaExtractor` → `MediaMuxer` pass when a video+audio join
     * is needed — the join stays as the honest fallback.
     */
    private suspend fun joinSegments(row: DownloadEntity): JoinOutcome {
        val segments = playlistDao.getSegments(row.id)
            .filter { it.state == SegmentState.DONE }
            .sortedBy { it.segmentIndex }
        if (segments.isEmpty()) return JoinOutcome.Failed("SEGMENT_MISSING")
        val partFile = File(row.partPath)
        partFile.parentFile?.mkdirs()
        // Fresh file per join: SegmentWriter.open() creates without
        // truncating, so a re-join shorter than the previous one (a
        // refresh restarted some segments) would leave stale tail
        // bytes past the new content. The join writes from offset 0.
        partFile.delete()
        val writer = SegmentWriter(partFile)
        writer.open()
        val buffer = bufferPool.acquire()
        var offset = 0L
        try {
            // Distinct inits, in first-use order.
            val seenInits = linkedSetOf<String>()
            for (segment in segments) {
                val (initUrl, initRange) =
                    PlaylistSegmentCodec.decodeInit(segment.initSegmentRef) ?: continue
                if (!seenInits.add(initUrl)) continue
                val bytes = fetchInitBytes(row, initUrl, initRange)
                    ?: return JoinOutcome.Failed("INIT_FETCH_FAILED")
                writer.write(bytes, bytes.size, offset)
                offset += bytes.size
            }
            for (segment in segments) {
                if (host.isCancelled(row.id)) return JoinOutcome.Cancelled
                if (host.isPaused(row.id)) return JoinOutcome.Paused()
                if (host.isNetworkWait(row.id)) {
                    return JoinOutcome.NetworkWait(host.networkWaitReason(row.id))
                }
                offset += copySegmentTemp(row, segment, writer, offset, buffer)
            }
            writer.force()
            return JoinOutcome.Ok
        } catch (e: java.io.IOException) {
            if (isOutOfSpace(e)) return JoinOutcome.Paused("OUT_OF_SPACE")
            return JoinOutcome.Failed("JOIN_FAILED")
        } finally {
            runCatching { writer.close() }
            bufferPool.release(buffer)
        }
    }

    /** Fetches one init segment's bytes (small — capped at 16 MiB, read bounded). */
    private suspend fun fetchInitBytes(
        row: DownloadEntity,
        url: String,
        range: LongRange?,
    ): ByteArray? {
        val headers = host.headersFor(row)
        return try {
            source.openSegment(row, url, range, headers).use { conn ->
                if (conn.status !in 200..206) return null
                val cap = 16 * 1024 * 1024
                val out = java.io.ByteArrayOutputStream()
                val scratch = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val read = conn.body.read(scratch, 0, scratch.size)
                    if (read == -1) break
                    total += read
                    if (total > cap) return null
                    out.write(scratch, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * CI-fix-38 (Fix 1c): copies one segment temp into the join,
     * tolerating a concurrent worker (a pause zombie or the fresh
     * resume worker) re-fetching the same segment: its streamToTemp
     * deletes the temp and rewrites the same bytes, so a temp that
     * is missing is waited out (bounded, 2 s) and a copy whose
     * length moved under it is retried — the join never fails on a
     * temp that is being rewritten, and never publishes a short
     * copy. The writer writes positionally, so a retry overwrites
     * any short prefix the previous attempt laid down. After three
     * attempts the join fails honestly (JOIN_FAILED).
     */
    private suspend fun copySegmentTemp(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        writer: SegmentWriter,
        offset: Long,
        buffer: ByteArray,
    ): Long {
        val tempFile = File(segment.tempFile)
        var attempts = 0
        while (true) {
            var waited = 0L
            while (!tempFile.exists() && waited < 2_000) {
                delayMs(50)
                waited += 50
            }
            val copied = try {
                copyFile(tempFile, writer, offset, buffer)
            } catch (_: java.io.FileNotFoundException) {
                // Deleted under us by a concurrent re-fetch — retry.
                attempts++
                if (attempts >= 3) {
                    throw java.io.IOException("segment temp vanished during join: ${segment.segmentIndex}")
                }
                delayMs(50)
                continue
            }
            if (tempFile.exists() && tempFile.length() == copied) return copied
            attempts++
            if (attempts >= 3) {
                throw java.io.IOException("segment temp changed during join: ${segment.segmentIndex}")
            }
            delayMs(50)
        }
    }

    private fun copyFile(file: File, writer: SegmentWriter, offset: Long, buffer: ByteArray): Long {
        var copied = 0L
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer, 0, buffer.size)
                if (read == -1) break
                writer.write(buffer, 0, read, offset + copied)
                copied += read
            }
        }
        return copied
    }

    // ---- Helpers ----

    private fun lowWaterBytes(): Long =
        maxOf(LOW_WATER_MIN_BYTES, PREFLIGHT_FLOOR_BYTES / 10)

    private fun isOutOfSpace(e: java.io.IOException): Boolean {
        val message = e.message ?: return false
        return "ENOSPC" in message || "No space left" in message
    }

    /** The tier progress emitter: segments done/total, never a faked byte total. */
    private class PlaylistProgress(
        private val intervalMs: Long,
        private val totalSegments: Int,
        doneBytesAtStart: Long,
    ) {
        @Volatile private var lastEmitMs: Long = 0L
        @Volatile private var lastBytes: Long = doneBytesAtStart
        @Volatile private var writtenBytes: Long = doneBytesAtStart

        suspend fun addBytes(id: Long, bytes: Long, host: PlaylistHost) {
            writtenBytes += bytes
            val now = System.currentTimeMillis()
            if (now - lastEmitMs < intervalMs) return
            val elapsed = (now - lastEmitMs).coerceAtLeast(1)
            val bps = (writtenBytes - lastBytes) * 1_000 / elapsed
            lastEmitMs = now
            lastBytes = writtenBytes
            host.emit(
                id,
                DownloadEvent.Progress(
                    downloadedBytes = writtenBytes,
                    totalBytes = null,
                    bytesPerSecond = bps,
                    segmentCount = totalSegments,
                    segmentRanges = emptyList(),
                ),
            )
        }
    }
}
