package com.dreamsofts.neodm.fulguris.sw

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewCompat.WebMessageListener
import androidx.webkit.WebViewFeature
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.function.BooleanSupplier
import java.util.function.IntConsumer

/**
 * A cancellable delayed task (the bridge's 8 s prepare timeout).
 * Production posts on the main looper; tests use a manual fake.
 * A `fun interface` so callers can build one from a lambda.
 */
fun interface SwCancellable {
    fun cancel()
}

/** Schedules a delayed task. Production posts on the main looper. */
interface SwTimeoutScheduler {
    fun schedule(delayMs: Long, task: () -> Unit): SwCancellable
}

/** The production [SwTimeoutScheduler]: `Handler` on the main looper. */
class HandlerSwTimeoutScheduler : SwTimeoutScheduler {
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun schedule(delayMs: Long, task: () -> Unit): SwCancellable {
        val runnable = Runnable { task() }
        handler.postDelayed(runnable, delayMs)
        return SwCancellable { handler.removeCallbacks(runnable) }
    }
}

/**
 * The owner of a bridge's `scope` messages (spec 025 Batch E, §4):
 * a [DirectContext] receives the active service-worker scope of
 * its hidden WebView and decides whether to prepare there, move,
 * or close. The main (tab) bridge has no context owner — a `scope`
 * message there is ignored.
 */
interface SwContextOwner {
    fun onScope(scope: String)
}

/**
 * Testable seams for [ServiceWorkerDownloadBridge] (all have safe
 * production defaults, in the Batch D `JsBridgeDeps` pattern).
 */
data class SwBridgeDeps(
    /** Clock for the prepare deadline (default: wall clock). */
    val clock: () -> Long = { System.currentTimeMillis() },
    /** Random UUIDs, dashless (default: real UUIDs). */
    val randomUuid: () -> String = { UUID.randomUUID().toString().replace("-", "") },
    /** WebView feature check (default: `WebViewFeature.isFeatureSupported`). */
    val featureSupported: (String) -> Boolean = { WebViewFeature.isFeatureSupported(it) },
    /** Binary (`ArrayBuffer`) chunks (default: the WebView supports them). */
    val binarySupported: Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER),
    /** Main-thread check (default: the current looper is the main looper). */
    val isMainThread: () -> Boolean = { Looper.myLooper() == Looper.getMainLooper() },
    /** Runs a task on the main thread (default: main-looper `Handler`). */
    val mainThreadRunner: (Runnable) -> Unit = { Handler(Looper.getMainLooper()).post(it) },
    /** Sets the process-wide service-worker client (default: `ServiceWorkerControllerCompat.getInstance()`). */
    val setServiceWorkerClient: (ServiceWorkerClientCompat) -> Unit =
        { ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(it) },
    /** Registers the page-side message listener (default: `WebViewCompat.addWebMessageListener`). */
    val addWebMessageListener: (WebView, String, Set<String>, WebMessageListener) -> Unit =
        { view, name, origins, listener ->
            WebViewCompat.addWebMessageListener(view, name, origins, listener)
        },
    /** Removes the page-side message listener (default: `WebViewCompat.removeWebMessageListener`). */
    val removeWebMessageListener: (WebView, String) -> Unit =
        { view, name -> WebViewCompat.removeWebMessageListener(view, name) },
    /** Installs the page-side script (default: `WebViewCompat.addDocumentStartJavaScript`). */
    val addDocumentStartScript: (WebView, String, Set<String>) -> ScriptHandler? =
        { view, script, origins -> WebViewCompat.addDocumentStartJavaScript(view, script, origins) },
    /** Removes the page-side script (default: `ScriptHandler.remove()`). */
    val removeDocumentStartScript: (ScriptHandler) -> Unit = { it.remove() },
    /** The 8 s prepare timeout (default: main-looper `Handler`). */
    val timeoutScheduler: SwTimeoutScheduler = HandlerSwTimeoutScheduler(),
    /**
     * Reports a bridge event for the phone Debug log (owner order
     * 2026-12-05 — "advanced logs in the APK"): a non-String
     * message must be visible in the Debug-logs export, not just
     * logcat — the export reads NeoLog, never FulgurisLog. The app
     * host wires this to NeoLog via `FulgurisHost.onSwBridgeMessage`
     * (WebPageTab passes it in when it builds the bridge); the
     * default is a no-op, so logcat-only builds and unit tests are
     * unaffected. The bridge wraps every call in runCatching, so a
     * throwing handler can never break the bridge. The [detail] is
     * one preformatted line (payload type + decision, never a
     * payload, never a full URL).
     */
    val onBridgeEvent: (String) -> Unit = {},
    /**
     * Runs a script in the page (default: no-op — the bridge is
     * constructed without a WebView in tests; [ServiceWorkerDownloadBridge.install]
     * supplies the real one). [ServiceWorkerDownloadBridge.command]
     * routes through [mainThreadRunner], so this is always called
     * on the main thread.
     */
    val evaluateJavascript: (String) -> Unit = {},
    /**
     * Builds the hidden-WebView context for a prepare that has no
     * document yet (default: the real [DirectContext]).
     * `null` = build the real one. Tests pass a fake that records
     * the call.
     */
    val directContextFactory: ((ServiceWorkerDownloadBridge, SwPendingPrepare) -> DirectContext)? = null,
)

/**
 * A pending prepare (spec 025 Batch E, §4): the arguments
 * [ServiceWorkerDownloadBridge.prepare] was called with, kept so
 * the context path ([ServiceWorkerDownloadBridge.prepareInContext])
 * can re-issue the same prepare once the hidden WebView's scope
 * is known. The `onReady` callback fires only when the `ready`
 * message validates — a failed prepare never calls it (the
 * caller falls back to the normal download path).
 */
data class SwPendingPrepare(
    val url: String,
    val mime: String?,
    val disposition: String?,
    val expectedLength: Long,
    val onReady: (ServiceWorkerDownloadBridge.Prepared) -> Unit,
)

/** One chunk off the page-side stream (text = base64, binary = raw bytes). */
sealed interface SwChunk {
    val end: Boolean

    /** A base64 text chunk (`data` is the base64 body, `""` for the end chunk). */
    data class Text(val base64: String, override val end: Boolean) : SwChunk

    /** A binary `ArrayBuffer` chunk (raw bytes, never empty except by protocol error). */
    data class Binary(val bytes: ByteArray, override val end: Boolean) : SwChunk {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Binary) return false
            return end == other.end && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * end.hashCode() + bytes.contentHashCode()
    }
}

/**
 * The service-worker download bridge (spec 025 Batch E, §4 — 1DM's
 * `ServiceWorkerDownloadBridge`, re-implemented clean-room).
 *
 * A service worker can serve a file the WebView's network stack
 * never sees — the pipeline's `shouldInterceptRequest` cannot
 * capture it, and neither can the document-start scripts. The
 * bridge closes that gap: a document-start script
 * ([ServiceWorkerDownloadJs]) running in the page fetches the URL
 * *through* the worker (with a probe header that lets the native
 * side tell "the worker served it" from "it fell through") and
 * streams the body back in 32 KiB chunks — as base64 text, or as
 * binary `ArrayBuffer`s when the WebView supports them — to a
 * [Prepared] the download hand-off (Batch G1) drains with
 * [Prepared.writeTo].
 *
 * The bridge is installed once per tab WebView
 * ([com.dreamsofts.neodm.fulguris.view.WebPageTab] calls
 * [install] at the end of `createWebView`, next to the Batch D
 * document-start install). Its [interceptProbe] is pipeline step
 * 1 ([com.dreamsofts.neodm.fulguris.pipeline.RequestPipeline] —
 * the client passes it the tab's bridge, read live), and the
 * global `ServiceWorkerClientCompat` (one per app — see
 * [SwProbeRouter]) delegates to it too, so probe-header requests
 * that reach the worker layer are answered the same way.
 *
 * Failure behaviour (must match 1DM): any validation failure
 * closes the prepared download and falls back — never a partial
 * file, never a silent success. A `writeTo` timeout or length
 * mismatch is an [IOException] with the exact message below,
 * which Batch G1 surfaces on the download row as the error
 * reason (`DownloadSummary.errorReason`).
 */
class ServiceWorkerDownloadBridge(
    private val deps: SwBridgeDeps = SwBridgeDeps(),
) {

    // -- Install state ------------------------------------------------------

    /** The WebView this bridge is installed on (null until [install]). */
    @Volatile
    var installedWebView: WebView? = null
        private set

    /** True once [install] succeeded (all four feature flags present). */
    @Volatile
    var isInstalled: Boolean = false
        private set

    /** The probe header name for this install (`X-NDM-SW-<uuid>`, no dashes). */
    @Volatile
    var probeHeader: String = ""
        private set

    /** The context path for this install (`/__ndm_worker_context_<uuid>/`). */
    @Volatile
    var contextPath: String = ""
        private set

    /** The `WebMessageListener` name (`__ndmWorker_<uuid>`). */
    @Volatile
    var listenerName: String = ""
        private set

    /** The command function name (`__ndmWorkerCmd_<uuid>`). */
    @Volatile
    var commandName: String = ""
        private set

    /** The installed document-start script handler (removed in [destroy]). */
    private var scriptHandler: androidx.webkit.ScriptHandler? = null

    // -- Page state (from `hello`) -------------------------------------------

    /** The page's document id (4 random `Uint32`s, from `hello`). Null until the first `hello`. */
    @Volatile
    var document: String? = null
        private set

    /** The page's origin (from `hello`). Null until the first `hello`. */
    @Volatile
    var origin: String? = null
        private set

    /** Whether the page is controlled by a service worker (from `hello`). */
    @Volatile
    var controlled: Boolean = false
        private set

    /** Called when `hello` sets a (new) document id. The [DirectContext] uses it to send `scope`. */
    var onDocumentChanged: ((String) -> Unit)? = null

    /** The owner of `scope` messages (a [DirectContext]; null on a tab bridge). */
    var contextOwner: SwContextOwner? = null

    /** The active prepared downloads, by id (guarded by [activeLock]). */
    private val activeLock = Any()
    private val activePrepared = mutableMapOf<String, Prepared>()

    /** The synthetic context pages, by bootstrap id (guarded by [activeLock]). */
    private val contextPages = mutableMapOf<String, String>()

    /** The hidden-WebView context for a prepare with no document yet (null when none). */
    @Volatile
    var directContext: DirectContext? = null
        private set

    // -- Install / destroy ----------------------------------------------------

    /**
     * Installs the bridge on [webView] (spec 025 Batch E, §4).
     * Requires ALL FOUR WebView feature flags —
     * `SERVICE_WORKER_BASIC_USAGE`,
     * `SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST`, `WEB_MESSAGE_LISTENER`,
     * `DOCUMENT_START_SCRIPT` — any missing → no bridge (returns
     * false, nothing installed). On success: computes the
     * per-install probe header / context path / listener + command
     * names, registers with the shared [SwProbeRouter] (the global
     * `ServiceWorkerClientCompat` delegates to it), sets the
     * `ServiceWorkerClientCompat` on the `ServiceWorkerControllerCompat`, adds
     * the `WebMessageListener`, and injects the page script as a
     * document-start script with the two placeholder names
     * replaced. Returns true when installed.
     */
    fun install(webView: WebView): Boolean {
        if (isInstalled) return true
        val supported = deps.featureSupported
        if (!supported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) ||
            !supported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST) ||
            !supported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !supported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            FulgurisLog.w("SW bridge: a required WebView feature is missing — no bridge installed")
            return false
        }
        val uuid = deps.randomUuid()
        probeHeader = PROBE_HEADER_PREFIX + uuid
        contextPath = CONTEXT_PATH_PREFIX + uuid + "/"
        listenerName = LISTENER_PREFIX + uuid
        commandName = COMMAND_PREFIX + uuid
        installedWebView = webView
        SwProbeRouter.register(this)
        runCatching {
            deps.setServiceWorkerClient(SwRouterClient())
        }.onFailure {
            // The controller is a singleton: another tab may have
            // set it already (same router — harmless), or the
            // WebView may not support it at runtime despite the
            // feature flag. Either way the pipeline's step 1 still
            // probes; the worker layer just cannot.
            FulgurisLog.w("SW bridge: could not set the ServiceWorkerClient: ${it.message}")
        }
        // The payload type decides which accessor may be read
        // (1DM's lambda$install$0 dispatches on the message's type
        // field the same way — see DECOMPILE.md §3): getData()
        // throws unless the type is STRING and getArrayBuffer()
        // throws unless it is ARRAY_BUFFER — the old code read both
        // unguarded, so the first ArrayBuffer message killed the
        // app (phone log 2026-12-05 10:07:36, google.com).
        // getType() never throws, so it is the only safe first
        // read. The whole callback is also wrapped: a malformed
        // message from any page must never kill the app again.
        val listener = WebMessageListener { _, message, sourceOrigin, isMainFrame, _ ->
            try {
                when (message.type) {
                    WebMessageCompat.TYPE_STRING ->
                        onPostMessage(message.data, null, sourceOrigin.toString(), isMainFrame)
                    WebMessageCompat.TYPE_ARRAY_BUFFER ->
                        onPostMessage(null, message.arrayBuffer, sourceOrigin.toString(), isMainFrame)
                    else -> logBridgeEvent(
                        "type=unknown(${message.type}) decision=ignored-unknown-type " +
                            "mainFrame=$isMainFrame origin=${originHostOf(sourceOrigin.toString())}",
                    )
                }
            } catch (t: Throwable) {
                // The backstop: whatever the page sent (or whatever
                // the platform handed us), swallow it and log — the
                // main thread must never die here.
                logBridgeEvent(
                    "decision=ignored-after-error " +
                        "error=${t.javaClass.simpleName}: ${t.message?.take(120)}",
                )
            }
        }
        runCatching {
            deps.addWebMessageListener(webView, listenerName, setOf("*"), listener)
        }.onFailure {
            FulgurisLog.w("SW bridge: could not add the WebMessageListener: ${it.message}")
            SwProbeRouter.unregister(this)
            installedWebView = null
            return false
        }
        val script = ServiceWorkerDownloadJs.withNames(listenerName, commandName)
        scriptHandler = runCatching {
            deps.addDocumentStartScript(webView, script, setOf("*"))
        }.onFailure {
            FulgurisLog.w("SW bridge: could not add the document-start script: ${it.message}")
            runCatching { deps.removeWebMessageListener(webView, listenerName) }
            SwProbeRouter.unregister(this)
            installedWebView = null
            return false
        }.getOrNull()
        if (scriptHandler == null) {
            // The platform refused the script without throwing (a
            // null handler) — same unwind as a thrown failure, or
            // the bridge would report installed with no page script.
            FulgurisLog.w("SW bridge: the document-start script was refused (null handler)")
            runCatching { deps.removeWebMessageListener(webView, listenerName) }
            SwProbeRouter.unregister(this)
            installedWebView = null
            return false
        }
        isInstalled = true
        return true
    }

    /**
     * Destroys the bridge (spec 025 Batch E, §4): cancels the
     * document (closes the [DirectContext]), removes the
     * document-start script and the `WebMessageListener`,
     * unregisters from [SwProbeRouter], and closes every active
     * prepared download. Called from the tab's `destroyWebView`.
     */
    fun destroy() {
        cancelDocument()
        scriptHandler?.let { runCatching { deps.removeDocumentStartScript(it) } }
        scriptHandler = null
        installedWebView?.let { view ->
            runCatching { deps.removeWebMessageListener(view, listenerName) }
        }
        installedWebView = null
        SwProbeRouter.unregister(this)
        synchronized(activeLock) {
            activePrepared.values.toList().forEach { it.close() }
            activePrepared.clear()
            contextPages.clear()
        }
        isInstalled = false
    }

    // -- Probe (pipeline step 1) ----------------------------------------------

    /**
     * The probe (spec 025 Batch E, §4 — pipeline step 1): a request
     * whose URL contains this install's [contextPath] is a context
     * page — serve the synthetic page from [contextPages] (200,
     * `text/html`, `Cache-Control: no-store`) or [blockedProbe]
     * (418) when the id is unknown; any request carrying the probe
     * header is [blockedProbe] (the worker did not serve it — it
     * fell through to the app, so the page must fall back);
     * anything else passes through (null).
     */
    fun interceptProbe(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (contextPath.isNotEmpty() && contextPath in url) {
            val id = url.substringAfter(contextPath)
                .substringBefore("/")
                .substringBefore("?")
                .substringBefore("#")
            val html = synchronized(activeLock) { contextPages[id] }
            if (html != null) return contextPageResponse(html)
            return blockedProbe()
        }
        if (probeHeader.isNotEmpty()) {
            for ((name, _) in request.requestHeaders) {
                if (name.equals(probeHeader, ignoreCase = true)) return blockedProbe()
            }
        }
        return null
    }

    /** The 418 probe response: "Browser download probe", empty body, `no-store`. */
    fun blockedProbe(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        418,
        "Browser download probe",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(ByteArray(0)),
    )

    /** A synthetic context page (200, `text/html`, `no-store`). */
    fun contextPageResponse(html: String): WebResourceResponse = WebResourceResponse(
        "text/html",
        "utf-8",
        200,
        "OK",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
    )

    /**
     * Stores a synthetic context page for [id] (the
     * [DirectContext] bootstrap page). Served by [interceptProbe]
     * while the id is known.
     */
    fun putContextPage(id: String, html: String) {
        synchronized(activeLock) { contextPages[id] = html }
    }

    /** The synthetic context-page HTML for [id] (`<title>NeoDM download</title>` + the meta marker). */
    fun contextPageHtml(id: String): String =
        "<!DOCTYPE html><html><head><title>NeoDM download</title>" +
            "<meta name=\"${ServiceWorkerDownloadJs.META_NAME}\" content=\"$id\">" +
            "</head><body></body></html>"

    // -- Prepare ---------------------------------------------------------------

    /** Active prepared downloads + active direct contexts (the `MAX_OPEN_DOWNLOADS` budget). */
    fun activeCount(): Int = synchronized(activeLock) {
        activePrepared.size + if (directContext != null) 1 else 0
    }

    /**
     * Starts a service-worker download (spec 025 Batch E, §4):
     * the origin check (`originOf`: http/https, no userInfo, port
     * defaulted 443/80, lowercase scheme+host); the deadline is
     * now + [PREPARE_TIMEOUT_MS]; no document yet or the origin
     * differs from the current document's → [prepareInContext];
     * otherwise a [Prepared] is created (id UUID, 1-slot queue,
     * atomics), the 8 s timeout is posted, and the `prepare`
     * command is sent to the page (`{operation:"prepare", id,
     * document, sequence:-1, url, header:PROBE_HEADER, binary}`).
     * The [onReady] callback fires only when the `ready` message
     * validates — a failed prepare never calls it (the caller
     * falls back to the normal download path). At most
     * [MAX_OPEN_DOWNLOADS] contexts + downloads may be open; past
     * that the prepare is refused silently (fall back).
     */
    fun prepare(
        url: String,
        mime: String?,
        disposition: String?,
        expectedLength: Long,
        onReady: (Prepared) -> Unit,
    ) {
        val origin = originOf(url) ?: return
        if (activeCount() >= MAX_OPEN_DOWNLOADS) return
        val pending = SwPendingPrepare(url, mime, disposition, expectedLength, onReady)
        // The page's `hello` sends `location.origin` (bare — no
        // default port), while `originOf` always carries the port:
        // compare the two origins in their normalized form, or
        // every prepare would nest into a DirectContext even when
        // the document is right here.
        val currentOrigin = this.origin?.let { originOf(it) }
        if (document == null || origin != currentOrigin) {
            prepareInContext(pending)
            return
        }
        val prepared = Prepared(
            id = deps.randomUuid(),
            url = url,
            mime = mime,
            disposition = disposition,
            expectedLength = expectedLength,
            onReady = onReady,
            bridge = this,
        )
        synchronized(activeLock) { activePrepared[prepared.id] = prepared }
        prepared.postTimeout()
        command(prepared.id, "prepare", SEQUENCE_NONE, url = url, header = probeHeader, binary = deps.binarySupported)
    }

    /**
     * The context path (spec 025 Batch E, §4): no document yet, or
     * the target origin differs from the current document's — the
     * download is prepared in a hidden [DirectContext] instead,
     * which loads the bootstrap page in the target origin and
     * prepares there once its scope is known. At most one direct
     * context per bridge; a second prepare while one is active is
     * refused (fall back).
     */
    fun prepareInContext(pending: SwPendingPrepare) {
        if (directContext != null) return
        val mainView = installedWebView
        val context = deps.directContextFactory?.invoke(this, pending)
            ?: DirectContext(
                parentBridge = this,
                pending = pending,
                bridgeDeps = deps,
                deps = DirectContextDeps(
                    context = mainView?.context,
                    userAgent = mainView?.settings?.userAgentString,
                    // Third-party cookies mirror the main WebView
                    // (Batch D pattern: `acceptThirdPartyCookies`
                    // is the getter; `true` when unreadable).
                    thirdPartyCookies = runCatching {
                        mainView?.let { CookieManager.getInstance().acceptThirdPartyCookies(it) }
                    }.getOrNull() ?: true,
                ),
            )
        directContext = context
        context.start()
    }

    /** Called by a [DirectContext] when it finishes (closed or prepared): forget it. */
    fun onDirectContextFinished(context: DirectContext) {
        if (directContext === context) directContext = null
    }

    // -- Command (Kotlin → page) ----------------------------------------------

    /**
     * Sends a command to the page's command object (spec 025 Batch
     * E, §4): `evaluateJavascript("window[<commandName>]({operation,
     * id, document, sequence[, url, header, binary]})")`. On
     * exception the prepared download with [id] is closed — except
     * for `release`, which is already the close path.
     */
    fun command(
        id: String,
        op: String,
        sequence: Int,
        url: String? = null,
        header: String? = null,
        binary: Boolean? = null,
    ) {
        val payload = JSONObject().apply {
            put("operation", op)
            put("id", id)
            put("document", document)
            put("sequence", sequence)
            if (url != null) put("url", url)
            if (header != null) put("header", header)
            if (binary != null) put("binary", binary)
        }
        val script = "window[$commandName]($payload)"
        val run = Runnable {
            try {
                deps.evaluateJavascript(script)
            } catch (t: Throwable) {
                // Any failure (not just Exception — an Error here
                // used to escape onto the main thread) closes the
                // prepared download, except for `release`.
                if (op != "release") closePrepared(id)
            }
        }
        if (deps.isMainThread()) {
            run.run()
        } else {
            deps.mainThreadRunner(run)
        }
    }

    /** Sends a `pull` for [prepared] at [sequence] (the [Prepared.writeTo] loop). */
    fun pull(prepared: Prepared, sequence: Int) {
        command(prepared.id, "pull", sequence)
    }

    /** Sends a `release` for [prepared] (best-effort — never closes on failure). */
    fun release(prepared: Prepared) {
        command(prepared.id, "release", SEQUENCE_NONE)
    }

    // -- Receive (page → Kotlin) ------------------------------------------------

    /**
     * Logs a bridge event twice: to logcat ([FulgurisLog]) and to
     * the host's Debug log ([SwBridgeDeps.onBridgeEvent] — NeoLog
     * once WebPageTab wires it, so the line survives in the phone
     * Debug-logs export). [detail] is a single preformatted line
     * (payload type + decision, never a payload, never a full
     * URL). Never throws (both sinks are runCatching-guarded).
     */
    private fun logBridgeEvent(detail: String) {
        FulgurisLog.w("SW bridge: $detail")
        runCatching { deps.onBridgeEvent(detail) }
    }

    /** The host of an origin string ("-" when unknown) — never a full URL. */
    private fun originHostOf(origin: String?): String =
        runCatching { origin?.let { Uri.parse(it).host } }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "-"

    /**
     * A message posted by the page (called by the
     * `WebMessageListener`). Binary (`ArrayBuffer`) messages carry
     * chunks; text messages are JSON. Messages from a subframe are
     * ignored (the script installs on the top window only), as are
     * messages whose origin does not match the current document's.
     * Every non-String message is logged with its decision (owner
     * order 2026-12-05): a stray `ArrayBuffer` must show up in the
     * Debug log instead of crashing the app.
     */
    fun onPostMessage(data: String?, arrayBuffer: ByteArray?, sourceOrigin: String?, isMainFrame: Boolean) {
        if (!isMainFrame) {
            if (arrayBuffer != null) {
                logBridgeEvent(
                    "type=arraybuffer size=${arrayBuffer.size} decision=ignored-subframe " +
                        "origin=${originHostOf(sourceOrigin)}",
                )
            }
            return
        }
        val currentOrigin = origin
        if (currentOrigin != null && sourceOrigin != null && sourceOrigin != currentOrigin) {
            if (arrayBuffer != null) {
                logBridgeEvent(
                    "type=arraybuffer size=${arrayBuffer.size} decision=ignored-origin-mismatch " +
                        "origin=${originHostOf(sourceOrigin)}",
                )
            }
            return
        }
        if (arrayBuffer != null) {
            receiveBinary(arrayBuffer)
        } else if (data != null) {
            receiveText(data)
        }
    }

    /** Parses + routes a text (JSON) message. Unknown kinds and malformed JSON are ignored. */
    fun receiveText(json: String) {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
        val kind = obj.optString("kind", "")
        val doc = obj.optString("document", "")
        // Every message carries the page's document id: it must be
        // non-empty and ≤ 128 chars. A `hello` is the document-change
        // signal itself — it is exempt from the match check below
        // (otherwise a navigation to a new document could never be
        // reported); `receiveHello` cancels the old context.
        if (doc.isEmpty() || doc.length > MAX_DOCUMENT_LENGTH) return
        if (kind == "hello") {
            receiveHello(doc, obj.optString("origin", ""), obj.optBoolean("controlled", false))
            return
        }
        // Any other message must match the known document (a stale
        // page, or a page that is not ours, is ignored).
        val currentDocument = document
        if (currentDocument != null && doc != currentDocument) return
        when (kind) {
            "scope" -> contextOwner?.onScope(obj.optString("scope", ""))
            "gone" -> {
                cancelDocument()
                resetDocument()
            }
            "ready" -> receiveReady(obj)
            "context" -> receiveContext(obj)
            "fallback", "error" -> closePrepared(obj.optString("id", ""))
            "chunk" -> receiveChunk(obj)
            else -> Unit
        }
    }

    /** Parses + routes a binary (`ArrayBuffer`) chunk message. Every outcome is logged (type + decision). */
    fun receiveBinary(buffer: ByteArray) {
        val parsed = parseBinaryChunk(buffer)
        if (parsed == null) {
            logBridgeEvent("type=arraybuffer size=${buffer.size} decision=ignored-malformed")
            return
        }
        val (header, payload) = parsed
        val id = header.optString("id", "")
        // The log id is truncated: a crafted header could carry a
        // ~500-char id, and the log line must stay one short line.
        // The lookup below uses the full id (unchanged behaviour).
        val logId = id.take(36)
        val doc = header.optString("document", "")
        if (doc.isEmpty() || doc.length > MAX_DOCUMENT_LENGTH) {
            logBridgeEvent("type=arraybuffer size=${buffer.size} decision=ignored-bad-document id=$logId")
            return
        }
        val currentDocument = document
        if (currentDocument != null && doc != currentDocument) {
            logBridgeEvent("type=arraybuffer size=${buffer.size} decision=ignored-document-mismatch id=$logId")
            return
        }
        val prepared = preparedById(id)
        if (prepared == null) {
            logBridgeEvent("type=arraybuffer size=${buffer.size} decision=ignored-no-prepared-download id=$logId")
            return
        }
        val sequence = header.optInt("sequence", SEQUENCE_NONE)
        val end = header.optBoolean("end", false)
        prepared.receiveChunk(
            sequence = sequence,
            end = end,
            chunk = SwChunk.Binary(payload, end),
        )
        logBridgeEvent(
            "type=arraybuffer size=${buffer.size} decision=chunk-offered " +
                "id=$logId seq=$sequence end=$end bytes=${payload.size}",
        )
    }

    /**
     * Parses a binary chunk message: 4-byte big-endian header
     * length (1–512, < total−4), JSON header, ≤ 32768 bytes
     * payload; total ≤ 33284 bytes. Returns the (header, payload)
     * pair, or null when the shape is invalid.
     */
    fun parseBinaryChunk(buffer: ByteArray): Pair<JSONObject, ByteArray>? {
        if (buffer.size < 4 + 1) return null
        if (buffer.size > MAX_BINARY_MESSAGE_BYTES) return null
        val headerLength = ((buffer[0].toInt() and 0xFF) shl 24) or
            ((buffer[1].toInt() and 0xFF) shl 16) or
            ((buffer[2].toInt() and 0xFF) shl 8) or
            (buffer[3].toInt() and 0xFF)
        if (headerLength < 1 || headerLength > MAX_CHUNK_HEADER) return null
        if (headerLength >= buffer.size - 4) return null
        val header = runCatching {
            JSONObject(String(buffer, 4, headerLength, Charsets.UTF_8))
        }.getOrNull() ?: return null
        val payload = buffer.copyOfRange(4 + headerLength, buffer.size)
        if (payload.size > CHUNK_BYTES) return null
        return header to payload
    }

    /** `hello`: sets document/origin/`controlled`; a changed document cancels the current context. */
    fun receiveHello(doc: String, origin: String, controlled: Boolean) {
        val changed = (document != null && document != doc) || (this.origin != null && this.origin != origin)
        if (changed) cancelDocument()
        document = doc
        this.origin = origin
        this.controlled = controlled
        // A throwing document listener must not kill the message
        // path (the hello itself is already applied above).
        runCatching { onDocumentChanged?.invoke(doc) }
            .onFailure { FulgurisLog.w("SW bridge: onDocumentChanged threw: ${it.javaClass.simpleName}") }
    }

    /** `ready`: validates the prepared download, then fires its callback. Any failure closes it. */
    fun receiveReady(obj: JSONObject) {
        val id = obj.optString("id", "")
        val prepared = preparedById(id) ?: return
        val url = obj.optString("url", "")
        val status = obj.optInt("status", -1)
        val redirected = obj.optBoolean("redirected", true)
        val mime = obj.optString("mime", "")
        val disposition = obj.optString("disposition", "")
        val length = obj.optLong("length", -1L)
        val valid = url == prepared.url &&
            status == 200 &&
            !redirected &&
            mimeMatches(prepared.mime, mime) &&
            dispositionMatches(prepared.disposition, disposition) &&
            (prepared.expectedLength <= 0 || length == prepared.expectedLength)
        if (!valid) {
            prepared.close()
            return
        }
        prepared.onReady(length)
    }

    /**
     * `context`: the worker exists but does not control this
     * document. With a callback pending and no context active,
     * the prepare is re-issued in a [DirectContext]; otherwise
     * the prepared download just closes (fall back).
     */
    fun receiveContext(obj: JSONObject) {
        val id = obj.optString("id", "")
        val prepared = preparedById(id) ?: return
        if (directContext == null) {
            val pending = prepared.pending
            prepared.close()
            prepareInContext(pending)
        } else {
            prepared.close()
        }
    }

    /** A text `chunk`: validates sequence / waiting / size / end-flag, then offers it to the queue. */
    fun receiveChunk(obj: JSONObject) {
        val id = obj.optString("id", "")
        val prepared = preparedById(id) ?: return
        val data = obj.optString("data", "")
        prepared.receiveChunk(
            sequence = obj.optInt("sequence", SEQUENCE_NONE),
            end = obj.optBoolean("end", false),
            chunk = SwChunk.Text(data, obj.optBoolean("end", false)),
        )
    }

    /** Cancels the current document: closes the [DirectContext] (the page it was loading is gone). */
    fun cancelDocument() {
        directContext?.close()
        directContext = null
    }

    /** Forgets the current document/origin/`controlled` (on `gone`). */
    fun resetDocument() {
        document = null
        origin = null
        controlled = false
    }

    /** The prepared download with [id], or null (stale message). */
    fun preparedById(id: String): Prepared? = synchronized(activeLock) { activePrepared[id] }

    /** Closes + forgets the prepared download with [id] (no-op when unknown). */
    fun closePrepared(id: String) {
        val prepared = synchronized(activeLock) { activePrepared.remove(id) }
        prepared?.close()
    }

    /** Forgets a prepared download without closing it (called by [Prepared.close] itself). */
    fun forgetPrepared(id: String) {
        synchronized(activeLock) { activePrepared.remove(id) }
    }

    /** MIME match by prefix before `;` (a null expected MIME matches anything). */
    fun mimeMatches(expected: String?, actual: String): Boolean {
        if (expected.isNullOrEmpty()) return true
        if (actual.isEmpty()) return false
        return expected.substringBefore(";").trim().lowercase() ==
            actual.substringBefore(";").trim().lowercase()
    }

    /** Disposition match, exactly (a null expected disposition matches anything). */
    fun dispositionMatches(expected: String?, actual: String): Boolean {
        if (expected.isNullOrEmpty()) return true
        return expected == actual
    }

    // -- Prepared ------------------------------------------------------------------

    /**
     * A prepared service-worker download (spec 025 Batch E, §4):
     * one download the page's worker agreed to serve. The
     * [onReady] callback fires when the `ready` message validates
     * (the response length is then known); [writeTo] drains the
     * chunk stream into an [OutputStream] — the engine's download
     * source (Batch G1 wires it into a `DownloadInfo` with
     * `SourceType.SERVICE_WORKER`).
     */
    inner class Prepared(
        val id: String,
        val url: String,
        val mime: String?,
        val disposition: String?,
        val expectedLength: Long,
        val onReady: (Prepared) -> Unit,
        private val bridge: ServiceWorkerDownloadBridge = this@ServiceWorkerDownloadBridge,
    ) {
        /** The pending prepare (kept so a `context` answer can re-issue it in a [DirectContext]). */
        val pending: SwPendingPrepare = SwPendingPrepare(url, mime, disposition, expectedLength, onReady)

        /** The 1-slot chunk queue (a chunk is offered only when [writeTo] is waiting for it). */
        val queue = ArrayBlockingQueue<SwChunk>(1)

        /** True once closed (closed downloads never stream again). */
        val closed = AtomicBoolean(false)

        /** True once [writeTo] has started (single-start guard). */
        val started = AtomicBoolean(false)

        /** True while [writeTo] is waiting for the next chunk. */
        val waiting = AtomicBoolean(false)

        /** The sequence [writeTo] is waiting for (-1 = none yet). */
        val awaitingSequence = AtomicInteger(SEQUENCE_NONE)

        /** The response length from `ready` (-1 = unknown). */
        val responseLength = AtomicLong(-1L)

        /** The 8 s prepare timeout (cancelled on `ready` / close). */
        @Volatile
        private var timeout: SwCancellable? = null

        /**
         * Called once when this download closes (the
         * [DirectContext] sets it so its hidden WebView is
         * destroyed when the stream ends). Invoked after the
         * `release` command, so the page is told first.
         */
        var onClosed: (() -> Unit)? = null

        /** Posts the 8 s prepare timeout: on expiry the download closes (fall back). */
        fun postTimeout() {
            timeout?.cancel()
            timeout = bridge.deps.timeoutScheduler.schedule(PREPARE_TIMEOUT_MS) {
                if (!closed.get()) close()
            }
        }

        /** Cancels the prepare timeout (on `ready` / close). */
        fun cancelTimeout() {
            timeout?.cancel()
            timeout = null
        }

        /** Called by the bridge when the `ready` message validates: records the length, fires the callback. */
        fun onReady(length: Long) {
            if (closed.get()) return
            responseLength.set(length)
            cancelTimeout()
            runCatching { onReady(this) }
        }

        /**
         * Validates + offers a chunk (called by the bridge's
         * `receive`): the sequence must equal [awaitingSequence],
         * [waiting] must flip true→false (the download is actually
         * waiting), text data must be ≤ [MAX_ENCODED_CHUNK] chars,
         * and an end chunk must carry no data. Any violation closes
         * the download (fall back — never a partial file).
         */
        fun receiveChunk(sequence: Int, end: Boolean, chunk: SwChunk) {
            if (closed.get()) return
            val textSize = if (chunk is SwChunk.Text) chunk.base64.length else 0
            val valid = sequence == awaitingSequence.get() &&
                waiting.compareAndSet(true, false) &&
                textSize <= MAX_ENCODED_CHUNK &&
                !(end && chunkHasData(chunk))
            if (!valid) {
                close()
                return
            }
            if (!queue.offer(chunk)) {
                // A second chunk for one pull: a protocol violation —
                // the page sent more than the pull asked for.
                close()
            }
        }

        private fun chunkHasData(chunk: SwChunk): Boolean = when (chunk) {
            is SwChunk.Text -> chunk.base64.isNotEmpty()
            is SwChunk.Binary -> chunk.bytes.isNotEmpty()
        }

        /**
         * Drains the chunk stream into [out] (spec 025 Batch E,
         * §4): refuses the main thread (logs "Stream I/O on Main",
         * returns 0); single-start guard; loop: set
         * [awaitingSequence], post `pull`, poll the queue 250 ms
         * up to 10 s per chunk — timeout →
         * `IOException("Browser download timed out")`; the end
         * chunk verifies total == [responseLength] (when ≥ 0) and
         * == [expectedLength] (when > 0), else `IOException("Browser
         * download ended before the complete file arrived")`;
         * Base64-decode (flag 2) — invalid → `IOException("Invalid
         * browser download chunk")`; a chunk must be > 0, ≤
         * [CHUNK_BYTES], ≤ the remaining length; writes + the
         * progress callback; interrupt → `InterruptedIOException`;
         * cancel/close → `InterruptedIOException("Browser download
         * was cancelled or its page closed")`; `close()` in
         * `finally`.
         *
         * @return the bytes written (0 when called on the main thread).
         */
        fun writeTo(out: OutputStream, isCancelled: BooleanSupplier, onProgress: IntConsumer): Long {
            if (bridge.deps.isMainThread()) {
                FulgurisLog.w("Stream I/O on Main")
                return 0
            }
            if (!started.compareAndSet(false, true)) {
                throw IllegalStateException("ServiceWorkerDownloadBridge.Prepared.writeTo: already started")
            }
            var total = 0L
            var sequence = 0
            try {
                while (true) {
                    if (closed.get() || isCancelled.asBoolean) {
                        throw InterruptedIOException("Browser download was cancelled or its page closed")
                    }
                    awaitingSequence.set(sequence)
                    waiting.set(true)
                    bridge.pull(this, sequence)
                    val chunk = pollChunk() ?: throw IOException("Browser download timed out")
                    if (chunk.end) break
                    val bytes = decodeChunk(chunk)
                    val remaining = responseLength.get().let { if (it >= 0) it - total else Long.MAX_VALUE }
                    if (bytes.isEmpty() || bytes.size > CHUNK_BYTES || bytes.size > remaining) {
                        throw IOException("Invalid browser download chunk")
                    }
                    out.write(bytes)
                    total += bytes.size
                    onProgress.accept(total.toInt())
                    sequence++
                }
                val response = responseLength.get()
                if ((response >= 0 && total != response) || (expectedLength > 0 && total != expectedLength)) {
                    throw IOException("Browser download ended before the complete file arrived")
                }
                return total
            } finally {
                close()
            }
        }

        /** Polls the queue 250 ms at a time, up to 10 s total. Null on timeout. */
        private fun pollChunk(): SwChunk? {
            val deadline = bridge.deps.clock() + CHUNK_WAIT_TIMEOUT_MS
            // The poll count is the backstop: a frozen test clock
            // must not spin forever (40 × 250 ms = 10 s).
            var polls = 0
            val maxPolls = (CHUNK_WAIT_TIMEOUT_MS / POLL_INTERVAL_MS).toInt()
            while (true) {
                // A close mid-poll is NOT a timeout: the page went
                // away (or the protocol was violated) — surface it
                // as the cancel/close error, not a timeout.
                if (closed.get()) {
                    throw InterruptedIOException("Browser download was cancelled or its page closed")
                }
                val chunk = queue.poll(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
                if (chunk != null) return chunk
                polls++
                if (polls >= maxPolls || bridge.deps.clock() >= deadline) return null
            }
        }

        /** Decodes a chunk to raw bytes (base64 flag 2 for text; raw for binary). */
        fun decodeChunk(chunk: SwChunk): ByteArray = when (chunk) {
            is SwChunk.Text -> runCatching {
                java.util.Base64.getDecoder().decode(chunk.base64)
            }.getOrElse { throw IOException("Invalid browser download chunk") }
            is SwChunk.Binary -> chunk.bytes
        }

        /** Closes the download: cancels the timeout, releases the page entry, forgets it. */
        fun close() {
            if (!closed.compareAndSet(false, true)) return
            cancelTimeout()
            bridge.forgetPrepared(id)
            runCatching { bridge.release(this) }
            runCatching { onClosed?.invoke() }
        }
    }

    companion object {
        /** The probe header prefix (`X-NDM-SW-<uuid>`, per install). */
        const val PROBE_HEADER_PREFIX: String = "X-NDM-SW-"

        /** The context path prefix (`/__ndm_worker_context_<uuid>/`, per install). */
        const val CONTEXT_PATH_PREFIX: String = "/__ndm_worker_context_"

        /** The `WebMessageListener` name prefix (`__ndmWorker_<uuid>`). */
        const val LISTENER_PREFIX: String = "__ndmWorker_"

        /** The command function name prefix (`__ndmWorkerCmd_<uuid>`). */
        const val COMMAND_PREFIX: String = "__ndmWorkerCmd_"

        /** One chunk of the response body (32 KiB). */
        const val CHUNK_BYTES: Int = 32768

        /** The largest binary header (4-byte length + JSON, 512 bytes). */
        const val MAX_CHUNK_HEADER: Int = 512

        /** The largest base64 text chunk (`ceil(32768 * 4 / 3)`). */
        const val MAX_ENCODED_CHUNK: Int = 43692

        /** The prepare deadline (8 s from `prepare` to a validated `ready`). */
        const val PREPARE_TIMEOUT_MS: Long = 8000L

        /** At most 4 open contexts + downloads per bridge. */
        const val MAX_OPEN_DOWNLOADS: Int = 4

        /** The largest binary message (4 + 512 header + 32768 payload). */
        const val MAX_BINARY_MESSAGE_BYTES: Int = 33284

        /** The longest document id a message may carry (128 chars). */
        const val MAX_DOCUMENT_LENGTH: Int = 128

        /** The queue poll interval inside [Prepared.writeTo] (250 ms). */
        const val POLL_INTERVAL_MS: Long = 250L

        /** The per-chunk wait budget inside [Prepared.writeTo] (10 s). */
        const val CHUNK_WAIT_TIMEOUT_MS: Long = 10_000L

        /** "No sequence yet" (the `prepare` / `scope` / `release` commands). */
        const val SEQUENCE_NONE: Int = -1

        /**
         * The origin of [url] (`scheme://host:port` — http/https
         * only, no userInfo, port defaulted 443/80, lowercase
         * scheme+host). Null when the URL has no usable origin
         * (not http(s), no host, userInfo present).
         */
        fun originOf(url: String): String? {
            val uri = try {
                Uri.parse(url)
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
            return "$scheme://$host:$port"
        }

        /**
         * The bare origin of [url] (`scheme://host`, plus `:port`
         * only when it is not the scheme's default) — the form a
         * browser reports for `location.origin` and for a service
         * worker's scope. Unlike [originOf] (which always carries
         * the port, for origin *comparisons*), this is for building
         * URLs: a bootstrap page loaded at
         * `https://example.com:443/…` would never start with the
         * worker's scope `https://example.com/…`, so the
         * [DirectContext] builds its bootstrap from the bare
         * origin. Null on the same inputs [originOf] rejects.
         */
        fun bareOriginOf(url: String): String? {
            val uri = try {
                Uri.parse(url)
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            val defaultPort = if (scheme == "https") 443 else 80
            return if (uri.port != -1 && uri.port != defaultPort) {
                "$scheme://$host:${uri.port}"
            } else {
                "$scheme://$host"
            }
        }
    }
}

/**
 * The shared probe router (spec 025 Batch E, §4): the app's
 * `ServiceWorkerClientCompat` is a singleton — every installed bridge
 * registers here, and the client's `shouldInterceptRequest`
 * delegates to the router, which asks each live bridge's
 * [ServiceWorkerDownloadBridge.interceptProbe] in turn (the
 * per-install UUIDs mean only the owning bridge ever answers).
 * Bridges are held weakly and pruned when dead, so a destroyed
 * tab never leaks through the global client.
 *
 * VS step 5 (§5/§4): the router also carries the SW request
 * observer — the app host sets [requestObserver] to feed the
 * service worker's own network fetches to the current tab's video
 * registry (a SW-served playlist never reaches
 * `WebViewClient.shouldInterceptRequest`, so without this the
 * sniffer is blind to it). Public so the app host can set it; the
 * observer is invoked ONLY from the SW client (never from the
 * pipeline's probe path — see [SwRouterClient]).
 */
object SwProbeRouter {
    private val lock = Any()
    private val bridges = mutableListOf<WeakReference<ServiceWorkerDownloadBridge>>()

    /**
     * VS step 5: called with every request the global
     * `ServiceWorkerClientCompat` sees (pass-through included),
     * on the SW worker thread. The observer must never throw
     * (the client guards it) and never block (it only launches
     * work). Null = no observation.
     */
    @Volatile
    var requestObserver: ((WebResourceRequest) -> Unit)? = null

    fun register(bridge: ServiceWorkerDownloadBridge) {
        synchronized(lock) {
            pruneLocked()
            if (bridges.none { it.get() === bridge }) bridges.add(WeakReference(bridge))
        }
    }

    fun unregister(bridge: ServiceWorkerDownloadBridge) {
        synchronized(lock) {
            bridges.removeAll { it.get() === bridge || it.get() == null }
        }
    }

    /** Test-only: forget every bridge and the observer (a fresh router per test class). */
    fun clear() {
        synchronized(lock) { bridges.clear() }
        requestObserver = null
    }

    fun interceptProbe(request: WebResourceRequest): WebResourceResponse? {
        val live = synchronized(lock) {
            pruneLocked()
            bridges.mapNotNull { it.get() }
        }
        for (bridge in live) {
            bridge.interceptProbe(request)?.let { return it }
        }
        return null
    }

    private fun pruneLocked() {
        bridges.removeAll { it.get() == null }
    }
}

/**
 * A `ServiceWorkerClientCompat` that delegates to [SwProbeRouter].
 * (Named, so the bridge's install reads as what it is.)
 *
 * VS step 5: the observer fires FIRST, for every request the
 * worker makes — including pass-through ones the probe answers
 * null for. Guarded: a throwing observer must never break the
 * probe (or the page's download). The observer is NOT invoked
 * from [SwProbeRouter.interceptProbe] itself: the pipeline calls
 * that for every normal request too, and those are already fed to
 * the registry by `onRequestObserved` — invoking it there would
 * double-feed every request.
 */
private class SwRouterClient : ServiceWorkerClientCompat() {
    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
        runCatching { SwProbeRouter.requestObserver?.invoke(request) }
        return SwProbeRouter.interceptProbe(request)
    }
}
