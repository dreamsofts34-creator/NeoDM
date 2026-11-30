package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.downloads.R
import com.dreamsofts.neodm.engine.DuplicateVerdict

/**
 * Phase 3.1 (T013/T014/T016): the add-download sheet — grab handle,
 * link field + Paste, probe card, orange Start button (design
 * tokens). The probe runs automatically once a URL is in the field
 * (the benchmark's Start-enabled poll relies on it); Start is
 * enabled only on a successful probe. The probe card shows the
 * name, size (or "unknown size"), the `Resumable` badge, and the
 * current category / queue / Start now-Later choices — tapping the
 * card opens the file-info dialog where those are edited. No row is
 * created before Start, and a failed or trapped probe creates none.
 *
 * The sheet is hosted by MainActivity's Add route (`downloads/add`):
 * a share intent, the Add shortcut, the clipboard prompt and the
 * Downloads FAB all land here with the URL in
 * `savedStateHandle["shared_url"]` ([initialUrl]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddDownloadSheet(
    viewModel: AddDownloadViewModel,
    initialUrl: String?,
    onDismiss: () -> Unit,
    onAdded: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val urlText by viewModel.urlText.collectAsState()
    val urlError by viewModel.urlError.collectAsState()
    val probeState by viewModel.probeState.collectAsState()
    val fileName by viewModel.fileName.collectAsState()
    val suggestion by viewModel.suggestion.collectAsState()
    val duplicateWarning by viewModel.duplicateWarning.collectAsState()
    val categoryId by viewModel.categoryId.collectAsState()
    val queueId by viewModel.queueId.collectAsState()
    val startNow by viewModel.startNow.collectAsState()
    val showFileInfo by viewModel.showFileInfo.collectAsState()
    val categories by viewModel.categoriesList.collectAsState()
    val queues by viewModel.queuesList.collectAsState()
    val addedId by viewModel.addedId.collectAsState()
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) viewModel.setUrl(initialUrl)
    }
    LaunchedEffect(addedId) {
        addedId?.let {
            onAdded(it)
            viewModel.consumeAdded()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.add_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = viewModel::setUrl,
                    label = { Text(text = stringResource(R.string.add_file_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("urlField"),
                )
                TextButton(
                    onClick = {
                        clipboard.getText()?.text?.let { viewModel.paste(it) }
                    },
                    modifier = Modifier.testTag("pasteButton"),
                ) {
                    Text(text = stringResource(R.string.add_paste))
                }
            }
            urlError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            when (val state = probeState) {
                AddDownloadViewModel.ProbeState.Idle -> {
                    Text(
                        text = stringResource(R.string.add_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AddDownloadViewModel.ProbeState.Probing -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = stringResource(R.string.add_checking),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                is AddDownloadViewModel.ProbeState.Ready -> {
                    ProbeCard(
                        fileName = fileName,
                        displaySize = state.displaySize,
                        resumable = state.probe.rangeSupported,
                        categoryName = categories.find { it.id == categoryId }?.name,
                        queueName = queues.find { it.id == queueId }?.name,
                        startNow = startNow,
                        onStartNowChange = viewModel::setStartNow,
                        onEdit = viewModel::openFileInfo,
                        suggestionReason = suggestion?.reason,
                    )
                }
                is AddDownloadViewModel.ProbeState.Failed -> {
                    Text(
                        text = state.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = viewModel::probeNow) {
                        Text(text = stringResource(R.string.add_retry))
                    }
                }
            }
            Button(
                onClick = viewModel::start,
                enabled = probeState is AddDownloadViewModel.ProbeState.Ready,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("startButton"),
            ) {
                Text(text = stringResource(R.string.add_start))
            }
        }
    }

    if (showFileInfo) {
        FileInfoDialog(
            fileName = fileName,
            onFileNameChange = viewModel::setFileName,
            displaySize = (probeState as? AddDownloadViewModel.ProbeState.Ready)?.displaySize
                ?: stringResource(R.string.add_unknown_size),
            categories = categories,
            categoryId = categoryId,
            onCategoryChange = viewModel::setCategory,
            queues = queues,
            queueId = queueId,
            onQueueChange = viewModel::setQueue,
            startNow = startNow,
            onStartNowChange = viewModel::setStartNow,
            onSave = viewModel::closeFileInfo,
            onCancel = viewModel::cancelFileInfo,
        )
    }

    duplicateWarning?.let { warning ->
        DuplicateWarningDialog(
            warning = warning,
            onConfirm = viewModel::confirmDuplicate,
            onDismiss = viewModel::dismissDuplicate,
        )
    }
}

@Composable
private fun ProbeCard(
    fileName: String,
    displaySize: String,
    resumable: Boolean,
    categoryName: String?,
    queueName: String?,
    startNow: Boolean,
    onStartNowChange: (Boolean) -> Unit,
    onEdit: () -> Unit,
    /** Phase 6.2 (T026): the suggestion's one-line reason, null when NIA is off. */
    suggestionReason: String? = null,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("probeCard")
            .clickable(onClick = onEdit),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(text = fileName, style = MaterialTheme.typography.titleMedium)
            // Phase 6.2 (T026): every suggestion shows its reason.
            suggestionReason?.let { reason ->
                Text(
                    text = stringResource(R.string.add_suggestion_reason, reason),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("suggestionReason"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = displaySize,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (resumable) {
                    Text(
                        text = stringResource(R.string.add_resumable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                categoryName?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                queueName?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = startNow,
                    onClick = { onStartNowChange(true) },
                    label = { Text(text = stringResource(R.string.add_start_now)) },
                )
                FilterChip(
                    selected = !startNow,
                    onClick = { onStartNowChange(false) },
                    label = { Text(text = stringResource(R.string.add_later)) },
                )
            }
        }
    }
}

/**
 * Phase 6.3 (T032, FR-637): the duplicate warning. The verdict line
 * names why this add looks like a duplicate, the original file's name
 * and first-download date follow, and the scope line states the index
 * covers only this app's downloads (G-23). A warning never blocks:
 * "Download anyway" proceeds, Cancel enqueues nothing.
 */
@Composable
private fun DuplicateWarningDialog(
    warning: AddDownloadViewModel.DuplicateWarning,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dateText = remember(warning.originalDateMs) {
        java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault())
            .format(java.util.Date(warning.originalDateMs))
    }
    val verdictText = when (warning.verdict) {
        DuplicateVerdict.SAME_URL -> stringResource(R.string.add_duplicate_same_url)
        DuplicateVerdict.SAME_NAME_SIZE -> stringResource(R.string.add_duplicate_same_name_size)
        DuplicateVerdict.PARTIAL_HASH_MATCH -> stringResource(R.string.add_duplicate_partial_hash)
        DuplicateVerdict.NO_MATCH, DuplicateVerdict.EXACT_MATCH ->
            stringResource(R.string.add_duplicate_partial_hash)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.add_duplicate_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = verdictText, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = warning.originalFileName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.add_duplicate_original, dateText),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.add_duplicate_scope),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.add_duplicate_download_anyway))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.add_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileInfoDialog(
    fileName: String,
    onFileNameChange: (String) -> Unit,
    displaySize: String,
    categories: List<CategoryEntity>,
    categoryId: Long?,
    onCategoryChange: (Long?) -> Unit,
    queues: List<QueueEntity>,
    queueId: Long?,
    onQueueChange: (Long?) -> Unit,
    startNow: Boolean,
    onStartNowChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(text = stringResource(R.string.add_file_info)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = onFileNameChange,
                    label = { Text(text = stringResource(R.string.add_name)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fileNameField"),
                )
                Text(
                    text = displaySize,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CategoryDropdown(
                    label = stringResource(R.string.add_category),
                    options = categories.map { it.id to it.name },
                    selectedId = categoryId,
                    onSelected = onCategoryChange,
                )
                CategoryDropdown(
                    label = stringResource(R.string.add_queue),
                    options = queues.map { it.id to it.name },
                    selectedId = queueId,
                    onSelected = onQueueChange,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = startNow,
                        onClick = { onStartNowChange(true) },
                        label = { Text(text = stringResource(R.string.add_start_now)) },
                    )
                    FilterChip(
                        selected = !startNow,
                        onClick = { onStartNowChange(false) },
                        label = { Text(text = stringResource(R.string.add_later)) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) {
                Text(text = stringResource(R.string.add_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(text = stringResource(R.string.add_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryDropdown(
    label: String,
    options: List<Pair<Long, String>>,
    selectedId: Long?,
    onSelected: (Long?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = options.find { it.first == selectedId }?.second ?: ""
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
    ) {
        OutlinedTextField(
            value = selectedName,
            onValueChange = {},
            readOnly = true,
            label = { Text(text = label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(text = name) },
                    onClick = {
                        onSelected(id)
                        expanded = false
                    },
                )
            }
        }
    }
}
