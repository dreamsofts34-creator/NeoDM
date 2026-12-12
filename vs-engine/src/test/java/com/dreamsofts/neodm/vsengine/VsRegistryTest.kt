package com.dreamsofts.neodm.vsengine

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    fun `master with en and ur audio groups exposes both options with the default attached (B8 P2-VS-4)`() = runBlocking {
        val transport = VsFakeTransport()
        val base = "https://cdn.example.org/video"
        val multiAudioMaster = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="en",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio-en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="ur",NAME="Urdu",LANGUAGE="ur",URI="audio-ur.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,AUDIO="en"
            1080p/index.m3u8
        """.trimIndent()
        transport.text("$base/master.m3u8", multiAudioMaster, "application/vnd.apple.mpegurl")
        transport.text("$base/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("$base/audio-en.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        transport.text("$base/audio-ur.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("$base/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }

        val variant = registry.videos.value.single().variants.single()
        // Both groups are exposed for the picker's language choice,
        // labelled by NAME, in master order.
        assertEquals(2, variant.audioOptions.size)
        assertEquals(listOf("en", "ur"), variant.audioOptions.map { it.groupId })
        assertEquals(listOf("English", "Urdu"), variant.audioOptions.map { it.label })
        assertEquals("$base/audio-en.m3u8", variant.audioOptions[0].url)
        assertEquals("$base/audio-ur.m3u8", variant.audioOptions[1].url)
        // The default attachment is unchanged: the variant's audioUrl
        // is still the DEFAULT=YES group's playlist.
        assertEquals("$base/audio-en.m3u8", variant.audioUrl)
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

    // -- B2 (CP-VS-4): lifecycle fencing ----------------------------------

    /**
     * P0-VS-1 (map guard test): the probe is slow — the test
     * navigates away while it is still in flight, then releases it.
     * The old page's video must never land in the new page's picker.
     */
    @Test
    fun `a probe started on page A never merges into page B's picker`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val probeStarted = CountDownLatch(1)
        val releaseProbe = CountDownLatch(1)
        transport.respond("https://cdn.example.org/video/master.m3u8") { request ->
            probeStarted.countDown()
            releaseProbe.await(10, TimeUnit.SECONDS)
            transport.okResponse(request, masterBody, "application/vnd.apple.mpegurl")
        }
        val registry = registryWith(transport)
        registry.startPage("https://a.example.org/watch", pageTitle)
        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        assertTrue("the probe must start before the navigation", probeStarted.await(5, TimeUnit.SECONDS))
        registry.startPage("https://b.example.org/watch", pageTitle)
        releaseProbe.countDown()
        delay(500)
        assertTrue("page B must not show page A's video", registry.videos.value.isEmpty())
        // The probe really ran to completion (the master was fetched
        // and the first variant was sampled) — the merge was fenced,
        // not skipped. Only the FIRST variant's media playlist is
        // ever fetched (a duration sample — parseHlsPlaylist); the
        // 1080p media playlist is never requested by design, so its
        // count stays 0.
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/480p/index.m3u8"))
        assertEquals(0, transport.requestCount("https://cdn.example.org/video/1080p/index.m3u8"))
    }

    /**
     * P0-VS-1 (map guard test): two slow probes, one per page, and a
     * third navigation before either completes — page C stays empty.
     */
    @Test
    fun `rapid A-B-C navigation leaves C empty even when both probes complete`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val startedA = CountDownLatch(1)
        val startedB = CountDownLatch(1)
        val release = CountDownLatch(1)
        transport.respond("https://cdn.example.org/video/a-master.m3u8") { request ->
            startedA.countDown()
            release.await(10, TimeUnit.SECONDS)
            transport.okResponse(request, masterBody, "application/vnd.apple.mpegurl")
        }
        transport.respond("https://cdn.example.org/video/b-master.m3u8") { request ->
            startedB.countDown()
            release.await(10, TimeUnit.SECONDS)
            transport.okResponse(request, masterBody, "application/vnd.apple.mpegurl")
        }
        val registry = registryWith(transport)
        registry.startPage("https://a.example.org/watch", pageTitle)
        registry.onRequest(request("https://cdn.example.org/video/a-master.m3u8"))
        assertTrue("probe A must start", startedA.await(5, TimeUnit.SECONDS))
        registry.startPage("https://b.example.org/watch", pageTitle)
        registry.onRequest(request("https://cdn.example.org/video/b-master.m3u8"))
        assertTrue("probe B must start", startedB.await(5, TimeUnit.SECONDS))
        registry.startPage("https://c.example.org/watch", pageTitle)
        release.countDown()
        delay(500)
        assertTrue("page C must be empty", registry.videos.value.isEmpty())
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/a-master.m3u8"))
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/b-master.m3u8"))
    }

    /**
     * P2-VS-11 (map guard test): the tab closes mid-probe — the
     * scope is cancelled and no merge happens once the probe is
     * released.
     */
    @Test
    fun `cancelling the registry scope stops in-flight probes and no merge happens`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val probeStarted = CountDownLatch(1)
        val releaseProbe = CountDownLatch(1)
        transport.respond("https://cdn.example.org/video/master.m3u8") { request ->
            probeStarted.countDown()
            releaseProbe.await(10, TimeUnit.SECONDS)
            transport.okResponse(request, masterBody, "application/vnd.apple.mpegurl")
        }
        val sniffer = VsSnifferEngine(transport.client())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = VsRegistry(sniffer, scope)
        registry.startPage(pageUrl, pageTitle)
        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        assertTrue("the probe must start before the cancel", probeStarted.await(5, TimeUnit.SECONDS))
        registry.cancelScope()
        assertTrue("the scope must be cancelled", scope.coroutineContext[Job]?.isCancelled == true)
        releaseProbe.countDown()
        delay(500)
        assertTrue("no merge after the scope was cancelled", registry.videos.value.isEmpty())
    }

    // -- B3 (CP-VS-1): the picker lists only playable videos --------

    private val codecsMasterBody = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",DEFAULT=YES,URI="tracks-v1a1/mono.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480,CODECS="avc1.640028,mp4a.40.2",AUDIO="aac"
        480p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=300000,CODECS="mp4a.40.2",AUDIO="aac"
        audio/index.m3u8
    """.trimIndent()

    private val allAudioMasterBody = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=300000,CODECS="mp4a.40.2"
        audio/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=192000,CODECS="ec-3"
        audio2/index.m3u8
    """.trimIndent()

    private val audioOnlyMpd = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2M0S" minBufferTime="PT1.5S">
          <Period>
            <AdaptationSet mimeType="audio/mp4" contentType="audio">
              <SegmentTemplate timescale="1000" duration="2000" media="audio-seg.m4s" startNumber="1"/>
              <Representation id="a1" bandwidth="128000" codecs="mp4a.40.2"/>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** One store, shared by the sniffer and the registry — exactly as the host wires it per tab. */
    private class StoreWiring(
        transport: VsFakeTransport,
        interceptRecords: VsInterceptRecords = VsInterceptRecords.NONE,
    ) {
        val store = InMemoryVsMediaBodyStore()
        val sniffer = VsSnifferEngine(transport.client(), mediaBodyStore = store)
        val registry = VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            interceptRecords,
            mediaBodyStore = store,
        )
    }

    /** A 1024-byte MPEG-TS segment: 0x47 sync bytes at 0/188/376 (and the rest of the 188 grid). */
    private fun tsSegmentBytes(): ByteArray {
        val bytes = ByteArray(1024)
        for (offset in 0 until 1024 step 188) bytes[offset] = 0x47
        return bytes
    }

    /** A 1024-byte complete MP4 file head: `ftyp` + brand, no `mvex` — a real file, not an init segment. */
    private fun mp4FileBytes(): ByteArray {
        val bytes = ByteArray(1024)
        bytes[4] = 'f'.code.toByte(); bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte(); bytes[7] = 'p'.code.toByte()
        bytes[8] = 'i'.code.toByte(); bytes[9] = 's'.code.toByte()
        bytes[10] = 'o'.code.toByte(); bytes[11] = 'm'.code.toByte()
        return bytes
    }

    /** A 1024-byte fMP4 media segment: the first box is `moof`, not `ftyp`. */
    private fun fmp4SegmentBytes(): ByteArray {
        val bytes = ByteArray(1024)
        bytes[4] = 'm'.code.toByte(); bytes[5] = 'o'.code.toByte()
        bytes[6] = 'o'.code.toByte(); bytes[7] = 'f'.code.toByte()
        return bytes
    }

    /**
     * P0-VS-2 (map guard test): a master with one video variant
     * (`CODECS="avc1.640028,mp4a.40.2"`) and one audio-only variant
     * (`CODECS="mp4a.40.2"`) lists exactly the video one.
     */
    @Test
    fun `an audio-only HLS variant is not listed, a video variant is`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8", codecsMasterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/audio/index.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }

        val video = registry.videos.value[0]
        assertEquals(1, video.variants.size)
        assertEquals("https://cdn.example.org/video/480p/index.m3u8", video.variants[0].url)
        assertEquals("480P", video.variants[0].qualityLabel)
        // The audio variant was never even fetched as a duration
        // sample — the CODECS gate drops it at parse time.
        assertEquals(0, transport.requestCount("https://cdn.example.org/video/audio/index.m3u8"))
    }

    /**
     * P0-VS-2 (map guard test, other direction): a CODECS-less
     * master still lists every variant — the gate only fires when
     * CODECS is present AND parseable AND names no video codec.
     */
    @Test
    fun `a CODECS-less master still lists every variant`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }

        assertEquals(2, registry.videos.value[0].variants.size)
    }

    /**
     * P0-VS-2: a master whose every variant is audio-only lists
     * nothing — and must not fall through to the high-confidence
     * fallback listing the master URL itself as a video.
     */
    @Test
    fun `an all-audio HLS master lists nothing`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8", allAudioMasterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/audio/index.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/audio2/index.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        delay(500)

        assertTrue("an audio-only master is not a video", registry.videos.value.isEmpty())
        // The probe really ran (one master fetch) — the drop was in
        // the parse, not in the classifier.
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))
    }

    /**
     * P0-VS-3 (map guard test): an audio-only MPD lists nothing —
     * the probe returns empty instead of falling through to the
     * dead DASH "HD" entry.
     */
    @Test
    fun `an audio-only DASH manifest lists nothing`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/dash/audio-only.mpd", audioOnlyMpd, "application/dash+xml")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/dash/audio-only.mpd"))
        delay(500)

        assertTrue("an audio-only manifest is not a video", registry.videos.value.isEmpty())
        assertEquals(1, transport.requestCount("https://cdn.example.org/dash/audio-only.mpd"))
    }

    /**
     * P0-VS-3 (map guard test, direct): `probeUrl` returns empty
     * for an audio-only MPD. The video-MPD control is the existing
     * `DASH manifest yields grouped variants with audio attached`
     * test, which must stay green.
     */
    @Test
    fun `probeUrl returns empty for an audio-only DASH manifest`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/dash/audio-only.mpd", audioOnlyMpd, "application/dash+xml")
        val sniffer = VsSnifferEngine(transport.client())

        val streams = sniffer.probeUrl(
            url = "https://cdn.example.org/dash/audio-only.mpd",
            pageTitle = pageTitle,
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )

        assertTrue("no stream for a manifest with no video variants", streams.isEmpty())
    }

    /**
     * P1-VS-2 (map guard test): a 188-byte-aligned TS body at an
     * extensionless keyword URL, reported by the fetch/XHR hook as
     * an MP4 candidate, is a media segment — never a video.
     */
    @Test
    fun `an extensionless TS segment reported by the fetch hook is not listed`() = runBlocking {
        val transport = VsFakeTransport()
        transport.bytes("https://cdn.example/x/video/seg-001", tsSegmentBytes(), "video/mp2t")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onDomMedia("https://cdn.example/x/video/seg-001", pageTitle, null, "MP4")
        delay(500)

        assertTrue("a TS segment must never be offered as a video", registry.videos.value.isEmpty())
        // The probe really ran (one Range GET) — the drop happened
        // in the probe, not in the classifier.
        assertEquals(1, transport.requestCount("https://cdn.example/x/video/seg-001"))
    }

    /**
     * P1-VS-2 (map guard test, other direction): a real
     * extensionless MP4 at the same shape, fetched by a <video>
     * element (`Sec-Fetch-Dest: video`), still lists.
     */
    @Test
    fun `a real extensionless MP4 with Sec-Fetch-Dest video still lists`() = runBlocking {
        val transport = VsFakeTransport()
        transport.bytes("https://cdn.example/x/video/play", mp4FileBytes(), "video/mp4")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(
            VsRequest(
                url = "https://cdn.example/x/video/play",
                headers = mapOf("Sec-Fetch-Dest" to "video"),
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                userAgent = "VsTest/1.0",
            ),
        )
        awaitVideos(registry) { it.size == 1 }

        assertEquals(VsFormat.MP4, registry.videos.value[0].format)
    }

    /**
     * P1-VS-2 (false-negative control): the same extensionless MP4
     * reported by the fetch hook — keyword-only, no Sec-Fetch-Dest
     * — still lists, because its body is a complete file (`ftyp`),
     * not a segment.
     */
    @Test
    fun `a real extensionless MP4 reported by the fetch hook still lists`() = runBlocking {
        val transport = VsFakeTransport()
        transport.bytes("https://cdn.example/x/video/play", mp4FileBytes(), "video/mp4")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onDomMedia("https://cdn.example/x/video/play", pageTitle, null, "MP4")
        awaitVideos(registry) { it.size == 1 }

        assertEquals(VsFormat.MP4, registry.videos.value[0].format)
    }

    /**
     * P1-VS-2: an fMP4 media segment (first box `moof`) at an
     * extensionless keyword URL is a segment, not a video.
     */
    @Test
    fun `an fMP4 media segment reported by the fetch hook is not listed`() = runBlocking {
        val transport = VsFakeTransport()
        transport.bytes("https://cdn.example/x/video/seg-002", fmp4SegmentBytes(), "video/mp4")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onDomMedia("https://cdn.example/x/video/seg-002", pageTitle, null, "MP4")
        delay(500)

        assertTrue("an fMP4 media segment must never be offered as a video", registry.videos.value.isEmpty())
        assertEquals(1, transport.requestCount("https://cdn.example/x/video/seg-002"))
    }

    /**
     * P1-VS-11 (map guard test, first half): a POST manifest is
     * never probed with GET — no stream, and zero network requests
     * (the transport would 404 every GET).
     */
    @Test
    fun `a POST manifest is never probed with GET`() = runBlocking {
        val transport = VsFakeTransport()
        val wiring = StoreWiring(transport)
        wiring.registry.startPage(pageUrl, pageTitle)

        wiring.registry.onRequest(
            VsRequest(
                url = "https://cdn.example.org/video/master.m3u8",
                headers = emptyMap(),
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                userAgent = "VsTest/1.0",
                method = "POST",
            ),
        )
        delay(500)

        assertTrue("a POST-only manifest must not list from a GET probe", wiring.registry.videos.value.isEmpty())
        assertEquals("the probe must never GET a POST-only URL", 0, transport.totalRequests())
    }

    /**
     * P1-VS-11 (map guard test, second half): the same POST
     * manifest WITH a captured body lists — from the stored body,
     * with zero network requests.
     */
    @Test
    fun `a POST manifest lists from a captured body with zero network requests`() = runBlocking {
        val transport = VsFakeTransport()
        // The transport refuses EVERYTHING — the native client would
        // 403 here, exactly like the POST-only hosts.
        transport.errorStatus("https://cdn.example.org/video/master.m3u8", 403)
        transport.errorStatus("https://cdn.example.org/video/480p/index.m3u8", 403)
        transport.errorStatus("https://cdn.example.org/video/1080p/index.m3u8", 403)
        val postRecords = VsInterceptRecords { url ->
            if (url == "https://cdn.example.org/video/master.m3u8") {
                VsInterceptRecord(
                    referer = pageUrl,
                    method = "POST",
                    headers = mapOf("Referer" to pageUrl),
                )
            } else {
                null
            }
        }
        val wiring = StoreWiring(transport, postRecords)
        wiring.registry.startPage(pageUrl, pageTitle)

        // The page's fetch hook read the playlist in-page.
        wiring.registry.onMediaBody(
            "https://cdn.example.org/video/master.m3u8",
            masterBody,
            "application/vnd.apple.mpegurl",
        )
        // The hook reports the URL; the intercept record says POST.
        wiring.registry.onDomMedia("https://cdn.example.org/video/master.m3u8", pageTitle, null, "HLS")
        awaitVideos(wiring.registry) { it.size == 1 }

        assertEquals(2, wiring.registry.videos.value[0].variants.size)
        assertEquals("no network GET for a POST-only URL", 0, transport.totalRequests())
    }

    /**
     * P2-VS-12 (map guard test): the same master under two session
     * tokens is one group, probed once.
     */
    @Test
    fun `the same master under two session tokens is one group, probed once`() = runBlocking {
        val transport = VsFakeTransport()
        // The probe fetches the EXACT tokenised URL; the media
        // playlists resolve relative to it (the query drops in URI
        // resolution, as on a real CDN).
        transport.text("https://cdn.example.org/video/master.m3u8?token=A", masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8?token=A"))
        awaitVideos(registry) { it.size == 1 }
        registry.onRequest(request("https://cdn.example.org/video/master.m3u8?token=B"))
        delay(300)

        val videos = registry.videos.value
        assertEquals(1, videos.size)
        assertEquals("https://cdn.example.org/video/master.m3u8", videos[0].groupKey)
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8?token=A"))
        assertEquals(0, transport.requestCount("https://cdn.example.org/video/master.m3u8?token=B"))
    }

    /**
     * P2-VS-12 (other direction): different masters under different
     * tokens still probe separately — the strip is per-path, not
     * global.
     */
    @Test
    fun `different masters under different tokens still probe separately`() = runBlocking {
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8?token=A", masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/other/master.m3u8?token=B", masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/other/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/other/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/other/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)

        registry.onRequest(request("https://cdn.example.org/video/master.m3u8?token=A"))
        registry.onRequest(request("https://cdn.example.org/other/master.m3u8?token=B"))
        awaitVideos(registry) { it.size == 2 }

        assertEquals(2, registry.videos.value.size)
    }

    /**
     * P2-VS-12: `canonicalKey` strips only the token allow-list —
     * other params still distinguish URLs, and the fragment strip
     * is unchanged.
     */
    @Test
    fun `canonicalKey strips session tokens but keeps other params`() {
        val registry = registryWith(VsFakeTransport())
        assertEquals(
            "https://cdn.example.org/v/master.m3u8",
            registry.canonicalKey("https://cdn.example.org/v/master.m3u8?token=A"),
        )
        assertEquals(
            "https://cdn.example.org/v/master.m3u8",
            registry.canonicalKey("https://cdn.example.org/v/master.m3u8?token=A&sig=xyz&exp=123"),
        )
        assertEquals(
            "https://cdn.example.org/v/master.m3u8?lang=en",
            registry.canonicalKey("https://cdn.example.org/v/master.m3u8?lang=en&token=A"),
        )
        assertEquals(
            "https://cdn.example.org/v/master.m3u8?lang=en",
            registry.canonicalKey("https://cdn.example.org/v/master.m3u8?TOKEN=A&lang=en"),
        )
        assertEquals(
            "https://cdn.example.org/v/master.m3u8",
            registry.canonicalKey("https://cdn.example.org/v/master.m3u8?token=A#frag"),
        )
        assertEquals(
            "https://cdn.example.org/v/master.m3u8",
            registry.canonicalKey("https://cdn.example.org/v/master.m3u8#frag"),
        )
    }

    // -- B11 (CP-VS-6) ------------------------------------------------------

    /** Registry + its sniffer as a pair (the host updates both settings; tests must too). */
    private fun registryAndSniffer(
        transport: VsFakeTransport,
        settings: VsCaptureSettings = VsCaptureSettings(),
    ): Pair<VsRegistry, VsSnifferEngine> {
        val sniffer = VsSnifferEngine(transport.client())
        val registry = VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            initialCaptureSettings = settings,
        )
        return registry to sniffer
    }

    @Test
    fun `cacheIFrameUrls OFF makes an iframe intercept fall back to the page URL referer (B11 P1-6)`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val (registry, _) = registryAndSniffer(
            transport,
            VsCaptureSettings(cacheIFrameUrls = false),
        )
        registry.startPage(pageUrl, pageTitle)
        val iframeReferer = "https://embed.example.com/player"
        registry.onRequest(
            VsRequest(
                "https://cdn.example.org/video/master.m3u8",
                mapOf("Referer" to iframeReferer, "Sec-Fetch-Dest" to "iframe"),
                pageUrl,
                pageTitle,
                "VsTest/1.0",
                isSubdocument = true,
            ),
        )
        awaitVideos(registry) { it.size == 1 }

        // The video is still detected — only the referer changes:
        // OFF means "never use iframe context", not "never detect
        // iframe videos". The probe fetch itself carried the page
        // URL, so a referer-gated host sees the page, not the frame.
        val variant = registry.videos.value.single().variants.first()
        assertEquals(pageUrl, variant.referer)
        assertEquals(pageUrl, transport.lastHeaders("https://cdn.example.org/video/master.m3u8")["Referer"])
    }

    @Test
    fun `cacheIFrameUrls ON keeps the iframe Referer on the intercept path (B11 P1-6)`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val (registry, _) = registryAndSniffer(transport)
        registry.startPage(pageUrl, pageTitle)
        val iframeReferer = "https://embed.example.com/player"
        registry.onRequest(
            VsRequest(
                "https://cdn.example.org/video/master.m3u8",
                mapOf("Referer" to iframeReferer, "Sec-Fetch-Dest" to "iframe"),
                pageUrl,
                pageTitle,
                "VsTest/1.0",
                isSubdocument = true,
            ),
        )
        awaitVideos(registry) { it.size == 1 }

        val variant = registry.videos.value.single().variants.first()
        assertEquals(iframeReferer, variant.referer)
        assertEquals(iframeReferer, transport.lastHeaders("https://cdn.example.org/video/master.m3u8")["Referer"])
    }

    @Test
    fun `additional content type added mid-page releases a rejected probe (B11 P1-7)`() = runBlocking {
        val transport = VsFakeTransport()
        val fooUrl = "https://cdn.example.org/video/clip.foo"
        // 100 bytes of an unknown type: too small to list without a
        // confirming MIME, so the first probe drops it as a tiny file.
        transport.text(fooUrl, "x".repeat(100), "application/x-foo")
        val (registry, sniffer) = registryAndSniffer(transport)
        registry.startPage(pageUrl, pageTitle)

        // Reported with a VIDEO hint (a <video src> report) — claimed
        // and probed, but the probe finds nothing listable.
        registry.onDomMedia(fooUrl, pageTitle, null, "VIDEO", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        withTimeout(5_000L) {
            while (transport.requestCount(fooUrl) == 0) delay(10)
        }
        delay(200)
        assertTrue("the rejected probe must list nothing", registry.videos.value.isEmpty())
        assertEquals(1, transport.requestCount(fooUrl))

        // The site opts into the additional content type — the
        // rejected key is released and the re-report re-probes once.
        val settings = VsCaptureSettings(
            additionalResourceSniffing = true,
            additionalContentTypes = listOf("application/x-foo"),
        )
        sniffer.updateCaptureSettings(settings)
        registry.updateCaptureSettings(settings)
        registry.onDomMedia(fooUrl, pageTitle, null, "VIDEO", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        awaitVideos(registry) { it.size == 1 }
        assertEquals(fooUrl, registry.videos.value.single().variants.single().url)
        assertEquals("exactly one re-probe after the settings change", 2, transport.requestCount(fooUrl))
    }

    @Test
    fun `additional lists changing does not re-probe a published video (B11 P1-7 scope)`() = runBlocking {
        val transport = VsFakeTransport()
        registerHls(transport)
        val (registry, sniffer) = registryAndSniffer(transport)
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
        assertEquals(1, transport.requestCount("https://cdn.example.org/video/master.m3u8"))

        val settings = VsCaptureSettings(
            additionalResourceSniffing = true,
            additionalFileExtensions = listOf("foo"),
        )
        sniffer.updateCaptureSettings(settings)
        registry.updateCaptureSettings(settings)
        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8",
            pageTitle,
            null,
            "HLS",
            pageUrl = pageUrl,
            userAgent = "VsTest/1.0",
        )
        delay(200)
        assertEquals(1, registry.videos.value.size)
        assertEquals(
            "a published video must not be re-probed",
            1,
            transport.requestCount("https://cdn.example.org/video/master.m3u8"),
        )
    }

    // -- B18 (CP-VS-7, P2-VS-1): per-video titles -----------------------------

    @Test
    fun `three videos with distinct video titles get three distinct picker titles (B18 P2-VS-1)`() = runBlocking {
        val transport = VsFakeTransport()
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)
        val titles = listOf("Episode One", "Episode Two", "Episode Three")
        titles.forEachIndexed { index, title ->
            val url = "https://cdn.example.org/video/ep${index + 1}.mp4"
            transport.bytes(url, mp4FileBytes(), "video/mp4")
            registry.onDomMedia(url, title, null, "MP4", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        }
        awaitVideos(registry) { it.size == 3 }

        // Before B18 every row showed the page title ("Ertugrul
        // Ghazi Season 1") three times — the DOM reports carried
        // the per-video title and the probe discarded it.
        val shown = registry.videos.value.map { it.title }.sorted()
        assertEquals(titles.sorted(), shown)
    }

    @Test
    fun `a later DOM report upgrades the published title to the per-video title (B18 P2-VS-1)`() = runBlocking {
        val transport = VsFakeTransport()
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)
        val url = "https://cdn.example.org/video/clip.mp4"
        transport.bytes(url, mp4FileBytes(), "video/mp4")
        // The intercept wins the race and reports the page title.
        registry.onRequest(request(url))
        awaitVideos(registry) { it.size == 1 && it[0].title == pageTitle }
        // The DOM scan (which runs later) knows the video's own title.
        registry.onDomMedia(url, "Episode One", null, "MP4", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        awaitVideos(registry) { it.size == 1 && it[0].title == "Episode One" }

        assertEquals("Episode One", registry.videos.value.single().title)
        assertEquals("Episode One", registry.videos.value.single().variants.single().title)
    }

    @Test
    fun `a DOM report arriving while the probe is in flight retitles the merge (B18 P2-VS-1)`() = runBlocking {
        val transport = VsFakeTransport()
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)
        val url = "https://cdn.example.org/video/clip.mp4"
        transport.bytes(url, mp4FileBytes(), "video/mp4")
        registry.onRequest(request(url))
        // No await: the probe is still in flight, so the title is
        // stashed and applied when the probe merges (or upgrades
        // the group directly if the merge already landed).
        registry.onDomMedia(url, "Episode One", null, "MP4", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        awaitVideos(registry) { it.size == 1 && it[0].title == "Episode One" }

        assertEquals("Episode One", registry.videos.value.single().title)
    }

    @Test
    fun `a DOM report carrying the page title never retitles a per-video title (B18 P2-VS-1)`() = runBlocking {
        val transport = VsFakeTransport()
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)
        val url = "https://cdn.example.org/video/clip.mp4"
        transport.bytes(url, mp4FileBytes(), "video/mp4")
        registry.onDomMedia(url, "Episode One", null, "MP4", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        awaitVideos(registry) { it.size == 1 && it[0].title == "Episode One" }
        // A second report with the page title (the intercept's view)
        // must not drag the row back to the page title.
        registry.onDomMedia(url, pageTitle, null, "MP4", pageUrl = pageUrl, userAgent = "VsTest/1.0")
        delay(200)

        assertEquals("Episode One", registry.videos.value.single().title)
    }

    // -- B18 (CP-VS-7, P2-VS-3): probe-time liveness ---------------------------

    @Test
    fun `a live HLS probe marks every variant live and a VOD probe marks none (B18 P2-VS-3)`() = runBlocking {
        val liveMedia = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg0.ts
            #EXTINF:10.0,
            seg1.ts
        """.trimIndent()
        val transport = VsFakeTransport()
        transport.text("https://cdn.example.org/video/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        // The sample is the FIRST variant's media playlist (480p):
        // live here means the whole event is live.
        transport.text("https://cdn.example.org/video/480p/index.m3u8", liveMedia, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/tracks-v1a1/mono.m3u8", audioPlaylist, "application/vnd.apple.mpegurl")
        val registry = registryWith(transport)
        registry.startPage(pageUrl, pageTitle)
        registry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(registry) { it.size == 1 }

        val live = registry.videos.value.single()
        assertEquals(2, live.variants.size)
        assertTrue(live.variants.all { it.isLive })

        // The VOD control: the same master with #EXT-X-ENDLIST
        // everywhere resolves with no live flag at all.
        val vodTransport = VsFakeTransport()
        registerHls(vodTransport)
        val vodRegistry = registryWith(vodTransport)
        vodRegistry.startPage(pageUrl, pageTitle)
        vodRegistry.onRequest(request("https://cdn.example.org/video/master.m3u8"))
        awaitVideos(vodRegistry) { it.size == 1 }
        assertTrue(vodRegistry.videos.value.single().variants.none { it.isLive })
    }
}
