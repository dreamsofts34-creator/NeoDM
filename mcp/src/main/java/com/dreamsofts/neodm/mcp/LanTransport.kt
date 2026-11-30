package com.dreamsofts.neodm.mcp

import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.certificates.saveToFile
import io.ktor.server.application.Application
import io.ktor.server.netty.Netty
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Phase 7.2 (T059, FR-711–FR-717, contracts §7): the LAN transport.
 *
 * A Ktor Netty HTTPS server binding a private LAN address only, with a
 * self-signed certificate (generated once, persisted in app-private
 * storage) + SHA-256 fingerprint. The transport owns the engine
 * lifecycle and the certificate; the [McpServer] owns the MCP
 * module, the switch policy, and mDNS.
 *
 * Trusted-network rule (design note, owner-delegated): bind iff the
 * active network is Wi-Fi (`TRANSPORT_WIFI`) + the address is an
 * RFC1918 private IPv4 + the network is NOT a captive portal.
 * Known limitation, recorded in the Chunk 6 log: an open cafe Wi-Fi
 * without a portal cannot be distinguished from home Wi-Fi at
 * targetSdk 36 — the portal check is the only signal available.
 */
data class NetworkSnapshot(
    val wifiTransport: Boolean,
    val captivePortal: Boolean,
    val addresses: List<InetAddress>,
)

fun interface NetworkSnapshotProvider {
    fun current(): NetworkSnapshot
}

fun interface LocalNetworkAccess {
    /** False when inbound LAN must fail closed (Android 17 permission). */
    fun isAllowed(): Boolean
}

/** Thrown when inbound LAN is refused (FR-717 fail-closed). */
class LocalNetworkDeniedException(message: String) : IllegalStateException(message)

data class LanEndpoint(
    val host: String,
    val port: Int,
    val fingerprintSha256: String,
)

class LanTransport(
    private val keystoreFile: File,
    private val snapshotProvider: NetworkSnapshotProvider,
    private val localNetworkAccess: LocalNetworkAccess,
    val port: Int = MCP_PORT,
) {

    companion object {
        /** Fixed LAN port (MCP ecosystem default, ≥1024, memorable for pairing). */
        const val MCP_PORT = 3000

        const val KEY_ALIAS = "neodm-mcp"

        /**
         * Keystore / key passwords. They are constants in code, not
         * secrets: the keystore file lives in app-private storage
         * (the sandbox is the boundary), and the certificate's trust
         * anchor is its SHA-256 fingerprint, matched by the user in
         * the pairing UI — not the file password. A random password
         * would need its own storage and add no security here.
         */
        const val KEYSTORE_PASSWORD = "neodm-mcp-keystore"
        const val KEY_PASSWORD = "neodm-mcp-key"

        /**
         * True for RFC1918 private IPv4 (10/8, 172.16/12,
         * 192.168/16). Loopback, public, and IPv6 addresses are never
         * LAN addresses — the server never binds them (FR-711).
         */
        fun isPrivateLanAddress(address: InetAddress): Boolean {
            if (address !is Inet4Address) return false
            val b = address.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return when (b0) {
                10 -> true
                172 -> b1 in 16..31
                192 -> b1 == 168
                else -> false
            }
        }

        /** SHA-256 fingerprint of a certificate, lowercase hex, no separators. */
        fun fingerprintOf(certificate: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256")
            return digest.digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
        }
    }

    private var server: EmbeddedServer<*, *>? = null

    /**
     * The trusted-network rule, pure and unit-testable: Wi-Fi +
     * private IPv4 + not a captive portal. Returns the first private
     * address, or null when the server must not bind.
     */
    fun selectBindAddress(snapshot: NetworkSnapshot): InetAddress? {
        if (!snapshot.wifiTransport || snapshot.captivePortal) return null
        return snapshot.addresses.firstOrNull { isPrivateLanAddress(it) }
    }

    /** The snapshot provider (thin Android glue in [McpModule]). */
    fun currentSnapshot(): NetworkSnapshot = snapshotProvider.current()

    /**
     * Starts the HTTPS engine on [bindAddress] with [module]
     * installed. The certificate is generated once (SANs: localhost +
     * the bind IP at generation time) and persisted — the fingerprint
     * is stable across restarts. If the bind IP later changes, the
     * fingerprint stays the same; hostname verification against the
     * stale IP SAN is a named follow-up (cert regeneration in
     * Settings, Chunk 8) — fingerprint-pinned clients are unaffected.
     */
    suspend fun start(
        bindAddress: InetAddress,
        module: Application.() -> Unit,
    ): LanEndpoint = withContext(Dispatchers.IO) {
        if (!localNetworkAccess.isAllowed()) {
            throw LocalNetworkDeniedException(
                "Local network access is not allowed — inbound LAN is off. " +
                    "The relay transport still works.",
            )
        }
        val keyStore = loadOrGenerateKeyStore(bindAddress)
        val certificate = keyStore.getCertificate(KEY_ALIAS) as X509Certificate
        val fingerprint = fingerprintOf(certificate)
        // Ktor 3.x has no `applicationEngineEnvironment` (Ktor 2.x API —
        // removed in 3.0): the server is built with `embeddedServer`
        // over a plain `ApplicationEnvironment`, and the SSL connector
        // is added in the engine `configure` block. `resolvedConnectors`
        // is a suspend call on the engine in 3.x, hence it runs here
        // inside this suspend function.
        val environment = applicationEnvironment {}
        val started = embeddedServer(
            Netty,
            environment,
            configure = {
                // HTTP/2 OFF (gate fix, spec 011): over h2 the Host
                // header is absent (:authority instead), so the MCP
                // SDK's DNS-rebinding guard rejects every call with
                // 403 "Invalid Host header". MCP clients are HTTP/1.1
                // in practice (the SDK's own client is CIO, h1-only),
                // so the LAN server serves h1.1 only.
                enableHttp2 = false
                sslConnector(
                    keyStore = keyStore,
                    keyAlias = KEY_ALIAS,
                    keyStorePassword = { KEYSTORE_PASSWORD.toCharArray() },
                    privateKeyPassword = { KEY_PASSWORD.toCharArray() },
                ) {
                    host = bindAddress.hostAddress
                    port = this@LanTransport.port
                    keyStorePath = keystoreFile
                }
            },
            module = module,
        )
        started.start(wait = false)
        server = started
        val resolvedPort = started.engine.resolvedConnectors().firstOrNull()?.port ?: port
        LanEndpoint(
            host = bindAddress.hostAddress,
            port = resolvedPort,
            fingerprintSha256 = fingerprint,
        )
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        server?.stop(1_000, 5_000)
        server = null
    }

    private fun loadOrGenerateKeyStore(bindAddress: InetAddress): KeyStore {
        if (keystoreFile.isFile) {
            return KeyStore.getInstance("JKS").apply {
                FileInputStream(keystoreFile).use {
                    load(it, KEYSTORE_PASSWORD.toCharArray())
                }
            }
        }
        keystoreFile.parentFile?.mkdirs()
        val keyStore = buildKeyStore {
            certificate(KEY_ALIAS) {
                password = KEY_PASSWORD
                domains = listOf("localhost")
                ipAddresses = listOf(bindAddress)
            }
        }
        keyStore.saveToFile(keystoreFile, KEYSTORE_PASSWORD)
        return keyStore
    }
}
