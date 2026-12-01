package com.neodm.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Beta (spec 014, Settings lane): the settings rules are pure
 * functions, so they are tested without Compose or DataStore. These
 * are the single source of truth for each decision; the UI, the sync
 * and the watchers all call them.
 */
class SettingsRulesTest {

    // ---- Dual effective state (Bug 2 Phase A, owner's rule exact) ----

    @Test
    fun `dual is ON only when preference AND wifi AND cellular are all available`() {
        assertTrue(dualEnabledEffective(preference = true, wifiAvailable = true, cellularAvailable = true))
    }

    @Test
    fun `dual is OFF when the preference is off even with both transports`() {
        assertFalse(dualEnabledEffective(preference = false, wifiAvailable = true, cellularAvailable = true))
    }

    @Test
    fun `dual is OFF when only wifi is available`() {
        assertFalse(dualEnabledEffective(preference = true, wifiAvailable = true, cellularAvailable = false))
    }

    @Test
    fun `dual is OFF when only cellular is available`() {
        assertFalse(dualEnabledEffective(preference = true, wifiAvailable = false, cellularAvailable = true))
    }

    @Test
    fun `dual is OFF when no transport is available`() {
        assertFalse(dualEnabledEffective(preference = true, wifiAvailable = false, cellularAvailable = false))
    }

    // ---- Warn before data ----

    @Test
    fun `warn fires only when enabled and on cellular`() {
        assertTrue(shouldWarnBeforeData(warnEnabled = true, activeIsWifi = false))
        assertFalse(shouldWarnBeforeData(warnEnabled = true, activeIsWifi = true))
        assertFalse(shouldWarnBeforeData(warnEnabled = false, activeIsWifi = false))
        assertFalse(shouldWarnBeforeData(warnEnabled = false, activeIsWifi = true))
    }

    // ---- Stop on roaming ----

    @Test
    fun `roaming start is blocked only when enabled and roaming`() {
        assertTrue(shouldBlockRoamingStart(stopOnRoaming = true, isRoaming = true))
        assertFalse(shouldBlockRoamingStart(stopOnRoaming = true, isRoaming = false))
        assertFalse(shouldBlockRoamingStart(stopOnRoaming = false, isRoaming = true))
        assertFalse(shouldBlockRoamingStart(stopOnRoaming = false, isRoaming = false))
    }

    // ---- Daily mobile-data cap ----

    @Test
    fun `cap is reached at or over the cap, never without one`() {
        assertFalse(isDailyCapReached(usedBytes = 0L, capBytes = null))
        assertFalse(isDailyCapReached(usedBytes = 1_000_000L, capBytes = null))
        assertFalse(isDailyCapReached(usedBytes = 0L, capBytes = 0L))
        assertFalse(isDailyCapReached(usedBytes = 999L, capBytes = 1_000L))
        assertTrue(isDailyCapReached(usedBytes = 1_000L, capBytes = 1_000L))
        assertTrue(isDailyCapReached(usedBytes = 1_001L, capBytes = 1_000L))
    }

    // ---- Daily-cap usage sampling ----

    @Test
    fun `new mobile bytes count only on cellular`() {
        assertEquals(500L, newMobileBytes(previousTotalBytes = 1_000L, currentTotalBytes = 1_500L, activeIsWifi = false))
        assertEquals(0L, newMobileBytes(previousTotalBytes = 1_000L, currentTotalBytes = 1_500L, activeIsWifi = true))
    }

    @Test
    fun `new mobile bytes never go negative`() {
        // A download was removed (total went backwards): nothing new.
        assertEquals(0L, newMobileBytes(previousTotalBytes = 1_500L, currentTotalBytes = 1_000L, activeIsWifi = false))
        assertEquals(0L, newMobileBytes(previousTotalBytes = 1_000L, currentTotalBytes = 1_000L, activeIsWifi = false))
    }
}
