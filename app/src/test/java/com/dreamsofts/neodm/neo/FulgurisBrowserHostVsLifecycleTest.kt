package com.dreamsofts.neodm.neo

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.webkit.WebResourceRequest
import androidx.test.core.app.ApplicationProvider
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
 * B2 (CP-VS-4, P2-VS-11): the ServiceWorker fetch attribution.
 * The SW client carries no tab id, so the host routes by the
 * request's Referer — [FulgurisBrowserHost.swTabIdForReferer]
 * prefers the tab whose registry was last started for exactly that
 * URL, then a same-host tab, and returns null when the platform
 * gives no usable signal (the observer then falls back to the
 * current tab). Driven through the real host, same pattern as
 * [FulgurisBrowserHandoffTest]: two tabs commit real navigations
 * through their WebViewClients, so each tab's wiring carries its
 * page URL.
 */
@RunWith(RobolectricTestRunner::class)
class FulgurisBrowserHostVsLifecycleTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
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

    /** A host with two tabs, each committed to its own page. */
    private fun hostWithTwoTabs(): Triple<FulgurisBrowserHost, Int, Int> {
        val state = NeoState()
        val host = FulgurisBrowserHost(context, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("the core must finish restoring before tabs open", host.tabsReady)
        val tabA = host.openTab("https://a.example.org/watch", incognito = false)
        val tabB = host.openTab("https://b.example.org/watch", incognito = false)
        val idA = tabA.engineTabId!!.toInt()
        val idB = tabB.engineTabId!!.toInt()
        commitLoad(host, idA, "https://a.example.org/watch")
        commitLoad(host, idB, "https://b.example.org/watch")
        return Triple(host, idA, idB)
    }

    @Test
    fun `an SW referer naming a tab's page routes to that tab`() {
        val (host, idA, idB) = hostWithTwoTabs()
        assertEquals(idB, host.swTabIdForReferer("https://b.example.org/watch"))
        assertEquals(idA, host.swTabIdForReferer("https://a.example.org/watch"))
    }

    @Test
    fun `an SW referer on a known host but another path routes by host`() {
        val (host, _, idB) = hostWithTwoTabs()
        assertEquals(idB, host.swTabIdForReferer("https://b.example.org/other/page"))
    }

    @Test
    fun `an SW referer naming no tab returns null`() {
        val (host, _, _) = hostWithTwoTabs()
        assertNull(host.swTabIdForReferer("https://unknown.example.org/watch"))
        assertNull(host.swTabIdForReferer(""))
    }
}
