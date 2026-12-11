package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.plainClick
import com.dreamsofts.neodm.neo.HistoryEntry
import com.neodm.ui.model.HistoryRange
import com.neodm.ui.model.HistorySort
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.filterHistoryByRange
import com.neodm.ui.model.hostOf
import com.neodm.ui.model.sortHistory
import com.neodm.ui.theme.Neo

/**
 * Bookmarks + History screens (spec 013, A5): full-screen overlays
 * hosted by NeoDmApp (`state.bookmarksOpen` / `state.historyOpen`).
 * Both read the app's own persistent stores (BookmarkStore /
 * HistoryStore) — never `browser.db`, which the main process must not
 * open and which production code never writes (verified 2026-11-30).
 * Tapping a row opens the page in the current tab; the trash button
 * deletes that row; History has a "Clear all" button.
 */

/** The Bookmarks screen: the saved pages, newest first. */
/**
 * The Bookmarks screen (spec 021 B-02): folder chips (All + folders +
 * New folder), the bookmarks in the selected folder, and per-bookmark
 * edit (rename + URL + move to folder) via the edit button.
 */
@Composable
fun BookmarksScreen(state: NeoState) {
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<com.dreamsofts.neodm.neo.Bookmark?>(null) }
    var newFolderOpen by remember { mutableStateOf(false) }
    val shown = remember(state.bookmarks.toList(), selectedFolder) {
        if (selectedFolder == null) state.bookmarks.toList()
        else state.bookmarks.filter { it.folderId == selectedFolder }
    }
    LibraryScreen(
        title = "Bookmarks",
        icon = NeoIcon.Bookmark,
        onClose = { state.bookmarksOpen = false },
        isEmpty = state.bookmarks.isEmpty(),
        emptyText = "No bookmarks yet",
        emptyHint = "Tap the star in the address bar to save a page.",
        // Sim run 1 (S11): the folder-chips row lives ABOVE the list,
        // not inside it — inside the LazyColumn it only composed when
        // bookmarks were non-empty, so a new user could never create
        // a folder before saving a first bookmark. The row now renders
        // above the empty state too.
        aboveList = {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FolderChip("All", selected = selectedFolder == null, onClick = { selectedFolder = null })
                for (folder in state.bookmarkFolders) {
                    FolderChip(
                        folder.name,
                        selected = selectedFolder == folder.id,
                        onClick = { selectedFolder = folder.id },
                    )
                }
                FolderChip("+ New folder", selected = false, onClick = { newFolderOpen = true })
            }
            Spacer(Modifier.height(14.dp))
        },
    ) {
        if (shown.isEmpty()) {
            item(key = "bookmarks-empty-folder") {
                Text(
                    if (selectedFolder == null) "No bookmarks yet" else "No bookmarks in this folder",
                    color = Neo.colors.mute, fontSize = 15.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                )
            }
        } else {
            items(shown, key = { it.url }) { bookmark ->
                LibraryRow(
                    title = bookmark.title,
                    url = bookmark.url,
                    onOpen = {
                        state.bookmarksOpen = false
                        state.openUrl(bookmark.url)
                    },
                    onDelete = { state.removeBookmark(bookmark.url) },
                    onEdit = { editing = bookmark },
                )
            }
        }
    }
    editing?.let { bookmark ->
        BookmarkEditDialog(
            state = state,
            bookmark = bookmark,
            onDismiss = { editing = null },
        )
    }
    if (newFolderOpen) {
        NewBookmarkFolderDialog(
            state = state,
            onDismiss = { newFolderOpen = false },
        )
    }
}

/** One folder chip in the Bookmarks screen's folder row. */
@Composable
private fun FolderChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Neo.colors
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(if (selected) c.pri else c.card)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Color.White else c.ink,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        )
    }
}

/** Edit a bookmark (spec 021 B-02): rename, change the URL, move to a folder, or delete it. */
@Composable
private fun BookmarkEditDialog(
    state: NeoState,
    bookmark: com.dreamsofts.neodm.neo.Bookmark,
    onDismiss: () -> Unit,
) {
    val c = Neo.colors
    var title by remember(bookmark) { mutableStateOf(bookmark.title) }
    var url by remember(bookmark) { mutableStateOf(bookmark.url) }
    var folderId by remember(bookmark) { mutableStateOf(bookmark.folderId) }
    var error by remember(bookmark) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit bookmark", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = c.ink, fontSize = 16.sp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(c.tone).padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        if (title.isEmpty()) Text("Title", color = c.mute, fontSize = 16.sp)
                        inner()
                    },
                )
                BasicTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = c.ink, fontSize = 16.sp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(c.tone).padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        if (url.isEmpty()) Text("URL", color = c.mute, fontSize = 16.sp)
                        inner()
                    },
                )
                Text("Folder", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.mute)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FolderChip("No folder", selected = folderId == null, onClick = { folderId = null })
                    for (folder in state.bookmarkFolders) {
                        FolderChip(
                            folder.name,
                            selected = folderId == folder.id,
                            onClick = { folderId = folder.id },
                        )
                    }
                }
                error?.let { Text(it, color = c.pri, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (title.isBlank() || url.isBlank()) {
                    error = "Title and URL cannot be empty"
                    return@TextButton
                }
                if (!state.renameBookmark(bookmark.url, title)) {
                    error = "Could not save the title"
                    return@TextButton
                }
                if (url.trim() != bookmark.url && !state.editBookmarkUrl(bookmark.url, url)) {
                    error = "That URL is already bookmarked"
                    return@TextButton
                }
                state.moveBookmarkToFolder(url.trim(), folderId)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    state.removeBookmark(bookmark.url)
                    onDismiss()
                }) { Text("Delete") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/** Create a bookmark folder (spec 021 B-02). */
@Composable
private fun NewBookmarkFolderDialog(state: NeoState, onDismiss: () -> Unit) {
    val c = Neo.colors
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New folder", fontWeight = FontWeight.Bold) },
        text = {
            BasicTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = c.ink, fontSize = 16.sp),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(c.tone).padding(horizontal = 12.dp, vertical = 10.dp),
                decorationBox = { inner ->
                    if (name.isEmpty()) Text("Folder name", color = c.mute, fontSize = 16.sp)
                    inner()
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (state.createBookmarkFolder(name) != null) onDismiss()
                },
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/** The History screen: the visited pages, newest first. */
/** The day label for a history entry (spec 021 B-01): "Today", "Yesterday", or the date. */
fun historyDayLabel(visitedAt: Long, now: Long = System.currentTimeMillis()): String {
    val zone = java.util.TimeZone.getDefault()
    val dayOf = { time: Long ->
        val cal = java.util.Calendar.getInstance(zone)
        cal.timeInMillis = time
        cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR)
    }
    val diff = dayOf(now) - dayOf(visitedAt)
    return when {
        diff <= 0 -> "Today"
        diff == 1 -> "Yesterday"
        else -> java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(visitedAt))
    }
}

/** Filters history by title or URL (case-insensitive); a blank query returns the list as-is. */
fun filterHistory(
    entries: List<com.dreamsofts.neodm.neo.HistoryEntry>,
    query: String,
): List<com.dreamsofts.neodm.neo.HistoryEntry> {
    val q = query.trim()
    if (q.isEmpty()) return entries
    return entries.filter {
        it.title.contains(q, ignoreCase = true) || it.url.contains(q, ignoreCase = true)
    }
}

/** Groups history entries by day, newest day first (spec 021 B-01). */
fun groupHistoryByDay(
    entries: List<com.dreamsofts.neodm.neo.HistoryEntry>,
    now: Long = System.currentTimeMillis(),
): List<Pair<String, List<com.dreamsofts.neodm.neo.HistoryEntry>>> {
    val groups = linkedMapOf<String, MutableList<com.dreamsofts.neodm.neo.HistoryEntry>>()
    for (entry in entries) {
        groups.getOrPut(historyDayLabel(entry.visitedAt, now)) { mutableListOf() } += entry
    }
    return groups.entries.map { it.key to it.value.toList() }
}

/**
 * The History screen (spec 021 B-01 + spec 025 UX-02): a search field
 * (title/URL) and day-grouped entries ("Today", "Yesterday", date) —
 * Chrome's shape. UX-02 adds the date/name sort, the date-range
 * filter, the history-limit dialog, and the per-row menu (open in a
 * new / background / incognito tab, copy link, share). The archive
 * keeps up to the user's limit / 90 days; the omnibox's session list
 * stays at 100.
 */
@Composable
fun HistoryScreen(state: NeoState) {
    var query by remember { mutableStateOf("") }
    var limitDialogOpen by remember { mutableStateOf(false) }
    // Range → search → sort, in that order: the range narrows the
    // set, the search narrows it further, the sort orders it.
    val filtered = remember(state.history.toList(), query, state.historyRange, state.historySort) {
        sortHistory(
            filterHistory(filterHistoryByRange(state.history, state.historyRange), query),
            state.historySort,
        )
    }
    val grouped = remember(filtered) { groupHistoryByDay(filtered) }
    LibraryScreen(
        title = "History",
        icon = NeoIcon.History,
        onClose = { state.historyOpen = false },
        isEmpty = state.history.isEmpty(),
        emptyText = "No history yet",
        emptyHint = "Pages you visit will show up here.",
        headerAction = if (state.history.isEmpty()) null else ({
            Text(
                "Clear all",
                color = Neo.colors.pri,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { state.clearHistory() },
            )
        }),
    ) {
        item(key = "history-search") {
            Row(
                Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp))
                    .background(Neo.colors.card).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Ico(NeoIcon.Search, size = 20.dp, tint = Neo.colors.mute)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = Neo.colors.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            Text(
                                "Search history", color = Neo.colors.mute, fontSize = 16.sp,
                                fontWeight = FontWeight.Medium, maxLines = 1,
                            )
                        }
                        inner()
                    },
                )
            }
            Spacer(Modifier.height(14.dp))
        }
        // Spec 025 UX-02: the range filter chips + the sort menu +
        // the limit button (the cap the archive keeps).
        item(key = "history-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    for (range in HistoryRange.entries) {
                        HistoryChip(
                            label = historyRangeLabel(range),
                            selected = state.historyRange == range,
                            onClick = { state.applyHistoryRange(range) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HistorySortMenu(sort = state.historySort, onSort = state::applyHistorySort)
                    Text(
                        "Limit: ${state.historyLimitEntries}",
                        color = Neo.colors.pri,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { limitDialogOpen = true },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        if (filtered.isEmpty()) {
            item(key = "history-no-results") {
                Text(
                    if (query.isBlank() && state.historyRange == HistoryRange.ALL) "No history yet" else "No results",
                    color = Neo.colors.mute, fontSize = 15.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                )
            }
        } else {
            for ((day, dayEntries) in grouped) {
                item(key = "history-day-$day") {
                    Text(
                        day, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
                    )
                }
                items(dayEntries, key = { it.url + it.visitedAt }) { entry ->
                    LibraryRow(
                        title = entry.title,
                        url = entry.url,
                        onOpen = {
                            state.historyOpen = false
                            state.openUrl(entry.url)
                        },
                        onDelete = { state.deleteHistoryEntry(entry.url, entry.visitedAt) },
                        trailing = { HistoryRowMenu(state = state, entry = entry) },
                    )
                }
            }
        }
    }
    // Spec 025 UX-02: the history-limit dialog (the cap the archive keeps).
    if (limitDialogOpen) {
        AlertDialog(
            onDismissRequest = { limitDialogOpen = false },
            title = { Text("History limit", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "How many entries to keep (older ones are dropped).",
                        fontSize = 14.sp, color = Neo.colors.mute,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (limit in listOf(100, 250, 500, 1000)) {
                            HistoryChip(
                                label = "$limit",
                                selected = state.historyLimitEntries == limit,
                                onClick = {
                                    state.applyHistoryLimitEntries(limit)
                                    limitDialogOpen = false
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { limitDialogOpen = false }) { Text("Done") }
            },
        )
    }
}

/** One chip in the History screen's range / limit rows. */
@Composable
private fun HistoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(if (selected) Neo.colors.pri else Neo.colors.card)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = if (selected) androidx.compose.ui.graphics.Color.White else Neo.colors.mute,
        )
    }
}

/** The History screen's sort menu (date newest/oldest, name A–Z). */
@Composable
private fun HistorySortMenu(sort: HistorySort, onSort: (HistorySort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Text(
            "Sort: ${historySortLabel(sort)}",
            color = Neo.colors.pri,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clickable { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (entry in HistorySort.entries) {
                DropdownMenuItem(
                    text = { Text(historySortLabel(entry)) },
                    onClick = {
                        onSort(entry)
                        expanded = false
                    },
                )
            }
        }
    }
}

/** The per-row menu (spec 025 UX-02): open targets, copy link, share. */
@Composable
private fun HistoryRowMenu(state: NeoState, entry: HistoryEntry) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(36.dp).clip(CircleShape).clickable { expanded = true },
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Dots, size = 18.dp, tint = Neo.colors.mute, description = "History actions") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Open in new tab") },
                onClick = {
                    expanded = false
                    state.openHistoryInNewTab(entry)
                },
            )
            DropdownMenuItem(
                text = { Text("Open in background tab") },
                onClick = {
                    expanded = false
                    state.openHistoryInBackgroundTab(entry)
                },
            )
            DropdownMenuItem(
                text = { Text("Open in incognito tab") },
                onClick = {
                    expanded = false
                    state.openHistoryInIncognitoTab(entry)
                },
            )
            DropdownMenuItem(
                text = { Text("Copy link") },
                onClick = {
                    expanded = false
                    state.copyHistoryLink(entry)
                },
            )
            DropdownMenuItem(
                text = { Text("Share") },
                onClick = {
                    expanded = false
                    state.shareHistoryEntry(entry)
                },
            )
        }
    }
}

private fun historySortLabel(sort: HistorySort): String = when (sort) {
    HistorySort.DATE_NEWEST -> "Newest"
    HistorySort.DATE_OLDEST -> "Oldest"
    HistorySort.NAME_A_Z -> "Name A–Z"
}

private fun historyRangeLabel(range: HistoryRange): String = when (range) {
    HistoryRange.ALL -> "All"
    HistoryRange.TODAY -> "Today"
    HistoryRange.LAST_7_DAYS -> "7 days"
    HistoryRange.LAST_30_DAYS -> "30 days"
}

/**
 * The shared full-screen shell: header (icon + title + close, plus an
 * optional action like "Clear all") and either the list or the empty
 * state. The list content is supplied by the caller.
 */
@Composable
private fun LibraryScreen(
    title: String,
    icon: NeoIcon,
    onClose: () -> Unit,
    isEmpty: Boolean,
    emptyText: String,
    emptyHint: String,
    headerAction: (@Composable () -> Unit)? = null,
    /**
     * Content rendered above the list AND above the empty state
     * (sim run 1, S11: Bookmarks' folder-chips row — it must be
     * visible on an empty library so a folder can be created before
     * the first bookmark; History passes nothing and keeps its
     * no-chips-on-empty behaviour by design).
     */
    aboveList: (@Composable () -> Unit)? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(c.pri),
                    contentAlignment = Alignment.Center,
                ) { Ico(icon, tint = Color.White, description = title) }
                Text(
                    title,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                headerAction?.invoke()
                if (headerAction != null) Spacer(Modifier.size(12.dp))
                IconBtn(NeoIcon.Close, "Close $title", onClick = onClose)
            }
        }
        Spacer(Modifier.height(16.dp))
        aboveList?.invoke()
        if (isEmpty) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Ico(icon, size = 48.dp, tint = c.mute, description = null)
                Text(
                    emptyText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    emptyHint,
                    fontSize = 14.sp,
                    color = c.mute,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        } else {
            LazyColumn(
                // Test tag for the history test's scroll-to-index
                // (the list is taller than the viewport once the
                // UX-02 controls row is counted).
                modifier = Modifier.weight(1f).testTag("library-list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                content()
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** One library row: host letter, title + URL, delete button (and an edit button when [onEdit] is set). */
@Composable
private fun LibraryRow(
    title: String,
    url: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onEdit: (() -> Unit)? = null,
    /** Spec 025 UX-02: extra trailing content (the History row's ⋮ menu). */
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Neo.colors
    val host = hostOf(url) ?: url
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card)
            .clickable(onClick = onOpen).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(c.tone2),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                host.firstOrNull()?.uppercase() ?: "?",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = c.pri,
            )
        }
        Column(
            Modifier.weight(1f).padding(start = 12.dp),
        ) {
            Text(
                title.ifBlank { host },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                host,
                fontSize = 13.sp,
                color = c.mute,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onEdit != null) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onEdit),
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Edit, size = 18.dp, tint = c.mute, description = "Edit bookmark") }
        }
        Box(
            Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onDelete),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Trash, size = 18.dp, tint = c.mute, description = "Delete") }
        trailing?.invoke()
    }
}

/**
 * The Reading list screen (Lane G4 — Chrome's "Reading list"):
 * pages saved for later from the menu, newest first. Tap opens the
 * page; the trash removes it. The empty state says so honestly.
 */
@Composable
fun ReadingListScreen(state: NeoState) {
    LibraryScreen(
        title = "Reading list",
        icon = NeoIcon.Bookmark,
        onClose = { state.readingListOpen = false },
        isEmpty = state.readingList.isEmpty(),
        emptyText = "Nothing saved yet",
        emptyHint = "Pages you save for later will show up here.",
    ) {
        items(state.readingList, key = { it.url }) { entry ->
            LibraryRow(
                title = entry.title,
                url = entry.url,
                onOpen = {
                    state.readingListOpen = false
                    state.openUrl(entry.url)
                },
                onDelete = { state.removeReadingListEntry(entry.url) },
            )
        }
    }
}
