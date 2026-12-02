package com.dreamsofts.neodm.fulguris.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The navigation-only fallback privacy headers (spec 021 B-06):
 * DNT, Sec-GPC and Save-Data, sent only when their setting is on.
 * Pure — the profile-header path sends the same three headers and
 * is only reachable on a real WebView.
 */
class WebPageTabHeadersTest {

    @Test
    fun `all three headers when all three settings are on`() {
        assertEquals(
            // Spec 025 Batch A: Save-Data is "1" (1DM's value), not
            // NeoDM's old "on".
            mapOf("DNT" to "1", "Sec-GPC" to "1", "Save-Data" to "1"),
            WebPageTab.fallbackPrivacyHeaders(dnt = true, gpc = true, saveData = true),
        )
    }

    @Test
    fun `each setting controls only its own header`() {
        assertEquals(mapOf("DNT" to "1"), WebPageTab.fallbackPrivacyHeaders(true, false, false))
        assertEquals(mapOf("Sec-GPC" to "1"), WebPageTab.fallbackPrivacyHeaders(false, true, false))
        assertEquals(mapOf("Save-Data" to "1"), WebPageTab.fallbackPrivacyHeaders(false, false, true))
    }

    @Test
    fun `no headers when everything is off`() {
        assertTrue(WebPageTab.fallbackPrivacyHeaders(false, false, false).isEmpty())
    }
}
