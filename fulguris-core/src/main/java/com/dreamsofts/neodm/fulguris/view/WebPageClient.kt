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
 * - No Activity, no Hilt entry point: the constructor takes the tab,
 *   the host, the core prefs, the per-domain settings and the
 *   ad-blocker directly. Everything Activity-shaped (dialogs,
 *   snackbars, permission requests, app launching) goes through the
 *   host; the core never shows UI itself.
 * - `AbpBlockerManager` (the vendored Yuzu engine) is NOT forked:
 *   the injected [NetworkAdBlock] is NeoDM's own three-engine
 *   AdBlock (spec 025 Batch C), behind the §7 seam.
 * - The network engine (`NetworkEngineManager`) is dropped: requests
 *   the ad-blocker does not answer fall through to the WebView.
 * - Userscript installation / injection is dropped (not a NeoDM
 *   feature; extensions are out of scope for the fork).
 * - The HTML home/bookmark/history/download page factories are gone:
 *   special URLs are answered by the host (`onSpecialUrl`), and the
 *   home tab stays blank for the host's Compose NTP.
 * - Per-domain settings come from [DomainSettings] for the navigated
 *   host (`currentDomain`), not from a `DomainPreferences` object.
 *   "Don't ask again" choices are recorded with `setDomainOverride`.
 * - `pageRequests` tracking and console-message collection are
 *   dropped (Fulguris dev-console UI; NeoDM has none). The media
 *   sniffer is the host's `onPageResource` hook, called AFTER the
 *   ad-blocker so blocked requests never reach it.
 * - The SSL / HTTP-auth / form-resubmission / app-launch dialogs are
 *   host calls with the same semantics (including the "don't ask
 *   again" persistence for SSL and app-launch).
 * - The error-page theming is kept, with NeoDM's fixed theme colours
 *   (cream surface, ink text) and the core's `ic_web` drawable.
 * - The geolocation-permission reset (`resetLocationPermissionIfNeeded`)
 *   is a host responsibility: the host clears the stored WebView grant
 *   for the origin when the Android permission is missing, inside its
 *   `showGeolocationDialog` implementation.
 * - The `BuildConfig.DEBUG` extra SSL line is dropped (the core has no
 *   BuildConfig).
 */

package com.dreamsofts.neodm.fulguris.view

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.util.Base64
import android.view.KeyEvent
import android.webkit.ClientCertRequest
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.SurrogateResponses
import com.dreamsofts.neodm.fulguris.adblock.hostOf
import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier
import com.dreamsofts.neodm.fulguris.documentstart.WebResourceRelay
import com.dreamsofts.neodm.fulguris.extensions.ihs
import com.dreamsofts.neodm.fulguris.js.JsScripts
import com.dreamsofts.neodm.fulguris.pipeline.DocumentGeneration
import com.dreamsofts.neodm.fulguris.pipeline.MainFrameNavigationHook
import com.dreamsofts.neodm.fulguris.pipeline.NoOpMainFrameNavigationHook
import com.dreamsofts.neodm.fulguris.pipeline.ReportedResourceHints
import com.dreamsofts.neodm.fulguris.pipeline.RequestPipeline
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.utils.htmlColor
import com.dreamsofts.neodm.fulguris.utils.intentForUrl
import com.dreamsofts.neodm.fulguris.utils.isScheme
import com.dreamsofts.neodm.fulguris.utils.isSpecialUrl
import com.dreamsofts.neodm.fulguris.utils.isSpecializedFor
import com.dreamsofts.neodm.fulguris.utils.startActivityWithFallback
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * We have one instance of this per [WebView] and our [WebPageTab] also as a reference to it.
 *
 * Page load events sequence tested against slions.net:
 * - [shouldOverrideUrlLoading] when applicable
 * - [shouldInterceptRequest]
 * - [onLoadResource] - For the page URL is called first
 * - [onPageStarted]  - Not called if interrupted before the first main frame resource completed
 * - [shouldInterceptRequest] For each resources
 * - [onLoadResource] - For each resources
 * - [onPageFinished] - Also called when cancelled - can be called even though onPageStarted was not called - YouTube can call it multiple times
 * - [shouldInterceptRequest] - Can still occur after onPageFinished even if load was cancelled
 * - [onLoadResource] - Can still occur after onPageFinished even if load was cancelled
 *
 */
class WebPageClient(
    private val webPageTab: WebPageTab,
    private val host: FulgurisHost,
    private val prefs: FulgurisCorePreferences,
    private val domainSettings: DomainSettings,
    /** The §7 ad-block engine (spec 025 Batch C — the real three-engine AdBlock, via the host). */
    private val networkAdBlock: NetworkAdBlock,
) : WebViewClient() {

    // Needed this to keep track of all SSL error since it seems onReceivedSslError is not called again after you proceed
    // We use this list to make sure our SSL state is maintained correctly after navigating away and back between various SSL error pages
    private var sslErrorUrls = arrayListOf<String>()

    /**
     * Spec 025 H (§14): the one-time SSL bypass — URLs the user
     * chose "Proceed" for, whose cancelled load is being reloaded.
     * An entry is consumed by the reload's error (then a fresh
     * navigation prompts again) and never persisted.
     *
     * Audit D2 (2026-12-03): the entry was removed ONLY on error —
     * a reload that succeeded without the error re-firing (fixed
     * cert, cached load) left it behind, and a LATER genuine cert
     * failure auto-proceeded with no prompt. The entry is now also
     * spent by a successful load ([settleSslStateAfterLoad]).
     */
    private val sslBypassOnce = mutableSetOf<String>()

    /**
     * Audit D2/D3 (2026-12-03): whether an SSL error fired during
     * the load now in flight. Set in [onReceivedSslError], reset
     * in [onPageStarted] (a navigation commits before its error
     * can fire, so reset-then-set orders correctly). A load that
     * finishes with this false completed with NO error — its URL's
     * bypass is spent and its stale error entry is dropped.
     */
    private var sslErrorForCurrentLoad: Boolean = false

    /**
     * Audit D3 (2026-12-03): the tab is closing / its WebView is
     * being destroyed — the per-URL SSL state dies with it.
     */
    fun clearSslErrorState() {
        sslErrorUrls.clear()
        sslBypassOnce.clear()
        sslErrorForCurrentLoad = false
    }

    /**
     * Audit D2/D3 (2026-12-03): settle this URL's SSL state after
     * a load finished. When the load completed with NO SSL error
     * ([sslErrorForCurrentLoad] false):
     * - D2: any one-time bypass for the URL is spent — a later
     *   genuine cert failure must prompt again, not auto-proceed.
     * - D3: the URL's stale error entry is dropped and a fixed
     *   certificate stops showing Invalid (the state is recomputed
     *   to Valid for https).
     * When an error DID fire during the load (the bypassed load —
     * the user proceeded despite the bad cert), both entries stay:
     * the certificate is still invalid and the omnibox must keep
     * showing Invalid. Internal for tests: [onPageFinished] calls
     * this on the fully-loaded path only.
     */
    internal fun settleSslStateAfterLoad(url: String) {
        if (sslErrorForCurrentLoad) return
        sslBypassOnce.remove(url)
        if (sslErrorUrls.remove(url) && android.webkit.URLUtil.isHttpsUrl(url)) {
            sslState = SslState.Valid
        }
    }

    @Volatile private var isRunning = false
    /**
     * Gap fix 2026-12-03 (A10): the last scale [onScaleChanged]
     * saw. Was `0.0f`, which defeated the 2.5% threshold — the
     * first change computed `100 / 0.0f * newScale` = infinity and
     * always fired the reflow. A WebView's default scale is 1.0.
     */
    private var zoomScale = 1.0f

    private var currentUrl: String = ""

    /** The domain whose per-domain settings are in force for the current page. */
    private var currentDomain: String = ""

    // Count the number of resources loaded since the page was last started
    private var iResourceCount: Int = 0

    // Track page load timing for profiling
    private var pageLoadStartTime: Long = 0

    // Sim run 5 (S04/S05) navigation-stall watch: a main-frame load
    // can sit at progress < 100 with no resource/error for 60+ s
    // (OVH tarpitting the navigation GET after the run's 429s) and
    // is otherwise invisible until Maestro's wait dies. The watch
    // fires once per load after [navStallIdleMs] with no activity
    // (page start / resource); [navStallReported] keeps it to one
    // line per load — no per-frame spam.
    private val navStallIdleMs = 30_000L
    private var navStallCheck: Runnable? = null
    private var navStallReported = false
    private var lastNavActivityAtMs = 0L

    // Used to skip operations when onPageFinished is called multiple times, YouTube.com does that for instance
    private var onPageFinishedDone = false

    // Used to debounce app launch
    private var debounceLaunch: Runnable? = null

    // Guards the async app-launch dialog so it is never stacked twice
    private var appLaunchDialogShown = false

    var sslState: SslState = SslState.None
        private set(value) {
            field = value
            host.updateSslState(field)
        }

    /**
     * The §2 request pipeline for this tab (spec 025 Batch B). One
     * pipeline per client (one per tab). Batch D reaches the
     * pipeline's [RequestPipeline.xhrConsumed] tracker through here
     * to mark AJAX-captured requests.
     *
     * Gap fix 2026-12-03 (B2): this client also owns the tab's
     * document generation ([documentGeneration]) and the
     * reported-hints store ([reportedHints]) — the generation
     * source the hints script reads, and the consumer of its
     * reports. Both are wired into the pipeline (steps 10–11) and
     * bound onto the tab's JsBridge (see [bindDocumentStartBridge]);
     * the bridge is created after this client, so the binding
     * happens lazily on every new document, never at construction.
     */
    val pipeline: RequestPipeline

    /**
     * The §3.1 relay transport for this tab (gap fix 2026-12-03,
     * F-RELAY): the native relay object the AJAX script's
     * `window.__ndmWebResourceRelay` talks to through the
     * JsBridge, and the step-18 producer for relay-marked
     * requests. One per tab (one per client), like
     * [documentGeneration] and [reportedHints]. No engine seam:
     * the fetch is plain `HttpURLConnection` in `:fulguris-core`
     * and the response is served through the pipeline intercept
     * — `EngineImpl` is untouched.
     */
    val webResourceRelay = WebResourceRelay()

    /** The user-script API document generation for this tab (gap fix 2026-12-03, B2): -1 until the first document. */
    val documentGeneration = DocumentGeneration()

    /** The §3.5 reported resource-type hints for this tab (gap fix 2026-12-03, B2). */
    val reportedHints = ReportedResourceHints { documentGeneration.current }

    /**
     * The URL the generation was last bumped for (gap fix
     * 2026-12-03, B2): a navigation bumps the generation once per
     * URL — the step-6 callback and `onPageStarted` both fire for
     * one navigation, and the second call must not bump again.
     */
    private var lastGenerationUrl: String? = null

    /**
     * Bind the tab's live JsBridge to this tab's generation
     * tracker + reported-hints store (gap fix 2026-12-03, B2).
     * No-op until the bridge exists (it is installed at the end
     * of `createWebView`, after this client) — the binding is
     * re-applied on every new document, so a thawed/recreated
     * WebView gets a fresh bridge bound to the same generation.
     */
    private fun bindDocumentStartBridge() {
        val bridge = webPageTab.jsBridge ?: return
        bridge.documentGenerationTracker = documentGeneration
        bridge.webResourceRelay = webResourceRelay
        bridge.resourceHintSink = { _, generation, urls, isCss ->
            reportedHints.record(generation, urls, isCss)
        }
    }

    /**
     * A new document started for [url] (gap fix 2026-12-03, B2):
     * bump the generation (the hints script reads it at document
     * start — it must be the NEW document's generation by the
     * time the scripts run), drop the previous document's
     * reported hints, and bind the bridge. Called from the
     * pipeline's step-6 callback (the main-frame intercept, which
     * runs before the document's scripts) and from
     * `onPageStarted` (which also fires for history/cache loads
     * that skip the intercept); the URL guard makes the double
     * call bump exactly once.
     */
    private fun noteNewDocument(url: String) {
        if (url == lastGenerationUrl) return
        lastGenerationUrl = url
        documentGeneration.noteNewDocument()
        reportedHints.clear()
        bindDocumentStartBridge()
    }

    init {
        // Spec 025 Batch B (§2): the request pipeline is the single
        // place where a request is decided. Spec 025 Batch C (§7):
        // the engine is the real three-engine AdBlock, passed in by
        // the host — the pipeline never changes, and the adapter reads
        // the facade live, so updatePreferences() needs no pipeline
        // change.
        pipeline = RequestPipeline(
            tabId = webPageTab.id.toString(),
            resourceList = webPageTab.resourceList,
            requestContext = webPageTab.requestContext,
            networkAdBlock = networkAdBlock,
            blockWebsiteForPage = { pageUrl ->
                domainSettings.blockWebsite(hostOf(pageUrl) ?: "")
            },
            // Spec 025 Batch E (§4): pipeline step 1 — the SW
            // probe. The lambda reads the tab's bridge live (the
            // bridge is installed after this client is created, at
            // the end of `createWebView`), so a null bridge simply
            // means "no probe" until the install lands.
            swProbe = { request -> webPageTab.serviceWorkerBridge?.interceptProbe(request) },
            // Gap fix 2026-12-03 (B4): steps 3/5 — the surrogate /
            // redirect factory (1DM's static `i.m70` check). A known
            // tracker/ad filename is answered with its neutered
            // placeholder response; anything else passes through
            // (null). The seam finally has a producer — until now
            // the pipeline's `staticUrlResponse` was always its
            // `{ null }` default. Unconditional by design: step 3
            // runs before the step-8 ad-block gate, as in 1DM.
            staticUrlResponse = { url -> SurrogateResponses.responseFor(url) },
            // Gap fix 2026-12-03 (B2): step 10 reads this tab's
            // live document generation (not -1), and step 11
            // consults the reported hints before the engine's hint.
            userScriptDocumentGeneration = { documentGeneration.current.toInt() },
            reportedHintFor = { url -> reportedHints.hintFor(url) },
            // Gap fix 2026-12-03 (B5): step 11 awaits a
            // document-reported hint, boundedly — the hints script
            // may not have reported yet for a fresh document. The
            // stale check is "the current generation moved past
            // the one being awaited".
            awaitReportedHint = { url, generation ->
                reportedHints.awaitHint(url, generation, isStale = { documentGeneration.current != generation })
            },
            // Gap fix 2026-12-03 (B2): step 6 upgrades a new
            // main-frame `http:` navigation to `https:` when the
            // site opts in (FEATURE_MAP §28).
            httpsEverywhereForPage = { pageUrl ->
                domainSettings.httpsEverywhere(hostOf(pageUrl) ?: "")
            },
            // Gap fix 2026-12-03 (F-RELAY): step 18 serves a
            // relay-marked request with the native relay's
            // response (the §3.1 transport — an XHR/fetch the
            // AJAX script registered through the JsBridge). Any
            // other request passes through (the relay returns
            // null). This is NOT K4's VPN relay: nothing here
            // routes through a VPN or touches DNS.
            relay = { request -> webResourceRelay.serve(request) },
            onMainFrameNavigation = { url -> onPipelineMainFrameNavigation(url) },
            onBlocked = { url, rule, isMainFrame ->
                FulgurisLog.w(
                    "$ihs : Blocked ${if (isMainFrame) "main-frame" else "resource"} " +
                        "by rule $rule - $url"
                )
            },
        )
    }

    /**
     * The password-manager hook for main-frame navigations (spec 025
     * Batch B, §2.2 — 1DM's
     * `PasswordAutofillManager.createMainFrameNavigationRequest` call
     * site). The manager itself is Batch K1; the no-op default keeps
     * the browser working until it lands.
     */
    var mainFrameNavigationHook: MainFrameNavigationHook = NoOpMainFrameNavigationHook

    /**
     * The pipeline's step 6 callback: a new main-frame navigation.
     * The old client updated the target URL + load timers here for
     * every main-frame request; the pipeline fires this only for a
     * NEW navigation (same-document fragment changes do not re-arm
     * the load).
     */
    private fun onPipelineMainFrameNavigation(url: String) {
        if (webPageTab.targetUrl.toString() != url) {
            webPageTab.targetUrl = url.toUri()
        }
        // Record page load start time for profiling
        pageLoadStartTime = System.currentTimeMillis()
        // Rearm
        onPageFinishedDone = false
        // Gap fix 2026-12-03 (B2): a new main-frame navigation is
        // a new document — bump the generation here, inside the
        // main-frame intercept, so the document-start scripts read
        // the fresh generation when they run for this document.
        noteNewDocument(url)
    }


    /**
     * Called when the browser preferences change (spec 025 Batch C):
     * a no-op now — the §7 adapter reads the facade live (the
     * global toggle and the per-site settings are read per request),
     * so there is nothing to re-choose. Kept for the call site in
     * [WebPageTab] (preferences still re-apply the WebView settings
     * there).
     */
    fun updatePreferences() = Unit

    /**
     * Should be called once when the root HTML page had been loaded.
     *
     * If user requested a viewport different than 100% then we enable wide viewport mode and inject some JavaScript to manipulate meta viewport HTML element.
     * This enables a zoomed out desktop mode on smartphones.
     */
    private fun applyDesktopModeIfNeeded(aView: WebView) {
        // Gap fix 2026-12-03 (A5): this used to clear
        // `useWideViewPort` unconditionally first, undoing the
        // applier's step 18 on every page start. The applier's
        // step 18 is now the baseline writer; this method only
        // ever forces the viewport true for desktop mode with a
        // custom width (1DM's `initializePreferences` step 18
        // sets the pref value, and the desktop hack adds to it).
        if (webPageTab.desktopMode) {
            // Do not hack anything when desktop width is set to 100%
            // In this case desktop mode then only overrides the user agent which is all you should need in most cases really
            if (prefs.desktopWidth != 100) {
                // That's needed for custom desktop mode support
                // See: https://stackoverflow.com/a/60621350/3969362
                // See: https://stackoverflow.com/a/39642318/3969362
                // Just pass on user defined viewport width in percentage of the actual viewport to the JavaScript
                aView.settings.useWideViewPort = true
                FulgurisLog.w("evaluateJavascript: desktop mode")
                aView.evaluateJavascript(JsScripts.setMetaViewport.replaceFirst("\$width\$", "${prefs.desktopWidth}"), null)
            }
        }
    }

    /**
     * Overrides [WebViewClient.shouldInterceptRequest].
     *
     * Spec 025 Batch B (§2): the request is decided by the single
     * 18-step pipeline — SW probe, page-start callback, static
     * check, localhost, main-frame clear + block-website, XHR
     * marker, ad-block engine call, loadurl/skip, resource
     * recording, blocked handling, cosmetics, referer + header
     * caching, relay. The pipeline returns null to pass through;
     * only then does the host's media sniffer get a look (a blocked
     * request never reaches it, as before).
     */
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        FulgurisLog.v("$ihs : shouldInterceptRequest - ${if (request.isForMainFrame) "Main frame" else "Resource"} - ${request.url}")

        // Fail-open (crash fix, spec 025 §13): this runs on the
        // WebView's network threads, where an uncaught throw kills
        // the whole app process — a throwing pipeline step or a
        // throwing sniffer hook must never do that (a search page
        // fires dozens of intercepts, so one bad throw is a crash
        // on the first load and a crash loop on every restore).
        // Any throw is logged and answered with null: the WebView
        // loads the request normally. The pipeline guards itself
        // the same way; this guard also covers the host's sniffer.
        return try {
            // The pipeline decides (and records the resource for the
            // sniffer/Grabber). The tab's target URL is the view's URL
            // as the client knows it — set by loadUrl and by the
            // pipeline's step 6 callback.
            //
            // E2E run 2 (F10): trace media URLs through the sniffer
            // chain — one line per link, no per-byte spam. The URL is
            // logged without query/fragment.
            val traceUrl = request.url.toString().substringBefore('?').substringBefore('#')
            val traceMedia =
                MediaUrlClassifier.extensionOf(traceUrl) in MediaUrlClassifier.DOWNLOADABLE_EXTENSIONS
            val pipelineResponse = pipeline.intercept(request, webPageTab.targetUrl.toString())
            if (traceMedia) {
                FulgurisLog.i(
                    "$ihs : sniffer: pipeline ${if (pipelineResponse == null) "passed through" else "answered"} $traceUrl",
                )
            }
            pipelineResponse?.let { return it }

            // The pipeline passed the request through: give the host's
            // media sniffer a look (it may answer the request itself;
            // usually null).
            if (traceMedia) {
                FulgurisLog.i("$ihs : sniffer: reaching host.onPageResource $traceUrl")
            }
            host.onPageResource(request, currentUrl)?.let { return it }

            // Let WebView handle the request normally
            null
        } catch (t: Throwable) {
            FulgurisLog.e(t, "$ihs : shouldInterceptRequest failed open for ${request.url}")
            null
        }
    }

    /**
     * Overrides [WebViewClient.onLoadResource]
     * Called multiple times during page load, once for every resource we load.
     * I reckon this happens after the resource has been downloaded but possibly before it's loaded in the page.
     * For each one of those there was a matching [shouldInterceptRequest]
     */
    override fun onLoadResource(view: WebView, url: String?) =
        // Fail-open (re-audit R2): see [failOpenCallback]. A
        // miscounted resource is harmless; a dead process is not.
        // (The explicit type argument: the body's last line is a
        // log call returning Int, which would otherwise widen the
        // lambda's type past Unit.)
        failOpenCallback<Unit>("onLoadResource", Unit) {
        super.onLoadResource(view, url)

        // Sim run 5 (S04/S05): a resource arriving is navigation
        // activity — the stall watch only fires after 30 s of none.
        lastNavActivityAtMs = System.currentTimeMillis()

        // Check if this resource if our main frame
        val isForMainFrame = webPageTab.targetUrl.toString() == url
        if (isForMainFrame) {
            // Only now reset our counters to minimize cross-fire
            // Reset our resource count
            iResourceCount = 0
        }

        // Count our resources
        iResourceCount++
        FulgurisLog.d("$ihs : onLoadResource - ${if (isForMainFrame) "Main frame" else "Resource"} - $iResourceCount - $url")
    }

    /**
     *
     */
    fun updateUrlIfNeeded(url: String) {
        if (webPageTab.lastUrl != url) {
            webPageTab.lastUrl = url
            host.onTabChangedUrl(webPageTab)
        }
    }


    /**
     * Overrides [WebViewClient.onPageFinished].
     * Also called when loading is interrupted using [WebView.stopLoading].
     * That means this can be called even as onPageStarted was not yet called.
     * Can be called multiple times for the same page notably on YouTube.com and bbc.com.
     * On YouTube.com [WebView.getProgress] is always 100% when onPageFinished is called even when aborted with stopLoading.
     * However on bbc.com first call progress was below 100% and then 100% on the second call.
     */
    override fun onPageFinished(view: WebView, url: String) {
        // Fail-open (crash-hardening, spec 025 re-audit R2): a
        // throw anywhere in the finish body must not kill the
        // process — and must not lose the finish bookkeeping
        // either. [enteredFinish] records whether the fully-loaded
        // path was reached; the catch runs the minimal finish
        // (loading flag + host notification) when it was, and
        // skips it safely when the throw came from an aborted or
        // duplicate finish.
        val enteredFinish = booleanArrayOf(false)
        try {
            onPageFinishedUnsafe(view, url, enteredFinish)
        } catch (t: Throwable) {
            FulgurisLog.e(t, "$ihs : onPageFinished failed open")
            failOpenPageFinished(enteredFinish[0])
        }
    }

    /**
     * The unguarded page-finish body — see [onPageFinished] for the
     * guard. [enteredFinish] is set the moment the fully-loaded
     * path is entered (right after the skip check), so the guard's
     * catch knows whether the finish bookkeeping is owed.
     */
    private fun onPageFinishedUnsafe(view: WebView, url: String, enteredFinish: BooleanArray) {
        // Sim run 5 (S04/S05): the load finished (or was aborted) —
        // the stall watch for this navigation is done.
        navStallCheck?.let { view.removeCallbacks(it) }
        // Calculate page load duration
        val pageLoadDuration = System.currentTimeMillis() - pageLoadStartTime
        // Only perform actions when fully loaded
        // Though arguably we could perform them on the first call and not wait for 100% progress
        // We are assuming progress is 100% in at least one of the onPageFinished calls even as a result of stopLoading
        // Otherwise onLoadCompleteCallback would not be called which could cause issues
        val skip = onPageFinishedDone || view.progress != 100
        FulgurisLog.i("$ihs : onPageFinished ${if (skip) "- skipping -" else "-"} Shown: ${view.isShown} - Progress: ${view.progress} - $url - Load time: ${pageLoadDuration}ms - Resources: $iResourceCount")

        updateUrlIfNeeded(url)

        if (skip) {
            // onPageFinished was already called for this page load.
            // It sometimes called multiple times, notably from YouTube.com and bbc.com
            // No need to perform those actions again then
            return
        }

        // Flag that we have called onPageFinished
        onPageFinishedDone = true
        enteredFinish[0] = true
        // The page is done loading: hide the stop button / progress bar
        webPageTab.isLoading = false

        // Sim run 1 (S08): this URL is now the committed page — the
        // session save compares the navigation target against it, so
        // a kill mid-load restores the target instead of the stale
        // bundle (see `WebPageTab.pendingNavigationTarget`).
        webPageTab.committedUrl = url

        // Audit D2/D3: the load finished — settle this URL's SSL
        // state (spend a surviving one-time bypass; drop a stale
        // error entry for a fixed certificate). Runs on the
        // fully-loaded path only (the skip above returns early for
        // aborted / duplicate finishes).
        settleSslStateAfterLoad(url)

        // Gap fix 2026-12-03 (Gap 4): apply the cosmetic filters
        // (§7 — the hiding CSS/JS the engine resolved for this
        // page). Until now the filters were only COMPUTED
        // (`cacheCosmeticFiltersInfo` on navigation) and never
        // injected — `applyCosmeticFilters` had zero production
        // callers, so ad-hiding rules did nothing visible. The
        // injection runs once, on the fully-loaded path only (the
        // skip above returns early for aborted / duplicate
        // finishes, and `onPageFinishedDone` is already true), and
        // only when ad-blocking is on for the page (the same step-15
        // gate that caches the filters). The seam is
        // `NetworkAdBlock.applyCosmeticFilters`; the real engine
        // delegates to the facade's injector, a fake/no-op engine
        // does nothing.
        if (networkAdBlock.isBlockAd(url)) {
            networkAdBlock.applyCosmeticFilters(url) { js ->
                view.evaluateJavascript(js, null)
            }
        }

        // Inject nested scroll detection so that pull-to-refresh is suppressed when
        // the user scrolls inside a CSS overflow:auto/scroll element (e.g. a sidebar).
        // Only inject if pull-to-refresh is enabled and JavaScript is enabled.
        // Though if the config changes we could be missing it...
        if (prefs.pullToRefresh && view.settings.javaScriptEnabled) {
            view.evaluateJavascript(JsScripts.nestedScrollDetect, null)
        }

        // Hook URL.createObjectURL so we can download blob: URLs even after the
        // page revokes them (e.g. GitHub file downloads).
        if (view.settings.javaScriptEnabled) {
            view.evaluateJavascript(JsScripts.blobHook, null)
        }

        // Execute and clear callback registered with loadUrl
        webPageTab.onLoadCompleteCallback?.invoke()
        webPageTab.onLoadCompleteCallback = null

        // Make sure we apply desktop mode now as it may fail when done from onLoadResource
        // In fact the HTML page may not be loaded yet when we hit our condition in onLoadResource
        applyDesktopModeIfNeeded(view)

        if (view.title == null || (view.title as String).isEmpty()) {
            webPageTab.titleInfo.setTitle(webPageTab.context.getString(R.string.untitled))
        } else {
            view.title?.let { webPageTab.titleInfo.setTitle(it) }
        }
        if (webPageTab.invertPage) {
            FulgurisLog.w("evaluateJavascript: invert page colors")
            view.evaluateJavascript(JsScripts.invertPage, null)
        }

        if (prefs.forceZoom) {
            view.loadUrl(
                "javascript:(function() { document.querySelector('meta[name=\"viewport\"]').setAttribute(\"content\",\"width=device-width\"); })();"
            )
        }

        host.onTabChanged(webPageTab)
        // The page really finished: the host hides progress and captures
        // the live tab preview (used by the grid tab switcher).
        host.onPageFinished(webPageTab)
    }

    /**
     * The fail-open finish (re-audit R2): the finish bookkeeping
     * [onPageFinished] owes when its body threw after entering the
     * fully-loaded path. Each step is best-effort, so a second
     * throw cannot wedge the tab: the loading flag clears (the tab
     * never stays "loading" forever) and the host is told the page
     * finished (crash-retry reset, session exclusion lift, startup
     * marker clear, history + preview). When the throw came before
     * the fully-loaded path ([enteredFinish] false — an aborted or
     * duplicate finish), only the loading flag clears: the host
     * must not book a finish that never happened.
     */
    private fun failOpenPageFinished(enteredFinish: Boolean) {
        runCatching { webPageTab.isLoading = false }
        if (!enteredFinish) return
        runCatching { onPageFinishedDone = true }
        runCatching { host.onPageFinished(webPageTab) }
    }

    /**
     * Sim run 5 (S04/S05): the navigation-stall watch, fired
     * [navStallIdleMs] after the last navigation activity (page
     * start / resource). A load still unfinished with progress
     * < 100 and no resource/error since is stalled — log it once
     * (host only, never a full URL) and report it to the host, so
     * it lands in NeoLog via [FulgurisHost.onNavigationStalled].
     * A load that is still moving re-arms for another idle window;
     * a finished load cancels via [onPageFinished]. Never throws —
     * a failing watch must not break the load it watches. Runs on
     * the main thread (posted via the WebView), so reading
     * [WebView.getProgress] here is safe.
     */
    private fun checkNavStall(view: WebView) {
        runCatching {
            if (!webPageTab.isLoading || onPageFinishedDone || navStallReported) return
            val now = System.currentTimeMillis()
            if (view.progress < 100 && now - lastNavActivityAtMs >= navStallIdleMs) {
                navStallReported = true
                val urlHost = webPageTab.targetUrl.host ?: "-"
                runCatching { host.onNavigationStalled(webPageTab, urlHost, view.progress, now - pageLoadStartTime) }
                FulgurisLog.w("$ihs : navigation stalled: host=$urlHost progress=${view.progress} idleMs=${now - lastNavActivityAtMs}")
            } else {
                // Still loading and still moving — watch the next
                // idle window instead of reporting yet.
                navStallCheck?.let { view.postDelayed(it, navStallIdleMs) }
            }
        }
    }

    /**
     * Overrides [WebViewClient.onPageStarted]
     * You have no guarantee that the root HTML document has been loaded when this is called.
     * However I believe it means the first and main resource of the page has been downloaded.
     * Or it least it has started downloading as this is called after the first [onLoadResource].
     * Notably not called on YouTube.com when navigating page history.
     */
    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) =
        // Fail-open (crash-hardening, spec 025 re-audit R2): see
        // [failOpenCallback] — a throw here must not kill the
        // process. The load carries on in the WebView and its
        // onPageFinished still fires, so nothing is left wedged.
        failOpenCallback("onPageStarted", Unit) { onPageStartedUnsafe(view, url, favicon) }

    @SuppressLint("SetJavaScriptEnabled")
    private fun onPageStartedUnsafe(view: WebView, url: String, favicon: Bitmap?) {
        // N2 residual (final re-audit tabs-crash, 2026-12-03): the
        // crash-marker re-arm lives in the host's onPageStarted,
        // the LAST statement below — a throw in any of the fallible
        // work above it used to skip that load's re-arm. Re-arm
        // FIRST, before anything that can throw, so the marker is
        // armed for this load even when the start dies halfway.
        // Idempotent (SafeMode.rearmMarker rewrites the same
        // marker file), so the full host.onPageStarted call at the
        // end re-arms again harmlessly. runCatching: a throwing
        // host must not abort the start itself.
        runCatching { host.rearmCrashMarker(webPageTab) }
            .onFailure { FulgurisLog.e(it, "$ihs : rearmCrashMarker failed open") }

        FulgurisLog.i("$ihs : onPageStarted - $url")

        // Reset the flag to allow onPageFinished to execute for this new page
        // This is critical for history navigation (back/forward) which may load from cache
        // and not trigger shouldInterceptRequest for the main frame
        // See: https://github.com/Slion/Fulguris/issues/772
        onPageFinishedDone = false
        webPageTab.isLoading = true

        // Sim run 5 (S04/S05): arm the navigation-stall watch — a
        // fresh navigation resets the idle clock and the
        // once-per-load flag. Any pending check for the previous
        // navigation is dropped first.
        navStallReported = false
        lastNavActivityAtMs = System.currentTimeMillis()
        navStallCheck?.let { view.removeCallbacks(it) }
        navStallCheck = Runnable { checkNavStall(view) }
            .also { view.postDelayed(it, navStallIdleMs) }

        // Audit D2/D3: a new navigation starts — no SSL error has
        // fired for THIS load yet. (An error fires after the start,
        // so reset-then-set orders correctly; a history navigation
        // that never calls onPageStarted keeps the previous load's
        // flag, which is the safe direction — its entries are kept.)
        sslErrorForCurrentLoad = false

        // Sim run 1 (S08): record the navigation target here too.
        // A link click / history / cache load never goes through
        // `WebPageTab.loadUrl`, so the pipeline intercept is the
        // only other place that records the target — and it is
        // skipped for cache/history loads (see B2 above).
        // `onPageStarted` fires for every main-frame navigation,
        // including redirects, which re-fire it with the final URL
        // (the old TODO's bbc.com case: the target becomes
        // https://www.bbc.com, not the http://bbc.com it started
        // as). A kill at any point in the load must restore this
        // URL, not the previous page (see
        // `WebPageTab.pendingNavigationTarget`).
        if (webPageTab.targetUrl.toString() != url) {
            webPageTab.targetUrl = url.toUri()
        }

        // Sim run 2 (S01–S05/S14/S15): a navigation that skipped
        // `WebPageTab.loadUrl` (link click, history back/forward,
        // redirect) to a URL other than the one this tab was
        // restored to is a user navigation — the restore reload is
        // over, so the hand-off suppression arms off. The
        // restore's own load starts at the restored URL, so it
        // leaves the flag armed. (A restore load that redirects
        // to a different URL disarms here — that reload then
        // offers the editor; the S15 case is a direct URL, no
        // redirect.)
        if (webPageTab.restoredReloadPending &&
            webPageTab.restoredUrl != null &&
            url != webPageTab.restoredUrl
        ) {
            webPageTab.restoredReloadPending = false
        }

        currentUrl = url

        // Gap fix 2026-12-03 (B2): a navigation that skipped the
        // intercept (history / cache loads — `onPageStarted` does
        // not always follow a main-frame intercept) is still a new
        // document. The URL guard in [noteNewDocument] makes this
        // a no-op when the step-6 callback already bumped for this
        // URL.
        noteNewDocument(url)

        updateUrlIfNeeded(url)

        val uri = url.toUri()
        currentDomain = uri.host ?: ""
        // Now assuming our root HTML document has been loaded
        webPageTab.apply {
            // The mode fields first (bypass-gated): everything
            // below — the applier and the desktop viewport hack —
            // reads the fresh values, not the previous page's.
            // Only apply domain settings dark mode if no bypass
            if (!darkModeBypassDomainSettings) {
                darkMode = domainSettings.darkMode(currentDomain)
            }

            // Only apply domain settings desktop mode if no bypass
            if (!desktopModeBypassDomainSettings) {
                desktopMode = domainSettings.desktopMode(currentDomain)
            }

            // Spec 025 Batch A: the applier re-applies the per-site
            // settings for the new URL (UA switch, then the 20
            // steps — text zoom, JavaScript, third-party cookies,
            // images, headers). This replaces the inline
            // textZoom/JS/cookies application that lived here.
            applyPerSiteSettingsForNavigation(url)
        }

        // The desktop viewport hack runs last, so it stays the
        // final writer for useWideViewPort on desktop+custom-width
        // pages (true) — the applier's step 18 sets the overview
        // pref first, as in 1DM. On normal pages it writes nothing
        // now (A5): the step-18 value stands.
        applyDesktopModeIfNeeded(view)

        // Only set the SSL state if there isn't an error for the current URL.
        sslState = if (sslErrorUrls.contains(url)) {
            // We know this URL has an invalid certificate
            SslState.Invalid
        } else {
            // This URL has either a valid certificate, no encryption, or is a special internal page
            if (android.webkit.URLUtil.isHttpsUrl(url)) {
                SslState.Valid
            } else if (url.isSpecialUrl() || !url.isScheme("http") && !url.isScheme("https")) {
                // Internal pages and non-http(s) schemes (file://, fulguris://, about:…) get no icon
                SslState.None
            } else {
                // Plain HTTP: show the "encryption off" icon
                SslState.Insecure
            }
        }
        webPageTab.titleInfo.resetFavicon()

        //uiController.onTabChanged(webPageTab)
        host.onPageStarted(webPageTab)
    }

    /**
     *
     */
    override fun onReceivedClientCertRequest(view: WebView?, request: ClientCertRequest?) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onReceivedClientCertRequest", Unit) {
        FulgurisLog.d("$ihs : onReceivedClientCertRequest")
        super.onReceivedClientCertRequest(view, request)
    }

    /**
     *
     */
    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: HttpAuthHandler,
        host: String,
        realm: String
    ) {
        // Fail-open (re-audit R2): a throw showing the dialog must
        // not kill the process — and must not leave the auth
        // request unanswered (the load would hang). Cancel is the
        // safe default: the page gets its 401.
        try {
            FulgurisLog.d("$ihs : onReceivedHttpAuthRequest")
            this.host.showHttpAuthDialog(host, realm) { user, pass ->
                if (user == null || pass == null) {
                    handler.cancel()
                } else {
                    handler.proceed(user.trim(), pass.trim())
                    FulgurisLog.i("Attempting HTTP Authentication")
                }
            }
        } catch (t: Throwable) {
            FulgurisLog.e(t, "$ihs : onReceivedHttpAuthRequest failed open")
            runCatching { handler.cancel() }
        }
    }

    /**
     * Modern version of onReceivedError for API 23+
     * Called for any resource error (main frame, subframes, images, etc.)
     */
    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onReceivedError", Unit) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            FulgurisLog.w("$ihs : onReceivedError (modern): ${request?.url} - Code: ${error?.errorCode} - ${error?.description}")
        } else {
            FulgurisLog.w("$ihs : onReceivedError (modern): ${request?.url}")
        }
        // Main-frame failures only: a broken image must never raise
        // the failed-load state. The host shows the URL + reason +
        // retry instead of a blank page.
        if (request?.isForMainFrame == true) {
            host.onPageError(
                webPageTab,
                request.url.toString(),
                error?.errorCode ?: WebViewClient.ERROR_UNKNOWN,
                error?.description?.toString()?.takeIf { it.isNotBlank() }
            )
        }
        super.onReceivedError(view, request, error)
    }

    /**
     *
     */
    override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) =
        // Fail-open (re-audit R2): see [failOpenCallback]. The
        // early return below is a non-local return from the guard
        // lambda, so the body lives in [onScaleChangedUnsafe]
        // instead — the return stays local there.
        failOpenCallback("onScaleChanged", Unit) { onScaleChangedUnsafe(view, oldScale, newScale) }

    private fun onScaleChangedUnsafe(view: WebView, oldScale: Float, newScale: Float) {
        FulgurisLog.d("$ihs : onScaleChanged")
        if (view.isShown && prefs.textReflowEnabled) {
            if (isRunning)
                return
            val changeInPercent = abs(100 - 100 / zoomScale * newScale)
            if (changeInPercent > 2.5f && !isRunning) {
                isRunning = view.postDelayed({
                    zoomScale = newScale
                    FulgurisLog.w("evaluateJavascript: text reflow")
                    view.evaluateJavascript(JsScripts.textReflow) { isRunning = false }
                }, 100)
            }

        }
    }

    /**
     * Looks like this comes after our domain preferences have been loaded.
     * It seems if we proceed once for one issue that callback won't be called again, unless you restart the app.
     * NOTE: Test that stuff from https://badssl.com
     *
     * [webView] Points to the URL we are coming from
     * [error] Points to the URL we are going to
     */
    override fun onReceivedSslError(webView: WebView, handler: SslErrorHandler, error: SslError) =
        // Fail-open (crash-hardening, spec 025 re-audit R2): see
        // [failOpenCallback]. A throw in the pre-cancel checks is
        // answered with handler.cancel() inside
        // [onReceivedSslErrorUnsafe] (N1 residual) — the load dies
        // instead of stalling on an unanswered handler. A throw
        // after the cancel (dialog building) is swallowed by the
        // guard; the load was already cancelled, so no dialog is
        // shown for a broken handler.
        failOpenCallback("onReceivedSslError", Unit) { onReceivedSslErrorUnsafe(webView, handler, error) }

    @SuppressLint("WebViewClientOnReceivedSslError")
    private fun onReceivedSslErrorUnsafe(webView: WebView, handler: SslErrorHandler, error: SslError) {
        FulgurisLog.d("$ihs : onReceivedSslError")
        FulgurisLog.e("WebView URL: ${webView.url}")
        FulgurisLog.e("SSL error URL: ${error.url}")

        // Spec 023 (B-02): the message names the host the error is
        // ABOUT — the error URL's host, never the page we came from.
        val domain = runCatching { android.net.Uri.parse(error.url).host }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: currentDomain

        // Spec 025 H (§14): a remembered per-site "always ignore"
        // proceeds without asking — checked first, before any cancel.
        // N1 residual (final re-audit tabs-crash, 2026-12-03): either
        // pre-cancel check can throw (a store lookup, the bypass
        // set), and a throw here used to leave the handler
        // unanswered — the load stalled awaiting a decision the
        // outer fail-open guard could not answer. Cancel is the
        // safe default (mirroring onReceivedHttpAuthRequest): the
        // throw is answered, no dialog is shown, and the load dies
        // instead of stalling.
        try {
            if (domainSettings.ignoreSslErrors(domain)) {
                handler.proceed()
                return
            }
            // Spec 025 H (§14): the one-time bypass — the dialog's
            // Proceed cancelled this load and reloaded it; the reload's
            // error proceeds once, then the entry is spent (a fresh
            // navigation prompts again).
            if (sslBypassOnce.remove(error.url)) {
                handler.proceed()
                return
            }
        } catch (t: Throwable) {
            FulgurisLog.e(t, "$ihs : onReceivedSslError pre-cancel check failed open")
            runCatching { handler.cancel() }
            return
        }
        // Spec 025 H (§14): cancel-first — the load stops BEFORE
        // any dialog is built (1DM's order). The dialog's Proceed
        // reloads with the one-time bypass above; Stay leaves the
        // cancelled load dead.
        handler.cancel()

        // Audit D2/D3: an SSL error fired during this load — the
        // bypassed load's entries must survive the finish (the
        // certificate is still invalid).
        sslErrorForCurrentLoad = true
        if (!sslErrorUrls.contains(error.url)) {
            sslErrorUrls.add(error.url)
        }
        // Reflect the error right away: show the "encryption off" icon in the address bar
        // even before the interstitial is answered.
        if (sslState != SslState.Invalid) {
            sslState = SslState.Invalid
        }

        // Spec 021 A-07: Chrome's full-page interstitial, not a
        // dialog. A bypass applies to this one load only and is NEVER
        // persisted (Chrome refuses to remember an SSL bypass) — the
        // old per-domain sslError override is no longer consulted
        // or saved.
        //
        // Spec 025 H (§14): the error details are joined with
        // " - " separators (1DM's shape) — no "❌ " prefix, no blank
        // lines between them.
        val errorCodeMessageCodes = getAllSslErrorMessageCodes(error)
        val details = joinSslErrorDetails(errorCodeMessageCodes.map { webPageTab.context.getString(it) })

        val alertMessage = webPageTab.context.getString(R.string.message_ssl_error, domain, details + "\n").trim()

        host.showSslErrorDialog(domain, sslErrorCode(error.primaryError), alertMessage, error.url) { proceed ->
            if (proceed) {
                sslBypassOnce.add(error.url)
                webPageTab.loadUrl(error.url)
            }
            // Stay: nothing — the load was already cancelled above.
        }
    }

    override fun onFormResubmission(view: WebView, dontResend: Message, resend: Message) {
        // Fail-open (re-audit R2): a throw showing the dialog must
        // not kill the process — and must not leave the form
        // resubmission unanswered (the navigation would hang).
        // "Don't resend" is the safe default.
        try {
            FulgurisLog.d("$ihs : onFormResubmission")
            host.showFormResubmissionDialog(
                onResend = { resend.sendToTarget() },
                onCancel = { dontResend.sendToTarget() }
            )
        } catch (t: Throwable) {
            FulgurisLog.e(t, "$ihs : onFormResubmission failed open")
            runCatching { dontResend.sendToTarget() }
        }
    }

    /**
     * Overrides [WebViewClient.shouldOverrideUrlLoading].
     * It looks like this is only called when user navigates by following a link.
     * The following actions notably do not typically call this method:
     * - Opening a new tab if no redirect
     * - Loading a new URL without redirect
     * - Page reload or force reload
     * - Back and forward in tab history
     *
     * The following actions should call this method:
     * - Redirect, like when opening http://slions.net will redirect to https://slions.net
     * - When user clicks on a link
     * - Basically whenever the URL of the tab should change except when going back and forward weirdly
     *
     * It's notably called before the first [WebViewClient.onLoadResource] for the main page.
     * I reckon returning true should cancel that main page [WebViewClient.onLoadResource] callback.
     *
     * We are using it to trigger app launch according to user preferences.
     */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        // Fail-open (crash-hardening, spec 025 re-audit R2): see
        // [failOpenCallback] — false lets the WebView load the URL
        // normally, which is the safe default for a link click.
        failOpenCallback("shouldOverrideUrlLoading", false) {
            shouldOverrideUrlLoadingUnsafe(view, request)
        }

    private fun shouldOverrideUrlLoadingUnsafe(view: WebView, request: WebResourceRequest): Boolean {

        FulgurisLog.i("$ihs : shouldOverrideUrlLoading - ${request.url}")

        val url = request.url.toString()
        val uri = Uri.parse(url)
        val headers = webPageTab.requestHeaders

        // Spec 025 Batch C (§7.5): the block page's own actions.
        // The page links to `neodm://adblock/allow-once?u=…` /
        // `neodm://adblock/whitelist?host=…`; they are app actions,
        // never a navigation — the engine performs the action (and
        // reloads the page) and the load is swallowed here.
        if (uri.scheme == "neodm" && uri.host == "adblock") {
            when (uri.path) {
                "/allow-once" -> uri.getQueryParameter("u")?.takeIf { it.isNotBlank() }
                    ?.let { networkAdBlock.allowOnce(it) }
                "/whitelist" -> uri.getQueryParameter("host")?.takeIf { it.isNotBlank() }
                    ?.let { networkAdBlock.whitelistSite(it) }
            }
            return true
        }

        // If this is an about page, immediately load, we don't need to leave the app
        // If we are in incognito, immediately load, we don't want the url to leave the app
        if (webPageTab.isIncognito || url.isSpecialUrl() || android.webkit.URLUtil.isAboutUrl(url)) {
            return finishOverrideUrlLoading(view, request, url, headers)
        }

        // Regardless of app launch we do not cancel URL loading
        // Doing so would require we deal with empty pages in new tab and such issues
        val intent = intentForUrl(webPageTab.context, view, uri)
        if (intent != null) {
            // Don't launch apps from background tab
            if (webPageTab.isForeground) {
                var appLaunched = false

                // That debounce logic allows us launch our app ASAP while cancelling repeat launch
                if (debounceLaunch == null) {
                    // No pending debounce, just launch our app then
                    appLaunched = launchAppIfNeeded(view, intent)
                }
                // Cancel debounce if any
                view.removeCallbacks(debounceLaunch)
                // Create a new one
                debounceLaunch = Runnable {
                    debounceLaunch = null
                }
                // Schedule our debounce
                view.postDelayed(debounceLaunch, 1000)

                // Not sure how to test that now
                if (appLaunched) {
                    FulgurisLog.d("$ihs : Override loading after app launch")
                    view.stopLoading()
                    host.closeCurrentTabIfEmpty()
                    return true
                }
            }
        }

        // Continue with loading the url
        // Don't show error page if we have an intent to launch an app
        // Still show error page if no intent to signal unsupported scheme
        return finishOverrideUrlLoading(view, request, url, headers, intent != null)
    }

    /**
     * The last step of [shouldOverrideUrlLoading] (spec 025 Batch B,
     * §2.2): decide whether to stop loading, and — when the
     * navigation proceeds in this WebView — tell the password-manager
     * hook (Batch K1), exactly as 1DM calls
     * `PasswordAutofillManager.createMainFrameNavigationRequest` for
     * a main-frame navigation on the current WebView. The
     * server-redirect flag is feature-gated like 1DM's
     * `isServerRedirectRequest` (an old WebView may throw).
     */
    private fun finishOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
        url: String,
        headers: Map<String, String>,
        skipErrorPage: Boolean = true,
    ): Boolean {
        val stop = shouldStopUrlLoading(view, url, headers, skipErrorPage)
        if (!stop && request.isForMainFrame) {
            // Gap fix 2026-12-03 (A1): a link click never goes
            // through `WebPageTab.loadUrl` — returning false lets
            // the WebView load it directly, so the per-site
            // settings for the NEW url must be applied here, before
            // its first request (1DM's
            // `setUserAgentAndWebViewSettingsBasedOnSiteSettings`
            // in `shouldOverrideUrlLoading`, before the navigation
            // is allowed). `onPageStarted` still re-applies them
            // as the safety net for cache/history loads.
            webPageTab.applyPerSiteSettingsForNavigation(url)
            val isServerRedirect = try {
                request.isRedirect
            } catch (_: UnsupportedOperationException) {
                false
            }
            mainFrameNavigationHook.onMainFrameNavigation(url, isServerRedirect)
        }
        return stop
    }

    /**
     * Check domain settings to decide whether to launch an app
     * The [view] this request is coming from
     * The [intent] defining the application we should launch
     * @return True if an app was launched on the spot, false otherwise.
     */
    private fun launchAppIfNeeded(view: WebView, intent: Intent): Boolean {

        FulgurisLog.d("$ihs : launchAppIfNeeded: $intent")

        // Spec 025 H (§15): the per-site allowOpenExternalApp flag
        // is the outer gate — when it is off for this site, no app
        // is offered and no dialog is shown; the link stays in the
        // browser. The launchApp YES/NO/ASK override below still
        // governs when the flag is on.
        if (!domainSettings.allowOpenExternalApp(currentDomain)) {
            FulgurisLog.d("$ihs : Launch app - per-site flag off")
            return false
        }

        when (domainSettings.launchApp(currentDomain)) {
            NoYesAsk.YES -> {
                FulgurisLog.d("$ihs : Launch app - YES")
                return startActivityWithFallback(webPageTab.context, view, intent, false)
            }

            NoYesAsk.NO -> {
                FulgurisLog.d("$ihs : Launch app - NO")
                // Still load the page when not launching
                return false
            }

            NoYesAsk.ASK -> {
                FulgurisLog.d("$ihs : Launch app - ASK")

                if (appLaunchDialogShown) {
                    // Already asking — do not stack dialogs
                    return false
                }

                // Get app info from the intent
                val packageManager = webPageTab.context.packageManager
                // Query for all apps that can handle this intent
                val allResolveInfos = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)

                // Filter to get specialized apps (non-browser apps), using the same
                // criteria as IntentUtils.isSpecializedHandlerAvailable
                val specializedApps = allResolveInfos.filter { info ->
                    info.filter?.isSpecializedFor(intent.data) == true
                }

                // Use specialized apps if available, otherwise use all
                val resolveInfos = if (specializedApps.isNotEmpty()) specializedApps else allResolveInfos

                if (resolveInfos.isEmpty()) {
                    FulgurisLog.w("No apps found to handle intent")
                    // No app installed: still honour browser_fallback_url if any.
                    // See https://github.com/Slion/Fulguris/issues/799
                    return startActivityWithFallback(webPageTab.context, view, intent, true)
                }

                // One option per app: the host shows the choice and the core
                // launches the chosen app's intent.
                val options = resolveInfos.map { info ->
                    val appIntent = Intent(intent).apply {
                        setPackage(info.activityInfo.packageName)
                    }
                    AppLaunchOption(
                        label = info.loadLabel(packageManager).toString(),
                        icon = info.loadIcon(packageManager),
                        intent = appIntent
                    )
                }

                appLaunchDialogShown = true
                host.showAppLaunchDialog(options) { chosen, remember ->
                    appLaunchDialogShown = false
                    // If checkbox is checked, save the choice for this domain
                    if (remember) {
                        domainSettings.setDomainOverride(
                            currentDomain,
                            launchApp = if (chosen != null) NoYesAsk.YES else NoYesAsk.NO
                        )
                        FulgurisLog.d("$ihs : Saved preference: Launch app = ${if (chosen != null) "YES" else "NO"} for domain $currentDomain")
                    }
                    if (chosen != null) {
                        startActivityWithFallback(webPageTab.context, view, chosen.intent, false)
                    } else {
                        startActivityWithFallback(webPageTab.context, view, intent, true)
                    }
                }

                // Still load the page when asking
                return false
            }
        }
    }

    /**
     * Called as last step from [shouldOverrideUrlLoading] to decide whether to stop loading the URL
     * [aSkipErrorPage] True if you don't want to show ERR_UNKNOWN_URL_SCHEME error page after app launch for instance.
     */
    private fun shouldStopUrlLoading(webView: WebView, url: String, headers: Map<String, String>, aSkipErrorPage: Boolean = true): Boolean {
        FulgurisLog.d("$ihs : shouldStopUrlLoading")

        // Looks like it's intended to block everything that's not one of those
        // Will stop loading custom app schemes like: spotify:// or whatsapp://
        // That basically prevents showing the error page saying ERR_UNKNOWN_URL_SCHEME
        // We always stop loading for unsupported schemes so that pages redirecting to a
        // custom scheme whose app is not installed (e.g. enalibaba:// on alibaba.com)
        // do not land on an ugly ERR_UNKNOWN_URL_SCHEME page. The user stays on the
        // current page instead. See https://github.com/Slion/Fulguris/issues/799
        if (!android.webkit.URLUtil.isNetworkUrl(url)
            && !android.webkit.URLUtil.isFileUrl(url)
            && !android.webkit.URLUtil.isAboutUrl(url)
            && !android.webkit.URLUtil.isDataUrl(url)
            && !android.webkit.URLUtil.isJavaScriptUrl(url)
        ) {
            webView.stopLoading()
            FulgurisLog.w("$ihs : Stop loading unsupported scheme: $url")
            return true
        }
        return when {
            headers.isEmpty() -> false
            else -> {
                // Re-issuing loadUrl for a navigation in flight is what breaks the
                // page history (#414 / #743). On WebViews with the profile
                // custom-header feature the requestHeaders map is always empty, so
                // this branch is only reached on older WebViews (DNT/Save-Data
                // fallback).
                webView.loadUrl(url, headers)
                FulgurisLog.w("$ihs : Load URL with headers")
                true
            }
        }
    }

    /**
     *
     */
    private fun getAllSslErrorMessageCodes(error: SslError): List<Int> {
        val errorCodeMessageCodes = ArrayList<Int>(1)

        if (error.hasError(SslError.SSL_DATE_INVALID)) {
            errorCodeMessageCodes.add(R.string.message_certificate_date_invalid)
        }
        if (error.hasError(SslError.SSL_EXPIRED)) {
            errorCodeMessageCodes.add(R.string.message_certificate_expired)
        }
        if (error.hasError(SslError.SSL_IDMISMATCH)) {
            errorCodeMessageCodes.add(R.string.message_certificate_domain_mismatch)
        }
        if (error.hasError(SslError.SSL_NOTYETVALID)) {
            errorCodeMessageCodes.add(R.string.message_certificate_not_yet_valid)
        }
        if (error.hasError(SslError.SSL_UNTRUSTED)) {
            errorCodeMessageCodes.add(R.string.message_certificate_untrusted)
        }
        if (error.hasError(SslError.SSL_INVALID)) {
            errorCodeMessageCodes.add(R.string.message_certificate_invalid)
        }

        return errorCodeMessageCodes
    }

    /**
     *
     *
     * See: https://developer.android.com/develop/ui/views/layout/webapps/managing-webview#termination-handle
     */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean =
        // Fail-open (re-audit R2): see [failOpenCallback] — false
        // does not claim the dead renderer, so the WebView destroys
        // it (the same default as the no-live-view branch).
        failOpenCallback("onRenderProcessGone", false) {
            FulgurisLog.e("onRenderProcessGone")
            webPageTab.onRenderProcessGone(view, detail)
        }

    /**
     * From [WebViewClient.doUpdateVisitedHistory]
     * Should we use this to build our history?
     * Though to be fair the system we had thus far seems to be working fine too.
     *
     * See: https://stackoverflow.com/a/56395424/3969362
     */
    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("doUpdateVisitedHistory", Unit) {
        FulgurisLog.d("$ihs : doUpdateVisitedHistory: $isReload - $url - ${view.url}")
        super.doUpdateVisitedHistory(view, url, isReload)

        // We used that
        //onPageFinishedDone = false

        updateUrlIfNeeded(url)
    }

    /**
     * Called when an HTTP error is received from the server.
     * HTTP errors have status codes >= 400.
     * This callback will be called for any resource (main page, image, subframe, etc.)
     */
    override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?
    ) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onReceivedHttpError", Unit) {
        FulgurisLog.w("$ihs : onReceivedHttpError: ${request?.url} - Status: ${errorResponse?.statusCode}")
        // Spec 021 A-05: an HTTP status is NOT a failed load — the
        // WebView renders the server's own response body (its custom
        // 404 / 500 page) by itself. Calling onPageError here covered
        // that body with our error card. Only transport/DNS failures
        // (onReceivedError) raise the card.
        super.onReceivedHttpError(view, request, errorResponse)
    }

    /**
     *
     */
    override fun onPageCommitVisible(view: WebView?, url: String?) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onPageCommitVisible", Unit) {
        FulgurisLog.d("$ihs : onPageCommitVisible: $url")
        super.onPageCommitVisible(view, url)
    }

    /**
     *
     */
    override fun shouldOverrideKeyEvent(view: WebView?, event: KeyEvent?): Boolean =
        // Fail-open (re-audit R2): see [failOpenCallback] — false
        // lets the WebView handle the key itself.
        failOpenCallback("shouldOverrideKeyEvent", false) {
            FulgurisLog.d("$ihs : shouldOverrideKeyEvent: $event")
            super.shouldOverrideKeyEvent(view, event)
        }

    /**
     *
     */
    override fun onUnhandledKeyEvent(view: WebView?, event: KeyEvent?) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onUnhandledKeyEvent", Unit) {
        FulgurisLog.d("$ihs : onUnhandledKeyEvent: $event")
        super.onUnhandledKeyEvent(view, event)
    }

    /**
     *
     */
    override fun onReceivedLoginRequest(view: WebView?, realm: String?, account: String?, args: String?) =
        // Fail-open (re-audit R2): see [failOpenCallback].
        failOpenCallback("onReceivedLoginRequest", Unit) {
        FulgurisLog.d("$ihs : onReceivedLoginRequest: $realm")
        super.onReceivedLoginRequest(view, realm, account, args)
    }

    /**
     *
     */
    override fun onSafeBrowsingHit(view: WebView?, request: WebResourceRequest?, threatType: Int, callback: SafeBrowsingResponse?) {
        // Fail-open (re-audit R2): a throw here must not kill the
        // process — and must not leave a flagged page standing.
        // Back-to-safety is the fail-closed default for a Safe
        // Browsing hit.
        try {
            FulgurisLog.d("$ihs : onSafeBrowsingHit: $threatType")
            super.onSafeBrowsingHit(view, request, threatType, callback)
        } catch (t: Throwable) {
            FulgurisLog.e(t, "$ihs : onSafeBrowsingHit failed open")
            runCatching { callback?.backToSafety(true) }
        }
    }
}

/**
 * Maps an [SslError.primaryError] to Chrome's interstitial code
 * (spec 021 A-07). Pure — unit-tested.
 */
fun sslErrorCode(primaryError: Int): String = when (primaryError) {
    SslError.SSL_NOTYETVALID, SslError.SSL_EXPIRED, SslError.SSL_DATE_INVALID ->
        "NET::ERR_CERT_DATE_INVALID"
    SslError.SSL_IDMISMATCH -> "NET::ERR_CERT_COMMON_NAME_INVALID"
    SslError.SSL_UNTRUSTED -> "NET::ERR_CERT_AUTHORITY_INVALID"
    SslError.SSL_INVALID -> "NET::ERR_CERT_INVALID"
    else -> "NET::ERR_CERT_INVALID"
}

/**
 * Spec 025 H (§14): the SSL error details are joined with " - "
 * separators (1DM's shape) — no "❌ " prefix, no blank lines
 * between them. Pure, so the shape is testable without a WebView.
 */
fun joinSslErrorDetails(details: List<String>): String =
    details.joinToString(" - ")

/**
 * Fail-open wrapper for WebViewClient / WebChromeClient callbacks
 * (spec 025 crash-hardening, re-audit R2): every one of these
 * callbacks runs on the UI thread, where an uncaught throw kills
 * the whole process — and, combined with the crash loop, can loop
 * it. Any throw is logged and the callback's safe default is
 * returned, so the WebView carries on (a load proceeds, a dialog
 * falls back to the system default, a dead renderer is not
 * claimed). The pipeline's intercept guard is the same pattern;
 * this extends it to every other callback. Callbacks whose safe
 * default is more than a value (a permission that must be denied,
 * a finish that must still be booked) use their own try/catch
 * instead of this helper — see [WebPageClient.onPageFinished].
 * No global uncaught-exception handler: per-callback guards only.
 */
internal inline fun <T> failOpenCallback(name: String, default: T, block: () -> T): T {
    return try {
        block()
    } catch (t: Throwable) {
        FulgurisLog.e(t, "WebView callback $name failed open")
        default
    }
}
