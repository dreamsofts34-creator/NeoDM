package com.neodm.ui.screens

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

@Composable
fun BrowserMenu(state: NeoState, onItemClick: (String) -> Unit = {}) {
    val c = Neo.colors
    val shape = RoundedCornerShape(26.dp)
    fun close() { state.menuOpen = false }
    fun pick(name: String) { close(); onItemClick(name) }

    Box(Modifier.fillMaxSize().plainClick { close() }.statusBarsPadding().navigationBarsPadding()) {
        Column(
            Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 12.dp, bottom = 14.dp)
                .width(290.dp).shadow(18.dp, shape).clip(shape).background(c.card)
                .border(1.dp, c.line, shape).plainClick {}.verticalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                RoundAction(NeoIcon.Back, "Back", enabled = state.canGoBack) {
                    close(); state.goBack()
                }
                RoundAction(NeoIcon.Forward, "Forward", enabled = state.canGoForward) {
                    close(); state.goForward()
                }
                RoundAction(NeoIcon.Refresh, "Reload") { pick("Reload") }
            }
            MenuItem(NeoIcon.NewTab, "New tab") { close(); state.addTab(announce = true) }
            MenuItem(NeoIcon.Ghost, "New Incognito tab") { close(); state.openIncognitoTab() }
            MenuItem(NeoIcon.Group, "Add tab to new group") { pick("Add tab to new group") }
            MenuDivider()
            // Bookmarks + History (spec 013, A5): real screens over the
            // app's own persistent stores (BookmarkStore / HistoryStore).
            MenuItem(NeoIcon.Bookmark, "Bookmarks") { close(); state.bookmarksOpen = true }
            MenuItem(NeoIcon.History, "History") { close(); state.historyOpen = true }
            MenuDivider()
            MenuItem(NeoIcon.Trash, "Clear browsing data") { pick("Clear browsing data") }
            MenuDivider()
            MenuItem(NeoIcon.Down, "Downloads") { state.go(NavTab.Downloads) }
            MenuItem(NeoIcon.Grab, "Page grabber") { pick("Page grabber") }
            // Spec 025 Batch F (§6): the Grabber (the full sniffer
            // list with multi-select / sort / search / filters) and
            // the PageResourceList (every intercepted request + byte
            // preview). Both open directly from the state — no
            // MainActivity routing needed.
            MenuItem(NeoIcon.Grab, "Grabber") { close(); state.openGrabber() }
            MenuItem(NeoIcon.List, "Page resources") { close(); state.openPageResources() }
            // Spec 021 A-11: the row shows a check while desktop mode
            // is on (Chrome's menu checkbox) — the state was there,
            // the menu never read it.
            MenuItem(NeoIcon.Monitor, "Desktop site", checked = state.desktopSite) { pick("Desktop site") }
            // Find in page (spec 013, A5): opens the find bar on the current page.
            MenuItem(NeoIcon.Search, "Find in page") { close(); state.openFindBar() }
            MenuDivider()
            // Page actions (spec 015, §4 — Chrome's menu): share,
            // copy link, open in the external browser, add to the home
            // screen, print, site info, recently closed. Each is a
            // real action on the current page (no dead items); the
            // page actions no-op with a toast when there is no page.
            // Bookmark this page (spec 020): the omnibox star moved
            // here (Chrome's placement) — orange when the current
            // page is already saved. Real persistence via
            // BookmarkStore, same toggle as the old star.
            val bookmarked = state.isBookmarked(state.pageUrl)
            MenuItem(
                NeoIcon.Star, "Bookmark this page",
                tint = if (bookmarked) c.pri else c.ink,
            ) {
                close()
                if (state.toggleBookmarkCurrent()) state.toast("Bookmarked")
                else if (state.pageUrl?.isNotBlank() == true) state.toast("Bookmark removed")
                else state.toast("No page to bookmark")
            }
            // Voice search (spec 020): the omnibox mic moved here —
            // nothing about the address bar keeps a mic. Same
            // recognizer flow as the old mic button.
            MenuItem(NeoIcon.Mic, "Voice search") { close(); state.requestVoiceSearch() }
            MenuItem(NeoIcon.Share, "Share") { close(); state.shareCurrentPage() }
            MenuItem(NeoIcon.Copy, "Copy link") { close(); state.copyCurrentLink() }
            MenuItem(NeoIcon.ExternalLink, "Open in external browser") { close(); state.openInExternalBrowser() }
            MenuItem(NeoIcon.Home, "Add to Home screen") { close(); state.addToHomeScreen() }
            MenuItem(NeoIcon.Print, "Print") { close(); state.printCurrentPage() }
            MenuItem(NeoIcon.Lock, "Site info") { close(); state.openSiteInfo() }
            MenuItem(NeoIcon.Clock, "Recently closed") { close(); state.tabsOpen = true }
            MenuDivider()
            MenuItem(NeoIcon.Sliders, "Settings") { state.go(NavTab.Settings) }
        }
    }
}

@Composable
private fun RoundAction(icon: NeoIcon, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(Neo.colors.bg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Ico(icon, tint = if (enabled) Neo.colors.ink else Neo.colors.mute.copy(alpha = .55f), description = label)
    }
}

@Composable
private fun MenuItem(
    icon: NeoIcon,
    text: String,
    tint: Color = Neo.colors.ink,
    /** Null = no check (an action row); true/false = a toggle row showing its state. */
    checked: Boolean? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(45.dp).clickable(onClick = onClick).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Ico(icon, size = 21.dp, tint = tint)
        Text(text, fontWeight = FontWeight.Medium)
        if (checked != null) {
            Spacer(Modifier.weight(1f))
            if (checked) Ico(NeoIcon.Check, size = 20.dp, tint = Neo.colors.pri, description = "On")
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
