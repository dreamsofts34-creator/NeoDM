package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 8.1 (US-8.2, T016, FR-809/810/811, SC-8.4): the SC-002 bound
 * re-proof AFTER the checkpoint optimisation (the coordinator is the
 * engine's checkpoint path now, DEFAULT tuning).
 *
 * - SC-002 bound re-proven: re-requested bytes per segment ≤
 *   interval × measured per-segment throughput + 128 KiB slack.
 * - Kill-mid-download: the resume fetches start exactly at the trusted
 *   (durable) offsets — zero already-durable bytes re-downloaded — and
 *   the hash matches.
 * - No-fsync variant still fails the bound (the ordering rule is
 *   load-bearing; a variant that passes is a FAILED test).
 *
 * Mirrors the Phase 2.3 power-loss scenario (EngineHarnessTest
 * runPowerLossScenario) against the optimised engine. Compile-checked
 * only during the build; the suite runs in the combined 8–9
 * verification gate (64 MiB harness file).
 */
class CheckpointBoundHarnessTest {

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

    private fun requireRealHarness() {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
    }

    private suspend fun awaitStatus(id: Long, timeoutMs: Long = 180_000) {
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

    private fun parseRangeInterval(range: String?): Pair<Long, Long>? {
        if (range == null) return null
        val spec = range.removePrefix("bytes=")
        val dash = spec.indexOf('-')
        val start = spec.substring(0, dash).toLongOrNull() ?: return null
        val end = spec.substring(dash + 1).takeIf { it.isNotEmpty() }?.toLongOrNull()
            ?: (server.fileSize() - 1)
        return start to end
    }

    private fun rangesFor(tag: String, scenario: String): List<Pair<Long, Long>> =
        server.log()
            .filter { it.path.endsWith("/$scenario/file.bin?t=$tag") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }

    private suspend fun awaitLogSettled(tag: String, scenario: String, minCount: Int, timeoutMs: Long = 90_000) {
        withTimeout(timeoutMs) {
            var lastCount = -1
            var stableSince = System.currentTimeMillis()
            while (true) {
                val count = rangesFor(tag, scenario).size
                val now = System.currentTimeMillis()
                if (count != lastCount) {
                    lastCount = count
                    stableSince = now
                } else if (count >= minCount && now - stableSince >= 2_000) {
                    return@withTimeout
                }
                delay(500)
            }
        }
    }

    private fun freshEngine(
        scope: CoroutineScope,
        repository: DownloadRepository = kit.repository,
        writerFactory: ((java.io.File) -> SegmentWriter)? = null,
        fsyncEnabled: Boolean = true,
        checkpointTuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    ): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = kit.probeClient,
        downloadClient = kit.downloadClient,
        partDir = kit.partDir,
        deviceProfile = kit.deviceProfile,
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
        writerFactory = writerFactory ?: { SegmentWriter(it, fsyncEnabled) },
        fsyncEnabled = fsyncEnabled,
        healthCheck = null,
        checkpointBytesThreshold = 4L * 1024 * 1024,
        checkpointTuning = checkpointTuning,
        engineSettings = kit.engineSettings,
        workerDispatcher = kit.workerDispatcher,
    )

    private data class BoundOutcome(
        val reRequestedPerSegment: Map<Long, Long>,
        val boundPerSegment: Map<Long, Long>,
        val hashMatches: Boolean,
        val completed: Boolean,
        val resumeFromTrusted: Boolean,
    )

    private suspend fun runBoundScenario(fsyncEnabled: Boolean): BoundOutcome {
        val variant = if (fsyncEnabled) "real" else "nofsync"
        val tag = "t016-$variant-" + System.nanoTime()
        val helper = SimulatedPowerLoss(
            delegate = kit.repository,
            partDir = kit.partDir,
            fsyncEnabled = fsyncEnabled,
        )
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // DEFAULT tuning: the coordinator is the checkpoint path under
        // test — the bound must hold with it, not only without it.
        val engine1 = freshEngine(
            scope1,
            writerFactory = { file -> helper.writerFor(file) },
            fsyncEnabled = fsyncEnabled,
            checkpointTuning = CheckpointTuning.DEFAULT,
        )
        try {
            val enqueueNanos = System.nanoTime()
            val id = engine1.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            withTimeout(120_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (helper.forceCallCount >= 2 &&
                        (row?.downloadedBytes ?: 0L) > 16L * 1024 * 1024
                    ) break
                    delay(100)
                }
            }
            val snapshot = helper.captureLossMoment(id)
            val killNanos = System.nanoTime()
            engine1.pause(id)
            helper.simulatePowerLoss(snapshot)
            scope1.cancel()
            withTimeout(30_000) { scope1.coroutineContext[Job]!!.join() }

            val trusted = kit.repository.getSegments(id)
                .associate { it.startByte to it.downloadedBytes }
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine2 = freshEngine(scope2, fsyncEnabled = fsyncEnabled)
            try {
                engine2.resume(id)
                awaitStatus(id)
            } finally {
                scope2.cancel()
            }
            val row = kit.repository.get(id)!!
            val hashMatches = row.actualHash == server.expectedHash(1)
            awaitLogSettled(tag, "range-ok", minCount = 8)
            val ranges = rangesFor(tag, "range-ok")
            val segments = kit.repository.getSegments(id)
            // Zero already-durable bytes re-downloaded: every segment's
            // resume fetch starts at startByte + trusted (its durable
            // offset), never earlier.
            var resumeFromTrusted = true
            for (segment in segments) {
                val length = (segment.endByte?.plus(1) ?: 0L) - segment.startByte
                val trust = trusted[segment.startByte] ?: 0L
                if (trust >= length) continue
                val starts = ranges.filter {
                    it.first in segment.startByte..(segment.endByte ?: Long.MAX_VALUE)
                }.map { it.first }.toSet()
                if (!(segment.startByte in starts && (segment.startByte + trust) in starts)) {
                    resumeFromTrusted = false
                }
            }
            val reRequested = segments.associate { segment ->
                val live = snapshot.liveOffsets[segment.startByte] ?: 0L
                val trust = trusted[segment.startByte] ?: 0L
                segment.startByte to maxOf(0L, live - trust)
            }
            val elapsedSec = (killNanos - enqueueNanos).toDouble() / 1_000_000_000.0
            val intervalSec = kit.deviceProfile.checkpointIntervalMs.toDouble() / 1000.0
            val bounds = segments.associate { segment ->
                val live = snapshot.liveOffsets[segment.startByte] ?: 0L
                val throughput = live.toDouble() / elapsedSec
                val bound = minOf(intervalSec * throughput, 4.0 * 1024.0 * 1024.0) + 128.0 * 1024.0
                segment.startByte to bound.toLong()
            }
            return BoundOutcome(reRequested, bounds, hashMatches, row.status == DownloadStatus.COMPLETED, resumeFromTrusted)
        } finally {
            runCatching { scope1.cancel() }
        }
    }

    @Test
    fun `SC-002 bound re-proven after the checkpoint optimisation`() = runBlocking {
        requireRealHarness()
        val outcome = runBoundScenario(fsyncEnabled = true)
        assertTrue("the optimised build must complete after the power loss", outcome.completed)
        assertTrue("the optimised build must finish with the correct hash", outcome.hashMatches)
        println("SC-8.4 re-requested per segment (bytes): ${outcome.reRequestedPerSegment}")
        println("SC-8.4 bound per segment (bytes): ${outcome.boundPerSegment}")
        for ((start, reRequested) in outcome.reRequestedPerSegment) {
            val bound = outcome.boundPerSegment[start] ?: error("no bound for segment at $start")
            assertTrue(
                "segment at $start re-requested $reRequested bytes, over the $bound bound",
                reRequested <= bound,
            )
        }
    }

    @Test
    fun `kill mid-download resumes from the trusted offset with zero durable bytes re-downloaded`() = runBlocking {
        requireRealHarness()
        val outcome = runBoundScenario(fsyncEnabled = true)
        assertTrue("the optimised build must complete after the kill", outcome.completed)
        assertTrue("the optimised build must finish with the correct hash", outcome.hashMatches)
        assertTrue(
            "every resume fetch must start at its segment's trusted offset (no durable byte re-downloaded)",
            outcome.resumeFromTrusted,
        )
    }

    @Test
    fun `no-fsync variant still fails the bound after the optimisation`() = runBlocking {
        requireRealHarness()
        val outcome = runBoundScenario(fsyncEnabled = false)
        val overBound = outcome.reRequestedPerSegment.any { (start, reRequested) ->
            reRequested > (outcome.boundPerSegment[start] ?: Long.MAX_VALUE)
        }
        val variantFailed = !outcome.hashMatches || overBound || !outcome.completed
        assertTrue(
            "the no-fsync variant must fail SC-002 (hashMatches=${outcome.hashMatches}, " +
                "overBound=$overBound, completed=${outcome.completed}, " +
                "re-requested=${outcome.reRequestedPerSegment})",
            variantFailed,
        )
        println("SC-8.4 no-fsync re-requested per segment (bytes): ${outcome.reRequestedPerSegment}, hashMatches=${outcome.hashMatches}")
    }
}
