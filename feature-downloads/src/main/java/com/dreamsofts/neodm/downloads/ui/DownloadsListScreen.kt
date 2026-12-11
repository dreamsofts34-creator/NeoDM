package com.dreamsofts.neodm.downloads.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.downloads.R
import com.dreamsofts.neodm.downloads.di.ListBranch
import com.dreamsofts.neodm.downloads.di.ListFilter
import com.dreamsofts.neodm.downloads.di.ListSort
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import kotlin.math.roundToInt

/**
 * Phase 3.2 (T020, FR-3.2-01/02/03/04, contracts §2.1/2.2): the
 * Downloads list. Branches (All / Unfinished / Finished / Queues)
 * are Room queries — the rows here are what the branch query
 * returned, in its order; the screen never re-filters in memory.
 * The Queues branch groups consecutive rows under their queue's
 * section header. Sort / filter persist per branch.
 *
 * The token row: ext badge + file name + 8-segment bar + mono
 * downloaded/total + the engine-reported status. No invented stage,
 * no fake progress: an unknown total leaves the segments unfilled
 * and shows mono bytes only. A finished row reads "Done" in green
 * (FR-3.2-04 — the benchmark counts it, T011).
 */
@Composable
fun DownloadsListScreen(
    viewModel: DownloadsListViewModel,
    onAddClick: () -> Unit,
    onDownloadClick: (Long) -> Unit,
    onCategoriesClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val branch by viewModel.branch.collectAsState()
    val sort by viewModel.sort.collectAsState()
    val filter by viewModel.filter.collectAsState()
    // Spec 025 §26 (`hidden`): the "Show hidden" toggle — hidden
    // rows are excluded from the list unless this is on.
    val showHidden by viewModel.showHidden.collectAsState()
    val rows by viewModel.rows.collectAsState()
    val queueNames by viewModel.queueNames.collectAsState()
    val aggregateBytesPerSecond by viewModel.aggregateBytesPerSecond.collectAsState()
    val runningCount by viewModel.runningCount.collectAsState()
    // Spec 025 UX-15/16: the row menu's dialogs + the file-op outcome.
    val scheduleDialog by viewModel.scheduleDialog.collectAsState()
    val fileOpMessage by viewModel.fileOpMessage.collectAsState()
    var decryptTarget by remember { mutableStateOf<DownloadsListViewModel.RowUi?>(null) }
    val context = LocalContext.current
    // The file-op outcome is transient: one Toast, then clear it so
    // a recomposition never re-shows it.
    LaunchedEffect(fileOpMessage) {
        val message = fileOpMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.clearFileOpMessage()
    }

    // Phase 3.3.3 (T030/T032, FR-3.3-07/08): notifications state.
    // Read fresh on every composition: the value changes when the
    // user answers the system dialog or returns from settings, and
    // row updates recompose this screen while downloads run.
    val notificationAsked by viewModel.notificationPermissionAsked.collectAsState()
    val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    val activity = context as? Activity
    // A denial elsewhere (e.g. the onboarding step) shows the
    // rationale flag — that decision is respected, the reason row
    // never re-asks it.
    val neverAskedBefore = activity == null ||
        !ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.markNotificationPermissionAsked() }
    // First download, never asked, runtime permission exists: one
    // line of reason + Allow / Not now. Either answer records the
    // decision, so the request is asked once, never again.
    val showPermissionReason = activity != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        rows.isNotEmpty() &&
        !notificationsEnabled &&
        !notificationAsked &&
        neverAskedBefore
    // Denied (or notifications off below API 33): one light banner
    // with a settings link. Downloads keep running either way.
    val showOffBanner = !notificationsEnabled && !showPermissionReason

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            DownloadsHeroPanel(
                aggregateBytesPerSecond = aggregateBytesPerSecond,
                runningCount = runningCount,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
            if (showPermissionReason) {
                NotificationReasonRow(
                    onAllow = {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    onNotNow = viewModel::markNotificationPermissionAsked,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            } else if (showOffBanner) {
                NotificationsOffBanner(
                    onOpenSettings = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            if (activity == null) {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        }
                        context.startActivity(intent)
                    },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            TabRow(selectedTabIndex = branch.ordinal) {
                ListBranch.entries.forEach { entry ->
                    Tab(
                        selected = branch == entry,
                        onClick = { viewModel.setBranch(entry) },
                        text = { Text(text = branchLabel(entry)) },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ListFilter.entries.forEach { entry ->
                        FilterChip(
                            selected = filter == entry,
                            onClick = { viewModel.setFilter(entry) },
                            label = { Text(text = filterLabel(entry)) },
                        )
                    }
                }
                SortMenu(sort = sort, onSort = viewModel::setSort)
            }
            // Spec 025 §26 (`hidden`): hidden downloads are excluded
            // from the list unless this is on — the only way to find
            // a hidden row again (and un-hide it from its editor).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = showHidden,
                    onClick = { viewModel.setShowHidden(!showHidden) },
                    label = { Text(text = "Show hidden") },
                    modifier = Modifier.testTag("show-hidden-chip"),
                )
            }
            // Bulk actions (Phase 3.8, T061): whole-branch mode over the
            // listed rows; there is no multi-select yet, so the bar's
            // Clear button is hidden (it only shows with a selection).
            if (rows.isNotEmpty()) {
                BulkActionsBar(
                    selectedCount = 0,
                    branchCount = rows.size,
                    onStartAll = viewModel::startAll,
                    onPauseAll = viewModel::pauseAll,
                    onRemoveAll = viewModel::removeAll,
                    onClearSelection = {},
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (branch == ListBranch.QUEUES) {
                TextButton(
                    onClick = onCategoriesClick,
                    modifier = Modifier.padding(start = 12.dp),
                ) {
                    Text(text = "Categories")
                }
            }
            if (rows.isEmpty()) {
                EmptyListPanel(branch = branch, filter = filter)
            } else {
                val items = listItems(rows, queueNames, branch == ListBranch.QUEUES)
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(
                        items = items,
                        key = { item ->
                            when (item) {
                                is ListItem.Header -> "header-${item.queueId}"
                                is ListItem.Row -> "row-${item.row.id}"
                            }
                        },
                        contentType = { item ->
                            when (item) {
                                is ListItem.Header -> "header"
                                is ListItem.Row -> "row"
                            }
                        },
                    ) { item ->
                        when (item) {
                            is ListItem.Header -> QueueHeader(
                                name = item.name,
                                count = item.count,
                            )
                            is ListItem.Row -> DownloadRow(
                                row = item.row,
                                onClick = { onDownloadClick(item.row.id) },
                                onRefresh = { viewModel.refresh(item.row.id) },
                                onRedownload = { viewModel.redownload(item.row.id) },
                                onSchedule = { viewModel.openScheduleDialog(item.row) },
                                onDecrypt = { decryptTarget = item.row },
                                onMerge = { force -> viewModel.mergeSplitFiles(item.row.id, force) },
                            )
                        }
                    }
                }
            }
        }
        FloatingActionButton(
            onClick = onAddClick,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "Add download",
            )
        }
        // Spec 025 UX-15: the per-download schedule dialog.
        scheduleDialog?.let { dialogState ->
            ScheduleDialog(
                state = dialogState,
                onSave = viewModel::saveSchedule,
                onRemove = viewModel::removeSchedule,
                onDismiss = viewModel::closeScheduleDialog,
            )
        }
        // Spec 025 UX-16: the decrypt dialog for a finished row.
        decryptTarget?.let { target ->
            DecryptDialog(
                fileName = target.fileName,
                onDecrypt = { key, iv ->
                    viewModel.decryptFile(target.id, key, iv)
                    decryptTarget = null
                },
                onDismiss = { decryptTarget = null },
            )
        }
    }
}

private sealed interface ListItem {
    data class Header(val queueId: Long?, val name: String, val count: Int) : ListItem
    data class Row(val row: DownloadsListViewModel.RowUi) : ListItem
}

/** Groups consecutive rows under their queue's header (Queues branch). */
private fun listItems(
    rows: List<DownloadsListViewModel.RowUi>,
    queueNames: Map<Long?, String>,
    grouped: Boolean,
): List<ListItem> {
    if (!grouped) return rows.map { ListItem.Row(it) }
    val items = mutableListOf<ListItem>()
    rows.groupBy { it.queueId }.forEach { (queueId, group) ->
        items += ListItem.Header(
            queueId = queueId,
            name = queueNames[queueId] ?: "Main",
            count = group.size,
        )
        group.forEach { items += ListItem.Row(it) }
    }
    return items
}

private fun branchLabel(branch: ListBranch): String = when (branch) {
    ListBranch.ALL -> "All"
    ListBranch.UNFINISHED -> "Unfinished"
    ListBranch.FINISHED -> "Finished"
    ListBranch.QUEUES -> "Queues"
}

private fun filterLabel(filter: ListFilter): String = when (filter) {
    ListFilter.ALL -> "All"
    ListFilter.ACTIVE -> "Active"
    ListFilter.DONE -> "Done"
}

@Composable
private fun SortMenu(sort: ListSort, onSort: (ListSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(text = "Sort: ${sortLabel(sort)}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ListSort.entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(text = sortLabel(entry)) },
                    onClick = {
                        onSort(entry)
                        expanded = false
                    },
                )
            }
        }
    }
}

private fun sortLabel(sort: ListSort): String = when (sort) {
    ListSort.NAME -> "Name"
    ListSort.SIZE -> "Size"
    ListSort.DATE -> "Date"
    ListSort.STATUS -> "Status"
    ListSort.MANUAL -> "Manual"
}

@Composable
private fun QueueHeader(name: String, count: Int) {
    Text(
        text = "$name · $count",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/**
 * Phase 3.3.3 (T032, FR-3.3-07): the first-download reason row.
 * One line of reason + Allow / Not now. Either tap records the
 * decision in the ViewModel flag — the request is asked once, never
 * again. The system dialog itself launches only from Allow; "Not
 * now" is a decision too, not a deferral.
 */
@Composable
private fun NotificationReasonRow(
    onAllow: () -> Unit,
    onNotNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.onboarding_notifications_body),
                fontSize = 14.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onNotNow) {
                    Text(text = stringResource(R.string.notifications_not_now))
                }
                TextButton(onClick = onAllow) {
                    Text(text = stringResource(R.string.onboarding_allow_notifications))
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    row: DownloadsListViewModel.RowUi,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
    /** Spec 025 §26 (`fileMissing`): re-downloads a row whose published file is gone. */
    onRedownload: () -> Unit,
    /** Spec 025 UX-15: the row menu's "Schedule…" (every row). */
    onSchedule: () -> Unit,
    /** Spec 025 UX-16: the row menu's "Decrypt file…" (finished rows). */
    onDecrypt: () -> Unit,
    /** Spec 025 UX-16: the row menu's merge actions (finished rows; force = merge with gaps). */
    onMerge: (Boolean) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val fraction = row.totalBytes
        ?.takeIf { it > 0 }
        ?.let { row.downloadedBytes.toDouble() / it }
    val filled = fraction?.let { (it * 8).roundToInt().coerceIn(0, 8) } ?: 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = row.extension.uppercase().take(4).ifEmpty { "—" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusText(row.status),
                    style = MaterialTheme.typography.bodyMedium,
                    // FR-3.2-04: a finished row reads "Done" in green
                    // (design-tokens.md `ok` #1E8E5A — not primary,
                    // which is the orange).
                    color = if (row.status == DownloadStatus.COMPLETED) {
                        Color(0xFF1E8E5A)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                // Spec 025 UX-15: the "Scheduled" indicator — the row
                // has a scheduler row (enabled or not).
                if (row.scheduled) {
                    Text(
                        text = "Scheduled",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("scheduled-indicator"),
                    )
                }
                // Spec 025 §26 (`hidden`): the marker — shown only
                // while "Show hidden" is on, so a hidden row can be
                // told apart from a visible one in the same list.
                if (row.hidden) {
                    Text(
                        text = "Hidden",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("hidden-indicator"),
                    )
                }
                // Spec 025 §26 (`fileMissing`): the published file
                // was deleted outside the app — the row says so in
                // the error colour with a Re-download action (the
                // plain redownload — same URL, same name), not a
                // generic error.
                if (row.fileMissing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.testTag("file-missing-indicator"),
                    ) {
                        Text(
                            text = "File missing",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRedownload) {
                            Text(text = "Re-download")
                        }
                    }
                }
                // Phase 6.4 (T044, FR-647): the link-health indicator.
                // HEALTHY shows nothing (no noise for a live link);
                // DEAD warns in the error colour with a Refresh action
                // (the 2.4 refresh path — offered, never automatic);
                // UNKNOWN reads "could not check"; NOT_CHECKED reads
                // "not checked — single-use link".
                val health = row.health
                if (health != null && health.verdict != LinkHealthVerdict.HEALTHY) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.testTag("health-indicator"),
                    ) {
                        Text(
                            text = health.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (health.verdict == LinkHealthVerdict.DEAD) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (health.refreshAvailable) {
                            TextButton(onClick = onRefresh) {
                                Text(text = "Refresh")
                            }
                        }
                    }
                }
            }
            // Build 14 phone verdict, improvement 1 (2026-12-11):
            // a download whose host does not support resume says so
            // next to its size, like 1DM ("Resume: No").
            val bytesText = monoBytes(row.downloadedBytes, row.totalBytes)
            Text(
                text = if (row.resumeSupported) bytesText else "$bytesText · Resume: No",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
            )
            // Spec 025 UX-15/16: the per-row menu — Schedule… on
            // every row; the file ops on finished rows only (they
            // need a published file to operate on).
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "Row actions",
                    )
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Schedule…") },
                        onClick = {
                            menuExpanded = false
                            onSchedule()
                        },
                    )
                    if (row.status == DownloadStatus.COMPLETED) {
                        DropdownMenuItem(
                            text = { Text("Decrypt file…") },
                            onClick = {
                                menuExpanded = false
                                onDecrypt()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Merge split files") },
                            onClick = {
                                menuExpanded = false
                                onMerge(false)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Force-merge") },
                            onClick = {
                                menuExpanded = false
                                onMerge(true)
                            },
                        )
                    }
                }
            }
        }
        // Build 14 phone verdict, improvement 2 (2026-12-11): the
        // 8-segment bar is only for a genuinely parallel download.
        // A single-threaded download shows one straight bar with the
        // real aggregate progress — 8 boxes would fake 8 connections
        // that never existed. An unknown total leaves the bar empty.
        if (row.isParallel) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("segments-$filled"),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                repeat(8) { index ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (index < filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                    )
                }
            }
        } else {
            val progressFraction = fraction?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .testTag("progress-bar"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.primary)
                        .testTag("progress-fill"),
                )
            }
        }
        if (row.status == DownloadStatus.RUNNING && row.bytesPerSecond > 0) {
            Text(
                text = "${formatFileSize(row.bytesPerSecond)}/s",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        // Build 14 phone verdict, Bug 1 (2026-12-11): while the
        // server ignores Range, a resume re-reads the durable prefix
        // from byte 0 — the bar cannot move until the skip finishes,
        // so the row says so with live numbers instead of looking
        // dead at 0.0 MB/s. The byte count above stays at the durable
        // bytes (the truth); this line is the skip, not progress.
        if (row.status == DownloadStatus.RUNNING && row.skipTotalBytes > 0) {
            Text(
                text = "Resuming… ${formatFileSize(row.skippedBytes)} / ${formatFileSize(row.skipTotalBytes)}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** The engine-reported status, as display text — never an invented stage. */
internal fun statusText(status: DownloadStatus): String = when (status) {
    DownloadStatus.QUEUED -> "Queued"
    DownloadStatus.PROBING -> "Checking"
    DownloadStatus.RUNNING -> "Downloading"
    DownloadStatus.PAUSED -> "Paused"
    DownloadStatus.WAITING_NETWORK -> "Waiting for network"
    DownloadStatus.WAITING_LIMIT -> "Waiting for limit"
    DownloadStatus.REFRESHING_LINK -> "Refreshing link"
    DownloadStatus.ERROR -> "Error"
    DownloadStatus.RETRY_WAIT -> "Retrying"
    DownloadStatus.VERIFYING -> "Verifying"
    DownloadStatus.PUBLISHING -> "Finishing"
    DownloadStatus.COMPLETED -> "Done"
    DownloadStatus.FAILED -> "Failed"
    DownloadStatus.CANCELLED -> "Cancelled"
}

private fun monoBytes(downloaded: Long, total: Long?): String {
    val done = formatFileSize(downloaded)
    return if (total == null) done else "$done / ${formatFileSize(total)}"
}

/**
 * Shown INSTEAD of the list when it is empty — never a panel squeezed
 * above the list. The All/All case invites the first download; a
 * filtered branch just says there is nothing here.
 */
@Composable
private fun EmptyListPanel(branch: ListBranch, filter: ListFilter) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(20.dp),
        ) {
            Text(
                text = if (branch == ListBranch.ALL && filter == ListFilter.ALL) {
                    "No downloads yet"
                } else {
                    "Nothing here"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (branch == ListBranch.ALL && filter == ListFilter.ALL) {
                Text(
                    text = "Tap + to add your first download.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
