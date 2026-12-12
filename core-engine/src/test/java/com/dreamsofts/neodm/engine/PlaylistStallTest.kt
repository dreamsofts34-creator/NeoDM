package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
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
 * Build-15 phone verdict (Bug A): the niazitv HLS download sat at 0
 * bytes RUNNING for 24 s with no segment lines at all.
 *
 * Root cause, proven from the code: the download client runs with
 * `readTimeout = 0` by design — the 20 s stall rule is owned entirely
 * by [StallWatchdog] — and the playlist path never started one (the
 * RANGE / single-stream paths do). A segment open that never returned
 * headers, or a body that never delivered bytes, blocked forever;
 * only pause/cancel could end it. The playlist path also logged
 * nothing per segment attempt, so the phone log could not tell a hang
 * from a silent retry loop.
 *
 * These legs drive [PlaylistDownloader] directly (the
 * [PlaylistKeyFetchTest] pattern — hermetic, no server) with a
 * 300 ms watchdog threshold and prove the run now ends bounded and
 * logged: a hung open is cancelled, retried and exhausted; a 429
 * loop logs every retry and fails; a healthy run still completes and
 * logs its opens.
 */
class PlaylistStallTest {

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: FakePlaylistHost
    private val logLines = ConcurrentLinkedQueue<String>()

    /** The host side of the playlist seam (same shape as PlaylistKeyFetchTest's). */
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

    /** A segment source whose open never returns headers until its attempt is cancelled. */
    private class HangingOpenSource : PlaylistSegmentSource {
        val openAttempts = AtomicInteger(0)

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            openAttempts.incrementAndGet()
            val cancelled = AtomicBoolean(false)
            onAttemptStarted?.invoke(OpenAttemptHandle { cancelled.set(true) })
            while (!cancelled.get()) {
                delay(50)
            }
            // The real transport's Call.cancel() unblocks execute()
            // with an IOException the same way.
            throw IOException("Canceled")
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? = null
    }

    /** A segment source that answers 429 to every open. */
    private class RateLimitedSource : PlaylistSegmentSource {
        val openAttempts = AtomicInteger(0)

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            openAttempts.incrementAndGet()
            return object : TransportConnection {
                override val status: Int = 429
                override fun header(name: String): String? = null
                override val body: InputStream = ByteArrayInputStream(ByteArray(0))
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

    /** A segment source that serves one small segment promptly. */
    private class GoodSource(private val payload: ByteArray) : PlaylistSegmentSource {
        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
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

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-playlist-stall-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = FakePlaylistHost()
        logLines.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun buildDownloader(source: PlaylistSegmentSource): PlaylistDownloader {
        val profile = DeviceProfile(DeviceTier.MID, 2_000)
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
            // A 300 ms threshold (the watchdog ticks every 1 s, so
            // each hung attempt is dropped at ~1 s) and instant
            // backoff keep the legs fast while exercising the real
            // watchdog path.
            stallWatchdogThresholdMs = 300,
            logDiagnostic = { tag, message -> logLines.add("$tag $message") },
            delayMs = {},
            random = { 0.0 },
        )
    }

    /** One unencrypted segment on a RUNNING row. */
    private suspend fun seedRow(maxRetries: Int = 1): DownloadEntity {
        val row = DownloadEntity(
            id = 1,
            url = "http://127.0.0.1/playlist.m3u8",
            fileName = "test.ts",
            partPath = File(tempDir, "1.part").absolutePath,
            status = DownloadStatus.RUNNING,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
            maxRetries = maxRetries,
        )
        dao.insertAll(
            listOf(
                PlaylistSegmentEntity(
                    downloadId = 1,
                    segmentIndex = 0,
                    url = "http://127.0.0.1/seg0.ts",
                    byteRange = null,
                    keyRef = null,
                    tempFile = File(tempDir, "seg0.tmp").absolutePath,
                    state = SegmentState.PENDING,
                ),
            ),
        )
        return row
    }

    @Test
    fun `hung segment open is watchdog-cancelled and the run fails with a reason instead of stalling`() = runBlocking {
        val source = HangingOpenSource()
        val downloader = buildDownloader(source)
        val row = seedRow(maxRetries = 1)
        val startedAt = System.currentTimeMillis()
        // Before the fix this run never returned: the open blocked
        // forever and no watchdog existed to cancel it. The
        // withTimeout alone would fail the leg; the elapsed bound
        // below states the requirement explicitly.
        val outcome = withTimeout(30_000) { downloader.run(row) }
        val elapsedMs = System.currentTimeMillis() - startedAt
        assertTrue(
            "a hung open must end as EpisodeExhausted, got $outcome",
            outcome is PlaylistOutcome.EpisodeExhausted,
        )
        assertTrue(
            "the exhaustion must carry a reason, got $outcome",
            (outcome as PlaylistOutcome.EpisodeExhausted).reason.isNotBlank(),
        )
        assertTrue("the run must end bounded, took ${elapsedMs}ms", elapsedMs < 15_000)
        assertTrue(
            "both attempts must have run and been cancelled, got ${source.openAttempts.get()}",
            source.openAttempts.get() == 2,
        )
        val stalls = logLines.count { it.contains("Playlist stall") }
        assertTrue(
            "the watchdog must fire at least twice (it re-arms after every fire), got $stalls in $logLines",
            stalls >= 2,
        )
        assertTrue(
            "the retry must be logged, got $logLines",
            logLines.any { it.contains("Playlist segment retry") },
        )
        assertTrue(
            "the exhaustion must be logged, got $logLines",
            logLines.any { it.contains("Playlist segment exhausted") },
        )
        assertTrue(
            "a hung open never returns, so no open line may appear, got $logLines",
            logLines.none { it.contains("Playlist segment open") },
        )
    }

    @Test
    fun `429 on every segment open logs retries and fails instead of sitting RUNNING`() = runBlocking {
        val source = RateLimitedSource()
        val downloader = buildDownloader(source)
        val row = seedRow(maxRetries = 1)
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue(
            "a 429 loop must end as EpisodeExhausted, got $outcome",
            outcome is PlaylistOutcome.EpisodeExhausted,
        )
        assertEquals(
            "RATE_LIMITED",
            (outcome as PlaylistOutcome.EpisodeExhausted).reason,
        )
        assertTrue(
            "both attempts must have run, got ${source.openAttempts.get()}",
            source.openAttempts.get() == 2,
        )
        assertTrue(
            "the 429 retries must be logged, got $logLines",
            logLines.any { it.contains("Playlist segment retry") && it.contains("status=429") },
        )
        assertEquals(
            "the open must be logged once per attempt, got $logLines",
            2,
            logLines.count { it.contains("Playlist segment open") && it.contains("status=429") },
        )
    }

    @Test
    fun `healthy segments still complete and log their opens`() = runBlocking {
        val payload = "hello-neodm".toByteArray()
        val source = GoodSource(payload)
        val downloader = buildDownloader(source)
        val row = seedRow(maxRetries = 1)
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue(
            "a healthy run must complete, got $outcome",
            outcome is PlaylistOutcome.AllDone,
        )
        assertTrue(
            "the open must be logged, got $logLines",
            logLines.any { it.contains("Playlist segment open id=1 seg=0 status=200") },
        )
        assertEquals(
            "the joined .part must hold the segment bytes",
            payload.size.toLong(),
            File(row.partPath).length(),
        )
    }
}
