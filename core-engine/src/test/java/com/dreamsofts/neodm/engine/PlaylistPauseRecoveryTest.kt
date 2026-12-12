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
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B10 (CP-ENG-2) — playlist pause responsiveness, persisted progress,
 * and playlist-aware recovery.
 *
 * - P1-ENG-3: pause() never cancelled a playlist worker job, slept
 *   retry backoffs (up to 300 s) and host-gate waits in full, and
 *   could cancel only the latest of up to 8 parallel opens (the one
 *   `pendingCall` slot). The engine legs prove a pause during a 35 s
 *   backoff and a pause during 6 blocked opens both return promptly
 *   with every open cancelled and no zombie worker left; the
 *   hermetic leg proves a job-cancelled gate wait converts to Paused.
 * - P1-ENG-4: progress lived in memory only (`PlaylistProgress.
 *   writtenBytes`) and `row.downloadedBytes` stayed 0 for a playlist
 *   row's whole life. The hermetic leg proves DONE commits persist
 *   the exact DONE-byte sums; the engine leg proves the list shows
 *   them mid-run.
 * - P2-ENG-7 (Recovery legs live in [RecoveryTest]): a VERIFYING
 *   playlist row republishes from startup without a user tap.
 *
 * Hermetic legs drive [PlaylistDownloader] directly (the
 * [PlaylistStallTest] pattern); engine legs run the real engine over
 * the kit (the [PlaylistStateTest] / [PauseJoinHangTest] patterns).
 * The 35 s backoff leg needs a REAL delay, so it builds a second
 * engine with a recording + real `delayMs` (the [EngineTest]
 * direct-construction pattern) — the kit's engine records delays
 * instead of waiting and could never park a worker in a backoff.
 * The backoff is 35 s, not the map's 60 s: the 429 binds the same
 * `Retry-After` into the host gate, so a 60 s value would make the
 * resume leg wait out a ~58 s gate before fetching — the pause
 * proof needs a backoff far above the 9 s bound, and 35 s is.
 */
class PlaylistPauseRecoveryTest {

    // ---- Hermetic fixtures ----

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: B10FakeHost
    private val logLines = Collections.synchronizedList(mutableListOf<String>())

    /** The host side of the playlist seam: pausable, records persists, gates on demand. */
    private class B10FakeHost : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false

        /** Every persist call, in order — the exact DONE-byte sums. */
        val persists = Collections.synchronizedList(mutableListOf<Long>())

        /**
         * When set, [awaitHostGate] counts down [gateEntered] and
         * suspends in a REAL delay until the run's job is cancelled
         * (the B9 gate wait, hermetic shape). Null = no gate.
         */
        var gateDelayMs: Long? = null
        val gateEntered = CountDownLatch(1)

        override fun throttled(source: Source, downloadId: Long): BufferedSource = source.buffer()
        override suspend fun headersFor(row: DownloadEntity): Map<String, String> = emptyMap()
        override fun isPaused(downloadId: Long): Boolean = paused
        override fun isCancelled(downloadId: Long): Boolean = cancelled
        override fun isNetworkWait(downloadId: Long): Boolean = false
        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? = null
        override fun noteBytes(downloadId: Long) {}
        override suspend fun emit(downloadId: Long, event: DownloadEvent) {}
        override suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String) {}
        override suspend fun awaitHostGate(url: String) {
            val wait = gateDelayMs ?: return
            gateEntered.countDown()
            delay(wait)
        }

        override fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?) {}
        override suspend fun persistPlaylistProgress(downloadId: Long, downloadedBytes: Long) {
            persists.add(downloadedBytes)
        }
    }

    /** A segment source serving one payload per URL, promptly. */
    private class MapSource(private val bodies: Map<String, ByteArray>) : PlaylistSegmentSource {
        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            val bytes = bodies[url] ?: throw IOException("unexpected URL $url")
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
     * B21 early-termination source: segment 0 answers [terminalStatus]
     * once both siblings are blocked inside their opens; the siblings
     * then wait until their attempt cancel fires (or the coroutine
     * cancel lands). A supervisor that waits for siblings would park
     * this run for the full sibling delay.
     */
    private class EarlyTerminationSource(
        private val terminalStatus: Int,
    ) : PlaylistSegmentSource {
        val siblingsEntered = AtomicInteger(0)
        val siblingCancels = AtomicInteger(0)

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            if (url.endsWith("seg0.ts")) {
                withTimeout(30_000) {
                    while (siblingsEntered.get() < 2) delay(10)
                }
                return object : TransportConnection {
                    override val status: Int = terminalStatus
                    override fun header(name: String): String? = null
                    override val body: InputStream = ByteArrayInputStream(ByteArray(0))
                    override fun cancel() {}
                    override fun close() {}
                }
            }
            onAttemptStarted?.invoke(OpenAttemptHandle { siblingCancels.incrementAndGet() })
            siblingsEntered.incrementAndGet()
            // Blocked open: only the supervisor's early-termination
            // cancel (attempt cancel + job cancel) ends this promptly.
            delay(60_000)
            throw IOException("sibling open was not cancelled")
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? = null
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-playlist-b10-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = B10FakeHost()
        logLines.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun buildDownloader(
        source: PlaylistSegmentSource,
        stallWatchdogThresholdMs: Long = 300,
    ): PlaylistDownloader {
        val profile = DeviceProfile(DeviceTier.MID, 2_000)
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
            // Same fast shape as PlaylistStallTest: a 300 ms watchdog
            // threshold and instant backoff keep the legs fast while
            // exercising the real watchdog path.
            stallWatchdogThresholdMs = stallWatchdogThresholdMs,
            logDiagnostic = { tag, message -> logLines.add("$tag $message") },
            delayMs = {},
            random = { 0.0 },
        )
    }

    /** One RUNNING row with [count] PENDING segments. */
    private suspend fun seedRow(count: Int = 1, maxRetries: Int = 1): DownloadEntity {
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
            (0 until count).map { index ->
                PlaylistSegmentEntity(
                    downloadId = 1,
                    segmentIndex = index,
                    url = "http://127.0.0.1/seg$index.ts",
                    byteRange = null,
                    keyRef = null,
                    tempFile = File(tempDir, "seg$index.tmp").absolutePath,
                    state = SegmentState.PENDING,
                )
            },
        )
        return row
    }

    @Test
    fun `pause during a host-gate wait converts to Paused promptly instead of sleeping the wait out`() =
        runBlocking {
            host.gateDelayMs = 60_000
            val downloader = buildDownloader(MapSource(mapOf("http://127.0.0.1/seg0.ts" to "hello".toByteArray())))
            val row = seedRow(count = 1, maxRetries = 5)
            var outcome: PlaylistOutcome? = null
            val job = launch { outcome = downloader.run(row) }
            // Gate fix 2026-12-12 (B10 gate): the old blocking
            // `gateEntered.await(...)` starved the child — runBlocking
            // runs its children on the calling thread, so a blocking
            // await deadlocks the very job that would trip the latch
            // (the 30 s timeout, not a product stall). Poll instead.
            withTimeout(30_000) {
                while (host.gateEntered.count > 0) delay(10)
            }
            // Mirror pause(): the flag first, then the job cancel.
            host.paused = true
            val startedAt = System.currentTimeMillis()
            job.cancel()
            withTimeout(30_000) { job.join() }
            val elapsedMs = System.currentTimeMillis() - startedAt
            assertTrue(
                "the gate wait must end as Paused, got $outcome",
                outcome is PlaylistOutcome.Paused,
            )
            assertTrue(
                "the run must end promptly, took ${elapsedMs}ms (not the 60 s wait)",
                elapsedMs < 9_000,
            )
            assertTrue(
                "no watchdog stall line may fire while nothing is in flight, got $logLines",
                logLines.none { it.contains("Playlist stall") },
            )
        }

    @Test
    fun `segment DONE commits persist the exact DONE-byte sums, never an increment`() = runBlocking {
        val bodies = mapOf(
            "http://127.0.0.1/seg0.ts" to "ZERO".toByteArray(),
            "http://127.0.0.1/seg1.ts" to "ONE".toByteArray(),
        )
        val downloader = buildDownloader(MapSource(bodies))
        val row = seedRow(count = 2, maxRetries = 1)
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue(
            "a healthy run must complete, got $outcome",
            outcome is PlaylistOutcome.AllDone,
        )
        assertEquals(
            "one persist per DONE commit, got ${host.persists}",
            2,
            host.persists.size,
        )
        assertEquals(
            "the final persist is the exact DONE sum, got ${host.persists}",
            7L,
            host.persists.last(),
        )
        assertTrue(
            "the first persist is one segment only, got ${host.persists}",
            host.persists.first() in listOf(3L, 4L),
        )
        assertTrue(
            "no persist may exceed the DONE sum (double-count), got ${host.persists}",
            host.persists.all { it <= 7L },
        )
        assertEquals(
            "both segments must be DONE in the table",
            2,
            dao.countDone(1),
        )
    }

    @Test
    fun `a never-retry segment failure cancels blocked siblings and preserves DONE temps`() =
        runBlocking {
            val source = EarlyTerminationSource(terminalStatus = 404)
            val downloader = buildDownloader(source, stallWatchdogThresholdMs = 30_000)
            val row = seedRow(count = 4, maxRetries = 5)
            // Segment 3 is already DONE from an earlier run; its temp
            // and table state must survive the early termination.
            val doneTemp = File(tempDir, "seg3.tmp")
            doneTemp.writeBytes("DONE".toByteArray())
            val doneSegment = dao.getSegments(1).first { it.segmentIndex == 3 }
            dao.update(doneSegment.copy(state = SegmentState.DONE))

            val startedAt = System.currentTimeMillis()
            val outcome = withTimeout(30_000) { downloader.run(row) }
            val elapsedMs = System.currentTimeMillis() - startedAt

            assertTrue(
                "the run must fail with the terminal segment, got $outcome",
                outcome is PlaylistOutcome.Failed,
            )
            assertEquals("NOT_FOUND", (outcome as PlaylistOutcome.Failed).reason)
            assertTrue(
                "the run must end promptly, took ${elapsedMs}ms (not the 60 s sibling wait)",
                elapsedMs < 9_000,
            )
            assertEquals(
                "both blocked sibling opens must be cancelled",
                2,
                source.siblingCancels.get(),
            )
            assertEquals("the DONE segment stays DONE", 1, dao.countDone(1))
            assertEquals("the DONE temp is preserved", "DONE", doneTemp.readText())
            assertTrue(
                "the early termination is named in the diagnostic log, got $logLines",
                logLines.any { it.contains("Playlist early termination") },
            )
        }

    @Test
    fun `a link-expired segment cancels blocked siblings instead of waiting for them`() =
        runBlocking {
            val source = EarlyTerminationSource(terminalStatus = 410)
            val downloader = buildDownloader(source, stallWatchdogThresholdMs = 30_000)
            val row = seedRow(count = 3, maxRetries = 5)

            val startedAt = System.currentTimeMillis()
            val outcome = withTimeout(30_000) { downloader.run(row) }
            val elapsedMs = System.currentTimeMillis() - startedAt

            assertTrue(
                "the run must surface LinkExpired for the refresh flow, got $outcome",
                outcome is PlaylistOutcome.LinkExpired,
            )
            assertTrue(
                "the run must end promptly, took ${elapsedMs}ms (not the 60 s sibling wait)",
                elapsedMs < 9_000,
            )
            assertEquals(
                "both blocked sibling opens must be cancelled",
                2,
                source.siblingCancels.get(),
            )
        }

    // ---- Engine legs ----

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @After
    fun tearDownEngine() {
        kit?.close()
        server?.close()
        kit = null
        server = null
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

    /**
     * A second engine over the kit's store with a REAL delay that
     * also records it (the EngineTest direct-construction pattern):
     * the kit's engine records delays instead of waiting, so only
     * this engine can park a worker in a real backoff. The kit's
     * own engine stays dormant — it never sees rows this engine
     * enqueues — and the second engine's ready() reconciles an
     * empty repo at construction.
     */
    private fun secondEngine(
        k: EngineTestKit,
        factory: Call.Factory,
        recordedDelays: MutableList<Long>,
    ): Pair<EngineImpl, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = EngineImpl(
            repository = k.repository,
            probeClient = k.probeClient,
            downloadClient = factory,
            partDir = k.partDir,
            deviceProfile = k.deviceProfile,
            healthBus = k.healthBus,
            healLog = k.healLog,
            spacePreflight = k.spacePreflight,
            publisher = k.publisher,
            recovery = Recovery(
                k.repository,
                k.partDir,
                deletePending = { uri -> k.publisher.deletePending(uri) },
                playlistSegmentDao = k.playlistSegmentDao,
            ),
            linkRefresher = null,
            executionHost = null,
            faultHooks = null,
            scope = scope,
            delayMs = { recordedDelays.add(it); delay(it) },
            stallWatchdogThresholdMs = 2_000,
            engineSettings = k.engineSettings,
            workerDispatcher = k.workerDispatcher,
            playlistSegmentDao = k.playlistSegmentDao,
        )
        return engine to scope
    }

    // Gate fix 2026-12-12 (B10 gate): enqueue is suspend — this
    // helper must be suspend too (it was a plain fun).
    private suspend fun playlistEnqueue(engine: EngineImpl, urls: List<String>): Long =
        engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = urls.map { PlaylistSegmentInput(url = it) },
            ),
        )

    @Test
    fun `pause during a 35 s retry backoff returns promptly and the worker is gone`() = runBlocking {
        server = FakeHarness()
        kit = EngineTestKit(server!!)
        val k = kit!!
        val seg0 = "https://example.com/seg0.ts"
        val seg1 = "https://example.com/seg1.ts"
        val seg2 = "https://example.com/seg2.ts"
        val bodies = mapOf(
            seg0 to "ZERO".toByteArray(),
            seg1 to "ONE".toByteArray(),
            seg2 to "TWO".toByteArray(),
        )
        // seg0 429s once with Retry-After: 35 — its retry parks
        // in a real 35 s backoff; the other segments serve at once.
        // (35 s, not the map's 60 s: the 429 binds the same value
        // into the host gate, so a 60 s value would make the resume
        // leg wait out a ~58 s gate before fetching.)
        val factory = PlaylistCallFactory(bodies, rateLimitedOnce = mapOf(seg0 to "35"))
        val recorded = Collections.synchronizedList(mutableListOf<Long>())
        val (engine, scope) = secondEngine(k, factory, recorded)
        try {
            val id = playlistEnqueue(engine, listOf(seg0, seg1, seg2))
            // Wait until the worker is parked in the long backoff.
            withTimeout(30_000) {
                while (recorded.none { it >= 30_000 }) delay(25)
            }
            assertEquals(DownloadStatus.RUNNING, k.repository.get(id)?.status)

            val startedAt = System.currentTimeMillis()
            withTimeout(30_000) { engine.pause(id) }
            val pauseMs = System.currentTimeMillis() - startedAt
            assertTrue(
                "pause took ${pauseMs}ms, expected < 9_000ms (not the 35 s backoff, not the 10 s join bound)",
                pauseMs < 9_000,
            )
            assertEquals(DownloadStatus.PAUSED, k.repository.get(id)?.status)
            assertTrue(
                "the worker job must be gone after the pause (no zombie in workers)",
                !engine.hasLiveWorker(id),
            )
            // Resume: the backoff is discarded, seg0 is fetched
            // once more, the DONE segments are never re-fetched.
            engine.resume(id)
            awaitStatus(k, id, DownloadStatus.COMPLETED)
            assertEquals("seg0 fetched twice (429 + retry)", 2, factory.requestCount(seg0))
            assertEquals("seg1 fetched once", 1, factory.requestCount(seg1))
            assertEquals("seg2 fetched once", 1, factory.requestCount(seg2))
            val row = k.repository.get(id)!!
            val published = File(URI(row.publishedUri!!))
            assertEquals("ZEROONETWO", published.readText())
        } finally {
            scope.cancel()
        }
    }

    /**
     * A download client whose every `execute()` blocks until the call
     * is cancelled or the test releases it (the PauseJoinHangTest
     * StuckOpenCallFactory shape, for ALL calls instead of one): the
     * segment worker inside `open()`, waiting for response headers
     * that never come. A cancelled call counts and throws exactly
     * like a cancelled OkHttp call; a released call serves its bytes.
     */
    private class BlockingAllCallFactory(
        private val bodies: Map<String, ByteArray>,
    ) : Call.Factory {
        /** Fires once every segment worker has entered `execute()`. */
        val entered = CountDownLatch(bodies.size)
        /** Released by the test after the pause assertions. */
        val release = CountDownLatch(1)
        /** Calls whose `execute()` was unblocked by a cancel. */
        val cancelled = AtomicInteger(0)
        private val requests = Collections.synchronizedMap(mutableMapOf<String, AtomicInteger>())

        override fun newCall(request: Request): Call {
            lateinit var call: FakeCall
            call = FakeCall(request) {
                val url = request.url.toString()
                requests.computeIfAbsent(url) { AtomicInteger(0) }.incrementAndGet()
                entered.countDown()
                // Block like a header stall: only Call.cancel() (or
                // the test's release) can wake this thread — coroutine
                // cancellation cannot.
                while (!call.isCanceled()) {
                    if (release.await(50, TimeUnit.MILLISECONDS)) break
                }
                if (call.isCanceled()) {
                    cancelled.incrementAndGet()
                    throw IOException("Canceled")
                }
                val bytes = bodies[url] ?: throw IOException("unexpected URL $url")
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength(): Long = bytes.size.toLong()
                    override fun source(): BufferedSource = Buffer().write(bytes)
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", bytes.size.toString())
                    .body(body)
                    .build()
            }
            return call
        }

        fun requestCount(url: String): Int = requests[url]?.get() ?: 0
    }

    @Test
    fun `pause during 6 parallel blocked opens cancels all 6, not just the latest`() = runBlocking {
        val urls = (0..5).map { "https://example.com/seg$it.ts" }
        val bodies = urls.mapIndexed { index, url -> url to "S$index".toByteArray() }.toMap()
        val factory = BlockingAllCallFactory(bodies)
        server = FakeHarness()
        // A 30 s watchdog threshold: no byte ever flows in this leg,
        // so the kit default (2 s) would fire first and cancel the
        // opens itself — the leg pins that PAUSE cancels all 6, so
        // the watchdog must not be a competing canceller here.
        kit = EngineTestKit(server!!, downloadClientOverride = factory, stallWatchdogThresholdMs = 30_000)
        val k = kit!!
        val id = playlistEnqueue(k.engine, urls)
        assertTrue(
            "all 6 segment workers must enter execute() within 60 s",
            factory.entered.await(60, TimeUnit.SECONDS),
        )
        assertEquals(DownloadStatus.RUNNING, k.repository.get(id)?.status)

        val startedAt = System.currentTimeMillis()
        withTimeout(30_000) { k.engine.pause(id) }
        val pauseMs = System.currentTimeMillis() - startedAt
        assertTrue(
            "pause took ${pauseMs}ms, expected < 9_000ms (not the 10 s join bound)",
            pauseMs < 9_000,
        )
        // The cancels fire synchronously in pause(), but the
        // blocked threads observe them on their 50 ms poll.
        withTimeout(10_000) {
            while (factory.cancelled.get() < 6) delay(25)
        }
        assertEquals(
            "all 6 opens must have been cancelled, got ${factory.cancelled.get()}",
            6,
            factory.cancelled.get(),
        )
        awaitStatus(k, id, DownloadStatus.PAUSED, timeoutMs = 10_000)
        assertEquals(DownloadStatus.PAUSED, k.repository.get(id)?.status)
        assertTrue(
            "the worker job must be gone after the pause (no zombie in workers)",
            !k.engine.hasLiveWorker(id),
        )
        // Release whatever is left, then resume: every segment is
        // fetched exactly once more — a zombie re-fetch would show
        // here as a third fetch of some URL.
        factory.release.countDown()
        k.engine.resume(id)
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        urls.forEach { url ->
            assertEquals("each segment fetched twice (blocked + resume)", 2, factory.requestCount(url))
        }
        val row = k.repository.get(id)!!
        val published = File(URI(row.publishedUri!!))
        assertEquals("S0S1S2S3S4S5", published.readText())
    }

    @Test
    fun `row shows DONE bytes mid-run instead of 0`() = runBlocking {
        val seg0 = "https://example.com/seg0.ts"
        val seg1 = "https://example.com/seg1.ts"
        val seg2 = "https://example.com/seg2.ts"
        val bodies = mapOf(
            seg0 to "ZERO".toByteArray(),
            seg1 to "ONE".toByteArray(),
            seg2 to "TWO".toByteArray(),
        )
        // seg2's first execute() blocks until the test releases it.
        val latch = CountDownLatch(1)
        val factory = PlaylistCallFactory(bodies, blockedUrl = seg2, blockLatch = latch)
        server = FakeHarness()
        kit = EngineTestKit(server!!, downloadClientOverride = factory)
        val k = kit!!
        val id = playlistEnqueue(k.engine, listOf(seg0, seg1, seg2))
        // Wait for the two fast segments to land DONE, then read
        // the row while seg2 is still in flight.
        withTimeout(30_000) {
            while (k.playlistSegmentDao.countDone(id) < 2) delay(25)
        }
        val row = k.repository.get(id)!!
        assertEquals(
            "the row must carry the DONE bytes (4 + 3), not 0",
            7L,
            row.downloadedBytes,
        )
        val summary = k.engine.observeAll().first().first { it.id == id }
        assertEquals(
            "the list must show the DONE bytes, not 0",
            7L,
            summary.downloadedBytes,
        )
        latch.countDown()
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        assertEquals(
            "the row ends at the full DONE sum (4 + 3 + 3)",
            10L,
            k.repository.get(id)!!.downloadedBytes,
        )
        val published = File(URI(k.repository.get(id)!!.publishedUri!!))
        assertEquals("ZEROONETWO", published.readText())
    }

    @Test
    fun `killed VERIFYING playlist row republishes without a user tap`() = runBlocking {
        server = FakeHarness()
        kit = EngineTestKit(server!!)
        val k = kit!!
        // Gate fix 2026-12-12 (B16, B-10 E4 flake — root cause):
        // the kit engine's ready() reconcile races this seeding.
        // It is async (ioDispatcher), so under full-gate load it
        // lands mid-seed — after the row insert but before the part
        // file / segment temps exist — sees an incomplete VERIFYING
        // playlist row and rests it at PAUSED (KILLED_RUNNING),
        // which the fresh engine can never republish. Proven by a
        // TEMP-DEBUG probe: pre-fresh-engine status was PAUSED with
        // all segments DONE. Awaiting the kit ready() first drains
        // its one-shot reconcile on the empty repo, so the fresh
        // engine's reconcile is the only one that ever sees the row.
        k.engine.awaitReady()
        // Seed the killed state directly (the crash leftovers a
        // VERIFYING row with a complete joined part and all
        // segments DONE) — before any engine runs ready().
        val seg0 = "https://example.com/seg0.ts"
        val seg1 = "https://example.com/seg1.ts"
        val seg2 = "https://example.com/seg2.ts"
        val joined = "ZEROONETWO".toByteArray()
        val now = 1_700_000_000_000L
        val id = k.repository.insert(
            DownloadEntity(
                url = "https://example.com/master.m3u8",
                fileName = "playlist.ts",
                partPath = "",
                totalBytes = null,
                downloadedBytes = joined.size.toLong(),
                status = DownloadStatus.VERIFYING,
                transferKind = TransferKind.PLAYLIST,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(k.partDir, "$id.part")
        k.repository.update(k.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        partFile.writeBytes(joined)
        val tempBytes = mapOf(seg0 to "ZERO".toByteArray(), seg1 to "ONE".toByteArray(), seg2 to "TWO".toByteArray())
        k.playlistSegmentDao.insertAll(
            tempBytes.entries.mapIndexed { index, (url, bytes) ->
                val tempFile = File(k.partDir, "$id.seg$index.tmp")
                tempFile.writeBytes(bytes)
                PlaylistSegmentEntity(
                    downloadId = id,
                    segmentIndex = index,
                    url = url,
                    tempFile = tempFile.absolutePath,
                    state = SegmentState.DONE,
                )
            },
        )
        // A fresh engine over the same store: constructing it runs
        // ready() (reconcile + republish) — resume() is never called
        // in this leg. The engine is a bare expression statement:
        // the passed `scope` owns its ready() job, so it stays alive
        // until scope.cancel() below.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        EngineImpl(
            repository = k.repository,
            probeClient = k.probeClient,
            downloadClient = k.downloadClient,
            partDir = k.partDir,
            deviceProfile = k.deviceProfile,
            healthBus = k.healthBus,
            healLog = k.healLog,
            spacePreflight = k.spacePreflight,
            publisher = k.publisher,
            recovery = Recovery(
                k.repository,
                k.partDir,
                deletePending = { uri -> k.publisher.deletePending(uri) },
                playlistSegmentDao = k.playlistSegmentDao,
            ),
            linkRefresher = null,
            executionHost = null,
            faultHooks = null,
            scope = scope,
            delayMs = { delay(it) },
            engineSettings = k.engineSettings,
            workerDispatcher = k.workerDispatcher,
            playlistSegmentDao = k.playlistSegmentDao,
        )
        try {
            awaitStatus(k, id, DownloadStatus.COMPLETED)
            val row = k.repository.get(id)!!
            val published = File(URI(row.publishedUri!!))
            assertEquals("ZEROONETWO", published.readText())
        } finally {
            scope.cancel()
        }
    }
}
