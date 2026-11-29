package com.dreamsofts.neodm.engine

import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * Test-only TLS trust for the real harness (T024a, T035/T036).
 *
 * The harness generates a fresh self-signed certificate on every start
 * and writes the PEM to `harness-cert.pem` in its working directory
 * (default `certOut`). The engine's clients use the default trust
 * manager, so a test that drives `https://127.0.0.1:18445` (tls-both)
 * must build clients that trust that PEM — this helper wraps an existing
 * client (preserving its protocols/dispatcher/pool) with an SSL socket
 * factory built from the PEM. The PEM holds only the certificate, never
 * the private key.
 */
object HarnessTls {

    /** Locates the harness PEM: `-Dneodm.harness.certPem` first, then `harness-cert.pem` in the working directory. */
    fun findPem(): File? {
        val prop = System.getProperty("neodm.harness.certPem")?.takeIf { it.isNotBlank() }
        if (prop != null) {
            val file = File(prop)
            if (file.exists()) return file
        }
        val workingDir = File("harness-cert.pem")
        if (workingDir.exists()) return workingDir
        // The test JVM's working directory is the module dir
        // (`/workspace/core-engine`), while the harness writes the PEM
        // to the project root — check one level up too.
        val parentDir = File("../harness-cert.pem")
        if (parentDir.exists()) return parentDir
        return null
    }

    /** Returns [base] with its SSL socket factory replaced by one trusting [pem]. */
    fun trusting(base: OkHttpClient, pem: File): OkHttpClient {
        val cert = FileInputStream(pem).use { input ->
            CertificateFactory.getInstance("X.509").generateCertificate(input)
        }
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("harness", cert)
        }
        val trustManagerFactory = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm(),
        ).apply { init(keyStore) }
        val trustManager = trustManagerFactory.trustManagers
            .filterIsInstance<X509TrustManager>().first()
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
        return base.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .build()
    }
}
