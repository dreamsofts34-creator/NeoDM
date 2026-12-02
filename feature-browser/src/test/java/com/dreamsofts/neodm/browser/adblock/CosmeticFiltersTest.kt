package com.dreamsofts.neodm.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the cosmetic filters (spec 025 Batch C, §7): the
 * versioned cache, the async resolution, the injector JS, and the
 * reset paths.
 */
class CosmeticFiltersTest {

    private fun cosmetics(): CosmeticFilters {
        val engine = FilterEngine()
        engine.baseStore.compileNow(
            listOf("base" to "##.ad-container\nexample.com##.ad-banner\nexample.com#@#.ad-container\n"),
        )
        return CosmeticFilters(engine)
    }

    @Test
    fun `selectors resolve per page`() {
        val c = cosmetics()
        assertEquals(listOf(".ad-banner"), c.getCosmeticsFilters("https://example.com/"))
        assertEquals(listOf(".ad-container"), c.getCosmeticsFilters("https://other.com/"))
    }

    @Test
    fun `version is set once a generation completes`() {
        val c = cosmetics()
        // The version is set lazily, on the first resolution (not
        // at construction): resolving first, then the completed
        // version is set and equals the current version.
        c.getCosmeticsFilters("https://example.com/")
        assertTrue(c.getCompletedCosmeticEngineLoadVersion() >= 0)
        assertEquals(c.version, c.getCompletedCosmeticEngineLoadVersion())
    }

    @Test
    fun `injector JS hides the selectors and is null when there are none`() {
        val c = cosmetics()
        val js = c.cosmeticJs("https://example.com/")
        assertTrue(js != null)
        assertTrue(js!!.contains(".ad-banner"))
        assertTrue(js.contains("neodm-cosmetics"))
        assertTrue(js.contains("display:none!important"))
        // No rules at all → no injection.
        val empty = CosmeticFilters(FilterEngine())
        assertNull(empty.cosmeticJs("https://example.com/"))
    }

    @Test
    fun `reset drops the cache and bumps the version`() {
        val c = cosmetics()
        val before = c.version
        c.getCosmeticsFilters("https://example.com/")
        c.resetCosmeticFiltersInfo()
        assertTrue(c.version > before)
        assertEquals(listOf(".ad-banner"), c.getCosmeticsFilters("https://example.com/"))
        c.resetCosmeticFiltersInfoForStartedUrl("https://example.com/")
        assertEquals(listOf(".ad-banner"), c.getCosmeticsFilters("https://example.com/"))
    }

    @Test
    fun `apply calls the injector with the page JS`() {
        val c = cosmetics()
        var injected: String? = null
        c.applyCosmeticFilters("https://example.com/") { js -> injected = js }
        assertTrue(injected != null)
        assertTrue(injected!!.contains(".ad-banner"))
        val empty = CosmeticFilters(FilterEngine())
        injected = "untouched"
        empty.applyCosmeticFilters("https://example.com/") { js -> injected = js }
        assertEquals("untouched", injected)
    }

    @Test
    fun `async resolution calls back with the selectors`() {
        val c = cosmetics()
        var result: List<String>? = null
        c.resolveCosmeticFiltersInfoAsync("https://example.com/") { result = it }
        val deadline = System.currentTimeMillis() + 5_000
        while (result == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(listOf(".ad-banner"), result)
        assertFalse(c.getCosmeticsFilters("https://example.com/").isEmpty())
    }
}
