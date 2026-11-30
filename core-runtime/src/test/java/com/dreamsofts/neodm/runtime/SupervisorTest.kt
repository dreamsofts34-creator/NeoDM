package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Supervisor tests (Phase 2.12, T096, contracts §8.1, FR-1202).
 *
 * Time, delay, and jitter are injected (fake clock, recorded delays,
 * fixed random 0.5 = no jitter), so the 10-minute breaker windows are
 * driven without waiting. The starter that throws simulates the
 * `throwInModuleStart` chaos hook. Written now; executed in the
 * combined Phase 2 gate.
 */
class SupervisorTest {

    private var nowMs: Long = 1_000_000L
    private val delays = mutableListOf<Long>()

    private fun registryWithEngine(maxRestarts: Int = 3): InMemoryModuleRegistry {
        val registry = InMemoryModuleRegistry()
        registry.register(
            ModuleDescriptor(
                id = "core-engine",
                dependsOn = listOf("core-data", "core-network", "core-runtime"),
                safeModeEligible = true,
                maxRestarts = maxRestarts,
                restartBackoffMs = 1_000,
                breakerThreshold = 3,
            ),
        )
        return registry
    }

    private fun supervisor(
        registry: ModuleRegistry = registryWithEngine(),
        bus: HealthBus? = null,
    ): Supervisor = Supervisor(
        registry = registry,
        healLog = HealLog(null),
        healthBus = bus,
        clockMs = { nowMs },
        delayMs = { delays.add(it) },
        random = { 0.5 },
    )

    private fun advance(ms: Long) {
        nowMs += ms
    }

    @Test
    fun `successful start reports STARTED and closes the breaker`() = runTest {
        val registry = registryWithEngine()
        val bus = DefaultHealthBus(registry)
        val sup = supervisor(registry, bus)
        var starts = 0
        sup.registerStarter("core-engine") { starts++ }

        assertEquals(Supervisor.StartResult.STARTED, sup.startModule("core-engine"))
        assertEquals(1, starts)
        assertEquals(Supervisor.BreakerState.CLOSED, sup.breakerState("core-engine"))
        assertEquals(Health.OK, bus.observe().value["core-engine"]?.health)
    }

    @Test
    fun `unknown module returns UNKNOWN_MODULE without calling any starter`() = runTest {
        val sup = supervisor()
        var starts = 0
        sup.registerStarter("core-engine") { starts++ }
        assertEquals(Supervisor.StartResult.UNKNOWN_MODULE, sup.startModule("no-such-module"))
        assertEquals(0, starts)
    }

    @Test
    fun `module with no starter fails visibly`() = runTest {
        val sup = supervisor()
        assertEquals(Supervisor.StartResult.FAILED, sup.startModule("core-engine"))
        assertEquals(1, sup.failuresInWindow("core-engine"))
    }

    @Test
    fun `three failures in ten minutes open the breaker and stop the starter`() = runTest {
        val sup = supervisor()
        var starts = 0
        sup.registerStarter("core-engine") { starts++; throw IllegalStateException("injected: start failed") }

        repeat(3) {
            assertEquals(Supervisor.StartResult.FAILED, sup.startModule("core-engine"))
        }
        assertEquals(3, starts)
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))
        assertEquals(3, sup.failuresInWindow("core-engine"))
        // The breaker is OPEN: the starter is not called again.
        assertEquals(Supervisor.StartResult.BREAKER_OPEN, sup.startModule("core-engine"))
        assertEquals(3, starts)
    }

    @Test
    fun `breaker opening reports FAILED and marks dependants DEGRADED`() = runTest {
        val registry = registryWithEngine()
        registry.register(
            ModuleDescriptor(
                id = "feature-downloads",
                dependsOn = listOf("core-engine"),
                safeModeEligible = false,
            ),
        )
        val bus = DefaultHealthBus(registry)
        val sup = supervisor(registry, bus)
        sup.registerStarter("core-engine") { throw IllegalStateException("injected: start failed") }

        repeat(3) { sup.startModule("core-engine") }

        assertEquals(Health.FAILED, bus.observe().value["core-engine"]?.health)
        assertEquals("BREAKER_OPEN", bus.observe().value["core-engine"]?.reason)
        assertEquals(Health.DEGRADED, bus.observe().value["feature-downloads"]?.health)
        assertEquals(
            "DEPENDS_ON_core-engine",
            bus.observe().value["feature-downloads"]?.reason,
        )
    }

    @Test
    fun `after the cooldown the next start is one half-open try, success closes the breaker`() = runTest {
        val sup = supervisor()
        var starts = 0
        var fail = true
        sup.registerStarter("core-engine") {
            starts++
            if (fail) throw IllegalStateException("injected: start failed")
        }
        repeat(3) { sup.startModule("core-engine") }
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))

        // Inside the cooldown: still blocked.
        advance(9 * 60 * 1000L)
        assertEquals(Supervisor.StartResult.BREAKER_OPEN, sup.startModule("core-engine"))
        assertEquals(3, starts)

        // Past the cooldown: one HALF-OPEN try; it succeeds and the
        // breaker closes.
        advance(60_000 + 1)
        fail = false
        assertEquals(Supervisor.StartResult.STARTED, sup.startModule("core-engine"))
        assertEquals(4, starts)
        assertEquals(Supervisor.BreakerState.CLOSED, sup.breakerState("core-engine"))
        assertEquals(0, sup.failuresInWindow("core-engine"))
    }

    @Test
    fun `a half-open try that fails re-opens the breaker for a full cooldown`() = runTest {
        val sup = supervisor()
        var starts = 0
        sup.registerStarter("core-engine") { starts++; throw IllegalStateException("injected: start failed") }
        repeat(3) { sup.startModule("core-engine") }

        advance(10 * 60 * 1000L + 1)
        assertEquals(Supervisor.StartResult.FAILED, sup.startModule("core-engine"))
        assertEquals(4, starts)
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))
        // Immediately after: still blocked (a full fresh cooldown).
        assertEquals(Supervisor.StartResult.BREAKER_OPEN, sup.startModule("core-engine"))
        assertEquals(4, starts)
    }

    @Test
    fun `user retry works anytime, even with the breaker open`() = runTest {
        val sup = supervisor()
        var starts = 0
        var fail = true
        sup.registerStarter("core-engine") {
            starts++
            if (fail) throw IllegalStateException("injected: start failed")
        }
        repeat(3) { sup.startModule("core-engine") }
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))

        // The user retries at once (no cooldown wait): one HALF-OPEN try.
        fail = false
        assertEquals(Supervisor.StartResult.STARTED, sup.retryModule("core-engine"))
        assertEquals(4, starts)
        assertEquals(Supervisor.BreakerState.CLOSED, sup.breakerState("core-engine"))
    }

    @Test
    fun `user retry that fails re-opens the breaker`() = runTest {
        val sup = supervisor()
        var starts = 0
        sup.registerStarter("core-engine") { starts++; throw IllegalStateException("injected: start failed") }
        repeat(3) { sup.startModule("core-engine") }

        assertEquals(Supervisor.StartResult.FAILED, sup.retryModule("core-engine"))
        assertEquals(4, starts)
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))
        assertEquals(Supervisor.StartResult.BREAKER_OPEN, sup.startModule("core-engine"))
    }

    @Test
    fun `restart backs off exponentially with the recorded delays`() = runTest {
        val sup = supervisor()
        var starts = 0
        var fail = true
        sup.registerStarter("core-engine") {
            starts++
            if (fail) throw IllegalStateException("injected: start failed")
        }
        // First restart: backoff 1 s (random 0.5 = no jitter).
        assertEquals(Supervisor.StartResult.FAILED, sup.restartModule("core-engine"))
        assertEquals(listOf(1_000L), delays)
        // Second restart: backoff doubles to 2 s.
        assertEquals(Supervisor.StartResult.FAILED, sup.restartModule("core-engine"))
        assertEquals(listOf(1_000L, 2_000L), delays)
        // Third restart: 4 s, then the start succeeds and the window resets.
        fail = false
        assertEquals(Supervisor.StartResult.STARTED, sup.restartModule("core-engine"))
        assertEquals(listOf(1_000L, 2_000L, 4_000L), delays)
        assertEquals(Supervisor.BreakerState.CLOSED, sup.breakerState("core-engine"))
    }

    @Test
    fun `restart never loops forever on a permanently failing starter`() = runTest {
        val sup = supervisor()
        var starts = 0
        sup.registerStarter("core-engine") { starts++; throw IllegalStateException("injected: start failed") }
        // maxRestarts = 3: three delayed restarts, then the breaker
        // (opened by the third failure) blocks every further attempt.
        repeat(5) { sup.restartModule("core-engine") }
        assertEquals(3, starts)
        assertEquals(3, delays.size)
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))
        assertEquals(Supervisor.StartResult.BREAKER_OPEN, sup.startModule("core-engine"))
        assertEquals(3, starts)
    }

    @Test
    fun `failures outside the window do not open the breaker`() = runTest {
        val sup = supervisor()
        sup.registerStarter("core-engine") { throw IllegalStateException("injected: start failed") }
        assertEquals(Supervisor.StartResult.FAILED, sup.startModule("core-engine"))
        advance(11 * 60 * 1000L)
        assertEquals(Supervisor.StartResult.FAILED, sup.startModule("core-engine"))
        assertEquals(Supervisor.BreakerState.CLOSED, sup.breakerState("core-engine"))
        assertEquals(1, sup.failuresInWindow("core-engine"))
    }

    @Test
    fun `reportFailure counts toward the breaker like a failed start`() = runTest {
        val sup = supervisor()
        sup.registerStarter("core-engine") {}
        sup.reportFailure("core-engine", "crashed while running")
        sup.reportFailure("core-engine", "crashed while running")
        assertEquals(Supervisor.BreakerState.CLOSED, sup.breakerState("core-engine"))
        sup.reportFailure("core-engine", "crashed while running")
        assertEquals(Supervisor.BreakerState.OPEN, sup.breakerState("core-engine"))
    }

    @Test
    fun `safe mode starts only safe-mode-eligible modules`() = runTest {
        val registry = registryWithEngine()
        registry.register(
            ModuleDescriptor(id = "feature-browser", safeModeEligible = false),
        )
        val sup = supervisor(registry)
        val started = mutableListOf<String>()
        sup.registerStarter("core-engine") { started.add("core-engine") }
        sup.registerStarter("feature-browser") { started.add("feature-browser") }

        val normal = sup.startEligibleModules(safeMode = false)
        assertEquals(
            setOf("core-engine", "feature-browser"),
            normal.keys,
        )
        assertTrue(started.containsAll(listOf("core-engine", "feature-browser")))

        started.clear()
        val safe = sup.startEligibleModules(safeMode = true)
        assertEquals(setOf("core-engine"), safe.keys)
        assertEquals(listOf("core-engine"), started)
    }
}
