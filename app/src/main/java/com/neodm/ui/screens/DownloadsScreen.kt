package com.neodm.ui.screens

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.downloads.DownloadLinkImporter
import com.dreamsofts.neodm.downloads.OemBatteryGuide
import com.dreamsofts.neodm.downloads.PatternExpander
import com.dreamsofts.neodm.downloads.ui.ScheduleDialog
import com.dreamsofts.neodm.execution.ExactAlarmGuide
import com.neodm.ui.components.*
import com.neodm.ui.model.*
import com.neodm.ui.theme.Neo

@Composable
fun DownloadsScreen(
    state: NeoState,
    modifier: Modifier = Modifier,
    onDownloadClick: (Long) -> Unit = {},
    /** Opens the Storage screen (the overflow menu's "Storage"). */
    onStorage: () -> Unit = {},
) {
    val context = LocalContext.current
    var menuExpanded by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Download?>(null) }
    var importOpen by remember { mutableStateOf(false) }
    var batchOpen by remember { mutableStateOf(false) }
    var renameFor by remember { mutableStateOf<Download?>(null) }
    var moveFor by remember { mutableStateOf<Download?>(null) }
    var batteryPromptOpen by remember { mutableStateOf(false) }
    val visible = state.sortedDownloads.filter {
        when (state.filter) {
            DlFilter.All -> true
            DlFilter.Active -> it.status != DlStatus.Done
            DlFilter.Done -> it.status == DlStatus.Done
        }
    }
    val running = state.downloads.filter { it.status == DlStatus.Running }
    // Spec 025 Batch G1 (UX-21): the battery-optimization prompt —
    // once per session, when downloads are running and the system
    // may kill the app in the background (not whitelisted) and the
    // user has not dismissed it. The OEM steps match the device
    // (the owner's Poco M3 is Xiaomi — the guide has its steps).
    LaunchedEffect(running.isNotEmpty(), state.batteryPromptDismissed) {
        if (running.isEmpty() || state.batteryPromptDismissed) return@LaunchedEffect
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val whitelisted = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        if (!whitelisted) batteryPromptOpen = true
    }
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
        ) {
            item {
                Header(
                    onAdd = { state.openAddSheet() },
                    onMenu = { menuExpanded = true },
                )
            }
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
                        speed = state.effectiveSpeed(d),
                        onAction = { state.toggleDownload(d.id) },
                        onDownloadClick = { onDownloadClick(d.id) },
                        onLongPress = { menuFor = d },
                        onRefreshLink = { state.refreshLinkManually(d.id) },
                    )
                }
            }
        }
        // The overflow menu (sort + direction + bulk actions).
        Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 20.dp)) {
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(
                    text = { Text("Sort: ${sortLabel(state.downloadSortOrder)}") },
                    onClick = {
                        state.downloadSortOrder = nextSort(state.downloadSortOrder)
                    },
                )
                DropdownMenuItem(
                    text = { Text(if (state.downloadSortReversed) "Direction: reversed" else "Direction: default") },
                    onClick = { state.downloadSortReversed = !state.downloadSortReversed },
                )
                DropdownMenuItem(text = { Text("Start all") }, onClick = { menuExpanded = false; state.resumeAllDownloads() })
                DropdownMenuItem(text = { Text("Pause all") }, onClick = { menuExpanded = false; state.pauseAllDownloads() })
                DropdownMenuItem(text = { Text("Remove finished") }, onClick = { menuExpanded = false; state.removeFinished() })
                DropdownMenuItem(text = { Text("Remove leftover .part files") }, onClick = { menuExpanded = false; state.removeLeftoverParts() })
                DropdownMenuItem(text = { Text("Import links") }, onClick = { menuExpanded = false; importOpen = true })
                DropdownMenuItem(text = { Text("Export links") }, onClick = { menuExpanded = false; state.exportLinks(state.downloads.map { it.id }) })
                DropdownMenuItem(text = { Text("Batch download") }, onClick = { menuExpanded = false; batchOpen = true })
                DropdownMenuItem(text = { Text("Storage") }, onClick = { menuExpanded = false; onStorage() })
            }
        }
        // The bottom progress bar (UX-10): the aggregate progress of
        // the running downloads, shown only when the pref is on.
        if (state.showDownloadProgressAtBottom && running.isNotEmpty()) {
            val aggregate = running.map { it.progress }.average().toFloat() / 100f
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp)
                    .background(Neo.colors.line),
            ) {
                Box(
                    Modifier.fillMaxHeight().fillMaxWidth(aggregate.coerceIn(0f, 1f))
                        .background(Neo.colors.pri),
                )
            }
        }
        // The floating download button (UX-10): opens the Add sheet.
        if (state.showFloatingDownloadButton) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 24.dp).size(56.dp)
                    .clip(CircleShape).background(Neo.colors.pri)
                    .clickable { state.openAddSheet() },
                contentAlignment = Alignment.Center,
            ) {
                Ico(NeoIcon.Plus, tint = Color.White, description = "Add link")
            }
        }
    }
    // The row menu (UX-14).
    menuFor?.let { d ->
        RowMenuDialog(
            d = d,
            onDismiss = { menuFor = null },
            onForceStart = { state.forceStartDownload(d.id) },
            onRecheck = { state.recheckDownload(d.id) },
            onCopyFile = { state.copyDownload(d.id) },
            onMove = { moveFor = d },
            onRename = { renameFor = d },
            onExport = { state.exportLinks(listOf(d.id)) },
            onProperties = { onDownloadClick(d.id) },
            onRedownload = { state.redownload(d.id) },
            onRedownloadOptions = { state.openAddSheet(d.url) },
            onSchedule = { state.openScheduleDialog(d) },
            onRefreshLink = { state.refreshLinkManually(d.id) },
            onMoveUp = { state.moveDownloadUp(d.id) },
            onMoveDown = { state.moveDownloadDown(d.id) },
        )
    }
    // The per-download schedule dialog (UX-15, R-4): the row menu's
    // "Schedule" opens the existing ScheduleDialog; Save persists +
    // re-arms through the engine, Remove clears it.
    state.scheduleDialog?.let { dialog ->
        ScheduleDialog(
            state = dialog,
            onSave = { state.saveSchedule(it) },
            onRemove = { state.removeSchedule(it) },
            onDismiss = { state.closeScheduleDialog() },
        )
    }
    // The rename dialog (UX-14).
    renameFor?.let { d ->
        TextInputDialog(
            title = "Rename file",
            initial = d.name,
            onDismiss = { renameFor = null },
            onConfirm = { newName ->
                renameFor = null
                state.renameDownload(d.id, newName)
            },
        )
    }
    // The move dialog (UX-14): a destination folder.
    moveFor?.let { d ->
        TextInputDialog(
            title = "Move to folder",
            initial = "Download/",
            onDismiss = { moveFor = null },
            onConfirm = { folder ->
                moveFor = null
                state.moveDownload(d.id, folder)
            },
        )
    }
    // The import dialog (UX-17).
    if (importOpen) ImportLinksDialog(state = state, onDismiss = { importOpen = false })
    // The batch download dialog (UX-19).
    if (batchOpen) BatchDownloadDialog(state = state, onDismiss = { batchOpen = false })
    // The export dialog (UX-18): the exported text + copy / share.
    state.exportText?.let { text ->
        ExportLinksDialog(text = text, onDismiss = { state.clearExportText() })
    }
    // The battery-optimization prompt (UX-21).
    if (batteryPromptOpen) {
        BatteryPromptDialog(
            onDismiss = { batteryPromptOpen = false },
            onDontShowAgain = {
                batteryPromptOpen = false
                state.batteryPromptDismissed = true
            },
            onOpenSettings = {
                batteryPromptOpen = false
                // Phase 2.8 (FR-808): the exemption is never requested
                // directly — guide the user to the system
                // battery-optimization list (ExactAlarmGuide), where
                // they pick NeoDM themselves.
                runCatching { context.startActivity(ExactAlarmGuide.batterySettingsIntent()) }
            },
        )
    }
}

private fun sortLabel(sort: DownloadListSort): String = when (sort) {
    DownloadListSort.DATE -> "Date"
    DownloadListSort.NAME -> "Name"
    DownloadListSort.SIZE -> "Size"
    DownloadListSort.STATUS -> "Status"
    DownloadListSort.MANUAL -> "Manual"
}

private fun nextSort(sort: DownloadListSort): DownloadListSort = when (sort) {
    DownloadListSort.DATE -> DownloadListSort.NAME
    DownloadListSort.NAME -> DownloadListSort.SIZE
    DownloadListSort.SIZE -> DownloadListSort.STATUS
    DownloadListSort.STATUS -> DownloadListSort.MANUAL
    DownloadListSort.MANUAL -> DownloadListSort.DATE
}

@Composable
private fun Header(onAdd: () -> Unit, onMenu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScreenTitle("Downloads", Modifier.weight(1f))
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(Neo.colors.tone)
                .clickable(onClick = onMenu),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Dots, tint = Neo.colors.ink, description = "More") }
        Spacer(Modifier.width(8.dp))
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
    val wifi = state.wifiSpeed
    val mobile = state.mobileSpeed
    // Bug 2 Phase A (spec 016 §7): the lines follow the ACTIVE
    // transport. Only the lane in use is lit and animated; the other
    // line reads "off".
    val (wifiActive, mobileActive) = activeLanes(state.activeTransport)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(c.panel)
            .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DOWNLOAD SPEED", style = mono(11f, c.onPanel.copy(alpha = .9f), FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
        }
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
    speed: Float,
    onAction: () -> Unit,
    onDownloadClick: () -> Unit = {},
    onLongPress: () -> Unit = {},
    onRefreshLink: () -> Unit = {},
) {
    val c = Neo.colors
    val running = d.status == DlStatus.Running
    val done = d.status == DlStatus.Done
    // Spec 025 Batch G1 (§10): a failed row whose link expired shows
    // "Link expired" + a Refresh action (the manual refresh opens
    // the referer tab with the row's DownloadInfo attached).
    val linkExpired = d.isFailed && d.errorReason == "LINK_EXPIRED"
    val label = when {
        linkExpired -> "Link expired"
        d.status == DlStatus.Running -> formatSpeed(speed) + " MB/s"
        // Beta Bug 3: a failed row says it failed (with the engine's
        // real reason); a plain pause stays "Paused". A waiting row
        // shows its real wait reason, never the fixed "Waiting for
        // Wi-Fi" — ROAMING, no network and Wi-Fi-only are different
        // waits and the user must be able to tell them apart.
        d.status == DlStatus.Paused -> if (d.isFailed) "Failed: " + failureReasonText(d.errorReason) else "Paused"
        d.status == DlStatus.Waiting -> waitReasonText(d.errorReason)
        done -> "Done"
        else -> ""
    }
    Column {
        // Sim run 3 (S01/S03): the Pause action was a clickable nested
        // inside the row's combinedClickable — the one place two gesture
        // detectors compete for the same down/up, and the run-3 tap on
        // it did nothing (no pause, no detail, no menu). The action now
        // sits BESIDE the clickable row instead of inside it, so its
        // clickable is the only clickable at that point. Row tap
        // (detail) and long-press (menu) still live on the content row;
        // the layout is unchanged (same gaps, same centering).
        Row(
            Modifier.fillMaxWidth().padding(vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.weight(1f)
                    .combinedClickable(onClick = onDownloadClick, onLongClick = onLongPress),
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
                    }
                    if (!done) Segments(d)
                    WrapBetween(Modifier.fillMaxWidth().padding(top = 7.dp)) {
                        Text(
                            if (done) formatSize(d.sizeMb)
                            // E2E run 3 (UI-5): an unknown total (sizeMb == 0)
                            // rendered "0 MB / 0 MB" — the total is unknown,
                            // not zero.
                            else if (d.sizeMb <= 0f) formatSize(d.sizeMb * d.progress / 100f) + " / —"
                            else formatSize(d.sizeMb * d.progress / 100f) + " / " + formatSize(d.sizeMb),
                            style = mono(11.5f, c.mute), maxLines = 1,
                        )
                        Text(
                            label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = mono(11.5f, if (done) c.ok else if (running) c.ink else c.mute, FontWeight.Bold),
                        )
                    }
                    if (linkExpired) {
                        TextButton(onClick = onRefreshLink) {
                            Text("Refresh link", color = c.pri, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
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

/** 8 segments = 8 connections. */
@Composable
private fun Segments(d: Download) {
    val c = Neo.colors
    val progress by animateFloatAsState(d.progress, tween(1000), label = "progress")
    Row(Modifier.fillMaxWidth().padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(8) { k ->
            val fill = (progress / 12.5f - k).coerceIn(0f, 1f)
            val color = when {
                d.status != DlStatus.Running -> c.mute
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

/** The row menu (UX-14): every row action in one dialog. */
@Composable
private fun RowMenuDialog(
    d: Download,
    onDismiss: () -> Unit,
    onForceStart: () -> Unit,
    onRecheck: () -> Unit,
    onCopyFile: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onProperties: () -> Unit,
    onRedownload: () -> Unit,
    onRedownloadOptions: () -> Unit,
    onSchedule: () -> Unit,
    onRefreshLink: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val c = Neo.colors
    val linkExpired = d.isFailed && d.errorReason == "LINK_EXPIRED"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(d.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RowMenuButton("Force start") { onDismiss(); onForceStart() }
                RowMenuButton("Force recheck") { onDismiss(); onRecheck() }
                RowMenuButton("Copy file") { onDismiss(); onCopyFile() }
                RowMenuButton("Move file") { onDismiss(); onMove() }
                RowMenuButton("Rename file") { onDismiss(); onRename() }
                RowMenuButton("Export link") { onDismiss(); onExport() }
                RowMenuButton("Properties") { onDismiss(); onProperties() }
                RowMenuButton("Redownload") { onDismiss(); onRedownload() }
                RowMenuButton("Redownload with options") { onDismiss(); onRedownloadOptions() }
                RowMenuButton("Schedule") { onDismiss(); onSchedule() }
                if (linkExpired) {
                    RowMenuButton("Refresh link") { onDismiss(); onRefreshLink() }
                }
                RowMenuButton("Move up") { onDismiss(); onMoveUp() }
                RowMenuButton("Move down") { onDismiss(); onMoveDown() }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = c.mute) }
        },
    )
}

@Composable
private fun RowMenuButton(label: String, onClick: () -> Unit) {
    Text(
        label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

/** A one-field dialog (rename / move-to-folder). */
@Composable
private fun TextInputDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val c = Neo.colors
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }) { Text("OK", color = c.pri, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.mute) }
        },
    )
}

/** The import dialog (UX-17): paste links, one per line, then Import. */
@Composable
private fun ImportLinksDialog(state: NeoState, onDismiss: () -> Unit) {
    val c = Neo.colors
    var text by remember { mutableStateOf("") }
    var hideDuplicates by remember { mutableStateOf(true) }
    var skipServerCheck by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import links", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Paste links, one per line (`name|url` lines keep the name).",
                    color = c.mute, fontSize = 13.sp,
                )
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().height(160.dp)
                        .clip(RoundedCornerShape(12.dp)).background(c.tone)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = hideDuplicates, onCheckedChange = { hideDuplicates = it })
                    Text("Hide duplicates", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = skipServerCheck, onCheckedChange = { skipServerCheck = it })
                    Text("Skip server check", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val options = DownloadLinkImporter.Options(
                    hideDuplicates = hideDuplicates,
                    skipServerCheck = skipServerCheck,
                )
                val links = DownloadLinkImporter.parse(text, options)
                onDismiss()
                links.forEach { link -> state.startDownload(link.url) }
                state.toast("Imported ${links.size} link${if (links.size == 1) "" else "s"}")
            }) { Text("Import", color = c.pri, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.mute) }
        },
    )
}

/** The batch download dialog (UX-19): a URL pattern, expanded, then Add. */
@Composable
private fun BatchDownloadDialog(state: NeoState, onDismiss: () -> Unit) {
    val c = Neo.colors
    var pattern by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<List<String>?>(null) }
    var rejected by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Batch download", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "A URL pattern, e.g. https://example.com/file[1-10].zip — up to 100 links.",
                    color = c.mute, fontSize = 13.sp,
                )
                BasicTextField(
                    value = pattern,
                    onValueChange = { pattern = it; expanded = null; rejected = null },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        when (val result = PatternExpander.expand(pattern.trim())) {
                            is PatternExpander.Result.Expanded -> {
                                expanded = result.urls
                                rejected = null
                            }
                            is PatternExpander.Result.Rejected -> {
                                expanded = null
                                rejected = result.count
                            }
                        }
                    }) { Text("Expand", color = c.pri, fontWeight = FontWeight.Bold) }
                }
                expanded?.let { urls ->
                    Text("${urls.size} link${if (urls.size == 1) "" else "s"}", color = c.mute, fontSize = 13.sp)
                }
                rejected?.let { count ->
                    Text(
                        if (count == 0) "Invalid range." else "Too many links ($count) — at most 100.",
                        color = c.mute, fontSize = 13.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = expanded != null,
                onClick = {
                    val urls = expanded ?: return@TextButton
                    onDismiss()
                    urls.forEach { url -> state.startDownload(url) }
                    state.toast("Added ${urls.size} download${if (urls.size == 1) "" else "s"}")
                },
            ) { Text("Add", color = c.pri, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.mute) }
        },
    )
}

/** The export dialog (UX-18): the exported `name|url` text + copy / share. */
@Composable
private fun ExportLinksDialog(text: String, onDismiss: () -> Unit) {
    val c = Neo.colors
    val context = LocalContext.current
    // Compose's clipboard manager (the UI copy/paste API — not the
    // system ClipboardManager, which ClipboardPromptTest reserves for
    // the foreground-only reader + the omnibox focus read).
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exported links", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Text(text, color = c.mute, fontSize = 13.sp)
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(text))
                onDismiss()
            }) { Text("Copy", color = c.pri, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share links"))
                    onDismiss()
                }) { Text("Share", color = c.pri) }
                TextButton(onClick = onDismiss) { Text("Close", color = c.mute) }
            }
        },
    )
}

/** The battery-optimization prompt (UX-21): the OEM's steps to keep NeoDM alive in the background. */
@Composable
private fun BatteryPromptDialog(
    onDismiss: () -> Unit,
    onDontShowAgain: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val c = Neo.colors
    val context = LocalContext.current
    val manufacturer = Build.MANUFACTURER ?: ""
    val steps = OemBatteryGuide.stepsFor(manufacturer)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keep downloads running", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Battery optimization may stop NeoDM in the background. Allow it to run unrestricted:",
                    color = c.mute, fontSize = 13.sp,
                )
                steps.forEachIndexed { i, step ->
                    Text("${i + 1}. $step", color = c.ink, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) { Text("Open settings", color = c.pri, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDontShowAgain) { Text("Don't show again", color = c.mute) }
                TextButton(onClick = onDismiss) { Text("Later", color = c.mute) }
            }
        },
    )
}
