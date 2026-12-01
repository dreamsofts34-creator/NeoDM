package com.neodm.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.BuildConfig
import com.dreamsofts.neodm.neo.AiSync
import com.dreamsofts.neodm.ui.settings.formatTime
import com.dreamsofts.neodm.ui.settings.qrBitMatrix
import com.dreamsofts.neodm.ui.settings.toImageBitmap
import com.neodm.ui.components.*
import com.neodm.ui.model.AiPermCategory
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

@Composable
private fun SubScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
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
fun DualScreen(
    state: NeoState,
    onBack: () -> Unit,
    onItemClick: (String) -> Unit = {},
) {
    var showCapDialog by remember { mutableStateOf(false) }
    // Beta: the daily cap is a real setting now (EngineSettings
    // .dailyMobileDataCapBytes, null = no cap). The row shows the
    // real usage and opens the editor; "Use mobile data for" was a
    // preview invention with no such setting, so the row is gone.
    val dualAvailable = state.wifiAvailable && state.cellularAvailable
    SubScaffold("Dual connection", onBack) {
        Box(
            Modifier.padding(bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Neo.colors.panel).padding(horizontal = 18.dp, vertical = 20.dp),
        ) { DualDiagram() }
        Group {
            ToggleRow(
                "Use both networks", state.dualEnabled,
                subtitle = if (dualAvailable) "One file, two connections"
                else "Dual needs Wi‑Fi + mobile data",
                divider = false,
                // The owner's rule, exact (Bug 2 Phase A): the switch
                // is ON only when both transports are available, and it
                // cannot be turned on otherwise.
                enabled = dualAvailable || state.dualEnabled,
            ) { state.applyDualPreference(it) }
        }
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
            "Mobile data is billed by your carrier. Turn Dual connection off to use Wi‑Fi only. " +
                "Dual turns on only when Wi‑Fi and mobile data are both available.",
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

@Composable
private fun DualDiagram() {
    val ink = Neo.colors.onPanel
    val pri = Neo.colors.pri
    val measurer = rememberTextMeasurer()
    val top = remember { PathParser().parsePathString("M44 26h92c20 0 24 26 44 30").toPath() }
    val bottom = remember { PathParser().parsePathString("M44 92h92c20 0 24-26 44-30").toPath() }
    Canvas(Modifier.fillMaxWidth().aspectRatio(320f / 120f)) {
        val s = size.width / 320f
        val line = Stroke(2f, cap = StrokeCap.Round)
        scale(s, s, pivot = Offset.Zero) {
            drawPath(top, ink.copy(alpha = .9f), style = line)
            drawPath(bottom, pri, style = line)
            drawRoundRect(Color(0xFFF5F1EA), Offset(180f, 38f), Size(46f, 40f), CornerRadius(10f))
            drawLine(ink, Offset(226f, 58f), Offset(288f, 58f), 2f, StrokeCap.Round)
            drawRoundRect(ink, Offset(288f, 46f), Size(28f, 24f), CornerRadius(6f), style = line)
        }
        fun text(value: String, color: Color, sizeUnits: Float, x: Float, y: Float, centered: Boolean = false) {
            val layout = measurer.measure(
                value, mono(12f, color, FontWeight.Bold).copy(fontSize = (sizeUnits * s).toSp()),
            )
            val left = if (centered) x * s - layout.size.width / 2f else x * s
            drawText(layout, topLeft = Offset(left, y * s - layout.size.height / 2f))
        }
        text("Wi‑Fi", ink, 12f, 0f, 26f)
        text("4G", pri, 12f, 0f, 92f)
        text("NEO", Color(0xFF15110F), 13f, 203f, 58f, centered = true)
    }
}

@Composable
fun AiScreen(state: NeoState, onBack: () -> Unit) {
    val c = Neo.colors
    val clipboard = LocalClipboardManager.current

    SubScaffold("AI control", onBack) {
        Group {
            ToggleRow(
                "Allow AI control", state.aiEnabled,
                subtitle = if (state.aiEnabled) {
                    val host = state.pairingEndpoint
                        ?.substringAfter("://")?.substringBefore('/')
                        ?: "starting…"
                    "On · $host · auto-off ${state.aiAutoOff}"
                } else "Off · nothing is reachable",
                divider = false,
            ) { state.applyAiEnabled(it) }
        }
        Text(
            "Runs a local MCP server inside NeoDM. Connect Claude Code, Cursor or MCP Inspector " +
                "from a computer on the same trusted network.",
            color = c.mute, lineHeight = 22.sp, modifier = Modifier.padding(top = 8.dp, bottom = 18.dp),
        )
        if (!state.aiEnabled) return@SubScaffold

        if (state.pairedDevices.isNotEmpty()) {
            Text("CONNECTED CLIENT", modifier = Modifier.padding(bottom = 8.dp))
            Group {
                state.pairedDevices.forEach { device ->
                    SettingRow(
                        device.displayName, subtitle = device.transport, divider = false,
                    ) {
                        Text(
                            "Disconnect", color = c.pri, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { state.disconnectDevice(device.id) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        Text("PAIR A DEVICE", modifier = Modifier.padding(bottom = 8.dp))
        val offer = state.pairingOffer
        if (offer == null) {
            Group {
                Text(
                    "Generate a one-time pairing code and scan it or copy the link " +
                        "into your AI client. Pairing a new device disconnects the current one.",
                    color = c.mute, lineHeight = 22.sp,
                    modifier = Modifier.padding(top = 14.dp, bottom = 12.dp),
                )
                PrimaryButton(
                    "Generate pairing code", NeoIcon.Plus,
                    onClick = { state.generatePairing() },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                )
                if (state.pairingEndpoint == null) {
                    Hint(state.pairingStatusNote ?: "Server is off")
                }
            }
        } else {
            Group {
                Box(
                    Modifier.padding(vertical = 12.dp).fillMaxWidth()
                        .background(Color.White, RoundedCornerShape(20.dp)).padding(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val qrBitmap = remember(offer.link) { qrBitMatrix(offer.link)?.toImageBitmap() }
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap, contentDescription = "Pairing QR code",
                            modifier = Modifier.size(176.dp),
                        )
                    } else {
                        Text("QR code unavailable", color = c.mute)
                    }
                }
                Text(
                    offer.key,
                    // 18sp (was 20sp): a 22-char key at 20sp + 1sp
                    // letter-spacing is ~285dp, which barely fits a
                    // 360dp screen; 18sp is safe on every screen.
                    style = mono(18f, c.ink, FontWeight.Bold).copy(letterSpacing = 0.5.sp, textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint("One-time code · valid until ${formatTime(offer.expiresAtMs)}", center = true)
                Spacer(Modifier.height(16.dp))
                SettingRow(
                    "Copy pairing key", subtitle = "One-time code", divider = false,
                    onClick = {
                        clipboard.setText(AnnotatedString(offer.key))
                        state.toast("Pairing key copied")
                    },
                ) { Ico(NeoIcon.Clip, size = 20.dp, tint = c.mute) }
            }
            Spacer(Modifier.height(12.dp))
            Group {
                val endpoint = state.pairingEndpoint
                SettingRow(
                    endpoint ?: "Server is off", subtitle = "Endpoint on your network", divider = false,
                    onClick = if (endpoint != null) {
                        {
                            clipboard.setText(AnnotatedString(endpoint))
                            state.toast("Endpoint copied")
                        }
                    } else null,
                ) { Ico(NeoIcon.Clip, size = 20.dp, tint = c.mute) }
            }
            Spacer(Modifier.height(12.dp))
            Group {
                SettingRow(
                    "Copy pairing link", subtitle = offer.link, divider = false,
                    onClick = {
                        clipboard.setText(AnnotatedString(offer.link))
                        state.toast("Pairing link copied")
                    },
                ) { Ico(NeoIcon.Clip, size = 20.dp, tint = c.mute) }
            }
        }
        if (state.onOpenMuseConnect != null) {
            Spacer(Modifier.height(12.dp))
            Group {
                SettingRow(
                    "Open full pairing screen",
                    subtitle = "Connected clients, pairing and last paired time",
                    divider = false,
                    onClick = { state.onOpenMuseConnect?.invoke() },
                ) { Ico(NeoIcon.Chevron, size = 20.dp, tint = c.mute) }
            }
        }

        SectionTitle("AUTO-OFF")
        Group {
            Column(Modifier.padding(vertical = 14.dp)) {
                Text("Turn off after", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 10.dp))
                Segmented(listOf("30 min", "Screen off", "Never"), state.aiAutoOff, { it }) { state.applyAiAutoOff(it) }
            }
        }
        Hint(
            when (state.aiAutoOff) {
                "Screen off" -> "The server stops when the screen turns off."
                "Never" -> "Auto-off after 8 hours — the longest the setting supports."
                else -> "The server stops automatically after 30 minutes."
            },
        )

        SectionTitle("WHAT AI CAN DO")
        Group {
            ToolChips()
            Divider1()
            ToggleRow(
                "Downloads", state.aiPermDownloads,
                subtitle = "List, add, pause, resume and remove downloads",
            ) { state.setAiPerm(AiPermCategory.Downloads, it) }
            ToggleRow(
                "Queue", state.aiPermQueue,
                subtitle = "Start and stop the queue",
            ) { state.setAiPerm(AiPermCategory.Queue, it) }
            ToggleRow(
                "Browser", state.aiPermBrowser,
                subtitle = "Open pages, extract links and media",
                divider = false,
            ) { state.setAiPerm(AiPermCategory.Browser, it) }
            Divider1()
            ToggleRow("Ask me before removing", state.askBeforeRemove, subtitle = "Recommended", divider = false) {
                state.askBeforeRemove = it
            }
        }
        Hint("AI can’t open Settings or see file paths. File names it reads are shared with the AI service you use.")

        SectionTitle("RECENT ACTIVITY")
        Group {
            if (state.recentActivity.isEmpty()) {
                Text(
                    "No AI activity yet", color = c.mute,
                    modifier = Modifier.padding(vertical = 14.dp),
                )
            } else {
                val shown = state.recentActivity.take(5)
                shown.forEachIndexed { index, entry ->
                    LogRow(entry.tool, entry.callerId, entry.outcome, AiSync.relativeTime(entry.atMs))
                    if (index < shown.size - 1) Divider1()
                }
            }
        }
    }
}

@Composable
private fun ToolChips() {
    // Real tool list: 7 baseline tools (McpToolRegistry) + 4 browser tools (BrowserTools.TOOL_NAMES).
    val rows = listOf(
        listOf("list_downloads", "add_download"),
        listOf("pause_downloads", "resume_downloads"),
        listOf("remove_downloads", "start_queue"),
        listOf("stop_queue", "browser_open"),
        listOf("browser_navigate", "browser_extract_links"),
        listOf("browser_extract_media"),
    )
    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                row.forEach { tool ->
                    Text(
                        tool, style = mono(11.5f, Neo.colors.ink),
                        modifier = Modifier.background(Neo.colors.bg, RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LogRow(tool: String, client: String, outcome: String, time: String) {
    Row(Modifier.padding(vertical = 12.dp)) {
        Text(tool, style = mono(12f, Neo.colors.ink, FontWeight.Bold))
        Text(
            " $client · $outcome", style = mono(12f, Neo.colors.mute),
            modifier = Modifier.weight(1f),
        )
        Text(time, style = mono(12f, Neo.colors.mute))
    }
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
