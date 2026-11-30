# Contract: Phase 2.3 — Crash-Safe State + Recovery

**Feature**: `006-phase-2-3-crash-safe-recovery` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`
| **Data model**: `data-model.md`

This contract is the implementable surface of the phase: the seams the
engine, repository, health gate, and test kit must honour. It extends —
never replaces — the 2.1 delta contract (`contracts/engine-2.1-delta.md`)
and the 2.2 contract (`contracts/dynamic-resplitting.md`).

## §1. Durability ordering (FR-002, research Decision 1)

1. Per segment and in single-stream mode, the order is: bytes written to
   `.part` → `FileChannel.force(false)` → Room commit of
   `downloadedBytes`. The reverse order must not occur for any segment, in
   any mode, on any tier.
2. The Room database runs with `PRAGMA synchronous = FULL`, set in a
   `RoomDatabase.Callback.onOpen` in `DataModule.provideDatabase` on every
   connection open. A commit under this setting survives power loss; the
   previous default (WAL + `NORMAL` on non-low-RAM devices) did not.
3. `SegmentWriter.force()` is the only fsync call site. It takes a
   constructor flag `fsyncEnabled: Boolean = true`; when false it is a
   no-op and the engine still commits — that is the FR-017 no-fsync test
   variant, never shipped (production wiring uses the default).

## §2. Checkpoint triggers (FR-003)

1. Checkpoints fire on: segment completion; throttled periodic flush —
   at most every 3 s (LOW) / 2 s (MID) / 1 s (HIGH) per
   `DeviceProfile.checkpointIntervalMs`, or once 4 MiB have been
   downloaded since the last checkpoint (`CHECKPOINT_BYTES = 4 MiB`),
   whichever comes first; pause; read-error; disk-full write-error
   (checkpoint-first, §5); clip (2.2 steal).
2. Every checkpoint is one batched `checkpointSegments` transaction
   covering all of that download's segments in the call. No database
   write happens per buffer write (8 KiB chunks never touch Room).
3. Live progress is in-memory only (`SegmentHandle.downloadedBytes`,
   supervisor `settledBytes`); the stored record holds checkpointed
   progress.

## §3. Completion atomicity (FR-006, research Decision 11)

1. New repository method:
   `suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long)`.
2. One `withTransaction`: set the segment row (`downloadedBytes`,
   `state = DONE`) and recompute `downloads.downloadedBytes` as the
   segment sum (the `checkpointSegmentsTx` sum rule). The transaction
   body is extracted as an internal function (same pattern as
   `checkpointSegmentsTx` / `splitSegmentTx`) so the rule is
   unit-testable without Room.
3. The engine's segment-completion path calls `completeSegment` instead
   of checkpoint-then-`updateSegment`. STREAM mode has exactly one
   segment row covering the whole file (EngineImpl.kt:512, Phase 1
   shape), so its completion path uses `completeSegment` the same way.

## §4. Checkpoint failure (FR-010, research Decision 10)

1. A `force()` or Room-commit failure at any checkpoint call site is
   caught at the call site. The checkpoint is treated as not having
   happened: the durable offset stays at its previous committed value.
2. The worker stops cleanly with outcome `Paused("CHECKPOINT_FAILED")`
   (segment loop) / `AttemptOutcome.Paused("CHECKPOINT_FAILED")`
   (single-stream), writer closed, status PAUSED with reason
   `CHECKPOINT_FAILED`. It is never a retryable error and never a
   terminal failure.
3. The clip-checkpoint catch (2.2) widens from `IOException` to
   `Exception` (a Room throw is not an `IOException`).

## §5. Disk-full (FR-015, research Decision 9)

1. On a write `IOException` where `isOutOfSpace(e)` is true, the worker
   attempts `checkpointSegment` first (force + commit of the bytes that
   landed before the failing write), then returns
   `Paused("OUT_OF_SPACE")` — in both the segment loop and the
   single-stream loop.
2. If that checkpoint itself throws, §4 governs: durable offset stays at
   its previous value, the download still stops cleanly with
   `OUT_OF_SPACE`.
3. `finalizePause` stays status-only (no checkpoint added there).

## §6. Startup recovery (FR-007, FR-008, FR-013, research Decisions 6–7)

1. `Recovery.reconcile()` returns `RecoveryReport` (data-model.md) and
   covers RUNNING, PAUSED, VERIFYING, PUBLISHING, and RETRY_WAIT rows;
   QUEUED / FAILED / COMPLETED rows are untouched.
2. Per-segment trust rule (unchanged, now applied to PAUSED rows too):
   trusted = `min(downloadedBytes, max(0, partLength - startByte))`
   clamped to segment length; missing `.part` trusts 0 for every segment;
   the download total is recomputed as the sum of trusted offsets.
   Recovery only ever moves offsets down.
3. Orphan publish: a `PENDING_ENTRY` + `publishedUri` is deleted via
   `deletePending`, `publishState` → `NONE`, `publishedUri` → null; a
   complete `.part` returns the row to VERIFYING and its id goes in
   `report.republishIds`; an incomplete `.part` goes to PAUSED.
4. A download killed mid-VERIFYING recovers the same way: durable offsets
   stand, no bytes are re-downloaded, verification re-runs from scratch
   when the download resumes.
5. Validator checks happen at resume time (`reProbeForResume`), not in
   reconcile: validator mismatch → restart from zero with `FILE_CHANGED`;
   200 to a ranged resume → discard partial, restart from zero; 416 →
   re-probe / restart with `OFFSET_REJECTED`, never a loop; no strong
   ETag and no Last-Modified → restart with the reason recorded.
6. Per-download isolation: each row's reconcile runs in its own
   try/catch; a failure is recorded as `RECOVERY_FAILED` in the report,
   the row is left in its pre-reconcile state, and the loop continues.
7. Idempotency: a second `reconcile()` against the same state returns an
   all-`UNCHANGED` report and changes no row. Recovery runs once per
   engine start (`EngineImpl.ready`, single `async`); it never retries
   itself within one start.

## §7. Database health gate (FR-012, research Decisions 4–5)

1. New type in `:core-data`: `DatabaseHealthGate` with
   `suspend fun check(db: NeoDMDatabase): DatabaseHealth`
   (`Healthy` / `Corrupt(reason)` / `CheckTimedOut`).
2. Implementation: `db.openHelper.writableDatabase.query(
   SimpleSQLiteQuery("PRAGMA quick_check"))` on the IO dispatcher under
   `withTimeout(2_000)`; first row `ok` → `Healthy`; any other first row
   (kept, truncated to 200 chars) or empty cursor → `Corrupt`; timeout →
   `CheckTimedOut`; open failure (`SQLiteDatabaseCorruptException`,
   `SQLiteException`, `IllegalStateException`) → `Corrupt`.
3. The gate runs in `EngineImpl.ready` before `reconcile()`. On anything
   but `Healthy`: reconcile is skipped, HealthBus reports `FAILED` with
   reason `DB_CORRUPT` / `DB_CHECK_TIMEOUT`, the engine enters fail-safe
   mode (a flag making `enqueue` / `resume` / `startWorker` / `pause`
   reject immediately with `DB_CORRUPT`), no `.part` file is touched, no
   rebuild is attempted, no row is resurrected.
4. `fallbackToDestructiveMigration` is never added. The corrupt database
   file is never deleted by this phase.

## §8. Recovery reporting (FR-018, research Decision 6)

1. `EngineImpl.ready` emits the `RecoveryReport` (a) as a new
   `DownloadEvent.RecoveryReport(report)` event, (b) as one redacted
   `HealLog.log("core-engine", "RECOVERY_<finding>", "REPORTED", …)`
   entry per finding, (c) as a HealthBus report (OK when clean, DEGRADED
   `RECOVERY_PARTIAL` when any finding needs the user to know; FAILED is
   reserved for the corrupt-database gate, §7).
2. Findings carry download ids and byte counts only — never URLs, tokens,
   or cookies (HealLog redaction is the backstop, not the mechanism).

## §9. Test-only seams (FR-017, research Decisions 2, 13)

1. `EngineImpl(fsyncEnabled: Boolean = true)` — constructor-only, default
   on, never Settings/UI, never flipped in production code.
   `SegmentWriter(fsyncEnabled: Boolean = true)` threaded via the existing
   `writerFactory`. Production wiring (`EngineModule`) uses the default;
   a test asserts it does.
2. `EngineImpl(checkpointBytesThreshold: Long = 4 MiB)` — constructor
   parameter defaulting to the spec value; the SC-007 suppressed run sets
   it to `Long.MAX_VALUE` together with `checkpointIntervalMs =
   Long.MAX_VALUE` on the test `DeviceProfile`.
3. `FaultHooks` gains no new flag in this phase (the existing
   `failPartOpen` / `failDbOpen` / `throwInWorker` hooks cover the chaos
   inputs; the new simulations live in the test kit, §10).

## §10. Simulated power loss (FR-005, research Decision 3)

1. Test-kit only (`EngineTestKit.SimulatedPowerLoss`, no production code,
   no harness scenario): a recording `SegmentWriter` tracks per-segment
   last-forced offsets; `simulatePowerLoss()` zeroes each segment's
   `.part` range `[startByte + forcedOffset, startByte + liveOffset)`.
2. No repository rollback is modelled, and no checkpoint-snapshotting
   wrapper is kept (it recorded snapshots nothing consumed). The variant
   keeps `PRAGMA synchronous = FULL` (T011 sets it on every
   connection), so a FULL commit would not roll back, and a rollback
   would model a WAL+NORMAL configuration the variant does not use
   (analyze re-check). SC-008's expected variant failure comes from the
   byte-zeroing alone (claimed-but-unforced bytes gone). The real-build
   run models no rollback (Decision 1: `FULL` commits survive).
3. After simulation, a fresh engine resumes against the same repository
   and `.part`; re-requested bytes are counted from `RequestLog` Range
   starts and must be ≤ min(checkpoint interval × measured per-segment
   throughput, 4 MiB) + 128 KiB per active segment (the T038 formula, including its one-buffer overshoot slack; per-segment
   throughput is that segment's written bytes at kill time divided by
   the elapsed wall time from enqueue to kill — written, not durable,
   because the durable count trails the live count by the
   uncheckpointed tail being measured), with the final hash
   matching. The no-fsync variant must fail the same test.

## §11. Scope boundary (spec Scope, research Decision 15)

1. NOT built here: Supervisor, startup Doctor beyond §6/§7, crash-loop
   guard + Safe Mode, HealLog screen ("Self-heal activity"), journal
   snapshot, disk-full auto-resume, `WAITING_NETWORK` policy, execution
   ladder, module `start()`-throw handling, crash-×3 restart-storm
   breaking. 2.3 proves its own recovery never loops (§6.7); the
   storm-breaking machinery is Phase 2.12.
2. No new modules, no new dependencies, no schema migration, no
   user-facing UI. No auto-start of crashed RUNNING downloads is built
   (research Decision 8, option B recommended — owner to confirm).
