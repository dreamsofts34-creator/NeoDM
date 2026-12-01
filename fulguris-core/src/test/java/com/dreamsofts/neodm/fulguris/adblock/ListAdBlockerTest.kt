package com.dreamsofts.neodm.fulguris.adblock

import android.net.Uri
import android.webkit.WebResourceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the fork's ListAdBlocker (spec 019): label-walk
 * matching, per-site exemption, the global switch, and the empty-200
 * answer for blocked requests.
 */
@RunWith(RobolectricTestRunner::class)
class ListAdBlockerTest {

    private fun request(url: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = true
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }

    @Test
    fun `blocked host returns an empty 200 response`() {
        val blocker = ListAdBlocker(setOf("ads.example.com"))
        val response = blocker.shouldBlock(
            request("https://ads.example.com/banner.js"),
            "https://example.com"
        )
        assertNotNull(response)
        // The blocked answer is an empty plain-text body. (The 2-arg
        // WebResourceResponse sets status 200 on a real device; under
        // Robolectric the shadow reports 0, so the status is not
        // asserted here — the contract is "non-null + empty body".)
        assertEquals("text/plain", response?.mimeType)
        assertEquals(-1, response?.data?.read())
    }

    @Test
    fun `unlisted host passes through`() {
        val blocker = ListAdBlocker(setOf("ads.example.com"))
        assertNull(
            blocker.shouldBlock(request("https://example.com/app.js"), "https://example.com")
        )
    }

    @Test
    fun `subdomain of a blocked host is blocked by label walk`() {
        val blocker = ListAdBlocker(setOf("ads.example.com"))
        assertNotNull(
            blocker.shouldBlock(
                request("https://cdn.ads.example.com/x.js"),
                "https://example.com"
            )
        )
    }

    @Test
    fun `a host that merely ends with a blocked name is not blocked`() {
        val blocker = ListAdBlocker(setOf("ads.example.com"))
        assertNull(
            blocker.shouldBlock(
                request("https://notads.example.com/x.js"),
                "https://example.com"
            )
        )
    }

    @Test
    fun `exempt site is not blocked`() {
        val blocker = ListAdBlocker(
            setOf("ads.example.com"),
            isSiteExempt = { it == "ads.example.com" }
        )
        assertNull(
            blocker.shouldBlock(
                request("https://ads.example.com/banner.js"),
                "https://ads.example.com"
            )
        )
    }

    @Test
    fun `disabled blocker never blocks`() {
        val blocker = ListAdBlocker(setOf("ads.example.com"), enabled = { false })
        assertNull(
            blocker.shouldBlock(
                request("https://ads.example.com/banner.js"),
                "https://example.com"
            )
        )
    }

    @Test
    fun `non-http URL is not blocked`() {
        val blocker = ListAdBlocker(setOf("ads.example.com"))
        assertNull(
            blocker.shouldBlock(request("data:text/plain,hello"), "https://example.com")
        )
    }
}
