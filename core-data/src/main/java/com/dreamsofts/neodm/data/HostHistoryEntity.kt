package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * One row per host (Phase 2.6, data-model.md §1.2, contracts §2.1). The
 * only host-learning store — Phase 6.1 reads this table and adds no table
 * of its own. Written only from the 2.4 evidence rule and from completed
 * downloads (contracts §2.2); the table is created by `MIGRATION_2_3`.
 */
@Entity(tableName = "host_history")
data class HostHistoryEntity(
    /** Lower-cased URL host. One row per host. */
    @PrimaryKey
    val host: String,
    /** Current learned limit. Starts at the tier default; −1 on evidence (floor 1); +1 per completed download (ceiling = tier max, or 128 with many-connections on). */
    val learnedConnectionLimit: Int,
    /** EWMA bytes/sec over completed downloads (newest sample 25%). Unthrottled segments only. 0 until the first unthrottled completion. */
    val avgThroughput: Double,
    /** The last event that touched the row: SUCCESS / LIMITED / FAILED. */
    val lastOutcome: String,
    /** Epoch ms of the last write. */
    val updatedAt: Long,
) {
    companion object {
        const val OUTCOME_SUCCESS: String = "SUCCESS"
        const val OUTCOME_LIMITED: String = "LIMITED"
        const val OUTCOME_FAILED: String = "FAILED"
    }
}

/** `host_history` access (Phase 2.6). */
@Dao
interface HostHistoryDao {

    @Query("SELECT * FROM host_history WHERE host = :host")
    suspend fun get(host: String): HostHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HostHistoryEntity)

    @Query("DELETE FROM host_history WHERE host = :host")
    suspend fun delete(host: String)
}
