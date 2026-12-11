package com.neodm.ui.screens

import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.neodm.ui.components.*
import com.neodm.ui.model.CloudflareIssueInfo
import com.neodm.ui.model.DiscoverArticle
import com.neodm.ui.model.HideElementConfirmInfo
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.ChromeTheme
import com.neodm.ui.theme.Neo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * THE browser screen (spec 016, §3 — one persistent screen, the 1DM
 * model; Chrome shape per spec 018 §1 / spec 019 §4, Lane G4 Chrome
 * parity). The content area swaps between the home content (NTP) and
 * the current tab's WebView. Searching navigates the CURRENT tab's
 * WebView in place — the home never disappears to a separate "search
 * page" and the page never opens as a different screen.
 *
 * The whole browser subtree wears the Chrome theme ([ChromeTheme]:
 * neutral palette + Roboto) — Downloads, Settings and the other app
 * screens keep the NeoDM tokens. On the NTP the toolbar IS the
 * omnibox (Chrome's fakebox; tapping it focuses the real omnibox);
 * on a page the toolbar is the page omnibox + Share + tab count +
 * menu. No Back arrow (system back), no bottom nav. The tab
 * switcher is the Chrome grid ([TabSwitcherScreen]) as a full-screen
 * overlay that fades in over the browser (Fade Through) — the
 * browser stays composed underneath so the WebView is not torn
 * down by opening the switcher.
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
    ChromeTheme {
        BrowserScreenChrome(state, pageContent, modifier)
    }
}

@Composable
private fun BrowserScreenChrome(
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

    // Chrome's loadbar, smoothed: the engine's pageProgress jumps in
    // steps; the 200 ms tween turns it into Chrome's smooth 2.5dp
    // accent line instead of a flickering bar.
    val progress by animateFloatAsState(
        targetValue = state.pageProgress.coerceIn(0f, 1f),
        animationSpec = tween(200), label = "page-progress",
    )

    Box(Modifier.fillMaxSize()) {
        // Chrome-parity fullscreen omnibox: tapping the bar switches
        // the WHOLE screen (Chrome on a phone) — the bar + the
        // suggestion list only. The normal toolbar, progress, download
        // row and content are not composed while it is open, so the
        // tab/menu buttons, the NTP tiles/Discover and the WebView
        // are genuinely gone, not just covered. The switch fades
        // (150/100 ms, the menu timing); closing restores the normal
        // screen exactly. The bottom nav lives in NeoDmApp, outside
        // this screen, so it stays visible throughout.
        AnimatedVisibility(
            visible = state.omniboxOpen,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(100)),
            modifier = Modifier.fillMaxSize(),
        ) {
            FullscreenOmnibox(state)
        }
        if (!state.omniboxOpen) {
            Column(Modifier.fillMaxSize().background(if (incognitoNtp) c.panel else c.bg)) {
                // F-19: the find bar REPLACES the toolbar while it is open
                // (Chrome's behaviour) instead of stacking under it — at
                // most one slim progress strip + one row ever sit under the
                // bar.
                if (state.findBarOpen) FindBar(state)
                else if (isPage) BrowserToolbar(state, isPage)
                else NtpTopRow(state, incognitoNtp)
                if (progress > 0f) {
                    Box(Modifier.fillMaxWidth(progress).height(2.5.dp).background(c.pri))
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
                // Lane F (VS Engine): the floating Videos chip — visible
                // only while the current tab has detected videos; opens
                // the picker sheet. Page tabs only (the NTP has no videos).
                if (isPage) {
                    VsVideosChip(state, modifier = Modifier.align(Alignment.BottomEnd))
                }
            }
        }
        }

    // The grid tab switcher (spec 019 §4, Lane G4): a true full-screen
    // overlay over the browser — a sibling of the browser Column in
    // the outer Box, NOT a row inside the Column (a row inside the
    // Column loses the toolbar's height, so the switcher never gets
    // the full screen and rows below the fold are unreachable). The
    // browser stays composed underneath. Material Fade Through:
    // fades in + scales 96%→100% over 200 ms, fades out over 150 ms.
    // Back closes it (NeoDmApp's BackHandler sets tabsOpen = false).
    AnimatedVisibility(
        visible = state.tabsOpen,
        enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.96f),
        exit = fadeOut(tween(150)),
        modifier = Modifier.fillMaxSize(),
    ) {
        TabSwitcherScreen(state, modifier)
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
}

/**
 * The NTP toolbar (Lane G4 — Chrome's new-tab toolbar): the fakebox
 * omnibox pill (engine mark + "Search <Engine> or type URL" + mic +
 * Lens) + the tab-count square + the overflow menu. The fakebox is
 * a display pill, not a field — tapping it opens the fullscreen
 * omnibox ([NeoState.omniboxOpen], Chrome's zero-suggest screen:
 * the bar + the suggestion list only, no toolbar buttons, no NTP
 * content below). No Back arrow, no Home, no bottom nav — system
 * back (Chrome's NTP).
 */
@Composable
private fun NtpTopRow(state: NeoState, incognito: Boolean = false) {
    // The incognito NTP stays dark (spec 021 A-08) — the toolbar
    // matches the dark panel, not the light page background.
    val toolbarBg = if (incognito) Neo.colors.panel else Neo.colors.bg
    Row(
        Modifier.fillMaxWidth().background(toolbarBg).statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        NtpFakebox(state, onTap = { state.omniboxOpen = true }, modifier = Modifier.weight(1f))
        TabCountButton(state)
        IconBtn(NeoIcon.Dots, "Browser menu", onClick = { state.menuOpen = true })
    }
}

/**
 * The fullscreen omnibox (Chrome on a phone): the whole screen
 * switches to it when the bar is tapped — the omnibox row on top
 * ("+" new-tab button, the focused field, Lens on the NTP) and
 * below it only the full-width, scrollable suggestion list. No
 * tab-count button, no menu, no share, no NTP content, no WebView
 * below — the normal screen is not composed while this is open
 * (BrowserScreenChrome), so those elements are genuinely gone.
 * The bottom nav is outside this screen (NeoDmApp) and stays.
 *
 * The handover machinery (Lane G4 gate fix) lives here, with the
 * bar it guards: the focused bar's onFocusChanged fires once on
 * attach with the current state (false) — that initial event is
 * NOT a blur (hadFocus); the handover tap can produce one
 * spurious blur while focus settles, swallowed once per open
 * (settleBlurs) with a refocus bump so the field ends up focused
 * instead of stranded open-but-unfocused. Closing is explicit,
 * never the blur (a dispose-blur on rotation must not close it):
 * a row tap / submit / back / tap-blank calls onClose, and
 * handleBack closes it from the system back key.
 */
@Composable
private fun FullscreenOmnibox(state: NeoState) {
    // Whether the bar has actually been focused since it opened
    // (see above — the attach event is not a blur).
    var hadFocus by remember { mutableStateOf(false) }
    // One settle-blur allowance per open (see above).
    var settleBlurs by remember { mutableIntStateOf(1) }
    // Bumped when a settle blur is swallowed, so the bar
    // re-requests focus.
    var refocusTick by remember { mutableIntStateOf(0) }
    Column(
        Modifier.fillMaxSize().background(Neo.colors.bg).statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        OmniboxBar(
            state, showLock = state.pageUrl != null, autoFocus = true,
            refocusTick = refocusTick,
            onFocusChange = { focused ->
                if (focused) hadFocus = true
                else if (hadFocus && settleBlurs > 0) {
                    settleBlurs--
                    refocusTick++
                }
            },
            fullscreen = true,
            onClose = { state.omniboxOpen = false },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The NTP fakebox (Lane G4 — Chrome's new-tab omnibox): the
 * search-engine mark + "Search <Engine> or type URL" + mic + Lens,
 * in the Chrome omnibox tone. It is a display pill — tapping it
 * opens the real omnibox, focused. Mic opens voice search; Lens
 * opens the QR scanner (the omnibox's own scan action).
 */
@Composable
private fun NtpFakebox(state: NeoState, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val c = Neo.colors
    val isGoogle = state.searchEngineId.equals("google", ignoreCase = true)
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(999.dp)).background(c.tone)
            .clickable(onClick = onTap)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isGoogle) {
            Text(
                "G", color = c.ink, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        } else {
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
        Text(
            "Search ${state.searchEngineName()} or type URL",
            color = c.mute, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconBtn(NeoIcon.Mic, "Voice search", onClick = { state.requestVoiceSearch() }, tint = c.mute)
        IconBtn(NeoIcon.Scan, "Scan QR code", onClick = { state.qrScannerOpen = true }, tint = c.mute)
    }
}

/**
 * The one toolbar, page state only (spec 016, §3; Lane G4 Chrome
 * parity): the omnibox + the Share shortcut (the preview's toolbar
 * shortcut) + the tab count + Menu. No Back arrow — Chrome has none
 * in the toolbar; system back goes back (NeoDmApp's BackHandler).
 * The omnibox keeps a guaranteed minimum width so the field can
 * never starve to ~0 px (sim run 5 S07). The Share shortcut hides
 * while the destination has not landed (no URL to share yet).
 */
@Composable
private fun BrowserToolbar(state: NeoState, isPage: Boolean) {
    // isPage comes from BrowserScreen (spec 020): a target=_blank
    // tab whose destination has not landed yet IS a page tab — its
    // toolbar shows the page omnibox (lock + placeholder), not the
    // home variant (G + mic + scan). The toolbar must not recompute
    // "page" from pageUrl alone.
    Row(
        Modifier.fillMaxWidth().background(Neo.colors.bg).statusBarsPadding()
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // F-01: the omnibox is the one control that must never
        // shrink to zero — weight(1f) for the share of the row, plus
        // a hard 48dp floor so a future control can never starve it.
        // Tapping the bar opens the fullscreen omnibox (Chrome on a
        // phone) — the focus edge is the trigger; the blur edge is
        // ignored here (the bar is disposed by the switch, and its
        // dispose-blur must not close what the focus just opened).
        OmniboxBar(
            state, showLock = isPage, modifier = Modifier.weight(1f).widthIn(min = 48.dp),
            onFocusChange = { focused -> if (focused) state.omniboxOpen = true },
        )
        // Chrome's toolbar shortcut (preview default: Share) — the
        // current page's share action, one tap away.
        val pageUrl = state.pageUrl
        if (pageUrl != null) {
            IconBtn(
                NeoIcon.Share, "Share",
                onClick = {
                    state.sharePageLink(pageUrl, state.currentBrowserTab?.title)
                },
            )
        }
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
 * The tab-count button (spec 018 §1.1; Lane G4 Chrome parity):
 * Chrome's rounded square OUTLINE with the number only — no "Tabs"
 * label, no grid icon, no filled card. Tapping it opens the grid
 * switcher. While an incognito tab is current (spec 021 A-08) the
 * number is replaced by the Ghost — the mode is visible in the
 * toolbar at all times, not only on the NTP.
 */
@Composable
private fun TabCountButton(state: NeoState) {
    val c = Neo.colors
    val isIncognito = state.currentBrowserTab?.isIncognito == true
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(8.dp))
            .border(2.dp, c.line, RoundedCornerShape(8.dp))
            .testTag("tab-count-button")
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
 * The home content (Lane G4 — Chrome's NTP): the one-tap Incognito
 * chip below the toolbar, the history-derived Most Visited tiles
 * (horizontally scrollable, long-press to remove), and the real
 * Discover feed — nothing else. No logo, no hero search bar (the
 * toolbar above IS the omnibox), no fixed shortcuts. The incognito
 * NTP below is unchanged in shape (Ghost + text) but has no hero
 * omnibox either — the toolbar is the omnibox there too.
 */
@Composable
private fun BrowserHomeContent(state: NeoState, incognito: Boolean = false) {
    val c = Neo.colors
    // The incognito NTP (spec 021 A-08): Chrome's dark variant — the
    // Ghost, "You've gone Incognito", one line of explanation. No
    // shortcuts, no Discover feed: both are history-derived, and
    // history must not leak into an incognito tab (A-02).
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
        }
        return
    }
    var customizeOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(c.bg)) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
        ) {
            // Chrome 141 one-tap Incognito chip below the address bar.
            IncognitoChip(state)
            // Most Visited tiles — history-derived, horizontally
            // scrollable, long-press to remove (Chrome's NTP).
            if (state.mostVisitedEnabled) {
                val tiles = state.mostVisitedTiles()
                if (tiles.isNotEmpty()) {
                    MostVisitedTilesRow(
                        state = state, tiles = tiles,
                        modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                    )
                }
            }
            // Discover — real news (Google News RSS), never sample
            // headlines. The section hides while loading and on any
            // failure, like Chrome with the feed off.
            if (state.discoverFeedEnabled) {
                DiscoverSection(
                    state, onCustomize = { customizeOpen = true },
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                )
            }
        }
        // "Customize Chrome" — the floating pill bottom-right
        // (preview). Hidden while its sheet is open.
        if (!customizeOpen) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp)
                    .height(40.dp).shadow(4.dp, RoundedCornerShape(999.dp))
                    .clip(RoundedCornerShape(999.dp)).background(c.card)
                    .border(1.dp, c.line, RoundedCornerShape(999.dp))
                    .clickable { customizeOpen = true }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Ico(NeoIcon.Edit, size = 16.dp, tint = c.pri, description = null)
                Text("Customize Chrome", color = c.pri, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (customizeOpen) {
            CustomizeChromeSheet(state, onDismiss = { customizeOpen = false })
        }
    }
}

/**
 * Chrome 141 one-tap Incognito chip below the address bar (preview):
 * a 38dp surface pill — Ghost + "Incognito" — that opens a new
 * incognito tab.
 */
@Composable
private fun IncognitoChip(state: NeoState, modifier: Modifier = Modifier) {
    Row(
        modifier.height(38.dp).clip(RoundedCornerShape(999.dp)).background(Neo.colors.card)
            .border(1.dp, Neo.colors.line, RoundedCornerShape(999.dp))
            .clickable { state.openIncognitoTab() }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Ico(NeoIcon.Ghost, size = 18.dp, tint = Neo.colors.ink, description = null)
        Text("Incognito", fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * Chrome's Most Visited row (Lane G4): one 56dp round favicon tile
 * per host, horizontally scrollable, label below. Long-press removes
 * the tile (Chrome's Remove); tap opens the page. Shared by the NTP
 * and the focused omnibox's suggestions card.
 */
@Composable
internal fun MostVisitedTilesRow(
    state: NeoState,
    tiles: List<NeoState.MostVisitedTile>,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(tiles, key = { it.host }) { tile ->
            MostVisitedTile(state = state, tile = tile)
        }
    }
}

@Composable
private fun MostVisitedTile(state: NeoState, tile: NeoState.MostVisitedTile) {
    LaunchedEffect(tile.url) { state.requestUrlFavicon(tile.url, tile.title) }
    val favicon = state.urlFavicons[tile.url]
    Column(
        Modifier.width(78.dp).clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { state.openUrl(tile.url) },
                onLongClick = {
                    state.removeMostVisitedTile(tile.host)
                    state.toast("Removed from Most visited")
                },
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(Neo.colors.card)
                .border(1.dp, Neo.colors.line, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (favicon != null) {
                Image(
                    favicon, contentDescription = null,
                    modifier = Modifier.size(56.dp).clip(CircleShape),
                )
            } else {
                Text(
                    tile.title.take(1).uppercase(), color = Neo.colors.ink, fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            tile.title, fontSize = 11.5.sp, color = Neo.colors.mute,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The Discover feed section (Lane G4 — Chrome's NTP Discover):
 * "Discover" heading + the ⋮ that opens Customize Chrome, then one
 * card per real article. Loads once when the NTP shows (history
 * must be loaded first). While loading, or on any failure, the
 * section hides entirely — never a spinner card, never sample
 * headlines.
 */
@Composable
private fun DiscoverSection(
    state: NeoState,
    onCustomize: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    LaunchedEffect(state.historyLoaded, state.discoverFeedEnabled) {
        if (state.discoverFeedEnabled && state.historyLoaded) state.loadDiscoverFeed()
    }
    if (!state.discoverLoaded || state.discoverArticles.isEmpty()) return
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Discover", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            IconBtn(NeoIcon.Dots, "Customize Discover", onClick = onCustomize, tint = c.mute)
        }
        Spacer(Modifier.height(10.dp))
        for (article in state.discoverArticles) {
            DiscoverCard(article, state)
            Spacer(Modifier.height(10.dp))
        }
    }
}

/**
 * One Discover card (preview: 18dp radius): the source favicon in
 * a round tile, the title (two lines), and "Source · 2h ago".
 * No thumbnail — :app has no image loader, and a fake gradient
 * thumb would be mock content. Tap opens the article.
 */
@Composable
private fun DiscoverCard(article: DiscoverArticle, state: NeoState) {
    val c = Neo.colors
    LaunchedEffect(article.sourceUrl) {
        if (article.sourceUrl.isNotBlank()) state.requestUrlFavicon(article.sourceUrl, article.source)
    }
    val favicon = state.urlFavicons[article.sourceUrl]
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card)
            .clickable { state.openUrl(article.url) }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(c.tone),
            contentAlignment = Alignment.Center,
        ) {
            if (favicon != null) {
                Image(
                    favicon, contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(CircleShape),
                )
            } else {
                Text(
                    article.source.take(1).uppercase(), color = c.ink, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                article.title, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 20.sp,
            )
            Text(
                buildString {
                    if (article.source.isNotBlank()) append(article.source)
                    val rel = relativeTime(article.publishedAt)
                    if (rel.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(rel)
                    }
                },
                color = c.mute, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** "2h ago" / "45m ago" / "Yesterday" / "10 Dec" — the Discover card's time. Empty when unknown. */
private fun relativeTime(publishedAt: Long): String {
    if (publishedAt <= 0L) return ""
    val diff = System.currentTimeMillis() - publishedAt
    if (diff < 0) return ""
    val minutes = diff / 60_000
    if (minutes < 1) return "Just now"
    if (minutes < 60) return "${minutes}m ago"
    val hours = minutes / 60
    if (hours < 24) return "${hours}h ago"
    val days = hours / 24
    if (days == 1L) return "Yesterday"
    if (days < 7) return "$days days ago"
    return SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(publishedAt))
}

/**
 * The "Customize Chrome" sheet (preview): a bottom sheet with the
 * two NTP toggles — Discover feed and Most Visited. Slides up over
 * 200 ms (Chrome's sheet motion) on a fading scrim; tapping the
 * scrim or Done closes it. The toggles are in-memory for this lane
 * (no persisted store yet — see the report).
 */
@Composable
private fun CustomizeChromeSheet(state: NeoState, onDismiss: () -> Unit) {
    val c = Neo.colors
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f))
                .clickable(onClick = onDismiss),
        )
        AnimatedVisibility(
            visible = true,
            enter = fadeIn(tween(200)) + androidx.compose.animation.slideInVertically(
                initialOffsetY = { it }, animationSpec = tween(200),
            ),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(c.card)
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
            ) {
                Box(
                    Modifier.size(36.dp, 4.dp).clip(CircleShape).background(c.line)
                        .align(Alignment.CenterHorizontally),
                )
                Text(
                    "Customize Chrome", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                )
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp)
                        .clickable { state.discoverFeedEnabled = !state.discoverFeedEnabled },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Show Discover feed", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    NeoSwitch(checked = state.discoverFeedEnabled)
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp)
                        .clickable { state.mostVisitedEnabled = !state.mostVisitedEnabled },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Show Most Visited", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    NeoSwitch(checked = state.mostVisitedEnabled)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Done", color = c.pri, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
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
