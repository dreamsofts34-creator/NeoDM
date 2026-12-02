package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The per-tab referer + GET-header cache (spec 025 Batch B, §2 steps
 * 16–17 — 1DM's `LightningView.referers` and `urlHeadersCache`).
 *
 * The §9 download hand-off reuses the page's headers/cookies from
 * here (`getReferer(url)` / `getAdditionalHeaders(url)` on the tab
 * view in 1DM; Batch G1 reads this store through the tab).
 *
 * The store is per-tab and in-memory (the tab owns one instance —
 * [WebPageTab.requestContext] — exactly like 1DM's view-owned maps).
 * The planning lane's parity row lists `:feature-browser` as the
 * owner, but the tab is constructed inside `:fulguris-core`
 * ([TabsManager]) which cannot see `:feature-browser`, so the
 * interface + implementation live here; Batch F/G1 read them through
 * the tab, as 1DM reads them through the view.
 *
 * Entries are bounded ([MAX_ENTRIES], LRU eviction): a page that
 * fires thousands of requests must not grow the map without limit
 * on a low-end phone. The bound is NeoDM's own memory safety, not a
 * 1DM behaviour (1DM states no bound for these two maps).
 */
interface RequestContextStore {

    /**
     * Record the referer for [url] (§2 step 16). Only called when
     * the Referer header is non-empty.
     */
    fun recordReferer(url: String, referer: String, method: String)

    /** The recorded referer for [url], or null. */
    fun refererFor(url: String): RefererEntry?

    /**
     * Cache the request headers for a GET [url] (§2 step 17). An
     * empty map REMOVES the entry (1DM: cached "or removed when
     * empty").
     */
    fun cacheHeaders(url: String, headers: Map<String, String>)

    /** The cached headers for [url], or null. A snapshot copy. */
    fun headersFor(url: String): Map<String, String>?

    /** Drop every entry (tab closed / reset). */
    fun clear()
}

/** One referer record: the Referer header value + the request method. */
data class RefererEntry(val referer: String, val method: String)

/** The in-memory [RequestContextStore]. Thread-safe. */
class InMemoryRequestContextStore(
    private val maxEntries: Int = MAX_ENTRIES,
) : RequestContextStore {

    private val referers = object : LinkedHashMap<String, RefererEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RefererEntry>): Boolean =
            size > maxEntries
    }
    private val headerCache = object : LinkedHashMap<String, Map<String, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>): Boolean =
            size > maxEntries
    }

    @Synchronized
    override fun recordReferer(url: String, referer: String, method: String) {
        referers[url] = RefererEntry(referer, method)
    }

    @Synchronized
    override fun refererFor(url: String): RefererEntry? = referers[url]

    @Synchronized
    override fun cacheHeaders(url: String, headers: Map<String, String>) {
        if (headers.isEmpty()) {
            headerCache.remove(url)
        } else {
            headerCache[url] = headers.toMap()
        }
    }

    @Synchronized
    override fun headersFor(url: String): Map<String, String>? = headerCache[url]?.toMap()

    @Synchronized
    override fun clear() {
        referers.clear()
        headerCache.clear()
    }

    companion object {
        /** The per-tab cap for each map (referers, header cache). */
        const val MAX_ENTRIES: Int = 512
    }
}
