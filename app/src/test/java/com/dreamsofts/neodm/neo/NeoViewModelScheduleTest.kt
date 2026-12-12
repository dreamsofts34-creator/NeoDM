package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 UX-15 (R-4, 2026-12-03): per-download scheduling in the
 * v2 list — the [NeoViewModel] side of the seam.
 *
 * The v2 `DownloadsScreen` row menu's "Schedule" opens the existing
 * `ScheduleDialog`; this ViewModel loads the row's current schedule,
 * persists the save through `DownloadCommands` (the same persist
 * `DownloadsListViewModel.saveSchedule` performs), re-arms the
 * scheduler through the `rearmSchedules` seam (wired in production
 * to `scheduleDriver.rearmAlarms()`), and closes the dialog — all
 * without starting a download. The Compose leg (menu → dialog →
 * save call) lives in `DownloadsScreenScheduleTest`.
 */
@RunWith(RobolectricTestRunner::class)
class NeoViewModelScheduleTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun schedule(
        downloadId: Long = 7L,
        enabled: Boolean = true,
        startMinutes: Int = 120,
        stopMinutes: Int = 240,
        wifi: Boolean = false,
    ) = DownloadScheduleEntity(
        downloadId = downloadId,
        enabled = enabled,
        startMinutes = startMinutes,
        stopMinutes = stopMinutes,
        wifi = wifi,
        wifiOn = wifi,
        wifiOff = wifi,
    )

    private fun viewModel(
        commands: ScheduleCommands,
        rearm: (suspend () -> Unit)? = null,
    ) = NeoViewModel(commands, null, rearm)

    @Test
    fun `openScheduleDialog loads the existing schedule into ui state`() = runTest {
        val commands = ScheduleCommands()
        commands.setScheduleBlocking(schedule())
        val vm = viewModel(commands)

        vm.openScheduleDialog(7L, "file.zip")

        assertEquals(
            DownloadsListViewModel.ScheduleDialogState(7L, "file.zip", schedule()),
            vm.ui.scheduleDialog,
        )
    }

    @Test
    fun `openScheduleDialog with no saved schedule opens a blank dialog`() = runTest {
        val vm = viewModel(ScheduleCommands())

        vm.openScheduleDialog(7L, "file.zip")

        assertEquals(
            DownloadsListViewModel.ScheduleDialogState(7L, "file.zip", null),
            vm.ui.scheduleDialog,
        )
    }

    @Test
    fun `saveSchedule persists, rearms once, closes the dialog, and starts no download`() = runTest {
        val commands = ScheduleCommands()
        var rearms = 0
        val vm = viewModel(commands) { rearms++ }
        vm.openScheduleDialog(7L, "file.zip")

        vm.saveSchedule(schedule())

        assertEquals(schedule(), commands.getScheduleBlocking(7L))
        assertEquals(1, rearms)
        assertNull(vm.ui.scheduleDialog)
        assertTrue(commands.addCalls.isEmpty())
        assertTrue(commands.resumeCalls.isEmpty())
    }

    @Test
    fun `removeSchedule clears, rearms once, and closes the dialog`() = runTest {
        val commands = ScheduleCommands()
        commands.setScheduleBlocking(schedule())
        var rearms = 0
        val vm = viewModel(commands) { rearms++ }
        vm.openScheduleDialog(7L, "file.zip")

        vm.removeSchedule(7L)

        assertNull(commands.getScheduleBlocking(7L))
        assertEquals(1, rearms)
        assertNull(vm.ui.scheduleDialog)
    }

    @Test
    fun `a failing rearm does not break the save`() = runTest {
        val commands = ScheduleCommands()
        val vm = viewModel(commands) { throw IllegalStateException("no alarm host") }
        vm.openScheduleDialog(7L, "file.zip")

        vm.saveSchedule(schedule())

        assertEquals(schedule(), commands.getScheduleBlocking(7L))
        assertNull(vm.ui.scheduleDialog)
    }

    @Test
    fun `a failing persist keeps the dialog open and does not rearm`() = runTest {
        val commands = ScheduleCommands().also { it.failSetSchedule = true }
        var rearms = 0
        val vm = viewModel(commands) { rearms++ }
        vm.openScheduleDialog(7L, "file.zip")

        vm.saveSchedule(schedule())

        assertNull(commands.getScheduleBlocking(7L))
        assertEquals(0, rearms)
        assertEquals(
            DownloadsListViewModel.ScheduleDialogState(7L, "file.zip", null),
            vm.ui.scheduleDialog,
        )
    }

    @Test
    fun `factory passes the rearm seam to the ViewModel`() = runTest {
        val commands = ScheduleCommands()
        var rearms = 0
        val factory = NeoViewModelFactory(commands, null) { rearms++ }
        val vm = factory.create(NeoViewModel::class.java)

        vm.saveSchedule(schedule())

        assertEquals(schedule(), commands.getScheduleBlocking(7L))
        assertEquals(1, rearms)
    }

    // ---- Phone-verdict-3 fix (B-7): pause/resume failures are logged ----

    @Test
    fun `a failing pause is logged in the debug log`() = runTest {
        NeoLog.initForTest(null)
        try {
            val commands = ScheduleCommands().also { it.failPause = true }
            val vm = viewModel(commands)

            vm.pause(7L)

            assertTrue(
                "the swallowed pause failure must be visible in NeoLog",
                NeoLog.entries().any {
                    it.message.contains("Could not pause download 7") &&
                        it.message.contains("pause failed")
                },
            )
        } finally {
            NeoLog.initForTest(null)
        }
    }

    @Test
    fun `a failing resume is logged in the debug log`() = runTest {
        NeoLog.initForTest(null)
        try {
            val commands = ScheduleCommands().also { it.failResume = true }
            val vm = viewModel(commands)

            vm.resume(7L)

            assertTrue(
                "the swallowed resume failure must be visible in NeoLog",
                NeoLog.entries().any {
                    it.message.contains("Could not resume download 7") &&
                        it.message.contains("resume failed")
                },
            )
        } finally {
            NeoLog.initForTest(null)
        }
    }

    // ---- Phone-verdict-3 fix (B-2): pressure-deferred rows toast once ----

    @Test
    fun `a thermal-limited row toasts once and does not re-toast on re-emission`() = runTest {
        val summaries = MutableStateFlow(
            listOf(
                DownloadSummary(
                    id = 7L,
                    fileName = "file.bin",
                    status = DownloadStatus.PAUSED,
                    downloadedBytes = 100L,
                    totalBytes = 1_000L,
                    errorReason = "THERMAL_LIMIT",
                ),
            ),
        )
        val commands = ScheduleCommands().also { it.listFlow = summaries }
        val vm = viewModel(commands)

        assertEquals(
            "The phone is hot — this download will resume when it cools down",
            vm.ui.toastMessage,
        )
        val toastKey = vm.ui.toastKey

        // Same row, same key, new emission (progress moved): no second toast.
        summaries.value = listOf(
            DownloadSummary(
                id = 7L,
                fileName = "file.bin",
                status = DownloadStatus.PAUSED,
                downloadedBytes = 200L,
                totalBytes = 1_000L,
                errorReason = "THERMAL_LIMIT",
            ),
        )
        assertEquals(toastKey, vm.ui.toastKey)
    }

    @Test
    fun `a charging-required row toasts the charging message`() = runTest {
        val commands = ScheduleCommands().also {
            it.listFlow = MutableStateFlow(
                listOf(
                    DownloadSummary(
                        id = 7L,
                        fileName = "file.bin",
                        status = DownloadStatus.PAUSED,
                        downloadedBytes = 100L,
                        totalBytes = 1_000L,
                        errorReason = "CHARGING_REQUIRED",
                    ),
                ),
            )
        }
        val vm = viewModel(commands)

        assertEquals(
            "Charging required — this download will resume when it is plugged in",
            vm.ui.toastMessage,
        )
    }

    // ---- B21: redownload is playlist-safe ----

    @Test
    fun `redownload of a playlist row resumes the same row and never enqueues the manifest`() = runTest {
        val commands = ScheduleCommands()
        commands.rows[7L] = DownloadEntity(
            id = 7L,
            url = "https://example.com/master.m3u8",
            fileName = "playlist.ts",
            partPath = "/tmp/7.part",
            status = DownloadStatus.FAILED,
            transferKind = TransferKind.PLAYLIST,
            createdAt = 0L,
            updatedAt = 0L,
        )
        val vm = viewModel(commands)

        vm.redownload(7L)

        assertEquals(listOf(7L), commands.resumeCalls)
        assertTrue(
            "the manifest URL must never be fresh-enqueued",
            commands.addCalls.isEmpty(),
        )
    }

    @Test
    fun `redownload of a direct row keeps fresh-copy semantics`() = runTest {
        val commands = ScheduleCommands()
        commands.rows[7L] = DownloadEntity(
            id = 7L,
            url = "https://example.com/file.bin",
            fileName = "file.bin",
            partPath = "/tmp/7.part",
            status = DownloadStatus.COMPLETED,
            transferKind = TransferKind.RANGE,
            createdAt = 0L,
            updatedAt = 0L,
        )
        val vm = viewModel(commands)

        vm.redownload(7L)

        assertEquals(1, commands.addCalls.size)
        assertEquals("https://example.com/file.bin", commands.addCalls.single().url)
        assertEquals("file.bin", commands.addCalls.single().fileNameOverride)
        assertTrue(commands.resumeCalls.isEmpty())
    }

    /** In-memory [DownloadCommands] — only the schedule store + start/resume recording. */
    private class ScheduleCommands : DownloadCommands {
        private val schedules = mutableMapOf<Long, DownloadScheduleEntity>()
        private val schedulesFlow = MutableStateFlow<List<DownloadScheduleEntity>>(emptyList())
        val addCalls = mutableListOf<EnqueueRequest>()
        val resumeCalls = mutableListOf<Long>()
        val rows = mutableMapOf<Long, DownloadEntity>()
        var failSetSchedule = false
        var failPause = false
        var failResume = false
        var listFlow: Flow<List<DownloadSummary>> = emptyFlow()

        fun setScheduleBlocking(entity: DownloadScheduleEntity) {
            schedules[entity.downloadId] = entity
            schedulesFlow.value = schedules.values.toList()
        }

        fun getScheduleBlocking(downloadId: Long): DownloadScheduleEntity? = schedules[downloadId]

        override fun list(): Flow<List<DownloadSummary>> = listFlow
        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = emptyFlow()

        override suspend fun probe(
            url: String,
            proxyOverride: ProxyOverride?,
            ftpCredentialRef: CredentialRef?,
        ): ProbeResult = throw UnsupportedOperationException("not used by the schedule tests")

        override suspend fun add(request: EnqueueRequest): Long {
            addCalls += request
            return 1L
        }

        override suspend fun pause(id: Long) {
            if (failPause) throw IllegalStateException("pause failed")
        }

        override suspend fun resume(id: Long) {
            if (failResume) throw IllegalStateException("resume failed")
            resumeCalls += id
        }

        override suspend fun remove(id: Long, deleteFiles: Boolean) = Unit
        override suspend fun startQueue(queueId: Long?) = Unit
        override suspend fun stopQueue(queueId: Long?) = Unit

        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = schedulesFlow
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
            schedules[downloadId]

        override suspend fun setSchedule(entity: DownloadScheduleEntity) {
            if (failSetSchedule) throw IllegalStateException("persist failed")
            setScheduleBlocking(entity)
        }

        override suspend fun clearSchedule(downloadId: Long) {
            schedules.remove(downloadId)
            schedulesFlow.value = schedules.values.toList()
        }

        override suspend fun decryptFile(id: Long, keyB64: String, ivB64: String): FileOpResult =
            FileOpResult.Unavailable

        override suspend fun mergeSplitFiles(id: Long, force: Boolean): FileOpResult =
            FileOpResult.Unavailable

        override suspend fun removeFinished() = Unit
        override suspend fun removeLeftoverParts(): Int = 0
        override suspend fun swapPriority(a: Long, b: Long) = Unit
        override suspend fun forceStart(id: Long) = Unit
        override suspend fun recheck(id: Long): FileOpResult = FileOpResult.Unavailable
        override suspend fun renameFile(id: Long, newName: String): FileOpResult =
            FileOpResult.Unavailable

        override suspend fun copyFile(id: Long): FileOpResult = FileOpResult.Unavailable
        override suspend fun moveFile(id: Long, destinationFolder: String): FileOpResult =
            FileOpResult.Unavailable

        override suspend fun exportLinks(ids: List<Long>): List<Pair<String, String>> = emptyList()
        override suspend fun replaceUrlAndResume(
            id: Long,
            newUrl: String,
            fileName: String,
            folder: String?,
            swPrepared: SwPreparedDrain?,
        ): Boolean = false

        override suspend fun scanMissingFiles(): Int = 0
        override suspend fun get(id: Long): DownloadEntity? = rows[id]
    }
}
