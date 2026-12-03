package com.dreamsofts.neodm.browser

/**
 * One captured media/downloadable link (spec 025 Batch F, §5/§6 —
 * the sniffer's unified per-tab store).
 *
 * 1DM's sniffer has three inputs and one list: the intercept records
 * per tab (`LightningView.resourceList`), the document-start engine
 * (AJAX/fetch captures through `JSInterface.handleM3u8Url`), and the
 * service-worker bridge. NeoDM had only the first input, and only as
 * a URL suffix — no MIME, no size, no dynamic/iframe/service-worker
 * links. This model is what all three inputs feed, and what the
 * Grabber lists.
 *
 * A link is deduped by URL per tab (first-seen wins, but a later
 * capture carrying MORE information — a real MIME/size from the AJAX
 * response or the Connect probe — upgrades the stored entry instead
 * of duplicating it).
 *
 * @param origin which input found the link.
 * @param servedByServiceWorker true when the link's bytes CAN come
 *  through the page's service worker — the tab's worker is installed
 *  and controlling, and the URL is same-origin with the page — so
 *  the download hand-off prepares it through the bridge instead of
 *  fetching over plain HTTP (which would 404 or return the wrong
 *  body). Set at capture time when the worker can serve the URL, or
 *  when a prepare succeeds; the mark is sticky through merges.
 * @param headers the captured request headers (from the AJAX input),
 *  for the Connect probe — empty when the input had none.
 * @param durationMs media duration in ms, when known (a playlist's
 *  duration from its manifest, or a probed `Content-Duration`).
 * @param resolution e.g. "1920x1080" for a video variant, when known.
 * @param language the subtitle/audio language tag, when known.
 */
enum class CaptureOrigin {
    INTERCEPT,
    AJAX,
    SERVICE_WORKER,
    PROBE,
}

data class CapturedLink(
    val url: String,
    val pageUrl: String,
    val kind: MediaKind,
    val mimeType: String?,
    val sizeBytes: Long?,
    val filename: String?,
    val origin: CaptureOrigin,
    val servedByServiceWorker: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val durationMs: Long? = null,
    val resolution: String? = null,
    val language: String? = null,
) {
    /**
     * Merges a later capture of the same URL into this one: the
     * later capture's non-null MIME/size/filename/duration win
     * (they are the response's truth; the first capture may have
     * been a bare intercept record), the earlier origin is kept
     * unless the later one is more specific (AJAX > INTERCEPT,
     * SERVICE_WORKER > AJAX, PROBE upgrades either).
     */
    fun upgradeWith(later: CapturedLink): CapturedLink {
        if (later.url != url) return this
        val laterOriginWins = when {
            later.origin == CaptureOrigin.SERVICE_WORKER -> true
            later.origin == CaptureOrigin.AJAX && origin == CaptureOrigin.INTERCEPT -> true
            later.origin == CaptureOrigin.PROBE && origin != CaptureOrigin.SERVICE_WORKER -> true
            else -> false
        }
        return copy(
            mimeType = later.mimeType ?: mimeType,
            sizeBytes = later.sizeBytes ?: sizeBytes,
            filename = later.filename ?: filename,
            durationMs = later.durationMs ?: durationMs,
            resolution = later.resolution ?: resolution,
            language = later.language ?: language,
            origin = if (laterOriginWins) later.origin else origin,
            servedByServiceWorker = servedByServiceWorker || later.servedByServiceWorker,
            headers = if (later.headers.isNotEmpty()) later.headers else headers,
        )
    }
}
