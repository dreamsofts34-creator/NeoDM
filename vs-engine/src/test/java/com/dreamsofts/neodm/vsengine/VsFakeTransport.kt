package com.dreamsofts.neodm.vsengine

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * In-memory HTTP transport for module tests: no sockets, no network.
 * Register a canned body per URL; the handler honours `Range` headers
 * (206 + Content-Range + the sliced bytes) so Range/download tests behave
 * like a real server. Every request is counted per URL so tests can assert
 * probe-once behaviour.
 *
 * Lane G1 additions: canned redirects ([redirect]), canned error statuses
 * ([errorStatus]), request-aware responders ([respond]) and per-URL
 * header recording ([lastHeaders]) — the regression tests for the
 * build-11 "Unable to fetch HLS playlist" fix need all four (a 302
 * variant playlist, a 403 referer-gated playlist, and proof that
 * credentials are stripped on a cross-host hop).
 */
class VsFakeTransport {
    private data class FakeBody(val bytes: ByteArray, val contentType: String)

    private val bodies = ConcurrentHashMap<String, FakeBody>()
    private val requestCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val redirects = ConcurrentHashMap<String, Pair<String, Int>>()
    private val errorStatuses = ConcurrentHashMap<String, Pair<Int, String>>()
    private val responders = ConcurrentHashMap<String, (Request) -> Response?>()
    private val lastHeaders = ConcurrentHashMap<String, Map<String, String>>()

    fun text(url: String, body: String, contentType: String = "text/plain") {
        bodies[url] = FakeBody(body.toByteArray(Charsets.UTF_8), contentType)
    }

    fun bytes(url: String, bytes: ByteArray, contentType: String = "application/octet-stream") {
        bodies[url] = FakeBody(bytes, contentType)
    }

    /** Answer `from` with a redirect to `to` (default 302). */
    fun redirect(from: String, to: String, status: Int = 302) {
        redirects[from] = to to status
    }

    /** Answer `url` with a canned non-200 status and body. */
    fun errorStatus(url: String, code: Int, body: String = "") {
        errorStatuses[url] = code to body
    }

    /**
     * Request-aware responder: return a response to serve, or null to
     * fall through to the canned bodies / 404. Used for referer-gated
     * playlists (200 only when the request carries the right Referer).
     */
    fun respond(url: String, responder: (Request) -> Response?) {
        responders[url] = responder
    }

    fun requestCount(url: String): Int = requestCounts[url]?.get() ?: 0

    /** Headers of the most recent request to `url` (empty when never requested). */
    fun lastHeaders(url: String): Map<String, String> = lastHeaders[url].orEmpty()

    fun totalRequests(): Int = requestCounts.values.sumOf { it.get() }

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handle(chain.request()) })
        .build()

    fun okResponse(request: Request, body: String, contentType: String = "text/plain"): Response {
        val bytes = body.toByteArray(Charsets.UTF_8)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", contentType)
            .header("Content-Length", bytes.size.toString())
            .body(bytes.toResponseBody(contentType.toMediaType()))
            .build()
    }

    private fun handle(request: Request): Response {
        val url = request.url.toString()
        requestCounts.computeIfAbsent(url) { AtomicInteger() }.incrementAndGet()
        lastHeaders[url] = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply {
            request.headers.toMultimap().forEach { (name, values) ->
                put(name, values.firstOrNull().orEmpty())
            }
        }
        responders[url]?.invoke(request)?.let { return it }
        redirects[url]?.let { (to, status) ->
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Redirect")
                .header("Location", to)
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }
        errorStatuses[url]?.let { (code, body) ->
            return errorResponse(request, code, body.ifBlank { "error $code" })
        }
        val body = bodies[url] ?: return errorResponse(request, 404, "not found")
        val range = request.header("Range")
        if (range != null) {
            val m = Regex("""bytes=(\d+)-(\d*)""").find(range)
            if (m != null) {
                val start = m.groupValues[1].toLong().coerceIn(0L, body.bytes.size.toLong())
                val end = m.groupValues[2].toLongOrNull()?.coerceIn(start, body.bytes.size.toLong() - 1)
                    ?: (body.bytes.size.toLong() - 1)
                val slice = body.bytes.copyOfRange(start.toInt(), (end + 1).toInt())
                return Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Type", body.contentType)
                    .header("Content-Range", "bytes $start-$end/${body.bytes.size}")
                    .header("Content-Length", slice.size.toString())
                    .body(slice.toResponseBody(body.contentType.toMediaType()))
                    .build()
            }
            return errorResponse(request, 416, "range not satisfiable")
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", body.contentType)
            .header("Content-Length", body.bytes.size.toString())
            .body(body.bytes.toResponseBody(body.contentType.toMediaType()))
            .build()
    }

    fun errorResponse(request: Request, code: Int, message: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(message)
            .header("Content-Type", "text/plain")
            .body(message.toResponseBody("text/plain".toMediaType()))
            .build()
    }
}
