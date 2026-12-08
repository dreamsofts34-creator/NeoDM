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

/**
 * The overflow menu (round-1 simplification, F-02): exactly 8 items
 * in 3 divider-separated groups — nothing else. Group 1 opens tabs,
 * group 2 goes places, group 3 acts on the page / the app.
 * Everything else left the menu (audit §5): Share / Copy / Bookmark
 * / Print / Add to Home / External browser go to their one-tap-away
 * homes, Grabber / Page resources to the single media screen, Clear
 * browsing data to Settings → Privacy, Recently closed to the tab
 * switcher. [onItemClick] is kept for the call site; the 8 rows
 * route directly through [NeoState].
 */
@Composable
fun BrowserMenu(state: NeoState, onItemClick: (String) -> Unit = {}) {
    val c = Neo.colors
    val shape = RoundedCornerShape(26.dp)
    fun close() { state.menuOpen = false }

    Box(Modifier.fillMaxSize().plainClick { close() }.statusBarsPadding().navigationBarsPadding()) {
        Column(
            Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 12.dp, bottom = 14.dp)
                .width(290.dp).shadow(18.dp, shape).clip(shape).background(c.card)
                .border(1.dp, c.line, shape).plainClick {}.verticalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 8.dp),
        ) {
            // Group 1 — open something.
            MenuItem(NeoIcon.NewTab, "New tab") { close(); state.addTab(announce = true) }
            MenuItem(NeoIcon.Ghost, "New incognito tab") { close(); state.openIncognitoTab() }
            MenuDivider()
            // Group 2 — go somewhere. Downloads carries a mono tail
            // with the live active-download count (real state, shown
            // only while anything is running).
            val activeCount = state.activeDownloadCount
            MenuItem(
                NeoIcon.Down, "Downloads",
                tail = if (activeCount > 0) "$activeCount active" else null,
            ) { state.go(NavTab.Downloads) }
            // Bookmarks + History (spec 013, A5): real screens over the
            // app's own persistent stores (BookmarkStore / HistoryStore).
            MenuItem(NeoIcon.Bookmark, "Bookmarks") { close(); state.bookmarksOpen = true }
            MenuItem(NeoIcon.History, "History") { close(); state.historyOpen = true }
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
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(45.dp).clickable(onClick = onClick).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Ico(icon, size = 21.dp, tint = tint)
        Text(text, fontWeight = FontWeight.Medium)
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
