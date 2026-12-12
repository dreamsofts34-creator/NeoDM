package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.engine.RemuxPlan
import com.dreamsofts.neodm.engine.RemuxPlanner
import com.dreamsofts.neodm.engine.RemuxTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5.4 remux-planner unit tests (spec 010 T123, FR-527–FR-530,
 * contracts §10.6): track selection (video+audio join), the
 * MP4-container codec rule (AAC/H.264/HEVC in, MP3/Opus-in-TS out →
 * original container + reason), and the failure fallback (an
 * unholdable codec or no media tracks → original container + reason,
 * never empty). The planner is pure Kotlin — no `android.media` —
 * so these run on the JVM. The executor's failure path (a real
 * `MediaExtractor`/`MediaMuxer` failure → the original container) is
 * proven by the playlist state test's `RemuxFinished` assertion
 * (the framework is a stub on JVM, so the step degrades there) and
 * by the Phase 8.2 device leg for real media.
 *
 * Written now; executed once in the Phase 5 verification gate
 * (compile-check only in this chunk).
 */
class RemuxTest {

    private fun video(mime: String) = RemuxTrack(mime, isVideo = true)
    private fun audio(mime: String) = RemuxTrack(mime, isVideo = false)

    @Test
    fun `video plus audio join into one mp4 in order`() {
        val plan = RemuxPlanner.plan(
            listOf(audio("audio/mp4a-latm"), video("video/avc")),
        )
        val remux = plan as RemuxPlan.Remux
        assertEquals(
            "video first, then audio",
            listOf(video("video/avc"), audio("audio/mp4a-latm")),
            remux.selected,
        )
    }

    @Test
    fun `hevc video plus aac audio is holdable`() {
        val plan = RemuxPlanner.plan(
            listOf(video("video/hevc"), audio("audio/mp4a-latm")),
        )
        assertTrue(plan is RemuxPlan.Remux)
    }

    @Test
    fun `mp3 audio refuses the whole remux with the codec named`() {
        val plan = RemuxPlanner.plan(
            listOf(video("video/avc"), audio("audio/mpeg")),
        )
        val kept = plan as RemuxPlan.KeepOriginal
        assertEquals("CODEC_NOT_HELD: audio/mpeg", kept.reason)
    }

    @Test
    fun `opus audio refuses the whole remux with the codec named`() {
        val plan = RemuxPlanner.plan(
            listOf(video("video/avc"), audio("audio/opus")),
        )
        val kept = plan as RemuxPlan.KeepOriginal
        assertEquals("CODEC_NOT_HELD: audio/opus", kept.reason)
    }

    @Test
    fun `an unholdable video codec refuses the whole remux`() {
        val plan = RemuxPlanner.plan(
            listOf(video("video/vp9"), audio("audio/mp4a-latm")),
        )
        val kept = plan as RemuxPlan.KeepOriginal
        assertEquals("CODEC_NOT_HELD: video/vp9", kept.reason)
    }

    @Test
    fun `an unholdable track blocks a partial remux`() {
        // A video without its audio would be a worse file than the
        // original — the refusal is whole, never partial.
        val plan = RemuxPlanner.plan(
            listOf(video("video/avc"), audio("audio/mpeg")),
        )
        assertTrue(plan is RemuxPlan.KeepOriginal)
    }

    @Test
    fun `no media tracks keeps the original`() {
        assertEquals(
            RemuxPlan.KeepOriginal("NO_MEDIA_TRACKS"),
            RemuxPlanner.plan(emptyList()),
        )
        assertEquals(
            RemuxPlan.KeepOriginal("NO_MEDIA_TRACKS"),
            RemuxPlanner.plan(listOf(RemuxTrack("text/vtt", isVideo = false))),
        )
    }

    @Test
    fun `subtitle tracks are ignored not selected`() {
        val plan = RemuxPlanner.plan(
            listOf(
                video("video/avc"),
                RemuxTrack("text/vtt", isVideo = false),
            ),
        )
        val remux = plan as RemuxPlan.Remux
        assertEquals(listOf(video("video/avc")), remux.selected)
    }

    @Test
    fun `multiple video tracks are all selected in order`() {
        val plan = RemuxPlanner.plan(
            listOf(video("video/avc"), video("video/hevc"), audio("audio/mp4a-latm")),
        )
        val remux = plan as RemuxPlan.Remux
        assertEquals(
            listOf(video("video/avc"), video("video/hevc"), audio("audio/mp4a-latm")),
            remux.selected,
        )
    }

    // ---- B23 (2026-12-12): the API-29 MediaMuxer codec table ----

    @Test
    fun `mpeg4 video and amr audio are holdable on api 29`() {
        // Official MediaMuxer codec table: MPEG-4 video, H.263,
        // AMR-NB and AMR-WB mux into MP4 since API 16.
        assertTrue(
            RemuxPlanner.plan(
                listOf(video("video/mp4v-es"), audio("audio/3gpp")),
            ) is RemuxPlan.Remux,
        )
        assertTrue(
            RemuxPlanner.plan(
                listOf(video("video/3gpp"), audio("audio/amr-wb")),
            ) is RemuxPlan.Remux,
        )
    }

    @Test
    fun `ac3 and eac3 refuse because the muxer rejects them on api 29`() {
        // MP4 could carry them; MediaMuxer.addTrack cannot (not in
        // the official table) — they wait for the FFmpeg pass.
        for (mime in listOf("audio/ac3", "audio/eac3")) {
            val plan = RemuxPlanner.plan(listOf(video("video/avc"), audio(mime)))
            val kept = plan as RemuxPlan.KeepOriginal
            assertEquals("CODEC_NOT_HELD: $mime", kept.reason)
        }
    }

    @Test
    fun `av1 refuses because muxer support starts at api 34`() {
        val plan = RemuxPlanner.plan(
            listOf(video("video/av01"), audio("audio/mp4a-latm")),
        )
        val kept = plan as RemuxPlan.KeepOriginal
        assertEquals("CODEC_NOT_HELD: video/av01", kept.reason)
    }
}
