package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * NTP redesign regression tests (owner 2026-12-11): the "NeoDM"
 * wordmark where the Google doodle was, the fakebox below it, the
 * Chrome-like top bar (Home, profile avatar, tab count, menu),
 * Most Visited tiles from history — and no Discover feed, no
 * Google "G" mark, no scan/Lens icon anywhere. Driven through the
 * real [BrowserScreen] under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class NtpRedesignTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** An NTP state with two distinct-host history entries. */
    private fun ntpState(): NeoState {
        val state = NeoState()
        state.recordVisit("https://www.wikipedia.org/", "Wikipedia")
        state.recordVisit("https://example.com/second", "Second page")
        state.setHistory(state.history.toList())
        return state
    }

    @Test
    fun `wordmark is displayed and the fakebox sits below it`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("NeoDM").assertIsDisplayed()
        composeRule.onNodeWithText("Search Google or type URL").assertIsDisplayed()
        // The branding is above the omnibox (owner order): compare
        // the nodes' positions on screen, not just their existence.
        val wordmarkTop = composeRule.onNodeWithText("NeoDM")
            .fetchSemanticsNode().boundsInRoot.top
        val fakeboxTop = composeRule.onNodeWithText("Search Google or type URL")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(wordmarkTop < fakeboxTop)
    }

    @Test
    fun `no Google G mark and no Discover anywhere on the NTP`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        // The "G" text mark is a Google look-alike and is gone;
        // the Discover / news section was removed entirely.
        composeRule.onNodeWithText("G").assertDoesNotExist()
        composeRule.onNodeWithText("Discover").assertDoesNotExist()
        // The placeholder still names the search engine — that is
        // honest functional text, not a logo — so it stays.
        composeRule.onNodeWithText("Search Google or type URL").assertIsDisplayed()
    }

    @Test
    fun `top bar has Home, profile avatar, tab count and menu`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithContentDescription("Home").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Profile").assertIsDisplayed()
        // ntpState seeds the default tab set; the count button shows it.
        composeRule.onNodeWithText("${state.tabs.size}").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Browser menu").assertIsDisplayed()
    }

    @Test
    fun `Most Visited tiles render from history on the redesigned NTP`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Wikipedia").assertIsDisplayed()
        composeRule.onNodeWithText("Second page").assertIsDisplayed()
    }

    @Test
    fun `no scan or Lens icon on the NTP, the mic stays`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        // The QR scanner was removed 2026-12-11: no scan/Lens
        // action may come back on the NTP unnoticed.
        composeRule.onNodeWithContentDescription("Scan QR code").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Lens").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Voice search").assertIsDisplayed()
    }

    @Test
    fun `home button keeps the NTP showing`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithContentDescription("Home").performClick()
        assertNull(state.pageUrl)
        composeRule.onNodeWithText("NeoDM").assertIsDisplayed()
        composeRule.onNodeWithText("Search Google or type URL").assertIsDisplayed()
    }

    @Test
    fun `profile avatar opens Settings`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        // NeoDM has no accounts, so the avatar opens Settings —
        // the app-management surface — instead of a sign-in sheet.
        composeRule.onNodeWithContentDescription("Profile").performClick()
        assertEquals(NavTab.Settings, state.navTab)
    }

    @Test
    fun `customize sheet has no Discover toggle, only Most Visited`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Customize Chrome").performClick()
        composeRule.onNodeWithText("Show Discover feed").assertDoesNotExist()
        composeRule.onNodeWithText("Show Most Visited").assertIsDisplayed()
    }
}
