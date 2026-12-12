package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadStatus
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B24: the pure card logic behind the approved Downloads redesign.
 * State/action mapping, honest percentage/ETA (never fabricated),
 * part binning and segment ticks are pinned here on the JVM.
 */
class DownloadCardLogicTest {

    @Test
    fun `engine statuses map to distinct card states`() {
        assertEquals(DownloadCardState.Running, downloadCardState(DownloadStatus.RUNNING))
        assertEquals(DownloadCardState.Running, downloadCardState(DownloadStatus.VERIFYING))
        assertEquals(DownloadCardState.Running, downloadCardState(DownloadStatus.PUBLISHING))
        assertEquals(DownloadCardState.Paused, downloadCardState(DownloadStatus.PAUSED))
        assertEquals(DownloadCardState.Failed, downloadCardState(DownloadStatus.FAILED))
        assertEquals(DownloadCardState.Failed, downloadCardState(DownloadStatus.ERROR))
        assertEquals(DownloadCardState.Queued, downloadCardState(DownloadStatus.QUEUED))
        assertEquals(DownloadCardState.Waiting, downloadCardState(DownloadStatus.WAITING_NETWORK))
        assertEquals(DownloadCardState.Waiting, downloadCardState(DownloadStatus.RETRY_WAIT))
        assertEquals(DownloadCardState.Done, downloadCardState(DownloadStatus.COMPLETED))
        assertEquals(DownloadCardState.Cancelled, downloadCardState(DownloadStatus.CANCELLED))
        // The app shell's isFailed flag wins over a collapsed status.
        assertEquals(
            DownloadCardState.Failed,
            downloadCardState(DownloadStatus.PAUSED, isFailed = true),
        )
    }

    @Test
    fun `each card state has exactly one rail action`() {
        assertEquals(DownloadCardAction.Pause, downloadCardAction(DownloadCardState.Running))
        assertEquals(DownloadCardAction.Pause, downloadCardAction(DownloadCardState.Waiting))
        assertEquals(DownloadCardAction.Resume, downloadCardAction(DownloadCardState.Paused))
        assertEquals(DownloadCardAction.Retry, downloadCardAction(DownloadCardState.Failed))
        assertEquals(DownloadCardAction.Start, downloadCardAction(DownloadCardState.Queued))
        assertEquals(DownloadCardAction.Open, downloadCardAction(DownloadCardState.Done))
        assertEquals(DownloadCardAction.Open, downloadCardAction(DownloadCardState.Cancelled))
    }

    @Test
    fun `percentage is real or absent, never invented`() {
        assertEquals(50, downloadCardPercent(500, 1000, DownloadCardState.Running))
        assertEquals(0, downloadCardPercent(0, 1000, DownloadCardState.Running))
        assertEquals(100, downloadCardPercent(1500, 1000, DownloadCardState.Running))
        assertEquals(100, downloadCardPercent(900, 1000, DownloadCardState.Done))
        assertNull(downloadCardPercent(500, null, DownloadCardState.Running))
        assertNull(downloadCardPercent(500, 0, DownloadCardState.Running))
    }

    @Test
    fun `eta needs a known total and a live rate`() {
        assertEquals("42s left", downloadCardEtaText(580, 1000, 10))
        assertEquals("1m 42s left", downloadCardEtaText(0, 1020, 10))
        assertEquals("2h 5m left", downloadCardEtaText(0, 7500, 1))
        assertNull(downloadCardEtaText(500, null, 10))
        assertNull(downloadCardEtaText(500, 1000, 0))
        assertNull(downloadCardEtaText(1000, 1000, 10))
    }

    @Test
    fun `file kind comes from the real extension`() {
        assertEquals(DownloadFileKind.Video, downloadFileKind("mkv"))
        assertEquals(DownloadFileKind.Video, downloadFileKind(".MP4"))
        assertEquals(DownloadFileKind.Archive, downloadFileKind("zip"))
        assertEquals(DownloadFileKind.Audio, downloadFileKind("flac"))
        assertEquals(DownloadFileKind.Doc, downloadFileKind("pdf"))
        assertEquals(DownloadFileKind.App, downloadFileKind("apk"))
        assertEquals(DownloadFileKind.Image, downloadFileKind("webp"))
        assertEquals(DownloadFileKind.File, downloadFileKind("dat"))
        assertEquals(DownloadFileKind.File, downloadFileKind(""))
    }

    @Test
    fun `live part percents win over durable fractions`() {
        assertEquals(
            listOf(0.5f, 1f),
            downloadCardPartFractions(mapOf(1 to 1f, 0 to 0.5f), listOf(0.1f)),
        )
        assertEquals(
            listOf(0.25f, 0.75f),
            downloadCardPartFractions(emptyMap(), listOf(0.25f, 0.75f)),
        )
        assertTrue(downloadCardPartFractions(emptyMap(), emptyList()).isEmpty())
    }

    @Test
    fun `many parts bin down to a readable strip`() {
        val bins = downloadCardPartBins(List(128) { 1f })
        assertEquals(16, bins.size)
        assertTrue(bins.all { it == 1f })
        val half = downloadCardPartBins(List(32) { index -> if (index < 16) 1f else 0f })
        assertEquals(16, half.size)
        assertEquals(1f, half.first(), 0.001f)
        assertEquals(0f, half.last(), 0.001f)
        assertEquals(listOf(0.5f), downloadCardPartBins(listOf(0.5f)))
        assertTrue(downloadCardPartBins(emptyList()).isEmpty())
    }

    @Test
    fun `segment ticks follow the exact done over total`() {
        val ticks = downloadCardTickFractions(done = 386, total = 431)
        assertEquals(44, ticks.size)
        // 386/431 of 44 ticks is about 39.4 — tick 38 full, 40 empty.
        assertEquals(1f, ticks[38], 0.001f)
        assertEquals(0f, ticks[40], 0.001f)
        assertTrue(downloadCardTickFractions(0, 0).isEmpty())
        assertTrue(downloadCardTickFractions(10, 10).all { it == 1f })
    }

    @Test
    fun `host extraction is display-only and safe`() {
        assertEquals("cdn.example.com", downloadCardHost("https://CDN.Example.com/a/b.mp4?x=1"))
        assertEquals("", downloadCardHost("not a url"))
        assertEquals("", downloadCardHost(""))
    }

    @Test
    fun `done date reads today yesterday or the calendar date`() {
        val zone = TimeZone.getTimeZone("Asia/Karachi")
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            Calendar.getInstance(zone).apply {
                set(year, month - 1, day, hour, minute, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        val now = at(2026, 12, 12, 15, 0)
        assertEquals("Today, 9:41 AM", downloadCardDoneDateText(at(2026, 12, 12, 9, 41), now, zone))
        assertEquals(
            "Yesterday, 9:41 AM",
            downloadCardDoneDateText(at(2026, 12, 11, 9, 41), now, zone),
        )
        assertEquals(
            "3 Dec, 9:41 AM",
            downloadCardDoneDateText(at(2026, 12, 3, 9, 41), now, zone),
        )
        assertEquals(
            "3 Dec 2025, 9:41 AM",
            downloadCardDoneDateText(at(2025, 12, 3, 9, 41), now, zone),
        )
        assertNull(downloadCardDoneDateText(0L, now, zone))
    }
}
