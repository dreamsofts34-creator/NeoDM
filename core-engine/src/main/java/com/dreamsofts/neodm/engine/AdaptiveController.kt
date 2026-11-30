package com.dreamsofts.neodm.engine

import kotlin.math.roundToInt

/**
 * Phase 6.1 (spec 011, FR-611–FR-619; contracts §2): the adaptive
 * connection controller. Pure policy — no I/O, no Room, no Android:
 * measurements in, a connection-count decision + one-line reason out.
 *
 * The supervisor feeds it one throughput sample per progress tick
 * (the engine's tier tick: 250 ms MID) and every 429 / host-limit
 * event; the controller owns the live connection count for the run.
 * The count starts at the `host_history` starting count for the host
 * (the engine passes `HostHistory.startingLimit`, default 8 for an
 * unknown host) and grows by exactly one per rising window, up to the
 * ceiling (the planned segment count — the planner already applied
 * the tier ceiling when it built the segments). It never writes
 * `host_history`: the learned limit moves only by the 2.4/2.6 rules
 * (evidence −1, completion +1), and the controller's decisions apply
 * through the engine's per-run cap, never by editing the row.
 *
 * Decision rules (spec US-6.1):
 * - Windowed average: the window is the mean of the last two samples,
 *   so one noisy sample never triggers an add on its own.
 * - Rising window (windowed average beats the previous by >= 5%):
 *   add one connection (up to the ceiling).
 * - Flat window (gain below 5%): hold. Two consecutive flat windows
 *   latch the hold — [mayAddConnection] stays false until a rising
 *   window arrives.
 * - 429 / host-limit evidence: the live count drops by one (floor 1)
 *   and no new connection opens until the back-off expires. The
 *   back-off is enforced by the 2.4 host gate (`HostWaitRegistry`):
 *   the supervisor records the wait there when it feeds the event, so
 *   a relaunched worker's first request waits in `awaitHostGate`
 *   instead of opening a connection. Throughput alone never lowers
 *   the count — only a 429 does.
 *
 * Thread-safety: segment workers feed throughput concurrently, so
 * every mutation runs under the monitor; the exposed state is
 * `@Volatile` so the supervisor's reads never see a stale count.
 */
class AdaptiveController(
    startingCount: Int,
    private val ceiling: Int,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /** The `host_history` starting count for an unknown host (FR-612). */
        const val DEFAULT_STARTING_COUNT = 8

        /** A run never drops below one connection (FR-617). */
        const val MIN_CONNECTIONS = 1

        /** Flat windows that latch the hold (US-6.1 scenario 2). */
        const val FLAT_WINDOWS_TO_HOLD = 2

        /** A window counts as rising when it beats the previous by this much. */
        const val RISING_GAIN_THRESHOLD = 0.05

        /**
         * Back-off when a 429 carries no `Retry-After`: the 2.4 retry
         * default. The supervisor prefers the server's own `Retry-After`
         * (from the host gate) whenever one was recorded.
         */
        const val DEFAULT_RATE_LIMIT_BACKOFF_MS = 5_000L
    }

    /** One evaluation's outcome: the new live count + the one-line reason. */
    sealed interface Decision {
        val count: Int
        val reason: String
        data class Added(override val count: Int, override val reason: String) : Decision
        data class Held(override val count: Int, override val reason: String) : Decision
        data class Reduced(override val count: Int, override val reason: String) : Decision
        data class WarmingUp(override val count: Int, override val reason: String) : Decision
    }

    /** Live connection count for the run (what the supervisor caps on). */
    @Volatile
    var currentConnections: Int = startingCount.coerceIn(
        MIN_CONNECTIONS,
        ceiling.coerceAtLeast(MIN_CONNECTIONS),
    )
        private set

    /** Windowed average throughput (bytes/s) of the last evaluation. */
    @Volatile
    var windowThroughput: Double = 0.0
        private set

    /** Consecutive flat windows since the last rising one. */
    @Volatile
    var flatWindows: Int = 0
        private set

    /** Epoch ms before which no new connection may open (0 = no back-off). */
    @Volatile
    var backoffUntilMs: Long = 0L
        private set

    /** The one-line reason for the last decision (US-6.1: every decision carries one). */
    @Volatile
    var lastDecisionReason: String = "starting at $currentConnections connections"
        private set

    private val recentSamples = ArrayDeque<Double>(2)
    private var previousWindowAverage: Double? = null

    /**
     * One evaluation window: the run's current aggregate throughput
     * (bytes/s, from the progress tick). Returns the decision taken.
     */
    @Synchronized
    fun observeThroughput(bytesPerSec: Double): Decision {
        if (recentSamples.size == 2) recentSamples.removeFirst()
        recentSamples.addLast(bytesPerSec.coerceAtLeast(0.0))
        val window = recentSamples.average()
        val previous = previousWindowAverage
        windowThroughput = window
        if (previous == null) {
            previousWindowAverage = window
            return Decision.WarmingUp(
                currentConnections,
                "warming up — first window, holding at $currentConnections",
            ).also { lastDecisionReason = it.reason }
        }
        val gain = if (previous <= 0.0) {
            if (window > 0.0) Double.POSITIVE_INFINITY else 0.0
        } else {
            (window - previous) / previous
        }
        previousWindowAverage = window
        return if (gain >= RISING_GAIN_THRESHOLD) {
            flatWindows = 0
            if (currentConnections < ceiling) {
                currentConnections++
                val pct = if (gain.isInfinite()) "large" else "${(gain * 100).roundToInt()}%"
                Decision.Added(
                    currentConnections,
                    "throughput rising +$pct — added 1 connection ($currentConnections)",
                ).also { lastDecisionReason = it.reason }
            } else {
                Decision.Held(
                    currentConnections,
                    "throughput rising but at ceiling $ceiling — holding",
                ).also { lastDecisionReason = it.reason }
            }
        } else {
            flatWindows++
            Decision.Held(
                currentConnections,
                "throughput flat for $flatWindows window(s) — holding at $currentConnections",
            ).also { lastDecisionReason = it.reason }
        }
    }

    /**
     * A 429 / host-limit event: the live count drops by one (floor 1)
     * and the back-off starts. The curve resets — post-429 throughput
     * is not comparable to the pre-429 curve. Returns the decision.
     */
    @Synchronized
    fun onRateLimited(backoffMs: Long = DEFAULT_RATE_LIMIT_BACKOFF_MS): Decision {
        currentConnections = (currentConnections - 1).coerceAtLeast(MIN_CONNECTIONS)
        backoffUntilMs = nowMs() + backoffMs.coerceAtLeast(0)
        flatWindows = 0
        recentSamples.clear()
        previousWindowAverage = null
        return Decision.Reduced(
            currentConnections,
            "429: reduced to $currentConnections, no new connection until back-off expires",
        ).also { lastDecisionReason = it.reason }
    }

    /**
     * Whether the supervisor may grow the live count right now: the
     * back-off has expired, the ceiling is not reached, and the curve
     * has not been flat for [FLAT_WINDOWS_TO_HOLD] consecutive windows.
     * A refill up to the current count is not growth — the per-run cap
     * (which reads [currentConnections]) already bounds that — so this
     * only gates growth beyond the live count.
     */
    fun mayAddConnection(now: Long = nowMs()): Boolean =
        now >= backoffUntilMs &&
            currentConnections < ceiling &&
            flatWindows < FLAT_WINDOWS_TO_HOLD
}
