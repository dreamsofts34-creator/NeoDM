package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * CI-fix-31 (Lane A) — F09: the probe runs off Main, and an error
 * transfer leaves run-6 evidence in the diagnostics.
 *
 * 1. Run 5 proved the probe threw `NetworkOnMainThreadException`:
 * the editor's Start enqueues from `viewModelScope` (Main), and
 * `enqueue → probeWithRetry → probeFor` did blocking OkHttp
 * `execute()` on the calling thread. The probe I/O now runs on the
 * engine's IO dispatcher regardless of the caller.
 * 2. Run 5's transfer 403 could not be explained statically (the
 * transfer client is already HTTP/1.1-only; curl gets 200 with the
 * exact transfer header set), so error responses now log safe
 * headers + a sanitized body prefix — run 6 reads the cause from
 * the response instead of guessing it.
 */
class CiFix31Test {

    private lateinit var server: ScenarioServer

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun okProbe(
        totalBytes: Long? = 1024,
        rangeSupported: Boolean = true,
        onProbe: ((String) -> Unit)? = null,
    ): ProbeClient = object : ProbeClient {
        override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
            onProbe?.invoke(url)
            return ProbeResult(
                finalUrl = url,
                redirectTrail = emptyList(),
                totalBytes = totalBytes,
                rangeSupported = rangeSupported,
                etag = null,
                etagWeak = null,
                lastModified = null,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                isTrap = false,
                failureReason = null,
                httpStatus = 206,
            )
        }
    }

    @Test
    fun `probe runs off the calling thread`() = runBlocking {
        // The recording probe notes the thread it runs on. Called
        // from this (test) thread, the probe must NOT run here — the
        // production caller is the Main thread, where blocking I/O
        // throws NetworkOnMainThreadException (run 5). Without the
        // fix this assertion fails: probeFor ran on the caller.
        val callingThread = Thread.currentThread().name
        var probeThread: String? = null
        val kit = EngineTestKit(
            server,
            probeClientOverride = okProbe { probeThread = Thread.currentThread().name },
        )
        try {
            val result = kit.engine.probe("https://example.com/file.zip")
            assertEquals(null, result.failureReason)
            val thread = requireNotNull(probeThread) { "probe never ran" }
            assertNotEquals("probe must leave the calling thread", callingThread, thread)
            assertTrue(
                "probe runs on the IO pool, not the caller: $thread",
                thread.startsWith("DefaultDispatcher-worker"),
            )
        } finally {
            kit.close()
        }
    }

    @Test
    fun `error transfer logs status headers and body prefix`() = runBlocking {
        // The fake harness "disk-full" scenario answers 507 with a
        // plain-text body. The probe is faked successful (ranged
        // transfer), so the transfer is the path under test — the
        // diagnostic must carry the status, the content type, and
        // the body text run 6 needs to identify a bot-guard 403.
        val diagnostics = mutableListOf<Pair<String, String>>()
        val diagnosticsLock = Any()
        val kit = EngineTestKit(
            server,
            probeClientOverride = okProbe(),
            logcatRecorder = { tag, message ->
                synchronized(diagnosticsLock) { diagnostics.add(tag to message) }
            },
        )
        try {
            val id = kit.engine.enqueue(EnqueueRequest(server.url("disk-full")))
            withTimeout(60_000) {
                while (true) {
                    val lines = synchronized(diagnosticsLock) { diagnostics.toList() }
                    val match = lines.firstOrNull { (tag, message) ->
                        // Two NeoDM/transfer lines carry status=507 for one
                        // response: the CI-fix-30 summary line
                        // (host/status/ua) and the logErrorResponse detail
                        // line (server/content-type/body). Match the detail
                        // line — the summary line has no content-type.
                        tag == "NeoDM/transfer" && message.contains("status=507") &&
                            message.contains("content-type=")
                    }
                    if (match != null) {
                        assertTrue(
                            "error line carries the content type: ${match.second}",
                            match.second.contains("content-type=text/plain"),
                        )
                        assertTrue(
                            "error line carries the body prefix: ${match.second}",
                            match.second.contains("simulated_disk_full"),
                        )
                        return@withTimeout
                    }
                    // The row may fail before the line lands; stop
                    // polling then — the assertion above is the test.
                    if (kit.repository.get(id)?.status == DownloadStatus.FAILED) {
                        error("row failed without an error-transfer diagnostic: $lines")
                    }
                    delay(50)
                }
            }
        } finally {
            kit.close()
        }
    }
}
