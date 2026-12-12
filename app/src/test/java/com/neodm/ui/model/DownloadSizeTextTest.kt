package com.neodm.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * B1 (P1-BRW-1): the download row's size text + the bottom aggregate
 * bar — an unknown total is unknown, never zero. Plain JUnit: both
 * functions are pure Kotlin on the [Download] model, no Compose.
 */
class DownloadSizeTextTest {

    private fun row(
        sizeMb: Float = 0f,
        progress: Float = 0f,
        downloadedBytes: Long = 0L,
        totalBytes: Long? = null,
        status: DlStatus = DlStatus.Running,
    ) = Download(
        id = 1L,
        name = "clip.mkv",
        ext = "MKV",
        sizeMb = sizeMb,
        progress = progress,
        status = status,
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes,
    )

    @Test
    fun `an unknown total mid-flight shows only the bytes that arrived`() {
        // The guard case from the analysis: 12 MB downloaded, no total.
        assertEquals(
            "12 MB",
            downloadSizeText(row(sizeMb = 12f, progress = 0f, downloadedBytes = 12_000_000)),
        )
    }

    @Test
    fun `an unknown total at zero bytes shows 0 MB`() {
        assertEquals("0 MB", downloadSizeText(row()))
    }

    @Test
    fun `a known total keeps the downloaded over total shape`() {
        assertEquals(
            "120 MB / 500 MB",
            downloadSizeText(
                row(sizeMb = 500f, progress = 24f, downloadedBytes = 120_000_000, totalBytes = 500_000_000),
            ),
        )
    }

    @Test
    fun `a done row shows its final size`() {
        assertEquals(
            "500 MB",
            downloadSizeText(
                row(
                    sizeMb = 500f,
                    progress = 100f,
                    downloadedBytes = 500_000_000,
                    totalBytes = 500_000_000,
                    status = DlStatus.Done,
                ),
            ),
        )
    }

    @Test
    fun `a known total of zero bytes stays 0 MB over dash`() {
        assertEquals(
            "0 MB / —",
            downloadSizeText(row(sizeMb = 0f, progress = 0f, downloadedBytes = 0L, totalBytes = 0L)),
        )
    }

    @Test
    fun `a gigabyte-scale unknown total formats in GB`() {
        assertEquals(
            "1.2 GB",
            downloadSizeText(row(sizeMb = 1200f, progress = 0f, downloadedBytes = 1_200_000_000)),
        )
    }

    @Test
    fun `the aggregate averages known-total rows only`() {
        val rows = listOf(
            row(sizeMb = 100f, progress = 50f, totalBytes = 100_000_000),
            row(sizeMb = 100f, progress = 100f, totalBytes = 100_000_000),
            row(sizeMb = 12f, progress = 0f, downloadedBytes = 12_000_000, totalBytes = null),
        )
        assertEquals(0.75f, aggregateProgress(rows)!!, 0.001f)
    }

    @Test
    fun `the aggregate is null when no running row has a known total`() {
        assertNull(
            aggregateProgress(listOf(row(sizeMb = 12f, progress = 0f, downloadedBytes = 12_000_000))),
        )
        assertNull(aggregateProgress(emptyList()))
    }
}
