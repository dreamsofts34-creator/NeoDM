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
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * CI-fix-40 Lane B-A regression test — the `ready`-during-construction race.
 *
 * Root cause (proof-ci-fix-40.md, Lane B-A): `EngineImpl.ready` was
 * `scope.async(ioDispatcher) { ... }` started EAGERLY in its property
 * initializer — i.e. DURING construction, before the fields declared
 * below it were initialized (Kotlin runs property initializers in
 * declaration order). Under load the async chain (reconcile → resume →
 * promote → startWorker → runWorker) could reach
 * `runWorker` while the constructing thread was still initializing
 * `networkWaitReasons` (:1625) / `resumeAttempts` (:1622) / the policy
 * flags, so `row.errorReason in networkWaitReasons` (:3113) threw
 * `NullPointerException: ... CollectionsKt.contains, parameter <this>`
 * and the row failed `WORKER_FAILED` ~30 ms after the restart (CI run
 * 47499495974 — the probe's only failure; SmartResumeTest failed the
 * same way on b4bbf3dd + b2641384). Lane B-A fixed it by making `ready`
 * lazy, but that broke the eager-startup contract (RecoveryTest +
 * EngineHarnessTest rely on `ready` running at construction; the
 * parent gate failed 3 startup tests with timeouts), so Lane B round 2
 * reverted the lazy form: the async is now created in the `init` block
 * at the END of the class body — still eager, but after every field is
 * initialized, so no async work can ever read a field that still holds
 * its JVM default (null).
 *
 * Why `Dispatchers.Unconfined` makes the race deterministic: an
 * `async(Unconfined)` (and a `launch(Unconfined)`) starts executing
 * IMMEDIATELY on the calling thread, until its first suspension. So
 * with `ioDispatcher = Unconfined`, building engine2 runs the whole
 * startup chain — reconcile → resume → promote → startWorker →
 * runWorker — INLINE inside the `EngineImpl(...)` constructor call.
 * On the unfixed code that inline chain runs while
 * `networkWaitReasons` is still uninitialized, so the constructor
 * itself fails the row (FAILED / WORKER_FAILED, zero server requests).
 * On the fixed code the chain still runs inline — the end-`init` async
 * is eager — but every field is initialized by then, so it proceeds
 * past the `:3113` check and writes RUNNING before its first real
 * suspension (the probe HTTP call): the inline path has no earlier
 * suspension — the repository calls are non-suspending in-memory ops,
 * `emit` has no collectors here, `StateFlow.first()` returns its
 * current value immediately — so Phase 1 sees RUNNING, not a
 * mid-chain PAUSED. No timing luck is involved either way: the test
 * fails on the old code on every run and passes on the new code on
 * every run.
 *
 * The sequence (seed + cap + second engine + first restartModule) is
 * the exact SmartResumeProbeTest sequence. Phase 1 uses an Unconfined
 * ioDispatcher for engine2; Phase 2 re-proves the restart leg on a
 * second engine built with the default dispatcher (a fast-failing
 * Unconfined worker can pass through RUNNING before the test thread
 * can poll it, so the RUNNING sighting is only meaningful on the
 * default dispatcher).
 */
class ReadyInitRaceTest {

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

    /**
     * A second engine over the same repository — the restart leg — with
     * an UNCONFINED ioDispatcher, so the startup chain runs inline
     * inside the constructor call (see the class KDoc).
     */
    private fun buildEngine2Unconfined(scope: CoroutineScope): EngineImpl = EngineImpl(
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
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `constructing engine2 must not fail the row before its fields are initialized`() = runBlocking {
        val id = seedKilledRow()
        k().engine.setDownloadSpeedLimit(id, 512 * 1024)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2

        // Phase 1 — construction must not fail the row: on the unfixed
        // code the Unconfined startup chain runs inline inside the
        // constructor while `networkWaitReasons` is still uninitialized
        // and fails the row WORKER_FAILED before this line is reached.
        // On the fixed code the chain still runs inline (the end-`init`
        // async is eager), but every field is initialized by then, so
        // it reaches RUNNING before its first real suspension (the
        // probe HTTP call) — see the class KDoc.
        val engine2 = buildEngine2Unconfined(scope2)
        val afterConstruction = k().repository.get(id)
        assertEquals(
            "engine2 construction failed the row: " +
                "row moved to ${afterConstruction?.status} " +
                "err=${afterConstruction?.errorReason} during construction",
            DownloadStatus.RUNNING,
            afterConstruction?.status,
        )

        // Phase 2 — the normal restart leg, on a second engine built with
        // the DEFAULT dispatcher over the same repository and scope: the
        // row must reach RUNNING. (It cannot be proven on the Unconfined
        // engine2: with Unconfined the whole worker runs INLINE inside
        // restartModule(), so a fast-failing worker can pass through
        // RUNNING before the test thread can poll it — the RUNNING
        // window closes before polling starts. engine2's own worker may
        // still be running here — the end-`init` async is eager, so
        // engine2 is not dormant — but the leg only asserts RUNNING
        // observed within 10 s, and either worker holds the row RUNNING;
        // the capped transfer needs ~8 s, so it cannot complete before
        // the first poll ticks.)
        val engine2b = buildEngine2(scope2)
        engine2b.restartModule()
        val sawRunning = withTimeoutOrNull(10_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status == DownloadStatus.RUNNING) return@withTimeoutOrNull true
                delay(50)
            }
        }
        val finalRow = k().repository.get(id)
        assertTrue(
            "RUNNING never observed after restartModule on the default-dispatcher engine; " +
                "final=${finalRow?.status} err=${finalRow?.errorReason}",
            sawRunning == true,
        )
    }

    /** A second engine over the same repository with the default dispatcher (Phase 2). */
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
}
