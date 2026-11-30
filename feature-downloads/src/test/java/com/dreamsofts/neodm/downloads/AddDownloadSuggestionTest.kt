package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.data.CategoryRepository
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HashIndexDao
import com.dreamsofts.neodm.data.HashIndexEntity
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.ui.AddDownloadViewModel
import com.dreamsofts.neodm.engine.DownloadLookup
import com.dreamsofts.neodm.engine.DuplicateCheck
import com.dreamsofts.neodm.engine.DuplicateVerdict
import com.dreamsofts.neodm.runtime.PartialHashFetcher
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
 * Phase 6.2 + 6.3 (T023, T032; SC-6.2, SC-6.3): the add-dialog
 * suggestion (FR-625/FR-627) and the duplicate-warning state machine
 * (FR-632–FR-637) at the ViewModel level.
 *
 * Suggestion legs: the suggestion is shown after a successful probe
 * and seeds the editable file name; the user's edit wins (Start sends
 * the edited name); confirm-without-edit sends the suggestion; with
 * no categories the category suggestion is withheld (FR-627); with
 * NIA OFF there is no suggestion at all (FR-621 — the engine lives
 * behind the toggle).
 *
 * Warning legs: Start runs the cheap check first — SAME_URL /
 * SAME_NAME_SIZE shows the warning (original date, app-only scope)
 * and enqueues nothing; confirming a SAME_URL warning enqueues;
 * confirming a SAME_NAME_SIZE warning runs the partial hash — a
 * mismatch clears the warning and enqueues, a match upgrades the
 * warning to the hash stage and enqueues only on the second confirm;
 * dismissing enqueues nothing; with no duplicate, Start enqueues
 * directly (the Phase 3.1 behaviour, unchanged).
 *
 * Tests first (T023 written before T025/T032): the ViewModel does not
 * yet take the `niaEnabled` / `duplicateCheck` parameters, so this
 * file does not compile until they land. Robolectric + Unconfined
 * test Main (the `AddDownloadTest` pattern). No test execution in
 * this chunk; compile-check only, the combined Phase 6–7 gate runs
 * the suite.
 */
@RunWith(RobolectricTestRunner::class)
class AddDownloadSuggestionTest {

    private lateinit var commands: AddDownloadTest.FakeDownloadCommands
    private lateinit var categories: AddDownloadTest.FakeCategoryRepository
    private lateinit var queues: AddDownloadTest.FakeQueueRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        commands = AddDownloadTest.FakeDownloadCommands()
        categories = AddDownloadTest.FakeCategoryRepository()
        queues = AddDownloadTest.FakeQueueRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun probeOk(
        url: String,
        fileName: String,
        totalBytes: Long?,
        rangeSupported: Boolean,
    ) = ProbeResult(
        finalUrl = url,
        redirectTrail = emptyList(),
        totalBytes = totalBytes,
        rangeSupported = rangeSupported,
        etag = null,
        etagWeak = null,
        lastModified = null,
        fileName = fileName,
        mimeType = null,
        isTrap = false,
        failureReason = null,
    )

    private fun viewModel(
        niaEnabled: Flow<Boolean> = flowOf(true),
        duplicateCheck: DuplicateCheck? = null,
        categories: CategoryRepository = this.categories,
    ) = AddDownloadViewModel(
        commands = commands,
        categories = categories,
        queues = queues,
        probeDebounceMs = 0L,
        niaEnabled = niaEnabled,
        duplicateCheck = duplicateCheck,
    )

    /** A repository with no categories at all (FR-627 leg). */
    private class EmptyCategoryRepository : CategoryRepository {
        override fun observeAll(): Flow<List<CategoryEntity>> = flowOf(emptyList())
        override suspend fun getAll(): List<CategoryEntity> = emptyList()
        override suspend fun get(id: Long): CategoryEntity? = null
        override suspend fun getByName(name: String): CategoryEntity? = null
        override suspend fun insert(category: CategoryEntity): Long = 0
        override suspend fun update(category: CategoryEntity) = Unit
        override suspend fun delete(id: Long) = Unit
    }

    private class FakeLookup(private val rows: List<DownloadEntity>) : DownloadLookup {
        override suspend fun byId(id: Long): DownloadEntity? = rows.find { it.id == id }
        override suspend fun byUrl(url: String): List<DownloadEntity> =
            rows.filter { it.url == url || it.finalUrl == url }
        override suspend fun byNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity> =
            rows.filter { it.fileName == fileName && it.totalBytes == totalBytes }
    }

    private class FakeHashIndexDao : HashIndexDao {
        val rows = mutableMapOf<String, HashIndexEntity>()
        override suspend fun getBySha(sha256: String): HashIndexEntity? = rows[sha256]
        override suspend fun getByPartial(partialHash: String, sizeBytes: Long): HashIndexEntity? =
            rows.values.firstOrNull { it.partialHash == partialHash && it.sizeBytes == sizeBytes }
        override suspend fun upsert(entity: HashIndexEntity) {
            rows[entity.sha256] = entity
        }
        override suspend fun prune(downloadIds: List<Long>) {
            rows.entries.removeIf { it.value.downloadId in downloadIds }
        }
        override suspend fun deleteBySha(sha256: String) {
            rows.remove(sha256)
        }
    }

    private class FakeFetcher(var result: ByteArray? = null) : PartialHashFetcher {
        val requested = mutableListOf<Pair<String, Long>>()
        override suspend fun fetchPartialHash(url: String, totalBytes: Long): ByteArray? {
            requested += url to totalBytes
            return result
        }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun row(id: Long, url: String, fileName: String, totalBytes: Long?) =
        DownloadEntity(
            id = id,
            url = url,
            fileName = fileName,
            totalBytes = totalBytes,
            status = DownloadStatus.COMPLETED,
            partPath = "/tmp/part-$id",
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )

    private fun duplicateCheck(
        rows: List<DownloadEntity>,
        hashRows: List<HashIndexEntity> = emptyList(),
        fetcher: PartialHashFetcher? = null,
    ): DuplicateCheck {
        val dao = FakeHashIndexDao()
        hashRows.forEach { dao.rows[it.sha256] = it }
        return DuplicateCheck(FakeLookup(rows), dao, fetcher)
    }

    @Test
    fun suggestionSeedsTheEditableFileName() = runTest {
        val url = "https://dl.example.net/Show.S01E02.The.Beginning.720p.WEB-DL.mkv"
        commands.probeResult = probeOk(url, "Show.S01E02.The.Beginning.720p.WEB-DL.mkv", 100L, true)
        val vm = viewModel()
        vm.setUrl(url)
        vm.probeNow()
        val suggestion = vm.suggestion.first { it != null }
        assertEquals("Show S01E02 - The Beginning.mkv", suggestion?.suggestedName)
        assertTrue("every suggestion carries its reason", suggestion?.reason?.isNotBlank() == true)
        assertEquals("Video", suggestion?.suggestedCategory?.name)
        assertEquals("Show S01E02 - The Beginning.mkv", vm.fileName.first())
        assertEquals(2L, vm.categoryId.first())
    }

    @Test
    fun userEditWinsAndConfirmWithoutEditUsesTheSuggestion() = runTest {
        val url = "https://dl.example.net/Show.S01E02.720p.WEB-DL.mkv"
        commands.probeResult = probeOk(url, "Show.S01E02.720p.WEB-DL.mkv", 100L, true)
        val vm = viewModel()
        vm.setUrl(url)
        vm.probeNow()
        vm.suggestion.first { it != null }
        // Edit wins: Start sends the edited name.
        vm.setFileName("My Show.mkv")
        vm.start()
        assertEquals("My Show.mkv", commands.addCalls.single().fileNameOverride)
        // Confirm without edit: Start sends the suggestion.
        val vm2 = viewModel()
        vm2.setUrl(url)
        vm2.probeNow()
        vm2.suggestion.first { it != null }
        vm2.start()
        assertEquals("Show S01E02.mkv", commands.addCalls.last().fileNameOverride)
    }

    @Test
    fun noCategoriesWithholdsTheCategorySuggestion() = runTest {
        val url = "https://dl.example.net/Show.S01E02.720p.WEB-DL.mkv"
        commands.probeResult = probeOk(url, "Show.S01E02.720p.WEB-DL.mkv", 100L, true)
        val vm = viewModel(categories = EmptyCategoryRepository())
        vm.setUrl(url)
        vm.probeNow()
        val suggestion = vm.suggestion.first { it != null }
        assertEquals("Show S01E02.mkv", suggestion?.suggestedName)
        assertNull("FR-627: no categories yet — withhold, never guess", suggestion?.suggestedCategory)
    }

    @Test
    fun niaOffMeansNoSuggestion() = runTest {
        val url = "https://dl.example.net/Show.S01E02.720p.WEB-DL.mkv"
        commands.probeResult = probeOk(url, "Show.S01E02.720p.WEB-DL.mkv", 100L, true)
        val vm = viewModel(niaEnabled = flowOf(false))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        assertNull(vm.suggestion.value)
        assertEquals("Show.S01E02.720p.WEB-DL.mkv", vm.fileName.first())
    }

    @Test
    fun sameUrlWarningBlocksUntilConfirmed() = runTest {
        val url = "https://dl.example.com/movie.mp4"
        commands.probeResult = probeOk(url, "movie.mp4", 100L, true)
        val original = row(1, url, "movie.mp4", 100L)
        val vm = viewModel(duplicateCheck = duplicateCheck(listOf(original)))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        vm.start()
        val warning = vm.duplicateWarning.first { it != null }
        assertEquals(DuplicateVerdict.SAME_URL, warning?.verdict)
        assertEquals(1_000L, warning?.originalDateMs)
        assertTrue("no row enqueued while the warning stands", commands.addCalls.isEmpty())
        vm.confirmDuplicate()
        assertEquals("confirming enqueues", 1, commands.addCalls.size)
        assertNull(vm.duplicateWarning.value)
    }

    @Test
    fun sameNameSizeWarningClearsWhenThePartialHashDiffers() = runTest {
        val url = "https://b.example.com/data.bin"
        commands.probeResult = probeOk(url, "data.bin", 10L, true)
        val original = row(1, "https://a.example.com/data.bin", "data.bin", 10L)
        val partial = ByteArray(32) { (it + 1).toByte() }
        val hashRow = HashIndexEntity("cc".repeat(32), original.id, 10L, hex(partial))
        val fetcher = FakeFetcher(result = ByteArray(32) { (it + 9).toByte() })
        val vm = viewModel(duplicateCheck = duplicateCheck(listOf(original), listOf(hashRow), fetcher))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        vm.start()
        val warning = vm.duplicateWarning.first { it != null }
        assertEquals(DuplicateVerdict.SAME_NAME_SIZE, warning?.verdict)
        assertEquals(AddDownloadViewModel.DuplicateWarning.Stage.CHEAP, warning?.stage)
        assertTrue(commands.addCalls.isEmpty())
        vm.confirmDuplicate()
        // The partial hash differs: the warning clears and the add proceeds.
        assertEquals(1, fetcher.requested.size)
        assertEquals(1, commands.addCalls.size)
        assertNull(vm.duplicateWarning.value)
    }

    @Test
    fun sameNameSizeWarningUpgradesWhenThePartialHashMatches() = runTest {
        val url = "https://b.example.com/data.bin"
        commands.probeResult = probeOk(url, "data.bin", 10L, true)
        val original = row(1, "https://a.example.com/data.bin", "data.bin", 10L)
        val partial = ByteArray(32) { (it + 1).toByte() }
        val hashRow = HashIndexEntity("cc".repeat(32), original.id, 10L, hex(partial))
        val fetcher = FakeFetcher(result = partial)
        val vm = viewModel(duplicateCheck = duplicateCheck(listOf(original), listOf(hashRow), fetcher))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        vm.start()
        vm.duplicateWarning.first { it != null }
        vm.confirmDuplicate()
        // The partial hash matches: the warning upgrades, still no add.
        val upgraded = vm.duplicateWarning.first { it?.stage == AddDownloadViewModel.DuplicateWarning.Stage.HASH }
        assertEquals(DuplicateVerdict.PARTIAL_HASH_MATCH, upgraded?.verdict)
        assertEquals(1_000L, upgraded?.originalDateMs)
        assertTrue(commands.addCalls.isEmpty())
        // A warning never blocks: the second confirm proceeds.
        vm.confirmDuplicate()
        assertEquals(1, commands.addCalls.size)
        assertNull(vm.duplicateWarning.value)
    }

    @Test
    fun dismissingTheWarningEnqueuesNothing() = runTest {
        val url = "https://dl.example.com/movie.mp4"
        commands.probeResult = probeOk(url, "movie.mp4", 100L, true)
        val original = row(1, url, "movie.mp4", 100L)
        val vm = viewModel(duplicateCheck = duplicateCheck(listOf(original)))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        vm.start()
        vm.duplicateWarning.first { it != null }
        vm.dismissDuplicate()
        assertNull(vm.duplicateWarning.value)
        assertTrue(commands.addCalls.isEmpty())
    }

    @Test
    fun noDuplicateEnqueuesDirectly() = runTest {
        val url = "https://dl.example.com/fresh.mp4"
        commands.probeResult = probeOk(url, "fresh.mp4", 100L, true)
        val vm = viewModel(duplicateCheck = duplicateCheck(emptyList()))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        vm.start()
        assertNull(vm.duplicateWarning.value)
        assertEquals(1, commands.addCalls.size)
    }

    @Test
    fun rangeUnsupportedProceedsAfterConfirmWithoutARangedFetch() = runTest {
        val url = "https://b.example.com/data.bin"
        commands.probeResult = probeOk(url, "data.bin", 10L, false)
        val original = row(1, "https://a.example.com/data.bin", "data.bin", 10L)
        val fetcher = FakeFetcher(result = ByteArray(32) { 1 })
        val vm = viewModel(duplicateCheck = duplicateCheck(listOf(original), fetcher = fetcher))
        vm.setUrl(url)
        vm.probeNow()
        vm.probeState.first { it is AddDownloadViewModel.ProbeState.Ready }
        vm.start()
        vm.duplicateWarning.first { it != null }
        vm.confirmDuplicate()
        // The probe proved ranges unsupported: no ranged fetch, the add proceeds.
        assertTrue(fetcher.requested.isEmpty())
        assertEquals(1, commands.addCalls.size)
        assertNull(vm.duplicateWarning.value)
    }
}
