package com.dreamsofts.neodm.runtime

/**
 * A handle to a connection attempt that has started but has not
 * returned a response yet (sim run 5, S01/S02/S03).
 *
 * A [TransportConnection] only exists *after* the transport's open
 * returns, so a worker stalled inside a blocking open (e.g. OkHttp
 * `Call.execute()` waiting for response headers) has nothing to
 * cancel — the engine's pause/cancel/watchdog paths all cancel the
 * connection, which is still null. The transport hands this handle to
 * the caller (via `Transport.openRange` / `openStream`'s
 * `onAttemptStarted`) the moment the attempt is created, so the
 * engine can interrupt a header stall exactly like a body stall.
 * Cancelling is idempotent and safe to call after the attempt has
 * already produced a connection (the connection's own `cancel()`
 * then owns the transfer).
 *
 * Lives in `:core-runtime` beside [TransportConnection]: the
 * `Transport` interface is specified in `:core-engine` while its
 * implementations live in `:core-network`, so the shared vocabulary
 * both sides depend on must stay here (see `TransportConnection`).
 */
fun interface OpenAttemptHandle {
    fun cancel()
}
