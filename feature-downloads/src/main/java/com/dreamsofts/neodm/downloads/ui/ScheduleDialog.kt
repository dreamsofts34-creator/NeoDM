package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.data.DownloadScheduleEntity

/**
 * The per-download schedule dialog (spec 025 UX-15 — 1DM's
 * per-download Scheduler, from the row menu).
 *
 * The window is start/end as HH:MM (minutes after midnight; a stop
 * at or before the start wraps past midnight — the overnight rule
 * from the queue scheduler). Wi-Fi-only restricts the window to
 * Wi-Fi. A disabled schedule is kept, not deleted, so the window
 * survives a toggle; Remove deletes the row entirely.
 */
@Composable
fun ScheduleDialog(
    state: DownloadsListViewModel.ScheduleDialogState,
    onSave: (DownloadScheduleEntity) -> Unit,
    onRemove: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val existing = state.schedule
    var enabled by remember(state) { mutableStateOf(existing?.enabled ?: true) }
    var startText by remember(state) { mutableStateOf(existing?.startMinutes?.let(::formatMinutes) ?: "") }
    var endText by remember(state) { mutableStateOf(existing?.stopMinutes?.let(::formatMinutes) ?: "") }
    var wifiOnly by remember(state) { mutableStateOf(existing?.wifi ?: false) }
    var error by remember(state) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Schedule ${state.fileName}", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Enabled", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Start time (HH:MM)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = startText,
                        onValueChange = { startText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF5F1EA)).padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("End time (HH:MM)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = endText,
                        onValueChange = { endText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF5F1EA)).padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Wi-Fi only", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Switch(checked = wifiOnly, onCheckedChange = { wifiOnly = it })
                }
                if (error != null) {
                    Text(error!!, fontSize = 13.sp, color = Color(0xFFB3261E))
                }
            }
        },
        confirmButton = {
            Text(
                "Save", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                    val start = parseTimeOfDay(startText)
                    val end = parseTimeOfDay(endText)
                    if (start == null || end == null) {
                        error = "Enter start and end as HH:MM (00:00–23:59)"
                        return@clickable
                    }
                    onSave(
                        DownloadScheduleEntity(
                            downloadId = state.downloadId,
                            enabled = enabled,
                            startMinutes = start,
                            stopMinutes = end,
                            wifi = wifiOnly,
                            wifiOn = wifiOnly,
                            wifiOff = wifiOnly,
                        ),
                    )
                }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (existing != null) {
                    Text(
                        "Remove", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                            onRemove(state.downloadId)
                        }.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                Text(
                    "Cancel", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        },
    )
}

/**
 * The decrypt dialog (spec 025 UX-16): the AES key + IV for a
 * finished download's file, both base64 (the HLS convention). The
 * decrypted file is saved as `<name>.decrypted` in the same folder;
 * the original is kept.
 */
@Composable
fun DecryptDialog(
    fileName: String,
    onDecrypt: (keyB64: String, ivB64: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var keyText by remember { mutableStateOf("") }
    var ivText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Decrypt $fileName", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Key (base64)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = keyText,
                        onValueChange = { keyText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF5F1EA)).padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("IV (base64)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    BasicTextField(
                        value = ivText,
                        onValueChange = { ivText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF5F1EA)).padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            Text(
                "Decrypt", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                    onDecrypt(keyText.trim(), ivText.trim())
                }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
        dismissButton = {
            Text(
                "Cancel", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onDismiss)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    )
}

/**
 * "HH:MM" → minutes after midnight (null when the text is not a
 * valid 24-hour time). Pure — unit-tested.
 */
fun parseTimeOfDay(text: String): Int? {
    val parts = text.trim().split(":")
    if (parts.size != 2) return null
    // Strict HH:MM — a single-digit hour or minute is a typo, not a time.
    if (parts[0].length != 2 || parts[1].length != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}

/** Minutes after midnight → "HH:MM". Pure — unit-tested. */
fun formatMinutes(minutes: Int): String {
    val hour = (minutes / 60).coerceIn(0, 23)
    val minute = (minutes % 60).coerceIn(0, 59)
    return "%02d:%02d".format(hour, minute)
}
