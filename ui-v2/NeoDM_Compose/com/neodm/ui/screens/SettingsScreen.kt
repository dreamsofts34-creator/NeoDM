package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.*
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SubPage
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.ThemeMode

/** [onItemClick] se un rows ko apni app ki screens se connect karein. */
@Composable
fun SettingsScreen(state: NeoState, modifier: Modifier = Modifier, onItemClick: (String) -> Unit = {}) {
    val c = Neo.colors

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
    ) {
        ScreenTitle("Settings", Modifier.padding(top = 2.dp, bottom = 20.dp))

        ExclusiveCard(
            title = "Dual connection",
            body = "Download over Wi‑Fi and mobile data at the same time for one faster transfer.",
            footer = if (state.dualEnabled) "Wi‑Fi + 4G · 2 GB daily cap" else "Off · Wi‑Fi only",
            onClick = { state.subPage = SubPage.Dual },
        ) {
            NeoSwitch(
                state.dualEnabled,
                Modifier.clip(CircleShape).clickable { state.dualEnabled = !state.dualEnabled },
            )
        }
        ExclusiveCard(
            title = "AI control",
            body = "Let Claude Code, Cursor or any MCP client manage your queue from your own network.",
            footer = "7 tools · local network only",
            onClick = { state.subPage = SubPage.Ai },
        ) {
            Text(
                if (state.aiEnabled) "ON" else "OFF",
                style = mono(11f, if (state.aiEnabled) c.bg else c.mute, FontWeight.Bold),
                modifier = Modifier.background(if (state.aiEnabled) c.ink else c.line, RoundedCornerShape(8.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }

        SectionTitle("DOWNLOADS")
        Group {
            LinkRow("Connections per file", NeoIcon.Bolt, "8", onItemClick = onItemClick)
            LinkRow("Speed limit", NeoIcon.Gauge, "Off", onItemClick = onItemClick)
            ToggleRow("Pause on mobile data", state.pauseOnMobile, NeoIcon.Wifi, "Unless Dual connection is on") {
                state.pauseOnMobile = it
            }
            LinkRow("Queues & schedule", NeoIcon.Clock, onItemClick = onItemClick)
            LinkRow("Download folder", NeoIcon.Folder, "Downloads", divider = false, onItemClick = onItemClick)
        }

        SectionTitle("BROWSER")
        Group {
            ToggleRow("Ad & tracker blocker", state.adBlock, NeoIcon.Shield) { state.adBlock = it }
            ToggleRow("HTTPS-only mode", state.httpsOnly, NeoIcon.Lock) { state.httpsOnly = it }
            LinkRow("Site permissions", NeoIcon.Ghost, divider = false, onItemClick = onItemClick)
        }

        SectionTitle("APPEARANCE")
        Group {
            SettingRow("Theme", NeoIcon.Moon) {
                Segmented(ThemeMode.values().toList(), state.themeMode, { it.name }) { state.themeMode = it }
            }
            ToggleRow("Lite mode", state.liteMode, NeoIcon.Leaf, "Fewer animations", divider = false) {
                state.liteMode = it
            }
        }

        SectionTitle("RELIABILITY")
        Group {
            LinkRow("Keep downloads running", NeoIcon.Battery, onItemClick = onItemClick)
            LinkRow(
                "Self-heal activity", NeoIcon.Heart, subtitle = "All modules healthy",
                divider = false, onItemClick = onItemClick,
            )
        }

        Text(
            "NeoDM 0.1 alpha\nSave only content you have the right to download.",
            style = mono(11.5f, c.mute).copy(lineHeight = 19.sp, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
        )
    }
}

@Composable
private fun LinkRow(
    title: String, icon: NeoIcon, value: String? = null, subtitle: String? = null,
    divider: Boolean = true, onItemClick: (String) -> Unit,
) {
    SettingRow(title, icon, subtitle, divider, onClick = { onItemClick(title) }) { ValueChevron(value) }
}

@Composable
fun ToggleRow(
    title: String, checked: Boolean, icon: NeoIcon? = null, subtitle: String? = null,
    divider: Boolean = true, onChange: (Boolean) -> Unit,
) {
    SettingRow(title, icon, subtitle, divider, onClick = { onChange(!checked) }) { NeoSwitch(checked) }
}

@Composable
private fun ExclusiveCard(
    title: String, body: String, footer: String, onClick: () -> Unit, trailing: @Composable () -> Unit,
) {
    val c = Neo.colors
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(shape).background(c.card)
            .border(1.5.dp, c.ink, shape).clickable(onClick = onClick).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 9.dp)) {
            Box(Modifier.size(6.dp).background(c.pri, CircleShape))
            Text("  ONLY IN NEODM", style = mono(10f, c.pri, FontWeight.Bold))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp,
                modifier = Modifier.weight(1f),
            )
            trailing()
        }
        Text(
            body, color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
        )
        Divider1()
        Row(Modifier.padding(top = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(footer, style = mono(11.5f, c.ink), modifier = Modifier.weight(1f))
            Ico(NeoIcon.Chevron, size = 18.dp)
        }
    }
}
