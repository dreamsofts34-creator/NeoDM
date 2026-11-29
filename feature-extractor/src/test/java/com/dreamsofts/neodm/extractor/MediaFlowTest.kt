package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Media-flow test (Phase 5.1, FR-504, T098): the app media flow
 * end-to-end with the fake extractor, before any real parser exists.
 *
 * Flow under test: the URL the sniffer surfaces (here the fake's
 * [FakeExtractor.KNOWN_URL]) → [ExtractorRegistry] resolves the
 * extractor → [Extractor.extract] returns its shapes → the picked
 * manifest + the parsed segments become the PLAYLIST enqueue request
 * via [MediaFlow.buildPlaylistRequest].
 *
 * Two legs are NOT here yet and are covered where they land: the
 * segments below are hand-built stand-ins for a parsed manifest —
 * real parsing is proven by `HlsParserTest` / `DashParserTest`
 * (Chunk 1) and the engine side by `PlaylistHarnessTest` (Chunk 2);
 * the quality-picker UI leg is T117 (Chunk 2), which extends this
 * file with the picker's selection through [MediaFlow].
 */
class MediaFlowTest {

    @Test
    fun `fake extractor resolves for the sniffer URL and returns the documented shapes`() = runTest {
        val result = ExtractorRegistry.default()
            .extract(FakeExtractor.KNOWN_URL, ExtractContext())

        assertTrue(result is ExtractResult.Success)
        val success = result as ExtractResult.Success
        assertEquals("Test video", success.title)
        assertEquals(1, success.streams.size)
        assertEquals(StreamKind.PROGRESSIVE, success.streams[0].kind)
        assertEquals("https://example.com/test-video-720p.mp4", success.streams[0].url)
        assertEquals("720p", success.streams[0].qualityLabel)
        assertEquals(1, success.manifests.size)
        assertEquals(ManifestKind.HLS, success.manifests[0].kind)
        assertEquals("https://example.com/test-video.m3u8", success.manifests[0].url)
        assertEquals(60_000L, success.metadata.durationMs)
    }

    @Test
    fun `unknown URL is NotSupported, never an exception`() = runTest {
        val result = ExtractorRegistry.default()
            .extract("https://example.com/other-video", ExtractContext())
        assertTrue(result is ExtractResult.NotSupported)
    }

    @Test
    fun `media flow builds a PLAYLIST request from the picked manifest`() = runTest {
        val registry = ExtractorRegistry.default()
        val result = registry.extract(FakeExtractor.KNOWN_URL, ExtractContext())
            as ExtractResult.Success
        val manifest = result.manifests.single()

        // Stand-ins for the parser's output (real parsing: Chunk 1).
        val segments = listOf(
            PlaylistSegmentInput(
                url = "https://example.com/test-video/seg0.ts",
                durationMs = 6_000L,
            ),
            PlaylistSegmentInput(
                url = "https://example.com/test-video/seg1.ts",
                durationMs = 6_000L,
            ),
        )

        val request = MediaFlow.buildPlaylistRequest(
            result = result,
            manifest = manifest,
            segments = segments,
            referrer = "https://example.com/watch/test-video",
            userAgent = "NeoDM-test/1",
        )

        assertEquals(manifest.url, request.url)
        assertEquals("Test video", request.fileNameOverride)
        assertEquals(
            com.dreamsofts.neodm.data.TransferKind.PLAYLIST,
            request.transferKind,
        )
        assertEquals(segments, request.segments)
        assertEquals(
            com.dreamsofts.neodm.data.SourceType.EXTRACTOR,
            request.sourceType,
        )
        assertEquals("https://example.com/watch/test-video", request.referrer)
        assertEquals("NeoDM-test/1", request.userAgent)
    }

    @Test
    fun `credential reference flows through the extract context`() = runTest {
        val context = ExtractContext(
            userAgent = "NeoDM-test/1",
            referrer = "https://example.com/watch/test-video",
            credentialRef = com.dreamsofts.neodm.runtime.CredentialRef("test-cookies"),
        )
        // The context carries the reference (a reference, never a value);
        // the fake ignores it. The real cookie flow is proven by the
        // site extractors (Chunk 5, T138).
        assertEquals("test-cookies", context.credentialRef?.alias)
        val result = ExtractorRegistry.default()
            .extract(FakeExtractor.KNOWN_URL, context)
        assertTrue(result is ExtractResult.Success)
    }

    @Test
    fun `registry picks the first supporting extractor`() = runTest {
        var calls = 0
        val first = object : Extractor {
            override fun supports(url: String): Boolean = url == FakeExtractor.KNOWN_URL
            override suspend fun extract(url: String, context: ExtractContext): ExtractResult {
                calls++
                return ExtractResult.NotSupported("first wins")
            }
        }
        val registry = ExtractorRegistry()
        registry.register(first)
        registry.register(FakeExtractor())

        val result = registry.extract(FakeExtractor.KNOWN_URL, ExtractContext())
        assertEquals(1, calls)
        assertTrue(result is ExtractResult.NotSupported)
    }
}
