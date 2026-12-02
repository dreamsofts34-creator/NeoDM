package com.dreamsofts.neodm.fulguris.sw

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Delta tests for the hidden-WebView context (spec 025 Batch E, §4
 * — `DirectContext`): `start` + the bootstrap page, `maybeSendScope`,
 * the `onScope` decision table, the prepare hand-off + timeout,
 * the client (sealed context), and the close paths.
 */
@RunWith(RobolectricTestRunner::class)
class DirectContextTest {

    private val contexts = mutableListOf<DirectContext>()

    @After
    fun tearDown() {
        contexts.forEach { it.close() }
        contexts.clear()
        SwProbeRouter.clear()
    }

    private class Started(
        val parentPlatform: TestPlatform = TestPlatform(),
        val hiddenPlatform: TestPlatform = TestPlatform(),
        val hiddenScheduler: ManualScheduler = ManualScheduler(),
        // The DirectContext's 8 s prepare deadline is posted on the
        // PARENT bridge's scheduler (its bridgeDeps) — the test
        // holds it here so it can fire the deadline.
        val parentScheduler: ManualScheduler = ManualScheduler(),
        var parentReady: ServiceWorkerDownloadBridge.Prepared? = null,
    ) {
        private var n = 0
        val parentBridge = ServiceWorkerDownloadBridge(parentPlatform.deps())
        val pending = SwPendingPrepare(
            "https://example.com/file.zip",
            "application/zip",
            null,
            100L,
        ) { parentReady = it }
        val hiddenDeps = hiddenPlatform.deps(
            randomUuid = { "hid${n++}" },
            scheduler = hiddenScheduler,
        )
        var hiddenBridge: ServiceWorkerDownloadBridge? = null

        val context = DirectContext(
            parentBridge = parentBridge,
            pending = pending,
            bridgeDeps = parentPlatform.deps(scheduler = parentScheduler),
            deps = DirectContextDeps(
                context = RuntimeEnvironment.getApplication(),
                userAgent = "TestUA/1.0",
                thirdPartyCookies = true,
                bridgeFactory = { view ->
                    ServiceWorkerDownloadBridge(hiddenDeps).also {
                        it.install(view)
                        hiddenBridge = it
                    }
                },
            ),
        )

        /** Starts the context + the hidden page's `hello` (document `hidden-doc`, controlled). */
        fun start(controlled: Boolean = true): DirectContext {
            context.start()
            hiddenBridge!!.receiveHello("hidden-doc", "https://example.com", controlled)
            return context
        }

        /** The bootstrap URL the hidden WebView loaded. */
        fun bootstrapUrl(): String = context.currentBootstrapUrl!!
    }

    private fun started(controlled: Boolean = true): Started {
        val s = Started()
        s.start(controlled)
        contexts.add(s.context)
        return s
    }

    private fun readyJson(id: String) = JSONObject().apply {
        put("kind", "ready")
        put("document", "hidden-doc")
        put("id", id)
        put("url", "https://example.com/file.zip")
        put("status", 200)
        put("redirected", false)
        put("mime", "application/zip")
        put("disposition", "")
        put("length", 100L)
    }.toString()

    // -- start ------------------------------------------------------------------

    @Test
    fun `start creates the hidden webview and loads the bootstrap page`() {
        val s = started()
        val hidden = s.hiddenBridge!!
        assertTrue(hidden.isInstalled)
        assertNotNull(s.context.hiddenWebView)
        assertEquals(hidden, s.context.hiddenBridge)
        assertEquals("hidden-doc", s.context.document)
        val bootstrap = s.bootstrapUrl()
        assertTrue(bootstrap.startsWith("https://example.com${hidden.contextPath}"))
        assertTrue(bootstrap.endsWith("fixeduuid"))
        // The bootstrap page is stored in the hidden bridge's context pages.
        assertEquals(200, hidden.interceptProbe(fakeRequest(bootstrap))?.statusCode)
        assertFalse(s.context.closed.get())
        assertFalse(s.context.preparing)
    }

    @Test
    fun `start with no context closes immediately`() {
        val parent = ServiceWorkerDownloadBridge(TestPlatform().deps())
        val pending = SwPendingPrepare("https://example.com/file.zip", null, null, 0L) {}
        val context = DirectContext(
            parent,
            pending,
            TestPlatform().deps(),
            DirectContextDeps(context = null, userAgent = null, thirdPartyCookies = true),
        )
        context.start()
        assertTrue(context.closed.get())
        contexts.add(context)
    }

    // -- maybeSendScope -----------------------------------------------------------

    @Test
    fun `scope is sent once the page finished and only for the current document`() {
        val s = started()
        val hidden = s.hiddenBridge!!
        // The hello fired before the page finished, so no scope yet.
        assertTrue(hiddenPlatformScripts(s).none { "\"operation\":\"scope\"" in it })
        // A wrong URL finishes nothing.
        s.context.client.onPageFinished(s.context.hiddenWebView, "https://example.com/other")
        assertTrue(hiddenPlatformScripts(s).none { "\"operation\":\"scope\"" in it })
        // The bootstrap URL finishing sends the scope once.
        s.context.client.onPageFinished(s.context.hiddenWebView, s.bootstrapUrl())
        val scopes = hiddenPlatformScripts(s).filter { "\"operation\":\"scope\"" in it }
        assertEquals(1, scopes.size)
        assertTrue("\"id\":\"fixeduuid\"" in scopes.single())
        // Finishing again does not re-send it.
        s.context.client.onPageFinished(s.context.hiddenWebView, s.bootstrapUrl())
        assertEquals(1, hiddenPlatformScripts(s).count { "\"operation\":\"scope\"" in it })
    }

    private fun hiddenPlatformScripts(s: Started): List<String> = s.hiddenPlatform.evaluateScripts

    // -- onScope decision table ---------------------------------------------------

    @Test
    fun `onScope with no document returns without preparing or closing`() {
        val s = Started()
        s.context.start()
        contexts.add(s.context)
        // No `hello` on the hidden bridge yet — no document.
        assertNull(s.context.document)
        s.context.onScope("https://example.com/")
        assertFalse(s.context.closed.get())
        assertFalse(s.context.preparing)
        assertTrue(s.hiddenPlatform.evaluateScripts.isEmpty())
    }

    @Test
    fun `onScope with an empty scope closes`() {
        val s = started()
        s.context.onScope("")
        assertTrue(s.context.closed.get())
    }

    @Test
    fun `onScope with a foreign-origin scope closes`() {
        val s = started()
        s.context.onScope("https://other.com/")
        assertTrue(s.context.closed.get())
    }

    @Test
    fun `onScope outside the scope moves the bootstrap once then closes`() {
        val s = started()
        val hidden = s.hiddenBridge!!
        s.context.onScope("https://example.com/app/")
        assertTrue(s.context.moved)
        assertFalse(s.context.closed.get())
        assertEquals(
            "https://example.com/app/${hidden.contextPath}fixeduuid",
            s.context.currentBootstrapUrl,
        )
        // A second, still-out-of-scope scope closes (the move is spent).
        s.context.onScope("https://example.com/other/")
        assertTrue(s.context.closed.get())
    }

    @Test
    fun `onScope inside the scope with an uncontrolled bridge closes`() {
        val s = started(controlled = false)
        s.context.onScope("https://example.com/")
        assertTrue(s.context.closed.get())
        assertFalse(s.context.preparing)
    }

    @Test
    fun `onScope inside the scope prepares once and a second call returns`() {
        val s = started()
        s.context.onScope("https://example.com/")
        assertTrue(s.context.preparing)
        assertFalse(s.context.closed.get())
        val prepares = s.hiddenPlatform.evaluateScripts.filter { "\"operation\":\"prepare\"" in it }
        assertEquals(1, prepares.size)
        // org.json escapes `/` as `\/`, so parse the payload.
        val payload = JSONObject(prepares.single().substringAfter("(", "").substringBeforeLast(")"))
        assertEquals("https://example.com/file.zip", payload.optString("url"))
        // Two 8 s deadlines are posted: the DirectContext's (on the
        // parent scheduler) and the hidden Prepared's (on the hidden
        // scheduler).
        assertEquals(1, s.parentScheduler.pending().size)
        assertEquals(8000L, s.parentScheduler.pending().single().delayMs)
        assertEquals(1, s.hiddenScheduler.pending().size)
        assertEquals(8000L, s.hiddenScheduler.pending().single().delayMs)
        // Already preparing — a second scope is ignored.
        s.context.onScope("https://example.com/")
        assertEquals(1, s.hiddenPlatform.evaluateScripts.count { "\"operation\":\"prepare\"" in it })
    }

    @Test
    fun `prepare timeout closes the context`() {
        val s = started()
        s.context.onScope("https://example.com/")
        assertTrue(s.context.preparing)
        // The deadline lives on the parent scheduler (see Started).
        assertEquals(1, s.parentScheduler.pending().size)
        assertEquals(8000L, s.parentScheduler.pending().single().delayMs)
        s.parentScheduler.fireAll()
        assertTrue(s.context.closed.get())
    }

    @Test
    fun `ready in the hidden bridge hands the download to the caller and closes on stream end`() {
        val s = started()
        s.context.onScope("https://example.com/")
        val hidden = s.hiddenBridge!!
        // The hidden prepare is hid1 (hid0 was the install).
        hidden.receiveText(readyJson("hid1"))
        val prepared = s.parentReady
        assertNotNull(prepared)
        assertEquals("hid1", prepared!!.id)
        assertFalse(s.context.closed.get())
        // The prepare deadline was cancelled by the ready.
        assertTrue(s.hiddenScheduler.pending().isEmpty())
        // Closing the download destroys the hidden context.
        prepared.close()
        assertTrue(s.context.closed.get())
        assertNull(s.context.hiddenBridge)
        assertNull(s.context.hiddenWebView)
    }

    @Test
    fun `onScope after close is a no-op`() {
        val s = started()
        s.context.close()
        assertTrue(s.context.closed.get())
        s.context.onScope("https://example.com/")
        assertTrue(s.context.closed.get())
        assertFalse(s.context.preparing)
    }

    // -- client -------------------------------------------------------------------

    @Test
    fun `client serves the bootstrap page and 418s anything else`() {
        val s = started()
        val client = s.context.client
        val view = s.context.hiddenWebView
        val bootstrap = fakeRequest(s.bootstrapUrl())
        assertEquals(200, client.shouldInterceptRequest(view, bootstrap)?.statusCode)
        val other = fakeRequest("https://example.com/evil.js")
        assertEquals(418, client.shouldInterceptRequest(view, other)?.statusCode)
    }

    @Test
    fun `client allows only the bootstrap url and swallows the rest`() {
        val s = started()
        val client = s.context.client
        val view = s.context.hiddenWebView
        assertFalse(client.shouldOverrideUrlLoading(view, fakeRequest(s.bootstrapUrl())))
        assertTrue(client.shouldOverrideUrlLoading(view, fakeRequest("https://example.com/other")))
    }

    @Test
    fun `renderer gone closes the context and returns true`() {
        val s = started()
        assertTrue(s.context.onRendererGone())
        assertTrue(s.context.closed.get())
    }

    @Test
    fun `close is idempotent`() {
        val s = started()
        s.context.close()
        s.context.close()
        assertTrue(s.context.closed.get())
    }
}
