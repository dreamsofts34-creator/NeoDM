package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.DownloadHttpClient
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Backend stability batch S regression tests (audit 2026-12-08, §8):
 *
 * - B-1: a zombie worker's reasoned pause must not flip a fresh
 *   worker's RUNNING row to PAUSED (`pauseWithReason` ownership guard).
 * - B-2: a transient checkpoint failure retries the attempt instead of
 *   pausing; an ENOSPC checkpoint failure pauses with OUT_OF_SPACE.
 * - B-10: `publishStep` on a PAUSED row fails loudly (PUBLISH_BLOCKED)
 *   instead of returning silently, and a retry republishes from the
 *   intact `.part` file.
 * - B-4: the "never splice blindly" guard is symmetric — a row with
 *   validators whose re-probe returns none restarts; a total-size
 *   change with matching validators restarts on the single-stream path.
 *
 * Runs against the embedded fake harness (or the real harness when
 * `NEODM_HARNESS_BASE_URL` is set).
 */
class BackendStabilityBatchSTest {

    private lateinit var server: ScenarioServer
    private lateinit var kit: EngineTestKit

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        kit = EngineTestKit(server)
    }

    @After
    fun tearDown() {
        kit.close()
        server.close()
    }

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
        useKit: EngineTestKit = kit,
        repository: DownloadRepository = useKit.repository,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private val half: Long get() = server.fileSize() / 2
    private val lastModified = "Wed, 01 Jan 2025 00:00:00 GMT"
    private fun strongEtag(gen: Int) = "\"${server.fileSize()}-$gen\""

    private fun parseRangeInterval(range: String?): Pair<Long, Long>? {
        if (range == null) return null
        val spec = range.removePrefix("bytes=")
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).toLongOrNull() ?: return null
        val end = spec.substring(dash + 1).takeIf { it.isNotEmpty() }?.toLongOrNull()
            ?: (server.fileSize() - 1)
        return start to end
    }

    /**
     * Engine wired like the kit's, but with a custom writer factory /
     * repository and REAL delays — the local form of a fresh process.
     * (Same shape as EngineFaultTest.customEngine.)
     */
    private fun customEngine(
        useKit: EngineTestKit,
        scope: CoroutineScope,
        writerFactory: ((File) -> SegmentWriter)? = null,
        repository: DownloadRepository = useKit.repository,
        deviceProfile: DeviceProfile = useKit.deviceProfile,
    ): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = useKit.probeClient,
        downloadClient = useKit.downloadClient,
        partDir = useKit.partDir,
        deviceProfile = deviceProfile,
        healthBus = useKit.healthBus,
        healLog = useKit.healLog,
        spacePreflight = useKit.spacePreflight,
        publisher = useKit.publisher,
        recovery = Recovery(repository, useKit.partDir, deletePending = { uri -> useKit.publisher.deletePending(uri) }),
        linkRefresher = null,
        executionHost = null,
        faultHooks = null,
        scope = scope,
        delayMs = { delay(it) },
        stallWatchdogThresholdMs = 10_000,
        resplittingEnabled = false,
        writerFactory = writerFactory ?: { file -> SegmentWriter(file) },
        engineSettings = useKit.engineSettings,
        workerDispatcher = useKit.workerDispatcher,
    )

    /**
     * Inserts a PAUSED row whose `.part` already holds [partBytes] of
     * generation-[generation] content, as if a download had paused there.
     * (Same shape as ResumeTest.insertPausedRow.)
     */
    private suspend fun insertPausedRow(
        scenario: String,
        partBytes: Long,
        generation: Int = 1,
        etag: String? = strongEtag(generation),
        etagWeak: String? = null,
        lastModified: String? = this.lastModified,
        contentHash: String? = null,
        useKit: EngineTestKit = kit,
    ): Long {
        useKit.engine.awaitReady()
        val url = server.url(scenario)
        val now = System.currentTimeMillis()
        val id = useKit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = server.fileSize(),
                etag = etag,
                etagWeak = etagWeak,
                lastModified = lastModified,
                contentHash = contentHash,
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = partBytes,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(useKit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(server.fileSize(), generation)
                .copyOf(partBytes.toInt()),
        )
        useKit.repository.update(
            useKit.repository.get(id)!!.copy(partPath = partFile.absolutePath),
        )
        return id
    }

    // ---- B-1 ----

    /**
     * The first transfer's body blocks on its first read (ignoring
     * cancellation, like a stalled read) and throws ENOSPC once
     * released; every later transfer serves the real file. The first
     * worker therefore becomes a pause-timeout zombie whose wind-down
     * attempt returns Paused("OUT_OF_SPACE") after the fresh worker
     * registered — the exact B-1 trigger.
     */
    private class ZombieEnospcCallFactory(
        private val release: CountDownLatch,
        private val entered: CountDownLatch,
    ) : Call.Factory {
        private val delegate: Call.Factory = DownloadHttpClient.create()
        private val firstCall = AtomicBoolean(true)

        private inner class BlockingEnospcBody(
            private val delegateBody: ResponseBody,
        ) : ResponseBody() {
            override fun contentType() = delegateBody.contentType()
            override fun contentLength() = delegateBody.contentLength()
            override fun source() = object : ForwardingSource(delegateBody.source()) {
                private var blocked = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (!blocked) {
                        blocked = true
                        entered.countDown()
                        // Uncancellable block: pause()'s cancel and the
                        // watchdog's cancel must not end the stall
                        // early, or this leg would prove nothing about
                        // the zombie window.
                        while (release.count > 0) {
                            try {
                                release.await(100, TimeUnit.MILLISECONDS)
                            } catch (_: InterruptedException) {
                            }
                        }
                        throw IOException("No space left on device (ENOSPC)")
                    }
                    return super.read(sink, byteCount)
                }
            }.buffer()
        }

        override fun newCall(request: Request): Call {
            val real = delegate.newCall(request)
            if (!firstCall.compareAndSet(true, false)) return real
            return FakeCall(request) {
                val response = real.execute()
                response.newBuilder().body(BlockingEnospcBody(response.body)).build()
            }
        }
    }

    @Test
    fun `B-1 zombie OUT_OF_SPACE pause after a fresh worker registered leaves the row RUNNING and the fresh worker publishes`() = runBlocking {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val zombieKit = EngineTestKit(server, downloadClientOverride = ZombieEnospcCallFactory(release, entered))
        try {
            val id = zombieKit.engine.enqueue(
                EnqueueRequest(server.url("slow"), requestedConnections = 1),
            )
            // The zombie is stuck in its first read; pause() times out
            // on the join (10 s) and force-finalizes, leaving the
            // zombie alive with its handle still registered.
            assertTrue("the zombie must enter its first read", entered.await(30, TimeUnit.SECONDS))
            awaitStatus(id, DownloadStatus.RUNNING, useKit = zombieKit)
            zombieKit.engine.pause(id)
            awaitStatus(id, DownloadStatus.PAUSED, useKit = zombieKit)
            // Resume force-removes the zombie handle and starts a fresh
            // worker; the zombie is still blocked in its read.
            zombieKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.RUNNING, useKit = zombieKit)
            // The zombie's wind-down attempt now returns
            // Paused("OUT_OF_SPACE") — after the fresh worker
            // registered. The guard must refuse the write: the row
            // stays RUNNING (the "slow" download still has ~3 s left).
            release.countDown()
            delay(1_500)
            assertEquals(
                "the zombie's OUT_OF_SPACE pause must not flip the fresh worker's row",
                DownloadStatus.RUNNING,
                zombieKit.repository.get(id)?.status,
            )
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = zombieKit)
            val row = zombieKit.repository.get(id)!!
            assertNull("the fresh worker must publish with no pause reason", row.errorReason)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertTrue("the fresh worker must publish", row.publishedUri != null)
        } finally {
            release.countDown()
            zombieKit.close()
        }
    }

    // ---- B-2 ----

    /** A writer whose force() throws exactly once, then succeeds.
     * [sharedFailed] is the once-flag shared across writer instances:
     * the engine creates a fresh writer per attempt, so a per-instance
     * flag would fail once PER ATTEMPT (every retry fails its first
     * tick forever) instead of once for the whole download. */
    private open class FailOnceForceWriter(
        file: File,
        private val failure: IOException,
        private val sharedFailed: AtomicBoolean = AtomicBoolean(false),
    ) : SegmentWriter(file) {
        override fun force() {
            if (sharedFailed.compareAndSet(false, true)) throw failure
            super.force()
        }
    }

    @Test
    fun `B-2 transient checkpoint failure mid-transfer retries instead of pausing`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // One shared once-flag: the failure is transient for the
            // whole download, not once per attempt (see FailOnceForceWriter).
            val failedOnce = AtomicBoolean(false)
            val engine = customEngine(
                kit, scope,
                writerFactory = { file ->
                    FailOnceForceWriter(file, IOException("injected: force failed"), failedOnce)
                },
                deviceProfile = DeviceProfile(DeviceTier.MID, 500),
            )
            val id = engine.enqueue(
                EnqueueRequest(server.url("slow"), requestedConnections = 1),
            )
            // The first 500 ms tick fails its force; the attempt must
            // retry from the last good commit and complete — never pause
            // with CHECKPOINT_FAILED.
            awaitStatus(id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertNull("a retried completion carries no pause reason", row.errorReason)
            assertTrue("the failed tick must have cost a retry", row.retryCount > 0)
            assertTrue(
                "the attempt must have re-opened after the failed tick",
                server.log().count {
                    it.method == "GET" && it.path.endsWith("/slow/file.bin")
                } >= 2,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `B-2 ENOSPC at a checkpoint tick pauses with OUT_OF_SPACE`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = customEngine(
                kit, scope,
                writerFactory = { file ->
                    FailOnceForceWriter(
                        file,
                        IOException("No space left on device (ENOSPC)"),
                    )
                },
                deviceProfile = DeviceProfile(DeviceTier.MID, 500),
            )
            val id = engine.enqueue(
                EnqueueRequest(server.url("slow"), requestedConnections = 1),
            )
            // The first 500 ms tick fails its force with ENOSPC: the
            // download pauses with the reason the user can act on.
            awaitStatus(id, DownloadStatus.PAUSED)
            val row = kit.repository.get(id)!!
            assertEquals("OUT_OF_SPACE", row.errorReason)
            assertTrue("the failed tick must not have advanced the durable offset", row.downloadedBytes < server.fileSize())
            delay(2_000)
            assertEquals("no retry loop: stays PAUSED", DownloadStatus.PAUSED, kit.repository.get(id)?.status)
        } finally {
            scope.cancel()
        }
    }

    // ---- B-10 ----

    /**
     * Flips the row to PAUSED in the database the first time it is read
     * RUNNING with a complete `.part` — the strand B-1 used to produce
     * (a zombie's pause landing while the worker is mid-publish), now
     * driven deterministically so `publishStep` enters with a PAUSED row.
     */
    private class FlipOnceToPausedRepository(
        private val delegate: DownloadRepository,
    ) : DownloadRepository by delegate {
        private val flipped = AtomicBoolean(false)
        override suspend fun get(id: Long): DownloadEntity? {
            val row = delegate.get(id) ?: return null
            val total = row.totalBytes
            if (!flipped.get() && row.status == DownloadStatus.RUNNING &&
                total != null && row.downloadedBytes >= total && atPublishBoundary()
            ) {
                if (flipped.compareAndSet(false, true)) {
                    val paused = row.copy(
                        status = DownloadStatus.PAUSED,
                        updatedAt = System.currentTimeMillis(),
                    )
                    delegate.update(paused)
                    return paused
                }
            }
            return row
        }

        /**
         * Gate-fix 2026-12-11 (B7 gate): the flip must fire only on
         * the reads that feed publishStep — publishStep's own first
         * read, or runSingleStream's post-transfer read that is
         * passed straight into publishStep. A get() from inside
         * downloadAttempt (or from the test's awaitStatus polling)
         * that observes the complete row first flips the row
         * mid-transfer: downloadAttempt then returns Paused and
         * finalizePause strands the row PAUSED with no reason,
         * publishStep never runs, and the PUBLISH_BLOCKED assertion
         * fails — a 1-in-6 flake in the B7 gate (the comment above
         * claimed determinism, the gate proved otherwise). The
         * assertion and the scenario are unchanged; only the flip's
         * landing point is deterministic now.
         *
         * CI-fix 2026-12-12 (CI run 48913574459, the B-10 flake's
         * root cause at last): the runSingleStream arm above was
         * still too wide. publishStep re-reads the row at entry, so
         * the post-transfer read never needed to flip — and every
         * OTHER runSingleStream-frame read after the final
         * checkpoint (the loop-top read, the retry arm's read after
         * a post-completion Retryable outcome — a stall/reset after
         * the last byte under CI load) flipped the row BEFORE
         * publishStep was entered. The B-10 short-circuit then
         * declined (segment table not all DONE at that instant),
         * the worker re-entered downloadAttempt, observed the
         * PAUSED row, returned Paused, and finalizePause stranded
         * PAUSED with errorReason=null — publishStep never ran.
         * The flip now fires ONLY inside publishStep (whose entry
         * reads always run on the worker thread: the delegate's
         * get() never suspends, so the physical stack is exact),
         * landing deterministically before the VERIFYING
         * transition. A pause landing before publishStep is a
         * normal user pause (silent PAUSED is correct product
         * behaviour); only the mid-publish strand is loud.
         */
        private fun atPublishBoundary(): Boolean {
            val stack = Thread.currentThread().stackTrace
            return stack.any { it.methodName == "publishStep" }
        }
    }

    @Test
    fun `B-10 publish with a PAUSED row surfaces PUBLISH_BLOCKED and a retry republishes from the intact part`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repository = FlipOnceToPausedRepository(kit.repository)
            val engine = customEngine(kit, scope, repository = repository)
            val id = engine.enqueue(
                EnqueueRequest(server.url("slow"), requestedConnections = 1),
            )
            // The transfer completes, but the row is PAUSED when
            // publishStep runs: the loud failure must land on the row
            // instead of a silent return.
            awaitStatus(id, DownloadStatus.PAUSED, repository = repository)
            val stranded = kit.repository.get(id)!!
            assertEquals("PUBLISH_BLOCKED", stranded.errorReason)
            assertEquals("the .part must be intact", server.fileSize(), stranded.downloadedBytes)
            // The retry is the existing resume affordance on a PAUSED
            // row: it must publish from the intact `.part` with no new
            // transfer — the short-circuit skips the re-probe and the
            // download entirely.
            val logBefore = server.log().size
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, repository = repository)
            val row = kit.repository.get(id)!!
            assertNull("a republished row carries no error reason", row.errorReason)
            assertEquals(server.expectedHash(1), row.actualHash)
            assertTrue("the retry must publish without re-downloading", row.publishedUri != null)
            assertTrue(
                "the retry must issue no new transfer request",
                server.log().drop(logBefore).none { it.method == "GET" },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `B-10 retry of a stranded complete part republishes without re-downloading`() = runBlocking {
        // A PAUSED row whose `.part` already holds the whole file, as
        // if a publish had stranded at 100% — the resume must publish
        // from the intact file, never re-request a range past the end
        // (416 → restart from zero would delete the complete `.part`).
        val id = insertPausedRow("range-ok", server.fileSize())
        kit.repository.update(
            kit.repository.get(id)!!.copy(errorReason = "PUBLISH_BLOCKED"),
        )
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertNull("a republished row carries no error reason", row.errorReason)
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("the retry must publish", row.publishedUri != null)
        assertEquals(
            "the retry must issue no transfer or probe request at all",
            logBefore,
            server.log().size,
        )
    }

    // ---- B-4 ----

    @Test
    fun `B-4 row with ETag whose re-probe returns no validators restarts instead of resuming`() = runBlocking {
        // The fake harness always sends ETag/Last-Modified, so the leg
        // strips all four validators with a decorating probe client
        // (same seam as ResumeTest's both-null leg) — the row HAS
        // validators, the re-probe has NONE. Pre-fix the resume
        // spliced blindly from the durable offset; post-fix it restarts.
        val realProbe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
        val strippingProbe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>) =
                realProbe.probe(url, headers).copy(
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    contentHash = null,
                )
        }
        val stripKit = EngineTestKit(server, probeClientOverride = strippingProbe)
        try {
            val id = insertPausedRow("range-ok", half, useKit = stripKit)
            val logBefore = server.log().size
            stripKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = stripKit)
            val row = stripKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // The restart re-downloaded from zero (a GET with no Range)
            // — never a ranged resume from the durable offset.
            val after = server.log().drop(logBefore)
            assertTrue(
                "a validator-less re-probe must restart from zero",
                after.any {
                    it.method == "GET" && it.path.endsWith("/range-ok/file.bin") && it.range == null
                },
            )
            assertTrue(
                "a validator-less re-probe must never resume by range from the offset",
                after.none {
                    it.method == "GET" && parseRangeInterval(it.range)?.first == half
                },
            )
            assertTrue("no validator may be adopted from a validator-less re-probe", row.etag == null)
            assertTrue("no content hash may be adopted from a validator-less re-probe", row.contentHash == null)
        } finally {
            stripKit.close()
        }
    }

    @Test
    fun `B-4 total changed with matching validators on the single-stream path restarts instead of resuming`() = runBlocking {
        // The decorating probe lies about the total exactly once — on
        // the resume re-probe — while the validators match. The
        // single-stream path had no total comparison, so pre-fix it
        // resumed onto a different-sized file; post-fix it restarts.
        // (The lied total is adopted by the restart, so the fresh
        // download can never complete — the assertion is the restart
        // itself, read off the server log, not the completion.)
        val realProbe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
        val firstProbe = AtomicBoolean(true)
        val lyingProbe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>): com.dreamsofts.neodm.network.ProbeResult {
                val result = realProbe.probe(url, headers)
                return if (firstProbe.compareAndSet(true, false)) {
                    result.copy(totalBytes = server.fileSize() + 1024)
                } else {
                    result
                }
            }
        }
        val lieKit = EngineTestKit(server, probeClientOverride = lyingProbe)
        try {
            val id = insertPausedRow("range-ok", half, useKit = lieKit)
            val logBefore = server.log().size
            lieKit.engine.resume(id)
            // The restart re-downloads from zero: poll until its first
            // no-Range GET lands, then assert no ranged resume ever
            // happened.
            withTimeout(60_000) {
                while (true) {
                    val restarted = server.log().drop(logBefore).any {
                        it.method == "GET" && it.path.endsWith("/range-ok/file.bin") && it.range == null
                    }
                    if (restarted) break
                    delay(50)
                }
            }
            delay(1_000)
            val after = server.log().drop(logBefore)
            assertTrue(
                "a changed total must restart from zero, never resume by range from the offset",
                after.none {
                    it.method == "GET" && parseRangeInterval(it.range)?.first == half
                },
            )
        } finally {
            lieKit.close()
        }
    }
}
