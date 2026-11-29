package com.dreamsofts.neodm.extractor

/**
 * Deterministic fake extractor (Phase 5.1, FR-502, spec US-5.1): lets
 * the app media flow (sniffer → extractor → picker → engine) build and
 * test before any real parser exists. One progressive stream + one HLS
 * manifest URL for the known test URL; "not supported" for everything
 * else. Never downloads, never writes the database.
 */
class FakeExtractor : Extractor {

    override fun supports(url: String): Boolean = url == KNOWN_URL

    override suspend fun extract(url: String, context: ExtractContext): ExtractResult {
        if (!supports(url)) {
            return ExtractResult.NotSupported("URL is not supported by the fake extractor: $url")
        }
        return ExtractResult.Success(
            title = "Test video",
            streams = listOf(
                Stream(
                    url = "https://example.com/test-video-720p.mp4",
                    kind = StreamKind.PROGRESSIVE,
                    qualityLabel = "720p",
                    bandwidthBps = 2_500_000,
                    codecs = "avc1.64001f, mp4a.40.2",
                    mimeType = "video/mp4",
                ),
            ),
            manifests = listOf(
                Manifest(
                    url = "https://example.com/test-video.m3u8",
                    kind = ManifestKind.HLS,
                ),
            ),
            metadata = ExtractMetadata(
                durationMs = 60_000,
                thumbnailUrl = "https://example.com/test-video-thumb.jpg",
            ),
        )
    }

    companion object {
        /** The one URL the fake handles. */
        const val KNOWN_URL: String = "https://example.com/test-video"
    }
}
