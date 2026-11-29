package com.dreamsofts.neodm.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DASH parser unit tests (Phase 5.2, FR-509–FR-510, T104):
 * SegmentTemplate (number-based), SegmentTimeline, CMAF/fMP4 init +
 * media segments, relative/redirecting URLs, malformed → typed
 * error. Fixtures are the recorded MPDs under
 * `src/test/resources/manifests/`.
 */
class DashParserTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("manifests/$name")) {
            "missing fixture $name"
        }.bufferedReader().readText()

    private val templateBase = "https://cdn.example.com/dash/manifest.mpd"
    private val timelineBase = "https://cdn.example.com/dash/timeline.mpd"

    @Test
    fun `SegmentTemplate expands number-based video and audio segments`() {
        val result = DashParser.parse(fixture("dash-template.mpd"), templateBase)
        assertTrue(result is ParseResult.Ok)
        val manifest = (result as ParseResult.Ok).value
        assertEquals(30_000L, manifest.durationMs)
        assertEquals(1, manifest.periods.size)
        val period = manifest.periods[0]
        assertEquals(2, period.adaptations.size)

        val video = period.adaptations[0]
        assertEquals("video", video.contentType)
        assertEquals(2, video.representations.size)
        val v720 = video.representations[0]
        assertEquals("v720", v720.id)
        assertEquals(2_800_000L, v720.bandwidthBps)
        assertEquals("avc1.64001f", v720.codecs)
        assertEquals(1280, v720.width)
        assertEquals(720, v720.height)
        assertEquals("https://cdn.example.com/dash/init-v720.m4v", v720.initUrl)
        assertEquals(5, v720.segments.size)
        assertEquals("https://cdn.example.com/dash/seg-v720-0.m4v", v720.segments[0].url)
        assertEquals("https://cdn.example.com/dash/seg-v720-4.m4v", v720.segments[4].url)
        assertEquals(6_000L, v720.segments[0].durationMs)

        val audio = period.adaptations[1]
        assertEquals("audio", audio.contentType)
        val a128 = audio.representations[0]
        assertEquals("a128", a128.id)
        assertEquals(128_000L, a128.bandwidthBps)
        assertEquals("https://cdn.example.com/dash/init-a128.m4a", a128.initUrl)
        assertEquals(5, a128.segments.size)
        assertEquals("https://cdn.example.com/dash/seg-a128-0.m4a", a128.segments[0].url)
    }

    @Test
    fun `SegmentTimeline expands explicit times for video and audio`() {
        val result = DashParser.parse(fixture("dash-timeline.mpd"), timelineBase)
        assertTrue(result is ParseResult.Ok)
        val manifest = (result as ParseResult.Ok).value
        assertEquals(24_000L, manifest.durationMs)
        val period = manifest.periods[0]
        val video = period.adaptations[0].representations[0]
        assertEquals(4, video.segments.size)
        assertEquals(
            listOf(
                "https://cdn.example.com/dash/seg-v720-0.m4v",
                "https://cdn.example.com/dash/seg-v720-6000.m4v",
                "https://cdn.example.com/dash/seg-v720-12000.m4v",
                "https://cdn.example.com/dash/seg-v720-18000.m4v",
            ),
            video.segments.map { it.url },
        )
        assertEquals("https://cdn.example.com/dash/init-v720.m4v", video.initUrl)
        // The audio timeline spans two S elements (r=1 each, the second
        // continuing from the cursor) — still four segments.
        val audio = period.adaptations[1].representations[0]
        assertEquals(4, audio.segments.size)
        assertEquals(
            listOf(
                "https://cdn.example.com/dash/seg-a128-0.m4a",
                "https://cdn.example.com/dash/seg-a128-6000.m4a",
                "https://cdn.example.com/dash/seg-a128-12000.m4a",
                "https://cdn.example.com/dash/seg-a128-18000.m4a",
            ),
            audio.segments.map { it.url },
        )
    }

    @Test
    fun `CMAF representations carry init plus media segments`() {
        val result = DashParser.parse(fixture("dash-timeline.mpd"), timelineBase)
        val manifest = (result as ParseResult.Ok).value
        // fMP4: every representation has an init segment distinct from
        // its media segments, and media segments are .m4v/.m4a.
        val video = manifest.periods[0].adaptations[0].representations[0]
        assertTrue(video.initUrl!!.endsWith("init-v720.m4v"))
        assertTrue(video.segments.all { it.url.endsWith(".m4v") })
        val audio = manifest.periods[0].adaptations[1].representations[0]
        assertTrue(audio.initUrl!!.endsWith("init-a128.m4a"))
        assertTrue(audio.segments.all { it.url.endsWith(".m4a") })
    }

    @Test
    fun `relative URLs resolve against the manifest URL`() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT12S">
              <Period id="0" duration="PT12S">
                <AdaptationSet id="1" mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1000" duration="6000" initialization="init.m4v" media="seg-${'$'}Number${'$'}.m4v" startNumber="1"/>
                  <Representation id="v" bandwidth="1000000" codecs="avc1.64001f" width="640" height="360"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val manifest = (DashParser.parse(mpd, "https://cdn.example.com/x/y/manifest.mpd")
            as ParseResult.Ok).value
        val rep = manifest.periods[0].adaptations[0].representations[0]
        assertEquals("https://cdn.example.com/x/y/init.m4v", rep.initUrl)
        assertEquals("https://cdn.example.com/x/y/seg-1.m4v", rep.segments[0].url)
        assertEquals("https://cdn.example.com/x/y/seg-2.m4v", rep.segments[1].url)
    }

    @Test
    fun `malformed MPD is a typed error, never a crash`() {
        val result = DashParser.parse(fixture("dash-malformed.mpd"), templateBase)
        assertTrue(result is ParseResult.Err)
        assertTrue((result as ParseResult.Err).reason.startsWith("Malformed manifest"))
    }

    @Test
    fun `representation converts to engine boundary inputs`() {
        val manifest = (DashParser.parse(fixture("dash-template.mpd"), templateBase)
            as ParseResult.Ok).value
        val v720 = manifest.periods[0].adaptations[0].representations[0]
        val inputs = v720.toPlaylistInputs()
        assertEquals(5, inputs.size)
        assertEquals("https://cdn.example.com/dash/seg-v720-0.m4v", inputs[0].url)
        assertEquals("https://cdn.example.com/dash/init-v720.m4v", inputs[0].initSegmentRef)
        assertEquals(6_000L, inputs[0].durationMs)
        assertEquals(null, inputs[0].byteRange)
    }

    @Test
    fun `template substitution pads numbers and escapes dollars`() {
        assertEquals(
            "seg-v720-00003.m4v",
            DashParser.substitute("seg-\$RepresentationID\$-\$Number%05d\$.m4v", "v720", 3L, null),
        )
        assertEquals(
            "seg-42.m4v",
            DashParser.substitute("seg-\$Time\$.m4v", null, null, 42L),
        )
        assertEquals(
            "price-\$.m4v",
            DashParser.substitute("price-\$\$.m4v", null, null, null),
        )
    }

    @Test
    fun `ISO 8601 durations parse to milliseconds`() {
        assertEquals(30_000L, DashParser.parseIsoDurationMs("PT30S"))
        assertEquals(1_500L, DashParser.parseIsoDurationMs("PT1.5S"))
        assertEquals(3_723_000L, DashParser.parseIsoDurationMs("PT1H2M3S"))
        assertEquals(null, DashParser.parseIsoDurationMs("not-a-duration"))
    }
}
