package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadStateMachine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Phase 2.8 (T075, US-8.2, FR-805/FR-806): one background chunk of
 * work. Resumes [ids], waits until the budget elapses or every id is
 * terminal, then pauses every id — the pause is the chunk boundary:
 * it commits the fsync + checkpoint first (FR-024), so the boundary
 * loses nothing. Returns the ids still non-terminal, for the next
 * chunk to resume from exactly where this one stopped.
 *
 * Cancellation (the system stopping the worker) pauses in `finally`
 * for the same checkpoint guarantee — a killed chunk loses at most
 * the bytes since the last cadence checkpoint, never the chunk.
 *
 * A resume/pause failure for one id never aborts the others: the
 * chunk is best-effort per download (a corrupt database surfaces
 * through the engine's health, not by killing the chunk).
 */
class ChunkRunner(
    private val engine: DownloadEngine,
    private val budgetMs: Long = WorkChunkHost.CHUNK_BUDGET_MS,
    private val pollMs: Long = CHUNK_POLL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /**
     * Runs one chunk over [ids] and returns the ids still
     * non-terminal afterwards. Empty input is a no-op.
     */
    suspend fun runChunk(ids: List<Long>): List<Long> {
        if (ids.isEmpty()) return emptyList()
        val startedAt = nowMs()
        try {
            for (id in ids) {
                try {
                    engine.resume(id)
                } catch (_: Exception) {
                    // One unresumable id must not abort the chunk.
                }
            }
            while (true) {
                val mine = engine.observeAll().first().filter { it.id in ids }
                if (mine.isNotEmpty() && mine.all { DownloadStateMachine.isTerminal(it.status) }) break
                if (nowMs() - startedAt >= budgetMs) break
                delay(pollMs)
            }
        } finally {
            for (id in ids) {
                try {
                    engine.pause(id)
                } catch (_: Exception) {
                    // A pause that cannot commit leaves the durable
                    // cadence checkpoint (2.3) as the bound.
                }
            }
        }
        val remaining = engine.observeAll().first()
            .filter { it.id in ids && !DownloadStateMachine.isTerminal(it.status) }
        return remaining.map { it.id }
    }

    companion object {
        /** How often the runner re-checks terminal states inside a chunk. */
        const val CHUNK_POLL_MS = 5_000L
    }
}
