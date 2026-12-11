package com.dreamsofts.neodm.vsengine

/**
 * The intercept-time referer + header record for one URL (VS Engine
 * step 2 — 1DM §2 steps 16–17: `referers.put(url, ...)` +
 * `urlHeadersCache`).
 *
 * The pipeline already records these per tab
 * (`:fulguris-core` `RequestContextStore`, fed by
 * `RequestPipeline` steps 16–17 on every intercept); this
 * interface is the seam through which the registry reads them.
 * The module stays Android-free: the app adapts the tab's store
 * (`TabInterceptRecords` in `:app`). The recorded Referer is the
 * ACTUAL request's Referer — the iframe document's URL when the
 * request came from an iframe — which is the value 1DM hands off.
 *
 * Records are per-page: the pipeline clears the store on a new
 * main-frame navigation (step 6), so a lookup never returns the
 * previous page's Referer for the same URL.
 */
fun interface VsInterceptRecords {

    /** The recorded intercept for [url] (exact URL, then fragment-stripped), or null. */
    fun recordFor(url: String): VsInterceptRecord?

    companion object {
        /** No records (tests, hosts without a pipeline store). */
        val NONE: VsInterceptRecords = VsInterceptRecords { null }
    }
}

/** One recorded intercept: the request's own Referer, method, headers and frame context. */
data class VsInterceptRecord(
    /** The request's Referer header (the requesting document's URL). */
    val referer: String,
    /** The request method (GET, POST, …). */
    val method: String,
    /** The request headers as intercepted (GET only — the pipeline caches GET headers). */
    val headers: Map<String, String> = emptyMap(),
    /** True when the request came from a subdocument (iframe). */
    val isSubdocument: Boolean = false,
)
