package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadStatus

/**
 * Storage analysis (Phase 3.10, FR-3.10-04/05/06, contracts §10.3/10.4,
 * T072/T073).
 *
 * Pure functions over [StorageItem] lists (one row per finished file,
 * built by the caller from Room + the file system). The rules:
 *
 * - Biggest is a plain ordering over the list; oldest is over
 *   COMPLETED rows only — a running download is never cleanable,
 *   even when its file is old (its completedAtMs must not leak it
 *   into the listing).
 * - Duplicates are name+size only (contracts §10.4): the hash-based
 *   duplicate index is Phase 6.3 and is NOT built here.
 * - Auto-delete is opt-in, OFF by default; when on, the user chooses
 *   files-only or files+records every time the rule runs (the choice
 *   is never remembered silently). Cleanup never touches a running,
 *   queued, or paused download (contracts §10.3) — only COMPLETED
 *   rows older than the threshold are candidates.
 */
data class StorageItem(
    val downloadId: Long,
    val fileName: String,
    val path: String,
    val sizeBytes: Long,
    val status: DownloadStatus,
    /** Epoch ms the download completed (null = not completed). */
    val completedAtMs: Long?,
)

enum class AutoDeleteChoice {
    FILES_ONLY,
    FILES_AND_RECORDS,
}

object StorageAnalyzer {
    /** The N biggest files, largest first. */
    fun biggestFiles(items: List<StorageItem>, limit: Int): List<StorageItem> =
        items.sortedByDescending { it.sizeBytes }.take(limit)

    /** The N oldest files, oldest first (by completion time). */
    fun oldestFiles(items: List<StorageItem>, limit: Int): List<StorageItem> =
        items.filter { it.status == DownloadStatus.COMPLETED && it.completedAtMs != null }
            .sortedBy { it.completedAtMs }.take(limit)

    /** Groups of 2+ files sharing a name AND a size (contracts §10.4). */
    fun duplicatesByNameAndSize(items: List<StorageItem>): List<List<StorageItem>> =
        items.groupBy { it.fileName to it.sizeBytes }
            .values.filter { it.size > 1 }

    /**
     * Auto-delete candidates: COMPLETED rows older than [olderThanMs]
     * before [nowMs]. A running, queued, or paused download is never
     * a candidate — even when its file is old.
     */
    fun autoDeleteCandidates(
        items: List<StorageItem>,
        nowMs: Long,
        olderThanMs: Long,
    ): List<StorageItem> =
        items.filter { item ->
            item.status == DownloadStatus.COMPLETED &&
                item.completedAtMs != null &&
                nowMs - item.completedAtMs >= olderThanMs
        }

    /** Total bytes of [items] (the space the screen reports). */
    fun totalBytes(items: List<StorageItem>): Long = items.sumOf { it.sizeBytes }
}
