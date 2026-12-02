package com.neodm.ui.model

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.neodm.ui.screens.defaultFolderFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Download editor + capture notification + link menu tests (spec 016,
 * §4/§6). Plain JUnit — NeoState is a plain class; the engine and the
 * browser bridge are fakes that record calls. No WebView, no device.
 */
class NeoStateDownloadEditorTest {

    /** A fake engine that records the capture requests it is given. */
    private class FakeEngine : NeoEngine {
        val captures = mutableListOf<EnqueueRequest>()
        var startedUrls = mutableListOf<String>()
        override fun start(url: String) {
            startedUrls += url
        }
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
        override fun startCapture(request: EnqueueRequest) {
            captures += request
        }
    }

    /** A fake bridge that records tab/link-menu calls (no engine). */
    private class FakeBridge : BrowserHostBridge {
        var openedTabUrl: String? = null
        var reorderCalls = mutableListOf<Pair<Int, Int>>()
        override fun openTab(url: String?, incognito: Boolean): BrowserTab =
            BrowserTab(1, "New tab").also { openedTabUrl = url }
        // Spec 025 UX-02: the background-tab / share / copy-link calls.
        var lastBackgroundTabUrl: String? = null
        var lastBackgroundTabIncognito: Boolean? = null
        override fun openTabInBackground(url: String, incognito: Boolean): BrowserTab {
            lastBackgroundTabUrl = url
            lastBackgroundTabIncognito = incognito
            return BrowserTab(2, "Background tab")
        }
        var lastSharedUrl: String? = null
        var lastSharedTitle: String? = null
        override fun shareUrl(url: String, title: String?) {
            lastSharedUrl = url
            lastSharedTitle = title
        }
        var lastCopiedLink: String? = null
        override fun copyLink(url: String) { lastCopiedLink = url }
        // Spec 025 Batch G1 (§9): the blocked-download snackbar's
        // "Allow" — the hand-off re-opens the editor bypassing the
        // ad-block check for this one download.
        var lastAllowedBlockedDownload: String? = null
        override fun allowBlockedDownload(url: String) { lastAllowedBlockedDownload = url }
        override fun closeEngineTab(engineTabId: String): Boolean = true
        override fun switchEngineTab(engineTabId: String): Boolean = true
        override fun openOrLoadUrl(url: String) {}
        override fun groupCurrentTab(): String? = null
        override fun setTabGroup(engineTabId: String, groupId: String?): Boolean = false
        override fun isIncognitoAvailable(): Boolean = true
        override fun incognitoUnsupportedReason(): String = ""
        override fun clearBrowsingData(history: Boolean, cookies: Boolean, cache: Boolean): Boolean = true
        override fun goBackCurrent(): Boolean = false
        override fun goForwardCurrent(): Boolean = false
        var reloadCalls = 0
        override fun reloadCurrent() { reloadCalls++ }
        override fun onTabCreateFailedDismissed() {}
        override fun closeBrowser() {}
        override fun answerSslErrorAlwaysIgnore(domain: String) {}
        override fun answerOpenTabConfirm(allow: Boolean) {}
        override fun setDesktopSite(enabled: Boolean) {}
        override fun findInPage(query: String) {}
        override fun findNext() {}
        override fun findPrevious() {}
        override fun clearFind() {}
        override fun recentlyClosedTabs(): List<BrowserTab> = emptyList()
        override fun restoreClosedTab(engineTabId: String?): BrowserTab? = null
        override fun closeAllTabs() {}
        override fun closeAllIncognitoTabs() {}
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
        var startHideElementPickerCalls = 0
        var stopHideElementPickerCalls = 0
        var lastConfirmHideElement: Pair<String, String>? = null
        var dismissHideElementConfirmCalls = 0
        override fun startHideElementPicker() { startHideElementPickerCalls++ }
        override fun stopHideElementPicker() { stopHideElementPickerCalls++ }
        override fun confirmHideElement(domain: String, selector: String) { lastConfirmHideElement = domain to selector }
        override fun dismissHideElementConfirm() { dismissHideElementConfirmCalls++ }
        override fun printCurrentPage() {}
        override fun backForwardEntries(): Pair<List<com.dreamsofts.neodm.browser.NavHistoryEntry>, Int> =
            emptyList<com.dreamsofts.neodm.browser.NavHistoryEntry>() to -1
        override fun setPageDarkMode(dark: Boolean) {}
        override fun answerPermissionRequest(allow: Boolean, remember: Boolean) {}
        override fun answerGeolocation(allow: Boolean, remember: Boolean) {}
        override fun answerFileChooser(uris: List<String>?) {}
        override fun answerJsAlert() {}
        override fun answerJsConfirm(confirmed: Boolean) {}
        override fun answerJsPrompt(value: String?) {}
        override fun answerHttpAuth(username: String?, password: String?) {}
        override fun answerFormResubmission(resubmit: Boolean) {}
        override fun answerExternalUrl(open: Boolean) {}
        override fun answerSslError(proceed: Boolean) {}
        override fun answerAppLaunch(chosen: com.dreamsofts.neodm.fulguris.AppLaunchOption?, remember: Boolean) {}
        override fun answerBlobDownloadConfirm(confirmed: Boolean) {}
        override fun answerBlockedLocalFile(allow: Boolean) {}
        override fun hideFullscreen() {}
    }

    private fun stateWithEngine(): Pair<NeoState, FakeEngine> {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        // The gates must not park the request in the happy path.
        state.warnBeforeData = false
        state.pageUrl = "https://example.com/watch"
        state.setCurrentTab("eng-1", "NeoDM/1.0 (Linux; Android)")
        return state to engine
    }

    private fun media(url: String = "https://cdn.example.com/clip.mp4") =
        DetectedMedia(url = url, mimeType = "video/mp4", sizeBytes = 12_000_000L, isPlaylist = false)

    @Test
    fun `editor confirm builds the capture request with the session`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditor(media())
        assertNotNull(state.downloadEditorTarget)
        state.confirmDownloadEditor("clip.mp4", 4, "Download/Video")
        assertNull(state.downloadEditorTarget)
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals("https://cdn.example.com/clip.mp4", request.url)
        assertEquals("clip.mp4", request.fileNameOverride)
        assertEquals(4, request.requestedConnections)
        assertEquals("Download/Video", request.destination)
        assertEquals("https://example.com/watch", request.referrer)
        assertEquals("NeoDM/1.0 (Linux; Android)", request.userAgent)
        assertEquals(SourceType.BROWSER, request.sourceType)
    }

    @Test
    fun `editor opens for an A-V pair and confirm enqueues both legs (spec 025 UX-23)`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditorForAv(
            videoUrl = "https://cdn.example.com/clip-video.mp4",
            audioUrl = "https://cdn.example.com/clip-audio.m4a",
            mimeType = "video/mp4",
            sizeBytes = 12_000_000L,
        )
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals("https://cdn.example.com/clip-video.mp4", target!!.url)
        assertEquals("https://cdn.example.com/clip-audio.m4a", target.audioUrl)
        state.confirmDownloadEditor("clip.mp4", 4, "Download/Video")
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals("https://cdn.example.com/clip-video.mp4", request.url)
        assertEquals("https://cdn.example.com/clip-audio.m4a", request.audioUri)
    }

    @Test
    fun `editor confirm without an audio leg enqueues a single-leg download (spec 025 UX-23)`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", 4, "Download/Video")
        assertEquals(1, engine.captures.size)
        assertNull(engine.captures[0].audioUri)
    }

    @Test
    fun `editor confirm with an edited audio link uses the edited link (spec 025 UX-23)`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditorForAv(
            videoUrl = "https://cdn.example.com/clip-video.mp4",
            audioUrl = "https://cdn.example.com/clip-audio.m4a",
        )
        state.confirmDownloadEditor(
            "clip.mp4", 4, "Download/Video",
            videoUrl = "https://cdn.example.com/clip-video.mp4",
            audioUrl = "https://cdn.example.com/clip-audio-fixed.m4a",
        )
        assertEquals(1, engine.captures.size)
        assertEquals("https://cdn.example.com/clip-audio-fixed.m4a", engine.captures[0].audioUri)
    }

    @Test
    fun `editor confirm with a blank name falls back to the media file name`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("   ", null, null)
        assertEquals("clip.mp4", engine.captures[0].fileNameOverride)
        assertNull(engine.captures[0].requestedConnections)
        assertNull(engine.captures[0].destination)
    }

    @Test
    fun `roaming blocks the capture with a toast and no engine call`() {
        val (state, engine) = stateWithEngine()
        state.stopOnRoaming = true
        state.isRoaming = true
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(engine.captures.isEmpty())
        assertTrue(state.toastMessage?.contains("Roaming") == true)
    }

    @Test
    fun `daily cap blocks the capture with a toast and no engine call`() {
        val (state, engine) = stateWithEngine()
        state.dailyCapBytes = 100L
        state.dailyCapUsedBytes = 100L
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(engine.captures.isEmpty())
        assertTrue(state.toastMessage?.contains("cap") == true)
    }

    @Test
    fun `warn-before-data parks the capture until confirmed`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(engine.captures.isEmpty())
        assertNotNull(state.pendingWarnCapture)
        state.confirmWarnDownload()
        assertEquals(1, engine.captures.size)
        assertNull(state.pendingWarnCapture)
    }

    @Test
    fun `warn dialog is pending for a parked browser capture (spec 023 B-01)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", null, null)
        // The capture is held AND the dialog trigger covers it: before
        // the fix only the Add-sheet URL had a dialog, so this hold
        // vanished silently (no dialog, no toast, no row).
        assertTrue(engine.captures.isEmpty())
        assertNotNull(state.pendingWarnCapture)
        assertTrue(state.warnDialogPending)
        state.confirmWarnDownload()
        assertEquals(1, engine.captures.size)
        assertFalse(state.warnDialogPending)
    }

    @Test
    fun `warn dialog is pending for a parked add-sheet url (spec 023 B-01)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.startDownload("https://cdn.example.org/clip.mp4")
        assertNull(state.pendingWarnCapture)
        assertNotNull(state.pendingWarnUrl)
        assertTrue(state.warnDialogPending)
        state.confirmWarnDownload()
        assertEquals(1, engine.startedUrls.size)
        assertFalse(state.warnDialogPending)
    }

    @Test
    fun `warn cancel clears the dialog trigger for both entries (spec 023 B-01)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(state.warnDialogPending)
        state.cancelWarnDownload()
        assertFalse(state.warnDialogPending)
        assertTrue(engine.captures.isEmpty())
    }

    @Test
    fun `ssl error shows the attempted url on a blank tab (spec 023 B-02)`() {
        val (state, _) = stateWithEngine()
        state.pageUrl = null
        state.showSslError(
            "rushloiters.qpon", "NET::ERR_CERT_AUTHORITY_INVALID",
            "SSL error on rushloiters.qpon: The certificate authority is not trusted.",
            "https://rushloiters.qpon/",
        )
        assertEquals("rushloiters.qpon", state.sslErrorRequest?.domain)
        assertEquals("https://rushloiters.qpon/", state.sslErrorRequest?.url)
        // The omnibox keeps the attempted URL instead of an empty
        // "Search or type a URL" while the interstitial is up.
        assertEquals("https://rushloiters.qpon/", state.pageUrl)
    }

    @Test
    fun `ssl error keeps the current page url on a loaded tab (spec 023 B-02)`() {
        val (state, _) = stateWithEngine()
        state.pageUrl = "https://movies4u.vet/"
        state.showSslError(
            "rushloiters.qpon", "NET::ERR_CERT_AUTHORITY_INVALID",
            "SSL error on rushloiters.qpon: The certificate authority is not trusted.",
            "https://rushloiters.qpon/",
        )
        assertEquals("https://movies4u.vet/", state.pageUrl)
    }

    @Test
    fun `crashed tab shows and reload clears it (spec 023 B-04)`() {
        val (state, _) = stateWithEngine()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        assertNull(state.tabCrashed)
        state.showTabCrashed("https://example.com/watch")
        assertEquals("https://example.com/watch", state.tabCrashed?.url)
        state.reloadCrashedTab()
        assertNull(state.tabCrashed)
        assertEquals(1, bridge.reloadCalls)
    }

    @Test
    fun `crashed tab with no url still shows (spec 023 B-04)`() {
        val (state, _) = stateWithEngine()
        state.showTabCrashed("")
        assertNotNull(state.tabCrashed)
        assertNull(state.tabCrashed?.url)
        state.clearTabCrashed()
        assertNull(state.tabCrashed)
    }

    @Test
    fun `search suggestions default on (spec 023 B-05)`() {
        assertTrue(NeoState().searchSuggestEnabled)
    }

    @Test
    fun `warn dialog is not pending with nothing parked (spec 023 B-01)`() {
        val (state, _) = stateWithEngine()
        assertFalse(state.warnDialogPending)
    }

    @Test
    fun `warn cancel drops the parked capture`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditor(media())
        state.confirmDownloadEditor("clip.mp4", null, null)
        state.cancelWarnDownload()
        assertNull(state.pendingWarnCapture)
        assertTrue(engine.captures.isEmpty())
    }

    @Test
    fun `capture notification shows on new media, hides on dismiss, re-shows on newer media`() {
        val (state, _) = stateWithEngine()
        assertFalse(state.captureNotificationVisible)
        state.updateDetectedMedia(listOf(media()), null)
        assertTrue(state.captureNotificationVisible)
        state.dismissCaptureNotification()
        assertFalse(state.captureNotificationVisible)
        // The same list again does NOT re-show it (nothing new).
        state.updateDetectedMedia(listOf(media()), null)
        assertFalse(state.captureNotificationVisible)
        // New media does.
        state.updateDetectedMedia(
            listOf(media(), media("https://cdn.example.com/other.mp4")),
            null,
        )
        assertTrue(state.captureNotificationVisible)
    }

    @Test
    fun `capture notification hides when there is no page`() {
        val (state, _) = stateWithEngine()
        state.updateDetectedMedia(listOf(media()), null)
        assertTrue(state.captureNotificationVisible)
        state.pageUrl = null
        assertFalse(state.captureNotificationVisible)
    }

    @Test
    fun `page error shows and retry clears it`() {
        val (state, _) = stateWithEngine()
        state.showPageError(
            "https://example.com/broken",
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP,
            "net::ERR_NAME_NOT_RESOLVED",
        )
        assertEquals("https://example.com/broken", state.pageError?.url)
        assertEquals("ERR_NAME_NOT_RESOLVED", state.pageError?.code)
        assertTrue(state.pageError?.friendly?.contains("couldn't be found") == true)
        state.retryPageError()
        assertNull(state.pageError)
    }

    @Test
    fun `link menu opens a new tab through the bridge`() {
        val (state, _) = stateWithEngine()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.showLinkMenu("https://example.com/page")
        assertEquals("https://example.com/page", state.linkMenuUrl)
        state.openLinkInNewTab()
        assertNull(state.linkMenuUrl)
        assertEquals("https://example.com/page", bridge.openedTabUrl)
    }

    @Test
    fun `link menu download opens the editor for that link`() {
        val (state, _) = stateWithEngine()
        state.showLinkMenu("https://cdn.example.com/song.mp3")
        state.downloadLink()
        assertNull(state.linkMenuUrl)
        assertEquals("https://cdn.example.com/song.mp3", state.downloadEditorTarget?.url)
        assertEquals("song.mp3", state.downloadEditorTarget?.fileName)
    }

    @Test
    fun `link menu copy and share use the host hooks`() {
        val (state, _) = stateWithEngine()
        var copied: String? = null
        var shared: String? = null
        state.onCopyLink = { copied = it }
        state.onShareLink = { shared = it }
        state.showLinkMenu("https://example.com/page")
        state.copyLinkMenu()
        assertEquals("https://example.com/page", copied)
        state.showLinkMenu("https://example.com/page")
        state.shareLinkMenu()
        assertEquals("https://example.com/page", shared)
    }

    @Test
    fun `default folder follows the media type`() {
        assertEquals("Download/Video", defaultFolderFor("video/mp4"))
        assertEquals("Download/Music", defaultFolderFor("audio/mpeg"))
        assertEquals("Download/Pictures", defaultFolderFor("image/jpeg"))
        assertNull(defaultFolderFor("application/pdf"))
        assertNull(defaultFolderFor(null))
    }
}
