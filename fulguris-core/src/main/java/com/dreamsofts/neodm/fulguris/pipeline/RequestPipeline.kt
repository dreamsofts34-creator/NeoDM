package com.dreamsofts.neodm.fulguris.pipeline

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * The single request choke point (spec 025 Batch B, §2 — 1DM's
 * `LightningWebClient.shouldInterceptRequest`).
 *
 * Every request the WebView issues passes through [intercept], in
 * 1DM's exact 18-step order. Each step is a named, testable
 * function; the pipeline is the single place where a request is
 * decided — no ad-hoc blocking elsewhere.
 *
 * The steps, with their 1DM anchors:
 * 1. SW probe (`ServiceWorkerDownloadBridge.interceptProbe`) — the
 *    bridge itself is Batch E; Batch B wires the call site + a stub
 *    that returns null until E lands.
 * 2. One-shot page-start callback (`processPageStartCallback`) — a
 *    `Runnable` slot, run once and cleared.
 * 3. Static/internal URL check (`i.m70` — undecoded, §28.2).
 * 4. Current page URL blank → no processing.
 * 5. Localhost remapping + static check again.
 * 6. New main-frame navigation: clear the resource list (snapshot
 *    first), per-site settings, `blockWebsite` → block page.
 * 7. XHR-consumed marker / localhost flag.
 * 8. `isBlockAd(pageUrl)` — ad-blocking on for this page?
 * 9. Subdocument (iframe) marker.
 * 10. User-script API document generation (Batch K2; -1 until then).
 * 11. Resource-type hint when ad-block is on (async waiter: Batch C).
 * 12. The engine call (`getNetworkResponse`).
 * 13. Loadurl/skip rule, main-frame only (Batch C owns the rules;
 *    the mechanism + redirect answer are Batch B) — the answer is
 *    the self-redirecting skip page (`skipResponse`), never a 302:
 *    `WebResourceResponse` forbids 3xx status codes.
 * 14. Record the resource; blocked → own response / block page /
 *    notify path (noopframe for subdocuments, CORS empty text/plain
 *    otherwise).
 * 15. Cache cosmetic filters (Batch C).
 * 16. Referer recording (only when non-empty).
 * 17. GET header cache (removed when empty).
 * 18. Relay (Batch K4) or pass-through null.
 *
 * The hard ordering rule: the SW probe is step 1 and the engine
 * call comes before the resource recording — otherwise SW downloads
 * break and blocked resources leak into the Grabber.
 *
 * Clean-room re-implementation in NeoDM's own code. The step order
 * and the constants (2.5% / 100 ms live in the client, not here)
 * come from the decompiled 1DM behaviour; no 1DM code is copied.
 */
class RequestPipeline(
    /** The tab id, passed to the engine call (1DM's `tabId`). */
    private val tabId: String,
    /** The per-tab resource list (step 14 writes it). */
    private val resourceList: TabResourceList,
    /** The per-tab referer + header cache (steps 16–17 write it). */
    private val requestContext: RequestContextStore,
    /** The §7 engine seam (Batch B: the list adapter; Batch C: the real engine). */
    private val networkAdBlock: NetworkAdBlock,
    /** Step 6: is the whole site blocked for this page URL? */
    private val blockWebsiteForPage: (String) -> Boolean,
    /** Step 1: the SW probe (null until Batch E installs the bridge). */
    private val swProbe: (WebResourceRequest) -> WebResourceResponse? = { null },
    /** Step 3/5: the static/internal URL check (null until decoded, §28.2). */
    private val staticUrlResponse: (String) -> WebResourceResponse? = { null },
    /** Step 5: the localhost processor (no-op: NeoDM has no local server). */
    private val localhostProcessor: LocalhostProcessor = NoOpLocalhostProcessor,
    /** Step 10: the user-script API document generation (-1 until Batch K2). */
    private val userScriptDocumentGeneration: () -> Int = { -1 },
    /** Step 18: the relay (null until Batch K4). */
    private val relay: (WebResourceRequest) -> WebResourceResponse? = { null },
    /** Step 6: the client updates its target URL + load timers here. */
    private val onMainFrameNavigation: (String) -> Unit = {},
    /** Step 14: the blocked-notice hook (Batch C wires the counter/shield; Batch B logs). */
    private val onBlocked: (url: String, rule: String, isMainFrame: Boolean) -> Unit = { _, _, _ -> },
) {

    /** The one-shot page-start callback slot (step 2). */
    private val pageStartCallback = AtomicReference<(() -> Unit)?>(null)

    /** The page URL of the last loadurl/skip answer (step 13). */
    @Volatile
    var urlSkipPage: String? = null
        private set

    /**
     * The requests the §3 AJAX override already captured (step 7).
     * Batch D marks entries from the JsBridge; the pipeline consumes
     * each exactly once.
     */
    val xhrConsumed = XhrConsumedTracker()

    /** Register a one-shot page-start callback (step 2). Replaces any pending one. */
    fun setOnPageStartCallback(callback: (() -> Unit)?) {
        pageStartCallback.set(callback)
    }

    /**
     * Run the 18 steps for [request]. [pageUrl] is the tab's current
     * page URL (the view's URL as the client knows it — set by
     * `loadUrl` and by the step 6 callback). Returns the response to
     * answer with, or null to let the WebView load normally.
     */
    fun intercept(request: WebResourceRequest, pageUrl: String): WebResourceResponse? {
        // Step 1: the SW probe answers first.
        swProbe(request)?.let { return it }
        // Step 2: the one-shot page-start callback.
        processPageStartCallback()
        // Step 3: the static/internal URL check.
        val requestUrl = request.url.toString()
        staticUrlResponse(requestUrl)?.let { return it }
        // Step 4: the current page URL; blank → no processing.
        // For a main-frame request the page URL IS the destination
        // (1DM's view URL is set to the URL being loaded before the
        // intercept runs — EWebView.loadUrl sets currentUrl first).
        // For a subresource it is the tab's current page URL.
        val effectivePageUrl = if (request.isForMainFrame) requestUrl else pageUrl
        if (effectivePageUrl.isBlank()) return null
        // Step 5: localhost remapping + static check again.
        val localhost = localhostProcessor.process(requestUrl)
        val processedUrl = localhost.url
        staticUrlResponse(processedUrl)?.let { return it }
        // Step 6: a new main-frame navigation clears the resource
        // list (snapshot first) and checks the per-site block.
        val isNewNavigation = isNewMainFrameNavigation(request, pageUrl)
        if (isNewNavigation) {
            resourceList.clear(snapshot = true)
            onMainFrameNavigation(processedUrl)
            if (blockWebsiteForPage(effectivePageUrl)) {
                return blockPageResponse(rule = BLOCK_WEBSITE_RULE, url = processedUrl)
            }
        }
        // Step 7: XHR-consumed marker (once) / localhost flag.
        val xhrConsumedFlag = xhrConsumed.consumeAndGet(processedUrl, request.method) ||
            localhost.processed
        // Step 8: ad-blocking on for this page?
        val isBlockAd = networkAdBlock.isBlockAd(effectivePageUrl)
        // Step 9: subdocument (iframe) marker.
        val isSubdocument = isSubdocumentRequest(request, xhrConsumedFlag)
        // Step 10: user-script API document generation (Batch K2).
        val documentGeneration = userScriptDocumentGeneration()
        // Step 11: the resource-type hint when ad-block is on. The
        // async ResourceTypeHintWaiter (generation >= 0) is Batch C —
        // it needs the engine's generation counter.
        val hint = if (isBlockAd) networkAdBlock.getResourceTypeHint(processedUrl) else null
        // Step 12: the engine call. The tab id travels with it (Batch
        // C) so the engine can record the block on the tab's page
        // state (§7.5 counter).
        val decision = networkAdBlock.getNetworkResponse(
            tabId = tabId,
            request = request,
            pageUrl = effectivePageUrl,
            isMainFrame = request.isForMainFrame,
            isSubdocument = isSubdocument,
            xhrConsumed = xhrConsumedFlag,
            resourceTypeHint = hint,
        )
        // Step 13: loadurl/skip — new main-frame navigations only,
        // ad-block on. A non-null target answers the navigation with
        // the self-redirecting skip page: the ad redirect never loads.
        if (isNewNavigation && isBlockAd) {
            networkAdBlock.getUrlSkipTarget(tabId, processedUrl, decision.blocked)?.let { target ->
                urlSkipPage = processedUrl
                return skipResponse(target)
            }
        }
        // Step 14: record the resource (unless localhost-processed),
        // then the blocked handling.
        if (!localhost.processed) {
            resourceList.addResource(
                InterceptedResource(
                    url = processedUrl,
                    method = request.method,
                    pageUrl = effectivePageUrl,
                    typeHint = hint ?: ResourceTypeHint.fromUrl(processedUrl),
                    isSubdocument = isSubdocument,
                    isMainFrame = request.isForMainFrame,
                    blocked = decision.blocked,
                    rule = decision.rule,
                    response = decision.response,
                )
            )
        }
        if (decision.blocked) {
            // The engine's own response wins.
            decision.response?.let { return it }
            // A blocked main-frame navigation gets the block page.
            if (isNewNavigation) {
                return blockPageResponse(
                    rule = decision.rule ?: DEFAULT_BLOCK_RULE,
                    url = processedUrl,
                )
            }
            // Otherwise the notify path: noopframe for subdocuments,
            // CORS-wrapped empty text/plain for everything else.
            return notifyAndReturnBlockingResponse(
                url = processedUrl,
                rule = decision.rule ?: DEFAULT_BLOCK_RULE,
                isSubdocument = isSubdocument,
                isMainFrame = request.isForMainFrame,
            )
        }
        // Step 15: cache the cosmetic filters (Batch C).
        if (isNewNavigation && isBlockAd) {
            networkAdBlock.cacheCosmeticFiltersInfo(effectivePageUrl)
        }
        // Step 16: referer recording — only when non-empty.
        val referer = requestHeader(request, HEADER_REFERER)
        if (!referer.isNullOrBlank()) {
            requestContext.recordReferer(processedUrl, referer, request.method)
        }
        // Step 17: GET header cache — removed when empty.
        if (request.method.equals("GET", ignoreCase = true)) {
            requestContext.cacheHeaders(processedUrl, request.requestHeaders)
        }
        // Step 18: relay (Batch K4) or pass-through.
        return relay(request)
    }

    // -- Steps as named functions (each unit-tested) -----------------------

    /** Step 2: run the one-shot page-start callback, if any, and clear it. Never throws. */
    fun processPageStartCallback() {
        try {
            pageStartCallback.getAndSet(null)?.invoke()
        } catch (_: Throwable) {
            // 1DM swallows everything here; a page-start callback
            // must never break the request.
        }
    }

    /**
     * Step 6: is this a new main-frame navigation? 1DM's test is
     * `isForMainFrame && m7050(viewUrl, processedUrl)` — normalized
     * URL equality — which is true for a typed URL, a reload and a
     * link click (the view URL is the URL being loaded), and false
     * for a redirect leg (the view URL is still the original) and
     * for a same-document fragment change. Redirect legs are
     * detected with [WebResourceRequest.isRedirect]; fragment-only
     * changes with [onlyFragmentChanged].
     */
    fun isNewMainFrameNavigation(request: WebResourceRequest, pageUrl: String): Boolean {
        if (!request.isForMainFrame) return false
        if (request.isRedirect) return false
        if (onlyFragmentChanged(request.url.toString(), pageUrl)) return false
        return true
    }

    /**
     * True when [a] and [b] differ ONLY in the fragment
     * (same-document navigation). The comparison uses the
     * 1DM-normalized form (scheme-insensitive, www-insensitive,
     * path-normalized — see [normalizedUrlForComparison]).
     */
    fun onlyFragmentChanged(a: String, b: String): Boolean {
        val fragA = Uri.parse(a).fragment ?: ""
        val fragB = Uri.parse(b).fragment ?: ""
        if (fragA == fragB) return false
        return normalizedUrlForComparison(a.substringBefore('#')) ==
            normalizedUrlForComparison(b.substringBefore('#'))
    }

    /**
     * Step 9: is this an iframe/subdocument load? A non-main-frame
     * request that is not XHR-consumed and asks for (or looks like)
     * an HTML document. 1DM's `isPlatformHtmlSubDocumentRequest`
     * internals are undecoded (§28.2); the Accept header + extension
     * is the observable approximation, documented as best-effort.
     */
    fun isSubdocumentRequest(request: WebResourceRequest, xhrConsumedFlag: Boolean): Boolean {
        if (request.isForMainFrame) return false
        if (xhrConsumedFlag) return false
        val accept = requestHeader(request, "Accept")
        if (accept != null && "text/html" in accept.lowercase()) return true
        return ResourceTypeHint.fromUrl(request.url.toString()) == ResourceTypeHint.DOCUMENT
    }

    /** Step 13: answer a navigation with the skip response for [target]. */
    fun skipResponse(target: String): WebResourceResponse = WebResourceResponse(
        "text/html",
        "utf-8",
        ByteArrayInputStream(skipPageHtml(target).toByteArray(Charsets.UTF_8)),
    )

    /**
     * The skip page (1DM's `getUrlSkipResponse`): a 200 text/html
     * document that redirects itself to [target], so the ad redirect
     * never loads. NOT a 302 — `WebResourceResponse` forbids 3xx
     * status codes (`setStatusCodeAndReasonPhrase` throws), so a 302
     * would crash the intercept on modern Android and fail open to
     * the ad. The page redirects two ways — a `<noscript>` meta
     * refresh and a `location.replace` script — and the target is
     * encoded in both (numeric character references in the meta URL,
     * `\uXXXX` escapes in the script string), so an arbitrary target
     * URL cannot break out of either context.
     */
    fun skipPageHtml(target: String): String {
        val metaTarget = buildString {
            var i = 0
            while (i < target.length) {
                val cp = target.codePointAt(i)
                if (isAsciiLetterOrDigit(cp)) append(cp.toChar()) else append("&#$cp;")
                i += Character.charCount(cp)
            }
        }
        val jsTarget = buildString {
            for (c in target) {
                if (isAsciiLetterOrDigit(c.code)) append(c)
                else append("\\u" + c.code.toString(16).padStart(4, '0'))
            }
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"referrer\" content=\"no-referrer\">" +
            "<noscript><meta http-equiv=\"refresh\" content=\"0;url=$metaTarget\"></noscript>" +
            "</head><body><script>location.replace(\"$jsTarget\")</script></body></html>"
    }

    private fun isAsciiLetterOrDigit(codePoint: Int): Boolean =
        codePoint in 48..57 || codePoint in 65..90 || codePoint in 97..122

    /** Step 14: the block page for a blocked main-frame navigation (or a blocked site). */
    fun blockPageResponse(rule: String, url: String): WebResourceResponse = WebResourceResponse(
        "text/html",
        "utf-8",
        ByteArrayInputStream(
            BlockPageHtml.forBlocked(rule = rule, url = url, blockWebsite = rule == BLOCK_WEBSITE_RULE)
                .toByteArray(Charsets.UTF_8)
        ),
    )

    /**
     * Step 14: the notify path. The block is reported through
     * [onBlocked] (Batch C wires the counter/shield; Batch B logs),
     * then the request is answered with an empty frame document for
     * subdocuments (`noopframe`) or a CORS-wrapped empty text/plain
     * response otherwise — the page sees an empty load, never an
     * error.
     */
    fun notifyAndReturnBlockingResponse(
        url: String,
        rule: String,
        isSubdocument: Boolean,
        isMainFrame: Boolean,
    ): WebResourceResponse {
        onBlocked(url, rule, isMainFrame)
        return if (isSubdocument) {
            noopFrameResponse()
        } else {
            corsEmptyResponse()
        }
    }

    /** An empty HTML document: the frame renders nothing. */
    fun noopFrameResponse(): WebResourceResponse = WebResourceResponse(
        "text/html",
        "utf-8",
        ByteArrayInputStream(ByteArray(0)),
    )

    /** An empty text/plain response with `Access-Control-Allow-Origin: *`. */
    fun corsEmptyResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        200,
        "OK",
        mapOf("Access-Control-Allow-Origin" to "*"),
        ByteArrayInputStream(ByteArray(0)),
    )

    /**
     * A request header, looked up case-insensitively (the WebView
     * hands the headers with canonical casing, but a fake / older
     * WebView may not). Null when absent.
     */
    fun requestHeader(request: WebResourceRequest, name: String): String? {
        val headers = request.requestHeaders
        headers[name]?.let { return it }
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) return value
        }
        return null
    }

    companion object {
        /** The rule name for a per-site blocked site (§2 step 6). */
        const val BLOCK_WEBSITE_RULE: String = "block-website"

        /** The rule name when the engine blocked without naming one. */
        const val DEFAULT_BLOCK_RULE: String = "ad-block"

        /** The Referer header name. */
        const val HEADER_REFERER: String = "Referer"

        /**
         * 1DM's URL normalisation for equality (`i.oj7.m7380`):
         * scheme-insensitive for http(s), `www.` stripped, authority
         * lower-cased, path dot-segments resolved, query + fragment
         * kept. Non-http(s) URLs (and unparseable ones) compare as
         * their trimmed literal.
         */
        fun normalizedUrlForComparison(url: String): String {
            val trimmed = url.trim()
            val uri = try {
                Uri.parse(trimmed)
            } catch (_: Exception) {
                return trimmed
            }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return trimmed
            val authority = (uri.encodedAuthority ?: "").lowercase().removePrefix("www.")
            val path = normalizePath(uri.encodedPath ?: "")
            val query = uri.encodedQuery?.let { "?$it" } ?: ""
            val fragment = uri.encodedFragment?.let { "#$it" } ?: ""
            return "$authority$path$query$fragment"
        }

        private fun normalizePath(path: String): String {
            val segments = ArrayDeque<String>()
            for (segment in path.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeLast()
                    else -> segments.addLast(segment)
                }
            }
            val joined = segments.joinToString("/")
            return if (joined.isEmpty()) "/" else "/$joined"
        }
    }
}
