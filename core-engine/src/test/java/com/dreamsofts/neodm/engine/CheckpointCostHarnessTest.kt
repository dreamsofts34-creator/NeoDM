package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 8.1 (US-8.1, T007–T010 + T012–T014): the 1 GiB checkpoint cost
 * measurement and the per-candidate A/B.
 *
 * Method (logs/checkpoint-method.md): warm harness, one untimed warm-up
 * run, then 10 enabled + 10 suppressed runs interleaved per tuning;
 * the comparison uses MEDIANS, never a single run. Cost =
 * (enabledMedian − suppressedMedian) / suppressedMedian. The per-run
 * spread (min/max) is printed with every cost — a single number without
 * its spread is not a measurement.
 *
 * The 64 MiB sc007 leg keeps running in the same gate (EngineHarnessTest)
 * and is reported with its per-run spread + noise note; it is neither
 * silently passed nor dropped.
 *
 * This class does NOT assert the 5% bar: the bar is SC-8.3's verdict,
 * judged in logs/checkpoint-verdict.md from the numbers printed here.
 * It asserts the measurement is valid (hash matches on every run, the
 * checkpoint writes stay bounded by the FR-003 cadence). A test that
 * asserted the bar would fail while the bar is missed and hide the
 * measurement; the verdict doc is where the bar is judged.
 *
 * Compile-checked only during the build; the suite runs in the combined
 * 8–9 verification gate, with the harness started as
 * `--file-size 1GiB` (NEODM_HARNESS_FILE_SIZE=1073741824).
 */
class CheckpointCostHarnessTest {

    companion object {
        const val ONE_GIB = 1L * 1024 * 1024 * 1024
        const val RUNS = 10
        const val CHECKPOINT_INTERVAL_MS = 2_000L
        const val CHECKPOINT_BYTES = 4L * 1024 * 1024
    }

    private lateinit var server: ScenarioServer
    private lateinit var kit: EngineTestKit

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        kit = EngineTestKit(server)
    }

    @After
    fun tearDown() {
        kit.close()
        server.close()
    }

    private fun requireOneGibHarness() {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        assumeTrue(
            "needs the 1 GiB harness file (--file-size 1GiB, got ${server.fileSize()} bytes)",
            server.fileSize() == ONE_GIB,
        )
    }

    private suspend fun awaitStatus(id: Long, timeoutMs: Long = 300_000) {
        withTimeout(timeoutMs) {
            // Progress logging (1 GiB diagnosis 2026-11-30): the previous run
            // burned its full timeout with zero output, so a stall was
            // indistinguishable from slow progress. Log status + bytes
            // every 10 s so the next run shows whether bytes flow, at
            // what speed, and in which phase it stalls.
            val startMs = System.currentTimeMillis()
            var lastLogMs = startMs
            var lastBytes = 0L
            while (true) {
                val row = kit.repository.get(id)
                if (row != null && row.status == DownloadStatus.COMPLETED) return@withTimeout
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastLogMs >= 10_000) {
                    val bytes = row?.downloadedBytes ?: 0L
                    val elapsedS = (nowMs - startMs) / 1000.0
                    val rateMiBs = (bytes - lastBytes).toDouble() / (nowMs - lastLogMs) * 1000.0 / (1024.0 * 1024.0)
                    println("[awaitStatus] id=$id elapsed=${"%.1f".format(elapsedS)}s status=${row?.status} downloaded=${"%.1f".format(bytes / (1024.0 * 1024.0))} MiB rate=${"%.2f".format(rateMiBs)} MiB/s")
                    lastLogMs = nowMs
                    lastBytes = bytes
                }
                delay(50)
            }
        }
    }

    private fun freshEngine(
        scope: CoroutineScope,
        repository: DownloadRepository = kit.repository,
        deviceProfile: DeviceProfile = kit.deviceProfile,
        checkpointBytesThreshold: Long = CHECKPOINT_BYTES,
        checkpointTuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    ): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = kit.probeClient,
        downloadClient = kit.downloadClient,
        partDir = kit.partDir,
        deviceProfile = deviceProfile,
        healthBus = kit.healthBus,
        healLog = kit.healLog,
        spacePreflight = kit.spacePreflight,
        publisher = kit.publisher,
        recovery = Recovery(repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) }),
        linkRefresher = null,
        executionHost = null,
        faultHooks = null,
        scope = scope,
        delayMs = { delay(it) },
        stallWatchdogThresholdMs = 10_000,
        resplittingEnabled = false,
        writerFactory = { SegmentWriter(it, true) },
        fsyncEnabled = true,
        healthCheck = null,
        checkpointBytesThreshold = checkpointBytesThreshold,
        checkpointTuning = checkpointTuning,
        engineSettings = kit.engineSettings,
        workerDispatcher = kit.workerDispatcher,
    )

    private data class ThroughputRun(val wallMs: Long, val writes: List<String>, val hash: String?)

    private suspend fun runThroughputVariant(
        checkpointIntervalMs: Long,
        checkpointBytesThreshold: Long,
        tuning: CheckpointTuning,
        tag: String,
    ): ThroughputRun {
        val counting = CountingRepository(kit.repository)
        val profile = DeviceProfile(DeviceTier.MID, checkpointIntervalMs)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = freshEngine(
            scope,
            repository = counting,
            deviceProfile = profile,
            checkpointBytesThreshold = checkpointBytesThreshold,
            checkpointTuning = tuning,
        )
        try {
            val start = System.currentTimeMillis()
            val id = engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(id)
            val wall = System.currentTimeMillis() - start
            return ThroughputRun(wall, counting.writeCalls.toList(), kit.repository.get(id)?.actualHash)
        } finally {
            scope.cancel()
        }
    }

    private data class CostResult(
        val tuningName: String,
        val enabledRuns: List<ThroughputRun>,
        val suppressedRuns: List<ThroughputRun>,
    ) {
        val enabledMedian: Long get() = enabledRuns.map { it.wallMs }.sorted()[RUNS / 2]
        val suppressedMedian: Long get() = suppressedRuns.map { it.wallMs }.sorted()[RUNS / 2]
        val cost: Double get() = (enabledMedian - suppressedMedian).toDouble() / suppressedMedian
        val enabledSpread: Long get() = enabledRuns.maxOf { it.wallMs } - enabledRuns.minOf { it.wallMs }
        val suppressedSpread: Long get() = suppressedRuns.maxOf { it.wallMs } - suppressedRuns.minOf { it.wallMs }
    }

    private suspend fun measureCost(tuning: CheckpointTuning, tuningName: String, tagPrefix: String): CostResult {
        // Warm-up (untimed): the first 1 GiB run pays JVM/OkHttp warm-up.
        runThroughputVariant(Long.MAX_VALUE, Long.MAX_VALUE, tuning, "$tagPrefix-warmup-" + System.nanoTime())
        val enabledRuns = mutableListOf<ThroughputRun>()
        val suppressedRuns = mutableListOf<ThroughputRun>()
        repeat(RUNS) { round ->
            enabledRuns.add(runThroughputVariant(CHECKPOINT_INTERVAL_MS, CHECKPOINT_BYTES, tuning, "$tagPrefix-on-$round-" + System.nanoTime()))
            suppressedRuns.add(runThroughputVariant(Long.MAX_VALUE, Long.MAX_VALUE, tuning, "$tagPrefix-off-$round-" + System.nanoTime()))
        }
        val result = CostResult(tuningName, enabledRuns, suppressedRuns)
        for (run in enabledRuns) assertEquals(server.expectedHash(1), run.hash)
        for (run in suppressedRuns) assertEquals(server.expectedHash(1), run.hash)
        println(
            "1GiB cost [$tuningName]: enabled median=${result.enabledMedian}ms " +
                "(runs=${enabledRuns.map { it.wallMs }}, spread=${result.enabledSpread}ms), " +
                "suppressed median=${result.suppressedMedian}ms " +
                "(runs=${suppressedRuns.map { it.wallMs }}, spread=${result.suppressedSpread}ms), " +
                "cost=${"%.2f".format(result.cost * 100)}%",
        )
        return result
    }

    @Test
    fun `1 GiB checkpoint cost is measured with 10-run medians and the spread is reported`() = runBlocking {
        requireOneGibHarness()
        val result = measureCost(CheckpointTuning.DEFAULT, "all-on (a+b+c)", "t007")
        // Write audit (FR-003 cadence): the coordinator's batched commit
        // keeps checkpoint writes at one transaction per download tick,
        // not one per segment per tick. The bound is generous on purpose
        // (8 segments × intervals + completions); the point is the audit
        // fails loudly if the coordinator regresses to per-segment writes.
        val checkpointSites = setOf("checkpointSegment", "checkpoint", "tryCheckpointSegment", "tryCheckpoint", "commitCheckpointSegments")
        val medianEnabled = result.enabledRuns.sortedBy { it.wallMs }[RUNS / 2]
        val enabledCheckpoints = medianEnabled.writes.count { it in checkpointSites }
        val intervals = medianEnabled.wallMs / CHECKPOINT_INTERVAL_MS + 2
        assertTrue(
            "median enabled run made $enabledCheckpoints checkpoint writes, over the FR-003 bound ${8 * intervals}",
            enabledCheckpoints <= 8 * intervals,
        )
        // The cost itself is REPORTED, not asserted against 5% here —
        // the 5% bar is SC-8.3, judged in logs/checkpoint-verdict.md.
        println("1GiB cost verdict (SC-8.3): ${"%.2f".format(result.cost * 100)}% (bar 5%) — see logs/checkpoint-verdict.md")
    }

    @Test
    fun `1 GiB A-B - each candidate measured alone, cumulative, kept only beyond noise`() = runBlocking {
        requireOneGibHarness()
        // Cumulative A/B (FR-807): baseline → (a) → (a)+(b) → (a)+(b)+(c).
        // Each step is a full 10+10 cost measurement. A candidate is
        // KEPT only if its step moves the cost down beyond the run-to-run
        // noise (the spread printed with each cost); otherwise it is
        // REVERTED. The keep/revert call is recorded in
        // logs/checkpoint-verdict.md from the numbers printed here —
        // this test measures, it does not pre-decide.
        val baseline = measureCost(CheckpointTuning.ALL_OFF, "baseline (no candidate)", "t012-base")
        val batched = measureCost(CheckpointTuning(batchCommits = true, coalesceForce = false, skipNoOps = false), "(a) batched Room commit", "t012-a")
        val coalesced = measureCost(CheckpointTuning(batchCommits = true, coalesceForce = true, skipNoOps = false), "(a)+(b) coalesced fsync", "t013-ab")
        val allOn = measureCost(CheckpointTuning.DEFAULT, "(a)+(b)+(c) no-op skip", "t014-abc")
        println(
            "1GiB A/B table (cost = (enabled-suppressed)/suppressed, 10-run medians): " +
                "baseline=${"%.2f".format(baseline.cost * 100)}% " +
                "(a)=${"%.2f".format(batched.cost * 100)}% " +
                "(a)+(b)=${"%.2f".format(coalesced.cost * 100)}% " +
                "(a)+(b)+(c)=${"%.2f".format(allOn.cost * 100)}%",
        )
        println(
            "1GiB A/B noise (enabled-run spread): baseline=${baseline.enabledSpread}ms " +
                "(a)=${batched.enabledSpread}ms (a)+(b)=${coalesced.enabledSpread}ms " +
                "(a)+(b)+(c)=${allOn.enabledSpread}ms",
        )
    }
}
