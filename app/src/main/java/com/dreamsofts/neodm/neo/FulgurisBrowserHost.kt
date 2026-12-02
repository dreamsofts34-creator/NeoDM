package com.dreamsofts.neodm.neo

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import android.print.PrintManager
import androidx.webkit.WebViewCompat
import com.dreamsofts.neodm.BuildConfig
import com.dreamsofts.neodm.R
import com.dreamsofts.neodm.browser.AdBlockListLoader
import com.dreamsofts.neodm.browser.IncognitoManager
import com.dreamsofts.neodm.browser.MediaKind
import com.dreamsofts.neodm.browser.MediaSniffer
import com.dreamsofts.neodm.browser.NavHistoryEntry
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.FulgurisCorePreferences
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.fulguris.adblock.ListAdBlocker
import com.dreamsofts.neodm.fulguris.browser.SessionsManager
import com.dreamsofts.neodm.fulguris.browser.TabModelFromBundle
import com.dreamsofts.neodm.fulguris.browser.TabPreviewStore
import com.dreamsofts.neodm.fulguris.browser.TabsManager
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
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.neodm.ui.model.BrowserHostBridge
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.BlobDownloadProgress
import com.neodm.ui.model.DetectedMedia
import com.neodm.ui.model.FeedMedia
import com.neodm.ui.model.HttpAuthInfo
import com.neodm.ui.model.JsDialogInfo
import com.neodm.ui.model.JsDialogKind
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.PermissionRequestInfo
import com.neodm.ui.model.extensionOf
import com.neodm.ui.model.fileNameOf
import com.neodm.ui.model.hostOf
import com.neodm.ui.theme.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The real browser host for the v2 UI — Fulguris-core edition (spec 019).
 *
 * Replaces [NeoBrowserHost] / `SystemWebViewEngine` (spec 015): the tab
 * engine is now the forked Fulguris core (`:fulguris-core` —
 * [TabsManager] + [WebPageTab] + [WebViewEx]), and this host is the
 * `FulgurisHost` that wires it to NeoDM's UI state ([NeoState]),
 * settings ([BrowserPrefsStore]), download engine (via the editor),
 * media sniffer ([MediaSniffer]) and incognito profiles
 * ([IncognitoManager]).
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
) : BrowserHostBridge, FulgurisHost {

    override val activityContext: Context = context
    private val appContext: Context = context.applicationContext
    private val application = appContext as android.app.Application

    /** The per-site settings + permissions store (MainActivity reads the search engine from it). */
    val prefsStore = BrowserPrefsStore(appContext)
    private val tabStore = TabStore(appContext)
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sniffer = MediaSniffer()
    private val incognitoManager = IncognitoManager()
    private val tabPreviewStore = TabPreviewStore(application)
    private val faviconModel = FaviconModel(application)
    private val sessionsManager = SessionsManager(application)

    /** The core's prefs, read live from NeoDM's state where it changes. */
    private val corePrefs = NeoFulgurisPrefs()

    /** The core's per-domain settings, backed by the in-memory cache. */
    private val domainSettings = NeoDomainSettings()

    private val tabsManager = TabsManager(
        application = application,
        homePageInitializer = HomePageInitializer(),
        incognitoPageInitializer = IncognitoPageInitializer(),
        noOpPageInitializer = NoOpInitializer(),
        prefs = corePrefs,
        sessionsManager = sessionsManager,
        domainSettings = domainSettings,
        adBlocker = ListAdBlocker(
            blockedHosts = AdBlockListLoader.load(appContext),
            isSiteExempt = { host -> domainSettings.siteSettings(host).adBlockerOff },
            enabled = { state.adBlock },
        ),
        faviconModel = faviconModel,
        webRtcPermissionsModel = WebRtcPermissionsModel(),
    ).also { it.host = this }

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
     * The blocked pop-up's transport + source domain (spec 021
     * B-09), held until the user picks Show / Always allow in the
     * snackbar, or dismisses it. The message can only be sent once.
     */
    private var pendingBlockedPopup: Pair<android.os.Message, String>? = null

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

    private var pendingSitePermissions: List<SitePermission>? = null
    private var pendingWebRtcOrigin: String? = null
    private var pendingWebRtcDecision: ((Boolean) -> Unit)? = null
    private var pendingGeolocationOrigin: String? = null
    private var pendingGeolocationResult: ((Boolean, Boolean) -> Unit)? = null
    private var pendingHttpAuthResult: ((String?, String?) -> Unit)? = null
    private var pendingSslResult: ((Boolean) -> Unit)? = null
    private var pendingJsResult: ((String?) -> Unit)? = null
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

    /** The current tab's SSL state (recorded; the lock UI reads the URL scheme today). */
    private var currentSslState: SslState = SslState.None

    private var nextLocalId = 1000L
    private var nextTabIncognito = false
    private var lastFeedMedia: FeedMedia? = null
    private var fullscreenTabId: Int? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    /** Beta.2 tabs awaiting the one-time TabStore import (null = none / already imported). */
    private var tabStoreImportPending: List<PersistedTab>? = null

    init {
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
            domainSettings.refreshSiteSettings(host, settings)
            state.siteInfoSettings = settings
            currentTab()?.let { tab ->
                // The tab re-reads its domain settings on the next
                // load; desktop mode applies immediately (UA swap
                // + reload, spec 021 A-04 — the server already
                // served mobile HTML, so a UA swap alone changes
                // nothing on screen). One reload covers both changes.
                var needsReload = adBlockOffChanged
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
        override val restoreTabsOnStartup: Boolean = true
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
            siteSettings = store.allSiteSettings()
            sitePermissions = store.all()
            siteLaunchApp = store.allSiteLaunchApp()
            siteSslError = store.allSiteSslError()
        }

        fun siteSettings(host: String): SiteSettings =
            siteSettings[host.lowercase()] ?: SiteSettings()

        fun sitePermission(host: String, permission: SitePermission): PermissionGrant? =
            sitePermissions[host.lowercase()]?.get(permission)

        /** Every stored grant, by host (spec 021 B-05 — the Site permissions screen's source). */
        fun allSitePermissions(): Map<String, Map<SitePermission, PermissionGrant>> = sitePermissions

        fun refreshSiteSettings(host: String, settings: SiteSettings) {
            siteSettings = siteSettings + (host.lowercase() to settings)
        }

        fun refreshSitePermission(host: String, permission: SitePermission, grant: PermissionGrant) {
            val hostMap = (sitePermissions[host.lowercase()] ?: emptyMap()) + (permission to grant)
            sitePermissions = sitePermissions + (host.lowercase() to hostMap)
        }

        override fun desktopMode(domain: String): Boolean = siteSettings(domain).desktopMode
        override fun darkMode(domain: String): Boolean = isAppDarkTheme()
        override fun javaScriptEnabled(domain: String): Boolean = siteSettings(domain).javaScriptEnabled
        override fun thirdPartyCookiesEnabled(domain: String): Boolean = siteSettings(domain).thirdPartyCookies
        override fun domStorageEnabled(domain: String): Boolean = true
        override fun locationEnabled(domain: String): Boolean =
            sitePermission(domain, SitePermission.LOCATION) == PermissionGrant.ALLOW

        override fun launchApp(domain: String): NoYesAsk =
            siteLaunchApp[domain.lowercase()] ?: NoYesAsk.ASK

        override fun sslError(domain: String): NoYesAsk =
            siteSslError[domain.lowercase()] ?: NoYesAsk.ASK

        override fun textZoom(domain: String): Int =
            siteSettings[domain.lowercase()]?.textZoom ?: (corePrefs.browserTextSize + 50)

        /** True when the host has a stored per-site setting (spec 021 B-06: its textZoom wins over the global size). */
        fun hasSiteTextZoom(host: String): Boolean = siteSettings.containsKey(host.lowercase())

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
        ) {
            val key = domain.lowercase()
            // Site settings: merge the override into the stored row.
            val base = siteSettings(key)
            val merged = SiteSettings(
                javaScriptEnabled = javaScriptEnabled ?: base.javaScriptEnabled,
                thirdPartyCookies = thirdPartyCookiesEnabled ?: base.thirdPartyCookies,
                desktopMode = desktopMode ?: base.desktopMode,
                textZoom = base.textZoom,
                adBlockerOff = base.adBlockerOff,
            )
            if (desktopMode != null || javaScriptEnabled != null || thirdPartyCookiesEnabled != null) {
                refreshSiteSettings(key, merged)
                hostScope.launch { prefsStore.set(key, merged) }
            }
            // darkMode / domStorageEnabled have no per-site NeoDM
            // setting — the override is a no-op (documented).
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
            if (prevTab != null && prevTab != tab) state.clearTabCrashed()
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
        syncTabsToState()
        syncRecentlyClosed()
    }

    override fun showNoTabs() {
        // The UI assumes at least one tab (the drawer, the omnibox,
        // the page) — open a fresh home tab when the last one closed.
        if (tabsManager.size() == 0) {
            nextTabIncognito = false
            tabsManager.newTab(HomePageInitializer(), show = true)
        }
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
        if (tab == currentTab()) {
            state.pageUrl = mappedPageUrl(tab.url)
            state.desktopSite = tab.desktopMode
            state.canGoBack = tab.canGoBack()
            state.canGoForward = tab.canGoForward()
            state.browserUserAgent = tab.userAgent
            // Spec 022 (S-1): a tab switch is a new page for the open
            // find — re-apply the query (the bar stays open per tab,
            // Chrome's behaviour).
            state.rerunFindIfOpen()
        }
        syncTabsToState()
    }

    override fun onPageStarted(tab: WebPageTab) {
        if (tab == currentTab()) {
            state.clearPageError()
            // Spec 023 (B-04): a navigation committing clears the
            // crash card — the reload recovered the tab.
            state.clearTabCrashed()
            // The destination is loading — the pending popup state is over.
            clearPendingTransport(tab)
        }
    }

    override fun onPageFinished(tab: WebPageTab) {
        if (tab != currentTab()) return
        val url = tab.url
        if (url.isNotBlank() && !url.isHomeUri() && !url.isIncognitoUri()) {
            // Spec 021 A-02: the tab's incognito state gates the
            // recording — an incognito visit never reaches history.
            state.recordVisit(url, tab.title.takeIf { it.isNotBlank() }, incognito = tab.isIncognito)
            refreshDetectedMedia()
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
        syncTabsToState()
    }

    override fun onTabChangedUrl(tab: WebPageTab) {
        if (tab != currentTab()) return
        state.pageUrl = mappedPageUrl(tab.url)
        state.clearPageError()
        // Spec 023 (B-04): the URL landing clears the crash card.
        state.clearTabCrashed()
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
        // Spec 022 (R2-F1b, L2): a BACKGROUND tab's renderer crash
        // must not yank the user to the crashed tab — only a crash in
        // the visible tab re-selects (and reloads) it. A crashed
        // background tab is recreated when the user switches to it
        // (tabChanged on switch rebuilds it from the frozen
        // initializer); the sync refreshes its suspended flag in the
        // switcher so the crash is visible there.
        if (!wasCurrent) {
            syncTabsToState()
            return
        }
        // Spec 023 (B-04): Chrome's "Aw, Snap!" — the crash is a
        // persistent card with Reload, not a toast that vanishes
        // while the page stays dead, and NOT a silent auto-reload
        // (the reload is the user's choice, on the card). The tab
        // stays frozen until the user reloads, navigates, or
        // switches away; all three clear the card.
        state.showTabCrashed(tab.url.takeIf { it.isNotBlank() })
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

    override fun onPageResource(request: WebResourceRequest, pageUrl: String): WebResourceResponse? {
        // The core's AdBlocker already answered first — a blocked
        // request never reaches here. Sniff what is left for the
        // capture panel, attributed to the current tab (background
        // tabs are paused/frozen, so in practice requests come from
        // the current tab).
        val tabId = currentTabId?.toString() ?: return null
        val requestUrl = request.url.toString()
        val alreadySeen = sniffer.observationsFor(tabId).any { it.url == requestUrl }
        val observed = sniffer.observe(tabId, requestUrl, request.method)
        if (observed != null && !alreadySeen && currentTabId?.toString() == tabId) {
            refreshDetectedMedia()
        }
        return null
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
        // Spec 021 A-14: the core routes the page's JS dialog here;
        // the themed BrowserJsDialog answers through answerJs*,
        // which invokes the pending result (the page's JsResult).
        pendingJsResult = onResult
        val jsKind = when (kind) {
            "confirm" -> JsDialogKind.Confirm
            "prompt" -> JsDialogKind.Prompt
            // Before-unload is confirm-shaped (OK = leave, Cancel =
            // stay) — Chrome's "Leave site?" text when the page
            // supplies no message.
            "beforeunload" -> JsDialogKind.Confirm
            else -> JsDialogKind.Alert
        }
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: url
        val text = if (kind == "beforeunload" && message.isBlank()) {
            "Leave this site? Changes you made may not be saved."
        } else {
            message
        }
        state.showJsDialog(JsDialogInfo(jsKind, host, text, defaultValue))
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
        pendingGeolocationOrigin = origin
        pendingGeolocationResult = onResult
        // The stored WebView grant must go first when the Android
        // permission is missing, or the prompt never fires again.
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { GeolocationPermissions.getInstance().clear(origin) }
        }
        state.showPermissionRequest(
            PermissionRequestInfo(
                host = hostOf(origin) ?: origin,
                url = origin,
                permissions = listOf(SitePermission.LOCATION),
                isGeolocation = true,
                origin = origin,
            ),
        )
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
        pendingWebRtcOrigin = origin
        pendingWebRtcDecision = onDecision
        pendingSitePermissions = sitePermissions
        hostScope.launch {
            // A remembered grant decides without asking (the core's
            // model only remembers within the session).
            val stored = sitePermissions.map { domainSettings.sitePermission(origin, it) }
            if (sitePermissions.isNotEmpty() && stored.all { it == PermissionGrant.ALLOW }) {
                pendingWebRtcDecision = null
                onDecision(true)
                return@launch
            }
            if (stored.any { it == PermissionGrant.DENY }) {
                pendingWebRtcDecision = null
                onDecision(false)
                return@launch
            }
            state.showPermissionRequest(
                PermissionRequestInfo(
                    host = hostOf(origin) ?: origin,
                    url = origin,
                    permissions = sitePermissions,
                    isGeolocation = false,
                ),
            )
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

    override fun onCreateWindow(opener: WebPageTab, resultMsg: Message, isUserGesture: Boolean): Boolean {
        if (!isUserGesture) {
            // Spec 021 (B-09): a blocked pop-up is offered back instead
            // of a toast. The transport message is held (it can only be
            // sent once, by the tab that opens for it) until the user
            // picks Show / Always allow, or the snackbar dismisses it.
            // A site with a stored pop-up exception opens straight away.
            // The domain comes from the OPENER tab, not the current one
            // — after a pop-up opens, the current tab is the (blank)
            // pop-up itself.
            val domain = runCatching { android.net.Uri.parse(opener.url).host }.getOrNull()
                .orEmpty()
            if (domain.isNotBlank() && domainSettings.siteSettings(domain).popupsAllowed) {
                return openPopupTab(resultMsg)
            }
            if (domain.isBlank()) {
                state.toast("Pop-up blocked")
                return false
            }
            pendingBlockedPopup = resultMsg to domain
            state.showBlockedPopup(domain)
            return false
        }
        return openPopupTab(resultMsg)
    }

    /**
     * Opens the tab for a pop-up transport (spec 021 B-09 — the
     * gesture path and the blocked pop-up's "Show" share it).
     */
    private fun openPopupTab(resultMsg: Message): Boolean {
        val tab = runCatching {
            // After the parent, like Chrome — not at the end.
            tabsManager.newTab(ResultMessageInitializer(resultMsg), NewTabPosition.AFTER_CURRENT_TAB)
        }.getOrNull() ?: return false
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
        return true
    }

    override fun showBlockedPopup(): Boolean {
        val (resultMsg, _) = pendingBlockedPopup ?: return false
        pendingBlockedPopup = null
        return openPopupTab(resultMsg)
    }

    override fun allowPopupsForSite(): Boolean {
        val (resultMsg, domain) = pendingBlockedPopup ?: return false
        pendingBlockedPopup = null
        // Persist the per-site exception (the same apply-then-persist
        // shape as onSiteSettingsChanged), then open the pop-up.
        val settings = domainSettings.siteSettings(domain).copy(popupsAllowed = true)
        domainSettings.refreshSiteSettings(domain, settings)
        hostScope.launch { prefsStore.set(domain, settings) }
        return openPopupTab(resultMsg)
    }

    override fun dismissBlockedPopup() {
        pendingBlockedPopup = null
    }

    override fun onCloseWindow(tab: WebPageTab) {
        val position = tabsManager.indexOfTab(tab)
        if (position >= 0) deleteTabAt(position)
    }

    override fun onDownloadRequested(request: BrowserDownloadRequest) {
        if (request.isBlob) currentBlobFilename = request.filename
        state.openDownloadEditorForRequest(request)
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
        // A user-opened tab goes to the end, like Chrome; a
        // target=_blank goes after its parent (onCreateWindow).
        val tab = tabsManager.newTab(initializer, NewTabPosition.END_OF_TAB_LIST)
        nextTabIncognito = false
        tabsManager.tabChanged(tabsManager.indexOfTab(tab), false, false)
        syncTabsToState()
        syncRecentlyClosed()
        state.pageUrl = mappedPageUrl(url)
        state.desktopSite = false
        return toUiTab(tab)
    }

    override fun closeEngineTab(engineTabId: String): Boolean {
        val id = engineTabId.toIntOrNull() ?: return false
        val position = tabsManager.allTabs.indexOfFirst { it.id == id }
        if (position < 0) return false
        val wasCurrent = currentTabId == id
        deleteTabAt(position)
        if (wasCurrent) state.detectedMedia.clear()
        syncTabsToState()
        syncRecentlyClosed()
        return true
    }

    override fun switchEngineTab(engineTabId: String): Boolean {
        val id = engineTabId.toIntOrNull() ?: return false
        val position = tabsManager.allTabs.indexOfFirst { it.id == id }
        if (position < 0) return false
        // tabChanged sets isForeground=true, which creates the
        // WebView for a frozen tab from its saved state.
        tabsManager.tabChanged(position, false, false)
        syncTabsToState()
        refreshDetectedMedia()
        return true
    }

    override fun openOrLoadUrl(url: String) {
        val current = currentTab()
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
            val position = tabsManager.indexOfTab(tab)
            if (position >= 0) tabsManager.tabChanged(position, false, false)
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
        recentlyClosed.remove(entry)
        // Spec 022 (E-5): a restart-restored entry has no WebView state
        // (empty Bundle) — re-open its URL fresh instead of a blank tab.
        val tab = if (entry.bundle.isEmpty) {
            tabsManager.newTab(UrlInitializer(entry.url), show = true)
        } else {
            val model = TabModelFromBundle(
                entry.bundle,
                faviconModel.createDefaultBitmapForTitle(entry.title),
            )
            tabsManager.newTab(FreezableBundleInitializer(model), show = true)
        }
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
        val copy = tabsManager.newTab(UrlInitializer(url), NewTabPosition.AFTER_CURRENT_TAB)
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
        val view = currentView ?: return emptyList<NavHistoryEntry>() to -1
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
        val decision = pendingWebRtcDecision
        val origin = pendingWebRtcOrigin
        val permissions = pendingSitePermissions
        pendingWebRtcDecision = null
        pendingWebRtcOrigin = null
        pendingSitePermissions = null
        if (decision == null) return
        if (!allow) {
            // Spec 022 (E-4): a remembered denial IS persisted (DENY)
            // — the site must not re-prompt on every visit, and the
            // stored-DENY auto-deny in onWebRtcPermissionRequest can
            // then fire. (An unremembered denial still persists
            // nothing — the site asks again next time, Chrome's Ask.)
            persistWebRtcGrant(origin, permissions, remember, allow = false)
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
            decision(true)
            return
        }
        if (androidPermissions.all { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }) {
            persistWebRtcGrant(origin, permissions, remember, allow = true)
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
                decision(true)
            } else {
                // The Android permission was denied — do NOT remember
                // ALLOW (the page cannot actually use it); the site
                // asks again next time.
                decision(false)
                state.toast("Camera or microphone permission denied")
            }
        }
    }

    private fun persistWebRtcGrant(
        origin: String?,
        permissions: List<SitePermission>?,
        remember: Boolean,
        allow: Boolean,
    ) {
        if (!remember || origin.isNullOrBlank()) return
        val grant = if (allow) PermissionGrant.ALLOW else PermissionGrant.DENY
        hostScope.launch {
            for (permission in permissions.orEmpty()) {
                prefsStore.set(origin, permission, grant)
                domainSettings.refreshSitePermission(origin, permission, grant)
            }
        }
    }

    override fun answerGeolocation(allow: Boolean, remember: Boolean) {
        val result = pendingGeolocationResult
        val origin = pendingGeolocationOrigin
        pendingGeolocationResult = null
        pendingGeolocationOrigin = null
        if (result == null || origin == null) return
        if (!allow) {
            result(false, remember)
            return
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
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
                result(true, remember)
            } else {
                result(false, false)
                state.toast("Location permission denied")
            }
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
        // page's JsResult (an alert has no Cancel).
        pendingJsResult?.invoke("")
        pendingJsResult = null
    }

    override fun answerJsConfirm(confirmed: Boolean) {
        pendingJsResult?.invoke(if (confirmed) "" else null)
        pendingJsResult = null
    }

    override fun answerJsPrompt(value: String?) {
        pendingJsResult?.invoke(value)
        pendingJsResult = null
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
    }

    fun unregisterView(view: WebViewEx, tabId: Int) {
        if (currentView == view) currentView = null
        // The view is destroyed only when its tab closes / suspends
        // (the core owns it); detaching from the AndroidView is enough
        // here — except when the renderer died, in which case the dead
        // view must be destroyed now that it has no parent.
        val tab = tabById(tabId)
        if (tab != null && tab.webView !== view) {
            runCatching { view.destroy() }
        }
    }

    /** Sniffer observations for the current tab, as UI data. */
    fun currentDetectedMedia(): List<DetectedMedia> {
        val id = currentTabId?.toString() ?: return emptyList()
        return sniffer.observationsFor(id).map { observation ->
            DetectedMedia(
                url = observation.url,
                mimeType = observation.mimeType,
                sizeBytes = observation.sizeBytes,
                isPlaylist = observation.kind == MediaKind.PLAYLIST,
            )
        }
    }

    fun refreshDetectedMedia() {
        val media = currentDetectedMedia()
        val feedCandidate = media.firstOrNull { !it.isPlaylist }?.toFeedMedia()
            ?: media.firstOrNull()?.toFeedMedia()
        if (feedCandidate != null) lastFeedMedia = feedCandidate
        state.updateDetectedMedia(media, lastFeedMedia)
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
     * The page favicon for [url] (the NTP shortcuts + Discover feed
     * resolve through the host — the UI must never read the core's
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
        val wasIncognito = tab.isIncognito
        if (!wasIncognito) {
            recentlyClosed.addFirst(
                ClosedTabEntry(tab.id, tab.saveState(), tab.title, tab.url),
            )
            while (recentlyClosed.size > MAX_RECENTLY_CLOSED) recentlyClosed.removeLast()
        }
        sniffer.clearTab(tab.id.toString())
        tabGroups.remove(tab.id)
        tabPreviewStore.remove(tab.id)
        state.tabThumbnails.remove(tab.id.toString())
        lastThumbnailUrlByTab.remove(tab.id)
        lastUsedAtByTab.remove(tab.id)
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
        // in reverse to keep the saved order.
        for (persisted in saved.asReversed()) {
            if (persisted.url.isBlank()) continue
            nextTabIncognito = persisted.profile == com.dreamsofts.neodm.browser.BrowserProfile.INCOGNITO.name
            val tab = tabsManager.newTab(UrlInitializer(persisted.url), show = false)
            nextTabIncognito = false
            persisted.groupId?.let { tabGroups[tab.id] = it }
        }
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

private fun DetectedMedia.toFeedMedia(): FeedMedia {
    val host = hostOf(url) ?: url
    val isVideo = (mimeType?.startsWith("video/") == true) ||
        fileNameOf(url).lowercase().endsWith(".mp4") ||
        fileNameOf(url).lowercase().endsWith(".webm") ||
        fileNameOf(url).lowercase().endsWith(".mkv")
    return FeedMedia(
        url = url,
        host = host,
        fileName = fileNameOf(url),
        sizeLabel = sizeBytes?.let { formatFeedBytes(it) } ?: "Size unknown",
        mimeType = mimeType,
        isVideo = isVideo,
    )
}

private fun formatFeedBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return "%.1f %s".format(value, units[unit])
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
