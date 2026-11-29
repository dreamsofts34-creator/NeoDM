package com.dreamsofts.neodm.harness

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * One contract test per scenario (T014/T023/T035): each scenario's wire
 * behavior asserted against its `harness/SCENARIOS.md` entry (status,
 * headers, body bytes, Range semantics). Real server, real HTTP — no mock
 * data. Every test gets a fresh harness instance (see [HarnessTestBase]).
 */
class ScenarioContractTest : HarnessTestBase() {

    private val size = 10L * 1024 * 1024

    private fun get(path: String, client: OkHttpClient = httpClient): okhttp3.Response =
        client.newCall(Request.Builder().url(httpUrl(path)).build()).execute()

    private fun getWith(
        url: String,
        client: OkHttpClient,
        range: String? = null,
        ifRange: String? = null,
        acceptEncoding: String? = null,
    ): okhttp3.Response {
        val builder = Request.Builder().url(url)
        if (range != null) builder.header("Range", range)
        if (ifRange != null) builder.header("If-Range", ifRange)
        if (acceptEncoding != null) builder.header("Accept-Encoding", acceptEncoding)
        return client.newCall(builder.build()).execute()
    }

    private fun extractJsonString(body: String, key: String): String? {
        val match = Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(body)
        return match?.groupValues?.get(1)
    }

    // ---- User Story 1: range-ok (T014) ----

    @Test
    fun `range-ok full download hash matches the generator value`() {
        get("/range-ok/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    @Test
    fun `range-ok valid Range answers 206 with Content-Range`() {
        getWith(httpUrl("/range-ok/file.bin"), httpClient, range = "bytes=0-99").use { response ->
            assertEquals(206, response.code)
            assertEquals("bytes 0-99/10485760", response.header("Content-Range"))
            assertEquals("bytes", response.header("Accept-Ranges"))
            assertEquals("\"10485760-1\"", response.header("ETag"))
            val body = response.body.bytes()
            assertEquals(100, body.size)
            assertEquals(0.toByte(), body[0])
            assertEquals(99.toByte(), body[99])
        }
    }

    @Test
    fun `range-ok missing file answers 404 file_not_found`() {
        get("/range-ok/nope.bin").use { response ->
            assertEquals(404, response.code)
            assertTrue(response.body.string().contains("\"file_not_found\""))
        }
    }

    @Test
    fun `unknown scenario answers 404 unknown_scenario and never falls back to clean behavior`() {
        get("/no-such-scenario/file.bin").use { response ->
            assertEquals(404, response.code)
            val body = response.body.string()
            assertTrue(body.contains("\"unknown_scenario\""))
            assertTrue(body.contains("range-ok"))
        }
    }

    @Test
    fun `path with no scenario answers 404`() {
        get("/file.bin").use { response ->
            assertEquals(404, response.code)
        }
    }

    @Test
    fun `unknown __harness path answers 404 unknown_harness_endpoint`() {
        get("/__harness/nope").use { response ->
            assertEquals(404, response.code)
            assertTrue(response.body.string().contains("\"unknown_harness_endpoint\""))
        }
    }

    // ---- User Story 3: remaining scenarios (T023) ----

    @Test
    fun `no-range always answers 200 and ignores Range`() {
        getWith(httpUrl("/no-range/file.bin"), httpClient, range = "bytes=0-99").use { response ->
            assertEquals(200, response.code)
            assertEquals("none", response.header("Accept-Ranges"))
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    @Test
    fun `slow throttles the download and still completes with the right bytes`() {
        val started = System.nanoTime()
        getWith(httpUrl("/slow/file.bin"), httpClient, range = "bytes=0-65535").use { response ->
            assertEquals(206, response.code)
            val body = response.body.bytes()
            assertEquals(65536, body.size)
            assertEquals(DeterministicBytes.sha256(65536, 1), sha256Hex(body))
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        // 64 KiB at 256 KiB/s takes 250 ms; allow 50 ms of scheduling slop.
        assertTrue("slow download took $elapsedMs ms, expected >= 200 ms", elapsedMs >= 200)
    }

    @Test
    fun `dropped-connection serves partial bytes with no Content-Length`() {
        get("/dropped-connection/file.bin").use { response ->
            assertEquals(200, response.code)
            assertNull(response.header("Content-Length"))
            val bytesServed = try {
                response.body.bytes().size.toLong()
            } catch (_: IOException) {
                // Abrupt EOF mid-body is the drop: the client sees the
                // connection end before the body is complete.
                -1L
            }
            val logged = awaitLogEntries(1)
                .filter { it.scenario == "dropped-connection" }
            assertEquals(1, logged.size)
            assertEquals(5242880L, logged.single().bytesServed)
            if (bytesServed >= 0) assertEquals(5242880L, bytesServed)
        }
    }

    @Test
    fun `reset-connection makes the client observe a reset and logs partial bytes`() {
        // Per spike S-2: the client must see `Connection reset`, not a
        // clean EOF. CI is the verifier for the reflective RST path.
        get("/reset-connection/file.bin").use { response ->
            assertEquals(200, response.code)
            try {
                response.body.bytes()
                fail("expected the reset-connection body read to fail with a reset")
            } catch (e: IOException) {
                assertTrue(
                    "expected a reset, got: ${e.message}",
                    e.message?.contains("reset", ignoreCase = true) == true,
                )
            }
            val logged = awaitLogEntries(1)
                .filter { it.scenario == "reset-connection" }
            assertEquals(1, logged.size)
            assertEquals(5242880L, logged.single().bytesServed)
        }
    }

    @Test
    fun `mid-download-change flips ETag and content together at the fault offset`() {
        val first = get("/mid-download-change/file.bin").use { response ->
            assertEquals(200, response.code)
            val etag = response.header("ETag")
            val body = response.body.bytes()
            assertEquals("\"10485760-1\"", etag)
            assertEquals(0.toByte(), body[0])
            body
        }
        get("/mid-download-change/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals("\"10485760-2\"", response.header("ETag"))
            val body = response.body.bytes()
            assertEquals(1.toByte(), body[0])
            assertNotEquals(sha256Hex(first), sha256Hex(body))
        }
        // A stale If-Range after the flip serves the full new generation.
        getWith(
            httpUrl("/mid-download-change/file.bin"), httpClient,
            range = "bytes=0-99", ifRange = "\"10485760-1\"",
        ).use { response ->
            assertEquals(200, response.code)
            assertEquals("\"10485760-2\"", response.header("ETag"))
            assertEquals(size.toInt(), response.body.bytes().size)
        }
    }

    @Test
    fun `weak-etag sends a W ETag and If-Range with it serves the full body`() {
        get("/weak-etag/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals("W/\"10485760-1\"", response.header("ETag"))
        }
        getWith(
            httpUrl("/weak-etag/file.bin"), httpClient,
            range = "bytes=0-99", ifRange = "W/\"10485760-1\"",
        ).use { response ->
            assertEquals(200, response.code)
            assertEquals(size.toInt(), response.body.bytes().size)
        }
        getWith(httpUrl("/weak-etag/file.bin"), httpClient, range = "bytes=0-99").use { response ->
            assertEquals(206, response.code)
            assertEquals("W/\"10485760-1\"", response.header("ETag"))
        }
    }

    @Test
    fun `http2-only route serves range-ok behavior on the cleartext listener`() {
        get("/http2-only/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    @Test
    fun `gzip-range serves a Range response on compressed bytes`() {
        val gzip = DeterministicBytes.gzipBytes(size)
        getWith(
            httpUrl("/gzip-range/file.bin"), httpClient,
            range = "bytes=0-99", acceptEncoding = "identity",
        ).use { response ->
            assertEquals(206, response.code)
            assertEquals("gzip", response.header("Content-Encoding"))
            assertEquals("bytes 0-99/${gzip.size}", response.header("Content-Range"))
            val body = response.body.bytes()
            assertEquals(100, body.size)
            assertTrue(body.contentEquals(gzip.copyOfRange(0, 100)))
        }
        getWith(httpUrl("/gzip-range/file.bin"), httpClient, acceptEncoding = "identity")
            .use { response ->
                assertEquals(200, response.code)
                assertEquals("gzip", response.header("Content-Encoding"))
                val decompressed = GZIPInputStream(
                    ByteArrayInputStream(response.body.bytes()),
                ).readAllBytes()
                assertEquals(expectedHash(), sha256Hex(decompressed))
            }
    }

    @Test
    fun `chunked sends no Content-Length and the full body`() {
        get("/chunked/file.bin").use { response ->
            assertEquals(200, response.code)
            assertNull(response.header("Content-Length"))
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    @Test
    fun `head-405 rejects HEAD with 405 and Allow GET, GET behaves as range-ok`() {
        val head = Request.Builder().url(httpUrl("/head-405/file.bin")).head().build()
        httpClient.newCall(head).execute().use { response ->
            assertEquals(405, response.code)
            assertEquals("GET", response.header("Allow"))
        }
        get("/head-405/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    @Test
    fun `range-200 answers a Range request with 200 and the full body`() {
        getWith(httpUrl("/range-200/file.bin"), httpClient, range = "bytes=0-99").use { response ->
            assertEquals(200, response.code)
            assertEquals(size.toInt(), response.body.bytes().size)
        }
    }

    @Test
    fun `out-of-range-416 answers 416 with Content-Range star and serves in-range requests`() {
        getWith(httpUrl("/out-of-range-416/file.bin"), httpClient, range = "bytes=99999999-")
            .use { response ->
                assertEquals(416, response.code)
                assertEquals("bytes */10485760", response.header("Content-Range"))
            }
        getWith(httpUrl("/out-of-range-416/file.bin"), httpClient, range = "bytes=0-99")
            .use { response ->
                assertEquals(206, response.code)
                assertEquals("bytes 0-99/10485760", response.header("Content-Range"))
            }
    }

    @Test
    fun `truncated-body declares the full Content-Length but closes early`() {
        // The Content-Length distinction from dropped-connection (which
        // declares none) is the contract (research.md Decision 4 / R7).
        get("/truncated-body/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals("10485760", response.header("Content-Length"))
            try {
                val body = response.body.bytes()
                fail("expected a short read, got ${body.size} bytes")
            } catch (e: IOException) {
                assertTrue(e.message?.isNotEmpty() == true)
            }
            val logged = awaitLogEntries(1)
                .filter { it.scenario == "truncated-body" }
            assertEquals(1, logged.size)
            assertEquals(5242880L, logged.single().bytesServed)
        }
    }

    @Test
    fun `rate-limited-429 answers 429 with Retry-After first, then range-ok`() {
        get("/rate-limited-429/file.bin").use { response ->
            assertEquals(429, response.code)
            assertEquals("5", response.header("Retry-After"))
        }
        get("/rate-limited-429/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    @Test
    fun `unavailable-503 answers 503 with Retry-After first, then range-ok`() {
        get("/unavailable-503/file.bin").use { response ->
            assertEquals(503, response.code)
            assertEquals("5", response.header("Retry-After"))
        }
        get("/unavailable-503/file.bin").use { response ->
            assertEquals(200, response.code)
        }
    }

    @Test
    fun `connection-limit answers 403 connection_limit on the N+1th concurrent connection`() {
        val statuses = ConcurrentHashMap<Int, Int>()
        val ready = CountDownLatch(3)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(3)
        val futures = (0 until 3).map { index ->
            pool.submit {
                val request = Request.Builder().url(httpUrl("/connection-limit/file.bin")).build()
                httpClient.newCall(request).execute().use { response ->
                    statuses[index] = response.code
                    if (response.code == 403) {
                        assertTrue(response.body.string().contains("\"connection_limit\""))
                    }
                    ready.countDown()
                    // Hold the connection open until every request has its
                    // status, so the N+1th request arrives while the first
                    // N are still counted as concurrent.
                    release.await(10, TimeUnit.SECONDS)
                }
            }
        }
        assertTrue(ready.await(15, TimeUnit.SECONDS))
        release.countDown()
        futures.forEach { it.get(15, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(listOf(200, 200, 403), statuses.values.sorted())
    }

    @Test
    fun `forbidden-first-request answers 403 to the probe and to every request`() {
        get("/forbidden-first-request/file.bin").use { response ->
            assertEquals(403, response.code)
            assertEquals("forbidden", extractJsonString(response.body.string(), "error"))
        }
        getWith(
            httpUrl("/forbidden-first-request/file.bin"),
            httpClient,
            range = "bytes=0-99",
        ).use { response ->
            assertEquals(403, response.code)
        }
    }

    @Test
    fun `forbidden-all-connections serves the first request then 403s every connection after`() {
        get("/forbidden-all-connections/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
        getWith(
            httpUrl("/forbidden-all-connections/file.bin"),
            httpClient,
            range = "bytes=0-99",
        ).use { response ->
            assertEquals(403, response.code)
            assertEquals("forbidden", extractJsonString(response.body.string(), "error"))
        }
        get("/forbidden-all-connections/file.bin").use { response ->
            assertEquals(403, response.code)
        }
    }

    @Test
    fun `reset-on-connect resets ranged requests at or after the fault offset and serves earlier ones`() {
        // Default fault offset is 50% of 10 MiB = 5 MiB. An early range
        // serves normally; a range starting at the offset is reset before
        // any response byte — OkHttp surfaces it as an IOException whose
        // message names the reset.
        getWith(
            httpUrl("/reset-on-connect/file.bin"),
            httpClient,
            range = "bytes=0-99",
        ).use { response ->
            assertEquals(206, response.code)
        }
        try {
            getWith(
                httpUrl("/reset-on-connect/file.bin"),
                httpClient,
                range = "bytes=5242880-5242979",
            ).use { response ->
                response.body.bytes()
                fail("expected the reset request to throw, got ${response.code}")
            }
        } catch (e: IOException) {
            // A plain close (FIN) would surface as "unexpected end of
            // stream" — the contract is a TCP RST, so only a reset
            // message proves the hook (see ChannelAccess: a degraded
            // reset must be visible here, never silently relabeled).
            assertTrue(
                "expected a connection-reset failure, got: ${e.message}",
                e.message?.contains("reset", ignoreCase = true) == true,
            )
        }
    }

    @Test
    fun `signed-url-expiry rejects unsigned URLs, serves signed ones, and rejects expired ones`() {
        get("/signed-url-expiry/file.bin").use { response ->
            assertEquals(403, response.code)
            assertTrue(response.body.string().contains("\"invalid_signature\""))
        }
        val signedUrl = get("/__harness/sign?scenario=signed-url-expiry&file=file.bin")
            .use { response ->
                assertEquals(200, response.code)
                val body = response.body.string()
                // `Assert.fail` returns Unit (not Nothing), so `?: fail(...)`
                // would widen the elvis result to Any — throw explicitly.
                extractJsonString(body, "url")
                    ?: throw AssertionError("sign response has no url: $body")
            }
        getWith(signedUrl, httpClient).use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
        val tampered = signedUrl.replace(Regex("sig=[^&]*"), "sig=0000")
        getWith(tampered, httpClient).use { response ->
            assertEquals(403, response.code)
            assertTrue(response.body.string().contains("\"invalid_signature\""))
        }
        // Unknown scenario / missing file are 400s at issuance.
        get("/__harness/sign?scenario=nope&file=file.bin").use { response ->
            assertEquals(400, response.code)
            assertTrue(response.body.string().contains("\"unknown_scenario\""))
        }
        get("/__harness/sign?scenario=signed-url-expiry").use { response ->
            assertEquals(400, response.code)
            assertTrue(response.body.string().contains("\"missing_file\""))
        }
    }

    @Test
    fun `signed-url-expiry answers 410 after expiry`() {
        val shortLived = startServer(
            HarnessConfig(
                httpPort = 0, httpsPort = 0, h2Port = 0, tlsBothPort = 0,
                // The class server already holds the default FTP/proxy
                // ports — this second server must not try to bind them
                // (port 0 = ephemeral, allowed by validate()).
                ftpPort = 0, httpProxyPort = 0, httpProxyPort2 = 0,
                httpProxyAuthPort = 0, socksProxyPort = 0,
                signedUrlTtl = 1,
                certOut = certFile.absolutePath,
            ),
        )
        try {
            val signRequest = Request.Builder()
                .url(shortLived.urls.httpBase + "/__harness/sign?scenario=signed-url-expiry&file=file.bin")
                .build()
            val signedUrl = httpClient.newCall(signRequest).execute().use { response ->
                assertEquals(200, response.code)
                extractJsonString(response.body.string(), "url")
                    ?: throw AssertionError("sign response has no url")
            }
            // `exp` is second-granularity: the URL is expired only once
            // the clock's epoch second passes it, so a fixed sleep can
            // land in the same second the URL was issued in (then the
            // server still answers 200). Wait until past `exp` instead.
            val exp = Regex("exp=(\\d+)").find(signedUrl)?.groupValues?.get(1)?.toLong()
                ?: throw AssertionError("signed URL has no exp: $signedUrl")
            val deadline = System.currentTimeMillis() + 10_000
            while (Instant.now().epochSecond <= exp && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            getWith(signedUrl, httpClient).use { response ->
                assertEquals(410, response.code)
                assertTrue(response.body.string().contains("\"link_expired\""))
            }
        } finally {
            shortLived.stop()
        }
    }

    @Test
    fun `redirect-chain is 302 to step2, 302 cross-origin, then 200`() {
        val hop1 = get("/redirect-chain/file.bin").use { response ->
            assertEquals(302, response.code)
            response.header("Location")
                ?: throw AssertionError("hop 1 has no Location")
        }
        assertEquals(
            "http://127.0.0.1:${server.urls.httpPort}/redirect-chain/step2",
            hop1,
        )
        getWith(hop1, httpClient).use { response ->
            assertEquals(302, response.code)
            assertEquals(
                "https://127.0.0.1:${server.urls.httpsPort}/range-ok/file.bin",
                response.header("Location"),
            )
        }
        // Following the whole chain lands on the file with a matching hash.
        val following = tlsClient(followRedirects = true)
        try {
            getWith(httpUrl("/redirect-chain/file.bin"), following).use { response ->
                assertEquals(200, response.code)
                assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
            }
        } finally {
            following.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `redirect-loop alternates file-bin and loop forever`() {
        val hop1 = get("/redirect-loop/file.bin").use { response ->
            assertEquals(302, response.code)
            response.header("Location")
                ?: throw AssertionError("hop 1 has no Location")
        }
        assertEquals(
            "http://127.0.0.1:${server.urls.httpPort}/redirect-loop/loop",
            hop1,
        )
        getWith(hop1, httpClient).use { response ->
            assertEquals(302, response.code)
            assertEquals(
                "http://127.0.0.1:${server.urls.httpPort}/redirect-loop/file.bin",
                response.header("Location"),
            )
        }
        // A third hop proves the loop does not terminate server-side.
        get("/redirect-loop/file.bin").use { response ->
            assertEquals(302, response.code)
        }
    }

    @Test
    fun `disk-full answers 507 naming simulated_disk_full and fills no real disk`() {
        get("/disk-full/file.bin").use { response ->
            assertEquals(507, response.code)
            val body = response.body.string()
            assertTrue(body.contains("simulated_disk_full"))
            assertTrue(body.contains("simulated"))
        }
    }

    @Test
    fun `wifi-mobile-switch serves range-ok content`() {
        get("/wifi-mobile-switch/file.bin").use { response ->
            assertEquals(200, response.code)
            assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
        }
    }

    // ---- User Story 4: TLS + HTTP/2-only (T035) ----

    @Test
    fun `TLS download over the 18443 listener completes with a matching hash`() {
        val client = tlsClient()
        try {
            getWith(httpsUrl("/range-ok/file.bin"), client).use { response ->
                assertEquals(200, response.code)
                assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
            }
        } finally {
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `h2-only listener serves HTTP2 and rejects HTTP-1-1-only clients at the handshake`() {
        // OkHttp rejects a bare [HTTP_2] protocol list ("protocols must
        // contain h2_prior_knowledge or http/1.1") — HTTP_1_1 must be in
        // the list. The h2-only server offers only "h2" in ALPN, so it
        // still negotiates h2; assert the negotiated protocol to prove it.
        val h2Client = tlsClient(protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        try {
            getWith(h2Url("/range-ok/file.bin"), h2Client).use { response ->
                assertEquals(200, response.code)
                assertEquals(Protocol.HTTP_2, response.protocol)
                assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
            }
        } finally {
            h2Client.dispatcher.executorService.shutdown()
        }
        // Per spike S-1: an HTTP/1.1-only TLS client must fail at the
        // handshake (no HTTP/1.1 fallback on the h2-only listener).
        val http11Client = tlsClient(protocols = listOf(Protocol.HTTP_1_1))
        try {
            try {
                getWith(h2Url("/range-ok/file.bin"), http11Client).use { response ->
                    response.body.bytes()
                }
                fail("expected the HTTP/1.1-only client to fail on the h2-only listener")
            } catch (e: IOException) {
                assertTrue(e.message?.isNotEmpty() == true)
            }
        } finally {
            http11Client.dispatcher.executorService.shutdown()
        }
    }
}
