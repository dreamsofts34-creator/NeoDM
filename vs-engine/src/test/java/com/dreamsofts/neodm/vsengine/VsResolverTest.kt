package com.dreamsofts.neodm.vsengine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Resolver tests against the in-memory fake transport — no network.
 * The resolver fetches manifests/playlists and describes WHAT to
 * download; it downloads nothing. Each test asserts the resolved
 * request a later integration maps 1:1 onto core-engine's
 * `EnqueueRequest` (PLAYLIST + `PlaylistSegmentInput` list).
 */
class VsResolverTest {

    private fun resolver(transport: VsFakeTransport): VsResolver {
        val sniffer = VsSnifferEngine(transport.client())
        return VsResolver(sniffer)
    }

    private fun stream(url: String, format: VsFormat, extra: VsStream.() -> VsStream = { this }) =
        VsStream(url = url, format = format, title = "Test Video").extra()

    @Test
    fun `direct file resolves to DIRECT with no segments`() = runBlocking {
        val transport = VsFakeTransport()
        val result = resolver(transport).resolve(
            stream("https://cdn.example.org/movie.mp4", VsFormat.MP4) {
                copy(fileSizeBytes = 100_000L)
            },
        )
        assertTrue(result.isSuccess)
        val resolved = result.getOrThrow()
        assertEquals(VsTransferKind.DIRECT, resolved.transferKind)
        assertTrue(resolved.segments.isEmpty())
        assertTrue(resolved.audioSegments.isEmpty())
        assertEquals("Test Video", resolved.fileName)
        assertEquals(100_000L, resolved.estimatedTotalBytes)
    }

    @Test
    fun `HLS master resolves best variant plus audio segments`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",URI="https://cdn.example.org/hls/audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480,AUDIO="aac"
            https://cdn.example.org/hls/480p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,AUDIO="aac"
            https://cdn.example.org/hls/1080p.m3u8
        """.trimIndent()
        val videoMedia = """
            #EXTM3U
            #EXT-X-MAP:URI="https://cdn.example.org/hls/init.mp4"
            #EXTINF:10.0,
            https://cdn.example.org/hls/v0.ts
            #EXTINF:10.0,
            https://cdn.example.org/hls/v1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val audioMedia = """
            #EXTM3U
            #EXT-X-MAP:URI="https://cdn.example.org/hls/ainit.mp4"
            #EXTINF:10.0,
            https://cdn.example.org/hls/a0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/hls/1080p.m3u8", videoMedia, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/hls/480p.m3u8", videoMedia, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/hls/audio.m3u8", audioMedia, "application/vnd.apple.mpegurl")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8", VsFormat.HLS),
        ).getOrThrow()

        assertEquals(VsTransferKind.PLAYLIST, resolved.transferKind)
        // Best variant (1080p), not the 480p one.
        assertEquals(2, resolved.segments.size)
        assertEquals("https://cdn.example.org/hls/v0.ts", resolved.segments[0].url)
        assertEquals("https://cdn.example.org/hls/v1.ts", resolved.segments[1].url)
        assertEquals("https://cdn.example.org/hls/init.mp4", resolved.segments[0].initSegmentRef)
        assertEquals(10_000L, resolved.segments[0].durationMs)
        assertEquals(10_000L, resolved.segments[1].durationMs)
        assertNull(resolved.segments[0].keyUri)
        // Companion audio track, kept separate from the video segments.
        assertEquals(1, resolved.audioSegments.size)
        assertEquals("https://cdn.example.org/hls/a0.ts", resolved.audioSegments[0].url)
        assertEquals("https://cdn.example.org/hls/ainit.mp4", resolved.audioSegments[0].initSegmentRef)
        assertEquals(20L, resolved.durationSec)
    }

    @Test
    fun `HLS AES-128 key and IV resolve onto every segment`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/enc/720p.m3u8
        """.trimIndent()
        val media = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.org/enc/key.bin",IV=0x00000000000000000000000000000001
            #EXTINF:10.0,
            https://cdn.example.org/enc/e0.ts
            #EXTINF:10.0,
            https://cdn.example.org/enc/e1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        transport.text("https://cdn.example.org/enc/master.m3u8", master, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/enc/720p.m3u8", media, "application/vnd.apple.mpegurl")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/enc/master.m3u8", VsFormat.HLS),
        ).getOrThrow()

        assertEquals(2, resolved.segments.size)
        assertEquals("https://cdn.example.org/enc/key.bin", resolved.segments[0].keyUri)
        assertEquals("00000000000000000000000000000001", resolved.segments[0].keyIvHex)
        assertEquals("https://cdn.example.org/enc/key.bin", resolved.segments[1].keyUri)
        assertEquals("00000000000000000000000000000001", resolved.segments[1].keyIvHex)
        // The key itself is never fetched by the resolver — only described.
        assertEquals(0, transport.requestCount("https://cdn.example.org/enc/key.bin"))
    }

    @Test
    fun `HLS key without IV derives the media-sequence IV`() = runBlocking {
        val transport = VsFakeTransport()
        val media = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:7
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.org/enc/key.bin"
            #EXTINF:10.0,
            https://cdn.example.org/enc/e0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        transport.text("https://cdn.example.org/enc/720p.m3u8", media, "application/vnd.apple.mpegurl")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/enc/720p.m3u8", VsFormat.HLS),
        ).getOrThrow()

        assertEquals(1, resolved.segments.size)
        assertEquals("https://cdn.example.org/enc/key.bin", resolved.segments[0].keyUri)
        // Media sequence 7 + segment 0 → IV ...0007.
        assertEquals("00000000000000000000000000000007", resolved.segments[0].keyIvHex)
    }

    @Test
    fun `HLS byteranges resolve onto segments and init`() = runBlocking {
        val transport = VsFakeTransport()
        val media = """
            #EXTM3U
            #EXT-X-MAP:URI="https://cdn.example.org/br/init.mp4",BYTERANGE="720@0"
            #EXT-X-BYTERANGE:1000@5000
            #EXTINF:10.0,
            https://cdn.example.org/br/file.ts
            #EXT-X-BYTERANGE:1000
            #EXTINF:10.0,
            https://cdn.example.org/br/file.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        transport.text("https://cdn.example.org/br/720p.m3u8", media, "application/vnd.apple.mpegurl")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/br/720p.m3u8", VsFormat.HLS),
        ).getOrThrow()

        assertEquals(2, resolved.segments.size)
        assertEquals(0L until 720L, resolved.segments[0].initSegmentByteRange)
        assertEquals(5000L until 6000L, resolved.segments[0].byteRange)
        // BYTERANGE without an offset continues from the previous range's end.
        assertEquals(6000L until 7000L, resolved.segments[1].byteRange)
    }

    @Test
    fun `DASH manifest resolves picked representation plus audio`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/dash/manifest.mpd", VsDashFixtures.SEGMENT_TEMPLATE_MPD, "application/dash+xml")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/dash/manifest.mpd", VsFormat.DASH) {
                copy(resolution = "x1080", bitrateBps = 4_000_000L)
            },
        ).getOrThrow()

        assertEquals(VsTransferKind.PLAYLIST, resolved.transferKind)
        assertEquals(15, resolved.segments.size)
        assertEquals("https://cdn.example.org/dash/seg-v1080-1.m4s", resolved.segments[0].url)
        assertEquals("https://cdn.example.org/dash/seg-v1080-15.m4s", resolved.segments[14].url)
        assertEquals("https://cdn.example.org/dash/init-v1080.m4s", resolved.segments[0].initSegmentRef)
        assertEquals(15, resolved.audioSegments.size)
        assertEquals("https://cdn.example.org/dash/seg-a128-1.m4s", resolved.audioSegments[0].url)
        assertEquals("https://cdn.example.org/dash/init-a128.m4s", resolved.audioSegments[0].initSegmentRef)
        assertEquals(150L, resolved.durationSec)
    }

    @Test
    fun `DASH resolve falls back to best representation when resolution unknown`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/dash/manifest.mpd", VsDashFixtures.SEGMENT_TEMPLATE_MPD, "application/dash+xml")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/dash/manifest.mpd", VsFormat.DASH),
        ).getOrThrow()

        // Best = v1080 (highest bandwidth).
        assertEquals("https://cdn.example.org/dash/seg-v1080-1.m4s", resolved.segments[0].url)
    }

    @Test
    fun `DRM streams fail to resolve`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/dash/manifest.mpd", VsDashFixtures.DRM_MPD, "application/dash+xml")

        val drmStream = resolver(transport).resolve(
            stream("https://cdn.example.org/dash/manifest.mpd", VsFormat.DASH) {
                copy(isDrmProtected = true)
            },
        )
        assertTrue(drmStream.isFailure)

        val drmManifest = resolver(transport).resolve(
            stream("https://cdn.example.org/dash/manifest.mpd", VsFormat.DASH),
        )
        assertTrue(drmManifest.isFailure)
    }

    @Test
    fun `media playlist parser handles key rotation and NONE`() {
        val transport = VsFakeTransport()
        val resolver = resolver(transport)
        val text = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.org/k1.bin",IV=0x00000000000000000000000000000001
            #EXTINF:10.0,
            https://cdn.example.org/s0.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:10.0,
            https://cdn.example.org/s1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val track = resolver.parseHlsMediaPlaylist("https://cdn.example.org/p.m3u8", text)
        assertEquals(2, track.segments.size)
        assertEquals("https://cdn.example.org/k1.bin", track.segments[0].keyUri)
        assertEquals("00000000000000000000000000000001", track.segments[0].keyIvHex)
        assertNull(track.segments[1].keyUri)
        assertNull(track.segments[1].keyIvHex)
    }
}
