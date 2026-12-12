package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.ProbeResult
import java.io.OutputStream
import kotlinx.coroutines.flow.Flow

/**
 * Engine public surface (contracts/download-engine.md, FR-015).
 * The engine never knows UI (constitution V) and never calls the browser
 * or the extractor — expired-link refresh is the injected [LinkRefresher].
 */
interface DownloadEngine {
    /** Probe + insert the row (QUEUED → PROBING → QUEUED-with-probe, or FAILED). */
    suspend fun enqueue(request: EnqueueRequest): Long // download id

    /**
     * Phase 3.1 (FR-3.1-03, contracts §8.1): probes a URL WITHOUT
     * creating a download row — the add sheet shows name/size/resumable
     * before the user commits. Reuses the engine's probe path (proxy +
     * FTP credential included): a [proxyOverride] replaces the global
     * proxy for this probe only; null means "use the global proxy", the
     * same rule a row with no override follows. A failed probe returns
     * its failure reason in [ProbeResult.failureReason]; only a
     * malformed URL is a caller error ([IllegalArgumentException]).
     */
    suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride? = null,
        ftpCredentialRef: CredentialRef? = null,
    ): ProbeResult

    suspend fun pause(id: Long)
    suspend fun resume(id: Long)
    suspend fun cancel(id: Long)

    /**
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): holds a
     * service-worker drain for [id] — the next worker start
     * takes it (the `swDrains` map) and drains the worker's
     * stream instead of fetching the URL over plain HTTP. The
     * caller owns the drain until this call; after it, the
     * engine owns it (a cancel closes a never-started drain).
     * The default is a no-op (test doubles never hold one).
     */
    fun attachSwDrain(id: Long, drain: SwPreparedDrain) {}

    /**
     * Spec 025 G1 (UX-14, force start): starts a download
     * immediately, bypassing the queue cap. A manual [resume] routes
     * a QUEUED row through promotion (the cap); a force start is the
     * user's explicit override — the worker starts now. Terminal /
     * running rows are a no-op, like [resume]. The retry wait is
     * cleared, like a manual resume.
     */
    suspend fun forceStart(id: Long)

    /**
     * Spec 025 G1 (UX-13): deletes orphaned `.part` files in the
     * part dir (no row references them — a killed download's
     * leftovers) and returns how many were removed. Live rows'
     * `.part` files are never touched.
     */
    suspend fun removeLeftoverParts(): Int

    /**
     * Phase 2.5 (FR-507, contracts §1.8): sets one download's speed cap
     * (bytes/sec); null or 0 = unlimited. A value below 1 KiB/s clamps
     * to 1 KiB/s. The stored cap always equals the enforced cap: the row
     * is written and a running download's bucket is swapped live, so the
     * next read uses the new rate.
     */
    suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?)

    /**
     * Phase 2.12 (T091, contracts §8.7): resumes every download paused
     * with `OUT_OF_SPACE` whose free space now covers the remaining
     * bytes + max(64 MiB, 10% of remaining). Called on engine start
     * and from app start; never a background poll. A row that still
     * lacks space stays paused with the same reason.
     */
    suspend fun resumeIfSpaceAvailable()

    /**
     * Phase 2.12 (T096): the Supervisor's restart for the engine
     * module — re-runs startup recovery. Idempotent.
     */
    suspend fun restartModule()

    /**
     * Spec 025 G2 (§11): waits for engine startup to finish
     * (reconcile + smart-download resume + promotion). Every public
     * method awaits this already; this exposes the wait on its own —
     * the boot receiver's smart-resume seam uses it to start the
     * engine without any other engine call.
     */
    suspend fun awaitReady()

    /** Live events for one download (progress, state, errors). */
    fun observe(id: Long): Flow<DownloadEvent>

    /** Summaries for every download, newest first. */
    fun observeAll(): Flow<List<DownloadSummary>>
}

/**
 * A prepared service-worker download's byte source (spec 025 §4/§9,
 * gap fix 2026-12-03 — the SW hand-off drain).
 *
 * The page's worker agreed to serve this URL, and the bytes only
 * exist behind the worker — a plain HTTP fetch would 404 or return
 * the wrong body. The hand-off carries the drain (not just the id)
 * in the [EnqueueRequest], so the engine drains the worker's stream
 * into the `.part` file instead of fetching the URL.
 *
 * The drain is single-use and single-start (the bridge's `Prepared`
 * enforces it): the engine takes ownership at enqueue, drains it
 * once in the worker, and closes it. A drain that is gone or fails
 * falls back to the plain HTTP path — the SW stream is an
 * optimisation, never a dead end. Implementations must never log
 * the bytes and must close the underlying stream in `finally`.
 */
interface SwPreparedDrain {
    /** The prepared stream's id (the hand-off's `preparedId`). */
    val id: String
    /**
     * The expected total length in bytes (the bridge's `ready`
     * length when known, else the prepare length); ≤ 0 = unknown.
     */
    val expectedLength: Long
    /**
     * Drains the stream into [out]; returns the bytes written.
     * Throws on timeout, truncation, invalid chunks, or when
     * [isCancelled] answers true (the engine maps that to a
     * pause/cancel, never a failure). [onProgress] fires with the
     * total bytes written so far (an `Int` — the bridge's progress
     * callback shape; totals past 2 GiB saturate there).
     */
    fun drain(out: OutputStream, isCancelled: () -> Boolean, onProgress: (Int) -> Unit): Long
    /** Releases the stream (the page is told first). Idempotent. */
    fun close()
}

data class EnqueueRequest(
    val url: String,
    /** Null in Phase 1 (no add-dialog yet). */
    val fileNameOverride: String? = null,
    /** 32/40/64-char lowercase hex (MD5/SHA-1/SHA-256), validated. */
    val expectedHash: String? = null,
    /**
     * Phase 3.11 (FR-3.11-05, T079): sequential mode — the planner
     * serves segments in order and never steals. Opt-in per
     * download; the speed cost is stated on the toggle.
     */
    val sequential: Boolean = false,
    /**
     * Phase 3.14 (T095): per-download conflict policy override
     * (RENAME / OVERWRITE / SKIP). Null = the global `conflictPolicy`
     * setting at enqueue time; the row carries the effective value.
     */
    val conflictPolicy: String? = null,
    /**
     * Requested connections per file; null = policy default (8 / LOW 4).
     * The effective count is min(requested, ceiling) per ConnectionPolicy;
     * debug/test trigger only in this phase (contract `engine-2.1-delta.md` §1).
     */
    val requestedConnections: Int? = null,
    /**
     * Spec 025 Batch F (UX-24): per-download speed cap, bytes/sec.
     * Null = unlimited (the global cap still applies). Stored on
     * the row at enqueue (`speedLimitBytesPerSec`) and enforced by
     * the limiter — the multi-link dialog's speed limit.
     */
    val speedLimitBytesPerSec: Long? = null,
    /**
     * Phase 2.9 (FR-906, T052/T053): opaque credential reference for
     * FTP/FTPS auth (resolved at connect time via the credential
     * store). Null = anonymous login. The reference — never the value
     * — is stored on the row (`ftpCredentialRef`).
     */
    val ftpCredentialRef: CredentialRef? = null,
    /**
     * Phase 2.10 (FR-1003): per-download proxy override. Host and
     * port must both be set or both null (enforced at enqueue, like
     * the row write-time rule in `DownloadValidation`); null/null
     * means "use the global proxy". The kind is inherited from the
     * global `proxy_type` setting — there is no per-download kind
     * field (see `ProxySupport.kt`). The credential is a reference,
     * never a value.
     */
    val proxyHost: String? = null,
    val proxyPort: Int? = null,
    val proxyCredentialRef: CredentialRef? = null,
    /**
     * Phase 2.11 (FR-1103): per-download Wi-Fi-only rule. True = this
     * download transfers on Wi-Fi only, whatever the global rule says.
     * Stored on the row at enqueue; evaluated by the network policy on
     * every network change.
     */
    val wifiOnly: Boolean = false,
    /**
     * Phase 2.11 (FR-1104): per-download metered permission. Null =
     * inherit the global `allowMeteredGlobal` rule; non-null overrides
     * it (only where set). Stored on the row at enqueue.
     */
    val allowMetered: Boolean? = null,
    /**
     * Phase 4.2 (FR-411, contracts §2.2): the browser handoff fields.
     * The row's `referrer` / `cookieRef` / `userAgent` / `sourceType`
     * columns already exist — only the request type changes (no
     * migration). `cookieRef` is an opaque reference, never a cookie
     * value; `sourceType` defaults to DIRECT for non-browser callers.
     */
    val referrer: String? = null,
    val cookieRef: CredentialRef? = null,
    val userAgent: String? = null,
    val sourceType: SourceType = SourceType.DIRECT,
    /**
     * Spec 022 (S-4 / A-02): started from an incognito tab. The row's
     * `incognito` column already exists (schema v4, FR-3.13-09) and
     * the history/recents/FTS queries already exclude such rows — this
     * request field is what actually SETS it at enqueue (nothing did
     * before, so every row landed as non-incognito). The live list
     * hides incognito rows once no incognito tab is open; the download
     * itself still runs and recovers.
     */
    val incognito: Boolean = false,
    /**
     * Phase 3.1 (FR-3.1-01/02, FR-3.2-02): the queue this download
     * belongs to (null = Main) and its category (null = resolved from
     * the file extension at publish time). The row columns already
     * exist; only the request type changes (no migration).
     */
    val queueId: Long? = null,
    val categoryId: Long? = null,
    /**
     * Phase 3.1 (FR-3.1-06): an explicit destination folder, when the
     * user picked one in the add sheet. Null = the category's folder
     * (T024). Stored on the row at enqueue.
     */
    val destination: String? = null,
    /**
     * Phase 3.1 (FR-3.1-02): false = "Later" — the row rests PAUSED
     * after the probe (the `QUEUED → PAUSED` hold) and is never
     * auto-promoted until the user starts it. Default true preserves
     * all Phase 2 behaviour.
     */
    val startNow: Boolean = true,
    /**
     * Phase 5.3 (FR-524, G-8, T119): the picker's estimated total
     * size in bytes (variant bandwidth × total duration), when the
     * extractor knows it — used ONLY for the playlist preflight
     * (~3× rule). Null = unknown: the preflight falls back to the
     * 512 MiB floor. Never stored on the row and never shown as a
     * total: a playlist's byte total is unknown until it completes
     * (contracts §10.4 — segments done/total, never a faked total).
     */
    val estimatedTotalBytes: Long? = null,
    /**
     * Phase 5.3 (FR-511, T112/T117): true = this is a live recording
     * (record-until-stop, decided by the quality picker before the
     * download starts). The flag is written to the row at enqueue
     * and never changed mid-download. False = a finite playlist.
     */
    val liveRecording: Boolean = false,
    /**
     * Phase 5.3 (FR-511/512, G-1, T114): the transfer shape. RANGE
     * (default) keeps every existing caller on the byte-range path;
     * PLAYLIST carries a pre-parsed segment list (from the extractor)
     * and skips both the byte-range planner and the HTTP probe — the
     * manifest URL is not the file. The enqueue branch for PLAYLIST
     * lands with T114/T115; this field exists from Chunk 0 so the
     * media-flow test (T098) can build the request honestly.
     */
    val transferKind: TransferKind = TransferKind.RANGE,
    /**
     * Spec 025 G2 (§26, A/V split): the audio leg's URL, when the
     * extractor split the download into video + audio legs (null = no
     * split). Stored on the row at enqueue; the engine downloads the
     * audio leg after the video leg and muxes the pair at publish
     * (MediaMuxer when the codecs are holdable, `conversionNeeded`
     * otherwise — FFmpeg is Batch I).
     */
    val audioUri: String? = null,
    /**
     * Spec 025 Batch G1 (§9): the editor's hidden toggle — the row's
     * `hidden` (a hidden download is not shown in the list). Stored
     * on the row at enqueue.
     */
    val hidden: Boolean = false,
    /**
     * Spec 025 Batch G1 (§9): the system-downloader checkbox — the
     * row's `systemDownload` (eligible direct files only, default
     * OFF). Stored on the row at enqueue.
     */
    val systemDownload: Boolean = false,
    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW drain):
     * the prepared service-worker stream for this URL (null = a
     * normal HTTP download). The hand-off sets it when it consumed
     * a `Prepared` for this URL; the engine drains it into the
     * `.part` file instead of probing/fetching the URL, and takes
     * ownership (drains once, closes it). A drain that fails falls
     * back to the plain HTTP path. NOTE: equality includes the
     * drain reference — two requests with different drains are not
     * equal, and the drain is single-use (never re-enqueue the same
     * request object after the engine took it).
     */
    val swPrepared: SwPreparedDrain? = null,
    /**
     * Spec 025 §9.1 (gap fix 2026-12-03, Gap 2 — session cookies):
     * the WebView session's cookie value for this URL, as a
     * `CharArray` (never a `String` field: a data class's
     * `toString()` would print a String value into logs, and a
     * cookie value must never reach a log, Room, or an IPC extra).
     * The engine moves it into the [CredentialStore] at enqueue
     * under a random `browser-cookie-<uuid>` alias, stores only
     * that alias on the row (`cookieRef`), and wipes this array
     * immediately after — the value never survives the enqueue.
     * Null = no session cookie (an anonymous fetch, as before).
     * When no credential store is wired the value is wiped and
     * dropped, never faked — the download proceeds unauthenticated,
     * exactly as it did before this fix.
     */
    val sessionCookie: CharArray? = null,
    /**
     * Spec 025 §9.1 (gap fix 2026-12-03, Gap 2 — page headers):
     * the page's request headers for this URL (from the tab's
     * request context, Batch B steps 16–17). Stored on the row as
     * `additionalHeadersJson` and sent on the probe and every
     * transfer request — the page saw these headers, so the
     * download must too. The row's canonical Referer / User-Agent
     * / Cookie win over same-name entries here (see
     * [HeaderProfiles.headersFor]). Never carries a `Cookie` value
     * the session cookie already supplies — a `Cookie` entry here
     * is overwritten by the session cookie.
     */
    val additionalHeaders: Map<String, String> = emptyMap(),
    /**
     * Spec 025 §9 (gap fix 2026-12-03, Gap 17): the
     * Content-Disposition the server sent for this download
     * (from the WebView's `DownloadListener`). The engine uses it
     * only as a filename fallback — when there is no
     * [fileNameOverride] and the probe yields no filename, the
     * `filename=` in this header names the file (the probe's own
     * Content-Disposition still wins when it has one). Never
     * logged, never stored on the row.
     */
    val contentDisposition: String? = null,
    /**
     * Phase 5.3 (FR-511/512, G-1, T114): the playlist segment list,
     * used only when [transferKind] is PLAYLIST. The engine writes
     * these rows to `playlist_segments` (the single source of truth)
     * and never re-parses the manifest; segment URLs are fetched
     * through the same transport/proxy/limiter path as a byte range.
     * Null (or empty) with PLAYLIST is rejected at enqueue. These
     * are the VIDEO legs only — the companion audio legs ride in
     * [audioSegments] (B8, CP-AUDIO).
     */
    val segments: List<PlaylistSegmentInput>? = null,
    /**
     * B8 (CP-AUDIO, P0-ENG-3): the companion audio legs for a
     * PLAYLIST download — the video legs in [segments] plus these
     * are the whole download, one row. The engine inserts them at
     * the audio index base (`PlaylistSegmentCodec.AUDIO_INDEX_BASE`),
     * joins them into the `<part>.audio` leg, and muxes the pair
     * with the video leg (`RemuxStep.remuxPair` — the same shape
     * as the direct-download A/V split, §26). Null (or empty) = the
     * variant has no companion audio: the video-only path, unchanged.
     */
    val audioSegments: List<PlaylistSegmentInput>? = null,
)

/**
 * Phase 5.3 (FR-511/512, G-1): one playlist segment as carried across
 * the extractor → engine boundary. This is the ONLY playlist type the
 * engine knows — parser types (`HlsPlaylist`, `DashManifest`) never
 * cross into `:core-engine` (contracts §9–§10, G-2).
 *
 * @param url the segment URL (absolute; the parser resolved it
 *   against the manifest base).
 * @param byteRange the byte range inside the segment file, when the
 *   manifest serves segments as ranges of one file (HLS `EXT-X-BYTERANGE`
 *   / DASH `SegmentURL` with a range); null = the whole URL is the segment.
 * @param keyUri the URL of this segment's AES-128 key (HLS `EXT-X-KEY`
 *   URI), when the segment is encrypted; null = the segment is clear.
 *   The engine fetches the key from this URI at segment-fetch time
 *   (same client, headers, proxy as the segment), holds the 16 bytes
 *   in memory only, and never persists the key or its bytes (G-9).
 *   This is a URL, not a credential-store reference — a `CredentialRef`
 *   alias cannot represent an arbitrary key URL.
 * @param keyIvHex the AES-128 IV for this segment as 32 lowercase hex
 *   characters, when the manifest states one (explicit `IV=` or the
 *   media-sequence-derived IV computed by the parser); null = clear,
 *   or the IV is derived at fetch time from the segment index.
 * @param initSegmentRef the URL of this segment's initialisation
 *   segment (HLS `EXT-X-MAP` / DASH `Initialization`), when the
 *   manifest declares one; null = none. Fetched once per distinct
 *   value and prepended to the segment before remux.
 * @param initSegmentByteRange the byte range of the initialisation
 *   segment inside its file (HLS `EXT-X-MAP` `BYTERANGE="n@o"`), when
 *   the manifest serves the init segment as a range; null = the whole
 *   URL is the init segment.
 * @param durationMs the segment's declared duration, when the manifest
 *   states one; null = unknown (live/unspecified). Used only for
 *   progress display — never for correctness.
 */
data class PlaylistSegmentInput(
    val url: String,
    val byteRange: LongRange? = null,
    val keyUri: String? = null,
    val keyIvHex: String? = null,
    val initSegmentRef: String? = null,
    val initSegmentByteRange: LongRange? = null,
    val durationMs: Long? = null,
)

/**
 * Phase 3.1 (FR-3.1-03): a per-probe proxy override for
 * [DownloadEngine.probe]. Host and port are both required (the same
 * both-or-neither rule as the per-download override in
 * [EnqueueRequest]); the kind is inherited from the global `proxy_type`
 * setting — there is no per-probe kind field. The credential is a
 * reference, never a value.
 */
data class ProxyOverride(
    val host: String,
    val port: Int,
    val credentialRef: CredentialRef? = null,
)

sealed interface DownloadEvent {
    data class StateChanged(val status: DownloadStatus, val reason: String? = null) : DownloadEvent
    /**
     * Phase 2.2 (FR-012): the live segment count and the per-segment
     * ranges (`[startByte, endByteExclusive)` per segment, from the
     * supervisor's Room snapshot at emit time) ride on progress so a
     * re-split is observable in progress reporting itself. Defaults keep
     * the single-stream emitters (which have no segment table) compiling;
     * the parallel supervisor always fills both fields.
     */
    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val bytesPerSecond: Long,
        val segmentCount: Int = 0,
        val segmentRanges: List<Pair<Long, Long>> = emptyList(),
        /**
         * Spec 025 G2 (§26): per-part percents (part index → 0f..1f),
         * 1DM's `DownloadInfo.percents`. The UI's 8-segment bar reads
         * these; empty = unknown (playlist progress, or a stream with
         * no known total). A single stream reports its one part
         * (index 0) — Lane G2 — so the row shows one filling box
         * instead of the aggregate look. Parts with an unknown length
         * are omitted, never fabricated — see [PartPercents].
         */
        val perPartPercents: Map<Int, Float> = emptyMap(),
        /**
         * Build 14 phone verdict, Bug 1 (2026-12-11): resume-by-skip
         * progress — the server ignores Range, so a resume re-reads
         * the durable prefix from byte 0 and discards it. While the
         * skip runs, `downloadedBytes` does not move (nothing new
         * landed) and the row looked dead at 0.0 MB/s while data
         * flowed. The skip phase now reports itself: `skippedBytes`
         * is how much of the prefix has been re-read so far,
         * `skipTotalBytes` is the whole prefix (`offset`, 0 = not
         * skipping). `bytesPerSecond` during a skip is the real
         * network throughput (consumed bytes, skipped + written),
         * never 0 while the socket moves. Both are 0 on a normal
         * progress tick, so non-skip emitters are unaffected.
         */
        val skippedBytes: Long = 0,
        val skipTotalBytes: Long = 0,
    ) : DownloadEvent
    // totalBytes == null → UI shows bytes only, never a fabricated percentage.
    data class Completed(val publishedUri: String, val sha256: String) : DownloadEvent
    /**
     * Phase 6.3 (FR-636): this completed download's whole-file SHA-256
     * already belonged to another download — an exact duplicate.
     * Informational: the download still completes; the newest
     * completion owns the `hash_index` row (the upsert replaces it).
     * The list UI can badge it later; nothing consumes it yet.
     */
    data class DuplicateDetected(val originalDownloadId: Long, val sha256: String) : DownloadEvent
    data class Failed(val reason: String) : DownloadEvent
    /**
     * Phase 2.3 (contract §8): the startup-recovery report, emitted once
     * per engine start from `ready`. Carries no `downloadId` of its own
     * (it is emitted on the shared flow with id -1); consumers must not
     * treat it as a download state change.
     */
    data class RecoveryReport(val report: com.dreamsofts.neodm.engine.RecoveryReport) : DownloadEvent
    /**
     * Phase 2.4 (FR-014, data-model.md §5): a retryable failure scheduled
     * a retry for one segment. `nextRetryAtMs` is the epoch ms of the next
     * permitted attempt.
     */
    data class RetryScheduled(val reason: String, val attempt: Int, val nextRetryAtMs: Long) : DownloadEvent
    /** Phase 2.4 (FR-011/FR-014): a failure episode (5 attempts) was exhausted. */
    data class EpisodeExhausted(val reason: String, val queueRetryCount: Int) : DownloadEvent
    /**
     * Phone-verdict-3 fix (B-2): the pressure gate (thermal ≥ MODERATE
     * or charging-only without a charger) refused a start. `reason` is
     * `THERMAL_LIMIT` or `CHARGING_REQUIRED` (the NetworkWaitReason
     * names, so the list shows the same reason it shows for a
     * network-policy wait). The row stays PAUSED/QUEUED, the id is
     * deferred until the signals allow starts again, and the row's
     * `errorReason` carries the reason so the list says why it waits
     * (Beta Bug 3 pattern) and the UI can toast on it.
     */
    data class PressureDeferred(val reason: String) : DownloadEvent
    /** Phase 2.4 (FR-008/FR-012): the download entered `REFRESHING_LINK`. */
    data class LinkExpired(val referrer: String?, val fileName: String, val totalBytes: Long?, val etag: String?) : DownloadEvent
    /** Phase 2.4 (FR-009): a refreshed link was accepted; 0 means restart from zero. */
    data class LinkRefreshed(val newUrl: String, val resumedFromOffsetBytes: Long) : DownloadEvent
    /**
     * Phase 2.4 (FR-004/FR-005): host-limit evidence for Phase 2.6 to
     * learn from — an event only, never a table. `signal` is
     * `FORBIDDEN_403`, `RATE_LIMITED_429`, or `CONNECTION_RESET`.
     */
    data class HostLimitEvidence(val host: String, val signal: String, val timestampMs: Long) : DownloadEvent
    /**
     * Phase 5.4 (FR-531, T127): the playlist remux started — the UI
     * shows a "remuxing…" state while this is the last event. The
     * row's status stays RUNNING (the worker is running); this event
     * is the remux state, never an invented status (FR-3.3-03).
     */
    data object Remuxing : DownloadEvent
    /**
     * Phase 5.4 (FR-529/FR-530, T126): the playlist remux finished.
     * `remuxed` is true when the `.part` is now the remuxed MP4;
     * false keeps the original container, with [reason] naming why
     * (an unholdable codec, an unsupported container, a remux
     * failure). The download still completes — the reason is the
     * observable record, never a failure.
     */
    data class RemuxFinished(val remuxed: Boolean, val reason: String?) : DownloadEvent
}

data class DownloadSummary(
    val id: Long,
    val fileName: String,
    val status: DownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    /**
     * Phase 3.2 (FR-3.2-03): the live transfer rate in bytes/sec — the
     * last emitted progress rate for a RUNNING row, 0 otherwise. The
     * engine merges it from the live worker handle; there is no
     * per-row stored rate (a stored rate would go stale the moment
     * the worker stops).
     */
    val bytesPerSecond: Long = 0,
    /** Phase 3.2: the row's category (null = General at read time). */
    val categoryId: Long? = null,
    /** Phase 3.2: the row's queue (null = Main). */
    val queueId: Long? = null,
    /**
     * Spec 022 (S-4 / A-02): started from an incognito tab (the row's
     * `incognito` column, schema v4). The UI hides such rows once no
     * incognito tab is open; the download itself is unaffected.
     */
    val incognito: Boolean = false,
    /**
     * Beta Bug 3: the row's failure / wait reason, verbatim from the
     * engine (`errorReason`: ROAMING, WIFI_ONLY, NETWORK_ERROR, ...).
     * Null = no failure and not waiting on a rule. The list shows it
     * instead of guessing a stage — a stuck download must say why.
     */
    val errorReason: String? = null,
    /**
     * Spec 025 G2 (§26): per-part percents (part index → 0f..1f),
     * 1DM's `DownloadInfo.percents` — the UI's 8-segment bar reads
     * these. Live from the worker handle; empty when no worker is
     * running (a non-running row shows its aggregate percent).
     */
    val perPartPercents: Map<Int, Float> = emptyMap(),
    /**
     * Build 14 phone verdict, Bug 1 (2026-12-11): resume-by-skip
     * progress, live from the worker handle like `bytesPerSecond`
     * (0 / 0 when no worker is running or no skip is in progress).
     * `skippedBytes` is how much of the durable prefix the current
     * attempt has re-read so far; `skipTotalBytes` is the whole
     * prefix. The UI shows "Resuming…" with these numbers while a
     * skip runs, instead of a frozen row at 0.0 MB/s.
     */
    val skippedBytes: Long = 0,
    val skipTotalBytes: Long = 0,
    /**
     * Build 14 phone verdict, improvement 1 (2026-12-11): whether the
     * host supports resume (Range) — the probe-time verdict, stored
     * on the row as `acceptRanges` (1DM's `DownloadInfo.resume`:
     * YES/NO). The UI shows "Resume: No" when this is false, like
     * 1DM does. It reports host capability, not the engine's
     * skip-resume: a range-ignoring host still resumes by re-reading
     * the prefix, but the server itself does not support resume.
     * Default true: a summary built without a row never shows the
     * label.
     */
    val resumeSupported: Boolean = true,
    /**
     * Build 14 phone verdict, improvement 2 (2026-12-11): whether
     * this download is genuinely multithreaded — `transferKind ==
     * RANGE`, which is exactly the split case (`SegmentPlanner.plan`
     * never returns a 1-segment table, so RANGE always means >= 2
     * segments). The UI shows the 8-segment bar only for parallel
     * downloads; a single-stream download shows one straight bar
     * with the real aggregate progress, never a faked 8-box look.
     * Default false: unknown means straight, never faked parallel.
     */
    val isParallel: Boolean = false,
    /**
     * Spec 025 G2 (§26): aggregate percent 0f..1f, or null when the
     * total is unknown (a stream — the UI shows an indeterminate
     * state, not 0%).
     */
    val percent: Float? = null,
    /** Spec 025 G2 (§26): a stream download (no length upfront). */
    val isStream: Boolean = false,
    /** Spec 025 G2 (§26): the editor's hidden toggle. */
    val hidden: Boolean = false,
    /** Spec 025 G2 (§26): the published file was deleted outside the app. */
    val fileMissing: Boolean = false,
    /**
     * Spec 025 Batch G1 (UX-14): the row's download URL — the
     * row menu's copy / redownload / refresh actions need it, and
     * the summary is the UI row's data (the entity holds it).
     */
    val url: String = "",
    /**
     * B24: the stored transfer kind. The card chooses its progress
     * shape from this (parts for RANGE, segment ticks for PLAYLIST,
     * one bar for STREAM) instead of guessing from booleans. The
     * default is STREAM: an unknown kind must never fake parts.
     */
    val transferKind: TransferKind = TransferKind.STREAM,
    /**
     * B24: durable per-part fractions (0f..1f, segment-index order)
     * from the segment table. Unlike [perPartPercents] (live worker
     * only), these survive pause/failure, so a held multithreaded
     * row still shows each part exactly where it stopped. Empty
     * when the row has no segment table yet.
     */
    val partProgress: List<Float> = emptyList(),
    /** B24: finished playlist segments (0 for non-playlist rows). */
    val playlistSegmentsDone: Int = 0,
    /** B24: total playlist segments (0 when not a playlist / not parsed yet). */
    val playlistSegmentsTotal: Int = 0,
    /** B24: B23's kept-original marker — the card says "Conversion pending". */
    val conversionNeeded: Boolean = false,
    /** B24: display host from the final/original URL; empty when unparseable. */
    val host: String = "",
    /**
     * B24: 1-based position among QUEUED rows in the same queue
     * (promotion order), null when the row is not queued.
     */
    val queuePosition: Int? = null,
    /** B24: last row update (epoch ms); a done card dates itself from this. */
    val updatedAt: Long = 0L,
)
