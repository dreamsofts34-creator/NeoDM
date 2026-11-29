package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5.5 re-resolution unit tests (spec 010 T130, FR-534–FR-538,
 * contracts §4.1–§4.2): the extractor `LinkRefresher` — a PLAYLIST row
 * re-resolves to the fresh segment list; a non-playlist row returns
 * null; a failed manifest fetch returns null; a suffix-less manifest
 * URL is sniffed; the suspension is cancellable; the extractor is
 * called exactly once per refresh (no internal retry — the engine
 * enforces at-most-once-per-expiry, the implementor must not loop).
 *
 * The engine-side match rule (validators match → resume from the
 * stopped segment; mismatch → restart affected segments with reason)
 * lives in `applyRefreshedLink` and is proven by
 * `PlaylistRefreshTest` in `:core-engine` tests — it needs the engine
 * + the segment table, which this module cannot construct. This file
 * covers the refresher; that file covers the rule.
 *
 * Written now; executed once in the Phase 5 verification gate
 * (compile-check only in this chunk).
 */
class ExtractorLinkRefreshTest {

    private fun playlistRow(url: String) = DownloadEntity(
        url = url,
        fileName = "playlist.ts",
        partPath = "",
        createdAt = 0L,
        updatedAt = 0L,
        transferKind = TransferKind.PLAYLIST,
        sourceType = SourceType.EXTRACTOR,
    )

    private fun rangeRow(url: String) = DownloadEntity(
        url = url,
        fileName = "file.bin",
        partPath = "",
        createdAt = 0L,
        updatedAt = 0L,
        transferKind = TransferKind.RANGE,
        sourceType = SourceType.EXTRACTOR,
    )

    private val freshSegments = listOf(
        PlaylistSegmentInput(url = "https://example.com/seg0.ts?sig=fresh"),
        PlaylistSegmentInput(url = "https://example.com/seg1.ts?sig=fresh"),
    )

    /** A fake extractor that resolves one manifest to [segments]. */
    private class FakeResolvingExtractor(
        private val segments: List<PlaylistSegmentInput>,
        private val fail: Boolean = false,
    ) : Extractor {
        var extractCalls = 0
        var extractSegmentsCalls = 0

        override fun supports(url: String): Boolean = true

        override suspend fun extract(url: String, context: ExtractContext): ExtractResult {
            extractCalls++
            return ExtractResult.Success(
                title = null,
                streams = emptyList(),
                manifests = listOf(Manifest(url, ManifestKind.HLS)),
                metadata = ExtractMetadata(),
            )
        }

        override suspend fun extractSegments(
            manifest: Manifest,
            context: ExtractContext,
            representationId: String?,
        ): ParseResult<ParsedManifest> {
            extractSegmentsCalls++
            if (fail) return ParseResult.Err("fetch failed")
            return ParseResult.Ok(
                ParsedManifest(
                    segments = segments,
                    isLive = false,
                    totalDurationMs = null,
                ),
            )
        }
    }

    @Test
    fun `playlist row re-resolves to the fresh segment list`() = runBlocking {
        val extractor = FakeResolvingExtractor(freshSegments)
        val refresher = ExtractorLinkRefresh(extractor)
        val refreshed = refresher.refresh(playlistRow("https://example.com/master.m3u8"))
        assertTrue("a fresh link is expected", refreshed != null)
        assertEquals("https://example.com/master.m3u8", refreshed!!.url)
        assertEquals(freshSegments, refreshed.segments)
        // The file validators are "not observed" for a playlist —
        // the segment paths are the validators (engine-side rule).
        assertNull(refreshed.fileName)
        assertNull(refreshed.totalBytes)
        assertNull(refreshed.etag)
        assertEquals("one fetch per refresh, never a retry loop", 1, extractor.extractSegmentsCalls)
    }

    @Test
    fun `non-playlist row returns null without calling the extractor`() = runBlocking {
        val extractor = FakeResolvingExtractor(freshSegments)
        val refresher = ExtractorLinkRefresh(extractor)
        assertNull(refresher.refresh(rangeRow("https://example.com/file.bin")))
        assertEquals(0, extractor.extractSegmentsCalls)
        assertEquals(0, extractor.extractCalls)
    }

    @Test
    fun `a failed manifest fetch returns null`() = runBlocking {
        val extractor = FakeResolvingExtractor(freshSegments, fail = true)
        val refresher = ExtractorLinkRefresh(extractor)
        assertNull(refresher.refresh(playlistRow("https://example.com/master.m3u8")))
    }

    @Test
    fun `a suffix-less manifest url is sniffed through extract`() = runBlocking {
        val extractor = FakeResolvingExtractor(freshSegments)
        val refresher = ExtractorLinkRefresh(extractor)
        val refreshed = refresher.refresh(playlistRow("https://example.com/watch/abc123"))
        assertTrue("a fresh link is expected", refreshed != null)
        assertEquals(freshSegments, refreshed!!.segments)
        assertEquals("the kind is sniffed via extract()", 1, extractor.extractCalls)
        assertEquals(1, extractor.extractSegmentsCalls)
    }

    @Test
    fun `a dash url resolves as dash`() = runBlocking {
        val extractor = FakeResolvingExtractor(freshSegments)
        val refresher = ExtractorLinkRefresh(extractor)
        val refreshed = refresher.refresh(playlistRow("https://example.com/manifest.mpd"))
        assertTrue("a fresh link is expected", refreshed != null)
        assertEquals(freshSegments, refreshed!!.segments)
        // The suffix names the kind — no sniff fetch is needed.
        assertEquals(0, extractor.extractCalls)
    }

    @Test
    fun `cancellation ends the refresh`() = runBlocking {
        val extractor = object : Extractor {
            override fun supports(url: String): Boolean = true
            override suspend fun extract(url: String, context: ExtractContext): ExtractResult =
                ExtractResult.NotSupported("unused")

            override suspend fun extractSegments(
                manifest: Manifest,
                context: ExtractContext,
                representationId: String?,
            ): ParseResult<ParsedManifest> {
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
        }
        val refresher = ExtractorLinkRefresh(extractor)
        val job = launch {
            refresher.refresh(playlistRow("https://example.com/master.m3u8"))
        }
        delay(100)
        job.cancel()
        job.join()
        assertTrue(
            "a cancelled refresh must end cancelled, never return null",
            job.isCancelled,
        )
    }
}
