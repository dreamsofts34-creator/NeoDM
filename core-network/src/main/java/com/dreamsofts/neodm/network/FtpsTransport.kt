package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import java.io.IOException
import java.security.NoSuchAlgorithmException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPSClient

/**
 * FTPS setup failure (Phase 2.9, FR-904, contracts §5.4): `AUTH TLS`
 * rejected, `PBSZ`/`PROT P` rejected, or the platform trust store
 * unavailable. An [SSLException] subtype on purpose: the engine's
 * taxonomy classifies TLS failures as never-retry with reason
 * `TLS_ERROR`, and a server that cannot do TLS will never start doing
 * it on retry. A handshake failure (untrusted certificate) already
 * arrives as an [SSLException] from the TLS stack and propagates
 * unchanged — never silently accepted.
 */
class FtpsTlsException(message: String, cause: Throwable? = null) : SSLException(message, cause)

/**
 * FTPS behind the `Transport` contract (Phase 2.9, FR-904, contracts
 * §5.4): Apache Commons Net 3.12.0 `FTPSClient(false)` — explicit TLS
 * only. `AUTH TLS` before login, `PBSZ 0` + `PROT P` on the data
 * channel, platform trust store ([SSLContext.getDefault]) unless a
 * test supplies one. Implicit FTPS (port 990) is never attempted: the
 * client is always constructed with `isImplicit = false`, and an
 * `ftps://` URL without a port defaults to 21 (see [parseFtpUrl]).
 *
 * The transfer path (`REST`+`RETR`, passive only, status mapping,
 * credential handling) is inherited from [FtpTransport] unchanged —
 * only the connection setup differs.
 */
class FtpsTransport(
    credentialStore: CredentialStore? = null,
    private val sslContext: SSLContext? = null,
    connectTimeoutMs: Int = 10_000,
    /** Phase 2.10 (FR-1002): the SOCKS factory, passed to [FtpTransport]. */
    socketFactory: javax.net.SocketFactory? = null,
) : FtpTransport(credentialStore, connectTimeoutMs, socketFactory) {

    override val schemes: Set<String> = setOf("ftps")

    override fun newClient(): FTPClient = FTPSClient(false, effectiveSslContext())

    /**
     * Explicit-TLS setup: plain connect → `AUTH TLS` → login →
     * `PBSZ 0` → `PROT P` → `TYPE I`. A rejected `AUTH TLS` / `PBSZ` /
     * `PROT P` is a [FtpsTlsException] (never-retry, `TLS_ERROR`); a
     * refused login is a [FtpLoginRefusedException] like plain FTP
     * (mapped to the 530 error connection by [FtpTransport.open]).
     */
    override suspend fun connectAndLogin(
        client: FTPClient,
        parsed: FtpUrl,
        credential: CredentialRef?,
    ) {
        val ftps = client as FTPSClient
        client.connectTimeout = connectTimeoutMs
        // Follow-up fix 2026-11-27: do NOT call execAUTH("TLS") here.
        // Commons Net 3.12.0 FTPSClient.connect() already performs
        // AUTH TLS + the TLS handshake for explicit mode
        // (_connectAction_ calls the no-arg execAUTH() — which throws
        // SSLException unless the reply is 234/334 — then
        // sslNegotiation()). An explicit execAUTH here sends AUTH a
        // second time over the encrypted connection and the server
        // rejects it (503 "Already using TLS"), so every FTPS
        // transfer died after connect (proven by the harness log:
        // AUTH TLS 234, then AUTH TLS 503, then nothing). A failed
        // AUTH/handshake surfaces from connect() as SSLException (an
        // IOException is wrapped, as before).
        try {
            client.connect(parsed.host, parsed.port)
        } catch (e: SSLException) {
            throw e
        } catch (e: IOException) {
            throw FtpsTlsException("FTPS AUTH TLS failed: ${e.message}", e)
        }
        try {
            client.soTimeout = CONTROL_SOCKET_TIMEOUT_MS
        } catch (_: Exception) {
        }
        val (user, password) = resolveLogin(credentialStore, credential)
        login(client, user, password)
        try {
            ftps.execPBSZ(0)
            ftps.execPROT("P")
        } catch (e: FtpsTlsException) {
            throw e
        } catch (e: IOException) {
            throw FtpsTlsException("FTPS data-channel protection failed: ${e.message}", e)
        }
        client.setFileType(FTP.BINARY_FILE_TYPE)
    }

    /**
     * Platform trust store unless a test supplies one (the harness
     * self-signed certificate is NOT in the platform store, so an
     * untrusted FTPS server fails the handshake — exactly the
     * FR-904 proof).
     */
    private fun effectiveSslContext(): SSLContext = sslContext ?: try {
        SSLContext.getDefault()
    } catch (e: NoSuchAlgorithmException) {
        throw FtpsTlsException("platform TLS unavailable", e)
    }
}
