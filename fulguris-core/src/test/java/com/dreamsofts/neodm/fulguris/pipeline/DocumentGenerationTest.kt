package com.dreamsofts.neodm.fulguris.pipeline

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Delta tests for the document generation (spec 025 §2 step 10 /
 * §3.5; gap fix 2026-12-03, B2): the per-tab generation the hints
 * script reads. Pure JVM — no WebView, no network.
 */
class DocumentGenerationTest {

    @Test
    fun `starts at minus one before any document`() {
        assertEquals(-1L, DocumentGeneration().current)
    }

    @Test
    fun `the first document is generation zero, then it increments`() {
        val generation = DocumentGeneration()
        assertEquals(0L, generation.noteNewDocument())
        assertEquals(0L, generation.current)
        assertEquals(1L, generation.noteNewDocument())
        assertEquals(1L, generation.current)
        assertEquals(2L, generation.noteNewDocument())
    }

    @Test
    fun `each tab has its own generation`() {
        val a = DocumentGeneration()
        val b = DocumentGeneration()
        a.noteNewDocument()
        a.noteNewDocument()
        assertEquals(1L, a.current)
        assertEquals(-1L, b.current)
    }
}
