package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import kotlinx.coroutines.flow.Flow

/**
 * The single write path for UI (Phase 3, contracts §8.2, T006): every
 * download mutation the UI performs goes through here. No UI file may
 * import the engine or Room write paths directly (architecture test).
 * Reads come from the engine (live summaries) or the repository
 * (stored rows); writes go through the engine + repository.
 *
 * No settings access (contracts §8.3): no command reads or writes a
 * setting — the engine reads its own settings internally, and the
 * command layer never sees them. The architecture test greps for it.
 *
 * `startQueue`/`stopQueue` have no engine method by design (contracts
 * §8.2): they are implemented here via queue promotion control — the
 * repository's promotion snapshot plus the engine's pause/resume of
 * the queue's items. `startQueue` resumes each QUEUED row in
 * promotion order; the engine routes a QUEUED resume through
 * promotion, so the queue cap is enforced per call and rows beyond
 * the cap stay QUEUED until a slot frees. `stopQueue` pauses the
 * queue's active rows (RUNNING / RETRY_WAIT / WAITING_NETWORK — the
 * statuses `pause()` acts on); a PROBING row cannot be paused by the
 * engine and a parked WAITING_LIMIT row is already not transferring.
 * Neither is a latched stop: a later enqueue or completion may
 * promote a QUEUED row again. A persistent stopped flag is a spec
 * gap, not something this layer invents.
 */
interface DownloadCommands {
    /** Live summaries (rate, status, queue, category) — the Downloads tab's list. */
    fun list(): Flow<List<DownloadSummary>>

    /**
     * Stored rows for a branch (the Downloads list) — a Room query
     * flow, never an in-memory list (gate fix 2026-11-28: the list
     * ViewModel read this straight from the repository, which the
     * architecture test forbids in UI — the read belongs here, next
     * to the writes). A null [statuses] is all rows.
     */
    fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
    ): Flow<List<DownloadEntity>>

    /** Probes a URL without creating a row (the add sheet's probe card). */
    suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride? = null,
        ftpCredentialRef: CredentialRef? = null,
    ): ProbeResult

    /** Enqueues a download; returns the row id. */
    suspend fun add(request: EnqueueRequest): Long

    suspend fun pause(id: Long)
    suspend fun resume(id: Long)

    /**
     * Removes a download: pauses it first when running, cancels it
     * (deletes the `.part` + pending entry), then deletes the row.
     * The published file is deleted only when [deleteFiles] is true
     * (contracts §8.4, FR-3.8-06); the default keeps files. An
     * unknown id is a no-op. The published-file deletion runs through
     * the injected deleter (a MediaStore delete needs a
     * ContentResolver, which this module does not own); null means
     * "no published-file deletion available" and `deleteFiles = true`
     * then deletes only the row + `.part`.
     */
    suspend fun remove(id: Long, deleteFiles: Boolean = false)

    /** Starts a queue: promotes its QUEUED rows up to the queue cap. */
    suspend fun startQueue(queueId: Long?)

    /** Stops a queue: pauses its active rows. */
    suspend fun stopQueue(queueId: Long?)
}

class DefaultDownloadCommands(
    private val engine: DownloadEngine,
    private val repository: DownloadRepository,
    /** Deletes a published file by MediaStore URI (injected by :app). Null = unavailable. */
    private val deletePublishedFile: (suspend (String) -> Unit)? = null,
) : DownloadCommands {

    override fun list(): Flow<List<DownloadSummary>> = engine.observeAll()

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
    ): Flow<List<DownloadEntity>> = repository.observeBranch(statuses, sort, groupByQueue)

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult = engine.probe(url, proxyOverride, ftpCredentialRef)

    override suspend fun add(request: EnqueueRequest): Long = engine.enqueue(request)

    override suspend fun pause(id: Long) {
        engine.pause(id)
    }

    override suspend fun resume(id: Long) {
        engine.resume(id)
    }

    override suspend fun remove(id: Long, deleteFiles: Boolean) {
        val row: DownloadEntity = repository.get(id) ?: return
        // Contracts §8.4: pause first (a no-op when not running), so
        // no worker writes to the `.part` while it is being removed.
        engine.pause(id)
        engine.cancel(id)
        repository.delete(id)
        if (deleteFiles) {
            row.publishedUri?.let { uri ->
                runCatching { deletePublishedFile?.invoke(uri) }
            }
        }
    }

    override suspend fun startQueue(queueId: Long?) {
        // One consistent snapshot: the QUEUED rows in promotion order.
        // Each resume re-checks the row and routes a QUEUED row through
        // promotion, so the cap is enforced per call — the first
        // (cap − running) resumes start workers, the rest stay QUEUED.
        val snapshot = repository.getPromotionSnapshot(queueId)
        for (row in snapshot.queued) {
            engine.resume(row.id)
        }
    }

    override suspend fun stopQueue(queueId: Long?) {
        // The active statuses pause() acts on (see the KDoc above for
        // the PROBING / WAITING_LIMIT / REFRESHING_LINK edges).
        val active = repository.getByQueueAndStatuses(
            queueId,
            listOf(
                DownloadStatus.RUNNING,
                DownloadStatus.RETRY_WAIT,
                DownloadStatus.WAITING_NETWORK,
            ),
        )
        for (row in active) {
            engine.pause(row.id)
        }
    }
}
