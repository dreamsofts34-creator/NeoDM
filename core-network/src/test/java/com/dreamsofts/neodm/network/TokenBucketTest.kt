package com.dreamsofts.neodm.network

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.5 (spec 008 T004, contracts §1.4–§1.6): token-bucket unit
 * tests. Timing is asserted with wide bounds (the shared cell is
 * noisy) — every bound separates the correct behaviour from the broken
 * one by at least 2x, never by a few milliseconds.
 *
 * Written now; executed in the combined Phase 2 gate (compile-check
 * only in this chunk).
 */
class TokenBucketTest {

    private val kiB = 1024L

    @Test
    fun `capacity is max of rate and 32 KiB`() {
        assertEquals(32 * kiB, TokenBucket(0).currentCapacityBytes())
        assertEquals(32 * kiB, TokenBucket(1024).currentCapacityBytes())
        assertEquals(32 * kiB, TokenBucket(32 * kiB).currentCapacityBytes())
        assertEquals(64 * kiB, TokenBucket(64 * kiB).currentCapacityBytes())
        assertEquals(1024 * kiB, TokenBucket(1024 * kiB).currentCapacityBytes())
    }

    @Test
    fun `rate 0 is unlimited and returns at once`() {
        val bucket = TokenBucket(0)
        val start = System.nanoTime()
        bucket.acquire(1_000_000, { true })
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("unlimited acquire must return at once, took ${elapsedMs}ms", elapsedMs < 1000)
    }

    @Test
    fun `drained bucket refills at the configured rate`() {
        // 64 KiB/s, starts full (64 KiB). Drain it, then 32 KiB costs
        // ~500 ms of refill.
        val bucket = TokenBucket(64 * kiB)
        bucket.acquire((64 * kiB).toInt(), { true })
        val start = System.nanoTime()
        bucket.acquire((32 * kiB).toInt(), { true })
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("refill of 32 KiB at 64 KiB/s must take ~500 ms, took ${elapsedMs}ms", elapsedMs in 200..2000)
    }

    @Test
    fun `waiters are served first-in first-out`() {
        val bucket = TokenBucket(64 * kiB)
        bucket.acquire((64 * kiB).toInt(), { true }) // drain; tokens 0
        val order = Collections.synchronizedList(mutableListOf<String>())
        val done = CountDownLatch(2)
        val threadA = Thread {
            bucket.acquire((64 * kiB).toInt(), { true })
            order.add("A")
            done.countDown()
        }
        val threadB = Thread {
            bucket.acquire((64 * kiB).toInt(), { true })
            order.add("B")
            done.countDown()
        }
        threadA.start()
        Thread.sleep(100) // A enqueues first, deterministically
        threadB.start()
        assertTrue("both waiters must complete", done.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("A", "B"), order)
    }

    @Test
    fun `live rate change keeps existing tokens and recomputes capacity`() {
        // Full at 64 KiB/s: raising the rate keeps the 64 KiB of tokens
        // (a 64 KiB acquire returns at once) and grows the capacity.
        val bucket = TokenBucket(64 * kiB)
        bucket.setRate(128 * kiB)
        assertEquals(128 * kiB, bucket.currentCapacityBytes())
        assertEquals(128 * kiB, bucket.currentRateBytesPerSec())
        val start = System.nanoTime()
        bucket.acquire((64 * kiB).toInt(), { true })
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("kept tokens must serve the acquire at once, took ${elapsedMs}ms", elapsedMs < 500)
        // Lowering the rate clamps the kept tokens to the new capacity.
        // Test the clamp on a fresh unspent bucket: the 64 KiB of
        // tokens are clamped to 32 KiB, so a 32 KiB acquire returns
        // at once. (Clamping preserves existing tokens, never
        // creates them — the bucket above already spent its tokens
        // on the 64 KiB acquire, so it has nothing left to clamp;
        // the ~996 ms wait that produced is exactly as designed.)
        val fresh = TokenBucket(64 * kiB)
        fresh.setRate(32 * kiB)
        assertEquals(32 * kiB, fresh.currentCapacityBytes())
        val start2 = System.nanoTime()
        fresh.acquire((32 * kiB).toInt(), { true })
        val elapsed2Ms = (System.nanoTime() - start2) / 1_000_000
        assertTrue("clamped tokens must serve the acquire at once, took ${elapsed2Ms}ms", elapsed2Ms < 500)
    }

    @Test
    fun `live rate change governs the next wait`() {
        // Drained at 64 KiB/s, then raised to 4 MiB/s: a 1 MiB acquire
        // now costs ~250 ms, not the ~16 s the old rate would charge.
        val bucket = TokenBucket(64 * kiB)
        bucket.acquire((64 * kiB).toInt(), { true })
        bucket.setRate(4 * 1024 * kiB)
        val start = System.nanoTime()
        bucket.acquire((1024 * kiB).toInt(), { true })
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("1 MiB at 4 MiB/s must take ~250 ms, took ${elapsedMs}ms", elapsedMs in 50..2000)
    }

    @Test
    fun `wait ends with CancellationException when isActive goes false`() {
        val bucket = TokenBucket(64 * kiB)
        bucket.acquire((64 * kiB).toInt(), { true }) // drain; tokens 0
        val active = AtomicBoolean(true)
        val caught = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(1)
        val thread = Thread {
            try {
                bucket.acquire((64 * kiB).toInt(), { active.get() })
            } catch (e: Throwable) {
                caught.set(e)
            } finally {
                done.countDown()
            }
        }
        thread.start()
        Thread.sleep(200) // let the waiter park in a slice
        active.set(false)
        assertTrue("cancelled wait must end promptly", done.await(2, TimeUnit.SECONDS))
        assertTrue(
            "wait must throw CancellationException, threw ${caught.get()}",
            caught.get() is CancellationException,
        )
    }
}
