package com.dreamsofts.neodm.vsengine

import com.dreamsofts.neodm.vsengine.VsSnifferEngine.SniffConfidence
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Classification + format inference. Pure logic, no network.
 * (Cases mirror the behaviour KesTrel's own suite pins, plus the module's
 * own additions: .mpd, HLS segments, and disguised-URL neutrality.)
 */
class VsClassifierTest {

    private fun engine() = VsSnifferEngine(VsFakeTransport().client())

    @Test
    fun `Sec-Fetch-Dest video is high confidence even for extensionless URLs`() {
        val e = engine()
        assertEquals(
            SniffConfidence.HIGH_CONFIDENCE,
            e.classifyRequest(
                "https://cdn.example.org/stream/abc123",
                mapOf("Sec-Fetch-Dest" to "video"),
            ),
        )
    }

    @Test
    fun `manifest extensions are high confidence`() {
        val e = engine()
        assertEquals(SniffConfidence.HIGH_CONFIDENCE, e.classifyRequest("https://cdn.example.org/watch/master.m3u8?token=1"))
        assertEquals(SniffConfidence.HIGH_CONFIDENCE, e.classifyRequest("https://cdn.example.org/manifest.mpd"))
        assertEquals(SniffConfidence.HIGH_CONFIDENCE, e.classifyRequest("https://cdn.example.org/movie.mp4"))
        assertEquals(SniffConfidence.HIGH_CONFIDENCE, e.classifyRequest("https://cdn.example.org/clip.webm"))
    }

    @Test
    fun `Range on a non-static URL is high confidence`() {
        val e = engine()
        assertEquals(
            SniffConfidence.HIGH_CONFIDENCE,
            e.classifyRequest("https://cdn.example.org/media/chunk", mapOf("Range" to "bytes=0-1023")),
        )
    }

    @Test
    fun `manifest hints are candidates, not certainties`() {
        val e = engine()
        assertEquals(SniffConfidence.CANDIDATE, e.classifyRequest("https://cdn.example.org/hls/manifest?id=42"))
        assertEquals(SniffConfidence.CANDIDATE, e.classifyRequest("https://cdn.example.org/dash/manifest"))
    }

    @Test
    fun `segments and static assets are ignored`() {
        val e = engine()
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://cdn.example.org/hls/seg_001.ts"))
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://cdn.example.org/hls/seg_001.m4s"))
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://cdn.example.org/assets/player.js"))
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://cdn.example.org/assets/style.css"))
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://cdn.example.org/img/poster.png"))
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://cdn.example.org/api/data.json"))
    }

    @Test
    fun `blocked hosts are ignored even for video URLs`() {
        val e = VsSnifferEngine(
            VsFakeTransport().client(),
            blocklist = VsBlocklist { url -> url.contains("doubleclick.net") },
        )
        assertEquals(SniffConfidence.NONE, e.classifyRequest("https://doubleclick.net/video/ad.mp4"))
        assertEquals(SniffConfidence.HIGH_CONFIDENCE, e.classifyRequest("https://cdn.example.org/video.mp4"))
    }

    @Test
    fun `non-http URLs are ignored`() {
        val e = engine()
        assertEquals(SniffConfidence.NONE, e.classifyRequest("blob:https://example.org/abc"))
        assertEquals(SniffConfidence.NONE, e.classifyRequest("data:video/mp4;base64,AAAA"))
    }

    @Test
    fun `inferFormat maps extensions and mime types`() {
        val e = engine()
        assertEquals(VsFormat.HLS, e.inferFormat("https://cdn.example.org/live.m3u8"))
        assertEquals(VsFormat.HLS, e.inferFormat("https://cdn.example.org/blob", "application/vnd.apple.mpegurl"))
        assertEquals(VsFormat.DASH, e.inferFormat("https://cdn.example.org/manifest.mpd"))
        assertEquals(VsFormat.WEBM, e.inferFormat("https://cdn.example.org/clip.webm"))
        assertEquals(VsFormat.MOV, e.inferFormat("https://cdn.example.org/clip", "video/quicktime"))
        assertEquals(VsFormat.AUDIO, e.inferFormat("https://cdn.example.org/track.m4a"))
        assertEquals(VsFormat.MP4, e.inferFormat("https://cdn.example.org/movie.mp4"))
        assertEquals(VsFormat.UNKNOWN, e.inferFormat("https://cdn.example.org/unknown"))
    }
}
