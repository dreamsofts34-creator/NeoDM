package com.dreamsofts.neodm.harness

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * RFC 9110 single-range parsing + `If-Range` handling (data-model.md §3,
 * research.md Decision 11). Ktor's `PartialContent` plugin is deliberately
 * NOT used: scenarios need per-scenario deviations (ignore Range, 416,
 * weak ETag) that a generic plugin would fight.
 */
object RangeSupport {

    /** Inclusive byte range. */
    data class ByteRange(val start: Long, val endInclusive: Long) {
        val length: Long get() = endInclusive - start + 1
    }

    sealed interface RangeDecision {
        /** No Range (or an ignorable one): serve the full body, 200. */
        object Full : RangeDecision
        /** Serve this slice, 206. */
        data class Serve(val range: ByteRange) : RangeDecision
        /** Out of range: 416 + `Content-Range: bytes * / <size>`. */
        object NotSatisfiable : RangeDecision
    }

    fun strongEtag(size: Long, generation: Int): String = "\"$size-$generation\""

    fun weakEtag(size: Long, generation: Int): String = "W/\"$size-$generation\""

    /**
     * Parses a `Range` header against a file of [size] bytes.
     * - `bytes=<start>-<end>`, `bytes=<start>-` (open-ended),
     *   `bytes=-<suffix>` (suffix) are supported.
     * - Multiple ranges, malformed values, or a non-`bytes` unit are
     *   ignored (→ [RangeDecision.Full], per RFC 9110 §14.1.2: a server
     *   MAY ignore a Range it cannot satisfy as written).
     * - A satisfiable start beyond the end of the file (or start > end)
     *   is [RangeDecision.NotSatisfiable] (→ 416).
     */
    fun parseRange(header: String?, size: Long): RangeDecision {
        if (header == null) return RangeDecision.Full
        val value = header.trim()
        if (!value.startsWith("bytes=")) return RangeDecision.Full
        val spec = value.removePrefix("bytes=").trim()
        // Single-range only: multiple ranges are ignored, not served.
        if (',' in spec) return RangeDecision.Full
        val dash = spec.indexOf('-')
        if (dash < 0) return RangeDecision.Full
        val startText = spec.substring(0, dash).trim()
        val endText = spec.substring(dash + 1).trim()
        return try {
            when {
                startText.isEmpty() && endText.isEmpty() -> RangeDecision.Full
                startText.isEmpty() -> {
                    // Suffix range: last N bytes.
                    val suffix = endText.toLong()
                    if (suffix <= 0) return RangeDecision.Full
                    val start = maxOf(0L, size - suffix)
                    RangeDecision.Serve(ByteRange(start, size - 1))
                }
                endText.isEmpty() -> {
                    val start = startText.toLong()
                    if (start < 0 || start >= size) return RangeDecision.NotSatisfiable
                    RangeDecision.Serve(ByteRange(start, size - 1))
                }
                else -> {
                    val start = startText.toLong()
                    val end = endText.toLong()
                    if (start < 0 || end < start) return RangeDecision.NotSatisfiable
                    if (start >= size) return RangeDecision.NotSatisfiable
                    RangeDecision.Serve(ByteRange(start, minOf(end, size - 1)))
                }
            }
        } catch (_: NumberFormatException) {
            RangeDecision.Full
        }
    }

    /**
     * `If-Range` gate (RFC 9110 §13.1.2): returns true when the Range may
     * be honored. A strong ETag matching the current generation honors it;
     * a weak validator (`W/"..."`) or a stale generation must NOT be used
     * for range requests (→ 200 full). An HTTP-date honors the range only
     * when it is at or after [lastModified]. An unparseable value is
     * ignored (range honored).
     */
    fun ifRangeAllows(
        ifRange: String?,
        currentStrongEtag: String,
        lastModified: Instant,
    ): Boolean {
        if (ifRange == null) return true
        val value = ifRange.trim()
        if (value.isEmpty()) return true
        if (value.startsWith("W/")) return false // weak validator: never honors a range
        if (value.startsWith("\"")) return value == currentStrongEtag
        return try {
            val date = DateTimeFormatter.RFC_1123_DATE_TIME
                .withLocale(Locale.US)
                .withZone(ZoneOffset.UTC)
                .parse(value, Instant::from)
            !date.isBefore(lastModified)
        } catch (_: Exception) {
            true
        }
    }

    /** Formats an [Instant] as an HTTP-date for `Last-Modified`. */
    fun httpDate(instant: Instant): String =
        DateTimeFormatter.RFC_1123_DATE_TIME
            .withLocale(Locale.US)
            .withZone(ZoneOffset.UTC)
            .format(instant)
}
