package com.dreamsofts.neodm.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HLS parser unit tests (Phase 5.2, FR-506–FR-508, FR-510–FR-511,
 * T103): variants, segment lists, `EXT-X-MAP`, `EXT-X-BYTERANGE`,
 * key rotation (explicit + media-sequence IV), relative/redirecting
 * URLs, live handling, malformed → typed error. Fixtures are the
 * recorded manifests under `src/test/resources/manifests/`.
 */
class HlsParserTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("manifests/$name")) {
            "missing fixture $name"
        }.bufferedReader().readText()

    private val masterBase = "https://cdn.example.com/hls/master.m3u8"
    private val mediaBase = "https://cdn.example.com/hls/720p.m3u8"

    @Test
    fun `master resolves three variants with quality bandwidth codecs`() {
        val result = HlsParser.parse(fixture("hls-master.m3u8"), masterBase)
        assertTrue(result is ParseResult.Ok)
        val master = (result as ParseResult.Ok).value
        assertTrue(master is HlsPlaylist.Master)
        val variants = (master as HlsPlaylist.Master).variants
        assertEquals(3, variants.size)
        val top = variants[0]
        assertEquals("https://cdn.example.com/hls/1080p.m3u8", top.url)
        assertEquals(5_000_000L, top.bandwidthBps)
        assertEquals("1920x1080", top.resolution)
        assertEquals("avc1.640028,mp4a.40.2", top.codecs)
        assertEquals("audio", top.audioGroup)
        assertEquals("https://cdn.example.com/hls/720p.m3u8", variants[1].url)
        assertEquals(2_800_000L, variants[1].bandwidthBps)
        assertEquals("854x480", variants[2].resolution)
    }

    @Test
    fun `master carries the audio rendition`() {
        val result = HlsParser.parse(fixture("hls-master.m3u8"), masterBase)
        val master = (result as ParseResult.Ok).value as HlsPlaylist.Master
        assertEquals(1, master.audioRenditions.size)
        val audio = master.audioRenditions[0]
        assertEquals("audio", audio.groupId)
        assertEquals("https://cdn.example.com/hls/audio/en.m3u8", audio.url)
        assertEquals("en", audio.language)
        assertEquals("English", audio.name)
    }

    @Test
    fun `media playlist resolves segments with MAP and BYTERANGE`() {
        val result = HlsParser.parse(fixture("hls-media-720p.m3u8"), mediaBase)
        assertTrue(result is ParseResult.Ok)
        val media = (result as ParseResult.Ok).value as HlsPlaylist.Media
        assertFalse(media.isLive)
        assertEquals(6_000L, media.targetDurationMs)
        assertEquals(5, media.segments.size)
        assertEquals(listOf(6_000L, 6_000L, 6_000L, 6_000L, 5_500L), media.segments.map { it.durationMs })
        // The MAP init segment applies to every segment, with its range.
        assertEquals("https://cdn.example.com/hls/init.mp4", media.segments[0].initSegmentUrl)
        assertEquals(LongRange(0, 719), media.segments[0].initSegmentByteRange)
        // Plain segments carry no range; the file.ts pair carries theirs.
        assertEquals(null, media.segments[0].byteRange)
        assertEquals(null, media.segments[1].byteRange)
        assertEquals(LongRange(0, 75_231), media.segments[2].byteRange)
        assertEquals(LongRange(75_232, 150_463), media.segments[3].byteRange)
        assertEquals(null, media.segments[4].byteRange)
        assertEquals("https://cdn.example.com/hls/file.ts", media.segments[2].url)
    }

    @Test
    fun `AES-128 key rotation keeps explicit and sequence-derived IVs`() {
        val result = HlsParser.parse(
            fixture("hls-aes128.m3u8"),
            "https://cdn.example.com/hls/aes128.m3u8",
        )
        val media = (result as ParseResult.Ok).value as HlsPlaylist.Media
        assertEquals(4, media.segments.size)
        // First key: explicit IV.
        assertEquals("https://keys.example.com/key1.bin", media.segments[0].keyUri)
        assertEquals("00000000000000000000000000000001", media.segments[0].keyIvHex)
        assertEquals("https://keys.example.com/key1.bin", media.segments[1].keyUri)
        assertEquals("00000000000000000000000000000001", media.segments[1].keyIvHex)
        // Second key: no IV in the manifest — the media sequence derives it.
        assertEquals("https://keys.example.com/key2.bin", media.segments[2].keyUri)
        assertEquals("00000000000000000000000000000002", media.segments[2].keyIvHex)
        assertEquals("https://keys.example.com/key2.bin", media.segments[3].keyUri)
        assertEquals("00000000000000000000000000000003", media.segments[3].keyIvHex)
    }

    @Test
    fun `byterange playlist continues offsets per URI`() {
        val result = HlsParser.parse(
            fixture("hls-byterange.m3u8"),
            "https://cdn.example.com/hls/byterange.m3u8",
        )
        val media = (result as ParseResult.Ok).value as HlsPlaylist.Media
        assertEquals(3, media.segments.size)
        assertEquals(LongRange(0, 187_999), media.segments[0].byteRange)
        assertEquals(LongRange(188_000, 375_999), media.segments[1].byteRange)
        assertEquals(LongRange(376_000, 469_999), media.segments[2].byteRange)
        assertEquals("https://cdn.example.com/hls/media.ts", media.segments[0].url)
    }

    @Test
    fun `live playlist without ENDLIST parses with isLive true`() {
        val result = HlsParser.parse(
            fixture("hls-live.m3u8"),
            "https://cdn.example.com/hls/live.m3u8",
        )
        val media = (result as ParseResult.Ok).value as HlsPlaylist.Media
        assertTrue(media.isLive)
        assertEquals(4, media.segments.size)
        assertEquals("https://cdn.example.com/hls/live120.ts", media.segments[0].url)
        assertEquals("https://cdn.example.com/hls/live123.ts", media.segments[3].url)
    }

    @Test
    fun `relative and absolute URLs resolve against the manifest URL`() {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:0
            #EXTINF:6.0,
            seg0.ts
            #EXTINF:6.0,
            /abs/seg1.ts
            #EXTINF:6.0,
            https://other.example.com/seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = (HlsParser.parse(text, "https://cdn.example.com/a/b/media.m3u8")
            as ParseResult.Ok).value as HlsPlaylist.Media
        assertEquals("https://cdn.example.com/a/b/seg0.ts", media.segments[0].url)
        assertEquals("https://cdn.example.com/abs/seg1.ts", media.segments[1].url)
        assertEquals("https://other.example.com/seg2.ts", media.segments[2].url)
    }

    @Test
    fun `malformed playlist is a typed error, never a crash`() {
        val result = HlsParser.parse(fixture("hls-malformed.m3u8"), mediaBase)
        assertTrue(result is ParseResult.Err)
        assertTrue((result as ParseResult.Err).reason.startsWith("Malformed manifest"))
    }

    @Test
    fun `segment without EXTINF is a typed error`() {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val result = HlsParser.parse(text, mediaBase)
        assertTrue(result is ParseResult.Err)
    }

    @Test
    fun `parse dispatches master vs media by content`() {
        val master = HlsParser.parse(fixture("hls-master.m3u8"), masterBase)
        assertTrue((master as ParseResult.Ok).value is HlsPlaylist.Master)
        val media = HlsParser.parse(fixture("hls-media-720p.m3u8"), mediaBase)
        assertTrue((media as ParseResult.Ok).value is HlsPlaylist.Media)
    }

    @Test
    fun `segment converts to the engine boundary input`() {
        val media = (HlsParser.parse(fixture("hls-media-720p.m3u8"), mediaBase)
            as ParseResult.Ok).value as HlsPlaylist.Media
        val input = media.segments[2].toPlaylistInput()
        assertEquals("https://cdn.example.com/hls/file.ts", input.url)
        assertEquals(LongRange(0, 75_231), input.byteRange)
        assertEquals("https://cdn.example.com/hls/init.mp4", input.initSegmentRef)
        assertEquals(LongRange(0, 719), input.initSegmentByteRange)
        assertEquals(6_000L, input.durationMs)
        assertEquals(null, input.keyUri)
    }
}
