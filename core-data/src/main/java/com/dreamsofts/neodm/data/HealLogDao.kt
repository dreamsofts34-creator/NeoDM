package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** `heal_log` ring-buffer access (data-model.md). Newest 500 rows are kept. */
@Dao
interface HealLogDao {

    @Insert
    suspend fun insertRaw(entity: HealLogEntity): Long

    /**
     * Inserts one entry and deletes rows beyond the newest [keep] (default
     * 500) in the same transaction — the ring-buffer bound (FR-039).
     */
    @Transaction
    suspend fun insertAndPrune(entity: HealLogEntity, keep: Int = 500) {
        insertRaw(entity)
        prune(keep)
    }

    @Query(
        "DELETE FROM heal_log WHERE id NOT IN " +
            "(SELECT id FROM heal_log ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun prune(keep: Int)

    @Query("SELECT * FROM heal_log ORDER BY ts DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<HealLogEntity>>

    /**
     * Phase 2.12 (T093/T094): the same newest-first read as a
     * one-shot list, for the diagnostics export (a Flow is the wrong
     * shape for a zip written once) and the Self-heal activity screen's
     * initial load.
     */
    @Query("SELECT * FROM heal_log ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int = 100): List<HealLogEntity>

    @Query("SELECT COUNT(*) FROM heal_log")
    suspend fun count(): Int
}
