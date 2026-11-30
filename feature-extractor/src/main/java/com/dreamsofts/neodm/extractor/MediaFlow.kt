package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.PlaylistSegmentInput

/**
 * Media-flow helper (Phase 5.1/5.3, FR-504, G-3, T098/T117): the
 * pure conversion from "the user picked a manifest" to the engine
 * request. The UI host (MainActivity media-flow entry, T117) calls
 * this after the quality picker returns — the UI never builds an
 * [EnqueueRequest] by hand and never touches a parser.
 *
 * The [segments] are the parser's output (Chunk 1 `HlsParser` /
 * `DashParser`); the engine reads `playlist_segments` rows only and
 * never re-parses the manifest (G-2). The manifest URL is the
 * request URL; the file name comes from the extraction title when
 * the caller does not override it — the engine sanitises it at
 * enqueue (the same 255-byte sanitiser as the probe path).
 */
object MediaFlow {

    /**
     * Builds the PLAYLIST enqueue request for a picked manifest.
     * `sourceType` is always EXTRACTOR: the download came from an
     * extraction, never a direct paste or a browser capture.
     * [estimatedTotalBytes] is the picker's estimate (variant
     * bandwidth × total duration) for the preflight only — never a
     * shown total. [liveRecording] is the picker's live decision
     * (record-until-stop), made before the download starts.
     */
    fun buildPlaylistRequest(
        result: ExtractResult.Success,
        manifest: Manifest,
        segments: List<PlaylistSegmentInput>,
        fileNameOverride: String? = null,
        referrer: String? = null,
        userAgent: String? = null,
        estimatedTotalBytes: Long? = null,
        liveRecording: Boolean = false,
    ): EnqueueRequest = EnqueueRequest(
        url = manifest.url,
        fileNameOverride = fileNameOverride ?: result.title,
        transferKind = TransferKind.PLAYLIST,
        segments = segments,
        sourceType = SourceType.EXTRACTOR,
        referrer = referrer,
        userAgent = userAgent,
        estimatedTotalBytes = estimatedTotalBytes,
        liveRecording = liveRecording,
    )
}
