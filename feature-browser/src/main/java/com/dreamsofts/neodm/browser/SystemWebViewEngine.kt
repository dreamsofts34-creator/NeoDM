package com.dreamsofts.neodm.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

/**
 * The `BrowserEngine` implementation (Phase 4.1, FR-401, contracts §1.1).
 * The ONLY file (besides `BrowserProcess`, whose one touch is the
 * `setDataDirectorySuffix` call) that references an `android.webkit`
 * class — enforced by `BrowserArchitectureTest`. All browser behaviour
 * goes through [BrowserEngine]; the WebView never leaks outside this
 * file.
 *
 * The engine holds one live [WebView] per live tab (capped by
 * `DeviceProfile.browserTabs` via [TabManager]); suspended tabs hold
 * snapshot + state only. Tabs persist in `browser.db` through
 * [TabRepository]. Incognito tabs get one androidx.webkit `Profile`
 * per session from [IncognitoManager].
 *
 * Threading: every method must be called on the main thread (a WebView
 * requirement). Persistence writes run on [scope] (main by default).
 * WebView behaviour itself is proven on-device only (Phase 8.2) —
 * nothing here claims a JVM proof.
 */
class SystemWebViewEngine(
    private val context: Context,
    private val tabManager: TabManager,
    private val tabRepository: TabRepository,
    private val incognitoManager: IncognitoManager,
    private val captureSink: CaptureSink? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** Pure media classifier (lane 4B, 4.3). */
    private val sniffer: MediaSniffer = MediaSniffer(),
    /** Pure ad/tracker blocker (lane 4B, 4.5). Null = build the default from the shipped list. */
    blocker: AdBlocker? = null,
    /** Per-site settings (browser.db, owned by this process). Null until the host wires the DB. */
    private val siteSettingsDao: SiteSettingsDao? = null,
    /**
     * Settings snapshot pushed by the main process (D-4B-3, T047/T061/
     * T073). Defaults until lane 4A's `BrowserBridge` feeds it from
     * `EngineSettings` — the `:browser` process never opens DataStore.
     */
    settingsSnapshot: Flow<BrowserSettingsSnapshot> = flowOf(BrowserSettingsSnapshot()),
) : BrowserEngine {

    private val webViews = mutableMapOf<String, WebView>()
    private val sessions = mutableMapOf<String, IncognitoSession>()
    private val savedUserAgents = mutableMapOf<String, String>()

    /** Latest settings snapshot (written by the collector, read on intercept/navigation). */
    @Volatile
    private var settings: BrowserSettingsSnapshot = BrowserSettingsSnapshot()

    /** Per-host ad-blocker exemption cache (`site_settings.adBlockerOff`), refreshed per navigation. */
    private val siteExemptions = ConcurrentHashMap<String, Boolean>()

    /** Last-applied desktop-mode state per tab (avoids re-applying the UA on every page start). */
    private val desktopApplied = ConcurrentHashMap<String, Boolean>()

    /** The blocker, bound to live settings + the per-site exemption cache (T047). */
    private val effectiveBlocker: AdBlocker = blocker ?: AdBlocker(
        blockedHosts = AdBlockListLoader.load(context),
        isSiteExempt = { host -> siteExemptions[host] == true },
        enabled = { settings.adBlockerEnabled },
    )

    init {
        scope.launch { settingsSnapshot.collect { settings = it } }
    }

    private var downloadListener: BrowserDownloadListener? = null

    override fun openTab(url: String?, profile: BrowserProfile): String {
        val tab = tabManager.openTab(url ?: BLANK_URL, profile, System.currentTimeMillis())
        if (!tab.suspended) {
            val webView = createWebView(tab)
            webViews[tab.id] = webView
            if (tab.url != BLANK_URL) webView.loadUrl(tab.url)
        }
        persist(tab.id)
        return tab.id
    }

    override fun loadUrl(tabId: String, url: String) {
        tabManager.updateState(tabId, url = url)
        // DNT/GPC headers (T073, FR-453) ride navigations when enabled.
        // Subresource requests cannot carry them — WebView offers no
        // per-request header injection without re-fetching; recorded.
        val headers = WebPlatform.trackingHeaders(dntEnabled = settings.dntEnabled, gpcEnabled = settings.gpcEnabled)
        val webView = webViews[tabId]
        if (headers.isEmpty()) webView?.loadUrl(url) else webView?.loadUrl(url, headers)
        persist(tabId)
    }

    override fun setDownloadListener(listener: BrowserDownloadListener?) {
        downloadListener = listener
    }

    /**
     * Cookies for [url] from the default profile's `CookieManager`.
     * For an incognito tab's cookies use [cookiesForTab] — the correct
     * profile's manager (contracts §2.1). The value is a READ seam for
     * the Phase 3.6 credential-store writer only: the handoff never
     * builds a `CredentialRef` from it — `cookieRef` stays null until
     * the 3.6 store exists (see `DownloadCapture`).
     */
    override fun cookiesFor(url: String): String? =
        CookieManager.getInstance().getCookie(url)

    /** Cookies for [url] from the profile that owns [tabId] (incognito tabs use their session profile). */
    fun cookiesForTab(tabId: String, url: String): String? {
        val session = sessions[tabId] ?: return cookiesFor(url)
        return incognitoManager.profileFor(session).cookieManager.getCookie(url)
    }

    /**
     * Media the sniffer observed on this tab (4.3, FR-416). The sniffer
     * observes `shouldInterceptRequest` below; this maps its
     * observations to the engine's [SniffedMedia] shape for the panel.
     */
    override fun sniffedMedia(tabId: String): List<SniffedMedia> =
        sniffer.observationsFor(tabId).map {
            SniffedMedia(
                url = it.url,
                mimeType = it.mimeType,
                contentLength = it.sizeBytes,
                source = when (it.source) {
                    MediaSource.PLAYLIST -> SniffedMediaSource.PLAYLIST
                    MediaSource.DIRECT -> SniffedMediaSource.DIRECT
                },
            )
        }

    /**
     * Phase 7.6 (T084): link harvest by JS evaluation. Runs on the
     * main thread (a WebView requirement); 10 s timeout, then empty
     * — a stuck page must never stall the MCP call. The script reads
     * only `<a href>` + link text (no page text, no forms, no clicks);
     * the result is parsed with `org.json` (Android built-in, no new
     * dep). Returns empty when the tab has no WebView, the page has
     * no links, JS is off for the site, or the evaluation fails.
     */
    override suspend fun extractLinks(tabId: String): List<PageLink> {
        val webView = webViews[tabId] ?: return emptyList()
        val raw = runCatching {
            withTimeout(EXTRACT_LINKS_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        webView.evaluateJavascript(LINK_HARVEST_JS) { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                    }
                }
            }
        }.getOrNull() ?: return emptyList()
        return parseLinks(raw)
    }

    private fun parseLinks(raw: String?): List<PageLink> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return runCatching {
            val array = org.json.JSONArray(raw)
            val out = ArrayList<PageLink>(minOf(array.length(), MAX_HARVEST_LINKS))
            for (i in 0 until minOf(array.length(), MAX_HARVEST_LINKS)) {
                val obj = array.optJSONObject(i) ?: continue
                val href = obj.optString("href").trim()
                if (href.isEmpty()) continue
                out += PageLink(
                    url = href,
                    text = obj.optString("text").trim(),
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    override fun suspendTab(tabId: String) {
        val tab = tabManager.getTab(tabId) ?: return
        val webView = webViews.remove(tabId)
        if (webView != null) {
            // Snapshot + state are saved BEFORE the WebView is destroyed (contracts §1.4).
            scope.launch {
                tabRepository.saveSnapshot(tabId, captureSnapshot(webView))
            }
            webView.stopLoading()
            webView.destroy()
        }
        tabManager.suspendTab(tabId)
        persist(tabId)
    }

    override fun closeTab(tabId: String) {
        val webView = webViews.remove(tabId)
        webView?.stopLoading()
        webView?.destroy()
        sessions.remove(tabId)?.let { incognitoManager.closeSession(it) }
        tabManager.closeTab(tabId)
        scope.launch { tabRepository.delete(tabId) }
    }

    override fun restoreTab(tabId: String) {
        val tab = tabManager.getTab(tabId) ?: return
        if (!tab.suspended) return
        if (!tabManager.restoreTab(tabId, System.currentTimeMillis())) return
        val restored = tabManager.getTab(tabId) ?: return
        val webView = createWebView(restored)
        webViews[tabId] = webView
        webView.loadUrl(restored.url)
        persist(tabId)
    }

    override fun goBack(tabId: String): Boolean {
        val webView = webViews[tabId] ?: return false
        if (!webView.canGoBack()) return false
        webView.goBack()
        return true
    }

    override fun goForward(tabId: String): Boolean {
        val webView = webViews[tabId] ?: return false
        if (!webView.canGoForward()) return false
        webView.goForward()
        return true
    }

    override fun reload(tabId: String) {
        webViews[tabId]?.reload()
    }

    override fun findInPage(tabId: String, query: String) {
        webViews[tabId]?.findAllAsync(query)
    }

    override fun setDesktopMode(tabId: String, enabled: Boolean) {
        val webView = webViews[tabId] ?: return
        applyDesktopUa(webView, tabId, enabled)
        webView.reload()
    }

    /**
     * Applies the per-site settings for a tab's host (T047/T073): JS,
     * text zoom, third-party cookies, desktop UA, and the ad-blocker
     * exemption cache. Called on every main-frame page start and by the
     * host after the user changes a site setting. No-op when the DAO
     * is not wired or the host is unknown. JS/text-zoom apply live;
     * the JS toggle takes full effect on the next navigation.
     */
    suspend fun refreshSiteSettings(tabId: String) {
        val tab = tabManager.getTab(tabId) ?: return
        val host = AdBlocker.hostOf(tab.url) ?: return
        val row = siteSettingsDao?.getByHost(host) ?: return
        siteExemptions[host] = row.adBlockerOff
        val webView = webViews[tabId] ?: return
        webView.settings.javaScriptEnabled = row.javaScriptEnabled
        webView.settings.textZoom = row.textZoom
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, row.thirdPartyCookies)
        applyDesktopUa(webView, tabId, row.desktopMode)
    }

    /** Switches the desktop UA without reloading (refreshSiteSettings path; setDesktopMode reloads after). */
    private fun applyDesktopUa(webView: WebView, tabId: String, enabled: Boolean) {
        if (desktopApplied[tabId] == enabled) return
        desktopApplied[tabId] = enabled
        if (enabled) {
            savedUserAgents.getOrPut(tabId) { webView.settings.userAgentString }
            webView.settings.userAgentString = DESKTOP_USER_AGENT
        } else {
            savedUserAgents.remove(tabId)?.let { webView.settings.userAgentString = it }
        }
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
    }

    private fun createWebView(tab: TabState): WebView {
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        // Safe Browsing flag (T073, FR-453) from the settings snapshot.
        webView.settings.safeBrowsingEnabled = settings.safeBrowsingEnabled
        if (tab.profile == BrowserProfile.INCOGNITO) {
            // One Profile per session (FR-405). If the session cannot
            // open (unsupported WebView), the UI disables the option
            // (FR-406) — a direct openTab(INCOGNITO) here falls back
            // to a normal tab rather than a pseudo-incognito.
            val session = incognitoManager.openSession()
            if (session != null) {
                sessions[tab.id] = session
                // setProfile takes the profile NAME (the session's
                // profileId is the profile name), not a Profile object.
                WebViewCompat.setProfile(webView, session.profileId)
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                // Per-site settings apply on every main-frame navigation (T047/T073).
                scope.launch { refreshSiteSettings(tab.id) }
            }

            override fun onPageFinished(view: WebView, url: String) {
                tabManager.updateState(tab.id, url = url)
                tabManager.getTab(tab.id)?.let { state ->
                    view.post { view.scrollTo(state.scrollX, state.scrollY) }
                }
                persist(tab.id)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                // Blocker FIRST, then sniffer (D-4B-10, T039/T045): a
                // blocked request is never observed by the sniffer, and
                // DownloadListener captures bypass the blocker entirely.
                if (effectiveBlocker.shouldBlock(url)) {
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                sniffer.observe(tab.id, url, request.method)
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // HTTPS-only mode (T073, FR-453): upgrade http navigations.
                // The https navigation re-enters here and is allowed.
                val url = request.url.toString()
                return when (val action = WebPlatform.httpsOnlyAction(url, settings.httpsOnlyMode)) {
                    is HttpsOnlyAction.UpgradeToHttps -> {
                        view.loadUrl(action.httpsUrl)
                        true
                    }
                    else -> false
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String) {
                tabManager.updateState(tab.id, title = title)
                persist(tab.id)
            }
        }
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            // The listener OBSERVES (UI display). The sink ENQUEUES —
            // the UI must never enqueue from the listener, or the
            // capture is enqueued twice (contracts §2.3). The referrer
            // is the tab's URL at download time; the cookie reference
            // stays null until the Phase 3.6 store exists.
            downloadListener?.onDownloadStart(url, userAgent, contentDisposition, mimeType, contentLength)
            val sink = captureSink ?: return@setDownloadListener
            val request = DownloadCapture.assembleCapture(
                url = url,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                contentLength = contentLength,
                referrer = tab.url,
                cookieRef = null,
            )
            scope.launch { sink.submit(request) }
        }
        return webView
    }

    /** Small thumbnail snapshot (max 256px wide) for the suspended-tab card. Null when nothing can be captured. */
    private fun captureSnapshot(webView: WebView): ByteArray? {
        if (webView.width <= 0 || webView.height <= 0) return null
        return try {
            val bitmap = Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888)
            webView.draw(Canvas(bitmap))
            val scaled = Bitmap.createScaledBitmap(
                bitmap,
                SNAPSHOT_WIDTH_PX,
                (SNAPSHOT_WIDTH_PX * webView.height / webView.width).coerceAtLeast(1),
                true,
            )
            bitmap.recycle()
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            scaled.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun persist(tabId: String) {
        val tab = tabManager.getTab(tabId) ?: return
        scope.launch { tabRepository.save(tab) }
    }

    companion object {
        const val BLANK_URL: String = "about:blank"

        /** Link-harvest timeout (7.6): a stuck page never stalls the MCP call. */
        const val EXTRACT_LINKS_TIMEOUT_MS: Long = 10_000L

        /** Link-harvest cap (7.6): the first 500 links only. */
        const val MAX_HARVEST_LINKS: Int = 500

        /**
         * Link-harvest script (7.6): reads only `<a href>` + link
         * text — no page text, no forms, no clicks. Returns a JSON
         * array of `{href, text}` (text capped at 200 chars).
         */
        const val LINK_HARVEST_JS: String =
            "(function(){var out=[];var as=document.querySelectorAll('a[href]');" +
                "for(var i=0;i<as.length&&out.length<500;i++){var a=as[i];" +
                "var h=a.href;if(!h)continue;" +
                "out.push({href:h,text:(a.textContent||'').trim().slice(0,200)});}" +
                "return out;})()"
        const val SNAPSHOT_WIDTH_PX: Int = 256

        /**
         * Desktop-mode user agent (a desktop Chrome UA — the same shape
         * browsers send for "desktop site"). The original UA is saved
         * per tab and restored when desktop mode turns off.
         */
        const val DESKTOP_USER_AGENT: String =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
