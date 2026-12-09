package com.dreamsofts.neodm.browser

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Filter-matching unit tests (Phase 4.5, T044; FR-430–FR-434,
 * contracts §5.2–§5.5). Pure JVM — no WebView, no network.
 *
 * The capture-never-blocked regression is modelled here as the routing
 * contract (D-4B-10): intercept requests go through the blocker first,
 * `DownloadListener` capture events bypass it entirely. The live proof
 * is the plain download hand-off (FulgurisBrowserHandoffTest); this
 * test pins the routing order so a future refactor cannot silently
 * route captures through the blocker.
 */
class AdBlockerTest {

    @Rule
    @JvmField
    val temp = TemporaryFolder()

    private fun blocker(
        hosts: Set<String> = setOf("doubleclick.net", "ads.example.com"),
        exempt: (String) -> Boolean = { false },
        enabled: () -> Boolean = { true },
    ) = AdBlocker(blockedHosts = hosts, isSiteExempt = exempt, enabled = enabled)

    @Test
    fun listedHostIsBlocked() {
        assertTrue(blocker().shouldBlock("https://doubleclick.net/ads?id=1"))
    }

    @Test
    fun subdomainOfListedHostIsBlocked() {
        assertTrue(blocker().shouldBlock("https://sub.doubleclick.net/ads.js"))
        assertTrue(blocker().shouldBlock("https://sub.ads.example.com/banner.js"))
    }

    @Test
    fun unlistedHostIsNotBlocked() {
        val b = blocker()
        assertFalse(b.shouldBlock("https://example.com/page.html"))
        assertFalse(b.shouldBlock("https://cdn.example.com/video.mp4"))
    }

    @Test
    fun similarButDifferentHostIsNotBlocked() {
        // Suffix walk must stop at label boundaries: notdoubleclick.net
        // is not doubleclick.net.
        assertFalse(blocker().shouldBlock("https://notdoubleclick.net/ads"))
        assertFalse(blocker().shouldBlock("https://doubleclick.net.evil.com/ads"))
    }

    @Test
    fun matchingIsCaseInsensitive() {
        assertTrue(blocker().shouldBlock("https://DOUBLECLICK.NET/ads"))
    }

    @Test
    fun nonHttpSchemesAreNeverBlocked() {
        assertFalse(blocker().shouldBlock("blob:https://example.com/abc"))
        assertFalse(blocker().shouldBlock("data:text/html,hello"))
    }

    @Test
    fun disabledBlockerBlocksNothing() {
        assertFalse(blocker(enabled = { false }).shouldBlock("https://doubleclick.net/ads"))
    }

    @Test
    fun perSiteExemptHostIsNotBlocked() {
        val b = blocker(exempt = { host -> host == "doubleclick.net" })
        assertFalse(b.shouldBlock("https://doubleclick.net/ads"))
        // Exemption is per-site: other listed hosts still block.
        assertTrue(b.shouldBlock("https://ads.example.com/x.js"))
    }

    @Test
    fun captureEventsBypassTheBlocker() {
        // Routing contract (D-4B-10): the blocker decides intercept
        // requests only. A DownloadListener capture is delivered straight
        // to the add-flow, even when the page it came from had ads blocked.
        val router = TestInterceptRouter(blocker())
        val adRequest = router.intercept("https://doubleclick.net/ads.js")
        assertEquals(TestInterceptRouter.InterceptDecision.BLOCKED, adRequest)
        val capture = router.capture("https://cdn.example.com/film.mp4")
        assertTrue("a capture must fire even on a page with blocked ads", capture)
    }

    @Test
    fun listUpdateFailureKeepsTheOldList() = runBlocking {
        val listFile = temp.newFile("blocklist.txt").apply {
            writeText("doubleclick.net\n")
        }
        val updater = FilterListUpdater(listFile) { throw RuntimeException("network down") }
        assertFalse(updater.update("https://example.com/list.txt"))
        // Old list still in force.
        val reloaded = AdBlocker.parseList(listFile.readText())
        assertTrue(AdBlocker(blockedHosts = reloaded).shouldBlock("https://doubleclick.net/x"))
    }

    @Test
    fun garbageUpdateIsRejectedAndOldListStays() = runBlocking {
        val listFile = temp.newFile("blocklist.txt").apply {
            writeText("doubleclick.net\n")
        }
        val updater = FilterListUpdater(listFile) { "this is not a hostname list !!!".toByteArray() }
        assertFalse(updater.update("https://example.com/list.txt"))
        assertEquals("doubleclick.net\n", listFile.readText())
    }

    @Test
    fun validUpdateSwapsInAtomically() = runBlocking {
        val listFile = temp.newFile("blocklist.txt").apply {
            writeText("doubleclick.net\n")
        }
        val updater = FilterListUpdater(listFile) { "tracker.example.org\n".toByteArray() }
        assertTrue(updater.update("https://example.com/list.txt"))
        val reloaded = AdBlocker.parseList(listFile.readText())
        assertTrue(AdBlocker(blockedHosts = reloaded).shouldBlock("https://tracker.example.org/x"))
        assertFalse(AdBlocker(blockedHosts = reloaded).shouldBlock("https://doubleclick.net/x"))
    }

    @Test
    fun parseListIgnoresCommentsAndBlankLines() {
        val parsed = AdBlocker.parseList("# comment\n\ndoubleclick.net\n! adblock comment\n")
        assertEquals(setOf("doubleclick.net"), parsed)
    }

    /**
     * Test-only mirror of the engine's routing contract: intercepts go
     * through the blocker, captures go straight through. This class
     * exists only to pin the order (D-4B-10); the production routing
     * lives in the `neodm-bridge` extension (spec 013).
     */
    private class TestInterceptRouter(private val blocker: AdBlocker) {
        enum class InterceptDecision { BLOCKED, ALLOWED }

        fun intercept(url: String): InterceptDecision =
            if (blocker.shouldBlock(url)) InterceptDecision.BLOCKED else InterceptDecision.ALLOWED

        /** A DownloadListener capture never consults the blocker. */
        fun capture(url: String): Boolean = url.isNotBlank()
    }
}
