package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.downloads.DownloadScheduleEvaluator
import com.dreamsofts.neodm.runtime.HealLog

/**
 * Per-download schedule runner (spec 025 G2, §11 — 1DM's Scheduler).
 *
 * The per-download twin of [SchedulerRunner]: it evaluates every
 * download's effective schedule (its own row, else the global default)
 * against the clock and the network, and acts on transitions — window
 * opened → apply the schedule's speed limit + resume; window closed
 * (or Wi-Fi lost under a Wi-Fi-only schedule) → restore the previous
 * speed limit + pause (checkpoint + pause).
 *
 * Two deliberate restraints, so the scheduler never fights the user:
 * - It only restarts what it stopped. A row the USER paused stays
 *   paused even inside its window; a row the scheduler paused at the
 *   last window close resumes at the next open. QUEUED rows (waiting
 *   for their window) always start.
 * - It restores the row's own speed cap on window close. The
 *   schedule's limit wins inside the window, but a cap the user set
 *   in the editor is never lost to it.
 *
 * The runner is deliberately engine-free (like [SchedulerRunner]):
 * every side effect is a seam, so the tests drive it with fakes and
 * no engine, alarm, or network runs here. The caller drives
 * [evaluate] on a tick AND on network change — the Wi-Fi on/off
 * actions (`wifiOn` start on connect, `wifiOff` pause on disconnect)
 * are transitions of the same evaluation, not separate code paths.
 */
class DownloadScheduleRunner(
    /** All schedule rows (per-download + the global default, id 0). */
    private val schedules: suspend () -> List<DownloadScheduleEntity>,
    /** Every non-terminal download id the schedules apply to. */
    private val allDownloadIds: suspend () -> List<Long>,
    /** The row's current status (null = the row is gone). */
    private val downloadStatus: suspend (downloadId: Long) -> DownloadStatus?,
    /** The row's current stored speed cap (null = no cap). */
    private val currentSpeedLimit: suspend (downloadId: Long) -> Long?,
    /** Resumes downloads (wired to the engine). */
    private val resumeDownloads: suspend (ids: List<Long>) -> Unit,
    /** Pauses downloads (checkpoint + pause; wired to the engine). */
    private val pauseDownloads: suspend (ids: List<Long>) -> Unit,
    /** Applies a speed cap (null = no cap; wired to the engine). */
    private val applySpeedLimit: suspend (id: Long, bytesPerSec: Long?) -> Unit,
    /** The current network: true when on Wi-Fi. */
    private val isWifi: () -> Boolean,
    private val alarmSource: AlarmSource,
    private val healLog: HealLog? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Downloads whose window is currently open (in-memory only). */
    private val openDownloads = mutableSetOf<Long>()

    /** Downloads the scheduler itself paused (restartable at the next open). */
    private val pausedByScheduler = mutableSetOf<Long>()

    /** The speed cap each open download had before the schedule's limit. */
    private val previousCap = mutableMapOf<Long, Long?>()

    /**
     * Evaluates every download against its effective schedule and acts
     * on transitions. A download without a schedule (no own row, no
     * global row) is untouched. Never starts work outside a window.
     */
    suspend fun evaluate(nowMs: Long = this.nowMs()) {
        val all = schedules()
        val global = all.firstOrNull { it.downloadId == DownloadScheduleEntity.GLOBAL_SCHEDULE_ID }
        val ownById = all
            .filter { it.downloadId != DownloadScheduleEntity.GLOBAL_SCHEDULE_ID }
            .associateBy { it.downloadId }
        val wifi = isWifi()
        for (id in allDownloadIds()) {
            val effective = DownloadScheduleEvaluator.effectiveSchedule(ownById[id], global)
            val open = effective != null &&
                DownloadScheduleEvaluator.isWindowOpen(effective, nowMs) &&
                DownloadScheduleEvaluator.mayRunOnNetwork(effective, wifi)
            if (open) openWindow(id, effective!!, nowMs) else closeWindow(id)
        }
    }

    private suspend fun openWindow(id: Long, schedule: DownloadScheduleEntity, nowMs: Long) {
        if (!openDownloads.add(id)) return
        healLog?.log("app", "SCHEDULE_OPEN", "RESUMED", "APP_ALIVE")
        // The schedule's limit wins inside the window — but the row's
        // own cap is remembered first, so the close restores it.
        previousCap[id] = currentSpeedLimit(id)
        DownloadScheduleEvaluator.effectiveSpeedLimit(schedule)?.let { limit ->
            applySpeedLimit(id, limit)
        }
        // Only restart what the scheduler stopped (or what is still
        // waiting in the queue) — a user-paused row stays paused.
        val status = downloadStatus(id)
        if (status == DownloadStatus.QUEUED ||
            (status == DownloadStatus.PAUSED && pausedByScheduler.remove(id))
        ) {
            resumeDownloads(listOf(id))
        }
        // Arm the exact alarm for the NEXT window start, only when the
        // schedule asks for it and the grant exists — the current
        // window is already running.
        if (schedule.alarmClock && alarmSource.canScheduleExactAlarms()) {
            DownloadScheduleEvaluator.nextWindowStart(schedule, nowMs)?.let { alarmSource.setExact(it) }
        }
    }

    private suspend fun closeWindow(id: Long) {
        if (!openDownloads.remove(id)) return
        healLog?.log("app", "SCHEDULE_CLOSE", "PAUSED", "APP_ALIVE")
        // Restore the row's own cap (or clear it when it had none).
        applySpeedLimit(id, previousCap.remove(id))
        // Only a running download is paused — a QUEUED row never
        // started, so it stays QUEUED for the next window; a
        // user-paused row is already paused.
        if (downloadStatus(id) == DownloadStatus.RUNNING) {
            pausedByScheduler.add(id)
            pauseDownloads(listOf(id))
        }
    }
}
