package com.dreamsofts.neodm.vsengine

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
 * Step 4 regression tests (VS universal): fetch/XHR capture WITH
 * the body (1DM §3.1/§5.2 `handleM3u8Url(..., body, ...)`).
 *
 * The page's hooks read the playlist in-page, so the resolver
 * must never re-fetch it from native code — on hosts that 403
 * the native client (twimg + the niazitv Referer), the captured
 * body is the ONLY way the resolve succeeds.
 *
 * All tests run against the in-memory fake transport — no network.
 */
class VsMediaBodyCaptureTest {

    private val pageUrl = "https://play.example.org/watch/ep1"
    private val masterUrl = "https://cdn.example.org/hls/master.m3u8"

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
    private class Wiring(transport: VsFakeTransport) {
        val store = InMemoryVsMediaBodyStore()
        val sniffer = VsSnifferEngine(transport.client(), mediaBodyStore = store)
        val registry = VsRegistry(
            sniffer,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            mediaBodyStore = store,
        )
        val resolver = VsResolver(sniffer)
    }

    @Test
    fun `captured playlist body resolves without a network fetch`() = runBlocking {
        val transport = VsFakeTransport()
        // The transport refuses EVERYTHING (the native client would
        // 403 here — the exact niazitv case).
        transport.errorStatus(masterUrl, 403)
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, "Test Video")

        // The page's fetch hook read the playlist in-page.
        wiring.registry.onMediaBody(masterUrl, mediaPlaylist, "application/vnd.apple.mpegurl")

        val resolved = wiring.resolver.resolve(
            VsStream(url = masterUrl, format = VsFormat.HLS, title = "Test Video"),
        ).getOrThrow()

        assertEquals(VsTransferKind.PLAYLIST, resolved.transferKind)
        assertEquals(2, resolved.segments.size)
        assertEquals("https://cdn.example.org/hls/seg0.ts", resolved.segments[0].url)
        assertEquals("https://cdn.example.org/hls/seg1.ts", resolved.segments[1].url)
        // Zero network requests: the body came from the page.
        assertEquals(0, transport.totalRequests())
    }

    @Test
    fun `body larger than one chunk is captured whole`() = runBlocking {
        val transport = VsFakeTransport()
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, "Test Video")

        // 3,000 segments (~75 KB) — far past a single reader chunk
        // (the old hook read only the first chunk, then cancelled).
        val bigPlaylist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:10")
            repeat(3_000) { i ->
                appendLine("#EXTINF:10.0,")
                appendLine("seg$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        wiring.registry.onMediaBody(masterUrl, bigPlaylist, "application/vnd.apple.mpegurl")

        val resolved = wiring.resolver.resolve(
            VsStream(url = masterUrl, format = VsFormat.HLS, title = "Test Video"),
        ).getOrThrow()

        assertEquals(3_000, resolved.segments.size)
        assertEquals("https://cdn.example.org/hls/seg2999.ts", resolved.segments.last().url)
        assertEquals(0, transport.totalRequests())
    }

    @Test
    fun `body over the cap is truncated to the cap`() {
        val store = InMemoryVsMediaBodyStore()
        val bigBody = "#EXTM3U\n" + "x".repeat(3_000_000)
        store.store(masterUrl, bigBody)

        val stored = store.bodyFor(masterUrl)
        assertEquals(VsMediaBodyStore.MAX_BODY_CHARS, stored?.length)
        assertTrue(stored!!.startsWith("#EXTM3U"))
    }

    @Test
    fun `small JSON body yields its embedded media URLs`() = runBlocking {
        val transport = VsFakeTransport()
        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            720p/index.m3u8
        """.trimIndent()
        transport.text(masterUrl, masterBody, "application/vnd.apple.mpegurl")
        transport.text("https://cdn.example.org/hls/720p/index.m3u8", mediaPlaylist, "application/vnd.apple.mpegurl")
        val wiring = Wiring(transport)
        wiring.registry.startPage(pageUrl, "Test Video")

        // A player config JSON with the playlist URL embedded —
        // including JSON's escaped slashes (raw response text).
        val json = """{"title":"Test","sources":[{"file":"https:\/\/cdn.example.org\/hls\/master.m3u8"}]}"""
        wiring.registry.onMediaBody("https://play.example.org/api/config", json, "application/json")

        withTimeout(5_000L) {
            while (wiring.registry.videos.value.isEmpty()) delay(10)
        }
        assertEquals(1, wiring.registry.videos.value.size)
        assertEquals(1, wiring.registry.videos.value.single().variants.size)
    }

    @Test
    fun `non-manifest bodies are not stored`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, "Test Video")

        wiring.registry.onMediaBody("https://play.example.org/page", "<html><body>hello</body></html>", "text/html")
        wiring.registry.onMediaBody("https://play.example.org/data", "just some text", "text/plain")
        // A JSON body over the small-body cap is not stored either.
        wiring.registry.onMediaBody(
            "https://play.example.org/big.json",
            "{" + "x".repeat(300_000) + "}",
            "application/json",
        )

        assertNull(wiring.store.bodyFor("https://play.example.org/page"))
        assertNull(wiring.store.bodyFor("https://play.example.org/data"))
        assertNull(wiring.store.bodyFor("https://play.example.org/big.json"))
    }

    @Test
    fun `captured bodies are cleared on a new page`() = runBlocking {
        val wiring = Wiring(VsFakeTransport())
        wiring.registry.startPage(pageUrl, "Test Video")
        wiring.registry.onMediaBody(masterUrl, mediaPlaylist, "application/vnd.apple.mpegurl")
        assertEquals(mediaPlaylist, wiring.store.bodyFor(masterUrl))

        wiring.registry.startPage("https://play.example.org/watch/ep2", "Test Video 2")
        assertNull(wiring.store.bodyFor(masterUrl))
    }
}
