package com.dreamsofts.neodm.harness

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
) {
    val httpBase: String get() = "http://127.0.0.1:$httpPort"
    val httpsBase: String get() = "https://127.0.0.1:$httpsPort"
    val h2Base: String get() = "https://127.0.0.1:$h2Port"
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
    /** Exact bytes (gzip slices, JSON/text bodies). */
    data class Raw(val bytes: ByteArray) : Body
    /** Gzip stream bytes `[start, endInclusive]` of the pre-compressed file. */
    data class Gzip(val start: Long, val endInclusive: Long) : Body
    object Empty : Body

    val length: Long
        get() = when (this) {
            is Bytes -> endInclusive - start + 1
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
    /** Throttle the body to this many bytes/second (the `slow` scenario). */
    val throttleBytesPerSecond: Long? = null,
    /** Runs after the response finishes (success or abort): resource cleanup. */
    val onComplete: (() -> Unit)? = null,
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
) {
    /** Actual bound ports; updated by [HarnessServer] after start. */
    @Volatile
    var urls: HarnessUrls = HarnessUrls(config.httpPort, config.httpsPort, config.h2Port)

    /** `Last-Modified` value: the harness start time, as an HTTP-date. */
    val lastModifiedHttpDate: String = RangeSupport.httpDate(startedAt)

    /** The gzip stream of the file, compressed once per run (deterministic). */
    val gzipBytes: ByteArray by lazy { DeterministicBytes.gzipBytes(config.fileSize) }
}
