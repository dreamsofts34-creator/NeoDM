package com.dreamsofts.neodm.vsengine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Registry regression tests — the exact failures of the removed in-house
 * grabber, reproduced against the fake transport (no network, no sockets).
 *
 * Phone log 2026-12-08 (build 10, tab 25): the same two .m3u8 URLs
 * (index.m3u8 + tracks-v1a1/mono.m3u8) were re-captured every ~30 s with
 * alreadySeen=false, media count climbing 1→7, and the audio-only mono
 * playlist counted as a separate video.
 */
class VsRegistryTest {

    private val pageUrl = "https://play.example.org/watch/ep1"
    private val pageTitle = "Ertugrul Ghazi Season 1"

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
        interceptRecords: VsInterceptRecords = VsInterceptRecords.NONE,
    ): VsRegistry {
        val sniffer = VsSnifferEngine(transport.client())
        return VsRegistry(sniffer, CoroutineScope(SupervisorJob() + Dispatchers.Default), interceptRecords)
    }

    private fun registerHls(transport: VsFakeTransport, base: String = "https://cdn.example.org/video") {
        transport.text("$base/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        transport.text("$base/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("$base/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("$base/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
    }

    /** Polls the registry until [predicate] holds or the timeout fires. */
    private suspend fun awaitVideos(
        registry: VsRegistry,
        timeoutMs: Long = 5_000L,
        predicate: (List<VsVideo>) -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate(registry.videos.value)) delay(10)
        }
    }

    private fun request(url: String, headers: Map<String, String> = emptyMap()) =
        VsRequest(url, headers, pageUrl, pageTitle, "VsTest/1.0")

    @Test
    fun `same m3u8 intercepted 3 times yields exactly one video, probed once`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        repeat(3) { registry.onRequest(request("https://cdn.example.org/video/master.m3u8")) }
        awaitVideos(registry) { it.size == 1 }

        val videos = registry.videos.value
        assertEquals(1, videos.size)
        assertEquals(2, videos[0].variants.size)
        assertEquals("1080P", videos[0].variants[0].qualityLabel)
        assertEquals("480P", videos[0].variants[1].qualityLabel)
        // The master playlist itself was fetched exactly once.
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
        // The audio track is attached to the variants, not a video of its own.
        assertEquals(
            "https://cdn.example.org/video/tracks-v1a1/mono.m3u8",
            videos[0].variants[0].audioUrl,
        )
    }

    @Test
    fun `audio-only mono playlist never becomes a video, before or after its master`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        // Case 1: the player fetches its own audio track first.
        registry.onRequest(request("https://cdn.example.org/video/tracks-v1a1/mono.m3u8"))
        delay(300)
        assertTrue(registry.videos.value.isEmpty())

        // Case 2: master arrives, then the audio track is re-fetched 3x.
        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }
        repeat(3) { registry.onRequest(request("https://cdn.example.org/video/tracks-v1a1/mono.m3u8")) }
        delay(300)

        val videos = registry.videos.value
        assertEquals(1, videos.size)
        assertEquals(2, videos[0].variants.size)
        assertTrue(videos.none { it.format == VsFormat.AUDIO })
    }

    @Test
    fun `standalone audio file is dropped`() = runBlocking {
        val transport = VsFakeTransport()
        transport.bytes("https://cdn.example.org/song.m4a", ByteArray(100), "audio/mp4")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/song.m4a"))
        delay(300)
        assertTrue(registry.videos.value.isEmpty())
    }

    @Test
    fun `non-video requests are ignored`() = runBlocking {
        val transport = VsFakeTransport()
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/assets/player.js"))
        registry.onRequest(request("https://cdn.example.org/assets/style.css"))
        registry.onRequest(request("https://cdn.example.org/img/poster.png"))
        registry.onRequest(request("https://cdn.example.org/api/data.json"))
        delay(300)
        assertTrue(registry.videos.value.isEmpty())
        assertEquals(0, transport.totalRequests())
    }

    @Test
    fun `disguised extensionless playlist is detected via magic bytes`() = runBlocking {
        val transport = VsFakeTransport()
        val disguised = "#EXTM3U\n#EXTINF:10.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
        transport.text("https://cdn.example.org/fake/cover.png", disguised, "image/png")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        // The JS bridge reports it as HLS (a <video> element plays it).
        registry.onDomMedia("https://cdn.example.org/fake/cover.png", pageTitle, null, "HLS")
        awaitVideos(registry) { it.size == 1 }

        val video = registry.videos.value[0]
        assertEquals(VsFormat.HLS, video.format)
        assertEquals(10L, video.variants[0].durationSec)
    }

    @Test
    fun `DASH manifest yields grouped variants with audio attached`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/dash/manifest.mpd", VsDashFixtures.SEGMENT_TEMPLATE_MPD, "application/dash+xml")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/dash/manifest.mpd"))
        awaitVideos(registry) { it.size == 1 }

        val video = registry.videos.value[0]
        assertEquals(VsFormat.DASH, video.format)
        assertEquals(2, video.variants.size)
        assertEquals("1080P", video.variants[0].qualityLabel)
        assertEquals("720P", video.variants[1].qualityLabel)
        assertNotNull(video.variants[0].audioUrl)
        assertTrue(video.variants.none { it.format == VsFormat.AUDIO })
    }

    @Test
    fun `direct file duplicating an HLS group with the same title is skipped`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val mp4 = ByteArray(1024) { 0x00 }
        mp4[4] = 'f'.code.toByte(); mp4[5] = 't'.code.toByte()
        mp4[6] = 'y'.code.toByte(); mp4[7] = 'p'.code.toByte()
        transport.bytes("https://cdn.example.org/video/preview.mp4", mp4, "video/mp4")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }
        registry.onRequest(request("https://cdn.example.org/video/preview.mp4"))
        delay(300)

        assertEquals(1, registry.videos.value.size)
        assertEquals(VsFormat.HLS, registry.videos.value[0].format)
    }

    @Test
    fun `short clips are hidden once a full video exists`() = runBlocking {
        val transport = VsFakeTransport()
        val longMedia = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
            repeat(12) { append("#EXTINF:10.0,\nseg$it.ts\n") }
            append("#EXT-X-ENDLIST\n")
        }
        val shortMedia = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
        val longMaster = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080\nindex.m3u8\n"
        val shortMaster = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nindex.m3u8\n"
        transport.text("https://cdn.example.org/v/long/master.m3u8", longMaster, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/v/long/index.m3u8", longMedia, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/v/short/master.m3u8", shortMaster, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/v/short/index.m3u8", shortMedia, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/v/long/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }
        registry.onRequest(request("https://cdn.example.org/v/short/master.m3u8"))
        delay(300)

        // The 10 s clip is hidden; the 120 s video remains.
        assertEquals(1, registry.videos.value.size)
        assertEquals(120L, registry.videos.value[0].variants[0].durationSec)
    }

    @Test
    fun `startPage resets dedup so the same URL can be probed again`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))

        registry.startPage(pageUrl, pageTitle)
        assertTrue(registry.videos.value.isEmpty())
        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }
        assertEquals(2, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
    }

    @Test
    fun `DOM reports go through the same dedup and grouping`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onDomMedia("https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS")
        registry.onDomMedia("https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS")
        awaitVideos(registry) { it.size == 1 }
        assertEquals(1, registry.videos.value.size)
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
    }

    @Test
    fun `audio-only playlist URL helper names audio paths`() {
        val registry = registryWith(VsFakeTransport())
        assertTrue(registry.isAudioOnlyPlaylistUrl("https://cdn.example.org/v/tracks-v1a1/mono.m3u8"))
        assertTrue(registry.isAudioOnlyPlaylistUrl("https://cdn.example.org/v/audio/en.m3u8"))
        assertTrue(registry.isAudioOnlyPlaylistUrl("https://cdn.example.org/v/audio-en.m3u8"))
        assertTrue(!registry.isAudioOnlyPlaylistUrl("https://cdn.example.org/v/master.m3u8"))
        assertTrue(!registry.isAudioOnlyPlaylistUrl("https://cdn.example.org/v/1080p/index.m3u8"))
    }

    // -- Step 2: intercept-time referer / header records -------------------

    private val iframeReferer = "https://twitter.com/i/status/123456"

    /** A records store that reports the iframe's Referer + headers for the master URL. */
    private fun iframeRecords() = VsInterceptRecords { url ->
        if (url == "https://cdn.example.org/video/master.m3u8") {
            VsInterceptRecord(
                referer = iframeReferer,
                method = "GET",
                headers = mapOf(
                    "Referer" to iframeReferer,
                    "Authorization" to "Bearer t",
                    "Accept-Language" to "en",
                ),
                isSubdocument = true,
            )
        } else {
            null
        }
    }

    @Test
    fun `intercepted iframe Referer is recorded and handed off`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport, iframeRecords())
        registry.startPage(pageUrl, pageTitle)

        // The DOM path reports the master with NO headers — before
        // step 2 the probe used the page URL as Referer (and the
        // anti-hotlink host 403'd it). The intercept record must win.
        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8",
            pageTitle,
            null,
            "HLS",
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        awaitVideos(registry) { it.size == 1 }

        val variant = registry.videos.value.single().variants.first()
        assertEquals(iframeReferer, variant.referer)
        assertEquals(iframeReferer, transport.lastHeaders("https://cdn.example.org/video/master.m3u8")["Referer"])
    }

    @Test
    fun `hand-off carries the intercepted headers`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport, iframeRecords())
        registry.startPage(pageUrl, pageTitle)

        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8",
            pageTitle,
            null,
            "HLS",
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        awaitVideos(registry) { it.size == 1 }

        val variant = registry.videos.value.single().variants.first()
        assertEquals("Bearer t", variant.extraHeaders["Authorization"])
        assertEquals("en", variant.extraHeaders["Accept-Language"])
    }

    @Test
    fun `new page re-reads the records store instead of keeping the old referer`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        // The store is per-page (the pipeline clears it on a new
        // main-frame navigation): page 1 records referer A, page 2
        // records referer B for the SAME playlist URL.
        var currentReferer = "https://old.example.com/watch"
        val records = VsInterceptRecords { url ->
            if (url == "https://cdn.example.org/video/master.m3u8") {
                VsInterceptRecord(currentReferer, "GET", mapOf("Referer" to currentReferer))
            } else {
                null
            }
        }
        val registry = registryWith(transport, records)
        registry.startPage("https://old.example.com/watch", pageTitle)
        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS",
            pageUrl = "https://old.example.com/watch", userAgent = "VsTest/1.0",
        )
        awaitVideos(registry) { it.size == 1 }
        assertEquals(
            "https://old.example.com/watch",
            registry.videos.value.single().variants.first().referer,
        )

        currentReferer = "https://new.example.com/watch"
        registry.startPage("https://new.example.com/watch", pageTitle)
        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS",
            pageUrl = "https://new.example.com/watch", userAgent = "VsTest/1.0",
        )
        awaitVideos(registry) { it.size == 1 }
        assertEquals(
            "https://new.example.com/watch",
            registry.videos.value.single().variants.first().referer,
        )
    }

    // -- Step 3: iframe-context upgrade -------------------------------------

    @Test
    fun `intercept upgrades a DOM-reported stream's referer`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        // DOM reports first — the stream is published with the page
        // URL as Referer (the fallback).
        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS",
            pageUrl = pageUrl, userAgent = "VsTest/1.0",
        )
        awaitVideos(registry) { it.size == 1 }
        assertEquals(pageUrl, registry.videos.value.single().variants.first().referer)

        // The intercept arrives late with the iframe's real Referer.
        registry.onRequest(
            VsRequest(
                url = "https://cdn.example.org/video/master.m3u8",
                headers = mapOf("Referer" to iframeReferer),
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                userAgent = "VsTest/1.0",
                isSubdocument = true,
            ),
        )
        awaitVideos(registry) {
            it.single().variants.first().referer == iframeReferer
        }
        // No re-probe: the upgrade rewrites the published stream.
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
    }

    @Test
    fun `a better referer is never downgraded`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        // The iframe intercept arrives first — twitter.com wins.
        registry.onRequest(
            VsRequest(
                url = "https://cdn.example.org/video/master.m3u8",
                headers = mapOf("Referer" to iframeReferer),
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                userAgent = "VsTest/1.0",
                isSubdocument = true,
            ),
        )
        awaitVideos(registry) { it.size == 1 }
        assertEquals(iframeReferer, registry.videos.value.single().variants.first().referer)

        // A later intercept carrying the page URL as Referer (the
        // top page fetching the same media) must NOT replace it.
        registry.onRequest(
            VsRequest(
                url = "https://cdn.example.org/video/master.m3u8",
                headers = mapOf("Referer" to pageUrl),
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                userAgent = "VsTest/1.0",
                isSubdocument = false,
            ),
        )
        delay(300)
        assertEquals(iframeReferer, registry.videos.value.single().variants.first().referer)
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
    }
}
