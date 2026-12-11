package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.vsengine.VsFormat
import com.dreamsofts.neodm.vsengine.VsResolvedDownload
import com.dreamsofts.neodm.vsengine.VsSegment
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsTransferKind
import com.dreamsofts.neodm.vsengine.VsVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lane F (VS Engine wiring): the pure resolve → download mapping.
 * No engine, no I/O — the segment list, the playlist editor target,
 * and the DRM filter are all decided here.
 */
class VsDownloadMappingTest {

    private fun hlsStream(
        url: String = "https://cdn.example.com/video/index.m3u8",
        quality: String = "1080p",
        bitrate: Long = 5_000_000L,
        durationSec: Long = 3_600L,
        drm: Boolean = false,
    ) = VsStream(
        url = url,
        title = "Ertugrul S01E01",
        qualityLabel = quality,
        resolution = "1920x1080",
        format = VsFormat.HLS,
        fileSizeBytes = -1L,
        durationSec = durationSec,
        mimeType = "application/x-mpegurl",
        referer = "https://play.example.com/watch",
        userAgent = "NeoDM/1.0 (Linux; Android)",
        cookie = "session=abc",
        extraHeaders = mapOf("Accept" to "*/*"),
        isDrmProtected = drm,
        bitrateBps = bitrate,
        sourcePageUrl = "https://play.example.com/watch",
    )

    private fun segment(url: String, durationMs: Long? = 6_000L) = VsSegment(
        url = url,
        byteRange = null,
        keyUri = null,
        keyIvHex = null,
        initSegmentRef = "https://cdn.example.com/video/init.mp4",
        initSegmentByteRange = null,
        durationMs = durationMs,
    )

    private fun playlistResolved() = VsResolvedDownload(
        stream = hlsStream(),
        fileName = "Ertugrul S01E01.mp4",
        transferKind = VsTransferKind.PLAYLIST,
        segments = listOf(
            segment("https://cdn.example.com/video/seg1.m4s"),
            segment("https://cdn.example.com/video/seg2.m4s"),
        ),
        audioSegments = listOf(
            segment("https://cdn.example.com/audio/seg1.m4a"),
        ),
        estimatedTotalBytes = 1_200_000_000L,
        durationSec = 3_600L,
    )

    @Test
    fun `playlist segments concatenate video first then audio 1 to 1`() {
        val segments = VsDownloadMapping.toPlaylistSegments(playlistResolved())
        assertEquals(3, segments.size)
        assertEquals("https://cdn.example.com/video/seg1.m4s", segments[0].url)
        assertEquals("https://cdn.example.com/video/seg2.m4s", segments[1].url)
        assertEquals("https://cdn.example.com/audio/seg1.m4a", segments[2].url)
        // Every field crosses 1:1 (the VsSegment mirror).
        assertEquals("https://cdn.example.com/video/init.mp4", segments[0].initSegmentRef)
        assertEquals(6_000L, segments[0].durationMs)
        assertNull(segments[0].keyUri)
        assertNull(segments[0].keyIvHex)
    }

    @Test
    fun `playlist editor target carries the manifest the session and the estimate`() {
        val target = VsDownloadMapping.toPlaylistEditorTarget(playlistResolved())
        assertEquals("https://cdn.example.com/video/index.m3u8", target.url)
        assertEquals("Ertugrul S01E01.mp4", target.fileName)
        // The estimated total is preflight-only — never shown as a
        // file size, so sizeBytes stays null.
        assertNull(target.sizeBytes)
        assertEquals(1_200_000_000L, target.estimatedTotalBytes)
        assertEquals(3, target.playlistSegments?.size)
        // The session travels with the target.
        assertEquals("https://play.example.com/watch", target.referer)
        assertEquals("NeoDM/1.0 (Linux; Android)", target.userAgent)
        assertEquals("session=abc", target.cookies)
        assertEquals(mapOf("Accept" to "*/*"), target.additionalHeaders)
        // The merged output is a video file, so the folder suggestion
        // is the video folder even though the manifest mime is not.
        assertEquals("video/mp4", target.mimeType)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `playlist editor target rejects a DIRECT resolve`() {
        val direct = playlistResolved().copy(transferKind = VsTransferKind.DIRECT)
        VsDownloadMapping.toPlaylistEditorTarget(direct)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `playlist editor target rejects an empty segment list`() {
        val empty = playlistResolved().copy(segments = emptyList(), audioSegments = emptyList())
        VsDownloadMapping.toPlaylistEditorTarget(empty)
    }

    @Test
    fun `DRM variants are hidden and an all-DRM video disappears`() {        val clean = VsVideo(
            groupKey = "g1",
            title = "Clean video",
            format = VsFormat.HLS,
            variants = listOf(hlsStream(url = "https://cdn.example.com/clean.m3u8")),
        )
        val mixed = VsVideo(
            groupKey = "g2",
            title = "Mixed video",
            format = VsFormat.HLS,
            variants = listOf(
                hlsStream(url = "https://cdn.example.com/mixed-1080.m3u8", quality = "1080p"),
                hlsStream(url = "https://cdn.example.com/mixed-720.m3u8", quality = "720p", drm = true),
            ),
        )
        val allDrm = VsVideo(
            groupKey = "g3",
            title = "Protected video",
            format = VsFormat.HLS,
            variants = listOf(hlsStream(url = "https://cdn.example.com/drm.m3u8", drm = true)),
        )
        val visible = VsDownloadMapping.visibleVideos(listOf(clean, mixed, allDrm))
        assertEquals(2, visible.size)
        assertEquals("Clean video", visible[0].title)
        assertEquals("Mixed video", visible[1].title)
        assertEquals(1, visible[1].variants.size)
        assertEquals("1080p", visible[1].variants[0].qualityLabel)
        assertTrue(visible.none { it.title == "Protected video" })
    }

    // -- Compat batch: blob editor requests -----------------------------------

    private fun blobStream(
        url: String = "blob:https://player.example.org/9d2f1a",
        mimeType: String = "video/mp4",
        sizeBytes: Long = 50_000_000L,
    ) = VsStream(
        url = url,
        title = "Clip",
        qualityLabel = "HD",
        format = VsFormat.MP4,
        fileSizeBytes = sizeBytes,
        mimeType = mimeType,
        referer = "https://player.example.org/watch",
        userAgent = "NeoDM/1.0 (Linux; Android)",
        sourcePageUrl = "https://player.example.org/watch",
        isBlob = true,
    )

    @Test
    fun `blob stream maps to a blob editor request with an extension`() {
        val request = VsDownloadMapping.toBlobEditorRequest(blobStream(), "Clip")
        assertEquals("blob:https://player.example.org/9d2f1a", request?.url)
        assertEquals("Clip.mp4", request?.filename)
        assertEquals("video/mp4", request?.mimeType)
        assertEquals(50_000_000L, request?.contentLength)
        assertEquals(true, request?.isBlob)
        assertEquals("https://player.example.org/watch", request?.referer)
        assertNull(request?.cookies)
    }

    @Test
    fun `blob file name keeps an existing video extension`() {
        val request = VsDownloadMapping.toBlobEditorRequest(blobStream(), "Clip.webm")
        assertEquals("Clip.webm", request?.filename)
    }

    @Test
    fun `blob file name falls back to video when blank`() {
        val request = VsDownloadMapping.toBlobEditorRequest(blobStream(), "   ")
        assertEquals("video.mp4", request?.filename)
    }

    @Test
    fun `non-blob stream maps to no blob request`() {
        assertNull(VsDownloadMapping.toBlobEditorRequest(hlsStream(), "Ertugrul S01E01"))
    }

    // -- Compat batch: per-site settings mapping -------------------------------

    @Test
    fun `site settings map to capture settings with parsed lists`() {
        val settings = com.dreamsofts.neodm.browser.SiteSettings(
            captureResources = false,
            cacheIFrameUrls = false,
            additionalResourceSniffing = true,
            additionalContentTypes = " Application/X-Foo , video/x-matroska ",
            additionalFileExtensions = " m2ts, .F4V ",
        )
        val mapped = VsDownloadMapping.siteSettingsToVsCaptureSettings(settings)
        assertEquals(false, mapped.captureEnabled)
        assertEquals(false, mapped.cacheIFrameUrls)
        assertEquals(true, mapped.additionalResourceSniffing)
        assertEquals(listOf("application/x-foo", "video/x-matroska"), mapped.additionalContentTypes)
        assertEquals(listOf("m2ts", ".f4v"), mapped.additionalFileExtensions)
    }

    @Test
    fun `site settings default to capture on with empty lists`() {
        val mapped = VsDownloadMapping.siteSettingsToVsCaptureSettings(
            com.dreamsofts.neodm.browser.SiteSettings(),
        )
        assertEquals(true, mapped.captureEnabled)
        assertEquals(true, mapped.cacheIFrameUrls)
        assertEquals(false, mapped.additionalResourceSniffing)
        assertTrue(mapped.additionalContentTypes.isEmpty())
        assertTrue(mapped.additionalFileExtensions.isEmpty())
    }
}
