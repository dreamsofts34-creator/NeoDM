package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.SegmentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 G2 (§26): the persisted `Resume` record — snapshot,
 * validity, and restore. Pure unit tests (no Room, no engine).
 */
class ResumeStoreTest {

    private fun row(
        url: String = "http://127.0.0.1/file.bin",
        finalUrl: String? = "http://127.0.0.1/final.bin",
        etag: String? = "\"abc\"",
        lastModified: String? = "Wed, 01 Jan 2025 00:00:00 GMT",
        audioUri: String? = null,
    ) = DownloadEntity(
        id = 7,
        url = url,
        finalUrl = finalUrl,
        fileName = "file.bin",
        partPath = "/tmp/file.bin.part",
        totalBytes = 300,
        downloadedBytes = 0,
        status = DownloadStatus.PAUSED,
        etag = etag,
        lastModified = lastModified,
        audioUri = audioUri,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L,
    )

    private fun segments() = listOf(
        SegmentEntity(downloadId = 7, segmentIndex = 1, startByte = 100, endByte = 199, downloadedBytes = 50),
        SegmentEntity(downloadId = 7, segmentIndex = 0, startByte = 0, endByte = 99, downloadedBytes = 99),
        SegmentEntity(downloadId = 7, segmentIndex = 2, startByte = 200, endByte = null, downloadedBytes = 12),
    )

    @Test
    fun `snapshot prefers the final URL and sorts ranges by segment index`() {
        val record = ResumeStore.snapshot(row(), segments(), nowMs = 1_700_000_000_100L)
        assertEquals(7L, record.downloadId)
        assertEquals("http://127.0.0.1/final.bin", record.url)
        assertEquals(
            "[{\"start\":0,\"end\":99,\"downloaded\":99}," +
                "{\"start\":100,\"end\":199,\"downloaded\":50}," +
                "{\"start\":200,\"end\":null,\"downloaded\":12}]",
            record.rangesJson,
        )
        assertEquals("\"abc\"", record.etag)
        assertEquals("Wed, 01 Jan 2025 00:00:00 GMT", record.lastModified)
        assertEquals("[\"/tmp/file.bin.part\"]", record.tempPathsJson)
    }

    @Test
    fun `snapshot falls back to the original URL and adds the audio leg path`() {
        val record = ResumeStore.snapshot(
            row(finalUrl = null, audioUri = "content://audio/1"),
            segments(),
            nowMs = 1_700_000_000_100L,
        )
        assertEquals("http://127.0.0.1/file.bin", record.url)
        assertEquals("[\"/tmp/file.bin.part\",\"/tmp/file.bin.part.audio\"]", record.tempPathsJson)
    }

    @Test
    fun `snapshot round-trips through restoreSegments`() {
        val record = ResumeStore.snapshot(row(), segments(), nowMs = 1_700_000_000_100L)
        val restored = ResumeStore.restoreSegments(record, downloadId = 7)
        assertEquals(
            listOf(
                SegmentEntity(downloadId = 7, segmentIndex = 0, startByte = 0, endByte = 99, downloadedBytes = 99),
                SegmentEntity(downloadId = 7, segmentIndex = 1, startByte = 100, endByte = 199, downloadedBytes = 50),
                SegmentEntity(downloadId = 7, segmentIndex = 2, startByte = 200, endByte = null, downloadedBytes = 12),
            ),
            restored,
        )
    }

    @Test
    fun `restoreSegments clamps an offset past the end of its range`() {
        val record = ResumeRecord(
            downloadId = 7,
            url = "http://127.0.0.1/final.bin",
            rangesJson = "[{\"start\":0,\"end\":99,\"downloaded\":500}]",
            etag = null,
            lastModified = null,
            tempPathsJson = "[]",
            updatedAt = 1_700_000_000_100L,
        )
        val restored = ResumeStore.restoreSegments(record, downloadId = 7)
        assertEquals(100L, restored?.single()?.downloadedBytes)
    }

    @Test
    fun `decodeRanges rejects malformed input instead of fabricating ranges`() {
        assertNull(ResumeStore.decodeRanges("not json"))
        assertNull(ResumeStore.decodeRanges("[{\"start\":0,\"end\":99}]"))
        assertNull(ResumeStore.decodeRanges("[{\"start\":-1,\"end\":99,\"downloaded\":0}]"))
        assertNull(ResumeStore.decodeRanges("[{\"start\":100,\"end\":99,\"downloaded\":0}]"))
        assertNull(ResumeStore.decodeRanges("[{\"start\":0,\"end\":99,\"downloaded\":-5}]"))
        assertNull(ResumeStore.decodeRanges("[{\"start\":0,\"end\":99,\"downloaded\":0},]"))
        assertNull(ResumeStore.decodeRanges("[{\"start\":0,\"end\":99,\"downloaded\":0}] trailing"))
        assertNull(ResumeStore.restoreSegments(
            ResumeRecord(7, "http://127.0.0.1/final.bin", "garbage", null, null, "[]", 1L),
            downloadId = 7,
        ))
        assertNull(ResumeStore.restoreSegments(
            ResumeRecord(7, "http://127.0.0.1/final.bin", "[]", null, null, "[]", 1L),
            downloadId = 7,
        ))
    }

    @Test
    fun `isValidFor requires the same URL and the same validators`() {
        val record = ResumeStore.snapshot(row(), segments(), nowMs = 1_700_000_000_100L)
        assertTrue(ResumeStore.isValidFor(record, row()))
        assertFalse(ResumeStore.isValidFor(record, row(finalUrl = "http://127.0.0.1/other.bin")))
        assertFalse(ResumeStore.isValidFor(record, row(etag = "\"changed\"")))
        assertFalse(ResumeStore.isValidFor(record, row(lastModified = "Thu, 02 Jan 2025 00:00:00 GMT")))
        // Null validators match null (a file with no ETag resumes from
        // a record with no ETag).
        val noValidators = ResumeStore.snapshot(
            row(etag = null, lastModified = null), segments(), nowMs = 1_700_000_000_100L,
        )
        assertTrue(ResumeStore.isValidFor(noValidators, row(etag = null, lastModified = null)))
        assertFalse(ResumeStore.isValidFor(noValidators, row(etag = "\"abc\"", lastModified = null)))
    }

    @Test
    fun `encodeStrings escapes quotes and backslashes`() {
        assertEquals(
            "[\"a\\\"b\",\"c\\\\d\"]",
            ResumeStore.encodeStrings(listOf("a\"b", "c\\d")),
        )
    }
}
