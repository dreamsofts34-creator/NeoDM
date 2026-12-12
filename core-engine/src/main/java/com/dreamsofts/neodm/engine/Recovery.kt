package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentDao
import com.dreamsofts.neodm.data.PublishState
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import java.io.File

/**
 * Startup reconcile (T033, FR-020, FR-037, research Decision 13;
 * per-segment, T041, FR-023, contract `engine-2.1-delta.md` §6;
 * Phase 2.3, contract `crash-safe-recovery.md` §6).
 *
 * - RUNNING rows are re-read from Room and treated as PAUSED until `.part`
 *   + validators are checked (a RUNNING row with no live worker is a crash
 *   leftover, not a running download). The live-worker set arrives via
 *   [reconcile]'s `liveWorkerIds` parameter (CI-fix-33) — a row with a
 *   live worker is skipped entirely, so a restart-time reconcile can
 *   never rest a download that is already running.
 * - VERIFYING/PUBLISHING rows go through the publish-recovery rule: a
 *   leftover pending public entry is deleted (never a visible half-file,
 *   never a double publish) and the download returns to VERIFYING to
 *   re-publish from the intact `.part` — [reconcile] returns those ids in
 *   the report so the engine can re-publish them. An incomplete `.part`
 *   goes back to PAUSED to re-download instead.
 * - PAUSED and RETRY_WAIT rows are clamped too (2.3): a paused download
 *   whose `.part` was deleted/truncated while the app was dead must not
 *   keep over-claiming offsets in Room. Their status is untouched.
 * - RETRY_WAIT rows keep `nextRetryAt`.
 * - WAITING_NETWORK rows are clamped too (2.11, FR-1108): a parked
 *   download whose `.part` was deleted/truncated while the app was dead
 *   must not keep over-claiming offsets. Its status AND its wait reason
 *   are untouched — recovery never auto-starts a download (T048); the
 *   engine re-evaluates the row against the live network at ready() and
 *   resumes it when the rule allows.
 * - Per-segment `.part` trust rule (T040): trusted bytes for one segment =
 *   `min(segment.downloadedBytes, max(0, file.length() - segment.startByte))`
 *   clamped to the segment length; a missing `.part` trusts 0 for every
 *   segment. The clamp iterates ALL segments and recomputes the download
 *   total as their sum — the old row-level rule clamped only the first
 *   segment to the row total, which could exceed a segment's length.
 * - Per-download isolation (2.3, FR-013): each row's reconcile runs in
 *   its own try/catch; a failure is recorded as `RECOVERY_FAILED`, the row
 *   is left in its pre-reconcile state, and the loop continues.
 * - Idempotency (2.3, FR-013): a second `reconcile()` against the same
 *   state returns an all-`UNCHANGED` report and changes no row — updates
 *   are written only when something actually changed (no-op writes would
 *   bump `updatedAt` and break byte-identical idempotency). No "recovery
 *   ran" marker row is written to Room.
 */
class Recovery(
    private val repository: DownloadRepository,
    private val partDir: File,
    private val deletePending: suspend (String) -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    /**
     * B10 (CP-ENG-2, P1-ENG-4 / P2-ENG-7): the `playlist_segments`
     * table, or null when the caller has none. With it, playlist
     * rows get the playlist-aware clamp (trusted = Σ DONE temp
     * lengths, DONE-with-missing-temp reopened) and the playlist
     * republish test below; without it a playlist row keeps the
     * exact old treatment (row-level fallback, never republish) —
     * the seam is additive and every existing caller keeps
     * compiling (and behaving) unchanged. Production and the test
     * kit wire the DAO; the Doctor path reads it through the same
     * Recovery instance (runRecoveryStep).
     */
    private val playlistSegmentDao: PlaylistSegmentDao? = null,
) {
    /**
     * Runs the reconcile; returns the [RecoveryReport]. `republishIds` is
     * the old `List<Long>` return (VERIFYING ids whose `.part` is complete
     * and must re-publish). Covers RUNNING, PAUSED, VERIFYING, PUBLISHING,
     * RETRY_WAIT, REFRESHING_LINK, and WAITING_NETWORK rows; QUEUED /
     * FAILED / COMPLETED rows are untouched. A crashed REFRESHING_LINK
     * row is clamped only — its status is untouched, so the engine
     * re-enters the refresh wait on the next start (Phase 2.4, T032/
     * FR-010). A WAITING_NETWORK row is clamped only — its status and
     * wait reason are untouched, so the engine re-evaluates it against
     * the live network at ready() (Phase 2.11, FR-1108).
     *
     * @param liveWorkerIds ids with a live worker in the calling engine.
     * A row in this set is owned by its worker and is left entirely
     * alone — never rested, never clamped (the worker checkpoints
     * concurrently; a clamp would roll its offsets back). CI-fix-33:
     * `restartModule()` re-runs this step after `ready()` already
     * promoted a resumed download; without the skip the second
     * reconcile rested that RUNNING row at PAUSED, and the worker
     * then downloaded every remaining byte but could not publish
     * (`PAUSED → VERIFYING` is illegal, so `publishStep` returned
     * silently) — the row sat PAUSED until the test's 180 s wait
     * timed out (CI run 47256931873, the run's only failure). The
     * engine passes its live worker ids (`runRecoveryStep`); unit
     * tests with no live workers use the default.
     */
    suspend fun reconcile(liveWorkerIds: Set<Long> = emptySet()): RecoveryReport {
        val ranAt = nowMs()
        val findings = mutableListOf<RecoveryFinding>()
        val republish = mutableListOf<Long>()
        // No-auto-start invariant (Phase 2.8, FR-810, contracts §4.6–
        // §4.7, T048): reconcile() NEVER starts a download. QUEUED rows
        // are not even fetched, so a QUEUED row with a past nextRetryAt
        // is left exactly as it is — startable by resume(), never
        // auto-started here. RUNNING leftovers rest at PAUSED; PAUSED /
        // RETRY_WAIT / REFRESHING_LINK / WAITING_NETWORK rows are
        // clamped only, their status untouched. Auto-start happens only
        // through a ladder rung the user entered (user-visible start,
        // exact-alarm rung, permitted background chunk). Pinned by
        // RecoveryTest T078 — do not weaken this without a spec change.
        val rows = repository.getByStatuses(
            listOf(
                DownloadStatus.RUNNING,
                DownloadStatus.PAUSED,
                DownloadStatus.VERIFYING,
                DownloadStatus.PUBLISHING,
                DownloadStatus.RETRY_WAIT,
                DownloadStatus.REFRESHING_LINK,
                DownloadStatus.WAITING_NETWORK,
            ),
        ).filter { it.id !in liveWorkerIds }
        var repaired = 0
        for (row in rows) {
            val finding = try {
                reconcileOne(row, republish)
            } catch (e: Exception) {
                // Per-download isolation: the row is left in its
                // pre-reconcile state (the clamp's own transaction already
                // rolled back) and the loop continues.
                RecoveryFinding(
                    downloadId = row.id,
                    finding = RecoveryFindingKind.RECOVERY_FAILED,
                    bytesDiscarded = 0,
                    bytesResumedFrom = row.downloadedBytes,
                    reason = (e.message ?: e.javaClass.simpleName).take(200),
                )
            }
            findings.add(finding)
            if (finding.finding != RecoveryFindingKind.UNCHANGED &&
                finding.finding != RecoveryFindingKind.RECOVERY_FAILED
            ) {
                repaired++
            }
        }
        return RecoveryReport(
            perDownload = findings,
            republishIds = republish,
            corruptDatabase = false,
            downloadsChecked = rows.size,
            downloadsRepaired = repaired,
            ranAtMs = ranAt,
        )
    }

    /**
     * Reconciles one download row. Returns its finding. Only writes the
     * row back when something actually changed.
     */
    private suspend fun reconcileOne(
        row: DownloadEntity,
        republish: MutableList<Long>,
    ): RecoveryFinding {
        val now = nowMs()
        val wasCrashLeftover = row.status == DownloadStatus.RUNNING ||
            row.status == DownloadStatus.VERIFYING ||
            row.status == DownloadStatus.PUBLISHING
        var updated = row
        val (clamped, trusted) = clampSegments(updated, now)
        updated = clamped
        val claimed = row.downloadedBytes
        val bytesDiscarded = (claimed - trusted).coerceAtLeast(0)
        val partLength = partLengthOf(row)
        val partMissing = partLength == null && claimed > 0 &&
            // B10 (CP-ENG-2): a mid-playlist row legitimately has no
            // `.part` yet — the join creates it — so its bytes live
            // in segment temps and a missing part is not missing
            // data. A VERIFYING/PUBLISHING playlist row SHOULD have
            // one (the join completed before the transition), so the
            // missing-part signal still fires there.
            (row.transferKind != TransferKind.PLAYLIST ||
                row.status == DownloadStatus.VERIFYING ||
                row.status == DownloadStatus.PUBLISHING)
        val partTruncated = partLength != null && bytesDiscarded > 0 &&
            // B10 (CP-ENG-2): `bytesDiscarded` for a playlist row
            // measures TEMP loss, not part loss — the `.part` is the
            // joined output and its integrity is not measured by the
            // temp sum — so a VERIFYING playlist row that lost a
            // temp while dead would misreport PART_TRUNCATED while
            // its part is intact. The honest kind there is
            // KILLED_RUNNING (rested at PAUSED to re-download).
            row.transferKind != TransferKind.PLAYLIST
        val rowTotalBytes = row.totalBytes
        val partLonger = partLength != null && rowTotalBytes != null &&
            partLength > rowTotalBytes
        // Phase 2.7 (T044): the publish-orphan resolution, decided by
        // resolvePublishOrphan — REPUBLISH when the `.part` is intact,
        // DELETE when it is damaged. The resolution deletes the stale
        // pending entry and clears the pending-entry reference in the
        // same write that changes the status (below), so a second
        // reconcile() finds no pending entry and the resolution runs
        // exactly once. (Moved after clamping: the decision needs the
        // trusted `.part` length, which only the clamp knows.)
        var orphanCleaned = false
        // B10 (CP-ENG-2, P2-ENG-7): the playlist republish test —
        // the byte comparison below can never be true for a playlist
        // row (`totalBytes == null`, never probed). A playlist row
        // is complete when its joined `.part` exists and every
        // playlist segment is DONE (read AFTER the clamp: a DONE
        // segment whose temp vanished was reopened to PENDING
        // there, so it fails this test and the row goes to PAUSED
        // to re-download). VERIFYING is only entered after a
        // successful join, so an existing part + all-DONE is the
        // evidence the join completed; a part deleted while dead
        // fails the existence check and re-joins on resume. The
        // test feeds the orphan decision too — a playlist orphan
        // with an intact part republishes instead of deleting its
        // way to PAUSED (the exactly-once invariant is unchanged:
        // the stale entry is still deleted in the same write as
        // the status change).
        val playlistComplete = playlistComplete(row, partLength)
        val partComplete = (rowTotalBytes != null && trusted >= rowTotalBytes) || playlistComplete
        if (resolvePublishOrphan(updated, partComplete) != null) {
            deletePending(updated.publishedUri!!)
            updated = updated.copy(
                publishState = PublishState.NONE,
                publishedUri = null,
            )
            orphanCleaned = true
        }

        when (row.status) {
            DownloadStatus.RUNNING -> {
                updated = updated.copy(status = DownloadStatus.PAUSED)
            }
            DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING -> {
                val totalBytes = updated.totalBytes
                val complete = (totalBytes != null && trusted >= totalBytes) || playlistComplete
                if (complete) {
                    updated = updated.copy(status = DownloadStatus.VERIFYING)
                    republish.add(updated.id)
                } else {
                    updated = updated.copy(status = DownloadStatus.PAUSED)
                }
            }
            else -> Unit // PAUSED / RETRY_WAIT / REFRESHING_LINK / WAITING_NETWORK: clamp only, status untouched.
        }
        // The download total only ever moves down here (clampSegments
        // already wrote the trusted segment offsets); reflect it on the
        // row when it changed.
        if (trusted < updated.downloadedBytes) {
            updated = updated.copy(downloadedBytes = trusted)
        }
        // Content comparison only: `updatedAt` is never touched above,
        // so `updated != row` means a real content change. A no-op write
        // would bump `updatedAt` and break byte-identical idempotency.
        val changed = updated != row
        if (changed) {
            repository.update(updated.copy(updatedAt = now))
        }
        val updatedTotalBytes = updated.totalBytes
        val complete = ((updatedTotalBytes != null && trusted >= updatedTotalBytes) || playlistComplete) &&
            (row.status == DownloadStatus.VERIFYING || row.status == DownloadStatus.PUBLISHING)
        val kind = when {
            partMissing -> RecoveryFindingKind.PART_MISSING
            partTruncated -> RecoveryFindingKind.PART_TRUNCATED
            orphanCleaned && !complete -> RecoveryFindingKind.ORPHAN_PUBLISH_CLEANED
            complete -> RecoveryFindingKind.REPUBLISH_QUEUED
            // Any crash leftover (RUNNING / VERIFYING / PUBLISHING) that
            // rests at PAUSED was killed mid-flight, not just RUNNING rows.
            wasCrashLeftover && updated.status == DownloadStatus.PAUSED ->
                RecoveryFindingKind.KILLED_RUNNING
            partLonger -> RecoveryFindingKind.PART_LONGER_THAN_CLAIMED
            // Intact offsets but no validator to resume against: the
            // validator decision is deferred to the resume-time re-probe.
            bytesDiscarded == 0L && row.etag == null && row.lastModified == null ->
                RecoveryFindingKind.VALIDATOR_MISMATCH_PENDING
            else -> RecoveryFindingKind.UNCHANGED
        }
        return RecoveryFinding(
            downloadId = row.id,
            finding = kind,
            bytesDiscarded = bytesDiscarded,
            bytesResumedFrom = trusted,
        )
    }

    private fun partLengthOf(row: DownloadEntity): Long? {
        val file = if (row.partPath.isEmpty()) File(partDir, "${row.id}.part") else File(row.partPath)
        return if (file.exists()) file.length() else null
    }

    /**
     * B10 (CP-ENG-2, P2-ENG-7): the playlist republish test — the
     * joined `.part` exists and every playlist segment is DONE.
     * Only VERIFYING/PUBLISHING rows can republish; without the DAO
     * the answer is always false (the old behaviour). Callers read
     * this AFTER [clampSegments], so a DONE segment whose temp
     * vanished was already reopened to PENDING and fails the test.
     */
    private suspend fun playlistComplete(row: DownloadEntity, partLength: Long?): Boolean {
        if (row.transferKind != TransferKind.PLAYLIST) return false
        if (row.status != DownloadStatus.VERIFYING &&
            row.status != DownloadStatus.PUBLISHING
        ) {
            return false
        }
        if (partLength == null) return false
        val segments = playlistSegmentDao?.getSegments(row.id) ?: return false
        return segments.isNotEmpty() && segments.all { it.state == SegmentState.DONE }
    }

    /** Trusted bytes for a row: the `.part` length, capped at the committed offset. */
    fun trustedBytes(row: DownloadEntity): Long {
        val file = if (row.partPath.isEmpty()) File(partDir, "${row.id}.part") else File(row.partPath)
        if (!file.exists()) return 0
        return minOf(file.length(), row.downloadedBytes)
    }

    /**
     * Trusted bytes for one segment (T040, contract `engine-2.1-delta.md` §6):
     * `min(segment.downloadedBytes, max(0, partLength - segment.startByte))`
     * clamped to the segment length. A missing `.part` ([partLength] null)
     * trusts 0 — the segment restarts from its start.
     */
    fun trustedBytes(segment: SegmentEntity, partLength: Long?): Long {
        if (partLength == null) return 0
        val length = segment.endByte?.let { it - segment.startByte + 1 } ?: Long.MAX_VALUE
        val onDisk = (partLength - segment.startByte).coerceAtLeast(0)
        return minOf(segment.downloadedBytes, onDisk, length).coerceAtLeast(0)
    }

    /**
     * Clamps every segment of [row] to its trusted offset and recomputes
     * the download total as the sum of the trusted offsets (T041). Returns
     * the updated row and the trusted total. A row with no segment table
     * (e.g. a crafted single-row record) falls back to the row-level rule.
     * The total only ever moves down here — reconcile distrusts, it never
     * credits bytes the row did not record.
     *
     * Phase 2.12 (T085): a segment the table calls DONE but the file no
     * longer holds is reopened (state back to PENDING). The engine's
     * resume only runs segments whose state is not DONE, so a DONE
     * segment clamped short would otherwise be skipped and leave a
     * hole — the download would fail the hash check at publish instead
     * of healing. Only the damaged segments reopen; intact DONE
     * segments stay DONE.
     */
    private suspend fun clampSegments(row: DownloadEntity, now: Long): Pair<DownloadEntity, Long> {
        val file = if (row.partPath.isEmpty()) File(partDir, "${row.id}.part") else File(row.partPath)
        val partLength = if (file.exists()) file.length() else null
        // B10 (CP-ENG-2, P1-ENG-4): a playlist row's bytes live in
        // segment temps, not in the `.part` (which does not exist
        // until the join) — the RANGE table below is empty for it,
        // so the old fallback trusted 0 and the list showed 0 bytes
        // with hundreds of segments DONE on disk. Trusted = Σ temp
        // lengths of DONE segments (the same sum the live persist
        // writes — the row is a cached sum of the temps, so the two
        // can never double-count: reconcile REPLACES the row value
        // with this sum when it is lower, never adds). A DONE
        // segment whose temp vanished while the app was dead is
        // reopened to PENDING (the T085 rule, playlist shape) so the
        // next worker re-fetches it instead of joining a hole; a
        // partial temp of a non-DONE segment is ignored — the next
        // run re-fetches it whole. Without the DAO the old fallback
        // applies unchanged.
        if (row.transferKind == TransferKind.PLAYLIST && playlistSegmentDao != null) {
            val playlistSegments = playlistSegmentDao.getSegments(row.id)
            var total = 0L
            for (segment in playlistSegments) {
                if (segment.state != SegmentState.DONE) continue
                val temp = File(segment.tempFile)
                if (!temp.exists()) {
                    playlistSegmentDao.update(segment.copy(state = SegmentState.PENDING))
                    continue
                }
                total += temp.length()
            }
            val updated = if (total >= row.downloadedBytes) row else row.copy(downloadedBytes = total)
            return updated to total
        }
        val segments = repository.getSegments(row.id)
        if (segments.isEmpty()) {
            val trusted = minOf(partLength ?: 0, row.downloadedBytes).coerceAtLeast(0)
            val updated = if (trusted >= row.downloadedBytes) row else row.copy(downloadedBytes = trusted)
            return updated to trusted
        }
        var total = 0L
        val checkpoints = mutableMapOf<Long, Long>()
        val reopen = mutableListOf<SegmentEntity>()
        for (segment in segments) {
            val trusted = trustedBytes(segment, partLength)
            total += trusted
            if (trusted < segment.downloadedBytes) checkpoints[segment.id] = trusted
            val length = segment.endByte?.let { it - segment.startByte + 1 } ?: Long.MAX_VALUE
            if (segment.state == SegmentState.DONE && trusted < length) {
                reopen.add(segment.copy(state = SegmentState.PENDING, downloadedBytes = trusted))
            }
        }
        if (checkpoints.isNotEmpty()) {
            repository.checkpointSegments(row.id, checkpoints, now)
        }
        for (segment in reopen) {
            repository.updateSegment(segment)
        }
        val updated = if (total >= row.downloadedBytes) row else row.copy(downloadedBytes = total)
        return updated to total
    }
}
