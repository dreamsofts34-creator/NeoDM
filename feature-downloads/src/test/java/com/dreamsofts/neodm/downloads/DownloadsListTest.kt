package com.dreamsofts.neodm.downloads

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.NeoDMDatabase
import com.dreamsofts.neodm.data.PromotionSnapshot
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.di.ListBranch
import com.dreamsofts.neodm.downloads.di.ListFilter
import com.dreamsofts.neodm.downloads.di.ListPreferences
import com.dreamsofts.neodm.downloads.di.ListSort
import com.dreamsofts.neodm.downloads.ui.DownloadsListScreen
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.LinkHealth
import com.dreamsofts.neodm.runtime.LinkHealthStore
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.rules.RuleChain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Phase 3.2 (T019, SC-3.2.1): the Downloads list — branches as Room
 * queries; filter tabs All / Active / Done; sort persisted per
 * branch; the row shows the ext badge + 8-segment bar + mono
 * downloaded/total + the engine status; kill/reopen returns the
 * identical list.
 *
 * Two legs: the Room leg runs the real branch SQL against an
 * in-memory database (the branch is a query, never an in-memory
 * list); the ViewModel / compose legs drive the screen over fakes.
 * "Kill/reopen" is a Room-persistence assertion — a new ViewModel
 * over the same repository returns the identical list — not a
 * live-process test. No test execution in this chunk — compile-check
 * only; the combined Phase 3+4 gate runs the suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h1000dp")
class DownloadsListTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private lateinit var db: NeoDMDatabase
    private lateinit var listPrefs: ListPreferences

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NeoDMDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        listPrefs = ListPreferences(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("test_list_prefs") },
            ),
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun row(
        fileName: String,
        status: DownloadStatus,
        downloadedBytes: Long = 0,
        totalBytes: Long? = null,
        createdAt: Long = 1000,
        queueId: Long? = 1,
    ) = DownloadEntity(
        url = "https://example.com/$fileName",
        fileName = fileName,
        partPath = "/tmp/$fileName.part",
        status = status,
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes,
        createdAt = createdAt,
        updatedAt = createdAt,
        queueId = queueId,
    )

    // ---- Room leg: the branch is a query ----

    @Test
    fun unfinishedBranchExcludesTerminalRows() = runTest {
        val dao = db.downloadDao()
        dao.insert(row("a.mp4", DownloadStatus.RUNNING, createdAt = 1000))
        dao.insert(row("b.mp4", DownloadStatus.PAUSED, createdAt = 2000))
        dao.insert(row("c.mp4", DownloadStatus.COMPLETED, createdAt = 3000))
        dao.insert(row("d.mp4", DownloadStatus.FAILED, createdAt = 4000))
        dao.insert(row("e.mp4", DownloadStatus.QUEUED, createdAt = 5000))
        val unfinished = dao.getBranchRaw(
            BranchQueryBuilder.build(
                DownloadsListViewModel.NON_TERMINAL,
                DownloadSort.DATE,
                groupByQueue = false,
            ),
        )
        assertEquals(
            listOf("e.mp4", "b.mp4", "a.mp4"),
            unfinished.map { it.fileName },
        )
        val finished = dao.getBranchRaw(
            BranchQueryBuilder.build(
                DownloadsListViewModel.TERMINAL,
                DownloadSort.DATE,
                groupByQueue = false,
            ),
        )
        assertEquals(listOf("d.mp4", "c.mp4"), finished.map { it.fileName })
    }

    @Test
    fun sortOrdersComeFromTheQuery() = runTest {
        val dao = db.downloadDao()
        dao.insert(row("banana.zip", DownloadStatus.QUEUED, totalBytes = 100, createdAt = 1000))
        dao.insert(row("Apple.zip", DownloadStatus.QUEUED, totalBytes = 300, createdAt = 2000))
        dao.insert(row("cherry.zip", DownloadStatus.QUEUED, totalBytes = null, createdAt = 3000))
        val byName = dao.getBranchRaw(
            BranchQueryBuilder.build(null, DownloadSort.NAME, groupByQueue = false),
        )
        assertEquals(
            listOf("Apple.zip", "banana.zip", "cherry.zip"),
            byName.map { it.fileName },
        )
        val bySize = dao.getBranchRaw(
            BranchQueryBuilder.build(null, DownloadSort.SIZE, groupByQueue = false),
        )
        assertEquals(
            listOf("Apple.zip", "banana.zip", "cherry.zip"),
            bySize.map { it.fileName },
        )
    }

    // ---- ViewModel leg: filters, persistence, kill/reopen ----

    private fun viewModel(
        commands: DownloadCommands,
        queues: QueueRepository,
        linkHealthStore: LinkHealthStore = LinkHealthStore(),
    ) = DownloadsListViewModel(commands, listPrefs, queues, linkHealthStore)

    @Test
    fun doneFilterShowsCompletedOnlyAndActiveKeepsPaused() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("run.mp4", DownloadStatus.RUNNING))
        repo.addRow(row("paused.mp4", DownloadStatus.PAUSED))
        repo.addRow(row("done.mp4", DownloadStatus.COMPLETED))
        repo.addRow(row("failed.mp4", DownloadStatus.FAILED))
        val vm = viewModel(FakeListCommands(repo.observeAll()), AddDownloadTest.FakeQueueRepository())
        vm.setFilter(ListFilter.DONE)
        // Wait for the filtered emission (size 1), not the first
        // emission — the pre-filter list is still showing when the
        // filter is set.
        assertEquals(listOf("done.mp4"), vm.rows.first { it.size == 1 }.map { it.fileName })
        vm.setFilter(ListFilter.ACTIVE)
        assertEquals(
            listOf("run.mp4", "paused.mp4"),
            vm.rows.first { it.size == 2 }.map { it.fileName },
        )
    }

    @Test
    fun sortPersistsPerBranch() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val vm = viewModel(FakeListCommands(repo.observeAll()), AddDownloadTest.FakeQueueRepository())
        vm.setSort(ListSort.NAME)
        // The write round-trips through the real DataStore before the
        // ViewModel's sort flow reflects it.
        assertEquals(ListSort.NAME, vm.sort.first { it == ListSort.NAME })
        vm.setBranch(ListBranch.FINISHED)
        vm.setSort(ListSort.SIZE)
        assertEquals(ListSort.SIZE, vm.sort.first { it == ListSort.SIZE })
        vm.setBranch(ListBranch.ALL)
        assertEquals(ListSort.NAME, vm.sort.first { it == ListSort.NAME })
    }

    @Test
    fun killAndReopenReturnsTheIdenticalList() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("one.mp4", DownloadStatus.RUNNING, createdAt = 1000))
        repo.addRow(row("two.mp4", DownloadStatus.PAUSED, createdAt = 2000))
        val queues = AddDownloadTest.FakeQueueRepository()
        val first = viewModel(FakeListCommands(repo.observeAll()), queues)
        val before = first.rows.first { it.size == 2 }.map { it.id }
        // "Reopen": a brand-new ViewModel over the same repository.
        val second = viewModel(FakeListCommands(repo.observeAll()), queues)
        val after = second.rows.first { it.size == 2 }.map { it.id }
        assertEquals(before, after)
    }

    // ---- Phase 3.3.3 (T030/T032, FR-3.3-07/08, SC-3.3.3): the
    // notification decision flag + the first-download reason row ----

    @Test
    fun notificationFlagDefaultsFalseAndPersistsAfterMark() = runTest {
        // An isolated DataStore file: the class-level prefs file is
        // shared across tests, and a previous test may have marked.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ListPreferences(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("test_list_prefs_flag") },
            ),
        )
        val vm = DownloadsListViewModel(
            FakeListCommands(),
            prefs,
            AddDownloadTest.FakeQueueRepository(),
            LinkHealthStore(),
        )
        assertEquals(false, vm.notificationPermissionAsked.value)
        vm.markNotificationPermissionAsked()
        assertEquals(true, vm.notificationPermissionAsked.first { it })
    }

    @Test
    fun firstDownloadShowsReasonRowThenBannerAfterNotNow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)
        val prefs = ListPreferences(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("test_list_prefs_reason") },
            ),
        )
        val repo = FakeListRepository()
        repo.addRow(row("movie.mp4", DownloadStatus.RUNNING, createdAt = 1000))
        val vm = DownloadsListViewModel(
            FakeListCommands(repo.observeAll()),
            prefs,
            AddDownloadTest.FakeQueueRepository(),
            LinkHealthStore(),
        )
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText(
            "NeoDM shows download progress and completion in notifications. " +
                "Allow notifications to see them.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Not now").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            vm.notificationPermissionAsked.value
        }
        composeRule.onNodeWithText("Notifications off").assertIsDisplayed()
        composeRule.onNodeWithText("Open settings").assertIsDisplayed()
    }

    // ---- Compose leg: the token row ----

    @Test
    fun rowShowsBadgeBarMonoNumbersAndEngineStatus() {
        val repo = FakeListRepository()
        repo.addRow(
            row(
                "movie.mp4",
                DownloadStatus.RUNNING,
                downloadedBytes = 1_000_000_000L,
                totalBytes = 2_000_000_000L,
                createdAt = 1000,
            ),
        )
        repo.addRow(
            row(
                "setup.zip",
                DownloadStatus.COMPLETED,
                downloadedBytes = 2_000_000_000L,
                totalBytes = 2_000_000_000L,
                createdAt = 2000,
            ),
        )
        val commands = FakeListCommands(repo.observeAll())
        commands.summaries.value = listOf(
            DownloadSummary(
                id = 1,
                fileName = "movie.mp4",
                status = DownloadStatus.RUNNING,
                downloadedBytes = 1_000_000_000L,
                totalBytes = 2_000_000_000L,
                bytesPerSecond = 1_048_576L,
            ),
            DownloadSummary(
                id = 2,
                fileName = "setup.zip",
                status = DownloadStatus.COMPLETED,
                downloadedBytes = 2_000_000_000L,
                totalBytes = 2_000_000_000L,
            ),
        )
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText("movie.mp4").assertIsDisplayed()
        composeRule.onNodeWithText("MP4").assertIsDisplayed()
        composeRule.onNodeWithText("953.7 MB / 1.9 GB").assertIsDisplayed()
        composeRule.onNodeWithText("Downloading").assertIsDisplayed()
        composeRule.onAllNodesWithText("1.0 MB/s").assertCountEquals(2)
        composeRule.onAllNodesWithText("1.0 MB/s")[0].assertIsDisplayed()
        composeRule.onAllNodesWithText("1.0 MB/s")[1].assertIsDisplayed()
        composeRule.onNodeWithTag("segments-4", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("setup.zip").assertIsDisplayed()
        composeRule.onAllNodesWithText("Done").assertCountEquals(2)
        composeRule.onAllNodesWithText("Done")[0].assertIsDisplayed()
        composeRule.onAllNodesWithText("Done")[1].assertIsDisplayed()
        assertTrue(commands.addCalls.isEmpty())
    }

    // ---- Phase 6.4 (T044, FR-647): the link-health indicator ----

    @Test
    fun deadLinkShowsWarningAndRefreshResumes() {
        val repo = FakeListRepository()
        repo.addRow(row("dead.mp4", DownloadStatus.QUEUED, createdAt = 1000))
        val store = LinkHealthStore()
        store.update(
            LinkHealth(
                downloadId = 1,
                verdict = LinkHealthVerdict.DEAD,
                reason = "link dead (404) — refresh available",
                checkedAtMs = 1000,
            ),
        )
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository(), store)
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText("dead.mp4").assertIsDisplayed()
        composeRule.onNodeWithTag("health-indicator", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("link dead (404) — refresh available").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { commands.resumeCalls.contains(1L) }
    }

    @Test
    fun singleUseLinkShowsNotCheckedWithoutRefresh() {
        val repo = FakeListRepository()
        repo.addRow(row("signed.mp4", DownloadStatus.QUEUED, createdAt = 1000))
        val store = LinkHealthStore()
        store.update(
            LinkHealth(
                downloadId = 1,
                verdict = LinkHealthVerdict.NOT_CHECKED,
                reason = "not checked — single-use link (expiry score 50)",
                checkedAtMs = 1000,
            ),
        )
        val vm = viewModel(
            FakeListCommands(repo.observeAll()),
            AddDownloadTest.FakeQueueRepository(),
            store,
        )
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText("signed.mp4").assertIsDisplayed()
        composeRule.onNodeWithTag("health-indicator", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("not checked — single-use link (expiry score 50)").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh").assertDoesNotExist()
    }

    @Test
    fun healthyLinkShowsNoIndicator() {
        val repo = FakeListRepository()
        repo.addRow(row("live.mp4", DownloadStatus.QUEUED, createdAt = 1000))
        val store = LinkHealthStore()
        store.update(
            LinkHealth(
                downloadId = 1,
                verdict = LinkHealthVerdict.HEALTHY,
                reason = "link alive",
                checkedAtMs = 1000,
            ),
        )
        val vm = viewModel(
            FakeListCommands(repo.observeAll()),
            AddDownloadTest.FakeQueueRepository(),
            store,
        )
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText("live.mp4").assertIsDisplayed()
        composeRule.onNodeWithTag("health-indicator", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Refresh").assertDoesNotExist()
    }

    /** In-memory [DownloadRepository] for the ViewModel legs. */
    class FakeListRepository : DownloadRepository {
        private val rowsFlow = MutableStateFlow<List<DownloadEntity>>(emptyList())
        private var nextId = 1L

        fun addRow(entity: DownloadEntity) {
            rowsFlow.value += entity.copy(id = nextId++)
        }

        override fun observe(id: Long): Flow<DownloadEntity?> =
            rowsFlow.map { list -> list.firstOrNull { it.id == id } }

        override suspend fun get(id: Long): DownloadEntity? =
            rowsFlow.value.firstOrNull { it.id == id }

        override fun observeAll(): Flow<List<DownloadEntity>> = rowsFlow

        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
        ): Flow<List<DownloadEntity>> = rowsFlow.map {
            BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue)
        }

        override suspend fun getBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
        ): List<DownloadEntity> =
            BranchQueryBuilder.applyInMemory(rowsFlow.value, statuses, sort, groupByQueue)

        override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
            rowsFlow.value.filter { it.status == status }

        override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            rowsFlow.value.filter { it.status in statuses }

        override suspend fun getHistoryByStatuses(
            statuses: List<DownloadStatus>,
        ): List<DownloadEntity> = getByStatuses(statuses)

        override suspend fun getByQueueAndStatuses(
            queueId: Long?,
            statuses: List<DownloadStatus>,
        ): List<DownloadEntity> =
            rowsFlow.value.filter { it.queueId == queueId && it.status in statuses }

        override suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot {
            val queued = rowsFlow.value
                .filter { it.status == DownloadStatus.QUEUED && it.queueId == queueId }
                .sortedBy { it.createdAt }
            val running = rowsFlow.value.count {
                it.status == DownloadStatus.RUNNING && it.queueId == queueId
            }
            return PromotionSnapshot(queued, running)
        }

        override suspend fun insert(download: DownloadEntity): Long {
            addRow(download)
            return nextId - 1
        }

        override suspend fun update(download: DownloadEntity) {
            rowsFlow.value = rowsFlow.value.map { if (it.id == download.id) download else it }
        }

        override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) = Unit
        override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) = Unit
        override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) = Unit
        override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) = Unit
        override suspend fun insertSegment(segment: com.dreamsofts.neodm.data.SegmentEntity): Long = 0
        override suspend fun getSegments(downloadId: Long): List<com.dreamsofts.neodm.data.SegmentEntity> = emptyList()
        override suspend fun updateSegment(segment: com.dreamsofts.neodm.data.SegmentEntity) = Unit
        override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) = Unit
        override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) = Unit
        override suspend fun splitSegment(downloadId: Long, victimId: Long, splitPoint: Long, newSegmentIndex: Int, now: Long): Long? = null
        override suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) = Unit
        override suspend fun replaceSegments(downloadId: Long, segments: List<com.dreamsofts.neodm.data.SegmentEntity>, now: Long) = Unit
        override suspend fun delete(id: Long) {
            rowsFlow.value = rowsFlow.value.filter { it.id != id }
        }
    }

    /** In-memory [DownloadCommands] with settable live summaries. */
    class FakeListCommands(
        private val rows: Flow<List<DownloadEntity>> = emptyFlow(),
    ) : DownloadCommands {
        val summaries = MutableStateFlow<List<DownloadSummary>>(emptyList())
        val addCalls = mutableListOf<EnqueueRequest>()
        /** Phase 6.4 (T044): resume calls, so the list's Refresh action is observable. */
        val resumeCalls = mutableListOf<Long>()

        override fun list(): Flow<List<DownloadSummary>> = summaries

        // Gate fix 2026-11-28: the list ViewModel reads rows only
        // through commands now — the fake serves them from the same
        // in-memory rows the repo fake holds.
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
        ): ProbeResult = throw UnsupportedOperationException("not used by the list tests")

        override suspend fun add(request: EnqueueRequest): Long {
            addCalls += request
            return 1
        }

        override suspend fun pause(id: Long) = Unit
        override suspend fun resume(id: Long) {
            resumeCalls += id
        }
        override suspend fun remove(id: Long, deleteFiles: Boolean) = Unit
        override suspend fun startQueue(queueId: Long?) = Unit
        override suspend fun stopQueue(queueId: Long?) = Unit
    }
}
