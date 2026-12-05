package com.dreamsofts.neodm.quickaccess

import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.widget.DownloadsWidgetUpdater
import com.dreamsofts.neodm.widget.WidgetDownloadState
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quick-access tests (Phase 3.12, SC-3.12.2, T082).
 *
 * Tile tap logic + widget update coalescing, both against fakes —
 * no Android service or Glance runtime needed. The widget leg also
 * greps that no periodic wake exists anywhere in the widget code.
 */
class QuickAccessTest {

    private class FakeCommands(
        val summaries: List<DownloadSummary> = emptyList(),
    ) : DownloadCommands {
        val paused = mutableListOf<Long>()
        val resumed = mutableListOf<Long>()
        var failPauseIds: Set<Long> = emptySet()

        override fun list(): Flow<List<DownloadSummary>> = flowOf(summaries)
        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = emptyFlow()
        override suspend fun probe(url: String, proxyOverride: ProxyOverride?, ftpCredentialRef: CredentialRef?): ProbeResult =
            throw UnsupportedOperationException("not used by this test")
        override suspend fun add(request: EnqueueRequest): Long = 0
        override suspend fun pause(id: Long) {
            if (id in failPauseIds) throw IllegalStateException("injected: pause failed")
            paused += id
        }
        override suspend fun resume(id: Long) { resumed += id }
        override suspend fun remove(id: Long, deleteFiles: Boolean) = Unit
        override suspend fun startQueue(queueId: Long?) = Unit
        override suspend fun stopQueue(queueId: Long?) = Unit
        // Spec 025 UX-15: quick access never reads schedules.
        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = emptyFlow()
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? = null
        override suspend fun setSchedule(entity: DownloadScheduleEntity) = Unit
        override suspend fun clearSchedule(downloadId: Long) = Unit
        // Spec 025 UX-16: quick access never runs file ops.
        override suspend fun decryptFile(id: Long, keyB64: String, ivB64: String): FileOpResult =
            FileOpResult.Unavailable
        override suspend fun mergeSplitFiles(id: Long, force: Boolean): FileOpResult =
            FileOpResult.Unavailable
        override suspend fun removeFinished() = Unit
        override suspend fun removeLeftoverParts(): Int = 0
        override suspend fun swapPriority(a: Long, b: Long) = Unit
        override suspend fun forceStart(id: Long) = Unit
        override suspend fun recheck(id: Long): FileOpResult = FileOpResult.Unavailable
        override suspend fun renameFile(id: Long, newName: String): FileOpResult = FileOpResult.Unavailable
        override suspend fun copyFile(id: Long): FileOpResult = FileOpResult.Unavailable
        override suspend fun moveFile(id: Long, destinationFolder: String): FileOpResult = FileOpResult.Unavailable
        override suspend fun exportLinks(ids: List<Long>): List<Pair<String, String>> = emptyList()
        override suspend fun replaceUrlAndResume(id: Long, newUrl: String, fileName: String, folder: String?, swPrepared: SwPreparedDrain?): Boolean = false
        // Spec 025 §26 (`fileMissing`): quick access never scans published files.
        override suspend fun scanMissingFiles(): Int = 0

        override suspend fun get(id: Long): com.dreamsofts.neodm.data.DownloadEntity? = null
    }

    private fun summary(id: Long, status: DownloadStatus) = DownloadSummary(
        id = id,
        fileName = "file-$id.bin",
        status = status,
        downloadedBytes = 0,
        totalBytes = 100,
    )

    @Test
    fun `tile tap pauses all running and flips to Resume all`() = runBlocking {
        val summaries = listOf(
            summary(1, DownloadStatus.RUNNING),
            summary(2, DownloadStatus.RUNNING),
            summary(3, DownloadStatus.COMPLETED),
        )
        assertEquals("Pause all", QuickAccessActions.tileLabel(summaries))
        val commands = FakeCommands(summaries)
        QuickAccessActions.toggleAll(commands, summaries)
        assertEquals(listOf(1L, 2L), commands.paused)
        assertTrue(commands.resumed.isEmpty())
        // After pausing, the same rows read as paused: the label flips.
        val pausedSummaries = listOf(
            summary(1, DownloadStatus.PAUSED),
            summary(2, DownloadStatus.PAUSED),
            summary(3, DownloadStatus.COMPLETED),
        )
        assertEquals("Resume all", QuickAccessActions.tileLabel(pausedSummaries))
    }

    @Test
    fun `tile tap resumes all paused when nothing is running`() = runBlocking {
        val summaries = listOf(
            summary(1, DownloadStatus.PAUSED),
            summary(2, DownloadStatus.PAUSED),
        )
        assertEquals("Resume all", QuickAccessActions.tileLabel(summaries))
        val commands = FakeCommands(summaries)
        QuickAccessActions.toggleAll(commands, summaries)
        assertEquals(listOf(1L, 2L), commands.resumed)
        assertTrue(commands.paused.isEmpty())
    }

    @Test
    fun `tile label is NeoDM when nothing is actionable`() {
        assertEquals(
            "NeoDM",
            QuickAccessActions.tileLabel(
                listOf(summary(1, DownloadStatus.COMPLETED), summary(2, DownloadStatus.FAILED)),
            ),
        )
        assertEquals("NeoDM", QuickAccessActions.tileLabel(emptyList()))
    }

    @Test
    fun `pauseAll logs the requested ids and one result line per id - sim run 5 S02`() = runBlocking {
        // Sim run 5 (S02): the pause-all path emitted no log line at
        // all, so the tap time was estimated and the hang invisible.
        // The probe is the NeoLog buffer itself (same pattern as the
        // failing-pause test in NeoViewModelScheduleTest).
        NeoLog.initForTest(null)
        try {
            val summaries = listOf(
                summary(1, DownloadStatus.RUNNING),
                summary(2, DownloadStatus.RUNNING),
                summary(3, DownloadStatus.COMPLETED),
            )
            val commands = FakeCommands(summaries)
            QuickAccessActions.pauseAll(commands, summaries)
            assertEquals(listOf(1L, 2L), commands.paused)
            val messages = NeoLog.entries().map { it.message }
            assertTrue(
                "expected the ids probe line, got: $messages",
                messages.any { it == "Pause-all requested ids=[1, 2]" },
            )
            assertTrue(
                "expected a per-id result for id=1, got: $messages",
                messages.any { it == "Pause-all paused id=1" },
            )
            assertTrue(
                "expected a per-id result for id=2, got: $messages",
                messages.any { it == "Pause-all paused id=2" },
            )
        } finally {
            NeoLog.initForTest(null)
        }
    }

    @Test
    fun `pauseAll continues past a failing pause and logs it - sim run 5 S02`() = runBlocking {
        NeoLog.initForTest(null)
        try {
            val summaries = listOf(
                summary(1, DownloadStatus.RUNNING),
                summary(2, DownloadStatus.RUNNING),
            )
            val commands = FakeCommands(summaries).also { it.failPauseIds = setOf(1L) }
            QuickAccessActions.pauseAll(commands, summaries)
            // The failure of id=1 must not swallow id=2.
            assertEquals(listOf(2L), commands.paused)
            val messages = NeoLog.entries().map { it.message }
            assertTrue(
                "expected the failure line for id=1, got: $messages",
                messages.any { it.contains("Pause-all failed id=1") },
            )
            assertTrue(
                "expected a per-id result for id=2, got: $messages",
                messages.any { it == "Pause-all paused id=2" },
            )
        } finally {
            NeoLog.initForTest(null)
        }
    }

    @Test
    fun `widget shows the active download progress within 5 s of a state change with no timer wake`() {
        // The updater coalesces: a state change updates at once, a
        // second change inside 5 s is held, the next one after 5 s
        // goes through — no periodic job, no alarm.
        val updated = mutableListOf<WidgetDownloadState>()
        val updater = DownloadsWidgetUpdater { state -> updated += state }
        updater.onStateChanged(nowMs = 1_000L, state = widgetState())
        assertEquals(1, updated.size)
        updater.onStateChanged(nowMs = 3_000L, state = widgetState())
        assertEquals("inside 5 s: held", 1, updated.size)
        updater.onStateChanged(nowMs = 6_000L, state = widgetState())
        assertEquals(2, updated.size)
        // The widget file must contain no periodic wake.
        val moduleDir = File(System.getProperty("user.dir"))
        val widgetFile = File(
            moduleDir,
            "src/main/java/com/dreamsofts/neodm/widget/DownloadsWidget.kt",
        )
        assertTrue(widgetFile.exists())
        val text = widgetFile.readText()
        for (forbidden in listOf("PeriodicWorkRequest", "setPeriodic", "AlarmManager", "setRepeating", "Handler(", "postDelayed")) {
            assertTrue("widget must not use $forbidden (no timer wake)", !text.contains(forbidden))
        }
    }

    private fun widgetState() = WidgetDownloadState(
        fileName = "big.zip",
        downloadedBytes = 10,
        totalBytes = 100,
        isRunning = true,
    )
}
