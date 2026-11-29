package com.dreamsofts.neodm.runtime

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Journal snapshot (Phase 2.12, T087, contracts §8.5, data-model.md
 * §1.4, research Decision 2.12-2, FR-1205, SC-12.2).
 *
 * An atomically-written JSON file (`journal_snapshot.json` in the
 * app-private files dir) holding the active downloads: id, URL,
 * validators, durable offsets per segment, and the segment table.
 * It exists for the case where Room itself is corrupt — a snapshot
 * inside Room would be corrupt in exactly the case it is needed for.
 *
 * The file is a rebuild *source*, never a source of truth: while Room
 * is healthy, Room is the truth (constitution VI). It is never read
 * while Room is healthy.
 *
 * Written on state change, throttled to at most every 5 minutes
 * (adopted throttle — the snapshot is a rebuild source, not a live
 * log); a forced write bypasses the throttle (startup, and the
 * Doctor's rebuild path). No credentials, no tokens, no cookies in
 * the file — the model has no field that could hold one (no URL
 * query strings are stored either: only the URL itself, which the
 * rebuild needs; `HealLog.redact` is the backstop for any string
 * that reaches a log, and the snapshot file itself is app-private).
 *
 * Format: JSON via kotlinx.serialization (no reflection-based JSON —
 * architecture §14.3). Unknown fields are ignored on read, so a
 * newer snapshot never breaks an older reader.
 */
@Serializable
data class SnapshotSegment(
    val segmentIndex: Int,
    val startByte: Long,
    /** Inclusive end, or null for an open-ended segment. */
    val endByte: Long?,
    /** Durable (committed) bytes for this segment. */
    val downloadedBytes: Long,
    /** Segment state name (`PENDING`, `RUNNING`, `DONE`). */
    val state: String,
)

@Serializable
data class SnapshotDownload(
    val id: Long,
    val url: String,
    val finalUrl: String?,
    val fileName: String,
    val totalBytes: Long?,
    /** Strong ETag only; null = none observed. */
    val etag: String?,
    val lastModified: String?,
    /** Download status name (`RUNNING`, `PAUSED`, …). */
    val status: String,
    /** Durable total (sum of the segments' durable offsets). */
    val downloadedBytes: Long,
    val segments: List<SnapshotSegment>,
)

@Serializable
data class JournalSnapshotFile(
    val version: Int,
    val writtenAtMs: Long,
    val downloads: List<SnapshotDownload>,
)

class JournalSnapshot(
    private val filesDir: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
    // Last on purpose: the tests pass the clock as a trailing lambda
    // (`JournalSnapshot(dir) { nowMs }`).
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val FILE_NAME: String = "journal_snapshot.json"

        /** Snapshot format version (bumped only on an incompatible change). */
        const val VERSION: Int = 1

        /** At most one throttled write per interval (adopted, data-model §1.4). */
        const val WRITE_THROTTLE_MS: Long = 5 * 60 * 1000L
    }

    val snapshotFile: File get() = File(filesDir, FILE_NAME)

    @Volatile
    private var lastWriteMs: Long = 0L

    /**
     * Writes the snapshot atomically (temp file + rename) when due:
     * always when [force] is true, otherwise only when
     * [WRITE_THROTTLE_MS] have passed since the last write. Returns
     * true when a write landed, false when throttled. A write failure
     * never throws — a missing snapshot only means the Doctor falls
     * back to the fail-safe path (it never crashes startup).
     */
    fun write(downloads: List<SnapshotDownload>, force: Boolean = false): Boolean {
        val now = clockMs()
        if (!force && now - lastWriteMs < WRITE_THROTTLE_MS) return false
        return writeNow(downloads, now)
    }

    /** True when a non-forced [write] would land right now (test seam + the engine's cheap pre-check). */
    fun dueForWrite(): Boolean = clockMs() - lastWriteMs >= WRITE_THROTTLE_MS

    /** Unthrottled atomic write (startup + the Doctor's rebuild path). */
    fun writeNow(downloads: List<SnapshotDownload>, nowMs: Long = clockMs()): Boolean {
        return try {
            filesDir.mkdirs()
            val payload = JournalSnapshotFile(VERSION, nowMs, downloads)
            val text = json.encodeToString(payload)
            val temp = File(filesDir, "$FILE_NAME.tmp")
            temp.writeText(text)
            // Atomic on the same filesystem: readers never see a half-written snapshot.
            if (!temp.renameTo(snapshotFile)) {
                temp.delete()
                return false
            }
            lastWriteMs = nowMs
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Reads the snapshot, or null when the file is missing, unreadable,
     * or not valid JSON for this format (a corrupt snapshot is a
     * fail-safe rebuild, never a crash — the Doctor treats null as
     * "nothing to rebuild from"). The temp file is never read.
     */
    fun read(): JournalSnapshotFile? {
        return try {
            val file = snapshotFile
            if (!file.exists()) return null
            json.decodeFromString<JournalSnapshotFile>(file.readText())
        } catch (_: Exception) {
            null
        }
    }
}
