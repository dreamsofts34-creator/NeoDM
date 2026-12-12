package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.fulguris.adblock.PopupHandling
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
 * B17 (CP-BRW-3, P1-BRW-6): the site-info "Pop-ups" row must show
 * the RESOLVED policy and write the tri-state — never the raw
 * boolean alone.
 *
 * Before this fix the row read/wrote only `popupsAllowed`, while
 * the host's `popupPolicyFor` let the tri-state `popupHandling`
 * win. After the blocked pop-up's "Always allow" (which sets BOTH
 * `popupsAllowed = true` and `popupHandling = 1`), turning the
 * row OFF persisted `popupsAllowed = false` while the policy
 * stayed ALLOW — pop-ups kept opening while the sheet showed
 * "off". A security-relevant toggle that silently did nothing.
 *
 * The switch itself is custom-drawn ([NeoSwitch] carries no
 * toggleable semantics), so the row's displayed state is pinned
 * behaviourally: tapping the row emits the copy for the state it
 * SHOWS — if it shows ON, the tap turns it off (and vice versa).
 */
@RunWith(RobolectricTestRunner::class)
class SiteInfoSheetPopupsTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun sheetState(settings: SiteSettings): Pair<NeoState, MutableList<SiteSettings>> {
        val state = NeoState()
        state.siteInfoHost = "example.com"
        state.siteInfoIsSecure = false
        state.siteInfoSettings = settings
        val received = mutableListOf<SiteSettings>()
        state.onSiteSettingsChanged = { _, newSettings -> received.add(newSettings) }
        return state to received
    }

    @Test
    fun `tapping the row after Always allow turns pop-ups off in the tri-state`() {
        val settings = SiteSettings(popupsAllowed = true, popupHandling = PopupHandling.ALLOW.siteValue)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Pop-ups").assertIsDisplayed()
        composeRule.onNodeWithText("Pop-ups").performClick()
        assertEquals(1, received.size)
        assertFalse(received.single().popupsAllowed)
        assertEquals(PopupHandling.BLOCK.siteValue, received.single().popupHandling)
    }

    @Test
    fun `the lie case - ALLOW with the boolean already false still shows on`() {
        // The exact state the old row left behind: handling=ALLOW,
        // boolean=false. The old row read the boolean, showed OFF,
        // and its tap re-allowed. The fixed row shows ON, so its
        // tap turns the policy off.
        val settings = SiteSettings(popupsAllowed = false, popupHandling = PopupHandling.ALLOW.siteValue)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Pop-ups").performClick()
        assertEquals(1, received.size)
        assertFalse(received.single().popupsAllowed)
        assertEquals(PopupHandling.BLOCK.siteValue, received.single().popupHandling)
    }

    @Test
    fun `tapping the row when off allows pop-ups in the tri-state`() {
        val settings = SiteSettings(popupsAllowed = false, popupHandling = PopupHandling.DEFAULT.siteValue)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Pop-ups").performClick()
        assertEquals(1, received.size)
        assertTrue(received.single().popupsAllowed)
        assertEquals(PopupHandling.ALLOW.siteValue, received.single().popupHandling)
    }

    @Test
    fun `an old boolean exception still shows on through the DEFAULT fallback`() {
        val settings = SiteSettings(popupsAllowed = true, popupHandling = PopupHandling.DEFAULT.siteValue)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Pop-ups").performClick()
        assertEquals(1, received.size)
        assertFalse(received.single().popupsAllowed)
        assertEquals(PopupHandling.BLOCK.siteValue, received.single().popupHandling)
    }

    @Test
    fun `an explicit BLOCK shows off and its tap allows`() {
        val settings = SiteSettings(popupsAllowed = false, popupHandling = PopupHandling.BLOCK.siteValue)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Pop-ups").performClick()
        assertEquals(1, received.size)
        assertTrue(received.single().popupsAllowed)
        assertEquals(PopupHandling.ALLOW.siteValue, received.single().popupHandling)
    }

    @Test
    fun `toggling pop-ups touches only the pop-up fields`() {
        val settings = SiteSettings(
            javaScriptEnabled = false,
            desktopMode = true,
            textZoom = 150,
            popupsAllowed = true,
            popupHandling = PopupHandling.ALLOW.siteValue,
        )
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Pop-ups").performClick()
        assertEquals(
            settings.copy(popupsAllowed = false, popupHandling = PopupHandling.BLOCK.siteValue),
            received.single(),
        )
    }
}
