package com.dreamsofts.neodm.neo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "Back to safety" strand rule (spec 023 B-02): a tab is
 * stranded when it never committed a URL (blank / about:blank —
 * a new tab whose load died on the SSL error) AND has no back
 * history to return to. A tab with a committed URL, or one that
 * can go back to its previous page, is never stranded: cancelling
 * leaves that page.
 */
class SslStrandTest {

    @Test
    fun `blank url without history is stranded`() {
        assertTrue(isStrandedSslTab("", canGoBack = false))
        assertTrue(isStrandedSslTab(null, canGoBack = false))
        assertTrue(isStrandedSslTab("about:blank", canGoBack = false))
    }

    @Test
    fun `a committed url is never stranded`() {
        assertFalse(isStrandedSslTab("https://rushloiters.qpon/", canGoBack = false))
        assertFalse(isStrandedSslTab("https://example.com/", canGoBack = true))
    }

    @Test
    fun `back history saves a blank tab`() {
        assertFalse(isStrandedSslTab("", canGoBack = true))
        assertFalse(isStrandedSslTab("about:blank", canGoBack = true))
    }
}
