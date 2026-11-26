package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.Scenario
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.EngineSSLConnectorConfig
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.request.host
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.queryString
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The harness server (FR-002, FR-011, FR-020, plan §Design 1): one process
 * serves three listeners — cleartext HTTP, TLS (HTTP/1.1 + HTTP/2 via
 * ALPN), and a TLS HTTP/2-only listener (raw Netty, see [H2OnlyServer] —
 * the S-1 fallback) — on separate configurable ports, with one routing
 * table ([ScenarioEngine]) for all of them.
 *
 * Programmatic API for desktop unit tests: [start] / [stop] /
 * [urls] / [logSnapshot]. `stop()` is idempotent; starting twice on the
 * same ports fails fast with a clear "port in use" message naming the
 * listener (FR-008).
 */
class HarnessServer private constructor(
    val config: HarnessConfig,
    val urls: HarnessUrls,
    private val engine: ApplicationEngine,
    private val h2Server: H2OnlyServer?,
    private val context: ServeContext,
) {
    private val stopped = AtomicBoolean(false)

    /** The request log, same data and order as `GET /__harness/log`. */
    fun logSnapshot(): List<LogEntry> = context.log.snapshot()

    /** Closes all listeners and releases the ports; safe to call twice. */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        try {
            engine.stop(1000, 5000)
        } catch (_: Exception) {
            // Best effort: the process is going away anyway.
        }
        try {
            h2Server?.stop()
        } catch (_: Exception) {
            // Best effort.
        }
    }

    companion object {
        fun start(
            config: HarnessConfig,
            extraScenarios: List<Scenario> = emptyList(),
        ): HarnessServer {
            config.validate()
            checkPortsFree(config)

            val registry = ScenarioRegistry.build(extraScenarios)
            val context = ServeContext(config, RequestLog(), registry)
            val keyStore = config.keystorePath?.let { Certs.loadKeyStore(it) }
                ?: Certs.generateKeyStore()
            Certs.exportPem(keyStore, java.io.File(config.certOut))

            // Ktor 3.x has no `applicationEngineEnvironment` (verified
            // against ktor-server-core 3.6.0): the environment builder
            // carries only classLoader/log/config. Connectors live on the
            // engine Configuration (`connector { }` / `sslConnector { }`
            // extensions) and the module is a parameter of embeddedServer.
            val environment = applicationEnvironment { }
            val server = try {
                embeddedServer(
                    Netty, environment,
                    configure = {
                        connector {
                            host = config.host
                            port = config.httpPort
                        }
                        sslConnector(
                            keyStore = keyStore,
                            keyAlias = Certs.KEY_ALIAS,
                            keyStorePassword = { Certs.STORE_PASSWORD.toCharArray() },
                            privateKeyPassword = { Certs.KEY_PASSWORD.toCharArray() },
                        ) {
                            host = config.host
                            port = config.httpsPort
                        }
                        // HTTP/2 over TLS on the TLS listener (ALPN via
                        // tcnative). This is engine-global; the h2-ONLY
                        // listener is the separate raw-Netty server below.
                        enableHttp2 = true
                    },
                    module = { harnessModule(context) },
                ).start(wait = false)
            } catch (e: Exception) {
                throw IllegalStateException(
                    "failed to start a harness listener " +
                        "(is a port already in use?): ${e.message}",
                    e,
                )
            }
            val engine = server.engine
            val h2Server = try {
                H2OnlyServer.start(config, keyStore, context)
            } catch (e: Exception) {
                engine.stop(1000, 5000)
                throw IllegalStateException(
                    "failed to start the HTTP/2-only listener " +
                        "(port ${config.h2Port} already in use?): ${e.message}",
                    e,
                )
            }
            // `resolvedConnectors()` is suspend in Ktor 3.x (verified
            // against ktor-server-core 3.6.0); start() itself is not.
            val resolved = runBlocking { engine.resolvedConnectors() }
            val httpPort = resolved.firstOrNull { it !is EngineSSLConnectorConfig }?.port
                ?: config.httpPort
            val httpsPort = resolved.firstOrNull { it is EngineSSLConnectorConfig }?.port
                ?: config.httpsPort
            val urls = HarnessUrls(httpPort, httpsPort, h2Server.actualPort)
            context.urls = urls
            return HarnessServer(config, urls, engine, h2Server, context)
        }

        /**
         * Pre-flight bind check, so a taken port fails fast with a message
         * naming the listener (FR-008) instead of a bare Netty bind error.
         * Port 0 means OS-assigned ephemeral and is skipped.
         */
        private fun checkPortsFree(config: HarnessConfig) {
            val ports = listOf(
                "cleartext" to config.httpPort,
                "TLS" to config.httpsPort,
                "HTTP/2-only" to config.h2Port,
            )
            for ((listener, port) in ports) {
                if (port == 0) continue
                try {
                    ServerSocket(port, 50, InetAddress.getByName(config.host)).close()
                } catch (e: Exception) {
                    throw IllegalStateException(
                        "Port $port ($listener) is already in use",
                        e,
                    )
                }
            }
        }
    }
}

/** One routing table for all listeners: every request goes through [ScenarioEngine]. */
private fun io.ktor.server.application.Application.harnessModule(context: ServeContext) {
    routing {
        // Tailcard catch-all: every path — including single-segment paths
        // and unknown __harness paths — reaches the dispatcher, which
        // answers with a clear JSON error instead of Ktor's default page.
        route("{...}") {
            handle {
                call.handleHarness(context)
            }
        }
    }
}

/** Builds the transport-independent request for the dispatcher. */
private fun ApplicationCall.toHarnessRequest(): HarnessRequest {
    val queryParams = request.queryParameters
    val query = queryParams.names().associateWith { queryParams[it] ?: "" }
    val rawQuery = request.queryString().takeIf { it.isNotEmpty() }
    val host = request.host().substringBefore(':')
    return HarnessRequest(
        method = request.httpMethod.value,
        path = request.path(),
        query = query,
        rawQuery = rawQuery,
        range = request.headers[HttpHeaders.Range],
        ifRange = request.headers[HttpHeaders.IfRange],
        scheme = request.local.scheme,
        host = host,
        // `RequestConnectionPoint.port` is deprecated (error level) in
        // Ktor 3.x — `localPort` is the port the request arrived on.
        localPort = request.local.localPort,
    )
}

/**
 * Handles one call end to end: dispatch, execute the [ServeResult] plan,
 * and append the log entry — for EVERY request, including `__harness`
 * endpoints and aborted/partial responses (bytes actually written).
 */
private suspend fun ApplicationCall.handleHarness(ctx: ServeContext) {
    val req = toHarnessRequest()
    val result = try {
        ScenarioEngine.dispatch(ctx, req)
    } catch (e: Exception) {
        jsonError(500, "internal_error", "harness error: ${e.message}")
    }
    var bytesWritten = 0L
    try {
        bytesWritten = executeResult(ctx, req, result)
    } catch (_: Exception) {
        // Client disconnected mid-response, or the channel was closed for
        // a fault scenario: the partial byte count is the log entry.
    } finally {
        result.onComplete?.invoke()
        ctx.log.add(
            method = req.method,
            path = req.pathWithQuery,
            range = req.range,
            status = result.status,
            bytesServed = bytesWritten,
            scenario = result.scenario,
        )
    }
}

/**
 * Executes a [ServeResult] plan over Ktor: headers, then the body streamed
 * in 8 KiB chunks (throttled for `slow`), then — for the drop/reset/
 * truncate faults — the underlying connection is closed after the
 * fault-offset bytes are flushed, so no chunked terminating chunk is
 * written after the partial body. Returns the bytes actually written.
 */
private suspend fun ApplicationCall.executeResult(
    ctx: ServeContext,
    req: HarnessRequest,
    result: ServeResult,
): Long {
    val status = HttpStatusCode.fromValue(result.status)
    if (req.method == "HEAD") {
        // HEAD: headers only, no body (Ktor sets Content-Length: 0).
        for ((name, value) in result.headers) response.header(name, value)
        respond(status)
        return 0
    }
    val written = LongArray(1)
    val nettyChannel = if (result.closeAfterBytes != null || result.resetAfterBytes != null) {
        ChannelAccess.channelFor(this)
    } else {
        null
    }
    val limit = result.closeAfterBytes ?: result.resetAfterBytes
    val isReset = result.resetAfterBytes != null
    val content = object : io.ktor.http.content.OutgoingContent.WriteChannelContent() {
        override val contentType: ContentType? =
            result.headers["Content-Type"]?.let { ContentType.parse(it) }
        override val contentLength: Long? = result.effectiveContentLength()

        override suspend fun writeTo(channel: ByteWriteChannel) {
            written[0] = writeBody(channel, ctx, result, limit)
            channel.flush()
            if (limit != null && written[0] >= limit) {
                if (isReset) {
                    if (!ChannelAccess.closeWithReset(nettyChannel)) {
                        System.err.println(
                            "harness: WARNING: could not reach the Netty channel " +
                                "for reset-connection; falling back to a plain close. " +
                                "This is NOT a reset — see research.md S-2.",
                        )
                        ChannelAccess.close(nettyChannel)
                    }
                } else {
                    ChannelAccess.close(nettyChannel)
                }
            }
        }
    }
    for ((name, value) in result.headers) {
        if (!name.equals(HttpHeaders.ContentType, ignoreCase = true)) {
            response.header(name, value)
        }
    }
    try {
        respond(status, content)
    } catch (_: Exception) {
        // The fault close (or a client disconnect) aborts the response
        // pipeline: the partial byte count is still the log entry.
    }
    return written[0]
}

/** Streams a result body in 8 KiB chunks, honoring the byte limit and throttle. */
private suspend fun writeBody(
    channel: ByteWriteChannel,
    ctx: ServeContext,
    result: ServeResult,
    limit: Long?,
): Long {
    var written = 0L
    val throttle = result.throttleBytesPerSecond
    suspend fun writeChunk(bytes: ByteArray) {
        channel.writeFully(bytes)
        written += bytes.size
        if (throttle != null && throttle > 0) {
            delay(bytes.size * 1000L / throttle)
        }
    }
    /** Bytes still writable under the fault limit (unbounded when null). */
    fun remainingLimit(): Long = limit?.let { it - written } ?: Long.MAX_VALUE
    when (val body = result.body) {
        is Body.Bytes -> {
            var offset = body.start
            while (offset <= body.endInclusive) {
                val length = minOf(
                    DeterministicBytes.CHUNK_SIZE.toLong(),
                    body.endInclusive - offset + 1,
                    remainingLimit(),
                ).toInt()
                if (length <= 0) break
                writeChunk(DeterministicBytes.chunk(offset, length, body.generation))
                offset += length
            }
        }
        is Body.Gzip -> {
            var offset = body.start
            while (offset <= body.endInclusive) {
                val length = minOf(
                    DeterministicBytes.CHUNK_SIZE.toLong(),
                    body.endInclusive - offset + 1,
                    remainingLimit(),
                ).toInt()
                if (length <= 0) break
                writeChunk(ctx.gzipBytes.copyOfRange(offset.toInt(), offset.toInt() + length))
                offset += length
            }
        }
        is Body.Raw -> {
            var offset = 0
            while (offset < body.bytes.size) {
                val length = minOf(
                    DeterministicBytes.CHUNK_SIZE.toLong(),
                    (body.bytes.size - offset).toLong(),
                    remainingLimit(),
                ).toInt()
                if (length <= 0) break
                writeChunk(body.bytes.copyOfRange(offset, offset + length))
                offset += length
            }
        }
        Body.Empty -> Unit
    }
    return written
}
