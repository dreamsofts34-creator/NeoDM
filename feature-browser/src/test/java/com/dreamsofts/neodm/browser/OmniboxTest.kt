package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suggestion-ranking unit tests (Phase 4.6, T057; FR-435, contracts §6.1).
 * Pure JVM — ranking is a pure function over in-memory entries; the
 * indexed, paged Room queries live behind the provider lambda (lane
 * 4A's `browser.db` DAOs).
 */
class OmniboxTest {

    private val history = listOf(
        HistoryEntry("https://news.example.com/today", "Today's News", visitCount = 12, lastVisitedAt = 900),
        HistoryEntry("https://example.com/neo-download-manager", "Neo Download Manager", visitCount = 3, lastVisitedAt = 800),
        HistoryEntry("https://other.org/neo", "Neo — other", visitCount = 1, lastVisitedAt = 100),
    )
    private val bookmarks = listOf(
        BookmarkEntry("https://example.com/neo-manual", "Neo Manual"),
    )

    @Test
    fun prefixMatchRanksAboveSubstringMatch() {
        val ranked = rankSuggestions("neo", history, bookmarks, limit = 10)
        assertEquals("https://example.com/neo-download-manager", ranked[0].url)
    }

    @Test
    fun bookmarksAreIncluded() {
        val ranked = rankSuggestions("neo", history, bookmarks, limit = 10)
        assertTrue(ranked.any { it.url == "https://example.com/neo-manual" })
    }

    @Test
    fun nonMatchingEntriesAreExcluded() {
        val ranked = rankSuggestions("zzz", history, bookmarks, limit = 10)
        assertTrue(ranked.isEmpty())
    }

    @Test
    fun resultsArePaged() {
        val page1 = rankSuggestions("neo", history, bookmarks, limit = 2, offset = 0)
        val page2 = rankSuggestions("neo", history, bookmarks, limit = 2, offset = 2)
        assertEquals(2, page1.size)
        assertTrue(page2.isNotEmpty())
        assertTrue(page1.none { p1 -> page2.any { p2 -> p1.url == p2.url } })
    }

    @Test
    fun emptyQueryReturnsNothing() {
        assertTrue(rankSuggestions("", history, bookmarks, limit = 10).isEmpty())
        assertTrue(rankSuggestions("   ", history, bookmarks, limit = 10).isEmpty())
    }

    @Test
    fun suggestOptInOffMakesNoNetworkCall() {
        var networkCalls = 0
        val networkSuggest: (String) -> List<Suggestion> = {
            networkCalls++
            listOf(Suggestion("https://search.example.com/?q=neo", "web: neo", SuggestionKind.SEARCH))
        }
        val ranked = suggestWithOptIn(
            query = "neo",
            local = rankSuggestions("neo", history, bookmarks, limit = 10),
            suggestEnabled = false,
            networkSuggest = networkSuggest,
        )
        assertEquals(0, networkCalls)
        assertTrue(ranked.none { it.kind == SuggestionKind.SEARCH })
    }

    @Test
    fun suggestOptInOnCallsNetworkOnce() {
        var networkCalls = 0
        val networkSuggest: (String) -> List<Suggestion> = {
            networkCalls++
            listOf(Suggestion("https://search.example.com/?q=neo", "web: neo", SuggestionKind.SEARCH))
        }
        val ranked = suggestWithOptIn(
            query = "neo",
            local = rankSuggestions("neo", history, bookmarks, limit = 10),
            suggestEnabled = true,
            networkSuggest = networkSuggest,
        )
        assertEquals(1, networkCalls)
        assertTrue(ranked.any { it.kind == SuggestionKind.SEARCH })
    }

    @Test
    fun searchUrlSubstitutesTheQuery() {
        val engine = SearchEngine("google", "Google", "https://www.google.com/search?q=%s")
        assertEquals(
            "https://www.google.com/search?q=neo+download+manager",
            buildSearchUrl(engine, "neo download manager"),
        )
    }
}
