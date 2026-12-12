package com.dreamsofts.neodm.vsengine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Compat batch (2026-12-11) regression tests — per-site capture
 * settings (1DM §21), blob capture (§3.2) and WebSocket capture
 * (§3.1). Fake transport only; no network, no sockets.
 */
class VsCompatCaptureTest {

    private val pageUrl = "https://play.example.org/watch/ep1"
    private val pageTitle = "Ertugrul Ghazi Season 1"

    private val masterBody = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480
        480p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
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

    /** One store, shared by the sniffer and the registry — exactly as the host wires it per tab. */
    private class Wiring(
        transport: VsFakeTransport,
        settings: VsCaptureSettings = VsCaptureSettings(),
        interceptRecords: VsInterceptRecords = VsInterceptRecords.NONE,
    ) {
        val store = InMemoryVsMediaBodyStore()
        val sniffer = VsSnifferEngine(
            transport.client(),
            mediaBodyStore = store,
            initialCaptureSettings = settings,
        )
        val registry = VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            interceptRecords,
            mediaBodyStore = store,
            initialCaptureSettings = settings,
        )
        val resolver = VsResolver(sniffer)
    }

    private fun registerHls(transport: VsFakeTransport, base: String = "https://cdn.example.org/video") {
        transport.text("$base/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        transport.text("$base/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("$base/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
    }

    private suspend fun awaitVideos(
        registry: VsRegistry,
        timeoutMs: Long = 5_000L,
        predicate: (List<VsVideo>) -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate(registry.videos.value)) delay(10)
        }
    }

    // -- VsCaptureSettings parsing -------------------------------------------

    @Test
    fun `parseAdditionalList trims lowercases drops blanks and dedups`() {
        assertEquals(
            listOf("m2ts", "f4v", "!ts"),
            VsCaptureSettings.parseAdditionalList(" M2TS , f4v,, !TS , m2ts "),
        )
        assertEquals(emptyList<String>(), VsCaptureSettings.parseAdditionalList(" , , "))
    }

    @Test
    fun `additionalExtensionSet strips dots and negation wins`() {
        val set = VsCaptureSettings.additionalExtensionSet(
            VsCaptureSettings.parseAdditionalList(".m2ts, f4v, !ts, ts"),
        )
        assertEquals(setOf("m2ts", "f4v"), set)
    }

    @Test
    fun `additionalContentTypeSet strips parameters and negation wins`() {
        val set = VsCaptureSettings.additionalContentTypeSet(
            VsCaptureSettings.parseAdditionalList("video/x-matroska; charset=utf-8, !application/x-foo, application/x-foo"),
        )
        assertEquals(setOf("video/x-matroska"), set)
    }

    // -- Additional extension / content-type gates ---------------------------

    @Test
    fun `additional extension classifies only when additional sniffing is on`() {
        val transport = VsFakeTransport()
        val sniffer = VsSnifferEngine(
            transport.client(),
            initialCaptureSettings = VsCaptureSettings(
                additionalResourceSniffing = false,
                additionalFileExtensions = listOf("m2ts"),
            ),
        )
        val url = "https://cdn.example.org/clip.m2ts"
        assertEquals(
            VsSnifferEngine.SniffConfidence.NONE,
            sniffer.classifyRequest(url, emptyMap()),
        )
        sniffer.updateCaptureSettings(
            VsCaptureSettings(
                additionalResourceSniffing = true,
                additionalFileExtensions = listOf("m2ts"),
            ),
        )
        assertEquals(
            VsSnifferEngine.SniffConfidence.HIGH_CONFIDENCE,
            sniffer.classifyRequest(url, emptyMap()),
        )
    }

    @Test
    fun `negated additional extension does not classify`() {
        val sniffer = VsSnifferEngine(
            VsFakeTransport().client(),
            initialCaptureSettings = VsCaptureSettings(
                additionalResourceSniffing = true,
                additionalFileExtensions = listOf("!m2ts"),
            ),
        )
        assertEquals(
            VsSnifferEngine.SniffConfidence.NONE,
            sniffer.classifyRequest("https://cdn.example.org/clip.m2ts", emptyMap()),
        )
    }

    @Test
    fun `additional content type confirms an otherwise unconfirmed probe`() = runBlocking {
        // 500 KB of zero bytes, no magic: without the additional
        // type this is an unconfirmed low-confidence probe (empty);
        // with it, the probe confirms the media.
        val url = "https://cdn.example.org/clip.bin"
        val transport = VsFakeTransport()
        transport.bytes(url, ByteArray(500_000), "application/x-foo")
        val snifferOn = VsSnifferEngine(
            transport.client(),
            initialCaptureSettings = VsCaptureSettings(
                additionalResourceSniffing = true,
                additionalContentTypes = listOf("application/x-foo"),
            ),
        )
        val listed = snifferOn.probeUrl(url, pageTitle, pageUrl, "VsTest/1.0", isHighConfidence = false)
        assertEquals(1, listed.size)
        assertEquals(url, listed.single().url)

        val snifferOff = VsSnifferEngine(
            transport.client(),
            initialCaptureSettings = VsCaptureSettings(
                additionalResourceSniffing = false,
                additionalContentTypes = listOf("application/x-foo"),
            ),
        )
        assertTrue(
            snifferOff.probeUrl(url, pageTitle, pageUrl, "VsTest/1.0", isHighConfidence = false).isEmpty(),
        )
        // The additional type is matched without parameters.
        assertTrue(snifferOn.isAdditionalContentType("Application/X-Foo; charset=utf-8"))
        assertFalse(snifferOn.isAdditionalContentType("video/mp4"))
    }

    // -- Capture on/off ------------------------------------------------------

    @Test
    fun `capture off silences requests DOM reports and bodies`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val wiring = Wiring(transport, VsCaptureSettings(captureEnabled = false))
        wiring.registry.startPage(pageUrl, pageTitle)

        wiring.registry.onRequest(VsRequest("https://cdn.example.org/video/master.m3u8", emptyMap(), pageUrl, pageTitle, "VsTest/1.0"))
        wiring.registry.onDomMedia("https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS", pageUrl, "VsTest/1.0")
        wiring.registry.onMediaBody("https://cdn.example.org/video/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
        assertEquals(0, transport.totalRequests())

        // Turning capture on resumes detection on the same page.
        wiring.registry.updateCaptureSettings(VsCaptureSettings(captureEnabled = true))
        wiring.sniffer.updateCaptureSettings(VsCaptureSettings(captureEnabled = true))
        wiring.registry.onRequest(VsRequest("https://cdn.example.org/video/master.m3u8", emptyMap(), pageUrl, pageTitle, "VsTest/1.0"))
        awaitVideos(wiring.registry) { it.size == 1 }
    }

    @Test
    fun `turning capture off mid-page clears published videos`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onRequest(VsRequest("https://cdn.example.org/video/master.m3u8", emptyMap(), pageUrl, pageTitle, "VsTest/1.0"))
        awaitVideos(wiring.registry) { it.size == 1 }

        wiring.registry.updateCaptureSettings(VsCaptureSettings(captureEnabled = false))
        assertTrue(wiring.registry.videos.value.isEmpty())
    }

    @Test
    fun `iframe referer upgrade is skipped when the iframe cache is off`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val iframeReferer = "https://twitter.com/i/status/123456"
        val records = VsInterceptRecords { url ->
            if (url == "https://cdn.example.org/video/master.m3u8") {
                VsInterceptRecord(
                    referer = iframeReferer,
                    method = "GET",
                    headers = mapOf("Referer" to iframeReferer),
                    isSubdocument = true,
                )
            } else {
                null
            }
        }
        val wiring = Wiring(
            transport,
            VsCaptureSettings(cacheIFrameUrls = false),
            records,
        )
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8",
            pageTitle, null, "HLS", pageUrl, "VsTest/1.0",
        )
        awaitVideos(wiring.registry) { it.size == 1 }

        val variant = wiring.registry.videos.value.single().variants.first()
        assertEquals(pageUrl, variant.referer)
        assertEquals(pageUrl, transport.lastHeaders("https://cdn.example.org/video/master.m3u8")["Referer"])
    }

    // -- Blob capture ----------------------------------------------------------

    @Test
    fun `blob video mime lists a DIRECT blob stream`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onBlobMedia(
            blobUrl = "blob:https://player.example.org/9d2f1a",
            mimeType = "video/mp4",
            sizeBytes = 50_000_000L,
            extension = "mp4",
            fileName = "clip.mp4",
            title = "Clip",
            poster = null,
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        awaitVideos(wiring.registry) { it.size == 1 }

        val video = wiring.registry.videos.value.single()
        assertEquals(1, video.variants.size)
        val stream = video.variants.single()
        assertEquals("blob:https://player.example.org/9d2f1a", stream.url)
        assertTrue(stream.isBlob)
        assertEquals(VsFormat.MP4, stream.format)
        assertEquals(50_000_000L, stream.fileSizeBytes)
        assertEquals("video/mp4", stream.mimeType)
        assertEquals(pageUrl, stream.referer)
    }

    @Test
    fun `blob with non-video mime unknown extension or zero size is dropped`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        // Audio blob on a video tag: audio-only never becomes a video.
        wiring.registry.onBlobMedia(
            "blob:https://player.example.org/a1", "audio/mp3", 1_000_000L, "mp3",
            "song.mp3", "Song", null, pageUrl, "VsTest/1.0",
        )
        // Unknown extension, no MIME.
        wiring.registry.onBlobMedia(
            "blob:https://player.example.org/a2", "", 1_000_000L, "xyz",
            "file.xyz", "File", null, pageUrl, "VsTest/1.0",
        )
        // Empty blob.
        wiring.registry.onBlobMedia(
            "blob:https://player.example.org/a3", "video/mp4", 0L, "mp4",
            "empty.mp4", "Empty", null, pageUrl, "VsTest/1.0",
        )
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
    }

    @Test
    fun `blob with no mime and no extension still lists as MP4`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onBlobMedia(
            "blob:https://player.example.org/b1", "", 10_000_000L, "",
            "", "Untitled", null, pageUrl, "VsTest/1.0",
        )
        awaitVideos(wiring.registry) { it.size == 1 }
        val stream = wiring.registry.videos.value.single().variants.single()
        assertTrue(stream.isBlob)
        assertEquals(VsFormat.MP4, stream.format)
        assertEquals("video/mp4", stream.mimeType)
    }

    @Test
    fun `blob report is deduplicated`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        repeat(3) {
            wiring.registry.onBlobMedia(
                "blob:https://player.example.org/d1", "video/mp4", 10_000_000L, "mp4",
                "clip.mp4", "Clip", null, pageUrl, "VsTest/1.0",
            )
        }
        awaitVideos(wiring.registry) { it.size == 1 }
        delay(200)
        assertEquals(1, wiring.registry.videos.value.size)
        assertEquals(1, wiring.registry.videos.value.single().variants.size)
    }

    // -- B18 (CP-VS-7, P2-VS-9): blob title/quality from blob metadata --------

    @Test
    fun `blob titled from its fileName with quality from the fileName marker (B18 P2-VS-9)`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        // The guard test verbatim: page title "Watch", blob
        // fileName "clip-1080p.mp4" — the stream takes the blob
        // name (the registry's real name for this blob), not the
        // page title, and the quality comes from the marker in it.
        wiring.registry.startPage(pageUrl, "Watch")
        wiring.registry.onBlobMedia(
            blobUrl = "blob:https://player.example.org/clip",
            mimeType = "video/mp4",
            sizeBytes = 50_000_000L,
            extension = "mp4",
            fileName = "clip-1080p.mp4",
            title = "Watch",
            poster = null,
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        awaitVideos(wiring.registry) { it.size == 1 }

        val stream = wiring.registry.videos.value.single().variants.single()
        assertEquals("clip-1080p.mp4", stream.title)
        assertEquals("1080P", stream.qualityLabel)
    }

    @Test
    fun `blob with a random fileName shows Unknown quality not HD (B18 P2-VS-9)`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, "Watch")
        wiring.registry.onBlobMedia(
            blobUrl = "blob:https://player.example.org/rnd",
            mimeType = "video/mp4",
            sizeBytes = 50_000_000L,
            extension = "mp4",
            fileName = "a1b2c3.mp4",
            title = "Watch",
            poster = null,
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        awaitVideos(wiring.registry) { it.size == 1 }

        // Blob names are usually random — "HD" for an unknown
        // quality was the called-out lie. The title still comes
        // from the blob metadata (the file downloads under it).
        val stream = wiring.registry.videos.value.single().variants.single()
        assertEquals("a1b2c3.mp4", stream.title)
        assertEquals("Unknown", stream.qualityLabel)
    }

    @Test
    fun `blob with a per-video title keeps the video title over the fileName (B18 P2-VS-9)`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, "Watch")
        wiring.registry.onBlobMedia(
            blobUrl = "blob:https://player.example.org/ep1",
            mimeType = "video/mp4",
            sizeBytes = 50_000_000L,
            extension = "mp4",
            fileName = "clip-1080p.mp4",
            title = "Episode One",
            poster = null,
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        awaitVideos(wiring.registry) { it.size == 1 }

        // The <video>'s own title beats the blob name; the quality
        // still comes from the fileName marker.
        val stream = wiring.registry.videos.value.single().variants.single()
        assertEquals("Episode One", stream.title)
        assertEquals("1080P", stream.qualityLabel)
    }

    // -- WebSocket capture -----------------------------------------------------

    @Test
    fun `WS media playlist with absolute segments synthesises an HLS stream and resolves from the store`() = runBlocking {
        val transport = VsFakeTransport()
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, pageTitle)
        val wsUrl = "wss://live.example.org/socket"
        val wsPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            https://cdn.example.org/live/seg0.ts
            #EXTINF:10.0,
            https://cdn.example.org/live/seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        wiring.registry.onMediaBody(wsUrl, wsPlaylist, "")
        awaitVideos(wiring.registry) { it.size == 1 }

        val stream = wiring.registry.videos.value.single().variants.single()
        assertEquals(wsUrl, stream.url)
        assertEquals(VsFormat.HLS, stream.format)
        assertEquals(20L, stream.durationSec)

        // The resolver serves the stored body — zero network requests.
        val resolved = wiring.resolver.resolve(stream).getOrThrow()
        assertEquals(VsTransferKind.PLAYLIST, resolved.transferKind)
        assertEquals(2, resolved.segments.size)
        assertEquals("https://cdn.example.org/live/seg0.ts", resolved.segments[0].url)
        assertEquals("https://cdn.example.org/live/seg1.ts", resolved.segments[1].url)
        assertEquals(0, transport.totalRequests())
    }

    @Test
    fun `WS media playlist with relative segments is not listed`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onMediaBody(
            "wss://live.example.org/socket",
            mediaPlaylist,
            "",
        )
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
    }

    @Test
    fun `WS master playlist with absolute variants synthesises one stream`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        val wsMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480
            https://cdn.example.org/live/480p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
            https://cdn.example.org/live/1080p.m3u8
        """.trimIndent()
        wiring.registry.onMediaBody("wss://live.example.org/socket", wsMaster, "")
        awaitVideos(wiring.registry) { it.size == 1 }
        val stream = wiring.registry.videos.value.single().variants.single()
        assertEquals(VsFormat.HLS, stream.format)
        assertEquals("wss://live.example.org/socket", stream.url)
    }

    @Test
    fun `WS JSON with an embedded playlist URL feeds the DOM path`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onMediaBody(
            "wss://live.example.org/socket",
            """{"stream":{"url":"https://cdn.example.org/video/master.m3u8"}}""",
            "",
        )
        awaitVideos(wiring.registry) { it.size == 1 }
        assertEquals(2, wiring.registry.videos.value.single().variants.size)
    }

    @Test
    fun `WS DASH body with absolute segment URLs synthesises a DASH stream and resolves from the store`() = runBlocking {
        val transport = VsFakeTransport()
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, pageTitle)
        val wsUrl = "wss://live.example.org/socket"
        val wsMpd = """
            <?xml version="1.0"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S">
              <Period duration="PT30S">
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1000" duration="10000" initialization="https://cdn.example.org/dash/ws-init.m4s" media="https://cdn.example.org/dash/ws-seg-${'$'}Number${'$'}.m4s" startNumber="1"/>
                  <Representation id="v720" bandwidth="1500000" width="1280" height="720"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        wiring.registry.onMediaBody(wsUrl, wsMpd, "")
        awaitVideos(wiring.registry) { it.size == 1 }

        val stream = wiring.registry.videos.value.single().variants.single()
        assertEquals(wsUrl, stream.url)
        assertEquals(VsFormat.DASH, stream.format)
        assertEquals("720P", stream.qualityLabel)
        assertEquals("x720", stream.resolution)
        assertEquals(1_500_000L, stream.bitrateBps)

        // The resolver serves the stored body — zero network requests.
        val resolved = wiring.resolver.resolve(stream).getOrThrow()
        assertEquals(VsTransferKind.PLAYLIST, resolved.transferKind)
        assertEquals(3, resolved.segments.size)
        assertEquals("https://cdn.example.org/dash/ws-seg-1.m4s", resolved.segments[0].url)
        assertEquals("https://cdn.example.org/dash/ws-seg-3.m4s", resolved.segments[2].url)
        assertEquals("https://cdn.example.org/dash/ws-init.m4s", resolved.segments[0].initSegmentRef)
        assertTrue(resolved.audioSegments.isEmpty())
        assertEquals(0, transport.totalRequests())
    }

    @Test
    fun `WS DASH body with relative segment URLs is not listed`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        val wsMpd = """
            <?xml version="1.0"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S">
              <Period duration="PT30S">
                <AdaptationSet mimeType="video/mp4" contentType="video">
                  <SegmentTemplate timescale="1000" duration="10000" initialization="init.m4s" media="seg-${'$'}Number${'$'}.m4s" startNumber="1"/>
                  <Representation id="v720" bandwidth="1500000" width="1280" height="720"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        wiring.registry.onMediaBody("wss://live.example.org/socket", wsMpd, "")
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
    }

    @Test
    fun `WS DASH body with DRM is not listed`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onMediaBody("wss://live.example.org/socket", VsDashFixtures.DRM_MPD, "")
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
    }

    @Test
    fun `WS DASH body without segments is stored but not listed`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        val mpd = """
            <?xml version="1.0"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static">
              <Period><AdaptationSet mimeType="video/mp4"><Representation id="v1" bandwidth="1000000"/></AdaptationSet></Period>
            </MPD>
        """.trimIndent()
        wiring.registry.onMediaBody("wss://live.example.org/socket", mpd, "")
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
        // ...but the body IS in the store (a future resolver path can use it).
        assertNotNull(wiring.store.bodyFor("wss://live.example.org/socket"))
    }

    @Test
    fun `WS plain text and non-manifest bodies are ignored`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        wiring.registry.onMediaBody("wss://live.example.org/socket", "hello chat", "")
        wiring.registry.onMediaBody("wss://live.example.org/socket", "not a playlist at all", "text/plain")
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
        assertNull(wiring.store.bodyFor("wss://live.example.org/socket"))
    }

    @Test
    fun `WS media playlist with a relative key URI is not listed`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, pageTitle)
        val keyed = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="keys/k1.bin"
            #EXTINF:10.0,
            https://cdn.example.org/live/seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        wiring.registry.onMediaBody("wss://live.example.org/socket", keyed, "")
        delay(300)
        assertTrue(wiring.registry.videos.value.isEmpty())
    }
}
