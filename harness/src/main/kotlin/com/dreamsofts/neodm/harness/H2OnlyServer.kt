package com.dreamsofts.neodm.harness

import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.EventLoopGroup
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.SocketChannelConfig
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http2.DefaultHttp2DataFrame
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.Http2DataFrame
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2MultiplexHandler
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.ssl.ApplicationProtocolConfig
import io.netty.handler.ssl.ApplicationProtocolNames
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslProvider
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.concurrent.TimeUnit

/**
 * The TLS HTTP/2-only listener (research.md Decision 3 fallback, spike
 * S-1 outcome): a small raw-Netty server sharing the same
 * [ScenarioRegistry] and [RequestLog] as the Ktor server — same scenario
 * behavior, different transport.
 *
 * Ktor's `sslConnector` + engine-global `enableHttp2` cannot offer only
 * `h2` on one listener, so this server builds its own `SslContext` with
 * an ALPN config listing only `h2`.
 *
 * The provider is JDK, not OpenSSL — and the selector behavior is
 * FATAL_ALERT, not NO_ADVERTISE. Netty's OpenSSL provider rejects
 * FATAL_ALERT (verified against netty-handler 4.2.17.Final
 * `ReferenceCountedOpenSslContext.toNegotiator`: only
 * ACCEPT / CHOOSE_MY_LAST_PROTOCOL selected-listener and NO_ADVERTISE /
 * CHOOSE_MY_LAST_PROTOCOL selector behaviors are supported), and only
 * FATAL_ALERT fails the handshake when no common protocol exists. The
 * JDK provider (JDK 17; ALPN built in since JDK 9) maps
 * `SelectorFailureBehavior.FATAL_ALERT` to a fatal-alert handshake
 * failure (`JdkAlpnApplicationProtocolNegotiator(failIfNoCommonProtocols=true)`),
 * so a client offering only `http/1.1` fails at the handshake, while an
 * HTTP/2 client negotiates `h2` and succeeds.
 */
class H2OnlyServer private constructor(
    private val serverChannel: Channel,
    private val bossGroup: EventLoopGroup,
    private val workerGroup: EventLoopGroup,
) {
    /** Actual bound port (OS-assigned when the config uses port 0). */
    val actualPort: Int =
        (serverChannel.localAddress() as InetSocketAddress).port

    fun stop() {
        try {
            serverChannel.close().sync()
        } catch (_: Exception) {
            // Best effort.
        }
        bossGroup.shutdownGracefully()
        workerGroup.shutdownGracefully()
    }

    companion object {
        fun start(
            config: HarnessConfig,
            keyStore: KeyStore,
            context: ServeContext,
        ): H2OnlyServer {
            val sslContext = SslContextBuilder
                .forServer(Certs.keyManagerFactory(keyStore))
                // JDK, not OPENSSL: the OpenSSL provider rejects FATAL_ALERT
                // (see the class KDoc); the JDK provider maps it to a
                // fatal-alert handshake failure when no common protocol exists.
                .sslProvider(SslProvider.JDK)
                .applicationProtocolConfig(
                    ApplicationProtocolConfig(
                        ApplicationProtocolConfig.Protocol.ALPN,
                        ApplicationProtocolConfig.SelectorFailureBehavior.FATAL_ALERT,
                        ApplicationProtocolConfig.SelectedListenerFailureBehavior.FATAL_ALERT,
                        ApplicationProtocolNames.HTTP_2,
                    ),
                )
                .build()
            val bossGroup = NioEventLoopGroup(1)
            val workerGroup = NioEventLoopGroup()
            val bootstrap = ServerBootstrap()
            bootstrap.group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel::class.java)
                .childHandler(object : ChannelInitializer<SocketChannel>() {
                    override fun initChannel(ch: SocketChannel) {
                        // Record the TCP accept BEFORE ALPN: a connection
                        // that dies in the handshake is still counted
                        // (contract `harness-connection-log`).
                        val remotePort =
                            (ch.remoteAddress() as? InetSocketAddress)?.port ?: -1
                        context.connections.add(remotePort = remotePort, listener = "h2")
                        ch.pipeline().addLast(sslContext.newHandler(ch.alloc()))
                        ch.pipeline().addLast(
                            object : ApplicationProtocolNegotiationHandler(
                                ApplicationProtocolNames.HTTP_2,
                            ) {
                                override fun configurePipeline(
                                    ctx: ChannelHandlerContext,
                                    protocol: String,
                                ) {
                                    if (protocol == ApplicationProtocolNames.HTTP_2) {
                                        ctx.pipeline().addLast(
                                            Http2FrameCodecBuilder.forServer().build(),
                                        )
                                        ctx.pipeline().addLast(
                                            Http2MultiplexHandler(
                                                object : ChannelInitializer<Http2StreamChannel>() {
                                                    override fun initChannel(
                                                        stream: Http2StreamChannel,
                                                    ) {
                                                        stream.pipeline().addLast(
                                                            H2StreamHandler(context),
                                                        )
                                                    }
                                                },
                                            ),
                                        )
                                    } else {
                                        ctx.close()
                                    }
                                }
                            },
                        )
                    }
                })
            val channel = bootstrap.bind(config.host, config.h2Port).sync().channel()
            return H2OnlyServer(channel, bossGroup, workerGroup)
        }
    }
}

/**
 * One HTTP/2 stream: reads the request headers, runs the same
 * [ScenarioEngine] dispatch as the Ktor server, and streams the
 * [ServeResult] plan back as HEADERS + DATA frames.
 *
 * [pathRewrite] maps the request path before dispatch (identity by
 * default): the tls-both listener reuses this handler and rewrites
 * `/http2-only/file.bin` to `/range-ok/file.bin`, because there is no
 * `http2-only` scenario in the registry — the route exists only so the
 * SC-003b download has deterministic bytes + a precomputable SHA-256.
 *
 * Plain [ChannelDuplexHandler], NOT [io.netty.handler.codec.http2.Http2ChannelDuplexHandler]:
 * Netty 4.2's Http2ChannelDuplexHandler.handlerAdded requires an
 * Http2FrameCodec in the SAME pipeline, and a stream channel's pipeline
 * only ever holds what the stream initializer adds (the frame codec
 * lives in the CONNECTION pipeline) — so the duplex base class throws
 * "Http2FrameCodec was not found in the channel pipeline" at stream
 * creation and the client sees RST_STREAM CANCEL. The multiplex
 * machinery delivers Http2StreamFrames to this pipeline either way, so
 * a plain duplex handler is all this needs (it uses no
 * Http2ChannelDuplexHandler API).
 */
internal class H2StreamHandler(
    private val context: ServeContext,
    private val pathRewrite: (String) -> String = { it },
) : ChannelDuplexHandler() {

    /** Connection-specific headers are illegal in HTTP/2 — never send them. */
    private val forbiddenHeaders = setOf(
        "connection", "keep-alive", "proxy-connection", "te", "trailer",
        "transfer-encoding", "upgrade",
    )

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        when (msg) {
            is Http2HeadersFrame -> handleHeaders(ctx, msg)
            is Http2DataFrame -> msg.release() // No request bodies expected.
            else -> super.channelRead(ctx, msg)
        }
    }

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        // Never swallow silently: an exception here closes the stream
        // (the client sees RST_STREAM CANCEL), so the cause must be
        // visible or the failure is undebuggable.
        System.err.println("harness: h2 stream error: $cause")
        ctx.close()
    }

    private fun handleHeaders(ctx: ChannelHandlerContext, frame: Http2HeadersFrame) {
        val headers = frame.headers()
        val rawPath = pathRewrite(headers.path()?.toString() ?: "/")
        val (path, rawQuery) = rawPath.split('?', limit = 2).let {
            it[0] to it.getOrNull(1)
        }
        val query = rawQuery?.split('&')
            ?.mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq < 0) part to "" else part.substring(0, eq) to part.substring(eq + 1)
            }?.toMap() ?: emptyMap()
        val authority = headers.authority()?.toString() ?: "localhost"
        val localPort =
            (ctx.channel().localAddress() as? InetSocketAddress)?.port
                ?: context.config.h2Port
        val req = HarnessRequest(
            method = headers.method()?.toString() ?: "GET",
            path = path,
            query = query,
            rawQuery = rawQuery,
            range = headers.get("range")?.toString(),
            ifRange = headers.get("if-range")?.toString(),
            cookie = headers.get("cookie")?.toString(),
            scheme = "https",
            host = authority.substringBefore(':'),
            localPort = localPort,
        )
        val result = try {
            ScenarioEngine.dispatch(context, req)
        } catch (e: Exception) {
            jsonError(500, "internal_error", "harness error: ${e.message}")
        }
        sendResponse(ctx, req, result)
    }

    private fun sendResponse(
        streamCtx: ChannelHandlerContext,
        req: HarnessRequest,
        result: ServeResult,
    ) {
        // Phase 2.4 (T023, `reset-on-connect`): RST the parent connection
        // before any HEADERS frame.
        if (result.resetBeforeResponse) {
            val parent = streamCtx.channel().parent()
            try {
                (parent.config() as? SocketChannelConfig)?.setSoLinger(0)
            } catch (_: Exception) {
                // The plain close below still ends the connection.
            }
            parent.close()
            log(req, result, 0)
            result.onComplete?.invoke()
            return
        }
        val responseHeaders = DefaultHttp2Headers()
        responseHeaders.status(result.status.toString())
        for ((name, value) in result.headers) {
            // HTTP/2 requires lowercase header names (RFC 7540 §8.1.2) —
            // the shared fileHeaders use HTTP/1.1 casing ("ETag",
            // "Content-Type"), which the HTTP/2 encoder rejects and the
            // client sees as RST_STREAM CANCEL before any headers arrive.
            if (name.lowercase() !in forbiddenHeaders) responseHeaders.set(name.lowercase(), value)
        }
        result.effectiveContentLength()?.let {
            responseHeaders.set("content-length", it.toString())
        }
        val hasBody = result.body.length > 0 && req.method != "HEAD"
        streamCtx.write(DefaultHttp2HeadersFrame(responseHeaders, !hasBody))
        if (!hasBody) {
            streamCtx.flush()
            log(req, result, 0)
            result.onComplete?.invoke()
            return
        }
        val limit = result.closeAfterBytes ?: result.resetAfterBytes
        val isReset = result.resetAfterBytes != null
        val throttle = result.throttleBytesPerSecond
        val total = minOf(result.body.length, limit ?: result.body.length)
        var position = bodyStart(result)
        var remaining = total
        var bytesWritten = 0L

        fun sourceChunk(offset: Long, length: Int): ByteArray = when (val body = result.body) {
            is Body.Bytes -> DeterministicBytes.chunk(offset, length, body.generation)
            is Body.Flipped -> DeterministicBytes.flippedChunk(offset, length, body.flipAt)
            is Body.Gzip -> context.gzipBytes.copyOfRange(offset.toInt(), offset.toInt() + length)
            is Body.Raw -> body.bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
            Body.Empty -> ByteArray(0)
        }

        fun finish() {
            log(req, result, bytesWritten)
            result.onComplete?.invoke()
        }

        /** Closes the parent connection (FIN, or RST with SO_LINGER 0). */
        fun closeParent() {
            val parent = streamCtx.channel().parent()
            if (isReset) {
                try {
                    (parent.config() as? SocketChannelConfig)?.setSoLinger(0)
                } catch (_: Exception) {
                    // The plain close below still ends the connection.
                }
            }
            parent.close()
        }

        /**
         * Writes one 8 KiB chunk. Returns true when more chunks remain.
         * The last normal chunk carries END_STREAM; a fault close ends
         * the connection instead, so the client sees the partial body.
         */
        fun writeOneChunk(): Boolean {
            val length = minOf(DeterministicBytes.CHUNK_SIZE.toLong(), remaining).toInt()
            val chunk = sourceChunk(position, length)
            position += length
            remaining -= length
            bytesWritten += length
            val last = remaining == 0L && limit == null
            streamCtx.writeAndFlush(DefaultHttp2DataFrame(Unpooled.wrappedBuffer(chunk), last))
            return remaining > 0
        }

        if (throttle == null || throttle <= 0) {
            while (writeOneChunk()) {
                // All chunks are flushed synchronously on the event loop.
            }
            if (limit != null) closeParent()
            finish()
        } else {
            fun scheduleNext() {
                if (!writeOneChunk()) {
                    if (limit != null) closeParent()
                    finish()
                    return
                }
                val delayMs = DeterministicBytes.CHUNK_SIZE * 1000L / throttle
                streamCtx.executor().schedule(
                    { scheduleNext() },
                    delayMs,
                    TimeUnit.MILLISECONDS,
                )
            }
            scheduleNext()
        }
    }

    private fun bodyStart(result: ServeResult): Long = when (val body = result.body) {
        is Body.Bytes -> body.start
        is Body.Flipped -> body.start
        is Body.Gzip -> body.start
        is Body.Raw -> 0L
        Body.Empty -> 0L
    }

    private fun log(req: HarnessRequest, result: ServeResult, bytesWritten: Long) {
        context.log.add(
            method = req.method,
            path = req.pathWithQuery,
            range = req.range,
            status = result.status,
            bytesServed = bytesWritten,
            scenario = result.scenario,
            ifRange = req.ifRange,
        )
    }
}
