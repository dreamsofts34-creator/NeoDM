package com.dreamsofts.neodm.fulguris.documentstart

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.dreamsofts.neodm.fulguris.NoYesAsk
import com.dreamsofts.neodm.fulguris.adblock.NetworkAdBlock
import com.dreamsofts.neodm.fulguris.adblock.NetworkDecision
import com.dreamsofts.neodm.fulguris.pipeline.DocumentGeneration
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.fulguris.pipeline.XhrConsumedTracker
import com.dreamsofts.neodm.fulguris.view.PopupInfo
import java.io.Closeable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the JS-to-native bridge (spec 025 Batch D, §3/§6):
 * the mode providers, the XHR mark, the allow checks, the
 * `handleM3u8Url` decision tree (playlist test, fragments never
 * listed, small-JSON URL scan), the popup token flow, the DDOS
 * debounce, the hints batch, and the Batch F / G1 seams.
 *
 * Robolectric: the bridge parses JSON through `org.json` (an
 * Android-framework class, stubbed in plain JVM tests), so these
 * tests run under Robolectric (sdk=35 pin, see
 * robolectric.properties).
 */
@RunWith(RobolectricTestRunner::class)
class JsBridgeTest {

    private class FakeDomainSettings : DomainSettings {
        var ajaxMode: Int = 1
        var popupMode: Int = 1
        var textSelectionMode: Int = 0
        var viewportMode: Int = 0
        var webSocketEnabled: Boolean = false
        var hintsEnabled: Boolean = true
        var popupAllowed: Boolean = false
        var blockWebRtcLeak: Boolean = false
        override fun desktopMode(domain: String): Boolean = false
        override fun darkMode(domain: String): Boolean = false
        override fun javaScriptEnabled(domain: String): Boolean = true
        override fun thirdPartyCookiesEnabled(domain: String): Boolean = true
        override fun domStorageEnabled(domain: String): Boolean = true
        override fun locationEnabled(domain: String): Boolean = false
        override fun launchApp(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun sslError(domain: String): NoYesAsk = NoYesAsk.ASK
        override fun ignoreSslErrors(domain: String): Boolean = false
        override fun httpsEverywhere(domain: String): Boolean = false
        override fun blockWebRTCLeak(domain: String): Boolean = blockWebRtcLeak
        override fun allowOpenExternalApp(domain: String): Boolean = false
        override fun askOpenTab(domain: String): Boolean = false
        override fun textZoom(domain: String): Int = 100
        override fun blockImages(domain: String): Boolean = false
        override fun adBlockEnabled(domain: String): Boolean = true
        override fun blockWebsite(domain: String): Boolean = false
        override fun userAgentMode(domain: String): Int = 0
        override fun setDomainOverride(
            domain: String, desktopMode: Boolean?, darkMode: Boolean?,
            javaScriptEnabled: Boolean?, thirdPartyCookiesEnabled: Boolean?,
            domStorageEnabled: Boolean?, locationEnabled: Boolean?,
            launchApp: NoYesAsk?, sslError: NoYesAsk?, blockImages: Boolean?,
            useragent: Int?,
        ) {
        }
        override fun getAjaxOverrideMode(domain: String): Int = ajaxMode
        override fun getPopupOverrideMode(domain: String): Int = popupMode
        override fun getTextSelectionMode(domain: String): Int = textSelectionMode
        override fun getViewportMode(domain: String): Int = viewportMode
        override fun isWebSocketOverrideEnabled(domain: String): Boolean = webSocketEnabled
        override fun isResourceTypeHintsEnabled(domain: String): Boolean = hintsEnabled
        override fun isPopupAllowed(domain: String): Boolean = popupAllowed
    }

    private class FakeNetworkAdBlock(
        var ajaxAllowed: Boolean = true,
        var webSocketAllowed: Boolean = true,
    ) : NetworkAdBlock {
        override fun isBlockAd(pageUrl: String): Boolean = true
        override fun getResourceTypeHint(url: String): ResourceTypeHint = ResourceTypeHint.OTHER
        override fun getNetworkResponse(
            request: WebResourceRequest, pageUrl: String, isMainFrame: Boolean,
            isSubdocument: Boolean, xhrConsumed: Boolean, resourceTypeHint: ResourceTypeHint?,
        ): NetworkDecision = NetworkDecision(blocked = false, response = null, rule = null)
        override fun getUrlSkipTarget(tabId: String, url: String, blocked: Boolean): String? = null
        override fun cacheCosmeticFiltersInfo(pageUrl: String) {}
        override fun isAjaxAllowed(tabId: String, pageUrl: String, url: String, method: String): Boolean = ajaxAllowed
        override fun isWebSocketAllowed(tabId: String, pageUrl: String, url: String): Boolean = webSocketAllowed
    }

    private class RecordingSink : MediaCaptureSink {
        val playlists = mutableListOf<Triple<String, String?, String>>()
        val mediaLinks = mutableListOf<String>()
        val mediaHeaders = mutableListOf<Map<String, String>>()
        val playlistHeaders = mutableListOf<Map<String, String>>()
        val jsonUrls = mutableListOf<List<String>>()
        val extracts = mutableListOf<String>()
        override fun onPlaylistFound(url: String, body: String?, mime: String, topDocUrl: String, requestHeaders: Map<String, String>) {
            playlists.add(Triple(url, body, mime))
            playlistHeaders.add(requestHeaders)
        }
        override fun onMediaLinkFound(url: String, filename: String, mime: String, contentLength: Long?, topDocUrl: String, requestHeaders: Map<String, String>) {
            mediaLinks.add(url)
            mediaHeaders.add(requestHeaders)
        }
        override fun onUrlsFoundInJson(pageUrl: String, urls: List<String>) {
            jsonUrls.add(urls)
        }
        override fun onExtractBody(url: String, body: String, topDocUrl: String) {
            extracts.add(url)
        }
    }

    private fun bridge(
        domainSettings: FakeDomainSettings = FakeDomainSettings(),
        networkAdBlock: FakeNetworkAdBlock = FakeNetworkAdBlock(),
        tracker: XhrConsumedTracker = XhrConsumedTracker(),
        sink: RecordingSink = RecordingSink(),
        topUrl: String = "https://news.example.com/article",
        captureEnabled: (String) -> Boolean = { true },
        tempDisableNonGet: Boolean = false,
        generation: Long = -1L,
        webRtcEnabled: Boolean = true,
        onCloudflare: (String, String) -> Unit = { _, _ -> },
        onPopupPrepared: (PopupInfo) -> Unit = {},
        onPopupCleared: (String) -> Unit = {},
        onLongPress: (String, String, String) -> Unit = { _, _, _ -> },
        grabProvider: (List<String>, List<Int>) -> Boolean = { _, _ -> false },
        genericVideoProvider: (String) -> String? = { null },
        isCapturedProvider: (String) -> Boolean = { false },
        hintSink: (String, Long, List<String>, Boolean) -> Boolean = { _, _, _, _ -> false },
        onBannerClick: (String) -> Unit = {},
    ): JsBridge = JsBridge(
        JsBridgeDeps(
            domainSettings = domainSettings,
            tabId = "tab-1",
            topUrlProvider = { topUrl },
            xhrConsumedTracker = tracker,
            networkAdBlock = networkAdBlock,
            mediaCaptureSink = sink,
            mediaCaptureEnabled = captureEnabled,
            tempDisableNonGetCapture = tempDisableNonGet,
            documentGenerationProvider = { generation },
            webRtcEnabledProvider = { webRtcEnabled },
            onCloudflareChallenge = onCloudflare,
            onPopupPrepared = onPopupPrepared,
            onPopupCleared = onPopupCleared,
            onLongPressElement = onLongPress,
            grabDownloadLinkProvider = grabProvider,
            genericVideoLinkProvider = genericVideoProvider,
            isUrlCapturedProvider = isCapturedProvider,
            resourceHintSink = hintSink,
            onBannerClick = onBannerClick,
        ),
    )

    private fun handle(
        b: JsBridge,
        method: String = "GET",
        requestUrl: String = "https://cdn.example.com/v.mp4",
        responseURL: String = "https://cdn.example.com/v.mp4",
        body: String? = "binary-body-content",
        mime: String? = "video/mp4",
        disposition: String? = null,
        length: String? = "12345",
        range: String? = null,
        topDocUrl: String = "https://news.example.com/article",
        headersJson: String? = "{}",
    ) = b.handleM3u8Url(
        method, requestUrl, responseURL, body, mime, disposition, length, range, topDocUrl, headersJson, "XMLHttpRequest",
    )

    @Test
    fun `mode providers read from DomainSettings`() {
        val settings = FakeDomainSettings().apply {
            ajaxMode = 5
            popupMode = 2
            textSelectionMode = 2
            viewportMode = 1
            webSocketEnabled = true
            hintsEnabled = false
            popupAllowed = true
        }
        val b = bridge(domainSettings = settings)
        assertEquals(5, b.getAjaxOverrideMode("https://example.com/"))
        assertEquals(2, b.getPopupOverrideMode("https://example.com/"))
        assertEquals(2, b.getTextSelectionMode("https://example.com/"))
        assertEquals(1, b.getViewportMode("https://example.com/"))
        assertTrue(b.isWebSocketOverrideEnabled("https://example.com/"))
        assertFalse(b.isResourceTypeHintsEnabled("https://example.com/"))
    }

    @Test
    fun `mode providers default to the safe values`() {
        val b = bridge(domainSettings = FakeDomainSettings())
        assertEquals(1, b.getAjaxOverrideMode("https://example.com/"))
        assertEquals(1, b.getPopupOverrideMode("https://example.com/"))
        assertEquals(0, b.getTextSelectionMode("https://example.com/"))
        assertEquals(0, b.getViewportMode("https://example.com/"))
        assertFalse(b.isWebSocketOverrideEnabled("https://example.com/"))
        assertTrue(b.isResourceTypeHintsEnabled("https://example.com/"))
    }

    @Test
    fun `getDocumentGeneration is -1 until a tracker is bound, then reads the live generation`() {
        assertEquals(-1L, bridge().getDocumentGeneration())
        assertEquals(7L, bridge(generation = 7L).getDocumentGeneration())
        // Gap fix 2026-12-03 (B2): the bound tracker wins over the
        // provider — the client bumps it per document, so the hints
        // script sees 0, 1, 2, … instead of -1 forever.
        val tracker = DocumentGeneration()
        val b = bridge()
        assertEquals(-1L, b.getDocumentGeneration())
        b.documentGenerationTracker = tracker
        assertEquals(-1L, b.getDocumentGeneration())
        tracker.noteNewDocument()
        assertEquals(0L, b.getDocumentGeneration())
        tracker.noteNewDocument()
        assertEquals(1L, b.getDocumentGeneration())
    }

    // ---- Gap fix 2026-12-03 (A3/L-5): the WebRTC leak gate ----

    @Test
    fun `isWebRtcLeakProtectionEnabled needs the per-site flag and global WebRTC`() {
        val settings = FakeDomainSettings()
        val b = bridge(domainSettings = settings)
        assertFalse(b.isWebRtcLeakProtectionEnabled("https://example.com/"))
        settings.blockWebRtcLeak = true
        assertTrue(b.isWebRtcLeakProtectionEnabled("https://example.com/"))
        val off = bridge(domainSettings = settings, webRtcEnabled = false)
        assertFalse(off.isWebRtcLeakProtectionEnabled("https://example.com/"))
    }

    // ---- Gap fix 2026-12-03 (Gap 6): captured request headers ----

    @Test
    fun `handleM3u8Url forwards the captured request headers to the sink`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            headersJson = """{"Authorization": "Bearer abc", "X-Custom": "1"}""",
        )
        assertEquals(listOf("https://cdn.example.com/v.mp4"), sink.mediaLinks)
        assertEquals(1, sink.mediaHeaders.size)
        assertEquals("Bearer abc", sink.mediaHeaders[0]["Authorization"])
        assertEquals("1", sink.mediaHeaders[0]["X-Custom"])
    }

    @Test
    fun `handleM3u8Url forwards headers on the playlist path too`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            responseURL = "https://cdn.example.com/stream.m3u8",
            mime = "application/x-mpegurl",
            body = "#EXTM3U\n#EXT-X-VERSION:3",
            headersJson = """{"Referer": "https://example.com/"}""",
        )
        assertEquals(1, sink.playlists.size)
        assertEquals("https://example.com/", sink.playlistHeaders[0]["Referer"])
    }

    @Test
    fun `parseRequestHeadersJson returns an empty map for invalid input`() {
        val b = bridge()
        assertTrue(b.parseRequestHeadersJson(null).isEmpty())
        assertTrue(b.parseRequestHeadersJson("").isEmpty())
        assertTrue(b.parseRequestHeadersJson("not json").isEmpty())
        assertEquals("1", b.parseRequestHeadersJson("""{"X-A": "1"}""")["X-A"])
    }

    // ---- Gap fix 2026-12-03 (Gap 7): extension-less media URLs ----

    @Test
    fun `an extension-less URL with a video MIME becomes a media link`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            requestUrl = "https://cdn.example.com/watch/12345",
            responseURL = "https://cdn.example.com/watch/12345",
            mime = "video/mp4",
        )
        assertEquals(listOf("https://cdn.example.com/watch/12345"), sink.mediaLinks)
    }

    @Test
    fun `an extension-less URL with a non-media MIME is still dropped`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            requestUrl = "https://example.com/api/data",
            responseURL = "https://example.com/api/data",
            mime = "application/octet-stream",
            body = "binary-body-content",
        )
        assertTrue(sink.mediaLinks.isEmpty())
    }

    // ---- Gap fix 2026-12-03 (B2): the live-swappable hint sink ----

    @Test
    fun `reportResourceUrls uses the live-swapped hint sink`() {
        val b = bridge()
        assertFalse(b.reportResourceUrls("https://news.example.com/", 0L, """["https://cdn.example.com/a.js"]""", false))
        val reported = mutableListOf<List<String>>()
        b.resourceHintSink = { _, _, urls, _ -> reported.add(urls); true }
        assertTrue(b.reportResourceUrls("https://news.example.com/", 0L, """["https://cdn.example.com/a.js"]""", false))
        assertEquals(listOf(listOf("https://cdn.example.com/a.js")), reported)
    }

    @Test
    fun `getTopDocumentUrl returns the URL for the top frame and the tab URL otherwise`() {
        val b = bridge(topUrl = "https://news.example.com/article")
        assertEquals("https://example.com/frame", b.getTopDocumentUrl("https://example.com/frame", true))
        assertEquals("https://news.example.com/article", b.getTopDocumentUrl("https://example.com/frame", false))
    }

    @Test
    fun `logXHR marks the pair and the pipeline consumes it exactly once`() {
        val tracker = XhrConsumedTracker()
        val b = bridge(tracker = tracker)
        b.logXHR("https://news.example.com/", "https://api.example.com/data", "GET")
        assertTrue(tracker.consumeAndGet("https://api.example.com/data", "GET"))
        assertFalse(tracker.consumeAndGet("https://api.example.com/data", "GET"))
    }

    @Test
    fun `the allow checks delegate to the ad-block seam`() {
        val adBlock = FakeNetworkAdBlock(ajaxAllowed = false, webSocketAllowed = false)
        val b = bridge(networkAdBlock = adBlock)
        assertFalse(b.isAjaxConnectionAllowed("https://news.example.com/", "https://ads.example.com/x", "GET"))
        assertFalse(b.isWebSocketConnectionAllowed("https://news.example.com/", "https://news.example.com/", "wss://ws.example.com/"))
        adBlock.ajaxAllowed = true
        adBlock.webSocketAllowed = true
        assertTrue(b.isAjaxConnectionAllowed("https://news.example.com/", "https://ads.example.com/x", "GET"))
        assertTrue(b.isWebSocketConnectionAllowed("https://news.example.com/", "https://news.example.com/", "wss://ws.example.com/"))
    }

    @Test
    fun `isDDOSCheckQueryParam matches challenge markers only`() {
        val b = bridge()
        assertTrue(b.isDDOSCheckQueryParam("https://example.com/", "https://example.com/cdn-cgi/challenge-platform/h/g/abc"))
        assertTrue(b.isDDOSCheckQueryParam("https://example.com/", "https://example.com/cdn-cgi/l/chk_123?__cf_chl_tk=abc"))
        assertFalse(b.isDDOSCheckQueryParam("https://example.com/", "https://example.com/page"))
        assertFalse(b.isDDOSCheckQueryParam("https://example.com/", "https://cdn.example.com/video.mp4"))
    }

    @Test
    fun `handleM3u8Url ignores an empty response URL`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink), responseURL = "")
        assertTrue(sink.playlists.isEmpty())
        assertTrue(sink.mediaLinks.isEmpty())
        assertTrue(sink.extracts.isEmpty())
    }

    @Test
    fun `handleM3u8Url ignores a page with capture disabled`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink, captureEnabled = { false }))
        assertTrue(sink.playlists.isEmpty())
        assertTrue(sink.mediaLinks.isEmpty())
    }

    @Test
    fun `handleM3u8Url ignores a DDOS-check URL`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            responseURL = "https://example.com/cdn-cgi/l/chk_123",
        )
        assertTrue(sink.playlists.isEmpty())
        assertTrue(sink.mediaLinks.isEmpty())
    }

    @Test
    fun `handleM3u8Url skips non-GET when temp-disable-non-GET is on`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink, tempDisableNonGet = true), method = "POST")
        assertTrue(sink.playlists.isEmpty())
        assertTrue(sink.mediaLinks.isEmpty())
        assertTrue(sink.extracts.isEmpty())
    }

    @Test
    fun `a small JSON body is scanned for URLs and the direct path is skipped`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            mime = "application/json",
            body = """{"video":"https://cdn.example.com/clip.mp4","poster":"https://cdn.example.com/p.jpg"}""",
        )
        assertEquals(1, sink.jsonUrls.size)
        assertEquals(
            listOf("https://cdn.example.com/clip.mp4", "https://cdn.example.com/p.jpg"),
            sink.jsonUrls[0],
        )
        assertTrue(sink.playlists.isEmpty())
        assertTrue(sink.mediaLinks.isEmpty())
        assertTrue(sink.extracts.isEmpty())
    }

    @Test
    fun `a small JSON body on a translate host is not scanned`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            responseURL = "https://translate.googleapis.com/translate_a/single",
            mime = "application/json",
            body = """{"u":"https://cdn.example.com/clip.mp4"}""",
        )
        assertTrue(sink.jsonUrls.isEmpty())
    }

    @Test
    fun `a playlist URL becomes a playlist capture`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink), responseURL = "https://cdn.example.com/stream.m3u8", mime = "application/x-mpegurl", body = "#EXTM3U\n#EXT-X-VERSION:3")
        assertEquals(1, sink.playlists.size)
        assertEquals("https://cdn.example.com/stream.m3u8", sink.playlists[0].first)
        assertTrue(sink.mediaLinks.isEmpty())
    }

    @Test
    fun `a null body becomes a playlist capture`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink), body = null)
        assertEquals(1, sink.playlists.size)
    }

    @Test
    fun `a body of ten chars or fewer becomes a playlist capture`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink), body = "1234567890")
        assertEquals(1, sink.playlists.size)
    }

    @Test
    fun `a body starting with EXT-M3U becomes a playlist capture`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            responseURL = "https://cdn.example.com/stream",
            mime = "application/octet-stream",
            body = "#EXTM3U\n#EXTINF:10,seg.ts",
        )
        assertEquals(1, sink.playlists.size)
    }

    @Test
    fun `a standalone media file becomes a media link and an extract`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink))
        assertEquals(listOf("https://cdn.example.com/v.mp4"), sink.mediaLinks)
        assertEquals(listOf("https://cdn.example.com/v.mp4"), sink.extracts)
    }

    @Test
    fun `a ts fragment is never listed as a media link`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            requestUrl = "https://cdn.example.com/seg0.ts",
            responseURL = "https://cdn.example.com/seg0.ts",
            mime = "video/mp2t",
        )
        assertTrue(sink.mediaLinks.isEmpty())
        // The body is still extracted (the playlist muxes it later).
        assertEquals(listOf("https://cdn.example.com/seg0.ts"), sink.extracts)
    }

    @Test
    fun `a m4s fragment is never listed as a media link`() {
        val sink = RecordingSink()
        handle(
            bridge(sink = sink),
            requestUrl = "https://cdn.example.com/seg0.m4s",
            responseURL = "https://cdn.example.com/seg0.m4s",
            mime = "video/iso.segment",
        )
        assertTrue(sink.mediaLinks.isEmpty())
    }

    @Test
    fun `a POST media URL is extracted but not listed as a media link`() {
        val sink = RecordingSink()
        handle(bridge(sink = sink), method = "POST")
        assertTrue(sink.mediaLinks.isEmpty())
        assertEquals(listOf("https://cdn.example.com/v.mp4"), sink.extracts)
    }

    @Test
    fun `prepareWindowOpen returns a token and records the popup info`() {
        val recorded = mutableListOf<PopupInfo>()
        val b = bridge(onPopupPrepared = { recorded.add(it) })
        val token = b.prepareWindowOpen("https://news.example.com/", "https://popup.example.com/", "width=400", true)
        assertTrue(token.isNotBlank())
        assertEquals(1, recorded.size)
        assertEquals(token, recorded[0].token)
        assertEquals("https://news.example.com/", recorded[0].pageUrl)
        assertEquals("https://popup.example.com/", recorded[0].url)
        assertEquals("width=400", recorded[0].features)
        assertTrue(recorded[0].isTop)
        // Two calls produce different tokens.
        val token2 = b.prepareWindowOpen("https://news.example.com/", "https://popup.example.com/", "", false)
        assertNotEquals(token, token2)
    }

    @Test
    fun `clearWindowOpen forwards the token`() {
        val cleared = mutableListOf<String>()
        val b = bridge(onPopupCleared = { cleared.add(it) })
        b.clearWindowOpen("tok-123")
        assertEquals(listOf("tok-123"), cleared)
    }

    @Test
    fun `checkDDOSPage notifies once per URL and returns the verdict`() {
        val notified = mutableListOf<Pair<String, String>>()
        val b = bridge(onCloudflare = { url, title -> notified.add(url to title) })
        assertFalse(b.checkDDOSPage("https://example.com/", "T", false, "<html/>"))
        assertTrue(notified.isEmpty())
        assertTrue(b.checkDDOSPage("https://example.com/", "T", true, "<html/>"))
        assertEquals(listOf("https://example.com/" to "T"), notified)
        // A second report for the same URL returns true but does not re-notify.
        assertTrue(b.checkDDOSPage("https://example.com/", "T", true, "<html/>"))
        assertEquals(1, notified.size)
        // A different URL notifies again.
        assertTrue(b.checkDDOSPage("https://other.example.com/", "T2", true, "<html/>"))
        assertEquals(2, notified.size)
    }

    @Test
    fun `reportResourceUrls parses the JSON batch and forwards it`() {
        val reported = mutableListOf<Triple<String, List<String>, Boolean>>()
        val b = bridge(hintSink = { top, _, urls, isCss -> reported.add(Triple(top, urls, isCss)); true })
        assertTrue(
            b.reportResourceUrls(
                "https://news.example.com/", 3L,
                """["https://cdn.example.com/a.js","https://cdn.example.com/b.js"]""", false,
            ),
        )
        assertEquals(1, reported.size)
        assertEquals("https://news.example.com/", reported[0].first)
        assertEquals(listOf("https://cdn.example.com/a.js", "https://cdn.example.com/b.js"), reported[0].second)
        assertFalse(reported[0].third)
        assertFalse(b.reportResourceUrls("https://news.example.com/", 3L, "not json", false))
        assertFalse(b.reportResourceUrls("https://news.example.com/", 3L, "[]", false))
    }

    @Test
    fun `grabDownloadLink defaults to false and forwards when wired`() {
        assertFalse(bridge().grabDownloadLink("""["https://cdn.example.com/v.mp4"]""", "[0]"))
        var seen: Pair<List<String>, List<Int>>? = null
        val b = bridge(grabProvider = { urls, flags -> seen = urls to flags; true })
        assertTrue(b.grabDownloadLink("""["https://cdn.example.com/v.mp4"]""", "[3]"))
        assertEquals(listOf("https://cdn.example.com/v.mp4") to listOf(3), seen)
        assertFalse(b.grabDownloadLink("not json", "[0]"))
        assertFalse(b.grabDownloadLink("[]", "[0]"))
    }

    @Test
    fun `getGenericVideoLink and isUrlCaptured default to null and false`() {
        assertNull(bridge().getGenericVideoLink("https://example.com/v"))
        assertFalse(bridge().isUrlCaptured("https://example.com/v"))
        val b = bridge(
            genericVideoProvider = { "https://cdn.example.com/g.mp4" },
            isCapturedProvider = { true },
        )
        assertEquals("https://cdn.example.com/g.mp4", b.getGenericVideoLink("https://example.com/v"))
        assertTrue(b.isUrlCaptured("https://example.com/v"))
    }

    @Test
    fun `getAdditionalHeadersMapFromJavascriptJsonHeaders normalises JSON and returns empty braces when invalid`() {
        val b = bridge()
        assertEquals("{}", b.getAdditionalHeadersMapFromJavascriptJsonHeaders("not json"))
        assertEquals("{}", b.getAdditionalHeadersMapFromJavascriptJsonHeaders(""))
        val normalised = b.getAdditionalHeadersMapFromJavascriptJsonHeaders("""{"X-A": "1", "X-B": "2"}""")
        assertTrue(normalised.contains("X-A"))
        assertTrue(normalised.contains("X-B"))
    }

    @Test
    fun `closeBlobStream closes a registered stream once`() {
        val b = bridge()
        var closed = 0
        val stream = Closeable { closed++ }
        b.registerBlobStream("s1", stream)
        b.closeBlobStream("s1")
        assertEquals(1, closed)
        b.closeBlobStream("s1")
        assertEquals(1, closed)
        b.closeBlobStream("unknown")
        assertEquals(1, closed)
    }

    @Test
    fun `onLongPressElement forwards the report`() {
        val seen = mutableListOf<Triple<String, String, String>>()
        val b = bridge(onLongPress = { h, s, t -> seen.add(Triple(h, s, t)) })
        b.onLongPressElement("https://example.com/a", "https://example.com/i.png", "link text")
        assertEquals(listOf(Triple("https://example.com/a", "https://example.com/i.png", "link text")), seen)
    }

    @Test
    fun `hostOf extracts the host and falls back to the URL`() {
        val b = bridge()
        assertEquals("example.com", b.hostOf("https://Example.COM:8080/path?q=1"))
        assertEquals("not a url", b.hostOf("not a url"))
    }

    // ---- Spec 025 Batch F (§5 row 21): handleBannerClick ----

    @Test
    fun `handleBannerClick forwards the banner JSON to the dep`() {
        val seen = mutableListOf<String>()
        val b = bridge(onBannerClick = { seen.add(it) })
        b.handleBannerClick("""{"url":"https://example.com/offer"}""")
        assertEquals(listOf("""{"url":"https://example.com/offer"}"""), seen)
    }

    @Test
    fun `handleBannerClick forwards even a blank or malformed JSON, never throws`() {
        // The bridge forwards the raw JSON verbatim — the SNIFFER
        // (the dep) parses it and ignores a blank/malformed one.
        // The bridge's contract is only: forward + never throw.
        val seen = mutableListOf<String>()
        val b = bridge(onBannerClick = { seen.add(it) })
        b.handleBannerClick("")
        b.handleBannerClick("{not json")
        assertEquals(listOf("", "{not json"), seen)
    }

    @Test
    fun `executeOnService runs the runnable on the service executor`() {
        val b = bridge()
        val latch = java.util.concurrent.CountDownLatch(1)
        b.executeOnService(Runnable { latch.countDown() })
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    // ---- Spec 025 gap fix 2026-12-03 (F-RELAY): the relay transport ----

    @Test
    fun `relay methods are inert until a relay is bound`() {
        val b = bridge()
        assertNull(b.webResourceRelay)
        assertFalse(b.relayShouldRelay("https://api.example.com/data"))
        assertFalse(
            b.relayRegister(
                "https://api.example.com/data", "GET", "{}", "", true, "follow",
            ),
        )
        // Abort with no relay bound must not throw.
        b.relayAbort("https://api.example.com/data", "GET")
    }

    @Test
    fun `relayShouldRelay delegates to the bound relay`() {
        val b = bridge()
        b.webResourceRelay = WebResourceRelay()
        assertTrue(b.relayShouldRelay("https://api.example.com/data"))
        assertTrue(b.relayShouldRelay("http://api.example.com/data"))
        assertFalse(b.relayShouldRelay("blob:https://example.com/1"))
        assertFalse(b.relayShouldRelay("data:text/plain,hello"))
    }

    @Test
    fun `relayRegister registers a job on the bound relay`() {
        val b = bridge()
        val relay = WebResourceRelay(fetcher = { _, _ -> null })
        b.webResourceRelay = relay
        assertTrue(
            b.relayRegister(
                "https://api.example.com/data", "POST",
                """{"Authorization":"Bearer t","X-A":"1"}""",
                "{\"a\":1}", true, "follow",
            ),
        )
        assertEquals(1, relay.pendingCount())
    }

    @Test
    fun `relayRegister rejects a non-network url and an unsupported method`() {
        val b = bridge()
        val relay = WebResourceRelay(fetcher = { _, _ -> null })
        b.webResourceRelay = relay
        assertFalse(
            b.relayRegister("blob:https://example.com/1", "GET", "{}", "", true, "follow"),
        )
        assertFalse(
            b.relayRegister("https://api.example.com/data", "PATCH", "{}", "", true, "follow"),
        )
        assertEquals(0, relay.pendingCount())
    }

    @Test
    fun `relayRegister parses the headers JSON and treats an empty body as no body`() {
        val b = bridge()
        var seenJob: RelayJob? = null
        val relay = WebResourceRelay(fetcher = { job, _ ->
            seenJob = job
            null
        })
        b.webResourceRelay = relay
        assertTrue(
            b.relayRegister(
                "https://api.example.com/data", "get",
                """{"X-A":"1"}""", "", true, "follow",
            ),
        )
        // The job is pending; serve it (the fake fetcher declines)
        // to prove the registered job carries the parsed headers.
        assertEquals(1, relay.pendingCount())
        assertNull(
            relay.serve(
                object : WebResourceRequest {
                    override fun getUrl(): android.net.Uri =
                        android.net.Uri.parse("https://api.example.com/data")
                    override fun getMethod(): String = "GET"
                    override fun getRequestHeaders(): Map<String, String> = emptyMap()
                    override fun isForMainFrame(): Boolean = false
                    override fun isRedirect(): Boolean = false
                    override fun hasGesture(): Boolean = false
                },
            ),
        )
        assertEquals("GET", seenJob?.method)
        assertEquals(mapOf("X-A" to "1"), seenJob?.headers)
        assertNull(seenJob?.body)
    }

    @Test
    fun `relayAbort cancels a registered job`() {
        val b = bridge()
        val relay = WebResourceRelay(fetcher = { _, _ -> null })
        b.webResourceRelay = relay
        assertTrue(
            b.relayRegister("https://api.example.com/data", "GET", "{}", "", true, "follow"),
        )
        assertEquals(1, relay.pendingCount())
        b.relayAbort("https://api.example.com/data", "GET")
        assertEquals(0, relay.pendingCount())
    }

    @Test
    fun `getAjaxOverrideMode can carry the relay bit`() {
        val settings = FakeDomainSettings().apply { ajaxMode = 5 }
        val b = bridge(domainSettings = settings)
        assertEquals(5, b.getAjaxOverrideMode("https://example.com/"))
        assertEquals(1, bridge().getAjaxOverrideMode("https://example.com/"))
    }
}
