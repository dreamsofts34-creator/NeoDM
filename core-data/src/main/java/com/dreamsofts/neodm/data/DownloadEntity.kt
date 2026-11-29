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
    /** Weak ETag as received, diagnostics only; never a resume validator. */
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
     * success (COMPLETED) and on a manual retry (fresh enqueue); a user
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
)
