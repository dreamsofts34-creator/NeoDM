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
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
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
 * The TLS "both" listener (contract `harness-connection-log`, SC-003b):
 * a small raw-Netty server reusing the [H2OnlyServer] construction
 * pattern (same pinned Netty 4.2.17.Final, same `SslContext` helper,
 * `SslProvider.JDK` + `FATAL_ALERT` — see [H2OnlyServer]'s KDoc for why
 * the OpenSSL provider is not used), but ALPN offers `[h2, http/1.1]`:
 *
 * - `h2` negotiated ⇒ the existing `Http2FrameCodec` +
 *   [H2StreamHandler] pipeline (unchanged behaviour).
 * - `http/1.1` negotiated ⇒ the [Http1Handler] pipeline below, serving
 *   the same [ScenarioEngine] dispatch (same `range-ok` behaviour as the
 *   cleartext/TLS listeners).
 * - A client offering neither (or no ALPN at all — the fallback is
 *   `http/1.1`, so a no-ALPN TLS client speaks HTTP/1.1) fails the
 *   handshake only when no common protocol exists.
 *
 * Serves the `http2-only` scenario route as `range-ok` (see
 * [PATH_REWRITE]): there is no `http2-only` scenario in the registry —
 * the route exists only so the SC-003b download has deterministic bytes
 * + a precomputable SHA-256.
 */
class TlsBothServer private constructor(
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
        /** `/http2-only/file.bin` is served as `/range-ok/file.bin`. */
        val PATH_REWRITE: (String) -> String = { path ->
            if (path == "/http2-only/file.bin") "/range-ok/file.bin" else path
        }

        fun start(
            config: HarnessConfig,
            keyStore: KeyStore,
            context: ServeContext,
        ): TlsBothServer {
            val sslContext = SslContextBuilder
                .forServer(Certs.keyManagerFactory(keyStore))
                .sslProvider(SslProvider.JDK)
                .applicationProtocolConfig(
                    ApplicationProtocolConfig(
                        ApplicationProtocolConfig.Protocol.ALPN,
                        ApplicationProtocolConfig.SelectorFailureBehavior.FATAL_ALERT,
                        ApplicationProtocolConfig.SelectedListenerFailureBehavior.FATAL_ALERT,
                        ApplicationProtocolNames.HTTP_2,
                        ApplicationProtocolNames.HTTP_1_1,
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
                        context.connections.add(remotePort = remotePort, listener = "tls-both")
                        ch.pipeline().addLast(sslContext.newHandler(ch.alloc()))
                        ch.pipeline().addLast(
                            object : ApplicationProtocolNegotiationHandler(
                                ApplicationProtocolNames.HTTP_1_1,
                            ) {
                                override fun configurePipeline(
                                    ctx: ChannelHandlerContext,
                                    protocol: String,
                                ) {
                                    when (protocol) {
                                        ApplicationProtocolNames.HTTP_2 -> {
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
                                                                H2StreamHandler(context, PATH_REWRITE),
                                                            )
                                                        }
                                                    },
                                                ),
                                            )
                                        }
                                        ApplicationProtocolNames.HTTP_1_1 -> {
                                            ctx.pipeline().addLast(HttpServerCodec())
                                            ctx.pipeline().addLast(HttpObjectAggregator(64 * 1024))
                                            ctx.pipeline().addLast(Http1Handler(context))
                                        }
                                        else -> ctx.close()
                                    }
                                }
                            },
                        )
                    }
                })
            val channel = bootstrap.bind(config.host, config.tlsBothPort).sync().channel()
            return TlsBothServer(channel, bossGroup, workerGroup)
        }
    }
}

/**
 * One HTTP/1.1 connection: reads the (aggregated) request, runs the same
 * [ScenarioEngine] dispatch as the Ktor server, and streams the
 * [ServeResult] plan back as response headers + content chunks.
 * Requests have no bodies (GET/HEAD only), so a 64 KiB aggregator is
 * ample; the response body is streamed in 8 KiB chunks and never held
 * whole in memory.
 */
private class Http1Handler(
    private val context: ServeContext,
) : ChannelDuplexHandler() {

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg !is FullHttpRequest) {
            super.channelRead(ctx, msg)
            return
        }
        try {
            handleRequest(ctx, msg)
        } finally {
            msg.release()
        }
    }

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        // Never swallow silently: an exception here closes the
        // connection, so the cause must be visible or the failure is
        // undebuggable.
        System.err.println("harness: tls-both http/1.1 error: $cause")
        ctx.close()
    }

    private fun handleRequest(ctx: ChannelHandlerContext, req: FullHttpRequest) {
        val uri = req.uri()
        val (path, rawQuery) = uri.split('?', limit = 2).let {
            it[0] to it.getOrNull(1)
        }
        val rewritten = TlsBothServer.PATH_REWRITE(path)
        val query = rawQuery?.split('&')
            ?.mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq < 0) part to "" else part.substring(0, eq) to part.substring(eq + 1)
            }?.toMap() ?: emptyMap()
        val host = req.headers().get(HttpHeaderNames.HOST)?.substringBefore(':') ?: "localhost"
        val localPort =
            (ctx.channel().localAddress() as? InetSocketAddress)?.port
                ?: context.config.tlsBothPort
        val request = HarnessRequest(
            method = req.method().name(),
            path = rewritten,
            query = query,
            rawQuery = rawQuery,
            range = req.headers().get(HttpHeaderNames.RANGE),
            ifRange = req.headers().get(HttpHeaderNames.IF_RANGE),
            cookie = req.headers().get(HttpHeaderNames.COOKIE),
            scheme = "https",
            host = host,
            localPort = localPort,
        )
        val result = try {
            ScenarioEngine.dispatch(context, request)
        } catch (e: Exception) {
            jsonError(500, "internal_error", "harness error: ${e.message}")
        }
        sendResponse(ctx, req, request, result)
    }

    private fun sendResponse(
        ctx: ChannelHandlerContext,
        req: FullHttpRequest,
        request: HarnessRequest,
        result: ServeResult,
    ) {
        // Phase 2.4 (T023, `reset-on-connect`): RST before any response
        // byte — no status line, no headers.
        if (result.resetBeforeResponse) {
            try {
                (ctx.channel().config() as? SocketChannelConfig)?.setSoLinger(0)
            } catch (_: Exception) {
                // The plain close below still ends the connection.
            }
            ctx.channel().close()
            log(request, result, 0)
            result.onComplete?.invoke()
            return
        }
        val keepAlive = HttpUtil.isKeepAlive(req)
        val response = DefaultHttpResponse(
            HttpVersion.HTTP_1_1,
            HttpResponseStatus.valueOf(result.status),
        )
        for ((name, value) in result.headers) {
            response.headers().set(name, value)
        }
        result.effectiveContentLength()?.let {
            response.headers().set(HttpHeaderNames.CONTENT_LENGTH, it.toString())
        }
        if (!keepAlive) {
            response.headers().set(HttpHeaderNames.CONNECTION, "close")
        }
        val limit = result.closeAfterBytes ?: result.resetAfterBytes
        val isReset = result.resetAfterBytes != null
        val throttle = result.throttleBytesPerSecond
        val hasBody = result.body.length > 0 && req.method() != HttpMethod.HEAD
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
            log(request, result, bytesWritten)
            result.onComplete?.invoke()
        }

        /** Ends the connection (FIN, or RST with SO_LINGER 0). */
        fun closeConnection() {
            if (isReset) {
                try {
                    (ctx.channel().config() as? SocketChannelConfig)?.setSoLinger(0)
                } catch (_: Exception) {
                    // The plain close below still ends the connection.
                }
            }
            ctx.channel().close()
        }

        /**
         * Writes one 8 KiB chunk. Returns true when more chunks remain.
         * A fault close ends the connection instead of writing the
         * terminating empty content; a non-keep-alive response closes
         * after the last chunk.
         */
        fun writeOneChunk(): Boolean {
            val length = minOf(DeterministicBytes.CHUNK_SIZE.toLong(), remaining).toInt()
            val chunk = sourceChunk(position, length)
            position += length
            remaining -= length
            bytesWritten += length
            ctx.write(DefaultHttpContent(Unpooled.wrappedBuffer(chunk)))
            return remaining > 0
        }

        fun endResponse() {
            if (limit != null) {
                ctx.flush()
                closeConnection()
            } else {
                ctx.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT)
                if (!keepAlive) ctx.channel().close()
            }
            finish()
        }

        ctx.write(response)
        if (!hasBody) {
            ctx.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT)
            if (!keepAlive) ctx.channel().close()
            finish()
            return
        }
        if (throttle == null || throttle <= 0) {
            while (writeOneChunk()) {
                // All chunks are flushed synchronously on the event loop.
            }
            endResponse()
        } else {
            fun scheduleNext() {
                if (!writeOneChunk()) {
                    endResponse()
                    return
                }
                val delayMs = DeterministicBytes.CHUNK_SIZE * 1000L / throttle
                ctx.executor().schedule(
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
