package com.neodm.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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
import kotlinx.coroutines.delay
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
 * The dropdown (Chrome's, screenshot 315748) appears under the bar
 * while focused: the clipboard row first ("Text you copied", only
 * when the clipboard holds text — tapping it fills the field), then
 * history/shortcut rows (clock/star icon, ↖ arrow fills the query,
 * row tap navigates), then Google Suggest completions (Google engine
 * only, debounced). With an empty query the history section shows
 * the most recent pages instead of nothing.
 */
@Composable
fun OmniboxBar(
    state: NeoState,
    modifier: Modifier = Modifier,
    showLock: Boolean = false,
    onScan: () -> Unit = { state.qrScannerOpen = true },
) {
    val c = Neo.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(31.dp)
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
    var clipboardText by remember { mutableStateOf<String?>(null) }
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
    val dropdownOpen = focused &&
        (clipboardText != null || historyRows.isNotEmpty() || networkSuggestions.isNotEmpty())

    Column(modifier = modifier) {
        Row(
            Modifier.fillMaxWidth().height(62.dp).shadow(2.dp, shape).clip(shape)
                .background(c.card)
                .padding(start = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            // Sim run 5 S07: 8 dp gaps on the page variant — with
            // 12 dp gaps + 44 dp lock/shield the field measured 0 px
            // on 320 dp widths (Back + lock + shield). Home variant
            // keeps 12 dp (G + mic + scan have room there).
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(if (showLock) 8.dp else 12.dp),
        ) {
            if (showLock) {
                // The lock (spec 015, §4 — Chrome's site info): tapping
                // it opens the site-info sheet (connection + site
                // settings + site permissions). The icon is a button,
                // not a static decoration.
                // Spec 022 (V-04): the icon follows the scheme — a lock
                // only on HTTPS; HTTP shows Chrome's "Not secure"
                // warning triangle instead of the identical lock.
                // Spec 025 H (§14): an invalid certificate shows the
                // same warning even on HTTPS (the user proceeded past
                // an SSL error — the connection is not private).
                // Sim run 5 S07: 32 dp, not 44 dp — at 44 dp the lock
                // + shield starved the field to 0 px on 320 dp widths.
                // Tradeoff: a 32 dp hit target (below the 44 dp
                // guideline); the glyph stays 22 dp and both icons
                // open the same low-risk site-info sheet.
                val isSecure = state.pageUrl?.startsWith("https://", ignoreCase = true) == true &&
                    !state.pageSslInvalid
                if (isSecure) {
                    IconBtn(NeoIcon.Lock, "Site info", onClick = { state.openSiteInfo() }, tint = c.mute, size = 32.dp)
                } else {
                    IconBtn(NeoIcon.AlertTriangle, "Not secure", onClick = { state.openSiteInfo() }, tint = c.mute, size = 32.dp)
                }
                // Spec 025 Batch C (§7.5): the shield — the ad-blocker
                // blocked something on this page. The count lives in
                // the site-info sheet; the shield is the at-a-glance
                // state (tapping it opens the same sheet).
                // Sim run 5 S07: 32 dp, same as the lock (see above).
                if (state.currentPageBlockedCount > 0) {
                    IconBtn(
                        NeoIcon.Shield,
                        "${state.currentPageBlockedCount} blocked on this page",
                        onClick = { state.openSiteInfo() },
                        tint = c.ok,
                        size = 32.dp,
                    )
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
                cursorBrush = SolidColor(c.pri),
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
                            // The clipboard is read when the omnibox
                            // gains focus (Chrome's "Text you copied").
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as? ClipboardManager
                            clipboardText = clipboard?.primaryClip?.getItemAt(0)
                                ?.coerceToText(context)?.toString()?.trim()
                                ?.takeIf { it.isNotEmpty() }
                            // Select all on focus (Chrome-like: one tap replaces the URL).
                            field = field.copy(selection = TextRange(0, field.text.length))
                            // CI-fix-31 (S-11): the tap that gains focus
                            // ALSO places the cursor where it lands (on
                            // tap-up, after onFocusChanged runs) — run 5
                            // proved the immediate select-all above is
                            // overwritten: a centre tap left the cursor
                            // after "https://" and inputText inserted
                            // mid-string ("https://https//www.wikipedia
                            // .orgexample.com/"). Re-apply the full
                            // selection once the tap has settled. The
                            // text-unchanged guard keeps a fast typist's
                            // keystrokes intact: typing replaces the
                            // selection, so the guard only skips when
                            // the user already started typing. A second
                            // tap after this still places the cursor
                            // (Chrome's behaviour — only the focus-gain
                            // tap selects all).
                            val textAtFocus = field.text
                            scope.launch {
                                delay(150)
                                // Sim run 3 S07: erase-aware — the
                                // text-unchanged guard already skips a
                                // fire that lands after the user started
                                // erasing or typing, and the non-blank
                                // guard keeps the re-apply from writing
                                // a (no-op) selection onto an emptied
                                // field. The re-apply only ever rewrites
                                // the selection, never the text: the
                                // run-3 log timing exonerates it as the
                                // placeholder racer (it fired ~1.8 s
                                // before the first erase), so the
                                // placeholder fix below does not depend
                                // on it.
                                if (focused && field.text.isNotEmpty() && field.text == textAtFocus) {
                                    field = field.copy(selection = TextRange(0, field.text.length))
                                }
                            }
                            if (field.text.isNotBlank()) {
                                suggestions = state.omniboxSuggestions(field.text)
                            }
                        } else {
                            suggestions = emptyList()
                            networkSuggestions = emptyList()
                            clipboardText = null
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
            if (!showLock) {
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
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(20.dp))
                    .clip(RoundedCornerShape(20.dp)).background(c.card)
                    .padding(vertical = 6.dp),
            ) {
                // 1. The clipboard row — only when it holds text.
                clipboardText?.let { copied ->
                    Row(
                        Modifier.fillMaxWidth().clickable { fill(copied) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        Ico(NeoIcon.Search, size = 18.dp, tint = c.mute)
                        Text(
                            "Text you copied", color = c.ink, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Ico(NeoIcon.Eye, size = 20.dp, tint = c.mute, description = "Copied text")
                    }
                }
                // 2. History / shortcut rows — row tap navigates, the
                // ↖ arrow fills the query into the omnibox.
                for (suggestion in historyRows) {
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
                // 3. Google Suggest completions — tapping one searches for it.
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
