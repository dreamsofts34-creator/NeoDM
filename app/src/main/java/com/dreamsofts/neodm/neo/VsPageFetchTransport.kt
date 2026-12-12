package com.dreamsofts.neodm.neo

import android.webkit.WebView
import com.dreamsofts.neodm.vsengine.PageFetchResult
import com.dreamsofts.neodm.vsengine.VsPageFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lane G1 (build-11 phone verdict, 2026-12-11): the in-page playlist
 * fallback — the 1DM model. 1DM's JS layer reports the m3u8 URL *with
 * the response body already read in-page* (`handleM3u8Url(..., body,
 * ...)` → `setM3u8(body, mime)`, `1dm-parity.md` §3.1) instead of
 * re-fetching the playlist from native code with a bare client.
 *
 * The page's own `fetch(url, {credentials:'include'})` runs with the
 * page's full session — the WebView's cookies (including HttpOnly
 * ones, which native code cannot read), the page Referer, the page UA,
 * and any clearance/session state the native client does not have — so
 * a playlist the direct fetch cannot reach (403, redirect loop, bot
 * check) usually loads here.
 *
 * Used ONLY as a fallback: [com.dreamsofts.neodm.vsengine.VsSnifferEngine.fetchText]
 * tries the direct OkHttp fetch first and calls this only when it
 * fails. A null return means the in-page fetch failed too (CORS, CSP,
 * timeout, dead WebView) — the direct failure reason then stands in
 * the resolve error. One instance per tab WebView; the host wires it
 * into the tab's sniffer in `FulgurisBrowserHost.wireVsForTab`.
 *
 * Fresh NeoDM code (the interface is ours; the transport is ours).
 */
class VsPageFetchTransport(
    private val webView: WebView,
) : VsPageFetcher {

    private val pending = ConcurrentHashMap<String, CompletableDeferred<PageFetchResult?>>()
    private val nextId = AtomicInteger(0)

    /** Called by `VsDomBridge.onPageFetchResult` on the JS bridge thread. */
    fun complete(requestId: String, ok: Boolean, body: String?, finalUrl: String? = null) {
        pending.remove(requestId)?.complete(
            if (ok && body != null) PageFetchResult(body, finalUrl.orEmpty()) else null,
        )
    }

    override suspend fun fetchText(url: String): PageFetchResult? {
        val requestId = "vs${nextId.incrementAndGet()}"
        val deferred = CompletableDeferred<PageFetchResult?>()
        pending[requestId] = deferred
        try {
            val script = buildFetchScript(requestId, url)
            // evaluateJavascript must run on the main thread; the
            // guard keeps a dead WebView from throwing into the caller.
            withContext(Dispatchers.Main) {
                runCatching { webView.evaluateJavascript(script, null) }
            }
            return withTimeoutOrNull(PAGE_FETCH_TIMEOUT_MS) { deferred.await() }
                ?.let { it.copy(body = it.body.take(MAX_PAGE_FETCH_CHARS)) }
        } catch (_: Exception) {
            return null
        } finally {
            pending.remove(requestId)
        }
    }

    companion object {
        /** In-page fetch timeout (the direct fetch already tried 10 s connect/read). */
        const val PAGE_FETCH_TIMEOUT_MS: Long = 15_000L
        /** Max playlist body kept from the page (same 2 MB cap as the direct fetch). */
        const val MAX_PAGE_FETCH_CHARS: Int = 2_000_000
    }

    /**
     * Internal for tests: the script must carry `referrerPolicy: 'no-referrer'` (step 1b)
     * and must return `r.url` as the final URL (B11, P1-4).
     */
    internal fun buildFetchScript(requestId: String, url: String): String {
        // JSONObject.quote escapes the values for safe embedding in the
        // JS literal (no string concatenation of raw URLs into code).
        val u = JSONObject.quote(url)
        val id = JSONObject.quote(requestId)
        return "(function(){var u=$u;var id=$id;" +
            // referrerPolicy 'no-referrer' (build-14 phone verdict):
            // the browser would otherwise send the top page as
            // Referer — the same poison Referer that 403'd the
            // direct fetch (twimg anti-hotlink). Cookies still
            // travel (credentials:'include').
            "fetch(u,{credentials:'include',redirect:'follow',referrerPolicy:'no-referrer'})" +
            // B11 (CP-VS-6, P1-4): the page's fetch follows
            // redirects itself — `r.url` is the FINAL URL after
            // the redirect chain, and it travels back as the 4th
            // argument so relative segment URLs resolve against
            // the host the body actually came from. The failure
            // paths pass '' (the sniffer falls back to the
            // requested URL then).
            ".then(function(r){if(!r.ok){window.VsSniffer.onPageFetchResult(id,false,'','');return;}" +
            "return r.text().then(function(t){window.VsSniffer.onPageFetchResult(id,true,t,r.url);});})" +
            ".catch(function(){window.VsSniffer.onPageFetchResult(id,false,'','');});})();"
    }
}
