package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.fulguris.documentstart.MediaCaptureSink
import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier
import com.dreamsofts.neodm.fulguris.pipeline.InterceptedResource
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.sw.ServiceWorkerDownloadBridge
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI

/**
 * Media sniffer (Phase 4.3, T039; FR-416–FR-421, contracts §3.1–§3.2;
 * spec 025 Batch F, §5/§6 — 1DM's 3-input sniffer, re-implemented
 * clean-room).
 *
 * The old sniffer was URL-suffix-only: `shouldInterceptRequest`
 * exposes the URL, method and request headers — NOT the response
 * MIME — so FR-416's "MIME" was satisfied by the extension → MIME
 * table and size was always null. 1DM's sniffer sees the RESPONSE:
 * it has three inputs and one per-tab list.
 *
 * 1. **Intercept records** (Batch B's `TabResourceList`): every
 *    non-localhost response becomes a record via `addResource`.
 *    The record carries the URL, method, type hint, and whether the
 *    ad-blocker blocked it — but still no response MIME/size for a
 *    pass-through request (the pipeline only sees the request), so
 *    intercept captures carry the extension-table MIME and a null
 *    size until a later input upgrades them.
 * 2. **The document-start engine** (Batch D's `JsBridge`): the
 *    `handleM3u8Url` decision tree calls this class through
 *    [MediaCaptureSink] — playlist captures carry the real
 *    `Content-Type` and `Content-Length` from the page, JSON bodies
 *    are scanned for dynamic links, and non-playlist bodies are
 *    extracted for links.
 * 3. **The service-worker bridge** (Batch E): a link the page's
 *    worker serves is prepared through [prepareServiceWorkerDownload];
 *    the bridge's `onReady` hands the stream to the download
 *    hand-off (Batch G1) instead of the normal HTTP fetch.
 *
 * The **Connect** task ([MediaProber]) resolves what a capture
 * really is: a HEAD/GET with the captured headers returns the final
 * URL, the real MIME, the size, and the filename. That is the
 * MIME/size detection NeoDM lacked — the Grabber lists a link only
 * after the probe (or the AJAX response) has confirmed it.
 *
 * Observations are per-tab, in-memory only, cleared with the tab,
 * never persisted (FR-420, contracts §3.4). The Room-backed
 * Grabber in 1DM's parity row is a DOCUMENTED DEVIATION: 1DM's
 * `LightningView.resourceList` is itself an in-memory list, not a
 * DB table — per-tab data is ephemeral (cleared on navigation) and
 * persisting it would leak cross-tab/session data for no
 * user-visible benefit. The store here is in-memory; the Grabber
 * reads it live.
 *
 * Hot path (FR-421): the suffix table is precomputed; a non-media
 * URL costs one suffix scan and allocates nothing; a media URL
 * allocates exactly one [CapturedLink] (deduped by URL per tab).
 *
 * The legacy API (`classify`, `mimeTypeFor`, `observe`,
 * `observationsFor`, `clearTab`) keeps its Phase 4.3 semantics —
 * the media sheet still reads [observationsFor]; the new unified
 * store ([capturedLinksFor]) is what the Grabber reads.
 */
enum class MediaKind {
    VIDEO,
    AUDIO,
    PLAYLIST,
    /** A downloadable file (archive, document, installer). */
    FILE,
}

/** Where a panel entry came from: a direct file, or a playlist URL. */
enum class MediaSource {
    DIRECT,
    PLAYLIST,
}

/**
 * One observed media resource on a page.
 *
 * @param sizeBytes size in bytes where known — from the AJAX
 *  response's `Content-Length` / `Content-Range` or the Connect
 *  probe; null for a bare intercept capture (see class KDoc).
 */
data class MediaObservation(
    val url: String,
    val kind: MediaKind,
    val source: MediaSource,
    val mimeType: String?,
    val sizeBytes: Long? = null,
)

/**
 * The per-site sniffer settings (spec 025 §5 rows 22–24 — 1DM's
 * `getCaptureResources()` / `getCacheIFrameUrlsEnabled()` /
 * `getAdditionalContentTypesInSniffer()` /
 * `getAdditionalFileExtensionsInSniffer()` /
 * `getAdditionalFileTypeAndContentTypeInSnifferStr(...)` /
 * `getAdditionalResourceSniffing()` /
 * `getAdditionalResourceContentTypes()` /
 * `getAdditionalResourceExtensions()`).
 *
 * The host supplies the real store (NeoDM's per-site settings,
 * cached in memory by the host's `DomainSettings`); the defaults
 * are 1DM's. `captureResources` defaults TRUE — 1DM's
 * `m9076(pageUrl, true, null)` (DECOMPILE.md:258) — so the Grabber
 * is never permanently empty for a site with no override.
 */
interface SnifferSiteSettings {
    fun captureResources(domain: String): Boolean = true
    fun cacheIFrameUrlsEnabled(domain: String): Boolean = true
    fun additionalContentTypes(domain: String): Set<String> = emptySet()
    fun additionalFileExtensions(domain: String): Set<String> = emptySet()
    fun additionalFileTypeAndContentType(domain: String): String = ""
    fun additionalResourceSniffing(domain: String): Boolean = false
    fun additionalResourceContentTypes(domain: String): Set<String> = emptySet()
    fun additionalResourceExtensions(domain: String): Set<String> = emptySet()
}

class MediaSniffer(
    private val siteSettings: SnifferSiteSettings = object : SnifferSiteSettings {},
    /** The Connect prober (null = no probing — links stay as captured). */
    private val prober: MediaProber? = null,
    /** The scope async Connect probes run on (null = no async probes). */
    private val scope: CoroutineScope? = null,
    /** Called (tabId, link) whenever a NEW link is captured, so the host can refresh the sheet. */
    private val onCaptured: ((String, CapturedLink) -> Unit)? = null,
    /**
     * Spec 025 §4 (SW trigger fix 2026-12-03, R-1): true when the
     * tab's worker CAN serve a URL (installed + controlling +
     * same-origin with the tab's document). The sniffer cannot see
     * the tab's bridge — the host supplies this predicate — so a
     * link is marked SW-servable at capture time instead of only
     * after a prepare succeeds (the old shape could never mark a
     * first-seen link, so the Grabber never prepared it). Null = no
     * capture-time marking (the mark-after-prepare path still runs).
     * The predicate never throws into capture: a false answer just
     * leaves the flag clear, and the download-start trigger still
     * prepares when the download starts.
     */
    private val swServable: ((tabId: String, url: String) -> Boolean)? = null,
) {

    /** Extension (lower-case, no dot) → (kind, MIME type). Precomputed once. */
    private val table: Map<String, Pair<MediaKind, String>> = mapOf(
        "mp4" to (MediaKind.VIDEO to "video/mp4"),
        "webm" to (MediaKind.VIDEO to "video/webm"),
        "mkv" to (MediaKind.VIDEO to "video/x-matroska"),
        "mov" to (MediaKind.VIDEO to "video/quicktime"),
        "avi" to (MediaKind.VIDEO to "video/x-msvideo"),
        "m4v" to (MediaKind.VIDEO to "video/x-m4v"),
        "mp3" to (MediaKind.AUDIO to "audio/mpeg"),
        "ogg" to (MediaKind.AUDIO to "audio/ogg"),
        "wav" to (MediaKind.AUDIO to "audio/wav"),
        "flac" to (MediaKind.AUDIO to "audio/flac"),
        "m4a" to (MediaKind.AUDIO to "audio/mp4"),
        "opus" to (MediaKind.AUDIO to "audio/opus"),
        "m3u8" to (MediaKind.PLAYLIST to "application/vnd.apple.mpegurl"),
        "mpd" to (MediaKind.PLAYLIST to "application/dash+xml"),
    )

    /** Downloadable-file extensions (archives, documents, installers) → MIME. */
    private val fileTable: Map<String, String> = mapOf(
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "bz2" to "application/x-bzip2",
        "xz" to "application/x-xz",
        "pdf" to "application/pdf",
        "epub" to "application/epub+zip",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "apk" to "application/vnd.android.package-archive",
        "exe" to "application/x-msdownload",
        "msi" to "application/x-msdownload",
        "dmg" to "application/x-apple-diskimage",
        "iso" to "application/x-iso9660-image",
        "img" to "application/octet-stream",
        "torrent" to "application/x-bittorrent",
    )

    private val tabs = LinkedHashMap<String, MutableList<CapturedLink>>()
    private val sinks = HashMap<String, MediaCaptureSink>()

    // ---- Legacy API (Phase 4.3 — unchanged semantics) ----

    /**
     * Classifies one intercepted request. Returns the media kind, or null
     * when the request is not observable media (non-GET, non-http(s)
     * scheme, unknown suffix). Allocates nothing on the null path.
     * Batch F: downloadable files (archive/document/installer) now
     * classify as [MediaKind.FILE] — the Grabber lists them.
     */
    fun classify(url: String, method: String): MediaKind? {
        if (!method.equals("GET", ignoreCase = true)) return null
        val ext = extensionOf(url) ?: return null
        table[ext]?.first?.let { return it }
        if (ext in fileTable) return MediaKind.FILE
        if (ext in siteSettingsAdditionalExtensions(url)) return MediaKind.FILE
        return null
    }

    /** MIME type for a URL from the extension table, or null when unknown. */
    fun mimeTypeFor(url: String): String? {
        val ext = extensionOf(url) ?: return null
        table[ext]?.second?.let { return it }
        return fileTable[ext]
    }

    /**
     * Observes one intercepted request for a tab. Returns the observation
     * when it is media (stored once per URL per tab), or null otherwise.
     * Thread-safe: `shouldInterceptRequest` runs on background threads.
     */
    fun observe(tabId: String, url: String, method: String): MediaObservation? {
        val kind = classify(url, method) ?: return null
        val mime = mimeTypeFor(url)
        val link = CapturedLink(
            url = url,
            pageUrl = "",
            kind = kind,
            mimeType = mime,
            sizeBytes = null,
            filename = MediaUrlClassifier.deriveFilename(url, null, mime),
            origin = CaptureOrigin.INTERCEPT,
        )
        val added = addCapturedLink(tabId, link) ?: return null
        return MediaObservation(
            url = added.url,
            kind = added.kind,
            source = if (added.kind == MediaKind.PLAYLIST) MediaSource.PLAYLIST else MediaSource.DIRECT,
            mimeType = added.mimeType,
            sizeBytes = added.sizeBytes,
        )
    }

    /** Observations for a tab, in first-seen order; empty when none. */
    fun observationsFor(tabId: String): List<MediaObservation> =
        capturedLinksFor(tabId).map { link ->
            MediaObservation(
                url = link.url,
                kind = link.kind,
                source = if (link.kind == MediaKind.PLAYLIST) MediaSource.PLAYLIST else MediaSource.DIRECT,
                mimeType = link.mimeType,
                sizeBytes = link.sizeBytes,
            )
        }

    /** Drops a tab's observations — called when the tab closes (FR-420). */
    fun clearTab(tabId: String) {
        synchronized(tabs) { tabs.remove(tabId) }
        synchronized(sinks) { sinks.remove(tabId) }
    }

    // ---- Unified per-tab store (Batch F) ----

    /** The tab's captured links, in first-seen order; empty when none. */
    fun capturedLinksFor(tabId: String): List<CapturedLink> =
        synchronized(tabs) { tabs[tabId]?.toList().orEmpty() }

    /**
     * Adds a captured link for a tab (deduped by URL — a later
     * capture carrying MORE information upgrades the stored entry).
     * Returns the stored link, or null when the link is gated out
     * (per-site capture off for the page's domain).
     * Thread-safe: every input runs on its own thread.
     */
    fun addCapturedLink(tabId: String, link: CapturedLink): CapturedLink? {
        val domain = hostOf(link.pageUrl) ?: hostOf(link.url)
        if (domain != null && !siteSettings.captureResources(domain)) return null
        val stored: CapturedLink
        val isNew: Boolean
        synchronized(tabs) {
            val list = tabs.getOrPut(tabId) { mutableListOf() }
            val existing = list.indexOfFirst { it.url == link.url }
            val merged = if (existing >= 0) {
                list[existing].upgradeWith(link)
            } else {
                link
            }
            // Spec 025 §4 (SW trigger fix 2026-12-03, R-1): the
            // flag means the worker CAN serve the URL, not that it
            // HAS — mark it at capture time when the tab's worker
            // can serve it, so a first-seen link is SW-servable on
            // first sight. A link already marked stays marked.
            stored = if (!merged.servedByServiceWorker && isSwServable(tabId, merged.url)) {
                merged.copy(origin = CaptureOrigin.SERVICE_WORKER, servedByServiceWorker = true)
            } else {
                merged
            }
            if (existing >= 0) {
                list[existing] = stored
                isNew = false
            } else {
                list += stored
                isNew = true
            }
        }
        if (isNew) {
            // E2E run 2 (F10): one line per new capture so the next
            // E2E run can see the capture reach the store. The URL
            // is logged without query/fragment.
            FulgurisLog.i(
                "sniffer: captured ${stored.url.substringBefore('?').substringBefore('#')} " +
                    "kind=${stored.kind} origin=${stored.origin} tab=$tabId",
            )
            try {
                onCaptured?.invoke(tabId, stored)
            } catch (_: Exception) {
                // A host callback must never break capture.
            }
        }
        return stored
    }

    // ---- Input 1: intercept records (Batch B's TabResourceList) ----

    /**
     * Records one intercepted request (the §2 step-14 record) as a
     * captured link. Blocked requests are skipped (the ad-blocker
     * already answered them — there is nothing to download);
     * main-frame documents are skipped (a page is not media);
     * fragments (`.ts`/`.m4s`) are skipped (muxed later from the
     * playlist); an iframe/subdocument resource is skipped when the
     * site's `cacheIFrameUrls` is off. A pass-through request has no
     * response MIME, so the extension-table MIME stands until the
     * AJAX input or the Connect probe upgrades it.
     */
    fun observeRecord(tabId: String, record: InterceptedResource): CapturedLink? {
        if (record.blocked) return null
        if (record.isMainFrame) return null
        if (!record.method.equals("GET", ignoreCase = true)) return null
        val domain = hostOf(record.pageUrl) ?: hostOf(record.url)
        if (domain != null) {
            if (!siteSettings.captureResources(domain)) return null
            if (record.isSubdocument && !siteSettings.cacheIFrameUrlsEnabled(domain)) return null
        }
        val kind = classifyKind(record.url, record.typeHint, null, domain) ?: return null
        val mime = mimeTypeFor(record.url)
        val link = CapturedLink(
            url = record.url,
            pageUrl = record.pageUrl,
            kind = kind,
            mimeType = mime,
            sizeBytes = null,
            filename = MediaUrlClassifier.deriveFilename(record.url, null, mime),
            origin = CaptureOrigin.INTERCEPT,
        )
        return addCapturedLink(tabId, link)
    }

    /**
     * The kind of a URL from its extension, its pipeline type hint,
     * its MIME, and the site's additional lists. The type hint
     * (MEDIA / PLAYLIST / FILE, from the pipeline's step-11
     * classification) is the strongest signal when the extension is
     * unknown; the per-site additional content types / extensions
     * extend the table for one domain.
     */
    fun classifyKind(
        url: String,
        typeHint: ResourceTypeHint? = null,
        mime: String? = null,
        domain: String? = null,
    ): MediaKind? {
        // Audit Gap 5 (2026-12-03): stream fragments (`.ts` /
        // `.m4s`) are NEVER listed individually — 1DM returns early
        // on them in step (g) and muxes them later from the
        // playlist. The old code had no fragment check here at all
        // (only the JsBridge step-7 path and the prober filtered
        // them), so an intercept record whose type hint was MEDIA
        // (the pipeline maps `.ts`/`.m4s` to MEDIA) or whose MIME
        // was `video/mp2t` leaked into the media sheet / Grabber as
        // a "video". The guard is FIRST: no extension, MIME, or
        // hint can rescue a fragment.
        if (MediaUrlClassifier.extensionOf(url) in MediaUrlClassifier.FRAGMENT_EXTENSIONS) return null
        val ext = MediaUrlClassifier.extensionOf(url)
        if (ext.isNotEmpty()) {
            if (ext in MediaUrlClassifier.PLAYLIST_EXTENSIONS) return MediaKind.PLAYLIST
            if (ext in MediaUrlClassifier.VIDEO_EXTENSIONS) return MediaKind.VIDEO
            if (ext in MediaUrlClassifier.AUDIO_EXTENSIONS) return MediaKind.AUDIO
            if (ext in MediaUrlClassifier.ARCHIVE_EXTENSIONS ||
                ext in MediaUrlClassifier.DOCUMENT_EXTENSIONS ||
                ext in MediaUrlClassifier.INSTALLER_EXTENSIONS
            ) return MediaKind.FILE
            if (domain != null && ext in siteSettings.additionalFileExtensions(domain)) {
                return MediaKind.FILE
            }
            if (domain != null && ext in siteSettings.additionalResourceExtensions(domain)) {
                return MediaKind.FILE
            }
        }
        if (mime != null) {
            val lower = mime.lowercase().substringBefore(';').trim()
            if (MediaUrlClassifier.isPlaylistMime(lower)) return MediaKind.PLAYLIST
            if (lower.startsWith("video/")) return MediaKind.VIDEO
            if (lower.startsWith("audio/")) return MediaKind.AUDIO
            if (domain != null) {
                val extraMimes = siteSettings.additionalContentTypes(domain).map { it.lowercase() } +
                    siteSettings.additionalResourceContentTypes(domain).map { it.lowercase() }
                if (lower in extraMimes) return MediaKind.FILE
            }
        }
        // The pipeline's type hint is the last resort: only MEDIA
        // says anything about a download (DOCUMENT is the page
        // itself, SCRIPT/STYLESHEET/IMAGE/FONT/OTHER are not media).
        // The extension and MIME checks above already covered
        // playlists and files.
        return when (typeHint) {
            ResourceTypeHint.MEDIA -> MediaKind.VIDEO
            else -> null
        }
    }

    // ---- Input 2: the document-start engine (Batch D's JsBridge) ----

    /**
     * The [MediaCaptureSink] for a tab — the JsBridge forwards its
     * `handleM3u8Url` decisions here. One sink per tab (created once,
     * reused); the host sets it on the tab (`tab.mediaCaptureSink =
     * sniffer.captureSink(tabId)`). Every method is try/catch-guarded:
     * a capture error never crashes the page.
     */
    fun captureSink(tabId: String): MediaCaptureSink {
        synchronized(sinks) {
            return sinks.getOrPut(tabId) { TabCaptureSink(tabId) }
        }
    }

    private inner class TabCaptureSink(private val tabId: String) : MediaCaptureSink {
        override fun onPlaylistFound(
            url: String,
            body: String?,
            mime: String,
            topDocUrl: String,
            requestHeaders: Map<String, String>,
        ) {
            try {
                val link = CapturedLink(
                    url = url,
                    pageUrl = topDocUrl,
                    kind = MediaKind.PLAYLIST,
                    mimeType = mime.ifBlank { mimeTypeFor(url) },
                    sizeBytes = null,
                    filename = MediaUrlClassifier.deriveFilename(url, null, mime),
                    origin = CaptureOrigin.AJAX,
                    headers = requestHeaders,
                    durationMs = parsePlaylistDurationMs(body),
                )
                addCapturedLink(tabId, link)
            } catch (_: Exception) {
                // Capture never crashes the page (spec 025 §5 row 11).
            }
        }

        override fun onMediaLinkFound(
            url: String,
            filename: String,
            mime: String,
            contentLength: Long?,
            topDocUrl: String,
            requestHeaders: Map<String, String>,
        ) {
            try {
                val domain = hostOf(topDocUrl)
                val kind = classifyKind(url, null, mime, domain) ?: return
                val link = CapturedLink(
                    url = url,
                    pageUrl = topDocUrl,
                    kind = kind,
                    mimeType = mime.ifBlank { mimeTypeFor(url) },
                    sizeBytes = contentLength,
                    filename = filename,
                    origin = CaptureOrigin.AJAX,
                    headers = requestHeaders,
                )
                addCapturedLink(tabId, link)
            } catch (_: Exception) {
                // Capture never crashes the page.
            }
        }

        override fun onUrlsFoundInJson(pageUrl: String, urls: List<String>) {
            try {
                for (url in urls) {
                    val kind = classifyKind(url, null, null, hostOf(pageUrl))
                    if (kind != null) {
                        addCapturedLink(
                            tabId,
                            CapturedLink(
                                url = url,
                                pageUrl = pageUrl,
                                kind = kind,
                                mimeType = mimeTypeFor(url),
                                sizeBytes = null,
                                filename = MediaUrlClassifier.deriveFilename(url, null, mimeTypeFor(url)),
                                origin = CaptureOrigin.AJAX,
                            ),
                        )
                    } else {
                        // No known extension — the Connect task decides
                        // (the probe's MIME is the truth for a dynamic
                        // link). Without a prober the URL stays
                        // unlisted rather than guessed.
                        val p = prober
                        val s = scope
                        if (p != null && s != null) {
                            s.launch {
                                runCatching { probeAndAdd(tabId, url, pageUrl) }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Capture never crashes the page.
            }
        }

        override fun onExtractBody(url: String, body: String, topDocUrl: String) {
            try {
                for (linkUrl in MediaProber.extractLinksFromBody(body, url)) {
                    val kind = classifyKind(linkUrl, null, null, hostOf(topDocUrl)) ?: continue
                    addCapturedLink(
                        tabId,
                        CapturedLink(
                            url = linkUrl,
                            pageUrl = topDocUrl,
                            kind = kind,
                            mimeType = mimeTypeFor(linkUrl),
                            sizeBytes = null,
                            filename = MediaUrlClassifier.deriveFilename(linkUrl, null, mimeTypeFor(linkUrl)),
                            origin = CaptureOrigin.AJAX,
                        ),
                    )
                }
            } catch (_: Exception) {
                // Capture never crashes the page.
            }
        }
    }

    // ---- The Connect task (input 2's probe) ----

    /**
     * Probes one URL (the `Connect` task) and adds the resolved link
     * to the tab's store, or returns null when the URL is not a
     * downloadable link. The probe's MIME/size/filename are the
     * response's truth — they upgrade any bare intercept capture of
     * the same URL.
     */
    suspend fun probeAndAdd(
        tabId: String,
        url: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
    ): CapturedLink? {
        val p = prober ?: return null
        val probed = p.probe(url, headers) ?: return null
        val kind = classifyKind(probed.finalUrl, null, probed.mimeType, hostOf(pageUrl)) ?: return null
        return addCapturedLink(
            tabId,
            CapturedLink(
                url = probed.finalUrl,
                pageUrl = pageUrl,
                kind = kind,
                mimeType = probed.mimeType,
                sizeBytes = probed.sizeBytes,
                filename = probed.filename,
                origin = CaptureOrigin.PROBE,
                headers = headers,
            ),
        )
    }

    // ---- Input 3: the service-worker bridge (Batch E) ----

    /**
     * Drives the service-worker download for a captured link (the
     * §5/§6 third input): when the tab's bridge is installed, the
     * link is prepared through the worker — [onReady] fires with
     * the [ServiceWorkerDownloadBridge.Prepared] stream, which the
     * host stores for the download hand-off (Batch G1). Returns
     * false when there is no installed bridge (the caller falls
     * back to the normal editor flow — the editor still opens).
     * A failed prepare never calls [onReady] (the bridge's contract),
     * so a SW-served link that cannot be prepared degrades to the
     * normal path instead of a dead download.
     */
    /**
     * The capture-time SW-servability predicate, or false when unset
     * (never throws into capture — a throwing predicate reads as
     * "not servable"; the download-start trigger still prepares).
     */
    private fun isSwServable(tabId: String, url: String): Boolean =
        runCatching { swServable?.invoke(tabId, url) }.getOrNull() == true

    /**
     * Marks a captured link as served by the page's service worker
     * (spec 025 §4/§9, gap fix 2026-12-03, Gap 1): the flag
     * `CapturedLink.servedByServiceWorker` had no producer — a
     * link whose bytes only exist behind the worker was never
     * marked, so the Grabber never prepared it and the hand-off
     * never drained it. No-op when the tab has no stored link for
     * the URL (the hand-off path does not need the flag — it
     * carries the `Prepared` directly). The merge keeps the
     * stored entry's other fields (a later capture upgrades).
     * (SW trigger fix 2026-12-03, R-1: links are ALSO marked at
     * capture time when the tab's worker CAN serve them — see
     * [isSwServable] — so this is now the confirmation of a
     * successful prepare, not the flag's only producer.)
     */
    fun markServedByServiceWorker(tabId: String, url: String) {
        val stored = synchronized(tabs) {
            tabs[tabId]?.firstOrNull { it.url == url }
        } ?: return
        if (stored.servedByServiceWorker) return
        addCapturedLink(
            tabId,
            stored.copy(origin = CaptureOrigin.SERVICE_WORKER, servedByServiceWorker = true),
        )
    }

    fun prepareServiceWorkerDownload(
        bridge: ServiceWorkerDownloadBridge?,
        link: CapturedLink,
        /**
         * The tab the link was captured on (gap fix 2026-12-03,
         * Gap 1): when the worker validates the prepare, the
         * stored link is marked SW-served (see
         * [markServedByServiceWorker]) so a later Grabber download
         * of the same link prepares first instead of fetching over
         * plain HTTP. Blank = unknown tab (no marking; the prepare
         * itself still runs). Kept BEFORE [onReady] so the callback
         * stays the trailing lambda at every call site.
         */
        tabId: String = "",
        onReady: (ServiceWorkerDownloadBridge.Prepared) -> Unit,
    ): Boolean {
        if (bridge == null || !bridge.isInstalled) return false
        bridge.prepare(
            link.url,
            link.mimeType,
            null,
            link.sizeBytes ?: -1L,
            { prepared ->
                if (tabId.isNotBlank()) markServedByServiceWorker(tabId, link.url)
                onReady(prepared)
            },
        )
        return true
    }

    // ---- Grabber helpers (§5/§6) ----

    /** True when the tab has already captured this URL. */
    fun isUrlCaptured(tabId: String, url: String): Boolean =
        synchronized(tabs) { tabs[tabId]?.any { it.url == url } == true }

    /**
     * `grabDownloadLink(urls, ints, ...)` — the Grabber's link
     * capture: each URL is added directly (when it already
     * classifies as media) or probed (when it does not — the
     * probe's MIME decides). Returns true when at least one link
     * was captured. [flags] are the 1DM per-link ints (opaque to
     * the sniffer — 0 = default); they are accepted for the
     * JsBridge's signature shape and ignored here.
     */
    fun grabDownloadLink(tabId: String, urls: List<String>, flags: List<Int>): Boolean {
        var captured = false
        for (url in urls) {
            val kind = classifyKind(url, null, null, null)
            if (kind != null) {
                val added = addCapturedLink(
                    tabId,
                    CapturedLink(
                        url = url,
                        pageUrl = "",
                        kind = kind,
                        mimeType = mimeTypeFor(url),
                        sizeBytes = null,
                        filename = MediaUrlClassifier.deriveFilename(url, null, mimeTypeFor(url)),
                        origin = CaptureOrigin.PROBE,
                    ),
                )
                if (added != null) captured = true
            } else {
                val p = prober
                val s = scope
                if (p != null && s != null) {
                    s.launch { runCatching { probeAndAdd(tabId, url, "") } }
                    captured = true
                }
            }
        }
        return captured
    }

    /**
     * `getGenericVideoLink(url, ...)` — the generic video link for a
     * page URL: the tab's captured video link whose page is this URL
     * (the page's own video), or the URL itself when it is already a
     * video link. Null when the tab has captured nothing for it.
     */
    fun getGenericVideoLink(tabId: String, url: String): String? {
        val links = capturedLinksFor(tabId)
        if (links.any { it.url == url && it.kind == MediaKind.VIDEO }) return url
        return links.firstOrNull { it.pageUrl == url && it.kind == MediaKind.VIDEO }?.url
    }

    /**
     * `getHttpUrlsFromSmallJsonResponse(json)` — the URLs embedded in
     * a small JSON body (the §6.1 step-5 scan), as a set.
     */
    fun getHttpUrlsFromSmallJsonResponse(json: String): Set<String> =
        MediaUrlClassifier.scanJsonForUrls(json).toSet()

    /**
     * `getExtensions(url)` — the file extensions appearing in a URL's
     * PATH (the Grabber's search tokens use these), via regex. The
     * host is excluded — a `.com` TLD is not a file extension.
     */
    fun getExtensions(url: String): List<String> {
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        // A dot-segment counts when it ends the path, starts a query
        // / fragment, or is followed by another dot (archive.tar.gz).
        val regex = Regex("""\.([a-zA-Z0-9]{2,5})(?=[?#/.]|$)""")
        return regex.findAll(path).map { it.groupValues[1].lowercase() }.distinct().toList()
    }

    /**
     * `handleBannerClick(bannerJson)` — a banner's click: the JSON
     * carries the target URL under `url` / `href` / `link` (1DM's
     * exact banner shape is undecoded — these are the observable
     * fields). Returns true and invokes [onOpenUrl] when a URL was
     * found; false otherwise (the caller ignores the click).
     */
    fun handleBannerClick(bannerJson: String, onOpenUrl: (String) -> Unit): Boolean {
        return try {
            val obj = JSONObject(bannerJson)
            val url = listOf("url", "href", "link").firstNotNullOfOrNull { key ->
                obj.optString(key, "").takeIf { it.isNotBlank() }
            } ?: return false
            onOpenUrl(url)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * `executeOnService` — runs work on the sniffer's scope (1DM's
     * service-executor form, Kotlin-side only). Without a scope the
     * task runs inline on the caller — a capture task must never be
     * silently dropped.
     */
    fun executeOnService(task: () -> Unit): Job? {
        val s = scope ?: run {
            task()
            return null
        }
        return s.launch {
            try {
                task()
            } catch (_: Exception) {
                // Capture work never crashes the caller.
            }
        }
    }

    /**
     * The lower-case extension of the URL's path, or null when the URL
     * has no http(s) scheme or no extension. Query and fragment are
     * stripped first; `blob:`/`data:` URLs never reach the table.
     */
    private fun extensionOf(url: String): String? {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val noFragment = lower.substringBefore('#')
        val noQuery = noFragment.substringBefore('?')
        val slash = noQuery.lastIndexOf('/')
        val dot = noQuery.lastIndexOf('.')
        if (dot < 0 || dot < slash) return null
        val ext = noQuery.substring(dot + 1)
        return ext.ifEmpty { null }
    }

    private fun siteSettingsAdditionalExtensions(url: String): Set<String> {
        val domain = hostOf(url) ?: return emptySet()
        return siteSettings.additionalFileExtensions(domain) +
            siteSettings.additionalResourceExtensions(domain)
    }

    private fun hostOf(url: String): String? = try {
        URI(url).host?.lowercase()
    } catch (_: Exception) {
        null
    }

    companion object {
        /**
         * The playlist's total duration in ms, summed from its
         * `#EXTINF:<seconds>,` lines (the Grabber's duration filter
         * needs it — a playlist's size is unknown, but its duration
         * is in the manifest). Null when the body has no durations.
         */
        fun parsePlaylistDurationMs(body: String?): Long? {
            if (body.isNullOrBlank()) return null
            var total = 0.0
            var found = false
            val regex = Regex("""#EXTINF:([0-9]+(?:\.[0-9]+)?)""")
            for (match in regex.findAll(body)) {
                match.groupValues[1].toDoubleOrNull()?.let {
                    total += it
                    found = true
                }
            }
            return if (found) (total * 1000).toLong() else null
        }
    }
}
