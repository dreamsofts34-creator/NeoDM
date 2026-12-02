package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.BuildConfig
import com.neodm.ui.components.*
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

@Composable
fun SubScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Neo.colors.bg).plainClick {}
            .statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 40.dp),
    ) {
        Row(Modifier.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(NeoIcon.Back, "Back", onClick = onBack)
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp))
        }
        content()
    }
}

@Composable
private fun Hint(text: String, center: Boolean = false) {
    Text(
        text,
        style = mono(12f, Neo.colors.mute).copy(
            lineHeight = 18.sp, textAlign = if (center) TextAlign.Center else TextAlign.Start,
        ),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    )
}

@Composable
fun MobileDataScreen(
    state: NeoState,
    onBack: () -> Unit,
    onItemClick: (String) -> Unit = {},
) {
    var showCapDialog by remember { mutableStateOf(false) }
    // Beta: the daily cap is a real setting now (EngineSettings
    // .dailyMobileDataCapBytes, null = no cap). The row shows the
    // real usage and opens the editor; "Use mobile data for" was a
    // preview invention with no such setting, so the row is gone.
    SubScaffold("Mobile data", onBack) {
        SectionTitle("DATA LIMITS")
        Group {
            SettingRow(
                "Daily mobile data cap",
                divider = true,
                onClick = { showCapDialog = true },
            ) {
                val cap = state.dailyCapBytes
                val reached = state.dailyCapReached
                Text(
                    if (cap == null) "Not set"
                    else "${formatBytes(state.dailyCapUsedBytes)} of ${formatBytes(cap)} today",
                    style = mono(12.5f, if (reached) Neo.colors.pri else Neo.colors.mute),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Ico(NeoIcon.Chevron, size = 18.dp, tint = Neo.colors.mute)
            }
            ToggleRow("Warn before using data", state.warnBeforeData) { state.warnBeforeData = it }
            ToggleRow("Stop on roaming", state.stopOnRoaming, divider = false) { state.stopOnRoaming = it }
        }
        Hint(
            "Mobile data is billed by your carrier. Downloads on mobile data follow the daily cap and the warnings above.",
        )
        if (showCapDialog) {
            DailyCapDialog(
                currentCapBytes = state.dailyCapBytes,
                onCapChange = { state.dailyCapBytes = it },
                onDismiss = { showCapDialog = false },
            )
        }
    }
}

/** Bytes -> short human text ("512 KB", "1.5 MB", "2.0 GB"). */
private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024} KB"
    bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0))
    else -> "%.1f GB".format(bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
}

/** Cap field (MB) -> bytes. Blank or 0 = null (no cap). Null = unparseable. */
private fun parseCapMb(text: String): Long? {
    val mb = text.trim().toLongOrNull() ?: return null
    if (mb <= 0L) return null
    return mb * 1024L * 1024L
}

/**
 * Daily mobile-data cap editor (MB, empty = no cap). Writes the real
 * cap; once today's mobile usage reaches it, new mobile starts are
 * refused and running mobile downloads are paused.
 */
@Composable
private fun DailyCapDialog(
    currentCapBytes: Long?,
    onCapChange: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Neo.colors
    var text by remember { mutableStateOf(currentCapBytes?.let { (it / (1024L * 1024L)).toString() } ?: "") }
    val valid = text.isBlank() || text.trim().toLongOrNull() != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Daily mobile data cap", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Once today's mobile-data usage reaches this cap, new downloads on mobile data are refused and running ones are paused. Empty means no cap.",
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Cap (MB)") },
                    singleLine = true,
                    isError = !valid,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!valid) Text("Enter a whole number of MB.", color = c.pri, fontSize = 12.5.sp)
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onCapChange(parseCapMb(text))
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * About NeoDM (Beta). Version + build + developer, nothing invented:
 * no links to pages that do not exist yet — the privacy-policy URL is
 * still a placeholder, so it is not linked until it is real.
 */
@Composable
fun AboutScreen(state: NeoState, onBack: () -> Unit) {
    SubScaffold("About NeoDM", onBack) {
        Group {
            SettingRow("Version", divider = true) {
                Text(BuildConfig.VERSION_NAME, style = mono(12.5f, Neo.colors.mute))
            }
            SettingRow("Build", divider = true) {
                Text(BuildConfig.VERSION_CODE.toString(), style = mono(12.5f, Neo.colors.mute))
            }
            SettingRow("Developer", divider = true) {
                Text("Dreamsofts", style = mono(12.5f, Neo.colors.mute))
            }
            SettingRow("Browser engine", divider = false) {
                Text("Based on Fulguris", style = mono(12.5f, Neo.colors.mute))
            }
        }
        Hint("Save only content you have the right to download.")
    }
}
