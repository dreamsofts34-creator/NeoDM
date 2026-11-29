package com.dreamsofts.neodm.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import kotlinx.coroutines.launch

/**
 * Debug download trigger (T036, FR-042/FR-043; T033 adds the
 * connection-count field + many-connections toggle).
 *
 * Debug-only screen: a URL field plus Start / Pause / Resume / Cancel
 * controls and a live status/progress readout — the minimum needed to
 * drive the SC-001/SC-002 on-device proof. No user-facing download list,
 * no add-download dialog, no categories or queues (those are Phase 3).
 *
 * The connection-count field drives `EnqueueRequest.requestedConnections`
 * (blank = policy default) and the toggle drives
 * `EngineSettings.setManyConnections` (lifts the per-file ceiling to
 * 128); both are a debug/test trigger only — NO user-facing Settings UI
 * (FR-020/FR-030).
 *
 * Uses the existing [com.dreamsofts.neodm.ui.theme.NeoDMTheme] and
 * design tokens (cream/ink/`#F2501B`, Geist, 8-segment progress); no new
 * UI library. When the total size is unknown (stream mode) the readout
 * shows bytes only, never a fabricated percentage.
 */
@Composable
fun DebugDownloadScreen(
    engine: DownloadEngine,
    engineSettings: EngineSettings,
    onStartService: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var connections by rememberSaveable { mutableStateOf("") }
    val manyConnections by engineSettings.manyConnections.collectAsState(initial = false)
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val summaries by engine.observeAll().collectAsState(initial = emptyList())
    val selected = summaries.firstOrNull { it.id == selectedId }
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Debug download",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Phase 2.1 — segmented parallel downloads.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("File URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = connections,
            onValueChange = { connections = it.filter { ch -> ch.isDigit() } },
            label = { Text("Connections (blank = default)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Many connections (up to 128)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Switch(
                checked = manyConnections,
                onCheckedChange = { checked ->
                    scope.launch { engineSettings.setManyConnections(checked) }
                },
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val target = url.trim()
                    if (target.isEmpty()) return@Button
                    onStartService()
                    scope.launch {
                        selectedId = engine.enqueue(
                            EnqueueRequest(
                                target,
                                requestedConnections = connections.toIntOrNull(),
                            ),
                        )
                    }
                },
                enabled = url.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) { Text("Start") }
            OutlinedButton(
                onClick = { selectedId?.let { scope.launch { engine.pause(it) } } },
                enabled = selected?.status?.name in listOf("RUNNING", "RETRY_WAIT"),
            ) { Text("Pause") }
            OutlinedButton(
                onClick = { selectedId?.let { scope.launch { engine.resume(it) } } },
                enabled = selected?.status?.name == "PAUSED",
            ) { Text("Resume") }
            OutlinedButton(
                onClick = { selectedId?.let { scope.launch { engine.cancel(it) } } },
                enabled = selected != null &&
                    selected.status.name !in listOf("COMPLETED", "FAILED", "CANCELLED"),
            ) { Text("Cancel") }
        }

        selected?.let { summary ->
            DownloadReadout(summary)
        }

        if (summaries.isNotEmpty()) {
            Text(
                text = "Downloads",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            summaries.forEach { summary ->
                DownloadRow(
                    summary = summary,
                    selected = summary.id == selectedId,
                    onClick = { selectedId = summary.id },
                )
            }
        }
    }
}

/** Live status/progress readout for one download. */
@Composable
private fun DownloadReadout(summary: DownloadSummary) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = summary.fileName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = summary.status.name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            EightSegmentProgress(summary)
            Text(
                text = progressText(summary),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The 8-segment progress bar from the design tokens. When the total is
 * unknown, no segment is filled — bytes only, never a fake percentage.
 */
@Composable
private fun EightSegmentProgress(summary: DownloadSummary) {
    val total = summary.totalBytes
    val filled = if (total == null || total <= 0) {
        0
    } else {
        ((summary.downloadedBytes.toDouble() / total) * 8).toInt().coerceIn(0, 8)
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        repeat(8) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        if (index < filled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                    ),
            )
        }
    }
}

@Composable
private fun DownloadRow(
    summary: DownloadSummary,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = summary.fileName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = summary.status.name,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Bytes-only when the total is unknown; never a fabricated percentage. */
internal fun progressText(summary: DownloadSummary): String {
    val downloaded = formatBytes(summary.downloadedBytes)
    val total = summary.totalBytes
    return if (total == null) {
        "$downloaded downloaded"
    } else {
        val percent = (summary.downloadedBytes * 100 / total.coerceAtLeast(1)).coerceIn(0, 100)
        "$downloaded / ${formatBytes(total)} ($percent%)"
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return "%.1f %s".format(value, units[unit])
}
