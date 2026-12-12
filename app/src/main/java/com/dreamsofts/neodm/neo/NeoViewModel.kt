package com.dreamsofts.neodm.neo

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.FileOpResult
import com.dreamsofts.neodm.downloads.DownloadLinkExporter
import com.dreamsofts.neodm.browser.DownloadRefresh
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.downloads.ui.fileOpMessageFor
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.quickaccess.QuickAccessActions
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.extensionOf
import com.neodm.ui.model.waitReasonText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Decimal megabytes, matching the UI's `formatSize`
 * (1000 MB = 1 GB) and the speed formula in the mapping below.
 */
private const val BYTES_PER_MB = 1_000_000f

/**
 * Wires the Compose UI v2 ([NeoState]) to the real download engine.
 *
 * The ViewModel IS the [NeoEngine] the UI talks to, and it owns the
 * [NeoState] — [ui] is constructed with this ViewModel as its engine,
 * so the UI never runs in demo mode (no sample downloads, no fake
 * progress). All writes go through [DownloadCommands], the single
 * write path (no UI file imports the engine or Room write paths
 * directly); all reads come from [DownloadCommands.list] (the
 * engine's live summaries) plus [DownloadCommands.observeBranch]
 * (stored rows, read here only for the per-row AI-origin flag —
 * see [DownloadSummary.toUiDownload]).
 *
 * The list subscription runs in [viewModelScope], which is
 * [kotlinx.coroutines.Dispatchers.Main], so [NeoState.updateDownloads]
 * is always called on the main thread, as it requires.
 */
class NeoViewModel(
    private val downloadCommands: DownloadCommands,
    /**
     * Spec 025 Batch G1 (§10): the browser refresh coordinator
     * (MainActivity passes it; null in tests — the manual refresh
     * then toasts that it is unavailable instead of crashing).
     */
    private val refreshCoordinator: BrowserRefreshCoordinator? = null,
    /**
     * Spec 025 UX-15 (R-4, 2026-12-03): the schedule re-arm seam —
     * same shape as `DownloadsListViewModel.rearmSchedules` (and
     * `BootHandler.rearmSchedules`): saving or removing a schedule
     * re-arms the exact alarm (or the WorkManager fallback tick)
     * for the next window WITHOUT evaluating, so a schedule saved
     * while the service is dead and the exact-alarm grant is missing
     * is picked up immediately. MainActivity wires this to
     * `scheduleDriver.rearmAlarms()`; null keeps the old behaviour.
     */
    private val rearmSchedules: (suspend () -> Unit)? = null,
) : ViewModel(), NeoEngine {

    /** The UI state, built on this real engine — never demo mode. */
    val ui: NeoState = NeoState(engine = this)

    /**
     * Phone-verdict-3 fix (B-2): pressure-deferred rows already
     * toasted, keyed by (row, status, reason) — a row re-emitted with
     * the same key (progress ticks, list refreshes) must not toast
     * again; a row that leaves the key and comes back with it (a fresh
     * refusal after a successful run) toasts again. Keys for rows no
     * longer listed are pruned on every emission.
     */
    private val toastedPressureKeys = mutableSetOf<Triple<Long, DownloadStatus, String>>()

    init {
        // Spec 017 (§2): the session marker in the debug log — the
        // buffer's first line after a cold start.
        NeoLog.i(LogTags.UI, "NeoDM session started")
        viewModelScope.launch {
            downloadCommands.list().collect { summaries ->
                // Phone-verdict-3 fix (B-2): the engine names a
                // pressure refusal on the row's errorReason (the list
                // shows it, Beta Bug 3 pattern) — toast it once, so a
                // hot-phone resume that waits is explained instead of
                // looking stuck. The same reason also arrives from a
                // network-policy thermal/charging park; the toast fits
                // both (the row resumes when the phone cools / is
                // plugged in).
                val pressureKeys = summaries.mapNotNull { summary ->
                    val reason = summary.errorReason
                    if (reason == "THERMAL_LIMIT" || reason == "CHARGING_REQUIRED") {
                        Triple(summary.id, summary.status, reason)
                    } else {
                        null
                    }
                }.toSet()
                for (key in pressureKeys - toastedPressureKeys) {
                    ui.toast(
                        if (key.third == "THERMAL_LIMIT") {
                            "The phone is hot — this download will resume when it cools down"
                        } else {
                            "Charging required — this download will resume when it is plugged in"
                        },
                    )
                }
                toastedPressureKeys.retainAll(pressureKeys)
                toastedPressureKeys.addAll(pressureKeys)
                ui.updateDownloads(summaries.map { it.toUiDownload() })
            }
        }

        // Beta: the roaming / daily-cap watchers — pause every running
        // download when roaming starts (stop-on-roaming ON) or when
        // today's mobile usage reaches the cap. Both flags live in
        // NeoState (set by the network source and the cap tracker);
        // the pause goes through the real DownloadCommands. Each
        // watcher only fires while the active transport is cellular
        // (a mobile-data cap must never pause a Wi-Fi download).
        viewModelScope.launch {
            snapshotFlow { ui.isRoaming && ui.stopOnRoaming && !ui.activeIsWifi }
                .collect { shouldPause -> if (shouldPause) pauseAllRunning("roaming") }
        }
        viewModelScope.launch {
            snapshotFlow { ui.dailyCapReached && !ui.activeIsWifi }
                .collect { shouldPause -> if (shouldPause) pauseAllRunning("daily mobile-data cap reached") }
        }
    }

    /** Pause every RUNNING row (best effort; a stale id is a no-op). */
    private fun pauseAllRunning(reason: String) {
        val running = ui.downloads.filter { it.status == DlStatus.Running }.map { it.id }
        if (running.isNotEmpty()) {
            // Spec 017 (§2): the pause reason belongs in the debug log.
            NeoLog.i(LogTags.DOWNLOAD, "Paused ${running.size} download(s) — $reason")
        }
        for (id in running) {
            viewModelScope.launch { runCatching { downloadCommands.pause(id) } }
        }
    }

    /**
     * Enqueues a URL from the Add sheet.
     *
     * No separate probe first: the v2 sheet has no probe card and no
     * commit step — Start IS the commit — and [DownloadCommands.add]
     * (engine `enqueue`) probes internally (QUEUED → PROBING →
     * QUEUED-with-probe, or FAILED). The old Add sheet's probe-then-add
     * exists to show name/size/resumable before the user commits;
     * probing here first would be a second network round-trip with
     * nowhere to show the result. The URL arrives already trimmed and
     * validated by [NeoState.startDownload] (`isWebLink`).
     * `fileNameOverride` stays null so the engine names the file from
     * the probe; `sourceType` stays DIRECT — a sheet add is a direct
     * user add, never an AI add.
     */
    override fun start(url: String) {
        viewModelScope.launch {
            runCatching {
                downloadCommands.add(EnqueueRequest(url = url))
            }.onFailure {
                // No row will appear, so the failure needs a message;
                // the list itself is the feedback for every other path.
                // Spec 017 (§2): the failure goes in the debug log too
                // (URL sanitized — query/fragment may carry tokens).
                NeoLog.e(LogTags.DOWNLOAD, "Could not start download: ${NeoLog.sanitizeUrl(url)} — ${it.message}")
                ui.toast("Could not start download")
            }
        }
    }

    /**
     * Starts a download with full session context (spec 016, §6 —
     * the download editor's Start): the request already carries the
     * name / folder / parts the user picked plus the browser session
     * (referrer, user-agent, source BROWSER). The gates ran in the
     * state before this call; the engine enqueue is the same one
     * [start] uses.
     */
    override fun startCapture(request: EnqueueRequest) {
        viewModelScope.launch {
            runCatching {
                downloadCommands.add(request)
            }.onFailure {
                // Spec 017 (§2): same as start() — no row appears, so
                // the failure is toasted and logged (URL sanitized).
                NeoLog.e(LogTags.DOWNLOAD, "Could not start download: ${NeoLog.sanitizeUrl(request.url)} — ${it.message}")
                ui.toast("Could not start download")
            }
        }
    }

    override fun pause(id: Long) {
        viewModelScope.launch {
            // Sim run 3 (S01/S03): the success-path twin of the
            // toggleDownload log — proves the ViewModel's pause ran
            // (the failure below only fires when it throws).
            NeoLog.i(LogTags.DOWNLOAD, "Pause requested id=$id")
            // A stale id is a no-op in the engine; the list re-emits
            // the real state either way, so no toast is needed.
            // Phone-verdict-3 fix (B-7): a real failure (e.g. an
            // unhealthy database) used to vanish silently — log it.
            runCatching { downloadCommands.pause(id) }.onFailure {
                NeoLog.e(LogTags.DOWNLOAD, "Could not pause download $id: ${it.message}")
            }
        }
    }

    override fun resume(id: Long) {
        viewModelScope.launch {
            // B-3 (2026-12-08): a tap on a network-waiting row names
            // the wait instead of silently re-driving a worker that
            // instantly re-parks — the toast reads the row the list
            // already shows (fresh read, same state the user tapped),
            // and the engine call below still runs: the engine's own
            // WAITING_NETWORK gate is authoritative, so a network
            // that recovered in the meantime still starts the worker.
            runCatching { downloadCommands.list().first().firstOrNull { it.id == id } }
                .getOrNull()?.let { summary ->
                    if (summary.status == DownloadStatus.WAITING_NETWORK) {
                        ui.toast(waitReasonText(summary.errorReason))
                    }
                    // Build-13 phone verdict (2026-12-11): a resume tap
                    // on a REFRESHING_LINK row used to do nothing the
                    // user could see — the engine re-drove the refresh
                    // (and opened another visible referer tab per tap).
                    // The engine no longer re-drives a running await, so
                    // the tap names what is happening instead: the link
                    // refresh is already in progress.
                    if (summary.status == DownloadStatus.REFRESHING_LINK) {
                        ui.toast("Refreshing link — please wait")
                    }
                }
            // Phone-verdict-3 fix (B-7): same swallow as pause() —
            // log the failure so a resume that dies inside the engine
            // is visible in the debug log instead of silent.
            runCatching { downloadCommands.resume(id) }.onFailure {
                NeoLog.e(LogTags.DOWNLOAD, "Could not resume download $id: ${it.message}")
            }
        }
    }

    override suspend fun replaceUrlAndResume(
        id: Long,
        newUrl: String,
        fileName: String,
        folder: String?,
        swPrepared: SwPreparedDrain?,
    ): Boolean {
        return runCatching {
            downloadCommands.replaceUrlAndResume(id, newUrl, fileName, folder, swPrepared)
        }.onFailure {
            NeoLog.e(LogTags.DOWNLOAD, "Could not refresh download $id: ${it.message}")
            ui.toast("Could not refresh the download")
        }.getOrDefault(false)
    }

    // ---- Spec 025 Batch G1 (UX-13/UX-14): the bulk + row actions ----
    // Each delegates to DownloadCommands (the single write path) and
    // toasts the outcome — a file-op result is shown, never a stack
    // trace. The list re-emits the real state either way.

    override fun removeFinished() {
        viewModelScope.launch {
            runCatching { downloadCommands.removeFinished() }
                .onFailure { ui.toast("Could not remove finished downloads") }
        }
    }

    /** Round 1 slim Downloads (row menu "Remove"): one row, files kept (FR-3.8-06). */
    override fun removeDownload(id: Long) {
        viewModelScope.launch {
            runCatching { downloadCommands.remove(id) }
                .onFailure { ui.toast("Could not remove download") }
        }
    }

    override fun removeLeftoverParts() {
        viewModelScope.launch {
            runCatching { downloadCommands.removeLeftoverParts() }
                .onSuccess { removed -> ui.toast("Removed $removed leftover part file${if (removed == 1) "" else "s"}") }
                .onFailure { ui.toast("Could not clean up part files") }
        }
    }

    override fun swapPriority(a: Long, b: Long) {
        viewModelScope.launch {
            runCatching { downloadCommands.swapPriority(a, b) }
        }
    }

    override fun forceStart(id: Long) {
        viewModelScope.launch {
            runCatching { downloadCommands.forceStart(id) }
                .onFailure { ui.toast("Could not force-start the download") }
        }
    }

    override fun recheck(id: Long) {
        viewModelScope.launch {
            runCatching { downloadCommands.recheck(id) }
                .onSuccess { result -> ui.toast(fileOpMessageFor(result)) }
                .onFailure { ui.toast("Could not re-check the file") }
        }
    }

    override fun renameFile(id: Long, newName: String) {
        viewModelScope.launch {
            runCatching { downloadCommands.renameFile(id, newName) }
                .onSuccess { result -> ui.toast(fileOpMessageFor(result)) }
                .onFailure { ui.toast("Could not rename the file") }
        }
    }

    override fun copyFile(id: Long) {
        viewModelScope.launch {
            runCatching { downloadCommands.copyFile(id) }
                .onSuccess { result -> ui.toast(fileOpMessageFor(result)) }
                .onFailure { ui.toast("Could not copy the file") }
        }
    }

    override fun moveFile(id: Long, destinationFolder: String) {
        viewModelScope.launch {
            runCatching { downloadCommands.moveFile(id, destinationFolder) }
                .onSuccess { result -> ui.toast(fileOpMessageFor(result)) }
                .onFailure { ui.toast("Could not move the file") }
        }
    }

    override fun exportLinks(ids: List<Long>) {
        viewModelScope.launch {
            runCatching { downloadCommands.exportLinks(ids) }
                .onSuccess { pairs ->
                    ui.exportText = DownloadLinkExporter.build(
                        pairs.map { (name, url) -> DownloadLinkExporter.ExportedLink(name, url) },
                    )
                    ui.toast("Exported ${pairs.size} link${if (pairs.size == 1) "" else "s"}")
                }
                .onFailure { ui.toast("Could not export the links") }
        }
    }

    override fun redownload(id: Long) {
        viewModelScope.launch {
            val row = runCatching { downloadCommands.get(id) }.getOrNull() ?: run {
                ui.toast("Download not found")
                return@launch
            }
            // B21 (build-16 phone verdict): a playlist row's URL is
            // its manifest — fresh-enqueueing it downloads the
            // `.m3u8` text as a plain file (the 0 MB "Done"
            // duplicates). Redownload on a playlist row resumes the
            // same row instead, reusing its DONE segments. A direct
            // file keeps the explicit-redownload meaning: a fresh
            // copy as a new row.
            if (row.transferKind == TransferKind.PLAYLIST) {
                runCatching { downloadCommands.resume(id) }.onFailure {
                    NeoLog.e(LogTags.DOWNLOAD, "Could not resume playlist $id: ${it.message}")
                    ui.toast("Could not redownload")
                }
                return@launch
            }
            runCatching {
                downloadCommands.add(
                    EnqueueRequest(url = row.url, fileNameOverride = row.fileName),
                )
            }.onFailure {
                NeoLog.e(LogTags.DOWNLOAD, "Could not redownload $id: ${it.message}")
                ui.toast("Could not redownload")
            }
        }
    }

    override fun refreshLinkManually(id: Long) {
        viewModelScope.launch {
            val row = runCatching { downloadCommands.get(id) }.getOrNull() ?: run {
                ui.toast("Download not found")
                return@launch
            }
            if (!DownloadRefresh.canRefresh(row)) {
                ui.toast("This download has no referrer page to refresh from")
                return@launch
            }
            val coordinator = refreshCoordinator ?: run {
                ui.toast("Link refresh is unavailable")
                return@launch
            }
            val tabId = coordinator.openRefreshTabManually(row)
            if (tabId == null) ui.toast("Could not open the referrer page")
        }
    }

    // ---- Spec 025 UX-15 (R-4, 2026-12-03): per-download scheduling ----
    // The v2 row menu's "Schedule" — the same persist + re-arm the
    // old DownloadsListViewModel.saveSchedule performs, through this
    // ViewModel instead of that unhosted one. A failed persist
    // toasts and leaves the dialog open (retryable); a failed
    // re-arm never breaks the save (the next service start or boot
    // re-arms instead).

    override fun openScheduleDialog(id: Long, fileName: String) {
        viewModelScope.launch {
            val schedule = runCatching { downloadCommands.getSchedule(id) }.getOrNull()
            ui.showScheduleDialog(
                DownloadsListViewModel.ScheduleDialogState(
                    downloadId = id,
                    fileName = fileName,
                    schedule = schedule,
                ),
            )
        }
    }

    override fun saveSchedule(schedule: DownloadScheduleEntity) {
        viewModelScope.launch {
            val saved = runCatching { downloadCommands.setSchedule(schedule) }
                .onFailure {
                    NeoLog.e(LogTags.DOWNLOAD, "Could not save schedule for ${schedule.downloadId}: ${it.message}")
                    ui.toast("Could not save the schedule")
                }.isSuccess
            if (saved) {
                rearmSchedulesBestEffort()
                ui.closeScheduleDialog()
            }
        }
    }

    override fun removeSchedule(downloadId: Long) {
        viewModelScope.launch {
            val removed = runCatching { downloadCommands.clearSchedule(downloadId) }
                .onFailure {
                    NeoLog.e(LogTags.DOWNLOAD, "Could not remove schedule for $downloadId: ${it.message}")
                    ui.toast("Could not remove the schedule")
                }.isSuccess
            if (removed) {
                rearmSchedulesBestEffort()
                ui.closeScheduleDialog()
            }
        }
    }

    private suspend fun rearmSchedulesBestEffort() {
        if (rearmSchedules == null) return
        try {
            rearmSchedules()
        } catch (_: Exception) {
            // The schedule change is saved; the next service start
            // or boot re-arms.
        }
    }

    override fun pauseAll() {
        viewModelScope.launch {
            runCatching {
                val summaries = downloadCommands.list().first()
                // Sim run 5 (S02): the bulk path was blind — log the
                // id set here (mirroring the single-pause probe at
                // pause(), "Pause requested id=…"); the per-id results
                // are logged by QuickAccessActions.pauseAll below.
                val runningIds = summaries.filter { it.status == DownloadStatus.RUNNING }.map { it.id }
                NeoLog.i(LogTags.DOWNLOAD, "Pause-all requested ids=$runningIds")
                QuickAccessActions.pauseAll(downloadCommands, summaries)
            }.onFailure { ui.toast("Could not pause all downloads") }
        }
    }

    override fun resumeAll() {
        viewModelScope.launch {
            runCatching {
                val summaries = downloadCommands.list().first()
                summaries.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.QUEUED }
                    .forEach { downloadCommands.resume(it.id) }
            }.onFailure { ui.toast("Could not resume all downloads") }
        }
    }

    override suspend fun probeUrl(url: String): Boolean {
        return runCatching { downloadCommands.probe(url).failureReason == null }
            .getOrDefault(false)
    }
}

/**
 * Maps one live engine summary to one UI row. Real data only:
 *
 * - `sizeMb`: the known total in MB. A null total is honest
 *   unknown-total handling (matching the old list screen): the size
 *   shown is the bytes downloaded so far and progress is 0, so the
 *   segments stay unfilled — never a fabricated percentage or total.
 * - `speed`: the engine's single live rate (`bytesPerSecond`, the
 *   last emitted progress rate for a RUNNING row, 0 otherwise) in
 *   MB/s. There is no per-transport split to report (see
 *   `mobileSpeed` below).
 * - There is no per-transport split to report: the engine reports
 *   exactly one live rate per row (the worker handle's
 *   `lastBytesPerSecond`, merged in `EngineImpl.observeAll`); it
 *   never splits Wi-Fi vs mobile bytes. The panel attributes the
 *   single live aggregate to the active transport instead (Bug 2
 *   Phase A, spec 016 §7: [NeoState.wifiSpeed] /
 *   [NeoState.mobileSpeed] read the real network state, never a
 *   guessed split).
 */
private fun DownloadSummary.toUiDownload(): Download {
    // Local copy: totalBytes is a public property from another module,
    // so it cannot be smart-cast — read it once into a local val.
    val total = totalBytes
    val totalMb = total?.let { it / BYTES_PER_MB }
    return Download(
        id = id,
        name = fileName,
        ext = extensionOf(fileName),
        sizeMb = totalMb ?: (downloadedBytes / BYTES_PER_MB),
        progress = if (total != null && total > 0) {
            (downloadedBytes.toFloat() / total.toFloat() * 100f).coerceIn(0f, 100f)
        } else {
            0f
        },
        status = status.toDlStatus(),
        speed = bytesPerSecond / BYTES_PER_MB,
        // Beta: the real bytes downloaded so far — the daily mobile-
        // data cap usage tracker samples this (see NeoSettingsSync).
        downloadedBytes = downloadedBytes,
        // B1 (P1-BRW-1): the governing total rides to the row so it
        // can tell "unknown" from "zero" (see downloadSizeText).
        totalBytes = total,
        // Beta Bug 3: the engine's failure / wait reason rides to the
        // row so a stuck download says why instead of guessing.
        errorReason = errorReason,
        isFailed = status == DownloadStatus.ERROR || status == DownloadStatus.FAILED,
        // Spec 022 (S-4 / A-02): the incognito bit rides to the row so
        // the list can hide it once no incognito tab is open.
        incognito = incognito,
        // Spec 025 G2 (§26, Lane G2): the live per-part percents ride
        // to the row so the segment bar shows the actual parts
        // filling in parallel instead of the aggregate look.
        perPartPercents = perPartPercents,
        // Build 14 phone verdict, Bug 1 (2026-12-11): the live
        // resume-by-skip position rides to the row with the rate.
        skippedBytes = skippedBytes,
        skipTotalBytes = skipTotalBytes,
        // Build 14 phone verdict, improvements 1+2 (2026-12-11):
        // resume support + parallelism ride to the row so it can
        // show "Resume: No" and the honest bar shape.
        resumeSupported = resumeSupported,
        isParallel = isParallel,
        // Spec 025 Batch G1 (UX-14): the row's URL (copy / redownload
        // / refresh actions).
        url = url,
        // B24: the card's exact state + progress shape + tallies.
        // Every value rides the summary (engine observeAll groups
        // the segment/playlist flows once) — no extra read path.
        engineStatus = status,
        transferKind = transferKind,
        partProgress = partProgress,
        playlistSegmentsDone = playlistSegmentsDone,
        playlistSegmentsTotal = playlistSegmentsTotal,
        conversionNeeded = conversionNeeded,
        host = host,
        queuePosition = queuePosition,
        updatedAt = updatedAt,
    )
}

/**
 * The UI has four statuses; the engine has fourteen. The mapping
 * never invents a stage:
 *
 * - RUNNING → Running, PAUSED → Paused, COMPLETED → Done.
 * - QUEUED / PROBING / WAITING_NETWORK / WAITING_LIMIT /
 *   REFRESHING_LINK / RETRY_WAIT / VERIFYING / PUBLISHING → Waiting:
 *   the download exists but is not transferring right now.
 * - ERROR / FAILED → Paused: the UI has no error status, so the row
 *   rests paused instead of disappearing or faking a state. The
 *   error itself is surfaced on the existing detail screen (the
 *   row's error reason rides on `engine.observe(id)`), never by an
 *   invented status.
 * - CANCELLED → Paused: cancelled rows DO appear in `list()` —
 *   `EngineImpl.observeAll` maps every stored row with no status
 *   filter, and `engine.cancel` sets status CANCELLED while the row
 *   stays until `remove` deletes it. A cancelled row is finished
 *   and not transferring, so it rests paused (and vanishes from the
 *   list once removed); it is never shown as running or done.
 */
private fun DownloadStatus.toDlStatus(): DlStatus = when (this) {
    DownloadStatus.RUNNING -> DlStatus.Running
    DownloadStatus.PAUSED -> DlStatus.Paused
    DownloadStatus.COMPLETED -> DlStatus.Done
    DownloadStatus.ERROR, DownloadStatus.FAILED, DownloadStatus.CANCELLED -> DlStatus.Paused
    DownloadStatus.QUEUED,
    DownloadStatus.PROBING,
    DownloadStatus.WAITING_NETWORK,
    DownloadStatus.WAITING_LIMIT,
    DownloadStatus.REFRESHING_LINK,
    DownloadStatus.RETRY_WAIT,
    DownloadStatus.VERIFYING,
    DownloadStatus.PUBLISHING -> DlStatus.Waiting
}

/**
 * MainActivity builds the ViewModel through this factory (the
 * [DownloadsListViewModelFactory] pattern — a manual factory, not
 * Hilt ViewModel injection). MainActivity already has the
 * [DownloadCommands] instance as an injected field.
 */
class NeoViewModelFactory(
    private val commands: DownloadCommands,
    /**
     * Spec 025 Batch G1 (§10): the browser refresh coordinator
     * (MainActivity passes it; null in tests).
     */
    private val refreshCoordinator: BrowserRefreshCoordinator? = null,
    /** Spec 025 UX-15 (R-4): passed through to the ViewModel — see its KDoc. */
    private val rearmSchedules: (suspend () -> Unit)? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == NeoViewModel::class.java) {
            "NeoViewModelFactory only creates NeoViewModel"
        }
        return NeoViewModel(commands, refreshCoordinator, rearmSchedules) as T
    }
}
