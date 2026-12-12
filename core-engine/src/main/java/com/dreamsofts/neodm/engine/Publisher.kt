package com.dreamsofts.neodm.engine

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.dreamsofts.neodm.runtime.BufferPool
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Single-pass verify + publish (T031, FR-019, research Decision 11).
 * **The Publisher is the single owner of whole-file SHA-256 verification
 * and of collision resolution** — nothing else in the engine verifies a
 * hash or picks a `name (1).ext`.
 *
 * Flow: size-check the `.part` against the declared size, then insert a
 * MediaStore entry into `MediaStore.Downloads` with `IS_PENDING = 1`,
 * stream `.part` → the entry while computing streaming SHA-256 (one read
 * pass, no extra verify pass). Pass criterion: expected hash supplied →
 * SHA-256 must equal it; none supplied → bytes copied must equal the
 * declared size (or a clean copy when the size is unknown); `actualHash`
 * is recorded either way. On match finalize (`IS_PENDING = 0`,
 * COMPLETED); on mismatch delete the entry and FAIL with a clear reason.
 * The `.part` is kept until publishing is verified (the engine deletes it
 * only after [publish] returns success).
 */
data class PublishResult(
    val publishedUri: String,
    val actualHash: String,
    val finalFileName: String,
    /**
     * Phase 6.3 (T031, FR-636, contract §4.5/§4.7): hex of
     * SHA-256(first 64 KiB ‖ last 64 KiB) of the published file,
     * computed in the same single read pass as [actualHash] — no
     * extra read. "" when the file is empty (no bytes to sample).
     * The engine writes it to `hash_index` with the whole-file hash.
     */
    val partialHash: String = "",
)

/** The two hashes [PublishStream.copyWithHashes] computes in one read pass. */
data class CopyHashes(
    /** Whole-file SHA-256 (the 2.7 verify hash). */
    val actualHash: String,
    /** Hex of SHA-256(first 64 KiB ‖ last 64 KiB); "" for an empty file. */
    val partialHash: String,
)

class PublishException(val reason: String) : Exception(reason)

/**
 * Pure streaming verify+copy (JVM-testable): reads [input] once, writes it
 * to [output] while computing streaming digests, and returns the actual
 * SHA-256 hash. When [totalBytes] is known, only the first [totalBytes]
 * bytes are read — a longer `.part` (stale preallocation, T044) is
 * truncated here, never hashed or copied past the declared size. Pass
 * criterion (FR-019, Phase 2.7 FR-703): expected hash supplied → the
 * digest of the supplied algorithm (MD5 32 hex, SHA-1 40 hex, SHA-256 64
 * hex, decided by length in [DownloadValidation.algorithmFor]) must equal
 * it; none supplied → bytes copied must equal the declared size (when
 * known); unknown size → a clean copy is the pass criterion. The
 * returned hash is ALWAYS SHA-256 — the comparison digest and the
 * persisted `actualHash` are different values when the expected hash is
 * MD5/SHA-1, and both are computed in this one read pass (no second
 * verify pass). A hash that matches no algorithm is compared as SHA-256
 * (defensive only: enqueue + repository validation reject malformed
 * hashes before this point).
 * Throws [PublishException] (`HASH_MISMATCH` / `SIZE_MISMATCH`) — the
 * caller deletes the pending entry.
 */
object PublishStream {
    /**
     * Fallback copy-buffer size when no pool is passed (direct callers
     * only — the engine always passes its pool). A named constant, not
     * a literal at the allocation site: the pool is the only source of
     * read buffers on the hot path (FR-1302, SC-13.1 grep check).
     */
    private const val NO_POOL_BUFFER_BYTES: Int = 64 * 1024

    /** The first + last chunk sampled by the partial hash (Phase 6.3). */
    private const val PARTIAL_HASH_BYTES: Int = 64 * 1024

    /**
     * B16 (CP-ENG-3, P2-ENG-2): the publish progress-hook
     * granularity — the hook fires at most once per MiB copied, so
     * it stays cheap on the hot path; the caller time-throttles to
     * the normal tick interval before emitting.
     */
    private const val PROGRESS_REPORT_BYTES: Long = 1024 * 1024

    /**
     * [bufferPool] (Phase 2.13, FR-1302): the copy buffer comes from the
     * pool when one is passed — the pool is the only source of read
     * buffers on the hot path. Null keeps the old plain allocation:
     * direct callers (tests, the fake publisher) that have no pool.
     * The buffer is always released, including on a hash mismatch.
     */
    /**
     * Phase 6.3 (T031): the same single pass as [copyWithHash], plus
     * the partial hash — SHA-256(first 64 KiB ‖ last 64 KiB) — for the
     * `hash_index` row. The first chunk is captured as it is read and
     * the last chunk rides a 64 KiB ring, so the partial hash costs
     * one extra digest and no extra read (contract §4.7 forbids any
     * hash computation that re-reads the file). For a file shorter
     * than 64 KiB the first and last chunk are the same bytes; for an
     * empty file the partial hash is "" (no bytes to sample).
     */
    fun copyWithHashes(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        totalBytes: Long?,
        expectedHash: String?,
        bufferPool: BufferPool? = null,
        // B16 (CP-ENG-3, P2-ENG-2): the publish progress hook — the
        // copy is a full read of the `.part` plus a MediaStore write
        // with no Progress on the path, so a 500 MB publish froze
        // the row at 100% / 0.0 MB/s. The hook reports copied bytes
        // at PROGRESS_REPORT_BYTES granularity; the hash is computed
        // in the same single pass, so the hook costs no extra read.
        onProgress: ((copiedBytes: Long) -> Unit)? = null,
    ): CopyHashes {
        val sha256 = MessageDigest.getInstance("SHA-256")
        // The comparison digest: the supplied algorithm when one is
        // known, else SHA-256 (same instance as the persisted hash).
        val expectedAlgorithm =
            expectedHash?.let { com.dreamsofts.neodm.data.DownloadValidation.algorithmFor(it) }
        val compareDigest = if (expectedAlgorithm != null && expectedAlgorithm != "SHA-256") {
            MessageDigest.getInstance(expectedAlgorithm)
        } else {
            sha256
        }
        val partialDigest = MessageDigest.getInstance("SHA-256")
        val firstChunk = ByteArray(PARTIAL_HASH_BYTES)
        var firstLen = 0
        val lastRing = ByteArray(PARTIAL_HASH_BYTES)
        var lastFilled = 0
        var lastPos = 0
        var copied = 0L
        var lastReported = 0L
        val buffer = bufferPool?.acquire() ?: ByteArray(NO_POOL_BUFFER_BYTES)
        try {
            // A stale preallocated `.part` may be LONGER than the declared
            // size (T044): only the first `totalBytes` bytes are the
            // download — trailing sparse bytes are never hashed or copied.
            // A shorter `.part` still ends the stream early, so the
            // SIZE_MISMATCH check below keeps firing for short files.
            var remaining = totalBytes
            while (remaining == null || remaining > 0) {
                val toRead = if (remaining == null) buffer.size
                else minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read < 0) break
                sha256.update(buffer, 0, read)
                if (compareDigest !== sha256) compareDigest.update(buffer, 0, read)
                output.write(buffer, 0, read)
                copied += read
                if (remaining != null) remaining -= read
                // B16 (CP-ENG-3, P2-ENG-2): the publish progress hook
                // (see the parameter KDoc above).
                if (onProgress != null && copied - lastReported >= PROGRESS_REPORT_BYTES) {
                    onProgress(copied)
                    lastReported = copied
                }
                // First 64 KiB, captured as it streams past.
                if (firstLen < PARTIAL_HASH_BYTES) {
                    val take = minOf(PARTIAL_HASH_BYTES - firstLen, read)
                    System.arraycopy(buffer, 0, firstChunk, firstLen, take)
                    firstLen += take
                }
                // Last 64 KiB, riding a ring (chunk-level copies, never
                // byte-by-byte — the hot path stays fast).
                if (read >= PARTIAL_HASH_BYTES) {
                    System.arraycopy(buffer, read - PARTIAL_HASH_BYTES, lastRing, 0, PARTIAL_HASH_BYTES)
                    lastFilled = PARTIAL_HASH_BYTES
                    lastPos = 0
                } else {
                    val firstPart = minOf(read, PARTIAL_HASH_BYTES - lastPos)
                    System.arraycopy(buffer, 0, lastRing, lastPos, firstPart)
                    if (firstPart < read) {
                        System.arraycopy(buffer, firstPart, lastRing, 0, read - firstPart)
                    }
                    lastPos = (lastPos + read) % PARTIAL_HASH_BYTES
                    lastFilled = minOf(PARTIAL_HASH_BYTES, lastFilled + read)
                }
            }
        } finally {
            bufferPool?.release(buffer)
        }
        output.flush()
        // A MessageDigest resets on digest(): when the comparison digest
        // IS the SHA-256 instance (a 64-hex expected hash), its digest
        // must be taken exactly once and serve as both the compared
        // value and the persisted actualHash. Taking sha256.digest()
        // first and compareDigest.digest() second used to digest an
        // already-reset (empty) input, so every correct SHA-256
        // expected hash spuriously failed HASH_MISMATCH — proven by
        // the Phase 2 combined gate (HotPath/SpeedLimiter/HostLimits:
        // byte-perfect .part, hash mismatch at publish).
        val compared = expectedHash?.let {
            compareDigest.digest().joinToString("") { "%02x".format(it) }
        }
        if (compared != null && compared != expectedHash) {
            throw PublishException("HASH_MISMATCH")
        }
        val actualHash = if (compareDigest === sha256) {
            // SHA-256 comparison (or no expected hash): the compared
            // digest above already holds the file hash when one was
            // computed; with no expected hash it is null and the
            // digest is taken here instead. Either way digest() is
            // called exactly once on this instance.
            compared ?: sha256.digest().joinToString("") { "%02x".format(it) }
        } else {
            sha256.digest().joinToString("") { "%02x".format(it) }
        }
        if (expectedHash == null && totalBytes != null && copied != totalBytes) {
            throw PublishException("SIZE_MISMATCH")
        }
        val partialHash = if (copied == 0L) {
            ""
        } else {
            partialDigest.update(firstChunk, 0, firstLen)
            if (lastFilled < PARTIAL_HASH_BYTES) {
                partialDigest.update(lastRing, 0, lastFilled)
            } else {
                partialDigest.update(lastRing, lastPos, PARTIAL_HASH_BYTES - lastPos)
                partialDigest.update(lastRing, 0, lastPos)
            }
            partialDigest.digest().joinToString("") { "%02x".format(it) }
        }
        return CopyHashes(actualHash, partialHash)
    }

    fun copyWithHash(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        totalBytes: Long?,
        expectedHash: String?,
        bufferPool: BufferPool? = null,
        // B16 (CP-ENG-3, P2-ENG-2): the publish progress hook —
        // forwarded to [copyWithHashes] (see its KDoc).
        onProgress: ((copiedBytes: Long) -> Unit)? = null,
    ): String = copyWithHashes(input, output, totalBytes, expectedHash, bufferPool, onProgress).actualHash
}

interface Publisher {
    /**
     * Single-pass verify + publish. [onPendingEntry] is invoked with the
     * new MediaStore URI *before* the copy starts, so the engine can
     * record `publishState = PENDING_ENTRY` + URI on the row — a crash
     * during PUBLISHING is then recoverable (FR-020).
     *
     * Phase 3.2 (T024, FR-3.2-06): [relativePath] is the MediaStore
     * folder the file publishes into (`Download/`, `Download/Documents`,
     * `Music`, `Movies`, …) — resolved by the engine from the row's
     * explicit destination or its category. Default `Download/` keeps
     * every pre-3.2 caller compiling and behaving exactly as before.
     *
     * B16 (CP-ENG-3, P2-ENG-2): [onProgress] reports copied bytes
     * during the copy (the `totalBytes` is the declared size, null
     * when unknown) — the publish used to run a full `.part` read
     * plus MediaStore write with no Progress anywhere on the path.
     * Default null keeps every existing caller compiling.
     */
    suspend fun publish(
        partFile: File,
        fileName: String,
        mimeType: String?,
        totalBytes: Long?,
        expectedHash: String?,
        onPendingEntry: (suspend (String) -> Unit)? = null,
        relativePath: String = "Download/",
        onProgress: ((copiedBytes: Long, totalBytes: Long?) -> Unit)? = null,
    ): PublishResult

    /** Deletes a pending MediaStore entry (publish-recovery cleanup). */
    suspend fun deletePending(uri: String)

    /**
     * Collision resolution against the actual contents of [relativePath]:
     * `name (1).ext`, … (Phase 3.2, T024 — a name free in `Download/`
     * may already exist in `Download/Documents`).
     */
    suspend fun resolveCollision(fileName: String, relativePath: String = "Download/"): String

    /**
     * Phase 3.14 (T095): deletes the existing entry with [fileName]
     * in [relativePath] (the OVERWRITE policy). Best-effort: a missing
     * entry is a no-op, never an error.
     */
    suspend fun deleteByDisplayName(fileName: String, relativePath: String = "Download/")
}

/**
 * Phase 3.2 (T024): normalizes a publish folder to the MediaStore
 * form — no leading slash, exactly one trailing slash, `Download/` for
 * an empty input. Shared by the real and fake publishers so both
 * resolve the same folder for the same input.
 */
internal fun normalizeRelativePath(path: String): String {
    val trimmed = path.trim('/').trim()
    return if (trimmed.isEmpty()) "Download/" else "$trimmed/"
}

/** MediaStore implementation (API 29+: insert needs no storage permission). */
class MediaStorePublisher(
    private val contentResolver: ContentResolver,
    /**
     * Phase 2.13 (FR-1302): the verify+publish copy buffer comes from
     * this pool. Null = plain allocation (engines built before 2.13).
     * Production passes the engine's shared pool via [di.EngineModule].
     */
    private val bufferPool: BufferPool? = null,
) : Publisher {

    override suspend fun publish(
        partFile: File,
        fileName: String,
        mimeType: String?,
        totalBytes: Long?,
        expectedHash: String?,
        onPendingEntry: (suspend (String) -> Unit)?,
        relativePath: String,
        onProgress: ((copiedBytes: Long, totalBytes: Long?) -> Unit)?,
    ): PublishResult {
        val size = partFile.length()
        // A short `.part` is a real size mismatch. A LONGER `.part`
        // (stale preallocation, T044) publishes its first `totalBytes`
        // bytes — the trailing sparse region is never part of the
        // download (PublishStream.copyWithHash truncates the read).
        if (totalBytes != null && size < totalBytes) {
            throw PublishException("SIZE_MISMATCH")
        }
        val folder = normalizeRelativePath(relativePath)
        val finalName = resolveCollision(fileName, folder)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, finalName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri: Uri = contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values,
        ) ?: throw PublishException("PUBLISH_FAILED")
        onPendingEntry?.invoke(uri.toString())
        try {
            val hashes: CopyHashes
            contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(partFile).use { input ->
                    // Single read pass: stream + SHA-256 together, plus
                    // the partial hash for the 6.3 hash_index row
                    // (PublishStream) — no extra read. The B16 publish
                    // progress hook rides the same pass.
                    hashes = PublishStream.copyWithHashes(
                        input, out, totalBytes, expectedHash, bufferPool,
                        onProgress = onProgress?.let { progress ->
                            { copied: Long -> progress(copied, totalBytes) }
                        },
                    )
                }
            } ?: throw PublishException("PUBLISH_FAILED")
            val done = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            contentResolver.update(uri, done, null, null)
            return PublishResult(
                publishedUri = uri.toString(),
                actualHash = hashes.actualHash,
                finalFileName = finalName,
                partialHash = hashes.partialHash,
            )
        } catch (e: PublishException) {
            deletePending(uri.toString())
            throw e
        } catch (_: Exception) {
            deletePending(uri.toString())
            throw PublishException("PUBLISH_FAILED")
        }
    }

    override suspend fun deletePending(uri: String) {
        try {
            contentResolver.delete(Uri.parse(uri), null, null)
        } catch (_: Exception) {
            // Cleanup is best-effort; a leftover pending entry is found
            // again by Recovery on the next start.
        }
    }

    override suspend fun deleteByDisplayName(fileName: String, relativePath: String) {
        try {
            contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(fileName, normalizeRelativePath(relativePath)),
            )
        } catch (_: Exception) {
            // Best-effort: the publish that follows either overwrites
            // (the entry is gone) or collides again (RENAME applies).
        }
    }

    override suspend fun resolveCollision(fileName: String, relativePath: String): String {
        val folder = normalizeRelativePath(relativePath)
        val existing = existingDisplayNames(folder)
        if (fileName !in existing) return fileName
        val (base, ext) = splitExtension(fileName)
        var n = 1
        while (true) {
            val candidate = if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
            if (candidate !in existing) return candidate
            n++
        }
    }

    private fun splitExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return name to ""
        return name.substring(0, dot) to name.substring(dot + 1)
    }

    private fun existingDisplayNames(relativePath: String): Set<String> {
        val names = mutableSetOf<String>()
        try {
            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                "${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(normalizeRelativePath(relativePath)),
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    cursor.getString(column)?.let { names.add(it) }
                }
            }
        } catch (_: Exception) {
            // If the listing fails, fall back to no-collision (the insert
            // still succeeds; MediaStore itself disambiguates).
        }
        return names
    }
}
