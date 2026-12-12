package com.neodm.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.model.DownloadEditorTarget
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * The download editor dialog (spec 016, §6 — the 1DM editor;
 * round 1 slim editor, 2026-12-08): after the capture
 * notification's pick step, the user confirms the download's name
 * and folder, then Start enqueues it (a row appears in Downloads).
 * Name defaults to the media file's name; the folder defaults by
 * media type (video -> Video, audio -> Music, image -> Pictures,
 * else the category folder); connections default to 8. The first
 * paint shows only name + folder + Start; everything else waits
 * behind the collapsed "More options".
 *
 * The editor is a pure dialog — the state owns the target
 * ([NeoState.downloadEditorTarget]) and the Start button calls
 * [NeoState.confirmDownloadEditor], which builds the
 * [EnqueueRequest] with the browser session (referrer = the page,
 * user-agent = the tab's UA, source = BROWSER) and runs the same
 * start gates as a pasted link (roaming / daily cap / warn).
 *
 * Spec 025 Batch G1 (§9/§10): the editor's extensions — the folder
 * history (recent folders) + the two saved folders (a toggle between
 * them, which recomputes the name when the user has not edited it)
 * + a SAF folder picker (the chosen folder's access is persisted;
 * the download publishes to a folder of that name via MediaStore —
 * the SAF write path itself is a follow-up, never faked) + the
 * hidden toggle (the name field disables + the row hides) + the
 * expandable advanced section (parts, A/V links, system downloader,
 * referer) + check-URL (a real probe) + paste / open / share / copy
 * + the magnet note (torrents are not available yet — no enqueue)
 * + the refresh pre-fill (old folder/filename, NEW url; the confirm
 * replaces the URL on the same row instead of enqueuing).
 */
@Composable
fun DownloadEditorDialog(state: NeoState, target: DownloadEditorTarget) {
    val c = Neo.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Compose's clipboard manager for the Paste button (the UI
    // copy/paste API — not the system ClipboardManager, which
    // ClipboardPromptTest reserves for the foreground-only reader +
    // the omnibox focus read). Read here, during composition: the
    // click handler below only calls getText() on it.
    val clipboard = LocalClipboardManager.current
    val isRefresh = target.refreshDownloadId != null
    val isMagnet = target.isMagnet
    var name by remember(target) { mutableStateOf(target.fileName) }
    var nameEdited by remember(target) { mutableStateOf(false) }
    var folder by remember(target) { mutableStateOf<String?>(target.folder ?: defaultFolderFor(target.mimeType)) }
    // Round 1 slim editor, "More options": connections (4/8/16,
    // 8 selected), speed limit (null = no limit), Start
    // (true = "Now", false = "Later"), Wi-Fi only (the global
    // Wi-Fi-only rule's current value).
    var connections by remember(target) { mutableStateOf(8) }
    var speedLimitBps by remember(target) { mutableStateOf<Long?>(null) }
    var startNow by remember(target) { mutableStateOf(true) }
    var wifiOnly by remember(target) { mutableStateOf(state.pauseOnMobile) }
    // Build-13 phone verdict (2026-12-11): whether the user TOUCHED
    // the Wi-Fi-only toggle. The toggle's initial state mirrors the
    // global rule (pauseOnMobile) so the row shows its effective
    // state — but the stored flag must be the user's EXPLICIT choice,
    // not a snapshot of the global: a snapshot parks the row forever
    // (the engine ORs row || global), so flipping the global OFF
    // never un-parked it and only remove + re-add started it (1DM's
    // dialog does the same — its checkbox value is the user's choice,
    // `setWifiOnly(checkbox.isChecked())`, and the global only seeds
    // the creation default). Untouched = inherit the global (false).
    var wifiOnlyTouched by remember(target) { mutableStateOf(false) }
    var folderChoiceOpen by remember(target) { mutableStateOf(false) }
    // Spec 025 UX-23: the split A/V pair — the video leg and the
    // separate audio leg, both editable; Start enqueues them as one
    // download (the engine fetches + muxes both legs, §26).
    var videoUrl by remember(target) { mutableStateOf(target.url) }
    var audioUrl by remember(target) { mutableStateOf(target.audioUrl ?: "") }
    // Spec 025 Batch G1 (§9): the hidden toggle + the system-
    // downloader checkbox + the advanced section.
    var hidden by remember(target) { mutableStateOf(target.hidden) }
    var systemDownload by remember(target) { mutableStateOf(target.systemDownload) }
    var showAdvanced by remember(target) { mutableStateOf(false) }
    // The SAF folder picker (UX-22): the chosen tree's access is
    // persisted and the folder name becomes the editor's folder.
    val safPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        state.safDownloadFolderUri = uri.toString()
        safFolderName(uri)?.let { folder = it }
    }
    // E2E run 2 (F09): the editor must NOT auto-focus the Name
    // field on open. The first focusable child used to take focus
    // and pop the soft keyboard, which covered the dialog's own
    // Cancel/Start row — a tap on Start then typed into Name
    // ("1MB.zip" → "m1MB.zip") and the download never started.
    // The content column is focusable and takes the initial focus
    // (first in traversal order, plus this effect as a backstop),
    // so the keyboard stays closed until the user taps a field.
    // The text stays scrollable, so a long editor still reaches
    // every field when the keyboard IS open (user-tapped Name).
    val editorFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { editorFocus.requestFocus() }
    AlertDialog(
        onDismissRequest = { state.closeDownloadEditor() },
        title = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when {
                        isMagnet -> "Torrent link"
                        isRefresh -> "Refresh download"
                        else -> "New download"
                    },
                    fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.size(32.dp).clip(CircleShape).clickable { state.closeDownloadEditor() },
                    contentAlignment = Alignment.Center,
                ) {
                    Ico(NeoIcon.Close, size = 18.dp, tint = c.mute, description = "Close")
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
                    .focusRequester(editorFocus)
                    .focusable(),
            ) {
                // The file row (round 1 slim editor): filename +
                // size · host.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ExtBadge(
                        target.fileName.substringAfterLast('.', "").uppercase()
                            .takeIf { it.isNotBlank() } ?: "FILE",
                        active = false,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            target.fileName,
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val fileMeta = buildList {
                            target.sizeBytes?.let { add(formatBytesShort(it)) }
                            fileHost(target.url)?.let { add(it) }
                        }.joinToString(" · ")
                        if (fileMeta.isNotEmpty()) {
                            Text(
                                fileMeta, color = c.mute, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                // B8 (CP-AUDIO, P1-VS-9): the picked variant declared
                // a companion audio track the resolver could not load
                // — the download will have video only. The warning
                // sits on the first paint (not in "More options"):
                // the user decides with the fact in front of them.
                // A video-only variant never shows this (a clean
                // resolve, no warning).
                if (target.audioFetchFailed) {
                    Text(
                        "The audio track couldn't be loaded — this download will have video only.",
                        color = c.mute, fontSize = 13.sp,
                    )
                }
                // B18 (CP-VS-7, P2-VS-3): the resolved playlist is a
                // live broadcast — the segments are only the current
                // window, so the download captures up to now. The
                // line sits on the first paint beside the audio
                // warning: the user decides with the fact in front
                // of them, instead of getting a partial file
                // presented as complete.
                if (target.isLive) {
                    Text(
                        "Live — captures up to now.",
                        color = c.mute, fontSize = 13.sp,
                    )
                }
                // Spec 025 Batch G1 (§9, magnet form): torrents are
                // deferred (plan only) — the editor says so honestly
                // instead of enqueueing nothing or faking a row.
                if (isMagnet) {
                    Text(
                        "Torrents aren't available yet — this link can't be downloaded. The magnet link is shown below so it can be copied.",
                        color = c.mute, fontSize = 13.sp,
                    )
                }
                // Name (disabled while hidden — a hidden download's
                // name is the captured one, not an edited one).
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Name", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = name,
                        onValueChange = { name = it; nameEdited = true },
                        singleLine = true,
                        enabled = !hidden,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                    // The server's MIME type disagrees with the
                    // extension (spec 019): offer the corrected name.
                    val corrected = target.correctedFileName
                    if (corrected != null && corrected != target.fileName) {
                        FolderChip("Download as $corrected", name == corrected, onClick = { name = corrected; nameEdited = true })
                    }
                }
                // Folder + parts do not apply to blob downloads (the
                // core saves the bytes via MediaStore) — hidden there.
                if (!target.isBlob && !isMagnet) {
                    // Save to (round 1 slim editor): one row — the
                    // current folder + Change. The folder choices
                    // (standard folders, saved folders, history,
                    // SAF picker) live in the choice dialog.
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Save to", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                folderDisplayName(folder),
                                fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Change", color = c.pri, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp))
                                    .clickable { folderChoiceOpen = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        state.safDownloadFolderUri?.takeIf { it.isNotBlank() }?.let { uri ->
                            Text(
                                "Folder access granted: ${safFolderName(Uri.parse(uri)) ?: uri}",
                                color = c.mute, fontSize = 12.sp,
                            )
                        }
                    }
                }
                // The Start button (round 1 slim editor): one
                // full-width orange button — the only decision on
                // the first paint. A refresh target says "Refresh";
                // a magnet link says "Close". The title row's × is
                // the Cancel.
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(c.pri)
                        .clickable {
                            if (isMagnet) {
                                state.closeDownloadEditor()
                            } else if (isRefresh) {
                                scope.launch {
                                    val ok = state.confirmRefreshDownloadEditor(name, folder, videoUrl)
                                    if (!ok) state.toast("Could not refresh the download")
                                }
                            } else {
                                state.confirmDownloadEditor(
                                    name, connections, folder, videoUrl, audioUrl,
                                    // Build-13 phone verdict: only an
                                    // explicitly toggled Wi-Fi-only
                                    // reaches the row (see wifiOnlyTouched
                                    // above) — an untouched toggle
                                    // inherits the global rule instead of
                                    // snapshotting it into the row.
                                    hidden, systemDownload, speedLimitBps, startNow, if (wifiOnlyTouched) wifiOnly else false,
                                )
                            }
                        }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (isMagnet) "Close" else if (isRefresh) "Refresh" else "Start",
                        color = androidx.compose.ui.graphics.Color.White,
                        fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    )
                }
                // "More options" (round 1 slim editor): the power
                // settings, one tap behind the toggle — connections,
                // speed limit, start, Wi-Fi only, hidden, system
                // downloader, A/V links, referer, link actions.
                // Folder / parts do not apply to blob downloads (the
                // core saves the bytes via MediaStore) — hidden there.
                if (!target.isBlob && !isMagnet) {
                    Row(
                        Modifier.fillMaxWidth().clickable { showAdvanced = !showAdvanced },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("More options", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (showAdvanced) "Hide" else "Show", color = c.pri, fontSize = 13.sp)
                    }
                    if (showAdvanced) {
                        // Connections (4/8/16, 8 selected). A playlist
                        // target has no parts — the engine uses its
                        // playlist parallelism — so the row hides
                        // there (Lane F).
                        if (target.playlistSegments == null) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Connections", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(4, 8, 16).forEach { count ->
                                        FolderChip("$count", connections == count, onClick = { connections = count })
                                    }
                                }
                            }
                        }
                        // Speed limit (tap cycles the cap).
                        Row(
                            Modifier.fillMaxWidth().clickable { speedLimitBps = nextSpeedLimit(speedLimitBps) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Speed limit", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(speedLimitLabel(speedLimitBps), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        // Start (Now / Later).
                        Row(
                            Modifier.fillMaxWidth().clickable { startNow = !startNow },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Start", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(if (startNow) "Now" else "Later", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        // Wi-Fi only.
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Wi-Fi only", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Switch(checked = wifiOnly, onCheckedChange = { wifiOnly = it; wifiOnlyTouched = true })
                        }
                        // The hidden toggle + the system-downloader
                        // checkbox (eligible direct files only, OFF).
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Hidden", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Switch(checked = hidden, onCheckedChange = { hidden = it })
                        }
                        if (hidden) {
                            Text(
                                "Hidden downloads don't show in the list.",
                                color = c.mute, fontSize = 12.sp,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("System downloader", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Switch(checked = systemDownload, onCheckedChange = { systemDownload = it })
                        }
                        // Spec 025 UX-23: a split A/V pair shows both
                        // links (editable — the user can correct a leg
                        // before Start).
                        if (target.audioUrl != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Video link", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                BasicTextField(
                                    value = videoUrl,
                                    onValueChange = { videoUrl = it },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                        .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Audio link", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                BasicTextField(
                                    value = audioUrl,
                                    onValueChange = { audioUrl = it },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                        .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
                                )
                            }
                        }
                        // The referer the browser captured (the page
                        // the link came from).
                        target.referer?.takeIf { it.isNotBlank() }?.let { referer ->
                            Text(
                                "From: $referer",
                                color = c.mute, fontSize = 12.sp,
                            )
                        }
                        // The link actions: check the URL (a real probe),
                        // paste a URL, open it in the browser, share /
                        // copy the full link info.
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FolderChip("Check URL", false, onClick = {
                                scope.launch {
                                    val ok = state.probeDownloadUrl(videoUrl)
                                    state.toast(if (ok) "Link is reachable" else "Link could not be reached")
                                }
                            })
                            FolderChip("Paste", false, onClick = {
                                val pasted = clipboard.getText()?.text
                                if (!pasted.isNullOrBlank()) videoUrl = pasted.trim()
                            })
                            FolderChip("Open", false, onClick = {
                                state.openUrl(videoUrl)
                                state.closeDownloadEditor()
                            })
                            // Spec 025 §9 (gap fix 2026-12-03, Gap 18):
                            // share / copy the full link info (filename +
                            // URL + audio leg + referrer) — the same
                            // context the row itself carries — instead of
                            // the bare URL. Cookies / auth headers are
                            // never shared (session secrets).
                            FolderChip("Share", false, onClick = {
                                state.shareEditorLink()
                            })
                            FolderChip("Copy link", false, onClick = {
                                state.copyEditorLink()
                                state.toast("Link copied")
                            })
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {},
    )

    // The Save-to folder choice (round 1 slim editor): the standard
    // folders, the two saved folders, the recent history, and the
    // SAF picker — the old 17-chip wall, one tap behind "Change".
    if (folderChoiceOpen) {
        AlertDialog(
            onDismissRequest = { folderChoiceOpen = false },
            title = { Text("Save to", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FolderChoiceRow("Downloads / NeoDM", folder == null, onClick = { folder = null; folderChoiceOpen = false })
                    FolderChoiceRow("Download", folder == "Download/", onClick = { folder = "Download/"; folderChoiceOpen = false })
                    FolderChoiceRow("Video", folder == "Download/Video", onClick = { folder = "Download/Video"; folderChoiceOpen = false })
                    FolderChoiceRow("Music", folder == "Download/Music", onClick = { folder = "Download/Music"; folderChoiceOpen = false })
                    FolderChoiceRow("Documents", folder == "Download/Documents", onClick = { folder = "Download/Documents"; folderChoiceOpen = false })
                    FolderChoiceRow("Pictures", folder == "Download/Pictures", onClick = { folder = "Download/Pictures"; folderChoiceOpen = false })
                    // The two saved folders (Settings → the download
                    // folder): tapping one selects it and recomputes
                    // the name when the user has not edited it.
                    state.downloadFolderPrimary?.takeIf { it.isNotBlank() }?.let { primary ->
                        FolderChoiceRow(primary, folder == primary, onClick = {
                            folder = primary
                            if (!nameEdited) name = target.fileName
                            folderChoiceOpen = false
                        })
                    }
                    state.downloadFolderSecondary?.takeIf { it.isNotBlank() }?.let { secondary ->
                        FolderChoiceRow(secondary, folder == secondary, onClick = {
                            folder = secondary
                            if (!nameEdited) name = target.fileName
                            folderChoiceOpen = false
                        })
                    }
                    // The recent folders (the last 10 the editor saved into).
                    state.folderHistory.forEach { recent ->
                        FolderChoiceRow(recent, folder == recent, onClick = { folder = recent; folderChoiceOpen = false })
                    }
                    FolderChoiceRow("Choose folder…", false, onClick = { folderChoiceOpen = false; safPicker.launch(null) })
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { folderChoiceOpen = false }) { Text("Cancel", color = c.mute) }
            },
        )
    }
}

/** One row in the Save-to folder choice: label + check when selected. */
@Composable
private fun FolderChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Neo.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (selected) Ico(NeoIcon.Check, size = 18.dp, tint = c.pri, description = "Selected")
    }
}

/** The Save-to row's label: the app default for Auto, else the folder path with " / " separators. */
private fun folderDisplayName(folder: String?): String =
    folder?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }
        ?.split('/')?.joinToString(" / ") ?: "Downloads / NeoDM"

/** The host of a URL (`mirror.example.com`), or null when the URL has none. */
private fun fileHost(url: String): String? =
    runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() }

/** The speed-limit presets the editor's row cycles through (null = no limit). */
private val SPEED_LIMIT_PRESETS: List<Long?> = listOf(null, 1_048_576L, 5_242_880L, 10_485_760L)

/** The next preset after [current] (wraps back to no limit). */
private fun nextSpeedLimit(current: Long?): Long? {
    val i = SPEED_LIMIT_PRESETS.indexOf(current)
    return SPEED_LIMIT_PRESETS[(i + 1) % SPEED_LIMIT_PRESETS.size]
}

/** The speed-limit row's label ("No limit" / "1 MB/s" / ...). */
private fun speedLimitLabel(limitBps: Long?): String = when (limitBps) {
    null -> "No limit"
    1_048_576L -> "1 MB/s"
    5_242_880L -> "5 MB/s"
    10_485_760L -> "10 MB/s"
    else -> "${limitBps / 1_048_576} MB/s"
}

/** One chip in the editor's folder / parts rows. */
@Composable
private fun FolderChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Neo.colors
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(if (selected) c.pri else c.tone)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = if (selected) androidx.compose.ui.graphics.Color.White else c.mute,
        )
    }
}

/** The editor's default folder for a media type (spec 016, §6). Pure — unit-tested. */
fun defaultFolderFor(mimeType: String?): String? = when {
    mimeType?.startsWith("video/") == true -> "Download/Video"
    mimeType?.startsWith("audio/") == true -> "Download/Music"
    mimeType?.startsWith("image/") == true -> "Download/Pictures"
    else -> null
}

/**
 * The folder name of a SAF tree URI (`primary:Download/MyFolder` ->
 * `MyFolder`). Null when the URI carries no usable path — the
 * caller keeps the previous folder then.
 */
fun safFolderName(uri: Uri): String? {
    val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        ?: return null
    val path = documentId.substringAfter(':', "")
    if (path.isBlank()) return null
    return path.substringAfterLast('/').takeIf { it.isNotBlank() }
}

/** Bytes -> "12 KB" / "3.4 MB" (the same shape as the app's other size labels; local — the shared one is file-private). */
private fun formatBytesShort(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024} KB"
    bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0))
    else -> "%.1f GB".format(bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
}
