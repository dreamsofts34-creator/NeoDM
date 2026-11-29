package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import com.dreamsofts.neodm.runtime.RestUnsupportedException
import com.dreamsofts.neodm.runtime.TransportConnection
import com.dreamsofts.neodm.runtime.TransportRange
import com.dreamsofts.neodm.runtime.TransportValidators
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply

/**
 * FTP behind the `Transport` contract (Phase 2.9, FR-902/FR-903/FR-905,
 * contracts §5.2–§5.3): Apache Commons Net 3.12.0 `FTPClient`, passive
 * mode only, `REST`+`RETR` per segment connection (one connection per
 * worker, like the HTTP/1.1 workers), resume from durable offsets
 * under the same rules as HTTP. Active mode is never attempted.
 *
 * One connection per `openRange`/`openStream` call: the client is
 * created, logged in, used for exactly one `RETR`, and disconnected
 * when the returned connection closes. Credentials resolve at connect
 * time from the [CredentialStore] (null store = anonymous login only;
 * a reference with no store fails fast — see [FtpSupport.resolveLogin]).
 *
 * FTP reply codes are mapped to HTTP-like statuses ([mapFtpReplyToStatus])
 * so the engine's existing status taxonomy applies unchanged (550 →
 * 404, 530 → 530 `FTP_AUTH_FAILED`, transient 4xx → 503). A refused
 * `REST` throws [RestUnsupportedException] (the FR-903 fallback), never
 * a faked resume.
 */
open class FtpTransport(
    protected val credentialStore: CredentialStore? = null,
    protected val connectTimeoutMs: Int = 10_000,
    /**
     * Phase 2.10 (FR-1002, contracts §6.2): the SOCKS `SocketFactory`
     * for a configured SOCKS proxy (supplied by
     * [ProxyClientFactory]); null = no proxy. Applied per connection
     * in [applySocketFactory] — never for a loopback-bypass host.
     */
    protected val socketFactory: javax.net.SocketFactory? = null,
) {
    open val schemes: Set<String> = setOf("ftp")

    /**
     * One ranged connection: login → `TYPE I` → passive → `SIZE` →
     * `REST start` → `RETR`. Validators are ignored (FTP has no
     * validator concept — resume safety rests on the probe's `SIZE`).
     *
     * @throws RestUnsupportedException when the server rejects `REST`.
     */
    open suspend fun openRange(
        url: String,
        range: TransportRange,
        credential: CredentialRef?,
        validators: TransportValidators? = null,
    ): TransportConnection = open(url, range, credential)

    /** One whole-file connection: login → `TYPE I` → passive → `SIZE` → `RETR`. */
    open suspend fun openStream(url: String, credential: CredentialRef?): TransportConnection =
        open(url, null, credential)

    /**
     * Whether the server supports ranged resume: a direct `REST 0`
     * probe on a fresh control connection. Never trusts the `FEAT`
     * advertisement (a server may list `REST` and still reject it).
     * Anonymous login; false when login fails.
     *
     * Sends `REST` explicitly and reads its reply code: Commons Net's
     * `setRestartOffset` only records the offset in a field (it never
     * talks to the server — the `REST` is sent lazily inside
     * `retrieveFileStream`), so it cannot test the capability, and a
     * `REST 0` must be sent even for offset zero (the field path skips
     * zero offsets entirely).
     */
    open suspend fun supportsRange(url: String): Boolean {
        val parsed = try {
            parseFtpUrl(url)
        } catch (_: Exception) {
            return false
        }
        val client = newClient()
        applySocketFactory(client, parsed.host)
        return try {
            connectAndLogin(client, parsed, null)
            val code = client.sendCommand("REST", "0")
            FTPReply.isPositiveIntermediate(code) || FTPReply.isPositiveCompletion(code)
        } catch (_: Exception) {
            false
        } finally {
            disconnectQuietly(client)
        }
    }

    /**
     * Creates the control client. Subclasses override this to supply
     * the TLS client ([FtpsTransport]); the open sequence below is
     * shared.
     */
    protected open fun newClient(): FTPClient = FTPClient()

    /**
     * Connects + logs in. Returns normally only when logged in;
     * throws [FtpLoginRefusedException] (non-530 refusal) or
     * [IOException] (connect/TLS failure). A 530 is NOT thrown: it is
     * the caller's error-connection case (see [open]).
     *
     * Internal (not protected): the parameter type [FtpUrl] is
     * internal, and a protected function in a public class may not
     * expose an internal type. Subclasses in this module override it
     * as `internal override`.
     */
    internal open suspend fun connectAndLogin(
        client: FTPClient,
        parsed: FtpUrl,
        credential: CredentialRef?,
    ) {
        client.connectTimeout = connectTimeoutMs
        // Control socket: bounded (bounds completePendingCommand on a
        // dead peer). Data reads stay unbounded — the engine's stall
        // watchdog owns the timeout and aborts via cancel().
        client.connect(parsed.host, parsed.port)
        try {
            client.soTimeout = CONTROL_SOCKET_TIMEOUT_MS
        } catch (_: Exception) {
        }
        val (user, password) = resolveLogin(credentialStore, credential)
        login(client, user, password)
        client.setFileType(FTP.BINARY_FILE_TYPE)
    }

    private suspend fun open(
        url: String,
        range: TransportRange?,
        credential: CredentialRef?,
    ): TransportConnection {
        val parsed = parseFtpUrl(url)
        val client = newClient()
        applySocketFactory(client, parsed.host)
        try {
            try {
                connectAndLogin(client, parsed, credential)
            } catch (e: FtpLoginRefusedException) {
                // Refused login → an error connection with the mapped
                // status, so the engine terminates with FTP_AUTH_FAILED
                // (530) instead of retrying a bad password in a loop
                // (FR-907); a transient refusal (421 → 503) retries.
                // The error connection does not own the client: close
                // the control connection here, or it would leak.
                disconnectQuietly(client)
                return FtpErrorConnection(mapFtpReplyToStatus(e.replyCode))
            }
            client.enterLocalPassiveMode()
            // Explicit method call, not the property: the `dataTimeout`
            // property is `Duration`-typed in Commons Net 3.12, while
            // the `int` overload is what the engine means (0 = the
            // stall watchdog owns the timeout via cancel()).
            client.setDataTimeout(0)
            val total = sizeOf(client, parsed.path)
            if (range != null) {
                // `REST` is sent explicitly and its reply read: relying
                // on `setRestartOffset` + `retrieveFileStream` would
                // hide a rejection (the lazy `REST` inside the data
                // connection only makes `retrieveFileStream` return
                // null, indistinguishable from a `RETR` failure). The
                // offset field is left at zero on purpose — the
                // explicit `REST` already set the server-side offset,
                // and a set field would make the client send `REST`
                // again before `RETR`.
                val code = try {
                    client.sendCommand("REST", range.start.toString())
                } catch (e: IOException) {
                    throw RestUnsupportedException("FTP REST failed: ${e.message}")
                }
                if (!FTPReply.isPositiveIntermediate(code) && !FTPReply.isPositiveCompletion(code)) {
                    throw RestUnsupportedException("FTP server rejected REST (reply $code)")
                }
            }
            val stream = client.retrieveFileStream(parsed.path)
            if (stream == null) {
                val code = client.replyCode
                // Same as above: the error connection does not own the
                // client, so close the control connection here.
                disconnectQuietly(client)
                return FtpErrorConnection(mapFtpReplyToStatus(code))
            }
            val status = if (range != null) 206 else 200
            val contentRange = if (range != null) {
                val end = range.endInclusive ?: total?.minus(1)
                if (end != null && total != null) "bytes ${range.start}-$end/$total" else null
            } else {
                null
            }
            val expectedLength = if (range != null) {
                range.endInclusive?.let { it - range.start + 1 } ?: total?.let { it - range.start }
            } else {
                total
            }
            return FtpTransferConnection(client, stream, status, contentRange, expectedLength)
        } catch (e: RestUnsupportedException) {
            disconnectQuietly(client)
            throw e
        } catch (e: IOException) {
            disconnectQuietly(client)
            // Phase 2.10 (FR-1005): a connect-time failure with a SOCKS
            // proxy configured is a dead proxy, not an origin failure —
            // and it must never silently fall back to direct.
            throw e.asProxyUnreachable(socketFactory != null)
        }
    }

    /**
     * Phase 2.10 (FR-1002): applies the SOCKS factory to one control
     * client — Commons Net uses it for the control connection and for
     * every PASV data connection. Skipped for a loopback-bypass host
     * ([isLoopbackBypassHost]): a local FTP server is reached direct.
     */
    protected fun applySocketFactory(client: FTPClient, host: String) {
        socketFactory?.let { factory ->
            // Explicit method call, not property syntax: SocketClient
            // has setSocketFactory but no getter, so Kotlin does not
            // synthesise a `socketFactory` property for it.
            if (!isLoopbackBypassHost(host)) client.setSocketFactory(factory)
        }
    }

    /**
     * `SIZE path` → total bytes, or null when the server does not
     * support it / the file is unknown. Never throws: a missing SIZE
     * only loses the `Content-Range` synthesis and the
     * complete-pending-command guard; the engine's EOF size check
     * still validates the download.
     */
    protected fun sizeOf(client: FTPClient, path: String): Long? {
        return try {
            val code = client.sendCommand("SIZE", path)
            if (code != 213) return null
            client.replyString.trim().removePrefix("213").trim().toLongOrNull()
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /** Control-socket read timeout (bounds the final 226 wait). */
        const val CONTROL_SOCKET_TIMEOUT_MS = 30_000
    }
}

/** An error connection: a mapped status with an empty body (the engine's status switch handles it). */
internal class FtpErrorConnection(
    override val status: Int,
) : TransportConnection {
    override fun header(name: String): String? = null
    override val body: InputStream = ByteArrayInputStream(ByteArray(0))
    override fun cancel() = Unit
    override fun close() = Unit
}

/** Counts the bytes read, so [FtpTransferConnection.close] knows whether the transfer completed. */
private class CountingInputStream(
    stream: InputStream,
) : FilterInputStream(stream) {
    var bytesRead: Long = 0
        private set

    override fun read(): Int {
        val b = super.read()
        if (b != -1) bytesRead++
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) bytesRead += n
        return n
    }
}

/**
 * A live FTP transfer connection: one `FTPClient` + its `RETR` data
 * stream. `close()` completes the transfer protocol — but ONLY when
 * the expected byte count actually arrived: `completePendingCommand()`
 * waits for the server's final 226 reply, which a dropped transfer
 * never sends, so calling it after a short read would stall until
 * the control-socket timeout. A short read therefore skips it and
 * just disconnects; the engine's EOF size check is what catches the
 * short transfer. `cancel()` closes the data stream (unblocking a
 * thread stuck in `read`) and disconnects.
 */
private class FtpTransferConnection(
    private val client: FTPClient,
    stream: InputStream,
    override val status: Int,
    private val contentRange: String?,
    /** Expected byte count, or null when unknown (SIZE unsupported). */
    private val expectedLength: Long?,
) : TransportConnection {
    private val counting = CountingInputStream(stream)

    /** Guarded: `close()` may run twice (explicit close + `use` finally). */
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun header(name: String): String? =
        if (name.equals("Content-Range", ignoreCase = true)) contentRange else null

    override val body: InputStream get() = counting

    override fun cancel() {
        if (!closed.compareAndSet(false, true)) return
        try {
            counting.close()
        } catch (_: Exception) {
        }
        disconnectQuietly(client)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            counting.close()
        } catch (_: Exception) {
        }
        try {
            if (expectedLength != null && expectedLength >= 0 &&
                counting.bytesRead == expectedLength
            ) {
                // Full transfer: read the final 226 reply. Best
                // effort — the bytes and the engine's size check are
                // the source of truth, not this reply.
                try {
                    client.completePendingCommand()
                } catch (_: Exception) {
                }
            }
        } finally {
            disconnectQuietly(client)
        }
    }
}
