package com.dreamsofts.neodm.fulguris.download

import android.app.Application
import android.graphics.Bitmap
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import org.robolectric.RuntimeEnvironment
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.view.HomePageInitializer
import com.dreamsofts.neodm.fulguris.view.IncognitoPageInitializer
import com.dreamsofts.neodm.fulguris.view.LayerType
import com.dreamsofts.neodm.fulguris.view.NewTabPosition
import com.dreamsofts.neodm.fulguris.view.RenderingMode
import com.dreamsofts.neodm.fulguris.view.UrlInitializer
import com.dreamsofts.neodm.fulguris.view.WebPageHeader
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the download hand-off (spec 019): the listener
 * must hand a normal download to the host (engine) with the site's
 * filename / MIME / cookies, hand a blob download over as a blob
 * request, skip the host dialog when the blob was pre-confirmed, and
 * honour the BlobHook-captured `download`-attribute filename.
 *
 * The tab is a real [WebPageTab] under Robolectric; the host, prefs
 * and domain settings are fakes.
 */
@RunWith(RobolectricTestRunner::class)
class FulgurisDownloadListenerTest {

    private lateinit var app: Application
    private lateinit var host: FakeHost
    private lateinit var tab: WebPageTab

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        // Robolectric 4.18 cannot see this library module's resources
        // under AGP 9.5 (no merged manifest / resource APK is handed
        // to it), so the two resource lookups tab construction would
        // do are supplied directly: the default favicon (a static the
        // header reuses) and the new-tab title. Production loads both
        // from resources.
        WebPageHeader.defaultFavicon =
            Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        host = FakeHost(app)
        tab = WebPageTab(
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
            newTabTitle = "New tab"
        )
    }

    private fun listener() = tab.downloadListener!!

    @Test
    fun `tab reports a real favicon only after one arrives (spec 021 B-08)`() {
        assertFalse(tab.hasFavicon)
        tab.titleInfo.setFavicon(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
        assertTrue(tab.hasFavicon)
        tab.titleInfo.resetFavicon()
        assertFalse(tab.hasFavicon)
    }

    @Test
    fun `normal download is handed to the host with the site filename`() {
        listener().onDownloadStart(
            "https://example.com/dl",
            "TestAgent/1.0",
            "attachment; filename=\"report.pdf\"",
            "application/pdf",
            12345L
        )
        assertEquals(1, host.downloadRequests.size)
        val request = host.downloadRequests.single()
        assertEquals("https://example.com/dl", request.url)
        assertEquals("report.pdf", request.filename)
        assertEquals("application/pdf", request.mimeType)
        assertEquals(12345L, request.contentLength)
        assertEquals("TestAgent/1.0", request.userAgent)
        assertEquals("https://example.com", request.referer)
        // The cookies travel from the host (profile-aware), not from a
        // bare CookieManager lookup.
        assertEquals("session=abc", request.cookies)
        assertFalse(request.isBlob)
        assertNull(request.correctedFilename)
    }

    @Test
    fun `blob download is handed to the host as a blob request`() {
        listener().onDownloadStart(
            "blob:https://example.com/abc",
            "TestAgent/1.0",
            "attachment; filename=\"data.bin\"",
            "application/octet-stream",
            -1L
        )
        assertEquals(1, host.downloadRequests.size)
        val request = host.downloadRequests.single()
        assertTrue(request.isBlob)
        assertEquals("data.bin", request.filename)
    }

    @Test
    fun `pre-confirmed blob skips the host dialog`() {
        tab.webView!!.blobDownloadPreConfirmed = true
        listener().onDownloadStart(
            "blob:https://example.com/abc",
            "TestAgent/1.0",
            "attachment; filename=\"data.bin\"",
            "application/octet-stream",
            -1L
        )
        // The blob is read out of the page directly; no host request.
        assertTrue(host.downloadRequests.isEmpty())
        assertFalse(tab.webView!!.blobDownloadPreConfirmed)
    }

    @Test
    fun `captured download-attribute filename wins over the URL basename`() {
        tab.webView!!.blobFilenames["https://example.com/file.pdf"] = "named-by-site.pdf"
        listener().onDownloadStart(
            "https://example.com/file.pdf",
            "TestAgent/1.0",
            "",
            "application/pdf",
            100L
        )
        assertEquals("named-by-site.pdf", host.downloadRequests.single().filename)
        // The captured entry is consumed.
        assertFalse(tab.webView!!.blobFilenames.containsKey("https://example.com/file.pdf"))
    }

    @Test
    fun `extension mismatch offers the corrected name`() {
        listener().onDownloadStart(
            "https://example.com/file.pdf",
            "TestAgent/1.0",
            "",
            "image/png",
            100L
        )
        val request = host.downloadRequests.single()
        assertEquals("file.pdf", request.filename)
        assertEquals("file.png", request.correctedFilename)
    }

    @Test
    fun `empty tab is closed after a download starts`() {
        listener().onDownloadStart(
            "https://example.com/file.pdf",
            "TestAgent/1.0",
            "",
            "application/pdf",
            100L
        )
        assertEquals(1, host.closeEmptyTabCalls)
    }

    // -- Fakes -----------------------------------------------------------

    private class FakeHost(
        override val activityContext: Context
    ) : FulgurisHost {
        val downloadRequests = mutableListOf<BrowserDownloadRequest>()
        val messages = mutableListOf<String>()
        var closeEmptyTabCalls = 0

        override fun setTabView(view: View, wasTabAdded: Boolean, previousTabClosed: Boolean, goingBack: Boolean) = Unit
        override fun updateTabNumber(number: Int) = Unit
        override fun notifyTabViewAdded() = Unit
        override fun notifyTabViewRemoved(position: Int) = Unit
        override fun notifyTabViewChanged(position: Int) = Unit
        override fun notifyTabViewInitialized() = Unit
        override fun showNoTabs() = Unit
        override fun onMaxTabReached() = Unit
        override fun closeActivity(intent: Intent) = Unit
        override fun closeCurrentTabIfEmpty() { closeEmptyTabCalls++ }
        override fun isIncognito(): Boolean = false
        override fun bindIncognitoProfile(view: View) = Unit
        override fun cookiesForTab(tab: WebPageTab, url: String): String? = "session=abc"
        override fun onTabChanged(tab: WebPageTab) = Unit
        override fun onPageStarted(tab: WebPageTab) = Unit
        override fun onPageFinished(tab: WebPageTab) = Unit
        override fun onTabChangedUrl(tab: WebPageTab) = Unit
        override fun onTabChangedTitle(tab: WebPageTab) = Unit
        override fun onTabChangedIcon(tab: WebPageTab) = Unit
        override fun onProgressChanged(tab: WebPageTab, progress: Int) = Unit
        override fun updateSslState(sslState: SslState) = Unit
        override fun updateHistory(tab: WebPageTab, title: String?, url: String) = Unit
        override fun onSingleTapUp(tab: WebPageTab) = Unit
        override fun onRenderProcessGone(tab: WebPageTab) = Unit
        override fun onPageError(tab: WebPageTab, url: String, errorCode: Int, description: String?) = Unit
        override fun onBlobDownloadProgress(percent: Int, phase: String) = Unit
        override fun onBlobDownloadFailed() = Unit
        override fun onSpecialUrl(url: String): Boolean = false
        override fun onPageResource(request: WebResourceRequest, pageUrl: String): WebResourceResponse? = null
        override fun showMessage(message: String) { messages += message }
        override fun showBlockedLocalFileDialog(onPositiveClick: () -> Unit, onNegativeClick: (() -> Unit)?) = Unit
        override fun showHttpAuthDialog(host: String, realm: String, onResult: (String?, String?) -> Unit) = Unit
        override fun showSslErrorDialog(domain: String, code: String, message: String, url: String, onResult: (Boolean) -> Unit) = Unit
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
        override fun onDownloadRequested(request: BrowserDownloadRequest) { downloadRequests += request }
        override fun onBlobDownloadSaved(filename: String, uri: Uri) = Unit
        override fun showBlobDownloadConfirm(filename: String, fileType: String, size: String, onConfirm: (Boolean) -> Unit) = Unit
    }

    /** A §7 engine that allows everything (spec 025 Batch C: the tab takes a [NetworkAdBlock], not a hostname list). */
    private class AllowAllNetworkAdBlock : NetworkAdBlock {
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

    private class FakePrefs : FulgurisCorePreferences {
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

    private class FakeDomainSettings : DomainSettings {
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
}
