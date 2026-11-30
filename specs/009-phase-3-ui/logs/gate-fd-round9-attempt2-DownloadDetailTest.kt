package com.dreamsofts.neodm.downloads

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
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
        override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) {}
        override suspend fun resumeIfSpaceAvailable() {}
        override suspend fun restartModule() {}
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
        ): Flow<List<DownloadEntity>> = rows.map {
            BranchQueryBuilder.applyInMemory(it.values.toList(), statuses, sort, groupByQueue)
        }
        override suspend fun getBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
        ): List<DownloadEntity> =
            BranchQueryBuilder.applyInMemory(rows.value.values.toList(), statuses, sort, groupByQueue)
        override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
            rows.value.values.filter { it.status == status }
        override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            rows.value.values.filter { it.status in statuses }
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
        override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) {}
        override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) {}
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
                expectedHash = "a".repeat(64),
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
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

    /**
     * Round 9 probe v4 (fails BY DESIGN — the message IS the data).
     * Probe v3 (attempt 1) paradox: the desc node was NOT FOUND at
     * ~1 s, and `waitUntil` (20 s) NEVER saw it — yet the
     * eight-connection test's plain single fetch FINDS it after
     * ~13 s ("is not displayed"). The early fetch + explicit
     * waitForIdle + waitUntil polling changed the flow somehow
     * (waitUntil's condition fetch may starve the recomposer: each
     * poll's waitForIdle waits for a frame that only advances when
     * waitUntil's loop iterates — circular). This probe replicates
     * the eight-connection flow EXACTLY (no explicit waitForIdle,
     * no early fetch, no waitUntil): setContent() then ONE unmerged
     * fetch of the desc node, recording fetch duration (clock +
     * wall) + boundsInRoot / boundsInWindow / isPlaced + the fetch
     * exception. Then the same for the progress text, and a
     * merged-tree fetch of desc.
     */
    @Test
    fun `round 9 probe v4 - desc bounds via eight-connection flow`() {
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
        val metrics = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>().resources.displayMetrics
        val descText = "Segment map, 2.0 MiB of 8.0 MiB downloaded"
        val clock0 = composeRule.mainClock.currentTime
        val wall0 = System.currentTimeMillis()
        var fetchErr: String? = null
        val desc = runCatching {
            composeRule.onNodeWithContentDescription(descText, useUnmergedTree = true)
                .fetchSemanticsNode("desc")
        }.onFailure { fetchErr = "${it::class.simpleName}: ${it.message?.take(200)}" }.getOrNull()
        val clock1 = composeRule.mainClock.currentTime
        val wall1 = System.currentTimeMillis()
        var mergedErr: String? = null
        val merged = runCatching {
            composeRule.onNodeWithContentDescription(descText)
                .fetchSemanticsNode("descM")
        }.onFailure { mergedErr = "${it::class.simpleName}: ${it.message?.take(200)}" }.getOrNull()
        var pctErr: String? = null
        val pct = runCatching {
            composeRule.onNodeWithText("2.0 MiB / 8.0 MiB (25%)", useUnmergedTree = true)
                .fetchSemanticsNode("pct")
        }.onFailure { pctErr = "${it::class.simpleName}: ${it.message?.take(200)}" }.getOrNull()
        throw AssertionError(
            "PROBEv4 density=${composeRule.density.density} " +
                "display=${metrics.widthPixels}x${metrics.heightPixels} " +
                "fetchClockMs=${clock1 - clock0} fetchWallMs=${wall1 - wall0} " +
                "descFound=${desc != null} fetchErr=$fetchErr " +
                "desc root=${desc?.boundsInRoot} win=${desc?.boundsInWindow} " +
                "placed=${desc?.layoutInfo?.isPlaced} " +
                "mergedFound=${merged != null} mergedErr=$mergedErr " +
                "pctFound=${pct != null} pctErr=$pctErr " +
                "pct root=${pct?.boundsInRoot} win=${pct?.boundsInWindow} " +
                "placed=${pct?.layoutInfo?.isPlaced}",
        )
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
        seedRow(status = DownloadStatus.PAUSED, downloadedBytes = 123_456L, totalBytes = null)
        setContent()
        composeRule.onNodeWithText("PAUSED").assertIsDisplayed()
        composeRule.onNodeWithText("120.6 KiB downloaded", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Resume").assertIsDisplayed()
    }
}
