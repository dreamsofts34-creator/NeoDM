package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 7.4 (T076, SC-7.4): the relay client + transport.
 *
 * Runs on the JVM (no network): the WebSocket is a fake factory — the
 * test drives open/message/failure/close by hand. The real OkHttp
 * socket speaks the same frames; its live interop with `wrangler dev`
 * is proven by the T082 smoke check, and the full Muse round-trip by
 * the combined gate's manual run (quickstart §5 on-device rows).
 *
 * Legs: outbound WSS only (one `newWebSocket`, no listen); one DO per
 * device (the URL path carries the device id); Muse command round-trip
 * (pause via the relay); relay-down → clear relay error + disconnected
 * state; WSS drop → reconnect with back-off and no duplicated commands.
 */
class McpRelayTest {

    private class FakeWebSocket(val request: Request) : WebSocket {
        var listener: WebSocketListener? = null
        val sent = mutableListOf<String>()
        var dropSends = false
        var closed = false

        private fun response(): Response =
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .message("Switching Protocols")
                .code(101)
                .build()

        fun open() {
            listener?.onOpen(this, response())
        }

        fun deliver(text: String) {
            listener?.onMessage(this, text)
        }

        fun fail(t: Throwable = RuntimeException("boom")) {
            listener?.onFailure(this, t, null)
        }

        fun closeByServer() {
            listener?.onClosed(this, 1000, "bye")
        }

        override fun request(): Request = request
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            if (dropSends) return false
            sent += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = false
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }

        override fun cancel() {
            closed = true
        }
    }

    private class FakeRelayFactory : RelayWebSocketFactory {
        val sockets = mutableListOf<FakeWebSocket>()
        var failOnCreate = false

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val socket = FakeWebSocket(request)
            socket.listener = listener
            sockets += socket
            if (failOnCreate) socket.fail()
            return socket
        }
    }

    private class FakePairedDeviceDao : PairedDeviceDao {
        private val rows = LinkedHashMap<String, PairedDeviceEntity>()
        private val flow = MutableStateFlow<List<PairedDeviceEntity>>(emptyList())

        override suspend fun get(id: String): PairedDeviceEntity? = rows[id]
        override suspend fun getAll(): List<PairedDeviceEntity> = rows.values.toList()
        override fun observeAll(): Flow<List<PairedDeviceEntity>> = flow
        override suspend fun upsert(entity: PairedDeviceEntity) {
            rows[entity.id] = entity
            flow.value = rows.values.toList()
        }

        override suspend fun delete(id: String) {
            rows.remove(id)
            flow.value = rows.values.toList()
        }

        override suspend fun revokeAll() {
            rows.clear()
            flow.value = emptyList()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val delays = mutableListOf<Long>()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun newClient(
        factory: FakeRelayFactory,
        url: String,
        onMessage: suspend (String) -> Unit = {},
    ) = RelayClient(
        factory = factory,
        relayUrl = url,
        scope = scope,
        onMessage = onMessage,
        delayFn = { delays += it; kotlinx.coroutines.delay(1) },
    )

    private suspend fun awaitSocket(factory: FakeRelayFactory, index: Int = 0) {
        withTimeout(5_000) {
            while (factory.sockets.size <= index) kotlinx.coroutines.delay(10)
        }
    }

    private suspend fun awaitState(
        client: RelayClient,
        want: RelayConnectionState,
    ) {
        withTimeout(5_000) {
            while (client.state.value != want) kotlinx.coroutines.delay(10)
        }
    }

    private fun toolCallFrame(
        id: String,
        deviceId: String,
        token: String,
        tool: String,
    ): String = Json.encodeToString(
        buildJsonObject {
            put("type", "tool_call")
            put("id", id)
            put("deviceId", deviceId)
            put("token", token)
            put("tool", tool)
            put("args", buildJsonObject { put("ids", buildJsonObject {}) })
        },
    )

    @Test
    fun `outbound WSS only - one socket to the device URL`() = runBlocking {
        val factory = FakeRelayFactory()
        val client = newClient(factory, "wss://relay.example.test/device/dev_abc")
        client.start()
        awaitSocket(factory)
        factory.sockets[0].open()
        awaitState(client, RelayConnectionState.CONNECTED)

        assertEquals(1, factory.sockets.size)
        // OkHttp normalizes wss:// to https:// on the Request URL
        // (it upgrades the https request to WSS); the production
        // behaviour is correct, the expectation is the normalized form.
        assertEquals(
            "https://relay.example.test/device/dev_abc",
            factory.sockets[0].request.url.toString(),
        )
        assertTrue(client.send("hello"))
        assertEquals(listOf("hello"), factory.sockets[0].sent)
        client.stop()
    }

    @Test
    fun `one DO per device - different device ids connect to different URLs`() = runBlocking {
        val factory = FakeRelayFactory()
        val a = newClient(factory, "wss://relay.example.test/device/dev_aaa")
        val b = newClient(factory, "wss://relay.example.test/device/dev_bbb")
        a.start()
        awaitSocket(factory, 0)
        b.start()
        awaitSocket(factory, 1)
        assertEquals(2, factory.sockets.size)
        assertEquals(
            "https://relay.example.test/device/dev_aaa",
            factory.sockets[0].request.url.toString(),
        )
        assertEquals(
            "https://relay.example.test/device/dev_bbb",
            factory.sockets[1].request.url.toString(),
        )
        a.stop()
        b.stop()
    }

    @Test
    fun `relay down - clear error, disconnected state, send fails`() = runBlocking {
        delays.clear()
        val factory = FakeRelayFactory().apply { failOnCreate = true }
        val client = newClient(factory, "wss://relay.example.test/device/dev_abc")
        client.start()
        withTimeout(5_000) {
            while (client.lastError.value == null) kotlinx.coroutines.delay(10)
        }
        assertNotNull(client.lastError.value)
        assertTrue(client.lastError.value!!.contains("relay"))
        assertFalse(client.send("hello"))
        assertTrue(delays.isNotEmpty())
        assertEquals(1_000L, delays.first())
        client.stop()
        assertEquals(RelayConnectionState.DISCONNECTED, client.state.value)
    }

    @Test
    fun `drop reconnects with growing back-off`() = runBlocking {
        delays.clear()
        val factory = FakeRelayFactory()
        val client = newClient(factory, "wss://relay.example.test/device/dev_abc")
        client.start()
        awaitSocket(factory)
        factory.sockets[0].open()
        awaitState(client, RelayConnectionState.CONNECTED)

        factory.sockets[0].fail()
        awaitSocket(factory, 1)
        assertEquals(listOf(1_000L), delays)
        factory.sockets[1].open()
        awaitState(client, RelayConnectionState.CONNECTED)

        factory.sockets[1].fail()
        awaitSocket(factory, 2)
        assertEquals(listOf(1_000L, 2_000L), delays)
        client.stop()
    }

    @Test
    fun `drop mid-command - no duplicated command on reconnect`() = runBlocking {
        val factory = FakeRelayFactory()
        val dispatched = mutableListOf<String>()
        val manager = pairingManager()
        val transport = RelayTransport(
            pairing = manager,
            relayBaseUrl = "wss://relay.example.test",
            clientFactory = { url, onMessage ->
                newClient(factory, url, onMessage)
            },
            dispatch = { tool, _, callerId ->
                dispatched += "$tool:$callerId"
                buildJsonObject { put("ok", true) }
            },
            scope = scope,
        )
        // Seed a paired device so the transport connects for it.
        val offer = manager.startPairing("wss://relay.example.test")
        val paired = manager.completePairing(offer.key, "Muse", "RELAY")
        assertNotNull(paired)
        val token = String(paired!!.token)
        paired.clearToken()

        transport.start()
        awaitSocket(factory)
        val socket = factory.sockets[0]
        socket.open()
        awaitState(transport, RelayConnectionState.CONNECTED)

        // Drop sends: the result cannot go out, the command must not
        // be re-dispatched when the socket comes back.
        socket.dropSends = true
        socket.deliver(toolCallFrame("call-1", offer.deviceId, token, "pause_downloads"))
        withTimeout(5_000) {
            while (dispatched.isEmpty()) kotlinx.coroutines.delay(10)
        }
        assertEquals(listOf("pause_downloads:${offer.deviceId}"), dispatched)
        socket.closeByServer()
        awaitSocket(factory, 1)
        factory.sockets[1].open()
        awaitState(transport, RelayConnectionState.CONNECTED)
        kotlinx.coroutines.delay(100)
        assertEquals("exactly one dispatch across the drop", 1, dispatched.size)
        transport.stop()
    }

    @Test
    fun `round-trip - pause via the relay returns the result`() = runBlocking {
        val factory = FakeRelayFactory()
        val dispatched = mutableListOf<Triple<String, JsonObject, String>>()
        val manager = pairingManager()
        val transport = RelayTransport(
            pairing = manager,
            relayBaseUrl = "wss://relay.example.test",
            clientFactory = { url, onMessage ->
                newClient(factory, url, onMessage)
            },
            dispatch = { tool, args, callerId ->
                dispatched += Triple(tool, args, callerId)
                buildJsonObject { put("paused", 1) }
            },
            scope = scope,
        )
        val offer = manager.startPairing("wss://relay.example.test")
        val paired = manager.completePairing(offer.key, "Muse", "RELAY")
        assertNotNull(paired)
        val token = String(paired!!.token)
        paired.clearToken()

        transport.start()
        awaitSocket(factory)
        val socket = factory.sockets[0]
        socket.open()
        awaitState(transport, RelayConnectionState.CONNECTED)
        socket.deliver(toolCallFrame("call-9", offer.deviceId, token, "pause_downloads"))
        withTimeout(5_000) {
            while (socket.sent.isEmpty()) kotlinx.coroutines.delay(10)
        }
        assertEquals(1, dispatched.size)
        assertEquals("pause_downloads", dispatched[0].first)
        assertEquals(offer.deviceId, dispatched[0].third)
        val result = Json.parseToJsonElement(socket.sent[0]).jsonObject
        assertEquals("tool_result", result["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("call-9", result["id"]?.jsonPrimitive?.contentOrNull)
        transport.stop()
    }

    @Test
    fun `wrong token - refused, dispatch never runs`() = runBlocking {
        val factory = FakeRelayFactory()
        val dispatched = mutableListOf<String>()
        val manager = pairingManager()
        val transport = RelayTransport(
            pairing = manager,
            relayBaseUrl = "wss://relay.example.test",
            clientFactory = { url, onMessage ->
                newClient(factory, url, onMessage)
            },
            dispatch = { tool, _, _ ->
                dispatched += tool
                buildJsonObject { put("ok", true) }
            },
            scope = scope,
        )
        val offer = manager.startPairing("wss://relay.example.test")
        manager.completePairing(offer.key, "Muse", "RELAY")
        transport.start()
        awaitSocket(factory)
        val socket = factory.sockets[0]
        socket.open()
        awaitState(transport, RelayConnectionState.CONNECTED)
        socket.deliver(toolCallFrame("call-2", offer.deviceId, "wrong-token", "pause_downloads"))
        withTimeout(5_000) {
            while (socket.sent.isEmpty()) kotlinx.coroutines.delay(10)
        }
        assertTrue(dispatched.isEmpty())
        val error = Json.parseToJsonElement(socket.sent[0]).jsonObject
        assertEquals("tool_error", error["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("not authorized", error["error"]?.jsonPrimitive?.contentOrNull)
        transport.stop()
    }

    @Test
    fun `pair frame - key completes pairing and returns a token`() = runBlocking {
        val factory = FakeRelayFactory()
        val manager = pairingManager()
        val transport = RelayTransport(
            pairing = manager,
            relayBaseUrl = "wss://relay.example.test",
            clientFactory = { url, onMessage ->
                newClient(factory, url, onMessage)
            },
            dispatch = { _, _, _ -> buildJsonObject { put("ok", true) } },
            scope = scope,
        )
        val offer = manager.startPairing("wss://relay.example.test")
        transport.start()
        awaitSocket(factory)
        val socket = factory.sockets[0]
        socket.open()
        awaitState(transport, RelayConnectionState.CONNECTED)
        socket.deliver(
            Json.encodeToString(
                buildJsonObject {
                    put("type", "pair")
                    put("id", "pair-1")
                    put("key", offer.key)
                    put("displayName", "Muse")
                },
            ),
        )
        withTimeout(5_000) {
            while (socket.sent.isEmpty()) kotlinx.coroutines.delay(10)
        }
        val result = Json.parseToJsonElement(socket.sent[0]).jsonObject
        assertEquals("pair_result", result["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals(offer.deviceId, result["deviceId"]?.jsonPrimitive?.contentOrNull)
        val token = result["token"]?.jsonPrimitive?.contentOrNull
        assertNotNull(token)
        assertTrue(manager.authenticate(offer.deviceId, token!!.toCharArray()))
        transport.stop()
    }

    @Test
    fun `ping is answered with pong`() = runBlocking {
        val factory = FakeRelayFactory()
        val manager = pairingManager()
        val transport = RelayTransport(
            pairing = manager,
            relayBaseUrl = "wss://relay.example.test",
            clientFactory = { url, onMessage ->
                newClient(factory, url, onMessage)
            },
            dispatch = { _, _, _ -> buildJsonObject { put("ok", true) } },
            scope = scope,
        )
        val offer = manager.startPairing("wss://relay.example.test")
        manager.completePairing(offer.key, "Muse", "RELAY")
        transport.start()
        awaitSocket(factory)
        val socket = factory.sockets[0]
        socket.open()
        awaitState(transport, RelayConnectionState.CONNECTED)
        socket.deliver("""{"type":"ping"}""")
        withTimeout(5_000) {
            while (socket.sent.isEmpty()) kotlinx.coroutines.delay(10)
        }
        assertEquals(
            "pong",
            Json.parseToJsonElement(socket.sent[0]).jsonObject["type"]
                ?.jsonPrimitive?.contentOrNull,
        )
        transport.stop()
    }


    private fun pairingManager(): PairingManager =
        PairingManager(
            devices = FakePairedDeviceDao(),
            credentials = InMemoryCredentialStore(),
            clockMs = { 1_000_000L },
        )

    private suspend fun awaitState(
        transport: RelayTransport,
        want: RelayConnectionState,
    ) {
        withTimeout(5_000) {
            while (transport.state.value != want) kotlinx.coroutines.delay(10)
        }
    }
}
