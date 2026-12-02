/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.view. Adaptations:
 * - No Activity, no Hilt entry point: the constructor takes the
 *   context (the host Activity's context, needed to create the
 *   WebView), the tab/home/incognito initializers, the host, the core
 *   prefs, the per-domain settings, the ad-blocker, the favicon model
 *   and the WebRTC permissions model. The five HTML page
 *   initializers (bookmark / download / history) are gone with the
 *   HTML factories — those screens are the host's Compose screens.
 * - Theme-color tracking is gone (`htmlMetaThemeColor`,
 *   `shouldFetchMetaTags`) and so is the console-message collection
 *   (Fulguris dev-console UI; the Chrome client only logs now).
 * - No SharedPreferences listener: prefs are re-applied by
 *   `initializePreferences()`, which the host calls on resume and
 *   when settings change.
 * - No network-connectivity subscription: `setNetworkAvailable` was a
 *   WebView hint fed by Fulguris's connectivity model; the fork does
 *   not track it.
 * - No RxJava schedulers / disposables.
 * - The download listener is the fork's `FulgurisDownloadListener`
 *   (plain DownloadListener, no BroadcastReceiver — the leak that
 *   forced the receiver dance in Fulguris is gone by construction).
 * - Long-press goes to the host (`showLongPressMenu`) instead of
 *   Fulguris's dialog builder; the special-URL history/bookmark/
 *   download long-press branches are dead without the HTML pages.
 * - Find-in-page results go to the host (`onFindResult`) instead of
 *   a snackbar; the "no match" / "match X of N" text is the host's
 *   find-bar UI.
 * - The toolbar hide/show on scroll and fling is gone (NeoDM's
 *   toolbar does not hide on scroll); the touch listener only
 *   requests focus and forwards gestures, and the fling handler is
 *   dropped.
 * - `loadBookmarkPage` / `loadDownloadsPage` / `loadHistoryPage` are
 *   gone: `loadUrl` of a special URL asks the host (`onSpecialUrl`).
 * - `onRenderProcessGone` refreezes + destroys the WebView and asks
 *   the host to handle the crashed tab (the host re-selects it when
 *   it was current, which recreates the WebView).
 * - The geolocation database-path setup (`getPathObservable`) is
 *   dropped: it only ran below API N and minSdk is 29.
 * - `isDarkTheme()` (ThemedActivity cast) is `prefs.appDarkTheme`.
 * - The user-agent choice switch lives in the host's prefs
 *   implementation; the tab only swaps the desktop UA in desktop
 *   mode (via `webViewEngineVersionDesktop`).
 * - `createWebView` builds `WebViewEx(context)` programmatically
 *   (no `R.layout.webview` inflation).
 * - `userAgent` is public: the host needs the session UA for the
 *   download hand-off.
 */

package com.dreamsofts.neodm.fulguris.view

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.net.http.SslCertificate
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.View.OnTouchListener
import android.view.ViewConfiguration
import android.view.GestureDetector.SimpleOnGestureListener
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebSettings.LOAD_DEFAULT
import android.webkit.WebSettings.LOAD_NO_CACHE
import android.webkit.WebSettings.LayoutAlgorithm
import android.webkit.WebView
import androidx.collection.ArrayMap
import androidx.webkit.CustomHeader
import androidx.webkit.Profile
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.dreamsofts.neodm.fulguris.Capabilities
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.adblock.AdBlocker
import com.dreamsofts.neodm.fulguris.browser.TabModel
import com.dreamsofts.neodm.fulguris.constant.Hosts
import com.dreamsofts.neodm.fulguris.constant.Schemes
import com.dreamsofts.neodm.fulguris.constant.Uris
import com.dreamsofts.neodm.fulguris.constant.WINDOWS_DESKTOP_USER_AGENT_PREFIX
import com.dreamsofts.neodm.fulguris.download.FulgurisDownloadListener
import com.dreamsofts.neodm.fulguris.extensions.ihs
import com.dreamsofts.neodm.fulguris.extensions.removeFromParent
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.isSupported
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.utils.isSpecialUrl
import com.dreamsofts.neodm.fulguris.utils.setReducedClientHints
import com.dreamsofts.neodm.fulguris.utils.webViewEngineVersionDesktop
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import java.lang.ref.WeakReference

/**
 * [WebPageTab] acts as a tab for the browser, handling WebView creation and handling logic, as
 * well as properly initialing it. All interactions with the WebView should be made through this
 * class.
 */
class WebPageTab(
    val context: Context,
    tabInitializer: TabInitializer,
    val isIncognito: Boolean,
    private val homePageInitializer: HomePageInitializer,
    private val incognitoPageInitializer: IncognitoPageInitializer,
    val host: FulgurisHost,
    private val prefs: FulgurisCorePreferences,
    private val domainSettings: DomainSettings,
    private val adBlocker: AdBlocker,
    private val faviconModel: FaviconModel,
    private val webRtcPermissionsModel: WebRtcPermissionsModel,
    /**
     * Title a fresh tab shows (see [WebPageHeader]). Normally the
     * `action_new_tab` string resource; a host or a test may supply
     * it directly to avoid a resource lookup.
     */
    private val newTabTitle: String? = null
): WebView.FindListener {

    /**
     * The unique ID of the view.
     */
    val id = View.generateViewId()

    /**
     * Getter for the [WebPageHeader] of the current [WebPageTab] instance.
     */
    val titleInfo: WebPageHeader

    /**
     * Optional callback to execute after the next page finishes loading or is cancelled.
     * Will be executed once and then cleared automatically.
     */
    internal var onLoadCompleteCallback: (() -> Unit)? = null

    /**
     * A tab initializer that should be run when the view is first attached.
     * Notably contains a bundle to be load in our webView.
     */
    private var latentTabInitializer: FreezableBundleInitializer? = null

    /**
     * The target=_blank transport waiting for the tab's view to be
     * hosted (spec 020). Set at construction for a
     * [ResultMessageInitializer] tab; cleared once delivered.
     * Declared here (before `init`) because the constructor assigns it.
     */
    private var pendingTransportInitializer: ResultMessageInitializer? = null

    /**
     * Gets the current WebView instance of the tab.
     *
     * @return the WebView instance of the tab, which can be null.
     */
    var webView: WebViewEx? = null
        private set

    /**
     * The WebPageClient instance for this tab.
     * Provides access to page loading events and request tracking.
     */
    lateinit var webPageClient: WebPageClient
        private set

    /**
     * The download listener for this tab. The host reaches it through
     * the current tab to confirm a blob download after its dialog.
     */
    var downloadListener: FulgurisDownloadListener? = null
        private set

    /**
     * The URL we tried to load
     */
    private var iTargetUrl: Uri = Uri.parse("")

    /**
     * Public getter and setter for the target URL that we are attempting to load
     */
    var targetUrl: Uri
        get() = iTargetUrl
        set(value) {
            iTargetUrl = value
        }

    private lateinit var gestureDetector: GestureDetector
    private val paint = Paint()

    /**
     * Sets whether this tab was the result of a new intent sent to the browser.
     * That's notably used to decide if we close our activity when closing this tab thus going back to the app which opened it.
     */
    val isNewTab: Boolean get() = iIntent!=null
    //val fromSelf: Boolean get() = iIntent?.getStringExtra("PACKAGE") == activity.packageName;

    var iIntent: Intent? = null

    /**
     * This method sets the tab as the foreground tab or a background tab.
     */
    var isForeground: Boolean = false
        set(aIsForeground) {
            field = aIsForeground
            if (isForeground) {
                // When frozen tab goes foreground we need to load its bundle in webView
                latentTabInitializer?.apply {
		            // Lazy creation of our WebView
                    createWebView()
                    // Load bundle in WebView
                    initializeContent(this)
                    // Discard tab initializer since we just consumed it
                    latentTabInitializer = null
                }
            } else {
                // A tab sent to the background is not so new anymore
                iIntent = null
            }
            host.onTabChanged(this)
        }
    /**
     * Gets whether or not the page rendering is inverted or not. The main purpose of this is to
     * indicate that JavaScript should be run at the end of a page load to invert only the images
     * back to their non-inverted states.
     *
     * @return true if the page is in inverted mode, false otherwise.
     */
    var invertPage = false
        private set

    /**
     * True if desktop mode is enabled for this tab.
     */
    var desktopMode = false
        set(aDesktopMode) {
            field = aDesktopMode
            // Set our user agent accordingly
            if (aDesktopMode) {
                webView?.settings?.userAgentString = WINDOWS_DESKTOP_USER_AGENT_PREFIX + webViewEngineVersionDesktop(application)
            } else {
                setUserAgentForPreference()
            }
        }

    /**
     *
     */
    var darkMode = false
        set(aDarkMode) {
            field = aDarkMode
            applyDarkMode()
        }

    /**
     * Enable user to override domain settings dark mode preference at the tab level.
     * TODO: should we persist that guy?
     * Maybe not as we could see this as a temporary option
     */
    var darkModeBypassDomainSettings = false

    /**
     *
     */
    var desktopModeBypassDomainSettings = false

    /**
     * Get our find in page search query.
     *
     * @return The find in page search query or an empty string.
     */
    var searchQuery: String = ""
        set(aSearchQuery) {
            field = aSearchQuery
            //find(searchQuery)
        }

    /**
     * Define if this tab has an active find in page search.
     */
    var searchActive = false

    /**
     *
     */
    private val webViewHandler = WebViewHandler(this)

    /**
     * Additional headers for the loadUrl navigation map. EMPTY on WebViews with the
     * profile custom-header feature (DNT, Save-Data and X-Requested-With are set at
     * the profile level there, covering all requests). Only populated as a
     * navigation-only fallback for older WebViews (DNT/Save-Data) — re-issuing
     * loadUrl(url, headers) for a navigation in flight broke the page history
     * (#414 / #743), which is why XRW never goes through this map.
     */
    internal val requestHeaders = ArrayMap<String, String>()

    private val maxFling: Float

    private val application: Application
        get() = context.applicationContext as Application

    /**
     * Will decide to enable hardware acceleration and WebGL or not
     */
    private var layerType = LayerType.Hardware

    /**
     * This method determines whether the current tab is visible or not.
     *
     * @return true if the WebView is non-null and visible, false otherwise.
     */
    val isShown: Boolean
        get() = webView?.isShown == true

    /**
     * Gets the current progress of the WebView.
     *
     * @return returns a number between 0 and 100 with the current progress of the WebView. If the
     * WebView is null, then the progress returned will be 100.
     */
    val progress: Int
        get() = webView?.progress ?: 100

    /**
     * Whether the page is currently loading.
     *
     * Driven by the page lifecycle rather than derived on the fly from [progress]: a fresh
     * navigation (loadUrl/reload/history) and onPageStarted set it, while onPageFinished,
     * stopLoading and the first 100% progress report clear it. A progress event never sets it
     * back to true, so stale or out-of-order WebView progress reports — after restoreState the
     * WebView never reports 100, and late subframe events dip back below 100 after completion —
     * cannot leave the stop button stuck on or make it flicker.
     */
    var isLoading = false
        internal set

    /**
     * Get the current user agent used by the WebView.
     *
     * @return retuns the current user agent of the WebView instance, or an empty string if the
     * WebView is null.
     */
    val userAgent: String
        get() = webView?.settings?.userAgentString ?: ""

    /**
     * Gets the favicon currently in use by the page. If the current page does not have a favicon,
     * it returns a default icon.
     *
     * @return a non-null Bitmap with the current favicon.
     */
    val favicon: Bitmap
        get() = titleInfo.getFavicon()

    /**
     * True once the page sent a real favicon (spec 021 B-08) —
     * before that the [favicon] above is the default icon.
     */
    val hasFavicon: Boolean
        get() = titleInfo.hasCustomFavicon

    /**
     * Get the current title of the page, retrieved from the title object.
     *
     * @return the title of the page, or an empty string if there is no title.
     */
    val title: String
        get() = titleInfo.getTitle()

    /**
     * Get the current [SslCertificate] if there is any associated with the current page.
     */
    val sslCertificate: SslCertificate?
        get() = webView?.certificate

    /**
     * Get the current URL of the WebView, or an empty string if the WebView is null or the URL is
     * null.
     *
     * @return the current URL or an empty string.
     */
    val url: String
        get() {
            //TODO: One day find a way to write this expression without !! and without duplicating iTargetUrl.toString(), Kotlin is so weird
            return if (webView == null || webView!!.url.isNullOrBlank() || webView!!.url.isSpecialUrl()) {
                iTargetUrl.toString()
            } else  {
                webView!!.url as String
            }
        }

    /**
     * Used to check if our URL really changed
     */
    var lastUrl: String = ""

    /**
     * Return true if this tab is frozen, meaning it was not yet loaded from its bundle
     */
    val isFrozen : Boolean
        get() = latentTabInitializer?.tabModel?.webView != null

    /**
     * Constructor
     */
    init {
        titleInfo = WebPageHeader(context, newTabTitle)
        maxFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()

        // Mark our URL
        iTargetUrl = Uri.parse(tabInitializer.url())

        if (tabInitializer !is FreezableBundleInitializer) {
            // Create our WebView now
            //TODO: it looks like our special URLs don't get frozen for some reason
            createWebView()
            if (tabInitializer is ResultMessageInitializer) {
                // target=_blank (spec 020): the transport is NOT
                // sent here. Delivering it during construction left
                // the destination stranded — the new tab's WebView
                // had never been hosted, so the URL never landed
                // and the tab opened empty. The host delivers it
                // once the tab's view is hosted (see
                // deliverPendingTransport).
                pendingTransportInitializer = tabInitializer
            } else {
                initializeContent(tabInitializer)
            }
            desktopMode = domainSettings.desktopMode("")
            darkMode = domainSettings.darkMode("")
        } else {
            // Our WebView will only be created whenever our tab goes to the foreground
            latentTabInitializer = tabInitializer
            titleInfo.setTitle(tabInitializer.tabModel.title)
            tabInitializer.tabModel.favicon.let {titleInfo.setFavicon(it)}
            desktopMode = tabInitializer.tabModel.desktopMode
            darkMode = tabInitializer.tabModel.darkMode
            searchQuery = tabInitializer.tabModel.searchQuery
            searchActive = tabInitializer.tabModel.searchActive
        }
    }

    /**
     * Create our WebView.
     */
    private fun createWebView() {

        webPageClient = WebPageClient(this, host, prefs, domainSettings, adBlocker)
        // The WebView is built programmatically (the fork has no layouts).
        // Scrollbar colours are set in code below.
        webView = WebViewEx(context)
        webView?.apply {
            proxy = this@WebPageTab
            // Incognito profile binding (NeoDM adaptation): the
            // profile must be bound before anything loads, so it
            // happens here, at construction. The host no-ops when
            // multi-profile incognito is unavailable.
            if (isIncognito) {
                host.bindIncognitoProfile(this)
            }
            FulgurisLog.d("WebView scrollbar defaults: size=${prefs.scrollbarSize}, delay=${prefs.scrollbarDelayBeforeFade}, duration=${prefs.scrollbarFadeDuration}")
            scrollBarSize = FileUtils.dpToPx(prefs.scrollbarSize.toFloat())
            isScrollbarFadingEnabled = prefs.scrollbarFading
            scrollBarDefaultDelayBeforeFade = prefs.scrollbarDelayBeforeFade
            scrollBarFadeDuration = prefs.scrollbarFadeDuration

            setFindListener(this@WebPageTab)
            gestureDetector = GestureDetector(context, CustomGestureListener(this))

            isFocusableInTouchMode = true
            isFocusable = true

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            }

            isSaveEnabled = true
            webChromeClient = WebPageChromeClient(this@WebPageTab, host, prefs, domainSettings, faviconModel, webRtcPermissionsModel)
            webViewClient = webPageClient

            createDownloadListener()

            setOnTouchListener(TouchListener())

            initializeSettings()
        }

        initializePreferences()

        // If search was active enable it again
        if (searchActive) {
            find(searchQuery)
        }
    }

    /**
     *
     */
    private fun createDownloadListener() {
        downloadListener = FulgurisDownloadListener(this, host)
        webView?.setDownloadListener(downloadListener)
    }

    /**
     *
     */
    private fun destroyDownloadListener() {
        if (downloadListener != null) {
            webView?.setDownloadListener(null)
            downloadListener = null
        }
    }


    /** The tab's SSL state; [SslState.None] when the tab has no WebView yet (frozen tab). */
    fun currentSslState(): SslState =
        if (::webPageClient.isInitialized) webPageClient.sslState else SslState.None

    /**
     * This method loads the homepage for the browser. Either it loads the URL stored as the
     * homepage, or loads the startpage or bookmark page if either of those are set as the homepage.
     */
    fun loadHomePage() {
        if (isIncognito) {
            iTargetUrl = Uri.parse(Uris.FulgurisIncognito)
            initializeContent(incognitoPageInitializer)
        } else {
            iTargetUrl = Uri.parse(Uris.FulgurisHome)
            initializeContent(homePageInitializer)
        }
    }


    /**
     * Basically activate our tab initializer which typically loads something in our WebView.
     * [ResultMessageInitializer] is the exception: its transport is
     * NOT sent here — it stays pending until [deliverPendingTransport]
     * (the host calls that once the tab's view is hosted, spec 020).
     */
    private fun initializeContent(tabInitializer: TabInitializer) {
        webView?.let { tabInitializer.initialize(it, requestHeaders) }
    }

    /** True while a target=_blank transport is waiting to be delivered. */
    val hasPendingTransport: Boolean
        get() = pendingTransportInitializer != null

    /**
     * Delivers the pending target=_blank transport to this tab's
     * WebView — exactly once. Call when the tab's view is hosted
     * (the host's registerView): the WebView is live and about to be
     * attached, so the core's message lands in a view that can
     * actually load it. Returns true when the message was sent;
     * false — kept pending, so a later hosting retries — when there
     * is no pending transport, no WebView, or the send failed.
     */
    fun deliverPendingTransport(): Boolean {
        val initializer = pendingTransportInitializer ?: return false
        val view = webView ?: return false
        val sent = runCatching {
            initializer.initialize(view, requestHeaders)
            true
        }.getOrDefault(false)
        if (sent) {
            pendingTransportInitializer = null
            FulgurisLog.d("delivered pending target=_blank transport for tab $id")
        } else {
            FulgurisLog.w("target=_blank transport NOT delivered for tab $id — still pending")
        }
        return sent
    }


    /**
     * Initialize the preference driven settings of the WebView. This method must be called whenever
     * the preferences are changed within SharedPreferences.
     * Apparently called whenever the app is sent to the foreground.
     */
    @SuppressLint("NewApi", "SetJavaScriptEnabled")
    fun initializePreferences() {
        val settings = webView?.settings ?: return

        webPageClient.updatePreferences()

        reapplyRequestHeaders()
        reapplySafeBrowsing()
        val modifiesHeaders = requestHeaders.isNotEmpty()

        settings.defaultTextEncodingName = prefs.textEncoding
        layerType = prefs.layerType
        setColorMode(prefs.renderingMode)

        if (!isIncognito) {
            settings.setGeolocationEnabled(domainSettings.locationEnabled(""))
        } else {
            settings.setGeolocationEnabled(false)
        }

        // Since this runs when the activity resumes we need to also take desktop mode into account
        // Set the user agent properly taking desktop mode into account
        desktopMode = desktopMode
        // Don't just do the following as that's not taking desktop mode into account
        //setUserAgentForPreference()

        settings.saveFormData = prefs.savePasswordsEnabled && !isIncognito

        if (domainSettings.javaScriptEnabled("")) {
            settings.javaScriptEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
        } else {
            settings.javaScriptEnabled = false
            settings.javaScriptCanOpenWindowsAutomatically = false
        }

        if (prefs.textReflowEnabled) {
            settings.layoutAlgorithm = LayoutAlgorithm.NARROW_COLUMNS
            try {
                settings.layoutAlgorithm = LayoutAlgorithm.TEXT_AUTOSIZING
            } catch (e: Exception) {
                // This shouldn't be necessary, but there are a number
                // of KitKat devices that crash trying to set this
                FulgurisLog.e(e, "Problem setting LayoutAlgorithm to TEXT_AUTOSIZING")
            }
        } else {
            settings.layoutAlgorithm = LayoutAlgorithm.NORMAL
        }

        settings.blockNetworkImage = !prefs.loadImages
        // Modifying the loadUrl request headers used to cause SEGFAULTS, so multi
        // window (popups) was disabled while the map was in use. Profile-level
        // custom headers don't go through that path, so on supported WebViews
        // modifiesHeaders is false and popups are unaffected.
        settings.setSupportMultipleWindows(prefs.popupsEnabled && !modifiesHeaders)

        settings.loadWithOverviewMode = prefs.overviewModeEnabled

        settings.textZoom = prefs.browserTextSize + MIN_BROWSER_TEXT_SIZE

        // Apply default settings for third-party cookies — spec 023
        // (B-03): Chrome allows them in normal tabs, blocks them in
        // Incognito. The per-site default is allow.
        CookieManager.getInstance().setAcceptThirdPartyCookies(
            webView,
            if (isIncognito) false else domainSettings.thirdPartyCookiesEnabled(""),
        )


        applyDarkMode()
    }

    /**
     * Re-applies the outgoing request headers from the current prefs
     * (spec 021 B-06) — the host calls this when Data saver, DNT or
     * GPC changes, so the toggle takes effect without recreating the
     * tab. The headers only reach the page on the next navigation, so
     * the host reloads the tab after calling this.
     */
    // Spec 022 (L-10): RequiresFeature is a false positive — the
    // profile calls below run only inside the isFeatureSupported
    // guard (CUSTOM_REQUEST_HEADERS + MULTI_PROFILE); lint cannot see
    // through the guard.
    @Suppress("RequiresFeature")
    fun reapplyRequestHeaders() {
        val view = webView ?: return
        // Outgoing request headers are set at the profile level (DNT, Save-Data and
        // X-Requested-With alike) so they cover every request in the profile —
        // navigations, XHR/fetch, subresources, popups — and, crucially, so the
        // requestHeaders map below stays EMPTY: re-issuing loadUrl(url, headers) for
        // a navigation in flight (WebPageClient.shouldStopUrlLoading) is what broke
        // the page history (#414 / #743). The map is only used as a fallback on
        // WebViews that lack the profile custom-header feature.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.CUSTOM_REQUEST_HEADERS) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val profile = WebViewCompat.getProfile(view)
            setProfileHeader(profile, HEADER_DNT, "1", prefs.doNotTrackEnabled)
            setProfileHeader(profile, HEADER_SAVEDATA, "on", prefs.saveDataEnabled)
            setProfileHeader(profile, HEADER_GPC, "1", prefs.gpcEnabled)
            // The WebView deliberately adds "X-Requested-With: <package name>" to
            // every request (AwProxyingURLLoaderFactory::SetRequestedWithHeader) and
            // there is no API to remove the header — the old
            // REQUESTED_WITH_HEADER_ALLOW_LIST is a dead no-op since the XRW origin
            // trial ended. An empty-valued custom header preempts the package-name
            // injection (which skips the header if already present), so every
            // request in the profile goes out with an empty value instead of the
            // package name.
            setProfileHeader(profile, HEADER_REQUESTED_WITH, "", prefs.removeIdentifyingHeadersEnabled)
        } else {
            // Fallback for WebViews without the custom-header feature: navigation-
            // only headers via the loadUrl map. XRW is intentionally NOT set here —
            // the map path is what broke page history and the feature is
            // unsupported on these WebViews anyway.
            requestHeaders.clear()
            requestHeaders.putAll(
                fallbackPrivacyHeaders(
                    dnt = prefs.doNotTrackEnabled,
                    gpc = prefs.gpcEnabled,
                    saveData = prefs.saveDataEnabled,
                ),
            )
        }
    }

    /**
     * Re-applies Safe Browsing from the current prefs (spec 021
     * B-06) — the host calls this when the toggle changes; it takes
     * effect for the next navigation, no reload needed.
     */
    // Spec 022 (L-10): RequiresFeature is a false positive — this
    // guards on isFeatureSupported(SAFE_BROWSING_ENABLE) itself.
    @Suppress("RequiresFeature")
    fun reapplySafeBrowsing() {
        val settings = webView?.settings ?: return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(settings, prefs.safeBrowsingEnabled)
        }
    }

    /**
     * Set a profile-level custom header for all origins when [enabled] is true,
     * remove it otherwise. Profile headers attach to every request in the profile
     * (navigations, XHR/fetch, subresources) as long as the page doesn't send the
     * header itself. Re-adding the same name+value is idempotent (the profile
     * merges the origin rules), so calling this on every resume is safe.
     */
    // Spec 022 (L-10): RequiresFeature is a false positive — the only
    // caller is reapplyRequestHeaders, inside its isFeatureSupported
    // guard; lint cannot see through the indirection.
    @Suppress("RequiresFeature")
    private fun setProfileHeader(profile: Profile, name: String, value: String, enabled: Boolean) {
        if (enabled) {
            profile.addCustomHeader(CustomHeader(name, value, setOf("*")))
        } else {
            profile.clearCustomHeader(name)
        }
    }

    /**
     * Apply dark mode as needed.
     * We try to go dark when using app dark theme or when page is forced to dark mode.
     *
     * To test that you can load:
     * https://septatrix.github.io/prefers-color-scheme-test/
     *
     * See also:
     * https://stackoverflow.com/questions/57449900/letting-webview-on-android-work-with-prefers-color-scheme-dark
     */
    private fun applyDarkMode() {
        val settings = webView?.settings ?: return

        // We needed to add this for force dark mode to work when targeting SDK>=33
        // See: https://developer.android.com/about/versions/13/behavior-changes-13#webview-color-theme
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            // For forced dark mode to work on website that do not provide a dark theme we need to enable this.
            // NeoDM: the feature check can lie (it reports supported
            // while the WebView APK throws UnsupportedOperationException
            // — seen under Robolectric, and possible on an old
            // device WebView). Darkening is best-effort theming: a
            // failure here must never kill the tab, so each call is
            // guarded and only logged.
            runCatching {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, darkMode)
            }.onFailure { FulgurisLog.w(it, "applyDarkMode: algorithmic darkening failed") }
        }

        // If forced dark mode is supported
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK) &&
            // and we are in dark theme or forced dark mode
            (prefs.appDarkTheme || darkMode)) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                if (darkMode) {
                    // User requested forced dark mode from menu, we need to enable user agent dark mode then.
                    runCatching {
                        WebSettingsCompat.setForceDarkStrategy(
                            settings,
                            // Looks like that flag it's not working and will just do user agent dark mode even if page supports dark web theme.
                            // That means that when using app light theme you can't get dark web theme, you will just get user agent dark theme.
                            // No big deal though, just use app dark theme if you want proper web dark theme.
                            WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                        )
                    }.onFailure { FulgurisLog.w(it, "applyDarkMode: force-dark strategy failed") }
                } else {
                    // We are in app dark theme but this page does not forces to dark mode
                    // Just request dark web theme then.
                    // That's actually the only way to dark web theme rather than user agent darkening, see above comment.
                    runCatching {
                        WebSettingsCompat.setForceDarkStrategy(
                            settings,
                            WebSettingsCompat.DARK_STRATEGY_WEB_THEME_DARKENING_ONLY
                        )
                    }.onFailure { FulgurisLog.w(it, "applyDarkMode: force-dark strategy failed") }
                }
            }

            // We are either in app dark theme or forced dark mode, just request dark theme without actually forcing it.
            // Yes I know that flag's name is misleading to say the least.
            runCatching {
                WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_ON)
            }.onFailure { FulgurisLog.w(it, "applyDarkMode: force-dark on failed") }
        } else {
            // We are neither app dark theme or force dark mode or force dark mode is not supported.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                // We are in app light theme and force dark mode is disabled therefore:
                runCatching {
                    WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_OFF)
                }.onFailure { FulgurisLog.w(it, "applyDarkMode: force-dark off failed") }
            } else {
                // WebView force dark mode is not supported.
                if (darkMode) {
                    // Fallback to our special rendering mode then if user requests dark mode
                    // TODO: Have a setting option to make this the default behaviour?
                    setColorMode(RenderingMode.INVERTED_GRAYSCALE)
                } else {
                    setColorMode(prefs.renderingMode)
                }
            }
        }
    }

    /**
     * Initialize the settings of the WebView that are intrinsic to Lightning and cannot be altered
     * by the user. Distinguish between Incognito and Regular tabs here.
     */
    @SuppressLint("NewApi")
    private fun WebView.initializeSettings() {
        settings.apply {
            // That needs to be false for WebRTC to work at all, don't ask me why
            mediaPlaybackRequiresUserGesture = false

            if (!isIncognito) {
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            } else {
                // We're in Incognito mode, reject
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }

            if (!isIncognito || Capabilities.FULL_INCOGNITO.isSupported) {
                domStorageEnabled = true
                cacheMode = LOAD_DEFAULT
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
            } else {
                domStorageEnabled = false
                // TODO: Is this really needed for incognito mode?
                cacheMode = LOAD_NO_CACHE
                databaseEnabled = false
                cacheMode = WebSettings.LOAD_NO_CACHE
            }

            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            allowContentAccess = true
            allowFileAccess = true
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            // Needed to prevent CTRL+TAB to scroll back to top of the page
            // See: https://github.com/Slion/Fulguris/issues/82
            setNeedInitialFocus(false)
        }

    }

    /**
     * This method is used to toggle the user agent between desktop and the current preference of
     * the user.
     */
    fun toggleDesktopUserAgent(aBypass: Boolean = true) {
        // Toggle desktop mode
        desktopMode = !desktopMode
        desktopModeBypassDomainSettings = aBypass
    }

    /**
     *
     */
    fun toggleDarkMode(aBypass: Boolean = true) {
        // Toggle dark mode
        darkMode = !darkMode
        darkModeBypassDomainSettings = aBypass
    }


    /**
     * This method sets the user agent of the current tab based on the user's preference
     * (the effective UA string comes from the host's prefs implementation).
     */
    private fun setUserAgentForPreference() {
        webView?.settings?.let { settings ->
            settings.userAgentString = prefs.userAgent
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                settings.setReducedClientHints()
            }
        }
    }

    /**
     * Save the state of this tab Web View and return it as a [Bundle].
     * We get that state bundle either directly from our Web View,
     * or from our frozen tab initializer if ever our Web View was never loaded.
     */
    private fun webViewState(): Bundle {
        // Use frozen bundle from latent tab initializer if available
        latentTabInitializer?.tabModel?.webView?.let { return it }

        // Otherwise save current WebView state
        return Bundle(ClassLoader.getSystemClassLoader()).also { webView?.saveState(it) }
    }

    /**
     *
     */
    fun getModel() = TabModel(url, title, desktopMode, darkMode, favicon, searchQuery, searchActive, webViewState())

    /**
     * Save the state of this tab and return it as a [Bundle].
     */
    fun saveState(): Bundle {
         return getModel().toBundle()
    }
    /**
     * Pause the current WebView instance.
     */
    fun onPause() {
        webView?.onPause()
        FulgurisLog.d("WebView onPause: ${webView?.id}")
    }

    /**
     * Resume the current WebView instance.
     */
    fun onResume() {
        webView?.onResume()
        FulgurisLog.d("WebView onResume: ${webView?.id}")
    }

    /**
     * Notify the WebView to stop the current load.
     * Executes callback if present since this is an explicit user action.
     */
    fun stopLoading() {
        webView?.stopLoading()
        isLoading = false

        // SL: I don't think we need this here as onPageFinished is called when we stop loading
        // Execute callback since load was explicitly stopped
        // This ensures proper cleanup (e.g., restoring cache mode after reload)
        //onLoadCompleteCallback?.invoke()
        //onLoadCompleteCallback = null
    }

    /**
     * Layer type notably determines if we use hardware acceleration and WebGL
     */
    private fun setLayerType() {
        FulgurisLog.d("$ihs : setLayerType: $layerType")
        webView?.setLayerType(layerType.value, paint)
    }

    /**
     * This method forces the layer type to hardware, which
     * enables hardware rendering on the WebView instance
     * of the current [WebPageTab].
     */
    private fun setHardwareRendering() {
        //webView?.setLayerType(View.LAYER_TYPE_SOFTWARE, paint)
        webView?.setLayerType(View.LAYER_TYPE_SOFTWARE, paint)
    }

    /**
     * This method sets the layer type to none, which
     * means that either the GPU and CPU can both compose
     * the layers when necessary.
     */
    private fun setNormalRendering() {
        webView?.setLayerType(View.LAYER_TYPE_NONE, paint)
    }

    /**
     * This method forces the layer type to software, which
     * disables hardware rendering on the WebView instance
     * of the current [WebPageTab] and makes the CPU render
     * the view.
     */
    fun setSoftwareRendering() {
        webView?.setLayerType(View.LAYER_TYPE_SOFTWARE, paint)
    }

    /**
     * Sets the current rendering color of the WebView instance
     * of the current [WebPageTab]. The for modes are normal
     * rendering, inverted rendering, grayscale rendering,
     * and inverted grayscale rendering
     *
     * @param mode the integer mode to set as the rendering mode.
     * see the numbers in documentation above for the
     * values this method accepts.
     */
    private fun setColorMode(mode: RenderingMode) {
        invertPage = false
        when (mode) {
            RenderingMode.NORMAL -> {
                paint.colorFilter = null
                // setSoftwareRendering(); // Some devices get segfaults
                // in the WebView with Hardware Acceleration enabled,
                // the only fix is to disable hardware rendering
                //setNormalRendering()
                // SL: enabled that and the performance gain is very noticeable on  F(x)tec Pro1
                // Notably on: https://www.bbc.com/worklife
                setLayerType()
            }
            RenderingMode.INVERTED -> {
                val filterInvert = ColorMatrixColorFilter(
                    negativeColorArray
                )
                paint.colorFilter = filterInvert
                setLayerType()

                invertPage = true
            }
            RenderingMode.GRAYSCALE -> {
                val cm = ColorMatrix()
                cm.setSaturation(0f)
                val filterGray = ColorMatrixColorFilter(cm)
                paint.colorFilter = filterGray
                setLayerType()
            }
            RenderingMode.INVERTED_GRAYSCALE -> {
                val matrix = ColorMatrix()
                matrix.set(negativeColorArray)
                val matrixGray = ColorMatrix()
                matrixGray.setSaturation(0f)
                val concat = ColorMatrix()
                concat.setConcat(matrix, matrixGray)
                val filterInvertGray = ColorMatrixColorFilter(concat)
                paint.colorFilter = filterInvertGray
                setLayerType()

                invertPage = true
            }

            RenderingMode.INCREASE_CONTRAST -> {
                val increaseHighContrast = ColorMatrixColorFilter(increaseContrastColorArray)
                paint.colorFilter = increaseHighContrast
                setLayerType()
            }
        }

    }

    /**
     * Pauses the JavaScript timers of the
     * WebView instance, which will trigger a
     * pause for all WebViews in the app.
     */
    fun pauseTimers() {
        webView?.pauseTimers()
        FulgurisLog.d("Pausing JS timers")
    }

    /**
     * Resumes the JavaScript timers of the
     * WebView instance, which will trigger a
     * resume for all WebViews in the app.
     */
    fun resumeTimers() {
        webView?.resumeTimers()
        FulgurisLog.d("Resuming JS timers")
    }

    /**
     * Requests focus down on the WebView instance
     * if the view does not already have focus.
     */
    fun requestFocus() {
        if (webView?.hasFocus() == false) {
            webView?.requestFocus()
        }
    }

    /**
     * Sets the visibility of the WebView to either
     * View.GONE, View.VISIBLE, or View.INVISIBLE.
     * other values passed in will have no effect.
     *
     * @param visible the visibility to set on the WebView.
     */
    fun setVisibility(visible: Int) {
        webView?.visibility = visible
    }

    /**
     * Tells the WebView to reload the current page.
     * Forces a fresh fetch from the server bypassing cache.
     * Cache mode is temporarily changed and will be restored after page finishes loading
     * or if the load is cancelled.
     * If the proxy settings are not ready then the
     * this method will not have an affect as the
     * proxy must start before the load occurs.
     */
    fun reload(aForce: Boolean = false) {
        webView?.let { wv ->

            if (!aForce) {
                loadUrl(url)
            } else {
                // Store original cache mode
                val originalCacheMode = wv.settings.cacheMode

                // Temporarily disable cache to force fresh reload
                wv.settings.cacheMode = WebSettings.LOAD_NO_CACHE

                // Handle the case where we display error page for instance
                // Pass callback to restore cache mode after load completes OR is cancelled
                loadUrl(url) {
                    wv.settings.cacheMode = originalCacheMode
                }
            }
        }
    }

    /**
     * Finds all the instances of the text passed to this
     * method and highlights the instances of that text
     * in the WebView.
     *
     * @param text the text to search for.
     */
    @SuppressLint("NewApi")
    fun find(text: String) {
        resetFind()
        searchQuery = text
        searchActive = true
        // Kick off our search
        webView?.findAllAsync(text)
    }

    fun findNext() {
        webView?.findNext(true)
    }

    fun findPrevious() {
        webView?.findNext(false)
    }

    fun clearFind() {
        webView?.clearMatches()
        searchActive = false
        resetFind()
    }

    // Used to implement find in page
    private var iActiveMatchOrdinal: Int = -1
    private var iNumberOfMatches: Int = -1

    /**
     *
     */
    private fun resetFind() {
        iActiveMatchOrdinal = -1
        iNumberOfMatches = -1
    }

    /**
     * That's where find in page results are being reported by our WebView.
     */
    override fun onFindResultReceived(activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean) {

        // If our page is still loading or if our find in page search is not complete
        if (isLoading || !isDoneCounting) {
            // Just don't report intermediary results
            return
        }
        // Only display message if something was changed
        if (iActiveMatchOrdinal != activeMatchOrdinal || iNumberOfMatches != numberOfMatches) {

            // Remember what we last reported
            iActiveMatchOrdinal = activeMatchOrdinal
            iNumberOfMatches = numberOfMatches

            // The host renders the result in its find bar ("no match" /
            // "match X of N"); an empty query just clears it.
            host.onFindResult(activeMatchOrdinal, numberOfMatches, isDoneCounting)
        }
    }

    /**
     * Notify the tab to shutdown and destroy
     * its WebView instance and to remove the reference
     * to it. After this method is called, the current
     * instance of the [WebPageTab] is useless as
     * the WebView cannot be recreated using the public
     * api.
     */
    fun destroy() {
        destroyWebView()
    }

    /**
     * Destroy our WebView after we unregister from all various handlers and listener as needed
     */
    private fun destroyWebView() {
        destroyDownloadListener()
        // No need to do anything for the touch listeners they are owned by the WebView anyway
        webView?.autoDestruction()
        webView = null
    }

    /**
     * Tell the WebView to navigate backwards
     * in its history to the previous page.
     */
    fun goBack() {
        // History navigation may not fire onPageStarted (notably YouTube.com), so mark
        // loading here to show the stop button right away.
        isLoading = true
        webView?.goBack()
    }

    /**
     * Tell the WebView to navigate forwards
     * in its history to the next page.
     */
    fun goForward() {
        // History navigation may not fire onPageStarted (notably YouTube.com), so mark
        // loading here to show the stop button right away.
        isLoading = true
        webView?.goForward()
    }

    /**
     * Navigate forward or backward by the specified number of steps in the history.
     * Positive steps go forward, negative steps go backward.
     *
     * @param steps Number of steps to navigate (negative for back, positive for forward)
     */
    fun goBackOrForward(steps: Int) {
        // History navigation may not fire onPageStarted (notably YouTube.com), so mark
        // loading here to show the stop button right away.
        isLoading = true
        webView?.goBackOrForward(steps)
    }

    /**
     * Handles a long click on the page and delegates the URL to the
     * proper dialog if it is not null, otherwise, it tries to get the
     * URL using HitTestResult.
     *
     * @param url the url that should have been obtained from the WebView touch node
     * thingy, if it is null, this method tries to deal with it and find
     * a workaround.
     * @param text Text from the target Anchor
     * @param src Source from the target Image
     */
    private fun longClickPage(url: String?, text: String?, src: String?) {
        // The touch that triggered the long press (a real finger, or the cursor controller's
        // synthetic touch) is what populates the hit-test state; it is still current when
        // this runs.
        val result = webView?.hitTestResult

        // See: https://developer.android.com/reference/android/webkit/WebView#getHitTestResult()
        result?.extra?.let { extraUrl ->
            when (result.type) {
                WebView.HitTestResult.IMAGE_TYPE -> {
                    host.showLongPressMenu(null, extraUrl)
                }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    host.showLongPressMenu(url ?: "", extraUrl, text)
                }
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                    // Spec 021 B-07: the anchor's text travels with the
                    // URL (requestFocusNodeHref's "title") for "Copy
                    // link text".
                    host.showLongPressMenu(extraUrl, null, text)
                }
                // TODO: UNKNOWN_TYPE for JavaScript URLs do we really want to?
                // TODO: Handle other types such as phone, geo and email
                else -> Unit
            }
        }
    }

    /**
     * Determines whether or not the WebView can go
     * backward or if it as the end of its history.
     *
     * @return true if the WebView can go back, false otherwise.
     */
    fun canGoBack(): Boolean = webView?.canGoBack() == true

    /**
     * Determine whether or not the WebView can go
     * forward or if it is at the front of its history.
     *
     * @return true if it can go forward, false otherwise.
     */
    fun canGoForward(): Boolean = webView?.canGoForward() == true

    /**
     * Loads the URL in the WebView. If the proxy settings
     * are still initializing, then the URL will not load
     * as it is necessary to have the settings initialized
     * before a load occurs.
     *
     * SL: Funny enough this is hardly ever used only when opening new tba from intent apparently
     *
     * @param aUrl the non-null URL to attempt to load in
     * the WebView.
     * @param onLoadComplete optional callback to execute after the page finishes loading or is cancelled.
     * Will be executed once and then cleared automatically.
     */
    fun loadUrl(aUrl: String, onLoadComplete: (() -> Unit)? = null) {

        // Mark loading for the new page load so the stop button shows right away
        isLoading = true

        iTargetUrl = Uri.parse(aUrl)

        // Store the callback if provided
        onLoadCompleteCallback = onLoadComplete

        if (iTargetUrl.scheme == Schemes.Fulguris || iTargetUrl.scheme == Schemes.About) {
            //TODO: support more of our custom URLs?
            if (iTargetUrl.host == Hosts.Home) {
                loadHomePage()
            } else {
                // Bookmarks / history / downloads are the host's Compose
                // screens, not tabs: the host opens them and the tab stays.
                host.onSpecialUrl(aUrl)
            }
        } else {
            webView?.loadUrl(aUrl, requestHeaders)
        }
    }

    /**
     * Our render process crashed, we must destroy our WebView.
     */
    fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {

        // Defensive
        if (view != webView) {
            FulgurisLog.w("onRenderProcessGone: Not our WebView")
            // Still don't want to crash the app
            return true
        }

        // Refreeze our tab before destroying it's WebView
        // Tested that against Bookmarks page and it worked fine too
        latentTabInitializer = FreezableBundleInitializer(getModel())
        webView?.removeFromParent()
        destroyWebView()

        // The host shows the crashed state and re-selects the tab when
        // it was current — re-selecting recreates the WebView from the
        // frozen initializer above.
        host.onRenderProcessGone(this)

        // Needed I guess in case the current tab was using another render process
        host.onTabChanged(this)

        // We don't want to crash the app
        return true
    }


    /**
     * The OnTouchListener used by the WebView so we can get scroll
     * events. NeoDM's toolbar does not hide on scroll, so this only
     * requests focus and forwards the touch to the gesture detector.
     */
    private inner class TouchListener : OnTouchListener {

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View?, arg1: MotionEvent): Boolean {

            if (view == null) return false

            if (!view.hasFocus()) {
                view.requestFocus()
            }

            // Handle tool bar visibility upon fling gesture
            gestureDetector.onTouchEvent(arg1)

            return false
        }
    }

    /**
     * The SimpleOnGestureListener used by the [TouchListener].
     * Handles long press events so that we can capture them accurately.
     */
    private inner class CustomGestureListener(private val view: View) : SimpleOnGestureListener() {

        /**
         * Without this, onLongPress is not called when user is zooming using
         * two fingers, but is when using only one.
         *
         *
         * The required behaviour is to not trigger this when the user is
         * zooming, it shouldn't matter how much fingers the user's using.
         */
        private var canTriggerLongPress = true

        override fun onLongPress(e: MotionEvent) {
            if (canTriggerLongPress) {
                // Spec 021 A-03: only intercept long-presses the custom
                // menu handles (link / image). For plain text (and
                // phone / email / geo hits) the WebView's own native
                // long-press must run — it selects the word and shows
                // the floating action bar (Copy / Share / Select all).
                // Cancelling unconditionally (the old code) made text
                // selection impossible. The hit-test result is current
                // here: it is populated on touch-down, before the
                // ~500 ms long-press delay fires.
                if (shouldInterceptLongPress(webView?.hitTestResult?.type)) {
                    val msg = webViewHandler.obtainMessage()
                    msg.target = webViewHandler
                    webView?.requestFocusNodeHref(msg)
                    // We handle the long press ourselves (a custom dialog via requestFocusNodeHref),
                    // so cancel the WebView's own native long-press. Otherwise its renderer keeps
                    // an internal long-press/context-menu input state "active" (it fired the page's
                    // contextmenu but never showed/dismissed the native menu) and — after a couple of
                    // long presses on the same page — stops delivering *any* touch input to the page
                    // (even real hardware taps) until the page reloads. cancelLongPress() is exactly
                    // the documented API for "I handled the long press, don't also handle it".
                    // Regression: test_cursor_context_menu_repeated_long_press_touch_stays_clean.
                    webView?.cancelLongPress()
                }
                // Otherwise: no requestFocusNodeHref, no cancel — the
                // WebView's native long-press selects the text.
            }
        }

        /**
         * Is called when the user is swiping after the doubletap, which in our
         * case means that he is zooming.
         */
        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            canTriggerLongPress = false
            return false
        }

        /**
         * Is called when something is starting being pressed, always before
         * onLongPress.
         */
        override fun onShowPress(e: MotionEvent) {
            canTriggerLongPress = true
        }

        /**
         *
         */
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            host.onSingleTapUp(this@WebPageTab)
            return false
        }
    }

    /**
     * A Handler used to get the URL from a long click
     * event on the WebView. It does not hold a hard
     * reference to the WebView and therefore will not
     * leak it if the WebView is garbage collected.
     */
    private class WebViewHandler(view: WebPageTab) : Handler(Looper.getMainLooper()) {

        private val reference: WeakReference<WebPageTab> = WeakReference(view)

        override fun handleMessage(msg: Message) {
            super.handleMessage(msg)
            // Fetch message data: url, text, image source
            // See: https://developer.android.com/reference/android/webkit/WebView#requestFocusNodeHref(android.os.Message)
            val url = msg.data.getString("url")
            val title = msg.data.getString("title")
            val src = msg.data.getString("src")
            //
            reference.get()?.longClickPage(url,title,src)
        }
    }

    companion object {

        const val HEADER_REQUESTED_WITH = "X-Requested-With"
        private const val HEADER_DNT = "DNT"
        private const val HEADER_SAVEDATA = "Save-Data"
        private const val HEADER_GPC = "Sec-GPC"

        /**
         * The navigation-only fallback headers for WebViews without
         * the profile custom-header feature (spec 021 B-06). Pure so
         * it is unit-testable; the profile path sends the same three
         * headers via [WebPageTab.reapplyRequestHeaders].
         */
        fun fallbackPrivacyHeaders(dnt: Boolean, gpc: Boolean, saveData: Boolean): Map<String, String> =
            buildMap {
                if (dnt) put(HEADER_DNT, "1")
                if (gpc) put(HEADER_GPC, "1")
                if (saveData) put(HEADER_SAVEDATA, "on")
            }

        /**
         * Spec 021 A-03: whether a long-press is intercepted for the
         * custom link/image menu. Only link and image hit types are
         * intercepted (their menu is ours); every other type — plain
         * text (`UNKNOWN_TYPE`), phone, email, geo, or an unknown /
         * missing hit result — falls through to the WebView's native
         * long-press, which selects the text and shows the floating
         * action bar. Pure so it is unit-testable.
         */
        fun shouldInterceptLongPress(hitType: Int?): Boolean = when (hitType) {
            WebView.HitTestResult.IMAGE_TYPE,
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> true
            else -> false
        }

        /** Default text size offset: textZoom = browserTextSize + 50. */
        const val MIN_BROWSER_TEXT_SIZE = 50

        private val negativeColorArray = floatArrayOf(
            -1.0f, 0f, 0f, 0f, 255f, // red
            0f, -1.0f, 0f, 0f, 255f, // green
            0f, 0f, -1.0f, 0f, 255f, // blue
            0f, 0f, 0f, 1.0f, 0f // alpha
        )
        private val increaseContrastColorArray = floatArrayOf(
            2.0f, 0f, 0f, 0f, -160f, // red
            0f, 2.0f, 0f, 0f, -160f, // green
            0f, 0f, 2.0f, 0f, -160f, // blue
            0f, 0f, 0f, 1.0f, 0f // alpha
        )
    }
}
