package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.BrowserProfile
import com.dreamsofts.neodm.fulguris.constant.Uris
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 H (§12): the one-time TabStore import rule — blank
 * URLs never import, incognito rows never re-open, and a lone
 * saved home page reuses the existing home tab.
 */
class TabImportDecisionTest {

    @Test
    fun `normal tab imports`() {
        assertTrue(shouldImportPersistedTab(BrowserProfile.NORMAL.name, "https://example.com/", 3))
    }

    @Test
    fun `blank url never imports`() {
        assertFalse(shouldImportPersistedTab(BrowserProfile.NORMAL.name, "", 1))
        assertFalse(shouldImportPersistedTab(BrowserProfile.NORMAL.name, "   ", 1))
    }

    @Test
    fun `incognito row never re-opens`() {
        assertFalse(shouldImportPersistedTab(BrowserProfile.INCOGNITO.name, "https://example.com/", 2))
    }

    @Test
    fun `lone saved home page reuses the existing home tab`() {
        assertFalse(shouldImportPersistedTab(BrowserProfile.NORMAL.name, Uris.FulgurisHome, 1))
    }

    @Test
    fun `home page imports when it is not the only saved tab`() {
        assertTrue(shouldImportPersistedTab(BrowserProfile.NORMAL.name, Uris.FulgurisHome, 2))
    }
}
