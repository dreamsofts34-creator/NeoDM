package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import com.dreamsofts.neodm.runtime.TransportRange
import com.dreamsofts.neodm.runtime.TransportValidators
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response

/**
 * The existing HTTP path, moved behind [Transport] (Phase 2.9, T047,
 * FR-901). No behaviour change: the request construction below is the
 * Phase 1 code from `EngineImpl.buildSegmentRequest` /
 * `buildRequest`, moved verbatim — bounded `Range: bytes=start-end`
 * when the end is known, open-ended `bytes=start-` otherwise,
 * `If-Range` from the stored strong ETag else Last-Modified, and
 * `Accept-Encoding: identity` so no transport ever gunzips a ranged
 * body. The credential is ignored (HTTP auth is not credential-ref
 * auth); validators are honoured.
 *
 * One connection per call, like the Phase 1 workers: the engine opens
 * one `HttpTransport` connection per segment attempt / single-stream
 * attempt and closes it with `use`.
 */
class HttpTransport(
    private val downloadClient: Call.Factory,
) : Transport {

    override val schemes: Set<String> = setOf("http", "https")

    override suspend fun openRange(
        url: String,
        range: TransportRange,
        credential: CredentialRef?,
        validators: TransportValidators?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection {
        val builder = Request.Builder().url(url)
            .header("Accept-Encoding", "identity")
        // Phase 3.14 (T097): the row + site-rule headers. The URL here
        // is the probed finalUrl (post-redirect), so these go to the
        // host the probe already vetted; OkHttp strips Authorization
        // itself on a cross-host redirect at segment time.
        for ((name, value) in headers) builder.header(name, value)
        if (range.endInclusive != null) {
            builder.header("Range", "bytes=${range.start}-${range.endInclusive}")
        } else {
            builder.header("Range", "bytes=${range.start}-")
        }
        val validator = validators?.etag ?: validators?.lastModified
        if (validator != null) builder.header("If-Range", validator)
        return execute(builder.build(), onAttemptStarted)
    }

    override suspend fun openStream(
        url: String,
        credential: CredentialRef?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection {
        val builder = Request.Builder().url(url)
            .header("Accept-Encoding", "identity")
        for ((name, value) in headers) builder.header(name, value)
        return execute(builder.build(), onAttemptStarted)
    }

    override suspend fun supportsRange(url: String): Boolean = true

    private fun execute(
        request: Request,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection {
        val call = downloadClient.newCall(request)
        // Sim run 5 (S01/S02/S03): register the call BEFORE the
        // blocking execute() — a worker stalled waiting for response
        // headers is otherwise un-cancellable (coroutine cancellation
        // cannot interrupt a blocked thread; only Call.cancel() can,
        // and the connection handle only exists after execute()
        // returns). A pause racing this registration still wins:
        // OkHttp's execute() throws at once on an already-cancelled
        // call, so there is no un-cancellable window after newCall.
        // NOT a callTimeout: OkHttp's callTimeout spans the whole
        // call including the body, so any bound there would kill
        // every download whose total transfer outlasts it; the
        // readTimeout stays 0 and the stall watchdog still owns the
        // 20 s rule (see DownloadHttpClient).
        onAttemptStarted?.invoke(OpenAttemptHandle { call.cancel() })
        val response = call.execute()
        return HttpTransportConnection(response, call)
    }
}

/** A [TransportConnection] over one OkHttp call + response. */
internal class HttpTransportConnection(
    private val response: Response,
    private val call: Call,
) : TransportConnection {
    override val status: Int get() = response.code
    override fun header(name: String): String? = response.header(name)
    override val body get() = response.body.byteStream()
    override fun cancel() = call.cancel()
    override fun close() = response.close()
}
