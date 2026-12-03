package com.dreamsofts.neodm.fulguris.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Message
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.pipeline.MainFrameNavigationHook
import com.dreamsofts.neodm.fulguris.view.HomePageInitializer
import com.dreamsofts.neodm.fulguris.view.IncognitoPageInitializer
import com.dreamsofts.neodm.fulguris.view.UrlInitializer
import com.dreamsofts.neodm.fulguris.view.WebPageChromeClient
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * Spec 025 crash-hardening, re-audit R2: the WebViewClient /
 * WebChromeClient callbacks other than intercept run behind the
 * fail-open guard ([failOpenCallback] + the per-callback catches).
 * Each test drives one guarded callback through the REAL client of
 * a real tab ([TabFailureFixture]) with a throwing delegate/fake —
 * a throwing load-complete callback, a throwing navigation hook, a
 * throwing per-site settings object, a throwing renderer detail, a
 * throwing JS-dialog host — and asserts the throw never escapes
 * and the callback's safe default holds (false / null / no-op /
 * deny, or the finish bookkeeping for onPageFinished).
 *
 * The guard is one wrapper per callback, so the seam tests below
 * pin the pattern, not every callback: onJsAlert's false default,
 * onPermissionRequest's deny and onShowFileChooser's null answer
 * are the per-callback safe defaults the wrapper cannot express,
 * so they are tested directly; the remaining callbacks share the
 * identical [failOpenCallback] call and are verified by read.
 */
@RunWith(RobolectricTestRunner::class)
class WebViewCallbackGuardTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    /**
     * A WebView whose load is fully complete: Robolectric's shadow
     * reports progress 0, so the real view always takes
     * [WebPageClient.onPageFinished]'s skip path. Overriding the
     * progress (and the title, which the shadow also leaves null)
     * drives the fully-loaded path the guard's finish bookkeeping
     * lives on.
     */
    private class FinishedView(context: Context) : WebView(context) {
        override fun getProgress(): Int = 100
        override fun getTitle(): String = "Example"
    }

    private fun mainFrameRequest(url: String): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = true
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = true
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    /**
     * A per-site settings object that throws on demand — the
     * throwing delegate for onPageStarted / onReceivedSslError.
     * Construction calls `darkMode("")` / `desktopMode("")`, so the
     * dark-mode throw is gated on a non-blank domain: the tab must
     * construct cleanly and only throw once a real navigation runs.
     */
    private class ThrowingDomainSettings(
        private val delegate: DomainSettings = TabFailureFixture.FakeDomainSettings(),
        private val throwOnDarkModeDomain: String? = null,
        private val throwOnIgnoreSslErrors: Boolean = false,
    ) : DomainSettings by delegate {
        override fun darkMode(domain: String): Boolean {
            if (domain == throwOnDarkModeDomain) throw IllegalStateException("boom")
            return delegate.darkMode(domain)
        }

        override fun ignoreSslErrors(domain: String): Boolean {
            if (throwOnIgnoreSslErrors) throw IllegalStateException("boom")
            return delegate.ignoreSslErrors(domain)
        }
    }

    private fun newTabWith(domainSettings: DomainSettings): WebPageTab = WebPageTab(
        fixture.app,
        UrlInitializer("https://example.com"),
        false,
        HomePageInitializer(),
        IncognitoPageInitializer(),
        fixture.host,
        TabFailureFixture.FakePrefs(),
        domainSettings,
        TabFailureFixture.AllowAllNetworkAdBlock(),
        FaviconModel(fixture.app),
        WebRtcPermissionsModel(),
        newTabTitle = "New tab",
    )

    private fun chromeClientFor(tab: WebPageTab, host: FulgurisHost): WebPageChromeClient =
        WebPageChromeClient(
            tab,
            host,
            TabFailureFixture.FakePrefs(),
            TabFailureFixture.FakeDomainSettings(),
            FaviconModel(fixture.app),
            WebRtcPermissionsModel(),
        )

    @Test
    fun `onPageFinished fully-loaded path runs the host finish on a clean load`() {
        val tab = fixture.newTab()
        var callbackRan = false
        tab.onLoadCompleteCallback = { callbackRan = true }
        tab.isLoading = true
        tab.webPageClient.onPageFinished(FinishedView(fixture.app), "https://example.com")
        assertTrue(callbackRan)
        assertFalse(tab.isLoading)
        assertEquals(listOf(tab), fixture.host.pageFinishedTabs)
    }

    @Test
    fun `onPageFinished with a throwing load-complete callback still runs host finish bookkeeping`() {
        val tab = fixture.newTab()
        tab.isLoading = true
        tab.onLoadCompleteCallback = { throw IllegalStateException("boom") }
        // Must not throw: without the guard this propagates and the
        // host never hears the finish (marker never cleared, tab
        // left "loading", no history/preview).
        tab.webPageClient.onPageFinished(FinishedView(fixture.app), "https://example.com")
        assertFalse(tab.isLoading)
        assertEquals(listOf(tab), fixture.host.pageFinishedTabs)
    }

    @Test
    fun `onPageStarted with throwing domain settings does not propagate`() {
        val tab = newTabWith(ThrowingDomainSettings(throwOnDarkModeDomain = "example.com"))
        val client = tab.webPageClient
        // Must not throw: the host's onPageStarted is never reached
        // (the start died inside the per-site settings), but the
        // process survives and the load carries on.
        client.onPageStarted(tab.webView!!, "https://example.com", null)
        assertTrue(fixture.host.pageStartedTabs.isEmpty())
    }

    @Test
    fun `shouldOverrideUrlLoading with a throwing navigation hook returns false`() {
        val tab = fixture.newTab()
        val client = tab.webPageClient
        client.mainFrameNavigationHook = object : MainFrameNavigationHook {
            override fun onMainFrameNavigation(url: String, isServerRedirect: Boolean) {
                throw IllegalStateException("boom")
            }
        }
        // False lets the WebView load the URL normally.
        assertFalse(client.shouldOverrideUrlLoading(tab.webView!!, mainFrameRequest("https://example.com")))
    }

    @Test
    fun `onReceivedSslError with throwing domain settings does not propagate`() {
        val tab = newTabWith(ThrowingDomainSettings(throwOnIgnoreSslErrors = true))
        val client = tab.webPageClient
        val handler = ReflectionHelpers.callConstructor(SslErrorHandler::class.java)
        // The (int, X509Certificate, String) constructor dereferences
        // the certificate, so the error is built from the string
        // SslCertificate instead — its fields are never read on this
        // path (the throw comes before the error is inspected).
        val cert = SslCertificate(
            "CN=bad.example",
            "CN=bad.example",
            Date(0),
            Date(System.currentTimeMillis() + 86_400_000),
        )
        val error = SslError(SslError.SSL_UNTRUSTED, cert, "https://bad.example/")
        // Must not throw. N1 residual fix (final re-audit
        // tabs-crash): the throw comes before the cancel-first
        // handler call, so the handler is now ANSWERED with
        // cancel() — the load dies instead of stalling on an
        // unanswered handler — and no dialog is shown.
        // BEFORE the fix this test asserted
        // wasCancelCalled() == false && wasProceedCalled() == false
        // ("the load carries on in its prior state"); that pinned
        // the buggy behaviour — a main-frame SSL error with no
        // handler answer stalls awaiting a decision. The fix
        // changes the behaviour, so the expectation changes with
        // it: cancel() called, proceed() not called. This is a
        // test-expectation correction for a behaviour fix, not a
        // weakening.
        client.onReceivedSslError(tab.webView!!, handler, error)
        assertTrue(shadowOf(handler).wasCancelCalled())
        assertFalse(shadowOf(handler).wasProceedCalled())
        assertTrue(fixture.host.sslErrorResults.isEmpty())
    }

    /**
     * A one-time-bypass set that throws from `remove` — the second
     * pre-cancel throw source in `onReceivedSslErrorUnsafe` (the
     * real set is an in-memory HashSet, so this can only be driven
     * by swapping the client's private field).
     */
    private class ThrowingBypassSet : MutableSet<String> by mutableSetOf() {
        override fun remove(element: String): Boolean =
            throw IllegalStateException("boom")
    }

    @Test
    fun `onReceivedSslError with a throwing one-time bypass set answers cancel`() {
        val tab = fixture.newTab()
        val client = tab.webPageClient
        ReflectionHelpers.setField(client, "sslBypassOnce", ThrowingBypassSet())
        val handler = ReflectionHelpers.callConstructor(SslErrorHandler::class.java)
        val cert = SslCertificate(
            "CN=bad.example",
            "CN=bad.example",
            Date(0),
            Date(System.currentTimeMillis() + 86_400_000),
        )
        val error = SslError(SslError.SSL_UNTRUSTED, cert, "https://bad.example/")
        // Must not throw, and the handler must be answered with
        // cancel() (N1 residual): the throw comes from
        // sslBypassOnce.remove, before the cancel-first call, so
        // without the fix the load would stall unanswered.
        client.onReceivedSslError(tab.webView!!, handler, error)
        assertTrue(shadowOf(handler).wasCancelCalled())
        assertFalse(shadowOf(handler).wasProceedCalled())
        assertTrue(fixture.host.sslErrorResults.isEmpty())
    }

    @Test
    fun `onPageStarted with a throwing step still re-arms the crash marker`() {
        val tab = newTabWith(ThrowingDomainSettings(throwOnDarkModeDomain = "example.com"))
        val client = tab.webPageClient
        // The start dies inside the per-site settings (darkMode
        // throws), so the full host.onPageStarted is never reached
        // — but the marker re-arm runs FIRST (N2 residual), before
        // any fallible work, so this load is still armed.
        client.onPageStarted(tab.webView!!, "https://example.com", null)
        assertEquals(listOf(tab), fixture.host.crashMarkerRearms)
        assertTrue(fixture.host.pageStartedTabs.isEmpty())
    }

    @Test
    fun `onRenderProcessGone with a throwing detail returns false`() {
        val tab = fixture.newTab()
        val client = tab.webPageClient
        val detail = object : RenderProcessGoneDetail() {
            override fun didCrash(): Boolean = throw IllegalStateException("boom")
            override fun rendererPriorityAtExit(): Int = 0
        }
        // False does not claim the dead renderer, so the WebView
        // destroys it (the same default as the no-live-view branch).
        assertFalse(client.onRenderProcessGone(tab.webView!!, detail))
        assertTrue(fixture.host.renderProcessGoneTabs.isEmpty())
    }

    @Test
    fun `onCreateWindow with a throwing external hook returns false`() {
        val tab = fixture.newTab()
        val chrome = chromeClientFor(tab, fixture.host)
        chrome.externalBrowsingContextHook = { throw IllegalStateException("boom") }
        assertFalse(chrome.onCreateWindow(tab.webView!!, false, true, Message.obtain()))
    }

    @Test
    fun `onJsAlert with a throwing host dialog returns false for the system default`() {
        val tab = fixture.newTab()
        val throwingHost = object : FulgurisHost by fixture.host {
            override fun showJsDialog(
                kind: String,
                url: String,
                message: String,
                defaultValue: String,
                onResult: (String?) -> Unit,
            ) {
                throw IllegalStateException("boom")
            }
        }
        val chrome = chromeClientFor(tab, throwingHost)
        // False lets the WebView show its own default dialog, which
        // answers the JsResult itself. True here would hang the
        // page's script on a result nobody answers.
        assertFalse(chrome.onJsAlert(tab.webView, "https://example.com", "hi", null))
    }

    @Test
    fun `onPermissionRequest with throwing resources denies the request`() {
        val tab = fixture.newTab()
        var denied = false
        val request = object : PermissionRequest() {
            override fun getOrigin(): Uri = Uri.parse("https://example.com")
            override fun getResources(): Array<String> = throw IllegalStateException("boom")
            override fun grant(resources: Array<String>) = Unit
            override fun deny() {
                denied = true
            }
        }
        val chrome = chromeClientFor(tab, fixture.host)
        chrome.onPermissionRequest(request)
        assertTrue(denied)
    }

    @Test
    fun `onGeolocationPermissionsShowPrompt with a throwing host denies without remembering`() {
        val tab = fixture.newTab()
        val throwingHost = object : FulgurisHost by fixture.host {
            override fun showGeolocationDialog(origin: String, onResult: (Boolean, Boolean) -> Unit) {
                throw IllegalStateException("boom")
            }
        }
        val chrome = chromeClientFor(tab, throwingHost)
        var invoked: Triple<String, Boolean, Boolean>? = null
        val callback = GeolocationPermissions.Callback { origin, allow, retain ->
            invoked = Triple(origin, allow, retain)
        }
        chrome.onGeolocationPermissionsShowPrompt("https://example.com", callback)
        assertEquals(Triple("https://example.com", false, false), invoked)
    }

    @Test
    fun `onShowFileChooser with a throwing host returns false and answers null`() {
        val tab = fixture.newTab()
        val throwingHost = object : FulgurisHost by fixture.host {
            override fun showFileChooser(
                filePathCallback: ValueCallback<Array<Uri>>,
                acceptTypes: Array<String>,
                multiple: Boolean,
            ) {
                throw IllegalStateException("boom")
            }
        }
        val chrome = chromeClientFor(tab, throwingHost)
        val params = object : WebChromeClient.FileChooserParams() {
            override fun createIntent(): Intent = Intent()
            override fun getAcceptTypes(): Array<String> = arrayOf("image/*")
            override fun getFilenameHint(): String = ""
            override fun getMode(): Int = WebChromeClient.FileChooserParams.MODE_OPEN
            override fun getTitle(): CharSequence = ""
            override fun isCaptureEnabled(): Boolean = false
        }
        var received: Array<Uri>? = arrayOf(Uri.EMPTY)
        val filePathCallback = ValueCallback<Array<Uri>> { received = it }
        assertFalse(chrome.onShowFileChooser(tab.webView!!, filePathCallback, params))
        assertNull(received)
    }
}
