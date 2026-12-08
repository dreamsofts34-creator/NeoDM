package com.dreamsofts.neodm.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Per-download checkpoint tuning (Phase 8.1, FR-804–FR-807).
 *
 * Each candidate is independently toggleable so the 1 GiB A/B can measure
 * one candidate alone: the gate runs the cost suite with a single flag
 * off and the rest on, then keeps a candidate only if the cost moves down
 * beyond the run-to-run noise. Production always uses [DEFAULT] (all on);
 * the flags are constructor-only, never read from Settings/DataStore,
 * never exposed in UI, never flipped in production code.
 *
 * The A/B is cumulative: baseline ([ALL_OFF]) → (a) on → (a)+(b) on →
 * (a)+(b)+(c) on. Each step adds one candidate; the keep-or-revert
 * decision is per step.
 */
data class CheckpointTuning(
    /** (a) FR-804: one Room transaction per tick per download. */
    val batchCommits: Boolean = true,
    /** (b) FR-805: one force() per .part file per tick. */
    val coalesceForce: Boolean = true,
    /** (c) FR-806: a segment that wrote zero bytes since its last checkpoint skips force + commit. */
    val skipNoOps: Boolean = true,
) {
    companion object {
        /** Production tuning: all three candidates on. */
        val DEFAULT = CheckpointTuning()

        /** Uncoordinated behaviour: every segment forces + commits on its own tick. */
        val ALL_OFF = CheckpointTuning(
            batchCommits = false,
            coalesceForce = false,
            skipNoOps = false,
        )
    }
}

/**
 * What one checkpoint call returned (B-2, 2026-12-08): the old Boolean
 * flattened every failure to "the checkpoint failed", so callers could
 * only pause with CHECKPOINT_FAILED — including a full disk. A failed
 * checkpoint now names its kind: a transient failure (Room lock, WAL
 * contention, transient IO) is retryable — the caller retries the
 * segment/attempt from the last good commit (FR-010) — while a full
 * disk (ENOSPC) is a pause with OUT_OF_SPACE.
 */
sealed interface CheckpointOutcome {
    data object Ok : CheckpointOutcome

    /** The force or the commit threw. [outOfSpace] is true for a full disk (ENOSPC / SQLite SQLITE_FULL). */
    data class Failed(val outOfSpace: Boolean) : CheckpointOutcome
}

/**
 * True when [e]'s message names a full disk: the fsync ENOSPC (or its
 * "No space left on device" wording) or SQLite's SQLITE_FULL
 * ("database or disk is full"). Shared by the coordinator and the
 * engine's completion catches, so the two never disagree on what a
 * full disk looks like.
 */
internal fun isCheckpointOutOfSpace(e: Exception): Boolean {
    val message = e.message ?: ""
    return message.contains("ENOSPC", ignoreCase = true) ||
        message.contains("No space left on device", ignoreCase = true) ||
        message.contains("database or disk is full", ignoreCase = true)
}

/**
 * Per-download checkpoint coordinator (Phase 8.1, FR-804–FR-806).
 *
 * One coordinator per download (per `.part` file). Segment workers report
 * their latest durable offset at their tick; the coordinator turns the
 * per-segment ticks into ONE force() + ONE Room transaction per download
 * tick, carrying every active segment's offset.
 *
 * Durability order is never changed (contract §1.1, FR-808): bytes →
 * force() → commit, always, for every segment, on every tick. An offset
 * is committed only after the force covering its bytes. A failed commit
 * is treated as not having happened (FR-010): the durable offsets stay
 * at their previous committed values and the caller stops cleanly.
 *
 * Flush rule (per-download tick): a flush happens when the download's
 * checkpoint interval has elapsed since the last flush, or the bytes
 * written since the last flush reach the bytes threshold. Workers tick
 * at their own interval/threshold and call [checkpoint]; the coordinator
 * records the offset and flushes only when the download's tick is due,
 * so near-simultaneous segment ticks collapse into one force + one
 * transaction. The worst case is one interval of deferral, which is
 * inside the SC-002 bound (re-requested ≤ interval × throughput +
 * 128 KiB slack).
 */
class CheckpointCoordinator(
    private val downloadId: Long,
    private val intervalMs: Long,
    private val bytesThreshold: Long,
    private val tuning: CheckpointTuning = CheckpointTuning.DEFAULT,
    /** fsync of the download's `.part` file (SegmentWriter.force()). */
    private val force: () -> Unit,
    /**
     * One Room transaction carrying every pending segment offset.
     * Passed as a method reference (`EngineImpl::commitCheckpointSegments`)
     * so the write-audit stack frame keeps a meaningful site name.
     */
    private val commitSegments: suspend (downloadId: Long, checkpoints: Map<Long, Long>, now: Long) -> Unit,
    /** Row-level commit for a download with no segment row (single-stream, segmentId null). */
    private val commitRow: (suspend (downloadedBytes: Long, now: Long) -> Unit)? = null,
    /** Run after a successful flush commit (queue cap parking). */
    private val afterCommit: (suspend () -> Unit)? = null,
) {
    private val mutex = Mutex()

    /** segmentId → latest reported offset, not yet committed. */
    private val pendingSegments = mutableMapOf<Long, Long>()

    /** segmentId → last committed offset. */
    private val committedSegments = mutableMapOf<Long, Long>()

    /** Row-level offset (segmentId null), not yet committed. */
    private var pendingRowBytes: Long? = null

    /** Row-level offset last committed. */
    private var committedRowBytes: Long? = null

    /** Instant of the last flush (force + commit). */
    private var lastFlushMs: Long = 0L

    /**
     * Records [segmentId]'s latest [downloaded] offset and flushes when
     * the download's tick is due. Returns true when the offset is durable
     * (committed) after this call, or when it was recorded for the next
     * flush; false only when the force or the commit itself failed (the
     * caller stops cleanly — the durable offsets stay at their previous
     * values). `CancellationException` always propagates (it is not a
     * checkpoint failure). A segment that wrote zero bytes since its last
     * commit is a no-op when [CheckpointTuning.skipNoOps] is on: no
     * force, no commit contribution, no flush trigger.
     *
     * [flushNow] forces an immediate flush (the OUT_OF_SPACE and
     * truncated-body paths: the bytes that landed must be durable before
     * the worker stops — the tick's deferral does not apply there).
     */
    suspend fun checkpoint(segmentId: Long?, downloaded: Long, now: Long, flushNow: Boolean = false): Boolean =
        checkpointDetailed(segmentId, downloaded, now, flushNow) is CheckpointOutcome.Ok

    /**
     * The classifying form of [checkpoint]: same record/flush behaviour,
     * but a failure names its kind ([CheckpointOutcome.Failed]) instead
     * of collapsing to false, so the caller can retry a transient
     * failure and pause only on a full disk (B-2).
     */
    suspend fun checkpointDetailed(segmentId: Long?, downloaded: Long, now: Long, flushNow: Boolean = false): CheckpointOutcome {
        return mutex.withLock {
            if (isNoOp(segmentId, downloaded) && !flushNow) return@withLock CheckpointOutcome.Ok
            // Candidate (b) off: force per segment, at record time —
            // before the eventual commit, so bytes → force → commit
            // still holds for this segment's bytes.
            if (!tuning.coalesceForce) {
                try {
                    force()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withLock CheckpointOutcome.Failed(isCheckpointOutOfSpace(e))
                }
            }
            record(segmentId, downloaded)
            // Candidate (a) off: no batching — commit this segment now.
            if (!tuning.batchCommits) {
                return@withLock flushLocked(now)
            }
            if (!flushNow && !isFlushDue(now)) return@withLock CheckpointOutcome.Ok
            flushLocked(now)
        }
    }

    /** How many segment offsets are pending a flush (test seam). */
    suspend fun pendingCount(): Int = mutex.withLock {
        pendingSegments.size + if (pendingRowBytes != null) 1 else 0
    }

    /**
     * CI-13: a segment offset committed DIRECTLY (bypassing this
     * coordinator — the clip checkpoint, completion, or reset) must
     * invalidate this coordinator's view of that segment. Call BEFORE
     * the direct Room write: dropping the pending entry first means a
     * concurrent flush can only write the stale offset BEFORE the Room
     * write lands, and the Room write — the last writer — overwrites
     * it with the authoritative value. Without this, a pending offset
     * recorded at an earlier tick is flushed later and moves the
     * segment's durable bytes BACKWARD (or, for an overshoot tick,
     * FORWARD past the clip): a DONE segment then reads short of its
     * length and the download fails SEGMENT_INCOMPLETE with the bytes
     * already on disk (the SpeedLimiter 16 KiB gap / HostLimits
     * SEGMENT_INCOMPLETE). The watermark is set to [downloaded] (the
     * value Room is about to hold) so the no-op skip and the
     * pending-bytes accounting stay consistent. A segment relaunched
     * after a failed direct commit re-records from its durable offset
     * on its next tick, so dropping the entry never loses a live
     * offset.
     */
    suspend fun noteCommitted(segmentId: Long, downloaded: Long) = mutex.withLock {
        pendingSegments.remove(segmentId)
        committedSegments[segmentId] = downloaded
    }

    /** Last committed offset for [segmentId], or null (test seam). */
    suspend fun committedOffset(segmentId: Long): Long? = mutex.withLock {
        committedSegments[segmentId]
    }

    private fun isNoOp(segmentId: Long?, downloaded: Long): Boolean {
        if (!tuning.skipNoOps) return false
        return if (segmentId == null) {
            committedRowBytes != null && committedRowBytes == downloaded
        } else {
            committedSegments[segmentId] == downloaded
        }
    }

    private fun record(segmentId: Long?, downloaded: Long) {
        if (segmentId == null) {
            pendingRowBytes = downloaded
        } else {
            pendingSegments[segmentId] = downloaded
        }
    }

    private fun pendingBytesSinceFlush(): Long {
        var total = 0L
        for ((id, downloaded) in pendingSegments) {
            total += downloaded - (committedSegments[id] ?: 0L)
        }
        val rowPending = pendingRowBytes
        if (rowPending != null) {
            total += rowPending - (committedRowBytes ?: 0L)
        }
        return total
    }

    private fun isFlushDue(now: Long): Boolean {
        if (lastFlushMs == 0L) return true
        if (now - lastFlushMs >= intervalMs) return true
        return pendingBytesSinceFlush() >= bytesThreshold
    }

    /**
     * One force() (candidate (b) on) then one commit carrying every
     * pending offset. Caller holds [mutex]. Returns [CheckpointOutcome.Failed]
     * when the force or the commit failed (the pending offsets stay
     * pending for the next flush; the durable offsets stay at their
     * previous committed values).
     */
    private suspend fun flushLocked(now: Long): CheckpointOutcome {
        return try {
            // Candidate (b) on: one force() per file per flush, before
            // the commit. (When (b) is off, the force already happened
            // per segment at record time.)
            if (tuning.coalesceForce) force()
            val segments = pendingSegments.toMap()
            val rowBytes = pendingRowBytes
            if (segments.isNotEmpty()) {
                commitSegments(downloadId, segments, now)
            }
            if (rowBytes != null) {
                commitRow?.invoke(rowBytes, now)
            }
            committedSegments.putAll(segments)
            if (rowBytes != null) committedRowBytes = rowBytes
            pendingSegments.clear()
            pendingRowBytes = null
            lastFlushMs = now
            afterCommit?.invoke()
            CheckpointOutcome.Ok
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CheckpointOutcome.Failed(isCheckpointOutOfSpace(e))
        }
    }
}
