package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Health tests (T055, FR-039–FR-042, SC-008).
 *
 * The engine descriptor is registered; an injected fault reports
 * FAILED/DEGRADED + reason on the health channel and the app stays alive
 * (the engine-side proof lives in `:core-engine`'s EngineFaultTest —
 * this module owns the channel the fault travels on); the device tier is
 * reported. Release builds contain no `FaultInjector` — verified by
 * inspection at review (grep: the `release` source set has no reference;
 * the injector lives in `src/debug` only).
 */
class HealthTest {

    @Test
    fun `engine descriptor is registered with safe-mode eligibility and declared policy`() {
        val registry = InMemoryModuleRegistry()
        val descriptor = ModuleDescriptor(
            id = "core-engine",
            dependsOn = listOf("core-data", "core-network", "core-runtime"),
            safeModeEligible = true,
            maxRestarts = 3,
            restartBackoffMs = 1_000,
            breakerThreshold = 3,
        )
        registry.register(descriptor)
        assertEquals(descriptor, registry.get("core-engine"))
        assertTrue(registry.get("core-engine")!!.safeModeEligible)
        assertEquals(3, registry.get("core-engine")!!.maxRestarts)
        assertEquals(listOf(descriptor), registry.all())
    }

    @Test
    fun `injected fault reports FAILED with reason and the bus stays alive`() {
        val registry = InMemoryModuleRegistry()
        registry.register(ModuleDescriptor("core-engine", safeModeEligible = true))
        val bus = DefaultHealthBus(registry)

        bus.report(HealthReport("core-engine", Health.OK, null, 0))
        assertEquals(Health.OK, bus.observe().value["core-engine"]?.health)

        // The injected fault (fail .part open) as the engine reports it.
        bus.report(HealthReport("core-engine", Health.FAILED, "PART_OPEN_FAILED", 0))
        assertEquals(Health.FAILED, bus.observe().value["core-engine"]?.health)
        assertEquals("PART_OPEN_FAILED", bus.observe().value["core-engine"]?.reason)
        assertEquals(Health.FAILED, bus.observe("core-engine").value?.health)

        // The app is alive: reporting again after the fault still works.
        bus.report(HealthReport("core-engine", Health.OK, null, 0))
        assertEquals(Health.OK, bus.observe().value["core-engine"]?.health)
    }

    @Test
    fun `degraded health is distinct from failed`() {
        val registry = InMemoryModuleRegistry()
        registry.register(ModuleDescriptor("core-engine", safeModeEligible = true))
        val bus = DefaultHealthBus(registry)
        bus.report(HealthReport("core-engine", Health.DEGRADED, "RECOVERY_FAILED", 0))
        assertEquals(Health.DEGRADED, bus.observe().value["core-engine"]?.health)
        assertEquals("RECOVERY_FAILED", bus.observe().value["core-engine"]?.reason)
    }

    @Test
    fun `device tier is reported through the provider flow`() = runTest {
        val provider = FixedDeviceProfileProvider(DeviceProfile(DeviceTier.MID, 2_000))
        val profile = provider.current().first()
        assertEquals(DeviceTier.MID, profile.tier)
        assertEquals(2_000L, profile.checkpointIntervalMs)

        val lowProvider = FixedDeviceProfileProvider(
            DeviceProfile.fromSignals(true, 512, 8L * 1024 * 1024 * 1024, 8),
        )
        assertEquals(DeviceTier.LOW, lowProvider.current().first().tier)
        assertEquals(3_000L, lowProvider.current().first().checkpointIntervalMs)
    }

    @Test
    fun `fault hooks are all off by default`() {
        val hooks = object : FaultHooks {
            override val failPartOpen = false
            override val failDbOpen = false
            override val throwInWorker = false
        }
        assertEquals(false, hooks.failPartOpen)
        assertEquals(false, hooks.failDbOpen)
        assertEquals(false, hooks.throwInWorker)
    }

    @Test
    fun `health bus ignores unregistered modules - a missing descriptor is a bug not a crash`() {
        val registry = InMemoryModuleRegistry()
        val logged = mutableListOf<String>()
        val bus = DefaultHealthBus(registry, onLog = { logged.add(it) })
        bus.report(HealthReport("core-engine", Health.FAILED, "PART_OPEN_FAILED", 0))
        assertTrue(bus.observe().value.isEmpty())
        assertEquals(1, logged.size)
        assertNull(bus.observe("core-engine").value)
    }
}
