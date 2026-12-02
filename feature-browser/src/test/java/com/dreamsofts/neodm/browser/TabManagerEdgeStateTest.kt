package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Edge-state tests (spec 022, R2-3) for the tab state machine's
 * process-death path. Pure JVM — no WebView.
 *
 * A restart is simulated by building a fresh [TabManager] and
 * restoring only the persisted live tabs ([TabManager.restoreAll]),
 * which is what the startup path can feed it: closing deletes the
 * row, so a closed tab has no persisted record.
 *
 * Expected results against current code:
 * - `recently closed tabs survive a restart` FAILS: the fresh
 *   manager's closed stack is empty — Recently closed is lost on
 *   process death (Chrome restores it). (R2-3 D3.)
 * - `live tabs restore with scroll and form state` PASSES: the
 *   restore path itself is sound for live tabs — pinned so a fix
 *   for the closed-tabs gap does not regress it.
 */
class TabManagerEdgeStateTest {

    private fun manager(cap: Int = 4): TabManager = TabManager(liveCap = cap)

    @Test
    fun `recently closed tabs survive a restart`() {
        val tabs = manager()
        val tab = tabs.openTab("https://a.example", nowMs = 100)
        tabs.updateState(tab.id, title = "A", scrollX = 10, scrollY = 500)
        tabs.closeTab(tab.id)
        assertEquals(listOf(tab.id), tabs.recentlyClosed().map { it.id })

        // Process death: a fresh manager restores the persisted live
        // tabs AND the persisted closed list (spec 022, E-5). The
        // closed list is a separate record from the live tabs — the
        // first version of this test fed only the live tabs to
        // restoreAll, which cannot carry a closed tab (it is not in
        // the live list); the restart path feeds the closed list
        // through restoreClosedAll.
        val restarted = manager()
        restarted.restoreAll(tabs.tabs)
        restarted.restoreClosedAll(tabs.recentlyClosed())

        assertEquals(listOf(tab.id), restarted.recentlyClosed().map { it.id })
    }

    @Test
    fun `live tabs restore with scroll and form state`() {
        val tabs = manager()
        val tab = tabs.openTab("https://a.example", nowMs = 100)
        tabs.updateState(
            tab.id,
            title = "A",
            scrollX = 10,
            scrollY = 500,
            formState = """{"q":"x"}""",
        )

        val restarted = manager()
        val restored = restarted.restoreAll(tabs.tabs)

        assertEquals(1, restored.size)
        assertEquals("https://a.example", restored[0].url)
        assertEquals("A", restored[0].title)
        assertEquals(10, restored[0].scrollX)
        assertEquals(500, restored[0].scrollY)
        assertEquals("""{"q":"x"}""", restored[0].formState)
        assertFalse(restored[0].suspended)
    }
}
