package com.dreamsofts.neodm.runtime

/**
 * Pooled read buffers (Phase 2.13, contracts §9.2, FR-1302).
 *
 * The hot path allocates nothing per chunk: the engine read loops and
 * `PublishStream.copyWithHash` take their buffer from here, never from
 * a fresh `ByteArray`. The pool is demand-grown (it only ever holds
 * buffers that were actually borrowed) and capped at [maxPooled] idle
 * buffers — a pool bigger than the peak live borrows can never pay for
 * itself, so extra releases are dropped, not retained.
 *
 * A pool miss never fails a download: the caller gets a plain allocation
 * for that read, and the miss is recorded as pressure ([missCount]) —
 * the same signal the pool-size calibration reads in the combined gate.
 * [trim] only ever drops *idle* buffers: a checked-out buffer is never
 * touched, so a trim can never lose downloaded bytes (FR-1305).
 *
 * Thread-safe: workers borrow and release from many threads at once.
 */
class BufferPool(
    /** Size of every pooled buffer (the tier knob: 32/64/128 KiB). */
    val bufferSizeBytes: Int,
    /** Idle-buffer ceiling. Sized by the caller at tier bound + headroom. */
    private val maxPooled: Int,
) {
    private val idle = ArrayDeque<ByteArray>()

    /** Buffers handed out that came from the pool (a reuse, not an allocation). */
    @Volatile
    var reuseCount: Long = 0
        private set

    /**
     * Pool misses: the pool was empty when a buffer was needed, so the
     * caller got a plain allocation for that read. This IS the pressure
     * record — a miss means the pool was too small for the live load.
     */
    @Volatile
    var missCount: Long = 0
        private set

    /** Trims served (one per `onTrimMemory` that reached the pool). */
    @Volatile
    var trimCount: Long = 0
        private set

    /** Buffers currently checked out (borrowed, not yet released). */
    val checkedOut: Int
        get() = synchronized(idle) { outstanding }

    /** Idle buffers held right now. */
    val idleCount: Int
        get() = synchronized(idle) { idle.size }

    private var outstanding: Int = 0

    /** Borrow a buffer: a pooled one when idle stock exists, else a plain allocation. */
    fun acquire(): ByteArray {
        val reused = synchronized(idle) {
            val buf = idle.removeFirstOrNull()
            if (buf != null) {
                outstanding++
                reuseCount++
            }
            buf
        }
        if (reused != null) return reused
        synchronized(idle) {
            outstanding++
            missCount++
        }
        return ByteArray(bufferSizeBytes)
    }

    /**
     * Return a buffer. Only buffers of exactly [bufferSizeBytes] that
     * fit under the idle ceiling are retained; anything else (a plain
     * fallback allocation of the right size is retained too — it IS a
     * usable buffer) is dropped. A wrong-sized buffer is never pooled:
     * pooling it would hand a short buffer to the next reader.
     */
    fun release(buf: ByteArray) {
        synchronized(idle) {
            outstanding--
            if (buf.size == bufferSizeBytes && idle.size < maxPooled) {
                idle.addLast(buf)
            }
        }
    }

    /**
     * Shrink the pool within one trim cycle: drops every idle buffer.
     * Checked-out buffers are untouched — a trim can never lose bytes
     * already read into a live buffer.
     */
    fun trim() {
        synchronized(idle) {
            idle.clear()
            trimCount++
        }
    }
}
