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
import com.neodm.ui.model.NeoState
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Spec 025 crash-hardening, re-audit R3: a failed pop-up tab used
 * to vanish silently (`openPopupTab` swallowed the throw and
 * returned false — the WebView treats false as "no window
 * created"). It now surfaces the same way as openTab /
 * openTabInBackground (A6/A7): the non-cancelable tab-creation
 * error dialog with the exception detail. The failure is injected
 * through the host's [FulgurisBrowserHost.popupTabFactory] seam —
 * the production failure is a throwing system WebView, which
 * cannot be produced on demand.
 */
@RunWith(RobolectricTestRunner::class)
class PopupTabFailureTest {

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

    @Test
    fun `a failing pop-up tab shows the tab-create failure dialog instead of vanishing`() {
        val (state, host, parentId) = hostWithParentTab()
        host.popupTabFactory = { throw IllegalStateException("WebView constructor failed") }
        assertFalse(createWindow(host, parentId, isUserGesture = true))
        assertTrue(state.tabCreateFailed)
        val detail = state.tabCreateFailedDetail
        assertNotNull(detail)
        assertTrue(detail!!.contains("WebView constructor failed"))
        assertTrue(detail.contains("IllegalStateException"))
    }

    @Test
    fun `a working pop-up tab shows no failure dialog`() {
        val (state, host, parentId) = hostWithParentTab()
        assertTrue(createWindow(host, parentId, isUserGesture = true))
        assertFalse(state.tabCreateFailed)
        assertNull(state.tabCreateFailedDetail)
        assertEquals(3, state.tabs.size)
    }
}
