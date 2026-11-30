package com.dreamsofts.neodm.data

/**
 * Download status — all 14 states from day one (data-model.md). The
 * WAITING_* and REFRESHING_LINK states are dormant in Phase 1: they exist
 * in the schema and transition table so later phases need no migration,
 * but no Phase 1 code path ever enters them.
 */
enum class DownloadStatus {
    QUEUED,
    PROBING,
    RUNNING,
    PAUSED,
    WAITING_NETWORK,
    WAITING_LIMIT,
    REFRESHING_LINK,
    ERROR,
    RETRY_WAIT,
    VERIFYING,
    PUBLISHING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/** How the bytes are transferred in Phase 1 (PLAYLIST/TORRENT exist for later phases). */
enum class TransferKind {
    RANGE,
    STREAM,
    PLAYLIST,
    TORRENT,
}

enum class Transport {
    HTTP,
    FTP,
    FTPS,
}

/** MediaStore publish state (FR-011, FR-020). */
enum class PublishState {
    NONE,
    PENDING_ENTRY,
    DONE,
}

/** Per-segment state (Phase 1: exactly one segment per download). */
enum class SegmentState {
    PENDING,
    RUNNING,
    DONE,
    FAILED,
}

/** Where the download came from (BROWSER/EXTRACTOR/REMOTE/MCP are later phases). */
enum class SourceType {
    DIRECT,
    BROWSER,
    EXTRACTOR,
    REMOTE,
    MCP,
}
