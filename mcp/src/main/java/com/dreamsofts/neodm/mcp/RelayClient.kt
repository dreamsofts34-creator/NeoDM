package com.dreamsofts.neodm.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Phase 7.4 (T079, FR-732–FR-735, contracts §9): the relay WebSocket
 * client — the phone's outbound-only leg to the own Cloudflare relay.
 *
 * - Outbound only: the phone opens one WSS to `wss://<relay>/device/
 *   <deviceId>`; it never listens, never opens an inbound port, and
 *   works behind NAT and on mobile data.
 * - One Durable Object per device: the URL path carries the device id,
 *   so the relay routes this socket to exactly that device's DO.
 * - Reconnect with back-off (1s, 2s, 4s, 8s, 16s, 30s cap) while
 *   [start]ed. A dropped socket never resends anything — a command
 *   that was in flight when the socket dropped is lost, not
 *   duplicated: the caller (Muse, via the Worker) times out and
 *   retries with a fresh id if it wants. Replaying a possibly-
 *   executed command (pause/remove) would be worse than a timeout.
 * - This class is a dumb pipe: it knows nothing about tools,
 *   pairing, or tokens. [RelayTransport] owns the frame protocol
 *   (hello/tool_call/pair) and the per-call token check.
 * - The [RelayWebSocketFactory] seam exists so tests can drive the
 *   client without a network: production passes
 *   `OkHttpClient::newWebSocket`; tests pass a fake. No MockWebServer
 *   in the catalog, and none is needed.
 */
enum class RelayConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
}

class RelayException(message: String) : Exception(message)

/** Qualifier for the relay's own OkHttp client (WebSocket timeouts, not downloads). */
@javax.inject.Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RelayOkHttp

/** The seam [RelayClient] opens sockets through (OkHttp in production). */
fun interface RelayWebSocketFactory {
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket
}

class RelayClient(
    private val factory: RelayWebSocketFactory,
    private val relayUrl: String,
    private val scope: CoroutineScope,
    private val onMessage: suspend (String) -> Unit,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(RelayConnectionState.DISCONNECTED)
    val state: StateFlow<RelayConnectionState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    /** The last connect/send failure reason (no content, never a token). */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var loopJob: Job? = null
    private var socket: WebSocket? = null
    private var failures = 0

    /** When the live socket opened (epoch ms); 0 when no socket ever opened. */
    private var openedAtMs = 0L

    /** Starts the connect loop (background). Idempotent. */
    fun start() {
        if (loopJob != null) return
        if (relayUrl.isBlank()) {
            _lastError.value = "relay not configured — no relay URL (FR-738 open)"
            return
        }
        loopJob = scope.launch { connectLoop() }
    }

    /** Stops the loop and closes the socket. Idempotent. */
    fun stop() {
        loopJob?.cancel()
        loopJob = null
        runCatching { socket?.close(1000, "stopped") }
        socket = null
        if (_state.value != RelayConnectionState.DISCONNECTED) {
            _state.value = RelayConnectionState.DISCONNECTED
        }
    }

    /** Sends a text frame; false when no live socket (caller fails, never queues). */
    fun send(text: String): Boolean {
        val live = socket ?: return false
        if (_state.value != RelayConnectionState.CONNECTED) return false
        return runCatching { live.send(text) }.getOrDefault(false)
    }

    private suspend fun connectLoop() {
        while (true) {
            _state.value = if (failures == 0) {
                RelayConnectionState.CONNECTING
            } else {
                RelayConnectionState.RECONNECTING
            }
            val connected = openOnce()
            if (connected) {
                // The loop now waits for the socket to die (awaitClose
                // below) instead of polling; the back-off ladder is
                // reset only by a healthy open (see onSocketEnded).
                awaitClose()
            }
            // Every failed attempt AND every close waits before the next
            // try — otherwise a server that accepts then drops at once
            // would spin the loop with no delay. `failures` climbs
            // across quick drops and resets only after a >= 30s open,
            // so a healthy long-lived socket that drops waits only the
            // 1s minimum.
            failures++
            delayFn(backoffMs(failures))
        }
    }

    /**
     * Opens one socket and suspends until it opens or fails. Returns
     * true only after `onOpen` (a live socket); false on any failure
     * before that. The close/failure after a live open is delivered
     * through [closeSignal].
     */
    private suspend fun openOnce(): Boolean {
        closeSignal.reset()
        val request = Request.Builder().url(relayUrl).build()
        val opened = kotlinx.coroutines.CompletableDeferred<Boolean>()
        socket = factory.newWebSocket(request, RelayListener(opened))
        return try {
            opened.await()
        } catch (e: Exception) {
            _lastError.value = "relay connect failed: ${e.message}"
            false
        }
    }

    private suspend fun awaitClose() {
        closeSignal.await()
        socket = null
        if (_state.value == RelayConnectionState.CONNECTED) {
            _state.value = RelayConnectionState.RECONNECTING
        }
    }

    private val closeSignal = CloseSignal()

    /**
     * Called when a socket ends (close or failure): the back-off ladder
     * resets only after a healthy open (>= [HEALTHY_OPEN_MS]) — quick
     * drops keep climbing (1s, 2s, 4s ...), so a flapping relay backs
     * off instead of resetting to 1s on every drop (FR-735). A
     * connect that never opened (openedAtMs == 0) never resets.
     */
    private fun onSocketEnded() {
        if (openedAtMs != 0L && System.currentTimeMillis() - openedAtMs >= HEALTHY_OPEN_MS) {
            failures = 0
        }
        openedAtMs = 0L
    }

    private inner class RelayListener(
        private val opened: kotlinx.coroutines.CompletableDeferred<Boolean>,
    ) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            openedAtMs = System.currentTimeMillis()
            _lastError.value = null
            _state.value = RelayConnectionState.CONNECTED
            opened.complete(true)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch { runCatching { onMessage(text) } }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            // Binary frames are not part of the protocol — ignore.
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            onSocketEnded()
            opened.complete(false)
            closeSignal.signal()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            _lastError.value = "relay connection failed: ${t.message}"
            onSocketEnded()
            opened.complete(false)
            closeSignal.signal()
        }
    }

    companion object {
        /** An open that lived this long proves the relay is reachable (FR-735). */
        const val HEALTHY_OPEN_MS = 30_000L

        /** 1s, 2s, 4s, 8s, 16s, then 30s cap. */
        fun backoffMs(failures: Int): Long {
            val shift = minOf(failures - 1, 5)
            return minOf(1_000L * (1L shl shift), 30_000L)
        }
    }
}

/** A one-shot signal (a latch that can be re-armed between sockets). */
private class CloseSignal {
    private var deferred = kotlinx.coroutines.CompletableDeferred<Unit>()

    fun reset() {
        if (deferred.isCompleted) deferred = kotlinx.coroutines.CompletableDeferred()
    }

    suspend fun await() {
        deferred.await()
    }

    fun signal() {
        deferred.complete(Unit)
    }
}
