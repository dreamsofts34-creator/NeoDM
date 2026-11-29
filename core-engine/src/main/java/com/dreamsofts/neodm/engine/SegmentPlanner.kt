package com.dreamsofts.neodm.engine

/**
 * One byte range of a download (contract `segment-planner.md`).
 *
 * @property segmentIndex 0..N-1
 * @property startByte inclusive
 * @property endByteExclusive exclusive; the last segment ends at totalBytes.
 *   The stored Room `endByte` is the inclusive `endByteExclusive - 1`
 *   (spec FR-003).
 */
data class PlannedSegment(
    val segmentIndex: Int,
    val startByte: Long,
    val endByteExclusive: Long,
) {
    val lengthBytes: Long get() = endByteExclusive - startByte
}

/**
 * A segment as the steal decision sees it (contract
 * `dynamic-resplitting.md` §1). `id` is the Room row id.
 *
 * @property liveDownloadedBytes in-memory downloaded bytes (handle
 *   value, NOT the Room checkpoint).
 */
data class SplitCandidate(
    val id: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByteExclusive: Long,
    val liveDownloadedBytes: Long,
) {
    /** Not yet downloaded: [startByte + liveDownloadedBytes, endByteExclusive). */
    val remainingBytes: Long get() = endByteExclusive - startByte - liveDownloadedBytes
}

/**
 * Pure-Kotlin segment planner (spec FR-001–FR-003, FR-008, FR-009).
 *
 * No Android APIs, no network access, no UI — deterministic and
 * JVM-unit-testable. Builds the initial segment table for a download;
 * it never re-splits (dynamic re-splitting / work-stealing is Phase 2.2).
 */
object SegmentPlanner {
    /** Minimum segment size, FR-009. */
    const val MIN_SEGMENT_BYTES: Long = 1L * 1024 * 1024

    /** Minimum file size that splits at all, FR-008 (= 2 × MIN_SEGMENT_BYTES). */
    const val MIN_SPLIT_BYTES: Long = 2L * 1024 * 1024

    /**
     * Builds the initial segment table, or returns emptyList() when the file
     * must stay single-stream: [totalBytes] < MIN_SPLIT_BYTES, or the
     * effective segment count is 1 (requestedConnections == 1, or the
     * 1 MiB floor caps it at 1). Never returns a 1-segment table.
     * Requires totalBytes > 0 and requestedConnections >= 1.
     * Effective segment count = min(requestedConnections, totalBytes / MIN_SEGMENT_BYTES),
     * always >= 2 when a table is returned. First N-1 segments are exactly
     * floor(totalBytes / N) bytes; the last takes the remainder.
     */
    fun plan(totalBytes: Long, requestedConnections: Int): List<PlannedSegment> {
        require(totalBytes > 0) { "totalBytes must be > 0, got $totalBytes" }
        require(requestedConnections >= 1) { "requestedConnections must be >= 1, got $requestedConnections" }
        if (totalBytes < MIN_SPLIT_BYTES) return emptyList()
        val effective = minOf(requestedConnections.toLong(), totalBytes / MIN_SEGMENT_BYTES).toInt()
        if (effective <= 1) return emptyList()
        val base = totalBytes / effective
        return (0 until effective).map { i ->
            val start = i * base
            val end = if (i == effective - 1) totalBytes else (i + 1) * base
            PlannedSegment(segmentIndex = i, startByte = start, endByteExclusive = end)
        }
    }

    /**
     * First-half length for a split of [remainingBytes], or null when the
     * remainder must not be split: remaining < 2 * MIN_SEGMENT_BYTES.
     * First half is floor(remaining / 2); the second half takes the extra
     * byte on odd remainders (spec FR-003).
     */
    fun splitFirstHalfBytes(remainingBytes: Long): Long? =
        if (remainingBytes < MIN_SPLIT_BYTES) null else remainingBytes / 2

    /**
     * The victim: largest remainingBytes; tie → lowest Room `id`
     * (spec FR-016, deterministic). Candidates with remainingBytes <
     * 2 * MIN_SEGMENT_BYTES are not eligible; returns null when none is.
     */
    fun pickVictim(candidates: List<SplitCandidate>, sequential: Boolean = false): SplitCandidate? {
        // Phase 3.11 (FR-3.11-05, T079): sequential mode never steals --
        // the segments fill in order, so a slow head segment is never
        // helped by splitting its tail (that is the speed cost the
        // toggle states).
        if (sequential) return null
        return candidates.filter { it.remainingBytes >= 2 * MIN_SEGMENT_BYTES }
            .minWithOrNull(
                compareByDescending<SplitCandidate> { it.remainingBytes }.thenBy { it.id },
            )
    }

    /**
     * Coverage invariant for split tables: sort by startByte, then
     * contiguous, non-overlapping, covering [0, totalBytes) exactly once;
     * every segment >= MIN_SEGMENT_BYTES; segment indices unique.
     * (Unlike `validate()`, index order is NOT byte order here.)
     */
    fun validateSplitTable(segments: List<PlannedSegment>, totalBytes: Long): Boolean {
        if (segments.isEmpty()) return false
        if (segments.map { it.segmentIndex }.toSet().size != segments.size) return false
        val sorted = segments.sortedBy { it.startByte }
        if (sorted.first().startByte != 0L) return false
        if (sorted.last().endByteExclusive != totalBytes) return false
        for (i in sorted.indices) {
            val segment = sorted[i]
            if (segment.lengthBytes < MIN_SEGMENT_BYTES) return false
            if (i > 0 && segment.startByte != sorted[i - 1].endByteExclusive) return false
        }
        return true
    }

    /**
     * Coverage invariant for RANGE plans only: contiguous, non-overlapping,
     * covers [0, totalBytes) exactly once; every segment >= MIN_SEGMENT_BYTES.
     * Used by the randomized simulation tests after every step.
     * Scope (Repair round 2): this function validates RANGE tables, not the
     * STREAM decision. When [expectedStream] is true (the scenario's
     * effective connection count is 1, so plan() correctly returned
     * emptyList()), an empty list is VALID and a non-empty list is invalid.
     * When [expectedStream] is false, an empty list is valid only for
     * totalBytes < MIN_SPLIT_BYTES (the by-size STREAM case) and invalid
     * for totalBytes >= MIN_SPLIT_BYTES (a splittable file with no table
     * is a bug). Callers must pass the scenario's expectedStream; the
     * default (false) preserves the by-size rule for callers that only
     * test RANGE scenarios.
     */
    fun validate(
        segments: List<PlannedSegment>,
        totalBytes: Long,
        expectedStream: Boolean = false,
    ): Boolean {
        if (segments.isEmpty()) {
            if (totalBytes < MIN_SPLIT_BYTES) return true
            return expectedStream
        }
        if (expectedStream) return false
        // A RANGE table always has >= 2 segments (never a 1-segment table).
        if (segments.size < 2) return false
        if (segments[0].startByte != 0L) return false
        if (segments.last().endByteExclusive != totalBytes) return false
        for (i in segments.indices) {
            val segment = segments[i]
            if (segment.segmentIndex != i) return false
            if (segment.lengthBytes < MIN_SEGMENT_BYTES) return false
            if (i > 0 && segment.startByte != segments[i - 1].endByteExclusive) return false
        }
        return true
    }
}
