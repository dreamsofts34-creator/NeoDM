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
 */
class VsFakeTransport {
    private data class FakeBody(val bytes: ByteArray, val contentType: String)

    private val bodies = ConcurrentHashMap<String, FakeBody>()
    private val requestCounts = ConcurrentHashMap<String, AtomicInteger>()

    fun text(url: String, body: String, contentType: String = "text/plain") {
        bodies[url] = FakeBody(body.toByteArray(Charsets.UTF_8), contentType)
    }

    fun bytes(url: String, bytes: ByteArray, contentType: String = "application/octet-stream") {
        bodies[url] = FakeBody(bytes, contentType)
    }

    fun requestCount(url: String): Int = requestCounts[url]?.get() ?: 0

    fun totalRequests(): Int = requestCounts.values.sumOf { it.get() }

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handle(chain.request()) })
        .build()

    private fun handle(request: Request): Response {
        val url = request.url.toString()
        requestCounts.computeIfAbsent(url) { AtomicInteger() }.incrementAndGet()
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

    private fun errorResponse(request: Request, code: Int, message: String): Response {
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
