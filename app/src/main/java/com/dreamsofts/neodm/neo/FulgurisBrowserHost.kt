package com.dreamsofts.neodm.neo

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import android.print.PrintManager
import androidx.webkit.WebViewCompat
import com.dreamsofts.neodm.BuildConfig
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.browser.BrowserDownloadInfo
import com.dreamsofts.neodm.browser.DownloadHandoff
import com.dreamsofts.neodm.browser.DownloadInfoBuilder
import com.dreamsofts.neodm.browser.DownloadRefresh
import com.dreamsofts.neodm.browser.MegaTokenStore
import com.dreamsofts.neodm.browser.IncognitoManager
import com.dreamsofts.neodm.browser.NavHistoryEntry
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.browser.SiteSettingsResolver
import com.dreamsofts.neodm.browser.adblock.AdBlockDecision
import com.dreamsofts.neodm.browser.adblock.AdBlockEngineHolder
import com.dreamsofts.neodm.browser.adblock.FilterResourceType
import com.dreamsofts.neodm.browser.adblock.ScriptletCatalog
import com.dreamsofts.neodm.browser.canonicalPermissionHost
import com.dreamsofts.neodm.data.HlsAesKeyStore
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.fulguris.sw.ServiceWorkerDownloadBridge
import com.dreamsofts.neodm.fulguris.sw.SwProbeRouter
import com.dreamsofts.neodm.fulguris.adblock.FilterEngineAdBlock
import com.dreamsofts.neodm.fulguris.adblock.PopupDecision
import com.dreamsofts.neodm.fulguris.adblock.PopupHandling
import com.dreamsofts.neodm.fulguris.adblock.PopupPolicy
import com.dreamsofts.neodm.fulguris.adblock.ResourceTypeHintWaiter
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.browser.SessionsManager
import com.dreamsofts.neodm.fulguris.browser.TabModelFromBundle
import com.dreamsofts.neodm.fulguris.browser.TabPreviewStore
import com.dreamsofts.neodm.fulguris.browser.TabsManager
import com.dreamsofts.neodm.fulguris.browser.formatTabCreateFailureDetail
import com.dreamsofts.neodm.fulguris.constant.Uris
import com.dreamsofts.neodm.fulguris.favicon.FaviconModel
import com.dreamsofts.neodm.fulguris.ssl.SslState
import com.dreamsofts.neodm.fulguris.utils.isHomeUri
import com.dreamsofts.neodm.fulguris.utils.isIncognitoUri
import com.dreamsofts.neodm.fulguris.view.FreezableBundleInitializer
import com.dreamsofts.neodm.fulguris.view.HomePageInitializer
import com.dreamsofts.neodm.fulguris.view.IncognitoPageInitializer
import com.dreamsofts.neodm.fulguris.view.LayerType
import com.dreamsofts.neodm.fulguris.view.NewTabPosition
import com.dreamsofts.neodm.fulguris.view.NoOpInitializer
import com.dreamsofts.neodm.fulguris.view.RenderingMode
import com.dreamsofts.neodm.fulguris.view.ResultMessageInitializer
import com.dreamsofts.neodm.fulguris.view.UrlInitializer
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.dreamsofts.neodm.fulguris.view.WebViewEx
import com.dreamsofts.neodm.fulguris.view.webrtc.WebRtcPermissionsModel
import com.dreamsofts.neodm.logging.LastStageMarker
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.runtime.SafeMode
import com.dreamsofts.neodm.logging.WebViewSettingsSnapshot
import com.dreamsofts.neodm.network.DownloadHttpClient
import com.dreamsofts.neodm.vsengine.InMemoryVsMediaBodyStore
import com.dreamsofts.neodm.vsengine.VS_SNIFFER_INJECTION_JS
import com.dreamsofts.neodm.vsengine.VsCaptureSettings
import com.dreamsofts.neodm.vsengine.VsCookieProvider
import com.dreamsofts.neodm.vsengine.VsDiagnostics
import com.dreamsofts.neodm.vsengine.VsPageFetcher
import com.dreamsofts.neodm.vsengine.VsRegistry
import com.dreamsofts.neodm.vsengine.VsRequest
import com.dreamsofts.neodm.vsengine.VsResolver
import com.dreamsofts.neodm.vsengine.VsSnifferEngine
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsTransferKind
import com.neodm.ui.model.BrowserHostBridge
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.BlobDownloadProgress
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.HttpAuthInfo
import com.neodm.ui.model.JsDialogInfo
import com.neodm.ui.model.JsDialogKind
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.PermissionRequestInfo
import com.neodm.ui.model.extensionOf
import com.neodm.ui.model.hostOf
import com.neodm.ui.model.isDailyCapReached
import com.neodm.ui.model.shouldBlockRoamingStart
import com.neodm.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import java.io.OutputStream
import java.util.UUID

/**
 * The real browser host for the v2 UI — Fulguris-core edition (spec 019).
 *
 * Replaces [NeoBrowserHost] / `SystemWebViewEngine` (spec 015): the tab
 * engine is now the forked Fulguris core (`:fulguris-core` —
 * [TabsManager] + [WebPageTab] + [WebViewEx]), and this host is the
 * `FulgurisHost` that wires it to NeoDM's UI state ([NeoState]),
 * settings ([BrowserPrefsStore]), download engine (via the editor),
 * and incognito profiles ([IncognitoManager]).
 *
 * What changed vs the old host, and why:
 * - Tab identity is the Fulguris tab id (`WebPageTab.id: Int`, exposed
 *   to the UI as `engineTabId = id.toString()`). The old engine used
 *   UUID strings; the UI never sees the difference.
 * - Tabs persist in the core's session files (`SESSIONS` bundle +
 *   `SESSION_<name>`), NOT in [TabStore]. [TabStore] is read ONCE on
 *   first run (a migration from the Beta.2 tabs) and then never
 *   written again.
 * - Recently closed is host-owned (the core's stack has no tab ids —
 *   the host captures each tab's [Bundle] before deleting it, so a
 *   restore-by-id is exact).
 * - Tab groups are host-owned too (`tabGroups: tab id -> groupId`):
 *   the Fulguris core has no group field, so grouping is UI-side
 *   metadata until/unless the core gains one.
 * - The core's `DomainSettings` is synchronous while
 *   [BrowserPrefsStore] is a suspend DataStore, so the host keeps an
 *   in-memory cache of the site-settings / permissions / launch-app /
 *   SSL maps (loaded at startup, refreshed on every write). A domain
 *   with no stored override falls back to the global defaults.
 * - JS dialogs keep the WebView's default (system) behaviour — the
 *   forked chrome client does not route them to the host, so the
 *   bridge's `answerJs*` methods are no-ops (the system dialog
 *   answers itself). This matches Chrome's own dialogs.
 * - Incognito is per tab (not a global mode): `isIncognito()` means
 *   "the next tab created is incognito, or the current tab is
 *   incognito" (the core reads it in `newTab` and for
 *   `target=_blank` spawns).
 * - Ad-block toggling reloads the open tab (spec 021 B-13): the
 *   core's blocker reads the flag per request (`enabled` and
 *   `isSiteExempt` are lambdas), so a toggle only changes what the
 *   page shows after a reload — the global toggle and the per-site
 *   exemption both reload the current tab.
 *
 * The host is created once per app launch (MainActivity) and lives
 * for the process. It never touches the network, the engine, or the
 * disk on the UI thread except through [hostScope].
 */
class FulgurisBrowserHost(
    context: Context,
    private val state: NeoState,
    /**
     * Spec 025 Batch F (UX-28): the stored HLS AES keys (injected
     * by MainActivity — the Hilt @Singleton over the
     * `neodm_settings` DataStore; a second DataStore instance on
     * the same file would corrupt it, so the host never builds its
     * own). Null in tests — the HLS-keys section hides then.
     */
    val hlsAesKeyStore: HlsAesKeyStore? = null,
    /**
     * Spec 025 Batch G1 (§10): the browser refresh coordinator
     * (injected by MainActivity; null in tests — the hand-off then
     * treats every capture as a normal download and the refresh
     * session never starts, which is the same outcome as no binding).
     */
    val refreshCoordinator: BrowserRefreshCoordinator? = null,
    /**
     * Spec 025 Batch G1 (UX-27): the MEGA login token's store
     * (injected by MainActivity — the EngineSettings-backed impl
     * over the `megaToken` DataStore key; null in tests — the MEGA
     * dialog hides the token field then). The token is a credential:
     * never logged, never in a row.
     */
    val megaTokenStore: MegaTokenStore? = null,
    /**
     * Crash-loop guard (spec 025 §13): the app's crash-loop guard
     * (injected by MainActivity — the Hilt @Singleton; null in
     * tests — the guard then reads "no crash" and the marker is
     * never touched). The host reads `lastStartCrashed` before the
     * session restore (drop the tab that was current when the
     * previous process died). Per-load marker (re-audit R1): every
     * new main-frame navigation of the current tab re-arms the
     * marker ([onPageStarted]) and every page finish clears it
     * ([onPageFinished]) — a start is clean only once its latest
     * load has finished, so a process death mid-load is always
     * recorded as a crash on the next start, not just a death
     * during the first load.
     */
    val safeMode: SafeMode? = null,
) : BrowserHostBridge, FulgurisHost {

    override val activityContext: Context = context
    private val appContext: Context = context.applicationContext
    private val application = appContext as android.app.Application

    /** The per-site settings + permissions store (MainActivity reads the search engine from it). */
    val prefsStore = BrowserPrefsStore(appContext)
    private val tabStore = TabStore(appContext)
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /**
     * B22: when each URL last got a suppression toast (see
     * [DownloadHandoff.suppressionToast]). Only touched from
     * [resolveDownload], which runs on [hostScope] (Main), so a
     * plain map is safe. Entries older than the cooldown are
     * pruned on write.
     */
    private val suppressionToastAtByUrl = mutableMapOf<String, Long>()
    private val incognitoManager = IncognitoManager()
    private val tabPreviewStore = TabPreviewStore(application)
    private val faviconModel = FaviconModel(application)
    private val sessionsManager = SessionsManager(application)

    /** The core's prefs, read live from NeoDM's state where it changes. */
    private val corePrefs = NeoFulgurisPrefs()

    /** The core's per-domain settings, backed by the in-memory cache. */
    private val domainSettings = NeoDomainSettings()

    /**
     * The §7 ad-block engine (spec 025 Batch C): the real three-engine
     * AdBlock (base / manual / temp, compiled filter lists, loadurl
     * rules, cosmetics), one per process, shared with Settings (the
     * controller). The per-site and global gates are wired live: the
     * engine reads them per request, so toggling the blocker needs no
     * rebuild.
     */
    private val adBlock = AdBlockEngineHolder.get(appContext).also { engine ->
        engine.isBlockAdForPage = { pageUrl ->
            domainSettings.adBlockEnabled(hostOf(pageUrl) ?: "")
        }
        engine.globalEnabled = { state.adBlock }
    }

    /**
     * The §7 engine seam for the pipeline (spec 025 Batch C): the
     * real engine behind the [NetworkAdBlock] interface. The decision
     * lambda calls the facade and maps its answer to the pipeline's
     * [NetworkDecision] (redirect / noopframe / empty responses);
     * the hint waiter consults the engine's compiled rules (generation
     * ≥ 0) and falls back to the extension hint.
     */
    private val networkAdBlock = FilterEngineAdBlock(
        isBlockAdForPage = { pageUrl -> adBlock.isBlockAd(pageUrl) },
        decide = { tabId, request, pageUrl, isMainFrame, isSubdocument, xhrConsumed, hint ->
            val decision = adBlock.getNetworkResponse(
                tabId = tabId,
                pageUrl = pageUrl,
                url = request.url.toString(),
                isBlockAd = adBlock.isBlockAd(pageUrl),
                headers = request.requestHeaders,
                mainFrame = isMainFrame,
                subdoc = isSubdocument,
                xhrConsumed = xhrConsumed,
                method = request.method,
                hint = (hint ?: ResourceTypeHint.fromUrl(request.url.toString())).toFilterResourceType(),
            )
            decision.toNetworkDecision(ScriptletCatalog::redirectResource)
        },
        skipTarget = { tabId, url, blocked -> adBlock.getUrlSkipTarget(tabId, url, blocked) },
        skipTargetWithPage = { tabId, url, pageUrl, blocked -> adBlock.getUrlSkipTarget(tabId, url, pageUrl, blocked) },
        cacheCosmetics = { pageUrl -> adBlock.cosmetics.cacheCosmeticFiltersInfo(pageUrl) },
        applyCosmetics = { pageUrl, evaluate -> adBlock.cosmetics.applyCosmeticFilters(pageUrl, evaluate) },
        hintWaiter = ResourceTypeHintWaiter(
            completedGeneration = { adBlock.engine.completedBaseGeneration },
            engineHintFor = { url -> adBlock.engine.hintFor(url, url)?.toResourceTypeHint() },
        ),
        // §7.5 block-page actions: allow once = a session-only
        // exception for the exact URL (temp engine — never
        // persisted), whitelist = the persisted site whitelist.
        // Both wait until the engine has picked the change up, then
        // reload the page so the user sees the result.
        allowOnceAction = { url ->
            hostScope.launch {
                adBlock.addTempExceptionAndWait(url)
                reloadCurrent()
            }
        },
        whitelistSiteAction = { host ->
            hostScope.launch {
                adBlock.addWhiteListAndWait(host)
                reloadCurrent()
            }
        },
        // Batch D (§3.1): the AJAX allow check — the facade's
        // getAjaxResponse (same rules, XHR type). Allowed only
        // when the engine answers Allowed (a Redirect is an
        // interception, not an allow — the script neuters it).
        ajaxAllowed = { tabId, pageUrl, url, method ->
            adBlock.getAjaxResponse(
                tabId = tabId,
                pageUrl = pageUrl,
                url = url,
                isBlockAd = adBlock.isBlockAd(pageUrl),
                headers = emptyMap(),
                method = method,
            ) == AdBlockDecision.Allowed
        },
        // Batch D (§3.8): the WebSocket allow check — the facade's
        // getNetworkResponse with the WEBSOCKET resource type.
        webSocketAllowed = { tabId, pageUrl, url ->
            adBlock.getNetworkResponse(
                tabId = tabId,
                pageUrl = pageUrl,
                url = url,
                isBlockAd = adBlock.isBlockAd(pageUrl),
                headers = emptyMap(),
                mainFrame = false,
                subdoc = false,
                xhrConsumed = false,
                method = "GET",
                hint = FilterResourceType.WEBSOCKET,
            ) == AdBlockDecision.Allowed
        },
    )

    private val tabsManager = TabsManager(
        application = application,
        homePageInitializer = HomePageInitializer(),
        incognitoPageInitializer = IncognitoPageInitializer(),
        noOpPageInitializer = NoOpInitializer(),
        prefs = corePrefs,
        sessionsManager = sessionsManager,
        domainSettings = domainSettings,
        networkAdBlock = networkAdBlock,
        faviconModel = faviconModel,
        webRtcPermissionsModel = WebRtcPermissionsModel(),
    ).also { it.host = this }

    init {
        // The Settings screen drives the engine through this controller
        // (lists, manual rules, whitelist, maintenance actions).
        state.adBlockController = adBlock
        // Spec 025 Batch G1 (§9): when the editor closes, the blob
        // it retained while open is released (the owner is dropped,
        // the blob itself stays for the download to read). Spec 025
        // §4/§9 (gap fix 2026-12-03, Gap 1): a SW Prepared the
        // editor held is closed too — but ONLY when the editor was
        // dismissed without starting the download. A confirm hands
        // the drain to the engine (NeoState records the confirmed
        // prepared id in `lastConfirmedSwPreparedId` BEFORE closing
        // the editor), so the close below must not kill a drain the
        // engine now owns.
        state.onDownloadEditorClosed = {
            editorBlobUrl?.let { releaseBlobForEditor(it) }
            editorBlobUrl = null
            editorSwPrepared?.let { drain ->
                if (drain.id != state.lastConfirmedSwPreparedId) {
                    runCatching { drain.close() }
                }
                editorSwPrepared = null
            }
            // B15 (CP-BRW-2): the file-URL tab closes only on a
            // confirm — the hand-off owns the download now, so the
            // bare file-URL tab has served its purpose. A dismiss
            // clears the pending record without closing: the user
            // may still want the tab (re-tap, or just the page).
            // The record is cleared either way — a later hand-off
            // records its own.
            if (state.lastEditorCloseWasConfirm) {
                pendingFileTabClose?.let { closeTabById(it.tabId.toString()) }
            }
            pendingFileTabClose = null
        }
        // Lane F (VS Engine): the picker hands a tapped variant to
        // the host, which resolves it and opens the download editor.
        state.onVsVariantPicked = { stream -> resolveVsVariant(stream) }
    }

    /**
     * Spec 025 Batch G1 (§9): opens the editor for a hand-off
     * `DownloadInfo`, 10 ms after the hand-off (1DM's `postDelayed`
     * — the WebView finishes its current work before the dialog
     * appears, so the editor never races the listener's thread).
     * A blob target is retained first (the editor's owner), so the
     * page's blob registry cannot evict it while the user decides.
     */
    private suspend fun openEditor(info: BrowserDownloadInfo) {
        if (info.isBlob) retainBlobForEditor(info.url)
        // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1): the editor
        // holds the SW drain until it closes — a dismiss closes it
        // (see onDownloadEditorClosed above), a confirm hands it to
        // the engine through the editor target.
        editorSwPrepared = info.swPrepared
        kotlinx.coroutines.delay(10)
        state.openDownloadEditorForInfo(info)
    }

    /** The SW drain the open editor holds (null = no SW download in the editor). */
    private var editorSwPrepared: com.dreamsofts.neodm.engine.SwPreparedDrain? = null

    /**
     * The blob-metadata reader (spec 025 §9.1, gap fix 2026-12-03,
     * Gap 8): evaluates the registry script on the tab's WebView
     * and returns the parsed metadata, or null. Null = the default
     * (evaluate on the current tab's WebView, 3 s budget — a
     * missing registry / dead WebView / timeout reads as "no
     * metadata", never a failure). Tests set a fake reader; the
     * production path never leaves this var set.
     */
    var blobMetadataReader: (suspend (WebPageTab?, String) -> DownloadHandoff.BlobMetadata?)? = null

    /**
     * B18 (CP-VS-7, P2-VS-2): the poster loader for the picker's
     * 40 dp tiles — the production [OkHttpVsPosterLoader], or a
     * fake in tests. Set on the host (like [blobMetadataReader]);
     * the sheet asks through `state.requestVsPoster` and the
     * activity wires the hook to [loadVsPoster].
     */
    var vsPosterLoader: VsPosterLoader = OkHttpVsPosterLoader()

    /** Loads a video poster through [vsPosterLoader] (IO thread, null on any failure). */
    suspend fun loadVsPoster(url: String, referer: String?, userAgent: String?): ImageBitmap? =
        withContext(Dispatchers.IO) { vsPosterLoader.load(url, referer, userAgent) }

    /** The blob URL the editor retained (null = none). */
    private var editorBlobUrl: String? = null

    /** Retains a blob for the editor (the `download-editor` owner). */
    private fun retainBlobForEditor(url: String) {
        editorBlobUrl = url
        val script = DownloadHandoff.buildBlobRetainScript(url, EDITOR_BLOB_OWNER)
        currentTab()?.webView?.evaluateJavascript(script, null)
    }

    /** Releases the editor's retain on a blob (the blob itself is kept). */
    private fun releaseBlobForEditor(url: String) {
        val script = DownloadHandoff.buildBlobReleaseScript(url, EDITOR_BLOB_OWNER, remove = false)
        currentTab()?.webView?.evaluateJavascript(script, null)
    }

    // ---- Live state (read by FulgurisBrowserPage / the UI) ----

    /** The current tab's WebView (the AndroidView displays it). */
    var currentView: WebViewEx? = null
        private set

    /** The current Fulguris tab id (null until the first tab exists). */
    var currentTabId: Int? by mutableStateOf(null)
        private set

    /** Bumped when the current tab's WebView object is recreated
     *  (renderer crash) — the page recomposes its AndroidView. */
    var viewGeneration by mutableIntStateOf(0)
        private set

    /** True once the core restored the session and the first tab is ready. */
    var tabsReady by mutableStateOf(false)
        private set

    /**
     * The tab id of a target=_blank / window.open tab whose
     * destination URL has not landed yet (spec 020), or null. The
     * tab's transport stays pending until its view is hosted; the
     * UI shows the tab's page (not the NTP) while this is set (see
     * [NeoState.pageTabPending]). Cleared when the URL lands, the
     * tab is left, or the tab closes.
     */
    private var pendingTransportTabId: Int? = null

    /**
     * The blocked pop-ups' transports + source domains (spec 021
     * B-09; Gap 13 / re-audit R-3 FIFO queue, 2026-12-03), held
     * until the user picks Show / Always allow / Dismiss in the
     * snackbar. A message can only be sent once. The old single
     * slot let a second blocked pop-up overwrite the first; the
     * queue holds every blocked pop-up in arrival order and the
     * notice shows the head (with a count of the rest).
     */
    private val pendingBlockedPopups = PendingPromptQueue<PendingBlockedPopup>()

    /** Clears the pending-transport state for [tab] once its destination has landed (or it is gone). */
    private fun clearPendingTransport(tab: WebPageTab) {
        if (pendingTransportTabId == tab.id) {
            pendingTransportTabId = null
            state.pageTabPending = false
        }
    }

    /** The fullscreen custom view (video), or null. */
    var fullscreenView: View? by mutableStateOf(null)
        private set

    // ---- Pending answers (one dialog at a time per kind) ----
    //
    // Spec 025 H (P-3, spec 022 deferred): the site-permission
    // requests (WebRTC + geolocation) share ONE FIFO queue
    // ([PendingPermissionQueue]) — the old single slot per kind let
    // two simultaneous requests clobber each other and left the
    // second callback unanswered. The host shows the head's dialog
    // only; on answer or dismiss it completes the head and shows
    // the next. (HTTP auth, SSL, JS, and form-resubmission keep
    // their own single slots — a page asks those one at a time.)

    private val pendingPermissions = PendingPermissionQueue()

    /**
     * Spec 025 H (§15): the transient per-host permission map —
     * session-only overrides (never persisted, never written to
     * disk). Consulted before the persisted store in both request
     * paths.
     */
    private val sessionPermissions = SessionPermissionOverrides()

    /**
     * Audit C2 (2026-12-03): the ask-before-open-new-tab requests
     * queue — the old single `pendingAskOpenTab` slot lost the
     * first transport when a second `window.open` arrived while
     * the first confirm was showing. One confirm shows at a time;
     * answering it opens/drops the head and shows the next.
     */
    private val pendingAskOpenTabs = PendingPromptQueue<PendingAskOpenTab>()
    private var pendingHttpAuthResult: ((String?, String?) -> Unit)? = null
    private var pendingSslResult: ((Boolean) -> Unit)? = null
    /**
     * Audit C1 (2026-12-03): the page JS dialogs queue — the old
     * single `pendingJsResult` slot clobbered the first tab's
     * dialog when a second tab's alert arrived, leaving the first
     * page's `JsResult` unanswered. One dialog shows at a time;
     * answering it completes the head and shows the next.
     */
    private val pendingJsDialogs = PendingPromptQueue<PendingJsDialog>()
    private var pendingFormResubmission: Pair<() -> Unit, () -> Unit>? = null
    private var pendingFileChooser: ValueCallback<Array<Uri>>? = null
    private var pendingLegacyFileChooser: ValueCallback<Uri>? = null
    private var pendingBlobConfirm: ((Boolean) -> Unit)? = null

    /** The filename of the blob currently downloading (spec 021 A-17) — the progress row's label. */
    private var currentBlobFilename: String? = null
    private var pendingLocalFile: Pair<() -> Unit, (() -> Unit)?>? = null
    private var pendingAppLaunch: ((AppLaunchOption?, Boolean) -> Unit)? = null

    // ---- Host-owned bookkeeping ----

    /** Tab id -> group id (the core has no group field — UI-side only). */
    private val tabGroups = mutableMapOf<Int, String?>()

    /** Recently closed tabs, most recent first (bundle captured before delete). */
    private val recentlyClosed = ArrayDeque<ClosedTabEntry>()

    /** Last saved session snapshot (url/title/incognito per tab) — dedupes [TabsManager.saveState]. */
    private var lastSavedTabSnapshot: List<Triple<String, String, Boolean>>? = null

    /** The current tab at the last save — part of the D1 dedup key (spec 022 R2-F1b). */
    private var lastSavedCurrentTabId: String? = null

    /** The previous tab's URL per tab id — the preview-capture guard (once per URL). */
    private val lastThumbnailUrlByTab = mutableMapOf<Int, String>()

    /** Last time a tab was the shown tab (epoch millis, core tab id) — the switcher's inactive group (spec 019 §4). */
    private val lastUsedAtByTab = mutableMapOf<Int, Long>()

    /**
     * Lane F (VS Engine wiring): one sniffer + registry per tab.
     * Created in [onTabWebViewCreated] (the WebView exists there),
     * cleared in [deleteTabAt]. The registry is the per-page video
     * list; the sniffer owns the probe transport + this tab's cookie
     * provider. Never shared across tabs — a tab's detections belong
     * to its own page.
     */
    private class VsTabWiring(
        val sniffer: VsSnifferEngine,
        val registry: VsRegistry,
        /** The page URL the registry was last started for (the startPage guard). */
        var lastPageUrl: String? = null,
        /** The job feeding this tab's videos into state (current tab only). */
        var videosJob: Job? = null,
        /** Lane G1: the tab's in-page playlist fetch transport (null = no WebView yet). */
        val pageFetchTransport: VsPageFetchTransport? = null,
    )

    /** Tab id → its VS Engine wiring. */
    private val vsWiringByTab = mutableMapOf<Int, VsTabWiring>()

    /**
     * B1 (CP-VS-5): the VS Engine's diagnostic sink — one line per
     * probe outcome + one per drop reason, written into NeoLog under
     * the `browser` tag with the `VS ` prefix the verdict lane
     * already parses. The three existing host log lines are untouched;
     * this only feeds the engine's own sink.
     */
    private val vsDiagnostics = VsDiagnostics { message -> NeoLog.i(LogTags.BROWSER, message) }

    /** The current tab's SSL state (recorded; the lock UI reads the URL scheme today). */
    private var currentSslState: SslState = SslState.None

    /**
     * Spec 025 H (§13): per-tab crash-retry counts (engine tab id →
     * crashes since the tab's last successful page finish). At the
     * threshold ([CRASH_RETRY_LIMIT]) the crash card offers no
     * Reload — only Close — so a crash-loop URL cannot loop
     * forever. A tab's count is dropped when it finishes a page or
     * is closed.
     */
    private val crashRetries = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /**
     * Spec 025 H (§13): the one-card guard — true while the crash
     * card is showing. `onRenderProcessGone` can fire off the main
     * thread (the renderer thread), so the guard is atomic where the
     * Compose state alone would race; every site that clears the
     * card clears this with it (see [clearCrashCard]).
     */
    private val crashCardShowing = java.util.concurrent.atomic.AtomicBoolean(false)

    private var nextLocalId = 1000L
    private var nextTabIncognito = false
    private var fullscreenTabId: Int? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    /** Beta.2 tabs awaiting the one-time TabStore import (null = none / already imported). */
    private var tabStoreImportPending: List<PersistedTab>? = null

    init {
        // Spec 025 Batch A (§1): the Debug-logs export header
        // carries the current tab's WebView settings — the provider
        // reads them live, so the export always proves the
        // configuration the report was taken with.
        NeoLog.webViewSettingsProvider = ::currentWebViewSettingsSnapshot
        // The link menu's Copy / Share (set here — the host owns the
        // clipboard and the share intent; the state only holds hooks).
        state.onCopyLink = { url ->
            com.dreamsofts.neodm.quickaccess.ClipboardWriter.copy(appContext, url)
            state.toast("Link copied")
        }
        state.onShareLink = { url ->
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            appContext.startActivity(
                Intent.createChooser(intent, "Share link")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        // The site-info sheet (the omnibox lock icon): the host fills
        // the site's settings + permissions from the store, and
        // persists + applies the user's changes.
        state.onSiteInfoOpened = { host ->
            hostScope.launch {
                state.siteInfoSettings = prefsStore.get(host)
                state.siteInfoPermissions = prefsStore.all()[host.lowercase()] ?: emptyMap()
            }
        }
        state.onSiteSettingsChanged = { host, settings ->
            // Apply first, persist after: the user sees the change
            // immediately (the tab re-lays out / reloads now), and
            // the DataStore write follows fire-and-forget. (The
            // apply used to sit inside the launch, so a slow write
            // delayed the visible change.)
            // The per-site ad-blocker exemption is read before the
            // refresh — flipping it must reload, or the open tab
            // keeps the old blocking (spec 021 B-13, same as the
            // global toggle: the blocker reads the flag per request,
            // so only a reload changes what the page shows).
            val adBlockOffChanged =
                domainSettings.siteSettings(host).adBlockerOff != settings.adBlockerOff
            // Spec 025 F-SCRIPTS residual 2: the WebRTC leak guard is
            // injected at document start, so a toggle change only
            // reaches the page on a reload — same as the ad-block
            // exemption above.
            val webRtcLeakChanged =
                domainSettings.siteSettings(host).blockWebRTCLeak != settings.blockWebRTCLeak
            domainSettings.refreshSiteSettings(host, settings)
            state.siteInfoSettings = settings
            // Compat batch: the VS Engine reads its per-site
            // settings live — capture off clears the picker at
            // once (no reload), capture on re-injects the hooks
            // (the script re-scans), and the additional lists
            // refresh as window vars.
            hostScope.launch {
                currentTab()?.let { tab ->
                    runCatching {
                        applyVsCaptureSettings(tab)
                        injectVsSniffer(tab)
                    }
                }
            }
            currentTab()?.let { tab ->
                // The tab re-reads its domain settings on the next
                // load; desktop mode applies immediately (UA swap
                // + reload, spec 021 A-04 — the server already
                // served mobile HTML, so a UA swap alone changes
                // nothing on screen). One reload covers both changes.
                var needsReload = adBlockOffChanged || webRtcLeakChanged
                if (tab.desktopMode != settings.desktopMode) {
                    tab.desktopMode = settings.desktopMode
                    needsReload = true
                }
                if (needsReload) tab.reload()
                // Spec 021 A-16: text size applies live — WebView
                // re-lays out on a textZoom change, no reload.
                tab.webView?.settings?.textZoom = settings.textZoom
            }
            hostScope.launch { prefsStore.set(host, settings) }
        }
        state.onSitePermissionChanged = { host, permission, grant ->
            hostScope.launch {
                prefsStore.set(host, permission, grant)
                domainSettings.refreshSitePermission(host, permission, grant)
                state.siteInfoPermissions = prefsStore.all()[host.lowercase()] ?: emptyMap()
                // Spec 021 B-05: the global list follows every change.
                state.loadAllSitePermissions(domainSettings.allSitePermissions())
            }
        }
        // Spec 021 (B-06): a browser privacy setting changed — re-apply
        // it to the current tab. Header changes (Data saver, DNT, GPC)
        // only reach the page on a reload; Safe Browsing and text size
        // apply in place. The global text size skips tabs with a stored
        // per-site textZoom (A-16: the per-site value wins).
        state.onBrowserSettingsChanged = { reload ->
            currentTab()?.let { tab ->
                tab.reapplyRequestHeaders()
                tab.reapplySafeBrowsing()
                val domain = runCatching { android.net.Uri.parse(tab.url).host }.getOrNull()
                if (domain != null && !domainSettings.hasSiteTextZoom(domain)) {
                    tab.webView?.settings?.textZoom = state.textScale + 50
                }
                if (reload) tab.reload()
            }
        }
        // Spec 025 UX-11: the gesture override changed — re-apply the
        // exclusion rects + swipe detector to the current tab's WebView.
        state.onGestureOverrideChanged = { applyGestureOverride() }
        state.onConfirmBlobDownload = { request, name ->
            currentTab()?.downloadListener?.confirmBlobDownload(request.copy(filename = name))
        }
        // Load the site-settings cache, then the one-time TabStore
        // import check, then start the core's session restore.
        hostScope.launch {
            domainSettings.loadAll(prefsStore)
            // Spec 021 B-05: the global site-permissions list loads with the cache.
            state.loadAllSitePermissions(domainSettings.allSitePermissions())
            val saved = tabStore.load()
            // Spec 022 (E-5): the persisted Recently closed list seeds
            // the in-memory stack (empty Bundles — the WebView state
            // does not survive a restart, only the URL + title do).
            // The entries carry the core tab ids as strings; a
            // non-numeric id is skipped, never a crash.
            val savedClosed = tabStore.loadClosed()
            for (persisted in savedClosed.take(MAX_RECENTLY_CLOSED)) {
                val tabId = persisted.id.toIntOrNull() ?: continue
                recentlyClosed.addLast(
                    ClosedTabEntry(tabId, Bundle(), persisted.title ?: "", persisted.url),
                )
            }
            syncRecentlyClosed()
            val fulgurisHasSession = sessionsManager.sessionExists(DEFAULT_SESSION_NAME)
            if (saved.isNotEmpty() && !fulgurisHasSession) {
                tabStoreImportPending = saved
            }
            // Crash-loop guard (spec 025 §13): the previous process
            // died before its startup marker was cleared
            // (`SafeMode.lastStartCrashed`) — the tab that was
            // current then is dropped from the restore instead of
            // being re-loaded. Set before `setupTabs()`: the flag is
            // consumed once by `initializeTabs()` inside it.
            tabsManager.dropCrashedTabOnRestore = safeMode?.lastStartCrashed == true
            tabsManager.doOnceAfterInitialization { importTabStoreTabs() }
            tabsManager.setupTabs()
        }
    }

    // ---- FulgurisCorePreferences (the core's view of NeoDM settings) ----

    private inner class NeoFulgurisPrefs : FulgurisCorePreferences {
        override val homepage: String = Uris.FulgurisHome
        override val userAgent: String = runCatching {
            WebSettings.getDefaultUserAgent(appContext)
        }.getOrElse { DESKTOP_USER_AGENT }
        override val desktopUserAgent: String = DESKTOP_USER_AGENT
        override val textEncoding: String = "UTF-8"
        override val newTabPosition: NewTabPosition = NewTabPosition.AFTER_CURRENT_TAB
        override val maxTabCount: Int = 10000
        override val restoreTabsOnStartup: Boolean get() = state.restoreTabsOnStartup
        override val popupsEnabled: Boolean = true
        override val loadImages: Boolean = true
        override val forceZoom: Boolean = false
        override val browserTextSize: Int get() = state.textScale // textZoom = browserTextSize + 50
        override val textReflowEnabled: Boolean = false
        override val doNotTrackEnabled: Boolean get() = state.dntEnabled
        override val saveDataEnabled: Boolean get() = state.dataSaver
        override val gpcEnabled: Boolean get() = state.gpcEnabled
        override val safeBrowsingEnabled: Boolean get() = state.safeBrowsing
        override val removeIdentifyingHeadersEnabled: Boolean = false
        override val webRtcEnabled: Boolean = true
        override val savePasswordsEnabled: Boolean = true
        override val renderingMode: RenderingMode = RenderingMode.NORMAL
        override val layerType: LayerType = LayerType.Hardware
        override val overviewModeEnabled: Boolean = true
        override val adBlockEnabled: Boolean get() = state.adBlock
        override val elementHide: Boolean = false
        override val isLog: Boolean = BuildConfig.DEBUG
        override val scrollbarSize: Int = 4
        override val scrollbarFading: Boolean = true
        override val scrollbarFadeDuration: Int = 250
        override val scrollbarDelayBeforeFade: Int = 400
        override val toolbarsBottom: Boolean = false
        override val desktopWidth: Int = 100
        override val pullToRefresh: Boolean = true
        override val appDarkTheme: Boolean get() = isAppDarkTheme()
    }

    // ---- DomainSettings (per-site, backed by the in-memory cache) ----

    private inner class NeoDomainSettings : DomainSettings {
        private var siteSettings: Map<String, SiteSettings> = emptyMap()
        private var sitePermissions: Map<String, Map<SitePermission, PermissionGrant>> = emptyMap()
        private var siteLaunchApp: Map<String, NoYesAsk> = emptyMap()
        private var siteSslError: Map<String, NoYesAsk> = emptyMap()

        suspend fun loadAll(store: BrowserPrefsStore) {
            // Spec 025 H (P-2): the one-time permission-key migration
            // runs with the startup load (idempotent; best-effort —
            // a failed migration must not block the browser start).
            runCatching { store.migratePermissionKeys() }
            siteSettings = store.allSiteSettings()
            sitePermissions = store.all()
            siteLaunchApp = store.allSiteLaunchApp()
            siteSslError = store.allSiteSslError()
        }

        fun siteSettings(host: String): SiteSettings =
            SiteSettingsResolver.resolve(canonicalPermissionHost(host), siteSettings)

        fun sitePermission(host: String, permission: SitePermission): PermissionGrant? =
            sitePermissions[canonicalPermissionHost(host)]?.get(permission)

        /** Every stored grant, by host (spec 021 B-05 — the Site permissions screen's source). */
        fun allSitePermissions(): Map<String, Map<SitePermission, PermissionGrant>> = sitePermissions

        fun refreshSiteSettings(host: String, settings: SiteSettings) {
            siteSettings = siteSettings + (canonicalPermissionHost(host) to settings)
        }

        fun refreshSitePermission(host: String, permission: SitePermission, grant: PermissionGrant) {
            val key = canonicalPermissionHost(host)
            val hostMap = (sitePermissions[key] ?: emptyMap()) + (permission to grant)
            sitePermissions = sitePermissions + (key to hostMap)
        }

        override fun desktopMode(domain: String): Boolean = siteSettings(domain).desktopMode
        override fun darkMode(domain: String): Boolean =
            // Spec 025 Batch A (§21): a site can force dark mode
            // (its stored `darkMode` flag) on top of the app theme.
            // Stored rows default to false, so existing behaviour
            // (app theme only) is unchanged.
            siteSettings(domain).darkMode || isAppDarkTheme()
        override fun javaScriptEnabled(domain: String): Boolean = siteSettings(domain).javaScriptEnabled
        override fun thirdPartyCookiesEnabled(domain: String): Boolean = siteSettings(domain).thirdPartyCookies
        override fun domStorageEnabled(domain: String): Boolean = true
        override fun blockImages(domain: String): Boolean = siteSettings(domain).blockImages
        override fun userAgentMode(domain: String): Int = siteSettings(domain).useragent
        override fun adBlockEnabled(domain: String): Boolean =
            // Spec 025 Batch B (§2 step 8): the global toggle AND not
            // per-site off. Stored rows default adBlockerOff to false,
            // so existing behaviour (global only) is unchanged.
            state.adBlock && !siteSettings(domain).adBlockerOff
        override fun blockWebsite(domain: String): Boolean = siteSettings(domain).blockWebsite
        override fun ignoreSslErrors(domain: String): Boolean = siteSettings(domain).ignoreSSLErrors
        override fun httpsEverywhere(domain: String): Boolean = siteSettings(domain).httpsEverywhere
        override fun blockWebRTCLeak(domain: String): Boolean = siteSettings(domain).blockWebRTCLeak
        override fun allowOpenExternalApp(domain: String): Boolean = siteSettings(domain).allowOpenExternalApp
        override fun askOpenTab(domain: String): Boolean = siteSettings(domain).askOpenTab

        override fun locationEnabled(domain: String): Boolean =
            sitePermission(domain, SitePermission.LOCATION) == PermissionGrant.ALLOW

        override fun launchApp(domain: String): NoYesAsk =
            siteLaunchApp[canonicalPermissionHost(domain)] ?: NoYesAsk.ASK

        override fun sslError(domain: String): NoYesAsk =
            siteSslError[canonicalPermissionHost(domain)] ?: NoYesAsk.ASK

        /**
         * Spec 025 Batch D (§8): whether this site may open popups
         * (the 1DM popup policy, read at the JS layer). ALLOW opens
         * natively; BLOCK / ASK do not (the JS records the call and
         * the native side vetoes it — the notice offers Show /
         * Always allow instead). The resolved policy is
         * [popupPolicyFor]; the global default is BLOCK.
         */
        override fun isPopupAllowed(domain: String): Boolean =
            popupPolicyFor(domain) == PopupHandling.ALLOW

        /**
         * Spec 025 Batch D (§3.4): the popup override mode — 0
         * (off, let `window.open` through natively) when the site
         * explicitly allows popups, else 1 (capture — record the
         * call through `prepareWindowOpen` so the native side can
         * match it to a token and veto it).
         */
        override fun getPopupOverrideMode(domain: String): Int =
            if (isPopupAllowed(domain)) 0 else 1

        /**
         * Spec 025 relay activation (§3.1): the AJAX override mode —
         * bit 1 = capture/log, bit 4 = relay. The per-site mode is
         * stored in [SiteSettings.ajaxOverrideMode] (default 1);
         * an unset site reads 1, so production keeps capture-only
         * behaviour until a site is set to 4/5 (Batch J owns the UI).
         */
        override fun getAjaxOverrideMode(domain: String): Int =
            siteSettings(domain).ajaxOverrideMode

        override fun textZoom(domain: String): Int =
            siteSettings[canonicalPermissionHost(domain)]?.textZoom ?: (corePrefs.browserTextSize + 50)

        /** True when the host has a stored per-site setting (spec 021 B-06: its textZoom wins over the global size). */
        fun hasSiteTextZoom(host: String): Boolean = siteSettings.containsKey(canonicalPermissionHost(host))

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
        ) {
            // Spec 025 H (P-2): the override key is the canonical
            // host, never a full origin.
            val key = canonicalPermissionHost(domain)
            // Site settings: merge the override into the stored row.
            // `copy` preserves every field the override does not
            // touch (the old constructor form silently dropped
            // `popupsAllowed` and the §21-minimal fields).
            val base = siteSettings(key)
            val merged = base.copy(
                javaScriptEnabled = javaScriptEnabled ?: base.javaScriptEnabled,
                thirdPartyCookies = thirdPartyCookiesEnabled ?: base.thirdPartyCookies,
                desktopMode = desktopMode ?: base.desktopMode,
                darkMode = darkMode ?: base.darkMode,
                blockImages = blockImages ?: base.blockImages,
                useragent = useragent ?: base.useragent,
            )
            if (desktopMode != null || javaScriptEnabled != null || thirdPartyCookiesEnabled != null ||
                darkMode != null || blockImages != null || useragent != null
            ) {
                refreshSiteSettings(key, merged)
                hostScope.launch { prefsStore.set(key, merged) }
            }
            // domStorageEnabled has no per-site NeoDM setting — the
            // override is a no-op (documented).
            if (locationEnabled != null) {
                val grant = if (locationEnabled) PermissionGrant.ALLOW else PermissionGrant.DENY
                refreshSitePermission(key, SitePermission.LOCATION, grant)
                hostScope.launch { prefsStore.set(key, SitePermission.LOCATION, grant) }
            }
            if (launchApp != null) {
                siteLaunchApp = siteLaunchApp + (key to launchApp)
                hostScope.launch { prefsStore.saveSiteLaunchApp(siteLaunchApp) }
            }
            if (sslError != null) {
                siteSslError = siteSslError + (key to sslError)
                hostScope.launch { prefsStore.saveSiteSslError(siteSslError) }
            }
        }
    }

    /** One recently closed tab (bundle captured before the delete). */
    private data class ClosedTabEntry(
        val tabId: Int,
        val bundle: Bundle,
        val title: String,
        val url: String,
    )

    companion object {
        /** The blob registry owner for the editor's retain (§9). */
        const val EDITOR_BLOB_OWNER: String = "download-editor"

        /**
         * The blob-metadata read budget (spec 025 §9.1, gap fix
         * 2026-12-03, Gap 8): the registry script answers at once
         * when the page holds the blob — 3 s is the whole budget,
         * after which the hand-off proceeds without metadata.
         */
        const val BLOB_METADATA_TIMEOUT_MS: Long = 3_000L

        /** The pinned-shortcut action: open MainActivity at a browser URL. */
        const val ACTION_OPEN_BROWSER_URL: String = "com.dreamsofts.neodm.action.OPEN_BROWSER_URL"

        /** The browser URL extra for [ACTION_OPEN_BROWSER_URL]. */
        const val EXTRA_BROWSER_URL: String = "com.dreamsofts.neodm.extra.BROWSER_URL"

        /** The core's default session name (Fulguris `session_default`). */
        const val DEFAULT_SESSION_NAME: String = "Default"

        /** The old engine's desktop UA (kept for desktop-mode tabs). */
        const val DESKTOP_USER_AGENT: String =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        /** Recently closed is capped (the core's stack has no cap). */
        const val MAX_RECENTLY_CLOSED: Int = 25

        /**
         * Spec 025 B15 (CP-BRW-2, P2-BRW-2): the many-tabs warning
         * threshold — opening the Nth tab surfaces a "many tabs open"
         * hint (warning only, never a cap). 15 sits well above the
         * 8-tab pile-up in the build-15 log and well below Chrome's
         * 100-tab ":D" — a normal handful never trips it, a runaway
         * shortener chain does. One constant to change if the owner
         * wants a different threshold; [manyTabsWarningThreshold] is
         * the test seam over it.
         */
        const val MANY_TABS_WARNING_THRESHOLD: Int = 15
    }

    // ---- FulgurisHost ----

    override fun setTabView(view: View, wasTabAdded: Boolean, previousTabClosed: Boolean, goingBack: Boolean) {
        val tab = (view as? WebViewEx)?.proxy ?: tabsManager.getTabForHashCode(view.hashCode())
        val prevTab = currentTab()
        if (prevTab != null && prevTab != tab) {
            // Switch-away capture: the previous tab's live preview for the switcher.
            tabPreviewStore.capture(prevTab)
            publishPreview(prevTab)
        }
        if (tab != null) {
            currentTabId = tab.id
            // The shown tab was just used — the switcher's inactive
            // group reads this (a background-opened tab has no entry
            // yet and counts as just-used).
            lastUsedAtByTab[tab.id] = System.currentTimeMillis()
            // Spec 023 (B-04): switching to a different tab clears
            // the crash card — it belongs to the crashed tab, and
            // switching back rebuilds that tab anyway. Re-selecting
            // the SAME tab (crash recovery) must NOT clear it here:
            // the card clears when the reload commits (onPageStarted).
            if (prevTab != null && prevTab != tab) clearCrashCard()
            // A blank-URL tab is a target=_blank that has not committed
            // yet (spec 020): pageUrl stays null and the pending flag
            // (state.pageTabPending) keeps the tab's own page — its
            // WebView, blank for now — on screen instead of the NTP,
            // so the transport can be delivered to a live view. A
            // home/incognito tab shows the Compose NTP (pageUrl null).
            if (tab.url.isHomeUri() || tab.url.isIncognitoUri()) {
                state.pageUrl = null
                state.clearPageError()
            } else if (tab.url.isNotBlank()) {
                state.pageUrl = tab.url
                state.clearPageError()
            }
            state.desktopSite = tab.desktopMode
            state.canGoBack = tab.canGoBack()
            state.canGoForward = tab.canGoForward()
            state.browserUserAgent = tab.userAgent
            // Showing any tab other than the pending popup ends the
            // pending state (the popup tab keeps it until its URL lands).
            if (pendingTransportTabId != null && pendingTransportTabId != tab.id) {
                pendingTransportTabId = null
                state.pageTabPending = false
            }
        }
        val newView = view as? WebViewEx
        if (newView != null && currentView != null && currentView !== newView && tab != null && currentTabId == tab.id) {
            // Same tab, new view object: the renderer died and the
            // core built a fresh WebView — the page recomposes.
            viewGeneration++
        }
        currentView = newView
        syncTabsToState()
    }

    override fun updateTabNumber(number: Int) {
        syncTabsToState()
    }

    override fun notifyTabViewAdded() {
        syncTabsToState()
    }

    override fun notifyTabViewRemoved(position: Int) {
        syncTabsToState()
    }

    override fun notifyTabViewChanged(position: Int) {
        syncTabsToState()
    }

    override fun notifyTabViewInitialized() {
        tabsReady = true
        // Phone-failure audit (spec 025, 2026-12-03): the startup
        // marker's clean signal. Until now the ONLY clean signal was
        // a page finish (onPageFinished → markCleanStartup) — but the
        // home tab loads nothing (HomePageInitializer.initialize is
        // a no-op; the host shows the Compose NTP), so a session that
        // never loads a page NEVER cleared its marker: EVERY start
        // after the first read lastStartCrashed=true and the
        // crash-loop guard dropped the current tab on EVERY start,
        // clean or not. The restore completing IS the clean signal
        // for startup: the session restored and the current tab
        // switched to a live WebView (setupTabs calls this after the
        // switch on purpose). A crash mid-load is still recorded —
        // onPageStarted re-arms the marker for every navigation.
        // The live-WebView gate matters: a restore whose switch
        // failed (the thaw threw) must NOT clear the marker, or the
        // next start would re-thaw the same broken tab instead of
        // dropping it.
        if (currentTab()?.webView != null || tabsManager.size() == 0) {
            safeMode?.markCleanStartup()
        }
        syncTabsToState()
        syncRecentlyClosed()
    }

    override fun showNoTabs() {
        // The UI assumes at least one tab (the drawer, the omnibox,
        // the page) — open a fresh home tab when the last one closed.
        if (tabsManager.size() == 0) {
            nextTabIncognito = false
            runCatching { tabsManager.newTab(HomePageInitializer(), show = true) }
                .onFailure { ex ->
                    NeoLog.e(LogTags.BROWSER, "Home tab creation failed: ${ex.message} (${ex.javaClass.simpleName})")
                    state.showTabCreateFailed(formatTabCreateFailureDetail(ex))
                }
        }
    }

    override fun onTabCreateFailedDismissed() {
        // Spec 025 H (§12): dismissing the tab-creation error with
        // zero tabs left closes the browser — there is nothing to show.
        if (tabsManager.size() == 0) {
            (activityContext as? Activity)?.finish()
        }
    }

    /**
     * Spec 025 H (§12) + audit A6/A7: the core's tab-creation
     * failure hook — a restore / duplicate / import / recover path
     * whose WebView construction threw. Shows the non-cancelable
     * error dialog with the exception detail (error message +
     * exception class); its dismiss closes the browser when zero
     * tabs remain.
     */
    override fun onTabCreateFailed(detail: String?) {
        state.showTabCreateFailed(detail)
    }

    /**
     * Test hook (CI-fix-30 Lane A): awaits the session file on disk.
     *
     * The init's session save is fire-and-forget (`TabsManager`
     * launches the temp-write + rename on Dispatchers.IO with no
     * completion signal) and the init can launch it TWICE (the
     * restore switch's save + a title-change save), whose two
     * concurrent writes race the shared temp/backup files and can
     * delete the only copy — the CI failure behind this hook (see
     * the proof doc `proof-e2e-run4-buglist.md` §CI failure).
     * Polling the file on a wall clock cannot distinguish "slow
     * write" from "write lost to the race", so this awaits the
     * REAL completion instead: first quiescence (the init's own
     * saves finish — a fresh save launched while one is still
     * running could race it the same way), then a fresh save
     * driven here, then quiescence again. After this returns the
     * file is on disk and no save is in flight to remove it.
     * Test-only: production code never calls it.
     */
    @VisibleForTesting
    internal suspend fun awaitSessionFileSaved() {
        tabsManager.awaitPendingSessionSaves()
        tabsManager.saveState()
        tabsManager.awaitPendingSessionSaves()
    }

    override fun closeBrowser() {
        // Spec 025 H (§13) + audit A1: the crash card's "Close
        // browser" action deletes the saved tabs BEFORE finishing
        // (1DM's `deleteSavedTabs` semantics) — the old code just
        // finished, and the next launch restored the crash-loop URL
        // from the session file. The delete also arms the guard so
        // no later save re-persists them.
        tabsManager.deleteSavedTabs()
        (activityContext as? Activity)?.finish()
    }

    override fun onMaxTabReached() {
        state.toast("Too many tabs open")
    }

    override fun closeActivity(intent: Intent) {
        (activityContext as? Activity)?.finish()
    }

    override fun closeCurrentTabIfEmpty() {
        val tab = currentTab() ?: return
        if (tabsManager.size() <= 1) return
        val url = tab.url
        if (url.isBlank() || url.isHomeUri() || url.isIncognitoUri()) {
            deleteTabAt(tabsManager.indexOfTab(tab))
        }
    }

    override fun isIncognito(): Boolean =
        nextTabIncognito || currentTab()?.isIncognito == true

    // Spec 022 (L-10): RequiresFeature is a false positive — the gate
    // above returns early on WebViews without multi-profile support,
    // and the call is runCatching-guarded anyway.
    @Suppress("RequiresFeature")
    override fun bindIncognitoProfile(view: View) {
        if (!incognitoManager.isIncognitoAvailable()) return
        if (view !is WebView) return
        incognitoManager.openSession()
        runCatching { WebViewCompat.setProfile(view, IncognitoManager.INCOGNITO_PROFILE) }
    }

    override fun cookiesForTab(tab: WebPageTab, url: String): String? = runCatching {
        if (tab.isIncognito) incognitoManager.profileCookieManager()?.getCookie(url)
        else CookieManager.getInstance().getCookie(url)
    }.getOrNull()

    override fun onTabChanged(tab: WebPageTab) {
        // Phone verdict #3 §D: tab-load lifecycle reaches NeoLog so
        // the Debug-logs export shows the last load stage before a
        // crash (host only — never query strings, never page content).
        NeoLog.i(LogTags.BROWSER, "tab-changed tab=${tab.id} url=${NeoLog.hostOf(tab.url)}")
        if (tab == currentTab()) {
            state.pageUrl = mappedPageUrl(tab.url)
            state.desktopSite = tab.desktopMode
            state.canGoBack = tab.canGoBack()
            state.canGoForward = tab.canGoForward()
            state.browserUserAgent = tab.userAgent
            // Spec 025 Batch C (§7.5): the site-info sheet's blocked
            // count follows the current tab.
            refreshBlockedCount()
            // Lane F (VS Engine): the current tab's videos feed the
            // picker state — switch the collection to this tab's
            // registry (the previous tab's job is cancelled).
            collectVsVideos(tab)
            // Spec 022 (S-1): a tab switch is a new page for the open
            // find — re-apply the query (the bar stays open per tab,
            // Chrome's behaviour).
            state.rerunFindIfOpen()
        }
        syncTabsToState()
    }

    override fun rearmCrashMarker(tab: WebPageTab) {
        if (tab == currentTab()) {
            safeMode?.rearmMarker()
        }
    }

    override fun onPageStarted(tab: WebPageTab) {
        // Phone verdict #3 §D: see onTabChanged above.
        NeoLog.i(LogTags.BROWSER, "page-started tab=${tab.id} url=${NeoLog.hostOf(tab.url)}")
        // Lane F (VS Engine): a new main-frame navigation starts a
        // fresh page in this tab's registry (any tab, not just the
        // current one — background tabs detect too).
        startVsPage(tab)
        if (tab == currentTab()) {
            // Crash-loop guard, per-load marker (spec 025 §13,
            // re-audit R1): a new main-frame navigation re-arms the
            // startup marker — the marker is cleared again on the
            // finish below, so a process death at any point during
            // this load is recorded as a crash on the next start.
            // (The old one-shot marker only covered the first load
            // of the start; a crash on a later navigation restored
            // the crashing URL with lastStartCrashed == false.)
            // N2 residual: the core already re-armed at the start
            // of the client's onPageStarted (before its fallible
            // work); this is the same idempotent re-arm, kept so
            // the full start path still arms on its own.
            rearmCrashMarker(tab)
            state.clearPageError()
            // Spec 023 (B-04): a navigation committing clears the
            // crash card — the reload recovered the tab.
            clearCrashCard()
            // The destination is loading — the pending popup state is over.
            clearPendingTransport(tab)
        }
    }

    override fun onPageFinished(tab: WebPageTab) {
        // Phone verdict #3 §D: see onTabChanged above. Logged before
        // the current-tab early return so a background tab's finish
        // is visible too.
        NeoLog.i(LogTags.BROWSER, "page-finished tab=${tab.id} url=${NeoLog.hostOf(tab.url)}")
        // Lane F (VS Engine): inject the DOM sniffer into the
        // finished page (any tab — background tabs detect too).
        injectVsSniffer(tab)
        if (tab != currentTab()) return
        // Spec 025 H (§13): the tab finished a page — it is healthy
        // again, so its crash-retry count drops and the crash-loop
        // session exclusion lifts (a later crash starts from zero).
        crashRetries.remove(tab.id)
        tab.excludeFromSession = false
        // Crash-loop guard, per-load marker (spec 025 §13,
        // re-audit R1): every page finish of the current tab clears
        // the startup marker — the start is clean only once its
        // latest load has finished. The next navigation re-arms it
        // in onPageStarted above, so a crash during any load leaves
        // the marker behind and the next start drops the crashing
        // tab instead of re-loading it.
        safeMode?.markCleanStartup()
        val url = tab.url
        if (url.isNotBlank() && !url.isHomeUri() && !url.isIncognitoUri()) {
            // Spec 021 A-02: the tab's incognito state gates the
            // recording — an incognito visit never reaches history.
            state.recordVisit(url, tab.title.takeIf { it.isNotBlank() }, incognito = tab.isIncognito)
            // The preview, once per URL (a SPA finishes repeatedly).
            if (lastThumbnailUrlByTab[tab.id] != url) {
                lastThumbnailUrlByTab[tab.id] = url
                tabPreviewStore.capture(tab)
                publishPreview(tab)
            }
        }
        // Spec 022 (S-1): the page committed — the open find (if any)
        // re-runs on the new page; the old counts are about the old page.
        state.rerunFindIfOpen()
        // Spec 025 Batch C (§7.5): the page finished — the blocked
        // count for this page has settled.
        refreshBlockedCount()
        syncTabsToState()
        // CI-fix-32 (UI-9): viewport proof — run 6 shot 06 showed a
        // fixed-bottom page bar (Wikipedia donate) cut mid-glyph at the
        // bottom nav's top edge. The Compose shell ends the WebView at
        // the nav (in-flow Column > Box(weight 1f) + BottomBar), so the
        // cut should not happen; log the hosted view's measured height
        // against the page's window.innerHeight so run 7 proves the
        // geometry (a viewHeightPx well past the nav top means the
        // viewport really does extend under the nav; equal means the
        // bar was the page's own animated banner, caught mid-slide).
        tab.webView?.let { view ->
            val viewHeight = view.height
            view.evaluateJavascript(
                "(function(){return window.innerHeight + '/' + window.innerWidth;})()",
            ) { value ->
                NeoLog.i(
                    LogTags.BROWSER,
                    "Viewport viewHeightPx=$viewHeight inner=$value url=${NeoLog.sanitizeUrl(url)}",
                )
            }
        }
    }

    /**
     * Refreshes the site-info sheet's blocked count for the current
     * tab (§7.5): the engine's page state for the tab (0 when the tab
     * has no state yet).
     */
    private fun refreshBlockedCount() {
        val tab = currentTab()
        state.currentPageBlockedCount = if (tab == null) 0
        else adBlock.currentPageState(tab.id.toString())?.blockedCount ?: 0
    }

    override fun onTabChangedUrl(tab: WebPageTab) {
        if (tab != currentTab()) return
        state.pageUrl = mappedPageUrl(tab.url)
        state.clearPageError()
        // Spec 023 (B-04): the URL landing clears the crash card.
        clearCrashCard()
        // The destination URL has landed — the pending popup state is over.
        clearPendingTransport(tab)
    }

    override fun onTabChangedTitle(tab: WebPageTab) {
        syncTabsToState()
    }

    override fun onTabChangedIcon(tab: WebPageTab) {
        val bitmap: Bitmap = tab.favicon
        state.tabFavicons[tab.id.toString()] = bitmap.asImageBitmap()
    }

    override fun onProgressChanged(tab: WebPageTab, progress: Int) {
        if (tab != currentTab()) return
        state.pageProgress = if (progress >= 100) 0f else progress / 100f
        // Spec 021 C-02: a pull refresh ends when its load finishes —
        // the spinner is tied to the pull, not to page progress.
        if (progress >= 100) state.isPullRefreshing = false
    }

    override fun updateSslState(sslState: SslState) {
        currentSslState = sslState
        // Spec 025 H (§14): the per-tab SslState reaches the UI —
        // an invalid certificate clears the omnibox lock (and the
        // site-info secure flag) even on an https URL.
        state.pageSslInvalid = sslState == SslState.Invalid
    }

    override fun updateHistory(tab: WebPageTab, title: String?, url: String) {
        // Spec 021 A-02: an incognito tab's visits are never recorded.
        if (tab.isIncognito) return
        if (url.isBlank() || url.isHomeUri() || url.isIncognitoUri()) return
        state.recordVisit(url, title)
    }

    override fun onSingleTapUp(tab: WebPageTab) {
        // Transient-UI dismissal belongs to the suggestions dropdown
        // (T09); nothing to dismiss yet.
    }

    override fun onRenderProcessGone(tab: WebPageTab) {
        val wasCurrent = tab == currentTab()
        // Lane A diagnostics (phone verdict #3 Bug A): the core's
        // FulgurisLog lines for this event never reach NeoLog, so
        // every branch below writes its own NeoLog line (tab id +
        // host only + didCrash) and records the last-stage marker —
        // a crash report must name which branch fired. Logging
        // only: the card / retry / delete logic below is unchanged.
        val urlHost = NeoLog.hostOf(tab.url)
        val markerStage =
            if (tab.renderProcessCrashed) "render-process-gone" else "render-process-killed"
        // Spec 022 (R2-F1b, L2): a BACKGROUND tab's renderer crash
        // must not yank the user to the crashed tab — only a crash in
        // the visible tab re-selects (and reloads) it. A crashed
        // background tab is recreated when the user switches to it
        // (tabChanged on switch rebuilds it from the frozen
        // initializer); the sync refreshes its suspended flag in the
        // switcher so the crash is visible there. (The stale
        // renderer itself was already destroyed silently in the
        // tab's onRenderProcessGone.)
        if (!wasCurrent) {
            NeoLog.i(LogTags.CRASH, "render-process-gone tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} background=true")
            runCatching { LastStageMarker.record(markerStage, tab.id.toLong(), urlHost) }
            syncTabsToState()
            return
        }
        // Spec 025 H (§13) didCrash() branch: the system KILLED the
        // renderer (out of memory, not a crash) and the tab never
        // committed a URL — there is nothing to show and nothing to
        // reload, so the tab is removed silently, no card.
        if (shouldSilentlyRemoveCrashedTab(tab.renderProcessCrashed, tab.url)) {
            NeoLog.i(LogTags.CRASH, "render-process-killed tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} removed-silently=true")
            runCatching { LastStageMarker.record(markerStage, tab.id.toLong(), urlHost) }
            val position = tabsManager.indexOfTab(tab)
            if (position >= 0) deleteTabAt(position)
            return
        }
        // Spec 023 (B-04): Chrome's "Aw, Snap!" — the crash is a
        // persistent card with Reload, not a toast that vanishes
        // while the page stays dead, and NOT a silent auto-reload
        // (the reload is the user's choice, on the card). The tab
        // stays frozen until the user reloads, navigates, or
        // switches away; all three clear the card.
        //
        // Spec 025 H (§13): the one-card guard — a second crash
        // while the card is showing must not overwrite the first
        // card's URL. At the retry threshold the card offers no
        // Reload, only Close.
        if (!crashCardShowing.compareAndSet(false, true)) {
            NeoLog.i(LogTags.CRASH, "render-process-gone tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} card-already-showing=true")
            runCatching { LastStageMarker.record(markerStage, tab.id.toLong(), urlHost) }
            return
        }
        val retries = (crashRetries[tab.id] ?: 0) + 1
        crashRetries[tab.id] = retries
        NeoLog.e(LogTags.CRASH, "render-process-gone tab=${tab.id} url=$urlHost didCrash=${tab.renderProcessCrashed} retry=$retries canRetry=${canRetryAfterCrash(retries)}")
        runCatching { LastStageMarker.record(markerStage, tab.id.toLong(), urlHost) }
        state.showTabCrashed(tab.url.takeIf { it.isNotBlank() }, canRetry = canRetryAfterCrash(retries))
    }

    /**
     * Spec 025 H (§13): clears the crash card and its one-card
     * guard together — every site that dismissed the card goes
     * through here, so a later crash can show the card again.
     */
    private fun clearCrashCard() {
        crashCardShowing.set(false)
        state.clearTabCrashed()
    }

    override fun onPageError(tab: WebPageTab, url: String, errorCode: Int, description: String?) {
        if (tab != currentTab()) return
        state.pageProgress = 0f
        state.isPullRefreshing = false
        state.showPageError(url, errorCode, description)
        state.toast(state.pageError?.friendly ?: "The page could not be loaded")
    }

    override fun onBlobDownloadProgress(percent: Int, phase: String) {
        // Spec 021 A-17: a determinate blob progress row under the
        // toolbar (the fetch used to report into the void). The
        // filename was captured when the download was requested or
        // confirmed; the phase ("Downloading"/"Saving") keeps the bar
        // from jumping back to 0 between the two halves.
        state.blobDownloadProgress = BlobDownloadProgress(
            filename = currentBlobFilename ?: "",
            phase = phase,
            percent = percent.coerceIn(0, 100),
        )
    }

    override fun onBlobDownloadFailed() {
        state.blobDownloadProgress = null
        currentBlobFilename = null
    }

    override fun onSpecialUrl(url: String): Boolean {
        when (url) {
            Uris.FulgurisBookmarks, Uris.AboutBookmarks -> {
                state.bookmarksOpen = true
                return true
            }
            Uris.FulgurisHistory, Uris.AboutHistory -> {
                state.historyOpen = true
                return true
            }
            Uris.FulgurisDownloads -> {
                state.go(com.neodm.ui.model.NavTab.Downloads)
                return true
            }
            Uris.FulgurisHome, Uris.AboutHome, Uris.FulgurisIncognito, Uris.AboutIncognito -> {
                // The tab stays; the Compose NTP shows (pageUrl null).
                return true
            }
        }
        return false
    }

    override fun showMessage(message: String) {
        state.toast(message)
    }

    override fun showBlockedLocalFileDialog(
        onPositiveClick: () -> Unit,
        onNegativeClick: (() -> Unit)?,
    ) {
        pendingLocalFile = onPositiveClick to onNegativeClick
        state.showBlockedLocalFile()
    }

    override fun showHttpAuthDialog(
        host: String,
        realm: String,
        onResult: (username: String?, password: String?) -> Unit,
    ) {
        pendingHttpAuthResult = onResult
        state.showHttpAuthRequest(HttpAuthInfo(host, realm))
    }

    override fun showSslErrorDialog(
        domain: String,
        code: String,
        message: String,
        url: String,
        onResult: (proceed: Boolean) -> Unit,
    ) {
        pendingSslResult = onResult
        state.showSslError(domain, code, message, url)
    }

    override fun showJsDialog(
        kind: String,
        url: String,
        message: String,
        defaultValue: String,
        onResult: (String?) -> Unit,
    ) {
        // Audit C1: the dialog queues — a second tab's alert while
        // one is showing waits its turn instead of clobbering the
        // first page's JsResult. Only the head's dialog shows.
        if (pendingJsDialogs.enqueue(PendingJsDialog(kind, url, message, defaultValue, onResult))) {
            showHeadJsDialog()
        }
    }

    /** Shows the queued head's JS dialog (or nothing when the queue is empty). */
    private fun showHeadJsDialog() {
        val head = pendingJsDialogs.head() ?: return
        // Spec 021 A-14: the core routes the page's JS dialog here;
        // the themed BrowserJsDialog answers through answerJs*,
        // which invokes the pending result (the page's JsResult).
        val jsKind = when (head.kind) {
            "confirm" -> JsDialogKind.Confirm
            "prompt" -> JsDialogKind.Prompt
            // Before-unload is confirm-shaped (OK = leave, Cancel =
            // stay) — Chrome's "Leave site?" text when the page
            // supplies no message.
            "beforeunload" -> JsDialogKind.Confirm
            else -> JsDialogKind.Alert
        }
        val host = runCatching { android.net.Uri.parse(head.url).host }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: head.url
        val text = if (head.kind == "beforeunload" && head.message.isBlank()) {
            "Leave this site? Changes you made may not be saved."
        } else {
            head.message
        }
        state.showJsDialog(JsDialogInfo(jsKind, host, text, head.defaultValue))
    }

    /** Completes the head JS dialog's result and shows the next queued dialog, if any. */
    private fun completeHeadJsDialog(value: String?) {
        pendingJsDialogs.completeHead()?.onResult?.invoke(value)
        showHeadJsDialog()
    }

    override fun showFormResubmissionDialog(
        onResend: () -> Unit,
        onCancel: () -> Unit,
    ) {
        pendingFormResubmission = onResend to onCancel
        state.showFormResubmission()
    }

    override fun showGeolocationDialog(
        origin: String,
        onResult: (granted: Boolean, remember: Boolean) -> Unit,
    ) {
        // Spec 025 H (§15): a stored or session grant decides
        // without asking — the geolocation path consults the grant
        // the WebRTC path already consulted (P-2 persisted it, but
        // this path never read it back). DENY answers at once with
        // the blocked message; ALLOW takes the OS path below with
        // no dialog.
        val host = hostOf(origin) ?: origin
        val resolved = resolvePermissionGrant(
            sessionPermissions.get(origin, SitePermission.LOCATION),
            domainSettings.sitePermission(origin, SitePermission.LOCATION),
        )
        if (resolved == PermissionGrant.DENY) {
            onResult(false, false)
            state.toast(blockedPermissionMessage(host, SitePermission.LOCATION))
            return
        }
        if (resolved == PermissionGrant.ALLOW) {
            grantGeolocationWithoutDialog(origin, onResult)
            return
        }
        // P-3: the request queues; its dialog shows only when it
        // becomes the head (one prompt at a time).
        if (pendingPermissions.enqueue(PendingPermissionRequest.Geolocation(origin, onResult))) {
            showNextPendingPermission()
        }
    }

    /**
     * Spec 025 H (§15): the stored-ALLOW fast path — the Android
     * location permission is the only remaining gate. No dialog is
     * shown, and the stored WebView grant is never cleared (we are
     * granting, not asking). An OS denial records a session DENY so
     * the site does not re-prompt this session.
     */
    private fun grantGeolocationWithoutDialog(
        origin: String,
        onResult: (granted: Boolean, remember: Boolean) -> Unit,
    ) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            onResult(true, false)
            return
        }
        val request = state.onAndroidPermissionRequest
        if (request == null) {
            onResult(false, false)
            state.toast("Location permission is needed")
            return
        }
        request(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)) { granted ->
            if (granted) {
                onResult(true, false)
            } else {
                sessionPermissions.set(origin, SitePermission.LOCATION, PermissionGrant.DENY)
                onResult(false, false)
                state.toast("Location permission denied")
            }
        }
    }

    /**
     * Spec 025 H (P-3): shows the queued head's dialog (or nothing
     * when the queue is empty). The geolocation clear-grant step
     * runs here — when the request is SHOWN, not when it is
     * enqueued — so a queued request never clears a live grant
     * before its turn.
     */
    private fun showNextPendingPermission() {
        when (val head = pendingPermissions.head()) {
            is PendingPermissionRequest.WebRtc -> state.showPermissionRequest(
                PermissionRequestInfo(
                    host = hostOf(head.origin) ?: head.origin,
                    url = head.origin,
                    permissions = head.permissions,
                    isGeolocation = false,
                ),
            )

            is PendingPermissionRequest.Geolocation -> {
                // The stored WebView grant must go first when the
                // Android permission is missing, or the prompt never
                // fires again.
                if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
                ) {
                    runCatching { GeolocationPermissions.getInstance().clear(head.origin) }
                }
                state.showPermissionRequest(
                    PermissionRequestInfo(
                        host = hostOf(head.origin) ?: head.origin,
                        url = head.origin,
                        permissions = listOf(SitePermission.LOCATION),
                        isGeolocation = true,
                        origin = head.origin,
                    ),
                )
            }

            null -> Unit
        }
    }

    override fun requestAndroidPermissions(
        permissions: Array<String>,
        onResult: (granted: Boolean) -> Unit,
    ) {
        val request = state.onAndroidPermissionRequest
        if (request == null) {
            onResult(false)
            return
        }
        request(permissions, onResult)
    }

    override fun onWebRtcPermissionRequest(
        origin: String,
        resources: Array<String>,
        onDecision: (granted: Boolean) -> Unit,
    ) {
        val sitePermissions = resources.mapNotNull { resource ->
            when (resource) {
                android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE -> SitePermission.CAMERA
                android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE -> SitePermission.MICROPHONE
                else -> null
            }
        }
        hostScope.launch {
            // Spec 025 H (§15): the session override wins over the
            // persisted store; a DENY answers at once with the
            // blocked message, an ALLOW grants without asking.
            val resolved = sitePermissions.map { permission ->
                permission to resolvePermissionGrant(
                    sessionPermissions.get(origin, permission),
                    domainSettings.sitePermission(origin, permission),
                )
            }
            if (sitePermissions.isNotEmpty() && resolved.all { it.second == PermissionGrant.ALLOW }) {
                onDecision(true)
                return@launch
            }
            val denied = resolved.firstOrNull { it.second == PermissionGrant.DENY }?.first
            if (denied != null) {
                onDecision(false)
                state.toast(blockedPermissionMessage(hostOf(origin) ?: origin, denied))
                return@launch
            }
            // P-3: the request queues; its dialog shows only when
            // it becomes the head (one prompt at a time).
            if (pendingPermissions.enqueue(PendingPermissionRequest.WebRtc(origin, sitePermissions, onDecision))) {
                showNextPendingPermission()
            }
        }
    }

    override fun showAppLaunchDialog(
        options: List<AppLaunchOption>,
        onResult: (chosen: AppLaunchOption?, remember: Boolean) -> Unit,
    ) {
        pendingAppLaunch = onResult
        state.showAppLaunch(options)
    }

    override fun showLongPressMenu(linkUrl: String?, imageUrl: String?, linkText: String?) {
        if (imageUrl != null) {
            state.showImageMenu(imageUrl, linkUrl)
            return
        }
        if (linkUrl != null) state.showLinkMenu(linkUrl, linkText)
    }

    override fun onFindResult(activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean) {
        state.onFindResult(activeMatchOrdinal, numberOfMatches, numberOfMatches > 0)
    }

    override fun openFileChooser(uploadMsg: ValueCallback<Uri>) {
        pendingLegacyFileChooser = uploadMsg
        state.onFileChooserRequest?.invoke(false, emptyArray())
    }

    override fun showFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>,
        multiple: Boolean,
    ) {
        pendingFileChooser = filePathCallback
        state.onFileChooserRequest?.invoke(multiple, acceptTypes)
    }

    override fun onShowCustomView(
        view: View,
        callback: WebChromeClient.CustomViewCallback,
        requestedOrientation: Int,
    ) {
        fullscreenView = view
        fullscreenCallback = callback
        fullscreenTabId = currentTabId
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            (activityContext as? Activity)?.requestedOrientation = requestedOrientation
        }
        state.fullscreenActive = true
    }

    override fun onHideCustomView() {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenView = null
        fullscreenCallback = null
        fullscreenTabId = null
        (activityContext as? Activity)?.requestedOrientation =
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        state.fullscreenActive = false
    }

    /**
     * The resolved popup policy for a site (spec 025 Batch C, §8):
     * the per-site three-state policy (`popupHandling`) wins; DEFAULT
     * falls back to the old boolean exception (existing
     * `popupsAllowed` exceptions keep working); the resolved default
     * is BLOCK. The domain comes from the OPENER tab, not the
     * current one — after a pop-up opens, the current tab is the
     * (blank) pop-up itself. B17 (CP-BRW-3): the resolution lives in
     * [PopupPolicy.resolveWithLegacyBoolean], shared with the
     * site-info sheet's Pop-ups row so both read the same rule.
     */
    private fun popupPolicyFor(domain: String): PopupHandling {
        if (domain.isBlank()) return PopupPolicy.GLOBAL_DEFAULT
        val siteSettings = domainSettings.siteSettings(domain)
        return PopupPolicy.resolveWithLegacyBoolean(
            PopupHandling.fromSiteValue(siteSettings.popupHandling),
            siteSettings.popupsAllowed,
        )
    }

    /**
     * Per-site `getOpenNewWindow()` (spec 025 Batch C, §8): whether
     * a new window from this site opens as a tab. ALLOW opens; BLOCK
     * / ASK do not (the notice offers Show / Always allow instead);
     * the global pref is the BLOCK default.
     */
    fun getOpenNewWindow(domain: String): Boolean =
        popupPolicyFor(domain) == PopupHandling.ALLOW

    override fun onCreateWindow(
        opener: WebPageTab,
        resultMsg: Message,
        isUserGesture: Boolean,
        popupUrl: String?,
        disableNewWindow: Boolean,
    ): Boolean {
        // Spec 025 Batch C (§8): the native popup layer. The
        // resolved policy is [popupPolicyFor]; the decision table
        // is [PopupDecision.evaluate].
        val domain = runCatching { android.net.Uri.parse(opener.url).host }.getOrNull()
            .orEmpty()
        val effectivePolicy = popupPolicyFor(domain)
        val decision = PopupDecision.evaluate(
            isUserGesture = isUserGesture,
            disableNewWindow = disableNewWindow,
            policy = effectivePolicy,
            openerUrl = opener.url,
            popupUrl = popupUrl,
        )
        if (decision.allow) {
            // Spec 025 H (§15): askOpenTab — this site asks before
            // opening a new tab. The transport is held until the
            // user answers; a denial drops it and the tab never
            // opens. Blocked pop-ups keep the Batch C notice (no
            // double gate); the user-initiated link menu never asks
            // (the user already chose it).
            if (domainSettings.askOpenTab(domain)) {
                // Audit C2: the request queues — a second
                // `window.open` while the first confirm is showing
                // waits its turn instead of overwriting the first
                // transport (the first tab never opened). Only the
                // head's confirm shows.
                if (pendingAskOpenTabs.enqueue(PendingAskOpenTab(resultMsg, domain))) {
                    state.showOpenTabConfirm(domain)
                }
                return true
            }
            // B15 (CP-BRW-2): the chain rule's opener is the tab
            // whose page requested the window — not the current tab.
            return openPopupTab(resultMsg, openerId = opener.id)
        }
        // Refused: a blocked pop-up is offered back instead of a
        // toast. The transport message is held (it can only be sent
        // once, by the tab that opens for it) until the user picks
        // Show / Always allow / Dismiss. A second blocked pop-up
        // queues behind the first instead of overwriting it (Gap 13
        // / R-3) — the notice shows the head plus a count of the
        // rest. The notice carries the popup's URL (from the §3.4
        // token when known, else the opener's URL) so the user can
        // judge it.
        if (domain.isBlank()) {
            state.toast("Pop-up blocked")
            return false
        }
        pendingBlockedPopups.enqueue(PendingBlockedPopup(resultMsg, domain, decision.noticeUrl))
        showNextBlockedPopupNotice()
        return false
    }

    /**
     * Spec 025 re-audit R3: the pop-up tab factory — [openPopupTab]
     * creates its tab through this when it is set, so a test can
     * fail tab creation (the production failure is a throwing
     * system WebView, which cannot be produced on demand) without
     * a device. Null (the default) means the real
     * `tabsManager.newTab(...)` call.
     */
    internal var popupTabFactory: ((Message) -> WebPageTab)? = null

    /**
     * Spec 025 B15 (CP-BRW-2): the engine ids of tabs the machine
     * opened through [openPopupTab] — the popup chain's hops. A tab
     * opened by the user (new-tab button, link menu, typed URL) is
     * never in here, so the chain rule can never close an explicit
     * tab. Pruned in [deleteTabAt] when the tab closes.
     */
    private val popupTabIds = mutableSetOf<Int>()

    /**
     * Spec 025 B15 (CP-BRW-2): the file-URL tab a hand-off is
     * waiting on — the tab whose URL is the file URL, recorded when
     * the hand-off proceeds to the editor / direct start. Closed
     * once the hand-off owns the download (editor confirm, or a
     * direct start that was neither held nor dropped); cleared
     * without closing on a dismiss, a held start, or a dropped
     * start. Null = no hand-off is waiting on a tab.
     */
    private var pendingFileTabClose: PendingFileTabClose? = null

    /** A tab waiting to close once its hand-off owns the download. */
    private data class PendingFileTabClose(val tabId: Int, val url: String)

    /**
     * Spec 025 B15 (CP-BRW-2): the many-tabs warning threshold for
     * this host — the test seam over
     * [MANY_TABS_WARNING_THRESHOLD] (same pattern as
     * [popupTabFactory]): a test sets a small value instead of
     * opening 15 real tabs. Production never changes it.
     */
    internal var manyTabsWarningThreshold: Int = MANY_TABS_WARNING_THRESHOLD

    /**
     * Spec 025 B15 (CP-BRW-2): the tab count the last
     * [syncTabsToState] saw — the many-tabs hint is edge-triggered
     * (it fires only when the count crosses the threshold upward),
     * so a switch or a close above the threshold does not re-toast.
     */
    private var lastTabCountForManyTabsHint: Int = 0

    /**
     * Spec 025 B15 (CP-BRW-2): the many-tabs crossing — true only
     * when the count moves from below the threshold to at or above
     * it. At-or-above to further-above does not re-fire, and
     * dropping back below does not fire either.
     */
    internal fun manyTabsHintCrossed(previousCount: Int, newCount: Int): Boolean =
        newCount >= manyTabsWarningThreshold && previousCount < manyTabsWarningThreshold

    /**
     * Opens the tab for a pop-up transport (spec 021 B-09 — the
     * gesture path and the blocked pop-up's "Show" share it).
     *
     * [openerId] is the tab whose page requested the window — the
     * [onCreateWindow] opener. It is NOT the current tab: a queued
     * pop-up ("Show" / "Always allow" / ask-open confirm) is opened
     * by an explicit user action on the snackbar, not by a tap on
     * the page the user is reading, so those paths pass null and
     * never chain-close. (B15 gate fix 2026-12-12: the first version
     * captured `currentTab()` as the opener. After a "Show" the
     * current tab IS the popup just opened, so the next queued
     * pop-up closed the tab the user had just been shown — the
     * blocked-popup FIFO, B-09, and ask-open-queue tests each lost
     * a tab. The requesting tab is the only honest opener.)
     */
    private fun openPopupTab(resultMsg: Message, openerId: Int? = null): Boolean {
        // B15 (CP-BRW-2): the chain rule — a popup opened FROM a
        // machine-opened tab closes its opener behind it, so a chain
        // of N taps leaves at most the current tab plus the user's
        // explicit tabs. The opener is the requesting tab (the
        // onCreateWindow opener), never the current tab, and an
        // explicit opener is never touched.
        val openerWasPopup = openerId != null && openerId in popupTabIds
        val tab = try {
            popupTabFactory?.invoke(resultMsg)
                // After the parent, like Chrome — not at the end.
                ?: tabsManager.newTab(ResultMessageInitializer(resultMsg), NewTabPosition.AFTER_CURRENT_TAB)
        } catch (e: Throwable) {
            // Spec 025 re-audit R3: a failed pop-up used to vanish
            // silently — the WebView treats `false` as "no window
            // created", so the user got no signal at all. Report it
            // the same way as openTab / openTabInBackground (A6/A7):
            // log + the non-cancelable tab-creation error dialog.
            NeoLog.e(LogTags.BROWSER, "Pop-up tab creation failed: ${e.message} (${e.javaClass.simpleName})")
            state.showTabCreateFailed(formatTabCreateFailureDetail(e))
            return false
        }
        popupTabIds.add(tab.id)
        // The destination URL has not landed yet (spec 020): the
        // transport stays pending until the tab's view is hosted, so
        // the UI shows the tab's page (not the NTP) while it is in
        // flight. Cleared when the URL lands (onTabChangedUrl /
        // onPageStarted), the tab is left, or the tab closes.
        pendingTransportTabId = tab.id
        state.pageTabPending = true
        NeoLog.i(LogTags.BROWSER, "Pop-up tab ${tab.id} opened — destination pending")
        // Switch to the new tab (the §4.4 target=_blank flow).
        tabsManager.tabChanged(tabsManager.indexOfTab(tab), false, false)
        if (openerWasPopup) {
            // The opener was a hop, not a tab the user chose: the
            // user just moved forward to the new tab, so the hop
            // closes behind them. Guarded: the opener must still be
            // open and must not be the current tab anymore (the
            // switch above already moved on).
            val opener = tabsManager.allTabs.firstOrNull { it.id == openerId }
            val openerPosition = if (opener != null) tabsManager.indexOfTab(opener) else -1
            if (opener != null && openerPosition >= 0 && opener != currentTab()) {
                NeoLog.i(LogTags.BROWSER, "Popup chain: closed hop tab ${opener.id}, kept ${tab.id}")
                deleteTabAt(openerPosition)
            }
        }
        return true
    }

    override fun showBlockedPopup(): Boolean {
        val head = pendingBlockedPopups.completeHead() ?: return false
        val opened = openPopupTab(head.resultMsg)
        // Acting on one surfaces the next queued pop-up (R-3).
        showNextBlockedPopupNotice()
        return opened
    }

    /**
     * Shows the notice for the head of the blocked pop-up queue
     * (Gap 13 / R-3) — the head's domain + URL, with a count of
     * the pop-ups waiting behind it. No-op when the queue is empty.
     */
    private fun showNextBlockedPopupNotice() {
        pendingBlockedPopups.head()?.let {
            state.showBlockedPopup(it.domain, it.popupUrl, pendingBlockedPopups.size - 1)
        }
    }

    /**
     * A Cloudflare challenge page was detected (spec 025 Batch D,
     * UX-34): show the Cloudflare-issue dialog with a live preview
     * of the URL. The bridge debounces by URL (one dialog per
     * challenge URL), so this is called at most once per URL.
     */
    override fun onCloudflareChallengeDetected(url: String, title: String) {
        state.showCloudflareIssue(url, title)
    }

    /**
     * The device's System WebView does not support AndroidX
     * `DOCUMENT_START_SCRIPT` (spec 025 Batch D, §3): the
     * document-start scripts were NOT installed. The features
     * that depend on them degrade to intercept-only — logged in
     * Debug logs so a missing feature is diagnosable, not silent.
     */
    override fun onDocumentStartUnsupported() {
        NeoLog.i(LogTags.BROWSER, "Document-start scripts unsupported on this WebView — intercept-only mode")
    }

    /**
     * The device's System WebView lacks a feature flag the
     * service-worker download bridge needs (spec 025 Batch E, §4):
     * the bridge was NOT installed on this tab and SW downloads
     * fall back to the normal path — logged in Debug logs so a
     * missing bridge is diagnosable, not silent.
     */
    override fun onServiceWorkerBridgeUnsupported() {
        NeoLog.i(LogTags.BROWSER, "Service-worker download bridge unsupported on this WebView — SW downloads fall back to the normal path")
    }

    /**
     * A tab's WebView was created (Lane A diagnostics, phone
     * verdict #3 Bug A): one NeoLog line per tab creation with
     * the memory headroom + the WebView build — a tab-load crash
     * is only diagnosable with the conditions the tab was
     * created under. (Gate-fix 2026-12-08: Lane D deleted this
     * override's header while removing the sniffer wiring, which
     * orphaned the body and closed the class early — restored
     * without the sniffer line, which stays deleted.)
     */
    override fun onTabWebViewCreated(tab: WebPageTab) {
        // Lane A diagnostics (phone verdict #3 Bug A): one line
        // per tab creation with the memory headroom + the WebView
        // build — a tab-load crash is only diagnosable with the
        // conditions the tab was created under. Guarded: a failed
        // memory / package read must never break tab creation.
        runCatching {
            val activityManager =
                activityContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            activityManager?.getMemoryInfo(memInfo)
            val webViewVersion = runCatching {
                WebViewCompat.getCurrentWebViewPackage(activityContext)?.versionName
            }.getOrNull() ?: "unknown"
            NeoLog.i(
                LogTags.BROWSER,
                "tab-created tab=${tab.id} mem-avail-mb=${memInfo.availMem / 1_048_576} " +
                    "mem-total-mb=${memInfo.totalMem / 1_048_576} webview=$webViewVersion",
            )
        }
        // Lane F (VS Engine): wire this tab's video detection — the
        // registry + sniffer, the `VsSniffer` JS interface, and the
        // passive request observation. Guarded: a failed wiring must
        // never break tab creation, and detection is best-effort —
        // the browser works without it.
        wireVsForTab(tab)
    }

    /**
     * Lane F: builds (or reuses) the tab's VS wiring and attaches
     * it to the tab's WebView + client. The sniffer probes with the
     * shared probe transport and this tab's session cookies; the
     * blocklist stays ALLOW_ALL (v1 — the filter engine has no cheap
     * URL-level check; see the proof note). The request hook only
     * launches a coroutine — it never blocks the load — and the
     * registry's own `onRequest` returns after a cheap classify +
     * dedup check (the probe runs in the registry's scope).
     */
    private fun wireVsForTab(tab: WebPageTab) {
        runCatching {
            installSwRequestObserverOnce()
            val wiring = vsWiringByTab.getOrPut(tab.id) {
                // Lane G1: the tab's in-page playlist fetch transport —
                // the fallback when the direct OkHttp fetch fails (the
                // 1DM model: the page's own fetch with the full session).
                val pageFetchTransport = tab.webView?.let { VsPageFetchTransport(it) }
                // Step 4: ONE body store per tab, shared by the
                // sniffer (fetchText reads it first) and the registry
                // (onMediaBody writes it) — the same instance, or
                // captured bodies would never reach the resolver.
                val mediaBodyStore = InMemoryVsMediaBodyStore()
                val sniffer = VsSnifferEngine(
                    okHttpClient = DownloadHttpClient.createProbeClient(),
                    cookieProvider = VsCookieProvider { url -> cookiesForTab(tab, url).orEmpty() },
                    pageFetcher = pageFetchTransport ?: VsPageFetcher.NONE,
                    mediaBodyStore = mediaBodyStore,
                    // Compat batch: the tab's per-site capture
                    // settings at wiring time (re-applied on every
                    // navigation in startVsPage).
                    initialCaptureSettings = vsCaptureSettingsFor(tab),
                    // B1 (CP-VS-5): the diagnostic sink.
                    diagnostics = vsDiagnostics,
                )
                VsTabWiring(
                    sniffer = sniffer,
                    // Step 2: the registry reads the tab's pipeline
                    // referer/header store through this adapter.
                    registry = VsRegistry(
                        sniffer,
                        interceptRecords = TabInterceptRecords(tab),
                        mediaBodyStore = mediaBodyStore,
                        initialCaptureSettings = vsCaptureSettingsFor(tab),
                        // B1 (CP-VS-5): the diagnostic sink.
                        diagnostics = vsDiagnostics,
                    ),
                    pageFetchTransport = pageFetchTransport,
                )
            }
            tab.webView?.addJavascriptInterface(
                VsDomBridge(
                    onMediaFound = { url, title, poster, formatHint ->
                        hostScope.launch {
                            runCatching {
                                wiring.registry.onDomMedia(
                                    url = url,
                                    title = title ?: "",
                                    poster = poster,
                                    formatHint = formatHint,
                                    // Lane G1: DOM-detected streams used
                                    // to be probed with NO Referer and
                                    // OkHttp's default User-Agent (a 403
                                    // on referer/UA-gated hosts). Pass the
                                    // tab URL + tab UA.
                                    pageUrl = tab.url,
                                    userAgent = tab.userAgent,
                                )
                            }
                        }
                    },
                    onPageFetchResult = { requestId, ok, body, finalUrl ->
                        wiring.pageFetchTransport?.complete(requestId, ok, body, finalUrl)
                    },
                    onMediaBody = { url, body, mime ->
                        // Step 4: the page's fetch/XHR hooks read a
                        // playlist body in-page — feed it to the
                        // registry (the bridge runs on the JS thread;
                        // the registry call is a coroutine launch).
                        hostScope.launch {
                            runCatching {
                                wiring.registry.onMediaBody(url, body.orEmpty(), mime.orEmpty())
                            }
                        }
                    },
                    onBlobMediaFound = { blobUrl, title, poster ->
                        // Compat batch: a <video> element playing a
                        // blob: URL. The blob's metadata comes from
                        // the page's blob registry — never a network
                        // probe (a blob: URL is only valid in its
                        // page). An unsafe extension never reaches
                        // the registry (the hand-off refuses it
                        // again at download time).
                        hostScope.launch {
                            runCatching {
                                val metadata = fetchBlobMetadata(tab, blobUrl) ?: return@launch
                                if (!DownloadHandoff.isSafeBlobExtension(metadata.extension)) return@launch
                                wiring.registry.onBlobMedia(
                                    blobUrl = blobUrl,
                                    mimeType = metadata.mimeType,
                                    sizeBytes = metadata.size,
                                    extension = metadata.extension,
                                    fileName = metadata.fileName,
                                    title = title ?: "",
                                    poster = poster,
                                    pageUrl = tab.url,
                                    userAgent = tab.userAgent,
                                )
                            }
                        }
                    },
                ),
                "VsSniffer",
            )
            tab.webPageClient.onRequestObserved = { request, pageUrl ->
                hostScope.launch {
                    runCatching {
                        wiring.registry.onRequest(
                            VsRequest(
                                url = request.url.toString(),
                                headers = request.requestHeaders,
                                pageUrl = pageUrl,
                                pageTitle = tab.title,
                                userAgent = tab.userAgent,
                                // Step 3: the iframe marker — the
                                // platform's Sec-Fetch-Dest (the
                                // pipeline's step-9 primary signal;
                                // modern WebViews always stamp it).
                                isSubdocument = isSubdocumentRequest(request),
                                // B3 (CP-VS-1, P1-VS-11): the request
                                // method — a POST-only manifest is
                                // never probed with GET.
                                method = request.method,
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * Compat batch: the tab's per-site capture settings, resolved
     * through the live domain lookup (subdomain walk). A blank URL
     * reads as the defaults (capture ON everywhere).
     */
    private fun vsCaptureSettingsFor(tab: WebPageTab): VsCaptureSettings {
        val host = canonicalPermissionHost(tab.url)
        return VsDownloadMapping.siteSettingsToVsCaptureSettings(domainSettings.siteSettings(host))
    }

    /**
     * Compat batch: pushes the tab's current per-site capture
     * settings into its sniffer + registry (live, no re-create).
     * Turning capture OFF clears the published videos at once
     * (the registry does that in `updateCaptureSettings`).
     */
    private suspend fun applyVsCaptureSettings(tab: WebPageTab) {
        val wiring = vsWiringByTab[tab.id] ?: return
        val settings = vsCaptureSettingsFor(tab)
        wiring.sniffer.updateCaptureSettings(settings)
        wiring.registry.updateCaptureSettings(settings)
    }

    /**
     * B2 (CP-VS-4, P1-VS-10): synchronous half of
     * [applyVsCaptureSettings] — assigns the tab's current per-site
     * settings into its sniffer + registry on the calling thread,
     * before [VsRegistry.startPage] runs. The sniffer's setter is
     * already a plain assignment; the registry's
     * [VsRegistry.setCaptureSettings] is the same. The capture-OFF
     * group clear that [VsRegistry.updateCaptureSettings] does is not
     * needed here: [VsRegistry.startPage] clears the groups
     * immediately after.
     */
    private fun applyVsCaptureSettingsSync(tab: WebPageTab) {
        val wiring = vsWiringByTab[tab.id] ?: return
        val settings = vsCaptureSettingsFor(tab)
        wiring.sniffer.updateCaptureSettings(settings)
        wiring.registry.setCaptureSettings(settings)
    }

    /**
     * Compat batch: the per-site additional lists as JS window
     * vars (`window.__vsExtraMediaExtensions` /
     * `window.__vsExtraMediaTypes`), which the injection script
     * reads lazily in `looksLikeMedia` /
     * `inspectContentTypeAndBody`. Values are JSON-encoded one by
     * one — never raw string interpolation, so a hostile setting
     * cannot break out of the literal. Empty when the site has
     * not opted into additional sniffing (the JS net then matches
     * the native gate exactly). Extensions carry their leading
     * dot (the script substring-matches them).
     */
    private fun vsExtraMediaVarsScript(settings: VsCaptureSettings): String {
        fun array(values: List<String>): String =
            values.joinToString(prefix = "[", postfix = "]", separator = ",") {
                DownloadHandoff.jsonEncode(it)
            }
        val extensions = if (settings.additionalResourceSniffing) {
            VsCaptureSettings.additionalExtensionSet(settings.additionalFileExtensions)
                .map { ".$it" }
        } else {
            emptyList()
        }
        val types = if (settings.additionalResourceSniffing) {
            VsCaptureSettings.additionalContentTypeSet(settings.additionalContentTypes).toList()
        } else {
            emptyList()
        }
        return "window.__vsExtraMediaExtensions=${array(extensions)};" +
            "window.__vsExtraMediaTypes=${array(types)};"
    }

    /**
     * VS Engine step 3: is this request from a subdocument
     * (iframe)? The platform's `Sec-Fetch-Dest` — the pipeline's
     * step-9 primary signal (modern WebViews always stamp it; a
     * main-frame navigation is never a subdocument). The legacy
     * Accept/extension fallback lives in the pipeline, not here:
     * the host only needs the platform signal to rank referers.
     */
    private fun isSubdocumentRequest(request: WebResourceRequest): Boolean {
        if (request.isForMainFrame) return false
        val dest = request.requestHeaders.entries
            .firstOrNull { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }
            ?.value?.trim()?.lowercase()
        return dest in TabInterceptRecords.SUBDOCUMENT_DESTINATIONS
    }

    /**
     * VS Engine step 5 (§5/§4): the global ServiceWorkerClient
     * sees the service worker's own network fetches — requests the
     * page's WebViewClient never sees, because a SW-served playlist
     * bypasses `shouldInterceptRequest`. Feed them to the CURRENT
     * tab's registry, exactly like `onRequestObserved`: the
     * registry classifies + dedups, so non-media SW traffic is a
     * cheap no-op, and the SW fetch's real headers (the iframe
     * document's Referer) reach the probe. Runs on the SW worker
     * thread — the observer only launches a coroutine, never blocks
     * the fetch. Routing is by current tab: the SW client carries
     * no tab id, and the foreground tab is the one whose picker is
     * visible (a background tab's SW fetch can surface in the
     * current tab's picker — rare and harmless: the entry still
     * resolves and downloads correctly).
     */
    private var swObserverInstalled = false

    private fun installSwRequestObserverOnce() {
        if (swObserverInstalled) return
        swObserverInstalled = true
        SwProbeRouter.requestObserver = { request ->
            hostScope.launch {
                runCatching {
                    // B2 (CP-VS-4, P2-VS-11): route by the SW
                    // request's Referer when it names a tab; the
                    // current tab otherwise (see swTabIdForReferer).
                    val referer = request.requestHeaders.entries
                        .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                        ?.value.orEmpty()
                    val tab = swTabIdForReferer(referer)
                        ?.let { id -> tabsManager.allTabs.firstOrNull { it.id == id } }
                        ?: currentTab() ?: return@launch
                    vsWiringByTab[tab.id]?.registry?.onRequest(
                        VsRequest(
                            url = request.url.toString(),
                            headers = request.requestHeaders,
                            pageUrl = tab.url,
                            pageTitle = tab.title,
                            userAgent = tab.userAgent,
                            isSubdocument = isSubdocumentRequest(request),
                            // B3 (CP-VS-1, P1-VS-11): the request
                            // method — a POST-only manifest is never
                            // probed with GET.
                            method = request.method,
                        ),
                    )
                }
            }
        }
    }

    /**
     * B2 (CP-VS-4, P2-VS-11): the tab a ServiceWorker fetch belongs
     * to, by the request's Referer — the SW client carries no tab id,
     * so the Referer is the only attribution signal. Exact page-URL
     * match first, then same-host match against the page each tab's
     * registry was last started for. Null when the platform gives no
     * usable signal (no Referer, or no tab matches) — the caller
     * falls back to the current tab, so a background tab's SW fetch
     * can surface in the foreground tab's picker (recorded as rare
     * and harmless by the universal batch). Internal for tests.
     */
    internal fun swTabIdForReferer(referer: String): Int? {
        if (referer.isBlank()) return null
        vsWiringByTab.entries.firstOrNull { it.value.lastPageUrl == referer }?.let { return it.key }
        val refererHost = runCatching { Uri.parse(referer).host?.lowercase() }.getOrNull()
            ?: return null
        return vsWiringByTab.entries.firstOrNull { (_, wiring) ->
            val pageHost = runCatching {
                Uri.parse(wiring.lastPageUrl ?: "").host?.lowercase()
            }.getOrNull()
            pageHost != null && pageHost == refererHost
        }?.key
    }

    /**
     * Lane F: starts a new VS page for the tab's navigation — guarded
     * by URL, so a duplicate start for the same URL never wipes
     * detections that already arrived. A navigation of the current
     * tab closes the picker (its videos are gone).
     */
    private fun startVsPage(tab: WebPageTab) {
        val wiring = vsWiringByTab[tab.id] ?: return
        val url = tab.url
        if (url.isBlank() || url == wiring.lastPageUrl) return
        wiring.lastPageUrl = url
        // B2 (CP-VS-4, P1-VS-10): the new page's settings apply
        // SYNCHRONOUSLY, before startPage runs — the lookup is a
        // cheap in-memory read (vsCaptureSettingsFor does no I/O),
        // and any subresource intercept observed after this returns
        // is classified under the new page's settings, not the
        // previous site's.
        applyVsCaptureSettingsSync(tab)
        hostScope.launch {
            runCatching {
                wiring.registry.startPage(url, tab.title)
            }
        }
        if (tab == currentTab()) state.closeVsPicker()
    }

    /**
     * Lane F: collects the tab's registry videos into
     * `state.vsVideos` (current tab only — every other tab's job is
     * cancelled first). DRM variants are filtered out here, so the
     * chip count and the picker list always agree.
     */
    private fun collectVsVideos(tab: WebPageTab) {
        vsWiringByTab.values.forEach { it.videosJob?.cancel(); it.videosJob = null }
        val wiring = vsWiringByTab[tab.id]
        if (wiring == null) {
            state.setVsVideos(emptyList())
            return
        }
        wiring.videosJob = hostScope.launch {
            runCatching {
                wiring.registry.videos.collect { videos ->
                    val visible = VsDownloadMapping.visibleVideos(videos)
                    // Lane G1 diagnostics: the build-11 phone log had NO
                    // detection line at all — a silent sniffer looked
                    // identical to a working one with no videos on the
                    // page. Log the detection count per tab and whether
                    // the chip shows, on every emission.
                    NeoLog.i(
                        LogTags.BROWSER,
                        "VS videos tab=${tab.id} videos=${visible.size} " +
                            "variants=${visible.sumOf { it.variants.size }} " +
                            "chip=${if (visible.isEmpty()) "hide" else "show"}",
                    )
                    state.setVsVideos(visible)
                }
            }
        }
    }

    /** Lane F: injects the VS DOM sniffer into the tab's finished page. */
    private fun injectVsSniffer(tab: WebPageTab) {
        val view = tab.webView ?: return
        if (!view.settings.javaScriptEnabled) return
        // Compat batch: capture off for this site = no hooks, no
        // picker. The per-site additional lists ride in as window
        // vars right after the injection (the script reads them
        // lazily — a settings change refreshes them without a
        // re-inject).
        val wiring = vsWiringByTab[tab.id]
        val settings = wiring?.sniffer?.captureSettings ?: VsCaptureSettings()
        if (!settings.captureEnabled) return
        // B11 (CP-VS-6, P1-7): forget the script's `seen` set before
        // the re-scan below, so URLs rejected under the old
        // additional lists are re-reported under the new ones. The
        // call is a no-op on first install (`__vsClearSeen` is only
        // defined by the injected script). Clearing the whole set
        // is safe: the registry still holds published videos' keys,
        // so their re-reports are silent no-ops — only
        // registry-cleared rejected keys re-probe.
        runCatching { view.evaluateJavascript("window.__vsClearSeen && window.__vsClearSeen();", null) }
        // The script is safe to inject repeatedly (re-injection just
        // re-scans) and hooks fetch/XHR + MutationObserver, so videos
        // loaded after the finish are caught as well.
        runCatching { view.evaluateJavascript(VS_SNIFFER_INJECTION_JS, null) }
        runCatching { view.evaluateJavascript(vsExtraMediaVarsScript(settings), null) }
    }

    /**
     * Lane F: resolves a picked variant and opens the download editor
     * for it. Runs in hostScope (network I/O). DIRECT files go through
     * the existing link editor (the SW prepare is kept); PLAYLISTs
     * open the playlist editor (no SW prepare — the manifest is not
     * the file). A failure toasts and clears the resolving state; the
     * picker stays open so the user can pick another variant.
     */
    private fun resolveVsVariant(stream: VsStream) {
        val tab = currentTab()
        val wiring = tab?.let { vsWiringByTab[it.id] }
        if (wiring == null) {
            state.clearVsResolving()
            state.toast("Couldn't load this video — check your connection and try again")
            return
        }
        hostScope.launch {
            try {
              // Lane G1 diagnostics: log the resolve start + outcome with
              // the underlying reason. The build-11 log only had the
              // generic failure line, which cannot distinguish a 403
              // from a redirect from a timeout (the resolver now names
              // the status / exception + host in the message).
              NeoLog.i(
                  LogTags.BROWSER,
                  "VS resolve start: host=${NeoLog.hostOf(stream.url)} " +
                      "format=${stream.format} quality=${stream.qualityLabel}",
              )
              // VsResolver.resolve() already returns Result (it wraps its
              // body in runCatching), so no outer runCatching here — that
              // would double-wrap into Result<Result<…>> and the fold
              // below would see a Result instead of the resolved download.
              val result = VsResolver(wiring.sniffer, vsDiagnostics).resolve(stream)
              state.clearVsResolving()
              result.fold(
                  onSuccess = { resolved ->
                      NeoLog.i(
                          LogTags.BROWSER,
                          "VS resolve ok: host=${NeoLog.hostOf(stream.url)} " +
                              "kind=${resolved.transferKind} segments=${resolved.segments.size} " +
                              "audioSegments=${resolved.audioSegments.size}",
                      )
                      state.closeVsPicker()
                      when (resolved.transferKind) {
                          VsTransferKind.DIRECT -> {
                              if (stream.isBlob) {
                                  // Compat batch: a blob video goes
                                  // through the existing blob editor
                                  // path — retain while open, and the
                                  // confirm reads the bytes out of the
                                  // page (the engine can never fetch a
                                  // blob: URL). The release on editor
                                  // close is already wired (see
                                  // onDownloadEditorClosed).
                                  VsDownloadMapping.toBlobEditorRequest(stream, resolved.fileName)?.let { request ->
                                      retainBlobForEditor(stream.url)
                                      state.openDownloadEditorForRequest(request)
                                  } ?: state.openDownloadEditorForLink(
                                      url = stream.url,
                                      mimeType = stream.mimeType,
                                      sizeBytes = stream.fileSizeBytes.takeIf { it > 0 },
                                  )
                                  return@fold
                              }
                              // B4 (CP-403, P1-VS-1): the DIRECT target
                              // carries the resolved session (ranked
                              // referer, UA, cookies, additionalHeaders)
                              // and the title — the old
                              // openDownloadEditorForLink path re-derived
                              // the referer from the current tab URL and
                              // lost the title, and the
                              // openDownloadEditorForAv branch carried no
                              // session at all (its audio leg now rides
                              // in the same target). The blob branch
                              // above and the long-press path are
                              // untouched.
                              state.openDownloadEditorForDirect(resolved)
                          }
                          VsTransferKind.PLAYLIST -> state.openDownloadEditorForPlaylist(resolved)
                      }
                  },
                  onFailure = { error ->
                      NeoLog.w(LogTags.BROWSER, "VS resolve failed: ${error.message}")
                      state.toast(
                          if (error.message?.contains("DRM", ignoreCase = true) == true) {
                              "This video is protected and can't be downloaded"
                          } else {
                              "Couldn't load this video — check your connection and try again"
                          },
                      )
                  },
              )
            } catch (e: CancellationException) {
                state.clearVsResolving()
                throw e
            } catch (e: Exception) {
                // B22 (silence audit): VsResolver.resolve() returns a
                // Result, but the editor open inside the fold (mapping,
                // blob retain, state writes) could still throw — the
                // picker had already closed and the resolving state was
                // cleared, so the tap vanished with no editor, no row
                // and no message (and an uncaught throw on hostScope).
                // Name it like a resolve failure; the picker state is
                // left as the fold left it.
                state.clearVsResolving()
                NeoLog.w(LogTags.BROWSER, "VS resolve/editor failed: ${e.message}")
                state.toast("Couldn't load this video — check your connection and try again")
            }
        }
    }

    /**
     * Lane A diagnostics (phone verdict #3 Bug A): one NeoLog
     * line per [createWebView] stage boundary, plus the
     * last-stage marker — the last stage before a tab-load crash
     * names where creation died. The marker call is guarded: a
     * missing / failing marker must never break the log line.
     */
    override fun onTabCreateStage(tabId: Long, stage: String, urlHost: String) {
        NeoLog.i(LogTags.BROWSER, "tab-create tab=$tabId stage=$stage url=$urlHost")
        runCatching { LastStageMarker.record(stage, tabId, urlHost) }
    }

    /**
     * Lane D (sim run 5 S04/S05): a stalled main-frame navigation
     * reaches NeoLog — the core also logs it via FulgurisLog, so it
     * is visible in logcat without this override. Host only, never
     * a full URL. Fires at most once per navigation.
     */
    override fun onNavigationStalled(tab: WebPageTab, urlHost: String, progress: Int, stalledMs: Long) {
        NeoLog.w(LogTags.BROWSER, "navigation stalled tab=${tab.id} host=$urlHost progress=$progress idleMs=$stalledMs")
    }

    /**
     * Phone-crash fix (owner order 2026-12-05 — "advanced logs in
     * the APK"): a non-String bridge message reaches NeoLog — the
     * phone Debug-logs export shows the payload type + decision
     * (e.g. "type=arraybuffer size=41 decision=ignored-malformed")
     * instead of a crash. Host only in the detail, never a payload
     * or a full URL.
     */
    override fun onSwBridgeMessage(tab: WebPageTab, detail: String) {
        NeoLog.i(LogTags.BROWSER, "sw-bridge tab=${tab.id} $detail")
    }

    /**
     * A service-worker download is ready (spec 025 Batch E, §4):
     * the page's worker validated the fetch and [prepared] is
     * streaming. The host stores it here (closing any previous
     * un-consumed one — a Prepared holds a live stream and must not
     * leak); Batch G1 consumes it ([takePendingSwPrepared]) when
     * the download hand-off builds the `DownloadInfo` whose source
     * is the bridge stream. The download editor still opens in the
     * meantime — the Prepared is only the stream, not the decision.
     */
    override fun onServiceWorkerDownloadReady(prepared: ServiceWorkerDownloadBridge.Prepared) {
        pendingSwPrepared?.close()
        pendingSwPrepared = prepared
        NeoLog.i(LogTags.BROWSER, "Service-worker download ready: ${NeoLog.sanitizeUrl(prepared.url)}")
    }

    /**
     * The pending service-worker download (Batch G1 consumes it).
     * Null when no SW download was prepared, or after G1 took it.
     */
    var pendingSwPrepared: ServiceWorkerDownloadBridge.Prepared? = null
        private set

    /** Peeks at the pending service-worker download without taking it (Gap 16 — see below). */
    fun peekPendingSwPrepared(): ServiceWorkerDownloadBridge.Prepared? = pendingSwPrepared

    /** Takes (and clears) the pending service-worker download, if any. */
    fun takePendingSwPrepared(): ServiceWorkerDownloadBridge.Prepared? {
        val prepared = pendingSwPrepared
        pendingSwPrepared = null
        return prepared
    }

    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 16): takes the
     * pending service-worker download ONLY when it is for [url].
     * A Prepared for a different URL is left alone for its own
     * capture — the old shape (take unconditionally, then drop on
     * a URL mismatch) discarded it, and a discarded Prepared is a
     * leaked page-side stream whose download can never drain. A
     * taken Prepared is the caller's to drain or close.
     */
    fun takePendingSwPreparedFor(url: String): ServiceWorkerDownloadBridge.Prepared? {
        val prepared = pendingSwPrepared ?: return null
        if (prepared.url != url) return null
        pendingSwPrepared = null
        return prepared
    }

    /**
     * Spec 025 §4 (SW trigger fix 2026-12-03, R-1): true when the
     * current tab's worker CAN serve [url] — the bridge's own
     * design, not a guess. The page-side `prepare` only succeeds
     * same-origin with a controlling worker (its `fetch` is
     * `same-origin`, and a registration whose active worker is not
     * the page's controller answers `context` instead of `ready`);
     * so "installed + controlled + same origin as the tab's
     * document" is exactly the set of URLs the worker can serve.
     * A URL outside that set is never attempted speculatively: a
     * `context` answer would re-issue the prepare in a DirectContext
     * — a hidden-WebView load per download — and an installed bridge
     * with no worker at all would burn the whole 8 s deadline on
     * every download. Those paths stay available to prepares that
     * are explicitly requested (a link already flagged SW-served, a
     * retry), never to the trigger.
     */
    fun isWorkerServableUrl(url: String): Boolean {
        val bridge = currentTab()?.serviceWorkerBridge ?: return false
        if (!bridge.isInstalled || !bridge.controlled) return false
        val docOrigin = bridge.origin?.let { ServiceWorkerDownloadBridge.originOf(it) } ?: return false
        val urlOrigin = ServiceWorkerDownloadBridge.originOf(url) ?: return false
        return urlOrigin == docOrigin
    }

    /**
     * Spec 025 §4 (SW trigger fix 2026-12-03, R-1): the trigger —
     * prepares the SW drain for a FIRST download of a worker-served
     * URL, with no prior prepare and no flag. Takes an already
     * pending Prepared for [url] first (a previous prepare, a retry);
     * else, when the tab's worker can serve the URL (see
     * [isWorkerServableUrl]), starts the prepare and awaits the
     * ready callback — bounded by the bridge's own 8 s prepare
     * deadline (plus a small hop slack), and failing fast when the
     * in-flight prepare closes without ready (fallback / error /
     * the bridge's own timeout — the active count drops back to
     * its baseline). Any other outcome — no bridge, not servable,
     * failed or timed-out prepare — returns null and the caller
     * falls back to plain HTTP; a failed prepare never blocks a
     * download. The returned Prepared is the caller's to drain or
     * close (the editor holds it; a dismiss closes it).
     */
    suspend fun prepareSwForDownload(
        url: String,
        mimeType: String?,
        sizeBytes: Long?,
    ): ServiceWorkerDownloadBridge.Prepared? {
        takePendingSwPreparedFor(url)?.let { return it }
        val tab = currentTab() ?: return null
        val bridge = tab.serviceWorkerBridge ?: return null
        if (!isWorkerServableUrl(url)) return null
        // The prepare reads only url/MIME/size. It adds exactly
        // one in-flight entry (a Prepared, or a DirectContext while
        // it bootstraps); when it closes without ready, the count
        // drops back — the fail-fast signal.
        val baseline = bridge.activeCount()
        bridge.prepare(url, mimeType, null, sizeBytes ?: -1L) { prepared ->
            onServiceWorkerDownloadReady(prepared)
        }
        val deadline = System.currentTimeMillis() + ServiceWorkerDownloadBridge.PREPARE_TIMEOUT_MS + 500L
        while (System.currentTimeMillis() < deadline) {
            takePendingSwPreparedFor(url)?.let { return it }
            if (bridge.activeCount() <= baseline) return null
            kotlinx.coroutines.delay(50)
        }
        return null
    }

    /**
     * The hide-element picker (spec 025 Batch D, §19): start it on
     * the current tab's page. The picked selector arrives through
     * [onHideElementPicked] (the confirm dialog), a cancel through
     * [onHideElementPickerCancelled]. No-op when there is no
     * current tab.
     */
    override fun startHideElementPicker() {
        val tab = tabsManager.currentTab ?: return
        state.hideElementPickerActive = true
        tab.startHideElementPicker(
            onPicked = { selector -> onHideElementPicked(selector) },
            onCancelled = { onHideElementPickerCancelled() },
        )
    }

    /** The picker reported a selector — show the confirm dialog (the rule is added on confirm). */
    private fun onHideElementPicked(selector: String) {
        state.hideElementPickerActive = false
        val tab = tabsManager.currentTab ?: return
        val domain = runCatching { android.net.Uri.parse(tab.url).host }.getOrNull().orEmpty()
        if (domain.isBlank()) return
        state.showHideElementConfirm(domain, selector)
    }

    /** The picker was cancelled (Escape) — clear the banner. */
    private fun onHideElementPickerCancelled() {
        state.hideElementPickerActive = false
    }

    /** Stop the picker (the banner's Cancel). */
    override fun stopHideElementPicker() {
        tabsManager.currentTab?.stopHideElementPicker()
        state.hideElementPickerActive = false
    }

    /**
     * The user confirmed hiding an element (the confirm dialog's
     * Hide): add the `domain##selector` manual rule through the
     * ad-block controller (Batch C's composer) and clear the
     * dialog. The rule takes effect on the next navigation (the
     * cosmetic cache rebuilds).
     */
    override fun confirmHideElement(domain: String, selector: String) {
        // (NeoState already cleared the confirm before calling the
        // bridge — the state is null here; the rule is the only work.)
        val rule = "$domain##$selector"
        val controller = state.adBlockController ?: return
        controller.addManualRule(rule)
        state.toast("Element hidden on $domain")
    }

    /** The user dismissed the hide-element confirm dialog. */
    override fun dismissHideElementConfirm() {
        // (NeoState already cleared the confirm before calling the
        // bridge — there is nothing to clear here.)
    }

    /**
     * Spec 025 H (§15): the ask-before-open-new-tab answer — the
     * held transport opens the tab only on Allow; on Deny (or a
     * dismiss) it is dropped and the tab never opens. Audit C2:
     * the head completes and the next queued confirm shows.
     */
    override fun answerOpenTabConfirm(allow: Boolean) {
        val head = pendingAskOpenTabs.completeHead()
        if (allow && head != null) openPopupTab(head.resultMsg)
        pendingAskOpenTabs.head()?.let { state.showOpenTabConfirm(it.domain) }
    }

    override fun allowPopupsForSite(): Boolean {
        val head = pendingBlockedPopups.completeHead() ?: return false
        // Persist the per-site exception (the same apply-then-persist
        // shape as onSiteSettingsChanged), then open the pop-up. Both
        // the boolean exception and the three-state policy are set to
        // ALLOW so they agree (spec 025 Batch C, §8).
        val settings = domainSettings.siteSettings(head.domain)
            .copy(popupsAllowed = true, popupHandling = 1)
        domainSettings.refreshSiteSettings(head.domain, settings)
        hostScope.launch { prefsStore.set(head.domain, settings) }
        val opened = openPopupTab(head.resultMsg)
        // Acting on one surfaces the next queued pop-up (R-3).
        showNextBlockedPopupNotice()
        return opened
    }

    override fun dismissBlockedPopup() {
        // Dismissing drops only the head — the next queued pop-up
        // (if any) surfaces in the notice (R-3).
        pendingBlockedPopups.completeHead()
        showNextBlockedPopupNotice()
    }

    /**
     * Spec 025 Batch G1 (§9.1): opens the editor for a download the
     * ad-blocker blocked, bypassing the check — the blocked-download
     * snackbar's "Allow" (the user's explicit override for this one
     * download). The editor still opens (no direct start — the
     * override is for THIS download, and the editor is where the
     * user confirms it).
     */
    override fun allowBlockedDownload(url: String) {
        val tab = currentTab()
        val info = DownloadInfoBuilder()
            .setUri(url)
            .setFileName(null)
            .setContentType(null)
            .setLength(-1L)
            .setUserAgent(tab?.userAgent)
            .setReferer(tab?.url)
            .setRefererOriginal(tab?.url)
            .setAdditionalHeaders(tab?.requestContext?.headersFor(url).orEmpty())
            .setCookies(null)
            .setType(DownloadHandoff.deriveLinkType(url, null))
            .build()
        NeoLog.i(LogTags.BROWSER, "Blocked download allowed once: ${NeoLog.sanitizeUrl(url)}")
        hostScope.launch { openEditor(info) }
    }

    /**
     * Spec 025 §4 (SW trigger fix 2026-12-03, R-1): opens the
     * download editor for a link the user picked (long-press
     * menu — the [BrowserHostBridge] entry).
     * The SW drain is prepared FIRST, while the user still has
     * nothing on screen: when the tab's worker can serve the URL,
     * the prepare runs (bounded by the bridge's 8 s deadline) and
     * the editor opens with the drain attached — the confirm hands
     * it to the engine, a dismiss closes it (the same hold the
     * hand-off's [openEditor] already implements). A failed /
     * timed-out prepare, or a URL the worker cannot serve, opens
     * the plain editor (HTTP fallback) — the gate never delays a
     * plain download, and the editor never opens twice (the whole
     * open happens once, after the prepare resolves).
     * The session travels with the info (tab UA, referer, the
     * session cookie, the page's request headers) — the same
     * identity the listener hand-off builds in [buildDownloadInfo]
     * (Gap 2 / Gap 17), so a login-protected capture enqueues with
     * its session instead of 403ing.
     */
    override fun openLinkDownloadEditor(url: String, mimeType: String?, sizeBytes: Long?) {
        hostScope.launch {
            // The download's tab, captured BEFORE the prepare: the
            // user may switch tabs while the prepare awaits, and
            // the info (referer / UA / cookie) belongs to the page
            // the link came from, not the tab current afterwards.
            val tab = currentTab()
            val prepared = prepareSwForDownload(url, mimeType, sizeBytes)
            val info = DownloadInfoBuilder()
                .setUri(url)
                .setFileName(null)
                .setContentType(mimeType)
                .setLength(sizeBytes ?: -1L)
                .setUserAgent(tab?.userAgent)
                .setReferer(tab?.url)
                .setRefererOriginal(tab?.url)
                .setAdditionalHeaders(tab?.requestContext?.headersFor(url).orEmpty())
                .setCookies(tab?.let { cookiesForTab(it, url) })
                .setType(DownloadHandoff.deriveLinkType(url, mimeType))
                .setServiceWorker(prepared != null)
                .setPreparedId(prepared?.id)
                .setSwPrepared(prepared?.let { PreparedSwDrain(it) })
                .build()
            NeoLog.i(LogTags.BROWSER, "Link editor for ${NeoLog.sanitizeUrl(url)} (sw=${prepared != null})")
            openEditor(info)
        }
    }

    override fun onCloseWindow(tab: WebPageTab) {
        val position = tabsManager.indexOfTab(tab)
        if (position >= 0) deleteTabAt(position)
    }

    override fun onDownloadRequested(request: BrowserDownloadRequest) {
        if (request.isBlob) currentBlobFilename = request.filename
        // Spec 025 Batch G1 (§9): the hand-off is async (the
        // ad-block check runs on a background thread) — the
        // listener's thread must not block on it. NeoLog at every
        // step; no silent gate.
        hostScope.launch { resolveDownload(request) }
    }

    /**
     * B22: tells the user why a suppressed hand-off did nothing —
     * the branches used to only log, so a tap on a video already in
     * Downloads looked like the app ignoring it. The copy and the
     * per-URL cooldown live in [DownloadHandoff.suppressionToast]
     * (pure, unit-tested); this records the toast time and shows it.
     */
    private fun toastSuppression(
        suppression: DownloadHandoff.HandoffSuppression,
        url: String,
        onlyFailedDownload: Boolean,
    ) {
        val nowMs = System.currentTimeMillis()
        val message = DownloadHandoff.suppressionToast(
            suppression = suppression,
            onlyFailedDownload = onlyFailedDownload,
            lastToastAtMs = suppressionToastAtByUrl[url],
            nowMs = nowMs,
        ) ?: return
        suppressionToastAtByUrl.entries.removeAll {
            nowMs - it.value >= DownloadHandoff.SUPPRESSION_TOAST_COOLDOWN_MS
        }
        suppressionToastAtByUrl[url] = nowMs
        state.toast(message)
    }

    /**
     * Spec 025 Batch G1 (§9): the download hand-off — 1DM's
     * `onDownloadStartResolved` re-implemented in NeoDM's own code.
     * Order (the §9 checklist, line by line):
     * 1. The refresh session (§10) first — a refresh capture
     *    re-probes through the engine and any Prepared is closed,
     *    so no prepare is attempted for it.
     * 2. The SW Prepared (Batch E): the trigger (SW trigger fix
     *    2026-12-03, R-1) — a prepared stream for THIS url is taken,
     *    else the prepare runs FIRST when the tab's worker can
     *    serve the URL (installed + controlling + same-origin,
     *    bounded by the 8 s prepare deadline; a failed / timed-out
     *    prepare falls back to HTTP). The drain rides the
     *    `DownloadInfo` into the `EnqueueRequest` (Gap 1), so the
     *    engine drains the worker's stream instead of fetching over
     *    plain HTTP. A Prepared for a different url is left alone
     *    for its own capture (Gap 16 — take-for-url, never
     *    take-and-drop).
     * 3. The ad-block check (§9.1): `getDownloadResponse` on a
     *    background thread, the same call the pipeline uses. Blocked
     *    → the 3000 ms SnackBar with action (the Prepared is closed
     *    so the stream never leaks); Redirect → blocked too (the
     *    rule redirects the request to a stub resource, not the
     *    file — the download must not proceed to the original URL).
     *    An exception → the Prepared is closed and the user is
     *    told (a toast), never a silent drop. After Allowed: the
     *    resource-list snapshot is restored (Gap 9) and, for a
     *    blob download, the registry metadata is evaluated (Gap 8
     *    — an unsafe extension refuses the download).
     * 4. The `DownloadInfo` builder: referer + headers from the
     *    tab's request context (Batch B steps 16–17), cookies from
     *    the WebView session, the link type, and the SW Prepared's
     *    id when one was consumed.
     * 5. The skip-editor decision: blob / data-URI / SW always the
     *    editor; else the per-site flag (Room Boolean: true → skip,
     *    false → unset — no site has ever set an explicit "show")
     *    → the global pref → editor or direct start. The direct
     *    start still runs through `startCapture`'s gates — the
     *    warn-before-data dialog (spec 023 B-01, the deliberate
     *    divergence) still applies.
     */
    private suspend fun resolveDownload(request: BrowserDownloadRequest) {
        val tab = currentTab()
        val tabId = tab?.id?.toString().orEmpty()
        val referer = request.referer ?: tab?.url
        NeoLog.i(LogTags.BROWSER, "Download hand-off: ${NeoLog.sanitizeUrl(request.url)}")
        // Phone-failure audit (2026-12-03, P0): the hand-off
        // used to run unguarded outside the ad-block check — a
        // phone-only failure (a bridge/WebView throw, a
        // resource-list race) vanished with no toast, no
        // editor, no row. 1DM's hand-off toasts on a task
        // exception (FEATURE_MAP §9); this one does now too.
        // `prepared` is the SW drain taken below; `handedOff`
        // marks the point the editor / warn park / engine owns
        // it, so the catch never closes a drain in use.
        var prepared: ServiceWorkerDownloadBridge.Prepared? = null
        var handedOff = false
        try {
            // 1. The refresh session (§10) FIRST — a refresh capture
            //    re-probes its fresh URL through the engine. The
            //    refresh path prepares through its own trigger inside
            //    [resolveRefreshCapture] (final re-audit F-1, 2026-12-03),
            //    so a worker-served fresh URL drains instead of fetching
            //    over plain HTTP.
            // CI-fix-31 (F12-P0): fall back to the session for THIS
            // url on any tab — the refresh tab's listener can fire
            // before its tab switch lands, so currentTab() may still
            // be the old tab. The session's own tab id is the tab
            // the capture belongs to (see sessionForUrl). The session
            // check stays first: a pending engine refresh must never
            // starve behind the editor dedupe below.
            val session = refreshCoordinator?.sessionForTab(tabId)
                ?: refreshCoordinator?.sessionForUrl(request.url)
            if (session != null) {
                resolveRefreshCapture(request, session.tabId, session, takePendingSwPreparedFor(request.url))
                return
            }
            // CI-fix-31 (F12-P0): a second hand-off for the URL the
            // editor already shows is a duplicate, never a new
            // download — the listener can re-fire for the same URL
            // (the refresh tab re-loading it, a double tap) while the
            // editor is still open for it. Re-opening would reset
            // the user's edits and re-offer the same file.
            if (state.downloadEditorTarget?.url == request.url) {
                NeoLog.i(LogTags.BROWSER, "Download hand-off: duplicate for open editor, ignored: ${NeoLog.sanitizeUrl(request.url)}")
                return
            }
            // Sim run 1 (S15) + sim run 2 (S01–S05/S14/S15):
            // suppress the hand-off for a restored-tab reload
            // (the tab was restored from a saved session and has
            // had no user navigation since — the session restore
            // re-fires the listener on launch) and for a URL that
            // already has a completed download (dedup). B14
            // (CP-BRW-5 / P1-BRW-3): also for a URL that already
            // has a LIVE download — Running, Paused or Waiting
            // (a re-tap, or a page reload re-firing the listener,
            // after the hand-off would enqueue a second row for
            // the same file). Before the SW prepare, so a
            // suppressed hand-off consumes no Prepared; the
            // refresh session above still wins. The restore signal
            // is the tab's `restoredReloadPending` flag — NOT
            // `referer == url`: the run-1 signal suppressed every
            // fresh direct download, because a typed file URL
            // commits in the tab before the listener fires. A
            // genuine fresh navigation (typed URL, link click,
            // bookmark) has a fresh tab, or a tab whose first user
            // navigation already cleared the flag, so it proceeds.
            // A removed row is gone from the live list, so a
            // legitimately re-added URL proceeds (no match left).
            // B22: the matching rows are read once — the suppression
            // decision and its toast (below) must agree on which row
            // blocked the hand-off. A FAILED row (UI status Paused +
            // isFailed) still counts as live for suppression (B14: a
            // fresh editor would duplicate it; B21 resumes it from
            // its own Play button), but the toast names the failure.
            val matchingDownloads = state.downloads.filter { it.url == request.url }
            val suppression = DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = tab?.restoredReloadPending == true,
                hasCompletedDownload = matchingDownloads.any {
                    it.status == DlStatus.Done
                },
                hasLiveDownload = matchingDownloads.any {
                    it.status != DlStatus.Done
                },
            )
            when (suppression) {
                DownloadHandoff.HandoffSuppression.RestoredTabReload -> {
                    // Not a user action — stays silent (B22), and does
                    // not arm the toast cooldown, so a genuine tap
                    // right after launch still gets its feedback.
                    NeoLog.i(LogTags.BROWSER, "Download hand-off: restored-tab reload suppressed: ${NeoLog.sanitizeUrl(request.url)}")
                    return
                }
                DownloadHandoff.HandoffSuppression.AlreadyDownloaded -> {
                    NeoLog.i(LogTags.BROWSER, "Download hand-off: already downloaded, suppressed: ${NeoLog.sanitizeUrl(request.url)}")
                    toastSuppression(suppression, request.url, onlyFailedDownload = false)
                    return
                }
                DownloadHandoff.HandoffSuppression.AlreadyRunning -> {
                    NeoLog.i(LogTags.BROWSER, "Download hand-off: already running, suppressed: ${NeoLog.sanitizeUrl(request.url)}")
                    toastSuppression(
                        suppression,
                        request.url,
                        onlyFailedDownload = matchingDownloads.any { it.isFailed } &&
                            matchingDownloads.none { it.status != DlStatus.Done && !it.isFailed },
                    )
                    return
                }
                DownloadHandoff.HandoffSuppression.None -> { /* proceed */ }
            }
            // 2. The SW Prepared for THIS url (SW trigger fix 2026-12-03,
            //    R-1): take an already-prepared stream, else prepare
            //    FIRST when the tab's worker can serve the URL — the
            //    trigger that was dead (the flag could never be true on
            //    a first download, so no prepare ever ran and every
            //    worker-served download fetched over plain HTTP). A
            //    failed / timed-out prepare returns null and the
            //    hand-off falls back to HTTP, exactly as before.
            //    Gap 16 (2026-12-03): take-for-url — a Prepared for a
            //    different url stays pending for its own capture instead
            //    of being taken and dropped here.
            prepared = prepareSwForDownload(
                request.url,
                request.mimeType,
                request.contentLength.takeIf { it > 0 },
            )
            // 3. The ad-block check (§9.1) — background thread. SKIPPED
            //    for a pre-vetted SW Prepared (§9: a DownloadInfo already
            //    exists on the view — the SW bridge already fetched and
            //    verified it, so the check would only re-block a download
            //    the user explicitly prepared).
            val isBlockAd = adBlock.isBlockAd(referer ?: request.url)
            val decision = if (prepared != null) {
                NeoLog.i(LogTags.BROWSER, "Download hand-off: pre-vetted SW Prepared, check skipped")
                AdBlockDecision.Allowed
            } else try {
                withContext(Dispatchers.Default) {
                    adBlock.getDownloadResponse(
                        isBlockAd,
                        tabId,
                        referer ?: request.url,
                        request.url,
                    )
                }
            } catch (e: Exception) {
                prepared?.close()
                NeoLog.e(LogTags.BROWSER, "Download hand-off check failed: ${e.message}")
                state.toast("Could not check the download link")
                return
            }
            when (decision) {
                is AdBlockDecision.Blocked -> {
                    prepared?.close()
                    NeoLog.i(
                        LogTags.BROWSER,
                        "Download blocked (${decision.rule}): ${NeoLog.sanitizeUrl(request.url)}",
                    )
                    state.showBlockedDownload(request.url, decision.rule)
                    return
                }
                is AdBlockDecision.Redirect -> {
                    // The rule redirects the request to a stub resource —
                    // the download must not proceed to the original URL.
                    prepared?.close()
                    NeoLog.i(
                        LogTags.BROWSER,
                        "Download redirected (${decision.rule}): ${NeoLog.sanitizeUrl(request.url)}",
                    )
                    state.showBlockedDownload(request.url, decision.rule)
                    return
                }
                AdBlockDecision.Allowed -> { /* proceed */ }
            }
            // 3c. The blob metadata (§9.1, gap fix 2026-12-03, Gap 8):
            // a blob download evaluates the page's registry FIRST, so
            // the editor shows the registry's filename / MIME / size
            // (a real `File` keeps its name) instead of the listener's
            // guess. An unsafe extension (an installer, a script, a
            // package) is never offered — the hand-off toasts instead.
            // Non-blob downloads skip this (no registry read).
            val blobMetadata = if (request.isBlob) fetchBlobMetadata(tab, request.url) else null
            if (blobMetadata != null && !DownloadHandoff.isSafeBlobExtension(blobMetadata.extension)) {
                prepared?.close()
                NeoLog.i(LogTags.BROWSER, "Blob download refused (unsafe extension): ${NeoLog.sanitizeUrl(request.url)}")
                state.toast("This file type cannot be downloaded")
                return
            }
            // 4. The DownloadInfo.
            val info = buildDownloadInfo(request, tab, referer, prepared, blobMetadata)
            // 5. The skip-editor decision.
            val perSiteSkip = perSiteSkipEditor(referer)
            val skipDecision = DownloadHandoff.decideSkipEditor(
                isBlob = request.isBlob,
                isDataUri = DownloadHandoff.isDataUri(request.url),
                isServiceWorker = prepared != null,
                perSiteSkip = perSiteSkip,
                globalSkipEditor = state.skipDownloadEditorGlobal,
            )
            // B15 (CP-BRW-2): the file-URL tab — the hand-off came
            // from a tab whose URL IS the file URL (the bare R2 tab
            // in the build-15 log: tab 7 stayed open after the
            // 20:52:20 hand-off). It closes once the hand-off owns
            // the download, never before. Never a refresh tab (its
            // tab is the capture surface — refresh captures return
            // before this point anyway; the check is belt-and-braces)
            // and never when the hand-off carries an SW Prepared
            // (the tab's bridge serves the drain — closing the tab
            // would kill the stream; see RefreshSwDrain).
            val fileTab = tab?.takeIf {
                it.url == request.url &&
                    it.id.toString() !in refreshAttachments &&
                    prepared == null
            }
            when (skipDecision) {
                DownloadHandoff.SkipDecision.ShowEditor -> {
                    NeoLog.i(LogTags.BROWSER, "Download hand-off: editor for ${NeoLog.sanitizeUrl(request.url)}")
                    handedOff = true
                    fileTab?.let { pendingFileTabClose = PendingFileTabClose(it.id, request.url) }
                    openEditor(info)
                }
                DownloadHandoff.SkipDecision.DirectStart -> {
                    NeoLog.i(LogTags.BROWSER, "Download hand-off: direct start for ${NeoLog.sanitizeUrl(request.url)}")
                    handedOff = true
                    fileTab?.let { pendingFileTabClose = PendingFileTabClose(it.id, request.url) }
                    // The start gates may hold or drop the request
                    // (warn / storage hold it, roaming / cap drop
                    // it) — the tab closes only when the engine
                    // actually owns the download. The drop
                    // predicates are evaluated BEFORE the call, at
                    // the same instant the gates see them; a held or
                    // dropped start clears the pending record and
                    // the tab stays (a warn-held start keeps it
                    // until the user confirms — there is no host
                    // hook on the warn confirm, so that tab is a
                    // documented residual, see the proof note).
                    val wouldDropStart = shouldBlockRoamingStart(state.stopOnRoaming, state.isRoaming) ||
                        isDailyCapReached(state.dailyCapUsedBytes, state.dailyCapBytes)
                    state.directStartDownload(info)
                    val pending = pendingFileTabClose
                    pendingFileTabClose = null
                    if (pending != null && !wouldDropStart &&
                        state.pendingWarnCapture == null && state.pendingStorageCapture == null
                    ) {
                        closeTabById(pending.tabId.toString())
                    }
                }
            }
        } catch (e: CancellationException) {
            if (!handedOff) prepared?.close()
            throw e
        } catch (e: Exception) {
            if (!handedOff) prepared?.close()
            NeoLog.e(LogTags.BROWSER, "Download hand-off failed: ${e.message}")
            state.toast("Could not start download")
        }
    }

    /**
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): a refresh
     * drain that closes its referer tab when the stream ends. The
     * drain's chunks are pulled through the referer tab's page
     * (the worker's fetch + the page-side pull loop) — closing
     * the tab destroys the tab's bridge, which closes every
     * active Prepared. The §10 "tab closes" step therefore cannot
     * run at capture time for a worker-served refresh: the tab
     * must live exactly as long as the drain. The engine closes
     * the drain when its run ends (success, failure, cancel —
     * `runServiceWorker`'s finally, `cancel()` for a
     * never-started drain) and the editor closes it on dismiss,
     * so closing the tab here covers every terminal state. Both
     * halves are idempotent (a `Prepared` closes once; a gone
     * tab is a no-op lookup), so a double close is harmless. The
     * close is posted to [hostScope] (Main) — the engine calls
     * `close()` from a worker thread, and tab teardown touches
     * UI state.
     */
    private class RefreshSwDrain(
        private val delegate: com.dreamsofts.neodm.engine.SwPreparedDrain,
        private val tabId: String,
        private val closeTab: (String) -> Unit,
    ) : com.dreamsofts.neodm.engine.SwPreparedDrain {
        override val id: String get() = delegate.id
        override val expectedLength: Long get() = delegate.expectedLength
        override fun drain(
            out: OutputStream,
            isCancelled: () -> Boolean,
            onProgress: (Int) -> Unit,
        ): Long = delegate.drain(out, isCancelled, onProgress)

        override fun close() {
            try {
                delegate.close()
            } finally {
                closeTab(tabId)
            }
        }
    }

    /**
     * Spec 025 Batch G1 (§10): a capture from a referer tab opened
     * for a refresh. The ad-block check gates it first (a blocked
     * fresh link never becomes the row's URL — the session is
     * cancelled so the engine's wait ends with null and the row
     * stays FAILED LINK_EXPIRED). Allowed:
     * - AUTO: the capture feeds the engine (the coordinator emits
     *   it to the session's flow) and the tab closes — no editor,
     *   the engine validates + resumes.
     * - MANUAL: the editor opens pre-filled (old folder/filename,
     *   NEW url) and the tab closes — the confirm replaces the URL
     *   on the same row and resumes.
     *
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): the refresh
     * path prepares too — a leftover Prepared for this URL wins,
     * else the same [prepareSwForDownload] trigger prepares
     * against the refresh tab (installed + controlled +
     * same-origin, 8 s deadline, fail-fast, HTTP fallback on
     * failure/timeout — never blocks or drops the refresh). The
     * drain rides the capture: AUTO feeds it to the engine
     * (`CapturedDownload.swPrepared` → `RefreshedLink.swPrepared`
     * → `swDrains`), MANUAL carries it in the editor info
     * (`DownloadRefresh.buildRefreshInfo`). A Prepared that is
     * NOT carried — check error, blocked, or no session left to
     * consume the capture — is closed here, exactly once.
     */
    private suspend fun resolveRefreshCapture(
        request: BrowserDownloadRequest,
        tabId: String,
        session: BrowserRefreshCoordinator.RefreshSession,
        incomingPrepared: ServiceWorkerDownloadBridge.Prepared?,
    ) {
        val coordinator = refreshCoordinator ?: return
        // Phone-failure audit (2026-12-03, P0): same guard as
        // [resolveDownload] — a failure outside the ad-block
        // check used to strand the refresh session (the
        // engine's wait never ended) with no feedback.
        var prepared: ServiceWorkerDownloadBridge.Prepared? = null
        var handedOff = false
        try {
            // F-1: prepare for the REFRESHED url, on the refresh tab
            // (the tab that re-captured it — currentTab() is that tab:
            // the session was found by its id). A failed / timed-out
            // prepare returns null and the refresh falls back to HTTP.
            prepared = incomingPrepared ?: prepareSwForDownload(
                request.url,
                request.mimeType,
                request.contentLength.takeIf { it > 0 },
            )
            val referer = request.referer ?: currentTab()?.url
            val isBlockAd = adBlock.isBlockAd(referer ?: request.url)
            val decision = try {
                withContext(Dispatchers.Default) {
                    adBlock.getDownloadResponse(
                        isBlockAd,
                        tabId,
                        referer ?: request.url,
                        request.url,
                    )
                }
            } catch (e: Exception) {
                prepared?.close()
                coordinator.cancelSession(tabId)
                NeoLog.e(LogTags.BROWSER, "Refresh capture check failed: ${e.message}")
                state.toast("Could not check the refreshed link")
                closeTabById(tabId)
                return
            }
            if (decision != AdBlockDecision.Allowed) {
                prepared?.close()
                coordinator.cancelSession(tabId)
                val rule = (decision as? AdBlockDecision.Blocked)?.rule
                    ?: (decision as? AdBlockDecision.Redirect)?.rule
                    ?: ""
                NeoLog.i(LogTags.BROWSER, "Refreshed link blocked ($rule): ${NeoLog.sanitizeUrl(request.url)}")
                state.showBlockedDownload(request.url, rule)
                closeTabById(tabId)
                return
            }
            val captured = com.dreamsofts.neodm.browser.CapturedDownload(
                url = request.url,
                userAgent = request.userAgent,
                // Gap 17 (2026-12-03): the listener's Content-Disposition
                // travels with the capture — the refresh validation
                // derives the fresh file's name from it.
                contentDisposition = request.contentDisposition,
                mimeType = request.mimeType,
                contentLength = request.contentLength.takeIf { it >= 0 },
                // F-1 (2026-12-03): the drain rides the capture — AUTO
                // feeds it to the engine, MANUAL carries it in the
                // editor info. Null = a plain HTTP refresh. The drain
                // is a [RefreshSwDrain]: the tab that serves it stays
                // open until the drain ends (closing it now would
                // destroy the tab's bridge and kill the stream).
                swPrepared = prepared?.let {
                    RefreshSwDrain(PreparedSwDrain(it), tabId) { id ->
                        hostScope.launch { closeTabById(id) }
                    }
                },
            )
            val consumed = coordinator.onCapture(tabId, captured)
            // F-1: the Prepared is owned by whoever consumed the
            // capture now (the engine, or the editor via
            // buildRefreshInfo) — it must NOT be closed here. Only a
            // capture NO session consumed still owns it here: close it
            // so the page-side stream never leaks.
            if (consumed == null) {
                prepared?.close()
                return
            }
            handedOff = true
            if (consumed.auto) {
                NeoLog.i(LogTags.BROWSER, "Refresh capture fed the engine: ${NeoLog.sanitizeUrl(request.url)}")
                // F-1: a worker-served capture keeps its tab until the
                // drain ends (the RefreshSwDrain closes it); a plain
                // capture closes the tab now, as before.
                if (prepared == null) closeTabById(tabId)
                return
            }
            // Manual: the editor pre-filled (old folder/filename, NEW
            // url) — built from the session's attachment (the old row's
            // info, stored at open time; the host has no row read).
            val refreshInfo = DownloadRefresh.buildRefreshInfo(
                info = consumed.info,
                captured = captured,
            )
            NeoLog.i(LogTags.BROWSER, "Refresh capture: editor for ${NeoLog.sanitizeUrl(request.url)}")
            openEditor(refreshInfo)
            // F-1: same as AUTO — the editor holds the drain, and the
            // RefreshSwDrain closes the tab when the drain ends
            // (confirm → the engine closes it, dismiss → the editor
            // closes it). A plain capture closes the tab now.
            if (prepared == null) closeTabById(tabId)
        } catch (e: CancellationException) {
            if (!handedOff) {
                prepared?.close()
                coordinator.cancelSession(tabId)
                closeTabById(tabId)
            }
            throw e
        } catch (e: Exception) {
            if (!handedOff) {
                prepared?.close()
                coordinator.cancelSession(tabId)
                closeTabById(tabId)
            }
            NeoLog.e(LogTags.BROWSER, "Refresh capture failed: ${e.message}")
            state.toast("Could not refresh the download")
        }
    }

    /** Builds the hand-off's `DownloadInfo` from the request + the tab's session. */
    private fun buildDownloadInfo(
        request: BrowserDownloadRequest,
        tab: WebPageTab?,
        referer: String?,
        prepared: ServiceWorkerDownloadBridge.Prepared?,
        /**
         * The blob registry's metadata for this URL (gap fix
         * 2026-12-03, Gap 8): its filename / MIME / size win over
         * the listener's guess. Null = no registry entry (or not a
         * blob download) — the listener's values stand.
         */
        blobMetadata: DownloadHandoff.BlobMetadata? = null,
    ): BrowserDownloadInfo {
        val context = tab?.requestContext
        val headers = context?.headersFor(request.url).orEmpty()
        val contextReferer = context?.refererFor(request.url)?.referer
        return DownloadInfoBuilder()
            .setUri(request.url)
            .setFileName(DownloadHandoff.resolveBlobFileName(blobMetadata, request.filename))
            .setContentType(DownloadHandoff.resolveBlobMimeType(blobMetadata, request.mimeType))
            .setLength(DownloadHandoff.resolveBlobContentLength(blobMetadata, request.contentLength))
            .setUserAgent(request.userAgent)
            .setReferer(contextReferer ?: referer)
            .setRefererOriginal(referer)
            .setAdditionalHeaders(headers)
            .setCookies(request.cookies)
            // Gap 17 (2026-12-03): the listener's Content-Disposition
            // travels with the info — the editor carries it into the
            // enqueue (the engine's filename fallback).
            .setContentDisposition(request.contentDisposition)
            .setBlob(request.isBlob)
            .setMagnet(DownloadHandoff.isMagnetUri(request.url))
            .setOverlay(false)
            .setServiceWorker(prepared != null)
            .setType(DownloadHandoff.deriveLinkType(request.url, request.mimeType))
            .setPreparedId(prepared?.id)
            // Gap 1 (2026-12-03): the Prepared itself, not just its
            // id — the editor / direct start passes this drain into
            // the EnqueueRequest, so the engine drains the worker's
            // stream instead of fetching the URL over plain HTTP.
            .setSwPrepared(prepared?.let { PreparedSwDrain(it) })
            .build()
    }

    /**
     * Spec 025 §9.1 (gap fix 2026-12-03, Gap 8): reads a blob's
     * metadata from the page's registry (`window.__ndm_blobs`) —
     * the `evaluateBlobMetadata` step the hand-off never ran. The
     * reader seam (tests) wins; otherwise the registry script is
     * evaluated on the tab's WebView with a 3 s budget. Any
     * failure — no WebView, no registry, a timeout, a bad result —
     * reads as "no metadata" (the hand-off proceeds with the
     * listener's filename / MIME / length); only an UNSAFE
     * extension (see the caller) aborts the download. Runs on the
     * UI thread (hostScope is Main) — `evaluateJavascript`
     * requires it.
     */
    private suspend fun fetchBlobMetadata(
        tab: WebPageTab?,
        url: String,
    ): DownloadHandoff.BlobMetadata? {
        blobMetadataReader?.let { reader ->
            return runCatching { reader(tab, url) }.getOrNull()
        }
        val webView = tab?.webView ?: return null
        val script = DownloadHandoff.buildBlobMetadataScript(url)
        val raw = withTimeoutOrNull(BLOB_METADATA_TIMEOUT_MS) {
            // F-TABS-CRASH cross-lane unblock (2026-12-03): the
            // type argument is required — without it the compiler
            // infers the coroutine's result as Nothing? (the only
            // constraints are the `resume(String?)` inside the JS
            // callback and the outer `parseBlobMetadataResult`
            // use) and the build fails. Behaviour-neutral: the
            // resumed value is the unwrapped JS string (or null).
            suspendCancellableCoroutine<String?> { cont ->
                webView.evaluateJavascript(script) { value ->
                    if (cont.isActive) cont.resume(DownloadHandoff.unwrapJsStringResult(value))
                }
            }
        } ?: return null
        return runCatching { DownloadHandoff.parseBlobMetadataResult(raw) }.getOrNull()
    }

    /**
     * The per-site skip-editor flag (Room `skipDownloadEditor`).
     * True → skip the editor; false → UNSET (no site has ever set
     * an explicit "show" in the UI, so "false" today means "never
     * set" — Batch J's tri-state per-site model supplies the
     * explicit false then). Null when there is no stored setting
     * for the host.
     */
    private fun perSiteSkipEditor(referer: String?): Boolean? {
        val host = referer?.let { hostOf(it) } ?: return null
        val settings = domainSettings.siteSettings(host)
        return if (settings.skipDownloadEditor) true else null
    }

    /**
     * Spec 025 Batch G1 (§9): opens a tab at the referer URL with a
     * refresh DownloadInfo attached, at position 0 (the §10 launch
     * intent — the referer tab opens at the START of the tab list).
     * Returns the engine tab id (null when the tab could not open).
     * The attachment lives in [refreshAttachments] until the
     * capture arrives (or the tab closes).
     *
     * CI-fix-30 (F11, E2E run 4): SUSPEND + Main-thread. The engine
     * calls this from its refresh await, which runs on an engine
     * worker thread (no Looper) — and `tabsManager.newTab` constructs
     * a WebView, which Android requires on the UI thread ("Call all
     * WebView constructors ... on the app's UI thread", developer
     * .android.com/develop/ui/views/layout/webapps/webview). Run 4
     * proved the failure: `WebView cannot be initialized on a thread
     * that has no Looper` → the non-cancelable "Couldn't open tab"
     * dialog on flows 03/08/09. 1DM does the same open on its UI
     * thread (FEATURE_MAP §10: `TabsManager.newTab(activity, 0,
     * ...)` from `BrowserActivity`). The failure is also logged to
     * logcat now — run 4's silent catch left no call-site evidence
     * in the artifact.
     */
    suspend fun openRefreshTab(refererUrl: String, info: BrowserDownloadInfo): String? {
        val tab = try {
            withContext(Dispatchers.Main.immediate) {
                val created = tabsManager.newTab(UrlInitializer(refererUrl), NewTabPosition.START_OF_TAB_LIST)
                // CI-fix-31 (F12-P0): the refresh tab MUST become the
                // current tab — the hand-off resolves the refresh
                // session by currentTab()'s id, and a background tab
                // never becomes current on its own. Run 5 proved the
                // miss: the transfer 403 opened the refresh tab in the
                // background, the file URL re-fired DownloadListener,
                // sessionForTab(old tab) was null, and the capture was
                // treated as a brand-new download — the editor
                // re-opened over the failed one. The switch is the
                // same host pattern openTab uses (newTab + tabChanged,
                // which foregrounds the tab's WebView and notifies the
                // host); the referer page is the §10 flow's visible
                // surface — the user taps the fresh link there.
                tabsManager.tabChanged(tabsManager.indexOfTab(created), false, false)
                created
            }
        } catch (e: Throwable) {
            NeoLog.e(LogTags.BROWSER, "Refresh tab creation failed: ${e.message} (${e.javaClass.simpleName})")
            state.showTabCreateFailed(formatTabCreateFailureDetail(e))
            return null
        }
        refreshAttachments[tab.id.toString()] = info
        return tab.id.toString()
    }

    /** The refresh attachments (engine tab id → the DownloadInfo attached to the referer tab). */
    private val refreshAttachments = mutableMapOf<String, BrowserDownloadInfo>()

    /** Closes the engine tab (the refresh tab closes after its capture). */
    private fun closeTabById(tabId: String) {
        val tab = tabsManager.allTabs.firstOrNull { it.id.toString() == tabId } ?: return
        val position = tabsManager.indexOfTab(tab)
        if (position >= 0) deleteTabAt(position)
    }

    /**
     * Build-13 phone verdict (2026-12-11): closes a refresh tab whose
     * session ended without a capture (timeout / cancel), called by the
     * coordinator from the engine's worker thread. Posted to the host
     * scope (Main) like the hand-off's close; a tab that is already
     * gone is a no-op.
     */
    fun closeRefreshTab(tabId: String) {
        hostScope.launch { closeTabById(tabId) }
    }

    /**
     * Spec 025 Batch G1 (§9, overlay-player form): the overlay
     * player's download — the video link the player is showing, with
     * the referer + headers from the tab's request context. The
     * hand-off is the same as a normal capture (ad-block check →
     * skip decision → editor / direct start); the overlay flag marks
     * the source so the editor can say where the link came from.
     */
    fun onOverlayVideoPlayerDownload(
        url: String,
        userAgent: String?,
        mimeType: String?,
        filename: String?,
    ) {
        val tab = currentTab()
        val referer = tab?.url
        val info = DownloadInfoBuilder()
            .setUri(url)
            .setFileName(filename)
            .setContentType(mimeType)
            .setLength(-1L)
            .setUserAgent(userAgent ?: tab?.userAgent)
            .setReferer(referer)
            .setRefererOriginal(referer)
            .setAdditionalHeaders(tab?.requestContext?.headersFor(url).orEmpty())
            .setCookies(null)
            .setOverlay(true)
            .setType(DownloadHandoff.deriveLinkType(url, mimeType))
            .build()
        hostScope.launch {
            // Phone-failure audit (2026-12-03, P0): same guard as
            // [resolveDownload] — the editor open below used to run
            // unguarded, so a failure there vanished silently.
            try {
                val isBlockAd = adBlock.isBlockAd(referer ?: url)
                val decision = try {
                    withContext(Dispatchers.Default) {
                        adBlock.getDownloadResponse(isBlockAd, tab?.id?.toString().orEmpty(), referer ?: url, url)
                    }
                } catch (e: Exception) {
                    NeoLog.e(LogTags.BROWSER, "Overlay download check failed: ${e.message}")
                    state.toast("Could not check the download link")
                    return@launch
                }
                if (decision != AdBlockDecision.Allowed) {
                    val rule = (decision as? AdBlockDecision.Blocked)?.rule
                        ?: (decision as? AdBlockDecision.Redirect)?.rule ?: ""
                    state.showBlockedDownload(url, rule)
                    return@launch
                }
                openEditor(info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NeoLog.e(LogTags.BROWSER, "Overlay download failed: ${e.message}")
                state.toast("Could not start download")
            }
        }
    }

    /**
     * Spec 025 Batch G1 (§9, magnet form): a `magnet:` URI — it
     * funnels into the full editor form, which shows the honest
     * "torrents not available yet" (torrent is deferred, plan only
     * — no silent nothing, no fake enqueue).
     */
    fun onMagnetDownloadStart(url: String) {
        val info = DownloadInfoBuilder()
            .setUri(url)
            .setFileName(DownloadHandoff.magnetDisplayName(url))
            .setContentType(null)
            .setLength(-1L)
            .setUserAgent(currentTab()?.userAgent)
            .setReferer(currentTab()?.url)
            .setMagnet(true)
            .setType("magnet")
            .build()
        hostScope.launch { openEditor(info) }
    }

    override fun onBlobDownloadSaved(filename: String, uri: Uri) {
        state.blobDownloadProgress = null
        currentBlobFilename = null
        state.toast("Saved $filename")
    }

    override fun showBlobDownloadConfirm(
        filename: String,
        fileType: String,
        size: String,
        onConfirm: (confirmed: Boolean) -> Unit,
    ) {
        currentBlobFilename = filename
        pendingBlobConfirm = onConfirm
        state.showBlobDownloadConfirm(filename, fileType, size)
    }


    // ---- BrowserHostBridge ----

    override fun openTab(url: String?, incognito: Boolean): BrowserTab {
        if (incognito && !incognitoManager.isIncognitoAvailable()) {
            state.toast(incognitoManager.unsupportedReason())
            return BrowserTab(nextLocalId++, "New tab")
        }
        nextTabIncognito = incognito
        val initializer = when {
            url.isNullOrBlank() -> if (incognito) IncognitoPageInitializer() else HomePageInitializer()
            else -> UrlInitializer(url)
        }
        // Spec 025 H (§12): a link opened in a new tab goes right
        // after the current tab (1DM + Chrome); only the "+" blank
        // tab goes to the end. (A target=_blank goes after its
        // parent via onCreateWindow, unchanged.)
        val position = if (url.isNullOrBlank()) NewTabPosition.END_OF_TAB_LIST else NewTabPosition.AFTER_CURRENT_TAB
        val tab = try {
            tabsManager.newTab(initializer, position)
        } catch (e: Throwable) {
            // Tab construction failed (a broken system WebView throws
            // from the WebView constructor) — the non-cancelable
            // error dialog; its dismiss closes the browser when zero
            // tabs remain. The placeholder mirrors the
            // incognito-unavailable path above.
            NeoLog.e(LogTags.BROWSER, "Tab creation failed: ${e.message} (${e.javaClass.simpleName})")
            state.showTabCreateFailed(formatTabCreateFailureDetail(e))
            return BrowserTab(nextLocalId++, "New tab")
        }
        nextTabIncognito = false
        // Bug A-1 (phone verdict #3, 2026-12-04): this post-creation
        // switch sat outside the try block above — a throw in the
        // switch (host.setTabView / syncTabsToState) escaped and
        // killed the process after the tab was created. Guard it:
        // the tab stays listed and the user can switch to it from
        // the tab switcher.
        try {
            tabsManager.tabChanged(tabsManager.indexOfTab(tab), false, false)
        } catch (e: Throwable) {
            NeoLog.e(LogTags.BROWSER, "openTab: tab switch failed after creation: ${e.message} (${e.javaClass.simpleName})")
            state.toast("Couldn't switch to the new tab")
        }
        syncTabsToState()
        syncRecentlyClosed()
        state.pageUrl = mappedPageUrl(url)
        state.desktopSite = false
        return toUiTab(tab)
    }

    override fun openTabInBackground(url: String, incognito: Boolean): BrowserTab {
        if (incognito && !incognitoManager.isIncognitoAvailable()) {
            state.toast(incognitoManager.unsupportedReason())
            return BrowserTab(nextLocalId++, "New tab")
        }
        nextTabIncognito = incognito
        val initializer = UrlInitializer(url)
        // A link opened in a new tab goes right after the current
        // tab (1DM + Chrome, spec 025 H §12) — but unlike openTab,
        // the tab is NOT switched to: no tabChanged, no pageUrl
        // change, so the current page stays put.
        val tab = try {
            tabsManager.newTab(initializer, NewTabPosition.AFTER_CURRENT_TAB)
        } catch (e: Throwable) {
            NeoLog.e(LogTags.BROWSER, "Background tab creation failed: ${e.message} (${e.javaClass.simpleName})")
            state.showTabCreateFailed(formatTabCreateFailureDetail(e))
            return BrowserTab(nextLocalId++, "New tab")
        }
        nextTabIncognito = false
        syncTabsToState()
        syncRecentlyClosed()
        return toUiTab(tab)
    }

    override fun shareUrl(url: String, title: String?) {
        val clean = url.trim()
        if (clean.isBlank()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, clean)
            title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        appContext.startActivity(
            Intent.createChooser(intent, "Share link")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun copyLink(url: String) {
        val clean = url.trim()
        if (clean.isBlank()) return
        com.dreamsofts.neodm.quickaccess.ClipboardWriter.copy(appContext, clean)
        state.toast("Link copied")
    }

    override fun closeEngineTab(engineTabId: String): Boolean {
        val id = engineTabId.toIntOrNull() ?: return false
        val position = tabsManager.allTabs.indexOfFirst { it.id == id }
        if (position < 0) return false
        deleteTabAt(position)
        syncTabsToState()
        syncRecentlyClosed()
        return true
    }

    override fun switchEngineTab(engineTabId: String): Boolean {
        val id = engineTabId.toIntOrNull() ?: return false
        val position = tabsManager.allTabs.indexOfFirst { it.id == id }
        if (position < 0) return false
        // Build-13 phone log (2026-12-11): tapping the already-current
        // tab in the switcher emitted `tab-changed` twice for the same
        // tab (and a duplicate VS line) — `tabChanged` flips
        // `isForeground` false→true on the SAME tab, and the setter
        // fires `onTabChanged` on every set. A re-select switches to
        // nothing, so skip it. The frozen carve-out preserves crash
        // recovery: `webViewOrRestore` relies on a same-value
        // `isForeground = true` set to thaw a frozen tab and rebuild
        // its WebView, so a frozen tab must still go through
        // `tabChanged` (a setter guard would break that). The
        // crash-recovery path calls `tabsManager.tabChanged` directly,
        // never this function — it is unaffected, and a new tab's
        // post-creation switch is never a re-select.
        val tab = tabsManager.allTabs[position]
        if (shouldSkipTabSwitch(tabsManager.currentTab == tab, tab.isFrozen)) {
            syncTabsToState()
            return true
        }
        // tabChanged sets isForeground=true, which creates the
        // WebView for a frozen tab from its saved state.
        tabsManager.tabChanged(position, false, false)
        syncTabsToState()
        return true
    }

    override fun openOrLoadUrl(url: String) {
        val current = currentTab()
        // Phone verdict #3 §D: see onTabChanged above. "new" when
        // there is no current tab yet (the openTab branch below).
        NeoLog.i(
            LogTags.BROWSER,
            "load-started tab=${current?.id?.toString() ?: "new"} url=${NeoLog.hostOf(url)}",
        )
        if (current == null) {
            openTab(url, incognito = false)
        } else {
            current.loadUrl(url)
            state.pageUrl = url
            syncTabsToState()
        }
    }

    override fun groupCurrentTab(): String? {
        val id = currentTabId ?: return null
        tabGroups[id] = UUID.randomUUID().toString()
        syncTabsToState()
        return id.toString()
    }

    override fun setTabGroup(engineTabId: String, groupId: String?): Boolean {
        val id = engineTabId.toIntOrNull() ?: return false
        if (tabById(id) == null) return false
        if (groupId == null) tabGroups.remove(id) else tabGroups[id] = groupId
        syncTabsToState()
        return true
    }

    override fun findInPage(query: String) {
        currentTab()?.find(query)
    }

    override fun findNext() {
        currentTab()?.findNext()
    }

    override fun findPrevious() {
        currentTab()?.findPrevious()
    }

    override fun clearFind() {
        currentTab()?.clearFind()
    }

    override fun isIncognitoAvailable(): Boolean = incognitoManager.isIncognitoAvailable()

    override fun incognitoUnsupportedReason(): String = incognitoManager.unsupportedReason()

    override fun clearBrowsingData(history: Boolean, cookies: Boolean, cache: Boolean): Boolean {
        // Spec 021 A-06: per-category clear (the dialog's checkboxes).
        // Cookies + site data and cache are all-or-nothing — Android
        // WebView has no time-filtered clear for them, so the dialog
        // says so and the range applies to history only.
        if (cookies) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            incognitoManager.profileCookieManager()?.removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
            incognitoManager.profileWebStorage()?.deleteAllData()
            WebView.clearClientCertPreferences(null)
        }
        for (tab in tabsManager.allTabs) {
            tab.webView?.let { view ->
                if (cache) {
                    view.clearCache(true)
                    view.clearFormData()
                }
                if (history) view.clearHistory()
            }
        }
        return history || cookies || cache
    }

    override fun goBackCurrent(): Boolean {
        val tab = currentTab() ?: return false
        val ok = tab.canGoBack()
        if (ok) tab.goBack()
        return ok
    }

    override fun goForwardCurrent(): Boolean {
        val tab = currentTab() ?: return false
        val ok = tab.canGoForward()
        if (ok) tab.goForward()
        return ok
    }

    /**
     * Spec 025 UX-11: applies the navigation-gesture override to the
     * current tab's WebView — the exclusion rects (so the system back
     * gesture does not fire inside the override strips) + the swipe
     * detector (a top-to-bottom swipe from the left edge goes back,
     * from the right edge goes forward). The listener never consumes
     * the touch, so scrolling and taps are unaffected. Called when
     * the override settings change and when a WebView is registered.
     */
    fun applyGestureOverride() {
        val view = currentTab()?.webView ?: return
        val density = appContext.resources.displayMetrics.density
        val config = GestureOverrideConfig(
            leftEnabled = state.gestureLeftTopToBottom,
            leftHeightDp = state.gestureLeftHeightDp,
            rightEnabled = state.gestureRightTopToBottom,
            rightHeightDp = state.gestureRightHeightDp,
        )
        val detector = GestureOverrideDetector(config, density)
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> detector.onDown(event.x, event.y, view.width.toFloat())
                MotionEvent.ACTION_MOVE -> detector.onMove(event.x, event.y)
                MotionEvent.ACTION_UP -> {
                    when (detector.onUp(event.x, event.y)) {
                        GestureAction.BACK -> goBackCurrent()
                        GestureAction.FORWARD -> goForwardCurrent()
                        GestureAction.NONE -> Unit
                    }
                }
                MotionEvent.ACTION_CANCEL -> detector.onCancel()
            }
            false
        }
        applyGestureExclusionRects(view, config, density)
    }

    /**
     * Spec 025 UX-11: the override strips as system-gesture
     * exclusion rects (top-anchored, 24 dp wide per edge). A view
     * that is not laid out yet (width 0) retries after layout, so
     * the right edge's rect is never computed from a zero width.
     */
    private fun applyGestureExclusionRects(
        view: View,
        config: GestureOverrideConfig,
        density: Float,
    ) {
        if (view.width == 0) {
            view.post { applyGestureExclusionRects(view, config, density) }
            return
        }
        val edgePx = (GestureOverrideDetector.EDGE_WIDTH_DP * density).roundToInt()
        view.systemGestureExclusionRects = listOfNotNull(
            if (config.leftEnabled && config.leftHeightDp > 0) {
                Rect(0, 0, edgePx, (config.leftHeightDp * density).roundToInt())
            } else {
                null
            },
            if (config.rightEnabled && config.rightHeightDp > 0) {
                Rect(
                    view.width - edgePx,
                    0,
                    view.width,
                    (config.rightHeightDp * density).roundToInt(),
                )
            } else {
                null
            },
        )
    }

    override fun reloadCurrent() {
        val tab = currentTab() ?: return
        if (tab.isFrozen) {
            // Spec 023 (B-04): the tab's WebView is gone (renderer
            // crash, or a frozen restored tab) — reload() on it is a
            // no-op, because WebPageTab.reload only acts on a live
            // WebView. Re-selecting the tab rebuilds its WebView
            // from the frozen initializer (the page restores via
            // WebView.restoreState). This is what the crash card's
            // Reload runs through.
            //
            // Spec 025 H (§13): this reload IS the crash retry — the
            // tab is excluded from the next session save (a kill
            // during the retried load must not restore the
            // crash-loop URL), and the card's one-card guard lifts
            // (the reload dismissed the card; a later crash may show
            // it again). The exclusion is saved NOW (1DM's `delete
            // from browser_tab_urls where tab_id = ?` on retry):
            // the next save is deduped on the tab snapshot, which
            // does not carry the flag, so waiting for it would leave
            // the tab in the session file until some other tab
            // change happens to force a save.
            tab.excludeFromSession = true
            tabsManager.saveState()
            crashCardShowing.set(false)
            val position = tabsManager.indexOfTab(tab)
            if (position >= 0) tabsManager.tabChanged(position, false, false)
            return
        }
        if (state.tabCrashed != null) {
            // Spec 025 Batch A (§1): the crash card is showing for
            // a LIVE WebView — the 1DM re-init (`reinitWebViewOnCrash`):
            // re-run the settings init for the URL and reload it.
            // The frozen-tab path above (re-select → thaw) is the
            // common recovery; this is the defensive live-WebView
            // case (a renderer that died without refreezing).
            tab.excludeFromSession = true
            tabsManager.saveState()
            crashCardShowing.set(false)
            tab.reinitWebViewOnCrash(tab.url)
            clearCrashCard()
            return
        }
        tab.reload(false)
    }

    override fun setDesktopSite(enabled: Boolean) {
        val tab = currentTab() ?: return
        tab.desktopMode = enabled
        state.desktopSite = enabled
        // Spec 021 A-04: the UA swap alone changes nothing on screen
        // — the server already served mobile HTML. Chrome reloads the
        // page with the desktop UA, so we reload too.
        tab.reload()
    }

    override fun recentlyClosedTabs(): List<BrowserTab> =
        recentlyClosed.map { entry ->
            BrowserTab(
                id = nextLocalId++,
                title = entry.title.takeIf { it.isNotBlank() }
                    ?: hostOf(entry.url)?.let { it } ?: "New tab",
                engineTabId = entry.tabId.toString(),
                url = entry.url.takeIf { it.isNotBlank() },
                isIncognito = false,
                suspended = false,
            )
        }

    override fun restoreClosedTab(engineTabId: String?): BrowserTab? {
        val entry = if (engineTabId == null) recentlyClosed.firstOrNull()
            else recentlyClosed.firstOrNull { it.tabId.toString() == engineTabId }
        if (entry == null) return null
        // Audit A6: the restore had no failure path — a throwing
        // WebView constructor propagated uncaught. The entry is
        // removed only after the tab is created, so a failed
        // restore keeps it for a retry instead of losing it.
        val tab = try {
            if (entry.bundle.isEmpty) {
                tabsManager.newTab(UrlInitializer(entry.url), show = true)
            } else {
                val model = TabModelFromBundle(
                    entry.bundle,
                    faviconModel.createDefaultBitmapForTitle(entry.title),
                )
                tabsManager.newTab(FreezableBundleInitializer(model), show = true)
            }
        } catch (ex: Throwable) {
            NeoLog.e(LogTags.BROWSER, "Closed-tab restore failed: ${ex.message} (${ex.javaClass.simpleName})")
            state.showTabCreateFailed(formatTabCreateFailureDetail(ex))
            return null
        }
        recentlyClosed.remove(entry)
        syncTabsToState()
        syncRecentlyClosed()
        return toUiTab(tab)
    }

    override fun closeAllTabs() {
        // Delete from the end so positions stay valid; each delete is
        // captured into Recently closed. The last delete fires
        // showNoTabs, which opens a fresh home tab.
        for (position in tabsManager.size() - 1 downTo 0) {
            deleteTabAt(position)
        }
        syncTabsToState()
        syncRecentlyClosed()
    }

    override fun closeAllIncognitoTabs() {
        // Same shape as closeAllTabs, but only incognito tabs go.
        // They are never recorded in Recently closed (deleteTabAt).
        for (position in tabsManager.size() - 1 downTo 0) {
            if (tabsManager.getTabAtPosition(position)?.isIncognito == true) {
                deleteTabAt(position)
            }
        }
        syncTabsToState()
        syncRecentlyClosed()
    }

    override fun duplicateTab(engineTabId: String): BrowserTab? {
        val id = engineTabId.toIntOrNull() ?: return null
        val tab = tabById(id) ?: return null
        val url = tab.url
        if (url.isBlank() || url.isHomeUri() || url.isIncognitoUri()) return null
        // The core has no duplicate API — the copy loads the same URL
        // fresh (so its URL/title are right immediately), then the
        // source tab's back/forward history is copied into it
        // (spec 021 B-12, Chrome's duplicate): saveState captures the
        // source's list, restoreState restores it into the copy and
        // re-navigates to the same current entry. Group + profile
        // carry over. A failed copy never breaks the duplicate — the
        // copy still opens with its (correct) current page.
        nextTabIncognito = tab.isIncognito
        // Audit A6: the duplicate had no failure path — a throwing
        // WebView constructor propagated uncaught. The dialog is
        // the 1DM failure surface (with the exception detail, A7).
        val copy = try {
            tabsManager.newTab(UrlInitializer(url), NewTabPosition.AFTER_CURRENT_TAB)
        } catch (ex: Throwable) {
            nextTabIncognito = false
            NeoLog.e(LogTags.BROWSER, "Tab duplicate failed: ${ex.message} (${ex.javaClass.simpleName})")
            state.showTabCreateFailed(formatTabCreateFailureDetail(ex))
            return null
        }
        nextTabIncognito = false
        runCatching {
            val bundle = Bundle()
            tab.webView?.saveState(bundle)
            copy.webView?.restoreState(bundle)
        }
        tabGroups[copy.id] = tabGroups[tab.id]
        tabsManager.tabChanged(tabsManager.indexOfTab(copy), false, false)
        syncTabsToState()
        return toUiTab(copy)
    }

    // ---- Page actions (spec 015, §4) ----

    override fun shareCurrentPage() {
        val url = state.pageUrl?.trim().orEmpty()
        if (url.isBlank()) return
        val title = currentTab()?.title
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        appContext.startActivity(
            Intent.createChooser(intent, "Share link")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun copyCurrentLink() {
        val url = state.pageUrl?.trim().orEmpty()
        if (url.isBlank()) return
        com.dreamsofts.neodm.quickaccess.ClipboardWriter.copy(appContext, url)
        state.toast("Link copied")
    }

    override fun openInExternalBrowser() {
        val url = state.pageUrl?.trim().orEmpty()
        if (url.isBlank()) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
            .onFailure { state.toast("No browser can open this link") }
    }

    override fun addToHomeScreen(name: String) {
        val url = state.pageUrl?.trim().orEmpty()
        if (url.isBlank()) return
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(appContext)) {
            state.toast("Your launcher does not support home screen shortcuts")
            return
        }
        val tab = currentTab()
        val title = name.trim().takeIf { it.isNotBlank() }
            ?: tab?.title?.takeIf { it.isNotBlank() && it != "New tab" }
            ?: hostOf(url) ?: url
        val intent = Intent(appContext, Class.forName("com.dreamsofts.neodm.MainActivity"))
            .setAction(ACTION_OPEN_BROWSER_URL)
            .putExtra(EXTRA_BROWSER_URL, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        // Spec 021 (B-08): the shortcut wears the tab's favicon when
        // the page sent one; the launcher icon is only the fallback.
        val icon = if (tab != null && tab.hasFavicon) {
            IconCompat.createWithBitmap(tab.favicon)
        } else {
            IconCompat.createWithResource(appContext, R.mipmap.ic_launcher)
        }
        val info = ShortcutInfoCompat.Builder(appContext, "browser-$url")
            .setShortLabel(title.take(25))
            .setIcon(icon)
            .setIntent(intent)
            .build()
        val pinned = ShortcutManagerCompat.requestPinShortcut(appContext, info, null)
        if (pinned) state.toast("Add the shortcut from the home screen prompt")
        else state.toast("Could not add the shortcut")
    }

    override fun printCurrentPage() {
        val tab = currentTab() ?: return
        val view = tab.webView ?: return
        val title = tab.title.takeIf { it.isNotBlank() } ?: "NeoDM page"
        val adapter = view.createPrintDocumentAdapter(title)
        val printManager = appContext.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager == null) {
            state.toast("Printing is not available")
            return
        }
        runCatching { printManager.print(title, adapter, null) }
            .onFailure { state.toast("Printing is not available") }
    }

    override fun backForwardEntries(): Pair<List<NavHistoryEntry>, Int> {
        // Sim run 5 S09: resolve history from the current tab's
        // WebView, not the hosted view. Dropping to the NTP releases
        // the AndroidView hosting (unregisterView nulls currentView)
        // while the tab keeps its WebView — so the old currentView
        // read returned empty/-1 exactly when the NTP is showing,
        // and goForward()'s NTP-restore branch never fired (menu
        // Forward skipped example.com for wikipedia.org). The tab is
        // still current on the NTP (TabsManager nulls currentTab
        // only when the tab closes) and its view survives the drop
        // (unregisterView destroys only a view no tab owns). The
        // currentView fallback covers a tab with no live WebView
        // (frozen / thaw failure / renderer death — the tab nulls
        // its view on all of those). Same tab-first source
        // goForwardCurrent() and goBackCurrent() already use.
        val view = currentTab()?.webView ?: currentView ?: return emptyList<NavHistoryEntry>() to -1
        val list = view.copyBackForwardList() ?: return emptyList<NavHistoryEntry>() to -1
        val entries = (0 until list.size).map { i ->
            val item = list.getItemAtIndex(i)
            NavHistoryEntry(item.url ?: "", item.title ?: "")
        }
        return entries to list.currentIndex
    }

    override fun setPageDarkMode(dark: Boolean) {
        currentTab()?.darkMode = dark
    }

    // ---- Page-request answers ----

    override fun answerPermissionRequest(allow: Boolean, remember: Boolean) {
        // P-3: the head is the request being answered; completing it
        // first means the next queued prompt shows even if a branch
        // below returns early. (A Geolocation head here is a state
        // bug — NeoState routes by the shown dialog's kind — so it
        // is left queued, never eaten.)
        val head = pendingPermissions.head() as? PendingPermissionRequest.WebRtc ?: return
        pendingPermissions.completeHead()
        showNextPendingPermission()
        val decision = head.onDecision
        val origin = head.origin
        val permissions = head.permissions
        if (!allow) {
            // Spec 022 (E-4): a remembered denial IS persisted (DENY)
            // — the site must not re-prompt on every visit, and the
            // stored-DENY auto-deny in onWebRtcPermissionRequest can
            // then fire. An unremembered denial is recorded as a
            // session DENY instead (spec 025 H §15 — the transient
            // map): the site does not re-prompt this session, and
            // asks again next session.
            persistWebRtcGrant(origin, permissions, remember, allow = false)
            if (!remember) recordSessionGrant(origin, permissions, allow = false)
            decision(false)
            return
        }
        // The page is granted only when BOTH the site choice AND the
        // Android runtime permission allow it (Chrome's behaviour).
        val androidPermissions = permissions.orEmpty().mapNotNull { permission ->
            when (permission) {
                SitePermission.CAMERA -> Manifest.permission.CAMERA
                SitePermission.MICROPHONE -> Manifest.permission.RECORD_AUDIO
                SitePermission.LOCATION -> Manifest.permission.ACCESS_FINE_LOCATION
                SitePermission.NOTIFICATIONS -> null
            }
        }.distinct().toTypedArray()
        if (androidPermissions.isEmpty()) {
            persistWebRtcGrant(origin, permissions, remember, allow = true)
            if (!remember) recordSessionGrant(origin, permissions, allow = true)
            decision(true)
            return
        }
        if (androidPermissions.all { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }) {
            persistWebRtcGrant(origin, permissions, remember, allow = true)
            if (!remember) recordSessionGrant(origin, permissions, allow = true)
            decision(true)
            return
        }
        val request = state.onAndroidPermissionRequest
        if (request == null) {
            // No launcher wired — deny honestly rather than granting a
            // permission the app does not hold.
            decision(false)
            state.toast("Camera or microphone permission is needed")
            return
        }
        request(androidPermissions) { granted ->
            if (granted) {
                persistWebRtcGrant(origin, permissions, remember, allow = true)
                if (!remember) recordSessionGrant(origin, permissions, allow = true)
                decision(true)
            } else {
                // The Android permission was denied — do NOT remember
                // ALLOW (the page cannot actually use it); a session
                // DENY records the attempt so the site does not
                // re-prompt this session.
                recordSessionGrant(origin, permissions, allow = false)
                decision(false)
                state.toast("Camera or microphone permission denied")
            }
        }
    }

    /**
     * Spec 025 H (§15): records an unremembered choice as a
     * session-only override (the site does not re-prompt this
     * session; next session asks again). Never touches the store.
     */
    private fun recordSessionGrant(origin: String?, permissions: List<SitePermission>?, allow: Boolean) {
        if (origin.isNullOrBlank()) return
        val host = canonicalPermissionHost(origin)
        if (host.isEmpty()) return
        val grant = if (allow) PermissionGrant.ALLOW else PermissionGrant.DENY
        for (permission in permissions.orEmpty()) {
            sessionPermissions.set(host, permission, grant)
        }
    }

    private fun persistWebRtcGrant(
        origin: String?,
        permissions: List<SitePermission>?,
        remember: Boolean,
        allow: Boolean,
    ) {
        if (!remember || origin.isNullOrBlank()) return
        // Spec 025 H (P-2): the grant is stored under the canonical
        // host, never the full origin.
        val host = canonicalPermissionHost(origin)
        if (host.isEmpty()) return
        val grant = if (allow) PermissionGrant.ALLOW else PermissionGrant.DENY
        hostScope.launch {
            for (permission in permissions.orEmpty()) {
                prefsStore.set(host, permission, grant)
                domainSettings.refreshSitePermission(host, permission, grant)
            }
        }
    }

    override fun answerGeolocation(allow: Boolean, remember: Boolean) {
        // P-3: the head is the request being answered (same rule as
        // answerPermissionRequest — complete first, show the next,
        // then run this request's logic).
        val head = pendingPermissions.head() as? PendingPermissionRequest.Geolocation ?: return
        pendingPermissions.completeHead()
        showNextPendingPermission()
        val result = head.onResult
        val origin = head.origin
        if (!allow) {
            // Spec 025 H (P-2): a remembered denial IS persisted
            // (DENY) — the site must not re-prompt on every visit,
            // the same rule as the WebRTC denial (spec 022 E-4). An
            // unremembered denial is a session DENY (§15).
            if (remember) persistGeolocationGrant(origin, allow = false)
            else sessionPermissions.set(origin, SitePermission.LOCATION, PermissionGrant.DENY)
            result(false, remember)
            return
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            if (remember) persistGeolocationGrant(origin, allow = true)
            else sessionPermissions.set(origin, SitePermission.LOCATION, PermissionGrant.ALLOW)
            result(true, remember)
            return
        }
        val request = state.onAndroidPermissionRequest
        if (request == null) {
            result(false, false)
            state.toast("Location permission is needed")
            return
        }
        request(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)) { granted ->
            if (granted) {
                // The grant takes effect, so the remember choice is
                // persisted; an unremembered grant is a session
                // ALLOW (§15). An OS denial persists nothing (the
                // site asks again next time — the WebRTC rule) but
                // records a session DENY so it does not re-prompt
                // this session.
                if (remember) persistGeolocationGrant(origin, allow = true)
                else sessionPermissions.set(origin, SitePermission.LOCATION, PermissionGrant.ALLOW)
                result(true, remember)
            } else {
                sessionPermissions.set(origin, SitePermission.LOCATION, PermissionGrant.DENY)
                result(false, false)
                state.toast("Location permission denied")
            }
        }
    }

    /** Spec 025 H (P-2): a remembered geolocation choice enters the store under the canonical host key. */
    private fun persistGeolocationGrant(origin: String, allow: Boolean) {
        val host = canonicalPermissionHost(origin)
        if (host.isEmpty()) return
        val grant = if (allow) PermissionGrant.ALLOW else PermissionGrant.DENY
        hostScope.launch {
            prefsStore.set(host, SitePermission.LOCATION, grant)
            domainSettings.refreshSitePermission(host, SitePermission.LOCATION, grant)
        }
    }

    override fun answerFileChooser(uris: List<String>?) {
        val modern = pendingFileChooser
        val legacy = pendingLegacyFileChooser
        pendingFileChooser = null
        pendingLegacyFileChooser = null
        modern?.onReceiveValue(uris?.map { Uri.parse(it) }?.toTypedArray())
        legacy?.onReceiveValue(uris?.firstOrNull()?.let { Uri.parse(it) })
    }

    override fun answerJsAlert() {
        // Spec 021 A-14: the themed dialog answered — confirm the
        // page's JsResult (an alert has no Cancel). Audit C1: the
        // head completes and the next queued dialog shows.
        completeHeadJsDialog("")
    }

    override fun answerJsConfirm(confirmed: Boolean) {
        completeHeadJsDialog(if (confirmed) "" else null)
    }

    override fun answerJsPrompt(value: String?) {
        completeHeadJsDialog(value)
    }

    override fun answerHttpAuth(username: String?, password: String?) {
        pendingHttpAuthResult?.invoke(username, password)
        pendingHttpAuthResult = null
    }

    override fun answerFormResubmission(resubmit: Boolean) {
        val pending = pendingFormResubmission
        pendingFormResubmission = null
        if (resubmit) pending?.first?.invoke() else pending?.second?.invoke()
    }

    override fun answerExternalUrl(open: Boolean) {
        if (!open) return
        val url = state.externalUrlRequest?.trim().orEmpty()
        if (url.isBlank()) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
            .onFailure { state.toast("No app can open this link") }
    }

    override fun answerSslError(proceed: Boolean) {
        pendingSslResult?.invoke(proceed)
        pendingSslResult = null
        if (!proceed) {
            // Spec 023 (B-02): "Back to safety" must never strand a
            // blank tab. A new tab whose load died on the SSL error
            // never committed a URL and has no back history — after
            // the cancel it would sit white with an empty omnibox
            // ("Search or type a URL"), exactly the Beta.4 video's
            // f_010. Close it instead: the user lands back on the
            // page they came from (or a fresh home tab when it was
            // the only tab — deleteTab triggers showNoTabs).
            val tab = currentTab()
            if (tab != null && isStrandedSslTab(tab.url, tab.canGoBack())) {
                closeCurrentTabIfEmpty()
                // Single-tab case: closeCurrentTabIfEmpty no-ops
                // (it keeps at least one tab) — delete directly and
                // let showNoTabs open the home tab in its place.
                if (currentTab() === tab) {
                    val position = tabsManager.indexOfTab(tab)
                    if (position >= 0) deleteTabAt(position)
                }
            }
        }
    }

    override fun answerSslErrorAlwaysIgnore(domain: String) {
        // Spec 025 H (§14): the remembered choice — only after the
        // user's explicit tap on the interstitial's third outcome.
        // The per-site flag is persisted (revocable in the site-info
        // sheet like any per-site setting); this load then proceeds
        // like a normal Proceed (the client reloads with the
        // one-time bypass).
        val host = canonicalPermissionHost(domain)
        if (host.isNotEmpty()) {
            val settings = domainSettings.siteSettings(host).copy(ignoreSSLErrors = true)
            hostScope.launch {
                prefsStore.set(host, settings)
                domainSettings.refreshSiteSettings(host, settings)
            }
        }
        pendingSslResult?.invoke(true)
        pendingSslResult = null
    }

    override fun answerAppLaunch(chosen: AppLaunchOption?, remember: Boolean) {
        pendingAppLaunch?.invoke(chosen, remember)
        pendingAppLaunch = null
    }

    override fun answerBlobDownloadConfirm(confirmed: Boolean) {
        pendingBlobConfirm?.invoke(confirmed)
        pendingBlobConfirm = null
    }

    override fun answerBlockedLocalFile(allow: Boolean) {
        val pending = pendingLocalFile
        pendingLocalFile = null
        if (allow) pending?.first?.invoke() else pending?.second?.invoke()
    }

    override fun hideFullscreen() {
        onHideCustomView()
    }

    // ---- Host internals (called by FulgurisBrowserPage) ----

    /** The current tab, or null before the first tab exists. */
    fun currentTab(): WebPageTab? = tabsManager.currentTab

    /**
     * The current tab's WebView settings snapshot for the Debug-logs
     * export header (spec 025 Batch A, §1). Null when there is no
     * live WebView (no tab yet, or a frozen tab). The mixed-content
     * mode is the setting's name; the third-party-cookie flag is
     * read from the CookieManager for this WebView.
     */
    fun currentWebViewSettingsSnapshot(): WebViewSettingsSnapshot? {
        val tab = currentTab() ?: return null
        val view = tab.webView ?: return null
        val settings = runCatching { view.settings }.getOrNull() ?: return null
        val mode = when (settings.mixedContentMode) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW -> "NEVER_ALLOW"
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE -> "COMPATIBILITY"
            WebSettings.MIXED_CONTENT_ALWAYS_ALLOW -> "ALWAYS_ALLOW"
            else -> "UNKNOWN(${settings.mixedContentMode})"
        }
        val thirdPartyCookies = try {
            CookieManager.getInstance().acceptThirdPartyCookies(view)
        } catch (_: Exception) {
            true
        }
        return WebViewSettingsSnapshot(
            mixedContentMode = mode,
            mediaPlaybackRequiresUserGesture = settings.mediaPlaybackRequiresUserGesture,
            thirdPartyCookies = thirdPartyCookies,
            userAgent = tab.userAgent,
            // Spec 025 Batch E (§4): the bridge flag is read live
            // from the current tab (null bridge = not installed on
            // this device — the Debug log must say so).
            serviceWorkerBridgeInstalled = tab.serviceWorkerBridge?.isInstalled == true,
        )
    }

    private fun tabById(id: Int): WebPageTab? =
        tabsManager.allTabs.firstOrNull { it.id == id }

    /** The UI's page URL for a tab URL (null = new tab / NTP). */
    private fun mappedPageUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (url.isHomeUri() || url.isIncognitoUri()) return null
        // A blank popup (window.open with no URL) is an empty tab —
        // it shows the NTP, not a page with "about:blank" in the bar.
        if (url == "about:blank") return null
        return url
    }

    /** Ensures a live tab exists for the page; returns its id, or -1
     *  when the core has not finished restoring the session yet (the
     *  page shows its loading state until [tabsReady]). */
    fun ensureCurrentTab(url: String): Int {
        if (!tabsManager.isInitialized) return -1
        currentTabId?.takeIf { tabById(it) != null }?.let { return it }
        return openTab(url, incognito = false).engineTabId?.toIntOrNull() ?: -1
    }

    /**
     * The tab id for a URL: the CURRENT tab first — the recorded URL
     * lags during navigation / redirects, so an exact string match
     * fails exactly when it matters — and fall back to the URL match.
     */
    fun tabIdForUrl(url: String): Int? =
        currentTabId?.takeIf { tabById(it) != null }
            ?: tabsManager.allTabs.firstOrNull { it.url == url }?.id

    /**
     * The live WebView for a tab, restoring a frozen tab first. Null
     * when the host does not know the tab — the UI must never show a
     * bare WebView for it.
     */
    fun webViewOrRestore(tabId: Int): WebViewEx? {
        val tab = tabById(tabId) ?: return null
        if (tab.isFrozen) tab.isForeground = true
        return tab.webView
    }

    /** The live WebView for a tab (the host's AndroidView displays it). */
    fun engineWebView(tabId: Int): WebViewEx? = tabById(tabId)?.webView

    fun registerView(view: WebViewEx, tabId: Int) {
        // Phone verdict #3 §D: see onTabChanged above. The tab may
        // not have a URL yet (view hosted before the load) — "-" then.
        NeoLog.i(
            LogTags.BROWSER,
            "view-registered tab=$tabId url=${NeoLog.hostOf(tabById(tabId)?.url ?: "")}",
        )
        currentView = view
        currentTabId = tabId
        val position = tabsManager.allTabs.indexOfFirst { it.id == tabId }
        if (position >= 0 && tabsManager.currentTab?.id != tabId) {
            tabsManager.tabChanged(position, false, false)
        }
        // The view is live now (spec 020): deliver a pending
        // target=_blank transport exactly once. Sending it at
        // construction stranded the destination — the view had
        // never been hosted. A failed delivery stays pending, so
        // the next hosting retries it (no timer, no URL guess).
        val tab = tabById(tabId)
        if (tab?.hasPendingTransport == true) {
            val delivered = tab.deliverPendingTransport()
            NeoLog.i(
                LogTags.BROWSER,
                if (delivered) "Pop-up tab $tabId destination loading"
                else "Pop-up tab $tabId destination still pending",
            )
        }
        // Spec 025 UX-11: a newly hosted WebView gets the gesture
        // override (exclusion rects + swipe detector).
        applyGestureOverride()
    }

    fun unregisterView(view: WebViewEx, tabId: Int) {
        if (currentView == view) currentView = null
        // The view is destroyed only when its tab closes / suspends
        // (the core owns it); detaching from the AndroidView is enough
        // here — except when the renderer died, in which case the dead
        // view must be destroyed now that it has no parent.
        //
        // E2E run 2 (F08): destroy ONLY a view that is live for NO
        // tab. The old check (`tab.webView !== view`) destroyed any
        // view that was not ITS tab's live view — and the page's
        // disposal used to call this with the host's *current* view
        // (the new tab's, registered after the old tab's effect was
        // created), so a tab switch destroyed the NEW tab's live
        // WebView and the next loadUrl silently dropped into it.
        val tab = tabById(tabId)
        if (tab != null && tab.webView !== view &&
            tabsManager.allTabs.none { it.webView === view }
        ) {
            runCatching { view.destroy() }
        }
    }

    /** The site's settings for the site-info sheet (read from the store). */
    suspend fun siteSettingsFor(host: String): SiteSettings = prefsStore.get(host)

    /** The site's permission grants for the site-info sheet (read from the store). */
    suspend fun sitePermissionsFor(host: String): Map<SitePermission, PermissionGrant> =
        prefsStore.all()[host.lowercase()] ?: emptyMap()

    private fun toUiTab(tab: WebPageTab): BrowserTab {
        val existing = state.tabs.firstOrNull { it.engineTabId == tab.id.toString() }
        return BrowserTab(
            id = existing?.id ?: nextLocalId++,
            title = tab.title.takeIf { it.isNotBlank() }
                ?: hostOf(tab.url)?.let { it } ?: "New tab",
            engineTabId = tab.id.toString(),
            url = mappedPageUrl(tab.url),
            isIncognito = tab.isIncognito,
            suspended = tab.isFrozen,
            groupId = tabGroups[tab.id],
            lastUsedAt = lastUsedAtByTab[tab.id] ?: existing?.lastUsedAt ?: 0L,
        )
    }

    /**
     * Pushes a captured preview into [NeoState.tabThumbnails] (the
     * grid switcher's card image). `capture` stores the bitmap in
     * the store's memory cache synchronously on the main thread, so
     * `preview` finds it right after — a 0-size WebView captures
     * nothing and the card falls back to favicon + title.
     */
    private fun publishPreview(tab: WebPageTab) {
        tabPreviewStore.preview(tab.id)?.asImageBitmap()?.let { bitmap ->
            state.tabThumbnails[tab.id.toString()] = bitmap
        }
    }

    /**
     * The page favicon for [url] (the NTP shortcuts resolve
     * through the host — the UI must never read the core's
     * [FaviconModel] directly). Returns the model's letter bitmap
     * when no favicon is known, never null.
     */
    suspend fun faviconForUrl(url: String, title: String = ""): Bitmap =
        faviconModel.faviconForUrl(url, title, aOnDark = false)

    private fun syncTabsToState() {
        val uiTabs = tabsManager.allTabs.map { toUiTab(it) }
        state.tabs.clear()
        state.tabs.addAll(uiTabs)
        if (state.tabs.isEmpty()) {
            state.tabs.add(BrowserTab(nextLocalId++, "New tab"))
        }
        // B15 (CP-BRW-2, P2-BRW-2): the many-tabs pressure signal —
        // warning only, never a cap. It fires once, when the count
        // crosses the threshold upward (a switch or a close above
        // the threshold does not re-toast); dropping back below and
        // crossing again fires again. The toast is the existing
        // transient signal for tab pressure (onMaxTabReached toasts
        // the same way); the switcher's count button already shows
        // the number, so no new banner is added here.
        val tabCount = state.tabs.size
        if (manyTabsHintCrossed(lastTabCountForManyTabsHint, tabCount)) {
            NeoLog.i(LogTags.BROWSER, "Many tabs open: $tabCount tabs")
            state.toast("Many tabs open ($tabCount tabs)")
        }
        lastTabCountForManyTabsHint = tabCount
        state.setCurrentTab(currentTabId?.toString(), currentTab()?.userAgent)
        // Prune the thumbnail guard's memory for tabs that are gone.
        lastThumbnailUrlByTab.keys.retainAll(uiTabs.mapNotNull { it.engineTabId?.toIntOrNull() }.toSet())
        // Persist the session (deduped — a title update with the same
        // list does not rewrite the file). Spec 022 (R2-F1b, D1): the
        // dedup also covers WHICH tab is current — switching tabs
        // changes the recent order but not the tab list, so without
        // this nothing is saved and a restart reopens the
        // previously-current tab instead of the one being viewed.
        val snapshot = tabsManager.allTabs.map { Triple(it.url, it.title, it.isIncognito) }
        val currentId = currentTabId?.toString()
        if (snapshot != lastSavedTabSnapshot || currentId != lastSavedCurrentTabId) {
            lastSavedTabSnapshot = snapshot
            lastSavedCurrentTabId = currentId
            tabsManager.saveState()
        }
    }

    private fun syncRecentlyClosed() {
        state.setRecentlyClosed(recentlyClosedTabs())
        // Spec 022 (E-5): persist the closed list — this is the choke
        // point every close/restore path funnels through, so the list
        // survives process death. Only id/url/title are stored (the
        // WebView Bundle cannot be written to JSON).
        hostScope.launch {
            tabStore.saveClosed(
                recentlyClosed.map {
                    PersistedTab(
                        id = it.tabId.toString(),
                        url = it.url,
                        title = it.title.takeIf { t -> t.isNotBlank() },
                        profile = com.dreamsofts.neodm.browser.BrowserProfile.NORMAL.name,
                        groupId = null,
                        suspended = false,
                    )
                },
            )
        }
    }

    /**
     * Deletes a tab at [position], capturing it into Recently closed
     * first (incognito tabs are never recorded). Every host-initiated
     * delete goes through here so nothing bypasses the capture.
     */
    private fun deleteTabAt(position: Int) {
        val tab = tabsManager.getTabAtPosition(position) ?: return
        if (pendingTransportTabId == tab.id) {
            pendingTransportTabId = null
            state.pageTabPending = false
        }
        // Spec 025 H (§13): the tab is gone — its crash-retry count
        // dies with it, and a crashed current tab takes its card
        // (and the one-card guard) with it.
        crashRetries.remove(tab.id)
        // B15 (CP-BRW-2): the tab is gone — drop its chain membership
        // and any file-tab close waiting on it, so neither can ever
        // fire for a tab id that no longer exists.
        popupTabIds.remove(tab.id)
        if (pendingFileTabClose?.tabId == tab.id) pendingFileTabClose = null
        if (tab == currentTab()) clearCrashCard()
        val wasIncognito = tab.isIncognito
        // A blank tab has nothing to reopen — it never enters
        // Recently closed (its "reopen" would be a blank tab).
        if (!wasIncognito && tab.url.isNotBlank()) {
            recentlyClosed.addFirst(
                ClosedTabEntry(tab.id, tab.saveState(), tab.title, tab.url),
            )
            while (recentlyClosed.size > MAX_RECENTLY_CLOSED) recentlyClosed.removeLast()
        }
        tabGroups.remove(tab.id)
        tabPreviewStore.remove(tab.id)
        state.tabThumbnails.remove(tab.id.toString())
        lastThumbnailUrlByTab.remove(tab.id)
        lastUsedAtByTab.remove(tab.id)
        // Lane F (VS Engine): a closed tab ends its detection —
        // clear the registry and drop the wiring (no leak, no stale
        // videos for a closed tab).
        vsWiringByTab.remove(tab.id)?.let { wiring ->
            wiring.videosJob?.cancel()
            // B2 (CP-VS-4, P2-VS-11): the tab is gone — cancel the
            // registry's probe scope so in-flight probes stop
            // instead of running on and merging into the detached
            // registry. The clear below still runs (it is launched
            // on hostScope, not the registry's scope).
            wiring.registry.cancelScope()
            hostScope.launch { runCatching { wiring.registry.clear() } }
        }
        // Spec 025 Batch G1 (§10): a closed tab ends its refresh
        // session (the engine's wait returns null).
        refreshCoordinator?.onTabClosed(tab.id.toString())
        refreshAttachments.remove(tab.id.toString())
        tabsManager.deleteTab(position)
        if (wasIncognito && tabsManager.allTabs.none { it.isIncognito }) {
            incognitoManager.deleteProfile()
        }
    }

    /**
     * The one-time TabStore import (Beta.2 tabs -> the Fulguris
     * session). Runs once after the core finishes initializing, only
     * when the session restore left just the fresh home tab; the
     * store is cleared afterwards so it never re-imports.
     */
    private fun importTabStoreTabs() {
        val saved = tabStoreImportPending ?: return
        tabStoreImportPending = null
        val onlyHomeTab = tabsManager.size() == 1 &&
            (tabsManager.currentTab?.url?.isHomeUri() == true)
        if (!onlyHomeTab) {
            hostScope.launch { tabStore.save(emptyList()) }
            return
        }
        // AFTER_CURRENT_TAB inserts after the current tab, so import
        // in reverse to keep the saved order. Audit A6: each import
        // had no failure path — one throwing WebView constructor
        // aborted the whole import uncaught. A failed tab shows the
        // dialog (once, with the first failure's detail) and the
        // remaining tabs still import.
        var firstFailure: Throwable? = null
        for (persisted in saved.asReversed()) {
            if (!shouldImportPersistedTab(persisted.profile, persisted.url, saved.size)) continue
            try {
                val tab = tabsManager.newTab(UrlInitializer(persisted.url), show = false)
                persisted.groupId?.let { tabGroups[tab.id] = it }
            } catch (ex: Throwable) {
                if (firstFailure == null) firstFailure = ex
                NeoLog.i(LogTags.BROWSER, "Failed to import tab ${NeoLog.sanitizeUrl(persisted.url)}: ${ex.message}")
            }
        }
        firstFailure?.let { state.showTabCreateFailed(formatTabCreateFailureDetail(it)) }
        hostScope.launch { tabStore.save(emptyList()) }
        syncTabsToState()
    }

    private fun isAppDarkTheme(): Boolean = when (state.themeMode) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.Auto -> {
            val nightMask = appContext.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK
            nightMask == Configuration.UI_MODE_NIGHT_YES
        }
    }
}

/**
 * Spec 023 (B-02): a tab is stranded after "Back to safety" when
 * it never committed a URL (blank / about:blank — a new tab whose
 * load died on the SSL error) and has no back history to return
 * to. A tab with a committed URL, or one that can go back to its
 * previous page, is never stranded: cancelling leaves that page.
 */
internal fun isStrandedSslTab(url: String?, canGoBack: Boolean): Boolean =
    (url.isNullOrBlank() || url == "about:blank") && !canGoBack

/** Spec 025 H (§13): the crash-retry threshold — at this many crashes since the tab's last successful page finish, the crash card offers no Reload, only Close. */
const val CRASH_RETRY_LIMIT: Int = 3

/**
 * Spec 025 H (§13) didCrash() branch: the system KILLED the
 * renderer (not a crash) and the tab never committed a URL — the
 * tab is removed silently, no card. Any other combination (a real
 * crash, or a killed tab with a URL to reload) shows the card.
 */
fun shouldSilentlyRemoveCrashedTab(crashed: Boolean, url: String?): Boolean =
    !crashed && (url.isNullOrBlank() || url == "about:blank")

/**
 * Spec 025 H (§13): Reload is offered while the tab's crash count
 * is below [CRASH_RETRY_LIMIT]; at the threshold only Close is
 * offered, so a crash-loop URL cannot loop forever.
 */
fun canRetryAfterCrash(crashCount: Int): Boolean = crashCount < CRASH_RETRY_LIMIT

/**
 * Spec 025 H (§12): whether a saved tab is imported from the
 * one-time TabStore migration — a blank URL never imports; an
 * incognito row never re-opens (its URL must not survive a
 * restart — the stored incognito list dies with the import, it is
 * never restored); a lone saved home page reuses the existing home
 * tab instead of opening a duplicate (single-tab reuse). Pure, so
 * the rule is testable without a browser host fixture.
 */
fun shouldImportPersistedTab(profile: String, url: String, savedSize: Int): Boolean {
    if (url.isBlank()) return false
    if (profile == com.dreamsofts.neodm.browser.BrowserProfile.INCOGNITO.name) return false
    if (savedSize == 1 && url.isHomeUri()) return false
    return true
}

/**
 * Build-13 phone log (2026-12-11): whether re-selecting a tab must
 * skip `tabChanged`. True only when the requested tab is already the
 * current tab AND is not frozen — a re-select switches to nothing,
 * and `tabChanged` would flip `isForeground` false→true on the same
 * tab, emitting a duplicate `tab-changed` (and a duplicate VS line).
 * A frozen current tab is never skipped: `webViewOrRestore` relies on
 * the same-value `isForeground = true` set to thaw it and rebuild its
 * WebView. Pure, so the rule is testable without a browser host
 * fixture.
 */
internal fun shouldSkipTabSwitch(requestedIsCurrent: Boolean, requestedIsFrozen: Boolean): Boolean =
    requestedIsCurrent && !requestedIsFrozen
