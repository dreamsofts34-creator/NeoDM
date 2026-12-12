package com.dreamsofts.neodm.vsengine

import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B1 (CP-VS-5, P0-VS-4): the VS Engine's diagnostic lines — one per
 * probe outcome + one per drop reason, host only, never the full URL.
 * The fake sink collects the lines; every test asserts the exact line
 * a phone log would carry for the same situation (the build-15 log
 * had none of these, which is why Bug B was unprovable).
 */
class VsDiagnosticsTest {

    /** A collecting fake sink (thread-safe: probes run in the registry's scope). */
    private class CollectingDiagnostics : VsDiagnostics {
        val lines = ConcurrentLinkedQueue<String>()
        override fun log(message: String) {
            lines += message
        }

        fun matching(substring: String): List<String> = lines.filter { it.contains(substring) }
    }

    private val pageUrl = "https://play.example.org/watch/ep1"
    private val pageTitle = "Test Page"

    private val masterBody = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",DEFAULT=YES,URI="tracks-v1a1/mono.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480,AUDIO="aac"
        480p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,AUDIO="aac"
        1080p/index.m3u8
    """.trimIndent()

    private val mediaPlaylist = """
        #EXTM3U
        #EXT-X-TARGETDURATION:10
        #EXTINF:10.0,
        seg0.ts
        #EXTINF:10.0,
        seg1.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private val audioPlaylist = """
        #EXTM3U
        #EXT-X-TARGETDURATION:10
        #EXTINF:10.0,
        a0.ts
        #EXTINF:10.0,
        a1.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun registryWith(
        transport: VsFakeTransport,
        diagnostics: VsDiagnostics,
        captureSettings: VsCaptureSettings = VsCaptureSettings(),
    ): VsRegistry {
        val sniffer = VsSnifferEngine(transport.client(), diagnostics = diagnostics)
        return VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            initialCaptureSettings = captureSettings,
            diagnostics = diagnostics,
        )
    }

    private fun request(url: String, headers: Map<String, String> = emptyMap()) =
        VsRequest(url, headers, pageUrl, pageTitle, "VsTest/1.0")

    private suspend fun awaitVideos(
        registry: VsRegistry,
        timeoutMs: Long = 5_000L,
        predicate: (List<VsVideo>) -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate(registry.videos.value)) delay(10)
        }
    }

    @Test
    fun `an HLS master probe logs its outcome with host and variant count, never the URL`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport, diagnostics)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }

        val probeLines = diagnostics.matching("VS probe host=cdn.example.org format=hls variants=2 drm=false")
        assertEquals("exactly one HLS probe outcome line", 1, probeLines.size)
        // Host only — the path (and any token in it) never reaches the log.
        assertTrue("no line carries the probed URL", diagnostics.lines.none { it.contains("master.m3u8") })
        assertTrue("no line carries the page URL path", diagnostics.lines.none { it.contains("/watch/ep1") })
    }

    @Test
    fun `an audio-only playlist drop logs exactly one line naming the reason and the host`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport, diagnostics)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/tracks-v1a1/mono.m3u8"))
        // Gate-fix 2026-12-11 (B8 gate): the old fixed delay(500)
        // flaked under gate load (1 failure: the async probe merge
        // had not landed yet when the assertion ran). Wait for the
        // drop line itself, bounded like awaitVideos — the
        // assertion and the scenario are unchanged.
        withTimeout(5_000L) {
            while (diagnostics.matching("VS drop host=cdn.example.org reason=audio-only-playlist").isEmpty()) delay(10)
        }
        assertTrue("no video is published for the audio-only playlist", registry.videos.value.isEmpty())

        val dropLines = diagnostics.matching("VS drop host=cdn.example.org reason=audio-only-playlist")
        assertEquals("exactly one drop line naming the reason and the host", 1, dropLines.size)
    }

    @Test
    fun `a non-media MIME drop logs its reason and mime`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        // "/video/" makes it a CANDIDATE; the text/html body proves it is not media.
        transport.text("https://cdn.example.org/video/page.html", "<html><body>hi</body></html>", "text/html")
        val registry = registryWith(transport, diagnostics)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/page.html"))
        // Same gate-fix as the audio-only test above: wait for the
        // drop line instead of a fixed delay.
        withTimeout(5_000L) {
            while (diagnostics.matching("VS probe dropped host=cdn.example.org reason=non-media-mime mime=text/html").isEmpty()) delay(10)
        }
        assertTrue("no video is published for the html page", registry.videos.value.isEmpty())

        val dropLines = diagnostics.matching("VS probe dropped host=cdn.example.org reason=non-media-mime mime=text/html")
        assertEquals("exactly one non-media drop line", 1, dropLines.size)
    }

    @Test
    fun `a capture-off page logs once and probes nothing`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport, diagnostics, VsCaptureSettings(captureEnabled = false))
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        delay(300)
        assertTrue("no video is published while capture is off", registry.videos.value.isEmpty())
        assertEquals(
            "exactly one capture-off line",
            1,
            diagnostics.matching("VS capture off host=play.example.org").size,
        )
        assertTrue("no probe ran while capture is off", diagnostics.matching("VS probe").isEmpty())
        assertEquals("no request reached the transport", 0, transport.totalRequests())
    }

    @Test
    fun `a failed companion audio fetch logs instead of dropping silently`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",URI="https://cdn.example.org/hls/audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,AUDIO="aac"
            https://cdn.example.org/hls/1080p.m3u8
        """.trimIndent()
        val videoMedia = """
            #EXTM3U
            #EXT-X-MAP:URI="https://cdn.example.org/hls/init.mp4"
            #EXTINF:10.0,
            https://cdn.example.org/hls/v0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/hls/1080p.m3u8", videoMedia, "application/vnd.apple.mpegurl")
        // The audio playlist is deliberately NOT registered (404).
        val sniffer = VsSnifferEngine(transport.client(), diagnostics = diagnostics)
        val resolver = VsResolver(sniffer, diagnostics)

        val resolved = resolver.resolve(
            VsStream(url = "https://cdn.example.org/hls/master.m3u8", format = VsFormat.HLS, title = "Test Video"),
        ).getOrThrow()

        assertTrue("the video still resolves without its audio", resolved.segments.isNotEmpty())
        assertTrue("the audio is dropped", resolved.audioSegments.isEmpty())
        assertEquals(
            "exactly one audio-fetch-failed line",
            1,
            diagnostics.matching("VS resolve host=cdn.example.org reason=audio-fetch-failed").size,
        )
    }

    @Test
    fun `an unparseable DASH manifest logs its reason`() {
        val diagnostics = CollectingDiagnostics()
        val parsed = VsDashParser.parseManifest(
            "https://cdn.example.org/manifest.mpd",
            "this is not xml at all",
            diagnostics,
        )
        assertNull("unparseable body returns null", parsed)
        assertEquals(
            "exactly one DASH parse line naming the reason and the host",
            1,
            diagnostics.matching("VS dash parse host=cdn.example.org reason=xml-parse-failed").size,
        )
    }

    @Test
    fun `a DASH manifest with no video variants logs its reason`() {
        val diagnostics = CollectingDiagnostics()
        val audioOnlyMpd = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S">
  <Period duration="PT30S">
    <AdaptationSet mimeType="audio/mp4" contentType="audio">
      <SegmentTemplate timescale="1000" duration="10000" initialization="init-a.m4s" media="seg-a-${'$'}Number${'$'}.m4s" startNumber="1"/>
      <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2"/>
    </AdaptationSet>
  </Period>
</MPD>
"""
        val parsed = VsDashParser.parseManifest(
            "https://cdn.example.org/audio-only.mpd",
            audioOnlyMpd,
            diagnostics,
        )
        assertNull("audio-only manifest returns null", parsed)
        assertEquals(
            "exactly one DASH parse line naming the reason and the host",
            1,
            diagnostics.matching("VS dash parse host=cdn.example.org reason=no-video-variants").size,
        )
    }

    // -- B11 (CP-VS-6) ------------------------------------------------------

    @Test
    fun `iframe-cache-off referer fallback logs its reason (B11 P1-6)`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val sniffer = VsSnifferEngine(transport.client(), diagnostics = diagnostics)
        val registry = VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            initialCaptureSettings = VsCaptureSettings(cacheIFrameUrls = false),
            diagnostics = diagnostics,
        )
        registry.startPage(pageUrl, pageTitle)
        registry.onRequest(
            VsRequest(
                "https://cdn.example.org/video/master.m3u8",
                mapOf("Referer" to "https://embed.example.com/player", "Sec-Fetch-Dest" to "iframe"),
                pageUrl,
                pageTitle,
                "VsTest/1.0",
                isSubdocument = true,
            ),
        )
        awaitVideos(registry) { it.size == 1 }
        // Gate-fix pattern (B8): wait for the line itself, bounded —
        // a fixed delay expired early under gate load before.
        withTimeout(5_000L) {
            while (diagnostics.matching("VS probe host=cdn.example.org referer=page-fallback reason=iframe-cache-off").isEmpty()) delay(10)
        }
        assertEquals(
            "exactly one fallback line for the one iframe probe",
            1,
            diagnostics.matching("VS probe host=cdn.example.org referer=page-fallback reason=iframe-cache-off").size,
        )
    }

    @Test
    fun `releasing rejected keys on an additional-list change logs the count (B11 P1-7)`() = runBlocking {
        val diagnostics = CollectingDiagnostics()
        val transport = VsFakeTransport()
        val fooUrl = "https://cdn.example.org/video/clip.foo"
        transport.text(fooUrl, "x".repeat(100), "application/x-foo")
        val sniffer = VsSnifferEngine(transport.client(), diagnostics = diagnostics)
        val registry = VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            diagnostics = diagnostics,
        )
        registry.startPage(pageUrl, pageTitle)
        registry.onDomMedia(fooUrl, pageTitle, null, "VIDEO", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        withTimeout(5_000L) {
            while (transport.requestCount(fooUrl) == 0) delay(10)
        }
        delay(200)
        assertTrue("the rejected probe must list nothing", registry.videos.value.isEmpty())
        val settings = VsCaptureSettings(
            additionalResourceSniffing = true,
            additionalContentTypes = listOf("application/x-foo"),
        )
        sniffer.updateCaptureSettings(settings)
        registry.updateCaptureSettings(settings)
        // The clear runs synchronously inside updateCaptureSettings.
        assertEquals(
            "exactly one clear line naming the one released key",
            1,
            diagnostics.matching("VS seen cleared host=play.example.org rejected=1").size,
        )
    }
}
