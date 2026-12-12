package com.dreamsofts.neodm.vsengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * VsDashParser: SegmentTemplate / SegmentList / BaseURL / DRM / duration.
 * Tests go through [VsDashParser.parseManifest] (mpdUrl, manifestText) —
 * the entry the downloader uses. Quality labels live on [VsStream] (via
 * parseManifestText in the sniffer) and are pinned in the registry tests.
 */
class VsDashParserTest {

    private val base = "https://cdn.example.org/dash/manifest.mpd"

    @Test
    fun `SegmentTemplate Number yields sorted variants plus audio`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.SEGMENT_TEMPLATE_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(2, manifest.variants.size)
        assertEquals("v1080", manifest.variants[0].representationId)
        assertEquals(1080, manifest.variants[0].height)
        assertEquals(4_000_000L, manifest.variants[0].bandwidth)
        assertEquals("v720", manifest.variants[1].representationId)
        assertEquals(720, manifest.variants[1].height)
        // Number template, 150 s / 10 s segments → 15 segments each.
        assertEquals(15, manifest.variants[0].segmentUrls.size)
        assertEquals("https://cdn.example.org/dash/seg-v1080-1.m4s", manifest.variants[0].segmentUrls[0])
        assertEquals("https://cdn.example.org/dash/seg-v1080-15.m4s", manifest.variants[0].segmentUrls[14])
        assertEquals("https://cdn.example.org/dash/init-v1080.m4s", manifest.variants[0].initUrl)
        // Audio track attached, not a video variant.
        assertEquals("a128", manifest.audioRepresentationId)
        assertEquals(15, manifest.audioSegmentUrls.size)
        assertEquals("https://cdn.example.org/dash/init-a128.m4s", manifest.audioInitUrl)
        assertEquals(150L, manifest.durationSec)
        assertFalse(manifest.isDrmProtected)
    }

    @Test
    fun `SegmentTimeline with repeat expands correctly`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.SEGMENT_TIMELINE_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        assertEquals(3, manifest.variants[0].segmentUrls.size)
        assertEquals("https://cdn.example.org/dash/chunk-0.m4s", manifest.variants[0].segmentUrls[0])
        assertEquals("https://cdn.example.org/dash/chunk-10000.m4s", manifest.variants[0].segmentUrls[1])
        assertEquals("https://cdn.example.org/dash/chunk-20000.m4s", manifest.variants[0].segmentUrls[2])
        assertEquals("https://cdn.example.org/dash/init.m4s", manifest.variants[0].initUrl)
        assertEquals(30L, manifest.durationSec)
    }

    @Test
    fun `SegmentList yields explicit URLs and init`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.SEGMENT_LIST_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        assertEquals("v480", manifest.variants[0].representationId)
        assertEquals(480, manifest.variants[0].height)
        assertEquals(listOf(
            "https://cdn.example.org/dash/seg-v480-1.m4s",
            "https://cdn.example.org/dash/seg-v480-2.m4s",
        ), manifest.variants[0].segmentUrls)
        assertEquals("https://cdn.example.org/dash/init-v480.m4s", manifest.variants[0].initUrl)
        assertEquals(20L, manifest.durationSec)
    }

    @Test
    fun `BaseURL progressive file is a single-URL variant`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.BASE_URL_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        assertEquals("v1080", manifest.variants[0].representationId)
        assertEquals(1080, manifest.variants[0].height)
        // A progressive BaseURL file is exposed as one segment URL, no init.
        assertEquals(
            listOf("https://cdn.example.org/dash/movie-1080p.mp4"),
            manifest.variants[0].segmentUrls,
        )
        assertNull(manifest.variants[0].initUrl)
        assertEquals(60L, manifest.durationSec)
    }

    @Test
    fun `DRM manifest is flagged protected but still parsed`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.DRM_MPD)
        assertNotNull(manifest)
        manifest!!
        assertTrue(manifest.isDrmProtected)
        assertEquals(1, manifest.variants.size)
    }

    @Test
    fun `manifest exposes audio representation for the downloader to resolve`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.SEGMENT_TEMPLATE_MPD)
        assertNotNull(manifest)
        manifest!!
        // The audio representation lives in the same manifest; the
        // downloader resolves it by representation id, not by URL.
        assertEquals("a128", manifest.audioRepresentationId)
        assertEquals(15, manifest.audioSegmentUrls.size)
        assertTrue(manifest.audioSegmentUrls[0].endsWith("seg-a128-1.m4s"))
    }

    @Test
    fun `malformed XML returns null instead of throwing`() {
        assertNull(VsDashParser.parseManifest(base, "<MPD><unclosed"))
        assertNull(VsDashParser.parseManifest(base, ""))
        assertNull(VsDashParser.parseManifest(base, "not xml at all"))
    }

    @Test
    fun `live timeline r=-1 returns the MAX_SEGMENTS budget instead of zero segments`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.LIVE_TIMELINE_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        // The run is bounded at the 2000-segment cap: 2000 segments
        // at 2 s each, times 0, 2000, …, 3,998,000 ms.
        assertEquals(VsDashParser.MAX_SEGMENTS_PER_REPRESENTATION, manifest.variants[0].segmentUrls.size)
        assertEquals("https://cdn.example.org/dash/chunk-0.m4s", manifest.variants[0].segmentUrls[0])
        assertEquals("https://cdn.example.org/dash/chunk-3998000.m4s", manifest.variants[0].segmentUrls[1999])
        assertEquals("https://cdn.example.org/dash/init.m4s", manifest.variants[0].initUrl)
    }

    @Test
    fun `multi-period manifest keeps only the longest period variants`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.MULTI_PERIOD_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        assertEquals("v720main", manifest.variants[0].representationId)
        assertEquals(63, manifest.variants[0].segmentUrls.size)
        assertTrue(manifest.variants[0].segmentUrls.all { it.startsWith("https://main.example.org/") })
        assertEquals("https://main.example.org/main-seg-1.m4s", manifest.variants[0].segmentUrls[0])
        assertEquals("https://main.example.org/main-seg-63.m4s", manifest.variants[0].segmentUrls[62])
        assertEquals("https://main.example.org/init-main.m4s", manifest.variants[0].initUrl)
    }

    @Test
    fun `multi-period length falls back to timeline runs without Period durations`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.MULTI_PERIOD_TIMELINE_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        assertEquals("v720main", manifest.variants[0].representationId)
        assertEquals(60, manifest.variants[0].segmentUrls.size)
        assertTrue(manifest.variants[0].segmentUrls.all { it.startsWith("https://main.example.org/") })
        assertEquals("https://main.example.org/main-chunk-0.m4s", manifest.variants[0].segmentUrls[0])
        assertEquals("https://main.example.org/main-chunk-590000.m4s", manifest.variants[0].segmentUrls[59])
    }

    @Test
    fun `SegmentList on the AdaptationSet resolves`() {
        val manifest = VsDashParser.parseManifest(base, VsDashFixtures.SEGMENT_LIST_ON_SET_MPD)
        assertNotNull(manifest)
        manifest!!
        assertEquals(1, manifest.variants.size)
        assertEquals("v480", manifest.variants[0].representationId)
        assertEquals(listOf(
            "https://cdn.example.org/dash/seg-v480-1.m4s",
            "https://cdn.example.org/dash/seg-v480-2.m4s",
        ), manifest.variants[0].segmentUrls)
        assertEquals("https://cdn.example.org/dash/init-v480.m4s", manifest.variants[0].initUrl)
    }
}
