package com.dreamsofts.neodm.neo

import android.webkit.JavascriptInterface
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.neodm.ui.model.DownloadEditorTarget
import com.dreamsofts.neodm.vsengine.VsCaptureSettings
import com.dreamsofts.neodm.vsengine.VsResolvedDownload
import com.dreamsofts.neodm.vsengine.VsSegment
import com.dreamsofts.neodm.vsengine.VsStream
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
 *
 * Step 4 (VS universal): a third method, `onMediaBody`, carries a
 * response body the page's fetch/XHR hooks read in-page
 * (`handleM3u8Url(..., body, ...)` — 1DM §3.1/§5.2). The host feeds
 * it to the tab's registry, which stores it for the resolver — a
 * playlist the page already fetched resolves with zero network
 * requests. Also defaults to a no-op.
 *
 * Compat batch (2026-12-11): a fourth method, `onBlobMediaFound`,
 * carries a `<video>` element playing a `blob:` URL. The host reads
 * the blob's metadata from the page's blob registry and feeds it to
 * the tab's registry (`onBlobMedia`) — the URL is never probed over
 * the network. Also defaults to a no-op.
 */
class VsDomBridge(
    private val onMediaFound: (url: String, title: String?, poster: String?, formatHint: String) -> Unit,
    private val onPageFetchResult: (requestId: String, ok: Boolean, body: String?, finalUrl: String?) -> Unit = { _, _, _, _ -> },
    private val onMediaBody: (url: String, body: String?, mime: String?) -> Unit = { _, _, _ -> },
    private val onBlobMediaFound: (blobUrl: String, title: String?, poster: String?) -> Unit = { _, _, _ -> },
) {
    @JavascriptInterface
    fun onMediaFound(url: String, title: String?, poster: String?, formatHint: String) {
        runCatching { onMediaFound(url, title, poster, formatHint) }
    }

    /** Lane G1: the in-page playlist fetch answers here (see `VsPageFetchTransport`). B11 (CP-VS-6, P1-4): the 4th argument is the FINAL URL after redirects (`r.url`); '' on the failure paths. */
    @JavascriptInterface
    fun onPageFetchResult(requestId: String, ok: Boolean, body: String?, finalUrl: String?) {
        runCatching { onPageFetchResult(requestId, ok, body, finalUrl) }
    }

    /** Step 4: a fetch/XHR response body read in-page (see `VsRegistry.onMediaBody`). */
    @JavascriptInterface
    fun onMediaBody(url: String, body: String?, mime: String?) {
        runCatching { onMediaBody(url, body, mime) }
    }

    /** Compat batch: a `<video>` element playing a `blob:` URL (see `VsRegistry.onBlobMedia`). */
    @JavascriptInterface
    fun onBlobMediaFound(blobUrl: String, title: String?, poster: String?) {
        runCatching { onBlobMediaFound(blobUrl, title, poster) }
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
     * The engine's playlist segment list for a resolved PLAYLIST —
     * the VIDEO legs only. The companion audio legs travel
     * separately ([toPlaylistAudioSegments]) and the engine joins
     * each leg into its own file and muxes the pair (B8, CP-AUDIO,
     * P0-ENG-3). Before this, video + audio were concatenated into
     * ONE flat list and the join wrote both into a single `.part` —
     * for fMP4 two `moov` boxes at the head of one file, audio
     * silently lost. The old comment claimed "the remux step groups
     * by init segment" — it never did (zero `init`/`group` matches
     * in `RemuxStep.kt`); the split is the grouping now. Each
     * segment maps 1:1 (`VsSegment` mirrors `PlaylistSegmentInput`
     * field for field).
     */
    fun toPlaylistSegments(resolved: VsResolvedDownload): List<PlaylistSegmentInput> =
        resolved.segments.map { it.toPlaylistSegmentInput() }

    /**
     * B8 (CP-AUDIO, P0-ENG-3): the companion audio legs for a
     * resolved PLAYLIST, kept separate from the video legs — the
     * engine inserts them at the audio index base
     * (`PlaylistSegmentCodec.AUDIO_INDEX_BASE`), joins them into
     * the `<part>.audio` leg, and muxes the pair. Empty when the
     * variant has no companion audio track (the video-only path is
     * untouched then).
     */
    fun toPlaylistAudioSegments(resolved: VsResolvedDownload): List<PlaylistSegmentInput> =
        resolved.audioSegments.map { it.toPlaylistSegmentInput() }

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
        val audioSegments = toPlaylistAudioSegments(resolved)
        val stream = resolved.stream
        return DownloadEditorTarget(
            url = stream.url,
            fileName = resolved.fileName,
            mimeType = stream.mimeType.takeIf {
                it.startsWith("video/") || it.startsWith("audio/")
            } ?: "video/mp4",
            sizeBytes = null,
            playlistSegments = segments,
            // B8 (CP-AUDIO, P0-ENG-3): the audio legs ride
            // separately — the engine joins them into the
            // `<part>.audio` leg and muxes the pair. Null when the
            // variant has no companion audio (video-only).
            playlistAudioSegments = audioSegments.ifEmpty { null },
            // B8 (CP-AUDIO, P1-VS-9): the variant declared an audio
            // track the resolver could not fetch — the editor warns
            // that the download will have video only.
            audioFetchFailed = resolved.audioFetchFailed,
            // B18 (CP-VS-7, P2-VS-3): the resolved playlist is live —
            // the editor says the download captures up to now.
            isLive = resolved.isLive,
            estimatedTotalBytes = resolved.estimatedTotalBytes,
            referer = stream.referer.takeIf { it.isNotBlank() },
            userAgent = stream.userAgent.takeIf { it.isNotBlank() },
            cookies = stream.cookie.takeIf { it.isNotBlank() },
            additionalHeaders = stream.extraHeaders,
        )
    }

    /**
     * B4 (CP-403, P1-VS-1): the download-editor target for a resolved
     * DIRECT file — the mirror of [toPlaylistEditorTarget]. Before
     * this, DIRECT resolves went through `openDownloadEditorForLink`,
     * which re-derived the referer from the CURRENT tab URL (never
     * the stream's ranked referer), headers from the raw cache (not
     * the `buildExtraHeaders` set the probe used), and `fileName =
     * null` (the VS title was lost — direct MP4s downloaded under a
     * CDN-hash name while HLS got the title). The target carries the
     * resolved session, and the editor confirm already honours it
     * (`referrer = target.referer ?: pageUrl`, cookies/headers the
     * same) — so the engine row gets the session the probe used. The
     * AV leg rides in the same target (`audioUrl`), so the
     * `openDownloadEditorForAv` branch (which carried no session at
     * all) is no longer used by the VS path. The long-press path
     * (`openDownloadEditorForLink` → the host's SW prepare) is
     * untouched — only the VS path uses this builder.
     */
    fun toDirectEditorTarget(resolved: VsResolvedDownload): DownloadEditorTarget {
        require(resolved.transferKind == VsTransferKind.DIRECT) {
            "toDirectEditorTarget needs a DIRECT resolve"
        }
        val stream = resolved.stream
        return DownloadEditorTarget(
            url = stream.url,
            fileName = resolved.fileName,
            mimeType = stream.mimeType,
            sizeBytes = stream.fileSizeBytes.takeIf { it > 0 },
            audioUrl = stream.audioUrl?.takeIf { it.isNotBlank() },
            referer = stream.referer.takeIf { it.isNotBlank() },
            userAgent = stream.userAgent.takeIf { it.isNotBlank() },
            cookies = stream.cookie.takeIf { it.isNotBlank() },
            additionalHeaders = stream.extraHeaders,
        )
    }

    /**
     * Compat batch (2026-12-11): the per-site record → the
     * sniffer's settings. Pure mapping: the comma-separated
     * additional lists are parsed here ([VsCaptureSettings]
     * parsing — trim / lowercase / drop blanks, `!` negation
     * preserved); the two `additionalResource*` lists have no
     * consumer (the resource list does not exist) and are not
     * carried over.
     */
    fun siteSettingsToVsCaptureSettings(settings: SiteSettings): VsCaptureSettings =
        VsCaptureSettings(
            captureEnabled = settings.captureResources,
            cacheIFrameUrls = settings.cacheIFrameUrls,
            additionalResourceSniffing = settings.additionalResourceSniffing,
            additionalContentTypes = VsCaptureSettings.parseAdditionalList(settings.additionalContentTypes),
            additionalFileExtensions = VsCaptureSettings.parseAdditionalList(settings.additionalFileExtensions),
        )

    /**
     * Compat batch: the editor request for a picked blob stream.
     * Null when the stream is not a blob — the caller keeps the
     * normal DIRECT path then. A blob stream goes through the
     * existing blob editor path (`openDownloadEditorForRequest`):
     * the editor retains the blob while open, and the confirm
     * reads the bytes out of the page (the engine can never
     * fetch a `blob:` URL). The file name always carries a video
     * extension — the blob's registry name may not — so the
     * editor never offers an extension-less file.
     */
    fun toBlobEditorRequest(stream: VsStream, fileName: String): BrowserDownloadRequest? {
        if (!stream.isBlob) return null
        val base = fileName.trim().ifBlank { "video" }
        val lower = base.lowercase()
        val hasVideoExt = BLOB_VIDEO_EXTENSIONS.any { lower.endsWith(".$it") }
        val name = if (hasVideoExt) base else "$base.${stream.format.defaultExt}"
        return BrowserDownloadRequest(
            url = stream.url,
            filename = name,
            mimeType = stream.mimeType,
            contentLength = stream.fileSizeBytes,
            userAgent = stream.userAgent.takeIf { it.isNotBlank() },
            referer = stream.referer.takeIf { it.isNotBlank() },
            // Blob URLs carry no cookies; asking the CookieManager
            // about one is meaningless (the listener does the same).
            cookies = null,
            isBlob = true,
        )
    }

    /** Video extensions a blob file name may already carry. */
    private val BLOB_VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "3gp", "flv", "avi", "ogv",
    )
}
