package com.dreamsofts.neodm.browser

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URLEncoder

// Design tokens (design-tokens.md). Restated here; see MediaPanel.kt.
private val TokenCard = Color(0xFFFFFDF8)
private val TokenInk = Color(0xFF15110F)
private val TokenMute = Color(0xFF7C7468)
private val TokenLine = Color(0xFFE4DDD0)
private val TokenPri = Color(0xFFF2501B)

/** One history row, as the omnibox sees it (mapped from `browser.db` history). */
data class HistoryEntry(
    val url: String,
    val title: String,
    val visitCount: Int = 1,
    val lastVisitedAt: Long = 0L,
)

/** One bookmark row, as the omnibox sees it (mapped from `browser.db` bookmarks). */
data class BookmarkEntry(val url: String, val title: String)

/** A choosable search engine (data-model §2 `search_engines`). */
data class SearchEngine(
    val id: String,
    val name: String,
    /** Search URL with `%s` for the query. */
    val searchUrl: String,
    /** Suggest URL with `%s`, or null when the engine offers none. */
    val suggestUrl: String? = null,
)

enum class SuggestionKind { HISTORY, BOOKMARK, SEARCH }

data class Suggestion(val url: String, val title: String, val kind: SuggestionKind)

/**
 * Ranks local suggestions for a query (Phase 4.6, T061; FR-435,
 * contracts §6.1). Pure function over in-memory entries: the indexed,
 * paged Room queries behind it live in `browser.db` (lane 4A, T012)
 * and feed this function through the provider lambda the host passes.
 *
 * Ranking: title/URL prefix match first, then substring; ties break by
 * visit count, then recency. Results are paged ([offset]/[limit]) so a
 * 50k-row history never materializes in the UI at once.
 */
fun rankSuggestions(
    query: String,
    history: List<HistoryEntry>,
    bookmarks: List<BookmarkEntry>,
    limit: Int,
    offset: Int = 0,
): List<Suggestion> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emptyList()
    data class Scored(val suggestion: Suggestion, val score: Long)
    val scored = mutableListOf<Scored>()
    for (entry in history) {
        val title = entry.title.lowercase()
        val url = entry.url.lowercase()
        val prefix = title.startsWith(q) || url.startsWith(q)
        val substring = title.contains(q) || url.contains(q)
        if (!prefix && !substring) continue
        val score = (if (prefix) 1_000_000L else 0L) +
            entry.visitCount * 1_000L + entry.lastVisitedAt
        scored += Scored(Suggestion(entry.url, entry.title, SuggestionKind.HISTORY), score)
    }
    for (entry in bookmarks) {
        val title = entry.title.lowercase()
        val url = entry.url.lowercase()
        val prefix = title.startsWith(q) || url.startsWith(q)
        val substring = title.contains(q) || url.contains(q)
        if (!prefix && !substring) continue
        // Gate fix 2026-11-28: a bookmark scores a FLAT 500k — the
        // old code added the 1M prefix bonus ON TOP of the 500k
        // bookmark bonus, so a prefix bookmark (1.5M) outranked a
        // prefix history entry (1M + frecency) and the
        // prefixMatchRanksAboveSubstringMatch test failed. A bookmark
        // is already a strong signal; its 500k sits above plain
        // substring history (~frecency, tens of thousands) and below
        // a prefix history match (1M tier) — prefix quality ranks
        // first, source second.
        val score = 500_000L
        scored += Scored(Suggestion(entry.url, entry.title, SuggestionKind.BOOKMARK), score)
    }
    return scored
        .sortedByDescending { it.score }
        .drop(offset)
        .take(limit)
        .map { it.suggestion }
}

/**
 * Applies the search-suggest opt-in (FR-435): the network suggest
 * provider runs ONLY when [suggestEnabled] is true (off by default —
 * no keystroke leaves the device unless the user opts in). Local
 * results are always shown.
 */
fun suggestWithOptIn(
    query: String,
    local: List<Suggestion>,
    suggestEnabled: Boolean,
    networkSuggest: (String) -> List<Suggestion>,
): List<Suggestion> {
    if (!suggestEnabled) return local
    return local + networkSuggest(query)
}

/** Builds a search URL for an engine (`%s` → URL-encoded query). */
fun buildSearchUrl(engine: SearchEngine, query: String): String =
    engine.searchUrl.replace("%s", URLEncoder.encode(query.trim(), "UTF-8"))

/**
 * DB-backed suggestion provider (Phase 4.6, T061; FR-435, contracts
 * §6.1): indexed, paged history/bookmark queries from `browser.db`
 * (lane 4A, T012) + engine choice from `search_engines` + the
 * search-suggest opt-in. Runs in the `:browser` process, which owns
 * `browser.db`; the main process never opens it.
 *
 * The provider fetches 2×[limit] candidates per source and ranks them
 * with the pure [rankSuggestions] — the DAO pages, the ranking decides.
 */
class OmniboxSuggestions(
    private val historyDao: HistoryDao,
    private val bookmarkDao: BookmarkDao,
    private val searchEngineDao: SearchEngineDao,
    /** Search-engine suggest opt-in — reads the snapshot's `searchSuggestEnabled`. */
    private val suggestEnabled: () -> Boolean = { false },
    private val networkSuggest: (String) -> List<Suggestion> = { emptyList() },
) {
    suspend fun suggest(query: String, limit: Int = 10, offset: Int = 0): List<Suggestion> {
        val history = historyDao.search(query, limit * 2, 0).map {
            HistoryEntry(it.url, it.title ?: it.url, it.visitCount, it.visitedAt)
        }
        val bookmarks = bookmarkDao.search(query, limit * 2, 0)
            .filter { it.url != null }
            .map { BookmarkEntry(it.url!!, it.title ?: it.url!!) }
        val local = rankSuggestions(query, history, bookmarks, limit, offset)
        return suggestWithOptIn(query, local, suggestEnabled(), networkSuggest)
    }

    /** Choosable engines, by name (FR-435). */
    suspend fun engines(): List<SearchEngine> =
        searchEngineDao.getAll().map { SearchEngine(it.id, it.name, it.searchUrl, it.suggestUrl) }
}

/**
 * Omnibox (Phase 4.6, T061; FR-435). Unified URL + search bar (31dp
 * search pill per the tokens) with local suggestions, engine choice,
 * and paste-and-go.
 *
 * The host supplies the suggestion provider (paged `browser.db` query,
 * lane 4A) and the clipboard text for paste-and-go; this composable
 * never opens a database and never makes a network call itself.
 */
@Composable
fun Omnibox(
    engines: List<SearchEngine>,
    selectedEngineId: String,
    onEngineSelected: (SearchEngine) -> Unit,
    suggest: (String) -> List<Suggestion>,
    onNavigate: (String) -> Unit,
    onSearch: (String) -> Unit,
    onPasteAndGo: (String) -> Unit,
    pastedText: () -> String?,
    modifier: Modifier = Modifier,
) {
    var text by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<Suggestion>>(emptyList()) }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    suggestions = if (it.isBlank()) emptyList() else suggest(it)
                },
                placeholder = { Text(text = "Search or type a URL", color = TokenMute) },
                singleLine = true,
                shape = RoundedCornerShape(31.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TokenCard,
                    unfocusedContainerColor = TokenCard,
                    focusedBorderColor = TokenLine,
                    unfocusedBorderColor = TokenLine,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    if (text.isBlank()) return@KeyboardActions
                    if (looksLikeUrl(text)) onNavigate(text.trim()) else onSearch(text.trim())
                }),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                val pasted = pastedText()?.trim().orEmpty()
                if (pasted.isNotEmpty()) onPasteAndGo(pasted)
            }) {
                Text(text = "Paste & Go", color = TokenPri)
            }
        }
        if (suggestions.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            LazyColumn {
                items(suggestions, key = { it.url }) { suggestion ->
                    Surface(
                        color = TokenCard,
                        onClick = { onNavigate(suggestion.url) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(
                                text = suggestion.title,
                                color = TokenInk,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(text = suggestion.url, color = TokenMute, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (engines.size > 1) {
            Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                for (engine in engines) {
                    TextButton(onClick = { onEngineSelected(engine) }) {
                        Text(
                            text = engine.name,
                            color = if (engine.id == selectedEngineId) TokenPri else TokenMute,
                            fontWeight = if (engine.id == selectedEngineId) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

/** A string with a dot and no spaces is treated as a URL; else a search query. */
fun looksLikeUrl(text: String): Boolean {
    val t = text.trim()
    return t.contains('.') && !t.contains(' ')
}
