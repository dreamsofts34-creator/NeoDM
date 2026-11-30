package com.dreamsofts.neodm.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 2.4 (FR-013, contract §5, research Decision 4): the per-host
 * `Retry-After` not-before map.
 *
 * A `Retry-After` received on 429 or 503 binds every worker to that host
 * — and every other download to that host: no new request to that host
 * may start before the interval elapses (capped at 300 s by
 * [com.dreamsofts.neodm.network.RetryAfter]). In-memory only, never
 * persisted: a process death ends the wait (a server that still
 * rate-limits answers 429 again). Host key is the lower-cased URL host.
 */
class HostWaitRegistry(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val notBeforeByHost = ConcurrentHashMap<String, Long>()

    /**
     * Records a wait for [host]: the stored not-before becomes
     * `max(existing, now + waitMs)`, so a longer wait never shrinks an
     * earlier one. Non-positive waits record nothing.
     */
    fun record(host: String, waitMs: Long) {
        if (waitMs <= 0) return
        val key = host.lowercase()
        val until = nowMs() + waitMs
        notBeforeByHost.merge(key, until) { a, b -> maxOf(a, b) }
    }

    /** The not-before epoch ms for [host], or null when no wait is recorded. */
    fun waitUntil(host: String): Long? = notBeforeByHost[host.lowercase()]

    /**
     * Milliseconds remaining before a new request to [host] may start,
     * or null when no wait is recorded. Never negative; 0 means the wait
     * has elapsed.
     */
    fun waitMs(host: String): Long? {
        val until = waitUntil(host) ?: return null
        return (until - nowMs()).coerceAtLeast(0)
    }

    companion object {
        /** Lower-cased host of [url], or null when the URL is malformed. */
        // Follow-up fix 2026-11-27: URI, not URL — URL rejects `ftps`,
        // so FTPS completions recorded no host (2.6) and no per-host
        // wait was ever applied to them (2.4/2.11).
        fun hostOf(url: String): String? = try {
            java.net.URI(url).host?.lowercase()
        } catch (_: Exception) {
            null
        }
    }
}
