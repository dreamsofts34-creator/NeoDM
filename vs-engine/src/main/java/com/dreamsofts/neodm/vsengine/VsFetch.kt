package com.dreamsofts.neodm.vsengine

/**
 * The outcome of one playlist/manifest fetch ([VsSnifferEngine.fetchText]).
 *
 * Lane G1 (build-11 phone verdict, 2026-12-11): the old `String?` return
 * collapsed every failure — HTTP status, redirect, timeout, DNS — into
 * `null`, so the phone log only ever said "Unable to fetch HLS playlist"
 * and the cause was unknowable. The resolver turns these into errors
 * that name the reason (status / exception + host, never the full URL).
 */
sealed interface VsFetchResult {
    /** The body, plus the final URL after redirects (relative segment
     *  URLs resolve against it, not the requested URL). */
    data class Ok(val body: String, val finalUrl: String) : VsFetchResult
    /** A non-2xx, non-redirect HTTP response (redirects are followed
     *  inside the fetch; this is what is left when there is no
     *  Location to follow, or the page fallback also failed). */
    data class Http(val status: Int) : VsFetchResult
    /** The transport threw (timeout, DNS, TLS, redirect loop, …). */
    data class Failed(val error: Throwable) : VsFetchResult
}

/**
 * Fetches a URL through the page itself (the page's own `fetch()` with
 * `credentials: 'include'`), so the request carries the page's full
 * session: the WebView's cookies (including HttpOnly ones), the page
 * Referer, the page UA, and any clearance/session state the native
 * OkHttp client does not have.
 *
 * Lane G1: the in-page fallback (the 1DM model — 1DM's JS layer reports
 * the m3u8 URL *with the response body already read in-page*
 * (`handleM3u8Url(..., body, ...)` → `setM3u8(body, mime)`) instead of
 * re-fetching the playlist from native code with a bare client; see
 * `1dm-parity.md` §3.1). Used ONLY as a fallback: [VsSnifferEngine]
 * tries the direct OkHttp fetch first and calls this only when it
 * fails. A null return means the in-page fetch failed too (CORS, CSP,
 * timeout, dead WebView) — the direct failure reason stands.
 *
 * Fresh code written for NeoDM (the interface is ours; the app's
 * implementation is `VsPageFetchTransport` in `:app`).
 */
fun interface VsPageFetcher {
    suspend fun fetchText(url: String): String?

    companion object {
        /** No in-page fetch. Used by tests and by hosts without a WebView. */
        val NONE: VsPageFetcher = VsPageFetcher { null }
    }
}
