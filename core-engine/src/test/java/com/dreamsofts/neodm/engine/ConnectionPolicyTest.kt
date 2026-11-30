package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ConnectionPolicy unit tests (T020).
 *
 * All tiers x toggle on/off x requested: null -> tier default (8, LOW 4);
 * normal ceiling 32 (LOW 16); advanced ceiling 128 HIGH / 32 MID / 16 LOW;
 * tier cap always wins; result always >= 1; requested <= 0 clamps to 1,
 * never throws (FR-019).
 */
class ConnectionPolicyTest {

    @Test
    fun `null requested means tier default`() {
        assertEquals(8, ConnectionPolicy.effectiveConnections(null, false, DeviceTier.HIGH))
        assertEquals(8, ConnectionPolicy.effectiveConnections(null, false, DeviceTier.MID))
        assertEquals(4, ConnectionPolicy.effectiveConnections(null, false, DeviceTier.LOW))
        // The toggle does not raise the default above the normal ceiling.
        assertEquals(8, ConnectionPolicy.effectiveConnections(null, true, DeviceTier.HIGH))
        assertEquals(8, ConnectionPolicy.effectiveConnections(null, true, DeviceTier.MID))
        assertEquals(4, ConnectionPolicy.effectiveConnections(null, true, DeviceTier.LOW))
    }

    @Test
    fun `normal ceiling is 32, 16 on LOW`() {
        assertEquals(32, ConnectionPolicy.effectiveConnections(32, false, DeviceTier.HIGH))
        assertEquals(32, ConnectionPolicy.effectiveConnections(32, false, DeviceTier.MID))
        assertEquals(16, ConnectionPolicy.effectiveConnections(32, false, DeviceTier.LOW))
        assertEquals(32, ConnectionPolicy.effectiveConnections(64, false, DeviceTier.HIGH))
        assertEquals(32, ConnectionPolicy.effectiveConnections(64, false, DeviceTier.MID))
        assertEquals(16, ConnectionPolicy.effectiveConnections(200, false, DeviceTier.LOW))
    }

    @Test
    fun `advanced ceiling is 128 HIGH, 32 MID, 16 LOW`() {
        assertEquals(128, ConnectionPolicy.effectiveConnections(128, true, DeviceTier.HIGH))
        assertEquals(128, ConnectionPolicy.effectiveConnections(200, true, DeviceTier.HIGH))
        assertEquals(32, ConnectionPolicy.effectiveConnections(128, true, DeviceTier.MID))
        assertEquals(32, ConnectionPolicy.effectiveConnections(64, true, DeviceTier.MID))
        assertEquals(16, ConnectionPolicy.effectiveConnections(128, true, DeviceTier.LOW))
        assertEquals(16, ConnectionPolicy.effectiveConnections(64, true, DeviceTier.LOW))
    }

    @Test
    fun `tier cap always wins over the toggle`() {
        // LOW never exceeds 16 even with the toggle on and a huge request.
        assertEquals(16, ConnectionPolicy.effectiveConnections(1000, true, DeviceTier.LOW))
        // MID never exceeds 32 even with the toggle on.
        assertEquals(32, ConnectionPolicy.effectiveConnections(1000, true, DeviceTier.MID))
        // HIGH without the toggle never exceeds 32.
        assertEquals(32, ConnectionPolicy.effectiveConnections(1000, false, DeviceTier.HIGH))
    }

    @Test
    fun `requested at or below zero clamps to 1, never throws`() {
        for (tier in DeviceTier.values()) {
            for (toggle in listOf(false, true)) {
                assertEquals(1, ConnectionPolicy.effectiveConnections(0, toggle, tier))
                assertEquals(1, ConnectionPolicy.effectiveConnections(-5, toggle, tier))
                assertEquals(1, ConnectionPolicy.effectiveConnections(Int.MIN_VALUE, toggle, tier))
            }
        }
    }

    @Test
    fun `result is always at least 1 and never above the tier ceiling`() {
        for (tier in DeviceTier.values()) {
            for (toggle in listOf(false, true)) {
                val ceiling = when (tier) {
                    DeviceTier.LOW -> 16
                    DeviceTier.MID -> if (toggle) 32 else 32
                    DeviceTier.HIGH -> if (toggle) 128 else 32
                }
                for (requested in listOf(null, 0, -1, 1, 2, 7, 8, 9, 15, 16, 17, 31, 32, 33, 63, 64, 127, 128, 129, 1000)) {
                    val result = ConnectionPolicy.effectiveConnections(requested, toggle, tier)
                    assertTrue("tier=$tier toggle=$toggle requested=$requested -> $result", result >= 1)
                    assertTrue("tier=$tier toggle=$toggle requested=$requested -> $result", result <= ceiling)
                }
            }
        }
    }

    @Test
    fun `small requests pass through unchanged`() {
        assertEquals(1, ConnectionPolicy.effectiveConnections(1, false, DeviceTier.HIGH))
        assertEquals(2, ConnectionPolicy.effectiveConnections(2, false, DeviceTier.MID))
        assertEquals(7, ConnectionPolicy.effectiveConnections(7, true, DeviceTier.LOW))
        assertEquals(8, ConnectionPolicy.effectiveConnections(8, false, DeviceTier.HIGH))
    }
}
