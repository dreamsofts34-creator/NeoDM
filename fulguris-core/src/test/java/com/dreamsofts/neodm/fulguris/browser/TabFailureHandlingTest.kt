package com.dreamsofts.neodm.fulguris.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import com.dreamsofts.neodm.fulguris.view.FreezableBundleInitializer
import com.dreamsofts.neodm.fulguris.view.HomePageInitializer
import com.dreamsofts.neodm.fulguris.view.IncognitoPageInitializer
import com.dreamsofts.neodm.fulguris.view.LayerType
import com.dreamsofts.neodm.fulguris.view.NewTabPosition
import com.dreamsofts.neodm.fulguris.view.NoOpInitializer
import com.dreamsofts.neodm.fulguris.view.RenderingMode
import com.dreamsofts.neodm.fulguris.view.UrlInitializer
import com.dreamsofts.neodm.fulguris.view.WebPageHeader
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
import org.robolectric.RuntimeEnvironment

/**
 * Shared fixture for the tab-failure tests: a real [TabsManager] /
 * [WebPageTab] under Robolectric with a recording fake host (the
 * same shape as `FulgurisDownloadListenerTest`'s fake — the host
 * interface has no mocking library behind it). The fake host can be
 * armed to throw from [FakeHost.throwOnTabWebViewCreated], which
 * fires inside tab construction — the same failure class as a
 * broken system WebView throwing from its constructor.
 */
internal class TabFailureFixture {
    lateinit var app: Application
    lateinit var host: FakeHost
    lateinit var sessions: SessionsManager
    lateinit var manager: TabsManager

    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        // Robolectric 4.18 cannot see this library module's resources
        // under AGP 9.5, so the default favicon the tab header reuses
        // is supplied directly (same note as
        // FulgurisDownloadListenerTest).
        WebPageHeader.defaultFavicon =
            Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        host = FakeHost(app)
        sessions = SessionsManager(app)
        manager = TabsManager(
            app,
            HomePageInitializer(),
            IncognitoPageInitializer(),
            NoOpInitializer(),
            FakePrefs(),
            sessions,
            FakeDomainSettings(),
            AllowAllNetworkAdBlock(),
            FaviconModel(app),
            WebRtcPermissionsModel(),
        )
        manager.host = host
        // Seed a current session so the restore takes the
        // load-a-session-file branch (the blank-session branch reads
        // library string resources, which Robolectric cannot see).
        sessions.setCurrentSession("Default")
    }

    fun newTab(): WebPageTab = WebPageTab(
        app,
        UrlInitializer("https://example.com"),
        false,
        HomePageInitializer(),
        IncognitoPageInitializer(),
        host,
        FakePrefs(),
        FakeDomainSettings(),
        AllowAllNetworkAdBlock(),
        FaviconModel(app),
        WebRtcPermissionsModel(),
        newTabTitle = "New tab",
    )

    open class FakeHost(
        override val activityContext: Context,
    ) : FulgurisHost {
        /** When set, tab construction throws this (a broken WebView). */
        var throwOnTabWebViewCreated: Throwable? = null

        /** Details passed to the tab-creation failure dialog, in order. */
        val tabCreateFailedDetails = mutableListOf<String?>()
        val messages = mutableListOf<String>()
        val renderProcessGoneTabs = mutableListOf<WebPageTab>()
        /** Tabs the client's `onPageStarted` / `onPageFinished` reached, in order. */
        val pageStartedTabs = mutableListOf<WebPageTab>()
        val pageFinishedTabs = mutableListOf<WebPageTab>()
        /** Tabs the client's early `rearmCrashMarker` call reached, in order (N2 residual). */
        val crashMarkerRearms = mutableListOf<WebPageTab>()
        /** `createWebView` stage boundaries, in order (Lane A diagnostics). */
        val createStages = mutableListOf<Triple<Long, String, String>>()
        /** SSL-error dialog answers captured, in order (re-audit R7 D2). */
        val sslErrorResults = mutableListOf<(Boolean) -> Unit>()

        open override fun onTabCreateStage(tabId: Long, stage: String, urlHost: String) {
            createStages += Triple(tabId, stage, urlHost)
        }

        override fun onTabWebViewCreated(tab: WebPageTab) {
            throwOnTabWebViewCreated?.let { throw it }
        }

        override fun onTabCreateFailed(detail: String?) {
            tabCreateFailedDetails += detail
        }

        override fun onRenderProcessGone(tab: WebPageTab) {
            renderProcessGoneTabs += tab
        }

        override fun setTabView(view: View, wasTabAdded: Boolean, previousTabClosed: Boolean, goingBack: Boolean) = Unit
        override fun updateTabNumber(number: Int) = Unit
        override fun notifyTabViewAdded() = Unit
        override fun notifyTabViewRemoved(position: Int) = Unit
        override fun notifyTabViewChanged(position: Int) = Unit
        override fun notifyTabViewInitialized() = Unit
        override fun showNoTabs() = Unit
        override fun onMaxTabReached() = Unit
        override fun closeActivity(intent: Intent) = Unit
        override fun closeCurrentTabIfEmpty() = Unit
        override fun isIncognito(): Boolean = false
        override fun bindIncognitoProfile(view: View) = Unit
        override fun cookiesForTab(tab: WebPageTab, url: String): String? = "session=abc"
        override fun onTabChanged(tab: WebPageTab) = Unit
        override fun onPageStarted(tab: WebPageTab) { pageStartedTabs += tab }
        override fun rearmCrashMarker(tab: WebPageTab) { crashMarkerRearms += tab }
        override fun onPageFinished(tab: WebPageTab) { pageFinishedTabs += tab }
        override fun onTabChangedUrl(tab: WebPageTab) = Unit
        override fun onTabChangedTitle(tab: WebPageTab) = Unit
        override fun onTabChangedIcon(tab: WebPageTab) = Unit
        override fun onProgressChanged(tab: WebPageTab, progress: Int) = Unit
        override fun updateSslState(sslState: SslState) = Unit
        override fun updateHistory(tab: WebPageTab, title: String?, url: String) = Unit
        override fun onSingleTapUp(tab: WebPageTab) = Unit
        override fun onPageError(tab: WebPageTab, url: String, errorCode: Int, description: String?) = Unit
        override fun onBlobDownloadProgress(percent: Int, phase: String) = Unit
        override fun onBlobDownloadFailed() = Unit
        override fun onSpecialUrl(url: String): Boolean = false
        override fun onPageResource(request: WebResourceRequest, pageUrl: String): WebResourceResponse? = null
        override fun showMessage(message: String) { messages += message }
        override fun showBlockedLocalFileDialog(onPositiveClick: () -> Unit, onNegativeClick: (() -> Unit)?) = Unit
        override fun showHttpAuthDialog(host: String, realm: String, onResult: (String?, String?) -> Unit) = Unit
        override fun showSslErrorDialog(domain: String, code: String, message: String, url: String, onResult: (Boolean) -> Unit) { sslErrorResults += onResult }
        override fun showJsDialog(kind: String, url: String, message: String, defaultValue: String, onResult: (String?) -> Unit) = Unit
        override fun showFormResubmissionDialog(onResend: () -> Unit, onCancel: () -> Unit) = Unit
        override fun showGeolocationDialog(origin: String, onResult: (Boolean, Boolean) -> Unit) = Unit
        override fun requestAndroidPermissions(permissions: Array<String>, onResult: (Boolean) -> Unit) { onResult(true) }
        override fun onWebRtcPermissionRequest(origin: String, resources: Array<String>, onDecision: (Boolean) -> Unit) = Unit
        override fun showAppLaunchDialog(options: List<AppLaunchOption>, onResult: (AppLaunchOption?, Boolean) -> Unit) = Unit
        override fun showLongPressMenu(linkUrl: String?, imageUrl: String?, linkText: String?) = Unit
        override fun onFindResult(activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean) = Unit
        override fun openFileChooser(uploadMsg: ValueCallback<Uri>) = Unit
        override fun showFileChooser(filePathCallback: ValueCallback<Array<Uri>>, acceptTypes: Array<String>, multiple: Boolean) = Unit
        override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback, requestedOrientation: Int) = Unit
        override fun onHideCustomView() = Unit
        override fun onCreateWindow(
            tab: WebPageTab, resultMsg: Message, isUserGesture: Boolean,
            popupUrl: String?, disableNewWindow: Boolean,
        ): Boolean = false
        override fun onCloseWindow(tab: WebPageTab) = Unit
        override fun onDownloadRequested(request: BrowserDownloadRequest) = Unit
        override fun onBlobDownloadSaved(filename: String, uri: Uri) = Unit
        override fun showBlobDownloadConfirm(filename: String, fileType: String, size: String, onConfirm: (Boolean) -> Unit) = Unit
    }

    class FakePrefs : FulgurisCorePreferences {
        override val homepage: String = "fulguris://home"
        override val userAgent: String = "TestAgent/1.0"
        override val desktopUserAgent: String = "TestDesktopAgent/1.0"
        override val textEncoding: String = "UTF-8"
        override val newTabPosition: NewTabPosition = NewTabPosition.AFTER_CURRENT_TAB
        override val maxTabCount: Int = 10000
        override val restoreTabsOnStartup: Boolean = true
        override val popupsEnabled: Boolean = true
        override val loadImages: Boolean = true
        override val forceZoom: Boolean = false
        override val browserTextSize: Int = 0
        override val textReflowEnabled: Boolean = false
        override val doNotTrackEnabled: Boolean = false
        override val saveDataEnabled: Boolean = false
        override val gpcEnabled: Boolean = false
        override val safeBrowsingEnabled: Boolean = true
        override val removeIdentifyingHeadersEnabled: Boolean = false
        override val webRtcEnabled: Boolean = true
        override val savePasswordsEnabled: Boolean = false
        override val renderingMode: RenderingMode = RenderingMode.NORMAL
        override val layerType: LayerType = LayerType.Hardware
        override val overviewModeEnabled: Boolean = true
        override val adBlockEnabled: Boolean = false
        override val elementHide: Boolean = false
        override val isLog: Boolean = false
        override val scrollbarSize: Int = 4
        override val scrollbarFading: Boolean = true
        override val scrollbarFadeDuration: Int = 250
        override val scrollbarDelayBeforeFade: Int = 1000
        override val toolbarsBottom: Boolean = false
        override val desktopWidth: Int = 100
        override val pullToRefresh: Boolean = true
        override val appDarkTheme: Boolean = false
    }

    class FakeDomainSettings : DomainSettings {
        override fun desktopMode(domain: String): Boolean = false
        override fun darkMode(domain: String): Boolean = false
        override fun javaScriptEnabled(domain: String): Boolean = true
        override fun thirdPartyCookiesEnabled(domain: String): Boolean = true
        override fun domStorageEnabled(domain: String): Boolean = true
        override fun locationEnabled(domain: String): Boolean = false
        override fun launchApp(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun sslError(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun ignoreSslErrors(domain: String): Boolean = false
        override fun httpsEverywhere(domain: String): Boolean = false
        override fun blockWebRTCLeak(domain: String): Boolean = false
        override fun allowOpenExternalApp(domain: String): Boolean = true
        override fun askOpenTab(domain: String): Boolean = false
        override fun textZoom(domain: String): Int = 100
        override fun blockImages(domain: String): Boolean = false
        override fun userAgentMode(domain: String): Int = 0
        override fun adBlockEnabled(domain: String): Boolean = true
        override fun blockWebsite(domain: String): Boolean = false
        override fun setDomainOverride(
            domain: String,
            desktopMode: Boolean?,
            darkMode: Boolean?,
            javaScriptEnabled: Boolean?,
            thirdPartyCookiesEnabled: Boolean?,
            domStorageEnabled: Boolean?,
            locationEnabled: Boolean?,
            launchApp: NoYesAsk?,
            sslError: NoYesAsk?,
            blockImages: Boolean?,
            useragent: Int?,
        ) = Unit
    }

    class AllowAllNetworkAdBlock : NetworkAdBlock {
        override fun isBlockAd(pageUrl: String): Boolean = true
        override fun getResourceTypeHint(url: String): ResourceTypeHint = ResourceTypeHint.fromUrl(url)
        override fun getNetworkResponse(
            request: WebResourceRequest,
            pageUrl: String,
            isMainFrame: Boolean,
            isSubdocument: Boolean,
            xhrConsumed: Boolean,
            resourceTypeHint: ResourceTypeHint?,
        ): NetworkDecision = NetworkDecision(blocked = false, response = null, rule = null)

        override fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? = null
        override fun cacheCosmeticFiltersInfo(pageUrl: String) = Unit
    }
}

/**
 * Spec 025 H (§12) + 2026-12-03 gap audit A6/A7: the tab-creation
 * failure dialog must fire on the restore path (not a toast), with
 * the exception detail in it.
 */
@RunWith(RobolectricTestRunner::class)
class TabCreateFailureTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    @Test
    fun `failure detail is message plus exception class`() {
        assertEquals(
            "WebView constructor failed (IllegalStateException)",
            formatTabCreateFailureDetail(IllegalStateException("WebView constructor failed")),
        )
    }

    @Test
    fun `failure detail falls back to the class when the message is blank`() {
        assertEquals(
            "IllegalStateException",
            formatTabCreateFailureDetail(IllegalStateException("   ")),
        )
    }

    @Test
    fun `restore reports tab-creation failure to the host dialog with detail`() {
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        val tabs = fixture.manager.initializeTabs()
        assertTrue(tabs.isEmpty())
        // Both the restored tab and the home-tab fallback throw —
        // each reports to the dialog (the dialog itself is
        // idempotent in state: it shows once).
        assertTrue(fixture.host.tabCreateFailedDetails.isNotEmpty())
        fixture.host.tabCreateFailedDetails.forEach { detail ->
            assertTrue(detail!!.contains("WebView constructor failed"))
            assertTrue(detail.contains("IllegalStateException"))
        }
    }

    @Test
    fun `restore succeeds without the failure dialog when construction works`() {
        val tabs = fixture.manager.initializeTabs()
        assertEquals(1, tabs.size)
        assertTrue(fixture.host.tabCreateFailedDetails.isEmpty())
    }
}

/**
 * Bug A-1 (phone verdict #3, 2026-12-04): a tab whose WebView
 * creation throws must not kill the process — the constructor
 * contains the failure (records it, leaves webView null) and the
 * 1DM §12 dialog surfaces it on the switch, exactly like a failed
 * thaw. The failure is injected through the host's
 * [FakeHost.throwOnTabWebViewCreated] hook, which fires inside
 * tab construction — the same failure class as a broken system
 * WebView throwing from its constructor.
 */
@RunWith(RobolectricTestRunner::class)
class TabCreationFailureGuardTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    @Test
    fun `a construction failure does not escape the WebPageTab constructor`() {
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        val tab = fixture.newTab()
        // No throw: the tab exists with no WebView and the failure
        // recorded for the dialog's detail.
        assertNull(tab.webView)
        val detail = tab.takeThawFailureDetail()
        assertNotNull(detail)
        assertTrue(detail!!.contains("WebView constructor failed"))
        assertTrue(detail.contains("IllegalStateException"))
    }

    @Test
    fun `a construction failure surfaces the dialog on the tab switch`() {
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        val tab = fixture.manager.newTab(
            UrlInitializer("https://example.com"),
            NewTabPosition.END_OF_TAB_LIST,
        )
        assertNull(tab.webView)
        // The openTab switch — the exact call the host makes after
        // creating a tab. The null view reports the dialog instead
        // of the old `webView!!` NPE / process death.
        fixture.manager.tabChanged(0, false, false)
        assertEquals(1, fixture.host.tabCreateFailedDetails.size)
        val detail = fixture.host.tabCreateFailedDetails.single()!!
        assertTrue(detail.contains("WebView constructor failed"))
        assertTrue(detail.contains("IllegalStateException"))
    }

    @Test
    fun `a construction failure is dropped by the restore loop with the dialog`() {
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        val tabs = fixture.manager.initializeTabs()
        // The failed restore tab is dropped (not listed) and the
        // home-tab fallback fails the same way — the restore
        // contract is unchanged: empty list, dialog reported.
        assertTrue(tabs.isEmpty())
        assertTrue(fixture.host.tabCreateFailedDetails.isNotEmpty())
        fixture.host.tabCreateFailedDetails.forEach { detail ->
            assertTrue(detail!!.contains("WebView constructor failed"))
            assertTrue(detail.contains("IllegalStateException"))
        }
    }
}

/**
 * Spec 025 H (§13) + 2026-12-03 gap audit A1: the crash card's
 * "Close browser" action deletes the saved tabs — the session file
 * is gone at once, and a later save cannot resurrect it.
 */
@RunWith(RobolectricTestRunner::class)
class DeleteSavedTabsTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    @Test
    fun `deleteSavedTabs deletes the session file and blocks later saves`() {
        val name = fixture.sessions.fileNameFromSessionName("Default")
        FileUtils.writeBundleToStorage(fixture.app, Bundle(fixture.app.classLoader), name)
        assertTrue(
            "planted session file must read back",
            FileUtils.readBundleFromStorage(fixture.app, name) != null,
        )
        fixture.manager.deleteSavedTabs()
        assertTrue(fixture.manager.discardSavedTabs)
        assertNull(FileUtils.readBundleFromStorage(fixture.app, name))
        // A save after the delete must not rewrite the file — the
        // async session write is guarded too, so poll past the
        // window in which an unguarded write would have landed.
        fixture.manager.isInitialized = true
        fixture.manager.saveState()
        val deadline = System.currentTimeMillis() + 2000
        var found: Bundle? = null
        while (System.currentTimeMillis() < deadline) {
            found = FileUtils.readBundleFromStorage(fixture.app, name)
            if (found != null) break
            Thread.sleep(100)
        }
        assertNull("session file must not reappear after deleteSavedTabs", found)
    }
}

/**
 * Spec 025 H (§13) + 2026-12-03 gap audit B3: 1DM's
 * `onRenderProcessGone` returns false when the tab has no live
 * EWebView (a null view, or a tab whose WebView is already gone) —
 * there is nothing to refreeze. A live view still returns true.
 */
@RunWith(RobolectricTestRunner::class)
class WebPageTabRenderProcessGoneTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    private class FakeDetail(private val crashed: Boolean) : RenderProcessGoneDetail() {
        override fun didCrash(): Boolean = crashed
        override fun rendererPriorityAtExit(): Int = 0
    }

    @Test
    fun `null view returns false`() {
        val tab = fixture.newTab()
        assertFalse(tab.onRenderProcessGone(null, FakeDetail(crashed = true)))
    }

    @Test
    fun `destroyed tab returns false for its stale view`() {
        val tab = fixture.newTab()
        val staleView = tab.webView
        tab.destroy()
        assertNull(tab.webView)
        assertFalse(tab.onRenderProcessGone(staleView, FakeDetail(crashed = true)))
        assertTrue(fixture.host.renderProcessGoneTabs.isEmpty())
    }

    @Test
    fun `live tab returns true and notifies the host`() {
        val tab = fixture.newTab()
        assertTrue(tab.onRenderProcessGone(tab.webView, FakeDetail(crashed = true)))
        assertEquals(listOf(tab), fixture.host.renderProcessGoneTabs)
    }
}

/**
 * Phone-failure audit (spec 025, 2026-12-03): the thaw and the
 * search submit must fail open, never kill the process.
 *
 * - A frozen tab whose WebView build throws (a broken system
 *   WebView) must contain the failure in the foreground setter and
 *   report the 1DM §12 dialog from the restore switch — the old
 *   code let the throw propagate out of `tabChanged` (and the old
 *   `webView!!` in `onTabChanged` NPE'd when the thaw left no
 *   WebView), so the app crashed on open with no tab ever opening.
 * - A search `loadUrl` whose per-site settings throw (a WebSettings
 *   / profile-header call the device's WebView rejects) must still
 *   return normally and still load the URL — the old unguarded
 *   call killed the app the moment the owner searched, before
 *   onPageStarted could re-arm the crash marker.
 */
@RunWith(RobolectricTestRunner::class)
class PhoneFailureThawAndLoadTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    /** Per-site settings that throw only for the search domain. */
    private class ThrowingSearchDomainSettings : DomainSettings by TabFailureFixture.FakeDomainSettings() {
        override fun javaScriptEnabled(domain: String): Boolean =
            if (domain == "www.google.com") throw IllegalStateException("settings boom")
            else true
    }

    private fun frozenTab(): WebPageTab {
        val model = TabModel(
            "https://www.google.com/search?q=test",
            "test",
            false,
            false,
            Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888),
            "",
            false,
            Bundle(),
        )
        return fixture.manager.newTab(FreezableBundleInitializer(model), false)
    }

    @Test
    fun `a thaw that throws does not kill the restore switch`() {
        val tab = frozenTab()
        assertNull(tab.webView)
        assertTrue(tab.isFrozen)
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        // The restore switch — the exact call setupTabs makes.
        fixture.manager.tabChanged(0, false, false)
        // No throw, no NPE from the old `webView!!`: the dialog was
        // reported with the thaw's own detail, and the tab stays
        // frozen so a later foreground retries the build.
        assertEquals(1, fixture.host.tabCreateFailedDetails.size)
        val detail = fixture.host.tabCreateFailedDetails.single()!!
        assertTrue(detail.contains("WebView constructor failed"))
        assertTrue(detail.contains("IllegalStateException"))
        assertNull(tab.webView)
        assertTrue(tab.isFrozen)
    }

    @Test
    fun `a thaw that throws is retryable on the next foreground`() {
        val tab = frozenTab()
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        tab.isForeground = true
        assertNull(tab.webView)
        assertTrue(tab.isFrozen)
        // The host hook heals: the retry builds the WebView.
        fixture.host.throwOnTabWebViewCreated = null
        tab.isForeground = true
        assertTrue(tab.webView != null)
        assertFalse(tab.isFrozen)
    }

    @Test
    fun `a search loadUrl with throwing per-site settings still loads`() {
        val tab = WebPageTab(
            fixture.app,
            UrlInitializer("https://example.com"),
            false,
            HomePageInitializer(),
            IncognitoPageInitializer(),
            fixture.host,
            TabFailureFixture.FakePrefs(),
            ThrowingSearchDomainSettings(),
            TabFailureFixture.AllowAllNetworkAdBlock(),
            FaviconModel(fixture.app),
            WebRtcPermissionsModel(),
            newTabTitle = "New tab",
        )
        // Must not throw — the settings failure is logged and the
        // load still goes out with the current settings.
        tab.loadUrl("https://www.google.com/search?q=test")
        assertEquals("https://www.google.com/search?q=test", tab.url)
    }

    @Test
    fun `a reload with throwing per-site settings does not kill the tab (A-3)`() {
        // Bug A-1/A-3: reload() re-applied settings with no
        // runCatching — the throwing domain settings escaped and
        // killed the process on reload / pull-to-refresh. The
        // applier guard now contains it: the reload still goes
        // out with the current settings.
        val tab = WebPageTab(
            fixture.app,
            UrlInitializer("https://example.com"),
            false,
            HomePageInitializer(),
            IncognitoPageInitializer(),
            fixture.host,
            TabFailureFixture.FakePrefs(),
            ThrowingSearchDomainSettings(),
            TabFailureFixture.AllowAllNetworkAdBlock(),
            FaviconModel(fixture.app),
            WebRtcPermissionsModel(),
            newTabTitle = "New tab",
        )
        tab.loadUrl("https://www.google.com/search?q=test")
        tab.reload()
        assertEquals("https://www.google.com/search?q=test", tab.url)
    }
}

/**
 * E2E run 2 (F08): a tab whose WebView was destroyed must not
 * silently drop a navigation. The run proved the Compose disposal
 * layer destroyed the NEW tab's live view on a tab switch, so the
 * submit-time `loadUrl` hit a dead view (and `getUrl` in
 * `syncTabsToState` read the same dead view) — no page load, no
 * download hand-off, no editor. The fix rebuilds the view before
 * the load and never reads a URL off a destroyed view; a rebuild
 * that fails surfaces the failure instead of a quiet no-op.
 */
@RunWith(RobolectricTestRunner::class)
class DestroyedWebViewTabTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    @Test
    fun `loadUrl on a destroyed WebView rebuilds and loads`() {
        val tab = fixture.newTab()
        val destroyed = tab.webView!!
        destroyed.destroy()
        // Must not throw, must rebuild the view, and the navigation
        // must reach the new view (the URL is the tab's target).
        tab.loadUrl("https://example.com/page")
        val rebuilt = tab.webView
        assertNotNull("the view must be rebuilt, not left destroyed", rebuilt)
        assertTrue("the rebuilt view must be a new view", rebuilt !== destroyed)
        assertEquals("https://example.com/page", tab.url)
    }

    @Test
    fun `url getter on a destroyed WebView returns the target without touching it`() {
        val tab = fixture.newTab()
        tab.loadUrl("https://example.com")
        tab.webView!!.destroy()
        assertEquals("https://example.com", tab.url)
    }

    @Test
    fun `url getter on a tab with no WebView returns the target`() {
        val tab = fixture.newTab()
        tab.loadUrl("https://example.com")
        tab.destroy()
        assertNull(tab.webView)
        assertEquals("https://example.com", tab.url)
    }

    @Test
    fun `loadUrl surfaces the failure when the rebuild fails`() {
        val tab = fixture.newTab()
        tab.webView!!.destroy()
        fixture.host.throwOnTabWebViewCreated =
            IllegalStateException("WebView constructor failed")
        tab.loadUrl("https://example.com/page")
        assertTrue(
            "the user must be told the tab could not be restored",
            fixture.host.messages.any { it.contains("could not be restored") },
        )
    }
}
