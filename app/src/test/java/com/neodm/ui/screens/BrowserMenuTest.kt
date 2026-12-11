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
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Overflow-menu tests (Lane G4 — Chrome's menu, classic list
 * variant): the icon row (Forward, Bookmark, Download page, Page
 * info, Reload) over the full item list — New tab, New incognito
 * tab / History, Downloads, Bookmarks, Recent tabs, Share, Add to
 * reading list, Reading list / Desktop site, Find in page,
 * Settings. The old 24-item wall (Voice search, Copy link, the
 * grabber, Clear browsing data, …) stays gone.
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
    fun `menu has the Chrome icon row and the full item list, and none of the removed ones`() {
        val state = pageState("https://example.com/series")
        composeRule.setContent { BrowserMenu(state) }
        // The icon row (Chromium's main_menu.xml): Forward (disabled
        // — nothing to go forward to), Bookmark, Download page, Page
        // info, Reload. They are icons, so they are found by
        // description, not text.
        listOf("Forward", "Bookmark this page", "Download page", "Page info", "Reload")
            .forEach { composeRule.onNodeWithContentDescription(it).assertIsDisplayed() }
        // All twelve rows, in Chrome's order — group 1 opens tabs,
        // group 2 goes places, group 3 acts on the page / the app.
        listOf(
            "New tab", "New incognito tab",
            "History", "Downloads", "Bookmarks", "Recent tabs", "Share",
            "Add to reading list", "Reading list",
            "Desktop site", "Find in page", "Settings",
        ).forEach {
            // The menu is taller than the 320x470 harness viewport —
            // scroll each row into view first (a no-op for rows
            // already visible).
            composeRule.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
        // The old wall is gone: no voice search, no copy-link row,
        // no grabber, no clear-data, no recently-closed row.
        listOf(
            "Voice search", "Copy link", "Page grabber", "Grabber",
            "Page resources", "Clear browsing data",
            "Add tab to new group", "Recently closed", "Site info",
            "Add to Home screen", "Print", "Open in external browser",
        ).forEach { composeRule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun `Downloads row shows the active count while downloads run, and hides it otherwise`() {
        // One setContent per test (the rule forbids a second one):
        // mutate the same state's snapshot list and the menu
        // recomposes — running shows the tail, idle hides it.
        val state = pageState("https://example.com/series")
        state.downloads.clear()
        state.downloads.add(
            Download(9, "file.zip", "ZIP", 120f, 42f, DlStatus.Running, 4.2f),
        )
        composeRule.setContent { BrowserMenu(state) }
        composeRule.onNodeWithText("1 active").assertIsDisplayed()
        state.downloads.clear()
        composeRule.onNodeWithText("1 active").assertDoesNotExist()
    }

    // Spec 021 A-11 — Desktop site is a toggle switch now (round-1
    // simplification, F-02): tapping the row flips the real flag.
    @Test
    fun `Desktop site row toggles the flag`() {
        val state = pageState("https://example.com/series")
        assertFalse(state.desktopSite)
        composeRule.setContent { BrowserMenu(state) }
        // The row sits below the fold on the 320x470 harness
        // viewport — scroll it into view first, or the tap never
        // lands and the flag never flips.
        composeRule.onNodeWithText("Desktop site").performScrollTo().performClick()
        assertTrue(state.desktopSite)
        composeRule.onNodeWithText("Desktop site").performScrollTo().performClick()
        assertFalse(state.desktopSite)
    }

    @Test
    fun `menu has exactly one Downloads row`() {
        val state = pageState("https://example.com/series")
        composeRule.setContent { BrowserMenu(state) }
        composeRule.onAllNodesWithText("Downloads").assertCountEquals(1)
    }
}
