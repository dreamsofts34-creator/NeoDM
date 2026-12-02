package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.webkit.WebViewCompat
import com.dreamsofts.neodm.logging.LogLevel
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.logging.saveTextToDownloads
import com.dreamsofts.neodm.logging.shareText
import com.neodm.ui.components.IconBtn
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.Segmented
import com.neodm.ui.components.mono
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Spec 017 (§2): the Debug logs screen (Settings → Debug logs) —
 * the single place for debugging. The list is the live in-memory
 * ring buffer (last 500 lines); level / tag / search filters narrow
 * it. Copy puts the export (device header + lines) on the clipboard;
 * Save writes it as a .txt in Downloads (share sheet fallback);
 * Clear empties the buffer and the log file. Logs only — no upload,
 * no auto-send, no analytics.
 */
@Composable
fun DebugLogsScreen(state: NeoState, onBack: () -> Unit) {
    val c = Neo.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val entries by NeoLog.entriesFlow.collectAsState()
    // Spec 023 (B-03): the export header carries the System WebView
    // version — video playback (MSE/HLS) depends on the WebView
    // build, so a black player is only diagnosable with this line.
    val webViewVersion = remember(context) {
        runCatching { WebViewCompat.getCurrentWebViewPackage(context)?.versionName }.getOrNull()
    }
    val exportText: () -> String = {
        NeoLog.exportText(NeoLog.deviceInfo(webViewVersion = webViewVersion))
    }
    var levelFilter by remember { mutableStateOf<LogLevel?>(null) }
    var tagFilter by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val visible = remember(entries, levelFilter, tagFilter, query) {
        NeoLog.filterEntries(entries, levelFilter, tagFilter, query)
    }

    Column(
        Modifier.fillMaxSize().background(c.bg)
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(
            Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(NeoIcon.Back, "Back", onClick = onBack)
            Text(
                "Debug logs", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) {
            Segmented(
                listOf(null) + LogLevel.values().toList(),
                levelFilter,
                { it?.label ?: "All" },
            ) { levelFilter = it }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip("All", tagFilter == null) { tagFilter = null }
            for (tag in LogTags.ALL) {
                FilterChip(tag, tagFilter == tag) { tagFilter = tag }
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("Search logs") },
            modifier = Modifier.fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionButton("Copy", Modifier.weight(1f)) {
                clipboard.setText(AnnotatedString(exportText()))
                state.toast("Logs copied")
            }
            ActionButton("Save .txt", Modifier.weight(1f)) {
                scope.launch {
                    val text = exportText()
                    val name = NeoLog.logFileName()
                    val uri = withContext(Dispatchers.IO) {
                        saveTextToDownloads(context, name, text)
                    }
                    if (uri != null) {
                        state.toast("Saved to Downloads/$name")
                    } else {
                        shareText(context, name, text)
                        state.toast("Sharing logs")
                    }
                }
            }
            ActionButton("Clear", Modifier.weight(1f)) {
                NeoLog.clear()
                state.toast("Logs cleared")
            }
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (entries.isEmpty()) "No logs yet" else "No logs match the filters",
                    style = mono(13f, c.mute),
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible.size) { i ->
                    LogLine(visible[i])
                }
            }
        }
    }
}

@Composable
private fun LogLine(entry: com.dreamsofts.neodm.logging.LogEntry) {
    val c = Neo.colors
    val levelColor = levelColor(entry.level)
    val text = remember(entry) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = c.mute)) {
                append(NeoLog.formatTime(entry.timeMillis) + " ")
            }
            withStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.Bold)) {
                append("${entry.level.label}/${entry.tag}: ")
            }
            withStyle(SpanStyle(color = c.ink)) {
                append(entry.message)
            }
        }
    }
    Text(text, style = mono(11.5f, c.ink), modifier = Modifier.fillMaxWidth())
}

@Composable
private fun levelColor(level: LogLevel): Color = when (level) {
    LogLevel.VERBOSE, LogLevel.DEBUG -> Neo.colors.mute
    LogLevel.INFO -> Neo.colors.ink
    LogLevel.WARN -> Neo.colors.pri
    LogLevel.ERROR -> Color(0xFFC62828)
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Neo.colors
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.clip(shape)
            .background(if (selected) c.ink else c.card)
            .border(1.dp, if (selected) c.ink else c.line, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
            color = if (selected) c.bg else c.mute,
        )
    }
}

@Composable
private fun ActionButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Neo.colors
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.height(44.dp).clip(shape).background(c.card)
            .border(1.dp, c.line, shape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
    }
}
