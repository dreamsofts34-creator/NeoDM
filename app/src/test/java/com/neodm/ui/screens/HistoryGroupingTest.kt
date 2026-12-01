package com.neodm.ui.screens

import com.dreamsofts.neodm.neo.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Spec 021 B-01: history groups by day ("Today", "Yesterday", date)
 * and filters by title/URL.
 */
class HistoryGroupingTest {

    /** Today at 00:00 (the start of the current day, device timezone). */
    private fun startOfToday(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test
    fun `day labels are Today Yesterday and the date`() {
        val today = startOfToday()
        assertEquals("Today", historyDayLabel(today + 3_600_000))
        assertEquals("Yesterday", historyDayLabel(today - 3_600_000))
        val older = historyDayLabel(today - 3L * 24 * 60 * 60 * 1000)
        assertTrue(older.matches(Regex("\\d{1,2} \\w+ \\d{4}")))
    }

    @Test
    fun `grouping keeps newest day first and entries in order`() {
        val today = startOfToday()
        val entries = listOf(
            HistoryEntry("https://a.example/1", "One", today + 3_600_000),
            HistoryEntry("https://a.example/2", "Two", today + 2_000_000),
            HistoryEntry("https://b.example/1", "Three", today - 3_600_000),
            HistoryEntry("https://c.example/1", "Four", today - 3L * 24 * 60 * 60 * 1000),
        )
        val grouped = groupHistoryByDay(entries)
        assertEquals(listOf("Today", "Yesterday"), grouped.take(2).map { it.first })
        assertEquals(listOf("One", "Two"), grouped[0].second.map { it.title })
        assertEquals(listOf("Three"), grouped[1].second.map { it.title })
        assertEquals(1, grouped[2].second.size)
    }

    @Test
    fun `filter matches title or url case-insensitively`() {
        val entries = listOf(
            HistoryEntry("https://harryflix.example/x", "Harryflix", 1L),
            HistoryEntry("https://example.com/second", "Second page", 2L),
        )
        assertEquals(listOf("Harryflix"), filterHistory(entries, "harry").map { it.title })
        assertEquals(listOf("Second page"), filterHistory(entries, "EXAMPLE.COM/SECOND").map { it.title })
        assertEquals(entries, filterHistory(entries, "  "))
        assertTrue(filterHistory(entries, "zzz").isEmpty())
    }
}
