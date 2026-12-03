package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.engine.SwPreparedDrain
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Refresh-mapping tests (spec 025 Batch G1, §10): the editor's
 * pre-fill for a refreshed link + the referer fallback. Pure JVM.
 */
class DownloadRefreshTest {

    private fun row(
        id: Long = 7L,
        url: String = "https://cdn.example.com/files/old.bin",
        referrer: String? = "https://example.com/page",
        refererOriginal: String? = null,
    ) = DownloadEntity(
        id = id,
        url = url,
        fileName = "old.bin",
        partPath = "/tmp/old.bin.part",
        createdAt = 1_000L,
        updatedAt = 1_000L,
        referrer = referrer,
        refererOriginal = refererOriginal,
        mimeType = "application/octet-stream",
        totalBytes = 4096L,
    )

    @Test
    fun buildRefreshInfoKeepsOldNameWithNewUrl() {
        val captured = CapturedDownload(
            url = "https://cdn.example.com/files/new.bin",
            userAgent = "NeoDM/1.0",
            contentDisposition = null,
            mimeType = "application/octet-stream",
            contentLength = 8192L,
        )
        val info = DownloadRefresh.buildRefreshInfo(row(), captured)
        assertEquals("https://cdn.example.com/files/new.bin", info.url)
        assertEquals("old.bin", info.fileName)
        assertEquals(7L, info.refreshDownloadId)
        assertEquals(8192L, info.contentLength)
        assertEquals("NeoDM/1.0", info.userAgent)
    }

    @Test
    fun buildRefreshInfoFallsBackToRowWhenCaptureLacksFields() {
        val captured = CapturedDownload(url = "https://cdn.example.com/files/new.bin")
        val info = DownloadRefresh.buildRefreshInfo(row(), captured)
        assertEquals("application/octet-stream", info.mimeType)
        assertEquals(4096L, info.contentLength)
        assertEquals("https://example.com/page", info.referer)
    }

    @Test
    fun refererForPrefersReferrerThenOriginal() {
        assertEquals("https://example.com/page", DownloadRefresh.refererFor(row()))
        assertEquals(
            "https://orig.example/",
            DownloadRefresh.refererFor(row(referrer = null, refererOriginal = "https://orig.example/")),
        )
        assertNull(DownloadRefresh.refererFor(row(referrer = null, refererOriginal = null)))
    }

    @Test
    fun canRefreshNeedsRefererAndUrl() {
        assertTrue(DownloadRefresh.canRefresh(row()))
        assertFalse(DownloadRefresh.canRefresh(row(referrer = null, refererOriginal = null)))
        assertFalse(DownloadRefresh.canRefresh(row(url = "")))
    }

    /** A recording drain: never streams, counts `close()` calls. */
    private class RecordingDrain(override val id: String = "sw-refresh-1") : SwPreparedDrain {
        override val expectedLength: Long = 4096L
        override fun drain(out: OutputStream, isCancelled: () -> Boolean, onProgress: (Int) -> Unit): Long = 0L
        override fun close() {}
    }

    @Test
    fun buildRefreshInfoCarriesTheSwDrainFromTheCapture() {
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
        // manual editor's input carries the capture's drain — the
        // confirm hands it to the engine, a dismiss closes it.
        val drain = RecordingDrain()
        val captured = CapturedDownload(
            url = "https://cdn.example.com/files/new.bin",
            swPrepared = drain,
        )
        val info = DownloadRefresh.buildRefreshInfo(row(), captured)
        assertEquals("https://cdn.example.com/files/new.bin", info.url)
        assertEquals("old.bin", info.fileName)
        assertEquals(7L, info.refreshDownloadId)
        assertTrue(info.isServiceWorker)
        assertEquals("sw-refresh-1", info.preparedId)
        assertSame(drain, info.swPrepared)
    }

    @Test
    fun buildRefreshInfoFromAttachmentCarriesTheSwDrain() {
        val drain = RecordingDrain()
        val attachment = DownloadInfoBuilder()
            .setUri("https://cdn.example.com/files/old.bin")
            .setFileName("old.bin")
            .setRefreshDownloadId(7L)
            .setFolder("Download")
            .build()
        val captured = CapturedDownload(
            url = "https://cdn.example.com/files/new.bin",
            swPrepared = drain,
        )
        val info = DownloadRefresh.buildRefreshInfo(attachment, captured)
        assertEquals("https://cdn.example.com/files/new.bin", info.url)
        assertEquals("old.bin", info.fileName)
        assertEquals("Download", info.folder)
        assertEquals(7L, info.refreshDownloadId)
        assertTrue(info.isServiceWorker)
        assertEquals("sw-refresh-1", info.preparedId)
        assertSame(drain, info.swPrepared)
    }

    @Test
    fun buildRefreshInfoWithoutDrainStaysPlainHttp() {
        val captured = CapturedDownload(url = "https://cdn.example.com/files/new.bin")
        val info = DownloadRefresh.buildRefreshInfo(row(), captured)
        assertFalse(info.isServiceWorker)
        assertNull(info.preparedId)
        assertNull(info.swPrepared)
        val fromAttachment = DownloadRefresh.buildRefreshInfo(
            DownloadInfoBuilder()
                .setUri("https://cdn.example.com/files/old.bin")
                .setFileName("old.bin")
                .setRefreshDownloadId(7L)
                .build(),
            captured,
        )
        assertFalse(fromAttachment.isServiceWorker)
        assertNull(fromAttachment.preparedId)
        assertNull(fromAttachment.swPrepared)
    }
}
