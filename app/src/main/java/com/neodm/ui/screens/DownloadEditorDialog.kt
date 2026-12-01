package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.model.DownloadEditorTarget
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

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
 */
@Composable
fun DownloadEditorDialog(state: NeoState, target: DownloadEditorTarget) {
    val c = Neo.colors
    var name by remember(target) { mutableStateOf(target.fileName) }
    var folder by remember(target) { mutableStateOf<String?>(defaultFolderFor(target.mimeType)) }
    var parts by remember(target) { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = { state.closeDownloadEditor() },
        title = { Text("Download", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // The media (name + type + size, when known).
                Text(
                    buildString {
                        append(target.fileName)
                        target.mimeType?.let { append("  ·  $it") }
                        target.sizeBytes?.let { append("  ·  ${formatBytesShort(it)}") }
                    },
                    color = c.mute, fontSize = 13.sp,
                )
                // Name.
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Name", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(c.tone).padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                    // The server's MIME type disagrees with the
                    // extension (spec 019): offer the corrected name.
                    val corrected = target.correctedFileName
                    if (corrected != null && corrected != target.fileName) {
                        FolderChip("Download as $corrected", name == corrected, onClick = { name = corrected })
                    }
                }
                // Folder + parts do not apply to blob downloads (the
                // core saves the bytes via MediaStore) — hidden there.
                if (!target.isBlob) {
                    // Folder.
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
                        }
                    }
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
                }
            }
        },
        confirmButton = {
            Text(
                "Start", color = c.pri, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                    state.confirmDownloadEditor(name, parts, folder)
                }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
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

/** Bytes -> "12 KB" / "3.4 MB" (the same shape as the app's other size labels; local — the shared one is file-private). */
private fun formatBytesShort(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024} KB"
    bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0))
    else -> "%.1f GB".format(bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
}
