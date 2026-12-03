package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The reported resource-type hints (spec 025 §3.5; gap fix
 * 2026-12-03, B2): what the RESOURCE_TYPE_HINTS document-start
 * script saw.
 *
 * The script reports script/stylesheet URLs whose extension does
 * NOT reveal their type (an extension-less `/app.js?id=2` served
 * as JavaScript, a `/theme` served as CSS) in batches of 32 via
 * `JsBridge.reportResourceUrls(topDocUrl, generation, urls,
 * isCss)`. The bridge forwards each batch here; the pipeline's
 * step 11 consults it ([hintFor]) before the engine's own hint,
 * so a later intercept of the same URL is classified SCRIPT or
 * STYLESHEET instead of OTHER — the extension hint alone would
 * have said OTHER, and the Grabber/sniffer would have missed a
 * script the page actually loaded.
 *
 * One instance per tab (owned by the tab's
 * [com.dreamsofts.neodm.fulguris.view.WebPageClient], next to the
 * [DocumentGeneration] it reads). Reports are stamped with the
 * generation they arrived under: a report for an OLDER generation
 * than the current document is stale (the document it described
 * is gone) and is dropped; [clear] drops everything when a new
 * document starts. Entries are keyed by URL (fragment stripped —
 * the script already strips it, this is the second line of
 * defence).
 *
 * Thread-safe: reports arrive on the WebView's JS-bridge thread,
 * reads happen on the network threads (inside
 * `shouldInterceptRequest`).
 */
class ReportedResourceHints(
    /** The current document's generation (the tab's [DocumentGeneration.current]). */
    private val currentGeneration: () -> Long,
) {
    private data class Entry(val hint: ResourceTypeHint, val generation: Long)

    private val hints = mutableMapOf<String, Entry>()

    /**
     * Record one reported batch. Returns true when the batch was
     * consumed (generation current, at least one URL); false when
     * the batch is stale (an older generation) or empty. A stale
     * batch is dropped silently — the document it described no
     * longer exists, and its URLs may mean something else now.
     */
    fun record(generation: Long, urls: List<String>, isCss: Boolean): Boolean {
        if (generation < 0 || generation < currentGeneration()) return false
        if (urls.isEmpty()) return false
        val hint = if (isCss) ResourceTypeHint.STYLESHEET else ResourceTypeHint.SCRIPT
        synchronized(hints) {
            for (url in urls) {
                val key = url.substringBefore('#')
                if (key.isNotBlank()) hints[key] = Entry(hint, generation)
            }
            // Wake any [awaitHint] waiters for these URLs (B5).
            // (Kotlin's Any hides wait/notify — the cast is the
            // standard way to reach java.lang.Object's monitor.)
            (hints as Object).notifyAll()
        }
        return true
    }

    /** The reported hint for [url], or null when nothing reported it (for the current document). */
    fun hintFor(url: String): ResourceTypeHint? {
        val key = url.substringBefore('#')
        val entry = synchronized(hints) { hints[key] } ?: return null
        if (entry.generation != currentGeneration()) return null
        return entry.hint
    }

    /**
     * The reported hint for [url], waiting boundedly for the
     * document-start script to report it (gap fix 2026-12-03, B5
     * — 1DM's `DocumentResourceHints.await`, called from the
     * step-12 waiter `LightningView.awaitResourceTypeHint`):
     *
     * - Only `http(s)` URLs wait (1DM's `isHttpUrl` gate); anything
     *   else returns null immediately.
     * - A negative [generation] (no document yet) returns null
     *   immediately — there is nothing to wait for.
     * - Returns the hint the moment the script reports this URL
     *   under [generation] (a `record` wakes the wait).
     * - Returns null when [isStale] says the wait is pointless
     *   (the document moved on — the caller passes "the current
     *   generation is no longer [generation]") or when
     *   [timeoutMs] elapses — the caller then falls back to the
     *   engine / extension hint.
     *
     * The wait is a `wait()` on the hints monitor with
     * [pollMs] slices (1DM polls with `LockSupport.parkNanos`
     * every 20 ms for up to 200 ms total — the same two
     * constants, as [HINT_WAIT_MS] / [HINT_POLL_MS]); the
     * network thread is never parked past the deadline, and the
     * JS-bridge thread that records the report is never blocked
     * by the wait.
     */
    fun awaitHint(
        url: String,
        generation: Long,
        isStale: () -> Boolean = { false },
        timeoutMs: Long = HINT_WAIT_MS,
        pollMs: Long = HINT_POLL_MS,
    ): ResourceTypeHint? {
        if (generation < 0) return null
        val lower = url.trim().lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val key = url.substringBefore('#')
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(hints) {
            while (true) {
                val entry = hints[key]
                if (entry != null && entry.generation == generation) return entry.hint
                if (isStale()) return null
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                try {
                    (hints as Object).wait(minOf(pollMs, remaining))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
    }

    /** Drop every recorded hint (a new document started). */
    fun clear() {
        synchronized(hints) {
            hints.clear()
            // Wake any [awaitHint] waiters: their entries are gone
            // and the generation has moved on (B5).
            (hints as Object).notifyAll()
        }
    }

    companion object {
        /**
         * 1DM's `DocumentResourceHints` await budget: 200 ms total
         * (`0xbebc200` ns inline in `await`), polling every 20 ms
         * (`HINT_POLL_NANOS = 0x1312d00` ns).
         */
        const val HINT_WAIT_MS: Long = 200L
        const val HINT_POLL_MS: Long = 20L
    }
}
