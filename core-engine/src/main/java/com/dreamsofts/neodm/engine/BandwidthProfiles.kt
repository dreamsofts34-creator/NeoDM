package com.dreamsofts.neodm.engine

import java.util.Calendar

/**
 * Day/night bandwidth profiles (Phase 3.14, T105, FR-3.14-11).
 *
 * Pure: given the clock and the two caps, returns the cap in force.
 * The night window is `[nightStartHour, nightEndHour)` in local time
 * and may wrap past midnight (e.g. 00:00–06:00, the default). The
 * default night window is midnight–06:00 because that is when the
 * network is idle and the owner sleeps — the download may run faster
 * then; the day cap applies the rest of the time.
 *
 * The engine applies the result as the effective global cap (the
 * per-download cap still wins when it is lower — the effective rate
 * is always `min(per-download, global)`).
 */
object BandwidthProfiles {

    /** Default night window: midnight to 06:00 local. */
    const val DEFAULT_NIGHT_START_HOUR = 0
    const val DEFAULT_NIGHT_END_HOUR = 6

    /**
     * The cap in force at [nowMs] (bytes/sec, null = unlimited).
     *
     * @param enabled false → the day cap always (profiles off).
     * @param dayCapBps the day cap, null = unlimited.
     * @param nightCapBps the night cap, null = unlimited.
     * @param nightStartHour night window start, 0–23.
     * @param nightEndHour night window end, 0–23 (exclusive; may be
     *   below [nightStartHour] for a window that wraps midnight).
     */
    fun effectiveCapAt(
        nowMs: Long,
        enabled: Boolean,
        dayCapBps: Long?,
        nightCapBps: Long?,
        nightStartHour: Int,
        nightEndHour: Int,
    ): Long? {
        if (!enabled) return dayCapBps
        val hour = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        return if (isNightHour(hour, nightStartHour, nightEndHour)) nightCapBps else dayCapBps
    }

    /** True when [hour] (0–23) falls in the `[start, end)` night window. */
    fun isNightHour(hour: Int, start: Int, end: Int): Boolean {
        if (start == end) return false
        return if (start < end) hour in start until end else hour >= start || hour < end
    }
}
