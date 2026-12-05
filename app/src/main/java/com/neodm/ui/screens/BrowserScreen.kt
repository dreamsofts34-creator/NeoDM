package com.neodm.ui.screens

import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.neodm.ui.components.*
import com.neodm.ui.model.CloudflareIssueInfo
import com.neodm.ui.model.Download
import com.neodm.ui.model.HideElementConfirmInfo
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SubPage
import com.neodm.ui.model.hostOf
import com.neodm.ui.theme.Neo
import kotlinx.coroutines.delay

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
        if (isPage) BrowserToolbar(state, isPage) else NtpTopRow(state, incognitoNtp)
        if (state.pageProgress > 0f) {
            Box(Modifier.fillMaxWidth(state.pageProgress.coerceIn(0f, 1f)).height(3.dp).background(c.pri))
        }
        // A blob download in progress (spec 021 A-17): a determinate
        // row under the toolbar — phase + filename + percent + bar.
        state.blobDownloadProgress?.let { progress ->
            BlobDownloadProgressRow(progress)
        }
        // An engine download in progress (spec 021 B-11): the same
        // slot shows the most recently started running download —
        // name + percent + bar — and tapping it opens Downloads.
        state.activeDownload?.let { download ->
            ActiveDownloadProgressRow(
                download = download,
                activeCount = state.activeDownloadCount,
                onOpen = { state.go(NavTab.Downloads) },
            )
        }
        // Find in page: the Chrome-style find bar sits directly
        // under the toolbar while it is open.
        if (state.findBarOpen) FindBar(state)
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
 * omnibox here): Home, the profile avatar ("N"), the tab count (a
 * rounded square with the number only), the overflow menu. On the
 * incognito NTP (spec 021 A-08) the row is dark with light icons.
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
        Box(
            Modifier.size(36.dp).background(Neo.colors.pri, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("N", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(12.dp))
        TabCountButton(state)
        Spacer(Modifier.width(6.dp))
        IconBtn(NeoIcon.Dots, "Browser menu", onClick = { state.menuOpen = true }, tint = iconTint)
    }
}

/**
 * The one toolbar, page state only (spec 016, §3): Home + Back /
 * Forward (only when the current tab can move) + the omnibox + the
 * tab count + Menu. The "N" is NOT here — the toolbar is too narrow
 * for Home + Back + Forward + omnibox + N + Tabs + Menu at once.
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
        // Sim run 5 S07: on narrow widths (< 360 dp) the page
        // toolbar drops Home — Home + Back + TabCount + Menu left
        // only 126 dp for the omnibox, and lock + shield inside the
        // pill starved the field to 0 px. Home stays on >= 360 dp
        // widths and on the NTP top row (which has no omnibox).
        val narrow = LocalConfiguration.current.screenWidthDp < 360
        if (!(isPage && narrow)) {
            IconBtn(NeoIcon.Home, "Home", onClick = { state.goHome() })
        }
        // Back / Forward appear only when the current tab can move
        // that way — on a fresh page there is nothing to go back to,
        // and the omnibox keeps its room. Long-press opens the
        // tab's back/forward history (Chrome's history menu).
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
        if (isPage && state.canGoForward) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                    .combinedClickable(
                        onClick = { state.goForward() },
                        onLongClick = { state.openBackForwardMenu() },
                    ),
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Forward, description = "Forward") }
        }
        OmniboxBar(state, showLock = isPage, modifier = Modifier.weight(1f))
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
 * The home content (spec 018 §1 — Chrome's NTP in the NeoDM theme):
 * a modest logo, ONE hero omnibox, the "Incognito" pill, shortcuts
 * with real favicons, and the Discover feed (recent history). No
 * "Page grabber" pill — Chrome has none; the grabber stays in the
 * overflow menu and in the media-capture flow.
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
        ) {
            // Modest, Chrome-proportioned wordmark — not the old
            // 56sp giant with 64dp of top padding.
            NeoLogo(
                34.sp, (-1.2).sp,
                Modifier.fillMaxWidth().padding(top = 48.dp, bottom = 24.dp),
            )
            // The hero omnibox (the same live OmniboxBar as the
            // toolbar — typing here navigates the current tab in
            // place, exactly like the toolbar's).
            OmniboxBar(state)
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Pill("Incognito", NeoIcon.Ghost, Modifier.weight(1f)) { state.openIncognitoTab() }
            }
            ShortcutRow(state)
            DiscoverFeed(state)
        }
    }
}

@Composable
fun NeoLogo(size: TextUnit, spacing: TextUnit, modifier: Modifier = Modifier) {
    val pri = Neo.colors.pri
    Text(
        buildAnnotatedString {
            append("neo")
            withStyle(SpanStyle(color = pri)) { append("DM") }
        },
        modifier, fontSize = size, fontWeight = FontWeight.ExtraBold,
        letterSpacing = spacing, textAlign = TextAlign.Center, maxLines = 1,
    )
}

@Composable
private fun Pill(text: String, icon: NeoIcon, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.height(56.dp).clip(CircleShape).background(Neo.colors.tone2).clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(icon)
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * Shortcut row (spec 013, Phase A; favicons per spec 018 §1.5): the
 * built-in shortcuts ([ShortcutUrls]) plus the user's custom
 * shortcuts ([NeoState.allShortcuts]), with a real "Add" tile that
 * opens the shortcut editor. Each tile shows the page's real favicon
 * (resolved lazily through the host — [NeoState.requestUrlFavicon]);
 * the first-letter circle is only the while-loading fallback, never
 * a substitute for a known favicon. Spec 023 (B-06): the fallback
 * is a deliberate ink tile with a cream letter — the old pale-peach
 * tone + orange letter read as washed-out and unfinished while the
 * favicons were still loading. Long-press a custom tile to
 * remove it (built-ins are never removable). The trailing spacer
 * inside the horizontal scroll is the cut-off fix — the last tile
 * used to be clipped at the right edge because the scrollable row
 * had no end padding.
 */
@Composable
private fun ShortcutRow(state: NeoState) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Neo.colors.card)
            .padding(top = 18.dp, bottom = 14.dp),
    ) {
        // Four tiles exactly fill the row (spec 021 C-03): the row
        // spans the card edge to edge — the scrollable Row takes the
        // full maxWidth, the Box's side padding only offsets it — so
        // four tiles at a quarter of maxWidth are whole and the
        // fifth starts exactly at the row's right edge, fully hidden
        // at rest instead of peeking in. The old 24% width left the
        // fifth tile ("SourceForge", "S…") as a sliver at the right
        // edge on the owner's phone (Beta.2). The tile's own circle
        // is centred with ~5dp margins, so edge-to-edge tiles still
        // read as padded.
        // CI-fix-31 (UI-7): the row is a LazyRow with a snap-to-start
        // fling — a free-scrolling Row can rest mid-tile after a
        // swipe (run 5, flow 07: the LEFT swipe on F-Droid left the
        // row ~7–13px off, so the SourceForge circle and its "S…"
        // label were clipped at the card's left edge). Snapping to
        // the tile start means the row always rests with a tile
        // flush at the left edge, never half a tile. There is
        // deliberately NO end spacer: with the old 6dp spacer the max
        // scroll (286) missed the tile grid, so a swipe to the end
        // could rest 3–6px off a tile start; without it the max
        // scroll is exactly a tile start (280) and the last tile is
        // still fully visible, flush at the row's right edge.
        val itemWidth = maxWidth / 4
        val shortcuts = state.allShortcuts()
        val listState = rememberLazyListState()
        // CI-fix-31 (UI-7): snap to a tile start whenever scrolling
        // settles. The snap fling only snaps after a FLING, so a slow
        // drag + release left the row mid-tile (run 6: 3px off after
        // two swipes, no fling to trigger the snap). Key the effect on
        // the scroll offset itself (a snapshotFlow + debounce never
        // fired in tests — the offset changes were coalesced past);
        // once the offset has been still for 100ms, snap to the
        // nearest tile start. A snap the fling already landed needs
        // nothing. The snap is instant (scrollToItem): the correction
        // is at most half a tile, and an animation here can stall
        // behind the fling's own snap in tests.
        val firstOffset = listState.firstVisibleItemScrollOffset
        val firstIndex = listState.firstVisibleItemIndex
        LaunchedEffect(firstOffset, firstIndex) {
            if (firstOffset != 0) {
                delay(100)
                // Re-read: the offset may have moved on while waiting.
                val offset = listState.firstVisibleItemScrollOffset
                val index = listState.firstVisibleItemIndex
                val first = listState.layoutInfo.visibleItemsInfo.firstOrNull()
                if (offset != 0 && first != null) {
                    val target = if (offset * 2 > first.size) index + 1 else index
                    listState.scrollToItem(target.coerceIn(0, shortcuts.size))
                }
            }
        }
        LazyRow(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(listState, SnapPosition.Start),
            modifier = Modifier.testTag("shortcutRow"),
        ) {
            items(shortcuts, key = { (_, url) -> url }) { (name, url) ->
                val isCustom = state.customShortcuts.any { it.name == name }
                LaunchedEffect(url) { state.requestUrlFavicon(url, name) }
                val favicon = state.urlFavicons[url]
                Column(
                    Modifier.width(itemWidth).clip(RoundedCornerShape(16.dp))
                        .combinedClickable(
                            onClick = { state.openUrl(url) },
                            onLongClick = {
                                if (isCustom) state.removeCustomShortcut(name)
                            },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier.size(56.dp).clip(CircleShape).background(Neo.colors.panel),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (favicon != null) {
                            Image(
                                favicon, contentDescription = null,
                                modifier = Modifier.size(56.dp).clip(CircleShape),
                            )
                        } else {
                            Text(
                                name.take(1), color = Neo.colors.onPanel, fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    // CI-fix-32 (UI-8): long names step the label down
                    // instead of ellipsizing — "SourceForge" (11 chars)
                    // never showed in full at 12sp on a 320dp screen
                    // (tile ≈70dp, the name needs ≈77dp), so it read
                    // "SourceFor…". Over 9 chars the label drops to
                    // 10.5sp, which fits 11 chars in the tile; the
                    // ellipsis stays as the fallback for arbitrarily
                    // long custom names. (Material 3: keep the label
                    // legible — never below ~10sp for a tile label.)
                    val labelSize = if (name.length > 9) 10.5.sp else 12.sp
                    Text(name, fontSize = labelSize, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // The real "Add" tile (opens the shortcut editor).
            item(key = "add-shortcut") {
                Column(
                    Modifier.width(itemWidth).clip(RoundedCornerShape(16.dp))
                        .clickable { state.shortcutEditorOpen = true },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier.size(56.dp).background(Neo.colors.tone, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+", color = Neo.colors.pri, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("Add", fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

/**
 * Discover feed (spec 018 §1.6 — the most recent history pages,
 * newest first). While the persisted history is still loading, the
 * card shows Chrome's loading spinner; with no history it shows an
 * honest empty state — never a fake/mocked feed. Tapping an item
 * opens it in the current tab.
 */
@Composable
private fun DiscoverFeed(state: NeoState) {
    val c = Neo.colors
    Box(
        Modifier.fillMaxWidth().padding(top = 20.dp)
            .clip(RoundedCornerShape(28.dp)).background(c.card)
            .padding(vertical = 8.dp),
    ) {
        if (!state.historyLoaded) {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = c.pri, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
            }
        } else if (state.history.isEmpty()) {
            Text(
                "No recent pages yet", color = c.mute, fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
            )
        } else {
            Column {
                state.history.take(8).forEach { entry ->
                    key(entry.url) {
                        LaunchedEffect(entry.url) { state.requestUrlFavicon(entry.url, entry.title) }
                        val favicon = state.urlFavicons[entry.url]
                        Row(
                            Modifier.fillMaxWidth().clickable { state.openUrl(entry.url) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (favicon != null) {
                                Image(
                                    favicon, contentDescription = null,
                                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)),
                                )
                            } else {
                                Box(
                                    Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                                        .background(c.tone),
                                    contentAlignment = Alignment.Center,
                                ) { Ico(NeoIcon.History, size = 20.dp, tint = c.mute) }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.title.ifBlank { entry.url }, color = c.ink, fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    hostOf(entry.url) ?: entry.url, color = c.mute, fontSize = 12.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A blob download's determinate progress (spec 021 A-17): phase +
 * filename + percent over a thin bar, under the toolbar. The old
 * behaviour reported progress into the void — the user saw nothing
 * until the "Saved" toast (or an OOM).
 */
@Composable
private fun BlobDownloadProgressRow(progress: com.neodm.ui.model.BlobDownloadProgress) {
    val c = Neo.colors
    val label = if (progress.filename.isBlank()) progress.phase else "${progress.phase} ${progress.filename}"
    Column(
        Modifier.fillMaxWidth().background(c.tone)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                label, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text(
                "${progress.percent}%", color = c.mute, fontSize = 13.sp,
                fontWeight = FontWeight.Medium, maxLines = 1,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(c.line),
        ) {
            Box(
                Modifier.fillMaxWidth((progress.percent / 100f).coerceIn(0f, 1f))
                    .height(4.dp).background(c.pri),
            )
        }
    }
}

/**
 * An engine download's determinate progress (spec 021 B-11): the
 * most recently started running download — name + percent over a
 * thin bar, under the toolbar, in the same slot as the blob row.
 * Tapping it opens Downloads (Chrome's download bubble, NeoDM's
 * row shape). When more than one download is running, the label
 * says how many — the row always shows the newest one.
 */
@Composable
private fun ActiveDownloadProgressRow(download: Download, activeCount: Int, onOpen: () -> Unit) {
    val c = Neo.colors
    val label = buildString {
        append("Downloading ${download.name}")
        if (activeCount > 1) append(" · $activeCount downloading")
    }
    Column(
        Modifier.fillMaxWidth().background(c.tone)
            .clickable(onClick = onOpen)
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
                "${download.progress.toInt()}%", color = c.mute, fontSize = 13.sp,
                fontWeight = FontWeight.Medium, maxLines = 1,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(c.line),
        ) {
            Box(
                Modifier.fillMaxWidth((download.progress / 100f).coerceIn(0f, 1f))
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
