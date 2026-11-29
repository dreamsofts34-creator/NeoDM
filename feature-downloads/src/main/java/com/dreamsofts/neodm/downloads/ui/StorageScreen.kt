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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.AutoDeleteChoice
import com.dreamsofts.neodm.downloads.StorageAnalyzer
import com.dreamsofts.neodm.downloads.StorageItem
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Storage screen (Phase 3.10, FR-3.10-04/05/06, contracts §10.3/10.4, T073).
 *
 * Space analysis (biggest files, duplicates by name+size), and the
 * opt-in auto-delete: OFF by default, and when the user runs it the
 * files-only / files+records choice is shown every time — never
 * remembered silently. The caller supplies the items (Room + file
 * system) and performs the deletion via [onAutoDelete]; this screen
 * never deletes anything itself.
 */
@Composable
fun StorageScreen(
    items: List<StorageItem>,
    totalBytes: Long,
    onAutoDelete: (candidates: List<StorageItem>, choice: AutoDeleteChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val biggest = StorageAnalyzer.biggestFiles(items, 5)
    val duplicates = StorageAnalyzer.duplicatesByNameAndSize(items)
    var showAutoDelete by remember { mutableStateOf(false) }
    var autoDeleteChoice by remember { mutableStateOf(AutoDeleteChoice.FILES_ONLY) }
    val candidates = remember(items) {
        StorageAnalyzer.autoDeleteCandidates(items, System.currentTimeMillis(), AUTO_DELETE_AGE_MS)
    }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = stringResource(R.string.storage_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            text = stringResource(R.string.storage_total_n, formatSize(totalBytes)),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(text = stringResource(R.string.storage_biggest), style = MaterialTheme.typography.titleMedium)
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(biggest, key = { it.downloadId }) { item ->
                Text(
                    text = stringResource(R.string.storage_file_row_n, item.fileName, formatSize(item.sizeBytes)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (duplicates.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.storage_duplicates_n, duplicates.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Button(
            onClick = { showAutoDelete = true },
            enabled = candidates.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = context.getString(R.string.storage_autodelete_desc)
            },
        ) { Text(stringResource(R.string.storage_autodelete_n, candidates.size)) }
    }
    if (showAutoDelete) {
        AlertDialog(
            onDismissRequest = { showAutoDelete = false },
            title = { Text(stringResource(R.string.storage_delete_confirm_n, candidates.size)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.storage_autodelete_note))
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(
                            selected = autoDeleteChoice == AutoDeleteChoice.FILES_ONLY,
                            onClick = { autoDeleteChoice = AutoDeleteChoice.FILES_ONLY },
                        )
                        TextButton(onClick = { autoDeleteChoice = AutoDeleteChoice.FILES_ONLY }) {
                            Text(stringResource(R.string.storage_delete_files_only))
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(
                            selected = autoDeleteChoice == AutoDeleteChoice.FILES_AND_RECORDS,
                            onClick = { autoDeleteChoice = AutoDeleteChoice.FILES_AND_RECORDS },
                        )
                        TextButton(onClick = { autoDeleteChoice = AutoDeleteChoice.FILES_AND_RECORDS }) {
                            Text(stringResource(R.string.storage_delete_files_records))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showAutoDelete = false
                    onAutoDelete(candidates, autoDeleteChoice)
                }) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showAutoDelete = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("B", "KiB", "MiB", "GiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return "%.1f %s".format(value, units[unit])
}

/** Auto-delete age: 30 days (FR-3.10-05). */
const val AUTO_DELETE_AGE_MS: Long = 30L * 24 * 60 * 60 * 1000
