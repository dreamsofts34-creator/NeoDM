package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.HarnessConfig
import com.dreamsofts.neodm.harness.RequestLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * One proxy-log entry (Phase 2.10, FR-1001/FR-1005). The log is the
 * SC-10.1–SC-10.3 proof instrument: every request a download makes
 * must appear here when a proxy is configured, and a bypassed
 * (loopback) download must not.
 *
 * - HTTP entries are logged once, when the response completes
 *   (the listener always answers `Connection: close`, so a request
 *   never lingers in keep-alive).
 * - SOCKS entries are logged when the CONNECT succeeds, with
 *   [bytesRelayed] updated live as the relay pumps ([ProxyLog.addBytes])
 *   — a SOCKS connection stays open in the client's pool after the
 *   download completes, so waiting for close would delay the entry
 *   past the test's assertion.
 *
 * No entry carries a credential value: the `Proxy-Authorization`
 * header is never recorded (only its presence decides the 407).
 */
data class ProxyLogEntry(
    val sequence: Long,
    val timestamp: Instant,
    /** The listener port that accepted the connection (which proxy this was). */
    val listenerPort: Int,
    /** `"http"` or `"socks"`. */
    val kind: String,
    /** Target `host:port/path` (HTTP) or `host:port` (SOCKS CONNECT). */
    val target: String,
    /** HTTP method, or `"CONNECT"` for a SOCKS connection. */
    val method: String,
    /** HTTP status (407/501/502 on proxy errors), or 0 for a SOCKS CONNECT. */
    val status: Int,
    /** Response bytes relayed from the target to the client. */
    val bytesRelayed: Long,
)

/** In-memory proxy log (same shape as [RequestLog] / [FtpCommandLog]: capped queue, monotonic sequence). */
class ProxyLog {
    companion object {
        const val MAX_ENTRIES = 100_000
    }

    private val queue = ConcurrentLinkedQueue<ProxyLogEntry>()
    private val sequence = AtomicLong(0)

    fun add(
        listenerPort: Int,
        kind: String,
        target: String,
        method: String,
        status: Int,
        bytesRelayed: Long = 0,
    ): ProxyLogEntry {
        val entry = ProxyLogEntry(
            sequence = sequence.incrementAndGet(),
            timestamp = Instant.now(),
            listenerPort = listenerPort,
            kind = kind,
            target = target,
            method = method,
            status = status,
            bytesRelayed = bytesRelayed,
        )
        queue.add(entry)
        while (queue.size > MAX_ENTRIES) queue.poll()
        return entry
    }

    /**
     * Adds [n] relayed bytes to the entry with [entrySequence]
     * (SOCKS live update — see [ProxyLogEntry]). The queue holds
     * immutable entries, so the entry is replaced in place; a
     * concurrent snapshot may see the pre-update value, never a torn
     * one.
     */
    fun addBytes(entrySequence: Long, n: Long) {
        if (n <= 0) return
        for (entry in queue.toList()) {
            if (entry.sequence == entrySequence) {
                // Replace by identity: remove the exact instance, add
                // the updated one. Snapshots sort by sequence, so the
                // replace is position-independent.
                queue.remove(entry)
                queue.add(entry.copy(bytesRelayed = entry.bytesRelayed + n))
                return
            }
        }
    }

    fun snapshot(): List<ProxyLogEntry> = queue.toList().sortedBy { it.sequence }

    fun toJson(): String {
        val sb = StringBuilder("[")
        var first = true
        for (e in snapshot()) {
            if (!first) sb.append(',')
            first = false
            sb.append("""{"sequence":${e.sequence},"listenerPort":${e.listenerPort},""")
            sb.append(""""kind":${RequestLog.jsonString(e.kind)},""")
            sb.append(""""target":${RequestLog.jsonString(e.target)},""")
            sb.append(""""method":${RequestLog.jsonString(e.method)},""")
            sb.append(""""status":${e.status},"bytesRelayed":${e.bytesRelayed}}""")
        }
        sb.append(']')
        return sb.toString()
    }
}

/**
 * The local proxy front (Phase 2.10, T055, contracts §6): four small
 * listeners fronting the file server, started by [HarnessServer]
 * alongside the HTTP/FTP listeners. Own test-only code, raw sockets,
 * no shipped dependency — an HTTP proxy is a request forwarder, a
 * SOCKS proxy is a byte relay, and both are small enough to write
 * directly (a library proxy would be a new dependency for test-only
 * code).
 *
 * Listeners (ports from [HarnessConfig]):
 * - HTTP plain (`httpProxyPort`): forwards absolute-form requests,
 *   no auth. The T055 global-HTTP leg.
 * - HTTP plain 2 (`httpProxyPort2`): a second, independent plain
 *   listener — the T055 per-download-override leg (global on one
 *   port, override on the other; the log's `listenerPort` tells them
 *   apart).
 * - HTTP auth (`httpProxyAuthPort`): requires `Proxy-Authorization:
 *   Basic` with [VALID_USER]/[VALID_PASSWORD]; anything else → 407
 *   with `Proxy-Authenticate: Basic`. The T057 credential legs.
 * - SOCKS5 (`socksProxyPort`): no-auth CONNECT relay. The T055
 *   SOCKS leg and the T059 FTP leg.
 *
 * The HTTP proxy always answers `Connection: close` (no keep-alive):
 * every request is one connection, so the log is 1:1 with requests
 * and entries appear as soon as the response completes. `CONNECT`
 * tunnelling (https) is NOT implemented — the harness proof uses
 * cleartext `http://` URLs; a CONNECT answers 501. The proxy never
 * logs a credential value (see [ProxyLogEntry]).
 */
object ProxyScenarios {

    /** The only accepted proxy login (tests hardcode the same pair). */
    const val VALID_USER = "neodm"

    /** The only accepted proxy password (tests hardcode the same value). */
    const val VALID_PASSWORD = "neodm-proxy-test"

    /** `Basic base64(user:password)` for the valid pair. */
    val VALID_BASIC: String = "Basic " + Base64.getEncoder()
        .encodeToString("$VALID_USER:$VALID_PASSWORD".toByteArray(Charsets.UTF_8))
}

enum class ProxyMode {
    HTTP_PLAIN,
    HTTP_AUTH,
    SOCKS,
}

/**
 * The four proxy listeners, sharing one [ProxyLog]. Started by
 * [HarnessServer]; `stop()` is idempotent.
 */
class ProxyServers private constructor(
    val servers: List<ProxyServer>,
    val log: ProxyLog,
) {
    fun stop() {
        for (server in servers) {
            try {
                server.stop()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        fun start(config: HarnessConfig, log: ProxyLog): ProxyServers {
            val specs = listOf(
                config.httpProxyPort to ProxyMode.HTTP_PLAIN,
                config.httpProxyPort2 to ProxyMode.HTTP_PLAIN,
                config.httpProxyAuthPort to ProxyMode.HTTP_AUTH,
                config.socksProxyPort to ProxyMode.SOCKS,
            )
            val started = mutableListOf<ProxyServer>()
            try {
                for ((port, mode) in specs) {
                    started.add(ProxyServer.start(config.host, port, mode, log))
                }
            } catch (e: Exception) {
                for (server in started) {
                    try {
                        server.stop()
                    } catch (_: Exception) {
                    }
                }
                throw e
            }
            return ProxyServers(started, log)
        }
    }
}

/**
 * One proxy listener: one thread per connection, daemon threads. The
 * accept loop ends on [stop] (the listener socket is closed).
 */
class ProxyServer private constructor(
    private val mode: ProxyMode,
    private val log: ProxyLog,
    private val listener: ServerSocket,
) {
    /** Actual bound port (OS-assigned when the config uses port 0). */
    val actualPort: Int get() = listener.localPort

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "neodm-proxy-session").apply { isDaemon = true }
    }
    private val sessions = ConcurrentHashMap<Long, Socket>()
    private val connectionIds = AtomicLong(0)
    private val stopped = AtomicBoolean(false)

    init {
        Thread({
            while (!stopped.get()) {
                try {
                    val socket = listener.accept()
                    val id = connectionIds.incrementAndGet()
                    sessions[id] = socket
                    executor.execute {
                        try {
                            ProxySession(id, socket, this).run()
                        } finally {
                            sessions.remove(id)
                            try {
                                socket.close()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                    if (stopped.get()) return@Thread
                }
            }
        }, "neodm-proxy-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        try {
            listener.close()
        } catch (_: Exception) {
        }
        for (socket in sessions.values) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
        executor.shutdownNow()
    }

    companion object {
        fun start(host: String, port: Int, mode: ProxyMode, log: ProxyLog): ProxyServer {
            val listener = ServerSocket(port, 50, InetAddress.getByName(host))
            return ProxyServer(mode, log, listener)
        }
    }

    /**
     * One proxied connection: an HTTP forwarder or a SOCKS5 relay,
     * by [mode]. A session never logs a credential value.
     */
    private inner class ProxySession(
        private val connectionId: Long,
        private val socket: Socket,
        private val server: ProxyServer,
    ) {
        fun run() {
            try {
                socket.soTimeout = 30_000
            } catch (_: Exception) {
            }
            try {
                when (mode) {
                    ProxyMode.SOCKS -> runSocks()
                    else -> runHttp()
                }
            } catch (_: Exception) {
                // Client went away mid-request, or the target died;
                // the session ends. The log entry (if any) was already
                // written with the bytes relayed so far.
            }
        }

        // ---- HTTP ----

        private fun runHttp() {
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val headers = readHeaders(input) ?: return
            if (headers.isEmpty()) return
            val requestLine = headers.first()
            val parts = requestLine.split(' ')
            if (parts.size < 3) {
                writeLine(output, "HTTP/1.1 400 Bad Request")
                writeLine(output, "Content-Length: 0")
                writeLine(output, "Connection: close")
                writeLine(output, "")
                output.flush()
                return
            }
            val method = parts[0].uppercase()
            val target = parts[1]
            val headerMap = headers.drop(1).mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon < 0) null else line.substring(0, colon).trim() to line.substring(colon + 1).trim()
            }.toMap()
            // Auth mode: missing or wrong Proxy-Authorization → 407.
            // The header VALUE is never logged.
            if (mode == ProxyMode.HTTP_AUTH) {
                val auth = headerMap.entries.firstOrNull {
                    it.key.equals("Proxy-Authorization", ignoreCase = true)
                }?.value
                if (auth != ProxyScenarios.VALID_BASIC) {
                    log.add(actualPort, "http", target, method, 407)
                    writeLine(output, "HTTP/1.1 407 Proxy Authentication Required")
                    writeLine(output, "Proxy-Authenticate: Basic realm=\"NeoDM harness proxy\"")
                    writeLine(output, "Content-Length: 0")
                    writeLine(output, "Connection: close")
                    writeLine(output, "")
                    output.flush()
                    return
                }
            }
            if (method == "CONNECT") {
                // CONNECT tunnelling (https) is out of scope for the
                // harness proof (cleartext http:// only).
                log.add(actualPort, "http", target, method, 501)
                writeLine(output, "HTTP/1.1 501 Not Implemented")
                writeLine(output, "Content-Length: 0")
                writeLine(output, "Connection: close")
                writeLine(output, "")
                output.flush()
                return
            }
            val uri = try {
                java.net.URI(target)
            } catch (_: Exception) {
                null
            }
            val targetHost = uri?.host
            val targetPort = if (uri != null && uri.port != -1) uri.port else 80
            if (uri == null || targetHost == null || !uri.isAbsolute) {
                log.add(actualPort, "http", target, method, 400)
                writeLine(output, "HTTP/1.1 400 Bad Request")
                writeLine(output, "Content-Length: 0")
                writeLine(output, "Connection: close")
                writeLine(output, "")
                output.flush()
                return
            }
            val targetSocket = try {
                Socket().apply {
                    soTimeout = 30_000
                    connect(InetSocketAddress(targetHost, targetPort), 10_000)
                }
            } catch (_: Exception) {
                log.add(actualPort, "http", target, method, 502)
                writeLine(output, "HTTP/1.1 502 Bad Gateway")
                writeLine(output, "Content-Length: 0")
                writeLine(output, "Connection: close")
                writeLine(output, "")
                output.flush()
                return
            }
            targetSocket.use { target ->
                val targetOut = target.getOutputStream()
                val targetIn = target.getInputStream()
                // Origin-form request line + headers, minus the
                // proxy-only and hop-by-hop ones. The engine never
                // sends a request body (GET/HEAD), but a declared
                // Content-Length is relayed for correctness.
                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
                    (uri.rawQuery?.let { "?$it" } ?: "")
                writeLine(targetOut, "$method $path HTTP/1.1")
                for ((name, value) in headerMap) {
                    if (name.equals("Proxy-Authorization", ignoreCase = true)) continue
                    if (name.equals("Proxy-Connection", ignoreCase = true)) continue
                    if (name.equals("Connection", ignoreCase = true)) continue
                    if (name.equals("Keep-Alive", ignoreCase = true)) continue
                    writeLine(targetOut, "$name: $value")
                }
                writeLine(targetOut, "Connection: close")
                writeLine(targetOut, "")
                val requestLength = headerMap.entries.firstOrNull {
                    it.key.equals("Content-Length", ignoreCase = true)
                }?.value?.toLongOrNull() ?: 0L
                if (requestLength > 0) {
                    relay(input, targetOut, requestLength)
                }
                targetOut.flush()
                // Response: status line + headers verbatim (minus
                // hop-by-hop), then the body relayed until the target
                // closes (it was told Connection: close). The bytes
                // are verbatim — chunked framing included — so the
                // declared framing stays correct.
                val responseHeaders = readHeaders(targetIn) ?: return
                if (responseHeaders.isEmpty()) return
                val status = responseHeaders.first().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                for (line in responseHeaders) {
                    val colon = line.indexOf(':')
                    val name = if (colon < 0) line else line.substring(0, colon).trim()
                    if (name.equals("Connection", ignoreCase = true)) continue
                    if (name.equals("Keep-Alive", ignoreCase = true)) continue
                    if (name.equals("Proxy-Connection", ignoreCase = true)) continue
                    writeLine(output, line)
                }
                writeLine(output, "Connection: close")
                writeLine(output, "")
                output.flush()
                val relayed = relayUntilEof(targetIn, output)
                log.add(actualPort, "http", "$targetHost:$targetPort$path", method, status, relayed)
            }
        }

        // ---- SOCKS5 ----

        private fun runSocks() {
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            // Greeting: VER, NMETHODS, METHODS.
            val greeting = ByteArray(2)
            if (readExact(input, greeting) != 2) return
            if (greeting[0] != 5.toByte()) return
            val methodCount = greeting[1].toInt() and 0xFF
            val methods = ByteArray(methodCount)
            if (readExact(input, methods) != methodCount) return
            if (0.toByte() !in methods) {
                // No-auth not offered — the harness proxy is no-auth
                // only (SOCKS credentials are out of scope for 2.10).
                output.write(byteArrayOf(5, 0xFF.toByte()))
                output.flush()
                return
            }
            output.write(byteArrayOf(5, 0))
            output.flush()
            // Request: VER, CMD, RSV, ATYP, ADDR, PORT.
            val requestHead = ByteArray(4)
            if (readExact(input, requestHead) != 4) return
            if (requestHead[0] != 5.toByte()) return
            if (requestHead[1] != 1.toByte()) {
                // Only CONNECT is supported.
                output.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }
            val atyp = requestHead[3].toInt() and 0xFF
            val targetHost: String = when (atyp) {
                0x01 -> {
                    val addr = ByteArray(4)
                    if (readExact(input, addr) != 4) return
                    addr.joinToString(".") { (it.toInt() and 0xFF).toString() }
                }
                0x03 -> {
                    val length = input.read()
                    if (length < 0) return
                    val addr = ByteArray(length)
                    if (readExact(input, addr) != length) return
                    String(addr, Charsets.UTF_8)
                }
                0x04 -> {
                    val addr = ByteArray(16)
                    if (readExact(input, addr) != 16) return
                    InetAddress.getByAddress(addr).hostAddress
                }
                else -> {
                    output.write(byteArrayOf(5, 8, 0, 1, 0, 0, 0, 0, 0, 0))
                    output.flush()
                    return
                }
            }
            val portBytes = ByteArray(2)
            if (readExact(input, portBytes) != 2) return
            val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)
            val targetSocket = try {
                Socket().apply {
                    soTimeout = 30_000
                    connect(InetSocketAddress(targetHost, targetPort), 10_000)
                }
            } catch (e: UnknownHostException) {
                output.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            } catch (_: Exception) {
                output.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }
            // Success: bound address 0.0.0.0:0 (the client never uses
            // it — the relay is what matters).
            output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            output.flush()
            // Log the CONNECT now (bytes update live — see ProxyLogEntry).
            val entry = log.add(
                actualPort, "socks", "$targetHost:$targetPort", "CONNECT", 0,
            )
            targetSocket.use { target ->
                val targetIn = target.getInputStream()
                val targetOut = target.getOutputStream()
                // Two pump threads; each direction ends by shutting
                // down the other's write side, so a half-close
                // propagates instead of hanging the relay.
                val pumpToTarget = Thread({
                    try {
                        pump(input, targetOut) { }
                    } catch (_: Exception) {
                    } finally {
                        try {
                            target.shutdownOutput()
                        } catch (_: Exception) {
                        }
                    }
                }, "neodm-socks-pump-up").apply { isDaemon = true }
                val pumpToClient = Thread({
                    try {
                        pump(targetIn, output) { n -> log.addBytes(entry.sequence, n) }
                    } catch (_: Exception) {
                    } finally {
                        try {
                            socket.shutdownOutput()
                        } catch (_: Exception) {
                        }
                    }
                }, "neodm-socks-pump-down").apply { isDaemon = true }
                pumpToTarget.start()
                pumpToClient.start()
                pumpToTarget.join()
                pumpToClient.join()
            }
        }

        // ---- byte helpers ----

        /**
         * Reads header lines (up to the blank line) one byte at a time
         * from the raw stream — a `BufferedReader` would read past
         * the headers into the body and lose those bytes.
         */
        private fun readHeaders(input: InputStream): List<String>? {
            val lines = mutableListOf<String>()
            val line = ByteArrayOutputStream()
            while (true) {
                val b = try {
                    input.read()
                } catch (_: IOException) {
                    return null
                }
                if (b < 0) return if (lines.isEmpty() && line.size() == 0) null else lines
                if (b == '\n'.code) {
                    val raw = line.toByteArray()
                    val text = String(raw, Charsets.ISO_8859_1)
                        .removeSuffix("\r")
                    line.reset()
                    if (text.isEmpty()) return lines
                    lines.add(text)
                } else {
                    // Guard against a runaway header block.
                    if (line.size() > 64 * 1024) return null
                    line.write(b)
                }
            }
        }

        /** Reads exactly [buffer.size] bytes, or fewer at EOF. */
        private fun readExact(input: InputStream, buffer: ByteArray): Int {
            var offset = 0
            while (offset < buffer.size) {
                val n = try {
                    input.read(buffer, offset, buffer.size - offset)
                } catch (_: IOException) {
                    return offset
                }
                if (n < 0) return offset
                offset += n
            }
            return offset
        }

        /** Relays exactly [length] bytes; returns the bytes relayed. */
        private fun relay(input: InputStream, output: OutputStream, length: Long): Long {
            val chunk = ByteArray(8192)
            var remaining = length
            var relayed = 0L
            while (remaining > 0) {
                val n = input.read(chunk, 0, minOf(chunk.size.toLong(), remaining).toInt())
                if (n < 0) break
                output.write(chunk, 0, n)
                output.flush()
                relayed += n
                remaining -= n
            }
            return relayed
        }

        /** Relays until EOF; returns the bytes relayed. */
        private fun relayUntilEof(input: InputStream, output: OutputStream): Long {
            val chunk = ByteArray(8192)
            var relayed = 0L
            while (true) {
                val n = try {
                    input.read(chunk)
                } catch (_: IOException) {
                    break
                }
                if (n < 0) break
                output.write(chunk, 0, n)
                output.flush()
                relayed += n
            }
            return relayed
        }

        /** Pumps until EOF, calling [onBytes] per chunk. */
        private fun pump(input: InputStream, output: OutputStream, onBytes: (Long) -> Unit) {
            val chunk = ByteArray(8192)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) return
                output.write(chunk, 0, n)
                output.flush()
                onBytes(n.toLong())
            }
        }

        private fun writeLine(output: OutputStream, line: String) {
            output.write((line + "\r\n").toByteArray(Charsets.ISO_8859_1))
        }
    }
}
