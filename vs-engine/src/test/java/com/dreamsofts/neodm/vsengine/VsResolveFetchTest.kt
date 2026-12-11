package com.dreamsofts.neodm.vsengine

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lane G1 regression tests — the build-11 phone verdict (2026-12-11):
 * VS Engine found videos but every resolve failed with the generic
 * "Unable to fetch HLS playlist" (7× in the phone log: 6× on
 * play.niazitv.pk, 1× on video.twimg.com).
 *
 * Root causes, each covered here:
 * 1. Redirects were never followed — the probe client has
 *    `followRedirects(false)` and `fetchText` had no redirect loop, so
 *    a variant playlist behind a 302 (streaming CDNs 302 variant/media
 *    playlists to signed edge URLs) always failed.
 * 2. DOM-detected streams carried no Referer / UA, so referer-gated
 *    hosts 403'd them.
 * 3. Failures carried no reason (status / exception / host).
 * 4. No in-page fallback existed when the direct fetch was refused.
 *
 * All tests run against the in-memory fake transport — no network.
 */
class VsResolveFetchTest {

    private val pageUrl = "https://play.example.org/watch/ep1"
    private val tabUa = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/158.0.0.0 Mobile Safari/537.36"

    private val mediaPlaylist = """
        #EXTM3U
        #EXT-X-TARGETDURATION:10
        #EXTINF:10.0,
        seg0.ts
        #EXTINF:10.0,
        seg1.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun resolver(transport: VsFakeTransport, pageFetcher: VsPageFetcher = VsPageFetcher.NONE): VsResolver {
        val sniffer = VsSnifferEngine(transport.client(), pageFetcher = pageFetcher)
        return VsResolver(sniffer)
    }

    private fun stream(url: String, extra: VsStream.() -> VsStream = { this }) =
        VsStream(url = url, format = VsFormat.HLS, title = "Test Video").extra()

    @Test
    fun `HLS variant behind a 302 redirect resolves`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/hls/720p.m3u8
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        // The variant playlist 302-redirects to a signed edge URL — the
        // exact build-11 failure (the old fetch returned null here).
        transport.redirect(
            "https://cdn.example.org/hls/720p.m3u8",
            "https://edge.example.org/hls/720p.m3u8",
            status = 302,
        )
        transport.text("https://edge.example.org/hls/720p.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8"),
        ).getOrThrow()

        assertEquals(VsTransferKind.PLAYLIST, resolved.transferKind)
        assertEquals(2, resolved.segments.size)
        // Segments resolve against the FINAL (edge) URL, not the
        // requested variant URL — the media lives on the edge host.
        assertEquals("https://edge.example.org/hls/seg0.ts", resolved.segments[0].url)
        assertEquals("https://edge.example.org/hls/seg1.ts", resolved.segments[1].url)
        assertEquals(1, transport.requestCount("https://edge.example.org/hls/720p.m3u8"))
    }

    @Test
    fun `cross-host redirect strips Cookie and Authorization`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/hls/720p.m3u8
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        transport.redirect(
            "https://cdn.example.org/hls/720p.m3u8",
            "https://edge.example.org/hls/720p.m3u8",
            status = 302,
        )
        transport.text("https://edge.example.org/hls/720p.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")

        resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8") {
                copy(
                    cookie = "session=abc",
                    extraHeaders = mapOf("Authorization" to "Bearer xyz"),
                )
            },
        ).getOrThrow()

        // The first hop carried the session (same host as the master).
        assertEquals("session=abc", transport.lastHeaders("https://cdn.example.org/hls/720p.m3u8")["Cookie"])
        assertEquals("Bearer xyz", transport.lastHeaders("https://cdn.example.org/hls/720p.m3u8")["Authorization"])
        // The cross-host hop must NOT leak it to the edge host.
        assertFalse(transport.lastHeaders("https://edge.example.org/hls/720p.m3u8").containsKey("Cookie"))
        assertFalse(transport.lastHeaders("https://edge.example.org/hls/720p.m3u8").containsKey("Authorization"))
    }

    @Test
    fun `redirect loop fails with a redirect reason`() = runBlocking {
        val transport = VsFakeTransport()
        transport.redirect("https://cdn.example.org/hls/a.m3u8", "https://cdn.example.org/hls/b.m3u8", 302)
        transport.redirect("https://cdn.example.org/hls/b.m3u8", "https://cdn.example.org/hls/a.m3u8", 302)

        val result = resolver(transport).resolve(stream("https://cdn.example.org/hls/a.m3u8"))

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("expected a redirect reason in: $message", message.contains("redirect", ignoreCase = true))
    }

    @Test
    fun `page fallback fetches the playlist when the direct fetch is refused`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/hls/720p.m3u8
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        // The direct fetch is refused (403) — the old code failed here.
        transport.errorStatus("https://cdn.example.org/hls/720p.m3u8", 403)
        val pageFetchCalls = AtomicInteger(0)
        val pageFetcher = VsPageFetcher { url ->
            pageFetchCalls.incrementAndGet()
            if (url == "https://cdn.example.org/hls/720p.m3u8") mediaPlaylist else null
        }

        val resolved = resolver(transport, pageFetcher).resolve(
            stream("https://cdn.example.org/hls/master.m3u8"),
        ).getOrThrow()

        assertEquals(2, resolved.segments.size)
        assertEquals("https://cdn.example.org/hls/seg0.ts", resolved.segments[0].url)
        // The in-page fetch ran ONLY for the refused variant — the master
        // fetched directly, so the fallback was never tried for it.
        assertEquals(1, pageFetchCalls.get())
    }

    @Test
    fun `HLS playlist requiring Referer resolves when the stream carries it`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/hls/720p.m3u8
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        // Referer-gated playlist: 200 only when the request carries the
        // page URL as Referer, 403 otherwise.
        transport.respond("https://cdn.example.org/hls/720p.m3u8") { request ->
            if (request.header("Referer") == pageUrl) {
                transport.okResponse(request, mediaPlaylist, "application/vnd.apple.mpegurl")
            } else {
                transport.errorResponse(request, 403, "forbidden")
            }
        }

        // With the page Referer, it resolves.
        val withReferer = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8") { copy(referer = pageUrl) },
        )
        assertTrue(withReferer.isSuccess)
        assertEquals(2, withReferer.getOrThrow().segments.size)

        // Without it, it fails — and the failure names the status.
        val withoutReferer = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8"),
        )
        assertTrue(withoutReferer.isFailure)
        val message = withoutReferer.exceptionOrNull()?.message.orEmpty()
        assertTrue("expected HTTP 403 in: $message", message.contains("HTTP 403"))
    }

    @Test
    fun `resolve failure names the HTTP status and host, never the token`() = runBlocking {
        val transport = VsFakeTransport()
        // Unregistered URL -> the fake answers 404.
        val result = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8?token=secret123"),
        )

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("expected HTTP 404 in: $message", message.contains("HTTP 404"))
        assertTrue("expected the host in: $message", message.contains("cdn.example.org"))
        assertFalse("the session token must never leak into the log: $message", message.contains("secret123"))
        assertFalse("the query must never leak into the log: $message", message.contains("token="))
    }

    @Test
    fun `DOM-reported streams carry the page referer and UA`() = runBlocking {
        val transport = VsFakeTransport()
        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480
            480p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
            1080p/index.m3u8
        """.trimIndent()
        transport.text("https://cdn.example.org/video/master.m3u8", masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/480p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/video/1080p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")

        val sniffer = VsSnifferEngine(transport.client())
        val registry = VsRegistry(sniffer, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        registry.startPage(pageUrl, "Test Video")

        // The host passes the tab URL + tab UA (Lane G1) — before the
        // fix these were "" and the probe carried no Referer and
        // OkHttp's default User-Agent.
        registry.onDomMedia(
            "https://cdn.example.org/video/master.m3u8",
            "Test Video",
            null,
            "HLS",
            pageUrl = pageUrl,
            userAgent = tabUa,
        )
        withTimeout(5_000L) {
            while (registry.videos.value.isEmpty()) delay(10)
        }

        val video = registry.videos.value.single()
        val variant = video.variants.first()
        assertEquals(pageUrl, variant.referer)
        assertEquals(tabUa, variant.userAgent)
        assertEquals(pageUrl, transport.lastHeaders("https://cdn.example.org/video/master.m3u8")["Referer"])
        assertEquals(tabUa, transport.lastHeaders("https://cdn.example.org/video/master.m3u8")["User-Agent"])
    }
}
