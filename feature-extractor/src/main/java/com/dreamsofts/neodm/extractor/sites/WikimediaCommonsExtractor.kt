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
 * Wikimedia Commons extractor (Phase 5.6, T138, FR-540): freely
 * licensed media from `commons.wikimedia.org`, via the public,
 * documented MediaWiki API — no HTML scraping, no login (see
 * `logs/site-gate-wikimedia-commons.md`).
 *
 * A `File:` page resolves to the file the API exposes (`imageinfo`
 * URL + mime). A missing file is a typed error. Requests carry the
 * app's User-Agent through the fetch seam, as the API etiquette
 * asks — no browser impersonation.
 */
class WikimediaCommonsExtractor(fetcher: ManifestFetcher) : JsonApiSiteExtractor(fetcher) {

    override val host: String = "commons.wikimedia.org"

    override fun matches(url: String): Boolean {
        val uri = uriOf(url) ?: return false
        if (!hostMatches(uri, host)) return false
        val segments = pathSegments(uri)
        return segments.size >= 2 &&
            segments[0] == "wiki" &&
            segments[1].startsWith("File:")
    }

    override fun apiUrl(url: String): String {
        val encoded = URLEncoder.encode("File:${fileName(url)}", Charsets.UTF_8)
        return "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
            "&prop=imageinfo&iiprop=url%7Csize%7Cmime&titles=$encoded"
    }

    override fun parseResponse(pageUrl: String, jsonText: String): ExtractResult {
        val root = parseObject(jsonText)
            ?: return ExtractResult.Error("invalid Wikimedia Commons response")
        val pages = root.objectOrNull("query")?.objectOrNull("pages")
            ?: return ExtractResult.Error("no file in Wikimedia Commons response")
        val page = pages.values
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.arrayOrNull("imageinfo") != null }
            ?: return ExtractResult.Error("file not found on Wikimedia Commons")
        val info = page.arrayOrNull("imageinfo")
            ?.firstOrNull() as? JsonObject
            ?: return ExtractResult.Error("no file info in Wikimedia Commons response")
        val fileUrl = info.stringOrNull("url")
            ?: return ExtractResult.Error("no file URL in Wikimedia Commons response")
        return ExtractResult.Success(
            title = page.stringOrNull("title")?.removePrefix("File:"),
            streams = listOf(
                Stream(
                    url = fileUrl,
                    kind = StreamKind.PROGRESSIVE,
                    mimeType = info.stringOrNull("mime"),
                ),
            ),
            manifests = emptyList(),
            metadata = ExtractMetadata(),
        )
    }

    private fun fileName(url: String): String {
        val uri = uriOf(url) ?: return ""
        val segments = pathSegments(uri)
        if (segments.size < 2) return ""
        return URLDecoder.decode(segments[1].removePrefix("File:"), Charsets.UTF_8)
    }
}
