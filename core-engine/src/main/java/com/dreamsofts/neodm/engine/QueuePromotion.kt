package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity

/**
 * Phase 3.4 queue promotion (T034, FR-3.4-01/02/03, contracts §4).
 *
 * A queue is the database query `status = QUEUED AND queueId = ? ORDER BY
 * priority DESC, createdAt ASC` — there is no in-memory queue list anywhere.
 * Promotion is the only place concurrency is enforced (contracts §4.2):
 * counting RUNNING rows after the fact is not enforcement.
 *
 * The decision itself is pure ([nextToStart]) so the combined gate can prove
 * it without the engine; [EngineImpl] owns the Room reads, the live-handle
 * union, and the `startWorker` calls.
 *
 * Effective-cap decision (plan §3 chunk 4, recorded): the cap is
 * `min(queue.maxConcurrent, deviceProfile.parallelFiles)`. Both caps exist
 * and the tier knob is documented as a queue cap; the min is the consistent
 * reading. Consequence: the SC-3.4.1 "exactly 4 run" leg runs on a HIGH-tier
 * kit profile (`parallelFiles` 4) — on MID (3) the tier cap binds below the
 * queue default and the UI shows the effective cap, not 4.
 *
 * A row with a `null` queueId is Main: the v3→v4 migration backfills NULL to
 * Main (data-model §1.2), and until the migration lands every row is Main
 * by definition. The cap provider returns null while no queue row is
 * readable, and the spec default (4) applies — never an invented number.
 */
object QueuePromotion {

    /** Default per-queue concurrency (FR-3.4-02) when no queue row is readable. */
    const val DEFAULT_MAX_CONCURRENT = 4

    /** Per-queue concurrency range (FR-3.4-02). */
    const val MIN_MAX_CONCURRENT = 1
    const val MAX_MAX_CONCURRENT = 8

    /**
     * The effective run cap for one queue: the queue's own cap clamped to
     * its 1–8 range, then bounded by the device tier's parallel-files knob.
     * The result is at least 1 — a queue always runs one file at a time.
     */
    fun effectiveCap(queueMaxConcurrent: Int?, parallelFiles: Int): Int {
        val queueCap = (queueMaxConcurrent ?: DEFAULT_MAX_CONCURRENT)
            .coerceIn(MIN_MAX_CONCURRENT, MAX_MAX_CONCURRENT)
        return minOf(queueCap, parallelFiles).coerceAtLeast(1)
    }

    /**
     * Pure promotion decision (contracts §4.2, FR-3.4-03).
     *
     * @param queuedOrdered QUEUED rows for one queue, ideally in
     *   `ORDER BY priority DESC, createdAt ASC` (the FR-3.4-03 query).
     *   The decision sorts defensively by that same order, so an
     *   unordered caller gets the same result as the Room query —
     *   priority first, oldest first within a priority.
     * @param runningCount RUNNING rows + live worker handles for the queue
     *   (the caller unions both — a worker registers its handle before its
     *   row reaches RUNNING, so the row count alone lags a burst).
     * @param effectiveCap the cap from [effectiveCap].
     * @param nowMs the caller's clock; rows with a future `nextRetryAt`
     *   are never promotable (the 2.4 `ready()` rule, replicated here —
     *   plan chunk 6, T039 rule 2). A null `nextRetryAt` is due.
     * @return the ids to start, in queue order, never more than the free slots.
     */
    fun nextToStart(
        queuedOrdered: List<DownloadEntity>,
        runningCount: Int,
        effectiveCap: Int,
        nowMs: Long,
    ): List<Long> {
        val slots = effectiveCap - runningCount
        if (slots <= 0) return emptyList()
        return queuedOrdered
            .sortedWith(compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt })
            .filter { (it.nextRetryAt ?: 0L) <= nowMs }
            .take(slots)
            .map { it.id }
    }
}
