package com.dreamsofts.neodm.fulguris.sw

import android.content.Context
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Testable seams for [DirectContext] (all have safe production
 * defaults). The factories let tests run the `onScope` decision
 * table without a real WebView.
 */
data class DirectContextDeps(
    /** The context the hidden WebView is created in (the tab WebView's context). */
    val context: Context?,
    /** The main WebView's user agent (the hidden WebView mirrors it). */
    val userAgent: String?,
    /** Third-party cookies mirror the main WebView. */
    val thirdPartyCookies: Boolean,
    /** Creates the hidden WebView (default: a real one, configured below). */
    val webViewFactory: ((Context?) -> WebView?)? = null,
    /** Creates + installs the hidden bridge (default: a real bridge on the hidden WebView). */
    val bridgeFactory: ((WebView) -> ServiceWorkerDownloadBridge)? = null,
)

/**
 * The hidden-WebView context (spec 025 Batch E, §4 — 1DM's
 * `DirectContext`): when a prepare has no document yet, or the
 * target origin differs from the current document's, the
 * download is prepared here instead. A hidden WebView (JS on,
 * same UA as main, `LOAD_NO_CACHE`, file/content access off,
 * third-party cookies mirroring main) loads a synthetic
 * bootstrap page in the target origin; once the page's service
 * worker scope is known ([onScope]), the prepare is issued on
 * the hidden bridge, whose `ready` hands the [Prepared] to the
 * original caller.
 *
 * The hidden WebView is never attached to a window and never
 * shows anything: it only ever loads the bootstrap page (its
 * client 418s anything else), and any download it starts closes
 * the context. The context closes itself when the download is
 * ready (the `Prepared` owns the stream from then on — its
 * close destroys this context), when the prepare deadline (8 s)
 * expires, or when the page errors / its renderer dies.
 */
class DirectContext(
    private val parentBridge: ServiceWorkerDownloadBridge,
    private val pending: SwPendingPrepare,
    private val bridgeDeps: SwBridgeDeps,
    private val deps: DirectContextDeps,
) : SwContextOwner {

    /** The bootstrap id (also the context page's meta content and the `scope` command's id). */
    val id: String = bridgeDeps.randomUuid()

    /** True once closed (closed contexts never prepare again). */
    val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True while the hidden bridge's prepare is in flight. */
    @Volatile
    var preparing: Boolean = false
        private set

    /** True once the bootstrap was moved to the worker's scope. */
    @Volatile
    var moved: Boolean = false
        private set

    /** The hidden page's document id (from its `hello`). */
    @Volatile
    var document: String? = null
        private set

    /** The bootstrap URL currently loaded (null until [loadDocument]). */
    @Volatile
    var currentBootstrapUrl: String? = null
        private set

    /** The hidden WebView (null until [start] creates it). */
    var hiddenWebView: WebView? = null
        private set

    /** The hidden bridge (null until [start] installs it). */
    var hiddenBridge: ServiceWorkerDownloadBridge? = null
        private set

    /** The document the `scope` command was last sent for (prevents re-sending it). */
    private var lastScopeDocument: String? = null

    /** True once the bootstrap page finished loading. */
    private var pageFinished: Boolean = false

    /** The 8 s prepare deadline, posted when [preparing] starts. */
    private var prepareTimeout: SwCancellable? = null

    /** The client on the hidden WebView (exposed for tests). */
    val client: WebViewClient = DirectContextClient()

    /**
     * Starts the context: creates the hidden WebView (JS on, same
     * UA, `LOAD_NO_CACHE`, file/content access off, third-party
     * cookies mirroring main), installs a bridge on it (whose
     * context owner is this context), and loads the bootstrap page
     * in the target origin. Any failure closes the context (fall
     * back — the caller tries the normal download path).
     */
    fun start() {
        if (closed.get()) return
        val context = deps.context
        val view = deps.webViewFactory?.invoke(context) ?: createHiddenWebView(context) ?: run {
            close()
            return
        }
        hiddenWebView = view
        val bridge = deps.bridgeFactory?.invoke(view)
            ?: ServiceWorkerDownloadBridge(bridgeDeps).also { it.install(view) }
        bridge.contextOwner = this
        bridge.onDocumentChanged = { doc ->
            document = doc
            maybeSendScope()
        }
        hiddenBridge = bridge
        // The bootstrap loads at the BARE origin (`bareOriginOf`):
        // the worker's scope is bare too, and `onScope` compares
        // the bootstrap URL against it by prefix — a port-carrying
        // base (`originOf`) would never match.
        val originRoot = ServiceWorkerDownloadBridge.bareOriginOf(pending.url) ?: run {
            close()
            return
        }
        loadDocument(originRoot)
    }

    /** Creates + configures the hidden WebView (null when there is no context). */
    private fun createHiddenWebView(context: Context?): WebView? {
        if (context == null) return null
        return WebView(context).apply {
            settings.javaScriptEnabled = true
            deps.userAgent?.let { settings.userAgentString = it }
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = client
            setDownloadListener(DownloadListener { _, _, _, _, _ -> close() })
            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, deps.thirdPartyCookies)
            }
        }
    }

    /**
     * Loads the bootstrap page: `base + <context path> + id`,
     * where `base` is the target origin for the first load and
     * the worker's scope URL for a move ([onScope]). The
     * synthetic HTML is stored in the hidden bridge's context
     * pages, so its [ServiceWorkerDownloadBridge.interceptProbe]
     * serves it (200); anything else the hidden WebView asks for
     * is 418.
     */
    fun loadDocument(base: String) {
        val bridge = hiddenBridge ?: run {
            close()
            return
        }
        val bootstrapUrl = base + bridge.contextPath + id
        bridge.putContextPage(id, bridge.contextPageHtml(id))
        currentBootstrapUrl = bootstrapUrl
        pageFinished = false
        hiddenWebView?.loadUrl(bootstrapUrl)
    }

    /**
     * The worker scope for the hidden page (spec 025 Batch E, §4):
     * closed / already preparing / document mismatch → return;
     * empty scope, the bootstrap URL not starting with the scope,
     * or an origin mismatch → close; the bootstrap URL starts
     * with the scope → if the bridge is not controlled → close,
     * else `preparing = true` + `bridge.prepare(...)` (the 8 s
     * prepare deadline bounds it); else if not moved → move +
     * `loadDocument(scope)`; else close.
     */
    override fun onScope(scope: String) {
        if (closed.get() || preparing) return
        val bridge = hiddenBridge ?: return
        val doc = document
        if (doc == null || doc != bridge.document) return
        if (scope.isEmpty()) {
            close()
            return
        }
        val bootstrap = currentBootstrapUrl
        if (bootstrap == null || !bootstrap.startsWith(scope)) {
            // Not in scope yet — but only if the scope belongs to
            // our origin may the bootstrap move there.
            val scopeOrigin = ServiceWorkerDownloadBridge.originOf(scope)
            val targetOrigin = ServiceWorkerDownloadBridge.originOf(pending.url)
            if (scopeOrigin == null || scopeOrigin != targetOrigin) {
                close()
                return
            }
            if (!moved) {
                moved = true
                loadDocument(scope)
                return
            }
            close()
            return
        }
        if (!bridge.controlled) {
            close()
            return
        }
        preparing = true
        prepareTimeout?.cancel()
        prepareTimeout = bridgeDeps.timeoutScheduler.schedule(
            ServiceWorkerDownloadBridge.PREPARE_TIMEOUT_MS,
        ) {
            if (!closed.get()) close()
        }
        val wrappedOnReady: (ServiceWorkerDownloadBridge.Prepared) -> Unit = { prepared ->
            prepareTimeout?.cancel()
            prepareTimeout = null
            prepared.onClosed = { close() }
            pending.onReady(prepared)
        }
        bridge.prepare(pending.url, pending.mime, pending.disposition, pending.expectedLength, wrappedOnReady)
    }

    /** Sends the `scope` command when the page finished AND its document is known (once per document). */
    fun maybeSendScope() {
        val bridge = hiddenBridge ?: return
        val doc = document ?: return
        if (!pageFinished) return
        if (doc == lastScopeDocument) return
        lastScopeDocument = doc
        bridge.command(id, "scope", ServiceWorkerDownloadBridge.SEQUENCE_NONE)
    }

    /** The renderer died: close the context (fall back). Returns true (the crash is handled). */
    fun onRendererGone(): Boolean {
        close()
        return true
    }

    /** Closes the context: cancels the prepare timeout, destroys the hidden WebView, forgets itself. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        prepareTimeout?.cancel()
        prepareTimeout = null
        hiddenBridge?.destroy()
        hiddenBridge = null
        hiddenWebView?.let { view ->
            runCatching { view.destroy() }
        }
        hiddenWebView = null
        parentBridge.onDirectContextFinished(this)
    }

    /** The hidden WebView's client (a sealed context: only the bootstrap page loads). */
    inner class DirectContextClient : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
            if (url == currentBootstrapUrl) {
                pageFinished = true
                maybeSendScope()
            }
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: android.webkit.WebResourceError?,
        ) {
            close()
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail): Boolean =
            onRendererGone()

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val bridge = hiddenBridge ?: return null
            return bridge.interceptProbe(request) ?: bridge.blockedProbe()
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
            // Only the bootstrap URL may load here; anything else is swallowed.
            return request.url.toString() != currentBootstrapUrl
        }
    }
}
