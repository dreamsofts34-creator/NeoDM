package com.dreamsofts.neodm.fulguris.view

import android.webkit.WebView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 021 A-03: a long-press is intercepted for the custom
 * link/image menu ONLY for link and image hit types. Every other
 * hit type — plain text, phone, email, geo, or a missing hit
 * result — falls through to the WebView's native long-press, which
 * selects the text and shows the floating action bar. The decision
 * is a pure function ([WebPageTab.shouldInterceptLongPress]) so it
 * is unit-testable without a WebView.
 */
class WebPageTabLongPressTest {

    @Test
    fun `link and image hit types are intercepted`() {
        assertTrue(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.SRC_ANCHOR_TYPE))
        assertTrue(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE))
        assertTrue(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.IMAGE_TYPE))
    }

    @Test
    fun `plain text and other hit types are not intercepted`() {
        assertFalse(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.UNKNOWN_TYPE))
        assertFalse(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.PHONE_TYPE))
        assertFalse(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.EMAIL_TYPE))
        assertFalse(WebPageTab.shouldInterceptLongPress(WebView.HitTestResult.GEO_TYPE))
        assertFalse(WebPageTab.shouldInterceptLongPress(null))
    }
}
