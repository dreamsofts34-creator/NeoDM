package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * One download queue (Phase 3.4, data-model.md §1.1, FR-3.4-01/04).
 *
 * A queue is the database query `status = QUEUED AND queueId = ? ORDER BY
 * priority DESC, createdAt ASC` ([QueuePromotion]) — there is no in-memory
 * queue list anywhere. Concurrency is enforced at promotion time
 * ([QueuePromotion.effectiveCap]), never by counting RUNNING rows after
 * the fact (contracts §4.2).
 *
 * Created by `MIGRATION_3_4` (extended by Phase 3 T007 — the migration
 * already existed with the Phases 4–5 tables when this table was added;
 * one migration, sequential by design). Seeds Main + Synchronization.
 */
@Entity(tableName = "queues")
data class QueueEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** "Main", "Synchronization", or a custom name. */
    val name: String,
    /** 1 for Main / Synchronization; built-ins cannot be deleted. */
    val isBuiltIn: Boolean = false,
    /** Per-queue concurrency, range 1–8, enforced at promotion. */
    val maxConcurrent: Int = 4,
    /** 3.5: the scheduler window is enabled for this queue. */
    val scheduleEnabled: Boolean = false,
    /** Minutes after midnight, once/daily; null = no window. */
    val scheduleStartMinutes: Int? = null,
    /** Minutes after midnight; null = no window. */
    val scheduleStopMinutes: Int? = null,
    /** Bitmask Mon–Sun; null = every day. */
    val scheduleDays: Int? = null,
    /** Epoch ms for a one-off window; null = recurring. */
    val scheduleOnceDate: Long? = null,
    /** 3.5: the data cap is enabled for this queue. */
    val capEnabled: Boolean = false,
    /** Cap size in bytes per period; null = no cap value set. */
    val capBytes: Long? = null,
    /** Period length in hours; null = no cap value set. */
    val capHours: Long? = null,
    /** Start of the current accounting period; null = period not started. */
    val capPeriodStartMs: Long? = null,
    /** Bytes actually written in the current period. */
    val capBytesUsed: Long = 0,
) {
    companion object {
        /** Built-in default queue: every download without a queue lands here. */
        const val MAIN_NAME: String = "Main"

        /** Built-in queue for scheduled synchronization work. */
        const val SYNCHRONIZATION_NAME: String = "Synchronization"
    }
}

/** `queues` access (Phase 3.4). */
@Dao
interface QueueDao {

    @Query("SELECT * FROM queues ORDER BY id ASC")
    fun observeAll(): Flow<List<QueueEntity>>

    @Query("SELECT * FROM queues ORDER BY id ASC")
    suspend fun getAll(): List<QueueEntity>

    @Query("SELECT * FROM queues WHERE id = :id")
    suspend fun get(id: Long): QueueEntity?

    @Query("SELECT * FROM queues WHERE name = :name")
    suspend fun getByName(name: String): QueueEntity?

    @Insert
    suspend fun insert(queue: QueueEntity): Long

    @Update
    suspend fun update(queue: QueueEntity)

    @Query("DELETE FROM queues WHERE id = :id")
    suspend fun delete(id: Long)

    /**
     * Queue-delete support (FR-3.4-06, contracts §4.3): moves every
     * download of [fromId] to [toId] (Main). Called in the same
     * transaction as the delete — a delete that orphans a row is a
     * contract violation.
     */
    @Query("UPDATE downloads SET queueId = :toId WHERE queueId = :fromId")
    suspend fun reassignDownloads(fromId: Long, toId: Long)
}
