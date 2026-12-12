package com.dreamsofts.neodm.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row per file to fetch (data-model.md `downloads`, FR-011).
 * The stored record is the single source of truth for download state
 * (FR-014) — there is no sidecar state file.
 *
 * `downloadedBytes` is committed only after fsync (FR-035); live progress
 * lives in memory only. `errorReason` holds a machine-readable code only
 * (e.g. `NOT_FOUND`); the user-facing string is formatted from the code
 * at display time.
 */
@Entity(
    tableName = "downloads",
    indices = [Index("status"), Index("createdAt")],
)
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** Original URL as given (before redirects). */
    val url: String,
    /** URL after the probe's redirect trail; null until probed. */
    val finalUrl: String? = null,
    /** Null in Phase 1 (no browser yet). */
    val referrer: String? = null,
    /** Null in Phase 1 (no secrets yet). */
    val cookieRef: String? = null,
    /** Null in Phase 1 (default OkHttp UA). */
    val userAgent: String? = null,
    /** Sanitized file name; the final name is written back after publish. */
    val fileName: String,
    /** From probe `Content-Type`. */
    val mimeType: String? = null,
    /** Null = unknown / chunked (FR-002). 64-bit, no 32-bit truncation (FR-009). */
    val totalBytes: Long? = null,
    /** Strong ETag only (no `W/` prefix). Null = none. */
    val etag: String? = null,
    /**
     * Weak ETag as received. An identity validator for resume
     * decisions (RFC 9110 §8.8.3 weak comparison), never sent as
     * `If-Range`. Engine-power fix 2026-12-05: the old
     * "diagnostics-only, never a resume validator" rule treated a
     * weak-ETag-only host as validator-less and restarted every
     * resume from zero.
     */
    val etagWeak: String? = null,
    /** Raw `Last-Modified` header value (HTTP-date string). */
    val lastModified: String? = null,
    val transferKind: TransferKind = TransferKind.RANGE,
    val transport: Transport = Transport.HTTP,
    /**
     * Per-download speed cap, bytes/sec (Phase 2.5, FR-506). NULL = no
     * per-download cap. Values < 1024 clamp to 1024; 0 is stored as NULL
     * (unlimited) — enforced at the write site. Added in schema v3.
     */
    val speedLimitBytesPerSec: Long? = null,
    /** Per-download proxy override host (Phase 2.10, FR-1003). NULL = use the global proxy. Added in schema v3. */
    val proxyHost: String? = null,
    /** Per-download proxy override port. NULL = use the global proxy. Set together with [proxyHost]: both NULL or both set (enforced at write time). Added in schema v3. */
    val proxyPort: Int? = null,
    /** Opaque credential reference for the per-download proxy (Phase 2.10, FR-1004). Never a credential value. Added in schema v3. */
    val proxyCredentialRef: String? = null,
    /** Opaque credential reference for FTP/FTPS auth (Phase 2.9, FR-906). Never a credential value. Added in schema v3. */
    val ftpCredentialRef: String? = null,
    /**
     * Per-download Wi-Fi-only flag (Phase 2.11, FR-1103). Evaluation is row
     * OR global: either flag set means Wi-Fi only. Added in schema v3.
     */
    @ColumnInfo(defaultValue = "0")
    val wifiOnly: Boolean = false,
    /**
     * Per-download metered permission (Phase 2.11, FR-1104). NULL = inherit
     * the global rule; 0 = wait on metered networks; 1 = allow metered
     * networks. Nullable on purpose: a NOT NULL DEFAULT 1 column would make
     * the flag always "set" and the global rule unreachable. Added in
     * schema v3.
     */
    val allowMetered: Boolean? = null,
    /**
     * Live-playlist recording flag (Phase 5.3, FR-511, data-model §1.4).
     * 1 = this playlist download is a record-until-stop recording of a
     * live playlist (no `ENDLIST`); 0 = bounded playlist. Decided before
     * the download starts (picker), never changed mid-download. Added
     * in schema v4.
     */
    @ColumnInfo(defaultValue = "0")
    val liveRecording: Boolean = false,
    /**
     * Spec 025 G2 (§26, identity group): stable external identity.
     * `uuid` is generated at enqueue (see `getUUID()` semantics — a
     * null uuid means "generate on first access"); `identifier` is
     * the stable external id (falls back to the uuid); `key` is the
     * dedupe key; `version` is the record version. `nameOrig` is the
     * filename before sanitization; `nameTitle` the display title
     * (falls back to [fileName] at read time). `rawUri` is the URI
     * before normalization; `secureUri` the URI after auth/secure
     * resolution. `scriptId` / `scriptDownloadId` are the userscript
     * refs (Batch K2). `linkType` / `specialType` / `type` classify
     * the link; `flags` is the bit-flag field; `expandDetails` is
     * the persisted UI expand state. Added in schema v6.
     */
    val uuid: String? = null,
    val identifier: String? = null,
    val key: String? = null,
    @ColumnInfo(defaultValue = "1")
    val version: Int = 1,
    val nameOrig: String? = null,
    val nameTitle: String? = null,
    val rawUri: String? = null,
    val secureUri: String? = null,
    @ColumnInfo(defaultValue = "0")
    val dirIsFolder: Boolean = false,
    val jsonPath: String? = null,
    val scriptId: String? = null,
    val scriptDownloadId: String? = null,
    val linkType: String? = null,
    val specialType: String? = null,
    val type: String? = null,
    @ColumnInfo(defaultValue = "0")
    val flags: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val expandDetails: Boolean = false,
    /**
     * Spec 025 G2 (§26, network group): `refererOriginal` is the
     * referer before any rewrite (`referrer` is the effective one);
     * `useReferer` gates sending the referer header at all.
     * `additionalHeadersJson` / `additionalFieldsJson` /
     * `additionalFileDetailsJson` are JSON maps (LinkedHashMap
     * order preserved). `contentEncoding` is the probe's
     * Content-Encoding. `authUser` is the HTTP-auth username;
     * `authCredentialRef` is the opaque credential reference for
     * the password — never a credential value. `forceDownload`
     * forces the download path over the view path. Added in v6.
     * (`cookies` maps to [cookieRef] — NeoDM never stores a raw
     * cookie value in Room.)
     */
    val refererOriginal: String? = null,
    @ColumnInfo(defaultValue = "1")
    val useReferer: Boolean = true,
    val additionalHeadersJson: String? = null,
    val additionalFieldsJson: String? = null,
    val additionalFileDetailsJson: String? = null,
    val contentEncoding: String? = null,
    val authUser: String? = null,
    val authCredentialRef: String? = null,
    @ColumnInfo(defaultValue = "0")
    val forceDownload: Boolean = false,
    /**
     * Spec 025 G2 (§26 + §9.3): the system-downloader path.
     * `systemDownload` = this row is handed to Android's
     * DownloadManager; `systemDownloadId` is its download id
     * (completed via `SystemDownloadCompleteReceiver`). Added in v6.
     */
    @ColumnInfo(defaultValue = "0")
    val systemDownload: Boolean = false,
    val systemDownloadId: Long? = null,
    /**
     * Spec 025 G2 (§26, progress/state group). `lastCompletedBytes`
     * is the last committed byte count; `tempLengthBytes` the
     * `.part` length at the last checkpoint; `downloadedInSessionBytes`
     * the bytes in the current session (reset on engine start);
     * `activeTimeMs` / `lastActiveTimeMs` the transfer wall-clock;
     * `completedAtMs` the completion epoch; `runtimeSeconds` the
     * transfer runtime; `extraMessage` the free-form extra line;
     * `forceStopped` the user force-stop flag; `retryRequested` the
     * 1DM `retry` flag; `fromScheduler` / `scheduled` the scheduler
     * provenance; `moveFile` / `moved` the post-completion move;
     * `oldPartsType` / `useUuidForPartsName` / `splitFileType` the
     * part-file layout; `conversionNeeded` the "needs a mux/remux"
     * flag (set when the A/V split has no FFmpeg yet). Added in v6.
     */
    @ColumnInfo(defaultValue = "0")
    val lastCompletedBytes: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val tempLengthBytes: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val downloadedInSessionBytes: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val activeTimeMs: Long = 0,
    val lastActiveTimeMs: Long? = null,
    val completedAtMs: Long? = null,
    @ColumnInfo(defaultValue = "0.0")
    val runtimeSeconds: Double = 0.0,
    val extraMessage: String? = null,
    @ColumnInfo(defaultValue = "0")
    val forceStopped: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val retryRequested: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val fromScheduler: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val scheduled: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val moveFile: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val moved: Boolean = false,
    val oldPartsType: String? = null,
    @ColumnInfo(defaultValue = "0")
    val useUuidForPartsName: Boolean = false,
    val splitFileType: String? = null,
    @ColumnInfo(defaultValue = "0")
    val conversionNeeded: Boolean = false,
    /**
     * Spec 025 G2 (§26 + §11, retry model): `maxRetries` is the cap
     * for one failure episode (NeoDM's episode is 5 attempts —
     * Phase 2.4 FR-014 — so the default is 5); `retriedInSession`
     * is true once this session already retried the row (reset on
     * engine start). `retries` maps to the existing [retryCount].
     * Added in schema v6.
     */
    @ColumnInfo(defaultValue = "5")
    val maxRetries: Int = 5,
    @ColumnInfo(defaultValue = "0")
    val retriedInSession: Boolean = false,
    /**
     * Spec 025 G2 (§26, segmented group): `threadCount` is the
     * planned connection count; `threadCountUser` the user's
     * requested count (null = policy default); `threadnum` the
     * currently active thread count; `totalPartsCount` /
     * `totalPartsFinished` the part accounting; `acceptRanges`
     * whether the server supports ranges (known after the probe);
     * `advanceDownloadMethod` the advanced-method selector. Added
     * in schema v6. (`connectOk` / `connecting` are transient
     * engine state, not columns.)
     */
    @ColumnInfo(defaultValue = "0")
    val threadCount: Int = 0,
    val threadCountUser: Int? = null,
    @ColumnInfo(defaultValue = "0")
    val threadnum: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val totalPartsCount: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val totalPartsFinished: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val acceptRanges: Boolean = false,
    val advanceDownloadMethod: String? = null,
    /**
     * Spec 025 G2 (§26, A/V split group — download-only until
     * FFmpeg lands, see plan.md open question 3): `audioUri` is the
     * audio leg URL (null = no A/V split); the `avAudio*` /
     * `avVideo*` fields are the legs' independent finished/length
     * counters and range support; `hasNoAudio` marks a video-only
     * stream; the `ffmpegConcatRequired*` flags mark legs that need
     * muxing on completion. Added in schema v6.
     */
    val audioUri: String? = null,
    @ColumnInfo(defaultValue = "0")
    val avAudioAcceptRanges: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val avAudioFinished: Long = 0,
    val avAudioLength: Long? = null,
    /**
     * B13 (CP-ENG-4, P2-ENG-8): the audio leg's OWN resume
     * validators — the row's video-leg `etag` / `etagWeak` /
     * `lastModified` / `contentHash` must never validate the audio
     * leg (a host that swaps the audio content at the same length
     * between runs splices silently on length + ranges alone).
     * Mirrors the video leg's validator set field for field
     * (strong ETag without `W/`; weak ETag as received; raw
     * `Last-Modified`; whole-file hash, 200-only by the probe's
     * rule). Added in schema v8. Nullable = the leg has never been
     * probed, or the host sends no validators — the compare arms
     * treat a missing side exactly like the video leg's.
     */
    val avAudioEtag: String? = null,
    val avAudioEtagWeak: String? = null,
    val avAudioLastModified: String? = null,
    val avAudioContentHash: String? = null,
    @ColumnInfo(defaultValue = "0")
    val avVideoAcceptRanges: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val avVideoFinished: Long = 0,
    val avVideoLength: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val hasNoAudio: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val ffmpegConcatRequired: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val ffmpegConcatRequiredForAudio: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val ffmpegConcatRequiredForVideo: Boolean = false,
    /**
     * Spec 025 G2 (§26): `useDBResume` — resume from the persisted
     * `Resume` record (`resume_records`), not from re-probing only.
     * Default ON (1DM semantics). Added in schema v6.
     */
    @ColumnInfo(defaultValue = "1")
    val useDBResume: Boolean = true,
    /**
     * Spec 025 G2 (§26): `hidden` — the editor's hidden toggle;
     * hidden rows are excluded from the list unless "show hidden"
     * is on. `fileMissing` — the published file was deleted outside
     * the app: the row shows "file missing" with a re-download
     * action, not a generic error. `isStream` — a stream download
     * with no length upfront: the UI shows an indeterminate state,
     * not 0%. Added in schema v6.
     */
    @ColumnInfo(defaultValue = "0")
    val hidden: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val fileMissing: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isStream: Boolean = false,
    /**
     * Spec 025 G2 (§26, speed limits): `upLimitBytesPerSec` is the
     * per-download upload cap (stored for parity — a download-only
     * engine never uploads, so it is not enforced);
     * `downLimitScheduler` is the scheduler's speed limit for this
     * row; `wifiOnlyScheduler` the scheduler's Wi-Fi-only flag.
     * `downLimit` maps to the existing [speedLimitBytesPerSec].
     * Added in schema v6.
     */
    val upLimitBytesPerSec: Long? = null,
    val downLimitScheduler: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val wifiOnlyScheduler: Boolean = false,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    /** Default 0; queue ordering is Phase 3 — stored now, unused now. */
    val priority: Int = 0,
    /** Null in Phase 1 (categories are Phase 3.2). */
    val categoryId: Long? = null,
    /** Null in Phase 1 (queues are Phase 3.4). */
    val queueId: Long? = null,
    /**
     * Phase 3.13 (FR-3.13-09): incognito downloads are excluded from
     * history, recents, and the FTS index by every query. Added in
     * schema v4.
     */
    @ColumnInfo(defaultValue = "0")
    val incognito: Boolean = false,
    /**
     * Phase 3.11 (FR-3.11-05): sequential mode — the planner serves
     * segments in order. Added in schema v4.
     */
    @ColumnInfo(defaultValue = "0")
    val sequential: Boolean = false,
    /**
     * Phase 3.14 (FR-3.14-11): "only when" condition — start only while
     * charging. Added in schema v4.
     */
    @ColumnInfo(defaultValue = "0")
    val requiresCharging: Boolean = false,
    /**
     * Phase 3.14 (FR-3.14-11): minimum battery percent; null = no
     * battery condition. Added in schema v4.
     */
    val minBatteryPct: Int? = null,
    /**
     * Phase 3.14 (FR-3.14-12): VPN-only download. Added in schema v4.
     */
    @ColumnInfo(defaultValue = "0")
    val requiresVpn: Boolean = false,
    /**
     * Phase 3.14 (FR-3.14-03): file-conflict policy — RENAME (default),
     * OVERWRITE, or SKIP (Skip leaves FAILED/`FILE_EXISTS`). Stored as
     * the plain string so the migration and the entity map trivially;
     * no converter. Added in schema v4.
     */
    @ColumnInfo(defaultValue = "'RENAME'")
    val conflictPolicy: String = "RENAME",
    /** Null = default `Download/`; SAF tree ref is a later phase. */
    val destination: String? = null,
    /** Absolute path of the app-private `.part` file. */
    val partPath: String,
    /** MediaStore `Uri` string once an entry is created (PENDING_ENTRY onwards). */
    val publishedUri: String? = null,
    val publishState: PublishState = PublishState.NONE,
    /** 64-char lowercase hex SHA-256 when supplied (FR-038); validated on write. */
    val expectedHash: String? = null,
    /** SHA-256 computed during the verify+publish pass. */
    val actualHash: String? = null,
    /** Machine-readable reason code, e.g. `NOT_FOUND`, `FILE_CHANGED`. */
    val errorReason: String? = null,
    /** Attempts used in the current failure episode; reset on success. */
    val retryCount: Int = 0,
    /**
     * Queue-level re-tries used (Phase 2.4, FR-011): an episode exhaustion
     * re-queues the download with `nextRetryAt = now + 30 s` and this
     * counter incremented; at 3 the next exhaustion is FAILED. Reset on
     * success (COMPLETED) and on a manual retry of a FAILED row; a user
     * `resume()` on a QUEUED re-try row bypasses the wait without
     * resetting it. Added in schema v2 (`MIGRATION_1_2`).
     */
    @ColumnInfo(defaultValue = "0")
    val queueRetryCount: Int = 0,
    /** Epoch ms of the next permitted retry; null when not waiting. */
    val nextRetryAt: Long? = null,
    /** Committed only after fsync (FR-035). */
    val downloadedBytes: Long = 0,
    val sourceType: SourceType = SourceType.DIRECT,
    /** Epoch ms. */
    val createdAt: Long,
    /** Epoch ms; updated on every status change. */
    val updatedAt: Long,
    /**
     * Whole-file content hash from the probe (`X-Goog-Hash` else
     * `Content-MD5`, 200 responses only). Identity validator for
     * resume decisions on hosts that send no ETag/Last-Modified —
     * Google Drive video-download links send neither, only this hash.
     * NULL = the probe saw no hash (unknown identity). Added in
     * schema v7 (`MIGRATION_6_7`). Engine-power fix 2026-12-05.
     */
    val contentHash: String? = null,
)
