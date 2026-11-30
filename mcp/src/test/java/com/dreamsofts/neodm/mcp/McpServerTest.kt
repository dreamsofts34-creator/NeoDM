package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import java.io.File
import java.io.FileInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Phase 7.3 (T053, FR-721–FR-729, SC-7.3): the MCP server serves
 * Streamable HTTP on `/mcp` over HTTPS, with the 7 tools, OFF-by-default,
 * auto-off, screen-off stop, mDNS advertisement, and forged
 * Origin/Host rejection.
 *
 * LIVE tests: a real Ktor Netty engine + the real MCP SDK serve on
 * 127.0.0.1 (ephemeral port, `bindAddressOverride` — the production
 * trusted-network rule never binds loopback). They run in the combined
 * Phase 6–7 gate, not in the T061 compile gate.
 */
class McpServerTest {

    private lateinit var tempDir: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("mcp-server-test").toFile()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDir.deleteRecursively()
    }

    private data class Harness(
        val server: McpServer,
        val commands: FakeMcpCommands,
        val audit: RecordingAuditLogger,
        val advertiser: FakeMdnsAdvertiser,
        val keystoreFile: File,
        val pairing: PairingManager,
        val deviceId: String,
        val token: String,
    )

    private suspend fun harness(
        mcpEnabled: Boolean = true,
        autoOffMinutes: Int = 30,
    ): Harness {
        val keystoreFile = tempDir.resolve("mcp-keystore.jks")
        val snapshotProvider = FakeSnapshotProvider(
            NetworkSnapshot(
                wifiTransport = true,
                captivePortal = false,
                addresses = listOf(InetAddress.getByName("192.168.1.5")),
            ),
        )
        val transport = LanTransport(
            keystoreFile = keystoreFile,
            snapshotProvider = snapshotProvider,
            localNetworkAccess = FakeLocalNetworkAccess(),
            port = 0, // Ephemeral: tests must never assume port 3000 is free.
        )
        val commands = FakeMcpCommands(listOf(runningSummary()))
        val audit = RecordingAuditLogger()
        val registry = McpToolRegistry(
            commands = commands,
            permissionGate = FakePermissionGate(allowed = true),
            audit = audit,
            freeDiskBytes = { 123_456_789L },
        )
        val advertiser = FakeMdnsAdvertiser()
        // LAN token fix: the server enforces the pairing token, so the
        // harness pairs one device up front (real PairingManager over
        // the shared in-memory DAO + credential store) and the tests
        // send its device id + token on every call — exactly like a
        // real client. The token is a test-generated random value.
        val pairing = PairingManager(
            devices = FakePairedDeviceDao(),
            credentials = InMemoryCredentialStore(),
        )
        val offer = pairing.startPairing("https://127.0.0.1:3000")
        val paired = requireNotNull(pairing.completePairing(offer.key, "Test", "LAN"))
        val deviceId = paired.deviceId
        val token = String(paired.token)
        paired.clearToken()
        val server = McpServer(
            mcpEnabled = MutableStateFlow(mcpEnabled),
            autoOffMinutes = MutableStateFlow(autoOffMinutes),
            registry = registry,
            pairing = pairing,
            transport = transport,
            snapshotProvider = snapshotProvider,
            mdnsAdvertiser = advertiser,
            scope = scope,
            bindAddressOverride = InetAddress.getByName("127.0.0.1"),
        )
        return Harness(server, commands, audit, advertiser, keystoreFile, pairing, deviceId, token)
    }

    /** An OkHttp client that trusts the server's self-signed cert. */
    private fun httpsClient(keystoreFile: File): OkHttpClient {
        val keyStore = KeyStore.getInstance("JKS")
        FileInputStream(keystoreFile).use {
            keyStore.load(it, LanTransport.KEYSTORE_PASSWORD.toCharArray())
        }
        val trustManagers = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore) }.trustManagers
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustManagers, null)
        return OkHttpClient.Builder()
            .sslSocketFactory(
                sslContext.socketFactory,
                trustManagers[0] as X509TrustManager,
            )
            .hostnameVerifier { _, _ -> true } // Test-only: the cert is pinned by trust, not by name.
            .build()
    }

    private data class RpcResult(val code: Int, val sessionId: String?, val json: JsonObject?)

    private fun rpc(
        client: OkHttpClient,
        url: String,
        sessionId: String?,
        body: String,
        origin: String? = null,
        deviceId: String? = null,
        token: String? = null,
    ): RpcResult {
        val builder = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json, text/event-stream")
            .post(body.toRequestBody("application/json".toMediaType()))
        if (sessionId != null) builder.addHeader("Mcp-Session-Id", sessionId)
        if (origin != null) builder.addHeader("Origin", origin)
        // LAN token (mirrors the relay's mcp.ts): every call carries
        // the device id + Bearer token; omitted here only for the
        // unauthenticated legs, which expect a 401.
        if (deviceId != null) builder.addHeader("X-NeoDM-Device", deviceId)
        if (token != null) builder.addHeader("Authorization", "Bearer $token")
        client.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            // Streamable HTTP may answer JSON directly or as an SSE `data:` line.
            val dataLine = raw.lineSequence()
                .firstOrNull { it.startsWith("data:") }
                ?.removePrefix("data:")?.trim()
            val jsonText = dataLine ?: raw
            // Error bodies (401/403) may be plain text — never fail the
            // helper on an unparsable body; the test asserts the code.
            val json = jsonText.ifBlank { null }
                ?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            return RpcResult(response.code, response.header("Mcp-Session-Id"), json)
        }
    }

    private fun initializeBody(id: Int) =
        """{"jsonrpc":"2.0","id":$id,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"neodm-test","version":"1.0"}}}"""

    private fun startHarness(harness: Harness): McpServerStatus = runBlocking {
        withTimeout(30_000) {
            harness.server.start()
            harness.server.status.first { it.state == McpServerState.RUNNING }
        }
    }

    @Test
    fun `mcp serves Streamable HTTP and the 7 tools return typed results`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        assertTrue(status.url?.startsWith("https://127.0.0.1:") == true)
        assertTrue(status.url?.endsWith("/mcp") == true)
        val url = requireNotNull(status.url)
        val client = httpsClient(harness.keystoreFile)

        val init = rpc(client, url, null, initializeBody(1), deviceId = harness.deviceId, token = harness.token)
        assertEquals(200, init.code)
        assertNotNull(init.sessionId)
        assertEquals("2025-11-25", init.json?.get("result")?.jsonObject?.get("protocolVersion")?.jsonPrimitive?.content)
        assertEquals("NeoDM", init.json?.get("result")?.jsonObject?.get("serverInfo")?.jsonObject?.get("name")?.jsonPrimitive?.content)
        val sessionId = requireNotNull(init.sessionId)

        val notified = rpc(
            client, url, sessionId,
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            deviceId = harness.deviceId, token = harness.token,
        )
        assertEquals(202, notified.code)

        val listed = rpc(
            client, url, sessionId,
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""",
            deviceId = harness.deviceId, token = harness.token,
        )
        assertEquals(200, listed.code)
        val tools = listed.json?.get("result")?.jsonObject?.get("tools")?.jsonArray
            ?.map { it.jsonObject["name"]?.jsonPrimitive?.content }
        assertEquals(
            listOf(
                "list_downloads", "add_download", "pause_downloads", "resume_downloads",
                "remove_downloads", "start_queue", "stop_queue",
            ),
            tools,
        )

        val called = rpc(
            client, url, sessionId,
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_downloads","arguments":{}}}""",
            deviceId = harness.deviceId, token = harness.token,
        )
        assertEquals(200, called.code)
        val text = called.json?.get("result")?.jsonObject?.get("content")?.jsonArray
            ?.first()?.jsonObject?.get("text")?.jsonPrimitive?.content
        val result = Json.parseToJsonElement(requireNotNull(text)).jsonObject
        assertEquals(512L, result["totalSpeedBps"]?.jsonPrimitive?.long)
        assertEquals(123_456_789L, result["freeDiskBytes"]?.jsonPrimitive?.long)
        assertEquals(1, result["downloads"]?.jsonArray?.size)

        harness.server.stop("test done")
    }

    @Test
    fun `server OFF refuses to start and binds nothing`() = runBlocking {
        val harness = harness(mcpEnabled = false)
        harness.server.start()
        val status = harness.server.status.value
        assertEquals(McpServerState.OFF, status.state)
        assertNull(status.url)
        // Nothing was bound: no keystore was even generated.
        assertFalse(harness.keystoreFile.exists())
        assertTrue(harness.advertiser.started.isEmpty())
    }

    @Test
    fun `forged Origin is rejected with 403`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val client = httpsClient(harness.keystoreFile)
        val forged = rpc(
            client, requireNotNull(status.url), null,
            initializeBody(1), origin = "https://evil.example",
            // Valid token: the request must reach the SDK's
            // DNS-rebinding guard (403), not the auth gate (401).
            deviceId = harness.deviceId, token = harness.token,
        )
        assertEquals(403, forged.code)
        harness.server.stop("test done")
    }

    @Test
    fun `forged Host is rejected with 403`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val port = requireNotNull(status.url)
            .removePrefix("https://127.0.0.1:").removeSuffix("/mcp").toInt()
        // Plaintext cannot reach an HTTPS port, so the forgery rides a
        // real TLS socket (trusting the server cert) with a forged
        // Host header inside the tunnel.
        val keyStore = KeyStore.getInstance("JKS")
        FileInputStream(harness.keystoreFile).use {
            keyStore.load(it, LanTransport.KEYSTORE_PASSWORD.toCharArray())
        }
        val trustManagers = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore) }.trustManagers
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustManagers, null)
        val statusLine = sslContext.socketFactory.createSocket("127.0.0.1", port).use { socket ->
            val body = initializeBody(1)
            val request = "POST /mcp HTTP/1.1\r\n" +
                "Host: evil.example\r\n" +
                // Valid token: the request must reach the SDK's Host
                // guard (403), not the auth gate (401).
                "X-NeoDM-Device: ${harness.deviceId}\r\n" +
                "Authorization: Bearer ${harness.token}\r\n" +
                "Content-Type: application/json\r\n" +
                "Accept: application/json, text/event-stream\r\n" +
                "Content-Length: ${body.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n$body"
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            socket.getInputStream().bufferedReader().readLine().orEmpty()
        }
        assertTrue("expected HTTP 403, got: $statusLine", statusLine.startsWith("HTTP/1.1 403"))
        harness.server.stop("test done")
    }

    // ---- LAN token enforcement (owner-delegated 2026-11-29) ----
    //
    // The LAN endpoint enforces the pairing token — the same key as
    // the relay, same headers (`X-NeoDM-Device` +
    // `Authorization: Bearer <token>`), checked per call with
    // `PairingManager.authenticate`. A missing or wrong device/token
    // is a 401 before any SDK handling.

    @Test
    fun `LAN without a token is refused with 401`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val client = httpsClient(harness.keystoreFile)
        val noAuth = rpc(client, requireNotNull(status.url), null, initializeBody(1))
        assertEquals(401, noAuth.code)
        assertNull(noAuth.sessionId)
        harness.server.stop("test done")
    }

    @Test
    fun `LAN with a wrong token is refused with 401`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val client = httpsClient(harness.keystoreFile)
        val wrong = rpc(
            client, requireNotNull(status.url), null, initializeBody(1),
            deviceId = harness.deviceId, token = "wrong-token-value",
        )
        assertEquals(401, wrong.code)
        assertNull(wrong.sessionId)
        harness.server.stop("test done")
    }

    @Test
    fun `LAN with a revoked device is refused with 401`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val client = httpsClient(harness.keystoreFile)
        harness.pairing.disconnect(harness.deviceId)
        val revoked = rpc(
            client, requireNotNull(status.url), null, initializeBody(1),
            deviceId = harness.deviceId, token = harness.token,
        )
        assertEquals(401, revoked.code)
        assertNull(revoked.sessionId)
        harness.server.stop("test done")
    }

    @Test
    fun `authenticated LAN calls are audited under the device id`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val url = requireNotNull(status.url)
        val client = httpsClient(harness.keystoreFile)
        val init = rpc(client, url, null, initializeBody(1), deviceId = harness.deviceId, token = harness.token)
        assertEquals(200, init.code)
        val sessionId = requireNotNull(init.sessionId)
        val called = rpc(
            client, url, sessionId,
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_downloads","arguments":{}}}""",
            deviceId = harness.deviceId, token = harness.token,
        )
        assertEquals(200, called.code)
        // The audit entry names the authenticated device, not the
        // generic "lan" — this leg proves the interceptor's device id
        // reaches the tool handler through the request coroutine.
        val entry = harness.audit.entries.single()
        assertEquals("list_downloads", entry.tool)
        assertEquals(harness.deviceId, entry.callerId)
        assertEquals(AuditOutcome.ALLOWED, entry.outcome)
        harness.server.stop("test done")
    }

    @Test
    fun `auto-off stops the server after mcp_auto_off_minutes`() = runBlocking {
        val harness = harness(autoOffMinutes = 0)
        withTimeout(30_000) {
            harness.server.start()
            val stopped = harness.server.status.first { it.state == McpServerState.STOPPED }
            assertTrue(stopped.reason?.contains("auto-off") == true)
        }
        assertTrue(harness.advertiser.stopped)
    }

    @Test
    fun `screen-off stops the server`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val port = requireNotNull(status.url)
            .removePrefix("https://127.0.0.1:").removeSuffix("/mcp").toInt()
        harness.server.onScreenOff()
        withTimeout(10_000) {
            val stopped = harness.server.status.first { it.state == McpServerState.STOPPED }
            assertTrue(stopped.reason?.contains("screen") == true)
        }
        // The port is closed: the engine stopped listening.
        try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1_000) }
            fail("expected the port to be closed after screen-off")
        } catch (_: java.io.IOException) {
            // Expected: connection refused.
        }
    }

    @Test
    fun `mDNS advertisement is present while running`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        val port = requireNotNull(status.url)
            .removePrefix("https://127.0.0.1:").removeSuffix("/mcp").toInt()
        assertEquals(
            listOf(FakeMdnsAdvertiser.Registration("_neodm-mcp._tcp.", "NeoDM", port)),
            harness.advertiser.started,
        )
        harness.server.stop("test done")
        assertTrue(harness.advertiser.stopped)
    }

    @Test
    fun `TLS is HTTPS only and the guide documents the HTTP opt-in`() = runBlocking {
        val harness = harness()
        val status = startHarness(harness)
        assertTrue(status.url?.startsWith("https://") == true)
        assertTrue(status.fingerprintSha256?.matches(Regex("[0-9a-f]{64}")) == true)
        harness.server.stop("test done")

        val root = generateSequence(java.io.File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root not found above user.dir")
        val guide = java.io.File(root, "mcp/src/main/assets/mcp-clients.md").readText()
        assertTrue(guide.contains("LAN-only HTTP", ignoreCase = true))
        assertTrue(guide.contains("warning", ignoreCase = true))
    }

    @Test
    fun `a free port refuses connections`() {
        // Sanity leg for the OFF test's meaning: nothing listening
        // means connection refused (not a hang).
        val freePort = ServerSocket(0).use { it.localPort }
        try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", freePort), 1_000) }
            fail("expected connection refused on a free port")
        } catch (_: java.io.IOException) {
            // Expected.
        }
    }
}
