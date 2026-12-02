package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Tab persistence tests (spec 016, §5): the drawer's tabs survive a
 * restart — the host restores the cold-start snapshot from
 * [TabStore] and saves on every tab-list change. Robolectric (the
 * store is a real DataStore over the test app's files dir); the JSON
 * parse itself is pure and tested directly too.
 */
@RunWith(RobolectricTestRunner::class)
class TabStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun tab(id: String, url: String, title: String? = null) =
        PersistedTab(id = id, url = url, title = title, profile = "NORMAL", groupId = null, suspended = true)

    @Test
    fun `save then load returns the tabs in switcher order`() = runBlocking {
        val store = TabStore(context)
        val tabs = listOf(
            tab("eng-1", "https://a.example", "A"),
            tab("eng-2", "https://b.example", "B"),
            tab("eng-3", "https://c.example"),
        )
        store.save(tabs)
        assertEquals(tabs, store.load())
    }

    @Test
    fun `save replaces the whole list`() = runBlocking {
        val store = TabStore(context)
        store.save(listOf(tab("eng-1", "https://a.example")))
        store.save(listOf(tab("eng-2", "https://b.example")))
        assertEquals(listOf(tab("eng-2", "https://b.example")), store.load())
    }

    @Test
    fun `fresh store loads an empty list`() = runBlocking {
        assertTrue(TabStore(context).load().isEmpty())
    }

    @Test
    fun `parse of corrupt json yields an empty list`() {
        assertTrue(TabStore.parse("not json at all").isEmpty())
        assertTrue(TabStore.parse("[{\"id\": ").isEmpty())
        assertTrue(TabStore.parse("").isEmpty())
        assertTrue(TabStore.parse("   ").isEmpty())
    }

    @Test
    fun `parse skips rows with a blank id and keeps the rest`() {
        val raw = """[{"id": "eng-1", "url": "https://a.example", "title": "A", "profile": "NORMAL", "suspended": false}, {"id": "  ", "url": "https://bad.example"}, {"id": "eng-2", "url": "https://b.example", "profile": "INCOGNITO", "suspended": true}]"""
        val parsed = TabStore.parse(raw)
        assertEquals(2, parsed.size)
        assertEquals("eng-1", parsed[0].id)
        assertEquals("A", parsed[0].title)
        assertEquals("eng-2", parsed[1].id)
        assertEquals("INCOGNITO", parsed[1].profile)
        assertTrue(parsed[1].suspended)
    }

    @Test
    fun `persisted tab round-trips through its engine state`() {
        val tab = tab("eng-1", "https://a.example", "A")
        val state = tab.toState()
        assertEquals("eng-1", state.id)
        assertEquals("https://a.example", state.url)
        assertEquals("A", state.title)
        assertEquals(PersistedTab.from(state), tab)
    }

    // Spec 022 (E-5): the recently-closed list persists across
    // process death (same JSON shape, second key) — only id/url/title
    // survive; the WebView Bundle does not.
    @Test
    fun `closed tabs save then load in most-recent-first order`() = runBlocking {
        val store = TabStore(context)
        val closed = listOf(
            tab("7", "https://b.example", "B"),
            tab("3", "https://a.example", "A"),
        )
        store.saveClosed(closed)
        assertEquals(closed, store.loadClosed())
    }

    @Test
    fun `closed save replaces the whole closed list`() = runBlocking {
        val store = TabStore(context)
        store.saveClosed(listOf(tab("7", "https://b.example")))
        store.saveClosed(listOf(tab("3", "https://a.example")))
        assertEquals(listOf(tab("3", "https://a.example")), store.loadClosed())
    }

    @Test
    fun `fresh store loads an empty closed list`() = runBlocking {
        assertTrue(TabStore(context).loadClosed().isEmpty())
    }

    @Test
    fun `live and closed lists are independent keys`() = runBlocking {
        val store = TabStore(context)
        store.save(listOf(tab("eng-1", "https://live.example")))
        store.saveClosed(listOf(tab("9", "https://closed.example")))
        assertEquals(listOf(tab("eng-1", "https://live.example")), store.load())
        assertEquals(listOf(tab("9", "https://closed.example")), store.loadClosed())
    }
}
