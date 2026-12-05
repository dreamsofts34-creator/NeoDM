package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spec 025 G2 (§11 + §26): "smart download" resume-after-kill, the
 * per-session retry reset, and the per-download retry cap.
 *
 * The engine-level tests seed a RUNNING row (a download killed
 * mid-flight) and start a SECOND engine over the same repository —
 * the restart leg — whose startup reconcile rests the row at PAUSED
 * and whose smart-download step re-queues it when the pref is on.
 */
class SmartResumeTest {

    private var kit: EngineTestKit? = null
    private var server: ScenarioServer? = null
    private var extraScope: CoroutineScope? = null

    private val MiB = 1024L * 1024L

    @Before
    fun setUp() {
        val s = FakeHarness(8 * MiB)
        s.reset()
        server = s
        kit = EngineTestKit(s)
    }

    @After
    fun tearDown() {
        extraScope?.cancel()
        kit?.close()
        server?.close()
        kit = null
        server = null
        extraScope = null
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 180_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * Seeds a RUNNING row with 4 MiB of the 8 MiB file already on disk
     * (`.part` + a matching 1 MiB segment table), as if the app was
     * killed mid-download. Returns the row id.
     */
    private suspend fun seedKilledRow(): Long {
        k().engine.awaitReady()
        val total = srv().fileSize()
        val claimed = 4 * MiB
        val id = k().repository.insert(
            DownloadEntity(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                partPath = "",
                totalBytes = total,
                downloadedBytes = claimed,
                status = DownloadStatus.RUNNING,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, 1).copyOf(claimed.toInt()),
        )
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        val segSize = 1 * MiB
        var remaining = claimed
        for (i in 0 until 8) {
            val start = i * segSize
            val end = start + segSize - 1
            val segDownloaded = minOf(remaining, segSize).coerceAtLeast(0L)
            remaining -= segDownloaded
            k().repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = i,
                    startByte = start,
                    endByte = end,
                    downloadedBytes = segDownloaded,
                    state = if (segDownloaded == segSize) SegmentState.DONE else SegmentState.PENDING,
                ),
            )
        }
        return id
    }

    /** A second engine over the same repository — the restart leg. */
    private fun buildEngine2(scope: CoroutineScope): EngineImpl = EngineImpl(
        repository = k().repository,
        probeClient = k().probeClient,
        downloadClient = k().downloadClient,
        partDir = k().partDir,
        deviceProfile = k().deviceProfile,
        healthBus = k().healthBus,
        healLog = k().healLog,
        spacePreflight = k().spacePreflight,
        publisher = k().publisher,
        recovery = Recovery(
            k().repository,
            k().partDir,
            deletePending = { uri -> k().publisher.deletePending(uri) },
        ),
        scope = scope,
        linkRefresher = null,
        executionHost = null,
        faultHooks = null,
        engineSettings = k().engineSettings,
        workerDispatcher = k().workerDispatcher,
        hostHistory = k().hostHistory,
        transports = k().transports,
        ftpProbeClient = k().ftpProbeClient,
        proxyClientFactory = k().proxyClientFactory,
    )

    @Test
    fun `smart download on resumes a killed download from its durable offset`() = runBlocking {
        val id = seedKilledRow()
        val logBefore = srv().log().size
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2
        // FakeEngineSettings defaults smartDownload to true.
        val engine2 = buildEngine2(scope2)
        // Awaits engine2's ready: reconcile rests the row PAUSED, the
        // smart-download step re-queues it, promotion starts it.
        engine2.restartModule()
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().fileSize(), row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        // No byte fetched twice: the resume range starts at 4 MiB.
        val ranges = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { it.range }
        assertTrue(
            "resume must fetch from the 4 MiB offset, got $ranges",
            ranges.any { it.startsWith("bytes=4194304-") },
        )
        assertFalse(
            "the first half must not be re-downloaded, got $ranges",
            ranges.any { it.startsWith("bytes=0-") && it != "bytes=0-0" },
        )
    }

    /**
     * CI-fix-33 (CI run 47256931873): `restartModule()` while the
     * resumed download is RUNNING must not strand it. The restart's
     * second reconcile used to rest ANY RUNNING row at PAUSED — even
     * one with a live worker — and the worker then downloaded every
     * remaining byte but could not publish: `PAUSED → VERIFYING` is
     * an illegal transition, so `publishStep` returned silently and
     * the row sat PAUSED until the 180 s `awaitStatus` timed out
     * (the CI failure: 1 of 2427, the only failure in the run).
     *
     * The speed cap stretches the RUNNING window to seconds so the
     * interleaving is deterministic, not a scheduling race: the
     * worker is provably mid-download when the second restart runs.
     * On the unfixed tree this test times out (row stranded PAUSED);
     * with the fix it completes.
     */
    @Test
    fun `restart while a resumed download is running does not strand it`() = runBlocking {
        val id = seedKilledRow()
        // Cap the resume at 512 KiB/s so the 4 MiB remainder takes
        // ~8 s — the worker is definitely mid-download below.
        k().engine.setDownloadSpeedLimit(id, 512 * 1024)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2
        val engine2 = buildEngine2(scope2)
        engine2.restartModule()
        awaitStatus(id, DownloadStatus.RUNNING, timeoutMs = 30_000)
        // A second restart while the worker is live: reconcile must
        // leave a live worker's row alone. NOTE: the cap is deliberately
        // NOT removed here — an earlier version uncapped right after
        // this restart, and under full-suite load the test thread's
        // uncap (row column -> null) beat the worker's RUNNING-entry
        // cap read, so the worker never installed the bucket and the
        // test collapsed to ~0.1 s (full-suite run, 2026-12-04 04:51
        // XML) instead of the intended ~8 s window. With the cap left
        // on, the entry read is causally after the cap write, so the
        // ~8 s window is deterministic in every context; the download
        // simply takes ~8 s instead of ~1 s.
        engine2.restartModule()
        // CI-fix-38 (Fix 5): the 120 s COMPLETED bound is justified
        // against the worst-case chain, not the nominal ~8 s
        // transfer: if the worker's episode exhausts under load, the
        // queue-level delayed restart waits QUEUE_RETRY_DELAY_MS
        // (30 s) before re-driving, then the capped re-transfer takes
        // ~8 s (4 MiB at 512 KiB/s) — 38 s before CI scheduling delay
        // is counted at all. The old 60 s bound left ~22 s of load
        // margin; 120 s keeps the test a strand detector (a stranded
        // row never completes) without timing out on a slow-but-live
        // worker.
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = k().repository.get(id)!!
        assertEquals(srv().fileSize(), row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
    }

    @Test
    fun `smart download off leaves the killed download paused`() = runBlocking {
        val id = seedKilledRow()
        k().engineSettings.setSmartDownload(false)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2
        val engine2 = buildEngine2(scope2)
        engine2.restartModule()
        // Reconcile rested the row at PAUSED; with the pref off the
        // smart-download step must not move it.
        assertEquals(DownloadStatus.PAUSED, k().repository.get(id)!!.status)
        // Settle: a late start would flip it to QUEUED/RUNNING.
        delay(1_000)
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, row.status)
        assertEquals(4 * MiB, row.downloadedBytes)
    }

    @Test
    fun `retriedInSession resets at engine start`() = runBlocking {
        k().engine.awaitReady()
        val id = k().repository.insert(
            DownloadEntity(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                partPath = "",
                totalBytes = srv().fileSize(),
                downloadedBytes = 0,
                status = DownloadStatus.PAUSED,
                retriedInSession = true,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        assertTrue(k().repository.get(id)!!.retriedInSession)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2
        val engine2 = buildEngine2(scope2)
        engine2.restartModule()
        assertFalse(k().repository.get(id)!!.retriedInSession)
    }

    @Test
    fun `retryDelayMs honours the per-download maxAttempts cap`() {
        // maxRetries = 1: one retry is allowed (attempt 0), then none.
        assertNotNull(ErrorClassifier.retryDelayMs(null, null, 0, 0L, maxAttempts = 1))
        assertNull(ErrorClassifier.retryDelayMs(null, null, 1, 0L, maxAttempts = 1))
        // maxRetries = 3: attempts 0-2 get a delay, attempt 3 gets none.
        assertNotNull(ErrorClassifier.retryDelayMs(null, null, 2, 0L, maxAttempts = 3))
        assertNull(ErrorClassifier.retryDelayMs(null, null, 3, 0L, maxAttempts = 3))
        // Default cap (5): attempt 4 retries, attempt 5 does not.
        assertNotNull(
            ErrorClassifier.retryDelayMs(null, null, 4, 0L, maxAttempts = ErrorClassifier.MAX_ATTEMPTS_PER_EPISODE),
        )
        assertNull(
            ErrorClassifier.retryDelayMs(null, null, 5, 0L, maxAttempts = ErrorClassifier.MAX_ATTEMPTS_PER_EPISODE),
        )
    }
}
