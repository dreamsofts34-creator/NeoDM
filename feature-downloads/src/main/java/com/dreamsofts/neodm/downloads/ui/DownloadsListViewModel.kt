package com.dreamsofts.neodm.downloads.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.CategoryResolver
import com.dreamsofts.neodm.downloads.di.ListBranch
import com.dreamsofts.neodm.downloads.di.ListFilter
import com.dreamsofts.neodm.downloads.di.ListPreferences
import com.dreamsofts.neodm.downloads.di.ListSort
import com.dreamsofts.neodm.runtime.LinkHealth
import com.dreamsofts.neodm.runtime.LinkHealthStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Phase 3.2 (T020, FR-3.2-01/02/03/04): the Downloads list's state.
 * A plain [ViewModel] (the `QueueViewModel` precedent — MainActivity
 * builds it through [DownloadsListViewModelFactory], tests construct
 * it directly with fakes).
 *
 * The branch is a Room query, never an in-memory list: the branch +
 * filter translate to a status set and the sort to a `DownloadSort`,
 * and [DownloadCommands.observeBranch] re-runs on any row change
 * (gate fix 2026-11-28: the ViewModel read the repository directly,
 * which the architecture test forbids in UI — the read moved into
 * the command layer, next to the writes).
 * Live progress comes from [DownloadCommands.list] (the engine's
 * summaries — rate, status, bytes) merged onto the rows by id; no
 * per-row `observe(id)` flow is ever opened (Q4). Sort / filter
 * persist per branch in [ListPreferences].
 */
class DownloadsListViewModel(
    private val commands: DownloadCommands,
    private val listPreferences: ListPreferences,
    private val queues: QueueRepository,
    // Phase 6.4 (T044): the dead-link health verdicts — the worker
    // writes, this list reads. The shared singleton comes from the
    // factory (MainActivity injects it); a ViewModel built without it
    // in tests reads an empty store.
    private val linkHealthStore: LinkHealthStore,
) : ViewModel() {

    data class RowUi(
        val id: Long,
        val fileName: String,
        val extension: String,
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val status: DownloadStatus,
        val bytesPerSecond: Long,
        val categoryId: Long?,
        val queueId: Long?,
        /** The last health-check verdict for this link (null = never checked). */
        val health: LinkHealth? = null,
    )

    private val _branch = MutableStateFlow(ListBranch.ALL)
    val branch: StateFlow<ListBranch> = _branch.asStateFlow()

    private val _sort = MutableStateFlow(ListSort.DATE)
    val sort: StateFlow<ListSort> = _sort.asStateFlow()

    private val _filter = MutableStateFlow(ListFilter.ALL)
    val filter: StateFlow<ListFilter> = _filter.asStateFlow()

    /**
     * Phase 3.3.3 (T032, FR-3.3-07): whether the in-context
     * `POST_NOTIFICATIONS` request has been answered. The list
     * screen asks once at the first download, never again after a
     * decision — this flag is the record of that decision.
     */
    private val _notificationPermissionAsked = MutableStateFlow(false)
    val notificationPermissionAsked: StateFlow<Boolean> =
        _notificationPermissionAsked.asStateFlow()

    /** queueId → name; a null key is Main (rows without a queue). */
    val queueNames: StateFlow<Map<Long?, String>> = queues.observeAll()
        .map { list ->
            val names = mutableMapOf<Long?, String>()
            list.forEach { names[it.id] = it.name }
            names[null] = list.find { it.isBuiltIn && it.name == "Main" }?.name ?: "Main"
            names.toMap()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), mapOf(null to "Main"))

    /** Aggregate live rate across RUNNING rows — the hero panel. */
    val aggregateBytesPerSecond: StateFlow<Long> = commands.list()
        .map { summaries ->
            summaries.filter { it.status == DownloadStatus.RUNNING }
                .sumOf { it.bytesPerSecond }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val runningCount: StateFlow<Int> = commands.list()
        .map { summaries -> summaries.count { it.status == DownloadStatus.RUNNING } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val branchRows: Flow<List<DownloadEntity>> =
        combine(_branch, _sort, _filter) { b, s, f -> Triple(b, s, f) }
            .flatMapLatest { (b, s, f) ->
                commands.observeBranch(
                    statuses = branchStatuses(b, f),
                    sort = mapSort(s),
                    groupByQueue = b == ListBranch.QUEUES,
                )
            }

    val rows: StateFlow<List<RowUi>> = combine(branchRows, commands.list(), linkHealthStore.observeAll()) { entities, summaries, healthById ->
        val byId = summaries.associateBy { it.id }
        entities.map { entity ->
            val summary = byId[entity.id]
            RowUi(
                id = entity.id,
                fileName = entity.fileName,
                extension = CategoryResolver.extensionOf(entity.fileName) ?: "",
                downloadedBytes = summary?.downloadedBytes ?: entity.downloadedBytes,
                totalBytes = summary?.totalBytes ?: entity.totalBytes,
                status = summary?.status ?: entity.status,
                bytesPerSecond = summary?.bytesPerSecond ?: 0L,
                categoryId = entity.categoryId,
                queueId = entity.queueId,
                health = healthById[entity.id],
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            _branch.flatMapLatest { listPreferences.sort(it) }.collect { _sort.value = it }
        }
        viewModelScope.launch {
            _branch.flatMapLatest { listPreferences.filter(it) }.collect { _filter.value = it }
        }
        viewModelScope.launch {
            listPreferences.notificationPermissionAsked().collect {
                _notificationPermissionAsked.value = it
            }
        }
    }

    fun setBranch(branch: ListBranch) {
        _branch.value = branch
    }

    fun setSort(sort: ListSort) {
        viewModelScope.launch { listPreferences.setSort(_branch.value, sort) }
    }

    fun setFilter(filter: ListFilter) {
        viewModelScope.launch { listPreferences.setFilter(_branch.value, filter) }
    }

    /** Phase 3.3.3 (T032): record the notification decision — the list screen never asks again. */
    fun markNotificationPermissionAsked() {
        viewModelScope.launch { listPreferences.setNotificationPermissionAsked(true) }
    }

    /**
     * Bulk actions (Phase 3.8, T061): act on the currently listed
     * branch. Start resumes only paused rows, pause only running
     * rows; remove takes every listed row (finished rows included —
     * the confirmation already names the count).
     */
    fun startAll() {
        viewModelScope.launch {
            rows.value.filter { it.status == DownloadStatus.PAUSED }
                .forEach { commands.resume(it.id) }
        }
    }

    fun pauseAll() {
        viewModelScope.launch {
            rows.value.filter { it.status == DownloadStatus.RUNNING }
                .forEach { commands.pause(it.id) }
        }
    }

    fun removeAll(deleteFiles: Boolean) {
        viewModelScope.launch {
            rows.value.forEach { commands.remove(it.id, deleteFiles) }
        }
    }

    /**
     * Phase 6.4 (T044, FR-645/FR-647): refresh a DEAD link — resumes
     * the download, and the engine's 2.4 refresh-await (LinkRefresher,
     * 4.4) refreshes the link before the transfer restarts. Offered,
     * never automatic: only the user taps it, from the list's health
     * warning.
     */
    fun refresh(id: Long) {
        viewModelScope.launch { commands.resume(id) }
    }

    companion object {
        /** Terminal outcomes — the Finished branch, never Active. */
        val TERMINAL: Set<DownloadStatus> = setOf(
            DownloadStatus.COMPLETED,
            DownloadStatus.FAILED,
            DownloadStatus.CANCELLED,
            DownloadStatus.ERROR,
        )

        /** Everything that can still move — the Unfinished branch. */
        val NON_TERMINAL: Set<DownloadStatus> =
            DownloadStatus.entries.toSet() - TERMINAL

        /**
         * The branch + filter as one status set (null = all rows).
         * Active is every non-terminal status including PAUSED; Done
         * is COMPLETED only; FAILED / CANCELLED / ERROR appear in All
         * only — never under Active or Done.
         */
        fun branchStatuses(branch: ListBranch, filter: ListFilter): Set<DownloadStatus>? {
            val branchSet: Set<DownloadStatus>? = when (branch) {
                ListBranch.ALL -> null
                ListBranch.UNFINISHED -> NON_TERMINAL
                ListBranch.FINISHED -> TERMINAL
                ListBranch.QUEUES -> null
            }
            val filterSet: Set<DownloadStatus>? = when (filter) {
                ListFilter.ALL -> null
                ListFilter.ACTIVE -> NON_TERMINAL
                ListFilter.DONE -> setOf(DownloadStatus.COMPLETED)
            }
            return when {
                branchSet == null -> filterSet
                filterSet == null -> branchSet
                else -> branchSet.intersect(filterSet)
            }
        }

        fun mapSort(sort: ListSort): DownloadSort = when (sort) {
            ListSort.NAME -> DownloadSort.NAME
            ListSort.SIZE -> DownloadSort.SIZE
            ListSort.DATE -> DownloadSort.DATE
            ListSort.STATUS -> DownloadSort.STATUS
        }
    }
}

/** MainActivity builds the list's ViewModel through this factory. */
class DownloadsListViewModelFactory(
    private val commands: DownloadCommands,
    private val listPreferences: ListPreferences,
    private val queues: QueueRepository,
    private val linkHealthStore: LinkHealthStore,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == DownloadsListViewModel::class.java) {
            "DownloadsListViewModelFactory only creates DownloadsListViewModel"
        }
        return DownloadsListViewModel(commands, listPreferences, queues, linkHealthStore) as T
    }
}
