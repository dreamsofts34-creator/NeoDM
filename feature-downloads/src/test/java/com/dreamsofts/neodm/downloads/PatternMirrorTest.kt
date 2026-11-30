package com.dreamsofts.neodm.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3.14 pattern + mirror tests (spec 009 T098).
 *
 * T098 — `file[01-20].jpg` expands to exactly 20 URLs (zero-padded);
 * a 150-URL pattern is rejected with its count (never silently
 * truncated, never queued as a flood). The 404-primary-completes-
 * from-mirror leg lives in PowerFeaturesTest (core-engine) — it needs
 * the engine harness kit, which feature-downloads cannot import.
 * Written now; executed in the combined Phase 3+4 gate
 * (compile-check only in this chunk).
 */
class PatternMirrorTest {

    @Test
    fun `padded range expands to exactly 20 urls`() {
        val result = PatternExpander.expand("https://example.com/file[01-20].jpg")
        assertTrue(result is PatternExpander.Result.Expanded)
        val urls = (result as PatternExpander.Result.Expanded).urls
        assertEquals(20, urls.size)
        assertEquals("https://example.com/file01.jpg", urls.first())
        assertEquals("https://example.com/file20.jpg", urls.last())
        assertEquals("https://example.com/file09.jpg", urls[8])
    }

    @Test
    fun `unpadded range stays unpadded`() {
        val result = PatternExpander.expand("https://example.com/file[1-3].jpg")
        val urls = (result as PatternExpander.Result.Expanded).urls
        assertEquals(
            listOf(
                "https://example.com/file1.jpg",
                "https://example.com/file2.jpg",
                "https://example.com/file3.jpg",
            ),
            urls,
        )
    }

    @Test
    fun `150-url pattern rejected with its count`() {
        val result = PatternExpander.expand("https://example.com/file[001-150].jpg")
        assertTrue(result is PatternExpander.Result.Rejected)
        assertEquals(150, (result as PatternExpander.Result.Rejected).count)
    }

    @Test
    fun `exactly 100 urls is allowed, 101 is rejected`() {
        val atCap = PatternExpander.expand("https://example.com/f[01-100].jpg")
        assertTrue(atCap is PatternExpander.Result.Expanded)
        assertEquals(100, (atCap as PatternExpander.Result.Expanded).urls.size)
        val overCap = PatternExpander.expand("https://example.com/f[01-101].jpg")
        assertTrue(overCap is PatternExpander.Result.Rejected)
        assertEquals(101, (overCap as PatternExpander.Result.Rejected).count)
    }

    @Test
    fun `no range is one url, reversed range is rejected`() {
        val single = PatternExpander.expand("https://example.com/file.jpg")
        assertEquals(
            listOf("https://example.com/file.jpg"),
            (single as PatternExpander.Result.Expanded).urls,
        )
        val reversed = PatternExpander.expand("https://example.com/file[20-01].jpg")
        assertTrue(reversed is PatternExpander.Result.Rejected)
        assertEquals(0, (reversed as PatternExpander.Result.Rejected).count)
    }
}
