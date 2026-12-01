package com.dreamsofts.neodm.fulguris.favicon

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the forked favicon model (spec 019): the memory +
 * disk cache the NTP shortcuts and the tab switcher read from, and
 * the letter fallback for unknown URLs.
 */
@RunWith(RobolectricTestRunner::class)
class FaviconModelTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
    }

    /**
     * A model with the letter-tile colours supplied directly.
     * Robolectric 4.18 cannot see this library module's resources
     * under AGP 9.5 (no merged manifest / resource APK is handed to
     * it), so the colours come from the values in res/values/colors.xml
     * instead of a resource lookup. Production loads the same values
     * from resources.
     */
    private fun model(): FaviconModel = FaviconModel(app).apply {
        bookmarkColors = intArrayOf(
            0xFF2196F3.toInt(), // bookmark_default_blue
            0xFF4CAF50.toInt(), // bookmark_default_green
            0xFFEF5350.toInt(), // bookmark_default_red
            0xFFFF9800.toInt()  // bookmark_default_orange
        )
    }

    @Test
    fun `unknown URL falls back to a letter bitmap`() = runTest {
        val model = model()
        val bitmap = model.faviconForUrl("https://example.com", "Example", false)
        assertNotNull(bitmap)
        assertTrue(bitmap.width > 0)
        assertTrue(bitmap.height > 0)
        assertEquals(bitmap.width, bitmap.height)
    }

    @Test
    fun `default letter bitmap is square and non-empty`() {
        val model = model()
        val bitmap = model.createDefaultBitmapForTitle("Example")
        assertTrue(bitmap.width > 0)
        assertEquals(bitmap.width, bitmap.height)
    }

    @Test
    fun `cached favicon is returned for its URL`() = runTest {
        val model = model()
        val icon = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        icon.eraseColor(Color.RED)
        model.cacheFaviconForUrl(icon, "https://example.com/page").join()

        val back = model.faviconForUrl("https://example.com/page", "Example", false)
        // pad() adds a border; the centre keeps the cached colour.
        assertEquals(Color.RED, back.getPixel(back.width / 2, back.height / 2))
    }

    @Test
    fun `dark variant falls back to the light variant`() = runTest {
        val model = model()
        val icon = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        icon.eraseColor(Color.BLUE)
        model.cacheFaviconForUrl(icon, "https://example.com/page").join()

        val back = model.faviconForUrl("https://example.com/page", "Example", true)
        assertEquals(Color.BLUE, back.getPixel(back.width / 2, back.height / 2))
    }
}
