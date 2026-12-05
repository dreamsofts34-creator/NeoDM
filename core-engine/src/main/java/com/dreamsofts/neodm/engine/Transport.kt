package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.network.FtpTransport
import com.dreamsofts.neodm.network.FtpsTransport
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.RestUnsupportedException
import com.dreamsofts.neodm.runtime.TransportConnection
import com.dreamsofts.neodm.runtime.TransportRange
import com.dreamsofts.neodm.runtime.TransportValidators

/**
 * One transfer protocol behind which HTTP and FTP both run (Phase 2.9,
 * FR-901, data-model.md §2.9, contracts §5). The planner, workers,
 * retry, checkpoint, and recovery code call this interface and never
 * branch on transport; only the implementation differs. HTTP stays the
 * default transport.
 *
 * `openRange` / `openStream` open exactly one connection and return it;
 * the caller owns the connection (closes it via `use`). A failure to
 * establish the connection throws [java.io.IOException] (the engine's
 * retry taxonomy applies); a server that rejects `REST` throws
 * [RestUnsupportedException], which the engine routes to the
 * single-stream fallback (FR-903) instead of the retry path.
 *
 * `schemes` is the routing key the engine selects on — it is selection
 * metadata, not part of the data-model's three transfer methods.
 */
interface Transport {
    /** URL schemes this transport handles (`http`/`https`, `ftp`, `ftps`). */
    val schemes: Set<String>

    /**
     * Opens one ranged connection for a segment: returns the response
     * for [range]. `credential` is the opaque reference for FTP/FTPS
     * auth (null = anonymous); HTTP ignores it. `validators` carries
     * the resume validators for HTTP's `If-Range` (null = none).
     *
     * @throws RestUnsupportedException when the server rejects `REST`.
     *
     * Suspend because credential resolution ([CredentialStore.resolve])
     * is suspend. The transfer itself is blocking I/O on the calling
     * worker thread, exactly like OkHttp's `Call.execute()` in
     * [HttpTransport].
     *
     * Phase 3.14 (T097): [headers] carries the row + site-rule
     * headers (Referer, User-Agent, Cookie, Authorization). HTTP
     * applies them; FTP ignores them (no header concept). Default
     * empty keeps every existing caller compiling.
     *
     * Sim run 5 (S01/S02/S03): [onAttemptStarted] is the pre-open
     * cancellation seam — the transport invokes it with the attempt's
     * handle the moment the attempt is created, *before* the blocking
     * open returns, so the engine can interrupt a worker stalled
     * waiting for response headers (a stall the connection handle
     * cannot reach, because the connection does not exist yet). A
     * transport that cannot offer a pre-response handle (FTP) simply
     * never invokes it; the engine's bounded pause join is the
     * backstop there. Null = no registration (all pre-existing
     * callers).
     */
    suspend fun openRange(
        url: String,
        range: TransportRange,
        credential: CredentialRef?,
        validators: TransportValidators? = null,
        headers: Map<String, String> = emptyMap(),
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)? = null,
    ): TransportConnection

    /**
     * Opens a single-stream connection (unknown length, REST-unsupported
     * FTP). `credential` is the opaque reference for FTP/FTPS auth
     * (null = anonymous); HTTP ignores it.
     *
     * Phase 3.14 (T097): [headers] as in [openRange].
     *
     * Sim run 5 (S01/S02/S03): [onAttemptStarted] as in [openRange].
     */
    suspend fun openStream(
        url: String,
        credential: CredentialRef?,
        headers: Map<String, String> = emptyMap(),
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)? = null,
    ): TransportConnection

    /**
     * Whether this transport supports ranged resume for the given URL.
     * HTTP always returns true: HTTP range support is per-URL probe
     * knowledge (`OkHttpProbeClient`), not a transport property — the
     * transport always attempts ranges and the engine handles 200/206.
     * FTP tests the capability directly (`REST 0` on a control
     * connection) and never trusts the `FEAT` advertisement.
     *
     * Suspend like the open methods: the FTP check opens a control
     * connection and logs in, which resolves credentials.
     */
    suspend fun supportsRange(url: String): Boolean
}

/**
 * The stored [com.dreamsofts.neodm.data.Transport] for a URL, by
 * scheme. Unknown schemes map to HTTP only when they are HTTP(S);
 * anything else is rejected — the engine never silently downloads a
 * scheme it does not understand over HTTP.
 */
fun transportForScheme(url: String): com.dreamsofts.neodm.data.Transport {
    val scheme = try {
        java.net.URI(url).scheme?.lowercase() ?: ""
    } catch (_: Exception) {
        ""
    }
    return when (scheme) {
        "http", "https" -> com.dreamsofts.neodm.data.Transport.HTTP
        "ftp" -> com.dreamsofts.neodm.data.Transport.FTP
        "ftps" -> com.dreamsofts.neodm.data.Transport.FTPS
        else -> throw IllegalArgumentException("unsupported URL scheme '$scheme'")
    }
}

/**
 * Delegation adapter (Phase 2.9): presents a `:core-network` FTP
 * client as a [Transport]. Needed only because of the module graph —
 * `:core-network` cannot implement an interface from `:core-engine`
 * (dependency cycle) — so the Commons Net wrapper lives in
 * `:core-network` and this class, beside the interface, delegates every
 * call to it unchanged. No behaviour, no branching, no second
 * abstraction (FR-909): the workers still see exactly one `Transport`.
 */
class FtpTransportAdapter(private val delegate: FtpTransport) : Transport {
    override val schemes: Set<String> get() = delegate.schemes

    // Phase 3.14 (T097): the interface gained `headers`; FTP has no
    // header concept, so the adapter accepts it and does not forward it.
    // Sim run 5 (S01/S02/S03): `onAttemptStarted` is likewise
    // accepted and ignored — Commons Net FTP offers no pre-connect
    // cancellable handle, so a header stall on FTP relies on the
    // engine's bounded pause join as the backstop.
    override suspend fun openRange(
        url: String,
        range: TransportRange,
        credential: CredentialRef?,
        validators: TransportValidators?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection = delegate.openRange(url, range, credential, validators)

    override suspend fun openStream(
        url: String,
        credential: CredentialRef?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection =
        delegate.openStream(url, credential)

    override suspend fun supportsRange(url: String): Boolean = delegate.supportsRange(url)
}

/** FTPS twin of [FtpTransportAdapter] (same module-graph seam). */
class FtpsTransportAdapter(private val delegate: FtpsTransport) : Transport {
    override val schemes: Set<String> get() = delegate.schemes

    // Phase 3.14 (T097): as above — FTP ignores headers.
    override suspend fun openRange(
        url: String,
        range: TransportRange,
        credential: CredentialRef?,
        validators: TransportValidators?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection = delegate.openRange(url, range, credential, validators)

    override suspend fun openStream(
        url: String,
        credential: CredentialRef?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
    ): TransportConnection =
        delegate.openStream(url, credential)

    override suspend fun supportsRange(url: String): Boolean = delegate.supportsRange(url)
}
