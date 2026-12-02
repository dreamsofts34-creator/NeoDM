package com.dreamsofts.neodm.downloads

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Scheduler evaluation (Phase 3.5, contracts §5, data-model.md §2.3).
 *
 * Pure functions over queue rows + clock — no engine call, no Room, no
 * Android dependency beyond `java.time` (API 26+, minSdk 29). The side
 * effects (scheduleChunk / setExact / cancelChunk) live in
 * [com.dreamsofts.neodm.execution.SchedulerRunner]; the cap accounting
 * lives in the engine checkpoint path (T044).
 *
 * A window is a permission to run a chunk, never a promise to start at
 * an exact minute (contracts §5.1): [nextWindowStart] returns the next
 * window start, and the UI states the precision honestly.
 */
object SchedulerEngine {

    /** Day bitmask (Mon–Sun), matching the `queues.scheduleDays` column. */
    const val MON: Int = 1 shl 0
    const val TUE: Int = 1 shl 1
    const val WED: Int = 1 shl 2
    const val THU: Int = 1 shl 3
    const val FRI: Int = 1 shl 4
    const val SAT: Int = 1 shl 5
    const val SUN: Int = 1 shl 6
    const val ALL_DAYS: Int = MON or TUE or WED or THU or FRI or SAT or SUN

    /** Data-cap suggestion (carried-forward number, not an imposed value). */
    const val SUGGESTED_CAP_MB: Long = 200
    const val SUGGESTED_CAP_HOURS: Long = 5

    /** One queue's schedule + cap, mirroring the `queues` row (data-model §1.1). */
    data class QueueSchedule(
        val queueId: Long,
        val queueName: String = "",
        val scheduleEnabled: Boolean,
        val scheduleStartMinutes: Int?,
        val scheduleStopMinutes: Int?,
        /** Bitmask Mon–Sun; null = every day. */
        val scheduleDays: Int?,
        /** Epoch ms for a one-off window; null = recurring. */
        val scheduleOnceDate: Long?,
        val capEnabled: Boolean,
        /** Cap size in bytes per period; null = no cap value set. */
        val capBytes: Long?,
        /** Period length in hours; null = no cap value set. */
        val capHours: Long?,
        /** Start of the current accounting period; null = period not started. */
        val capPeriodStartMs: Long?,
        /** Bytes actually written in the current period. */
        val capBytesUsed: Long = 0,
    )

    /**
     * True when [nowMs] falls inside the queue's window. A disabled
     * schedule, or a schedule with no start/stop, is never open. A stop
     * at or before the start wraps past midnight (overnight window).
     */
    fun isWindowOpen(schedule: QueueSchedule, nowMs: Long): Boolean {
        if (!schedule.scheduleEnabled) return false
        val start = schedule.scheduleStartMinutes ?: return false
        val stop = schedule.scheduleStopMinutes ?: return false
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = now.toLocalDate()
        val nowMinutes = now.hour * 60 + now.minute
        if (schedule.scheduleOnceDate != null) {
            val onceDay = Instant.ofEpochMilli(schedule.scheduleOnceDate).atZone(zone).toLocalDate()
            if (today != onceDay) return false
            return inWindow(nowMinutes, start, stop)
        }
        val days = schedule.scheduleDays ?: ALL_DAYS
        if (days and dayBit(today) == 0) return false
        return inWindow(nowMinutes, start, stop)
    }

    /**
     * The next window start at or after [nowMs], or null when no future
     * window exists (one-off date already past, or no start configured).
     * Never returns a past instant.
     */
    fun nextWindowStart(schedule: QueueSchedule, nowMs: Long): Long? {
        if (!schedule.scheduleEnabled) return null
        val start = schedule.scheduleStartMinutes ?: return null
        val stop = schedule.scheduleStopMinutes ?: return null
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        if (schedule.scheduleOnceDate != null) {
            val onceDay = Instant.ofEpochMilli(schedule.scheduleOnceDate).atZone(zone).toLocalDate()
            val candidate = windowStartMs(onceDay, start, zone)
            // A one-off window whose start already passed never re-opens,
            // even if the window itself is still open — the start is the
            // trigger, not the open interval.
            return if (candidate >= nowMs) candidate else null
        }
        val days = schedule.scheduleDays ?: ALL_DAYS
        // Look ahead 8 days (today + a full week) so a window that opens
        // later today, or on the next matching day, is always found.
        for (offset in 0..7) {
            val day = now.toLocalDate().plusDays(offset.toLong())
            if (days and dayBit(day) == 0) continue
            val candidate = windowStartMs(day, start, zone)
            if (candidate >= nowMs) return candidate
        }
        return null
    }

    /**
     * True when the queue's data cap is spent in the current period:
     * the cap is enabled, both cap values are set, a period has
     * started, `nowMs` is still inside that period, and the bytes
     * actually written reach the cap. A period that already ended is
     * not spent — the next period starts clean.
     */
    fun capSpent(schedule: QueueSchedule, nowMs: Long): Boolean {
        if (!schedule.capEnabled) return false
        val capBytes = schedule.capBytes ?: return false
        val capHours = schedule.capHours ?: return false
        val periodStart = schedule.capPeriodStartMs ?: return false
        if (capBytes <= 0 || capHours <= 0) return false
        val periodEnd = periodStart + capHours * 3_600_000L
        if (nowMs >= periodEnd) return false
        return schedule.capBytesUsed >= capBytes
    }

    /** End of the current cap period, or null when no period has started. */
    fun capPeriodEndMs(schedule: QueueSchedule): Long? {
        val capHours = schedule.capHours ?: return null
        val periodStart = schedule.capPeriodStartMs ?: return null
        return periodStart + capHours * 3_600_000L
    }

    /**
     * True when [minuteOfDay] falls inside a window from [start] to
     * [stop] minutes after midnight. A stop after the start is a
     * same-day range; a stop at or before the start wraps past midnight
     * (overnight window: [start, 24:00) and [00:00, stop)). Shared by
     * the per-download evaluator ([DownloadScheduleEvaluator]) — the
     * rule is one rule, in one place.
     */
    internal fun inWindow(minuteOfDay: Int, start: Int, stop: Int): Boolean =
        if (stop > start) minuteOfDay in start until stop
        else minuteOfDay >= start || minuteOfDay < stop

    /** Bit for one [LocalDate]'s day of week (Mon = [MON] … Sun = [SUN]). */
    private fun dayBit(day: LocalDate): Int = when (day.dayOfWeek.value) {
        1 -> MON
        2 -> TUE
        3 -> WED
        4 -> THU
        5 -> FRI
        6 -> SAT
        else -> SUN
    }

    /** Epoch ms of `start` minutes after midnight on [day]. */
    private fun windowStartMs(day: LocalDate, startMinutes: Int, zone: ZoneId): Long =
        day.atStartOfDay(zone).toInstant().toEpochMilli() + startMinutes * 60_000L
}
