package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DatabaseHealth
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PublishState
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.FaultHooks
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.HealLogSink
import com.dreamsofts.neodm.runtime.Health
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Engine harness tests (T037, quickstart V2 baseline): one file end to
 * end against the scenario server — `range-ok`, `slow` (256 KiB/s must
 * complete — slow ≠ stall), `gzip-range` (`Accept-Encoding: identity`
 * proven), `chunked` (stream mode, bytes progress, no %), `truncated-body`
 * (short read never completes — FR-019 size check).
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set.
 */
class EngineHarnessTest {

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

    private suspend fun awaitStatus(id: Long, vararg statuses: DownloadStatus, timeoutMs: Long = 60_000) {
        awaitStatusIn(kit.repository, id, *statuses, timeoutMs = timeoutMs)
    }

    private suspend fun awaitStatusIn(repository: InMemoryRepository, id: Long, vararg statuses: DownloadStatus, timeoutMs: Long = 60_000) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    @Test
    fun `range-ok downloads end to end and publishes with matching hash`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals("file.bin", row.fileName)
        assertTrue(row.publishedUri!!.isNotEmpty())
        val published = java.io.File(java.net.URI(row.publishedUri))
        assertTrue("published file must exist", published.exists())
        assertEquals(server.fileSize(), published.length())
        assertEquals(server.fileSize(), row.downloadedBytes)
        // The .part is deleted only after publishing is verified (shortly
        // after the COMPLETED row lands — poll, don't assume ordering).
        withTimeout(5_000) {
            while (kit.partDir.listFiles()?.any { it.name == "$id.part" } == true) delay(25)
        }
    }

    @Test
    fun `slow download completes - slow is not a stall`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("slow")))
        // 1 MiB at 256 KiB/s takes ~4 s on the fake; the 20 s watchdog must
        // never trip. On the real harness the file is 10 MiB (~40 s).
        val timeout = if (server is RealHarness) 120_000L else 60_000L
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeout)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(DownloadStatus.COMPLETED, row.status)
    }

    @Test
    fun `gzip-range proves Accept-Encoding identity - gzipped bytes are stored as-is`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("gzip-range")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        // If the engine had let OkHttp transparently gunzip, the published
        // bytes would be the raw file (length = fileSize, first bytes
        // 00 01 ...); identity keeps the gzip stream (length = probe's
        // totalBytes, gzip magic).
        val published = java.io.File(java.net.URI(row.publishedUri))
        val gzipped = published.readBytes()
        assertEquals(row.totalBytes, published.length())
        assertTrue("published bytes must still be a gzip stream", gzipped.size >= 2 && gzipped[0] == 0x1f.toByte() && gzipped[1] == 0x8b.toByte())
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        assertEquals(digest.digest(gzipped).joinToString("") { "%02x".format(it) }, row.actualHash)
    }

    @Test
    fun `chunked downloads in stream mode with bytes progress and no percent`() = runBlocking {
        val seenProgress = mutableListOf<DownloadEvent.Progress>()
        val id = kit.engine.enqueue(EnqueueRequest(server.url("chunked")))
        // Progress events carry totalBytes == null in stream mode.
        val collectJob = kit.scope.launch (start = CoroutineStart.UNDISPATCHED) {
            kit.engine.observe(id).collect { event ->
                if (event is DownloadEvent.Progress) seenProgress.add(event)
            }
        }
        try {
            awaitStatus(id, DownloadStatus.COMPLETED)
        } finally {
            collectJob.cancel()
        }
        val row = kit.repository.get(id)!!
        assertNull(row.totalBytes)
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
    }

    @Test
    fun `truncated-body never completes short - it retries and finishes whole`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("truncated-body")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        // The first attempt was truncated at 50%; the resume fetched the
        // rest — no byte range was fetched twice (probe's 1-byte Range 0-0
        // is the only overlap, by design).
        val ranges = server.log()
            .filter { it.path.endsWith("/truncated-body/file.bin") }
            .mapNotNull { it.range }
        assertTrue("must have resumed with a Range request", ranges.any { it.startsWith("bytes=") && !it.startsWith("bytes=0-0") })
    }

    @Test
    fun `enqueue with malformed URL throws before any IO`() = runBlocking {
        try {
            kit.engine.enqueue(EnqueueRequest("::::not a url"))
            org.junit.Assert.fail("malformed URL must throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("malformed"))
        }
    }

    @Test
    fun `enqueue with a bad expected hash throws before any IO`() = runBlocking {
        try {
            kit.engine.enqueue(EnqueueRequest(server.url("range-ok"), expectedHash = "xyz"))
            org.junit.Assert.fail("bad hash must throw")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("expectedHash"))
        }
    }

    @Test
    fun `failed probe creates a FAILED row and no RUNNING download`() = runBlocking {
        // The fake answers 410 to any `signed-url-expiry` request, but the
        // real harness answers 403 (invalid signature) to an UNSIGNED URL
        // and 410 only to a genuinely EXPIRED one — so on the real harness
        // a signed URL is issued first and its 30 s validity window is
        // waited out before enqueueing.
        val target = if (server is RealHarness) {
            val signed = (server as RealHarness).signUrl("signed-url-expiry")
            val exp = signed.substringAfter("exp=").substringBefore("&").toLong()
            val waitMs = (exp - System.currentTimeMillis() / 1000 + 2) * 1000
            if (waitMs > 0) delay(waitMs)
            signed
        } else {
            server.url("signed-url-expiry")
        }
        val id = kit.engine.enqueue(EnqueueRequest(target))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = kit.repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
    }

    // ---- Phase 2.1 US1 (T024–T027a) ----

    /** These tests need the real 64 MiB harness; the 1 MiB fake cannot form 8+ segments. */
    private fun requireRealHarness(): RealHarness {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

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
     * The fetched ranges for [scenario] (probe's 1-byte `0-0` excepted)
     * must partition `[0, fileSize)`: contiguous, non-overlapping, complete.
     * Only entries added after [fromIndex] are considered — the real
     * harness's request log is append-only for the whole run
     * (`RealHarness.reset()` is a no-op), so a test that downloads the
     * same file several times must assert each download's ranges
     * separately, or the three downloads' overlapping ranges can never
     * partition the file.
     */
    private fun assertRangesPartitionFile(scenario: String, fromIndex: Int = 0) {
        val intervals = server.log().drop(fromIndex)
            .filter { it.path.endsWith("/$scenario/file.bin") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }
            .sortedBy { it.first }
        assertTrue("at least one range must have been fetched", intervals.isNotEmpty())
        var covered = 0L
        for ((start, end) in intervals) {
            assertEquals("ranges must be contiguous (gap/overlap at $start)", covered, start)
            assertTrue("range $start-$end must not be empty", end >= start)
            covered = end + 1
        }
        assertEquals("ranges must cover the whole file", server.fileSize(), covered)
    }

    @Test
    fun `parallel download at 8 16 and 32 connections matches hash with exact byte ranges`() = runBlocking {
        requireRealHarness()
        // Phase 2.2: this test asserts the planner's exact segment
        // table (N rows for N connections); a steal would add
        // legitimate extra rows, so it runs on a no-stealing kit.
        val noStealKit = EngineTestKit(server, resplittingEnabled = false)
        try {
            val total = server.fileSize()
            for (count in listOf(8, 16, 32)) {
                // Snapshot the log first: the three downloads share one
                // append-only log, so each download's ranges are asserted
                // separately (see assertRangesPartitionFile).
                val before = server.log().size
                val id = noStealKit.engine.enqueue(
                    EnqueueRequest(server.url("range-ok"), requestedConnections = count),
                )
                awaitStatusIn(noStealKit.repository, id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
                val row = noStealKit.repository.get(id)!!
                assertEquals(server.expectedHash(1), row.actualHash)
                assertEquals(total, row.downloadedBytes)
                assertEquals(TransferKind.RANGE, row.transferKind)
                val segments = noStealKit.repository.getSegments(id).sortedBy { it.segmentIndex }
                assertEquals("expected $count segment rows", count, segments.size)
                val expected = SegmentPlanner.plan(total, count)
                assertEquals(expected.size, segments.size)
                for (i in expected.indices) {
                    assertEquals(expected[i].startByte, segments[i].startByte)
                    assertEquals(expected[i].endByteExclusive - 1, segments[i].endByte)
                    assertEquals(SegmentState.DONE, segments[i].state)
                }
                assertRangesPartitionFile("range-ok", fromIndex = before)
            }
        } finally {
            noStealKit.close()
        }
    }

    @Test
    fun `eight connections finish faster than the single-stream baseline`() = runBlocking {
        requireRealHarness()
        suspend fun timed(connections: Int?): Long {
            val startNs = System.nanoTime()
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok"), requestedConnections = connections))
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 180_000)
            return (System.nanoTime() - startNs) / 1_000_000
        }
        // Baseline first (cold), then the parallel run; both on the same file + server.
        val baselineMs = timed(1)
        val parallelMs = timed(8)
        println("SC-004 speedup: 1-connection=${baselineMs}ms 8-connection=${parallelMs}ms ratio=${baselineMs.toDouble() / parallelMs}")
        assertTrue("8 connections ($parallelMs ms) must beat the 1-connection baseline ($baselineMs ms)", parallelMs < baselineMs)
    }

    @Test
    fun `no-range server stays single-stream with one segment row`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("no-range"), requestedConnections = 8))
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertEquals(TransferKind.STREAM, row.transferKind)
        val segments = kit.repository.getSegments(id)
        assertEquals("STREAM mode has exactly one segment row", 1, segments.size)
    }

    @Test
    fun `sub-2MiB file with range support stays single-stream`() = runBlocking {
        // The 1 MiB fake file is below the 2 MiB split threshold (FR-008)
        // even though the server supports ranges.
        val fake = FakeHarness()
        val fakeKit = EngineTestKit(fake)
        try {
            val id = fakeKit.engine.enqueue(EnqueueRequest(fake.url("range-ok"), requestedConnections = 8))
            withTimeout(60_000) {
                while (fakeKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = fakeKit.repository.get(id)!!
            assertEquals(fake.expectedHash(1), row.actualHash)
            assertEquals(TransferKind.STREAM, row.transferKind)
            assertEquals(1, fakeKit.repository.getSegments(id).size)
        } finally {
            fakeKit.close()
            fake.close()
        }
    }

    @Test
    fun `chunked unknown length stays single-stream with no segment table`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("chunked"), requestedConnections = 8))
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertNull("chunked has no known length", row.totalBytes)
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(TransferKind.STREAM, row.transferKind)
        assertEquals(1, kit.repository.getSegments(id).size)
    }

    @Test
    fun real128ConnectionsDownloadMatchesHash() = runBlocking {
        val real = requireRealHarness()
        assumeTrue(
            "T024a needs the 128 MiB harness restart (NEODM_HARNESS_FILE_SIZE=134217728)",
            server.fileSize() == 134_217_728L,
        )
        val pem = HarnessTls.findPem()
        assumeTrue("T024a needs the harness PEM (harness-cert.pem)", pem != null)
        val tlsKit = EngineTestKit(
            server,
            // HIGH tier: the 128-connection advanced ceiling applies only
            // on HIGH (MID caps at 32 even with the toggle on — the
            // kit's default MID profile planned just 32 segments).
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            engineSettings = FakeEngineSettings(true),
            tlsCertPem = pem,
            // T024a does not test stalls: 128 concurrent TLS handshakes
            // on a cold JVM (1.5 shared CPUs) routinely exceed the 2 s
            // test watchdog, so workers are cancelled mid-handshake,
            // burn their 5 attempts and the download fails before it
            // starts (seen: 215 requests in ~15 s, then nothing, 180 s
            // timeout). Same fix as SC-003 (10 s); the default 2 s
            // still applies to every other test.
            stallWatchdogThresholdMs = 10_000,
        )
        // Peak `neodm-worker*` threads, sampled every 100 ms (T056 mechanism).
        val peakWorkers = AtomicInteger(0)
        val sampler = launch {
            while (isActive) {
                val count = Thread.getAllStackTraces().keys.count { it.name.startsWith("neodm-worker") }
                peakWorkers.updateAndGet { maxOf(it, count) }
                delay(100)
            }
        }
        try {
            val id = tlsKit.engine.enqueue(
                EnqueueRequest(real.tlsBothUrl("range-ok"), requestedConnections = 128),
            )
            awaitStatusIn(tlsKit.repository, id, DownloadStatus.COMPLETED, timeoutMs = 180_000)
            val row = tlsKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertEquals(TransferKind.RANGE, row.transferKind)
            val segments = tlsKit.repository.getSegments(id)
            assertEquals("expected 128 segment rows", 128, segments.size)
            assertTrue("all segments must be DONE", segments.all { it.state == SegmentState.DONE })
        } finally {
            sampler.cancel()
            tlsKit.close()
        }
        println("T024a peak neodm-worker threads: ${peakWorkers.get()}")
        // Secondary figure for T056: the JVM-wide peak includes the
        // harness-client, OkHttp and test threads, not just workers.
        println(
            "T024a JVM peak thread count: " +
                java.lang.management.ManagementFactory.getThreadMXBean().peakThreadCount,
        )
        assertTrue("128 workers must have run (peak ${peakWorkers.get()})", peakWorkers.get() >= 128)
    }

    // ---- Phase 2.1 US2 (T035–T036) — SC-003 connection proof ----
    //
    // The 8- and 16-connection downloads run as SEPARATE test methods
    // (one download per method; each helper builds a fresh EngineTestKit,
    // so the probe client and the download client both start with empty
    // connection pools — a shared kit would reuse pooled connections and
    // break the N+1 count). Counts are taken AFTER the terminal state,
    // from the ConnectionLog sequence recorded BEFORE ENQUEUE (race-free
    // rule, contracts/harness-connection-log.md).

    @Test
    fun `sc003a h2-only at 8 connections fails with exactly 9 distinct TCP connections`() = runBlocking {
        sc003a(count = 8)
    }

    @Test
    fun `sc003a h2-only at 16 connections fails with exactly 17 distinct TCP connections`() = runBlocking {
        sc003a(count = 16)
    }

    @Test
    fun `sc003b tls-both at 8 connections negotiates http 1 1 with exactly 9 distinct TCP connections`() = runBlocking {
        sc003b(count = 8)
    }

    @Test
    fun `sc003b tls-both at 16 connections negotiates http 1 1 with exactly 17 distinct TCP connections`() = runBlocking {
        sc003b(count = 16)
    }

    /**
     * SC-003a (T035): download at [count] connections vs the h2-only
     * listener (`https://127.0.0.1:18444`, `http2-only` scenario). The
     * HTTP/1.1-only workers must fail the ALPN handshake; the
     * ConnectionLog must show exactly N+1 distinct remote ports on
     * listener `h2` after the pre-enqueue sequence (the +1 is the
     * probe, proven by the RequestLog cross-check: exactly one request
     * with `Range: bytes=0-0`, workers make zero requests on h2-only).
     */
    private suspend fun sc003a(count: Int) {
        val real = requireRealHarness()
        val pem = HarnessTls.findPem()
        assumeTrue("SC-003a needs the harness PEM (harness-cert.pem)", pem != null)
        val tlsKit = EngineTestKit(
            server,
            tlsCertPem = pem,
            // SC-003 does not test stalls: a cold first byte on 1.5 shared
            // CPUs can exceed the 2 s test watchdog, and the retries would
            // inflate the N+1 count (seen: 25 ports, then a 120 s timeout
            // on a cold harness). 10 s keeps the count stall-free here;
            // the default 2 s still applies to every other test.
            stallWatchdogThresholdMs = 10_000,
            // Phase 2.2: SC-003 counts exactly N+1 connections; a steal
            // would open a legitimate extra one and break the count.
            resplittingEnabled = false,
        )
        try {
            val beforeSeq = real.connections().maxOfOrNull { it.sequence } ?: 0L
            val logBefore = server.log().size
            val id = tlsKit.engine.enqueue(
                EnqueueRequest(real.h2OnlyUrl("http2-only"), requestedConnections = count),
            )
            awaitStatusIn(tlsKit.repository, id, DownloadStatus.FAILED, timeoutMs = 120_000)
            val row = tlsKit.repository.get(id)!!
            assertEquals("TLS_ERROR", row.errorReason)
            val ports = real.connections()
                .filter { it.sequence > beforeSeq && it.listener == "h2" }
                .map { it.remotePort }
                .distinct()
            println("SC-003a N=$count distinct h2 ports after seq $beforeSeq: ${ports.size} (expected ${count + 1})")
            assertEquals("exactly N+1 distinct TCP connections on h2", count + 1, ports.size)
            // Cross-check: exactly one request on h2-only — the probe's
            // Range 0-0; the workers never got past the handshake.
            val entries = server.log().drop(logBefore)
                .filter { it.path.endsWith("/http2-only/file.bin") }
            assertEquals("exactly one request on h2-only (the probe)", 1, entries.size)
            assertEquals("bytes=0-0", entries[0].range)
        } finally {
            tlsKit.close()
        }
    }

    /**
     * SC-003b (T036): download at [count] connections vs `tls-both`
     * (18445). Every worker must negotiate `http/1.1` (asserted
     * client-side via `Response.protocol()` on the same download client
     * the workers used); the ConnectionLog must show exactly N+1
     * distinct remote ports on listener `tls-both` after the
     * pre-enqueue sequence (the +1 is the probe, proven by the
     * RequestLog cross-check: exactly one `Range: bytes=0-0` request;
     * worker ranges are never 0-0). SHA-256 hash matches.
     */
    private suspend fun sc003b(count: Int) {
        val real = requireRealHarness()
        val pem = HarnessTls.findPem()
        assumeTrue("SC-003b needs the harness PEM (harness-cert.pem)", pem != null)
        val tlsKit = EngineTestKit(
            server,
            tlsCertPem = pem,
            // SC-003 does not test stalls: a cold first byte on 1.5 shared
            // CPUs can exceed the 2 s test watchdog, and the retries would
            // inflate the N+1 count (seen: 25 ports, then a 120 s timeout
            // on a cold harness). 10 s keeps the count stall-free here;
            // the default 2 s still applies to every other test.
            stallWatchdogThresholdMs = 10_000,
            // Phase 2.2: SC-003 counts exactly N+1 connections; a steal
            // would open a legitimate extra one and break the count.
            resplittingEnabled = false,
        )
        try {
            val beforeSeq = real.connections().maxOfOrNull { it.sequence } ?: 0L
            val logBefore = server.log().size
            val id = tlsKit.engine.enqueue(
                EnqueueRequest(real.tlsBothUrl("range-ok"), requestedConnections = count),
            )
            awaitStatusIn(tlsKit.repository, id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
            val row = tlsKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            val ports = real.connections()
                .filter { it.sequence > beforeSeq && it.listener == "tls-both" }
                .map { it.remotePort }
                .distinct()
            println("SC-003b N=$count distinct tls-both ports after seq $beforeSeq: ${ports.size} (expected ${count + 1})")
            assertEquals("exactly N+1 distinct TCP connections on tls-both", count + 1, ports.size)
            // Cross-check: exactly one probe request (Range 0-0);
            // worker ranges are never 0-0 (segments are >= 1 MiB).
            val probeRequests = server.log().drop(logBefore)
                .filter { it.path.endsWith("/range-ok/file.bin") && it.range == "bytes=0-0" }
            assertEquals("exactly one probe request (Range 0-0)", 1, probeRequests.size)
            // Protocol: the same download client the workers used
            // negotiates http/1.1 on tls-both. (After the count, so this
            // extra connection cannot pollute it.)
            val protoRequest = okhttp3.Request.Builder()
                .url(real.tlsBothUrl("range-ok"))
                .header("Range", "bytes=0-0")
                .build()
            val protocol = tlsKit.downloadClient.newCall(protoRequest).execute().use { it.protocol }
            assertEquals(okhttp3.Protocol.HTTP_1_1, protocol)
        } finally {
            tlsKit.close()
        }
    }

    // ---- T027a: FR-012 (200-restart + 416) via crafted PAUSED RANGE rows ----

    private val lastModified = "Wed, 01 Jan 2025 00:00:00 GMT"
    private fun strongEtag() = "\"${server.fileSize()}-1\""

    /**
     * Inserts a PAUSED RANGE download with the given segment rows and a
     * `.part` holding [partBytes] of generation-1 content, as if a
     * parallel download had paused there. Returns the download id.
     * Mirrors the Phase 1 crafted-row pattern (ResumeHarnessTest).
     */
    private suspend fun insertPausedRangeRow(
        scenario: String,
        segments: List<Triple<Long, Long, Long>>, // (startByte, endByteInclusive, downloadedBytes)
        segmentStates: List<SegmentState>,
        partBytes: Long,
    ): Long {
        val url = server.url(scenario)
        val now = System.currentTimeMillis()
        val id = kit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = server.fileSize(),
                etag = strongEtag(),
                lastModified = lastModified,
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = segments.sumOf { it.third },
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(server.fileSize(), 1).copyOf(partBytes.toInt()),
        )
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        for (i in segments.indices) {
            val (start, end, downloaded) = segments[i]
            kit.repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = i,
                    startByte = start,
                    endByte = end,
                    downloadedBytes = downloaded,
                    state = segmentStates[i],
                ),
            )
        }
        return id
    }

    @Test
    fun `200 to a ranged request discards the segment partials and restarts that segment only`() = runBlocking {
        val size = server.fileSize()
        val half = size / 2
        // Segment 0 DONE (keeps its durable bytes); segment 1 has a
        // partial 1/8 of the file; the server ignores Range (200 full body).
        val id = insertPausedRangeRow(
            scenario = "range-200",
            segments = listOf(
                Triple(0L, half - 1, half),
                Triple(half, size - 1, size / 8),
            ),
            segmentStates = listOf(SegmentState.DONE, SegmentState.PENDING),
            partBytes = half + size / 8,
        )
        // Snapshot the log before resuming (see the note below).
        val before = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(size, row.downloadedBytes)
        val segments = kit.repository.getSegments(id).sortedBy { it.segmentIndex }
        // Segment 0 kept its durable bytes untouched; segment 1 restarted from zero and finished.
        assertEquals(half, segments[0].downloadedBytes)
        assertEquals(SegmentState.DONE, segments[0].state)
        assertEquals(size - half, segments[1].downloadedBytes)
        assertEquals(SegmentState.DONE, segments[1].state)
        // The segment-1 range was requested once and answered 200 (the
        // Range was ignored); segment 0's range was never re-fetched.
        // NOTE: the harness log is cumulative across tests on a shared
        // harness — scope the read to this run, or an earlier run's
        // identical range-200 entries are counted too.
        val ranges = server.log().drop(before).filter { it.path.endsWith("/range-200/file.bin") }
        val workerRanges = ranges.mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }
        assertEquals("exactly one worker range request (segment 1)", 1, workerRanges.size)
        assertEquals(half + size / 8, workerRanges[0].first)
        assertTrue(
            "the segment-1 request must have been answered 200",
            ranges.any { it.range?.startsWith("bytes=${half + size / 8}-") == true && it.status == 200 },
        )
    }

    @Test
    fun `416 on a stale segment offset restarts that segment without a retry loop`() = runBlocking {
        val size = server.fileSize()
        val half = size / 2
        // Segment 1 claims its full length while the download is PAUSED,
        // so its resume asks for bytes=size- and the server answers 416.
        val id = insertPausedRangeRow(
            scenario = "out-of-range-416",
            segments = listOf(
                Triple(0L, half - 1, half),
                Triple(half, size - 1, half),
            ),
            segmentStates = listOf(SegmentState.DONE, SegmentState.PENDING),
            partBytes = size,
        )
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(size, row.downloadedBytes)
        assertTrue(
            "the 416 must have been observed as a restart trigger",
            server.log().any { it.path.endsWith("/out-of-range-416/file.bin") && it.status == 416 },
        )
        assertTrue("no retry storm: the download finished promptly", kit.delays.size < 5)
    }

    // ---- Phase 2.2 — dynamic re-splitting (specs/005) ----

    private val slowStartBytes = 48L * 1024 * 1024 // SC-001: slow segment is segment 3 of a 64 MiB / 4 plan
    private val miB = 1024L * 1024

    /** `slow-range` URL for the SC-001 shape: 64 MiB file, 4 connections, segment 3 throttled. */
    private fun slowRangeUrl(slowRate: Long): String =
        server.url("slow-range") + "?slowStart=$slowStartBytes&slowRate=$slowRate"

    /**
     * Served intervals `[start, start + bytesServed)` for the 206 entries
     * of [scenario] added after [fromIndex], probe `0-0` excluded. The
     * *requested* ranges overlap by construction for a steal (the victim
     * asked for its whole segment before the split point existed), so the
     * served intervals are what prove no byte was fetched twice.
     *
     * `bytesServed` is a SERVER-side count — bytes the server wrote into
     * the socket, not bytes the client read. On an aborted response (the
     * victim stops at the clip) the client never reads the bytes already
     * sitting in the kernel send buffer: the server writes at the 4 MiB/s
     * throttle while the client consumes slightly slower (disk + fsync +
     * progress overhead), so by clip time the server has run ~0.9 MiB
     * ahead — measured 840–917 KiB across the gate runs. That overshoot is
     * the instrument's noise floor, not a re-fetch: the client-side truth
     * (Room table tiling, hash match, durable offsets in SC-005b) is exact
     * and proves the split is clean. Shrinking the socket buffer to kill
     * the overshoot was tried and reverted: it collapses harness
     * throughput ~5–10x and changes which segment gets stolen. A real
     * clip-ignoring bug would overlap by several MiB (the victim serving
     * its whole remaining range), well above the 2 MiB tolerance below.
     */
    private fun servedIntervals(fromIndex: Int, scenario: String): List<Pair<Long, Long>> =
        server.log().drop(fromIndex)
            .filter { it.path.startsWith("/$scenario/file.bin") && it.status == 206 }
            .mapNotNull { e ->
                val (start, end) = parseRangeInterval(e.range) ?: return@mapNotNull null
                if (start == 0L && end == 0L) return@mapNotNull null // probe
                start to start + e.bytesServed
            }

    /**
     * Adjacent served intervals may overlap by at most [toleranceBytes].
     * Default 2 MiB: the socket-buffer overshoot on aborted responses
     * (see [servedIntervals]) measures ≤ 917 KiB, so 2 MiB covers it with
     * ~2x margin while still catching any real double-fetch (several MiB).
     * This tolerance calibrates the server-side instrument to its proven
     * noise floor; the exact no-double-fetch proof is the Room tiling +
     * hash + durable offsets, which use no tolerance.
     */
    private fun assertServedIntervalsNearlyDisjoint(
        intervals: List<Pair<Long, Long>>,
        toleranceBytes: Long = 2 * 1024 * 1024,
    ) {
        val sorted = intervals.sortedBy { it.first }
        assertTrue("at least one served interval expected", sorted.isNotEmpty())
        for (i in 1 until sorted.size) {
            val overlap = sorted[i - 1].second - sorted[i].first
            assertTrue(
                "served intervals overlap by $overlap bytes (> $toleranceBytes): ${sorted[i - 1]} vs ${sorted[i]}",
                overlap <= toleranceBytes,
            )
        }
    }

    /** The Room segment table must tile `[0, total)` exactly once, every segment ≥ 1 MiB, indices unique. */
    private suspend fun assertSegmentsTileFile(repository: InMemoryRepository, id: Long, total: Long) {
        val segments = repository.getSegments(id).sortedBy { it.startByte }
        assertTrue("at least one segment expected", segments.isNotEmpty())
        assertEquals(
            "segment indices must be unique",
            segments.size,
            segments.map { it.segmentIndex }.toSet().size,
        )
        var covered = 0L
        for (s in segments) {
            val end = requireNotNull(s.endByte) {
                "segment ${s.segmentIndex} is unbounded; the tiling check needs bounded segments"
            }
            assertEquals("segments must tile contiguously (gap/overlap at ${s.startByte})", covered, s.startByte)
            assertTrue(
                "every segment must be >= 1 MiB (got ${end - s.startByte + 1})",
                end - s.startByte + 1 >= miB,
            )
            covered = end + 1
        }
        assertEquals("segments must cover the whole file", total, covered)
    }

    /** One slow-range download on a fresh kit. The caller closes [kit]. */
    private class SlowRangeRun(
        val kit: EngineTestKit,
        val id: Long,
        val elapsedMs: Long,
        val logFromIndex: Int,
        val progress: List<DownloadEvent.Progress>,
    )

    private suspend fun runSlowRange(
        slowRate: Long,
        resplittingEnabled: Boolean = true,
        connections: Int = 4,
        collectProgress: Boolean = false,
        timeoutMs: Long = 120_000,
    ): SlowRangeRun {
        val runKit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            // 10 s watchdog (2.1 SC-003 precedent): a cold first byte on
            // 1.5 shared CPUs can exceed the 2 s default.
            stallWatchdogThresholdMs = 10_000,
            resplittingEnabled = resplittingEnabled,
        )
        val logFromIndex = server.log().size
        val progressEvents = mutableListOf<DownloadEvent.Progress>()
        val startNs = System.nanoTime()
        val id = runKit.engine.enqueue(
            EnqueueRequest(slowRangeUrl(slowRate), requestedConnections = connections),
        )
        val collectJob = if (collectProgress) {
            // Subscribe immediately: the event bus has no replay, and the
            // first Progress emit lands ~1 s in (HIGH tier).
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch (start = CoroutineStart.UNDISPATCHED) {
                runKit.engine.observe(id).collect { event ->
                    if (event is DownloadEvent.Progress) progressEvents.add(event)
                }
            }
        } else {
            null
        }
        try {
            withTimeout(timeoutMs) {
                while (runKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
        } finally {
            collectJob?.cancel()
        }
        return SlowRangeRun(runKit, id, (System.nanoTime() - startNs) / 1_000_000, logFromIndex, progressEvents)
    }

    @Test
    fun `slow-range steal grows the segment table past 4 with exact tiling and no byte fetched twice`() = runBlocking {
        requireRealHarness()
        val run = runSlowRange(slowRate = 4 * miB)
        try {
            val row = run.kit.repository.get(run.id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            val segments = run.kit.repository.getSegments(run.id)
            assertTrue("a steal must have grown the table past 4 (got ${segments.size})", segments.size > 4)
            assertSegmentsTileFile(run.kit.repository, run.id, server.fileSize())
            // The thief is the max-index segment; its range starts exactly
            // where the victim's shortened range ends.
            val thief = segments.maxByOrNull { it.segmentIndex }!!
            val thiefEnd = requireNotNull(thief.endByte) { "thief must be bounded" }
            val victim = segments.single { val end = it.endByte; end != null && end + 1 == thief.startByte }
            val victimEnd = requireNotNull(victim.endByte) { "victim must be bounded" }
            assertTrue("the thief must start inside the old slow segment", thief.startByte in (slowStartBytes + 1) until server.fileSize())
            assertEquals("the thief's range must start at the split point", victimEnd + 1, thief.startByte)
            assertEquals("the thief must take the victim's old end", server.fileSize() - 1, thiefEnd)
            // The thief's range was requested exactly once, at the split point.
            val ranges = server.log().drop(run.logFromIndex)
                .filter { it.path.startsWith("/slow-range/file.bin") }
                .mapNotNull { parseRangeInterval(it.range) }
                .filterNot { it.first == 0L && it.second == 0L }
            assertTrue("the thief's range must have been requested", ranges.any { it.first == thief.startByte })
            assertServedIntervalsNearlyDisjoint(servedIntervals(run.logFromIndex, "slow-range"))
        } finally {
            run.kit.close()
        }
    }

    @Test
    fun `sub-2MiB remainder leaves the free worker idle with no undersized segment`() = runBlocking {
        requireRealHarness()
        val size = server.fileSize()
        val seg = size / 4
        // Segments 0–1 DONE; segments 2–3 PENDING with only 1 MiB left
        // each. On resume two workers run; whichever finishes first finds
        // the other with < 2 MiB remaining, so no steal is possible no
        // matter which finishes first (deterministic: the remainder is
        // 1 MiB regardless of timing).
        val id = insertPausedRangeRow(
            scenario = "range-ok",
            segments = listOf(
                Triple(0L, seg - 1, seg),
                Triple(seg, 2 * seg - 1, seg),
                Triple(2 * seg, 3 * seg - 1, seg - miB),
                Triple(3 * seg, size - 1, seg - miB),
            ),
            segmentStates = listOf(
                SegmentState.DONE,
                SegmentState.DONE,
                SegmentState.PENDING,
                SegmentState.PENDING,
            ),
            partBytes = size - miB,
        )
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(size, row.downloadedBytes)
        val segments = kit.repository.getSegments(id)
        assertEquals("no steal must have added a segment", 4, segments.size)
        assertSegmentsTileFile(kit.repository, id, size)
    }

    @Test
    fun `progress never decreases during a stealing download`() = runBlocking {
        requireRealHarness()
        val run = runSlowRange(slowRate = 4 * miB, collectProgress = true)
        try {
            val row = run.kit.repository.get(run.id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertTrue("at least one Progress emission expected", run.progress.isNotEmpty())
            var maxSeen = 0L
            for (event in run.progress) {
                assertTrue(
                    "progress must never decrease (saw ${event.downloadedBytes} after $maxSeen)",
                    event.downloadedBytes >= maxSeen,
                )
                maxSeen = maxOf(maxSeen, event.downloadedBytes)
            }
            assertEquals("the final emission must be the whole file", server.fileSize(), run.progress.last().downloadedBytes)
        } finally {
            run.kit.close()
        }
    }

    // ---- Spec 025 gap-fix (2026-12-03, P0): progress events must
    // never stall the download. The event bus used to be a
    // SUSPEND-overflow flow, so a Progress emit could suspend a worker
    // — inside maybeEmit holding its mutex (segment path) or inside
    // the read loop (single-stream path; playlist shares it via
    // host.emit).
    //
    // Measured correction to the audit's mechanism (2026-12-03,
    // standalone probes on kotlinx-coroutines 1.11.0 = the project's
    // version): a SUSPEND-overflow SharedFlow with replay=0 does NOT
    // suspend the emitter when NOBODY is collecting — unconsumed
    // values are dropped, so 300 emits into a 256-event bus complete
    // with no collector. The stall needs a LIVE, SLOW collector: with
    // a collector taking one event per 500 ms the same 300 emits time
    // out. In production the collectors are the detail screen (while
    // open) and the two notifiers (LinkExpired/CaptivePortal); a
    // stalled or overloaded one is what parks the worker. The fix
    // (DROP_OLDEST + tryEmit for Progress) removes the stall for every
    // consumer speed, including none.
    //
    // These tests force the overflow deterministically instead of
    // waiting minutes. The emit rate is bounded by the READ rate (an
    // emit happens at most once per read chunk), so a throttled
    // download does NOT overflow: one slow worker reads ~8 chunks/s
    // and emits ~50 events total (a 2 ms-tick throttled run passes
    // even pre-fix — measured 2026-12-03). The reliable lever is the
    // opposite: a FAST download with a 0 ms progress tick and LOW-tier
    // 32 KiB read buffers, so EVERY chunk read emits — 64 MiB / 32 KiB
    // = 2048 emits (8x the 256-event bus) on the segmented path,
    // 16 MiB / 32 KiB = 512 on single-stream. Re-splitting is off so
    // a parked victim cannot be rescued by a thief, and the stall
    // watchdog is set past every timeout so it cannot mask the stall
    // by restarting the parked worker.
    //
    // The DISCRIMINATING tests are the slow-consumer ones: pre-fix the
    // worker advances one 32 KiB chunk per collector tick (500 ms),
    // so its ~14 MiB remainder needs ~220 s (segment) / ~8 MiB in
    // ~128 s (single-stream) and withTimeout fires; post-fix both
    // complete in seconds. The no-consumer tests pass pre- and
    // post-fix (nothing ever blocks with no collector) and stay as
    // guards that an overflowing bus still completes the download.

    /** A fast multi-MiB download on its own fake server (the shared 1 MiB server stays single-stream). */
    private fun overflowKit(fileSize: Long): Pair<FakeHarness, EngineTestKit> {
        val overflowServer = FakeHarness(size = fileSize)
        val overflowKit = EngineTestKit(
            overflowServer,
            // LOW tier: 32 KiB read buffers (more reads per MiB) +
            // 0 ms progress tick (every read emits) + no re-splitting
            // (a stalled worker's segment is never stolen) + a stall
            // watchdog past every test timeout (it must not mask the
            // stall by restarting the parked worker).
            deviceProfile = DeviceProfile(DeviceTier.LOW, 3_000).copy(progressTickIntervalMs = 0),
            stallWatchdogThresholdMs = 300_000,
            resplittingEnabled = false,
        )
        return overflowServer to overflowKit
    }

    /**
     * Runs one overflowing download with a collector that takes 500 ms
     * per Progress event (a stalled/overloaded UI). Returns the
     * collected Progress events. Pre-fix the emitting worker parks
     * behind the slow collector and the download never finishes;
     * post-fix the engine never blocks on delivery and it completes.
     * No assertion here on the final emission equalling the file size:
     * a slow collector legitimately receives a subsample.
     */
    private suspend fun runWithSlowConsumer(
        overflowServer: FakeHarness,
        overflowKit: EngineTestKit,
        url: String,
        requestedConnections: Int?,
        timeoutMs: Long,
    ): Pair<Long, List<DownloadEvent.Progress>> {
        val progress = java.util.Collections.synchronizedList(mutableListOf<DownloadEvent.Progress>())
        val id = overflowKit.engine.enqueue(
            EnqueueRequest(url, requestedConnections = requestedConnections),
        )
        val collectJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch (start = CoroutineStart.UNDISPATCHED) {
            overflowKit.engine.observe(id).collect { event ->
                if (event is DownloadEvent.Progress) {
                    progress.add(event)
                    delay(500)
                }
            }
        }
        try {
            withTimeout(timeoutMs) {
                while (overflowKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
        } finally {
            collectJob.cancel()
        }
        return id to progress.toList()
    }

    private fun assertProgressMonotonic(progress: List<DownloadEvent.Progress>) {
        assertTrue("at least one Progress emission expected", progress.isNotEmpty())
        var maxSeen = 0L
        for (event in progress) {
            assertTrue(
                "progress must never decrease (saw ${event.downloadedBytes} after $maxSeen)",
                event.downloadedBytes >= maxSeen,
            )
            maxSeen = maxOf(maxSeen, event.downloadedBytes)
        }
    }

    @Test
    fun `segmented download completes with no progress consumer - overflowing the event bus never stalls workers`() = runBlocking {
        val (overflowServer, overflowKit) = overflowKit(64 * miB)
        try {
            // No observe(id) collector anywhere: ~2048 Progress emits
            // into a 256-event bus nobody reads. Passes pre- and
            // post-fix (an unconsumed SharedFlow drops values); kept
            // as the guard that an overflowing bus still completes.
            val id = overflowKit.engine.enqueue(
                EnqueueRequest(overflowServer.url("range-ok"), requestedConnections = 4),
            )
            withTimeout(120_000) {
                while (overflowKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = overflowKit.repository.get(id)!!
            assertEquals(overflowServer.expectedHash(1), row.actualHash)
            assertEquals(overflowServer.fileSize(), row.downloadedBytes)
            assertTrue(
                "must have run segmented (got ${overflowKit.repository.getSegments(id).size} segments)",
                overflowKit.repository.getSegments(id).size >= 4,
            )
        } finally {
            overflowKit.close()
            overflowServer.close()
        }
    }

    @Test
    fun `single-stream download completes with no progress consumer - overflowing the event bus never stalls the read loop`() = runBlocking {
        val (overflowServer, overflowKit) = overflowKit(16 * miB)
        try {
            // "no-range" serves AcceptRanges: none, so the 16 MiB file
            // stays single-stream: ~512 Progress emits into a 256-event
            // bus nobody reads. Same guard as the segmented case above.
            val id = overflowKit.engine.enqueue(EnqueueRequest(overflowServer.url("no-range")))
            withTimeout(60_000) {
                while (overflowKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = overflowKit.repository.get(id)!!
            assertEquals(overflowServer.expectedHash(1), row.actualHash)
            assertEquals(overflowServer.fileSize(), row.downloadedBytes)
        } finally {
            overflowKit.close()
            overflowServer.close()
        }
    }

    @Test
    fun `segmented download completes with a slow progress consumer - the engine never blocks on delivery`() = runBlocking {
        val (overflowServer, overflowKit) = overflowKit(64 * miB)
        try {
            // THE discriminating segment test: a collector taking
            // 500 ms per event. Pre-fix the worker parked inside
            // maybeEmit (holding its mutex) after the 256-event bus
            // filled, advancing one 32 KiB chunk per collector tick —
            // its ~14 MiB remainder needs ~220 s, so withTimeout fires.
            // Post-fix tryEmit/DROP_OLDEST never parks the worker.
            val (id, progress) = runWithSlowConsumer(
                overflowServer, overflowKit,
                overflowServer.url("range-ok"), requestedConnections = 4, timeoutMs = 120_000,
            )
            val row = overflowKit.repository.get(id)!!
            assertEquals(overflowServer.expectedHash(1), row.actualHash)
            assertEquals(overflowServer.fileSize(), row.downloadedBytes)
            assertTrue(
                "must have run segmented (got ${overflowKit.repository.getSegments(id).size} segments)",
                overflowKit.repository.getSegments(id).size >= 4,
            )
            assertProgressMonotonic(progress)
        } finally {
            overflowKit.close()
            overflowServer.close()
        }
    }

    @Test
    fun `single-stream download completes with a slow progress consumer - the engine never blocks on delivery`() = runBlocking {
        val (overflowServer, overflowKit) = overflowKit(16 * miB)
        try {
            // THE discriminating single-stream test: same slow
            // collector. Pre-fix the read loop parked on the emit,
            // advancing 32 KiB per 500 ms tick — the ~8 MiB remainder
            // needs ~128 s, so withTimeout fires. Post-fix it finishes
            // in seconds.
            val (id, progress) = runWithSlowConsumer(
                overflowServer, overflowKit,
                overflowServer.url("no-range"), requestedConnections = null, timeoutMs = 60_000,
            )
            val row = overflowKit.repository.get(id)!!
            assertEquals(overflowServer.expectedHash(1), row.actualHash)
            assertEquals(overflowServer.fileSize(), row.downloadedBytes)
            assertProgressMonotonic(progress)
        } finally {
            overflowKit.close()
            overflowServer.close()
        }
    }

    @Test
    fun `progress still reaches a consumer while the event bus overflows`() = runBlocking {
        val (overflowServer, overflowKit) = overflowKit(64 * miB)
        val progress = java.util.Collections.synchronizedList(mutableListOf<DownloadEvent.Progress>())
        try {
            // Same overflowing segmented download, but with a collector
            // attached (detail screen open): progress must still arrive,
            // monotonic, ending at the whole file. The fix drops only
            // what nobody reads.
            val id = overflowKit.engine.enqueue(
                EnqueueRequest(overflowServer.url("range-ok"), requestedConnections = 4),
            )
            val collectJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch (start = CoroutineStart.UNDISPATCHED) {
                overflowKit.engine.observe(id).collect { event ->
                    if (event is DownloadEvent.Progress) progress.add(event)
                }
            }
            try {
                withTimeout(120_000) {
                    while (overflowKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
                }
            } finally {
                collectJob.cancel()
            }
            val row = overflowKit.repository.get(id)!!
            assertEquals(overflowServer.expectedHash(1), row.actualHash)
            assertTrue("at least one Progress emission expected", progress.isNotEmpty())
            var maxSeen = 0L
            for (event in progress) {
                assertTrue(
                    "progress must never decrease (saw ${event.downloadedBytes} after $maxSeen)",
                    event.downloadedBytes >= maxSeen,
                )
                maxSeen = maxOf(maxSeen, event.downloadedBytes)
            }
            assertEquals("the final emission must be the whole file", overflowServer.fileSize(), progress.last().downloadedBytes)
        } finally {
            overflowKit.close()
            overflowServer.close()
        }
    }

    @Test
    fun `progress emissions carry the post-split segment table`() = runBlocking {
        requireRealHarness()
        val run = runSlowRange(slowRate = 4 * miB, collectProgress = true)
        try {
            val row = run.kit.repository.get(run.id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            val segments = run.kit.repository.getSegments(run.id)
            assertTrue("a steal must have happened", segments.size > 4)
            val thief = segments.maxByOrNull { it.segmentIndex }!!
            val victim = segments.single { val end = it.endByte; end != null && end + 1 == thief.startByte }
            val thiefEnd = requireNotNull(thief.endByte) { "thief must be bounded" }
            val victimEnd = requireNotNull(victim.endByte) { "victim must be bounded" }
            val thiefRange = thief.startByte to thiefEnd + 1
            val victimRange = victim.startByte to victimEnd + 1
            assertTrue(
                "at least one post-split emission must carry segmentCount > 4 with the thief + victim ranges",
                run.progress.any {
                    it.segmentCount > 4 &&
                        it.segmentRanges.contains(thiefRange) &&
                        it.segmentRanges.contains(victimRange)
                },
            )
        } finally {
            run.kit.close()
        }
    }

    @Test
    fun `sc001 stealing beats the no-stealing baseline by at least 30 percent`() = runBlocking {
        requireRealHarness()
        val total = server.fileSize()
        // T027 — measure the fast-connection rate first: a 4-connection
        // range-ok run, one 16 MiB segment per worker, so the wall time
        // is ~16 MiB / fastRate.
        val measureKit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            stallWatchdogThresholdMs = 10_000,
        )
        val fastMs = try {
            val startNs = System.nanoTime()
            val id = measureKit.engine.enqueue(
                EnqueueRequest(server.url("range-ok"), requestedConnections = 4),
            )
            withTimeout(120_000) {
                while (measureKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            (System.nanoTime() - startNs) / 1_000_000
        } finally {
            measureKit.close()
        }
        val fastRateBytesPerSec = (total / 4) * 1_000 / maxOf(fastMs, 1)
        // The contract launches the thief only after the victim reaches
        // the clip, so with ONE steal the expected ratio is
        // r + (1 - r²)/2 where r = slow/fast; the 0.70 bar needs r ≤ 0.225.
        // Target r = 0.15 for margin, rounded to whole MiB/s (T027: adjust
        // slowRate via the query parameter only). The default 4 MiB/s is
        // r ≈ 0.27 of a ~15 MB/s fast rate (expected ratio ≈ 0.73), so the
        // adjustment is needed whenever the fast rate is near 15 MB/s.
        val slowRateMiB = maxOf(1L, Math.round(0.15 * fastRateBytesPerSec / miB.toDouble()))
        val slowRate = slowRateMiB * miB
        println(
            "SC-001 T027: fast 4-conn range-ok=${fastMs}ms " +
                "fastRate=${fastRateBytesPerSec / miB} MiB/s slowRate=${slowRateMiB} MiB/s " +
                "(default 4 MiB/s would be r=${4.0 * miB / fastRateBytesPerSec})",
        )
        val baseline = runSlowRange(slowRate = slowRate, resplittingEnabled = false, collectProgress = true)
        try {
            val baselineRow = baseline.kit.repository.get(baseline.id)!!
            assertEquals(server.expectedHash(1), baselineRow.actualHash)
            assertEquals("baseline must not split (re-splitting off)", 4, baseline.kit.repository.getSegments(baseline.id).size)
        } finally {
            baseline.kit.close()
        }
        val stealing = runSlowRange(slowRate = slowRate, resplittingEnabled = true, collectProgress = true)
        try {
            val row = stealing.kit.repository.get(stealing.id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(total, row.downloadedBytes)
            val segments = stealing.kit.repository.getSegments(stealing.id)
            assertTrue("a steal must have grown the table past 4 (got ${segments.size})", segments.size > 4)
            assertSegmentsTileFile(stealing.kit.repository, stealing.id, total)
            assertServedIntervalsNearlyDisjoint(servedIntervals(stealing.logFromIndex, "slow-range"))
            // Progress monotonic through the steal.
            var maxSeen = 0L
            for (event in stealing.progress) {
                assertTrue("progress must never decrease", event.downloadedBytes >= maxSeen)
                maxSeen = maxOf(maxSeen, event.downloadedBytes)
            }
            // The slow segment's initial request is at slowStart, and no
            // thief ever starts there (thieves start at split points).
            val ranges = server.log().drop(stealing.logFromIndex)
                .filter { it.path.startsWith("/slow-range/file.bin") }
                .mapNotNull { parseRangeInterval(it.range) }
                .filterNot { it.first == 0L && it.second == 0L }
            assertEquals("exactly one request must start at slowStart (the slow segment)", 1, ranges.count { it.first == slowStartBytes })
            val ratio = stealing.elapsedMs.toDouble() / baseline.elapsedMs
            println("SC-001: baseline=${baseline.elapsedMs}ms stealing=${stealing.elapsedMs}ms ratio=$ratio (bar 0.70)")
            assertTrue("stealing (${stealing.elapsedMs} ms) must be ≤ 70% of baseline (${baseline.elapsedMs} ms), ratio=$ratio", ratio <= 0.70)
        } finally {
            stealing.kit.close()
        }
    }

    @Test
    fun `split boundary tiles the victim remaining range exactly`() = runBlocking {
        requireRealHarness()
        val run = runSlowRange(slowRate = 4 * miB)
        try {
            val row = run.kit.repository.get(run.id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertSegmentsTileFile(run.kit.repository, run.id, server.fileSize())
            val segments = run.kit.repository.getSegments(run.id)
            val thief = segments.maxByOrNull { it.segmentIndex }!!
            val victim = segments.single { val end = it.endByte; end != null && end + 1 == thief.startByte }
            // Served: the victim's bytes end at the split point (within the
            // 2 MiB socket-buffer noise floor — see servedIntervals) and the
            // thief serves [splitPoint, file end).
            val intervals = servedIntervals(run.logFromIndex, "slow-range").sortedBy { it.first }
            val victimServed = intervals.single { it.first == slowStartBytes }
            val thiefServed = intervals.single { it.first == thief.startByte }
            assertTrue(
                "victim served end (${victimServed.second}) must be within 2 MiB of the split point (${thief.startByte}) — 2 MiB is the socket-buffer noise floor, see servedIntervals",
                kotlin.math.abs(victimServed.second - thief.startByte) <= 2 * 1024 * 1024,
            )
            assertEquals("thief served must end at the file end", server.fileSize(), thiefServed.second)
            assertEquals("victim + thief must tile the victim's original range", server.fileSize(), victimServed.second.coerceAtMost(thief.startByte) + (thiefServed.second - thief.startByte))
        } finally {
            run.kit.close()
        }
    }

    @Test
    fun `sc004 live workers never exceed the per-file cap during stealing and at 32 connections`() = runBlocking {
        requireRealHarness()
        val run = runSlowRange(slowRate = 4 * miB)
        try {
            val row = run.kit.repository.get(run.id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertTrue(
                "peak live workers (${run.kit.engine.peakLiveWorkers(run.id)}) must be ≤ the 4-connection cap",
                run.kit.engine.peakLiveWorkers(run.id) <= 4,
            )
        } finally {
            run.kit.close()
        }
        val kit32 = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            // T029: the cap is put in force via the advanced
            // many_connections toggle first (2.1's 128-connection setup);
            // on HIGH the ceiling is 128, so the 32 requested
            // connections plan exactly 32 segments and the per-file cap
            // in force is 32.
            engineSettings = FakeEngineSettings(initial = true),
            stallWatchdogThresholdMs = 10_000,
        )
        try {
            val id = kit32.engine.enqueue(
                EnqueueRequest(server.url("range-ok"), requestedConnections = 32),
            )
            withTimeout(120_000) {
                while (kit32.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = kit32.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertTrue(
                "peak live workers (${kit32.engine.peakLiveWorkers(id)}) must be ≤ the 32-connection cap",
                kit32.engine.peakLiveWorkers(id) <= 32,
            )
        } finally {
            kit32.close()
        }
    }

    @Test
    fun `sc006 no-range stays single-stream with one segment row and no split`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("no-range"), requestedConnections = 8))
        // Poll the segment count WHILE it runs: a transient split would
        // show up here even if the final table looked clean.
        withTimeout(120_000) {
            while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) {
                // The row lands shortly after enqueue; once present it must stay 1.
                val count = kit.repository.getSegments(id).size
                if (count > 0) assertEquals("STREAM mode must never split", 1, count)
                delay(50)
            }
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(TransferKind.STREAM, row.transferKind)
        assertEquals(1, kit.repository.getSegments(id).size)
    }

    @Test
    fun `sc005b pause after the split resumes with zero bytes re-downloaded`() = runBlocking {
        requireRealHarness()
        val runKit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            stallWatchdogThresholdMs = 10_000,
        )
        try {
            // Victim throttled at 2 MiB/s (not the SC-001 4 MiB/s): the
            // split is recorded only when the victim reaches the clip,
            // ~4 s in — but the pause window AFTER the record is bounded
            // by the thief's unthrottled completion (~0.3 s), NOT by the
            // victim's throttle: the throttle widens the window BEFORE
            // the clip, and once the split is recorded the thief
            // finishes its half in well under a second. The poll below
            // is therefore tight (10 ms) and pause() is called in the
            // SAME iteration the split is observed — a 100 ms poll plus
            // any Room read or assert between the observation and the
            // pause misses the window on a loaded box (gates 1-3 missed
            // it three times: the download reached VERIFYING/COMPLETED
            // and the pause was a no-op).
            val id = runKit.engine.enqueue(EnqueueRequest(slowRangeUrl(2 * miB), requestedConnections = 4))
            // Wait until the split is recorded, then pause mid-download
            // in the same iteration. Fail fast if the download finishes
            // before any split is recorded — pausing a finished row is a
            // no-op and the PAUSED wait below would hang for 60 s instead
            // of reporting the miss.
            withTimeout(60_000) {
                while (true) {
                    if (runKit.repository.getSegments(id).size > 4) {
                        runKit.engine.pause(id)
                        break
                    }
                    val st = runKit.repository.get(id)?.status
                    if (st != null && st != DownloadStatus.RUNNING && st != DownloadStatus.PROBING) {
                        throw AssertionError("download reached $st before a split was recorded; cannot pause mid-download")
                    }
                    delay(10)
                }
            }
            val segmentsAtPause = runKit.repository.getSegments(id).size
            assertTrue("the split must be recorded before the pause", segmentsAtPause > 4)
            // pause() sets pauseRequested synchronously and only returns
            // after the workers finalize, so a status other than PAUSED
            // afterwards means the download finished first — fail fast
            // instead of hanging on the PAUSED wait.
            val statusAfterPause = runKit.repository.get(id)?.status
            assertEquals(
                "the download must have paused (it completed before the pause landed)",
                DownloadStatus.PAUSED,
                statusAfterPause,
            )
            // Durable offsets at pause time, keyed by segment index,
            // snapshotted AFTER pause() returns: the workers have
            // finalized (checkpoint committed), so this is the exact
            // paused durable state — stricter than a pre-pause snapshot,
            // which can understate durable by up to one checkpoint
            // interval. The zero-re-download proof is that every request
            // the resume issues starts at or after its segment's durable
            // offset — it never re-fetches a durably recorded byte.
            // (Served-byte intervals CANNOT prove this: for unthrottled
            // responses the server flushes the whole range into the
            // socket at once, so bytes the client never read are still
            // counted as "served" and a legitimate resume looks like an
            // overlap of ~4.5 MiB. Durable offsets are the engine-side
            // truth.)
            val durableAtPause = runKit.repository.getSegments(id)
                .associate { it.segmentIndex to it.downloadedBytes }
            // Wait for the pre-pause requests to be logged (the harness
            // logs a request when its response finishes or aborts — the
            // victim/thief requests abort at the pause) so the resume
            // index below separates pre-pause from resume requests.
            val slowBefore = server.log().count { it.path.startsWith("/slow-range/file.bin") }
            withTimeout(10_000) {
                var stableSince = System.currentTimeMillis()
                var last = slowBefore
                while (true) {
                    val now = server.log().count { it.path.startsWith("/slow-range/file.bin") }
                    if (now != last) {
                        last = now
                        stableSince = System.currentTimeMillis()
                    } else if (System.currentTimeMillis() - stableSince >= 1_000) {
                        break
                    }
                    delay(100)
                }
            }
            val resumeLogIndex = server.log().size
            runKit.engine.resume(id)
            withTimeout(120_000) {
                while (runKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            val row = runKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertSegmentsTileFile(runKit.repository, id, server.fileSize())
            // Zero bytes re-downloaded: every request the resume issued
            // starts at or after its segment's durable offset at pause.
            val finalSegments = runKit.repository.getSegments(id)
            val resumeEntries = server.log().drop(resumeLogIndex)
                .filter { it.path.startsWith("/slow-range/file.bin") && it.status == 206 }
                .mapNotNull { e -> parseRangeInterval(e.range)?.let { it to e } }
                .filterNot { (range, _) -> range.first == 0L && range.second == 0L }
            assertTrue("the resume must have re-requested the unfinished segments", resumeEntries.isNotEmpty())
            for ((range, entry) in resumeEntries) {
                val segment = finalSegments.singleOrNull { range.first in it.startByte..(it.endByte ?: Long.MAX_VALUE) }
                    ?: error("resume request $range matches no segment (entry ${entry.path})")
                val durable = durableAtPause[segment.segmentIndex] ?: 0L
                assertTrue(
                    "resume request $range must start at or after segment ${segment.segmentIndex}'s " +
                        "durable offset at pause (${segment.startByte + durable})",
                    range.first >= segment.startByte + durable,
                )
            }
        } finally {
            runKit.close()
        }
    }

    // ---- Phase 2.3 US1 (T013–T015): kill = 0 bytes -----------------

    /**
     * Ranges requested for one test's download, identified by its `?t=`
     * tag (same rule as ResumeHarnessTest: the harness routes on the bare
     * path but logs `pathWithQuery`, so the tag attributes log entries to
     * exactly one test; the 1-byte probe `Range: bytes=0-0` is excluded).
     */
    private fun rangesFor(tag: String, scenario: String): List<Pair<Long, Long>> =
        server.log()
            .filter { it.path.endsWith("/$scenario/file.bin?t=$tag") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }

    /**
     * Waits until this test's log entries have materialized: at least
     * [minCount] ranges for [tag]/[scenario] are present and the count
     * has been stable for 2 s (the harness logs a request only after
     * serving it, or after its write fails).
     */
    private suspend fun awaitLogSettled(tag: String, scenario: String, minCount: Int, timeoutMs: Long = 90_000) {
        withTimeout(timeoutMs) {
            var lastCount = -1
            var stableSince = System.currentTimeMillis()
            while (true) {
                val count = rangesFor(tag, scenario).size
                val now = System.currentTimeMillis()
                if (count != lastCount) {
                    lastCount = count
                    stableSince = now
                } else if (count >= minCount && now - stableSince >= 2_000) {
                    return@withTimeout
                }
                delay(500)
            }
        }
    }

    /**
     * Builds a fresh engine against [targetKit]'s repository and `.part`
     * files with REAL delays (the kit's engine records delays instead of
     * waiting) — the local form of a new app process after a kill.
     * Re-splitting is off so the per-segment range assertions are exact.
     */
    private fun freshEngineFor(
        targetKit: EngineTestKit,
        scope: CoroutineScope,
        repository: DownloadRepository = targetKit.repository,
        writerFactory: ((File) -> SegmentWriter)? = null,
        fsyncEnabled: Boolean = true,
        deviceProfile: DeviceProfile = targetKit.deviceProfile,
        healthCheck: (suspend () -> DatabaseHealth)? = null,
        healLog: HealLog = targetKit.healLog,
        faultHooks: FaultHooks? = null,
        checkpointBytesThreshold: Long = 4L * 1024 * 1024,
        checkpointTuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    ): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = targetKit.probeClient,
        downloadClient = targetKit.downloadClient,
        partDir = targetKit.partDir,
        deviceProfile = deviceProfile,
        healthBus = targetKit.healthBus,
        healLog = healLog,
        spacePreflight = targetKit.spacePreflight,
        publisher = targetKit.publisher,
        recovery = Recovery(repository, targetKit.partDir, deletePending = { uri -> targetKit.publisher.deletePending(uri) }),
        linkRefresher = null,
        executionHost = null,
        faultHooks = faultHooks,
        scope = scope,
        delayMs = { delay(it) },
        stallWatchdogThresholdMs = 10_000,
        resplittingEnabled = false,
        writerFactory = writerFactory ?: { SegmentWriter(it, fsyncEnabled) },
        fsyncEnabled = fsyncEnabled,
        healthCheck = healthCheck,
        checkpointBytesThreshold = checkpointBytesThreshold,
        checkpointTuning = checkpointTuning,
        engineSettings = targetKit.engineSettings,
        workerDispatcher = targetKit.workerDispatcher,
    )

    private fun freshEngine(
        scope: CoroutineScope,
        repository: DownloadRepository = kit.repository,
        writerFactory: ((File) -> SegmentWriter)? = null,
        fsyncEnabled: Boolean = true,
        deviceProfile: DeviceProfile = kit.deviceProfile,
        healthCheck: (suspend () -> DatabaseHealth)? = null,
        healLog: HealLog = kit.healLog,
        faultHooks: FaultHooks? = null,
        checkpointBytesThreshold: Long = 4L * 1024 * 1024,
        checkpointTuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    ): EngineImpl = freshEngineFor(
        kit, scope, repository, writerFactory, fsyncEnabled, deviceProfile,
        healthCheck, healLog, faultHooks, checkpointBytesThreshold, checkpointTuning,
    )

    @Test
    fun `sc001 kill mid-download resumes with zero bytes re-downloaded`() = runBlocking {
        requireRealHarness()
        // Engine 1: its own scope + REAL delays, so cancelling the scope
        // is the local form of killing the app process mid-download — no
        // pause(), no graceful checkpoint-on-exit beyond what the workers
        // already committed. The kill itself is simulated as in T039:
        // (1) pause() stops the workers promptly (it cancels their calls
        // and checkpoints); (2) the leftover state is rolled back to the
        // pre-pause snapshot — row RUNNING, segments at their snapshotted
        // durable offsets, `.part` left at its longer post-pause length —
        // exactly as a process kill would leave it (bytes written but
        // never checkpointed). The literal `kill -9` / force-stop /
        // swipe-away run on a phone stays an explicitly open on-device row.
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine1 = freshEngine(scope1)
        try {
            val tag = "t013-" + System.nanoTime()
            val id = engine1.enqueue(EnqueueRequest(server.url("slow") + "?t=$tag", requestedConnections = 8))
            withTimeout(60_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 0) break
                    delay(50)
                }
            }
            val durableBefore = kit.repository.getSegments(id)
                .associate { it.segmentIndex to it.downloadedBytes }
            assertTrue("must have durable bytes before the kill", durableBefore.values.sum() > 0)
            engine1.pause(id)
            val pausedRow = kit.repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, pausedRow.status)
            for (segment in kit.repository.getSegments(id)) {
                val durable = durableBefore[segment.segmentIndex] ?: 0L
                kit.repository.updateSegment(segment.copy(downloadedBytes = durable))
            }
            kit.repository.update(
                pausedRow.copy(
                    status = DownloadStatus.RUNNING,
                    downloadedBytes = durableBefore.values.sum(),
                ),
            )
            scope1.cancel()
            withTimeout(30_000) { scope1.coroutineContext[Job]!!.join() }
            assertEquals(
                "the leftover must still be RUNNING until a fresh engine reconciles it",
                DownloadStatus.RUNNING, kit.repository.get(id)!!.status,
            )

            // Engine 2: a fresh instance against the SAME repository and
            // the SAME .part file. Its startup reconcile converts the
            // RUNNING leftover to PAUSED and clamps every segment to its
            // trusted offset; resume then continues from there.
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine2 = freshEngine(scope2)
            try {
                engine2.resume(id)
                awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
                val row = kit.repository.get(id)!!
                assertEquals(server.expectedHash(1), row.actualHash)
                assertEquals(server.fileSize(), row.downloadedBytes)
                // Zero DURABLE bytes re-downloaded, per segment: exactly
                // one range starts at the segment start (engine 1's
                // initial fetch — a restart from zero would add a second
                // one); at least one range starts at or after the
                // snapshotted durable offset (engine 2's resume fetch);
                // and no range starts strictly between the segment start
                // and the snapshotted durable offset (that would re-fetch
                // a durable byte). Un-checkpointed tail bytes MAY be
                // re-fetched within the checkpoint-interval bound.
                awaitLogSettled(tag, "slow", minCount = 16)
                val ranges = rangesFor(tag, "slow")
                val segments = kit.repository.getSegments(id)
                for (segment in segments) {
                    val durable = durableBefore[segment.segmentIndex] ?: 0L
                    val starts = ranges.filter { it.first in segment.startByte..(segment.endByte ?: Long.MAX_VALUE) }
                        .map { it.first }
                    if (durable > 0) {
                        assertEquals("exactly one initial fetch per segment", 1, starts.count { it == segment.startByte })
                        assertEquals(
                            "exactly one resume fetch per segment, from its durable offset",
                            1, starts.count { it == segment.startByte + durable },
                        )
                        assertTrue(
                            "no range may start inside the durable span",
                            starts.none { it > segment.startByte && it < segment.startByte + durable },
                        )
                    } else {
                        assertTrue(
                            "a segment with no durable bytes resumes from its start",
                            starts.count { it == segment.startByte } in 1..2,
                        )
                    }
                }
            } finally {
                scope2.cancel()
            }
        } finally {
            runCatching { scope1.cancel() }
        }
    }

    /**
     * Crafts a single-segment row as if the app died at a segment
     * boundary: [segmentBytes] durable bytes on a [segmentState] segment
     * over a `.part` holding [partBytes] of generation-1 content.
     */
    private suspend fun insertCraftedRow(
        status: DownloadStatus,
        segmentState: SegmentState,
        segmentBytes: Long,
        partBytes: Long,
        scenario: String = "range-ok",
        tag: String? = null,
        noValidators: Boolean = false,
        publishedUri: String? = null,
        publishState: PublishState = PublishState.NONE,
        // CI-fix-39: tests that resume through a local kit (e.g. a
        // stripping probe client) seed the row in that kit's
        // repository/partDir; default is the class kit.
        targetKit: EngineTestKit = kit,
    ): Long {
        // CI-2: await the kit engine's startup reconcile before seeding.
        // The reconcile runs in the background from setUp; if it lands
        // between the insert below and the .part write, it sees
        // partPath="" and no .part on disk, so clampSegments trusts 0
        // bytes: a VERIFYING row is flipped to PAUSED with 0 bytes (the
        // startup-republish test then times out — the row is never
        // republished, exactly the CI run 46753634396 signature) and a
        // PAUSED row loses its durable offset. Awaiting ready makes the
        // reconcile finish on the empty database before the row exists.
        // This hardens every caller of this helper, not just one test.
        targetKit.engine.awaitReady()
        val total = server.fileSize()
        val now = System.currentTimeMillis()
        val url = server.url(scenario) + (tag?.let { "?t=$it" } ?: "")
        val id = targetKit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                // No strong ETag and no Last-Modified when noValidators:
                // the resume cannot prove the file is unchanged. (A
                // nullable etag param cannot express this — `?:` would
                // silently substitute the default.)
                etag = if (noValidators) null else "\"$total-1\"",
                lastModified = if (noValidators) null else "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = status,
                partPath = "",
                downloadedBytes = segmentBytes,
                publishedUri = publishedUri,
                publishState = publishState,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(targetKit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, 1).copyOf(partBytes.toInt()),
        )
        targetKit.repository.update(targetKit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        targetKit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = segmentBytes,
                state = segmentState,
            ),
        )
        return id
    }

    /**
     * Multi-segment form of [insertCraftedRow]: [downloadedPerSegment]
     * tiles `[0, total)` into equal contiguous segments (the last takes
     * the remainder), each holding its durable byte count over one `.part`
     * holding [partBytes] of generation-[generation] content.
     */
    private suspend fun insertCraftedSegmentsRow(
        status: DownloadStatus,
        downloadedPerSegment: List<Long>,
        partBytes: Long,
        scenario: String = "range-ok",
        tag: String? = null,
        generation: Int = 1,
    ): Long {
        // CI-2: same seeding-race guard as insertCraftedRow — await the
        // kit engine's startup reconcile before the insert, or it can
        // land between the insert and the .part write and clamp the row
        // to 0 trusted bytes (see the CI-2 comment in insertCraftedRow).
        kit.engine.awaitReady()
        val total = server.fileSize()
        val now = System.currentTimeMillis()
        val url = server.url(scenario) + (tag?.let { "?t=$it" } ?: "")
        val id = kit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-$generation\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = status,
                partPath = "",
                downloadedBytes = downloadedPerSegment.sum(),
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, generation).copyOf(partBytes.toInt()),
        )
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        val segmentSize = total / downloadedPerSegment.size
        downloadedPerSegment.forEachIndexed { index, downloaded ->
            val start = index * segmentSize
            val end = if (index == downloadedPerSegment.lastIndex) total - 1 else start + segmentSize - 1
            kit.repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = index,
                    startByte = start,
                    endByte = end,
                    downloadedBytes = downloaded,
                    state = if (downloaded >= end - start + 1) SegmentState.DONE else SegmentState.RUNNING,
                ),
            )
        }
        return id
    }

    /**
     * Runs [block] against a fresh engine on the kit's repository and
     * `.part` files with REAL delays — the local form of a new app
     * process after a kill — and cancels its scope afterwards.
     */
    private suspend fun <T> withFreshEngine(
        targetKit: EngineTestKit = kit,
        repository: DownloadRepository = targetKit.repository,
        writerFactory: ((File) -> SegmentWriter)? = null,
        fsyncEnabled: Boolean = true,
        deviceProfile: DeviceProfile = targetKit.deviceProfile,
        healthCheck: (suspend () -> DatabaseHealth)? = null,
        healLog: HealLog = targetKit.healLog,
        faultHooks: FaultHooks? = null,
        checkpointBytesThreshold: Long = 4L * 1024 * 1024,
        block: suspend (EngineImpl) -> T,
    ): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = freshEngineFor(
            targetKit,
            scope,
            repository = repository,
            writerFactory = writerFactory,
            fsyncEnabled = fsyncEnabled,
            deviceProfile = deviceProfile,
            healthCheck = healthCheck,
            healLog = healLog,
            faultHooks = faultHooks,
            checkpointBytesThreshold = checkpointBytesThreshold,
        )
        try {
            return block(engine)
        } finally {
            scope.cancel()
        }
    }

    /**
     * `awaitStatus` against an arbitrary repository (the class-level
     * [awaitStatus] reads the shared kit's repository; tests that build
     * a local kit need this form).
     */
    private suspend fun awaitStatusOn(
        repository: InMemoryRepository,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        awaitStatusIn(repository, id, *statuses, timeoutMs = timeoutMs)
    }

    @Test
    fun `kill at segment completion leaves the segment DONE or at its last checkpoint and still finishes with the correct hash`() = runBlocking {
        // (a) The completion save landed: the segment is DONE with its
        // final bytes and a complete .part.
        val doneId = insertCraftedRow(
            status = DownloadStatus.PAUSED,
            segmentState = SegmentState.DONE,
            segmentBytes = server.fileSize(),
            partBytes = server.fileSize(),
        )
        kit.engine.resume(doneId)
        awaitStatus(doneId, DownloadStatus.COMPLETED)
        val doneRow = kit.repository.get(doneId)!!
        assertEquals(server.expectedHash(1), doneRow.actualHash)
        assertEquals(server.fileSize(), doneRow.downloadedBytes)
        assertEquals(SegmentState.DONE, kit.repository.getSegments(doneId).single().state)

        // (b) The completion save did NOT land: the segment sits at its
        // last checkpoint (full bytes, still RUNNING) with a complete
        // .part. It is never half-recorded — resume re-fetches at most
        // that segment and still finishes with the correct hash. (After
        // T016 the (b) state is unreachable via the engine — completion
        // is one transaction — but recovery must still handle it.)
        val checkpointId = insertCraftedRow(
            status = DownloadStatus.PAUSED,
            segmentState = SegmentState.RUNNING,
            segmentBytes = server.fileSize(),
            partBytes = server.fileSize(),
        )
        kit.engine.resume(checkpointId)
        awaitStatus(checkpointId, DownloadStatus.COMPLETED)
        val checkpointRow = kit.repository.get(checkpointId)!!
        assertEquals(server.expectedHash(1), checkpointRow.actualHash)
        assertEquals(server.fileSize(), checkpointRow.downloadedBytes)
        assertEquals(SegmentState.DONE, kit.repository.getSegments(checkpointId).single().state)
    }

    @Test
    fun `paused download survives a kill still paused at the same durable offset`() = runBlocking {
        // The tag attributes log entries to exactly this download: the
        // real harness log is shared across tests and a previous test's
        // entries can materialize late, so an untagged path filter is
        // racy (ResumeHarnessTest rangesFor doc).
        val tag = "t015-" + System.nanoTime()
        // 1 MiB at 256 KiB/s takes ~4 s on the fake; pause mid-download.
        val id = kit.engine.enqueue(EnqueueRequest(server.url("slow") + "?t=$tag"))
        withTimeout(60_000) {
            while (true) {
                val row = kit.repository.get(id)
                if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 0) break
                delay(50)
            }
        }
        kit.engine.pause(id)
        val pausedRow = kit.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, pausedRow.status)
        val durableAtPause = pausedRow.downloadedBytes
        assertTrue("must have durable bytes before the kill", durableAtPause > 0)
        val segmentsAtPause = kit.repository.getSegments(id)
        // The harness logs a throttled request only after serving it (or
        // after its write fails), so the aborted initial GET may still
        // materialize later as one extra plain-GET entry — that is a
        // logging artifact, not engine activity. A silent resume, by
        // contrast, must first issue a ranged re-probe, so the assertion
        // below counts ranged entries for this download's tag only: none
        // may appear while the download sits paused.
        delay(500)
        val rangedAfterPause = server.log().count {
            it.path.endsWith("/slow/file.bin?t=$tag") && it.range != null
        }

        // A fresh engine starts against the same repository and .part:
        // its reconcile must leave the paused download paused at the same
        // durable offset — killing the app never silently resumes,
        // restarts, or loses a paused download.
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine2 = freshEngine(scope2)
        try {
            // ready runs at construction; give it a moment, then assert
            // nothing started on its own.
            withTimeout(10_000) {
                while (kit.healthBus.observe("core-engine").value == null) delay(50)
            }
            delay(2_000)
            val row = kit.repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, row.status)
            assertEquals("durable offset must survive the kill", durableAtPause, row.downloadedBytes)
            assertEquals(segmentsAtPause, kit.repository.getSegments(id))
            assertEquals(
                "no ranged request may be issued while the download sits paused after the kill",
                rangedAfterPause,
                server.log().count {
                    it.path.endsWith("/slow/file.bin?t=$tag") && it.range != null
                },
            )
            engine2.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
            val completed = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), completed.actualHash)
            assertEquals(server.fileSize(), completed.downloadedBytes)
        } finally {
            scope2.cancel()
        }
    }

    // ---- Phase 2.3 US3 (T019–T021): .part loss, validators, publish ----

    @Test
    fun `deleted part file re-fetches the whole file and leaves other downloads untouched`() = runBlocking {
        val total = server.fileSize()
        val half = total / 2
        // A: two segments with durable offsets over a complete .part —
        // then the .part is deleted, as a crash that lost the file would.
        val idA = insertCraftedSegmentsRow(
            status = DownloadStatus.PAUSED,
            downloadedPerSegment = listOf(256 * 1024L, 128 * 1024L),
            partBytes = total,
            scenario = "range-ok",
            tag = "t019a",
        )
        File(kit.partDir, "$idA.part").delete()
        // B: an unrelated paused download with an intact .part.
        val idB = insertCraftedRow(
            status = DownloadStatus.PAUSED,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "slow",
            tag = "t019b",
        )
        val rowBBefore = kit.repository.get(idB)!!
        val segmentsBBefore = kit.repository.getSegments(idB)

        withFreshEngine { engine ->
            engine.resume(idA)
            awaitStatus(idA, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        }
        val rowA = kit.repository.get(idA)!!
        assertEquals(server.expectedHash(1), rowA.actualHash)
        assertEquals(total, rowA.downloadedBytes)
        // The whole file was re-fetched from zero: each segment was
        // fetched exactly once, from its start — no byte was trusted
        // without a .part behind it.
        awaitLogSettled("t019a", "range-ok", minCount = 2)
        val startsA = rangesFor("t019a", "range-ok").map { it.first }.toSet()
        assertEquals(setOf(0L, half), startsA)
        // B was never touched: same row, same segments, no request.
        assertEquals(rowBBefore, kit.repository.get(idB))
        assertEquals(segmentsBBefore, kit.repository.getSegments(idB))
        assertTrue(
            "no request may be issued for the untouched download",
            server.log().none { it.path.endsWith("/slow/file.bin?t=t019b") },
        )
    }

    @Test
    fun `truncated part file resumes only from the bytes actually on disk`() = runBlocking {
        val total = server.fileSize()
        val half = total / 2
        // Two segments claim 384 KiB + 256 KiB durable, but the .part
        // holds only the first half: segment 0 trusts its 384 KiB,
        // segment 1 trusts nothing (its whole span is past the file).
        val id = insertCraftedSegmentsRow(
            status = DownloadStatus.PAUSED,
            downloadedPerSegment = listOf(384 * 1024L, 256 * 1024L),
            partBytes = half,
            scenario = "range-ok",
            tag = "t019b",
        )
        withFreshEngine { engine ->
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(total, row.downloadedBytes)
        assertTrue(kit.repository.getSegments(id).all { it.state == SegmentState.DONE })
        awaitLogSettled("t019b", "range-ok", minCount = 2)
        val starts = rangesFor("t019b", "range-ok").map { it.first }.toSet()
        assertEquals(
            "segment 0 resumes from its durable 384 KiB, segment 1 from its start — " +
                "no range may start inside a trusted span",
            setOf(384 * 1024L, half), starts,
        )
    }

    @Test
    fun `server file changed between kill and resume restarts from zero with the new hash`() = runBlocking {
        // Runs on a LOCAL fake harness, not the shared one: the real
        // harness has no reset endpoint and its mid-download-change
        // generation is process-global — once any earlier test flips it
        // to 2, every later download starts at generation 2 and no
        // change is left to detect. The fake resets its generation per
        // test, so the flip happens exactly here: the first download
        // serves generation-1 bytes while the next request sees 2.
        // (Fake = 1 MiB single-stream, so the restart evidence is the
        // plain-GET form.)
        val fake = FakeHarness()
        val localKit = EngineTestKit(fake)
        try {
            val id = localKit.engine.enqueue(EnqueueRequest(fake.url("mid-download-change")))
            withTimeout(60_000) {
                while (true) {
                    val row = localKit.repository.get(id)
                    if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 0) break
                    delay(50)
                }
            }
            localKit.engine.pause(id)
            val paused = localKit.repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, paused.status)
            assertTrue("pause must have saved generation-1 durable bytes", paused.downloadedBytes > 0)
            assertEquals("\"${fake.fileSize()}-1\"", paused.etag)

            withFreshEngine(targetKit = localKit) { engine ->
                engine.resume(id)
                awaitStatusOn(localKit.repository, id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
            }
            val row = localKit.repository.get(id)!!
            // The new file's hash proves no generation-1 byte survived: a
            // splice of old + new bytes would fail it.
            assertEquals(fake.expectedHash(2), row.actualHash)
            assertEquals(fake.fileSize(), row.downloadedBytes)
            // The restart re-fetched with a plain GET (a resumed offset
            // would have sent a Range instead).
            assertTrue(
                "the restart must have re-fetched the file from zero with a plain GET",
                fake.log().count {
                    it.path.endsWith("/mid-download-change/file.bin") && it.range == null
                } >= 2,
            )
            assertTrue(
                "no ranged resume may follow a validator mismatch",
                fake.log().none {
                    it.path.endsWith("/mid-download-change/file.bin") &&
                        it.range != null && it.range != "bytes=0-0"
                },
            )
        } finally {
            localKit.close()
            fake.close()
        }
    }

    @Test
    fun `200 response to a ranged resume skips the durable prefix when identity is proven`() = runBlocking {
        // "no-range" answers every request — including a ranged resume —
        // with a 200 and the full body. Engine-power (2026-12-05): the
        // row carries one segment, so the resume takes the single-stream
        // path; its strong ETag + Last-Modified match the server's, so
        // identity is proven and the 200 body is consumed by skipping
        // the durable prefix instead of discarding it and re-fetching
        // with a plain GET (the pre-skip behaviour this test used to
        // pin). The durable 256 KiB is kept, the file completes with
        // the generation-1 hash, and no plain GET ever happens.
        val id = insertCraftedRow(
            status = DownloadStatus.PAUSED,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "no-range",
            tag = "t020b",
        )
        withFreshEngine { engine ->
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        val entries = server.log().filter { it.path.endsWith("/no-range/file.bin?t=t020b") }
        val ranged200Index = entries.indexOfFirst { it.range != null && it.status == 200 }
        assertTrue("a ranged request must have been answered 200", ranged200Index >= 0)
        assertTrue(
            "the skip must consume the 200 body — no plain GET re-fetch after the 200",
            entries.none { it.range == null },
        )
        val intervals = entries.mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L } // the re-probe
        assertEquals("exactly one transfer range after the resume", 1, intervals.size)
        assertEquals(
            "the transfer must start at the checkpointed offset",
            256 * 1024L, intervals[0].first,
        )
    }

    @Test
    fun `416 on resume restarts cleanly with no retry loop`() = runBlocking {
        // CI-2: await startup first — same race the CI-54 lane fixed in
        // ResumeHarnessTest. The kit engine's startup reconcile runs in
        // the background; if it lands after the insert below but before
        // the part file is written, it sees partPath="" and no .part on
        // disk, so clampSegments trusts 0 bytes and clamps the row's
        // downloadedBytes to 0. The resume then starts at offset 0 with
        // a plain 200 GET instead of the ranged bytes=size- request, so
        // no 416 is ever observed (the download still completes with the
        // right hash — only the 416 assertion fails, exactly the CI run
        // 46753634396 signature). Awaiting ready here makes the
        // reconcile finish on the empty database before the row exists.
        kit.engine.awaitReady()
        // Craft a PAUSED row whose durable offset is exactly the file
        // size, so the resume asks for bytes=size- and the server
        // answers 416 (same craft as ResumeHarnessTest).
        val total = server.fileSize()
        val now = System.currentTimeMillis()
        val url = server.url("out-of-range-416") + "?t=t020c"
        val id = kit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-1\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = total,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(total, 1))
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))

        withFreshEngine { engine ->
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(total, row.downloadedBytes)
        assertTrue(
            "the 416 must have been observed exactly as a restart trigger",
            server.log().any { it.path.endsWith("/out-of-range-416/file.bin?t=t020c") && it.status == 416 },
        )
        // Completion inside the 60 s bound is itself the no-loop proof:
        // a retry loop would hit the 2-restart bound and FAIL with
        // OFFSET_REJECTED instead of completing promptly.
    }

    /**
     * CI-fix-39 (Fix 3, round-2 sibling of ResumeTest): a row with NO
     * stored validators resumes from the durable offset when the resume
     * re-probe PROVIDES fresh validators — the engine adopts them
     * (mirroring the parallel path's 2026-11-27 SC-12.2 fix) instead
     * of restarting from zero. The old leg asserted the pre-Fix-3
     * behaviour (a restart, i.e. a request with no Range) that
     * restarted EVERY validator-less file on the phone (Bug B); it is
     * superseded by this leg. The 1 MiB fake file is below the 2 MiB
     * split floor, so no parallel upgrade fires and this leg pins the
     * single-stream re-probe itself. Tag `t020d` is unique to this
     * leg, so the server-log filter needs no logBefore slice.
     */
    @Test
    fun `no-validator resume adopts the re-probe validators and continues from the saved offset`() = runBlocking {
        // No strong ETag and no Last-Modified: the resume cannot prove
        // the file is unchanged from the row alone — but the re-probe
        // provides fresh validators, so the engine adopts them.
        val id = insertCraftedRow(
            status = DownloadStatus.PAUSED,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "range-ok",
            tag = "t020d",
            noValidators = true,
        )
        withFreshEngine { engine ->
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("the resume must adopt the server's fresh etag", row.etag != null)
        assertTrue("the resume must adopt the server's fresh last-modified", row.lastModified != null)
        // No byte re-fetched: exactly one non-probe transfer range,
        // starting at the checkpointed offset — and no request without
        // a Range at all, which is what a restart from zero would send.
        // (The raw entries, not a mapNotNull'd list: dropping the
        // nulls first would make the no-restart check vacuous.)
        val entries = server.log().filter { it.path.endsWith("/range-ok/file.bin?t=t020d") }
        assertTrue(
            "resume must fetch from the saved offset, never from zero",
            entries.none { it.range == null },
        )
        val intervals = entries.mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L } // the re-probe
        assertEquals("exactly one transfer range after the resume", 1, intervals.size)
        assertEquals("the transfer must start at the checkpointed offset", 256 * 1024L, intervals[0].first)
    }

    /**
     * CI-fix-39 — the "never splice blindly" guard, kept explicitly
     * in this class too: when the row has NO validators AND the
     * resume re-probe ALSO returns none, there is nothing to adopt
     * and nothing to compare against, so the resume MUST restart
     * from zero (RESUME_UNSAFE_NO_VALIDATOR) instead of splicing
     * the tail onto unvalidated bytes. The fake harness always sends
     * ETag/Last-Modified, so no scenario can produce this case —
     * the leg strips the validators with a decorating probe client
     * (same seam as ResumeTest's decoy probe), leaving the server,
     * the row and the transfer untouched. Tag `t020e` is unique to
     * this leg.
     */
    @Test
    fun `no-validator resume restarts from zero when the re-probe also returns no validators`() = runBlocking {
        val realProbe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
        val strippingProbe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>) =
                realProbe.probe(url, headers).copy(
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    // Engine-power (2026-12-05): the strip covers all
                    // four validators — the 206 probe carries no hash
                    // anyway, but the guard must not depend on that.
                    contentHash = null,
                )
        }
        val stripKit = EngineTestKit(server, probeClientOverride = strippingProbe)
        try {
            val id = insertCraftedRow(
                status = DownloadStatus.PAUSED,
                segmentState = SegmentState.RUNNING,
                segmentBytes = 256 * 1024L,
                partBytes = 256 * 1024L,
                scenario = "range-ok",
                tag = "t020e",
                noValidators = true,
                targetKit = stripKit,
            )
            val logBefore = server.log().size
            withFreshEngine(targetKit = stripKit) { engine ->
                engine.resume(id)
                awaitStatusOn(stripKit.repository, id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
            }
            val row = stripKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // The restart re-downloaded from zero (a request with no
            // Range) — and no validator was ever adopted, because the
            // re-probe supplied none.
            assertTrue(
                "unsafe resume must restart from zero",
                server.log().drop(logBefore).any {
                    it.path.endsWith("/range-ok/file.bin?t=t020e") && it.range == null
                },
            )
            assertTrue("no validator may be adopted from a validator-less re-probe", row.etag == null)
            assertTrue("no last-modified may be adopted from a validator-less re-probe", row.lastModified == null)
            assertTrue("no content hash may be adopted from a validator-less re-probe", row.contentHash == null)
        } finally {
            stripKit.close()
        }
    }

    @Test
    fun `orphaned publish entry is cleaned at startup and the download still finishes`() = runBlocking {
        // A VERIFYING row that never completed, with a pending publish
        // entry pointing at a real file: the app died mid-publish.
        val orphanFile = File(kit.partDir, "orphan-publish.bin")
        orphanFile.writeBytes(ByteArray(16) { 0x7F })
        val id = insertCraftedRow(
            status = DownloadStatus.VERIFYING,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "range-ok",
            publishedUri = orphanFile.toURI().toString(),
            publishState = PublishState.PENDING_ENTRY,
        )
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = freshEngine(engineScope)
        try {
            // The fresh engine's startup reconcile cleans the orphan:
            // the pending entry is deleted, the row rests at PAUSED
            // with no publish state left behind.
            withTimeout(10_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (row?.status == DownloadStatus.PAUSED && row.publishedUri == null) break
                    delay(50)
                }
            }
            assertFalse("the orphaned pending file must be deleted", orphanFile.exists())
            assertEquals(PublishState.NONE, kit.repository.get(id)!!.publishState)
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
        } finally {
            engineScope.cancel()
        }
    }

    @Test
    fun `mid-verifying complete download is republished at startup without re-downloading`() = runBlocking {
        // A VERIFYING row whose bytes are all durable and whose .part
        // is complete: the app died after the download finished but
        // before publish landed. Startup must republish, not re-fetch.
        val id = insertCraftedRow(
            status = DownloadStatus.VERIFYING,
            segmentState = SegmentState.DONE,
            segmentBytes = server.fileSize(),
            partBytes = server.fileSize(),
            scenario = "range-ok",
            tag = "t021b",
        )
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = freshEngine(engineScope)
        try {
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertNotNull("the republish must record its published URI", row.publishedUri)
            assertTrue(
                "the republish must not download anything",
                server.log().none { it.path.endsWith("/range-ok/file.bin?t=t021b") },
            )
        } finally {
            engineScope.cancel()
        }
    }

    // ---- Phase 2.3 US5 (T025): corrupt-database startup ----

    @Test
    fun `corrupt database startup fails safe without touching part files or rows`() = runBlocking {
        // Seed a RUNNING download with durable bytes + a .part file, as
        // a crash would leave it. The gate's corrupt-file → Corrupt
        // mapping itself is proven against a real Room file in
        // DatabaseHealthGateTest (T007); this test proves the ENGINE's
        // half of the chain with the injected gate result — the exact
        // seam the production wiring uses — because a real Room database
        // cannot be built in this module's tests (the bundled-driver
        // bridge lives in :core-data's test sources).
        val id = insertCraftedRow(
            status = DownloadStatus.RUNNING,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "range-ok",
        )
        val partFile = File(kit.partDir, "$id.part")
        val partBytesBefore = partFile.readBytes()
        val rowBefore = kit.repository.get(id)!!
        val segmentsBefore = kit.repository.getSegments(id)

        // Any repository access at startup is a failure: reconcile must
        // be skipped entirely, so the wrapper records every call.
        val touched = mutableListOf<String>()
        val recording = object : DownloadRepository by kit.repository {
            private fun touch(name: String) {
                synchronized(touched) { touched.add(name) }
            }

            override suspend fun get(id: Long): DownloadEntity? {
                touch("get")
                return kit.repository.get(id)
            }

            override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> {
                touch("getByStatus")
                return kit.repository.getByStatus(status)
            }

            override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> {
                touch("getByStatuses")
                return kit.repository.getByStatuses(statuses)
            }

            override suspend fun getSegments(downloadId: Long): List<SegmentEntity> {
                touch("getSegments")
                return kit.repository.getSegments(downloadId)
            }

            override suspend fun update(download: DownloadEntity) {
                touch("update")
                kit.repository.update(download)
            }

            override suspend fun updateSegment(segment: SegmentEntity) {
                touch("updateSegment")
                kit.repository.updateSegment(segment)
            }

            override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {
                touch("checkpoint")
                kit.repository.checkpoint(downloadId, segmentId, downloadedBytes, now)
            }

            override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) {
                touch("checkpointSegments")
                kit.repository.checkpointSegments(downloadId, checkpoints, now)
            }

            override suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {
                touch("completeSegment")
                kit.repository.completeSegment(downloadId, segmentId, downloadedBytes, now)
            }

            override suspend fun insert(download: DownloadEntity): Long {
                touch("insert")
                return kit.repository.insert(download)
            }

            override suspend fun insertSegment(segment: SegmentEntity): Long {
                touch("insertSegment")
                return kit.repository.insertSegment(segment)
            }
        }
        val healEntries = mutableListOf<Triple<String, String, String?>>()
        val healLog = HealLog(
            HealLogSink { module, event, action, outcome ->
                synchronized(healEntries) { healEntries.add(Triple(module, event, outcome)) }
            },
        )

        withFreshEngine(
            repository = recording,
            healthCheck = { DatabaseHealth.Corrupt("test: flipped header bytes") },
            healLog = healLog,
        ) { engine ->
            // Startup itself must not crash — and enqueue awaits ready,
            // then rejects, which also proves ready completed.
            try {
                engine.enqueue(EnqueueRequest(server.url("range-ok")))
                fail("enqueue must reject with DB_CORRUPT")
            } catch (e: IllegalStateException) {
                assertEquals("DB_CORRUPT", e.message)
            }
            try {
                engine.resume(id)
                fail("resume must reject with DB_CORRUPT")
            } catch (e: IllegalStateException) {
                assertEquals("DB_CORRUPT", e.message)
            }
            try {
                engine.pause(id)
                fail("pause must reject with DB_CORRUPT")
            } catch (e: IllegalStateException) {
                assertEquals("DB_CORRUPT", e.message)
            }
            assertTrue(
                "reconcile must be skipped: no repository call at startup, got $touched",
                touched.isEmpty(),
            )
            assertEquals("the leftover row must be untouched (no resurrection)", rowBefore, kit.repository.get(id))
            assertEquals(segmentsBefore, kit.repository.getSegments(id))
            assertArrayEquals("the .part file must be untouched", partBytesBefore, partFile.readBytes())
            // The HealthBus report is the durable record: FAILED with
            // the clear reason, stable over time (no restart loop).
            val report1 = kit.healthBus.observe("core-engine").value
            assertEquals(Health.FAILED, report1?.health)
            assertEquals("DB_CORRUPT", report1?.reason)
            delay(2_000)
            assertEquals(
                "no second report may appear: the engine must not loop",
                report1, kit.healthBus.observe("core-engine").value,
            )
            assertTrue(
                "HealLog must record DB_CORRUPT",
                healEntries.any { it.second == "DB_CORRUPT" },
            )
            // Read-only observation is untouched by fail-safe mode.
            val observed = engine.observeAll().first()
            assertTrue("observeAll must still list the leftover", observed.any { it.id == id })
        }
    }

    // ---- Phase 2.3 US4 (T032): chaos ----

    /**
     * Bytes fetched twice, from the harness log (FR-005 bound). Served
     * intervals — `[range.start, range.start + bytesServed)` — are what
     * count, not requested ranges: a dropped retry legitimately
     * re-requests its segment's full range, but only the bytes the
     * server actually sent before the drop were fetched twice. Those
     * are bounded by one checkpoint interval (the 4 MiB byte trigger
     * caps the bytes since the last checkpoint, plus one buffer).
     */
    private fun assertRedownloadBounded(
        scenario: String,
        boundBytes: Long = 4L * 1024 * 1024 + 128 * 1024,
        logSizeBefore: Int = 0,
    ) {
        // Slice to this test's own entries: RealHarness.reset() is a
        // no-op (the real harness has no reset endpoint), so its log
        // accumulates across every test and every run against the same
        // long-running harness process — counting the whole log would
        // charge this test with earlier runs' identical ranges (the
        // flap overlap grew ~67 MiB per chunk run for exactly this
        // reason). The drop(logSizeBefore) slice is the established
        // pattern elsewhere in this file.
        val served = server.log().drop(logSizeBefore)
            .filter { it.path.endsWith("/$scenario/file.bin") }
            .mapNotNull { entry ->
                val range = parseRangeInterval(entry.range) ?: return@mapNotNull null
                if (range.first == 0L && range.second == 0L) return@mapNotNull null
                range.first to (range.first + entry.bytesServed)
            }
            .sortedBy { it.first }
        var overlap = 0L
        var coveredUntil = 0L
        for ((start, end) in served) {
            if (start < coveredUntil) overlap += minOf(end, coveredUntil) - start
            if (end > coveredUntil) coveredUntil = end
        }
        println("FR-005 re-downloaded bytes for $scenario: $overlap (bound $boundBytes)")
        assertTrue(
            "re-downloaded $overlap bytes, over the FR-005 bound $boundBytes",
            overlap <= boundBytes,
        )
    }

    /**
     * Recovery never retries itself in a loop within one startup: craft
     * a RUNNING leftover, run `reconcile()` twice, and assert the first
     * pass repairs it while the second pass is all-UNCHANGED.
     */
    private suspend fun assertDoubleReconcileIdempotent() {
        val id = insertCraftedRow(
            status = DownloadStatus.RUNNING,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "range-ok",
        )
        val recovery = Recovery(kit.repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) })
        val first = recovery.reconcile()
        assertEquals(DownloadStatus.PAUSED, kit.repository.get(id)!!.status)
        assertTrue("the first pass must repair the leftover", first.downloadsRepaired >= 1)
        val second = recovery.reconcile()
        assertTrue(
            "recovery must never loop: the second pass is all-UNCHANGED",
            second.perDownload.all { it.finding == RecoveryFindingKind.UNCHANGED },
        )
    }

    @Test
    fun `worker killed mid-segment loses no durable progress and the engine stays alive`() = runBlocking {
        // A PAUSED row with durable bytes is exactly what a worker kill
        // leaves behind: bytes committed, worker gone.
        val id = insertCraftedRow(
            status = DownloadStatus.PAUSED,
            segmentState = SegmentState.RUNNING,
            segmentBytes = 256 * 1024L,
            partBytes = 256 * 1024L,
            scenario = "range-ok",
        )
        val segmentsBefore = kit.repository.getSegments(id)
        val partBytesBefore = File(kit.partDir, "$id.part").readBytes()
        val throwingHooks = object : FaultHooks {
            override val failPartOpen = false
            override val failDbOpen = false
            override val throwInWorker = true
            override val failCheckpointAtClip = false
        }
        withFreshEngine(faultHooks = throwingHooks) { engine ->
            engine.resume(id)
            awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 60_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals("WORKER_FAILED", row.errorReason)
        assertEquals(
            "durable segments must survive the kill byte-identical",
            segmentsBefore, kit.repository.getSegments(id),
        )
        assertArrayEquals(
            "the .part bytes must survive the kill",
            partBytesBefore, File(kit.partDir, "$id.part").readBytes(),
        )
        assertEquals(Health.FAILED, kit.healthBus.observe("core-engine").value?.health)
        assertEquals("WORKER_FAILED", kit.healthBus.observe("core-engine").value?.reason)
        // The engine (process) is still alive: a clean engine downloads.
        val cleanKit = EngineTestKit(server)
        try {
            val id2 = cleanKit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            awaitStatusIn(cleanKit.repository, id2, DownloadStatus.COMPLETED, timeoutMs = 60_000)
            assertEquals(server.expectedHash(1), cleanKit.repository.get(id2)!!.actualHash)
        } finally {
            cleanKit.close()
        }
        // NOTE (proof): FR-014's "continues from there" half is NOT
        // asserted here — the engine's designed behaviour for this hook
        // (locked in by EngineFaultTest) is fail-fast with WORKER_FAILED,
        // and a FAILED row is terminal, so no resume can continue it.
        // Continuing needs the Phase 2.12 heal ladder (recycle the
        // worker); what 2.3 proves is the first half: no durable loss
        // and no crash. The pause-kill continuation IS proven by T013.
        assertDoubleReconcileIdempotent()
    }

    @Test
    fun `dropped-connection flap survives with durable state and completes without re-fetching`() = runBlocking {
        // Single-stream on purpose: the flap scenarios only drop
        // requests WITHOUT a Range header, and the parallel path always
        // ranges — in RANGE mode the drop never fires and the test
        // measured nothing but the 2.2 resplit steal tails (the victim's
        // served interval over-counts what the client consumed on
        // localhost). With one connection the plan is empty, the engine
        // takes the single-stream path, and its first request is a plain
        // GET (buildRequest sends no Range at offset 0) — which is what
        // the scenario drops at 50%. The retry then resumes by Range
        // from the durable offset.
        val logBefore = server.log().size
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("dropped-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertRedownloadBounded("dropped-connection", logSizeBefore = logBefore)
        assertDoubleReconcileIdempotent()
    }

    @Test
    fun `reset-connection flap survives with durable state and completes without re-fetching`() = runBlocking {
        // Single-stream, same as the dropped-connection flap above:
        // only a plain GET is reset by this scenario.
        val logBefore = server.log().size
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("reset-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertRedownloadBounded("reset-connection", logSizeBefore = logBefore)
        assertDoubleReconcileIdempotent()
    }

    // ---- Phase 2.3 US2 (T038): simulated power loss ----

    private data class PowerLossOutcome(
        val reRequestedPerSegment: Map<Long, Long>,
        val boundPerSegment: Map<Long, Long>,
        val hashMatches: Boolean,
        val completed: Boolean,
    )

    /**
     * Runs one simulated-power-loss scenario (T038): downloads 64 MiB
     * over 8 connections, cuts power at a captured loss moment (pause,
     * then roll the loss back to the snapshot), resumes with a fresh
     * engine, and measures the re-requested bytes per segment from the
     * RequestLog. Returns the outcome; the caller decides pass/fail so
     * the no-fsync variant's REQUIRED failure is itself asserted.
     */
    private suspend fun runPowerLossScenario(fsyncEnabled: Boolean): PowerLossOutcome {
        val variant = if (fsyncEnabled) "real" else "nofsync"
        val tag = "t038-$variant-" + System.nanoTime()
        val helper = SimulatedPowerLoss(
            delegate = kit.repository,
            partDir = kit.partDir,
            fsyncEnabled = fsyncEnabled,
        )
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine1 = freshEngine(
            scope1,
            writerFactory = { file -> helper.writerFor(file) },
            fsyncEnabled = fsyncEnabled,
        )
        try {
            val enqueueNanos = System.nanoTime()
            val id = engine1.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            // Wait until at least two checkpoints have landed and the
            // download is well under way, so the loss moment has a real
            // forced baseline behind it.
            withTimeout(120_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (helper.forceCallCount >= 2 &&
                        (row?.downloadedBytes ?: 0L) > 16L * 1024 * 1024
                    ) break
                    delay(100)
                }
            }
            val snapshot = helper.captureLossMoment(id)
            val killNanos = System.nanoTime()
            engine1.pause(id)
            helper.simulatePowerLoss(snapshot)
            scope1.cancel()
            withTimeout(30_000) { scope1.coroutineContext[Job]!!.join() }

            // The trusted offsets after the loss: the resume fetches
            // from exactly these, so the re-requested bytes per segment
            // are (live at loss − trusted).
            val trusted = kit.repository.getSegments(id)
                .associate { it.startByte to it.downloadedBytes }
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine2 = freshEngine(scope2, fsyncEnabled = fsyncEnabled)
            try {
                engine2.resume(id)
                awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 180_000)
            } finally {
                scope2.cancel()
            }
            val row = kit.repository.get(id)!!
            val hashMatches = row.actualHash == server.expectedHash(1)
            awaitLogSettled(tag, "range-ok", minCount = 8)
            val ranges = rangesFor(tag, "range-ok")
            // The resume fetch per segment starts at its trusted offset
            // (one range per segment, plus the pre-loss initial fetch
            // from the segment start) — verify the log shows exactly
            // that, so the re-requested count below is log-grounded.
            // A segment whose trusted offset is already its full length
            // (completed before the loss, or in the pause window after
            // the snapshot) has no resume fetch and re-requests 0.
            val segments = kit.repository.getSegments(id)
            for (segment in segments) {
                val length = (segment.endByte?.plus(1) ?: 0L) - segment.startByte
                val trust = trusted[segment.startByte] ?: 0L
                if (trust >= length) continue
                val starts = ranges.filter {
                    it.first in segment.startByte..(segment.endByte ?: Long.MAX_VALUE)
                }.map { it.first }.toSet()
                // The resume fetch starts at the ABSOLUTE offset
                // startByte + trusted (the engine requests
                // `Range: bytes=<startByte + downloadedBytes>-...`); the
                // trusted offset itself is segment-relative and is only
                // a log start for segment 0.
                assertTrue(
                    "segment ${segment.segmentIndex} must show its initial fetch and its resume fetch from the trusted offset",
                    segment.startByte in starts &&
                        (segment.startByte + trust) in starts,
                )
            }
            val reRequested = segments.associate { segment ->
                val live = snapshot.liveOffsets[segment.startByte] ?: 0L
                val trust = trusted[segment.startByte] ?: 0L
                segment.startByte to maxOf(0L, live - trust)
            }
            // The T038 bound formula (contract §10.3, spec FR-005):
            // re-requested bytes per active segment ≤ min(checkpoint
            // interval × measured per-segment throughput, 4 MiB),
            // where per-segment throughput is that segment's WRITTEN
            // bytes at kill time divided by the elapsed wall time from
            // enqueue to kill (the test's own clock + the kit's live
            // offsets), plus one buffer of overshoot/scheduling slack
            // (128 KiB). Written — not durable — bytes are the rate
            // that bounds the loss: the durable count trails the live
            // count by exactly the uncheckpointed tail being measured,
            // so a durable-based rate is 0 for a segment whose first
            // checkpoint window has not closed yet and systematically
            // underestimates the write rate by up to a full interval
            // of lag (measured: segment 1 wrote 3,735,552 bytes with
            // 0 durable bytes at the kill moment, which a
            // durable-based bound of 128 KiB cannot cover).
            val elapsedSec = (killNanos - enqueueNanos).toDouble() / 1_000_000_000.0
            val intervalSec = kit.deviceProfile.checkpointIntervalMs.toDouble() / 1000.0
            val bounds = segments.associate { segment ->
                val live = snapshot.liveOffsets[segment.startByte] ?: 0L
                val throughput = live.toDouble() / elapsedSec
                val bound = minOf(intervalSec * throughput, 4.0 * 1024.0 * 1024.0) + 128.0 * 1024.0
                segment.startByte to bound.toLong()
            }
            return PowerLossOutcome(reRequested, bounds, hashMatches, row.status == DownloadStatus.COMPLETED)
        } finally {
            runCatching { scope1.cancel() }
        }
    }

    @Test
    fun `sc002 simulated power loss costs at most one checkpoint interval per segment`() = runBlocking {
        requireRealHarness()
        val outcome = runPowerLossScenario(fsyncEnabled = true)
        assertTrue("the real build must complete after the power loss", outcome.completed)
        assertTrue("the real build must finish with the correct hash", outcome.hashMatches)
        // The T038 bound formula per segment (see runPowerLossScenario):
        // min(checkpoint interval × measured per-segment throughput,
        // 4 MiB) + 128 KiB slack. Printed before the assertions so a
        // failure still shows the measured values.
        println("SC-002 real build re-requested per segment (bytes): ${outcome.reRequestedPerSegment}")
        println("SC-002 real build bound per segment (bytes): ${outcome.boundPerSegment}")
        for ((start, reRequested) in outcome.reRequestedPerSegment) {
            val bound = outcome.boundPerSegment[start] ?: error("no bound for segment at $start")
            assertTrue(
                "segment at $start re-requested $reRequested bytes, over the $bound bound",
                reRequested <= bound,
            )
        }
    }

    @Test
    fun `sc008 no-fsync variant fails the power loss bound`() = runBlocking {
        requireRealHarness()
        val outcome = runPowerLossScenario(fsyncEnabled = false)
        val overBound = outcome.reRequestedPerSegment.any { (start, reRequested) ->
            reRequested > (outcome.boundPerSegment[start] ?: Long.MAX_VALUE)
        }
        val variantFailed = !outcome.hashMatches || overBound || !outcome.completed
        // A variant that passes is a FAILED test, not a pass: the whole
        // point of the seam is proving the ordering rule is load-bearing.
        assertTrue(
            "the no-fsync variant must fail SC-002 (hashMatches=${outcome.hashMatches}, " +
                "overBound=$overBound, completed=${outcome.completed}, " +
                "re-requested=${outcome.reRequestedPerSegment})",
            variantFailed,
        )
        println("SC-008 no-fsync variant re-requested per segment (bytes): ${outcome.reRequestedPerSegment}, hashMatches=${outcome.hashMatches}")
    }

    // ---- Phase 2.3 Polish (T041): checkpoint cost + write audit ----

    private data class ThroughputRun(val wallMs: Long, val writes: List<String>, val hash: String?)

    private suspend fun runThroughputVariant(
        checkpointIntervalMs: Long,
        checkpointBytesThreshold: Long,
        tag: String,
    ): ThroughputRun {
        val counting = CountingRepository(kit.repository)
        val profile = DeviceProfile(DeviceTier.MID, checkpointIntervalMs)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = freshEngine(
            scope,
            repository = counting,
            deviceProfile = profile,
            checkpointBytesThreshold = checkpointBytesThreshold,
        )
        try {
            val start = System.currentTimeMillis()
            val id = engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 180_000)
            val wall = System.currentTimeMillis() - start
            return ThroughputRun(wall, counting.writeCalls.toList(), kit.repository.get(id)?.actualHash)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `sc007 checkpointing costs less than five percent and writes only on checkpoint triggers`() = runBlocking {
        requireRealHarness()
        // Warm-up (untimed): the first 64 MiB run pays JVM/OkHttp
        // warm-up, which would otherwise swamp the 5% comparison.
        runThroughputVariant(Long.MAX_VALUE, Long.MAX_VALUE, "t041-warmup-" + System.nanoTime())
        // Three interleaved rounds per variant; the comparison uses
        // MEDIANS, not single runs — sub-second downloads are noisy
        // (GC, scheduling) and one slow run would otherwise decide it.
        val enabledRuns = mutableListOf<ThroughputRun>()
        val suppressedRuns = mutableListOf<ThroughputRun>()
        repeat(3) { round ->
            enabledRuns.add(runThroughputVariant(2_000, 4L * 1024 * 1024, "t041-on-$round-" + System.nanoTime()))
            suppressedRuns.add(runThroughputVariant(Long.MAX_VALUE, Long.MAX_VALUE, "t041-off-$round-" + System.nanoTime()))
        }
        val enabled = enabledRuns.sortedBy { it.wallMs }[1]
        val suppressed = suppressedRuns.sortedBy { it.wallMs }[1]
        for (run in enabledRuns) assertEquals(server.expectedHash(1), run.hash)
        for (run in suppressedRuns) assertEquals(server.expectedHash(1), run.hash)
        println("SC-007 wall times (ms): enabled=${enabledRuns.map { it.wallMs }} suppressed=${suppressedRuns.map { it.wallMs }}")
        println("SC-007 enabled write calls (${enabled.writes.size}): ${enabled.writes}")
        println("SC-007 suppressed write calls (${suppressed.writes.size}): ${suppressed.writes}")
        // Write audit FIRST, wall-time bar LAST: both are T041
        // acceptance, and the wall-time assertion aborting first would
        // hide the audit result. The wall-time bar is the owner's
        // trade-off call (FULL costs ~20% — see the proof), not a
        // silent pass: this test still fails while the bar is missed.
        // Write audit: checkpoint writes in the enabled run are bounded
        // by the FR-003 cadence (one per segment per interval, plus
        // completions) — and nowhere near one per 8 KiB buffer write
        // (8192 writes for 64 MiB). Phase 8.1: the coordinator's
        // batched commit reports the site `commitCheckpointSegments`
        // (EngineImpl method reference); the direct clip/completion
        // checkpoints still report the older names.
        val checkpointSites = setOf("checkpointSegment", "checkpoint", "tryCheckpointSegment", "tryCheckpoint", "commitCheckpointSegments")
        val enabledCheckpoints = enabled.writes.count { it in checkpointSites }
        val segments = 8
        val intervals = enabled.wallMs / 2_000 + 2
        assertTrue(
            "enabled run made $enabledCheckpoints checkpoint writes, over the FR-003 bound ${segments * intervals}",
            enabledCheckpoints <= segments * intervals,
        )
        assertTrue(
            "enabled run made ${enabled.writes.size} DB writes for 64 MiB — must stay far below one per 8 KiB buffer (8192)",
            enabled.writes.size < 200,
        )
        // Suppressed run: no periodic checkpoint write at all — only
        // the per-segment completion saves.
        val suppressedCheckpoints = suppressed.writes.count { it in checkpointSites }
        assertEquals("suppressed run must make zero checkpoint writes", 0, suppressedCheckpoints)
        val slower = maxOf(enabled.wallMs, suppressed.wallMs)
        val faster = minOf(enabled.wallMs, suppressed.wallMs)
        assertTrue(
            "checkpointing must cost < 5% (enabled median=${enabled.wallMs}ms, suppressed median=${suppressed.wallMs}ms)",
            (slower - faster).toDouble() / faster < 0.05,
        )
    }

    // ---- Phase 2.3 Polish (T043–T044) ----

    @Test
    fun `unknown length download checkpoints its durable offset and resumes from it`() = runBlocking {
        requireRealHarness()
        val tag = "t043-" + System.nanoTime()
        val id = kit.engine.enqueue(EnqueueRequest(server.url("chunked") + "?t=$tag"))
        withTimeout(120_000) {
            while (true) {
                val row = kit.repository.get(id)
                if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 1024 * 1024) break
                delay(50)
            }
        }
        kit.engine.pause(id)
        val paused = kit.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, paused.status)
        assertNull("chunked has no known length", paused.totalBytes)
        val durableAtPause = paused.downloadedBytes
        assertTrue(
            "the unknown-length download must have a checkpointed durable offset",
            durableAtPause > 0,
        )
        assertEquals(
            "the segment row carries the same durable offset",
            durableAtPause, kit.repository.getSegments(id).single().downloadedBytes,
        )
        withFreshEngine { engine ->
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 180_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        awaitLogSettled(tag, "chunked", minCount = 1)
        val starts = rangesFor(tag, "chunked").map { it.first }
        assertTrue(
            "the resume must fetch from the durable offset $durableAtPause",
            starts.contains(durableAtPause),
        )
        assertTrue(
            "the resume must never re-fetch from inside the durable span",
            starts.none { it in 1 until durableAtPause },
        )
    }

    @Test
    fun `part file longer than claimed trusts durable offsets not file length`() = runBlocking {
        val total = server.fileSize()
        // A stale preallocated .part: the file end plus 512 KiB of zeros
        // past the claimed end — sparse regions are never downloaded bytes.
        val id = insertCraftedSegmentsRow(
            status = DownloadStatus.PAUSED,
            downloadedPerSegment = listOf(256 * 1024L, 128 * 1024L),
            partBytes = total + 512 * 1024L,
            scenario = "range-ok",
            tag = "t044",
        )
        val partFile = File(kit.partDir, "$id.part")
        assertEquals(total + 512 * 1024L, partFile.length())
        val segmentsBefore = kit.repository.getSegments(id)
        withFreshEngine { engine ->
            // Give startup reconcile a moment, then assert it trusted
            // the durable offsets: no offset grew from the file length,
            // and the .part was not truncated.
            delay(2_000)
            assertEquals(segmentsBefore, kit.repository.getSegments(id))
            assertEquals(total + 512 * 1024L, partFile.length())
            assertEquals(384 * 1024L, kit.repository.get(id)!!.downloadedBytes)
            engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        }
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(total, row.downloadedBytes)
        awaitLogSettled("t044", "range-ok", minCount = 2)
        val starts = rangesFor("t044", "range-ok").map { it.first }.toSet()
        // CI-36: the expectation used to hardcode "two 32 MiB segments"
        // (seg1 at 32 MiB + 128 KiB), but this harness file is 1 MiB, so
        // the two segments are total/2 (512 KiB) each: seg0 resumes at
        // its 256 KiB durable offset, seg1 at total/2 + its 128 KiB
        // durable offset. Compute from total so the assertion stays
        // correct if the harness file size changes; the engine was
        // already resuming from the right durable offsets.
        assertEquals(
            "each segment resumes from its durable offset, never from the file length",
            setOf(256 * 1024L, total / 2 + 128 * 1024L), starts,
        )
    }
}
