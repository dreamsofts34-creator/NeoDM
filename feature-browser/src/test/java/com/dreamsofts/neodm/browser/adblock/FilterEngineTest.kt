package com.dreamsofts.neodm.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the three-engine model (spec 025 Batch C, §7):
 * block / allow / exception / important / redirect / loadurl /
 * cosmetics / hint, the page-state LRU bounds (4 states per tab, 64
 * tabs), and the generation rule (a request during a recompile uses
 * the old generation).
 */
class FilterEngineTest {

    private fun engineWith(
        base: String = "||ads.example.com^\n||doubleclick.net^\n",
        manual: String = "",
        temp: String = "",
    ): FilterEngine {
        val engine = FilterEngine()
        engine.baseStore.compileNow(listOf("base" to base))
        if (manual.isNotEmpty()) engine.manualStore.compileNow(listOf("manual" to manual))
        if (temp.isNotEmpty()) engine.tempStore.compileNow(listOf("temp" to temp))
        return engine
    }

    private fun request(
        url: String,
        pageUrl: String = "https://news.example.com/",
        type: FilterResourceType = FilterResourceType.SCRIPT,
    ) = FilterRequest(url = url, pageUrl = pageUrl, type = type)

    @Test
    fun `base domain rule blocks`() {
        val engine = engineWith()
        val decision = engine.decide(request("https://ads.example.com/banner.js"))
        assertTrue(decision is FilterDecision.Blocked)
        assertEquals("||ads.example.com^", (decision as FilterDecision.Blocked).rule.sourceText)
    }

    @Test
    fun `unlisted URL is allowed`() {
        val engine = engineWith()
        assertTrue(engine.decide(request("https://cdn.example.com/app.js")) is FilterDecision.Allowed)
    }

    @Test
    fun `exception in any engine allows`() {
        val engine = engineWith(base = "||ads.example.com^\n@@||ads.example.com^\n")
        assertTrue(engine.decide(request("https://ads.example.com/x.js")) is FilterDecision.Allowed)
    }

    @Test
    fun `important block beats an exception`() {
        val engine = engineWith(base = "||ads.example.com^\$important\n@@||ads.example.com^\n")
        assertTrue(engine.decide(request("https://ads.example.com/x.js")) is FilterDecision.Blocked)
    }

    @Test
    fun `temp engine wins over base`() {
        val engine = engineWith(
            base = "||ads.example.com^\n",
            temp = "@@||ads.example.com^\n",
        )
        assertTrue(engine.decide(request("https://ads.example.com/x.js")) is FilterDecision.Allowed)
    }

    @Test
    fun `badfilter disables its twin`() {
        val engine = engineWith(base = "||ads.example.com^\n||ads.example.com^\$badfilter\n")
        assertTrue(engine.decide(request("https://ads.example.com/x.js")) is FilterDecision.Allowed)
        assertTrue(engine.badFilters.contains("||ads.example.com^\$badfilter"))
    }

    @Test
    fun `redirect rule answers with the catalog resource`() {
        val engine = engineWith(base = "||ads.example.com^\$script,redirect=noopjs\n")
        val decision = engine.decide(request("https://ads.example.com/x.js"))
        assertTrue(decision is FilterDecision.Redirect)
        assertEquals("noopjs", (decision as FilterDecision.Redirect).resourceName)
    }

    @Test
    fun `loadurl target resolves for main-frame navigations`() {
        val engine = engineWith(base = "*://tracker.example.com/out*\$loadurl=https://example.com\n")
        assertEquals(
            "https://example.com",
            engine.getUrlSkipTarget("https://tracker.example.com/out?u=1", "https://tracker.example.com/out?u=1"),
        )
        assertNull(engine.getUrlSkipTarget("https://example.com/", "https://example.com/"))
    }

    @Test
    fun `cosmetics combine generic and page rules minus exceptions`() {
        val engine = engineWith(base = "##.ad-container\nexample.com##.ad-banner\nexample.com#@#.ad-container\n")
        val selectors = engine.getCosmeticsFilters("https://example.com/")
        assertTrue(selectors.contains(".ad-banner"))
        assertFalse(selectors.contains(".ad-container"))
        val other = engine.getCosmeticsFilters("https://other.com/")
        assertTrue(other.contains(".ad-container"))
        assertFalse(other.contains(".ad-banner"))
    }

    @Test
    fun `hint comes from a typed rule`() {
        val engine = engineWith(base = "||ads.example.com^\$script\n")
        assertEquals(
            FilterResourceType.SCRIPT,
            engine.hintFor("https://ads.example.com/x.js", "https://news.example.com/"),
        )
        assertNull(engine.hintFor("https://cdn.example.com/x.js", "https://news.example.com/"))
    }

    @Test
    fun `hosts set blocks and the toggle disables it`() {
        val engine = engineWith(base = "tracker.example.org\n")
        assertTrue(engine.decide(request("https://tracker.example.org/x", type = FilterResourceType.IMAGE)) is FilterDecision.Blocked)
        engine.useHostsToBlock = false
        assertTrue(engine.decide(request("https://tracker.example.org/x", type = FilterResourceType.IMAGE)) is FilterDecision.Allowed)
    }

    @Test
    fun `whitelist exempts a host`() {
        val engine = engineWith()
        engine.whitelist = setOf("news.example.com")
        assertTrue(engine.isWhitelisted("https://news.example.com/article"))
        assertFalse(engine.isWhitelisted("https://other.com/"))
    }

    @Test
    fun `page state counts blocks and caps at 4 states per tab`() {
        val engine = engineWith()
        repeat(6) { engine.newPageState("tab-1") }
        engine.noteBlocked("tab-1", "||ads.example.com^")
        engine.noteBlocked("tab-1", "||doubleclick.net^")
        val state = engine.currentPageState("tab-1")
        assertNotNull(state)
        assertEquals(2, state!!.blockedCount)
        assertEquals(listOf("||ads.example.com^", "||doubleclick.net^"), state.blockedRules)
        engine.clearPageState("tab-1")
        assertNull(engine.currentPageState("tab-1"))
    }

    @Test
    fun `page state LRU caps at 64 tabs`() {
        val engine = engineWith()
        for (i in 0 until 70) {
            engine.newPageState("tab-$i")
            engine.noteBlocked("tab-$i", "||ads.example.com^")
        }
        // The oldest tabs were evicted; the newest still have state.
        assertNull(engine.currentPageState("tab-0"))
        assertNotNull(engine.currentPageState("tab-69"))
    }

    @Test
    fun `request during recompile uses the old generation`() {
        val engine = engineWith(base = "||old.example.com^\n")
        val before = engine.completedBaseGeneration
        // Start an async recompile with a new list; the current
        // generation must still be the old one until it completes.
        engine.baseStore.compileAsync(listOf("base" to "||new.example.com^\n"))
        assertEquals(before, engine.completedBaseGeneration)
        assertTrue(engine.decide(request("https://old.example.com/x.js")) is FilterDecision.Blocked)
        // Wait for the compile to finish (single-thread executor, fast).
        val deadline = System.currentTimeMillis() + 5_000
        while (engine.completedBaseGeneration == before && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(engine.completedBaseGeneration > before)
        assertTrue(engine.decide(request("https://new.example.com/x.js")) is FilterDecision.Blocked)
        assertTrue(engine.decide(request("https://old.example.com/x.js")) is FilterDecision.Allowed)
    }
}
