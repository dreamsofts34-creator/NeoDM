package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.8 (T074, US-8.2, FR-805/FR-806): `ChunkRunner` unit tests —
 * the chunk boundary itself.
 *
 * - Work stops at the chunk boundary with a checkpoint: the runner
 *   pauses every id when the budget elapses (a pause commits its
 *   fsync + checkpoint first, FR-024), and returns the ids still
 *   non-terminal.
 * - A later chunk resumes from it: running the returned ids again
 *   re-resumes exactly those ids.
 * - A completed download is never resumed by the next chunk.
 * - Cancellation (the system stopping the worker) still pauses for a
 *   checkpoint, via `finally`.
 *
 * The runner talks to the engine only through [DownloadEngine], so a
 * fake engine drives it here; the `DownloadChunkWorker` is thin glue
 * over the runner. Written now; executed in the combined Phase 2 gate.
 */
class ChunkRunnerTest {

    private class FakeDownloadEngine : DownloadEngine {
        val summaries = MutableStateFlow<List<DownloadSummary>>(emptyList())
        val resumeCalls = mutableListOf<Long>()
        val pauseCalls = mutableListOf<Long>()

        fun seed(ids: List<Long>) {
            summaries.value = ids.map { DownloadSummary(it, "file.bin", DownloadStatus.QUEUED, 0L, 1000L) }
        }

        fun complete(id: Long) {
            summaries.value = summaries.value.map {
                if (it.id == id) it.copy(status = DownloadStatus.COMPLETED, downloadedBytes = 1000L) else it
            }
        }

        override suspend fun enqueue(request: EnqueueRequest): Long = -1L

        override suspend fun probe(
            url: String,
            proxyOverride: ProxyOverride?,
            ftpCredentialRef: CredentialRef?,
        ): ProbeResult =
            throw UnsupportedOperationException("probe is not used by the chunk runner")

        override suspend fun pause(id: Long) {
            pauseCalls.add(id)
            summaries.value = summaries.value.map {
                if (it.id == id && it.status != DownloadStatus.COMPLETED) {
                    it.copy(status = DownloadStatus.PAUSED)
                } else {
                    it
                }
            }
        }

        override suspend fun resume(id: Long) {
            resumeCalls.add(id)
            summaries.value = summaries.value.map {
                if (it.id == id) it.copy(status = DownloadStatus.RUNNING) else it
            }
        }

        override suspend fun cancel(id: Long) = Unit

        override suspend fun forceStart(id: Long) {
            resumeCalls.add(id)
        }

        override suspend fun removeLeftoverParts(): Int = 0

        override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) = Unit

        override suspend fun resumeIfSpaceAvailable() = Unit

        override suspend fun restartModule() = Unit

        override suspend fun awaitReady() = Unit

        override fun observe(id: Long): Flow<DownloadEvent> = emptyFlow()

        override fun observeAll(): Flow<List<DownloadSummary>> = summaries
    }

    private fun runner(
        engine: FakeDownloadEngine,
        budgetMs: Long = 200L,
        pollMs: Long = 10L,
    ): ChunkRunner = ChunkRunner(engine, budgetMs = budgetMs, pollMs = pollMs)

    @Test
    fun `work stops at the chunk boundary with a checkpoint`() = runBlocking {
        val engine = FakeDownloadEngine()
        engine.seed(listOf(1L, 2L))
        val remaining = runner(engine).runChunk(listOf(1L, 2L))
        assertEquals(listOf(1L, 2L), remaining)
        assertEquals(listOf(1L, 2L), engine.resumeCalls)
        // The boundary checkpoint is the pause (FR-024: pause returns
        // only after the fsync + checkpoint commit).
        assertEquals(listOf(1L, 2L), engine.pauseCalls)
    }

    @Test
    fun `a later chunk resumes from the boundary`() = runBlocking {
        val engine = FakeDownloadEngine()
        engine.seed(listOf(1L, 2L))
        val first = runner(engine).runChunk(listOf(1L, 2L))
        val second = runner(engine).runChunk(first)
        assertEquals(listOf(1L, 2L), second)
        assertEquals(listOf(1L, 2L, 1L, 2L), engine.resumeCalls)
    }

    @Test
    fun `completed downloads are not resumed by the next chunk`() = runBlocking {
        val engine = FakeDownloadEngine()
        engine.seed(listOf(1L, 2L))
        launch {
            delay(50)
            engine.complete(1L)
        }
        val remaining = runner(engine).runChunk(listOf(1L, 2L))
        assertEquals(listOf(2L), remaining)
        assertTrue(engine.pauseCalls.containsAll(listOf(1L, 2L)))
    }

    @Test
    fun `cancellation still pauses for a checkpoint`() = runBlocking {
        val engine = FakeDownloadEngine()
        engine.seed(listOf(1L, 2L))
        val job = async { runner(engine, budgetMs = 10_000L).runChunk(listOf(1L, 2L)) }
        delay(50)
        job.cancel()
        try {
            job.join()
        } catch (_: CancellationException) {
            // Expected: the cancelled chunk rethrows after its finally.
        }
        assertEquals(listOf(1L, 2L), engine.pauseCalls)
    }

    @Test
    fun `an empty chunk does nothing`() = runBlocking {
        val engine = FakeDownloadEngine()
        assertEquals(emptyList<Long>(), runner(engine).runChunk(emptyList()))
        assertTrue(engine.resumeCalls.isEmpty())
        assertTrue(engine.pauseCalls.isEmpty())
    }
}
