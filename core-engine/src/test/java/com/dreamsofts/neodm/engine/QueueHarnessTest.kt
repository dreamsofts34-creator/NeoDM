package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 3.4 queue-system harness tests (T033, T038; FR-3.4-01–08,
 * SC-3.4.1–SC-3.4.3). Follows `RetryHarnessTest` / `HostLimitsHarnessTest`:
 * the embedded fake harness by default, the real harness when
 * `NEODM_HARNESS_BASE_URL` is set.
 *
 * Queue-key convention (contracts §4, data-model §1.2): a null `queueId` is
 * Main — the v3→v4 migration backfills NULL to Main, and until it lands
 * every row is Main by definition. The Sync queue id below is a label only
 * until lane A T007 seeds the real rows; the test uses the contract's key
 * convention, never a hardcoded seed id.
 *
 * The SC-3.4.1 "exactly 4 run" leg runs on a HIGH-tier kit profile
 * (`parallelFiles` 4): the effective cap is min(queue cap, tier cap), so on
 * MID (3) the tier cap binds below the queue default (plan §3 chunk 4).
 */
class QueueHarnessTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    // ---- setup helpers (RetryHarnessTest pattern) ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 1L * 1024 * 1024,
        deviceProfile: DeviceProfile = DeviceProfile(DeviceTier.MID, 2_000),
        queueMaxConcurrent: ((Long?) -> Int?)? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(
            s,
            deviceProfile = deviceProfile,
            queueMaxConcurrent = queueMaxConcurrent,
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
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
     * A second [EngineImpl] sharing this kit's repository/partDir, on its
     * own scope (the kill leg: the first engine's scope is cancelled to
     * simulate the process dying, and the kit's own engine stays idle).
     * Mirrors `RetryHarnessTest.buildEngine`. The probe/download overrides
     * (T038) let a leg script the transport; [queueMaxConcurrent] (T038)
     * forces a cap the kit's engine does not have.
     */
    private fun buildEngine(
        scope: CoroutineScope,
        delayMs: suspend (Long) -> Unit = { delay(it) },
        probe: ProbeClient = k().probeClient,
        download: Call.Factory = k().downloadClient,
        queueMaxConcurrent: ((Long?) -> Int?)? = null,
    ): EngineImpl = EngineImpl(
        repository = k().repository,
        probeClient = probe,
        downloadClient = download,
        partDir = k().partDir,
        deviceProfile = k().deviceProfile,
        healthBus = k().healthBus,
        healLog = k().healLog,
        spacePreflight = k().spacePreflight,
        publisher = k().publisher,
        recovery = Recovery(k().repository, k().partDir, deletePending = { uri -> k().publisher.deletePending(uri) }),
        linkRefresher = null,
        executionHost = null,
        faultHooks = null,
        scope = scope,
        delayMs = delayMs,
        stallWatchdogThresholdMs = k().stallWatchdogThresholdMs,
        resplittingEnabled = true,
        fsyncEnabled = true,
        engineSettings = k().engineSettings,
        workerDispatcher = k().workerDispatcher,
        queueMaxConcurrent = queueMaxConcurrent,
    )

    private fun row(id: Long, queueId: Long?): DownloadEntity =
        DownloadEntity(
            id = id,
            url = "http://127.0.0.1:18080/range-ok/file.bin",
            fileName = "file-$id.bin",
            partPath = "",
            totalBytes = 1L * 1024 * 1024,
            status = DownloadStatus.QUEUED,
            queueId = queueId,
            createdAt = 1_700_000_000_000L + id,
            updatedAt = 1_700_000_000_000L + id,
        )

    // ---- pure promotion legs (no harness) ----

    @Test
    fun `nextToStart respects priority order then age`() {
        val queued = listOf(
            row(1, null).copy(priority = 0, createdAt = 100),
            row(2, null).copy(priority = 10, createdAt = 300),
            row(3, null).copy(priority = 10, createdAt = 200),
            row(4, null).copy(priority = 0, createdAt = 50),
        )
        // Priority first (10 before 0), oldest first within a priority.
        assertEquals(listOf(3L, 2L, 4L, 1L), QueuePromotion.nextToStart(queued, 0, 4, 1_000L))
    }

    @Test
    fun `nextToStart never exceeds the free slots`() {
        val queued = (1L..6L).map { row(it, null) }
        assertEquals(listOf(1L, 2L), QueuePromotion.nextToStart(queued, 2, 4, 1_000L))
        assertEquals(emptyList<Long>(), QueuePromotion.nextToStart(queued, 4, 4, 1_000L))
        assertEquals(emptyList<Long>(), QueuePromotion.nextToStart(queued, 9, 4, 1_000L))
    }

    @Test
    fun `nextToStart skips rows with a future nextRetryAt`() {
        val queued = listOf(
            row(1, null).copy(nextRetryAt = 5_000L),
            row(2, null).copy(nextRetryAt = null),
            row(3, null).copy(nextRetryAt = 500L),
        )
        // At now=1_000 only rows 2 (no wait) and 3 (due) are promotable.
        assertEquals(listOf(2L, 3L), QueuePromotion.nextToStart(queued, 0, 4, 1_000L))
    }

    @Test
    fun `effectiveCap is the min of queue cap and tier cap`() {
        assertEquals(4, QueuePromotion.effectiveCap(4, 4))
        assertEquals(3, QueuePromotion.effectiveCap(4, 3))
        assertEquals(2, QueuePromotion.effectiveCap(2, 4))
        assertEquals(4, QueuePromotion.effectiveCap(null, 4))
        assertEquals(1, QueuePromotion.effectiveCap(0, 4))
        assertEquals(8, QueuePromotion.effectiveCap(99, 8))
    }

    // ---- SC-3.4.1: Main drops finished items, Sync keeps them ----

    @Test
    fun `Main drops finished items and Sync keeps them`() = runBlocking {
        // Main: enqueue (null queueId = Main), await completion, then the
        // promotion query for Main is empty — the finished item left the
        // queue — while the row itself still exists as COMPLETED (history).
        val mainId = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        awaitStatus(mainId, DownloadStatus.COMPLETED)
        assertEquals(
            "a finished Main item leaves the queue",
            emptyList<Long>(),
            k().repository.getPromotionSnapshot(null).queued.map { it.id },
        )
        assertEquals(DownloadStatus.COMPLETED, k().repository.get(mainId)!!.status)

        // Sync: the same download, re-pointed to the Sync queue key right
        // after enqueue (the queue assignment lands with lane A Q3; the
        // re-point is the test's stand-in for it). After completion the
        // finished row is still addressable by its queue — Sync keeps it.
        val syncId = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        k().repository.update(k().repository.get(syncId)!!.copy(queueId = SYNC_QUEUE_ID))
        awaitStatus(syncId, DownloadStatus.COMPLETED)
        val syncFinished = k().repository.getByStatus(DownloadStatus.COMPLETED)
            .filter { it.queueId == SYNC_QUEUE_ID }.map { it.id }
        assertEquals(
            "a finished Sync item stays with its queue",
            listOf(syncId),
            syncFinished,
        )
        assertEquals(
            "the Sync promotion queue is empty once nothing is queued",
            emptyList<Long>(),
            k().repository.getPromotionSnapshot(SYNC_QUEUE_ID).queued.map { it.id },
        )
    }

    // ---- SC-3.4.1: 10 items at concurrency 4 never exceed 4 RUNNING ----

    @Test
    fun `ten items at concurrency four never exceed four running`() = runBlocking {
        // HIGH tier: parallelFiles 4, so the tier cap does not bind below
        // the queue default 4. 16 MiB files on the `presence-flip`
        // scenario: each connection is throttled to 2 MiB/s, so each
        // download takes ~4 s and the 4-running state lasts seconds.
        // CI-20: the same test on unthrottled `range-ok` failed on CI
        // with peak 3 — the fake serves ~112 MiB/s on localhost, so a
        // 16 MiB wave lasts tens of ms; on a loaded runner the poll
        // loop (Room query + 5 ms delay) and staggered worker starts
        // can observe peak 3 even though 4 genuinely run. Stretching
        // the state to seconds (the pattern CI-13 proved for the kill
        // test's (4, 2) state in this file) makes the observation
        // deterministic. The "exactly 4 at peak" assertion is unchanged.
        start(size = 16L * 1024 * 1024, deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000))
        val ids = (1..10).map {
            k().engine.enqueue(EnqueueRequest(srv().url("presence-flip")))
        }
        var peakRunning = 0
        withTimeout(180_000) {
            while (true) {
                val running = k().repository.getByStatus(DownloadStatus.RUNNING).size
                if (running > peakRunning) peakRunning = running
                val done = ids.count { k().repository.get(it)?.status == DownloadStatus.COMPLETED }
                if (done == ids.size) break
                delay(5)
            }
        }
        assertEquals(
            "the cap must actually be used — exactly 4 run at once, never more, never fewer at peak",
            4,
            peakRunning,
        )
        for (id in ids) {
            assertEquals(DownloadStatus.COMPLETED, k().repository.get(id)!!.status)
        }
    }

    // ---- SC-3.4.1: kill mid-queue returns the identical queue ----

    @Test
    fun `kill mid-queue returns the identical queue from the database`() = runBlocking {
        // HIGH tier so all 6 items share one cap-4 queue.
        start(size = 16L * 1024 * 1024, deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000))
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine1 = buildEngine(scope1)
        // CI-13: poll the repository DIRECTLY, starting BEFORE the
        // enqueue loop. The 4 RUNNING + 2 QUEUED state is transient
        // — a 16 MiB download finishes in tens of ms on the fake, so
        // a poll that starts AFTER the enqueue loop returns finds #1
        // already COMPLETED and #5 promoted, and (4, 2) never recurs
        // for the whole 120 s (the original failure). Starting the
        // poll before enqueueing catches the state as it occurs.
        // The poll reads the DB directly (getByStatus) rather than
        // subscribing to observeAll(): a Room Flow conflates rapid
        // emissions, and on a loaded VM (full-class run) the (4, 2)
        // emission was dropped before the collector processed it —
        // the observeAll latch passed in isolation but timed out in
        // the combined run. A 5 ms direct poll cannot be conflated.
        // The kit is fresh per test, so every row is one of the 6
        // downloads — no id filter is needed (and none is possible
        // before the ids exist). Do NOT enlarge the file instead: a
        // 64 MiB file hung the test worker 12+ min (CI-36).
        // CI-13 (2): even a 5 ms pre-enqueue poll missed the state
        // in the full-class run — on a loaded VM the poll coroutine's
        // delay + Room query stretch past the state's tens-of-ms
        // lifetime. So the downloads use the `presence-flip`
        // scenario (2 MiB/s per connection ⇒ ~4 MiB/s each while 4
        // run ⇒ each 16 MiB download takes ~4 s), which stretches
        // the (4, 2) state to seconds. The file stays 16 MiB, so the
        // kill/restart/completion tail is unchanged.
        val seenFourTwo = CompletableDeferred<Unit>()
        val pollJob = scope1.launch {
            while (true) {
                val running = k().repository.getByStatus(DownloadStatus.RUNNING).size
                val queued = k().repository.getByStatus(DownloadStatus.QUEUED).size
                if (running == 4 && queued == 2) {
                    seenFourTwo.complete(Unit)
                    return@launch
                }
                delay(5)
            }
        }
        val ids = (1..6).map {
            engine1.enqueue(EnqueueRequest(srv().url("presence-flip")))
        }
        try {
            withTimeout(120_000) { seenFourTwo.await() }
        } finally {
            pollJob.cancel()
        }
        val before = k().repository.getByStatus(DownloadStatus.QUEUED)
            .filter { it.id in ids } + k().repository.getByStatus(DownloadStatus.RUNNING)
            .filter { it.id in ids }
        val beforeOrder = (before.sortedWith(
            compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt },
        )).map { it.id }
        assertEquals("six rows in the queue before the kill", 6, beforeOrder.size)

        // Simulate kill -9 (ResumeHarnessTest pattern): pause() stops the
        // workers promptly and checkpoints; the leftover state is rolled
        // back to the pre-pause snapshot — row RUNNING, segments at their
        // snapshotted durable offsets — exactly as a process kill would
        // leave it. The literal kill -9 stays an on-device row (owner
        // tests it); the engine restart over the same repository is the
        // simulation the sandbox can run.
        // A download can finish between the RUNNING observation and the
        // pause: a range-ok transfer on a fast machine completes in tens
        // of ms, so a row may read VERIFYING when its pause lands (gate
        // round 13: the filtered run failed exactly that way). The `slow`
        // scenario is NOT the fix — its workers hang the engine-scope
        // join below. A flipped row is left alone to complete: it stays
        // in the before/after order comparison (COMPLETED rows are
        // included there), it just drops out of the kill simulation —
        // rewriting its segments back would corrupt a finished download.
        var runningIds = ids.filter { k().repository.get(it)?.status == DownloadStatus.RUNNING }
        val durableBefore = runningIds.associateWith { id ->
            k().repository.getSegments(id).associate { it.segmentIndex to it.downloadedBytes }
        }
        for (id in runningIds) engine1.pause(id)
        val survivors = mutableListOf<Long>()
        for (id in runningIds) {
            val pausedRow = k().repository.get(id)!!
            if (pausedRow.status != DownloadStatus.PAUSED) continue
            survivors.add(id)
            val durable = durableBefore.getValue(id)
            for (segment in k().repository.getSegments(id)) {
                k().repository.updateSegment(
                    segment.copy(downloadedBytes = durable[segment.segmentIndex] ?: 0L),
                )
            }
            k().repository.update(
                pausedRow.copy(
                    status = DownloadStatus.RUNNING,
                    downloadedBytes = durable.values.sum(),
                ),
            )
        }
        runningIds = survivors
        scope1.cancel()
        withTimeout(30_000) { scope1.coroutineContext[Job]!!.join() }

        // Engine 2: a fresh instance against the SAME repository and the
        // SAME .part files. Its startup reconcile (ready) converts the
        // crashed RUNNING rows to PAUSED (T048) and its promotion starts
        // the QUEUED rows — the queue itself must come back identical.
        // (No val: the engine is kept alive by its own ready coroutine.)
        // CI-24: smart download OFF for this engine. Spec 025 G2 §11
        // resumes killed rows at startup when the pref is on
        // (FakeEngineSettings defaults it true): reconcile rests them
        // at PAUSED and the smart step immediately re-queues them, so
        // the all-PAUSED state this test observes lasts microseconds
        // and the 120 s poll times out (CI run 46939079433 + local
        // reproduction, 121.4 s). T048 pins reconcile, which needs the
        // pref off to be observable; the ON behaviour is pinned by
        // SmartResumeTest ("smart download on resumes a killed
        // download..."). The kit is fresh per test, so the pref change
        // cannot leak to another test.
        k().engineSettings.setSmartDownload(false)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        buildEngine(scope2)
        try {
            withTimeout(120_000) {
                while (true) {
                    val paused = runningIds.count {
                        k().repository.get(it)?.status == DownloadStatus.PAUSED
                    }
                    if (paused == runningIds.size) break
                    delay(50)
                }
            }
            val after = k().repository.getByStatuses(
                listOf(
                    DownloadStatus.QUEUED,
                    DownloadStatus.RUNNING,
                    DownloadStatus.PAUSED,
                    DownloadStatus.COMPLETED,
                ),
            ).filter { it.id in ids }.sortedWith(
                compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt },
            ).map { it.id }
            assertEquals(
                "the queue returns from the DB unchanged — same rows, same order, none lost",
                beforeOrder,
                after,
            )
            for (id in runningIds) {
                assertEquals(
                    "a crashed RUNNING row rests at PAUSED (T048)",
                    DownloadStatus.PAUSED,
                    k().repository.get(id)!!.status,
                )
            }
        } finally {
            scope2.cancel()
        }
    }

    // ---- SC-3.4.3 (T038) + T039: a failed item goes to the queue end ----

    /**
     * SC-3.4.3, leg 1: a 404 item first in a 3-item queue lets the other
     * two run. The 404 fails fast (NEVER_RETRY, terminal — no 30 s wait,
     * no queue-retry) and the worker ending promotes the next item, so
     * the failed item never holds the queue.
     */
    @Test
    fun `a 404 first in a three-item queue lets the other two run`() = runBlocking {
        // Serial queue (cap 1): the 404 is promoted first, fails at once,
        // and the worker ending promotes the next item.
        start(queueMaxConcurrent = { 1 })
        val id404 = k().engine.enqueue(EnqueueRequest(srv().url("no-such-scenario")))
        val idB = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        val idC = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        awaitStatus(id404, DownloadStatus.FAILED)
        val failed = k().repository.get(id404)!!
        assertEquals("NOT_FOUND", failed.errorReason)
        assertEquals(DownloadStatus.FAILED, failed.status)
        awaitStatus(idB, DownloadStatus.COMPLETED)
        awaitStatus(idC, DownloadStatus.COMPLETED)
        assertTrue(
            "a terminal 404 never takes the 30 s queue-retry wait",
            k().delays.none { it == 30_000L },
        )
        assertEquals(
            "the queue is empty of the failed item",
            emptyList<Long>(),
            k().repository.getPromotionSnapshot(null).queued.map { it.id },
        )
    }

    /**
     * SC-3.4.3, leg 2 + T039: a retryable failure re-queues at the queue
     * end (nextRetryAt +30 s), the other two run while it waits, and after
     * 3 re-tries it rests FAILED.
     *
     * Reading of the SC (owner-delegated): the SC's single sentence
     * conflates two failure modes. A 404 is NEVER_RETRY by the 2.4 rule
     * (leg 1 above) — retrying a permanent 404 three times would be a
     * product bug, not a feature — so the retry legs use a persistent
     * retryable failure (503), the mode the 2.4 queue-retry path is for.
     *
     * T039 verification (no production change): the failure path already
     * promotes the next item — the worker ends after
     * `handleEpisodeExhausted` returns, and the T034 finally hook calls
     * `promoteQueue`. The delayed restart stays a direct `startWorker`:
     * the 30 s delay IS the due-ness, and routing the restart through
     * promotion would strand the item when the delay elapses early
     * (including in tests, where `delayMs` is virtual). The transient
     * cap+1 at a retry moment is accepted — the retry is a scheduled
     * queue member, not a new item, and the cap is a promotion target.
     */
    @Test
    fun `a failing item retries at the queue end and rests FAILED after three retries`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        val scope3 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // The 30 s re-queue wait blocks on a gate, so the test can observe
        // the parked state (RetryHarnessTest pattern).
        val requeueGate = CompletableDeferred<Unit>()
        val engine3 = buildEngine(
            scope = scope3,
            delayMs = { ms ->
                k().delays.add(ms)
                if (ms == 30_000L) requeueGate.await()
            },
            probe = Never503Probe(k().probeClient, totalBytes),
            download = Never503Factory(k().downloadClient),
        )
        try {
            val idA = engine3.enqueue(
                EnqueueRequest("http://127.0.0.1/never-503/file.bin", requestedConnections = 2),
            )
            val idB = engine3.enqueue(EnqueueRequest(srv().url("range-ok")))
            val idC = engine3.enqueue(EnqueueRequest(srv().url("range-ok")))
            // Wait until A is parked QUEUED with a 30 s nextRetryAt.
            withTimeout(60_000) {
                while (true) {
                    val row = k().repository.get(idA)
                    if (row != null && row.status == DownloadStatus.QUEUED && row.queueRetryCount == 1) break
                    delay(50)
                }
            }
            val parked = k().repository.get(idA)!!
            assertTrue(
                "nextRetryAt must be >= 30 s out (nextRetryAt=${parked.nextRetryAt}, updatedAt=${parked.updatedAt})",
                (parked.nextRetryAt ?: 0) - parked.updatedAt >= 30_000,
            )
            assertEquals("SERVICE_UNAVAILABLE", parked.errorReason)
            // The 30 s wait is scheduled by an async scope.launch AFTER
            // the row write (handleEpisodeExhausted), so the parked row
            // is observable before the launch dispatches and records the
            // delay — wait for the recording instead of asserting at once
            // (gate round 13: the assert raced the launch under load).
            withTimeout(10_000) {
                while (!k().delays.contains(30_000L)) delay(50)
            }
            assertTrue("a 30 s re-queue wait must have been recorded", k().delays.contains(30_000L))
            // The other two run while A waits (T039 item 1: the failure
            // path promoted them when A's worker ended).
            awaitStatus(idB, DownloadStatus.COMPLETED)
            awaitStatus(idC, DownloadStatus.COMPLETED)
            // Release the wait: A re-tries twice more, then rests FAILED.
            requeueGate.complete(Unit)
            awaitStatus(idA, DownloadStatus.FAILED)
            val row = k().repository.get(idA)!!
            assertEquals("SERVICE_UNAVAILABLE", row.errorReason)
            assertEquals("FAILED on the 4th episode exhaustion", 3, row.queueRetryCount)
            assertEquals(
                "exactly three re-queue waits, got ${k().delays}",
                3,
                k().delays.count { it == 30_000L },
            )
            assertEquals(
                "the queue is empty of the failed item",
                emptyList<Long>(),
                k().repository.getPromotionSnapshot(null).queued.map { it.id },
            )
        } finally {
            scope3.cancel()
        }
    }

    companion object {
        /**
         * Sync queue key (a label until lane A T007 seeds the real rows).
         * Main is the null key.
         */
        const val SYNC_QUEUE_ID = 2L
    }
}

/**
 * T038: a download client that always 503s URLs containing `never-503`
 * and delegates everything else to the real client (the harness). The
 * persistent retryable failure the 2.4 queue-retry path needs — the
 * harness has no always-failing scenario, and `SingleSegmentFault` fires
 * exactly once.
 */
private class Never503Factory(private val delegate: Call.Factory) : Call.Factory {
    override fun newCall(request: Request): Call {
        if (!request.url.toString().contains("never-503")) return delegate.newCall(request)
        return FakeCall(request) {
            val bodyBytes = """{"error":"scripted","status":503}""".toByteArray()
            val body = object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = bodyBytes.size.toLong()
                override fun source() = Buffer().write(bodyBytes)
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Scripted 503")
                .header("Content-Type", "application/json")
                .header("Content-Length", bodyBytes.size.toString())
                .body(body)
                .build()
        }
    }
}

/**
 * T038: a probe client that fakes a successful probe for `never-503`
 * URLs (the probe must succeed so the download reaches the 503) and
 * delegates everything else to the real probe (the harness).
 */
private class Never503Probe(
    private val delegate: ProbeClient,
    private val totalBytes: Long,
) : ProbeClient {
    override suspend fun probe(
        url: String,
        headers: Map<String, String>,
    ): ProbeResult =
        if (url.contains("never-503")) {
            ProbeResult(
                finalUrl = url,
                redirectTrail = emptyList(),
                totalBytes = totalBytes,
                rangeSupported = true,
                etag = "\"$totalBytes-1\"",
                etagWeak = null,
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                isTrap = false,
                failureReason = null,
            )
        } else {
            delegate.probe(url, headers)
        }
}
