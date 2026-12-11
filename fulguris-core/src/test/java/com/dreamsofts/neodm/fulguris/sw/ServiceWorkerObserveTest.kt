package com.dreamsofts.neodm.fulguris.sw

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * VS Engine step 5 tests (universal sniffer): the global
 * `ServiceWorkerClientCompat` observes the service worker's own
 * network fetches for the video registry.
 *
 * A SW-served playlist never reaches
 * `WebViewClient.shouldInterceptRequest` — the worker handles it
 * first — so without this observation the sniffer is blind to it.
 * The observer only reports; the probe still decides the answer.
 *
 * Robolectric (like every sibling test in this package): the fakes
 * touch real Android-framework classes (`Uri.parse` in
 * `fakeRequest`, `WebView` in `installedBridge`) — under the plain
 * JVM runner those are unmocked stubs and every test throws.
 */
@RunWith(RobolectricTestRunner::class)
class ServiceWorkerObserveTest {

    @Before
    fun setUp() {
        SwProbeRouter.clear()
    }

    @After
    fun tearDown() {
        SwProbeRouter.clear()
    }

    @Test
    fun `SW client observes a pass-through request and lets it through`() {
        val platform = TestPlatform()
        installedBridge(platform, platform.deps())
        val observed = mutableListOf<String>()
        SwProbeRouter.requestObserver = { observed += it.url.toString() }

        val client = platform.installedClient
        assertNotNull("the bridge install must set the global SW client", client)
        val response = client!!.shouldInterceptRequest(
            fakeRequest("https://cdn.example.org/video/master.m3u8"),
        )

        assertNull("a pass-through SW request is answered null", response)
        assertEquals(
            listOf("https://cdn.example.org/video/master.m3u8"),
            observed,
        )
    }

    @Test
    fun `probe still answers when the observer throws`() {
        val platform = TestPlatform()
        val bridge = installedBridge(platform, platform.deps())
        SwProbeRouter.requestObserver = { throw IllegalStateException("boom") }

        val client = platform.installedClient!!
        // A request carrying this install's probe header: the worker
        // did NOT serve it (it fell through), so the probe answers.
        val response = client.shouldInterceptRequest(
            fakeRequest(
                "https://example.com/x",
                headers = mapOf(bridge.probeHeader to "doc-1"),
            ),
        )

        assertEquals(418, response?.statusCode)
    }

    @Test
    fun `pipeline probe path does not invoke the observer`() {
        val platform = TestPlatform()
        installedBridge(platform, platform.deps())
        var calls = 0
        SwProbeRouter.requestObserver = { calls++ }

        // The pipeline calls interceptProbe directly for every
        // normal request — those are already fed to the registry by
        // onRequestObserved, so the observer must NOT fire here
        // (or every request would be double-fed).
        SwProbeRouter.interceptProbe(
            fakeRequest("https://cdn.example.org/video/master.m3u8"),
        )

        assertEquals(0, calls)
    }
}
