package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.SegmentEntity

/**
 * Spec 025 G2 (§26): the persisted `Resume` record — 1DM's
 * `com.aspsine.multithreaddownload.util.Resume`, re-implemented in
 * NeoDM's own code.
 *
 * The record is the atomic resume snapshot: the URL to resume from,
 * the per-part byte ranges with their durable offsets, the
 * validators (ETag / Last-Modified) and the temp paths — all in one
 * row, written on every checkpoint and on pause, read on resume when
 * the row's `useDBResume` is on. The engine's normal resume still
 * reads the Room segment table first; the record is the fallback
 * when that table is empty (lost/damaged while the app was dead) —
 * the segment plan is rebuilt from the record instead of
 * re-planning from zero, and a stale record (URL or validators
 * changed) is never trusted.
 *
 * The JSON codec is hand-rolled and strict on purpose: core-engine
 * unit tests run on the JVM, where `org.json` is a stub, and the
 * format is fully ours (the writer below is the only producer). Any
 * input that is not exactly our shape decodes to null — fail-closed,
 * never a fabricated range.
 */
object ResumeStore {

    /** One per-part range inside [ResumeRecord.rangesJson]. */
    data class PartRange(
        val start: Long,
        /** `totalBytes - 1` when known, null for the open-ended last part. */
        val end: Long?,
        /** The segment's durable offset (committed after fsync). */
        val downloaded: Long,
    )

    /** The audio leg's temp path for a row (the `.audio` sidecar next to the `.part` file). */
    fun audioLegPath(partPath: String): String = "$partPath.audio"

    /**
     * Builds the resume snapshot for [row] from its current segments.
     * The URL is the probed final URL when one exists; the temp paths
     * are the `.part` file first, then the audio leg when the row has
     * an audio URI (A/V split). Empty segments produce no ranges —
     * the caller skips writing such a snapshot.
     */
    fun snapshot(row: DownloadEntity, segments: List<SegmentEntity>, nowMs: Long): ResumeRecord {
        val ranges = segments
            .sortedBy { it.segmentIndex }
            .map { PartRange(it.startByte, it.endByte, it.downloadedBytes) }
        val tempPaths = buildList {
            add(row.partPath)
            if (row.audioUri != null) add(audioLegPath(row.partPath))
        }
        return ResumeRecord(
            downloadId = row.id,
            url = row.finalUrl ?: row.url,
            rangesJson = encodeRanges(ranges),
            etag = row.etag,
            lastModified = row.lastModified,
            tempPathsJson = encodeStrings(tempPaths),
            updatedAt = nowMs,
        )
    }

    /**
     * True when [record] is a resume for [row] — same URL and same
     * validators. A stale record (URL changed, ETag / Last-Modified
     * changed) is NEVER trusted: the caller falls back to re-probe /
     * re-plan. Null validators match null (a file with no ETag
     * resumes from a record with no ETag).
     */
    fun isValidFor(record: ResumeRecord, row: DownloadEntity): Boolean =
        record.url == (row.finalUrl ?: row.url) &&
            record.etag == row.etag &&
            record.lastModified == row.lastModified

    /**
     * Rebuilds the segment table from [record] — the ranges the
     * download had when the record was written, with their durable
     * offsets. Returns null when the JSON is malformed or empty
     * (fail-closed: the caller re-plans from scratch). The returned
     * rows carry `id = 0` (Room assigns ids on insert) and PENDING
     * state; a recorded offset past the end of its range is clamped
     * to the range length, never trusted blindly.
     */
    fun restoreSegments(record: ResumeRecord, downloadId: Long): List<SegmentEntity>? {
        val ranges = decodeRanges(record.rangesJson) ?: return null
        if (ranges.isEmpty()) return null
        return ranges.mapIndexed { index, range ->
            val length = range.end?.let { it - range.start + 1 }
            SegmentEntity(
                downloadId = downloadId,
                segmentIndex = index,
                startByte = range.start,
                endByte = range.end,
                downloadedBytes = if (length != null) {
                    range.downloaded.coerceIn(0L, length)
                } else {
                    range.downloaded.coerceAtLeast(0L)
                },
            )
        }
    }

    // ---- JSON codec (strict, hand-rolled; see the class KDoc) ----

    fun encodeRanges(ranges: List<PartRange>): String = buildString {
        append('[')
        ranges.forEachIndexed { i, range ->
            if (i > 0) append(',')
            append("{\"start\":")
            append(range.start)
            append(",\"end\":")
            if (range.end == null) append("null") else append(range.end)
            append(",\"downloaded\":")
            append(range.downloaded)
            append('}')
        }
        append(']')
    }

    fun decodeRanges(json: String): List<PartRange>? {
        val cursor = JsonCursor(json)
        if (!cursor.expect('[')) return null
        val out = mutableListOf<PartRange>()
        cursor.skipWs()
        if (cursor.expect(']')) return out
        while (true) {
            if (!cursor.expect('{')) return null
            val start = cursor.parseKeyLong("start") ?: return null
            if (!cursor.expect(',')) return null
            // "end" may be null (the open-ended last part) or a long.
            if (cursor.parseString() != "end") return null
            if (!cursor.expect(':')) return null
            val end: Long? = if (cursor.parseNull()) null else cursor.parseLong() ?: return null
            if (!cursor.expect(',')) return null
            val downloaded = cursor.parseKeyLong("downloaded") ?: return null
            if (!cursor.expect('}')) return null
            if (start < 0 || downloaded < 0 || (end != null && end < start)) return null
            out += PartRange(start, end, downloaded)
            if (cursor.expect(',')) continue
            if (cursor.expect(']')) break
            return null
        }
        if (!cursor.atEnd()) return null
        return out
    }

    fun encodeStrings(values: List<String>): String = buildString {
        append('[')
        values.forEachIndexed { i, value ->
            if (i > 0) append(',')
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }
        append(']')
    }

    /** Minimal strict JSON cursor for the two shapes above. */
    private class JsonCursor(private val text: String) {
        var pos = 0

        fun skipWs() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        fun atEnd(): Boolean {
            skipWs()
            return pos >= text.length
        }

        fun expect(c: Char): Boolean {
            skipWs()
            if (pos < text.length && text[pos] == c) {
                pos++
                return true
            }
            return false
        }

        fun parseString(): String? {
            skipWs()
            if (pos >= text.length || text[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < text.length) {
                val ch = text[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) return null
                        when (val esc = text[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) return null
                                val code = text.substring(pos, pos + 4).toIntOrNull(16)
                                    ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> {
                        if (ch < ' ') return null
                        sb.append(ch)
                    }
                }
            }
            return null
        }

        fun parseLong(): Long? {
            skipWs()
            val start = pos
            if (pos < text.length && text[pos] == '-') pos++
            var digits = 0
            while (pos < text.length && text[pos].isDigit()) {
                pos++
                digits++
            }
            if (digits == 0) return null
            return text.substring(start, pos).toLongOrNull()
        }

        fun parseNull(): Boolean {
            skipWs()
            if (text.startsWith("null", pos)) {
                pos += 4
                return true
            }
            return false
        }

        /** `"key": <long>` — null when the key or the value is wrong. */
        fun parseKeyLong(key: String): Long? {
            if (parseString() != key) return null
            if (!expect(':')) return null
            return parseLong()
        }
    }
}
