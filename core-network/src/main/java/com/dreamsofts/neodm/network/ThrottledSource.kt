package com.dreamsofts.neodm.network

import okio.Buffer
import okio.ForwardingSource
import okio.Source

/**
 * Throttling response source (Phase 2.5, contracts §1.2–§1.3/§1.5/§1.7,
 * research Decision 2.5-1). Wraps the response `Source` at the engine's
 * read sites; the probe is never wrapped and the verify+publish pass reads
 * from disk, so neither is throttled.
 *
 * Post-acquire accounting: the delegate is read first, then tokens are
 * acquired for the bytes actually returned — never for the requested buffer
 * size, so short reads and EOF are never over-charged. While the worker is
 * parked in the wait it stops reading, TCP flow control backs the server
 * off, and progress/file writes proceed at the cap — the throttling is
 * real, not cosmetic.
 *
 * The wait parks in ≤100 ms slices inside [SpeedLimiter.acquire]; every
 * slice invokes [onWaitSlice] (the engine advances the segment handle's
 * `throttleWaitAtMs` there, so the stall watchdog sees a throttled worker
 * as alive — contracts §1.7) and checks [isActive] (a cancelled wait
 * throws within one slice). Closes with the delegate.
 */
class ThrottledSource(
    delegate: Source,
    private val limiter: SpeedLimiter,
    private val downloadId: Long,
    /** Liveness predicate, checked every wait slice; the engine passes the worker job's `isActive`. */
    private val isActive: () -> Boolean,
    /** Invoked on every wait slice; the engine advances `throttleWaitAtMs` here. */
    private val onWaitSlice: (() -> Unit)? = null,
) : ForwardingSource(delegate) {

    override fun read(sink: Buffer, byteCount: Long): Long {
        val n = super.read(sink, byteCount)
        if (n > 0) {
            // Post-acquire: charge only the bytes actually delivered.
            val bytes = n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            limiter.acquire(downloadId, bytes, isActive, onWaitSlice)
        }
        return n
    }
}
