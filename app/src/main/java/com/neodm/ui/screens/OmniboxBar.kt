package com.neodm.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import kotlinx.coroutines.flow.collect
import com.dreamsofts.neodm.browser.Suggestion
import com.dreamsofts.neodm.browser.SuggestionKind
import com.dreamsofts.neodm.browser.looksLikeUrl
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SearchEngines
import com.neodm.ui.theme.ChromeRedDark
import com.neodm.ui.theme.ChromeRedLight
import com.neodm.ui.theme.ChromeTheme
import com.neodm.ui.theme.Neo
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.delay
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
 * The real omnibox (spec 013, Phase A; Chrome shape per spec 018 §2
 * / spec 019 §4, Lane G4 Chrome parity) — one editable address bar
 * for the browser home AND the page view (same component, Chrome-like).
 *
 * Chrome's search-ready omnibox (approved preview
 * `chrome-parity-browser-preview`): tapping the bar BLANKS the field
 * — the current URL moves below, into the page row of the attached
 * suggestions card — and the user types a fresh query. Losing focus
 * without submitting restores the URL. The old cursor-at-end
 * behaviour (Lane C) is gone: a blank field is what the owner
 * approved in the preview, and it is also what his Chrome does.
 *
 * Bar variants: unfocused home = engine mark ("G" for Google, the
 * engine's initial otherwise) + "Search <Engine> or type URL" +
 * mic + Lens/scan; unfocused page = lock (or "Not secure" warning)
 * + the live page URL, nothing else in the pill (spec 020); focused
 * page = globe + text + X; focused home (NTP) = "+" new-tab button
 * at the left (Chromium's NTP plus button) + text + X + Lens.
 *
 * The dropdown is ONE continuous card attached directly under the
 * bar while focused (preview: 22dp radius, 9dp gap) — never a
 * floating pill, never a clipboard row (the clipboard is never
 * read). While typing it holds the page suggestion first (globe,
 * bold title, URL below in Chrome red, Share / Copy / Edit),
 * a divider, then the typed query as a search row; further history
 * matches and engine completions follow in the same card. With an
 * empty query it shows the current page as the page row on a page
 * (edit mode: + the full URL as a search row), and on the NTP the
 * top recent page as the page row, then the Most Visited tiles row,
 * then a "Recent searches" heading over the recent pages.
 *
 * The fullscreen variant ([fullscreen] = true, Chrome on a phone):
 * the bar is the whole screen — no card, no tiles, no floating
 * anything. Below the bar there is only the full-width, scrollable
 * suggestion list (the same rows, without the Most Visited tiles —
 * Chrome shows none there; tiles stay on the NTP only). Tapping
 * the empty area below the rows closes it (tap-blank), like
 * Chrome's tap-outside. The bar itself is unchanged (the "+" new
 * tab button, the field, X, Lens).
 *
 * Closing is explicit, never the focus blur: a row tap, submit,
 * back, or tap-blank calls [onClose]. A blur must not close — its
 * dispose-fire on rotation would close the omnibox under the
 * user's feet (spec 022 E-2), and the settle blur after the
 * handover is swallowed + refocused, not a close.
 *
 * The bar is 46dp, a full pill (preview), in the Chrome omnibox
 * tone (#303134 dark / #F1F3F4 light); the card is the Chrome card
 * colour. The card fades + expands in (150/200 ms, Chrome's menu
 * timing) and fades + shrinks out.
 */
@Composable
fun OmniboxBar(
    state: NeoState,
    modifier: Modifier = Modifier,
    showLock: Boolean = false,
    onScan: () -> Unit = { state.qrScannerOpen = true },
    /** Focus the field as soon as it composes (the NTP fakebox hands over to the real bar). */
    autoFocus: Boolean = false,
    /** Re-request focus when this changes (the NTP handover bumps it after swallowing a settle blur). */
    refocusTick: Int = 0,
    /** Focus changes, so a parent (the NTP fakebox) can swap back when focus is lost. */
    onFocusChange: (Boolean) -> Unit = {},
    /** Full-screen omnibox state (Chrome on a phone): the bar + a
     * full-width scrollable suggestion list, no card, no tiles. */
    fullscreen: Boolean = false,
    /** Called when the omnibox must close (row tap, submit, back,
     * tap-blank). Never called on a focus blur. */
    onClose: () -> Unit = {},
) {
    ChromeTheme {
        OmniboxBarChrome(state, modifier, showLock, onScan, autoFocus, onFocusChange, refocusTick, fullscreen, onClose)
    }
}

@Composable
private fun OmniboxBarChrome(
    state: NeoState,
    modifier: Modifier = Modifier,
    showLock: Boolean = false,
    onScan: () -> Unit = { state.qrScannerOpen = true },
    autoFocus: Boolean = false,
    onFocusChange: (Boolean) -> Unit = {},
    refocusTick: Int = 0,
    fullscreen: Boolean = false,
    onClose: () -> Unit = {},
) {
    val c = Neo.colors
    val urlRed = if (c.isDark) ChromeRedDark else ChromeRedLight
    val shape = RoundedCornerShape(999.dp)
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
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
    // Seeded with the current page URL (not null): after a rotation the
    // restored value is the URL either way, so the effect below cannot
    // mistake a restore for a navigation and clobber typed text.
    var lastSyncedUrl by rememberSaveable { mutableStateOf(state.pageUrl.orEmpty()) }
    var suggestions by remember { mutableStateOf(state.omniboxSuggestions("")) }
    var networkSuggestions by remember { mutableStateOf(emptyList<String>()) }
    val isGoogle = state.searchEngineId.equals("google", ignoreCase = true)
    // Lane G4: on a page the field shows the URL; on the NTP it is
    // empty. `isPage` is the page-ness of the bar, not the toolbar's
    // `showLock` alone — the NTP fakebox hands over with
    // showLock=false and no page URL.
    val isPage = state.pageUrl != null

    LaunchedEffect(state.pageUrl) {
        val url = state.pageUrl.orEmpty()
        if (!focused && (url != lastSyncedUrl || field.text == lastSyncedUrl)) {
            field = TextFieldValue(url)
        }
        lastSyncedUrl = url
    }

    // Chrome tap-blank (Lane G4, gate fix): tapping the bar while it
    // still shows the synced URL blanks it at once, so a fresh query
    // can be typed. This is a second path beside onFocusChanged —
    // the tap's press is delivered even when the focus event that
    // follows it is late or lost (Robolectric's touch focus is
    // unreliable); on a real device both paths run and are
    // idempotent. It only blanks when the field still shows the
    // synced URL — never text the user typed (a tap in typed text
    // just places the cursor).
    val fieldInteractionSource = remember { MutableInteractionSource() }
    LaunchedEffect(fieldInteractionSource) {
        fieldInteractionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press) {
                val url = state.pageUrl
                if (url != null && field.text == url) {
                    field = TextFieldValue("")
                    suggestions = emptyList()
                    networkSuggestions = emptyList()
                }
            }
        }
    }

    LaunchedEffect(autoFocus) {
        if (autoFocus) focusRequester.requestFocus()
    }

    // Handover refocus (Lane G4 gate fix): the NTP fakebox bumps
    // refocusTick when it swallows a settle blur, so the field ends
    // up focused instead of stranded open-but-unfocused.
    LaunchedEffect(refocusTick) {
        if (refocusTick > 0) focusRequester.requestFocus()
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
        onClose()
        state.openUrl(SearchEngines.resolveInput(state.searchEngineId, input))
    }

    fun fill(text: String) {
        field = TextFieldValue(text, selection = TextRange(text.length))
        suggestions = state.omniboxSuggestions(text)
    }

    // Explicit close (never the blur — see the header): clear the
    // focus, drop the suggestion state, and tell the parent to
    // restore the normal screen. Every navigation path (row tap,
    // submit) goes through this; the blur only ever hides the list.
    fun closeAndClear() {
        focusManager.clearFocus()
        suggestions = emptyList()
        networkSuggestions = emptyList()
        onClose()
    }

    fun navigate(url: String) {
        closeAndClear()
        state.openUrl(url)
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
    // recent pages or completions exist — or on a page, where the
    // current page itself is the first row.
    val dropdownOpen = focused &&
        (query.isNotEmpty() || historyRows.isNotEmpty() || networkSuggestions.isNotEmpty() || isPage)

    Column(modifier = modifier) {
        Row(
            Modifier.fillMaxWidth().height(46.dp).shadow(2.dp, shape).clip(shape)
                .background(c.tone)
                .padding(start = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            // Sim run 5 S07: 8 dp gaps on the page variant — with
            // 12 dp gaps + 44 dp lock/shield the field measured 0 px
            // on 320 dp widths (Back + lock + shield). Home variant
            // keeps 12 dp (G + mic + scan have room there).
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(if (showLock) 8.dp else 12.dp),
        ) {
            if (focused) {
                if (isPage) {
                    // Chrome-style edit mode (approved preview): the
                    // bar is globe + text + X only — lock, engine
                    // mark, mic and scan all stay out of the bar
                    // while editing.
                    Ico(NeoIcon.Globe, size = 26.dp, tint = c.ink, description = "Address")
                } else {
                    // The NTP plus button (Chromium's NTP plus
                    // button, preview state 2): a new tab, at the
                    // left of the focused omnibox.
                    IconBtn(
                        NeoIcon.Plus, "New tab",
                        onClick = { state.addTab(announce = true) },
                        tint = c.ink, size = 40.dp,
                    )
                }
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
                // The tap-blank path above (PressInteraction) observes
                // presses through this source; it does not intercept
                // them — the field still focuses and places the cursor.
                interactionSource = fieldInteractionSource,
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
                    .testTag("omnibox-field")
                    .focusRequester(focusRequester)
                    .onFocusChanged { focusState ->
                        val nowFocused = focusState.isFocused
                        focused = nowFocused
                        onFocusChange(nowFocused)
                        if (nowFocused) {
                            // Lane G4 (approved preview): the field
                            // goes BLANK on focus — the current URL
                            // moves below, into the page row of the
                            // suggestion list — and the user types a
                            // fresh query. The old cursor-at-end
                            // behaviour (Lane C) is gone. Only when
                            // the field still shows the synced URL:
                            // the fullscreen bar re-requests focus
                            // after a rotation (autoFocus), and that
                            // re-focus must not blank a typed query
                            // restored from rememberSaveable — the
                            // query stays, like Chrome keeping it
                            // when you tap back into the omnibox.
                            if (field.text.isNotBlank() && field.text == state.pageUrl.orEmpty()) {
                                field = TextFieldValue("")
                                suggestions = emptyList()
                                networkSuggestions = emptyList()
                            }
                        } else {
                            suggestions = emptyList()
                            networkSuggestions = emptyList()
                            // Focus lost without submitting: the URL
                            // comes back, so the bar never sits blank
                            // on a page. Only when the field is BLANK
                            // — restoring unconditionally clobbers
                            // typed text when the focused field is
                            // disposed (rotation) and the blur fires
                            // on the way out (spec 022 E-2).
                            if (state.pageUrl != null && field.text.isBlank()) {
                                field = TextFieldValue(state.pageUrl.orEmpty())
                            }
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
                // The focused NTP omnibox keeps Lens at the right
                // (preview state 2); the page variant keeps nothing
                // else in the pill.
                if (!isPage) {
                    IconBtn(NeoIcon.Scan, "Scan QR code", onClick = onScan)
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
        // The suggestion rows, shared by the attached card and the
        // fullscreen list (Chrome on a phone): the page row, the
        // search row, "Recent searches", history rows, engine
        // completions. One definition, two containers — the rows
        // must never drift apart.
        val suggestionsContent: @Composable () -> Unit = {
                    if (query.isNotEmpty()) {
                        // 1. The page suggestion — the top history /
                        // bookmark match, or the typed text itself when
                        // nothing matches (title and URL mirror the bar,
                        // as in the preview). Row tap navigates; the
                        // Share / Copy / Edit actions never trigger it.
                        val pageSuggestion = historyRows.firstOrNull()
                        val pageTitle = pageSuggestion?.title?.ifBlank { pageSuggestion.url } ?: query
                        val pageUrl = pageSuggestion?.url ?: query
                        OmniboxPageRow(
                            title = pageTitle, url = pageUrl, state = state, urlRed = urlRed,
                            onOpen = {
                                if (pageSuggestion != null) navigate(pageUrl) else submit(query)
                            },
                            onEdit = { editUrl ->
                                field = TextFieldValue(editUrl, selection = TextRange(editUrl.length))
                                suggestions = state.omniboxSuggestions(editUrl)
                            },
                        )
                        // The card's only divider — inset from the text
                        // column (preview spec: 60dp).
                        Box(
                            Modifier.fillMaxWidth().height(1.dp)
                                .padding(start = 60.dp).background(c.line),
                        )
                        // 2. The typed query as a search row — magnifier,
                        // full text wrapping over two lines, no ellipsis.
                        OmniboxSearchRow(query = query, onSubmit = { submit(query) })
                    } else if (isPage) {
                        // Edit mode, empty query (preview state 4):
                        // the current page as the page row, then the
                        // full URL as a search row, then the recent
                        // pages. No tiles, no "Recent searches"
                        // heading — those belong to the NTP.
                        val pageUrl = state.pageUrl.orEmpty()
                        val pageTitle = state.currentBrowserTab?.title
                            ?.takeIf { it.isNotBlank() && it != "New tab" }
                            ?: pageUrl
                        OmniboxPageRow(
                            title = pageTitle, url = pageUrl, state = state, urlRed = urlRed,
                            onOpen = { closeAndClear() },
                            onEdit = { editUrl ->
                                field = TextFieldValue(editUrl, selection = TextRange(editUrl.length))
                                suggestions = state.omniboxSuggestions(editUrl)
                            },
                        )
                        Box(
                            Modifier.fillMaxWidth().height(1.dp)
                                .padding(start = 60.dp).background(c.line),
                        )
                        OmniboxSearchRow(query = pageUrl, onSubmit = { submit(pageUrl) })
                    } else {
                        // Focused NTP, empty query (preview state 2):
                        // the top recent page as the page row, then
                        // the Most Visited tiles, then the "Recent
                        // searches" heading over the recent pages.
                        val top = historyRows.firstOrNull()
                        if (top != null) {
                            OmniboxPageRow(
                                title = top.title.ifBlank { top.url }, url = top.url,
                                state = state, urlRed = urlRed,
                                onOpen = { navigate(top.url) },
                                onEdit = { editUrl ->
                                    field = TextFieldValue(editUrl, selection = TextRange(editUrl.length))
                                    suggestions = state.omniboxSuggestions(editUrl)
                                },
                            )
                            Box(
                                Modifier.fillMaxWidth().height(1.dp)
                                    .padding(start = 60.dp).background(c.line),
                            )
                        }
                        // No tiles in the fullscreen state (Chrome
                        // shows none there) — tiles stay on the NTP.
                        if (!fullscreen && state.mostVisitedEnabled) {
                            val tiles = state.mostVisitedTiles()
                            if (tiles.isNotEmpty()) {
                                MostVisitedTilesRow(state = state, tiles = tiles)
                                Box(
                                    Modifier.fillMaxWidth().height(1.dp)
                                        .padding(start = 60.dp).background(c.line),
                                )
                            }
                        }
                        if (historyRows.isNotEmpty()) {
                            Text(
                                "Recent searches", color = c.mute, fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
                            )
                        }
                    }
                    // 3. History rows — row tap navigates, the ↖ arrow
                    // fills the query into the omnibox. While typing,
                    // the top match already showed as the page row, so
                    // it is skipped here; with an empty query on the
                    // NTP the top recent page is the page row, so it
                    // is skipped here too; on a page the current page
                    // row is the live URL, so all recent pages show.
                    val plainRows = when {
                        query.isNotEmpty() -> historyRows.drop(1)
                        !isPage -> historyRows.drop(1)
                        else -> historyRows
                    }
                    for (suggestion in plainRows) {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                navigate(suggestion.url)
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
        // Two containers, one row definition (above): the
        // fullscreen list (Chrome on a phone — full-width,
        // scrollable, no card chrome, no tiles) or the attached
        // card (the approved preview). Both show only while
        // focused with anything to show (dropdownOpen).
        if (fullscreen) {
            if (dropdownOpen) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState())
                        .testTag("omnibox-suggestions-list")
                        .clickable(
                            // Tap-blank closes: a tap on the empty
                            // area below the rows restores the normal
                            // screen (Chrome's tap-outside). Rows
                            // consume their own taps. No ripple — the
                            // background is just background.
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { closeAndClear() },
                ) {
                    suggestionsContent()
                }
            }
        } else {
            // ONE continuous card attached under the bar (9dp gap,
            // 22dp radius — the approved preview). Chrome's menu timing:
            // fades in over 150 ms and expands over 200 ms; out over
            // 100/150 ms. No floating pill, no clipboard row — the
            // clipboard is never read.
            AnimatedVisibility(
                visible = dropdownOpen,
                enter = fadeIn(tween(150)) + expandVertically(tween(200)),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(150)),
            ) {
                Column {
                    Spacer(Modifier.height(9.dp))
                    Column(
                        Modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(22.dp))
                            .clip(RoundedCornerShape(22.dp)).background(c.card)
                            .padding(vertical = 6.dp)
                            .testTag("omnibox-suggestions-card"),
                    ) {
                        suggestionsContent()
                    }
                }
            }
        }
    }
}

/**
 * The page row (globe, bold title, Chrome-red URL, Share / Copy /
 * Edit) — the first row of the attached card. Row tap navigates
 * (or, on the current-page row, just closes); the actions never
 * trigger the row. Edit fills the field with the row's URL so it
 * can be edited (Chrome's pencil).
 */
@Composable
private fun OmniboxPageRow(
    title: String,
    url: String,
    state: NeoState,
    urlRed: Color,
    onOpen: () -> Unit,
    onEdit: (String) -> Unit,
) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().testTag("omnibox-page-row").clickable(onClick = onOpen)
            .padding(start = 14.dp, end = 10.dp, top = 15.dp, bottom = 15.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        Ico(NeoIcon.Globe, size = 28.dp, tint = c.mute)
        Column(Modifier.weight(1f)) {
            Text(
                title, color = c.ink, fontSize = 16.5.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                url, color = urlRed, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        // Actions only for a real URL (never for a search phrase):
        // Share, Copy, Edit, in that order, 42dp targets, no gaps
        // between them so the title keeps its room.
        if (looksLikeUrl(url)) {
            Row {
                IconBtn(
                    NeoIcon.Share, "Share link",
                    onClick = { state.sharePageLink(url, title) },
                    tint = c.ink, size = 42.dp,
                )
                IconBtn(
                    NeoIcon.Copy, "Copy link",
                    onClick = { state.copyPageLink(url) },
                    tint = c.ink, size = 42.dp,
                )
                IconBtn(
                    NeoIcon.Edit, "Edit address",
                    onClick = { onEdit(url) },
                    tint = c.ink, size = 42.dp,
                )
            }
        }
    }
}

/** The typed query (or full URL) as a search row — magnifier, full text wrapping over two lines. */
@Composable
private fun OmniboxSearchRow(query: String, onSubmit: () -> Unit) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().testTag("omnibox-search-row").clickable(onClick = onSubmit)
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
