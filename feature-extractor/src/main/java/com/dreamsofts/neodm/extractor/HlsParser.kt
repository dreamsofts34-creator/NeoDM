package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import java.net.URI

/**
 * HLS playlist parsing (Phase 5.2, FR-506–FR-508, FR-510–FR-513,
 * contracts §9.3–§9.6). Pure Kotlin, no Android imports, JVM-testable
 * on the recorded fixtures under `src/test/resources/manifests/`.
 *
 * - Master playlists resolve to variants (quality / bandwidth /
 *   codecs, plus the audio renditions they reference).
 * - Media playlists resolve to segment lists, with `EXT-X-MAP` init
 *   segments, `EXT-X-BYTERANGE` ranges, and AES-128 key rotation
 *   (explicit `IV=` or the media-sequence-derived IV).
 * - Live playlists (no `EXT-X-ENDLIST`) parse cleanly with
 *   `isLive = true`; the record-until-stop-or-reject decision is made
 *   by the quality picker before the download starts (FR-511) — the
 *   parser never decides it.
 * - DRM (`SAMPLE-AES`, or a `KEYFORMAT` naming Widevine / PlayReady /
 *   FairPlay) is [ParseResult.Err] with reason `"DRM not supported"`
 *   — no key fetch, no circumvention (FR-512).
 * - Malformed input is [ParseResult.Err], never a crash (FR-513).
 * - Inputs are bounded (contracts §9.4): manifest text over 1 MiB
 *   or more than 10,000 segments is [ParseResult.Err], never an OOM.
 *
 * The parser returns parser types only. The engine boundary is
 * [PlaylistSegmentInput] — see [HlsSegment.toPlaylistInput]; parser
 * types never cross into `:core-engine` (G-2). The parser is a
 * stateless object: all parse state lives in locals of one call.
 */
object HlsParser {

    /** Manifest text cap (contracts §9.4): 1 MiB. */
    const val MAX_MANIFEST_CHARS = 1_048_576

    /** Segment-count cap per playlist (contracts §9.4). */
    const val MAX_SEGMENTS = 10_000

    /** The exact DRM refusal reason (FR-512). */
    const val DRM_NOT_SUPPORTED = "DRM not supported"

    /**
     * Parses [text] fetched from [baseUrl] (the manifest URL — relative
     * segment/variant URLs resolve against it, FR-510). Dispatches on
     * content: a playlist containing `#EXT-X-STREAM-INF` is a master,
     * anything else a media playlist.
     */
    fun parse(text: String, baseUrl: String): ParseResult<HlsPlaylist> {
        val lines = checkedLines(text) ?: return ParseResult.Err(
            "Manifest too large (max 1 MiB, got ${text.length} chars)",
        )
        if (lines.isEmpty() || lines[0] != "#EXTM3U") {
            return ParseResult.Err("Malformed manifest: missing #EXTM3U")
        }
        return if (lines.any { it.startsWith("#EXT-X-STREAM-INF:") }) {
            parseMaster(lines, baseUrl)
        } else {
            parseMedia(lines, baseUrl)
        }
    }

    /** Parses a master playlist (variants + audio renditions). */
    fun parseMaster(text: String, baseUrl: String): ParseResult<HlsPlaylist.Master> {
        val lines = checkedLines(text) ?: return ParseResult.Err(
            "Manifest too large (max 1 MiB, got ${text.length} chars)",
        )
        if (lines.isEmpty() || lines[0] != "#EXTM3U") {
            return ParseResult.Err("Malformed manifest: missing #EXTM3U")
        }
        return parseMaster(lines, baseUrl)
    }

    /** Parses a media playlist (segment list). */
    fun parseMedia(text: String, baseUrl: String): ParseResult<HlsPlaylist.Media> {
        val lines = checkedLines(text) ?: return ParseResult.Err(
            "Manifest too large (max 1 MiB, got ${text.length} chars)",
        )
        if (lines.isEmpty() || lines[0] != "#EXTM3U") {
            return ParseResult.Err("Malformed manifest: missing #EXTM3U")
        }
        return parseMedia(lines, baseUrl)
    }

    /** The size-bounded line split, or null when the text is over the cap. */
    private fun checkedLines(text: String): List<String>? {
        if (text.length > MAX_MANIFEST_CHARS) return null
        return text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    private fun parseMaster(
        lines: List<String>,
        baseUrl: String,
    ): ParseResult<HlsPlaylist.Master> {
        val variants = mutableListOf<HlsVariant>()
        val audio = mutableListOf<HlsAudioRendition>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-MEDIA:"))
                    if (attrs["TYPE"] == "AUDIO") {
                        val uri = attrs["URI"] ?: return ParseResult.Err(
                            "Malformed manifest: #EXT-X-MEDIA audio rendition without URI",
                        )
                        audio += HlsAudioRendition(
                            groupId = attrs["GROUP-ID"] ?: "",
                            url = resolve(baseUrl, uri),
                            language = attrs["LANGUAGE"],
                            name = attrs["NAME"],
                        )
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-STREAM-INF:"))
                    // The variant URI is the next non-tag line.
                    var j = i + 1
                    while (j < lines.size && lines[j].startsWith("#")) j++
                    if (j >= lines.size) {
                        return ParseResult.Err(
                            "Malformed manifest: #EXT-X-STREAM-INF without a variant URI",
                        )
                    }
                    variants += HlsVariant(
                        url = resolve(baseUrl, lines[j]),
                        bandwidthBps = attrs["BANDWIDTH"]?.toLongOrNull(),
                        resolution = attrs["RESOLUTION"],
                        codecs = attrs["CODECS"],
                        audioGroup = attrs["AUDIO"],
                    )
                    i = j
                }
            }
            i++
        }
        if (variants.isEmpty()) {
            return ParseResult.Err("Malformed manifest: master playlist has no variants")
        }
        return ParseResult.Ok(HlsPlaylist.Master(variants, audio))
    }

    private fun parseMedia(
        lines: List<String>,
        baseUrl: String,
    ): ParseResult<HlsPlaylist.Media> {
        var targetDurationMs: Long? = null
        var mediaSequence = 0L
        var isLive = true
        var pendingDurationMs: Long? = null
        // The byte range the next segment carries (length + optional
        // explicit offset; a missing offset continues per-URI).
        var pendingRangeLength: Long? = null
        var pendingRangeOffset: Long? = null
        var currentInitUrl: String? = null
        var currentInitRange: LongRange? = null
        var currentKeyUri: String? = null
        var currentKeyIvHex: String? = null
        // Offset continuation per segment URI (EXT-X-BYTERANGE without
        // an offset continues from the end of the previous range for
        // the same URI).
        val nextOffsetByUri = mutableMapOf<String, Long>()
        val segments = mutableListOf<HlsSegment>()

        for (line in lines) {
            when {
                line == "#EXTM3U" -> Unit
                line == "#EXT-X-ENDLIST" -> isLive = false
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDurationMs = line
                        .removePrefix("#EXT-X-TARGETDURATION:")
                        .trim().toDoubleOrNull()?.let { (it * 1000).toLong() }
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line
                        .removePrefix("#EXT-X-MEDIA-SEQUENCE:")
                        .trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-MAP:"))
                    val uri = attrs["URI"] ?: return ParseResult.Err(
                        "Malformed manifest: #EXT-X-MAP without URI",
                    )
                    currentInitUrl = resolve(baseUrl, uri)
                    currentInitRange = attrs["BYTERANGE"]?.let { spec ->
                        parseByteRangeSpec(spec)?.let { (length, offset) ->
                            // No offset in a MAP byterange means the
                            // sub-range starts at the beginning of the file.
                            val start = offset ?: 0L
                            LongRange(start, start + length - 1)
                        }
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-KEY:"))
                    when (attrs["METHOD"]) {
                        null -> return ParseResult.Err(
                            "Malformed manifest: #EXT-X-KEY without METHOD",
                        )
                        "NONE" -> {
                            currentKeyUri = null
                            currentKeyIvHex = null
                        }
                        "AES-128" -> {
                            val format = attrs["KEYFORMAT"] ?: "identity"
                            if (isDrmKeyFormat(format)) {
                                return ParseResult.Err(DRM_NOT_SUPPORTED)
                            }
                            currentKeyUri = attrs["URI"]?.let { resolve(baseUrl, it) }
                                ?: return ParseResult.Err(
                                    "Malformed manifest: AES-128 #EXT-X-KEY without URI",
                                )
                            // The explicit IV applies to the segments
                            // that follow; without one the IV is derived
                            // from the media sequence at segment time.
                            currentKeyIvHex = attrs["IV"]?.let { normalizeIv(it) }
                        }
                        else -> return ParseResult.Err(DRM_NOT_SUPPORTED)
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.removePrefix("#EXT-X-BYTERANGE:").trim()
                    val parsed = parseByteRangeSpec(spec) ?: return ParseResult.Err(
                        "Malformed manifest: bad #EXT-X-BYTERANGE '$spec'",
                    )
                    pendingRangeLength = parsed.first
                    pendingRangeOffset = parsed.second
                }
                line.startsWith("#EXTINF:") -> {
                    val raw = line.removePrefix("#EXTINF:").substringBefore(",").trim()
                    pendingDurationMs = raw.toDoubleOrNull()?.let { (it * 1000).toLong() }
                        ?: return ParseResult.Err(
                            "Malformed manifest: bad #EXTINF duration '$raw'",
                        )
                }
                line.startsWith("#") -> Unit // Other tags: ignored.
                else -> {
                    // A segment URI line.
                    val durationMs = pendingDurationMs ?: return ParseResult.Err(
                        "Malformed manifest: segment without #EXTINF",
                    )
                    if (segments.size >= MAX_SEGMENTS) {
                        return ParseResult.Err(
                            "Too many segments (max $MAX_SEGMENTS)",
                        )
                    }
                    val url = resolve(baseUrl, line)
                    val byteRange = pendingRangeLength?.let { length ->
                        val offset = pendingRangeOffset
                            ?: nextOffsetByUri.getOrDefault(url, 0L)
                        val range = LongRange(offset, offset + length - 1)
                        nextOffsetByUri[url] = range.endInclusive + 1
                        range
                    }
                    val sequence = mediaSequence + segments.size
                    segments += HlsSegment(
                        url = url,
                        durationMs = durationMs,
                        byteRange = byteRange,
                        keyUri = currentKeyUri,
                        keyIvHex = currentKeyUri?.let {
                            currentKeyIvHex ?: sequenceIvHex(sequence)
                        },
                        initSegmentUrl = currentInitUrl,
                        initSegmentByteRange = currentInitRange,
                    )
                    pendingDurationMs = null
                    pendingRangeLength = null
                    pendingRangeOffset = null
                }
            }
        }
        if (segments.isEmpty()) {
            return ParseResult.Err("Malformed manifest: media playlist has no segments")
        }
        return ParseResult.Ok(
            HlsPlaylist.Media(segments, isLive, targetDurationMs),
        )
    }

    /**
     * Parses a byterange spec `n` or `n@o` into (length, offset?) —
     * the offset is null when the range continues per-URI.
     */
    private fun parseByteRangeSpec(spec: String): Pair<Long, Long?>? {
        val parts = spec.split("@")
        if (parts.size > 2) return null
        val length = parts[0].toLongOrNull() ?: return null
        if (length <= 0) return null
        val offset = if (parts.size == 2) parts[1].toLongOrNull() ?: return null else null
        return length to offset
    }

    /**
     * Parses a comma-separated `KEY=VALUE` attribute list. Values may
     * be quoted (`CODECS="avc1.640028,mp4a.40.2"`) — commas inside
     * quotes never split. Quotes are stripped from the value.
     */
    internal fun parseAttributes(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var i = 0
        while (i < raw.length) {
            val eq = raw.indexOf('=', i)
            if (eq < 0) break
            val key = raw.substring(i, eq).trim()
            var j = eq + 1
            val value = if (j < raw.length && raw[j] == '"') {
                val end = raw.indexOf('"', j + 1)
                val v = if (end < 0) raw.substring(j + 1) else raw.substring(j + 1, end)
                j = if (end < 0) raw.length else end + 1
                v
            } else {
                val end = raw.indexOf(',', j).takeIf { it >= 0 } ?: raw.length
                val v = raw.substring(j, end)
                j = end
                v
            }
            if (key.isNotEmpty()) out[key] = value
            i = j
            if (i < raw.length && raw[i] == ',') i++
        }
        return out
    }

    /** True when a KEYFORMAT names a DRM system (FairPlay/PlayReady/Widevine). */
    private fun isDrmKeyFormat(format: String): Boolean {
        val lower = format.lowercase()
        return lower.contains("widevine") ||
            lower.contains("playready") ||
            lower.contains("fairplay") ||
            lower.contains("streamingkeydelivery")
    }

    /**
     * Normalises an explicit `IV=0x…` value to 32 lowercase hex chars
     * (16 bytes, left-padded with zeros).
     */
    internal fun normalizeIv(raw: String): String {
        val hex = raw.removePrefix("0x").removePrefix("0X").lowercase()
        return hex.padStart(32, '0').takeLast(32)
    }

    /** The media-sequence-derived IV: the sequence as a 16-byte big-endian value. */
    internal fun sequenceIvHex(sequence: Long): String =
        sequence.toString(16).padStart(32, '0')

    /** Resolves [relative] against [baseUrl] (absolute URLs pass through). */
    internal fun resolve(baseUrl: String, relative: String): String =
        try {
            URI(baseUrl).resolve(relative).toString()
        } catch (_: Exception) {
            // A base the URI parser rejects (never expected from a
            // fetched manifest URL) falls back to the raw value rather
            // than failing the whole parse.
            relative
        }
}

/** A parsed HLS playlist — master (variants) or media (segments). */
sealed interface HlsPlaylist {
    /** A master playlist: pickable variants + their audio renditions. */
    data class Master(
        val variants: List<HlsVariant>,
        val audioRenditions: List<HlsAudioRendition>,
    ) : HlsPlaylist

    /** A media playlist: the segment list (+ whether it is live). */
    data class Media(
        val segments: List<HlsSegment>,
        val isLive: Boolean,
        val targetDurationMs: Long?,
    ) : HlsPlaylist
}

/** One variant from a master playlist (a pickable format). */
data class HlsVariant(
    val url: String,
    val bandwidthBps: Long?,
    val resolution: String?,
    val codecs: String?,
    val audioGroup: String?,
)

/** One `#EXT-X-MEDIA` audio rendition from a master playlist. */
data class HlsAudioRendition(
    val groupId: String,
    val url: String,
    val language: String?,
    val name: String?,
)

/** One segment from a media playlist. */
data class HlsSegment(
    val url: String,
    val durationMs: Long?,
    val byteRange: LongRange?,
    val keyUri: String?,
    val keyIvHex: String?,
    val initSegmentUrl: String?,
    val initSegmentByteRange: LongRange? = null,
) {
    /** The engine-boundary form (G-2): the parser's segment as a [PlaylistSegmentInput]. */
    fun toPlaylistInput(): PlaylistSegmentInput = PlaylistSegmentInput(
        url = url,
        byteRange = byteRange,
        keyUri = keyUri,
        keyIvHex = keyIvHex,
        initSegmentRef = initSegmentUrl,
        initSegmentByteRange = initSegmentByteRange,
        durationMs = durationMs,
    )
}
