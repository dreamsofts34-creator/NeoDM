package com.dreamsofts.neodm.downloads.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.QueueEntity
import com.dreamsofts.neodm.data.QueueRepository
import com.dreamsofts.neodm.engine.QueuePromotion
import com.dreamsofts.neodm.runtime.DeviceProfileProvider
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Phase 3.4.1 queue screen ViewModel (T035, FR-3.4-01/02/05).
 *
 * One row per queue (Main / Sync / custom), from
 * [QueueRepository.observeAll], with live running/queued counts derived
 * from the engine's summaries ([DownloadCommands.list]) and the effective
 * concurrency cap (`min(queue.maxConcurrent, tier parallelFiles)` —
 * contracts §4.2). Counts come from the summaries Flow, not a
 * full-table load: the list screen already collects the same Flow.
 *
 * A plain [ViewModel], not a `@HiltViewModel`: the `DownloadCommands`
 * Hilt binding (lane A T010) does not exist yet, so the NavHost wires
 * this ViewModel (manual factory now, `hiltViewModel()` once the binding
 * lands). Start/Stop go through `DownloadCommands` — the screen never
 * touches the engine or Room directly.
 */
class QueueViewModel(
    private val commands: DownloadCommands,
    private val queueRepository: QueueRepository,
    deviceProfileProvider: DeviceProfileProvider,
) : ViewModel() {

    /** One row per queue, live. */
    val queues: StateFlow<List<QueueRowUi>> = combine(
        queueRepository.observeAll(),
        commands.list(),
        deviceProfileProvider.current(),
    ) { queues, summaries, profile ->
        queues.map { queue ->
            val mine = summaries.filter { it.queueId == queue.id || (it.queueId == null && queue.isMain) }
            val running = mine.count {
                it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.PROBING
            }
            val queued = mine.count { it.status == DownloadStatus.QUEUED }
            val effectiveCap = QueuePromotion.effectiveCap(queue.maxConcurrent, profile.parallelFiles)
            QueueRowUi(
                queue = queue,
                running = running,
                queued = queued,
                effectiveCap = effectiveCap,
                tierBinds = profile.parallelFiles < queue.maxConcurrent,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Starts a queue: promotes its QUEUED rows up to the cap (T006). */
    fun startQueue(queueId: Long?) {
        viewModelScope.launch { commands.startQueue(queueId) }
    }

    /** Stops a queue: pauses its active rows (T006). */
    fun stopQueue(queueId: Long?) {
        viewModelScope.launch { commands.stopQueue(queueId) }
    }

    /** Creates a custom queue (T037). A blank name is refused by the repository. */
    fun createQueue(name: String) {
        viewModelScope.launch {
            runCatching { queueRepository.insert(QueueEntity(name = name.trim())) }
        }
    }

    /** Renames a queue (T037). Built-ins are not renamed from the UI. */
    fun renameQueue(queue: QueueEntity, newName: String) {
        if (queue.isBuiltIn) return
        viewModelScope.launch {
            runCatching { queueRepository.update(queue.copy(name = newName.trim())) }
        }
    }

    /**
     * Deletes a queue (T037). The repository moves its items to Main in
     * the same transaction (FR-3.4-06) and refuses built-ins.
     */
    fun deleteQueue(queue: QueueEntity) {
        if (queue.isBuiltIn) return
        viewModelScope.launch {
            runCatching { queueRepository.delete(queue.id) }
        }
    }
}

/** One queue row on the Queues screen. */
data class QueueRowUi(
    val queue: QueueEntity,
    val running: Int,
    val queued: Int,
    /** min(queue.maxConcurrent, tier parallelFiles) — the cap that binds. */
    val effectiveCap: Int,
    /** True when the device tier binds below the queue's own cap. */
    val tierBinds: Boolean,
)

/** True when this is the built-in Main queue (null queueId = Main). */
private val QueueEntity.isMain: Boolean
    get() = name == QueueEntity.MAIN_NAME
