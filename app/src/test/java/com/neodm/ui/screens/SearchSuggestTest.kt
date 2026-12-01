package com.neodm.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Network search suggestions (spec 021 B-10): every engine's
 * endpoint answers the OpenSearch shape `["query", ["s1", …]]`,
 * so one parser covers all five. The network fetch itself is not
 * unit-tested (it yields an empty list on any failure by
 * construction); only the endpoint mapping and the parser are
 * pinned here. Runs under Robolectric: the parser uses Android's
 * `org.json`, which is a stub on the plain JVM (every call throws,
 * so every input would parse to an empty list).
 */
@RunWith(RobolectricTestRunner::class)
class SearchSuggestTest {

    @Test
    fun `each engine maps to its own suggest endpoint`() {
        assertEquals(
            "https://suggestqueries.google.com/complete/search?client=chrome&q=harry",
            SearchSuggest.suggestUrl("google", "harry"),
        )
        assertEquals(
            "https://duckduckgo.com/ac/?q=harry&type=list",
            SearchSuggest.suggestUrl("duckduckgo", "harry"),
        )
        assertEquals(
            "https://duckduckgo.com/ac/?q=harry&type=list",
            SearchSuggest.suggestUrl("duck", "harry"),
        )
        assertEquals(
            "https://api.bing.com/osjson.aspx?query=harry&mkt=en-US",
            SearchSuggest.suggestUrl("bing", "harry"),
        )
        assertEquals(
            "https://search.brave.com/api/suggest?q=harry",
            SearchSuggest.suggestUrl("brave", "harry"),
        )
        assertEquals(
            "https://ac.ecosia.org/autocomplete?q=harry&type=list",
            SearchSuggest.suggestUrl("ecosia", "harry"),
        )
        assertNull(SearchSuggest.suggestUrl("yahoo", "harry"))
        assertNull(SearchSuggest.suggestUrl("", "harry"))
    }

    @Test
    fun `queries are url-encoded in the endpoint`() {
        val url = SearchSuggest.suggestUrl("bing", "harry potter & co")!!
        assertTrue(url.contains("harry+potter+%26+co"))
    }

    @Test
    fun `valid response yields the completions in order`() {
        val json = """["harry", ["harry potter", "harryflix", "harry styles"], [], {}]"""
        assertEquals(
            listOf("harry potter", "harryflix", "harry styles"),
            SearchSuggest.parseResponse(json),
        )
    }

    @Test
    fun `empty completions yield an empty list`() {
        assertEquals(emptyList<String>(), SearchSuggest.parseResponse("""["zzz", []]"""))
    }

    @Test
    fun `blank items are dropped`() {
        assertEquals(
            listOf("harry potter"),
            SearchSuggest.parseResponse("""["harry", ["harry potter", "  ", ""]]"""),
        )
    }

    @Test
    fun `brave api object shape is tolerated`() {
        val json = """{"type": "suggest", "results": [{"query": "hello world"}, {"query": "hello kitty"}]}"""
        assertEquals(listOf("hello world", "hello kitty"), SearchSuggest.parseResponse(json))
    }

    @Test
    fun `malformed JSON yields an empty list, never a crash`() {
        assertEquals(emptyList<String>(), SearchSuggest.parseResponse("not json at all"))
        assertEquals(emptyList<String>(), SearchSuggest.parseResponse(""))
        assertEquals(emptyList<String>(), SearchSuggest.parseResponse("""{"q": "harry"}"""))
        assertEquals(emptyList<String>(), SearchSuggest.parseResponse("""["harry"]"""))
    }
}
