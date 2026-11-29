package com.dreamsofts.neodm.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.path
import io.ktor.server.response.respond
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Phase 7.3 (T057, FR-721–FR-729, contracts §8): the MCP server.
 *
 * One server, two transports (D7-1): this LAN server and the
 * Cloudflare relay (Chunk 9) share one tool registry, one permission
 * check, one audit log, and one pairing/token scheme. No separate
 * REST remote API exists.
 *
 * - Single endpoint `/mcp`, Streamable HTTP only (official Kotlin MCP
 *   SDK 0.16.0 + Ktor CIO; the T002 spike proved the SDK serves).
 * - Default OFF: with the `mcp_enabled` switch OFF, `start()` binds
 *   nothing — connections are refused because nothing listens.
 * - Auto-off after `mcp_auto_off_minutes` (default 30) and off on
 *   screen-off ([onScreenOff]).
 * - App-open only in v1.2: no `specialUse` FGS (named follow-up,
 *   needs a Play declaration + demo video).
 * - mDNS advertisement (`_neodm-mcp._tcp.`, best-effort).
 * - DNS-rebinding protection ON with explicit allow-lists (the SDK
 *   validates Host and Origin — a missing Origin, as sent by native
 *   / bridge clients, is allowed; a forged one is rejected 403).
 * - TLS mode (a) ships: HTTPS + self-signed cert + fingerprint
 *   (see [LanTransport]). Mode (b) — opt-in "LAN-only HTTP + token"
 *   — is documented in the guide only; this server never starts
 *   plain HTTP.
 *
 * The server takes the switch and the auto-off minutes as plain
 * flows (not the whole settings object): `:mcp` reads settings only
 * through [McpModule]'s wiring, and the server stays unit-testable
 * without DataStore. LAN calls are authenticated with the paired
 * device's token (see [installLanAuth] — the same key as the relay,
 * checked per call with [PairingManager.authenticate]); the
 * authenticated device id is the caller id in the audit log, falling
 * back to `"lan"` only if the context is ever lost. Relay calls
 * carry the authenticated device id ([RelayTransport] checks the
 * token per call).
 *
 * Screen-off trigger wiring (the `BroadcastReceiver` that calls
 * [onScreenOff]) lives in the app's Settings wiring (Chunk 8) — this
 * class owns the stop itself, proven by the T053 leg.
 */
enum class McpServerState {
    OFF,
    STARTING,
    RUNNING,
    STOPPED,
}

data class McpServerStatus(
    val state: McpServerState,
    val url: String?,
    val fingerprintSha256: String?,
    val reason: String?,
)

class McpServer(
    private val mcpEnabled: Flow<Boolean>,
    private val autoOffMinutes: Flow<Int>,
    private val registry: McpToolRegistry,
    /**
     * Phase 7.4 follow-up (LAN token fix, owner-delegated
     * 2026-11-29): the pairing manager whose token the LAN endpoint
     * enforces (see [installLanAuth]) — the same key as the relay.
     */
    private val pairing: PairingManager,
    private val transport: LanTransport,
    private val snapshotProvider: NetworkSnapshotProvider,
    private val mdnsAdvertiser: MdnsAdvertiser,
    private val scope: CoroutineScope,
    /**
     * Phase 7.4 (T080): the relay transport (second transport, same
     * registry). Null until the relay is configured — the LAN server
     * runs without it.
     */
    private val relayTransport: RelayTransport? = null,
    /**
     * Test-only bind override (the production trusted-network rule
     * never binds loopback). The `:mcp` tests bind 127.0.0.1 on an
     * ephemeral port; the app wiring never passes an override.
     */
    private val bindAddressOverride: InetAddress? = null,
) {

    companion object {
        const val SERVER_VERSION = "0.1.0-alpha"
        const val SERVICE_TYPE = "_neodm-mcp._tcp."
        const val SERVICE_NAME = "NeoDM"

        /** Fallback caller id for LAN calls when the authenticated device id is unavailable (the interceptor normally supplies it — see [installLanAuth]). */
        const val CALLER_ID_LAN = "lan"
    }

    /**
     * Coroutine-context carrier for the device id the LAN interceptor
     * authenticated. The SDK's tool handler runs in the request
     * coroutine, so the element set around `proceed()` is visible
     * there; if the SDK ever dispatches outside it, the handler falls
     * back to [CALLER_ID_LAN] (proven by the McpServerTest audit leg).
     */
    private class LanAuthDevice(val deviceId: String) : CoroutineContext.Element {
        companion object Key : CoroutineContext.Key<LanAuthDevice>

        override val key: CoroutineContext.Key<*> get() = Key
    }

    private val _status = MutableStateFlow(
        McpServerStatus(
            McpServerState.OFF,
            null,
            null,
            "MCP is OFF — enable it in Settings",
        ),
    )
    val status: StateFlow<McpServerStatus> = _status.asStateFlow()

    private var autoOffJob: Job? = null
    private var endpoint: LanEndpoint? = null

    suspend fun start() {
        if (_status.value.state == McpServerState.RUNNING) return
        if (!mcpEnabled.first()) {
            _status.value = McpServerStatus(
                McpServerState.OFF, null, null,
                "MCP is OFF — enable it in Settings",
            )
            return
        }
        _status.value = McpServerStatus(McpServerState.STARTING, null, null, null)
        // Phase 7.4 (T080): the relay is the second transport — it
        // starts alongside LAN (same registry, same permission gate)
        // and lives or dies on its own connection, never on LAN's.
        // It starts before the LAN bind check on purpose: the relay
        // works on mobile data, so no trusted network must not stop
        // it. Its own state lives on RelayTransport.state.
        relayTransport?.start()
        val bindAddress = bindAddressOverride
            ?: transport.selectBindAddress(snapshotProvider.current())
        if (bindAddress == null) {
            _status.value = McpServerStatus(
                McpServerState.STOPPED, null, null,
                "No trusted network — connect to your home Wi-Fi to start the MCP server",
            )
            return
        }
        val started = try {
            transport.start(bindAddress) { installMcp(bindAddress) }
        } catch (e: LocalNetworkDeniedException) {
            _status.value = McpServerStatus(McpServerState.STOPPED, null, null, e.message)
            return
        }
        endpoint = started
        runCatching {
            mdnsAdvertiser.start(SERVICE_TYPE, SERVICE_NAME, started.port)
        }
        _status.value = McpServerStatus(
            McpServerState.RUNNING,
            "https://${started.host}:${started.port}/mcp",
            started.fingerprintSha256,
            null,
        )
        val minutes = autoOffMinutes.first()
        autoOffJob = scope.launch {
            delay(minutes * 60_000L)
            stop("auto-off after $minutes minutes")
        }
    }

    suspend fun stop(reason: String = "stopped") {
        autoOffJob?.cancel()
        autoOffJob = null
        relayTransport?.stop()
        runCatching { mdnsAdvertiser.stop() }
        runCatching { transport.stop() }
        endpoint = null
        if (_status.value.state == McpServerState.RUNNING ||
            _status.value.state == McpServerState.STARTING
        ) {
            _status.value = McpServerStatus(McpServerState.STOPPED, null, null, reason)
        }
    }

    /** Screen-off turns the server off (FR-724). Called by the app's receiver (Chunk 8). */
    fun onScreenOff() {
        scope.launch { stop("screen off — the server stops when the screen turns off") }
    }

    /**
     * LAN token enforcement (owner-delegated 2026-11-29 — the LAN
     * endpoint previously validated no per-device token at all, so any
     * device on the Wi-Fi could call tools in categories the user had
     * enabled). Every request to `/mcp` must carry the paired
     * device's token — the same key as the relay, same headers
     * (`X-NeoDM-Device` + `Authorization: Bearer <token>`, mirroring
     * the relay's `mcp.ts`). [PairingManager.authenticate] reads Room
     * on every call (no revocation caching), exactly like
     * [RelayTransport]. A missing or wrong device/token is a 401
     * before any SDK handling; the message never says whether the
     * device existed. On success the device id rides the coroutine
     * context so the tool handler can audit under the real caller.
     */
    private fun io.ktor.server.application.Application.installLanAuth() {
        intercept(ApplicationCallPipeline.Call) {
            if (call.request.path() != "/mcp") {
                proceed()
                return@intercept
            }
            val deviceId = call.request.headers["X-NeoDM-Device"]
            val token = call.request.headers[HttpHeaders.Authorization]
                ?.takeIf { it.startsWith("Bearer ") }
                ?.removePrefix("Bearer ")
            val authed = if (deviceId != null && token != null) {
                val chars = token.toCharArray()
                try {
                    pairing.authenticate(deviceId, chars)
                } finally {
                    chars.fill('\u0000')
                }
            } else {
                false
            }
            if (!authed) {
                // JSON-RPC error shape, mirroring the relay's -32001
                // for a missing device/token (relay/src/mcp.ts).
                call.respond(
                    HttpStatusCode.Unauthorized,
                    """{"jsonrpc":"2.0","error":{"code":-32001,"message":"missing device id or token"},"id":null}""",
                )
                return@intercept
            }
            withContext(LanAuthDevice(deviceId!!)) {
                proceed()
            }
        }
    }

    private fun io.ktor.server.application.Application.installMcp(bindAddress: InetAddress) {
        installLanAuth()
        mcpStreamableHttp(
            path = "/mcp",
            enableDnsRebindingProtection = true,
            allowedHosts = listOf(bindAddress.hostAddress, "localhost", "127.0.0.1"),
            allowedOrigins = listOf(
                "https://${bindAddress.hostAddress}:${transport.port}",
                "https://localhost:${transport.port}",
                "https://127.0.0.1:${transport.port}",
            ),
        ) {
            Server(
                serverInfo = Implementation("NeoDM", SERVER_VERSION),
                options = ServerOptions(
                    ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = true)),
                ),
            ) {
                // Baseline (7) + extra (7.6 browser) tools, one list:
                // every tool goes through registry.callByName, so the
                // validate → permission → audit pipeline is identical
                // for LAN and relay callers.
                val allTools = registry.registeredTools().map {
                    Triple(it.tool.toolName, it.description, it.schema)
                } + registry.registeredExtraTools().map {
                    Triple(it.toolName, it.description, it.schema)
                }
                for ((toolName, description, schema) in allTools) {
                    addTool(
                        name = toolName,
                        description = description,
                        inputSchema = ToolSchema(
                            properties = schema["properties"]!!.jsonObject,
                            required = schema["required"]!!.jsonArray
                                .map { it.jsonPrimitive.content },
                        ),
                    ) { request ->
                        val args: JsonObject = request.params.arguments ?: buildJsonObject {}
                        // The LAN interceptor authenticated this call
                        // and stashed the device id in the coroutine
                        // context; fall back to "lan" if it is lost.
                        val callerId = coroutineContext[LanAuthDevice]?.deviceId
                            ?: CALLER_ID_LAN
                        try {
                            val result = registry.callByName(toolName, args, callerId)
                            CallToolResult(
                                content = listOf(TextContent(Json.encodeToString(result))),
                            )
                        } catch (e: ToolCallException) {
                            CallToolResult(
                                content = listOf(TextContent("Error: ${e.message}")),
                                isError = true,
                            )
                        }
                    }
                }
            }
        }
    }
}
