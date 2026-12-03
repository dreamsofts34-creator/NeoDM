package com.dreamsofts.neodm.neo

import android.content.Context
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Looper
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.view.WebPageClient
import com.neodm.ui.model.NeoState
import java.util.Date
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
import org.robolectric.util.ReflectionHelpers

/**
 * Spec 025 H (§14) + 2026-12-03 gap audit D2/D3: the per-URL SSL
 * state, driven through the real tab's [WebPageClient] under
 * Robolectric.
 *
 * - D2: a one-time bypass is spent on a successful load — a reload
 *   that succeeds without the error re-firing removes the entry, so
 *   a later genuine cert failure asks again instead of
 *   auto-proceeding.
 * - D3: `sslErrorUrls` is cleaned up when the URL's SSL state
 *   resolves (a fixed cert drops the entry and restores Valid) and
 *   when the tab is destroyed (the per-URL state dies with it).
 *
 * The load is committed with a [FinishedView]: Robolectric's shadow
 * reports progress 0, so the real view always takes
 * `onPageFinished`'s skip path and the settle never runs. The
 * handler is built with [ReflectionHelpers] — `SslErrorHandler`'s
 * constructor is package-private — and observed through its
 * shadow (`wasCancelCalled` / `wasProceedCalled`).
 */
@RunWith(RobolectricTestRunner::class)
class SslBypassSettleTest {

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

    /**
     * A WebView whose load is fully complete: Robolectric's shadow
     * reports progress 0 and a null title, so the real view always
     * takes `onPageFinished`'s skip path. Overriding both drives
     * the fully-loaded path the settle lives on.
     */
    private class FinishedView(context: Context) : WebView(context) {
        override fun getProgress(): Int = 100
        override fun getTitle(): String = "Example"
    }

    private val badUrl = "https://bad.example/"

    private fun sslError(url: String): SslError {
        // The (int, X509Certificate, String) constructor dereferences
        // the certificate, so the error is built from the string
        // SslCertificate instead.
        val cert = SslCertificate(
            "CN=bad.example",
            "CN=bad.example",
            Date(0),
            Date(System.currentTimeMillis() + 86_400_000),
        )
        return SslError(SslError.SSL_UNTRUSTED, cert, url)
    }

    private fun newHandler(): SslErrorHandler =
        ReflectionHelpers.callConstructor(SslErrorHandler::class.java)

    /** Fires an SSL error into the tab's client; returns its handler. */
    private fun fireSslError(host: FulgurisBrowserHost, tabId: Int, url: String): SslErrorHandler {
        val view = host.engineWebView(tabId)!!
        val client = view.webViewClient as WebPageClient
        val handler = newHandler()
        client.onReceivedSslError(view, handler, sslError(url))
        return handler
    }

    private fun clientOf(host: FulgurisBrowserHost, tabId: Int): WebPageClient =
        host.engineWebView(tabId)!!.webViewClient as WebPageClient

    /** Commits a clean finish for [url] into the tab's client. */
    private fun commitCleanFinish(host: FulgurisBrowserHost, tabId: Int, url: String) {
        val client = clientOf(host, tabId)
        val view = FinishedView(context)
        client.onPageStarted(view, url, null)
        client.onPageFinished(view, url)
    }

    @Test
    fun `one-time bypass is spent on a successful load`() {
        val (state, host, parentId) = hostWithParentTab()
        // First failure: cancel-first, then the interstitial.
        val handler1 = fireSslError(host, parentId, badUrl)
        assertTrue(shadowOf(handler1).wasCancelCalled())
        assertFalse(shadowOf(handler1).wasProceedCalled())
        assertNotNull(state.sslErrorRequest)
        // Proceed: the bypass is armed and the load is retried.
        state.answerSslError(true)
        assertNull(state.sslErrorRequest)
        // The retried load succeeds without the error re-firing:
        // the finish spends the bypass.
        commitCleanFinish(host, parentId, badUrl)
        // A later genuine failure asks again instead of
        // auto-proceeding on the spent bypass.
        val handler2 = fireSslError(host, parentId, badUrl)
        assertTrue(shadowOf(handler2).wasCancelCalled())
        assertFalse(shadowOf(handler2).wasProceedCalled())
        assertNotNull(state.sslErrorRequest)
    }

    @Test
    fun `a fixed certificate drops the error entry and restores Valid`() {
        val (_, host, parentId) = hostWithParentTab()
        val handler = fireSslError(host, parentId, badUrl)
        assertTrue(shadowOf(handler).wasCancelCalled())
        val client = clientOf(host, parentId)
        assertEquals(SslState.Invalid, client.sslState)
        // The load now succeeds without an error: the stale entry
        // is dropped and the state is recomputed to Valid.
        commitCleanFinish(host, parentId, badUrl)
        assertEquals(SslState.Valid, client.sslState)
        // A fresh navigation for the same URL starts Valid — the
        // entry is gone, not just masked.
        client.onPageStarted(FinishedView(context), badUrl, null)
        assertEquals(SslState.Valid, client.sslState)
    }

    @Test
    fun `tab destroy clears the ssl error state`() {
        val (_, host, parentId) = hostWithParentTab()
        val handler = fireSslError(host, parentId, badUrl)
        assertTrue(shadowOf(handler).wasCancelCalled())
        val client = clientOf(host, parentId)
        assertEquals(SslState.Invalid, client.sslState)
        // Destroy the tab: its per-URL SSL state dies with it, so
        // a rebuilt tab never inherits a stale Invalid.
        host.currentTab()!!.destroy()
        client.onPageStarted(FinishedView(context), badUrl, null)
        assertEquals(SslState.Valid, client.sslState)
    }
}
