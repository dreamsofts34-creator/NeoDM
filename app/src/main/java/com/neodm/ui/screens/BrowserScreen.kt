package com.neodm.ui.screens

import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.neodm.ui.components.*
import com.neodm.ui.model.CloudflareIssueInfo
import com.neodm.ui.model.HideElementConfirmInfo
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SearchEngines
import com.neodm.ui.theme.Neo

/**
 * THE browser screen (spec 016, §3 — one persistent screen, the 1DM
 * model; Chrome shape per spec 018 §1 / spec 019 §4). The content
 * area swaps between the home content (NTP) and the current tab's
 * WebView. Searching navigates the CURRENT tab's WebView in place —
 * the home never disappears to a separate "search page" and the page
 * never opens as a different screen.
 *
 * One omnibox per state, never two (§4.4): on the NTP the omnibox is
 * the hero and the top row carries no omnibox (Home, avatar, tab
 * count, menu — Chrome's NTP top row); on a page the omnibox is the
 * top bar (address bar). The tab switcher is the Chrome grid
 * ([TabSwitcherScreen]) — the drawer is gone (spec 019 §4).
 *
 * Fullscreen video fills the whole browser screen (the toolbar hides
 * with it — Chrome's behaviour); back exits fullscreen first (the
 * BackHandler in NeoDmApp).
 */
@Composable
fun BrowserScreen(
    state: NeoState,
    pageContent: @Composable (url: String) -> Unit = { SamplePage() },
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    // A page tab shows its WebView; a target=_blank tab whose
    // destination has not landed yet (spec 020) shows its WebView
    // too — never the NTP — so the transport can be delivered to a
    // live, hosted view. Anything else is the NTP.
    val isPage = state.pageUrl != null || state.pageTabPending

    // The incognito NTP (spec 021 A-08): the current tab is incognito
    // and shows the NTP — the whole surface goes dark so the mode is
    // unmistakable (Chrome's incognito NTP).
    val incognitoNtp = !isPage && state.currentBrowserTab?.isIncognito == true

    // Fullscreen video: the page content (whose fullscreen branch
    // shows the custom view) fills the whole screen.
    if (state.fullscreenActive && isPage) {
        Box(modifier.fillMaxSize().background(c.bg)) {
            pageContent(state.pageUrl ?: "")
        }
        return
    }

    // The grid tab switcher (spec 019 §4): a full-screen surface over
    // the browser, not a drawer. Back closes it (NeoDmApp's
    // BackHandler sets tabsOpen = false).
    if (state.tabsOpen) {
        TabSwitcherScreen(state, modifier)
        return
    }

    Column(Modifier.fillMaxSize().background(if (incognitoNtp) c.panel else c.bg)) {
        // F-19: the find bar REPLACES the toolbar while it is open
        // (Chrome's behaviour) instead of stacking under it — at
        // most one slim progress strip + one row ever sit under the
        // bar.
        if (state.findBarOpen) FindBar(state)
        else if (isPage) BrowserToolbar(state, isPage)
        else NtpTopRow(state, incognitoNtp)
        if (state.pageProgress > 0f) {
            Box(Modifier.fillMaxWidth(state.pageProgress.coerceIn(0f, 1f)).height(3.dp).background(c.pri))
        }
        // F-19: ONE row under the toolbar, ever. The blob row and
        // the engine row are the same component with a different
        // label — a blob in progress wins the slot, otherwise the
        // most recently started running engine download shows.
        val blob = state.blobDownloadProgress
        if (blob != null) {
            DownloadProgressRow(
                label = if (blob.filename.isBlank()) blob.phase else "${blob.phase} ${blob.filename}",
                percent = blob.percent,
                onOpen = null,
            )
        } else {
            state.activeDownload?.let { download ->
                val activeCount = state.activeDownloadCount
                DownloadProgressRow(
                    label = buildString {
                        append("Downloading ${download.name}")
                        if (activeCount > 1) append(" · $activeCount downloading")
                    },
                    percent = download.progress.toInt(),
                    onOpen = { state.go(NavTab.Downloads) },
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (isPage) {
                pageContent(state.pageUrl ?: "")
                // A failed load says so (spec 016 addendum)
                // instead of going blank white.
                state.pageError?.let { error ->
                    PageErrorCard(
                        error = error,
                        onRetry = { state.retryPageError() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // A dead renderer says so (spec 023 B-04 — Chrome's
                // "Aw, Snap!"): a persistent card with Reload, never
                // a silent blank tab and never a toast that vanishes
                // while the page stays dead.
                state.tabCrashed?.let { crashed ->
                    CrashedTabCard(
                        crashed = crashed,
                        onReload = { state.reloadCrashedTab() },
                        onCloseTab = { state.closeCrashedTab() },
                        onCloseBrowser = { state.closeBrowser() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // An SSL error is Chrome's full-page interstitial
                // (spec 021 A-07), not a dialog — it covers the page
                // until the user chooses.
                state.sslErrorRequest?.let { info ->
                    SslErrorInterstitial(
                        info = info,
                        onBackToSafety = { state.answerSslError(false) },
                        onProceed = { state.answerSslError(true) },
                        onAlwaysIgnore = { state.answerSslErrorAlwaysIgnore() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // The capture notification (spec 016, §6): the
                // 1DM journey's entry, top-right of the browser
                // screen — not a floating button over the page,
                // not a feed card.
                if (state.captureNotificationVisible) {
                    CaptureNotification(
                        label = state.detectedMedia.firstOrNull()
                            ?.let { com.neodm.ui.model.fileNameOf(it.url) }
                            ?: "Media found",
                        count = state.detectedMedia.size,
                        onClick = { state.openCaptureNotification() },
                        onDismiss = { state.dismissCaptureNotification() },
                        modifier = Modifier.align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp),
                    )
                }
                // The hide-element picker (spec 025 Batch D, §19):
                // a banner over the page while the user taps an
                // element to hide it — Cancel stops the picker.
                if (state.hideElementPickerActive) {
                    HideElementPickerBanner(
                        onCancel = { state.stopHideElementPicker() },
                        modifier = Modifier.align(Alignment.TopCenter)
                            .padding(top = 10.dp),
                    )
                }
            } else {
                BrowserHomeContent(state, incognitoNtp)
            }
        }
    }

    // The Cloudflare-issue dialog (spec 025 Batch D, UX-34): a
    // challenge page was detected — a live preview of the page
    // (so the user can complete the check) + Reload page.
    state.cloudflareIssue?.let { issue ->
        CloudflareIssueDialog(
            info = issue,
            onDismiss = { state.dismissCloudflareIssue() },
            onReloadPage = {
                state.dismissCloudflareIssue()
                state.reloadPage()
            },
        )
    }

    // The hide-element confirm dialog (spec 025 Batch D, §19):
    // the picker reported a selector — confirm adds the
    // `domain##selector` manual rule.
    state.hideElementConfirm?.let { confirm ->
        HideElementConfirmDialog(
            info = confirm,
            onHide = { state.confirmHideElement() },
            onDismiss = { state.dismissHideElementConfirm() },
        )
    }
}

/**
 * The NTP top row (spec 018 §1.1 — Chrome's new-tab top row, no
 * omnibox here): Home, the tab count (a rounded square with the
 * number only), the overflow menu. The "N" avatar is gone (round-1
 * simplification, F-14): it promised an account that does not exist.
 * On the incognito NTP (spec 021 A-08) the row is dark with light
 * icons.
 */
@Composable
private fun NtpTopRow(state: NeoState, incognito: Boolean = false) {
    val rowBg = if (incognito) Neo.colors.panel else Neo.colors.tone
    val iconTint = if (incognito) Neo.colors.onPanel else Neo.colors.ink
    Row(
        Modifier.fillMaxWidth().background(rowBg).statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(NeoIcon.Home, "Home", onClick = { state.goHome() }, tint = iconTint)
        Spacer(Modifier.weight(1f))
        TabCountButton(state)
        Spacer(Modifier.width(6.dp))
        IconBtn(NeoIcon.Dots, "Browser menu", onClick = { state.menuOpen = true }, tint = iconTint)
    }
}

/**
 * The one toolbar, page state only (spec 016, §3): Back (only when
 * the current tab can go back) + the omnibox + the tab count + Menu.
 * Round-1 simplification (F-01): Home and Forward are gone from the
 * toolbar entirely — Home is reached via a new tab / the tab
 * switcher / the NTP, Forward via Back long-press (the back/forward
 * history menu). Four controls, nothing else, and the omnibox keeps
 * a guaranteed minimum width so the field can never starve to ~0 px
 * again (sim run 5 S07): at 320dp with Back showing it measures
 * ≈168dp, at 360dp ≈208dp.
 */
@Composable
private fun BrowserToolbar(state: NeoState, isPage: Boolean) {
    // isPage comes from BrowserScreen (spec 020): a target=_blank
    // tab whose destination has not landed yet IS a page tab — its
    // toolbar shows the page omnibox (lock + placeholder), not the
    // home variant (G + mic + scan). The toolbar must not recompute
    // "page" from pageUrl alone.
    Row(
        Modifier.fillMaxWidth().background(Neo.colors.tone).statusBarsPadding()
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Back appears only when the current tab can go back — on a
        // fresh page there is nothing to go back to, and the
        // omnibox keeps its room. Long-press opens the tab's
        // back/forward history (Chrome's history menu).
        if (isPage && state.canGoBack) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                    .combinedClickable(
                        onClick = { state.goBack() },
                        onLongClick = { state.openBackForwardMenu() },
                    ),
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Back, description = "Back") }
        }
        // F-01: the omnibox is the one control that must never
        // shrink to zero — weight(1f) for the share of the row, plus
        // a hard 48dp floor so a future control can never starve it.
        OmniboxBar(state, showLock = isPage, modifier = Modifier.weight(1f).widthIn(min = 48.dp))
        TabCountButton(state)
        IconBtn(NeoIcon.Dots, "Browser menu", onClick = { state.menuOpen = true })
    }
}

/**
 * Chrome's tab-count label (spec 021 B-14): the raw count up to 99,
 * ":D" at 100+ — Chrome's smiley for a three-digit tab count, which
 * would not fit the button.
 */
fun tabCountLabel(count: Int): String = if (count >= 100) ":D" else "$count"

/**
 * The tab-count button (spec 018 §1.1): Chrome's rounded square
 * with the number only — no "Tabs" label, no grid icon. Tapping it
 * opens the grid switcher. Shared by the NTP top row and the page
 * toolbar. While an incognito tab is current (spec 021 A-08) the
 * number is replaced by the Ghost — the mode is visible in the
 * toolbar at all times, not only on the NTP.
 */
@Composable
private fun TabCountButton(state: NeoState) {
    val c = Neo.colors
    val isIncognito = state.currentBrowserTab?.isIncognito == true
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.card)
            .clickable { state.tabsOpen = true },
        contentAlignment = Alignment.Center,
    ) {
        if (isIncognito) {
            Ico(NeoIcon.Ghost, size = 22.dp, description = "Incognito tab")
        } else {
            Text(
                tabCountLabel(state.tabs.size), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/**
 * The home content (round-1 simplification, F-04 — the NTP in the
 * NeoDM theme): the logo, ONE 52dp search bar, and exactly 4
 * shortcuts — nothing else. No Discover feed, no scrolling shortcut
 * carousel, no Incognito pill. The incognito NTP below is unchanged.
 */
@Composable
private fun BrowserHomeContent(state: NeoState, incognito: Boolean = false) {
    val c = Neo.colors
    // The incognito NTP (spec 021 A-08): Chrome's dark variant — the
    // Ghost, "You've gone Incognito", one line of explanation, and
    // the hero omnibox only. No shortcuts, no Discover feed: both are
    // history-derived, and history must not leak into an incognito
    // tab (A-02).
    if (incognito) {
        Column(
            Modifier.fillMaxSize().background(c.panel)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 48.dp, bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Ico(NeoIcon.Ghost, size = 48.dp, tint = c.onPanel, description = "Incognito")
            Text(
                "You've gone Incognito",
                color = c.onPanel, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 20.dp, bottom = 12.dp),
            )
            Text(
                "Pages you view in this tab won't appear in your browser history " +
                    "or search history. Downloads and bookmarks are still saved.",
                color = c.onPanel, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp,
                modifier = Modifier.padding(bottom = 28.dp),
            )
            OmniboxBar(state)
        }
        return
    }
    val gradientEnd = with(LocalDensity.current) { 340.dp.toPx() }
    Box(
        Modifier.fillMaxSize().background(c.bg)
            .background(Brush.verticalGradient(listOf(c.tone, c.bg), startY = 0f, endY = gradientEnd)),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Round-1 simplification (F-04): logo + one search bar +
            // exactly 4 shortcuts, nothing else. No Discover feed, no
            // scrolling shortcut carousel + snap logic, no Incognito
            // pill — history lives in the History screen, incognito
            // in the menu + tab switcher.
            NtpLogo(Modifier.fillMaxWidth().padding(top = 48.dp))
            NtpSearchBar(state, Modifier.fillMaxWidth().padding(top = 30.dp))
            NtpShortcuts(state, Modifier.fillMaxWidth().padding(top = 30.dp))
        }
    }
}

/**
 * The NTP logo (round-1 simplification, F-04): the orange "N" mark +
 * the "NeoDM" wordmark + the "Browser & download manager" tagline,
 * centred. The mark is the logo — not an account avatar (F-14).
 */
@Composable
private fun NtpLogo(modifier: Modifier = Modifier) {
    val c = Neo.colors
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(c.pri),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "N", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold,
                )
            }
            Text(
                buildAnnotatedString {
                    append("Neo")
                    withStyle(SpanStyle(color = c.pri)) { append("DM") }
                },
                fontSize = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp,
                maxLines = 1,
            )
        }
        Text(
            "Browser & download manager", color = c.mute, fontSize = 13.sp,
            modifier = Modifier.padding(top = 7.dp),
        )
    }
}

/**
 * The NTP search bar (round-1 simplification, F-04): ONE 52dp bar —
 * a search icon, the field ("Search or enter URL"), and the orange
 * circular Go arrow. Typing here navigates the current tab in place,
 * exactly like the toolbar's omnibox; Go (or the keyboard Go key)
 * resolves the input with [SearchEngines.resolveInput] (a URL loads
 * directly, other text searches with the configured engine). No
 * suggestions dropdown here — the page toolbar's omnibox keeps the
 * full suggestion experience.
 */
@Composable
private fun NtpSearchBar(state: NeoState, modifier: Modifier = Modifier) {
    val c = Neo.colors
    var query by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    fun submit() {
        val input = query.trim()
        if (input.isEmpty()) return
        focusManager.clearFocus()
        state.openUrl(SearchEngines.resolveInput(state.searchEngineId, input))
    }
    Row(
        modifier.height(52.dp).shadow(4.dp, CircleShape).clip(CircleShape).background(c.card)
            .border(1.dp, c.line, CircleShape)
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Ico(NeoIcon.Search, size = 19.dp, tint = c.mute, description = null)
        BasicTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            textStyle = TextStyle(color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(c.pri),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { submit() }),
            modifier = Modifier.weight(1f).testTag("ntpSearchBar"),
            decorationBox = { inner ->
                if (query.isBlank()) {
                    Text(
                        "Search or enter URL", color = c.mute, fontSize = 15.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            },
        )
        Box(
            Modifier.size(38.dp).clip(CircleShape).background(c.pri)
                .clickable(onClick = { submit() }),
            contentAlignment = Alignment.Center,
        ) {
            Ico(NeoIcon.Forward, size = 18.dp, tint = Color.White, description = "Go")
        }
    }
}

/**
 * The NTP shortcuts (round-1 simplification, F-04): exactly 4, in
 * one static row — no scroll, no snap-to-tile logic, no "Add" tile.
 * YouTube, GitHub and Wikipedia show their real favicon (resolved
 * lazily through the host — [NeoState.requestUrlFavicon]); the
 * first-letter tile is only the while-loading fallback, never a
 * substitute for a known favicon (spec 023 B-06: a deliberate ink
 * tile with a cream letter). Downloads opens the Downloads tab.
 */
@Composable
private fun NtpShortcuts(state: NeoState, modifier: Modifier = Modifier) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        NtpShortcutTile(
            name = "YouTube", url = "https://www.youtube.com", state = state,
            modifier = Modifier.weight(1f),
        )
        NtpShortcutTile(
            name = "GitHub", url = "https://github.com", state = state,
            modifier = Modifier.weight(1f),
        )
        NtpShortcutTile(
            name = "Wikipedia", url = "https://www.wikipedia.org", state = state,
            modifier = Modifier.weight(1f),
        )
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                .clickable { state.go(NavTab.Downloads) }
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(50.dp).clip(RoundedCornerShape(17.dp)).background(Neo.colors.card)
                    .border(1.dp, Neo.colors.line, RoundedCornerShape(17.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Ico(NeoIcon.Down, size = 22.dp, tint = Neo.colors.pri, description = null)
            }
            Text("Downloads", fontSize = 11.5.sp, color = Neo.colors.mute, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
private fun NtpShortcutTile(name: String, url: String, state: NeoState, modifier: Modifier = Modifier) {
    LaunchedEffect(url) { state.requestUrlFavicon(url, name) }
    val favicon = state.urlFavicons[url]
    Column(
        modifier.clip(RoundedCornerShape(16.dp))
            .clickable { state.openUrl(url) }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(50.dp).clip(RoundedCornerShape(17.dp)).background(Neo.colors.card)
                .border(1.dp, Neo.colors.line, RoundedCornerShape(17.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (favicon != null) {
                Image(
                    favicon, contentDescription = null,
                    modifier = Modifier.size(50.dp).clip(RoundedCornerShape(17.dp)),
                )
            } else {
                Box(
                    Modifier.fillMaxSize().background(Neo.colors.panel),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name.take(1), color = Neo.colors.onPanel, fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Text(name, fontSize = 11.5.sp, color = Neo.colors.mute, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/**
 * The one download-progress row under the toolbar (round-1
 * simplification, F-19): the blob row (spec 021 A-17) and the engine
 * row (spec 021 B-11) are the SAME component with a different label
 * — phase + filename + percent over a thin bar. The caller picks
 * which label fills the single slot. [onOpen] is null for a blob
 * (not tappable); the engine row opens Downloads on tap (Chrome's
 * download bubble, NeoDM's row shape).
 */
@Composable
private fun DownloadProgressRow(label: String, percent: Int, onOpen: (() -> Unit)?) {
    val c = Neo.colors
    Column(
        Modifier.fillMaxWidth().background(c.tone)
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Ico(NeoIcon.Download, size = 18.dp, tint = c.pri, description = "Downloading")
            Text(
                label, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text(
                "$percent%", color = c.mute, fontSize = 13.sp,
                fontWeight = FontWeight.Medium, maxLines = 1,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(c.line),
        ) {
            Box(
                Modifier.fillMaxWidth((percent / 100f).coerceIn(0f, 1f))
                    .height(4.dp).background(c.pri),
            )
        }
    }
}

/**
 * Chrome's SSL interstitial (spec 021 A-07): a full-page warning
 * over the page — the site, the NET::ERR_ code, "Back to safety" as
 * the primary action, and "Advanced" revealing "Proceed anyway
 * (unsafe)". There is deliberately no "Remember my choice": a
 * bypass applies to this one load only and is never persisted.
 */
@Composable
private fun SslErrorInterstitial(
    info: com.neodm.ui.model.SslErrorInfo,
    onBackToSafety: () -> Unit,
    onProceed: () -> Unit,
    onAlwaysIgnore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    // Spec 022 (E-3): rememberSaveable — the expander must survive
    // rotation; plain remember collapses it when the composition is
    // disposed.
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.background(c.bg).padding(horizontal = 24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Ico(NeoIcon.Shield, size = 40.dp, tint = c.pri)
        Text(
            "Your connection is not private",
            fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
        )
        Text(
            "Attackers might be trying to steal your information from ${info.domain} " +
                "(for example, passwords, messages, or credit cards).",
            color = c.mute, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 19.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Text(
            info.code, color = c.mute, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 20.dp),
        )
        PrimaryButton("Back to safety", NeoIcon.Back, onClick = onBackToSafety)
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { advancedOpen = !advancedOpen }) {
            Text(if (advancedOpen) "Hide advanced" else "Advanced")
        }
        if (advancedOpen) {
            Text(
                info.message, color = c.mute, fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
            )
            TextButton(onClick = onProceed) { Text("Proceed anyway (unsafe)") }
            // Spec 025 H (§14): the third outcome — remember the
            // ignore for this site (only after this explicit tap).
            TextButton(onClick = onAlwaysIgnore) { Text("Always ignore for this site") }
        }
    }
}

/**
 * The failed-load state (spec 016 addendum): the URL, the real
 * reason, and a Retry — over the WebView area, so a load that fails
 * says so instead of going blank white. Spec 021 A-13: a friendly
 * message + the canonical ERR_ code + a Details expander with the
 * raw description, Chrome's shape.
 */
@Composable
private fun PageErrorCard(
    error: com.neodm.ui.model.PageErrorInfo,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    // Spec 022 (E-3): rememberSaveable, same as the SSL interstitial's
    // expander — the Details section must survive rotation.
    var detailsOpen by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.background(c.bg).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Ico(NeoIcon.Globe, size = 40.dp, tint = c.mute)
        Text(
            "Couldn't load this page",
            fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
        )
        Text(
            error.url, color = c.mute, fontSize = 13.sp, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Text(
            error.friendly, color = c.mute, fontSize = 13.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Text(
            error.code, color = c.mute, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        if (error.details != null) {
            TextButton(onClick = { detailsOpen = !detailsOpen }) {
                Text(if (detailsOpen) "Hide details" else "Details")
            }
            if (detailsOpen) {
                Text(
                    error.details, color = c.mute, fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }
        PrimaryButton("Retry", NeoIcon.Refresh, onClick = onRetry)
    }
}

/**
 * Chrome's "Aw, Snap!" (spec 023 B-04): the tab's renderer process
 * died. A persistent full-page card over the dead WebView — the
 * crashed page's URL (when known) and a Reload button that rebuilds
 * the tab. Never a blank tab, never a toast that vanishes while the
 * page stays dead. Shown until the user reloads, navigates, or
 * switches tabs (the host clears the state on all three).
 */
@Composable
private fun CrashedTabCard(
    crashed: com.neodm.ui.model.TabCrashedInfo,
    onReload: () -> Unit,
    onCloseTab: () -> Unit,
    onCloseBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    Column(
        modifier.background(c.bg).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Ico(NeoIcon.AlertTriangle, size = 40.dp, tint = c.pri)
        Text(
            "Aw, Snap!",
            fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
        )
        Text(
            "Something went wrong while displaying this page.",
            color = c.mute, fontSize = 13.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        crashed.url?.let { url ->
            Text(
                url, color = c.mute, fontSize = 13.sp, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        // Spec 025 H (§13): at the retry threshold the card offers
        // no Reload — only Close — so a crash-loop URL cannot loop
        // forever. Close tab and Close browser are always offered.
        if (crashed.canRetry) {
            PrimaryButton("Reload", NeoIcon.Refresh, onClick = onReload)
        }
        Row(
            modifier = Modifier.padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = onCloseTab) { Text("Close tab") }
            TextButton(onClick = onCloseBrowser) { Text("Close browser") }
        }
    }
}

/**
 * The Cloudflare-issue dialog (spec 025 Batch D, UX-34): a
 * challenge page was detected. A live preview of the page — a
 * small WebView (it shares the CookieManager, so completing the
 * check here sets the clearance cookie for the main tab, and
 * JavaScript is on because challenge pages need it) — with a
 * progress bar, plus Dismiss / Reload page. The preview is keyed
 * by URL so a new challenge reloads it.
 */
@Composable
private fun CloudflareIssueDialog(
    info: CloudflareIssueInfo,
    onDismiss: () -> Unit,
    onReloadPage: () -> Unit,
) {
    val c = Neo.colors
    var progress by remember { mutableStateOf(0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cloudflare check", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "This page is showing a Cloudflare security check. Complete it in the preview below, then reload the page.",
                    color = c.mute, fontSize = 13.sp,
                )
                if (info.title.isNotBlank()) {
                    Text(
                        info.title, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                key(info.url) {
                    AndroidView(
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = WebViewClient()
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView, newProgress: Int) {
                                        progress = newProgress
                                    }
                                }
                                loadUrl(info.url)
                            }
                        },
                        onRelease = { it.destroy() },
                        modifier = Modifier.fillMaxWidth().height(220.dp)
                            .clip(RoundedCornerShape(12.dp)).background(c.tone),
                    )
                }
                if (progress < 100) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onReloadPage) { Text("Reload page") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        },
    )
}

/**
 * The hide-element picker banner (spec 025 Batch D, §19): shown
 * over the page while the picker runs — Cancel stops it.
 */
@Composable
private fun HideElementPickerBanner(
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    Row(
        modifier = modifier.clip(RoundedCornerShape(24.dp)).background(c.panel)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Tap an element to hide it",
            color = c.onPanel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        )
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

/**
 * The hide-element confirm dialog (spec 025 Batch D, §19): the
 * picker reported a selector — confirm adds the
 * `domain##selector` manual rule (Batch C's composer).
 */
@Composable
private fun HideElementConfirmDialog(
    info: HideElementConfirmInfo,
    onHide: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hide this element?", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "This element will be hidden on ${info.domain}.",
                    color = c.mute, fontSize = 13.sp,
                )
                Text(
                    info.selector, color = c.ink, fontSize = 13.sp,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(c.tone).padding(10.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onHide) { Text("Hide") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
