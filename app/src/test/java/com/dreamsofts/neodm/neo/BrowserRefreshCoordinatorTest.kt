package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.CapturedDownload
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SourceType
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 Batch G1 (§10): the refresh coordinator — the referer
 * tab opened with the DownloadInfo attached, the capture routing,
 * and the session lifecycle (auto vs manual, cancel, tab closed).
 *
 * The coordinator is the seam between the engine's `LinkRefresher`
 * (auto — the row parked, awaiting the capture) and the hand-off
 * (manual — the user tapped "Refresh link", the editor opens
 * pre-filled when the capture arrives). A blocked capture never
 * reaches the engine: the hand-off calls [cancelSession] instead
 * of [onCapture].
 */
class BrowserRefreshCoordinatorTest {

    private fun entity(id: Long = 7) = DownloadEntity(
        id = id,
        url = "https://cdn.example.com/old/file.zip",
        fileName = "file.zip",
        referrer = "https://example.com/page",
        userAgent = "NeoDM-test",
        totalBytes = 4096,
        destination = "Download",
        partPath = "/tmp/file.zip.part",
        createdAt = 1000,
        updatedAt = 1000,
        status = DownloadStatus.FAILED,
        errorReason = "LINK_EXPIRED",
    )

    @Test
    fun attachmentForKeepsOldFileNameFolderAndReferer() {
        val coordinator = BrowserRefreshCoordinator()
        val info = coordinator.attachmentFor(entity())
        assertEquals("https://cdn.example.com/old/file.zip", info.url)
        assertEquals("file.zip", info.fileName)
        assertEquals("Download", info.folder)
        assertEquals("https://example.com/page", info.referer)
        assertEquals(7L, info.refreshDownloadId)
    }

    @Test
    fun attachmentForMarksAServiceWorkerServedRow() {
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
        // attachment describes the OLD download — its SW flag is
        // the old row's source. No live Prepared exists when the
        // tab opens, so preparedId stays null (the hand-off
        // attaches the live Prepared at capture time).
        val coordinator = BrowserRefreshCoordinator()
        val sw = coordinator.attachmentFor(entity().copy(sourceType = SourceType.SERVICE_WORKER))
        assertTrue(sw.isServiceWorker)
        assertNull(sw.preparedId)
        val plain = coordinator.attachmentFor(entity())
        assertFalse(plain.isServiceWorker)
        assertNull(plain.preparedId)
    }

    @Test
    fun manualSessionPeeksAndCaptureConsumesIt() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        val tabId = coordinator.openRefreshTabManually(entity())
        assertEquals("tab-1", tabId)
        val session = coordinator.sessionForTab("tab-1")
        assertEquals(7L, session?.downloadId)
        assertEquals(false, session?.auto)
        val consumed = coordinator.onCapture(
            "tab-1",
            CapturedDownload("https://cdn.example.com/new/file.zip"),
        )
        assertEquals(7L, consumed?.downloadId)
        assertNull(coordinator.sessionForTab("tab-1"))
    }

    @Test
    fun sessionForTabReturnsNullForNormalTab() {
        assertNull(BrowserRefreshCoordinator().sessionForTab("tab-9"))
    }

    @Test
    fun sessionForUrlFindsSessionOnAnotherTab() = runTest {
        // CI-fix-31 (F12-P0): the refresh tab's listener can fire
        // before its tab switch lands, so the hand-off's tab lookup
        // misses — the URL lookup is the fallback that still routes
        // the capture to the session (run 5: the refresh tab loaded
        // the file URL in the background and the editor re-opened).
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-9" }
        coordinator.openRefreshTabManually(entity())
        val session = coordinator.sessionForUrl("https://cdn.example.com/old/file.zip")
        assertEquals(7L, session?.downloadId)
        assertEquals("tab-9", session?.tabId)
    }

    @Test
    fun sessionForUrlReturnsNullForUnknownUrl() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-9" }
        coordinator.openRefreshTabManually(entity())
        assertNull(coordinator.sessionForUrl("https://cdn.example.com/other/file.zip"))
        assertNull(coordinator.sessionForUrl("https://example.com/page"))
    }

    @Test
    fun sessionForUrlMatchesAttachmentUrlNotReferer() = runTest {
        // The attachment URL is the OLD row's URL; the referer page
        // is a different URL. A capture for the referer must NOT
        // match the session — only the file URL itself does.
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-9" }
        coordinator.openRefreshTabManually(entity())
        assertNull(coordinator.sessionForUrl("https://example.com/page"))
    }

    @Test
    fun openRefreshTabManuallyReturnsNullWhenTabCannotOpen() = runTest {
        assertNull(BrowserRefreshCoordinator().openRefreshTabManually(entity()))
    }

    @Test
    fun autoRefreshReturnsRefreshedLinkOnCapture() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        val deferred = async { coordinator.refresh(entity()) }
        advanceUntilIdle()
        val session = coordinator.sessionForTab("tab-1")
        assertEquals(true, session?.auto)
        coordinator.onCapture(
            "tab-1",
            CapturedDownload("https://cdn.example.com/new/file.zip", contentLength = 1234),
        )
        val refreshed = deferred.await()
        assertEquals("https://cdn.example.com/new/file.zip", refreshed?.url)
        assertEquals("file.zip", refreshed?.fileName)
        assertEquals(1234L, refreshed?.totalBytes)
        assertNull(coordinator.sessionForTab("tab-1"))
    }

    @Test
    fun cancelSessionEndsAutoRefreshWithNull() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        val deferred = async { coordinator.refresh(entity()) }
        advanceUntilIdle()
        coordinator.cancelSession("tab-1")
        assertNull(deferred.await())
        assertNull(coordinator.sessionForTab("tab-1"))
    }

    @Test
    fun tabClosedEndsAutoRefreshWithNull() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        val deferred = async { coordinator.refresh(entity()) }
        advanceUntilIdle()
        coordinator.onTabClosed("tab-1")
        assertNull(deferred.await())
    }

    @Test
    fun refreshClosesTheRefreshTabWhenTheTabClosesWithNoCapture() = runTest {
        // Build-13 phone verdict (2026-12-11): every refresh opened a
        // new visible tab and the dead ones stayed open (tabs 4, 6, 10
        // piled up to 10) — the coordinator never closed a tab that
        // ended with no capture. The finally closes it, so the
        // pile-up cannot recur.
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        val closed = mutableListOf<String>()
        coordinator.closeRefreshTab = { closed.add(it) }
        val deferred = async { coordinator.refresh(entity()) }
        advanceUntilIdle()
        coordinator.onTabClosed("tab-1")
        assertNull(deferred.await())
        assertEquals(listOf("tab-1"), closed)
    }

    @Test
    fun refreshDoesNotCloseTheTabWhenACaptureArrives() = runTest {
        // A capture is never closed here: the hand-off closes a plain
        // capture's tab, and a worker-served capture keeps its tab
        // until the drain ends — closing here would kill the stream.
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        val closed = mutableListOf<String>()
        coordinator.closeRefreshTab = { closed.add(it) }
        val deferred = async { coordinator.refresh(entity()) }
        advanceUntilIdle()
        coordinator.onCapture(
            "tab-1",
            CapturedDownload("https://cdn.example.com/new/file.zip", contentLength = 1234),
        )
        assertEquals("https://cdn.example.com/new/file.zip", deferred.await()?.url)
        assertTrue("a capture must not close its tab here", closed.isEmpty())
    }

    @Test
    fun refreshReturnsNullWhenTabCannotOpen() = runTest {
        assertNull(BrowserRefreshCoordinator().refresh(entity()))
    }

    // ---- Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15) ----

    @Test
    fun batchOpenerOpensOneTabPerDownloadWithItsOwnManualSession() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        var n = 0
        coordinator.openReferrerPage = { _, _ -> "tab-${++n}" }
        val tabs = coordinator.openRefreshTabsForBatch(listOf(entity(7), entity(8), entity(9)))
        assertEquals(listOf("tab-1", "tab-2", "tab-3"), tabs)
        assertEquals(7L, coordinator.sessionForTab("tab-1")?.downloadId)
        assertEquals(8L, coordinator.sessionForTab("tab-2")?.downloadId)
        assertEquals(9L, coordinator.sessionForTab("tab-3")?.downloadId)
        assertEquals(false, coordinator.sessionForTab("tab-1")?.auto)
        assertEquals(false, coordinator.sessionForTab("tab-2")?.auto)
        assertEquals(false, coordinator.sessionForTab("tab-3")?.auto)
    }

    @Test
    fun batchOpenerKeepsPositionsAlignedWhenATabCannotOpen() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        var n = 0
        coordinator.openReferrerPage = { _, _ ->
            n++
            // The second download's referer tab cannot open.
            if (n == 2) null else "tab-$n"
        }
        val tabs = coordinator.openRefreshTabsForBatch(listOf(entity(7), entity(8), entity(9)))
        assertEquals(listOf("tab-1", null, "tab-3"), tabs)
        assertEquals(7L, coordinator.sessionForTab("tab-1")?.downloadId)
        assertNull(coordinator.sessionForTab("tab-2"))
        assertEquals(9L, coordinator.sessionForTab("tab-3")?.downloadId)
    }

    @Test
    fun batchOpenerWithNoDownloadsOpensNothing() = runTest {
        val coordinator = BrowserRefreshCoordinator()
        coordinator.openReferrerPage = { _, _ -> "tab-1" }
        assertEquals(emptyList<String?>(), coordinator.openRefreshTabsForBatch(emptyList()))
    }
}
