package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Media-prober tests (spec 025 Batch F, §5/§6 — the `Connect` /
 * `Extract` tasks). Pure JVM — the probe client, page fetcher,
 * and byte fetcher are fakes; no network is touched.
 */
class MediaProberTest {

    private fun fakeProbe(
        mime: String?,
        totalBytes: Long?,
        fileName: String,
        finalUrl: String? = null,
        isTrap: Boolean = false,
        failureReason: String? = null,
    ): ProbeClient = object : ProbeClient {
        override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult =
            ProbeResult(
                finalUrl = finalUrl ?: url,
                redirectTrail = emptyList(),
                totalBytes = totalBytes,
                rangeSupported = totalBytes != null,
                etag = null,
                etagWeak = null,
                lastModified = null,
                fileName = fileName,
                mimeType = mime,
                isTrap = isTrap,
                failureReason = failureReason,
            )
    }

    private val failingProbe: ProbeClient = fakeProbe(null, null, "", failureReason = "TLS_ERROR")

    @Test
    fun probeReturnsLinkWithMimeAndSize() = runBlocking {
        val prober = MediaProber(fakeProbe("video/mp4", 99_999L, "clip.mp4"))
        val link = prober.probe("https://cdn.example.com/clip.mp4")
        assertEquals("video/mp4", link?.mimeType)
        assertEquals(99_999L, link?.sizeBytes)
        assertEquals("clip.mp4", link?.filename)
        assertEquals("https://cdn.example.com/clip.mp4", link?.finalUrl)
    }

    @Test
    fun probeFollowsFinalUrl() = runBlocking {
        val prober = MediaProber(
            fakeProbe("video/mp4", 100L, "final.mp4", finalUrl = "https://cdn.example.com/final.mp4"),
        )
        val link = prober.probe("https://example.com/short")
        assertEquals("https://cdn.example.com/final.mp4", link?.finalUrl)
    }

    @Test
    fun probeTrapReturnsNull() = runBlocking {
        val prober = MediaProber(fakeProbe("text/html", null, "page.html", isTrap = true))
        assertNull(prober.probe("https://example.com/page.html"))
    }

    @Test
    fun probeFailureReturnsNull() = runBlocking {
        val prober = MediaProber(failingProbe)
        assertNull(prober.probe("https://example.com/clip.mp4"))
    }

    @Test
    fun probeFragmentFilenameReturnsNull() = runBlocking {
        // A .ts segment is a playlist fragment — muxed later, never listed.
        val prober = MediaProber(fakeProbe("video/mp2t", 10L, "seg1.ts"))
        assertNull(prober.probe("https://cdn.example.com/seg1.ts"))
    }

    @Test
    fun probeNonDownloadableReturnsNull() = runBlocking {
        val prober = MediaProber(fakeProbe("text/html", null, "page.html"))
        assertNull(prober.probe("https://example.com/page.html"))
    }

    @Test
    fun extractLinksFindsHrefAndBareUrls() {
        val body = """<a href="/video.mp4">v</a><video src="https://cdn.example.com/movie.webm"></video> see https://example.com/file.zip"""
        val links = MediaProber.extractLinksFromBody(body, "https://example.com/page")
        assertTrue(links.contains("https://example.com/video.mp4"))
        assertTrue(links.contains("https://cdn.example.com/movie.webm"))
        assertTrue(links.contains("https://example.com/file.zip"))
    }

    @Test
    fun extractLinksDropsFragments() {
        val body = """<a href="https://cdn.example.com/seg1.ts">s</a><a href="https://cdn.example.com/clip.mp4">v</a>"""
        val links = MediaProber.extractLinksFromBody(body, "https://example.com/page")
        assertTrue(links.contains("https://cdn.example.com/clip.mp4"))
        assertTrue(!links.contains("https://cdn.example.com/seg1.ts"))
    }

    @Test
    fun fetchPageLinksLevelZeroFetchesOnlyThePage() = runBlocking {
        val pages = mapOf(
            "https://example.com/page" to """<a href="https://example.com/a.mp4">a</a><a href="https://other.com/b.mp4">b</a>""",
            "https://example.com/a.mp4" to """<a href="https://example.com/c.mp4">c</a>""",
        )
        val prober = MediaProber(failingProbe, pageFetcher = { pages[it] })
        val links = prober.fetchPageLinks("https://example.com/page", 0)
        assertEquals(listOf("https://example.com/a.mp4", "https://other.com/b.mp4"), links)
    }

    @Test
    fun fetchPageLinksRecursesSameDomainOnly() = runBlocking {
        val pages = mapOf(
            "https://example.com/page" to """<a href="https://example.com/a.mp4">a</a><a href="https://other.com/b.mp4">b</a>""",
            "https://example.com/a.mp4" to """<a href="https://example.com/c.mp4">c</a>""",
            "https://other.com/b.mp4" to """<a href="https://other.com/d.mp4">d</a>""",
        )
        val prober = MediaProber(failingProbe, pageFetcher = { pages[it] })
        val links = prober.fetchPageLinks("https://example.com/page", 1)
        // The same-domain child page is crawled; the cross-domain one is not.
        assertTrue(links.contains("https://example.com/a.mp4"))
        assertTrue(links.contains("https://other.com/b.mp4"))
        assertTrue(links.contains("https://example.com/c.mp4"))
        assertTrue(!links.contains("https://other.com/d.mp4"))
    }

    @Test
    fun fetchPageLinksClampsLevel() = runBlocking {
        val pages = mapOf(
            "https://example.com/page" to """<a href="https://example.com/a.mp4">a</a>""",
            "https://example.com/a.mp4" to """<a href="https://example.com/b.mp4">b</a>""",
        )
        val prober = MediaProber(failingProbe, pageFetcher = { pages[it] })
        // Level 99 is clamped to the max (3) — it still returns the
        // same-domain links without hanging.
        val links = prober.fetchPageLinks("https://example.com/page", 99)
        assertTrue(links.contains("https://example.com/a.mp4"))
        assertTrue(links.contains("https://example.com/b.mp4"))
    }

    @Test
    fun fetchBytesReturnsCappedBytes() = runBlocking {
        val prober = MediaProber(
            failingProbe,
            byteFetcher = { _, max -> ByteArray(max) { 0x41 } },
        )
        val bytes = prober.fetchBytes("https://example.com/file", 512)
        assertEquals(512, bytes?.size)
        assertEquals(0x41.toByte(), bytes?.get(0))
    }

    @Test
    fun fetchBytesFailureReturnsNull() = runBlocking {
        val prober = MediaProber(failingProbe, byteFetcher = { _, _ -> null })
        assertNull(prober.fetchBytes("https://example.com/file", 512))
    }
}
