package com.dreamsofts.neodm.neo

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ScriptHandler
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.RefreshedLink
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.fulguris.adblock.PopupHandling
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.fulguris.sw.ServiceWorkerDownloadBridge
import com.dreamsofts.neodm.fulguris.sw.SwBridgeDeps
import com.dreamsofts.neodm.fulguris.sw.SwCancellable
import com.dreamsofts.neodm.fulguris.sw.SwTimeoutScheduler
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * New-tab handoff reproduction (spec 019 — the Fulguris-core host).
 *
 * The same legs as the old `NeoBrowserHandoffTest` (spec 016, §4 —
 * Beta Bug 1b), driven through the REAL core path under Robolectric
 * (a real [FulgurisBrowserHost] + its real [TabsManager]; the WebView
 * is Robolectric's shadow — no device, no network): the parent tab's
 * `WebChromeClient.onCreateWindow` is called exactly as the system
 * calls it for a `target=_blank` tap, and the target load is committed
 * by driving the new tab's `WebViewClient` through a real load
 * (`shouldInterceptRequest` for the main frame, then `onPageFinished`
 * — the shadow never navigates, so the client calls stand in for it).
 *
 * The host restores the core's session asynchronously (`setupTabs`
 * runs on the Main scope with a 1 ms delay, after a DataStore read),
 * so every test idles the main looper first — opening a tab before
 * the restore completes would see it destroyed by the restore's
 * `shutdown()`.
 */
@RunWith(RobolectricTestRunner::class)
class FulgurisBrowserHandoffTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /**
     * Waits (real time) until the host's async init + restore finish.
     * `idleFor` alone is not enough: it fast-forwards the looper's
     * virtual clock, but the host's init reads DataStores on a real
     * background thread, which needs real milliseconds to answer.
     * Pumps the looper between sleeps so the Main-posted resumes run.
     */
    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    private fun hostWithParentTab(parentUrl: String = "https://example.com"): Triple<NeoState, FulgurisBrowserHost, Int> {
        val state = NeoState()
        val host = FulgurisBrowserHost(context, state)
        // MainActivity wires this in production; the tests need the
        // same wiring for state -> bridge answers (SSL, JS, …).
        state.browserBridge = host
        awaitReady(host)
        assertTrue("the core must finish restoring before tabs open", host.tabsReady)
        val parent = host.openTab(parentUrl, incognito = false)
        val parentId = parent.engineTabId!!.toInt()
        return Triple(state, host, parentId)
    }

    /** Calls the parent tab's WebChromeClient.onCreateWindow as the system would for a link tap. */
    private fun createWindow(host: FulgurisBrowserHost, parentId: Int, isUserGesture: Boolean): Boolean {
        val parentView = host.engineWebView(parentId)!!
        val chromeClient = parentView.webChromeClient as WebChromeClient
        val msg = Message.obtain()
        msg.target = Handler(Looper.getMainLooper())
        // WebViewTransport is an inner class — it is built on the
        // parent view, exactly as the system builds it for a real tap.
        msg.obj = parentView.WebViewTransport()
        // Positional args: the android.jar stub names the Message
        // parameter differently than the source, so named args fail.
        return chromeClient.onCreateWindow(parentView, false, isUserGesture, msg)
    }

    /** A Handler that records every Message it receives. */
    private class RecordingHandler(looper: Looper) : Handler(looper) {
        var received = 0
        override fun handleMessage(msg: Message) {
            received++
        }
    }

    /**
     * Like [createWindow], but the transport Message is targeted at a
     * [RecordingHandler] so the test can observe exactly when the
     * transport is sent.
     */
    private fun createWindowRecorded(
        host: FulgurisBrowserHost,
        parentId: Int,
        isUserGesture: Boolean,
        handler: RecordingHandler,
    ): Boolean {
        val parentView = host.engineWebView(parentId)!!
        val chromeClient = parentView.webChromeClient as WebChromeClient
        val msg = Message.obtain()
        msg.target = handler
        msg.obj = parentView.WebViewTransport()
        return chromeClient.onCreateWindow(parentView, false, isUserGesture, msg)
    }

    /** A main-frame request, as the system builds it for a navigation. */
    private fun mainFrameRequest(url: String): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = true
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = true
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    /** Commits a load into a tab the way a real navigation does. */
    private fun commitLoad(host: FulgurisBrowserHost, tabId: Int, url: String) {
        val view = host.engineWebView(tabId)!!
        val client = view.webViewClient
        client.shouldInterceptRequest(view, mainFrameRequest(url))
        client.onPageStarted(view, url, null)
        client.onPageFinished(view, url)
    }

    @Test
    fun `target blank opens a new tab next to the parent and the host switches to it`() {
        val (state, host, parentId) = hostWithParentTab()
        // The restore starts with a fresh home tab, then the parent.
        assertEquals(2, state.tabs.size)
        assertTrue(createWindow(host, parentId, isUserGesture = true))

        // The host must switch to the new tab the core just created.
        val currentId = host.currentTabId
        assertNotNull(currentId)
        assertNotEquals(parentId, currentId)

        // The new tab sits NEXT TO its parent in the synced list.
        assertEquals(3, state.tabs.size)
        assertEquals(parentId.toString(), state.tabs[1].engineTabId)
        assertEquals(currentId.toString(), state.tabs[2].engineTabId)

        // The target URL loads into the new tab and the UI follows it.
        val targetUrl = "https://example.com/target"
        commitLoad(host, currentId!!, targetUrl)
        assertEquals(targetUrl, state.pageUrl)
    }

    @Test
    fun `unsolicited popup is blocked and the host stays on the parent tab`() {
        val (state, host, parentId) = hostWithParentTab()
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertEquals(parentId, host.currentTabId)
        assertEquals(2, state.tabs.size)
        // Spec 021 (B-09): the block is offered back in the snackbar
        // now, not a toast — the pop-up is held until the user picks.
        assertEquals("example.com", state.blockedPopupDomain)
        assertNull(state.toastMessage)
    }

    /**
     * Bug 2 (spec 020 — Beta.3 device report): a target=_blank tap
     * opened an EMPTY tab. The transport Message was sent during tab
     * construction, while the new tab's WebView had never been hosted
     * — the destination URL never landed. The transport must NOT be
     * sent until the tab's view is hosted.
     */
    @Test
    fun `target blank transport is not sent until the new tab view is hosted`() {
        val (_, host, parentId) = hostWithParentTab()
        val handler = RecordingHandler(Looper.getMainLooper())
        assertTrue(createWindowRecorded(host, parentId, true, handler))
        // The new tab exists and the host switched to it — but the
        // transport must still be pending: nothing has hosted the
        // new tab's WebView yet.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, handler.received)
    }

    @Test
    fun `target blank transport is delivered exactly once when the view is hosted and the URL lands`() {
        val (state, host, parentId) = hostWithParentTab()
        val handler = RecordingHandler(Looper.getMainLooper())
        assertTrue(createWindowRecorded(host, parentId, true, handler))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, handler.received)
        val newTabId = host.currentTabId!!
        val newTab = host.currentTab()!!
        assertTrue(newTab.hasPendingTransport)
        assertTrue(state.pageTabPending)
        assertNull(state.pageUrl)

        // Hosting the view delivers the transport exactly once.
        val view = host.engineWebView(newTabId)!!
        host.registerView(view, newTabId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, handler.received)
        assertFalse(newTab.hasPendingTransport)
        host.registerView(view, newTabId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, handler.received)

        // The destination lands and the UI follows it.
        val targetUrl = "https://example.com/target"
        commitLoad(host, newTabId, targetUrl)
        assertEquals(targetUrl, state.pageUrl)
        assertFalse(state.pageTabPending)
    }

    @Test
    fun `window open with no URL still opens an empty tab`() {
        val (state, host, parentId) = hostWithParentTab()
        val handler = RecordingHandler(Looper.getMainLooper())
        assertTrue(createWindowRecorded(host, parentId, true, handler))
        val newTabId = host.currentTabId!!
        val view = host.engineWebView(newTabId)!!
        host.registerView(view, newTabId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, handler.received)
        // The popup carries no destination: it loads about:blank,
        // which is an empty tab (NTP), not a page.
        commitLoad(host, newTabId, "about:blank")
        assertEquals(3, state.tabs.size)
        assertNull(state.pageUrl)
        assertFalse(state.pageTabPending)
    }

    @Test
    fun `same-tab link is not overridden`() {
        val (_, host, parentId) = hostWithParentTab()
        val parentView = host.engineWebView(parentId)!!
        val client = parentView.webViewClient
        assertFalse(client.shouldOverrideUrlLoading(parentView, mainFrameRequest("https://example.com/page")))
    }

    // A tab without a WebView loads its URL — a frozen tab restores,
    // an unknown tab is nothing (never a bare WebView), and the page
    // resolves by the current tab first.

    @Test
    fun `webViewOrRestore returns the live view and null for an unknown tab`() {
        val (_, host, parentId) = hostWithParentTab()
        assertNotNull(host.webViewOrRestore(parentId))
        assertNull(host.webViewOrRestore(999_999))
    }

    @Test
    fun `a restored session tab is frozen until the page shows it`() {
        val (state, host, _) = hostWithParentTab()
        host.openTab("https://example.com/second", incognito = false)
        assertEquals(3, state.tabs.size)
        // Let the async session save land on disk (a real background
        // write — virtual looper time does not advance it).
        Thread.sleep(500)
        // A fresh host restores the saved session: the current tab is
        // live, the home tab is live too (its initializer is not
        // freezable — it builds its WebView at once), and the other
        // tab is frozen (no WebView until the page shows it).
        val state2 = NeoState()
        val host2 = FulgurisBrowserHost(context, state2)
        awaitReady(host2)
        assertTrue(host2.tabsReady)
        assertEquals(3, state2.tabs.size)
        // A restored tab is a new WebPageTab with a fresh id — the id
        // is not persisted in the session. Identity across a restore
        // is by URL, not by engine tab id.
        assertEquals("https://example.com/second", state2.tabs[2].url)
        assertEquals("https://example.com", state2.tabs[1].url)
        val frozenId = state2.tabs[1].engineTabId!!.toInt()
        assertNull(host2.engineWebView(frozenId))
        assertNotNull(host2.webViewOrRestore(frozenId))
        assertNotNull(host2.engineWebView(frozenId))
    }

    @Test
    fun `tabIdForUrl resolves by the current tab first`() {
        val (_, host, parentId) = hostWithParentTab()
        // During a navigation the recorded URL lags — the page still
        // renders the current tab, not "no tab".
        assertEquals(parentId, host.tabIdForUrl("https://example.com/not-yet-recorded"))
        // A fresh host with no current tab falls back to the URL match.
        val fresh = FulgurisBrowserHost(context, NeoState())
        assertNull(fresh.tabIdForUrl("https://example.com"))
    }

    // ---- Spec 025 §4/§9 (gap fix 2026-12-03, Gap 16) ----

    @Test
    fun `take pending sw prepared for another url leaves it pending`() {
        val (_, host, _) = hostWithParentTab()
        val bridge = ServiceWorkerDownloadBridge()
        val prepared = bridge.Prepared(
            id = "sw-16",
            url = "https://cdn.example.com/clip.mp4",
            mime = "video/mp4",
            disposition = null,
            expectedLength = 1024L,
            onReady = {},
        )
        host.onServiceWorkerDownloadReady(prepared)
        // Peek sees it without taking it.
        assertEquals(prepared, host.peekPendingSwPrepared())
        // A take for a DIFFERENT url leaves it alone — the old
        // shape took it unconditionally and dropped it on the URL
        // mismatch, leaking the page-side stream.
        assertNull(host.takePendingSwPreparedFor("https://cdn.example.com/other.mp4"))
        assertEquals(prepared, host.peekPendingSwPrepared())
        // A take for ITS url takes it — and only once.
        assertEquals(prepared, host.takePendingSwPreparedFor("https://cdn.example.com/clip.mp4"))
        assertNull(host.peekPendingSwPrepared())
        assertNull(host.takePendingSwPreparedFor("https://cdn.example.com/clip.mp4"))
    }

    // ---- Spec 025 §4 (SW trigger fix 2026-12-03, R-1) ----
    //
    // The deadlock (fixed in R-1): the prepare trigger was gated
    // on a capture-time `servedByServiceWorker` flag whose only
    // producers fired AFTER a prepare succeeded — so no first
    // download ever prepared and every worker-served download
    // fetched over plain HTTP. The trigger now checks
    // `isWorkerServableUrl` directly at prepare time
    // (`prepareSwForDownload`), with no captured link and no flag
    // involved. These tests drive the trigger with a fake
    // installed + controlled bridge on the real tab and prove a
    // FIRST download of a worker-served URL prepares through the
    // worker and the engine consumes the Prepared — with no prior
    // prepare.

    /** A fake engine that records the capture requests it is given. */
    private class FakeEngine : NeoEngine {
        val captures = mutableListOf<EnqueueRequest>()
        /** A manual refresh confirm (`replaceUrlAndResume`) it was given. */
        data class RefreshReplacement(
            val id: Long,
            val newUrl: String,
            val fileName: String,
            val folder: String?,
            val swPrepared: SwPreparedDrain?,
        )
        val refreshReplacements = mutableListOf<RefreshReplacement>()
        override fun start(url: String) {}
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
            return true
        }
    }

    /** A manual SW timeout scheduler: the bridge's 8 s prepare timeout only fires when the test fires it. */
    private class ManualSwScheduler : SwTimeoutScheduler {
        data class Task(val delayMs: Long, val task: () -> Unit, var cancelled: Boolean = false)

        val tasks = mutableListOf<Task>()
        /** When true, `schedule` throws (a dead scheduler / dead WebView on the phone). */
        var throwOnSchedule: Boolean = false
        override fun schedule(delayMs: Long, task: () -> Unit): SwCancellable {
            if (throwOnSchedule) throw IllegalStateException("test: scheduler gone")
            val t = Task(delayMs, task)
            tasks.add(t)
            return SwCancellable { t.cancelled = true }
        }

        fun pending(): List<Task> = tasks.filter { !it.cancelled }
    }

    /** A [ScriptHandler] that records `remove()`. */
    private class FakeSwScriptHandler : ScriptHandler {
        override fun remove() {}
    }

    /** The fake SW platform: records every command the bridge sends the page; installs without a real provider. */
    private class FakeSwPlatform(throwOnSchedule: Boolean = false) {
        val evaluateScripts = mutableListOf<String>()
        val scheduler = ManualSwScheduler().also { it.throwOnSchedule = throwOnSchedule }
        private var n = 0
        val deps = SwBridgeDeps(
            clock = { System.currentTimeMillis() },
            randomUuid = { "uuid${n++}" },
            featureSupported = { true },
            binarySupported = true,
            isMainThread = { Looper.myLooper() == Looper.getMainLooper() },
            mainThreadRunner = { it.run() },
            timeoutScheduler = scheduler,
            evaluateJavascript = { evaluateScripts.add(it) },
            setServiceWorkerClient = {},
            addWebMessageListener = { _, _, _, _ -> },
            removeWebMessageListener = { _, _ -> },
            addDocumentStartScript = { _, _, _ -> FakeSwScriptHandler() },
            removeDocumentStartScript = { it.remove() },
        )
    }

    /** Bridges installed by the SW-trigger tests (destroyed after each test). */
    private val installedSwBridges = mutableListOf<ServiceWorkerDownloadBridge>()

    @After
    fun tearDownSwBridges() {
        installedSwBridges.forEach { runCatching { it.destroy() } }
        installedSwBridges.clear()
    }

    /**
     * Installs a fake SW bridge on the current tab: installed, with
     * the page's document known and controlled (a worker-controlled
     * page at https://example.com). Returns the bridge + platform.
     * The tab's setter is private (production installs the bridge
     * itself in `createWebView`), so the test sets the backing field
     * by reflection — test-only, no production seam.
     */
    private fun installSwBridge(
        host: FulgurisBrowserHost,
        parentId: Int,
        throwOnSchedule: Boolean = false,
    ): Pair<ServiceWorkerDownloadBridge, FakeSwPlatform> {
        val platform = FakeSwPlatform(throwOnSchedule)
        val bridge = ServiceWorkerDownloadBridge(platform.deps)
        val view = host.engineWebView(parentId)!!
        assertTrue(bridge.install(view))
        bridge.receiveHello("doc-1", "https://example.com", true)
        val field = WebPageTab::class.java.getDeclaredField("serviceWorkerBridge")
        field.isAccessible = true
        field.set(host.currentTab()!!, bridge)
        installedSwBridges += bridge
        return bridge to platform
    }

    /** Like [hostWithParentTab], but with a recording engine + the warn gate off (the confirm must enqueue). */
    private fun hostWithEngineTab(parentUrl: String = "https://example.com"): Triple<NeoState, FulgurisBrowserHost, FakeEngine> {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        state.warnBeforeData = false
        val host = FulgurisBrowserHost(context, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("the core must finish restoring before tabs open", host.tabsReady)
        host.openTab(parentUrl, incognito = false)
        return Triple(state, host, engine)
    }

    /** Pumps the main looper for [ms] of real time, in slices (real sleeps let background work land). */
    private fun pump(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(20)
        }
    }

    /** The Prepared id of the `prepare` command the bridge sent the page (parsed from the recorded script). */
    private fun prepareIdFrom(platform: FakeSwPlatform): String {
        val script = platform.evaluateScripts.last { it.contains("\"prepare\"") }
        val payload = JSONObject(script.substringAfter("(", "").substringBeforeLast(")"))
        assertEquals("prepare", payload.optString("operation"))
        return payload.optString("id")
    }

    /** A `ready` message for the prepared download (the worker validated the fetch). */
    private fun readyJson(id: String, url: String, mime: String = "video/mp4", length: Long = 1024L) =
        JSONObject().apply {
            put("kind", "ready")
            put("document", "doc-1")
            put("id", id)
            put("url", url)
            put("status", 200)
            put("redirected", false)
            put("mime", mime)
            put("disposition", "")
            put("length", length)
        }.toString()

    /** A `fallback` message for the prepared download (the worker cannot serve it). */
    private fun fallbackJson(id: String) =
        JSONObject().apply {
            put("kind", "fallback")
            put("document", "doc-1")
            put("id", id)
        }.toString()

    /** A listener download request for a worker-served file. */
    private fun downloadRequest(url: String, referer: String = "https://example.com/watch") = BrowserDownloadRequest(
        url = url,
        filename = "clip.mp4",
        mimeType = "video/mp4",
        contentLength = 1024L,
        userAgent = "TestUA/1.0",
        referer = referer,
        cookies = null,
        isBlob = false,
    )

    @Test
    fun `first download of a worker-served url prepares through the worker and the editor carries the drain`() {
        val (state, host, engine) = hostWithEngineTab()
        val parentId = host.currentTabId!!
        val (bridge, platform) = installSwBridge(host, parentId)
        val url = "https://example.com/clip.mp4"
        // No prior prepare — the trigger must fire on first sight.
        assertNull(host.peekPendingSwPrepared())
        host.onDownloadRequested(downloadRequest(url))
        // The prepare runs BEFORE the editor opens: the command is
        // on the wire while the hand-off awaits it.
        pump(300)
        assertTrue(platform.evaluateScripts.any { it.contains("\"prepare\"") })
        val preparedId = prepareIdFrom(platform)
        // The worker answers ready — the hand-off takes the drain.
        bridge.receiveText(readyJson(preparedId, url))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(url, target!!.url)
        assertTrue(target.isServiceWorker)
        assertEquals(preparedId, target.preparedId)
        assertNotNull(target.swPrepared)
        assertEquals(preparedId, target.swPrepared!!.id)
        assertNull(host.peekPendingSwPrepared())
        // Start hands the drain to the engine (not an HTTP fetch).
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals(url, request.url)
        assertEquals(preparedId, request.swPrepared?.id)
        assertEquals(SourceType.SERVICE_WORKER, request.sourceType)
        assertEquals(preparedId, state.lastConfirmedSwPreparedId)
    }

    @Test
    fun `sw download opens the editor even when the editor is skipped globally`() {
        // §9: blob / data-URI / SW always open the editor — the skip
        // preference never direct-starts a worker-served download
        // (the live stream is held by the editor while the user
        // decides). The drain still reaches the engine on Start.
        val (state, host, engine) = hostWithEngineTab()
        state.skipDownloadEditorGlobal = true
        val parentId = host.currentTabId!!
        val (bridge, platform) = installSwBridge(host, parentId)
        val url = "https://example.com/clip.mp4"
        host.onDownloadRequested(downloadRequest(url))
        pump(300)
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, url))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(preparedId, target!!.swPrepared?.id)
        assertTrue(target.isServiceWorker)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertEquals(1, engine.captures.size)
        assertEquals(preparedId, engine.captures[0].swPrepared?.id)
        assertEquals(SourceType.SERVICE_WORKER, engine.captures[0].sourceType)
    }

    @Test
    fun `download without a worker falls back to http with no prepare attempted`() {
        val (state, host, engine) = hostWithEngineTab()
        val url = "https://example.com/clip.mp4"
        host.onDownloadRequested(downloadRequest(url))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(url, target!!.url)
        assertFalse(target.isServiceWorker)
        assertNull(target.swPrepared)
        assertNull(target.preparedId)
        // The editor still opens — a plain download is never gated on the worker.
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertEquals(1, engine.captures.size)
        assertNull(engine.captures[0].swPrepared)
        assertEquals(SourceType.BROWSER, engine.captures[0].sourceType)
    }

    // ---- Sim run 1 (S15): restored-tab reload + completed-download dedup ----

    @Test
    fun `restored-tab reload does not open the editor (sim S15)`() {
        // S14 left the tab on the direct PDF URL; on relaunch the
        // restored tab reloads it and the listener re-fires with the
        // tab's own URL as the referer. That reload must not ambush
        // the home screen with the editor.
        // Sim run 2: the restore signal is the tab's
        // `restoredReloadPending` flag (set at construction from a
        // `FreezableBundleInitializer`, cleared by the first user
        // navigation — see `MidLoadSessionSaveTest`), NOT
        // `referer == url`. The tab here is opened fresh, so the
        // flag is armed directly to stand in for the restored tab
        // — the host reads the flag, never the referer, for this
        // decision.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab(parentUrl = pdfUrl)
        host.currentTab()!!.restoredReloadPending = true
        host.onDownloadRequested(downloadRequest(pdfUrl, referer = pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        // B22: a restore reload is not a user action — no toast.
        assertNull(state.toastMessage)
    }

    @Test
    fun `completed download url is deduped (sim S15)`() {
        // pdf.pdf was already Done — re-offering the editor would
        // duplicate the row (re-download lives on the row's menu).
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 100f, DlStatus.Done, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        // B22: the suppression names itself instead of silence.
        assertEquals("Already downloaded", state.toastMessage)
    }

    // ---- B14 (CP-BRW-5 / P1-BRW-3): live-download dedup ----

    @Test
    fun `running download url is deduped (B14 CP-BRW-5)`() {
        // The build-15 trigger: the vcloud.my page keeps its
        // download button live after the hand-off — one more tap
        // (or a reload re-firing the listener) must not enqueue
        // a second row for the download that is already Running.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 42f, DlStatus.Running, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        // B22: the suppression names itself instead of silence.
        assertEquals("Already in downloads", state.toastMessage)
    }

    @Test
    fun `paused download url is deduped (B14 CP-BRW-5)`() {
        // Same as Running: a Paused row is still the user's
        // download — the hand-off must not start a second one
        // (resume lives on the row, not on a re-tap).
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 42f, DlStatus.Paused, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        // B22: the suppression names itself instead of silence.
        assertEquals("Already in downloads", state.toastMessage)
    }

    @Test
    fun `waiting download url is deduped (B14 CP-BRW-5)`() {
        // Queued and not yet started is still live — checkCheap
        // says "any status — RUNNING and QUEUED included", and
        // the row will start on its own.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 0f, DlStatus.Waiting, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        // B22: the suppression names itself instead of silence.
        assertEquals("Already in downloads", state.toastMessage)
    }

    @Test
    fun `failed download url is deduped with a resume toast (B22)`() {
        // A FAILED row presents as Paused + isFailed. It still
        // suppresses the hand-off (B14 — a fresh editor would
        // duplicate it; B21 resumes it from its own Play button),
        // but the toast names the failure instead of implying the
        // download is progressing — or saying nothing at all.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(
                Download(
                    9, "pdf.pdf", "PDF", 0.4f, 42f, DlStatus.Paused,
                    errorReason = "TLS_ERROR", isFailed = true, url = pdfUrl,
                ),
            ),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        assertEquals("This download failed — resume it from Downloads", state.toastMessage)
    }

    @Test
    fun `repeated suppressed hand-off toasts once per cooldown (B22)`() {
        // The DownloadListener carries no user-gesture signal, so a
        // listener re-fire burst must not spam the toast — but the
        // first suppression still names itself.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 42f, DlStatus.Running, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertEquals("Already in downloads", state.toastMessage)
        val toastKeyAfterFirst = state.toastKey
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        assertEquals(toastKeyAfterFirst, state.toastKey)
    }

    @Test
    fun `direct start enqueues without a live row (B14 CP-BRW-5 control)`() {
        // Control for the direct-start dedup leg below: with the
        // editor skipped globally and NO live row, the hand-off
        // direct-starts (one capture, no editor) — so the empty
        // capture in the dedup leg is the suppression, not the
        // harness failing to direct-start.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.skipDownloadEditorGlobal = true
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertEquals(1, engine.captures.size)
        assertEquals(pdfUrl, engine.captures[0].url)
    }

    @Test
    fun `running download url is deduped on direct start (B14 CP-BRW-5)`() {
        // The suppression runs before the skip-editor decision,
        // so a live row blocks the direct start too — not just
        // the editor.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.skipDownloadEditorGlobal = true
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 42f, DlStatus.Running, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        // B22: the suppression names itself instead of silence.
        assertEquals("Already in downloads", state.toastMessage)
    }

    @Test
    fun `refresh session for the same url still proceeds with a live row (B14 CP-BRW-5)`() {
        // The refresh session is checked FIRST and must keep
        // winning: a live row for the fresh URL does not suppress
        // the refresh capture — the MANUAL editor opens with the
        // refresh row id, exactly as without the live row.
        val (state, host, _, _, bridge, platform, _, _) = hostWithRefresh(auto = false)
        val freshUrl = "https://example.com/clip.mp4?sig=new"
        state.updateDownloads(
            listOf(Download(9, "clip.mp4", "MP4", 0.4f, 42f, DlStatus.Running, url = freshUrl)),
        )
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(300)
        assertTrue(platform.evaluateScripts.any { it.contains("\"prepare\"") })
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, freshUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(freshUrl, target!!.url)
        assertEquals(7L, target.refreshDownloadId)
    }

    @Test
    fun `re-add after removal still proceeds (B14 CP-BRW-5)`() {
        // A removed row is gone from the live list, so the same
        // URL is a genuine fresh navigation again: the first
        // hand-off is suppressed, the second (after removal)
        // opens the editor.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        state.updateDownloads(
            listOf(Download(9, "pdf.pdf", "PDF", 0.4f, 42f, DlStatus.Running, url = pdfUrl)),
        )
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        state.updateDownloads(emptyList())
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(pdfUrl, target!!.url)
    }

    @Test
    fun `fresh navigation to a direct file still opens the editor (sim S15)`() {
        // The control: the same PDF URL reached from a page that
        // links to it (referer = the page, no completed download)
        // is a genuine fresh navigation and must still offer it.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab()
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(pdfUrl, target!!.url)
    }

    @Test
    fun `typed url to a direct file still opens the editor (sim run 2 S01-S05 S14 NEGATIVE)`() {
        // Sim run 2 NEGATIVE leg — the case the run-1 suite missed
        // and the run-1 fix regressed: the user types a file URL
        // in the omnibox, WebView navigates to it and commits it
        // BEFORE the listener fires, so the listener arrives with
        // referer == the file URL itself. That must STILL open the
        // editor — it is a fresh user navigation, not a restore
        // reload (the tab's restore flag is clear: this tab was
        // opened fresh, never restored).
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab(parentUrl = pdfUrl)
        assertFalse(host.currentTab()!!.restoredReloadPending)
        host.onDownloadRequested(downloadRequest(pdfUrl, referer = pdfUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(pdfUrl, target!!.url)
    }

    @Test
    fun `failed prepare falls back to http without waiting out the deadline`() {
        val (state, host, engine) = hostWithEngineTab()
        val parentId = host.currentTabId!!
        val (bridge, platform) = installSwBridge(host, parentId)
        val url = "https://example.com/clip.mp4"
        val startedAt = System.currentTimeMillis()
        host.onDownloadRequested(downloadRequest(url))
        pump(300)
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(fallbackJson(preparedId))
        // The editor must open on the HTTP path well inside the 8 s
        // prepare deadline — the failed prepare fails fast, it never
        // parks the download until the timeout.
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertNull(target!!.swPrepared)
        assertFalse(target.isServiceWorker)
        assertTrue(System.currentTimeMillis() - startedAt < 5000L)
    }

    @Test
    fun `handoff failure outside the ad-block check toasts instead of vanishing (phone-failure audit)`() {
        // P0: only the ad-block check ran guarded — a failure in the
        // SW prepare (here: the bridge's scheduler throws, as a dead
        // WebView would on the phone) killed the whole hand-off with
        // no toast, no editor, no row. The guard closes any drain
        // taken and tells the user, exactly as 1DM toasts on a task
        // exception (FEATURE_MAP §9).
        val (state, host, engine) = hostWithEngineTab()
        val parentId = host.currentTabId!!
        installSwBridge(host, parentId, throwOnSchedule = true)
        val url = "https://example.com/clip.mp4"
        host.onDownloadRequested(downloadRequest(url))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        assertEquals("Could not start download", state.toastMessage)
    }

    @Test
    fun `editor opened for a link prepares first on first sight`() {
        val (state, host, engine) = hostWithEngineTab()
        val parentId = host.currentTabId!!
        val (bridge, platform) = installSwBridge(host, parentId)
        val url = "https://example.com/clip.mp4"
        // The long-press path: no listener request, no prior
        // prepare — the editor-open prepares.
        state.openDownloadEditorForLink(url, "video/mp4", 1024L)
        pump(300)
        assertTrue(platform.evaluateScripts.any { it.contains("\"prepare\"") })
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, url))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(preparedId, target!!.swPrepared?.id)
        assertTrue(target.isServiceWorker)
        state.confirmDownloadEditor("clip.mp4", null, null)
        assertEquals(1, engine.captures.size)
        assertEquals(preparedId, engine.captures[0].swPrepared?.id)
        assertEquals(SourceType.SERVICE_WORKER, engine.captures[0].sourceType)
    }

    // ---- Spec 025 §10 (final re-audit F-1, 2026-12-03) ----
    //
    // The refresh path was the ONE download path with no SW
    // prepare: `resolveRefreshCapture` never called
    // `prepareSwForDownload` and closed any pending Prepared, so
    // a worker-served refreshed link resumed over plain HTTP and
    // failed for worker-only content. These tests drive the
    // refresh through the real host with a fake installed +
    // controlled bridge on the refresh tab: AUTO drains through
    // the worker, MANUAL carries the drain in the editor (confirm
    // hands it to the engine, dismiss closes it), and the
    // non-servable / failed-prepare cases stay plain HTTP.

    /** The expired row a refresh re-captures (same-origin referer, so the tab's worker can serve the fresh URL). */
    private fun refreshEntity(id: Long = 7L) = DownloadEntity(
        id = id,
        url = "https://example.com/old/clip.mp4",
        fileName = "clip.mp4",
        referrer = "https://example.com/watch",
        userAgent = "TestUA/1.0",
        totalBytes = 1024L,
        destination = "Download",
        partPath = "/tmp/clip.mp4.part",
        createdAt = 1000,
        updatedAt = 1000,
        status = DownloadStatus.FAILED,
        errorReason = "LINK_EXPIRED",
    )

    private data class RefreshSetup(
        val state: NeoState,
        val host: FulgurisBrowserHost,
        val engine: FakeEngine,
        val coordinator: BrowserRefreshCoordinator,
        val bridge: ServiceWorkerDownloadBridge,
        val platform: FakeSwPlatform,
        /** The refresh tab's engine id (the session sits on it). */
        val tabId: Int,
        /** The AUTO refresh's result (null = a manual session). */
        val autoResult: CompletableFuture<RefreshedLink?>?,
    )

    /**
     * A host + coordinator wired for a refresh on the current tab:
     * the coordinator's opener returns the current tab's id, so
     * the session sits on the tab the download request arrives
     * on. [auto] selects the AUTO session (the engine's
     * `coordinator.refresh`, on a daemon thread) or the MANUAL
     * one (the user tapped "Refresh link").
     */
    private fun hostWithRefresh(auto: Boolean): RefreshSetup {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        state.warnBeforeData = false
        val coordinator = BrowserRefreshCoordinator()
        val host = FulgurisBrowserHost(context, state, refreshCoordinator = coordinator)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("the core must finish restoring before tabs open", host.tabsReady)
        host.openTab("https://example.com", incognito = false)
        val tabId = host.currentTabId!!
        val (bridge, platform) = installSwBridge(host, tabId)
        coordinator.openReferrerPage = { _, _ -> tabId.toString() }
        val autoResult = if (auto) {
            CompletableFuture<RefreshedLink?>().also { future ->
                Thread {
                    runCatching {
                        future.complete(runBlocking { coordinator.refresh(refreshEntity()) })
                    }.onFailure { future.completeExceptionally(it) }
                }.apply { isDaemon = true }.start()
            }
        } else {
            // CI-fix-30 (F11): the manual open is suspend (tab
            // creation hops to Main) — runBlocking on this test's
            // calling thread, the same shape the AUTO branch uses.
            runBlocking { coordinator.openRefreshTabManually(refreshEntity()) }
            null
        }
        return RefreshSetup(state, host, engine, coordinator, bridge, platform, tabId, autoResult)
    }

    @Test
    fun `auto refresh of a worker-served url drains through the worker`() {
        val (state, host, _, _, bridge, platform, tabId, autoResult) = hostWithRefresh(auto = true)
        // Let the engine's refresh() subscribe before the capture
        // lands, or the tab-close emission could win the race.
        pump(300)
        val freshUrl = "https://example.com/clip.mp4?sig=new"
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(300)
        assertTrue(platform.evaluateScripts.any { it.contains("\"prepare\"") })
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, freshUrl))
        // Pump until the engine's refresh returns (the host's
        // hand-off runs on the main looper — a blocking get() here
        // would starve it). Bounded: the refresh must land well
        // inside the 8 s prepare deadline + the check.
        val deadline = System.currentTimeMillis() + 10_000
        while (!autoResult!!.isDone && System.currentTimeMillis() < deadline) pump(200)
        assertTrue("the engine's refresh must return the fresh link", autoResult.isDone)
        val refreshed = autoResult.get()
        assertNotNull("the engine's refresh must return the fresh link", refreshed)
        assertEquals(freshUrl, refreshed!!.url)
        // The Prepared was consumed by the engine (drain, not HTTP).
        assertEquals(preparedId, refreshed.swPrepared?.id)
        assertNull(host.peekPendingSwPrepared())
        // AUTO never opens the editor, and the drain was not closed
        // (no release): the engine owns it now.
        assertNull(state.downloadEditorTarget)
        assertTrue(platform.evaluateScripts.none { it.contains("\"release\"") })
        // The referer tab stays open while the drain is live —
        // closing it would destroy the tab's bridge and kill the
        // stream. The drain ending closes the tab (the engine
        // closes the drain when its run ends).
        assertTrue(state.tabs.any { it.engineTabId == tabId.toString() })
        refreshed.swPrepared?.close()
        pump(500)
        assertFalse(state.tabs.any { it.engineTabId == tabId.toString() })
    }

    @Test
    fun `manual refresh editor carries the drain and confirm hands it to the engine`() {
        val (state, host, engine, _, bridge, platform, tabId, _) = hostWithRefresh(auto = false)
        val freshUrl = "https://example.com/clip.mp4?sig=new"
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(300)
        assertTrue(platform.evaluateScripts.any { it.contains("\"prepare\"") })
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, freshUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(freshUrl, target!!.url)
        assertEquals("clip.mp4", target.fileName)
        assertEquals(7L, target.refreshDownloadId)
        assertTrue(target.isServiceWorker)
        assertEquals(preparedId, target.preparedId)
        assertNotNull(target.swPrepared)
        assertEquals(preparedId, target.swPrepared!!.id)
        assertNull(host.peekPendingSwPrepared())
        // No release: the drain is held by the editor, not closed.
        assertTrue(platform.evaluateScripts.none { it.contains("\"release\"") })
        // Confirm hands the drain to the engine (same row, new URL).
        val ok = runBlocking { state.confirmRefreshDownloadEditor("clip.mp4", null, null) }
        assertTrue(ok)
        assertEquals(1, engine.refreshReplacements.size)
        val replacement = engine.refreshReplacements[0]
        assertEquals(7L, replacement.id)
        assertEquals(freshUrl, replacement.newUrl)
        assertEquals(preparedId, replacement.swPrepared?.id)
        assertEquals(preparedId, state.lastConfirmedSwPreparedId)
        // Still no release, and the tab is still open: the engine
        // owns the drain now and closes it (and the tab) when its
        // run ends.
        assertTrue(platform.evaluateScripts.none { it.contains("\"release\"") })
        assertTrue(state.tabs.any { it.engineTabId == tabId.toString() })
    }

    @Test
    fun `manual refresh editor dismiss closes the drain instead of leaking it`() {
        val (state, host, engine, _, bridge, platform, tabId, _) = hostWithRefresh(auto = false)
        val freshUrl = "https://example.com/clip.mp4?sig=new"
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(300)
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, freshUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertNotNull(target!!.swPrepared)
        assertEquals(preparedId, target.swPrepared!!.id)
        assertTrue(platform.evaluateScripts.none { it.contains("\"release\"") })
        // Dismiss (no confirm): the editor closes and the held
        // drain must be released — a live page-side stream, never
        // a leak — and the referer tab closes with it (it only
        // stayed open to serve the drain).
        state.closeDownloadEditor()
        assertNull(state.downloadEditorTarget)
        assertTrue(
            "dismiss must release the prepared stream, got ${platform.evaluateScripts}",
            platform.evaluateScripts.any { it.contains("\"release\"") && it.contains(preparedId) },
        )
        pump(500)
        assertFalse(state.tabs.any { it.engineTabId == tabId.toString() })
        assertEquals(0, engine.refreshReplacements.size)
    }

    @Test
    fun `refresh of a non-servable link is unchanged plain http with no prepare attempted`() {
        val (state, host, engine, _, _, platform, tabId, _) = hostWithRefresh(auto = false)
        // Cross-origin: the worker cannot serve it, so no prepare
        // is attempted at all — the refresh still completes over
        // plain HTTP, exactly as before.
        val freshUrl = "https://cdn.example.com/clip.mp4?sig=new"
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(1000)
        assertTrue(platform.evaluateScripts.none { it.contains("\"prepare\"") })
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(freshUrl, target!!.url)
        assertFalse(target.isServiceWorker)
        assertNull(target.swPrepared)
        assertNull(target.preparedId)
        // A plain refresh still closes the referer tab at once —
        // only a worker-served capture keeps it open for the drain.
        assertFalse(state.tabs.any { it.engineTabId == tabId.toString() })
        val ok = runBlocking { state.confirmRefreshDownloadEditor("clip.mp4", null, null) }
        assertTrue(ok)
        assertEquals(1, engine.refreshReplacements.size)
        assertEquals(freshUrl, engine.refreshReplacements[0].newUrl)
        assertNull(engine.refreshReplacements[0].swPrepared)
    }

    @Test
    fun `failed prepare on refresh falls back to http and the refresh still completes`() {
        val (state, host, engine, _, bridge, platform, _, _) = hostWithRefresh(auto = false)
        val freshUrl = "https://example.com/clip.mp4?sig=new"
        val startedAt = System.currentTimeMillis()
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(300)
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(fallbackJson(preparedId))
        // The failed prepare fails fast — the editor opens on the
        // HTTP path well inside the 8 s prepare deadline, and the
        // refresh still completes.
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(freshUrl, target!!.url)
        assertFalse(target.isServiceWorker)
        assertNull(target.swPrepared)
        val ok = runBlocking { state.confirmRefreshDownloadEditor("clip.mp4", null, null) }
        assertTrue(ok)
        assertEquals(1, engine.refreshReplacements.size)
        assertNull(engine.refreshReplacements[0].swPrepared)
        assertTrue(System.currentTimeMillis() - startedAt < 5000L)
    }

    /** A recording drain: counts `close()` calls (never drains). */
    private class RecordingDrain : com.dreamsofts.neodm.engine.SwPreparedDrain {
        var closes = 0
        override val id: String = "sw-test"
        override val expectedLength: Long = 1024L
        override fun drain(
            out: java.io.OutputStream,
            isCancelled: () -> Boolean,
            onProgress: (Int) -> Unit,
        ): Long = 0L

        override fun close() {
            closes++
        }
    }

    @Test
    fun `dropping a prepared multi-select request closes its drain instead of leaking it`() {
        // The warn gate parks the prepared request; the cancel
        // drops it — the drain (a live page-side stream against
        // the bridge's open budget) must be closed, not leaked.
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        val drain = RecordingDrain()
        val request = EnqueueRequest(
            url = "https://example.com/clip.mp4",
            swPrepared = drain,
        )
        state.startCapture(request)
        assertEquals(request, state.pendingWarnCapture)
        assertEquals(0, drain.closes)
        assertEquals(0, engine.captures.size)
        state.cancelWarnDownload()
        assertNull(state.pendingWarnCapture)
        assertEquals(1, drain.closes)
        assertEquals(0, engine.captures.size)
    }

    @Test
    fun `roaming drop of a prepared multi-select request closes its drain`() {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        state.isRoaming = true
        val drain = RecordingDrain()
        state.startCapture(
            EnqueueRequest(
                url = "https://example.com/clip.mp4",
                swPrepared = drain,
            ),
        )
        assertEquals(1, drain.closes)
        assertEquals(0, engine.captures.size)
    }

    @Test
    fun `http 404 renders the site page instead of the error card (spec 021 A-05)`() {
        val (state, host, parentId) = hostWithParentTab()
        val parentView = host.engineWebView(parentId)!!
        val client = parentView.webViewClient
        // A 404 is the server's own page — the WebView renders it, so
        // no error card and no toast.
        val response = android.webkit.WebResourceResponse("text/html", "UTF-8", null)
        response.setStatusCodeAndReasonPhrase(404, "Not Found")
        client.onReceivedHttpError(parentView, mainFrameRequest("https://example.com/broken"), response)
        assertNull(state.pageError)
        assertNull(state.toastMessage)
        // A transport failure (dead host) still raises the card.
        val error = android.webkit.TestWebResourceError(
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP,
            "net::ERR_NAME_NOT_RESOLVED",
        )
        client.onReceivedError(parentView, mainFrameRequest("https://example.com/dead"), error)
        val pageError = state.pageError
        assertNotNull(pageError)
        assertEquals("https://example.com/dead", pageError!!.url)
        // Spec 021 A-13: the card carries the canonical code + a
        // friendly message, not the raw description.
        assertEquals("ERR_NAME_NOT_RESOLVED", pageError.code)
        assertTrue(pageError.friendly.contains("couldn't be found"))
        assertEquals("net::ERR_NAME_NOT_RESOLVED", pageError.details)
    }

    @Test
    fun `desktop site toggle reloads the page with the desktop UA (spec 021 A-04)`() {
        val (state, host, parentId) = hostWithParentTab()
        val view = host.engineWebView(parentId)!!
        val tab = host.currentTab()!!
        // The tab is mid-load after openTab; settle it so a fresh
        // load is observable through isLoading.
        tab.stopLoading()
        assertFalse(tab.isLoading)
        host.setDesktopSite(true)
        assertTrue(state.desktopSite)
        assertTrue(view.settings.userAgentString.contains("Windows NT"))
        // The toggle reloaded the page: loadUrl marks the tab loading again.
        assertTrue(tab.isLoading)
        // Toggling back restores the mobile UA and reloads again.
        tab.stopLoading()
        host.setDesktopSite(false)
        assertFalse(state.desktopSite)
        assertFalse(view.settings.userAgentString.contains("Windows NT"))
        assertTrue(tab.isLoading)
    }

    @Test
    fun `a normal tab records its visit in history (spec 021 A-02 positive control)`() {
        val (state, host, parentId) = hostWithParentTab()
        // The client's onPageFinished skips under Robolectric (the
        // shadow WebView's progress is never 100), so drive the host
        // callback directly — it is the code under test here. The
        // parent tab was opened at https://example.com, which is the
        // URL the host records.
        host.onPageFinished(host.currentTab()!!)
        assertEquals(1, state.history.size)
        assertEquals("https://example.com", state.history[0].url)
        assertEquals(1, state.visitedPages.size)
    }

    @Test
    fun `per-site text size applies live without a reload (spec 021 A-16)`() {
        val (state, host, parentId) = hostWithParentTab()
        val view = host.engineWebView(parentId)!!
        val tab = host.currentTab()!!
        assertEquals(100, view.settings.textZoom)
        // Settle the tab so a reload would be observable.
        tab.stopLoading()
        assertFalse(tab.isLoading)
        state.onSiteSettingsChanged?.invoke(
            "example.com",
            com.dreamsofts.neodm.browser.SiteSettings(textZoom = 150),
        )
        // The apply is synchronous (the persist follows in a launch).
        assertEquals(150, view.settings.textZoom)
        // No reload was issued for a text-size change.
        assertFalse(tab.isLoading)
    }

    @Test
    fun `js alert routes through the host to the themed dialog (spec 021 A-14)`() {
        val (state, host, parentId) = hostWithParentTab()
        val view = host.engineWebView(parentId)!!
        val chromeClient = view.webChromeClient as android.webkit.WebChromeClient
        // A real JsResult cannot be built in a test (package-private
        // constructor, final confirm/cancel, no Robolectric shadow),
        // so the result is null here — the routing is what is under
        // test; the confirm() call itself is a one-line lambda.
        assertTrue(chromeClient.onJsAlert(view, "https://example.com", "Hello", null))
        val pending = state.jsDialog
        assertNotNull(pending)
        assertEquals(com.neodm.ui.model.JsDialogKind.Alert, pending!!.kind)
        assertEquals("example.com", pending.host)
        assertEquals("Hello", pending.message)
        // Answering the themed dialog clears it.
        state.answerJsDialog("")
        assertNull(state.jsDialog)
    }

    @Test
    fun `js confirm cancel routes and clears the dialog (spec 021 A-14)`() {
        val (state, host, parentId) = hostWithParentTab()
        val view = host.engineWebView(parentId)!!
        val chromeClient = view.webChromeClient as android.webkit.WebChromeClient
        assertTrue(chromeClient.onJsConfirm(view, "https://example.com", "Are you sure?", null))
        assertEquals(com.neodm.ui.model.JsDialogKind.Confirm, state.jsDialog?.kind)
        state.answerJsDialog(null)
        assertNull(state.jsDialog)
    }

    @Test
    fun `file chooser forwards the page accept types and multiple flag (spec 021 A-10)`() {
        val (state, host, parentId) = hostWithParentTab()
        var captured: Pair<Boolean, List<String>>? = null
        state.onFileChooserRequest = { multiple, acceptTypes ->
            captured = multiple to acceptTypes.toList()
        }
        val callback = android.webkit.ValueCallback<Array<android.net.Uri>> {}
        host.showFileChooser(callback, arrayOf("image/*"), false)
        assertEquals(false to listOf("image/*"), captured)
        host.showFileChooser(callback, arrayOf(".pdf", "application/pdf"), true)
        assertEquals(true to listOf(".pdf", "application/pdf"), captured)
    }

    @Test
    fun `chrome client forwards the input accept types and mode (spec 021 A-10)`() {
        val (state, host, parentId) = hostWithParentTab()
        val view = host.engineWebView(parentId)!!
        val chromeClient = view.webChromeClient as android.webkit.WebChromeClient
        var captured: Pair<Boolean, List<String>>? = null
        state.onFileChooserRequest = { multiple, acceptTypes ->
            captured = multiple to acceptTypes.toList()
        }
        val params = object : android.webkit.WebChromeClient.FileChooserParams() {
            override fun getAcceptTypes(): Array<String> = arrayOf("image/*")
            override fun getMode(): Int = android.webkit.WebChromeClient.FileChooserParams.MODE_OPEN
            override fun isCaptureEnabled(): Boolean = false
            override fun getTitle(): CharSequence? = null
            override fun getFilenameHint(): String? = null
            override fun createIntent(): android.content.Intent = android.content.Intent()
        }
        val callback = android.webkit.ValueCallback<Array<android.net.Uri>> {}
        assertTrue(chromeClient.onShowFileChooser(view, callback, params))
        assertEquals(false to listOf("image/*"), captured)
        val multiParams = object : android.webkit.WebChromeClient.FileChooserParams() {
            override fun getAcceptTypes(): Array<String> = arrayOf(".pdf")
            override fun getMode(): Int = android.webkit.WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
            override fun isCaptureEnabled(): Boolean = false
            override fun getTitle(): CharSequence? = null
            override fun getFilenameHint(): String? = null
            override fun createIntent(): android.content.Intent = android.content.Intent()
        }
        assertTrue(chromeClient.onShowFileChooser(view, callback, multiParams))
        assertEquals(true to listOf(".pdf"), captured)
    }

    @Test
    fun `closing a tab offers undo and restores it from Recently closed (spec 021 A-18)`() {
        val (state, host, _) = hostWithParentTab()
        val second = host.openTab("https://example.org/second", incognito = false)
        val secondUi = state.tabs.firstOrNull { it.engineTabId == second.engineTabId }
        assertNotNull(secondUi)
        val countBefore = state.tabs.size
        state.closeTab(secondUi!!.id)
        assertEquals("https://example.org/second", state.tabClosedUndo?.tab?.url)
        assertEquals(countBefore - 1, state.tabs.size)
        assertTrue(state.tabs.none { it.id == secondUi.id })
        state.undoCloseTab()
        assertNull(state.tabClosedUndo)
        assertTrue(state.tabs.any { it.url == "https://example.org/second" })
    }

    @Test
    fun `blob progress drives the state row and clears on save and failure (spec 021 A-17)`() {
        val (state, host, _) = hostWithParentTab()
        assertNull(state.blobDownloadProgress)
        host.onBlobDownloadProgress(42)
        val progress = state.blobDownloadProgress
        assertNotNull(progress)
        assertEquals(42, progress!!.percent)
        assertEquals("Downloading", progress.phase)
        host.onBlobDownloadProgress(80, "Saving")
        assertEquals(80, state.blobDownloadProgress?.percent)
        assertEquals("Saving", state.blobDownloadProgress?.phase)
        host.onBlobDownloadFailed()
        assertNull(state.blobDownloadProgress)
        host.onBlobDownloadProgress(10)
        host.onBlobDownloadSaved("file.zip", android.net.Uri.parse("content://x"))
        assertNull(state.blobDownloadProgress)
    }

    @Test
    fun `blocked pop-up offers Show and Always allow, then opens freely (spec 021 B-09)`() {
        val (state, host, parentId) = hostWithParentTab()
        val countBefore = state.tabs.size
        // A non-gesture pop-up is held, not opened — the snackbar offers it back.
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertEquals("example.com", state.blockedPopupDomain)
        assertEquals(countBefore, state.tabs.size)
        // Show opens it once (driven through the state, as the snackbar does).
        state.showBlockedPopupOnce()
        assertNull(state.blockedPopupDomain)
        assertEquals(countBefore + 1, state.tabs.size)
        assertTrue(state.pageTabPending)
        // A second block from the opener (the current tab is now the
        // blank pop-up, so the opener's client is what matters), then
        // Always allow: the exception persists and the pop-up opens —
        // and a third block opens straight away.
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        state.allowBlockedPopupForSite()
        assertNull(state.blockedPopupDomain)
        assertEquals(countBefore + 2, state.tabs.size)
        assertTrue(createWindow(host, parentId, isUserGesture = false))
        assertEquals(countBefore + 3, state.tabs.size)
        assertNull(state.blockedPopupDomain)
    }

    @Test
    fun `site-info Pop-ups off after Always allow really blocks (B17 P1-BRW-6)`() {
        val (state, host, parentId) = hostWithParentTab()
        val countBefore = state.tabs.size
        // Block, then "Always allow": the exception persists and a
        // later pop-up opens freely.
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        state.allowBlockedPopupForSite()
        assertEquals(countBefore + 1, state.tabs.size)
        assertTrue(createWindow(host, parentId, isUserGesture = false))
        assertEquals(countBefore + 2, state.tabs.size)
        // The Site-info sheet's Pop-ups row OFF — the exact copy
        // the fixed row emits (tri-state BLOCK + boolean false) —
        // through the same onSiteSettingsChanged seam the sheet
        // uses. Before B17 the row wrote only popupsAllowed=false
        // and the pop-up kept opening while the sheet showed off.
        // The copy sets both pop-up fields, so a store read that
        // lands before the async persist cannot skew the test.
        val settings = runBlocking { host.siteSettingsFor("example.com") }
        state.onSiteSettingsChanged?.invoke(
            "example.com",
            settings.copy(popupsAllowed = false, popupHandling = PopupHandling.BLOCK.siteValue),
        )
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertEquals(countBefore + 2, state.tabs.size)
        assertEquals("example.com", state.blockedPopupDomain)
    }

    @Test
    fun `site-info extra extension persists and maps to the VS capture settings for that host (B20 P2-BRW-1)`() {
        val (state, host, _) = hostWithParentTab()
        // The exact copy the fixed Site-info rows emit: the extra
        // extension + its gate toggle + the per-site skip-editor
        // flag, through the same onSiteSettingsChanged seam the
        // sheet uses. Before B20 no screen wrote these fields at
        // all, so a site needing an extra extension captured could
        // not be fixed in-app.
        val settings = runBlocking { host.siteSettingsFor("example.com") }
        state.onSiteSettingsChanged?.invoke(
            "example.com",
            settings.copy(
                additionalResourceSniffing = true,
                additionalFileExtensions = "m2ts",
                skipDownloadEditor = true,
            ),
        )
        // Gate-proven (B20): the seam persists fire-and-forget on
        // hostScope (Dispatchers.Main.immediate), and under
        // Robolectric the main looper is paused — the persist never
        // runs until the looper is idled. B17's test never reads
        // the store after the seam, so it never needed this; this
        // test polls the store, so it does. Idling once flushes
        // the launch; the DataStore edit itself runs on its own
        // scope and the poll below waits for it.
        shadowOf(Looper.getMainLooper()).idle()
        // The persist is fire-and-forget (hostScope.launch), so
        // poll until the store read shows the edit — never a fixed
        // sleep, and a missing persist fails by timeout, loudly.
        // The persist bounces back to Main after each suspension
        // (DataStore read, then edit), so the looper is idled on
        // every poll iteration — a single idle() only starts the
        // launch; its resumptions would sit queued forever.
        val back = runBlocking {
            withTimeout(10_000) {
                var read = host.siteSettingsFor("example.com")
                while (read.additionalFileExtensions != "m2ts") {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(50)
                    read = host.siteSettingsFor("example.com")
                }
                read
            }
        }
        assertEquals("m2ts", back.additionalFileExtensions)
        assertTrue(back.additionalResourceSniffing)
        assertTrue(back.skipDownloadEditor)
        // The host's per-tab capture settings are this same
        // mapping (`vsCaptureSettingsFor` = store read + mapping):
        // the edited extension reaches the VS Engine for this host.
        val mapped = VsDownloadMapping.siteSettingsToVsCaptureSettings(back)
        assertEquals(listOf("m2ts"), mapped.additionalFileExtensions)
        assertTrue(mapped.additionalResourceSniffing)
    }

    @Test
    fun `two blocked pop-ups queue FIFO and acting on one surfaces the next (spec 025 Gap 13, R-3)`() {
        val (state, host, parentId) = hostWithParentTab()
        val countBefore = state.tabs.size
        // Two blocks in a row: both are held — the second does not
        // overwrite the first's transport.
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertEquals("example.com", state.blockedPopupDomain)
        assertEquals(1, state.blockedPopupQueuedCount)
        assertEquals(countBefore, state.tabs.size)
        // Show opens the FIRST held pop-up and surfaces the second.
        state.showBlockedPopupOnce()
        assertEquals(countBefore + 1, state.tabs.size)
        assertEquals("example.com", state.blockedPopupDomain)
        assertEquals(0, state.blockedPopupQueuedCount)
        // Show again opens the second; the notice clears.
        state.showBlockedPopupOnce()
        assertEquals(countBefore + 2, state.tabs.size)
        assertNull(state.blockedPopupDomain)
        assertEquals(0, state.blockedPopupQueuedCount)
    }

    @Test
    fun `dismissing a blocked pop-up surfaces the next queued one (spec 025 Gap 13, R-3)`() {
        val (state, host, parentId) = hostWithParentTab()
        val countBefore = state.tabs.size
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertFalse(createWindow(host, parentId, isUserGesture = false))
        assertEquals(1, state.blockedPopupQueuedCount)
        // Dismiss drops the head without opening a tab; the second surfaces.
        state.dismissBlockedPopup()
        assertEquals(countBefore, state.tabs.size)
        assertEquals("example.com", state.blockedPopupDomain)
        assertEquals(0, state.blockedPopupQueuedCount)
        state.dismissBlockedPopup()
        assertNull(state.blockedPopupDomain)
        assertEquals(0, state.blockedPopupQueuedCount)
        assertEquals(countBefore, state.tabs.size)
    }

    @Test
    fun `long-press menu carries the anchor text to the state (spec 021 B-07)`() {
        val (state, host, _) = hostWithParentTab()
        host.showLongPressMenu("https://example.com/page", null, "Click here")
        assertEquals("https://example.com/page", state.linkMenuUrl)
        assertEquals("Click here", state.linkMenuText)
        host.showLongPressMenu("https://example.com/page", null, null)
        assertNull(state.linkMenuText)
        host.showLongPressMenu("https://example.com/page", "https://example.com/pic.jpg", "Pic")
        assertEquals("https://example.com/pic.jpg", state.imageMenuUrl)
        assertEquals("https://example.com/page", state.imageMenuLinkUrl)
    }

    @Test
    fun `long-press menu creates a group and moves the tab into it (spec 021 A-09)`() {
        val (state, host, parentId) = hostWithParentTab()
        val engineTabId = state.tabs.firstOrNull()?.engineTabId
        assertNotNull(engineTabId)
        state.openGroupPicker(engineTabId!!)
        assertTrue(state.groupPickerOpen)
        assertEquals(engineTabId, state.groupPickerTabId)
        val group = state.createGroupForTab(engineTabId)
        assertNotNull(group)
        state.moveTabToGroup(engineTabId, group!!.id)
        assertFalse(state.groupPickerOpen)
        // The host syncs the engine's assignment back to the state tab.
        assertEquals(group.id, state.tabs.firstOrNull()?.groupId)
        assertEquals(listOf(state.tabs.first()), state.tabsInGroup(group.id))
    }

    @Test
    fun `ssl error shows the interstitial with domain and code (spec 021 A-07)`() {
        val (state, host, parentId) = hostWithParentTab()
        val view = host.engineWebView(parentId)!!
        val client = view.webViewClient
        val handler = android.webkit.TestSslErrorHandler()
        val error = android.net.http.SslError(
            android.net.http.SslError.SSL_UNTRUSTED,
            android.net.http.SslCertificate("CN=example.com", "CN=CA", "Jan 1, 2020", "Jan 1, 2030"),
            "https://example.com/",
        )
        client.onReceivedSslError(view, handler, error)
        val pending = state.sslErrorRequest
        assertNotNull(pending)
        assertEquals("example.com", pending!!.domain)
        assertEquals("NET::ERR_CERT_AUTHORITY_INVALID", pending.code)
        // Back to safety cancels the load; the bypass is never remembered.
        state.answerSslError(false)
        assertNull(state.sslErrorRequest)
        assertTrue(handler.cancelled)
        assertFalse(handler.proceeded)
        // Proceeding works for this one load.
        client.onReceivedSslError(view, handler, error)
        state.answerSslError(true)
        // Spec 025 H (§14): Proceed does not call handler.proceed()
        // itself — it reloads with a one-time bypass, and the
        // RELOAD's error proceeds via that bypass. Simulate the
        // reload's error here (the test's handler stands in for the
        // reload's handler).
        client.onReceivedSslError(view, handler, error)
        assertTrue(handler.proceeded)
    }

    @Test
    fun `close and restore round-trips a tab through Recently closed`() {
        val (state, host, parentId) = hostWithParentTab()
        val second = host.openTab("https://example.com/second", incognito = false)
        assertEquals(3, state.tabs.size)
        assertTrue(host.closeEngineTab(second.engineTabId!!))
        assertEquals(2, state.tabs.size)
        assertEquals(1, state.recentlyClosedTabs.size)
        assertEquals("https://example.com/second", state.recentlyClosedTabs[0].url)
        val restored = host.restoreClosedTab(state.recentlyClosedTabs[0].engineTabId)
        assertNotNull(restored)
        assertEquals(3, state.tabs.size)
        assertEquals("https://example.com/second", restored!!.url)
        assertEquals(parentId.toString(), state.tabs[1].engineTabId)
    }

    @Test
    fun `switching tabs stamps lastUsedAt on the shown tab (the switcher inactive group)`() {
        val (state, host, parentId) = hostWithParentTab()
        val second = host.openTab("https://example.com/second", incognito = false)
        // Both tabs have been shown: the parent first, then the second.
        val parentTab = state.tabs.first { it.engineTabId == parentId.toString() }
        val secondTab = state.tabs.first { it.engineTabId == second.engineTabId }
        assertTrue(parentTab.lastUsedAt > 0L)
        assertTrue(secondTab.lastUsedAt > 0L)
        // Switching back stamps the parent again (newer than the second's stamp).
        assertTrue(host.switchEngineTab(parentId.toString()))
        val parentAgain = state.tabs.first { it.engineTabId == parentId.toString() }
        val secondAgain = state.tabs.first { it.engineTabId == second.engineTabId }
        assertTrue(parentAgain.lastUsedAt >= secondAgain.lastUsedAt)
    }

    /**
     * Spec 021 (B-12): duplicating a tab opens a second tab on the
     * same URL, in the same group. The back/forward list itself is
     * copied by saveState/restoreState — Robolectric's shadow
     * WebView keeps no history list (its copyBackForwardList is
     * always empty and restoreState is a no-op, verified with a
     * throwaway probe), so the copy of the list is phone-only proof;
     * this leg guards the duplicate flow the copy rides on.
     */
    @Test
    fun `duplicating a tab opens a second tab on the same url in the same group`() {
        val (state, host, parentId) = hostWithParentTab("https://example.com/article")
        val engineTabId = parentId.toString()
        val group = state.createGroupForTab(engineTabId)
        assertNotNull(group)
        state.moveTabToGroup(engineTabId, group!!.id)
        val before = state.tabs.size
        val copy = host.duplicateTab(engineTabId)
        assertNotNull(copy)
        assertEquals("https://example.com/article", copy!!.url)
        assertEquals(group.id, copy.groupId)
        assertNotEquals(engineTabId, copy.engineTabId)
        assertEquals(before + 1, state.tabs.size)
    }

    /**
     * Spec 021 (B-13): the ad-block toggle applies live — flipping
     * it on a loaded page reloads the tab (the blocker reads the
     * flag per request, so only a reload changes what the page
     * shows). Same for the per-site exemption in the site settings.
     */
    @Test
    fun `ad-block toggle reloads the loaded page, global and per-site`() {
        val (state, host, parentId) = hostWithParentTab()
        val tab = host.currentTab()!!
        tab.stopLoading()
        assertFalse(tab.isLoading)
        // Global toggle off: the tab reloads with blocking off.
        state.applyAdBlock(false)
        assertFalse(state.adBlock)
        assertTrue(tab.isLoading)
        // Global toggle on: the tab reloads with blocking on.
        tab.stopLoading()
        state.applyAdBlock(true)
        assertTrue(state.adBlock)
        assertTrue(tab.isLoading)
        // Per-site exemption on: the tab reloads (same page, no blocker).
        tab.stopLoading()
        val siteSettings = com.dreamsofts.neodm.browser.SiteSettings(adBlockerOff = true)
        state.onSiteSettingsChanged?.invoke("example.com", siteSettings)
        assertTrue(tab.isLoading)
    }

    /**
     * Spec 021 (C-02): the pull-to-refresh spinner belongs to the
     * pull, not to page progress — a plain load never sets it, and a
     * pull's spinner clears when its load finishes or errors.
     */
    @Test
    fun `pull refresh spinner is the pull's own flag, cleared on finish or error`() {
        val (state, host, _) = hostWithParentTab()
        val tab = host.currentTab()!!
        // A plain load never raises the pull flag.
        assertFalse(state.isPullRefreshing)
        host.onProgressChanged(tab, 50)
        assertFalse(state.isPullRefreshing)
        assertEquals(0.5f, state.pageProgress)
        // A pull raises it; the load finishing clears it.
        state.isPullRefreshing = true
        host.onProgressChanged(tab, 50)
        assertTrue(state.isPullRefreshing)
        host.onProgressChanged(tab, 100)
        assertFalse(state.isPullRefreshing)
        assertEquals(0f, state.pageProgress)
        // A pull that errors clears it too (no stuck spinner).
        state.isPullRefreshing = true
        host.onPageError(
            tab, "https://example.com/",
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED",
        )
        assertFalse(state.isPullRefreshing)
    }

    /**
     * Spec 023 (B-02): "Back to safety" on a blank popup tab must
     * not strand it. The Beta.4 video's movies4u "Download Now"
     * opened an ad redirect (rushloiters.qpon) in a new tab; the
     * load died on the SSL error before committing any URL, and
     * after the interstitial the tab sat white with an empty
     * omnibox. The fix closes the stranded tab — the user lands
     * back on the page they came from — and keeps the attempted
     * URL visible while the interstitial is up.
     */
    @Test
    fun `ssl back-to-safety on a blank popup closes it and returns to the parent`() {
        val (state, host, parentId) = hostWithParentTab("https://movies4u.vet/")
        commitLoad(host, parentId, "https://movies4u.vet/")
        assertEquals("https://movies4u.vet/", state.pageUrl)
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        val popupId = host.currentTabId
        assertNotNull(popupId)
        assertNotEquals(parentId, popupId)
        assertTrue(state.pageTabPending)
        assertNull(state.pageUrl)

        var answered: Boolean? = null
        host.showSslErrorDialog(
            "rushloiters.qpon", "NET::ERR_CERT_AUTHORITY_INVALID",
            "SSL error on rushloiters.qpon: The certificate authority is not trusted.",
            "https://rushloiters.qpon/",
        ) { proceed -> answered = proceed }
        // The attempted URL stays visible while the interstitial is up.
        assertEquals("https://rushloiters.qpon/", state.pageUrl)

        state.answerSslError(false)
        assertEquals(false, answered)
        assertEquals(parentId, host.currentTabId)
        assertFalse(state.pageTabPending)
        assertEquals("https://movies4u.vet/", state.pageUrl)
        assertEquals(2, state.tabs.size)
    }

    /**
     * Spec 023 (B-04): a renderer crash in the CURRENT tab shows
     * Chrome's "Aw, Snap!" state — a persistent card with Reload —
     * instead of a toast that vanishes while the page stays dead.
     * The tab is not auto-reloaded: the reload is the user's choice
     * on the card.
     */
    @Test
    fun `current tab renderer crash shows the crash state`() {
        val (state, host, parentId) = hostWithParentTab()
        commitLoad(host, parentId, "https://example.com/")
        val tab = host.currentTab()!!
        val tabUrl = tab.url
        host.onRenderProcessGone(tab)
        assertNotNull(state.tabCrashed)
        assertEquals(tabUrl, state.tabCrashed?.url)
        assertEquals(parentId, host.currentTabId)
    }

    @Test
    fun `background tab renderer crash shows no crash state`() {
        val (state, host, _) = hostWithParentTab()
        val backgroundTab = host.currentTab()!!
        val foreground = host.openTab("https://example.org", incognito = false)
        val foregroundId = foreground.engineTabId!!.toInt()
        assertEquals(foregroundId, host.currentTabId)
        host.onRenderProcessGone(backgroundTab)
        assertNull(state.tabCrashed)
        assertEquals(foregroundId, host.currentTabId)
    }

    /**
     * Spec 022 (R2-F1b, L2): a BACKGROUND tab's renderer crash must
     * not yank the user to the crashed tab. The pre-fix host
     * re-selected the crashed tab unconditionally, so a background
     * crash stole the foreground. The crashed tab is recreated when
     * the user switches to it; the current tab must not move.
     */
    @Test
    fun `background tab renderer crash does not switch away from the current tab`() {
        val (state, host, parentId) = hostWithParentTab()
        val backgroundTab = host.currentTab()!!
        assertEquals(parentId, host.currentTabId)
        val foreground = host.openTab("https://example.org", incognito = false)
        val foregroundId = foreground.engineTabId!!.toInt()
        assertEquals(foregroundId, host.currentTabId)
        host.onRenderProcessGone(backgroundTab)
        assertEquals(
            "a background crash must not switch tabs",
            foregroundId, host.currentTabId,
        )
        assertEquals(
            foregroundId.toString(),
            state.tabs.first { it.engineTabId == foregroundId.toString() }.engineTabId,
        )
    }

    // ---- B15 (CP-BRW-2 tab hygiene) ----

    @Test
    fun `popup chain of two taps leaves the parent and the latest hop, closing the middle tab (B15 CP-BRW-2)`() {
        // The build-15 chain: every tap opened a NEW foreground tab
        // (tabs 3-7 in 8 minutes). The chain rule collapses it: a
        // popup opened FROM a machine-opened tab closes its opener
        // behind it, so N taps leave at most the current tab plus
        // the user's explicit tabs. The explicit parent is never
        // closed by this rule.
        val (state, host, parentId) = hostWithParentTab()
        // Gate fix 2026-12-12: the fixture starts with TWO tabs
        // (the host's home tab plus the parent), not one — the
        // original absolute counts (2 after the first tap) failed
        // before the chain rule even ran. Count relative to the
        // fixture, as the B-09/FIFO legs already do.
        val countBefore = state.tabs.size
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        assertEquals(countBefore + 1, state.tabs.size)
        val hopId = host.currentTabId!!
        assertNotEquals(parentId, hopId)
        assertTrue(state.tabs.any { it.engineTabId == parentId.toString() })
        // Second tap, on the hop tab itself: the new tab opens and
        // the hop closes behind it — the count stays countBefore + 1.
        assertTrue(createWindow(host, hopId, isUserGesture = true))
        val latestId = host.currentTabId!!
        assertNotEquals(hopId, latestId)
        assertEquals(countBefore + 1, state.tabs.size)
        assertTrue(state.tabs.any { it.engineTabId == parentId.toString() })
        assertFalse(state.tabs.any { it.engineTabId == hopId.toString() })
        assertTrue(state.tabs.any { it.engineTabId == latestId.toString() })
        assertEquals(latestId, host.currentTabId)
    }

    @Test
    fun `file-url tab closes after the editor confirm owns the download (B15 CP-BRW-2)`() {
        // The build-15 case: tab 7 was the bare R2 file URL and
        // stayed open after the 20:52:20 hand-off. Once the editor
        // confirm owns the download, the bare file-URL tab has
        // served its purpose and closes. The editor still opens
        // first (the typed-URL leg guards that); the close happens
        // only on confirm.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab(parentUrl = pdfUrl)
        val fileTabId = host.currentTabId!!
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(pdfUrl, target!!.url)
        state.confirmDownloadEditor("pdf.pdf", null, null)
        assertEquals(1, engine.captures.size)
        assertNull(state.downloadEditorTarget)
        pump(500)
        assertFalse(state.tabs.any { it.engineTabId == fileTabId.toString() })
    }

    @Test
    fun `file-url tab closes after a direct start owns the download (B15 CP-BRW-2)`() {
        // Same rule, no editor: with the editor skipped globally the
        // direct start owns the download at once, so the file-URL
        // tab closes right after the start.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab(parentUrl = pdfUrl)
        val fileTabId = host.currentTabId!!
        state.skipDownloadEditorGlobal = true
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNull(state.downloadEditorTarget)
        assertEquals(1, engine.captures.size)
        pump(500)
        assertFalse(state.tabs.any { it.engineTabId == fileTabId.toString() })
    }

    @Test
    fun `file-url tab stays when the editor is dismissed (B15 CP-BRW-2)`() {
        // A dismiss owns nothing: the user may still want the tab
        // (re-tap, or just the page), so the pending close is
        // dropped without closing.
        val pdfUrl = "https://www.pdf995.com/samples/pdf.pdf"
        val (state, host, engine) = hostWithEngineTab(parentUrl = pdfUrl)
        val fileTabId = host.currentTabId!!
        host.onDownloadRequested(downloadRequest(pdfUrl))
        pump(1000)
        assertNotNull(state.downloadEditorTarget)
        state.closeDownloadEditor()
        assertNull(state.downloadEditorTarget)
        assertTrue(engine.captures.isEmpty())
        pump(500)
        assertTrue(state.tabs.any { it.engineTabId == fileTabId.toString() })
    }

    @Test
    fun `refresh tab is never closed by the file-tab rule (B15 CP-BRW-2)`() {
        // The refresh tab is the capture surface: a refresh capture
        // returns before the file-tab rule is even reached, so the
        // MANUAL editor opens and the tab is still there. (The
        // refresh flow's own close-on-no-capture / drain-end close
        // is untouched — this leg stops at the editor opening.)
        val (state, host, _, _, bridge, platform, tabId, _) = hostWithRefresh(auto = false)
        val freshUrl = "https://example.com/clip.mp4?sig=new"
        host.onDownloadRequested(downloadRequest(freshUrl))
        pump(300)
        assertTrue(platform.evaluateScripts.any { it.contains("\"prepare\"") })
        val preparedId = prepareIdFrom(platform)
        bridge.receiveText(readyJson(preparedId, freshUrl))
        pump(1000)
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals(freshUrl, target!!.url)
        assertEquals(7L, target.refreshDownloadId)
        assertTrue(state.tabs.any { it.engineTabId == tabId.toString() })
    }

    @Test
    fun `many-tabs hint fires when the count reaches the threshold and not below it (B15 CP-BRW-2)`() {
        // Warning only, never a cap: below the threshold nothing
        // changes; reaching it surfaces the hint once; opening
        // further tabs does not re-fire. The seam sets the
        // threshold to two above the fixture count instead of
        // opening 15 real tabs. (Gate fix 2026-12-12: the fixture
        // starts with TWO tabs — the host's home tab plus the
        // parent — so the original absolute `assertEquals(1, …)`
        // failed before any tab was opened.)
        val (state, host, _) = hostWithEngineTab()
        val countBefore = state.tabs.size
        host.manyTabsWarningThreshold = countBefore + 2
        assertEquals(countBefore, state.tabs.size)
        assertNull(state.toastMessage)
        host.openTab("https://example.com/a", false)
        assertEquals(countBefore + 1, state.tabs.size)
        assertNull(state.toastMessage)
        host.openTab("https://example.com/b", false)
        assertEquals(countBefore + 2, state.tabs.size)
        assertEquals("Many tabs open (${countBefore + 2} tabs)", state.toastMessage)
        host.openTab("https://example.com/c", false)
        assertEquals(countBefore + 3, state.tabs.size)
        assertEquals("Many tabs open (${countBefore + 2} tabs)", state.toastMessage)
    }

    @Test
    fun `many-tabs crossing is edge-triggered (B15 CP-BRW-2)`() {
        // The pure predicate behind the hint: only a below-to-at-or-
        // above move fires. Staying above, or dropping back below,
        // does not.
        val (_, host, _) = hostWithEngineTab()
        host.manyTabsWarningThreshold = 3
        assertTrue(host.manyTabsHintCrossed(2, 3))
        assertTrue(host.manyTabsHintCrossed(0, 3))
        assertFalse(host.manyTabsHintCrossed(3, 4))
        assertFalse(host.manyTabsHintCrossed(1, 2))
        assertFalse(host.manyTabsHintCrossed(4, 3))
    }
}
