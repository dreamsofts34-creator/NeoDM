package com.neodm.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.*
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

private const val ENDPOINT = "https://192.168.1.24:8443/mcp"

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
fun DualScreen(state: NeoState, onBack: () -> Unit, onItemClick: (String) -> Unit = {}) {
    SubScaffold("Dual connection", onBack) {
        Box(
            Modifier.padding(bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Neo.colors.panel).padding(horizontal = 18.dp, vertical = 20.dp),
        ) { DualDiagram() }
        Group {
            ToggleRow("Use both networks", state.dualEnabled, subtitle = "One file, two connections", divider = false) {
                state.dualEnabled = it
            }
        }
        SectionTitle("DATA LIMITS")
        Group {
            SettingRow("Daily mobile data cap", onClick = { onItemClick("Daily mobile data cap") }) {
                ValueChevron("2 GB")
            }
            SettingRow("Use mobile data for", onClick = { onItemClick("Use mobile data for") }) {
                ValueChevron("Files over 100 MB")
            }
            ToggleRow("Warn before using data", state.warnBeforeData) { state.warnBeforeData = it }
            ToggleRow("Stop on roaming", state.stopOnRoaming, divider = false) { state.stopOnRoaming = it }
        }
        Hint(
            "Mobile data is billed by your carrier. NeoDM stops using it once your daily cap " +
                "is reached and carries on over Wi‑Fi alone.",
        )
    }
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
                subtitle = if (state.aiEnabled) "On · local network, auto-off in 30 min" else "Off · nothing is reachable",
                divider = false,
            ) { state.aiEnabled = it }
        }
        Text(
            "Runs a local MCP server inside NeoDM. Connect Claude Code, Cursor or MCP Inspector " +
                "from a computer on the same trusted network.",
            color = c.mute, lineHeight = 22.sp, modifier = Modifier.padding(top = 8.dp, bottom = 18.dp),
        )
        if (!state.aiEnabled) return@SubScaffold

        Text("PAIR A DEVICE", modifier = Modifier.padding(bottom = 8.dp))
        Group {
            Box(
                Modifier.padding(vertical = 12.dp).fillMaxWidth()
                    .background(Color.White, RoundedCornerShape(20.dp)).padding(14.dp),
                contentAlignment = Alignment.Center,
            ) { DemoQr(Modifier.size(176.dp)) }
            Text(
                "4829 1736",
                style = mono(30f, c.ink, FontWeight.Bold).copy(letterSpacing = 3.sp, textAlign = TextAlign.Center),
                modifier = Modifier.fillMaxWidth(),
            )
            Hint("One-time code · valid for 10 minutes", center = true)
            Spacer(Modifier.height(16.dp))
        }
        Spacer(Modifier.height(12.dp))
        Group {
            SettingRow(
                ENDPOINT, subtitle = "Endpoint on your network", divider = false,
                onClick = {
                    clipboard.setText(AnnotatedString(ENDPOINT))
                    state.toast("Endpoint copied")
                },
            ) { Ico(NeoIcon.Clip, size = 20.dp, tint = c.mute) }
        }

        SectionTitle("AUTO-OFF")
        Group {
            Column(Modifier.padding(vertical = 14.dp)) {
                Text("Turn off after", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 10.dp))
                Segmented(listOf("30 min", "Screen off", "Never"), state.aiAutoOff, { it }) { state.aiAutoOff = it }
            }
        }

        SectionTitle("WHAT AI CAN DO")
        Group {
            ToolChips()
            Divider1()
            ToggleRow("Ask me before removing", state.askBeforeRemove, subtitle = "Recommended", divider = false) {
                state.askBeforeRemove = it
            }
        }
        Hint("AI can’t open Settings or see file paths. File names it reads are shared with the AI service you use.")

        SectionTitle("RECENT ACTIVITY")
        Group {
            LogRow("add_download", "Claude Code", "2 min")
            Divider1()
            LogRow("list_downloads", "Claude Code", "2 min")
            Divider1()
            LogRow("pause_downloads", "Cursor", "1 h")
        }
    }
}

@Composable
private fun ToolChips() {
    // FlowRow experimental hai, is liye rows manually banayi hain
    val rows = listOf(
        listOf("list_downloads", "add_download"),
        listOf("pause_downloads", "resume_downloads"),
        listOf("remove_downloads", "start_queue"),
        listOf("stop_queue"),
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
private fun LogRow(tool: String, client: String, time: String) {
    Row(Modifier.padding(vertical = 12.dp)) {
        Text(tool, style = mono(12f, Neo.colors.ink, FontWeight.Bold))
        Text(" $client", style = mono(12f, Neo.colors.mute), modifier = Modifier.weight(1f))
        Text(time, style = mono(12f, Neo.colors.mute))
    }
}

/** Sirf design placeholder hai, scan nahi hoga. Real pairing QR yahan lagayein. */
@Composable
private fun DemoQr(modifier: Modifier) {
    val dark = Color(0xFF15110F)
    Canvas(modifier) {
        val u = size.width / 25f
        fun box(x: Int, y: Int, s: Int, color: Color) =
            drawRect(color, Offset(x * u, y * u), Size(s * u, s * u))
        for (y in 0 until 25) for (x in 0 until 25) {
            if ((x < 8 && y < 8) || (x > 16 && y < 8) || (x < 8 && y > 16)) continue
            if ((x * 7 + y * 13 + x * y * 3 + (x xor y)) % 5 < 2) box(x, y, 1, dark)
        }
        listOf(0 to 0, 18 to 0, 0 to 18).forEach { (x, y) ->
            box(x, y, 7, dark)
            box(x + 1, y + 1, 5, Color.White)
            box(x + 2, y + 2, 3, dark)
        }
    }
}
