package com.dreamsofts.neodm.harness

import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.junit.After
import org.junit.Before
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Test base (T013/T035): starts the harness on ephemeral ports (port 0
 * for each listener — OS-assigned, per T010; the actual ports are read back
 * from `server.urls`) and stops it after each test. Every test gets a
 * fresh harness instance, so per-run state (429/503 first-request
 * counters, mid-download-change generation) never leaks between tests
 * (research.md R8).
 *
 * No mock data — real server, real HTTP.
 */
open class HarnessTestBase {

    protected lateinit var server: HarnessServer
    protected lateinit var httpClient: OkHttpClient
    protected lateinit var certFile: File

    private var tempDir: File? = null

    /** Override to start the harness with non-default parameters. */
    protected open fun buildConfig(certOut: String): HarnessConfig =
        HarnessConfig(
            httpPort = 0, httpsPort = 0, h2Port = 0, tlsBothPort = 0, ftpPort = 0,
            // Proxy ports must be 0 too (chunk 6 added them with fixed
            // defaults): a second server started inside a test would
            // otherwise collide on 18031-18034 with this base server.
            httpProxyPort = 0, httpProxyPort2 = 0, httpProxyAuthPort = 0, socksProxyPort = 0,
            certOut = certOut,
        )

    /** Starts a harness with a custom config (for tests that need one). */
    protected fun startServer(config: HarnessConfig): HarnessServer =
        HarnessServer.start(config)

    @Before
    fun setUpBase() {
        tempDir = Files.createTempDirectory("neodm-harness-test").toFile()
        certFile = File(tempDir, "harness-cert.pem")
        server = startServer(buildConfig(certFile.absolutePath))
        httpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .build()
    }

    @After
    fun tearDownBase() {
        if (::server.isInitialized) server.stop()
        if (::httpClient.isInitialized) httpClient.dispatcher.executorService.shutdown()
        tempDir?.deleteRecursively()
    }

    protected fun httpUrl(path: String): String = server.urls.httpBase + path

    protected fun httpsUrl(path: String): String = server.urls.httpsBase + path

    protected fun h2Url(path: String): String = server.urls.h2Base + path

    /**
     * TLS client trusting ONLY the harness's exported test certificate
     * (test-only trust — never in app code). [protocols] selects the ALPN
     * offer: `[HTTP_2, HTTP_1_1]` for the HTTP/2 client (OkHttp rejects
     * a bare `[HTTP_2]` list — HTTP_1_1 or H2_PRIOR_KNOWLEDGE must be
     * present; the h2-only server still negotiates h2 since it offers
     * only h2), `[HTTP_1_1]` for the HTTP/1.1-only client (T035).
     */
    protected fun tlsClient(
        protocols: List<Protocol> = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1),
        followRedirects: Boolean = false,
    ): OkHttpClient {
        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = FileInputStream(certFile).use { input ->
            certFactory.generateCertificate(input) as X509Certificate
        }
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType())
        trustStore.load(null, null)
        trustStore.setCertificateEntry("harness", cert)
        val trustManagerFactory =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagerFactory.init(trustStore)
        val trustManager = trustManagerFactory.trustManagers
            .filterIsInstance<X509TrustManager>().first()
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(trustManager), null)
        return OkHttpClient.Builder()
            .protocols(protocols)
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .followRedirects(followRedirects)
            .build()
    }

    protected fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    /** The expected hash of the clean 10 MiB file, without downloading. */
    protected fun expectedHash(): String =
        DeterministicBytes.sha256(server.config.fileSize, 1)

    /**
     * Waits until the in-process log holds at least [count] entries. The
     * server appends a log entry in a `finally` after the response is
     * written, which can land a moment after the client finished reading —
     * so tests that assert on the log poll instead of assuming it.
     */
    protected fun awaitLogEntries(count: Int, timeoutMs: Long = 5000): List<LogEntry> {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val snapshot = server.logSnapshot()
            if (snapshot.size >= count) return snapshot
            if (System.nanoTime() > deadline) return snapshot
            Thread.sleep(25)
        }
    }
}
