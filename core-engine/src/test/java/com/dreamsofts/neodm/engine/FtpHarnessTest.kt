package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import com.dreamsofts.neodm.data.TransferKind
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.9 FTP/FTPS harness tests (spec 008 T046, T050, T052;
 * contracts §5, FR-901–FR-908). Real-harness-only: the embedded fake
 * has no FTP server, and `:harness` cannot be a test dependency
 * (CI-enforced) — the T017 precedent (`assumeTrue(server is
 * RealHarness)`).
 *
 * The FTP command log is global to the harness process (no reset
 * endpoint), so every test slices it: capture the size before the
 * download, `drop(size)` after. Written now; executed in the combined
 * Phase 2 gate (compile-check only in this chunk).
 */
class FtpHarnessTest {

    private val MiB = 1024L * 1024

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    // ---- setup helpers ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun start(
        credentialStore: InMemoryCredentialStore? = null,
        ftpSslContext: SSLContext? = null,
    ) {
        kit?.close()
        server?.close()
        val s = if (isRealHarness()) HarnessEnv.create() else FakeHarness()
        s.reset()
        server = s
        kit = EngineTestKit(s, credentialStore = credentialStore, ftpSslContext = ftpSslContext)
    }

    private fun k(): EngineTestKit = kit!!

    /** The real harness, or skip the test when running against the fake. */
    private fun real(): RealHarness {
        assumeTrue("FTP needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 180_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * TLS trust for the harness's self-signed test certificate, built
     * from the exported PEM (same pattern as [HarnessTls.trusting],
     * but returning the [SSLContext] the FTPS transport takes).
     */
    private fun trustingSslContext(): SSLContext {
        val pem = HarnessTls.findPem() ?: error("harness-cert.pem not found")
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
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
    }

    private fun enqueue(url: String, requestedConnections: Int? = null, credential: CredentialRef? = null) =
        runBlocking {
            k().engine.enqueue(
                EnqueueRequest(
                    url = url,
                    expectedHash = server!!.expectedHash(1),
                    requestedConnections = requestedConnections,
                    ftpCredentialRef = credential,
                ),
            )
        }

    // ---- US-9.1: FTP downloads in segments and resumes (T046) ----

    @Test
    fun `multi-connection FTP download completes with matching hash`() = runBlocking {
        val harness = real()
        val logBefore = harness.ftpLog().size
        val id = enqueue(harness.ftpUrl("file.bin"), requestedConnections = 4)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        assertTrue(File(k().publishedDir, row.fileName).exists())
        // More than one segment actually transferred (parallelism is
        // real, not a single stream wearing a RANGE plan).
        val segments = k().repository.getSegments(id)
        assertTrue("expected >1 segments, got ${segments.size}", segments.size > 1)
        assertTrue("all segments must be DONE", segments.all { it.state.name == "DONE" })
        // Passive mode only: PASV was used, PORT never attempted.
        val log = harness.ftpLog().drop(logBefore)
        assertTrue("PASV expected in the FTP log", log.any { it.command == "PASV" })
        assertFalse("active mode (PORT) must never be attempted", log.any { it.command == "PORT" })
        // Every RETR served bytes; no byte range was fetched twice.
        // Follow-up fix 2026-11-27: the served-bytes SUM is not
        // asserted equal to the file size. The harness serves
        // REST→EOF and `bytesServed` counts bytes WRITTEN to the data
        // socket; the engine stops reading at its segment end, so
        // in-flight buffered bytes (up to the socket buffers) make
        // the sum routinely exceed the file size even when the client
        // fetched each byte exactly once (the hash + segment-table
        // assertions above are the no-double-fetch proof). What the
        // log CAN prove is the requested ranges: one control
        // connection per transfer, so the last REST before each RETR
        // on that connection is its start offset. Every segment must
        // have been fetched at least once from its own start, and the
        // server must have served at least the file in total.
        val retrs = log.filter { it.command == "RETR" }
        assertTrue("expected RETR commands, got none", retrs.isNotEmpty())
        val retrStarts = log.groupBy { it.connectionId }.values.mapNotNull { entries ->
            var restOffset = 0L
            var start: Long? = null
            for (entry in entries) {
                if (entry.command == "REST") restOffset = entry.argument?.toLongOrNull() ?: 0L
                if (entry.command == "RETR") start = restOffset
            }
            start
        }
        val segmentStarts = segments.map { it.startByte }.toSet()
        assertTrue(
            "every segment must have been fetched from its start (starts=$retrStarts, segments=$segmentStarts)",
            segmentStarts.all { it in retrStarts },
        )
        assertTrue(
            "server must have served at least the file size in total",
            retrs.sumOf { it.bytesServed } >= harness.fileSize(),
        )
    }

    @Test
    fun `drop mid-download resumes from the durable offset`() = runBlocking {
        val harness = real()
        val size = harness.fileSize()
        val logBefore = harness.ftpLog().size
        // Single-stream: the resume re-probes and re-opens with REST
        // from the durable offset (the 2.3 checkpoint rules).
        val id = enqueue(harness.ftpUrl("drop/file.bin"), requestedConnections = 1)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        val log = harness.ftpLog().drop(logBefore)
        val retrs = log.filter { it.command == "RETR" }
        assertTrue("expected at least 2 RETR commands (drop + resume), got ${retrs.size}", retrs.size >= 2)
        // The first RETR was cut short at half the file (the drop).
        assertEquals("first RETR must serve half the file", size / 2, retrs.first().bytesServed)
        // The resume re-opened with REST at a durable offset: past
        // zero (a checkpoint fired before the drop) and no further
        // than the bytes the first RETR served.
        val restOffsets = log.filter { it.command == "REST" }
            .mapNotNull { it.argument?.toLongOrNull() }
        assertTrue("expected a REST resume after the drop, got none", restOffsets.isNotEmpty())
        val resumeOffset = restOffsets.last()
        assertTrue("resume offset $resumeOffset must be > 0", resumeOffset > 0)
        assertTrue("resume offset $resumeOffset must be <= ${size / 2}", resumeOffset <= size / 2)
    }

    @Test
    fun `REST-unsupported server falls back to single-stream`() = runBlocking {
        val harness = real()
        val logBefore = harness.ftpLog().size
        val id = enqueue(harness.ftpUrl("no-rest/file.bin"), requestedConnections = 4)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        // The fallback is visible in the plan: STREAM, one segment —
        // the engine never pretended to resume.
        assertEquals(TransferKind.STREAM, row.transferKind)
        assertEquals(1, k().repository.getSegments(id).size)
        val log = harness.ftpLog().drop(logBefore)
        // The probe tested REST and the server rejected it (502) —
        // the recorded reason the plan fell back on.
        val restAttempts = log.filter { it.command == "REST" }
        assertTrue("expected a REST attempt (the probe's), got none", restAttempts.isNotEmpty())
        assertTrue(
            "every REST attempt must have been rejected (502)",
            restAttempts.all { it.replyCode == 502 },
        )
        // No segment ever attempted a non-zero restart offset.
        assertFalse(
            "no non-zero REST offset may appear for a no-REST server",
            restAttempts.any { (it.argument?.toLongOrNull() ?: 0L) != 0L },
        )
    }

    // ---- US-9.2: FTPS encrypts the transfer (T050) ----

    @Test
    fun `FTPS completes with matching hash over explicit TLS`() = runBlocking {
        val harness = real()
        val logBefore = harness.ftpLog().size
        // Fresh kit trusting the harness certificate (the @Before kit
        // uses the platform default, which does not trust it).
        kit?.close()
        kit = EngineTestKit(server!!, ftpSslContext = trustingSslContext())
        val id = enqueue(harness.ftpsUrl("file.bin"), requestedConnections = 4)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        val log = harness.ftpLog().drop(logBefore)
        // AUTH TLS happens before login, PROT P is on for the data channel.
        val authTls = log.indexOfFirst { it.command == "AUTH" && it.argument == "TLS" }
        val firstUser = log.indexOfFirst { it.command == "USER" }
        assertTrue("AUTH TLS expected", authTls >= 0)
        assertTrue("USER expected after AUTH TLS", firstUser > authTls)
        assertTrue("PROT P expected", log.any { it.command == "PROT" && it.argument == "P" })
        // Everything after AUTH TLS travels over TLS (the password
        // never crosses in cleartext).
        val firstTls = log.indexOfFirst { it.tls }
        assertTrue("TLS flag expected after AUTH TLS", firstTls >= 0)
        // Follow-up fix 2026-11-27: the check is per control
        // connection, not global. Each connection's own AUTH TLS is
        // sent in plaintext by design (it negotiates the upgrade),
        // so a later connection's AUTH TLS legitimately appears after
        // an earlier connection's first TLS command in the global log
        // — the global form of this assertion can never pass with
        // parallel segments. What must hold, per connection, is that
        // every command after that connection's AUTH TLS is over TLS.
        for ((_, entries) in log.groupBy { it.connectionId }) {
            val authIdx = entries.indexOfFirst { it.command == "AUTH" }
            if (authIdx >= 0) {
                assertTrue(
                    "every command after AUTH TLS must be over TLS",
                    entries.drop(authIdx + 1).all { it.tls },
                )
            }
        }
        // Passive mode only, as for FTP.
        assertTrue("PASV expected in the FTPS log", log.any { it.command == "PASV" })
        assertFalse("active mode (PORT) must never be attempted", log.any { it.command == "PORT" })
    }

    @Test
    fun `FTPS untrusted certificate fails with a clear TLS error`() = runBlocking {
        val harness = real()
        // The @Before kit uses the platform default trust (null
        // sslContext): the harness self-signed certificate is not in
        // it, so the handshake must fail — never silently accepted.
        val id = enqueue(harness.ftpsUrl("file.bin"), requestedConnections = 1)
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.FAILED, row.status)
        assertEquals("TLS_ERROR", row.errorReason)
        assertFalse(File(k().publishedDir, row.fileName).exists())
    }

    // ---- US-9.3: FTP credentials are safe and the failure is clear (T052) ----

    @Test
    fun `FTP credentials never appear in Room logs or error strings`() = runBlocking {
        val harness = real()
        val password = "neodm-ftp-test"
        val store = InMemoryCredentialStore().apply {
            put(CredentialRef("ftp-test"), "neodm:$password".toCharArray())
        }
        kit?.close()
        kit = EngineTestKit(server!!, credentialStore = store)
        val logBefore = harness.ftpLog().size
        val id = enqueue(
            harness.ftpUrl("file.bin"),
            requestedConnections = 1,
            credential = CredentialRef("ftp-test"),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        // Room holds the alias only — never the value.
        assertEquals("ftp-test", row.ftpCredentialRef)
        val rowStrings = listOfNotNull(
            row.url, row.fileName, row.partPath, row.errorReason,
            row.publishedUri, row.ftpCredentialRef, row.finalUrl,
        )
        assertFalse(
            "no Room field may contain the credential value",
            rowStrings.any { it.contains(password) },
        )
        // The wire log holds the login but never the password.
        val log = harness.ftpLog().drop(logBefore)
        val passes = log.filter { it.command == "PASS" }
        assertTrue("expected a PASS login", passes.isNotEmpty())
        assertTrue("every PASS argument must be redacted", passes.all { it.argument == "<redacted>" })
        assertFalse(
            "no FTP log entry may contain the credential value",
            log.any { it.argument?.contains(password) == true },
        )
    }

    @Test
    fun `wrong FTP password fails with a clear auth reason and is never retried`() = runBlocking {
        val harness = real()
        val store = InMemoryCredentialStore().apply {
            put(CredentialRef("ftp-test"), "neodm:wrong-password".toCharArray())
        }
        kit?.close()
        kit = EngineTestKit(server!!, credentialStore = store)
        val logBefore = harness.ftpLog().size
        val id = enqueue(
            harness.ftpUrl("file.bin"),
            requestedConnections = 1,
            credential = CredentialRef("ftp-test"),
        )
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.FAILED, row.status)
        assertEquals("FTP_AUTH_FAILED", row.errorReason)
        // Never retried in a loop: exactly one login attempt (the
        // probe's) — the 530 is terminal, not an episode.
        val log = harness.ftpLog().drop(logBefore)
        val passes = log.filter { it.command == "PASS" }
        assertEquals("exactly one PASS attempt expected", 1, passes.size)
        assertEquals("the one PASS must be redacted", "<redacted>", passes.single().argument)
    }
}
