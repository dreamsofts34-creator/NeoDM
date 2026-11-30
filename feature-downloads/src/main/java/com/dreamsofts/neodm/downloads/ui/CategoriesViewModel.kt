package com.dreamsofts.neodm.downloads.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.data.CategoryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Phase 3.2 (T023, FR-3.2-05/06/07): the categories screen's state.
 * A plain [ViewModel] (the `QueueViewModel` precedent). Create /
 * rename / delete go through [CategoryRepository]; its validation
 * (name non-blank, folder relative with no `..`) surfaces verbatim
 * as the dialog error. Built-ins are never edited or deleted from
 * the UI (the repository would allow it — the screen hides it).
 * Deleting a category never moves a file: rows fall back to General
 * at read time (T022 pins this).
 */
class CategoriesViewModel(
    private val categories: CategoryRepository,
) : ViewModel() {

    sealed interface Dialog {
        data object None : Dialog
        data object Create : Dialog
        data class Edit(val category: CategoryEntity) : Dialog
        data class Delete(val category: CategoryEntity) : Dialog
    }

    val categoriesList: StateFlow<List<CategoryEntity>> = categories.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _dialog = MutableStateFlow<Dialog>(Dialog.None)
    val dialog: StateFlow<Dialog> = _dialog

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    fun openCreate() {
        _error.value = null
        _dialog.value = Dialog.Create
    }

    fun openEdit(category: CategoryEntity) {
        if (category.isBuiltIn) return
        _error.value = null
        _dialog.value = Dialog.Edit(category)
    }

    fun openDelete(category: CategoryEntity) {
        if (category.isBuiltIn) return
        _error.value = null
        _dialog.value = Dialog.Delete(category)
    }

    fun closeDialog() {
        _dialog.value = Dialog.None
        _error.value = null
    }

    fun create(name: String, extensions: String, targetFolder: String) {
        viewModelScope.launch {
            runCatching {
                categories.insert(
                    CategoryEntity(
                        name = name.trim(),
                        extensions = normalizeExtensions(extensions),
                        targetFolder = targetFolder.trim(),
                        isBuiltIn = false,
                    ),
                )
            }.onSuccess { closeDialog() }
                .onFailure { _error.value = it.message ?: "Could not save the category" }
        }
    }

    fun rename(category: CategoryEntity, name: String, extensions: String, targetFolder: String) {
        viewModelScope.launch {
            runCatching {
                categories.update(
                    category.copy(
                        name = name.trim(),
                        extensions = normalizeExtensions(extensions),
                        targetFolder = targetFolder.trim(),
                    ),
                )
            }.onSuccess { closeDialog() }
                .onFailure { _error.value = it.message ?: "Could not save the category" }
        }
    }

    fun delete(category: CategoryEntity) {
        viewModelScope.launch {
            runCatching { categories.delete(category.id) }
                .onSuccess { closeDialog() }
                .onFailure { _error.value = it.message ?: "Could not delete the category" }
        }
    }

    private fun normalizeExtensions(raw: String): String =
        raw.split(',')
            .map { it.trim().lowercase().trimStart('.') }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
}

/** MainActivity builds the categories ViewModel through this factory. */
class CategoriesViewModelFactory(
    private val categories: CategoryRepository,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == CategoriesViewModel::class.java) {
            "CategoriesViewModelFactory only creates CategoriesViewModel"
        }
        return CategoriesViewModel(categories) as T
    }
}
