package com.neodm.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bug 2 Phase A (spec 016 §7): the Downloads connection panel
 * attributes the engine's single live rate to the ACTIVE transport.
 * Pure-rule tests + NeoState getter tests. The getter tests attach
 * a fake engine, so `isDemo` is false — the production path, not
 * the preview. One demo test locks the preview's own split in
 * place (demo data is the preview's own business).
 */
class TransportAttributionTest {

    /** A no-op engine: attached, so the state runs the real (non-demo) path. */
    private class FakeEngine : NeoEngine {
        override fun start(url: String) {}
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
    }

    private fun runningRow(speedMbPerSec: Float, sizeMb: Float = 200f) = Download(
        id = 1L, name = "file.bin", ext = "BIN", sizeMb = sizeMb,
        progress = 10f, status = DlStatus.Running, speed = speedMbPerSec,
    )

    /** Real-engine state on the given network (fields mirror MainActivity's wiring). */
    private fun stateOn(
        wifiAvailable: Boolean,
        cellularAvailable: Boolean,
        activeIsWifi: Boolean,
    ): NeoState {
        val state = NeoState(engine = FakeEngine())
        state.wifiAvailable = wifiAvailable
        state.cellularAvailable = cellularAvailable
        state.activeIsWifi = activeIsWifi
        return state
    }

    // ---- resolveActiveTransport ----

    @Test
    fun `active transport is wifi when the default network is wifi`() {
        assertEquals(ActiveTransport.WIFI, resolveActiveTransport(activeIsWifi = true, cellularAvailable = true))
        assertEquals(ActiveTransport.WIFI, resolveActiveTransport(activeIsWifi = true, cellularAvailable = false))
    }

    @Test
    fun `active transport is cellular when the default is not wifi but cellular is up`() {
        assertEquals(ActiveTransport.CELLULAR, resolveActiveTransport(activeIsWifi = false, cellularAvailable = true))
    }

    @Test
    fun `active transport is none when no transport is available`() {
        assertEquals(ActiveTransport.NONE, resolveActiveTransport(activeIsWifi = false, cellularAvailable = false))
    }

    // ---- attributeTransportSpeed ----

    @Test
    fun `the whole aggregate goes on the wifi line when wifi is active`() {
        assertEquals(5.2f to 0f, attributeTransportSpeed(5.2f, ActiveTransport.WIFI))
    }

    @Test
    fun `the whole aggregate goes on the mobile line when cellular is active`() {
        assertEquals(0f to 5.2f, attributeTransportSpeed(5.2f, ActiveTransport.CELLULAR))
    }

    @Test
    fun `no transport means no speed on either line`() {
        assertEquals(0f to 0f, attributeTransportSpeed(5.2f, ActiveTransport.NONE))
    }

    @Test
    fun `idle means 0 on both lines whatever the transport`() {
        assertEquals(0f to 0f, attributeTransportSpeed(0f, ActiveTransport.WIFI))
        assertEquals(0f to 0f, attributeTransportSpeed(0f, ActiveTransport.CELLULAR))
    }

    // ---- activeLanes ----

    @Test
    fun `only the lane in use is active`() {
        assertEquals(true to false, activeLanes(ActiveTransport.WIFI))
        assertEquals(false to true, activeLanes(ActiveTransport.CELLULAR))
        assertEquals(false to false, activeLanes(ActiveTransport.NONE))
    }

    // ---- panelAnimates ----

    @Test
    fun `the panel animates only while transferring and lite mode is off`() {
        assertTrue(panelAnimates(liteMode = false, transferring = true))
        assertFalse(panelAnimates(liteMode = false, transferring = false))
        assertFalse(panelAnimates(liteMode = true, transferring = true))
        assertFalse(panelAnimates(liteMode = true, transferring = false))
    }

    // ---- NeoState getters: the production path ----

    @Test
    fun `wifi only - wifi line active, mobile off`() {
        val state = stateOn(wifiAvailable = true, cellularAvailable = false, activeIsWifi = true)
        state.downloads.add(runningRow(5.2f))
        assertEquals(ActiveTransport.WIFI, state.activeTransport)
        assertEquals(5.2f, state.wifiSpeed, 0.001f)
        assertEquals(0f, state.mobileSpeed, 0.001f)
    }

    @Test
    fun `cellular only - mobile line active, wifi off (the owner's phone)`() {
        val state = stateOn(wifiAvailable = false, cellularAvailable = true, activeIsWifi = false)
        state.downloads.add(runningRow(5.2f))
        assertEquals(ActiveTransport.CELLULAR, state.activeTransport)
        assertEquals(0f, state.wifiSpeed, 0.001f)
        assertEquals(5.2f, state.mobileSpeed, 0.001f)
    }

    @Test
    fun `both available with wifi active - wifi line carries the speed, dual rule applies`() {
        val state = stateOn(wifiAvailable = true, cellularAvailable = true, activeIsWifi = true)
        state.downloads.add(runningRow(5.2f))
        assertEquals(ActiveTransport.WIFI, state.activeTransport)
        assertEquals(5.2f, state.wifiSpeed, 0.001f)
        assertEquals(0f, state.mobileSpeed, 0.001f)
        assertTrue(dualEnabledEffective(preference = true, wifiAvailable = true, cellularAvailable = true))
    }

    @Test
    fun `both available with cellular active - mobile line carries the speed`() {
        val state = stateOn(wifiAvailable = true, cellularAvailable = true, activeIsWifi = false)
        state.downloads.add(runningRow(5.2f))
        assertEquals(ActiveTransport.CELLULAR, state.activeTransport)
        assertEquals(0f, state.wifiSpeed, 0.001f)
        assertEquals(5.2f, state.mobileSpeed, 0.001f)
    }

    @Test
    fun `no network - both lines 0 even with a stale running rate`() {
        val state = stateOn(wifiAvailable = false, cellularAvailable = false, activeIsWifi = false)
        state.downloads.add(runningRow(5.2f))
        assertEquals(ActiveTransport.NONE, state.activeTransport)
        assertEquals(0f, state.wifiSpeed, 0.001f)
        assertEquals(0f, state.mobileSpeed, 0.001f)
    }

    @Test
    fun `idle - 0 on both lines, nothing transferring, no animation`() {
        val state = stateOn(wifiAvailable = false, cellularAvailable = true, activeIsWifi = false)
        assertEquals(0f, state.wifiSpeed, 0.001f)
        assertEquals(0f, state.mobileSpeed, 0.001f)
        assertFalse(state.downloads.any { it.status == DlStatus.Running })
        assertFalse(panelAnimates(liteMode = false, transferring = false))
        // A paused row with a stale rate still shows 0: only RUNNING rows count.
        state.downloads.add(runningRow(5.2f).copy(status = DlStatus.Paused))
        assertEquals(0f, state.wifiSpeed, 0.001f)
        assertEquals(0f, state.mobileSpeed, 0.001f)
    }

    @Test
    fun `demo mode keeps the preview's own per-row split`() {
        val state = NeoState()
        assertTrue(state.isDemo)
        // Demo mode seeds sample downloads: clear them so the
        // assertion measures only the row under test.
        state.downloads.clear()
        state.downloads.add(runningRow(10f))
        assertEquals(10f, state.wifiSpeed, 0.001f)
        assertEquals(3.8f, state.mobileSpeed, 0.001f)
    }
}
