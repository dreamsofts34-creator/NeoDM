package com.dreamsofts.neodm.runtime

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 6.4 (spec 011, FR-641–FR-647; contracts §5): the verdict of
 * the periodic dead-link health check, per download.
 *
 * - HEALTHY: the probe answered 2xx — the link is alive.
 * - DEAD: the probe answered 404/410 — the link is gone. The list
 *   offers the refresh path for these (the engine's 2.4 LinkRefresher
 *   via resume).
 * - UNKNOWN: the host was unreachable, the probe timed out, or the
 *   status was ambiguous (401/403/5xx) — "could not check", never a
 *   false DEAD (FR-646).
 * - NOT_CHECKED: the URL was never probed — a single-use signed URL
 *   (`expires=` / `signature=` / `token=` / `auth=` params, FR-643)
 *   the check must not kill. The list shows "not checked — single-use
 *   link".
 *
 * In-memory only, like the health bus: the verdicts are a live view
 * of the last worker run, not durable state — a process death clears
 * them and the next worker run re-probes. The worker writes, the
 * downloads list reads. Never persisted, never synced.
 */
enum class LinkHealthVerdict {
    HEALTHY,
    DEAD,
    UNKNOWN,
    NOT_CHECKED,
}

data class LinkHealth(
    val downloadId: Long,
    val verdict: LinkHealthVerdict,
    /** One-line human reason, shown in the list (e.g. "link dead — refresh available"). */
    val reason: String,
    /** Epoch ms of the probe. */
    val checkedAtMs: Long,
) {
    /** Whether the list offers the refresh action for this verdict (DEAD only). */
    val refreshAvailable: Boolean get() = verdict == LinkHealthVerdict.DEAD
}

class LinkHealthStore {
    private val _health = MutableStateFlow<Map<Long, LinkHealth>>(emptyMap())
    private val perId = ConcurrentHashMap<Long, MutableStateFlow<LinkHealth?>>()

    /** All verdicts, keyed by download id (the list reads this). */
    fun observeAll(): StateFlow<Map<Long, LinkHealth>> = _health.asStateFlow()

    /** One download's verdict (null = never checked). */
    fun observe(id: Long): StateFlow<LinkHealth?> =
        perId.getOrPut(id) { MutableStateFlow(_health.value[id]) }.asStateFlow()

    /** The latest verdict for one download, or null when never checked. */
    fun get(id: Long): LinkHealth? = _health.value[id]

    /** Records one verdict (the worker's write path). */
    fun update(health: LinkHealth) {
        _health.value = _health.value + (health.downloadId to health)
        perId.getOrPut(health.downloadId) { MutableStateFlow(null) }.value = health
    }

    /** Clears one download's verdict (on remove). */
    fun clear(downloadId: Long) {
        _health.value = _health.value - downloadId
        perId[downloadId]?.value = null
    }
}
