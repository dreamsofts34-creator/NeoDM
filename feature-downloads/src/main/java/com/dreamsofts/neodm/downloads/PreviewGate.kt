package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import java.io.File

/**
 * Preview gate (Phase 3.11, FR-3.11-04/05/06, contracts §11.4, T077/T078).
 *
 * Pure decisions over the row + its segments:
 *
 * - VERIFYING / PUBLISHING → blocked, with the reason.
 * - COMPLETED → the published file (never the `.part`: the finished
 *   file lives at `publishedUri` / `destination`).
 * - RUNNING + sequential → the contiguous downloaded prefix, played
 *   from the start while the rest downloads. The player never opens
 *   the `.part` directly (FR-3.11-06): the caller copies the prefix
 *   to a temp preview file ([PreviewGate.prefixSnapshot]) and plays
 *   THAT. A non-sequential RUNNING download has holes, so it is
 *   blocked until it finishes.
 * - Anything else (QUEUED / PAUSED / FAILED / …) → blocked.
 *
 * Preview never modifies the file (FR-3.11-04): the snapshot is a
 * copy, and the player opens it read-only.
 */
sealed interface PreviewDecision {
    /** Play this URI (a published file). */
    data class Allowed(val uri: String) : PreviewDecision
    /**
     * Play the contiguous prefix: the caller copies it from [partPath]
     * to a temp file ([PreviewGate.prefixSnapshot]) and plays the copy
     * — the player never opens the `.part` directly.
     */
    data class AllowedPrefix(val partPath: String) : PreviewDecision
    /** Blocked, with the reason shown to the user. */
    data class Blocked(val reason: String) : PreviewDecision
}

object PreviewGate {
    const val REASON_VERIFYING: String = "Still verifying — preview opens when the check finishes."
    const val REASON_PUBLISHING: String = "Still publishing — preview opens when the file is ready."
    const val REASON_NOT_SEQUENTIAL: String = "This download is not sequential — preview opens when it finishes."
    const val REASON_NOT_STARTED: String = "Nothing to preview yet."

    fun decide(
        status: DownloadStatus,
        sequential: Boolean,
        publishedUri: String?,
        destination: String?,
        partPath: String,
    ): PreviewDecision {
        return when (status) {
            DownloadStatus.VERIFYING -> PreviewDecision.Blocked(REASON_VERIFYING)
            DownloadStatus.PUBLISHING -> PreviewDecision.Blocked(REASON_PUBLISHING)
            DownloadStatus.COMPLETED -> {
                // The finished file — never the .part.
                val uri = publishedUri ?: destination
                if (uri == null) PreviewDecision.Blocked(REASON_NOT_STARTED)
                else PreviewDecision.Allowed(uri)
            }
            DownloadStatus.RUNNING -> {
                if (!sequential) return PreviewDecision.Blocked(REASON_NOT_SEQUENTIAL)
                // The caller copies the prefix to a temp file and plays
                // that; the decision carries the .part path only as the
                // copy SOURCE, never as the play URI.
                PreviewDecision.AllowedPrefix(partPath)
            }
            else -> PreviewDecision.Blocked(REASON_NOT_STARTED)
        }
    }

    /**
     * The contiguous downloaded prefix, in bytes: walk the segments
     * in byte order from 0 while each is fully downloaded; stop at
     * the first gap. A single-stream download has one segment.
     */
    fun contiguousPrefixBytes(segments: List<SegmentEntity>): Long {
        var prefix = 0L
        for (segment in segments.sortedBy { it.startByte }) {
            if (segment.startByte != prefix) break
            val endExclusive = segment.endByte?.plus(1) ?: return prefix
            val length = endExclusive - segment.startByte
            if (segment.downloadedBytes < length) break
            prefix = endExclusive
        }
        return prefix
    }

    /**
     * Copies the contiguous prefix of the `.part` file to a temp
     * preview file (the player plays the copy, never the `.part`
     * directly). Returns null when there is nothing to copy.
     */
    fun prefixSnapshot(partFile: File, segments: List<SegmentEntity>, tempDir: File): File? {
        val prefix = contiguousPrefixBytes(segments)
        if (prefix <= 0) return null
        tempDir.mkdirs()
        val snapshot = File(tempDir, "preview-${partFile.nameWithoutExtension}.tmp")
        partFile.inputStream().use { input ->
            snapshot.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var left = prefix
                while (left > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    left -= read
                }
            }
        }
        return snapshot
    }
}
