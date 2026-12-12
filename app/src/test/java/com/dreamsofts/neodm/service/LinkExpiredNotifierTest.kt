package com.dreamsofts.neodm.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PromotionSnapshot
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15): the batch launch
 * intent — one notification tap refreshes every expired download,
 * not just the first. Needs Robolectric: a real `Intent`
 * (putExtra / getLongArrayExtra) is an Android framework call,
 * unmocked in plain unit tests. The intent build / parse are
 * companion functions, so no notifier instance (no engine /
 * repository fakes) is needed here.
 */
@RunWith(RobolectricTestRunner::class)
class LinkExpiredNotifierTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun entity(id: Long) = DownloadEntity(
        id = id,
        url = "https://cdn.example.com/old/file-$id.zip",
        fileName = "file-$id.zip",
        referrer = "https://example.com/page-$id",
        userAgent = "NeoDM-test",
        totalBytes = 4096,
        destination = "Download",
        partPath = "/tmp/file-$id.zip.part",
        createdAt = 1000,
        updatedAt = 1000,
        status = DownloadStatus.REFRESHING_LINK,
    )

    @Test
    fun `batch intent carries every id plus the first item as the legacy single`() {
        val intent = LinkExpiredNotifier.batchIntent(context, listOf(entity(7), entity(8), entity(9)))
        assertEquals(LinkExpiredNotifier.ACTION_LINK_EXPIRED, intent.action)
        assertEquals(listOf(7L, 8L, 9L), LinkExpiredNotifier.parseBatch(intent))
        // The legacy single extras still carry the first item, so
        // the single reader works on a batch intent.
        assertEquals(7L, intent.getLongExtra(LinkExpiredNotifier.EXTRA_DOWNLOAD_ID, -1L))
        assertEquals("https://example.com/page-7", intent.getStringExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL))
    }

    @Test
    fun `parseBatch falls back to the single id`() {
        val single = Intent().apply {
            putExtra(LinkExpiredNotifier.EXTRA_DOWNLOAD_ID, 42L)
            putExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL, "https://example.com/page-42")
        }
        assertEquals(listOf(42L), LinkExpiredNotifier.parseBatch(single))
    }

    @Test
    fun `parseBatch is empty with neither extra`() {
        assertTrue(LinkExpiredNotifier.parseBatch(Intent()).isEmpty())
    }

    @Test
    fun `batch intent for a single download is the same shape as the old single`() {
        val intent = LinkExpiredNotifier.batchIntent(context, listOf(entity(7)))
        assertEquals(listOf(7L), LinkExpiredNotifier.parseBatch(intent))
        assertEquals(7L, intent.getLongExtra(LinkExpiredNotifier.EXTRA_DOWNLOAD_ID, -1L))
        assertEquals("https://example.com/page-7", intent.getStringExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL))
    }

    @Test
    fun `batch intent for no downloads carries an empty array`() {
        val intent = LinkExpiredNotifier.batchIntent(context, emptyList())
        assertEquals(LinkExpiredNotifier.ACTION_LINK_EXPIRED, intent.action)
        assertTrue(LinkExpiredNotifier.parseBatch(intent).isEmpty())
        assertNull(intent.getStringExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL))
    }

    // Spec 025 §4/§9 (re-audit R-6, 2026-12-03): notifyBatch itself —
    // the batch notification is the only way the user learns links
    // expired, so the post path (not just the intent shape) is pinned
    // here. Needs Robolectric: NotificationManager + PendingIntent
    // are framework calls. The notifier is built directly (no
    // start() — that arm observes the engine, which notifyBatch
    // never touches).

    /** Minimal [DownloadRepository]: rows only, by id. */
    private class FakeDownloadRepository(rows: List<DownloadEntity>) : DownloadRepository {
        private val byId = rows.associateBy { it.id }.toMutableMap()

        override fun observe(id: Long): Flow<DownloadEntity?> = error("not used by notifyBatch tests")
        override suspend fun get(id: Long): DownloadEntity? = byId[id]
        override fun observeAll(): Flow<List<DownloadEntity>> = error("not used by notifyBatch tests")
        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = error("not used by notifyBatch tests")

        override suspend fun getBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): List<DownloadEntity> = error("not used by notifyBatch tests")

        override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
            error("not used by notifyBatch tests")

        override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            error("not used by notifyBatch tests")

        override suspend fun getPartPaths(): Set<String> = error("not used by notifyBatch tests")
        override suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            error("not used by notifyBatch tests")

        override suspend fun getByQueueAndStatuses(
            queueId: Long?,
            statuses: List<DownloadStatus>,
        ): List<DownloadEntity> = error("not used by notifyBatch tests")

        override suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot =
            error("not used by notifyBatch tests")

        override suspend fun insert(download: DownloadEntity): Long = error("not used by notifyBatch tests")
        override suspend fun update(download: DownloadEntity) = error("not used by notifyBatch tests")
        override suspend fun getResumeRecord(downloadId: Long): ResumeRecord? =
            error("not used by notifyBatch tests")

        override suspend fun upsertResumeRecord(record: ResumeRecord) = error("not used by notifyBatch tests")
        override suspend fun deleteResumeRecord(downloadId: Long) = error("not used by notifyBatch tests")

        // Gate fix 2026-12-12 (B11 gate — B10 ripple): B10 added
        // setDownloadedBytes to the interface; this fake was never
        // compiled by the B10 gate (assembleDebug skips test
        // sources). Same stub shape as the rest of this fake.
        override suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long) =
            error("not used by notifyBatch tests")
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
            error("not used by notifyBatch tests")

        override suspend fun upsertSchedule(entity: DownloadScheduleEntity) =
            error("not used by notifyBatch tests")

        override suspend fun deleteSchedule(downloadId: Long) = error("not used by notifyBatch tests")
        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> =
            error("not used by notifyBatch tests")

        override suspend fun clearRetriedInSession() = error("not used by notifyBatch tests")
        override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? =
            error("not used by notifyBatch tests")

        override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) =
            error("not used by notifyBatch tests")

        override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) =
            error("not used by notifyBatch tests")

        override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) =
            error("not used by notifyBatch tests")

        override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) =
            error("not used by notifyBatch tests")

        override suspend fun insertSegment(segment: SegmentEntity): Long =
            error("not used by notifyBatch tests")

        override suspend fun getSegments(downloadId: Long): List<SegmentEntity> =
            error("not used by notifyBatch tests")

        override suspend fun updateSegment(segment: SegmentEntity) = error("not used by notifyBatch tests")
        override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) =
            error("not used by notifyBatch tests")

        override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) =
            error("not used by notifyBatch tests")

        override suspend fun splitSegment(
            downloadId: Long,
            victimId: Long,
            splitPoint: Long,
            newSegmentIndex: Int,
            now: Long,
        ): Long? = error("not used by notifyBatch tests")

        override suspend fun completeSegment(
            downloadId: Long,
            segmentId: Long,
            downloadedBytes: Long,
            now: Long,
        ) = error("not used by notifyBatch tests")

        override suspend fun replaceSegments(
            downloadId: Long,
            segments: List<SegmentEntity>,
            now: Long,
        ) = error("not used by notifyBatch tests")

        override suspend fun delete(id: Long) = error("not used by notifyBatch tests")
    }

    /** `notifyBatch` never touches the engine — every call fails loudly if it ever does. */
    private class FakeDownloadEngine : DownloadEngine {
        override suspend fun enqueue(request: EnqueueRequest): Long = error("not used by notifyBatch tests")
        override suspend fun probe(
            url: String,
            proxyOverride: ProxyOverride?,
            ftpCredentialRef: CredentialRef?,
        ): ProbeResult = error("not used by notifyBatch tests")

        override suspend fun pause(id: Long) = error("not used by notifyBatch tests")
        override suspend fun resume(id: Long) = error("not used by notifyBatch tests")
        override suspend fun cancel(id: Long) = error("not used by notifyBatch tests")
        override suspend fun forceStart(id: Long) = error("not used by notifyBatch tests")
        override suspend fun removeLeftoverParts(): Int = error("not used by notifyBatch tests")
        override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) =
            error("not used by notifyBatch tests")

        override suspend fun resumeIfSpaceAvailable() = error("not used by notifyBatch tests")
        override suspend fun restartModule() = error("not used by notifyBatch tests")
        override suspend fun awaitReady() = error("not used by notifyBatch tests")
        override fun observe(id: Long): Flow<DownloadEvent> = emptyFlow()
        override fun observeAll(): Flow<List<DownloadSummary>> = emptyFlow()
    }

    /**
     * A notifier over [rows] with POST_NOTIFICATIONS granted. The
     * test SDK is 35 (robolectric.properties), so the permission gate
     * in [LinkExpiredNotifier] runs — the grant goes through
     * UiAutomation, the same path `DownloadNotificationsTest` uses
     * (its constructor registers a receiver, which needs the real
     * package name; the wrapper reports it here too).
     */
    private fun newNotifier(rows: List<DownloadEntity>): Pair<LinkExpiredNotifier, NotificationManager> {
        val wrapped = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getPackageName(): String = "com.dreamsofts.neodm"
            override fun getApplicationContext(): Context = this
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            "com.dreamsofts.neodm",
            Manifest.permission.POST_NOTIFICATIONS,
        )
        val notifier = LinkExpiredNotifier(wrapped, FakeDownloadEngine(), FakeDownloadRepository(rows))
        return notifier to wrapped.getSystemService(NotificationManager::class.java)!!
    }

    private fun titleOf(notification: Notification): String? =
        notification.extras.getString(Notification.EXTRA_TITLE)

    private fun textOf(notification: Notification): String? =
        notification.extras.getString(Notification.EXTRA_TEXT)

    @Test
    fun `notifyBatch posts one notification for a batch of expired links`() = runTest {
        val (notifier, manager) = newNotifier(listOf(entity(7), entity(8), entity(9)))
        notifier.notifyBatch(listOf(7L, 8L, 9L))
        val shadow = shadowOf(manager)
        assertEquals("one batch notification, not one per expiry", 1, shadow.allNotifications.size)
        val posted = shadow.getNotification(7)
        assertNotNull("the batch notification id is the first download id", posted)
        assertEquals("3 links expired", titleOf(posted!!))
        assertEquals("Tap to refresh", textOf(posted))
        // The tap opens a referer tab per expired download: the
        // intent carries every id, with the first as the legacy single.
        val tapped = shadowOf(posted.contentIntent).savedIntent
        assertEquals(listOf(7L, 8L, 9L), LinkExpiredNotifier.parseBatch(tapped))
        assertEquals(7L, tapped.getLongExtra(LinkExpiredNotifier.EXTRA_DOWNLOAD_ID, -1L))
        assertEquals("https://example.com/page-7", tapped.getStringExtra(LinkExpiredNotifier.EXTRA_REFERRER_URL))
    }

    @Test
    fun `notifyBatch for a single expired link posts the single notification`() = runTest {
        val (notifier, manager) = newNotifier(listOf(entity(7)))
        notifier.notifyBatch(listOf(7L))
        val shadow = shadowOf(manager)
        assertEquals(1, shadow.allNotifications.size)
        val posted = shadow.getNotification(7)
        assertNotNull(posted)
        assertEquals("file-7.zip", titleOf(posted!!))
        assertEquals("Link expired — tap to refresh", textOf(posted))
        val tapped = shadowOf(posted.contentIntent).savedIntent
        assertEquals(listOf(7L), LinkExpiredNotifier.parseBatch(tapped))
    }

    @Test
    fun `notifyBatch skips rows that are not refreshing their link`() = runTest {
        val (notifier, manager) = newNotifier(
            listOf(entity(7), entity(8).copy(status = DownloadStatus.COMPLETED)),
        )
        notifier.notifyBatch(listOf(7L, 8L))
        val shadow = shadowOf(manager)
        assertEquals("only the expired link is notified", 1, shadow.allNotifications.size)
        assertNotNull(shadow.getNotification(7))
        assertNull("no notification for the finished row", shadow.getNotification(8))
    }

    @Test
    fun `notifyBatch posts nothing for unknown ids or an empty batch`() = runTest {
        val (notifier, manager) = newNotifier(listOf(entity(7)))
        notifier.notifyBatch(listOf(999L))
        notifier.notifyBatch(emptyList())
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun `notifyBatch dedups - a second call for the same expiry posts nothing`() = runTest {
        val (notifier, manager) = newNotifier(listOf(entity(7), entity(8)))
        notifier.notifyBatch(listOf(7L, 8L))
        notifier.notifyBatch(listOf(7L, 8L))
        val shadow = shadowOf(manager)
        assertEquals("the second call posts nothing new", 1, shadow.allNotifications.size)
        assertNotNull(shadow.getNotification(7))
        assertNull(shadow.getNotification(8))
    }
}
