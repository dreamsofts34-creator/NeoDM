package com.dreamsofts.neodm.fulguris.sw

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the SW probe (spec 025 Batch E, §4 — pipeline
 * step 1): the constants, the per-install probe header / context
 * path, the install success + failure paths, the `interceptProbe`
 * matrix, the 418 probe response shape, `originOf`, and the shared
 * [SwProbeRouter].
 */
@RunWith(RobolectricTestRunner::class)
class ServiceWorkerProbeTest {

    private val installed = mutableListOf<ServiceWorkerDownloadBridge>()

    @After
    fun tearDown() {
        installed.forEach { it.destroy() }
        installed.clear()
        SwProbeRouter.clear()
    }

    private fun install(platform: TestPlatform = TestPlatform(), deps: SwBridgeDeps = platform.deps()) =
        installedBridge(platform, deps).also { installed.add(it) }

    // -- Constants ------------------------------------------------------------

    @Test
    fun `constants match the blueprint`() {
        assertEquals("X-NDM-SW-", ServiceWorkerDownloadBridge.PROBE_HEADER_PREFIX)
        assertEquals("/__ndm_worker_context_", ServiceWorkerDownloadBridge.CONTEXT_PATH_PREFIX)
        assertEquals("__ndmWorker_", ServiceWorkerDownloadBridge.LISTENER_PREFIX)
        assertEquals("__ndmWorkerCmd_", ServiceWorkerDownloadBridge.COMMAND_PREFIX)
        assertEquals(32768, ServiceWorkerDownloadBridge.CHUNK_BYTES)
        assertEquals(43692, ServiceWorkerDownloadBridge.MAX_ENCODED_CHUNK)
        assertEquals(8000L, ServiceWorkerDownloadBridge.PREPARE_TIMEOUT_MS)
        assertEquals(4, ServiceWorkerDownloadBridge.MAX_OPEN_DOWNLOADS)
        assertEquals(33284, ServiceWorkerDownloadBridge.MAX_BINARY_MESSAGE_BYTES)
        assertEquals(128, ServiceWorkerDownloadBridge.MAX_DOCUMENT_LENGTH)
        assertEquals(250L, ServiceWorkerDownloadBridge.POLL_INTERVAL_MS)
        assertEquals(10_000L, ServiceWorkerDownloadBridge.CHUNK_WAIT_TIMEOUT_MS)
        assertEquals(-1, ServiceWorkerDownloadBridge.SEQUENCE_NONE)
    }

    // -- Install --------------------------------------------------------------

    @Test
    fun `install succeeds and derives the per-install names from one uuid`() {
        val platform = TestPlatform()
        val bridge = install(platform, platform.deps())
        assertTrue(bridge.isInstalled)
        assertEquals("X-NDM-SW-fixeduuid", bridge.probeHeader)
        assertEquals("/__ndm_worker_context_fixeduuid/", bridge.contextPath)
        assertEquals("__ndmWorker_fixeduuid", bridge.listenerName)
        assertEquals("__ndmWorkerCmd_fixeduuid", bridge.commandName)
        assertTrue(platform.clientSet)
        assertEquals("__ndmWorker_fixeduuid", platform.listenerAdded)
        val script = platform.scriptAdded
        assertTrue(script != null && "__ndmWorker_fixeduuid" in script)
        assertTrue(script != null && "__ndmWorkerCmd_fixeduuid" in script)
    }

    @Test
    fun `install fails when a feature flag is missing`() {
        val platform = TestPlatform()
        val bridge = ServiceWorkerDownloadBridge(platform.deps(featureSupported = { false }))
        val view = android.webkit.WebView(org.robolectric.RuntimeEnvironment.getApplication())
        assertFalse(bridge.install(view))
        assertFalse(bridge.isInstalled)
        assertNull(platform.listenerAdded)
    }

    @Test
    fun `install fails when the listener is refused and leaves no router entry`() {
        val platform = TestPlatform().apply { listenerThrows = true }
        val bridge = ServiceWorkerDownloadBridge(platform.deps())
        val view = android.webkit.WebView(org.robolectric.RuntimeEnvironment.getApplication())
        assertFalse(bridge.install(view))
        assertFalse(bridge.isInstalled)
        // The router must not answer for a bridge that failed to install.
        val probe = fakeRequest(
            "https://example.com/__ndm_worker_context_fixeduuid/boot",
            mapOf("X-NDM-SW-fixeduuid" to "x"),
        )
        assertNull(SwProbeRouter.interceptProbe(probe))
    }

    @Test
    fun `install fails when the script is refused and unwinds the listener`() {
        val platform = TestPlatform().apply { scriptToReturn = null }
        val bridge = ServiceWorkerDownloadBridge(platform.deps())
        val view = android.webkit.WebView(org.robolectric.RuntimeEnvironment.getApplication())
        assertFalse(bridge.install(view))
        assertFalse(bridge.isInstalled)
        assertEquals("__ndmWorker_fixeduuid", platform.listenerAdded)
        assertEquals("__ndmWorker_fixeduuid", platform.listenerRemoved)
    }

    @Test
    fun `two installs have unique probe headers and context paths`() {
        var n = 0
        val uuids = { "uuid${n++}" }
        val platform1 = TestPlatform()
        val bridge1 = install(platform1, platform1.deps(randomUuid = uuids))
        val platform2 = TestPlatform()
        val bridge2 = install(platform2, platform2.deps(randomUuid = uuids))
        assertNotEquals(bridge1.probeHeader, bridge2.probeHeader)
        assertNotEquals(bridge1.contextPath, bridge2.contextPath)
        assertNotEquals(bridge1.listenerName, bridge2.listenerName)
        assertNotEquals(bridge1.commandName, bridge2.commandName)
        // Only the owning bridge answers its own context path.
        bridge1.putContextPage("boot-1", "<html>one</html>")
        val request = fakeRequest("https://example.com${bridge1.contextPath}boot-1")
        assertEquals(200, bridge1.interceptProbe(request)?.statusCode)
        assertNull(bridge2.interceptProbe(request))
    }

    @Test
    fun `destroy removes the script and the listener and unregisters`() {
        val platform = TestPlatform()
        val bridge = install(platform, platform.deps())
        bridge.putContextPage("boot-1", "<html>one</html>")
        val request = fakeRequest("https://example.com${bridge.contextPath}boot-1")
        assertEquals(200, SwProbeRouter.interceptProbe(request)?.statusCode)
        bridge.destroy()
        assertFalse(bridge.isInstalled)
        assertTrue(platform.scriptHandler.removed)
        assertEquals("__ndmWorker_fixeduuid", platform.listenerRemoved)
        assertNull(SwProbeRouter.interceptProbe(request))
        installed.remove(bridge)
    }

    // -- interceptProbe ---------------------------------------------------------

    @Test
    fun `interceptProbe serves a known context page as 200`() {
        val bridge = install()
        val html = "<!DOCTYPE html><html><head><title>NeoDM download</title></head><body></body></html>"
        bridge.putContextPage("boot-1", html)
        val response = bridge.interceptProbe(fakeRequest("https://example.com${bridge.contextPath}boot-1"))
        assertEquals(200, response?.statusCode)
        assertEquals("OK", response?.reasonPhrase)
        assertEquals("text/html", response?.mimeType)
        assertEquals("no-store", response?.responseHeaders?.get("Cache-Control"))
        assertEquals(html, response?.data?.readBytes()?.toString(Charsets.UTF_8))
    }

    @Test
    fun `interceptProbe 418s an unknown context id`() {
        val bridge = install()
        val response = bridge.interceptProbe(fakeRequest("https://example.com${bridge.contextPath}nope"))
        assertEquals(418, response?.statusCode)
        assertEquals("Browser download probe", response?.reasonPhrase)
    }

    @Test
    fun `interceptProbe 418s a request carrying the probe header (case-insensitive)`() {
        val bridge = install()
        val lower = fakeRequest("https://example.com/file.zip", mapOf("x-ndm-sw-fixeduuid" to "abc"))
        assertEquals(418, bridge.interceptProbe(lower)?.statusCode)
        val upper = fakeRequest("https://example.com/file.zip", mapOf("X-NDM-SW-FIXEDUUID" to "abc"))
        assertEquals(418, bridge.interceptProbe(upper)?.statusCode)
    }

    @Test
    fun `interceptProbe ignores a plain request`() {
        val bridge = install()
        assertNull(bridge.interceptProbe(fakeRequest("https://example.com/file.zip")))
        assertNull(bridge.interceptProbe(fakeRequest("https://example.com/page", mapOf("X-Other" to "1"))))
    }

    @Test
    fun `interceptProbe 418s a context-path url with a query id`() {
        val bridge = install()
        bridge.putContextPage("boot-1", "<html>one</html>")
        // The id parse strips the query, so `boot-1?x=1` still serves.
        val served = bridge.interceptProbe(fakeRequest("https://example.com${bridge.contextPath}boot-1?x=1"))
        assertEquals(200, served?.statusCode)
        val unknown = bridge.interceptProbe(fakeRequest("https://example.com${bridge.contextPath}boot-2?x=1"))
        assertEquals(418, unknown?.statusCode)
    }

    // -- blockedProbe -----------------------------------------------------------

    @Test
    fun `blockedProbe is a 418 with an empty body and no-store`() {
        val bridge = install()
        val response = bridge.blockedProbe()
        assertEquals(418, response.statusCode)
        assertEquals("Browser download probe", response.reasonPhrase)
        assertEquals("text/plain", response.mimeType)
        assertEquals("no-store", response.responseHeaders["Cache-Control"])
        assertEquals(-1, response.data.read())
    }

    // -- originOf ---------------------------------------------------------------

    @Test
    fun `originOf defaults the port and lowercases scheme and host`() {
        assertEquals("https://example.com:443", ServiceWorkerDownloadBridge.originOf("https://Example.COM/path"))
        assertEquals("http://example.com:80", ServiceWorkerDownloadBridge.originOf("http://example.com/"))
        assertEquals("http://example.com:8080", ServiceWorkerDownloadBridge.originOf("http://example.com:8080/x"))
        assertEquals("https://sub.example.com:8443", ServiceWorkerDownloadBridge.originOf("https://sub.example.com:8443/"))
    }

    @Test
    fun `originOf rejects non-http urls userInfo and bare hosts`() {
        assertNull(ServiceWorkerDownloadBridge.originOf("ftp://example.com/"))
        assertNull(ServiceWorkerDownloadBridge.originOf("blob:https://example.com/abc"))
        assertNull(ServiceWorkerDownloadBridge.originOf("http://user@example.com/"))
        assertNull(ServiceWorkerDownloadBridge.originOf("example.com"))
        assertNull(ServiceWorkerDownloadBridge.originOf(""))
        assertNull(ServiceWorkerDownloadBridge.originOf("https://"))
    }

    @Test
    fun `bareOriginOf drops the default port and keeps a non-default one`() {
        assertEquals("https://example.com", ServiceWorkerDownloadBridge.bareOriginOf("https://Example.COM/path"))
        assertEquals("https://example.com", ServiceWorkerDownloadBridge.bareOriginOf("https://example.com:443/"))
        assertEquals("http://example.com", ServiceWorkerDownloadBridge.bareOriginOf("http://example.com:80/x"))
        assertEquals("http://example.com:8080", ServiceWorkerDownloadBridge.bareOriginOf("http://example.com:8080/x"))
        assertEquals("https://sub.example.com:8443", ServiceWorkerDownloadBridge.bareOriginOf("https://sub.example.com:8443/"))
        assertNull(ServiceWorkerDownloadBridge.bareOriginOf("ftp://example.com/"))
        assertNull(ServiceWorkerDownloadBridge.bareOriginOf("http://user@example.com/"))
        assertNull(ServiceWorkerDownloadBridge.bareOriginOf(""))
    }

    // -- Router -----------------------------------------------------------------

    @Test
    fun `router asks each live bridge and only the owner answers`() {
        var n = 0
        val uuids = { "uuid${n++}" }
        val platform1 = TestPlatform()
        val bridge1 = install(platform1, platform1.deps(randomUuid = uuids))
        val platform2 = TestPlatform()
        val bridge2 = install(platform2, platform2.deps(randomUuid = uuids))
        bridge2.putContextPage("boot-2", "<html>two</html>")
        val request = fakeRequest("https://example.com${bridge2.contextPath}boot-2")
        assertEquals(200, SwProbeRouter.interceptProbe(request)?.statusCode)
        // A plain request answers null from both.
        assertNull(SwProbeRouter.interceptProbe(fakeRequest("https://example.com/file.zip")))
        // Destroying the owner leaves nothing to answer.
        bridge2.destroy()
        installed.remove(bridge2)
        assertNull(SwProbeRouter.interceptProbe(request))
        // The other bridge is still live (its own probe header 418s).
        val probe = fakeRequest("https://example.com/f", mapOf(bridge1.probeHeader to "x"))
        assertEquals(418, SwProbeRouter.interceptProbe(probe)?.statusCode)
    }
}
