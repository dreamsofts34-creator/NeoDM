package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

/** Downloads table access (data-model.md). Flow + suspend queries. */
@Dao
interface DownloadDao {

    @Insert
    suspend fun insert(entity: DownloadEntity): Long

    @Update
    suspend fun update(entity: DownloadEntity)

    /**
     * Spec 025 G2 (§26): a new session retries fresh — the
     * `retriedInSession` flag resets for every row at engine start
     * (called once from the startup path, never per download).
     */
    @Query("UPDATE downloads SET retriedInSession = 0 WHERE retriedInSession != 0")
    suspend fun clearRetriedInSession()

    @Query("SELECT partPath FROM downloads")
    suspend fun getPartPaths(): List<String>

    @Query("SELECT * FROM downloads WHERE id = :id")
    fun observe(id: Long): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun get(id: Long): DownloadEntity?

    /**
     * Spec 025 G2 (§11): the `SystemDownloadCompleteReceiver` lookup —
     * the row handed to the Android DownloadManager, by its system id.
     */
    @Query("SELECT * FROM downloads WHERE systemDownloadId = :systemDownloadId LIMIT 1")
    suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity?

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    /**
     * Phase 3.2 (T020): the branch query — the SQL comes from
     * [BranchQueryBuilder] (enums only, never user input). The Flow
     * variant re-runs on any `downloads` change; the suspend variant
     * is the one-shot read tests use.
     */
    @RawQuery(observedEntities = [DownloadEntity::class])
    fun observeBranchRaw(query: SupportSQLiteQuery): Flow<List<DownloadEntity>>

    @RawQuery
    suspend fun getBranchRaw(query: SupportSQLiteQuery): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE status = :status ORDER BY createdAt ASC")
    suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity>

    /**
     * Phase 6.3 (T030): the duplicate cheap check's URL leg — any row
     * whose original URL or refreshed `finalUrl` matches, any status
     * (a RUNNING or QUEUED row with the same URL still warns).
     */
    @Query("SELECT * FROM downloads WHERE url = :url OR finalUrl = :url ORDER BY createdAt ASC")
    suspend fun getByUrl(url: String): List<DownloadEntity>

    /**
     * Phase 6.3 (T030): the duplicate cheap check's name+size leg.
     * Rows with an unknown size (NULL) never match — `= :totalBytes`
     * is false against NULL by SQL semantics.
     */
    @Query("SELECT * FROM downloads WHERE fileName = :fileName AND totalBytes = :totalBytes ORDER BY createdAt ASC")
    suspend fun getByNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE status IN (:statuses) ORDER BY createdAt ASC")
    suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity>

    /**
     * Phase 3.13 (T093, FR-3.13-09): the history query — rows in any
     * of [statuses], newest first, with incognito rows excluded. The
     * engine's [getByStatus]/[getByStatuses] are deliberately NOT
     * filtered (an incognito download still downloads and recovers);
     * only this history-facing query hides them.
     */
    @Query(
        "SELECT * FROM downloads WHERE status IN (:statuses) AND incognito = 0 " +
            "ORDER BY updatedAt DESC",
    )
    suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity>

    /**
     * Phase 3.4 (T034, FR-3.4-03): the queue query. A queue is this query,
     * never an in-memory list: QUEUED rows for one queue, highest priority
     * first, oldest first within a priority. A null [queueId] is Main (the
     * v3→v4 migration backfills NULL to Main; until it lands every row is
     * Main by definition) — Room cannot compare with `= NULL`, so the
     * null-key queue has its own query.
     */
    @Query(
        "SELECT * FROM downloads WHERE status = 'QUEUED' AND queueId = :queueId " +
            "ORDER BY priority DESC, createdAt ASC",
    )
    suspend fun getQueuedByQueue(queueId: Long): List<DownloadEntity>

    @Query(
        "SELECT * FROM downloads WHERE status = 'QUEUED' AND queueId IS NULL " +
            "ORDER BY priority DESC, createdAt ASC",
    )
    suspend fun getQueuedWithoutQueue(): List<DownloadEntity>

    /** Phase 3.4 (T034): RUNNING rows in one queue, for the promotion cap count. */
    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'RUNNING' AND queueId = :queueId")
    suspend fun countRunningByQueue(queueId: Long): Int

    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'RUNNING' AND queueId IS NULL")
    suspend fun countRunningWithoutQueue(): Int

    /**
     * Phase 3.1 (T006): rows of one queue in any of [statuses] — the
     * `stopQueue` command pauses the queue's active rows, and the list
     * screens read their queue's rows the same way. A null [queueId]
     * is Main (same null convention as [getQueuedWithoutQueue]).
     */
    @Query(
        "SELECT * FROM downloads WHERE queueId = :queueId AND status IN (:statuses) " +
            "ORDER BY createdAt ASC",
    )
    suspend fun getByQueueAndStatuses(
        queueId: Long,
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity>

    @Query(
        "SELECT * FROM downloads WHERE queueId IS NULL AND status IN (:statuses) " +
            "ORDER BY createdAt ASC",
    )
    suspend fun getWithoutQueueAndStatuses(statuses: List<DownloadStatus>): List<DownloadEntity>

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)

    /**
     * Checkpoint write for the download row. The repository pairs this with
     * [SegmentDao.updateDownloadedBytes] inside one `withTransaction` block
     * so both land in a single Room transaction (FR-035/FR-036) — never one
     * without the other.
     */
    @Query(
        "UPDATE downloads SET downloadedBytes = :downloadedBytes, updatedAt = :now " +
            "WHERE id = :id",
    )
    suspend fun updateDownloadedBytes(id: Long, downloadedBytes: Long, now: Long)

    /**
     * Phase 2.5 (FR-507): targeted write of one download's speed cap.
     * The cap API is called while the download is RUNNING, so a
     * whole-row `@Update` here would race the worker's status
     * transitions; a single-column write cannot clobber a concurrent
     * status change.
     */
    @Query(
        "UPDATE downloads SET speedLimitBytesPerSec = :bytesPerSec, updatedAt = :now " +
            "WHERE id = :id",
    )
    suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, now: Long)

    /**
     * Gate fix 2026-11-27: targeted write of one download's status
     * (used by [DownloadRepository.setStatus], which [EngineImpl]
     * transition calls). A whole-row `@Update` in a status transition
     * would race a concurrent targeted write — the worker-start
     * transition carried a stale row and silently reverted a cap set
     * by setDownloadSpeedLimit (stored-caps test: set 2 MiB, read back
     * 4 MiB). A status-only write cannot clobber a concurrent cap
     * change, and the cap write cannot clobber a status change.
     */
    @Query(
        "UPDATE downloads SET status = :status, updatedAt = :now WHERE id = :id",
    )
    suspend fun setStatus(id: Long, status: DownloadStatus, now: Long)

    /**
     * Phase 3.14 (T095): targeted priority write. The promotion query
     * orders by `priority DESC, createdAt ASC`, so a priority change
     * reorders the queue at once — the next promotion picks the new
     * head without any restart. Targeted (not a whole-row update) for
     * the same reason as [setStatus].
     */
    @Query(
        "UPDATE downloads SET priority = :priority, updatedAt = :now WHERE id = :id",
    )
    suspend fun setPriority(id: Long, priority: Int, now: Long)

    /**
     * Gate fix 2026-11-28 (Phase 3+4 verification): targeted
     * `nextRetryAt` write. A manual resume of a QUEUED row must clear
     * the retry wait (see [EngineImpl.resume]) — a whole-row update
     * here could clobber a concurrent status/cap change, same reason
     * as [setStatus]. Null = no wait (the row is due).
     */
    @Query(
        "UPDATE downloads SET nextRetryAt = :nextRetryAt, updatedAt = :now WHERE id = :id",
    )
    suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, now: Long)
}
