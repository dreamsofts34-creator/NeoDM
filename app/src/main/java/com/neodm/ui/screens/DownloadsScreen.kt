package com.neodm.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.*
import com.neodm.ui.model.*
import com.neodm.ui.theme.Neo

@Composable
fun DownloadsScreen(
    state: NeoState,
    modifier: Modifier = Modifier,
    onDownloadClick: (Long) -> Unit = {},
) {
    val visible = state.downloads.filter {
        when (state.filter) {
            DlFilter.All -> true
            DlFilter.Active -> it.status != DlStatus.Done
            DlFilter.Done -> it.status == DlStatus.Done
        }
    }
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
    ) {
        item { Header(onAdd = { state.openAddSheet() }) }
        item { SpeedPanel(state) }
        item { FilterTabs(state.filter) { state.filter = it } }
        if (visible.isEmpty()) {
            item {
                Text(
                    "Nothing here yet.\nTap + to add a link.",
                    color = Neo.colors.mute, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center, lineHeight = 23.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 44.dp),
                )
            }
        } else {
            items(visible, key = { it.id }) { d ->
                DownloadRow(
                    d = d,
                    dual = state.usesDual(d),
                    speed = state.effectiveSpeed(d),
                    onAction = { state.toggleDownload(d.id) },
                    onDownloadClick = { onDownloadClick(d.id) },
                )
            }
        }
    }
}

@Composable
private fun Header(onAdd: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScreenTitle("Downloads", Modifier.weight(1f))
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(Neo.colors.pri)
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Plus, tint = Color.White, description = "Add link") }
    }
}

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp)
}

@Composable
private fun SpeedPanel(state: NeoState) {
    val c = Neo.colors
    val dual = state.dualEnabled
    val wifi = state.wifiSpeed
    val mobile = state.mobileSpeed
    // Bug 2 Phase A (spec 016 §7): the lines follow the ACTIVE
    // transport, not the Dual preference. Only the lane in use is
    // lit and animated; the other line reads "off". The Dual toggle
    // above is unchanged (preference AND Wi-Fi AND cellular).
    val (wifiActive, mobileActive) = activeLanes(state.activeTransport)
    val transferring = state.downloads.any { it.status == DlStatus.Running }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(c.panel)
            .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DUAL CONNECTION", style = mono(11f, c.onPanel.copy(alpha = .9f), FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            // Beta: the panel toggle flips the Dual PREFERENCE (the
            // effective state follows the network — Bug 2 Phase A).
            // It is disabled when both transports are not available
            // (unless Dual is already on), so it cannot be turned on
            // into a state that does not exist.
            val dualAvailable = state.wifiAvailable && state.cellularAvailable
            Row(
                Modifier.clip(CircleShape)
                    .then(if (dualAvailable || dual) Modifier.clickable { state.applyDualPreference(!dual) } else Modifier)
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (dual) "ON" else "OFF", style = mono(11.5f, c.onPanel, FontWeight.SemiBold))
                NeoSwitch(dual, small = true, onPanel = true, enabled = dualAvailable || dual)
            }
        }
        NetworkDiagram(
            wifiActive = wifiActive,
            mobileActive = mobileActive,
            animate = panelAnimates(state.liteMode, transferring),
            modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.Bottom) {
            Row(Modifier.weight(1f)) {
                Text(
                    formatSpeed(wifi + mobile),
                    style = mono(46f, c.onPanel, FontWeight.Bold).copy(letterSpacing = (-3).sp),
                    modifier = Modifier.alignByBaseline(),
                )
                Text(
                    "MB/s", style = mono(14f, c.onPanel.copy(alpha = .65f)),
                    modifier = Modifier.alignByBaseline().padding(start = 6.dp),
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Legend("Wi‑Fi", if (wifiActive) formatSpeed(wifi) else "off", c.onPanel, if (wifiActive) 1f else .22f)
                Legend("Mobile", if (mobileActive) formatSpeed(mobile) else "off", c.pri, if (mobileActive) 1f else .22f)
            }
        }
        if (state.aiEnabled) {
            Divider1(Modifier.padding(top = 14.dp), c.onPanel.copy(alpha = .16f))
            Row(
                Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(7.dp).background(Color(0xFF4FD08F), CircleShape))
                Text(
                    if (state.isDemo) "AI control is on · Claude Code connected" else "AI control is on",
                    style = mono(11.5f, c.onPanel),
                )
            }
        }
    }
}

@Composable
private fun Legend(name: String, value: String, dot: Color, alpha: Float) {
    val color = Neo.colors.onPanel.copy(alpha = alpha)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(dot.copy(alpha = alpha), CircleShape))
        Text("  $name", style = mono(11.5f, color))
        Text("  $value", style = mono(11.5f, color, FontWeight.Bold))
    }
}

@Composable
private fun FilterTabs(selected: DlFilter, onSelect: (DlFilter) -> Unit) {
    Column(Modifier.padding(top = 22.dp, bottom = 2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            DlFilter.values().forEach { f ->
                val on = f == selected
                Column(
                    Modifier.width(IntrinsicSize.Max).clickable { onSelect(f) },
                ) {
                    Text(
                        f.name, fontWeight = FontWeight.SemiBold,
                        color = if (on) Neo.colors.ink else Neo.colors.mute,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Box(
                        Modifier.fillMaxWidth().height(2.5.dp)
                            .background(if (on) Neo.colors.pri else Color.Transparent, CircleShape),
                    )
                }
            }
        }
        Divider1()
    }
}

@Composable
private fun DownloadRow(
    d: Download,
    dual: Boolean,
    speed: Float,
    onAction: () -> Unit,
    onDownloadClick: () -> Unit = {},
) {
    val c = Neo.colors
    val running = d.status == DlStatus.Running
    val done = d.status == DlStatus.Done
    val label = when (d.status) {
        DlStatus.Running -> formatSpeed(speed) + " MB/s" + if (dual) " · Wi‑Fi+4G" else ""
        // Beta Bug 3: a failed row says it failed (with the engine's
        // real reason); a plain pause stays "Paused". A waiting row
        // shows its real wait reason, never the fixed "Waiting for
        // Wi-Fi" — ROAMING, no network and Wi-Fi-only are different
        // waits and the user must be able to tell them apart.
        DlStatus.Paused -> if (d.isFailed) "Failed: " + failureReasonText(d.errorReason) else "Paused"
        DlStatus.Waiting -> waitReasonText(d.errorReason)
        DlStatus.Done -> "Done"
    }
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onDownloadClick).padding(vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ExtBadge(d.ext, active = running)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        d.name, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (d.byAi) {
                        Text(
                            "AI", style = mono(10f, c.pri, FontWeight.Bold),
                            modifier = Modifier.padding(start = 8.dp)
                                .background(c.priTint, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (!done) Segments(d, dual)
                WrapBetween(Modifier.fillMaxWidth().padding(top = 7.dp)) {
                    Text(
                        if (done) formatSize(d.sizeMb)
                        else formatSize(d.sizeMb * d.progress / 100f) + " / " + formatSize(d.sizeMb),
                        style = mono(11.5f, c.mute), maxLines = 1,
                    )
                    Text(
                        label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = mono(11.5f, if (done) c.ok else if (running) c.ink else c.mute, FontWeight.Bold),
                    )
                }
            }
            val actionIcon = when (d.status) {
                DlStatus.Running -> NeoIcon.Pause
                DlStatus.Done -> NeoIcon.Check
                else -> NeoIcon.Play
            }
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                    .border(1.5.dp, if (done) Color.Transparent else c.line, RoundedCornerShape(12.dp))
                    .clickable(onClick = onAction),
                contentAlignment = Alignment.Center,
            ) {
                Ico(
                    actionIcon, tint = if (done) c.ok else c.ink,
                    description = if (running) "Pause" else if (done) "Done" else "Resume",
                )
            }
        }
        Divider1()
    }
}

@Composable
fun ExtBadge(ext: String, active: Boolean) {
    val c = Neo.colors
    Box(
        Modifier.size(46.dp).border(1.5.dp, if (active) c.ink else c.line, RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center,
    ) { Text(ext, style = mono(11f, if (active) c.ink else c.mute, FontWeight.Bold)) }
}

/** 8 segments = 8 connections. Dual on ho to har dusra segment orange (mobile data). */
@Composable
private fun Segments(d: Download, dual: Boolean) {
    val c = Neo.colors
    val progress by animateFloatAsState(d.progress, tween(1000), label = "progress")
    Row(Modifier.fillMaxWidth().padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(8) { k ->
            val fill = (progress / 12.5f - k).coerceIn(0f, 1f)
            val color = when {
                d.status != DlStatus.Running -> c.mute
                dual && k % 2 == 1 -> c.pri
                else -> c.ink
            }
            Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(2.dp)).background(c.line)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(color))
            }
        }
    }
}

/** Do items ek line mein (left aur right). Jagah kam ho to doosra neeche aa jata hai, text kat'ta nahi. */
@Composable
private fun WrapBetween(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val first = measurables[0].measure(loose)
        val second = measurables[1].measure(loose)
        val width = constraints.maxWidth
        val oneLine = first.width + second.width + 6.dp.roundToPx() <= width
        val height = if (oneLine) maxOf(first.height, second.height) else first.height + second.height
        layout(width, height) {
            first.placeRelative(0, 0)
            second.placeRelative(width - second.width, if (oneLine) 0 else first.height)
        }
    }
}
