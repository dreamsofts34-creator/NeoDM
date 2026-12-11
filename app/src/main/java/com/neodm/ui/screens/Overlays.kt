package com.neodm.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import com.neodm.ui.model.SAMPLE_URL
import com.neodm.ui.model.extensionOf
import com.neodm.ui.model.fileNameOf
import com.neodm.ui.model.isWebLink
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.*
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.ChromeTheme
import com.neodm.ui.theme.Neo

@Composable
fun SamplePage() {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 100.dp),
    ) {
        Text(
            "Sample page with media", fontSize = 26.sp, lineHeight = 30.sp,
            fontWeight = FontWeight.Bold, letterSpacing = (-.9).sp,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        listOf(.94f, 1f, .8f).forEach { Skeleton(it) }
        VideoThumb("1:01", Modifier.padding(vertical = 18.dp).clip(RoundedCornerShape(20.dp)))
        listOf(1f, .9f, .96f, .6f).forEach { Skeleton(it) }
    }
}

@Composable
private fun Skeleton(width: Float) {
    Box(
        Modifier.padding(vertical = 5.dp).fillMaxWidth(width).height(11.dp)
            .background(Neo.colors.line, RoundedCornerShape(6.dp)),
    )
}

/**
 * The overflow menu (Lane G4 — Chrome's menu, classic list variant
 * per the approved preview `chrome-parity-browser-preview`): the
 * icon row at the top (Forward, Bookmark, Download page, Page info,
 * Reload) over the full item list — New tab, New incognito tab |
 * History, Downloads, Bookmarks, Recent tabs, Share, Add to reading
 * list | Desktop site, Find in page, Settings. 276dp wide, 22dp
 * radius. The menu fades + scales in from the top-right (150/200
 * ms, Chrome's menu timing); the exit animation lives in NeoDmApp,
 * which keeps the menu composed while it closes.
 *
 * [onItemClick] is kept for the call site; the rows route directly
 * through [NeoState]. The "Recent tabs" row opens the Recent tabs
 * sheet (the closed tabs, restorable — the old "Recently closed"
 * menu item's home, now with restore).
 */
@Composable
fun BrowserMenu(state: NeoState, onItemClick: (String) -> Unit = {}) {
    ChromeTheme {
        BrowserMenuChrome(state, onItemClick)
    }
}

@Composable
private fun BrowserMenuChrome(state: NeoState, onItemClick: (String) -> Unit = {}) {
    val c = Neo.colors
    val shape = RoundedCornerShape(22.dp)
    fun close() { state.menuOpen = false }
    var recentTabsOpen by remember { mutableStateOf(false) }
    val hasPage = state.pageUrl != null
    val bookmarked = state.isBookmarked(state.pageUrl)

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f))
            .plainClick { close() }.statusBarsPadding().navigationBarsPadding(),
    ) {
        // The enter/exit animation lives in NeoDmApp (which keeps
        // the menu composed while it closes); this Column renders
        // immediately so direct test renders see the menu at once.
        Column(
            Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp, bottom = 14.dp)
                .width(276.dp).shadow(18.dp, shape).clip(shape).background(c.card)
                .border(1.dp, c.line, shape).plainClick {}.verticalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 8.dp),
        ) {
                // The icon row (Chromium's main_menu.xml): Forward,
                // Bookmark, Download page, Page info, Reload — 44dp
                // targets. Forward is disabled (45% opacity) with
                // nothing to go forward to.
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MenuIcon(
                        NeoIcon.Forward, "Forward", enabled = state.canGoForward,
                        onClick = { close(); state.goForward() },
                    )
                    MenuIcon(
                        if (bookmarked) NeoIcon.Star else NeoIcon.Bookmark, "Bookmark this page",
                        enabled = hasPage,
                        tint = if (bookmarked) c.pri else c.ink,
                        onClick = {
                            close()
                            if (state.toggleBookmarkCurrent()) state.toast("Bookmark added")
                            else state.toast("Bookmark removed")
                        },
                    )
                    MenuIcon(
                        NeoIcon.Down, "Download page", enabled = hasPage,
                        onClick = { close(); state.openAddSheet(state.pageUrl.orEmpty()) },
                    )
                    MenuIcon(
                        NeoIcon.Sliders, "Page info", enabled = hasPage,
                        onClick = { close(); state.openSiteInfo() },
                    )
                    MenuIcon(
                        NeoIcon.Refresh, "Reload",
                        onClick = { close(); state.reloadPage() },
                    )
                }
                MenuDivider()
                // Group 1 — open something.
                MenuItem(NeoIcon.NewTab, "New tab") { close(); state.addTab(announce = true) }
                MenuItem(NeoIcon.Ghost, "New incognito tab") { close(); state.openIncognitoTab() }
                MenuDivider()
                // Group 2 — go somewhere. Downloads carries a mono tail
                // with the live active-download count (real state, shown
                // only while anything is running).
                val activeCount = state.activeDownloadCount
                MenuItem(NeoIcon.History, "History") { close(); state.historyOpen = true }
                MenuItem(
                    NeoIcon.Down, "Downloads",
                    tail = if (activeCount > 0) "$activeCount active" else null,
                ) { state.go(NavTab.Downloads) }
                // Bookmarks + History (spec 013, A5): real screens over the
                // app's own persistent stores (BookmarkStore / HistoryStore).
                MenuItem(NeoIcon.Bookmark, "Bookmarks") { close(); state.bookmarksOpen = true }
                MenuItem(NeoIcon.History, "Recent tabs") { recentTabsOpen = true }
                MenuItem(
                    NeoIcon.Share, "Share", enabled = hasPage,
                ) {
                    close()
                    state.sharePageLink(state.pageUrl.orEmpty(), state.currentBrowserTab?.title)
                }
                MenuItem(NeoIcon.Bookmark, "Add to reading list", enabled = hasPage) {
                    close()
                    if (state.addCurrentToReadingList()) state.toast("Saved to reading list")
                    else state.toast("Already in your reading list")
                }
                // The viewer for the saved pages (Lane G4): the
                // preview's menu has no way to reach them, so this
                // row opens the Reading list screen — without it,
                // "Add to reading list" would be a dead end.
                MenuItem(NeoIcon.Bookmark, "Reading list") { close(); state.readingListOpen = true }
                MenuDivider()
                // Group 3 — page actions. Desktop site is a toggle switch
                // (spec 021 A-11), off by default; the row toggles the
                // real desktop-site flag.
                MenuItem(
                    NeoIcon.Monitor, "Desktop site",
                    switchChecked = state.desktopSite,
                ) { close(); state.toggleDesktopSite() }
                // Find in page (spec 013, A5): opens the find bar on the current page.
                MenuItem(NeoIcon.Search, "Find in page") { close(); state.openFindBar() }
                MenuItem(NeoIcon.Sliders, "Settings") { state.go(NavTab.Settings) }
        }
        if (recentTabsOpen) {
            RecentTabsSheet(
                state = state,
                onDismiss = { recentTabsOpen = false },
                onRestore = { engineTabId ->
                    recentTabsOpen = false
                    close()
                    state.restoreClosedTab(engineTabId)
                },
            )
        }
    }
}

/** One icon-row button (44dp): disabled actions render at 45% opacity and do nothing. */
@Composable
private fun MenuIcon(
    icon: NeoIcon,
    description: String,
    enabled: Boolean = true,
    tint: Color = Neo.colors.ink,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        Ico(icon, size = 22.dp, tint = tint, description = description)
    }
}

/**
 * The Recent tabs sheet (Lane G4 — Chrome's "Recent tabs"): the
 * closed tabs, newest first; tapping one restores it. The empty
 * state says so honestly — never a fake row.
 */
@Composable
private fun RecentTabsSheet(
    state: NeoState,
    onDismiss: () -> Unit,
    onRestore: (String?) -> Unit,
) {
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
                    "Recent tabs", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 14.dp, bottom = 10.dp),
                )
                if (state.recentlyClosedTabs.isEmpty()) {
                    Text(
                        "No recently closed tabs", color = c.mute, fontSize = 15.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    for (tab in state.recentlyClosedTabs) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable { onRestore(tab.engineTabId) }
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Ico(NeoIcon.History, size = 20.dp, tint = c.mute)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    tab.title.ifBlank { "New tab" }, color = c.ink,
                                    fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    tab.url.orEmpty(), color = c.mute, fontSize = 12.5.sp,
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

@Composable
private fun MenuItem(
    icon: NeoIcon,
    text: String,
    tint: Color = Neo.colors.ink,
    /** Mono right-aligned tail (e.g. the active-download count); null = none. */
    tail: String? = null,
    /** Non-null = a toggle row showing its state as a switch. */
    switchChecked: Boolean? = null,
    /** Disabled rows render at 45% opacity and do nothing. */
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(47.dp)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Ico(icon, size = 21.dp, tint = tint)
        Text(text, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
        if (tail != null || switchChecked != null) {
            Spacer(Modifier.weight(1f))
            if (tail != null) Text(tail, style = mono(12f, Neo.colors.mute))
            if (switchChecked != null) NeoSwitch(switchChecked, small = true)
        }
    }
}

@Composable
private fun MenuDivider() {
    Divider1(Modifier.padding(6.dp))
}

/* ---------------- Add download sheet ---------------- */

@Composable
fun AddDownloadSheet(
    modifier: Modifier = Modifier,
    url: String,
    onUrlChange: (String) -> Unit,
    isDemo: Boolean,
    onPaste: () -> Unit,
    onStart: () -> Unit,
) {
    val c = Neo.colors
    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(c.card)
            .plainClick {}.navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 26.dp),
    ) {
        Box(
            Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp)
                .size(40.dp, 4.dp).background(c.line, CircleShape),
        )
        Text("Add download", fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
        Row(
            Modifier.padding(vertical = 14.dp).fillMaxWidth().height(54.dp)
                .background(c.bg, RoundedCornerShape(16.dp)).padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicTextField(
                value = url, onValueChange = onUrlChange, singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(c.pri),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f),
                decorationBox = { field ->
                    if (url.isEmpty()) Text("Paste or type a link", color = c.mute, maxLines = 1)
                    field()
                },
            )
            Text(
                "Paste", color = c.bg, fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(11.dp)).background(c.ink)
                    .clickable(onClick = onPaste).padding(horizontal = 13.dp, vertical = 9.dp),
            )
        }
        if (isWebLink(url.trim())) {
            val name = fileNameOf(url.trim())
            val isSample = isDemo && url == SAMPLE_URL
            Row(
                Modifier.padding(bottom = 12.dp).fillMaxWidth()
                    .drawBehind {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                        drawRoundRect(c.line, cornerRadius = CornerRadius(18.dp.toPx()), style = Stroke(1.5.dp.toPx(), pathEffect = dash))
                    }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ExtBadge(extensionOf(name), active = true)
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth().padding(top = 7.dp)) {
                        Text(if (isSample) "842 MB" else "Size unknown", style = mono(11.5f, c.mute), modifier = Modifier.weight(1f))
                        if (isSample) Text("Resumable", style = mono(11.5f, c.ok, FontWeight.Bold))
                    }
                }
            }
            if (isDemo) {
                Text(
                    "Downloads/Video · 8 connections",
                    style = mono(11.5f, c.mute),
                    modifier = Modifier.padding(bottom = 14.dp),
                )
            }
        }
        PrimaryButton("Start download", NeoIcon.Down, onClick = onStart, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}
