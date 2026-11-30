# Phase 2.3 — Data Model

**Feature**: `006-phase-2-3-crash-safe-recovery` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

## Decision: Room v1 reused as-is — no migration, one configuration change

No table changes, no new columns, no migration (spec Assumptions,
research Decision 14). The Phase 1 schema already carries everything
2.3 needs. The one database change is a **configuration** change, not a
schema change: `PRAGMA synchronous = FULL` on every connection
(research Decision 1), set in a `RoomDatabase.Callback.onOpen` in
`DataModule.provideDatabase`. It is recorded here because it changes
what a committed checkpoint *means* (durable across power loss, not
just across process kill), and every later phase inherits it.

## Entities (existing, usage changes only)

### `downloads` (unchanged schema)

| Field | 2.3 usage |
|---|---|
| `downloadedBytes` | **Sum of all segments' `downloadedBytes`** (unchanged rule). Now also the value the power-loss bound is stated against: after Decision 1 (`synchronous = FULL`), a committed value survives power loss; before it, only process kill. Recovery only ever moves this value *down* (clamp to trusted), never up. |
| `status` | RUNNING rows with no live worker are crash leftovers → PAUSED by reconcile (unchanged). VERIFYING/PUBLISHING rows go through the publish-recovery rule (unchanged). New in 2.3: PAUSED and RETRY_WAIT rows are also clamped by reconcile (research Decision 7's extension — a paused download whose `.part` was deleted/truncated while the app was dead must not keep over-claiming offsets in Room; the resume path already clamped live, now the stored record is clamped too). QUEUED / FAILED / COMPLETED rows are untouched by reconcile. |
| `errorReason` | Machine-readable code only, as Phase 1. New codes in 2.3: `DB_CORRUPT`, `DB_CHECK_TIMEOUT` (fail-safe mode rejections, FR-012), `CHECKPOINT_FAILED` (FR-010 clean stop). Existing `OUT_OF_SPACE` is now also the reason on the checkpoint-first disk-full path (FR-015). `FILE_CHANGED` / `OFFSET_REJECTED` cover the validator paths (unchanged). |
| `etag` / `etagWeak` / `lastModified` | Validators, unchanged. Recovery does not re-probe; the resume-time `reProbeForResume` compares them (unchanged rule, now exercised through recovery by test). |
| `publishState` / `publishedUri` | Orphan `PENDING_ENTRY` cleanup on reconcile (unchanged). |
| `totalBytes` | `null` (unknown/chunked) ⇒ STREAM mode; checkpointing and recovery apply identically (FR-011). |

### `segments` (unchanged schema — the single source of truth, FR-001)

| Field | 2.3 usage |
|---|---|
| `downloadedBytes` | Per-segment durable offset, committed only after `force()` (FR-002). New in 2.3: under `synchronous = FULL` it is also durable across power loss, which is what makes the FR-005 one-interval bound true as stated. Recovery clamps it down to the trusted value (`min(downloadedBytes, max(0, partLength - startByte))`, clamped to segment length); a missing `.part` clamps it to 0. |
| `state` | Unchanged values. New in 2.3: the DONE transition commits atomically with the final `downloadedBytes` in one transaction (`completeSegment`, research Decision 11) — checkpoint-then-mark-DONE as two writes is removed from the engine. |

### `heal_log` (unchanged schema)

Recovery findings are written here by `EngineImpl.ready` via the
existing `HealLog` (one entry per finding, redacted — ids and byte
counts only, never URLs). Best-effort only: when the database is corrupt
the sink is dead and `HealLog.log` drops the write safely; the HealthBus
report is the record that survives (research Decision 5).

## New in-memory types (no Room tables)

### `RecoveryReport` (`:core-engine`, new file `RecoveryReport.kt`)

Returned by `Recovery.reconcile()` (replaces the `List<Long>` republish
return — republish ids move inside the report).

| Field | Type | Notes |
|---|---|---|
| `perDownload` | `List<RecoveryFinding>` | One entry per download touched; see below. |
| `republishIds` | `List<Long>` | VERIFYING ids whose `.part` is complete and must re-publish (the old return value). |
| `corruptDatabase` | `Boolean` | Always false from `reconcile()` itself (the gate runs before it); present so a caller holding a report never has to guess whether the DB was checked. |
| `downloadsChecked` | `Int` | Rows examined (RUNNING + PAUSED + VERIFYING + PUBLISHING + RETRY_WAIT). |
| `downloadsRepaired` | `Int` | Rows where any clamp / cleanup / status change landed. |
| `ranAtMs` | `Long` | `nowMs()` at reconcile start. |

### `RecoveryFinding`

| Field | Type | Notes |
|---|---|---|
| `downloadId` | `Long` | |
| `finding` | `RecoveryFindingKind` | `KILLED_RUNNING`, `PART_MISSING`, `PART_TRUNCATED`, `PART_LONGER_THAN_CLAIMED`, `VALIDATOR_MISMATCH_PENDING`, `ORPHAN_PUBLISH_CLEANED`, `REPUBLISH_QUEUED`, `RECOVERY_FAILED`, `UNCHANGED`. `VALIDATOR_MISMATCH_PENDING` means reconcile found the offsets intact and the validator check is deferred to resume-time re-probe (recovery never re-probes). |
| `bytesDiscarded` | `Long` | Durable bytes given up by clamping (0 when nothing was clamped). |
| `bytesResumedFrom` | `Long` | Trusted total the download resumes from. |
| `reason` | `String?` | Machine-readable code for `RECOVERY_FAILED` (the exception's class/simple reason, never a URL). |

### `DatabaseHealth` (`:core-data`, new file `DatabaseHealthGate.kt`)

| Variant | Notes |
|---|---|
| `Healthy` | `PRAGMA quick_check` returned `ok` within the bound. |
| `Corrupt(reason: String)` | Open failure or `quick_check` returned a non-`ok` row (first row kept, truncated to 200 chars) or an empty cursor. |
| `CheckTimedOut` | The 2 s `withTimeout` fired; treated as failed, never retried. |

### `DownloadEvent.RecoveryReport` (`:core-engine`, extends `DownloadEvent`)

| Field | Type | Notes |
|---|---|---|
| `report` | `RecoveryReport` | Emitted once per engine start from `ready`. Carries no `downloadId` of its own; consumers must not treat it as a download state change. |

## Invariants (enforced by construction + tests, not by DB constraints)

1. **Durable offset ⇒ forced bytes**: `segments.downloadedBytes` is
   only ever committed after `FileChannel.force(false)` on the `.part`
   (FR-002), and only ever committed inside a `synchronous = FULL`
   transaction (Decision 1) — so a committed offset survives power loss.
2. **Recovery only distrusts**: reconcile never increases a
   `downloadedBytes` value; it only clamps down to the trusted value.
3. **Completion is atomic**: a segment is DONE iff its final
   `downloadedBytes` committed in the same transaction (Decision 11).
4. **Checkpoint/split serialization**: a checkpoint transaction sees the
   segment table before or after a split transaction, never a mixture
   (Decision 12) — guaranteed by SQLite writer serialization, proven by
   test against real Room.
5. **No state outside Room**: no sidecar/manifest/journal file holds
   download state (FR-001). The only files are the `.part` data file and
   the Room database (+ its WAL). The "starting marker" crash-loop file
   of architecture §13.5 is Phase 2.12, not this phase — it is a
   crash-loop marker, not download state, and must never be confused
   with one.
6. **Fail-safe never writes**: when the health gate reports corrupt, no
   reconcile, no clamp, no `.part` delete/truncate, and no row is
   resurrected (FR-012, option A).
7. **Idempotent recovery**: running `reconcile()` twice changes nothing
   the second time (all-`UNCHANGED` report, byte-identical tables).
