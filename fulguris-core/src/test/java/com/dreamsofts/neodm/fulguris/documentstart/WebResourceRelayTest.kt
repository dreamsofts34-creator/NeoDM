package com.dreamsofts.neodm.fulguris.documentstart

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the §3.1 relay transport (spec 025, gap fix
 * 2026-12-03, F-RELAY): eligibility, registration (caps,
 * method normalisation), the step-18 serve (consume-once,
 * staleness, header merge, cookies, decline paths), abort, and
 * the real `HttpURLConnection` fetch against a local server
 * (redirects, POST bodies, 304, over-cap bodies, abort of an
 * in-flight fetch).
 *
 * Runs under Robolectric: `serve` builds a
 * `WebResourceResponse` (an Android-framework class). The
 * cookie store and the fetcher are injected fakes everywhere
 * except the real-fetch tests, which use the JDK's
 * `HttpServer` (no new dependency — the same pattern as the
 * engine's `FakeHarness`).
 */
@RunWith(RobolectricTestRunner::class)
class WebResourceRelayTest {

    private fun fakeRequest(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
    ) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun getMethod(): String = method
        override fun getRequestHeaders(): Map<String, String> = headers
        override fun isForMainFrame(): Boolean = false
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
    }

    private fun canned(
        status: Int = 200,
        body: ByteArray = "hello".toByteArray(Charsets.UTF_8),
        headers: Map<String, List<String>> = mapOf(
            "Content-Type" to listOf("text/plain; charset=utf-8"),
        ),
        reason: String = "OK",
        finalUrl: String = "https://api.example.com/data",
    ) = RelayResponse(status, reason, headers, body, finalUrl)

    private class CookieStore(var cookie: String? = "session=abc") {
        val written = mutableListOf<Pair<String, String>>()
    }

    private fun relay(
        fetcher: (RelayJob, Map<String, String>) -> RelayResponse? = { _, _ -> canned() },
        cookies: CookieStore = CookieStore(),
        clock: () -> Long = { System.currentTimeMillis() },
    ): WebResourceRelay = WebResourceRelay(
        fetcher = fetcher,
        cookieFor = { cookies.cookie },
        cookieSink = { url, value -> cookies.written.add(url to value) },
        clock = clock,
    )

    private fun job(
        url: String = "https://api.example.com/data",
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        sendCookies: Boolean = true,
        redirectMode: String = WebResourceRelay.REDIRECT_FOLLOW,
        registeredAtMs: Long = System.currentTimeMillis(),
    ) = RelayJob(url, method, headers, body, sendCookies, redirectMode, registeredAtMs)

    private fun bodyOf(response: WebResourceResponse): String =
        response.data.readBytes().toString(Charsets.UTF_8)

    // -- shouldRelay -------------------------------------------------------

    @Test
    fun `shouldRelay accepts http and https only`() {
        val r = relay()
        assertTrue(r.shouldRelay("http://example.com/x"))
        assertTrue(r.shouldRelay("https://example.com/x"))
        assertTrue(r.shouldRelay("HTTPS://EXAMPLE.COM/X"))
        assertFalse(r.shouldRelay("blob:https://example.com/1234"))
        assertFalse(r.shouldRelay("data:text/plain,hello"))
        assertFalse(r.shouldRelay("about:blank"))
        assertFalse(r.shouldRelay("ftp://example.com/x"))
        assertFalse(r.shouldRelay(""))
        assertFalse(r.shouldRelay("not a url"))
    }

    // -- register ----------------------------------------------------------

    @Test
    fun `register accepts a valid job`() {
        val r = relay()
        assertTrue(r.register(job()))
        assertEquals(1, r.pendingCount())
    }

    @Test
    fun `register rejects a blank url a non-network url and an unsupported method`() {
        val r = relay()
        assertFalse(r.register(job(url = "")))
        assertFalse(r.register(job(url = "blob:https://example.com/1")))
        assertFalse(r.register(job(method = "PATCH")))
        assertFalse(r.register(job(method = "FOO")))
        assertEquals(0, r.pendingCount())
    }

    @Test
    fun `register normalises the method to upper case`() {
        val r = relay()
        assertTrue(r.register(job(method = "get")))
        val served = r.serve(fakeRequest("https://api.example.com/data", method = "GET"))
        assertNotNull(served)
    }

    @Test
    fun `register caps the per-key queue at 8`() {
        val r = relay()
        repeat(8) { assertTrue(r.register(job())) }
        assertFalse(r.register(job()))
        assertEquals(8, r.pendingCount())
    }

    @Test
    fun `register caps the total at 64`() {
        val r = relay()
        repeat(64) { i -> assertTrue(r.register(job(url = "https://api.example.com/$i"))) }
        assertFalse(r.register(job(url = "https://api.example.com/overflow")))
        assertEquals(64, r.pendingCount())
    }

    // -- serve (fake fetcher) ----------------------------------------------

    @Test
    fun `serve returns null with no job`() {
        val r = relay()
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
    }

    @Test
    fun `serve answers a registered job with the relay response`() {
        val r = relay()
        assertTrue(r.register(job()))
        val served = r.serve(fakeRequest("https://api.example.com/data"))
        assertNotNull(served)
        assertEquals(200, served!!.statusCode)
        assertEquals("hello", bodyOf(served))
        assertEquals("text/plain", served.mimeType)
        assertEquals("utf-8", served.encoding)
    }

    @Test
    fun `serve consumes the job exactly once`() {
        val r = relay()
        assertTrue(r.register(job()))
        assertNotNull(r.serve(fakeRequest("https://api.example.com/data")))
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
        assertEquals(0, r.pendingCount())
    }

    @Test
    fun `serve drops a stale job`() {
        val r = relay()
        val stale = job(registeredAtMs = System.currentTimeMillis() - WebResourceRelay.JOB_TTL_MS - 1_000)
        assertTrue(r.register(stale))
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
        assertEquals(0, r.pendingCount())
    }

    @Test
    fun `serve ignores a job for a different method or url`() {
        val r = relay()
        assertTrue(r.register(job()))
        assertNull(r.serve(fakeRequest("https://api.example.com/data", method = "POST")))
        assertNull(r.serve(fakeRequest("https://api.example.com/other")))
        // The job is still there for the right request.
        assertNotNull(r.serve(fakeRequest("https://api.example.com/data")))
    }

    @Test
    fun `serve returns null and consumes the job when the fetcher declines`() {
        val r = relay(fetcher = { _, _ -> null })
        assertTrue(r.register(job()))
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
        assertEquals(0, r.pendingCount())
    }

    @Test
    fun `serve fails open when the fetcher throws`() {
        val r = relay(fetcher = { _, _ -> throw RuntimeException("boom") })
        assertTrue(r.register(job()))
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
    }

    @Test
    fun `serve returns null for a 3xx final response`() {
        val r = relay(fetcher = { _, _ -> canned(status = 304, body = ByteArray(0), reason = "Not Modified") })
        assertTrue(r.register(job()))
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
    }

    @Test
    fun `serve writes Set-Cookie to the store and keeps it out of the headers map`() {
        val cookies = CookieStore()
        val r = relay(
            fetcher = { _, _ ->
                canned(
                    headers = mapOf(
                        "Content-Type" to listOf("text/plain"),
                        "Set-Cookie" to listOf("a=1; Path=/", "b=2; Path=/"),
                    ),
                )
            },
            cookies = cookies,
        )
        assertTrue(r.register(job()))
        val served = r.serve(fakeRequest("https://api.example.com/data"))
        assertNotNull(served)
        assertEquals(
            listOf(
                "https://api.example.com/data" to "a=1; Path=/",
                "https://api.example.com/data" to "b=2; Path=/",
            ),
            cookies.written,
        )
        assertFalse(served!!.responseHeaders.containsKey("Set-Cookie"))
    }

    @Test
    fun `serve strips Transfer-Encoding and overwrites Content-Length with the real body size`() {
        val r = relay(
            fetcher = { _, _ ->
                canned(
                    headers = mapOf(
                        "Content-Type" to listOf("text/plain"),
                        "Transfer-Encoding" to listOf("chunked"),
                        "Content-Length" to listOf("9999"),
                    ),
                )
            },
        )
        assertTrue(r.register(job()))
        val served = r.serve(fakeRequest("https://api.example.com/data"))
        assertNotNull(served)
        assertFalse(served!!.responseHeaders.containsKey("Transfer-Encoding"))
        assertEquals("5", served.responseHeaders["Content-Length"])
    }

    @Test
    fun `serve merges headers with the page headers winning`() {
        var seen: Map<String, String>? = null
        val r = relay(fetcher = { _, headers ->
            seen = headers
            canned()
        })
        assertTrue(
            r.register(
                job(headers = mapOf("X-A" to "page", "X-B" to "2")),
            ),
        )
        val served = r.serve(
            fakeRequest(
                "https://api.example.com/data",
                headers = mapOf("User-Agent" to "WebView", "X-A" to "request"),
            ),
        )
        assertNotNull(served)
        assertEquals("WebView", seen?.get("User-Agent"))
        assertEquals("page", seen?.get("X-A"))
        assertEquals("2", seen?.get("X-B"))
    }

    @Test
    fun `serve sends the session cookie unless the job says otherwise`() {
        var seenWith: Map<String, String>? = null
        val withCookies = relay(fetcher = { _, headers ->
            seenWith = headers
            canned()
        })
        assertTrue(withCookies.register(job(sendCookies = true)))
        assertNotNull(withCookies.serve(fakeRequest("https://api.example.com/data")))
        assertEquals("session=abc", seenWith?.get("Cookie"))

        var seenWithout: Map<String, String>? = null
        val withoutCookies = relay(fetcher = { _, headers ->
            seenWithout = headers
            canned()
        })
        assertTrue(withoutCookies.register(job(sendCookies = false)))
        assertNotNull(withoutCookies.serve(fakeRequest("https://api.example.com/data")))
        assertNull(seenWithout?.get("Cookie"))
    }

    @Test
    fun `serve does not overwrite a Cookie the job already carries`() {
        var seen: Map<String, String>? = null
        val r = relay(fetcher = { _, headers ->
            seen = headers
            canned()
        })
        assertTrue(r.register(job(headers = mapOf("Cookie" to "x=y"))))
        assertNotNull(r.serve(fakeRequest("https://api.example.com/data")))
        assertEquals("x=y", seen?.get("Cookie"))
    }

    @Test
    fun `serve delivers error bodies too`() {
        val r = relay(
            fetcher = { _, _ ->
                canned(status = 404, body = "not here".toByteArray(Charsets.UTF_8), reason = "Not Found")
            },
        )
        assertTrue(r.register(job()))
        val served = r.serve(fakeRequest("https://api.example.com/data"))
        assertNotNull(served)
        assertEquals(404, served!!.statusCode)
        assertEquals("not here", bodyOf(served))
    }

    // -- abort ---------------------------------------------------------------

    @Test
    fun `abort drops a pending job`() {
        val r = relay()
        assertTrue(r.register(job()))
        r.abort("https://api.example.com/data", "GET")
        assertNull(r.serve(fakeRequest("https://api.example.com/data")))
        assertEquals(0, r.pendingCount())
    }

    @Test
    fun `abort of an unknown key is a no-op`() {
        val r = relay()
        assertTrue(r.register(job()))
        r.abort("https://api.example.com/other", "GET")
        r.abort("https://api.example.com/data", "POST")
        assertEquals(1, r.pendingCount())
    }

    // -- the real fetcher (local HttpServer) ----------------------------------

    private var server: HttpServer? = null

    private fun startServer(handle: (com.sun.net.httpserver.HttpExchange, String) -> Unit): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool { runnable ->
                Thread(runnable).apply { isDaemon = true }
            }
            createContext("/") { exchange ->
                try {
                    handle(exchange, "http://127.0.0.1:${address.port}")
                } catch (_: Exception) {
                    // A client that went away mid-response (abort /
                    // over-cap decline) breaks the handler's write;
                    // that is the test working, not a server error.
                } finally {
                    try {
                        exchange.close()
                    } catch (_: Exception) {
                    }
                }
            }
            start()
        }
        server = s
        return "http://127.0.0.1:${s.address.port}"
    }

    @After
    fun tearDownServer() {
        server?.stop(0)
        server = null
    }

    private fun realRelay(cookies: CookieStore = CookieStore()): WebResourceRelay =
        WebResourceRelay(cookieFor = { cookies.cookie }, cookieSink = { _, _ -> })

    private fun respond(
        exchange: com.sun.net.httpserver.HttpExchange,
        status: Int,
        body: ByteArray,
        headers: Map<String, String> = emptyMap(),
    ) {
        for ((name, value) in headers) exchange.responseHeaders.set(name, value)
        exchange.sendResponseHeaders(status, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    @Test
    fun `real fetch serves a GET with body and headers`() {
        val base = startServer { exchange, _ ->
            respond(
                exchange, 200, "hello-real".toByteArray(Charsets.UTF_8),
                mapOf("Content-Type" to "text/plain; charset=utf-8", "X-Test" to "1"),
            )
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/data")))
        val served = r.serve(fakeRequest("$base/data"))
        assertNotNull(served)
        assertEquals(200, served!!.statusCode)
        assertEquals("hello-real", bodyOf(served))
        // Case-insensitive lookup: the JDK canonicalises the
        // server's "X-Test" to "X-test" in headerFields, and the
        // WebView treats header names case-insensitively.
        assertEquals(
            "1",
            served.responseHeaders.entries
                .firstOrNull { it.key.equals("X-Test", ignoreCase = true) }?.value,
        )
    }

    @Test
    fun `real fetch follows a redirect to the final body`() {
        val base = startServer { exchange, base ->
            when (exchange.requestURI.path) {
                "/old" -> respond(
                    exchange, 302, ByteArray(0),
                    mapOf("Location" to "$base/new"),
                )
                "/new" -> respond(exchange, 200, "final-body".toByteArray(Charsets.UTF_8))
                else -> respond(exchange, 404, ByteArray(0))
            }
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/old")))
        val served = r.serve(fakeRequest("$base/old"))
        assertNotNull(served)
        assertEquals("final-body", bodyOf(served!!))
    }

    @Test
    fun `real fetch sends a POST string body`() {
        val base = startServer { exchange, _ ->
            val received = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(exchange, 200, "echo:$received".toByteArray(Charsets.UTF_8))
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/echo", method = "POST", body = "{\"a\":1}")))
        val served = r.serve(fakeRequest("$base/echo", method = "POST"))
        assertNotNull(served)
        assertEquals("echo:{\"a\":1}", bodyOf(served!!))
    }

    @Test
    fun `real fetch declines a 304`() {
        val base = startServer { exchange, _ ->
            respond(exchange, 304, ByteArray(0))
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/not-modified")))
        assertNull(r.serve(fakeRequest("$base/not-modified")))
    }

    @Test
    fun `real fetch declines redirect mode error`() {
        val base = startServer { exchange, base ->
            respond(exchange, 302, ByteArray(0), mapOf("Location" to "$base/new"))
        }
        val r = realRelay()
        assertTrue(
            r.register(job(url = "$base/old", redirectMode = WebResourceRelay.REDIRECT_ERROR)),
        )
        assertNull(r.serve(fakeRequest("$base/old")))
    }

    @Test
    fun `real fetch sends the session cookie`() {
        val base = startServer { exchange, _ ->
            val cookie = exchange.requestHeaders.getFirst("Cookie") ?: ""
            respond(exchange, 200, "cookie:$cookie".toByteArray(Charsets.UTF_8))
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/cookie")))
        val served = r.serve(fakeRequest("$base/cookie"))
        assertNotNull(served)
        assertEquals("cookie:session=abc", bodyOf(served!!))
    }

    @Test
    fun `real fetch declines a body over the cap without reading it`() {
        val base = startServer { exchange, _ ->
            // Advertise a body over the 64 MiB cap; the relay must
            // decline on the header alone, before reading.
            exchange.responseHeaders.set("Content-Length", (WebResourceRelay.MAX_BODY_BYTES + 1).toString())
            exchange.sendResponseHeaders(200, WebResourceRelay.MAX_BODY_BYTES + 1)
            try {
                exchange.responseBody.use { it.write(ByteArray(16)) }
            } catch (_: Exception) {
                // The client already went away.
            }
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/huge")))
        assertNull(r.serve(fakeRequest("$base/huge")))
    }

    @Test
    fun `abort disconnects an in-flight fetch`() {
        val arrived = CountDownLatch(1)
        val base = startServer { exchange, _ ->
            // The test aborts only once the server has the request,
            // so the disconnect lands on a live read — no timing
            // guess. Sleep long enough that only a disconnect ends
            // the fetch.
            arrived.countDown()
            Thread.sleep(30_000)
            try {
                respond(exchange, 200, "too-late".toByteArray(Charsets.UTF_8))
            } catch (_: Exception) {
            }
        }
        val r = realRelay()
        assertTrue(r.register(job(url = "$base/slow")))
        val done = CountDownLatch(1)
        val result = AtomicReference<WebResourceResponse?>()
        val worker = Thread {
            result.set(r.serve(fakeRequest("$base/slow")))
            done.countDown()
        }.apply { isDaemon = true }
        worker.start()
        assertTrue("server never got the request", arrived.await(10, TimeUnit.SECONDS))
        r.abort("$base/slow", "GET")
        assertTrue("serve did not return after abort", done.await(10, TimeUnit.SECONDS))
        assertNull(result.get())
    }

    // -- constants -------------------------------------------------------------

    @Test
    fun `the relay constants are what the design pins`() {
        assertEquals(30_000L, WebResourceRelay.JOB_TTL_MS)
        assertEquals(8, WebResourceRelay.MAX_PENDING_PER_KEY)
        assertEquals(64, WebResourceRelay.MAX_PENDING_TOTAL)
        assertEquals(20, WebResourceRelay.MAX_REDIRECTS)
        assertEquals(15_000, WebResourceRelay.CONNECT_TIMEOUT_MS)
        assertEquals(30_000, WebResourceRelay.READ_TIMEOUT_MS)
        assertEquals(64L * 1024 * 1024, WebResourceRelay.MAX_BODY_BYTES)
        assertTrue(WebResourceRelay.SUPPORTED_METHODS.contains("GET"))
        assertFalse(WebResourceRelay.SUPPORTED_METHODS.contains("PATCH"))
    }
}
