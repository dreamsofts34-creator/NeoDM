package com.dreamsofts.neodm.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Phase 7.4 (T080, FR-733/FR-735, contracts §9): the relay transport —
 * the phone side of the relay. One [RelayClient] (outbound WSS) plus the
 * frame protocol, owned by [McpServer] as its second transport (the LAN
 * transport is the first; both serve the same tool registry — D7-1).
 *
 * Frame protocol (JSON text frames; the relay forwards them opaquely):
 * - Relay → phone `{"type":"tool_call","id","deviceId","token","tool","args"}`
 *   → phone → relay `{"type":"tool_result","id","result"}` or
 *   `{"type":"tool_error","id","error"}`.
 * - Relay → phone `{"type":"pair","id","key","displayName"}`
 *   → phone → relay `{"type":"pair_result","id","deviceId","token"}` or
 *   `{"type":"pair_error","id","error"}` (one generic message — never
 *   whether the key existed, was used, or expired).
 * - Relay → phone `{"type":"ping"}` → phone → relay `{"type":"pong"}`.
 *
 * Auth runs on the phone, never on the relay (contracts §12.7): every
 * `tool_call` is checked with [PairingManager.authenticate] (Room read
 * on every call — no revocation caching, so Disconnect takes effect at
 * once). A failed check answers `tool_error` and never reaches the
 * registry. The relay never overrides the phone's permission check
 * (FR-767) — dispatch goes through the same registry as LAN, so the
 * category gate + audit apply identically.
 *
 * Lifecycle: the transport connects when a device id exists — the
 * pending pairing offer's id, else the first paired device's id — and
 * reconnects on change. The device id only exists once the user
 * starts pairing, so there is nothing to connect to before that.
 * `relayBaseUrl` null/blank (FR-738 undecided) means the relay is
 * disabled: [start] is a no-op and the state stays DISCONNECTED.
 *
 * No token, key, or frame content is ever logged — a frame may carry
 * either. Failures surface as [state]/[lastError] for the UI (FR-735:
 * the phone shows the disconnected state).
 */
class RelayTransport(
    private val pairing: PairingManager,
    private val relayBaseUrl: String?,
    private val clientFactory: (url: String, onMessage: suspend (String) -> Unit) -> RelayClient,
    private val dispatch: suspend (toolName: String, args: JsonObject, callerId: String) -> JsonObject,
    private val scope: CoroutineScope,
) {
    companion object {
        /** FR-738 OPEN: no relay hostname until the owner decides. Null = relay disabled. */
        // NOT const: const vals cannot be nullable (Kotlin TYPE_CANT_BE_USED_FOR_CONST_VAL).
        val RELAY_BASE_URL: String? = null

        /** Local development relay (`wrangler dev`); never the production default. */
        const val LOCAL_DEV_BASE_URL = "ws://127.0.0.1:8787"
    }

    private val _state = MutableStateFlow(RelayConnectionState.DISCONNECTED)
    val state: StateFlow<RelayConnectionState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var watchJob: Job? = null
    private var client: RelayClient? = null
    private var clientDeviceId: String? = null
    private var stateJob: Job? = null
    private var errorJob: Job? = null

    /** Starts watching for a device id and connecting. Idempotent. */
    fun start() {
        if (watchJob != null) return
        if (relayBaseUrl.isNullOrBlank()) {
            _lastError.value = "relay not configured — no relay URL (FR-738 open)"
            return
        }
        watchJob = scope.launch {
            combine(
                pairing.pendingOffer,
                pairing.observeDevices(),
            ) { offer, devices ->
                offer?.deviceId ?: devices.firstOrNull()?.id
            }.collect { deviceId ->
                if (deviceId != clientDeviceId) {
                    restartClient(deviceId)
                }
            }
        }
    }

    /** Stops watching and closes the client. Idempotent. */
    fun stop() {
        watchJob?.cancel()
        watchJob = null
        stopClient()
        _state.value = RelayConnectionState.DISCONNECTED
    }

    private fun stopClient() {
        stateJob?.cancel()
        errorJob?.cancel()
        stateJob = null
        errorJob = null
        client?.stop()
        client = null
        clientDeviceId = null
    }

    private fun restartClient(deviceId: String?) {
        stopClient()
        if (deviceId == null) {
            _state.value = RelayConnectionState.DISCONNECTED
            return
        }
        val next = clientFactory(
            "${relayBaseUrl!!.trimEnd('/')}/device/$deviceId",
            ::handleMessage,
        )
        client = next
        clientDeviceId = deviceId
        // Cancelled on the next restart (stopClient) — a stale client
        // must never overwrite the new client's state.
        stateJob = scope.launch { next.state.collect { _state.value = it } }
        errorJob = scope.launch { next.lastError.collect { _lastError.value = it } }
        next.start()
    }

    private suspend fun handleMessage(text: String) {
        val frame = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (frame["type"]?.jsonPrimitive?.contentOrNull) {
            "tool_call" -> handleToolCall(frame)
            "pair" -> handlePair(frame)
            "ping" -> send(buildJsonObject { put("type", "pong") })
            else -> Unit // Unknown frame — ignore (never log content).
        }
    }

    private suspend fun handleToolCall(frame: JsonObject) {
        val id = frame["id"]?.jsonPrimitive?.contentOrNull ?: return
        val deviceId = frame["deviceId"]?.jsonPrimitive?.contentOrNull ?: return
        val tool = frame["tool"]?.jsonPrimitive?.contentOrNull ?: return
        val token = frame["token"]?.jsonPrimitive?.contentOrNull ?: ""
        val args = runCatching { frame["args"]?.jsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
        val tokenChars = token.toCharArray()
        val authed = try {
            pairing.authenticate(deviceId, tokenChars)
        } finally {
            tokenChars.fill('\u0000')
        }
        if (!authed) {
            send(toolError(id, "not authorized"))
            return
        }
        val result = runCatching { dispatch(tool, args, deviceId) }
        result.fold(
            onSuccess = { value ->
                send(buildJsonObject {
                    put("type", "tool_result")
                    put("id", id)
                    put("result", value)
                })
            },
            onFailure = { e ->
                send(toolError(id, e.message ?: "tool call failed"))
            },
        )
    }

    private suspend fun handlePair(frame: JsonObject) {
        val id = frame["id"]?.jsonPrimitive?.contentOrNull ?: return
        val key = frame["key"]?.jsonPrimitive?.contentOrNull ?: return
        val displayName = frame["displayName"]?.jsonPrimitive?.contentOrNull ?: "Muse"
        val result = runCatching {
            pairing.completePairing(key, displayName, "RELAY")
        }.getOrNull()
        if (result == null) {
            send(buildJsonObject {
                put("type", "pair_error")
                put("id", id)
                put("error", "invalid or expired pairing key")
            })
            return
        }
        val token = String(result.token)
        result.clearToken()
        send(buildJsonObject {
            put("type", "pair_result")
            put("id", id)
            put("deviceId", result.deviceId)
            put("token", token)
        })
    }

    private fun toolError(id: String, message: String): JsonObject =
        buildJsonObject {
            put("type", "tool_error")
            put("id", id)
            put("error", message)
        }

    private fun send(frame: JsonObject) {
        client?.send(Json.encodeToString(frame))
    }
}
