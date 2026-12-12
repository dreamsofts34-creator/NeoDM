package com.dreamsofts.neodm.vsengine

/**
 * Video format recognised by the VS Engine.
 *
 * Fresh code written for NeoDM. The format set mirrors what a browser sniffer
 * can actually download: direct containers, HLS and DASH. AUDIO is a
 * legitimate format for a *track*, but an audio-only stream is never a video
 * on its own — see [VsRegistry], which attaches audio tracks to their video
 * variant instead of listing them.
 */
enum class VsFormat(val label: String, val defaultExt: String) {
    MP4("MP4", "mp4"),
    HLS("HLS", "mp4"),
    WEBM("WEBM", "webm"),
    DASH("DASH", "mp4"),
    MOV("MOV", "mov"),
    MKV("MKV", "mkv"),
    AUDIO("AUDIO", "m4a"),
    UNKNOWN("VIDEO", "mp4"),
}

/**
 * One declared audio group of an HLS master (`#EXT-X-MEDIA:
 * TYPE=AUDIO`) — a language the picker can offer. [label] is the
 * rendition NAME when the master states one, else the LANGUAGE,
 * else the GROUP-ID. B8 (CP-AUDIO, P2-VS-4): the model used to
 * carry a single `audioUrl` (the default group), so a master
 * declaring several languages offered no choice at all.
 */
data class VsAudioOption(
    val groupId: String,
    val label: String,
    val url: String,
)

/**
 * [url] is the URL the resolver fetches: a variant playlist URL for HLS, a
 * manifest URL for DASH, or the file URL for a direct download. For HLS/DASH
 * the manifest is re-fetched at resolve time, so segment URLs are not stored
 * here — [VsResolver] resolves segments when the user picks the variant, and
 * core-engine fetches them.
 * [audioUrl] is the companion audio track (HLS `#EXT-X-MEDIA:TYPE=AUDIO` or a
 * DASH audio AdaptationSet) to mux with this variant; it is never a video.
 * It is the DEFAULT group (the variant's `AUDIO=` group, else the
 * `DEFAULT=YES` rendition, else the first declared group).
 * [audioOptions] is every audio group the master declares — the
 * picker offers the choice when there is more than one (B8, P2-VS-4);
 * picking one resolves that group's playlist through [audioUrl]
 * (the host swaps it in before resolve). Empty when the master
 * declares no audio group; the single-audio case keeps exactly the
 * old attachment (one option whose URL is [audioUrl]).
 */
data class VsStream(
    val url: String,
    val title: String,
    val qualityLabel: String = "HD",
    val resolution: String = "",
    val format: VsFormat = VsFormat.MP4,
    val fileSizeBytes: Long = -1L,
    val durationSec: Long = -1L,
    val mimeType: String = "video/mp4",
    val referer: String = "",
    val userAgent: String = "",
    val cookie: String = "",
    val extraHeaders: Map<String, String> = emptyMap(),
    val audioUrl: String? = null,
    val audioOptions: List<VsAudioOption> = emptyList(),
    val thumbnailUrl: String? = null,
    val isDrmProtected: Boolean = false,
    val bitrateBps: Long = -1L,
    val sourcePageUrl: String = "",
    /**
     * Compat batch (2026-12-11): true when this stream IS a
     * `blob:` URL the page created (`URL.createObjectURL`) and a
     * `<video>` element plays. A blob URL is only valid inside its
     * page — OkHttp can never fetch it — so the resolver returns
     * it DIRECT and the host downloads it through the existing
     * blob retain/release hand-off (Batch G1), which reads the
     * bytes out of the page. Never set for http(s) streams.
     */
    val isBlob: Boolean = false,
    /**
     * B18 (CP-VS-7, P2-VS-3): true when the playlist this stream
     * was probed from had no `#EXT-X-ENDLIST` — a live broadcast
     * whose snapshot is only the current window. Known at probe
     * time from the first variant's media playlist (masters) or
     * the playlist itself (single media); the resolver re-derives
     * it definitively at pick time ([VsResolvedDownload.isLive]).
     * False for VOD and for DIRECT/DASH streams.
     */
    val isLive: Boolean = false,
)

/**
 * One video on a page: a group of variants of the same content.
 *
 * Grouping key is the master/manifest URL for HLS/DASH, or the file URL for a
 * direct download. Variants are sorted by bitrate descending (best first).
 * The group exists only if at least one *video* variant exists — audio-only
 * manifests never produce a group.
 */
data class VsVideo(
    val groupKey: String,
    val title: String,
    val format: VsFormat,
    val variants: List<VsStream>,
    val sourcePageUrl: String = "",
) {
    /** Best variant (highest bitrate), or null when the group is empty. */
    val bestVariant: VsStream? get() = variants.maxByOrNull { it.bitrateBps }
}

/** A request the browser intercepted, handed to the sniffer for classification. */
data class VsRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val pageUrl: String = "",
    val pageTitle: String = "",
    val userAgent: String = "",
    /**
     * Step 3: true when the request came from a subdocument
     * (iframe) — the host derives it from `Sec-Fetch-Dest`
     * (`iframe` / `frame` / `nested-document`). A subdocument
     * Referer is the requesting document's own URL, so it
     * outranks the page-URL fallback (see [VsRegistry] rank).
     */
    val isSubdocument: Boolean = false,
    /**
     * B3 (CP-VS-1, P1-VS-11): the request method (GET, POST, …) —
     * the intercept layer carries it ([VsInterceptRecord.method],
     * `WebResourceRequest.method`). A manifest only fetchable by
     * POST must never be probed with GET: the probe lists it only
     * from a body the page already captured. Defaults to "GET"
     * (callers that predate the field, and the DOM path when no
     * intercept record exists, are GET).
     */
    val method: String = "GET",
) {
    /** True when this request is a GET (a blank method is treated as GET). */
    val isGet: Boolean get() = method.isBlank() || method.equals("GET", ignoreCase = true)
}

/**
 * How the resolved download is transferred by core-engine.
 * Mirrors core-engine's `TransferKind` (RANGE / STREAM / PLAYLIST) without
 * depending on it — this module stays standalone.
 */
enum class VsTransferKind {
    /** One direct file URL (core-engine Range / Stream path). */
    DIRECT,

    /** A playlist: the engine fetches [VsResolvedDownload.segments]. */
    PLAYLIST,
}

/**
 * One playlist segment as resolved for core-engine.
 *
 * Field-for-field mirror of core-engine's `PlaylistSegmentInput`
 * (the ONLY playlist type the engine knows) — the integration maps this
 * list 1:1 onto it, so no parser type ever crosses the module boundary.
 * The engine fetches each segment through its own transport/proxy/limiter
 * path, joins them, and remuxes (`RemuxStep`); this module never fetches
 * a segment itself.
 */
data class VsSegment(
    /** The segment URL (absolute; resolved against the manifest base). */
    val url: String,
    /** Byte range inside the segment file (HLS `#EXT-X-BYTERANGE` / DASH
     *  `SegmentURL` range); null = the whole URL is the segment. */
    val byteRange: LongRange? = null,
    /** URL of this segment's AES-128 key (HLS `#EXT-X-KEY` URI); null = clear. */
    val keyUri: String? = null,
    /** AES-128 IV as 32 lowercase hex chars (explicit `IV=` or the
     * media-sequence-derived IV); null exactly when [keyUri] is null —
     * the engine rejects a key URI without its IV. */
    val keyIvHex: String? = null,
    /** URL of this segment's init segment (HLS `#EXT-X-MAP` / DASH
     * `Initialization`); null = none. Fetched once per distinct value. */
    val initSegmentRef: String? = null,
    /** Byte range of the init segment inside its file (HLS `#EXT-X-MAP`
     * `BYTERANGE="n@o"`); null = the whole URL is the init segment. */
    val initSegmentByteRange: LongRange? = null,
    /** Declared segment duration in ms (`#EXTINF`); null = unknown.
     *  Display only — never used for correctness. */
    val durationMs: Long? = null,
)

/**
 * A resolved download request: what the VS Engine hands to NeoDM's
 * existing core-engine when the user picks a variant.
 *
 * The integration maps this onto `EnqueueRequest` (see
 * `:feature-extractor` `MediaFlow.buildPlaylistRequest` for the
 * established pattern): [transferKind] PLAYLIST + [segments] for HLS /
 * DASH, DIRECT for a single file. [audioSegments] is the companion
 * audio track (HLS `#EXT-X-MEDIA` / DASH audio representation) — kept
 * separate from [segments] because the engine joins video and audio by
 * its remux step, never by concatenation. Headers/cookies travel on
 * [VsStream] (referer, userAgent, cookie, extraHeaders) and are passed
 * through unchanged.
 */
data class VsResolvedDownload(
    /** The picked variant this request was resolved from. */
    val stream: VsStream,
    /** Suggested file name (page/video title); the engine sanitises it. */
    val fileName: String,
    val transferKind: VsTransferKind,
    /** Video segments (PLAYLIST only; empty for DIRECT). */
    val segments: List<VsSegment> = emptyList(),
    /** Companion audio-track segments (PLAYLIST only; empty when none). */
    val audioSegments: List<VsSegment> = emptyList(),
    /**
     * B8 (CP-AUDIO, P1-VS-9): true when the picked variant DECLARED
     * a companion audio track but its playlist could not be fetched
     * or parsed — the resolve still succeeds with the video segments
     * (a watchable file), but the editor shows the warning and the
     * log line (B1) names it. False when the variant has no audio
     * track at all (video-only is a clean resolve, never a warning)
     * and when the audio track resolved fine. Never set for DIRECT.
     */
    val audioFetchFailed: Boolean = false,
    /** Estimated total bytes (variant bandwidth × duration) for the
     * engine's space preflight only — never a shown total. */
    val estimatedTotalBytes: Long? = null,
    /** Total duration in seconds, when the manifest states one. */
    val durationSec: Long = -1L,
    /**
     * B18 (CP-VS-7, P2-VS-3): true when the resolved media
     * playlist had no `#EXT-X-ENDLIST` — a live broadcast, so the
     * segments are only the current window and the download
     * captures up to now. The picker/editor say so ("Live —
     * captures up to now") instead of presenting a partial file
     * as complete. False for VOD and for DIRECT resolves.
     */
    val isLive: Boolean = false,
)
