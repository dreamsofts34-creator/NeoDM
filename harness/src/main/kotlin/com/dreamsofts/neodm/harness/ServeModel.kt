package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.FtpCommandLog
import com.dreamsofts.neodm.harness.scenarios.ProxyLog
import java.security.SecureRandom
import java.time.Instant

/**
 * Actual listener URLs (after bind — ports may be OS-assigned when the
 * config uses port 0). Tests read the real ports back from here (FR-020).
 */
data class HarnessUrls(
    val httpPort: Int,
    val httpsPort: Int,
    val h2Port: Int,
    val tlsBothPort: Int,
    /** FTP control port (0 = not started — only when the config disables it). */
    val ftpPort: Int = 0,
    /** HTTP proxy port, no auth (0 = not started). */
    val httpProxyPort: Int = 0,
    /** Second HTTP proxy port, no auth (0 = not started). */
    val httpProxyPort2: Int = 0,
    /** HTTP proxy port requiring Basic auth (0 = not started). */
    val httpProxyAuthPort: Int = 0,
    /** SOCKS5 proxy port, no auth (0 = not started). */
    val socksProxyPort: Int = 0,
) {
    val httpBase: String get() = "http://127.0.0.1:$httpPort"
    val httpsBase: String get() = "https://127.0.0.1:$httpsPort"
    val h2Base: String get() = "https://127.0.0.1:$h2Port"
    val tlsBothBase: String get() = "https://127.0.0.1:$tlsBothPort"
    val ftpBase: String get() = "ftp://127.0.0.1:$ftpPort"
}

/** One request, in transport-independent form (Ktor and raw-Netty h2 share it). */
data class HarnessRequest(
    val method: String,
    /** Path only, no query string, e.g. `/dropped-connection/file.bin`. */
    val path: String,
    /** First value per query key. */
    val query: Map<String, String>,
    /** Raw query string (without `?`), or null. Used for logging (redacted). */
    val rawQuery: String?,
    val range: String?,
    val ifRange: String?,
    /**
     * The raw `Cookie` request header, if any (Phase 4.2, T035: the
     * `cookie-gated-page` scenario gates its file on it). Carried
     * verbatim — the value is a harness test token, never a real
     * credential — and never written to the request log (the log
     * records method/path/range/status/bytes only).
     */
    val cookie: String? = null,
    /**
     * Phase 3.14 (T096): the whitelisted request headers for the log
     * (Referer, User-Agent; Authorization/Cookie as `<present>` only —
     * a credential value is never recorded). Other headers are not
     * captured: the log stays small and never leaks a token.
     */
    val headers: Map<String, String> = emptyMap(),
    /** `http` or `https`, as the request arrived. */
    val scheme: String,
    /** Host from the request (Host header / authority), without port. */
    val host: String,
    /** Local port the request arrived on. */
    val localPort: Int,
) {
    /** Path + query, as logged (the `sig` value is redacted by [RequestLog]). */
    val pathWithQuery: String get() = if (rawQuery == null) path else "$path?$rawQuery"
}

/** Body of a [ServeResult]. Adapters stream it; handlers never allocate it. */
sealed interface Body {
    /** Deterministic bytes `[start, endInclusive]` of [generation]. */
    data class Bytes(val start: Long, val endInclusive: Long, val generation: Int) : Body

    /**
     * Phase 2.7 (T039): deterministic generation-1 bytes
     * `[start, endInclusive]` with exactly one byte flipped — the byte at
     * absolute offset [flipAt] is incremented by 1 (mod 256). Same length
     * and same ETag as the true file, so the engine downloads it as a
     * normal file and only verification catches it (`corrupted-byte`).
     */
    data class Flipped(val start: Long, val endInclusive: Long, val flipAt: Long) : Body

    /** Exact bytes (gzip slices, JSON/text bodies). */
    data class Raw(val bytes: ByteArray) : Body
    /** Gzip stream bytes `[start, endInclusive]` of the pre-compressed file. */
    data class Gzip(val start: Long, val endInclusive: Long) : Body
    object Empty : Body

    val length: Long
        get() = when (this) {
            is Bytes -> endInclusive - start + 1
            is Flipped -> endInclusive - start + 1
            is Raw -> bytes.size.toLong()
            is Gzip -> endInclusive - start + 1
            Empty -> 0L
        }
}

/**
 * A scenario handler's decision: status, headers, body, and how the body
 * is streamed. Transport adapters (Ktor, raw-Netty h2) execute the plan;
 * the decision itself is transport-independent, which is what lets one
 * scenario implementation serve all three listeners.
 */
data class ServeResult(
    val status: Int,
    /** Headers to send (insertion order). `Content-Length` is NOT set here. */
    val headers: LinkedHashMap<String, String>,
    val body: Body,
    /** Scenario name for the request log, or null for `__harness`/unknown paths. */
    val scenario: String?,
    /**
     * Explicit `Content-Length` to send (e.g. `truncated-body` sends the
     * full file size while serving fewer bytes), or null to send the body
     * length — unless [omitContentLength] is set.
     */
    val contentLengthOverride: Long? = null,
    /** Send no `Content-Length` at all (chunked / close-delimited bodies). */
    val omitContentLength: Boolean = false,
    /** Write only this many body bytes, then close the connection (FIN). */
    val closeAfterBytes: Long? = null,
    /** Write only this many body bytes, then close with a TCP RST. */
    val resetAfterBytes: Long? = null,
    /**
     * Phase 2.4 (T023): close the connection with a TCP RST *before*
     * sending any response byte (no status line, no headers). The client
     * observes the reset while establishing the request — `call.execute()`
     * throws a "Connection reset" `IOException` — which is what the
     * engine's FR-004 evidence rule classifies (`reset-on-connect`).
     * Distinct from [resetAfterBytes], which RSTs mid-body (after the
     * headers were sent, so the client sees it as a body-read failure).
     */
    val resetBeforeResponse: Boolean = false,
    /** Throttle the body to this many bytes/second (the `slow` scenario). */
    val throttleBytesPerSecond: Long? = null,
    /** Runs after the response finishes (success or abort): resource cleanup. */
    val onComplete: (() -> Unit)? = null,
    /**
     * Harness-fix (2026-11-29): non-blocking delay before any response
     * byte is sent, in milliseconds (0 = none). The Ktor adapter
     * suspends with `delay()` — the event-loop thread stays free, so
     * other requests are served during the wait. The raw-Netty adapters
     * (h2-only, tls-both) ignore this field; it is only set for
     * responses served on the Ktor listeners. Replaces a
     * `Thread.sleep` in a handler, which blocked the event-loop thread
     * and delayed unrelated requests assigned to it (the enc3 sleep
     * delayed one key fetch per run by ~3 s and collapsed the pause
     * leg's pause window to milliseconds).
     */
    val delayBeforeResponseMs: Long = 0,
) {
    /** `Content-Length` to send: override, else the body length, else none. */
    fun effectiveContentLength(): Long? =
        if (omitContentLength) null else contentLengthOverride ?: body.length
}

/**
 * Per-run harness state shared by every scenario handler (data-model.md §1).
 * Built once per [HarnessServer.start]; immutable except [urls], which is
 * filled in with the actual bound ports after the listeners start.
 */
class ServeContext(
    val config: HarnessConfig,
    val log: RequestLog,
    val registry: ScenarioRegistry,
    val startedAt: Instant = Instant.now(),
    /** Per-run random 256-bit HMAC key for signed URLs; never logged. */
    val signingKey: ByteArray = SecureRandom().let { random ->
        ByteArray(32).also { random.nextBytes(it) }
    },
    /** Shared TCP-accept log: every listener records into this instance. */
    val connections: ConnectionLog = ConnectionLog(),
    /**
     * Phase 2.9: the FTP command log (one entry per FTP control
     * command, PASS argument always redacted). The FTP server records
     * into this instance; `GET /__harness/ftp-log` reads it.
     */
    val ftpLog: FtpCommandLog = FtpCommandLog(),
    /**
     * Phase 2.10: the proxy log (one entry per proxied request /
     * SOCKS CONNECT, credential values never recorded). The proxy
     * servers record into this instance; `GET /__harness/proxy-log`
     * reads it.
     */
    val proxyLog: ProxyLog = ProxyLog(),
) {
    /** Actual bound ports; updated by [HarnessServer] after start. */
    @Volatile
    var urls: HarnessUrls =
        HarnessUrls(config.httpPort, config.httpsPort, config.h2Port, config.tlsBothPort)

    /** `Last-Modified` value: the harness start time, as an HTTP-date. */
    val lastModifiedHttpDate: String = RangeSupport.httpDate(startedAt)

    /** The gzip stream of the file, compressed once per run (deterministic). */
    val gzipBytes: ByteArray by lazy { DeterministicBytes.gzipBytes(config.fileSize) }
}
