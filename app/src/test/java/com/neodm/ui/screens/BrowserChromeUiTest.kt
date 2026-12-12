package com.neodm.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.neo.HistoryEntry
import com.neodm.ui.TabClosedUndoSnackbar
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Chrome UI tests (spec 019 §4, spec 018 §1–§3): the NTP layout,
 * the omnibox suggestions dropdown, and the grid tab switcher —
 * driven through the real [BrowserScreen] under Robolectric.
 * Google Suggest's network fetch is NOT asserted here (it is a
 * pure-function unit test in [SearchSuggestTest]); the dropdown
 * legs cover the clipboard row and the history rows + fill arrow.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserChromeUiTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** An NTP state: one fresh tab + one 15-day-old tab, three history entries. */
    private fun ntpState(): NeoState {
        val state = NeoState()
        // NeoState() pre-seeds three demo tabs (ids 1–3) — clear
        // them so the switcher's lazy keys stay unique.
        state.tabs.clear()
        state.tabs.addAll(
            listOf(
                BrowserTab(id = 1, title = "New tab", engineTabId = "10"),
                BrowserTab(
                    id = 2, title = "Example", engineTabId = "11",
                    url = "https://example.com",
                    lastUsedAt = System.currentTimeMillis() - 15L * 24 * 60 * 60 * 1000,
                ),
            ),
        )
        state.setCurrentTab("10", null)
        // Session history (the omnibox ranks from it) + the persisted
        // history (the Most Visited tiles read it). harryflix and Second
        // page share the example.com host (one Most Visited tile);
        // Wikipedia is the second distinct host.
        state.recordVisit("https://example.com/harryflix", "harryflix")
        state.recordVisit("https://example.com/second", "Second page")
        state.recordVisit("https://www.wikipedia.org/", "Wikipedia")
        state.setHistory(state.history.toList())
        return state
    }

    @Test
    fun `NTP is Chrome-like - wordmark, fakebox below it, Incognito chip, history-derived Most Visited tiles, no Discover (NTP redesign)`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        // The "NeoDM" wordmark where the Google doodle was, and the
        // fakebox pill directly below it ("Search Google or type URL"
        // + mic, no scan/Lens icon) — no hero search bar, no logo
        // image, no Google "G" mark.
        composeRule.onNodeWithText("NeoDM").assertIsDisplayed()
        composeRule.onNodeWithText("Search Google or type URL").assertIsDisplayed()
        composeRule.onNodeWithText("G").assertDoesNotExist()
        composeRule.onNodeWithText("Browser & download manager").assertDoesNotExist()
        composeRule.onNodeWithText("Search or enter URL").assertDoesNotExist()
        // Chrome 141 one-tap Incognito chip below the fakebox.
        composeRule.onNodeWithText("Incognito").assertIsDisplayed()
        // Most Visited tiles come from real history — one per host:
        // Wikipedia + Second page (example.com); harryflix is the
        // older visit to the same host as Second page, so it tiles
        // under it and never renders as its own tile.
        composeRule.onNodeWithText("Wikipedia").assertIsDisplayed()
        composeRule.onNodeWithText("Second page").assertIsDisplayed()
        // No fixed shortcuts, no "Add" tile, no Downloads tile.
        composeRule.onNodeWithText("YouTube").assertDoesNotExist()
        composeRule.onNodeWithText("GitHub").assertDoesNotExist()
        composeRule.onNodeWithText("Downloads").assertDoesNotExist()
        composeRule.onNodeWithText("Add").assertDoesNotExist()
        // No Discover feed at all (removed entirely, NTP redesign) —
        // no "AI Mode", no "Page grabber".
        composeRule.onNodeWithText("Discover").assertDoesNotExist()
        composeRule.onNodeWithText("AI Mode").assertDoesNotExist()
        composeRule.onNodeWithText("Page grabber").assertDoesNotExist()
        // "Customize Chrome" pill bottom-right.
        composeRule.onNodeWithText("Customize Chrome").assertIsDisplayed()
    }

    @Test
    fun `omnibox edit mode shows the fullscreen suggestion list, no clipboard pill, and the clear button empties the field`() {
        // The clipboard holds text — the pill must still not appear:
        // the Chrome-style list never reads the clipboard.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("copied", "https://example.com/copied"),
        )
        // The dropdown lives on the page toolbar's omnibox now — the
        // NTP search bar is a plain field (round-1 simplification).
        val state = ntpState()
        state.pageUrl = "https://example.com/series"
        composeRule.setContent { BrowserScreen(state) }

        // Focus the omnibox: the fullscreen suggestion list (Chrome
        // on a phone — the focused bar switches the whole screen,
        // the suggestions are no longer an attached card), no
        // floating pill.
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.onNodeWithText("Text you copied").assertDoesNotExist()
        composeRule.onNodeWithTag("omnibox-suggestions-list").assertIsDisplayed()
        // Clear the loaded URL so the empty-query history shows.
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        // With an empty query the list shows the recent pages.
        composeRule.onAllNodesWithText("harryflix")[0].assertIsDisplayed()
        // Typing filters to the match: the page row shows the match
        // (title + URL) and the search row shows the typed query.
        composeRule.onNode(hasSetTextAction()).performTextInput("harry")
        composeRule.onNodeWithTag("omnibox-page-row").assertIsDisplayed()
        composeRule.onAllNodesWithText("harryflix")[0].assertIsDisplayed()
        composeRule.onNodeWithTag("omnibox-search-row").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("harry")
        // The clear button empties the field (and the list falls back
        // to the recent pages). assertTextEquals("") cannot prove an
        // empty field here: the placeholder lives inside the field's
        // decorationBox, so it merges into the field's semantics
        // Text and the assertion sees "Search or type a URL". The
        // placeholder showing IS the empty state — assert that.
        composeRule.onNodeWithContentDescription("Clear address bar").performClick()
        composeRule.onNodeWithText("Search or type a URL").assertIsDisplayed()
        composeRule.onAllNodesWithText("harryflix")[0].assertIsDisplayed()
    }

    @Test
    fun `omnibox history rows fill the query with the arrow`() {
        val state = ntpState()
        state.pageUrl = "https://example.com/series"
        composeRule.setContent { BrowserScreen(state) }

        // Focus the omnibox and clear the loaded URL, then type a
        // query matching both recent pages: the top match becomes
        // the page row, the other keeps its ↖ arrow.
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("example")
        composeRule.onNodeWithText("Second page").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Fill query").performClick()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("harryflix")
    }

    @Test
    fun `switcher shows the search field and the inactive group, and expands it`() {
        val state = ntpState()
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        // G4 renamed the placeholder to "Search tabs".
        composeRule.onNodeWithText("Search tabs").assertIsDisplayed()
        composeRule.onNodeWithText("New tab").assertIsDisplayed()
        // The inactive row sits below the fold on the 320x470
        // harness viewport — scroll the grid to it first.
        composeRule.onNodeWithTag("tab-switcher-grid").performScrollToIndex(1)
        composeRule.onNodeWithText("(1) inactive items").assertIsDisplayed()
        // The 15-day-old tab is hidden until the group expands.
        composeRule.onNodeWithText("Example").assertDoesNotExist()
        composeRule.onNode(hasText("(1) inactive items") and hasClickAction()).performClick()
        // The expanded card is below the fold and a lazy grid does
        // not compose off-screen items — scroll the grid to the
        // card's index first (items: 0 = New tab, 1 = inactive row,
        // 2 = the expanded inactive tab), then it exists to assert.
        composeRule.onNodeWithTag("tab-switcher-grid").performScrollToIndex(2)
        composeRule.onNodeWithText("Example").assertIsDisplayed()
        // Filtering by the search field hides the inactive group.
        composeRule.onNode(hasSetTextAction()).performTextInput("New")
        composeRule.onNodeWithText("(1) inactive items").assertDoesNotExist()
        composeRule.onNodeWithText("New tab").assertIsDisplayed()
    }

    @Test
    fun `switcher has no Recently closed section even when the host kept entries`() {
        val state = ntpState()
        state.setRecentlyClosed(
            listOf(
                BrowserTab(id = 9, title = "Closed page", engineTabId = "19", url = "https://example.com/closed"),
            ),
        )
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        // Recents live in History now, not in the tab screen: the
        // section is gone even though the host still keeps the list
        // (the Undo snackbar restores from it).
        composeRule.onNodeWithText("Recently closed (1)").assertDoesNotExist()
        composeRule.onNodeWithText("Closed page").assertDoesNotExist()
        // The switcher itself is untouched: tabs and the inactive
        // group still render.
        composeRule.onNodeWithText("New tab").assertIsDisplayed()
        // The inactive row sits below the fold on the 320x470
        // harness viewport — scroll the grid to it first.
        composeRule.onNodeWithTag("tab-switcher-grid").performScrollToIndex(1)
        composeRule.onNodeWithText("(1) inactive items").assertIsDisplayed()
    }

    @Test
    fun `closed tab page still appears in History`() {
        val state = NeoState()
        val now = System.currentTimeMillis()
        state.setHistory(
            listOf(
                HistoryEntry("https://example.com/closed", "Closed page", now),
                HistoryEntry("https://example.com/other", "Other page", now - 1000),
            ),
        )
        composeRule.setContent { HistoryScreen(state) }

        composeRule.onNodeWithText("Closed page").assertIsDisplayed()
        composeRule.onNodeWithText("Other page").assertIsDisplayed()
    }

    @Test
    fun `incognito NTP is dark with the Ghost and no history leak (spec 021 A-08)`() {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "New tab", engineTabId = "10", isIncognito = true))
        state.setCurrentTab("10", null)
        // History exists — it must NOT surface on the incognito NTP.
        state.recordVisit("https://example.com/harryflix", "harryflix")
        state.setHistory(state.history.toList())
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("You've gone Incognito").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Incognito").assertIsDisplayed()
        // The toolbar's tab count is the Ghost while incognito.
        composeRule.onNodeWithContentDescription("Incognito tab").assertIsDisplayed()
        // No pills, no shortcuts on the incognito NTP.
        composeRule.onNodeWithText("AI Mode").assertDoesNotExist()
        composeRule.onNodeWithText("harryflix").assertDoesNotExist()
    }

    @Test
    fun `switcher badges incognito cards with the Ghost (spec 021 A-08)`() {
        val state = ntpState()
        state.tabs.add(
            BrowserTab(id = 3, title = "Private", engineTabId = "12", isIncognito = true),
        )
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        // The switcher opens on the Normal segment (the current tab
        // is normal), so the incognito card is hidden until its
        // segment is selected.
        composeRule.onNodeWithText("Private").assertDoesNotExist()
        // The NTP also renders an "Incognito" chip, so the bare text
        // matches two nodes — the switcher segment is the one whose
        // merged semantics carry both the label and its live count.
        composeRule.onNode(hasText("Incognito") and hasText("1")).performClick()
        composeRule.onNodeWithText("Private").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Incognito tab").assertIsDisplayed()
    }

    @Test
    fun `long-pressing a tab card opens the tab menu (spec 021 A-09)`() {
        val state = ntpState()
        state.tabsOpen = true
        // One setContent: the sheet renders (as NeoDmApp renders it)
        // once the long-press opens the picker.
        composeRule.setContent {
            BrowserScreen(state)
            if (state.groupPickerOpen) GroupPickerSheet(state)
        }

        composeRule.onNodeWithText("New tab").performTouchInput { longClick() }
        assertTrue(state.groupPickerOpen)
        assertEquals("10", state.groupPickerTabId)
        composeRule.onNodeWithText("Move tab to group").assertIsDisplayed()
        composeRule.onNodeWithText("New group").assertIsDisplayed()
        composeRule.onNodeWithText("Duplicate tab").assertIsDisplayed()
        composeRule.onNodeWithText("Close tab").assertIsDisplayed()
    }

    @Test
    fun `switcher renders a group header with its tabs (spec 021 A-09)`() {
        val state = ntpState()
        state.tabGroups.add(
            com.neodm.ui.model.TabGroup(id = "g1", name = "Work", colorHex = 0xFFF2501B),
        )
        state.tabs.add(
            BrowserTab(id = 3, title = "Work page", engineTabId = "12", groupId = "g1"),
        )
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Work").assertIsDisplayed()
        composeRule.onNodeWithText("Work page").assertIsDisplayed()
        // The ungrouped active tab still renders below the group.
        composeRule.onNodeWithText("New tab").assertIsDisplayed()
    }

    @Test
    fun `blob download shows a determinate progress row (spec 021 A-17)`() {
        val state = ntpState()
        state.pageUrl = "https://example.com"
        state.blobDownloadProgress = com.neodm.ui.model.BlobDownloadProgress(
            filename = "file.zip", phase = "Saving", percent = 42,
        )
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Saving file.zip").assertIsDisplayed()
        composeRule.onNodeWithText("42%").assertIsDisplayed()
    }

    @Test
    fun `tab-closed snackbar shows Undo and restores on tap (spec 021 A-18)`() {
        val state = ntpState()
        val tab = state.tabs.first()
        state.closeTab(tab.id)
        assertNotNull(state.tabClosedUndo)
        composeRule.setContent {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                TabClosedUndoSnackbar(state)
            }
        }
        composeRule.onNodeWithText("Tab closed").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        assertNull(state.tabClosedUndo)
        assertTrue(state.tabs.any { it.id == tab.id })
    }

    @Test
    fun `history groups by day and the search filters it (spec 021 B-01)`() {
        val state = NeoState()
        val now = System.currentTimeMillis()
        val day = 24L * 60 * 60 * 1000
        state.setHistory(
            listOf(
                com.dreamsofts.neodm.neo.HistoryEntry("https://harryflix.example/x", "harryflix", now),
                com.dreamsofts.neodm.neo.HistoryEntry("https://example.com/second", "Second page", now - day),
                com.dreamsofts.neodm.neo.HistoryEntry("https://example.com/third", "Third page", now - 3 * day),
            ),
        )
        composeRule.setContent { HistoryScreen(state) }

        // Spec 025 UX-02 added the range-filter chips, so "Today" is
        // on screen twice: the "Today" range chip + the "Today"
        // day-group header. The grouping proof is that "Yesterday" is
        // its own header below.
        composeRule.onAllNodesWithText("Today").assertCountEquals(2)
        composeRule.onNodeWithText("Yesterday").assertIsDisplayed()
        composeRule.onNodeWithText("harryflix").assertIsDisplayed()
        // "Second page" sits below the fold (the UX-02 controls row
        // grew the header): scroll the library list to its index
        // first — items are 0 = search, 1 = controls, 2 = Today
        // header, 3 = harryflix, 4 = Yesterday header, 5 = Second
        // page — then it is displayed. The list tag lives in the
        // unmerged tree (the screen root merges semantics). Scroll
        // back to the top before typing: the search field is disposed
        // while scrolled down.
        composeRule.onNodeWithTag("library-list", useUnmergedTree = true).performScrollToIndex(5)
        composeRule.onNodeWithText("Second page").assertIsDisplayed()
        composeRule.onNodeWithTag("library-list", useUnmergedTree = true).performScrollToIndex(0)
        composeRule.onNode(hasSetTextAction()).performTextInput("harry")
        composeRule.onNodeWithText("harryflix").assertIsDisplayed()
        composeRule.onNodeWithText("Second page").assertDoesNotExist()
        composeRule.onNodeWithText("Yesterday").assertDoesNotExist()
    }

    @Test
    fun `site permissions screen lists hosts, cycles a grant, resets a site (spec 021 B-05)`() {
        val state = NeoState()
        val backing = mutableMapOf<String, MutableMap<com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant>>()
        state.onSitePermissionChanged = { host, permission, grant ->
            backing.getOrPut(host) { mutableMapOf() }[permission] = grant
            state.loadAllSitePermissions(backing.mapValues { it.value.toMap() })
        }
        backing["example.com"] = mutableMapOf(
            com.dreamsofts.neodm.browser.SitePermission.CAMERA to com.dreamsofts.neodm.browser.PermissionGrant.ALLOW,
        )
        backing["other.example"] = mutableMapOf(
            com.dreamsofts.neodm.browser.SitePermission.LOCATION to com.dreamsofts.neodm.browser.PermissionGrant.DENY,
        )
        state.loadAllSitePermissions(backing.mapValues { it.value.toMap() })
        composeRule.setContent { SitePermissionsScreen(state) }

        composeRule.onNodeWithText("example.com").assertIsDisplayed()
        composeRule.onNodeWithText("other.example").assertExists()
        composeRule.onNodeWithText("Allowed").assertIsDisplayed()
        composeRule.onNodeWithText("Blocked").assertExists()
        // Tapping the Camera grant cycles Allow -> Blocked.
        composeRule.onNodeWithText("Allowed").performClick()
        composeRule.onAllNodesWithText("Blocked").assertCountEquals(2)
        // Resetting example.com drops it from the list.
        composeRule.onAllNodesWithText("Reset")[0].performClick()
        composeRule.onNodeWithText("example.com").assertDoesNotExist()
        composeRule.onNodeWithText("other.example").assertIsDisplayed()
    }

    @Test
    fun `bookmarks filter by folder and rename through the edit dialog (spec 021 B-02)`() {
        val state = NeoState()
        state.setBookmarks(
            listOf(
                com.dreamsofts.neodm.neo.Bookmark("https://a.example/1", "Alpha", 1L),
                com.dreamsofts.neodm.neo.Bookmark("https://b.example/1", "Beta", 2L, folderId = "f1"),
            ),
        )
        state.setBookmarkFolders(
            listOf(com.dreamsofts.neodm.neo.BookmarkFolder("f1", "Work", 1L)),
        )
        composeRule.setContent { BookmarksScreen(state) }

        composeRule.onNodeWithText("Alpha").assertIsDisplayed()
        composeRule.onNodeWithText("Beta").assertIsDisplayed()
        composeRule.onNodeWithText("Work").performClick()
        composeRule.onNodeWithText("Alpha").assertDoesNotExist()
        composeRule.onNodeWithText("Beta").assertIsDisplayed()
        composeRule.onNodeWithText("All").performClick()
        composeRule.onNodeWithText("Alpha").assertIsDisplayed()
        // Edit the Beta bookmark's title through the dialog.
        composeRule.onAllNodesWithContentDescription("Edit bookmark")[1].performClick()
        composeRule.onNodeWithText("Edit bookmark").assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction())[0].performTextClearance()
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("Beta 2")
        composeRule.onNodeWithText("Save").performClick()
        composeRule.onNodeWithText("Beta 2").assertIsDisplayed()
        composeRule.onNodeWithText("Beta").assertDoesNotExist()
    }

    @Test
    fun `bookmarks show folder chips on an empty library (sim S11)`() {
        val state = NeoState()
        composeRule.setContent { BookmarksScreen(state) }

        // The chips row renders above the empty state: a new user
        // can create a folder before saving a first bookmark.
        composeRule.onNodeWithText("All").assertIsDisplayed()
        composeRule.onNodeWithText("+ New folder").assertIsDisplayed()
        composeRule.onNodeWithText("No bookmarks yet").assertIsDisplayed()
        // Creating a folder from the empty library works end to end.
        composeRule.onNodeWithText("+ New folder").performClick()
        composeRule.onNodeWithText("New folder").assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("Work")
        composeRule.onNodeWithText("Create").performClick()
        composeRule.onNodeWithText("Work").assertIsDisplayed()
    }

    @Test
    fun `active download shows a progress row under the toolbar, and tapping it opens Downloads`() {
        val state = ntpState()
        state.downloads.clear()
        state.downloads.add(
            // B1: a definite percent implies a known total — the
            // fixture carries one (42% of 100 MB) so the row may
            // show "42%"; an unknown total shows no percent.
            Download(9, "file.zip", "ZIP", 120f, 42f, DlStatus.Running, 4.2f, downloadedBytes = 42_000_000L, totalBytes = 100_000_000L),
        )
        state.downloads.add(
            Download(10, "done.pdf", "PDF", 2f, 100f, DlStatus.Done),
        )
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Downloading file.zip").assertIsDisplayed()
        composeRule.onNodeWithText("42%").assertIsDisplayed()
        composeRule.onNodeWithText("Downloading file.zip").performClick()
        assertEquals(NavTab.Downloads, state.navTab)
    }

    @Test
    fun `no progress row when nothing is running`() {
        val state = ntpState()
        state.downloads.clear()
        state.downloads.add(
            Download(10, "done.pdf", "PDF", 2f, 100f, DlStatus.Done),
        )
        state.downloads.add(
            Download(11, "paused.mp4", "MP4", 90f, 45f, DlStatus.Paused),
        )
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Downloading done.pdf").assertDoesNotExist()
        composeRule.onNodeWithText("Downloading paused.mp4").assertDoesNotExist()
    }

    @Test
    fun `multiple running downloads name the newest and count the rest`() {
        val state = ntpState()
        state.downloads.clear()
        state.downloads.add(
            // B1: a definite percent implies a known total — the
            // fixture carries one (10% of 100 MB) so the row may
            // show "10%"; an unknown total shows no percent.
            Download(9, "first.iso", "ISO", 900f, 10f, DlStatus.Running, 1.1f, downloadedBytes = 10_000_000L, totalBytes = 100_000_000L),
        )
        state.downloads.add(
            Download(10, "second.zip", "ZIP", 120f, 42f, DlStatus.Running, 4.2f),
        )
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Downloading first.iso · 2 downloading").assertIsDisplayed()
        composeRule.onNodeWithText("10%").assertIsDisplayed()
    }

    @Test
    fun `tab count caps at 99 and shows a smiley at 100 plus (spec 021 B-14)`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }
        // ntpState seeds two tabs.
        composeRule.onNodeWithText("2").assertIsDisplayed()
        state.tabs.clear()
        repeat(99) { i ->
            state.tabs.add(BrowserTab(id = i + 1L, title = "Tab", engineTabId = "${100 + i}"))
        }
        composeRule.onNodeWithText("99").assertIsDisplayed()
        state.tabs.add(BrowserTab(id = 200L, title = "Tab", engineTabId = "200"))
        composeRule.onNodeWithText(":D").assertIsDisplayed()
        composeRule.onNodeWithText("100").assertDoesNotExist()
    }

    @Test
    fun `Most Visited tiles are history-derived, one per host, no fixed shortcuts (Lane G4)`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }
        // One tile per host from real history — Wikipedia + Second
        // page (example.com). No fixed shortcut row, no "Add" tile,
        // no fifth tile hiding off-screen.
        composeRule.onNodeWithText("Wikipedia").assertIsDisplayed()
        composeRule.onNodeWithText("Second page").assertIsDisplayed()
        composeRule.onNodeWithText("YouTube").assertDoesNotExist()
        composeRule.onNodeWithText("GitHub").assertDoesNotExist()
        composeRule.onNodeWithText("Downloads").assertDoesNotExist()
        composeRule.onNodeWithText("Add").assertDoesNotExist()
        composeRule.onNodeWithText("SourceForge").assertDoesNotExist()
        composeRule.onNodeWithText("F-Droid").assertDoesNotExist()
        composeRule.onNodeWithText("Archive").assertDoesNotExist()
        composeRule.onNodeWithText("Mozilla").assertDoesNotExist()
        composeRule.onNodeWithText("Ubuntu").assertDoesNotExist()
        composeRule.onNodeWithTag("shortcutRow").assertDoesNotExist()
        // Long-press a tile removes it (Chrome's Remove); the other
        // tile stays.
        composeRule.onNodeWithText("Wikipedia").performTouchInput { longClick() }
        composeRule.onNodeWithText("Wikipedia").assertDoesNotExist()
        composeRule.onNodeWithText("Second page").assertIsDisplayed()
    }

    @Test
    fun `omnibox tap blanks the field and shows the current page as the page row, the X clears for a fresh query (Lane G4)`() {
        // Lane G4 (approved preview): tapping the bar BLANKS the
        // field — the current URL moves below, into the page row of
        // the suggestion list — and typing starts a fresh query,
        // never appends to the URL. The old cursor-at-end behaviour
        // (Lane C) is gone.
        val state = ntpState()
        state.pageUrl = "https://example.com/"
        composeRule.setContent { BrowserScreen(state) }
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("https://example.com/")
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.waitForIdle()
        // The field is blank (the placeholder shows) and the list
        // shows the current page as its page row. The field node is
        // re-fetched after the tap: focusing opens the fullscreen
        // omnibox, which disposes the toolbar field and composes a
        // fresh one — a node held across the tap would be stale.
        composeRule.onNodeWithText("Search or type a URL").assertIsDisplayed()
        composeRule.onNodeWithTag("omnibox-page-row").assertIsDisplayed()
        // Typing starts fresh — it never appends to the URL.
        composeRule.onNode(hasSetTextAction()).performTextInput("wikipedia.org")
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("wikipedia.org")
        // The pencil (Edit) fills the field with the page row's URL
        // again — here the Wikipedia match's URL.
        composeRule.onNodeWithContentDescription("Edit address").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("https://www.wikipedia.org/")
        // The X clears the field so a fresh query can be typed.
        // (assertTextEquals("") cannot prove this: the placeholder
        // merges into the field's semantics Text, so the assertion
        // would see "Search or type a URL" — the placeholder showing
        // IS the empty state.)
        composeRule.onNodeWithContentDescription("Clear address bar").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Search or type a URL").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).performTextInput("https://www.wikipedia.org")
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("https://www.wikipedia.org")
    }
}
