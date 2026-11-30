package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Bulk-actions bar (Phase 3.8, FR-3.8-04/05/06, contracts §8.4, T061).
 *
 * Start all / Pause all / Remove all over a multi-select or a whole
 * branch. The bar owns only the UI + the confirmation: the actions
 * run through `DownloadCommands` (lane A T006) via the caller's
 * callbacks, which call [com.dreamsofts.neodm.downloads.BulkActions].
 *
 * Remove-all never deletes files by default (FR-3.8-06): the
 * confirmation names the count ("Remove 10 downloads?") and the
 * "Delete files" choice is explicit and unchecked by default.
 *
 * Appended to `DownloadsListScreen` (lane B 3.3) when that screen
 * lands — this file is the bar; the append is the integration point.
 */
@Composable
fun BulkActionsBar(
    selectedCount: Int,
    /** Null = the selection only; non-null = the whole branch size. */
    branchCount: Int?,
    onStartAll: () -> Unit,
    onPauseAll: () -> Unit,
    onRemoveAll: (deleteFiles: Boolean) -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var deleteFiles by remember { mutableStateOf(false) }
    val count = branchCount ?: selectedCount
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.bulk_selected_n, count),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = onStartAll) { Text(stringResource(R.string.bulk_start_all)) }
            OutlinedButton(onClick = onPauseAll) { Text(stringResource(R.string.bulk_pause_all)) }
            Button(
                onClick = { showRemoveConfirm = true },
                modifier = Modifier.semantics { contentDescription = context.getString(R.string.bulk_remove_all) },
            ) { Text(stringResource(R.string.bulk_remove_all)) }
            // Clear only exists with a selection (branch mode has none).
            if (selectedCount > 0) {
                TextButton(onClick = onClearSelection) { Text(stringResource(R.string.common_clear)) }
            }
        }
    }
    if (showRemoveConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirm = false },
            title = { Text(stringResource(R.string.bulk_remove_confirm_n, count)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.bulk_keep_files_note))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = deleteFiles,
                            onCheckedChange = { deleteFiles = it },
                        )
                        Text(stringResource(R.string.bulk_delete_files))
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showRemoveConfirm = false
                    onRemoveAll(deleteFiles)
                }) { Text(stringResource(R.string.common_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}
