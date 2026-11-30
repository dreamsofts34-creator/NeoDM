package com.dreamsofts.neodm

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.di.ListPreferences
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.LinkHealthStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Phase 7.1 (T047, FR-703, SC-7.1): UI write-actions (add / pause /
 * resume / remove / queue) call [DownloadCommands]; reads come from
 * repositories through the command layer (`observeBranch` / `list`).
 *
 * Positive complement to `ArchitectureTest`'s negative grep leg
 * (`uiFilesNeverImportEngineOrRoomWritePaths` — UI never imports the
 * engine or a Room write path): this test proves the UI actually
 * routes through the commands, with a recording fake.
 */
@RunWith(RobolectricTestRunner::class)
class UiRoutingTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun uiWriteActionFilesImportDownloadCommands() {
        val root = generateSequence(java.io.File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root (settings.gradle.kts) not found above user.dir")
        // The six files that perform UI write-actions. Each must route
        // through DownloadCommands (the import is the route — a file
        // that called the engine directly would fail the negative leg
        // in ArchitectureTest instead).
        val expected = listOf(
            "app/src/main/java/com/dreamsofts/neodm/MainActivity.kt",
            "app/src/main/java/com/dreamsofts/neodm/quickaccess/QuickAccessActions.kt",
            "app/src/main/java/com/dreamsofts/neodm/tile/DownloadTileService.kt",
            "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/QueueViewModel.kt",
            "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/AddDownloadViewModel.kt",
            "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DownloadsListViewModel.kt",
        )
        val missing = expected.filter { rel ->
            val file = java.io.File(root, rel)
            !file.isFile || "com.dreamsofts.neodm.automation.DownloadCommands" !in file.readText()
        }
        assertTrue(
            "UI write-action files not routing through DownloadCommands: $missing",
            missing.isEmpty(),
        )
    }

    @Test
    fun listBulkActionsReachTheFakeCommands() = runTest {
        val rows = MutableStateFlow(
            listOf(
                row(1L, "run.mp4", DownloadStatus.RUNNING),
                row(2L, "paused.mp4", DownloadStatus.PAUSED),
            ),
        )
        val commands = RecordingCommands(rows)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ListPreferences(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("test_ui_routing_prefs") },
            ),
        )
        val vm = DownloadsListViewModel(commands, prefs, FakeQueueRepository(), LinkHealthStore())
        assertEquals(listOf(1L, 2L), vm.rows.first { it.size == 2 }.map { it.id })
        vm.pauseAll()
        assertEquals(listOf(1L), commands.paused)
        vm.startAll()
        assertEquals(listOf(2L), commands.resumed)
        vm.removeAll(deleteFiles = false)
        assertEquals(listOf(1L, 2L), commands.removed)
    }

    private fun row(id: Long, fileName: String, status: DownloadStatus) =
        DownloadEntity(
            id = id,
            url = "https://127.0.0.1/$fileName",
            fileName = fileName,
            partPath = "/tmp/$fileName.part",
            status = status,
            createdAt = 1000,
            updatedAt = 1000,
        )

    /** Records every write; rows come from the in-memory flow, never Room. */
    private class RecordingCommands(
        private val rows: Flow<List<DownloadEntity>>,
    ) : DownloadCommands {
        val paused = mutableListOf<Long>()
        val resumed = mutableListOf<Long>()
        val removed = mutableListOf<Long>()
        private val summaries = MutableStateFlow<List<DownloadSummary>>(emptyList())

        override fun list(): Flow<List<DownloadSummary>> = summaries

        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
        ): Flow<List<DownloadEntity>> = rows.map {
            BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue)
        }

        override suspend fun probe(
            url: String,
            proxyOverride: ProxyOverride?,
            ftpCredentialRef: CredentialRef?,
        ): ProbeResult = throw UnsupportedOperationException("not used by the routing test")

        override suspend fun add(request: EnqueueRequest): Long = 1L
        override suspend fun pause(id: Long) { paused += id }
        override suspend fun resume(id: Long) { resumed += id }
        override suspend fun remove(id: Long, deleteFiles: Boolean) { removed += id }
        override suspend fun startQueue(queueId: Long?) = Unit
        override suspend fun stopQueue(queueId: Long?) = Unit
    }

    private class FakeQueueRepository : QueueRepository {
        private val items = MutableStateFlow(
            listOf(QueueEntity(id = 1, name = "Main", isBuiltIn = true, maxConcurrent = 4)),
        )

        override fun observeAll(): Flow<List<QueueEntity>> = items
        override suspend fun getAll(): List<QueueEntity> = items.first()
        override suspend fun get(id: Long): QueueEntity? = items.value.find { it.id == id }
        override suspend fun getByName(name: String): QueueEntity? =
            items.value.find { it.name == name }
        override suspend fun getMain(): QueueEntity? = items.value.find { it.name == "Main" }
        override suspend fun insert(queue: QueueEntity): Long = 1L
        override suspend fun update(queue: QueueEntity) = Unit
        override suspend fun reorder(queueId: Long?, orderedIds: List<Long>) = Unit
        override suspend fun delete(id: Long) = Unit
    }
}
