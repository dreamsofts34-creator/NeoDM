package com.dreamsofts.neodm.fulguris.documentstart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the media/downloadable URL classifier (spec 025
 * Batch D, §6 — 1DM's `m7041` / `m9179` / `m7092`, folded into one
 * classifier in our words): playlists, fragments, filename
 * derivation, content-length parsing, the small-JSON scan, and URL
 * resolution.
 *
 * Robolectric: `isSmallJson` parses through `org.json` (an
 * Android-framework class, stubbed in plain JVM tests), so these
 * tests run under Robolectric (sdk=35 pin, see
 * robolectric.properties).
 */
@RunWith(RobolectricTestRunner::class)
class MediaUrlClassifierTest {

    @Test
    fun `extensionOf strips the query and lowercases`() {
        assertEquals("mp4", MediaUrlClassifier.extensionOf("https://cdn.example.com/V.MP4?x=1"))
        assertEquals("m3u8", MediaUrlClassifier.extensionOf("https://cdn.example.com/stream.m3u8#frag"))
        assertEquals("", MediaUrlClassifier.extensionOf("https://example.com/path/noext"))
        assertEquals("", MediaUrlClassifier.extensionOf("https://example.com/"))
    }

    @Test
    fun `playlist detection covers extensions and MIME types`() {
        assertTrue(MediaUrlClassifier.isPlaylistUrl("https://cdn.example.com/s.m3u8"))
        assertTrue(MediaUrlClassifier.isPlaylistUrl("https://cdn.example.com/s.mpd?token=1"))
        assertFalse(MediaUrlClassifier.isPlaylistUrl("https://cdn.example.com/v.mp4"))
        assertTrue(MediaUrlClassifier.isPlaylistMime("application/x-mpegurl"))
        assertTrue(MediaUrlClassifier.isPlaylistMime("application/vnd.apple.mpegurl"))
        assertTrue(MediaUrlClassifier.isPlaylistMime("application/dash+xml"))
        assertTrue(MediaUrlClassifier.isPlaylistMime("application/vnd.apple.mpegurl; charset=utf-8"))
        assertFalse(MediaUrlClassifier.isPlaylistMime("video/mp4"))
    }

    @Test
    fun `fragments are ts and m4s only`() {
        assertTrue(MediaUrlClassifier.isFragment("seg0.ts"))
        assertTrue(MediaUrlClassifier.isFragment("seg0.m4s"))
        assertFalse(MediaUrlClassifier.isFragment("clip.mp4"))
        assertFalse(MediaUrlClassifier.isFragment("audio.mp3"))
    }

    @Test
    fun `isDownloadableOrMediaUrl covers media archives documents and installers`() {
        assertTrue(MediaUrlClassifier.isDownloadableOrMediaUrl("https://cdn.example.com/v.mp4"))
        assertTrue(MediaUrlClassifier.isDownloadableOrMediaUrl("https://cdn.example.com/a.mp3"))
        assertTrue(MediaUrlClassifier.isDownloadableOrMediaUrl("https://cdn.example.com/f.zip"))
        assertTrue(MediaUrlClassifier.isDownloadableOrMediaUrl("https://cdn.example.com/d.pdf"))
        assertTrue(MediaUrlClassifier.isDownloadableOrMediaUrl("https://cdn.example.com/app.apk"))
        assertTrue(MediaUrlClassifier.isDownloadableOrMediaUrl("https://cdn.example.com/s.m3u8"))
        assertFalse(MediaUrlClassifier.isDownloadableOrMediaUrl("https://example.com/page"))
        assertFalse(MediaUrlClassifier.isDownloadableOrMediaUrl("https://example.com/image.png"))
    }

    @Test
    fun `isKnownMediaType covers video audio MIME types and media extensions`() {
        assertTrue(MediaUrlClassifier.isKnownMediaType("v.mp4", "video/mp4"))
        assertTrue(MediaUrlClassifier.isKnownMediaType("a.mp3", "audio/mpeg"))
        assertTrue(MediaUrlClassifier.isKnownMediaType("v.mp4", "application/octet-stream"))
        assertFalse(MediaUrlClassifier.isKnownMediaType("d.pdf", "application/pdf"))
    }

    @Test
    fun `deriveFilename prefers Content-Disposition then the URL then the MIME`() {
        assertEquals(
            "movie.mp4",
            MediaUrlClassifier.deriveFilename("https://cdn.example.com/dl?id=1", "attachment; filename=\"movie.mp4\"", "video/mp4"),
        )
        assertEquals(
            "clip.mp4",
            MediaUrlClassifier.deriveFilename("https://cdn.example.com/clip.mp4?token=abc", null, "video/mp4"),
        )
        // The MIME fallback only fires when the URL has no last
        // path segment (a URL with one returns the segment).
        assertEquals(
            "stream",
            MediaUrlClassifier.deriveFilename("https://cdn.example.com/stream", null, "application/x-mpegurl"),
        )
        assertEquals(
            "download.m3u8",
            MediaUrlClassifier.deriveFilename("https://cdn.example.com/", null, "application/x-mpegurl"),
        )
        assertEquals(
            "download",
            MediaUrlClassifier.deriveFilename("https://cdn.example.com/", null, null),
        )
    }

    @Test
    fun `parseContentLength prefers the header and falls back to Content-Range`() {
        assertEquals(12345L, MediaUrlClassifier.parseContentLength("12345", null))
        assertEquals(2048L, MediaUrlClassifier.parseContentLength(null, "bytes 0-1023/2048"))
        assertEquals(2048L, MediaUrlClassifier.parseContentLength("bad", "bytes 0-1023/2048"))
        assertNull(MediaUrlClassifier.parseContentLength(null, null))
        assertNull(MediaUrlClassifier.parseContentLength("bad", "bad"))
    }

    @Test
    fun `isSmallJson requires a JSON body under the cap`() {
        assertTrue(MediaUrlClassifier.isSmallJson("""{"a":1}"""))
        assertTrue(MediaUrlClassifier.isSmallJson("""[1,2,3]"""))
        assertFalse(MediaUrlClassifier.isSmallJson(null))
        assertFalse(MediaUrlClassifier.isSmallJson(""))
        assertFalse(MediaUrlClassifier.isSmallJson("not json"))
        assertFalse(MediaUrlClassifier.isSmallJson("<html><body>hi</body></html>"))
        assertFalse(MediaUrlClassifier.isSmallJson("x".repeat(2_097_153)))
    }

    @Test
    fun `scanJsonForUrls finds http URLs and drops trailing punctuation`() {
        val urls = MediaUrlClassifier.scanJsonForUrls(
            """{"video":"https://cdn.example.com/clip.mp4","note":"see https://example.com/page."}""",
        )
        assertEquals(
            listOf("https://cdn.example.com/clip.mp4", "https://example.com/page"),
            urls,
        )
        assertTrue(MediaUrlClassifier.scanJsonForUrls("""{"a":1}""").isEmpty())
    }

    @Test
    fun `resolveUrl resolves relatives against the base and passes absolutes through`() {
        assertEquals(
            "https://cdn.example.com/v.mp4",
            MediaUrlClassifier.resolveUrl("/v.mp4", "https://cdn.example.com/page/"),
        )
        assertEquals(
            "https://other.example.com/v.mp4",
            MediaUrlClassifier.resolveUrl("https://other.example.com/v.mp4", "https://cdn.example.com/page/"),
        )
    }

    @Test
    fun `isTranslateApiHost matches only the translate API host`() {
        assertTrue(MediaUrlClassifier.isTranslateApiHost("https://translate.googleapis.com/translate_a/single"))
        assertFalse(MediaUrlClassifier.isTranslateApiHost("https://example.com/"))
        assertFalse(MediaUrlClassifier.isTranslateApiHost("https://translate.example.com/"))
    }
}
