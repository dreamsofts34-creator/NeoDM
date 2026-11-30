package com.dreamsofts.neodm.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

/**
 * Repository over [QueueDao] (Phase 3.4, FR-3.4-02/06, T009): queues are
 * the unit the promotion cap and the scheduler act on. Main is the
 * built-in default queue every download without an explicit queue lands
 * in (the v3→v4 migration backfills NULL `queueId` to Main by name);
 * Synchronization is the built-in queue for scheduled sync work.
 * `maxConcurrent` is per-queue (default 4); the engine resolves the cap
 * through its queue-cap provider, defaulting to 4 when no row exists.
 *
 * The interface is what `:core-engine` / `:feature-downloads` depend on;
 * [RoomQueueRepository] is the Room-backed implementation.
 */
interface QueueRepository {
    fun observeAll(): Flow<List<QueueEntity>>
    suspend fun getAll(): List<QueueEntity>
    suspend fun get(id: Long): QueueEntity?
    suspend fun getByName(name: String): QueueEntity?

    /** The built-in Main queue (seeded by the v3→v4 migration). Never null in a migrated db. */
    suspend fun getMain(): QueueEntity?

    suspend fun insert(queue: QueueEntity): Long
    suspend fun update(queue: QueueEntity)

    /**
     * Reorders a queue's downloads (Phase 3.4.2, T037, FR-3.4-04): writes
     * `downloads.priority` values derived from [orderedIds] — the list
     * position the user chose — in one transaction, so a reorder is
     * atomic (a half-written order is a violation). Values are dense
     * and descending (the top item gets the highest value), preserving
     * the displayed order; the +100/0/−100 bands (lane C T095's
     * per-download priority toggle) stay the strong signal — a dragged
     * item (values 1..N) sits below an explicitly High item (+100).
     * Ids not in [orderedIds] keep their priority; ids outside the
     * queue are ignored.
     */
    suspend fun reorder(queueId: Long?, orderedIds: List<Long>)

    /**
     * Deletes a queue, moving its downloads to Main in the same
     * transaction (FR-3.4-06) so no download is ever left pointing at a
     * deleted queue. Refuses built-in queues ([QueueEntity.isBuiltIn])
     * with [IllegalStateException]; also throws if Main is missing.
     */
    suspend fun delete(id: Long)
}

class RoomQueueRepository internal constructor(
    private val db: NeoDMDatabase,
) : QueueRepository {
    private val queues get() = db.queueDao()

    override fun observeAll(): Flow<List<QueueEntity>> = queues.observeAll()
    override suspend fun getAll(): List<QueueEntity> = queues.getAll()
    override suspend fun get(id: Long): QueueEntity? = queues.get(id)
    override suspend fun getByName(name: String): QueueEntity? = queues.getByName(name)
    override suspend fun getMain(): QueueEntity? = queues.getByName(QueueEntity.MAIN_NAME)

    override suspend fun insert(queue: QueueEntity): Long {
        validateQueue(queue)
        return queues.insert(queue)
    }

    override suspend fun update(queue: QueueEntity) {
        validateQueue(queue)
        queues.update(queue)
    }

    override suspend fun reorder(queueId: Long?, orderedIds: List<Long>) {
        db.withTransaction {
            // Null means Main (same convention as the engine's promotion);
            // resolve it to Main's id so rows the migration backfilled
            // (concrete id) and rows the enqueue path wrote (also
            // concrete after T034) are the same group.
            val effectiveQueueId = queueId
                ?: db.queueDao().getByName(QueueEntity.MAIN_NAME)?.id
            val size = orderedIds.size
            for ((index, id) in orderedIds.withIndex()) {
                val row = db.downloadDao().get(id) ?: continue
                if (row.queueId != effectiveQueueId) continue
                // Dense descending: the top item gets the highest value.
                val priority = size - index
                if (row.priority != priority) {
                    db.downloadDao().update(row.copy(priority = priority, updatedAt = row.updatedAt))
                }
            }
        }
    }

    override suspend fun delete(id: Long) {
        db.withTransaction {
            val queue = queues.get(id) ?: return@withTransaction
            check(!queue.isBuiltIn) { "Built-in queue '${queue.name}' cannot be deleted" }
            val main = queues.getByName(QueueEntity.MAIN_NAME)
                ?: error("Main queue is missing; cannot reassign downloads")
            queues.reassignDownloads(fromId = id, toId = main.id)
            queues.delete(id)
        }
    }

    companion object {
        /**
         * Queue validation (FR-3.4-02): the name is user-facing and must
         * be non-blank; `maxConcurrent` must admit at least one worker
         * (0 would deadlock the queue — nothing could ever start) and
         * never exceed the tier cap of 128.
         */
        fun validateQueue(queue: QueueEntity) {
            require(queue.name.isNotBlank()) { "Queue name must not be blank" }
            require(queue.maxConcurrent in 1..128) {
                "maxConcurrent must be 1..128, got ${queue.maxConcurrent}"
            }
        }
    }
}
