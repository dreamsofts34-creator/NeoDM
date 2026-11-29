package com.dreamsofts.neodm.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.13 US-13.1 (T098, FR-1301, SC-13.1): the tier mapping and the
 * tier knob table (architecture §14.1).
 *
 * Written now; executed in the combined Phase 2 gate (compile-check only
 * in this chunk). The grep-backed test reads the engine sources from the
 * project tree — it fails loudly when the tree cannot be found, so a
 * vacuous pass (no files read) is impossible.
 */
class DeviceProfileTest {

    private val giB = 1024L * 1024 * 1024

    // ---- Tier mapping (fromSignals) ----

    @Test
    fun `low-RAM device maps to LOW`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = true,
            memoryClassMb = 512,
            totalRamBytes = 8 * giB,
            cpuCores = 8,
        )
        assertEquals(DeviceTier.LOW, profile.tier)
    }

    @Test
    fun `two GiB or less maps to LOW`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 256,
            totalRamBytes = 2 * giB,
            cpuCores = 4,
        )
        assertEquals(DeviceTier.LOW, profile.tier)
    }

    @Test
    fun `memory class 128 or less maps to LOW`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 128,
            totalRamBytes = 4 * giB,
            cpuCores = 4,
        )
        assertEquals(DeviceTier.LOW, profile.tier)
    }

    @Test
    fun `ample RAM plus cores plus memory class maps to HIGH`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 256,
            totalRamBytes = 6 * giB,
            cpuCores = 8,
        )
        assertEquals(DeviceTier.HIGH, profile.tier)
    }

    @Test
    fun `middle device maps to MID`() {
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 192,
            totalRamBytes = 4 * giB,
            cpuCores = 6,
        )
        assertEquals(DeviceTier.MID, profile.tier)
    }

    @Test
    fun `unavailable signals default to MID, never LOW`() {
        // FR-1309: the tier MUST default to MID when signals are
        // unavailable. A zeroed signal set (no ActivityManager answer)
        // must not collapse the device to LOW.
        val profile = DeviceProfile.fromSignals(
            isLowRamDevice = false,
            memoryClassMb = 0,
            totalRamBytes = 0,
            cpuCores = 0,
        )
        assertEquals(DeviceTier.MID, profile.tier)
    }

    // ---- Tier knob table (architecture §14.1) ----

    @Test
    fun `LOW knobs follow the tier table`() {
        val profile = DeviceProfile.forTier(DeviceTier.LOW)
        assertEquals(4, profile.connectionsDefault)
        assertEquals(16, profile.connectionsMax)
        assertEquals(16, profile.connectionsAdvancedMax)
        assertEquals(2, profile.parallelFiles)
        assertEquals(32 * 1024, profile.bufferSizeBytes)
        assertEquals(1_000L, profile.progressTickIntervalMs)
        assertEquals(3_000L, profile.checkpointIntervalMs)
        assertEquals(2, profile.browserTabs)
        assertEquals(3, profile.hlsParallelSegments)
        assertEquals(32, profile.maxConcurrentWorkers)
    }

    @Test
    fun `MID knobs follow the tier table`() {
        val profile = DeviceProfile.forTier(DeviceTier.MID)
        assertEquals(8, profile.connectionsDefault)
        assertEquals(32, profile.connectionsMax)
        assertEquals(32, profile.connectionsAdvancedMax)
        assertEquals(3, profile.parallelFiles)
        assertEquals(64 * 1024, profile.bufferSizeBytes)
        assertEquals(500L, profile.progressTickIntervalMs)
        assertEquals(2_000L, profile.checkpointIntervalMs)
        assertEquals(4, profile.browserTabs)
        assertEquals(6, profile.hlsParallelSegments)
        assertEquals(96, profile.maxConcurrentWorkers)
    }

    @Test
    fun `HIGH knobs follow the tier table`() {
        val profile = DeviceProfile.forTier(DeviceTier.HIGH)
        assertEquals(8, profile.connectionsDefault)
        assertEquals(32, profile.connectionsMax)
        assertEquals(128, profile.connectionsAdvancedMax)
        assertEquals(4, profile.parallelFiles)
        assertEquals(128 * 1024, profile.bufferSizeBytes)
        assertEquals(250L, profile.progressTickIntervalMs)
        assertEquals(1_000L, profile.checkpointIntervalMs)
        assertEquals(8, profile.browserTabs)
        assertEquals(8, profile.hlsParallelSegments)
        assertEquals(128, profile.maxConcurrentWorkers)
    }

    @Test
    fun `fromSignals knobs match forTier knobs`() {
        // The mapping and the table must agree: a device mapped to a tier
        // gets exactly that tier's knobs, never a mix.
        val mapped = DeviceProfile.fromSignals(false, 256, 6 * giB, 8)
        assertEquals(DeviceProfile.forTier(DeviceTier.HIGH), mapped)
    }

    // ---- No hardcoded knob where a tier knob exists (grep-backed) ----

    @Test
    fun `no hardcoded knob in the engine read loops or dispatcher`() {
        val root = projectRoot()
        val engine = File(root, "core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt")
        val publisher = File(root, "core-engine/src/main/java/com/dreamsofts/neodm/engine/Publisher.kt")
        assertTrue("EngineImpl.kt not found at ${engine.path}", engine.isFile)
        assertTrue("Publisher.kt not found at ${publisher.path}", publisher.isFile)
        val engineSource = engine.readText()
        val publisherSource = publisher.readText()
        // The read loops must take their buffer from the pool, never a
        // hardcoded 8 KiB literal (quickstart §3, SC-13.1).
        assertTrue(
            "EngineImpl.kt still allocates a hardcoded 8 KiB read buffer",
            "ByteArray(8 * 1024)" !in engineSource,
        )
        // The dispatcher must be bounded, never the unbounded cached pool.
        assertTrue(
            "EngineImpl.kt still uses the unbounded cached thread pool",
            "newCachedThreadPool" !in engineSource,
        )
        assertTrue(
            "EngineImpl.kt has no bounded dispatcher (newFixedThreadPool)",
            "newFixedThreadPool" in engineSource,
        )
        // The publisher's copy buffer must come from the pool, never a
        // hardcoded 64 KiB literal.
        assertTrue(
            "Publisher.kt still allocates a hardcoded 64 KiB copy buffer",
            "ByteArray(64 * 1024)" !in publisherSource,
        )
    }

    /** Walks up from the test working dir (the module dir) to the project root. */
    private fun projectRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile
        }
        error(
            "project root (settings.gradle.kts) not found from ${File("").absolutePath} — " +
                "the grep-backed assertion cannot run without the source tree",
        )
    }
}
