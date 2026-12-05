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
import android.view.autofill.AutofillManager
import android.view.GestureDetector.SimpleOnGestureListener
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.collection.ArrayMap
import androidx.webkit.CustomHeader
import androidx.webkit.Profile
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.browser.TabModel
import com.dreamsofts.neodm.fulguris.browser.formatTabCreateFailureDetail
import com.dreamsofts.neodm.fulguris.documentstart.DocumentStartScripts
import com.dreamsofts.neodm.fulguris.documentstart.HideElementPickerBridge
import com.dreamsofts.neodm.fulguris.documentstart.HideElementPickerScript
import com.dreamsofts.neodm.fulguris.documentstart.JsBridge
import com.dreamsofts.neodm.fulguris.documentstart.JsBridgeDeps
import com.dreamsofts.neodm.fulguris.documentstart.MediaCaptureSink
import com.dreamsofts.neodm.fulguris.constant.Hosts
import com.dreamsofts.neodm.fulguris.constant.Schemes
import com.dreamsofts.neodm.fulguris.constant.Uris
import com.dreamsofts.neodm.fulguris.constant.WINDOWS_DESKTOP_USER_AGENT_PREFIX
import com.dreamsofts.neodm.fulguris.download.FulgurisDownloadListener
import com.dreamsofts.neodm.fulguris.extensions.ihs
import com.dreamsofts.neodm.fulguris.sw.ServiceWorkerDownloadBridge
import com.dreamsofts.neodm.fulguris.sw.SwBridgeDeps
import com.dreamsofts.neodm.fulguris.extensions.removeFromParent
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.isSupported
import com.dreamsofts.neodm.fulguris.pipeline.InMemoryRequestContextStore
import com.dreamsofts.neodm.fulguris.pipeline.RequestContextStore
import com.dreamsofts.neodm.fulguris.pipeline.TabResourceList
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.utils.isSpecialUrl
import com.dreamsofts.neodm.fulguris.utils.setUserAgentMetadataFromUa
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
    /** The §7 ad-block engine (spec 025 Batch C — the real three-engine AdBlock, via the host). */
    private val networkAdBlock: NetworkAdBlock,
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
     * Spec 025 H (§13): true when the tab's renderer DIED by
     * crashing (`RenderProcessGoneDetail.didCrash()`), false when the
     * system killed it (e.g. for memory). Set in
     * [onRenderProcessGone]; the host's didCrash() branch reads it
     * (killed + blank URL → silent remove; crashed → card).
     */
    var renderProcessCrashed: Boolean = false

    /**
     * Spec 025 H (§13): crash-loop protection — set when the user
     * retries a crashed tab (Reload from the crash card). The next
     * session save omits this tab, so a kill during the retried load
     * does not restore the crash-loop URL. Cleared when the tab's
     * next page finishes loading (the tab is healthy again).
     */
    var excludeFromSession: Boolean = false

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
     * The popup token recorded by the §3.4 POPUP_OVERRIDE
     * document-start script (spec 025 Batch C, §8; installed by
     * Batch D): the script calls
     * `prepareWindowOpen(pageUrl, url, features, isTop)` and the
     * token correlates the JS call with the native
     * `onCreateWindow`. [takePopupInfo] consumes it: one token per
     * `window.open`.
     */
    var popupInfo: PopupInfo? = null
        private set

    /** Records a popup token (called by the JS bridge, Batch D). */
    fun recordPopupInfo(info: PopupInfo) {
        popupInfo = info
    }

    /** Takes (consumes) the pending popup token, or null when there is none. */
    fun takePopupInfo(): PopupInfo? = popupInfo.also { popupInfo = null }

    /**
     * Clears the recorded popup token, but only when [token]
     * matches the recorded one (Batch D, §3.4 — the script calls
     * `clearWindowOpen(token)` in a finally after the original
     * `open` returns; the native side has usually already
     * consumed it via [takePopupInfo], so this is a cleanup for
     * the case where no native window was created).
     */
    fun clearPopupInfo(token: String) {
        if (popupInfo?.token == token) popupInfo = null
    }

    /**
     * The one-shot DISABLE_NEW_WINDOW veto (§8 step c): when true, the
     * next `onCreateWindow` is refused regardless of gesture or
     * policy. Set by the JS layer (Batch D) when the script detects a
     * policy-blocked `window.open`; consumed by the chrome client.
     * One-shot, not sticky.
     */
    @Volatile
    var disableNewWindow: Boolean = false

    /**
     * The JS-to-native bridge for this tab (spec 025 Batch D, §3):
     * the document-start scripts call it as `window._ndmBridge`.
     * Created in [createWebView] (after the client, so the
     * pipeline's [xhrConsumedTracker][com.dreamsofts.neodm.fulguris.pipeline.XhrConsumedTracker]
     * exists) and re-created with the WebView. Null before the
     * WebView exists.
     */
    var jsBridge: JsBridge? = null
        private set

    /**
     * The service-worker download bridge for this tab (spec 025
     * Batch E, §4): the page-side script fetches through the
     * worker and streams the body back in 32 KiB chunks. Created
     * in [createWebView] (after the client — the pipeline's step
     * 1 reads it live through
     * [com.dreamsofts.neodm.fulguris.view.WebPageClient]'s
     * `swProbe` lambda) and re-created with the WebView. Null
     * before the WebView exists, and null when the device's
     * System WebView lacks a required feature flag (then the
     * bridge simply does not exist — downloads fall back to the
     * normal path, and Debug logs record the missing bridge).
     */
    var serviceWorkerBridge: ServiceWorkerDownloadBridge? = null
        private set

    /**
     * The media-capture sink the bridge forwards `handleM3u8Url`
     * decisions to. NO_OP until Batch F wires the real sniffer.
     * Setting it swaps the bridge's sink live (no re-install
     * needed) — Batch F calls `tab.mediaCaptureSink = sink`.
     */
    @Volatile
    var mediaCaptureSink: MediaCaptureSink = MediaCaptureSink.NO_OP
        set(value) {
            field = value
            jsBridge?.mediaCaptureSink = value
        }

    /**
     * The last element the long-press script reported (§19), with
     * the time it was reported. [longClickPage] prefers this when
     * fresh (5 seconds), falling back to the `HitTestResult`.
     */
    data class LongPressElement(
        val href: String,
        val src: String,
        val text: String,
        val reportedAtMs: Long,
    )

    /** The last long-press element the script reported, or null. */
    @Volatile
    var lastLongPressElement: LongPressElement? = null
        private set

    /** Record a long-press element reported by the script (§19). */
    fun recordLongPressElement(href: String, src: String, text: String) {
        lastLongPressElement = LongPressElement(href, src, text, System.currentTimeMillis())
    }

    /**
     * The hide-element picker's bridge (spec 025 Batch D, §19):
     * `window._ndmPickerBridge`. Created on demand by
     * [startHideElementPicker]; the interface cannot be removed
     * from the WebView, so its [HideElementPickerBridge.active]
     * flag is the guard after the picker stops.
     */
    var hideElementPickerBridge: HideElementPickerBridge? = null
        private set

    /** True while the hide-element picker is running on this tab's page. */
    val isHideElementPickerActive: Boolean
        get() = hideElementPickerBridge?.active == true

    /**
     * Start the hide-element picker on this tab's page (§19): the
     * bridge is added (once) and the picker script is injected
     * into the live page. [onPicked] receives the picked element's
     * unique CSS selector; [onCancelled] fires on Escape. The
     * caller (the host) shows the confirm dialog that turns the
     * selector into a `domain##selector` manual rule.
     */
    fun startHideElementPicker(onPicked: (selector: String) -> Unit, onCancelled: () -> Unit = {}) {
        val view = webView ?: return
        val bridge = hideElementPickerBridge ?: HideElementPickerBridge(
            onPicked = { selector ->
                stopHideElementPicker()
                onPicked(selector)
            },
            onCancelled = {
                stopHideElementPicker()
                onCancelled()
            },
        ).also { hideElementPickerBridge = it }
        bridge.active = true
        // addJavascriptInterface is idempotent for the same name in
        // practice, but only add once — re-adding replaces the
        // object and drops the callbacks.
        if (!pickerBridgeAdded) {
            view.addJavascriptInterface(bridge, "_ndmPickerBridge")
            pickerBridgeAdded = true
        }
        view.evaluateJavascript(HideElementPickerScript.PICKER_SCRIPT, null)
    }

    /** Stop the hide-element picker (removes the script from the page). */
    fun stopHideElementPicker() {
        hideElementPickerBridge?.active = false
        webView?.evaluateJavascript(HideElementPickerScript.CLEANUP_SCRIPT, null)
    }

    /** True once the picker bridge has been added to this tab's WebView. */
    private var pickerBridgeAdded: Boolean = false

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

    /**
     * The URL of the last page that finished loading in this tab
     * (the committed page). Sim run 1 (S08): `WebView.url` reports
     * the pending navigation once a load starts, so it cannot tell
     * a committed page from a navigation still in flight — the
     * session save compares the target against this field instead
     * (see [pendingNavigationTarget]). Set at construction only
     * for a frozen tab carrying a restorable bundle, and from
     * `onPageFinished`'s fully-loaded path; never from
     * `onPageStarted` (that URL has not committed yet).
     */
    var committedUrl: String = ""
        internal set

    /**
     * Sim run 2 (S01–S05/S14/S15): the restore-only hand-off
     * signal (replaces the run-1 `referer == url` test, whose
     * premise was false — a typed file URL commits in the tab
     * BEFORE the download listener fires, so `referer == url`
     * for every fresh direct navigation, not just a restore).
     *
     * The URL this tab was restored to, or null when the tab was
     * NOT created from a saved session. Set once at construction
     * from the [FreezableBundleInitializer]'s model — the only
     * way a restored tab is created (`TabsManager.loadSession` /
     * `initializeTabs`, `restoreClosedTab`). A fresh tab (URL /
     * home / target=_blank initializer) has no restored URL.
     * (The render-process refreeze also stores a
     * `FreezableBundleInitializer`, but on the SAME tab object —
     * construction does not re-run, so it does not re-arm the
     * flag: a post-crash reload of a user-navigated tab offers
     * the editor again.)
     */
    val restoredUrl: String? =
        if (tabInitializer is FreezableBundleInitializer) {
            tabInitializer.url().takeIf { it.isNotEmpty() }
        } else {
            null
        }

    /**
     * Sim run 2 (S01–S05/S14/S15): true while this tab was
     * restored from a saved session and has had NO user
     * navigation since — i.e. the next download hand-off for
     * this tab is the restore reload itself and must be
     * suppressed (the S15 editor ambush). Cleared by the first
     * user navigation: [loadUrl] (omnibox, bookmark/history,
     * intent fallback, SSL-bypass proceed, reload) and
     * `WebPageClient.onPageStarted` for a URL other than
     * [restoredUrl] (link click, history, redirect — paths that
     * never go through [loadUrl]). The restore reload itself
     * never clears it: the thaw goes through the initializer
     * straight into the WebView (`restoreState` / `webView.
     * loadUrl`), never through [loadUrl], and its page start
     * carries the restored URL. A user reload of the restored
     * tab DOES clear it (an explicit user action — the editor
     * is offered again); a restore load that redirects to a
     * different URL also clears it at the redirect's page
     * start, so that reload offers the editor (the S15 case is
     * a direct URL, no redirect).
     */
    var restoredReloadPending: Boolean = restoredUrl != null

    /**
     * Sim run 1 (S08): the URL a kill mid-load must restore, or
     * null when no navigation is in flight to a new page. A
     * navigation is in flight while [isLoading] is true and its
     * target differs from the last committed page. The returned
     * target is persisted with NO WebView state bundle: the bundle
     * `WebView.saveState` captures mid-load holds the uncommitted
     * pending entry, and `restoreState` "succeeds" on it — the tab
     * comes back blank (the S08 tab restored to home) and the
     * `TabModel.url` fallback in the bundle initializer never
     * fires. Dropping the bundle makes the restore re-load the
     * target URL instead. A reload (target == committed page) and
     * a finished load keep the bundle, so committed-state restore
     * is unchanged.
     */
    private fun pendingNavigationTarget(): String? {
        if (!isLoading) return null
        val target = targetUrl.toString()
        if (target.isBlank() || target.isSpecialUrl()) return null
        if (target == committedUrl) return null
        return target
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
     *
     * Phone-failure audit (spec 025, 2026-12-03): the thaw — a frozen
     * tab builds its WebView here — can throw (a broken system
     * WebView throws in createWebView, a host hook throws), and the
     * old code let that throw propagate out of the setter, through
     * `TabsManager.tabChanged`, and kill the process on the restore
     * switch, with no tab ever opening. 1DM's rule (§12) is the
     * dialog, never a process death: a failed thaw is contained —
     * the partial WebView is destroyed, the frozen initializer is
     * KEPT so a later foreground retries the build, the failure is
     * recorded for the dialog's detail, and the setter returns
     * normally. The manager's `onTabChanged` sees the null WebView
     * and reports the dialog instead of dereferencing it.
     */
    var isForeground: Boolean = false
        set(aIsForeground) {
            field = aIsForeground
            if (isForeground) {
                // When frozen tab goes foreground we need to load its bundle in webView
                val initializer = latentTabInitializer
                if (initializer != null) {
                    try {
                        // Lazy creation of our WebView
                        createWebView()
                        // Load bundle in WebView
                        initializeContent(initializer)
                        // Discard tab initializer since we just consumed it
                        latentTabInitializer = null
                    } catch (ex: Throwable) {
                        FulgurisLog.e(ex, "Failed to thaw tab $id")
                        thawFailure = ex
                        // A half-built WebView is unusable — destroy
                        // it (best effort) so the next foreground
                        // rebuilds from scratch; the frozen
                        // initializer above stays, so the retry has
                        // something to restore from.
                        runCatching { webView?.autoDestruction() }
                        webView = null
                    }
                }
            } else {
                // A tab sent to the background is not so new anymore
                iIntent = null
            }
            host.onTabChanged(this)
        }

    /**
     * The thaw failure the last foreground attempt recorded, if any
     * — consumed by [takeThawFailureDetail] for the tab-creation
     * failure dialog (1DM §12: the dialog shows the error message +
     * exception class). Null when the last thaw succeeded or no
     * thaw was attempted.
     */
    private var thawFailure: Throwable? = null

    /**
     * The failure dialog's detail for the last failed thaw, or null
     * when nothing was recorded — consumed exactly once, so a later
     * null-WebView report (a tab destroyed without a thaw) falls
     * back to the generic detail instead of re-showing a stale one.
     */
    fun takeThawFailureDetail(): String? =
        thawFailure?.let { formatTabCreateFailureDetail(it) }.also { thawFailure = null }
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

    /**
     * The per-tab intercepted-resource list (spec 025 Batch B, §2
     * step 14 — 1DM's `LightningView.resourceList`): every
     * non-localhost response the pipeline sees is recorded here.
     * Batch F's sniffer/Grabber reads this list; its shape is
     * stable ([InterceptedResource]).
     */
    val resourceList = TabResourceList()

    /**
     * The per-tab referer + GET-header cache (spec 025 Batch B, §2
     * steps 16–17 — 1DM's `LightningView.referers` /
     * `urlHeadersCache`): the §9 download hand-off reuses the page's
     * headers/cookies from here.
     */
    val requestContext: RequestContextStore = InMemoryRequestContextStore()

    /**
     * 1DM's WebView settings, applied by [WebViewSettingsApplier]
     * (spec 025 Batch A). One applier per tab; [settingsTarget] is
     * the live adapter over this tab's WebView (see
     * [RealWebSettingsTarget]).
     */
    private val settingsApplier = WebViewSettingsApplier(prefs, domainSettings, isIncognito)
    private val settingsTarget = RealWebSettingsTarget()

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
            // E2E run 2 (F08): never read the URL off a destroyed
            // WebView — Chromium logs a warning and returns nothing
            // useful, and syncTabsToState calls this on every tab
            // switch. A dead/missing view falls back to the target
            // URL (the same fallback a null view already used).
            val view = webView
            return if (view == null ||
                (view is WebViewEx && view.isDestroyedView) ||
                view.url.isNullOrBlank() || view.url.isSpecialUrl()
            ) {
                iTargetUrl.toString()
            } else {
                view.url as String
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
        // Sim run 1 (S08): the tab starts committed to its initial
        // URL only when a frozen tab carries a restorable bundle
        // for it — a fresh tab (URL / home / target=_blank
        // initializer) and a target-only frozen model (no bundle:
        // saved mid-load, see [pendingNavigationTarget]) have
        // committed nothing yet, so a kill during their first load
        // must persist the target, not the empty bundle.
        committedUrl = if (tabInitializer is FreezableBundleInitializer &&
            tabInitializer.tabModel.webView != null
        ) {
            tabInitializer.url()
        } else {
            ""
        }

        if (tabInitializer !is FreezableBundleInitializer) {
            // Set the tab's mode fields BEFORE the WebView is
            // created: createWebView runs initializePreferences (the
            // applier), whose step 7 (colour mode) and step 11
            // (client hints) read these fields. With the old order
            // they saw the defaults (light / mobile) on the first
            // page and the UA/hints were stale until the next
            // navigation. The setters no-op without a WebView
            // (webView is still null here), so this is safe.
            desktopMode = domainSettings.desktopMode("")
            darkMode = domainSettings.darkMode("")
            // Create our WebView now
            //TODO: it looks like our special URLs don't get frozen for some reason
            // Bug A-1 (phone verdict #3, 2026-12-04): the platform
            // WebView can throw anywhere in the creation sequence
            // (the WebViewEx constructor, the settings tables, the
            // profile headers, the document-start install) and a
            // throw here used to escape the constructor and kill
            // the process. Contain it like the thaw path below:
            // record the failure, destroy the half-built view, keep
            // webView null. The manager's onTabChanged sees the
            // null view and reports the 1DM §12 dialog with this
            // detail instead of the process dying; the restore loop
            // drops such a tab the same way (TabsManager).
            try {
                createWebView()
            } catch (ex: Throwable) {
                FulgurisLog.e(ex, "Failed to create WebView for tab $id")
                thawFailure = ex
                runCatching { webView?.autoDestruction() }
                webView = null
            }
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
        // Lane A diagnostics (phone verdict #3 Bug A): one stage
        // line per creation boundary, via the host seam — the last
        // stage before a tab-load crash names where creation died.
        reportCreateStage("start")

        webPageClient = WebPageClient(this, host, prefs, domainSettings, networkAdBlock)
        // The WebView is built programmatically (the fork has no layouts).
        // Scrollbar colours are set in code below.
        webView = WebViewEx(context)
        reportCreateStage("client-built")
        webView?.apply {
            proxy = this@WebPageTab
            // Incognito profile binding (NeoDM adaptation): the
            // profile must be bound before anything loads, so it
            // happens here, at construction. The host no-ops when
            // multi-profile incognito is unavailable.
            if (isIncognito) {
                host.bindIncognitoProfile(this)
            }
            reportCreateStage("profile-bound")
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
        reportCreateStage("settings-applied")

        // Spec 025 Batch D (§3): the JS-to-native bridge + the
        // document-start scripts (installed once per WebView; they
        // persist across renderer crashes — the ScriptHandler is
        // tied to the WebView, not the renderer — so
        // reinitWebViewOnCrash needs no re-install).
        installDocumentStartScripts()
        reportCreateStage("doc-start-installed")

        // Spec 025 Batch E (§4): the service-worker download
        // bridge (installed once per WebView, next to the Batch D
        // scripts — its page script is itself a document-start
        // script, and its probe is the pipeline's step 1).
        installServiceWorkerBridge()
        reportCreateStage("sw-bridge-installed")

        // Spec 025 Batch F (§5): the WebView is ready — the host
        // wires the tab's media-capture sink (the sniffer) now, so
        // the bridge's `handleM3u8Url` decisions reach it from the
        // first navigation. The tab's sink setter propagates to a
        // live JsBridge, so this is safe even though the bridge was
        // constructed above with the (still NO_OP) field value.
        host.onTabWebViewCreated(this)
        reportCreateStage("created")

        // If search was active enable it again
        if (searchActive) {
            find(searchQuery)
        }
    }

    /**
     * Lane A diagnostics (phone verdict #3 Bug A): report one
     * [createWebView] stage boundary to the host seam (the host
     * logs it in NeoLog). Never throws — a failing stage logger
     * must never break tab creation. The URL host comes from the
     * tab's current URL (the target URL while the view is still
     * being built); never a full URL.
     */
    private fun reportCreateStage(stage: String) {
        runCatching {
            host.onTabCreateStage(id.toLong(), stage, currentUrlHost())
        }
    }

    /** The host of the tab's current URL, "-" when there is none (home / blank / malformed). */
    private fun currentUrlHost(): String = runCatching { Uri.parse(url).host }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: "-"

    /**
     * Install the Batch D document-start engine on this tab's
     * WebView (§3): the [JsBridge] as `window._ndmBridge`, the
     * combined script (all 7 bits — the per-site variation happens
     * inside each script's runtime mode check), and the long-press
     * capture script. When the device's System WebView does not
     * support `DOCUMENT_START_SCRIPT`, nothing is installed and
     * the features that depend on the scripts degrade to
     * intercept-only (logged — the host surfaces it in Debug logs
     * via [FulgurisHost.onDocumentStartUnsupported]).
     */
    private fun installDocumentStartScripts() {
        val view = webView ?: return
        val bridge = JsBridge(
            JsBridgeDeps(
                domainSettings = domainSettings,
                tabId = id.toString(),
                topUrlProvider = { url },
                xhrConsumedTracker = webPageClient.pipeline.xhrConsumed,
                networkAdBlock = networkAdBlock,
                mediaCaptureSink = mediaCaptureSink,
                // Spec 025 Batch F (§5): the per-site capture gate
                // (1DM's m9076, default true) and the Grabber's
                // providers, all routed through the host (the app
                // host delegates them to the sniffer).
                mediaCaptureEnabled = { pageUrl ->
                    val pageHost = runCatching { Uri.parse(pageUrl).host }.getOrNull()
                        ?: pageUrl
                    domainSettings.getCaptureResources(pageHost)
                },
                grabDownloadLinkProvider = { urls, flags -> host.grabDownloadLink(urls, flags) },
                genericVideoLinkProvider = { url -> host.getGenericVideoLink(url) },
                isUrlCapturedProvider = { url -> host.isUrlCaptured(url) },
                onBannerClick = { bannerJson -> host.onBannerClick(bannerJson) },
                onCloudflareChallenge = { challengeUrl, title ->
                    host.onCloudflareChallengeDetected(challengeUrl, title)
                },
                onPopupPrepared = { info ->
                    recordPopupInfo(info)
                    // §8 step c: the one-shot veto — set when the
                    // site may not open popups (the chrome client
                    // consumes it on the next onCreateWindow).
                    val pageHost = runCatching { Uri.parse(info.pageUrl).host }.getOrNull()
                        ?: info.pageUrl
                    if (!domainSettings.isPopupAllowed(pageHost)) {
                        disableNewWindow = true
                    }
                },
                onPopupCleared = { token -> clearPopupInfo(token) },
                onLongPressElement = { href, src, text ->
                    recordLongPressElement(href, src, text)
                },
            ),
        )
        jsBridge = bridge
        view.addJavascriptInterface(bridge, "_ndmBridge")
        val handler = DocumentStartScripts.installStaticDocumentStartScripts(view)
        if (handler == null) {
            host.onDocumentStartUnsupported()
        } else {
            documentStartHandler = handler
        }
        val longPressHandler = DocumentStartScripts.installLongPressCaptureScript(
            view,
            java.util.UUID.randomUUID().toString(),
        )
        if (longPressHandler == null) {
            host.onDocumentStartUnsupported()
        } else {
            longPressHandlerRef = longPressHandler
        }
    }

    /**
     * Install the Batch E service-worker download bridge on this
     * tab's WebView (§4): the bridge's page script fetches through
     * the worker and streams the body back in 32 KiB chunks, and
     * its probe is the pipeline's step 1 (the client reads this
     * field live). When the device's System WebView lacks a
     * required feature flag, nothing is installed and the field
     * stays null — downloads fall back to the normal path (the
     * host records the missing bridge in Debug logs, so an
     * "SW site doesn't download" report is diagnosable).
     */
    private fun installServiceWorkerBridge() {
        val view = webView ?: return
        // Phone-crash fix (owner order 2026-12-05 — "advanced logs
        // in the APK"): the bridge reports every non-String message
        // (payload type + decision) to the host, which logs it in
        // NeoLog — the phone Debug-logs export shows what the
        // bridge did instead of crashing.
        val bridge = ServiceWorkerDownloadBridge(
            SwBridgeDeps(onBridgeEvent = { detail ->
                runCatching { host.onSwBridgeMessage(this, detail) }
            }),
        )
        if (bridge.install(view)) {
            serviceWorkerBridge = bridge
        } else {
            host.onServiceWorkerBridgeUnsupported()
        }
    }

    /** The installed combined-script handler (remove it if the WebView is ever destroyed). */
    private var documentStartHandler: androidx.webkit.ScriptHandler? = null

    /** The installed long-press-script handler. */
    private var longPressHandlerRef: androidx.webkit.ScriptHandler? = null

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
        webView?.settings ?: return

        webPageClient.updatePreferences()

        // The 20-step 1DM order (spec 025 Batch A): the applier
        // applies the headers, UA, JavaScript, images, text zoom,
        // third-party cookies and the rest for the tab's current
        // URL. Safe Browsing is a NeoDM extra outside the 20 steps
        // and stays here, as does the layer type.
        settingsApplier.applyPreferences(settingsTarget, url, reload = false)
        reapplySafeBrowsing()
        layerType = prefs.layerType
    }

    /**
     * Re-applies the per-site settings for [url] (navigation /
     * back-forward / crash re-init): the per-site UA switch first
     * (step 11's hints are computed from the final UA), then the
     * 20 steps for the URL (reload=false). No-op without a WebView.
     */
    fun applyPerSiteSettingsForNavigation(url: String) {
        if (webView == null) return
        settingsApplier.applyUserAgentForUrl(settingsTarget, url)
        settingsApplier.applyPreferences(settingsTarget, url, reload = false)
    }

    /**
     * Crash recovery (1DM's `reinitWebViewOnCrash`, spec 025 Batch
     * A): re-runs the settings init for [url] on the live WebView
     * and reloads it. The clients / download listener / JSInterface
     * are already attached — only the settings + URL are
     * re-applied. A frozen tab (no WebView) is a no-op: its thaw
     * recreates the WebView from the frozen initializer, which runs
     * the same init. The host calls this from Reload when the crash
     * card is showing for a live WebView.
     */
    fun reinitWebViewOnCrash(url: String) {
        if (webView == null) return
        settingsApplier.applyBaseSettings(settingsTarget)
        applyPerSiteSettingsForNavigation(url)
        loadUrl(url)
    }

    /**
     * Re-applies the outgoing request headers from the current prefs
     * (spec 021 B-06) — the host calls this when Data saver, DNT or
     * GPC changes, so the toggle takes effect without recreating the
     * tab. The headers only reach the page on the next navigation, so
     * the host reloads the tab after calling this. The map is the
     * applier's (spec 025 Batch A, steps 3–5 + GPC + step-11 hints);
     * the target applies it the NeoDM way (profile custom headers
     * when the WebView supports them, the navigation map otherwise).
     */
    fun reapplyRequestHeaders() {
        settingsTarget.syncHeaders(
            settingsApplier.computeRequestHeaders(userAgent, desktopMode),
        )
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
     * The table is the applier's (spec 025 Batch A, 1DM's
     * `initializeSettings`); the only NeoDM extra is
     * `setNeedInitialFocus(false)` (Fulguris #82: CTRL+TAB must not
     * scroll to top), which is not part of 1DM's table.
     */
    @SuppressLint("NewApi")
    private fun WebView.initializeSettings() {
        settingsApplier.applyBaseSettings(settingsTarget)
        // Needed to prevent CTRL+TAB to scroll back to top of the page
        // See: https://github.com/Slion/Fulguris/issues/82
        // (WebSettings, not WebView — the method lives on the settings.)
        settings.setNeedInitialFocus(false)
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
            // Gap fix 2026-12-03 (A11): the metadata is rebuilt
            // from the UA being set (see applyUserAgentMetadata) —
            // the old reduced-hints call hardcoded Android 10 /
            // model "K" and ignored the UA.
            settings.setUserAgentMetadataFromUa(prefs.userAgent, desktopMode)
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
     * The tab's persistable model. A navigation in flight to a new
     * page (see [pendingNavigationTarget]) persists its target URL
     * with no WebView state, so a kill at any point in the load
     * restores the tab by re-loading that URL; every other state
     * persists exactly as before.
     */
    fun getModel(): TabModel {
        val pendingTarget = pendingNavigationTarget()
        return if (pendingTarget != null) {
            TabModel(pendingTarget, title, desktopMode, darkMode, favicon, searchQuery, searchActive, null)
        } else {
            TabModel(url, title, desktopMode, darkMode, favicon, searchQuery, searchActive, webViewState())
        }
    }

    /**
     * Save the state of this tab and return it as a [Bundle].
     */
    fun saveState(): Bundle {
        // Phone-failure audit (spec 025, 2026-12-03): the session
        // save runs on the navigation path (openOrLoadUrl →
        // syncTabsToState → saveState), so a tab whose WebView state
        // cannot be saved must not kill the navigation that
        // triggered it. The fallback persists the URL/title/mode
        // with no WebView state — the tab restores by re-loading its
        // URL instead of restoring its bundle.
        return try {
            getModel().toBundle()
        } catch (ex: Exception) {
            FulgurisLog.w(ex, "saveState: full state failed, persisting URL only for $url")
            runCatching {
                TabModel(pendingNavigationTarget() ?: url, title, desktopMode, darkMode, favicon, searchQuery, searchActive, null)
                    .toBundle()
            }.getOrElse {
                Bundle(ClassLoader.getSystemClassLoader()).apply {
                    putString(TabModel.URL_KEY, pendingNavigationTarget() ?: url)
                    putString(TabModel.TAB_TITLE_KEY, title)
                }
            }
        }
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
            // A reload re-runs the 20-step preferences (step 10
            // fires: the UA is re-set from the per-site resolution)
            // before the page is re-requested. The URL is passed
            // as null (gap fix 2026-12-03, A2): 1DM's
            // `initializePreferences` takes the GLOBAL block-images
            // branch on reload ONLY when no explicit URL is given
            // (an explicit URL always wins the per-site branch, so
            // passing it made the reload branch dead). The
            // effective URL still falls back to the tab's current
            // URL for the other steps. The `loadUrl` below must
            // NOT re-apply the settings (its non-reload apply
            // would undo the reload branch) — hence
            // `applySettings = false`.
            settingsApplier.applyPreferences(settingsTarget, url = null, reload = true)

            if (!aForce) {
                loadUrl(url, applySettings = false)
            } else {
                // Store original cache mode
                val originalCacheMode = wv.settings.cacheMode

                // Temporarily disable cache to force fresh reload
                wv.settings.cacheMode = WebSettings.LOAD_NO_CACHE

                // Handle the case where we display error page for instance
                // Pass callback to restore cache mode after load completes OR is cancelled
                loadUrl(url, applySettings = false) {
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
        serviceWorkerBridge?.destroy()
        serviceWorkerBridge = null
        // Audit D3: the tab is gone — its per-URL SSL state
        // (error list + one-time bypasses) dies with it, so a
        // rebuilt tab never inherits a stale "Invalid" or a spent
        // bypass from the dead WebView's client.
        if (::webPageClient.isInitialized) webPageClient.clearSslErrorState()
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
        webView?.let { wv ->
            val list = wv.copyBackForwardList()
            applySettingsForHistoryIndex(list.currentIndex - 1)
            wv.goBack()
        }
    }

    /**
     * Tell the WebView to navigate forwards
     * in its history to the next page.
     */
    fun goForward() {
        // History navigation may not fire onPageStarted (notably YouTube.com), so mark
        // loading here to show the stop button right away.
        isLoading = true
        webView?.let { wv ->
            val list = wv.copyBackForwardList()
            applySettingsForHistoryIndex(list.currentIndex + 1)
            wv.goForward()
        }
    }

    /**
     * Re-applies the per-site settings for the history entry at
     * [targetIndex] (1DM's `setBackPressed` / `setForwardPressed`
     * → `setWebViewSettingsOnBackOrForwardPress` with the
     * previous/next URL). Runs before the navigation because
     * history navigation may not fire onPageStarted; when it does
     * fire, the applier runs again (idempotent). Out-of-range
     * indices are a no-op.
     */
    private fun applySettingsForHistoryIndex(targetIndex: Int) {
        val list = webView?.copyBackForwardList() ?: return
        if (targetIndex < 0 || targetIndex >= list.size) return
        val targetUrl = list.getItemAtIndex(targetIndex)?.url ?: return
        // Sim run 1 (S08): a history step is a navigation too —
        // record its target the same way `loadUrl` records its own,
        // so a kill mid-history-navigation restores the stepped-to
        // URL instead of the stale bundle (see
        // [pendingNavigationTarget]). `onPageStarted` re-records it
        // when the step fires, so this is only the early record.
        iTargetUrl = Uri.parse(targetUrl)
        applyPerSiteSettingsForNavigation(targetUrl)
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
        webView?.let { wv ->
            val list = wv.copyBackForwardList()
            applySettingsForHistoryIndex(list.currentIndex + steps)
            wv.goBackOrForward(steps)
        }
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
        // Spec 025 Batch D (§19): the long-press script reports
        // the target element's (href, src, text) — prefer it when
        // fresh (5 s), because it knows the element the finger was
        // on, while the hit test only knows the WebView's node.
        val fresh = lastLongPressElement?.takeIf {
            System.currentTimeMillis() - it.reportedAtMs <= LONG_PRESS_ELEMENT_FRESH_MS
        }
        if (fresh != null && (fresh.href.isNotBlank() || fresh.src.isNotBlank())) {
            if (fresh.src.isNotBlank()) {
                host.showLongPressMenu(
                    fresh.href.ifBlank { null },
                    fresh.src,
                    fresh.text.ifBlank { text },
                )
            } else {
                host.showLongPressMenu(fresh.href, null, fresh.text.ifBlank { text })
            }
            return
        }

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
    /**
     * E2E run 2 (F08): the tab's WebView must be alive before a
     * load. A new tab's view was destroyed between creation and
     * the omnibox submit — the old tab's Compose disposal
     * unregistered the host's *current* view (the new tab's) and
     * destroyed it as "stale" — and `loadUrl` silently dropped
     * the navigation into the dead view. True when the view is
     * live after this call. A missing/destroyed view is rebuilt
     * (a frozen tab thaws from its bundle, exactly like the
     * foreground setter; a live tab rebuilds its view in place —
     * the per-site settings are re-applied by [loadUrl] before
     * the load, so the rebuilt view loads with the right UA and
     * headers). The dead view itself is never touched again (no
     * listener/view call on it — those only log warnings); its
     * bridge is destroyed and its download listener dropped.
     */
    private fun ensureLiveWebView(url: String): Boolean {
        val view = webView
        if (view != null && !(view is WebViewEx && view.isDestroyedView)) return true
        FulgurisLog.e(
            "Tab $id: WebView was ${if (view == null) "missing" else "destroyed"} — " +
                "rebuilding before loading $url",
        )
        runCatching { serviceWorkerBridge?.destroy() }
        serviceWorkerBridge = null
        downloadListener = null
        webView = null
        return runCatching {
            val initializer = latentTabInitializer
            if (initializer != null) {
                createWebView()
                initializeContent(initializer)
                latentTabInitializer = null
            } else {
                createWebView()
            }
            val rebuilt = webView
            rebuilt != null && !(rebuilt is WebViewEx && rebuilt.isDestroyedView)
        }.onFailure { ex ->
            FulgurisLog.e(ex, "Tab $id: WebView rebuild failed for $url")
            runCatching { serviceWorkerBridge?.destroy() }
            serviceWorkerBridge = null
            downloadListener = null
            webView = null
        }.getOrDefault(false)
    }

    /**
     * Load [aUrl] in this tab's WebView. [applySettings] applies
     * the per-site settings for the URL first (gap fix 2026-12-03,
     * A1): the first request of a navigation must already carry
     * the site's UA / headers — 1DM applies them in
     * `shouldOverrideUrlLoading` (`setUserAgentAndWebViewSettings-
     * BasedOnSiteSettings`) and in `loadUrl` before the load, not
     * at `onPageStarted`. [reload] passes false: it already
     * applied the reload branch (A2) and a second, non-reload
     * apply would undo it. Special URLs (home / host screens)
     * never reach the WebView, so no settings are applied for them.
     */
    fun loadUrl(aUrl: String, applySettings: Boolean = true, onLoadComplete: (() -> Unit)? = null) {

        // Sim run 2 (S01–S05/S14/S15): any load through here is
        // a user-initiated navigation (omnibox submit, bookmark /
        // history open, intent fallback, SSL-bypass proceed,
        // reload) — the restore reload is over, so the hand-off
        // suppression arms off. The restore itself never calls
        // this: it goes through the initializer straight into the
        // WebView (`TabInitializer.initialize` → `restoreState` /
        // `webView.loadUrl`), so the flag survives the thaw.
        restoredReloadPending = false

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
            // E2E run 2 (F08): never load into a dead view — a
            // destroyed (or missing) WebView is rebuilt first, so
            // the navigation is never silently dropped. A rebuild
            // that fails keeps the previous state and surfaces the
            // failure (error log + toast) instead of a quiet no-op.
            if (!ensureLiveWebView(aUrl)) {
                isLoading = false
                host.showMessage("Could not open the page — the tab could not be restored")
                return
            }
            // Phone-failure audit (spec 025, 2026-12-03): this is the
            // search-submit path (omnibox → openOrLoadUrl → here), and
            // both calls below used to run unguarded on the main
            // thread — a throw in the per-site settings application
            // (WebSettings / profile-header calls on the device's
            // System WebView) or in the platform loadUrl killed the
            // app the moment the owner searched, before onPageStarted
            // could re-arm the crash marker and before any tab
            // opened. 1DM applies the same per-site settings before
            // the load, but NeoDM's settings path additionally runs
            // the profile custom-header sync + Sec-CH-UA hints —
            // platform calls 1DM never makes. Fail-open: a throwing
            // settings step is logged and the load still goes out
            // with the current settings; a throwing load is logged
            // and the tab keeps its previous state.
            if (applySettings) {
                runCatching { applyPerSiteSettingsForNavigation(aUrl) }
                    .onFailure { FulgurisLog.e(it, "loadUrl: per-site settings failed open for $aUrl") }
            }
            runCatching { webView?.loadUrl(aUrl, requestHeaders) }
                .onFailure { FulgurisLog.e(it, "loadUrl: WebView.loadUrl failed open for $aUrl") }
        }
    }

    /**
     * Our render process crashed, we must destroy our WebView.
     *
     * Audit B3 (2026-12-03): 1DM's `onRenderProcessGone` gets the
     * tab's EWebView and returns `false` when it is null — there is
     * no live view to refreeze or destroy, so the crash is not
     * ours to handle. A null [view] (a stale platform callback)
     * returns false the same way. Only a live view for THIS tab
     * takes the refreeze + host-notify path below.
     */
    fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail): Boolean {

        // Audit B3: no live EWebView → return false (1DM step 2).
        // The view that died is not this tab's live WebView (the
        // tab is frozen / already destroyed) — nothing to refreeze.
        val liveView = webView
        if (view == null || liveView == null) {
            FulgurisLog.w("onRenderProcessGone: no live WebView for this tab (view null=${view == null})")
            return false
        }

        // Defensive
        if (view != liveView) {
            // Spec 025 H (§13): a stale renderer (not the tab's live
            // WebView — e.g. a previous incarnation's view whose
            // renderer died after a rebuild) is destroyed silently;
            // there is nothing to refreeze and no card to show.
            FulgurisLog.w("onRenderProcessGone: Not our WebView")
            runCatching { view.destroy() }
            // Still don't want to crash the app
            return true
        }

        // Spec 025 H (§13): the host's didCrash() branch reads this
        // — true when the renderer crashed, false when the system
        // killed it (e.g. for memory).
        renderProcessCrashed = detail.didCrash()

        // Audit B4 (2026-12-03): 1DM's crash log tags — the killed
        // (recovered) path logs "Killed but recovered", the crashed
        // path logs "WebViewCrash-<tab id>". Both surface in Debug
        // logs, so a crash report names which branch fired.
        if (detail.didCrash()) {
            FulgurisLog.tag("WebViewCrash-$id").e("Renderer crashed for tab $id (url=$url)")
        } else {
            FulgurisLog.tag("Killed but recovered").i("Renderer killed for tab $id — tab refrozen for reload (url=$url)")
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

    /**
     * The live [WebSettingsTarget] for this tab (spec 025 Batch A).
     * Every call reads the tab's current WebView, so a thawed /
     * recreated WebView is picked up; a null WebView no-ops (the
     * applier's callers guard on it, and the header sync returns
     * early). The desktop UA is the same dynamic string the
     * `desktopMode` setter builds, so the two paths never disagree.
     *
     * Header sync: outgoing request headers are set at the profile
     * level (DNT, Save-Data and X-Requested-With alike) so they
     * cover every request in the profile — navigations, XHR/fetch,
     * subresources, popups — and, crucially, so the requestHeaders
     * map stays EMPTY: re-issuing loadUrl(url, headers) for a
     * navigation in flight (WebPageClient.shouldStopUrlLoading) is
     * what broke the page history (#414 / #743). The map is only
     * used as a fallback on WebViews that lack the profile
     * custom-header feature. XRW is intentionally NOT in the
     * fallback map — the map path is what broke page history and
     * the feature is unsupported on those WebViews anyway.
     *
     * The WebView deliberately adds "X-Requested-With: <package
     * name>" to every request and there is no API to remove the
     * header — the old REQUESTED_WITH_HEADER_ALLOW_LIST is a dead
     * no-op since the XRW origin trial ended. An empty-valued
     * custom header preempts the package-name injection (which
     * skips the header if already present), so every request in
     * the profile goes out with an empty value instead of the
     * package name.
     */
    // Spec 022 (L-10): RequiresFeature is a false positive — the
    // profile calls below run only inside the isFeatureSupported
    // guard (CUSTOM_REQUEST_HEADERS + MULTI_PROFILE); lint cannot see
    // through the guard.
    @Suppress("RequiresFeature")
    private inner class RealWebSettingsTarget : WebSettingsTarget {
        private val settings: WebSettings? get() = webView?.settings

        override fun setMediaPlaybackRequiresUserGesture(value: Boolean) {
            settings?.mediaPlaybackRequiresUserGesture = value
        }

        override fun setMixedContentMode(mode: Int) {
            settings?.mixedContentMode = mode
        }

        override fun setDomStorageEnabled(value: Boolean) {
            settings?.domStorageEnabled = value
        }

        override fun setDatabaseEnabled(value: Boolean) {
            settings?.databaseEnabled = value
        }

        override fun setCacheMode(mode: Int) {
            settings?.cacheMode = mode
        }

        override fun setSupportZoom(value: Boolean) {
            settings?.setSupportZoom(value)
        }

        override fun setBuiltInZoomControls(value: Boolean) {
            settings?.builtInZoomControls = value
        }

        override fun setDisplayZoomControls(value: Boolean) {
            settings?.displayZoomControls = value
        }

        override fun setAllowContentAccess(value: Boolean) {
            settings?.allowContentAccess = value
        }

        override fun setAllowFileAccess(value: Boolean) {
            settings?.allowFileAccess = value
        }

        override fun setAllowFileAccessFromFileURLs(value: Boolean) {
            settings?.allowFileAccessFromFileURLs = value
        }

        override fun setAllowUniversalAccessFromFileURLs(value: Boolean) {
            settings?.allowUniversalAccessFromFileURLs = value
        }

        override fun setSystemAutofillEnabled(value: Boolean) {
            // 1DM's EWebView.setSystemAutofillEnabled (step 2):
            // the flag is the view's autofill importance (AUTO when
            // on, NO + exclude-descendants when off); turning it off
            // also cancels any in-flight autofill session.
            val view = webView ?: return
            view.importantForAutofill =
                if (value) View.IMPORTANT_FOR_AUTOFILL_AUTO
                else View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (!value) {
                view.context.getSystemService(AutofillManager::class.java)?.cancel()
            }
        }

        override fun setDefaultTextEncodingName(value: String) {
            settings?.defaultTextEncodingName = value
        }

        override fun applyColorMode() {
            // The old initializePreferences order: the rendering
            // mode first, then dark mode (whose fallback may
            // override the rendering mode).
            setColorMode(prefs.renderingMode)
            applyDarkMode()
        }

        override fun setGeolocationEnabled(value: Boolean) {
            settings?.setGeolocationEnabled(value)
        }

        override fun setSaveFormData(value: Boolean) {
            settings?.saveFormData = value
        }

        override fun setJavaScriptEnabled(value: Boolean) {
            settings?.javaScriptEnabled = value
        }

        override fun setJavaScriptCanOpenWindowsAutomatically(value: Boolean) {
            settings?.javaScriptCanOpenWindowsAutomatically = value
        }

        override fun setLayoutAlgorithm(algorithm: WebSettings.LayoutAlgorithm) {
            settings?.layoutAlgorithm = algorithm
        }

        override fun setLoadsImagesAutomatically(value: Boolean) {
            settings?.loadsImagesAutomatically = value
        }

        override fun setSupportMultipleWindows(value: Boolean) {
            settings?.setSupportMultipleWindows(value)
        }

        override fun setUseWideViewPort(value: Boolean) {
            settings?.useWideViewPort = value
        }

        override fun setLoadWithOverviewMode(value: Boolean) {
            settings?.loadWithOverviewMode = value
        }

        override fun setTextZoom(value: Int) {
            settings?.textZoom = value
        }

        override fun setAcceptThirdPartyCookies(value: Boolean) {
            webView?.let { CookieManager.getInstance().setAcceptThirdPartyCookies(it, value) }
        }

        override val currentUserAgent: String get() = userAgent

        override val mobileUserAgent: String get() = prefs.userAgent

        override val desktopUserAgent: String
            get() = WINDOWS_DESKTOP_USER_AGENT_PREFIX + webViewEngineVersionDesktop(application)

        override fun setUserAgentString(value: String) {
            settings?.userAgentString = value
        }

        override fun applyUserAgentMetadata() {
            // Gap fix 2026-12-03 (A11): this used to call only
            // `setReducedClientHints()`, which hardcodes Android 10
            // / model "K" / bitness 0 and ignores the tab's actual
            // UA entirely. 1DM's `applyUserAgentMetadata` builds
            // the metadata FROM the UA (Chromium version, platform,
            // Wow64, platform version, architecture, model,
            // bitness) + the desktop flag, and applies it via
            // `WebSettingsCompat.setUserAgentMetadata` — feature-
            // gated, in try/catch, and a no-op when the build
            // returns null. That is what happens now; the reduced
            // helper stays for callers that explicitly want it.
            // Best-effort (1DM's applyUserAgentMetadata is
            // try/catch): the metadata call can throw on an old
            // WebView, and must never kill the tab.
            runCatching {
                settings?.setUserAgentMetadataFromUa(userAgent, desktopMode)
            }.onFailure { FulgurisLog.w(it, "applyUserAgentMetadata: user-agent metadata failed") }
        }

        override val isDesktopMode: Boolean get() = desktopMode

        override val currentUrl: String get() = url

        override val modifiesHeaders: Boolean get() = requestHeaders.isNotEmpty()

        override fun syncHeaders(headers: Map<String, String>) {
            val view = webView ?: return
            if (WebViewFeature.isFeatureSupported(WebViewFeature.CUSTOM_REQUEST_HEADERS) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
            ) {
                // Bug A-1 (phone verdict #3, 2026-12-04): the
                // getProfile / addCustomHeader path is NeoDM-only —
                // 1DM has no equivalent (it uses a request-headers
                // map) — and is unproven on this device/WebView;
                // the feature check can lie. A throw here degrades
                // to the navigation-map fallback (the unsupported
                // branch below), never a crash: the headers still
                // ride the next loadUrl, just not every subresource.
                // One bad header must not abort the rest either.
                val profileApplied = runCatching {
                    val profile = WebViewCompat.getProfile(view)
                    for ((name, value) in headers) {
                        runCatching { setProfileHeader(profile, name, value, true) }
                            .onFailure { FulgurisLog.w(it, "syncHeaders: header $name failed") }
                    }
                    for (name in WebViewSettingsApplier.MANAGED_REQUEST_HEADERS - headers.keys) {
                        runCatching { setProfileHeader(profile, name, "", false) }
                            .onFailure { FulgurisLog.w(it, "syncHeaders: clearing header $name failed") }
                    }
                }.onFailure {
                    FulgurisLog.e(it, "syncHeaders: profile headers failed — falling back to navigation headers")
                }.isSuccess
                if (!profileApplied) {
                    requestHeaders.clear()
                    requestHeaders.putAll(headers.filterKeys { it != HEADER_REQUESTED_WITH })
                    return
                }
                requestHeaders.clear()
            } else {
                // Fallback for WebViews without the custom-header
                // feature: navigation-only headers via the loadUrl
                // map. XRW is intentionally NOT set here.
                requestHeaders.clear()
                requestHeaders.putAll(headers.filterKeys { it != HEADER_REQUESTED_WITH })
            }
        }
    }

    companion object {

        const val HEADER_REQUESTED_WITH = "X-Requested-With"

        /** How fresh a script-reported long-press element must be to win over the hit test (5 s, Batch D §19). */
        const val LONG_PRESS_ELEMENT_FRESH_MS = 5_000L

        /**
         * The navigation-only fallback headers for WebViews without
         * the profile custom-header feature (spec 021 B-06). Pure so
         * it is unit-testable; the profile-header path sends the same
         * headers (plus XRW and the Sec-CH-UA hints) via the
         * applier's [WebViewSettingsApplier.computeRequestHeaders].
         * This delegates there for the DNT/GPC/Save-Data subset
         * (no XRW management, no UA → no hints).
         *
         * Spec 025 Batch A: the Save-Data value is `1` (1DM's
         * value), not NeoDM's old `on`.
         */
        fun fallbackPrivacyHeaders(dnt: Boolean, gpc: Boolean, saveData: Boolean): Map<String, String> =
            WebViewSettingsApplier.computeRequestHeaders(
                dnt = dnt,
                saveData = saveData,
                gpc = gpc,
                removeIdentifying = false,
                configuredIdentity = null,
                userAgent = "",
                defaultUserAgent = "",
                isDesktop = false,
            )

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

        /** Default text size offset: textZoom = browserTextSize + 50 (kept for callers). */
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

/**
 * The popup token (spec 025 Batch C, §8): what the §3.4
 * POPUP_OVERRIDE document-start script records for one `window.open`
 * call (`JSInterface.prepareWindowOpen(pageUrl, url, features,
 * isTop)`). The native `onCreateWindow` takes it from the tab and
 * the notice shows [url] (the popup's URL) when it is known.
 */
data class PopupInfo(
    /** The page that opened the popup. */
    val pageUrl: String,
    /** The popup's URL (null when the script did not know it). */
    val url: String?,
    /** The `window.open` features string. */
    val features: String?,
    /** True when the popup opens in the top frame. */
    val isTop: Boolean,
    /**
     * The `prepareWindowOpen` token (spec 025 Batch D, §3.4/§8):
     * correlates the JS call with the native `onCreateWindow`.
     * Null for infos recorded without a token (the pre-Batch-D
     * fallback path).
     */
    val token: String? = null,
)
