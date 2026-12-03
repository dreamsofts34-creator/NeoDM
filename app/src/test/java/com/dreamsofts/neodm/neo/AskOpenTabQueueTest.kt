package com.dreamsofts.neodm.neo

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.browser.SiteSettings
import com.neodm.ui.model.NeoState
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Spec 025 H (§15) + 2026-12-03 gap audit C2: the ask-before-open-
 * new-tab queue, driven directly through the real host's
 * `onCreateWindow` (not just the queue mechanics — those are proven
 * by PendingPromptQueueTest). A second `window.open` while the first
 * confirm is showing waits its turn; answering the head opens its
 * tab and shows the next confirm; denying drops the head's transport
 * and shows the next confirm. The per-site flag is set through the
 * state's site-settings hook — the same path the site-info sheet
 * uses — because the host's `domainSettings` is private.
 */
@RunWith(RobolectricTestRunner::class)
class AskOpenTabQueueTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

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

    /** The parent committed its URL and its site asks before opening a new tab. */
    private fun hostWithAskOpenTab(): Triple<NeoState, FulgurisBrowserHost, Int> {
        val triple = hostWithParentTab()
        val (state, host, parentId) = triple
        commitLoad(host, parentId, "https://example.com")
        state.onSiteSettingsChanged?.invoke("example.com", SiteSettings(askOpenTab = true))
        return triple
    }

    @Test
    fun `second window open queues behind the first ask-open-tab confirm`() {
        val (state, host, parentId) = hostWithAskOpenTab()
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        assertEquals("example.com", state.openTabConfirm)
        assertEquals(2, state.tabs.size)
        // A second window.open while the first confirm shows waits
        // its turn instead of overwriting the first transport.
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        assertEquals("example.com", state.openTabConfirm)
        assertEquals(2, state.tabs.size)
        // Allow the first: its tab opens and the second confirm shows.
        state.answerOpenTabConfirm(true)
        assertEquals(3, state.tabs.size)
        assertEquals("example.com", state.openTabConfirm)
        // Allow the second: its tab opens and no confirm remains.
        state.answerOpenTabConfirm(true)
        assertEquals(4, state.tabs.size)
        assertNull(state.openTabConfirm)
    }

    @Test
    fun `denying the first ask-open-tab confirm shows the second and opens nothing`() {
        val (state, host, parentId) = hostWithAskOpenTab()
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        assertEquals(2, state.tabs.size)
        // Deny the first: its transport is dropped, the second
        // confirm shows, no tab opens.
        state.answerOpenTabConfirm(false)
        assertEquals(2, state.tabs.size)
        assertEquals("example.com", state.openTabConfirm)
        // Deny the second: nothing opens and no confirm remains.
        state.answerOpenTabConfirm(false)
        assertEquals(2, state.tabs.size)
        assertNull(state.openTabConfirm)
    }
}
