package com.dreamsofts.neodm.vsengine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI

/**
 * The VS Engine orchestrator: turns intercepted requests and DOM reports into
 * one deduplicated, video-only list per page.
 *
 * FRESH code written for NeoDM. It fixes the exact failures of the removed
 * in-house grabber (phone log 2026-12-08: the same two .m3u8 URLs were
 * re-captured every ~30 s, media count climbing 1→7, and the audio-only
 * `mono.m3u8` counted as a separate video):
 *
 * - DEDUP: a canonical URL is probed at most once per page — re-intercepts,
 *   refreshes and re-reports of the same URL are no-ops. The key is the URL
 *   minus fragment; one in-flight probe per URL is enforced, so concurrent
 *   intercepts of the same resource cannot double-publish.
 * - VIDEO-ONLY: audio-only streams never become videos. HLS/DASH audio
 *   tracks arrive attached to their video variant (`audioUrl`) and are
 *   never listed; a lone audio file (.m4a/.mp3) or an audio-only playlist
 *   with no video variant is dropped outright.
 * - GROUPING: variants of one master/manifest form one [VsVideo] (best
 *   quality first). A direct file that duplicates an HLS/DASH group with
 *   the same title is skipped — the master wins (SuperX behaviour, studied
 *   from its `GlobalVideoDetectionModel`, reimplemented here in our own
 *   code; no SuperX code copied).
 * - AD-CLIP FILTER: once a full video (duration >= 60 s or size >= 20 MB)
 *   is found on the page, short clips (duration 1–15 s) are hidden.
 * - PROBE BUDGET: one probe per URL, cached for the page. Playlist fetches
 *   happen only to resolve variants, once per URL.
 *
 * The module owns no UI and no Android framework types: the browser feeds
 * requests in and reads [videos] out. `startPage` resets all per-page
 * state (seen URLs, in-flight probes, groups).
 */
class VsRegistry(
    private val sniffer: VsSnifferEngine,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /**
     * Step 2: the intercept-time referer/header records (1DM §2
     * steps 16–17, read from the tab's pipeline store). DOM
     * reports consult it so a DOM-detected stream is probed with
     * the ACTUAL request's Referer, not the page-URL fallback.
     * Defaults to [VsInterceptRecords.NONE].
     */
    private val interceptRecords: VsInterceptRecords = VsInterceptRecords.NONE,
    /**
     * Step 4: the captured in-page bodies, shared with the
     * sniffer (the host creates ONE store per tab and passes it
     * to both). [onMediaBody] writes; [VsSnifferEngine.fetchText]
     * reads. Defaults to [VsMediaBodyStore.NONE].
     */
    private val mediaBodyStore: VsMediaBodyStore = VsMediaBodyStore.NONE,
    /**
     * Compat batch (2026-12-11): per-site capture settings
     * (1DM §21). Live-updatable by the host. Capture OFF makes
     * every feed a no-op and clears the published list; the
     * iframe-URL cache toggle gates the step-3 subdocument
     * referer upgrades; the additional lists reach the sniffer
     * through [sniffer]'s own settings (the host updates both).
     */
    initialCaptureSettings: VsCaptureSettings = VsCaptureSettings(),
) {
    /** Per-site capture settings (live-updatable by the host). */
    @Volatile
    var captureSettings: VsCaptureSettings = initialCaptureSettings
        private set

    /**
     * Applies new per-site capture settings (live, no re-create).
     * Turning capture OFF clears the published videos at once —
     * a site the user just excluded must not keep showing its
     * videos in the picker.
     */
    suspend fun updateCaptureSettings(settings: VsCaptureSettings) {
        val wasEnabled = captureSettings.captureEnabled
        captureSettings = settings
        if (wasEnabled && !settings.captureEnabled) {
            stateMutex.withLock {
                groups.clear()
                refererRankByGroup.clear()
                pendingUpgrades.clear()
            }
            _videos.value = emptyList()
        }
    }
    private val stateMutex = Mutex()
    private val seenKeys = mutableSetOf<String>()
    private val inFlight = mutableSetOf<String>()
    private val groups = LinkedHashMap<String, VsVideo>()
    /**
     * Step 3: the best intercept record seen for a URL whose probe
     * is still in flight (or whose group does not exist yet) —
     * applied in [mergeProbed]. Cleared per page with the rest.
     */
    private val pendingUpgrades = mutableMapOf<String, PendingUpgrade>()
    /** Step 3: the rank of each group's current referer (see [refererRank]). */
    private val refererRankByGroup = mutableMapOf<String, Int>()
    /**
     * Audio track URLs learned from master playlists (HLS `#EXT-X-MEDIA` /
     * DASH audio AdaptationSets). A later intercept of one of these URLs is
     * the player fetching its own audio track — never a new video.
     */
    private val knownAudioUrls = mutableSetOf<String>()

    private val _videos = MutableStateFlow<List<VsVideo>>(emptyList())
    /** Detected videos for the current page, best group first (insertion order). */
    val videos: StateFlow<List<VsVideo>> = _videos.asStateFlow()

    /** The current page (for the JSON-body scan's DOM feed). */
    @Volatile
    private var currentPageUrl: String = ""

    /** The current page title (for WS-synthesised streams). */
    @Volatile
    private var currentPageTitle: String = ""

    /** The tab UA, last seen on an onRequest/onDomMedia call (for the JSON-body scan's DOM feed). */
    @Volatile
    private var currentUserAgent: String = ""

    /** Starts a new page: clears seen URLs, in-flight probes and groups. */
    suspend fun startPage(pageUrl: String, pageTitle: String) {
        currentPageUrl = pageUrl
        currentPageTitle = pageTitle
        mediaBodyStore.clear()
        stateMutex.withLock {
            seenKeys.clear()
            inFlight.clear()
            groups.clear()
            knownAudioUrls.clear()
            pendingUpgrades.clear()
            refererRankByGroup.clear()
        }
        _videos.value = emptyList()
    }

    /** Clears all state (page closed / navigated away). */
    suspend fun clear() {
        currentPageUrl = ""
        currentPageTitle = ""
        mediaBodyStore.clear()
        stateMutex.withLock {
            seenKeys.clear()
            inFlight.clear()
            groups.clear()
            knownAudioUrls.clear()
            pendingUpgrades.clear()
            refererRankByGroup.clear()
        }
        _videos.value = emptyList()
    }

    /**
     * Step 4: a response body the page's fetch/XHR hooks read
     * in-page (1DM §3.1/§5.2 `handleM3u8Url(..., body, ...)`).
     * Only manifest bodies (`#EXTM3U` / `<MPD`) and small JSON
     * bodies are stored — the bridge is callable by any page JS,
     * so the content gate runs here, not just in the script.
     * A stored body makes [VsSnifferEngine.fetchText] return it
     * with zero network requests. Small JSON bodies are scanned
     * for embedded media URLs (1DM's
     * `captureUrlsFromSmallJsonResponse`) and each is fed through
     * the DOM path.
     *
     * Compat batch: WebSocket TEXT frames arrive here too (the
     * WS hook forwards them with their `ws:`/`wss:` endpoint
     * URL as the key). A JSON frame scans exactly like an XHR
     * body. A manifest frame is ALSO the playlist itself — the
     * endpoint is not a playlist URL, so nothing would ever fetch
     * it: an HLS body whose every playlist/segment/key URL is an
     * absolute http(s) URL is synthesised into a stream keyed by
     * the endpoint URL, and the resolver serves the stored body
     * for it at pick time (see [synthesizeWsHlsStream]).
     */
    suspend fun onMediaBody(url: String, body: String, mime: String) {
        if (!captureSettings.captureEnabled) return
        val isWs = url.startsWith("ws://") || url.startsWith("wss://")
        if (!isWs && !url.startsWith("http://") && !url.startsWith("https://")) return
        if (body.isBlank()) return
        val trimmed = body.trimStart()
        val isManifest = trimmed.startsWith("#EXTM3U") ||
            trimmed.startsWith("<MPD", ignoreCase = true) ||
            (trimmed.startsWith("<?xml", ignoreCase = true) && trimmed.contains("<MPD", ignoreCase = true))
        val lowerMime = mime.lowercase()
        val isJson = lowerMime.contains("json") ||
            trimmed.startsWith("{") || trimmed.startsWith("[")
        if (!isManifest && !(isJson && body.length <= SMALL_JSON_MAX_CHARS)) return
        mediaBodyStore.store(url, body)
        if (isJson) {
            scanJsonForMediaUrls(body).forEach { mediaUrl ->
                onDomMedia(
                    url = mediaUrl,
                    title = "",
                    poster = null,
                    formatHint = "",
                    pageUrl = currentPageUrl,
                    userAgent = currentUserAgent,
                )
            }
        }
        if (isWs && isManifest) {
            synthesizeWsHlsStream(url, body)?.let { stream ->
                mergeProbed(url, listOf(stream))
            }
        }
    }

    /**
     * 1DM §5.2 `captureUrlsFromSmallJsonResponse`: embedded media
     * URLs in a small JSON body (the script's `urlRx`, plus the
     * `\/` unescape — raw response text keeps JSON's escaped
     * slashes). The registry dedup makes re-scans no-ops.
     */
    fun scanJsonForMediaUrls(body: String): List<String> {
        val unescaped = body.replace("\\/", "/")
        return MEDIA_URL_IN_JSON_REGEX.findAll(unescaped)
            .map { it.value }
            .distinct()
            .toList()
    }

    /**
     * Feeds one intercepted network request into the sniffer.
     * Cheap no-op for non-media URLs and for URLs already seen on this page.
     */
    suspend fun onRequest(request: VsRequest) {
        if (!captureSettings.captureEnabled) return
        if (request.userAgent.isNotBlank()) currentUserAgent = request.userAgent
        val confidence = sniffer.classifyRequest(request.url, request.headers)
        if (confidence == VsSnifferEngine.SniffConfidence.NONE) return
        val key = canonicalKey(request.url)
        val shouldProbe = stateMutex.withLock {
            if (key in seenKeys || key in inFlight || key in knownAudioUrls) {
                false
            } else {
                seenKeys += key
                inFlight += key
                true
            }
        }
        if (!shouldProbe) {
            // Step 3: an intercept for an already-seen URL can still
            // UPGRADE the published stream's referer — the DOM
            // path's pageUrl fallback wins the race when it reports
            // first, and the intercept carries the real one.
            val referer = request.headers.headerIgnoreCase("Referer").orEmpty()
            if (referer.isNotBlank()) {
                maybeUpgradeReferer(key, request.url, referer, request.headers, request.pageUrl, request.isSubdocument)
            }
            return
        }
        scope.launch {
            try {
                val streams = sniffer.probeUrl(
                    url = request.url,
                    pageTitle = request.pageTitle,
                    pageUrl = request.pageUrl,
                    userAgent = request.userAgent,
                    requestHeaders = request.headers,
                    isHighConfidence = confidence == VsSnifferEngine.SniffConfidence.HIGH_CONFIDENCE,
                )
                mergeProbed(request.url, streams, request.isSubdocument)
            } finally {
                stateMutex.withLock { inFlight -= key }
            }
        }
    }

    /**
     * Feeds one DOM/JS-bridge report into the sniffer (dynamically injected
     * `<video>`/`<source>`, inline player configs, fetch/XHR responses).
     * Same dedup and grouping as [onRequest].
     *
     * Lane G1: the bridge used to call this without the page URL or the
     * tab UA, so DOM-detected streams were probed with NO Referer and
     * OkHttp's default `User-Agent: okhttp/4.x` — a 403 on any
     * referer/UA-gated host. The host now passes the tab URL + tab UA.
     * Both default to "" so existing callers/tests keep compiling.
     */
    suspend fun onDomMedia(
        url: String,
        title: String,
        poster: String?,
        formatHint: String,
        pageUrl: String = "",
        userAgent: String = "",
    ) {
        if (!captureSettings.captureEnabled) return
        if (userAgent.isNotBlank()) currentUserAgent = userAgent
        val hint = when (formatHint.uppercase()) {
            "HLS" -> VsFormat.HLS
            "DASH" -> VsFormat.DASH
            "MP4", "VIDEO" -> VsFormat.MP4
            else -> null
        }
        val confidence = if (hint != null) {
            VsSnifferEngine.SniffConfidence.HIGH_CONFIDENCE
        } else {
            sniffer.classifyRequest(url, emptyMap())
        }
        if (confidence == VsSnifferEngine.SniffConfidence.NONE) return
        val key = canonicalKey(url)
        val shouldProbe = stateMutex.withLock {
            if (key in seenKeys || key in inFlight || key in knownAudioUrls) {
                false
            } else {
                seenKeys += key
                inFlight += key
                true
            }
        }
        if (!shouldProbe) return
        // Step 2: prefer the intercept-time record over the pageUrl
        // fallback — the request's ACTUAL Referer (the iframe
        // document's URL when it came from an iframe) beats the top
        // page URL. The record's headers carry Referer + Cookie +
        // the extra headers the probe forwards. Compat batch: with
        // the iframe-URL cache off, a subdocument record is never
        // used — iframe videos fall back to the page-URL Referer.
        val record = runCatching { interceptRecords.recordFor(url) }.getOrNull()
            ?.takeUnless { it.isSubdocument && !captureSettings.cacheIFrameUrls }
        val domHeaders = record?.let {
            val headers = it.headers.toMutableMap()
            if (it.referer.isNotBlank()) headers["Referer"] = it.referer
            headers.toMap()
        }.orEmpty()
        scope.launch {
            try {
                val streams = sniffer.probeUrl(
                    url = url,
                    pageTitle = title,
                    pageUrl = pageUrl,
                    userAgent = userAgent,
                    requestHeaders = domHeaders,
                    thumbnailUrl = poster,
                    isHighConfidence = confidence == VsSnifferEngine.SniffConfidence.HIGH_CONFIDENCE,
                    knownFormatHint = hint,
                )
                mergeProbed(url, streams, record?.isSubdocument ?: false)
            } finally {
                stateMutex.withLock { inFlight -= key }
            }
        }
    }

    /**
     * Compat batch: a `<video>` element playing a `blob:` URL.
     * The host read the blob's metadata from the page's blob
     * registry (`window.__ndm_blobs`) and passes it here — the
     * registry never touches JS itself. A blob URL is only valid
     * inside its page, so it is never probed over the network:
     * the metadata IS the probe. The stream is published
     * directly (same dedup/grouping as a probed stream) and the
     * host downloads it through the existing blob retain/release
     * hand-off. Dropped when the metadata does not describe a
     * video (a non-video MIME/extension, or an empty blob).
     */
    suspend fun onBlobMedia(
        blobUrl: String,
        mimeType: String,
        sizeBytes: Long,
        extension: String,
        fileName: String,
        title: String,
        poster: String?,
        pageUrl: String,
        userAgent: String,
    ) {
        if (!captureSettings.captureEnabled) return
        if (!blobUrl.startsWith("blob:")) return
        if (sizeBytes <= 0L) return
        val format = blobVideoFormat(mimeType, extension) ?: return
        val key = canonicalKey(blobUrl)
        val isNew = stateMutex.withLock {
            if (key in seenKeys || key in inFlight) {
                false
            } else {
                seenKeys += key
                true
            }
        }
        if (!isNew) return
        val stream = VsStream(
            url = blobUrl,
            title = title.ifBlank {
                fileName.ifBlank { currentPageTitle.ifBlank { "Captured Video" } }
            },
            qualityLabel = guessQualityFromName(fileName) ?: "HD",
            format = format,
            fileSizeBytes = sizeBytes,
            mimeType = mimeType.ifBlank { "video/mp4" },
            referer = pageUrl,
            userAgent = userAgent,
            thumbnailUrl = poster,
            sourcePageUrl = pageUrl,
            isBlob = true,
        )
        mergeProbed(blobUrl, listOf(stream))
    }

    /**
     * The video format a blob's metadata describes, or null when
     * it is not a video. A `video/` MIME type wins; otherwise a video
     * extension; a blob with NEITHER a MIME type nor an extension
     * still counts — it is attached to a `<video>` element, which
     * is the evidence — and reads as MP4. Anything else (audio,
     * images, documents, an unknown type with an extension) is
     * dropped: the picker is video-only. The unsafe-extension
     * refusal lives at the hand-off (the host checks
     * `DownloadHandoff.isSafeBlobExtension` before the editor
     * opens, and the download itself refuses it) — listing never
     * bypasses it.
     */
    fun blobVideoFormat(mimeType: String, extension: String): VsFormat? {
        val mime = mimeType.substringBefore(';').trim().lowercase()
        val ext = extension.trim().lowercase().removePrefix(".")
        if (mime.startsWith("video/")) {
            return when {
                mime.contains("webm") -> VsFormat.WEBM
                mime.contains("matroska") -> VsFormat.MKV
                mime.contains("quicktime") -> VsFormat.MOV
                else -> VsFormat.MP4
            }
        }
        if (ext.isNotBlank()) {
            return when (ext) {
                "mp4", "m4v", "flv", "3gp", "avi", "ogv" -> VsFormat.MP4
                "webm" -> VsFormat.WEBM
                "mkv" -> VsFormat.MKV
                "mov" -> VsFormat.MOV
                else -> null
            }
        }
        // No MIME, no extension — the <video> element is the only
        // evidence, and it is enough: the element would not play a
        // non-video blob.
        if (mime.isBlank()) return VsFormat.MP4
        return null
    }

    /** Quality label guessed from a file name (`"clip-1080p.mp4"` → `"1080P"`). */
    fun guessQualityFromName(name: String): String? {
        val lower = name.lowercase()
        return when {
            lower.contains("2160") || lower.contains("4k") -> "4K"
            lower.contains("1440") || lower.contains("2k") -> "2K"
            lower.contains("1080") -> "1080P"
            lower.contains("720") -> "720P"
            lower.contains("540") -> "540P"
            lower.contains("480") -> "480P"
            lower.contains("360") -> "360P"
            else -> null
        }
    }

    /**
     * Compat batch: turns a WebSocket HLS body into a stream.
     * The WS endpoint is not a playlist URL — nothing would ever
     * fetch it — so the stream IS the body, keyed by the endpoint
     * URL: at pick time the resolver serves the stored body for
     * that key ([VsSnifferEngine.fetchText] consults the store
     * first) and parses it like any master/media playlist. This
     * only works when every playlist/segment/key URL inside the
     * body is an absolute http(s) URL: a relative URL would
     * resolve against the `ws:` base and break. Returns null
     * when the body is DRM-marked, has no usable URL, or has any
     * relative URL — the video is then simply not listed (never
     * a dead picker entry). DASH bodies are not synthesised
     * (their segment templates need the manifest parser to
     * judge — a v1 limit, recorded in the proof note).
     */
    fun synthesizeWsHlsStream(wsUrl: String, body: String): VsStream? {
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("#EXTM3U")) return null
        if (body.contains("SAMPLE-AES", ignoreCase = true) ||
            body.contains("com.widevine", ignoreCase = true) ||
            body.contains("com.apple.streamingkeydelivery", ignoreCase = true)
        ) return null
        var urlLines = 0
        var durationSec = 0L
        for (rawLine in body.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF:") -> {
                    line.removePrefix("#EXTINF:").substringBefore(',').trim()
                        .toDoubleOrNull()?.let { durationSec += it.toLong() }
                }
                line.startsWith("#") -> {
                    // Any URI="..." attribute (MAP / KEY / MEDIA)
                    // must be an absolute http(s) URL.
                    val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                    if (uri != null && !uri.startsWith("http://") && !uri.startsWith("https://")) {
                        return null
                    }
                }
                else -> {
                    if (!line.startsWith("http://") && !line.startsWith("https://")) return null
                    urlLines++
                }
            }
        }
        if (urlLines == 0) return null
        return VsStream(
            url = wsUrl,
            title = currentPageTitle.ifBlank { "Captured Video" },
            qualityLabel = "HLS",
            format = VsFormat.HLS,
            fileSizeBytes = -1L,
            durationSec = durationSec,
            mimeType = "application/vnd.apple.mpegurl",
            referer = currentPageUrl,
            userAgent = currentUserAgent,
            sourcePageUrl = currentPageUrl,
        )
    }

    /** Canonical dedup key: the URL without its fragment. */
    fun canonicalKey(url: String): String = url.substringBefore('#')

    private suspend fun mergeProbed(probedUrl: String, streams: List<VsStream>, isSubdocument: Boolean = false) {
        // Step 3: consume any pending intercept upgrade first — an
        // intercept that arrived while this probe was in flight.
        // Dropped when the probe found nothing (no group to upgrade).
        val pending = stateMutex.withLock { pendingUpgrades.remove(canonicalKey(probedUrl)) }
        // Audio-only results never become a video (and never a group).
        // 1. Streams already known to be audio tracks of a parsed master.
        // 2. A lone audio file (.m4a/.mp3) or an audio-only playlist.
        // 3. A single media playlist whose URL names it as audio
        //    (e.g. `tracks-v1a1/mono.m3u8`, `audio/en.m3u8`) — the exact case
        //    from the owner's phone log, where the player kept re-fetching
        //    its own audio track and the old grabber counted it as a video.
        val knownAudio = stateMutex.withLock { knownAudioUrls.toSet() }
        val videoStreams = streams.filter { stream ->
            if (stream.format == VsFormat.AUDIO) return@filter false
            if (canonicalKey(stream.url) in knownAudio) return@filter false
            if (streams.size == 1 && stream.url == probedUrl &&
                stream.format == VsFormat.HLS && isAudioOnlyPlaylistUrl(probedUrl)
            ) {
                return@filter false
            }
            true
        }
        if (videoStreams.isEmpty()) return
        // Step 3: apply the pending upgrade when its referer
        // outranks the probe's own (the DOM probe's pageUrl fallback
        // loses to a real intercepted Referer).
        val first = videoStreams.first()
        val probeRank = refererRank(first.referer, probedUrl, first.sourcePageUrl, isSubdocument)
        val (effectiveStreams, effectiveRank) = if (pending != null && pending.rank > probeRank) {
            val extra = sniffer.buildExtraHeaders(pending.headers)
            val cookie = pending.headers.headerIgnoreCase("Cookie")
                ?.takeIf { it.isNotBlank() }
            videoStreams.map { stream ->
                stream.copy(
                    referer = pending.referer,
                    extraHeaders = extra,
                    cookie = cookie ?: stream.cookie,
                )
            } to pending.rank
        } else {
            videoStreams to probeRank
        }
        val groupKey = canonicalKey(probedUrl)
        val title = effectiveStreams.first().title
        val format = effectiveStreams.first().format
        stateMutex.withLock {
            // Remember companion audio tracks so their own intercepts are ignored.
            effectiveStreams.forEach { stream ->
                stream.audioUrl?.let { knownAudioUrls += canonicalKey(it) }
            }
            // Master wins: a direct file duplicating an existing HLS/DASH
            // group with the same title is a preview of the same video.
            if (format == VsFormat.MP4 || format == VsFormat.WEBM ||
                format == VsFormat.MOV || format == VsFormat.MKV
            ) {
                val masterExists = groups.values.any {
                    it.title == title && (it.format == VsFormat.HLS || it.format == VsFormat.DASH)
                }
                if (masterExists) return
            }
            val existing = groups[groupKey]
            // Dedup by (URL, resolution, bitrate): DASH variants share
            // one manifest URL by design (the parser gives each the
            // manifest as its URL), so a plain URL key collapses the
            // whole group to its best variant. HLS variants carry
            // distinct media-playlist URLs, so they still collapse
            // exactly as before.
            val merged = (existing?.variants.orEmpty() + effectiveStreams)
                .distinctBy { Triple(it.url, it.resolution, it.bitrateBps) }
                .sortedByDescending { it.bitrateBps }
            groups[groupKey] = VsVideo(
                groupKey = groupKey,
                title = title,
                format = format,
                variants = merged,
                sourcePageUrl = effectiveStreams.first().sourcePageUrl,
            )
            refererRankByGroup[groupKey] = effectiveRank
        }
        publish()
    }

    /**
     * Step 3: upgrades a published group's referer when a later
     * intercept carries a better one (or stashes the candidate for
     * [mergeProbed] when the probe is still in flight). "Better"
     * is [refererRank] — a real intercepted Referer always beats
     * the DOM path's pageUrl fallback, and a same-host Referer
     * beats any other. Never downgrades.
     */
    private suspend fun maybeUpgradeReferer(
        key: String,
        mediaUrl: String,
        referer: String,
        headers: Map<String, String>,
        pageUrl: String,
        isSubdocument: Boolean,
    ) {
        // Compat batch: with the iframe-URL cache off, a
        // subdocument intercept never upgrades a referer.
        if (isSubdocument && !captureSettings.cacheIFrameUrls) return
        val candidateRank = refererRank(referer, mediaUrl, pageUrl, isSubdocument)
        // One lock for the read + the stash/upgrade: a probe
        // completing between the two would orphan the candidate
        // (the group would exist but the upgrade would sit in the
        // pending map, never applied).
        val upgraded = stateMutex.withLock {
            val group = groups[key]
            if (group == null) {
                // No group yet (probe in flight): keep the best
                // candidate for mergeProbed.
                val existing = pendingUpgrades[key]
                if (existing == null || candidateRank > existing.rank) {
                    pendingUpgrades[key] = PendingUpgrade(referer, headers, isSubdocument, candidateRank)
                }
                false
            } else {
                val storedRank = refererRankByGroup[key] ?: 0
                if (candidateRank <= storedRank) {
                    false
                } else {
                    val extra = sniffer.buildExtraHeaders(headers)
                    val cookie = headers.headerIgnoreCase("Cookie")?.takeIf { it.isNotBlank() }
                    groups[key] = group.copy(
                        variants = group.variants.map { stream ->
                            stream.copy(
                                referer = referer,
                                extraHeaders = extra,
                                cookie = cookie ?: stream.cookie,
                            )
                        },
                    )
                    refererRankByGroup[key] = candidateRank
                    true
                }
            }
        }
        if (upgraded) publish()
    }

    /**
     * Step 3: how good a referer is for [mediaUrl]. 4 = the
     * requesting document is on the media host itself (the value
     * anti-hotlink hosts accept); 3 = a subdocument (iframe)
     * Referer; 2 = any other real intercepted Referer; 1 = the
     * page-URL fallback (the DOM path's guess); 0 = none.
     */
    private fun refererRank(referer: String, mediaUrl: String, pageUrl: String, isSubdocument: Boolean): Int {
        if (referer.isBlank()) return 0
        if (referer == pageUrl) return 1
        val refererHost = runCatching { URI(referer).host?.lowercase() }.getOrNull()
        val mediaHost = runCatching { URI(mediaUrl).host?.lowercase() }.getOrNull()
        if (refererHost != null && refererHost == mediaHost) return 4
        if (isSubdocument) return 3
        return 2
    }

    /** Step 3: one stashed intercept upgrade, awaiting its group's probe. */
    private data class PendingUpgrade(
        val referer: String,
        val headers: Map<String, String>,
        val isSubdocument: Boolean,
        val rank: Int,
    )

    private fun Map<String, String>.headerIgnoreCase(name: String): String? =
        entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /**
     * Narrow name check for an audio-only playlist URL: the path carries an
     * `/audio/` segment, or the file name starts with `audio`, `mono` or
     * `aac`. Deliberately narrow — a video file is never named this way, and
     * the known-audio-URL rule above covers the general case.
     */
    fun isAudioOnlyPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        if ("/audio/" in path) return true
        val last = path.substringAfterLast('/')
        return last.startsWith("audio") || last.startsWith("mono") || last.startsWith("aac")
    }

    private suspend fun publish() {
        val snapshot = stateMutex.withLock { groups.values.toList() }
        _videos.value = applyAdClipFilter(snapshot)
    }

    /**
     * Once a full video is on the page, short clips are ads/previews, not
     * videos. A clip is short when its duration is known and 1–15 s.
     */
    fun applyAdClipFilter(videos: List<VsVideo>): List<VsVideo> {
        val hasFullVideo = videos.any { video ->
            video.variants.any { v ->
                v.durationSec >= AD_CLIP_FULL_VIDEO_MIN_SEC ||
                    v.fileSizeBytes >= AD_CLIP_FULL_VIDEO_MIN_BYTES
            }
        }
        if (!hasFullVideo) return videos
        return videos.filter { video ->
            video.variants.none { v ->
                v.durationSec in 1L..AD_CLIP_SHORT_MAX_SEC
            }
        }
    }

    companion object {
        /** A video counts as "full" at 60 s or 20 MB (same bar as KesTrel/FastVideo). */
        const val AD_CLIP_FULL_VIDEO_MIN_SEC = 60L
        const val AD_CLIP_FULL_VIDEO_MIN_BYTES = 20L * 1024L * 1024L
        /** Clips at or below 15 s are hidden once a full video exists. */
        const val AD_CLIP_SHORT_MAX_SEC = 15L
        /** A "small" JSON body for the embedded-URL scan (256 KiB — the script's small-body bound). */
        const val SMALL_JSON_MAX_CHARS = 262_144
        /** Media URLs embedded in a small JSON body (the injection script's `urlRx`). */
        val MEDIA_URL_IN_JSON_REGEX =
            Regex("""https?://[^\s"'<>)]+?\.(?:m3u8|mp4|webm|mpd|mov|mkv)(?:\?[^\s"'<>)]*)?""", RegexOption.IGNORE_CASE)
    }
}
