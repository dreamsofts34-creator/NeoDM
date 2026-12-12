package com.dreamsofts.neodm.data

import androidx.room.withTransaction
import com.dreamsofts.neodm.runtime.FaultHooks
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Repository over the DAOs — the single source of truth for download
 * state (FR-014). No sidecar state file. Every write is validated
 * ([DownloadValidation]) before it reaches Room; every status change also
 * updates `updatedAt`; checkpoint writes update `downloads.downloadedBytes`
 * + `segments.downloadedBytes` in one Room transaction (FR-035/FR-036).
 *
 * The interface is what `:core-engine` depends on; [RoomDownloadRepository]
 * is the Room-backed implementation. Engine unit tests substitute an
 * in-memory fake of this interface (Room cannot run in a JVM unit test).
 */
interface DownloadRepository {
    fun observe(id: Long): Flow<DownloadEntity?>
    suspend fun get(id: Long): DownloadEntity?
    fun observeAll(): Flow<List<DownloadEntity>>

    /**
     * Phase 3.2 (T020): the Downloads list's branch query — the
     * branch is a status-set predicate, the sort an `ORDER BY`
     * (FR-3.2-01: the branch is a Room query, never an in-memory
     * list). A null [statuses] is all rows; [groupByQueue] orders by
     * queue first for the Queues branch's section headers.
     */
    fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        /** Spec 025 UX-13: reverse the sort's default order. */
        reversed: Boolean = false,
    ): Flow<List<DownloadEntity>>

    suspend fun getBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        /** Spec 025 UX-13: reverse the sort's default order. */
        reversed: Boolean = false,
    ): List<DownloadEntity>

    suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity>
    suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity>

    /**
     * Spec 025 G1 (UX-13): every row's `.part` path (the live set
     * for the orphan cleanup — a `.part` file whose path is not in
     * this set belongs to no row).
     */
    suspend fun getPartPaths(): Set<String>

    /** Phase 3.13 (T093): history rows — incognito rows excluded. */
    suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity>

    /**
     * Phase 3.1 (T006): rows of one queue in any of [statuses]. A null
     * [queueId] is Main (the same null convention as
     * [getPromotionSnapshot]).
     */
    suspend fun getByQueueAndStatuses(
        queueId: Long?,
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity>

    /**
     * Phase 3.4 (T034, FR-3.4-03, contracts §4.2): one consistent
     * promotion snapshot for a queue — the ordered QUEUED list plus the
     * RUNNING count, read in a single transaction so no row changes
     * between the two reads. A null [queueId] is Main (see [DownloadDao]).
     * The queue row's own `maxConcurrent` is NOT read here — the queue
     * table lands with the v3→v4 migration (lane A T007); the engine
     * resolves the cap through its [QueuePromotion] cap provider until
     * then, defaulting to the spec default 4.
     */
    suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot
    suspend fun insert(download: DownloadEntity): Long
    suspend fun update(download: DownloadEntity)

    /**
     * Spec 025 G2 (§26): the persisted `Resume` record (1DM's
     * `com.aspsine.multithreaddownload.util.Resume`) — the atomic
     * resume snapshot (URL, per-part ranges, validators, temp paths).
     * Read on resume when the row's `useDBResume` is on; written on
     * every checkpoint + pause. Deleted with the row.
     */
    suspend fun getResumeRecord(downloadId: Long): ResumeRecord?
    suspend fun upsertResumeRecord(record: ResumeRecord)
    suspend fun deleteResumeRecord(downloadId: Long)

    /**
     * Spec 025 UX-15: the per-download scheduler rows (1DM's Scheduler
     * per download) — the row menu's "Schedule…" dialog reads/writes
     * one row per download; the global row (id 0) is the default.
     * [observeSchedules] feeds the list's "Scheduled" indicator.
     */
    suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity?
    suspend fun upsertSchedule(entity: DownloadScheduleEntity)
    suspend fun deleteSchedule(downloadId: Long)
    fun observeSchedules(): Flow<List<DownloadScheduleEntity>>

    /**
     * Spec 025 G2 (§26): resets every row's `retriedInSession` flag
     * (a new session retries fresh). Called once at engine start.
     */
    suspend fun clearRetriedInSession()

    /**
     * Spec 025 G2 (§11): the row handed to the Android DownloadManager,
     * by its system download id (null when no row was handed off).
     */
    suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity?

    /**
     * Phase 2.5 (FR-507, contracts §1.8): targeted write of one
     * download's speed cap (`speedLimitBytesPerSec`, null = unlimited)
     * without touching any other column. A whole-row [update] here
     * would race the worker's status transitions — the cap API is
     * called while the download is RUNNING.
     */
    suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long)

    /**
     * Gate fix 2026-11-27: targeted write of one download's status
     * without touching any other column. [EngineImpl] transition calls
     * this instead of a whole-row [update]: the worker-start transition
     * carried a stale row and silently reverted a cap set concurrently
     * by [setSpeedLimitBytesPerSec]. The return contract is unchanged
     * — callers still use the row they passed in, with the new status.
     */
    suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long)

    /**
     * B10 (CP-ENG-2): targeted write of one download's
     * `downloadedBytes` without touching any other column. The
     * playlist DONE-commit persist calls this while the download is
     * RUNNING, so a whole-row [update] here would race the worker's
     * status transitions — the exact class the [setStatus] gate fix
     * (2026-11-27) removed: a persist landing between `finalizePause`'s
     * read and write would revert PAUSED to RUNNING with no worker.
     * A single-column write cannot clobber a concurrent status
     * change. The value is always the exact sum of the DONE playlist
     * segment temp lengths, never an increment — the row is a cached
     * sum of the temps, and reconcile only ever moves it down.
     */
    suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long)

    /** Phase 3.14 (T095): sets the row's queue priority (see [DownloadDao.setPriority]). */
    suspend fun setPriority(id: Long, priority: Int, nowMs: Long)

    /** Gate fix 2026-11-28: targeted `nextRetryAt` write (see [DownloadDao.setNextRetryAt]). */
    suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long)
    suspend fun insertSegment(segment: SegmentEntity): Long
    suspend fun getSegments(downloadId: Long): List<SegmentEntity>

    /**
     * B24: durable range-part rows for every download, in one flow.
     * The Downloads card groups these by download id; a single flow
     * avoids an N+1 query per visible row. The default is an empty
     * list flow (not an empty flow) so existing fakes still let a
     * `combine` emit, and so a repository without segment storage
     * reports "no parts known" instead of hanging the list.
     */
    fun observeSegmentProgress(): Flow<List<SegmentEntity>> = flowOf(emptyList())

    /**
     * B24: playlist done/total segment tallies for every download,
     * aggregated by the DAO. Same empty-list default contract as
     * [observeSegmentProgress].
     */
    fun observePlaylistSegmentCounts(): Flow<List<PlaylistSegmentCounts>> = flowOf(emptyList())
    suspend fun updateSegment(segment: SegmentEntity)

    /**
     * One batched checkpoint: download + segment `downloadedBytes` commit
     * together, with `updatedAt` — only ever called after the bytes were
     * fsynced (FR-035).
     */
    suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long)

    /**
     * Batched checkpoint for N segments (FR-004, research Decision 7):
     * updates each listed segment, then sets the download total to the
     * sum of ALL its segments — in one Room transaction (FR-035/FR-036).
     * Called at the checkpoint interval (HIGH 1 s / MID 2 s / LOW 3 s)
     * and on segment completion (FR-014). For a one-segment download the
     * total is that segment's value, so [checkpoint] delegates here.
     */
    suspend fun checkpointSegments(
        downloadId: Long,
        checkpoints: Map<Long, Long>,
        now: Long,
    )

    /**
     * Phase 2.2 (data-model.md split operation): record a re-split in one
     * Room transaction — shorten the victim at [splitPoint], insert the
     * stolen half as [newSegmentIndex], recompute the download total as
     * the segment sum. Returns the new row id, or null (no changes) when
     * the victim is already DONE (the commit gate against a victim that
     * completed first) or cannot be found. Throws when the transaction
     * itself fails — the table is then unchanged (atomic).
     */
    suspend fun splitSegment(
        downloadId: Long,
        victimId: Long,
        splitPoint: Long,
        newSegmentIndex: Int,
        now: Long,
    ): Long?

    /**
     * Phase 2.3 (contract §3, FR-006): atomically complete one segment —
     * set its row (`downloadedBytes`, `state = DONE`) and recompute
     * `downloads.downloadedBytes` as the segment sum, in one Room
     * transaction. A kill at completion leaves the segment either DONE
     * or at its last checkpoint, never half-recorded.
     */
    suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long)

    /**
     * Phase 2.4 (T028): atomically replace a download's whole segment
     * table — delete every segment row for the download and insert the
     * given rows (fresh ids), resetting `downloads.downloadedBytes` to 0,
     * in one Room transaction. Used when a refreshed link's size differs
     * from the stored size: the old table was planned for the old file
     * and would download stale ranges.
     */
    suspend fun replaceSegments(downloadId: Long, segments: List<SegmentEntity>, now: Long)

    suspend fun delete(id: Long)
}

/**
 * Phase 3.4 (T034): one promotion snapshot — the ordered QUEUED list for a
 * queue plus its RUNNING count, read in a single transaction.
 */
data class PromotionSnapshot(
    val queued: List<DownloadEntity>,
    val runningCount: Int,
)

class RoomDownloadRepository internal constructor(
    private val db: NeoDMDatabase,
    /** Test-only fault hooks (T007a); null in production. */
    private val faultHooks: FaultHooks? = null,
) : DownloadRepository {
    private val downloads get() = db.downloadDao()
    private val segments get() = db.segmentDao()

    /**
     * Phase 2.3 (T042, FR-016): single-writer serialization. Two
     * concurrent write transactions must never overlap: Room's
     * connection pool can hand the same underlying connection to both,
     * and on the JVM test bridge that shared connection has no
     * cross-call lock on the pool path, so the two transactions
     * interleave their BEGIN/COMMIT bookkeeping and can corrupt the
     * native handle (proven by T042: SIGSEGV in the SQLite JNI plus
     * torn reads in neighbouring tests). SQLite serializes writers
     * anyway, so holding one mutex across each write only moves the
     * serialization earlier; it never changes what commits. Reads stay
     * unguarded. The mutex is never re-entered: [checkpoint] delegates
     * to the guarded [checkpointSegments] without taking it itself.
     */
    private val writeMutex = Mutex()

    override fun observe(id: Long): Flow<DownloadEntity?> = downloads.observe(id)
    override suspend fun get(id: Long): DownloadEntity? = downloads.get(id)
    override fun observeAll(): Flow<List<DownloadEntity>> = downloads.observeAll()

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        reversed: Boolean,
    ): Flow<List<DownloadEntity>> =
        downloads.observeBranchRaw(BranchQueryBuilder.build(statuses, sort, groupByQueue, reversed))

    override suspend fun getBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        reversed: Boolean,
    ): List<DownloadEntity> =
        downloads.getBranchRaw(BranchQueryBuilder.build(statuses, sort, groupByQueue, reversed))
    override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
        downloads.getByStatus(status)

    override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
        downloads.getByStatuses(statuses)

    override suspend fun getPartPaths(): Set<String> =
        downloads.getPartPaths().toSet()

    override suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
        downloads.getHistoryByStatuses(statuses)

    /**
     * Phase 3.1 (T006): rows of one queue in any of [statuses]. A null
     * [queueId] is Main (the same null convention as
     * [getPromotionSnapshot]).
     */
    override suspend fun getByQueueAndStatuses(
        queueId: Long?,
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity> =
        if (queueId == null) downloads.getWithoutQueueAndStatuses(statuses)
        else downloads.getByQueueAndStatuses(queueId, statuses)

    override suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot =
        db.withTransaction {
            val queued = if (queueId == null) {
                downloads.getQueuedWithoutQueue()
            } else {
                downloads.getQueuedByQueue(queueId)
            }
            val running = if (queueId == null) {
                downloads.countRunningWithoutQueue()
            } else {
                downloads.countRunningByQueue(queueId)
            }
            PromotionSnapshot(queued, running)
        }

    override suspend fun insert(download: DownloadEntity): Long {
        DownloadValidation.validate(download)
        return writeMutex.withLock { downloads.insert(download) }
    }

    override suspend fun update(download: DownloadEntity) {
        DownloadValidation.validate(download)
        writeMutex.withLock { downloads.update(download) }
    }

    override suspend fun clearRetriedInSession() {
        writeMutex.withLock { downloads.clearRetriedInSession() }
    }

    override suspend fun getResumeRecord(downloadId: Long): ResumeRecord? =
        db.resumeDao().get(downloadId)

    override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? =
        downloads.getBySystemDownloadId(systemDownloadId)

    override suspend fun upsertResumeRecord(record: ResumeRecord) {
        writeMutex.withLock { db.resumeDao().upsert(record) }
    }

    override suspend fun deleteResumeRecord(downloadId: Long) {
        writeMutex.withLock { db.resumeDao().delete(downloadId) }
    }

    override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
        db.downloadScheduleDao().get(downloadId)

    override suspend fun upsertSchedule(entity: DownloadScheduleEntity) {
        writeMutex.withLock { db.downloadScheduleDao().upsert(entity) }
    }

    override suspend fun deleteSchedule(downloadId: Long) {
        writeMutex.withLock { db.downloadScheduleDao().delete(downloadId) }
    }

    override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> =
        db.downloadScheduleDao().observeAll()

    override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) {
        writeMutex.withLock { downloads.setSpeedLimitBytesPerSec(id, bytesPerSec, nowMs) }
    }

    override suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long) {
        writeMutex.withLock { downloads.updateDownloadedBytes(id, downloadedBytes, nowMs) }
    }

    override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) {
        writeMutex.withLock { downloads.setStatus(id, status, nowMs) }
    }

    override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) {
        writeMutex.withLock { downloads.setPriority(id, priority, nowMs) }
    }

    override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) {
        writeMutex.withLock { downloads.setNextRetryAt(id, nextRetryAt, nowMs) }
    }

    override suspend fun insertSegment(segment: SegmentEntity): Long {
        DownloadValidation.validate(segment)
        return writeMutex.withLock { segments.insert(segment) }
    }

    override suspend fun getSegments(downloadId: Long): List<SegmentEntity> =
        segments.getForDownload(downloadId)

    override fun observeSegmentProgress(): Flow<List<SegmentEntity>> =
        segments.observeAll()

    override fun observePlaylistSegmentCounts(): Flow<List<PlaylistSegmentCounts>> =
        db.playlistSegmentDao().observeCounts()

    override suspend fun updateSegment(segment: SegmentEntity) {
        DownloadValidation.validate(segment)
        writeMutex.withLock { segments.update(segment) }
    }

    override suspend fun checkpoint(
        downloadId: Long,
        segmentId: Long,
        downloadedBytes: Long,
        now: Long,
    ) {
        // One-segment case of checkpointSegments: the batched sum equals
        // the single segment's value, so Phase 1 semantics are unchanged.
        // Not mutex-guarded itself: it delegates to the guarded
        // checkpointSegments() below (the mutex is not re-entrant).
        checkpointSegments(downloadId, mapOf(segmentId to downloadedBytes), now)
    }

    override suspend fun checkpointSegments(
        downloadId: Long,
        checkpoints: Map<Long, Long>,
        now: Long,
    ) {
        writeMutex.withLock {
            db.withTransaction {
                // Phase 3.5 (T044): the checkpoint transaction also
                // accounts the bytes written against the queue's data
                // cap — the same transaction, so cap accounting can
                // never disagree with the checkpoint.
                checkpointSegmentsTx(downloads, segments, downloadId, checkpoints, now, db.queueCapDao())
            }
        }
    }

    override suspend fun splitSegment(
        downloadId: Long,
        victimId: Long,
        splitPoint: Long,
        newSegmentIndex: Int,
        now: Long,
    ): Long? {
        return writeMutex.withLock {
            var result: Long? = null
            db.withTransaction {
                result = splitSegmentTx(
                    downloads, segments, downloadId, victimId, splitPoint, newSegmentIndex, now,
                ) {
                    // T007a fault hook: armed only by tests (T006a) via
                    // FaultHooks.failSplitAfterVictimShorten; in production
                    // this is a no-op — the throw lands inside the real Room
                    // transaction, between the two writes.
                    if (faultHooks?.failSplitAfterVictimShorten == true) {
                        throw IllegalStateException("injected: split fault after victim shorten")
                    }
                }
            }
            result
        }
    }

    override suspend fun completeSegment(
        downloadId: Long,
        segmentId: Long,
        downloadedBytes: Long,
        now: Long,
    ) {
        writeMutex.withLock {
            db.withTransaction {
                completeSegmentTx(downloads, segments, downloadId, segmentId, downloadedBytes, now) {
                    // T005 fault hook: armed only by tests via
                    // FaultHooks.failCompleteAfterSegmentWrite; in production
                    // this is a no-op — the throw lands inside the real Room
                    // transaction, between the segment write and the total
                    // recompute.
                    if (faultHooks?.failCompleteAfterSegmentWrite == true) {
                        throw IllegalStateException("injected: complete fault after segment write")
                    }
                }
            }
        }
    }

    override suspend fun delete(id: Long) {
        writeMutex.withLock {
            downloads.delete(id)
            // Spec 025 G2 (§26): the resume record dies with its row —
            // a later add of the same URL must not resurrect a stale
            // resume snapshot.
            db.resumeDao().delete(id)
            // Phase 6.3 (T031, FR-636, matrix case 8): deleting the
            // download row prunes its `hash_index` row, so a later add
            // of the same URL finds NO_MATCH instead of warning about
            // a file that is gone. Any delete path prunes — the
            // repository is the single funnel, so no caller can forget.
            db.hashIndexDao().prune(listOf(id))
        }
    }

    override suspend fun replaceSegments(
        downloadId: Long,
        segments: List<SegmentEntity>,
        now: Long,
    ) {
        writeMutex.withLock {
            db.withTransaction {
                this.segments.deleteForDownload(downloadId)
                for (segment in segments) {
                    DownloadValidation.validate(segment)
                    this.segments.insert(segment)
                }
                downloads.updateDownloadedBytes(downloadId, 0, now)
            }
        }
    }
}

/**
 * Transaction body of [RoomDownloadRepository.checkpointSegments],
 * extracted so the batched-sum rule is unit-testable without Room (Room
 * DAO code cannot execute in a JVM unit test — see DataTest T003): the
 * body is the exact code the repository runs inside its single
 * `withTransaction` block, so the sum rule is tested, not a copy of it.
 * The caller must run this inside one transaction; the total is read
 * from the segments table inside that same transaction, so interleaved
 * per-segment checkpoints can never leave the download total behind.
 */
internal suspend fun checkpointSegmentsTx(
    downloads: DownloadDao,
    segments: SegmentDao,
    downloadId: Long,
    checkpoints: Map<Long, Long>,
    now: Long,
    /** Phase 3.5 (T044): null until the v4 `queues` table exists. */
    queueCapDao: QueueCapDao? = null,
) {
    // Bytes actually written since the last checkpoint, per segment —
    // the durable values before this write, read inside the same
    // transaction so the delta can never double-count a restart.
    val before = segments.getForDownload(downloadId)
        .associate { it.id to it.downloadedBytes }
    var bytesWritten = 0L
    for ((segmentId, downloadedBytes) in checkpoints) {
        segments.updateDownloadedBytes(segmentId, downloadedBytes)
        bytesWritten += maxOf(0L, downloadedBytes - (before[segmentId] ?: 0L))
    }
    val total = segments.getForDownload(downloadId).sumOf { it.downloadedBytes }
    downloads.updateDownloadedBytes(downloadId, total, now)
    // Phase 3.5 (T044, contracts §5.4): cap accounting in the SAME
    // transaction as the checkpoint — bytes actually written, never a
    // second write. A missing cap row/DAO is a no-op, never a failure.
    if (queueCapDao != null && bytesWritten > 0) {
        recordCapBytes(queueCapDao, downloads, downloadId, bytesWritten, now)
    }
}

/**
 * Phase 3.5 (T044): adds [bytesWritten] to the download's queue cap
 * inside the caller's checkpoint transaction. A period that already
 * ended rolls over: the bytes just written open the new period.
 * No cap, no values, or no queue row → no-op.
 */
private suspend fun recordCapBytes(
    queueCapDao: QueueCapDao,
    downloads: DownloadDao,
    downloadId: Long,
    bytesWritten: Long,
    now: Long,
) {
    val queueId = downloads.get(downloadId)?.queueId ?: return
    val cap = queueCapDao.getCap(queueId) ?: return
    if (!cap.capEnabled) return
    val capHours = cap.capHours ?: return
    if (cap.capBytes == null) return
    val periodStart = cap.capPeriodStartMs
    val periodEnd = periodStart?.let { it + capHours * 3_600_000L }
    if (periodStart == null || periodEnd == null || now >= periodEnd) {
        queueCapDao.setCap(queueId, now, bytesWritten)
    } else {
        queueCapDao.setCap(queueId, periodStart, cap.capBytesUsed + bytesWritten)
    }
}

/**
 * Transaction body of [RoomDownloadRepository.completeSegment], extracted
 * so the completion rule is unit-testable without Room (same pattern as
 * [checkpointSegmentsTx] / [splitSegmentTx]): the body is the exact code
 * the repository runs inside its single `withTransaction` block, so the
 * DONE-with-final-bytes rule is tested, not a copy of it. The caller must
 * run this inside one transaction.
 *
 * Steps (contract §3, FR-006): re-read the segment row; set its
 * `downloadedBytes` and `state = DONE` in one write; invoke
 * [onAfterSegmentWrite] (the T005 fault hook — a throw here must roll the
 * whole transaction back, so DONE is never recorded without the total);
 * recompute `downloads.downloadedBytes` as the sum of all segments.
 * DONE is set only together with the final `downloadedBytes`, never
 * first — the body never claims bytes before they are durable.
 */
internal suspend fun completeSegmentTx(
    downloads: DownloadDao,
    segments: SegmentDao,
    downloadId: Long,
    segmentId: Long,
    downloadedBytes: Long,
    now: Long,
    onAfterSegmentWrite: (() -> Unit)? = null,
) {
    val segment = segments.getForDownload(downloadId).firstOrNull { it.id == segmentId }
        ?: return
    segments.update(segment.copy(downloadedBytes = downloadedBytes, state = SegmentState.DONE))
    onAfterSegmentWrite?.invoke()
    val total = segments.getForDownload(downloadId).sumOf { it.downloadedBytes }
    downloads.updateDownloadedBytes(downloadId, total, now)
}

/**
 * Transaction body of [RoomDownloadRepository.splitSegment], extracted so
 * the split rules are unit-testable without Room (same pattern as
 * [checkpointSegmentsTx]): the body is the exact code the repository runs
 * inside its single `withTransaction` block, so the abort/sum rules are
 * tested, not a copy of them. The caller must run this inside one
 * transaction.
 *
 * Steps (data-model.md split operation): re-read the victim row; abort
 * returning null when it is DONE (or missing, or has no bounded end);
 * otherwise shorten it (`endByte = splitPoint - 1`, `downloadedBytes`
 * unchanged, `state = DONE` iff durable bytes equal the new shortened
 * length else `RUNNING`); invoke [onAfterVictimShorten] (the T007a fault
 * hook — a throw here must roll the whole transaction back); insert the
 * stolen half (`PENDING`, `downloadedBytes = 0`); recompute
 * `downloads.downloadedBytes` as the sum of all segments; return the new
 * row id.
 */
internal suspend fun splitSegmentTx(
    downloads: DownloadDao,
    segments: SegmentDao,
    downloadId: Long,
    victimId: Long,
    splitPoint: Long,
    newSegmentIndex: Int,
    now: Long,
    onAfterVictimShorten: (() -> Unit)? = null,
): Long? {
    val victim = segments.getForDownload(downloadId).firstOrNull { it.id == victimId }
        ?: return null
    if (victim.state == SegmentState.DONE) return null
    val oldEnd = victim.endByte ?: return null
    val newVictimLength = splitPoint - victim.startByte
    val shortened = victim.copy(
        endByte = splitPoint - 1,
        state = if (victim.downloadedBytes == newVictimLength) SegmentState.DONE else SegmentState.RUNNING,
    )
    segments.update(shortened)
    onAfterVictimShorten?.invoke()
    val newId = segments.insert(
        SegmentEntity(
            downloadId = downloadId,
            segmentIndex = newSegmentIndex,
            startByte = splitPoint,
            endByte = oldEnd,
            downloadedBytes = 0,
            state = SegmentState.PENDING,
        ),
    )
    val total = segments.getForDownload(downloadId).sumOf { it.downloadedBytes }
    downloads.updateDownloadedBytes(downloadId, total, now)
    return newId
}
