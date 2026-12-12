package com.dreamsofts.neodm.engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * One logged request (method + path + Range/If-Range), for assertions like
 * "no byte range fetched twice" (SC-003). [bytesServed] is the bytes the
 * server actually wrote before the response ended (or the client closed
 * it) — for a steal, the victim's entry ends near the clip point, so the
 * *served* intervals (not the requested ranges, which overlap by
 * construction: the victim asked for its whole segment before the split
 * point existed) are what prove no byte was fetched twice.
 */
data class LoggedRequest(
    val method: String,
    val path: String,
    val range: String?,
    val ifRange: String?,
    val status: Int,
    val bytesServed: Long = 0,
    /**
     * Phase 3.14 (T096): the whitelisted request headers — Referer /
     * User-Agent verbatim, auth/cookie as presence only. The real
     * harness flattens them from the request log JSON; the in-process
     * fake reads them off the exchange.
     */
    val referer: String? = null,
    val userAgent: String? = null,
    val hasAuthorization: Boolean = false,
    val hasCookie: Boolean = false,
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
 *
 * The sandbox recipe (`sandbox/run-build.sh`) does NOT forward environment
 * variables into the container, so the same two values are also accepted
 * as Gradle system properties (`-Dneodm.harness.baseUrl=...`,
 * `-Dneodm.harness.fileSize=...`, forwarded to the test JVM by the
 * `core-engine` build script). Environment variables win when both are set.
 */
object HarnessEnv {
    fun create(): ScenarioServer {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return if (real != null) {
            val size = System.getenv("NEODM_HARNESS_FILE_SIZE")?.toLongOrNull()
                ?: System.getProperty("neodm.harness.fileSize")?.toLongOrNull()
                ?: 10L * 1024 * 1024
            RealHarness(real.trimEnd('/'), size)
        } else {
            FakeHarness()
        }
    }

    /** `true` when the tests run against the real harness (not the embedded fake). */
    fun isReal(): Boolean = create() is RealHarness
}

/** The real harness, reached over HTTP (log via `GET /__harness/log`). */
class RealHarness(
    private val baseUrl: String,
    private val size: Long,
) : ScenarioServer {
    private val client = OkHttpClient.Builder().followRedirects(false).build()

    override fun url(scenario: String): String = "$baseUrl/$scenario/file.bin"

    /**
     * `tls-both` URL for a scenario (T015 rule): from the cleartext base
     * URL, replace the scheme with `https` and the port with the
     * `tlsBothPort` from T002 (18445). No new env var.
     */
    fun tlsBothUrl(scenario: String): String {
        val parsed = java.net.URL(baseUrl)
        return "https://${parsed.host}:18445/$scenario/file.bin"
    }

    /**
     * `h2-only` URL for a scenario (T035 rule): from the cleartext base
     * URL, replace the scheme with `https` and the port with the h2
     * listener port (18444). No new env var.
     */
    fun h2OnlyUrl(scenario: String): String {
        val parsed = java.net.URL(baseUrl)
        return "https://${parsed.host}:18444/$scenario/file.bin"
    }

    /**
     * Phase 2.9: the harness FTP control port — env
     * `NEODM_HARNESS_FTP_PORT` / sysprop `neodm.harness.ftpPort`,
     * default 18021 (the `--ftp-port` default). Same pattern as the
     * 2.6 `connectionLimit` override.
     */
    fun ftpPort(): Int = System.getenv("NEODM_HARNESS_FTP_PORT")?.toIntOrNull()
        ?: System.getProperty("neodm.harness.ftpPort")?.toIntOrNull()
        ?: 18021

    /** Phase 2.9: FTP URL for a harness path, e.g. `ftp://127.0.0.1:18021/file.bin`. */
    fun ftpUrl(path: String): String {
        val parsed = java.net.URL(baseUrl)
        return "ftp://${parsed.host}:${ftpPort()}/${path.trimStart('/')}"
    }

    /** Phase 2.9: FTPS URL for a harness path (explicit TLS on the same port). */
    fun ftpsUrl(path: String): String {
        val parsed = java.net.URL(baseUrl)
        return "ftps://${parsed.host}:${ftpPort()}/${path.trimStart('/')}"
    }

    /** Phase 2.10: the cleartext HTTP file-server port (from the base URL). */
    fun httpPort(): Int = java.net.URL(baseUrl).port

    /**
     * Phase 2.10: the harness proxy ports — env
     * `NEODM_HARNESS_HTTP_PROXY_PORT` (etc.) / sysprop
     * `neodm.harness.httpProxyPort` (etc.), defaults are the
     * `--http-proxy-port` / `--http-proxy-port2` /
     * `--http-proxy-auth-port` / `--socks-proxy-port` defaults
     * (18031 / 18032 / 18033 / 18034). Same pattern as the 2.9
     * `ftpPort` override.
     */
    fun httpProxyPort(): Int = System.getenv("NEODM_HARNESS_HTTP_PROXY_PORT")?.toIntOrNull()
        ?: System.getProperty("neodm.harness.httpProxyPort")?.toIntOrNull()
        ?: 18031

    fun httpProxyPort2(): Int = System.getenv("NEODM_HARNESS_HTTP_PROXY_PORT2")?.toIntOrNull()
        ?: System.getProperty("neodm.harness.httpProxyPort2")?.toIntOrNull()
        ?: 18032

    fun httpProxyAuthPort(): Int = System.getenv("NEODM_HARNESS_HTTP_PROXY_AUTH_PORT")?.toIntOrNull()
        ?: System.getProperty("neodm.harness.httpProxyAuthPort")?.toIntOrNull()
        ?: 18033

    fun socksProxyPort(): Int = System.getenv("NEODM_HARNESS_SOCKS_PROXY_PORT")?.toIntOrNull()
        ?: System.getProperty("neodm.harness.socksProxyPort")?.toIntOrNull()
        ?: 18034

    /** One proxy-log entry (`GET /__harness/proxy-log`). */
    data class ProxyLogEntry(
        val sequence: Long,
        val listenerPort: Int,
        val kind: String,
        val target: String,
        val method: String?,
        val status: Int,
        val bytesRelayed: Long,
    )

    /** `GET /__harness/proxy-log` parsed into [ProxyLogEntry]s, in sequence order. */
    fun proxyLog(): List<ProxyLogEntry> {
        val request = Request.Builder().url("$baseUrl/__harness/proxy-log").get().build()
        val json = client.newCall(request).execute().use { it.body.string() }
        val entries = mutableListOf<ProxyLogEntry>()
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
            val sequence = Regex(""""sequence":(\d+)""").find(obj)?.groupValues?.get(1)?.toLongOrNull()
                ?: continue
            val listenerPort = Regex(""""listenerPort":(\d+)""").find(obj)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            val kind = field("kind") ?: continue
            val target = field("target") ?: continue
            val status = Regex(""""status":(\d+)""").find(obj)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            val bytesRelayed = Regex(""""bytesRelayed":(\d+)""").find(obj)?.groupValues?.get(1)?.toLongOrNull()
                ?: 0
            entries.add(
                ProxyLogEntry(sequence, listenerPort, kind, target, nullableField("method"), status, bytesRelayed),
            )
        }
        return entries
    }

    /** One FTP command-log entry (`GET /__harness/ftp-log`). */
    data class FtpLogEntry(
        val sequence: Long,
        val connectionId: Long,
        val command: String,
        val argument: String?,
        val replyCode: Int,
        val tls: Boolean,
        val bytesServed: Long,
    )

    /** `GET /__harness/ftp-log` parsed into [FtpLogEntry]s, in sequence order. */
    fun ftpLog(): List<FtpLogEntry> {
        val request = Request.Builder().url("$baseUrl/__harness/ftp-log").get().build()
        val json = client.newCall(request).execute().use { it.body.string() }
        val entries = mutableListOf<FtpLogEntry>()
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
            val sequence = Regex(""""sequence":(\d+)""").find(obj)?.groupValues?.get(1)?.toLongOrNull()
                ?: continue
            val connectionId = Regex(""""connectionId":(\d+)""").find(obj)?.groupValues?.get(1)?.toLongOrNull()
                ?: continue
            val command = field("command") ?: continue
            val replyCode = Regex(""""replyCode":(\d+)""").find(obj)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            val tls = Regex(""""tls":(true|false)""").find(obj)?.groupValues?.get(1) == "true"
            val bytesServed = Regex(""""bytesServed":(\d+)""").find(obj)?.groupValues?.get(1)?.toLongOrNull()
                ?: 0
            entries.add(
                FtpLogEntry(sequence, connectionId, command, nullableField("argument"), replyCode, tls, bytesServed),
            )
        }
        return entries
    }

    /** One TCP accept recorded by the harness (`GET /__harness/connections`). */
    data class ConnectionEntry(
        val sequence: Long,
        val remotePort: Int,
        val listener: String,
    )

    /** `GET /__harness/connections` parsed into [ConnectionEntry]s, in sequence order. */
    fun connections(): List<ConnectionEntry> {
        val json = connectionsJson()
        val entries = mutableListOf<ConnectionEntry>()
        val objectRegex = Regex("""\{[^{}]*\}""")
        for (match in objectRegex.findAll(json)) {
            val obj = match.value
            val sequence = Regex(""""sequence":(\d+)""").find(obj)?.groupValues?.get(1)?.toLongOrNull()
                ?: continue
            val remotePort = Regex(""""remotePort":(\d+)""").find(obj)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            val listener = Regex(""""listener":"((?:[^"\\]|\\.)*)"""").find(obj)?.groupValues?.get(1)
                ?: continue
            entries.add(ConnectionEntry(sequence, remotePort, listener))
        }
        return entries
    }

    /** `GET /__harness/connections` (JSON) via the cleartext base URL. */
    fun connectionsJson(): String {
        val request = Request.Builder().url("$baseUrl/__harness/connections").get().build()
        return client.newCall(request).execute().use { it.body.string() }
    }

    /**
     * Issue a signed URL via `GET /__harness/sign` (returns the `url`
     * field). The issued URL is valid for the harness's signed-URL TTL
     * (default 30 s); a test that needs an EXPIRED one waits it out.
     */
    fun signUrl(scenario: String, file: String = "file.bin"): String {
        val request = Request.Builder()
            .url("$baseUrl/__harness/sign?scenario=$scenario&file=$file").get().build()
        val json = client.newCall(request).execute().use { it.body.string() }
        return Regex(""""url":"((?:[^"\\]|\\.)*)"""").find(json)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")
            ?: error("sign endpoint returned no url: $json")
    }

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
            val bytesServed = Regex(""""bytesServed":(\d+)""").find(obj)?.groupValues?.get(1)
                ?.toLongOrNull() ?: 0
            entries.add(
                LoggedRequest(
                    method, path, nullableField("range"), nullableField("ifRange"), status, bytesServed,
                    referer = nullableField("referer"),
                    userAgent = nullableField("userAgent"),
                    hasAuthorization = Regex("\"hasAuthorization\":true").containsMatchIn(obj),
                    hasCookie = Regex("\"hasCookie\":true").containsMatchIn(obj),
                ),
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
    /**
     * Phase 2.6 (T031): the `connection-limit` scenario's limit — the
     * N+1th concurrent connection answers 403
     * `{"error":"connection_limit"}`. Default 2 (the 2.4 mirror). The
     * real harness takes the same value from
     * `--connection-limit` at startup (default 2).
     */
    private val connectionLimit: Int = 2,
) : ScenarioServer {

    companion object {
        /**
         * Engine-power (2026-12-05): the whole-file hash the
         * `"range-ignored"` scenario serves as its only validator
         * (`X-Goog-Hash: crc32c=...`, mirroring Google Drive's
         * video-download links). An opaque fixed string — the engine
         * compares it for identity, never decodes it.
         */
        const val RANGE_IGNORED_CONTENT_HASH = "crc32c=ZmFrZS1jcmMzMmM="

        fun deterministicByte(offset: Long, generation: Int): Byte =
            ((offset + generation - 1) % 256).toByte()

        fun deterministicBytes(size: Long, generation: Int): ByteArray {
            val out = ByteArray(size.toInt())
            for (i in out.indices) out[i] = deterministicByte(i.toLong(), generation)
            return out
        }

        /**
         * CI-36 fix: generate only the requested byte range, never the
         * whole file. `deterministicByte` depends only on the absolute
         * offset, so the slice `[start, endExclusive)` is byte-identical
         * to `deterministicBytes(size).copyOfRange(start, endExclusive)`
         * — but allocates the slice (<= 8 MiB) instead of the whole file
         * (64/256 MiB). The old form allocated a fresh full-size array
         * per request; with 8 concurrent segments on a 64 MiB file that
         * is 512 MiB of live arrays in a 512 MiB test heap, so the server
         * handlers stalled and some segment requests never got a response
         * — the download froze mid-flight (diagnosed via thread dump:
         * workers blocked in OkHttp readResponseHeaders, server never
         * logged their ranges). No served byte changes.
         */
        fun deterministicBytesRange(start: Long, endExclusive: Long, generation: Int): ByteArray {
            val out = ByteArray((endExclusive - start).toInt())
            for (i in out.indices) out[i] = deterministicByte(start + i, generation)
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
    // Phase 2.4 (T023/T024, `connection-limit` mirror): concurrent
    // in-flight requests, the first-403 flag, and the max concurrency
    // observed once the system has drained back to the limit after the
    // first 403 — the measurable form of "never more than N concurrent
    // connections after the evidence is emitted" (the initial burst is
    // launched before any response arrives, so it cannot know the limit
    // yet; the cap governs relaunches, which is what this measures).
    private val concurrentRequests = AtomicInteger(0)
    private val first403Served = java.util.concurrent.atomic.AtomicBoolean(false)
    private val quiescedAfter403 = java.util.concurrent.atomic.AtomicBoolean(false)
    private val maxConcurrentAfterQuiesce = AtomicInteger(0)
    private val forbiddenAllServed = AtomicInteger(0)
    // Phase 2.11 (T066): captive-portal counters — mirrors
    // NetworkScenarios.captivePortal() in the real harness. The portal
    // page bytes below are the same literal as
    // NetworkScenarios.PORTAL_HTML — keep the two in sync.
    private val portalAlwaysServed = AtomicInteger(0)
    private val portalTransferServed = AtomicInteger(0)
    // B13 (CP-ENG-4, P1-ENG-9): the `206-no-cr-once` omission — set
    // once the first non-probe ranged request has been served without
    // Content-Range; every later ranged request serves it normally.
    private val noCrOnceServed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The captive-portal sign-in page (same bytes as the real harness). */
    private val portalHtmlBytes: ByteArray =
        ("<!DOCTYPE html><html><head><title>Wi-Fi sign-in required</title></head>" +
            "<body><h1>Wi-Fi sign-in required</h1><p>Sign in to continue.</p></body></html>")
            .toByteArray(Charsets.UTF_8)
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
        concurrentRequests.set(0)
        first403Served.set(false)
        quiescedAfter403.set(false)
        maxConcurrentAfterQuiesce.set(0)
        forbiddenAllServed.set(0)
        portalAlwaysServed.set(0)
        portalTransferServed.set(0)
        noCrOnceServed.set(false)
    }

    /**
     * Phase 2.4 (T024): the max concurrent `connection-limit` requests
     * observed after the system drained back to the limit following the
     * first 403 — 0 when no 403 was served. The test asserts this is ≤
     * the limit (2): the engine's per-run host-limit cap governs every
     * relaunch after the evidence.
     */
    fun maxConcurrentAfterEvidence(): Int = maxConcurrentAfterQuiesce.get()

    override fun close() {
        server.stop(0)
        // CI-fix-33: shut the executor down too — server.stop() does
        // not touch it, so every harness leaked a cached pool
        // (non-daemon threads, 60 s idle keep-alive). A full
        // :core-engine run creates hundreds of harnesses; a mid-suite
        // thread dump showed 99 live pool threads, all idle — pure
        // scheduler/memory pressure on the timing-sensitive tests.
        // (RealHarness.close() already shuts its client's dispatcher
        // down the same way.)
        (server.executor as? ExecutorService)?.shutdown()
    }

    // ---- request handling ----

    private val lastModified = "Wed, 01 Jan 2025 00:00:00 GMT"

    private fun handle(exchange: HttpExchange) {
        val barePath = exchange.requestURI.path
        val method = exchange.requestMethod
        val range = exchange.requestHeaders.getFirst("Range")
        val ifRange = exchange.requestHeaders.getFirst("If-Range")
        // CI-36: the real harness logs path-WITH-query (Ktor
        // `req.pathWithQuery`), and the tests filter the log by the
        // `?t=` tag (`endsWith("/range-ok/file.bin?t=t019b")`). The fake
        // logged the bare path, so every tag filter matched nothing and
        // the 200/416/no-validators log assertions failed even though
        // the engine made the right requests. Log path-with-query to
        // match the real harness; routing still uses the bare path.
        val query = exchange.requestURI.rawQuery
        val path = if (query.isNullOrEmpty()) barePath else "$barePath?$query"
        val segments = barePath.split('/').filter { it.isNotEmpty() }
        try {
            when {
                barePath == "/redirect-chain/step2" -> {
                    respond(exchange, 302, method, path, range, ifRange, mapOf("Location" to "$baseUrl/range-ok/file.bin"), ByteArray(0))
                }
                barePath == "/redirect-loop/loop" -> {
                    respond(exchange, 302, method, path, range, ifRange, mapOf("Location" to "$baseUrl/redirect-loop/file.bin"), ByteArray(0))
                }
                segments.size == 2 && segments[1] == "file.bin" -> serveScenario(exchange, segments[0], method, path, range, ifRange)
                else -> {
                    val body = """{"error":"not_found","message":"no such path '$barePath'"}""".toByteArray()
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
            // Phase 2.7 (T039): the deterministic file with the byte at
            // size/2 flipped on every request, generation-1 ETag and
            // Content-Length — the engine downloads it as a normal file
            // and only verification catches it.
            "corrupted-byte" -> serveRanged(
                exchange, method, path, range, ifRange, size, generation = 1,
                flipAt = size / 2,
            )
            // Phase 2.11 (T066): captive portal — mirrors
            // NetworkScenarios.captivePortal() in the real harness.
            // Same ?mode= modes: always / transfer / genuine-html.
            "captive-portal" -> {
                val portalHeaders = mapOf(
                    "Content-Type" to "text/html; charset=utf-8",
                    "Cache-Control" to "no-store",
                )
                when (queryParam(exchange, "mode") ?: "always") {
                    "transfer" -> {
                        if (range == "bytes=0-0") {
                            serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                        } else if (portalTransferServed.getAndIncrement() == 0) {
                            respond(exchange, 200, method, path, range, ifRange, portalHeaders, portalHtmlBytes)
                        } else {
                            serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                        }
                    }
                    "genuine-html" -> {
                        // The HTML document IS the file: ranged serving
                        // over its bytes, with the HTML content type and
                        // a filename the engine derives as page.html.
                        val doc = portalHtmlBytes
                        val headers = mapOf(
                            "Accept-Ranges" to "bytes",
                            "ETag" to "\"portal-doc-1\"",
                            "Last-Modified" to lastModified,
                            "Content-Type" to "text/html; charset=utf-8",
                            "Content-Disposition" to "attachment; filename=\"page.html\"",
                        )
                        val parsed = parseRange(range, doc.size.toLong())
                        if (parsed != null && parsed.first == -1L) {
                            respond(
                                exchange, 416, method, path, range, ifRange,
                                headers + ("Content-Range" to "bytes */${doc.size}"), ByteArray(0),
                            )
                        } else if (parsed == null) {
                            serveBody(exchange, method, path, range, ifRange, headers, 200, doc, null, false)
                        } else {
                            val (start, end) = parsed
                            serveBody(
                                exchange, method, path, range, ifRange,
                                headers + ("Content-Range" to "bytes $start-$end/${doc.size}"),
                                206, doc.copyOfRange(start.toInt(), (end + 1).toInt()), null, false,
                            )
                        }
                    }
                    else -> {
                        if (portalAlwaysServed.getAndIncrement() == 0) {
                            respond(exchange, 200, method, path, range, ifRange, portalHeaders, portalHtmlBytes)
                        } else {
                            serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                        }
                    }
                }
            }
            "no-range" -> serveFull(exchange, method, path, range, ifRange, acceptRanges = "none")
            "slow" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1, throttle = slowRateBytesPerSec)
            // CI-13: the `slow-range` mirror — range-ok behavior, but
            // ONLY the request whose parsed Range start equals
            // `slowStart` is throttled to `slowRate` (real harness
            // FaultScenarios.kt, Phase 2.2). The probe (bytes=0-0) and
            // any thief range are never throttled, so exactly one
            // segment's connection is slow. Query defaults: slowStart
            // = fileSize - fileSize/4 (the last quarter), slowRate =
            // 4 MiB/s. A slow-host leg uses this scenario with no
            // query (defaults); without the mirror the fake 404s it
            // (unknown scenario) and the download never completes.
            "slow-range" -> {
                val slowStart = queryParam(exchange, "slowStart")?.toLongOrNull()
                    ?.takeIf { it >= 0 } ?: (size - size / 4)
                val slowRate = queryParam(exchange, "slowRate")?.toLongOrNull()
                    ?.takeIf { it > 0 } ?: (4L * 1024 * 1024)
                val parsed = parseRange(range, size)
                val start = if (parsed != null && parsed.first != -1L) parsed.first else null
                val throttle = if (start != null && start == slowStart) slowRate else null
                serveRanged(exchange, method, path, range, ifRange, size, generation = 1, throttle = throttle)
            }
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
            // B13 (CP-ENG-4, P1-ENG-7): the range-ignoring host that
            // PROBES 206-capable — the probe (`Range: bytes=0-0`)
            // gets a proper 206 with Content-Range, so the planner
            // splits; every segment GET (and the plain GET) gets 200
            // with the whole file. The engine must collapse the
            // per-segment slices into one slice + one single-stream
            // resume-by-skip (~2× the file, not ~N×).
            "range-200-after-probe" -> {
                if (range == "bytes=0-0") {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                } else {
                    serveFull(exchange, method, path, range, ifRange, acceptRanges = "bytes")
                }
            }
            // B13 (CP-ENG-4, P1-ENG-9): 206 WITHOUT Content-Range.
            // The probe (`Range: bytes=0-0`) gets a proper 206 with
            // Content-Range (so the planner proves ranges and the
            // resume asks by range); every other ranged request gets
            // a 206 with the range slice but no Content-Range header
            // — a malformed response (RFC 9110 §14) the engine must
            // treat as an offset mismatch, never splice. The `-once`
            // variant omits it only on the first non-probe ranged
            // request, so the restart's re-request serves correctly
            // and the download recovers.
            "206-no-cr" -> serveNoContentRange(exchange, method, path, range, ifRange, once = false)
            "206-no-cr-once" -> serveNoContentRange(exchange, method, path, range, ifRange, once = true)
            // B13 (CP-ENG-4, P2-ENG-1): chunked host with a late
            // declared length. The probe (`Range: bytes=0-0`) gets a
            // chunked 206 with no usable length (the probe's own
            // rule: chunked → totalBytes null), so the download runs
            // single-stream with an unknown total. The transfer
            // (plain GET) gets a chunked 200 that DECLARES
            // Content-Length = full size but writes only the first
            // half, then closes cleanly (terminating chunk) — a
            // clean EOF at half the declared length, which must not
            // complete as success.
            "chunked-declared" -> {
                if (range == "bytes=0-0") {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1, chunked = true)
                } else {
                    serveChunkedDeclared(exchange, method, path, range, ifRange)
                }
            }
            // B13 (CP-ENG-4, P2-ENG-8): the audio leg's second-run
            // host — generation-2 bytes at the same length, with a
            // generation-2 ETag. A leg seeded with generation-1
            // bytes + the generation-1 ETag must restart from 0 on
            // the validator mismatch instead of splicing the new
            // bytes onto the old prefix.
            "audio-v2" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 2)
            // Engine-power (2026-12-05): the Google Drive
            // video-download host, as proven live — every request
            // answers 200 with the whole file, no ETag, no
            // Last-Modified, no Accept-Ranges, only `X-Goog-Hash` as
            // a validator. The engine must resume by skipping the
            // durable prefix, never restart from zero.
            "range-ignored" -> serveRangeIgnored(exchange, method, path, range, ifRange)
            // Build 14 phone verdict, Bug 1 (2026-12-11): the same
            // host throttled to 256 KiB/s, so a resume-by-skip takes
            // seconds instead of milliseconds — a pause DURING the
            // skip is observable (the phone bug: the skip restarts
            // from byte 0 on every pause, and the row showed nothing
            // while it ran).
            "range-ignored-slow" -> serveRangeIgnored(
                exchange, method, path, range, ifRange,
                throttle = slowRateBytesPerSec,
            )
            "out-of-range-416" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
            "truncated-body" -> {
                if (range != null) serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                else serveTruncated(exchange, method, path, range, ifRange, declareLength = true)
            }
            "rate-limited-429" -> {
                if (rateLimitedServed.getAndIncrement() == 0) {
                    // Phase 2.4 (T046): a `retryAfter` query parameter
                    // overrides the default 5 s (e.g. `?retryAfter=600`
                    // proves the 300 s cap from recorded delays).
                    val retryAfter = queryParam(exchange, "retryAfter")?.toLongOrNull()
                        ?.takeIf { it > 0 } ?: 5L
                    val body = """{"error":"rate_limited","message":"slow down","retry_after":$retryAfter}""".toByteArray()
                    respond(exchange, 429, method, path, range, ifRange, mapOf("Content-Type" to "application/json", "Retry-After" to retryAfter.toString()), body)
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
            }
            "unavailable-503" -> {
                if (unavailableServed.getAndIncrement() == 0) {
                    val retryAfter = queryParam(exchange, "retryAfter")?.toLongOrNull()
                        ?.takeIf { it > 0 } ?: 5L
                    val body = """{"error":"unavailable","message":"try again later","retry_after":$retryAfter}""".toByteArray()
                    respond(exchange, 503, method, path, range, ifRange, mapOf("Content-Type" to "application/json", "Retry-After" to retryAfter.toString()), body)
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
            }
            "disk-full" -> {
                val body = "simulated_disk_full: simulated storage failure".toByteArray()
                respond(exchange, 507, method, path, range, ifRange, mapOf("Content-Type" to "text/plain; charset=utf-8"), body)
            }
            "connection-limit" -> {
                // Phase 2.4 (T023/T024) / 2.6 (T031): counts concurrent
                // connections; the N+1th answers 403
                // {"error":"connection_limit"}. Responses are throttled
                // (256 KiB/s) so the overlap is observable — unthrottled,
                // a 1 MiB file serves too fast for any concurrency to
                // exist. Concurrency after the first 403 drained back to
                // the limit is tracked for the T024 cap assertion.
                val now = concurrentRequests.incrementAndGet()
                if (quiescedAfter403.get()) {
                    maxConcurrentAfterQuiesce.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                }
                try {
                    if (now > connectionLimit) {
                        first403Served.set(true)
                        val body = """{"error":"connection_limit","message":"too many concurrent connections (limit $connectionLimit)"}""".toByteArray()
                        respond(exchange, 403, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
                    } else {
                        serveRanged(exchange, method, path, range, ifRange, size, generation = 1, throttle = slowRateBytesPerSec)
                    }
                } finally {
                    // CI-13: quiesce only on a FULL drain (count 0),
                    // not on count <= limit. The initial fan-out's 8
                    // requests arrive over a window; the 403s return
                    // fast and the count drops to the limit while the
                    // burst is still arriving, so a <= limit quiesce
                    // starts the metric mid-burst and the late
                    // arrivals (which the engine launched before any
                    // evidence existed) are spuriously counted toward
                    // the post-evidence max (5–7 against a limit of
                    // 4). A full drain means the burst is over; the
                    // relaunches and the second download that follow
                    // are exactly what the cap must govern.
                    if (concurrentRequests.decrementAndGet() == 0 && first403Served.get()) {
                        quiescedAfter403.set(true)
                    }
                }
            }
            // CI-13: the `presence-flip` mirror — ranged bytes, each
            // connection throttled to 2 MiB/s (8 connections on HIGH
            // tier ⇒ 16 MiB/s aggregate). The full-speed-when-away
            // bypass skips BOTH limiter buckets, so unthrottled the
            // download races at ~112 MiB/s on localhost and covers
            // the whole file inside one Progress-sample interval
            // (~0.5 s, stretched past 1 s by the 8-worker mutex
            // contention) — no observation instrument can catch it
            // mid-flight and the away window always overshoots to
            // completion. A 16 MiB/s aggregate bounds the overshoot
            // to ~8 MiB per sample interval, so the 8 MiB away target
            // and window 3 both stay observable on a 64 MiB file.
            // The per-download cap (2 MiB/s) still binds in windows
            // 1 and 3 — it is below the 16 MiB/s server rate — so the
            // test still measures cap vs bypass, only the bypass
            // ceiling is now the server, not the loopback.
            "presence-flip" -> serveRanged(exchange, method, path, range, ifRange, size, generation = 1, throttle = 2L * 1024 * 1024)
            "forbidden-first-request" -> {
                // Phase 2.4 (T023): every request 403s, probe included.
                val body = """{"error":"forbidden","message":"access forbidden"}""".toByteArray()
                respond(exchange, 403, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
            }
            "forbidden-with-referer" -> {
                // Build-13 phone verdict (2026-12-11): the twimg shape —
                // the host 403s any request carrying a (foreign) Referer
                // and serves normally without one. The probe must retry
                // without the Referer and the transfer must use the same
                // stripped set, or the download never completes.
                if (exchange.requestHeaders.getFirst("Referer") != null) {
                    val body = """{"error":"forbidden","message":"access forbidden"}""".toByteArray()
                    respond(exchange, 403, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
            }
            "transfer-forbidden-with-referer" -> {
                // B4 (CP-403, P1-ENG-6): the probe passes but the
                // transfer 403s on a Referer — per-path signed URLs,
                // or a host that only checks Referer on full GETs.
                // The probe is the Range 0-0 request; anything else
                // carrying a Referer 403s, and the same request
                // without one serves normally. The transfer must
                // strip-retry once instead of entering the 5-minute
                // refresh await.
                if (range == "bytes=0-0" || exchange.requestHeaders.getFirst("Referer") == null) {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                } else {
                    val body = """{"error":"forbidden","message":"access forbidden"}""".toByteArray()
                    respond(exchange, 403, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
                }
            }
            "transfer-forbidden-always" -> {
                // B4 (CP-403, P1-ENG-6): the probe passes but every
                // transfer request 403s — a genuinely expired link.
                // The transfer must still reach the refresh flow, as
                // today (the strip retry changes nothing when the
                // stripped request 403s too).
                if (range == "bytes=0-0") {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                } else {
                    val body = """{"error":"forbidden","message":"access forbidden"}""".toByteArray()
                    respond(exchange, 403, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
                }
            }
            "forbidden-all-connections" -> {
                // Phase 2.4 (T023): the first request serves normally
                // (the probe succeeds); every subsequent connection 403s.
                if (forbiddenAllServed.getAndIncrement() == 0) {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                } else {
                    val body = """{"error":"forbidden","message":"access forbidden"}""".toByteArray()
                    respond(exchange, 403, method, path, range, ifRange, mapOf("Content-Type" to "application/json"), body)
                }
            }
            "reset-on-connect" -> {
                // Phase 2.4 (T023): a ranged request starting at or after
                // the fault offset (50%) is closed before any response
                // byte. The JDK server cannot force a TCP RST, so this is
                // a FIN (see class doc): the engine sees "unexpected end
                // of stream" — an ordinary retryable failure, NOT host-
                // limit evidence. The real RST leg (HostLimitEvidence) is
                // proven against the real harness only; this mirror proves
                // the retryable recovery around a zero-byte connection.
                val parsed = parseRange(range, size)
                val start = if (parsed != null && parsed.first != -1L) parsed.first else null
                if (start != null && start >= size / 2) {
                    log(method, path, range, ifRange, 200)
                    exchange.close()
                } else {
                    serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
                }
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

    /** One query parameter from the request URI, or null when absent. */
    private fun queryParam(exchange: HttpExchange, name: String): String? {
        val query = exchange.requestURI.rawQuery ?: return null
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq < 0) continue
            if (part.substring(0, eq) == name) return part.substring(eq + 1)
        }
        return null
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
        /** Phase 2.7 (T039): absolute offset whose byte is flipped (+1 mod 256) in the served slice. */
        flipAt: Long? = null,
        /**
         * B13 (CP-ENG-4, P1-ENG-9): serve the 206 slice WITHOUT its
         * Content-Range header (a malformed 206). The 416 branch
         * keeps its header — only the 206 slice omits it.
         */
        omitContentRange: Boolean = false,
    ) {
        val headers = fileHeaders(generation, weak).toMutableMap()
        val parsed = parseRange(range, size)
        if (parsed != null && parsed.first == -1L) {
            headers["Content-Range"] = "bytes */$size"
            respond(exchange, 416, method, path, range, ifRange, headers, ByteArray(0))
            return
        }
        // The flip applies to the served slice, wherever it falls: the
        // full body when no Range is honoured, the range slice otherwise.
        // Slice-only generation (see deterministicBytesRange): the slice
        // bytes are identical to the old full-file-then-copy form, but
        // without the per-request full-file allocation (CI-36).
        if (parsed == null || !ifRangeAllows(ifRange, generation)) {
            val bytes = deterministicBytes(size, generation).also { body ->
                if (flipAt != null && flipAt in 0 until size) {
                    body[flipAt.toInt()] = (body[flipAt.toInt()] + 1).toByte()
                }
            }
            serveBody(exchange, method, path, range, ifRange, headers, 200, bytes, throttle, chunked)
            return
        }
        val (start, end) = parsed
        if (!omitContentRange) {
            headers["Content-Range"] = "bytes $start-$end/$size"
        }
        val slice = deterministicBytesRange(start, end + 1, generation).also { body ->
            if (flipAt != null && flipAt in start..end) {
                val at = (flipAt - start).toInt()
                body[at] = (body[at] + 1).toByte()
            }
        }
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
     * probe captures the hash on the 200; the resume re-probe
     * compares it; the transfer skips the durable prefix.
     */
    private fun serveRangeIgnored(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        throttle: Long? = null,
    ) {
        serveBody(
            exchange, method, path, range, ifRange,
            mapOf(
                "X-Goog-Hash" to RANGE_IGNORED_CONTENT_HASH,
                "Content-Type" to "application/octet-stream",
            ),
            200, deterministicBytes(size, 1), throttle, false,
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
        // CI-36: generate only the half that is actually written, not
        // the whole file (same slice-only reasoning as serveRanged).
        val half = (size / 2).toInt()
        val body = deterministicBytesRange(0, half.toLong(), 1)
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

    /**
     * B13 (CP-ENG-4, P1-ENG-9): a 206 whose slice is served WITHOUT
     * its Content-Range header. The probe (`Range: bytes=0-0`) always
     * gets the proper header (ranges must prove, or the resume never
     * asks by range); every other ranged request omits it — always
     * (`once = false`), or only on the first such request
     * (`once = true`, the restart's re-request then serves
     * correctly). A plain GET (no Range) is a normal 200, like
     * [serveRanged] without a range.
     */
    private fun serveNoContentRange(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        once: Boolean,
    ) {
        val parsed = parseRange(range, size)
        if (parsed == null || !ifRangeAllows(ifRange, 1)) {
            serveRanged(exchange, method, path, range, ifRange, size, generation = 1)
            return
        }
        val omit = if (range == "bytes=0-0") {
            false
        } else if (once) {
            // Gate fix 2026-12-12 (B13 gate): the one-time omission
            // must land on a segment whose offset is > 0 — the
            // offset-0 segment legitimately streams a CR-less 206
            // (fresh path, Content-Range irrelevant per the map), so
            // if it wins the first-request race no restart happens
            // and the doubled-range assertion flakes (seen in the
            // gate: run 1 doubled=1, run 2 doubled=0).
            parsed.first > 0 && !noCrOnceServed.getAndSet(true)
        } else {
            true
        }
        serveRanged(
            exchange, method, path, range, ifRange, size, generation = 1,
            omitContentRange = omit,
        )
    }

    /**
     * B13 (CP-ENG-4, P2-ENG-1): the `chunked-declared` transfer — a
     * 200 that declares `Content-Length` = full size but writes only
     * the first half, then closes cleanly. The response is chunked
     * (`sendResponseHeaders(200, 0)`), so the framing ends with the
     * terminating chunk — a CLEAN EOF at half the declared length,
     * not a dropped connection (which would raise an IOException
     * instead). The manually-set Content-Length header rides
     * alongside Transfer-Encoding: chunked; framing follows the
     * chunked encoding (RFC 9112 §6.3), while the header stays
     * readable as the late-arriving declared length.
     */
    private fun serveChunkedDeclared(
        exchange: HttpExchange,
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
    ) {
        val headers = fileHeaders(1, weak = false).toMutableMap()
        headers["Content-Length"] = size.toString()
        val half = (size / 2).toInt()
        val body = deterministicBytesRange(0, half.toLong(), 1)
        log(method, path, range, ifRange, 200, body.size.toLong())
        exchange.responseHeaders.apply {
            headers.forEach { (k, v) -> set(k, v) }
        }
        if (method == "HEAD") {
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
            return
        }
        exchange.sendResponseHeaders(200, 0) // chunked, no Content-Length framing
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
        val requestHeaders = exchange.requestHeaders
        log(
            method, path, range, ifRange, status,
            if (method == "HEAD") 0 else body.size.toLong(),
            referer = requestHeaders.getFirst("Referer"),
            userAgent = requestHeaders.getFirst("User-Agent"),
            hasAuthorization = requestHeaders.containsKey("Authorization"),
            hasCookie = requestHeaders.containsKey("Cookie"),
        )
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
        val requestHeaders = exchange.requestHeaders
        log(
            method, path, range, ifRange, status,
            if (method == "HEAD") 0 else body.size.toLong(),
            referer = requestHeaders.getFirst("Referer"),
            userAgent = requestHeaders.getFirst("User-Agent"),
            hasAuthorization = requestHeaders.containsKey("Authorization"),
            hasCookie = requestHeaders.containsKey("Cookie"),
        )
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

    private fun log(
        method: String,
        path: String,
        range: String?,
        ifRange: String?,
        status: Int,
        bytesServed: Long = 0,
        referer: String? = null,
        userAgent: String? = null,
        hasAuthorization: Boolean = false,
        hasCookie: Boolean = false,
    ) {
        requests.add(
            LoggedRequest(
                method, path, range, ifRange, status, bytesServed,
                referer = referer, userAgent = userAgent,
                hasAuthorization = hasAuthorization, hasCookie = hasCookie,
            ),
        )
    }
}
