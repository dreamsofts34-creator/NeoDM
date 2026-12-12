package com.neodm.ui.model

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.vsengine.VsFormat
import com.dreamsofts.neodm.vsengine.VsResolvedDownload
import com.dreamsofts.neodm.vsengine.VsSegment
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsTransferKind
import com.dreamsofts.neodm.vsengine.VsVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lane F (VS Engine wiring): the picker state in NeoState + the
 * playlist confirm path (editor → engine). Plain JUnit — NeoState is
 * a plain class; the engine is a fake that records captures. No
 * WebView, no device, no resolve (the host owns that).
 */
class VsPickerStateTest {

    /** A fake engine that records the capture requests it is given. */
    private class FakeEngine : NeoEngine {
        val captures = mutableListOf<EnqueueRequest>()
        override fun start(url: String) {}
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
        override fun startCapture(request: EnqueueRequest) {
            captures += request
        }
    }

    private fun stateWithEngine(): Pair<NeoState, FakeEngine> {
        val engine = FakeEngine()
        val state = NeoState(engine = engine)
        // The gates must not park the request in the happy path.
        state.warnBeforeData = false
        state.pageUrl = "https://play.example.com/watch"
        state.setCurrentTab("eng-1", "NeoDM/1.0 (Linux; Android)")
        return state to engine
    }

    private fun hlsVideo() = VsVideo(
        groupKey = "https://cdn.example.com/video/index.m3u8",
        title = "Ertugrul S01E01",
        format = VsFormat.HLS,
        variants = listOf(
            VsStream(
                url = "https://cdn.example.com/video/index.m3u8",
                title = "Ertugrul S01E01",
                qualityLabel = "1080p",
                resolution = "1920x1080",
                format = VsFormat.HLS,
                durationSec = 3_600L,
                mimeType = "application/x-mpegurl",
                referer = "https://play.example.com/watch",
                userAgent = "NeoDM/1.0 (Linux; Android)",
                bitrateBps = 5_000_000L,
                sourcePageUrl = "https://play.example.com/watch",
            ),
        ),
    )

    private fun playlistResolved() = VsResolvedDownload(
        stream = hlsVideo().variants[0],
        fileName = "Ertugrul S01E01.mp4",
        transferKind = VsTransferKind.PLAYLIST,
        segments = listOf(
            VsSegment(url = "https://cdn.example.com/video/seg1.m4s", durationMs = 6_000L),
            VsSegment(url = "https://cdn.example.com/video/seg2.m4s", durationMs = 6_000L),
        ),
        audioSegments = listOf(
            VsSegment(url = "https://cdn.example.com/audio/seg1.m4a", durationMs = 6_000L),
        ),
        estimatedTotalBytes = 1_200_000_000L,
        durationSec = 3_600L,
    )

    @Test
    fun `picker opens on the list selects a video and closes`() {
        val (state, _) = stateWithEngine()
        val video = hlsVideo()
        state.setVsVideos(listOf(video))
        assertFalse(state.vsPickerOpen)
        state.openVsPicker()
        assertTrue(state.vsPickerOpen)
        assertNull(state.vsSelectedVideo)
        state.selectVsVideo(video)
        assertEquals(video, state.vsSelectedVideo)
        state.selectVsVideo(null)
        assertNull(state.vsSelectedVideo)
        state.closeVsPicker()
        assertFalse(state.vsPickerOpen)
        assertNull(state.vsSelectedVideo)
    }

    @Test
    fun `picking a variant marks it resolving and calls the host hook`() {
        val (state, _) = stateWithEngine()
        val stream = hlsVideo().variants[0]
        var picked: VsStream? = null
        state.onVsVariantPicked = { picked = it }
        state.pickVsVariant(stream)
        assertEquals(stream, state.vsResolvingStream)
        assertEquals(stream, picked)
        state.clearVsResolving()
        assertNull(state.vsResolvingStream)
    }

    @Test
    fun `a second variant pick while resolving is ignored (B22)`() {
        // Two parallel resolves raced: the second editor silently
        // replaced the first. One resolve at a time; the spinner
        // is the feedback.
        val (state, _) = stateWithEngine()
        val stream = hlsVideo().variants[0]
        val picks = mutableListOf<VsStream>()
        state.onVsVariantPicked = { picks += it }
        state.pickVsVariant(stream)
        state.pickVsVariant(stream.copy(qualityLabel = "720p"))
        assertEquals(1, picks.size)
        assertEquals(stream, state.vsResolvingStream)
        // After the resolve clears, picking works again.
        state.clearVsResolving()
        state.pickVsVariant(stream)
        assertEquals(2, picks.size)
    }

    @Test
    fun `picking a variant without a host hook toasts instead of spinning (B22)`() {
        // No onVsVariantPicked wired: the old code marked the
        // variant resolving and invoked nothing — the picker spun
        // forever with no feedback.
        val (state, _) = stateWithEngine()
        state.onVsVariantPicked = null
        state.pickVsVariant(hlsVideo().variants[0])
        assertNull(state.vsResolvingStream)
        assertEquals(
            "Couldn't load this video — check your connection and try again",
            state.toastMessage,
        )
    }

    @Test
    fun `playlist editor confirm enqueues a PLAYLIST request`() {
        val (state, engine) = stateWithEngine()
        state.openDownloadEditorForPlaylist(playlistResolved())
        val target = state.downloadEditorTarget
        assertNotNull(target)
        assertEquals("https://cdn.example.com/video/index.m3u8", target!!.url)
        // B8 (CP-AUDIO): the video legs ride in playlistSegments;
        // the companion audio leg rides separately in
        // playlistAudioSegments — the old flat list (3 segments
        // incl. the audio) is the bug this batch removes: it joined
        // two `moov` boxes into one file and lost the audio.
        assertEquals(2, target.playlistSegments?.size)
        assertEquals(1, target.playlistAudioSegments?.size)
        assertEquals("https://cdn.example.com/audio/seg1.m4a", target.playlistAudioSegments!![0].url)
        state.confirmDownloadEditor("Ertugrul S01E01.mp4", 8, "Download/Video")
        assertNull(state.downloadEditorTarget)
        assertEquals(1, engine.captures.size)
        val request = engine.captures[0]
        assertEquals("https://cdn.example.com/video/index.m3u8", request.url)
        assertEquals("Ertugrul S01E01.mp4", request.fileNameOverride)
        assertEquals(TransferKind.PLAYLIST, request.transferKind)
        assertEquals(2, request.segments?.size)
        assertEquals("https://cdn.example.com/video/seg1.m4s", request.segments!![0].url)
        assertEquals(1, request.audioSegments?.size)
        assertEquals("https://cdn.example.com/audio/seg1.m4a", request.audioSegments!![0].url)
        assertEquals(1_200_000_000L, request.estimatedTotalBytes)
        // Parts do not apply to playlists; the audio rides as its
        // own leg, never inside the video segment list.
        assertNull(request.requestedConnections)
        assertNull(request.audioUri)
        assertNull(request.swPrepared)
        assertEquals(SourceType.BROWSER, request.sourceType)
    }

    // ---- B17: Videos-chip dismissal (CP-BRW-3, P2-BRW-3) ----

    @Test
    fun `dismissing the chip records the detected set's signature`() {
        val state = NeoState()
        val first = hlsVideo()
        state.setVsVideos(listOf(first))
        assertNull(state.vsChipDismissedSignature)
        state.dismissVsChip()
        assertEquals(state.vsVideosSignature(), state.vsChipDismissedSignature)
        assertTrue(state.vsVideosSignature().isNotEmpty())
    }

    @Test
    fun `a new video changes the signature, so the chip shows again`() {
        val state = NeoState()
        val first = hlsVideo()
        state.setVsVideos(listOf(first))
        state.dismissVsChip()
        val dismissed = state.vsChipDismissedSignature
        // Re-setting the same set keeps it dismissed.
        state.setVsVideos(listOf(first))
        assertEquals(dismissed, state.vsChipDismissedSignature)
        assertEquals(state.vsVideosSignature(), state.vsChipDismissedSignature)
        // A new video on the tab changes the set — the chip returns.
        val second = first.copy(groupKey = "https://cdn.example.com/other/index.m3u8")
        state.setVsVideos(listOf(first, second))
        assertTrue(state.vsVideosSignature() != state.vsChipDismissedSignature)
    }
}
