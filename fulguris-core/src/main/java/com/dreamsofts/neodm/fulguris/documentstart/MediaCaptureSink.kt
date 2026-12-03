package com.dreamsofts.neodm.fulguris.documentstart

/**
 * The media-capture sink (spec 025 Batch D, §3/§6 — the
 * `Connect`/`Extract` tasks 1DM runs on its service executor, in
 * NeoDM's words).
 *
 * The [JsBridge] decides WHAT a captured response is (playlist,
 * media link, small-JSON URLs, body to extract) from the
 * `handleM3u8Url` decision tree; this sink receives the decision.
 * Batch D ships a no-op default ([NO_OP]); Batch F wires the real
 * sniffer/Grabber (which turns these into captured links and the
 * media sheet). Every method has a default no-op body, so a
 * consumer implements only what it needs.
 */
interface MediaCaptureSink {

    /**
     * A playlist capture (the `Connect` task with `setM3u8`): the
     * URL is a playlist (`.m3u8`/`.mpd`, a playlist MIME, a
     * `#EXTM3U` body, or a null/short body). [body] may be null
     * (the sink probes the URL itself in that case).
     * [requestHeaders] are the page's captured request headers for
     * the response (gap fix 2026-12-03, Gap 6 — the bridge used to
     * drop them; the Connect probe sends them) — empty when the
     * input had none.
     */
    fun onPlaylistFound(
        url: String,
        body: String?,
        mime: String,
        topDocUrl: String,
        requestHeaders: Map<String, String> = emptyMap(),
    ) {}

    /**
     * A standalone media/downloadable link (the `Connect` task,
     * AJAX flag, no m3u8): a file the user can download. Fragments
     * (`.ts`/`.m4s`) are NEVER reported here — they are muxed
     * later from the playlist. [requestHeaders] are the page's
     * captured request headers (gap fix 2026-12-03, Gap 6).
     */
    fun onMediaLinkFound(
        url: String,
        filename: String,
        mime: String,
        contentLength: Long?,
        topDocUrl: String,
        requestHeaders: Map<String, String> = emptyMap(),
    ) {
    }

    /** URLs scanned out of a small JSON response body. */
    fun onUrlsFoundInJson(pageUrl: String, urls: List<String>) {}

    /** A non-playlist body to extract links from (the `Extract` task). */
    fun onExtractBody(url: String, body: String, topDocUrl: String) {}

    companion object {
        /** The default sink: drops everything (Batch F replaces it). */
        val NO_OP: MediaCaptureSink = object : MediaCaptureSink {}
    }
}
