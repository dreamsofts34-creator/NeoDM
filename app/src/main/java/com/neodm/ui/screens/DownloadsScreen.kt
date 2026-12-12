package com.neodm.ui.screens

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.downloads.DownloadLinkImporter
import com.dreamsofts.neodm.downloads.OemBatteryGuide
import com.dreamsofts.neodm.downloads.PatternExpander
import com.dreamsofts.neodm.downloads.ui.ScheduleDialog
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
    var menuExpanded by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Download?>(null) }
    var importOpen by remember { mutableStateOf(false) }
    var renameFor by remember { mutableStateOf<Download?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val visible = state.sortedDownloads.filter {
        val matchesQuery = searchQuery.isBlank() ||
            it.name.contains(searchQuery, ignoreCase = true)
        matchesQuery && when (state.filter) {
            DlFilter.All -> true
            DlFilter.Active -> it.status == DlStatus.Running || it.status == DlStatus.Waiting
            DlFilter.Paused -> it.status == DlStatus.Paused
            DlFilter.Done -> it.status == DlStatus.Done
        }
    }
    val running = state.downloads.filter { it.status == DlStatus.Running }
    // Round 1 slim Downloads: the battery-optimization prompt NEVER
    // fires mid-download (it used to pop while downloads were
    // running). It is first-run / Settings → Help only — the
    // dialog itself ([BatteryPromptDialog]) stays in this file for
    // that trigger to reuse.
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Header(
                    count = state.downloads.size,
                    aggregateSpeed = state.aggregateSpeed,
                    onSearch = { searchOpen = !searchOpen },
                    onAdd = { state.openAddSheet() },
                    onMenu = { menuExpanded = true },
                )
            }
            if (searchOpen) {
                item {
                    Row(
                        Modifier.fillMaxWidth().height(48.dp)
                            .clip(RoundedCornerShape(14.dp)).background(Neo.colors.tone)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Ico(NeoIcon.Search, size = 18.dp, tint = Neo.colors.mute, description = "Search")
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            modifier = Modifier.weight(1f).padding(start = 8.dp),
                            decorationBox = { innerTextField ->
                                Box {
                                    if (searchQuery.isEmpty()) {
                                        Text("Search downloads", color = Neo.colors.mute, fontSize = 14.sp)
                                    }
                                    innerTextField()
                                }
                            },
                        )
                    }
                }
            }
            item { FilterTabs(state.filter) { state.filter = it } }
            if (visible.isEmpty()) {
                item {
                    Text(
                        if (searchQuery.isNotBlank()) "Nothing matches that search."
                        else "Nothing here yet.\nTap + to add a link.",
                        color = Neo.colors.mute, fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center, lineHeight = 23.sp,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 44.dp),
                    )
                }
            } else {
                items(visible, key = { it.id }) { d ->
                    DownloadCard(
                        d = d,
                        speed = state.effectiveSpeed(d),
                        modifier = Modifier.animateItem(),
                        onAction = { state.toggleDownload(d.id) },
                        onStartNow = { state.forceStartDownload(d.id) },
                        onDownloadClick = { onDownloadClick(d.id) },
                        onLongPress = { menuFor = d },
                        onRefreshLink = { state.refreshLinkManually(d.id) },
                    )
                }
            }
        }
        // The overflow menu (round 1: 5 items only).
        Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 20.dp)) {
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(
                    text = { Text("Sort: ${sortLabel(state.downloadSortOrder)}") },
                    onClick = {
                        state.downloadSortOrder = nextSort(state.downloadSortOrder)
                    },
                )
                DropdownMenuItem(text = { Text("Start all") }, onClick = { menuExpanded = false; state.resumeAllDownloads() })
                DropdownMenuItem(text = { Text("Pause all") }, onClick = { menuExpanded = false; state.pauseAllDownloads() })
                DropdownMenuItem(text = { Text("Import links") }, onClick = { menuExpanded = false; importOpen = true })
                DropdownMenuItem(text = { Text("Storage") }, onClick = { menuExpanded = false; onStorage() })
            }
        }
        // The bottom progress bar (UX-10): the aggregate progress of
        // the running downloads, shown only when the pref is on.
        // B1 (P1-BRW-1): the aggregate averages known-total rows
        // only — unknown-total rows would drag it to a permanent 0.
        // Null when no running row has a known total: the bar hides
        // instead of showing a lie.
        val aggregate = aggregateProgress(running)
        if (state.showDownloadProgressAtBottom && aggregate != null) {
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
    // The row menu (round 1: 6 actions — Remove, Rename,
    // Details, Redownload, Refresh link, Schedule; row tap itself
    // is Pause/Resume, the circular action is Pause/Resume/Open).
    // "Schedule" is the per-download scheduling entry point
    // (UX-15, R-4): Batch S cut the menu to 5 and left the
    // schedule dialog block with no entry point, which broke the
    // pinned DownloadsScreenScheduleTest — the dialog, the state
    // seam (NeoState.openScheduleDialog) and the engine seam were
    // all still there, only the menu entry was gone.
    menuFor?.let { d ->
        RowMenuDialog(
            d = d,
            onDismiss = { menuFor = null },
            onRemove = { state.removeDownload(d.id) },
            onRename = { renameFor = d },
            onProperties = { onDownloadClick(d.id) },
            onRedownload = { state.redownload(d.id) },
            onRefreshLink = { state.refreshLinkManually(d.id) },
            onSchedule = { state.openScheduleDialog(d) },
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
    // The import dialog (UX-17).
    if (importOpen) ImportLinksDialog(state = state, onDismiss = { importOpen = false })
    // The export dialog (UX-18): the exported text + copy / share.
    state.exportText?.let { text ->
        ExportLinksDialog(text = text, onDismiss = { state.clearExportText() })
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
private fun Header(count: Int, aggregateSpeed: Float, onSearch: () -> Unit, onAdd: () -> Unit, onMenu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // B17 (CP-BRW-3, P1-BRW-2): the count used to sit beside
        // the title in this row, leaving ~140–165 dp for a 32 sp
        // bold "Downloads" — it truncated on the owner's phone
        // ("Downloa…"). The count now sits under the title, the
        // title drops to 28 sp and the buttons shrink to 36 dp, so
        // the title gets the full row width minus the buttons at
        // 320 dp and at phone width. The three actions stay
        // reachable, in the same order.
        Column(Modifier.weight(1f)) {
            ScreenTitle("Downloads", fontSize = 28.sp)
            Text(
                buildString {
                    append("$count file${if (count == 1) "" else "s"}")
                    if (aggregateSpeed > 0f) {
                        append(" · ")
                        append(formatSpeed(aggregateSpeed))
                        append(" MB/s")
                    }
                },
                style = mono(12f, if (aggregateSpeed > 0f) Neo.colors.pri else Neo.colors.mute),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Neo.colors.tone)
                .clickable(onClick = onSearch),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Search, size = 20.dp, tint = Neo.colors.ink, description = "Search downloads") }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Neo.colors.tone)
                .clickable(onClick = onMenu),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Dots, tint = Neo.colors.ink, description = "More") }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Neo.colors.pri)
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Plus, tint = Color.White, description = "Add link") }
    }
}

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier, fontSize: TextUnit = 32.sp) {
    Text(
        text, modifier, fontSize = fontSize, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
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
fun ExtBadge(ext: String, active: Boolean) {
    val c = Neo.colors
    Box(
        Modifier.size(38.dp)
            .background(c.tone, RoundedCornerShape(12.dp))
            .border(1.5.dp, if (active) c.ink else c.line, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) { Text(ext, style = mono(11f, if (active) c.ink else c.mute, FontWeight.Bold)) }
}

/** The row menu (round 1: 6 actions, in order). */
@Composable
private fun RowMenuDialog(
    d: Download,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
    onRename: () -> Unit,
    onProperties: () -> Unit,
    onRedownload: () -> Unit,
    onRefreshLink: () -> Unit,
    onSchedule: () -> Unit,
) {
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(d.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RowMenuButton("Remove") { onDismiss(); onRemove() }
                RowMenuButton("Rename") { onDismiss(); onRename() }
                RowMenuButton("Details") { onDismiss(); onProperties() }
                RowMenuButton("Redownload") { onDismiss(); onRedownload() }
                RowMenuButton("Refresh link") { onDismiss(); onRefreshLink() }
                RowMenuButton("Schedule") { onDismiss(); onSchedule() }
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
