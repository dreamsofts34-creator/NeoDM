package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sniffer-classification unit tests (Phase 4.3, T037; FR-416–FR-421,
 * contracts §3). Pure JVM — no WebView, no network, no body reads.
 */
class MediaSnifferTest {

    private val sniffer = MediaSniffer()

    @Test
    fun mp4ClassifiesAsVideo() {
        assertEquals(MediaKind.VIDEO, sniffer.classify("https://cdn.example.com/clip.mp4", "GET"))
    }

    @Test
    fun mp3ClassifiesAsAudio() {
        assertEquals(MediaKind.AUDIO, sniffer.classify("https://cdn.example.com/song.mp3", "GET"))
    }

    @Test
    fun m3u8ClassifiesAsPlaylist() {
        assertEquals(MediaKind.PLAYLIST, sniffer.classify("https://cdn.example.com/stream.m3u8", "GET"))
    }

    @Test
    fun mpdClassifiesAsPlaylist() {
        assertEquals(MediaKind.PLAYLIST, sniffer.classify("https://cdn.example.com/stream.mpd", "GET"))
    }

    @Test
    fun queryStringAndFragmentAreStrippedBeforeSuffixMatch() {
        assertEquals(
            MediaKind.VIDEO,
            sniffer.classify("https://cdn.example.com/clip.mp4?token=abc123&t=5#frag", "GET"),
        )
    }

    @Test
    fun extensionMatchIsCaseInsensitive() {
        assertEquals(MediaKind.VIDEO, sniffer.classify("https://cdn.example.com/CLIP.MP4", "GET"))
    }

    @Test
    fun postRequestsAreExcludedByConstruction() {
        assertNull(sniffer.classify("https://cdn.example.com/clip.mp4", "POST"))
    }

    @Test
    fun blobUrlsAreExcludedByConstruction() {
        assertNull(sniffer.classify("blob:https://example.com/9f3a2c", "GET"))
    }

    @Test
    fun dataUrlsAreExcludedByConstruction() {
        assertNull(sniffer.classify("data:video/mp4;base64,AAAA", "GET"))
    }

    @Test
    fun nonMediaUrlsClassifyAsNothing() {
        assertNull(sniffer.classify("https://example.com/page.html", "GET"))
        assertNull(sniffer.classify("https://example.com/image.png", "GET"))
        assertNull(sniffer.classify("https://example.com/app.js", "GET"))
    }

    @Test
    fun mimeTypeComesFromTheExtensionTable() {
        assertEquals("video/mp4", sniffer.mimeTypeFor("https://cdn.example.com/clip.mp4"))
        assertEquals("application/vnd.apple.mpegurl", sniffer.mimeTypeFor("https://cdn.example.com/s.m3u8"))
        assertNull(sniffer.mimeTypeFor("https://example.com/page.html"))
    }

    @Test
    fun observationsArePerTabAndClearedWithTheTab() {
        sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        sniffer.observe("tab-b", "https://cdn.example.com/b.mp3", "GET")
        assertEquals(1, sniffer.observationsFor("tab-a").size)
        assertEquals(1, sniffer.observationsFor("tab-b").size)

        sniffer.clearTab("tab-a")
        assertTrue(sniffer.observationsFor("tab-a").isEmpty())
        // Clearing one tab never touches another tab (FR-420).
        assertEquals(1, sniffer.observationsFor("tab-b").size)
        assertEquals("https://cdn.example.com/b.mp3", sniffer.observationsFor("tab-b")[0].url)
    }

    @Test
    fun sameUrlObservedTwiceIsStoredOnce() {
        sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        assertEquals(1, sniffer.observationsFor("tab-a").size)
    }

    @Test
    fun nonMediaObservationIsNotStored() {
        assertNull(sniffer.observe("tab-a", "https://example.com/page.html", "GET"))
        assertTrue(sniffer.observationsFor("tab-a").isEmpty())
    }

    @Test
    fun observationCarriesSourceAndKind() {
        val observed = sniffer.observe("tab-a", "https://cdn.example.com/s.m3u8", "GET")
        assertEquals(MediaKind.PLAYLIST, observed?.kind)
        assertEquals(MediaSource.PLAYLIST, observed?.source)
        val direct = sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        assertEquals(MediaSource.DIRECT, direct?.source)
    }
}
