package com.dreamsofts.neodm.extractor

/**
 * The generic manifest extractor (Phase 5.3, FR-501/502/510–512,
 * contracts §9, T102/T116/T117): any HLS (`.m3u8`) or DASH (`.mpd`)
 * manifest URL, resolved by content sniffing — never by trusting the
 * URL suffix alone (a manifest endpoint may carry no suffix, and a
 * suffix may lie). It fetches the manifest text (via [ManifestFetcher]
 * — extraction input, never a download), parses it with the pure
 * parsers, and returns the pickable formats.
 *
 * Registry order (see `AppModule.provideExtractor`): site extractors
 * first (specific hosts), this extractor second (the fallback for any
 * `http(s)` URL), the debug fake last for its one test URL. This
 * extractor claims every `http(s)` URL in `supports` and sniffs the
 * content in [extract] — a non-manifest body returns
 * `NotSupported`, never an error, so the registry's fallback chain
 * stays honest.
 *
 * Mapping (decided at Chunk 2, contracts §9–§10):
 * - HLS master → streams = the variants (kind MANIFEST — the variant
 *   URL is a media playlist, resolved later via [extractSegments]);
 *   manifests = []. A separate audio rendition is exposed in the
 *   parser model but is NOT separately downloaded in this chunk (the
 *   variant playlist is assumed muxed, which covers the overwhelming
 *   majority of HLS streams).
 * - HLS media playlist → streams = []; manifests = [the playlist];
 *   duration = the sum of the segment durations.
 * - DASH MPD → streams = the video representations (kind VIDEO_ONLY,
 *   `representationId` = the representation id, URL = the MPD URL);
 *   manifests = [the MPD]; duration = the MPD duration. The pick
 *   resolves through [extractSegments], which auto-includes the
 *   highest-bandwidth audio representation after the video segments.
 *
 * DRM is never fetched and never circumvented: a manifest carrying a
 * protection scheme returns `Error("DRM not supported")` (contracts
 * §9.5). A live DASH manifest (`type="dynamic"`) is a typed error —
 * it has no finite segment list, so no pick can be made from it; HLS
 * live is the record-until-stop path (FR-511).
 */
class GenericManifestExtractor(
    private val fetcher: ManifestFetcher,
) : Extractor {

    override fun supports(url: String): Boolean {
        val scheme = try {
            java.net.URI(url).scheme?.lowercase()
        } catch (_: Exception) {
            null
        }
        return scheme == "http" || scheme == "https"
    }

    override suspend fun extract(url: String, context: ExtractContext): ExtractResult {
        if (!supports(url)) return ExtractResult.NotSupported("not an http(s) URL: $url")
        return when (val fetched = fetcher.fetchText(url, context)) {
            is FetchResult.Err -> ExtractResult.Error(fetched.reason)
            is FetchResult.Ok -> parseManifest(url, fetched.text)
        }
    }

    private fun parseManifest(url: String, text: String): ExtractResult {
        val trimmed = text.trimStart()
        return when {
            trimmed.startsWith("#EXTM3U") -> parseHls(url, text)
            trimmed.contains("<MPD") -> parseDash(url, text)
            else -> ExtractResult.NotSupported("not a manifest (no #EXTM3U / <MPD>)")
        }
    }

    private fun parseHls(url: String, text: String): ExtractResult {
        return when (val parsed = HlsParser.parse(text, url)) {
            is ParseResult.Err -> ExtractResult.Error(parsed.reason)
            is ParseResult.Ok -> when (val playlist = parsed.value) {
                is HlsPlaylist.Master -> ExtractResult.Success(
                    title = null,
                    streams = playlist.variants.map { variant ->
                        Stream(
                            url = variant.url,
                            kind = StreamKind.MANIFEST,
                            qualityLabel = variant.resolution,
                            bandwidthBps = variant.bandwidthBps,
                            codecs = variant.codecs,
                        )
                    },
                    manifests = emptyList(),
                    metadata = ExtractMetadata(durationMs = null),
                )
                is HlsPlaylist.Media -> ExtractResult.Success(
                    title = null,
                    streams = emptyList(),
                    // Phase 5.5 follow-up (SC-5.5): the fetched text rides
                    // the manifest so extractSegments reuses it instead
                    // of fetching the URL a second time (a second fetch
                    // would mint a fresh signed generation and lose the
                    // expiry stagger the segments were picked from).
                    manifests = listOf(Manifest(url, ManifestKind.HLS, text)),
                    metadata = ExtractMetadata(durationMs = totalDurationMs(playlist.segments)),
                )
            }
        }
    }

    private fun parseDash(url: String, text: String): ExtractResult {
        return when (val parsed = DashParser.parse(text, url)) {
            is ParseResult.Err -> ExtractResult.Error(parsed.reason)
            is ParseResult.Ok -> {
                val videoReps = parsed.value.periods
                    .flatMap { it.adaptations }
                    .flatMap { it.representations }
                    .filter { rep ->
                        rep.contentType == "video" ||
                            rep.mimeType?.startsWith("video/") == true
                    }
                ExtractResult.Success(
                    title = null,
                    streams = videoReps.map { rep ->
                        Stream(
                            url = url,
                            kind = StreamKind.VIDEO_ONLY,
                            qualityLabel = qualityLabel(rep),
                            bandwidthBps = rep.bandwidthBps,
                            codecs = rep.codecs,
                            representationId = rep.id,
                        )
                    },
                    manifests = listOf(Manifest(url, ManifestKind.DASH, text)),
                    metadata = ExtractMetadata(durationMs = parsed.value.durationMs),
                )
            }
        }
    }

    private fun qualityLabel(rep: DashRepresentation): String? =
        if (rep.width != null && rep.height != null) "${rep.width}x${rep.height}" else null

    override suspend fun extractSegments(
        manifest: Manifest,
        context: ExtractContext,
        representationId: String?,
    ): ParseResult<ParsedManifest> {
        // Phase 5.5 follow-up (SC-5.5): reuse the manifest text the
        // extract call already fetched (carried on the Manifest) —
        // fetching the URL again would mint a fresh signed generation
        // and lose the expiry stagger. A manifest without text (built
        // by hand, or from a refresh that only knows the URL) fetches,
        // exactly as before.
        val fetched = manifest.text ?: when (val result = fetcher.fetchText(manifest.url, context)) {
            is FetchResult.Err -> return ParseResult.Err(result.reason)
            is FetchResult.Ok -> result.text
        }
        return when (manifest.kind) {
            ManifestKind.HLS -> extractHlsSegments(manifest.url, fetched)
            ManifestKind.DASH -> extractDashSegments(manifest.url, fetched, representationId)
        }
    }

    private fun extractHlsSegments(url: String, text: String): ParseResult<ParsedManifest> {
        return when (val parsed = HlsParser.parse(text, url)) {
            is ParseResult.Err -> ParseResult.Err(parsed.reason)
            is ParseResult.Ok -> when (val playlist = parsed.value) {
                is HlsPlaylist.Master ->
                    ParseResult.Err("manifest is a master playlist — pick a variant first")
                is HlsPlaylist.Media -> ParseResult.Ok(
                    ParsedManifest(
                        segments = playlist.segments.map { it.toPlaylistInput() },
                        isLive = playlist.isLive,
                        totalDurationMs = totalDurationMs(playlist.segments),
                    ),
                )
            }
        }
    }

    private fun extractDashSegments(
        url: String,
        text: String,
        representationId: String?,
    ): ParseResult<ParsedManifest> {
        return when (val parsed = DashParser.parse(text, url)) {
            is ParseResult.Err -> ParseResult.Err(parsed.reason)
            is ParseResult.Ok -> {
                val reps = parsed.value.periods
                    .flatMap { it.adaptations }
                    .flatMap { it.representations }
                val video = pickVideoRepresentation(reps, representationId)
                    ?: return ParseResult.Err("no video representation found")
                val audio = reps
                    .filter { rep ->
                        rep.contentType == "audio" ||
                            rep.mimeType?.startsWith("audio/") == true
                    }
                    .maxByOrNull { it.bandwidthBps ?: 0 }
                // Video first, then the best audio: the remux step
                // (Chunk 3) groups by init segment, never by order.
                val segments = video.toPlaylistInputs() +
                    (audio?.toPlaylistInputs() ?: emptyList())
                ParseResult.Ok(
                    ParsedManifest(
                        segments = segments,
                        isLive = false,
                        totalDurationMs = parsed.value.durationMs,
                    ),
                )
            }
        }
    }

    private fun pickVideoRepresentation(
        reps: List<DashRepresentation>,
        representationId: String?,
    ): DashRepresentation? {
        if (representationId != null) {
            return reps.firstOrNull { it.id == representationId }
        }
        return reps
            .filter { rep ->
                rep.contentType == "video" ||
                    rep.mimeType?.startsWith("video/") == true
            }
            .maxByOrNull { it.bandwidthBps ?: 0 }
    }

    private fun totalDurationMs(segments: List<HlsSegment>): Long? {
        val durations = segments.mapNotNull { it.durationMs }
        return durations.takeIf { it.isNotEmpty() }?.sum()
    }
}
