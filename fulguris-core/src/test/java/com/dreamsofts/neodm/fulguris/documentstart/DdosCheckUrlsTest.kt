package com.dreamsofts.neodm.fulguris.documentstart

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the Cloudflare-challenge URL check (spec 025
 * Batch D, §3.1 — 1DM's `isDDOSCheckQueryParam`, best-effort):
 * challenge URLs bypass the AJAX allow check and are excluded
 * from media capture.
 */
class DdosCheckUrlsTest {

    @Test
    fun `challenge platform URLs are DDOS-check URLs`() {
        assertTrue(
            DdosCheckUrls.isDdosCheckQueryParam(
                "https://example.com/",
                "https://example.com/cdn-cgi/challenge-platform/h/g/abc123",
            ),
        )
    }

    @Test
    fun `challenge form URLs are DDOS-check URLs`() {
        assertTrue(
            DdosCheckUrls.isDdosCheckQueryParam(
                "https://example.com/",
                "https://example.com/cdn-cgi/l/chk_123?__cf_chl_tk=abc",
            ),
        )
    }

    @Test
    fun `challenge tokens and orchestrate scripts are DDOS-check URLs`() {
        assertTrue(
            DdosCheckUrls.isDdosCheckQueryParam(
                "https://example.com/",
                "https://example.com/page?__cf_chl_rt_tk=abc",
            ),
        )
        assertTrue(
            DdosCheckUrls.isDdosCheckQueryParam(
                "https://example.com/",
                "https://example.com/cdn-cgi/challenge-platform/scripts/orchestrate/jsch/v1",
            ),
        )
    }

    @Test
    fun `ordinary URLs are not DDOS-check URLs`() {
        assertFalse(DdosCheckUrls.isDdosCheckQueryParam("https://example.com/", "https://example.com/page"))
        assertFalse(DdosCheckUrls.isDdosCheckQueryParam("https://example.com/", "https://cdn.example.com/video.mp4"))
        assertFalse(DdosCheckUrls.isDdosCheckQueryParam("https://example.com/", "https://example.com/search?q=challenge"))
    }
}
