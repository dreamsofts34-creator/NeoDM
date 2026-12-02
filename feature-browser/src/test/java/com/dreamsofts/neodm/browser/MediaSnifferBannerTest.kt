package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Banner-click tests (spec 025 Batch F, §5 row 21).
 *
 * Robolectric: `handleBannerClick` parses JSON through `org.json`
 * (an Android-framework class, stubbed in plain JVM tests), so
 * these tests run under Robolectric like the JsBridge tests.
 */
@RunWith(RobolectricTestRunner::class)
class MediaSnifferBannerTest {

    private val sniffer = MediaSniffer()

    @Test
    fun bannerClickWithUrlOpensIt() {
        var opened: String? = null
        val ok = sniffer.handleBannerClick("""{"url":"https://example.com/offer"}""") { opened = it }
        assertTrue(ok)
        assertEquals("https://example.com/offer", opened)
    }

    @Test
    fun bannerClickWithHrefOpensIt() {
        var opened: String? = null
        val ok = sniffer.handleBannerClick("""{"href":"https://example.com/offer"}""") { opened = it }
        assertTrue(ok)
        assertEquals("https://example.com/offer", opened)
    }

    @Test
    fun bannerClickWithLinkOpensIt() {
        var opened: String? = null
        val ok = sniffer.handleBannerClick("""{"link":"https://example.com/offer"}""") { opened = it }
        assertTrue(ok)
        assertEquals("https://example.com/offer", opened)
    }

    @Test
    fun bannerClickWithNoUrlReturnsFalse() {
        var opened: String? = null
        assertFalse(sniffer.handleBannerClick("""{"title":"No link here"}""") { opened = it })
        assertEquals(null, opened)
    }

    @Test
    fun bannerClickWithMalformedJsonReturnsFalse() {
        var opened: String? = null
        assertFalse(sniffer.handleBannerClick("{not json") { opened = it })
        assertEquals(null, opened)
    }

    @Test
    fun bannerClickWithBlankUrlReturnsFalse() {
        var opened: String? = null
        assertFalse(sniffer.handleBannerClick("""{"url":"  "}""") { opened = it })
        assertEquals(null, opened)
    }
}
