package com.dreamsofts.neodm.fulguris.sw

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import com.dreamsofts.neodm.fulguris.pipeline.InMemoryRequestContextStore
import com.dreamsofts.neodm.fulguris.pipeline.RequestPipeline
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.pipeline.TabResourceList
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta test for the pipeline wiring (spec 025 Batch E, §4 — step 1):
 * the SW probe is consulted FIRST in `RequestPipeline.intercept` and
 * its answer wins over the ad-block engine; when the probe passes
 * (null), the pipeline proceeds to the engine. The bridge itself is
 * the probe in production (`WebPageClient` passes
 * `tab.serviceWorkerBridge?.interceptProbe`); here a fake probe
 * stands in for it, so this test proves the seam, not the bridge.
 *
 * Lives in the `sw` package (not in Batch B's `RequestPipelineTest` —
 * that file is Batch B's, untouched).
 */
@RunWith(RobolectricTestRunner::class)
class ServiceWorkerPipelineStepTest {

    /** An engine that blocks everything (and records every call). */
    private class BlockingEngine : NetworkAdBlock {
        val calls = mutableListOf<String>()
        override fun isBlockAd(pageUrl: String): Boolean = true
        override fun getResourceTypeHint(url: String): ResourceTypeHint =
            ResourceTypeHint.fromUrl(url)

        override fun getNetworkResponse(
            request: WebResourceRequest,
            pageUrl: String,
            isMainFrame: Boolean,
            isSubdocument: Boolean,
            xhrConsumed: Boolean,
            resourceTypeHint: ResourceTypeHint?,
        ): NetworkDecision {
            calls.add(request.url.toString())
            return NetworkDecision(
                blocked = true,
                response = WebResourceResponse(
                    "text/html", "utf-8", 200, "OK", emptyMap(),
                    ByteArrayInputStream("<html>blocked</html>".toByteArray()),
                ),
                rule = "test-rule",
            )
        }

        override fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? = null
        override fun cacheCosmeticFiltersInfo(pageUrl: String) = Unit
    }

    private fun pipeline(
        engine: BlockingEngine = BlockingEngine(),
        swProbe: (WebResourceRequest) -> WebResourceResponse? = { null },
    ): RequestPipeline = RequestPipeline(
        tabId = "tab-1",
        resourceList = TabResourceList(),
        requestContext = InMemoryRequestContextStore(),
        networkAdBlock = engine,
        blockWebsiteForPage = { false },
        swProbe = swProbe,
    )

    @Test
    fun `the probe answer wins over the ad-block engine`() {
        val engine = BlockingEngine()
        var probeCalls = 0
        val probe: (WebResourceRequest) -> WebResourceResponse? = { request ->
            probeCalls++
            // The probe 418s the request (the worker cannot serve it).
            if ("X-NDM-SW-test" in request.requestHeaders) {
                WebResourceResponse(
                    "text/plain", "utf-8", 418, "Browser download probe",
                    mapOf("Cache-Control" to "no-store"),
                    ByteArrayInputStream(ByteArray(0)),
                )
            } else {
                null
            }
        }
        val p = pipeline(engine, probe)
        val response = p.intercept(
            fakeRequest("https://example.com/file.zip", mapOf("X-NDM-SW-test" to "abc")),
            "https://example.com/",
        )
        assertEquals(418, response?.statusCode)
        assertEquals("Browser download probe", response?.reasonPhrase)
        assertEquals(1, probeCalls)
        // The engine was never consulted — step 1 short-circuits the pipeline.
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun `a null probe lets the pipeline reach the engine`() {
        val engine = BlockingEngine()
        var probeCalls = 0
        val p = pipeline(engine) { request ->
            probeCalls++
            null
        }
        val response = p.intercept(
            fakeRequest("https://example.com/file.zip"),
            "https://example.com/",
        )
        assertEquals(200, response?.statusCode)
        assertEquals(1, probeCalls)
        assertEquals(listOf("https://example.com/file.zip"), engine.calls)
    }

    @Test
    fun `the real bridge as the probe answers its own context page first`() {
        val platform = TestPlatform()
        val bridge = installedBridge(platform, platform.deps())
        try {
            val engine = BlockingEngine()
            val p = pipeline(engine) { request -> bridge.interceptProbe(request) }
            bridge.putContextPage("boot-1", "<html>bootstrap</html>")
            val response = p.intercept(
                fakeRequest("https://example.com${bridge.contextPath}boot-1"),
                "https://example.com/",
            )
            assertEquals(200, response?.statusCode)
            assertEquals("<html>bootstrap</html>", response?.data?.readBytes()?.toString(Charsets.UTF_8))
            assertTrue(engine.calls.isEmpty())
        } finally {
            bridge.destroy()
            SwProbeRouter.clear()
        }
    }

    @Test
    fun `a null bridge means no probe (the tab has no bridge installed)`() {
        // `WebPageClient` passes `tab.serviceWorkerBridge?.interceptProbe`
        // — a null bridge is a null probe, and the pipeline proceeds.
        val engine = BlockingEngine()
        val bridge: ServiceWorkerDownloadBridge? = null
        val p = pipeline(engine) { request -> bridge?.interceptProbe(request) }
        val response = p.intercept(
            fakeRequest("https://example.com/file.zip"),
            "https://example.com/",
        )
        assertEquals(200, response?.statusCode)
        assertEquals(listOf("https://example.com/file.zip"), engine.calls)
    }
}
