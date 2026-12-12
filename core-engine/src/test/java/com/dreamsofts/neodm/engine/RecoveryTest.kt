package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DatabaseHealth
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.PublishState
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.DownloadHttpClient
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.runtime.DefaultHealthBus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.InMemoryModuleRegistry
import com.dreamsofts.neodm.runtime.ModuleDescriptor
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.3 (T018): `Recovery.reconcile()` unit tests — idempotency
 * (double-run), per-download isolation, PAUSED/RETRY_WAIT clamping, and
 * `RecoveryReport` contents. Pure repository logic against the
 * in-memory repository; no harness needed.
 */
class RecoveryTest {

    private lateinit var tempDir: File
    private lateinit var partDir: File
    private lateinit var repository: InMemoryRepository
    private lateinit var playlistDao: InMemoryPlaylistSegmentDao
    private val deletedPending = mutableListOf<String>()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-recovery-test").toFile()
        partDir = File(tempDir, "parts").apply { mkdirs() }
        repository = InMemoryRepository()
        playlistDao = InMemoryPlaylistSegmentDao()
        deletedPending.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun recovery(repo: DownloadRepository = repository) =
        Recovery(repo, partDir, deletePending = { uri -> deletedPending.add(uri) })

    /**
     * B10 (CP-ENG-2): the same reconcile with the playlist segment
     * table wired in — the production shape ([EngineModule] passes
     * `db.playlistSegmentDao()`). The plain [recovery] above keeps
     * the old no-DAO behaviour (R7 pins that it is unchanged).
     */
    private fun recoveryWithPlaylist(repo: DownloadRepository = repository) =
        Recovery(
            repo,
            partDir,
            deletePending = { uri -> deletedPending.add(uri) },
            playlistSegmentDao = playlistDao,
        )

    /** One playlist segment: `tempBytes = null` = its temp file was deleted while the app was dead. */
    private data class PlaylistSegmentSpec(
        val tempBytes: Long?,
        val state: SegmentState = SegmentState.DONE,
    )

    /**
     * Seeds a playlist row + playlist segment rows and (optionally)
     * writes its joined `.part` file with [partLength] bytes.
     * Playlist rows never probe a total, so `totalBytes` is always
     * null — the byte comparison can never call one complete.
     */
    private suspend fun seedPlaylist(
        status: DownloadStatus,
        downloadedBytes: Long,
        segments: List<PlaylistSegmentSpec>,
        partLength: Long?,
        publishState: PublishState = PublishState.NONE,
        publishedUri: String? = null,
    ): Long {
        val id = repository.insert(
            DownloadEntity(
                url = "http://127.0.0.1:18080/master.m3u8",
                fileName = "playlist.ts",
                partPath = "",
                totalBytes = null,
                downloadedBytes = downloadedBytes,
                status = status,
                transferKind = TransferKind.PLAYLIST,
                publishState = publishState,
                publishedUri = publishedUri,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(partDir, "$id.part")
        repository.update(repository.get(id)!!.copy(partPath = partFile.absolutePath))
        for ((index, spec) in segments.withIndex()) {
            val tempFile = File(partDir, "$id.seg$index.tmp")
            if (spec.tempBytes != null) {
                tempFile.writeBytes(ByteArray(spec.tempBytes.toInt()) { (it % 256).toByte() })
            }
            playlistDao.insertAll(
                listOf(
                    PlaylistSegmentEntity(
                        downloadId = id,
                        segmentIndex = index,
                        url = "http://127.0.0.1:18080/seg$index.ts",
                        tempFile = tempFile.absolutePath,
                        state = spec.state,
                    ),
                ),
            )
        }
        if (partLength != null) {
            partFile.writeBytes(ByteArray(partLength.toInt()) { (it % 256).toByte() })
        }
        return id
    }

    private val now = 1_700_000_000_000L

    /**
     * Seeds a download row + segment rows and (optionally) writes its
     * `.part` file with [partLength] bytes. Segments are (startByte,
     * endByte, downloadedBytes, state). Validators default to a strong
     * ETag so the validator-pending finding does not fire unless the
     * test opts out.
     */
    private suspend fun seed(
        status: DownloadStatus,
        totalBytes: Long,
        downloadedBytes: Long,
        segments: List<SegmentSpec>,
        partLength: Long?,
        etag: String? = "\"$totalBytes-1\"",
        lastModified: String? = "Wed, 01 Jan 2025 00:00:00 GMT",
        publishState: PublishState = PublishState.NONE,
        publishedUri: String? = null,
        // Phase 2.11 (FR-1108): the wait reason a WAITING_NETWORK row
        // parks with (WIFI_ONLY / METERED_NOT_ALLOWED / CAPTIVE_PORTAL
        // / null for plain loss).
        errorReason: String? = null,
        // Phase 2.8 (T078): the retry time of a QUEUED re-try row.
        nextRetryAt: Long? = null,
    ): Long {
        val id = repository.insert(
            DownloadEntity(
                url = "http://127.0.0.1:18080/range-ok/file.bin",
                fileName = "file.bin",
                partPath = "",
                totalBytes = totalBytes,
                downloadedBytes = downloadedBytes,
                status = status,
                errorReason = errorReason,
                etag = etag,
                lastModified = lastModified,
                publishState = publishState,
                publishedUri = publishedUri,
                nextRetryAt = nextRetryAt,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(partDir, "$id.part")
        repository.update(repository.get(id)!!.copy(partPath = partFile.absolutePath))
        for ((index, spec) in segments.withIndex()) {
            repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = index,
                    startByte = spec.startByte,
                    endByte = spec.endByte,
                    downloadedBytes = spec.downloadedBytes,
                    state = spec.state,
                ),
            )
        }
        if (partLength != null) {
            partFile.writeBytes(ByteArray(partLength.toInt()) { (it % 256).toByte() })
        }
        return id
    }

    private data class SegmentSpec(
        val startByte: Long,
        val endByte: Long,
        val downloadedBytes: Long,
        val state: SegmentState = SegmentState.RUNNING,
    )

    private fun finding(report: RecoveryReport, id: Long): RecoveryFinding =
        report.perDownload.first { it.downloadId == id }

    @Test
    fun `reconcile twice returns an all-UNCHANGED second report and changes no row`() = runBlocking {
        // RUNNING with intact offsets; PAUSED with a truncated .part;
        // RETRY_WAIT with intact offsets; VERIFYING incomplete.
        val runningId = seed(
            status = DownloadStatus.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(
                SegmentSpec(0, 499, 400),
                SegmentSpec(500, 999, 100),
            ),
            partLength = 1000,
        )
        val pausedId = seed(
            status = DownloadStatus.PAUSED, totalBytes = 1000, downloadedBytes = 800,
            segments = listOf(SegmentSpec(0, 999, 800)),
            partLength = 400,
        )
        val retryId = seed(
            status = DownloadStatus.RETRY_WAIT, totalBytes = 1000, downloadedBytes = 300,
            segments = listOf(SegmentSpec(0, 999, 300)),
            partLength = 1000,
        )
        val verifyingId = seed(
            status = DownloadStatus.VERIFYING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 500,
        )
        val queuedId = seed(
            status = DownloadStatus.QUEUED, totalBytes = 1000, downloadedBytes = 0,
            segments = listOf(SegmentSpec(0, 999, 0, SegmentState.PENDING)),
            partLength = null,
        )

        val report1 = recovery().reconcile()
        assertEquals("all four covered rows plus nothing else", 4, report1.downloadsChecked)
        assertEquals(3, report1.downloadsRepaired)
        assertEquals(emptyList<Long>(), report1.republishIds)
        assertEquals(false, report1.corruptDatabase)
        assertTrue(report1.ranAtMs > 0)
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report1, runningId).finding)
        assertEquals(500L, finding(report1, runningId).bytesResumedFrom)
        assertEquals(RecoveryFindingKind.PART_TRUNCATED, finding(report1, pausedId).finding)
        assertEquals(400L, finding(report1, pausedId).bytesDiscarded)
        assertEquals(400L, finding(report1, pausedId).bytesResumedFrom)
        assertEquals(RecoveryFindingKind.UNCHANGED, finding(report1, retryId).finding)
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report1, verifyingId).finding)
        // The QUEUED row is untouched by reconcile.
        assertEquals(DownloadStatus.QUEUED, repository.get(queuedId)!!.status)
        assertEquals(DownloadStatus.PAUSED, repository.get(runningId)!!.status)
        assertEquals(DownloadStatus.PAUSED, repository.get(verifyingId)!!.status)
        assertEquals(400L, repository.get(pausedId)!!.downloadedBytes)
        assertEquals(400L, repository.getSegments(pausedId).single().downloadedBytes)
        assertEquals(DownloadStatus.RETRY_WAIT, repository.get(retryId)!!.status)

        // Second run: nothing left to repair — all UNCHANGED, and no row
        // changes at all (byte-identical segment tables and download rows,
        // including updatedAt — a no-op write would bump it).
        val segmentsBefore = listOf(runningId, pausedId, retryId, verifyingId, queuedId)
            .associateWith { repository.getSegments(it) }
        val rowsBefore = listOf(runningId, pausedId, retryId, verifyingId, queuedId)
            .associateWith { repository.get(it)!! }
        val report2 = recovery().reconcile()
        assertTrue(
            "second run must be all-UNCHANGED, got ${report2.perDownload}",
            report2.perDownload.all { it.finding == RecoveryFindingKind.UNCHANGED },
        )
        assertEquals(0, report2.downloadsRepaired)
        assertEquals(4, report2.downloadsChecked)
        for (id in segmentsBefore.keys) {
            assertEquals("segment table must be byte-identical after run 2", segmentsBefore[id], repository.getSegments(id))
            assertEquals("download row must be byte-identical after run 2", rowsBefore[id], repository.get(id))
        }
    }

    @Test
    fun `reconcile skips a RUNNING row with a live worker and still rests a dead one`() = runBlocking {
        // CI-fix-33: a RUNNING row with a live worker is a running
        // download, not a crash leftover — reconcile must leave it
        // (status, offsets, updatedAt) entirely alone, while a second
        // RUNNING row with no live worker still rests at PAUSED.
        val liveId = seed(
            status = DownloadStatus.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 1000,
        )
        val deadId = seed(
            status = DownloadStatus.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 1000,
        )
        val rowBefore = repository.get(liveId)!!
        val segmentsBefore = repository.getSegments(liveId)
        val report = recovery().reconcile(liveWorkerIds = setOf(liveId))
        assertEquals("only the dead row is checked", 1, report.downloadsChecked)
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, deadId).finding)
        assertEquals(DownloadStatus.PAUSED, repository.get(deadId)!!.status)
        // The live row is absent from the report, not merely UNCHANGED:
        // reconcile never saw it.
        assertTrue(
            "live row must not appear in the report",
            report.perDownload.none { it.downloadId == liveId },
        )
        assertEquals("live row must be byte-identical", rowBefore, repository.get(liveId))
        assertEquals("live segments must be byte-identical", segmentsBefore, repository.getSegments(liveId))
        assertEquals(DownloadStatus.RUNNING, repository.get(liveId)!!.status)
    }

    @Test
    fun `one download failing reconcile does not block the others and leaves its row untouched`() = runBlocking {
        val goodId = seed(
            status = DownloadStatus.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 1000,
        )
        val badId = seed(
            status = DownloadStatus.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 1000,
        )
        // A repository that throws when the failing download's segments
        // are read — the reconcile loop must record RECOVERY_FAILED for
        // it and continue to the good download.
        val failing = object : DownloadRepository by repository {
            override suspend fun getSegments(downloadId: Long): List<SegmentEntity> {
                if (downloadId == badId) throw IllegalStateException("injected: segments unreadable")
                return repository.getSegments(downloadId)
            }
        }
        val report = recovery(failing).reconcile()
        val bad = finding(report, badId)
        assertEquals(RecoveryFindingKind.RECOVERY_FAILED, bad.finding)
        assertTrue("the reason must be recorded, got ${bad.reason}", bad.reason!!.contains("segments unreadable"))
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, goodId).finding)
        assertEquals(1, report.downloadsRepaired)
        // The failed row is left in its pre-reconcile state.
        assertEquals(DownloadStatus.RUNNING, repository.get(badId)!!.status)
        assertEquals(500L, repository.get(badId)!!.downloadedBytes)
        assertEquals(DownloadStatus.PAUSED, repository.get(goodId)!!.status)
    }

    @Test
    fun `PAUSED and RETRY_WAIT rows are clamped when their part was deleted or truncated`() = runBlocking {
        val missingId = seed(
            status = DownloadStatus.PAUSED, totalBytes = 1000, downloadedBytes = 600,
            segments = listOf(SegmentSpec(0, 999, 600)),
            partLength = null,
        )
        val truncatedId = seed(
            status = DownloadStatus.RETRY_WAIT, totalBytes = 1000, downloadedBytes = 800,
            segments = listOf(SegmentSpec(0, 999, 800)),
            partLength = 400,
        )
        val report = recovery().reconcile()
        assertEquals(RecoveryFindingKind.PART_MISSING, finding(report, missingId).finding)
        assertEquals(600L, finding(report, missingId).bytesDiscarded)
        assertEquals(0L, finding(report, missingId).bytesResumedFrom)
        assertEquals(0L, repository.get(missingId)!!.downloadedBytes)
        assertEquals(0L, repository.getSegments(missingId).single().downloadedBytes)
        assertEquals(DownloadStatus.PAUSED, repository.get(missingId)!!.status)

        assertEquals(RecoveryFindingKind.PART_TRUNCATED, finding(report, truncatedId).finding)
        assertEquals(400L, finding(report, truncatedId).bytesDiscarded)
        assertEquals(400L, repository.get(truncatedId)!!.downloadedBytes)
        // RETRY_WAIT keeps its status (and nextRetryAt) — only the
        // offsets are clamped.
        assertEquals(DownloadStatus.RETRY_WAIT, repository.get(truncatedId)!!.status)
    }

    @Test
    fun `orphan publish is cleaned up and a complete VERIFYING download is queued to re-publish`() = runBlocking {
        val id = seed(
            status = DownloadStatus.PUBLISHING, totalBytes = 1000, downloadedBytes = 1000,
            segments = listOf(SegmentSpec(0, 999, 1000, SegmentState.DONE)),
            partLength = 1000,
            publishState = PublishState.PENDING_ENTRY,
            publishedUri = "file:///tmp/orphan-publish.bin",
        )
        val report = recovery().reconcile()
        assertEquals(listOf(id), report.republishIds)
        assertEquals(RecoveryFindingKind.REPUBLISH_QUEUED, finding(report, id).finding)
        assertEquals(0L, finding(report, id).bytesDiscarded)
        assertEquals(1000L, finding(report, id).bytesResumedFrom)
        assertEquals(listOf("file:///tmp/orphan-publish.bin"), deletedPending)
        val row = repository.get(id)!!
        assertEquals(DownloadStatus.VERIFYING, row.status)
        assertEquals(PublishState.NONE, row.publishState)
        assertNull(row.publishedUri)
    }

    // ---- T043 (US-7.3, Phase 2.7): PUBLISHING-crash recovery ----

    @Test
    fun `PUBLISHING orphan with intact part is resolved exactly once on recovery`() = runBlocking {
        val id = seed(
            status = DownloadStatus.PUBLISHING, totalBytes = 1000, downloadedBytes = 1000,
            segments = listOf(SegmentSpec(0, 999, 1000, SegmentState.DONE)),
            partLength = 1000,
            publishState = PublishState.PENDING_ENTRY,
            publishedUri = "file:///tmp/orphan-publish.bin",
        )
        // First reconcile: the orphan is resolved — the stale pending
        // entry is deleted and the row is queued to re-publish from the
        // intact part.
        val first = recovery().reconcile()
        assertEquals(listOf(id), first.republishIds)
        assertEquals(RecoveryFindingKind.REPUBLISH_QUEUED, finding(first, id).finding)
        assertEquals(listOf("file:///tmp/orphan-publish.bin"), deletedPending)
        val row = repository.get(id)!!
        assertEquals(DownloadStatus.VERIFYING, row.status)
        assertEquals(PublishState.NONE, row.publishState)
        assertNull(row.publishedUri)
        // Second reconcile: the resolution ran exactly once — no second
        // entry is deleted (there is no pending entry left to delete).
        // The row is still VERIFYING with a complete `.part`, so
        // reconcile keeps *reporting* it as republish-ready until the
        // engine republishes it; that re-report is not a second
        // resolution, and no second publish can come out of it (the
        // engine publishes a VERIFYING row once, then it is COMPLETED).
        deletedPending.clear()
        val second = recovery().reconcile()
        assertEquals(listOf(id), second.republishIds)
        assertEquals(RecoveryFindingKind.REPUBLISH_QUEUED, finding(second, id).finding)
        assertTrue(deletedPending.isEmpty())
        assertEquals(DownloadStatus.VERIFYING, repository.get(id)!!.status)
        assertEquals(PublishState.NONE, repository.get(id)!!.publishState)
        assertNull(repository.get(id)!!.publishedUri)
    }

    @Test
    fun `PUBLISHING orphan with damaged part has its entry deleted and rests cleanly at PAUSED`() =
        runBlocking {
            // Damaged .part: only 500 of the claimed 1000 bytes are on
            // disk. The orphan entry is deleted and the row rests at
            // PAUSED to re-download — "fails cleanly" means no dangling
            // pending entry and no stuck PUBLISHING row, not a FAILED row:
            // recovery never fails a download that can still resume.
            val id = seed(
                status = DownloadStatus.PUBLISHING, totalBytes = 1000, downloadedBytes = 1000,
                segments = listOf(SegmentSpec(0, 999, 1000, SegmentState.DONE)),
                partLength = 500,
                publishState = PublishState.PENDING_ENTRY,
                publishedUri = "file:///tmp/orphan-publish.bin",
            )
            val report = recovery().reconcile()
            assertEquals(emptyList<Long>(), report.republishIds)
            assertEquals(listOf("file:///tmp/orphan-publish.bin"), deletedPending)
            val row = repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, row.status)
            assertEquals(PublishState.NONE, row.publishState)
            assertNull(row.publishedUri)
            assertEquals(500L, row.downloadedBytes)
        }

    @Test
    fun `a completed download keeps its actualHash through reconcile`() = runBlocking {
        // FR-704: a completed download MUST NOT exist without its hash on
        // the row. Reconcile never touches COMPLETED rows — the hash
        // recorded at publish time survives startup recovery untouched.
        val id = seed(
            status = DownloadStatus.COMPLETED, totalBytes = 1000, downloadedBytes = 1000,
            segments = listOf(SegmentSpec(0, 999, 1000, SegmentState.DONE)),
            partLength = 1000,
        )
        repository.update(
            repository.get(id)!!.copy(
                actualHash = "a".repeat(64),
                publishedUri = "file:///tmp/published.bin",
                publishState = PublishState.DONE,
            ),
        )
        val report = recovery().reconcile()
        // COMPLETED rows are not in the reconcile set at all.
        assertTrue(report.perDownload.none { it.downloadId == id })
        val row = repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals("a".repeat(64), row.actualHash)
        assertEquals("file:///tmp/published.bin", row.publishedUri)
        assertEquals(PublishState.DONE, row.publishState)
    }

    @Test
    fun `a resumable download with no validator reports VALIDATOR_MISMATCH_PENDING`() = runBlocking {
        val id = seed(
            status = DownloadStatus.PAUSED, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 1000,
            etag = null,
            lastModified = null,
        )
        val report = recovery().reconcile()
        assertEquals(RecoveryFindingKind.VALIDATOR_MISMATCH_PENDING, finding(report, id).finding)
        assertEquals(500L, finding(report, id).bytesResumedFrom)
        // Offsets stand — recovery never re-probes.
        assertEquals(500L, repository.get(id)!!.downloadedBytes)
    }

    // ---- T033 (US3, Phase 2.4): REFRESHING_LINK recovery ----

    @Test
    fun `REFRESHING_LINK rows are clamped to trusted offsets with status untouched`() = runBlocking {
        val total = 2L * 1024 * 1024
        val trusted = 512L * 1024
        val id = seed(
            status = DownloadStatus.REFRESHING_LINK,
            totalBytes = total,
            downloadedBytes = total / 2,
            segments = listOf(
                SegmentSpec(0, total - 1, total / 2, SegmentState.RUNNING),
            ),
            // The .part holds only 512 KiB: the row claims 1 MiB.
            partLength = trusted,
        )
        val report = recovery().reconcile()
        val row = repository.get(id)!!
        // Clamped to the trusted offset, status untouched — the engine
        // re-enters the refresh wait on the next start, it does not
        // lose the parked state to a crash.
        assertEquals(DownloadStatus.REFRESHING_LINK, row.status)
        assertEquals(trusted, row.downloadedBytes)
        assertEquals(trusted, repository.getSegments(id).first().downloadedBytes)
        assertEquals(RecoveryFindingKind.PART_TRUNCATED, finding(report, id).finding)
        // Idempotent: a second reconcile changes nothing.
        val second = recovery().reconcile()
        assertEquals(RecoveryFindingKind.UNCHANGED, finding(second, id).finding)
        assertEquals(DownloadStatus.REFRESHING_LINK, repository.get(id)!!.status)
    }

    @Test
    fun `ready re-enters REFRESHING_LINK rows and re-emits LinkExpired once per start`() = runBlocking {
        // No EngineTestKit here on purpose: the kit spawns its own engine
        // (null refresher) whose ready() races this test — it fails a
        // parked REFRESHING_LINK row when no implementor is registered
        // (FR-010), so whichever engine's ready runs second finds no row
        // and the refresh-call count below goes racy. The plain repository
        // + directly built engines below are the only two starts, so the
        // count is exact.
        val publishedDir = File(tempDir, "published").apply { mkdirs() }
        val healthBus = DefaultHealthBus(
            InMemoryModuleRegistry().also {
                it.register(ModuleDescriptor("core-engine", safeModeEligible = true))
            },
        )
        val workerDispatcher = newWorkerDispatcher()
        try {
            val total = 2L * 1024 * 1024
            val id = repository.insert(
                DownloadEntity(
                    url = "http://127.0.0.1/old/file.bin",
                    fileName = "file.bin",
                    partPath = "",
                    totalBytes = total,
                    downloadedBytes = total / 2,
                    status = DownloadStatus.REFRESHING_LINK,
                    errorReason = "LINK_EXPIRED",
                    etag = "\"$total-1\"",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            // The refresher blocks forever: the row must stay parked in
            // REFRESHING_LINK across engine starts, and the refresh
            // await must be re-entered exactly once per start.
            val refreshCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val never = kotlinx.coroutines.CompletableDeferred<RefreshedLink?>()
            val refresher = LinkRefresher {
                refreshCalls.incrementAndGet()
                never.await()
            }
            // A gate for `ready`'s health check: `ready` re-emits
            // LinkExpired ~1 ms after construction (in-memory
            // reconcile is that fast), before a post-construction
            // collector can subscribe — and the shared flow replays
            // nothing, so the event is lost and the test times out
            // waiting for it. The gate holds `ready` at the health
            // check until the test's collector is subscribed (proven
            // by the synthetic StateChanged), then releases it; the
            // re-entry + re-emission still happen exactly once per
            // start. Same pattern as the refresher gate below.
            fun buildEngine(
                scope: kotlinx.coroutines.CoroutineScope,
                readyGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null,
            ): EngineImpl = EngineImpl(
                repository = repository,
                probeClient = OkHttpProbeClient(
                    okhttp3.OkHttpClient.Builder().followRedirects(false).build(),
                ),
                downloadClient = DownloadHttpClient.create(),
                partDir = partDir,
                deviceProfile = DeviceProfile(DeviceTier.MID, 2_000),
                healthBus = healthBus,
                healLog = HealLog(null),
                spacePreflight = FakeSpacePreflight(),
                publisher = FakePublisher(publishedDir),
                recovery = recovery(),
                linkRefresher = refresher,
                executionHost = null,
                faultHooks = null,
                scope = scope,
                delayMs = {},
                stallWatchdogThresholdMs = 2_000,
                resplittingEnabled = true,
                fsyncEnabled = true,
                engineSettings = FakeEngineSettings(),
                workerDispatcher = workerDispatcher,
                healthCheck = readyGate?.let { gate ->
                    {
                        gate.await()
                        DatabaseHealth.Healthy
                    }
                },
            )

            // Start 1: ready() re-enters the wait (refresher called
            // once) and re-emits LinkExpired once.
            val scope1 = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val readyGate1 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val engine1 = buildEngine(scope1, readyGate1)
            val events1 = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val job1 = scope1.launch {
                engine1.observe(id).collect { events1.add(it) }
            }
            // Release `ready` only once the collector is subscribed
            // (the synthetic StateChanged proves it); otherwise the
            // LinkExpired re-emission fires before anyone listens.
            kotlinx.coroutines.withTimeout(30_000) {
                while (events1.isEmpty()) kotlinx.coroutines.delay(50)
            }
            readyGate1.complete(Unit)
            kotlinx.coroutines.withTimeout(30_000) {
                while (refreshCalls.get() < 1) kotlinx.coroutines.delay(50)
            }
            kotlinx.coroutines.withTimeout(30_000) {
                while (events1.none { it is DownloadEvent.LinkExpired }) kotlinx.coroutines.delay(50)
            }
            assertEquals(DownloadStatus.REFRESHING_LINK, repository.get(id)?.status)
            job1.cancel()
            scope1.cancel()

            // Start 2: the wait is re-entered exactly once more.
            val scope2 = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val readyGate2 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val engine2 = buildEngine(scope2, readyGate2)
            val events2 = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val job2 = scope2.launch {
                engine2.observe(id).collect { events2.add(it) }
            }
            kotlinx.coroutines.withTimeout(30_000) {
                while (events2.isEmpty()) kotlinx.coroutines.delay(50)
            }
            readyGate2.complete(Unit)
            kotlinx.coroutines.withTimeout(30_000) {
                while (refreshCalls.get() < 2) kotlinx.coroutines.delay(50)
            }
            kotlinx.coroutines.withTimeout(30_000) {
                while (events2.none { it is DownloadEvent.LinkExpired }) kotlinx.coroutines.delay(50)
            }
            assertEquals(DownloadStatus.REFRESHING_LINK, repository.get(id)?.status)
            assertEquals("one refresh await per start", 2, refreshCalls.get())
            job2.cancel()
            scope2.cancel()
        } finally {
            (workerDispatcher as? kotlinx.coroutines.ExecutorCoroutineDispatcher)?.close()
        }
    }

    // ---- T063 (US-11.1, Phase 2.11, FR-1108): WAITING_NETWORK recovery ----

    @Test
    fun `WAITING_NETWORK rows stay waiting through recovery with offsets clamped`() = runBlocking {
        // Intact offsets: untouched, reason kept.
        val waitingId = seed(
            status = DownloadStatus.WAITING_NETWORK, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(
                SegmentSpec(0, 499, 400),
                SegmentSpec(500, 999, 100),
            ),
            partLength = 1000,
            errorReason = "WIFI_ONLY",
        )
        // Truncated .part: offsets clamped to the part length, status and
        // reason untouched — recovery never fails a resumable download.
        val truncatedId = seed(
            status = DownloadStatus.WAITING_NETWORK, totalBytes = 1000, downloadedBytes = 800,
            segments = listOf(SegmentSpec(0, 999, 800)),
            partLength = 400,
            errorReason = "METERED_NOT_ALLOWED",
        )
        val report = recovery().reconcile()
        assertEquals(RecoveryFindingKind.UNCHANGED, finding(report, waitingId).finding)
        assertEquals(0L, finding(report, waitingId).bytesDiscarded)
        assertEquals(500L, finding(report, waitingId).bytesResumedFrom)
        val waitingRow = repository.get(waitingId)!!
        assertEquals(DownloadStatus.WAITING_NETWORK, waitingRow.status)
        assertEquals("WIFI_ONLY", waitingRow.errorReason)
        assertEquals(500L, waitingRow.downloadedBytes)

        assertEquals(RecoveryFindingKind.PART_TRUNCATED, finding(report, truncatedId).finding)
        assertEquals(400L, finding(report, truncatedId).bytesDiscarded)
        assertEquals(400L, repository.get(truncatedId)!!.downloadedBytes)
        val truncatedRow = repository.get(truncatedId)!!
        assertEquals(DownloadStatus.WAITING_NETWORK, truncatedRow.status)
        assertEquals("METERED_NOT_ALLOWED", truncatedRow.errorReason)
        // The row stays waiting: the engine re-evaluates it against the
        // live network at ready() and resumes it when the rule allows —
        // recovery itself never auto-starts a download (FR-1108, T048).
        assertTrue(report.republishIds.isEmpty())
    }

    // ---- Phase 2.8 (T078, US-8.4, FR-809/FR-810) ----

    @Test
    fun `reboot leaves every row and durable offset and starts nothing`() = runBlocking {
        // Simulated reboot: a crashed RUNNING row with an intact .part,
        // a QUEUED re-try row whose nextRetryAt is already past, and an
        // intact PAUSED row.
        val runningId = seed(
            status = DownloadStatus.RUNNING, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(
                SegmentSpec(0, 499, 400),
                SegmentSpec(500, 999, 100),
            ),
            partLength = 1000,
        )
        val queuedId = seed(
            status = DownloadStatus.QUEUED, totalBytes = 1000, downloadedBytes = 0,
            segments = listOf(SegmentSpec(0, 999, 0)),
            partLength = 0,
            // Past: due — and still not auto-started by recovery.
            nextRetryAt = now - 1_000,
        )
        val pausedId = seed(
            status = DownloadStatus.PAUSED, totalBytes = 1000, downloadedBytes = 500,
            segments = listOf(SegmentSpec(0, 999, 500)),
            partLength = 1000,
        )
        val report = recovery().reconcile()
        // Nothing moved to RUNNING or PROBING: recovery starts nothing.
        for (id in listOf(runningId, queuedId, pausedId)) {
            val row = repository.get(id)!!
            assertTrue(row.status != DownloadStatus.RUNNING && row.status != DownloadStatus.PROBING)
        }
        // The crashed RUNNING row rests at PAUSED (T048) with its
        // durable offset intact.
        val runningRow = repository.get(runningId)!!
        assertEquals(DownloadStatus.PAUSED, runningRow.status)
        assertEquals(500L, runningRow.downloadedBytes)
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, runningId).finding)
        // The QUEUED row is not even in the report — recovery never
        // fetched it — and is untouched: status, offset, retry time.
        assertTrue(report.perDownload.none { it.downloadId == queuedId })
        val queuedRow = repository.get(queuedId)!!
        assertEquals(DownloadStatus.QUEUED, queuedRow.status)
        assertEquals(0L, queuedRow.downloadedBytes)
        assertEquals(now - 1_000, queuedRow.nextRetryAt)
        // The PAUSED row is untouched.
        val pausedRow = repository.get(pausedId)!!
        assertEquals(DownloadStatus.PAUSED, pausedRow.status)
        assertEquals(500L, pausedRow.downloadedBytes)
    }

    @Test
    fun `QUEUED row with a past nextRetryAt is untouched by recovery`() = runBlocking {
        val queuedId = seed(
            status = DownloadStatus.QUEUED, totalBytes = 1000, downloadedBytes = 0,
            segments = listOf(SegmentSpec(0, 999, 0)),
            partLength = 0,
            nextRetryAt = now - 1_000,
        )
        val report = recovery().reconcile()
        // Recovery never auto-starts: the row is not even in the report.
        assertTrue(report.perDownload.none { it.downloadId == queuedId })
        val row = repository.get(queuedId)!!
        assertEquals(DownloadStatus.QUEUED, row.status)
        assertEquals(now - 1_000, row.nextRetryAt)
        assertEquals(0L, row.downloadedBytes)
    }

    @Test
    fun `resume starts a QUEUED row that recovery left alone`() = runBlocking {
        val server = HarnessEnv.create()
        server.reset()
        val kit = EngineTestKit(server)
        try {
            val total = server.fileSize()
            val nowMs = System.currentTimeMillis()
            val id = kit.repository.insert(
                DownloadEntity(
                    url = server.url("range-ok"),
                    finalUrl = server.url("range-ok"),
                    fileName = "file.bin",
                    mimeType = "application/octet-stream",
                    totalBytes = total,
                    etag = "\"$total-1\"",
                    lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                    transferKind = TransferKind.RANGE,
                    status = DownloadStatus.QUEUED,
                    partPath = "",
                    downloadedBytes = 0,
                    // A FUTURE nextRetryAt isolates resume() from
                    // ready()'s 2.4 auto-start loop (which only starts
                    // past-due rows): the past-due row's recovery
                    // behaviour is pinned by the pure-recovery legs
                    // above, and this leg proves resume() — the tap —
                    // starts the queue.
                    nextRetryAt = nowMs + 60_000,
                    createdAt = nowMs,
                    updatedAt = nowMs,
                ),
            )
            val partFile = File(kit.partDir, "$id.part")
            partFile.writeBytes(ByteArray(0))
            kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
            kit.repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = 0,
                    startByte = 0,
                    endByte = total - 1,
                    downloadedBytes = 0,
                    state = SegmentState.PENDING,
                ),
            )
            // Recovery over the same repository leaves the row alone…
            val report = Recovery(kit.repository, kit.partDir, deletePending = {}).reconcile()
            assertTrue(report.perDownload.none { it.downloadId == id })
            assertEquals(DownloadStatus.QUEUED, kit.repository.get(id)!!.status)
            // …and the resume tap starts it (it runs to completion
            // from offset 0 on the fake harness).
            kit.engine.resume(id)
            withTimeout(60_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (row != null && row.status == DownloadStatus.COMPLETED) return@withTimeout
                    delay(50)
                }
            }
        } finally {
            kit.close()
            server.close()
        }
    }

    // ---- Phase 2.12 (T085): a DONE segment clamped short reopens ----

    @Test
    fun `clamping a DONE segment short of its length reopens it for re-download`() = runBlocking {
        // A `.part` truncated after segments completed: the DONE
        // segment the file no longer holds must go back to PENDING,
        // or the engine's resume (which only runs non-DONE segments)
        // would skip it and leave a hole — the download would fail
        // the hash check at publish instead of healing.
        val id = seed(
            status = DownloadStatus.PAUSED, totalBytes = 1000, downloadedBytes = 1000,
            segments = listOf(
                SegmentSpec(0, 499, 500, SegmentState.DONE),
                SegmentSpec(500, 999, 500, SegmentState.DONE),
            ),
            partLength = 600,
        )
        val report = recovery().reconcile()
        assertEquals(RecoveryFindingKind.PART_TRUNCATED, finding(report, id).finding)
        assertEquals(400L, finding(report, id).bytesDiscarded)
        assertEquals(600L, finding(report, id).bytesResumedFrom)
        assertEquals(600L, repository.get(id)!!.downloadedBytes)
        val segments = repository.getSegments(id)
        // The intact DONE segment stays DONE.
        assertEquals(SegmentState.DONE, segments[0].state)
        assertEquals(500L, segments[0].downloadedBytes)
        // The damaged DONE segment is clamped AND reopened.
        assertEquals(SegmentState.PENDING, segments[1].state)
        assertEquals(100L, segments[1].downloadedBytes)
    }

    // ---- B10 (CP-ENG-2, P1-ENG-4 / P2-ENG-7): playlist rows ----

    @Test
    fun `killed RUNNING playlist row keeps its DONE bytes instead of showing 0`() = runBlocking {
        // 3/5 segments DONE (100 + 200 + 300 on disk), 2 PENDING,
        // no `.part` yet — the join has not run. The old fallback
        // trusted 0 here (empty RANGE table, no part file) and the
        // list showed 0 bytes with 300/324 segments DONE.
        val id = seedPlaylist(
            status = DownloadStatus.RUNNING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = 300),
                PlaylistSegmentSpec(tempBytes = null, state = SegmentState.PENDING),
                PlaylistSegmentSpec(tempBytes = null, state = SegmentState.PENDING),
            ),
            partLength = null,
        )
        val report = recoveryWithPlaylist().reconcile()
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, id).finding)
        assertEquals(600L, finding(report, id).bytesResumedFrom)
        assertEquals(DownloadStatus.PAUSED, repository.get(id)!!.status)
        assertEquals(600L, repository.get(id)!!.downloadedBytes)
        assertEquals(3, playlistDao.countDone(id))
    }

    @Test
    fun `a DONE playlist segment whose temp vanished while dead is PENDING after reconcile`() = runBlocking {
        // Segment 2 is DONE in the table but its temp file was
        // deleted while the app was dead. Reconcile must reopen it
        // (the T085 rule, playlist shape) and clamp the row to the
        // surviving temps (100 + 200) — before any worker starts.
        val id = seedPlaylist(
            status = DownloadStatus.RUNNING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = null),
                PlaylistSegmentSpec(tempBytes = null, state = SegmentState.PENDING),
                PlaylistSegmentSpec(tempBytes = null, state = SegmentState.PENDING),
            ),
            partLength = null,
        )
        val report = recoveryWithPlaylist().reconcile()
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, id).finding)
        // Gate fix 2026-12-12 (B10 gate): the old expectations
        // (200 discarded / 400 resumed) mis-added the fixture —
        // surviving temps are 100 + 200 = 300, so the vanished
        // segment held 600 − 300 = 300 bytes, not 200. The clamp
        // (Σ DONE temp lengths) is correct; the arithmetic was not.
        assertEquals(300L, finding(report, id).bytesDiscarded)
        assertEquals(300L, finding(report, id).bytesResumedFrom)
        assertEquals(DownloadStatus.PAUSED, repository.get(id)!!.status)
        assertEquals(300L, repository.get(id)!!.downloadedBytes)
        val segments = playlistDao.getSegments(id)
        assertEquals(SegmentState.DONE, segments[0].state)
        assertEquals(SegmentState.DONE, segments[1].state)
        assertEquals(SegmentState.PENDING, segments[2].state)
        assertEquals(2, playlistDao.countDone(id))
    }

    @Test
    fun `VERIFYING playlist row with a complete part and all segments DONE is queued for republish`() = runBlocking {
        val id = seedPlaylist(
            status = DownloadStatus.VERIFYING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = 300),
            ),
            partLength = 600,
        )
        val report = recoveryWithPlaylist().reconcile()
        assertEquals(listOf(id), report.republishIds)
        assertEquals(RecoveryFindingKind.REPUBLISH_QUEUED, finding(report, id).finding)
        assertEquals(DownloadStatus.VERIFYING, repository.get(id)!!.status)
        assertEquals(600L, repository.get(id)!!.downloadedBytes)
    }

    @Test
    fun `VERIFYING playlist row with a missing part goes to PAUSED instead of republishing`() = runBlocking {
        // The join's output was deleted while dead: the part-missing
        // signal still fires for VERIFYING playlist rows, and the
        // row rests at PAUSED so resume re-joins it.
        val id = seedPlaylist(
            status = DownloadStatus.VERIFYING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = 300),
            ),
            partLength = null,
        )
        val report = recoveryWithPlaylist().reconcile()
        assertEquals(emptyList<Long>(), report.republishIds)
        assertEquals(RecoveryFindingKind.PART_MISSING, finding(report, id).finding)
        assertEquals(DownloadStatus.PAUSED, repository.get(id)!!.status)
    }

    @Test
    fun `VERIFYING playlist row that lost a temp while dead goes to PAUSED, not PART_TRUNCATED`() = runBlocking {
        // The `.part` is intact but one DONE segment's temp is gone.
        // The republish test must fail (not all DONE after the clamp
        // reopened it), and the kind must be the honest KILLED_RUNNING
        // — `bytesDiscarded` here measures temp loss, not part loss,
        // so PART_TRUNCATED would be a lie about an intact part.
        val id = seedPlaylist(
            status = DownloadStatus.VERIFYING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = null),
            ),
            partLength = 600,
        )
        val report = recoveryWithPlaylist().reconcile()
        assertEquals(emptyList<Long>(), report.republishIds)
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, id).finding)
        assertEquals(DownloadStatus.PAUSED, repository.get(id)!!.status)
        // Gate fix 2026-12-12 (B10 gate): surviving temps are
        // 100 + 200 = 300 — the vanished segment held 300 bytes,
        // not 200 (same mis-addition as the PENDING-after-reconcile
        // leg above). The clamp is correct.
        assertEquals(300L, repository.get(id)!!.downloadedBytes)
        assertEquals(SegmentState.PENDING, playlistDao.getSegments(id)[2].state)
    }

    @Test
    fun `VERIFYING playlist orphan republishes and its stale pending entry is deleted exactly once`() = runBlocking {
        val uri = "content://media/external/downloads/123"
        val id = seedPlaylist(
            status = DownloadStatus.VERIFYING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = 300),
            ),
            partLength = 600,
            publishState = PublishState.PENDING_ENTRY,
            publishedUri = uri,
        )
        val report1 = recoveryWithPlaylist().reconcile()
        assertEquals(listOf(id), report1.republishIds)
        assertEquals(RecoveryFindingKind.REPUBLISH_QUEUED, finding(report1, id).finding)
        assertEquals(listOf(uri), deletedPending)
        assertEquals(PublishState.NONE, repository.get(id)!!.publishState)
        assertNull(repository.get(id)!!.publishedUri)
        // Second reconcile: the entry is gone, so the resolution
        // runs exactly once — but the row is still VERIFYING and
        // complete, so it stays queued for republish.
        val report2 = recoveryWithPlaylist().reconcile()
        assertEquals(listOf(id), report2.republishIds)
        assertEquals(listOf(uri), deletedPending)
    }

    @Test
    fun `VERIFYING playlist row without the segment table keeps the old behaviour`() = runBlocking {
        // No-DAO fallback (plain recovery()): the playlist-aware
        // branches never run, so a VERIFYING playlist row still
        // goes to PAUSED and is never queued for republish — the
        // old behaviour is preserved where the table is unavailable.
        val id = seedPlaylist(
            status = DownloadStatus.VERIFYING,
            downloadedBytes = 600,
            segments = listOf(
                PlaylistSegmentSpec(tempBytes = 100),
                PlaylistSegmentSpec(tempBytes = 200),
                PlaylistSegmentSpec(tempBytes = 300),
            ),
            partLength = 600,
        )
        val report = recovery().reconcile()
        assertEquals(emptyList<Long>(), report.republishIds)
        assertEquals(RecoveryFindingKind.KILLED_RUNNING, finding(report, id).finding)
        assertEquals(DownloadStatus.PAUSED, repository.get(id)!!.status)
    }
}
