package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.SocketFactory
import javax.net.ssl.SSLException
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Proxy support (Phase 2.10, FR-1001–FR-1006, contracts §6,
 * research Decision 2.10-1): HTTP/SOCKS proxying for HTTP and FTP,
 * global + per-download, credentials as opaque references, never
 * silently direct.
 *
 * Two spec-wording corrections, verified against the OkHttp 5.4.0 jar
 * with `javap` (not guessed) — the spec's mental model of OkHttp's
 * proxy API is inaccurate in both halves, so this file implements the
 * spec's INTENT (proxying works; loopback bypasses) with the API
 * OkHttp actually has:
 *
 * 1. There is NO `nonProxyHosts` method on `OkHttpClient.Builder` (or
 *    on `OkHttpClient`) in 5.4.0. Loopback bypass is implemented with
 *    a [ProxySelector] instead: `select()` returns `NO_PROXY` for a
 *    bypass host and the configured proxy otherwise.
 * 2. For a SOCKS proxy OkHttp creates `new Socket(proxy)` itself and
 *    does NOT consult the configured `SocketFactory` — so "SOCKS via
 *    a SocketFactory supplied to OkHttp" cannot be the mechanism, and
 *    supplying one would actively BREAK the bypass: the factory's
 *    no-arg `createSocket()` cannot see the target, so a loopback
 *    connection built by it would still route through the SOCKS
 *    proxy. SOCKS for HTTP therefore goes through the same
 *    [ProxySelector] as HTTP (OkHttp's native SOCKS handling); the
 *    SOCKS `SocketFactory` ([SocksProxySocketFactory]) is supplied to
 *    Commons Net for FTP instead (FR-1002, where it IS the mechanism).
 *
 * Loopback-bypass scope (a second spec gap, decided here — see
 * [isLoopbackBypassHost]): the bypass covers the `localhost`
 * hostname (any case, optional trailing dot) and `::1` — NOT the
 * `127.0.0.1` IP literal. The spec names the bypass "for localhost",
 * and this scope is what makes the harness proof possible: the proxy
 * legs address the file server by its IP literal (`127.0.0.1`), while
 * the bypass leg addresses it by the name `localhost` and asserts no
 * proxy-log entry. A local server addressed by its IP literal goes
 * through the proxy; addressed by name it bypasses.
 *
 * Proxy kind (a third spec gap, decided here): the artifacts define
 * host/port/ref for the global proxy and the per-download override,
 * but no kind field — yet T055 requires proving BOTH an HTTP proxy
 * and a SOCKS proxy. The kind therefore lives in one new
 * `EngineSettings` key, `proxy_type` (`"http"` | `"socks"`,
 * null/absent = `"http"`); a per-download override changes only
 * host/port/ref and inherits the global kind (FR-1003 lists exactly
 * those three row fields — there is no place to store a per-download
 * kind). Phase 3's Settings UI must expose the kind selector.
 */
enum class ProxyKind {
    HTTP,
    SOCKS,
}

/**
 * One configured proxy: host + port + kind + optional opaque
 * credential reference (never a value). Null [ProxyConfig] (no proxy
 * configured) means direct — the engine only builds proxied clients
 * when a config is present, so a download with no proxy configured
 * behaves exactly as before 2.10.
 */
data class ProxyConfig(
    val host: String,
    val port: Int,
    val kind: ProxyKind,
    val credentialRef: CredentialRef?,
)

/**
 * Phase 2.10 (FR-1005, contracts §6.5): a connect-time failure
 * against a CONFIGURED proxy. Never-retry with reason
 * `PROXY_UNREACHABLE` (see `ErrorClassifier`): the proxy is down or
 * unreachable, and retrying would only burn the episode — and the
 * engine must never silently fall back to direct.
 */
class ProxyUnreachableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Phase 2.10 (FR-1002/FR-1004, contracts §6.2/§6.4): a proxy
 * configuration the engine cannot honour — an HTTP-only proxy for
 * FTP, or credentials on a SOCKS proxy (SOCKS5 auth needs a
 * process-wide `java.net.Authenticator`, which this micro-phase does
 * not install; silently dropping a credential the user configured
 * would be worse than failing clearly). Never-retry with reason
 * `PROXY_UNSUPPORTED` (see `ErrorClassifier`).
 */
class ProxyUnsupportedException(message: String) : IOException(message)

/**
 * Whether [host] bypasses a configured proxy: the `localhost`
 * hostname (case-insensitive, optional trailing dot) and the IPv6
 * loopback `::1`. The `127.0.0.1` IP literal is deliberately NOT in
 * this set — see the file doc: it is what the harness proof addresses
 * the file server by, and the spec names the bypass "for localhost".
 */
fun isLoopbackBypassHost(host: String): Boolean {
    val lower = host.trim().lowercase().removeSuffix(".").removeSurrounding("[", "]")
    return lower == "localhost" || lower == "::1"
}

/**
 * A [SocketFactory] whose sockets are pre-bound to a SOCKS proxy:
 * every `createSocket()` returns `Socket(Proxy(SOCKS, address))`,
 * so `connect(target)` performs the SOCKS handshake to the target.
 * Used by Commons Net for FTP/FTPS (FR-1002, `setSocketFactory`) and
 * by the FTP probe — never given to OkHttp (see the file doc: OkHttp
 * handles SOCKS natively via the [ProxySelector], and this factory
 * cannot see the target at `createSocket()` time, so it could not
 * honour the loopback bypass there).
 */
class SocksProxySocketFactory(
    proxyHost: String,
    proxyPort: Int,
) : SocketFactory() {
    private val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(proxyHost, proxyPort))

    override fun createSocket(): Socket = Socket(proxy)

    override fun createSocket(host: String, port: Int): Socket =
        Socket(proxy).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        Socket(proxy).apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

    override fun createSocket(host: InetAddress, port: Int): Socket =
        Socket(proxy).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        Socket(proxy).apply {
            bind(InetSocketAddress(localAddress, localPort))
            connect(InetSocketAddress(address, port))
        }
}

/**
 * Builds proxied clients from the two base OkHttp clients (Phase
 * 2.10, T056/T058, contracts §6.1/§6.3/§6.4). A null config returns
 * the base client untouched — no proxy, no wrapper, zero behaviour
 * change for downloads without a proxy configured.
 *
 * Per-download clients are built with `base.newBuilder()`, which
 * shares the base's dispatcher and connection pool (the 512/128
 * sizing from `DownloadHttpClient`) — a new client object per
 * download, never a new pool. A proxy change therefore applies to
 * new connections only (FR-1006): a download already running keeps
 * the client it started with.
 */
class ProxyClientFactory(
    private val baseDownloadClient: OkHttpClient,
    private val baseProbeClient: OkHttpClient,
    private val credentialStore: CredentialStore? = null,
    private val ftpSslContext: javax.net.ssl.SSLContext? = null,
    private val ftpConnectTimeoutMs: Int = 10_000,
) {
    /** Download client for [config] (null config = the base client). */
    fun downloadClientFor(config: ProxyConfig?): Call.Factory =
        if (config == null) baseDownloadClient else proxied(baseDownloadClient, config)

    /** Probe client for [config] (null config = the base client). */
    fun probeClientFor(config: ProxyConfig?): Call.Factory =
        if (config == null) baseProbeClient else proxied(baseProbeClient, config)

    /**
     * FTP transport for [config]: plain FTP with the SOCKS factory
     * when the kind is SOCKS, plain FTP otherwise. An HTTP-kind
     * config is rejected here (defense in depth — the engine throws
     * [ProxyUnsupportedException] before calling this, so production
     * never reaches this guard; a future caller that skips the
     * engine check still fails loudly instead of silently building
     * a direct transport).
     */
    fun ftpTransportFor(config: ProxyConfig?): FtpTransport {
        requireSocksForFtp(config)
        return FtpTransport(
            credentialStore = credentialStore,
            connectTimeoutMs = ftpConnectTimeoutMs,
            socketFactory = socksSocketFactory(config),
        )
    }

    /** FTPS twin of [ftpTransportFor]. */
    fun ftpsTransportFor(config: ProxyConfig?): FtpsTransport {
        requireSocksForFtp(config)
        return FtpsTransport(
            credentialStore = credentialStore,
            sslContext = ftpSslContext,
            connectTimeoutMs = ftpConnectTimeoutMs,
            socketFactory = socksSocketFactory(config),
        )
    }

    /** FTP probe for [config] (SOCKS factory when the kind is SOCKS). */
    fun ftpProbeClientFor(config: ProxyConfig?): FtpProbeClient {
        requireSocksForFtp(config)
        return CommonsFtpProbeClient(
            credentialStore = credentialStore,
            sslContext = ftpSslContext,
            connectTimeoutMs = ftpConnectTimeoutMs,
            socketFactory = socksSocketFactory(config),
        )
    }

    /**
     * Defense in depth for the FTP factory methods above: FTP(S)
     * can only go through a SOCKS proxy — an HTTP-kind config has
     * no FTP mechanism, so fail fast instead of silently building
     * a direct transport. Null config (no proxy) passes: direct
     * FTP is the pre-2.10 path.
     */
    private fun requireSocksForFtp(config: ProxyConfig?) {
        if (config?.kind == ProxyKind.HTTP) {
            throw ProxyUnsupportedException(
                "FTP requires a SOCKS proxy; the configured proxy is HTTP-only",
            )
        }
    }

    /** The SOCKS factory for [config], or null (no proxy / HTTP kind). */
    private fun socksSocketFactory(config: ProxyConfig?): SocketFactory? =
        if (config?.kind == ProxyKind.SOCKS) SocksProxySocketFactory(config.host, config.port) else null

    private fun proxied(base: OkHttpClient, config: ProxyConfig): Call.Factory {
        if (config.kind == ProxyKind.SOCKS && config.credentialRef != null) {
            // SOCKS credentials are not supported (see the
            // ProxyUnsupportedException doc): fail fast here, at client
            // build time, rather than connecting unauthenticated and
            // failing at the proxy with a confusing error.
            throw ProxyUnsupportedException(
                "SOCKS proxy credentials are not supported; remove the credential or use an HTTP proxy",
            )
        }
        val client = base.newBuilder()
            .proxySelector(proxySelectorFor(config))
            .apply {
                if (config.kind == ProxyKind.HTTP) {
                    proxyAuthenticator(proxyAuthenticator(config))
                }
            }
            .build()
        // Connect failures against the configured proxy surface as
        // ProxyUnreachableException (never silently direct).
        return ProxyAwareCallFactory(client)
    }

    /**
     * Proxy selection: the configured proxy for every host except a
     * loopback-bypass host, which goes direct ([isLoopbackBypassHost]).
     * One selector serves both kinds — OkHttp picks the proxy type
     * from the [Proxy] itself (HTTP → CONNECT tunnel, SOCKS →
     * `new Socket(proxy)` with the JDK SOCKS handshake). Internal so
     * the unit test can pin the bypass rules directly.
     */
    internal fun proxySelectorFor(config: ProxyConfig): ProxySelector {
        val proxy = Proxy(
            if (config.kind == ProxyKind.HTTP) Proxy.Type.HTTP else Proxy.Type.SOCKS,
            InetSocketAddress(config.host, config.port),
        )
        return object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                val host = uri.host ?: return listOf(proxy)
                return if (isLoopbackBypassHost(host)) listOf(Proxy.NO_PROXY) else listOf(proxy)
            }

            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
        }
    }

    /**
     * HTTP proxy authentication (contracts §6.4, T058): resolves the
     * [CredentialRef] per 407 challenge and clears the value
     * immediately after building the header (same discipline as
     * `FtpSupport.resolveLogin` — the stored value encodes
     * `user:password`, split on the first `:`).
     *
     * The resolve is `runBlocking` on purpose: OkHttp's
     * `Authenticator.authenticate` is synchronous, and it runs on the
     * calling (worker) thread, which is already doing blocking I/O —
     * the resolve is a fast local read (in-memory now, Keystore in
     * Phase 3.6), never a network call. Never retried: when the
     * request already carries `Proxy-Authorization`, the proxy
     * rejected those credentials once — returning null hands the 407
     * to the engine, which fails with `PROXY_AUTH_FAILED` instead of
     * burning round-trips (and the engine never retries a 407).
     */
    private fun proxyAuthenticator(config: ProxyConfig): Authenticator = Authenticator { _, response ->
        if (response.request.header("Proxy-Authorization") != null) return@Authenticator null
        val ref = config.credentialRef ?: return@Authenticator null
        val store = credentialStore ?: return@Authenticator null
        val value = runBlocking { store.resolve(ref) } ?: return@Authenticator null
        try {
            val (user, password) = splitCredential(value)
            try {
                response.request.newBuilder()
                    .header("Proxy-Authorization", Credentials.basic(user, password.concatToString()))
                    .build()
            } finally {
                password.fill('\u0000')
            }
        } finally {
            value.fill('\u0000')
        }
    }
}

/**
 * A [Call.Factory] that converts connect-time failures against a
 * configured proxy into [ProxyUnreachableException] (FR-1005,
 * contracts §6.5). Only the connect phase is converted: `execute()`
 * throwing means no response was received, so the failure is at the
 * proxy (OkHttp connects to the proxy first — it cannot fail at the
 * origin without first reaching the proxy). Read failures after a
 * response are not converted — they pass through unchanged.
 *
 * `SocketTimeoutException` is converted only when its message says
 * "connect": the download client's read timeout is 0, but the probe
 * client's is 10 s, so a bare read timeout must not be misread as a
 * dead proxy.
 */
private class ProxyAwareCallFactory(
    private val delegate: Call.Factory,
) : Call.Factory {
    override fun newCall(request: Request): Call = ProxyAwareCall(delegate.newCall(request))

    private class ProxyAwareCall(
        private val delegate: Call,
    ) : Call by delegate {
        override fun execute(): Response {
            try {
                return delegate.execute()
            } catch (e: ConnectException) {
                throw ProxyUnreachableException("proxy unreachable: ${e.message}", e)
            } catch (e: UnknownHostException) {
                throw ProxyUnreachableException("proxy host unresolvable: ${e.message}", e)
            } catch (e: NoRouteToHostException) {
                throw ProxyUnreachableException("proxy unreachable: ${e.message}", e)
            } catch (e: SocketException) {
                // The JDK SOCKS path re-wraps a refused TCP connect
                // as a plain unprefixed SocketException("Connection
                // refused") (SocksSocketImpl.connect) — not a
                // ConnectException — so without this branch a dead
                // SOCKS proxy escapes unmapped (FR-1005).
                throw ProxyUnreachableException("proxy unreachable: ${e.message}", e)
            } catch (e: SocketTimeoutException) {
                if (e.message?.contains("connect", ignoreCase = true) == true) {
                    throw ProxyUnreachableException("proxy connect timed out: ${e.message}", e)
                }
                throw e
            }
        }

        override fun clone(): Call = ProxyAwareCall(delegate.clone())
    }
}

/**
 * Converts a connect-time [IOException] into [ProxyUnreachableException]
 * when a proxy is configured (`whenProxied` — e.g. an FTP transport
 * built with a SOCKS factory). TLS failures stay `TLS_ERROR`, and a
 * proxy exception passes through unchanged; anything else is returned
 * as-is. The FTP transports use this in their connect catch — the
 * HTTP path gets the same conversion from [ProxyAwareCallFactory].
 */
internal fun IOException.asProxyUnreachable(whenProxied: Boolean): IOException {
    if (!whenProxied) return this
    return when (this) {
        is ProxyUnreachableException, is ProxyUnsupportedException -> this
        is SSLException -> this
        is ConnectException, is UnknownHostException, is NoRouteToHostException ->
            ProxyUnreachableException("proxy unreachable: $message", this)
        is SocketException ->
            // Plain SocketException: the JDK SOCKS path re-wraps a
            // refused TCP connect as SocketException("Connection
            // refused") (SocksSocketImpl.connect), not a
            // ConnectException. Must sit after the specific
            // subclasses above (ConnectException and
            // NoRouteToHostException both extend SocketException).
            ProxyUnreachableException("proxy unreachable: $message", this)
        is SocketTimeoutException ->
            if (message?.contains("connect", ignoreCase = true) == true) {
                ProxyUnreachableException("proxy connect timed out: $message", this)
            } else {
                this
            }
        else -> this
    }
}
