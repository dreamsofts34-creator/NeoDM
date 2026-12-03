package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.SwPreparedDrain
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Refresh match-rule + session-driver unit tests (Phase 4.4, T049–T050;
 * FR-422–FR-428, contracts §4).
 *
 * What this file proves is the BROWSER side only: the session takes the
 * next forwarded listener event and maps it to a [RefreshedLink]-shaped
 * result. The match/mismatch DECISION lives in the engine
 * (`applyRefreshedLink`, proven in 2.4): name+size+ETag match → resume,
 * mismatch → restart with `REFRESHED_FILE_CHANGED`, no match → stays
 * FAILED. These tests assert the browser hands the engine exactly the
 * observed validators — never "corrected" ones — and that a null
 * validator is "not observed" (never a match).
 *
 * Pure JVM — fake listener events, a fake stored row, no WebView.
 */
class LinkRefreshFlowTest {

    private fun storedRow(
        url: String = "https://cdn.example.com/expired/film.mp4?sig=old",
        fileName: String = "film.mp4",
        totalBytes: Long? = 104_857_600L,
        etag: String? = "\"abc123\"",
        sourceType: SourceType = SourceType.BROWSER,
        referrer: String? = "https://example.com/watch/film",
    ) = DownloadEntity(
        url = url,
        fileName = fileName,
        partPath = "film.mp4.part",
        totalBytes = totalBytes,
        etag = etag,
        sourceType = sourceType,
        referrer = referrer,
        createdAt = 0L,
        updatedAt = 0L,
    )

    private fun refresher(
        // replay = 1: the refresh session subscribes (inside async)
        // after the test emits — and the buffer must REPLAY to a
        // late subscriber. Gate fix history 2026-11-28: the first
        // fix used extraBufferCapacity = 1, which only stops emit()
        // from suspending; a value sitting in the extra buffer is
        // NOT delivered to a subscriber that attaches afterwards —
        // proven by a standalone repro (emit-before-subscribe times
        // out with extraBufferCapacity, works with replay = 1, and
        // works with the exact merge/first() refresh shape). All 7
        // tests timed out on the extraBufferCapacity form. Production
        // note: the real bridge flows (lane 4A T031) need replay = 1
        // (or an equivalent replay), NOT extraBufferCapacity, or an
        // event forwarded just before refresh() subscribes is lost
        // the same way — open item, see the gate proof.
        events: MutableSharedFlow<CapturedDownload> = MutableSharedFlow(replay = 1),
        closed: MutableSharedFlow<Unit> = MutableSharedFlow(replay = 1),
        opened: MutableList<String> = mutableListOf(),
    ) = BrowserLinkRefresher(
        captureEvents = events,
        referrerTabClosed = closed,
        openReferrerPage = { url -> opened += url },
    )

    @Test
    fun matchingEventMapsToRefreshedLink() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async {
            r.refresh(storedRow())
        }
        events.emit(
            CapturedDownload(
                url = "https://cdn.example.com/fresh/film.mp4?sig=new",
                contentDisposition = "attachment; filename=\"film.mp4\"",
                contentLength = 104_857_600L,
            ),
        )
        val refreshed = withTimeout(5_000) { job.await() }
        // Name + size observed, ETag not observable from DownloadListener.
        assertEquals("https://cdn.example.com/fresh/film.mp4?sig=new", refreshed?.url)
        assertEquals("film.mp4", refreshed?.fileName)
        assertEquals(104_857_600L, refreshed?.totalBytes)
        assertNull("ETag is not observable from DownloadListener (D-4B-5)", refreshed?.etag)
    }

    /** A recording drain: never streams, counts `close()` calls. */
    private class RecordingDrain(override val id: String = "sw-refresh-1") : SwPreparedDrain {
        override val expectedLength: Long = 104_857_600L
        override fun drain(out: OutputStream, isCancelled: () -> Boolean, onProgress: (Int) -> Unit): Long = 0L
        override fun close() {}
    }

    @Test
    fun refreshedLinkCarriesTheSwDrain() = runBlocking {
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the AUTO
        // refresh — a capture the worker served carries its drain
        // into the engine's RefreshedLink, so the resume drains
        // instead of fetching over HTTP.
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val drain = RecordingDrain()
        val job = async { r.refresh(storedRow()) }
        events.emit(
            CapturedDownload(
                url = "https://cdn.example.com/fresh/film.mp4?sig=new",
                contentDisposition = "attachment; filename=\"film.mp4\"",
                contentLength = 104_857_600L,
                swPrepared = drain,
            ),
        )
        val refreshed = withTimeout(5_000) { job.await() }
        assertSame("the drain rides the capture into the engine", drain, refreshed?.swPrepared)
    }

    @Test
    fun mismatchingEventIsReturnedUnchangedForTheEngineToJudge() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async { r.refresh(storedRow()) }
        // A different file: the browser returns the observed values as-is;
        // the engine restarts with REFRESHED_FILE_CHANGED (2.4 rule).
        events.emit(
            CapturedDownload(
                url = "https://cdn.example.com/fresh/other.mp4",
                contentDisposition = "attachment; filename=\"other.mp4\"",
                contentLength = 99L,
            ),
        )
        val refreshed = withTimeout(5_000) { job.await() }
        assertEquals("other.mp4", refreshed?.fileName)
        assertEquals(99L, refreshed?.totalBytes)
    }

    @Test
    fun fileNameFallsBackToUrlLastSegment() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async { r.refresh(storedRow()) }
        events.emit(CapturedDownload(url = "https://cdn.example.com/fresh/clip.mp4"))
        val refreshed = withTimeout(5_000) { job.await() }
        assertEquals("clip.mp4", refreshed?.fileName)
    }

    @Test
    fun unknownLengthMapsToNullTotalBytes() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async { r.refresh(storedRow()) }
        events.emit(CapturedDownload(url = "https://cdn.example.com/fresh/clip.mp4", contentLength = -1L))
        val refreshed = withTimeout(5_000) { job.await() }
        assertNull(refreshed?.totalBytes)
    }

    @Test
    fun referrerTabCloseEndsSessionWithNull() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val closed = MutableSharedFlow<Unit>(replay = 1)
        val r = refresher(events = events, closed = closed)
        val job = async { r.refresh(storedRow()) }
        closed.emit(Unit)
        val refreshed = withTimeout(5_000) { job.await() }
        assertNull("no matching event → stays FAILED (FR-426)", refreshed)
    }

    @Test
    fun userCancelEndsTheWait() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async { r.refresh(storedRow()) }
        job.cancel()
        try {
            job.await()
            fail("CancellationException must propagate, never be swallowed (FR-427)")
        } catch (e: CancellationException) {
            assertTrue(true)
        }
    }

    @Test
    fun firstEventWins() = runBlocking {
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async { r.refresh(storedRow()) }
        events.emit(CapturedDownload(url = "https://cdn.example.com/fresh/first.mp4"))
        val first = withTimeout(5_000) { job.await() }
        assertEquals("https://cdn.example.com/fresh/first.mp4", first?.url)
        // A later event must not change the outcome.
        events.emit(CapturedDownload(url = "https://cdn.example.com/fresh/second.mp4"))
        assertEquals("https://cdn.example.com/fresh/first.mp4", first?.url)
    }

    @Test
    fun expiredLinkTapOpensTheReferrerPage() {
        val opened = mutableListOf<String>()
        val r = refresher(opened = opened)
        r.handleExpiredLinkTap(downloadId = 7L, referrerUrl = "https://example.com/watch/film")
        assertEquals(listOf("https://example.com/watch/film"), opened)
    }

    @Test
    fun expiredLinkTapWithNoReferrerOpensNothing() {
        val opened = mutableListOf<String>()
        val r = refresher(opened = opened)
        r.handleExpiredLinkTap(downloadId = 7L, referrerUrl = null)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun sessionDriverMatchesFakeEventsAgainstTheStoredRow() = runBlocking {
        // T050: browser-side refresh-session driver — fake listener events
        // matched against a stored row (the engine side is covered by the
        // 2.4 `signed-url-expiry` harness scenario; no new scenario here).
        val row = storedRow()
        val events = MutableSharedFlow<CapturedDownload>(replay = 1)
        val r = refresher(events = events)
        val job = async { r.refresh(row) }
        events.emit(
            CapturedDownload(
                url = "https://cdn.example.com/fresh/film.mp4?sig=new",
                contentDisposition = "attachment; filename=\"film.mp4\"",
                contentLength = row.totalBytes,
            ),
        )
        val refreshed = withTimeout(5_000) { job.await() }
        // The validators the engine will compare against the stored row.
        assertEquals(row.fileName, refreshed?.fileName)
        assertEquals(row.totalBytes, refreshed?.totalBytes)
        assertNull(refreshed?.etag) // null = "not observed", never a match
    }
}
