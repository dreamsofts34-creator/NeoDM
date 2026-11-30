package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import java.io.IOException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient

/**
 * FTP/FTPS probe (Phase 2.9, US-9.1). The artifacts define no FTP
 * probe anywhere — an `ftp://` URL would fail the HTTP-only
 * `OkHttpProbeClient` (OkHttp rejects the scheme) and `enqueue` would
 * fail before any transfer — so US-9.1's multi-connection FTP
 * download could not run at all. This client fills that gap with the
 * same contract as [ProbeClient.probe]: `SIZE` for the length, a
 * direct `REST 0` test for range support (never the `FEAT`
 * advertisement — a server may list `REST` and still reject it), and
 * the FTP failure mapping (`530` → `FTP_AUTH_FAILED`, TLS failure →
 * `TLS_ERROR`, anything else transport → `NETWORK_ERROR`).
 *
 * FTP has no validators: `etag` / `lastModified` are always null, so
 * resume safety rests on the `SIZE` check in the engine's re-probe
 * paths (a size change is `FILE_CHANGED`). The probe logs in with the
 * same credential the transfer will use (anonymous when null) — a
 * server whose `SIZE` requires login is probed logged-in.
 */
interface FtpProbeClient {
    suspend fun probe(url: String, credential: CredentialRef?): ProbeResult
}

/** Commons Net implementation of [FtpProbeClient]. Blocking I/O on the calling thread, like [OkHttpProbeClient]. */
class CommonsFtpProbeClient(
    private val credentialStore: CredentialStore? = null,
    private val sslContext: SSLContext? = null,
    private val connectTimeoutMs: Int = 10_000,
    /** Phase 2.10 (FR-1002): the SOCKS factory for a configured SOCKS proxy. */
    private val socketFactory: javax.net.SocketFactory? = null,
) : FtpProbeClient {

    override suspend fun probe(url: String, credential: CredentialRef?): ProbeResult {
        val parsed = try {
            parseFtpUrl(url)
        } catch (e: IOException) {
            return failed(url, "NETWORK_ERROR")
        }
        val isFtps = try {
            java.net.URI(url).scheme?.lowercase() == "ftps"
        } catch (_: Exception) {
            false
        }
        val client: FTPClient = if (isFtps) {
            FTPSClient(false, effectiveSslContext())
        } else {
            FTPClient()
        }
        return try {
            client.connectTimeout = connectTimeoutMs
            // Phase 2.10 (FR-1002): the SOCKS factory, skipped for a
            // loopback-bypass host — same rule as [FtpTransport].
            socketFactory?.let { factory ->
                if (!isLoopbackBypassHost(parsed.host)) client.setSocketFactory(factory)
            }
            client.connect(parsed.host, parsed.port)
            // Follow-up fix 2026-11-27: no explicit execAUTH("TLS")
            // here — Commons Net 3.12.0 FTPSClient.connect() already
            // performs AUTH TLS + the handshake for explicit mode
            // (see FtpsTransport.connectAndLogin); a second AUTH is
            // rejected with 503 and killed every FTPS probe. A failed
            // AUTH/handshake surfaces from connect() as SSLException
            // and is mapped to TLS_ERROR by the catch below.
            val (user, password) = resolveLogin(credentialStore, credential)
            login(client, user, password)
            val total = sizeOf(client, parsed.path)
            // `REST 0` sent explicitly: `setRestartOffset` only records
            // a field and never talks to the server (and skips zero
            // offsets entirely), so it cannot test the capability.
            val rangeSupported = try {
                val code = client.sendCommand("REST", "0")
                FTPReply.isPositiveIntermediate(code) || FTPReply.isPositiveCompletion(code)
            } catch (_: IOException) {
                false
            }
            ProbeResult(
                finalUrl = url,
                redirectTrail = emptyList(),
                totalBytes = total,
                rangeSupported = rangeSupported,
                etag = null,
                etagWeak = null,
                lastModified = null,
                fileName = parsed.path.substringAfterLast('/').takeIf { it.isNotEmpty() } ?: "file.bin",
                mimeType = "application/octet-stream",
                isTrap = false,
                failureReason = null,
            )
        } catch (e: FtpLoginRefusedException) {
            failed(url, if (e.replyCode == 530) "FTP_AUTH_FAILED" else "NETWORK_ERROR")
        } catch (e: FtpCredentialException) {
            failed(url, "FTP_AUTH_FAILED")
        } catch (e: ProxyUnreachableException) {
            // Phase 2.10 (FR-1005): the SOCKS proxy is unreachable —
            // a clear reason, never a silent direct fallback.
            failed(url, "PROXY_UNREACHABLE")
        } catch (e: SSLException) {
            failed(url, "TLS_ERROR")
        } catch (e: IOException) {
            // Phase 2.10 (FR-1005): a connect-time failure with a SOCKS
            // proxy configured is a dead proxy (see FtpTransport.open).
            if (e.asProxyUnreachable(socketFactory != null) is ProxyUnreachableException) {
                failed(url, "PROXY_UNREACHABLE")
            } else {
                failed(url, "NETWORK_ERROR")
            }
        } catch (_: Exception) {
            failed(url, "NETWORK_ERROR")
        } finally {
            disconnectQuietly(client)
        }
    }

    private fun sizeOf(client: FTPClient, path: String): Long? {
        return try {
            val code = client.sendCommand("SIZE", path)
            if (code != 213) return null
            client.replyString.trim().removePrefix("213").trim().toLongOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun failed(url: String, reason: String): ProbeResult = ProbeResult(
        finalUrl = url,
        redirectTrail = emptyList(),
        totalBytes = null,
        rangeSupported = false,
        etag = null,
        etagWeak = null,
        lastModified = null,
        fileName = "file.bin",
        mimeType = null,
        isTrap = false,
        failureReason = reason,
    )

    private fun effectiveSslContext(): SSLContext = sslContext ?: try {
        SSLContext.getDefault()
    } catch (e: java.security.NoSuchAlgorithmException) {
        throw FtpsTlsException("platform TLS unavailable", e)
    }
}
