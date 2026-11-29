package com.dreamsofts.neodm.data

import com.dreamsofts.neodm.runtime.QueueCap
import com.dreamsofts.neodm.runtime.QueueCapStore

/**
 * Room-backed [QueueCapStore] (Phase 3.5, T044). Read-only from the
 * engine's point of view: the write side is the checkpoint transaction
 * ([checkpointSegmentsTx]), so this class never writes a cap row.
 */
class RoomQueueCapStore(
    private val dao: QueueCapDao,
) : QueueCapStore {
    override suspend fun capFor(queueId: Long): QueueCap? {
        val row = dao.getCap(queueId) ?: return null
        return QueueCap(
            queueId = row.queueId,
            capEnabled = row.capEnabled,
            capBytes = row.capBytes,
            capHours = row.capHours,
            capPeriodStartMs = row.capPeriodStartMs,
            capBytesUsed = row.capBytesUsed,
        )
    }

    override suspend fun isCapSpent(queueId: Long, nowMs: Long): Boolean =
        capFor(queueId)?.isSpent(nowMs) == true
}
