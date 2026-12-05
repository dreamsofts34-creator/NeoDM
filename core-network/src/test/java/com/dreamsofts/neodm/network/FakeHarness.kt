package com.dreamsofts.neodm.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * One logged request (method + path + Range/If-Range), for assertions like
 * "no byte range fetched twice" (SC-003).
 */
data class LoggedRequest(
    val method: String,
    val path: String,
    val range: String?,
    val ifRange: String?,
    val status: Int,
)

/** A scenario server the probe/engine tests run against. */
interface ScenarioServer : AutoCloseable {
    /** URL for a scenario's file, e.g. `http://127.0.0.1:PORT/range-ok/file.bin`. */
    fun url(scenario: String): String
    fun log(): List<LoggedRequest>
    fun expectedHash(generation: Int = 1): String
    fun fileSize(): Long
    fun reset()
}

/**
 * Where the tests get their server from. By default the embedded fake
 * ([FakeHarness]); when `NEODM_HARNESS_BASE_URL` is set (a real harness
 * started with `./gradlew :harness:run`), the tests run against the real
 * harness instead — same assertions, real server. `NEODM_HARNESS_FILE_SIZE`
 * must match the harness's `--file-size` (default 10 MiB there).
 */
object HarnessEnv {
    fun create(): ScenarioServer {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
        return if (real != null) {
            val size = System.getenv("NEODM_HARNESS_FILE_SIZE")?.toLongOrNull()
                ?: 10L * 1024 * 1024
            RealHarness(real.trimEnd('/'), size)
        } else {
            FakeHarness()
        }
    }
}

/** The real harness, reached over HTTP (log via `GET /__harness/log`). */
class RealHarness(
    private val baseUrl: String,
    private val size: Long,
) : ScenarioServer {
    private val client = OkHttpClient.Builder().followRedirects(false).build()

    override fun url(scenario: String): String = "$baseUrl/$scenario/file.bin"

    override fun log(): List<LoggedRequest> {
        val request = Request.Builder().url("$baseUrl/__harness/log").get().build()
        val json = client.newCall(request).execute().use { it.body.string() }
        // Entries: {"method":"GET","path":"/...","range":"bytes=.."|null,"status":200,...}
        val entries = mutableListOf<LoggedRequest>()
        val objectRegex = Regex("""\{[^{}]*\}""")
        for (match in objectRegex.findAll(json)) {
            val obj = match.value
            fun field(name: String): String? {
                val m = Regex(""""$name":"((?:[^"\\]|\\.)*)"""").find(obj)
                    ?: return null
                return m.groupValues[1].replace("\\\"", "\"")
            }
            fun nullableField(name: String): String? {
                if (Regex(""""$name":null""").containsMatchIn(obj)) return null
                return field(name)
            }
            val method = field("method") ?: continue
            val path = field("path") ?: continue
            val status = Regex(""""status":(\d+)""").find(obj)?.groupValues?.get(1)
                ?.toIntOrNull() ?: 0
            entries.add(
                LoggedRequest(method, path, nullableField("range"), null, status),
            )
        }
        return entries
    }

    override fun expectedHash(generation: Int): String =
        FakeHarness.deterministicSha256(size, generation)

    override fun fileSize(): Long = size

    /** No reset endpoint on the real harness — tests slice the log by path instead. */
    override fun reset() = Unit

    override fun close() {
        client.dispatcher.executorService.shutdown()
    }
}

/**
 * Embedded fake harness (JDK `HttpServer`, no new dependency) that
 * reproduces the fault-injection harness's scenario behaviours from
 * `harness/SCENARIOS.md` at a small file size (1 MiB default) so tests
 * stay fast. Deterministic bytes: byte at offset `i` is `i mod 256`
 * (generation 1) or `(i + 1) mod 256` (generation 2).
 *
 * Known limitation vs the real harness: `reset-connection` closes with a
 * clean FIN here, not a TCP RST (the JDK server cannot force RST) — the
 * engine treats both identically (both surface as `IOException`), and the
 * real RST path is covered by the harness's own `ScenarioContractTest`.
 */
class FakeHarness(
    private val size: Long = 1L * 1024 * 1024,
    private val slowRateBytesPerSec: Long = 256L * 1024,
) : ScenarioServer {

    companion object {
        /**
         * Engine-power (2026-12-05): the whole-file hash the
         * `"range-ignored"` scenario serves as its only validator
         * (`X-Goog-Hash: crc32c=...`, mirroring Google Drive's
         * video-download links). Same value as the engine harness —
         * keep the two in sync.
         */
        const val RANGE_IGNORED_CONTENT_HASH = "crc32c=ZmFrZS1jcmMzMmM="

        /**
         * Engine-power (2026-12-05): the hash a 206 response carries
         * for the RANGE it serves (not the whole file). The probe
         * must never capture it as `contentHash` — a range hash
         * compared against a stored whole-file hash would
         * false-mismatch every resume. Deliberately different from
         * [RANGE_IGNORED_CONTENT_HASH] so a captured range hash is
         * visibly wrong.
         */
        const val RANGE_CONTENT_HASH = "crc32c=cmFuZ2UtaGFzaA=="

        fun deterministicByte(offset: Long, generation: Int): Byte =
            ((offset + generation - 1) % 256).toByte()

        fun deterministicBytes(size: Long, generation: Int): ByteArray {
            val out = ByteArray(size.toInt())
            for (i in out.indices) out[i] = deterministicByte(i.toLong(), generation)
            return out
        }

        fun deterministicSha256(size: Long, generation: Int): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(64 * 1024)
            var remaining = size
            var offset = 0L
            while (remaining > 0) {
                val n = minOf(chunk.size.toLong(), remaining).toInt()
                for (i in 0 until n) chunk[i] = deterministicByte(offset + i, generation)
                digest.update(chunk, 0, n)
                offset += n
                remaining -= n
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private val requests = Collections.synchronizedList(mutableListOf<LoggedRequest>())
    private val rateLimitedServed = AtomicInteger(0)
    private val unavailableServed = AtomicInteger(0)
    private val generation = AtomicInteger(1)
    private val gzipBytes: ByteArray by lazy {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            gz.write(deterministicBytes(size, 1))
        }
        out.toByteArray()
    }

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange -> handle(exchange) }
        start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    override fun url(scenario: String): String = "$baseUrl/$scenario/file.bin"
    override fun log(): List<LoggedRequest> = requests.toList()
    override fun expectedHash(generation: Int): String = deterministicSha256(size, generation)
    override fun fileSize(): Long = size

    override fun reset() {
        requests.clear()
        rateLimitedServed.set(0)
        unavailableServed.set(0)
        generation.set(1)
    }

    override fun close() {
        server.stop(0)
    }

    // ---- request handling ----

    private val lastModified = "Wed, 01 Jan 2025 00:00:00 GMT"

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val method = exchange.requestMethod
        val range = exchange.requestHeaders.getFirst("Range")
        val ifRange = exchange.requestHeaders.getFirst("If-Range")
        val segments = path.split('/').filter { it.isNotEmpty() }
        try {
            when {
                path == "/redirect-chain/step2" -> {
                    respond(exchange, 302, method, path, range, ifRange, mapOf("Location" to "$baseUrl/range-ok/file.bin"), ByteArray(0))
                }
                path == "/redirect-loop/loop" -> {
                    respond(exchange, 302, method, path, range, ifRange, mapOf("Location" to "$baseUrl/redirect-loop/file.bin"), ByteArray(0))
                }
                segments.size == 2 && segments[1] == "file.bin" -> serveScenario(exchange, segments[0], method, path, range, ifRange)
                else -> {
                    val body = """{"error":"not_found","message":"no such path '$path'"}""".toByteArray()
                    respond(exchange, 404, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
                }
            }
        } catch (_: Exception) {
            try {
                exchange.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun serveScenario(
        exchange: HttpExchange,
        scenario: String,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
    ) {
        when (scenario) {
            "range-ok" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
            "no-range" -> serveFull(exchange, method, path, range, ifRange, acceptRanges = "none")
            "slow" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1, throttle = slowRateBytesPerSec)
            "dropped-connection" -> {
                if (range != null) serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                else serveTruncated(exchange, method, path, range, ifRange, declareLength = false)
            }
            "reset-connection" -> {
                // FIN here, not RST (see class doc) — same engine path.
                if (range != null) serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                else serveTruncated(exchange, method, path, range, ifRange, declareLength = false)
            }
            "mid-download-change" -> {
                val gen = generation.get()
                // Flip 1 → 2 when a response is planned to serve >= the
                // fault offset (50%) — at request time, like the real
                // harness: the response just served still carries
                // generation-1 content and ETag; the NEXT request sees 2.
                // A 1-byte probe never flips (its body is 1 byte).
                val planned = if (range == null) size else rangeLength(range)
                if (gen == 1 && planned != null && planned >= size / 2) {
                    generation.compareAndSet(1, 2)
                }
                serveRanged(exchange, method, path, range, ifRange, size, generation = gen, throttle = slowRateBytesPerSec)
            }
            "weak-etag" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1, weak = true)
            "gzip-range" -> serveGzip(exchange, method, path, range, ifRange)
            "chunked" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1, chunked = true)
            "head-405" -> {
                if (method == "HEAD") {
                    respond(exchange, 405, method, path, range, ifRange, mapOf("Allow" to "GET"), ByteArray(0))
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
            }
            "range-200" -> serveFull(exchange, method, path, range, ifRange, acceptRanges = "bytes")
            // Engine-power (2026-12-05): the Google Drive
            // video-download host, as proven live — every request
            // answers 200 with the whole file, no ETag, no
            // Last-Modified, no Accept-Ranges, only `X-Goog-Hash` as
            // a validator.
            "range-ignored" -> serveRangeIgnored(exchange, method, path, range, ifRange)
            "out-of-range-416" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
            "truncated-body" -> {
                if (range != null) serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                else serveTruncated(exchange, method, path, range, ifRange, declareLength = true)
            }
            "rate-limited-429" -> {
                if (rateLimitedServed.getAndIncrement() == 0) {
                    val body = """{"error":"rate_limited","message":"slow down","retry_after":5}""".toByteArray()
                    respond(exchange, 429, method, path, range, ifRange, mapOf("Content-Type" to "application/json", "Retry-After" to "5"), body)
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
            }
            "unavailable-503" -> {
                if (unavailableServed.getAndIncrement() == 0) {
                    val body = """{"error":"unavailable","message":"try again later","retry_after":5}""".toByteArray()
                    respond(exchange, 503, method, path, range, ifRange, mapOf("Content-Type" to "application/json", "Retry-After" to "5"), body)
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
            }
            "disk-full" -> {
                val body = "simulated_disk_full: simulated storage failure".toByteArray()
                respond(exchange, 507, method, path, range, ifRange, mapOf("Content-Type" to "text/plain; charset=utf-8"), body)
            }
            "signed-url-expiry" -> {
                val body = """{"error":"link_expired","message":"signed URL expired"}""".toByteArray()
                respond(exchange, 410, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
            }
            "redirect-chain" -> {
                respond(exchange, 302, method, path, range, ifRange, mapOf("Location" to "$baseUrl/redirect-chain/step2"), ByteArray(0))
            }
            "redirect-loop" -> {
                respond(exchange, 302, method, path, range, ifRange, mapOf("Location" to "$baseUrl/redirect-loop/loop"), ByteArray(0))
            }
            else -> {
                val body = """{"error":"unknown_scenario","message":"unknown scenario '$scenario'"}""".toByteArray()
                respond(exchange, 404, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
            }
        }
    }

    private fun strongEtag(gen: Int): String = "\"$size-$gen\""
    private fun weakEtag(gen: Int): String = "W/\"$size-$gen\""

    private fun fileHeaders(gen: Int, weak: Boolean, acceptRanges: String = "bytes"): Map<String, String> =
        mapOf(
            "Accept-Ranges" to acceptRanges,
            "ETag" to if (weak) weakEtag(gen) else strongEtag(gen),
            "Last-Modified" to lastModified,
            "Content-Type" to "application/octet-stream",
        )

    /** Length of the byte range a `Range` header asks for (full size when absent/unparseable). */
    private fun rangeLength(range: String?): Long? {
        if (range == null) return size
        val parsed = parseRange(range, size) ?: return size
        if (parsed.first == -1L) return null
        return parsed.second - parsed.first + 1
    }

    /** Parses `Range: bytes=A-B` / `bytes=A-` against [size]; null = no/ignorable range. */
    private fun parseRange(range: String?, size: Long): Pair<Long, Long>? {
        if (range == null) return null
        val spec = range.trim().removePrefix("bytes=").trim()
        if (',' in spec) return null
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).trim().toLongOrNull() ?: return null
        val endText = spec.substring(dash + 1).trim()
        val end = if (endText.isEmpty()) size - 1 else endText.toLongOrNull() ?: return null
        if (start > end || start >= size) return Pair(-1, -1) // unsatisfiable
        return start to minOf(end, size - 1)
    }

    private fun ifRangeAllows(ifRange: String?, gen: Int): Boolean {
        if (ifRange == null) return true
        val value = ifRange.trim()
        if (value.isEmpty()) return true
        if (value.startsWith("W/")) return false
        if (value.startsWith("\"")) return value == strongEtag(gen)
        return value == lastModified // HTTP-date: matches when unchanged
    }

    private fun serveRanged(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        size: Long,
        generation: Int,
        weak: Boolean = false,
        throttle: Long? = null,
        chunked: Boolean = false,
    ) {
        val headers = fileHeaders(generation, weak).toMutableMap()
        val parsed = parseRange(range, size)
        if (parsed != null && parsed.first == -1L) {
            headers["Content-Range"] = "bytes */$size"
            respond(exchange, 416, method, path, range, ifRange, headers, ByteArray(0))
            return
        }
        if (parsed == null || !ifRangeAllows(ifRange, generation)) {
            serveBody(exchange, method, path, range, ifRange, headers, 200, deterministicBytes(size, generation), throttle, chunked)
            return
        }
        val (start, end) = parsed
        headers["Content-Range"] = "bytes $start-$end/$size"
        // Engine-power (2026-12-05): the 206 carries a hash for the
        // RANGE it serves — the probe must not capture it (see
        // RANGE_CONTENT_HASH). A server that hashes ranges is real;
        // the whole-file hash lives on 200s only.
        headers["X-Goog-Hash"] = RANGE_CONTENT_HASH
        val slice = deterministicBytes(size, generation).copyOfRange(start.toInt(), (end + 1).toInt())
        serveBody(exchange, method, path, range, ifRange, headers, 206, slice, throttle, chunked)
    }

    private fun serveGzip(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
    ) {
        val gz = gzipBytes
        val headers = mutableMapOf(
            "Accept-Ranges" to "bytes",
            "ETag" to "\"${gz.size}-1\"",
            "Last-Modified" to lastModified,
            "Content-Type" to "application/octet-stream",
            "Content-Encoding" to "gzip",
        )
        val parsed = parseRange(range, gz.size.toLong())
        if (parsed != null && parsed.first == -1L) {
            headers["Content-Range"] = "bytes */${gz.size}"
            respond(exchange, 416, method, path, range, ifRange, headers, ByteArray(0))
            return
        }
        if (parsed == null || !ifRangeAllows(ifRange, 1)) {
            serveBody(exchange, method, path, range, ifRange, headers, 200, gz, null, false)
            return
        }
        val (start, end) = parsed
        headers["Content-Range"] = "bytes $start-$end/${gz.size}"
        serveBody(exchange, method, path, range, ifRange, headers, 206, gz.copyOfRange(start.toInt(), (end + 1).toInt()), null, false)
    }

    private fun serveFull(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        acceptRanges: String,
    ) {
        serveBody(
            exchange, method, path, range, ifRange,
            fileHeaders(1, weak = false, acceptRanges = acceptRanges),
            200, deterministicBytes(size, 1), null, false,
        )
    }

    /**
     * Engine-power (2026-12-05): the range-ignoring host — 200 with
     * the whole file on every request, no ETag, no Last-Modified, no
     * Accept-Ranges, only the `X-Goog-Hash` whole-file hash. The
     * probe must capture the hash on the 200 (and never on a 206).
     */
    private fun serveRangeIgnored(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
    ) {
        serveBody(
            exchange, method, path, range, ifRange,
            mapOf(
                "X-Goog-Hash" to RANGE_IGNORED_CONTENT_HASH,
                "Content-Type" to "application/octet-stream",
            ),
            200, deterministicBytes(size, 1), null, false,
        )
    }

    /** Streams half the file, then closes mid-body (FIN) — a dropped connection. */
    private fun serveTruncated(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        declareLength: Boolean,
    ) {
        val headers = fileHeaders(1, weak = false).toMutableMap()
        headers["Connection"] = "close"
        val body = deterministicBytes(size, 1)
        val half = (size / 2).toInt()
        log(method, path, range, ifRange, 200)
        if (declareLength) {
            exchange.responseHeaders.apply {
                headers.forEach { (k, v) -> set(k, v) }
            }
            exchange.sendResponseHeaders(200, size)
        } else {
            exchange.responseHeaders.apply {
                headers.forEach { (k, v) -> set(k, v) }
            }
            exchange.sendResponseHeaders(200, 0) // chunked, no Content-Length
        }
        exchange.responseBody.use { out ->
            out.write(body, 0, half)
            out.flush()
        }
        exchange.close()
    }

    private fun serveBody(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        headers: Map<String, String>,
        status: Int,
        body: ByteArray,
        throttle: Long?,
        chunked: Boolean,
    ) {
        log(method, path, range, ifRange, status)
        exchange.responseHeaders.apply {
            headers.forEach { (k, v) -> set(k, v) }
        }
        if (method == "HEAD") {
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
            return
        }
        exchange.sendResponseHeaders(status, if (chunked) 0 else body.size.toLong())
        exchange.responseBody.use { out ->
            if (throttle == null) {
                out.write(body)
            } else {
                // 8 KiB chunks with sleeps to hit the throttle rate.
                val chunk = 8 * 1024
                var offset = 0
                while (offset < body.size) {
                    val n = minOf(chunk, body.size - offset)
                    out.write(body, offset, n)
                    out.flush()
                    offset += n
                    if (offset < body.size) {
                        Thread.sleep((n * 1_000L) / throttle)
                    }
                }
            }
            out.flush()
        }
    }

    private fun respond(
        exchange: HttpExchange,
        status: Int,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        headers: Map<String, String>,
        body: ByteArray,
    ) {
        log(method, path, range, ifRange, status)
        exchange.responseHeaders.apply {
            headers.forEach { (k, v) -> set(k, v) }
        }
        if (method == "HEAD") {
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
            return
        }
        exchange.sendResponseHeaders(status, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    private fun log(method: String, path: String, range: String?, ifRange: String?, status: Int) {
        requests.add(LoggedRequest(method, path, range, ifRange, status))
    }
}
