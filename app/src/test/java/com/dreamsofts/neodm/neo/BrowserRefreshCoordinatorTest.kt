package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.CapturedDownload
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun manualSessionPeeksAndCaptureConsumesIt() {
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
    fun openRefreshTabManuallyReturnsNullWhenTabCannotOpen() {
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
    fun refreshReturnsNullWhenTabCannotOpen() = runTest {
        assertNull(BrowserRefreshCoordinator().refresh(entity()))
    }
}
