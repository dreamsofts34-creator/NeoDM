package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadScheduleEntity
import java.time.Instant
import java.time.ZoneId

/**
 * Spec 025 G2 (§11): the per-download scheduler evaluator — 1DM's
 * `com.aspsine.multithreaddownload.util.Scheduler`, re-implemented in
 * NeoDM's own code.
 *
 * Pure functions over a [DownloadScheduleEntity] + clock — no engine
 * call, no Room, no Android dependency beyond `java.time` (API 26+,
 * minSdk 29). The side effects (pause/resume, speed limit, exact
 * alarm) live in the app-side runner; the completion actions
 * (sound/ringtone/vibration/notification) live in the notifications.
 *
 * The window rule is the queue scheduler's rule ([SchedulerEngine.inWindow]):
 * a stop after the start is a same-day range; a stop at or before the
 * start wraps past midnight. Per-download schedules are daily
 * recurring (the entity has no days mask or one-off date).
 */
object DownloadScheduleEvaluator {

    /**
     * The effective schedule for a download: its own row wins over the
     * global default (id 0); a download without its own row falls back
     * to the global row. An own row that is disabled means "off for
     * this download" — it does NOT fall through to the global row.
     */
    fun effectiveSchedule(
        own: DownloadScheduleEntity?,
        global: DownloadScheduleEntity?,
    ): DownloadScheduleEntity? = own ?: global

    /**
     * True when [nowMs] falls inside the schedule's window. A null
     * schedule, a disabled schedule, or a schedule with no start/stop
     * is never open.
     */
    fun isWindowOpen(schedule: DownloadScheduleEntity?, nowMs: Long): Boolean {
        if (schedule == null || !schedule.enabled) return false
        val start = schedule.startMinutes ?: return false
        val stop = schedule.stopMinutes ?: return false
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val nowMinutes = now.hour * 60 + now.minute
        return SchedulerEngine.inWindow(nowMinutes, start, stop)
    }

    /**
     * The next window start at or after [nowMs], or null when no future
     * window exists (no schedule, disabled, or no start configured).
     * Never returns a past instant.
     */
    fun nextWindowStart(schedule: DownloadScheduleEntity?, nowMs: Long): Long? {
        if (schedule == null || !schedule.enabled) return null
        val start = schedule.startMinutes ?: return null
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val todayStart = now.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() +
            start * 60_000L
        if (todayStart >= nowMs) return todayStart
        return todayStart + 24 * 60 * 60_000L
    }

    /**
     * True when the download may run on the current network: the
     * schedule's Wi-Fi-only flag ([DownloadScheduleEntity.wifi])
     * requires Wi-Fi. A null/disabled schedule imposes no constraint.
     * (`wifiOn` / `wifiOff` are actions — start on connect, pause on
     * disconnect — handled by the runner as transitions, not by this
     * predicate.)
     */
    fun mayRunOnNetwork(schedule: DownloadScheduleEntity?, isWifi: Boolean): Boolean {
        if (schedule == null || !schedule.enabled) return true
        if (schedule.wifi && !isWifi) return false
        return true
    }

    /** The speed limit to apply while the window is open (null = no limit). */
    fun effectiveSpeedLimit(schedule: DownloadScheduleEntity?): Long? {
        if (schedule == null || !schedule.enabled) return null
        if (!schedule.speedLimitEnabled) return null
        return schedule.downLimit
    }

    /** Retries allowed for a download started by this schedule (0 = none). */
    fun retryCount(schedule: DownloadScheduleEntity?): Int {
        if (schedule == null || !schedule.enabled) return 0
        return schedule.retryCount.coerceAtLeast(0)
    }
}
