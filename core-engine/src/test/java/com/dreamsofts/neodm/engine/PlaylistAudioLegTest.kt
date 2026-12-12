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
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Source
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B8 (CP-AUDIO, P0-ENG-3): the playlist A/V split — separate audio
 * is a second leg, never bytes inside the video file.
 *
 * Before this batch, `VsWiring` concatenated video + audio segments
 * into ONE flat list and `joinSegments` wrote both into a single
 * `.part`: for fMP4 two `moov` boxes at the head of one file, audio
 * silently lost (best case video-only, worst case a malformed file
 * published as-is). The downloader now joins the video leg into the
 * `.part` and the audio leg into `<part>.audio`, then muxes the pair
 * with `RemuxStep.remuxPair` — the same function the
 * direct-download A/V split uses. The video-only path is the control
 * leg: its join must stay byte-identical to the old flat join.
 *
 * Hermetic (the `PlaylistStallTest` pattern): a per-URL map source,
 * an in-memory DAO, and a recording `RemuxStep` — the real
 * `MediaExtractor` is a stub on the JVM, so the published-MP4
 * track check is phone proof (see the proof note); what the JVM
 * proves deterministically is the split itself: two correct legs,
 * the pair entry point taken, and the pending-leg signal on refusal.
 */
class PlaylistAudioLegTest {

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: FakePlaylistHost
    private val logLines = ConcurrentLinkedQueue<String>()

    /** The host side of the playlist seam (same shape as PlaylistStallTest's). */
    private class FakePlaylistHost : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false

        override fun throttled(source: Source, downloadId: Long): okio.BufferedSource = source.buffer()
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

    /** A segment source that serves one canned payload per URL (404 for the rest). */
    private class MapSource(private val bodies: Map<String, ByteArray>) : PlaylistSegmentSource {
        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            val bytes = bodies[url] ?: throw java.io.IOException("unexpected URL $url")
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

    /** Records which remux entry point the downloader takes, and answers canned. */
    private class RecordingRemuxStep(
        private val result: RemuxResult = RemuxResult.Remuxed,
    ) : RemuxStep({ Long.MAX_VALUE }) {
        var remuxCalls: Int = 0
        var remuxPairCalls: Int = 0
        var pairVideo: File? = null
        var pairAudio: File? = null

        override fun remux(partFile: File): RemuxResult {
            remuxCalls++
            return result
        }

        override fun remuxPair(videoFile: File, audioFile: File): RemuxResult {
            remuxPairCalls++
            pairVideo = videoFile
            pairAudio = audioFile
            return result
        }
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-playlist-audio-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = FakePlaylistHost()
        logLines.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun buildDownloader(source: PlaylistSegmentSource, remux: RemuxStep?): PlaylistDownloader {
        val profile = DeviceProfile(DeviceTier.MID, 2_000)
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
            remuxStep = remux,
            stallWatchdogThresholdMs = 300,
            logDiagnostic = { tag, message -> logLines.add("$tag $message") },
            delayMs = {},
            random = { 0.0 },
        )
    }

    private fun row(): DownloadEntity = DownloadEntity(
        id = 1,
        url = "http://127.0.0.1/master.m3u8",
        fileName = "test.mp4",
        partPath = File(tempDir, "1.part").absolutePath,
        status = DownloadStatus.RUNNING,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L,
        maxRetries = 1,
    )

    private fun segment(
        index: Int,
        url: String,
        initUrl: String? = null,
    ) = PlaylistSegmentEntity(
        downloadId = 1,
        segmentIndex = index,
        url = url,
        byteRange = null,
        keyRef = null,
        initSegmentRef = initUrl?.let { PlaylistSegmentCodec.encodeInit(it, null) },
        tempFile = File(tempDir, "seg$index.tmp").absolutePath,
        state = SegmentState.PENDING,
    )

    /** Video init + 2 video segments + audio init + 2 audio segments (the map's guard shape). */
    private suspend fun seedAvRow(): DownloadEntity {
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(
                    PlaylistSegmentCodec.audioSegmentIndex(0),
                    "http://127.0.0.1/a0.m4s",
                    "http://127.0.0.1/ainit.mp4",
                ),
                segment(
                    PlaylistSegmentCodec.audioSegmentIndex(1),
                    "http://127.0.0.1/a1.m4s",
                    "http://127.0.0.1/ainit.mp4",
                ),
            ),
        )
        return row()
    }

    private fun avBodies() = mapOf(
        "http://127.0.0.1/vinit.mp4" to "V-INIT".toByteArray(),
        "http://127.0.0.1/v0.m4s" to "V0".toByteArray(),
        "http://127.0.0.1/v1.m4s" to "V1".toByteArray(),
        "http://127.0.0.1/ainit.mp4" to "A-INIT".toByteArray(),
        "http://127.0.0.1/a0.m4s" to "A0".toByteArray(),
        "http://127.0.0.1/a1.m4s" to "A1".toByteArray(),
    )

    @Test
    fun `separate audio joins into its own leg and the pair is muxed`() = runBlocking {
        val remux = RecordingRemuxStep()
        val downloader = buildDownloader(MapSource(avBodies()), remux)
        val row = seedAvRow()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        val done = outcome as PlaylistOutcome.AllDone
        assertTrue("the pair must mux, got $done", done.remuxed)
        assertFalse("no audio leg may pend after a muxed pair", done.audioLegPending)
        // The video leg holds ONLY video bytes (the old flat join
        // would have the audio bytes trailing here).
        assertEquals("V-INITV0V1", File(row.partPath).readText())
        // The pair entry point — never the single-file remux — with
        // the two legs as its arguments.
        assertEquals("the single-file remux must not run for an A/V download", 0, remux.remuxCalls)
        assertEquals(1, remux.remuxPairCalls)
        assertEquals(File(row.partPath), remux.pairVideo)
        assertEquals(File(ResumeStore.audioLegPath(row.partPath)), remux.pairAudio)
        // A muxed audio leg is inside the MP4 now — the sidecar is deleted.
        assertFalse(
            "the audio leg must be deleted after a successful pair mux",
            File(ResumeStore.audioLegPath(row.partPath)).exists(),
        )
    }

    @Test
    fun `video-only playlist joins byte-identically through the single remux`() = runBlocking {
        val remux = RecordingRemuxStep()
        val downloader = buildDownloader(MapSource(avBodies()), remux)
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "http://127.0.0.1/vinit.mp4"),
            ),
        )
        val row = row()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        val done = outcome as PlaylistOutcome.AllDone
        assertTrue("the video-only join must remux, got $done", done.remuxed)
        assertFalse(done.audioLegPending)
        // Byte-identical to the old flat join: init first, then the
        // segment temps in index order, in the same file.
        assertEquals("V-INITV0V1", File(row.partPath).readText())
        assertFalse(
            "no audio leg file may exist for a video-only download",
            File(ResumeStore.audioLegPath(row.partPath)).exists(),
        )
        assertEquals(1, remux.remuxCalls)
        assertEquals("the pair entry point must not run without audio", 0, remux.remuxPairCalls)
    }

    @Test
    fun `pair refusal keeps both legs and reports the audio leg pending`() = runBlocking {
        val remux = RecordingRemuxStep(
            RemuxResult.KeptOriginal("CODEC_NOT_HELD: audio/opus"),
        )
        val downloader = buildDownloader(MapSource(avBodies()), remux)
        val row = seedAvRow()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        val done = outcome as PlaylistOutcome.AllDone
        assertFalse("a refused pair is not remuxed", done.remuxed)
        assertEquals("CODEC_NOT_HELD: audio/opus", done.remuxReason)
        assertTrue("the refused pair must report the audio leg pending", done.audioLegPending)
        // Both legs stay on disk for the FFmpeg pass — the video leg
        // publishes as-is and the audio leg is never dropped.
        assertEquals("V-INITV0V1", File(row.partPath).readText())
        assertEquals("A-INITA0A1", File(ResumeStore.audioLegPath(row.partPath)).readText())
        assertEquals(1, remux.remuxPairCalls)
    }

    @Test
    fun `pair needs-space pauses instead of failing`() = runBlocking {
        val remux = RecordingRemuxStep(RemuxResult.NeedsSpace)
        val downloader = buildDownloader(MapSource(avBodies()), remux)
        val row = seedAvRow()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must pause, got $outcome", outcome is PlaylistOutcome.Paused)
        assertEquals("OUT_OF_SPACE", (outcome as PlaylistOutcome.Paused).reason)
        assertEquals(1, remux.remuxPairCalls)
    }

    @Test
    fun `audio init fetch failure fails the run honestly instead of shipping video-only`() = runBlocking {
        // The audio init URL is missing from the map: the audio leg
        // cannot be joined, so the download fails with a reason —
        // never a silent video-only file for a variant picked WITH audio.
        val bodies = avBodies() - "http://127.0.0.1/ainit.mp4"
        val remux = RecordingRemuxStep()
        val downloader = buildDownloader(MapSource(bodies), remux)
        val row = seedAvRow()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must fail, got $outcome", outcome is PlaylistOutcome.Failed)
        assertEquals("INIT_FETCH_FAILED", (outcome as PlaylistOutcome.Failed).reason)
        assertEquals("the pair must never be attempted without its audio init", 0, remux.remuxPairCalls)
        // The video leg joined first, untouched by the audio failure.
        assertEquals("V-INITV0V1", File(row.partPath).readText())
    }
}
