package com.dreamsofts.neodm.fulguris

import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.sw.ServiceWorkerDownloadBridge
import com.dreamsofts.neodm.fulguris.view.WebPageTab

/**
 * The host the forked Fulguris core talks to.
 *
 * This replaces Fulguris's `WebBrowser` interface (a 292-line,
 * Activity-shaped contract with menu/tab-bar/bookmark callbacks the
 * Activity owned). The fork is hosted by a Compose screen, so this
 * interface keeps only what the core needs from its host:
 *
 * - tab bookkeeping (which WebView is current, tab list changes),
 * - page state (progress, URL/title/icon, SSL, history),
 * - user-facing prompts the core cannot show itself (dialogs, file
 *   chooser, fullscreen, long-press menu, download confirm),
 * - the download hand-off and the media-sniff hook.
 *
 * Everything menu/tab-bar/bookmark/history-screen shaped is the host's
 * own Compose code and is NOT on this interface: the host calls
 * [com.dreamsofts.neodm.fulguris.browser.TabsManager] directly.
 *
 * NeoDM code; not forked from Fulguris.
 */
interface FulgurisHost {

    /**
     * The host Activity's context, used to create WebViews. The host
     * (an Activity) returns itself; a WebView must be created with an
     * Activity context for popups / file chooser / dialogs to work.
     */
    val activityContext: android.content.Context

    // -- Tab bookkeeping ---------------------------------------------------

    /**
     * The core wants [view] displayed as the current tab.
     * [wasTabAdded] is true for a newly created tab, [previousTabClosed]
     * when the tab it replaces was closed, [goingBack] when cycling back.
     */
    fun setTabView(view: View, wasTabAdded: Boolean, previousTabClosed: Boolean, goingBack: Boolean)

    /** The number of open tabs changed. */
    fun updateTabNumber(number: Int)

    /** A tab was added / removed / changed / initialised. The host
     *  refreshes its tab-list state from the TabsManager. */
    fun notifyTabViewAdded()
    fun notifyTabViewRemoved(position: Int)
    fun notifyTabViewChanged(position: Int)
    fun notifyTabViewInitialized()

    /** The last tab was closed; the browser stays alive on an empty state. */
    fun showNoTabs()

    /** The user hit the tab cap. */
    fun onMaxTabReached()

    /** The tab the user opened from an external app was closed: the host
     *  should finish (Fulguris behaviour for single-tab ACTION_VIEW). */
    fun closeActivity(intent: Intent)

    /** Close the current tab if it is empty (no page loaded — e.g. a
     *  download link spawned a blank tab). No-op otherwise. */
    fun closeCurrentTabIfEmpty()

    /** Whether the current session is incognito. */
    fun isIncognito(): Boolean

    /**
     * Bind a freshly created [view] to the incognito WebView profile
     * (isolated cookies/storage), when the host supports multi-profile
     * incognito. Called by the core from the tab's WebView creation,
     * before anything loads. A host without profile support leaves
     * this a no-op and reports incognito unavailable instead (so an
     * incognito tab is never silently pseudo-incognito).
     */
    fun bindIncognitoProfile(view: View)

    /**
     * The cookies for [url] from the profile that owns [tab]
     * (incognito tabs read the private profile's store, normal tabs
     * the default one). Used by the download hand-off so a session
     * cookie travels with the download — and so an incognito tab's
     * cookies never leak into the normal jar or vice versa. Null when
     * the tab is unknown or there is no cookie.
     */
    fun cookiesForTab(tab: WebPageTab, url: String): String?

    // -- Page state --------------------------------------------------------

    /** A tab became the current tab, or a tab was updated. The tab's
     *  WebView may be null (frozen or crashed tab): the host shows the
     *  empty / NTP state in that case, never crashes. */
    fun onTabChanged(tab: WebPageTab)

    /** A tab started loading a page. */
    fun onPageStarted(tab: WebPageTab)

    /**
     * Re-arm ONLY the crash-loop startup marker for [tab] (spec 025
     * §13, N2 residual, final re-audit tabs-crash 2026-12-03): the
     * core calls this at the START of `onPageStarted`, before the
     * fallible per-site settings work, so a throw later in the
     * start still leaves the marker armed for that load. The full
     * [onPageStarted] call at the end of the start re-arms again
     * (idempotent) and does the rest of the start bookkeeping.
     * Default no-op; the app host overrides it to re-arm SafeMode
     * for the current tab.
     */
    fun rearmCrashMarker(tab: WebPageTab) = Unit

    /** A tab finished loading a page. */
    fun onPageFinished(tab: WebPageTab)

    /** A tab's URL / title / favicon changed. */
    fun onTabChangedUrl(tab: WebPageTab)
    fun onTabChangedTitle(tab: WebPageTab)
    fun onTabChangedIcon(tab: WebPageTab)

    /** Loading progress (0–100) for a tab. */
    fun onProgressChanged(tab: WebPageTab, progress: Int)

    /** The SSL state of the current page changed. */
    fun updateSslState(sslState: SslState)

    /**
     * A URL was visited: record it in history. The tab is passed so
     * the host can enforce the incognito rule (spec 021 A-02) — an
     * incognito tab's visits are never recorded.
     */
    fun updateHistory(tab: WebPageTab, title: String?, url: String)

    /** The user single-tapped the page (dismiss transient UI). */
    fun onSingleTapUp(tab: WebPageTab)

    /** A tab's renderer process died; the host shows the crashed state
     *  and offers reload. */
    fun onRenderProcessGone(tab: WebPageTab)

    /**
     * A main-frame load failed (network error or HTTP status >= 400).
     * The host shows the failed-load state (URL + reason + retry)
     * instead of leaving a blank page. Subresource failures never
     * arrive here.
     */
    fun onPageError(tab: WebPageTab, url: String, errorCode: Int, description: String?)

    /**
     * A blob download reported progress (0–100). [phase] is
     * "Downloading" while the page's blob is being read and "Saving"
     * while the bytes are being written to disk (spec 021 A-17) — the
     * bar must not jump back to 0 between the two phases.
     */
    fun onBlobDownloadProgress(percent: Int, phase: String = "Downloading")

    /** A blob download failed (after [onBlobDownloadProgress] started) — the host clears the progress UI. */
    fun onBlobDownloadFailed()

    // -- Special URLs ------------------------------------------------------

    /**
     * Handle a `fulguris://` / `about:` URL the core cannot render
     * itself (bookmarks, history, downloads screens). Returns true if
     * the host handled it. Home / incognito are handled by the host
     * showing the Compose NTP.
     */
    fun onSpecialUrl(url: String): Boolean

    // -- Resource interception (media sniff) --------------------------------

    /**
     * A page resource is about to load. The host runs NeoDM's media
     * sniffer over it (video/audio detection for the capture panel).
     * Returning a [WebResourceResponse] short-circuits the load (used
     * by the host for nothing today — the core's AdBlocker already
     * answered first); returning null loads normally.
     */
    fun onPageResource(request: WebResourceRequest, pageUrl: String): WebResourceResponse?

    // -- Prompts the core cannot show itself --------------------------------

    /** Show a short message (snackbar / toast). */
    fun showMessage(message: String)

    /**
     * Spec 025 H (§12) + 2026-12-03 gap audit A6/A7: tab-view
     * construction failed (e.g. a broken system WebView throws from
     * the WebView constructor) on a restore / duplicate / import /
     * recover path — the non-cancelable tab-creation error dialog,
     * with the exception detail ([detail] = error message +
     * exception class, 1DM's dialog content). Its dismiss closes
     * the browser when zero tabs remain. The default falls back to
     * a plain message (hosts without the dialog surface); the app
     * host overrides it with the real dialog.
     */
    fun onTabCreateFailed(detail: String?) {
        showMessage(detail?.takeIf { it.isNotBlank() } ?: "The tab couldn't be created.")
    }

    /** A `file://` URL was blocked: confirm before loading it.
     *  [onNegativeClick] runs when the user declines (used by the
     *  external-intent permission ask to fall back to the home tab);
     *  callers that only care about confirmation leave it unset. */
    fun showBlockedLocalFileDialog(
        onPositiveClick: () -> Unit,
        onNegativeClick: (() -> Unit)? = null
    )

    /** HTTP authentication challenge. */
    fun showHttpAuthDialog(
        host: String,
        realm: String,
        onResult: (username: String?, password: String?) -> Unit
    )

    /**
     * SSL error on a page. The host shows Chrome's full-page
     * interstitial (domain + NET::ERR_ code + [message]) and answers
     * with the user's choice (true = proceed anyway for this one
     * load, false = back to safety). The bypass is never persisted.
     * [url] is the full attempted URL (spec 023 B-02): a new tab
     * whose load died here never committed a URL, so the host keeps
     * this URL visible in the omnibox while the interstitial is up.
     */
    fun showSslErrorDialog(domain: String, code: String, message: String, url: String, onResult: (proceed: Boolean) -> Unit)

    /**
     * A page's JS dialog (`alert` / `confirm` / `prompt` /
     * `beforeunload`) — the host shows its themed dialog and answers
     * with the user's choice (null = dismissed / cancelled). [kind]
     * is one of "alert", "confirm", "prompt", "beforeunload".
     */
    fun showJsDialog(kind: String, url: String, message: String, defaultValue: String, onResult: (String?) -> Unit)

    /** A form resubmission was requested. */
    fun showFormResubmissionDialog(
        onResend: () -> Unit,
        onCancel: () -> Unit
    )

    /**
     * A page wants the device location. The host shows the dialog (with
     * a "don't ask again" option), then — if the user allows — requests
     * the Android location permissions and reports the final outcome.
     * If the Android permission is missing but WebView still holds a
     * stored grant for this origin, the host clears it first
     * (GeolocationPermissions.clear(origin)) so the prompt fires again
     * instead of failing silently. [remember] is true when the user
     * asked the choice to be remembered for this domain.
     */
    fun showGeolocationDialog(
        origin: String,
        onResult: (granted: Boolean, remember: Boolean) -> Unit
    )

    /**
     * Request Android runtime permissions (WebRTC camera/mic, storage
     * on API < 33, location after the geolocation dialog). The host
     * (an Activity) runs the system permission flow and reports
     * whether ALL requested permissions were granted.
     */
    fun requestAndroidPermissions(
        permissions: Array<String>,
        onResult: (granted: Boolean) -> Unit
    )

    /** A page wants camera / microphone (WebRTC). The host shows the
     *  resource dialog, then requests the Android permissions, and
     *  reports the final decision. */
    fun onWebRtcPermissionRequest(
        origin: String,
        resources: Array<String>,
        onDecision: (granted: Boolean) -> Unit
    )

    /**
     * A link wants to open another app. The core resolved the apps that
     * can handle the link ([options] — one entry per app, with the
     * intent to launch). The host shows the choice (single app: confirm
     * dialog with icon + label; several apps: a picker) with a "don't
     * ask again" option and reports the chosen app (null = stay in the
     * browser) plus whether the choice should be remembered for this
     * domain. The CORE launches the chosen intent itself.
     */
    fun showAppLaunchDialog(
        options: List<AppLaunchOption>,
        onResult: (chosen: AppLaunchOption?, remember: Boolean) -> Unit
    )

    /**
     * Long-press on a link / image. The host shows the long-press menu
     * (open in new tab, download, copy, share…) and performs the
     * chosen action itself — it owns the TabsManager, the engine and
     * the clipboard, so the tab only reports what was pressed.
     * [linkText] is the anchor's text (spec 021 B-07 — "Copy link
     * text"), from `requestFocusNodeHref`; null for a bare image.
     */
    fun showLongPressMenu(
        linkUrl: String?,
        imageUrl: String?,
        linkText: String? = null,
    )

    /** Find-in-page result. */
    fun onFindResult(activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean)

    // -- File chooser / fullscreen ------------------------------------------

    fun openFileChooser(uploadMsg: ValueCallback<Uri>)
    /**
     * A page's `<input type=file>` wants the system picker. The
     * page's `accept` types and `multiple` flag travel with the
     * request (spec 021 A-10) so the picker offers the right files.
     */
    fun showFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>,
        multiple: Boolean,
    )

    fun onShowCustomView(
        view: View,
        callback: WebChromeClient.CustomViewCallback,
        requestedOrientation: Int
    )

    fun onHideCustomView()

    // -- Windows --------------------------------------------------------------

    /**
     * A page wants to open a new window (`target=_blank` /
     * `window.open`). [isUserGesture] is false for an unsolicited
     * pop-up, which the host blocks. [popupUrl] is the popup's URL
     * from the §3.4 script token (null until Batch D installs it —
     * the host falls back to the opener URL for the notice).
     * [disableNewWindow] is the one-shot veto from the JS layer.
     * Returns true only once the new tab exists and the [resultMsg]
     * was delivered to it. (Fulguris returned true unconditionally —
     * the known wart; the fork does not copy it.)
     */
    /** A page wants a new window (target=_blank / window.open). [tab] is the opener — its domain is the pop-up's source (spec 021 B-09). */
    fun onCreateWindow(
        tab: WebPageTab,
        resultMsg: Message,
        isUserGesture: Boolean,
        popupUrl: String? = null,
        disableNewWindow: Boolean = false,
    ): Boolean

    /** A page asked to close its own window (`window.close()`). */
    fun onCloseWindow(tab: WebPageTab)

    /**
     * A Cloudflare challenge page was detected (spec 025 Batch D,
     * UX-34 — the §3.3 DDOS script's `checkDDOSPage` reported
     * evidence). The host shows the Cloudflare-issue dialog with
     * a live preview of [url]. Default no-op; the app host
     * overrides it (the dialog lives in OUR UI).
     */
    fun onCloudflareChallengeDetected(url: String, title: String) = Unit

    /**
     * The device's System WebView does not support AndroidX
     * `DOCUMENT_START_SCRIPT` (spec 025 Batch D, §3): the
     * document-start scripts were NOT installed and the features
     * that depend on them degrade to intercept-only. Default
     * no-op; the app host overrides it to log the degradation in
     * Debug logs.
     */
    fun onDocumentStartUnsupported() = Unit

    /**
     * The device's System WebView lacks a feature flag the
     * service-worker download bridge needs (spec 025 Batch E, §4
     * — one of `SERVICE_WORKER_BASIC_USAGE`,
     * `SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST`,
     * `WEB_MESSAGE_LISTENER`, `DOCUMENT_START_SCRIPT`): the bridge
     * was NOT installed on this tab and service-worker downloads
     * fall back to the normal path. Default no-op; the app host
     * overrides it to log the missing bridge in Debug logs.
     */
    fun onServiceWorkerBridgeUnsupported() = Unit

    /**
     * A service-worker download is ready (spec 025 Batch E, §4):
     * the page's worker validated the fetch and [prepared] is
     * streaming — drain it with [Prepared.writeTo] into the
     * download's file. Default no-op; Batch G1 implements it in
     * the app host (the `DownloadInfo` whose source is the bridge
     * stream, `SourceType.SERVICE_WORKER`). The bridge never calls
     * this itself — Batch F's sniffer calls `prepare` with a
     * callback that routes here.
     */
    fun onServiceWorkerDownloadReady(prepared: ServiceWorkerDownloadBridge.Prepared) = Unit

    /**
     * A tab's WebView was created (spec 025 Batch F, §5): the
     * document-start scripts and the service-worker bridge are
     * installed, and the JsBridge exists. Default no-op; the app
     * host overrides it to set the tab's media-capture sink
     * (`tab.mediaCaptureSink = sniffer.captureSink(tabId)`) so the
     * bridge's `handleM3u8Url` decisions reach the sniffer.
     */
    fun onTabWebViewCreated(tab: WebPageTab) = Unit

    /**
     * A tab's WebView creation reached a stage boundary (Lane A
     * deep-diagnostics, phone verdict #3 Bug A): the core reports
     * each stage so the host can log it in NeoLog — the last
     * stage before a tab-load crash names where creation died.
     * [tabId] is the tab's view id; [stage] is one of "start",
     * "client-built", "profile-bound", "settings-applied",
     * "doc-start-installed", "sw-bridge-installed", "created";
     * [urlHost] is the tab URL's host ("-" when unknown) — never
     * a full URL. Default no-op; the app host overrides it.
     * The core wraps every call in runCatching, so a throwing
     * host can never break tab creation.
     */
    fun onTabCreateStage(tabId: Long, stage: String, urlHost: String) = Unit

    /**
     * A main-frame navigation stalled (Lane D, sim run 5 S04/S05):
     * progress stuck below 100 with no resource/error for 30 s —
     * OVH tarpitting the navigation GET after the run's 429s, a
     * stall otherwise invisible until Maestro's 60 s wait died.
     * [urlHost] is the navigation target's host ("-" when unknown)
     * — never a full URL. [progress] is the stuck WebView progress;
     * [stalledMs] is the load's age when the stall was reported.
     * Default no-op; the app host overrides it to log the stall in
     * NeoLog. The core also logs it via FulgurisLog, so it is
     * visible in logcat without the override. The core wraps every
     * call in runCatching, so a throwing host can never break the
     * load. Fires at most once per navigation.
     */
    fun onNavigationStalled(tab: WebPageTab, urlHost: String, progress: Int, stalledMs: Long) = Unit

    /**
     * A ServiceWorker bridge event (phone-crash fix, owner order
     * 2026-12-05 — "advanced logs in the APK"): the bridge
     * received a non-String `WebMessageListener` message and
     * reports what it did with it, so the phone Debug-logs export
     * shows the decision instead of a crash. [detail] is one
     * preformatted line (payload type + decision — e.g.
     * "type=arraybuffer size=41 decision=ignored-malformed");
     * never a payload, never a full URL. Default no-op; the app
     * host overrides it to log the line in NeoLog. The core also
     * logs it via FulgurisLog, so it is visible in logcat without
     * the override. The core wraps every call in runCatching, so
     * a throwing host can never break the bridge.
     */
    fun onSwBridgeMessage(tab: WebPageTab, detail: String) = Unit

    /**
     * A banner was clicked (spec 025 Batch F, §5 —
     * `handleBannerClick`): the banner JSON (its `url` / `href` /
     * `link` field). Default no-op; the app host overrides it to
     * route the URL through the sniffer's `handleBannerClick` (and
     * open the tab when one is found).
     */
    fun onBannerClick(bannerJson: String) = Unit

    /**
     * The Grabber's link capture (spec 025 Batch F, §5 —
     * `grabDownloadLink(urls, ints, ...)`): capture each URL into
     * the sniffer's store. Default false (nothing captured); the
     * app host overrides it to delegate to the sniffer.
     */
    fun grabDownloadLink(urls: List<String>, flags: List<Int>): Boolean = false

    /**
     * The generic-video-link lookup (spec 025 Batch F, §5 —
     * `getGenericVideoLink(url, ...)`): the tab's captured video
     * link for a page URL. Default null; the app host overrides it
     * to delegate to the sniffer.
     */
    fun getGenericVideoLink(url: String): String? = null

    /**
     * Whether a URL is already captured (spec 025 Batch F, §5 —
     * `isUrlCaptured(url)`). Default false; the app host overrides
     * it to delegate to the sniffer.
     */
    fun isUrlCaptured(url: String): Boolean = false

    // -- Downloads ------------------------------------------------------------

    /**
     * A download was requested (link, Content-Disposition, or a
     * `<a download>` the WebView routed here). The host shows the
     * download-editor dialog and hands the confirmed download to
     * NeoDM's engine. `request.isBlob` is false here — blob downloads
     * arrive via [onBlobDownloadSaved].
     */
    fun onDownloadRequested(request: BrowserDownloadRequest)

    /** A blob download's bytes were read out of the page and saved.
     *  The host shows the completed state / lets the user open it. */
    fun onBlobDownloadSaved(filename: String, uri: Uri)

    /**
     * A page is about to fetch a large / attachment response as a blob
     * (BlobHook). The host asks the user BEFORE the body is fetched
     * and reports the decision; the core resumes or cancels the fetch
     * in the page accordingly.
     */
    fun showBlobDownloadConfirm(
        filename: String,
        fileType: String,
        size: String,
        onConfirm: (confirmed: Boolean) -> Unit
    )
}

/**
 * One app that can handle a link the page wants to open outside the
 * browser. The core resolves these from the PackageManager; the host
 * shows them and the core launches the chosen [intent].
 *
 * NeoDM code; not forked from Fulguris.
 */
data class AppLaunchOption(
    /** App label, e.g. "Spotify". */
    val label: String,
    /** App icon, if the PackageManager could load one. */
    val icon: Drawable?,
    /** The intent to launch for this app. */
    val intent: Intent
)
