package com.dreamsofts.neodm.fulguris.documentstart

import android.webkit.JavascriptInterface
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.pipeline.DocumentGeneration
import com.dreamsofts.neodm.fulguris.pipeline.XhrConsumedTracker
import com.dreamsofts.neodm.fulguris.shouldApplyWebRtcLeakGuard
import com.dreamsofts.neodm.fulguris.view.PopupInfo
import java.io.Closeable
import java.net.URI
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * The dependencies a [JsBridge] needs. Every dependency has a
 * safe default, so a test can build a bridge with only the seam
 * it exercises. The tab supplies the real ones.
 */
data class JsBridgeDeps(
    /** The per-site mode providers (§21 — the DomainSettings seam). */
    val domainSettings: DomainSettings,
    /** This tab's id (as the pipeline/facade expect it). */
    val tabId: String,
    /** The tab's current (top-document) URL. */
    val topUrlProvider: () -> String,
    /** The tab's XHR-consumed tracker (Batch B — `logXHR` marks it). */
    val xhrConsumedTracker: XhrConsumedTracker,
    /** The ad-block seam (the AJAX / WebSocket allow checks). */
    val networkAdBlock: NetworkAdBlock,
    /** The user-script generation (Batch K2 wires it; -1 until then — the hints script stays dormant). */
    val documentGenerationProvider: () -> Long = { -1L },
    /** Whether WebRTC is enabled globally (the host's `webRtcEnabled` pref; hardcoded true today). */
    val webRtcEnabledProvider: () -> Boolean = { true },
    /** A Cloudflare challenge was detected (UX-34 — the host shows the dialog). */
    val onCloudflareChallenge: (url: String, title: String) -> Unit = { _, _ -> },
    /** A `window.open` call was recorded (the tab stores the PopupInfo). */
    val onPopupPrepared: (info: PopupInfo) -> Unit = {},
    /** A recorded `window.open` is done (the tab clears the slot on token match). */
    val onPopupCleared: (token: String) -> Unit = {},
    /** A long-press element was reported (the tab stores it with a timestamp). */
    val onLongPressElement: (href: String, src: String, text: String) -> Unit = { _, _, _ -> },
    /** The resource-hint consumer (Batch K2 wires the engine; default false = not consumed). */
    val resourceHintSink: (topDocUrl: String, generation: Long, urls: List<String>, isCss: Boolean) -> Boolean =
        { _, _, _, _ -> false },
)

/**
 * The JS-to-native bridge (spec 025 Batch D, §3/§6 — 1DM's
 * `JSInterface`, re-implemented clean-room).
 *
 * The tab adds one instance per WebView as `window._ndmBridge`
 * (see [com.dreamsofts.neodm.fulguris.view.WebPageTab]); the
 * document-start scripts call it. The method set is 1DM's §5/§6
 * set, in our words:
 *
 * - Mode providers: [getAjaxOverrideMode], [getPopupOverrideMode],
 *   [getTextSelectionMode], [getViewportMode],
 *   [isWebSocketOverrideEnabled], [isResourceTypeHintsEnabled] —
 *   read from the per-site [DomainSettings] for the URL's host.
 * - [getTopDocumentUrl]: the top document's URL (the tab's URL
 *   when `isTop` is false).
 * - [logXHR]: marks the (URL, method) pair in the
 *   [XhrConsumedTracker]; the pipeline consumes it exactly once
 *   at `shouldInterceptRequest`.
 * - [isAjaxConnectionAllowed] / [isWebSocketConnectionAllowed]:
 *   the ad-block allow checks (via [NetworkAdBlock]).
 * - [isWebRtcLeakProtectionEnabled]: the §15/§16.3 WebRTC leak
 *   gate (gap fix 2026-12-03, A3/L-5) — the guard script's
 *   per-site check.
 * - [relayShouldRelay] / [relayRegister] / [relayAbort]: the §3.1
 *   relay transport (gap fix 2026-12-03, F-RELAY) — the AJAX
 *   script's `window.__ndmWebResourceRelay` talks to the tab's
 *   [WebResourceRelay] through these; the relay is bound by the
 *   tab's client ([webResourceRelay], null until bound, so the
 *   path is dead on a tab whose client never bound one).
 * - [prepareWindowOpen] / [clearWindowOpen]: the popup token flow
 *   (§8 row 1).
 * - [checkDDOSPage] / [isDDOSCheckQueryParam]: the Cloudflare
 *   challenge detection (UX-34).
 * - [reportResourceUrls]: the hints batch (JSON string in, the
 *   sink consumes it).
 * - [closeBlobStream]: closes a registered blob stream (Batch G1
 *   registers them; the registry is empty until then).
 * - [getAdditionalHeadersMapFromJavascriptJsonHeaders]: parses
 *   captured request headers (a JSON object in, a normalised
 *   JSON string out, `"{}"` when invalid).
 * - [onLongPressElement]: the long-press script's report (§19).
 * - [executeOnService] is Kotlin-side only (NOT
 *   `@JavascriptInterface`): the 1DM form takes an `ICancelable`,
 *   a Java object JS cannot pass, so ours takes a [Runnable]
 *   from Kotlin callers and runs it on a single-thread executor.
 *
 * Start-page bridge methods are NOT included (§25 decision — the
 * row is "not built").
 *
 * Every method is defensive: a bad argument never throws into
 * the page (JS-to-native calls that throw break the page's
 * script). The bridge never touches the network or the disk.
 */
class JsBridge(private val deps: JsBridgeDeps) {

    /**
     * The document-generation tracker (gap fix 2026-12-03, B2):
     * the tab's client owns one per tab and binds it here, so
     * [getDocumentGeneration] reads the live generation instead
     * of the [JsBridgeDeps.documentGenerationProvider] default
     * (-1). Null until bound — the provider is the fallback.
     */
    @Volatile
    var documentGenerationTracker: DocumentGeneration? = null

    /**
     * The resource-hint sink (live-swappable, gap fix 2026-12-03,
     * B2): defaults to [JsBridgeDeps.resourceHintSink] (drops
     * everything until the engine side is wired), the tab's client
     * swaps in the reported-hints store — no re-install needed.
     */
    @Volatile
    var resourceHintSink: (topDocUrl: String, generation: Long, urls: List<String>, isCss: Boolean) -> Boolean =
        deps.resourceHintSink

    /**
     * The §3.1 relay transport (gap fix 2026-12-03, F-RELAY): the
     * tab's [WebResourceRelay], bound by the tab's client on every
     * new document (same pattern as [documentGenerationTracker]).
     * Null until bound — the relay bridge methods below are inert
     * until then, so the relay path can never run on a tab whose
     * client never bound a relay. The relay itself decides
     * per-URL eligibility; the script only creates its relay
     * object when the AJAX mode's bit 4 is set.
     */
    @Volatile
    var webResourceRelay: WebResourceRelay? = null

    /** The blob streams registered for [closeBlobStream] (Batch G1 fills this). */
    private val blobStreams = mutableMapOf<String, Closeable>()

    /** URLs already reported as a Cloudflare challenge (debounce — notify once per URL). */
    private val ddosNotifiedUrls = mutableSetOf<String>()

    /** The single-thread executor for [executeOnService]. */
    private val serviceExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ndm-jsbridge-service").apply { isDaemon = true }
    }

    /** The host of a URL (lowercased, no port) — the "domain" the mode providers take. */
    fun hostOf(url: String): String {
        return try {
            URI(url).host?.lowercase() ?: url.lowercase()
        } catch (_: Exception) {
            url.lowercase()
        }
    }

    // ---- Mode providers (§3 — read from DomainSettings for the URL's host) ----

    @JavascriptInterface
    fun getAjaxOverrideMode(topDocUrl: String): Int =
        deps.domainSettings.getAjaxOverrideMode(hostOf(topDocUrl))

    @JavascriptInterface
    fun getPopupOverrideMode(topDocUrl: String): Int =
        deps.domainSettings.getPopupOverrideMode(hostOf(topDocUrl))

    @JavascriptInterface
    fun getTextSelectionMode(topDocUrl: String): Int =
        deps.domainSettings.getTextSelectionMode(hostOf(topDocUrl))

    @JavascriptInterface
    fun getViewportMode(url: String): Int =
        deps.domainSettings.getViewportMode(hostOf(url))

    @JavascriptInterface
    fun isWebSocketOverrideEnabled(topDocUrl: String): Boolean =
        deps.domainSettings.isWebSocketOverrideEnabled(hostOf(topDocUrl))

    @JavascriptInterface
    fun isResourceTypeHintsEnabled(topDocUrl: String): Boolean =
        deps.domainSettings.isResourceTypeHintsEnabled(hostOf(topDocUrl))

    /**
     * The user-script generation (Batch K2 seam — now LIVE, gap
     * fix 2026-12-03, B2): the bound
     * [documentGenerationTracker] (one per tab, bumped on every
     * main-frame navigation by the tab's client) wins; the
     * [JsBridgeDeps.documentGenerationProvider] is the fallback
     * (-1 until a tracker is bound, so the hints script stays
     * dormant on a tab whose client never bound one). The hints
     * script needs generation ≥ 0 — before this fix the provider
     * was -1 in production and the script could never report.
     */
    @JavascriptInterface
    fun getDocumentGeneration(): Long =
        documentGenerationTracker?.current ?: deps.documentGenerationProvider()

    /**
     * The WebRTC leak-protection gate (§15/§16.3; gap audit
     * A3/L-5, 2026-12-03): true when the per-site
     * `blockWebRTCLeak` flag is set for this page's host AND
     * WebRTC is enabled globally ([shouldApplyWebRtcLeakGuard]).
     * The WebRTC guard script reads this at document start and
     * blocks `RTCPeerConnection` when it is true. Never throws
     * into the page.
     */
    @JavascriptInterface
    fun isWebRtcLeakProtectionEnabled(topDocUrl: String): Boolean {
        return try {
            val webRtcEnabled = try {
                deps.webRtcEnabledProvider()
            } catch (_: Exception) {
                true
            }
            shouldApplyWebRtcLeakGuard(deps.domainSettings.blockWebRTCLeak(hostOf(topDocUrl)), webRtcEnabled)
        } catch (_: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun getTopDocumentUrl(url: String, isTop: Boolean): String =
        if (isTop) url else deps.topUrlProvider()

    // ---- AJAX capture (§3.1 / §6.1) ----

    /**
     * Log an AJAX request (feeds the resource list / DDOS
     * detection): marks the (URL, method) pair so the pipeline
     * consumes it exactly once at `shouldInterceptRequest`.
     */
    @JavascriptInterface
    fun logXHR(pageUrl: String, url: String, method: String) {
        deps.xhrConsumedTracker.markConsumed(url, method)
    }

    /** The ad-block allow check for XHR/fetch (false → the request is neutered). */
    @JavascriptInterface
    fun isAjaxConnectionAllowed(pageUrl: String, url: String, method: String): Boolean =
        deps.networkAdBlock.isAjaxAllowed(deps.tabId, pageUrl, url, method)

    /** True when the URL is a Cloudflare DDOS-check URL (bypasses the allow check). */
    @JavascriptInterface
    fun isDDOSCheckQueryParam(pageUrl: String, url: String): Boolean =
        DdosCheckUrls.isDdosCheckQueryParam(pageUrl, url)

    /**
     * Parse the AJAX script's captured request headers (a JSON
     * object string) into a plain map (gap fix 2026-12-03, Gap 6).
     * [getAdditionalHeadersMapFromJavascriptJsonHeaders] is the
     * normaliser — invalid input becomes `"{}"`, which parses to
     * an empty map. Non-string values are stringified; never
     * throws.
     */
    fun parseRequestHeadersJson(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(getAdditionalHeadersMapFromJavascriptJsonHeaders(json))
            val out = LinkedHashMap<String, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                out[key] = obj.optString(key, "")
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    // ---- Popup token flow (§3.4 / §8 row 1) ----

    /**
     * Record a `window.open` call and return its token. The token
     * correlates the JS call with the native `onCreateWindow`
     * (Batch C's one-shot `DISABLE_NEW_WINDOW` veto reads the
     * recorded info). The tab stores the info; [clearWindowOpen]
     * removes it when the JS call is done.
     */
    @JavascriptInterface
    fun prepareWindowOpen(pageUrl: String, url: String, features: String, isTop: Boolean): String {
        val token = UUID.randomUUID().toString()
        try {
            deps.onPopupPrepared(PopupInfo(pageUrl, url, features, isTop, token))
        } catch (_: Exception) {
            // Never throw into the page.
        }
        return token
    }

    /** Clear a recorded `window.open` (no-op when the token is unknown or already consumed). */
    @JavascriptInterface
    fun clearWindowOpen(token: String) {
        try {
            deps.onPopupCleared(token)
        } catch (_: Exception) {
            // Never throw into the page.
        }
    }

    // ---- DDOS / Cloudflare (§3.3, UX-34) ----

    /**
     * A page reports whether it looks like a Cloudflare challenge
     * page. Returns true when it is a challenge (the evidence the
     * DDOS script computed). The host is notified ONCE per URL
     * (debounced here) — the dialog's live preview loads the URL
     * itself, so the (potentially huge) [outerHTML] is received
     * but not stored.
     */
    @JavascriptInterface
    fun checkDDOSPage(url: String, title: String, hasEvidence: Boolean, outerHTML: String): Boolean {
        if (!hasEvidence) return false
        val alreadyNotified = synchronized(ddosNotifiedUrls) {
            if (ddosNotifiedUrls.contains(url)) true else {
                ddosNotifiedUrls.add(url)
                false
            }
        }
        if (alreadyNotified) return true
        try {
            deps.onCloudflareChallenge(url, title)
        } catch (_: Exception) {
            // Never throw into the page.
        }
        return true
    }

    // ---- WebSocket (§3.8) ----

    /** The ad-block allow check for a WebSocket connection. */
    @JavascriptInterface
    fun isWebSocketConnectionAllowed(topDocUrl: String, pageUrl: String, wsUrl: String): Boolean =
        deps.networkAdBlock.isWebSocketAllowed(deps.tabId, pageUrl, wsUrl)

    // ---- Resource-type hints (§3.5) ----

    /**
     * A batch of resource URLs the hints script saw. [urlsJson]
     * is a JSON array of URL strings (a JS array cannot cross
     * `@JavascriptInterface`). Returns true when the sink consumed
     * the batch. Invalid JSON → false. The sink is the
     * live-swappable [resourceHintSink] (the tab's client binds
     * the reported-hints store; the [JsBridgeDeps] default drops
     * the batch).
     */
    @JavascriptInterface
    fun reportResourceUrls(topDocUrl: String, generation: Long, urlsJson: String, isCss: Boolean): Boolean {
        return try {
            val array = JSONArray(urlsJson)
            val urls = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val url = array.optString(i, "")
                if (url.isNotBlank()) urls.add(url)
            }
            if (urls.isEmpty()) return false
            resourceHintSink(topDocUrl, generation, urls, isCss)
        } catch (_: Exception) {
            false
        }
    }

    // ---- Relay transport (§3.1) ----

    /**
     * Whether the relay may handle [url] (the script's
     * `relay.shouldRelay` call site — 1DM's
     * `__idmWebResourceRelay.shouldRelay`). The bound
     * [WebResourceRelay] decides per URL (network URLs only);
     * false when no relay is bound. Never throws into the page.
     */
    @JavascriptInterface
    fun relayShouldRelay(url: String): Boolean {
        return try {
            webResourceRelay?.shouldRelay(url) ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Register a relay job (the script's `sendXHR` / `fetch` call
     * site — 1DM's `sendXHR` / `fetch` registration). [headersJson]
     * is the page's captured request headers (a JSON object);
     * [body] is the request body when it is a string ("" = no
     * body — a `FormData`/`Blob`/`ArrayBuffer` body never reaches
     * here, the script declines it); [sendCookies] is false when
     * the page asked for no cookies (`credentials: 'omit'`, or a
     * cross-origin XHR without `withCredentials`); [redirectMode]
     * is the fetch `redirect` mode (`follow` / `error` /
     * `manual`). True when the relay accepted the job — the
     * pipeline's step 18 then serves it; false (no relay bound,
     * a non-network URL, an unsupported method, a full queue)
     * means the platform request proceeds normally. Never throws
     * into the page.
     */
    @JavascriptInterface
    fun relayRegister(
        url: String,
        method: String,
        headersJson: String,
        body: String,
        sendCookies: Boolean,
        redirectMode: String,
    ): Boolean {
        return try {
            val relay = webResourceRelay ?: return false
            relay.register(
                RelayJob(
                    url = url,
                    method = method.uppercase(),
                    headers = parseRequestHeadersJson(headersJson),
                    body = body.ifEmpty { null },
                    sendCookies = sendCookies,
                    redirectMode = redirectMode,
                ),
            )
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Cancel a relay job (the script's `abortXHR` /
     * `abortDetachedXHR` call site). Best-effort: a pending job
     * is dropped and a live relay fetch for the key is
     * disconnected; a job registered after this call is
     * unaffected. Never throws into the page.
     */
    @JavascriptInterface
    fun relayAbort(url: String, method: String) {
        try {
            webResourceRelay?.abort(url, method)
        } catch (_: Exception) {
            // Never throw into the page.
        }
    }

    // ---- Blob streams (Batch G1) ----

    /**
     * Register a blob stream for [closeBlobStream] (Batch G1
     * registers the download's stream here; the registry is empty
     * until then).
     */
    fun registerBlobStream(id: String, stream: Closeable) {
        synchronized(blobStreams) { blobStreams[id] = stream }
    }

    /** Close a registered blob stream (no-op when unknown). */
    @JavascriptInterface
    fun closeBlobStream(id: String) {
        val stream = synchronized(blobStreams) { blobStreams.remove(id) }
        try {
            stream?.close()
        } catch (_: Exception) {
            // Never throw into the page.
        }
    }

    // ---- Headers ----

    /**
     * Parse captured request headers: a JSON object in, a
     * normalised JSON string out (`"{}"` when the input is not a
     * valid JSON object).
     */
    @JavascriptInterface
    fun getAdditionalHeadersMapFromJavascriptJsonHeaders(json: String): String {
        return try {
            JSONObject(json).toString()
        } catch (_: Exception) {
            "{}"
        }
    }

    // ---- Long-press (§19) ----

    /** The long-press script's report (the tab stores it with a timestamp). */
    @JavascriptInterface
    fun onLongPressElement(href: String, src: String, text: String) {
        try {
            deps.onLongPressElement(href, src, text)
        } catch (_: Exception) {
            // Never throw into the page.
        }
    }

    // ---- Service executor (Kotlin-side only) ----

    /**
     * Run work on the bridge's single-thread executor (1DM's
     * `executeOnService`, Kotlin-side only — NOT
     * `@JavascriptInterface`, because the 1DM form takes an
     * `ICancelable`, a Java object JS cannot pass).
     */
    fun executeOnService(runnable: Runnable) {
        serviceExecutor.execute(runnable)
    }
}
