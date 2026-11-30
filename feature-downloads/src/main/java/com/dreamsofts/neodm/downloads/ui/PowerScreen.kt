package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadMirrorEntity
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.SiteRuleEntity
import com.dreamsofts.neodm.downloads.R

/**
 * Power screen (Phase 3.14, T095/T097/T102, FR-3.14-03/05/08).
 *
 * The power-user controls in one place: per-queue concurrency, per-
 * download priority, the conflict policy, site rules, mirrors, and
 * backup. All state is hoisted — the screen takes data + callbacks
 * and owns no repository or engine access (the T062 architecture
 * test enforces it).
 *
 * Priority (T095): a download's priority jumps its queue at once —
 * the promotion query orders by `priority DESC, createdAt ASC`, so a
 * change reorders the queue without a restart. The stepper moves the
 * priority by one per tap.
 */
@Composable
fun PowerScreen(
    queues: List<QueueEntity>,
    downloads: List<DownloadEntity>,
    mirrors: Map<Long, List<DownloadMirrorEntity>>,
    siteRules: List<SiteRuleEntity>,
    conflictPolicy: String,
    onSetQueueMaxConcurrent: (Long, Int) -> Unit,
    onSetPriority: (Long, Int) -> Unit,
    onSetConflictPolicy: (String) -> Unit,
    onDeleteSiteRule: (String) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            PowerGroup(title = stringResource(R.string.power_queues)) {
                if (queues.isEmpty()) {
                    Text(stringResource(R.string.power_no_queues), style = MaterialTheme.typography.bodyMedium)
                }
                for (queue in queues) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(queue.name, style = MaterialTheme.typography.bodyLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    onSetQueueMaxConcurrent(queue.id, (queue.maxConcurrent - 1).coerceAtLeast(1))
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = "Fewer at once for ${queue.name}"
                                },
                            ) { Text("−") }
                            Text(
                                "${queue.maxConcurrent}",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                            OutlinedButton(
                                onClick = {
                                    onSetQueueMaxConcurrent(queue.id, (queue.maxConcurrent + 1).coerceAtMost(8))
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = "More at once for ${queue.name}"
                                },
                            ) { Text("+") }
                        }
                    }
                }
            }
        }
        item {
            PowerGroup(title = stringResource(R.string.power_priority)) {
                if (downloads.isEmpty()) {
                    Text(stringResource(R.string.power_no_downloads), style = MaterialTheme.typography.bodyMedium)
                }
                for (download in downloads.take(20)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            download.fileName,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onSetPriority(download.id, download.priority - 1) },
                                modifier = Modifier.semantics {
                                    contentDescription = "Lower priority for ${download.fileName}"
                                },
                            ) { Text("−") }
                            Text(
                                "${download.priority}",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                            OutlinedButton(
                                onClick = { onSetPriority(download.id, download.priority + 1) },
                                modifier = Modifier.semantics {
                                    contentDescription = "Raise priority for ${download.fileName}"
                                },
                            ) { Text("+") }
                        }
                    }
                }
            }
        }
        item {
            PowerGroup(title = stringResource(R.string.power_conflict)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (policy in listOf("RENAME", "OVERWRITE", "SKIP")) {
                        FilterChip(
                            selected = conflictPolicy == policy,
                            onClick = { onSetConflictPolicy(policy) },
                            label = { Text(policy.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.power_conflict_skip_note),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            PowerGroup(title = stringResource(R.string.power_site_rules)) {
                if (siteRules.isEmpty()) {
                    Text(stringResource(R.string.power_no_site_rules), style = MaterialTheme.typography.bodyMedium)
                }
                for (rule in siteRules) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.host, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                rule.captureMode,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        OutlinedButton(onClick = { onDeleteSiteRule(rule.host) }) {
                            Text(stringResource(R.string.power_delete))
                        }
                    }
                }
            }
        }
        item {
            PowerGroup(title = stringResource(R.string.power_mirrors)) {
                val withMirrors = downloads.filter { (mirrors[it.id]?.size ?: 0) > 0 }
                if (withMirrors.isEmpty()) {
                    Text(stringResource(R.string.power_no_mirrors), style = MaterialTheme.typography.bodyMedium)
                }
                for (download in withMirrors) {
                    Column {
                        Text(download.fileName, style = MaterialTheme.typography.bodyLarge)
                        for (mirror in mirrors[download.id].orEmpty()) {
                            Text(mirror.url, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(
                    stringResource(R.string.power_mirrors_note),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            PowerGroup(title = stringResource(R.string.power_backup)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onExportBackup) {
                        Text(stringResource(R.string.power_export))
                    }
                    OutlinedButton(onClick = onImportBackup) {
                        Text(stringResource(R.string.power_import))
                    }
                }
                Text(
                    stringResource(R.string.power_backup_note),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PowerGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
