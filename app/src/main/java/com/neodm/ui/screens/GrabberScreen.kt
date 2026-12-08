package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.browser.AdvanceMethod
import com.dreamsofts.neodm.browser.FacebookSource
import com.dreamsofts.neodm.browser.GrabberFilterInfo
import com.dreamsofts.neodm.browser.GrabberSort
import com.dreamsofts.neodm.browser.MegaSource
import com.dreamsofts.neodm.browser.RemoteFile
import com.dreamsofts.neodm.data.HlsAesKey
import com.dreamsofts.neodm.neo.FulgurisBrowserHost
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.mono
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo
import kotlinx.coroutines.launch

/**
 * The Grabber (spec 025 Batch F, §6 + UX-24/25/26/28/29/30;
 * round 1 slim: first paint is search + list + Download only).
 *
 * The media the sniffer found on the current page — video, audio,
 * playlists (HLS/DASH), and files — with multi-select, a filename
 * search, and one full-width Download button at the bottom that
 * downloads the selection through the multi-link path. Tapping a
 * row toggles its selection; long-press also selects. Behind ONE
 * "Advanced" button: size/duration filters, recursion + thread
 * steppers, sort, HLS keys, MEGA/Facebook, refresh/export,
 * select-all, and the multi-link / multi-post options dialogs.
 *
 * OUR design language (cream card, ink text, orange primary) —
 * the 1DM flow (list + select + download), not 1DM's layout.
 * The screen reads the host's [GrabberRepository] through the
 * host; every mutation bumps [tick], which re-reads the list.
 * The repository is in-memory (see proof-batch-f.md — 1DM's own
 * resource list is in-memory, and per-tab data is ephemeral).
 */
@Composable
fun GrabberScreen(state: NeoState, host: FulgurisBrowserHost) {
    val c = Neo.colors
    val scope = rememberCoroutineScope()
    val tabId = host.currentTabId?.toString()
    val pageUrl = host.currentTab()?.url?.takeIf { it.isNotBlank() }
    val pageTitle = host.currentTab()?.title?.takeIf { it.isNotBlank() }
    var tick by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(GrabberSort.NAME_ASC) }
    var filter by remember { mutableStateOf(GrabberFilterInfo()) }
    var showAdvanced by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var showMultiLink by remember { mutableStateOf(false) }
    var showMultiPost by remember { mutableStateOf(false) }
    var showHlsKeys by remember { mutableStateOf(false) }
    var showMega by remember { mutableStateOf(false) }
    var hlsKeys by remember { mutableStateOf<List<HlsAesKey>>(emptyList()) }

    // On open: refresh the snapshot from the sniffer's unified store
    // and, on a Facebook page, add this page's Facebook videos
    // (UX-26) so the normal selection + multi-post flow covers them.
    // On a MEGA page (UX-27) the same: this page's MEGA links join
    // the Grabber (a separate source module — no MEGA API, no login
    // scraping, no decryption; a picked link routes through the §9
    // hand-off and fails honestly when not directly downloadable).
    LaunchedEffect(Unit) {
        host.refreshGrabber()
        if (tabId != null && pageUrl != null && FacebookSource.isFacebookPage(pageUrl)) {
            val videos = host.currentFacebookVideos(pageTitle)
            if (videos.isNotEmpty()) host.grabber.addAll(tabId, videos)
        }
        if (tabId != null && pageUrl != null && MegaSource.isMegaPage(pageUrl)) {
            val links = host.currentMegaLinks(pageTitle)
            if (links.isNotEmpty()) host.grabber.addAll(tabId, links)
        }
        tick++
    }
    LaunchedEffect(showHlsKeys) {
        if (showHlsKeys) {
            hlsKeys = host.hlsAesKeyStore?.allKeys() ?: emptyList()
        }
    }

    // The displayed list: the repository's search (filename + tokens)
    // then the size/duration filter. Unknown size/duration never
    // excludes a row (GrabberFilterInfo.matches).
    val displayed: List<RemoteFile> = if (tabId == null) {
        emptyList()
    } else {
        host.grabber.search(tabId, query).filter { filter.matches(it) }
    }
    // The selection the Download button acts on: the repository's
    // whole selection (not just the search-filtered rows), so the
    // button's label and its action can never disagree.
    val allSelected: List<RemoteFile> = if (tabId == null) {
        emptyList()
    } else {
        host.grabber.getSelectedItems(tabId)
    }
    val allSelectedSize = allSelected.sumOf { it.sizeBytes ?: 0L }
    val filterError = filter.errorMessage()

    Column(
        Modifier.fillMaxSize().background(c.bg)
            .statusBarsPadding().navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    "Grabbed from page",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${displayed.size} found",
                    style = mono(12f, c.mute),
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            IconBtn(NeoIcon.Close, "Close Grabber", onClick = { state.closeGrabber() })
        }
        Spacer(Modifier.height(12.dp))

        // Search: one 48 px field, live-filters the rows by filename.
        Row(
            Modifier.fillMaxWidth().height(48.dp)
                .clip(RoundedCornerShape(14.dp)).background(c.card)
                .border(1.dp, c.line, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(NeoIcon.Search, size = 18.dp, tint = c.mute, description = "Search")
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                decorationBox = { innerTextField ->
                    androidx.compose.foundation.layout.Box {
                        if (query.isEmpty()) {
                            Text("Filter files on this page", color = c.mute, fontSize = 14.sp)
                        }
                        innerTextField()
                    }
                },
            )
        }
        Spacer(Modifier.height(8.dp))

        // Advanced: the one door to everything else (filters,
        // recursion + threads, sort, HLS keys, MEGA/Facebook,
        // refresh/export, select-all, download options).
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "Hide advanced" else "Advanced", color = c.pri)
            }
            Text(
                "${allSelected.size} selected" + if (allSelected.isNotEmpty()) " · ${formatBytes(allSelectedSize)}" else "",
                fontSize = 13.sp,
                color = c.mute,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (showAdvanced) {
            // Actions first: Refresh / Export / HLS keys sit directly
            // under the toggle so they are visible on any screen
            // height — the filter fields below are tall, and on a
            // short window (320x470 in tests) they would otherwise
            // push the actions out of the fixed Column (zero-size
            // measure, never displayed). Sim run 2 (S10) still holds:
            // the HLS-keys action is a TextButton here, not a third
            // OutlinedButton in a row — three OutlinedButtons do not
            // fit 320 px, so the third wrapped into a 24 px-wide,
            // 152 px-tall sliver.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showHlsKeys = true }) {
                    Text("HLS keys", color = c.pri)
                }
                Spacer(Modifier.weight(1f))
                if (pageUrl != null && FacebookSource.isFacebookPage(pageUrl)) {
                    Text("Facebook", fontSize = 12.sp, color = c.mute)
                }
            }
            // Refresh / Export / MEGA. A FlowRow, not a Row: the
            // buttons do not fit 320 px in one line — a Row squeezes
            // the last button into a vertical sliver (sim run 2,
            // S10). The FlowRow wraps the overflow onto a second
            // line; on wider screens all the buttons stay on one
            // line.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (tabId == null) return@OutlinedButton
                        refreshing = true
                        host.refreshGrabberLinks { refreshing = false; tick++ }
                    },
                    enabled = !refreshing,
                ) { Text(if (refreshing) "Refreshing…" else "Refresh links", color = c.pri, fontSize = 13.sp) }
                OutlinedButton(
                    onClick = {
                        if (tabId == null) return@OutlinedButton
                        val exported = host.grabber.exportSelected(tabId)
                        if (exported.isEmpty()) state.toast("Nothing selected to export")
                        else host.copyText(exported)
                    },
                ) { Text("Export", color = c.pri, fontSize = 13.sp) }
                // Spec 025 Batch G1 (UX-27): the MEGA dialog — the
                // token entry + this page's MEGA links (only on a
                // MEGA page).
                if (pageUrl != null && MegaSource.isMegaPage(pageUrl)) {
                    OutlinedButton(onClick = { showMega = true }) {
                        Text("MEGA", color = c.pri, fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            GrabberFilterFields(
                filter = filter,
                onFilterChange = { filter = it },
                error = filterError,
                recursionLevel = host.grabber.recursionLevel,
                onRecursionLevelChange = { host.grabber.recursionLevel = it },
                threadCount = host.grabber.threadCount,
                onThreadCountChange = { host.grabber.threadCount = it },
            )
            Spacer(Modifier.height(8.dp))
            if (filterError != null) {
                Text(filterError, color = c.pri, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
            }
            // Sort.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Sort", fontSize = 13.sp, color = c.mute)
                Spacer(Modifier.weight(1f))
                androidx.compose.foundation.layout.Box {
                    OutlinedButton(onClick = { sortMenuOpen = true }) {
                        Text(sort.label, color = c.pri, fontSize = 13.sp)
                    }
                    DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                        GrabberSort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    sort = option
                                    if (tabId != null) host.grabber.sortList(tabId, option)
                                    sortMenuOpen = false
                                    tick++
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            // Select-all.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = displayed.isNotEmpty() && displayed.all { it.selected },
                    onCheckedChange = { checked ->
                        if (tabId != null) {
                            host.grabber.selectAll(tabId, checked)
                            tick++
                        }
                    },
                )
                Text("Select all (${displayed.size})", fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { showMultiLink = true }) {
                    Text("Download options…", color = c.pri)
                }
                if (pageUrl != null && FacebookSource.isFacebookPage(pageUrl)) {
                    TextButton(onClick = { showMultiPost = true }) {
                        Text("Download as post", color = c.pri)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // The list.
        if (displayed.isEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text(
                if (query.isNotBlank() || filterError != null) "Nothing matches these filters."
                else "No media found on this page yet. Open Advanced to refresh the links.",
                color = c.mute,
                fontSize = 14.sp,
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(displayed, key = { it.url }) { file ->
                    GrabberRow(
                        file = file,
                        onToggleSelected = {
                            if (tabId != null) {
                                host.grabber.update(tabId, file.copy(selected = !file.selected))
                                tick++
                            }
                        },
                    )
                }
            }
        }

        // The Download button (round 1): one full-width orange
        // button, always visible, that downloads the whole
        // selection through the multi-link path with the standard
        // defaults (parts 8, no speed limit, segmented, page title
        // as the filename). The label re-counts live from the
        // repository's selection; nothing selected → dimmed.
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                if (tabId == null) return@Button
                val requests = host.grabber.multiLinkRequests(
                    tabId = tabId,
                    pageUrl = pageUrl ?: "",
                    pageTitle = pageTitle,
                    parts = 8,
                    speedLimitBps = null,
                    advanceMethod = AdvanceMethod.NORMAL,
                    usePageTitle = true,
                    referrer = pageUrl,
                    userAgent = null,
                    incognito = host.currentTab()?.isIncognito == true,
                )
                state.closeGrabber()
                host.startGrabberDownloads(requests)
            },
            enabled = allSelected.isNotEmpty(),
            colors = ButtonDefaults.buttonColors(containerColor = c.pri),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text(
                if (allSelected.isEmpty()) "Select files to download"
                else "Download ${allSelected.size} file${if (allSelected.size == 1) "" else "s"} · ${formatBytes(allSelectedSize)}",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showMultiLink && tabId != null) {
        GrabberMultiDialog(
            title = "Download ${allSelected.size} links",
            pageTitle = pageTitle,
            showWifiOnly = false,
            onDismiss = { showMultiLink = false },
            onConfirm = { parts, speedLimitBps, method, useTitle, wifiOnly ->
                val requests = host.grabber.multiLinkRequests(
                    tabId = tabId,
                    pageUrl = pageUrl ?: "",
                    pageTitle = pageTitle,
                    parts = parts,
                    speedLimitBps = speedLimitBps,
                    advanceMethod = method,
                    usePageTitle = useTitle,
                    referrer = pageUrl,
                    userAgent = null,
                    incognito = host.currentTab()?.isIncognito == true,
                )
                showMultiLink = false
                state.closeGrabber()
                host.startGrabberDownloads(requests)
            },
        )
    }
    if (showMultiPost && tabId != null) {
        GrabberMultiDialog(
            title = "Download as post",
            pageTitle = pageTitle,
            showWifiOnly = true,
            onDismiss = { showMultiPost = false },
            onConfirm = { parts, speedLimitBps, method, useTitle, wifiOnly ->
                val requests = host.grabber.multiPostRequests(
                    tabId = tabId,
                    pageUrl = pageUrl ?: "",
                    postTitle = pageTitle,
                    parts = parts,
                    speedLimitBps = speedLimitBps,
                    advanceMethod = method,
                    wifiOnly = wifiOnly,
                    isAlreadyDownloaded = { host.isAlreadyDownloaded(it) },
                    referrer = pageUrl,
                    userAgent = null,
                    incognito = host.currentTab()?.isIncognito == true,
                )
                showMultiPost = false
                state.closeGrabber()
                host.startGrabberDownloads(requests)
            },
        )
    }
    if (showHlsKeys) {
        HlsKeysDialog(
            keys = hlsKeys,
            onDismiss = { showHlsKeys = false },
            onSave = { keyUri, keyBase64, ivBase64 ->
                scope.launch {
                    val entry = HlsAesKey(
                        keyUri = keyUri,
                        keyBase64 = keyBase64,
                        ivBase64 = ivBase64.ifBlank { null },
                        updatedAt = System.currentTimeMillis(),
                    )
                    val ok = host.hlsAesKeyStore?.putKey(entry) == true
                    if (!ok) state.toast("Invalid key or IV — both must be base64, key 16 bytes, IV 16 bytes")
                    else hlsKeys = host.hlsAesKeyStore?.allKeys() ?: emptyList()
                }
            },
            onDelete = { keyUri ->
                scope.launch {
                    host.hlsAesKeyStore?.removeKey(keyUri)
                    hlsKeys = host.hlsAesKeyStore?.allKeys() ?: emptyList()
                }
            },
        )
    }
    if (showMega && tabId != null) {
        MegaDialog(
            host = host,
            pageTitle = pageTitle,
            onDismiss = { showMega = false },
            onAdded = {
                showMega = false
                tick++
            },
        )
    }
}

/**
 * Formats a byte count for the Grabber rows ("4.9 MiB", "512 KiB",
 * "128 B", "—" when unknown).
 */
fun formatBytes(bytes: Long?): String {
    if (bytes == null) return "—"
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KiB".format(bytes / 1024.0)
        bytes < 1024 * 1024 * 1024 -> "%.1f MiB".format(bytes / (1024.0 * 1024.0))
        else -> "%.2f GiB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }
}

/** Formats a duration in ms for the Grabber rows ("1:23", "45s", "—" when unknown). */
fun formatDuration(durationMs: Long?): String {
    if (durationMs == null) return "—"
    val seconds = durationMs / 1000
    return if (seconds >= 60) "${seconds / 60}:${"%02d".format(seconds % 60)}"
    else "${seconds}s"
}

/** One Grabber row (round 1): a circular tick + filename + mono
 * size/quality meta + a mono format badge. A tap toggles the
 * selection; long-press selects too (batch). The row's only
 * action is the bottom Download button. */
@Composable
private fun GrabberRow(
    file: RemoteFile,
    onToggleSelected: () -> Unit,
) {
    val c = Neo.colors
    val selected = file.selected
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xFFFFF9F4) else c.card)
            .border(
                1.5.dp,
                if (selected) c.pri else c.line,
                RoundedCornerShape(16.dp),
            )
            .combinedClickable(onClick = onToggleSelected, onLongClick = onToggleSelected)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(23.dp)
                .background(if (selected) c.pri else Color.Transparent, CircleShape)
                .border(2.dp, if (selected) c.pri else Color(0xFFCFC3AC), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Ico(NeoIcon.Check, size = 13.dp, tint = Color.White, description = "Selected")
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(
                file.filename,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    append(formatBytes(file.sizeBytes))
                    val quality = file.resolution ?: typeWord(file)
                    append(" · $quality")
                    if (file.durationMs != null) append(" · ${formatDuration(file.durationMs)}")
                },
                style = mono(11.5f, c.mute),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .background(c.bg, RoundedCornerShape(7.dp))
                .border(1.dp, c.line, RoundedCornerShape(7.dp))
                .padding(horizontal = 7.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                file.filename.substringAfterLast('.', "").uppercase()
                    .ifBlank { file.type.name },
                style = mono(10.5f, c.ink, FontWeight.Bold),
                maxLines = 1,
            )
        }
    }
}

/** The Grabber meta's type word: video / audio / playlist, or for
 * a plain file the extension's family (document / archive /
 * installer / file). */
private fun typeWord(file: RemoteFile): String = when (file.type) {
    com.dreamsofts.neodm.browser.MediaKind.VIDEO -> "video"
    com.dreamsofts.neodm.browser.MediaKind.AUDIO -> "audio"
    com.dreamsofts.neodm.browser.MediaKind.PLAYLIST -> "playlist"
    com.dreamsofts.neodm.browser.MediaKind.FILE -> when (
        file.filename.substringAfterLast('.', "").lowercase()
    ) {
        "pdf", "doc", "docx", "txt", "epub", "xls", "xlsx", "ppt", "pptx" -> "document"
        "zip", "rar", "7z", "tar", "gz", "bz2" -> "archive"
        "apk", "exe", "dmg", "msi" -> "installer"
        else -> "file"
    }
}

/**
 * The Grabber's filter fields (size + duration bounds, UX-29's
 * recursion level, UX-30's thread count). Numbers are typed in
 * MiB / seconds; a blank field means "no bound".
 */
@Composable
private fun GrabberFilterFields(
    filter: GrabberFilterInfo,
    onFilterChange: (GrabberFilterInfo) -> Unit,
    error: String?,
    recursionLevel: Int,
    onRecursionLevelChange: (Int) -> Unit,
    threadCount: Int,
    onThreadCountChange: (Int) -> Unit,
) {
    val c = Neo.colors
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = filter.minSizeBytes?.let { (it / (1024.0 * 1024.0)).toString() } ?: "",
                onValueChange = { text ->
                    onFilterChange(filter.copy(minSizeBytes = text.toDoubleOrNull()?.let { (it * 1024 * 1024).toLong() }))
                },
                label = { Text("Min size (MiB)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = filter.maxSizeBytes?.let { (it / (1024.0 * 1024.0)).toString() } ?: "",
                onValueChange = { text ->
                    onFilterChange(filter.copy(maxSizeBytes = text.toDoubleOrNull()?.let { (it * 1024 * 1024).toLong() }))
                },
                label = { Text("Max size (MiB)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = filter.minDurationMs?.let { (it / 1000).toString() } ?: "",
                onValueChange = { text ->
                    onFilterChange(filter.copy(minDurationMs = text.toLongOrNull()?.let { it * 1000 }))
                },
                label = { Text("Min duration (s)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = filter.maxDurationMs?.let { (it / 1000).toString() } ?: "",
                onValueChange = { text ->
                    onFilterChange(filter.copy(maxDurationMs = text.toLongOrNull()?.let { it * 1000 }))
                },
                label = { Text("Max duration (s)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Follow links (recursion)", fontSize = 13.sp, color = c.mute)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { onRecursionLevelChange((recursionLevel - 1).coerceIn(0, 3)) }) {
                Text("−", color = c.pri)
            }
            Text("$recursionLevel", fontSize = 15.sp, modifier = Modifier.padding(horizontal = 8.dp))
            OutlinedButton(onClick = { onRecursionLevelChange((recursionLevel + 1).coerceIn(0, 3)) }) {
                Text("+", color = c.pri)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Download threads", fontSize = 13.sp, color = c.mute)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { onThreadCountChange((threadCount - 1).coerceIn(1, 16)) }) {
                Text("−", color = c.pri)
            }
            Text("$threadCount", fontSize = 15.sp, modifier = Modifier.padding(horizontal = 8.dp))
            OutlinedButton(onClick = { onThreadCountChange((threadCount + 1).coerceIn(1, 16)) }) {
                Text("+", color = c.pri)
            }
        }
    }
}

/**
 * The multi-link (UX-24) / multi-post (UX-25) dialog: parts, speed
 * limit, advance method, and (multi-post) Wi-Fi-only. The
 * multi-link variant also offers "use the page title as the
 * filename"; the multi-post variant always uses the post title.
 */
@Composable
private fun GrabberMultiDialog(
    title: String,
    pageTitle: String?,
    showWifiOnly: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (parts: Int, speedLimitBytesPerSec: Long?, method: AdvanceMethod, useTitle: Boolean, wifiOnly: Boolean) -> Unit,
) {
    val c = Neo.colors
    var partsText by remember { mutableStateOf("8") }
    var speedText by remember { mutableStateOf("") }
    var method by remember { mutableStateOf(AdvanceMethod.NORMAL) }
    var useTitle by remember { mutableStateOf(true) }
    var wifiOnly by remember { mutableStateOf(false) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (pageTitle != null) {
                    Text("Page: $pageTitle", fontSize = 13.sp, color = c.mute, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = partsText,
                    onValueChange = { partsText = it.filter { ch -> ch.isDigit() }.take(2) },
                    label = { Text("Parts (connections)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = speedText,
                    onValueChange = { speedText = it.filter { ch -> ch.isDigit() || ch == '.' }.take(8) },
                    label = { Text("Speed limit (MiB/s, blank = none)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text("Method", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                AdvanceMethod.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clickable { method = option },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = method == option, onClick = { method = option })
                        Text(
                            when (option) {
                                AdvanceMethod.NORMAL -> "Normal (segmented)"
                                AdvanceMethod.SINGLE_CONNECTION -> "Single connection"
                                AdvanceMethod.LATER -> "Enqueue paused (start later)"
                            },
                            fontSize = 14.sp,
                        )
                    }
                }
                if (!showWifiOnly) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useTitle, onCheckedChange = { useTitle = it })
                        Text("Use the page title as the filename", fontSize = 14.sp)
                    }
                }
                if (showWifiOnly) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = wifiOnly, onCheckedChange = { wifiOnly = it })
                        Text("Wi-Fi only", fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val parts = partsText.toIntOrNull()?.coerceIn(1, 32) ?: 8
                    val speed = speedText.toDoubleOrNull()?.let { (it * 1024 * 1024).toLong() }
                    onConfirm(parts, speed, method, useTitle, wifiOnly)
                },
                colors = ButtonDefaults.buttonColors(containerColor = c.pri),
            ) { Text("Download", color = Color.White) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.pri) }
        },
    )
}

/**
 * The HLS AES key manager (UX-28): the stored keys (one per key
 * URI) plus an add/update form. The key and IV are base64; the
 * store rejects anything that is not a 16-byte key / 16-byte IV
 * (HLS AES-128) and the screen toasts on a rejected save.
 */
@Composable
private fun HlsKeysDialog(
    keys: List<HlsAesKey>,
    onDismiss: () -> Unit,
    onSave: (keyUri: String, keyBase64: String, ivBase64: String) -> Unit,
    onDelete: (keyUri: String) -> Unit,
) {
    val c = Neo.colors
    var keyUri by remember { mutableStateOf("") }
    var keyBase64 by remember { mutableStateOf("") }
    var ivBase64 by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("HLS AES keys") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Keys for encrypted (AES-128) playlists. A key is matched by its key URI; the IV is optional when the playlist carries one.",
                    fontSize = 13.sp,
                    color = c.mute,
                )
                Spacer(Modifier.height(8.dp))
                if (keys.isEmpty()) {
                    Text("No keys stored.", fontSize = 14.sp, color = c.mute)
                } else {
                    keys.forEach { key ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(key.keyUri, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            TextButton(onClick = { onDelete(key.keyUri) }) {
                                Text("Delete", color = c.pri, fontSize = 13.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = keyUri,
                    onValueChange = { keyUri = it },
                    label = { Text("Key URI", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = keyBase64,
                    onValueChange = { keyBase64 = it.trim() },
                    label = { Text("Key (base64, 16 bytes)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = ivBase64,
                    onValueChange = { ivBase64 = it.trim() },
                    label = { Text("IV (base64, 16 bytes, optional)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (keyUri.isNotBlank() && keyBase64.isNotBlank()) {
                        onSave(keyUri.trim(), keyBase64.trim(), ivBase64.trim())
                        keyUri = ""
                        keyBase64 = ""
                        ivBase64 = ""
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = c.pri),
            ) { Text("Save key", color = Color.White) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Done", color = c.pri) }
        },
    )
}

/**
 * The MEGA dialog (spec 025 Batch G1, UX-27): the login token
 * entry + this page's MEGA links. The token is stored through
 * the host's [MegaTokenStore] (a credential — never logged, never
 * shown in a row, and the field masks its input). The links are
 * the [MegaSource] extraction (file + folder links, no MEGA API,
 * no login scraping, no decryption); "Add to Grabber" puts them
 * in the Grabber, where the normal selection + download flow
 * routes each picked link through the §9 hand-off (a link that
 * is not directly downloadable fails honestly with its
 * errorReason, never silently). A full MEGA folder browse + API
 * download needs a MEGA API client — a separate spec, not this
 * batch (the dialog says so rather than faking it).
 */
@Composable
private fun MegaDialog(
    host: FulgurisBrowserHost,
    pageTitle: String?,
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    val c = Neo.colors
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var tokenLoaded by remember { mutableStateOf(false) }
    var links by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }
    LaunchedEffect(Unit) {
        val store = host.megaTokenStore
        if (store != null) {
            token = store.token().orEmpty()
            tokenLoaded = true
        }
        links = host.currentMegaLinks(pageTitle)
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("MEGA") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "MEGA links on this page. A login token is needed for links that require one; it is stored on this device only.",
                    fontSize = 13.sp,
                    color = c.mute,
                )
                Spacer(Modifier.height(8.dp))
                if (host.megaTokenStore != null) {
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Login token (optional)", fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = tokenLoaded,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (links.isEmpty()) {
                    Text("No MEGA links found on this page.", fontSize = 14.sp, color = c.mute)
                } else {
                    links.forEach { link ->
                        Text(link.filename, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Folder browsing and API downloads are not available yet — a picked link downloads directly when the server allows it.",
                    fontSize = 12.sp,
                    color = c.mute,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        host.megaTokenStore?.setToken(token.ifBlank { null })
                        val tabId = host.currentTabId?.toString()
                        if (tabId != null && links.isNotEmpty()) {
                            host.grabber.addAll(tabId, links)
                        }
                        onAdded()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = c.pri),
            ) { Text("Add to Grabber", color = Color.White) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.pri) }
        },
    )
}
