package com.dreamsofts.neodm.runtime

import java.io.Closeable
import java.io.InputStream

/**
 * One open transfer connection (Phase 2.9, FR-901, data-model.md §2.9).
 *
 * Lives in `:core-runtime` — not `:core-engine` — on purpose: the
 * `Transport` interface is specified in `:core-engine` while its FTP
 * implementations are specified in `:core-network`, and `:core-network`
 * cannot depend on `:core-engine` (that would be a dependency cycle:
 * `:core-engine` → `:core-network` → `:core-engine`). The connection
 * type is therefore the shared vocabulary both sides depend on; the
 * `Transport` interface itself stays in `:core-engine` per T047, and
 * the FTP clients in `:core-network` return this type while a thin
 * delegation adapter in `:core-engine` (see `Transport.kt`) presents
 * them as `Transport`. The adapter adds no behaviour and no second
 * abstraction (FR-909) — it only bridges the module boundary.
 *
 * The body is a plain [InputStream]: `:core-runtime` must not gain an
 * Okio dependency for one interface. Callers that need an Okio `Source`
 * wrap it (`InputStream.source()`); closing the connection closes the
 * stream underneath, so the wrapped source is never closed separately.
 */
interface TransportConnection : Closeable {
    /**
     * HTTP-like status of the opened transfer: 200 (whole file) or 206
     * (ranged) on success; FTP replies are mapped by the transport
     * (550 → 404, 530 → 530, transient 4xx → 503, other 5xx → 500) so
     * the engine's existing status taxonomy applies unchanged.
     */
    val status: Int

    /** Response header, case-insensitive name (`Content-Range`, `Retry-After`). Null when absent. */
    fun header(name: String): String?

    /** The transfer body. Closed when this connection is closed. */
    val body: InputStream

    /**
     * Aborts the transfer in flight (stall watchdog, pause, cancel).
     * Unblocks a thread blocked reading [body]. Idempotent.
     */
    fun cancel()
}
