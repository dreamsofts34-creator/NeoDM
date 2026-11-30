package com.dreamsofts.neodm.downloads.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.data.CategoryRepository
import com.dreamsofts.neodm.data.DownloadValidation
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.downloads.CategoryResolver
import com.dreamsofts.neodm.downloads.UrlExtractor
import com.dreamsofts.neodm.engine.DuplicateCheck
import com.dreamsofts.neodm.engine.DuplicateVerdict
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.Suggestion
import com.dreamsofts.neodm.engine.SuggestionEngine
import com.dreamsofts.neodm.network.FileNameSanitizer
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Phase 3.1 (T013/T014/T016): the add-download sheet's state.
 * A plain [ViewModel] (the `QueueViewModel` precedent — no Hilt
 * annotation; MainActivity builds it through
 * [AddDownloadViewModelFactory], tests construct it directly with
 * fakes). The sheet never touches the engine or a repository
 * directly: probing and adding go through [DownloadCommands] only.
 *
 * Flow: the user types/pastes a link → the first URL is extracted
 * ([UrlExtractor]) and auto-probed after [probeDebounceMs] (400 ms
 * in production, so typing does not fire a probe per keystroke) →
 * the probe card shows the result → Start enqueues through
 * `DownloadCommands.add`. No row is created before Start, and a
 * failed or trapped probe creates none either (contracts §1.1).
 *
 * Phase 6.2 (T025/T026): when NIA is on, a successful probe also
 * computes a [Suggestion] (clean name + folder, one-line reason) —
 * it seeds the editable file-name draft and the category, the user's
 * edit always wins, and nothing is auto-applied. With NIA off there
 * is no suggestion and the probe's own name stands.
 *
 * Phase 6.3 (T032): Start runs the duplicate cheap check first
 * ([DuplicateCheck.checkCheap]) — a SAME_URL / SAME_NAME_SIZE
 * verdict shows [duplicateWarning] and enqueues nothing until the
 * user confirms (a warning never blocks) or dismisses. Confirming a
 * SAME_NAME_SIZE warning runs the partial-hash stage; a match
 * upgrades the warning, a mismatch (or no range support) proceeds.
 */
class AddDownloadViewModel(
    private val commands: DownloadCommands,
    private val categories: CategoryRepository,
    private val queues: QueueRepository,
    private val probeDebounceMs: Long = 400L,
    /** Phase 6.2 (FR-621): the suggestion engine lives behind the NIA toggle. */
    private val niaEnabled: Flow<Boolean> = flowOf(false),
    /** Phase 6.3 (T030): null = no duplicate check (tests that do not wire one). */
    private val duplicateCheck: DuplicateCheck? = null,
) : ViewModel() {

    sealed interface ProbeState {
        data object Idle : ProbeState
        data object Probing : ProbeState
        data class Ready(val probe: ProbeResult, val displaySize: String) : ProbeState
        data class Failed(val reason: String) : ProbeState
    }

    /**
     * Phase 6.3 (FR-637): a duplicate warning — the original file's
     * name and first-download date, and which stage produced it.
     * CHEAP = the same-URL / same-name+size check at Start; HASH =
     * the partial-hash match after the user confirmed once. The scope
     * line (the dialog) states the index covers only this app's
     * downloads (G-23).
     */
    data class DuplicateWarning(
        val verdict: DuplicateVerdict,
        val originalFileName: String,
        val originalDateMs: Long,
        val stage: Stage,
    ) {
        enum class Stage { CHEAP, HASH }
    }

    private val _urlText = MutableStateFlow("")
    val urlText: StateFlow<String> = _urlText.asStateFlow()

    /** Non-null when the link field cannot yield a URL. */
    private val _urlError = MutableStateFlow<String?>(null)
    val urlError: StateFlow<String?> = _urlError.asStateFlow()

    private val _probeState = MutableStateFlow<ProbeState>(ProbeState.Idle)
    val probeState: StateFlow<ProbeState> = _probeState.asStateFlow()

    /** Editable file-name draft — seeded from the probe on success. */
    private val _fileName = MutableStateFlow("")
    val fileName: StateFlow<String> = _fileName.asStateFlow()

    private val _categoryId = MutableStateFlow<Long?>(null)
    val categoryId: StateFlow<Long?> = _categoryId.asStateFlow()

    private val _queueId = MutableStateFlow<Long?>(null)
    val queueId: StateFlow<Long?> = _queueId.asStateFlow()

    private val _startNow = MutableStateFlow(true)
    val startNow: StateFlow<Boolean> = _startNow.asStateFlow()

    private val _showFileInfo = MutableStateFlow(false)
    val showFileInfo: StateFlow<Boolean> = _showFileInfo.asStateFlow()

    private val _categories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val categoriesList: StateFlow<List<CategoryEntity>> = _categories.asStateFlow()

    private val _queues = MutableStateFlow<List<QueueEntity>>(emptyList())
    val queuesList: StateFlow<List<QueueEntity>> = _queues.asStateFlow()

    /** The row id of the just-added download; null until Start lands. */
    private val _addedId = MutableStateFlow<Long?>(null)
    val addedId: StateFlow<Long?> = _addedId.asStateFlow()

    /** Phase 6.2: the current suggestion (null when NIA is off or no probe yet). */
    private val _suggestion = MutableStateFlow<Suggestion?>(null)
    val suggestion: StateFlow<Suggestion?> = _suggestion.asStateFlow()

    /** Phase 6.3: the duplicate warning standing between Start and the enqueue. */
    private val _duplicateWarning = MutableStateFlow<DuplicateWarning?>(null)
    val duplicateWarning: StateFlow<DuplicateWarning?> = _duplicateWarning.asStateFlow()

    /** Phase 6.2: the live NIA toggle (collected from [niaEnabled] in init). */
    private val _niaOn = MutableStateFlow(false)

    private var probeJob: Job? = null
    private var lastProbedUrl: String? = null

    /**
     * Phase 3.2 (T023): the probe's extension picks the category
     * (`.mp4` → Video, `.zip` → Compressed) — until the user picks
     * one by hand, after which their choice wins and no later probe
     * overrides it.
     */
    private var categoryManuallySet = false

    /**
     * The file-info dialog edits the drafts live; opening it snapshots
     * them so Cancel can put them back. Save just closes — the drafts
     * are already the values Start will use.
     */
    private var fileInfoSnapshot: FileInfoSnapshot? = null

    private data class FileInfoSnapshot(
        val fileName: String,
        val categoryId: Long?,
        val queueId: Long?,
        val startNow: Boolean,
    )

    init {
        viewModelScope.launch {
            niaEnabled.collect { _niaOn.value = it }
        }
        viewModelScope.launch {
            categories.observeAll().collect { list ->
                _categories.value = list
                if (_categoryId.value == null) {
                    _categoryId.value =
                        list.find { it.name == CategoryEntity.GENERAL_NAME }?.id
                            ?: list.firstOrNull()?.id
                }
                // The probe may have landed before this list did; the
                // extension default still applies (unless the user has
                // picked a category by hand since).
                val ready = _probeState.value as? ProbeState.Ready
                if (ready != null && !categoryManuallySet) {
                    CategoryResolver.resolve(ready.probe.fileName, list)?.id
                        ?.let { _categoryId.value = it }
                }
            }
        }
        viewModelScope.launch {
            queues.observeAll().collect { list ->
                _queues.value = list
                if (_queueId.value == null) {
                    _queueId.value =
                        list.find { it.name == QueueEntity.MAIN_NAME }?.id
                            ?: list.firstOrNull()?.id
                }
            }
        }
    }

    /** The link field changed — re-extract, re-validate, re-probe. */
    fun setUrl(text: String) {
        _urlText.value = text
        // A new link voids the previous suggestion and warning.
        _suggestion.value = null
        _duplicateWarning.value = null
        val url = UrlExtractor.extractFirstUrl(text)
        _urlError.value = when {
            text.isBlank() -> null
            url == null -> NO_LINK_FOUND
            DownloadValidation.isValidUrl(url) != null -> NO_LINK_FOUND
            else -> null
        }
        probeJob?.cancel()
        if (url == null || url == lastProbedUrl) return
        if (DownloadValidation.isValidUrl(url) != null) return
        probeJob = viewModelScope.launch {
            // A zero debounce (tests) skips the delay entirely — the
            // probe then runs eagerly on the test Main dispatcher
            // instead of parking on a virtual clock no one advances.
            if (probeDebounceMs > 0) delay(probeDebounceMs)
            // The user may have typed on: only probe the URL that is
            // still current, never a stale keystroke.
            if (UrlExtractor.extractFirstUrl(_urlText.value) == url) {
                runProbe(url)
            }
        }
    }

    /** Paste hands the clipboard text to the same path as typing. */
    fun paste(text: String) = setUrl(text)

    /** Probes the current URL now (tests and the retry affordance). */
    fun probeNow() {
        val url = UrlExtractor.extractFirstUrl(_urlText.value) ?: return
        probeJob?.cancel()
        viewModelScope.launch { runProbe(url) }
    }

    private suspend fun runProbe(url: String) {
        lastProbedUrl = url
        _probeState.value = ProbeState.Probing
        _suggestion.value = null
        val result = commands.probe(url)
        // `failureReason` is a public val from another module, so the
        // compiler cannot smart-cast it after a null check — capture it
        // in a local first.
        val failureReason = result.failureReason
        _probeState.value = when {
            result.isTrap -> ProbeState.Failed(TRAP_MESSAGE)
            failureReason != null ->
                ProbeState.Failed(failureMessage(failureReason))
            else -> {
                // Phase 6.2: the suggestion (NIA on only) seeds the
                // editable file name and the category; the probe's own
                // name stands when the suggestion has none, and the
                // extension default stands when it has no category.
                val suggestion = if (_niaOn.value) {
                    SuggestionEngine.suggest(
                        url = url,
                        contentDisposition = null,
                        pageTitle = null,
                        mimeType = result.mimeType,
                        categories = _categories.value,
                        rawName = result.fileName,
                    )
                } else {
                    null
                }
                _suggestion.value = suggestion
                _fileName.value = suggestion?.suggestedName ?: result.fileName
                if (!categoryManuallySet) {
                    val categoryId = suggestion?.suggestedCategory?.id
                        ?: CategoryResolver.resolve(result.fileName, _categories.value)?.id
                    categoryId?.let { _categoryId.value = it }
                }
                ProbeState.Ready(result, formatFileSize(result.totalBytes))
            }
        }
    }

    /**
     * Enqueues the probed download. The file-name override is sent
     * only when the user changed it (sanitized with the same rule the
     * engine uses); otherwise the probe's name stands. The category,
     * queue and Start now / Later choices ride the request (Q2/Q3).
     *
     * Phase 6.3: with a [duplicateCheck] wired, the cheap check runs
     * first — a SAME_URL / SAME_NAME_SIZE verdict shows the warning
     * and enqueues nothing until [confirmDuplicate] or
     * [dismissDuplicate].
     */
    fun start() {
        val ready = _probeState.value as? ProbeState.Ready ?: return
        val url = UrlExtractor.extractFirstUrl(_urlText.value) ?: return
        viewModelScope.launch {
            val check = duplicateCheck
            if (check != null) {
                val edited = editedFileName(ready)
                val cheap = check.checkCheap(url, edited, ready.probe.totalBytes)
                if (cheap.verdict != DuplicateVerdict.NO_MATCH) {
                    val original = cheap.original
                    if (original != null) {
                        _duplicateWarning.value = DuplicateWarning(
                            verdict = cheap.verdict,
                            originalFileName = original.fileName,
                            originalDateMs = original.createdAt,
                            stage = DuplicateWarning.Stage.CHEAP,
                        )
                        return@launch
                    }
                }
            }
            enqueue(ready, url)
        }
    }

    /**
     * Phase 6.3: the user confirmed the warning. A SAME_URL warning
     * enqueues directly (the cheap verdict is the final word for the
     * same link). A SAME_NAME_SIZE warning runs the partial-hash
     * stage: a match upgrades the warning to the HASH stage (one more
     * confirm enqueues), a mismatch — or no range support, or no
     * fetcher — clears it and enqueues.
     */
    fun confirmDuplicate() {
        val warning = _duplicateWarning.value ?: return
        val ready = _probeState.value as? ProbeState.Ready ?: return
        val url = UrlExtractor.extractFirstUrl(_urlText.value) ?: return
        viewModelScope.launch {
            when (warning.stage) {
                DuplicateWarning.Stage.HASH -> {
                    _duplicateWarning.value = null
                    enqueue(ready, url)
                }
                DuplicateWarning.Stage.CHEAP -> {
                    if (warning.verdict == DuplicateVerdict.SAME_URL) {
                        _duplicateWarning.value = null
                        enqueue(ready, url)
                        return@launch
                    }
                    val result = duplicateCheck?.checkPartialHash(
                        url = url,
                        totalBytes = ready.probe.totalBytes,
                        rangesSupported = ready.probe.rangeSupported,
                    )
                    when (result) {
                        is DuplicateCheck.PartialResult.Match -> {
                            _duplicateWarning.value = warning.copy(
                                verdict = DuplicateVerdict.PARTIAL_HASH_MATCH,
                                originalFileName = result.original.fileName,
                                originalDateMs = result.original.createdAt,
                                stage = DuplicateWarning.Stage.HASH,
                            )
                        }
                        else -> {
                            _duplicateWarning.value = null
                            enqueue(ready, url)
                        }
                    }
                }
            }
        }
    }

    /** Phase 6.3: the user declined the warning — nothing is enqueued. */
    fun dismissDuplicate() {
        _duplicateWarning.value = null
    }

    /** The file name Start will send (the draft, sanitized, or the probe's name). */
    private fun editedFileName(ready: ProbeState.Ready): String =
        FileNameSanitizer.sanitize(_fileName.value.trim())
            .ifEmpty { ready.probe.fileName }

    private suspend fun enqueue(ready: ProbeState.Ready, url: String) {
        val edited = editedFileName(ready)
        val id = commands.add(
            EnqueueRequest(
                url = url,
                fileNameOverride = edited.takeIf { it != ready.probe.fileName },
                categoryId = _categoryId.value,
                queueId = _queueId.value,
                startNow = _startNow.value,
            ),
        )
        _addedId.value = id
    }

    fun consumeAdded() {
        _addedId.value = null
    }

    fun setFileName(name: String) {
        _fileName.value = name
    }

    fun setCategory(id: Long?) {
        categoryManuallySet = true
        _categoryId.value = id
    }

    fun setQueue(id: Long?) {
        _queueId.value = id
    }

    fun setStartNow(now: Boolean) {
        _startNow.value = now
    }

    fun openFileInfo() {
        fileInfoSnapshot = FileInfoSnapshot(
            fileName = _fileName.value,
            categoryId = _categoryId.value,
            queueId = _queueId.value,
            startNow = _startNow.value,
        )
        _showFileInfo.value = true
    }

    fun closeFileInfo() {
        fileInfoSnapshot = null
        _showFileInfo.value = false
    }

    fun cancelFileInfo() {
        fileInfoSnapshot?.let { snapshot ->
            _fileName.value = snapshot.fileName
            _categoryId.value = snapshot.categoryId
            _queueId.value = snapshot.queueId
            _startNow.value = snapshot.startNow
        }
        fileInfoSnapshot = null
        _showFileInfo.value = false
    }

    private fun failureMessage(reason: String): String = when (reason) {
        "TOO_MANY_REDIRECTS" -> "Too many redirects"
        "TLS_ERROR" -> "The connection is not secure"
        "NETWORK_ERROR" -> "Could not reach the server"
        "HTML_TRAP" -> TRAP_MESSAGE
        else -> reason
    }

    companion object {
        const val NO_LINK_FOUND: String = "No link found"
        const val TRAP_MESSAGE: String = "This link opened a web page, not a file"
    }
}

/** Human size for the probe card; null total = "unknown size". */
internal fun formatFileSize(totalBytes: Long?): String {
    if (totalBytes == null) return "unknown size"
    if (totalBytes < 1024) return "$totalBytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = totalBytes.toDouble()
    var i = -1
    while (value >= 1024 && i < units.size - 1) {
        value /= 1024
        i++
    }
    return "%.1f %s".format(value, units[i])
}

/** MainActivity builds the sheet's ViewModel through this factory. */
class AddDownloadViewModelFactory(
    private val commands: DownloadCommands,
    private val categories: CategoryRepository,
    private val queues: QueueRepository,
    /** Phase 6.2: the NIA toggle flow (MainActivity passes `engineSettings.niaEnabled`). */
    private val niaEnabled: Flow<Boolean> = flowOf(false),
    /** Phase 6.3: the duplicate check (MainActivity passes the injected one). */
    private val duplicateCheck: DuplicateCheck? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == AddDownloadViewModel::class.java) {
            "AddDownloadViewModelFactory only creates AddDownloadViewModel"
        }
        return AddDownloadViewModel(commands, categories, queues, niaEnabled = niaEnabled, duplicateCheck = duplicateCheck) as T
    }
}
