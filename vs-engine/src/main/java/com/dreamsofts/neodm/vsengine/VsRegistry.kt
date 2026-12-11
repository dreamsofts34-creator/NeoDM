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
) {
    private val stateMutex = Mutex()
    private val seenKeys = mutableSetOf<String>()
    private val inFlight = mutableSetOf<String>()
    private val groups = LinkedHashMap<String, VsVideo>()
    /**
     * Audio track URLs learned from master playlists (HLS `#EXT-X-MEDIA` /
     * DASH audio AdaptationSets). A later intercept of one of these URLs is
     * the player fetching its own audio track — never a new video.
     */
    private val knownAudioUrls = mutableSetOf<String>()

    private val _videos = MutableStateFlow<List<VsVideo>>(emptyList())
    /** Detected videos for the current page, best group first (insertion order). */
    val videos: StateFlow<List<VsVideo>> = _videos.asStateFlow()

    /** Starts a new page: clears seen URLs, in-flight probes and groups. */
    suspend fun startPage(pageUrl: String, pageTitle: String) {
        stateMutex.withLock {
            seenKeys.clear()
            inFlight.clear()
            groups.clear()
            knownAudioUrls.clear()
        }
        _videos.value = emptyList()
    }

    /** Clears all state (page closed / navigated away). */
    suspend fun clear() {
        stateMutex.withLock {
            seenKeys.clear()
            inFlight.clear()
            groups.clear()
            knownAudioUrls.clear()
        }
        _videos.value = emptyList()
    }

    /**
     * Feeds one intercepted network request into the sniffer.
     * Cheap no-op for non-media URLs and for URLs already seen on this page.
     */
    suspend fun onRequest(request: VsRequest) {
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
        if (!shouldProbe) return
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
                mergeProbed(request.url, streams)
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
        scope.launch {
            try {
                val streams = sniffer.probeUrl(
                    url = url,
                    pageTitle = title,
                    pageUrl = pageUrl,
                    userAgent = userAgent,
                    thumbnailUrl = poster,
                    isHighConfidence = confidence == VsSnifferEngine.SniffConfidence.HIGH_CONFIDENCE,
                    knownFormatHint = hint,
                )
                mergeProbed(url, streams)
            } finally {
                stateMutex.withLock { inFlight -= key }
            }
        }
    }

    /** Canonical dedup key: the URL without its fragment. */
    fun canonicalKey(url: String): String = url.substringBefore('#')

    private suspend fun mergeProbed(probedUrl: String, streams: List<VsStream>) {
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
        val groupKey = canonicalKey(probedUrl)
        val title = videoStreams.first().title
        val format = videoStreams.first().format
        stateMutex.withLock {
            // Remember companion audio tracks so their own intercepts are ignored.
            videoStreams.forEach { stream ->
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
            val merged = (existing?.variants.orEmpty() + videoStreams)
                .distinctBy { Triple(it.url, it.resolution, it.bitrateBps) }
                .sortedByDescending { it.bitrateBps }
            groups[groupKey] = VsVideo(
                groupKey = groupKey,
                title = title,
                format = format,
                variants = merged,
                sourcePageUrl = videoStreams.first().sourcePageUrl,
            )
        }
        publish()
    }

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
    }
}
