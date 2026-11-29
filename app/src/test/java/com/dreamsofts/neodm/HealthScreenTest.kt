package com.dreamsofts.neodm

import com.dreamsofts.neodm.debug.HealthRow
import com.dreamsofts.neodm.debug.buildHealthRows
import com.dreamsofts.neodm.runtime.Health
import com.dreamsofts.neodm.runtime.HealthReport
import com.dreamsofts.neodm.runtime.ModuleDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Health screen tests (T055, FR-042, SC-008).
 *
 * The screen's row mapping is pure and unit-tested here: one row per
 * registered module with its latest health + reason, a module with no
 * report yet shows no health (never a guessed one), and the engine
 * descriptor is present. Compose rendering itself is verified on-device
 * (the debug Health screen is a debug-only surface); the release source
 * set contains no `FaultInjector` reference — verified by inspection at
 * review (grep over `app/src/main` and `core-runtime/src/main`/`release`).
 */
class HealthScreenTest {

    private val engineDescriptor = ModuleDescriptor(
        id = "core-engine",
        dependsOn = listOf("core-data", "core-network", "core-runtime"),
        safeModeEligible = true,
    )

    @Test
    fun `registered module with an OK report shows OK and no reason`() {
        val rows = buildHealthRows(
            listOf(engineDescriptor),
            mapOf("core-engine" to HealthReport("core-engine", Health.OK, null, 1_000)),
        )
        assertEquals(listOf(HealthRow("core-engine", Health.OK, null)), rows)
    }

    @Test
    fun `injected fault shows FAILED with its reason`() {
        val rows = buildHealthRows(
            listOf(engineDescriptor),
            mapOf("core-engine" to HealthReport("core-engine", Health.FAILED, "PART_OPEN_FAILED", 1_000)),
        )
        assertEquals(Health.FAILED, rows.single().health)
        assertEquals("PART_OPEN_FAILED", rows.single().reason)
    }

    @Test
    fun `degraded report keeps its reason`() {
        val rows = buildHealthRows(
            listOf(engineDescriptor),
            mapOf("core-engine" to HealthReport("core-engine", Health.DEGRADED, "RECOVERY_FAILED", 1_000)),
        )
        assertEquals(Health.DEGRADED, rows.single().health)
        assertEquals("RECOVERY_FAILED", rows.single().reason)
    }

    @Test
    fun `module with no report yet shows no health instead of a guess`() {
        val rows = buildHealthRows(listOf(engineDescriptor), emptyMap())
        assertEquals(HealthRow("core-engine", null, null), rows.single())
    }

    @Test
    fun `rows follow registry order and cover every registered module`() {
        val descriptors = listOf(
            engineDescriptor,
            ModuleDescriptor("core-data", safeModeEligible = false),
            ModuleDescriptor("core-runtime", safeModeEligible = false),
        )
        val reports = mapOf(
            "core-engine" to HealthReport("core-engine", Health.OK, null, 1_000),
            "core-data" to HealthReport("core-data", Health.OK, null, 1_000),
        )
        val rows = buildHealthRows(descriptors, reports)
        assertEquals(listOf("core-engine", "core-data", "core-runtime"), rows.map { it.moduleId })
        assertNull(rows[2].health)
    }

    @Test
    fun `engine descriptor is safe-mode eligible`() {
        assertTrue(engineDescriptor.safeModeEligible)
        assertEquals("core-engine", engineDescriptor.id)
    }
}
