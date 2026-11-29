package com.dreamsofts.neodm.downloads.ui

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.BatchProbeResult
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
) {
    val context = LocalContext.current
    val links = linksText.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val good = results.count { it.success }
    val bad = results.filter { !it.success }
    val willStart = queueCap?.let { maxOf(0, it - runningCount) }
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
