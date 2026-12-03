package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 §26 (`fileMissing`): the published-file scan — pure
 * logic, no MediaStore, no Room, no engine. The command layer
 * answers `fileExists` from `PublishedFileOps.queryPublished`;
 * this test pins the decision table.
 */
class FileMissingScannerTest {

    private fun row(
        id: Long,
        status: DownloadStatus,
        publishedUri: String? = null,
        fileMissing: Boolean = false,
    ) = DownloadEntity(
        id = id,
        url = "https://example.com/$id.bin",
        fileName = "$id.bin",
        partPath = "/tmp/$id.part",
        status = status,
        createdAt = 1000,
        updatedAt = 1000,
        publishedUri = publishedUri,
        fileMissing = fileMissing,
    )

    @Test
    fun `finished row with a gone file is flagged missing`() {
        val rows = listOf(
            row(1, DownloadStatus.COMPLETED, publishedUri = "content://media/1"),
            row(2, DownloadStatus.COMPLETED, publishedUri = "content://media/2"),
        )
        val result = FileMissingScanner.scan(rows) { uri -> uri == "content://media/1" }
        assertEquals(setOf(2L), result.missingIds)
        assertTrue(result.recoveredIds.isEmpty())
    }

    @Test
    fun `flagged row whose file is back is recovered`() {
        val rows = listOf(
            row(1, DownloadStatus.COMPLETED, publishedUri = "content://media/1", fileMissing = true),
        )
        val result = FileMissingScanner.scan(rows) { true }
        assertTrue(result.missingIds.isEmpty())
        assertEquals(setOf(1L), result.recoveredIds)
    }

    @Test
    fun `rows already in the right state are left alone`() {
        val rows = listOf(
            row(1, DownloadStatus.COMPLETED, publishedUri = "content://media/1", fileMissing = true),
            row(2, DownloadStatus.COMPLETED, publishedUri = "content://media/2"),
        )
        // Row 1's file is gone and it is already flagged; row 2's
        // file exists and it is not flagged — nothing flips.
        val result = FileMissingScanner.scan(rows) { uri -> uri == "content://media/2" }
        assertTrue(result.missingIds.isEmpty())
        assertTrue(result.recoveredIds.isEmpty())
    }

    @Test
    fun `non-finished rows and rows without a published uri are never checked`() {
        val rows = listOf(
            row(1, DownloadStatus.RUNNING, publishedUri = "content://media/1"),
            row(2, DownloadStatus.PAUSED, publishedUri = "content://media/2"),
            row(3, DownloadStatus.COMPLETED),
            row(4, DownloadStatus.FAILED, publishedUri = "content://media/4"),
        )
        val result = FileMissingScanner.scan(rows) { false }
        assertTrue(result.missingIds.isEmpty())
        assertTrue(result.recoveredIds.isEmpty())
    }

    @Test
    fun `empty input scans to empty`() {
        val result = FileMissingScanner.scan(emptyList()) { true }
        assertTrue(result.missingIds.isEmpty())
        assertTrue(result.recoveredIds.isEmpty())
    }
}
