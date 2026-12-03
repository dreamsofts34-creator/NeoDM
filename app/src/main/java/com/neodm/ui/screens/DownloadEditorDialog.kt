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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.model.DownloadEditorTarget
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * The download editor dialog (spec 016, §6 — the 1DM editor): after
 * the capture notification's pick step, the user confirms the
 * download's name, folder, and part count, then Start enqueues it
 * (a row appears in Downloads). Name defaults to the media file's
 * name; the folder defaults by media type (video -> Video, audio ->
 * Music, image -> Pictures, else the category folder); parts default
 * to the engine policy (Auto).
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
    var parts by remember(target) { mutableStateOf<Int?>(null) }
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
            Text(
                when {
                    isMagnet -> "Torrent link"
                    isRefresh -> "Refresh download"
                    else -> "Download"
                },
                fontSize = 18.sp, fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
                    .focusRequester(editorFocus)
                    .focusable(),
            ) {
                // The media (name + type + size, when known).
                Text(
                    buildString {
                        append(target.fileName)
                        target.mimeType?.let { append("  ·  $it") }
                        target.sizeBytes?.let { append("  ·  ${formatBytesShort(it)}") }
                    },
                    color = c.mute, fontSize = 13.sp,
                )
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
                    // Folder: the two saved folders (a toggle — the
                    // name recomputes when the user has not edited
                    // it) + the recent history + the SAF picker.
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Folder", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FolderChip("Auto", folder == null, onClick = { folder = null })
                            FolderChip("Download", folder == "Download/", onClick = { folder = "Download/" })
                            FolderChip("Video", folder == "Download/Video", onClick = { folder = "Download/Video" })
                            FolderChip("Music", folder == "Download/Music", onClick = { folder = "Download/Music" })
                            FolderChip("Documents", folder == "Download/Documents", onClick = { folder = "Download/Documents" })
                            FolderChip("Pictures", folder == "Download/Pictures", onClick = { folder = "Download/Pictures" })
                            // The two saved folders (Settings → the
                            // download folder): tapping one selects
                            // it and recomputes the name when the
                            // user has not edited it.
                            state.downloadFolderPrimary?.takeIf { it.isNotBlank() }?.let { primary ->
                                FolderChip(primary, folder == primary, onClick = {
                                    folder = primary
                                    if (!nameEdited) name = target.fileName
                                })
                            }
                            state.downloadFolderSecondary?.takeIf { it.isNotBlank() }?.let { secondary ->
                                FolderChip(secondary, folder == secondary, onClick = {
                                    folder = secondary
                                    if (!nameEdited) name = target.fileName
                                })
                            }
                            // The recent folders (the last 10 the
                            // editor saved into).
                            state.folderHistory.forEach { recent ->
                                FolderChip(recent, folder == recent, onClick = { folder = recent })
                            }
                            FolderChip("Choose folder…", false, onClick = { safPicker.launch(null) })
                        }
                        state.safDownloadFolderUri?.takeIf { it.isNotBlank() }?.let { uri ->
                            Text(
                                "Folder access granted: ${safFolderName(Uri.parse(uri)) ?: uri}",
                                color = c.mute, fontSize = 12.sp,
                            )
                        }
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
                    // The advanced section (parts, A/V links, referer).
                    Row(
                        Modifier.fillMaxWidth().clickable { showAdvanced = !showAdvanced },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("More options", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (showAdvanced) "Hide" else "Show", color = c.pri, fontSize = 13.sp)
                    }
                    if (showAdvanced) {
                        // Parts.
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Parts", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FolderChip("Auto", parts == null, onClick = { parts = null })
                                listOf(1, 2, 4, 8, 16).forEach { count ->
                                    FolderChip("$count", parts == count, onClick = { parts = count })
                                }
                            }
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
        },
        confirmButton = {
            if (isMagnet) {
                Text(
                    "Close", color = c.pri, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                        state.closeDownloadEditor()
                    }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else {
                Text(
                    if (isRefresh) "Refresh" else "Start",
                    color = c.pri, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                        if (isRefresh) {
                            scope.launch {
                                val ok = state.confirmRefreshDownloadEditor(name, folder, videoUrl)
                                if (!ok) state.toast("Could not refresh the download")
                            }
                        } else {
                            state.confirmDownloadEditor(name, parts, folder, videoUrl, audioUrl, hidden, systemDownload)
                        }
                    }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        },
        dismissButton = {
            Text(
                "Cancel", color = c.mute, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                    state.closeDownloadEditor()
                }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    )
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
