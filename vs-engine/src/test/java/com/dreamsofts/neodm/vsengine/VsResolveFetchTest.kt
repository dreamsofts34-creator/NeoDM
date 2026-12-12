package com.dreamsofts.neodm.vsengine

import java.io.IOException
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
            // B11 (CP-VS-6, P1-4): the page fetcher returns the body
            // with its final URL — no redirect in-page here, so the
            // final URL is the requested one.
            if (url == "https://cdn.example.org/hls/720p.m3u8") {
                PageFetchResult(mediaPlaylist, url)
            } else {
                null
            }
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
    fun `page fallback behind a redirect resolves relative segment URLs against the FINAL host (B11 P1-4)`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/hls/720p.m3u8
        """.trimIndent()
        transport.text("https://cdn.example.org/hls/master.m3u8", master, "application/vnd.apple.mpegurl")
        // The direct fetch is refused (403), so the in-page fallback
        // runs — and the page's own fetch followed a redirect to a
        // signed edge host before returning the body.
        transport.errorStatus("https://cdn.example.org/hls/720p.m3u8", 403)
        val pageFetcher = VsPageFetcher { url ->
            if (url == "https://cdn.example.org/hls/720p.m3u8") {
                PageFetchResult(mediaPlaylist, "https://edge.example.org/hls/720p.m3u8")
            } else {
                null
            }
        }

        val resolved = resolver(transport, pageFetcher).resolve(
            stream("https://cdn.example.org/hls/master.m3u8"),
        ).getOrThrow()

        assertEquals(2, resolved.segments.size)
        // Segments resolve against the FINAL (edge) URL the page
        // fetch actually landed on — not the requested variant URL.
        // Before B11 the fallback returned the requested URL here
        // and both segments 404'd on the wrong host.
        assertEquals("https://edge.example.org/hls/seg0.ts", resolved.segments[0].url)
        assertEquals("https://edge.example.org/hls/seg1.ts", resolved.segments[1].url)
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
    fun `HLS playlist 403s with the page Referer, resolves on retry without it`() = runBlocking {
        val transport = VsFakeTransport()
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example.org/hls/720p.m3u8
        """.trimIndent()
        // Anti-hotlink host (build-14 phone verdict: twimg): 403 when
        // a Referer is present, 200 otherwise — the exact niazitv
        // failure, where the resolver sent the page URL as Referer
        // and 403'd 3x with no retry.
        transport.respond("https://cdn.example.org/hls/master.m3u8") { request ->
            if (request.header("Referer").isNullOrBlank()) {
                transport.okResponse(request, master, "application/vnd.apple.mpegurl")
            } else {
                transport.errorResponse(request, 403, "forbidden")
            }
        }
        transport.text("https://cdn.example.org/hls/720p.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")

        val resolved = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8") {
                copy(referer = pageUrl, cookie = "session=abc")
            },
        ).getOrThrow()

        assertEquals(2, resolved.segments.size)
        // Exactly one 403 + one 200 on the master: the first attempt
        // carried the poison Referer, the retry carried none.
        assertEquals(2, transport.requestCount("https://cdn.example.org/hls/master.m3u8"))
        assertFalse(
            transport.lastHeaders("https://cdn.example.org/hls/master.m3u8").containsKey("Referer"),
        )
        assertFalse(
            transport.lastHeaders("https://cdn.example.org/hls/master.m3u8").containsKey("Cookie"),
        )
    }

    @Test
    fun `HLS resolve still fails honestly when the retry also 403s`() = runBlocking {
        val transport = VsFakeTransport()
        // Unconditional 403: the retry must not mask the original
        // failure, and the error must name the status + host.
        // (The error is registered for the exact requested URL,
        // query included — the fake matches URLs exactly.)
        transport.errorStatus("https://cdn.example.org/hls/master.m3u8?token=secret123", 403)

        val result = resolver(transport).resolve(
            stream("https://cdn.example.org/hls/master.m3u8?token=secret123") {
                copy(referer = pageUrl)
            },
        )

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("expected HTTP 403 in: $message", message.contains("HTTP 403"))
        assertTrue("expected the host in: $message", message.contains("cdn.example.org"))
        assertFalse("the session token must never leak into the log: $message", message.contains("secret123"))
        // First attempt + one retry, no more. The fake keys request
        // counts by the EXACT requested URL (query included) — the
        // resolver requests the token URL, so that is what is counted.
        assertEquals(2, transport.requestCount("https://cdn.example.org/hls/master.m3u8?token=secret123"))
    }

    @Test
    fun `fMP4 init segment is not listed as a DIRECT download`() = runBlocking {
        val transport = VsFakeTransport()
        // Twitter's #EXT-X-MAP init segment (build-14 phone verdict):
        // 838 bytes, ftyp + moov (mvex) and NO mdat/moof — zero
        // media samples. The probe used to list it as a DIRECT MP4
        // and the engine "downloaded" an unplayable file.
        transport.bytes(
            "https://video.twimg.com/amplify_video/1/vid/avc1/0/0/480x270/init.mp4",
            fakeInitSegmentBytes(838),
            "video/mp4",
        )

        val sniffer = VsSnifferEngine(transport.client())
        val streams = sniffer.probeUrl(
            url = "https://video.twimg.com/amplify_video/1/vid/avc1/0/0/480x270/init.mp4",
            pageTitle = "Test Video",
            pageUrl = pageUrl,
            userAgent = tabUa,
            isHighConfidence = true,
        )

        assertTrue("an init segment must never be offered as a download", streams.isEmpty())
    }

    @Test
    fun `real small MP4 with media data is still listed`() = runBlocking {
        val transport = VsFakeTransport()
        // Same size class, but a real file: ftyp + mdat, no mvex —
        // the init-segment guard must not eat real media.
        transport.bytes(
            "https://cdn.example.org/video/clip.mp4",
            fakeMp4WithMediaBytes(500),
            "video/mp4",
        )

        val sniffer = VsSnifferEngine(transport.client())
        val streams = sniffer.probeUrl(
            url = "https://cdn.example.org/video/clip.mp4",
            pageTitle = "Test Video",
            pageUrl = pageUrl,
            userAgent = tabUa,
            isHighConfidence = true,
        )

        assertEquals(1, streams.size)
        assertEquals(VsFormat.MP4, streams[0].format)
    }

    // ---- B22: one transient-IOException retry on the probe fetch ----

    @Test
    fun `probe fetch retries once after a transient IOException (B22)`() = runBlocking {
        // Phone log 2026-12-12 08:19:44-45: two probe fetches died
        // with failed-IOException on cellular, then the same host
        // answered. One bounded retry before the in-page fallback.
        val transport = VsFakeTransport()
        val url = "https://cdn.example.org/hls/master.m3u8"
        transport.respond(url) { request ->
            if (transport.requestCount(url) == 1) {
                throw IOException("Connection reset")
            }
            transport.okResponse(request, mediaPlaylist, "application/vnd.apple.mpegurl")
        }
        val lines = mutableListOf<String>()
        val sniffer = VsSnifferEngine(
            transport.client(),
            diagnostics = VsDiagnostics { lines += it },
        )
        val result = sniffer.fetchText(url, pageUrl, tabUa, "", emptyMap())
        assertTrue(result is VsFetchResult.Ok)
        assertEquals(mediaPlaylist, (result as VsFetchResult.Ok).body)
        assertEquals(2, transport.requestCount(url))
        // The retry decision is logged, host only — never the URL.
        assertTrue(lines.any { it == "VS fetch host=cdn.example.org retry=transient-io" })
    }

    @Test
    fun `probe fetch IOException twice still reaches the in-page fallback (B22)`() = runBlocking {
        val transport = VsFakeTransport()
        val url = "https://cdn.example.org/hls/master.m3u8"
        transport.respond(url) { throw IOException("Connection reset") }
        val pageFetchCalls = AtomicInteger(0)
        val sniffer = VsSnifferEngine(
            transport.client(),
            pageFetcher = VsPageFetcher { fetchedUrl ->
                pageFetchCalls.incrementAndGet()
                PageFetchResult(mediaPlaylist, fetchedUrl)
            },
        )
        val result = sniffer.fetchText(url, pageUrl, tabUa, "", emptyMap())
        assertTrue(result is VsFetchResult.Ok)
        // Exactly one retry (2 direct attempts), then the fallback.
        assertEquals(2, transport.requestCount(url))
        assertEquals(1, pageFetchCalls.get())
    }

    @Test
    fun `probe fetch IOException twice without fallback fails honestly (B22)`() = runBlocking {
        val transport = VsFakeTransport()
        val url = "https://cdn.example.org/hls/master.m3u8"
        transport.respond(url) { throw IOException("Connection reset") }
        val sniffer = VsSnifferEngine(transport.client())
        val result = sniffer.fetchText(url, pageUrl, tabUa, "", emptyMap())
        assertTrue(result is VsFetchResult.Failed)
        assertTrue((result as VsFetchResult.Failed).error is IOException)
        assertEquals(2, transport.requestCount(url))
    }

    @Test
    fun `probe fetch HTTP status never retries (B22)`() = runBlocking {
        // A status is an answer, not a transient — 404 stays one
        // attempt (the 403 strip-retry is the one status exception,
        // covered above).
        val transport = VsFakeTransport()
        val url = "https://cdn.example.org/hls/missing.m3u8"
        transport.errorStatus(url, 404)
        val sniffer = VsSnifferEngine(transport.client())
        val result = sniffer.fetchText(url, pageUrl, tabUa, "", emptyMap())
        assertEquals(VsFetchResult.Http(404), result)
        assertEquals(1, transport.requestCount(url))
    }

    @Test
    fun `probe fetch with network disallowed never touches the network (B22 B3)`() = runBlocking {
        // B3: a non-GET URL is store-only — the retry must not
        // become a back door onto the network.
        val transport = VsFakeTransport()
        val url = "https://cdn.example.org/hls/master.m3u8"
        transport.text(url, mediaPlaylist, "application/vnd.apple.mpegurl")
        val pageFetchCalls = AtomicInteger(0)
        val sniffer = VsSnifferEngine(
            transport.client(),
            pageFetcher = VsPageFetcher {
                pageFetchCalls.incrementAndGet()
                PageFetchResult(mediaPlaylist, it)
            },
        )
        val result = sniffer.fetchText(
            url, pageUrl, tabUa, "", emptyMap(), networkAllowed = false,
        )
        assertTrue(result is VsFetchResult.Failed)
        assertEquals(0, transport.requestCount(url))
        assertEquals(0, pageFetchCalls.get())
    }

    /** ftyp + moov(mvex), no mdat/moof — the shape of an fMP4 init segment. */
    private fun fakeInitSegmentBytes(size: Int): ByteArray {
        val bytes = ByteArray(size)
        // ftyp box at offset 0: size(4) + "ftyp" + brand "isom".
        bytes[4] = 'f'.code.toByte(); bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte(); bytes[7] = 'p'.code.toByte()
        bytes[8] = 'i'.code.toByte(); bytes[9] = 's'.code.toByte()
        bytes[10] = 'o'.code.toByte(); bytes[11] = 'm'.code.toByte()
        // moov box with an mvex box inside (offset 32).
        bytes[32] = 'm'.code.toByte(); bytes[33] = 'v'.code.toByte()
        bytes[34] = 'e'.code.toByte(); bytes[35] = 'x'.code.toByte()
        return bytes
    }

    /** ftyp + mdat, no mvex — a real (if tiny) MP4 with media data. */
    private fun fakeMp4WithMediaBytes(size: Int): ByteArray {
        val bytes = ByteArray(size)
        bytes[4] = 'f'.code.toByte(); bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte(); bytes[7] = 'p'.code.toByte()
        bytes[8] = 'i'.code.toByte(); bytes[9] = 's'.code.toByte()
        bytes[10] = 'o'.code.toByte(); bytes[11] = 'm'.code.toByte()
        bytes[32] = 'm'.code.toByte(); bytes[33] = 'd'.code.toByte()
        bytes[34] = 'a'.code.toByte(); bytes[35] = 't'.code.toByte()
        return bytes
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
