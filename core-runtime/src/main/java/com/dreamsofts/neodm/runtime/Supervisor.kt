package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.delay

/**
 * Module supervisor (Phase 2.12, T096, contracts §8.1, FR-1202, SC-12.1).
 *
 * A module failure restarts that module alone (exponential backoff +
 * jitter, bounded by the descriptor's `maxRestarts`); ≥3 failures of
 * one module in 10 minutes opens the breaker (module stopped,
 * dependants DEGRADED, user notified via the HealLog + HealthBus);
 * after a 10-minute cooldown the breaker goes HALF-OPEN for exactly
 * one try; a user retry is allowed at any time. No infinite restart
 * loop by construction: the breaker, not hope, bounds restarts.
 *
 * The Supervisor owns no module lifecycle itself: it runs over the
 * [ModuleRegistry] and calls the starter a caller registered per
 * module id ([registerStarter]). A module with no starter cannot be
 * restarted — its failure is recorded and the breaker still applies,
 * so the failure is visible instead of silently unhandled. Starters
 * are suspend functions; a throwing starter is a failed start.
 *
 * Breaker states, per module:
 * - CLOSED: failures are counted in the 10-minute window; a start
 *   that succeeds resets the count.
 * - OPEN: the module is stopped; [startModule] refuses (returns
 *   `false`) until the cooldown elapses; dependants are reported
 *   DEGRADED on the HealthBus.
 * - HALF_OPEN: entered automatically after the cooldown; the next
 *   start is the one try — success closes the breaker, failure
 *   re-opens it for another full cooldown.
 *
 * All state is in-memory (a breaker is a runtime guard, not persisted
 * state — a process restart re-evaluates from the registry). Time and
 * delay are injectable so the unit tests drive the windows with a
 * fake clock and recorded delays instead of waiting 10 real minutes.
 */
class Supervisor(
    private val registry: ModuleRegistry,
    private val healLog: HealLog,
    private val healthBus: HealthBus? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    /** Injectable delay (tests record it instead of waiting). Defaults to real `delay`. */
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    private val random: () -> Double = Math::random,
) {
    /** Breaker state for one module. */
    enum class BreakerState { CLOSED, OPEN, HALF_OPEN }

    /** What [startModule] / [retryModule] did. */
    enum class StartResult {
        /** The starter ran and returned normally. */
        STARTED,

        /** The starter threw (or the module has no starter). */
        FAILED,

        /** The breaker is OPEN and the cooldown has not elapsed. */
        BREAKER_OPEN,

        /** No such module in the registry. */
        UNKNOWN_MODULE,
    }

    private data class ModuleState(
        var breaker: BreakerState = BreakerState.CLOSED,
        val failureTimesMs: MutableList<Long> = mutableListOf(),
        var openedAtMs: Long = 0L,
        var restartsThisWindow: Int = 0,
    )

    private val starters = mutableMapOf<String, suspend () -> Unit>()
    private val states = mutableMapOf<String, ModuleState>()

    companion object {
        /** Failures in the window that open the breaker (contracts §8.1). */
        const val BREAKER_WINDOW_MS: Long = 10 * 60 * 1000L

        /** Cooldown before HALF-OPEN (contracts §8.1). */
        const val BREAKER_COOLDOWN_MS: Long = 10 * 60 * 1000L

        /** Backoff ceiling for one restart (adopted: 30 s). */
        const val MAX_BACKOFF_MS: Long = 30_000L
    }

    /** Registers the function that (re)starts [moduleId]. */
    fun registerStarter(moduleId: String, starter: suspend () -> Unit) {
        starters[moduleId] = starter
    }

    /** Current breaker state of [moduleId] (CLOSED for unknown modules). */
    fun breakerState(moduleId: String): BreakerState =
        stateOf(moduleId).breaker

    /** Failures of [moduleId] inside the current 10-minute window. */
    fun failuresInWindow(moduleId: String): Int {
        val state = stateOf(moduleId)
        pruneFailures(state, clockMs())
        return state.failureTimesMs.size
    }

    /**
     * Starts [moduleId] once, honouring the breaker. A HALF-OPEN try
     * that succeeds closes the breaker; one that fails re-opens it.
     * A CLOSED start that succeeds resets the failure window.
     */
    suspend fun startModule(moduleId: String): StartResult {
        val descriptor = registry.get(moduleId) ?: return StartResult.UNKNOWN_MODULE
        val state = stateOf(moduleId)
        val now = clockMs()
        when (state.breaker) {
            BreakerState.OPEN -> {
                if (now - state.openedAtMs < BREAKER_COOLDOWN_MS) {
                    return StartResult.BREAKER_OPEN
                }
                state.breaker = BreakerState.HALF_OPEN
            }
            BreakerState.HALF_OPEN, BreakerState.CLOSED -> Unit
        }
        val starter = starters[moduleId]
        if (starter == null) {
            recordFailure(moduleId, descriptor, "NO_STARTER", now)
            return StartResult.FAILED
        }
        return try {
            starter()
            onStartSucceeded(moduleId, descriptor, state, now)
            StartResult.STARTED
        } catch (e: Exception) {
            recordFailure(moduleId, descriptor, e.message ?: e.javaClass.simpleName, now)
            StartResult.FAILED
        }
    }

    /**
     * Restarts [moduleId] after a failure, with exponential backoff +
     * jitter, bounded by the descriptor's `maxRestarts`. The backoff
     * wait is `min(backoff * 2^attempt, MAX_BACKOFF_MS)` ±25% jitter
     * (the same jitter rule as the retry backoff, FR-024). Returns the
     * result of the start attempt; a module that exhausted its
     * restarts is left to the breaker (it is not retried again here).
     */
    suspend fun restartModule(moduleId: String): StartResult {
        val descriptor = registry.get(moduleId) ?: return StartResult.UNKNOWN_MODULE
        val state = stateOf(moduleId)
        if (state.restartsThisWindow >= descriptor.maxRestarts) {
            return startModule(moduleId)
        }
        val attempt = state.restartsThisWindow
        val base = descriptor.restartBackoffMs * (1L shl attempt.coerceAtMost(10))
        val capped = minOf(base, MAX_BACKOFF_MS)
        val jittered = (capped * (0.75 + random() * 0.5)).toLong()
        delayMs(jittered)
        state.restartsThisWindow++
        return startModule(moduleId)
    }

    /**
     * Reports a failure of [moduleId] observed outside [startModule]
     * (e.g. a module that crashed while running). Counts toward the
     * breaker window exactly like a failed start.
     */
    suspend fun reportFailure(moduleId: String, reason: String) {
        val descriptor = registry.get(moduleId) ?: return
        recordFailure(moduleId, descriptor, reason, clockMs())
    }

    /**
     * The user retries [moduleId] at any time — even with the breaker
     * OPEN. An OPEN breaker moves to HALF-OPEN for this one try; a
     * success closes it, a failure re-opens it for a full cooldown.
     */
    suspend fun retryModule(moduleId: String): StartResult {
        val state = stateOf(moduleId)
        if (state.breaker == BreakerState.OPEN) {
            state.breaker = BreakerState.HALF_OPEN
        }
        return startModule(moduleId)
    }

    /**
     * Starts every registered module that may run under [safeMode]:
     * all modules normally, only `safeModeEligible` ones in Safe Mode.
     * Returns the per-module start results. A module with no starter
     * is reported FAILED (visible), never silently skipped — except
     * in Safe Mode, where an ineligible module is skipped by design
     * and not counted as a failure.
     */
    suspend fun startEligibleModules(safeMode: Boolean): Map<String, StartResult> {
        val results = mutableMapOf<String, StartResult>()
        for (descriptor in registry.eligible(safeMode)) {
            results[descriptor.id] = startModule(descriptor.id)
        }
        return results
    }

    /** Dependants of [moduleId] (declared `dependsOn`), for DEGRADED reporting. */
    fun dependantsOf(moduleId: String): List<String> =
        registry.all().filter { moduleId in it.dependsOn }.map { it.id }

    private fun stateOf(moduleId: String): ModuleState =
        states.getOrPut(moduleId) { ModuleState() }

    private fun pruneFailures(state: ModuleState, now: Long) {
        state.failureTimesMs.removeAll { now - it > BREAKER_WINDOW_MS }
    }

    private suspend fun onStartSucceeded(
        moduleId: String,
        descriptor: ModuleDescriptor,
        state: ModuleState,
        now: Long,
    ) {
        state.failureTimesMs.clear()
        state.restartsThisWindow = 0
        state.breaker = BreakerState.CLOSED
        healLog.log(moduleId, "MODULE_START", "START", "RECOVERED")
        healthBus?.report(
            com.dreamsofts.neodm.runtime.HealthReport(
                moduleId = moduleId,
                health = com.dreamsofts.neodm.runtime.Health.OK,
                reason = null,
                reportedAt = now,
            ),
        )
    }

    private suspend fun recordFailure(
        moduleId: String,
        descriptor: ModuleDescriptor,
        reason: String,
        now: Long,
    ) {
        val state = stateOf(moduleId)
        pruneFailures(state, now)
        state.failureTimesMs.add(now)
        healLog.log(moduleId, "MODULE_START_FAILED", "RESTART", "FAILED: $reason")
        if ((state.failureTimesMs.size >= descriptor.breakerThreshold ||
            state.breaker == BreakerState.HALF_OPEN) &&
            state.breaker != BreakerState.OPEN
        ) {
            state.breaker = BreakerState.OPEN
            state.openedAtMs = now
            healLog.log(moduleId, "BREAKER_OPEN", "STOP_MODULE", "ESCALATED")
            healthBus?.report(
                com.dreamsofts.neodm.runtime.HealthReport(
                    moduleId = moduleId,
                    health = com.dreamsofts.neodm.runtime.Health.FAILED,
                    reason = "BREAKER_OPEN",
                    reportedAt = now,
                ),
            )
            for (dependant in dependantsOf(moduleId)) {
                healthBus?.report(
                    com.dreamsofts.neodm.runtime.HealthReport(
                        moduleId = dependant,
                        health = com.dreamsofts.neodm.runtime.Health.DEGRADED,
                        reason = "DEPENDS_ON_$moduleId",
                        reportedAt = now,
                    ),
                )
            }
        }
    }
}
