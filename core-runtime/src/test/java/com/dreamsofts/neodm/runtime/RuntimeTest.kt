package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runtime unit tests (T016): tier mapping, HealthBus report/observe, HealLog. */
class RuntimeTest {

    @Test
    fun `low-ram device is LOW tier with 3000ms checkpoint interval`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = true,
            memoryClassMb = 512,
            totalRamBytes = 8L * 1024 * 1024 * 1024,
            cpuCores = 8,
        )
        assertEquals(DeviceTier.LOW, profile.tier)
        assertEquals(3_000L, profile.checkpointIntervalMs)
    }

    @Test
    fun `small RAM is LOW tier`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 128,
            totalRamBytes = 2L * 1024 * 1024 * 1024,
            cpuCores = 4,
        )
        assertEquals(DeviceTier.LOW, profile.tier)
        assertEquals(3_000L, profile.checkpointIntervalMs)
    }

    @Test
    fun `mid device is MID tier with 2000ms checkpoint interval`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 256,
            totalRamBytes = 4L * 1024 * 1024 * 1024,
            cpuCores = 6,
        )
        assertEquals(DeviceTier.MID, profile.tier)
        assertEquals(2_000L, profile.checkpointIntervalMs)
    }

    @Test
    fun `ample device is HIGH tier with 1000ms checkpoint interval`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 512,
            totalRamBytes = 8L * 1024 * 1024 * 1024,
            cpuCores = 8,
        )
        assertEquals(DeviceTier.HIGH, profile.tier)
        assertEquals(1_000L, profile.checkpointIntervalMs)
    }

    @Test
    fun `health bus reports and observes per module`() {
        val registry = InMemoryModuleRegistry()
        registry.register(ModuleDescriptor("core-engine", safeModeEligible = true))
        val bus = DefaultHealthBus(registry, now = { 1_700_000_000_000L })

        bus.report(HealthReport("core-engine", Health.OK, null, 0))
        assertEquals(Health.OK, bus.observe().value["core-engine"]?.health)
        assertEquals(Health.OK, bus.observe("core-engine").value?.health)
        assertEquals(1_700_000_000_000L, bus.observe().value["core-engine"]?.reportedAt)

        bus.report(HealthReport("core-engine", Health.FAILED, "PART_OPEN_FAILED", 0))
        assertEquals(Health.FAILED, bus.observe().value["core-engine"]?.health)
        assertEquals("PART_OPEN_FAILED", bus.observe().value["core-engine"]?.reason)
    }

    @Test
    fun `health bus ignores reports for unknown modules and logs them`() {
        val registry = InMemoryModuleRegistry()
        val logged = mutableListOf<String>()
        val bus = DefaultHealthBus(registry, onLog = { logged.add(it) })

        bus.report(HealthReport("core-engine", Health.FAILED, "BOOM", 0))
        assertTrue(bus.observe().value.isEmpty())
        assertEquals(1, logged.size)
        assertTrue(logged[0].contains("core-engine"))
    }

    @Test
    fun `health bus reporting never throws`() {
        val registry = InMemoryModuleRegistry()
        val bus = DefaultHealthBus(registry, onLog = { throw RuntimeException("logger broke") })
        // Even a throwing logger must not propagate out of report().
        bus.report(HealthReport("core-engine", Health.OK, null, 0))
        assertTrue(bus.observe().value.isEmpty())
    }

    @Test
    fun `module registry round-trips descriptors`() {
        val registry = InMemoryModuleRegistry()
        val descriptor = ModuleDescriptor(
            id = "core-engine",
            dependsOn = listOf("core-data"),
            safeModeEligible = true,
            maxRestarts = 3,
            restartBackoffMs = 1_000,
            breakerThreshold = 3,
        )
        registry.register(descriptor)
        assertEquals(descriptor, registry.get("core-engine"))
        assertEquals(listOf(descriptor), registry.all())
        assertNull(registry.get("nope"))
    }

    @Test
    fun `heal log redacts urls and credential params before the sink sees them`() = runTest {
        val seen = mutableListOf<Triple<String, String?, String?>>()
        val log = HealLog(HealLogSink { _, event, action, outcome ->
            seen.add(Triple(event, action, outcome))
        })
        log.log(
            module = "core-engine",
            event = "PART_OPEN_FAILED https://example.com/secret/file.bin?sig=abc&x=1",
            action = "REPORTED token=zzz",
            outcome = "APP_ALIVE",
        )
        assertEquals(1, seen.size)
        val (event, action, outcome) = seen[0]
        assertEquals("PART_OPEN_FAILED [redacted-url]", event)
        assertEquals("REPORTED token=[redacted]", action)
        assertEquals("APP_ALIVE", outcome)
    }

    @Test
    fun `heal log with no sink drops writes instead of crashing`() = runTest {
        val log = HealLog(null)
        log.log("core-engine", "HEALTH_FAILED", "REPORTED", "APP_ALIVE")
        // No exception = pass.
    }

    // NOTE: the heal-log 500-row ring bound is enforced by
    // HealLogDao.insertAndPrune in :core-data (Room DAO code cannot execute
    // in a JVM unit test — no Robolectric in this phase). It is pinned by
    // DataTest in :core-data and verified by code review; this module only
    // owns the redacted writer above.
}
