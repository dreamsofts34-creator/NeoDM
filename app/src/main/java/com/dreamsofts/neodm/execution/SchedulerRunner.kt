package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.downloads.SchedulerEngine
import com.dreamsofts.neodm.downloads.SchedulerEngine.QueueSchedule
import com.dreamsofts.neodm.runtime.HealLog

/**
 * Scheduler runner (Phase 3.5, FR-3.5-02/03, contracts §5.2/§5.3/§5.5).
 *
 * Drives the execution ladder only — [ChunkScheduler.scheduleChunk] /
 * [AlarmSource.setExact] / [ChunkScheduler.cancelChunk] — and never
 * calls the engine directly. Window close checkpoints + pauses through
 * [pauseDownloads], which the DI wiring binds to
 * `DownloadCommands.pause` (lane A T006/T010): `pause()` returns only
 * after the checkpoint is committed (engine FR-024), so no segment is
 * killed mid-write (contracts §5.3).
 *
 * The exact-alarm rung is attempted only with the grant
 * ([AlarmSource.canScheduleExactAlarms]); without it the window runs
 * via chunks and the UI states the precision honestly (contracts §5.5).
 *
 * The runner is deliberately engine-free: [SchedulerEngine] evaluates
 * windows purely, and this class only acts on the evaluation.
 */
class SchedulerRunner(
    private val chunkScheduler: ChunkScheduler,
    private val alarmSource: AlarmSource,
    /** All queue schedules (wired to the queue repository by lane A T010). */
    private val queueSchedules: suspend () -> List<QueueSchedule>,
    /** QUEUED/RUNNING download ids for a queue (wired to the DAO query by lane B T034). */
    private val queueDownloadIds: suspend (queueId: Long) -> List<Long>,
    /** Pauses downloads (checkpoint + pause); wired to `DownloadCommands.pause`. */
    private val pauseDownloads: suspend (ids: List<Long>) -> Unit,
    private val healLog: HealLog? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Queues whose window is currently open (in-memory only). */
    private val openQueues = mutableSetOf<Long>()

    /**
     * Evaluates every queue against [nowMs] and acts on transitions:
     * window opened → schedule a chunk (+ arm the exact alarm for the
     * next start when granted); window closed → cancel the chunk and
     * pause the queue's downloads (checkpoint + pause). A queue already
     * in its state is a no-op. Never starts work outside a window.
     */
    suspend fun evaluate(nowMs: Long = this.nowMs()) {
        for (schedule in queueSchedules()) {
            if (SchedulerEngine.isWindowOpen(schedule, nowMs)) {
                openWindow(schedule, nowMs)
            } else {
                closeWindow(schedule, nowMs)
            }
        }
    }

    private suspend fun openWindow(schedule: QueueSchedule, nowMs: Long) {
        if (!openQueues.add(schedule.queueId)) return
        healLog?.log("app", "WINDOW_OPEN", "SCHEDULED", "APP_ALIVE")
        val ids = queueDownloadIds(schedule.queueId)
        chunkScheduler.scheduleChunk(ids)
        // Arm the exact alarm for the NEXT window start, only with the
        // grant — the current window is already running via the chunk.
        if (alarmSource.canScheduleExactAlarms()) {
            SchedulerEngine.nextWindowStart(schedule, nowMs)?.let { alarmSource.setExact(it) }
        }
    }

    private suspend fun closeWindow(schedule: QueueSchedule, nowMs: Long) {
        if (!openQueues.remove(schedule.queueId)) return
        healLog?.log("app", "WINDOW_CLOSE", "PAUSED", "APP_ALIVE")
        chunkScheduler.cancelChunk()
        // Pause checkpoints first (engine FR-024): no segment is killed
        // mid-write. Pausing an empty queue is a no-op.
        val ids = queueDownloadIds(schedule.queueId)
        if (ids.isNotEmpty()) pauseDownloads(ids)
    }
}

/**
 * The chunk half of the execution ladder, as a seam for
 * [SchedulerRunner] (and its tests). Production binds [WorkChunkHost].
 */
interface ChunkScheduler {
    suspend fun scheduleChunk(ids: List<Long>)
    suspend fun cancelChunk()
}
