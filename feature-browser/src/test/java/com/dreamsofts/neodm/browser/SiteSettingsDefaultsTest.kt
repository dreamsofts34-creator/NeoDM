package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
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
}
