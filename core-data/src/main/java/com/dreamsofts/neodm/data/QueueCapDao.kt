package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Query

/** Cap columns of one `queues` row, as a POJO (no entity dependency). */
data class QueueCapRow(
    val queueId: Long,
    val capEnabled: Boolean,
    val capBytes: Long?,
    val capHours: Long?,
    val capPeriodStartMs: Long?,
    val capBytesUsed: Long,
)

/**
 * Data-cap access over the `queues` table (Phase 3.5, T044,
 * contracts §5.4, data-model.md §1.1).
 *
 * Only the cap columns are read/written here; the queue entity itself
 * is owned by lane A T007. The accounting write happens inside the
 * checkpoint transaction ([checkpointSegmentsTx]), never as a second
 * write.
 */
@Dao
interface QueueCapDao {
    @Query(
        "SELECT id AS queueId, capEnabled, capBytes, capHours, " +
            "capPeriodStartMs, capBytesUsed FROM queues WHERE id = :queueId",
    )
    suspend fun getCap(queueId: Long): QueueCapRow?

    @Query(
        "UPDATE queues SET capPeriodStartMs = :periodStartMs, " +
            "capBytesUsed = :bytesUsed WHERE id = :queueId",
    )
    suspend fun setCap(queueId: Long, periodStartMs: Long, bytesUsed: Long)
}
