package com.neodm.ui.model

import com.dreamsofts.neodm.neo.HistoryEntry

/**
 * The History screen's sort (spec 025 UX-02). DATE_NEWEST is the
 * screen's current order (newest first); DATE_OLDEST and NAME_A_Z
 * are the new orders.
 */
enum class HistorySort {
    DATE_NEWEST,
    DATE_OLDEST,
    NAME_A_Z,
}

/** The History screen's date-range filter (spec 025 UX-02). */
enum class HistoryRange {
    ALL,
    TODAY,
    LAST_7_DAYS,
    LAST_30_DAYS,
}

/**
 * Sorts history entries (spec 025 UX-02). DATE_NEWEST is the stored
 * order (newest first); DATE_OLDEST reverses it; NAME_A_Z sorts by
 * title (case-insensitive), falling back to the URL for blank
 * titles, then by newest first. Pure — unit-tested.
 */
fun sortHistory(
    entries: List<HistoryEntry>,
    sort: HistorySort,
): List<HistoryEntry> = when (sort) {
    HistorySort.DATE_NEWEST -> entries.sortedByDescending { it.visitedAt }
    HistorySort.DATE_OLDEST -> entries.sortedBy { it.visitedAt }
    HistorySort.NAME_A_Z -> entries.sortedWith(
        compareBy(
            { (it.title.ifBlank { it.url }).lowercase() },
            { -it.visitedAt },
        ),
    )
}

/**
 * Filters history by date range (spec 025 UX-02). TODAY is the
 * calendar day (the device's zone, like the day labels); the 7/30
 * day ranges are rolling windows from now. Pure — unit-tested.
 */
fun filterHistoryByRange(
    entries: List<HistoryEntry>,
    range: HistoryRange,
    now: Long = System.currentTimeMillis(),
): List<HistoryEntry> = when (range) {
    HistoryRange.ALL -> entries
    HistoryRange.TODAY -> entries.filter { historyDayOf(it.visitedAt) == historyDayOf(now) }
    HistoryRange.LAST_7_DAYS -> entries.filter { it.visitedAt in (now - 7L * 24 * 60 * 60 * 1000)..now }
    HistoryRange.LAST_30_DAYS -> entries.filter { it.visitedAt in (now - 30L * 24 * 60 * 60 * 1000)..now }
}

/** The calendar day of a timestamp (year * 1000 + day-of-year, device zone). */
internal fun historyDayOf(time: Long): Int {
    val cal = java.util.Calendar.getInstance(java.util.TimeZone.getDefault())
    cal.timeInMillis = time
    return cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR)
}
