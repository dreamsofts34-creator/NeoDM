package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
 * Spec 025 gap fix (§15, 2026-12-03, A3/L-5): the WebRTC leak
 * guard has a per-site toggle in the site-info sheet.
 *
 * Before this fix the per-site `blockWebRTCLeak` flag persisted
 * but had NO UI row and NO enforcement — a stored-but-unwired
 * flag. These tests pin the row (same shape as the SSL row in
 * [SiteInfoSheetSslTest]): it shows the current block state, and
 * tapping it flips the flag through the same
 * `onSiteSettingsChanged` seam the other per-site rows use (the
 * host persists + refreshes the live tab; the guard script reads
 * the flag at document start).
 */
@RunWith(RobolectricTestRunner::class)
class SiteInfoSheetWebRtcTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun sheetState(blockWebRtc: Boolean): Pair<NeoState, MutableList<SiteSettings>> {
        val state = NeoState()
        state.siteInfoHost = "example.com"
        state.siteInfoIsSecure = false
        state.siteInfoSettings = SiteSettings(blockWebRTCLeak = blockWebRtc)
        val received = mutableListOf<SiteSettings>()
        state.onSiteSettingsChanged = { _, settings -> received.add(settings) }
        return state to received
    }

    @Test
    fun `webrtc row shows the block state when the flag is set`() {
        val (state, _) = sheetState(blockWebRtc = true)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Block WebRTC leaks").assertIsDisplayed()
        // The note sits below the fold in the test viewport — the
        // sheet scrolls, so scroll it into view first (the row
        // itself is above the fold; the SSL note needs no scroll).
        composeRule.onNodeWithText(
            "WebRTC is blocked for this site. Video calls and peer connections on this site will not work.",
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `tapping the webrtc row clears the block flag`() {
        val (state, received) = sheetState(blockWebRtc = true)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Block WebRTC leaks").performClick()
        assertEquals(1, received.size)
        assertFalse(received.single().blockWebRTCLeak)
        // Clearing touches only the WebRTC flag — the rest of the
        // site's settings ride along unchanged.
        assertEquals(state.siteInfoSettings?.copy(blockWebRTCLeak = false), received.single())
    }

    @Test
    fun `webrtc row is shown with the flag off and tapping it sets the flag`() {
        val (state, received) = sheetState(blockWebRtc = false)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Block WebRTC leaks").assertIsDisplayed()
        composeRule.onNodeWithText(
            "WebRTC is blocked for this site. Video calls and peer connections on this site will not work.",
        ).assertDoesNotExist()
        composeRule.onNodeWithText("Block WebRTC leaks").performClick()
        assertEquals(1, received.size)
        assertTrue(received.single().blockWebRTCLeak)
    }
}
