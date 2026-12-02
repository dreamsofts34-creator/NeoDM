package com.dreamsofts.neodm.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the filter-rule parser (spec 025 Batch C, §7):
 * one test per rule type — domain, URL pattern, regex, exception,
 * redirect, loadurl-skip, cosmetic, hosts, badfilter — plus the
 * option set (domain, third-party, resource types).
 */
class FilterRuleParserTest {

    @Test
    fun `domain rule matches the host and its subdomains`() {
        val rule = FilterRuleParser.parseLine("||doubleclick.net^") as DomainRule
        assertEquals("doubleclick.net", rule.host)
        assertFalse(rule.isException)
        assertTrue(rule.matches("https://doubleclick.net/ads.js", "https://example.com", FilterResourceType.SCRIPT, true))
        assertTrue(rule.matches("https://sub.doubleclick.net/x", "https://example.com", FilterResourceType.SCRIPT, true))
        assertFalse(rule.matches("https://notdoubleclick.net/x", "https://example.com", FilterResourceType.SCRIPT, true))
        assertFalse(rule.matches("https://doubleclick.net.evil.com/x", "https://example.com", FilterResourceType.SCRIPT, true))
    }

    @Test
    fun `URL pattern rule matches with wildcards`() {
        val rule = FilterRuleParser.parseLine("*advertisement*\$image,third-party") as UrlPatternRule
        assertTrue(rule.matches("https://cdn.example.com/advertisement.png", "https://news.example.com", FilterResourceType.IMAGE, true))
        assertFalse(rule.matches("https://cdn.example.com/advertisement.png", "https://news.example.com", FilterResourceType.SCRIPT, true))
        assertFalse(rule.matches("https://cdn.example.com/advertisement.png", "https://news.example.com", FilterResourceType.IMAGE, false))
        assertFalse(rule.matches("https://cdn.example.com/photo.png", "https://news.example.com", FilterResourceType.IMAGE, true))
    }

    @Test
    fun `regex rule matches the raw pattern`() {
        val rule = FilterRuleParser.parseLine("/ads\\/banner[0-9]+\\.js/") as RegexRule
        assertTrue(rule.matches("https://cdn.example.com/ads/banner42.js", "https://example.com", FilterResourceType.SCRIPT, true))
        assertFalse(rule.matches("https://cdn.example.com/ads/banner.js", "https://example.com", FilterResourceType.SCRIPT, true))
    }

    @Test
    fun `exception rule is flagged and matches the same way`() {
        val rule = FilterRuleParser.parseLine("@@||example.com^") as DomainRule
        assertTrue(rule.isException)
        assertTrue(rule.matches("https://example.com/x", "https://example.com", FilterResourceType.IMAGE, false))
    }

    @Test
    fun `redirect option rides on the rule`() {
        val rule = FilterRuleParser.parseLine("||ads.example.com^\$script,redirect=noopjs") as DomainRule
        assertEquals("noopjs", rule.options.redirect)
        assertTrue(rule.options.types.contains(FilterResourceType.SCRIPT))
    }

    @Test
    fun `loadurl rule carries its target`() {
        val rule = FilterRuleParser.parseLine("*://tracker.example.com/out*\$loadurl=https://example.com") as LoadUrlRule
        assertEquals("https://example.com", rule.target)
        assertTrue(rule.matches("https://tracker.example.com/out?u=1", "https://tracker.example.com/out?u=1", FilterResourceType.DOCUMENT, false))
    }

    @Test
    fun `cosmetic rule parses domains and selector`() {
        val rule = FilterRuleParser.parseLine("example.com##.ad-banner") as CosmeticRule
        assertEquals(setOf("example.com"), rule.domains)
        assertEquals(".ad-banner", rule.selector)
        assertFalse(rule.isException)
        assertTrue(rule.matches("https://example.com/", "https://example.com/", FilterResourceType.DOCUMENT, false))
        assertFalse(rule.matches("https://other.com/", "https://other.com/", FilterResourceType.DOCUMENT, false))
        val generic = FilterRuleParser.parseLine("##.ad-container") as CosmeticRule
        assertTrue(generic.domains.isEmpty())
        assertTrue(generic.matches("https://anything.com/", "https://anything.com/", FilterResourceType.DOCUMENT, false))
        val exception = FilterRuleParser.parseLine("example.com#@#.ad-banner") as CosmeticRule
        assertTrue(exception.isException)
    }

    @Test
    fun `bare hostname is a hosts rule`() {
        val rule = FilterRuleParser.parseLine("doubleclick.net") as HostsRule
        assertEquals("doubleclick.net", rule.host)
        assertTrue(rule.matches("https://doubleclick.net/x", "https://example.com", FilterResourceType.IMAGE, true))
    }

    @Test
    fun `badfilter line is a marker, never a match rule`() {
        val rule = FilterRuleParser.parseLine("||ads.example.com^\$badfilter")
        assertTrue(rule is BadFilterMarker)
        assertFalse(rule!!.matches("https://ads.example.com/x", "https://example.com", FilterResourceType.SCRIPT, true))
    }

    @Test
    fun `domain option scopes the rule to a page`() {
        val rule = FilterRuleParser.parseLine("||ads.example.com^\$domain=news.example.com") as DomainRule
        assertTrue(rule.matches("https://ads.example.com/x", "https://news.example.com", FilterResourceType.SCRIPT, true))
        assertFalse(rule.matches("https://ads.example.com/x", "https://other.com", FilterResourceType.SCRIPT, true))
    }

    @Test
    fun `comments, headers and blank lines parse to null`() {
        assertNull(FilterRuleParser.parseLine("! a comment"))
        assertNull(FilterRuleParser.parseLine("[Adblock Plus 2.0]"))
        assertNull(FilterRuleParser.parseLine(""))
        assertNull(FilterRuleParser.parseLine("   "))
    }

    @Test
    fun `scriptlet injection and procedural cosmetics are unsupported`() {
        assertNull(FilterRuleParser.parseLine("example.com#\$#abort-on-property-read"))
        assertNull(FilterRuleParser.parseLine("example.com##.ad:has(.close)"))
    }

    @Test
    fun `hostOf and matchesHost`() {
        assertEquals("example.com", hostOf("https://example.com:8080/path?q=1"))
        assertEquals("sub.example.com", hostOf("https://sub.example.com/"))
        assertNull(hostOf("not a url"))
        // Any scheme with an authority yields its host (the
        // extractor is scheme-agnostic; the pipeline only ever
        // feeds it http(s) URLs).
        assertEquals("example.com", hostOf("ftp://example.com/"))
        assertTrue(matchesHost("example.com", "sub.example.com"))
        assertFalse(matchesHost("example.com", "example.com.evil.com"))
    }

    @Test
    fun `third-party is same-base-domain aware`() {
        assertFalse(isThirdParty("https://a.example.com/x", "https://b.example.com/"))
        assertTrue(isThirdParty("https://ads.example.com/x", "https://news.other.com/"))
        assertFalse(isThirdParty("https://example.com/x", "https://example.com/"))
    }
}
