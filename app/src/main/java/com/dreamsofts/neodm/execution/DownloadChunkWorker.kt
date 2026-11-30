package com.dreamsofts.neodm.execution

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dreamsofts.neodm.engine.DownloadEngine
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Phase 2.8 (T075, US-8.2, FR-805/FR-806): the WorkManager worker
 * for one background chunk. Thin glue over [ChunkRunner]: it reads
 * only download ids from the input `Data` (never a record — contract
 * §4.4), runs the chunk, then chains the next chunk when work remains
 * or clears the persisted chunk when it does not. An unexpected
 * failure is `Result.failure()` — the chunk is not retried blindly;
 * the user gets tap-to-resume through the host's stall path instead.
 *
 * The worker is constructed by WorkManager's default factory (plain
 * `(Context, WorkerParameters)` constructor); the engine and host come
 * from the Hilt entry point below, so no `Configuration.Provider`
 * wiring is needed in the application class.
 */
class DownloadChunkWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(WorkChunkHost.KEY_DOWNLOAD_IDS)?.toList().orEmpty()
        if (ids.isEmpty()) return Result.success()
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                DownloadChunkWorkerEntryPoint::class.java,
            )
            val remaining = ChunkRunner(entryPoint.engine()).runChunk(ids)
            val host = entryPoint.chunkHost()
            if (remaining.isEmpty()) host.clearPersistedChunk() else host.scheduleChunk(remaining)
            Result.success()
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

/** Hilt entry point for [DownloadChunkWorker] (engine + chunk host). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DownloadChunkWorkerEntryPoint {
    fun engine(): DownloadEngine
    fun chunkHost(): WorkChunkHost
}
