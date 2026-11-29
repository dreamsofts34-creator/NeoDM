package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Harness-backed error tests (T050, FR-031–FR-033, quickstart V6, SC-006).
 *
 * Against live harness scenarios: `rate-limited-429` (waits ≥
 * `Retry-After`, capped 300 s), `unavailable-503`, `dropped-connection`
 * (stall re-queue from offset), `truncated-body`, `disk-full` (507 →
 * never-retry), `signed-url-expiry` (410 → FAILED `LINK_EXPIRED`, no
 * retry), and a 404 case (fails at once, no retry).
 *
 * Retry waits are recorded by the test kit's `delayMs` (never waited on
 * the wall clock) — the assertions read the recorded waits, not time.
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set.
 */
class ErrorHarnessTest {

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
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = useKit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * Gate fix 2026-11-28 (round 3, fix-12 pattern): the live
     * `rate-limited-429` / `unavailable-503` scenarios 429/503 only
     * the FIRST request since the harness started, so in a grouped run
     * another suite consumes the fault first and these legs record no
     * Retry-After wait (run 2: "a >= 5000 ms Retry-After wait must have
     * been recorded, got []"). Scripted instead: the first call gets
     * the status + `Retry-After: 5`, every later call serves
     * deterministic bytes (generation 1, the harness's seed). The
     * real-scenario proof stays valid from the isolated runs
     * (ErrorHarnessTest 8/8 in the Phase 2 follow-up and in gate
     * run 1).
     */
    private class RetryAfterFactory(
        private val totalBytes: Long,
        private val status: Int,
    ) : Call.Factory {
        private val fired = AtomicBoolean(false)

        override fun newCall(request: Request): Call =
            FakeCall(request) {
                if (fired.compareAndSet(false, true)) errorResponse(request) else serveResponse(request)
            }

        private fun errorResponse(request: Request): Response {
            val bodyBytes = """{"error":"scripted","status":$status}""".toByteArray()
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = bodyBytes.size.toLong()
                override fun source(): okio.BufferedSource = Buffer().write(bodyBytes)
            }
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Scripted $status")
                .header("Content-Type", "application/json")
                .header("Content-Length", bodyBytes.size.toString())
                .header("Retry-After", "5")
                .body(body)
                .build()
        }

        private fun serveResponse(request: Request): Response {
            val rangeHeader = request.header("Range")
            val (start, end) = if (rangeHeader == null) {
                0L to (totalBytes - 1)
            } else {
                val spec = rangeHeader.trim().removePrefix("bytes=").trim()
                val dash = spec.indexOf('-')
                val s = spec.substring(0, dash).trim().toLong()
                val endText = spec.substring(dash + 1).trim()
                s to if (endText.isEmpty()) totalBytes - 1 else minOf(endText.toLong(), totalBytes - 1)
            }
            val statusCode = if (rangeHeader == null) 200 else 206
            val length = (end - start + 1).toInt()
            val bytes = ByteArray(length) { i -> FakeHarness.deterministicByte(start + i, 1) }
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = bytes.size.toLong()
                override fun source(): okio.BufferedSource = Buffer().write(bytes)
            }
            val builder = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(statusCode)
                .message(if (statusCode == 206) "Partial Content" else "OK")
                .header("Content-Length", length.toString())
                .header("ETag", "\"$totalBytes-1\"")
                .header("Last-Modified", "Wed, 01 Jan 2025 00:00:00 GMT")
                .header("Accept-Ranges", "bytes")
                .body(body)
            if (statusCode == 206) builder.header("Content-Range", "bytes $start-$end/$totalBytes")
            return builder.build()
        }
    }

    private fun probeResult(totalBytes: Long, finalUrl: String) = ProbeResult(
        finalUrl = finalUrl,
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
    )

    /** A kit whose probe + download clients are scripted (no live scenario). */
    private fun scriptedKit(status: Int): Pair<EngineTestKit, Long> {
        val totalBytes = server.fileSize()
        val url = server.url(if (status == 429) "rate-limited-429" else "unavailable-503")
        val scripted = EngineTestKit(
            server,
            probeClientOverride = FakeProbeClient(probeResult(totalBytes, url)),
            downloadClientOverride = RetryAfterFactory(totalBytes, status),
        )
        return scripted to totalBytes
    }

    @Test
    fun `429 honours retry-after - waits at least 5s then completes`() = runBlocking {
        val (scripted, _) = scriptedKit(429)
        try {
            val id = scripted.engine.enqueue(EnqueueRequest(server.url("rate-limited-429")))
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = scripted)
            val row = scripted.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            // The download's first attempt hit the scripted 429 and
            // recorded the 5 s Retry-After wait (honoured, capped at
            // 300 s) instead of waiting on the wall clock.
            assertTrue(
                "a >= 5000 ms Retry-After wait must have been recorded, got ${scripted.delays}",
                scripted.delays.any { it >= 5_000L },
            )
            assertTrue("no wait may exceed the 300 s cap", scripted.delays.all { it <= 300_000L })
        } finally {
            scripted.close()
        }
    }

    @Test
    fun `503 honours retry-after - waits at least 5s then completes`() = runBlocking {
        val (scripted, _) = scriptedKit(503)
        try {
            val id = scripted.engine.enqueue(EnqueueRequest(server.url("unavailable-503")))
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = scripted)
            val row = scripted.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertTrue(
                "a >= 5000 ms Retry-After wait must have been recorded, got ${scripted.delays}",
                scripted.delays.any { it >= 5_000L },
            )
            assertTrue("no wait may exceed the 300 s cap", scripted.delays.all { it <= 300_000L })
        } finally {
            scripted.close()
        }
    }

    @Test
    fun `dropped-connection re-queues from the durable offset and completes`() = runBlocking {
        // Single-stream (requestedConnections = 1): the drop fault fires
        // only on requests WITHOUT a Range header, and parallel workers
        // always range — a parallel download would never see the fault
        // (and record no retry). On the 1 MiB fake the file is below the
        // 2 MiB split threshold, so it was single-stream there by
        // accident; on the 64 MiB real harness it must be forced.
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("dropped-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        // The drop cost a retry attempt, recorded on the row.
        assertTrue("the drop must have been recorded as a retry", row.retryCount >= 1)
    }

    @Test
    fun `truncated-body never completes short - it retries and finishes whole`() = runBlocking {
        // Single-stream, like dropped-connection: the truncation fault
        // fires only on un-ranged requests.
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("truncated-body"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("the truncation must have been recorded as a retry", row.retryCount >= 1)
    }

    @Test
    fun `server 507 disk-full never retries and fails with a clear reason`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("disk-full")))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = kit.repository.get(id)!!
        assertEquals("SERVER_STORAGE_FULL", row.errorReason)
        assertEquals(DownloadStatus.FAILED, row.status)
        // Never-retry: no retry wait was ever recorded.
        assertTrue("507 must not retry, got delays ${kit.delays}", kit.delays.isEmpty())
        assertEquals(0, row.retryCount)
    }

    @Test
    fun `410 signed-url-expiry fails LINK_EXPIRED with no retry and no refresher`() = runBlocking {
        // No LinkRefresher is wired in Phase 1 (FR-046) — a 410 fails.
        // The fake answers 410 to any `signed-url-expiry` request, but
        // the real harness answers 403 (invalid signature) to an
        // UNSIGNED URL and 410 only to a genuinely EXPIRED one — so on
        // the real harness a signed URL is issued first and its 30 s
        // validity window is waited out before enqueueing (same pattern
        // as EngineHarnessTest's `failed probe` test).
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
        assertEquals(DownloadStatus.FAILED, row.status)
        assertTrue("410 must not retry, got delays ${kit.delays}", kit.delays.isEmpty())
        assertEquals(0, row.retryCount)
    }

    @Test
    fun `404 fails at once with no retry`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("no-such-scenario")))
        awaitStatus(id, DownloadStatus.FAILED)
        val row = kit.repository.get(id)!!
        assertEquals("NOT_FOUND", row.errorReason)
        assertEquals(DownloadStatus.FAILED, row.status)
        assertTrue("404 must not retry, got delays ${kit.delays}", kit.delays.isEmpty())
        assertEquals(0, row.retryCount)
    }

    @Test
    fun `engine works with a null link refresher - 410 still fails cleanly`() = runBlocking {
        // The kit wires linkRefresher = null by default; this test pins
        // that the engine compiles and runs with it absent (contract).
        // Signed URL on the real harness (see the 410 test above): the
        // fake answers 410 to an unsigned request, the real harness
        // answers 403 — only a genuinely expired signed URL gives 410.
        val target = if (server is RealHarness) {
            val signed = (server as RealHarness).signUrl("signed-url-expiry")
            val exp = signed.substringAfter("exp=").substringBefore("&").toLong()
            val waitMs = (exp - System.currentTimeMillis() / 1000 + 2) * 1000
            if (waitMs > 0) delay(waitMs)
            signed
        } else {
            server.url("signed-url-expiry")
        }
        val kitWithNullRefresher = EngineTestKit(server, linkRefresher = null)
        try {
            val id = kitWithNullRefresher.engine.enqueue(
                EnqueueRequest(target),
            )
            withTimeout(60_000) {
                while (kitWithNullRefresher.repository.get(id)?.status != DownloadStatus.FAILED) delay(50)
            }
            assertEquals(
                "LINK_EXPIRED",
                kitWithNullRefresher.repository.get(id)!!.errorReason,
            )
        } finally {
            kitWithNullRefresher.close()
        }
    }
}
