package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.BufferedSource
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B7 (CP-ENG-6): space gates must not punish transient conditions.
 *
 * Two defects, one root cause — a transiently full disk was treated
 * as final:
 *
 * - P0-ENG-4: the start-gate preflight (`runWorker`) and the playlist
 *   enqueue preflight failed the row terminally with OUT_OF_SPACE,
 *   and resume() is a no-op on FAILED rows — the download was
 *   unrecoverable in-app, all durable bytes lost. Both gates now
 *   pause (resumable) instead.
 * - P1-ENG-8: the playlist run-time floor was a fixed 512 MiB even
 *   for a 5 MB clip. The floor now scales to the estimate when one
 *   exists (average DONE segment size × segment count), and the
 *   pause names the floor in its reason detail.
 *
 * The 2.12 auto-resume is verified to cover the new pause sources:
 * its margin for a playlist row IS the run-time floor (same
 * function), so an auto-resumed playlist always passes the floor
 * it is about to meet — no resume → pause flip-flop — and FAILED
 * rows are still never auto-resumed.
 */
class SpaceGateTest {

    private val KiB = 1024L
    private val MiB = 1024L * KiB

    // ---- direct-drive (PlaylistDownloader) fixtures ----

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: FakePlaylistHost
    private val logLines = ConcurrentLinkedQueue<String>()

    // ---- engine-level (EngineTestKit) fixtures ----

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-space-gate-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = FakePlaylistHost()
        logLines.clear()
        server = FakeHarness()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
        tempDir.deleteRecursively()
    }

    /** The host side of the playlist seam (same shape as PlaylistStallTest's). */
    private class FakePlaylistHost : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false

        override fun throttled(source: Source, downloadId: Long): BufferedSource = source.buffer()
        override suspend fun headersFor(row: DownloadEntity): Map<String, String> = emptyMap()
        override fun isPaused(downloadId: Long): Boolean = paused
        override fun isCancelled(downloadId: Long): Boolean = cancelled
        override fun isNetworkWait(downloadId: Long): Boolean = false
        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? = null
        override fun noteBytes(downloadId: Long) {}
        override suspend fun emit(downloadId: Long, event: DownloadEvent) {}
        override suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String) {}
        override fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?) {}
    }

    /** A segment source that serves a fixed payload promptly, counting opens. */
    private class CountingGoodSource(private val payload: ByteArray) : PlaylistSegmentSource {
        val openAttempts = AtomicInteger(0)

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            openAttempts.incrementAndGet()
            val bytes = payload
            return object : TransportConnection {
                override val status: Int = 200
                override fun header(name: String): String? =
                    if (name.equals("Content-Length", ignoreCase = true)) bytes.size.toString() else null
                override val body: InputStream = ByteArrayInputStream(bytes)
                override fun cancel() {}
                override fun close() {}
            }
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? = null
    }

    private fun buildDownloader(source: PlaylistSegmentSource, availableBytes: Long): PlaylistDownloader {
        val profile = DeviceProfile(DeviceTier.MID, 2_000)
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(availableBytes = availableBytes),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
            stallWatchdogThresholdMs = 300,
            logDiagnostic = { tag, message -> logLines.add("$tag $message") },
            delayMs = {},
            random = { 0.0 },
        )
    }

    /**
     * Seeds one RUNNING playlist row: the first [doneCount] segments
     * DONE with temp files of [doneBytesEach] bytes (sparse — the
     * length reports the size without writing the bytes), the rest
     * PENDING.
     */
    private suspend fun seedRow(
        segmentCount: Int,
        doneCount: Int,
        doneBytesEach: Long,
    ): DownloadEntity {
        val row = DownloadEntity(
            id = 1,
            url = "http://127.0.0.1/playlist.m3u8",
            fileName = "test.ts",
            partPath = File(tempDir, "1.part").absolutePath,
            status = DownloadStatus.RUNNING,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        )
        dao.insertAll(
            (0 until segmentCount).map { index ->
                val temp = File(tempDir, "seg$index.tmp")
                if (index < doneCount) {
                    RandomAccessFile(temp, "rw").setLength(doneBytesEach)
                }
                PlaylistSegmentEntity(
                    downloadId = 1,
                    segmentIndex = index,
                    url = "http://127.0.0.1/seg$index.ts",
                    byteRange = null,
                    keyRef = null,
                    tempFile = temp.absolutePath,
                    state = if (index < doneCount) SegmentState.DONE else SegmentState.PENDING,
                )
            },
        )
        return row
    }

    @Test
    fun `scaled floor lets a small playlist start on a 100 MB-free disk`() = runBlocking {
        // 10 segments, 2 DONE at 512 KiB each → estimate ≈ 5 MB →
        // floor = max(64 MiB, 5 MB) = 64 MiB < 100 MiB free. Before
        // B7 the flat 512 MiB floor paused this run.
        val source = CountingGoodSource("DATA".toByteArray())
        val downloader = buildDownloader(source, availableBytes = 100 * MiB)
        val row = seedRow(segmentCount = 10, doneCount = 2, doneBytesEach = 512 * KiB)
        assertEquals(
            "floor must scale to the estimate",
            64 * MiB,
            PlaylistDownloader.runTimeFloorBytes(dao.getSegments(1)),
        )
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue("a small playlist on a 100 MB-free disk must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertTrue(
            "no preflight pause may be logged",
            logLines.none { it.contains("preflight pause") },
        )
        assertEquals("all 8 pending segments must be fetched", 8, source.openAttempts.get())
        val part = File(tempDir, "1.part")
        assertTrue("the joined .part must exist", part.exists())
        assertEquals(
            "joined size is DONE temps + fetched payloads",
            2 * 512 * KiB + 8 * 4,
            part.length(),
        )
        assertEquals(
            "fetched payload lands after the DONE temps",
            "DATA",
            part.readBytes().copyOfRange((2 * 512 * KiB).toInt(), (2 * 512 * KiB).toInt() + 4).decodeToString(),
        )
    }

    @Test
    fun `unknown-size playlist pauses with the floor named in the reason`() = runBlocking {
        // No DONE segment → no estimate → flat 512 MiB floor; 100 MiB
        // free must pause, and the pause must name the floor.
        val source = CountingGoodSource("DATA".toByteArray())
        val downloader = buildDownloader(source, availableBytes = 100 * MiB)
        val row = seedRow(segmentCount = 3, doneCount = 0, doneBytesEach = 0)
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue("must pause, got $outcome", outcome is PlaylistOutcome.Paused)
        val paused = outcome as PlaylistOutcome.Paused
        assertEquals("OUT_OF_SPACE", paused.reason)
        assertTrue(
            "the pause detail must name the 512 MiB floor, got ${paused.detail}",
            paused.detail?.contains("512 MiB") == true,
        )
        assertTrue(
            "the diagnostic line must name the floor too",
            logLines.any { it.contains("preflight pause") && it.contains("floor=536870912B") },
        )
        assertEquals("no segment may be fetched", 0, source.openAttempts.get())
    }

    @Test
    fun `runTimeFloorBytes scales with the estimate`() = runBlocking {
        assertEquals(
            "no segments at all → flat floor",
            512 * MiB,
            PlaylistDownloader.runTimeFloorBytes(emptyList()),
        )
        seedRow(segmentCount = 4, doneCount = 1, doneBytesEach = 1 * MiB)
        assertEquals(
            "1 DONE MiB of 4 → estimate 4 MiB → 64 MiB floor",
            64 * MiB,
            PlaylistDownloader.runTimeFloorBytes(dao.getSegments(1)),
        )
        assertEquals(
            "estimate is the average DONE size times the count",
            4 * MiB,
            PlaylistDownloader.estimateTotalBytes(dao.getSegments(1)),
        )
        // A fresh DAO: 3 DONE segments at 40 MiB each → 120 MiB estimate.
        val bigDao = InMemoryPlaylistSegmentDao()
        val bigSegments = (0 until 3).map { index ->
            val temp = File(tempDir, "big$index.tmp")
            RandomAccessFile(temp, "rw").setLength(40 * MiB)
            PlaylistSegmentEntity(
                downloadId = 2,
                segmentIndex = index,
                url = "http://127.0.0.1/big$index.ts",
                byteRange = null,
                keyRef = null,
                tempFile = temp.absolutePath,
                state = SegmentState.DONE,
            )
        }
        bigDao.insertAll(bigSegments)
        assertEquals(
            "3 DONE at 40 MiB → estimate 120 MiB → floor 120 MiB",
            120 * MiB,
            PlaylistDownloader.runTimeFloorBytes(bigDao.getSegments(2)),
        )
    }

    // ---- engine-level fixtures ----

    private fun startHarness(size: Long = 8 * MiB, hooks: com.dreamsofts.neodm.runtime.FaultHooks? = null) {
        kit?.close()
        server?.close()
        val s = FakeHarness(size)
        s.reset()
        server = s
        kit = EngineTestKit(s, faultHooks = hooks)
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private fun startPlaylistKit(factory: PlaylistCallFactory): EngineTestKit {
        val k = EngineTestKit(server!!, downloadClientOverride = factory)
        kit = k
        return k
    }

    private fun segments(bodies: Map<String, ByteArray>): List<PlaylistSegmentInput> =
        bodies.keys.sorted().map { url -> PlaylistSegmentInput(url = url) }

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

    private suspend fun awaitStatus(
        k: EngineTestKit,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private fun sha256Hex(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

    private fun requestedBytes(log: List<LoggedRequest>, fromIndex: Int): Long {
        var total = 0L
        for (entry in log.drop(fromIndex)) {
            val range = entry.range ?: continue
            if (range == "bytes=0-0") continue
            val match = Regex("""bytes=(\d+)-(\d*)""").find(range) ?: continue
            total += match.groupValues[1].toLong().let { start ->
                val end = match.groupValues[2].toLongOrNull()
                if (end != null) end - start + 1 else 0L
            }
        }
        return total
    }

    @Test
    fun `start-gate space pause keeps durable bytes and auto-resumes from the offset`() = runBlocking {
        val total = 8 * MiB
        startHarness(size = total)
        val id = k().engine.enqueue(
            EnqueueRequest(
                srv().url("range-ok"),
                expectedHash = srv().expectedHash(1),
                requestedConnections = 8,
            ),
        )
        // Slow the transfer so the pause lands mid-file.
        k().engine.setDownloadSpeedLimit(id, 2 * MiB)
        withTimeout(60_000) {
            while ((k().repository.get(id)?.downloadedBytes ?: 0L) < 2 * MiB) delay(50)
        }
        k().engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        val durableAtPause = k().repository.get(id)!!.downloadedBytes
        assertTrue("durable $durableAtPause", durableAtPause >= 2 * MiB)
        assertTrue("durable $durableAtPause < total $total", durableAtPause < total)
        // Shrink the disk and resume: the start gate must pause, not
        // fail — and the durable bytes must survive the pause.
        k().spacePreflight.availableBytes = 1 * MiB
        k().engine.resume(id)
        withTimeout(60_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status == DownloadStatus.PAUSED &&
                    row.errorReason == "OUT_OF_SPACE"
                ) break
                delay(50)
            }
        }
        val paused = k().repository.get(id)!!
        assertTrue(
            "durable bytes must survive the space pause",
            paused.downloadedBytes >= durableAtPause,
        )
        // Still short: the auto-resume must leave it paused.
        k().engine.resumeIfSpaceAvailable()
        delay(1_500)
        val still = k().repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, still.status)
        assertEquals("OUT_OF_SPACE", still.errorReason)
        assertEquals(paused.downloadedBytes, still.downloadedBytes)
        // Free the space: the auto-resume completes from the durable
        // offset, re-requesting only the missing bytes.
        k().spacePreflight.availableBytes = 1L * 1024 * MiB
        val logBefore = srv().log().size
        k().engine.resumeIfSpaceAvailable()
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
        val remaining = total - paused.downloadedBytes
        val reRequested = requestedBytes(srv().log(), logBefore)
        assertTrue(
            "re-requested $reRequested, remaining $remaining",
            reRequested in (remaining - 128 * KiB)..(remaining + 128 * KiB),
        )
    }

    @Test
    fun `FAILED rows are never auto-resumed`() = runBlocking {
        startHarness()
        k().engine.awaitReady()
        val id = k().repository.insert(
            DownloadEntity(
                url = "https://example.com/file.bin",
                fileName = "file.bin",
                partPath = "",
                totalBytes = 8 * MiB,
                downloadedBytes = 2 * MiB,
                status = DownloadStatus.FAILED,
                errorReason = "OUT_OF_SPACE",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        k().repository.update(
            k().repository.get(id)!!.copy(
                partPath = File(k().partDir, "$id.part").absolutePath,
            ),
        )
        // Plenty of space: the auto-resume must still leave a FAILED
        // row alone (only PAUSED rows are re-driven).
        k().spacePreflight.availableBytes = 1L * 1024 * MiB
        k().engine.resumeIfSpaceAvailable()
        delay(1_500)
        val still = k().repository.get(id)!!
        assertEquals(DownloadStatus.FAILED, still.status)
        assertEquals("OUT_OF_SPACE", still.errorReason)
        assertEquals(2 * MiB, still.downloadedBytes)
        // A manual resume is a no-op on a terminal row too.
        k().engine.resume(id)
        delay(500)
        assertEquals(DownloadStatus.FAILED, k().repository.get(id)!!.status)
    }

    @Test
    fun `playlist auto-resume uses the run-time floor, not the flat margin`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/seg0.ts" to "ZERO".toByteArray(),
        )
        val factory = PlaylistCallFactory(bodies)
        val k = startPlaylistKit(factory)
        // 100 MiB free is below the 512 MiB enqueue floor: the row
        // pauses at enqueue with its segment list intact.
        k.spacePreflight.availableBytes = 100 * MiB
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        awaitStatus(k, id, DownloadStatus.PAUSED)
        assertEquals("OUT_OF_SPACE", k.repository.get(id)?.errorReason)
        assertEquals("no segment may be fetched", 0, factory.requestCount("https://example.com/seg0.ts"))
        // Still 100 MiB free — below the 512 MiB run-time floor for
        // an unknown-size playlist — so the auto-resume must leave
        // it paused instead of resuming into an immediate re-pause.
        k.engine.resumeIfSpaceAvailable()
        delay(1_500)
        val still = k.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, still.status)
        assertEquals("OUT_OF_SPACE", still.errorReason)
        assertEquals(0, factory.requestCount("https://example.com/seg0.ts"))
        // Free past the floor: the auto-resume completes it.
        k.spacePreflight.availableBytes = 600 * MiB
        k.engine.resumeIfSpaceAvailable()
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        assertEquals(1, factory.requestCount("https://example.com/seg0.ts"))
    }
}
