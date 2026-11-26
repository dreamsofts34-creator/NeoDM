package com.dreamsofts.neodm.harness

import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.extensions.HashAlgorithm
import java.io.File
import java.io.FileInputStream
import java.net.InetAddress
import java.security.KeyStore
import java.util.Base64
import javax.net.ssl.KeyManagerFactory

/**
 * TLS test certificate (research.md Decision 5, FR-013/FR-017): generated
 * per run with Ktor's `buildKeyStore` — RSA 2048, 30-day validity, SANs
 * `localhost`, `127.0.0.1`, the machine's LAN IPv4 address(es), and the
 * hostname. The certificate is exported as PEM (`harness-cert.pem`) for
 * the documented phone-install step.
 *
 * The keystore password is a fixed, documented test-only value: the
 * keystore is generated fresh on every run, never committed, and never
 * trusted by production app code. A developer-supplied `--keystore` must
 * use the same alias and passwords (see `harness/README.md`).
 */
object Certs {

    const val KEY_ALIAS = "neodm-harness"

    /** Test-only keystore/key password (see the class doc — never a secret). */
    const val STORE_PASSWORD = "harness-changeit"
    const val KEY_PASSWORD = "harness-changeit"

    /** Generates a fresh per-run keystore with LAN-capable SANs. */
    fun generateKeyStore(): KeyStore {
        // Renamed locals on purpose: inside the `certificate { }` block,
        // unqualified `domains` / `ipAddresses` would resolve to the
        // receiver's properties, but locals of the same name shadow them
        // (and the receiver's `ipAddresses` is List<InetAddress>, not
        // List<String> — verified against ktor-network-tls-certificates
        // 3.6.0: CertificateBuilder.domains is List<String>,
        // ipAddresses is List<InetAddress>).
        val domainNames = listOf("localhost", LanAddress.hostname()).distinct()
        val ipStrings =
            (listOf("127.0.0.1") + LanAddress.lanIpv4Addresses()).distinct()
        return buildKeyStore {
            certificate(KEY_ALIAS) {
                password = KEY_PASSWORD
                domains = domainNames
                ipAddresses = ipStrings.map { InetAddress.getByName(it) }
                daysValid = 30
                keySizeInBits = 2048
                hash = HashAlgorithm.SHA256
            }
        }
    }

    /** Loads a developer-supplied keystore (same alias/passwords). */
    fun loadKeyStore(path: String): KeyStore {
        // Try the JVM default type first, then JKS and PKCS12: a keystore
        // made with keytool may be either, and the default varies by JDK.
        val types = listOf(
            KeyStore.getDefaultType(), "JKS", "PKCS12",
        ).distinct()
        var lastError: Exception? = null
        for (type in types) {
            try {
                val keyStore = KeyStore.getInstance(type)
                FileInputStream(File(path)).use { input ->
                    keyStore.load(input, STORE_PASSWORD.toCharArray())
                }
                require(keyStore.containsAlias(KEY_ALIAS)) {
                    "--keystore '$path' has no key entry '$KEY_ALIAS' " +
                        "(a reused keystore must use alias '$KEY_ALIAS' and password '$STORE_PASSWORD')"
                }
                return keyStore
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException(
            "--keystore '$path' could not be loaded (tried ${types.joinToString()}): " +
                "${lastError?.message}",
            lastError,
        )
    }

    /** Exports the certificate (only the certificate — never the key) as PEM. */
    fun exportPem(keyStore: KeyStore, outFile: File) {
        val certificate = keyStore.getCertificate(KEY_ALIAS)
            ?: error("keystore has no certificate '$KEY_ALIAS'")
        val encoded = Base64.getMimeEncoder(64, "\n".toByteArray())
            .encodeToString(certificate.encoded)
        outFile.parentFile?.mkdirs()
        outFile.writeText(
            "-----BEGIN CERTIFICATE-----\n$encoded\n-----END CERTIFICATE-----\n",
        )
    }

    fun keyManagerFactory(keyStore: KeyStore): KeyManagerFactory {
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore, KEY_PASSWORD.toCharArray())
        return factory
    }
}
