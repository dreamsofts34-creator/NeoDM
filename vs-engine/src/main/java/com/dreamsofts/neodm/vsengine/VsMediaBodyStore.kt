package com.dreamsofts.neodm.vsengine

/**
 * Captured in-page response bodies (VS Engine step 4 — 1DM §3.1 +
 * §5.2: `handleM3u8Url(..., body, ...)` reports the response WITH
 * the body already read in-page, so no native re-fetch is ever
 * needed).
 *
 * The injection script's fetch/XHR hooks send manifest-ish bodies
 * here ([VsRegistry.onMediaBody]); [VsSnifferEngine.fetchText]
 * consults the store FIRST, before any network request — a
 * playlist the page already fetched (and the native client would
 * 403 on) resolves with zero network requests.
 *
 * Per-page (the registry owns one instance per tab and clears it
 * in `startPage`). Bodies are capped at [MAX_BODY_CHARS] each
 * (1DM's exact 2,097,152-byte cap) and the store holds at most
 * [MAX_ENTRIES] bodies (LRU — NeoDM's own memory safety, so a
 * page that streams manifests cannot grow it without limit).
 */
interface VsMediaBodyStore {

    /** The captured body for [url] (exact URL, then fragment-stripped), or null. */
    fun bodyFor(url: String): String?

    /** Stores [body] for [url] (truncated to [MAX_BODY_CHARS]). */
    fun store(url: String, body: String)

    /** Drops every body (new page). */
    fun clear()

    companion object {
        /** 1DM's exact fetch-body cap: 2,097,152 bytes. */
        const val MAX_BODY_CHARS: Int = 2_097_152

        /** No bodies (tests, hosts without the injection script). */
        val NONE: VsMediaBodyStore = object : VsMediaBodyStore {
            override fun bodyFor(url: String): String? = null
            override fun store(url: String, body: String) = Unit
            override fun clear() = Unit
        }
    }
}

/** The in-memory [VsMediaBodyStore]. Thread-safe. */
class InMemoryVsMediaBodyStore(
    private val maxEntries: Int = MAX_ENTRIES,
) : VsMediaBodyStore {

    private val bodies = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > maxEntries
    }

    @Synchronized
    override fun bodyFor(url: String): String? =
        bodies[url] ?: bodies[url.substringBefore('#')]

    @Synchronized
    override fun store(url: String, body: String) {
        if (url.isBlank() || body.isBlank()) return
        bodies[url.substringBefore('#')] = body.take(VsMediaBodyStore.MAX_BODY_CHARS)
    }

    @Synchronized
    override fun clear() {
        bodies.clear()
    }

    companion object {
        /** The per-page cap for stored bodies. */
        const val MAX_ENTRIES: Int = 64
    }
}
