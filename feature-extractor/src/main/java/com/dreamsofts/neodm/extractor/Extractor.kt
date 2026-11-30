package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import com.dreamsofts.neodm.runtime.CredentialRef

/**
 * Extractor seam (Phase 5.1, FR-501, contracts §9.1): one interface for
 * all extraction. No feature code calls a parser directly — everything
 * goes through [Extractor] (enforced by `ExtractorArchitectureTest`).
 *
 * The extractor never downloads and never writes the database: it
 * returns URLs + metadata only; every download goes through the engine
 * (contracts §9.2). Parsers are pure Kotlin with no Android imports
 * (contracts §9.3); inputs are bounded (contracts §9.4).
 */
interface Extractor {
    /** True when this extractor handles [url]. */
    fun supports(url: String): Boolean

    /**
     * Extracts the downloadable streams / manifests / metadata for [url].
     * Returns a typed result — never throws for an unsupported or
     * malformed input (see [ExtractResult]).
     */
    suspend fun extract(url: String, context: ExtractContext): ExtractResult

    /**
     * Resolves one manifest into its downloadable segment list (Phase
     * 5.3, FR-511/512, T117). [manifest] is a manifest from a previous
     * [extract] result (its URL + kind). [representationId] selects one
     * representation: for DASH it is the representation id (null = the
     * highest-bandwidth video representation); for HLS it is ignored —
     * the manifest URL already names the media playlist (a master URL
     * is an error here: pick a variant first). Returns the segments in
     * order, the live flag, and the total duration when known. The
     * default implementation refuses — an extractor that only lists
     * streams (a site extractor) never needs to resolve a manifest.
     */
    suspend fun extractSegments(
        manifest: Manifest,
        context: ExtractContext,
        representationId: String? = null,
    ): ParseResult<ParsedManifest> =
        ParseResult.Err("this extractor does not resolve manifests")
}

/** The resolved form of one manifest: its segments in order. */
data class ParsedManifest(
    val segments: List<PlaylistSegmentInput>,
    val isLive: Boolean,
    val totalDurationMs: Long?,
)

/**
 * Caller-supplied context for an extraction (headers the page would
 * send). `credentialRef` is an opaque reference to the page's cookies
 * (G-6, T100) — never a cookie value; null = no cookies attached.
 * A site extractor that needs cookies resolves the reference through
 * the credential store at extract time, never from the request.
 */
data class ExtractContext(
    val userAgent: String? = null,
    val referrer: String? = null,
    val credentialRef: CredentialRef? = null,
)

/** The typed result of [Extractor.extract]. */
sealed interface ExtractResult {
    /** Extraction succeeded: the streams / manifests / metadata found. */
    data class Success(
        val title: String?,
        val streams: List<Stream>,
        val manifests: List<Manifest>,
        val metadata: ExtractMetadata,
        val subtitles: List<Subtitle> = emptyList(),
    ) : ExtractResult

    /** The URL is not supported by this extractor (typed, not an exception). */
    data class NotSupported(val reason: String) : ExtractResult

    /**
     * The input was understood but cannot be extracted: DRM
     * ("DRM not supported" — no key fetch, no circumvention, contracts
     * §9.5) or a malformed manifest (contracts §9.6) or an input bound
     * exceeded (contracts §9.4). Never a crash.
     */
    data class Error(val reason: String) : ExtractResult
}

/** One downloadable media rendition from an [ExtractResult]. */
data class Stream(
    val url: String,
    val kind: StreamKind,
    val qualityLabel: String? = null,
    val bandwidthBps: Long? = null,
    val codecs: String? = null,
    val mimeType: String? = null,
    /**
     * Phase 5.3 (T117): the representation this stream selects inside
     * its manifest — a DASH representation id (the stream's URL is the
     * MPD URL, the id selects the representation). Null for HLS
     * variants (the variant URL is the selection) and for progressive
     * streams (the URL is the file).
     */
    val representationId: String? = null,
)

enum class StreamKind {
    PROGRESSIVE,
    VIDEO_ONLY,
    AUDIO_ONLY,
    /**
     * Phase 5.3 (T117): the stream is a media playlist, not a file —
     * an HLS variant from a master playlist. The picker resolves it
     * through [Extractor.extractSegments], never by downloading the URL
     * as a file.
     */
    MANIFEST,
}

/** One playlist manifest URL (HLS / DASH) from an [ExtractResult]. */
data class Manifest(
    val url: String,
    val kind: ManifestKind,
    /**
     * Phase 5.5 follow-up (SC-5.5): the manifest text already fetched
     * by [Extractor.extract] — [Extractor.extractSegments] reuses it
     * instead of fetching the URL a second time, so the segments carry
     * the generation the caller already saw (a signed playlist's
     * expiry stagger survives the pick; a second fetch would mint a
     * fresh generation and the stagger would be lost). Null = not
     * fetched yet — a manifest built by hand (a picked HLS variant,
     * or a refresh that only knows the URL) — extractSegments fetches.
     * The text is a snapshot from the extract call: a caller that
     * holds a manifest across a long dwell gets the segments as of
     * that fetch, and an expiry then routes through the refresh flow
     * (LinkExpired → re-resolve), never a silent stale download.
     */
    val text: String? = null,
)

enum class ManifestKind {
    HLS,
    DASH,
}

/** Metadata the extractor returns with a result (read by Phase 6.2). */
data class ExtractMetadata(
    val durationMs: Long? = null,
    val thumbnailUrl: String? = null,
    val description: String? = null,
)

/** One subtitle track natively offered with the media. */
data class Subtitle(
    val url: String,
    val language: String,
    val label: String? = null,
)
