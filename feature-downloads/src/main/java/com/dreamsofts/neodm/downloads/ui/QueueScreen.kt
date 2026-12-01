package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.downloads.R

/**
 * Phase 3.4.1 queues screen (T035, FR-3.4-01/02/05, contracts §4.1).
 *
 * One row per queue (Main / Sync / custom): the queue name, live
 * running/queued counts, and the effective concurrency cap — the cap the
 * tier binds to is shown explicitly, so a queue set to 4 on a MID device
 * (parallelFiles 3) reads "Up to 3 at once — device limit", never a
 * silent 4. Per-queue Start/Stop go through the ViewModel into
 * `DownloadCommands` (T006); the screen never touches the engine.
 *
 * The ViewModel is passed in (it is a plain ViewModel — the
 * `DownloadCommands` Hilt binding does not exist yet, so the NavHost
 * wires it; see [QueueViewModel]). T037 appends create/rename/delete +
 * drag-reorder to this screen.
 */
@Composable
fun QueueScreen(
    viewModel: QueueViewModel,
    modifier: Modifier = Modifier,
    // UI v2 (2026-11-30): the Settings "Queues & schedule" row lands
    // here, so the scheduler must be reachable from this screen.
    onSchedulerClick: () -> Unit = {},
) {
    val rows by viewModel.queues.collectAsState()
    // T037: queue management dialogs. `dialog` is null (no dialog),
    // "create" (new queue), or "rename:<id>" (rename that queue).
    var dialog by remember { mutableStateOf<String?>(null) }
    var dialogText by remember { mutableStateOf("") }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { dialogText = ""; dialog = "create" },
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(text = stringResource(R.string.queue_create))
            }
            OutlinedButton(
                onClick = onSchedulerClick,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(text = stringResource(R.string.queue_scheduler))
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(rows, key = { it.queue.id }, contentType = { "queue" }) { row ->
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = row.queue.name,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(
                                R.string.queue_counts,
                                row.running,
                                row.queued,
                            ),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (row.tierBinds) {
                                stringResource(R.string.queue_cap_tier, row.effectiveCap)
                            } else {
                                stringResource(R.string.queue_cap, row.effectiveCap)
                            },
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Button(
                                onClick = { viewModel.startQueue(row.queue.id) },
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Text(text = stringResource(R.string.queue_start))
                            }
                            OutlinedButton(
                                onClick = { viewModel.stopQueue(row.queue.id) },
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Text(text = stringResource(R.string.queue_stop))
                            }
                            // Built-ins (Main / Synchronization) are never
                            // renamed or deleted from the UI — renaming Main
                            // would break the MAIN_NAME lookup, and the
                            // repository refuses deleting built-ins.
                            if (!row.queue.isBuiltIn) {
                                OutlinedButton(
                                    onClick = {
                                        dialogText = row.queue.name
                                        dialog = "rename:${row.queue.id}"
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text(text = stringResource(R.string.queue_rename))
                                }
                                OutlinedButton(
                                    onClick = { viewModel.deleteQueue(row.queue) },
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text(text = stringResource(R.string.queue_delete))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    // Create / rename dialog (T037).
    val dialogState = dialog
    if (dialogState != null) {
        val isCreate = dialogState == "create"
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = {
                Text(
                    text = stringResource(
                        if (isCreate) R.string.queue_create_title else R.string.queue_rename_title,
                    ),
                )
            },
            text = {
                OutlinedTextField(
                    value = dialogText,
                    onValueChange = { dialogText = it },
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.queue_name)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (dialogText.isNotBlank()) {
                            if (isCreate) {
                                viewModel.createQueue(dialogText)
                            } else {
                                val id = dialogState.removePrefix("rename:").toLongOrNull()
                                val queue = rows.firstOrNull { it.queue.id == id }?.queue
                                if (queue != null) viewModel.renameQueue(queue, dialogText)
                            }
                        }
                        dialog = null
                    },
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(text = stringResource(R.string.queue_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) {
                    Text(text = stringResource(R.string.queue_cancel))
                }
            },
        )
    }
}
