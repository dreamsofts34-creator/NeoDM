package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-site settings defaults (spec 023 B-03/B-05): Chrome parity.
 *
 * - Third-party cookies default ON: Chrome allows them by default
 *   in normal browsing (and blocks them in Incognito — the call
 *   sites gate on the tab, not on this default). The old OFF
 *   default broke cross-origin embedded video players (the
 *   play.niazitv.pk iframe in the Beta.4 video stayed a black box).
 * - Search suggestions default ON: Chrome shows them by default;
 *   the Settings toggle turns them off.
 *
 * A stored per-site / DataStore value always wins over these
 * defaults — they only apply where nothing was ever saved.
 */
class SiteSettingsDefaultsTest {

    @Test
    fun `third-party cookies default on (spec 023 B-03)`() {
        assertTrue(SiteSettings().thirdPartyCookies)
    }

    @Test
    fun `third-party cookies can still be turned off per site`() {
        assertEquals(false, SiteSettings(thirdPartyCookies = false).thirdPartyCookies)
    }

    @Test
    fun `search suggestions default on (spec 023 B-05)`() {
        assertTrue(BrowserSettingsSnapshot().searchSuggestEnabled)
    }

    @Test
    fun `other defaults are unchanged`() {
        val defaults = SiteSettings()
        assertTrue(defaults.javaScriptEnabled)
        assertEquals(false, defaults.desktopMode)
        assertEquals(100, defaults.textZoom)
        assertEquals(false, defaults.adBlockerOff)
    }

    @Test
    fun `spec 025 minimal model defaults (Batch A, §21)`() {
        val defaults = SiteSettings()
        assertEquals(false, defaults.blockWebsite)
        assertEquals(false, defaults.blockImages)
        assertEquals(0, defaults.popupHandling)
        // Spec 025 relay activation (2026-12-03, §3.1): the
        // AJAX-override mode defaults to 1 (capture-only, today's
        // behaviour) — bit 4 (relay) is opt-in per site.
        assertEquals(1, defaults.ajaxOverrideMode)
        // Spec 025 Batch F (§5 rows 22–24): capture on by default
        // (1DM's m9076 default true — DECOMPILE.md:258). Batch A's
        // false would leave the Grabber permanently empty.
        assertEquals(true, defaults.captureResources)
        assertEquals(false, defaults.skipDownloadEditor)
        assertEquals(0, defaults.useragent)
        assertEquals(false, defaults.darkMode)
        assertEquals(true, defaults.cookies)
        assertEquals(false, defaults.doNotTrack)
        assertEquals(false, defaults.saveData)
        assertEquals(false, defaults.blockWebRTCLeak)
        assertEquals(false, defaults.ignoreSSLErrors)
        assertEquals(false, defaults.httpsEverywhere)
    }

    @Test
    fun `spec 025 sniffer model defaults (Batch F, §5 rows 22-24)`() {
        val defaults = SiteSettings()
        assertEquals(true, defaults.cacheIFrameUrls)
        assertTrue(defaults.additionalContentTypes.isEmpty())
        assertTrue(defaults.additionalFileExtensions.isEmpty())
        assertEquals("", defaults.additionalFileTypeAndContentType)
        assertEquals(false, defaults.additionalResourceSniffing)
        assertTrue(defaults.additionalResourceContentTypes.isEmpty())
        assertTrue(defaults.additionalResourceExtensions.isEmpty())
    }

    @Test
    fun `minimal model fields can be set per site`() {
        val settings = SiteSettings(
            blockImages = true,
            useragent = 2,
            darkMode = true,
            cookies = false,
            ignoreSSLErrors = true,
            ajaxOverrideMode = 5,
        )
        assertTrue(settings.blockImages)
        assertEquals(2, settings.useragent)
        assertTrue(settings.darkMode)
        assertFalse(settings.cookies)
        assertTrue(settings.ignoreSSLErrors)
        // Relay activation (§3.1): capture + relay bits together.
        assertEquals(5, settings.ajaxOverrideMode)
    }
}
