package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The AJAX-consumed marker store (spec 025 Batch B, §2 step 7 —
 * 1DM's `LightningView.isXHRConsumeAndGet(url, method)`).
 *
 * The §3.1 AJAX/fetch override captures a request in the page and
 * reports it through the JsBridge; the bridge marks the (URL,
 * method) pair here, and the pipeline consumes it exactly once when
 * the same request arrives at `shouldInterceptRequest` — the flag
 * tells the engine the request was already captured, so it is not
 * double-counted.
 *
 * Batch B builds the store and the pipeline's consume side. Nothing
 * marks entries yet (the AJAX override is Batch D); until then
 * [consumeAndGet] always returns false and the pipeline behaves
 * exactly as if no override existed.
 *
 * One pipeline (one tab) owns one tracker. Thread-safe.
 */
class XhrConsumedTracker {

    private val consumed = mutableSetOf<Pair<String, String>>()

    /** Mark ([url], [method]) as captured by the AJAX override. */
    @Synchronized
    fun markConsumed(url: String, method: String) {
        consumed.add(url to method)
    }

    /**
     * True once for a marked ([url], [method]) — the entry is removed
     * on the first read, so a retry / re-issue is not mistaken for the
     * captured request.
     */
    @Synchronized
    fun consumeAndGet(url: String, method: String): Boolean =
        consumed.remove(url to method)
}
