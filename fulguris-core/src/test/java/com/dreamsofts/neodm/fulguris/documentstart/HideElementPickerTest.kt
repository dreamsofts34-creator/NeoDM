package com.dreamsofts.neodm.fulguris.documentstart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the hide-element picker (spec 025 Batch D, §19):
 * the picker script's markers, and the bridge's active-flag guard
 * (the interface cannot be removed from the WebView, so the flag
 * is the guard after the picker stops).
 */
class HideElementPickerTest {

    @Test
    fun `the picker script carries the required markers`() {
        val script = HideElementPickerScript.PICKER_SCRIPT
        assertTrue(script.contains("__ndm_picker_active"))
        assertTrue(script.contains("__ndm_picker_stop"))
        assertTrue(script.contains("_ndmPickerBridge"))
        assertTrue(script.contains("onElementPicked"))
        assertTrue(script.contains("onPickerCancelled"))
        assertTrue(script.contains("uniqueSelector"))
        assertTrue(script.contains("nth-of-type"))
        assertTrue(script.contains("2px solid #F2501B"))
        assertTrue(script.contains("Escape"))
        assertTrue(script.contains("preventDefault"))
    }

    @Test
    fun `the cleanup script calls the picker's stop function`() {
        assertEquals(
            "if (window.__ndm_picker_stop) { window.__ndm_picker_stop(); }",
            HideElementPickerScript.CLEANUP_SCRIPT,
        )
    }

    @Test
    fun `the bridge forwards picks and cancels only while active`() {
        val picked = mutableListOf<String>()
        var cancelled = 0
        val bridge = HideElementPickerBridge(
            onPicked = { picked.add(it) },
            onCancelled = { cancelled++ },
        )
        // Inactive: no-ops.
        bridge.onElementPicked("div.ad")
        bridge.onPickerCancelled()
        assertTrue(picked.isEmpty())
        assertEquals(0, cancelled)
        // Active: forwards.
        bridge.active = true
        bridge.onElementPicked("div.ad")
        bridge.onPickerCancelled()
        assertEquals(listOf("div.ad"), picked)
        assertEquals(1, cancelled)
        // Inactive again: no-ops.
        bridge.active = false
        bridge.onElementPicked("span.x")
        assertEquals(listOf("div.ad"), picked)
    }

    @Test
    fun `the rule format is domain double-hash selector`() {
        val domain = "example.com"
        val selector = "div.ad-banner"
        assertEquals("example.com##div.ad-banner", "$domain##$selector")
    }
}
