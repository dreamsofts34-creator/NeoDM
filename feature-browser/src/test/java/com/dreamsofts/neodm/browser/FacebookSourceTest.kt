package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Facebook-source tests (spec 025 Batch F, UX-26 / OQ-4): the
 * separate source module over already-captured links — no
 * Facebook API, no login, no scraping. Pure JVM.
 */
class FacebookSourceTest {

    private val fbHost = FacebookSource.FACEBOOK_HOST
    private val fbcdnHost = FacebookSource.FBCDN_HOST

    private fun link(url: String, kind: MediaKind = MediaKind.VIDEO, pageUrl: String = "") =
        CapturedLink(
            url = url,
            pageUrl = pageUrl,
            kind = kind,
            mimeType = "video/mp4",
            sizeBytes = null,
            filename = "video.mp4",
            origin = CaptureOrigin.INTERCEPT,
        )

    @Test
    fun isFacebookPageMatchesHostAndSubdomains() {
        assertTrue(FacebookSource.isFacebookPage("https://www.$fbHost/watch/123"))
        assertTrue(FacebookSource.isFacebookPage("https://m.$fbHost/watch/123"))
        assertFalse(FacebookSource.isFacebookPage("https://example.com/watch/123"))
        assertFalse(FacebookSource.isFacebookPage("https://not$fbHost.evil.com/"))
    }

    @Test
    fun isFbcdnUrlMatchesHost() {
        assertTrue(FacebookSource.isFbcdnUrl("https://video.xx.$fbcdnHost/v/t42.mp4"))
        assertFalse(FacebookSource.isFbcdnUrl("https://cdn.example.com/v.mp4"))
    }

    @Test
    fun extractVideosFindsFbcdnAndPageVideos() {
        val pageUrl = "https://www.$fbHost/watch/123"
        val links = listOf(
            link("https://video.xx.$fbcdnHost/v/t42.mp4", pageUrl = pageUrl),
            link("https://cdn.example.com/clip.mp4", pageUrl = pageUrl),
            link("https://cdn.example.com/song.mp3", kind = MediaKind.AUDIO, pageUrl = pageUrl),
            link("https://cdn.example.com/other.mp4", pageUrl = "https://example.com/other"),
        )
        val videos = FacebookSource.extractVideos(links, pageUrl, "My Post")
        assertEquals(2, videos.size)
        assertTrue(videos.any { it.url.contains(fbcdnHost) })
        assertTrue(videos.any { it.url == "https://cdn.example.com/clip.mp4" })
    }

    @Test
    fun extractVideosUsesPostTitleAsFilename() {
        val pageUrl = "https://www.$fbHost/watch/123"
        val links = listOf(
            link("https://video.xx.$fbcdnHost/v/t42.mp4", pageUrl = pageUrl),
            link("https://video.xx.$fbcdnHost/v/t43.mp4", pageUrl = pageUrl),
        )
        // A batch takes "<title> - <index>".
        val videos = FacebookSource.extractVideos(links, pageUrl, "My Post")
        assertEquals("My Post - 1.mp4", videos[0].filename)
        assertEquals("My Post - 2.mp4", videos[1].filename)
        // A single video takes the bare title.
        val single = FacebookSource.extractVideos(links.take(1), pageUrl, "My Post")
        assertEquals("My Post.mp4", single[0].filename)
    }

    @Test
    fun extractVideosPopulatesResolutionAndLanguageFromFilename() {
        val pageUrl = "https://www.$fbHost/watch/123"
        val links = listOf(
            CapturedLink(
                url = "https://video.xx.$fbcdnHost/v/t42.mp4",
                pageUrl = pageUrl,
                kind = MediaKind.VIDEO,
                mimeType = "video/mp4",
                sizeBytes = null,
                filename = "movie.2160p.en.mp4",
                origin = CaptureOrigin.INTERCEPT,
            ),
        )
        val videos = FacebookSource.extractVideos(links, pageUrl, null)
        assertEquals(1, videos.size)
        assertEquals("2160p", videos[0].resolution)
        assertEquals("en", videos[0].language)
    }

    @Test
    fun extractVideosSkipsAlreadyDownloaded() {
        val pageUrl = "https://www.$fbHost/watch/123"
        val links = listOf(
            link("https://video.xx.$fbcdnHost/v/t42.mp4", pageUrl = pageUrl),
            link("https://video.xx.$fbcdnHost/v/t43.mp4", pageUrl = pageUrl),
        )
        val videos = FacebookSource.extractVideos(
            links,
            pageUrl,
            "My Post",
            isAlreadyDownloaded = { it.contains("t42") },
        )
        assertEquals(1, videos.size)
        assertTrue(videos[0].url.contains("t43"))
    }

    @Test
    fun extractVideosWithNoMatchingLinkReturnsEmpty() {
        // Neither an fbcdn URL nor a video whose page is this page:
        // the link belongs to a different page.
        val links = listOf(link("https://cdn.example.com/clip.mp4", pageUrl = "https://example.com/other"))
        assertTrue(FacebookSource.extractVideos(links, "https://example.com/page", null).isEmpty())
        // The source itself is page-agnostic — the HOST gates it by
        // isFacebookPage (a non-Facebook page never reaches it).
        assertFalse(FacebookSource.isFacebookPage("https://example.com/page"))
    }
}
