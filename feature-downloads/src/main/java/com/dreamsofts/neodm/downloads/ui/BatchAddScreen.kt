package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.BatchProbeResult
import com.dreamsofts.neodm.downloads.PatternExpander
import androidx.compose.ui.platform.LocalContext

/**
 * Batch-add screen (Phase 3.8, FR-3.8-01/02/03, contracts §8.1, T059).
 *
 * Paste or import a link list, probe it (at most 4 at a time — the
 * [com.dreamsofts.neodm.downloads.BatchProber] owns the concurrency),
 * watch probed/total live, see every failed probe with its reason, and
 * add the good ones. The queue cap is respected honestly: the screen
 * shows how many will start now and how many will wait in the queue
 * (the engine starts at most the effective cap; the rest stay QUEUED).
 *
 * State is hoisted: the caller owns the link text, the probe results,
 * and the probe/add actions (the add path is `DownloadCommands.add`,
 * lane A T006 — this screen never calls the engine directly).
 *
 * Spec 025 Batch G1 (UX-19/UX-17): the URL pattern field (expanded
 * into the link list, at most 100 links) + the import options (hide
 * duplicates, skip server check — the caller applies them when it
 * parses) + the advance options (parts, speed limit, advance method
 * — hoisted so the caller passes them to the `EnqueueRequest` on add).
 */
@Composable
fun BatchAddScreen(
    linksText: String,
    onLinksTextChange: (String) -> Unit,
    results: List<BatchProbeResult>,
    probed: Int,
    total: Int,
    isProbing: Boolean,
    /** Effective queue cap (running slots); null = unknown. */
    queueCap: Int?,
    runningCount: Int,
    onProbe: () -> Unit,
    onAdd: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    /** Spec 025 Batch G1 (UX-17): the import options (hoisted). */
    hideDuplicates: Boolean = true,
    onHideDuplicatesChange: (Boolean) -> Unit = {},
    skipServerCheck: Boolean = false,
    onSkipServerCheckChange: (Boolean) -> Unit = {},
    /** Spec 025 Batch G1 (UX-19): the advance options (hoisted). */
    parts: Int? = null,
    onPartsChange: (Int?) -> Unit = {},
    speedLimitKbPerSec: Int = 0,
    onSpeedLimitChange: (Int) -> Unit = {},
    advanceMethod: String = "Auto",
    onAdvanceMethodChange: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val links = linksText.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val good = results.count { it.success }
    val bad = results.filter { !it.success }
    val willStart = queueCap?.let { maxOf(0, it - runningCount) }
    // Spec 025 Batch G1 (UX-19): the pattern field's expansion
    // state (local — the expanded URLs are appended to the link
    // list, the caller owns the list).
    var pattern by remember { mutableStateOf("") }
    var patternNote by remember { mutableStateOf<String?>(null) }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = linksText,
            onValueChange = onLinksTextChange,
            label = { Text(stringResource(R.string.batch_links_label)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.batch_links_desc) },
            minLines = 6,
        )
        // The URL pattern (UX-19): expand into the link list.
        OutlinedTextField(
            value = pattern,
            onValueChange = { pattern = it; patternNote = null },
            label = { Text(stringResource(R.string.batch_pattern_label)) },
            placeholder = { Text(stringResource(R.string.batch_pattern_hint)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    when (val result = PatternExpander.expand(pattern.trim())) {
                        is PatternExpander.Result.Expanded -> {
                            val appended = if (linksText.isBlank()) {
                                result.urls.joinToString("\n")
                            } else {
                                linksText.trimEnd() + "\n" + result.urls.joinToString("\n")
                            }
                            onLinksTextChange(appended)
                            patternNote = context.getString(R.string.batch_pattern_expanded_n, result.urls.size)
                        }
                        is PatternExpander.Result.Rejected -> {
                            patternNote = if (result.count == 0) {
                                context.getString(R.string.batch_pattern_rejected)
                            } else {
                                context.getString(R.string.batch_pattern_too_many_n, result.count)
                            }
                        }
                    }
                },
                enabled = pattern.isNotBlank(),
            ) { Text(stringResource(R.string.batch_expand)) }
            patternNote?.let { note ->
                Text(note, style = MaterialTheme.typography.bodyMedium)
            }
        }
        // The import options (UX-17): the whole row is the toggle
        // (merged semantics, so TalkBack reads the label with it).
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.clickable { onHideDuplicatesChange(!hideDuplicates) }
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Checkbox(checked = hideDuplicates, onCheckedChange = null)
                Text(stringResource(R.string.batch_hide_duplicates))
            }
            Row(
                Modifier.clickable { onSkipServerCheckChange(!skipServerCheck) }
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Checkbox(checked = skipServerCheck, onCheckedChange = null)
                Text(stringResource(R.string.batch_skip_server_check))
            }
        }
        // The advance options (UX-19): parts + speed limit + method.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = parts?.toString() ?: "",
                onValueChange = { text ->
                    onPartsChange(text.toIntOrNull()?.takeIf { it in 1..16 })
                },
                label = { Text(stringResource(R.string.batch_parts_label)) },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
            OutlinedTextField(
                value = if (speedLimitKbPerSec == 0) "" else speedLimitKbPerSec.toString(),
                onValueChange = { text ->
                    onSpeedLimitChange(text.toIntOrNull()?.coerceAtLeast(0) ?: 0)
                },
                label = { Text(stringResource(R.string.batch_speed_limit_label)) },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.batch_advance_method_label))
            listOf("Auto", "Sequential", "Parallel").forEach { method ->
                TextButton(onClick = { onAdvanceMethodChange(method) }) {
                    Text(
                        method,
                        color = if (method == advanceMethod) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onProbe,
                enabled = links.isNotEmpty() && !isProbing,
            ) { Text(stringResource(R.string.batch_probe)) }
            Button(
                onClick = onAdd,
                enabled = good > 0 && !isProbing,
            ) { Text(stringResource(R.string.batch_add_n, good)) }
            TextButton(onClick = onClear) { Text(stringResource(R.string.common_clear)) }
        }
        if (total > 0) {
            Text(
                text = stringResource(R.string.batch_probed_n, probed, total),
                style = MaterialTheme.typography.bodyMedium,
            )
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else probed.toFloat() / total },
                modifier = Modifier.fillMaxWidth(),
            )
            if (willStart != null && good > 0) {
                Text(
                    text = if (good <= willStart) {
                        "$good will start now"
                    } else {
                        "$willStart will start now, ${good - willStart} will wait in the queue"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(bad, key = { it.url }) { result ->
                Text(
                    text = stringResource(R.string.batch_probe_failed_n, result.url, result.reason ?: "PROBE_FAILED"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
