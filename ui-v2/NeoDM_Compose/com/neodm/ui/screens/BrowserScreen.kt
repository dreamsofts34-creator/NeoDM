package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.*
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

private val Shortcuts = listOf(
    "Wikipedia", "Archive", "GitHub", "F-Droid", "SourceForge", "Mozilla", "Ubuntu", "Add",
)

@Composable
fun BrowserScreen(state: NeoState, modifier: Modifier = Modifier) {
    val c = Neo.colors
    val gradientEnd = with(LocalDensity.current) { 340.dp.toPx() }
    Box(
        modifier.fillMaxSize().background(c.bg)
            .background(Brush.verticalGradient(listOf(c.tone, c.bg), startY = 0f, endY = gradientEnd)),
    ) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
        ) {
            TopBar(state)
            NeoLogo(
                56.sp, (-3.4).sp,
                Modifier.fillMaxWidth().padding(top = 64.dp, bottom = 28.dp),
            )
            SearchBar(onClick = { state.openPage("search") }, onScan = { state.toast("Scan QR") })
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Pill("Page grabber", NeoIcon.Grab, Modifier.weight(1f)) {
                    state.toast("Page grabber works on a loaded page")
                }
                Pill("Incognito", NeoIcon.Ghost, Modifier.weight(1f)) { state.toast("Incognito tab opened") }
            }
            ShortcutRow(onOpen = state::openPage)
            FeedCard(
                onShare = { state.toast("Share") },
                onMore = { state.toast("More options") },
                onGet = { state.startDownload("https://example.com/Sample_Clip_720p.mp4", demoSizeMb = 24f) },
            )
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
private fun TopBar(state: NeoState) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(NeoIcon.Home, "Home", onClick = { state.pageUrl = null })
        Spacer(Modifier.weight(1f))
        Box(
            Modifier.padding(horizontal = 6.dp).size(32.dp).background(Neo.colors.pri, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("N", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).clickable { state.tabsOpen = true },
            contentAlignment = Alignment.Center,
        ) { TabCount(state.tabs.size) }
        IconBtn(NeoIcon.Dots, "Menu", onClick = { state.menuOpen = true })
    }
}

@Composable
private fun SearchBar(onClick: () -> Unit, onScan: () -> Unit) {
    val shape = RoundedCornerShape(31.dp)
    Row(
        Modifier.fillMaxWidth().height(62.dp).shadow(2.dp, shape).clip(shape)
            .background(Neo.colors.card).clickable(onClick = onClick)
            .padding(start = 14.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(32.dp).background(Neo.colors.pri, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("n", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold) }
        Text(
            "Search NeoDM or type URL", color = Neo.colors.mute, fontSize = 16.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconBtn(NeoIcon.Scan, "Scan", onClick = onScan)
    }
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

@Composable
private fun ShortcutRow(onOpen: (String) -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Neo.colors.card)
            .padding(start = 6.dp, end = 6.dp, top = 18.dp, bottom = 14.dp),
    ) {
        val itemWidth = maxWidth * .24f
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Shortcuts.forEach { name ->
                Column(
                    Modifier.width(itemWidth).clip(RoundedCornerShape(16.dp)).clickable { onOpen(name) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier.size(56.dp).background(Neo.colors.tone, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (name == "Add") "+" else name.take(1),
                            color = Neo.colors.pri, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun FeedCard(onShare: () -> Unit, onMore: () -> Unit, onGet: () -> Unit) {
    val c = Neo.colors
    Column(
        Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.card),
    ) {
        Text(
            "Video found on your last page", fontSize = 25.sp, lineHeight = 30.sp,
            fontWeight = FontWeight.Medium, letterSpacing = (-.8).sp,
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 6.dp),
        )
        Row(
            Modifier.padding(start = 22.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp).background(c.tone, CircleShape), contentAlignment = Alignment.Center) {
                Text("E", color = c.pri, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
            }
            Text(
                "example.com · 2h", color = c.mute, fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f).padding(start = 10.dp),
            )
            IconBtn(NeoIcon.Share, "Share", onClick = onShare)
            IconBtn(NeoIcon.Dots, "More", onClick = onMore)
        }
        VideoThumb("1:01")
        Row(
            Modifier.padding(start = 22.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Sample_Clip_720p.mp4", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("24 MB · MP4", style = mono(12f, c.mute))
            }
            PrimaryButton("Get", NeoIcon.Down, onClick = onGet, height = 44.dp)
        }
    }
}
