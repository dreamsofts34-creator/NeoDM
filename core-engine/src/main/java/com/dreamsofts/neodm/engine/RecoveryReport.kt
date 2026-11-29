package com.dreamsofts.neodm.engine

/**
 * Structured startup-recovery report (Phase 2.3, contract §6/§8,
 * data-model.md, research Decision 6). Returned by
 * [Recovery.reconcile()] — the old `List<Long>` republish return moves
 * inside the report as [RecoveryReport.republishIds].
 *
 * Findings carry download ids and byte counts only, never URLs, tokens,
 * or cookies (HealLog redaction is the backstop, not the mechanism).
 */
data class RecoveryReport(
    /** One entry per download touched by the reconcile. */
    val perDownload: List<RecoveryFinding>,
    /** VERIFYING ids whose `.part` is complete and must re-publish. */
    val republishIds: List<Long>,
    /**
     * Always false from `reconcile()` itself (the health gate runs before
     * it); present so a caller holding a report never has to guess whether
     * the database was checked.
     */
    val corruptDatabase: Boolean,
    /** Rows examined (RUNNING + PAUSED + VERIFYING + PUBLISHING + RETRY_WAIT). */
    val downloadsChecked: Int,
    /** Rows where any clamp / cleanup / status change landed. */
    val downloadsRepaired: Int,
    /** `nowMs()` at reconcile start. */
    val ranAtMs: Long,
)

data class RecoveryFinding(
    val downloadId: Long,
    val finding: RecoveryFindingKind,
    /** Durable bytes given up by clamping (0 when nothing was clamped). */
    val bytesDiscarded: Long,
    /** Trusted total the download resumes from. */
    val bytesResumedFrom: Long,
    /** Machine-readable code for [RecoveryFindingKind.RECOVERY_FAILED] (never a URL). */
    val reason: String? = null,
)

enum class RecoveryFindingKind {
    KILLED_RUNNING,
    PART_MISSING,
    PART_TRUNCATED,
    PART_LONGER_THAN_CLAIMED,
    /**
     * Reconcile found the offsets intact; the validator check is deferred
     * to resume-time re-probe — recovery never re-probes.
     */
    VALIDATOR_MISMATCH_PENDING,
    ORPHAN_PUBLISH_CLEANED,
    REPUBLISH_QUEUED,
    RECOVERY_FAILED,
    UNCHANGED,
}

/** Findings that need the user to know: data was discarded, an orphan publish was cleaned up, or recovery itself failed. Routine crash leftovers (`KILLED_RUNNING`, `REPUBLISH_QUEUED`, `PART_LONGER_THAN_CLAIMED`, `VALIDATOR_MISMATCH_PENDING`) do not. */
internal fun RecoveryFindingKind.needsUserNotice(): Boolean = this == RecoveryFindingKind.RECOVERY_FAILED ||
    this == RecoveryFindingKind.PART_MISSING ||
    this == RecoveryFindingKind.PART_TRUNCATED ||
    this == RecoveryFindingKind.ORPHAN_PUBLISH_CLEANED

/**
 * Phase 2.7 (FR-705/T044): the Doctor's decision for a row that crashed
 * in VERIFYING/PUBLISHING with a recorded pending MediaStore entry (a
 * publish orphan). The Doctor itself runs the resolution in 2.12; this
 * enum + [resolvePublishOrphan] define the states now, so 2.12 wires a
 * policy, not an invention.
 */
enum class PublishOrphanResolution {
    /**
     * The `.part` is intact (trusted length reaches `totalBytes`):
     * delete the stale pending entry and re-publish from the part.
     */
    REPUBLISH,

    /**
     * The `.part` is damaged (shorter than `totalBytes`): delete the
     * stale pending entry and rest the row to re-download (PAUSED).
     */
    DELETE,
}

/**
 * Pure decision for a publish orphan (Phase 2.7, T044): given a row and
 * whether its `.part` is complete, decide the resolution — or null when
 * the row is not an orphan at all. A row is an orphan only when it
 * crashed in VERIFYING/PUBLISHING with a pending entry recorded (a
 * PENDING_ENTRY on any other status is not a publish orphan — no
 * publish was in flight — and is left alone).
 * `partComplete` means the trusted `.part` length reaches `totalBytes`;
 * an unknown total (`totalBytes == null`) is never complete — a size the
 * engine never learned cannot be trusted intact.
 *
 * Exactly-once invariant: the caller deletes the pending entry and
 * clears `publishState` + `publishedUri` in the same write that changes
 * the row's status, so a second `reconcile()` finds no pending entry,
 * [resolvePublishOrphan] returns null, and no second delete or second
 * publish can come out of it.
 */
fun resolvePublishOrphan(
    row: com.dreamsofts.neodm.data.DownloadEntity,
    partComplete: Boolean,
): PublishOrphanResolution? {
    if (row.status != com.dreamsofts.neodm.data.DownloadStatus.VERIFYING &&
        row.status != com.dreamsofts.neodm.data.DownloadStatus.PUBLISHING
    ) {
        return null
    }
    if (row.publishState != com.dreamsofts.neodm.data.PublishState.PENDING_ENTRY ||
        row.publishedUri == null
    ) {
        return null
    }
    return if (partComplete) PublishOrphanResolution.REPUBLISH else PublishOrphanResolution.DELETE
}
