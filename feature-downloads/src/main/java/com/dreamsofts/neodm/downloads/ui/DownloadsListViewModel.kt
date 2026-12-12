package com.dreamsofts.neodm.downloads.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.data.TransferKind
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
    /**
     * Spec 025 UX-15 (residual, 2026-12-03): the schedule re-arm
     * seam — saving or removing a schedule re-arms the exact alarm
     * (or the WorkManager fallback tick) for the next window WITHOUT
     * evaluating, so a schedule saved while the service is dead and
     * the exact-alarm grant is missing is picked up immediately
     * instead of waiting for the next service start or boot re-arm.
     * The factory's construction site wires this to
     * `scheduleDriver.rearmAlarms()`; null keeps the old behaviour.
     * Same shape as `BootHandler.rearmSchedules` — the ViewModel
     * lives in `:feature-downloads` and cannot hold the `:app`
     * `ScheduleDriver` directly, so the lambda is the bridge.
     */
    private val rearmSchedules: (suspend () -> Unit)? = null,
) : ViewModel() {

    data class RowUi(
        val id: Long,
        val fileName: String,
        val extension: String,
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val status: DownloadStatus,
        val bytesPerSecond: Long,
        /**
         * Build 14 phone verdict, Bug 1 (2026-12-11): resume-by-skip
         * progress — how much of the durable prefix the current
         * attempt has re-read (`skippedBytes`, of `skipTotalBytes`
         * total). 0 / 0 when not skipping. The row shows "Resuming…"
         * with these numbers while a skip runs, instead of a frozen
         * row at 0.0 MB/s.
         */
        val skippedBytes: Long = 0,
        val skipTotalBytes: Long = 0,
        /**
         * Build 14 phone verdict, improvement 1 (2026-12-11):
         * whether the host supports resume (Range) — the row's
         * probe-time `acceptRanges` (1DM's `DownloadInfo.resume`).
         * False shows "Resume: No" on the row.
         */
        val resumeSupported: Boolean = true,
        /**
         * Build 14 phone verdict, improvement 2 (2026-12-11):
         * whether this download is genuinely multithreaded
         * (`transferKind == RANGE`, >= 2 segments). False shows one
         * straight progress bar; true keeps the 8-segment bar.
         */
        val isParallel: Boolean = false,
        val categoryId: Long?,
        val queueId: Long?,
        /** The download's URL (the row menu's copy / redownload actions). */
        val url: String = "",
        /** The last health-check verdict for this link (null = never checked). */
        val health: LinkHealth? = null,
        /** Spec 025 UX-15: true when this download has a scheduler row (enabled or not). */
        val scheduled: Boolean = false,
        /**
         * Spec 025 Batch G1 (Batch E partial #1): the engine's failure
         * / wait reason, verbatim (`LINK_EXPIRED`, `ROAMING`, …).
         * The list shows it instead of guessing a stage — a row with
         * `errorReason == "LINK_EXPIRED"` and status FAILED is the
         * "Link expired" state, with the Refresh action.
         */
        val errorReason: String? = null,
        /**
         * Spec 025 §26 (`hidden`): the editor's hidden toggle — a
         * hidden row is excluded from the list unless "Show hidden"
         * is on (the screen shows a "Hidden" marker then, so the
         * row can be found and un-hidden from the editor).
         */
        val hidden: Boolean = false,
        /**
         * Spec 025 §26 (`fileMissing`): the published file was
         * deleted outside the app — the row shows "file missing"
         * with a re-download action, not a generic error. The
         * entity flag is the source of truth; the engine summary
         * carries the same flag, so either one showing it counts.
         */
        val fileMissing: Boolean = false,
        /**
         * B23 (2026-12-12): the published file still needs
         * conversion (the HLS remux kept the original container) —
         * the row says "Conversion pending" next to its size, so a
         * kept-original is visible instead of silent.
         */
        val conversionNeeded: Boolean = false,
        /**
         * B24: the stored transfer kind — the card chooses parts
         * (RANGE), segment ticks (PLAYLIST) or one bar (STREAM)
         * from this, never from a boolean guess.
         */
        val transferKind: TransferKind = TransferKind.STREAM,
        /**
         * B24: durable per-part fractions (segment-index order)
         * from the summary's grouped segment flow — a paused or
         * failed multithreaded row keeps each part where it
         * stopped. Live [perPartPercents] win while running.
         */
        val partProgress: List<Float> = emptyList(),
        /** B24: live per-part percents from the worker handle. */
        val perPartPercents: Map<Int, Float> = emptyMap(),
        /** B24: playlist segment tally for the tick strip + exact count. */
        val playlistSegmentsDone: Int = 0,
        val playlistSegmentsTotal: Int = 0,
        /** B24: display host for the card sub-line; empty when unknown. */
        val host: String = "",
        /** B24: 1-based queue position while QUEUED; null otherwise. */
        val queuePosition: Int? = null,
        /** B24: last update (epoch ms) — a done card dates itself from it. */
        val updatedAt: Long = 0L,
    ) {
        /** True when this row is the "Link expired" state (§10). */
        val linkExpired: Boolean get() = errorReason == "LINK_EXPIRED" && status == DownloadStatus.FAILED
    }

    private val _branch = MutableStateFlow(ListBranch.ALL)
    val branch: StateFlow<ListBranch> = _branch.asStateFlow()

    private val _sort = MutableStateFlow(ListSort.DATE)
    val sort: StateFlow<ListSort> = _sort.asStateFlow()

    /** Spec 025 UX-13: whether the branch's sort runs reversed. */
    private val _sortReversed = MutableStateFlow(false)
    val sortReversed: StateFlow<Boolean> = _sortReversed.asStateFlow()

    private val _filter = MutableStateFlow(ListFilter.ALL)
    val filter: StateFlow<ListFilter> = _filter.asStateFlow()

    /**
     * Spec 025 §26 (`hidden`): whether hidden downloads are shown
     * in the list (persisted in [ListPreferences], global across
     * branches). Default false — a hidden row is excluded from
     * [rows] unless this is on.
     */
    private val _showHidden = MutableStateFlow(false)
    val showHidden: StateFlow<Boolean> = _showHidden.asStateFlow()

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
        combine(_branch, _sort, _filter, _sortReversed) { b, s, f, r -> BranchSort(b, s, f, r) }
            .flatMapLatest { (b, s, f, r) ->
                commands.observeBranch(
                    statuses = branchStatuses(b, f),
                    sort = mapSort(s),
                    groupByQueue = b == ListBranch.QUEUES,
                    reversed = r,
                )
            }

    /** The branch + sort + filter + direction, as one combine key. */
    private data class BranchSort(
        val branch: ListBranch,
        val sort: ListSort,
        val filter: ListFilter,
        val reversed: Boolean,
    )

    /**
     * Spec 025 UX-15: the ids that have a scheduler row (the row
     * menu's "Schedule…" dialog writes them). A row exists whether
     * the schedule is enabled or not — the indicator shows the user
     * a schedule is set; the runner only acts on enabled rows.
     * Declared before [rows]: the rows flow combines it, and
     * property initializers run in declaration order.
     */
    private val scheduledIds: StateFlow<Set<Long>> = commands.observeSchedules()
        .map { list -> list.map { it.downloadId }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val rows: StateFlow<List<RowUi>> = combine(branchRows, commands.list(), linkHealthStore.observeAll(), scheduledIds, _showHidden) { entities, summaries, healthById, scheduled, showHidden ->
        val byId = summaries.associateBy { it.id }
        // Spec 025 §26 (`hidden`): hidden rows are excluded from
        // the list unless "Show hidden" is on. The filter runs here,
        // where the rows are built from entities + live summaries —
        // the branch query itself is untouched (its status set is
        // the branch, and hidden is a display preference, not a
        // branch). Bulk actions read `rows`, so they never act on a
        // hidden row while it is hidden.
        entities.filter { showHidden || !it.hidden }.map { entity ->
            val summary = byId[entity.id]
            RowUi(
                id = entity.id,
                fileName = entity.fileName,
                extension = CategoryResolver.extensionOf(entity.fileName) ?: "",
                downloadedBytes = summary?.downloadedBytes ?: entity.downloadedBytes,
                totalBytes = summary?.totalBytes ?: entity.totalBytes,
                status = summary?.status ?: entity.status,
                bytesPerSecond = summary?.bytesPerSecond ?: 0L,
                skippedBytes = summary?.skippedBytes ?: 0L,
                skipTotalBytes = summary?.skipTotalBytes ?: 0L,
                // Build 14 phone verdict, improvements 1+2
                // (2026-12-11): resume support + parallelism are
                // durable probe-time facts, so they read from the
                // entity (the summary carries the same values — it
                // copies these columns in `observeAll`).
                resumeSupported = entity.acceptRanges,
                isParallel = entity.transferKind == TransferKind.RANGE,
                categoryId = entity.categoryId,
                queueId = entity.queueId,
                url = entity.url,
                health = healthById[entity.id],
                scheduled = entity.id in scheduled,
                errorReason = summary?.errorReason,
                hidden = entity.hidden,
                fileMissing = entity.fileMissing || summary?.fileMissing == true,
                conversionNeeded = entity.conversionNeeded,
                // B24 card data. Kind/host/date are durable row
                // facts (entity); parts/tallies/queue position ride
                // the summary, whose observeAll groups the segment
                // + playlist-count flows once for every row — the
                // list opens no per-row query.
                transferKind = entity.transferKind,
                partProgress = summary?.partProgress ?: emptyList(),
                perPartPercents = summary?.perPartPercents ?: emptyMap(),
                playlistSegmentsDone = summary?.playlistSegmentsDone ?: 0,
                playlistSegmentsTotal = summary?.playlistSegmentsTotal ?: 0,
                host = summary?.host?.takeIf { it.isNotBlank() }
                    ?: com.dreamsofts.neodm.downloads.downloadCardHost(entity.finalUrl ?: entity.url),
                queuePosition = summary?.queuePosition,
                updatedAt = entity.updatedAt,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Spec 025 UX-15: the schedule dialog's target + its current row (null = no row yet). */
    data class ScheduleDialogState(
        val downloadId: Long,
        val fileName: String,
        val schedule: DownloadScheduleEntity?,
    )

    private val _scheduleDialog = MutableStateFlow<ScheduleDialogState?>(null)
    val scheduleDialog: StateFlow<ScheduleDialogState?> = _scheduleDialog.asStateFlow()

    /** Opens the schedule dialog for a row, loading its current row first. */
    fun openScheduleDialog(row: RowUi) {
        viewModelScope.launch {
            _scheduleDialog.value = ScheduleDialogState(
                downloadId = row.id,
                fileName = row.fileName,
                schedule = commands.getSchedule(row.id),
            )
        }
    }

    fun closeScheduleDialog() {
        _scheduleDialog.value = null
    }

    /** Saves the dialog's schedule (enabled or not) and closes the dialog. */
    fun saveSchedule(schedule: DownloadScheduleEntity) {
        viewModelScope.launch {
            commands.setSchedule(schedule)
            rearmSchedulesBestEffort()
            _scheduleDialog.value = null
        }
    }

    /** Removes the download's schedule entirely and closes the dialog. */
    fun removeSchedule(downloadId: Long) {
        viewModelScope.launch {
            commands.clearSchedule(downloadId)
            rearmSchedulesBestEffort()
            _scheduleDialog.value = null
        }
    }

    /**
     * Spec 025 UX-15 (residual, 2026-12-03): re-arms the schedule
     * alarm / fallback tick after a save or a removal — best-effort,
     * so a failed re-arm never breaks the save or leaves the dialog
     * open. Runs AFTER the persist: the re-arm reads the stored rows
     * for the next window start, so it must see the change. Removing
     * the last schedule re-arms to nothing, which cancels the
     * fallback tick.
     */
    private suspend fun rearmSchedulesBestEffort() {
        if (rearmSchedules == null) return
        try {
            rearmSchedules()
        } catch (_: Exception) {
            // The schedule change is saved; the next service start
            // or boot re-arms.
        }
    }

    /**
     * Spec 025 UX-16: the last file-op outcome, shown by the list
     * screen (a snackbar/toast); null = none. The message is the
     * user-facing text from [fileOpMessageFor].
     */
    private val _fileOpMessage = MutableStateFlow<String?>(null)
    val fileOpMessage: StateFlow<String?> = _fileOpMessage.asStateFlow()

    fun clearFileOpMessage() {
        _fileOpMessage.value = null
    }

    /** Spec 025 UX-16: decrypts a finished row's file (key/IV from the dialog). */
    fun decryptFile(id: Long, keyB64: String, ivB64: String) {
        viewModelScope.launch {
            _fileOpMessage.value = fileOpMessageFor(commands.decryptFile(id, keyB64, ivB64))
        }
    }

    /** Spec 025 UX-16: merges a finished row's split files (force = merge with gaps). */
    fun mergeSplitFiles(id: Long, force: Boolean = false) {
        viewModelScope.launch {
            _fileOpMessage.value = fileOpMessageFor(commands.mergeSplitFiles(id, force))
        }
    }

    init {
        viewModelScope.launch {
            _branch.flatMapLatest { listPreferences.sort(it) }.collect { _sort.value = it }
        }
        viewModelScope.launch {
            _branch.flatMapLatest { listPreferences.sortReversed(it) }.collect { _sortReversed.value = it }
        }
        viewModelScope.launch {
            _branch.flatMapLatest { listPreferences.filter(it) }.collect { _filter.value = it }
        }
        viewModelScope.launch {
            listPreferences.showHidden().collect { _showHidden.value = it }
        }
        viewModelScope.launch {
            listPreferences.notificationPermissionAsked().collect {
                _notificationPermissionAsked.value = it
            }
        }
        // Spec 025 §26 (`fileMissing`): scan the finished rows'
        // published files when the list starts — a file deleted
        // outside the app is flagged before the first rows render,
        // and the flag flows back through the branch query.
        viewModelScope.launch {
            runCatching { commands.scanMissingFiles() }
        }
    }

    /** Spec 025 §26 (`fileMissing`): re-runs the published-file scan on demand. */
    fun rescanMissingFiles() {
        viewModelScope.launch {
            runCatching { commands.scanMissingFiles() }
        }
    }

    fun setBranch(branch: ListBranch) {
        _branch.value = branch
    }

    fun setSort(sort: ListSort) {
        viewModelScope.launch { listPreferences.setSort(_branch.value, sort) }
    }

    /** Spec 025 UX-13: flips the branch's sort direction (persisted per branch). */
    fun setSortReversed(reversed: Boolean) {
        viewModelScope.launch { listPreferences.setSortReversed(_branch.value, reversed) }
    }

    fun setFilter(filter: ListFilter) {
        viewModelScope.launch { listPreferences.setFilter(_branch.value, filter) }
    }

    /** Spec 025 §26 (`hidden`): shows / hides hidden downloads in the list (persisted). */
    fun setShowHidden(show: Boolean) {
        viewModelScope.launch { listPreferences.setShowHidden(show) }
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
     * Spec 025 UX-13: removes every terminal row (COMPLETED /
     * FAILED / CANCELLED / ERROR) from the list. Files are kept.
     */
    fun removeFinished() {
        viewModelScope.launch {
            commands.removeFinished()
        }
    }

    /**
     * Spec 025 UX-13: deletes orphaned `.part` files (no row
     * references them) and reports how many were removed.
     */
    fun removeLeftoverParts() {
        viewModelScope.launch {
            val removed = commands.removeLeftoverParts()
            _fileOpMessage.value = if (removed == 0) {
                "No leftover files found"
            } else {
                "Removed $removed leftover file${if (removed == 1) "" else "s"}"
            }
        }
    }

    /**
     * Spec 025 UX-13: moves a row one step up in the MANUAL order
     * (swaps its priority with the row above it). A no-op at the
     * top of the list. Visible only under the MANUAL sort — the
     * other sorts re-order the list by their own key.
     */
    fun moveUp(id: Long) {
        viewModelScope.launch {
            val current = rows.value
            val index = current.indexOfFirst { it.id == id }
            if (index <= 0) return@launch
            commands.swapPriority(id, current[index - 1].id)
        }
    }

    /** Spec 025 UX-13: moves a row one step down in the MANUAL order. A no-op at the bottom. */
    fun moveDown(id: Long) {
        viewModelScope.launch {
            val current = rows.value
            val index = current.indexOfFirst { it.id == id }
            if (index < 0 || index >= current.lastIndex) return@launch
            commands.swapPriority(id, current[index + 1].id)
        }
    }

    /** B24 fixed rail: pauses one row (running / waiting states). */
    fun pause(id: Long) {
        viewModelScope.launch { commands.pause(id) }
    }

    /**
     * B24 fixed rail: resumes one row. A FAILED row resumes the
     * SAME row through the engine (B21) — never a fresh enqueue.
     */
    fun resume(id: Long) {
        viewModelScope.launch { commands.resume(id) }
    }

    /** Spec 025 UX-14: starts a download now, bypassing the queue cap. */
    fun forceStart(id: Long) {
        viewModelScope.launch { commands.forceStart(id) }
    }

    /** Spec 025 UX-14: re-verifies a finished row's file (size + hash). */
    fun recheck(id: Long) {
        viewModelScope.launch {
            _fileOpMessage.value = fileOpMessageFor(commands.recheck(id))
        }
    }

    /** Spec 025 UX-14: renames a finished row's file. */
    fun renameFile(id: Long, newName: String) {
        viewModelScope.launch {
            _fileOpMessage.value = fileOpMessageFor(commands.renameFile(id, newName))
        }
    }

    /** Spec 025 UX-14: copies a finished row's file into the same folder. */
    fun copyFile(id: Long) {
        viewModelScope.launch {
            _fileOpMessage.value = fileOpMessageFor(commands.copyFile(id))
        }
    }

    /** Spec 025 UX-14: moves a finished row's file into [destinationFolder]. */
    fun moveFile(id: Long, destinationFolder: String) {
        viewModelScope.launch {
            _fileOpMessage.value = fileOpMessageFor(commands.moveFile(id, destinationFolder))
        }
    }

    /**
     * Spec 025 UX-18: the export text for the currently listed rows
     * (one `name|url` line per download). The screen shares / saves
     * it; [_exportText] is cleared after the screen consumes it.
     */
    private val _exportText = MutableStateFlow<String?>(null)
    val exportText: StateFlow<String?> = _exportText.asStateFlow()

    fun exportLinks() {
        viewModelScope.launch {
            val pairs = commands.exportLinks(rows.value.map { it.id })
            _exportText.value = com.dreamsofts.neodm.downloads.DownloadLinkExporter.build(
                pairs.map { (name, url) ->
                    com.dreamsofts.neodm.downloads.DownloadLinkExporter.ExportedLink(name, url)
                },
            )
        }
    }

    fun clearExportText() {
        _exportText.value = null
    }

    /**
     * Spec 025 UX-14: downloads the same URL again as a fresh row
     * (a plain redownload — same URL, same name, defaults). The
     * "with options" variant opens the add sheet pre-filled instead
     * (the screen navigates there).
     *
     * B21 (build-16 phone verdict): a playlist row is the exception
     * — its URL is the manifest, so a fresh enqueue would download
     * the `.m3u8` text as a plain file. Redownload resumes the same
     * playlist row instead, reusing its DONE segments.
     */
    fun redownload(id: Long) {
        viewModelScope.launch {
            val row = rows.value.firstOrNull { it.id == id } ?: return@launch
            if (row.url.isBlank()) return@launch
            val entity = runCatching { commands.get(id) }.getOrNull()
            if (entity?.transferKind == TransferKind.PLAYLIST) {
                commands.resume(id)
                return@launch
            }
            commands.add(
                com.dreamsofts.neodm.engine.EnqueueRequest(
                    url = row.url,
                    fileNameOverride = row.fileName,
                ),
            )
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
            ListSort.MANUAL -> DownloadSort.MANUAL
        }
    }
}

/**
 * Spec 025 UX-16: the user-facing message for a file-op outcome —
 * the result's reason, never a stack trace. Pure, unit-tested.
 */
fun fileOpMessageFor(result: FileOpResult): String = when (result) {
    is FileOpResult.Done -> if (result.warning != null) {
        "Saved ${result.fileName} — ${result.warning}"
    } else {
        "Saved ${result.fileName}"
    }
    FileOpResult.NotFound -> "No file to operate on"
    FileOpResult.Unavailable -> "File operations are unavailable"
    FileOpResult.NoSplitParts -> "No split parts found for this file"
    is FileOpResult.IncompleteParts ->
        "Parts incomplete — missing part ${result.missing.joinToString(", ")}"
    is FileOpResult.Failed -> result.reason
}

/** MainActivity builds the list's ViewModel through this factory. */
class DownloadsListViewModelFactory(
    private val commands: DownloadCommands,
    private val listPreferences: ListPreferences,
    private val queues: QueueRepository,
    private val linkHealthStore: LinkHealthStore,
    /** Spec 025 UX-15: passed through to the ViewModel — see its KDoc. */
    private val rearmSchedules: (suspend () -> Unit)? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == DownloadsListViewModel::class.java) {
            "DownloadsListViewModelFactory only creates DownloadsListViewModel"
        }
        return DownloadsListViewModel(commands, listPreferences, queues, linkHealthStore, rearmSchedules) as T
    }
}
