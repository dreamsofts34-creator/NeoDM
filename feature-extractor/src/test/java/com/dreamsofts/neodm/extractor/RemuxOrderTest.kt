package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.engine.AacSpecificConfig
import com.dreamsofts.neodm.engine.RemuxContainerSniff
import com.dreamsofts.neodm.engine.RemuxInterleaver
import com.dreamsofts.neodm.engine.RemuxTimestampNormalizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * B23 (2026-12-12) remux-ordering unit tests: the pure components
 * of the rebuilt executor — interleaving choice, timestamp
 * normalization, AAC csd-0 synthesis, container sniffing — proven
 * with synthetic sample streams on the JVM. The framework executor
 * itself (MediaExtractor/MediaMuxer) still needs phone proof; these
 * tests pin the logic it drives.
 */
class RemuxOrderTest {

    // ---- Interleaving ----

    @Test
    fun `earliest head sample is written next across tracks`() {
        // Video head at 80 ms, audio head at 23 ms: audio first.
        assertEquals(1, RemuxInterleaver.nextTrack(listOf(80_000L, 23_000L)))
        // Then video becomes the earliest.
        assertEquals(0, RemuxInterleaver.nextTrack(listOf(80_000L, 103_000L)))
    }

    @Test
    fun `exhausted tracks are skipped and all exhausted ends the copy`() {
        assertEquals(1, RemuxInterleaver.nextTrack(listOf(null, 5_000L)))
        assertEquals(0, RemuxInterleaver.nextTrack(listOf(5_000L, null)))
        assertNull(RemuxInterleaver.nextTrack(listOf(null, null)))
        assertNull(RemuxInterleaver.nextTrack(emptyList()))
    }

    @Test
    fun `timestamp ties go to the lowest track index`() {
        assertEquals(0, RemuxInterleaver.nextTrack(listOf(40_000L, 40_000L)))
    }

    @Test
    fun `synthetic pair streams interleave in timestamp order`() {
        // Two sources (the remuxPair shape): video every 40 ms,
        // audio every 23 ms, both starting at a TS base. Simulate
        // the executor loop over the pure interleaver.
        val video = ArrayDeque(listOf(1_000_000L, 1_040_000L, 1_080_000L, 1_120_000L))
        val audio = ArrayDeque(listOf(1_010_000L, 1_033_000L, 1_056_000L, 1_079_000L, 1_102_000L))
        val written = mutableListOf<Pair<Int, Long>>()
        while (true) {
            val next = RemuxInterleaver.nextTrack(
                listOf(video.firstOrNull(), audio.firstOrNull()),
            ) ?: break
            val queue = if (next == 0) video else audio
            written += next to queue.removeFirst()
        }
        assertEquals(
            listOf(
                0 to 1_000_000L, 1 to 1_010_000L, 1 to 1_033_000L,
                0 to 1_040_000L, 1 to 1_056_000L, 1 to 1_079_000L,
                0 to 1_080_000L, 1 to 1_102_000L, 0 to 1_120_000L,
            ),
            written,
        )
    }

    // ---- Timestamp normalization ----

    @Test
    fun `base subtraction preserves the av offset`() {
        // Audio starts 23 ms after video on a broadcast-clock base.
        val base = 3_600_000_000L
        val normalizer = RemuxTimestampNormalizer(base)
        assertEquals(0L, normalizer.normalize(0, base))
        assertEquals(23_000L, normalizer.normalize(1, base + 23_000L))
        assertEquals(40_000L, normalizer.normalize(0, base + 40_000L))
        assertEquals(46_000L, normalizer.normalize(1, base + 46_000L))
    }

    @Test
    fun `non increasing timestamps are bumped by one microsecond`() {
        val normalizer = RemuxTimestampNormalizer(1_000_000L)
        assertEquals(0L, normalizer.normalize(0, 1_000_000L))
        // Duplicate PTS.
        assertEquals(1L, normalizer.normalize(0, 1_000_000L))
        // B-frame PTS going backwards in decode order.
        assertEquals(120_000L, normalizer.normalize(0, 1_120_000L))
        assertEquals(120_001L, normalizer.normalize(0, 1_040_000L))
        // The other track is unaffected by video's clamp.
        assertEquals(40_000L, normalizer.normalize(1, 1_040_000L))
    }

    @Test
    fun `timestamps before the base clamp to zero then increase`() {
        val normalizer = RemuxTimestampNormalizer(1_000_000L)
        assertEquals(0L, normalizer.normalize(0, 900_000L))
        assertEquals(1L, normalizer.normalize(0, 950_000L))
    }

    // ---- AAC csd-0 synthesis ----

    @Test
    fun `aac lc stereo 48k synthesizes the known config`() {
        // AOT 2, sampling index 3 (48 kHz), channel config 2:
        // 00010 0011 0010 000 -> 0x11 0x90.
        assertArrayEquals(
            byteArrayOf(0x11, 0x90.toByte()),
            AacSpecificConfig.synthesize(profile = 2, sampleRate = 48000, channelCount = 2),
        )
    }

    @Test
    fun `aac lc 5-1 44-1k synthesizes the known config`() {
        // AOT 2, sampling index 4 (44.1 kHz), channel config 6:
        // 00010 0100 0110 000 -> 0x12 0x30.
        assertArrayEquals(
            byteArrayOf(0x12, 0x30),
            AacSpecificConfig.synthesize(profile = 2, sampleRate = 44100, channelCount = 6),
        )
    }

    @Test
    fun `aac synthesis refuses what it cannot express`() {
        // No profile: never guessed.
        assertNull(AacSpecificConfig.synthesize(null, 48000, 2))
        // HE-AAC needs an extension config.
        assertNull(AacSpecificConfig.synthesize(5, 48000, 2))
        assertNull(AacSpecificConfig.synthesize(29, 48000, 2))
        // Unknown sample rate / ambiguous channel count.
        assertNull(AacSpecificConfig.synthesize(2, 12345, 2))
        assertNull(AacSpecificConfig.synthesize(2, 48000, 7))
        assertNull(AacSpecificConfig.synthesize(2, 48000, 0))
    }

    // ---- Container sniffing / honest names ----

    @Test
    fun `ts sync bytes sniff as ts`() {
        val header = ByteArray(376)
        header[0] = 0x47
        header[188] = 0x47
        assertEquals(".ts", RemuxContainerSniff.extensionFor(header))
    }

    @Test
    fun `ftyp box sniffs as mp4`() {
        val header = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray()
        assertEquals(".mp4", RemuxContainerSniff.extensionFor(header))
    }

    @Test
    fun `unknown containers sniff as null`() {
        assertNull(RemuxContainerSniff.extensionFor("ZERO".toByteArray()))
        assertNull(RemuxContainerSniff.extensionFor(ByteArray(0)))
        // A lone 0x47 with a wrong packet boundary is not TS.
        val header = ByteArray(376)
        header[0] = 0x47
        header[188] = 0x00
        assertNull(RemuxContainerSniff.extensionFor(header))
    }

    @Test
    fun `honest file name replaces only the extension`() {
        assertEquals(
            "Ertugrul S1E1.ts",
            RemuxContainerSniff.honestFileName("Ertugrul S1E1.mp4", ".ts"),
        )
        assertEquals(
            "movie.ts",
            RemuxContainerSniff.honestFileName("movie", ".ts"),
        )
        assertEquals(
            ".hidden.ts",
            RemuxContainerSniff.honestFileName(".hidden", ".ts"),
        )
    }
}
