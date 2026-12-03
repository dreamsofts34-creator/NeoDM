package com.dreamsofts.neodm.downloads

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.data.CategoryRepository
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.ui.AddDownloadSheet
import com.dreamsofts.neodm.downloads.ui.AddDownloadViewModel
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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

/**
 * Phase 3.1 (T012/T015/T017, SC-3.1.1/3.1.2/3.1.3): the add-download
 * sheet — first URL extracted from shared text; no-URL text shows
 * "no link found" and creates no row; the probe card shows name /
 * size / Resumable; an HTML-trap probe shows a failure and creates
 * no row; Paste reads the foreground clipboard; an invalid URL is
 * rejected inline; a rename enqueues under the new name; a `.zip`
 * VIEW offers NeoDM while ordinary `https://` navigation does not.
 *
 * Robolectric + `createComposeRule` (the `ui-test-manifest` test
 * Activity). The ViewModel runs on an Unconfined test Main dispatcher
 * so `probeNow()` and the (zero-delay in tests) auto-probe execute
 * eagerly; production keeps the 400 ms debounce. No test execution
 * in this chunk — compile-check only; the combined Phase 3+4 gate
 * runs the suite.
 */
@RunWith(RobolectricTestRunner::class)
class AddDownloadTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private lateinit var commands: FakeDownloadCommands
    private lateinit var categories: FakeCategoryRepository
    private lateinit var queues: FakeQueueRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        commands = FakeDownloadCommands()
        categories = FakeCategoryRepository()
        queues = FakeQueueRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(debounceMs: Long = 0L) =
        AddDownloadViewModel(commands, categories, queues, debounceMs)

    private fun setSheet(vm: AddDownloadViewModel, initialUrl: String? = null) {
        composeRule.setContent {
            AddDownloadSheet(
                viewModel = vm,
                initialUrl = initialUrl,
                onDismiss = {},
                onAdded = {},
            )
        }
    }

    @Test
    fun firstUrlIsExtractedFromSharedTextAndProbed() {
        commands.probeResult = probeOk(
            url = "https://example.com/ubuntu.iso",
            fileName = "ubuntu.iso",
            totalBytes = 2_000_000_000L,
            rangeSupported = true,
        )
        val vm = viewModel()
        setSheet(vm)
        composeRule.onNodeWithTag("urlField").performTextInput(
            "check this out https://example.com/ubuntu.iso (latest)",
        )
        composeRule.waitUntil(5_000) { vm.probeState.value is AddDownloadViewModel.ProbeState.Ready }
        composeRule.onNodeWithText("ubuntu.iso").assertIsDisplayed()
        composeRule.onNodeWithText("1.9 GB").assertIsDisplayed()
        composeRule.onNodeWithText("Resumable").assertIsDisplayed()
        assertEquals(
            listOf("https://example.com/ubuntu.iso"),
            commands.probedUrls,
        )
    }

    @Test
    fun textWithNoUrlShowsNoLinkFoundAndAddsNothing() {
        val vm = viewModel()
        setSheet(vm)
        composeRule.onNodeWithTag("urlField").performTextInput("hello world, no link here")
        composeRule.onNodeWithText("No link found").assertIsDisplayed()
        composeRule.onNodeWithText("Start").assertIsNotEnabled()
        assertTrue(commands.addCalls.isEmpty())
        assertTrue(commands.probedUrls.isEmpty())
    }

    @Test
    fun htmlTrapProbeShowsFailureAndAddsNothing() {
        commands.probeResult = probeTrap(url = "https://example.com/page")
        val vm = viewModel()
        setSheet(vm)
        composeRule.onNodeWithTag("urlField").performTextInput("https://example.com/page")
        composeRule.waitUntil(5_000) { vm.probeState.value is AddDownloadViewModel.ProbeState.Failed }
        composeRule.onNodeWithText("This link opened a web page, not a file").assertIsDisplayed()
        composeRule.onNodeWithText("Start").assertIsNotEnabled()
        assertTrue(commands.addCalls.isEmpty())
    }

    @Test
    fun pasteReadsTheForegroundClipboard() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("shared", "https://example.com/file.zip"),
        )
        commands.probeResult = probeOk(
            url = "https://example.com/file.zip",
            fileName = "file.zip",
            totalBytes = 1024L,
            rangeSupported = false,
        )
        val vm = viewModel()
        setSheet(vm)
        composeRule.onNodeWithText("Paste").performClick()
        composeRule.waitUntil(5_000) { vm.probeState.value is AddDownloadViewModel.ProbeState.Ready }
        composeRule.onNodeWithText("file.zip").assertIsDisplayed()
        assertEquals(listOf("https://example.com/file.zip"), commands.probedUrls)
    }

    @Test
    fun invalidUrlIsRejectedInlineWithNoRow() {
        val vm = viewModel()
        setSheet(vm)
        composeRule.onNodeWithTag("urlField").performTextInput("htp:/broken")
        composeRule.onNodeWithText("No link found").assertIsDisplayed()
        composeRule.onNodeWithText("Start").assertIsNotEnabled()
        assertTrue(commands.addCalls.isEmpty())
    }

    @Test
    fun renameEnqueuesUnderTheNewName() {
        commands.probeResult = probeOk(
            url = "https://example.com/file.zip",
            fileName = "file.zip",
            totalBytes = 4096L,
            rangeSupported = true,
        )
        val vm = viewModel()
        setSheet(vm)
        composeRule.onNodeWithTag("urlField").performTextInput("https://example.com/file.zip")
        composeRule.waitUntil(5_000) { vm.probeState.value is AddDownloadViewModel.ProbeState.Ready }
        composeRule.onNodeWithTag("probeCard").performClick()
        composeRule.onNodeWithTag("fileNameField").performTextClearance()
        composeRule.onNodeWithTag("fileNameField").performTextInput("renamed.bin")
        composeRule.onNodeWithText("Save").performClick()
        composeRule.onNodeWithText("Start").assertIsEnabled()
        composeRule.onNodeWithText("Start").performClick()
        composeRule.waitUntil(5_000) { commands.addCalls.size == 1 }
        assertEquals("renamed.bin", commands.addCalls.single().fileNameOverride)
        assertEquals("https://example.com/file.zip", commands.addCalls.single().url)
    }

    @Test
    fun zipViewOffersNeoDmAndPlainHttpsNavigationDoesNot() {
        assertTrue(
            ViewTarget.isDownloadableViewTarget(
                "https://example.com/archive.zip",
                "application/zip",
            ),
        )
        assertTrue(
            ViewTarget.isDownloadableViewTarget(
                "https://example.com/archive.zip",
                null,
            ),
        )
        assertTrue(
            ViewTarget.isDownloadableViewTarget(
                "https://example.com/movie.mp4",
                "video/mp4",
            ),
        )
        assertEquals(
            false,
            ViewTarget.isDownloadableViewTarget(
                "https://example.com/article",
                "text/html",
            ),
        )
        assertEquals(
            false,
            ViewTarget.isDownloadableViewTarget(
                "https://example.com/",
                null,
            ),
        )
        assertEquals(
            false,
            ViewTarget.isDownloadableViewTarget(
                "https://example.com/photo.jpg",
                "image/jpeg",
            ),
        )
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

    private fun probeTrap(url: String) = ProbeResult(
        finalUrl = url,
        redirectTrail = emptyList(),
        totalBytes = null,
        rangeSupported = false,
        etag = null,
        etagWeak = null,
        lastModified = null,
        fileName = "page",
        mimeType = "text/html",
        isTrap = true,
        failureReason = "HTML_TRAP",
    )

    /** In-memory [DownloadCommands] — records probes/adds, adds no row. */
    class FakeDownloadCommands : DownloadCommands {
        var probeResult: ProbeResult = probeOkDefault()
        val probedUrls = mutableListOf<String>()
        val addCalls = mutableListOf<EnqueueRequest>()
        private var nextId = 1L
        private val summaries = MutableStateFlow<List<DownloadSummary>>(emptyList())

        override fun list(): Flow<List<DownloadSummary>> = summaries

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
        ): ProbeResult {
            probedUrls += url
            return probeResult
        }

        override suspend fun add(request: EnqueueRequest): Long {
            addCalls += request
            return nextId++
        }

        override suspend fun pause(id: Long) = Unit
        override suspend fun resume(id: Long) = Unit
        override suspend fun remove(id: Long, deleteFiles: Boolean) = Unit
        override suspend fun startQueue(queueId: Long?) = Unit
        override suspend fun stopQueue(queueId: Long?) = Unit
        // Spec 025 UX-15: the add sheet never reads schedules.
        override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = emptyFlow()
        override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? = null
        override suspend fun setSchedule(entity: DownloadScheduleEntity) = Unit
        override suspend fun clearSchedule(downloadId: Long) = Unit
        // Spec 025 UX-16: the add sheet never runs file ops.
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
        // Spec 025 §26 (`fileMissing`): the add sheet never scans published files.
        override suspend fun scanMissingFiles(): Int = 0

        override suspend fun get(id: Long): com.dreamsofts.neodm.data.DownloadEntity? = null

        private fun probeOkDefault() = ProbeResult(
            finalUrl = "https://example.com/file.bin",
            redirectTrail = emptyList(),
            totalBytes = null,
            rangeSupported = false,
            etag = null,
            etagWeak = null,
            lastModified = null,
            fileName = "file.bin",
            mimeType = null,
            isTrap = false,
            failureReason = null,
        )
    }

    class FakeCategoryRepository : CategoryRepository {
        private val items = MutableStateFlow(
            listOf(
                CategoryEntity(id = 1, name = "General", extensions = "", targetFolder = "Download"),
                CategoryEntity(
                    id = 2,
                    name = "Video",
                    extensions = "mp4,mkv,webm,mov",
                    targetFolder = "Movies",
                ),
            ),
        )

        override fun observeAll(): Flow<List<CategoryEntity>> = items
        override suspend fun getAll(): List<CategoryEntity> = items.first()
        override suspend fun get(id: Long): CategoryEntity? = items.value.find { it.id == id }
        override suspend fun getByName(name: String): CategoryEntity? =
            items.value.find { it.name == name }

        override suspend fun insert(category: CategoryEntity): Long {
            val id = (items.value.maxOfOrNull { it.id } ?: 0) + 1
            items.value += category.copy(id = id)
            return id
        }

        override suspend fun update(category: CategoryEntity) {
            items.value = items.value.map { if (it.id == category.id) category else it }
        }

        override suspend fun delete(id: Long) {
            items.value = items.value.filter { it.id != id }
        }
    }

    class FakeQueueRepository : QueueRepository {
        private val items = MutableStateFlow(
            listOf(
                QueueEntity(id = 1, name = "Main", isBuiltIn = true, maxConcurrent = 4),
                QueueEntity(id = 2, name = "Synchronization", isBuiltIn = true, maxConcurrent = 4),
            ),
        )

        override fun observeAll(): Flow<List<QueueEntity>> = items
        override suspend fun getAll(): List<QueueEntity> = items.first()
        override suspend fun get(id: Long): QueueEntity? = items.value.find { it.id == id }
        override suspend fun getByName(name: String): QueueEntity? =
            items.value.find { it.name == name }

        override suspend fun getMain(): QueueEntity? = items.value.find { it.name == "Main" }

        override suspend fun insert(queue: QueueEntity): Long {
            val id = (items.value.maxOfOrNull { it.id } ?: 0) + 1
            items.value += queue.copy(id = id)
            return id
        }

        override suspend fun update(queue: QueueEntity) {
            items.value = items.value.map { if (it.id == queue.id) queue else it }
        }

        override suspend fun reorder(queueId: Long?, orderedIds: List<Long>) = Unit

        override suspend fun delete(id: Long) {
            items.value = items.value.filter { it.id != id }
        }
    }
}
