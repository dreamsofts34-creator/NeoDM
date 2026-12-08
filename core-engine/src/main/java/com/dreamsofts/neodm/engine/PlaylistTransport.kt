package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection

/**
 * The playlist segment source (Phase 5.3, FR-511, contracts §10.1,
 * T114): playlist segments are fetched through the engine's
 * [Transport] interface — the same HTTP/FTP transports, proxy
 * factory, and header rules as a byte range — never a second
 * downloader. The [PlaylistDownloader] calls this seam; it never
 * opens a connection itself.
 *
 * `openSegment` opens exactly one connection for one segment and
 * returns it; the caller owns the connection (closes it via `use`).
 * A failure to establish the connection throws [java.io.IOException]
 * (the engine's retry taxonomy applies). A server that rejects
 * `REST` throws `RestUnsupportedException` — playlist segments are
 * whole resources or explicit byteranges, so a REST rejection is a
 * retryable transport failure, never a fallback (there is no
 * single-stream fallback for a segment: the segment is re-fetched
 * whole, which is the same request).
 *
 * `fetchKey` fetches one AES-128 key (16 bytes) from its URI with
 * the row's headers (same client, headers, and proxy as the segment
 * itself). Returns null when the fetch fails — the segment attempt
 * treats a failed key fetch as retryable; a key of the wrong length
 * is a terminal `DECRYPT_FAILED` (retrying cannot fix a bad key).
 * The key bytes are held in memory only and never persisted (G-9).
 */
interface PlaylistSegmentSource {

    /**
     * Opens one ranged connection for a segment: [range] is the
     * segment's byterange (`null` = the whole URL is the segment).
     * [headers] carries the row + site-rule headers (Referer,
     * User-Agent, Cookie, Authorization). FTP ignores headers (no
     * header concept) and resolves auth from the row's credential
     * reference. [onAttemptStarted] is the run-5 pre-open handle
     * (see [PlaylistHost.registerOpenAttempt]): the transport calls
     * it before its blocking open, so a pause can cancel a segment
     * stalled waiting for response headers.
     */
    suspend fun openSegment(
        row: DownloadEntity,
        url: String,
        range: LongRange?,
        headers: Map<String, String>,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)? = null,
    ): TransportConnection

    /**
     * Fetches one AES-128 key (16 bytes) from [keyUri], or null on failure.
     * [onAttemptStarted] is the run-5 pre-open handle (see [openSegment]):
     * the transport calls it before its blocking open, so a pause can
     * cancel a key fetch stalled waiting for response headers.
     */
    suspend fun fetchKey(
        keyUri: String,
        row: DownloadEntity,
        onAttemptStarted: ((OpenAttemptHandle) -> Unit)? = null,
    ): ByteArray?

    /**
     * Spec 025 Batch F (UX-28): the stored IV for a key URI (the
     * HLS AES key list), for a segment whose manifest states no IV.
     * Default null (no stored IV) — the engine overrides it; the
     * decryptor falls back to the manifest IV first.
     */
    suspend fun fetchKeyIv(keyUri: String, row: DownloadEntity): ByteArray? = null
}
