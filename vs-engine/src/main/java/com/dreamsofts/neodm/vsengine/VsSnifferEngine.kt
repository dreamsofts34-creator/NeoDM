package com.dreamsofts.neodm.vsengine

import java.io.IOException
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/**
 * Universal multi-layer video stream sniffer.
 *
 * VENDORED from KesTrel (MIT License — see `LICENSE-KESTREL-MIT` in this
 * module; original file `VideoSnifferEngine.kt`, package `com.example.engine`,
 * copyright (c) 2026 Kestrel Contributors) and ADAPTED for NeoDM:
 *
 * - Package renamed to `com.dreamsofts.neodm.vsengine`; model types are the
 *   module's own [VsStream]/[VsFormat] (no UUID-per-detection: the registry
 *   keys by URL instead).
 * - KesTrel's `AdBlockerEngine` dependency replaced by the [VsBlocklist]
 *   interface, so the module ships no ad-blocking policy of its own.
 * - `android.webkit.CookieManager` replaced by the [VsCookieProvider]
 *   interface, so probes carry the browser session without the module
 *   touching WebView APIs (every test runs on the plain JVM).
 * - `android.net.Uri` replaced by `java.net.URI` for the same reason.
 * - JS bridge renamed `StreamVaultSniffer` -> `VsSniffer`
 *   (`__svSnifferInstalled` -> `__vsSnifferInstalled`, etc.).
 * - DASH manifest parsing delegated to [VsDashParser] (fresh NeoDM code):
 *   KesTrel only resolved `<BaseURL>` direct files and never parsed
 *   AdaptationSets, so a real DASH manifest produced a single unresolvable
 *   entry. [VsDashParser] resolves video/audio representations and segments.
 * - The `STREAM_LAB_HTML` test page was dropped (not part of a library).
 *
 * Behaviour preserved from the original: header-aware classification
 * (Sec-Fetch-Dest, Range, extensions, streaming paths), magic-byte probing
 * (#EXTM3U, <MPD, ftyp/MP4, EBML/WebM/MKV), HLS master-variant parsing with
 * `#EXT-X-MEDIA:TYPE=AUDIO` attachment, and the high-confidence fallback
 * that never drops a stream when a single-use CDN rejects probes.
 *
 * SuperX (GPL-3.0) was used as BEHAVIOUR REFERENCE ONLY for this module
 * (verify-once-per-URL, master playlist wins over a direct file). No SuperX
 * code was copied — see `proof-vs-engine.md`.
 *
 * Lane G1 (2026-12-11): the playlist fetch ([fetchText]) follows the
 * probe client's redirects itself and falls back to an in-page fetch
 * ([VsPageFetcher]) — see [VsFetchResult]/[VsPageFetcher]. The probe
 * client is built with `followRedirects(false)` on purpose (the
 * download engine implements its own redirect loop), but this module
 * never had one: any 3xx answer collapsed to `null` and the resolver
 * reported the generic "Unable to fetch HLS playlist" for every
 * redirecting variant playlist on the owner's phone (build 11).
 */
class VsSnifferEngine(
    private val okHttpClient: OkHttpClient,
    private val blocklist: VsBlocklist = VsBlocklist.ALLOW_ALL,
    private val cookieProvider: VsCookieProvider = VsCookieProvider.NONE,
    /**
     * Optional in-page fallback fetch. When the direct OkHttp fetch fails,
     * the playlist is re-fetched through the page itself
     * (`fetch(url, {credentials:'include'})` via the JS bridge), which
     * runs with the page's full session — the WebView's cookies
     * (including HttpOnly), the page Referer, the page UA. This is the
     * 1DM model: 1DM's JS layer reports the m3u8 URL *with the body
     * already read in-page* (`handleM3u8Url(..., body, ...)` →
     * `setM3u8(body, mime)`, 1dm-parity.md §3.1) instead of re-fetching
     * it from native code with a bare client. Defaults to
     * [VsPageFetcher.NONE] (no in-page fetch) — the module stays
     * JVM-testable and Android-free.
     */
    private val pageFetcher: VsPageFetcher = VsPageFetcher.NONE,
    /**
     * Step 4: bodies the page's fetch/XHR hooks already read
     * in-page ([VsRegistry.onMediaBody]). [fetchText] consults
     * this FIRST — a captured playlist body resolves with zero
     * network requests, on hosts the native client would 403 on.
     * Defaults to [VsMediaBodyStore.NONE].
     */
    private val mediaBodyStore: VsMediaBodyStore = VsMediaBodyStore.NONE,
    /**
     * Compat batch (2026-12-11): per-site capture settings
     * (1DM §21). Live-updatable by the host — the tab's site
     * settings can change while the page is open. The additional
     * extension/content-type lists only apply when
     * [VsCaptureSettings.additionalResourceSniffing] is on.
     */
    initialCaptureSettings: VsCaptureSettings = VsCaptureSettings(),
    /**
     * B1 (CP-VS-5, P0-VS-4): the diagnostic sink — one line per probe
     * outcome + one per drop reason. Defaults to [VsDiagnostics.NONE]
     * (no logging); the browser host passes the NeoLog-backed sink.
     */
    private val diagnostics: VsDiagnostics = VsDiagnostics.NONE,
) {

    /** Per-site capture settings (live-updatable by the host). */
    @Volatile
    var captureSettings: VsCaptureSettings = initialCaptureSettings
        private set

    /** Applies new per-site capture settings (live, no re-create). */
    fun updateCaptureSettings(settings: VsCaptureSettings) {
        captureSettings = settings
    }

    enum class SniffConfidence {
        NONE,
        CANDIDATE,
        HIGH_CONFIDENCE,
    }

    fun classifyRequest(
        url: String,
        requestHeaders: Map<String, String> = emptyMap(),
    ): SniffConfidence {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return SniffConfidence.NONE
        if (blocklist.isBlocked(url)) return SniffConfidence.NONE

        val lower = url.lowercase(Locale.US)
        val path = runCatching { URI(lower).path ?: "" }.getOrDefault("")

        val fetchDest = requestHeaders.headerIgnoreCase("Sec-Fetch-Dest")?.lowercase(Locale.US).orEmpty()
        val hasRange = requestHeaders.headerIgnoreCase("Range") != null
        val accept = requestHeaders.headerIgnoreCase("Accept")?.lowercase(Locale.US).orEmpty()

        // 1. Direct Chromium HTML5 <video>/<audio> signal — catches 100% of extensionless CDN URLs!
        if (fetchDest == "video" || fetchDest == "audio") {
            return SniffConfidence.HIGH_CONFIDENCE
        }

        // 2. Explicit video/manifest file extensions
        if (VIDEO_EXTENSIONS.any { path.endsWith(it) }) {
            return SniffConfidence.HIGH_CONFIDENCE
        }

        // 2b. Compat batch: a per-site additional extension
        // (1DM `getAdditionalFileExtensionsInSniffer`, mode 2 —
        // only when the site opted into additional sniffing).
        // The extension is the path suffix without its dot.
        if (captureSettings.additionalResourceSniffing) {
            val ext = path.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext.isNotBlank() &&
                ext in VsCaptureSettings.additionalExtensionSet(captureSettings.additionalFileExtensions)
            ) {
                return SniffConfidence.HIGH_CONFIDENCE
            }
        }

        // Ignore obvious non-media static assets unless disguised playlist hints exist
        val isStaticAsset = IGNORED_EXTENSIONS.any { path.endsWith(it) }
        val hasManifestHint = MANIFEST_URL_HINTS.any { lower.contains(it) }

        if (isStaticAsset && !hasManifestHint) {
            return SniffConfidence.NONE
        }

        // Skip tiny numbered HLS chunk segments (.ts / .m4s) unless Range indicates a large standalone stream
        if (path.endsWith(".ts") || path.endsWith(".m4s")) {
            return SniffConfidence.NONE
        }

        // 3. Range header on a non-static URL is a huge HTML5 media / seekable stream indicator
        if (hasRange && !isStaticAsset) {
            return SniffConfidence.HIGH_CONFIDENCE
        }

        // 4. Streaming / media URL keywords or MIME accept hints
        if (hasManifestHint ||
            accept.contains("video/") ||
            accept.contains("mpegurl") ||
            accept.contains("dash+xml") ||
            VIDEO_URL_KEYWORDS.any { lower.contains(it) }
        ) {
            return SniffConfidence.CANDIDATE
        }

        return SniffConfidence.NONE
    }

    fun isCandidateVideoUrl(url: String): Boolean {
        return classifyRequest(url, emptyMap()) != SniffConfidence.NONE
    }

    fun inferFormat(url: String, mimeType: String? = null): VsFormat {
        val lowerUrl = url.lowercase(Locale.US)
        val lowerMime = mimeType?.lowercase(Locale.US).orEmpty()
        return when {
            lowerMime.contains("mpegurl") || lowerUrl.contains(".m3u8") || lowerUrl.contains(".m3u") -> VsFormat.HLS
            lowerMime.contains("dash+xml") || lowerUrl.contains(".mpd") -> VsFormat.DASH
            lowerMime.contains("webm") || lowerUrl.contains(".webm") -> VsFormat.WEBM
            lowerMime.contains("quicktime") || lowerUrl.contains(".mov") -> VsFormat.MOV
            lowerMime.contains("matroska") || lowerUrl.contains(".mkv") -> VsFormat.MKV
            lowerMime.startsWith("audio/") || lowerUrl.contains(".m4a") || lowerUrl.contains(".mp3") -> VsFormat.AUDIO
            lowerMime.contains("mp4") || lowerUrl.contains(".mp4") || lowerUrl.contains(".m4v") -> VsFormat.MP4
            lowerMime.contains("x-flv") || lowerUrl.contains(".flv") -> VsFormat.MP4
            lowerMime.contains("3gpp") || lowerUrl.contains(".3gp") -> VsFormat.MP4
            else -> VsFormat.UNKNOWN
        }
    }

    /**
     * Probes a sniffed URL with exact WebView request headers (including iframe Referer/Origin/Cookies)
     * to resolve format, file size, and HLS master playlist qualities.
     * For high-confidence video signals, never drops the stream if a CDN rejects HEAD/duplicate probes.
     */
    suspend fun probeUrl(
        url: String,
        pageTitle: String,
        pageUrl: String,
        userAgent: String,
        requestHeaders: Map<String, String> = emptyMap(),
        thumbnailUrl: String? = null,
        isHighConfidence: Boolean = false,
        knownFormatHint: VsFormat? = null,
        /**
         * B3 (CP-VS-1, P1-VS-2): true when the candidate reached
         * the probe ONLY via a URL keyword (no extension, no
         * `Sec-Fetch-Dest: video`, no media MIME on the intercept).
         * A keyword-only candidate whose probe body is
         * segment-shaped is a media segment, not a video.
         */
        wasKeywordOnly: Boolean = false,
        /**
         * B3 (CP-VS-1, P1-VS-11): false when the request method was
         * not GET — the probe lists ONLY from a body the page
         * already captured; no network GET is ever made.
         */
        networkFetchAllowed: Boolean = true,
        /**
         * B11 (CP-VS-6, P1-6): false when the request came from a
         * subdocument (iframe) on a site with `cacheIFrameUrls =
         * OFF` — the iframe's own Referer is never used then; the
         * probe falls back to the page URL (the setting's
         * documented meaning: "never use iframe context"). The
         * video is still detected and probed — only the referer
         * changes. Defaults to true (every other caller).
         */
        useIframeReferer: Boolean = true,
    ): List<VsStream> = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext emptyList()
        if (blocklist.isBlocked(url)) {
            diagnostics.log("VS probe dropped host=${vsHostOf(url)} reason=blocklisted")
            return@withContext emptyList()
        }

        val webViewCookie = runCatching { cookieProvider.getCookie(url) }.getOrNull().orEmpty()
        val headerCookie = requestHeaders.headerIgnoreCase("Cookie").orEmpty()
        val finalCookie = headerCookie.ifBlank { webViewCookie }

        // Preserve exact iframe Referer if present; fall back to pageUrl.
        // B11 (CP-VS-6, P1-6): with the iframe-URL cache off, a
        // subdocument Referer is never forwarded — the page URL is
        // the referer (the 403 strip-retry is the backstop when the
        // page URL is itself rejected).
        val iframeReferer = requestHeaders.headerIgnoreCase("Referer").orEmpty()
        val finalReferer = if (useIframeReferer) {
            iframeReferer.ifBlank { pageUrl.takeIf { it.startsWith("http") }.orEmpty() }
        } else {
            if (iframeReferer.isNotBlank()) {
                diagnostics.log(
                    "VS probe host=${vsHostOf(url)} referer=page-fallback reason=iframe-cache-off",
                )
            }
            pageUrl.takeIf { it.startsWith("http") }.orEmpty()
        }
        val finalUa = requestHeaders.headerIgnoreCase("User-Agent")?.takeIf { it.isNotBlank() } ?: userAgent

        val extraHeaders = buildExtraHeaders(requestHeaders)
        val cleanTitle = deriveVideoTitle(pageTitle, url)
        val guessedFormat = knownFormatHint ?: inferFormat(url)

        // 1. Direct HLS parse if URL or JS hint indicates HLS
        if (guessedFormat == VsFormat.HLS) {
            // B3 (CP-VS-1, P0-VS-2): null = the body could not be
            // fetched or is not a playlist — fall through as before.
            // An EMPTY list = a real master was parsed and every
            // variant is audio-only — return it, never the fallback.
            parseHlsPlaylist(
                playlistUrl = url,
                title = cleanTitle,
                pageUrl = pageUrl,
                referer = finalReferer,
                userAgent = finalUa,
                cookie = finalCookie,
                extraHeaders = extraHeaders,
                thumbnailUrl = thumbnailUrl,
                networkAllowed = networkFetchAllowed,
            )?.let { return@withContext it }
        }

        // 2. Direct DASH parse if URL or hint indicates DASH
        if (guessedFormat == VsFormat.DASH) {
            // B3 (CP-VS-1, P0-VS-3): null = the body could not be
            // fetched or is not a manifest — fall through as before.
            // An EMPTY list = a real MPD was parsed and has no video
            // variants — return it: falling through would list a
            // dead DASH "HD" entry whose resolve always fails.
            parseDashManifest(
                mpdUrl = url,
                title = cleanTitle,
                pageUrl = pageUrl,
                referer = finalReferer,
                userAgent = finalUa,
                cookie = finalCookie,
                extraHeaders = extraHeaders,
                thumbnailUrl = thumbnailUrl,
                networkAllowed = networkFetchAllowed,
            )?.let { return@withContext it }
        }

        // B3 (CP-VS-1, P1-VS-11): a store-only probe (the request
        // was not a GET) lists ONLY from a body the page already
        // captured — the manifest parse above is its only listing
        // path. Without network there is no header/magic evidence
        // for the direct-file fallback below, so it must not run.
        if (!networkFetchAllowed) return@withContext emptyList()

        // 3. Probe headers + magic bytes via Range GET (works even when CDNs reject HEAD or disguise MIME!)
        val probeInfo = probeMediaHeadersAndMagic(url, finalReferer, finalUa, finalCookie, extraHeaders)
        val resolvedMime = probeInfo.contentType.orEmpty()

        // Magic-byte HLS detection (catches disguised .txt / .png / extensionless HLS playlists!)
        if (probeInfo.isHlsMagic || resolvedMime.contains("mpegurl", ignoreCase = true)) {
            // B3 (CP-VS-1, P0-VS-2): same null-vs-empty rule as
            // step 1 — a parsed all-audio master returns empty.
            parseHlsPlaylist(
                playlistUrl = url,
                title = cleanTitle,
                pageUrl = pageUrl,
                referer = finalReferer,
                userAgent = finalUa,
                cookie = finalCookie,
                extraHeaders = extraHeaders,
                thumbnailUrl = thumbnailUrl,
                networkAllowed = networkFetchAllowed,
            )?.let { return@withContext it }
        }

        // Magic-byte DASH detection
        if (probeInfo.isDashMagic || resolvedMime.contains("dash+xml", ignoreCase = true)) {
            // B3 (CP-VS-1, P0-VS-3): same null-vs-empty rule as
            // step 2 — a parsed MPD with no video variants returns
            // empty instead of falling through to the dead entry.
            parseDashManifest(
                mpdUrl = url,
                title = cleanTitle,
                pageUrl = pageUrl,
                referer = finalReferer,
                userAgent = finalUa,
                cookie = finalCookie,
                extraHeaders = extraHeaders,
                thumbnailUrl = thumbnailUrl,
                networkAllowed = networkFetchAllowed,
            )?.let { return@withContext it }
        }

        // B3 (CP-VS-1, P1-VS-2): a keyword-only candidate whose
        // probe body is segment-shaped — MPEG-TS sync bytes or an
        // fMP4 media segment starting with `moof` — is a media
        // segment, not a video. Never list it as a DIRECT download.
        // A real extensionless file starts with `ftyp` (a complete
        // MP4), never with `moof` or TS sync bytes, so it still
        // lists.
        if (wasKeywordOnly && (probeInfo.isTsSegment || probeInfo.isFmp4MediaSegment)) {
            diagnostics.log(
                "VS probe dropped host=${vsHostOf(url)} reason=segment-body " +
                    "shape=${if (probeInfo.isTsSegment) "ts" else "fmp4"}",
            )
            return@withContext emptyList()
        }

        val detectedMagicFormat = probeInfo.magicFormat
        val finalFormat = detectedMagicFormat ?: inferFormat(url, resolvedMime)

        val isConfirmedMediaMime = resolvedMime.startsWith("video/", ignoreCase = true) ||
            resolvedMime.startsWith("audio/", ignoreCase = true) ||
            resolvedMime.contains("mpegurl", ignoreCase = true) ||
            resolvedMime.contains("mp2t", ignoreCase = true) ||
            (resolvedMime.contains("octet-stream", ignoreCase = true) && (isHighConfidence || probeInfo.contentLength > 200_000L || detectedMagicFormat != null)) ||
            // Compat batch: a per-site additional content type
            // (1DM `getAdditionalContentTypesInSniffer`, mode 2 —
            // only when the site opted into additional sniffing).
            isAdditionalContentType(resolvedMime)

        val isClearlyNonMedia = resolvedMime.startsWith("text/html", ignoreCase = true) ||
            resolvedMime.startsWith("application/javascript", ignoreCase = true) ||
            resolvedMime.startsWith("text/javascript", ignoreCase = true) ||
            resolvedMime.startsWith("text/css", ignoreCase = true) ||
            resolvedMime.startsWith("application/json", ignoreCase = true) ||
            resolvedMime.startsWith("image/", ignoreCase = true)

        if (isClearlyNonMedia && detectedMagicFormat == null) {
            diagnostics.log(
                "VS probe dropped host=${vsHostOf(url)} reason=non-media-mime " +
                    "mime=${resolvedMime.ifBlank { "-" }}",
            )
            return@withContext emptyList()
        }

        // For low-confidence candidate URLs, require real media confirmation (MIME, magic bytes, or large binary)
        if (!isHighConfidence && !isConfirmedMediaMime && detectedMagicFormat == null) {
            diagnostics.log(
                "VS probe dropped host=${vsHostOf(url)} reason=unconfirmed-candidate " +
                    "mime=${resolvedMime.ifBlank { "-" }}",
            )
            return@withContext emptyList()
        }

        // Skip tiny blobs (< 40 KB) unless high-confidence audio/video
        if (probeInfo.contentLength in 1L..40_000L && !isConfirmedMediaMime && detectedMagicFormat == null) {
            diagnostics.log(
                "VS probe dropped host=${vsHostOf(url)} reason=tiny-file " +
                    "size=${probeInfo.contentLength}",
            )
            return@withContext emptyList()
        }

        // fMP4 init segment (build-14 phone verdict): an 838-byte
        // "MP4" with zero samples is not a video — never list it as
        // a DIRECT download. The HLS resolver attaches it via
        // `#EXT-X-MAP` when the real stream is picked.
        if (probeInfo.isInitSegment) {
            diagnostics.log(
                "VS probe dropped host=${vsHostOf(url)} reason=init-segment " +
                    "size=${probeInfo.contentLength}",
            )
            return@withContext emptyList()
        }

        // High-confidence fallback: even if probe got 403/timeout (e.g., single-connection CDN), keep it!
        val qualityLabel = guessQualityFromUrl(url) ?: when (finalFormat) {
            VsFormat.AUDIO -> "AUDIO"
            else -> "HD"
        }

        // B1 (CP-VS-5): the probe outcome — the line the build-15 log
        // never had. A high-confidence URL whose probe failed still
        // lists (the single-connection-CDN fallback above); the line
        // says what the probe actually saw.
        val listedFormat = if (finalFormat == VsFormat.UNKNOWN) VsFormat.MP4 else finalFormat
        diagnostics.log(
            "VS probe host=${vsHostOf(url)} format=${listedFormat.name.lowercase(Locale.US)} " +
                "outcome=direct size=${probeInfo.contentLength.takeIf { it > 0L } ?: "unknown"} " +
                "mime=${resolvedMime.ifBlank { "-" }}",
        )
        listOf(
            VsStream(
                url = url,
                title = cleanTitle,
                qualityLabel = qualityLabel,
                format = listedFormat,
                fileSizeBytes = probeInfo.contentLength,
                mimeType = resolvedMime.ifBlank { "video/mp4" },
                referer = finalReferer,
                userAgent = finalUa,
                cookie = finalCookie,
                extraHeaders = extraHeaders,
                thumbnailUrl = thumbnailUrl,
                sourcePageUrl = pageUrl,
            ),
        )
    }

    private data class MediaProbeInfo(
        val contentType: String?,
        val contentLength: Long,
        val isHlsMagic: Boolean = false,
        val isDashMagic: Boolean = false,
        val magicFormat: VsFormat? = null,
        /**
         * True when the held bytes ARE the whole file and it is an
         * fMP4 initialization segment (`ftyp` + `mvex`, no `mdat` /
         * `moof` — zero media samples). Twitter's
         * `#EXT-X-MAP` init segment is exactly this: an 838-byte
         * "MP4" that is not a video. Never listed as a DIRECT
         * download (build-14 phone verdict); the HLS resolver
         * attaches it via `#EXT-X-MAP` when the real stream is
         * picked.
         */
        val isInitSegment: Boolean = false,
        /**
         * B3 (CP-VS-1, P1-VS-2): the held bytes are MPEG-TS
         * segment-shaped (0x47 sync bytes at 0/188/376) — a media
         * segment, not a playable file. [detectBinaryVideoMagic]
         * also reports TS as MP4 (kept: magic-byte detection
         * itself is unchanged); this flag lets the probe tell a
         * segment from a file.
         */
        val isTsSegment: Boolean = false,
        /**
         * B3 (CP-VS-1, P1-VS-2): the held bytes start with an fMP4
         * `moof` box — a media segment. A complete MP4 file always
         * starts with `ftyp`, never with `moof`.
         */
        val isFmp4MediaSegment: Boolean = false,
    )

    private fun probeMediaHeadersAndMagic(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
    ): MediaProbeInfo {
        // Use a single fast Range GET (bytes=0-1023) to simultaneously get Content-Type,
        // total Content-Range length, AND magic bytes (#EXTM3U / ftyp / EBML) in 1 round trip!
        runCatching {
            val req = buildOkHttpRequest(
                url = url,
                referer = referer,
                userAgent = userAgent,
                cookie = cookie,
                extraHeaders = extraHeaders,
                range = "bytes=0-1023",
            )
            val call = okHttpClient.newCall(req)
            call.execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) {
                    val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    val rangeHeader = resp.header("Content-Range")
                    val totalFromRange = rangeHeader?.substringAfter('/')?.toLongOrNull() ?: -1L
                    val contentLen = if (totalFromRange > 0L) {
                        totalFromRange
                    } else if (resp.code == 200) {
                        resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    } else {
                        -1L
                    }

                    // Loop reads up to 1024 bytes so partial TCP/TLS chunks never miss magic bytes
                    val peek = ByteArray(1024)
                    var readCount = 0
                    runCatching {
                        val stream = resp.body?.byteStream()
                        if (stream != null) {
                            while (readCount < peek.size) {
                                val n = stream.read(peek, readCount, peek.size - readCount)
                                if (n <= 0) break
                                readCount += n
                            }
                        }
                    }
                    // If server ignored Range and started sending a huge 200 OK body, abort immediately
                    if (resp.code == 200 && (contentLen > peek.size || contentLen < 0L)) {
                        runCatching { call.cancel() }
                    }

                    val headText = if (readCount > 0) String(peek, 0, readCount, Charsets.UTF_8).trimStart() else ""
                    val isHls = headText.startsWith("#EXTM3U")
                    val isDash = headText.startsWith("<MPD", ignoreCase = true) ||
                        (headText.startsWith("<?xml", ignoreCase = true) && headText.contains("<MPD", ignoreCase = true))
                    val magicFmt = detectBinaryVideoMagic(peek, readCount)
                    // fMP4 init segment: the held bytes cover the
                    // whole file (contentLen <= bytes read) and it
                    // has `ftyp` + `mvex` with no `mdat`/`moof` —
                    // an init segment, not a video file. Unknown
                    // length (-1) can never prove whole-file
                    // coverage, so it is never marked here.
                    val isInitSegment = contentLen in 1L..readCount &&
                        containsBox(peek, readCount, "ftyp") &&
                        containsBox(peek, readCount, "mvex") &&
                        !containsBox(peek, readCount, "mdat") &&
                        !containsBox(peek, readCount, "moof")

                    // B3 (CP-VS-1, P1-VS-2): segment-shaped bodies.
                    // TS sync bytes at 0/188/376 (the same shape
                    // detectBinaryVideoMagic reports as MP4), and an
                    // fMP4 media segment, whose first box is `moof`.
                    val isTsSegment = readCount >= 377 &&
                        peek[0] == 0x47.toByte() && peek[188] == 0x47.toByte() &&
                        peek[376] == 0x47.toByte()
                    val isFmp4MediaSegment = readCount >= 8 &&
                        peek[4] == 'm'.code.toByte() && peek[5] == 'o'.code.toByte() &&
                        peek[6] == 'o'.code.toByte() && peek[7] == 'f'.code.toByte()

                    return MediaProbeInfo(
                        contentType = mime,
                        contentLength = contentLen,
                        isHlsMagic = isHls,
                        isDashMagic = isDash,
                        magicFormat = magicFmt,
                        isInitSegment = isInitSegment,
                        isTsSegment = isTsSegment,
                        isFmp4MediaSegment = isFmp4MediaSegment,
                    )
                }
            }
        }

        // Fallback HEAD probe if Range GET failed (e.g. 416 or CDN disallowing Range)
        runCatching {
            val req = buildOkHttpRequest(
                url = url,
                referer = referer,
                userAgent = userAgent,
                cookie = cookie,
                extraHeaders = extraHeaders,
                headOnly = true,
            )
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    return MediaProbeInfo(mime, len)
                }
            }
        }

        return MediaProbeInfo(null, -1L)
    }

    private fun containsBox(bytes: ByteArray, len: Int, box: String): Boolean {
        if (len < 4 || box.length != 4) return false
        val needle = box.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..len - 4) {
            for (j in 0..3) {
                if (bytes[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun detectBinaryVideoMagic(bytes: ByteArray, len: Int): VsFormat? {
        if (len < 12) return null
        // MP4 / MOV / M4V ISO BMFF box: bytes 4..7 == "ftyp"
        if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            val brand = String(bytes, 8, minOf(4, len - 8), Charsets.US_ASCII).lowercase(Locale.US)
            return if (brand.startsWith("qt")) VsFormat.MOV else VsFormat.MP4
        }
        // WebM / MKV EBML header: 1A 45 DF A3
        if (bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
        ) {
            val snippet = String(bytes, 0, minOf(len, 64), Charsets.ISO_8859_1).lowercase(Locale.US)
            return if (snippet.contains("webm")) VsFormat.WEBM else VsFormat.MKV
        }
        // FLV header: "FLV"
        if (bytes[0] == 'F'.code.toByte() && bytes[1] == 'L'.code.toByte() && bytes[2] == 'V'.code.toByte()) {
            return VsFormat.MP4
        }
        // MPEG-TS sync bytes at 0, 188, 376
        if (len >= 377 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte() && bytes[376] == 0x47.toByte()) {
            return VsFormat.MP4
        }
        return null
    }

    /**
     * B3 (CP-VS-1, P0-VS-2): the CODECS attribute value of an
     * `#EXT-X-STREAM-INF` line, or null when absent/unparseable.
     * Quoted form first (`CODECS="avc1.640028,mp4a.40.2"`); bare
     * form (`CODECS=avc1.640028`) second. Null means "no usable
     * signal" — the variant lists, as before.
     */
    private fun codecsAttribute(attrs: String): String? {
        Regex("""CODECS="([^"]*)"""").find(attrs)?.groupValues?.get(1)?.let { return it }
        return Regex("""CODECS=([^,\s]+)""").find(attrs)?.groupValues?.get(1)
    }

    /** Video codec identifiers (RFC 6381) — a variant lists only if CODECS names one of these. */
    private val videoCodecPrefixes = setOf("avc1", "hev1", "hvc1", "vp09", "av01", "mp4v")

    /**
     * B3 (CP-VS-1, P0-VS-2): true when the CODECS value names at
     * least one video codec. Each comma-separated token is checked
     * by its identifier (the part before the first `.`):
     * `avc1.640028` → video, `mp4a.40.2` / `ec-3` → audio.
     */
    private fun codecsContainVideoCodec(codecs: String): Boolean =
        codecs.split(',').any { token ->
            token.trim().lowercase(Locale.US).substringBefore('.').trim() in videoCodecPrefixes
        }

    /**
     * B3 (CP-VS-1, P0-VS-2): same null-vs-empty rule as
     * [parseDashManifest]. Returns null when the playlist could
     * not be fetched or the body is not a playlist ([probeUrl]
     * falls through to the header/magic probe, as before — a
     * transient fetch failure must not hide a real video).
     * Returns an EMPTY list when a real master was parsed and
     * every variant is audio-only — the caller returns that empty
     * list instead of falling through to the high-confidence
     * fallback, which would list the master URL itself as a video.
     */
    private suspend fun parseHlsPlaylist(
        playlistUrl: String,
        title: String,
        pageUrl: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
        thumbnailUrl: String?,
        /**
         * B3 (CP-VS-1, P1-VS-11): false for a store-only probe —
         * threaded into [fetchText] (a non-GET URL never fetches
         * over the network).
         */
        networkAllowed: Boolean = true,
    ): List<VsStream>? {
        val fetched = fetchText(playlistUrl, referer, userAgent, cookie, extraHeaders, networkAllowed)
        val body = (fetched as? VsFetchResult.Ok)?.body ?: return null
        if (!body.contains("#EXTM3U")) return null
        // Relative variant/audio URLs resolve against the FINAL URL
        // (after redirects), not the requested one — Lane G1: a
        // redirecting variant's segments live on the edge host.
        val playlistBaseUrl = fetched.finalUrl

        val hasDrm = body.contains("SAMPLE-AES", ignoreCase = true) ||
            body.contains("com.widevine", ignoreCase = true) ||
            body.contains("com.apple.streamingkeydelivery", ignoreCase = true) ||
            body.contains("urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true)

        val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }

        // Parse separate audio tracks declared via #EXT-X-MEDIA:TYPE=AUDIO
        val audioGroups = mutableMapOf<String, String>()
        var defaultAudioUrl: String? = null
        // B8 (CP-AUDIO, P2-VS-4): every declared audio group, for the
        // picker's language choice — one option per GROUP-ID (the
        // DEFAULT=YES rendition wins its group, the same rule as the
        // audioGroups map above), labelled NAME, else LANGUAGE, else
        // the group id. The single-audio case keeps exactly the old
        // attachment: one option whose URL is the default audio URL.
        val audioOptionsByGroup = mutableMapOf<String, VsAudioOption>()
        for (line in lines) {
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO", ignoreCase = true)) {
                val uriAttr = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1) ?: continue
                val resolvedAudio = resolveUrl(playlistBaseUrl, uriAttr)
                val groupId = Regex("""GROUP-ID="([^"]+)"""").find(line)?.groupValues?.get(1)
                val isDefault = line.contains("DEFAULT=YES", ignoreCase = true)
                if (groupId != null) {
                    if (!audioGroups.containsKey(groupId) || isDefault) {
                        audioGroups[groupId] = resolvedAudio
                    }
                    val name = Regex("""NAME="([^"]+)"""").find(line)?.groupValues?.get(1)
                    val language = Regex("""LANGUAGE="([^"]+)"""").find(line)?.groupValues?.get(1)
                    val label = name?.takeIf { it.isNotBlank() }
                        ?: language?.takeIf { it.isNotBlank() }
                        ?: groupId
                    val existing = audioOptionsByGroup[groupId]
                    if (existing == null || isDefault) {
                        audioOptionsByGroup[groupId] = VsAudioOption(groupId, label, resolvedAudio)
                    }
                }
                if (defaultAudioUrl == null || isDefault) {
                    defaultAudioUrl = resolvedAudio
                }
            }
        }
        val audioOptions = audioOptionsByGroup.values.toList()

        // Master playlist with multiple resolution/bandwidth variants
        if (body.contains("#EXT-X-STREAM-INF")) {
            val variants = mutableListOf<VsStream>()
            var sawAudioOnlyVariant = false
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    val attrs = line.removePrefix("#EXT-X-STREAM-INF:")
                    val nextUrlLine = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                    // B3 (CP-VS-1, P0-VS-2): an audio-only variant
                    // never becomes a video. The gate fires ONLY
                    // when CODECS is present AND parseable AND names
                    // no video codec — a CODECS-less master (or an
                    // unparseable CODECS value) still lists every
                    // variant: a wrong predicate hiding real videos
                    // is the worst outcome for a sniffer.
                    val codecs = codecsAttribute(attrs)
                    val isAudioOnlyVariant = codecs != null && codecs.isNotBlank() &&
                        !codecsContainVideoCodec(codecs)
                    if (isAudioOnlyVariant) {
                        diagnostics.log(
                            "VS probe dropped host=${vsHostOf(playlistUrl)} reason=audio-only-variant",
                        )
                        sawAudioOnlyVariant = true
                    } else if (nextUrlLine != null) {
                        val variantUrl = resolveUrl(playlistBaseUrl, nextUrlLine)
                        val resolution = Regex("""RESOLUTION=(\d+x\d+)""").find(attrs)?.groupValues?.get(1).orEmpty()
                        val bandwidth = Regex("""BANDWIDTH=(\d+)""").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                        val audioGroupId = Regex("""AUDIO="([^"]+)"""").find(attrs)?.groupValues?.get(1)
                        val matchedAudioUrl = audioGroupId?.let { audioGroups[it] } ?: defaultAudioUrl
                        val height = resolution.substringAfter('x', "").toIntOrNull() ?: 0
                        val quality = formatQualityLabel(height, bandwidth)
                        variants += VsStream(
                            url = variantUrl,
                            title = title,
                            qualityLabel = quality,
                            resolution = resolution,
                            format = VsFormat.HLS,
                            fileSizeBytes = -1L,
                            mimeType = "application/vnd.apple.mpegurl",
                            referer = referer,
                            userAgent = userAgent,
                            cookie = cookie,
                            extraHeaders = extraHeaders,
                            audioUrl = matchedAudioUrl,
                            audioOptions = audioOptions,
                            thumbnailUrl = thumbnailUrl,
                            isDrmProtected = hasDrm,
                            bitrateBps = bandwidth,
                            sourcePageUrl = pageUrl,
                        )
                    }
                }
                i++
            }

            // B3 (CP-VS-1, P0-VS-2): every variant was audio-only —
            // the master is not a video. Do NOT fall through to the
            // single-media path below: that would list the master
            // URL itself as a video. (A malformed master whose
            // STREAM-INF lines carry no URL at all still falls
            // through, as before — no variant was filtered there.)
            if (variants.isEmpty() && sawAudioOnlyVariant) return emptyList()

            if (variants.isNotEmpty()) {
                val sampleMedia = fetchText(variants.first().url, referer, userAgent, cookie, extraHeaders, networkAllowed)
                    .let { it as? VsFetchResult.Ok }?.body
                val durationSec = sampleMedia?.let { computeHlsDurationSeconds(it) } ?: -1L
                // B18 (CP-VS-7, P2-VS-3): liveness of the event, read
                // off the same sample media playlist — no extra
                // fetch. A playlist without #EXT-X-ENDLIST is a live
                // broadcast; every variant of the master shares the
                // event, so the flag rides on all of them. An
                // unfetchable sample leaves it false (unknown is not
                // live — the resolver decides definitively at pick
                // time from the media playlist it actually resolves).
                val sampleIsLive = sampleMedia?.let { !it.contains("#EXT-X-ENDLIST") } ?: false
                val listed = variants
                    .distinctBy { it.url }
                    .map { v ->
                        val estBytes = if (durationSec > 0L && v.bitrateBps > 0L) {
                            (v.bitrateBps * durationSec) / 8L
                        } else {
                            -1L
                        }
                        v.copy(durationSec = durationSec, fileSizeBytes = estBytes, isLive = sampleIsLive)
                    }
                    .sortedByDescending { it.bitrateBps }
                // B1 (CP-VS-5): the HLS outcome — variant count + DRM
                // flag, so a listed-but-unresolvable stream is
                // diagnosable from the log, not from a guess.
                diagnostics.log(
                    "VS probe host=${vsHostOf(playlistUrl)} format=hls variants=${listed.size} " +
                        "drm=$hasDrm",
                )
                return listed
            }
        }

        // Single media playlist (#EXTINF segments)
        val durationSec = computeHlsDurationSeconds(body)
        diagnostics.log(
            "VS probe host=${vsHostOf(playlistUrl)} format=hls variants=1 drm=$hasDrm",
        )
        return listOf(
            VsStream(
                url = playlistBaseUrl,
                title = title,
                qualityLabel = guessQualityFromUrl(playlistBaseUrl) ?: "HLS",
                format = VsFormat.HLS,
                fileSizeBytes = -1L,
                durationSec = durationSec,
                mimeType = "application/vnd.apple.mpegurl",
                referer = referer,
                userAgent = userAgent,
                cookie = cookie,
                extraHeaders = extraHeaders,
                thumbnailUrl = thumbnailUrl,
                isDrmProtected = hasDrm,
                sourcePageUrl = pageUrl,
                // B18 (CP-VS-7, P2-VS-3): this body IS the media
                // playlist — no #EXT-X-ENDLIST means live.
                isLive = !body.contains("#EXT-X-ENDLIST"),
            ),
        )
    }

    /**
     * DASH manifest resolution — delegated to [VsDashParser] (fresh NeoDM
     * code). KesTrel's original only scanned `<BaseURL>` direct files, which
     * left real SegmentTemplate/SegmentList manifests as a single
     * unresolvable entry; the parser below resolves video representations
     * (with heights/bandwidths) and the companion audio representation.
     *
     * Returns null when the manifest could not be fetched or the body
     * is not an MPD ([probeUrl] falls through to the header/magic
     * probe, as before). Returns an EMPTY list when a real MPD was
     * fetched and parsed but has no video variants — B3 (CP-VS-1,
     * P0-VS-3): the caller returns that empty list instead of falling
     * through to the high-confidence fallback, which would list a dead
     * DASH "HD" entry whose resolve always fails.
     */
    private suspend fun parseDashManifest(
        mpdUrl: String,
        title: String,
        pageUrl: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
        thumbnailUrl: String?,
        /**
         * B3 (CP-VS-1, P1-VS-11): false for a store-only probe —
         * threaded into [fetchText] (a non-GET URL never fetches
         * over the network).
         */
        networkAllowed: Boolean = true,
    ): List<VsStream>? {
        val fetched = fetchText(mpdUrl, referer, userAgent, cookie, extraHeaders, networkAllowed)
        val body = (fetched as? VsFetchResult.Ok)?.body ?: return null
        if (!body.contains("<MPD", ignoreCase = true)) {
            // B1 (CP-VS-5): the URL said DASH but the body is not a
            // manifest — the fallthrough to the header/magic probe
            // would otherwise hide which step gave up.
            diagnostics.log("VS dash parse host=${vsHostOf(mpdUrl)} reason=not-a-manifest")
            return null
        }
        val streams = VsDashParser.parseManifestText(
            // Relative BaseURLs resolve against the FINAL URL (Lane G1).
            mpdUrl = fetched.finalUrl,
            manifestText = body,
            title = title,
            pageUrl = pageUrl,
            referer = referer,
            userAgent = userAgent,
            cookie = cookie,
            extraHeaders = extraHeaders,
            thumbnailUrl = thumbnailUrl,
            diagnostics = diagnostics,
        )
        if (streams.isNotEmpty()) {
            diagnostics.log(
                "VS probe host=${vsHostOf(mpdUrl)} format=dash variants=${streams.size} " +
                    "drm=${streams.any { it.isDrmProtected }}",
            )
        }
        return streams
    }

    private fun buildOkHttpRequest(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
        range: String? = null,
        headOnly: Boolean = false,
    ): Request {
        val builder = Request.Builder().url(url)
        extraHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) runCatching { builder.header(k, v) }
        }
        if (userAgent.isNotBlank()) runCatching { builder.header("User-Agent", userAgent) }
        if (referer.isNotBlank()) runCatching { builder.header("Referer", referer) }
        if (cookie.isNotBlank()) runCatching { builder.header("Cookie", cookie) }
        if (headOnly) {
            builder.head()
        } else {
            builder.get()
            if (!range.isNullOrBlank()) runCatching { builder.header("Range", range) }
        }
        return builder.build()
    }

    /**
     * Fetches a playlist/manifest body (max 2 MB). Visible for [VsResolver].
     *
     * Lane G1 (build-11 phone verdict): two defects lived here.
     *
     * 1. REDIRECTS WERE NEVER FOLLOWED. The probe client is built with
     *    `followRedirects(false)` / `followSslRedirects(false)` — by
     *    design, with the comment that "the probe and the worker
     *    implement their own redirect loop" — but this function had no
     *    loop: any 3xx answer returned `null` and the resolver reported
     *    the generic "Unable to fetch HLS playlist". Detection still
     *    worked (the master playlist the page itself requested returns
     *    200), but every resolve failed because the variant media
     *    playlist URL 302-redirects to a signed edge URL — the exact
     *    7/7 failure pattern on the owner's phone. The loop below
     *    follows 301/302/303/307/308 (max [MAX_FETCH_REDIRECT_HOPS]
     *    hops, relative `Location` resolved against the current URL),
     *    sends the previous URL as Referer on each hop, and strips
     *    Cookie + Authorization when the hop changes host or downgrades
     *    https → http (the download worker's rule, same as browsers).
     *
     * 2. A FAILURE HAD NO REASON. The old `String?` return collapsed
     *    every failure (403, redirect, timeout, DNS) into `null`.
     *    This now returns [VsFetchResult] so the resolver can report
     *    the status / exception + host in the error message.
     *
     * B22: a direct fetch that dies on a transient IOException gets
     * exactly one retry (see fetchTextDirect) before the fallback.
     *
     * Fallback: when the direct fetch fails, the playlist is re-fetched
     * through the page itself ([pageFetcher] — the 1DM model, see
     * [VsPageFetcher]), which runs with the page's full session. The
     * returned [VsFetchResult.Ok.finalUrl] is the URL the body was
     * actually fetched from — relative segment URLs resolve against
     * it, not the requested URL (a redirecting variant's segments
     * live on the edge host, not the master host).
     */
    suspend fun fetchText(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
        /**
         * B3 (CP-VS-1, P1-VS-11): false when the request method was
         * not GET — the body store is the ONLY source (a captured
         * body resolves with zero network requests); a store miss
         * fails without ever touching the network. Defaults to true
         * (the resolver always fetches).
         */
        networkAllowed: Boolean = true,
    ): VsFetchResult {
        // Step 4: a body the page already read in-page wins over
        // any network request (1DM §3.1/§5.2 — the body arrives
        // from the page, so no native re-fetch is ever needed).
        mediaBodyStore.bodyFor(url)?.let { body ->
            diagnostics.log("VS fetch host=${vsHostOf(url)} outcome=captured-body")
            return VsFetchResult.Ok(body.take(MAX_FETCH_TEXT_CHARS), url)
        }
        if (!networkAllowed) {
            // B3: a store-only probe whose body was never captured —
            // fail here, before the direct fetch or the in-page
            // fallback could GET a POST-only URL.
            val result = VsFetchResult.Failed(
                IllegalStateException("network fetch disabled for non-GET URL"),
            )
            diagnostics.log("VS fetch host=${vsHostOf(url)} outcome=${describeFetch(result)}")
            return result
        }
        val direct = fetchTextDirect(url, referer, userAgent, cookie, extraHeaders)
        if (direct is VsFetchResult.Ok) return direct
        // In-page fallback only (never first): the page's own fetch
        // follows redirects itself and carries the full session.
        // B11 (CP-VS-6, P1-4): the fallback returns the FINAL URL
        // after redirects — relative segment URLs resolve against
        // the host the body actually came from, not the requested
        // URL (the old code returned the requested URL here, the
        // exact class Lane G1 fixed for the direct fetch).
        val viaPage = runCatching { pageFetcher.fetchText(url) }.getOrNull()
        if (viaPage != null && viaPage.body.isNotBlank()) {
            // B1 (CP-VS-5): the fallback mattered — the direct
            // failure is part of the outcome, not hidden by it.
            diagnostics.log(
                "VS fetch host=${vsHostOf(url)} outcome=page-fallback-ok " +
                    "direct=${describeFetch(direct)}",
            )
            return VsFetchResult.Ok(
                viaPage.body.take(MAX_FETCH_TEXT_CHARS),
                viaPage.finalUrl.ifBlank { url },
            )
        }
        diagnostics.log("VS fetch host=${vsHostOf(url)} outcome=${describeFetch(direct)}")
        return direct
    }

    /** One-word fetch outcome for the diagnostic line (no URL, no body). */
    private fun describeFetch(result: VsFetchResult): String = when (result) {
        is VsFetchResult.Ok -> "ok"
        is VsFetchResult.Http -> "http-${result.status}"
        is VsFetchResult.Failed -> "failed-${result.error.javaClass.simpleName}"
    }

    private suspend fun fetchTextDirect(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
    ): VsFetchResult {
        val first = fetchWithRedirects(url, referer, userAgent, cookie, extraHeaders)
        // 403-retry without Referer + Cookie (build-14 phone verdict:
        // twimg rejects a foreign Referer as anti-hotlink — the
        // resolver's playlist fetch sent the niazitv page URL and
        // 403'd 3×). One retry, whole loop (a 403 can arrive after a
        // hop); the retry carries no Referer and no Cookie. If it
        // also fails, the ORIGINAL 403 stands — never a silent
        // fallback. Same rule as the engine probe
        // (`EngineImpl.probeOnce`).
        if (first is VsFetchResult.Http && first.status == 403 &&
            (referer.isNotBlank() || cookie.isNotBlank())
        ) {
            // B1 (CP-VS-5): the strip retry is a decision point — a
            // later 403 in the phone log must show whether it ran.
            diagnostics.log("VS fetch host=${vsHostOf(url)} retry=no-referer")
            val retry = fetchWithRedirects(url, "", userAgent, "", extraHeaders)
            if (retry is VsFetchResult.Ok) return retry
            return first
        }
        // B22: one bounded retry on a transient transport failure.
        // Phone log 2026-12-12 08:19:44-45: two probe fetches died
        // with failed-IOException on cellular, then the same host
        // answered a second later — a probe IOException means the
        // video is not listed that round, so detection looked
        // flaky. An IOException (reset, timeout, handshake abort)
        // is not an answer; a fresh attempt usually lands. HTTP
        // statuses are answers and never retry here (the 403
        // strip-retry above is the one status exception), and a
        // non-IOException failure (redirect loop, malformed URL)
        // would fail identically. The retry runs BEFORE the
        // in-page fallback in fetchText, carries the same session,
        // and is bounded to exactly one extra attempt after a
        // short delay so probe latency stays sane.
        if (first is VsFetchResult.Failed && first.error is IOException) {
            diagnostics.log("VS fetch host=${vsHostOf(url)} retry=transient-io")
            delay(FETCH_RETRY_DELAY_MS)
            return fetchWithRedirects(url, referer, userAgent, cookie, extraHeaders)
        }
        return first
    }

    /** The redirect loop (one fetch attempt): follows 301/302/303/307/308. */
    private fun fetchWithRedirects(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
    ): VsFetchResult {
        var currentUrl = url
        var currentReferer = referer
        var currentCookie = cookie
        var currentExtraHeaders = extraHeaders
        var hops = 0
        while (true) {
            when (val once = fetchTextOnce(currentUrl, currentReferer, userAgent, currentCookie, currentExtraHeaders)) {
                is FetchOnceResult.Body -> return VsFetchResult.Ok(once.body, currentUrl)
                is FetchOnceResult.Error -> return once.result
                is FetchOnceResult.Redirect -> {
                    if (hops >= MAX_FETCH_REDIRECT_HOPS) {
                        return VsFetchResult.Failed(
                            IllegalStateException("redirect loop after $MAX_FETCH_REDIRECT_HOPS hops"),
                        )
                    }
                    val nextUrl = resolveUrl(currentUrl, once.location)
                    val nextHost = runCatching { URI(nextUrl).host?.lowercase(Locale.ROOT) }.getOrNull()
                    val currentHost = runCatching { URI(currentUrl).host?.lowercase(Locale.ROOT) }.getOrNull()
                    val downgrade = runCatching {
                        URI(nextUrl).scheme.equals("http", ignoreCase = true) &&
                            URI(currentUrl).scheme.equals("https", ignoreCase = true)
                    }.getOrDefault(false)
                    if (nextHost != currentHost || downgrade) {
                        // Cross-host (or downgrade) hop: never leak the
                        // session to the new host — same rule as the
                        // download worker and browsers.
                        currentCookie = ""
                        currentExtraHeaders = currentExtraHeaders.filterKeys {
                            !it.equals("Authorization", ignoreCase = true)
                        }
                    }
                    currentReferer = currentUrl
                    currentUrl = nextUrl
                    hops++
                }
            }
        }
    }

    /** One hop of the redirect loop (no redirect handling here). */
    private fun fetchTextOnce(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
    ): FetchOnceResult {
        return runCatching {
            val req = buildOkHttpRequest(url, referer, userAgent, cookie, extraHeaders)
            okHttpClient.newCall(req).execute().use { resp ->
                when {
                    resp.isSuccessful -> FetchOnceResult.Body(
                        resp.body?.string()?.take(MAX_FETCH_TEXT_CHARS).orEmpty(),
                    )
                    resp.code in REDIRECT_STATUS_CODES &&
                        !resp.header("Location").isNullOrBlank() ->
                        FetchOnceResult.Redirect(resp.header("Location")!!)
                    else -> FetchOnceResult.Error(VsFetchResult.Http(resp.code))
                }
            }
        }.getOrElse { FetchOnceResult.Error(VsFetchResult.Failed(it)) }
    }

    private sealed interface FetchOnceResult {
        data class Body(val body: String) : FetchOnceResult
        data class Redirect(val location: String) : FetchOnceResult
        data class Error(val result: VsFetchResult) : FetchOnceResult
    }

    /**
     * The request headers the probe forwards (`origin`,
     * `authorization`, `accept`, `accept-language` and `x-*`) —
     * the same filter the intercept path uses. Public so the
     * registry can rebuild a stream's forwarded headers from a
     * later intercept (step 3 upgrade).
     */
    fun buildExtraHeaders(rawHeaders: Map<String, String>): Map<String, String> {
        val keepKeys = setOf("origin", "authorization", "accept", "accept-language")
        return rawHeaders.entries
            .filter { (k, v) ->
                val lk = k.lowercase(Locale.US)
                v.isNotBlank() && (lk in keepKeys || lk.startsWith("x-"))
            }
            .associate { it.key to it.value }
    }

    /**
     * Compat batch: true when [mimeType] is one of the site's
     * additional content types (mode 2 only — the site must have
     * opted into additional sniffing). The MIME type is compared
     * without parameters and lower-cased.
     */
    fun isAdditionalContentType(mimeType: String): Boolean {
        if (!captureSettings.additionalResourceSniffing) return false
        val normalized = mimeType.substringBefore(';').trim().lowercase(Locale.US)
        if (normalized.isBlank()) return false
        return normalized in VsCaptureSettings.additionalContentTypeSet(captureSettings.additionalContentTypes)
    }

    private fun Map<String, String>.headerIgnoreCase(name: String): String? {
        return entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    fun computeHlsDurationSeconds(playlistBody: String): Long {
        var total = 0.0
        for (line in playlistBody.lines()) {
            if (line.startsWith("#EXTINF:")) {
                val secs = line.removePrefix("#EXTINF:")
                    .substringBefore(',')
                    .trim()
                    .toDoubleOrNull()
                if (secs != null && secs > 0) total += secs
            }
        }
        return total.toLong()
    }

    fun resolveUrl(baseUrl: String, relative: String): String {
        if (relative.startsWith("http://") || relative.startsWith("https://")) return relative
        return runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)
    }

    private fun formatQualityLabel(height: Int, bandwidth: Long): String {
        return when {
            height >= 2160 -> "4K"
            height >= 1440 -> "2K"
            height >= 1080 -> "1080P"
            height >= 720 -> "720P"
            height >= 540 -> "540P"
            height >= 480 -> "480P"
            height >= 360 -> "360P"
            height > 0 -> "${height}P"
            bandwidth >= 5_000_000L -> "1080P"
            bandwidth >= 2_500_000L -> "720P"
            bandwidth >= 1_000_000L -> "480P"
            bandwidth > 0L -> "360P"
            else -> "HLS"
        }
    }

    private fun guessQualityFromUrl(url: String): String? {
        val lower = url.lowercase(Locale.US)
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
     * B18 (CP-VS-7, P2-VS-1): the title cleaning [deriveVideoTitle]
     * applies — trim, strip a trailing " - Watch / Video / Home /
     * Stream" suffix, trim again. The 64-char cap and the
     * "Home"/"http" selection rules stay in [deriveVideoTitle]
     * (must not change); the registry's title upgrade
     * ([VsRegistry.maybeUpgradeTitle]) reuses exactly this
     * cleaning so an upgraded title matches a probed one.
     */
    fun cleanVideoTitle(rawTitle: String): String =
        rawTitle.trim()
            .replace(Regex("""\s*[-|•]\s*(Watch|Video|Home|Stream).*$""", RegexOption.IGNORE_CASE), "")
            .trim()

    private fun deriveVideoTitle(pageTitle: String, url: String): String {
        val cleanedPage = cleanVideoTitle(pageTitle)
        if (cleanedPage.isNotBlank() && !cleanedPage.equals("Home", true) && !cleanedPage.startsWith("http")) {
            return cleanedPage.take(64)
        }
        val segment = runCatching { URI(url).path ?: "" }.getOrNull().orEmpty()
            .substringAfterLast('/')
            .substringBeforeLast('.')
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
        return segment.ifBlank { "Captured Video" }.take(64)
    }

    companion object {
        /** Max playlist/manifest body kept in memory (was a bare 2_000_000 literal). */
        const val MAX_FETCH_TEXT_CHARS: Int = 2_000_000
        /** Max redirects followed per fetch (the download worker allows 20; playlists are short). */
        const val MAX_FETCH_REDIRECT_HOPS: Int = 10
        /**
         * B22: pause before the one transient-IOException retry in
         * fetchTextDirect. Short on purpose — probes fire per
         * observed request and a long backoff would stall
         * detection; long enough for a cellular radio to settle.
         */
        const val FETCH_RETRY_DELAY_MS: Long = 300L
        private val REDIRECT_STATUS_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)

        private val VIDEO_EXTENSIONS = listOf(
            ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".3gp", ".flv", ".avi", ".ogv", ".m3u8", ".m3u", ".mpd",
        )

        private val IGNORED_EXTENSIONS = listOf(
            ".js", ".mjs", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico",
            ".woff", ".woff2", ".ttf", ".otf", ".eot", ".vtt", ".srt", ".json", ".map",
        )

        private val MANIFEST_URL_HINTS = listOf(
            ".m3u8", ".m3u", ".mpd", "/hls/", "/dash/", "master.m3u", "playlist.m3u",
            "chunklist", "manifest", "index.m3u",
        )

        private val VIDEO_URL_KEYWORDS = listOf(
            ".mp4", ".webm", ".mkv", ".mov", ".flv",
            "videoplayback", "mime=video", "content_type=video",
            "/get_video", "/stream/", "/video/", "/videos/", "/media/", "/dl/", "/download/",
        )
    }
}

/**
 * Deep JavaScript sniffer injected into WebView pages (vendored from KesTrel,
 * MIT — see the header on [VsSnifferEngine]; bridge renamed
 * `StreamVaultSniffer` -> `VsSniffer`):
 * - Scans <video>, <source>, og:video, and PerformanceResourceTiming entries
 * - Captures play/loadedmetadata events on any dynamically created <video>
 * - Hooks fetch() & XMLHttpRequest to detect BOTH video MIME headers AND
 *   #EXTM3U / <MPD magic content inside responses (catches obfuscated /
 *   extensionless HLS URLs)
 *
 * The host page calls `window.VsSniffer.onMediaFound(url, title, poster,
 * formatHint)`; the browser forwards those calls to
 * [VsRegistry.onDomMedia]. The script de-duplicates per page (the `seen`
 * set) and is safe to inject repeatedly (re-injection just re-scans).
 */
const val VS_SNIFFER_INJECTION_JS = """
    (function() {
        if (window.__vsSnifferInstalled) {
            if (window.__vsScanDom) window.__vsScanDom();
            return;
        }
        window.__vsSnifferInstalled = true;
        var seen = new Set();
        var scannedScripts = typeof WeakSet !== 'undefined' ? new WeakSet() : null;

        // B11 (CP-VS-6, P2-8): the default resource-timing buffer
        // (~250 entries) evicts early entries on media-heavy pages
        // before the page-finish scan runs — a manifest fetched
        // first is gone by the time __vsScanDom reads the list.
        // 1000 entries is headroom, not unbounded: the entries
        // are name-only resource records.
        try {
            if (window.performance && window.performance.setResourceTimingBufferSize) {
                window.performance.setResourceTimingBufferSize(1000);
            }
        } catch (e) {}

        // B11 (CP-VS-6, P1-7): the host calls this when the
        // site's additional lists change, before re-injecting.
        // `seen` forgets every reported URL so the re-scan below
        // re-reports ones that were rejected under the old lists.
        // Published videos are safe: the registry still holds
        // their keys, so a re-report is a silent no-op there —
        // only registry-cleared rejected keys re-probe.
        window.__vsClearSeen = function() { seen.clear(); };

        function report(url, poster, customTitle, formatHint) {
            if (!url || typeof url !== 'string') return;
            if (url.startsWith('blob:') || url.startsWith('data:')) return;
            try {
                var abs = new URL(url, window.location.href).href;
                if (!abs.startsWith('http://') && !abs.startsWith('https://')) return;
                var key = abs + '|' + (formatHint || '');
                if (seen.has(key)) return;
                seen.add(key);
                if (window.VsSniffer && window.VsSniffer.onMediaFound) {
                    window.VsSniffer.onMediaFound(
                        abs,
                        customTitle || document.title || '',
                        poster || '',
                        formatHint || ''
                    );
                }
            } catch (e) {}
        }

        // Compat batch (2026-12-11): a <video> element playing a
        // blob: URL (the page fetched the file and handed the
        // player an object URL — the bytes never crossed a
        // fetch/XHR the hooks could see, e.g. blob-response XHR
        // or a WebSocket source). The blob itself is only valid
        // inside this page, so the native side reads its metadata
        // from the page's blob registry before listing it — the
        // URL is never probed over the network.
        function reportBlob(url, poster, customTitle) {
            if (!url || typeof url !== 'string') return;
            try {
                var key = 'blob:' + url;
                if (seen.has(key)) return;
                seen.add(key);
                if (window.VsSniffer && window.VsSniffer.onBlobMediaFound) {
                    window.VsSniffer.onBlobMediaFound(
                        url,
                        customTitle || document.title || '',
                        poster || ''
                    );
                }
            } catch (e) {}
        }

        // One video src, http(s) or blob: — the blob: branch is
        // the only place blob: URLs enter the sniffer (report()
        // above still drops them everywhere else).
        function reportVideoSrc(src, poster, title) {
            if (!src || typeof src !== 'string') return;
            if (src.indexOf('blob:') === 0) {
                reportBlob(src, poster, title);
                return;
            }
            report(src, poster, title, 'VIDEO');
        }

        function looksLikeMedia(u) {
            if (!u || typeof u !== 'string') return false;
            var l = u.toLowerCase();
            if (l.indexOf('.m3u8') !== -1 ||
                   l.indexOf('.m3u') !== -1 ||
                   l.indexOf('.mp4') !== -1 ||
                   l.indexOf('.webm') !== -1 ||
                   l.indexOf('.mpd') !== -1 ||
                   l.indexOf('.mov') !== -1 ||
                   l.indexOf('.mkv') !== -1 ||
                   l.indexOf('mime=video') !== -1 ||
                   l.indexOf('/hls/') !== -1 ||
                   l.indexOf('playlist') !== -1 ||
                   l.indexOf('manifest') !== -1) {
                return true;
            }
            // Compat batch: per-site additional extensions — the
            // host sets window.__vsExtraMediaExtensions (e.g.
            // ['.m2ts', '.f4v']) from the site's settings. A URL
            // carrying one counts as media even though no built-in
            // rule matches it. Guarded: a missing var reads as [].
            try {
                var extraExts = window.__vsExtraMediaExtensions || [];
                for (var k = 0; k < extraExts.length; k++) {
                    var e = (extraExts[k] || '').toLowerCase();
                    if (e && l.indexOf(e) !== -1) return true;
                }
            } catch (err) {}
            return false;
        }

        function inspectContentTypeAndBody(url, contentType, textSample) {
            var ct = (contentType || '').toLowerCase();
            if (ct.indexOf('mpegurl') !== -1) {
                report(url, '', document.title, 'HLS');
                return;
            }
            if (ct.indexOf('dash+xml') !== -1) {
                report(url, '', document.title, 'DASH');
                return;
            }
            if (ct.indexOf('video/') === 0) {
                report(url, '', document.title, 'MP4');
                return;
            }
            // Compat batch: per-site additional content types — the
            // host sets window.__vsExtraMediaTypes from the site's
            // settings (same list the native probe gate uses).
            try {
                var extraTypes = window.__vsExtraMediaTypes || [];
                if (extraTypes.indexOf(ct) !== -1) {
                    report(url, '', document.title, 'MP4');
                    return;
                }
            } catch (err) {}
            if (textSample && typeof textSample === 'string') {
                var trimmed = textSample.trimStart();
                if (trimmed.indexOf('#EXTM3U') === 0) {
                    report(url, '', document.title, 'HLS');
                } else if (trimmed.indexOf('<MPD') === 0 || (trimmed.indexOf('<?xml') === 0 && trimmed.indexOf('<MPD') !== -1)) {
                    report(url, '', document.title, 'DASH');
                }
            }
        }

        function scanDocument(doc) {
            if (!doc) return;
            var ogImg = (doc.querySelector('meta[property="og:image"]') || {}).content || '';
            var ogVid = doc.querySelector('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]');
            if (ogVid && ogVid.content) {
                // B18 (CP-VS-7, P2-VS-1): the og:video's own title
                // is og:title — on a video page it names the video,
                // while doc.title carries the site suffix the
                // native cleaner strips anyway. Falls back to the
                // page title when the page declares no og:title.
                var ogTitle = (doc.querySelector('meta[property="og:title"]') || {}).content || '';
                report(ogVid.content, ogImg, ogTitle || doc.title || document.title, 'VIDEO');
            }
            var videos = doc.querySelectorAll('video');
            videos.forEach(function(v) {
                var poster = v.getAttribute('poster') || ogImg;
                var title = v.getAttribute('data-title') || v.getAttribute('title') || doc.title || document.title;
                if (v.currentSrc) reportVideoSrc(v.currentSrc, poster, title);
                if (v.src) reportVideoSrc(v.src, poster, title);
                v.querySelectorAll('source').forEach(function(s) {
                    if (s.src) reportVideoSrc(s.src, poster, title);
                });
            });

            // Scan inline <script> configs (JWPlayer, Clappr, Video.js, Plyr, file hosters)
            try {
                var urlRx = /https?:\\?\/\\?\/[^\s"'<>\\)]+?\.(?:m3u8|mp4|webm|mpd|mov|mkv)(?:\?[^\s"'<>\\)]*)?/gi;
                var scripts = doc.scripts || [];
                for (var i = 0; i < scripts.length; i++) {
                    var sc = scripts[i];
                    if (scannedScripts && scannedScripts.has(sc)) continue;
                    if (scannedScripts) scannedScripts.add(sc);
                    var txt = sc.textContent;
                    // B11 (CP-VS-6, P2-8): the old 250,000-char cap
                    // skipped modern bundled player configs (multi-
                    // hundred-KB scripts). The cap is raised to
                    // 1,000,000 chars — a bounded scan, not an open
                    // one: the 8-match reporting cap below is kept.
                    if (!txt || txt.length > 1000000) continue;
                    var matches = txt.match(urlRx);
                    if (matches) {
                        for (var j = 0; j < Math.min(matches.length, 8); j++) {
                            var cleanUrl = matches[j].replace(/\\\//g, '/');
                            var hint = cleanUrl.toLowerCase().indexOf('.m3u8') !== -1 ? 'HLS' : '';
                            report(cleanUrl, ogImg, doc.title || document.title, hint);
                        }
                    }
                }
            } catch (err) {}

            // Recursively scan accessible same-origin iframes
            try {
                var frames = doc.querySelectorAll('iframe');
                frames.forEach(function(f) {
                    try {
                        if (f.contentDocument) scanDocument(f.contentDocument);
                    } catch (crossOrigin) {}
                });
            } catch (err) {}

            // B11 (CP-VS-6, P1-8): pierce open shadow roots —
            // querySelectorAll never crosses a shadow boundary, so
            // a custom-element player hosting its <video> in a
            // shadow root is invisible to the scan above. Recursive
            // and additive; bounded by the MutationObserver
            // debounce like the rest of the scan. Closed shadow
            // roots report a null shadowRoot and are unreachable
            // by design — nothing to do for them.
            try {
                var all = doc.querySelectorAll('*');
                for (var k = 0; k < all.length; k++) {
                    var sr = all[k].shadowRoot;
                    if (sr) scanDocument(sr);
                }
            } catch (err) {}
        }

        window.__vsScanDom = function() {
            scanDocument(document);
            // Also inspect already-loaded performance resource entries
            try {
                if (window.performance && window.performance.getEntriesByType) {
                    var entries = window.performance.getEntriesByType('resource') || [];
                    entries.forEach(function(e) {
                        if (e && e.name && looksLikeMedia(e.name)) {
                            report(e.name, '', document.title, '');
                        }
                    });
                }
            } catch (err) {}
        };

        // Capture play/loadedmetadata on dynamically loaded <video> players
        ['play', 'loadedmetadata', 'canplay'].forEach(function(evt) {
            document.addEventListener(evt, function(e) {
                var v = e.target;
                if (v && v.tagName === 'VIDEO') {
                    // B18 (CP-VS-7, P2-VS-1): the element is in hand
                    // — its own title wins. The old code passed
                    // document.title here, discarding the per-video
                    // title the scan collects for the same element.
                    var vTitle = v.getAttribute('data-title') || v.getAttribute('title') || document.title;
                    var poster = v.getAttribute('poster') || '';
                    if (v.currentSrc) reportVideoSrc(v.currentSrc, poster, vTitle);
                    if (v.src) reportVideoSrc(v.src, poster, vTitle);
                    v.querySelectorAll('source').forEach(function(s) {
                        if (s.src) reportVideoSrc(s.src, poster, vTitle);
                    });
                }
            }, true);
        });

        // Read a cloned response body to completion, up to maxChars —
        // chunk by chunk, cancelling once the cap is hit (a playlist
        // larger than one chunk must arrive whole; a huge body must
        // never be buffered in full). Calls done(text) with what was
        // read. Step 4: the old hook read only the FIRST chunk, so a
        // playlist past one chunk arrived truncated.
        function readBodyUpTo(cloned, maxChars, done) {
            if (!cloned.body || !cloned.body.getReader || typeof TextDecoder === 'undefined') {
                if (cloned.text) {
                    cloned.text().then(function(txt) { done(txt.slice(0, maxChars)); }).catch(function(){});
                }
                return;
            }
            var reader = cloned.body.getReader();
            var decoder = new TextDecoder('utf-8');
            var parts = [];
            var total = 0;
            function pump() {
                reader.read().then(function(res) {
                    if (res.done) {
                        try { parts.push(decoder.decode()); } catch (ignore) {}
                        done(parts.join(''));
                        return;
                    }
                    if (res.value) {
                        var chunk = decoder.decode(res.value, { stream: true });
                        var room = maxChars - total;
                        if (room <= 0) {
                            try { reader.cancel(); } catch (ignore) {}
                            done(parts.join(''));
                            return;
                        }
                        if (chunk.length > room) chunk = chunk.slice(0, room);
                        parts.push(chunk);
                        total += chunk.length;
                    }
                    pump();
                }).catch(function() { done(parts.join('')); });
            }
            pump();
        }

        // Is this body worth sending to the native side? A playlist
        // (#EXTM3U / <MPD) or a small JSON body (scanned for
        // embedded media URLs). Anything else stays a URL-only
        // report — video bytes never cross the bridge.
        function isReportableBody(ct, text) {
            if (!text) return false;
            var trimmed = text.replace(/^\s+/, '');
            if (trimmed.indexOf('#EXTM3U') === 0) return true;
            if (trimmed.indexOf('<MPD') === 0) return true;
            if (trimmed.indexOf('<?xml') === 0 && trimmed.indexOf('<MPD') !== -1) return true;
            var lc = (ct || '').toLowerCase();
            if (lc.indexOf('json') !== -1 && text.length < 262144) return true;
            return false;
        }

        function reportBody(url, ct, text) {
            try {
                if (window.VsSniffer && window.VsSniffer.onMediaBody && isReportableBody(ct, text)) {
                    window.VsSniffer.onMediaBody(url, text.slice(0, 2097152), ct || '');
                }
            } catch (e) {}
        }

        // Hook window.fetch to inspect Content-Type + #EXTM3U response text
        var origFetch = window.fetch;
        if (origFetch) {
            window.fetch = function(input, init) {
                var u = (typeof input === 'string') ? input : (input && input.url);
                if (looksLikeMedia(u)) report(u, '', document.title, '');
                return origFetch.apply(this, arguments).then(function(resp) {
                    try {
                        var finalUrl = resp.url || u;
                        var ct = resp.headers ? (resp.headers.get('content-type') || '') : '';
                        inspectContentTypeAndBody(finalUrl, ct, null);
                        var isManifestOrText = ct.indexOf('text/') !== -1 || ct.indexOf('mpegurl') !== -1 || ct.indexOf('xml') !== -1 || ct.indexOf('json') !== -1;
                        var clHeader = resp.headers ? resp.headers.get('content-length') : null;
                        var cl = clHeader ? parseInt(clHeader, 10) : -1;
                        var isSmallUnknown = (!ct || ct.indexOf('octet-stream') !== -1) && cl > 0 && cl < 262144;
                        if ((isManifestOrText && (cl <= 0 || cl < 524288)) || isSmallUnknown) {
                            var cloned = resp.clone();
                            readBodyUpTo(cloned, 2097152, function(txt) {
                                inspectContentTypeAndBody(finalUrl, ct, txt.slice(0, 1024));
                                reportBody(finalUrl, ct, txt);
                            });
                        }
                    } catch (e) {}
                    return resp;
                });
            };
        }

        // Hook XMLHttpRequest to inspect response headers & #EXTM3U / <MPD bodies
        var origOpen = XMLHttpRequest.prototype.open;
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.open = function(method, url) {
            this.__vsUrl = url;
            if (looksLikeMedia(url)) report(url, '', document.title, '');
            return origOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.send = function() {
            this.addEventListener('load', function() {
                try {
                    var finalUrl = this.responseURL || this.__vsUrl;
                    var ct = this.getResponseHeader('content-type') || '';
                    // B11 (CP-VS-6, P1-5): for responseType 'json'
                    // responseText is empty by spec, so the old
                    // read sent nothing and the registry's small-JSON
                    // scan never ran for that response. Read the
                    // parsed response back as text instead (1DM §3.1
                    // does the same) and feed the same reportBody
                    // gate — the 262,144-char small-JSON bound
                    // still applies. Other types keep the text-only
                    // read: arrayBuffer/blob bodies are never read
                    // (video bytes must never cross the bridge).
                    var full = '';
                    if (this.responseType === '' || this.responseType === 'text') {
                        full = this.responseText || '';
                    } else if (this.responseType === 'json') {
                        try { full = JSON.stringify(this.response) || ''; } catch (e) { full = ''; }
                    }
                    inspectContentTypeAndBody(finalUrl, ct, full.slice(0, 1024));
                    reportBody(finalUrl, ct, full);
                } catch (e) {}
            });
            return origSend.apply(this, arguments);
        };

        // Compat batch (2026-12-11): hook WebSocket (1DM §3 — a
        // Proxy on construct, Reflect.construct so subclasses,
        // instanceof, statics and the no-new throw all keep the
        // platform's behaviour). A passive 'message' listener
        // observes TEXT frames that look like playlists/manifests
        // and forwards them through the same onMediaBody bridge
        // the fetch/XHR hooks use. HARD GUARDS: binary frames
        // (Blob/ArrayBuffer — video bytes) are ignored, messages
        // over 262,144 chars are ignored, the socket is never
        // blocked, delayed or altered, and every failure is
        // swallowed — a broken hook must never break the page.
        // Sockets opened BEFORE this script injects (page finish)
        // are missed, exactly like the fetch/XHR hooks above.
        try {
            var OrigWS = window.WebSocket;
            if (OrigWS && typeof Proxy !== 'undefined' && typeof Reflect !== 'undefined' && !window.__vsWsHooked) {
                window.__vsWsHooked = true;
                window.WebSocket = new Proxy(OrigWS, {
                    construct: function(target, args, newTarget) {
                        var ws = Reflect.construct(target, args, newTarget);
                        try {
                            var wsUrl = '';
                            try { wsUrl = new URL(String(args[0]), window.location.href).href; } catch (e) { wsUrl = String(args[0] || ''); }
                            ws.addEventListener('message', function(ev) {
                                try {
                                    var data = ev && ev.data;
                                    if (typeof data !== 'string') return;
                                    if (data.length > 262144) return;
                                    var t = data.replace(/^\s+/, '');
                                    var isManifest = t.indexOf('#EXTM3U') === 0 ||
                                        t.indexOf('<MPD') === 0 ||
                                        (t.indexOf('<?xml') === 0 && t.indexOf('<MPD') !== -1);
                                    var isJson = t.charAt(0) === '{' || t.charAt(0) === '[';
                                    if (!isManifest && !isJson) return;
                                    if (window.VsSniffer && window.VsSniffer.onMediaBody) {
                                        window.VsSniffer.onMediaBody(wsUrl, data.slice(0, 2097152), '');
                                    }
                                } catch (e) {}
                            });
                        } catch (e) {}
                        return ws;
                    }
                });
            }
        } catch (e) {}

        try {
            var scanTimer = null;
            var obs = new MutationObserver(function() {
                if (scanTimer) return;
                scanTimer = setTimeout(function() {
                    scanTimer = null;
                    window.__vsScanDom();
                }, 600);
            });
            obs.observe(document.documentElement || document.body, { childList: true, subtree: true });
        } catch (e) {}

        window.__vsScanDom();
        setTimeout(window.__vsScanDom, 1500);
    })();
"""
