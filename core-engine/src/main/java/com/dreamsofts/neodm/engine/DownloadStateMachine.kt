package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.DownloadStatus.CANCELLED
import com.dreamsofts.neodm.data.DownloadStatus.COMPLETED
import com.dreamsofts.neodm.data.DownloadStatus.ERROR
import com.dreamsofts.neodm.data.DownloadStatus.FAILED
import com.dreamsofts.neodm.data.DownloadStatus.PAUSED
import com.dreamsofts.neodm.data.DownloadStatus.PROBING
import com.dreamsofts.neodm.data.DownloadStatus.PUBLISHING
import com.dreamsofts.neodm.data.DownloadStatus.QUEUED
import com.dreamsofts.neodm.data.DownloadStatus.REFRESHING_LINK
import com.dreamsofts.neodm.data.DownloadStatus.RETRY_WAIT
import com.dreamsofts.neodm.data.DownloadStatus.RUNNING
import com.dreamsofts.neodm.data.DownloadStatus.VERIFYING
import com.dreamsofts.neodm.data.DownloadStatus.WAITING_LIMIT
import com.dreamsofts.neodm.data.DownloadStatus.WAITING_NETWORK

/**
 * Pure-Kotlin transition table (data-model.md, FR-012–FR-013).
 * Every status change also updates `updatedAt` (the repository does that);
 * invalid transitions are rejected, never silently accepted.
 *
 * WAITING_NETWORK, WAITING_LIMIT and REFRESHING_LINK are live states:
 * REFRESHING_LINK has been entered since Phase 2.4 (RUNNING →
 * REFRESHING_LINK → RUNNING / FAILED / CANCELLED); WAITING_NETWORK has
 * been entered since Phase 2.11; WAITING_LIMIT has been entered since
 * Phase 3.5 (T044 — a spent queue cap parks RUNNING → WAITING_LIMIT,
 * and the next period resumes WAITING_LIMIT → QUEUED); RETRY_WAIT has
 * been entered since Phase 1 — a dropped connection follows RUNNING →
 * ERROR → RETRY_WAIT → RUNNING. (Gate decision 2026-11-27: the former
 * `dormantStates` set was removed — every member is entered now, so the
 * set described nothing.)
 *
 * B-3 (2026-12-08): the network gate runs BEFORE the RUNNING
 * transition, so a start the network forbids parks pre-RUNNING instead
 * of flashing RUNNING first — QUEUED / PAUSED / RETRY_WAIT →
 * WAITING_NETWORK are the legal pre-RUNNING park edges (the row keeps
 * the wait reason and the policy loop re-drives it when the network
 * allows again). PROBING has no such edge: a second start on a
 * PROBING row is impossible (`startWorker`'s `putIfAbsent` + the
 * `resume()`/`forceStart()` early returns), so no worker ever gates
 * from PROBING.
 *
 * There is deliberately no PROBING → PAUSED row (pausing a download that
 * is not RUNNING is a no-op) and no FAILED → QUEUED/RUNNING row.
 *
 * B21 (build-16 phone verdict): FAILED remains terminal for every
 * automatic flow (recovery, promotion, auto-resume never revive it),
 * but it has exactly one outgoing edge — FAILED → PAUSED, the manual
 * retry hold. A user retry rests the SAME row at PAUSED with its
 * failure state cleared, then the normal resume path starts it by
 * kind, reusing the part file / playlist segment table. The old
 * fresh-enqueue retry downloaded a playlist row's manifest URL as a
 * plain file and duplicated the row. ERROR → PAUSED is the same
 * manual-retry hold for a row stranded in ERROR with no worker.
 *
 * Phase 3.1 (FR-3.1-02, T006/Q2): QUEUED → PAUSED is the "Start later"
 * hold — the row rests PAUSED after the probe and is never auto-promoted
 * (promotion only reads QUEUED rows) until the user starts it. It is the
 * only hold the promotion path cannot reach: a QUEUED "Later" row would
 * be promoted by the next completion or engine restart.
 */
object DownloadStateMachine {

    /** Allowed `from → to` transitions. Anything else is rejected. */
    val allowed: Map<DownloadStatus, Set<DownloadStatus>> = mapOf(
        QUEUED to setOf(PROBING, PAUSED, WAITING_NETWORK, CANCELLED, FAILED),
        PROBING to setOf(RUNNING, FAILED, CANCELLED),
        RUNNING to setOf(
            PAUSED, ERROR, VERIFYING,
            WAITING_NETWORK, WAITING_LIMIT, REFRESHING_LINK,
            FAILED, CANCELLED,
        ),
        PAUSED to setOf(RUNNING, WAITING_NETWORK, CANCELLED, FAILED),
        ERROR to setOf(RETRY_WAIT, PAUSED, FAILED),
        RETRY_WAIT to setOf(RUNNING, WAITING_NETWORK, PAUSED, CANCELLED, FAILED),
        VERIFYING to setOf(PUBLISHING, FAILED, CANCELLED),
        PUBLISHING to setOf(COMPLETED, FAILED, CANCELLED),
        WAITING_NETWORK to setOf(RUNNING, PAUSED, CANCELLED, FAILED),
        // Phase 3.5 (T044, data-model §4): the next period resumes the
        // row to QUEUED (promotion starts it from there); a manual
        // resume may also go straight to RUNNING.
        WAITING_LIMIT to setOf(RUNNING, QUEUED, PAUSED, CANCELLED, FAILED),
        REFRESHING_LINK to setOf(RUNNING, FAILED, CANCELLED),
        COMPLETED to emptySet(),
        FAILED to setOf(PAUSED),
        CANCELLED to emptySet(),
    )

    fun canTransition(from: DownloadStatus, to: DownloadStatus): Boolean =
        allowed[from]?.contains(to) == true

    /**
     * Returns [to] when the transition is legal, `null` otherwise.
     * Callers treat `null` as a bug, never as a silent accept.
     */
    fun transition(from: DownloadStatus, to: DownloadStatus): DownloadStatus? =
        if (canTransition(from, to)) to else null

    fun isTerminal(status: DownloadStatus): Boolean =
        status == COMPLETED || status == FAILED || status == CANCELLED
}
