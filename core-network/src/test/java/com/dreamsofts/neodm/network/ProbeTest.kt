package com.dreamsofts.neodm.network

import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import kotlin.reflect.KClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Probe unit tests (T018) — written first, verified to FAIL before the
 * probe implementation existed. Pure-Kotlin parsing/sanitization plus a
 * fake [Call.Factory] transport for redirect/trap/size behaviour.
 */
class ProbeTest {

    // ---- Content-Disposition (RFC 5987) ----

    @Test
    fun `filename-star with UTF-8 percent-decoding wins over filename`() {
        val name = ContentDisposition.parseFileName(
            "attachment; filename=\"fallback.txt\"; filename*=UTF-8''%E2%82%AC%20rates.pdf",
        )
        assertEquals("€ rates.pdf", name)
    }

    @Test
    fun `filename-star with ISO-8859-1 charset decodes with that charset`() {
        val name = ContentDisposition.parseFileName(
            "attachment; filename*=ISO-8859-1''%E9tude.txt",
        )
        assertEquals("étude.txt", name)
    }

    @Test
    fun `filename-star with unknown charset falls back to filename`() {
        val name = ContentDisposition.parseFileName(
            "attachment; filename=\"plain.txt\"; filename*=X-UNKNOWN''%41.txt",
        )
        assertEquals("plain.txt", name)
    }

    @Test
    fun `quoted filename is unquoted and unescaped`() {
        assertEquals(
            "my file.pdf",
            ContentDisposition.parseFileName("attachment; filename=\"my file.pdf\""),
        )
        assertEquals(
            "quote\"name.txt",
            ContentDisposition.parseFileName("attachment; filename=\"quote\\\"name.txt\""),
        )
    }

    @Test
    fun `bare filename and missing name`() {
        assertEquals("a.bin", ContentDisposition.parseFileName("attachment; filename=a.bin"))
        assertNull(ContentDisposition.parseFileName("attachment"))
        assertNull(ContentDisposition.parseFileName(null))
        assertNull(ContentDisposition.parseFileName("attachment; filename=\"\""))
    }

    // ---- FileNameSanitizer ----

    @Test
    fun `traversal and absolute paths collapse to the leaf name`() {
        assertEquals("file.bin", FileNameSanitizer.sanitize("../../etc/file.bin"))
        assertEquals("file.bin", FileNameSanitizer.sanitize("/abs/path/file.bin"))
        assertEquals("file.bin", FileNameSanitizer.sanitize("..\\..\\win\\file.bin"))
        // ".." has no leaf name: it collapses to the empty fallback.
        assertEquals("download", FileNameSanitizer.sanitize(".."))
    }

    @Test
    fun `separators control chars and illegal chars are removed or replaced`() {
        assertEquals("a_b_c.txt", FileNameSanitizer.sanitize("a/b\\c.txt"))
        assertEquals("ab.txt", FileNameSanitizer.sanitize("a\u0000b\u001F.txt"))
        assertEquals("a_b_c_d_e_f_g.txt", FileNameSanitizer.sanitize("a:b*c?d\"e<f>g.txt"))
        assertEquals("file.txt", FileNameSanitizer.sanitize("...file.txt..."))
        assertEquals("file.txt", FileNameSanitizer.sanitize("  file.txt  "))
    }

    @Test
    fun `reserved windows stems are prefixed`() {
        assertEquals("_CON.txt", FileNameSanitizer.sanitize("CON.txt"))
        assertEquals("_nul", FileNameSanitizer.sanitize("nul"))
        // The reserved check is case-insensitive; the stem keeps its input
        // case under the '_' prefix (same rule as "nul" above).
        assertEquals("_com1.bin", FileNameSanitizer.sanitize("com1.bin"))
        assertEquals("context.txt", FileNameSanitizer.sanitize("context.txt"))
    }

    @Test
    fun `empty result falls back to download with extension`() {
        assertEquals("download", FileNameSanitizer.sanitize(""))
        assertEquals("download", FileNameSanitizer.sanitize("..."))
        assertEquals("download.pdf", FileNameSanitizer.sanitize("", "pdf"))
    }

    @Test
    fun `255 UTF-8 byte cap preserves the extension and never splits a code point`() {
        val longBase = "€".repeat(200) // 3 bytes each = 600 bytes
        val name = FileNameSanitizer.sanitize("$longBase.pdf")
        val bytes = name.toByteArray(Charsets.UTF_8)
        assertTrue("capped at 255 bytes, was ${bytes.size}", bytes.size <= 255)
        assertTrue(name.endsWith(".pdf"))
        // No replacement char: no code point was split.
        assertFalse(name.contains("\uFFFD"))
        // Still mostly € — truncation kept whole characters.
        assertTrue(name.startsWith("€"))
    }

    @Test
    fun `short names are untouched`() {
        assertEquals("report-2026.pdf", FileNameSanitizer.sanitize("report-2026.pdf"))
    }

    // ---- Probe behaviour via a fake Call.Factory ----

    /** Fake transport: answers from a handler, records every request. */
    private class FakeFactory(
        private val handler: (Request) -> Response,
    ) : Call.Factory {
        val requests = mutableListOf<Request>()
        override fun newCall(request: Request): Call {
            requests.add(request)
            val response = handler(request)
            return object : Call {
                override fun request(): Request = request
                override fun execute(): Response = response
                override fun enqueue(responseCallback: Callback) = error("unused")
                override fun cancel() = Unit
                override fun isExecuted(): Boolean = true
                override fun isCanceled(): Boolean = false
                override fun timeout(): Timeout = Timeout.NONE
                override fun addEventListener(listener: EventListener) = Unit
                override fun <T : Any> tag(type: KClass<T>): T? = null
                override fun <T> tag(type: Class<out T>): T? = null
                override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T =
                    computeIfAbsent()
                override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T =
                    computeIfAbsent()
                override fun clone(): Call = this
            }
        }
    }

    private fun response(
        request: Request,
        code: Int,
        headers: Map<String, String> = emptyMap(),
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .body("".toResponseBody("application/octet-stream".toMediaTypeOrNull()))
        for ((k, v) in headers) builder.header(k, v)
        return builder.build()
    }

    @Test
    fun `redirect loop over 20 hops fails TOO_MANY_REDIRECTS`() = runTest {
        val factory = FakeFactory { req ->
            val next = if (req.url.toString().endsWith("/a")) "http://h.test/b" else "http://h.test/a"
            response(req, 302, mapOf("Location" to next))
        }
        val probe = OkHttpProbeClient(factory)
        val result = probe.probe("http://h.test/a")
        assertEquals("TOO_MANY_REDIRECTS", result.failureReason)
        // 1 initial + 20 followed hops = 21 requests; the 21st redirect fails.
        assertEquals(21, factory.requests.size)
        assertEquals(20, result.redirectTrail.size)
    }

    @Test
    fun `repeated URL fails TOO_MANY_REDIRECTS at once`() = runTest {
        val factory = FakeFactory { req ->
            response(req, 302, mapOf("Location" to "http://h.test/a"))
        }
        val probe = OkHttpProbeClient(factory)
        val result = probe.probe("http://h.test/a")
        assertEquals("TOO_MANY_REDIRECTS", result.failureReason)
        assertEquals(2, factory.requests.size)
    }

    @Test
    fun `cross-host hop drops Authorization and Cookie`() = runTest {
        val factory = FakeFactory { req ->
            if (req.url.host == "a.test") {
                response(req, 302, mapOf("Location" to "http://b.test/file.bin"))
            } else {
                response(
                    req, 206,
                    mapOf(
                        "Content-Range" to "bytes 0-0/100",
                        "Content-Type" to "application/octet-stream",
                    ),
                )
            }
        }
        val probe = OkHttpProbeClient(
            factory,
            defaultHeaders = mapOf("Authorization" to "Bearer x", "Cookie" to "s=1"),
        )
        val result = probe.probe("http://a.test/file.bin")
        assertNull(result.failureReason)
        assertEquals("http://b.test/file.bin", result.finalUrl)
        val first = factory.requests[0]
        assertEquals("Bearer x", first.header("Authorization"))
        val second = factory.requests[1]
        assertNull("cross-host hop must drop Authorization", second.header("Authorization"))
        assertNull("cross-host hop must drop Cookie", second.header("Cookie"))
    }

    @Test
    fun `same-host hop keeps headers`() = runTest {
        val factory = FakeFactory { req ->
            if (req.url.encodedPath == "/step1") {
                response(req, 302, mapOf("Location" to "http://a.test/step2"))
            } else {
                response(
                    req, 206,
                    mapOf(
                        "Content-Range" to "bytes 0-0/100",
                        "Content-Type" to "application/octet-stream",
                    ),
                )
            }
        }
        val probe = OkHttpProbeClient(
            factory,
            defaultHeaders = mapOf("Authorization" to "Bearer x"),
        )
        probe.probe("http://a.test/step1")
        assertEquals("Bearer x", factory.requests[1].header("Authorization"))
    }

    @Test
    fun `text-html response is flagged as a trap`() = runTest {
        val factory = FakeFactory { req ->
            response(
                req, 200,
                mapOf(
                    "Content-Type" to "text/html; charset=utf-8",
                    "Content-Length" to "1234",
                ),
            )
        }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertTrue(result.isTrap)
        assertEquals("text/html", result.mimeType)
    }

    @Test
    fun `sizes of 4 GiB and above are exact as Long`() = runTest {
        val fiveGiB = 5L * 1024 * 1024 * 1024
        val factory = FakeFactory { req ->
            response(
                req, 206,
                mapOf(
                    "Content-Range" to "bytes 0-0/$fiveGiB",
                    "Content-Type" to "application/octet-stream",
                    "ETag" to "\"$fiveGiB-1\"",
                ),
            )
        }
        val result = OkHttpProbeClient(factory).probe("http://h.test/big.bin")
        assertEquals(fiveGiB, result.totalBytes)
        assertTrue(result.rangeSupported)
    }

    @Test
    fun `200 to ranged GET is stream mode not range support`() = runTest {
        val factory = FakeFactory { req ->
            response(
                req, 200,
                mapOf("Content-Length" to "4242", "Content-Type" to "application/octet-stream"),
            )
        }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertFalse(result.rangeSupported)
        assertEquals(4242L, result.totalBytes)
        assertNull(result.failureReason)
    }

    @Test
    fun `weak ETag is recorded as etagWeak only`() = runTest {
        val factory = FakeFactory { req ->
            response(
                req, 206,
                mapOf(
                    "Content-Range" to "bytes 0-0/100",
                    "ETag" to "W/\"100-1\"",
                    "Content-Type" to "application/octet-stream",
                ),
            )
        }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertNull(result.etag)
        assertEquals("W/\"100-1\"", result.etagWeak)
        assertTrue(result.rangeSupported)
    }

    @Test
    fun `probe sends GET Range 0-0 with Accept-Encoding identity`() = runTest {
        val factory = FakeFactory { req ->
            response(
                req, 206,
                mapOf("Content-Range" to "bytes 0-0/100"),
            )
        }
        OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        val req = factory.requests[0]
        assertEquals("GET", req.method)
        assertEquals("bytes=0-0", req.header("Range"))
        assertEquals("identity", req.header("Accept-Encoding"))
    }

    @Test
    fun `malformed URL throws before any IO`() = runTest {
        val factory = FakeFactory { req -> response(req, 200) }
        try {
            OkHttpProbeClient(factory).probe("::::not a url")
            org.junit.Assert.fail("malformed URL must throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("malformed"))
        }
        assertTrue(factory.requests.isEmpty())
    }

    // ---- CI-fix-30 (F09): the exact HTTP status on the result ----

    @Test
    fun `successful probe records the 206 status`() = runTest {
        val factory = FakeFactory { req ->
            response(req, 206, mapOf("Content-Range" to "bytes 0-0/100"))
        }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertEquals(206, result.httpStatus)
        assertNull(result.failureReason)
    }

    @Test
    fun `forbidden probe records the 403 status`() = runTest {
        val factory = FakeFactory { req -> response(req, 403) }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertEquals(403, result.httpStatus)
        assertEquals("FORBIDDEN", result.failureReason)
    }

    @Test
    fun `transport failure records no status`() = runTest {
        val factory = FakeFactory { req -> throw java.io.IOException("no route") }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertNull(result.httpStatus)
        assertEquals("NETWORK_ERROR", result.failureReason)
    }

    // CI-fix-32 (F09): the HEAD fallback used to build a BARE request —
    // no User-Agent, no Referer, no Accept — so a host that 403s bare
    // requests failed the fallback even when the ranged GET's headers
    // would have succeeded. The caller's headers travel here too.
    @Test
    fun `HEAD fallback carries the probe headers`() = runTest {
        val factory = FakeFactory { req ->
            if (req.method == "GET") throw java.io.IOException("no route")
            response(req, 200, mapOf("Content-Length" to "424"))
        }
        val result = OkHttpProbeClient(factory).probe(
            "http://h.test/file.bin",
            mapOf(
                "User-Agent" to "TestUA/1.0",
                "Referer" to "http://h.test/page",
                "Accept" to "*/*",
            ),
        )
        assertNull(result.failureReason)
        assertEquals(424L, result.totalBytes)
        assertEquals(2, factory.requests.size)
        val head = factory.requests[1]
        assertEquals("HEAD", head.method)
        assertEquals("TestUA/1.0", head.header("User-Agent"))
        assertEquals("http://h.test/page", head.header("Referer"))
        assertEquals("*/*", head.header("Accept"))
    }

    /**
     * CI-fix-38 (Fix 4b): the HEAD fallback's `Accept-Ranges: bytes`
     * + `Content-Length` is range-proven — the same server that
     * answers 200 to a ranged GET (no 206) still advertises byte
     * ranges, and treating it as range-less strands the download in
     * STREAM on every such link. The control (HEAD without
     * Accept-Ranges) stays range-less — see the HEAD-fallback test
     * above, whose HEAD response carries no Accept-Ranges header.
     */
    @Test
    fun `HEAD fallback with accept-ranges and content-length is range proven`() = runTest {
        val factory = FakeFactory { req ->
            if (req.method == "GET") throw java.io.IOException("no route")
            response(req, 200, mapOf("Accept-Ranges" to "bytes", "Content-Length" to "424"))
        }
        val result = OkHttpProbeClient(factory).probe("http://h.test/file.bin")
        assertNull(result.failureReason)
        assertTrue("Accept-Ranges: bytes + Content-Length must prove ranges", result.rangeSupported)
        assertEquals(424L, result.totalBytes)
    }
}
