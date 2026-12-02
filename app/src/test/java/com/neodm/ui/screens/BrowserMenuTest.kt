package com.neodm.ui.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.BrowserTab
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
 * Overflow-menu tests (spec 020, T02 — the omnibox star, mic and
 * reload moved here, Chrome's placement): the menu carries a
 * state-aware "Bookmark this page" row and a "Voice search" row,
 * and the reload control stays in the menu.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserMenuTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** A loaded-page state: one tab showing [url]. */
    private fun pageState(url: String): NeoState {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = url))
        state.setCurrentTab("10", null)
        state.pageUrl = url
        return state
    }

    @Test
    fun `menu has Bookmark this page, Voice search and Reload rows`() {
        val state = pageState("https://example.com/series")
        composeRule.setContent { BrowserMenu(state) }
        // The menu scrolls (its content is taller than the window) —
        // rows below the fold must be scrolled into view first.
        composeRule.onNodeWithText("Bookmark this page").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Voice search").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Reload").performScrollTo().assertExists()
    }

    @Test
    fun `Bookmark this page row toggles the bookmark`() {
        val url = "https://example.com/series"
        val state = pageState(url)
        composeRule.setContent { BrowserMenu(state) }
        assertFalse(state.isBookmarked(url))
        composeRule.onNodeWithText("Bookmark this page").performScrollTo().performClick()
        assertTrue(state.isBookmarked(url))
        assertEquals("Bookmarked", state.toastMessage)
        composeRule.onNodeWithText("Bookmark this page").performScrollTo().performClick()
        assertFalse(state.isBookmarked(url))
        assertEquals("Bookmark removed", state.toastMessage)
    }

    @Test
    fun `Voice search row runs the recognizer flow`() {
        val state = pageState("https://example.com/series")
        var called = false
        state.onVoiceSearchRequest = { called = true }
        composeRule.setContent { BrowserMenu(state) }
        composeRule.onNodeWithText("Voice search").performScrollTo().performClick()
        assertTrue(called)
    }

    // Spec 022 (R2-2 sweep): spec 021 A-11 — the Desktop site row
    // shows a check while desktop mode is on (Chrome's menu
    // checkbox); A-12 — the menu has exactly one Downloads row.
    @Test
    fun `Desktop site row shows a check while desktop mode is on`() {
        val state = pageState("https://example.com/series")
        state.desktopSite = true
        composeRule.setContent { BrowserMenu(state) }
        composeRule.onNodeWithContentDescription("On").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Desktop site row shows no check while desktop mode is off`() {
        val state = pageState("https://example.com/series")
        state.desktopSite = false
        composeRule.setContent { BrowserMenu(state) }
        composeRule.onNodeWithContentDescription("On").assertDoesNotExist()
    }

    @Test
    fun `menu has exactly one Downloads row`() {
        val state = pageState("https://example.com/series")
        composeRule.setContent { BrowserMenu(state) }
        composeRule.onAllNodesWithText("Downloads").assertCountEquals(1)
    }
}
