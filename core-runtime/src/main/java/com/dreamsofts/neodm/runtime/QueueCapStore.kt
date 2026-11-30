package com.dreamsofts.neodm.runtime

/**
 * Queue data-cap store (Phase 3.5, contracts §5.4, data-model.md §1.1).
 *
 * The read side of the `queues` cap columns (`capEnabled`, `capBytes`,
 * `capHours`, `capPeriodStartMs`, `capBytesUsed`). The write side lives
 * in the checkpoint transaction itself
 * ([com.dreamsofts.neodm.data.checkpointSegmentsTx]) — accounting
 * counts bytes the engine actually wrote, in the same transaction as
 * the checkpoint that records them, never in a second write.
 *
 * The engine holds this nullable: null = no cap support wired (engines
 * built before 3.5, and tests that do not construct one) — the cap
 * path no-ops and no download ever parks for a limit.
 */
interface QueueCapStore {
    /** The queue's cap as it stands now, or null when no cap applies. */
    suspend fun capFor(queueId: Long): QueueCap?

    /** True when the queue's cap is spent in the current period. */
    suspend fun isCapSpent(queueId: Long, nowMs: Long): Boolean
}

/** One queue's data cap, as read from the `queues` row. */
data class QueueCap(
    val queueId: Long,
    val capEnabled: Boolean,
    /** Cap size in bytes per period; null = no cap value set. */
    val capBytes: Long?,
    /** Period length in hours; null = no cap value set. */
    val capHours: Long?,
    /** Start of the current accounting period; null = period not started. */
    val capPeriodStartMs: Long?,
    /** Bytes actually written in the current period. */
    val capBytesUsed: Long,
) {
    /** End of the current cap period, or null when no period started. */
    fun periodEndMs(): Long? {
        val hours = capHours ?: return null
        val start = capPeriodStartMs ?: return null
        return start + hours * 3_600_000L
    }

    /** Mirrors [com.dreamsofts.neodm.downloads.SchedulerEngine.capSpent]. */
    fun isSpent(nowMs: Long): Boolean {
        if (!capEnabled) return false
        val bytes = capBytes ?: return false
        val hours = capHours ?: return false
        val start = capPeriodStartMs ?: return false
        if (bytes <= 0 || hours <= 0) return false
        val end = start + hours * 3_600_000L
        if (nowMs >= end) return false
        return capBytesUsed >= bytes
    }
}
