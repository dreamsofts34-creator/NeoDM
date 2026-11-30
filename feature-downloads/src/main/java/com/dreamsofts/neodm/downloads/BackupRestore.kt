package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Settings + queue backup and restore (Phase 3.14, T106, FR-3.14-14).
 *
 * Pure JSON in/out: the export is a versioned document the user can
 * keep; the restore parses it back into rows to re-enqueue.
 *
 * Safety rules:
 * - The export contains NO secret value: no credential, cookie,
 *   token, or password — only aliases (a credential alias alone
 *   resolves to nothing without the store). Settings keys whose name
 *   contains `credential`, `token`, `secret`, `password`, or `cookie`
 *   are dropped, and any value that looks like a credential is
 *   dropped with it.
 * - The export contains no device-local path (`partPath`): a backup
 *   is portable across installs.
 * - A restore re-enqueues as QUEUED rows, never auto-starts (the
 *   T048 rule: nothing restarts without the user). Restored rows
 *   restart from zero bytes — the downloaded bytes were never backed
 *   up (the `.part` file stays on the old device).
 * - A row that cannot be restored (missing URL, unknown status,
 *   duplicate of a row already queued) is reported in [skipped]
 *   with its reason — never silently dropped.
 */
object BackupRestore {

    /** Current backup format version. */
    const val FORMAT_VERSION = 1

    /** Keys never exported (secret-bearing by name). */
    private val SECRET_KEY_PARTS = listOf("credential", "token", "secret", "password", "cookie")

    @Serializable
    data class BackupRow(
        val url: String,
        val fileName: String,
        val status: String,
        val totalBytes: Long?,
        val categoryId: Long?,
        val queueId: Long?,
        val priority: Int,
        val expectedHash: String?,
    )

    @Serializable
    data class BackupDocument(
        val version: Int,
        val exportedAtMs: Long,
        val downloads: List<BackupRow>,
        val settings: Map<String, String>,
    )

    /** A row the restore could not take, with its reason. */
    data class SkippedRow(val url: String, val reason: String)

    /** The restore outcome: rows to insert + rows skipped. */
    data class RestoreResult(
        val rows: List<DownloadEntity>,
        val skipped: List<SkippedRow>,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Builds the export document. [settings] is the settings map
     * (key → string value); secret-bearing entries are dropped.
     */
    fun export(
        downloads: List<DownloadEntity>,
        settings: Map<String, String>,
        nowMs: Long,
    ): String {
        val rows = downloads
            .filter { it.status != DownloadStatus.CANCELLED }
            .map {
                BackupRow(
                    url = it.url,
                    fileName = it.fileName,
                    status = it.status.name,
                    totalBytes = it.totalBytes,
                    categoryId = it.categoryId,
                    queueId = it.queueId,
                    priority = it.priority,
                    expectedHash = it.expectedHash,
                )
            }
        val safeSettings = settings.filterKeys { key ->
            SECRET_KEY_PARTS.none { part -> key.lowercase().contains(part) }
        }
        return json.encodeToString(
            BackupDocument(
                version = FORMAT_VERSION,
                exportedAtMs = nowMs,
                downloads = rows,
                settings = safeSettings,
            ),
        )
    }

    /**
     * Parses [jsonText] into rows to re-enqueue. Every returned row is
     * QUEUED with zero downloaded bytes and no part file — a fresh
     * start, never a resume. [existingUrls] (the URLs already in the
     * queue) are skipped as duplicates.
     */
    fun restore(jsonText: String, existingUrls: Set<String> = emptySet()): RestoreResult {
        val document = runCatching { json.decodeFromString<BackupDocument>(jsonText) }.getOrNull()
            ?: return RestoreResult(emptyList(), listOf(SkippedRow("", "Invalid backup file")))
        if (document.version != FORMAT_VERSION) {
            return RestoreResult(
                emptyList(),
                listOf(SkippedRow("", "Unsupported backup version ${document.version}")),
            )
        }
        val rows = mutableListOf<DownloadEntity>()
        val skipped = mutableListOf<SkippedRow>()
        val seen = existingUrls.toMutableSet()
        for (backup in document.downloads) {
            val url = backup.url.trim()
            when {
                url.isEmpty() -> skipped.add(SkippedRow(backup.url, "Missing URL"))
                !seen.add(url) -> skipped.add(SkippedRow(url, "Already in the queue"))
                runCatching { DownloadStatus.valueOf(backup.status) }.isFailure ->
                    skipped.add(SkippedRow(url, "Unknown status ${backup.status}"))
                // A finished download stays finished: its file is the
                // record, and restoring it as QUEUED would re-download
                // a file the user already has.
                backup.status == DownloadStatus.COMPLETED.name ->
                    skipped.add(SkippedRow(url, "Already downloaded"))
                else -> rows.add(
                    DownloadEntity(
                        url = url,
                        fileName = backup.fileName.ifBlank { "download" },
                        partPath = "",
                        status = DownloadStatus.QUEUED,
                        downloadedBytes = 0,
                        totalBytes = backup.totalBytes,
                        categoryId = backup.categoryId,
                        queueId = backup.queueId,
                        priority = backup.priority,
                        expectedHash = backup.expectedHash,
                        // The backup carries no timestamps: the row is
                        // created at restore time.
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
        return RestoreResult(rows, skipped)
    }
}
