package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * CI-fix-40 probe (diagnosis only — NOT a gate): reproduces the exact
 * failing sequence of SmartResumeTest
 * `restart while a resumed download is running does not strand it`
 * (SmartResumeTest.kt:197-223) with a full timeline, so the next CI
 * failure is self-diagnosing instead of a bare 30 s timeout.
 *
 * Background (proof-ci-fix-40.md): the failure is at the FIRST
 * `awaitStatus(RUNNING, 30_000)` (SmartResumeTest.kt:206) — the test
 * ran 30.011 s total and never reached the second restart or the
 * 120 s COMPLETED await. The CI XML carries no system-out and no
 * final status, so the code trace could not decide between:
 *  - H1 strand before RUNNING (row ends QUEUED/PAUSED, no worker),
 *  - H3 missed RUNNING window (row went RUNNING → COMPLETED before
 *    any 50 ms poll — needs the 512 KiB/s cap defeated),
 *  - H4 fast fail to FAILED (re-probe/transport throw right after
 *    the RUNNING write).
 * The static trace refutes H2 (engine1 has no mechanism to touch the
 * row: no network policy, no device signals, no reactor, no Doctor,
 * no periodic job in the kit wiring) and shows the cap chain airtight
 * (cap persisted in the row, preserved by reconcile/transition,
 * re-read at RUNNING entry, shared per-download bucket, segment reads
 * throttled → ~7 s RUNNING window), which makes H1 the prime suspect
 * — but no single step in the chain has a proven load-sensitive
 * trigger, so this probe exists to discriminate on the next run.
 *
 * What the probe records (all printed to stdout, so it lands in the
 * CI test XML system-out):
 *  - HealLog diagnostics via a `logcatRecorder` (the Fix-5 "Delayed
 *    restart" lines were dead in SmartResumeTest because its kit
 *    passes no recorder — this probe passes one).
 *  - `engine2.observe(id)` events (StateChanged / EpisodeExhausted /
 *    PressureDeferred / RecoveryReport).
 *  - A 100 ms sampler: repository status + downloadedBytes +
 *    speedLimitBytesPerSec + `hasLiveWorker` on BOTH engines.
 *  - The server request log (which ranges were fetched, in order).
 *  - The final row (status, errorReason, downloadedBytes, cap).
 *
 * How to read the output (see proof-ci-fix-40.md §5 for the full
 * decision table):
 *  - Final status COMPLETED + ranges from 4 MiB → H3 missed window
 *    (cap defeated — then check the sampled cap column).
 *  - Final status QUEUED/PAUSED + no ranges + no live worker ever →
 *    H1 strand (then check WHERE the timeline stalls: PAUSED =
 *    reconcile/re-queue leg, QUEUED = promotion/start leg).
 *  - Final status FAILED + errorReason → H4 (then check the
 *    WORKER_FAILED diagnostic + the event list for the cause).
 *  - RUNNING seen but late (> a few seconds after restartModule) →
 *    startup scheduling delay under load.
 *
 * The test asserts `sawRunning` with the whole timeline embedded in
 * the failure message, so a CI failure carries its own diagnosis.
 * It is otherwise a probe: no product behaviour is asserted beyond
 * the one RUNNING sighting the original test requires.
 */
class SmartResumeProbeTest {

    private var kit: EngineTestKit? = null
    private var server: ScenarioServer? = null
    private var extraScope: CoroutineScope? = null

    private val MiB = 1024L * 1024L

    /** HealLog diagnostics captured via the kit's logcatRecorder. */
    private val diagnostics = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        val s = FakeHarness(8 * MiB)
        s.reset()
        server = s
        // NOTE: the recorder is the whole point — SmartResumeTest passes
        // none, so every HealLog diagnostic (incl. Fix-5's "Delayed
        // restart" lines) is dropped before it can reach the XML.
        kit = EngineTestKit(
            s,
            logcatRecorder = { tag, message ->
                diagnostics.add("$tag | $message")
            },
        )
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

    /** Same seed as SmartResumeTest.seedKilledRow (RUNNING row, 4 MiB durable, 8×1 MiB segments). */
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

    /** A second engine over the same repository — the restart leg (same wiring as SmartResumeTest). */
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
    fun `probe first restartModule await RUNNING timeline`() = runBlocking {
        val t0 = System.currentTimeMillis()
        fun elapsed(): Long = System.currentTimeMillis() - t0

        val id = seedKilledRow()
        // Exact failing-test setup: cap the resume at 512 KiB/s on
        // engine1 (stored in the row; engine2's worker re-reads it at
        // RUNNING entry — the cap column is sampled below to prove it
        // survived reconcile).
        k().engine.setDownloadSpeedLimit(id, 512 * 1024)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2
        val engine2 = buildEngine2(scope2)

        // --- instrumentation (started before restartModule) ---
        val timeline = Collections.synchronizedList(mutableListOf<String>())
        val events = Collections.synchronizedList(mutableListOf<String>())
        val eventJob = launch {
            engine2.observe(id).collect { event ->
                events.add("+${elapsed()}ms $event")
            }
        }
        var sawRunning = false
        var firstRunningAtMs: Long? = null
        val samplerJob = launch {
            while (true) {
                val row = k().repository.get(id)
                val status = row?.status
                if (status == DownloadStatus.RUNNING && firstRunningAtMs == null) {
                    firstRunningAtMs = elapsed()
                }
                if (status == DownloadStatus.RUNNING) sawRunning = true
                timeline.add(
                    "+${elapsed()}ms status=$status downloaded=${row?.downloadedBytes} " +
                        "cap=${row?.speedLimitBytesPerSec} err=${row?.errorReason} " +
                        "liveW1=${k().engine.hasLiveWorker(id)} liveW2=${engine2.hasLiveWorker(id)}",
                )
                delay(100)
            }
        }

        // --- exact failing sequence, first leg only ---
        // (The original test never reached the second restartModule:
        // it timed out here, so the probe stops here too.)
        engine2.restartModule()
        val restartReturnedAtMs = elapsed()
        // Same 30 s bound, but non-throwing so the probe always prints.
        val awaitResult = withTimeoutOrNull(30_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status == DownloadStatus.RUNNING) return@withTimeoutOrNull true
                delay(50)
            }
        }
        val awaitEndedAtMs = elapsed()
        // Let the sampler catch the settle state, then stop sampling.
        // cancel() alone does not wait — join after it so the timeline
        // and event lists are fully written before they are read.
        delay(500)
        samplerJob.cancel()
        samplerJob.join()
        eventJob.cancel()
        eventJob.join()

        val finalRow = k().repository.get(id)
        val ranges = srv().log()
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .map { "${it.range} -> ${it.status} (${it.bytesServed}B)" }

        // --- print everything to stdout (lands in the CI XML system-out) ---
        val report = buildString {
            appendLine("SMART-RESUME-PROBE id=$id")
            appendLine("restartModule returned at +${restartReturnedAtMs}ms")
            appendLine("await RUNNING 30s result=$awaitResult ended at +${awaitEndedAtMs}ms sawRunning=$sawRunning firstRunningAtMs=${firstRunningAtMs ?: "never"}")
            appendLine("final status=${finalRow?.status} errorReason=${finalRow?.errorReason} downloaded=${finalRow?.downloadedBytes}/${finalRow?.totalBytes} cap=${finalRow?.speedLimitBytesPerSec}")
            appendLine("--- timeline (100ms sampler) ---")
            timeline.forEach { appendLine(it) }
            appendLine("--- engine.observe events ---")
            events.forEach { appendLine(it) }
            appendLine("--- HealLog diagnostics (logcatRecorder) ---")
            diagnostics.forEach { appendLine(it) }
            appendLine("--- server requests (range-ok) ---")
            ranges.forEach { appendLine(it) }
            appendLine("--- end probe ---")
        }
        println(report)

        assertTrue(
            "RUNNING never observed in 30 s after the first restartModule; final=${finalRow?.status} " +
                "err=${finalRow?.errorReason} downloaded=${finalRow?.downloadedBytes} cap=${finalRow?.speedLimitBytesPerSec}\n$report",
            awaitResult == true,
        )
    }
}
