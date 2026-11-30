package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.PresenceProvider
import java.util.concurrent.ConcurrentHashMap

/**
 * Speed limiter (Phase 2.5, data-model.md §2.2, contracts §1.1/§1.9–§1.10,
 * research Decision 2.5-6). Holds the buckets; `:core-engine` owns the
 * wiring (wrap at the two read sites) and the settings observation
 * (`EngineSettings` Flow → the rates here).
 *
 * - One global bucket, shared by all HTTP downloads; one per-download
 *   bucket per running download, keyed by download id — not by segment, so
 *   a re-split never touches bucket state.
 * - Effective rate = min(per-download cap, global cap). A null/0 rate is
 *   unlimited for that bucket: the per-download bucket is removed and the
 *   global bucket's [TokenBucket.acquire] returns at once.
 * - Per-download buckets are pruned when the download leaves RUNNING
 *   (terminal, pause, cancel) — the engine calls [prune]; a stale bucket
 *   is never consulted again.
 * - Presence is read per acquire (a volatile `StateFlow` read, no
 *   allocation). Away + the full-speed-when-away toggle on bypasses both
 *   buckets. The toggle defaults OFF; [fullSpeedWhenAway] is a live read
 *   supplied by the engine, not a snapshot taken here.
 *
 * No bucket reference exists in `:feature-torrent` and no interceptor
 * throttling exists anywhere — the wrap point is the response `Source`
 * only (contracts §1.10).
 */
class SpeedLimiter(
    private val presenceProvider: PresenceProvider,
    /** Live read of the full-speed-when-away toggle (default OFF). */
    private val fullSpeedWhenAway: () -> Boolean = { false },
) {
    private val globalBucket = TokenBucket(0)
    private val perDownloadBuckets = ConcurrentHashMap<Long, TokenBucket>()

    /** Sets the global cap, bytes/sec. Null/0 = unlimited. */
    fun setGlobalRate(rateBytesPerSec: Long?) {
        globalBucket.setRate(rateBytesPerSec ?: 0)
    }

    /**
     * Sets a download's cap, bytes/sec. Null/0 = unlimited: the bucket is
     * removed. Otherwise the bucket is created on first call or has its
     * rate swapped live (existing tokens kept, per [TokenBucket.setRate]).
     */
    fun setDownloadRate(downloadId: Long, rateBytesPerSec: Long?) {
        val rate = rateBytesPerSec ?: 0
        if (rate <= 0) {
            perDownloadBuckets.remove(downloadId)
            return
        }
        perDownloadBuckets.compute(downloadId) { _, existing ->
            existing?.also { it.setRate(rate) } ?: TokenBucket(rate)
        }
    }

    /** Drops a download's bucket when it leaves RUNNING. */
    fun prune(downloadId: Long) {
        perDownloadBuckets.remove(downloadId)
    }

    /**
     * Acquires [bytes] tokens for one read of [downloadId]: per-download
     * bucket first, then the global bucket. Returns at once when both
     * buckets are unlimited or the full-speed-when-away bypass applies.
     * Parks in ≤100 ms slices; [isActive] is checked every slice and
     * [onWaitSlice] is invoked every slice (see [TokenBucket.acquire]).
     */
    fun acquire(
        downloadId: Long,
        bytes: Int,
        isActive: () -> Boolean,
        onWaitSlice: (() -> Unit)? = null,
    ) {
        if (bytes <= 0) return
        if (isBypassed()) {
            // Phase 2.5 (combined-gate fix for US-5.4): a bypassed
            // acquire must still refresh both buckets' refill clocks.
            // TokenBucket credits elapsed monotonic time on the next
            // acquire, so without this the first acquire after the user
            // returns would credit the whole away duration (up to a
            // full capacity burst — 2 MiB at a 2 MiB/s cap) and the cap
            // would not bind again at once ("when the user returns, the
            // caps apply again"). Refreshing spends nothing and keeps
            // tokens where steady flow left them (~empty).
            perDownloadBuckets[downloadId]?.refresh()
            globalBucket.refresh()
            return
        }
        perDownloadBuckets[downloadId]?.acquire(bytes, isActive, onWaitSlice)
        globalBucket.acquire(bytes, isActive, onWaitSlice)
    }

    private fun isBypassed(): Boolean =
        fullSpeedWhenAway() && !presenceProvider.isPresent.value
}
