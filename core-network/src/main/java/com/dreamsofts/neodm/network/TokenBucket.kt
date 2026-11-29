package com.dreamsofts.neodm.network

import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException

/**
 * Token bucket (Phase 2.5, contracts §1.4–§1.6, research Decisions 2.5-2 /
 * 2.5-4). Pure Kotlin, no Android imports, unit-testable on the JVM.
 *
 * Rules:
 * - Capacity = max(rate, 32 KiB); refill from [System.nanoTime] (monotonic,
 *   immune to wall-clock jumps); fractional token balance (`Double`).
 * - A rate change keeps existing tokens and recomputes capacity from the
 *   new rate (tokens are clamped down to the new capacity when it shrinks).
 * - Rate 0 = unlimited: [acquire] returns at once, no queue, no wait.
 * - Fairness is FIFO + chunk-sized acquires: waiting workers are served in
 *   arrival order, each acquire is for at most one read chunk (≤8 KiB), so
 *   no worker waits indefinitely while others acquire.
 * - [acquire] is BLOCKING, not suspending: it parks the calling worker
 *   thread in slices of at most 100 ms (contract §1.5). This is deliberate
 *   — the engine read loops already block in `Source.read`, and a parked
 *   worker is a worker doing no work. A suspending acquire would need
 *   `runBlocking` inside `ThrottledSource.read`, which is worse.
 * - Every slice checks [isActive] and invokes [onWaitSlice]: a cancelled
 *   wait throws [CancellationException] within one slice (~100 ms), and the
 *   heartbeat callback (the engine's `throttleWaitAtMs` update) runs once
 *   per slice. The caller MUST pass a real liveness predicate in
 *   production (the worker job's `isActive`); without one a cancelled wait
 *   cannot be interrupted early.
 *
 * Thread safety: all mutable state is guarded by [lock]; waiters park with
 * `Object.wait` and are woken with `notifyAll` on token-taking and rate
 * changes. Every wait is time-bounded (≤100 ms), so a missed notify can
 * only delay a waiter by one slice, never deadlock it.
 */
class TokenBucket(initialRateBytesPerSec: Long) {

    companion object {
        /** One second of tokens at the cap, never less than one chunk's headroom. */
        const val MIN_CAPACITY_BYTES: Long = 32L * 1024

        /** Longest single park slice (contract §1.5). */
        const val MAX_WAIT_SLICE_MS: Long = 100
    }

    /**
     * Monitor for all mutable state. Typed as `java.lang.Object` (not
     * Kotlin `Any`) so `wait`/`notifyAll` resolve — Kotlin hides them on
     * `Any`.
     */
    private val lock = java.lang.Object()

    /** Current cap, bytes/sec. 0 = unlimited. Guarded by [lock]. */
    private var rateBytesPerSec: Long = initialRateBytesPerSec.coerceAtLeast(0)

    /** max(rate, 32 KiB). Guarded by [lock]. */
    private var capacityBytes: Long = computeCapacity(rateBytesPerSec)

    /** Fractional balance. Guarded by [lock]. Starts full (the documented 32 KiB burst). */
    private var tokens: Double = capacityBytes.toDouble()

    /** Last refill instant. Guarded by [lock]. */
    private var lastRefillNanos: Long = System.nanoTime()

    /** FIFO wait queue, arrival order. Guarded by [lock]. */
    private val waitQueue = ArrayDeque<Waiter>()

    /** One waiter in the FIFO queue (identity equality — never two alike). */
    private class Waiter

    /** Current cap, bytes/sec. 0 = unlimited. */
    fun currentRateBytesPerSec(): Long = synchronized(lock) { rateBytesPerSec }

    /** Current capacity, bytes. */
    fun currentCapacityBytes(): Long = synchronized(lock) { capacityBytes }

    /**
     * Swaps the rate live. Existing tokens are kept (clamped down only when
     * the new capacity is smaller); the next acquire uses the new rate.
     * Wakes all waiters so a rate increase is picked up at once.
     */
    fun setRate(newRateBytesPerSec: Long) {
        synchronized(lock) {
            refillLocked()
            rateBytesPerSec = newRateBytesPerSec.coerceAtLeast(0)
            capacityBytes = computeCapacity(rateBytesPerSec)
            if (tokens > capacityBytes) tokens = capacityBytes.toDouble()
            lock.notifyAll()
        }
    }

    /**
     * Advances the refill clock without spending tokens (Phase 2
     * combined-gate fix for US-5.4). [SpeedLimiter] calls this for every
     * bypassed acquire: while the full-speed-when-away bypass is active
     * no tokens are consumed, so without a refresh the first acquire
     * after the user returns would credit the whole away duration (up
     * to a full capacity burst) and the cap would not bind again at
     * once. Refreshing spends nothing and keeps the balance where
     * steady flow left it (~empty); it never overfills (clamped to
     * capacity) and never disturbs queued waiters (no notify: no
     * waiter can be queued while its acquire is bypassed).
     */
    fun refresh() {
        synchronized(lock) { refillLocked() }
    }

    /**
     * Blocks until [bytes] tokens are available, then spends them.
     * Returns at once when the bucket is unlimited (rate 0) or [bytes] is 0.
     * Serves waiters FIFO: a waiter takes tokens only when it is at the head
     * of the queue and the balance covers the request.
     *
     * @param isActive liveness predicate, checked every slice; false throws
     *   [CancellationException]. The engine passes the worker job's
     *   `isActive` here — a cancelled wait must end within one slice.
     * @param onWaitSlice invoked once per park slice (≤100 ms), after the
     *   wait: the engine advances `throttleWaitAtMs` here, so the stall
     *   watchdog sees a throttled worker as alive.
     */
    fun acquire(
        bytes: Int,
        isActive: () -> Boolean,
        onWaitSlice: (() -> Unit)? = null,
    ) {
        require(bytes >= 0) { "bytes must be >= 0, was $bytes" }
        if (bytes == 0) return
        if (currentRateBytesPerSec() <= 0) return
        val me = Waiter()
        synchronized(lock) { waitQueue.addLast(me) }
        try {
            while (true) {
                val took = synchronized(lock) {
                    refillLocked()
                    if (waitQueue.firstOrNull() === me && tokens >= bytes) {
                        tokens -= bytes
                        waitQueue.removeFirst()
                        lock.notifyAll()
                        true
                    } else {
                        false
                    }
                }
                if (took) return
                if (!isActive()) {
                    throw CancellationException("throttle wait cancelled")
                }
                synchronized(lock) {
                    // Time-bounded park: at most 100 ms, or the time until
                    // the balance covers the request when this waiter is at
                    // the head. A notify (token taken, rate changed) wakes
                    // it early; a missed notify costs at most one slice.
                    val sliceMs = sliceMsLocked(me, bytes)
                    lock.wait(sliceMs)
                }
                onWaitSlice?.invoke()
                if (!isActive()) {
                    throw CancellationException("throttle wait cancelled")
                }
            }
        } finally {
            synchronized(lock) {
                val wasHead = waitQueue.firstOrNull() === me
                if (waitQueue.remove(me) && wasHead) {
                    lock.notifyAll()
                }
            }
        }
    }

    private fun computeCapacity(rateBytesPerSec: Long): Long =
        maxOf(rateBytesPerSec, MIN_CAPACITY_BYTES)

    /** Refills from elapsed monotonic time, capped at capacity. Callers must hold [lock]. */
    private fun refillLocked() {
        val now = System.nanoTime()
        val elapsedNanos = now - lastRefillNanos
        if (elapsedNanos > 0 && rateBytesPerSec > 0) {
            tokens = minOf(
                capacityBytes.toDouble(),
                tokens + elapsedNanos / 1e9 * rateBytesPerSec,
            )
        }
        lastRefillNanos = now
    }

    /**
     * Park length for [waiter]: when it is at the head, only until the
     * balance covers the request (still capped at 100 ms); otherwise a full
     * 100 ms slice — it wakes early on a notify when the head leaves.
     * Callers must hold [lock].
     */
    private fun sliceMsLocked(waiter: Waiter, bytes: Int): Long {
        if (waitQueue.firstOrNull() === waiter && rateBytesPerSec > 0) {
            val deficit = bytes - tokens
            if (deficit <= 0) return 1L
            return minOf(
                MAX_WAIT_SLICE_MS,
                maxOf(1L, (deficit / rateBytesPerSec * 1000).toLong()),
            )
        }
        return MAX_WAIT_SLICE_MS
    }
}
