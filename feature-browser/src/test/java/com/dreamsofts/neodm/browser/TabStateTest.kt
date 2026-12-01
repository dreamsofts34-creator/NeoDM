package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tab state-machine unit tests (Phase 4.1, FR-403/FR-404, spec US-4.1).
 * Pure JVM tests against [TabManager] — no WebView. The live WebViews
 * live in `SystemWebViewEngine` and consult the machine; this test
 * proves the machine, never the engine.
 */
class TabStateTest {

    private fun manager(cap: Int = 2): TabManager = TabManager(liveCap = cap)

    @Test
    fun `open returns a tab with the url and appends in order`() {
        val tabs = manager()
        val first = tabs.openTab("https://a.example", nowMs = 100)
        val second = tabs.openTab("https://b.example", nowMs = 200)
        assertEquals(listOf(first.id, second.id), tabs.tabs.map { it.id })
        assertEquals("https://a.example", tabs.getTab(first.id)?.url)
        assertFalse(tabs.getTab(first.id)!!.suspended)
    }

    @Test
    fun `close removes the tab and recently-closed restores it with state`() {
        val tabs = manager()
        val tab = tabs.openTab("https://a.example", nowMs = 100)
        tabs.updateState(tab.id, title = "A", scrollX = 10, scrollY = 500, formState = """{"q":"x"}""")
        assertEquals(tab.id, tabs.closeTab(tab.id)?.id)
        assertNull(tabs.getTab(tab.id))
        val restored = tabs.restoreClosed(nowMs = 200)
        assertEquals(tab.id, restored?.id)
        assertEquals("https://a.example", restored?.url)
        assertEquals("A", restored?.title)
        assertEquals(10, restored?.scrollX)
        assertEquals(500, restored?.scrollY)
        assertEquals("""{"q":"x"}""", restored?.formState)
    }

    @Test
    fun `close of an unknown tab returns null and restores nothing`() {
        val tabs = manager()
        assertNull(tabs.closeTab("nope"))
        assertNull(tabs.restoreClosed(nowMs = 1))
    }

    @Test
    fun `restoreClosed by id restores that tab and leaves the others closed`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        val b = tabs.openTab("https://b.example", nowMs = 200)
        val c = tabs.openTab("https://c.example", nowMs = 300)
        tabs.closeTab(a.id)
        tabs.closeTab(b.id)
        tabs.closeTab(c.id)
        // Most recent first: c, b, a. Restore b (not the most recent).
        val restored = tabs.restoreClosed(b.id, nowMs = 400)
        assertEquals(b.id, restored?.id)
        assertEquals("https://b.example", restored?.url)
        assertEquals(listOf(c.id, a.id), tabs.recentlyClosed().map { it.id })
        assertEquals(listOf(b.id), tabs.tabs.map { it.id })
    }

    @Test
    fun `restoreClosed by unknown id returns null and closes nothing`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        tabs.closeTab(a.id)
        assertNull(tabs.restoreClosed("nope", nowMs = 200))
        assertEquals(listOf(a.id), tabs.recentlyClosed().map { it.id })
    }

    @Test
    fun `reorder moves a tab in switcher order`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        val b = tabs.openTab("https://b.example", nowMs = 2)
        val c = tabs.openTab("https://c.example", nowMs = 3)
        tabs.reorder(0, 2)
        assertEquals(listOf(b.id, c.id, a.id), tabs.tabs.map { it.id })
    }

    @Test
    fun `reorder with an out-of-range index is a no-op`() {
        val tabs = manager()
        val a = tabs.openTab("https://a.example", nowMs = 1)
        tabs.reorder(0, 5)
        tabs.reorder(9, 0)
        assertEquals(listOf(a.id), tabs.tabs.map { it.id })
    }

    @Test
    fun `group and pin update the tab`() {
        val tabs = manager()
        val tab = tabs.openTab("https://a.example", nowMs = 1)
        assertTrue(tabs.setPinned(tab.id, true))
        assertTrue(tabs.setGroup(tab.id, "g1"))
        val updated = tabs.getTab(tab.id)!!
        assertTrue(updated.pinned)
        assertEquals("g1", updated.groupId)
        assertFalse(tabs.setPinned("nope", true))
    }

    @Test
    fun `duplicate copies url title scroll form and profile but not pinned`() {
        val tabs = manager(cap = 8)
        val tab = tabs.openTab("https://a.example", BrowserProfile.INCOGNITO, nowMs = 1)
        tabs.updateState(tab.id, title = "A", scrollY = 300, formState = "f")
        tabs.setPinned(tab.id, true)
        val copy = tabs.duplicate(tab.id, nowMs = 2)!!
        assertEquals("https://a.example", copy.url)
        assertEquals("A", copy.title)
        assertEquals(300, copy.scrollY)
        assertEquals("f", copy.formState)
        assertEquals(BrowserProfile.INCOGNITO, copy.profile)
        assertFalse(copy.pinned)
        assertTrue(tab.id != copy.id)
    }

    @Test
    fun `close-others keeps only the named tab`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        tabs.openTab("https://b.example", nowMs = 2)
        tabs.openTab("https://c.example", nowMs = 3)
        val closed = tabs.closeOthers(a.id)
        assertEquals(2, closed.size)
        assertEquals(listOf(a.id), tabs.tabs.map { it.id })
        assertEquals(2, tabs.recentlyClosed().size)
    }

    @Test
    fun `exceeding the live cap suspends the LRU unpinned tab`() {
        val tabs = manager(cap = 2)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        tabs.openTab("https://b.example", nowMs = 2)
        tabs.openTab("https://c.example", nowMs = 3)
        assertTrue(tabs.getTab(a.id)!!.suspended)
        assertFalse(tabs.getTab(tabs.tabs[1].id)!!.suspended)
        assertEquals(1, tabs.suspendedTabs().size)
        assertEquals(2, tabs.liveTabs().size)
    }

    @Test
    fun `pinned tabs suspend last - an unpinned LRU tab suspends first`() {
        val tabs = manager(cap = 2)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        tabs.setPinned(a.id, true)
        val b = tabs.openTab("https://b.example", nowMs = 2)
        tabs.openTab("https://c.example", nowMs = 3)
        // a is pinned (oldest) but b (unpinned) suspends first.
        assertFalse(tabs.getTab(a.id)!!.suspended)
        assertTrue(tabs.getTab(b.id)!!.suspended)
    }

    @Test
    fun `pinned tabs suspend when every live tab is pinned`() {
        val tabs = manager(cap = 1)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        tabs.setPinned(a.id, true)
        tabs.openTab("https://b.example", nowMs = 2)
        assertTrue(tabs.getTab(a.id)!!.suspended)
    }

    @Test
    fun `suspend and restore keep url scroll and form state`() {
        val tabs = manager(cap = 8)
        val tab = tabs.openTab("https://a.example", nowMs = 1)
        tabs.updateState(tab.id, scrollY = 750, formState = "draft")
        assertTrue(tabs.suspendTab(tab.id))
        assertTrue(tabs.getTab(tab.id)!!.suspended)
        assertFalse(tabs.suspendTab(tab.id))
        assertTrue(tabs.restoreTab(tab.id, nowMs = 2))
        val restored = tabs.getTab(tab.id)!!
        assertFalse(restored.suspended)
        assertEquals("https://a.example", restored.url)
        assertEquals(750, restored.scrollY)
        assertEquals("draft", restored.formState)
        assertFalse(tabs.restoreTab(tab.id, nowMs = 3))
    }

    @Test
    fun `restore respects the cap - another tab suspends instead`() {
        val tabs = manager(cap = 1)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        val b = tabs.openTab("https://b.example", nowMs = 2)
        assertTrue(tabs.getTab(a.id)!!.suspended)
        assertTrue(tabs.restoreTab(a.id, nowMs = 3))
        assertFalse(tabs.getTab(a.id)!!.suspended)
        assertTrue(tabs.getTab(b.id)!!.suspended)
    }

    @Test
    fun `markActive refreshes LRU order`() {
        val tabs = manager(cap = 2)
        val a = tabs.openTab("https://a.example", nowMs = 1)
        val b = tabs.openTab("https://b.example", nowMs = 2)
        tabs.markActive(a.id, nowMs = 3)
        tabs.openTab("https://c.example", nowMs = 4)
        // a was touched most recently, so b (now LRU) suspends.
        assertFalse(tabs.getTab(a.id)!!.suspended)
        assertTrue(tabs.getTab(b.id)!!.suspended)
    }

    // Spec 016 (§4/§5): the new-tab handoff opens next to the parent,
    // and the drawer's drag-reorder moves tabs in the list.

    @Test
    fun `openTabAfter inserts directly after the parent`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        val b = tabs.openTab("https://b.example", nowMs = 200)
        val child = tabs.openTabAfter(a.id, "https://child.example", nowMs = 300)
        assertEquals(listOf(a.id, child.id, b.id), tabs.tabs.map { it.id })
        assertEquals("https://child.example", tabs.getTab(child.id)?.url)
    }

    @Test
    fun `openTabAfter with an unknown parent appends at the end`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        val child = tabs.openTabAfter("nope", "https://child.example", nowMs = 200)
        assertEquals(listOf(a.id, child.id), tabs.tabs.map { it.id })
    }

    @Test
    fun `openTabAfter never suspends the new tab under the live cap`() {
        val tabs = manager(cap = 2)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        tabs.openTab("https://b.example", nowMs = 200)
        // Both live slots are taken; the new tab still loads.
        val child = tabs.openTabAfter(a.id, "https://child.example", nowMs = 300)
        assertFalse(tabs.getTab(child.id)!!.suspended)
        assertEquals(
            listOf("https://a.example", "https://child.example", "https://b.example"),
            tabs.tabs.map { it.url },
        )
    }

    @Test
    fun `reorder moves a tab to the target index`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        val b = tabs.openTab("https://b.example", nowMs = 200)
        val c = tabs.openTab("https://c.example", nowMs = 300)
        tabs.reorder(0, 2)
        assertEquals(listOf(b.id, c.id, a.id), tabs.tabs.map { it.id })
        tabs.reorder(2, 0)
        assertEquals(listOf(a.id, b.id, c.id), tabs.tabs.map { it.id })
    }

    @Test
    fun `reorder ignores out-of-range indices`() {
        val tabs = manager(cap = 8)
        val a = tabs.openTab("https://a.example", nowMs = 100)
        val b = tabs.openTab("https://b.example", nowMs = 200)
        tabs.reorder(-1, 1)
        tabs.reorder(0, 5)
        assertEquals(listOf(a.id, b.id), tabs.tabs.map { it.id })
    }
}
