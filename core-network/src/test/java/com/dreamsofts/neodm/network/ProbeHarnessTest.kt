package com.dreamsofts.neodm.network

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Harness-backed probe tests (T025, quickstart V1 / SC-005).
 * Against the embedded fake harness by default; against the real harness
 * when `NEODM_HARNESS_BASE_URL` is set (same assertions, real server —
 * except `redirect-chain`, whose second hop is TLS with the harness's
 * self-signed cert: the probe correctly refuses it with `TLS_ERROR`
 * per FR-010, so the real-mode assertion is trail + TLS refusal).
 */
class ProbeHarnessTest {

    private lateinit var server: ScenarioServer
    private lateinit var probe: ProbeClient

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        probe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun isRealHarness(): Boolean = server is RealHarness

    @Test
    fun `range-ok probe proves range support with size and strong ETag`() = runBlocking {
        val result = probe.probe(server.url("range-ok"))
        assertNull(result.failureReason)
        assertEquals(server.fileSize(), result.totalBytes)
        assertTrue(result.rangeSupported)
        assertEquals("\"${server.fileSize()}-1\"", result.etag)
        assertNull(result.etagWeak)
        assertTrue(result.lastModified != null)
        assertEquals("file.bin", result.fileName)
        assertFalse(result.isTrap)
    }

    @Test
    fun `no-range probe reports stream mode with size`() = runBlocking {
        val result = probe.probe(server.url("no-range"))
        assertNull(result.failureReason)
        assertFalse(result.rangeSupported)
        assertEquals(server.fileSize(), result.totalBytes)
    }

    @Test
    fun `head-405 probe succeeds via the GET path`() = runBlocking {
        val result = probe.probe(server.url("head-405"))
        assertNull(result.failureReason)
        assertTrue(result.rangeSupported)
        assertEquals(server.fileSize(), result.totalBytes)
    }

    @Test
    fun `weak-etag probe records no strong validator`() = runBlocking {
        val result = probe.probe(server.url("weak-etag"))
        assertNull(result.failureReason)
        assertNull(result.etag)
        assertEquals("W/\"${server.fileSize()}-1\"", result.etagWeak)
        assertTrue(result.rangeSupported)
    }

    @Test
    fun `chunked probe reports unknown size and stream mode`() = runBlocking {
        val result = probe.probe(server.url("chunked"))
        assertNull(result.failureReason)
        assertNull(result.totalBytes)
        assertFalse(result.rangeSupported)
    }

    @Test
    fun `range-200 probe treats 200 as stream mode not an error`() = runBlocking {
        val result = probe.probe(server.url("range-200"))
        assertNull(result.failureReason)
        assertFalse(result.rangeSupported)
        assertEquals(server.fileSize(), result.totalBytes)
    }

    @Test
    fun `range-ignored probe captures the whole-file hash as its only validator`() = runBlocking {
        // Engine-power (2026-12-05): the Google Drive video-download
        // host sends no ETag, no Last-Modified, no Accept-Ranges —
        // only `X-Goog-Hash`. The probe must capture it, or the
        // resume has no identity to compare and restarts from zero.
        if (isRealHarness()) {
            // The real harness does not implement this scenario.
            return@runBlocking
        }
        val result = probe.probe(server.url("range-ignored"))
        assertNull(result.failureReason)
        assertFalse(result.rangeSupported)
        assertEquals(server.fileSize(), result.totalBytes)
        assertNull(result.etag)
        assertNull(result.etagWeak)
        assertNull(result.lastModified)
        assertEquals(FakeHarness.RANGE_IGNORED_CONTENT_HASH, result.contentHash)
    }

    @Test
    fun `a 206 never captures a content hash`() = runBlocking {
        // Engine-power (2026-12-05): the 206 carries an `X-Goog-Hash`
        // for the RANGE it serves (see FakeHarness.RANGE_CONTENT_HASH).
        // A range hash is not a file hash — capturing it would
        // false-mismatch every resume against the stored whole-file
        // hash. Fails pre-fix (the guard is the `status == 200`
        // condition in buildResult), passes post-fix.
        val result = probe.probe(server.url("range-ok"))
        assertNull(result.failureReason)
        assertTrue(result.rangeSupported)
        assertNull(result.contentHash)
    }

    @Test
    fun `redirect-chain is followed with a recorded trail`() = runBlocking {
        val result = probe.probe(server.url("redirect-chain"))
        if (isRealHarness()) {
            // Hop 2 is cross-origin to the TLS listener with the harness's
            // self-signed cert: the probe must refuse it (FR-010).
            assertEquals("TLS_ERROR", result.failureReason)
            assertTrue(result.redirectTrail.size >= 1)
            assertTrue(result.redirectTrail[0].url.endsWith("/redirect-chain/file.bin"))
            assertEquals(302, result.redirectTrail[0].status)
            return@runBlocking
        }
        assertNull(result.failureReason)
        assertEquals(2, result.redirectTrail.size)
        assertTrue(result.finalUrl.endsWith("/range-ok/file.bin"))
        assertEquals(server.fileSize(), result.totalBytes)
        assertTrue(result.rangeSupported)
    }

    @Test
    fun `redirect-loop fails TOO_MANY_REDIRECTS after 20 hops`() = runBlocking {
        val result = probe.probe(server.url("redirect-loop"))
        assertEquals("TOO_MANY_REDIRECTS", result.failureReason)
        assertEquals(20, result.redirectTrail.size)
    }
}
