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
 * BookmarkStore + HistoryStore tests (spec 013, A5).
 *
 * Robolectric: the real DataStore over the test context, save/load
 * round-trip, and the tolerant parse (corrupt JSON loads as an empty
 * list — never a crash, never a fake entry).
 */
@RunWith(RobolectricTestRunner::class)
class BookmarkHistoryStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `bookmarks round-trip through the store`() = runBlocking {
        val store = BookmarkStore(context)
        val list = listOf(
            Bookmark("https://example.com", "Example", 1000L),
            Bookmark("https://neodm.dev", "NeoDM", 2000L),
        )
        store.save(list)
        assertEquals(list, store.load())
    }

    @Test
    fun `bookmarks parse tolerates corrupt json`() {
        assertEquals(emptyList<Bookmark>(), BookmarkStore.parse("not json at all"))
        assertEquals(emptyList<Bookmark>(), BookmarkStore.parse("[{\"url\": \"\"}]"))
        assertEquals(emptyList<Bookmark>(), BookmarkStore.parse(""))
    }

    @Test
    fun `bookmarks parse keeps valid rows and drops bad ones`() {
        val parsed = BookmarkStore.parse(
            "[{\"url\": \"https://a.dev\", \"title\": \"A\", \"addedAt\": 5}," +
                "{\"url\": \"\", \"title\": \"bad\"}," +
                "{\"url\": \"https://b.dev\", \"title\": \"B\", \"addedAt\": 6}]",
        )
        assertEquals(2, parsed.size)
        assertEquals("https://a.dev", parsed[0].url)
        assertEquals("https://b.dev", parsed[1].url)
    }

    @Test
    fun `history round-trip through the store`() = runBlocking {
        val store = HistoryStore(context)
        val list = listOf(
            HistoryEntry("https://example.com", "Example", 1000L),
            HistoryEntry("https://neodm.dev", "NeoDM", 2000L),
        )
        store.save(list)
        assertEquals(list, store.load())
    }

    @Test
    fun `history save caps at MAX_ENTRIES entries`() = runBlocking {
        val store = HistoryStore(context)
        // The cap is HistoryStore.MAX_ENTRIES (1000) — save past it
        // and assert the store keeps exactly the cap, oldest first.
        val list = (1..HistoryStore.MAX_ENTRIES + 50).map {
            HistoryEntry("https://x$it.dev", "X$it", it.toLong())
        }
        store.save(list)
        val loaded = store.load()
        assertEquals(HistoryStore.MAX_ENTRIES, loaded.size)
        assertEquals("https://x1.dev", loaded.first().url)
    }

    @Test
    fun `history parse tolerates corrupt json`() {
        assertEquals(emptyList<HistoryEntry>(), HistoryStore.parse("not json at all"))
        assertEquals(emptyList<HistoryEntry>(), HistoryStore.parse(""))
        assertTrue(HistoryStore.parse("[{\"url\": \"https://a.dev\"}]").size == 1)
    }
}
