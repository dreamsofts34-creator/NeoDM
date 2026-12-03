package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity

/**
 * A fresh link plus the validators observed for it (Phase 2.4, FR-007–
 * FR-009, data-model.md §3). A null validator is "not observed", never a
 * match or a mismatch — the engine skips it when checking the fresh link
 * against the stored row.
 */
data class RefreshedLink(
    val url: String,
    /** File name observed for the fresh URL; null when the implementor could not observe one. */
    val fileName: String?,
    /** Total size observed for the fresh URL; null when unknown. */
    val totalBytes: Long?,
    /** Strong ETag observed for the fresh URL; null when none. */
    val etag: String?,
    /**
     * Phase 5.5 (FR-534–FR-538, T133): the fresh playlist segment list,
     * when the refreshed link is a playlist manifest. The engine writes
     * these rows to `playlist_segments` for the segments that still
     * need downloading (the per-index path comparison in
     * `applyRefreshedLink` decides which restart). Null = not a
     * playlist refresh — the browser implementor always leaves it
     * null, and a null for a PLAYLIST row is a failed refresh (the
     * stale segment URLs would 410 again). Defaulted so every existing
     * construction compiles unchanged.
     */
    val segments: List<PlaylistSegmentInput>? = null,
    /**
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): the
     * service-worker drain for the fresh URL, when the page's
     * worker served the re-capture (the AUTO refresh path). The
     * engine stores it in `swDrains` and the resumed worker
     * drains it instead of fetching the fresh URL over plain
     * HTTP — a worker-only URL has no HTTP body to fetch. Null
     * = a plain HTTP refresh (unchanged behaviour). The drain is
     * single-use; whoever builds this link hands ownership to
     * the engine, which closes a never-started drain on cancel.
     */
    val swPrepared: SwPreparedDrain? = null,
)

/**
 * Expired-link refresh (Phase 2.4, FR-007, contract §3, research
 * Decision 5): exactly one link-refresh contract, defined in
 * `:core-engine` and injected from outside. The engine never knows who
 * implements it — the browser (Phase 4.4) and the extractor (Phase 5.5)
 * are implementors; no production implementor ships in this phase and
 * the contract is proven by a harness test double.
 *
 * The suspension MUST be cancellable (no swallowing of
 * `CancellationException`) so a user cancel ends the wait. The engine
 * calls this at most once per expiry; a failed refresh is never retried
 * by looping this call.
 *
 * Declared `fun` so test doubles (and later implementors) can use the
 * lambda syntax `LinkRefresher { download -> ... }`.
 */
fun interface LinkRefresher {
    /** Returns a fresh URL plus the validators observed for it, or null when refresh is impossible. */
    suspend fun refresh(download: DownloadEntity): RefreshedLink?
}
