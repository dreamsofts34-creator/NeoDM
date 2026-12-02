package com.dreamsofts.neodm.fulguris.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 Batch B (§2 steps 16–17): the per-tab referer + GET
 * header cache.
 */
@RunWith(RobolectricTestRunner::class)
class RequestContextStoreTest {

    @Test
    fun `referer round-trips per url`() {
        val store = InMemoryRequestContextStore()
        assertNull(store.refererFor("https://example.com/video.mp4"))
        store.recordReferer(
            "https://example.com/video.mp4",
            "https://example.com/watch",
            "GET",
        )
        assertEquals(
            RefererEntry("https://example.com/watch", "GET"),
            store.refererFor("https://example.com/video.mp4"),
        )
    }

    @Test
    fun `a later referer overwrites the earlier one`() {
        val store = InMemoryRequestContextStore()
        store.recordReferer("https://x.com/f", "https://x.com/a", "GET")
        store.recordReferer("https://x.com/f", "https://x.com/b", "POST")
        assertEquals(RefererEntry("https://x.com/b", "POST"), store.refererFor("https://x.com/f"))
    }

    @Test
    fun `get headers cache and return a copy`() {
        val store = InMemoryRequestContextStore()
        val headers = mapOf("Accept" to "video/mp4", "Cookie" to "session=abc")
        store.cacheHeaders("https://example.com/video.mp4", headers)
        assertEquals(headers, store.headersFor("https://example.com/video.mp4"))
    }

    @Test
    fun `empty headers remove the entry`() {
        val store = InMemoryRequestContextStore()
        store.cacheHeaders("https://x.com/f", mapOf("Accept" to "*/*"))
        store.cacheHeaders("https://x.com/f", emptyMap())
        assertNull(store.headersFor("https://x.com/f"))
    }

    @Test
    fun `clear drops everything`() {
        val store = InMemoryRequestContextStore()
        store.recordReferer("https://x.com/f", "https://x.com/", "GET")
        store.cacheHeaders("https://x.com/f", mapOf("Accept" to "*/*"))
        store.clear()
        assertNull(store.refererFor("https://x.com/f"))
        assertNull(store.headersFor("https://x.com/f"))
    }

    @Test
    fun `entries evict oldest first past the cap`() {
        val store = InMemoryRequestContextStore(maxEntries = 3)
        store.cacheHeaders("https://x.com/1", mapOf("A" to "1"))
        store.cacheHeaders("https://x.com/2", mapOf("A" to "2"))
        store.cacheHeaders("https://x.com/3", mapOf("A" to "3"))
        store.cacheHeaders("https://x.com/4", mapOf("A" to "4"))
        assertNull(store.headersFor("https://x.com/1"))
        assertEquals(mapOf("A" to "2"), store.headersFor("https://x.com/2"))
        assertEquals(mapOf("A" to "4"), store.headersFor("https://x.com/4"))
    }
}
