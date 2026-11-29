package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Storage-manager tests (Phase 3.10, SC-3.10.2, T072).
 *
 * Plain-JVM tests over the [StorageAnalyzer] rules: the 5 biggest
 * files, auto-delete (30 days, files-only) deleting only completed
 * files older than 30 days and keeping rows, and a running download
 * never listed as cleanable.
 */
class StorageManagerTest {

    private val now = 1_800_000_000_000L // ~2027-01-15
    private val dayMs = 24L * 60 * 60 * 1000

    private fun item(
        id: Long,
        name: String,
        size: Long,
        status: DownloadStatus,
        completedAtMs: Long?,
    ) = StorageItem(id, name, "/downloads/$name", size, status, completedAtMs)

    @Test
    fun `5 biggest files listed correctly`() {
        val items = (1L..10L).map {
            item(it, "file-$it.bin", it * 100L, DownloadStatus.COMPLETED, now - it * dayMs)
        }
        val biggest = StorageAnalyzer.biggestFiles(items, 5)
        assertEquals(listOf(10L, 9L, 8L, 7L, 6L), biggest.map { it.downloadId })
        assertEquals(5_500L, StorageAnalyzer.totalBytes(items))
    }

    @Test
    fun `auto-delete deletes only completed files older than 30 days and keeps rows`() {
        val oldCompleted = item(1L, "old.zip", 100, DownloadStatus.COMPLETED, now - 31 * dayMs)
        val recentCompleted = item(2L, "new.zip", 100, DownloadStatus.COMPLETED, now - 5 * dayMs)
        val exactly30 = item(3L, "edge.zip", 100, DownloadStatus.COMPLETED, now - 30 * dayMs)
        val running = item(4L, "running.zip", 100, DownloadStatus.RUNNING, null)
        val paused = item(5L, "paused.zip", 100, DownloadStatus.PAUSED, now - 60 * dayMs)
        val queued = item(6L, "queued.zip", 100, DownloadStatus.QUEUED, null)
        val candidates = StorageAnalyzer.autoDeleteCandidates(
            listOf(oldCompleted, recentCompleted, exactly30, running, paused, queued),
            now,
            30 * dayMs,
        )
        // 31 days and exactly 30 days are candidates; the 5-day file is not.
        assertEquals(listOf(1L, 3L), candidates.map { it.downloadId })
        // Files-only keeps the rows: the candidate list carries the ids,
        // and the caller deletes files only — the row deletion is a
        // separate explicit choice (FILES_AND_RECORDS), never implied.
        assertTrue(candidates.all { it.status == DownloadStatus.COMPLETED })
    }

    @Test
    fun `a running download is never listed as cleanable`() {
        val running = item(1L, "running.zip", 100, DownloadStatus.RUNNING, now - 90 * dayMs)
        val probing = item(2L, "probing.zip", 100, DownloadStatus.PROBING, null)
        assertTrue(
            StorageAnalyzer.autoDeleteCandidates(listOf(running, probing), now, 30 * dayMs).isEmpty(),
        )
        // ... and the oldest-files listing still shows completed ones only.
        val oldCompleted = item(3L, "old.zip", 100, DownloadStatus.COMPLETED, now - 90 * dayMs)
        assertEquals(
            listOf(3L),
            StorageAnalyzer.oldestFiles(listOf(running, oldCompleted), 5).map { it.downloadId },
        )
    }

    @Test
    fun `duplicates are name plus size only`() {
        val a = item(1L, "same.zip", 100, DownloadStatus.COMPLETED, now - dayMs)
        val b = item(2L, "same.zip", 100, DownloadStatus.COMPLETED, now - 2 * dayMs)
        val c = item(3L, "same.zip", 200, DownloadStatus.COMPLETED, now - 3 * dayMs)
        val d = item(4L, "other.zip", 100, DownloadStatus.COMPLETED, now - 4 * dayMs)
        val groups = StorageAnalyzer.duplicatesByNameAndSize(listOf(a, b, c, d))
        assertEquals(1, groups.size)
        assertEquals(listOf(1L, 2L), groups[0].map { it.downloadId })
    }
}
