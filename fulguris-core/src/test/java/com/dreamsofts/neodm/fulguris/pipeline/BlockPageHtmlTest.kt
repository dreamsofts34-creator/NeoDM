package com.dreamsofts.neodm.fulguris.pipeline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 Batch B (§2 step 14): the block page names the rule and
 * the URL, and escapes them (§7.5: never a bare "blocked").
 */
@RunWith(RobolectricTestRunner::class)
class BlockPageHtmlTest {

    @Test
    fun `block page names the rule and the url`() {
        val html = BlockPageHtml.forBlocked(
            rule = "hostname-list",
            url = "https://ads.example.com/banner.js",
            blockWebsite = false,
        )
        assertTrue(html.contains("hostname-list"))
        assertTrue(html.contains("https://ads.example.com/banner.js"))
        assertTrue(html.contains("Page blocked"))
    }

    @Test
    fun `blocked site page says so`() {
        val html = BlockPageHtml.forBlocked(
            rule = "block-website",
            url = "https://blocked.example.com/",
            blockWebsite = true,
        )
        assertTrue(html.contains("Site blocked"))
        assertTrue(html.contains("block-website"))
    }

    @Test
    fun `html in the url and rule is escaped`() {
        val html = BlockPageHtml.forBlocked(
            rule = "<script>",
            url = "https://x.com/?a=1&b=<b>",
            blockWebsite = false,
        )
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("a=1&amp;b=&lt;b&gt;"))
    }

    @Test
    fun `blocked page carries the allow once and whitelist actions`() {
        val html = BlockPageHtml.forBlocked(
            rule = "||ads.example.com^",
            url = "https://ads.example.com/",
            blockWebsite = false,
        )
        assertTrue(html.contains("neodm://adblock/allow-once?u="))
        assertTrue(html.contains("neodm://adblock/whitelist?host=ads.example.com"))
        assertTrue(html.contains("Allow once"))
        assertTrue(html.contains("Always allow this site"))
    }

    @Test
    fun `blocked site page carries no ad-block actions`() {
        val html = BlockPageHtml.forBlocked(
            rule = "block-website",
            url = "https://blocked.example.com/",
            blockWebsite = true,
        )
        assertFalse(html.contains("neodm://adblock/"))
    }
}
