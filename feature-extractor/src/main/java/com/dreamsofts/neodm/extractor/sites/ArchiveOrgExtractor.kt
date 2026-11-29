package com.dreamsofts.neodm.extractor.sites

import com.dreamsofts.neodm.extractor.ExtractMetadata
import com.dreamsofts.neodm.extractor.ExtractResult
import com.dreamsofts.neodm.extractor.ManifestFetcher
import com.dreamsofts.neodm.extractor.Stream
import com.dreamsofts.neodm.extractor.StreamKind
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.serialization.json.JsonObject

/**
 * Internet Archive extractor (Phase 5.6, T138, FR-540): public-domain
 * / Creative-Commons video from `archive.org`, via the public,
 * documented metadata API — no HTML scraping, no login (see
 * `logs/site-gate-archive-org.md`).
 *
 * A details or download page resolves to the item's metadata record;
 * video files (known formats / extensions) become progressive
 * streams, originals first. A response over the fetch seam's 1 MiB
 * cap is a typed error, never a partial list.
 */
class ArchiveOrgExtractor(fetcher: ManifestFetcher) : JsonApiSiteExtractor(fetcher) {

    override val host: String = "archive.org"

    override fun matches(url: String): Boolean {
        val uri = uriOf(url) ?: return false
        if (!hostMatches(uri, host)) return false
        val segments = pathSegments(uri)
        return segments.size >= 2 &&
            (segments[0] == "details" || segments[0] == "download") &&
            segments[1].isNotBlank()
    }

    override fun apiUrl(url: String): String =
        "https://archive.org/metadata/${identifier(url)}"

    override fun parseResponse(pageUrl: String, jsonText: String): ExtractResult {
        val root = parseObject(jsonText)
            ?: return ExtractResult.Error("invalid archive.org response")
        val id = identifier(pageUrl)
        val title = root.objectOrNull("metadata")?.stringOrNull("title")
        val files = root.arrayOrNull("files")
            ?: return ExtractResult.Error("no files in archive.org response")
        val videos = files
            .mapNotNull { it as? JsonObject }
            .filter { isVideoFile(it) }
            // Originals first (the uploaded file), derivatives after
            // (transcodes) — stable order within each group.
            .sortedBy { if (it.stringOrNull("source") == "original") 0 else 1 }
        if (videos.isEmpty()) {
            return ExtractResult.Error("no video files in this archive.org item")
        }
        return ExtractResult.Success(
            title = title,
            streams = videos.map { file ->
                val name = file.stringOrNull("name") ?: ""
                Stream(
                    url = "https://archive.org/download/$id/${encodeSegment(name)}",
                    kind = StreamKind.PROGRESSIVE,
                    qualityLabel = file.stringListOrNull("format")?.firstOrNull(),
                    mimeType = mimeTypeFor(name),
                )
            },
            manifests = emptyList(),
            metadata = ExtractMetadata(),
        )
    }

    private fun identifier(url: String): String {
        val uri = uriOf(url) ?: return ""
        val segments = pathSegments(uri)
        if (segments.size < 2) return ""
        return URLDecoder.decode(segments[1], Charsets.UTF_8)
    }

    private fun isVideoFile(file: JsonObject): Boolean {
        val formats = file.stringListOrNull("format") ?: emptyList()
        if (formats.any { it in VIDEO_FORMATS }) return true
        val name = file.stringOrNull("name") ?: return false
        val extension = name.substringAfterLast('.', "").lowercase()
        return extension in VIDEO_EXTENSIONS
    }

    private fun mimeTypeFor(name: String): String? =
        when (name.substringAfterLast('.', "").lowercase()) {
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "ogv" -> "video/ogg"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            else -> null
        }

    private fun encodeSegment(segment: String): String =
        URLEncoder.encode(segment, Charsets.UTF_8).replace("+", "%20")

    private companion object {
        /** `format` values the metadata API uses for video files. */
        val VIDEO_FORMATS: Set<String> =
            setOf("h.264", "512Kb MPEG4", "Ogg Video", "WebM", "MPEG4")

        /** File extensions treated as video when the format is absent. */
        val VIDEO_EXTENSIONS: Set<String> =
            setOf("mp4", "webm", "ogv", "mov", "mkv")
    }
}
