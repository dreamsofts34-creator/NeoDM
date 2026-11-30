package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.downloads.ui.PerDownloadOptionsState
import com.dreamsofts.neodm.downloads.ui.PerDownloadProxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-download options tests (Phase 3.6, SC-3.6.3, T053).
 *
 * Plain-JVM tests over the add-time mapping: the effective-rate rule
 * (per-download cap under a global cap runs at the global cap), the
 * per-download proxy precedence, the checksum rule, and the request
 * mapping. Durability ("options persist after kill -9") is the Room
 * insert path — the row is written by `enqueue` and read back by
 * recovery (proven by the engine's enqueue + recovery suites); this
 * file proves the options reach the request intact.
 */
class PerDownloadOptionsTest {

    @Test
    fun `per-download cap under a global cap runs at the global cap`() {
        // 1 MiB/s per-download under a 500 KiB/s global cap: 500 KiB/s.
        assertEquals(512L * 1024, SettingsRates.effectiveRate(1024L * 1024, 512L * 1024))
        // And the reverse: a 500 KiB/s per-download cap under a 1 MiB/s
        // global cap runs at 500 KiB/s (the min binds either way).
        assertEquals(512L * 1024, SettingsRates.effectiveRate(512L * 1024, 1024L * 1024))
    }

    @Test
    fun `per-download proxy wins for that download`() {
        assertEquals(
            PerDownloadProxy.Proxy("10.0.0.5", 8080),
            PerDownloadProxy.effective("10.0.0.5", 8080, "proxy.example.com", 3128),
        )
        // Half-configured row proxy (host without port) falls back to global.
        assertEquals(
            PerDownloadProxy.Proxy("proxy.example.com", 3128),
            PerDownloadProxy.effective("10.0.0.5", null, "proxy.example.com", 3128),
        )
        // No row proxy: global.
        assertEquals(
            PerDownloadProxy.Proxy("proxy.example.com", 3128),
            PerDownloadProxy.effective(null, null, "proxy.example.com", 3128),
        )
    }

    @Test
    fun `options map onto the enqueue request intact`() {
        val state = PerDownloadOptionsState(
            fileName = "renamed.zip",
            folder = "Download/Video",
            expectedHash = "a".repeat(64),
            referrer = "https://example.com/",
            userAgent = "NeoDM/1.0",
            cookieAlias = "site-cookie",
        )
        assertNull(state.validationError())
        val request = state.toEnqueueRequest("https://example.com/file.zip")
        assertEquals("renamed.zip", request.fileNameOverride)
        assertEquals("a".repeat(64), request.expectedHash)
        assertEquals("https://example.com/", request.referrer)
        assertEquals("NeoDM/1.0", request.userAgent)
        assertEquals("site-cookie", request.cookieRef?.alias)
    }

    @Test
    fun `malformed checksum is rejected at add time`() {
        val tooShort = PerDownloadOptionsState(expectedHash = "abc123")
        assertTrue(tooShort.validationError() != null)
        val upper = PerDownloadOptionsState(expectedHash = "A".repeat(64))
        assertTrue(upper.validationError() != null)
        val wrongLength = PerDownloadOptionsState(expectedHash = "a".repeat(63))
        assertTrue(wrongLength.validationError() != null)
        // 32 (MD5), 40 (SHA-1), 64 (SHA-256) lowercase hex all pass.
        for (length in listOf(32, 40, 64)) {
            assertNull(
                PerDownloadOptionsState(expectedHash = "b".repeat(length)).validationError(),
            )
        }
        assertNull(PerDownloadOptionsState(expectedHash = null).validationError())
        assertNull(PerDownloadOptionsState(expectedHash = "").validationError())
    }
}
