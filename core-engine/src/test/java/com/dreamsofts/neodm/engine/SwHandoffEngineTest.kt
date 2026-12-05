package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.delay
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
import org.junit.Before
import org.junit.Test

/**
 * Spec 025 §4/§9 (gap fix 2026-12-03, Gaps 1 + 2 + 17): the
 * hand-off's engine side — the service-worker drain (the Prepared
 * plumbed through the `EnqueueRequest` into the engine), the
 * session-cookie / page-header carry, and the listener's
 * Content-Disposition as the filename fallback. The SW tests run
 * against an unreachable URL on purpose: a drain that completes
 * there proves the bytes came from the worker's stream, never from
 * a plain-HTTP fetch of the URL.
 */
class SwHandoffEngineTest {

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
        withTimeout(timeoutMs) {
            while (true) {
                val row = kit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** A fake worker stream: deterministic bytes, or a dead stream. */
    private class FakeDrain(
        override val id: String,
        private val bytes: ByteArray,
        private val fail: Boolean = false,
    ) : SwPreparedDrain {
        var drainCalls = 0
        var closed = false
        override val expectedLength: Long get() = bytes.size.toLong()

        override fun drain(out: OutputStream, isCancelled: () -> Boolean, onProgress: (Int) -> Unit): Long {
            drainCalls++
            if (fail) throw IOException("worker stream gone")
            out.write(bytes)
            return bytes.size.toLong()
        }

        override fun close() {
            closed = true
        }
    }

    /** A probe that reports the real result, but with [fileName] forced — the CD-fallback leg. */
    private class RenamingProbe(private val fileName: String) : ProbeClient {
        private val real = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())

        override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult =
            real.probe(url, headers).copy(fileName = fileName)
    }

    @Test
    fun `sw drain completes from an unreachable url - no http fetch`() = runBlocking {
        val bytes = ByteArray(65_536) { (it % 251).toByte() }
        val drain = FakeDrain(id = "sw-1", bytes = bytes)
        // Port 1 listens to nothing — a plain-HTTP fetch of this URL
        // can never succeed. A COMPLETED row proves the drain served
        // the bytes.
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = "http://127.0.0.1:1/sw-file.bin",
                fileNameOverride = "sw-file.bin",
                swPrepared = drain,
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(com.dreamsofts.neodm.data.SourceType.SERVICE_WORKER, row.sourceType)
        assertEquals(bytes.size.toLong(), row.downloadedBytes)
        assertEquals(bytes.size.toLong(), row.totalBytes)
        assertNotNull(row.publishedUri)
        val published = java.io.File(java.net.URI(row.publishedUri))
        assertTrue("published file must exist", published.exists())
        assertEquals(bytes.size.toLong(), published.length())
        assertArrayEquals("published bytes must be the drain's bytes", bytes, published.readBytes())
        assertEquals("the drain runs exactly once", 1, drain.drainCalls)
        assertTrue("the drain is closed after the run", drain.closed)
    }

    @Test
    fun `sw drain failure falls back to plain http and completes`() = runBlocking {
        val drain = FakeDrain(id = "sw-2", bytes = ByteArray(1024), fail = true)
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = server.url("range-ok"),
                swPrepared = drain,
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("the dead drain is closed", drain.closed)
    }

    @Test
    fun `sw drain failure names SW_DRAIN_FAILED on the row while the http fallback runs`() = runBlocking {
        val drain = FakeDrain(id = "sw-3", bytes = ByteArray(1024), fail = true)
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = server.url("slow"),
                swPrepared = drain,
            ),
        )
        // The drain fails at once; the HTTP fallback is throttled
        // (256 KiB/s over 1 MiB), so the row carries the drain-failure
        // code for seconds — poll for it instead of asserting a
        // terminal row (a completed row clears errorReason at
        // publish, so the code is only visible during the fallback).
        var sawReason = false
        withTimeout(30_000) {
            while (true) {
                val row = kit.repository.get(id)
                if (row?.errorReason == "SW_DRAIN_FAILED") {
                    sawReason = true
                    break
                }
                if (row != null && row.status == DownloadStatus.COMPLETED) break
                delay(50)
            }
        }
        assertTrue("the failed drain must be named on the row during the fallback", sawReason)
        assertTrue("the dead drain is closed", drain.closed)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        assertEquals(server.expectedHash(1), row.actualHash)
        assertNull("a completed fallback clears the drain-failure code", row.errorReason)
    }

    @Test
    fun `session cookie is stored as an alias - never the value`() = runBlocking {
        val store = InMemoryCredentialStore()
        kit.close()
        kit = EngineTestKit(server, credentialStore = store)
        val cookie = "session=abc123; other=x".toCharArray()
        val request = EnqueueRequest(
            url = server.url("range-ok"),
            sessionCookie = cookie,
            additionalHeaders = mapOf(
                "X-Page-Header" to "page-value",
                // Credential-bearing page headers must be dropped,
                // never stored on the row.
                "Cookie" to "stolen=1",
                "Authorization" to "Basic xyz",
            ),
        )
        assertFalse("the request must never print the cookie", request.toString().contains("abc123"))
        val id = kit.engine.enqueue(request)
        // The engine moved the cookie into the store and wiped the
        // caller's array at enqueue.
        assertTrue("the caller's cookie array is wiped at enqueue", cookie.all { it == '\u0000' })
        val row = kit.repository.get(id)!!
        val cookieAlias = row.cookieRef
        assertNotNull("the row carries a cookie alias", cookieAlias)
        assertTrue("the alias names the browser-cookie store", cookieAlias!!.startsWith("browser-cookie-"))
        assertFalse("the alias is not the value", cookieAlias.contains("abc123"))
        assertArrayEquals(
            "the alias resolves to the session cookie",
            "session=abc123; other=x".toCharArray(),
            store.resolve(CredentialRef(cookieAlias)),
        )
        // The page header travels; the credential-bearing ones do not.
        assertTrue("the page header is stored", row.additionalHeadersJson?.contains("X-Page-Header") == true)
        assertTrue("the page header value is stored", row.additionalHeadersJson?.contains("page-value") == true)
        assertFalse("the cookie value is never in the headers JSON", row.additionalHeadersJson?.contains("abc123") == true)
        assertFalse("a page Cookie header is never stored", row.additionalHeadersJson?.contains("stolen") == true)
        assertFalse("a page Authorization header is never stored", row.additionalHeadersJson?.contains("xyz") == true)
        val headers = HeaderProfiles.headersFor(row, null, store)
        assertEquals("session=abc123; other=x", headers["Cookie"])
        assertEquals("page-value", headers["X-Page-Header"])
        assertFalse("no stolen cookie reaches the request", headers.values.any { it.contains("stolen") })
        assertFalse("no page auth reaches the request", headers.values.any { it.contains("Basic xyz") })
        // The alias path must not break the normal flow.
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(server.expectedHash(1), kit.repository.get(id)!!.actualHash)
    }

    @Test
    fun `content-disposition names the file when the probe found no name`() = runBlocking {
        kit.close()
        kit = EngineTestKit(server, probeClientOverride = RenamingProbe("download"))
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = server.url("range-ok"),
                contentDisposition = "attachment; filename=\"report.pdf\"",
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals("report.pdf", row.fileName)
        assertEquals(server.expectedHash(1), row.actualHash)
    }

    @Test
    fun `probe filename wins over content-disposition when derived`() = runBlocking {
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = server.url("range-ok"),
                contentDisposition = "attachment; filename=\"report.pdf\"",
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        // The probe followed the URL and derived "file.bin" — the
        // listener's pre-redirect header never beats it.
        assertEquals("file.bin", row.fileName)
        assertEquals(server.expectedHash(1), row.actualHash)
    }

    @Test
    fun `auto refresh of a worker-served url drains through the worker`() = runBlocking {
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the AUTO
        // refresh path — the probe 410s (LINK_EXPIRED) so the row
        // parks at REFRESHING_LINK; the refresher answers with a
        // fresh URL that listens to nothing (port 1) PLUS the
        // drain. A COMPLETED row with the drain's bytes proves the
        // resume drained the worker's stream — a plain-HTTP fetch
        // of the fresh URL can never succeed.
        val bytes = ByteArray(65_536) { (it % 251).toByte() }
        val drain = FakeDrain(id = "sw-refresh", bytes = bytes)
        val refreshKit = EngineTestKit(
            server,
            probeClientOverride = FakeProbeClient(
                ProbeResult(
                    finalUrl = "http://127.0.0.1:1/old.bin",
                    redirectTrail = emptyList(),
                    totalBytes = null,
                    rangeSupported = false,
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    fileName = "old.bin",
                    mimeType = "application/octet-stream",
                    isTrap = false,
                    failureReason = "LINK_EXPIRED",
                ),
            ),
            linkRefresher = LinkRefresher { download ->
                RefreshedLink(
                    url = "http://127.0.0.1:1/sw-refreshed.bin",
                    fileName = download.fileName,
                    totalBytes = null,
                    etag = null,
                    swPrepared = drain,
                )
            },
        )
        try {
            val id = refreshKit.engine.enqueue(
                EnqueueRequest(
                    url = "http://127.0.0.1:1/old.bin",
                    fileNameOverride = "old.bin",
                ),
            )
            withTimeout(60_000) {
                while (true) {
                    val row = refreshKit.repository.get(id)
                    if (row != null && row.status == DownloadStatus.COMPLETED) break
                    delay(50)
                }
            }
            val row = refreshKit.repository.get(id)!!
            assertEquals(DownloadStatus.COMPLETED, row.status)
            assertEquals(bytes.size.toLong(), row.downloadedBytes)
            assertEquals(bytes.size.toLong(), row.totalBytes)
            assertNotNull(row.publishedUri)
            val published = java.io.File(java.net.URI(row.publishedUri))
            assertTrue("published file must exist", published.exists())
            assertArrayEquals("published bytes must be the drain's bytes", bytes, published.readBytes())
            assertEquals("the drain runs exactly once", 1, drain.drainCalls)
            assertTrue("the drain is closed after the run", drain.closed)
        } finally {
            refreshKit.close()
        }
    }

    /**
     * CI-fix-38 (Fix 4, test 6c): the drain is a secondary no-split
     * candidate — runWorker takes a pending drain BEFORE the
     * probe/plan dispatch, so a drain download never splits. When
     * the drain FAILS, the HTTP fallback must go through the normal
     * probe/plan path and split: a failing drain on a splittable
     * 8 MiB file must complete with the drain taken exactly once
     * and the fallback fanned out over at least 2 segment ranges.
     */
    @Test
    fun `failed drain fallback on a splittable file splits into parallel segments`() = runBlocking {
        val big = FakeHarness(8L * 1024 * 1024)
        val bigKit = EngineTestKit(big)
        try {
            val drain = FakeDrain(id = "sw-split", bytes = ByteArray(1024), fail = true)
            val id = bigKit.engine.enqueue(
                EnqueueRequest(
                    url = big.url("range-ok"),
                    swPrepared = drain,
                ),
            )
            withTimeout(60_000) {
                while (true) {
                    val row = bigKit.repository.get(id)
                    if (row != null && row.status == DownloadStatus.COMPLETED) break
                    delay(50)
                }
            }
            assertEquals("the drain is taken exactly once", 1, drain.drainCalls)
            assertTrue("the dead drain is closed", drain.closed)
            val row = bigKit.repository.get(id)!!
            assertEquals(DownloadStatus.COMPLETED, row.status)
            assertEquals(big.expectedHash(1), row.actualHash)
            assertEquals(big.fileSize(), row.downloadedBytes)
            assertEquals("the fallback must plan RANGE", com.dreamsofts.neodm.data.TransferKind.RANGE, row.transferKind)
            assertTrue(
                "the fallback must plan at least 2 segments",
                bigKit.repository.getSegments(id).size >= 2,
            )
            val starts = big.log()
                .filter { it.path.endsWith("/range-ok/file.bin") }
                .mapNotNull { parseRangeStart(it.range) }
                .filterNot { it == 0L }
                .toSet()
            // The 1-byte probe (bytes=0-0) is filtered above; the
            // segment fan-out must request at least 2 distinct
            // non-zero starts.
            assertTrue("the fallback must fan out over ranges", starts.size >= 2)
        } finally {
            bigKit.close()
            big.close()
        }
    }

    /** "bytes=A-B" / "bytes=A-" -> A, else null. */
    private fun parseRangeStart(range: String?): Long? {
        if (range == null) return null
        val match = Regex("""bytes=(\d+)-""").find(range) ?: return null
        return match.groupValues[1].toLongOrNull()
    }
}
