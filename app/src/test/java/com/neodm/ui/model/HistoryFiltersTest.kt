package com.neodm.ui.model

import com.dreamsofts.neodm.neo.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * History sort / range-filter tests (spec 025 UX-02). Pure — no
 * Android, no state.
 */
class HistoryFiltersTest {

    /** Noon local time, so "yesterday" is unambiguous. */
    private fun noonNow(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 12)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun entry(url: String, title: String, visitedAt: Long) =
        HistoryEntry(url = url, title = title, visitedAt = visitedAt)

    @Test
    fun `sort newest is stored order, oldest reverses it`() {
        val now = noonNow()
        val entries = listOf(
            entry("https://a.example", "A", now - 3000),
            entry("https://b.example", "B", now - 1000),
            entry("https://c.example", "C", now - 2000),
        )
        assertEquals(
            listOf("https://b.example", "https://c.example", "https://a.example"),
            sortHistory(entries, HistorySort.DATE_NEWEST).map { it.url },
        )
        assertEquals(
            listOf("https://a.example", "https://c.example", "https://b.example"),
            sortHistory(entries, HistorySort.DATE_OLDEST).map { it.url },
        )
    }

    @Test
    fun `sort name is case-insensitive and falls back to the URL`() {
        val now = noonNow()
        val entries = listOf(
            entry("https://z.example", "banana", now - 1000),
            entry("https://a.example", "Apple", now - 2000),
            entry("https://m.example", "", now - 3000),
        )
        assertEquals(
            listOf("https://a.example", "https://z.example", "https://m.example"),
            sortHistory(entries, HistorySort.NAME_A_Z).map { it.url },
        )
    }

    @Test
    fun `range filter narrows by calendar day and rolling windows`() {
        val now = noonNow()
        val day = 24L * 60 * 60 * 1000
        val entries = listOf(
            entry("https://today.example", "Today", now - 1000),
            entry("https://yesterday.example", "Yesterday", now - day - 1000),
            entry("https://week.example", "Week", now - 6 * day),
            entry("https://month.example", "Month", now - 20 * day),
            entry("https://old.example", "Old", now - 40 * day),
        )
        assertEquals(5, filterHistoryByRange(entries, HistoryRange.ALL, now).size)
        assertEquals(
            listOf("https://today.example"),
            filterHistoryByRange(entries, HistoryRange.TODAY, now).map { it.url },
        )
        assertEquals(
            listOf("https://today.example", "https://yesterday.example", "https://week.example"),
            filterHistoryByRange(entries, HistoryRange.LAST_7_DAYS, now).map { it.url },
        )
        assertEquals(
            listOf("https://today.example", "https://yesterday.example", "https://week.example", "https://month.example"),
            filterHistoryByRange(entries, HistoryRange.LAST_30_DAYS, now).map { it.url },
        )
    }

    @Test
    fun `range filter drops future-dated entries from the rolling windows`() {
        val now = noonNow()
        val entries = listOf(entry("https://future.example", "Future", now + 60_000))
        assertTrue(filterHistoryByRange(entries, HistoryRange.LAST_7_DAYS, now).isEmpty())
        assertEquals(1, filterHistoryByRange(entries, HistoryRange.ALL, now).size)
    }
}
