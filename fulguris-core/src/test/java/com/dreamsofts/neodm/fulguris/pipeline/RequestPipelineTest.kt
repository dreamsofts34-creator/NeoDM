package com.dreamsofts.neodm.fulguris.pipeline

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 Batch B (§2): the 18-step request pipeline — one test
 * per step plus the full-pipeline order tests. The engine is a fake
 * (the real engine is Batch C); the SW probe, static check,
 * localhost processor, user-script generation and relay are
 * injectable hooks, so every step is exercised in isolation.
 *
 * Runs under Robolectric: the fake requests need `android.net.Uri`,
 * and the response assertions read the shadowed
 * [WebResourceResponse] fields.
 */
@RunWith(RobolectricTestRunner::class)
class RequestPipelineTest {

    /**
     * A fake request. `WebResourceRequest` is an interface in the
     * API 36 stub jar (no constructor to subclass), so the fake is
     * an anonymous implementation.
     */
    private fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        mainFrame: Boolean = false,
        redirect: Boolean = false,
    ) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun getMethod(): String = method
        override fun getRequestHeaders(): Map<String, String> = headers
        override fun isForMainFrame(): Boolean = mainFrame
        override fun isRedirect(): Boolean = redirect
        override fun hasGesture(): Boolean = false
    }

    private data class NetworkCall(
        val url: String,
        val pageUrl: String,
        val isMainFrame: Boolean,
        val isSubdocument: Boolean,
        val xhrConsumed: Boolean,
        val hint: ResourceTypeHint?,
    )

    private class FakeEngine(
        var blockUrls: Set<String> = emptySet(),
        /** Blocked, but with no own response (the pipeline must answer). */
        var blockWithoutResponse: Boolean = false,
        var skipTargets: Map<String, String> = emptyMap(),
        var isBlockAdValue: Boolean = true,
    ) : NetworkAdBlock {
        val networkCalls = mutableListOf<NetworkCall>()
        val cosmeticCalls = mutableListOf<String>()

        override fun isBlockAd(pageUrl: String): Boolean = isBlockAdValue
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
            networkCalls.add(
                NetworkCall(
                    request.url.toString(),
                    pageUrl,
                    isMainFrame,
                    isSubdocument,
                    xhrConsumed,
                    resourceTypeHint,
                )
            )
            return if (request.url.toString() in blockUrls) {
                NetworkDecision(
                    blocked = true,
                    response = if (blockWithoutResponse) null else emptyResponse(),
                    rule = "test-rule",
                )
            } else {
                NetworkDecision(blocked = false, response = null, rule = null)
            }
        }

        override fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? =
            skipTargets[url]

        override fun cacheCosmeticFiltersInfo(pageUrl: String) {
            cosmeticCalls.add(pageUrl)
        }
    }

    private fun pipeline(
        engine: FakeEngine = FakeEngine(),
        resourceList: TabResourceList = TabResourceList(),
        requestContext: RequestContextStore = InMemoryRequestContextStore(),
        blockWebsiteForPage: (String) -> Boolean = { false },
        swProbe: (WebResourceRequest) -> WebResourceResponse? = { null },
        staticUrlResponse: (String) -> WebResourceResponse? = { null },
        localhostProcessor: LocalhostProcessor = NoOpLocalhostProcessor,
        userScriptDocumentGeneration: () -> Int = { -1 },
        relay: (WebResourceRequest) -> WebResourceResponse? = { null },
        onMainFrameNavigation: (String) -> Unit = {},
        onBlocked: (String, String, Boolean) -> Unit = { _, _, _ -> },
    ): RequestPipeline = RequestPipeline(
        tabId = "tab-1",
        resourceList = resourceList,
        requestContext = requestContext,
        networkAdBlock = engine,
        blockWebsiteForPage = blockWebsiteForPage,
        swProbe = swProbe,
        staticUrlResponse = staticUrlResponse,
        localhostProcessor = localhostProcessor,
        userScriptDocumentGeneration = userScriptDocumentGeneration,
        relay = relay,
        onMainFrameNavigation = onMainFrameNavigation,
        onBlocked = onBlocked,
    )

    private fun body(response: WebResourceResponse): String =
        response.data.readBytes().toString(Charsets.UTF_8)

    // -- Step 1 ------------------------------------------------------------

    @Test
    fun `step 1 sw probe response wins over everything`() {
        val engine = FakeEngine(blockUrls = setOf("https://example.com/"))
        val probe = emptyResponse()
        val list = TabResourceList()
        val p = RequestPipeline(
            tabId = "tab-1",
            resourceList = list,
            requestContext = InMemoryRequestContextStore(),
            networkAdBlock = engine,
            blockWebsiteForPage = { false },
            swProbe = { probe },
        )
        val result = p.intercept(
            request("https://example.com/", mainFrame = true),
            "https://example.com/",
        )
        assertTrue(result === probe)
        assertTrue(engine.networkCalls.isEmpty())
        assertTrue(list.resources.isEmpty())
    }

    // -- Step 2 ------------------------------------------------------------

    @Test
    fun `step 2 page-start callback runs once then clears`() {
        val p = pipeline()
        var runs = 0
        p.setOnPageStartCallback { runs++ }
        p.intercept(request("https://example.com/a.js"), "https://example.com/")
        p.intercept(request("https://example.com/b.js"), "https://example.com/")
        assertEquals(1, runs)
    }

    @Test
    fun `step 2 a throwing page-start callback never breaks the request`() {
        val p = pipeline()
        p.setOnPageStartCallback { throw RuntimeException("boom") }
        assertNull(p.intercept(request("https://example.com/a.js"), "https://example.com/"))
    }

    // -- Step 3 ------------------------------------------------------------

    @Test
    fun `step 3 static url response is returned`() {
        val static = emptyResponse()
        val p = pipeline(staticUrlResponse = { url ->
            if (url == "neodm://internal") static else null
        })
        val result = p.intercept(request("neodm://internal"), "https://example.com/")
        assertTrue(result === static)
    }

    // -- Step 4 ------------------------------------------------------------

    @Test
    fun `step 4 blank page url returns null without processing`() {
        val engine = FakeEngine()
        val list = TabResourceList()
        val p = pipeline(engine, resourceList = list)
        assertNull(p.intercept(request("https://example.com/a.js"), ""))
        assertTrue(engine.networkCalls.isEmpty())
        assertTrue(list.resources.isEmpty())
    }

    // -- Step 5 ------------------------------------------------------------

    @Test
    fun `step 5 localhost remap runs the static check again and skips recording`() {
        val static = emptyResponse()
        val localhost = object : LocalhostProcessor {
            override fun process(url: String): LocalhostResult =
                if (url == "http://localhost/start") {
                    LocalhostResult("http://127.0.0.1/start", true)
                } else {
                    LocalhostResult(url, false)
                }
        }
        val list = TabResourceList()
        val p = pipeline(
            resourceList = list,
            localhostProcessor = localhost,
            staticUrlResponse = { url -> if (url == "http://127.0.0.1/start") static else null },
        )
        val result = p.intercept(request("http://localhost/start"), "https://example.com/")
        assertTrue(result === static)
        assertTrue(list.resources.isEmpty())
    }

    @Test
    fun `step 5 localhost-processed request is not recorded but still reaches the engine`() {
        val engine = FakeEngine()
        val list = TabResourceList()
        val localhost = object : LocalhostProcessor {
            override fun process(url: String): LocalhostResult = LocalhostResult(url, true)
        }
        val p = pipeline(engine, resourceList = list, localhostProcessor = localhost)
        assertNull(
            p.intercept(request("https://example.com/a.js"), "https://example.com/")
        )
        assertEquals(1, engine.networkCalls.size)
        assertTrue(list.resources.isEmpty())
        assertTrue(engine.networkCalls.single().xhrConsumed)
    }

    // -- Step 6 ------------------------------------------------------------

    @Test
    fun `step 6 new main-frame navigation clears the list with a snapshot`() {
        val list = TabResourceList()
        val navigations = mutableListOf<String>()
        val p = pipeline(resourceList = list, onMainFrameNavigation = { navigations.add(it) })
        p.intercept(request("https://example.com/a.js"), "https://example.com/")
        assertEquals(1, list.resources.size)
        p.intercept(
            request("https://other.com/", mainFrame = true),
            "https://example.com/",
        )
        assertEquals(listOf("https://other.com/"), list.resources.map { it.url })
        assertEquals(listOf("https://example.com/a.js"), list.lastResources.map { it.url })
        assertEquals(listOf("https://other.com/"), navigations)
    }

    @Test
    fun `step 6 blockWebsite answers the block page`() {
        val list = TabResourceList()
        val p = pipeline(
            resourceList = list,
            blockWebsiteForPage = { pageUrl -> pageUrl.contains("blocked.example.com") },
        )
        val result = p.intercept(
            request("https://blocked.example.com/", mainFrame = true),
            "https://example.com/",
        )
        assertNotNull(result)
        val text = body(result!!)
        assertTrue(text.contains("block-website"))
        assertTrue(text.contains("https://blocked.example.com/"))
        assertTrue(list.resources.isEmpty())
    }

    @Test
    fun `step 6 fragment-only navigation does not clear the list`() {
        val list = TabResourceList()
        val p = pipeline(resourceList = list)
        p.intercept(request("https://example.com/page#a", mainFrame = true), "https://example.com/")
        p.intercept(
            request("https://example.com/page#b", mainFrame = true),
            "https://example.com/page#a",
        )
        assertEquals(2, list.resources.size)
        assertTrue(list.lastResources.isEmpty())
    }

    @Test
    fun `step 6 reload clears the list`() {
        val list = TabResourceList()
        val p = pipeline(resourceList = list)
        p.intercept(request("https://example.com/", mainFrame = true), "https://example.com/")
        p.intercept(request("https://example.com/a.js"), "https://example.com/")
        assertEquals(2, list.resources.size)
        p.intercept(request("https://example.com/", mainFrame = true), "https://example.com/")
        assertEquals(listOf("https://example.com/"), list.resources.map { it.url })
        assertEquals(2, list.lastResources.size)
    }

    @Test
    fun `step 6 redirect leg does not clear the list`() {
        val list = TabResourceList()
        val p = pipeline(resourceList = list)
        p.intercept(request("https://example.com/a.js"), "https://example.com/")
        p.intercept(
            request("https://example.com/", mainFrame = true, redirect = true),
            "https://example.com/",
        )
        assertEquals(2, list.resources.size)
        assertTrue(list.lastResources.isEmpty())
    }

    // -- Step 7 ------------------------------------------------------------

    @Test
    fun `step 7 xhr marker is consumed exactly once`() {
        val engine = FakeEngine()
        val p = pipeline(engine)
        p.xhrConsumed.markConsumed("https://example.com/api", "GET")
        p.intercept(request("https://example.com/api"), "https://example.com/")
        p.intercept(request("https://example.com/api"), "https://example.com/")
        assertEquals(listOf(true, false), engine.networkCalls.map { it.xhrConsumed })
    }

    // -- Step 8 / 11 / 12 --------------------------------------------------

    @Test
    fun `step 8 engine receives the page url and flags`() {
        val engine = FakeEngine()
        val p = pipeline(engine)
        p.intercept(
            request("https://cdn.example.com/app.js"),
            "https://example.com/",
        )
        val call = engine.networkCalls.single()
        assertEquals("https://cdn.example.com/app.js", call.url)
        assertEquals("https://example.com/", call.pageUrl)
        assertFalse(call.isMainFrame)
        assertEquals(ResourceTypeHint.SCRIPT, call.hint)
    }

    @Test
    fun `step 11 hint is null when ad-block is off`() {
        val engine = FakeEngine(isBlockAdValue = false)
        val p = pipeline(engine)
        p.intercept(request("https://example.com/app.js"), "https://example.com/")
        assertNull(engine.networkCalls.single().hint)
    }

    // -- Step 9 ------------------------------------------------------------

    @Test
    fun `step 9 subdocument detected by accept header`() {
        val engine = FakeEngine()
        val p = pipeline(engine)
        p.intercept(
            request(
                "https://example.com/frame",
                headers = mapOf("Accept" to "text/html,application/xhtml+xml"),
            ),
            "https://example.com/",
        )
        assertTrue(engine.networkCalls.single().isSubdocument)
    }

    @Test
    fun `step 9 subdocument detected by html extension`() {
        val engine = FakeEngine()
        val p = pipeline(engine)
        p.intercept(request("https://example.com/frame.html"), "https://example.com/")
        assertTrue(engine.networkCalls.single().isSubdocument)
    }

    @Test
    fun `step 9 image and xhr-consumed requests are not subdocuments`() {
        val engine = FakeEngine()
        val p = pipeline(engine)
        p.intercept(request("https://example.com/a.png"), "https://example.com/")
        p.xhrConsumed.markConsumed("https://example.com/frame.html", "GET")
        p.intercept(request("https://example.com/frame.html"), "https://example.com/")
        assertEquals(listOf(false, false), engine.networkCalls.map { it.isSubdocument })
    }

    // -- Step 13 -----------------------------------------------------------

    @Test
    fun `step 13 loadurl skip answers a main-frame navigation with a redirect`() {
        val engine = FakeEngine(
            skipTargets = mapOf("https://movies4u.example/click" to "https://example.com/movie"),
        )
        val p = pipeline(engine)
        val result = p.intercept(
            request("https://movies4u.example/click", mainFrame = true),
            "https://example.com/",
        )
        assertNotNull(result)
        assertEquals("text/html", result?.mimeType)
        // The skip answer is a self-redirecting page (200), NOT a
        // 302: WebResourceResponse forbids 3xx status codes, and 1DM
        // answers with getUrlSkipResponse — meta refresh + location.replace.
        val page = body(result!!)
        assertTrue(page.contains("http-equiv=\"refresh\""))
        assertTrue(page.contains("location.replace"))
        // The target is encoded, never raw, in both contexts.
        assertTrue(page.contains("https&#58;&#47;&#47;example&#46;com&#47;movie"))
        assertTrue(page.contains("https\\u003a\\u002f\\u002fexample\\u002ecom\\u002fmovie"))
        assertEquals("https://movies4u.example/click", p.urlSkipPage)
    }

    @Test
    fun `step 13 skip is not consulted for subresources`() {
        val engine = FakeEngine(
            skipTargets = mapOf("https://example.com/a.js" to "https://example.com/b.js"),
        )
        val p = pipeline(engine)
        assertNull(p.intercept(request("https://example.com/a.js"), "https://example.com/"))
        assertNull(p.urlSkipPage)
    }

    // -- Step 14 -----------------------------------------------------------

    @Test
    fun `step 14 allowed request is recorded`() {
        val list = TabResourceList()
        val p = pipeline(resourceList = list)
        assertNull(p.intercept(request("https://example.com/app.js"), "https://example.com/"))
        val record = list.resources.single()
        assertEquals("https://example.com/app.js", record.url)
        assertEquals("GET", record.method)
        assertEquals("https://example.com/", record.pageUrl)
        assertEquals(ResourceTypeHint.SCRIPT, record.typeHint)
        assertFalse(record.blocked)
        assertNull(record.rule)
    }

    @Test
    fun `step 14 blocked subresource with own response is returned as-is`() {
        val engine = FakeEngine(blockUrls = setOf("https://ads.example.com/x.js"))
        val own = emptyResponse()
        val blockingEngine = object : NetworkAdBlock by engine {
            // Both overloads: the pipeline calls the tab-id one
            // (Batch C); the default tab-id implementation would
            // delegate to the FAKE's tab-less overload (Kotlin
            // `by` delegation binds `this` to the delegate), not to
            // this override — so the tab-id overload is overridden
            // explicitly too.
            override fun getNetworkResponse(
                tabId: String,
                request: WebResourceRequest,
                pageUrl: String,
                isMainFrame: Boolean,
                isSubdocument: Boolean,
                xhrConsumed: Boolean,
                resourceTypeHint: ResourceTypeHint?,
            ): NetworkDecision = getNetworkResponse(
                request, pageUrl, isMainFrame, isSubdocument, xhrConsumed, resourceTypeHint,
            )

            override fun getNetworkResponse(
                request: WebResourceRequest,
                pageUrl: String,
                isMainFrame: Boolean,
                isSubdocument: Boolean,
                xhrConsumed: Boolean,
                resourceTypeHint: ResourceTypeHint?,
            ): NetworkDecision {
                engine.networkCalls.add(
                    NetworkCall(
                        request.url.toString(), pageUrl, isMainFrame,
                        isSubdocument, xhrConsumed, resourceTypeHint,
                    )
                )
                return NetworkDecision(blocked = true, response = own, rule = "test-rule")
            }
        }
        val list = TabResourceList()
        val p = RequestPipeline(
            tabId = "tab-1",
            resourceList = list,
            requestContext = InMemoryRequestContextStore(),
            networkAdBlock = blockingEngine,
            blockWebsiteForPage = { false },
        )
        val result = p.intercept(
            request("https://ads.example.com/x.js"),
            "https://example.com/",
        )
        assertTrue(result === own)
        val record = list.resources.single()
        assertTrue(record.blocked)
        assertEquals("test-rule", record.rule)
    }

    @Test
    fun `step 14 blocked main-frame without own response gets the block page`() {
        val engine = FakeEngine(
            blockUrls = setOf("https://ads.example.com/"),
            blockWithoutResponse = true,
        )
        val list = TabResourceList()
        val p = pipeline(engine, resourceList = list)
        val result = p.intercept(
            request("https://ads.example.com/", mainFrame = true),
            "https://example.com/",
        )
        assertNotNull(result)
        val text = body(result!!)
        assertTrue(text.contains("test-rule"))
        assertTrue(text.contains("https://ads.example.com/"))
        assertTrue(list.resources.single().blocked)
    }

    @Test
    fun `step 14 blocked subdocument without own response gets noopframe and a notice`() {
        val engine = FakeEngine(
            blockUrls = setOf("https://ads.example.com/frame.html"),
            blockWithoutResponse = true,
        )
        val blocked = mutableListOf<Triple<String, String, Boolean>>()
        val p = pipeline(
            engine,
            onBlocked = { url, rule, isMainFrame -> blocked.add(Triple(url, rule, isMainFrame)) },
        )
        val result = p.intercept(
            request("https://ads.example.com/frame.html"),
            "https://example.com/",
        )
        assertNotNull(result)
        assertEquals("text/html", result!!.mimeType)
        assertEquals(0, result.data.readBytes().size)
        assertEquals(
            listOf(Triple("https://ads.example.com/frame.html", "test-rule", false)),
            blocked,
        )
    }

    @Test
    fun `step 14 blocked non-subdocument without own response gets the cors empty response`() {
        val engine = FakeEngine(
            blockUrls = setOf("https://ads.example.com/a.png"),
            blockWithoutResponse = true,
        )
        val p = pipeline(engine)
        val result = p.intercept(
            request("https://ads.example.com/a.png"),
            "https://example.com/",
        )
        assertNotNull(result)
        assertEquals("text/plain", result!!.mimeType)
        assertEquals("*", result.responseHeaders["Access-Control-Allow-Origin"])
        assertEquals(0, result.data.readBytes().size)
    }

    // -- Step 15 -----------------------------------------------------------

    @Test
    fun `step 15 cosmetic filters cached on new main-frame navigation with ad-block on`() {
        val engine = FakeEngine()
        val p = pipeline(engine)
        p.intercept(request("https://example.com/", mainFrame = true), "https://example.com/")
        p.intercept(request("https://example.com/a.js"), "https://example.com/")
        assertEquals(listOf("https://example.com/"), engine.cosmeticCalls)
    }

    @Test
    fun `step 15 cosmetics not cached when ad-block is off`() {
        val engine = FakeEngine(isBlockAdValue = false)
        val p = pipeline(engine)
        p.intercept(request("https://example.com/", mainFrame = true), "https://example.com/")
        assertTrue(engine.cosmeticCalls.isEmpty())
    }

    // -- Steps 16 / 17 -----------------------------------------------------

    @Test
    fun `step 16 referer recorded only when non-empty`() {
        val context = InMemoryRequestContextStore()
        val p = pipeline(requestContext = context)
        p.intercept(
            request(
                "https://example.com/video.mp4",
                headers = mapOf("Referer" to "https://example.com/watch"),
            ),
            "https://example.com/",
        )
        p.intercept(request("https://example.com/a.js"), "https://example.com/")
        p.intercept(
            request(
                "https://example.com/b.js",
                headers = mapOf("Referer" to "   "),
            ),
            "https://example.com/",
        )
        assertEquals(
            RefererEntry("https://example.com/watch", "GET"),
            context.refererFor("https://example.com/video.mp4"),
        )
        assertNull(context.refererFor("https://example.com/a.js"))
        assertNull(context.refererFor("https://example.com/b.js"))
    }

    @Test
    fun `step 17 get headers cached and removed when empty, post never cached`() {
        val context = InMemoryRequestContextStore()
        val p = pipeline(requestContext = context)
        val headers = mapOf("Accept" to "video/mp4", "Cookie" to "s=1")
        p.intercept(
            request("https://example.com/v.mp4", headers = headers),
            "https://example.com/",
        )
        assertEquals(headers, context.headersFor("https://example.com/v.mp4"))
        p.intercept(request("https://example.com/v.mp4"), "https://example.com/")
        assertNull(context.headersFor("https://example.com/v.mp4"))
        p.intercept(
            request("https://example.com/v.mp4", method = "POST", headers = headers),
            "https://example.com/",
        )
        assertNull(context.headersFor("https://example.com/v.mp4"))
    }

    // -- Step 18 + order ---------------------------------------------------

    @Test
    fun `step 18 relay is the last step`() {
        val relayResponse = emptyResponse()
        val p = pipeline(relay = { relayResponse })
        assertTrue(
            p.intercept(request("https://example.com/a.js"), "https://example.com/") === relayResponse
        )
        val p2 = pipeline()
        assertNull(p2.intercept(request("https://example.com/a.js"), "https://example.com/"))
    }

    @Test
    fun `order probe beats block page`() {
        val engine = FakeEngine(
            blockUrls = setOf("https://example.com/"),
            blockWithoutResponse = true,
        )
        val probe = emptyResponse()
        val p = pipeline(engine, swProbe = { probe })
        val result = p.intercept(
            request("https://example.com/", mainFrame = true),
            "https://example.com/",
        )
        assertTrue(result === probe)
        assertTrue(engine.networkCalls.isEmpty())
    }

    @Test
    fun `order blocked resource is recorded but never reaches the relay`() {
        val engine = FakeEngine(blockUrls = setOf("https://ads.example.com/x.js"))
        val list = TabResourceList()
        var relayCalled = false
        val p = pipeline(engine, resourceList = list, relay = { relayCalled = true; null })
        p.intercept(request("https://ads.example.com/x.js"), "https://example.com/")
        assertTrue(list.resources.single().blocked)
        assertFalse(relayCalled)
    }

    @Test
    fun `step 10 user-script generation hook does not break pass-through`() {
        val p = pipeline(userScriptDocumentGeneration = { 3 })
        assertNull(p.intercept(request("https://example.com/a.js"), "https://example.com/"))
    }

    // -- Normalisation (m7050) --------------------------------------------

    @Test
    fun `normalised urls ignore scheme and www but keep query and fragment`() {
        val norm = RequestPipeline.Companion::normalizedUrlForComparison
        assertEquals(norm("https://example.com/"), norm("http://www.example.com/"))
        assertEquals(norm("https://example.com/a?x=1"), norm("https://example.com/a?x=1"))
        assertTrue(norm("https://example.com/a?x=1") != norm("https://example.com/a?x=2"))
        assertTrue(norm("https://example.com/a#f") != norm("https://example.com/a#g"))
        assertEquals(norm("https://example.com/a/../b"), norm("https://example.com/b"))
        assertEquals("not a url", norm("not a url"))
    }
}

/**
 * The empty response a blocked-with-own-response engine returns.
 * Top-level (not a class member) so the nested [RequestPipelineTest.FakeEngine]
 * can use it — a nested class cannot call an outer class member.
 */
private fun emptyResponse(): WebResourceResponse =
    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
