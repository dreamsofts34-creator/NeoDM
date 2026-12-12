package com.dreamsofts.neodm.downloads

import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.NeoDMDatabase
import com.dreamsofts.neodm.data.PromotionSnapshot
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.downloads.di.ListBranch
import com.dreamsofts.neodm.downloads.di.ListFilter
import com.dreamsofts.neodm.downloads.di.ListPreferences
import com.dreamsofts.neodm.downloads.di.ListSort
import com.dreamsofts.neodm.downloads.ui.BatchAddScreen
import com.dreamsofts.neodm.downloads.ui.DownloadsListScreen
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModelFactory
import com.dreamsofts.neodm.downloads.ui.fileOpMessageFor
import com.dreamsofts.neodm.downloads.ui.formatMinutes
import com.dreamsofts.neodm.downloads.ui.parseTimeOfDay
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.LinkHealth
import com.dreamsofts.neodm.runtime.LinkHealthStore
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNull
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
        hidden: Boolean = false,
        fileMissing: Boolean = false,
        publishedUri: String? = null,
        // Build 14 phone verdict, improvements 1+2: the row's
        // probe-time range support + transfer kind. Defaults are
        // the entity defaults (no ranges, RANGE) — tests that care
        // pass them explicitly.
        acceptRanges: Boolean = false,
        transferKind: TransferKind = TransferKind.RANGE,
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
        hidden = hidden,
        fileMissing = fileMissing,
        publishedUri = publishedUri,
        acceptRanges = acceptRanges,
        transferKind = transferKind,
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
        rearmSchedules: (suspend () -> Unit)? = null,
    ) = DownloadsListViewModel(commands, listPrefs, queues, linkHealthStore, rearmSchedules)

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

    /**
     * B21 (build-16 phone verdict): the list's Redownload must never
     * fresh-enqueue a playlist row — its URL is the manifest, so the
     * old path downloaded the `.m3u8` text as a plain file. A
     * playlist row resumes the same row; a direct row keeps the
     * fresh-copy meaning.
     */
    @Test
    fun redownloadResumesPlaylistRowsAndFreshEnqueuesDirectRows() = runTest {
        val repo = FakeListRepository()
        repo.addRow(
            row(
                "playlist.ts",
                DownloadStatus.FAILED,
                transferKind = TransferKind.PLAYLIST,
            ),
        )
        repo.addRow(row("file.bin", DownloadStatus.COMPLETED))
        val commands = FakeListCommands(repo.observeAll())
        commands.entities[1L] = repo.get(1L)!!
        commands.entities[2L] = repo.get(2L)!!
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        vm.rows.first { it.size == 2 }

        vm.redownload(1L)
        assertEquals(listOf(1L), commands.resumeCalls)
        assertTrue(
            "the manifest URL must never be fresh-enqueued",
            commands.addCalls.isEmpty(),
        )

        vm.redownload(2L)
        assertEquals(1, commands.addCalls.size)
        assertEquals("https://example.com/file.bin", commands.addCalls.single().url)
        assertEquals(listOf(1L), commands.resumeCalls)
    }

    // ---- Spec 025 UX-15: the per-download scheduler (row menu) ----

    @Test
    fun scheduleDialogOpensWithTheExistingSchedule() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        val target = vm.rows.first { it.size == 1 }[0]
        commands.setSchedule(
            DownloadScheduleEntity(downloadId = target.id, enabled = true, startMinutes = 60, stopMinutes = 120, wifi = true),
        )
        vm.openScheduleDialog(target)
        val dialog = vm.scheduleDialog.first { it != null }!!
        assertEquals(target.id, dialog.downloadId)
        assertEquals("a.mp4", dialog.fileName)
        assertEquals(60, dialog.schedule?.startMinutes)
        assertEquals(120, dialog.schedule?.stopMinutes)
        assertTrue(dialog.schedule?.wifi == true)
    }

    @Test
    fun savingAScheduleMarksTheRowScheduledAndRemovingClearsIt() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        val target = vm.rows.first { it.size == 1 }[0]
        assertEquals(false, target.scheduled)
        vm.saveSchedule(
            DownloadScheduleEntity(downloadId = target.id, enabled = true, startMinutes = 0, stopMinutes = 60),
        )
        assertEquals(true, vm.rows.first { it[0].scheduled }[0].scheduled)
        vm.removeSchedule(target.id)
        assertEquals(false, vm.rows.first { !it[0].scheduled }[0].scheduled)
    }

    // ---- Spec 025 UX-15 (residual, 2026-12-03): the save-path re-arm ----
    //
    // The regression: a schedule saved while the service is dead and
    // the exact-alarm grant is missing was not picked up until the
    // next service start or boot re-arm, because nothing outside the
    // driver ensured the fallback tick at save time. The save path
    // now calls the re-arm seam after the persist — the seam is the
    // production `scheduleDriver.rearmAlarms()`, which arms the exact
    // alarm when granted and the WorkManager fallback tick when not,
    // WITHOUT evaluating (no runner runs, no download starts). These
    // tests prove the ViewModel side: the seam is invoked exactly
    // once per save / removal, after the persist, and never starts a
    // download. The driver's own arm-vs-fallback behaviour is proven
    // by `ScheduleDriverTest` (9/0).

    @Test
    fun savingAScheduleRearmsWithoutStartingADownload() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val commands = FakeListCommands(repo.observeAll())
        var rearmCalls = 0
        val rearmed = CompletableDeferred<Unit>()
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository()) {
            rearmCalls++
            rearmed.complete(Unit)
        }
        val target = vm.rows.first { it.size == 1 }[0]
        vm.openScheduleDialog(target)
        vm.scheduleDialog.first { it != null }
        vm.saveSchedule(
            DownloadScheduleEntity(downloadId = target.id, enabled = true, startMinutes = 0, stopMinutes = 60),
        )
        // The re-arm ran (after the persist — the row is scheduled).
        rearmed.await()
        assertEquals(1, rearmCalls)
        assertEquals(true, vm.rows.first { it[0].scheduled }[0].scheduled)
        // No download started: the re-arm never evaluates — it only
        // arms the alarm / fallback tick.
        assertTrue(commands.resumeCalls.isEmpty())
        assertTrue(commands.addCalls.isEmpty())
        // The dialog closed after the re-arm.
        assertNull(vm.scheduleDialog.first { it == null })
    }

    @Test
    fun removingAScheduleRearmsToo() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val commands = FakeListCommands(repo.observeAll())
        var rearmCalls = 0
        val rearmed = CompletableDeferred<Unit>()
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository()) {
            rearmCalls++
            rearmed.complete(Unit)
        }
        val target = vm.rows.first { it.size == 1 }[0]
        commands.setSchedule(
            DownloadScheduleEntity(downloadId = target.id, enabled = true, startMinutes = 0, stopMinutes = 60),
        )
        assertEquals(true, vm.rows.first { it[0].scheduled }[0].scheduled)
        vm.removeSchedule(target.id)
        // Removing the last schedule re-arms to nothing, which
        // cancels the fallback tick — one re-arm, no download.
        rearmed.await()
        assertEquals(1, rearmCalls)
        assertEquals(false, vm.rows.first { !it[0].scheduled }[0].scheduled)
        assertTrue(commands.resumeCalls.isEmpty())
        assertTrue(commands.addCalls.isEmpty())
    }

    @Test
    fun aFailingRearmDoesNotBreakTheSave() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository()) {
            throw IllegalStateException("alarm unavailable")
        }
        val target = vm.rows.first { it.size == 1 }[0]
        vm.openScheduleDialog(target)
        vm.scheduleDialog.first { it != null }
        vm.saveSchedule(
            DownloadScheduleEntity(downloadId = target.id, enabled = true, startMinutes = 0, stopMinutes = 60),
        )
        // The save still lands and the dialog still closes — the
        // next service start or boot re-arms instead.
        assertEquals(true, vm.rows.first { it[0].scheduled }[0].scheduled)
        assertNull(vm.scheduleDialog.first { it == null })
    }

    @Test
    fun factoryPassesTheRearmSeamToTheViewModel() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED))
        val commands = FakeListCommands(repo.observeAll())
        var rearmCalls = 0
        val rearmed = CompletableDeferred<Unit>()
        val factory = DownloadsListViewModelFactory(
            commands, listPrefs, AddDownloadTest.FakeQueueRepository(), LinkHealthStore(),
        ) {
            rearmCalls++
            rearmed.complete(Unit)
        }
        val vm = factory.create(DownloadsListViewModel::class.java)
        val target = vm.rows.first { it.size == 1 }[0]
        vm.saveSchedule(
            DownloadScheduleEntity(downloadId = target.id, enabled = true, startMinutes = 0, stopMinutes = 60),
        )
        rearmed.await()
        assertEquals(1, rearmCalls)
        assertEquals(true, vm.rows.first { it[0].scheduled }[0].scheduled)
    }

    // ---- Spec 025 UX-16: the file ops (row menu) ----

    @Test
    fun decryptAndMergeReportTheirOutcomeAsAMessage() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.COMPLETED))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        val target = vm.rows.first { it.size == 1 }[0]
        commands.fileOpResult = FileOpResult.Done("a.mp4.decrypted", "content://out")
        vm.decryptFile(target.id, "a2V5", "aXY=")
        assertEquals("Saved a.mp4.decrypted", vm.fileOpMessage.first { it != null })
        assertEquals(listOf(Triple(target.id, "a2V5", "aXY=")), commands.decryptCalls)
        commands.fileOpResult = FileOpResult.Failed("Decryption failed — the key or IV is wrong, or the file is corrupt")
        vm.mergeSplitFiles(target.id, force = true)
        assertEquals(
            "Decryption failed — the key or IV is wrong, or the file is corrupt",
            vm.fileOpMessage.first { it?.startsWith("Decryption failed") == true },
        )
        assertEquals(listOf(target.id to true), commands.mergeCalls)
    }

    @Test
    fun fileOpMessagesCoverEveryOutcome() {
        assertEquals("Saved out.bin", fileOpMessageFor(FileOpResult.Done("out.bin", "content://out")))
        assertEquals(
            "Saved out.bin — Merged without part 3",
            fileOpMessageFor(FileOpResult.Done("out.bin", "content://out", "Merged without part 3")),
        )
        assertEquals("No file to operate on", fileOpMessageFor(FileOpResult.NotFound))
        assertEquals("File operations are unavailable", fileOpMessageFor(FileOpResult.Unavailable))
        assertEquals("No split parts found for this file", fileOpMessageFor(FileOpResult.NoSplitParts))
        assertEquals(
            "Parts incomplete — missing part 3",
            fileOpMessageFor(FileOpResult.IncompleteParts(listOf(3))),
        )
        assertEquals("boom", fileOpMessageFor(FileOpResult.Failed("boom")))
    }

    @Test
    fun timeOfDayParsesAndFormats() {
        assertEquals(0, parseTimeOfDay("00:00"))
        assertEquals(570, parseTimeOfDay("09:30"))
        assertEquals(1439, parseTimeOfDay("23:59"))
        assertNull(parseTimeOfDay("24:00"))
        assertNull(parseTimeOfDay("09:60"))
        assertNull(parseTimeOfDay("9:30"))
        assertNull(parseTimeOfDay("09-30"))
        assertNull(parseTimeOfDay(""))
        assertEquals("09:30", formatMinutes(570))
        assertEquals("00:00", formatMinutes(0))
        assertEquals("23:59", formatMinutes(1439))
    }

    // ---- Spec 025 Batch G1 (UX-13/UX-14/UX-18): the bulk actions,
    // the row actions, the sort direction, and the export ----

    @Test
    fun removeFinishedCallsCommands() = runTest {
        val commands = FakeListCommands()
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        vm.removeFinished()
        assertEquals(1, commands.removeFinishedCalls)
    }

    @Test
    fun removeLeftoverPartsReportsCount() = runTest {
        val commands = FakeListCommands()
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        commands.removeLeftoverPartsResult = 3
        vm.removeLeftoverParts()
        assertEquals("Removed 3 leftover files", vm.fileOpMessage.first { it != null })
        commands.removeLeftoverPartsResult = 0
        vm.removeLeftoverParts()
        assertEquals("No leftover files found", vm.fileOpMessage.first { it == "No leftover files found" })
    }

    @Test
    fun moveUpAndDownSwapWithTheNeighbour() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED, createdAt = 1000))
        repo.addRow(row("b.mp4", DownloadStatus.QUEUED, createdAt = 2000))
        repo.addRow(row("c.mp4", DownloadStatus.QUEUED, createdAt = 3000))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        // DATE sort, newest first: [c, b, a].
        val rows = vm.rows.first { it.size == 3 }
        assertEquals(listOf("c.mp4", "b.mp4", "a.mp4"), rows.map { it.fileName })
        val bId = rows[1].id
        vm.moveUp(bId)
        assertEquals(listOf(bId to rows[0].id), commands.swapPriorityCalls)
        vm.moveDown(bId)
        assertEquals(listOf(bId to rows[0].id, bId to rows[2].id), commands.swapPriorityCalls)
        // The top row has nowhere to go; the bottom row neither.
        vm.moveUp(rows[0].id)
        vm.moveDown(rows[2].id)
        assertEquals(2, commands.swapPriorityCalls.size)
    }

    @Test
    fun sortReversedFlipsDateOrder() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.QUEUED, createdAt = 1000))
        repo.addRow(row("b.mp4", DownloadStatus.QUEUED, createdAt = 2000))
        repo.addRow(row("c.mp4", DownloadStatus.QUEUED, createdAt = 3000))
        val vm = viewModel(FakeListCommands(repo.observeAll()), AddDownloadTest.FakeQueueRepository())
        // Reset first (the prefs file is shared across tests): the
        // default order is newest first.
        vm.setSortReversed(false)
        assertEquals(
            listOf("c.mp4", "b.mp4", "a.mp4"),
            vm.rows.first { it.map { row -> row.fileName } == listOf("c.mp4", "b.mp4", "a.mp4") }.map { it.fileName },
        )
        vm.setSortReversed(true)
        assertEquals(
            listOf("a.mp4", "b.mp4", "c.mp4"),
            vm.rows.first { it.map { row -> row.fileName } == listOf("a.mp4", "b.mp4", "c.mp4") }.map { it.fileName },
        )
        assertEquals(true, vm.sortReversed.first { it })
    }

    @Test
    fun exportLinksBuildsNameUrlLines() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.COMPLETED))
        repo.addRow(row("b.mp4", DownloadStatus.COMPLETED))
        val commands = FakeListCommands(repo.observeAll())
        commands.exportLinksResult = listOf(
            "a.mp4" to "https://example.com/a.mp4",
            "b.mp4" to "https://example.com/b.mp4",
        )
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        vm.rows.first { it.size == 2 }
        vm.exportLinks()
        assertEquals(
            "a.mp4|https://example.com/a.mp4\nb.mp4|https://example.com/b.mp4",
            vm.exportText.first { it != null },
        )
    }

    @Test
    fun linkExpiredRowCarriesErrorReason() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("old.zip", DownloadStatus.FAILED, createdAt = 1000))
        repo.addRow(row("bad.zip", DownloadStatus.FAILED, createdAt = 2000))
        val commands = FakeListCommands(repo.observeAll())
        commands.summaries.value = listOf(
            DownloadSummary(
                id = 1, fileName = "old.zip", status = DownloadStatus.FAILED,
                downloadedBytes = 0, totalBytes = null, errorReason = "LINK_EXPIRED",
            ),
            DownloadSummary(
                id = 2, fileName = "bad.zip", status = DownloadStatus.FAILED,
                downloadedBytes = 0, totalBytes = null, errorReason = "NETWORK_ERROR",
            ),
        )
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        val rows = vm.rows.first { it.size == 2 }
        val expired = rows.first { it.fileName == "old.zip" }
        assertEquals("LINK_EXPIRED", expired.errorReason)
        assertEquals(true, expired.linkExpired)
        assertEquals("https://example.com/old.zip", expired.url)
        val other = rows.first { it.fileName == "bad.zip" }
        assertEquals("NETWORK_ERROR", other.errorReason)
        assertEquals(false, other.linkExpired)
    }

    @Test
    fun cardDataReachesRowUi() = runTest {
        // B24: kind, durable parts, playlist tally, host and queue
        // position must reach RowUi — the card renders from these.
        val repo = FakeListRepository()
        repo.addRow(
            row(
                "episode.mp4", DownloadStatus.QUEUED,
                createdAt = 1000, transferKind = TransferKind.PLAYLIST,
            ),
        )
        val commands = FakeListCommands(repo.observeAll())
        commands.summaries.value = listOf(
            DownloadSummary(
                id = 1, fileName = "episode.mp4", status = DownloadStatus.QUEUED,
                downloadedBytes = 0, totalBytes = null,
                transferKind = TransferKind.PLAYLIST,
                partProgress = listOf(1f, 0.5f),
                playlistSegmentsDone = 386,
                playlistSegmentsTotal = 431,
                host = "cdn.example.com",
                queuePosition = 2,
                updatedAt = 1234L,
            ),
        )
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        val rowUi = vm.rows.first { it.size == 1 }.single()
        assertEquals(TransferKind.PLAYLIST, rowUi.transferKind)
        assertEquals(listOf(1f, 0.5f), rowUi.partProgress)
        assertEquals(386, rowUi.playlistSegmentsDone)
        assertEquals(431, rowUi.playlistSegmentsTotal)
        assertEquals("cdn.example.com", rowUi.host)
        assertEquals(2, rowUi.queuePosition)
        assertEquals(1000L, rowUi.updatedAt)
    }

    // ---- Spec 025 §26 (`hidden`): the list exclusion + "Show hidden" ----

    @Test
    fun hiddenRowsExcludedByDefaultAndShownWithTheToggle() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("visible.mp4", DownloadStatus.COMPLETED, createdAt = 1000))
        repo.addRow(row("secret.mp4", DownloadStatus.COMPLETED, createdAt = 2000, hidden = true))
        val vm = viewModel(FakeListCommands(repo.observeAll()), AddDownloadTest.FakeQueueRepository())
        // The prefs file is shared across tests: reset first, then
        // wait for the rows to match — the write round-trips through
        // the real DataStore before the toggle flips.
        vm.setShowHidden(false)
        assertEquals(
            listOf("visible.mp4"),
            vm.rows.first { it.map { r -> r.fileName } == listOf("visible.mp4") }.map { it.fileName },
        )
        assertEquals(false, vm.showHidden.first { !it })
        vm.setShowHidden(true)
        assertEquals(
            listOf("secret.mp4", "visible.mp4"),
            vm.rows.first { it.size == 2 }.map { it.fileName },
        )
        assertEquals(true, vm.rows.first { it.size == 2 }.first { it.fileName == "secret.mp4" }.hidden)
        vm.setShowHidden(false)
        assertEquals(
            listOf("visible.mp4"),
            vm.rows.first { it.size == 1 }.map { it.fileName },
        )
    }

    @Test
    fun showHiddenPersistsAcrossViewModels() = runTest {
        // An isolated DataStore file: the class-level prefs file is
        // shared across tests, and another test may have toggled it.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ListPreferences(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("test_list_prefs_show_hidden") },
            ),
        )
        val queues = AddDownloadTest.FakeQueueRepository()
        val first = DownloadsListViewModel(FakeListCommands(), prefs, queues, LinkHealthStore())
        first.setShowHidden(true)
        assertEquals(true, first.showHidden.first { it })
        // "Reopen": a brand-new ViewModel over the same prefs.
        val second = DownloadsListViewModel(FakeListCommands(), prefs, queues, LinkHealthStore())
        assertEquals(true, second.showHidden.first { it })
        second.setShowHidden(false)
        assertEquals(false, second.showHidden.first { !it })
    }

    // ---- Spec 025 §26 (`fileMissing`): the row state + re-download ----

    @Test
    fun fileMissingRowShowsStateAndRedownloadWorks() = runTest {
        val repo = FakeListRepository()
        repo.addRow(
            row(
                "gone.mp4",
                DownloadStatus.COMPLETED,
                downloadedBytes = 100,
                totalBytes = 100,
                createdAt = 1000,
                fileMissing = true,
                publishedUri = "content://media/1",
            ),
        )
        repo.addRow(row("here.mp4", DownloadStatus.COMPLETED, createdAt = 2000))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        // The list runs the scan on start (the fake reports nothing
        // missing — the flag under test comes from the stored row).
        assertEquals(1, vm.rows.first { it.size == 2 }.count { it.fileMissing })
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText("gone.mp4").assertIsDisplayed()
        composeRule.onNodeWithTag("file-missing-indicator", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("File missing").assertIsDisplayed()
        composeRule.onNodeWithText("Re-download").assertIsDisplayed()
        composeRule.onNodeWithText("Re-download").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { commands.addCalls.isNotEmpty() }
        assertEquals(1, commands.addCalls.size)
        assertEquals("https://example.com/gone.mp4", commands.addCalls[0].url)
        assertEquals("gone.mp4", commands.addCalls[0].fileNameOverride)
        // The intact row shows no missing state.
        composeRule.onNodeWithText("here.mp4").assertIsDisplayed()
        composeRule.onAllNodesWithTag("file-missing-indicator", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun hiddenRowShowsHiddenMarkerWhenShown() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("secret.mp4", DownloadStatus.COMPLETED, createdAt = 1000, hidden = true))
        val vm = viewModel(FakeListCommands(repo.observeAll()), AddDownloadTest.FakeQueueRepository())
        vm.setShowHidden(true)
        vm.rows.first { it.size == 1 }
        composeRule.setContent {
            DownloadsListScreen(
                viewModel = vm,
                onAddClick = {},
                onDownloadClick = {},
                onCategoriesClick = {},
            )
        }
        composeRule.onNodeWithText("secret.mp4").assertIsDisplayed()
        composeRule.onNodeWithTag("hidden-indicator", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Hidden").assertIsDisplayed()
    }

    @Test
    fun forceStartAndRecheckCallCommands() = runTest {
        val repo = FakeListRepository()
        repo.addRow(row("a.mp4", DownloadStatus.COMPLETED))
        val commands = FakeListCommands(repo.observeAll())
        val vm = viewModel(commands, AddDownloadTest.FakeQueueRepository())
        val target = vm.rows.first { it.size == 1 }[0]
        vm.forceStart(target.id)
        assertEquals(listOf(target.id), commands.forceStartCalls)
        vm.recheck(target.id)
        assertEquals(listOf(target.id), commands.recheckCalls)
        assertEquals("Saved out.bin", vm.fileOpMessage.first { it != null })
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
                // A normal resumable parallel download: the row shows
                // the 8-segment bar and no "Resume: No" label.
                acceptRanges = true,
                transferKind = TransferKind.RANGE,
            ),
        )
        repo.addRow(
            row(
                "setup.zip",
                DownloadStatus.COMPLETED,
                downloadedBytes = 2_000_000_000L,
                totalBytes = 2_000_000_000L,
                createdAt = 2000,
                acceptRanges = true,
                transferKind = TransferKind.RANGE,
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
        // B24 card: size + speed + ETA share one meta line, the
        // state word sits under the percentage, and the fixed rail
        // carries PAUSE / OPEN labels.
        composeRule.onNodeWithText("953.7 MB / 1.9 GB", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("RUNNING").assertIsDisplayed()
        composeRule.onNodeWithText("50%", substring = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("1.0 MB/s", substring = true).assertCountEquals(2)
        composeRule.onNodeWithTag("segments-4", useUnmergedTree = true).assertIsDisplayed()
        // One fixed rail per card — running and done alike.
        composeRule.onAllNodesWithTag("download-action-rail", useUnmergedTree = true)
            .assertCountEquals(2)
        composeRule.onAllNodesWithText("Resume: No", substring = true).assertCountEquals(0)
        composeRule.onNodeWithText("setup.zip").assertIsDisplayed()
        composeRule.onNodeWithText("DONE").assertIsDisplayed()
        composeRule.onNodeWithText("OPEN").assertIsDisplayed()
        assertTrue(commands.addCalls.isEmpty())
    }

    @Test
    fun singleThreadedRowShowsStraightBarAndResumeNo() {
        // Build 14 phone verdict, improvements 1+2: a download on a
        // range-ignoring host runs single-stream — one straight bar
        // with the real progress (never 8 faked segments) and a
        // "Resume: No" label next to its size.
        val repo = FakeListRepository()
        repo.addRow(
            row(
                "stream.bin",
                DownloadStatus.RUNNING,
                downloadedBytes = 1_000_000_000L,
                totalBytes = 2_000_000_000L,
                createdAt = 1000,
                acceptRanges = false,
                transferKind = TransferKind.STREAM,
            ),
        )
        val commands = FakeListCommands(repo.observeAll())
        commands.summaries.value = listOf(
            DownloadSummary(
                id = 1,
                fileName = "stream.bin",
                status = DownloadStatus.RUNNING,
                downloadedBytes = 1_000_000_000L,
                totalBytes = 2_000_000_000L,
                bytesPerSecond = 1_048_576L,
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
        composeRule.onNodeWithText("stream.bin").assertIsDisplayed()
        composeRule.onNodeWithText("953.7 MB / 1.9 GB · Resume: No", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("progress-bar", useUnmergedTree = true).assertIsDisplayed()
        // 50% would be segments-4 on a parallel row — no segment
        // boxes at all on a single-threaded row.
        composeRule.onNodeWithTag("segments-4", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun batchAddPatternExpandsIntoTheLinkList() {
        var linksText by mutableStateOf("")
        composeRule.setContent {
            BatchAddScreen(
                linksText = linksText,
                onLinksTextChange = { linksText = it },
                results = emptyList(),
                probed = 0,
                total = 0,
                isProbing = false,
                queueCap = 8,
                runningCount = 0,
                onProbe = {},
                onAdd = {},
                onClear = {},
            )
        }
        composeRule.onNodeWithText("URL pattern").performTextInput(
            "https://example.com/part[1-3].zip",
        )
        composeRule.onNodeWithText("Expand").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            linksText.contains("https://example.com/part3.zip")
        }
        assertTrue(linksText.contains("https://example.com/part1.zip"))
        assertTrue(linksText.contains("https://example.com/part2.zip"))
        assertTrue(linksText.contains("https://example.com/part3.zip"))
        composeRule.onNodeWithText("Expanded to 3 links").assertIsDisplayed()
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
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = rowsFlow.map {
            BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue, reversed)
        }

        override suspend fun getBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): List<DownloadEntity> =
            BranchQueryBuilder.applyInMemory(rowsFlow.value, statuses, sort, groupByQueue, reversed)

        override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
            rowsFlow.value.filter { it.status == status }

        override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
            rowsFlow.value.filter { it.status in statuses }
        override suspend fun getPartPaths(): Set<String> =
            rowsFlow.value.map { it.partPath }.toSet()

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

        // Spec 025 G2 (§26): UI-level fake — resume records are an
        // engine concern; the list screen never reads them.
        override suspend fun clearRetriedInSession() {}
        override suspend fun getResumeRecord(downloadId: Long): ResumeRecord? = null
        override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? = null
        override suspend fun upsertResumeRecord(record: ResumeRecord) {}
        override suspend fun deleteResumeRecord(downloadId: Long) {}
        // Spec 025 UX-15: the list tests build their own schedule
        // fakes where needed; this repository never holds schedules.
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? = null
        override suspend fun upsertSchedule(entity: DownloadScheduleEntity) {}
        override suspend fun deleteSchedule(downloadId: Long) {}
        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = emptyFlow()

        override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) = Unit
        override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) = Unit
        // Full-suite gate (2026-12-12): the B10 DONE-bytes persist
        // added this single-column write to the interface; the list
        // screen never reads it, so the fake is a no-op like its
        // setStatus/setPriority siblings.
        override suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long) = Unit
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
        /** B21: stored rows by id, for the redownload kind check. */
        val entities = mutableMapOf<Long, DownloadEntity>()

        override fun list(): Flow<List<DownloadSummary>> = summaries

        // Gate fix 2026-11-28: the list ViewModel reads rows only
        // through commands now — the fake serves them from the same
        // in-memory rows the repo fake holds.
        override fun observeBranch(
            statuses: Set<DownloadStatus>?,
            sort: DownloadSort,
            groupByQueue: Boolean,
            reversed: Boolean,
        ): Flow<List<DownloadEntity>> = rows.map {
            BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue, reversed)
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

        // Spec 025 UX-15: the in-memory schedule store — the list
        // ViewModel's "Scheduled" indicator reads this flow.
        private val schedules = mutableMapOf<Long, DownloadScheduleEntity>()
        private val schedulesFlow = MutableStateFlow<List<DownloadScheduleEntity>>(emptyList())

        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = schedulesFlow
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
            schedules[downloadId]
        override suspend fun setSchedule(entity: DownloadScheduleEntity) {
            schedules[entity.downloadId] = entity
            schedulesFlow.value = schedules.values.toList()
        }
        override suspend fun clearSchedule(downloadId: Long) {
            schedules.remove(downloadId)
            schedulesFlow.value = schedules.values.toList()
        }

        // Spec 025 UX-16: the file ops are recorded, with a settable
        // result — the list ViewModel's message reads the result.
        val decryptCalls = mutableListOf<Triple<Long, String, String>>()
        val mergeCalls = mutableListOf<Pair<Long, Boolean>>()
        var fileOpResult: FileOpResult = FileOpResult.Done("out.bin", "content://out")
        override suspend fun decryptFile(id: Long, keyB64: String, ivB64: String): FileOpResult {
            decryptCalls += Triple(id, keyB64, ivB64)
            return fileOpResult
        }
        override suspend fun mergeSplitFiles(id: Long, force: Boolean): FileOpResult {
            mergeCalls += id to force
            return fileOpResult
        }
        var removeFinishedCalls = 0
        var removeLeftoverPartsResult = 0
        val swapPriorityCalls = mutableListOf<Pair<Long, Long>>()
        val forceStartCalls = mutableListOf<Long>()
        val recheckCalls = mutableListOf<Long>()
        // Spec 025 §26 (`fileMissing`): the scan is recorded, with a
        // settable result — the ViewModel runs it when the list starts.
        var scanMissingFilesCalls = 0
        var scanMissingFilesResult = 0
        override suspend fun scanMissingFiles(): Int {
            scanMissingFilesCalls++
            return scanMissingFilesResult
        }
        override suspend fun removeFinished() {
            removeFinishedCalls++
        }
        override suspend fun removeLeftoverParts(): Int = removeLeftoverPartsResult
        override suspend fun swapPriority(a: Long, b: Long) {
            swapPriorityCalls += a to b
        }
        override suspend fun forceStart(id: Long) {
            forceStartCalls += id
        }
        override suspend fun recheck(id: Long): FileOpResult {
            recheckCalls += id
            return fileOpResult
        }
        override suspend fun renameFile(id: Long, newName: String): FileOpResult = fileOpResult
        override suspend fun copyFile(id: Long): FileOpResult = fileOpResult
        override suspend fun moveFile(id: Long, destinationFolder: String): FileOpResult = fileOpResult
        override suspend fun exportLinks(ids: List<Long>): List<Pair<String, String>> = exportLinksResult
        var exportLinksResult: List<Pair<String, String>> = emptyList()
        override suspend fun replaceUrlAndResume(id: Long, newUrl: String, fileName: String, folder: String?, swPrepared: SwPreparedDrain?): Boolean = false

        override suspend fun get(id: Long): com.dreamsofts.neodm.data.DownloadEntity? = entities[id]
    }
}
