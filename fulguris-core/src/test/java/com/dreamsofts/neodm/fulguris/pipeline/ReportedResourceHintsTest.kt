package com.dreamsofts.neodm.fulguris.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the reported resource-type hints (spec 025 §3.5;
 * gap fix 2026-12-03, B2): the §3.5 script's batches, stamped by
 * generation, consulted by the pipeline's step 11. Pure JVM — no
 * WebView, no network.
 */
class ReportedResourceHintsTest {

    private fun hints(generation: Long = 0L): ReportedResourceHints =
        ReportedResourceHints { generation }

    @Test
    fun `a current-generation script batch is recorded`() {
        val store = hints(0L)
        assertTrue(store.record(0L, listOf("https://cdn.example.com/app"), false))
        assertEquals(ResourceTypeHint.SCRIPT, store.hintFor("https://cdn.example.com/app"))
    }

    @Test
    fun `a css batch records a stylesheet hint`() {
        val store = hints(2L)
        assertTrue(store.record(2L, listOf("https://cdn.example.com/theme"), true))
        assertEquals(ResourceTypeHint.STYLESHEET, store.hintFor("https://cdn.example.com/theme"))
    }

    @Test
    fun `a stale batch is dropped`() {
        val store = hints(3L)
        assertFalse(store.record(2L, listOf("https://cdn.example.com/app"), false))
        assertNull(store.hintFor("https://cdn.example.com/app"))
    }

    @Test
    fun `a negative generation is dropped`() {
        val store = hints(0L)
        assertFalse(store.record(-1L, listOf("https://cdn.example.com/app"), false))
    }

    @Test
    fun `an empty batch is dropped`() {
        val store = hints(0L)
        assertFalse(store.record(0L, emptyList(), false))
    }

    @Test
    fun `hints from an older generation stop applying after a new document`() {
        var current = 0L
        val store = ReportedResourceHints { current }
        assertTrue(store.record(0L, listOf("https://cdn.example.com/app"), false))
        assertEquals(ResourceTypeHint.SCRIPT, store.hintFor("https://cdn.example.com/app"))
        current = 1L
        assertNull(store.hintFor("https://cdn.example.com/app"))
    }

    @Test
    fun `clear drops everything`() {
        val store = hints(0L)
        store.record(0L, listOf("https://cdn.example.com/app"), false)
        store.clear()
        assertNull(store.hintFor("https://cdn.example.com/app"))
    }

    @Test
    fun `unknown urls have no hint`() {
        assertNull(hints(0L).hintFor("https://cdn.example.com/unknown"))
    }

    @Test
    fun `fragments are stripped from keys`() {
        val store = hints(0L)
        store.record(0L, listOf("https://cdn.example.com/app#frag"), false)
        assertEquals(ResourceTypeHint.SCRIPT, store.hintFor("https://cdn.example.com/app"))
        assertEquals(ResourceTypeHint.SCRIPT, store.hintFor("https://cdn.example.com/app#other"))
    }

    // -- awaitHint (gap fix 2026-12-03, B5 — 1DM's
    // DocumentResourceHints.await: up to 200 ms, polling every
    // 20 ms, aborted when the document moves on) ----

    @Test
    fun `await returns immediately when the hint is already reported`() {
        val store = hints(0L)
        store.record(0L, listOf("https://cdn.example.com/app"), false)
        assertEquals(
            ResourceTypeHint.SCRIPT,
            store.awaitHint("https://cdn.example.com/app", 0L),
        )
    }

    @Test
    fun `await returns null after the timeout when nothing is reported`() {
        val store = hints(0L)
        val started = System.currentTimeMillis()
        assertNull(store.awaitHint("https://cdn.example.com/app", 0L, timeoutMs = 50L, pollMs = 10L))
        val elapsed = System.currentTimeMillis() - started
        assertTrue("await should wait ~50ms, waited $elapsed", elapsed >= 40L)
        assertTrue("await must not wait past the timeout", elapsed < 500L)
    }

    @Test
    fun `await wakes when the report arrives mid-wait`() {
        val store = hints(0L)
        val result = arrayOfNulls<ResourceTypeHint>(1)
        val thread = Thread {
            result[0] = store.awaitHint("https://cdn.example.com/app", 0L, timeoutMs = 2000L, pollMs = 10L)
        }
        thread.start()
        Thread.sleep(50)
        store.record(0L, listOf("https://cdn.example.com/app"), false)
        thread.join(2000)
        assertFalse("await thread should have finished", thread.isAlive)
        assertEquals(ResourceTypeHint.SCRIPT, result[0])
    }

    @Test
    fun `await returns null when the document moves on`() {
        val store = hints(0L)
        assertNull(
            store.awaitHint("https://cdn.example.com/app", 0L, isStale = { true }, timeoutMs = 2000L),
        )
    }

    @Test
    fun `await returns null for a negative generation`() {
        val store = hints(0L)
        assertNull(store.awaitHint("https://cdn.example.com/app", -1L, timeoutMs = 10L))
    }

    @Test
    fun `await returns null for a non-http url`() {
        val store = hints(0L)
        assertNull(store.awaitHint("neodm://home", 0L, timeoutMs = 10L))
        assertNull(store.awaitHint("ftp://example.com/app", 0L, timeoutMs = 10L))
    }

    @Test
    fun `await ignores hints recorded under an older generation`() {
        var current = 0L
        val store = ReportedResourceHints { current }
        store.record(0L, listOf("https://cdn.example.com/app"), false)
        current = 1L
        // The entry is for generation 0; awaiting generation 1
        // must not return it, even though the URL is in the map.
        assertNull(store.awaitHint("https://cdn.example.com/app", 1L, timeoutMs = 50L, pollMs = 10L))
    }

    @Test
    fun `await ignores reports that arrive for an older generation`() {
        var current = 1L
        val store = ReportedResourceHints { current }
        val result = arrayOfNulls<ResourceTypeHint>(1)
        val thread = Thread {
            result[0] = store.awaitHint("https://cdn.example.com/app", 1L, timeoutMs = 200L, pollMs = 10L)
        }
        thread.start()
        Thread.sleep(20)
        // A report for the OLD document is dropped by record and
        // must not satisfy the wait.
        assertFalse(store.record(0L, listOf("https://cdn.example.com/app"), false))
        thread.join(2000)
        assertNull(result[0])
    }
}
