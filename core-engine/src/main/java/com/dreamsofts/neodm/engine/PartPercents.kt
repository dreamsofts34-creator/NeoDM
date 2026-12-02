package com.dreamsofts.neodm.engine

/**
 * Per-part progress percents (spec 025 G2, §26 — 1DM's
 * `DownloadInfo.percents`, a `TreeMap<part, percent>`).
 *
 * Pure Kotlin, no Android — the UI's 8-segment progress bar reads
 * these from [DownloadSummary.perPartPercents] (live, from the worker
 * handle) instead of guessing segment state from the aggregate
 * percent. A part's percent is `downloaded / length`, clamped to
 * 0..1; a part whose length is unknown (open-ended last segment with
 * an unknown total — a stream) is omitted, never fabricated. A DONE
 * part reads 1f even when its length is unknown.
 *
 * The map is keyed by segment index and sorted by it (1DM's TreeMap
 * order) so the bar renders parts left-to-right in download order.
 */
object PartPercents {

    /** One part's progress inputs (durable + live bytes already merged by the caller). */
    data class PartInput(
        val index: Int,
        val startByte: Long,
        val endByte: Long?,
        val downloadedBytes: Long,
        val done: Boolean,
    )

    /**
     * Computes the per-part percents. [totalBytes] is the download's
     * known total (null = unknown / stream); it supplies the length
     * of the open-ended last part. Parts with no computable length
     * are omitted — except DONE parts, which read 1f.
     */
    fun compute(parts: List<PartInput>, totalBytes: Long?): Map<Int, Float> {
        val out = sortedMapOf<Int, Float>()
        for (part in parts) {
            if (part.done) {
                out[part.index] = 1f
                continue
            }
            val length = when {
                part.endByte != null -> part.endByte - part.startByte + 1
                totalBytes != null -> totalBytes - part.startByte
                else -> null
            } ?: continue
            if (length <= 0) continue
            val downloaded = part.downloadedBytes.coerceIn(0, length)
            out[part.index] = (downloaded.toFloat() / length.toFloat()).coerceIn(0f, 1f)
        }
        return out
    }
}
