package com.dreamsofts.neodm.fulguris.adblock

import android.webkit.WebResourceResponse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Gap fix 2026-12-03 (B4): the step-3 surrogate / redirect factory
 * (1DM's static `i.m70` check). Every decoded filename answers
 * with its neutered placeholder; anything else passes through.
 *
 * Runs under Robolectric: the assertions read the shadowed
 * [WebResourceResponse] fields.
 */
@RunWith(RobolectricTestRunner::class)
class SurrogateResponsesTest {

    private fun body(response: WebResourceResponse): String =
        response.data.readBytes().toString(Charsets.UTF_8)

    private fun bytes(response: WebResourceResponse): ByteArray =
        response.data.readBytes()

    @Test
    fun `every decoded filename resolves to a 200 surrogate with a CORS header`() {
        assertEquals(30, SurrogateResponses.filenames.size)
        for (filename in SurrogateResponses.filenames) {
            val response = SurrogateResponses.responseFor("https://cdn.example.com/js/$filename")
            assertNotNull("no surrogate for $filename", response)
            assertEquals(200, response!!.statusCode)
            assertEquals("*", response.responseHeaders["Access-Control-Allow-Origin"])
            assertTrue(response.mimeType.isNotBlank())
        }
    }

    @Test
    fun `analytics stubs define the globals the page expects`() {
        // Each response body is a one-shot stream: read once, assert on the string.
        val ga = SurrogateResponses.responseFor("https://example.com/google-analytics_analytics.js")!!
        assertEquals("application/javascript", ga.mimeType)
        val gaBody = body(ga)
        assertTrue(gaBody.contains("window.ga"))
        assertTrue(gaBody.contains("GoogleAnalyticsObject"))

        val gtm = SurrogateResponses.responseFor("https://example.com/googletagmanager_gtm.js")!!
        val gtmBody = body(gtm)
        assertTrue(gtmBody.contains("window.dataLayer"))
        assertTrue(gtmBody.contains("window.gtag"))

        val cx = SurrogateResponses.responseFor("https://example.com/google-analytics_cx_api.js")!!
        assertEquals(gaBody, body(cx))
        val linkid = SurrogateResponses.responseFor("https://example.com/google-analytics_inpage_linkid.js")!!
        assertEquals(gaBody, body(linkid))
    }

    @Test
    fun `defuser stubs define their globals`() {
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/noeval.js")!!).contains("window.eval"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/noeval-silent.js")!!).contains("window.eval"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/nobab.js")!!).contains("window.bab"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/nofab.js")!!).contains("window.FuckAdBlock"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/popads.js")!!).contains("window.PopAds"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/popads-dummy.js")!!).contains("window.PopAds"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/chartbeat.js")!!).contains("_sf_async_config"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/outbrain-widget.js")!!).contains("window.OUTBRAIN"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/addthis_widget.js")!!).contains("window.addthis"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/scorecardresearch_beacon.js")!!).contains("window.COMSCORE"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/amazon_apstag.js")!!).contains("window.apstag"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/amazon_ads.js")!!).contains("window.apstag"))
        assertTrue(body(SurrogateResponses.responseFor("https://example.com/doubleclick_instream_ad_status.js")!!).contains("window.googletag"))
    }

    @Test
    fun `stub-less tracker scripts answer with empty javascript`() {
        for (filename in listOf("hd-main.js", "monkeybroker.js", "ampproject_v0.js", "ligatus_angular-tag.js", "html-load.js", "google-ima.js")) {
            val response = SurrogateResponses.responseFor("https://example.com/$filename")!!
            assertEquals("application/javascript", response.mimeType)
            assertEquals(0, bytes(response).size)
        }
    }

    @Test
    fun `image surrogates carry the catalog bytes`() {
        val gif = SurrogateResponses.responseFor("https://example.com/1x1.gif")!!
        assertEquals("image/gif", gif.mimeType)
        val gifBytes = bytes(gif)
        assertEquals("GIF89a", gifBytes.copyOfRange(0, 6).toString(Charsets.US_ASCII))
        assertEquals(43, gifBytes.size)

        val png32 = SurrogateResponses.responseFor("https://example.com/32x32.png")!!
        assertEquals("image/png", png32.mimeType)
        assertArrayEquals(
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            bytes(png32).copyOfRange(0, 8),
        )

        val png2 = SurrogateResponses.responseFor("https://example.com/2x2.png")!!
        assertEquals("image/png", png2.mimeType)
        assertArrayEquals(
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            bytes(png2).copyOfRange(0, 8),
        )
    }

    @Test
    fun `media surrogates are empty with the right MIME`() {
        val mp3 = SurrogateResponses.responseFor("https://example.com/noop-0.5s.mp3")!!
        assertEquals("audio/mp3", mp3.mimeType)
        assertEquals(0, bytes(mp3).size)
        val mp3short = SurrogateResponses.responseFor("https://example.com/noop-0.1s.mp3")!!
        assertEquals("audio/mp3", mp3short.mimeType)
        assertEquals(0, bytes(mp3short).size)
        val mp4 = SurrogateResponses.responseFor("https://example.com/noop-1s.mp4")!!
        assertEquals("video/mp4", mp4.mimeType)
        assertEquals(0, bytes(mp4).size)
    }

    @Test
    fun `click2load answers with the placeholder page`() {
        val response = SurrogateResponses.responseFor("https://example.com/click2load.html")!!
        assertEquals("text/html", response.mimeType)
        assertTrue(body(response).contains("Load content"))
    }

    @Test
    fun `query fragment and case do not hide a known filename`() {
        assertNotNull(
            SurrogateResponses.responseFor("https://cdn.example.com/js/google-analytics_analytics.js?v=1#frag"),
        )
        assertNotNull(SurrogateResponses.responseFor("https://example.com/GOOGLE-ANALYTICS_ANALYTICS.JS"))
        assertNotNull(SurrogateResponses.responseFor("https://example.com/1X1.GIF"))
    }

    @Test
    fun `normal urls pass through untouched`() {
        assertNull(SurrogateResponses.responseFor("https://example.com/app.js"))
        assertNull(SurrogateResponses.responseFor("https://example.com/main.css"))
        assertNull(SurrogateResponses.responseFor("https://example.com/logo.png"))
        assertNull(SurrogateResponses.responseFor("https://example.com/"))
        assertNull(SurrogateResponses.responseFor("https://example.com"))
        // A known name as a substring is NOT a match — only the exact last segment.
        assertNull(SurrogateResponses.responseFor("https://example.com/my-google-analytics_analytics.js"))
        assertNull(SurrogateResponses.responseFor("https://example.com/google-analytics_analytics.js.bak"))
        assertNull(SurrogateResponses.responseFor("https://example.com/google-analytics.js"))
        assertNull(SurrogateResponses.responseFor("https://example.com/js/google-analytics_analytics.js/child"))
    }

    @Test
    fun `filenameOf strips query fragment and lowercases`() {
        assertEquals("google-analytics_analytics.js", SurrogateResponses.filenameOf("https://cdn.example.com/a/b/google-analytics_analytics.js?x=1#y"))
        assertEquals("1x1.gif", SurrogateResponses.filenameOf("https://example.com/1X1.GIF"))
        assertEquals("", SurrogateResponses.filenameOf("https://example.com/"))
        assertEquals("example.com", SurrogateResponses.filenameOf("https://example.com"))
    }

    @Test
    fun `catalogNameFor names the mirrored catalog resource`() {
        assertEquals("google-analytics", SurrogateResponses.catalogNameFor("https://example.com/google-analytics_analytics.js"))
        assertEquals("noop-1x1.gif", SurrogateResponses.catalogNameFor("https://example.com/1x1.gif"))
        assertEquals("noopjs", SurrogateResponses.catalogNameFor("https://example.com/hd-main.js"))
        assertNull(SurrogateResponses.catalogNameFor("https://example.com/app.js"))
    }
}
