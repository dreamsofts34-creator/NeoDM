package com.dreamsofts.neodm.neo

import android.webkit.JavascriptInterface
import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import com.neodm.ui.model.DownloadEditorTarget
import com.dreamsofts.neodm.vsengine.VsResolvedDownload
import com.dreamsofts.neodm.vsengine.VsSegment
import com.dreamsofts.neodm.vsengine.VsTransferKind
import com.dreamsofts.neodm.vsengine.VsVideo

/**
 * Lane F (VS Engine wiring, 2026-12-09): the app-side pieces that join
 * the standalone `:vs-engine` module to the browser and the download
 * flow. VS Engine stays detection + resolution only — this file adds
 * no downloading or remuxing; it only carries a picked variant into
 * the existing editor → core-engine flow.
 */

/**
 * The JS-to-native bridge for VS Engine DOM reports. The injection
 * script (`VS_SNIFFER_INJECTION_JS`) calls
 * `window.VsSniffer.onMediaFound(url, title, poster, formatHint)`; this
 * forwards each report to the host, which feeds the tab's registry.
 * One method, no return value — the bridge never blocks the page.
 * Added to the tab's WebView in `FulgurisBrowserHost.onTabWebViewCreated`.
 *
 * Lane G1: a second method, `onPageFetchResult`, answers the in-page
 * playlist fetch (`VsPageFetchTransport`) — the fallback that runs
 * when the direct OkHttp fetch fails. It defaults to a no-op so other
 * construction sites keep compiling.
 */
class VsDomBridge(
    private val onMediaFound: (url: String, title: String?, poster: String?, formatHint: String) -> Unit,
    private val onPageFetchResult: (requestId: String, ok: Boolean, body: String?) -> Unit = { _, _, _ -> },
) {
    @JavascriptInterface
    fun onMediaFound(url: String, title: String?, poster: String?, formatHint: String) {
        runCatching { onMediaFound(url, title, poster, formatHint) }
    }

    /** Lane G1: the in-page playlist fetch answers here (see `VsPageFetchTransport`). */
    @JavascriptInterface
    fun onPageFetchResult(requestId: String, ok: Boolean, body: String?) {
        runCatching { onPageFetchResult(requestId, ok, body) }
    }
}

/**
 * Pure resolve → download mapping (Lane F): turns a
 * [VsResolvedDownload] into what the existing download flow needs.
 * No engine, no I/O — unit-tested in `VsDownloadMappingTest`.
 */
object VsDownloadMapping {

    /**
     * The picker shows only downloadable variants: DRM-protected
     * streams are hidden (the resolver refuses DRM, so a tappable
     * DRM row would be a dead end). A video whose variants are all
     * DRM disappears entirely.
     */
    fun visibleVideos(videos: List<VsVideo>): List<VsVideo> = videos.mapNotNull { video ->
        val visible = video.variants.filter { !it.isDrmProtected }
        if (visible.isEmpty()) null else video.copy(variants = visible)
    }

    /**
     * The engine's playlist segment list for a resolved PLAYLIST:
     * video legs first, then the companion audio legs — the same
     * order `GenericManifestExtractor` uses ("Video first, then the
     * best audio: the remux step groups by init segment, never by
     * order"). Each segment maps 1:1 (`VsSegment` mirrors
     * `PlaylistSegmentInput` field for field).
     */
    fun toPlaylistSegments(resolved: VsResolvedDownload): List<PlaylistSegmentInput> =
        (resolved.segments + resolved.audioSegments).map { it.toPlaylistSegmentInput() }

    private fun VsSegment.toPlaylistSegmentInput(): PlaylistSegmentInput =
        PlaylistSegmentInput(
            url = url,
            byteRange = byteRange,
            keyUri = keyUri,
            keyIvHex = keyIvHex,
            initSegmentRef = initSegmentRef,
            initSegmentByteRange = initSegmentByteRange,
            durationMs = durationMs,
        )

    /**
     * The download-editor target for a resolved PLAYLIST (see
     * `MediaFlow.buildPlaylistRequest` for the established pattern):
     * the manifest URL is the request URL (the manifest is not the
     * file), the file name comes from the resolver, the segments ride
     * along, and the browser session (referrer / user-agent / cookie /
     * page headers) travels with them. `sizeBytes` stays null — the
     * estimated total is preflight-only and is never shown as a file
     * size (`estimatedTotalBytes`). The mime is the merged output's:
     * a playlist reaching the editor is always a video (audio-only
     * playlists never become videos), so a non-video manifest mime
     * falls back to `video/mp4` for the folder suggestion.
     */
    fun toPlaylistEditorTarget(resolved: VsResolvedDownload): DownloadEditorTarget {
        require(resolved.transferKind == VsTransferKind.PLAYLIST) {
            "toPlaylistEditorTarget needs a PLAYLIST resolve"
        }
        val segments = toPlaylistSegments(resolved)
        require(segments.isNotEmpty()) {
            "A PLAYLIST resolve with no segments cannot be enqueued"
        }
        val stream = resolved.stream
        return DownloadEditorTarget(
            url = stream.url,
            fileName = resolved.fileName,
            mimeType = stream.mimeType.takeIf {
                it.startsWith("video/") || it.startsWith("audio/")
            } ?: "video/mp4",
            sizeBytes = null,
            playlistSegments = segments,
            estimatedTotalBytes = resolved.estimatedTotalBytes,
            referer = stream.referer.takeIf { it.isNotBlank() },
            userAgent = stream.userAgent.takeIf { it.isNotBlank() },
            cookies = stream.cookie.takeIf { it.isNotBlank() },
            additionalHeaders = stream.extraHeaders,
        )
    }

    // DIRECT resolves go through the existing editor entry points
    // (`openDownloadEditorForLink` / `openDownloadEditorForAv`) —
    // the bridge path keeps the SW prepare for worker-served files —
    // so there is no direct-target builder here by design.
}
