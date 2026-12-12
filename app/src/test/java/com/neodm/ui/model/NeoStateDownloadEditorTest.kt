package com.neodm.ui.model

import com.dreamsofts.neodm.browser.BrowserDownloadInfo
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.vsengine.VsFormat
import com.dreamsofts.neodm.vsengine.VsResolvedDownload
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsTransferKind
import com.neodm.ui.screens.defaultFolderFor
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
        /** A manual refresh confirm (`replaceUrlAndResume`) it was given. */
        data class RefreshReplacement(
            val id: Long,
            val newUrl: String,
            val fileName: String,
            val folder: String?,
            val swPrepared: SwPreparedDrain?,
        )
        val refreshReplacements = mutableListOf<RefreshReplacement>()
        /** What `replaceUrlAndResume` answers (false = the row is gone). */
        var replaceResult: Boolean = true
        override fun start(url: String) {
            startedUrls += url
        }
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
        override fun startCapture(request: EnqueueRequest) {
            captures += request
        }
        override suspend fun replaceUrlAndResume(
            id: Long,
            newUrl: String,
            fileName: String,
            folder: String?,
            swPrepared: SwPreparedDrain?,
        ): Boolean {
            refreshReplacements += RefreshReplacement(id, newUrl, fileName, folder, swPrepared)
            return replaceResult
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
        var lastLinkEditor: Triple<String, String?, Long?>? = null
        override fun openLinkDownloadEditor(url: String, mimeType: String?, sizeBytes: Long?) {
            lastLinkEditor = Triple(url, mimeType, sizeBytes)
        }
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

    // The plain-link editor open for a media URL (the grabber's
    // DetectedMedia overload is gone; the editor flow is the same).
    private fun media(url: String = "https://cdn.example.com/clip.mp4") = url

    @Test
    fun `editor confirm builds the capture request with the session`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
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
    fun `blob editor confirm without a host hook toasts instead of dropping (B22)`() {
        // A blob target whose confirm hook was never wired: the old
        // code closed the editor and dropped the confirm silently —
        // Start tapped, nothing downloaded, no message.
        val (state, engine) = stateWithEngine()
        state.onConfirmBlobDownload = null
        state.openDownloadEditorForRequest(
            BrowserDownloadRequest(
                url = "blob:https://example.com/abc",
                filename = "clip.mp4",
                mimeType = "video/mp4",
                contentLength = 1024L,
                userAgent = "NeoDM/1.0 (Linux; Android)",
                referer = "https://example.com/watch",
                cookies = null,
                isBlob = true,
            ),
        )
        assertNotNull(state.downloadEditorTarget)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        assertEquals("Could not start download", state.toastMessage)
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
    fun `editor opens for a VS DIRECT resolve with the resolved session, never the tab URL (B4 CP-403)`() {
        val (state, engine) = stateWithEngine()
        // The tab URL is https://example.com/watch (stateWithEngine);
        // the stream's ranked referer is the VS page — the old DIRECT
        // path substituted the tab URL here, and the AV branch carried
        // no session at all.
        val resolved = VsResolvedDownload(
            stream = VsStream(
                url = "https://cdn.example.com/video/clip.mp4",
                title = "Ertugrul S01E01",
                qualityLabel = "720p",
                resolution = "1280x720",
                format = VsFormat.MP4,
                fileSizeBytes = 12_000_000L,
                durationSec = 3_600L,
                mimeType = "video/mp4",
                referer = "https://play.example.com/watch",
                userAgent = "NeoDM/1.0 (Linux; Android)",
                cookie = "session=abc",
                extraHeaders = mapOf("Accept" to "*/*"),
                audioUrl = "https://cdn.example.com/video/clip.m4a",
                isDrmProtected = false,
                bitrateBps = 5_000_000L,
                sourcePageUrl = "https://play.example.com/watch",
            ),
            fileName = "Ertugrul S01E01.mp4",
            transferKind = VsTransferKind.DIRECT,
            durationSec = 3_600L,
        )
        state.openDownloadEditorForDirect(resolved)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals("https://cdn.example.com/video/clip.mp4", target!!.url)
        assertEquals("Ertugrul S01E01.mp4", target.fileName)
        assertEquals("https://cdn.example.com/video/clip.m4a", target.audioUrl)
        assertEquals("https://play.example.com/watch", target.referer)
        assertEquals("NeoDM/1.0 (Linux; Android)", target.userAgent)
        assertEquals("session=abc", target.cookies)
        assertEquals(mapOf("Accept" to "*/*"), target.additionalHeaders)
        // The confirm carries the resolved session into the engine
        // request — the tab URL is never substituted.
        state.confirmDownloadEditor("Ertugrul S01E01.mp4", 4, "Download/Video")
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals("https://cdn.example.com/video/clip.mp4", request.url)
        assertEquals("Ertugrul S01E01.mp4", request.fileNameOverride)
        assertEquals("https://cdn.example.com/video/clip.m4a", request.audioUri)
        assertEquals("https://play.example.com/watch", request.referrer)
        assertEquals("NeoDM/1.0 (Linux; Android)", request.userAgent)
        assertEquals("session=abc", request.sessionCookie?.concatToString())
        assertEquals(mapOf("Accept" to "*/*"), request.additionalHeaders)
    }

    @Test
    fun `editor confirm without an audio leg enqueues a single-leg download (spec 025 UX-23)`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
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
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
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
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(engine.captures.isEmpty())
        assertTrue(state.toastMessage?.contains("Roaming") == true)
    }

    @Test
    fun `daily cap blocks the capture with a toast and no engine call`() {
        val (state, engine) = stateWithEngine()
        state.dailyCapBytes = 100L
        state.dailyCapUsedBytes = 100L
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(engine.captures.isEmpty())
        assertTrue(state.toastMessage?.contains("cap") == true)
    }

    @Test
    fun `warn-before-data parks the capture until confirmed`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertTrue(engine.captures.isEmpty())
        assertNotNull(state.pendingWarnCapture)
        state.confirmWarnDownload()
        assertEquals(1, engine.captures.size)
        assertNull(state.pendingWarnCapture)
    }

    @Test
    fun `starting a download does not claim success before the engine runs (phone-failure audit)`() {
        // The announce used to toast "Download started" before the
        // async enqueue had run — a probe failure then left a Paused
        // row while the user had been told it started. The row
        // appearing is the feedback now; no success is claimed here.
        val (state, engine) = stateWithEngine()
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertEquals(1, engine.captures.size)
        assertNull(state.toastMessage)
        assertEquals(DlFilter.All, state.filter)
    }

    @Test
    fun `warn dialog is pending for a parked browser capture (spec 023 B-01)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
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
    fun `warn queue - bulk starts on mobile data all confirm (phone-failure UX)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.startDownload("https://cdn.example.org/one.zip")
        state.startDownload("https://cdn.example.org/two.zip")
        state.startDownload("https://cdn.example.org/three.zip")
        assertEquals("https://cdn.example.org/one.zip", state.pendingWarnUrl)
        assertEquals(
            listOf("https://cdn.example.org/two.zip", "https://cdn.example.org/three.zip"),
            state.pendingWarnUrlQueue,
        )
        assertEquals(3, state.pendingWarnCount)
        assertTrue(state.warnDialogPending)
        state.confirmWarnDownload()
        assertEquals(
            listOf(
                "https://cdn.example.org/one.zip",
                "https://cdn.example.org/two.zip",
                "https://cdn.example.org/three.zip",
            ),
            engine.startedUrls,
        )
        assertFalse(state.warnDialogPending)
        assertNull(state.pendingWarnUrl)
        assertTrue(state.pendingWarnUrlQueue.isEmpty())
    }

    @Test
    fun `warn cancel clears the queued urls too (phone-failure UX)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.startDownload("https://cdn.example.org/one.zip")
        state.startDownload("https://cdn.example.org/two.zip")
        state.cancelWarnDownload()
        assertNull(state.pendingWarnUrl)
        assertTrue(state.pendingWarnUrlQueue.isEmpty())
        assertFalse(state.warnDialogPending)
        assertTrue(engine.startedUrls.isEmpty())
    }

    @Test
    fun `warn dialog names the single parked file (phone-failure UX)`() {
        val (state, _) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.startDownload("https://cdn.example.org/clip.mp4")
        assertEquals("clip.mp4", state.pendingWarnFileName)
        assertEquals(1, state.pendingWarnCount)
    }

    @Test
    fun `warn dialog has no single file name for a bulk confirm (phone-failure UX)`() {
        val (state, _) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.startDownload("https://cdn.example.org/one.zip")
        state.startDownload("https://cdn.example.org/two.zip")
        assertNull(state.pendingWarnFileName)
        assertEquals(2, state.pendingWarnCount)
    }

    @Test
    fun `warn cancel clears the dialog trigger for both entries (spec 023 B-01)`() {
        val (state, engine) = stateWithEngine()
        state.warnBeforeData = true
        state.activeIsWifi = false
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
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
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
        state.confirmDownloadEditor("clip.mp4", null, null)
        state.cancelWarnDownload()
        assertNull(state.pendingWarnCapture)
        assertTrue(engine.captures.isEmpty())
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
    fun `link download with a bridge delegates the editor open to the host (spec 025 SW trigger)`() {
        val (state, _) = stateWithEngine()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        // The host prepares the SW drain first, then opens the
        // editor — so the state hands the URL + capture over and
        // does NOT set the target synchronously here.
        state.openDownloadEditorForLink("https://cdn.example.com/song.mp3", "audio/mpeg", 4096L)
        assertEquals(
            Triple("https://cdn.example.com/song.mp3", "audio/mpeg", 4096L),
            bridge.lastLinkEditor,
        )
        assertNull(state.downloadEditorTarget)
    }

    @Test
    fun `link editor with a bridge delegates with the mime and size (spec 025 SW trigger)`() {
        val (state, _) = stateWithEngine()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openDownloadEditorForLink(media(), "video/mp4", 12_000_000L)
        assertEquals(
            Triple("https://cdn.example.com/clip.mp4", "video/mp4", 12_000_000L),
            bridge.lastLinkEditor,
        )
        assertNull(state.downloadEditorTarget)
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

    // ---- Spec 025 §4/§9 (gap fix 2026-12-03) ----

    /** A fake SW drain (the Prepared the hand-off consumed). */
    private class FakeDrain(override val id: String = "sw-test-1") : SwPreparedDrain {
        override val expectedLength: Long = 1024L
        var closes = 0
        override fun drain(out: OutputStream, isCancelled: () -> Boolean, onProgress: (Int) -> Unit): Long = 0L
        override fun close() {
            closes++
        }
    }

    /** A full hand-off info: a SW-served file with a captured session. */
    private fun swInfo(drain: SwPreparedDrain) = BrowserDownloadInfo(
        url = "https://cdn.example.com/clip.mp4",
        fileName = "clip.mp4",
        mimeType = "video/mp4",
        contentLength = 1024L,
        // Gap 17: the TAB's UA (a desktop UA for a desktop-mode
        // tab) — the confirm must use THIS, never the global.
        userAgent = "TabUA/2.0 (Desktop)",
        referer = "https://example.com/watch",
        refererOriginal = "https://example.com/watch",
        contentDisposition = "attachment; filename=\"clip.mp4\"",
        additionalHeaders = mapOf(
            "X-Page-Header" to "page-value",
            // Gap 2: a credential-bearing page header is stripped
            // before the enqueue, never stored on the row.
            "Cookie" to "stolen=1",
        ),
        cookies = "session=abc123",
        isBlob = false,
        isMagnet = false,
        isOverlay = false,
        isServiceWorker = true,
        linkType = "video",
        audioUrl = "https://cdn.example.com/clip-audio.m4a",
        preparedId = drain.id,
        refreshDownloadId = null,
        systemDownload = false,
        hidden = false,
        folder = null,
        swPrepared = drain,
    )

    @Test
    fun `editor confirm carries the captured session - UA, cookie, headers, CD, drain`() {
        val (state, engine) = stateWithEngine()
        val drain = FakeDrain()
        state.openDownloadEditorForInfo(swInfo(drain))
        state.confirmDownloadEditor("clip.mp4", 4, "Download/Video")
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals("https://cdn.example.com/clip.mp4", request.url)
        // Gap 17: the captured UA wins over the global (the global
        // is "NeoDM/1.0 (Linux; Android)" — the current tab's UA).
        assertEquals("TabUA/2.0 (Desktop)", request.userAgent)
        // Gap 2: the session cookie travels as a CharArray (never a
        // String — a data class's toString would print it), and the
        // page header travels with the credential header stripped.
        assertEquals("session=abc123", request.sessionCookie?.concatToString())
        assertEquals(mapOf("X-Page-Header" to "page-value"), request.additionalHeaders)
        assertFalse(request.toString().contains("abc123"))
        // Gap 17: the listener's Content-Disposition travels too.
        assertEquals("attachment; filename=\"clip.mp4\"", request.contentDisposition)
        // Gap 1: the SW drain travels too — the engine drains the
        // worker's stream instead of fetching over plain HTTP.
        assertSame(drain, request.swPrepared)
        assertEquals(com.dreamsofts.neodm.data.SourceType.SERVICE_WORKER, request.sourceType)
        assertEquals("https://cdn.example.com/clip-audio.m4a", request.audioUri)
        // The host's dismiss-guard: the confirmed drain's id is
        // recorded before the editor closes.
        assertEquals("sw-test-1", state.lastConfirmedSwPreparedId)
    }

    @Test
    fun `direct start carries the captured session too`() {
        val (state, engine) = stateWithEngine()
        val drain = FakeDrain()
        state.directStartDownload(swInfo(drain))
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals("TabUA/2.0 (Desktop)", request.userAgent)
        assertEquals("session=abc123", request.sessionCookie?.concatToString())
        assertEquals(mapOf("X-Page-Header" to "page-value"), request.additionalHeaders)
        assertEquals("attachment; filename=\"clip.mp4\"", request.contentDisposition)
        assertSame(drain, request.swPrepared)
        assertEquals(com.dreamsofts.neodm.data.SourceType.SERVICE_WORKER, request.sourceType)
        assertEquals("sw-test-1", state.lastConfirmedSwPreparedId)
    }

    @Test
    fun `refresh confirm hands the sw drain to the engine and records its id`() = runTest {
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
        // manual refresh editor's confirm replaces the URL on the
        // SAME row and the resumed worker drains the worker's
        // stream — the drain travels with the confirm, and its id
        // is recorded before the editor closes so the host does
        // not close a drain the engine now owns.
        val (state, engine) = stateWithEngine()
        val drain = FakeDrain()
        state.openDownloadEditorForInfo(swInfo(drain).copy(refreshDownloadId = 7L))
        val ok = state.confirmRefreshDownloadEditor("clip.mp4", null, null)
        assertTrue(ok)
        assertEquals(1, engine.refreshReplacements.size)
        val replacement = engine.refreshReplacements[0]
        assertEquals(7L, replacement.id)
        assertEquals("https://cdn.example.com/clip.mp4", replacement.newUrl)
        assertSame(drain, replacement.swPrepared)
        assertEquals("sw-test-1", state.lastConfirmedSwPreparedId)
        assertEquals("the engine owns the drain now — never closed here", 0, drain.closes)
    }

    @Test
    fun `refresh confirm that fails closes the drain instead of leaking it`() = runTest {
        // The row is gone: the engine never took the drain, so
        // the confirm closes it here — a live page-side stream
        // must never leak on a failed confirm.
        val (state, engine) = stateWithEngine()
        engine.replaceResult = false
        val drain = FakeDrain()
        state.openDownloadEditorForInfo(swInfo(drain).copy(refreshDownloadId = 7L))
        val ok = state.confirmRefreshDownloadEditor("clip.mp4", null, null)
        assertFalse(ok)
        assertEquals(1, drain.closes)
    }

    @Test
    fun `blocked download notice is preference-gated`() {
        val (state, _) = stateWithEngine()
        // Default ON: the notice shows.
        assertTrue(state.showBlockedDownloadNotice)
        state.showBlockedDownload("https://example.com/blocked.zip", "||example.com^")
        assertEquals("https://example.com/blocked.zip", state.blockedDownloadUrl)
        // OFF: the block stays silent — no snackbar at all.
        state.showBlockedDownloadNotice = false
        state.showBlockedDownload("https://example.com/other.zip", "||example.com^")
        assertEquals("https://example.com/blocked.zip", state.blockedDownloadUrl)
    }

    @Test
    fun `share and copy send the link info, not the bare URL`() {
        val (state, _) = stateWithEngine()
        val bridge = FakeBridge()
        state.browserBridge = bridge
        state.openDownloadEditorForInfo(swInfo(FakeDrain()))
        state.shareEditorLink()
        assertEquals(
            "clip.mp4\nhttps://cdn.example.com/clip.mp4\nAudio: https://cdn.example.com/clip-audio.m4a\nFrom: https://example.com/watch",
            bridge.lastSharedUrl,
        )
        assertEquals("clip.mp4", bridge.lastSharedTitle)
        state.copyEditorLink()
        assertEquals(
            "clip.mp4\nhttps://cdn.example.com/clip.mp4\nAudio: https://cdn.example.com/clip-audio.m4a\nFrom: https://example.com/watch",
            bridge.lastCopiedLink,
        )
        // The session cookie is never in the shared text.
        assertFalse(bridge.lastSharedUrl?.contains("abc123") == true)
        assertFalse(bridge.lastCopiedLink?.contains("abc123") == true)
    }
}
