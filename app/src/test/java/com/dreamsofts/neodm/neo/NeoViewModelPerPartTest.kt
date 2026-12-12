package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.DownloadSummary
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Lane G2 (build 12, Spec 025 §26): the engine's per-part percents
 * must reach the UI row — `DownloadSummary.perPartPercents` →
 * `Download.perPartPercents` via `toUiDownload`. Before this lane
 * the field existed on the summary but `toUiDownload` dropped it,
 * so the segment bar could never see the live parts even though the
 * engine emitted them.
 */
@RunWith(RobolectricTestRunner::class)
class NeoViewModelPerPartTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeCommands(
        summaries: List<DownloadSummary> = emptyList(),
    ) : DownloadCommands {
        private val summariesFlow = MutableStateFlow(summaries)

        override fun list(): Flow<List<DownloadSummary>> = summariesFlow
        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = emptyFlow()
        override suspend fun probe(url: String, proxyOverride: ProxyOverride?, ftpCredentialRef: CredentialRef?): ProbeResult =
            throw UnsupportedOperationException("not used by this test")
        override suspend fun add(request: EnqueueRequest): Long = 0
        override suspend fun pause(id: Long) = Unit
        override suspend fun resume(id: Long) = Unit
        override suspend fun remove(id: Long, deleteFiles: Boolean) = Unit
        override suspend fun startQueue(queueId: Long?) = Unit
        override suspend fun stopQueue(queueId: Long?) = Unit
        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = emptyFlow()
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? = null
        override suspend fun setSchedule(entity: DownloadScheduleEntity) = Unit
        override suspend fun clearSchedule(downloadId: Long) = Unit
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
        override suspend fun scanMissingFiles(): Int = 0
        override suspend fun get(id: Long): DownloadEntity? = null
    }

    private fun summary(
        id: Long,
        perPartPercents: Map<Int, Float>,
    ) = DownloadSummary(
        id = id,
        fileName = "file-$id.bin",
        status = DownloadStatus.RUNNING,
        downloadedBytes = 0,
        totalBytes = 100,
        perPartPercents = perPartPercents,
    )

    @Test
    fun `live per-part percents reach the UI row`() = runTest {
        val parts = mapOf(0 to 0.5f, 1 to 0.25f, 2 to 0.75f)
        val vm = NeoViewModel(FakeCommands(listOf(summary(7, parts))), null, null)

        assertEquals(1, vm.ui.downloads.size)
        assertEquals(parts, vm.ui.downloads[0].perPartPercents)
    }

    @Test
    fun `a summary with no live parts maps to an empty per-part map`() = runTest {
        val vm = NeoViewModel(FakeCommands(listOf(summary(7, emptyMap()))), null, null)

        assertEquals(1, vm.ui.downloads.size)
        assertEquals(emptyMap<Int, Float>(), vm.ui.downloads[0].perPartPercents)
    }

    @Test
    fun `resume support and parallelism reach the UI row (build 14 verdict improvements)`() = runTest {
        // A range-ignoring host: the row must know it cannot resume
        // and runs single-stream. A ranged host: resumable + parallel.
        val single = summary(7, emptyMap()).copy(resumeSupported = false, isParallel = false)
        val parallel = summary(8, emptyMap()).copy(resumeSupported = true, isParallel = true)
        val vm = NeoViewModel(FakeCommands(listOf(single, parallel)), null, null)

        assertEquals(2, vm.ui.downloads.size)
        val singleRow = vm.ui.downloads.first { it.id == 7L }
        val parallelRow = vm.ui.downloads.first { it.id == 8L }
        assertEquals(false, singleRow.resumeSupported)
        assertEquals(false, singleRow.isParallel)
        assertEquals(true, parallelRow.resumeSupported)
        assertEquals(true, parallelRow.isParallel)
    }

    @Test
    fun `the known total rides to the UI row, unknown stays null (B1 P1-BRW-1)`() = runTest {
        val known = summary(7, emptyMap())
        val unknown = summary(8, emptyMap()).copy(totalBytes = null, downloadedBytes = 12_000_000)
        val vm = NeoViewModel(FakeCommands(listOf(known, unknown)), null, null)

        assertEquals(2, vm.ui.downloads.size)
        assertEquals(100L, vm.ui.downloads.first { it.id == 7L }.totalBytes)
        assertNull(vm.ui.downloads.first { it.id == 8L }.totalBytes)
    }

    @Test
    fun `B24 card data reaches the UI row`() = runTest {
        // The approved card needs the exact engine status, transfer
        // kind, durable parts, playlist tally, host, queue position
        // and conversion marker — all from the summary, none dropped
        // by toUiDownload.
        val hls = summary(7, emptyMap()).copy(
            status = DownloadStatus.QUEUED,
            transferKind = TransferKind.PLAYLIST,
            partProgress = listOf(1f, 0.5f),
            playlistSegmentsDone = 386,
            playlistSegmentsTotal = 431,
            conversionNeeded = true,
            host = "cdn.example.com",
            queuePosition = 2,
            updatedAt = 1_700_000_000_000L,
        )
        val vm = NeoViewModel(FakeCommands(listOf(hls)), null, null)

        assertEquals(1, vm.ui.downloads.size)
        val row = vm.ui.downloads[0]
        assertEquals(DownloadStatus.QUEUED, row.engineStatus)
        assertEquals(TransferKind.PLAYLIST, row.transferKind)
        assertEquals(listOf(1f, 0.5f), row.partProgress)
        assertEquals(386, row.playlistSegmentsDone)
        assertEquals(431, row.playlistSegmentsTotal)
        assertEquals(true, row.conversionNeeded)
        assertEquals("cdn.example.com", row.host)
        assertEquals(2, row.queuePosition)
        assertEquals(1_700_000_000_000L, row.updatedAt)
    }
}
