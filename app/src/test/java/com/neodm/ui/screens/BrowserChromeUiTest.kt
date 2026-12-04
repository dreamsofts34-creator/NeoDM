package com.neodm.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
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

    /** An NTP state: one fresh tab + one 8-day-old tab, two history entries. */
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
                    lastUsedAt = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000,
                ),
            ),
        )
        state.setCurrentTab("10", null)
        // Session history (the omnibox ranks from it) + the persisted
        // history (the Discover feed reads it).
        state.recordVisit("https://example.com/harryflix", "harryflix")
        state.recordVisit("https://example.com/second", "Second page")
        state.setHistory(state.history.toList())
        return state
    }

    @Test
    fun `NTP has one hero omnibox, the Incognito pill only, no Page grabber, no duplicated N`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        // ONE omnibox: the hero placeholder, exactly once (the top
        // row carries no omnibox on the NTP).
        composeRule.onNodeWithText("Search Google or type URL").assertIsDisplayed()
        composeRule.onAllNodesWithText("Search Google or type URL").assertCountEquals(1)
        // The engine mark is "G" (omnibox) + the GitHub shortcut
        // tile — and the old standalone "n" mark is gone entirely.
        composeRule.onAllNodesWithText("G").assertCountEquals(2)
        composeRule.onNodeWithText("n").assertDoesNotExist()
        // The single "N" is the avatar in the top row.
        composeRule.onNodeWithText("N").assertIsDisplayed()
        // The Incognito pill only — the "AI Mode" pill went with the
        // NIA strip (spec 025, owner decision) and must not come
        // back; no "Page grabber" on the NTP either.
        composeRule.onNodeWithText("AI Mode").assertDoesNotExist()
        composeRule.onNodeWithText("Incognito").assertIsDisplayed()
        composeRule.onNodeWithText("Page grabber").assertDoesNotExist()
        // The Discover feed shows the real history (no fake feed) —
        // it sits below the fold, so scroll it into view first.
        composeRule.onNodeWithText("harryflix").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `omnibox dropdown shows the clipboard row and history rows, and the arrow fills the query`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("copied", "https://example.com/copied"),
        )
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }

        // Focus the omnibox (the clipboard is read on focus).
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.onNodeWithText("Text you copied").assertIsDisplayed()
        // With an empty query the dropdown shows the recent pages.
        // Two "harryflix" nodes exist (dropdown row + Discover feed
        // row, below the fold) — the dropdown's is first in tree order.
        composeRule.onAllNodesWithText("harryflix")[0].assertIsDisplayed()
        // Typing filters to the match; the ↖ arrow fills the query.
        composeRule.onNode(hasSetTextAction()).performTextInput("harry")
        composeRule.onAllNodesWithText("harryflix")[0].assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Fill query").performClick()
        composeRule.onNode(hasSetTextAction()).assertTextEquals("harryflix")
    }

    @Test
    fun `switcher shows the search field and the inactive group, and expands it`() {
        val state = ntpState()
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithText("Search your tabs").assertIsDisplayed()
        composeRule.onNodeWithText("(1) inactive items").assertIsDisplayed()
        composeRule.onNodeWithText("New tab").assertIsDisplayed()
        // The 8-day-old tab is hidden until the group expands.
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
    fun `switcher shows Recently closed and restores from it`() {
        val state = ntpState()
        state.setRecentlyClosed(
            listOf(
                BrowserTab(id = 9, title = "Closed page", engineTabId = "19", url = "https://example.com/closed"),
            ),
        )
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        // The drawer's Recently closed section lives in the switcher
        // now (the menu's row opens this screen). It is the last
        // grid item, so scroll the grid to it first — a lazy grid
        // does not compose off-screen items (items: 0 = New tab,
        // 1 = inactive row, 2 = Recently closed).
        composeRule.onNodeWithTag("tab-switcher-grid").performScrollToIndex(2)
        composeRule.onNodeWithText("Recently closed (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Closed page").assertIsDisplayed()
    }

    @Test
    fun `switcher shows the full Recently closed list, not just five (spec 021 B-03)`() {
        val state = ntpState()
        state.setRecentlyClosed(
            (1..7).map { i ->
                BrowserTab(id = 10L + i, title = "Closed $i", engineTabId = "2$i", url = "https://example.com/$i")
            },
        )
        state.tabsOpen = true
        composeRule.setContent { BrowserScreen(state) }

        composeRule.onNodeWithTag("tab-switcher-grid").performScrollToIndex(2)
        composeRule.onNodeWithText("Recently closed (7)").assertIsDisplayed()
        // Entries 6 and 7 were hidden by the old take(5) cap — they
        // exist in the tree now (assertExists: the section is taller
        // than the viewport, so the last rows need not be on screen).
        composeRule.onNodeWithText("Closed 6").assertExists()
        composeRule.onNodeWithText("Closed 7").assertExists()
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
        // No pills, no shortcuts, no Discover feed on the incognito NTP.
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
            Download(9, "file.zip", "ZIP", 120f, 42f, DlStatus.Running, 4.2f),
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
            Download(9, "first.iso", "ISO", 900f, 10f, DlStatus.Running, 1.1f),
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
    fun `shortcuts row shows whole tiles at rest, never a half-visible fifth (spec 021 C-03)`() {
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }
        // Four tiles fill the row: the first four built-ins are whole
        // and the fifth (SourceForge) is fully hidden at rest.
        composeRule.onNodeWithText("Wikipedia").assertIsDisplayed()
        composeRule.onNodeWithText("GitHub").assertIsDisplayed()
        // The fifth tile starts at or beyond the scroll row's
        // right edge at rest — fully hidden, not half-visible.
        val rowBounds = composeRule.onNodeWithTag("shortcutRow").fetchSemanticsNode().boundsInRoot
        // CI-fix-31 (UI-7): the row is a LazyRow now, so an
        // off-screen tile is not composed at all — onAllNodes returns
        // an empty list instead of a node with empty bounds. Same
        // assertion, lazy-aware: no composed fifth tile may start
        // inside the row.
        val fifthNodes = composeRule.onAllNodesWithText("SourceForge").fetchSemanticsNodes()
        for (node in fifthNodes) {
            val bounds = node.boundsInRoot
            assertTrue(bounds.isEmpty || bounds.left >= rowBounds.right - 0.5f)
        }
        // Scrolling the row brings the fifth tile in whole. The row
        // is a LazyRow, so the off-screen tile is not composed at
        // all — scroll the lazy list to its index first, then the
        // tile exists and must sit whole inside the row.
        composeRule.onNodeWithTag("shortcutRow").performScrollToIndex(4)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SourceForge").assertIsDisplayed()
        val fifthBounds = composeRule.onNodeWithText("SourceForge").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "fifth tile must be whole after scrolling: $fifthBounds vs row $rowBounds",
            fifthBounds.left >= rowBounds.left - 0.5f && fifthBounds.right <= rowBounds.right + 0.5f,
        )
    }

    @Test
    fun `shortcut row rests tile-aligned after a swipe (UI-7)`() {
        // CI-fix-31 (UI-7): run 5, flow 07 — the LEFT swipe on
        // F-Droid left the free-scrolling row ~7–13px off, so the
        // SourceForge circle and label were clipped at the card's
        // left edge. The row snaps to tile starts now: after a
        // swipe, the leftmost visible tile is flush at the row's
        // left edge, never mid-tile.
        val state = ntpState()
        composeRule.setContent { BrowserScreen(state) }
        composeRule.waitForIdle()
        val rowNode = composeRule.onNodeWithTag("shortcutRow")
        rowNode.performTouchInput { swipeLeft() }
        rowNode.performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        // The swipe moved the row: the fifth tile is visible now.
        composeRule.onNodeWithText("SourceForge").assertIsDisplayed()
        val rowBounds = rowNode.fetchSemanticsNode().boundsInRoot
        val itemWidth = rowBounds.width / 4
        val names = listOf(
            "Wikipedia", "Archive", "GitHub", "F-Droid",
            "SourceForge", "Mozilla", "Ubuntu", "Add",
        )
        // The leftmost visible label, and the left edge a
        // tile-aligned row would put it at (its tile starts at the
        // row's left edge, the label is centred in its tile).
        fun leftmostLabel() = names.flatMap { name ->
            composeRule.onAllNodesWithText(name).fetchSemanticsNodes()
        }.map { it.boundsInRoot }
            .filter { !it.isEmpty && it.right > rowBounds.left && it.left < rowBounds.right }
            .minByOrNull { it.left }
        fun isTileAligned(label: Rect) =
            label.left >= rowBounds.left + (itemWidth - label.width) / 2 - 1f
        // CI-fix-31: the snap fling settles asynchronously — the
        // bounds read right after waitForIdle can catch the row
        // mid-snap (3px off a tile boundary in the first run).
        // Wait for the snap to land before measuring; if it never
        // lands, the snap itself is broken and the wait times out.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val leftmost = leftmostLabel()
            leftmost != null && isTileAligned(leftmost)
        }
        val leftmost = leftmostLabel()
            ?: error("no shortcut label visible after the swipe")
        // A tile-aligned row puts the leftmost label a centred
        // half-tile in from the row's left edge; a mid-tile rest
        // shifts it left by the offset (the run-5 clip).
        val expectedLeft = rowBounds.left + (itemWidth - leftmost.width) / 2
        assertTrue(
            "leftmost tile must be flush, not mid-tile: label=$leftmost row=$rowBounds",
            leftmost.left >= expectedLeft - 1f,
        )
    }

    @Test
    fun `omnibox tap then typing replaces the URL (S-11)`() {
        // CI-fix-31 (S-11): run 5, flow 06 — the centre tap placed
        // the cursor after "https://" (the tap's cursor placement
        // overwrote the focus-gain select-all) and inputText
        // inserted mid-string. Typing after a tap must replace the
        // whole URL, exactly as Chrome does.
        val state = ntpState()
        state.pageUrl = "https://example.com/"
        composeRule.setContent { BrowserScreen(state) }
        composeRule.waitForIdle()
        val field = composeRule.onNode(hasSetTextAction())
        field.assertTextEquals("https://example.com/")
        field.performClick()
        // The delayed re-select (150 ms) must land before typing:
        // the test clock does not advance suspended delays on its own.
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()
        field.performTextInput("https://www.wikipedia.org")
        composeRule.waitForIdle()
        field.assertTextEquals("https://www.wikipedia.org")
    }
}
