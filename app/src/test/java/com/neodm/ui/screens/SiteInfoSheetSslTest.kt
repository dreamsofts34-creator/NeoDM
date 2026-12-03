package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.browser.SiteSettings
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 gap fix (§14, 2026-12-03): the per-site SSL ignore is
 * revocable from the site-info sheet.
 *
 * Before this fix the sheet exposed no SSL row at all, so once the
 * interstitial's "always ignore for this site" set
 * `ignoreSSLErrors`, nothing in the UI could clear it again (the
 * flag stayed set until data was cleared) — despite the host comment
 * claiming it was "revocable in the site-info sheet like any
 * per-site setting". These tests pin the row: it shows the current
 * ignore state, and tapping it clears (or sets) the flag through the
 * same `onSiteSettingsChanged` seam the other per-site rows use
 * (the host persists + refreshes the live tab; no host change).
 */
@RunWith(RobolectricTestRunner::class)
class SiteInfoSheetSslTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun sheetState(ignoreSsl: Boolean): Pair<NeoState, MutableList<SiteSettings>> {
        val state = NeoState()
        state.siteInfoHost = "example.com"
        state.siteInfoIsSecure = false
        state.siteInfoSettings = SiteSettings(ignoreSSLErrors = ignoreSsl)
        val received = mutableListOf<SiteSettings>()
        state.onSiteSettingsChanged = { _, settings -> received.add(settings) }
        return state to received
    }

    @Test
    fun `ssl row shows the ignore state when the flag is set`() {
        val (state, _) = sheetState(ignoreSsl = true)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Ignore SSL errors").assertIsDisplayed()
        composeRule.onNodeWithText(
            "SSL errors are ignored for this site. Turn this off to require valid certificates again.",
        ).assertIsDisplayed()
    }

    @Test
    fun `tapping the ssl row revokes the ignore flag`() {
        val (state, received) = sheetState(ignoreSsl = true)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Ignore SSL errors").performClick()
        assertEquals(1, received.size)
        assertFalse(received.single().ignoreSSLErrors)
        // Revoking touches only the SSL flag — the rest of the
        // site's settings ride along unchanged.
        assertEquals(state.siteInfoSettings?.copy(ignoreSSLErrors = false), received.single())
    }

    @Test
    fun `ssl row is shown with the flag off and tapping it sets the flag`() {
        val (state, received) = sheetState(ignoreSsl = false)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Ignore SSL errors").assertIsDisplayed()
        composeRule.onNodeWithText(
            "SSL errors are ignored for this site. Turn this off to require valid certificates again.",
        ).assertDoesNotExist()
        composeRule.onNodeWithText("Ignore SSL errors").performClick()
        assertEquals(1, received.size)
        assertTrue(received.single().ignoreSSLErrors)
    }
}
