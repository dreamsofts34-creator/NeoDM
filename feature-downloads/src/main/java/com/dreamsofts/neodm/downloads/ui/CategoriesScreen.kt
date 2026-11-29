package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.downloads.R

/**
 * Phase 3.2 (T023, FR-3.2-05/06/07): the categories screen — the six
 * built-ins plus the user's own categories. Built-ins show a
 * "Built-in" label and no edit / delete actions; custom categories
 * can be renamed or deleted. Deleting one never moves a file: rows
 * whose category is gone resolve to General at read time.
 */
@Composable
fun CategoriesScreen(
    viewModel: CategoriesViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val categories by viewModel.categoriesList.collectAsState()
    val dialog by viewModel.dialog.collectAsState()
    val error by viewModel.error.collectAsState()

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.categories_title),
                style = MaterialTheme.typography.titleLarge,
            )
            TextButton(onClick = viewModel::openCreate) {
                Text(text = stringResource(R.string.categories_new))
            }
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items = categories, key = { it.id }) { category ->
                CategoryRow(
                    category = category,
                    onEdit = { viewModel.openEdit(category) },
                    onDelete = { viewModel.openDelete(category) },
                )
            }
        }
    }

    when (val state = dialog) {
        CategoriesViewModel.Dialog.None -> Unit
        CategoriesViewModel.Dialog.Create -> {
            CategoryEditDialog(
                initial = null,
                error = error,
                onSave = { name, extensions, folder ->
                    viewModel.create(name, extensions, folder)
                },
                onCancel = viewModel::closeDialog,
            )
        }
        is CategoriesViewModel.Dialog.Edit -> {
            CategoryEditDialog(
                initial = state.category,
                error = error,
                onSave = { name, extensions, folder ->
                    viewModel.rename(state.category, name, extensions, folder)
                },
                onCancel = viewModel::closeDialog,
            )
        }
        is CategoriesViewModel.Dialog.Delete -> {
            AlertDialog(
                onDismissRequest = viewModel::closeDialog,
                title = { Text(text = stringResource(R.string.categories_delete_title)) },
                text = {
                    Text(
                        text = "Delete “${state.category.name}”? Downloads already in it stay where they are and show under General.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.delete(state.category) }) {
                        Text(text = stringResource(R.string.add_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::closeDialog) {
                        Text(text = stringResource(R.string.add_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun CategoryRow(
    category: CategoryEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = category.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = listOf(
                    category.extensions.ifEmpty { "any file" },
                    category.targetFolder,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (category.isBuiltIn) {
            Text(
                text = stringResource(R.string.categories_builtin),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            IconButton(onClick = onEdit) {
                Icon(imageVector = Icons.Filled.Edit, contentDescription = "Edit category")
            }
            IconButton(onClick = onDelete) {
                Icon(imageVector = Icons.Filled.Delete, contentDescription = "Delete category")
            }
        }
    }
}

@Composable
private fun CategoryEditDialog(
    initial: CategoryEntity?,
    error: String?,
    onSave: (String, String, String) -> Unit,
    onCancel: () -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var extensions by remember(initial) { mutableStateOf(initial?.extensions ?: "") }
    var folder by remember(initial) { mutableStateOf(initial?.targetFolder ?: "Download") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = if (initial == null) stringResource(R.string.categories_new)
                else stringResource(R.string.categories_edit_title),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(text = stringResource(R.string.categories_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = extensions,
                    onValueChange = { extensions = it },
                    label = { Text(text = stringResource(R.string.categories_extensions)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text(text = stringResource(R.string.categories_folder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, extensions, folder) }) {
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
