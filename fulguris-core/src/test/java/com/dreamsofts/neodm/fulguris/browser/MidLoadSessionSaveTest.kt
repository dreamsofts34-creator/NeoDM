package com.dreamsofts.neodm.fulguris.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.WebView
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.view.FreezableBundleInitializer
import com.dreamsofts.neodm.fulguris.view.HomePageInitializer
import com.dreamsofts.neodm.fulguris.view.IncognitoPageInitializer
import com.dreamsofts.neodm.fulguris.view.UrlInitializer
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Sim run 1 (S08): a tab killed mid-load must restore to the
 * navigation's target URL. The S08 kill landed ~3 s after Enter
 * (load-started, page-started, no page-finished) and the restored
 * tab came back blank ("New tab", url=home): the `WebView`
 * state bundle `saveState` captures mid-load holds the
 * uncommitted pending entry, and `restoreState` "succeeds" on it,
 * so the `TabModel.url` fallback never fires.
 *
 * These tests drive the real tab + client under Robolectric (the
 * [TabFailureFixture] shape): a page commits via `onPageFinished`,
 * the next navigation starts via `onPageStarted` (the path a
 * navigation that skipped `loadUrl` takes), and the saved model is
 * asserted — target URL with NO WebView bundle while the load is
 * in flight, committed page WITH its bundle once it finishes.
 */
@RunWith(RobolectricTestRunner::class)
class MidLoadSessionSaveTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    /** Same shape as `WebViewCallbackGuardTest.FinishedView`: the
     * shadow reports progress 0, so a plain view always takes the
     * `onPageFinished` skip path. */
    private class FinishedView(context: Context) : WebView(context) {
        override fun getProgress(): Int = 100
        override fun getTitle(): String = "Example"
    }

    private fun newTabWith(url: String): WebPageTab = WebPageTab(
        fixture.app,
        UrlInitializer(url),
        false,
        HomePageInitializer(),
        IncognitoPageInitializer(),
        fixture.host,
        TabFailureFixture.FakePrefs(),
        TabFailureFixture.FakeDomainSettings(),
        TabFailureFixture.AllowAllNetworkAdBlock(),
        FaviconModel(fixture.app),
        WebRtcPermissionsModel(),
        newTabTitle = "New tab",
    )

    private fun newRestoredTabWith(url: String): WebPageTab = WebPageTab(
        fixture.app,
        FreezableBundleInitializer(
            TabModel(url, "Example", false, false, defaultFavicon(), "", false, Bundle()),
        ),
        false,
        HomePageInitializer(),
        IncognitoPageInitializer(),
        fixture.host,
        TabFailureFixture.FakePrefs(),
        TabFailureFixture.FakeDomainSettings(),
        TabFailureFixture.AllowAllNetworkAdBlock(),
        FaviconModel(fixture.app),
        WebRtcPermissionsModel(),
        newTabTitle = "New tab",
    )

    private fun defaultFavicon(): Bitmap =
        Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)

    // ---- Sim run 2 (S01–S05/S14/S15): the restore-only hand-off signal ----

    @Test
    fun `restored tab arms the hand-off suppression at construction`() {
        // The S15 case: a tab rebuilt from a saved session (its
        // model URL is the file URL) starts with the restore reload
        // pending — the host suppresses that reload's hand-off.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        val tab = newRestoredTabWith(pdf)
        assertTrue(tab.restoredReloadPending)
        assertEquals(pdf, tab.restoredUrl)
    }

    @Test
    fun `fresh tab never arms the hand-off suppression`() {
        // The S01 case: a tab opened fresh (omnibox / link) has no
        // restore behind it — a typed file URL must offer the
        // editor, even though the listener arrives with
        // referer == url.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        val tab = newTabWith(pdf)
        assertFalse(tab.restoredReloadPending)
        assertNull(tab.restoredUrl)
    }

    @Test
    fun `user navigation through loadUrl disarms the suppression`() {
        // The first explicit navigation on a restored tab (omnibox
        // submit, bookmark, reload) ends the restore reload: a
        // later hand-off for this tab is a fresh navigation.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        val tab = newRestoredTabWith(pdf)
        assertTrue(tab.restoredReloadPending)
        tab.loadUrl("https://example.com")
        assertFalse(tab.restoredReloadPending)
    }

    @Test
    fun `page start to a different url disarms the suppression`() {
        // A navigation that skips `loadUrl` (link click, history,
        // redirect) to a URL other than the restored one is still
        // a user navigation — the restore reload is over.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        val tab = newRestoredTabWith(pdf)
        tab.isForeground = true // Thaw: the frozen tab has no WebView yet.
        assertTrue(tab.restoredReloadPending)
        tab.webPageClient.onPageStarted(tab.webView!!, "https://example.com", null)
        assertFalse(tab.restoredReloadPending)
    }

    @Test
    fun `page start at the restored url keeps the suppression armed`() {
        // The restore reload itself: its page start carries the
        // restored URL, so the flag must survive it — the listener
        // that fires for that load is still suppressed.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        val tab = newRestoredTabWith(pdf)
        tab.isForeground = true // Thaw: the frozen tab has no WebView yet.
        assertTrue(tab.restoredReloadPending)
        tab.webPageClient.onPageStarted(tab.webView!!, pdf, null)
        assertTrue(tab.restoredReloadPending)
    }

    @Test
    fun `mid-load save persists the target URL with no WebView bundle (sim run 1 S08)`() {
        val w3schools = "https://www.w3schools.com/html/html5_video.asp"
        val github = "https://github.com"
        val tab = newTabWith(w3schools)
        // The w3schools page commits first (Interruption 1's page).
        tab.webPageClient.onPageFinished(FinishedView(fixture.app), w3schools)
        assertEquals(w3schools, tab.committedUrl)
        assertFalse(tab.isLoading)
        // The github.com navigation starts (Interruption 2) — via
        // the client, the way a navigation that skipped `loadUrl`
        // arrives. No page-finished follows: the kill lands here.
        tab.webPageClient.onPageStarted(tab.webView!!, github, null)
        assertTrue(tab.isLoading)
        assertEquals(github, tab.targetUrl.toString())
        // The saved model must carry the target URL with NO WebView
        // bundle, so the restore re-loads github.com instead of
        // restoring the uncommitted pending entry (blank tab).
        val model = tab.getModel()
        assertEquals(github, model.url)
        assertNull(model.webView)
        // The persisted bundle round-trips the same way, and the
        // restore initializer replays the target URL.
        val restored = TabModelFromBundle(tab.saveState(), defaultFavicon())
        assertEquals(github, restored.url)
        assertNull(restored.webView)
        assertEquals(github, FreezableBundleInitializer(restored).url())
    }

    @Test
    fun `finished load saves the committed page with its WebView bundle`() {
        val w3schools = "https://www.w3schools.com/html/html5_video.asp"
        val tab = newTabWith(w3schools)
        tab.webPageClient.onPageFinished(FinishedView(fixture.app), w3schools)
        assertFalse(tab.isLoading)
        val model = tab.getModel()
        assertEquals(w3schools, model.url)
        assertNotNull(model.webView)
    }

    @Test
    fun `reload in flight keeps the committed state`() {
        val w3schools = "https://www.w3schools.com/html/html5_video.asp"
        val tab = newTabWith(w3schools)
        tab.webPageClient.onPageFinished(FinishedView(fixture.app), w3schools)
        // A reload re-fires onPageStarted for the same URL: the
        // target is the committed page, so the bundle stays.
        tab.webPageClient.onPageStarted(tab.webView!!, w3schools, null)
        assertTrue(tab.isLoading)
        val model = tab.getModel()
        assertEquals(w3schools, model.url)
        assertNotNull(model.webView)
    }

    @Test
    fun `kill during the first load persists the first target`() {
        val github = "https://github.com"
        val tab = newTabWith(github)
        // A fresh tab has committed nothing yet.
        assertEquals("", tab.committedUrl)
        tab.webPageClient.onPageStarted(tab.webView!!, github, null)
        val model = tab.getModel()
        assertEquals(github, model.url)
        assertNull(model.webView)
    }

    @Test
    fun `frozen tab with a bundle starts committed to its model URL`() {
        val w3schools = "https://www.w3schools.com/html/html5_video.asp"
        val frozen = TabModel(
            w3schools, "Example", false, false,
            defaultFavicon(), "", false, Bundle(),
        )
        val tab = WebPageTab(
            fixture.app,
            FreezableBundleInitializer(frozen),
            false,
            HomePageInitializer(),
            IncognitoPageInitializer(),
            fixture.host,
            TabFailureFixture.FakePrefs(),
            TabFailureFixture.FakeDomainSettings(),
            TabFailureFixture.AllowAllNetworkAdBlock(),
            FaviconModel(fixture.app),
            WebRtcPermissionsModel(),
            newTabTitle = "New tab",
        )
        assertEquals(w3schools, tab.committedUrl)
        assertFalse(tab.isLoading)
        val model = tab.getModel()
        assertEquals(w3schools, model.url)
        assertNotNull(model.webView)
    }
}
