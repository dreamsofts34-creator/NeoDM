package com.neodm.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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

/* ---------------- Web page ---------------- */

/** Demo page. Real browser ke liye [pageContent] mein apna WebView (AndroidView) dein. */
@Composable
fun PageOverlay(state: NeoState, pageContent: @Composable (url: String) -> Unit = { SamplePage() }) {
    val url = state.pageUrl ?: return
    val c = Neo.colors
    val progress = remember { Animatable(0f) }
    LaunchedEffect(url) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(700))
        kotlinx.coroutines.delay(400)
        progress.snapTo(0f)
    }
    Column(Modifier.fillMaxSize().background(c.bg).plainClick {}) {
        Row(
            Modifier.fillMaxWidth().background(c.tone).statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(NeoIcon.Home, "Home", onClick = { state.pageUrl = null })
            Row(
                Modifier.weight(1f).padding(horizontal = 2.dp).height(46.dp)
                    .background(c.card, CircleShape).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ico(NeoIcon.Lock, size = 17.dp, tint = c.mute)
                Text(
                    url, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).clickable { state.tabsOpen = true },
                contentAlignment = Alignment.Center,
            ) { TabCount(state.tabs.size) }
            IconBtn(NeoIcon.Dots, "Menu", onClick = { state.menuOpen = true })
        }
        Box(Modifier.fillMaxWidth(progress.value).height(3.dp).background(c.pri))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            pageContent(url)
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).height(52.dp)
                    .shadow(12.dp, CircleShape).clip(CircleShape).background(c.ink)
                    .clickable { state.openAddSheet() }.padding(start = 16.dp, end = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Ico(NeoIcon.Down, tint = c.bg)
                Text("Download media", color = c.bg, fontWeight = FontWeight.Bold)
                Text(
                    "2", style = mono(12f, Color.White, FontWeight.Bold),
                    modifier = Modifier.background(c.pri, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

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

/* ---------------- Tab switcher ---------------- */

@Composable
fun TabSwitcher(state: NeoState) {
    val c = Neo.colors
    Column(
        Modifier.fillMaxSize().background(c.bg).plainClick {}
            .statusBarsPadding().navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(c.pri)
                    .clickable { state.addTab() },
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Plus, tint = Color.White, description = "New tab") }
            Row(Modifier.background(c.line, RoundedCornerShape(16.dp)).padding(4.dp)) {
                Box(
                    Modifier.size(54.dp, 40.dp).background(c.card, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) { TabCount(state.tabs.size) }
                Box(Modifier.size(54.dp, 40.dp), contentAlignment = Alignment.Center) { Ico(NeoIcon.Grid) }
            }
            IconBtn(NeoIcon.Close, "Close switcher", onClick = { state.tabsOpen = false })
        }
        Box(
            Modifier.padding(top = 16.dp, bottom = 14.dp).fillMaxWidth().height(52.dp)
                .background(c.card, CircleShape).border(1.dp, c.line, CircleShape)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.CenterStart,
        ) { Text("Search your tabs", color = c.mute, fontWeight = FontWeight.Medium) }
        InactiveCard()
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(state.tabs, key = { it.id }) { tab ->
                TabCard(tab, onOpen = { state.tabsOpen = false }, onClose = { state.closeTab(tab.id) })
            }
        }
    }
}

@Composable
private fun InactiveCard() {
    val c = Neo.colors
    Row(
        Modifier.padding(bottom = 18.dp).fillMaxWidth()
            .drawBehind {
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                drawRoundRect(c.mute, cornerRadius = CornerRadius(20.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = dash))
            }
            .padding(15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Ico(NeoIcon.Group)
        Column(Modifier.weight(1f)) {
            Text("(2) inactive items", fontWeight = FontWeight.SemiBold)
            Text("Unused or duplicate tabs", color = c.mute, fontSize = 12.sp)
        }
        Ico(NeoIcon.Chevron)
    }
}

@Composable
private fun TabCard(tab: BrowserTab, onOpen: () -> Unit, onClose: () -> Unit) {
    val c = Neo.colors
    Column(
        Modifier.clip(RoundedCornerShape(22.dp)).background(c.ink).clickable(onClick = onOpen).padding(9.dp),
    ) {
        Row(Modifier.padding(start = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(NeoIcon.Globe, size = 18.dp, tint = c.bg)
            Text(
                tab.title, color = c.bg, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Box(Modifier.size(28.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Ico(NeoIcon.Close, size = 18.dp, tint = c.bg, description = "Close tab")
            }
        }
        Column(
            Modifier.fillMaxWidth().height(148.dp).background(c.bg, RoundedCornerShape(15.dp))
                .padding(horizontal = 10.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NeoLogo(22.sp, (-1.2).sp)
            Box(
                Modifier.fillMaxWidth().height(20.dp).background(c.card, CircleShape)
                    .border(1.dp, c.line, CircleShape),
            )
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                repeat(4) { Box(Modifier.size(18.dp).background(c.line, RoundedCornerShape(6.dp))) }
            }
        }
    }
}

/* ---------------- Browser menu ---------------- */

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
                RoundAction(NeoIcon.Back, "Back", enabled = false) {}
                RoundAction(NeoIcon.Forward, "Forward", enabled = false) {}
                RoundAction(NeoIcon.Star, "Bookmark") { pick("Bookmark") }
                RoundAction(NeoIcon.Down, "Downloads") { state.go(NavTab.Downloads) }
                RoundAction(NeoIcon.Refresh, "Reload") { pick("Reload") }
            }
            MenuItem(NeoIcon.NewTab, "New tab") { close(); state.addTab(announce = true) }
            MenuItem(NeoIcon.Ghost, "New Incognito tab") { close(); state.toast("Incognito tab opened") }
            MenuItem(NeoIcon.Group, "Add tab to new group") { pick("Add tab to new group") }
            MenuDivider()
            MenuItem(NeoIcon.History, "History") { pick("History") }
            MenuItem(NeoIcon.Trash, "Clear browsing data") { pick("Clear browsing data") }
            MenuDivider()
            MenuItem(NeoIcon.Down, "Downloads") { state.go(NavTab.Downloads) }
            MenuItem(NeoIcon.Star, "Bookmarks") { pick("Bookmarks") }
            MenuItem(NeoIcon.Grab, "Page grabber") { pick("Page grabber") }
            MenuItem(NeoIcon.Monitor, "Desktop site") { pick("Desktop site") }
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
private fun MenuItem(icon: NeoIcon, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(45.dp).clickable(onClick = onClick).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Ico(icon, size = 21.dp)
        Text(text, fontWeight = FontWeight.Medium)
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
    dualOn: Boolean = true,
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
            Text(
                (if (isDemo) "Downloads/Video · 8 connections · " else "") + "Dual " + if (dualOn) "on" else "off",
                style = mono(11.5f, c.mute),
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }
        PrimaryButton("Start download", NeoIcon.Down, onClick = onStart, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}
