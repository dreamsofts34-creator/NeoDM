package com.dreamsofts.neodm.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DRM + bounds unit tests (Phase 5.2, FR-512–FR-513, contracts §9.4,
 * T105): DRM (Widevine / PlayReady / FairPlay) and DRM-based
 * SAMPLE-AES produce the clear `"DRM not supported"` error (no key
 * fetch, no circumvention); the input bounds (manifest 1 MiB,
 * segments 10,000) produce a typed error, never an OOM.
 */
class ParserLimitsTest {

    @Test
    fun `HLS SAMPLE-AES is DRM not supported`() {
        val result = HlsParser.parse(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("manifests/hls-drm.m3u8"))
                .bufferedReader().readText(),
            "https://cdn.example.com/hls/drm.m3u8",
        )
        assertTrue(result is ParseResult.Err)
        assertEquals("DRM not supported", (result as ParseResult.Err).reason)
    }

    @Test
    fun `HLS AES-128 with a FairPlay KEYFORMAT is DRM not supported`() {
        val text = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-KEY:METHOD=AES-128,URI="https://keys.example.com/k.bin",KEYFORMAT="com.apple.streamingkeydelivery"
            #EXTINF:6.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val result = HlsParser.parse(text, "https://cdn.example.com/hls/fps.m3u8")
        assertTrue(result is ParseResult.Err)
        assertEquals("DRM not supported", (result as ParseResult.Err).reason)
    }

    @Test
    fun `DASH Widevine ContentProtection is DRM not supported`() {
        val result = DashParser.parse(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("manifests/dash-drm.mpd"))
                .bufferedReader().readText(),
            "https://cdn.example.com/dash/drm.mpd",
        )
        assertTrue(result is ParseResult.Err)
        assertEquals("DRM not supported", (result as ParseResult.Err).reason)
    }

    @Test
    fun `DASH PlayReady ContentProtection is DRM not supported`() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT12S">
              <Period id="0" duration="PT12S">
                <AdaptationSet id="1" mimeType="video/mp4" contentType="video">
                  <ContentProtection schemeIdUri="urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95"/>
                  <SegmentTemplate timescale="1000" duration="6000" initialization="init.m4v" media="seg-${'$'}Number${'$'}.m4v" startNumber="0"/>
                  <Representation id="v" bandwidth="1000000" codecs="avc1.64001f" width="640" height="360"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val result = DashParser.parse(mpd, "https://cdn.example.com/dash/pr.mpd")
        assertTrue(result is ParseResult.Err)
        assertEquals("DRM not supported", (result as ParseResult.Err).reason)
    }

    @Test
    fun `manifest over 1 MiB is a typed error, never OOM`() {
        val oversized = "x".repeat(HlsParser.MAX_MANIFEST_CHARS + 1)
        val hls = HlsParser.parse(oversized, "https://cdn.example.com/hls/big.m3u8")
        assertTrue(hls is ParseResult.Err)
        assertTrue((hls as ParseResult.Err).reason.startsWith("Manifest too large"))
        val dash = DashParser.parse(oversized, "https://cdn.example.com/dash/big.mpd")
        assertTrue(dash is ParseResult.Err)
        assertTrue((dash as ParseResult.Err).reason.startsWith("Manifest too large"))
    }

    @Test
    fun `more than 10000 segments is a typed error, never OOM`() {
        val builder = StringBuilder()
        builder.append("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n")
        repeat(HlsParser.MAX_SEGMENTS + 1) { i ->
            builder.append("#EXTINF:6.0,\nseg$i.ts\n")
        }
        builder.append("#EXT-X-ENDLIST\n")
        val result = HlsParser.parse(builder.toString(), "https://cdn.example.com/hls/many.m3u8")
        assertTrue(result is ParseResult.Err)
        assertTrue((result as ParseResult.Err).reason.startsWith("Too many segments"))
    }

    @Test
    fun `live DASH is a typed error with a clear reason`() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="dynamic" minimumUpdatePeriod="PT2S">
              <Period id="0">
                <AdaptationSet id="1" mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1000" duration="6000" initialization="init.m4v" media="seg-${'$'}Number${'$'}.m4v" startNumber="0"/>
                  <Representation id="v" bandwidth="1000000" codecs="avc1.64001f" width="640" height="360"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val result = DashParser.parse(mpd, "https://cdn.example.com/dash/live.mpd")
        assertTrue(result is ParseResult.Err)
        assertTrue((result as ParseResult.Err).reason.contains("Live DASH"))
    }

    @Test
    fun `DASH SegmentList addressing is a typed error`() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT12S">
              <Period id="0" duration="PT12S">
                <AdaptationSet id="1" mimeType="video/mp4" contentType="video">
                  <SegmentList timescale="1000" duration="6000">
                    <Initialization sourceURL="init.m4v"/>
                    <SegmentURL media="seg-0.m4v"/>
                    <SegmentURL media="seg-1.m4v"/>
                  </SegmentList>
                  <Representation id="v" bandwidth="1000000" codecs="avc1.64001f" width="640" height="360"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val result = DashParser.parse(mpd, "https://cdn.example.com/dash/list.mpd")
        assertTrue(result is ParseResult.Err)
        assertTrue((result as ParseResult.Err).reason.contains("SegmentList"))
    }
}
