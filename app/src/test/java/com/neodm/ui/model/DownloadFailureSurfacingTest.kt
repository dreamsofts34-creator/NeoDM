package com.neodm.ui.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Beta Bug 3: a stuck or failed download must say why. The row
 * label comes from the engine's real reason — never the fixed
 * "Waiting for Wi-Fi", and never a guessed cause.
 */
class DownloadFailureSurfacingTest {

    @Test
    fun `waiting for Wi-Fi says so`() {
        assertEquals("Waiting for Wi-Fi", waitReasonText("WIFI_ONLY"))
    }

    @Test
    fun `waiting on roaming says roaming, not Wi-Fi`() {
        assertEquals("Waiting — roaming", waitReasonText("ROAMING"))
    }

    @Test
    fun `waiting with no network says so`() {
        assertEquals("Waiting for network", waitReasonText(null))
    }

    @Test
    fun `waiting on a metered block says mobile data is off`() {
        assertEquals("Waiting — mobile data off", waitReasonText("METERED_NOT_ALLOWED"))
    }

    @Test
    fun `waiting on a captive portal says sign in`() {
        assertEquals("Waiting — sign in to Wi-Fi", waitReasonText("CAPTIVE_PORTAL"))
    }

    @Test
    fun `an unknown wait reason stays a generic wait`() {
        assertEquals("Waiting", waitReasonText("SOMETHING_NEW"))
    }

    @Test
    fun `a network failure says network error`() {
        assertEquals("Network error", failureReasonText("NETWORK_ERROR"))
    }

    @Test
    fun `a missing file says file not found`() {
        assertEquals("File not found", failureReasonText("NOT_FOUND"))
    }

    @Test
    fun `an expired link says link expired`() {
        assertEquals("Link expired", failureReasonText("LINK_EXPIRED"))
    }

    @Test
    fun `a full disk says not enough space`() {
        assertEquals("Not enough space", failureReasonText("OUT_OF_SPACE"))
    }

    @Test
    fun `an unknown failure reason is shown verbatim, never guessed`() {
        assertEquals("SOMETHING_NEW", failureReasonText("SOMETHING_NEW"))
    }

    @Test
    fun `a failure with no reason says download failed`() {
        assertEquals("Download failed", failureReasonText(null))
    }
}
