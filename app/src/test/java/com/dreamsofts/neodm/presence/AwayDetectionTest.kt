package com.dreamsofts.neodm.presence

import com.dreamsofts.neodm.network.SpeedLimiter
import com.dreamsofts.neodm.runtime.AwayEvaluator
import com.dreamsofts.neodm.runtime.PresenceProvider
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Away-detection tests (Phase 3.7, SC-3.7.1, T055).
 *
 * Plain-JVM tests: the pure [AwayEvaluator] rule, and the limiter
 * behaviour it drives — with the toggle OFF the cap never lifts (an
 * acquire at 1 byte/s for 1 MiB is still parked after 500 ms), and
 * with the toggle ON + away the same acquire returns at once. The
 * margins are orders of magnitude wide (a capped 1 MiB acquire would
 * take ~11 days), so the legs are not timing-flaky.
 */
class AwayDetectionTest {

    private class FakePresence(present: Boolean) : PresenceProvider {
        private val flow = MutableStateFlow(present)
        override val isPresent: StateFlow<Boolean> = flow
        fun setPresent(value: Boolean) {
            flow.value = value
        }
    }

    @Test
    fun `screen off is away`() {
        assertTrue(AwayEvaluator.isAway(false, 1, 0L, 60_000L))
    }

    @Test
    fun `one minute without interaction is away, 59 seconds is not`() {
        assertFalse(AwayEvaluator.isAway(true, 1, 0L, 59_999L))
        assertTrue(AwayEvaluator.isAway(true, 1, 0L, 60_000L))
        assertTrue(AwayEvaluator.isAway(true, 1, 0L, 300_000L))
    }

    @Test
    fun `app in background is away even with the screen on`() {
        assertTrue(AwayEvaluator.isAway(true, 0, 0L, 0L))
    }

    @Test
    fun `screen on, foreground, recent interaction is present`() {
        assertFalse(AwayEvaluator.isAway(true, 1, 10_000L, 10_500L))
    }

    @Test
    fun `toggle off never lifts the cap`() {
        val presence = FakePresence(false) // away
        val limiter = SpeedLimiter(presence) { false } // toggle OFF
        limiter.setGlobalRate(1) // 1 byte/s — a capped acquire is ~forever
        val active = AtomicBoolean(true)
        val done = CountDownLatch(1)
        var thrown: Throwable? = null
        val thread = Thread {
            try {
                limiter.acquire(1L, 1_000_000, { active.get() }, null)
            } catch (t: Throwable) {
                thrown = t
            } finally {
                done.countDown()
            }
        }
        thread.start()
        assertFalse("toggle OFF + away must still throttle", done.await(500, TimeUnit.MILLISECONDS))
        active.set(false) // unwind the parked acquire
        assertTrue(done.await(2, TimeUnit.SECONDS))
        thread.join(2_000)
        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `toggle on plus away lifts the cap at once`() {
        val presence = FakePresence(false) // away
        val limiter = SpeedLimiter(presence) { true } // toggle ON
        limiter.setGlobalRate(1)
        val started = System.nanoTime()
        limiter.acquire(1L, 1_000_000, { true }, null)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("bypassed acquire must return at once, took ${elapsedMs}ms", elapsedMs < 500)
    }
}
