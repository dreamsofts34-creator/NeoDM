package com.dreamsofts.neodm.execution

import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import android.content.Context
import com.dreamsofts.neodm.engine.ExecutionHost
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The observed state of the unique chunk work, folded from
 * `WorkInfo` ([mapStates]). `IDLE` means no chunk work exists.
 */
enum class ChunkWorkState {
    IDLE,
    ENQUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    BLOCKED,
}

/**
 * Phase 2.8 (T075, US-8.2, FR-805/FR-806): seam over `WorkManager`
 * unique-work enqueue/cancel so the host is unit-testable on the plain
 * JVM. The request itself (ids-only `Data`, network constraint) is
 * built by [WorkChunkHost] and passed in — the seam only executes it.
 */
interface WorkEnqueuer {
    fun enqueueUniqueChunk(data: Data, constraints: Constraints, policy: ExistingWorkPolicy)
    fun cancelUniqueChunk()
}

/** Production [WorkEnqueuer] over `WorkManager`. */
class RealWorkEnqueuer @Inject constructor(
    @ApplicationContext private val context: Context,
) : WorkEnqueuer {
    override fun enqueueUniqueChunk(
        data: Data,
        constraints: Constraints,
        policy: ExistingWorkPolicy,
    ) {
        val request = OneTimeWorkRequest.Builder(DownloadChunkWorker::class.java)
            .setInputData(data)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WorkChunkHost.CHUNK_WORK_NAME, policy, request)
    }

    override fun cancelUniqueChunk() {
        WorkManager.getInstance(context).cancelUniqueWork(WorkChunkHost.CHUNK_WORK_NAME)
    }
}

/**
 * Phase 2.8 (T075, US-8.2, FR-805/FR-806): rung 2 — background work
 * in bounded WorkManager chunks (~10 minutes each, checkpoint at every
 * boundary) or a tap-to-resume notification where the platform forbids
 * it. Also an [ExecutionHost]: `start()` re-schedules the last
 * scheduled chunk (if any) and `stop()` cancels it — that is the
 * scheduler/boot entry point to this rung (the engine's own host is
 * rung 1, selected by [HostSelector]).
 *
 * - `Data` carries only download IDs, never records (contract §4.4):
 *   the worker reads its rows from Room.
 * - A chunk is network-constrained (`CONNECTED`); the engine's network
 *   policy (2.11) still decides per download whether it may transfer.
 * - A refused chunk is never silent: when the work stays ENQUEUED (or
 *   BLOCKED) past the chunk window, the host posts tap-to-resume
 *   exactly once per stall. The check is armed at schedule time (a
 *   one-shot delayed job — cheap, no polling) and re-checked on every
 *   observed state change; it is disarmed when the chunk runs or ends.
 *   The delayed job is the only trigger that does not depend on a
 *   state emission, so a refusal with no further emission still
 *   notifies. Phase 3.5's scheduler tick will add a periodic drive.
 * - Boot re-schedules exactly the last scheduled chunk (ids persisted
 *   in [ChunkIdStore]) — work the user previously scheduled — and
 *   nothing when none was scheduled (contracts §4.6).
 *
 * The host is provided by `AppModule` (not an `@Inject` constructor)
 * because Dagger cannot provide the test seams (`nowMs`,
 * `stallWindowMs`, `scope`).
 */
class WorkChunkHost(
    private val enqueuer: WorkEnqueuer,
    private val notifier: ResumeNotifier,
    private val chunkIdStore: ChunkIdStore,
    private val workStates: Flow<ChunkWorkState>? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val stallWindowMs: Long = STALL_WINDOW_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ExecutionHost, ChunkScheduler {

    @Volatile
    private var lastScheduledAtMs: Long? = null

    @Volatile
    private var lastObservedState: ChunkWorkState? = null

    @Volatile
    private var stallNotified: Boolean = false

    private var stallCheckJob: Job? = null

    init {
        workStates?.let { states ->
            scope.launch {
                states.collect { state -> onWorkStateChanged(state, nowMs()) }
            }
        }
    }

    /**
     * Schedules one chunk over [ids]: persists the ids (for the boot
     * re-schedule), then enqueues the unique work, replacing any chunk
     * already queued. Empty ids are a no-op.
     */
    override suspend fun scheduleChunk(ids: List<Long>) {
        if (ids.isEmpty()) return
        chunkIdStore.setLastChunkIds(ids)
        enqueue(ids, ExistingWorkPolicy.REPLACE)
    }

    /**
     * Boot re-schedule (FR-806): re-enqueues the last scheduled chunk
     * with KEEP — a no-op when WorkManager already holds it, and a
     * re-creation when it was lost. Nothing is scheduled when no chunk
     * was ever scheduled: boot never starts new work.
     */
    suspend fun rescheduleAfterBoot() {
        val ids = chunkIdStore.lastChunkIds.first()
        if (ids.isNotEmpty()) enqueue(ids, ExistingWorkPolicy.KEEP)
    }

    /** Clears the persisted chunk (it finished with nothing remaining). */
    suspend fun clearPersistedChunk() {
        chunkIdStore.setLastChunkIds(emptyList())
    }

    /** Cancels the chunk work and forgets the persisted chunk. */
    override suspend fun cancelChunk() {
        enqueuer.cancelUniqueChunk()
        chunkIdStore.setLastChunkIds(emptyList())
        disarmStallCheck()
    }

    /** [ExecutionHost] entry: re-schedule the last chunk, if any. Fire-and-forget by design — enqueueing is fast and idempotent. */
    override fun start() {
        scope.launch {
            try {
                rescheduleAfterBoot()
            } catch (_: Exception) {
            }
        }
    }

    /** [ExecutionHost] entry: cancel the chunk work. */
    override fun stop() {
        scope.launch {
            try {
                cancelChunk()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Feeds an observed chunk-work state into the stall machine. A
     * running or finished chunk disarms the stall check and clears the
     * notified flag, so a later stall may notify again. An ENQUEUED or
     * BLOCKED state past the window notifies at once.
     */
    fun onWorkStateChanged(state: ChunkWorkState, now: Long) {
        lastObservedState = state
        when (state) {
            ChunkWorkState.RUNNING,
            ChunkWorkState.SUCCEEDED,
            ChunkWorkState.FAILED,
            ChunkWorkState.CANCELLED,
            ChunkWorkState.IDLE,
            -> {
                stallNotified = false
                disarmStallCheck()
            }
            ChunkWorkState.ENQUEUED, ChunkWorkState.BLOCKED -> checkStalled(now)
        }
    }

    /**
     * The stall check: when a chunk was scheduled at least
     * [stallWindowMs] ago and the work is still ENQUEUED/BLOCKED (or
     * never observed — the WorkManager flow emits the current state on
     * collect, so an unobserved state at check time means observation
     * has not started), post tap-to-resume exactly once per stall.
     */
    fun checkStalled(now: Long) {
        val scheduledAt = lastScheduledAtMs ?: return
        if (stallNotified) return
        if (now - scheduledAt < stallWindowMs) return
        val observed = lastObservedState
        if (observed != null &&
            observed != ChunkWorkState.ENQUEUED &&
            observed != ChunkWorkState.BLOCKED
        ) {
            return
        }
        stallNotified = true
        notifier.postTapToResume()
    }

    private fun enqueue(ids: List<Long>, policy: ExistingWorkPolicy) {
        lastScheduledAtMs = nowMs()
        stallNotified = false
        armStallCheck()
        enqueuer.enqueueUniqueChunk(buildData(ids), buildConstraints(), policy)
    }

    private fun armStallCheck() {
        stallCheckJob?.cancel()
        stallCheckJob = scope.launch {
            delay(stallWindowMs)
            checkStalled(nowMs())
        }
    }

    private fun disarmStallCheck() {
        stallCheckJob?.cancel()
        stallCheckJob = null
    }

    companion object {
        /** The unique-work name for the download chunk. */
        const val CHUNK_WORK_NAME = "neodm-download-chunk"

        /** The only key ever put in a chunk's WorkManager `Data`. */
        const val KEY_DOWNLOAD_IDS = "neodm_download_ids"

        /** One chunk runs at most ~10 minutes (contract §4.1). */
        const val CHUNK_BUDGET_MS = 10L * 60 * 1000

        /** A chunk still ENQUEUED past budget + grace was refused by the platform. */
        const val STALL_WINDOW_MS = CHUNK_BUDGET_MS + 2L * 60 * 1000

        /** Builds the chunk input: only the download ids, never a record (contract §4.4). */
        fun buildData(ids: List<Long>): Data =
            Data.Builder().putLongArray(KEY_DOWNLOAD_IDS, ids.toLongArray()).build()

        /** A chunk runs only on a connected network; the engine policy decides the rest. */
        fun buildConstraints(): Constraints =
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Folds `WorkInfo` states into one chunk state (RUNNING wins, then ENQUEUED, then the rest). */
        fun mapStates(states: List<WorkInfo.State>): ChunkWorkState {
            if (states.isEmpty()) return ChunkWorkState.IDLE
            return when {
                states.any { it == WorkInfo.State.RUNNING } -> ChunkWorkState.RUNNING
                states.any { it == WorkInfo.State.ENQUEUED } -> ChunkWorkState.ENQUEUED
                states.any { it == WorkInfo.State.BLOCKED } -> ChunkWorkState.BLOCKED
                states.any { it == WorkInfo.State.FAILED } -> ChunkWorkState.FAILED
                states.any { it == WorkInfo.State.CANCELLED } -> ChunkWorkState.CANCELLED
                states.all { it == WorkInfo.State.SUCCEEDED } -> ChunkWorkState.SUCCEEDED
                else -> ChunkWorkState.IDLE
            }
        }
    }
}
