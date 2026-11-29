package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.RefreshedLink

/**
 * The extractor `LinkRefresher` (Phase 5.5, FR-534–FR-538, contracts
 * §4.1–§4.2, T132/T133): the 2.4 contract, defined once in
 * `:core-engine` — no new refresh mechanism is built. The engine calls
 * it at most once per expiry; this implementor never retries internally
 * (one fetch + one parse per call) and never swallows a
 * `CancellationException`, so a user cancel ends the wait.
 *
 * What it does: re-fetches the row's manifest URL (the URL is the
 * manifest — the page URL, not a signed segment) and re-parses it, so
 * the fresh segment URLs come back in [RefreshedLink.segments]. The
 * engine's `applyRefreshedLink` decides, per segment index, whether
 * the fresh URL is the same content (same path, new signature → update
 * the URL and resume) or a changed segment (different path → restart
 * that segment, user told why).
 *
 * Scope: PLAYLIST rows only. A RANGE/STREAM row with `sourceType`
 * EXTRACTOR is a progressive file — its URL is the file, not a
 * manifest — so there is nothing to re-resolve; null is returned and
 * the engine fails it with `LINK_EXPIRED` (the same outcome as no
 * binding). DASH picks the highest-bandwidth video representation by
 * default (the row carries no representation id — Phase 5 has no
 * migration to store one); the engine's per-index path comparison
 * catches a representation change as a mismatch and restarts with
 * `REFRESHED_FILE_CHANGED`, never silently switching quality
 * mid-download.
 *
 * The manifest URL is stable (the page URL) — only the segment URLs
 * are signed and expire. If the manifest itself cannot be fetched
 * (its own URL expired, or the page is gone), null is returned. The
 * referrer fallback (re-extracting from the page when the manifest URL
 * itself is dead) is a follow-up, recorded in `logs/compile-5-5.md`.
 *
 * Never a background refresh (FR-537): this implementor is only ever
 * called from the engine's refresh await — an active download's
 * retry/refresh path.
 */
class ExtractorLinkRefresh(
    private val extractor: Extractor,
) : LinkRefresher {

    override suspend fun refresh(download: com.dreamsofts.neodm.data.DownloadEntity): RefreshedLink? {
        if (download.transferKind != TransferKind.PLAYLIST) return null
        val context = ExtractContext(
            userAgent = download.userAgent,
            referrer = download.referrer,
        )
        val manifest = manifestFor(download.url, context) ?: return null
        return when (val parsed = extractor.extractSegments(manifest, context)) {
            is ParseResult.Err -> null
            is ParseResult.Ok -> RefreshedLink(
                url = download.url,
                fileName = null,
                totalBytes = null,
                etag = null,
                segments = parsed.value.segments,
            )
        }
    }

    /**
     * The manifest for a URL: the suffix names the kind when it is
     * there (`.m3u8` / `.mpd` on the path, before any query); a
     * suffix-less manifest URL is sniffed through `extract()` — its
     * manifests list carries the kind.
     */
    private suspend fun manifestFor(url: String, context: ExtractContext): Manifest? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        if (path.endsWith(".m3u8")) return Manifest(url, ManifestKind.HLS)
        if (path.endsWith(".mpd")) return Manifest(url, ManifestKind.DASH)
        return when (val result = extractor.extract(url, context)) {
            is ExtractResult.Success -> result.manifests.firstOrNull()
            else -> null
        }
    }
}
