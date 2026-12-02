package com.neodm.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NeoState browser tests (spec 013, A5): bookmarks, history, tab
 * groups and find-in-page state. Plain JUnit — NeoState is a plain
 * class and none of these paths touch the engine; the group paths use
 * a fake [BrowserHostBridge].
 */
class NeoStateBrowserTest {

    /** A fake bridge that records group/find calls (no engine). */
    private class FakeBridge : BrowserHostBridge {
        val groups = mutableMapOf<String, String?>()
        var lastFind: String? = null
        var findNextCalls = 0
        var findPrevCalls = 0
        var clearFindCalls = 0
        var goBackCalls = 0
        var closeAllCalls = 0
        var closeAllIncognitoCalls = 0
        var lastClear: Triple<Boolean, Boolean, Boolean>? = null
        var jsAlertCalls = 0
        var jsConfirmCalls = 0
        var lastJsConfirmed: Boolean? = null
        var jsPromptCalls = 0
        var lastJsPromptValue: String? = null
        var lastSslProceed: Boolean? = null

        override fun openTab(url: String?, incognito: Boolean): BrowserTab =
            BrowserTab(1, "New tab", engineTabId = "eng-1")

        override fun closeEngineTab(engineTabId: String): Boolean = true
        override fun switchEngineTab(engineTabId: String): Boolean = true
        var lastLoadedUrl: String? = null
        override fun openOrLoadUrl(url: String) { lastLoadedUrl = url }
        override fun groupCurrentTab(): String? = "eng-1".also { groups[it] = "random-group-id" }
        override fun setTabGroup(engineTabId: String, groupId: String?): Boolean {
            groups[engineTabId] = groupId
            return true
        }

        override fun isIncognitoAvailable(): Boolean = true
        override fun incognitoUnsupportedReason(): String = ""
        override fun clearBrowsingData(history: Boolean, cookies: Boolean, cache: Boolean): Boolean {
            lastClear = Triple(history, cookies, cache)
            return true
        }
        override fun goBackCurrent(): Boolean {
            goBackCalls++
            return false
        }
        override fun goForwardCurrent(): Boolean = false
        override fun reloadCurrent() {}
        override fun setDesktopSite(enabled: Boolean) {}
        override fun findInPage(query: String) { lastFind = query }
        override fun findNext() { findNextCalls++ }
        override fun findPrevious() { findPrevCalls++ }
        override fun clearFind() { clearFindCalls++ }

        // Spec 015 (§4): the new page actions / tab management /
        // page-request answers — no-ops here (the fake has no engine).
        override fun recentlyClosedTabs(): List<BrowserTab> = emptyList()
        override fun restoreClosedTab(engineTabId: String?): BrowserTab? = null
        override fun closeAllTabs() { closeAllCalls++ }
        override fun closeAllIncognitoTabs() { closeAllIncognitoCalls++ }
        override fun duplicateTab(engineTabId: String): BrowserTab? = null
        override fun shareCurrentPage() {}
        override fun copyCurrentLink() {}
        override fun openInExternalBrowser() {}
        var lastHomeScreenName: String? = null
        override fun addToHomeScreen(name: String) { lastHomeScreenName = name }
        var showBlockedPopupCalls = 0
        var allowPopupsCalls = 0
        var dismissBlockedPopupCalls = 0
        override fun showBlockedPopup(): Boolean { showBlockedPopupCalls++; return true }
        override fun allowPopupsForSite(): Boolean { allowPopupsCalls++; return true }
        override fun dismissBlockedPopup() { dismissBlockedPopupCalls++ }
        override fun printCurrentPage() {}
        override fun backForwardEntries(): Pair<List<com.dreamsofts.neodm.browser.NavHistoryEntry>, Int> =
            emptyList<com.dreamsofts.neodm.browser.NavHistoryEntry>() to -1

        override fun setPageDarkMode(dark: Boolean) {}
        override fun answerPermissionRequest(allow: Boolean, remember: Boolean) {}
        override fun answerGeolocation(allow: Boolean, remember: Boolean) {}
        override fun answerFileChooser(uris: List<String>?) {}
        override fun answerJsAlert() { jsAlertCalls++ }
        override fun answerJsConfirm(confirmed: Boolean) { jsConfirmCalls++; lastJsConfirmed = confirmed }
        override fun answerJsPrompt(value: String?) { jsPromptCalls++; lastJsPromptValue = value }
        override fun answerHttpAuth(username: String?, password: String?) {}
        override fun answerFormResubmission(resubmit: Boolean) {}
        override fun answerExternalUrl(open: Boolean) {}
        override fun answerSslError(proceed: Boolean) { lastSslProceed = proceed }
        override fun answerAppLaunch(chosen: com.dreamsofts.neodm.fulguris.AppLaunchOption?, remember: Boolean) {}
        override fun answerBlobDownloadConfirm(confirmed: Boolean) {}
        override fun answerBlockedLocalFile(allow: Boolean) {}
        override fun hideFullscreen() {}
    }

    private fun stateWithTab(): NeoState {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(1, "Example", engineTabId = "eng-1", url = "https://example.com"))
        return state
    }

    @Test
    fun `bookmark toggle saves and removes the current page`() {
        val state = stateWithTab()
        state.pageUrl = "https://example.com"
        assertFalse(state.isBookmarked("https://example.com"))
        assertTrue(state.toggleBookmarkCurrent())
        assertTrue(state.isBookmarked("https://example.com"))
        assertEquals(1, state.bookmarks.size)
        assertFalse(state.toggleBookmarkCurrent())
        assertFalse(state.isBookmarked("https://example.com"))
        assertTrue(state.bookmarks.isEmpty())
    }

    @Test
    fun `bookmarking the same page twice keeps one row`() {
        val state = stateWithTab()
        state.pageUrl = "https://example.com"
        state.addBookmarkCurrent()
        assertFalse(state.addBookmarkCurrent())
        assertEquals(1, state.bookmarks.size)
    }

    @Test
    fun `recordVisit feeds both the session list and the persisted history`() {
        val state = stateWithTab()
        state.recordVisit("https://example.com", "Example")
        assertEquals(1, state.visitedPages.size)
        assertEquals(1, state.history.size)
        assertEquals("https://example.com", state.history[0].url)
        // A second visit to the same URL dedupes (newest first, one row).
        state.recordVisit("https://example.com", "Example")
        assertEquals(1, state.visitedPages.size)
        assertEquals(1, state.history.size)
    }

    @Test
    fun `recordVisit with incognito leaves no history anywhere (spec 021 A-02)`() {
        val state = stateWithTab()
        state.recordVisit("https://secret.example", "Secret", incognito = true)
        assertTrue(state.visitedPages.isEmpty())
        assertTrue(state.history.isEmpty())
        // A normal visit still records.
        state.recordVisit("https://example.com", "Example", incognito = false)
        assertEquals(1, state.visitedPages.size)
        assertEquals(1, state.history.size)
        assertEquals("https://example.com", state.history[0].url)
    }

    @Test
    fun `back on a page with history goes back, not to the NTP (spec 021 A-01)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.canGoBack = true
        state.handleBack()
        assertEquals(1, bridge.goBackCalls)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `back on a page at its first entry drops to the NTP (spec 021 A-01)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com"
        state.canGoBack = false
        state.handleBack()
        assertEquals(0, bridge.goBackCalls)
        assertNull(state.pageUrl)
    }

    @Test
    fun `back on the NTP returns to the Downloads tab (spec 021 A-01)`() {
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = null
        state.handleBack()
        assertEquals(NavTab.Downloads, state.navTab)
    }

    @Test
    fun `back in fullscreen exits fullscreen first (spec 021 A-01)`() {
        val state = stateWithTab()
        state.fullscreenActive = true
        state.pageUrl = "https://example.com"
        state.canGoBack = true
        state.handleBack()
        assertFalse(state.fullscreenActive)
        assertEquals("https://example.com", state.pageUrl)
    }

    @Test
    fun `close all tabs routes to the bridge (spec 021 A-15)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.closeAllTabs()
        assertEquals(1, bridge.closeAllCalls)
        state.closeAllIncognitoTabs()
        assertEquals(1, bridge.closeAllIncognitoCalls)
    }

    @Test
    fun `clear browsing data opens the dialog, never clears directly (spec 021 A-06)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.requestClearBrowsingData()
        assertTrue(state.clearDataDialogOpen)
        assertNull(bridge.lastClear)
    }

    @Test
    fun `confirm clear with All time removes all history and calls the bridge (spec 021 A-06)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        val now = System.currentTimeMillis()
        state.visitedPages.add(VisitedPage("https://old.example", "Old", now - 2 * 60 * 60 * 1000))
        state.visitedPages.add(VisitedPage("https://new.example", "New", now))
        state.history.add(com.dreamsofts.neodm.neo.HistoryEntry("https://old.example", "Old", now - 2 * 60 * 60 * 1000))
        state.history.add(com.dreamsofts.neodm.neo.HistoryEntry("https://new.example", "New", now))
        state.requestClearBrowsingData()
        state.confirmClearBrowsingData(NeoState.ClearDataRange.AllTime, true, true, true)
        assertFalse(state.clearDataDialogOpen)
        assertTrue(state.visitedPages.isEmpty())
        assertTrue(state.history.isEmpty())
        assertEquals(Triple(true, true, true), bridge.lastClear)
    }

    @Test
    fun `confirm clear with Last hour keeps entries older than the range (spec 021 A-06)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        val now = System.currentTimeMillis()
        state.visitedPages.add(VisitedPage("https://old.example", "Old", now - 2 * 60 * 60 * 1000))
        state.visitedPages.add(VisitedPage("https://new.example", "New", now))
        state.history.add(com.dreamsofts.neodm.neo.HistoryEntry("https://old.example", "Old", now - 2 * 60 * 60 * 1000))
        state.history.add(com.dreamsofts.neodm.neo.HistoryEntry("https://new.example", "New", now))
        state.confirmClearBrowsingData(NeoState.ClearDataRange.LastHour, true, false, false)
        assertEquals(listOf("https://old.example"), state.visitedPages.map { it.url })
        assertEquals(listOf("https://old.example"), state.history.map { it.url })
        assertEquals(Triple(true, false, false), bridge.lastClear)
    }

    @Test
    fun `confirm clear with nothing checked does nothing (spec 021 A-06)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.recordVisit("https://example.com", "Example")
        state.requestClearBrowsingData()
        state.confirmClearBrowsingData(NeoState.ClearDataRange.AllTime, false, false, false)
        assertTrue(state.clearDataDialogOpen)
        assertEquals(1, state.visitedPages.size)
        assertNull(bridge.lastClear)
    }

    @Test
    fun `page error maps the WebView description to code plus friendly text (spec 021 A-13)`() {
        val mapped = pageErrorFor(
            "https://example.com/dead",
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP,
            "net::ERR_NAME_NOT_RESOLVED",
        )
        assertEquals("ERR_NAME_NOT_RESOLVED", mapped.code)
        assertTrue(mapped.friendly.contains("couldn't be found"))
        assertEquals("net::ERR_NAME_NOT_RESOLVED", mapped.details)
        // Without a net:: description, the code comes from the int.
        val timedOut = pageErrorFor(
            "https://example.com/slow",
            android.webkit.WebViewClient.ERROR_TIMEOUT,
            null,
        )
        assertEquals("ERR_CONNECTION_TIMED_OUT", timedOut.code)
        assertTrue(timedOut.friendly.contains("too long"))
        assertNull(timedOut.details)
        val unknown = pageErrorFor("https://example.com/x", android.webkit.WebViewClient.ERROR_UNKNOWN, null)
        assertEquals("ERR_FAILED", unknown.code)
    }

    @Test
    fun `js dialogs route to the themed dialog and answer the bridge (spec 021 A-14)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showJsDialog(JsDialogInfo(JsDialogKind.Alert, "example.com", "Hello", ""))
        assertEquals(JsDialogKind.Alert, state.jsDialog?.kind)
        state.answerJsDialog("")
        assertNull(state.jsDialog)
        assertEquals(1, bridge.jsAlertCalls)
        state.showJsDialog(JsDialogInfo(JsDialogKind.Confirm, "example.com", "Are you sure?", ""))
        state.answerJsDialog("")
        assertEquals(1, bridge.jsConfirmCalls)
        assertEquals(true, bridge.lastJsConfirmed)
        state.showJsDialog(JsDialogInfo(JsDialogKind.Confirm, "example.com", "Are you sure?", ""))
        state.answerJsDialog(null)
        assertEquals(2, bridge.jsConfirmCalls)
        assertEquals(false, bridge.lastJsConfirmed)
        state.showJsDialog(JsDialogInfo(JsDialogKind.Prompt, "example.com", "Your name?", "Neo"))
        state.answerJsDialog("Ali")
        assertEquals(1, bridge.jsPromptCalls)
        assertEquals("Ali", bridge.lastJsPromptValue)
    }

    @Test
    fun `blocked pop-up snackbar shows, allows and dismisses (spec 021 B-09)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        state.showBlockedPopup("example.com")
        assertEquals("example.com", state.blockedPopupDomain)
        state.showBlockedPopupOnce()
        assertNull(state.blockedPopupDomain)
        assertEquals(1, fake.showBlockedPopupCalls)
        state.showBlockedPopup("example.com")
        state.allowBlockedPopupForSite()
        assertNull(state.blockedPopupDomain)
        assertEquals(1, fake.allowPopupsCalls)
        state.showBlockedPopup("example.com")
        state.dismissBlockedPopup()
        assertNull(state.blockedPopupDomain)
        assertEquals(1, fake.dismissBlockedPopupCalls)
    }

    @Test
    fun `add to home screen edits the name before pinning (spec 021 B-08)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        // No page open: the menu action toasts and opens nothing.
        state.addToHomeScreen()
        assertNull(state.addToHomeScreenName)
        // A page open: the dialog opens prefilled with the page title.
        state.tabs.add(BrowserTab(1, "Example Site", engineTabId = "eng-1", url = "https://example.com"))
        state.setCurrentTab("eng-1", null)
        state.pageUrl = "https://example.com"
        state.addToHomeScreen()
        assertEquals("Example Site", state.addToHomeScreenName)
        // Save pins under the edited name.
        state.confirmAddToHomeScreen("My Example")
        assertNull(state.addToHomeScreenName)
        assertEquals("My Example", fake.lastHomeScreenName)
        // Cancel pins nothing; a blank name pins nothing.
        state.addToHomeScreen()
        state.cancelAddToHomeScreen()
        assertEquals("My Example", fake.lastHomeScreenName)
        state.addToHomeScreen()
        state.confirmAddToHomeScreen("   ")
        assertEquals("My Example", fake.lastHomeScreenName)
    }

    @Test
    fun `long-press menu copies link text, groups a new tab, lenses an image (spec 021 B-07)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        val copied = mutableListOf<String>()
        state.onCopyLink = { copied.add(it) }

        // Copy link text: only when the page gave anchor text.
        state.showLinkMenu("https://example.com/page", "Click here")
        assertEquals("Click here", state.linkMenuText)
        state.copyLinkText()
        assertEquals(listOf("Click here"), copied)
        assertNull(state.linkMenuUrl)
        state.showLinkMenu("https://example.com/page", null)
        assertNull(state.linkMenuText)
        state.copyLinkText()
        assertEquals(1, copied.size)

        // Open in new tab in group: the new tab's picker opens.
        state.showLinkMenu("https://example.com/page", "Click here")
        state.openLinkInNewTabInGroup()
        assertTrue(state.groupPickerOpen)
        assertEquals("eng-1", state.groupPickerTabId)

        // Google Lens: the image URL travels encoded to Lens.
        state.showImageMenu("https://example.com/pic.jpg?x=1&y=2", null)
        state.searchImageWithLens()
        assertEquals(
            "https://lens.google.com/uploadbyurl?url=https%3A%2F%2Fexample.com%2Fpic.jpg%3Fx%3D1%26y%3D2",
            fake.lastLoadedUrl,
        )
        assertNull(state.imageMenuUrl)
    }

    @Test
    fun `browser privacy settings apply and re-apply to the tab (spec 021 B-06)`() {
        val state = NeoState()
        val reloads = mutableListOf<Boolean>()
        state.onBrowserSettingsChanged = { reload -> reloads.add(reload) }
        state.applyDataSaver(true)
        assertTrue(state.dataSaver)
        state.applyDnt(true)
        assertTrue(state.dntEnabled)
        state.applyGpc(true)
        assertTrue(state.gpcEnabled)
        state.applySafeBrowsing(false)
        assertFalse(state.safeBrowsing)
        state.applyTextScale(100)
        assertEquals(100, state.textScale)
        // Header changes reload the tab; Safe Browsing / text size do not.
        assertEquals(listOf(true, true, true, false, false), reloads)
        // Re-applying the same value is a no-op (no hook call).
        state.applyDataSaver(true)
        assertEquals(5, reloads.size)
        // Text size clamps to 0–150 (50%–200%).
        state.applyTextScale(999)
        assertEquals(150, state.textScale)
        state.applyTextScale(-5)
        assertEquals(0, state.textScale)
    }

    @Test
    fun `ad-block toggle reloads the current tab (spec 021 B-13)`() {
        val state = NeoState()
        val reloads = mutableListOf<Boolean>()
        state.onBrowserSettingsChanged = { reload -> reloads.add(reload) }
        assertTrue(state.adBlock)
        state.applyAdBlock(false)
        assertFalse(state.adBlock)
        state.applyAdBlock(true)
        assertTrue(state.adBlock)
        // Both flips reload the tab (blocking only changes what the
        // page shows after a reload); a same-value apply is a no-op.
        assertEquals(listOf(true, true), reloads)
        state.applyAdBlock(true)
        assertEquals(2, reloads.size)
    }

    @Test
    fun `homepage normalises and the Home button loads it (spec 021 B-06)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        assertNull(state.setHomepageUrl("  "))
        assertNull(state.homepageUrl)
        assertEquals("https://example.com", state.setHomepageUrl("example.com"))
        assertEquals("https://example.com/x", state.setHomepageUrl("https://example.com/x"))
        state.goHome()
        assertEquals("https://example.com/x", fake.lastLoadedUrl)
        // No homepage: the Home button shows the NTP (pageUrl null, no load).
        state.setHomepageUrl(null)
        fake.lastLoadedUrl = null
        state.pageUrl = "https://example.com"
        state.goHome()
        assertNull(state.pageUrl)
        assertNull(fake.lastLoadedUrl)
    }

    @Test
    fun `site permissions list filters resets and cycles (spec 021 B-05)`() {
        val state = NeoState()
        val backing = mutableMapOf<String, MutableMap<com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant>>()
        state.onSitePermissionChanged = { host, permission, grant ->
            backing.getOrPut(host) { mutableMapOf() }[permission] = grant
            state.loadAllSitePermissions(backing.mapValues { it.value.toMap() })
        }
        backing["example.com"] = mutableMapOf(
            com.dreamsofts.neodm.browser.SitePermission.CAMERA to com.dreamsofts.neodm.browser.PermissionGrant.ALLOW,
            com.dreamsofts.neodm.browser.SitePermission.LOCATION to com.dreamsofts.neodm.browser.PermissionGrant.ASK,
        )
        backing["ask-only.example"] = mutableMapOf(
            com.dreamsofts.neodm.browser.SitePermission.MICROPHONE to com.dreamsofts.neodm.browser.PermissionGrant.ASK,
        )
        state.loadAllSitePermissions(backing.mapValues { it.value.toMap() })
        assertEquals(setOf("example.com"), state.sitesWithDecisions().keys)
        state.resetSitePermissions("example.com")
        assertTrue(state.sitesWithDecisions().isEmpty())
        state.onSitePermissionChanged?.invoke(
            "example.com",
            com.dreamsofts.neodm.browser.SitePermission.CAMERA,
            com.dreamsofts.neodm.browser.PermissionGrant.DENY,
        )
        assertEquals(
            com.dreamsofts.neodm.browser.PermissionGrant.DENY,
            state.sitesWithDecisions()["example.com"]?.get(com.dreamsofts.neodm.browser.SitePermission.CAMERA),
        )
        state.resetAllSitePermissions()
        assertTrue(state.sitesWithDecisions().isEmpty())
    }

    @Test
    fun `default browser state and request hook (spec 021 B-04)`() {
        val state = NeoState()
        assertNull(state.isDefaultBrowser)
        state.setDefaultBrowser(false)
        assertEquals(false, state.isDefaultBrowser)
        var requested = false
        state.onRequestDefaultBrowser = { requested = true }
        state.requestDefaultBrowser()
        assertTrue(requested)
        state.setDefaultBrowser(true)
        assertEquals(true, state.isDefaultBrowser)
    }

    @Test
    fun `bookmarks rename edit url and folders (spec 021 B-02)`() {
        val state = NeoState()
        state.setBookmarks(
            listOf(
                com.dreamsofts.neodm.neo.Bookmark("https://a.example/1", "Alpha", 1L),
                com.dreamsofts.neodm.neo.Bookmark("https://b.example/1", "Beta", 2L),
            ),
        )
        assertTrue(state.renameBookmark("https://a.example/1", "Alpha 2"))
        assertEquals("Alpha 2", state.bookmarks.first { it.url == "https://a.example/1" }.title)
        assertFalse(state.renameBookmark("https://a.example/1", "  "))
        assertFalse(state.renameBookmark("https://nope.example/", "X"))
        assertTrue(state.editBookmarkUrl("https://b.example/1", "https://b.example/2"))
        assertEquals("https://b.example/2", state.bookmarks.first { it.title == "Beta" }.url)
        assertFalse(state.editBookmarkUrl("https://b.example/2", "https://a.example/1"))
        assertFalse(state.editBookmarkUrl("https://b.example/2", "  "))
        val folder = state.createBookmarkFolder("Work")
        assertNotNull(folder)
        assertNull(state.createBookmarkFolder("  "))
        state.moveBookmarkToFolder("https://a.example/1", folder!!.id)
        assertEquals(folder.id, state.bookmarks.first { it.url == "https://a.example/1" }.folderId)
        assertEquals(1, state.bookmarks.filter { it.folderId == folder.id }.size)
        state.deleteBookmarkFolder(folder.id)
        assertTrue(state.bookmarkFolders.isEmpty())
        assertTrue(state.bookmarks.none { it.folderId != null })
    }

    @Test
    fun `history archive keeps past 100 entries and prunes 90-day-old ones (spec 021 B-01)`() {
        val state = NeoState()
        for (i in 1..150) {
            state.recordVisit("https://example.com/p$i", "Page $i")
        }
        // The omnibox working set stays at 100; the archive keeps all 150.
        assertEquals(100, state.visitedPages.size)
        assertEquals(150, state.history.size)
        // A 91-day-old entry is dropped on the next visit.
        state.history.add(
            0,
            com.dreamsofts.neodm.neo.HistoryEntry(
                "https://example.com/old", "Old",
                System.currentTimeMillis() - 91L * 24 * 60 * 60 * 1000,
            ),
        )
        state.recordVisit("https://example.com/new", "New")
        assertTrue(state.history.none { it.url == "https://example.com/old" })
        assertEquals(151, state.history.size)
    }

    @Test
    fun `closing a tab offers undo and restores it (spec 021 A-18)`() {
        val state = stateWithTab()
        state.closeTab(1)
        assertEquals("Example", state.tabClosedUndo?.tab?.title)
        assertTrue(state.tabs.none { it.id == 1L })
        state.undoCloseTab()
        assertNull(state.tabClosedUndo)
        assertTrue(state.tabs.any { it.id == 1L })
    }

    @Test
    fun `closing an incognito tab offers no undo (spec 021 A-18)`() {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(1, "Private", engineTabId = "eng-1", isIncognito = true))
        state.closeTab(1)
        assertNull(state.tabClosedUndo)
    }

    @Test
    fun `group picker opens, creates a group and moves the tab (spec 021 A-09)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openGroupPicker("eng-1")
        assertTrue(state.groupPickerOpen)
        assertEquals("eng-1", state.groupPickerTabId)
        val group = state.createGroupForTab("eng-1")
        assertNotNull(group)
        assertEquals("Group 1", group!!.name)
        assertTrue(state.tabGroups.any { it.id == group.id })
        state.moveTabToGroup("eng-1", group.id)
        assertFalse(state.groupPickerOpen)
        assertNull(state.groupPickerTabId)
        assertEquals(group.id, bridge.groups["eng-1"])
        // The tab's group assignment filters the switcher lists.
        state.tabs[0] = state.tabs[0].copy(groupId = group.id)
        assertEquals(listOf(state.tabs[0]), state.tabsInGroup(group.id))
        assertTrue(state.ungroupedTabs().isEmpty())
        state.moveTabToGroup("eng-1", null)
        assertNull(bridge.groups["eng-1"])
    }

    @Test
    fun `currentBrowserTab follows the current engine tab (spec 021 A-08)`() {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.addAll(
            listOf(
                BrowserTab(1, "Example", engineTabId = "eng-1", url = "https://example.com"),
                BrowserTab(2, "New tab", engineTabId = "eng-2", isIncognito = true),
            ),
        )
        assertNull(state.currentBrowserTab)
        state.setCurrentTab("eng-1", null)
        assertEquals(false, state.currentBrowserTab?.isIncognito)
        state.setCurrentTab("eng-2", null)
        assertEquals(true, state.currentBrowserTab?.isIncognito)
        assertEquals("New tab", state.currentBrowserTab?.title)
    }

    @Test
    fun `ssl error shows the interstitial and answers without remember (spec 021 A-07)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showSslError("example.com", "NET::ERR_CERT_AUTHORITY_INVALID", "SSL error on example.com")
        val pending = state.sslErrorRequest
        assertNotNull(pending)
        assertEquals("example.com", pending!!.domain)
        assertEquals("NET::ERR_CERT_AUTHORITY_INVALID", pending.code)
        state.answerSslError(false)
        assertNull(state.sslErrorRequest)
        assertEquals(false, bridge.lastSslProceed)
        state.showSslError("example.com", "NET::ERR_CERT_DATE_INVALID", "SSL error on example.com")
        state.answerSslError(true)
        assertEquals(true, bridge.lastSslProceed)
    }

    @Test
    fun `history delete and clear work`() {
        val state = stateWithTab()
        state.recordVisit("https://a.dev", "A")
        state.recordVisit("https://b.dev", "B")
        assertEquals(2, state.history.size)
        val first = state.history[0]
        state.deleteHistoryEntry(first.url, first.visitedAt)
        assertEquals(1, state.history.size)
        state.clearHistory()
        assertTrue(state.history.isEmpty())
    }

    @Test
    fun `groupCurrentTab names the group and assigns the tab`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.groupCurrentTab()
        assertEquals(1, state.tabGroups.size)
        assertEquals("Group 1", state.tabGroups[0].name)
        assertEquals(state.tabGroups[0].id, bridge.groups["eng-1"])
    }

    @Test
    fun `moveTabToGroup and removeTabGroup work`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.groupCurrentTab()
        val groupId = state.tabGroups[0].id
        // The real host re-syncs the UI tabs from the engine after
        // every setGroup (syncTabsToState); the fake bridge does not,
        // so the test mirrors that sync here.
        state.tabs[0] = state.tabs[0].copy(groupId = groupId)
        state.moveTabToGroup("eng-1", null)
        assertEquals(null, bridge.groups["eng-1"])
        state.tabs[0] = state.tabs[0].copy(groupId = null)
        state.moveTabToGroup("eng-1", groupId)
        assertEquals(groupId, bridge.groups["eng-1"])
        state.tabs[0] = state.tabs[0].copy(groupId = groupId)
        state.removeTabGroup(groupId)
        assertTrue(state.tabGroups.isEmpty())
        assertEquals(null, bridge.groups["eng-1"])
    }

    @Test
    fun `find bar state and bridge calls work`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openFindBar()
        assertTrue(state.findBarOpen)
        state.findInPage("hello")
        assertEquals("hello", bridge.lastFind)
        assertEquals("hello", state.findQuery)
        state.findNext()
        assertEquals(1, bridge.findNextCalls)
        state.findPrevious()
        assertEquals(1, bridge.findPrevCalls)
        state.onFindResult(3, 12, true)
        assertEquals(3, state.findCurrent)
        assertEquals(12, state.findTotal)
        assertTrue(state.findFound)
        state.closeFindBar()
        assertFalse(state.findBarOpen)
        assertEquals(1, bridge.clearFindCalls)
    }

    @Test
    fun `find with a blank query clears the count`() {
        val state = stateWithTab()
        state.openFindBar()
        state.findInPage("hello")
        state.onFindResult(2, 5, true)
        state.findInPage("   ")
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
    }

    @Test
    fun `rerunFindIfOpen resets the counts and re-runs the query (spec 022 S-1)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openFindBar()
        state.findInPage("needle")
        state.onFindResult(3, 12, true)
        bridge.lastFind = null
        // The host calls this on page commit / tab switch: the counts
        // belong to the new page, the bar stays open, the query is kept.
        state.rerunFindIfOpen()
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
        assertTrue(state.findFound)
        assertTrue(state.findBarOpen)
        assertEquals("needle", state.findQuery)
        assertEquals("needle", bridge.lastFind)
    }

    @Test
    fun `rerunFindIfOpen is a no-op with a closed bar or a blank query (spec 022 S-1)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        // Closed bar: nothing re-runs.
        state.findQuery = "needle"
        bridge.lastFind = null
        state.rerunFindIfOpen()
        assertNull(bridge.lastFind)
        // Open bar, blank query: nothing re-runs.
        state.openFindBar()
        state.rerunFindIfOpen()
        assertNull(bridge.lastFind)
    }
}
