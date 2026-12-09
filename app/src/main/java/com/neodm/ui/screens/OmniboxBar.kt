package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.browser.Suggestion
import com.dreamsofts.neodm.browser.SuggestionKind
import com.dreamsofts.neodm.browser.looksLikeUrl
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SearchEngines
import com.neodm.ui.theme.Neo
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Network search suggestions (spec 021 B-10 — spec 019 §4 for
 * Google): completions for the typed query from the current
 * engine's own suggest endpoint. Every engine answers the
 * OpenSearch shape `["query", ["s1", …]]` (Google's
 * `client=chrome`, DuckDuckGo's `type=list`, Bing's osjson,
 * Brave's browser endpoint, Ecosia's `type=list`), so one parser
 * covers all five; the Brave Search API's object shape
 * (`{"results": [{"query": …}]}`) is tolerated as a fallback.
 * Only fetched when the engine has an endpoint and the query is
 * non-empty; any failure (no network, bad JSON, non-200, rate
 * limit) yields no rows — never an error row. Debounced by the
 * caller (250 ms). These endpoints are the engines' own public
 * suggest services (the same ones their search boxes call); the
 * keyed Brave Search API is NOT used.
 */
object SearchSuggest {
    /** The suggest endpoint for [engineId] (null = no suggest endpoint for this engine). */
    fun suggestUrl(engineId: String, query: String): String? {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return when (engineId.lowercase(Locale.US)) {
            "google" -> "https://suggestqueries.google.com/complete/search?client=chrome&q=$encoded"
            "duckduckgo", "duck" -> "https://duckduckgo.com/ac/?q=$encoded&type=list"
            "bing" -> "https://api.bing.com/osjson.aspx?query=$encoded&mkt=en-US"
            "brave" -> "https://search.brave.com/api/suggest?q=$encoded"
            "ecosia" -> "https://ac.ecosia.org/autocomplete?q=$encoded&type=list"
            else -> null
        }
    }

    /** Parses a suggest response; any malformed input yields an empty list. */
    fun parseResponse(json: String): List<String> {
        return runCatching {
            val trimmed = json.trim()
            if (trimmed.startsWith("{")) {
                // Brave Search API object shape — tolerated, not used:
                // the browser endpoint above answers the array shape.
                val results = JSONObject(trimmed).optJSONArray("results") ?: return emptyList()
                val out = ArrayList<String>(results.length())
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i)?.optString("query").orEmpty().trim()
                    if (item.isNotEmpty()) out += item
                }
                return out
            }
            val root = JSONArray(trimmed)
            if (root.length() < 2) return emptyList()
            val completions = root.optJSONArray(1) ?: return emptyList()
            val out = ArrayList<String>(completions.length())
            for (i in 0 until completions.length()) {
                val item = completions.optString(i).trim()
                if (item.isNotEmpty()) out += item
            }
            out
        }.getOrDefault(emptyList())
    }

    /** Fetches completions for [query] from [engineId]'s endpoint (IO thread, 3 s timeouts); empty on any failure. */
    suspend fun fetch(engineId: String, query: String): List<String> = withContext(Dispatchers.IO) {
        val url = suggestUrl(engineId, query) ?: return@withContext emptyList()
        runCatching {
            URL(url).openConnection().apply {
                connectTimeout = 3_000
                readTimeout = 3_000
            }.getInputStream().bufferedReader().use { it.readText() }
                .let { parseResponse(it) }
        }.getOrDefault(emptyList())
    }
}

/**
 * Google Suggest (spec 019 §4) — kept for the old call sites; the
 * per-engine [SearchSuggest] is the implementation now.
 */
object GoogleSuggest {
    fun parseResponse(json: String): List<String> = SearchSuggest.parseResponse(json)
    suspend fun fetch(query: String): List<String> = SearchSuggest.fetch("google", query)
}

/**
 * Chrome-style omnibox colours (approved preview
 * neodm-omnibox-chrome-style-preview): the suggestion URL's
 * red-brown, the card divider, and the caret red. The bar and
 * card themselves reuse the theme card colour (near-white,
 * matching the preview's white on the cream background).
 */
private val TokenUrlRed = Color(0xFFA63A2E)
private val TokenDivider = Color(0xFFF3E3DB)
private val TokenCaret = Color(0xFFB3261E)

/**
 * The real omnibox (spec 013, Phase A; Chrome shape per spec 018 §2
 * / spec 019 §4) — one editable address bar for the browser home AND
 * the page view (same component, Chrome-like).
 *
 * Tap focuses in place (the bar never navigates away to a separate
 * "search page"), the keyboard opens, the text is selected, typing
 * filters suggestions inline, and Enter/Go resolves the input with
 * `SearchEngines.resolveInput` and navigates the CURRENT tab. A URL
 * loads directly; other text searches with the configured engine.
 *
 * Home variant: the engine mark ("G" for Google, the engine's
 * initial otherwise — the old "n" mark duplicated the NTP avatar's
 * "N") + the "Search <Engine> or type URL" placeholder + mic +
 * Lens/scan. Page variant: the lock icon (site info) + the live page
 * URL (editable) — NOTHING else in the pill (spec 020: the bookmark
 * star, mic and reload moved to the overflow menu; four 44dp icons
 * starved the field to zero width on phone widths, so no URL and no
 * placeholder showed and the field never focused).
 *
 * The dropdown (Chrome-style, per the approved omnibox preview)
 * is ONE continuous card attached directly under the bar while
 * focused — never a floating pill. With text typed it holds the
 * page suggestion first (globe, bold title, URL below in red,
 * Share / Copy / Edit actions), a thin divider, then the typed
 * query as a search row (magnifier, full text wrapping over two
 * lines); further history matches and engine completions follow
 * in the same card. With an empty query it shows the most recent
 * pages instead of nothing. There is no "Text you copied" row:
 * pasting is the keyboard's job, and the clipboard is never read.
 *
 * Edit mode (focused): the bar is globe + text + X only — no
 * lock, no engine mark, no mic/scan inside the bar (those live
 * outside it, in the toolbar). Tapping the bar puts the cursor at
 * the end with the text scrolled to the end; the text is never
 * select-all, so no selection handle appears. The X clears the
 * field so a fresh query can be typed.
 */
@Composable
fun OmniboxBar(
    state: NeoState,
    modifier: Modifier = Modifier,
    showLock: Boolean = false,
    onScan: () -> Unit = { state.qrScannerOpen = true },
) {
    val c = Neo.colors
    val shape = RoundedCornerShape(22.dp)
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    // The live URL (page) or empty (home). Re-synced when the page URL
    // changes while the field is NOT focused (a navigation must not
    // clobber text the user is typing).
    // Spec 022 (E-2): rememberSaveable, not remember — typed text
    // must survive rotation (and process death); plain remember loses
    // it when the composition is disposed.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(state.pageUrl.orEmpty())) }
    var focused by remember { mutableStateOf(false) }
    // Spec 022 (E-2b): the last URL the field synced to. A navigation (new
    // URL) always wins; a re-composition with the SAME URL (rotation /
    // process-death restore) must not clobber text the user typed. Without
    // this, the effect below resets the restored typed query to the URL.
    var lastSyncedUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf(state.omniboxSuggestions("")) }
    var networkSuggestions by remember { mutableStateOf(emptyList<String>()) }
    val isGoogle = state.searchEngineId.equals("google", ignoreCase = true)

    LaunchedEffect(state.pageUrl) {
        val url = state.pageUrl.orEmpty()
        if (!focused && (url != lastSyncedUrl || field.text == lastSyncedUrl)) {
            field = TextFieldValue(url)
        }
        lastSyncedUrl = url
    }

    // Network suggestions (spec 021 B-10), debounced: a new
    // keystroke restarts the delay (and cancels the in-flight
    // fetch) — one request per pause. Any engine with a suggest
    // endpoint gets completions; other engines get history only.
    // Spec 022 (B-06): gated on the opt-in — OFF (the default) means
    // no keystroke ever leaves the device.
    LaunchedEffect(field.text, state.searchEngineId, state.searchSuggestEnabled) {
        networkSuggestions = emptyList()
        if (!state.searchSuggestEnabled) return@LaunchedEffect
        val query = field.text.trim()
        if (query.isEmpty()) return@LaunchedEffect
        delay(250)
        networkSuggestions = state.searchSuggestFetcher?.invoke(state.searchEngineId, query)
            ?: SearchSuggest.fetch(state.searchEngineId, query)
    }

    fun submit(text: String) {
        val input = text.trim()
        if (input.isEmpty()) return
        focusManager.clearFocus()
        suggestions = emptyList()
        networkSuggestions = emptyList()
        state.openUrl(SearchEngines.resolveInput(state.searchEngineId, input))
    }

    fun fill(text: String) {
        field = TextFieldValue(text, selection = TextRange(text.length))
        suggestions = state.omniboxSuggestions(text)
    }

    // History rows for the dropdown: the ranked matches while typing;
    // with an empty query, the most recent pages (Chrome shows recent
    // history under a fresh omnibox too).
    val historyRows: List<Suggestion> = if (field.text.isBlank()) {
        state.history.take(5).map {
            Suggestion(it.url, it.title.ifBlank { it.url }, SuggestionKind.HISTORY)
        }
    } else {
        suggestions
    }
    val query = field.text.trim()
    // The attached card shows while focused when there is anything
    // to show: with typed text the page + search rows always render
    // (even with no history match), with an empty query only when
    // recent pages or completions exist.
    val dropdownOpen = focused &&
        (query.isNotEmpty() || historyRows.isNotEmpty() || networkSuggestions.isNotEmpty())

    Column(modifier = modifier) {
        Row(
            Modifier.fillMaxWidth().height(58.dp).shadow(2.dp, shape).clip(shape)
                .background(c.card)
                .padding(start = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            // Sim run 5 S07: 8 dp gaps on the page variant — with
            // 12 dp gaps + 44 dp lock/shield the field measured 0 px
            // on 320 dp widths (Back + lock + shield). Home variant
            // keeps 12 dp (G + mic + scan have room there).
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(if (showLock) 8.dp else 12.dp),
        ) {
            if (focused) {
                // Chrome-style edit mode (approved preview): the bar
                // is globe + text + X only — lock, engine mark, mic
                // and scan all stay out of the bar while editing.
                Ico(NeoIcon.Globe, size = 26.dp, tint = c.ink, description = "Address")
            } else if (showLock) {
                // Round-1 simplification (F-01): the shield left the
                // pill — it is a small dot on the lock icon now (the
                // count lives in the site-info sheet, which both the
                // lock and the dot open). Two 32dp icons in the pill
                // starved the field to 0 px on 320dp widths (sim run
                // 5 S07); the pill is lock + URL only.
                val isSecure = state.pageUrl?.startsWith("https://", ignoreCase = true) == true &&
                    !state.pageSslInvalid
                val blocked = state.currentPageBlockedCount
                Box(contentAlignment = Alignment.TopEnd) {
                    if (isSecure) {
                        IconBtn(NeoIcon.Lock, "Site info", onClick = { state.openSiteInfo() }, tint = c.mute, size = 32.dp)
                    } else {
                        IconBtn(NeoIcon.AlertTriangle, "Not secure", onClick = { state.openSiteInfo() }, tint = c.mute, size = 32.dp)
                    }
                    if (blocked > 0) {
                        Box(
                            Modifier.size(8.dp)
                                .background(c.ok, CircleShape)
                                .border(1.dp, c.card, CircleShape),
                        )
                    }
                }
            } else if (isGoogle) {
                // Chrome's "G" mark (the engine picker decides the
                // mark — Google's is the G, not the Neo "n", which
                // duplicated the NTP avatar).
                Text(
                    "G", color = c.ink, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                )
            } else {
                // Other engines: the engine's initial in the primary
                // circle (the old "n" mark, generalised).
                Box(
                    Modifier.size(32.dp).background(c.pri, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        state.searchEngineName().take(1).uppercase(), color = Color.White,
                        fontSize = 16.sp, fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
            // Sim run 4 (P0): the placeholder lived here as a sibling
            // behind the field (the run-3 S07 fix) — but Compose's
            // accessibility layer PRUNES a semantics node fully
            // covered by a later-drawn sibling with important
            // semantics, so the transparent BasicTextField covering
            // it 100% left no AccessibilityNodeInfo: Maestro /
            // UiAutomator (and TalkBack) could not find the text on
            // the NTP even though it rendered on screen. The
            // placeholder therefore lives back inside this field's
            // decorationBox — the framework-blessed pattern
            // (TextFieldDecorator exists so decorations are part of
            // the field, hence part of its semantics) — keyed on
            // isBlank(), strictly stronger than run 3's isEmpty(),
            // so a whitespace residue cannot suppress it either.
            // Run-3 S07 note, settled by the S07 unit test below:
            // the decorationBox lambda reads field.text (snapshot
            // State), so its recomposition scope is subscribed to
            // it and it recomposes when the field empties; the
            // run-3 17 s absence is best explained by the isEmpty()
            // gate (blank-query history rows render on isBlank(),
            // so a whitespace residue would show exactly that
            // symptom), a hypothesis never tested at unit level —
            // the S07 test was written against the sibling tree.
            BasicTextField(
                value = field,
                onValueChange = {
                    field = it
                    suggestions = if (it.text.isBlank()) emptyList() else state.omniboxSuggestions(it.text)
                },
                singleLine = true,
                textStyle = TextStyle(color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(TokenCaret),
                // E2E run 3 (F08b): a URL field must never let the IME
                // mutate what was typed — autocapitalize turned
                // "pdf.pdf" into "PDF.pdf" and the case-sensitive host
                // then served its homepage instead of the file. Uri
                // keyboard + no capitalization + no autocorrect (Chrome's
                // omnibox behaves the same way).
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { submit(field.text) }),
                modifier = Modifier.weight(1f)
                    .focusRequester(focusRequester)
                    .onFocusChanged { focusState ->
                        focused = focusState.isFocused
                        if (focusState.isFocused) {
                            // Chrome-style edit mode (approved
                            // preview): the cursor goes to the END
                            // and the field scrolls to the end — the
                            // text is never select-all, so no
                            // selection handle appears under the bar.
                            field = field.copy(selection = TextRange(field.text.length))
                            // CI-fix-31 (S-11), kept in cursor form:
                            // the tap that gains focus ALSO places the
                            // cursor where it lands (on tap-up, after
                            // onFocusChanged runs) — run 5 proved the
                            // immediate cursor move above is
                            // overwritten: a centre tap left the cursor
                            // after "https://" and inputText inserted
                            // mid-string ("https://https//www.wikipedia
                            // .orgexample.com/"). Re-apply the end
                            // cursor once the tap has settled. The
                            // text-unchanged guard keeps a fast
                            // typist's keystrokes intact: typing
                            // appends at the end, so the guard only
                            // skips when the user already started
                            // typing or erasing.
                            val textAtFocus = field.text
                            scope.launch {
                                delay(150)
                                if (focused && field.text.isNotEmpty() && field.text == textAtFocus) {
                                    field = field.copy(selection = TextRange(field.text.length))
                                }
                            }
                            if (field.text.isNotBlank()) {
                                suggestions = state.omniboxSuggestions(field.text)
                            }
                        } else {
                            suggestions = emptyList()
                            networkSuggestions = emptyList()
                        }
                    },
                decorationBox = { inner ->
                    if (field.text.isBlank()) {
                        Text(
                            if (showLock) "Search or type a URL"
                            else "Search ${state.searchEngineName()} or type URL",
                            color = c.mute, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                },
            )
            if (focused) {
                // Edit mode: the X clears the field (and the
                // suggestions) and keeps focus, so a fresh query
                // can be typed — Chrome's clear button. Hidden
                // while the field is empty: nothing to clear.
                if (field.text.isNotEmpty()) {
                    IconBtn(
                        NeoIcon.Close, "Clear address bar",
                        onClick = {
                            field = TextFieldValue("")
                            suggestions = emptyList()
                            networkSuggestions = emptyList()
                            focusRequester.requestFocus()
                        },
                        tint = c.ink, size = 42.dp,
                    )
                }
            } else if (!showLock) {
                // The mic (spec 015, §4 — Chrome's voice search):
                // the system voice recognizer, its result submitted
                // as a search / URL.
                IconBtn(NeoIcon.Mic, "Voice search", onClick = { state.requestVoiceSearch() })
                IconBtn(NeoIcon.Scan, "Scan QR code", onClick = onScan)
            }
            // Page variant: nothing else in the pill (spec 020). The
            // bookmark star, mic and reload used to live here — four
            // 44dp icons starved the field to zero width on phone
            // widths. They are in the overflow menu now (Chrome's
            // placement); the pill is lock + URL only.
        }
        if (dropdownOpen) {
            // ONE continuous card attached under the bar (9dp gap,
            // 22dp radius — the approved preview): the page row, one
            // divider, then the search row. No floating pill, no
            // clipboard row — the clipboard is never read.
            Spacer(Modifier.height(9.dp))
            Column(
                Modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(22.dp))
                    .clip(RoundedCornerShape(22.dp)).background(c.card)
                    .padding(vertical = 6.dp)
                    .testTag("omnibox-suggestions-card"),
            ) {
                if (query.isNotEmpty()) {
                    // 1. The page suggestion — the top history /
                    // bookmark match, or the typed text itself when
                    // nothing matches (title and URL mirror the bar,
                    // as in the preview). Row tap navigates; the
                    // Share / Copy / Edit actions never trigger it.
                    val pageSuggestion = historyRows.firstOrNull()
                    val pageTitle = pageSuggestion?.title?.ifBlank { pageSuggestion.url } ?: query
                    val pageUrl = pageSuggestion?.url ?: query
                    Row(
                        Modifier.fillMaxWidth().testTag("omnibox-page-row").clickable {
                            focusManager.clearFocus()
                            suggestions = emptyList()
                            networkSuggestions = emptyList()
                            if (pageSuggestion != null) state.openUrl(pageUrl) else submit(query)
                        }.padding(start = 14.dp, end = 10.dp, top = 15.dp, bottom = 15.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                    ) {
                        Ico(NeoIcon.Globe, size = 28.dp, tint = c.mute)
                        Column(Modifier.weight(1f)) {
                            Text(
                                pageTitle, color = c.ink, fontSize = 16.5.sp,
                                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                pageUrl, color = TokenUrlRed, fontSize = 15.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                        // Actions only for a real URL (never for a
                        // search phrase): Share, Copy, Edit, in that
                        // order, 42dp targets, no gaps between them
                        // so the title keeps its room.
                        if (looksLikeUrl(pageUrl)) {
                            Row {
                                IconBtn(
                                    NeoIcon.Share, "Share link",
                                    onClick = { state.sharePageLink(pageUrl, pageTitle) },
                                    tint = c.ink, size = 42.dp,
                                )
                                IconBtn(
                                    NeoIcon.Copy, "Copy link",
                                    onClick = { state.copyPageLink(pageUrl) },
                                    tint = c.ink, size = 42.dp,
                                )
                                IconBtn(
                                    NeoIcon.Edit, "Edit address",
                                    onClick = {
                                        focusRequester.requestFocus()
                                        field = field.copy(selection = TextRange(field.text.length))
                                    },
                                    tint = c.ink, size = 42.dp,
                                )
                            }
                        }
                    }
                    // The card's only divider — inset from the text
                    // column (preview spec: 60dp).
                    Box(
                        Modifier.fillMaxWidth().height(1.dp)
                            .padding(start = 60.dp).background(TokenDivider),
                    )
                    // 2. The typed query as a search row — magnifier,
                    // full text wrapping over two lines, no ellipsis.
                    Row(
                        Modifier.fillMaxWidth().testTag("omnibox-search-row").clickable { submit(query) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        Ico(NeoIcon.Search, size = 24.dp, tint = c.mute)
                        Text(
                            query, color = c.ink, fontSize = 16.5.sp,
                            fontWeight = FontWeight.Medium, lineHeight = 23.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                // 3. History rows — row tap navigates, the ↖ arrow
                // fills the query into the omnibox. While typing,
                // the top match already showed as the page row, so
                // it is skipped here; with an empty query all recent
                // pages show.
                val plainRows = if (query.isNotEmpty()) historyRows.drop(1) else historyRows
                for (suggestion in plainRows) {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            focusManager.clearFocus()
                            suggestions = emptyList()
                            networkSuggestions = emptyList()
                            state.openUrl(suggestion.url)
                        }.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        Ico(
                            if (suggestion.kind == SuggestionKind.HISTORY) NeoIcon.History else NeoIcon.Star,
                            size = 18.dp, tint = c.mute,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                suggestion.title, color = c.ink, fontSize = 14.sp,
                                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                suggestion.url, color = c.mute, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconBtn(
                            NeoIcon.ArrowUpLeft, "Fill query",
                            onClick = { fill(suggestion.title) }, tint = c.mute,
                        )
                    }
                }
                // 4. Engine completions — tapping one searches for it.
                for (completion in networkSuggestions) {
                    Row(
                        Modifier.fillMaxWidth().clickable { submit(completion) }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        Ico(NeoIcon.Search, size = 18.dp, tint = c.mute)
                        Text(
                            completion, color = c.ink, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
