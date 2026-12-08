package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.TransferKind
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phone verdict 2026-12-08 (Beta.6 build 9, Poco M3): pausing a parallel
 * 8-segment download left the row RUNNING forever. The engine log proved
 * the pause finished (`Pause finalized ... joined=true ... workerAlive=false`)
 * yet the UI kept showing Running, and six further taps only re-issued
 * pause — resume was unreachable because the UI never saw PAUSED.
 *
 * Root cause (see `specs/025-1dm-logic-parity/proof-pause-resume-bug.md`):
 * `EngineImpl.pause()` cancels the worker job for a parallel download, so
 * the worker unwinds through `runWorker`'s `catch (CancellationException)`,
 * whose first step is `runCatching { repository.get(id) }`. In production
 * that is a Room suspend DAO call, and Room 2.8.5 runs it through
 * `CoroutinesRoom.execute` → `withContext`, which throws
 * `CancellationException` in an already-cancelled coroutine — before the
 * query ever runs. `runCatching` swallows it, the row reads null, and
 * `finalizePause` is never called: no PAUSED write, no Flow re-emission.
 * The `InMemoryRepository` used by the engine tests is a plain map lookup
 * that never throws on cancellation, which is why the existing parallel
 * pause-resume test (T038) passes while the phone build strands the row.
 *
 * This test reproduces the phone path by wiring a Room-faithful repository
 * (reads throw when the calling coroutine is cancelled, exactly like Room)
 * and asserting the pause lands in the DB row and in `observeAll`.
 * It FAILS on the current code and must go green with the fix.
 */
class PauseRoomCancellationTest {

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

    /** These tests need the real 64 MiB harness; the 1 MiB fake cannot form 8+ segments. */
    private fun requireRealHarness(): RealHarness {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
        useKit: EngineTestKit = kit,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = useKit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * The production repository, as far as cancellation is concerned: Room
     * 2.8.5 executes suspend DAO calls via `CoroutinesRoom.execute`, which
     * switches context with `withContext` — and `withContext` throws
     * `CancellationException` at once when the calling coroutine is already
     * cancelled, before the query runs. The test fake never throws, so
     * every read here checks cancellation first, exactly like Room does.
     * Only the reads are wrapped: writes go through the delegate unchanged.
     */
    private class RoomFaithfulRepository(
        private val delegate: DownloadRepository,
    ) : DownloadRepository by delegate {
        override suspend fun get(id: Long): DownloadEntity? {
            currentCoroutineContext().ensureActive()
            return delegate.get(id)
        }

        override suspend fun getSegments(downloadId: Long): List<SegmentEntity> {
            currentCoroutineContext().ensureActive()
            return delegate.getSegments(downloadId)
        }
    }

    /** Engine wired like the kit's, but with the Room-faithful repository and REAL delays. */
    private fun customEngine(
        useKit: EngineTestKit,
        scope: CoroutineScope,
        repository: DownloadRepository,
    ): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = useKit.probeClient,
        downloadClient = useKit.downloadClient,
        partDir = useKit.partDir,
        deviceProfile = useKit.deviceProfile,
        healthBus = useKit.healthBus,
        healLog = useKit.healLog,
        spacePreflight = useKit.spacePreflight,
        publisher = useKit.publisher,
        recovery = Recovery(repository, useKit.partDir, deletePending = { uri -> useKit.publisher.deletePending(uri) }),
        linkRefresher = null,
        executionHost = null,
        faultHooks = null,
        scope = scope,
        delayMs = { delay(it) },
        stallWatchdogThresholdMs = 10_000,
        resplittingEnabled = false,
        writerFactory = { file -> SegmentWriter(file) },
        engineSettings = useKit.engineSettings,
        workerDispatcher = useKit.workerDispatcher,
    )

    @Test
    fun `parallel pause with Room-faithful reads writes PAUSED to the row and the list`() = runBlocking {
        requireRealHarness()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = customEngine(kit, scope, RoomFaithfulRepository(kit.repository))
            val tag = "pause-room-" + System.nanoTime()
            val id = engine.enqueue(
                EnqueueRequest(server.url("slow") + "?t=$tag", requestedConnections = 8),
            )
            withTimeout(60_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.RUNNING) delay(50)
            }
            // Let all 8 segments transfer, then pause mid-transfer — the
            // phone path: pause() cancels the worker job, so the worker
            // unwinds through runWorker's CancellationException catch.
            delay(1_500)
            engine.pause(id)
            // The pause must land in the DB row (the phone build left it
            // RUNNING: the catch's repository.get threw CancellationException
            // under Room and runCatching swallowed it, so finalizePause
            // never ran).
            val paused = kit.repository.get(id)
                ?: error("row must still exist after pause")
            assertEquals(DownloadStatus.PAUSED, paused.status)
            assertTrue("pause must have saved a durable offset", paused.downloadedBytes > 0)
            // And the list flow the UI reads must show PAUSED too — on the
            // phone it kept showing Running, so every further tap re-issued
            // pause and resume was unreachable.
            withTimeout(10_000) {
                while (true) {
                    val listed = engine.observeAll().first().firstOrNull { it.id == id }
                    if (listed?.status == DownloadStatus.PAUSED) break
                    delay(50)
                }
            }
            // The row must resume afterwards (the phone's second symptom:
            // the tap that should have resumed only paused again).
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pause with no live worker persists PAUSED and resume completes`() = runBlocking {
        // Phone verdict 2026-12-08: after the first pause dropped its
        // finalization, the row sat RUNNING with no worker registered, and
        // every later tap vanished in pause()'s silent no-handle return.
        // 1DM cold_cancel parity: pause() must persist PAUSED directly
        // when the row is in a live state, even with no worker to join.
        // Runs on the fake harness — no worker is ever started, so no
        // real harness is needed.
        kit.engine.awaitReady()
        val now = System.currentTimeMillis()
        val partBytes = 256L * 1024
        val id = kit.repository.insert(
            DownloadEntity(
                url = server.url("slow"),
                finalUrl = server.url("slow"),
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = server.fileSize(),
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.RUNNING,
                partPath = "",
                downloadedBytes = partBytes,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(server.fileSize(), 1).copyOf(partBytes.toInt()),
        )
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        // No worker was ever started for this row — the stranded state.
        kit.engine.pause(id)
        val paused = kit.repository.get(id) ?: error("row must still exist after pause")
        assertEquals(DownloadStatus.PAUSED, paused.status)
        withTimeout(10_000) {
            while (true) {
                val listed = kit.engine.observeAll().first().firstOrNull { it.id == id }
                if (listed?.status == DownloadStatus.PAUSED) break
                delay(50)
            }
        }
        // And the row must resume afterwards and complete with the right hash.
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
    }
}
