package com.dreamsofts.neodm.vsengine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.util.Locale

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
    /**
     * B1 (CP-VS-5, P0-VS-4): the diagnostic sink — one line per
     * drop reason at this layer (audio-only, known-audio,
     * master-wins, blob, WS) + the page/capture lines. Defaults
     * to [VsDiagnostics.NONE]; the browser host passes the
     * NeoLog-backed sink. Probe outcomes are logged by [sniffer].
     */
    private val diagnostics: VsDiagnostics = VsDiagnostics.NONE,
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
     *
     * B11 (CP-VS-6, P1-7): when the ADDITIONAL lists change, URLs
     * the probe rejected under the old lists become probeable
     * again — their keys are released from [seenKeys] (see
     * [rejectedKeys]). Published videos are never released: their
     * keys stay claimed, so a re-report after the change is a
     * silent no-op and the one-probe-per-URL budget holds.
     */
    suspend fun updateCaptureSettings(settings: VsCaptureSettings) {
        val wasEnabled = captureSettings.captureEnabled
        val additionalChanged = additionalListsChanged(captureSettings, settings)
        setCaptureSettings(settings)
        if (additionalChanged) {
            val cleared = stateMutex.withLock {
                val n = rejectedKeys.size
                seenKeys.removeAll(rejectedKeys)
                rejectedKeys.clear()
                n
            }
            // B1 (CP-VS-5): a settings change that re-opens probes
            // is a decision point — one line, host only. Silent
            // when nothing was rejected (no probe re-opens).
            if (cleared > 0) {
                diagnostics.log("VS seen cleared host=${vsHostOf(currentPageUrl)} rejected=$cleared")
            }
        }
        if (wasEnabled && !settings.captureEnabled) {
            stateMutex.withLock {
                groups.clear()
                refererRankByGroup.clear()
                pendingUpgrades.clear()
                pendingTitleUpgrades.clear()
            }
            _videos.value = emptyList()
            // B1 (CP-VS-5): a mid-page capture-off is otherwise
            // invisible — the picker just empties with no reason.
            diagnostics.log("VS capture off host=${vsHostOf(currentPageUrl)}")
        }
    }

    /**
     * B11 (CP-VS-6, P1-7): did the effective additional-detection
     * set change? The flag, the extension set and the content-type
     * set are compared as SETS (parsed, `!`-negations applied), so
     * a reorder or a duplicate entry is not a change, and a list
     * that parses to the same set is not one either.
     */
    private fun additionalListsChanged(
        old: VsCaptureSettings,
        new: VsCaptureSettings,
    ): Boolean {
        if (old.additionalResourceSniffing != new.additionalResourceSniffing) return true
        if (VsCaptureSettings.additionalExtensionSet(old.additionalFileExtensions) !=
            VsCaptureSettings.additionalExtensionSet(new.additionalFileExtensions)
        ) return true
        return VsCaptureSettings.additionalContentTypeSet(old.additionalContentTypes) !=
            VsCaptureSettings.additionalContentTypeSet(new.additionalContentTypes)
    }

    /**
     * B2 (CP-VS-4, P1-VS-10): assigns per-site capture settings
     * synchronously — the volatile field write is immediately visible
     * to every feed ([onRequest], [onDomMedia], [onMediaBody],
     * [onBlobMedia]). Use this on the navigation path, where
     * [startPage] follows at once and clears the groups itself. The
     * capture-OFF group clear lives in [updateCaptureSettings] — the
     * live settings-change path (and any path that does NOT
     * immediately follow with [startPage]) must use that instead.
     */
    fun setCaptureSettings(settings: VsCaptureSettings) {
        captureSettings = settings
    }

    /**
     * B2 (CP-VS-4, P2-VS-11): cancels the registry's probe scope —
     * the tab is closed, so in-flight probes must stop instead of
     * running on and merging into a detached registry. The registry
     * must not be used afterwards (a launch on a cancelled scope
     * never runs), and the scope must not be shared with anything
     * else — the host never passes one, so the registry owns its
     * default scope.
     */
    fun cancelScope() {
        scope.cancel()
    }
    private val stateMutex = Mutex()
    private val seenKeys = mutableSetOf<String>()
    /**
     * B11 (CP-VS-6, P1-7): keys the probe claimed but rejected —
     * the probe ran and published nothing (empty result, e.g. a
     * non-media MIME or a tiny file under the old additional
     * lists). Only these keys are ever released from [seenKeys]
     * when the additional lists change; a published video's key
     * is never in this set, so the one-probe-per-URL budget for
     * listed videos is untouched. Cleared per page with the rest.
     */
    private val rejectedKeys = mutableSetOf<String>()
    private val inFlight = mutableSetOf<String>()
    private val groups = LinkedHashMap<String, VsVideo>()
    /**
     * Step 3: the best intercept record seen for a URL whose probe
     * is still in flight (or whose group does not exist yet) —
     * applied in [mergeProbed]. Cleared per page with the rest.
     */
    private val pendingUpgrades = mutableMapOf<String, PendingUpgrade>()
    /**
     * B18 (CP-VS-7, P2-VS-1): the best per-video title seen for a
     * URL whose probe is still in flight — applied in [mergeProbed]
     * (see [maybeUpgradeTitle]). A DOM report that arrives after
     * the probe merged upgrades the published group directly
     * instead. Cleared per page with the rest.
     */
    private val pendingTitleUpgrades = mutableMapOf<String, String>()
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

    /**
     * B2 (CP-VS-4, P0-VS-1): the page generation — stamped at
     * [startPage] (and at [clear]), so in-flight work from a
     * previous page can never merge into the new page's picker.
     * Probe launches capture it; [mergeProbed] drops any merge whose
     * generation is not current. Same-document navigations do not
     * bump it: the host guards [startPage] by URL (`lastPageUrl`),
     * so a re-start for the same URL never happens.
     */
    @Volatile
    private var pageGeneration: Long = 0

    /** The current page title (for WS-synthesised streams). */
    @Volatile
    private var currentPageTitle: String = ""

    /** The tab UA, last seen on an onRequest/onDomMedia call (for the JSON-body scan's DOM feed). */
    @Volatile
    private var currentUserAgent: String = ""

    /** Starts a new page: clears seen URLs, in-flight probes and groups. */
    suspend fun startPage(pageUrl: String, pageTitle: String) {
        // B2 (CP-VS-4, P0-VS-1): bump FIRST — any probe launched
        // after this point carries the new generation; any probe
        // launched before it carries the old one and is dropped at
        // merge. The bump is a volatile write, so it is immediately
        // visible to every feed.
        pageGeneration += 1
        currentPageUrl = pageUrl
        currentPageTitle = pageTitle
        mediaBodyStore.clear()
        stateMutex.withLock {
            seenKeys.clear()
            rejectedKeys.clear()
            inFlight.clear()
            groups.clear()
            knownAudioUrls.clear()
            pendingUpgrades.clear()
            pendingTitleUpgrades.clear()
            refererRankByGroup.clear()
        }
        _videos.value = emptyList()
        // B1 (CP-VS-5): one line per page, so the probe/drop lines
        // that follow have a page context — and a missing line here
        // proves the registry never saw the navigation at all.
        if (!captureSettings.captureEnabled) {
            diagnostics.log("VS capture off host=${vsHostOf(pageUrl)}")
        } else {
            diagnostics.log("VS page host=${vsHostOf(pageUrl)}")
        }
    }

    /** Clears all state (page closed / navigated away). */
    suspend fun clear() {
        // B2 (CP-VS-4): a closed tab's in-flight probes must not
        // merge into the detached registry — bump, like startPage.
        pageGeneration += 1
        currentPageUrl = ""
        currentPageTitle = ""
        mediaBodyStore.clear()
        stateMutex.withLock {
            seenKeys.clear()
            rejectedKeys.clear()
            inFlight.clear()
            groups.clear()
            knownAudioUrls.clear()
            pendingUpgrades.clear()
            pendingTitleUpgrades.clear()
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
        // B2 (CP-VS-4): the body arrived under this generation — a
        // navigation while the scan below runs makes the WS merge
        // stale, so the generation is captured at entry, not at merge.
        val generation = pageGeneration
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
        if (!isManifest && !(isJson && body.length <= SMALL_JSON_MAX_CHARS)) {
            // B1 (CP-VS-5): an oversize JSON body is the one silent
            // gate that can hide a whole video config — a plain
            // non-manifest/non-JSON body is the common API-chatter
            // case and stays silent.
            if (isJson) {
                diagnostics.log(
                    "VS media body dropped host=${vsHostOf(url)} reason=json-too-large " +
                        "chars=${body.length}",
                )
            }
            return
        }
        mediaBodyStore.store(url, body)
        // B1 (CP-VS-5): the stored line proves the in-page hooks ran
        // and a body arrived — the exact fact the build-15 log
        // could not prove about any onMediaBody report.
        diagnostics.log(
            "VS media body stored host=${vsHostOf(url)} " +
                "kind=${if (isManifest) "manifest" else "json"} chars=${body.length}",
        )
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
            if (trimmed.startsWith("#EXTM3U")) {
                synthesizeWsHlsStream(url, body)?.let { stream ->
                    diagnostics.log("VS ws hls synthesized host=${vsHostOf(url)}")
                    mergeProbed(url, listOf(stream), generation = generation)
                }
            } else {
                // B12 (CP-VS-8, P2-VS-7): a WS MPD body is
                // synthesised into a DASH stream — only when the
                // manifest parser can judge it; see
                // [synthesizeWsDashStream].
                synthesizeWsDashStream(url, body)?.let { stream ->
                    diagnostics.log("VS ws dash synthesized host=${vsHostOf(url)}")
                    mergeProbed(url, listOf(stream), generation = generation)
                }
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
        // B3 (CP-VS-1, P1-VS-11): a manifest only fetchable by POST
        // must never be probed with GET — the probe GETs it (403s /
        // 400s, then the high-confidence fallback lists a dead
        // entry, or gets a wrong body). Skip the probe entirely, and
        // do NOT mark the URL seen — a later GET report for the same
        // URL must still be able to probe it. The captured-body path
        // covers the listing: a DOM report for the same URL probes
        // with the stored body and no network (see onDomMedia).
        if (!request.isGet) {
            diagnostics.log(
                "VS probe skipped host=${vsHostOf(request.url)} reason=non-get-method " +
                    "method=${request.method.uppercase(Locale.US)}",
            )
            return
        }
        val key = canonicalKey(request.url)
        // B2 (CP-VS-4, P0-VS-1): the generation is read BEFORE the
        // dedup decision below — reading it after the lock would let
        // a startPage that lands in between stamp the probe with the
        // NEW generation while the dedup saw the OLD page's state,
        // and the stale probe would merge into the new page.
        val generation = pageGeneration
        // B1 (CP-VS-5): the skip reason is a decision point — a
        // known-audio URL is media the player fetches for itself,
        // while a plain dedup skip is the common re-intercept case
        // and stays silent.
        val (shouldProbe, skipReason) = stateMutex.withLock {
            when {
                key in knownAudioUrls -> false to "known-audio"
                key in seenKeys || key in inFlight -> false to null
                else -> {
                    seenKeys += key
                    inFlight += key
                    true to null
                }
            }
        }
        if (!shouldProbe) {
            if (skipReason != null) {
                diagnostics.log("VS probe skipped host=${vsHostOf(request.url)} reason=$skipReason")
            }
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
                    // B3 (CP-VS-1, P1-VS-2): only a keyword match
                    // brought this URL to the probe (no extension,
                    // no Sec-Fetch-Dest: video, no media MIME on
                    // the intercept) — a segment-shaped probe body
                    // must not list.
                    wasKeywordOnly = confidence == VsSnifferEngine.SniffConfidence.CANDIDATE,
                    // B11 (CP-VS-6, P1-6): with the iframe-URL
                    // cache off, a subdocument request's own
                    // Referer is never used — the probe falls back
                    // to the page URL (the setting's documented
                    // meaning). The video is still detected; only
                    // the referer changes.
                    useIframeReferer = !(request.isSubdocument && !captureSettings.cacheIFrameUrls),
                )
                mergeProbed(request.url, streams, request.isSubdocument, generation)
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
        // B2 (CP-VS-4, P0-VS-1): the generation is read BEFORE the
        // dedup decision — see onRequest.
        val generation = pageGeneration
        // Step 2: prefer the intercept-time record over the pageUrl
        // fallback — the request's ACTUAL Referer (the iframe
        // document's URL when it came from an iframe) beats the top
        // page URL. The record's headers carry Referer + Cookie +
        // the extra headers the probe forwards. Compat batch: with
        // the iframe-URL cache off, a subdocument record is never
        // used — iframe videos fall back to the page-URL Referer.
        // B3 (CP-VS-1, P1-VS-11): the lookup moves BEFORE the dedup
        // decision below — the record carries the request method,
        // and the non-GET gate must fire before the URL is marked
        // seen (a skipped URL must stay probeable by a later GET
        // report for the same URL).
        val record = runCatching { interceptRecords.recordFor(url) }.getOrNull()
            ?.takeUnless { it.isSubdocument && !captureSettings.cacheIFrameUrls }
        val domHeaders = record?.let {
            val headers = it.headers.toMutableMap()
            if (it.referer.isNotBlank()) headers["Referer"] = it.referer
            headers.toMap()
        }.orEmpty()
        // B3 (CP-VS-1, P1-VS-11): the record carries the request
        // method — a non-GET URL is never probed with GET. It lists
        // ONLY from a body the page already captured: the probe runs
        // with network disabled (see the launch below). With no body
        // stored yet the probe is skipped entirely — and the URL is
        // NOT marked seen, so a later report (after the body lands)
        // can still probe it.
        val recordMethod = record?.method.orEmpty()
        val isNonGet = record != null && recordMethod.isNotBlank() &&
            !recordMethod.equals("GET", ignoreCase = true)
        if (isNonGet && mediaBodyStore.bodyFor(url) == null) {
            diagnostics.log(
                "VS probe skipped host=${vsHostOf(url)} reason=non-get-method " +
                    "method=${recordMethod.uppercase(Locale.US)}",
            )
            return
        }
        // B1 (CP-VS-5): see onRequest — a known-audio skip is a
        // decision point; a plain dedup skip stays silent.
        val (shouldProbe, skipReason) = stateMutex.withLock {
            when {
                key in knownAudioUrls -> false to "known-audio"
                key in seenKeys || key in inFlight -> false to null
                else -> {
                    seenKeys += key
                    inFlight += key
                    true to null
                }
            }
        }
        if (!shouldProbe) {
            if (skipReason != null) {
                diagnostics.log("VS probe skipped host=${vsHostOf(url)} reason=$skipReason")
            }
            // B18 (CP-VS-7, P2-VS-1): the probe is not re-run — but
            // a DOM report that carries a per-video title still
            // improves the published row: the intercept that won the
            // race reported the page title, and the DOM scan (which
            // runs later) knows the video's own title.
            maybeUpgradeTitle(key, title, generation)
            return
        }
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
                    // B3 (CP-VS-1, P1-VS-2): the hook's format hint
                    // is the hook's own video/* report — the weak
                    // signal being gated — so keyword-only-ness is
                    // judged WITHOUT it, from the intercept
                    // record's request headers alone.
                    wasKeywordOnly = sniffer.classifyRequest(url, domHeaders) ==
                        VsSnifferEngine.SniffConfidence.CANDIDATE,
                    // B3 (CP-VS-1, P1-VS-11): a non-GET URL probes
                    // store-only — the manifest parse reads the
                    // captured body and no network GET is made.
                    networkFetchAllowed = !isNonGet,
                )
                mergeProbed(url, streams, record?.isSubdocument ?: false, generation)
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
        // B2 (CP-VS-4): the blob arrived under this generation — a
        // navigation while the metadata was fetched makes this merge
        // stale, so the generation is captured at entry, not at merge.
        val generation = pageGeneration
        if (sizeBytes <= 0L) {
            diagnostics.log("VS blob dropped host=${vsHostOf(pageUrl)} reason=empty-blob")
            return
        }
        val format = blobVideoFormat(mimeType, extension)
        if (format == null) {
            // B1 (CP-VS-5): a <video> blob that is not a video is a
            // drop with a reason, not a silent no-op.
            diagnostics.log(
                "VS blob dropped host=${vsHostOf(pageUrl)} reason=non-video " +
                    "mime=${mimeType.substringBefore(';').trim().lowercase().ifBlank { "-" }}",
            )
            return
        }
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
        // B18 (CP-VS-7, P2-VS-9): the blob registry's own fileName
        // is the stream's real name — the page title is only a
        // fallback. Priority: the per-video DOM title (the
        // `<video>`'s own title/data-title, which the host passes
        // as `title` when it differs from the page title), then
        // the blob fileName, then the page title, then "Captured
        // Video". And the quality is only ever read from that
        // fileName when it carries a marker — blob names are
        // usually random, so an unknown quality is shown honestly
        // as "Unknown" instead of the guessed "HD" the picker
        // used to print for every blob.
        val pageTitle = sniffer.cleanVideoTitle(currentPageTitle).take(64)
        val domTitle = sniffer.cleanVideoTitle(title).take(64)
        val blobTitle = when {
            domTitle.isNotBlank() && (pageTitle.isBlank() || domTitle != pageTitle) -> domTitle
            fileName.isNotBlank() -> fileName.take(64)
            domTitle.isNotBlank() -> domTitle
            pageTitle.isNotBlank() -> pageTitle
            else -> "Captured Video"
        }
        val stream = VsStream(
            url = blobUrl,
            title = blobTitle,
            qualityLabel = guessQualityFromName(fileName) ?: "Unknown",
            format = format,
            fileSizeBytes = sizeBytes,
            mimeType = mimeType.ifBlank { "video/mp4" },
            referer = pageUrl,
            userAgent = userAgent,
            thumbnailUrl = poster,
            sourcePageUrl = pageUrl,
            isBlob = true,
        )
        mergeProbed(blobUrl, listOf(stream), generation = generation)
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
     * a dead picker entry). DASH bodies take the sibling
     * [synthesizeWsDashStream] instead (B12, CP-VS-8).
     */
    fun synthesizeWsHlsStream(wsUrl: String, body: String): VsStream? {
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("#EXTM3U")) {
            // B1 (CP-VS-5) / B12: defensive guard only — onMediaBody
            // dispatches MPD bodies to synthesizeWsDashStream, so a
            // non-HLS body here is a caller error; it is still a
            // refusal with a reason, not a silent null.
            diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=dash-not-synthesised")
            return null
        }
        if (body.contains("SAMPLE-AES", ignoreCase = true) ||
            body.contains("com.widevine", ignoreCase = true) ||
            body.contains("com.apple.streamingkeydelivery", ignoreCase = true)
        ) {
            diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=drm")
            return null
        }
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
                        diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=relative-url")
                        return null
                    }
                }
                else -> {
                    if (!line.startsWith("http://") && !line.startsWith("https://")) {
                        diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=relative-url")
                        return null
                    }
                    urlLines++
                }
            }
        }
        if (urlLines == 0) {
            diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=no-urls")
            return null
        }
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

    /**
     * B12 (CP-VS-8, P2-VS-7): turns a WebSocket MPD body into a
     * DASH stream — ONLY when the manifest parser can judge the
     * templates. The parser resolves every segment/init URL; the
     * synthesis is accepted only when every one is an absolute
     * http(s) URL (the absolute-URL-only rule: a relative URL
     * would resolve against the `ws:` base and break at pick
     * time). A DRM-marked manifest is dropped like the HLS
     * branch, and a body the parser cannot judge (unparseable, no
     * video variants, relative URLs) is left unlisted — never a
     * dead picker entry. At pick time the resolver serves the
     * stored body for the endpoint key ([VsSnifferEngine.fetchText]
     * consults the store first) and re-parses it like any
     * manifest, picking the best variant by the resolution /
     * bitrate carried here.
     */
    fun synthesizeWsDashStream(wsUrl: String, body: String): VsStream? {
        val manifest = VsDashParser.parseManifest(wsUrl, body, diagnostics) ?: return null
        if (manifest.isDrmProtected) {
            diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=drm")
            return null
        }
        val allUrls = manifest.variants.flatMap { it.segmentUrls + listOfNotNull(it.initUrl) } +
            manifest.audioSegmentUrls + listOfNotNull(manifest.audioInitUrl)
        if (allUrls.any { !it.startsWith("http://") && !it.startsWith("https://") }) {
            diagnostics.log("VS ws dropped host=${vsHostOf(wsUrl)} reason=relative-url")
            return null
        }
        val best = manifest.variants.maxByOrNull { it.bandwidth } ?: return null
        return VsStream(
            url = wsUrl,
            title = currentPageTitle.ifBlank { "Captured Video" },
            qualityLabel = VsDashParser.qualityLabelFor(best.height, best.bandwidth),
            resolution = if (best.height > 0) "x${best.height}" else "",
            format = VsFormat.DASH,
            fileSizeBytes = -1L,
            durationSec = manifest.durationSec,
            mimeType = "application/dash+xml",
            referer = currentPageUrl,
            userAgent = currentUserAgent,
            // Marker, not a fetchable URL — mirrors
            // VsDashParser.parseManifestText: the resolver resolves
            // the audio representation from the same stored manifest.
            audioUrl = if (manifest.audioRepresentationId != null) "$wsUrl#audio" else null,
            bitrateBps = best.bandwidth,
            sourcePageUrl = currentPageUrl,
        )
    }

    /**
     * Canonical dedup key: the URL without its fragment and without
     * session-token query params.
     *
     * B3 (CP-VS-1, P2-VS-12): tokenised CDNs rotate the session
     * token per load (`…/master.m3u8?token=A` vs `?token=B`), and
     * the old fragment-only key made each rotation a new group,
     * probe and picker row. Only a small allow-list of token params
     * is stripped — and only when the path and the REMAINING query
     * match, so two genuinely different URLs (a different path, or
     * a different non-token param) still probe separately. The
     * one-probe-per-URL budget for distinct paths is unchanged.
     */
    fun canonicalKey(url: String): String {
        val noFragment = url.substringBefore('#')
        val queryStart = noFragment.indexOf('?')
        if (queryStart < 0) return noFragment
        val base = noFragment.substringBefore('?')
        val query = noFragment.substringAfter('?', "")
        if (query.isBlank()) return base
        val kept = query.split('&').filter { param ->
            param.substringBefore('=').lowercase(Locale.US) !in TOKEN_QUERY_PARAMS
        }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }

    private suspend fun mergeProbed(
        probedUrl: String,
        streams: List<VsStream>,
        isSubdocument: Boolean = false,
        /**
         * B2 (CP-VS-4, P0-VS-1): the page generation the probe was
         * launched under. A merge whose generation is not current
         * belongs to a previous page (or a closed tab) and is dropped
         * before it can land in the new page's picker or poison
         * [knownAudioUrls] / [refererRankByGroup]. Required (no
         * default) so a future caller cannot forget to fence its
         * merge.
         */
        generation: Long,
    ) {
        // B2 (CP-VS-4): fence first — before the pending upgrade is
        // consumed (it belongs to the current page's probe, not to
        // this stale one) and before any group is touched. A probe
        // coroutine that survived a scope cancel is fenced the same
        // way: a cancelled scope means the tab is gone, so the merge
        // is dropped even when the generation still matches (a
        // blocking probe body has no suspension point at which the
        // cancellation could stop it before it gets here).
        if (generation != pageGeneration ||
            scope.coroutineContext[Job]?.isCancelled == true
        ) {
            // B1 (CP-VS-5): a dropped merge is a decision point —
            // one line, host only, so the next phone log can prove a
            // stale probe was fenced instead of silently vanishing.
            diagnostics.log("VS drop host=${vsHostOf(probedUrl)} reason=stale-page")
            return
        }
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
        if (videoStreams.isEmpty()) {
            // B11 (CP-VS-6, P1-7): an empty probe result marks the
            // key rejected — the probe ran and published nothing,
            // so a later additional-list change may make it
            // probeable again (see updateCaptureSettings). A probe
            // whose streams were all dropped by the video-only
            // filter is NOT rejected: audio stays audio under any
            // additional list, and re-probing it would only burn
            // the one-probe budget.
            if (streams.isEmpty()) {
                stateMutex.withLock { rejectedKeys += canonicalKey(probedUrl) }
            }
            // B1 (CP-VS-5): the probe returned streams but the
            // video-only filter dropped all of them — an empty probe
            // result is already explained by the sniffer's own
            // outcome line, so only a real drop is logged here.
            if (streams.isNotEmpty()) {
                diagnostics.log(
                    "VS drop host=${vsHostOf(probedUrl)} " +
                        "reason=${audioDropReason(streams, knownAudio, probedUrl)}",
                )
            }
            return
        }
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
        // B18 (CP-VS-7, P2-VS-1): a per-video title that arrived
        // while this probe was in flight retitles the merging
        // streams — but only when they still carry the page title
        // (a probe that already titled them per-video keeps it),
        // and only the streams carrying that old title move. The
        // pending entry is consumed either way: it was for this
        // probe's merge, and there is no later merge for this key.
        val pendingTitle = stateMutex.withLock { pendingTitleUpgrades.remove(canonicalKey(probedUrl)) }
        val pageTitle = sniffer.cleanVideoTitle(currentPageTitle).take(64)
        val firstTitle = effectiveStreams.first().title
        val titledStreams = if (pendingTitle != null && (pageTitle.isBlank() || firstTitle == pageTitle)) {
            effectiveStreams.map { stream ->
                if (stream.title == firstTitle) stream.copy(title = pendingTitle) else stream
            }
        } else {
            effectiveStreams
        }
        val groupKey = canonicalKey(probedUrl)
        val title = titledStreams.first().title
        val format = titledStreams.first().format
        stateMutex.withLock {
            // Remember companion audio tracks so their own intercepts are ignored.
            titledStreams.forEach { stream ->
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
                if (masterExists) {
                    // B1 (CP-VS-5): the direct file was a duplicate of
                    // a listed master — dropped with a reason, not
                    // silently.
                    diagnostics.log("VS drop host=${vsHostOf(probedUrl)} reason=master-wins format=${format.name.lowercase()}")
                    return
                }
            }
            val existing = groups[groupKey]
            // Dedup by (URL, resolution, bitrate): DASH variants share
            // one manifest URL by design (the parser gives each the
            // manifest as its URL), so a plain URL key collapses the
            // whole group to its best variant. HLS variants carry
            // distinct media-playlist URLs, so they still collapse
            // exactly as before.
            val merged = (existing?.variants.orEmpty() + titledStreams)
                .distinctBy { Triple(it.url, it.resolution, it.bitrateBps) }
                .sortedByDescending { it.bitrateBps }
            groups[groupKey] = VsVideo(
                groupKey = groupKey,
                title = title,
                format = format,
                variants = merged,
                sourcePageUrl = titledStreams.first().sourcePageUrl,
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
     * B18 (CP-VS-7, P2-VS-1): upgrades a published group's title
     * when a later DOM report carries the video's own title (or
     * stashes it for [mergeProbed] when the probe is still in
     * flight). Mirrors [maybeUpgradeReferer]: one lock for the
     * read + the stash/upgrade, so a probe completing between the
     * two cannot orphan the candidate.
     *
     * A title counts as per-video when it is non-blank and differs
     * from the page title (cleaned exactly the way the probe
     * cleans it, so the comparison is apples-to-apples). A report
     * carrying the page title never upgrades — it is what the group
     * already shows. A group that already shows a per-video title
     * is never re-titled: the first per-video title wins,
     * deterministically. The upgrade retitles the group and every
     * variant still carrying the old (page) title.
     */
    private suspend fun maybeUpgradeTitle(key: String, domTitle: String, generation: Long) {
        if (generation != pageGeneration) return
        val cleaned = sniffer.cleanVideoTitle(domTitle).take(64)
        if (cleaned.isBlank()) return
        val pageTitle = sniffer.cleanVideoTitle(currentPageTitle).take(64)
        if (pageTitle.isNotBlank() && cleaned == pageTitle) return
        val upgraded = stateMutex.withLock {
            val group = groups[key]
            if (group == null) {
                // No group yet: probe in flight (stash — first
                // per-video title wins) or probe published nothing
                // (drop — a rejected key has no row to retitle, and
                // the one-probe budget stays spent).
                if (key in inFlight && !pendingTitleUpgrades.containsKey(key)) {
                    pendingTitleUpgrades[key] = cleaned
                }
                false
            } else if (pageTitle.isNotBlank() && group.title != pageTitle) {
                // Already a per-video title — first one wins.
                false
            } else {
                groups[key] = group.copy(
                    title = cleaned,
                    variants = group.variants.map { stream ->
                        if (stream.title == group.title) stream.copy(title = cleaned) else stream
                    },
                )
                true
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
        val (filtered, hiddenToLog) = stateMutex.withLock {
            val snapshot = groups.values.toList()
            val filtered = applyAdClipFilter(snapshot)
            val hidden = snapshot.size - filtered.size
            // B1 (CP-VS-5): the filter hiding a clip is a decision
            // point — logged once per change, not once per publish.
            val logHidden = if (hidden > 0 && hidden != lastAdClipHidden) hidden else null
            lastAdClipHidden = hidden
            filtered to logHidden
        }
        _videos.value = filtered
        hiddenToLog?.let {
            diagnostics.log("VS ad-clip filter hid=$it host=${vsHostOf(currentPageUrl)}")
        }
    }

    /**
     * B1 (CP-VS-5): why [mergeProbed]'s video-only filter dropped
     * every stream — mirrors the filter's three conditions, so the
     * logged reason is the real one.
     */
    private fun audioDropReason(
        streams: List<VsStream>,
        knownAudio: Set<String>,
        probedUrl: String,
    ): String = when {
        streams.all { it.format == VsFormat.AUDIO } -> "audio-only"
        streams.size == 1 && streams[0].url == probedUrl &&
            streams[0].format == VsFormat.HLS && isAudioOnlyPlaylistUrl(probedUrl) -> "audio-only-playlist"
        streams.all { canonicalKey(it.url) in knownAudio } -> "known-audio"
        else -> "audio-only"
    }

    /** Last ad-clip hidden count (log-dedup only — see [publish]). */
    private var lastAdClipHidden: Int = 0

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
        /** B3 (CP-VS-1, P2-VS-12): session-token query params stripped by [canonicalKey]. */
        val TOKEN_QUERY_PARAMS: Set<String> = setOf("token", "sig", "exp", "expires", "st", "e")
    }
}
