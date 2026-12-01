package com.dreamsofts.neodm.fulguris.browser

import android.graphics.Bitmap
import com.dreamsofts.neodm.fulguris.browser.TabModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the forked tab model (spec 019): the bundle
 * round-trip session save/load relies on.
 */
@RunWith(RobolectricTestRunner::class)
class TabModelTest {

    @Test
    fun `bundle round trip preserves fields`() {
        val favicon = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val model = TabModel(
            url = "https://example.com",
            title = "Example",
            desktopMode = true,
            darkMode = false,
            favicon = favicon,
            searchQuery = "query",
            searchActive = true,
            webView = null
        )
        val restored = TabModelFromBundle(model.toBundle(), favicon)
        assertEquals("https://example.com", restored.url)
        assertEquals("Example", restored.title)
        assertTrue(restored.desktopMode)
        assertFalse(restored.darkMode)
        assertEquals("query", restored.searchQuery)
        assertTrue(restored.searchActive)
    }

    @Test
    fun `bundle round trip with defaults`() {
        val favicon = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val model = TabModel(
            url = "fulguris://home",
            title = "New tab",
            desktopMode = false,
            darkMode = false,
            favicon = favicon,
            searchQuery = "",
            searchActive = false,
            webView = null
        )
        val restored = TabModelFromBundle(model.toBundle(), favicon)
        assertEquals("fulguris://home", restored.url)
        assertEquals("New tab", restored.title)
        assertFalse(restored.desktopMode)
        assertFalse(restored.searchActive)
    }
}
