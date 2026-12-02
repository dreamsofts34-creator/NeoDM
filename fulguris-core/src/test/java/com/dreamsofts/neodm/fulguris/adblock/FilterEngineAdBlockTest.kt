package com.dreamsofts.neodm.fulguris.adblock

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the Batch C adapter (spec 025 Batch C, §7): the
 * real engine behind the [NetworkAdBlock] seam — the step 8 gate,
 * the step 12 decision, the step 13 skip, the step 15 cosmetics,
 * and the step 11 hint waiter.
 */
class FilterEngineAdBlockTest {

    private fun request(url: String): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): android.net.Uri = android.net.Uri.parse(url)
        override fun isForMainFrame(): Boolean = false
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private fun adapter(
        isBlockAdForPage: (String) -> Boolean = { true },
        decide: (
            String, WebResourceRequest, String, Boolean, Boolean, Boolean, ResourceTypeHint?,
        ) -> NetworkDecision = { _, _, _, _, _, _, _ ->
            NetworkDecision(blocked = false, response = null, rule = null)
        },
        skipTarget: (String, String, Boolean) -> String? = { _, _, _ -> null },
        cacheCosmetics: (String) -> Unit = {},
        hintWaiter: ResourceTypeHintWaiter = ResourceTypeHintWaiter({ 0 }) { null },
    ) = FilterEngineAdBlock(isBlockAdForPage, decide, skipTarget, cacheCosmetics, hintWaiter)

    @Test
    fun `ad-blocking off for the page never consults the engine`() {
        var consulted = false
        val adBlock = adapter(
            isBlockAdForPage = { false },
            decide = { _, _, _, _, _, _, _ ->
                consulted = true
                NetworkDecision(blocked = true, response = null, rule = "x")
            },
        )
        assertFalse(adBlock.isBlockAd("https://example.com/"))
        val decision = adBlock.getNetworkResponse(
            request("https://ads.example.com/x.js"), "https://example.com/",
            false, false, false, null,
        )
        assertFalse(decision.blocked)
        assertFalse(consulted)
    }

    @Test
    fun `the engine decision passes through untouched`() {
        val response = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        val adBlock = adapter(
            decide = { _, _, _, _, _, _, _ ->
                NetworkDecision(blocked = true, response = response, rule = "||ads.example.com^")
            },
        )
        val decision = adBlock.getNetworkResponse(
            request("https://ads.example.com/x.js"), "https://example.com/",
            false, false, false, ResourceTypeHint.SCRIPT,
        )
        assertTrue(decision.blocked)
        assertEquals(response, decision.response)
        assertEquals("||ads.example.com^", decision.rule)
    }

    @Test
    fun `the tab-id overload forwards the tab id`() {
        var seenTabId: String? = null
        val adBlock = adapter(
            decide = { tabId, _, _, _, _, _, _ ->
                seenTabId = tabId
                NetworkDecision(blocked = false, response = null, rule = null)
            },
        )
        adBlock.getNetworkResponse(
            "tab-42", request("https://example.com/"), "https://example.com/",
            true, false, false, null,
        )
        assertEquals("tab-42", seenTabId)
    }

    @Test
    fun `skip target and cosmetics delegate`() {
        var cached: String? = null
        val adBlock = adapter(
            skipTarget = { _, url, _ -> if (url.contains("tracker.example.com")) "https://example.com" else null },
            cacheCosmetics = { cached = it },
        )
        assertEquals(
            "https://example.com",
            adBlock.getUrlSkipTarget("tab-1", "https://tracker.example.com/out", false),
        )
        assertNull(adBlock.getUrlSkipTarget("tab-1", "https://example.com/", false))
        adBlock.cacheCosmeticFiltersInfo("https://example.com/")
        assertEquals("https://example.com/", cached)
    }

    @Test
    fun `hint waiter uses the engine hint when a generation exists`() {
        val waiter = ResourceTypeHintWaiter({ 3 }) { url ->
            if (url.endsWith(".js")) ResourceTypeHint.SCRIPT else null
        }
        val adBlock = adapter(hintWaiter = waiter)
        assertEquals(ResourceTypeHint.SCRIPT, adBlock.getResourceTypeHint("https://cdn.example.com/app.js"))
        assertEquals(ResourceTypeHint.IMAGE, adBlock.getResourceTypeHint("https://cdn.example.com/photo.png"))
    }

    @Test
    fun `hint waiter falls back to the extension hint before any compile`() {
        val waiter = ResourceTypeHintWaiter({ -1 }) { ResourceTypeHint.SCRIPT }
        val adBlock = adapter(hintWaiter = waiter)
        assertEquals(ResourceTypeHint.SCRIPT, adBlock.getResourceTypeHint("https://cdn.example.com/app.js"))
        assertEquals(ResourceTypeHint.IMAGE, adBlock.getResourceTypeHint("https://cdn.example.com/photo.png"))
    }

    @Test
    fun `block-page actions delegate to the wired lambdas`() {
        var allowedOnce: String? = null
        var whitelisted: String? = null
        val adBlock = FilterEngineAdBlock(
            isBlockAdForPage = { true },
            decide = { _, _, _, _, _, _, _ ->
                NetworkDecision(blocked = false, response = null, rule = null)
            },
            skipTarget = { _, _, _ -> null },
            cacheCosmetics = {},
            hintWaiter = ResourceTypeHintWaiter({ 0 }) { null },
            allowOnceAction = { allowedOnce = it },
            whitelistSiteAction = { whitelisted = it },
        )
        adBlock.allowOnce("https://ads.example.com/")
        assertEquals("https://ads.example.com/", allowedOnce)
        adBlock.whitelistSite("ads.example.com")
        assertEquals("ads.example.com", whitelisted)
    }

    @Test
    fun `block-page actions are no-ops when not wired`() {
        // The default lambdas are empty — a fake adapter (or a host
        // that never wired them) must not crash on a block-page tap.
        val adBlock = adapter()
        adBlock.allowOnce("https://ads.example.com/")
        adBlock.whitelistSite("ads.example.com")
    }
}
