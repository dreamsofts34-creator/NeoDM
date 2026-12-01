package com.dreamsofts.neodm.neo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 021 B-02: bookmark folders round-trip through the store's
 * JSON, and old entries without a folderId still parse (no folder).
 */
@RunWith(RobolectricTestRunner::class)
class BookmarkStoreTest {

    @Test
    fun `parse keeps the folder id`() {
        val raw = """[{"url":"https://a.example/1","title":"Alpha","addedAt":1,"folderId":"f1"}]"""
        val parsed = BookmarkStore.parse(raw)
        assertEquals(1, parsed.size)
        assertEquals("f1", parsed[0].folderId)
    }

    @Test
    fun `parse of old json without folderId yields no folder`() {
        val raw = """[{"url":"https://a.example/1","title":"Alpha","addedAt":1}]"""
        val parsed = BookmarkStore.parse(raw)
        assertEquals(1, parsed.size)
        assertNull(parsed[0].folderId)
    }

    @Test
    fun `parseFolders round-trips and drops broken rows`() {
        val raw = """[{"id":"f1","name":"Work","createdAt":5},{"id":"","name":"Nope","createdAt":6}]"""
        val parsed = BookmarkStore.parseFolders(raw)
        assertEquals(1, parsed.size)
        assertEquals("Work", parsed[0].name)
        assertTrue(BookmarkStore.parseFolders("not json").isEmpty())
        assertTrue(BookmarkStore.parse("not json").isEmpty())
    }
}
