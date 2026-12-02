package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spec 025 G2 (§26): the A/V split audio leg — download-only.
 *
 * The video leg is the `range-ok` harness file; the audio leg is a
 * second, independent download of the same deterministic bytes via
 * the `chunked` scenario (distinct path, so the server log tells the
 * legs apart). The fake bytes are not real media, so on the JVM the
 * pair remux degrades to its honest fallback (`conversionNeeded =
 * true`) — the real remux needs a device (see the proof).
 */
class AvLegTest {

    private var kit: EngineTestKit? = null
    private var server: ScenarioServer? = null

    private val MiB = 1024L * 1024L

    @Before
    fun setUp() {
        val s = FakeHarness(1 * MiB)
        s.reset()
        server = s
        kit = EngineTestKit(s)
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 180_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * Seeds a PAUSED A/V-split row: the video leg holds [videoBytes]
     * of the 1 MiB file (one segment), the audio leg holds
     * [audioBytes] (`.part.audio`). The audio leg's scenario is
     * [audioScenario] — `chunked` for the stream-mode leg (no usable
     * length, no proven ranges: the leg restarts from 0 and reads to
     * EOF) and `range-ok` for the resume leg (a proven length +
     * ranges: the leg resumes from its durable offset). Both live on
     * distinct paths, so the server log tells the legs apart.
     */
    private suspend fun seedSplitRow(
        videoBytes: Long,
        audioBytes: Long,
        audioScenario: String = "chunked",
    ): Long {
        k().engine.awaitReady()
        val total = srv().fileSize()
        val audioUri = srv().url(audioScenario)
        val id = k().repository.insert(
            DownloadEntity(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                partPath = "",
                totalBytes = total,
                downloadedBytes = videoBytes,
                status = DownloadStatus.PAUSED,
                audioUri = audioUri,
                avAudioFinished = audioBytes,
                avAudioLength = total,
                avAudioAcceptRanges = audioBytes > 0,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, 1).copyOf(videoBytes.toInt()),
        )
        val audioFile = File(k().partDir, "$id.part.audio")
        if (audioBytes > 0) {
            audioFile.writeBytes(
                FakeHarness.deterministicBytes(total, 1).copyOf(audioBytes.toInt()),
            )
        }
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        k().repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = videoBytes,
                state = if (videoBytes == total) SegmentState.DONE else SegmentState.PENDING,
            ),
        )
        return id
    }

    @Test
    fun `audio leg downloads after the video leg and the row completes`() = runBlocking {
        val id = seedSplitRow(videoBytes = MiB / 2, audioBytes = 0)
        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().fileSize(), row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertEquals(srv().fileSize(), row.avAudioFinished)
        assertEquals(srv().fileSize(), row.avAudioLength)
        val audioFile = File(k().partDir, "$id.part.audio")
        assertTrue("the audio leg file must exist", audioFile.exists())
        assertEquals(
            FakeHarness.deterministicBytes(srv().fileSize(), 1).toList(),
            audioFile.readBytes().toList(),
        )
        // The fake bytes are not real media: the JVM remux degrades
        // to its honest fallback — both legs kept, flagged for the
        // FFmpeg pass (Batch I).
        assertTrue(row.conversionNeeded)
        assertTrue(row.ffmpegConcatRequired)
        // The audio leg fetched the whole file exactly once (the
        // 1-byte probe excluded) — filtered to the audio leg's path.
        val ranges = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/chunked/file.bin") }
            .mapNotNull { it.range }
        assertTrue("audio leg must fetch from 0, got $ranges", ranges.any { it.startsWith("bytes=0-") && it != "bytes=0-0" })
    }

    @Test
    fun `audio leg resumes from its durable offset without re-downloading`() = runBlocking {
        // The resume leg needs a range-proving scenario: `chunked`
        // proves neither length nor ranges, so a chunked leg restarts
        // from 0 by design (see the stream-mode test above).
        val id = seedSplitRow(videoBytes = MiB / 2, audioBytes = MiB / 2, audioScenario = "range-ok")
        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().fileSize(), row.avAudioFinished)
        // Both legs use /range-ok/file.bin, so the log cannot tell
        // them apart by path — but the request ORDER is fixed: the
        // video probe + video resume, then the audio probe + audio
        // resume. The audio leg is the LAST two range entries.
        val ranges = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { it.range }
        assertEquals(
            "the audio leg must be the last two requests, got $ranges",
            listOf("bytes=0-0", "bytes=524288-1048575"),
            ranges.takeLast(2),
        )
        assertFalse(
            "the audio leg's first half must not be re-downloaded, got $ranges",
            ranges.drop(2).any { it.startsWith("bytes=0-") && it != "bytes=0-0" },
        )
    }

    @Test
    fun `a row without an audio leg completes untouched`() = runBlocking {
        k().engine.awaitReady()
        val total = srv().fileSize()
        val id = k().repository.insert(
            DownloadEntity(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                partPath = "",
                totalBytes = total,
                downloadedBytes = MiB / 2,
                status = DownloadStatus.PAUSED,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, 1).copyOf((MiB / 2).toInt()),
        )
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        k().repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = MiB / 2,
                state = SegmentState.PENDING,
            ),
        )
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertFalse(row.conversionNeeded)
        assertFalse(File(k().partDir, "$id.part.audio").exists())
    }
}
