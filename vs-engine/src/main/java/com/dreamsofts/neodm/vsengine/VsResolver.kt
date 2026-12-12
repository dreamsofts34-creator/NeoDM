package com.dreamsofts.neodm.vsengine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * Resolves a picked [VsStream] into a [VsResolvedDownload] — the request
 * this module hands to NeoDM's existing core-engine.
 *
 * FRESH code written for NeoDM. This is the module's only "output" half:
 * it fetches the manifest/playlist fresh at pick time (so a resolve never
 * goes stale while the user browses) and turns it into the segment list
 * the engine needs. It downloads NOTHING — no segment bytes, no keys, no
 * files. Downloading, joining and remuxing are core-engine's job
 * (`PlaylistDownloader` + `RemuxStep`); this module only describes
 * WHAT to download.
 *
 * Boundary (owner scope correction 2026-12-08 13:43 PKT — "Normal
 * Download alag hai, aur VS engine alag"): VS Engine = finder/resolver.
 * core-engine = downloader. The [VsSegment] list mirrors the engine's
 * `PlaylistSegmentInput` field-for-field so the integration maps it 1:1
 * onto `EnqueueRequest` (see `:feature-extractor` `MediaFlow` for the
 * established pattern) — no parser type ever crosses the boundary.
 *
 * DRM-protected streams are refused at resolve time (same policy as
 * the sniffer: the module never attempts circumvention).
 */
class VsResolver(
    private val sniffer: VsSnifferEngine,
    /**
     * B1 (CP-VS-5, P0-VS-4): the diagnostic sink — the resolver logs
     * only what the host's resolve lines do not already say (a
     * silently dropped companion audio track); fetch outcomes are
     * logged by [VsSnifferEngine.fetchText], DASH parse outcomes by
     * [VsDashParser]. Defaults to [VsDiagnostics.NONE].
     */
    private val diagnostics: VsDiagnostics = VsDiagnostics.NONE,
) {
    /**
     * Resolves [stream] into a download request. The manifest/playlist is
     * fetched fresh. Returns a failure for DRM streams, unparseable
     * manifests, and playlists with no downloadable segments.
     */
    suspend fun resolve(stream: VsStream): Result<VsResolvedDownload> = runCatching {
        if (stream.isDrmProtected) error("DRM-protected streams cannot be downloaded.")
        withContext(Dispatchers.IO) {
            when (stream.format) {
                VsFormat.HLS -> resolveHls(stream)
                VsFormat.DASH -> resolveDash(stream)
                else -> resolveDirect(stream)
            }
        }
    }

    private fun resolveDirect(stream: VsStream): VsResolvedDownload {
        return VsResolvedDownload(
            stream = stream,
            fileName = stream.title.trim().ifBlank { "video" },
            transferKind = VsTransferKind.DIRECT,
            estimatedTotalBytes = stream.fileSizeBytes.takeIf { it > 0L },
            durationSec = stream.durationSec,
        )
    }

    /**
     * Lane G1: fetches one playlist/manifest and turns a failure into an
     * error that names the underlying reason — the build-11 phone log
     * only ever had the generic "Unable to fetch HLS playlist", which
     * cannot distinguish a 403 from a redirect from a timeout. The
     * message carries the HTTP status / transport exception + the host
     * only, never the full URL (a playlist URL can carry a session
     * token in its query).
     */
    private suspend fun fetchPlaylist(url: String, stream: VsStream, label: String): VsFetchResult.Ok {
        return when (val result = sniffer.fetchText(url, stream.referer, stream.userAgent, stream.cookie, stream.extraHeaders)) {
            is VsFetchResult.Ok -> result
            is VsFetchResult.Http -> error("$label (HTTP ${result.status}, ${hostOf(url)})")
            is VsFetchResult.Failed -> {
                val cause = result.error
                val detail = cause.message?.takeIf { it.isNotBlank() } ?: cause.javaClass.simpleName
                error("$label (${cause.javaClass.simpleName}: $detail, ${hostOf(url)})")
            }
        }
    }

    /** Host only — never the path or query (a playlist URL can carry a session token). */
    private fun hostOf(url: String): String =
        runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown host"

    // ---- HLS ----------------------------------------------------------------

    private suspend fun resolveHls(stream: VsStream): VsResolvedDownload {
        val master = fetchPlaylist(stream.url, stream, "Unable to fetch HLS playlist")
        val masterBody = master.body
        if (masterBody.contains("SAMPLE-AES", ignoreCase = true) ||
            masterBody.contains("com.widevine", ignoreCase = true) ||
            masterBody.contains("com.apple.streamingkeydelivery", ignoreCase = true)
        ) {
            error("DRM-protected HLS stream cannot be downloaded")
        }
        val (mediaUrl, audioUrl) = if (masterBody.contains("#EXT-X-STREAM-INF")) {
            // Relative variant URLs resolve against the FINAL master URL
            // (Lane G1 — a redirecting master lives on another host).
            pickBestHlsVariant(master.finalUrl, masterBody, stream.audioUrl)
        } else {
            Pair(master.finalUrl, stream.audioUrl)
        }
        // The master body already IS the media playlist when the picked
        // variant is the final master URL (single media playlist, or a
        // redirect that landed on it) — do not fetch it twice.
        val media = if (mediaUrl == master.finalUrl) master else fetchPlaylist(mediaUrl, stream, "Unable to fetch HLS media playlist")
        val videoTrack = parseHlsMediaPlaylist(media.finalUrl, media.body)
        if (videoTrack.segments.isEmpty()) error("No downloadable segments found in HLS playlist")
        val audioTrack = audioUrl?.let { url ->
            runCatching {
                sniffer.fetchText(url, stream.referer, stream.userAgent, stream.cookie, stream.extraHeaders)
            }.getOrNull()
                ?.let { it as? VsFetchResult.Ok }
                ?.takeIf { it.body.contains("#EXTM3U") }
                ?.let { ok -> runCatching { parseHlsMediaPlaylist(ok.finalUrl, ok.body) }.getOrNull() }
        }
        if (audioUrl != null && audioTrack == null) {
            // B1 (CP-VS-5): the companion audio track fetched or
            // parsed badly and was silently dropped — the download
            // then ships video-only with no reason anywhere.
            diagnostics.log("VS resolve host=${hostOf(stream.url)} reason=audio-fetch-failed")
        }
        val durationSec = videoTrack.segments.sumOf { (it.durationMs ?: 0L) } / 1000L
        return VsResolvedDownload(
            stream = stream,
            fileName = stream.title.trim().ifBlank { "video" },
            transferKind = VsTransferKind.PLAYLIST,
            segments = videoTrack.toSegments(),
            audioSegments = audioTrack?.toSegments().orEmpty(),
            // B8 (CP-AUDIO, P1-VS-9): the variant DECLARED an audio
            // track (audioUrl != null) but its playlist could not be
            // fetched or parsed — the resolve still succeeds with the
            // video segments, and the editor shows the warning. A
            // variant with no audio track at all resolves with no
            // warning: video-only is a clean resolve, never a failure.
            audioFetchFailed = audioUrl != null && audioTrack == null,
            estimatedTotalBytes = estimateBytes(stream, durationSec),
            durationSec = durationSec,
            // B18 (CP-VS-7, P2-VS-3): this body is the media
            // playlist the segments were just taken from — no
            // #EXT-X-ENDLIST means the event is still live and the
            // snapshot is only the current window. The picker/editor
            // say so instead of presenting a partial file as
            // complete. Snapshot semantics unchanged: resolve parses
            // once, never re-fetches in a loop.
            isLive = !media.body.contains("#EXT-X-ENDLIST"),
        )
    }

    private fun pickBestHlsVariant(
        masterUrl: String,
        masterBody: String,
        streamAudioUrl: String?,
    ): Pair<String, String?> {
        val lines = masterBody.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var audioUrl = streamAudioUrl
        if (audioUrl.isNullOrBlank()) {
            val audioLine = lines.firstOrNull {
                it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO", ignoreCase = true)
            }
            val audioUri = audioLine?.let { Regex("""URI="([^"]+)"""").find(it)?.groupValues?.get(1) }
            if (audioUri != null) audioUrl = sniffer.resolveUrl(masterUrl, audioUri)
        }
        var bestUrl: String? = null
        var bestBw = -1L
        for (i in lines.indices) {
            if (lines[i].startsWith("#EXT-X-STREAM-INF:")) {
                val bw = Regex("""BANDWIDTH=(\d+)""").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                if (next != null && bw >= bestBw) {
                    bestBw = bw
                    bestUrl = sniffer.resolveUrl(masterUrl, next)
                }
            }
        }
        return Pair(bestUrl ?: masterUrl, audioUrl)
    }

    /** One parsed media playlist: init segment + segments. */
    internal data class HlsTrack(
        val initSegmentRef: String?,
        val initSegmentByteRange: LongRange?,
        val segments: List<HlsSegment>,
    ) {
        fun toSegments(): List<VsSegment> = segments.map { seg ->
            VsSegment(
                url = seg.url,
                byteRange = seg.byteRange,
                keyUri = seg.keyUri,
                keyIvHex = seg.keyIvHex,
                initSegmentRef = initSegmentRef,
                initSegmentByteRange = initSegmentByteRange,
                durationMs = seg.durationMs,
            )
        }
    }

    internal data class HlsSegment(
        val index: Int,
        val url: String,
        val durationMs: Long?,
        val keyUri: String?,
        val keyIvHex: String?,
        val byteRange: LongRange? = null,
    )

    /**
     * Parses a media playlist into its init segment + segments (keys,
     * IVs, byteranges, durations). `#EXT-X-MAP` `BYTERANGE="n@o"` is
     * honoured — the engine needs the init range when the init segment
     * is a range of a shared file.
     */
    internal fun parseHlsMediaPlaylist(playlistUrl: String, playlistText: String): HlsTrack {
        if (playlistText.contains("SAMPLE-AES", ignoreCase = true) ||
            playlistText.contains("com.widevine", ignoreCase = true) ||
            playlistText.contains("com.apple.streamingkeydelivery", ignoreCase = true)
        ) {
            error("DRM-protected HLS stream cannot be downloaded")
        }
        val segments = mutableListOf<HlsSegment>()
        var initSegmentRef: String? = null
        var initSegmentByteRange: LongRange? = null
        var currentKeyUri: String? = null
        var currentIvHex: String? = null
        var mediaSeq = 0
        var segIdx = 0
        var pendingByteRangeLen: Long? = null
        var pendingByteRangeOffset: Long? = null
        // Offset continuation is per segment URI (EXT-X-BYTERANGE without
        // an offset continues from the end of the previous range for the
        // same URI) — same rule as :feature-extractor's HlsParser.
        val nextOffsetByUri = mutableMapOf<String, Long>()
        var pendingDurationMs: Long? = null

        for (rawLine in playlistText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSeq = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val mapUri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                    if (mapUri != null) initSegmentRef = sniffer.resolveUrl(playlistUrl, mapUri)
                    val mapRange = Regex("""BYTERANGE="(\d+)@(\d+)"""").find(line)
                    if (mapRange != null) {
                        val len = mapRange.groupValues[1].toLong()
                        val off = mapRange.groupValues[2].toLong()
                        initSegmentByteRange = off until off + len
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.removePrefix("#EXT-X-BYTERANGE:").trim()
                    val parts = spec.split('@')
                    pendingByteRangeLen = parts.getOrNull(0)?.toLongOrNull()
                    pendingByteRangeOffset = parts.getOrNull(1)?.toLongOrNull()
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("""METHOD=([^,\s]+)""").find(line)?.groupValues?.get(1).orEmpty()
                    if (method.equals("AES-128", ignoreCase = true)) {
                        val keyRel = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                        currentKeyUri = keyRel?.let { sniffer.resolveUrl(playlistUrl, it) }
                        val ivHex = Regex("""IV=0x([0-9a-fA-F]+)""").find(line)?.groupValues?.get(1)
                        currentIvHex = ivHex?.let { hexToBytes(it) }?.let { bytesToHex(it) }
                    } else if (method.equals("NONE", ignoreCase = true)) {
                        currentKeyUri = null
                        currentIvHex = null
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val raw = line.removePrefix("#EXTINF:").substringBefore(',').trim()
                    pendingDurationMs = raw.toDoubleOrNull()?.let { (it * 1000).toLong() }
                }
                !line.startsWith("#") -> {
                    val resolved = sniffer.resolveUrl(playlistUrl, line)
                    // The engine rejects a key URI without its IV: the
                    // parser always derives one (explicit IV, else the
                    // media-sequence IV) — a null here would mean the
                    // caller built the request by hand.
                    val ivHex = if (currentKeyUri != null) {
                        currentIvHex ?: bytesToHex(intToIv(mediaSeq + segIdx))
                    } else null
                    val byteRange = pendingByteRangeLen?.let { len ->
                        val start = pendingByteRangeOffset
                            ?: nextOffsetByUri.getOrDefault(resolved, 0L)
                        val range = start until start + len
                        nextOffsetByUri[resolved] = start + len
                        range
                    }
                    segments += HlsSegment(
                        index = segIdx,
                        url = resolved,
                        durationMs = pendingDurationMs,
                        keyUri = currentKeyUri,
                        keyIvHex = ivHex,
                        byteRange = byteRange,
                    )
                    pendingByteRangeLen = null
                    pendingByteRangeOffset = null
                    pendingDurationMs = null
                    segIdx++
                }
            }
        }
        return HlsTrack(initSegmentRef, initSegmentByteRange, segments)
    }

    // ---- DASH ---------------------------------------------------------------

    private suspend fun resolveDash(stream: VsStream): VsResolvedDownload {
        val fetched = fetchPlaylist(stream.url, stream, "Unable to fetch DASH manifest")
        // Relative BaseURLs resolve against the FINAL manifest URL (Lane G1).
        val manifest = VsDashParser.parseManifest(fetched.finalUrl, fetched.body, diagnostics)
            ?: error("Unable to parse DASH manifest")
        if (manifest.isDrmProtected) error("DRM-protected streams cannot be downloaded.")
        val picked = manifest.variants.firstOrNull {
            it.height.toString() == stream.resolution.substringAfter('x', "") &&
                (stream.bitrateBps <= 0 || it.bandwidth == stream.bitrateBps)
        } ?: manifest.variants.firstOrNull {
            stream.resolution.isNotBlank() && it.height.toString() == stream.resolution.substringAfter('x', "")
        } ?: manifest.variants.maxByOrNull { it.bandwidth }
            ?: error("No video representation in DASH manifest")
        val videoSegments = picked.segmentUrls.map { url ->
            VsSegment(url = url, initSegmentRef = picked.initUrl)
        }
        val audioSegments = if (manifest.audioRepresentationId != null && manifest.audioSegmentUrls.isNotEmpty()) {
            manifest.audioSegmentUrls.map { url ->
                VsSegment(url = url, initSegmentRef = manifest.audioInitUrl)
            }
        } else emptyList()
        return VsResolvedDownload(
            stream = stream,
            fileName = stream.title.trim().ifBlank { "video" },
            transferKind = VsTransferKind.PLAYLIST,
            segments = videoSegments,
            audioSegments = audioSegments,
            // B8 (CP-AUDIO, P1-VS-9): the manifest declared an audio
            // representation but no audio segments could be listed —
            // the same signal as the HLS branch. Today's parser only
            // records an audio representation id when its segments
            // listed, so this is false today; the wiring is here so
            // a parser change (B12, DASH manifest shapes) surfaces
            // the failure instead of shipping video-only silently.
            audioFetchFailed = manifest.audioRepresentationId != null && audioSegments.isEmpty(),
            estimatedTotalBytes = estimateBytes(stream, manifest.durationSec),
            durationSec = manifest.durationSec,
        )
    }

    // ---- Shared helpers -----------------------------------------------------

    private fun estimateBytes(stream: VsStream, durationSec: Long): Long? {
        return if (stream.bitrateBps > 0L && durationSec > 0L) {
            stream.bitrateBps * durationSec / 8L
        } else {
            stream.fileSizeBytes.takeIf { it > 0L }
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i ->
            padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun intToIv(seq: Int): ByteArray {
        val iv = ByteArray(16)
        iv[12] = ((seq ushr 24) and 0xFF).toByte()
        iv[13] = ((seq ushr 16) and 0xFF).toByte()
        iv[14] = ((seq ushr 8) and 0xFF).toByte()
        iv[15] = (seq and 0xFF).toByte()
        return iv
    }
}
