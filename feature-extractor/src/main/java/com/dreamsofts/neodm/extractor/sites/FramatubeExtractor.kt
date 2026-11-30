package com.dreamsofts.neodm.extractor.sites

import com.dreamsofts.neodm.extractor.ExtractMetadata
import com.dreamsofts.neodm.extractor.ExtractResult
import com.dreamsofts.neodm.extractor.Manifest
import com.dreamsofts.neodm.extractor.ManifestFetcher
import com.dreamsofts.neodm.extractor.ManifestKind
import com.dreamsofts.neodm.extractor.Stream
import com.dreamsofts.neodm.extractor.StreamKind
import kotlinx.serialization.json.JsonObject

/**
 * Framatube extractor (Phase 5.6, T138, FR-540): public PeerTube
 * video from `framatube.org` (Framasoft), via the public PeerTube
 * API v1 — no HTML scraping, no login (see
 * `logs/site-gate-framatube.md`).
 *
 * A watch page resolves to the video's progressive files plus its
 * HLS streaming playlist, exactly as the API exposes them (files
 * only exist where the uploader enabled download). `open` so the
 * maintenance drill (5.7) can demonstrate a one-extractor fix as a
 * subclass override.
 */
open class FramatubeExtractor(fetcher: ManifestFetcher) : JsonApiSiteExtractor(fetcher) {

    override val host: String = "framatube.org"

    override fun matches(url: String): Boolean {
        val uri = uriOf(url) ?: return false
        if (!hostMatches(uri, host)) return false
        val segments = pathSegments(uri)
        return (segments.size >= 2 && segments[0] == "w" && segments[1].isNotBlank()) ||
            (segments.size >= 3 && segments[0] == "videos" && segments[1] == "watch" &&
                segments[2].isNotBlank())
    }

    override fun apiUrl(url: String): String =
        "https://framatube.org/api/v1/videos/${uuid(url)}"

    /**
     * `open` so the maintenance drill (5.7) can demonstrate a
     * one-extractor fix as a subclass override; production code never
     * overrides it outside this file.
     */
    open override fun parseResponse(pageUrl: String, jsonText: String): ExtractResult {
        val root = parseObject(jsonText)
            ?: return ExtractResult.Error("invalid framatube.org response")
        val streams = root.arrayOrNull("files").orEmpty()
            .mapNotNull { element ->
                val file = element as? JsonObject ?: return@mapNotNull null
                val fileUrl = file.stringOrNull("fileUrl")
                    ?: file.stringOrNull("fileDownloadUrl")
                    ?: return@mapNotNull null
                Stream(
                    url = fileUrl,
                    kind = StreamKind.PROGRESSIVE,
                    qualityLabel = file.objectOrNull("resolution")?.stringOrNull("label"),
                )
            }
        val manifests = root.arrayOrNull("streamingPlaylists").orEmpty()
            .mapNotNull { element ->
                val playlist = element as? JsonObject ?: return@mapNotNull null
                if (playlist.stringOrNull("type") != "hls") return@mapNotNull null
                val playlistUrl = playlist.stringOrNull("playlistUrl")
                    ?: return@mapNotNull null
                Manifest(playlistUrl, ManifestKind.HLS)
            }
        if (streams.isEmpty() && manifests.isEmpty()) {
            return ExtractResult.Error("no downloadable files in this PeerTube video")
        }
        return ExtractResult.Success(
            title = root.stringOrNull("name"),
            streams = streams,
            manifests = manifests,
            metadata = ExtractMetadata(),
        )
    }

    private fun uuid(url: String): String {
        val uri = uriOf(url) ?: return ""
        val segments = pathSegments(uri)
        return when {
            segments.size >= 2 && segments[0] == "w" -> segments[1]
            segments.size >= 3 && segments[0] == "videos" -> segments[2]
            else -> ""
        }
    }
}
