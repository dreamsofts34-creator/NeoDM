package com.dreamsofts.neodm.downloads

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.downloads.ui.DownloadDetailScreen
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 3.3.1 detail-screen tests (T025, SC-3.3.1). Robolectric UI tests in
 * `src/test` (JVM) — the fake engine emits `Progress` with 8
 * `segmentRanges`; the fake repository holds the durable row. The actions
 * are recording lambdas: the screen takes callbacks wired by the caller
 * through `DownloadCommands` (T026), so the test never needs a command
 * fake. Needs the Robolectric + compose-ui-test deps (lane A T002/T010).
 */
@RunWith(RobolectricTestRunner::class)
// Gate fix 2026-11-28 (round 8): h1000dp — h2000dp (round 7,
// attempt 2) changed nothing, so the qualifier-height theory is
// DEAD; h1000dp is kept only because the List class needs it.
@Config(qualifiers = "w360dp-h1000dp")
class DownloadDetailTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private val id = 1L
    private val events = MutableSharedFlow<DownloadEvent>(replay = 1)
    private val rows = MutableStateFlow<Map<Long, DownloadEntity>>(emptyMap())
    private val pausedCalls = mutableListOf<Long>()
    private val resumedCalls = mutableListOf<Long>()
    private val removedCalls = mutableListOf<Long>()
    private val retriedCalls = mutableListOf<Long>()

    private val engine = object : DownloadEngine {
        override suspend fun enqueue(request: EnqueueRequest): Long = id
        override suspend fun probe(
            url: String,
            proxyOverride: ProxyOverride?,
            ftpCredentialRef: CredentialRef?,
        ): ProbeResult =
            throw UnsupportedOperationException("probe is not used by the detail screen")
        override suspend fun pause(id: Long) {}
        override suspend fun resume(id: Long) {}
        override suspend fun cancel(id: Long) {}
        override suspend fun forceStart(id: Long) {}
        override suspend fun removeLeftoverParts(): Int = 0
        override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) {}
        override suspend fun resumeIfSpaceAvailable() {}
        override suspend fun restartModule() {}
        override suspend fun awaitReady() = Unit
        override fun observe(id: Long): Flow<DownloadEvent> = events
        override fun observeAll(): Flow<List<DownloadSummary>> = emptyFlow()
    }

    private val repository = object : DownloadRepository {
        override fun observe(id: Long): Flow<DownloadEntity?> = rows.map { it[id] }
        override suspend fun get(id: Long): DownloadEntity? = rows.value[id]
        override fun observeAll(): Flow<List<DownloadEntity>> = rows.map { it.values.toList() }
        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = rows.map {
            BranchQueryBuilder.applyInMemory(it.values.toList(), statuses, sort, groupByQueue, reversed)
        }
        override suspend fun getBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): List<DownloadEntity> =
            BranchQueryBuilder.applyInMemory(rows.value.values.toList(), statuses, sort, groupByQueue, reversed)
        override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
            rows.value.values.filter { it.status == status }
        override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            rows.value.values.filter { it.status in statuses }
        override suspend fun getPartPaths(): Set<String> =
            rows.value.values.map { it.partPath }.toSet()
        override suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            rows.value.values.filter { it.status in statuses }
        override suspend fun getByQueueAndStatuses(
            queueId: Long?,
            statuses: List<DownloadStatus>,
        ): List<DownloadEntity> =
            rows.value.values.filter { it.queueId == queueId && it.status in statuses }
        override suspend fun insert(download: DownloadEntity): Long {
            rows.value = rows.value + (download.id to download)
            return download.id
        }
        override suspend fun update(download: DownloadEntity) {
            rows.value = rows.value + (download.id to download)
        }
        // Spec 025 G2 (§26): UI-level fake — resume records are an
        // engine concern; the detail screen never reads them.
        override suspend fun clearRetriedInSession() {}
        override suspend fun getResumeRecord(downloadId: Long): ResumeRecord? = null
        override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? = null
        override suspend fun upsertResumeRecord(record: ResumeRecord) {}
        override suspend fun deleteResumeRecord(downloadId: Long) {}
        // Spec 025 UX-15: the detail screen never reads schedules.
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? = null
        override suspend fun upsertSchedule(entity: DownloadScheduleEntity) {}
        override suspend fun deleteSchedule(downloadId: Long) {}
        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = emptyFlow()
        override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) {}
        override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) {}
        // Full-suite gate (2026-12-12): the B10 DONE-bytes persist
        // added this single-column write to the interface; the
        // detail screen never reads it, so the fake is a no-op
        // like its setStatus/setPriority siblings.
        override suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long) {}
        override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) {}
        override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) {}
        override suspend fun insertSegment(segment: SegmentEntity): Long = 0
        override suspend fun getSegments(downloadId: Long): List<SegmentEntity> = emptyList()
        override suspend fun updateSegment(segment: SegmentEntity) {}
        override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {}
        override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) {}
        override suspend fun splitSegment(
            downloadId: Long,
            victimId: Long,
            splitPoint: Long,
            newSegmentIndex: Int,
            now: Long,
        ): Long? = null
        override suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {}
        override suspend fun replaceSegments(downloadId: Long, segments: List<SegmentEntity>, now: Long) {}
        override suspend fun delete(id: Long) {
            rows.value = rows.value - id
        }
        override suspend fun getPromotionSnapshot(queueId: Long?) =
            com.dreamsofts.neodm.data.PromotionSnapshot(emptyList(), 0)
    }

    private fun seedRow(
        status: DownloadStatus = DownloadStatus.RUNNING,
        downloadedBytes: Long = 0L,
        totalBytes: Long? = 8L * 1024 * 1024,
        errorReason: String? = null,
        // Build 14 phone verdict, improvements 1+2: the row's
        // probe-time range support + transfer kind. Defaults are
        // the entity defaults (no ranges, RANGE).
        acceptRanges: Boolean = false,
        transferKind: TransferKind = TransferKind.RANGE,
    ) {
        rows.value = mapOf(
            id to DownloadEntity(
                id = id,
                url = "https://example.com/file.bin",
                fileName = "file.bin",
                partPath = "/tmp/file.bin.part",
                totalBytes = totalBytes,
                downloadedBytes = downloadedBytes,
                status = status,
                errorReason = errorReason,
                expectedHash = "a".repeat(64),
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
                acceptRanges = acceptRanges,
                transferKind = transferKind,
            ),
        )
    }

    private fun setContent() {
        composeRule.setContent {
            MaterialTheme {
                DownloadDetailScreen(
                    downloadId = id,
                    rowFlow = repository.observe(id),
                    eventFlow = engine.observe(id),
                    onPause = { pausedCalls.add(id) },
                    onResume = { resumedCalls.add(id) },
                    onRemove = { removedCalls.add(id) },
                    onRetry = { retriedCalls.add(id) },
                    onBack = {},
                )
            }
        }
        // Gate fix 2026-11-28 (round 7): pump the clock past one
        // recomposition settle (round 6: kills the ~16 s first-fetch
        // idle wait; timing/settle is solved, display is not timing).
        composeRule.mainClock.advanceTimeBy(1000)
    }

    @Test
    fun `eight-connection download shows eight live segments`() {
        seedRow(downloadedBytes = 2L * 1024 * 1024)
        val ranges = (0 until 8).map { i ->
            (i * 1L * 1024 * 1024) to ((i + 1) * 1L * 1024 * 1024)
        }
        events.tryEmit(
            DownloadEvent.Progress(
                downloadedBytes = 2L * 1024 * 1024,
                totalBytes = 8L * 1024 * 1024,
                bytesPerSecond = 1L * 1024 * 1024,
                segmentCount = 8,
                segmentRanges = ranges,
            ),
        )
        setContent()
        // Gate fix 2026-11-28 (round 7): probe with useUnmergedTree —
        // the SegmentMap Column carries its own .semantics
        // { contentDescription }, the merge suspect for these nodes
        // (same mechanism as the list row's segments-4 bar, round 6).
        // Non-weakening: assertIsDisplayed is kept.
        composeRule.onNodeWithContentDescription(
            "Segment map, 2.0 MiB of 8.0 MiB downloaded",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNodeWithText("0 B–1.0 MiB", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("7.0 MiB–8.0 MiB", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("2.0 MiB / 8.0 MiB (25%)", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `unknown length shows bytes only, no percentage`() {
        seedRow(totalBytes = null, downloadedBytes = 5_000L)
        events.tryEmit(
            DownloadEvent.Progress(
                downloadedBytes = 5_000L,
                totalBytes = null,
                bytesPerSecond = 1_000L,
            ),
        )
        setContent()
        composeRule.onNodeWithText("4.9 KiB downloaded", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("%", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("ETA", substring = true).assertCountEquals(0)
    }

    @Test
    fun `paused row shows PAUSED with the durable offset`() {
        // Unknown total here so the durable offset reads as bytes only.
        // Resumable: the "Resume" here must be the action button only
        // (a non-resumable row also shows a "Resume: No" details row).
        seedRow(status = DownloadStatus.PAUSED, downloadedBytes = 123_456L, totalBytes = null, acceptRanges = true)
        setContent()
        composeRule.onNodeWithText("PAUSED").assertIsDisplayed()
        composeRule.onNodeWithText("120.6 KiB downloaded", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Resume").assertIsDisplayed()
    }

    @Test
    fun `non-resumable row shows Resume No in the details (build 14 verdict improvement 1)`() {
        // RUNNING so there is no Resume action button — the only
        // "Resume" node is the details row, like 1DM's
        // "Link (Resume: No)".
        seedRow(acceptRanges = false)
        setContent()
        composeRule.onNodeWithText("Resume").assertIsDisplayed()
        composeRule.onNodeWithText("No").assertIsDisplayed()
    }

    @Test
    fun `resumable row shows no Resume details row`() {
        seedRow(acceptRanges = true)
        setContent()
        composeRule.onAllNodesWithText("No").assertCountEquals(0)
    }

    @Test
    fun `single-threaded row with no live ranges shows one straight bar (build 14 verdict improvement 2)`() {
        seedRow(acceptRanges = false, transferKind = TransferKind.STREAM)
        setContent()
        composeRule.onNodeWithTag("segment-map-bar", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("segment-map-segment-0", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `parallel row with no live ranges keeps the eight-bar map`() {
        seedRow(acceptRanges = true, transferKind = TransferKind.RANGE)
        setContent()
        composeRule.onNodeWithTag("segment-map-segment-0", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("segment-map-segment-7", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("segment-map-bar", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `failed row shows Retry and Remove, and Retry calls onRetry`() {
        // E2E run 3 (F09d): a FAILED row was a dead end — no action at
        // all (Resume only for PAUSED, Remove hidden for FAILED). The
        // detail screen must offer Retry (B21: resumes the same row) + Remove.
        seedRow(
            status = DownloadStatus.FAILED,
            downloadedBytes = 0L,
            totalBytes = null,
            errorReason = "NETWORK_ERROR",
        )
        setContent()
        composeRule.onNodeWithText("FAILED").assertIsDisplayed()
        composeRule.onNodeWithText("NETWORK_ERROR").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
        composeRule.onNodeWithText("Remove").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").performClick()
        assertEquals(listOf(id), retriedCalls)
        composeRule.onNodeWithText("Remove").performClick()
        assertEquals(listOf(id), removedCalls)
    }
}
