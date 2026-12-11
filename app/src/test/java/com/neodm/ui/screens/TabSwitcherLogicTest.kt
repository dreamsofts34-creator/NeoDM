package com.neodm.ui.screens

import com.neodm.ui.model.BrowserTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The switcher's tab grouping + filtering (spec 018 §3, spec 019 §4) — pure functions. */
class TabSwitcherLogicTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun tab(id: Long, title: String, lastUsedAt: Long) =
        BrowserTab(id = id, title = title, lastUsedAt = lastUsedAt)

    @Test
    fun `a tab shown today is active, a tab shown 15 days ago is inactive`() {
        assertFalse(isInactiveTab(tab(1, "Today", now), now))
        assertFalse(isInactiveTab(tab(2, "Six days", now - 6 * day), now))
        assertFalse(isInactiveTab(tab(3, "Thirteen days", now - 13 * day), now))
        assertTrue(isInactiveTab(tab(4, "Fifteen days", now - 15 * day), now))
    }

    @Test
    fun `a never-shown tab counts as just-used, never inactive`() {
        assertFalse(isInactiveTab(tab(1, "Background", 0L), now))
    }

    @Test
    fun `partition splits active from inactive, keeping order`() {
        val tabs = listOf(
            tab(1, "A", now),
            tab(2, "B", now - 15 * day),
            tab(3, "C", now - 16 * day),
            tab(4, "D", now - 2 * day),
        )
        val (active, inactive) = partitionTabs(tabs, now)
        assertEquals(listOf(1L, 4L), active.map { it.id })
        assertEquals(listOf(2L, 3L), inactive.map { it.id })
    }

    @Test
    fun `filter matches title or URL, case-insensitively`() {
        val tabs = listOf(
            BrowserTab(id = 1, title = "Harryflix", url = "https://example.com/harry"),
            BrowserTab(id = 2, title = "Second", url = "https://example.com/second"),
            BrowserTab(id = 3, title = "New tab", url = null),
        )
        assertEquals(listOf(1L), filterTabs(tabs, "harry").map { it.id })
        assertEquals(listOf(1L), filterTabs(tabs, "HARRY").map { it.id })
        assertEquals(listOf(2L), filterTabs(tabs, "second").map { it.id })
        assertEquals(listOf(1L, 2L, 3L), filterTabs(tabs, "").map { it.id })
        assertEquals(emptyList<Long>(), filterTabs(tabs, "zzz").map { it.id })
    }
}
