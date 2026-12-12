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
        var lastSslAlwaysIgnore: String? = null
        var lastOpenTabConfirm: Boolean? = null
        var lastFileChooserAnswer: List<String>? = null
        var tabCreateFailedDismissCalls = 0
        var closeBrowserCalls = 0

        // Spec 025 Batch G1 (§9): the blocked-download snackbar's
        // "Allow" — the hand-off re-opens the editor bypassing the
        // ad-block check for this one download.
        var lastAllowedDownloadUrl: String? = null
        override fun allowBlockedDownload(url: String) { lastAllowedDownloadUrl = url }
        var lastLinkEditor: Triple<String, String?, Long?>? = null
        override fun openLinkDownloadEditor(url: String, mimeType: String?, sizeBytes: Long?) {
            lastLinkEditor = Triple(url, mimeType, sizeBytes)
        }

        override fun openTab(url: String?, incognito: Boolean): BrowserTab =
            BrowserTab(1, "New tab", engineTabId = "eng-1").also {
                lastOpenedTabUrl = url
                lastOpenedTabIncognito = incognito
            }
        var lastOpenedTabUrl: String? = null
        var lastOpenedTabIncognito: Boolean? = null

        // Spec 025 UX-02: the background-tab / share / copy-link calls.
        var lastBackgroundTabUrl: String? = null
        var lastBackgroundTabIncognito: Boolean? = null
        override fun openTabInBackground(url: String, incognito: Boolean): BrowserTab {
            lastBackgroundTabUrl = url
            lastBackgroundTabIncognito = incognito
            return BrowserTab(2, "Background tab", engineTabId = "eng-2")
        }
        var lastSharedUrl: String? = null
        var lastSharedTitle: String? = null
        override fun shareUrl(url: String, title: String?) {
            lastSharedUrl = url
            lastSharedTitle = title
        }
        var lastCopiedLink: String? = null
        override fun copyLink(url: String) { lastCopiedLink = url }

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
            // Sim run 2 S11: the real bridge reports live whether an
            // entry was actually consumed — model that contract, not
            // a constant false: one entry per call until the history
            // is exhausted, then false (a no-op re-issue).
            return if (goBackEntries > 0) {
                goBackEntries--
                true
            } else {
                false
            }
        }
        /** Back-history depth the fake models (default: one entry). */
        var goBackEntries = 1
        var goForwardCalls = 0
        /** Forward-history depth the fake models (default: none). */
        var goForwardEntries = 0
        override fun goForwardCurrent(): Boolean {
            goForwardCalls++
            // Mirror of goBackCurrent: one entry per call until the
            // forward history is exhausted, then false.
            return if (goForwardEntries > 0) {
                goForwardEntries--
                true
            } else {
                false
            }
        }
        override fun reloadCurrent() {}
        override fun onTabCreateFailedDismissed() { tabCreateFailedDismissCalls++ }
        override fun closeBrowser() { closeBrowserCalls++ }
        override fun answerSslErrorAlwaysIgnore(domain: String) { lastSslAlwaysIgnore = domain }
        override fun answerOpenTabConfirm(allow: Boolean) { lastOpenTabConfirm = allow }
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
        var openInExternalBrowserCalls = 0
        override fun openInExternalBrowser() { openInExternalBrowserCalls++ }
        var lastHomeScreenName: String? = null
        override fun addToHomeScreen(name: String) { lastHomeScreenName = name }
        var showBlockedPopupCalls = 0
        var allowPopupsCalls = 0
        var dismissBlockedPopupCalls = 0
        override fun showBlockedPopup(): Boolean { showBlockedPopupCalls++; return true }
        override fun allowPopupsForSite(): Boolean { allowPopupsCalls++; return true }
        override fun dismissBlockedPopup() { dismissBlockedPopupCalls++ }
        var startHideElementPickerCalls = 0
        var stopHideElementPickerCalls = 0
        var lastConfirmHideElement: Pair<String, String>? = null
        var dismissHideElementConfirmCalls = 0
        override fun startHideElementPicker() { startHideElementPickerCalls++ }
        override fun stopHideElementPicker() { stopHideElementPickerCalls++ }
        override fun confirmHideElement(domain: String, selector: String) { lastConfirmHideElement = domain to selector }
        override fun dismissHideElementConfirm() { dismissHideElementConfirmCalls++ }
        override fun printCurrentPage() {}
        /** The tab's back/forward list the fake models (default: no tab). */
        var fakeBackForward: Pair<List<com.dreamsofts.neodm.browser.NavHistoryEntry>, Int> =
            emptyList<com.dreamsofts.neodm.browser.NavHistoryEntry>() to -1
        override fun backForwardEntries(): Pair<List<com.dreamsofts.neodm.browser.NavHistoryEntry>, Int> =
            fakeBackForward

        override fun setPageDarkMode(dark: Boolean) {}
        override fun answerPermissionRequest(allow: Boolean, remember: Boolean) {}
        override fun answerGeolocation(allow: Boolean, remember: Boolean) {}
        override fun answerFileChooser(uris: List<String>?) { lastFileChooserAnswer = uris }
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
    fun `go() keeps the page URL across bottom-tab switches (phone-failure UX)`() {
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.go(NavTab.Downloads)
        assertEquals(NavTab.Downloads, state.navTab)
        assertEquals("https://example.com/page", state.pageUrl)
        state.go(NavTab.Browser)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `app launches on the Browser tab (owner call 2026-12-03)`() {
        val state = NeoState()
        assertEquals(NavTab.Browser, state.navTab)
    }

    @Test
    fun `starting a download from the browser stays in the browser (phone-failure UX)`() {
        val state = NeoState()
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/search?q=neo"
        state.activeIsWifi = true // skip the warn gate: the start must land, not park
        state.startDownload("https://cdn.example.org/file.zip")
        assertEquals(NavTab.Browser, state.navTab)
        assertEquals("https://example.com/search?q=neo", state.pageUrl)
        // No success is claimed here (phone-failure audit): the row
        // appearing is the feedback, never a "Download started"
        // toast before the engine has run.
        assertNull(state.toastMessage)
        assertEquals(DlFilter.All, state.filter)
        assertEquals(1, state.downloads.count { it.name == "file.zip" })
    }

    @Test
    fun `back on Downloads with a page open does not drive the hidden WebView (phone-failure UX)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.canGoBack = true
        state.go(NavTab.Downloads)
        state.handleBack()
        assertEquals(0, bridge.goBackCalls)
        assertEquals(NavTab.Downloads, state.navTab)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `blocked download shows the notice and Allow once clears it (phone-failure UX)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showBlockedDownloadNotice = true
        state.showBlockedDownload("https://cdn.example.org/file.zip", "||ads.example^")
        assertEquals("https://cdn.example.org/file.zip", state.blockedDownloadUrl)
        assertEquals("||ads.example^", state.blockedDownloadRule)
        state.allowBlockedDownloadOnce()
        assertNull(state.blockedDownloadUrl)
        assertEquals("https://cdn.example.org/file.zip", bridge.lastAllowedDownloadUrl)
    }

    @Test
    fun `blocked download stays silent when the notice is off (phone-failure UX)`() {
        val state = stateWithTab()
        state.showBlockedDownloadNotice = false
        state.showBlockedDownload("https://cdn.example.org/file.zip", "||ads.example^")
        assertNull(state.blockedDownloadUrl)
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
    fun `rapid double Back after the last entry drops to the NTP (sim run 2 S11)`() {
        // Tab 3's history is [github.com, example.com]; Back #1
        // consumes the last entry (back to github.com). Back #2
        // fires 0.37 s later, while github.com is still loading —
        // the cached canGoBack is still true (the host refreshes it
        // only on tab-change), so the old code re-issued goBack()
        // against the consumed entry (a no-op) and the tab stayed
        // on github.com instead of dropping to the NTP.
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com"
        state.canGoBack = true
        state.handleBack()
        assertEquals(1, bridge.goBackCalls)
        assertEquals("https://example.com", state.pageUrl)
        // The cached flag is still true — no tab-change happened
        // between the two Backs, exactly the stale mid-navigation
        // state from the run.
        assertTrue(state.canGoBack)
        state.handleBack()
        // The live read ran again but consumed nothing (one entry
        // total), and Back #2 dropped to the NTP instead of
        // swallowing the gesture.
        assertEquals(2, bridge.goBackCalls)
        assertEquals(0, bridge.goBackEntries)
        assertNull(state.pageUrl)
    }

    @Test
    fun `forward from the NTP restores the first entry, then steps forward (sim run 3 S09)`() {
        // Tab 1's history is [example.com, wikipedia.org]. Back #1
        // consumes the last entry (back to example.com); Back #2 finds
        // the tab at its first entry and drops to the NTP — but the
        // WebView stays at idx 0. Forward #1 must restore example.com,
        // not skip to wikipedia.org (the raw goForwardCurrent() would
        // step idx 0 -> 1); Forward #2 must then step to wikipedia.org.
        // Back/Forward are exact inverses across the NTP drop.
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://www.wikipedia.org"
        state.canGoBack = true
        bridge.fakeBackForward = listOf(
            com.dreamsofts.neodm.browser.NavHistoryEntry("https://example.com", "Example Domain"),
            com.dreamsofts.neodm.browser.NavHistoryEntry("https://www.wikipedia.org", "Wikipedia"),
        ) to 0
        bridge.goForwardEntries = 1
        // Back #1: consumes the last entry (the live goBack is true,
        // so the page URL is kept — the host moves the WebView).
        state.handleBack()
        assertEquals(1, bridge.goBackCalls)
        assertEquals("https://www.wikipedia.org", state.pageUrl)
        // Back #2: at the first entry, drops to the NTP.
        state.handleBack()
        assertEquals(2, bridge.goBackCalls)
        assertNull(state.pageUrl)
        // Forward #1: restores the first entry — no WebView navigation.
        state.goForward()
        assertEquals("https://example.com", state.pageUrl)
        assertEquals(0, bridge.goForwardCalls)
        // Forward #2: steps to the second entry.
        state.goForward()
        assertEquals(1, bridge.goForwardCalls)
        assertEquals(0, bridge.goForwardEntries)
    }

    @Test
    fun `forward from the NTP with no history falls through to the bridge (sim run 3 S09)`() {
        // No tab history (fresh tab): there is no first entry to
        // restore, so Forward keeps the old behaviour — the raw
        // goForwardCurrent() call, which is a no-op here.
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = null
        state.goForward()
        assertEquals(1, bridge.goForwardCalls)
        assertNull(state.pageUrl)
    }

    @Test
    fun `forward from the NTP with a bridge that reports no history falls through to the raw forward (sim run 5 S09)`() {
        // Sim run 5 S09: the pre-fix host returned emptyList to -1
        // while on the NTP (currentView == null after the AndroidView
        // release), so goForward()'s NTP-restore branch never fired.
        // NeoState must degrade gracefully to the raw forward — no
        // crash, no bogus restore. The host fix (backForwardEntries
        // reads the tab's WebView) is covered by
        // FulgurisBrowserHostBackForwardTest; this test pins the
        // fall-through contract at the NeoState level for a bridge
        // that genuinely has no history to report.
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://www.wikipedia.org"
        state.canGoBack = true
        bridge.fakeBackForward = listOf(
            com.dreamsofts.neodm.browser.NavHistoryEntry("https://example.com", "Example Domain"),
            com.dreamsofts.neodm.browser.NavHistoryEntry("https://www.wikipedia.org", "Wikipedia"),
        ) to 0
        bridge.goForwardEntries = 1
        // Back #1: consumes the last entry (the live goBack is true,
        // so the page URL is kept — the host moves the WebView).
        state.handleBack()
        assertEquals(1, bridge.goBackCalls)
        assertEquals("https://www.wikipedia.org", state.pageUrl)
        // Back #2: at the first entry, drops to the NTP.
        state.handleBack()
        assertEquals(2, bridge.goBackCalls)
        assertNull(state.pageUrl)
        // The NTP drop released the hosted view: the pre-fix bridge
        // now reports no history.
        bridge.fakeBackForward =
            emptyList<com.dreamsofts.neodm.browser.NavHistoryEntry>() to -1
        state.goForward()
        // No restore — the raw forward runs instead (the pre-fix
        // bug's observable behaviour: example.com is skipped
        // on-device when the host reports nothing).
        assertEquals(1, bridge.goForwardCalls)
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
    fun `back on the NTP closes History instead of leaving the app (CP-BRW-1, P0-BRW-2)`() {
        // The P0 path: NTP -> menu -> History -> system Back. Before
        // the fix the BackHandler was disabled here (no top-level
        // flag set, pageUrl null), so the app exited with History
        // open; handleBack itself had no history branch either.
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = null
        state.historyOpen = true
        state.handleBack()
        assertFalse(state.historyOpen)
        assertEquals(NavTab.Browser, state.navTab)
        assertNull(state.pageUrl)
        // A second Back on the bare NTP still goes to Downloads.
        state.handleBack()
        assertEquals(NavTab.Downloads, state.navTab)
    }

    @Test
    fun `back on the NTP closes Bookmarks instead of leaving the app (CP-BRW-1, P0-BRW-2)`() {
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = null
        state.bookmarksOpen = true
        state.handleBack()
        assertFalse(state.bookmarksOpen)
        assertEquals(NavTab.Browser, state.navTab)
        assertNull(state.pageUrl)
    }

    @Test
    fun `back on the NTP closes the reading list instead of leaving the app (CP-BRW-1, P0-BRW-2)`() {
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = null
        state.readingListOpen = true
        state.handleBack()
        assertFalse(state.readingListOpen)
        assertEquals(NavTab.Browser, state.navTab)
        assertNull(state.pageUrl)
    }

    @Test
    fun `back with the VS picker open closes the picker without navigating (CP-BRW-1, P1-BRW-5)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.canGoBack = true
        state.openVsPicker()
        assertTrue(state.vsPickerOpen)
        state.handleBack()
        assertFalse(state.vsPickerOpen)
        assertNull(state.vsSelectedVideo)
        assertEquals(0, bridge.goBackCalls)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `back with the find bar open closes it without navigating (CP-BRW-1, P1-BRW-5)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.canGoBack = true
        state.openFindBar()
        assertTrue(state.findBarOpen)
        state.handleBack()
        assertFalse(state.findBarOpen)
        assertEquals(1, bridge.clearFindCalls)
        assertEquals(0, bridge.goBackCalls)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `back with the site-info sheet open closes it without navigating (CP-BRW-1, P1-BRW-5)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.canGoBack = true
        state.openSiteInfo()
        assertTrue(state.siteInfoOpen)
        state.handleBack()
        assertFalse(state.siteInfoOpen)
        assertEquals(0, bridge.goBackCalls)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `back with the download editor open closes it without starting anything (CP-BRW-1, P1-BRW-5)`() {
        // No bridge while opening: openDownloadEditorForLink sets
        // the target directly only without one. The bridge is
        // attached after, so the page branch is live and the test
        // pins the editor branch running BEFORE it.
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.openDownloadEditorForLink("https://cdn.example.com/clip.mp4", "video/mp4", 12_000_000L)
        assertNotNull(state.downloadEditorTarget)
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.canGoBack = true
        state.handleBack()
        assertNull(state.downloadEditorTarget)
        assertEquals(0, bridge.goBackCalls)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `back on Downloads with the download editor open closes the editor and stays (CP-BRW-1)`() {
        // The editor can open on Downloads (the Add flow); the page
        // branch is Browser-only, so without the editor branch Back
        // would fall through to go(Downloads) — a no-op — with the
        // editor still open.
        val state = stateWithTab()
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.openDownloadEditorForLink("https://cdn.example.com/clip.mp4", "video/mp4", 12_000_000L)
        assertNotNull(state.downloadEditorTarget)
        state.go(NavTab.Downloads)
        state.handleBack()
        assertNull(state.downloadEditorTarget)
        assertEquals(NavTab.Downloads, state.navTab)
        assertEquals("https://example.com/page", state.pageUrl)
    }

    @Test
    fun `back closes one overlay layer at a time, topmost first (CP-BRW-1)`() {
        // Find bar + VS picker can both be open (menu -> Find in
        // page while the picker sheet is up). The picker draws above
        // the base screen, so Back #1 closes it and Back #2 closes
        // the find bar; neither Back navigates the page.
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.go(NavTab.Browser)
        state.pageUrl = "https://example.com/page"
        state.canGoBack = true
        state.openFindBar()
        state.openVsPicker()
        state.handleBack()
        assertFalse(state.vsPickerOpen)
        assertTrue(state.findBarOpen)
        assertEquals(0, bridge.goBackCalls)
        state.handleBack()
        assertFalse(state.findBarOpen)
        assertEquals(1, bridge.clearFindCalls)
        assertEquals(0, bridge.goBackCalls)
        assertEquals("https://example.com/page", state.pageUrl)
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
    fun `open in external browser calls the bridge when a page is open (spec 025 UX-06)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.pageUrl = "https://example.com"
        state.openInExternalBrowser()
        assertEquals(1, bridge.openInExternalBrowserCalls)
    }

    @Test
    fun `open in external browser toasts when no page is open (spec 025 UX-06)`() {
        val state = NeoState()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openInExternalBrowser()
        assertEquals(0, bridge.openInExternalBrowserCalls)
        assertEquals("Open a page first", state.toastMessage)
    }

    // ---- Spec 025 UX-02: the History screen (sort / range / limit / row actions) ----

    private fun historyEntry(url: String, title: String, visitedAt: Long) =
        com.dreamsofts.neodm.neo.HistoryEntry(url, title, visitedAt)

    @Test
    fun `history sort and range default to newest and all`() {
        val state = NeoState()
        assertEquals(HistorySort.DATE_NEWEST, state.historySort)
        assertEquals(HistoryRange.ALL, state.historyRange)
        state.applyHistorySort(HistorySort.NAME_A_Z)
        state.applyHistoryRange(HistoryRange.LAST_7_DAYS)
        assertEquals(HistorySort.NAME_A_Z, state.historySort)
        assertEquals(HistoryRange.LAST_7_DAYS, state.historyRange)
    }

    @Test
    fun `history limit clamps to the dialog options and prunes the list`() {
        val state = NeoState()
        val now = System.currentTimeMillis()
        val entries = (1..150).map { i ->
            historyEntry("https://example.com/$i", "Page $i", now - i * 1000L)
        }
        state.setHistory(entries)
        assertEquals(150, state.history.size)
        var savedLimit: Int? = null
        var savedList: List<com.dreamsofts.neodm.neo.HistoryEntry>? = null
        state.onHistoryLimitChange = { savedLimit = it }
        state.onHistoryChange = { savedList = it }
        state.applyHistoryLimitEntries(100)
        assertEquals(100, state.historyLimitEntries)
        assertEquals(100, state.history.size)
        assertEquals(100, savedLimit)
        assertEquals(100, savedList?.size)
        // Below the minimum clamps to 100 (no further prune).
        state.applyHistoryLimitEntries(50)
        assertEquals(100, state.historyLimitEntries)
        assertEquals(100, state.history.size)
    }

    @Test
    fun `history limit load sets the cap without persisting or pruning`() {
        val state = NeoState()
        var savedLimit: Int? = null
        state.onHistoryLimitChange = { savedLimit = it }
        state.loadHistoryLimitEntries(250)
        assertEquals(250, state.historyLimitEntries)
        assertNull(savedLimit)
        state.loadHistoryLimitEntries(50)
        assertEquals(100, state.historyLimitEntries)
    }

    @Test
    fun `history row opens a new tab and switches to it`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.pageUrl = "https://example.com"
        state.openHistoryInNewTab(historyEntry("https://other.example", "Other", 1000))
        assertEquals("https://other.example", bridge.lastOpenedTabUrl)
        assertEquals(false, bridge.lastOpenedTabIncognito)
        assertFalse(state.historyOpen)
    }

    @Test
    fun `history row opens a background tab without switching`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openHistoryInBackgroundTab(historyEntry("https://other.example", "Other", 1000))
        assertEquals("https://other.example", bridge.lastBackgroundTabUrl)
        assertEquals(false, bridge.lastBackgroundTabIncognito)
    }

    @Test
    fun `history row opens an incognito tab`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openHistoryInIncognitoTab(historyEntry("https://other.example", "Other", 1000))
        assertEquals("https://other.example", bridge.lastOpenedTabUrl)
        assertEquals(true, bridge.lastOpenedTabIncognito)
    }

    @Test
    fun `history row copies the link and shares the entry`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        val entry = historyEntry("https://other.example", "Other page", 1000)
        state.copyHistoryLink(entry)
        assertEquals("https://other.example", bridge.lastCopiedLink)
        state.shareHistoryEntry(entry)
        assertEquals("https://other.example", bridge.lastSharedUrl)
        assertEquals("Other page", bridge.lastSharedTitle)
    }

    // ---- Spec 025 UX-11: the navigation-gesture override ----

    @Test
    fun `gesture override defaults to on at 200 dp per edge`() {
        val state = NeoState()
        assertTrue(state.gestureLeftTopToBottom)
        assertEquals(200, state.gestureLeftHeightDp)
        assertTrue(state.gestureRightTopToBottom)
        assertEquals(200, state.gestureRightHeightDp)
    }

    @Test
    fun `applying a gesture edge persists it and notifies the host`() {
        val state = NeoState()
        var notifications = 0
        state.onGestureOverrideChanged = { notifications++ }
        state.applyGestureLeft(false, 120)
        assertEquals(false, state.gestureLeftTopToBottom)
        assertEquals(120, state.gestureLeftHeightDp)
        assertEquals(1, notifications)
        state.applyGestureRight(true, 300)
        assertEquals(true, state.gestureRightTopToBottom)
        assertEquals(300, state.gestureRightHeightDp)
        assertEquals(2, notifications)
        // Unchanged values are a no-op (no notification).
        state.applyGestureLeft(false, 120)
        assertEquals(2, notifications)
    }

    @Test
    fun `gesture height clamps to 0 to 999 dp`() {
        val state = NeoState()
        state.applyGestureLeft(true, 1500)
        assertEquals(999, state.gestureLeftHeightDp)
        state.applyGestureRight(true, -5)
        assertEquals(0, state.gestureRightHeightDp)
    }

    // ---- Spec 025 UX-12: the disabled file-picker guidance ----

    @Test
    fun `file picker unavailable flag defaults off and dismisses`() {
        val state = NeoState()
        assertFalse(state.filePickerUnavailable)
        state.filePickerUnavailable = true
        assertTrue(state.filePickerUnavailable)
        state.dismissFilePickerUnavailable()
        assertFalse(state.filePickerUnavailable)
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
    fun `blocked pop-up notice carries the queued count and clears it on action (spec 025 Gap 13, R-3)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        state.showBlockedPopup("example.com", "https://example.com/pop", queuedCount = 2)
        assertEquals("example.com", state.blockedPopupDomain)
        assertEquals("https://example.com/pop", state.blockedPopupUrl)
        assertEquals(2, state.blockedPopupQueuedCount)
        state.dismissBlockedPopup()
        assertNull(state.blockedPopupDomain)
        assertNull(state.blockedPopupUrl)
        assertEquals(0, state.blockedPopupQueuedCount)
        assertEquals(1, fake.dismissBlockedPopupCalls)
        // The count resets on every action, not just Dismiss.
        state.showBlockedPopup("example.com", queuedCount = 1)
        state.showBlockedPopupOnce()
        assertEquals(0, state.blockedPopupQueuedCount)
        assertEquals(1, fake.showBlockedPopupCalls)
        state.showBlockedPopup("example.com", queuedCount = 1)
        state.allowBlockedPopupForSite()
        assertEquals(0, state.blockedPopupQueuedCount)
        assertEquals(1, fake.allowPopupsCalls)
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

    @Test
    fun `tab creation failure shows the error and dismiss notifies the bridge (spec 025 H)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        assertFalse(state.tabCreateFailed)
        state.showTabCreateFailed()
        assertTrue(state.tabCreateFailed)
        state.dismissTabCreateFailed()
        assertFalse(state.tabCreateFailed)
        assertEquals(1, bridge.tabCreateFailedDismissCalls)
    }

    @Test
    fun `tab creation failure carries the exception detail and clears it on dismiss (audit A7)`() {
        val state = stateWithTab()
        state.showTabCreateFailed("WebView constructor failed (IllegalStateException)")
        assertTrue(state.tabCreateFailed)
        assertEquals(
            "WebView constructor failed (IllegalStateException)",
            state.tabCreateFailedDetail,
        )
        state.dismissTabCreateFailed()
        assertFalse(state.tabCreateFailed)
        assertNull(state.tabCreateFailedDetail)
    }

    @Test
    fun `tab creation failure dismiss without a bridge just clears the dialog (spec 025 H)`() {
        val state = stateWithTab()
        state.showTabCreateFailed()
        assertTrue(state.tabCreateFailed)
        state.dismissTabCreateFailed()
        assertFalse(state.tabCreateFailed)
    }

    @Test
    fun `restore tabs toggle applies and is a no-op when unchanged (spec 025 H)`() {
        val state = stateWithTab()
        assertTrue(state.restoreTabsOnStartup)
        state.applyRestoreTabsOnStartup(false)
        assertFalse(state.restoreTabsOnStartup)
        state.applyRestoreTabsOnStartup(false)
        assertFalse(state.restoreTabsOnStartup)
    }

    @Test
    fun `ssl always-ignore clears the request and passes the domain (spec 025 H)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showSslError("example.com", "ERR_CERT_AUTHORITY_INVALID", "Not trusted", "https://example.com/")
        assertEquals("example.com", state.sslErrorRequest?.domain)
        state.answerSslErrorAlwaysIgnore()
        assertNull(state.sslErrorRequest)
        assertEquals("example.com", bridge.lastSslAlwaysIgnore)
    }

    @Test
    fun `crash card carries canRetry and close actions (spec 025 H)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.setCurrentTab("eng-1", null)
        // Below the threshold the card offers Reload.
        state.showTabCrashed("https://example.com/", canRetry = true)
        assertEquals(true, state.tabCrashed?.canRetry)
        assertEquals("https://example.com/", state.tabCrashed?.url)
        // At the threshold it offers no Reload.
        state.showTabCrashed("https://example.com/", canRetry = false)
        assertEquals(false, state.tabCrashed?.canRetry)
        // Close tab clears the card and asks the bridge to close it.
        state.closeCrashedTab()
        assertNull(state.tabCrashed)
        // Close browser reaches the bridge.
        state.closeBrowser()
        assertEquals(1, bridge.closeBrowserCalls)
    }

    @Test
    fun `open-tab confirm shows the domain and answers through the bridge (spec 025 H)`() {
        val state = stateWithTab()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showOpenTabConfirm("example.com")
        assertEquals("example.com", state.openTabConfirm)
        state.answerOpenTabConfirm(true)
        assertNull(state.openTabConfirm)
        assertEquals(true, bridge.lastOpenTabConfirm)
        // A dismiss is a denial.
        state.showOpenTabConfirm("example.com")
        state.dismissOpenTabConfirm()
        assertNull(state.openTabConfirm)
        assertEquals(false, bridge.lastOpenTabConfirm)
    }

    @Test
    fun `file chooser options offer the camera only for image inputs (spec 025 H)`() {
        val state = stateWithTab()
        var lastSource: FileChooserSource? = null
        state.onFileChooserSource = { source, _, _ -> lastSource = source }
        // An image input offers the camera.
        state.showFileChooserOptions(multiple = false, acceptTypes = arrayOf("image/*"))
        assertEquals(true, state.fileChooserOptions?.offerCamera)
        state.answerFileChooserSource(FileChooserSource.CAMERA)
        assertNull(state.fileChooserOptions)
        assertEquals(FileChooserSource.CAMERA, lastSource)
        // A document-only input goes straight to the picker.
        state.showFileChooserOptions(multiple = false, acceptTypes = arrayOf("application/pdf"))
        assertEquals(false, state.fileChooserOptions?.offerCamera)
        state.answerFileChooserSource(FileChooserSource.FILES)
        assertEquals(FileChooserSource.FILES, lastSource)
        // A dismiss cancels the file callback through the bridge.
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showFileChooserOptions(multiple = false, acceptTypes = arrayOf("image/*"))
        state.cancelFileChooser()
        assertNull(state.fileChooserOptions)
        assertEquals(emptyList<String>(), bridge.lastFileChooserAnswer)
    }

    @Test
    fun `shouldOfferCamera follows the accept types (spec 025 H)`() {
        assertTrue(shouldOfferCamera(emptyArray()))
        assertTrue(shouldOfferCamera(arrayOf("*/*")))
        assertTrue(shouldOfferCamera(arrayOf("image/png", "video/*")))
        assertTrue(shouldOfferCamera(arrayOf("IMAGE/JPEG")))
        assertFalse(shouldOfferCamera(arrayOf("application/pdf")))
        assertFalse(shouldOfferCamera(arrayOf(".pdf", ".doc")))
        assertFalse(shouldOfferCamera(arrayOf("video/*")))
    }

    @Test
    fun `cloudflare issue dialog shows with the URL and dismisses (spec 025 Batch D, UX-34)`() {
        val state = NeoState()
        assertNull(state.cloudflareIssue)
        state.showCloudflareIssue("https://example.com/", "Just a moment…")
        assertEquals("https://example.com/", state.cloudflareIssue?.url)
        assertEquals("Just a moment…", state.cloudflareIssue?.title)
        val key = state.cloudflareIssueKey
        // A new challenge bumps the key (the dialog re-shows for a new URL).
        state.showCloudflareIssue("https://other.example.com/", "Checking…")
        assertTrue(state.cloudflareIssueKey > key)
        assertEquals("https://other.example.com/", state.cloudflareIssue?.url)
        state.dismissCloudflareIssue()
        assertNull(state.cloudflareIssue)
    }

    @Test
    fun `hide-element picker starts and stops through the bridge (spec 025 Batch D, section 19)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        state.hideElementPickerActive = true
        state.startHideElementPicker()
        assertEquals(1, fake.startHideElementPickerCalls)
        state.stopHideElementPicker()
        assertFalse(state.hideElementPickerActive)
        assertEquals(1, fake.stopHideElementPickerCalls)
    }

    @Test
    fun `hide-element confirm shows, confirms the rule and dismisses (spec 025 Batch D, section 19)`() {
        val state = NeoState()
        val fake = FakeBridge()
        state.browserBridge = fake
        assertNull(state.hideElementConfirm)
        state.showHideElementConfirm("example.com", "div.ad-banner")
        assertEquals("example.com", state.hideElementConfirm?.domain)
        assertEquals("div.ad-banner", state.hideElementConfirm?.selector)
        state.confirmHideElement()
        assertNull(state.hideElementConfirm)
        assertEquals("example.com" to "div.ad-banner", fake.lastConfirmHideElement)
        state.showHideElementConfirm("example.com", "span.x")
        state.dismissHideElementConfirm()
        assertNull(state.hideElementConfirm)
        assertEquals(1, fake.dismissHideElementConfirmCalls)
    }
}
