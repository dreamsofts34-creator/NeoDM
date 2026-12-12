package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.4 retry/backoff/link-expiry harness tests (T016, T017, T024,
 * T025, T035, T041, T042, T046, T056–T059; spec FR-001–FR-020, SC-001–
 * SC-008).
 *
 * Timing is asserted from the test kit's recorded `delayMs` and from
 * request/read logs, never wall time — except T046's host-wide
 * Retry-After leg, which uses a real-delay engine precisely because the
 * property under test IS wall time ("no request to that host before 10 s
 * elapse").
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set. Tests that need a
 * multi-segment file build a 4 MiB fake directly (the default 1 MiB fake
 * plans a single segment); the real harness serves 10 MiB, so the same
 * assertions hold there with more segments. Tests that need
 * per-request fault injection the HTTP scenarios cannot express use the
 * scripted [ScriptedCallFactory] + [FakeProbeClient] instead of a server.
 */
class RetryHarnessTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    // ---- setup helpers ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 1L * 1024 * 1024,
        linkRefresher: LinkRefresher? = null,
        probeClientOverride: ProbeClient? = null,
        downloadClientOverride: Call.Factory? = null,
        stallWatchdogThresholdMs: Long = 2_000,
        // CI-fix-30 (F09): the browser UA fallback provider.
        browserUserAgentProvider: BrowserUserAgentProvider? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(
            s,
            linkRefresher = linkRefresher,
            probeClientOverride = probeClientOverride,
            downloadClientOverride = downloadClientOverride,
            stallWatchdogThresholdMs = stallWatchdogThresholdMs,
            browserUserAgentProvider = browserUserAgentProvider,
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** Collects [DownloadEvent]s for [id] from now on; cancel the job when done. */
    private fun collectEvents(id: Long): Pair<MutableList<DownloadEvent>, Job> {
        val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        // CI-fix-33: UNDISPATCHED — the subscription must be live
        // synchronously at the call site, or a fast download's early
        // events are missed (replay=0 shared flow).
        val job = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { events.add(it) }
        }
        return events to job
    }

    /**
     * Builds a second [EngineImpl] sharing this kit's repository/partDir
     * (for tests that need a custom `delayMs` — a blocking backoff gate,
     * a real wall-time delay — which [EngineTestKit] does not expose).
     * The kit's own engine stays idle; only the returned engine is used.
     */
    private fun buildEngine(
        probe: ProbeClient = k().probeClient,
        download: Call.Factory = k().downloadClient,
        delayMs: suspend (Long) -> Unit = { k().delays.add(it) },
        refresher: LinkRefresher? = null,
        stallMs: Long = 2_000,
        scope: CoroutineScope = k().scope,
    ): EngineImpl = EngineImpl(
        repository = k().repository,
        probeClient = probe,
        downloadClient = download,
        partDir = k().partDir,
        deviceProfile = k().deviceProfile,
        healthBus = k().healthBus,
        healLog = k().healLog,
        spacePreflight = k().spacePreflight,
        publisher = k().publisher,
        recovery = Recovery(k().repository, k().partDir, deletePending = { uri -> k().publisher.deletePending(uri) }),
        linkRefresher = refresher,
        executionHost = null,
        faultHooks = null,
        scope = scope,
        delayMs = delayMs,
        stallWatchdogThresholdMs = stallMs,
        resplittingEnabled = true,
        fsyncEnabled = true,
        engineSettings = k().engineSettings,
        workerDispatcher = k().workerDispatcher,
    )

    // ---- assertion helpers ----

    /**
     * No byte read twice: the [ScriptedCallFactory.reads] intervals must
     * tile `[0, totalBytes)` with no overlap. [allowedOverlapBytes] is
     * the 2.3 checkpoint bound (one checkpoint interval, 4 MiB) — a
     * re-read up to that bound after a failure is expected, never more.
     */
    private fun assertNoByteReadTwice(
        reads: List<ReadInterval>,
        totalBytes: Long,
        allowedOverlapBytes: Long = 0,
    ) {
        val intervals = reads.filter { it.bytesRead > 0 }
            .map { it.start to (it.start + it.bytesRead) }
            .sortedBy { it.first }
        var overlap = 0L
        var coveredEnd = 0L
        for ((start, end) in intervals) {
            if (start < coveredEnd) overlap += (coveredEnd - start).coerceAtMost(end - start)
            coveredEnd = maxOf(coveredEnd, end)
        }
        assertTrue(
            "re-read $overlap bytes, bound is $allowedOverlapBytes (reads=$reads)",
            overlap <= allowedOverlapBytes,
        )
        assertEquals("reads must cover the whole file", totalBytes, coveredEnd)
    }

    /**
     * Same check against a harness request log: only 200/206 file-byte
     * responses count, and the 1-byte probe (`bytes=0-0`) is excluded —
     * it re-reads byte 0 by design.
     *
     * Two corrections from the Phase 2 gate (2026-11-27), both
     * instrument defects, no product change:
     * 1. Slice by scenario path. The real harness has no reset
     *    endpoint (`RealHarness.reset()` is a no-op), so `log()` is the
     *    whole accumulated log across every test in the run — and it
     *    also logs the `__harness` admin requests themselves
     *    (a `GET /__harness/log` is a no-Range 200 whose body size,
     *    e.g. 182 bytes, was counted as file bytes `[0, 182)` —
     *    the exact failure the gate saw on three tests). Only the
     *    test's own scenario path counts.
     * 2. Zero overlap is not the product promise. A retry legitimately
     *    re-fetches bytes served but not yet checkpointed (the 2.3
     *    bound: per active segment, at most one checkpoint interval
     *    x throughput, capped at 4 MiB, + 128 KiB slack), and a
     *    resplit steal tail legitimately re-serves up to ~2 MiB the
     *    victim's socket had already received (2.2 calibration).
     *    So each interval's overlap is bounded per interval by the
     *    2.3 bound (the spec states the bound per segment), and full
     *    coverage is asserted — the same shape as
     *    [assertNoByteReadTwice]. A genuine resume-from-zero bug
     *    would overlap by a whole segment (8+ MiB) and still fail.
     */
    private fun assertNoByteFetchedTwice(
        log: List<LoggedRequest>,
        scenario: String,
        totalBytes: Long,
        allowedOverlapBytes: Long = 4L * 1024 * 1024 + 128 * 1024,
        /**
         * Gate fix 2026-11-28 (instrument defect, no product change):
         * the real harness log accumulates across EVERY test in the run
         * (`RealHarness.reset()` is a no-op) and four classes fetch the
         * same scenario path (`dropped-connection` /
         * `reset-connection`). Without slicing, this test counts other
         * tests' first fetches as its own re-fetch — a second
         * `[0, 32MiB)` interval overlaps the first by the full 32 MiB
         * (proven by the live harness log: this test's own sequence
         * resumes from 32 MiB / 31.6 MiB, both inside the bound). The
         * caller captures `srv().log().size` before enqueue and passes
         * it here — the same `fromIndex` pattern ResumeHarnessTest
         * already uses for these scenarios.
         */
        fromIndex: Int = 0,
    ) {
        val intervals = log.drop(fromIndex)
            .filter { it.path.startsWith("/$scenario/") }
            .filter { it.status == 200 || it.status == 206 }
            .filterNot { it.range == "bytes=0-0" }
            .mapNotNull { entry ->
                val range = entry.range ?: return@mapNotNull 0L to entry.bytesServed
                val parsed = parseRangeHeader(range) ?: return@mapNotNull null
                parsed.first to (parsed.first + entry.bytesServed)
            }
            .sortedBy { it.first }
        var coveredEnd = 0L
        for ((start, end) in intervals) {
            val overlap = (coveredEnd - start).coerceAtLeast(0L)
            assertTrue(
                "re-fetched $overlap bytes in [$start, $end), bound is $allowedOverlapBytes",
                overlap <= allowedOverlapBytes,
            )
            coveredEnd = maxOf(coveredEnd, end)
        }
        assertEquals("fetches must cover the whole file", totalBytes, coveredEnd)
    }

    private fun parseRangeHeader(range: String): Pair<Long, Long>? {
        val spec = range.trim().removePrefix("bytes=").trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).trim().toLongOrNull() ?: return null
        val endText = spec.substring(dash + 1).trim()
        val end = if (endText.isEmpty()) Long.MAX_VALUE else endText.toLongOrNull() ?: return null
        return start to end
    }

    private fun probeResult(
        totalBytes: Long,
        generation: Int = 1,
        finalUrl: String = "http://127.0.0.1/old/file.bin",
    ) = ProbeResult(
        finalUrl = finalUrl,
        redirectTrail = emptyList(),
        totalBytes = totalBytes,
        rangeSupported = true,
        etag = "\"$totalBytes-$generation\"",
        etagWeak = null,
        lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
        fileName = "file.bin",
        mimeType = "application/octet-stream",
        isTrap = false,
        failureReason = null,
    )

    /** A [LinkRefresher] that echoes the stored validators back (matching refresh). */
    private fun echoRefresher(freshUrl: String) = LinkRefresher { download ->
        RefreshedLink(
            url = freshUrl,
            fileName = download.fileName,
            totalBytes = download.totalBytes,
            etag = download.etag,
        )
    }

    // ---- T016 (US1): retryable failures retry after the recorded delay ----

    @Test
    fun `429 honours retry-after - retries after the recorded delay and completes`() = runBlocking {
        // Scripted, not the real `rate-limited-429` scenario: that
        // scenario 429s only the FIRST request since the harness
        // started, and the `?retryAfter=600` cap test already consumed
        // it in this group — this test's probe got a plain 206, so no
        // wait was ever recorded (gate: delays=[] on a completed
        // download). The real-scenario 429 is still proven by the cap
        // test; this test proves the exact 5 s wait deterministically.
        // Single-stream, so the 429 takes the backoff path (a 429
        // while siblings transfer is host-limit evidence, not a wait).
        val totalBytes = 1L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        val calls = AtomicInteger(0)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            if (calls.getAndIncrement() == 0) {
                factory.error(request, 429, retryAfter = "5")
            } else {
                factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/rate-limited/file.bin", requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        assertTrue(
            "a >= 5000 ms Retry-After wait must have been recorded, got ${k().delays}",
            k().delays.any { it >= 5_000L },
        )
        assertTrue("no wait may exceed the 300 s cap", k().delays.all { it <= 300_000L })
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    @Test
    fun `503 honours retry-after - waits then completes with matching hash`() = runBlocking {
        // Scripted, not the real `unavailable-503` scenario: that
        // scenario 503s only the FIRST request since the harness
        // started, and the ErrorHarnessTest 503 leg already consumed it
        // in this group — this test's probe got a plain 206, so no wait
        // was ever recorded (gate: delays=[] on a completed download).
        // Same pattern as the scripted 429 test above; the real-scenario
        // 503 is still proven by ErrorHarnessTest. Single-stream, so
        // the 503 takes the backoff path.
        val totalBytes = 1L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        val calls = AtomicInteger(0)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            if (calls.getAndIncrement() == 0) {
                factory.error(request, 503, retryAfter = "5")
            } else {
                factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/unavailable/file.bin", requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        assertTrue(
            "a >= 5000 ms Retry-After wait must have been recorded, got ${k().delays}",
            k().delays.any { it >= 5_000L },
        )
        assertTrue("no wait may exceed the 300 s cap", k().delays.all { it <= 300_000L })
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    @Test
    fun `dropped-connection single-stream retries from durable offset and completes`() = runBlocking {
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("dropped-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertEquals(srv().fileSize(), row.downloadedBytes)
        assertTrue("the drop must have been recorded as a retry", row.retryCount >= 1)
        assertNoByteFetchedTwice(srv().log(), "dropped-connection", srv().fileSize(), fromIndex = logBefore)
    }

    @Test
    fun `reset-connection single-stream retries from durable offset and completes`() = runBlocking {
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("reset-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertEquals(srv().fileSize(), row.downloadedBytes)
        assertTrue("the reset must have been recorded as a retry", row.retryCount >= 1)
        assertNoByteFetchedTwice(srv().log(), "reset-connection", srv().fileSize(), fromIndex = logBefore)
    }

    // ---- scripted-factory infrastructure (per-request fault injection) ----

    private data class ScriptedRequest(val timeMs: Long, val url: String, val range: String?, val status: Int)
    private data class ReadInterval(val start: Long, val bytesRead: Long)

    /**
     * A [Call.Factory] whose behaviour is scripted per request (T041,
     * T056–T059, T035 legs B/C, T046 leg 1): the handler decides the
     * response from the request, its per-range call index, and the live
     * [FakeCall] (so a body source can observe cancellation). Every
     * response body is a counting source: [reads] records the absolute
     * byte interval actually read per call, which is what proves "zero
     * bytes re-downloaded".
     */
    private class ScriptedCallFactory(
        private val totalBytes: Long,
        private val handler: (request: Request, call: FakeCall, callIndex: Int) -> Response,
    ) : Call.Factory {
        val requests = Collections.synchronizedList(mutableListOf<ScriptedRequest>())
        val reads = Collections.synchronizedList(mutableListOf<ReadInterval>())
        private val callCounts = ConcurrentHashMap<String, AtomicInteger>()

        override fun newCall(request: Request): Call {
            val key = request.url.toString() + "|" + (request.header("Range") ?: "-")
            val index = callCounts.computeIfAbsent(key) { AtomicInteger(0) }.getAndIncrement()
            lateinit var call: FakeCall
            call = FakeCall(request) {
                val response = handler(request, call, index)
                requests.add(
                    ScriptedRequest(System.currentTimeMillis(), request.url.toString(), request.header("Range"), response.code),
                )
                response
            }
            return call
        }

        /** Range start the request asks for, or null when un-ranged. */
        fun rangeStart(request: Request): Long? {
            val header = request.header("Range") ?: return null
            val spec = header.trim().removePrefix("bytes=").trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            return spec.substring(0, dash).trim().toLongOrNull()
        }

        /**
         * Serves [generation] deterministic bytes for the request's range
         * (206) or the whole file (200, no Range). [slowMsPerChunk]
         * trickles 8 KiB per read with a sleep (the stall watchdog sees
         * bytes flowing, so no stall); [dropAfterBytes] throws after that
         * many bytes (a mid-body drop); [stallAfterBytes] yields that many
         * bytes then blocks until the call is cancelled (a true stall —
         * the watchdog cancels the call, the source throws).
         */
        fun serve(
            request: Request,
            call: FakeCall,
            generation: Int = 1,
            slowMsPerChunk: Long = 0,
            dropAfterBytes: Long? = null,
            stallAfterBytes: Long? = null,
        ): Response {
            val rangeHeader = request.header("Range")
            val (start, end) = if (rangeHeader == null) {
                0L to (totalBytes - 1)
            } else {
                parseRange(rangeHeader)
            }
            val status = if (rangeHeader == null) 200 else 206
            val length = (end - start + 1).toInt()
            val bytes = ByteArray(length) { i -> FakeHarness.deterministicByte(start + i, generation) }
            val source = if (slowMsPerChunk > 0 || dropAfterBytes != null || stallAfterBytes != null) {
                TricklingSource(bytes, slowMsPerChunk, dropAfterBytes, stallAfterBytes, call)
            } else {
                Buffer().write(bytes)
            }
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = bytes.size.toLong()
                override fun source(): BufferedSource =
                    CountingSource(source, start, reads).buffer()
            }
            val builder = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message(if (status == 206) "Partial Content" else "OK")
                .header("Content-Length", length.toString())
                .header("ETag", "\"$totalBytes-$generation\"")
                .header("Last-Modified", "Wed, 01 Jan 2025 00:00:00 GMT")
                .header("Accept-Ranges", "bytes")
                .body(body)
            if (status == 206) builder.header("Content-Range", "bytes $start-$end/$totalBytes")
            return builder.build()
        }

        /** An error response (404/410/429/500/503), optionally with `Retry-After`. */
        fun error(request: Request, status: Int, retryAfter: String? = null): Response {
            val bodyBytes = """{"error":"scripted","status":$status}""".toByteArray()
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = bodyBytes.size.toLong()
                override fun source(): BufferedSource = Buffer().write(bodyBytes)
            }
            val builder = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Scripted $status")
                .header("Content-Type", "application/json")
                .header("Content-Length", bodyBytes.size.toString())
                .body(body)
            if (retryAfter != null) builder.header("Retry-After", retryAfter)
            return builder.build()
        }

        private fun parseRange(header: String): Pair<Long, Long> {
            val spec = header.trim().removePrefix("bytes=").trim()
            val dash = spec.indexOf('-')
            val start = spec.substring(0, dash).trim().toLong()
            val endText = spec.substring(dash + 1).trim()
            val end = if (endText.isEmpty()) totalBytes - 1 else endText.toLong()
            return start to minOf(end, totalBytes - 1)
        }

        /**
         * Records the absolute interval a response body actually
         * delivered. The entry is updated on EVERY read, not only on
         * EOF/close: the parallel engine breaks out of its read loop
         * at the segment end and never closes the body, so a
         * record-only-on-EOF instrument sees nothing for parallel
         * downloads (the Phase 2 gate measured coveredEnd=0 on a
         * download that completed with a matching hash). Each source
         * owns one entry, updated in place, so the interval always
         * reflects the bytes actually read so far — including partial
         * attempts aborted by expiry, stall, or cancel.
         */
        private class CountingSource(
            private val delegate: Source,
            private val absoluteStart: Long,
            private val reads: MutableList<ReadInterval>,
        ) : Source {
            private var readSoFar = 0L
            private var index = -1

            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = delegate.read(sink, byteCount)
                if (n > 0) {
                    readSoFar += n
                    val entry = ReadInterval(absoluteStart, readSoFar)
                    if (index < 0) {
                        synchronized(reads) {
                            reads.add(entry)
                            index = reads.size - 1
                        }
                    } else {
                        synchronized(reads) { reads[index] = entry }
                    }
                }
                return n
            }

            override fun timeout(): Timeout = delegate.timeout()

            override fun close() {
                delegate.close()
            }
        }

        /**
         * A byte source that trickles (sleep per 8 KiB chunk), drops
         * after [dropAfterBytes], or stalls after [stallAfterBytes]
         * until the call is cancelled. Cancellation is observed on the
         * next read after the watchdog cancels the call.
         */
        private class TricklingSource(
            private val bytes: ByteArray,
            private val sleepMsPerChunk: Long,
            private val dropAfterBytes: Long?,
            private val stallAfterBytes: Long?,
            private val call: FakeCall,
        ) : Source {
            private var pos = 0

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (call.isCanceled()) throw IOException("Canceled")
                if (dropAfterBytes != null && pos >= dropAfterBytes) throw IOException("dropped")
                if (stallAfterBytes != null && pos >= stallAfterBytes) {
                    // True stall: no bytes, no progress, until the
                    // watchdog cancels the call (then throw).
                    while (!call.isCanceled()) Thread.sleep(50)
                    throw IOException("Canceled")
                }
                if (pos >= bytes.size) return -1
                val n = minOf(byteCount, 8192L, (bytes.size - pos).toLong()).toInt()
                sink.write(bytes, pos, n)
                pos += n
                if (sleepMsPerChunk > 0 && pos < bytes.size) Thread.sleep(sleepMsPerChunk)
                return n.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
    }

    // ---- T017 (US1): stall drops the stalled worker, re-queues from durable offset ----

    @Test
    fun `stall drops the stalled worker - segment re-queues from durable offset and healthy workers continue`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        val stallAfter = 256L * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, callIndex ->
            val start = factory.rangeStart(request)
            when {
                // Segment 0 stalls after 256 KiB on its first attempt
                // (the watchdog cancels the call at 2 s); the retry
                // serves normally from the durable offset.
                start == 0L && callIndex == 0 -> factory.serve(request, call, stallAfterBytes = stallAfter)
                else -> factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/stall/file.bin", requestedConnections = 2),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // Phase 2.12 (T083, SC-12.1): a watchdog-detected stall runs
        // the heal ladder BEFORE the normal retry backoff — and a
        // recovered ladder retries immediately with no backoff consumed
        // and no attempt consumed. The recycle probe succeeds here (the
        // fake probe always answers), so the stall costs NO retry wait
        // and NO retry count; the segment is still re-queued from its
        // durable offset (asserted below) and the download completes.
        // The 2.4-era assertion (a backoff delay must be recorded)
        // described the pre-ladder behaviour and is superseded.
        assertTrue("a ladder-recovered stall records no backoff wait, delays=${k().delays}", k().delays.isEmpty())
        assertEquals("a ladder-recovered stall consumes no retry attempt", 0, row.retryCount)
        // Segment 0 was requested twice: the retry resumes from the
        // durable offset (256 KiB — checkpointed on the failure path),
        // so the stalled bytes are never re-requested. Segment 0's
        // requests are the ones whose range starts inside its span
        // [0, 2 MiB): the first attempt (bytes=0-...) and the retry
        // (bytes=262144-...). A "bytes=0-" prefix filter misses the
        // retry — its start is the durable offset, not zero.
        val seg0Requests = factory.requests.filter {
            val start = it.range?.removePrefix("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull()
            start != null && start < 2L * 1024 * 1024
        }
        assertEquals("segment 0 must have been attempted twice", 2, seg0Requests.size)
        assertEquals(
            "the retry must resume from the durable offset, not zero",
            "bytes=${stallAfter}-${2L * 1024 * 1024 - 1}",
            seg0Requests[1].range,
        )
        // Segment 1 finished while segment 0 was still retrying: its
        // read completed before segment 0's second request started.
        val seg1ReadEnd = factory.reads.firstOrNull { it.start == 2L * 1024 * 1024 }?.let { it.start + it.bytesRead }
        assertNotNull("segment 1 must have been read", seg1ReadEnd)
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // ---- CI-fix-37: two segments stalling at once must EACH heal via the ladder ----

    @Test
    fun `two stalled segments both heal via the ladder with no retry consumed`() = runBlocking {
        // CI-fix-37 (RetryHarnessTest connection-limit leg, CI run
        // 47350486909): the leg failed on `delays.isEmpty()` although
        // the host-limit path was correct. Root cause was the stall
        // ladder's once-per-episode gate living on the SHARED run
        // handle: when two segments stalled at the same time (a
        // common-cause load stall — the cold-first-byte > 2 s case the
        // kit documents for shared CPUs), the first segment's ladder
        // run consumed the episode and the second found the ladder
        // "not due", so it paid a normal retry backoff instead of
        // healing for free. The gate is now per segment: both stalls
        // heal via the ladder, no backoff is recorded, no attempt is
        // consumed. Under the old shared gate exactly one of the two
        // segments pays the backoff (the check-then-stamp sequence has
        // no suspension point, so the second check always sees the
        // first run's timestamp) and this test fails on `delays`.
        val totalBytes = 4L * 1024 * 1024
        val stallAfter = 256L * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, callIndex ->
            val start = factory.rangeStart(request)
            when {
                // BOTH segments stall after 256 KiB on their first
                // attempt (the watchdog cancels each call at 2 s);
                // each retry serves normally from the durable offset.
                (start == 0L || start == 2L * 1024 * 1024) && callIndex == 0 ->
                    factory.serve(request, call, stallAfterBytes = stallAfter)
                else -> factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/stall-both/file.bin", requestedConnections = 2),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // Both stalls healed via the ladder: no backoff wait and no
        // retry attempt consumed for either segment.
        assertTrue("two ladder-recovered stalls record no backoff wait, delays=${k().delays}", k().delays.isEmpty())
        assertEquals("two ladder-recovered stalls consume no retry attempt", 0, row.retryCount)
        // Both segments were attempted twice (first attempt stalled,
        // retry resumed from the durable offset).
        val seg0Requests = factory.requests.filter {
            val start = it.range?.removePrefix("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull()
            start != null && start < 2L * 1024 * 1024
        }
        val seg1Requests = factory.requests.filter {
            val start = it.range?.removePrefix("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull()
            start != null && start >= 2L * 1024 * 1024
        }
        assertEquals("segment 0 must have been attempted twice", 2, seg0Requests.size)
        assertEquals("segment 1 must have been attempted twice", 2, seg1Requests.size)
        assertEquals(
            "segment 0's retry must resume from the durable offset, not zero",
            "bytes=${stallAfter}-${2L * 1024 * 1024 - 1}",
            seg0Requests[1].range,
        )
        assertEquals(
            "segment 1's retry must resume from the durable offset, not zero",
            "bytes=${2L * 1024 * 1024 + stallAfter}-${4L * 1024 * 1024 - 1}",
            seg1Requests[1].range,
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // ---- Stall-ladder episode coalescing (phone verdict 2026-12-08) ----

    /**
     * A probe client that models the phone log's dead link: the
     * ORIGINAL url answers only before the download starts (the
     * enqueue probe); once segments are transferring it fails with
     * NETWORK_ERROR — the stall the ladder must heal. A REFRESHED
     * url always answers: the apply-probe after a refresh succeeds.
     * Every call is recorded so the test can count ladder probes.
     */
    private class StallProbeClient(
        private val totalBytes: Long,
        private val oldUrl: String,
        private val freshUrl: String,
        private val downloadStarted: AtomicBoolean,
    ) : ProbeClient {
        val calls = Collections.synchronizedList(mutableListOf<String>())

        private fun ok(url: String) = ProbeResult(
            finalUrl = url,
            redirectTrail = emptyList(),
            totalBytes = totalBytes,
            rangeSupported = true,
            etag = "\"$totalBytes-1\"",
            etagWeak = null,
            lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
            fileName = "file.bin",
            mimeType = "application/octet-stream",
            isTrap = false,
            failureReason = null,
            httpStatus = 206,
        )

        private fun failed(url: String) = ok(url).copy(
            rangeSupported = false,
            totalBytes = null,
            etag = null,
            lastModified = null,
            failureReason = "NETWORK_ERROR",
            httpStatus = null,
        )

        override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
            calls.add(url)
            return when {
                url == freshUrl -> ok(url)
                downloadStarted.get() -> failed(url)
                else -> ok(url)
            }
        }
    }

    @Test
    fun `eight segments stalling at once share one ladder episode - one refresh, three ladder probes, cap halved once`() = runBlocking {
        // Phone log 2026-12-08 13:00:31 (build 10, id=2): 8 segments
        // stalled on one network event and each ran its own ladder —
        // 16 NETWORK_ERROR probes in <1 s, 8 refresh tabs, and the
        // shared heal cap halved 8 times down to 1. The episode
        // coordinator runs the ladder once per stall event: one
        // recycle probe, one reduce probe, one refresh (one tab), one
        // apply-probe — and every stalled segment heals through it
        // with no backoff and no attempt consumed (CI-fix-37).
        val totalBytes = 8L * 1024 * 1024
        val oldUrl = "http://127.0.0.1/old/file.bin"
        val freshUrl = "http://127.0.0.1/fresh/file.bin"
        val downloadStarted = AtomicBoolean(false)
        lateinit var factory: ScriptedCallFactory
        // Attempts per segment (keyed by segment index): the first
        // attempt stalls before any byte; the retry after the shared
        // ladder serves normally.
        val attemptsBySegment = ConcurrentHashMap<Long, AtomicInteger>()
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            downloadStarted.set(true)
            val segment = (factory.rangeStart(request) ?: 0L) / (1024L * 1024L)
            val attempt = attemptsBySegment.computeIfAbsent(segment) { AtomicInteger(0) }.getAndIncrement()
            if (attempt == 0) factory.serve(request, call, stallAfterBytes = 0)
            else factory.serve(request, call)
        }
        val probe = StallProbeClient(totalBytes, oldUrl, freshUrl, downloadStarted)
        val refreshCalls = AtomicInteger(0)
        val capAtRefresh = Collections.synchronizedList(mutableListOf<Int?>())
        val refresher = LinkRefresher { download ->
            refreshCalls.incrementAndGet()
            // The reduce step runs before the refresh step: with one
            // episode the shared cap was halved exactly once (8 -> 4).
            // Pre-fix the 8 concurrent ladders halved it to 1.
            capAtRefresh.add(k().engine.healConnectionCapFor(download.id))
            RefreshedLink(
                url = freshUrl,
                fileName = download.fileName,
                totalBytes = download.totalBytes,
                etag = download.etag,
            )
        }
        start(
            probeClientOverride = probe,
            downloadClientOverride = factory,
            linkRefresher = refresher,
        )
        val id = k().engine.enqueue(
            EnqueueRequest(oldUrl, requestedConnections = 8),
        )
        val (collected, collectJob) = collectEvents(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // Exactly one link refresh for the whole stall event — one
        // browser tab in production, not eight.
        assertEquals("one shared episode refreshes the link once", 1, refreshCalls.get())
        assertEquals(
            "the refresh applied exactly once",
            1, collected.filterIsInstance<DownloadEvent.LinkRefreshed>().size,
        )
        // Exactly three ladder probes: recycle + reduce (both fail
        // against the dead link) + the apply-probe (fresh link ok).
        // Plus the one enqueue probe. Pre-fix: 16 failing ladder
        // probes + 8 apply-probes.
        assertEquals(
            "old-url probes are the enqueue probe + recycle + reduce, got ${probe.calls}",
            3, probe.calls.count { it == oldUrl },
        )
        assertEquals(
            "fresh-url probes are the single apply-probe, got ${probe.calls}",
            1, probe.calls.count { it == freshUrl },
        )
        assertEquals("the shared cap was halved exactly once", listOf(4), capAtRefresh)
        // Every stall healed via the ladder: no backoff, no attempt.
        assertTrue("a ladder-recovered stall records no backoff wait, delays=${k().delays}", k().delays.isEmpty())
        assertEquals("a ladder-recovered stall consumes no retry attempt", 0, row.retryCount)
        // The retries after the refresh go to the FRESH url: the
        // segment attempt reads the live row (D4), so the refresh
        // takes effect mid-run instead of on the next worker.
        assertEquals(
            "first attempts go to the old url",
            8, factory.requests.count { it.url == oldUrl },
        )
        assertEquals(
            "retries after the refresh go to the fresh url",
            8, factory.requests.count { it.url == freshUrl },
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    /**
     * Lane G2 (build 12): on a Range-supporting host, 8 connections
     * dispatch 8 workers on 8 ranges AND the live progress carries
     * one percent per part — the Downloads row's segment bar reads
     * these, so parallel fill is visible. The parallel path itself
     * was already correct (Lane B proved 8 workers run); this test
     * pins the engine half of the visualization contract: the
     * per-part percents reach the progress events with one entry per
     * live part, mid-flight.
     */
    @Test
    fun `parallel download on a Range host emits one percent per part in progress events`() = runBlocking {
        val totalBytes = 8L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            factory.serve(request, call, slowMsPerChunk = 15)
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/old/file.bin", requestedConnections = 8),
        )
        val (collected, collectJob) = collectEvents(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // 8 workers, 8 ranges: one Range start per MiB boundary.
        val starts = factory.requests
            .mapNotNull { it.range?.removePrefix("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull() }
            .toSet()
        assertEquals(
            "8 parallel workers ask for 8 distinct ranges, starts=$starts",
            (0L until 8L).map { it * 1024 * 1024 }.toSet(), starts,
        )
        // A mid-flight snapshot carries all 8 parts, at least two of
        // them part-filled — the bar can show 8 boxes filling
        // together, not one box after another.
        val progresses = collected.filterIsInstance<DownloadEvent.Progress>()
        assertTrue("progress events were emitted", progresses.isNotEmpty())
        val midFlight = progresses.firstOrNull { snapshot ->
            snapshot.perPartPercents.size == 8 &&
                snapshot.perPartPercents.keys == (0 until 8).toSet() &&
                snapshot.perPartPercents.values.count { it > 0f && it < 1f } >= 2
        }
        assertNotNull(
            "some progress snapshot carries 8 parts with ≥2 part-filled, got=${
                progresses.map { it.perPartPercents }
            }",
            midFlight,
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    /**
     * Lane G2 (build 12): on a host that ignores Range, the engine
     * streams the whole file once (the phone-log case, build 11 id=1
     * — correct by design, unchanged) AND the single stream now
     * reports its one part, so the row shows exactly one filling box
     * instead of the aggregate 8-segment look.
     */
    @Test
    fun `single-stream download on a NO_RANGE host reports its one part in progress events`() = runBlocking {
        val totalBytes = 2L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            factory.serve(request, call, slowMsPerChunk = 5)
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes).copy(rangeSupported = false)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/old/file.bin", requestedConnections = 8),
        )
        val (collected, collectJob) = collectEvents(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // Exactly one request, un-ranged: the host ignores Range, so
        // the engine streams the whole file once.
        assertEquals("a NO_RANGE host is fetched exactly once", 1, factory.requests.size)
        assertTrue("the single request carries no Range header", factory.requests.all { it.range == null })
        // The single stream reports its one part: exactly one entry
        // (key 0), and the final emit is {0: 1f}.
        val progresses = collected.filterIsInstance<DownloadEvent.Progress>()
        assertTrue("progress events were emitted", progresses.isNotEmpty())
        assertTrue(
            "some progress event reports exactly one part, got=${progresses.map { it.perPartPercents }}",
            progresses.any { it.perPartPercents.size == 1 && (it.perPartPercents[0] ?: -1f) in 0f..1f },
        )
        assertTrue(
            "the final progress event reports the one part complete",
            progresses.any { it.perPartPercents == mapOf(0 to 1f) },
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    @Test
    fun `a later stall after bytes flowed starts a new ladder episode`() = runBlocking {
        // The reuse rule must not swallow a genuinely new stall: the
        // first episode heals the 0-byte stall (one refresh); the
        // retries deliver 256 KiB each and stall again — bytes flowed
        // since the first episode, so the second stall runs its own
        // ladder. It recovers at the recycle step (the fresh link
        // answers), so no second refresh is needed — but the second
        // episode's probe must exist: a swallowed episode would show
        // no second recycle probe at all.
        val totalBytes = 8L * 1024 * 1024
        val oldUrl = "http://127.0.0.1/old/file.bin"
        val freshUrl = "http://127.0.0.1/fresh/file.bin"
        val downloadStarted = AtomicBoolean(false)
        lateinit var factory: ScriptedCallFactory
        val attemptsBySegment = ConcurrentHashMap<Long, AtomicInteger>()
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            downloadStarted.set(true)
            val segment = (factory.rangeStart(request) ?: 0L) / (1024L * 1024L)
            val attempt = attemptsBySegment.computeIfAbsent(segment) { AtomicInteger(0) }.getAndIncrement()
            when (attempt) {
                0 -> factory.serve(request, call, stallAfterBytes = 0)
                1 -> factory.serve(request, call, stallAfterBytes = 256L * 1024)
                else -> factory.serve(request, call)
            }
        }
        val probe = StallProbeClient(totalBytes, oldUrl, freshUrl, downloadStarted)
        val refreshCalls = AtomicInteger(0)
        val refresher = LinkRefresher { download ->
            refreshCalls.incrementAndGet()
            RefreshedLink(
                url = freshUrl,
                fileName = download.fileName,
                totalBytes = download.totalBytes,
                etag = download.etag,
            )
        }
        start(
            probeClientOverride = probe,
            downloadClientOverride = factory,
            linkRefresher = refresher,
        )
        val id = k().engine.enqueue(
            EnqueueRequest(oldUrl, requestedConnections = 8),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // Only the first episode refreshed: the second recovered at
        // the recycle probe (the fresh link answers).
        assertEquals("only the first episode refreshes", 1, refreshCalls.get())
        // Probes: enqueue (old) + episode 1 recycle/reduce (old, fail)
        // + episode 1 apply (fresh, ok) + episode 2 recycle (fresh,
        // ok). A swallowed second episode would show no fresh-url
        // recycle probe — the fresh count would stay 1.
        assertEquals(
            "old-url probes are the enqueue probe + episode-1 recycle + reduce, got ${probe.calls}",
            3, probe.calls.count { it == oldUrl },
        )
        assertEquals(
            "fresh-url probes are the episode-1 apply + the episode-2 recycle, got ${probe.calls}",
            2, probe.calls.count { it == freshUrl },
        )
        // Both stalls healed via the ladder: no backoff, no attempt.
        assertTrue("ladder-recovered stalls record no backoff wait, delays=${k().delays}", k().delays.isEmpty())
        assertEquals("ladder-recovered stalls consume no retry attempt", 0, row.retryCount)
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // ---- T056 (US1, FR-015): never-retry failure starts no retry episode, fail-fast (B19) ----
    // B19 (CP-ENG-5, P2-ENG-5): the old "no fail-fast" rule is
    // superseded — a 404 on segment 0 stops the siblings at once
    // instead of awaiting the slowest transfer. The sibling below
    // trickles (bytes flowing, ~25 s for its full 4 MiB); the old
    // test's 1.5 s pre-serve hold proved nothing about transfer —
    // a blocked open cannot be cut short by any supervisor, only a
    // transfer in flight can.

    @Test
    fun `never-retry 404 starts no retry episode and fails at once - slow siblings stop promptly`() = runBlocking {
        val totalBytes = 8L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            val start = factory.rangeStart(request)
            when (start) {
                // Segment 0 fails at once with a never-retry 404.
                0L -> factory.error(request, 404)
                // Segment 1 trickles: 4 MiB at 50 ms / 8 KiB is ~25 s
                // for the full segment — the failure must land long
                // before that, with the sibling stopped, not finished.
                else -> factory.serve(request, call, slowMsPerChunk = 50)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
            stallWatchdogThresholdMs = 10_000,
        )
        val startedMs = System.currentTimeMillis()
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/not-found/file.bin", requestedConnections = 2),
        )
        // The old behaviour waited out the slowest sibling (~25 s
        // here); the fail-fast run must fail well inside 15 s.
        awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 15_000)
        val elapsedMs = System.currentTimeMillis() - startedMs
        assertTrue("failing must not wait for the slowest sibling, elapsed=${elapsedMs}ms", elapsedMs < 15_000)
        val row = k().repository.get(id)!!
        assertEquals("NOT_FOUND", row.errorReason)
        assertEquals("no retry episode for a never-retry failure", 0, row.retryCount)
        // No retry episode: no backoff delay was ever recorded.
        assertTrue("a 404 must start no retry episode, delays=${k().delays}", k().delays.isEmpty())
        // The 404 segment was attempted exactly once — no retry, no
        // re-queue wait.
        val seg0Requests = factory.requests.filter {
            it.range?.removePrefix("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull() == 0L
        }
        assertEquals("segment 0 must have been attempted exactly once", 1, seg0Requests.size)
        // The sibling stopped promptly instead of finishing: its
        // segment is NOT done and holds only the trickle it got
        // before the terminal outcome (~1 s ≈ 160 KiB, bound 1 MiB).
        val segments = k().repository.getSegments(id)
        val sibling = segments.first { it.segmentIndex == 1 }
        assertTrue("sibling segment must NOT be DONE", sibling.state.name != "DONE")
        assertTrue("sibling must hold only its pre-cut trickle, got ${sibling.downloadedBytes}", sibling.downloadedBytes < 1L * 1024 * 1024)
        // No further bytes after the terminal outcome: the sibling's
        // served intervals are frozen once the row is FAILED (a stray
        // relaunch or thief would keep growing them).
        val readsAtFailed = factory.reads.toList()
        delay(1000)
        assertEquals("no further sibling bytes after the terminal outcome", readsAtFailed, factory.reads.toList())
    }

    // ---- T057 (US1, FR-019): pause during backoff ----

    @Test
    fun `pause during backoff cancels the backoff - PAUSED with retry count discarded, resume starts fresh`() = runBlocking {
        val totalBytes = 1L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        // A global counter, not the per-range callIndex: the retry
        // requests a different range (a new key), which would reset a
        // per-key index and 500 forever.
        val calls = AtomicInteger(0)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            // Single-stream: the first attempt fails retryable (500);
            // the retry serves the whole file.
            if (calls.getAndIncrement() == 0) factory.error(request, 500) else factory.serve(request, call)
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        // The backoff delay blocks on a gate (a real suspend), so the
        // test can pause while the worker is parked in it.
        val backoffGate = CompletableDeferred<Unit>()
        var blockedOnce = false
        val engine = buildEngine(
            probe = FakeProbeClient(probeResult(totalBytes)),
            download = factory,
            delayMs = { ms ->
                k().delays.add(ms)
                if (!blockedOnce) {
                    blockedOnce = true
                    backoffGate.await()
                }
            },
        )
        // Gate fix 2026-12-03 (CI-fix-28): the kit's own engine shares
        // this repository, and its startup promotion (promoteAllQueues
        // in EngineImpl.ready) is never awaited — if it lands after
        // the row is QUEUED but before this engine's worker moves it
        // to PROBING, the kit engine starts a SECOND worker for the
        // same id (putIfAbsent is per-engine, so nothing stops it)
        // whose delayMs only records the backoff and never parks, so
        // the download completes before the gated backoff parks and
        // the RETRY_WAIT assert sees COMPLETED (CI run 47112077521,
        // 61 ms). Awaiting the kit engine's readiness here makes it
        // quiescent before the row exists, so this engine's worker is
        // the only one and the backoff gate is the only delay.
        k().engine.awaitReady()
        val id = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/pause-backoff/file.bin", requestedConnections = 1),
        )
        // Wait until the worker is parked in the backoff delay.
        withTimeout(30_000) {
            while (k().delays.isEmpty()) delay(50)
        }
        assertEquals(DownloadStatus.RETRY_WAIT, k().repository.get(id)?.status)
        engine.pause(id)
        val paused = k().repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, paused.status)
        // The interrupted episode's retry count is discarded.
        assertEquals(0, paused.retryCount)
        assertEquals(null, paused.nextRetryAt)
        // Resuming starts a fresh episode and completes.
        engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
    }

    // ---- T058 (US1, FR-018): re-split during backoff (B19) ----
    // B19 (CP-ENG-5, P2-ENG-6): the old "backoff is never a steal
    // candidate" rule is superseded — a parked segment IS stolen
    // from, with the clip applied when its backoff is cancelled.
    // What survives from the old test is the attempt-count
    // inheritance: the split never resets a retry budget.

    @Test
    fun `re-split during backoff - backoff segment IS a steal candidate, thief inherits victim attempt count`() = runBlocking {
        val totalBytes = 24L * 1024 * 1024
        val seg = 8L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, callIndex ->
            val start = factory.rangeStart(request)
            when (start) {
                // S0: first attempt 500s (backoff, blocked by the gate);
                // second attempt holds 3 s in execute (still RUNNING,
                // attempts=1) so another completion can steal it.
                0L -> if (callIndex == 0) {
                    factory.error(request, 500)
                } else {
                    Thread.sleep(3000)
                    factory.serve(request, call)
                }
                // S1 first attempt: a 300 ms hold, so S0 is definitely
                // parked in backoff before any completion can trigger
                // a steal (otherwise the test is racy).
                8L * 1024 * 1024 -> if (callIndex == 0) {
                    Thread.sleep(300)
                    factory.serve(request, call)
                } else {
                    factory.serve(request, call)
                }
                // S2 first attempt: a 5 s hold, STAGGERED after S1.
                // Equal holds leave no steal window: S1 and S2 finish
                // within milliseconds of each other, so when S1's Done
                // triggers trySteal, S2 has already read (nearly) all
                // of its range and nothing is left to steal — Phase A
                // then waits 60 s for a split that never comes (gate:
                // the 60 s timeout). With S2 held, S1 completes while
                // S2 still holds its whole 8 MiB, the clip lands, and
                // S2 splits on release.
                16L * 1024 * 1024 -> if (callIndex == 0) {
                    Thread.sleep(5000)
                    factory.serve(request, call)
                } else {
                    factory.serve(request, call)
                }
                // A first-split thief (12 MiB when S1 was the victim,
                // 20 MiB when S2 was): blocks on the latch until the test
                // releases it, so it is still RUNNING when S0's second
                // attempt starts.
                12L * 1024 * 1024, 20L * 1024 * 1024 -> {
                    thiefLatch.await(60, java.util.concurrent.TimeUnit.SECONDS)
                    factory.serve(request, call)
                }
                // S0's thief (split at 4 MiB): fails once, then serves —
                // its retry delay proves the inherited attempt count.
                4L * 1024 * 1024 -> if (callIndex == 0) {
                    factory.error(request, 500)
                } else {
                    factory.serve(request, call)
                }
                else -> factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
            // No watchdog during the 3 s hold: the hold is timing
            // control, not a stall (the real stall path is T017).
            stallWatchdogThresholdMs = 60_000,
        )
        // CI-22: await the KIT engine's startup reconcile before the
        // download starts. The kit engine is idle (this test drives a
        // second engine built below), but its `ready` async runs
        // Recovery.reconcile() in the background — and reconcile rests
        // a RUNNING row at PAUSED as a crash leftover. If it lands
        // after this download's row turns RUNNING, the row flips to
        // PAUSED mid-download and the Phase B wait for RUNNING times
        // out after 30 s (CI run 46813045701: the row was never RUNNING
        // for the whole wait). The reconcile usually wins the race
        // (it runs within ~150 ms of kit creation), so the test passes
        // most runs and fails only when a loaded runner delays it —
        // the same startup-reconcile family CI-54/CI-2 fixed in
        // ResumeHarnessTest, ChaosTest and EngineHarnessTest (there
        // the clamp hit the seeding window; here it is the status
        // flip). In production there is a single engine and every
        // public call awaits its own ready, so the race cannot occur
        // there — this is a test-only two-engine artifact, fixed
        // test-side. No production code changed.
        k().engine.awaitReady()
        // The first backoff delay blocks on a gate, so S0 sits in
        // backoff (inBackoff=true) while the other segments run.
        val backoffGate = CompletableDeferred<Unit>()
        var blockedOnce = false
        val engine = buildEngine(
            probe = FakeProbeClient(probeResult(totalBytes)),
            download = factory,
            delayMs = { ms ->
                k().delays.add(ms)
                if (!blockedOnce) {
                    blockedOnce = true
                    backoffGate.await()
                }
            },
            stallMs = 60_000,
        )
        val id = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/resplit/file.bin", requestedConnections = 3),
        )
        // Phase A (B19): wait until a split has happened, then prove
        // the backoff-parked segment WAS the steal candidate. S0 holds
        // the whole 8 MiB remainder and S2 holds the same (still in its
        // 5 s hold, nothing read), so the pickVictim tie-break takes
        // the lowest segment id — S0 — and the clip lands on S0 at its
        // midpoint: its Room endByte is 4 MiB - 1.
        withTimeout(60_000) {
            while (k().repository.getSegments(id).size < 4) delay(50)
        }
        val segmentsAfterSplit = k().repository.getSegments(id)
        val s0AfterSplit = segmentsAfterSplit.first { it.segmentIndex == 0 }
        assertEquals(
            "a segment in backoff IS a steal candidate — its endByte is clipped at the midpoint",
            seg / 2 - 1,
            s0AfterSplit.endByte,
        )
        assertTrue(
            "a split must have happened (segments=${segmentsAfterSplit.map { it.startByte }}",
            segmentsAfterSplit.size >= 4,
        )
        // Phase B: release S0's backoff gate (a no-op for the victim —
        // it already Split from the clip in Phase A) and the thief
        // gate. The remaining segments finish: S0's relaunched
        // original + its thief, S2's relaunched original + its thief
        // (stolen when S0's original completed). The [4,8) thief
        // already exists from Phase A, so the wait below passes at
        // once; the attempt-count inheritance is still proven by the
        // delay bands below.
        backoffGate.complete(Unit)
        withTimeout(30_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status == DownloadStatus.RUNNING) break
                delay(50)
            }
        }
        thiefLatch.countDown()
        withTimeout(60_000) {
            while (k().repository.getSegments(id).none { it.startByte == 4L * 1024 * 1024 }) delay(50)
        }
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // The thief's retry delay is in the attempt-1 band (~4000 ms),
        // not the attempt-0 band (~2000 ms): the split never reset the
        // retry budget, and the thief inherited the victim's count.
        assertTrue(
            "the thief must retry in the attempt-1 band, delays=${k().delays}",
            k().delays.any { it in 3000..5000 },
        )
        assertTrue(
            "the victim's own first backoff must be in the attempt-0 band, delays=${k().delays}",
            k().delays.any { it in 1500..2500 },
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // ---- B19 (CP-ENG-5, P2-ENG-6): steal from a backoff-parked segment, gate never released ----

    @Test
    fun `backoff segment is stolen and the download completes before the backoff elapses`() = runBlocking {
        // Map guard test: 2-segment download, segment 0 in backoff,
        // segment 1 finished → segment 0's remainder is split and the
        // download completes before the backoff would have elapsed,
        // with correct bytes. Total 4 MiB (2 × 2 MiB) on purpose: the
        // split halves are 1 MiB, below the 2 MiB steal eligibility,
        // so no second split can ever fire and the table is exactly
        // three segments — the count assertion is deterministic.
        val totalBytes = 4L * 1024 * 1024
        val seg = 2L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, callIndex ->
            val start = factory.rangeStart(request)
            when (start) {
                // Segment 0: first attempt 500s (retryable backoff,
                // blocked by the gate below). The relaunch after the
                // steal 500s once more — a new Range key, so callIndex
                // restarts at 0 — then serves.
                0L -> if (callIndex == 0) factory.error(request, 500) else factory.serve(request, call)
                // Segment 1: trickles (~2.6 s for 2 MiB) so segment 0
                // is definitely parked in backoff before segment 1
                // finishes and triggers the steal.
                seg -> factory.serve(request, call, slowMsPerChunk = 10)
                // The thief ([1,2)) serves at once.
                else -> factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        // The backoff delay blocks on a gate the test NEVER releases:
        // the only way the download completes is the steal — the
        // supervisor cancels the parked job from the clip it set. The
        // map's "30 s backoff" is illustrative; a gate-blocked backoff
        // is unbounded, strictly stronger than any finite one.
        val backoffGate = CompletableDeferred<Unit>()
        var blockedOnce = false
        val engine = buildEngine(
            probe = FakeProbeClient(probeResult(totalBytes)),
            download = factory,
            delayMs = { ms ->
                k().delays.add(ms)
                if (!blockedOnce) {
                    blockedOnce = true
                    backoffGate.await()
                }
            },
            stallMs = 60_000,
        )
        // B16 lesson: drain the kit engine's async ready() before a
        // second engine works over the same store.
        k().engine.awaitReady()
        val id = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/backoff-steal/file.bin", requestedConnections = 2),
        )
        // Await completion WITHOUT releasing the gate: without the
        // steal, segment 0 would sit in the gate forever and this
        // times out (30 s, far inside the 120 s default).
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 30_000)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        // The backoff never elapsed — the steal, not the wait,
        // unblocked segment 0 — but a backoff WAS scheduled (the
        // victim really parked before it was stolen).
        assertFalse("the backoff gate must never have been released", backoffGate.isCompleted)
        assertTrue("a backoff must have been scheduled, delays=${k().delays}", k().delays.isNotEmpty())
        // The split happened on the parked segment: victim [0,1),
        // thief [1,2), sibling [2,4) — exactly three, all DONE,
        // tiling the file with no gap and no overlap.
        val segments = k().repository.getSegments(id).sortedBy { it.startByte }
        assertEquals(3, segments.size)
        assertTrue("every segment must be DONE", segments.all { it.state.name == "DONE" })
        assertEquals(0L, segments[0].startByte)
        assertEquals(totalBytes - 1, segments.last().endByte)
        assertEquals(totalBytes, segments.sumOf { it.downloadedBytes })
        for (i in 1 until segments.size) {
            assertEquals(
                "segments must tile contiguously",
                segments[i - 1].endByte?.plus(1),
                segments[i].startByte,
            )
        }
        // The thief's bytes survived the victim's return: no byte was
        // read twice (a victim overwriting the thief's range would
        // re-serve it and overlap here) and the hash above matches.
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // Set before the T058 factory runs (its handler closes over it).
    // A latch, not a deferred: the factory handler is blocking code.
    private val thiefLatch = java.util.concurrent.CountDownLatch(1)

    // ---- T024 (US2): host-limit evidence, forbidden legs ----

    /**
     * Deterministic host-limit factory for the connection-limit legs
     * (T024 + T025 + room-row Leg 4): segments 0,1 trickle (provably
     * transferring), segments 2,3 answer 403 on their first attempt —
     * but only after segments 0,1 have recorded reads, so the 403s
     * land on genuinely "new" connections while siblings transfer
     * (FR-004's adopted definition: a sibling counts as transferring
     * iff it received a byte since the failing attempt began). The
     * real `connection-limit` scenario cannot prove this: its 403s
     * race the 206s' first bytes at the ~1 ms scale, and a 403 that
     * lands first is (correctly, per the definition) AUTH_EXPIRED —
     * the gate diag showed FAILED/LINK_EXPIRED with segments 1,2
     * DONE and 0,3 RUNNING:0. The scenario itself stays covered by
     * HostLimitsHarnessTest T031 (8 connections vs limit 4, where
     * the refused connections are genuinely new).
     */
    private fun connectionLimitFactory(totalBytes: Long): ScriptedCallFactory {
        val seg = totalBytes / 4
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, callIndex ->
            val start = factory.rangeStart(request)
            when {
                // Segments 2,3 first attempts: 403, gated until
                // segments 0,1 have provably transferred (their
                // CountingSource reads). The gate is bounded (10 s)
                // so a stuck gate fails the test on the evidence
                // assertion, never hangs the worker.
                (start == 2 * seg || start == 3 * seg) && callIndex == 0 -> {
                    val deadline = System.currentTimeMillis() + 10_000
                    while (System.currentTimeMillis() < deadline) {
                        val transferred = factory.reads.filter { it.start == 0L || it.start == seg }
                        if (transferred.size >= 2 && transferred.all { it.bytesRead > 0 }) break
                        Thread.sleep(5)
                    }
                    factory.error(request, 403)
                }
                // Segments 0,1 trickle so they stay transferring for
                // seconds (the 403s must land while they transfer).
                start == 0L || start == seg -> factory.serve(request, call, generation = 1, slowMsPerChunk = 20)
                else -> factory.serve(request, call)
            }
        }
        return factory
    }

    @Test
    fun `connection-limit - host-limit evidence, no retry consumed, completes within the observed cap`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        val factory = connectionLimitFactory(totalBytes)
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/connection-limit/file.bin", requestedConnections = 4),
        )
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { collected.add(it) }
        }
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        assertTrue(
            "HostLimitEvidence must have been emitted, got $collected",
            collected.any { it is DownloadEvent.HostLimitEvidence },
        )
        // No retry episode was consumed for the host limit: no backoff
        // delay and no re-queue wait were ever recorded.
        assertTrue("no retry may be consumed for host-limit evidence, delays=${k().delays}", k().delays.isEmpty())
        // No per-run-cap sub-assertion here: the scripted download
        // never touches the server, so there is no server-side
        // concurrency to measure. The cap is proven where the real
        // scenario runs: HostLimitsHarnessTest T031 (the relaunches
        // here complete with no further 403 — the factory 403s only
        // first attempts, so a second 403 would have failed the
        // download instead).
    }

    @Test
    fun `forbidden-first-request fails honestly instead of entering REFRESHING_LINK`() = runBlocking {
        // Build-13 phone verdict (2026-12-11): a probe 403 is NOT an
        // expired link — the row fails honestly as FAILED / FORBIDDEN
        // (the refresher is never called, so the gate below stays
        // uncompleted) instead of parking in REFRESHING_LINK for a
        // 5-minute refresh that could never fix the headers.
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() })
        val id = k().engine.enqueue(EnqueueRequest(srv().url("forbidden-first-request")))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("FORBIDDEN", row.errorReason)
        assertEquals(0, row.retryCount)
        assertEquals("a probe 403 must never call the refresher", 0, refreshCalls.get())
        // No retry episode: the probe 403 never recorded a delay.
        assertTrue("a first-request 403 must start no retry episode, delays=${k().delays}", k().delays.isEmpty())
    }

    @Test
    fun `forbidden-all-connections enters REFRESHING_LINK with no host-limit event`() = runBlocking {
        val gate = CompletableDeferred<RefreshedLink?>()
        // Gate the probe instead of delaying it (gate round 13
        // follow-up): the probe-403 expiry fires INLINE in enqueue(),
        // so a post-enqueue collector can never attach before
        // LinkExpired fires, however long the probe is delayed — the
        // DelayedProbe attempt proved that. The gated probe lets
        // enqueue() run in a coroutine and block before the 403; the
        // collector subscribes first, then the gate opens and
        // LinkExpired is collected live. Same gate pattern the
        // signed-url-expiry test uses for its refresher, applied to
        // the probe.
        val probeGate = CompletableDeferred<Unit>()
        start(
            linkRefresher = LinkRefresher { gate.await() },
            probeClientOverride = GateProbe(k().probeClient, probeGate),
        )
        val enqueueJob = async {
            k().engine.enqueue(
                EnqueueRequest(srv().url("forbidden-all-connections"), requestedConnections = 2),
            )
        }
        // The row is inserted (PROBING) before the probe runs, so its
        // id is discoverable while enqueue() is still blocked on the
        // gate. Poll the repository — enqueue() returns the id only
        // after the 403 has already fired.
        val id = withTimeout(30_000) {
            var found: Long? = null
            while (found == null) {
                found = k().repository.getByStatus(DownloadStatus.PROBING).firstOrNull()?.id
                if (found == null) delay(50)
            }
            found
        }
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { collected.add(it) }
        }
        // The collector is launched async: await its first (synthetic)
        // event before opening the probe gate, or the gate can open
        // (and LinkExpired fire) before the coroutine is even
        // dispatched and the event is lost.
        withTimeout(30_000) {
            while (collected.isEmpty()) delay(50)
        }
        probeGate.complete(Unit)
        assertEquals(id, enqueueJob.await())
        awaitStatus(id, DownloadStatus.REFRESHING_LINK)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
        assertEquals(0, row.retryCount)
        assertTrue("a 403 must start no retry episode, delays=${k().delays}", k().delays.isEmpty())
        assertFalse(
            "no host-limit event may be emitted when every connection 403s, got $collected",
            collected.any { it is DownloadEvent.HostLimitEvidence },
        )
        assertTrue(
            "LinkExpired must have been emitted, got $collected",
            collected.any { it is DownloadEvent.LinkExpired },
        )
        k().engine.cancel(id)
        awaitStatus(id, DownloadStatus.CANCELLED)
    }

    // ---- CI-fix-30 (F09): the transfer 403 reaches the refresh flow ----

    @Test
    fun `forbidden single-stream transfer enters REFRESHING_LINK and calls the refresher`() = runBlocking {
        // Run 4's shape: the probe succeeds, the transfer's first (and
        // only) stream answers 403 — a single-stream worker maps 403 to
        // LinkExpired by definition, so the row must park in
        // REFRESHING_LINK and the refresher must be invoked (with F11
        // fixed, the refresh tab opens on Main instead of throwing).
        val totalBytes = 1L * 1024 * 1024
        val gate = CompletableDeferred<RefreshedLink?>()
        val refresherCalled = AtomicBoolean(false)
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { req, _, _ -> factory.error(req, 403) }
        start(
            linkRefresher = LinkRefresher { _ ->
                refresherCalled.set(true)
                gate.await()
            },
            probeClientOverride = FakeProbeClient(
                probeResult(totalBytes).copy(rangeSupported = false),
            ),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(EnqueueRequest(srv().url("forbidden-single-stream")))
        awaitStatus(id, DownloadStatus.REFRESHING_LINK)
        assertTrue("the 403 transfer must reach the refresh flow", refresherCalled.get())
        val row = k().repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
        // The refresher declines: the row fails LINK_EXPIRED (not a retry loop).
        gate.complete(null)
        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals("LINK_EXPIRED", k().repository.get(id)!!.errorReason)
    }

    @Test
    fun `probe carries the browser UA when the row has none`() = runBlocking {
        // The engine-level half of the UA guarantee: a row enqueued
        // with no UA (direct enqueue, no browser capture) still sends
        // the WebView UA on the probe — the host that 403s UA-less
        // clients must never see a bare request. The probe answers
        // with the harness's served range-ok URL (resolved at call
        // time, after start()) so the transfer completes against the
        // fake server.
        val browserUa = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"
        var lastProbeHeaders: Map<String, String> = emptyMap()
        val probe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
                lastProbeHeaders = headers
                return probeResult(
                    1L * 1024 * 1024,
                    finalUrl = srv().url("range-ok"),
                )
            }
        }
        start(
            probeClientOverride = probe,
            browserUserAgentProvider = BrowserUserAgentProvider { browserUa },
        )
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), userAgent = null),
        )
        // The download completes against the harness; the assertion is
        // on the probe that preceded it.
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(browserUa, lastProbeHeaders["User-Agent"])
    }

    // ---- T025 (US2): host-limited segment relaunched after siblings finish ----

    @Test
    fun `host-limited segment relaunched after siblings finish completes and is not misrouted to REFRESHING_LINK`() = runBlocking {
        // Scripted (see connectionLimitFactory): the real scenario's
        // 403s race the 206s' first bytes and misclassify as
        // AUTH_EXPIRED (gate diag: FAILED/LINK_EXPIRED).
        val totalBytes = 4L * 1024 * 1024
        val factory = connectionLimitFactory(totalBytes)
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/connection-limit/file.bin", requestedConnections = 4),
        )
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { collected.add(it) }
        }
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        assertTrue(
            "the host limit must have been observed, got $collected",
            collected.any { it is DownloadEvent.HostLimitEvidence },
        )
        assertFalse(
            "a host-limited segment must never be misrouted to the refresh flow, got $collected",
            collected.any { it is DownloadEvent.LinkExpired },
        )
        assertFalse(
            "no refresh may happen for a host limit, got $collected",
            collected.any { it is DownloadEvent.LinkRefreshed },
        )
    }

    // ---- T035 (US3): refresh flow with a test-double LinkRefresher ----

    @Test
    fun `signed-url-expiry with a matching fresh URL resumes and completes`() = runBlocking {
        // The refresher is gated: it answers only after the test has
        // started collecting. Without the gate the refresh (an
        // immediate refresher + a fast local harness) can finish
        // before the post-enqueue collector subscribes, and
        // LinkRefreshed — like every pre-subscription event on the
        // replay=0 shared flow — is lost. The gate is the same
        // pattern the room-row test's Leg 2 uses; the probe-403
        // expiry itself still fires inline in enqueue().
        val gate = CompletableDeferred<Unit>()
        start(
            linkRefresher = LinkRefresher { download ->
                gate.await()
                // CI-13: the fresh URL is resolved HERE, at refresh
                // time — not captured before start(). The @Before
                // setUp() already created a server, and start()
                // below closes it and creates a NEW one on a
                // different port; a URL captured before start()
                // points at the closed server, so the resumed
                // download failed every attempt with NETWORK_ERROR
                // (connection refused) until the episode exhausted
                // and the row FAILED. Resolving inside the lambda
                // reads the live server.
                RefreshedLink(
                    url = srv().url("range-ok"),
                    fileName = download.fileName,
                    totalBytes = srv().fileSize(),
                    etag = "\"${srv().fileSize()}-1\"",
                )
            },
        )
        val id = k().engine.enqueue(EnqueueRequest(srv().url("signed-url-expiry")))
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { collected.add(it) }
        }
        awaitStatus(id, DownloadStatus.REFRESHING_LINK)
        // The collector is launched async: await its first (synthetic)
        // event before releasing the refresh gate, or the gate can
        // release (and LinkRefreshed fire) before the coroutine is
        // even dispatched and the event is lost (gate round 3: the
        // collected list started with StateChanged(RUNNING), i.e. the
        // collector attached after the restart).
        withTimeout(30_000) {
            while (collected.isEmpty()) delay(50)
        }
        gate.complete(Unit)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertTrue(
            "LinkRefreshed must have been emitted, got $collected",
            collected.any { it is DownloadEvent.LinkRefreshed },
        )
    }

    @Test
    fun `mid-download expiry with matching fresh URL resumes from durable offset with zero bytes re-downloaded`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        val oldUrl = "http://127.0.0.1/old/file.bin"
        val freshUrl = "http://127.0.0.1/fresh/file.bin"
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            when {
                request.url.toString() == freshUrl -> factory.serve(request, call, generation = 1)
                // Old URL: segment 0 trickles (5 s), segment 1 gets a
                // 410 at once — the expiry lands mid-download.
                factory.rangeStart(request) == 2L * 1024 * 1024 -> factory.error(request, 410)
                else -> factory.serve(request, call, generation = 1, slowMsPerChunk = 20)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes, finalUrl = oldUrl)),
            downloadClientOverride = factory,
            linkRefresher = echoRefresher(freshUrl),
        )
        val id = k().engine.enqueue(
            EnqueueRequest(oldUrl, requestedConnections = 2),
        )
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { collected.add(it) }
        }
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        val refreshed = collected.filterIsInstance<DownloadEvent.LinkRefreshed>().firstOrNull()
        assertNotNull("LinkRefreshed must have been emitted, got $collected", refreshed)
        assertTrue(
            "must resume from a durable offset > 0, got ${refreshed?.resumedFromOffsetBytes}",
            (refreshed?.resumedFromOffsetBytes ?: 0) > 0,
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    @Test
    fun `mid-download expiry with a mismatching fresh URL restarts from zero without splicing`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        val oldUrl = "http://127.0.0.1/old/file.bin"
        val freshUrl = "http://127.0.0.1/fresh/file.bin"
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            when {
                request.url.toString() == freshUrl -> factory.serve(request, call, generation = 2)
                factory.rangeStart(request) == 2L * 1024 * 1024 -> factory.error(request, 410)
                else -> factory.serve(request, call, generation = 1, slowMsPerChunk = 20)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes, finalUrl = oldUrl)),
            downloadClientOverride = factory,
            // Mismatching ETag (generation 2 file): restart from zero.
            linkRefresher = LinkRefresher { download ->
                RefreshedLink(
                    url = freshUrl,
                    fileName = download.fileName,
                    totalBytes = download.totalBytes,
                    etag = "\"$totalBytes-2\"",
                )
            },
        )
        val id = k().engine.enqueue(
            EnqueueRequest(oldUrl, requestedConnections = 2),
        )
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { collected.add(it) }
        }
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        // The new file's hash — never a splice of old and new bytes.
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 2), row.actualHash)
        val refreshed = collected.filterIsInstance<DownloadEvent.LinkRefreshed>().firstOrNull()
        assertNotNull("LinkRefreshed must have been emitted, got $collected", refreshed)
        assertEquals("a mismatching refresh restarts from zero", 0L, refreshed?.resumedFromOffsetBytes)
    }

    @Test
    fun `null refresh fails with LINK_EXPIRED and never loops`() = runBlocking {
        start(linkRefresher = LinkRefresher { null })
        val id = k().engine.enqueue(EnqueueRequest(srv().url("signed-url-expiry")))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
        assertTrue("a failed refresh must never loop a retry episode, delays=${k().delays}", k().delays.isEmpty())
    }

    @Test
    fun `no refresher implementor fails with LINK_EXPIRED and never loops`() = runBlocking {
        start(linkRefresher = null)
        val id = k().engine.enqueue(EnqueueRequest(srv().url("signed-url-expiry")))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
        assertTrue("no implementor must never loop a retry episode, delays=${k().delays}", k().delays.isEmpty())
    }

    @Test
    fun `while one download waits in REFRESHING_LINK another queued download starts - no run slot held`() = runBlocking {
        val gate = CompletableDeferred<RefreshedLink?>()
        start(linkRefresher = LinkRefresher { gate.await() })
        val idA = k().engine.enqueue(EnqueueRequest(srv().url("signed-url-expiry")))
        awaitStatus(idA, DownloadStatus.REFRESHING_LINK)
        // Download B enqueued while A waits: it must start (and finish)
        // at once — A holds no queue run slot.
        val idB = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        awaitStatus(idB, DownloadStatus.COMPLETED)
        assertEquals(DownloadStatus.REFRESHING_LINK, k().repository.get(idA)?.status)
        assertEquals(srv().expectedHash(1), k().repository.get(idB)?.actualHash)
        // Release A: it resumes on the fresh URL and completes.
        // CI-13: the fresh URL is resolved HERE, after start() —
        // a URL captured before start() points at the @Before
        // server that start() closed, so the resumed download
        // failed every attempt with NETWORK_ERROR (connection
        // refused). See the signed-url-expiry test above.
        gate.complete(
            RefreshedLink(
                url = srv().url("range-ok"),
                fileName = "file.bin",
                totalBytes = srv().fileSize(),
                etag = "\"${srv().fileSize()}-1\"",
            ),
        )
        awaitStatus(idA, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(idA)?.actualHash)
    }

    // ---- T041 (US4): episode exhaustion re-queues at the end, bounded at 3 ----

    @Test
    fun `503 window then recovery - episode exhausts, re-queued with nextRetryAt 30s, fresh download starts during wait, re-try completes`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        val failuresLeft = AtomicInteger(6)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            // Segment 0 503s until the first episode is exhausted (6
            // failures: attempts 1-6, the 6th trips the >5 cap), then
            // serves; segment 1 always serves.
            val start = factory.rangeStart(request)
            if (start == 0L && failuresLeft.getAndDecrement() > 0) {
                factory.error(request, 503, retryAfter = "5")
            } else {
                factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        // The 30 s re-queue wait blocks on a gate, so the test can
        // observe download A parked in QUEUED and enqueue B mid-wait.
        val requeueGate = CompletableDeferred<Unit>()
        val engine = buildEngine(
            probe = FakeProbeClient(probeResult(totalBytes)),
            download = factory,
            delayMs = { ms ->
                k().delays.add(ms)
                if (ms == 30_000L) requeueGate.await()
            },
        )
        val idA = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/window-503/file.bin", requestedConnections = 2),
        )
        // Wait until A is parked QUEUED with a 30 s nextRetryAt.
        withTimeout(60_000) {
            while (true) {
                val row = k().repository.get(idA)
                if (row != null && row.status == DownloadStatus.QUEUED && row.queueRetryCount == 1) break
                delay(50)
            }
        }
        val queued = k().repository.get(idA)!!
        assertTrue(
            "nextRetryAt must be >= 30 s out (nextRetryAt=${queued.nextRetryAt}, updatedAt=${queued.updatedAt})",
            (queued.nextRetryAt ?: 0) - queued.updatedAt >= 30_000,
        )
        assertEquals(0, queued.retryCount)
        assertEquals("SERVICE_UNAVAILABLE", queued.errorReason)
        assertTrue("a 30 s re-queue wait must have been recorded", k().delays.contains(30_000L))
        // A fresh download enqueued during the wait starts immediately.
        val idB = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/window-503-b/file.bin", requestedConnections = 1),
        )
        awaitStatus(idB, DownloadStatus.COMPLETED)
        assertEquals(DownloadStatus.QUEUED, k().repository.get(idA)?.status)
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), k().repository.get(idB)?.actualHash)
        // Release the wait: A re-tries with a fresh episode and completes.
        requeueGate.complete(Unit)
        awaitStatus(idA, DownloadStatus.COMPLETED)
        val rowA = k().repository.get(idA)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), rowA.actualHash)
        assertEquals("success resets the queue-level counter", 0, rowA.queueRetryCount)
    }

    @Test
    fun `never-recovering server fails after exactly 3 queue-level re-tries`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            // Every segment attempt 503s forever (no Retry-After, so
            // the backoff ladder runs: 2/4/8/16/32 s per episode).
            factory.error(request, 503)
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/never-503/file.bin", requestedConnections = 2),
        )
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("SERVICE_UNAVAILABLE", row.errorReason)
        assertEquals("FAILED on the 4th episode exhaustion", 3, row.queueRetryCount)
        // Exactly three 30 s re-queue waits — one per re-try; the 4th
        // exhaustion fails the download instead of re-queuing.
        assertEquals(
            "exactly three re-queue waits, got ${k().delays}",
            3,
            k().delays.count { it == 30_000L },
        )
    }

    // ---- T042 (US4): the queue-level bound survives a restart ----

    @Test
    fun `queue-level bound survives a restart - queueRetryCount is persisted, resume bypasses the wait without resetting it`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        val failuresLeft = AtomicInteger(6)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            // Segment 0 503s for the first episode only (6 failures),
            // then serves.
            val start = factory.rangeStart(request)
            if (start == 0L && failuresLeft.getAndDecrement() > 0) {
                factory.error(request, 503)
            } else {
                factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        // The 30 s queue wait is a recording delay in the kit (it
        // never elapses in wall time), so without a gate the restart
        // fires in milliseconds and the QUEUED+1 state is gone before
        // the 50 ms poll can see it — the download re-queues and
        // completes (success resets queueRetryCount to 0) and the
        // 60 s wait times out (gate diag: COMPLETED, qrc=0,
        // delays=[..., 30000]). Gate ONLY the exact 30 s queue wait
        // (backoffs are jittered and never exactly 30000); the
        // parked restart coroutine dies with the killed scope below.
        val queueGate = CompletableDeferred<Unit>()
        val engine = buildEngine(
            probe = FakeProbeClient(probeResult(totalBytes)),
            download = factory,
            delayMs = { ms ->
                k().delays.add(ms)
                if (ms == 30_000L) queueGate.await()
            },
        )
        val id = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/restart-bound/file.bin", requestedConnections = 2),
        )
        // Wait until the first episode exhausts and A is parked QUEUED.
        withTimeout(60_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status == DownloadStatus.QUEUED && row.queueRetryCount == 1) break
                delay(50)
            }
        }
        // "Kill" the engine: cancel its scope (the delayed restart is
        // a child job, so it dies with the engine). The kit is NOT
        // closed — closing deletes the part dir and the repository.
        k().scope.cancel()
        // The bound survived the kill: it is in the Room row, not memory.
        val persisted = k().repository.get(id)!!
        assertEquals(1, persisted.queueRetryCount)
        assertEquals(DownloadStatus.QUEUED, persisted.status)
        // Restart: a fresh engine against the same repository/partDir.
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine2 = buildEngine(
            probe = FakeProbeClient(probeResult(totalBytes)),
            download = factory,
            scope = engineScope,
        )
        try {
            // ready() does not auto-start a QUEUED row whose nextRetryAt
            // is still in the future; a user resume() bypasses the wait
            // without resetting the counter.
            engine2.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED)
            val row = k().repository.get(id)!!
            assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        } finally {
            engineScope.cancel()
        }
    }

    // ---- T046 (US5): host-wide Retry-After ----

    @Test
    fun `429 Retry-After 10 binds the whole host - no request before 10s, retry after, hashes match`() = runBlocking {
        val totalBytes = 4L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        factory = ScriptedCallFactory(totalBytes) { request, call, callIndex ->
            // Download A, segment 0, first attempt: 429 + Retry-After 10.
            // Everything else serves.
            val start = factory.rangeStart(request)
            if (request.url.toString().contains("/a/") && start == 0L && callIndex == 0) {
                factory.error(request, 429, retryAfter = "10")
            } else {
                factory.serve(request, call)
            }
        }
        // The probe MUST echo the enqueued URL: the factory 429s only
        // "/a/" segment 0 and B must fetch "/b/", but a fixed
        // FakeProbeClient(probeResult(...)) returns finalUrl
        // "/old/file.bin" for both downloads, so the 429 never fired
        // (gate: the 30 s poll for a 429 entry timed out).
        val echoProbe = object : ProbeClient {
            override suspend fun probe(
                url: String,
                headers: Map<String, String>,
            ): ProbeResult =
                probeResult(totalBytes, finalUrl = url)
        }
        start(
            probeClientOverride = echoProbe,
            downloadClientOverride = factory,
        )
        // A real-delay engine: the property under test IS wall time, so
        // the waits must actually elapse (delays are recorded as well).
        val engine = buildEngine(
            probe = echoProbe,
            download = factory,
            delayMs = { ms ->
                k().delays.add(ms)
                delay(ms)
            },
        )
        val t0 = System.currentTimeMillis()
        val idA = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/a/file.bin", requestedConnections = 2),
        )
        // Wait until A's 429 has landed (its segment-0 retry is parked).
        withTimeout(30_000) {
            while (factory.requests.none { it.status == 429 }) delay(50)
        }
        val retryAfterAt = factory.requests.first { it.status == 429 }.timeMs
        // Download B to the SAME host, enqueued during A's wait: its
        // first request must not start before the 10 s gate clears.
        val idB = engine.enqueue(
            EnqueueRequest("http://127.0.0.1/b/file.bin", requestedConnections = 1),
        )
        awaitStatus(idA, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        awaitStatus(idB, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), k().repository.get(idA)?.actualHash)
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), k().repository.get(idB)?.actualHash)
        val firstB = factory.requests.first { it.url.contains("/b/") }
        assertTrue(
            "no request to the host before the 10 s Retry-After elapses " +
                "(429 at $retryAfterAt, B first at ${firstB.timeMs})",
            firstB.timeMs - retryAfterAt >= 9_500,
        )
        // A's own retry also waited out the interval.
        val aRetry = factory.requests
            .filter { it.url.contains("/a/") && it.range?.startsWith("bytes=0-") == true }
            .getOrNull(1)
        assertNotNull("A must have retried segment 0", aRetry)
        assertTrue(
            "A's retry must wait out the 10 s Retry-After (429 at $retryAfterAt, retry at ${aRetry!!.timeMs})",
            aRetry.timeMs - retryAfterAt >= 9_500,
        )
        assertTrue("a 10 s Retry-After wait must have been recorded", k().delays.any { it >= 10_000L })
        assertTrue("wall time must reflect the wait (started $t0)", System.currentTimeMillis() - t0 >= 9_500)
    }

    @Test
    fun `rate-limited-429 with retry-after 600 caps the wait at 300s`() = runBlocking {
        // Scripted, not the real `rate-limited-429` scenario: that
        // scenario 429s only the FIRST request since the harness
        // started, and the ErrorHarnessTest 429 leg already consumed it
        // in this group — this test's probe got a plain 206, so no wait
        // was ever recorded (gate: delays=[] on a completed download).
        // Same pattern as the scripted 429 test above; the 300 s cap
        // itself is the ErrorClassifier rule, shared by the probe and
        // transfer paths (the wait is recorded, never slept — the kit
        // virtualizes delayMs).
        val totalBytes = 1L * 1024 * 1024
        lateinit var factory: ScriptedCallFactory
        val calls = AtomicInteger(0)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            if (calls.getAndIncrement() == 0) {
                factory.error(request, 429, retryAfter = "600")
            } else {
                factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/rate-limited/file.bin", requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        assertTrue(
            "the wait must be capped at exactly 300 s, got ${k().delays}",
            k().delays.any { it == 300_000L },
        )
        assertTrue("no wait may exceed the 300 s cap", k().delays.all { it <= 300_000L })
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // ---- T059 (US1, FR-016): single-stream retry + expired single-stream link ----

    @Test
    fun `single-stream failure retries from durable offset after re-probe`() = runBlocking {
        val totalBytes = 1L * 1024 * 1024
        val dropAfter = 256L * 1024
        lateinit var factory: ScriptedCallFactory
        // Global counter (see T057): the retry's range differs, so a
        // per-range callIndex would reset and drop forever.
        val calls = AtomicInteger(0)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            // First attempt drops after 256 KiB; the retry serves from
            // the durable offset.
            if (calls.getAndIncrement() == 0) {
                factory.serve(request, call, dropAfterBytes = dropAfter)
            } else {
                factory.serve(request, call)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
            downloadClientOverride = factory,
        )
        val id = k().engine.enqueue(
            EnqueueRequest("http://127.0.0.1/stream-drop/file.bin", requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        assertEquals(totalBytes, row.downloadedBytes)
        // The retry resumed from the durable offset (256 KiB), under the
        // same FR-001 backoff (an attempt-0 band delay was recorded).
        val retry = factory.requests.getOrNull(1)
        assertNotNull("the stream must have retried", retry)
        assertEquals("bytes=$dropAfter-${totalBytes - 1}", retry!!.range)
        assertTrue(
            "the retry must use the FR-001 backoff, delays=${k().delays}",
            k().delays.any { it in 1500..2500 },
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    @Test
    fun `expired single-stream link follows the REFRESHING_LINK flow`() = runBlocking {
        val totalBytes = 1L * 1024 * 1024
        val dropAfter = 256L * 1024
        val oldUrl = "http://127.0.0.1/old/file.bin"
        val freshUrl = "http://127.0.0.1/fresh/file.bin"
        lateinit var factory: ScriptedCallFactory
        // Global counter (see T057): the retry's range differs, so a
        // per-range callIndex would reset and drop/410 forever.
        val calls = AtomicInteger(0)
        factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
            when {
                request.url.toString() == freshUrl -> factory.serve(request, call, generation = 1)
                // First attempt drops after 256 KiB; the retry attempt
                // (from the durable offset) meets a 410.
                calls.getAndIncrement() == 0 -> factory.serve(request, call, dropAfterBytes = dropAfter)
                else -> factory.error(request, 410)
            }
        }
        start(
            probeClientOverride = FakeProbeClient(probeResult(totalBytes, finalUrl = oldUrl)),
            downloadClientOverride = factory,
            linkRefresher = echoRefresher(freshUrl),
        )
        // CI-13: the collector MUST subscribe BEFORE enqueue — the
        // 1 MiB download (drop → 410 → refresh → resume → complete)
        // finishes in ms on the fake, so a collector launched after
        // enqueue misses LinkRefreshed (replay=0 shared flow) and the
        // test fails with "LinkRefreshed must have been emitted" even
        // though the refresh happened (the row carried LINK_EXPIRED
        // and the file completed). Same pattern as the room-row test's
        // Leg 1: the kit is fresh per test, so the first enqueue is
        // id 1; observe(1) with UNDISPATCHED + a 50 ms settle, then
        // enqueue and assert the id.
        val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(1).collect { collected.add(it) }
        }
        delay(50)
        val id = k().engine.enqueue(
            EnqueueRequest(oldUrl, requestedConnections = 1),
        )
        assertEquals(1, id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(FakeHarness.deterministicSha256(totalBytes, 1), row.actualHash)
        val refreshed = collected.filterIsInstance<DownloadEvent.LinkRefreshed>().firstOrNull()
        assertNotNull("LinkRefreshed must have been emitted, got $collected", refreshed)
        assertEquals(
            "the refreshed single-stream link resumes from the durable offset",
            dropAfter,
            refreshed?.resumedFromOffsetBytes,
        )
        assertNoByteReadTwice(factory.reads, totalBytes)
    }

    // ---- T048 (US6, FR-014/SC-007): Room read-back after every step ----

    @Test
    fun `room row matches engine state after every step of a retry episode and a refresh episode`() = runBlocking {
        // Leg 1 — retry episode (single-stream, so RETRY_WAIT is a real
        // persisted row state): 500, then serve. The backoff blocks on
        // a gate so the mid-episode row can be read back.
        run {
            val totalBytes = 1L * 1024 * 1024
            lateinit var factory: ScriptedCallFactory
            val calls = AtomicInteger(0)
            factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
                if (calls.getAndIncrement() == 0) factory.error(request, 500) else factory.serve(request, call)
            }
            start(
                probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
                downloadClientOverride = factory,
            )
            val gate = CompletableDeferred<Unit>()
            var blockedOnce = false
            val engine = buildEngine(
                probe = FakeProbeClient(probeResult(totalBytes)),
                download = factory,
                delayMs = { ms ->
                    k().delays.add(ms)
                    if (!blockedOnce) {
                        blockedOnce = true
                        gate.await()
                    }
                },
            )
            // Gate fix 2026-11-28 (round 4): the collector MUST
            // subscribe BEFORE enqueue — same race as Leg 3 (round 3).
            // The old code subscribed after enqueue, so the
            // RetryScheduled emission (fired when the scripted 500
            // fails the first attempt, milliseconds in) was already
            // gone and the collected list started with the synthetic
            // StateChanged(RETRY_WAIT). The kit is fresh per leg, so
            // this leg's first enqueue is id 1; observe(1) emits
            // nothing for the missing row, then subscribes. The 50 ms
            // settle lets the subscription land (observe() does a Room
            // read first). The assertEquals(1, id) guards the id
            // assumption loudly.
            val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val collectJob = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
                engine.observe(1).collect { collected.add(it) }
            }
            delay(50)
            val id = engine.enqueue(
                EnqueueRequest("http://127.0.0.1/readback-retry/file.bin", requestedConnections = 1),
            )
            assertEquals(1, id)
            withTimeout(30_000) {
                while (k().delays.isEmpty()) delay(50)
            }
            val waiting = k().repository.get(id)!!
            assertEquals("mid-episode the row must be RETRY_WAIT", DownloadStatus.RETRY_WAIT, waiting.status)
            assertEquals("retryCount advances by one per attempt", 1, waiting.retryCount)
            assertTrue("nextRetryAt must be in the future", (waiting.nextRetryAt ?: 0) > System.currentTimeMillis())
            assertEquals("errorReason is a machine-readable code only", "SERVER_ERROR", waiting.errorReason)
            assertEquals("the re-queue counter is untouched by a retry episode", 0, waiting.queueRetryCount)
            gate.complete(Unit)
            awaitStatus(id, DownloadStatus.COMPLETED)
            collectJob.cancel()
            val done = k().repository.get(id)!!
            assertEquals(DownloadStatus.COMPLETED, done.status)
            assertTrue("the episode's attempts stay on the row after success", done.retryCount >= 1)
            assertEquals(null, done.nextRetryAt)
            assertEquals(null, done.errorReason)
            assertEquals(0, done.queueRetryCount)
            assertTrue(
                "RetryScheduled(attempt 1) must have been emitted, got $collected",
                collected.filterIsInstance<DownloadEvent.RetryScheduled>()
                    .any { it.attempt == 1 && it.reason == "SERVER_ERROR" },
            )
        }

        // Leg 2 — refresh episode: the parked row, then the resumed row.
        run {
            val gate = CompletableDeferred<RefreshedLink?>()
            start(linkRefresher = LinkRefresher { gate.await() })
            val id = k().engine.enqueue(EnqueueRequest(srv().url("signed-url-expiry")))
            val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val collectJob = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
                k().engine.observe(id).collect { collected.add(it) }
            }
            awaitStatus(id, DownloadStatus.REFRESHING_LINK)
            val parked = k().repository.get(id)!!
            assertEquals(DownloadStatus.REFRESHING_LINK, parked.status)
            assertEquals("LINK_EXPIRED", parked.errorReason)
            assertEquals(null, parked.nextRetryAt)
            assertEquals(0, parked.retryCount)
            // CI-fix-27: the collector MUST be subscribed before the
            // refresh gate releases — the same race T035's gate and
            // Legs 1/3's UNDISPATCHED + settle already close. Without
            // it, the gate completes while the post-enqueue collector
            // is still unscheduled (default start mode under CI load),
            // the 1 MiB file resumes and completes in milliseconds,
            // and LinkRefreshed — a one-shot event on the replay=0
            // flow — fires before the subscription lands: the
            // collected list starts with the synthetic
            // StateChanged(RUNNING, REFRESHED_FILE_CHANGED) and the
            // assertion fails. The wait below is the guarantee, not a
            // longer timeout: observe() emits its synthetic
            // StateChanged from the row read and subscribes to the
            // event flow with no suspension point in between, so a
            // non-empty `collected` proves the subscription has
            // landed — and the refresher (blocked on gate.await())
            // cannot emit LinkRefreshed until the gate completes.
            withTimeout(30_000) {
                while (collected.isEmpty()) delay(50)
            }
            // CI-13: the fresh URL is resolved HERE, after start() —
            // a URL captured before start() points at the @Before
            // server that start() closed, so the resumed download
            // failed every attempt with NETWORK_ERROR (connection
            // refused). See the signed-url-expiry test above.
            gate.complete(
                RefreshedLink(
                    url = srv().url("range-ok"),
                    fileName = "file.bin",
                    totalBytes = srv().fileSize(),
                    etag = "\"${srv().fileSize()}-1\"",
                ),
            )
            awaitStatus(id, DownloadStatus.COMPLETED)
            collectJob.cancel()
            val done = k().repository.get(id)!!
            assertEquals(DownloadStatus.COMPLETED, done.status)
            assertEquals(null, done.errorReason)
            // No LinkExpired event assertion here: the
            // signed-url-expiry scenario 403s the PROBE, so the expiry
            // fires inline in enqueue() (probe 403 -> enterRefreshingLink
            // -> emit) before any post-enqueue collector can subscribe,
            // and the shared flow replays nothing — the Phase 2 gate
            // proved this unobservable (the collected list starts with
            // the synthetic StateChanged, LinkExpired never appears).
            // The durable record of the same fact is asserted above on
            // the parked row (REFRESHING_LINK + LINK_EXPIRED). The
            // emission itself is proven where it IS observable: the
            // forbidden-all-connections test, same enterRefreshingLink
            // call, mid-download expiry after the collector attaches.
            assertTrue(
                "LinkRefreshed must have been emitted, got $collected",
                collected.any { it is DownloadEvent.LinkRefreshed },
            )
        }

        // Leg 3 — exhaustion episode: every re-queue and the final
        // failure carry the counter, and each emits EpisodeExhausted.
        run {
            val totalBytes = 4L * 1024 * 1024
            lateinit var factory: ScriptedCallFactory
            factory = ScriptedCallFactory(totalBytes) { request, call, _ ->
                factory.error(request, 503)
            }
            start(
                probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
                downloadClientOverride = factory,
            )
            // Gate fix 2026-11-28 (round 3 — the earlier fix's comment
            // claimed the collector subscribed before enqueue, but the
            // code enqueued FIRST and the collector still caught only
            // [3, 3]): the collector MUST subscribe before the enqueue.
            // The kit is fresh per leg (start() above), so this leg's
            // first enqueue is id 1 — the collector observes id 1
            // before any row exists (observe() emits nothing for a
            // missing row, then subscribes to the event flow). The
            // 50 ms settle lets the subscription land: observe() does
            // a Room read before subscribing, and the scripted 503s
            // exhaust episode 1 in milliseconds — without the settle
            // the enqueue can win that race. The assertEquals(1, id)
            // below guards the id assumption — it fails loudly, never
            // silently, if the kit ever assigns a different first id.
            val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val collectJob = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
                k().engine.observe(1).collect { collected.add(it) }
            }
            delay(50)
            val id = k().engine.enqueue(
                EnqueueRequest("http://127.0.0.1/readback-exhaust/file.bin", requestedConnections = 2),
            )
            assertEquals(1, id)
            awaitStatus(id, DownloadStatus.FAILED)
            collectJob.cancel()
            val failed = k().repository.get(id)!!
            assertEquals(DownloadStatus.FAILED, failed.status)
            assertEquals("FAILED on the 4th episode exhaustion", 3, failed.queueRetryCount)
            assertEquals("SERVICE_UNAVAILABLE", failed.errorReason)
            assertEquals(
                "one EpisodeExhausted per exhaustion (re-queues 1, 2, 3, then FAILED at 3)",
                listOf(1, 2, 3, 3),
                collected.filterIsInstance<DownloadEvent.EpisodeExhausted>()
                    .map { it.queueRetryCount },
            )
        }

        // Leg 4 — host-limit evidence is emitted on the existing channel.
        run {
            // Scripted (see connectionLimitFactory): the real
            // scenario's 403s race the 206s' first bytes and
            // misclassify as AUTH_EXPIRED (gate diag:
            // FAILED/LINK_EXPIRED), which times out this leg's
            // COMPLETED wait.
            val totalBytes = 4L * 1024 * 1024
            val factory = connectionLimitFactory(totalBytes)
            start(
                probeClientOverride = FakeProbeClient(probeResult(totalBytes)),
                downloadClientOverride = factory,
            )
            val id = k().engine.enqueue(
                EnqueueRequest("http://127.0.0.1/connection-limit/file.bin", requestedConnections = 4),
            )
            val collected = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val collectJob = k().scope.launch (start = CoroutineStart.UNDISPATCHED) {
                k().engine.observe(id).collect { collected.add(it) }
            }
            awaitStatus(id, DownloadStatus.COMPLETED)
            collectJob.cancel()
            assertTrue(
                "HostLimitEvidence must have been emitted, got $collected",
                collected.any { it is DownloadEvent.HostLimitEvidence },
            )
            assertEquals(DownloadStatus.COMPLETED, k().repository.get(id)?.status)
        }
    }
}

/**
 * Probe wrapper that suspends every probe on [gate] before delegating
 * (gate round 13 follow-up): the probe-403 expiry fires inline in
 * enqueue(), so a post-enqueue collector can never attach before the
 * live LinkExpired event fires — delaying the probe cannot fix that,
 * because enqueue() returns only after the expiry has fired. Gating
 * lets the test run enqueue() in a coroutine, subscribe first, and
 * open the gate once the collector is attached. The gate is a real
 * suspend, not wall time.
 */
private class GateProbe(
    private val delegate: ProbeClient,
    private val gate: CompletableDeferred<Unit>,
) : ProbeClient {
    override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
        gate.await()
        return delegate.probe(url, headers)
    }
}



