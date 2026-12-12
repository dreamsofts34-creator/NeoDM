package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B24: the summary derivations behind the Downloads card — durable
 * per-part fractions from the segment table and 1-based queue
 * positions in promotion order. Pure helpers, pinned on the JVM.
 */
class SummaryCardDataTest {

    @Test
    fun `part progress is segment-local and index-ordered`() {
        val segments = listOf(
            // Deliberately out of order: index order must win.
            SegmentEntity(
                downloadId = 1, segmentIndex = 2,
                startByte = 200, endByte = 299, downloadedBytes = 25,
                state = SegmentState.RUNNING,
            ),
            SegmentEntity(
                downloadId = 1, segmentIndex = 0,
                startByte = 0, endByte = 99, downloadedBytes = 100,
                state = SegmentState.DONE,
            ),
            SegmentEntity(
                downloadId = 1, segmentIndex = 1,
                startByte = 100, endByte = 199, downloadedBytes = 50,
                state = SegmentState.PENDING,
            ),
        )
        assertEquals(
            listOf(1f, 0.5f, 0.25f),
            summaryPartProgress(segments, totalBytes = 300),
        )
    }

    @Test
    fun `open-ended part derives its length from the row total`() {
        val segments = listOf(
            SegmentEntity(
                downloadId = 1, segmentIndex = 0,
                startByte = 800, endByte = null, downloadedBytes = 100,
                state = SegmentState.RUNNING,
            ),
        )
        assertEquals(listOf(0.5f), summaryPartProgress(segments, totalBytes = 1000))
        // No total and no end byte: no computable length, reads 0 —
        // never a fabricated fraction.
        assertEquals(listOf(0f), summaryPartProgress(segments, totalBytes = null))
    }

    @Test
    fun `done part reads full even if its byte count lags`() {
        val segments = listOf(
            SegmentEntity(
                downloadId = 1, segmentIndex = 0,
                startByte = 0, endByte = 99, downloadedBytes = 40,
                state = SegmentState.DONE,
            ),
        )
        assertEquals(listOf(1f), summaryPartProgress(segments, totalBytes = 100))
        assertTrue(summaryPartProgress(emptyList(), totalBytes = 100).isEmpty())
    }

    private fun row(
        id: Long,
        status: DownloadStatus,
        queueId: Long? = null,
        priority: Int = 0,
        createdAt: Long = 0,
    ) = DownloadEntity(
        id = id,
        url = "https://example.com/$id.bin",
        fileName = "$id.bin",
        status = status,
        queueId = queueId,
        priority = priority,
        partPath = "/tmp/$id.part",
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    @Test
    fun `queue positions follow promotion order per queue`() {
        val rows = listOf(
            row(1, DownloadStatus.QUEUED, queueId = null, priority = 0, createdAt = 300),
            row(2, DownloadStatus.QUEUED, queueId = null, priority = 5, createdAt = 200),
            row(3, DownloadStatus.QUEUED, queueId = null, priority = 5, createdAt = 100),
            row(4, DownloadStatus.RUNNING, queueId = null),
            row(5, DownloadStatus.QUEUED, queueId = 9, priority = 0, createdAt = 50),
            row(6, DownloadStatus.QUEUED, queueId = 9, priority = 0, createdAt = 40),
        )
        val positions = summaryQueuePositions(rows)
        // Main queue: priority first, then oldest.
        assertEquals(1, positions[3])
        assertEquals(2, positions[2])
        assertEquals(3, positions[1])
        // A separate queue numbers from 1 again.
        assertEquals(1, positions[6])
        assertEquals(2, positions[5])
        // Running rows have no queue position.
        assertTrue(4L !in positions)
    }
}
