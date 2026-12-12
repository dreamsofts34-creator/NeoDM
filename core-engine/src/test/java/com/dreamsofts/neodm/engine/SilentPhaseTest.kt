package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B16 (CP-ENG-3): the long phases run silently.
 *
 * Before this batch the audio leg, the publish copy, the remux and
 * the join each ran a blocking loop with no Progress emit (and the
 * remux/join had no pause check inside the loop), so the row sat
 * frozen at 100% / 0.0 MB/s for seconds-to-minutes — the same
 * silent-progress class as the build-14 skip bug, on four other
 * legs. Each leg below pins one phase: Progress arrives during the
 * phase, `downloadedBytes` never regresses, and a pause tapped
 * mid-phase lands inside the phase instead of after it.
 *
 * Two honest limits (see the proof note §6): the real remux loop is
 * not JVM-exercisable — `MediaExtractor.setDataSource` throws on the
 * JVM stub, so the real step degrades to `KeptOriginal` before any
 * sample is copied — so the remux legs prove the downloader's
 * outcome mapping + promptness through a fake step that honours the
 * same pause/cancel hooks, and the direct-path (publishStep) remux
 * pause arms are compile-verified only. The audio-leg and publish
 * legs run against the real engine + harness.
 */
class SilentPhaseTest {

    private val MiB = 1024L * 1024L

    // ---- engine-level legs (audio + publish) ----

    private var kit: EngineTestKit? = null
    private var server: ScenarioServer? = null
    private var slowPublishedDir: File? = null

    // ---- hermetic downloader legs (remux + join) ----

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: RecordingPlaylistHost

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-silent-phase-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = RecordingPlaylistHost()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
        slowPublishedDir?.deleteRecursively()
        slowPublishedDir = null
        tempDir.deleteRecursively()
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private fun buildKit(publisherOverride: Publisher? = null) {
        val s = FakeHarness(1 * MiB)
        s.reset()
        server = s
        kit = EngineTestKit(s, publisherOverride = publisherOverride)
    }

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
     * Seeds a PAUSED A/V-split row whose video leg is already
     * complete (1 MiB, segment DONE) and whose audio leg is yet to
     * run — so the resume goes straight to the audio leg, and every
     * Progress tick after the resume rides that leg (the publish
     * behind it copies through the fast fake, far below one tick).
     * The audio leg's scenario is `slow` (ranged, throttled at
     * 256 KiB/s): a 1 MiB leg takes ~4 s, ~7 ticks at the 500 ms
     * MID interval.
     */
    private suspend fun seedSplitRow(
        videoBytes: Long,
        audioBytes: Long,
        audioScenario: String = "slow",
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
    fun `audio leg emits Progress ticks while it runs and never regresses downloadedBytes`() = runBlocking {
        buildKit()
        val id = seedSplitRow(videoBytes = MiB, audioBytes = 0, audioScenario = "slow")
        val events = Collections.synchronizedList(mutableListOf<Pair<Long, DownloadEvent>>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { events.add(System.currentTimeMillis() to it) }
        }
        // The audio position is visible in the row's avAudioFinished
        // checkpoints (persisted every 1 MiB / 1 s) — poll it while
        // the leg runs: at least one sample must catch the leg
        // mid-flight (0 < finished < total).
        val audioSamples = Collections.synchronizedList(mutableListOf<Pair<Long, Long>>())
        val pollJob = launch(start = CoroutineStart.UNDISPATCHED) {
            while (isActive) {
                k().repository.get(id)?.let {
                    audioSamples.add(System.currentTimeMillis() to it.avAudioFinished)
                }
                delay(100)
            }
        }
        try {
            k().engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED)
        } finally {
            pollJob.cancel()
            collectJob.cancel()
        }
        val progress = events.mapNotNull { (_, e) -> e as? DownloadEvent.Progress }
        val audioTicks = events.mapNotNull { (at, e) ->
            val p = e as? DownloadEvent.Progress
            if (p != null && p.downloadedBytes == MiB && p.bytesPerSecond > 0) at to p else null
        }
        assertTrue(
            "the audio leg must tick Progress, got ${audioTicks.size} full-bar ticks in ${progress.size} Progress events",
            audioTicks.size >= 3,
        )
        val spanMs = audioTicks.last().first - audioTicks.first().first
        assertTrue(
            "the audio ticks must span the leg (>= 1000 ms), got $spanMs ms",
            spanMs >= 1000,
        )
        val bytes = progress.map { it.downloadedBytes }
        assertTrue(
            "downloadedBytes must never regress, got $bytes",
            bytes.zipWithNext().all { (a, b) -> b >= a },
        )
        assertTrue(
            "downloadedBytes must never exceed the total, got $bytes",
            bytes.all { it <= MiB },
        )
        assertTrue(
            "the audio position must be visible mid-leg (a sample with 0 < finished < total)",
            audioSamples.any { (_, finished) -> finished in 1 until MiB },
        )
        val row = k().repository.get(id)!!
        assertEquals(MiB, row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertEquals(MiB, row.avAudioFinished)
        // The fake bytes are not real media: the JVM remux degrades
        // to its honest fallback — both legs kept, flagged for the
        // FFmpeg pass (the AvLegTest contract).
        assertTrue(row.conversionNeeded)
        assertTrue(row.ffmpegConcatRequired)
    }

    @Test
    fun `publish emits Progress ticks during a slow copy and completes with the right hash and URI`() = runBlocking {
        val slowDir = Files.createTempDirectory("neodm-slow-publish").toFile()
        slowPublishedDir = slowDir
        val slowPublisher = SlowPublisher(slowDir)
        buildKit(publisherOverride = slowPublisher)
        k().engine.awaitReady()
        val total = srv().fileSize()
        val id = k().repository.insert(
            DownloadEntity(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                partPath = "",
                totalBytes = total,
                downloadedBytes = 0,
                status = DownloadStatus.PAUSED,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        // Gate fix 2026-12-12: the row was inserted with partPath=""
        // and no part file — the resume failed at once with
        // PART_OPEN_FAILED (downloaded 0, publish never started).
        // The video leg needs a real part file to write into, exactly
        // as seedSplitRow provides: create it and point the row at
        // it before resuming.
        val partFile = File(k().partDir, "$id.part")
        partFile.writeBytes(ByteArray(0))
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        k().repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = 0,
                state = SegmentState.PENDING,
            ),
        )
        val events = Collections.synchronizedList(mutableListOf<Pair<Long, DownloadEvent>>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { events.add(System.currentTimeMillis() to it) }
        }
        try {
            k().engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED)
        } finally {
            collectJob.cancel()
        }
        val progress = events.mapNotNull { (_, e) -> e as? DownloadEvent.Progress }
        val publishTicks = events.mapNotNull { (at, e) ->
            val p = e as? DownloadEvent.Progress
            if (p != null && p.downloadedBytes == total && p.bytesPerSecond > 0) at to p else null
        }
        // The 1 MiB video leg downloads in milliseconds on localhost
        // — far below one 500 ms tick — so a multi-second span of
        // full-bar ticks can only be the ~2.4 s publish.
        assertTrue(
            "the publish must tick Progress, got ${publishTicks.size} full-bar ticks in ${progress.size} Progress events",
            publishTicks.size >= 2,
        )
        val spanMs = publishTicks.last().first - publishTicks.first().first
        assertTrue(
            "the publish ticks must span the copy (>= 1000 ms), got $spanMs ms",
            spanMs >= 1000,
        )
        val bytes = progress.map { it.downloadedBytes }
        assertTrue(
            "downloadedBytes must never regress, got $bytes",
            bytes.zipWithNext().all { (a, b) -> b >= a },
        )
        assertTrue(
            "the slow publisher must have reported its copy, got ${slowPublisher.progressReports.size} reports",
            slowPublisher.progressReports.size >= 8,
        )
        assertEquals(total, slowPublisher.progressReports.last().first)
        val row = k().repository.get(id)!!
        assertEquals(total, row.downloadedBytes)
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertTrue("COMPLETED must carry a URI", row.publishedUri != null)
        val published = File(slowDir, "file.bin")
        assertTrue("the published file must exist", published.exists())
        assertArrayEquals(FakeHarness.deterministicBytes(total, 1), published.readBytes())
    }

    // ---- the publish-copy hook, pure ----

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `copyWithHashes reports copied bytes at 1 MiB boundaries without changing the copy`() {
        val bytes = ByteArray((3 * MiB).toInt()) { i -> (i and 0xFF).toByte() }
        val reports = Collections.synchronizedList(mutableListOf<Long>())
        val pool = BufferPool(bufferSizeBytes = 8 * 1024, maxPooled = 4)
        val out = ByteArrayOutputStream()
        val hashes = PublishStream.copyWithHashes(
            ByteArrayInputStream(bytes), out, bytes.size.toLong(), null, pool,
            onProgress = { copied -> reports.add(copied) },
        )
        assertEquals(
            "the hook fires at each 1 MiB boundary, including the final total",
            listOf(MiB, 2 * MiB, 3 * MiB),
            reports,
        )
        assertEquals(sha256(bytes), hashes.actualHash)
        assertArrayEquals(bytes, out.toByteArray())
    }

    // ---- hermetic downloader legs (remux + join) ----

    /** The host side of the playlist seam: records every emit, both suspend and non-suspend. */
    private class RecordingPlaylistHost : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false

        /**
         * When set, the pause also fires once this predicate holds —
         * the join-pause leg's part-length flip (the `.part` length
         * crossing 1 MiB into a segment copy).
         */
        @Volatile var pauseWhen: (() -> Boolean)? = null

        val emitEvents = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val progressNowEvents = Collections.synchronizedList(mutableListOf<DownloadEvent.Progress>())

        override fun throttled(source: Source, downloadId: Long): okio.BufferedSource = source.buffer()
        override suspend fun headersFor(row: DownloadEntity): Map<String, String> = emptyMap()
        override fun isPaused(downloadId: Long): Boolean = paused || pauseWhen?.invoke() == true
        override fun isCancelled(downloadId: Long): Boolean = cancelled
        override fun isNetworkWait(downloadId: Long): Boolean = false
        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? = null
        override fun noteBytes(downloadId: Long) {}
        override suspend fun emit(downloadId: Long, event: DownloadEvent) {
            emitEvents.add(event)
        }

        override fun emitProgressNow(downloadId: Long, event: DownloadEvent.Progress) {
            progressNowEvents.add(event)
        }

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

    /**
     * A remux step that loops in small chunks, honouring the same
     * pause/cancel hooks the real step reads (passed to the super
     * constructor exactly as the engine passes them) and reporting
     * progress per chunk — the real step's loop is not
     * JVM-exercisable (MediaExtractor is a stub), so this fake is
     * the promptness + mapping proof: it proves the downloader
     * wires the hooks, maps the outcomes, and emits the progress.
     * The chunk delay is a real Thread.sleep: `remux` is blocking,
     * like the real step.
     */
    private class ChunkedRemuxStep(
        private val pauseFlag: () -> Boolean,
        private val cancelFlag: () -> Boolean,
        private val chunks: Int = 100,
        private val chunkDelayMs: Long = 20,
        private val chunkBytes: Long = 1024 * 1024,
    ) : RemuxStep({ Long.MAX_VALUE }, isPaused = pauseFlag, isCancelled = cancelFlag) {
        override fun remux(partFile: File): RemuxResult {
            var copied = 0L
            repeat(chunks) {
                if (cancelFlag()) return RemuxResult.Cancelled
                if (pauseFlag()) return RemuxResult.Paused
                Thread.sleep(chunkDelayMs)
                copied += chunkBytes
                onProgress?.invoke(copied)
            }
            return RemuxResult.Remuxed
        }

        override fun remuxPair(videoFile: File, audioFile: File): RemuxResult = remux(videoFile)
    }

    /** A remux step that answers one canned result without doing anything. */
    private class CannedRemuxStep(private val result: RemuxResult) : RemuxStep({ Long.MAX_VALUE }) {
        var remuxCalls: Int = 0
        var remuxPairCalls: Int = 0
        override fun remux(partFile: File): RemuxResult {
            remuxCalls++
            return result
        }

        override fun remuxPair(videoFile: File, audioFile: File): RemuxResult {
            remuxPairCalls++
            return result
        }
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
            // The join copies megabytes: the 300 ms stall threshold
            // the other playlist tests use would be a flake here.
            stallWatchdogThresholdMs = 30_000,
            logDiagnostic = { _, _ -> },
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
        tempName: String,
        state: SegmentState,
        initUrl: String? = null,
    ) = PlaylistSegmentEntity(
        downloadId = 1,
        segmentIndex = index,
        url = url,
        byteRange = null,
        keyRef = null,
        initSegmentRef = initUrl?.let { PlaylistSegmentCodec.encodeInit(it, null) },
        tempFile = File(tempDir, tempName).absolutePath,
        state = state,
    )

    private fun smallBodies() = mapOf(
        "http://127.0.0.1/vinit.mp4" to "V-INIT".toByteArray(),
        "http://127.0.0.1/v0.m4s" to "V0".toByteArray(),
        "http://127.0.0.1/v1.m4s" to "V1".toByteArray(),
        "http://127.0.0.1/v2.m4s" to "V2".toByteArray(),
    )

    /** Two small video segments, already DONE — the run goes straight to the join + remux. */
    private suspend fun seedDoneVideoRow(): DownloadEntity {
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "seg0.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "seg1.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
            ),
        )
        File(tempDir, "seg0.tmp").writeBytes("V0".toByteArray())
        File(tempDir, "seg1.tmp").writeBytes("V1".toByteArray())
        return row()
    }

    @Test
    fun `remux pause mid-way pauses promptly and leaves the part intact`() = runBlocking {
        val remux = ChunkedRemuxStep(pauseFlag = { host.paused }, cancelFlag = { host.cancelled })
        val downloader = buildDownloader(MapSource(smallBodies()), remux)
        val row = seedDoneVideoRow()
        // Gate fix 2026-12-12: the flip must run on a real background
        // thread, not the runBlocking scope. The remux blocks the
        // runBlocking thread with Thread.sleep (like the real step),
        // so a flip launched in that scope starves — its delay(100)
        // only fires after the run returns AllDone. On
        // Dispatchers.Default the flip lands at ~100 ms while the
        // remux is still mid-chunks, exactly as a UI-thread pause
        // lands while the production worker is blocked in the remux.
        val flip = launch(Dispatchers.Default) {
            delay(100)
            host.paused = true
        }
        val startMs = System.currentTimeMillis()
        val outcome = withTimeout(30_000) { downloader.run(row) }
        val elapsedMs = System.currentTimeMillis() - startMs
        flip.cancel()
        assertTrue("the run must pause, got $outcome", outcome is PlaylistOutcome.Paused)
        // The uninterrupted fake takes 100 chunks x 20 ms = 2 s; a
        // pause flipped at ~100 ms must land well inside that.
        assertTrue(
            "the pause must land promptly (the remux takes 2 s uninterrupted), took $elapsedMs ms",
            elapsedMs < 1000,
        )
        assertEquals(
            "the part must be intact after a mid-remux pause",
            "V-INITV0V1",
            File(row.partPath).readText(),
        )
        assertTrue(
            "the segments must stay DONE for the resume",
            dao.getSegments(1).all { it.state == SegmentState.DONE },
        )
        // Resume re-runs the join + remux idempotently: the same
        // bytes, now with a remux that completes.
        host.paused = false
        val resumed = buildDownloader(MapSource(smallBodies()), CannedRemuxStep(RemuxResult.Remuxed))
        val resumeOutcome = withTimeout(30_000) { resumed.run(row) }
        assertTrue("the resume must complete, got $resumeOutcome", resumeOutcome is PlaylistOutcome.AllDone)
        assertTrue((resumeOutcome as PlaylistOutcome.AllDone).remuxed)
        assertEquals("V-INITV0V1", File(row.partPath).readText())
    }

    @Test
    fun `remux cancel mid-way cancels promptly`() = runBlocking {
        val remux = ChunkedRemuxStep(pauseFlag = { host.paused }, cancelFlag = { host.cancelled })
        val downloader = buildDownloader(MapSource(smallBodies()), remux)
        val row = seedDoneVideoRow()
        // Gate fix 2026-12-12: same starved-flip as the pause leg —
        // the remux blocks the runBlocking thread, so the flip must
        // run on Dispatchers.Default to land mid-remux.
        val flip = launch(Dispatchers.Default) {
            delay(100)
            host.cancelled = true
        }
        val startMs = System.currentTimeMillis()
        val outcome = withTimeout(30_000) { downloader.run(row) }
        val elapsedMs = System.currentTimeMillis() - startMs
        flip.cancel()
        assertTrue("the run must cancel, got $outcome", outcome is PlaylistOutcome.Cancelled)
        assertTrue(
            "the cancel must land promptly (the remux takes 2 s uninterrupted), took $elapsedMs ms",
            elapsedMs < 1000,
        )
        assertEquals(
            "the part must be intact after a mid-remux cancel",
            "V-INITV0V1",
            File(row.partPath).readText(),
        )
    }

    @Test
    fun `remux progress ticks arrive during a slow remux`() = runBlocking {
        // No pause: the fake runs its full 2 s, reporting 1 MiB per
        // chunk — the downloader's emitter tick-throttles those at
        // the 500 ms MID interval, so ~3-4 ticks must arrive via the
        // non-suspending emit.
        val remux = ChunkedRemuxStep(pauseFlag = { false }, cancelFlag = { false })
        val downloader = buildDownloader(MapSource(smallBodies()), remux)
        val row = seedDoneVideoRow()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertTrue((outcome as PlaylistOutcome.AllDone).remuxed)
        assertTrue(
            "remux Progress ticks must arrive, got ${host.progressNowEvents.size}",
            host.progressNowEvents.size >= 2,
        )
        // The remux adds no new download bytes: every tick carries
        // the DONE sum (2 + 2), no total, the segment count — and a
        // live copy rate.
        assertTrue(
            "every remux tick must carry the DONE sum, got ${host.progressNowEvents.map { it.downloadedBytes }}",
            host.progressNowEvents.all { it.downloadedBytes == 4L },
        )
        assertTrue(
            "every remux tick must carry no total",
            host.progressNowEvents.all { it.totalBytes == null },
        )
        assertTrue(
            "every remux tick must carry the segment count",
            host.progressNowEvents.all { it.segmentCount == 2 },
        )
        assertTrue(
            "every remux tick must carry a live rate",
            host.progressNowEvents.all { it.bytesPerSecond > 0 },
        )
        // The join's own emits ride the suspending emit, not the
        // non-suspending one — exactly one per segment.
        val joinTicks = host.emitEvents.filterIsInstance<DownloadEvent.Progress>()
        assertEquals("the join must emit once per segment", 2, joinTicks.size)
    }

    @Test
    fun `canned Paused and Cancelled remux results map to Paused and Cancelled outcomes`() = runBlocking {
        val row = seedDoneVideoRow()
        val pausedStep = CannedRemuxStep(RemuxResult.Paused)
        val pausedRun = buildDownloader(MapSource(smallBodies()), pausedStep)
        val pausedOutcome = withTimeout(30_000) { pausedRun.run(row) }
        assertTrue("a Paused remux must pause the run, got $pausedOutcome", pausedOutcome is PlaylistOutcome.Paused)
        assertEquals(1, pausedStep.remuxCalls)
        assertEquals("the part must be intact after a Paused remux", "V-INITV0V1", File(row.partPath).readText())

        val cancelledStep = CannedRemuxStep(RemuxResult.Cancelled)
        val cancelledRun = buildDownloader(MapSource(smallBodies()), cancelledStep)
        val cancelledOutcome = withTimeout(30_000) { cancelledRun.run(row) }
        assertTrue("a Cancelled remux must cancel the run, got $cancelledOutcome", cancelledOutcome is PlaylistOutcome.Cancelled)
        assertEquals(1, cancelledStep.remuxCalls)
        assertEquals("the part must be intact after a Cancelled remux", "V-INITV0V1", File(row.partPath).readText())
    }

    @Test
    fun `join pause mid-segment pauses promptly and leaves the segments DONE for resume`() = runBlocking {
        // Two 4 MiB segments (64 chunks each at the 64 KiB MID
        // buffer): the pause flips once the `.part` holds the init
        // + 1 MiB of segment 0 — inside the copy, never at a
        // loop head.
        val seg0 = ByteArray((4 * MiB).toInt()) { i -> (i and 0xFF).toByte() }
        val seg1 = ByteArray((4 * MiB).toInt()) { i -> ((i + 1) and 0xFF).toByte() }
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "seg0.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "seg1.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
            ),
        )
        File(tempDir, "seg0.tmp").writeBytes(seg0)
        File(tempDir, "seg1.tmp").writeBytes(seg1)
        val row = row()
        host.pauseWhen = { File(row.partPath).length() >= 6 + MiB }
        val downloader = buildDownloader(MapSource(smallBodies()), CannedRemuxStep(RemuxResult.Remuxed))

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must pause, got $outcome", outcome is PlaylistOutcome.Paused)
        val partLength = File(row.partPath).length()
        assertTrue(
            "the part must hold more than the init (the copy started), got $partLength bytes",
            partLength > 6,
        )
        assertTrue(
            "the part must hold less than segment 0 complete (the pause landed mid-copy), got $partLength bytes",
            partLength < 6 + 4 * MiB,
        )
        assertTrue(
            "the segments must stay DONE for the resume",
            dao.getSegments(1).all { it.state == SegmentState.DONE },
        )
        // Resume re-joins from scratch (fresh file per join) and
        // completes with the exact bytes.
        host.pauseWhen = null
        val resumed = buildDownloader(MapSource(smallBodies()), CannedRemuxStep(RemuxResult.Remuxed))
        val resumeOutcome = withTimeout(30_000) { resumed.run(row) }
        assertTrue("the resume must complete, got $resumeOutcome", resumeOutcome is PlaylistOutcome.AllDone)
        val expected = "V-INIT".toByteArray() + seg0 + seg1
        assertArrayEquals(expected, File(row.partPath).readBytes())
    }

    @Test
    fun `join emits one Progress event per copied segment with the DONE sum`() = runBlocking {
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "seg0.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "seg1.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
                segment(2, "http://127.0.0.1/v2.m4s", "seg2.tmp", SegmentState.DONE, "http://127.0.0.1/vinit.mp4"),
            ),
        )
        File(tempDir, "seg0.tmp").writeBytes("V0".toByteArray())
        File(tempDir, "seg1.tmp").writeBytes("V1".toByteArray())
        File(tempDir, "seg2.tmp").writeBytes("V2".toByteArray())
        val row = row()
        val downloader = buildDownloader(MapSource(smallBodies()), CannedRemuxStep(RemuxResult.Remuxed))

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        // The segments were already DONE, so the segment phase emits
        // nothing — every Progress event here is a join emit, one
        // per copied segment.
        val joinTicks = host.emitEvents.filterIsInstance<DownloadEvent.Progress>()
        assertEquals("the join must emit once per segment", 3, joinTicks.size)
        // The join re-lays bytes that are already counted: the DONE
        // sum (2 + 2 + 2), never the join output size, no total, the
        // segment count — and a live copy rate.
        assertTrue(
            "every join tick must carry the DONE sum, got ${joinTicks.map { it.downloadedBytes }}",
            joinTicks.all { it.downloadedBytes == 6L },
        )
        assertTrue("every join tick must carry no total", joinTicks.all { it.totalBytes == null })
        assertTrue(
            "every join tick must carry the segment count",
            joinTicks.all { it.segmentCount == 3 },
        )
        assertTrue(
            "every join tick must carry a live rate",
            joinTicks.all { it.bytesPerSecond > 0 },
        )
        assertEquals(
            "the join must still produce the exact bytes",
            "V-INITV0V1V2",
            File(row.partPath).readText(),
        )
        assertEquals(
            "exactly one Remuxing event must precede the remux",
            1,
            host.emitEvents.filterIsInstance<DownloadEvent.Remuxing>().size,
        )
    }

    /**
     * B16 (CP-ENG-3, P2-ENG-2): a publisher whose copy is slow on
     * purpose — 64 KiB chunks with a real 150 ms delay per chunk —
     * so a 1 MiB publish takes ~2.4 s and the engine's publish
     * Progress ticks have time to arrive mid-publish. The delay is
     * a real `delay`, never the kit's no-op `delayMs` recorder. The
     * copy is byte-exact and SHA-256s the stream (the real hash, so
     * COMPLETED still carries it); `onPendingEntry` is invoked
     * before the copy, like the real publisher; collision
     * resolution is delegated to a plain [FakePublisher]. The test
     * rows publish into the default folder, whose root is this dir.
     */
    private class SlowPublisher(
        private val publishedDir: File,
        private val chunkBytes: Int = 64 * 1024,
        private val delayPerChunkMs: Long = 150,
    ) : Publisher {
        private val delegate = FakePublisher(publishedDir)

        /** Every (copied, total) report, in order. */
        val progressReports = Collections.synchronizedList(mutableListOf<Pair<Long, Long?>>())

        override suspend fun publish(
            partFile: File,
            fileName: String,
            mimeType: String?,
            totalBytes: Long?,
            expectedHash: String?,
            onPendingEntry: (suspend (String) -> Unit)?,
            relativePath: String,
            onProgress: ((copiedBytes: Long, totalBytes: Long?) -> Unit)?,
        ): PublishResult {
            val folder = publishedDir.apply { mkdirs() }
            val finalName = delegate.resolveCollision(fileName, relativePath)
            val outFile = File(folder, finalName)
            val uri = outFile.toURI().toString()
            onPendingEntry?.invoke(uri)
            val md = MessageDigest.getInstance("SHA-256")
            val partialMd = MessageDigest.getInstance("SHA-256")
            var firstChunk: ByteArray? = null
            var lastChunk: ByteArray? = null
            var copied = 0L
            try {
                outFile.outputStream().use { out ->
                    partFile.inputStream().use { input ->
                        val buf = ByteArray(chunkBytes)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            // Truncate to totalBytes, like the real
                            // publisher (T044) — the test part is
                            // exactly totalBytes, so this never bites.
                            val take = if (totalBytes == null) read
                            else minOf(read.toLong(), totalBytes - copied).toInt().coerceAtLeast(0)
                            if (take == 0) break
                            md.update(buf, 0, take)
                            if (firstChunk == null) firstChunk = buf.copyOf(take)
                            lastChunk = buf.copyOf(take)
                            out.write(buf, 0, take)
                            copied += take
                            delay(delayPerChunkMs)
                            onProgress?.invoke(copied, totalBytes)
                            progressReports.add(copied to totalBytes)
                        }
                    }
                }
            } catch (e: PublishException) {
                outFile.delete()
                throw e
            } catch (_: Exception) {
                outFile.delete()
                throw PublishException("PUBLISH_FAILED")
            }
            val actualHash = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedHash != null && actualHash != expectedHash) {
                outFile.delete()
                throw PublishException("HASH_MISMATCH")
            }
            if (expectedHash == null && totalBytes != null && copied != totalBytes) {
                outFile.delete()
                throw PublishException("SIZE_MISMATCH")
            }
            val partialHash = if (copied == 0L) {
                ""
            } else {
                partialMd.update(firstChunk!!)
                partialMd.update(lastChunk!!)
                partialMd.digest().joinToString("") { "%02x".format(it) }
            }
            return PublishResult(uri, actualHash, finalName, partialHash)
        }

        override suspend fun deletePending(uri: String) = delegate.deletePending(uri)

        override suspend fun deleteByDisplayName(fileName: String, relativePath: String) =
            delegate.deleteByDisplayName(fileName, relativePath)

        override suspend fun resolveCollision(fileName: String, relativePath: String): String =
            delegate.resolveCollision(fileName, relativePath)
    }
}
