package com.dreamsofts.neodm.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6.1 (spec 011, T035, SC-6.1): pure-policy unit tests for
 * [AdaptiveController]. No I/O, no Room, no real time — the clock is
 * an injected fake (`nowMs` lambda), so the 429 back-off timing is
 * deterministic.
 *
 * - Windowed average: one noisy sample never triggers an add.
 * - Two flat windows block adding (and the reason is recorded).
 * - 429 back-off timing: the count drops, the back-off window is
 *   exact, and adding resumes only after it expires.
 * - Floor of 1 connection, ceiling respected, throughput alone never
 *   lowers the limit (only a 429 does).
 */
class AdaptiveControllerTest {

    private var now = 1_000L
    private fun controller(
        startingCount: Int = 8,
        ceiling: Int = 32,
    ): AdaptiveController = AdaptiveController(
        startingCount = startingCount,
        ceiling = ceiling,
        nowMs = { now },
    )

    @Test
    fun `starts at the given count with the starting reason`() {
        val c = controller(startingCount = 8, ceiling = 32)
        assertEquals(8, c.currentConnections)
        assertEquals(0, c.flatWindows)
        assertEquals(0L, c.backoffUntilMs)
        assertTrue(c.lastDecisionReason.contains("starting at 8"))
        assertTrue(c.mayAddConnection())
    }

    @Test
    fun `one noisy sample never triggers an add`() {
        val c = controller()
        // Warm-up, then a single +8% spike between flat samples. The
        // window is the mean of the last two samples, so the spike
        // moves the windowed average by only +4% — below the 5% bar.
        c.observeThroughput(1_000.0)
        val afterSpike = c.observeThroughput(1_080.0)
        assertEquals(8, c.currentConnections)
        assertTrue(afterSpike is AdaptiveController.Decision.Held)
        val afterFlat = c.observeThroughput(1_000.0)
        assertEquals(8, c.currentConnections)
        assertTrue(afterFlat is AdaptiveController.Decision.Held)
        assertEquals(1_040.0, c.windowThroughput, 0.001)
    }

    @Test
    fun `two flat windows block adding and record the reason`() {
        val c = controller()
        c.observeThroughput(1_000.0)
        c.observeThroughput(1_000.0)
        assertEquals(8, c.currentConnections)
        assertEquals(1, c.flatWindows)
        assertTrue(c.mayAddConnection())
        c.observeThroughput(1_000.0)
        assertEquals(8, c.currentConnections)
        assertEquals(2, c.flatWindows)
        assertFalse(
            "two flat windows must latch the hold",
            c.mayAddConnection(),
        )
        assertTrue(c.lastDecisionReason.contains("flat for 2 window(s)"))
        // A rising window unlatches the hold.
        val rising = c.observeThroughput(1_200.0)
        assertTrue(rising is AdaptiveController.Decision.Added)
        assertEquals(9, c.currentConnections)
        assertEquals(0, c.flatWindows)
        assertTrue(c.mayAddConnection())
    }

    @Test
    fun `rising windows add one connection each up to the ceiling`() {
        val c = controller(startingCount = 8, ceiling = 10)
        c.observeThroughput(1_000.0)
        assertEquals(9, (c.observeThroughput(1_100.0) as AdaptiveController.Decision.Added).count)
        assertEquals(10, (c.observeThroughput(1_250.0) as AdaptiveController.Decision.Added).count)
        // At the ceiling a rising window holds instead of adding.
        val held = c.observeThroughput(1_400.0)
        assertTrue(held is AdaptiveController.Decision.Held)
        assertEquals(10, c.currentConnections)
        assertTrue(c.lastDecisionReason.contains("at ceiling 10"))
        assertFalse(c.mayAddConnection())
    }

    @Test
    fun `429 drops the count and blocks adding until the back-off expires`() {
        val c = controller()
        c.observeThroughput(1_000.0)
        c.observeThroughput(1_100.0)
        assertEquals(9, c.currentConnections)
        val reduced = c.onRateLimited(backoffMs = 5_000L)
        assertTrue(reduced is AdaptiveController.Decision.Reduced)
        assertEquals(8, c.currentConnections)
        assertEquals(1_000L + 5_000L, c.backoffUntilMs)
        assertEquals(0, c.flatWindows)
        assertTrue(c.lastDecisionReason.contains("429: reduced to 8"))
        assertFalse("adding must be blocked during the back-off", c.mayAddConnection(now = 5_999L))
        assertTrue("adding resumes the moment the back-off expires", c.mayAddConnection(now = 6_000L))
        // The curve resets: the first post-429 sample warms up, it does
        // not compare against the pre-429 curve.
        val warm = c.observeThroughput(500.0)
        assertTrue(warm is AdaptiveController.Decision.WarmingUp)
        assertEquals(8, c.currentConnections)
    }

    @Test
    fun `429 back-off defaults to five seconds when the server sends none`() {
        val c = controller()
        c.onRateLimited()
        assertEquals(1_000L + AdaptiveController.DEFAULT_RATE_LIMIT_BACKOFF_MS, c.backoffUntilMs)
        assertEquals(5_000L, AdaptiveController.DEFAULT_RATE_LIMIT_BACKOFF_MS)
    }

    @Test
    fun `count never drops below one no matter how many 429s arrive`() {
        val c = controller(startingCount = 2, ceiling = 32)
        repeat(5) { c.onRateLimited(backoffMs = 1_000L) }
        assertEquals(1, c.currentConnections)
        assertTrue(c.lastDecisionReason.contains("reduced to 1"))
    }

    @Test
    fun `throughput alone never lowers the limit`() {
        val c = controller()
        c.observeThroughput(1_000.0)
        c.observeThroughput(500.0)
        c.observeThroughput(100.0)
        c.observeThroughput(50.0)
        assertEquals(
            "falling throughput holds the count — only a 429 lowers it",
            8,
            c.currentConnections,
        )
        assertTrue(c.flatWindows >= 2)
    }

    @Test
    fun `starting count is clamped to the ceiling and the floor`() {
        assertEquals(32, controller(startingCount = 64, ceiling = 32).currentConnections)
        assertEquals(1, controller(startingCount = 0, ceiling = 32).currentConnections)
    }

    @Test
    fun `every decision carries a one-line reason`() {
        val c = controller()
        val decisions = listOf(
            c.observeThroughput(1_000.0),
            c.observeThroughput(1_100.0),
            c.observeThroughput(1_100.0),
            c.observeThroughput(1_100.0),
            c.onRateLimited(backoffMs = 1_000L),
        )
        assertTrue(decisions.all { it.reason.isNotBlank() && !it.reason.contains('\n') })
        assertTrue(decisions.all { it.count in 1..32 })
        assertEquals(decisions.last().reason, c.lastDecisionReason)
    }
}
