package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.FaultHooks
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B-5 (backend stability audit §3/§8): the A/V-split audio leg —
 * watchdog + cancellable open + retry.
 *
 * Before the fix the audio leg had no watchdog, no cancellable open,
 * and never retried: any transient error during the leg paused the
 * whole download (its video already 100%). These legs prove the leg
 * now retries a transient failure from its durable offset and
 * completes instead of pausing.
 *
 * The legs seed a split row whose video leg is half done, then arm a
 * one-shot chaos fault only after the video leg finishes — the audio
 * leg is speed-capped, so it is still mid-transfer when the fault is
 * armed and the fault can only fire in the audio leg's read loop.
 */
class AvLegRetryTest {

    private var kit: EngineTestKit? = null
    private var server: ScenarioServer? = null
    private var hooks: MutableHooks? = null

    private val MiB = 1024L * 1024L

    /**
     * Speed cap for the seeded rows: at 128 KiB/s the 512 KiB video
     * remainder takes ~4 s and the 1 MiB audio leg ~8 s, so the test
     * can arm a one-shot fault after the video leg finishes and
     * before the audio leg ends. The throttle wait refreshes the
     * watchdog's liveness clock, so the cap itself never trips it.
     */
    private val speedCap = 128L * 1024L

    /** Mutable chaos hooks: armed between phases of one test (ChaosTest pattern). */
    private class MutableHooks : FaultHooks {
        override var failPartOpen: Boolean = false
        override var failDbOpen: Boolean = false
        override var throwInWorker: Boolean = false
        override var stallReads: Boolean = false
        override var killWorker: Boolean = false
        override var deletePart: Boolean = false
        override var truncatePart: Boolean = false
        override var diskFull: Boolean = false
        override var flapNetwork: Boolean = false
        override var corruptDb: Boolean = false
        override var throwInModuleStart: Boolean = false
    }

    @Before
    fun setUp() {
        val s = FakeHarness(1 * MiB)
        s.reset()
        server = s
        hooks = MutableHooks()
        kit = EngineTestKit(s, faultHooks = hooks)
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
        hooks = null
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
     * Seeds a PAUSED A/V-split row (AvLegTest shape): the video leg
     * holds [videoBytes] of the 1 MiB file (one segment), the audio
     * leg holds [audioBytes] (`.part.audio`). The audio leg's
     * scenario is `chunked` (stream mode — no usable length, no
     * proven ranges: the leg restarts from 0 and reads to EOF).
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
                speedLimitBytesPerSec = speedCap,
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

    /**
     * Arms [arm] once the video leg has finished (downloadedBytes ==
     * total). The audio leg is still running (speed-capped), so the
     * one-shot fault armed here can only fire in the audio leg's
     * read loop — never in the video leg's.
     */
    private suspend fun armAfterVideo(id: Long, total: Long, arm: () -> Unit) {
        withTimeout(120_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.downloadedBytes >= total) {
                    arm()
                    return@withTimeout
                }
                delay(50)
            }
        }
    }

    @Test
    fun `stalled audio read fires the watchdog and the leg retries to completion`() = runBlocking {
        val id = seedSplitRow(videoBytes = MiB / 2, audioBytes = 0)
        val total = srv().fileSize()
        k().engine.resume(id)
        // The injected stall waits for the watchdog to fire, then
        // throws — so this leg only passes when the audio leg HAS a
        // watchdog (B-5a). Without the retryable mapping the throw
        // would pause the row instead of re-running the leg.
        armAfterVideo(id, total) { hooks!!.stallReads = true }
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(total, row.avAudioFinished)
        assertEquals(total, row.avAudioLength)
        assertTrue(
            "the stalled leg must have retried (retryCount), got ${row.retryCount}",
            row.retryCount >= 1,
        )
        assertTrue(
            "the retry wait must have been recorded, got ${k().delays}",
            k().delays.isNotEmpty(),
        )
        val audioFile = File(k().partDir, "$id.part.audio")
        assertEquals(
            FakeHarness.deterministicBytes(total, 1).toList(),
            audioFile.readBytes().toList(),
        )
    }

    @Test
    fun `audio read fails once with a retryable error and the leg retries to completion`() = runBlocking {
        val id = seedSplitRow(videoBytes = MiB / 2, audioBytes = 0)
        val total = srv().fileSize()
        k().engine.resume(id)
        // One injected retryable read failure mid-leg: the leg must
        // retry from its durable offset and complete — never pause
        // a download whose video is already 100% (B-5b).
        armAfterVideo(id, total) { hooks!!.killWorker = true }
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(total, row.avAudioFinished)
        assertEquals(total, row.avAudioLength)
        assertTrue(
            "the failed leg must have retried (retryCount), got ${row.retryCount}",
            row.retryCount >= 1,
        )
        assertTrue(
            "the retry wait must have been recorded, got ${k().delays}",
            k().delays.isNotEmpty(),
        )
        val audioFile = File(k().partDir, "$id.part.audio")
        assertEquals(
            FakeHarness.deterministicBytes(total, 1).toList(),
            audioFile.readBytes().toList(),
        )
    }
}
