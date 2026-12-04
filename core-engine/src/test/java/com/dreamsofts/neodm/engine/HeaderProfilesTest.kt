package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SiteRuleEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CI-fix-30 (F09): the User-Agent guarantee — a probe or transfer
 * request must never go out with no User-Agent, because hosts like
 * thinkbroadband 403 UA-less clients (curl-verified 2026-12-03).
 * Precedence: the row's UA, then the site rule's, then the page's
 * stored headers, then the browser (WebView) UA fallback.
 */
class HeaderProfilesTest {

    private val browserUa = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"

    private fun entity(
        userAgent: String? = null,
        additionalHeadersJson: String? = null,
    ) = DownloadEntity(
        id = 7,
        url = "https://cdn.example.com/file.zip",
        fileName = "file.zip",
        referrer = "https://example.com/page",
        userAgent = userAgent,
        totalBytes = 4096,
        destination = "Download",
        partPath = "/tmp/file.zip.part",
        createdAt = 1000,
        updatedAt = 1000,
        status = DownloadStatus.QUEUED,
        additionalHeadersJson = additionalHeadersJson,
    )

    @Test
    fun `null row UA falls back to the browser UA`() = runTest {
        val headers = HeaderProfiles.headersFor(entity(userAgent = null), null, null, browserUa)
        assertEquals(browserUa, headers["User-Agent"])
    }

    @Test
    fun `null row UA and no fallback sends no User-Agent`() = runTest {
        val headers = HeaderProfiles.headersFor(entity(userAgent = null), null, null, null)
        assertFalse(headers.keys.any { it.equals("User-Agent", ignoreCase = true) })
    }

    @Test
    fun `row UA wins over the browser fallback`() = runTest {
        val headers = HeaderProfiles.headersFor(entity(userAgent = "RowUA/1.0"), null, null, browserUa)
        assertEquals("RowUA/1.0", headers["User-Agent"])
    }

    @Test
    fun `site rule UA wins over the browser fallback`() = runTest {
        val rule = SiteRuleEntity(host = "cdn.example.com", uaProfile = "RuleUA/2.0")
        val headers = HeaderProfiles.headersFor(entity(userAgent = null), rule, null, browserUa)
        assertEquals("RuleUA/2.0", headers["User-Agent"])
    }

    @Test
    fun `stored page UA is kept over the browser fallback`() = runTest {
        val stored = HeaderProfiles.encodeAdditionalHeaders(mapOf("User-Agent" to "PageUA/3.0"))
        val headers = HeaderProfiles.headersFor(entity(userAgent = null, additionalHeadersJson = stored), null, null, browserUa)
        assertEquals("PageUA/3.0", headers["User-Agent"])
        assertTrue(headers.keys.count { it.equals("User-Agent", ignoreCase = true) } == 1)
    }

    // CI-fix-32 (F09): the Accept default — OkHttp sends no Accept, and
    // a host that 403s bare requests may also key on it (the WebView's
    // own request, with a full browser header set, succeeds where the
    // engine's bare request 403s). The default is "*/*"; an explicit
    // stored Accept is never overwritten.

    @Test
    fun `Accept defaults to star-slash-star when absent`() = runTest {
        val headers = HeaderProfiles.headersFor(entity(userAgent = null), null, null, browserUa)
        assertEquals("*/*", headers["Accept"])
    }

    @Test
    fun `stored page Accept is kept over the default`() = runTest {
        val stored = HeaderProfiles.encodeAdditionalHeaders(mapOf("Accept" to "text/html"))
        val headers = HeaderProfiles.headersFor(entity(userAgent = null, additionalHeadersJson = stored), null, null, browserUa)
        assertEquals("text/html", headers["Accept"])
        assertTrue(headers.keys.count { it.equals("Accept", ignoreCase = true) } == 1)
    }
}
