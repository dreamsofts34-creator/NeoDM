package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.DownloadStatus.COMPLETED
import com.dreamsofts.neodm.data.DownloadStatus.FAILED
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.10 proxy support (US-10.1–US-10.3, T055/T057/T059):
 * end-to-end proof against the real harness's local proxy front
 * (four listeners — HTTP plain ×2, HTTP auth, SOCKS5 — sharing one
 * log, `GET /__harness/proxy-log`).
 *
 * Real-harness-only: the fake harness has no proxy front, so every
 * leg skips there (`assumeTrue`). The gate runs with a 64 MiB harness
 * file (`NEODM_HARNESS_FILE_SIZE=67108864`); the legs work at any size
 * (they assert on log attribution and hashes, never on absolute
 * counts, except where the count itself is the assertion).
 *
 * Pure-logic rules (bypass scope, selector, fail-fast SOCKS +
 * credential rejection, error mapping) are pinned at unit level in
 * `core-network/.../network/ProxySupportTest`.
 */
class ProxyHarnessTest {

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

    // ---- setup helpers (same shape as FtpHarnessTest) ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun start(credentialStore: InMemoryCredentialStore? = null) {
        kit?.close()
        server?.close()
        val s = if (isRealHarness()) HarnessEnv.create() else FakeHarness()
        s.reset()
        server = s
        kit = EngineTestKit(s, credentialStore = credentialStore)
    }

    private fun k(): EngineTestKit = kit!!

    /** The real harness, or skip the test when running against the fake. */
    private fun real(): RealHarness {
        assumeTrue("proxy tests need the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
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

    // ---- proxy setup helpers ----

    /**
     * Sets the global proxy in the kit's settings. Three separate
     * setter calls: between them the config is transiently incomplete
     * (host without port), which the engine treats as "no proxy" —
     * harmless here because no download is in flight during setup.
     */
    private suspend fun setGlobalProxy(
        host: String,
        port: Int,
        type: String,
        credentialRef: String? = null,
    ) {
        val settings = k().engineSettings
        settings.setProxyHost(host)
        settings.setProxyPort(port)
        settings.setProxyType(type)
        if (credentialRef != null) settings.setProxyCredentialRef(credentialRef)
    }

    private fun enqueue(
        url: String,
        requestedConnections: Int = 1,
        proxyHost: String? = null,
        proxyPort: Int? = null,
        proxyCredentialRef: CredentialRef? = null,
    ): Long = runBlocking {
        k().engine.enqueue(
            EnqueueRequest(
                url = url,
                expectedHash = server!!.expectedHash(1),
                requestedConnections = requestedConnections,
                proxyHost = proxyHost,
                proxyPort = proxyPort,
                proxyCredentialRef = proxyCredentialRef,
            ),
        )
    }

    // ---- T055 (US-10.1): global HTTP proxy, global SOCKS proxy,
    // per-download override, loopback bypass ----

    @Test
    fun `global HTTP proxy carries every request`() = runBlocking {
        val harness = real()
        val logBefore = harness.log().size
        val proxyBefore = harness.proxyLog().size
        setGlobalProxy("127.0.0.1", harness.httpProxyPort(), "http")

        val id = enqueue(harness.url("range-ok"), requestedConnections = 4)
        awaitStatus(id, COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)

        // Every request the file server saw came through the proxy:
        // the probe (1) plus one ranged GET per segment. The counts
        // must match exactly — a request that reached the origin
        // without a proxy-log entry would be a silent direct bypass.
        // (A resplit steal adds one entry to BOTH logs, so the
        // equality holds under stealing too.)
        val fileRequests = harness.log().drop(logBefore)
            .filter { it.path.startsWith("/range-ok/file.bin") }
        val proxied = harness.proxyLog().drop(proxyBefore)
            .filter { it.kind == "http" }
        assertTrue("expected proxied requests, got none", proxied.isNotEmpty())
        assertEquals(
            "every file-server request must appear in the proxy log",
            fileRequests.size,
            proxied.size,
        )
        assertTrue(
            "all proxied requests must target the file server",
            proxied.all { it.target.startsWith("127.0.0.1:${harness.httpPort()}/range-ok/file.bin") },
        )
        assertTrue(
            "all proxied requests must be on the global proxy listener",
            proxied.all { it.listenerPort == harness.httpProxyPort() },
        )
    }

    @Test
    fun `global SOCKS proxy carries the whole file`() = runBlocking {
        val harness = real()
        val proxyBefore = harness.proxyLog().size
        setGlobalProxy("127.0.0.1", harness.socksProxyPort(), "socks")

        val id = enqueue(harness.url("range-ok"), requestedConnections = 4)
        awaitStatus(id, COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)

        // SOCKS entries are logged at CONNECT success with the byte
        // count updated live as the relay pumps; by COMPLETED every
        // byte has flowed through. The probe's 1 byte adds +1 on top
        // of the file, so the sum is at least the file size.
        val socks = harness.proxyLog().drop(proxyBefore)
            .filter { it.kind == "socks" }
        assertTrue("expected SOCKS CONNECTs, got none", socks.isNotEmpty())
        assertTrue(
            "SOCKS CONNECTs must target the file server",
            socks.all { it.target == "127.0.0.1:${harness.httpPort()}" },
        )
        assertTrue(
            "SOCKS relayed bytes must cover the whole file " +
                "(got ${socks.sumOf { it.bytesRelayed }} of ${harness.fileSize()})",
            socks.sumOf { it.bytesRelayed } >= harness.fileSize(),
        )
    }

    @Test
    fun `per-download override wins over the global proxy`() = runBlocking {
        val harness = real()
        val proxyBefore = harness.proxyLog().size
        setGlobalProxy("127.0.0.1", harness.httpProxyPort(), "http")

        // A: no override — the global proxy. B: its own proxy on the
        // second listener. Both download the same scenario; the
        // listenerPort is the only attribution that can tell them
        // apart (the target path is identical).
        val idA = enqueue(harness.url("range-ok"), requestedConnections = 1)
        val idB = enqueue(
            harness.url("range-ok"),
            requestedConnections = 1,
            proxyHost = "127.0.0.1",
            proxyPort = harness.httpProxyPort2(),
        )
        awaitStatus(idA, COMPLETED)
        awaitStatus(idB, COMPLETED)
        assertEquals(harness.expectedHash(1), k().repository.get(idA)!!.actualHash)
        assertEquals(harness.expectedHash(1), k().repository.get(idB)!!.actualHash)

        val sliced = harness.proxyLog().drop(proxyBefore)
        assertTrue(
            "the global download must use the global proxy listener",
            sliced.any { it.listenerPort == harness.httpProxyPort() },
        )
        assertTrue(
            "the override download must use its own proxy listener",
            sliced.any { it.listenerPort == harness.httpProxyPort2() },
        )
    }

    @Test
    fun `loopback hostname bypasses the proxy`() = runBlocking {
        val harness = real()
        val proxyBefore = harness.proxyLog().size
        setGlobalProxy("127.0.0.1", harness.httpProxyPort(), "http")

        // The same file server, addressed by name instead of the IP
        // literal: the bypass must send it direct (FR-1005), so the
        // proxy log stays empty for the whole download.
        val localhostUrl = harness.url("range-ok").replace("127.0.0.1", "localhost")
        val id = enqueue(localhostUrl, requestedConnections = 1)
        awaitStatus(id, COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)
        assertTrue(
            "no request may reach the proxy for a loopback target",
            harness.proxyLog().drop(proxyBefore).isEmpty(),
        )
    }

    // ---- T057 (US-10.2): credentials, 407, unreachable proxy ----

    @Test
    fun `proxy credentials never appear in Room rows or logs`() = runBlocking {
        val store = InMemoryCredentialStore()
        store.put(CredentialRef("proxy-test"), "neodm:neodm-proxy-test".toCharArray())
        start(store)
        val harness = real()
        val logBefore = harness.log().size
        val proxyBefore = harness.proxyLog().size
        setGlobalProxy("127.0.0.1", harness.httpProxyAuthPort(), "http", "proxy-test")

        val id = enqueue(harness.url("range-ok"), requestedConnections = 1)
        awaitStatus(id, COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)

        // Follow-up fix 2026-11-27: the row's proxyCredentialRef holds
        // the PER-DOWNLOAD override only (FR-1003: null = use the
        // global proxy, resolved live from settings by proxyConfigFor
        // — which is why this download authenticated). This download
        // uses the global proxy, so the row holds null here; the
        // opaque-ref-on-row property is proven by the FTP leg
        // (row.ftpCredentialRef). The proof in this test is that the
        // VALUE never appears anywhere below.
        assertNull("global proxy: row holds no per-download ref", row.proxyCredentialRef)
        val rowStrings = listOfNotNull(
            row.url,
            row.fileName,
            row.partPath,
            row.errorReason,
            row.publishedUri,
            row.finalUrl,
            row.proxyHost,
            row.proxyCredentialRef,
        )
        assertFalse(
            "no row field may contain the proxy password",
            rowStrings.any { it.contains("neodm-proxy-test") },
        )
        assertFalse(
            "no row field may contain the full credential pair",
            rowStrings.any { it.contains("neodm:neodm-proxy-test") },
        )
        // The proxy log records no header values at all, so the
        // password cannot leak through it either — and the requests
        // did arrive (the log is non-empty for this download).
        val proxied = harness.proxyLog().drop(proxyBefore)
        assertTrue("expected proxied requests, got none", proxied.isNotEmpty())
        val logText = proxied.joinToString("\n") { it.toString() }
        assertFalse("proxy log must not contain the password", logText.contains("neodm-proxy-test"))
        // The file-server log likewise carries no headers; assert the
        // requests arrived there (through the proxy).
        assertTrue(
            "file-server log must show the proxied requests",
            harness.log().drop(logBefore).any { it.path.startsWith("/range-ok/file.bin") },
        )
    }

    @Test
    fun `wrong proxy credentials fail PROXY_AUTH_FAILED without retry`() = runBlocking {
        val store = InMemoryCredentialStore()
        store.put(CredentialRef("proxy-test"), "proxyuser:wrong-pass".toCharArray())
        start(store)
        val harness = real()
        val proxyBefore = harness.proxyLog().size
        setGlobalProxy("127.0.0.1", harness.httpProxyAuthPort(), "http", "proxy-test")

        val id = enqueue(harness.url("range-ok"), requestedConnections = 1)
        awaitStatus(id, FAILED)
        val row = k().repository.get(id)!!
        assertEquals("PROXY_AUTH_FAILED", row.errorReason)

        // Exactly two proxy attempts: the unauthenticated probe, then
        // the one authed attempt. The authenticator refuses a second
        // 407 challenge (the request already carries
        // Proxy-Authorization), and a 407 is never retried — so the
        // worker never starts and no third attempt exists.
        val attempts = harness.proxyLog().drop(proxyBefore)
        assertEquals("expected exactly two proxy attempts", 2, attempts.size)
        assertTrue("both attempts must be 407s", attempts.all { it.status == 407 })
    }

    @Test
    fun `unreachable proxy fails with a clear reason and never goes direct`() = runBlocking {
        val harness = real()
        val logBefore = harness.log().size
        // 18099 is an unbound port in the harness's range: the
        // connect is refused at once, and nothing listens there.
        setGlobalProxy("127.0.0.1", 18099, "http")

        val id = enqueue(harness.url("range-ok"), requestedConnections = 1)
        awaitStatus(id, FAILED)
        val row = k().repository.get(id)!!
        assertEquals("PROXY_UNREACHABLE", row.errorReason)
        // Nothing ever reached the file server direct.
        assertTrue(
            "no request may reach the origin when the proxy is down",
            harness.log().drop(logBefore).none { it.path.startsWith("/range-ok/file.bin") },
        )
    }

    // ---- T059 (US-10.3): FTP via SOCKS, FTP vs HTTP-only proxy ----

    @Test
    fun `FTP through the SOCKS proxy completes with a matching hash`() = runBlocking {
        val harness = real()
        val proxyBefore = harness.proxyLog().size
        val ftpBefore = harness.ftpLog().size
        setGlobalProxy("127.0.0.1", harness.socksProxyPort(), "socks")

        val id = enqueue(harness.ftpUrl("file.bin"), requestedConnections = 1)
        awaitStatus(id, COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(COMPLETED, row.status)
        assertEquals(harness.expectedHash(1), row.actualHash)

        // The control connection targets the FTP port; the data
        // connection targets a PASV ephemeral port and relays the
        // whole file. The byte sum covers the file (probe + transfer
        // control traffic adds a little on top).
        val socks = harness.proxyLog().drop(proxyBefore)
            .filter { it.kind == "socks" }
        assertTrue("expected SOCKS CONNECTs, got none", socks.isNotEmpty())
        assertTrue(
            "a SOCKS CONNECT must target the FTP control port",
            socks.any { it.target == "127.0.0.1:${harness.ftpPort()}" },
        )
        assertTrue(
            "SOCKS relayed bytes must cover the whole file " +
                "(got ${socks.sumOf { it.bytesRelayed }} of ${harness.fileSize()})",
            socks.sumOf { it.bytesRelayed } >= harness.fileSize(),
        )
        // The FTP log corroborates: the transfer really happened.
        val ftpLog = harness.ftpLog().drop(ftpBefore)
        assertTrue("FTP log must show PASV", ftpLog.any { it.command == "PASV" })
        assertTrue("FTP log must show RETR", ftpLog.any { it.command == "RETR" })
    }

    @Test
    fun `FTP with an HTTP-only proxy fails with a clear reason`() = runBlocking {
        val harness = real()
        val ftpBefore = harness.ftpLog().size
        setGlobalProxy("127.0.0.1", harness.httpProxyPort(), "http")

        val id = enqueue(harness.ftpUrl("file.bin"), requestedConnections = 1)
        awaitStatus(id, FAILED)
        val row = k().repository.get(id)!!
        assertEquals("PROXY_UNSUPPORTED", row.errorReason)
        // Rejected before connecting: nothing reached the FTP server.
        assertTrue(
            "no FTP command may reach the server for an HTTP-only proxy",
            harness.ftpLog().drop(ftpBefore).isEmpty(),
        )
    }
}
