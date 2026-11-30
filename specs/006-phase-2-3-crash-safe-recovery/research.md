# Phase 2.3 — Research

**Feature**: `006-phase-2-3-crash-safe-recovery` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md`

All decisions below are sourced: either from the project's own docs/code
(verified by reading them on 2026-11-26) or from the cited external source.
Nothing here is guessed. Where the spec as written needs a verification
compromise, or where reading the code turned up a gap between what the
spec assumes already exists and what actually exists, the finding is
stated plainly instead of papered over (Decisions 1, 3, 6, 7, 9, 10).

## What already exists (verified by reading the code, 2026-11-26)

Most of 2.3's machinery was built in Phases 1–2.2 and only needs
hardening, proof, and the missing pieces named below — this phase is
not a rewrite:

- **Durability ordering** — `SegmentWriter.force()` (`FileChannel.force(false)`)
  then `repository.checkpointSegments(...)` in `EngineImpl.checkpointSegment`
  / `checkpoint` (both KDoc'd "fsync first, then the Room batched checkpoint
  commit — never the reverse"). Checkpoint triggers: tier cadence
  (`DeviceProfile.checkpointIntervalMs`: LOW 3000 / MID 2000 / HIGH 1000 ms)
  or `CHECKPOINT_BYTES = 4 MiB` (`EngineImpl.kt:2157`), in `streamIntoSegment`
  and the single-stream loop. Segment completion checkpoints, then marks the
  segment DONE in a separate `updateSegment` call (see Decision 11).
- **Recovery** — `Recovery.reconcile()` (`core-engine/.../Recovery.kt`):
  RUNNING rows → PAUSED, per-segment trust rule
  `min(downloadedBytes, max(0, partLength - startByte))` clamped to segment
  length, missing `.part` trusts 0, orphan `PENDING_ENTRY` publish deleted,
  complete VERIFYING/PUBLISHING rows return to VERIFYING for re-publish
  (their ids are returned so `EngineImpl.ready` re-starts them), incomplete
  ones → PAUSED. `EngineImpl.ready` runs it once per engine start on the IO
  dispatcher and reports Health OK / DEGRADED (`RECOVERY_FAILED`).
- **Validator-safe resume** — `reProbeForResume` (ETag / Last-Modified
  compare, mismatch → restart, no validators → restart), 200-to-ranged
  → discard segment + re-probe, 416 handled; `trustedSegmentBytes` at
  worker launch clamps the live offset to what the `.part` actually holds.
- **Disk-full detection** — `isOutOfSpace` (ENOSPC / "No space left on
  device") → `Paused("OUT_OF_SPACE")`; `SpacePreflight` preflight check.
- **Health channel** — `HealthBus` (`HealthReport`, never throws) +
  `HealLog` (redacted, ring-buffer 500 rows via `HealLogDao`, writes never
  throw, null sink drops writes). `DownloadEvent` has `StateChanged` /
  `Progress` / `Completed` / `Failed` — no recovery event yet.
- **Test instruments** — `EngineTestKit` (in-memory repository shared
  across engine instances, recording writer, `healthEvents`), the T039
  engine-restart pattern (`ResumeHarnessTest.kt:207`, pause + rollback to a
  pre-pause snapshot, fresh `EngineImpl` against the same repository and
  `.part`), `FaultHooks` (debug-only: `failPartOpen`, `failDbOpen`,
  `throwInWorker`, `failSplitAfterVictimShorten`, `failCheckpointAtClip`),
  harness `RequestLog` (per-request Range log — the byte-counting
  instrument), harness scenarios `slow`, `slow-range`, `dropped-connection`,
  `reset-connection`, `truncated-body`.
- **No sidecar state file exists.** Grep over `core-engine/src/main`,
  `core-data/src/main`, `app/src/main` (2026-11-26) finds only the `.part`
  data file and Room references; the only "manifest" mentions are KDoc
  stating there is no sidecar. The Implement stage re-runs this grep as a
  task (FR-001 audit).

## Decision 1 — The power-loss bound has a hole the spec does not name: Room WAL + `synchronous = NORMAL` does not fsync per commit

- **Finding**: `DataModule.provideDatabase` builds Room with no journal-mode
  or synchronous setting. Android's SQLite performance guidance states:
  "Room enables WAL by default on devices that aren't low-RAM devices"
  and "when you enable WAL through the framework, Android applies the
  device's default WAL synchronous mode, which is `NORMAL` in AOSP for
  Android 9 and higher" (developer.android.com, "Best practices for SQLite
  performance"). In WAL + NORMAL, "SQLite does not call `fsync()` after
  writing the commit record to the WAL file… a committed transaction will
  survive a process crash, [but] might be rolled back after an OS crash or
  power loss" (sqlite.work, "SQLite WAL Mode Durability"; same conclusion
  in the SQLite forum thread on `synchronous=FULL` + WAL fsync). The SQLite
  docs' own wording, quoted in that thread: "Writers sync the WAL on every
  transaction commit if PRAGMA synchronous is set to FULL but omit this
  sync if PRAGMA synchronous is set to NORMAL."
- **Consequence for 2.3**: the `.part` bytes are `force()`d, but the Room
  commit that claims them is *not* fsynced under the current default. A
  process kill is still safe (the OS page cache survives it — SC-001 is
  unaffected), but a power loss can roll the last checkpoint commit(s)
  back to the previous checkpoint. The re-download then is not "at most
  one checkpoint interval" but up to *two* (the lost commit's interval +
  the work since it). The spec's FR-005 bound, as written, does not hold
  under the current database configuration — this is the single most
  important finding of this plan, and the Implement stage must fix the
  configuration, not restate the bound.
- **Decision**: set `PRAGMA synchronous = FULL` on every Room connection
  via a `RoomDatabase.Callback.onOpen` in `DataModule.provideDatabase`
  (`db.execSQL("PRAGMA synchronous = FULL")` on the `SupportSQLiteDatabase`
  passed to `onOpen`; `synchronous` is a per-connection setting, not
  persisted in the file, so `onOpen` — which runs every time the database
  opens — is the correct place; the Android docs' own example sets it at
  open time). `FULL` under WAL fsyncs the WAL on every commit, which is
  exactly the durability the checkpoint promise needs. Cost: one fsync
  per checkpoint transaction (batched, 1–3 s cadence + segment completion)
  — measured by SC-007, not assumed; if SC-007 fails, the fallback is
  *not* to silently keep NORMAL but to surface the measured cost and
  revisit the bound with the owner.
- **Alternatives considered**: (a) Keep NORMAL and widen the FR-005 bound
  to two intervals — rejected: it weakens the owner's stated promise to
  cover a configuration default, and the fix (one PRAGMA) is cheaper than
  the promise. (b) `PRAGMA wal_checkpoint(TRUNCATE)` after each commit —
  rejected: heavier than a commit fsync and still not the documented
  durability primitive. (c) Setting journal mode to TRUNCATE explicitly —
  rejected: loses WAL's concurrent-read benefit and Room already resolves
  the mode itself (TRUNCATE on low-RAM devices, where the rollback-journal
  default synchronous is already FULL — so FULL is already the behaviour
  there; the PRAGMA only unifies the non-low-RAM path).
- **Verification note**: the JVM test Room (`JvmRoomBridge`, bundled
  SQLite driver) runs TRUNCATE journal mode by design ("WAL is never
  enabled"), so JVM tests cannot observe the WAL+NORMAL behaviour — the
  FULL setting must be asserted by (i) a unit test that the callback
  executes the PRAGMA (recording `SupportSQLiteDatabase`), and (ii) the
  harness SC-002 test, whose simulated power loss (Decision 3) zeroes
  every byte written since the last `force()`. The Implement stage verifies the bundled
  driver accepts `PRAGMA synchronous = FULL` via `execSQL`; if it does
  not, the callback test uses a recording fake and the gap is recorded in
  the proof, not silently skipped.

## Decision 2 — The no-fsync variant (FR-017) does not exist yet; it is a constructor seam, same pattern as 2.2

- **Finding**: grep for `noFsync|fsyncEnabled|disableForce|forceEnabled`
  across the repo (2026-11-26) finds nothing — no variant exists. The
  ordering rule is currently provable only by the recording-writer test
  (`ResumeTest`, "fsync happens before the room checkpoint commit"), which
  proves order, not that the order matters.
- **Decision**: add `fsyncEnabled: Boolean = true` to `EngineImpl`'s
  constructor (default on, same seam pattern as 2.2's `resplittingEnabled`
  and Phase 1's injectable stall-watchdog threshold), threaded to
  `SegmentWriter` via the existing `writerFactory: (File) -> SegmentWriter`
  (`EngineImpl.kt:143`: `writerFactory` defaults to `SegmentWriter(it)` —
  the factory lambda closes over the flag). `SegmentWriter` gains the flag
  and `force()` becomes a no-op when it is false; `checkpointSegment` /
  `checkpoint` still call `force()` then commit, so the variant exercises
  the exact commit-without-force path. The flag is constructor-only: never
  read from Settings/DataStore, never exposed in UI, never flipped in
  production code — `EngineModule` constructs the engine with the default.
  A test asserts the production wiring uses the default (`fsyncEnabled`
  true) so the variant can never leak into a shipped build by accident.
- **Alternatives considered**: (a) A `FaultHooks` flag — rejected for the
  same reason as 2.2 Decision 11: `FaultHooks` injects failures, this
  disables a durability primitive; conflating them would let a fault hook
  silently change engine behaviour. (b) A build-type check
  (`BuildConfig.DEBUG`) — rejected: the variant must run in the same test
  JVM as the real build, and production code must not branch on build
  type for engine behaviour. (c) A `SegmentWriter` subclass in tests that
  overrides `force()` to no-op — workable and already half-available
  (`SegmentWriter` methods are `open` "so tests can record the
  force-before-commit ordering with a subclass"), but a subclass proves
  only the test double, not the production code path; the constructor flag
  keeps one production path with a switch, which is what SC-008 needs to
  compare ("same engine with `force()` disabled").

## Decision 3 — Simulated power loss is a kit-level simulation, not a harness scenario

- **Finding**: the harness has no power-loss hook (its scenarios are
  server-side: slow/drop/reset/truncate). A server cannot discard bytes
  the client already wrote to disk, and a process kill cannot prove the
  power-loss bound (the OS page cache survives it — spec Clarifications).
  The spec defines simulated power loss as "discard every byte written
  since the last `force()` for each segment" — that is a *client-side*
  operation on the `.part` file only. There is no database-side
  operation: the variant keeps `PRAGMA synchronous = FULL`, so a FULL
  commit would not roll back, and a rollback would model a WAL+NORMAL
  configuration the variant does not use (analyze re-check).
- **Decision**: implement `SimulatedPowerLoss` as a test-only helper in
  `EngineTestKit` (not a harness scenario, not production code):
  1. A recording `SegmentWriter` subclass (the `open` methods already
     support this) tracks, per segment, the last forced offset
     (`forcedOffset[segmentIndex]`) and the live offset at kill time.
  2. `simulatePowerLoss()` runs after the engine is stopped: for each
     segment it zeroes the `.part` range
     `[startByte + forcedOffset, startByte + liveOffset)` — bytes the disk
     may never have received — and truncates nothing else (other segments
     and other downloads are untouched; a file-length truncate would be
     wrong because segments share one `.part` file and a later segment's
     forced bytes sit past an earlier segment's unforced tail).
  3. Database side: none. No repository rollback is modelled, and no
     checkpoint-snapshotting wrapper is kept (it recorded snapshots
     nothing consumed). The variant keeps FULL (Decision 1), so its
     commits survive by construction; the variant fails SC-008 from the
     byte-zeroing alone (claimed-but-unforced bytes gone). This is what
     makes SC-002 a proof of the force-before-commit ordering, not of
     the simulation: the real build passes with the unforced tail inside
     the bound, the variant fails on the unforced bytes alone.
  4. The fresh engine then resumes against the same repository and
     `.part`; the test asserts re-requested bytes (from `RequestLog`,
     counting Range starts) are ≤ min(checkpoint interval × measured
     per-segment throughput, 4 MiB) + 128 KiB one-buffer slack per active segment — per-segment
     throughput is that segment's written bytes at kill time divided by
     the elapsed wall time from enqueue to kill (test's own clock +
     the kit's live write offsets; written, not durable — the durable
     count trails the live count by the uncheckpointed tail being
     measured) — and the final hash matches.
- **Alternatives considered**: (a) A harness `power-loss` scenario —
  rejected: the server cannot reach into the client's file or DB, so the
  scenario could only *pretend* (e.g. serve a truncated file), which
  proves nothing about durability ordering. (b) Truncating the `.part`
  to the max forced offset — rejected: wrong for multi-segment files
  (see (2)). (c) Deleting the WAL file to simulate rollback — rejected:
  the JVM test Room runs TRUNCATE (no WAL file exists); the byte-zeroing
  in (2) is the portable model — it discards exactly the bytes the disk
  may never have received, deterministically, with no database-side
  operation (a rollback would model a WAL+NORMAL configuration the
  variant does not use).
- **Known limitation (stated, not hidden)**: the simulation zeroes bytes
  the OS *may* have flushed anyway — real power loss is probabilistic
  about unforced bytes (the page cache often survives a reboot, which is
  why "at most one interval" is a bound, not an exact figure). The test
  asserts the bound under the worst case (all unforced bytes gone), which
  is the correct direction for a bound. The literal power-cycle /
  `adb reboot` run stays an open on-device row (spec SC-002
  qualification).

## Decision 4 — The integrity-check bound is 2 seconds, measured, with fail-safe on timeout

- **Finding**: the spec leaves the `PRAGMA quick_check` time bound open
  ("suggested: a short answer (e.g. '2 seconds') — to be set by the plan
  team with measured evidence or confirmed by the owner"). No project
  source gives a number. External sources give the mechanism but no
  usable bound: `quick_check` "is like `integrity_check` except that it
  does not verify UNIQUE and NOT NULL constraints and does not verify
  that index content matches table content. By skipping [those],
  `quick_check` is able to run much faster than `integrity_check`"
  (SQLite PRAGMA docs, via the search result quoting them); a clean run
  returns a single row `ok`, problems return descriptive rows.
- **Decision**: **2 seconds**, enforced with `withTimeout(2_000)` on the
  IO dispatcher (the `ready` block already runs on `ioDispatcher`), and
  measured in the Implement stage: the SC-006 test records the actual
  `quick_check` duration against a real Room database populated with a
  realistic row count (hundreds of downloads × segments), and the proof
  reports it. Rationale for 2 s as the starting value: the database is
  tiny (three tables; `downloads` + `segments` + `heal_log` capped at 500
  rows; even a heavy user has low-thousands of rows), `quick_check` is a
  linear page scan, and startup latency budget is dominated by other work
  — 2 s is far above any plausible healthy duration and far below a
  user-visible hang. On timeout the check is treated as *failed*
  (fail-safe, FR-012), never retried, and startup continues in the
  fail-safe mode — a timeout must never block app start.
- **Mechanism**: `db.openHelper.writableDatabase.query(SimpleSQLiteQuery("PRAGMA quick_check"))`
  — the `RoomDatabase.openHelper` + `SimpleSQLiteQuery` pattern is the
  documented Room escape hatch for raw pragmas (used by the room-flow
  library's `integrityCheck()` in exactly this shape:
  `openHelper.readableDatabase.query(SimpleSQLiteQuery("PRAGMA integrity_check"))`).
  Use the *writable* database (the check must see the same connection
  state the engine will write on) and read only the first row: `ok` →
  healthy; any other first row → corrupt; empty cursor → corrupt.
  `quick_check`, not full `integrity_check`: the skipped UNIQUE/NOT-NULL/
  index checks are ones Room's own schema validation and the repository's
  `DownloadValidation` already cover at write time, and speed is the
  point of the bound.
- **Alternatives considered**: (a) No timeout (run to completion) —
  rejected: a corrupt database can make SQLite scan pathological paths;
  startup must never hang on a diagnostic. (b) `integrity_check` —
  rejected: slower for no benefit here (see above); the full check stays
  available to the Phase 2.12 Doctor if it ever wants a deeper pass.
  (c) A shorter bound (500 ms) — rejected: no evidence it is needed, and
  a false "corrupt" verdict on a slow low-end device would be worse than
  a 2 s wait (it discards the user's whole download list from view).

## Decision 5 — Corrupt-database handling is a gate in `:core-data`, run before reconcile, with a fail-safe engine mode

- **Finding**: no corruption detection exists in main code today. Grep
  for `quick_check|PRAGMA|corrupt` in `src/main` (2026-11-26) finds only
  doc mentions. What happens today on a corrupt DB: `EngineImpl.ready`
  calls `recovery.reconcile()`, the first Room access throws, `ready`
  catches it, reports Health DEGRADED `RECOVERY_FAILED`, and logs a
  HealLog entry — but then `enqueue`/`resume` proceed to call the
  repository and throw, downloads are shown from whatever the (broken)
  database returns, and nothing records *which* failure happened or
  protects the `.part` files. That is not FR-012.
- **Decision**: new `DatabaseHealthGate` in `:core-data` (the module that
  owns Room; `:core-engine` must not reach into `openHelper` itself —
  constitution V):
  - `sealed interface DatabaseHealth { object Healthy; data class Corrupt(val reason: String); object CheckTimedOut }`
  - `suspend fun check(db: NeoDMDatabase): DatabaseHealth` — runs the
    Decision-4 `quick_check` with the 2 s timeout; maps open failure
    (`SQLiteDatabaseCorruptException`, `SQLiteException`,
    `IllegalStateException` on first access) to `Corrupt`.
  - `EngineImpl.ready` (or the `EngineModule` wiring that constructs the
    engine — Implement chooses, but the order is fixed) runs
    `gate.check(db)` **before** `recovery.reconcile()`; on anything but
    `Healthy`, reconcile is skipped entirely, HealthBus reports
    `Health.FAILED` with reason `DB_CORRUPT` / `DB_CHECK_TIMEOUT`, and
    the engine enters fail-safe mode: a `databaseHealthy: Boolean` flag
    (constructor-injected, default true in tests) makes `enqueue`,
    `resume`, `startWorker`, and `pause` reject immediately with reason
    `DB_CORRUPT` instead of touching Room, while read-only observation
    (`observeAll`) is left to whatever Room returns — the UI must never
    be shown progress the damaged database cannot prove, and the
    fail-safe flag is the enforcement point, not a UI convention.
  - No `.part` file is touched on this path (no delete, no truncate, no
    clamp — clamping would write to a database that cannot be trusted),
    no rebuild is attempted (spec option A), no row is resurrected.
  - Reporting: HealthBus is the channel for the corrupt verdict, because
    HealLog's sink is Room-backed — writing the corruption to the corrupt
    database would throw (silently swallowed by `HealLog.log`'s
    try/catch, so it would vanish). HealLog gets a best-effort write
    anyway (it no-ops safely when the sink is dead); the HealthBus report
    is the durable record in-memory.
- **Alternatives considered**: (a) `fallbackToDestructiveMigration` —
  rejected outright: it deletes the user's database on schema mismatch
  and would destroy download state; never add it. (b) Deleting the corrupt
  database file and starting fresh — rejected: same data destruction,
  plus it would orphan every `.part` file and violate FR-012's "no
  `.part` deletion" rule in spirit. (c) Putting the gate in `:app` —
  rejected: the engine starts in `:core-engine`/`EngineModule`; the gate
  belongs with the database it checks. (d) Rebuilding from a `.part`
  scan — impossible under FR-001 (spec Clarifications: the source URL
  survives nowhere outside Room) and assigned to Phase 2.12's journal
  snapshot; not built here.

## Decision 6 — Recovery reporting: a structured `RecoveryReport`, not a log line

- **Finding**: FR-018 requires recovery outcomes to be visible — what
  was found, resumed, re-downloaded, discarded, and why — through the
  engine's existing event/health channel. Today there is no such report:
  `reconcile()` returns only `List<Long>` (republish ids); `ready`
  reports Health OK or DEGRADED on exception, nothing per download.
- **Decision**: `Recovery.reconcile()` returns a `RecoveryReport`
  (new data class in `:core-engine`):
  - `perDownload: List<RecoveryFinding>` — one entry per download
    touched, with `downloadId`, `finding` enum
    (`KILLED_RUNNING`, `PART_MISSING`, `PART_TRUNCATED`,
    `PART_LONGER_THAN_CLAIMED`, `VALIDATOR_MISMATCH_PENDING`,
    `ORPHAN_PUBLISH_CLEANED`, `REPUBLISH_QUEUED`, `UNCHANGED`), and
    `bytesDiscarded` / `bytesResumedFrom` where applicable.
  - `corruptDatabase: Boolean`, `downloadsChecked: Int`,
    `downloadsRepaired: Int`, `ranAtMs: Long`.
  - `EngineImpl.ready` emits the report three ways, all through existing
    channels (no new channel, no new screen): (1) a new
    `DownloadEvent.RecoveryReport(report)` event on the engine's event
    flow (per-download events stay per-download; the report is emitted
    once, with `downloadId = -1` sentinel or on a dedicated flow —
    Implement chooses, but the event must not be mistaken for a download
    state change); (2) one `HealLog.log("core-engine", "RECOVERY_…",
    "REPORTED", …)` entry per finding (redacted — findings carry ids and
    byte counts, never URLs); (3) HealthBus OK with reason `null` when
    the report is clean, DEGRADED with reason `RECOVERY_PARTIAL` when any
    finding is a failure the user must know about (corrupt DB is FAILED,
    Decision 5). The "Self-heal activity" screen that will surface this
    history is Phase 2.12; 2.3 only emits the events it will read.
- **Alternatives considered**: (a) Logging only — rejected: a log line is
  not an event the UI or a later phase can observe; FR-018 says "event/
  health channel". (b) A new `RecoveryEvent` flow separate from
  `DownloadEvent` — acceptable, but reuses less; the decision leaves the
  exact carrier to Implement with the constraint that it must be one of
  the two existing channels. (c) Writing findings to `heal_log` only —
  rejected: `heal_log` is Room-backed and therefore unavailable exactly
  when the database is corrupt (Decision 5).

## Decision 7 — Recovery is per-download isolated and idempotent by construction; prove it with a double-run test

- **Finding**: `Recovery.reconcile()` today loops rows with no per-row
  error isolation: one row throwing (e.g. a segment row that fails
  validation inside `checkpointSegments`) aborts the whole reconcile —
  `ready` catches, reports DEGRADED, and every later row is left
  unreconciled. That violates FR-013 ("a fault in one download's state
  never blocks … another's durable progress") and FR-015's sibling rule.
  The clamp itself is idempotent (it only ever moves offsets *down* to
  the trusted value, and re-running it on already-clamped rows changes
  nothing), and RUNNING→PAUSED is a one-way transition, so the *math* is
  idempotent but the *loop* is not isolated.
- **Decision**: wrap each download's reconcile in its own try/catch
  inside `Recovery.reconcile()`; a per-download failure is recorded in
  the `RecoveryReport` as `finding = RECOVERY_FAILED` with the reason,
  the row is left in its pre-reconcile state (no partial clamp — the
  clamp's own `checkpointSegments` is one transaction, so a failure
  inside it already rolls back), and the loop continues. Run-once
  semantics: `EngineImpl.ready` is a single `async` started once per
  engine instance (already the case); FR-013's "once per engine start"
  is satisfied by construction, and the proof is a test, not a flag:
  calling `reconcile()` twice against the same repository asserts the
  second run returns an all-`UNCHANGED` report and changes no row
  (byte-identical segment tables before/after run 2). No "recovery ran"
  marker row is added to Room — a marker would itself be state that
  could disagree with the tables it guards.
- **Alternatives considered**: (a) A `recoveryCompletedAt` marker in
  Room — rejected: new state, new failure modes, and the marker answers
  a question nobody asks (recovery is cheap and idempotent; re-running
  it is harmless). (b) Letting one row's failure abort the run and
  relying on the next engine start — rejected: violates FR-013
  directly.

## Decision 8 — The auto-start open question: recommend B (rest at PAUSED), carried as an assumption to confirm

- **Finding**: the spec leaves open whether a crashed RUNNING download
  auto-starts on reopen or rests at PAUSED. The code already answers it
  one way: `Recovery.reconcile()` maps RUNNING → PAUSED, and
  `EngineImpl.ready` auto-starts only the VERIFYING republish ids, never
  RUNNING leftovers. Architecture §13.3 maps "RUNNING without a worker"
  to PAUSED/QUEUED, and US1 scenario 2 says killing the app "never
  silently resumes" a paused download.
- **Decision**: recommend **option B — rest at PAUSED, resumable by tap
  or scheduler**. Rationale: it matches the existing code and the
  architecture mapping (changing it would be a behaviour change, not a
  hardening), it respects "never silently resumes" (auto-starting a
  large download on metered data or low battery after a crash is exactly
  the kind of silent cost the owner has repeatedly rejected), and
  auto-start policy belongs with the scheduler / execution ladder
  (Phases 2.8 / 3). This phase builds nothing auto-start; the plan
  records B as an assumption in `plan.md` and the tasks carry a
  confirm-with-owner item. If the owner picks A or C later, it is a
  small, isolated change (one branch in `ready` + the scheduler hook),
  not a redesign — the recovery machinery is identical either way.
- **Alternatives considered**: (A) auto-start on reopen — rejected for
  this phase for the reasons above (and it would need the Wi-Fi/metered
  and battery gates that do not exist yet). (C) auto-start only on
  unmetered Wi-Fi — rejected: same missing gates, plus a policy decision
  that belongs to the scheduler phase.

## Decision 9 — The disk-full write path does not checkpoint first today; fix the write-error path, not `finalizePause`

- **Finding**: FR-015 requires "checkpoint its durable state first and
  only then stop … with a clear 'disk full' reason". Reading
  `streamIntoSegment` (2026-11-26): the *read*-error path checkpoints
  before returning (`checkpointSegment(...)` then `ioFailureSegment`),
  but the *write*-error path returns `Paused("OUT_OF_SPACE")` immediately
  with no checkpoint (`EngineImpl.kt:1380`), and the single-stream loop
  has the same shape (`:1759`). `finalizePause` only flips the status to
  PAUSED — it never checkpoints. So today a disk-full mid-write loses up
  to one checkpoint interval of *already-written* bytes from the durable
  record (they sit in the `.part`, unclaimed), and resume re-downloads
  them. The bytes are not lost from disk, but the durable offset lags —
  exactly the gap FR-015 exists to close.
- **Decision**: in both loops' write-error catch, on `isOutOfSpace(e)`:
  attempt `checkpointSegment(writer, row, segment.id, downloaded)` first
  (force + commit of the bytes that *did* land before the failing write),
  then return `Paused("OUT_OF_SPACE")`. If that checkpoint itself throws
  (the disk is full — `force()` or the Room commit can fail), FR-010
  governs: the checkpoint is treated as not having happened, the durable
  offset stays at its previous value, and the download still stops cleanly
  with `OUT_OF_SPACE` (Decision 10's failure path). Do **not** add a
  checkpoint to `finalizePause`: pause is a status transition used by
  paths that already checkpointed (worker pause path checkpoints in the
  loop before returning `Paused()`), and a checkpoint inside finalization
  would write to Room from a `NonCancellable` context on paths where the
  writer may already be closed.
- **Alternatives considered**: (a) Checkpoint in `finalizePause` for all
  pauses — rejected (see above: wrong layer, writer lifecycle).
  (b) Leave the gap, relying on the next periodic checkpoint — rejected:
  the periodic checkpoint may be up to 3 s away on LOW-tier, and the
  write error *is* the moment the disk filled; FR-015 is explicit.

## Decision 10 — A failed checkpoint is a clean stop with a reason, never a crash or a retry loop

- **Finding**: `checkpointSegment` throws straight through today — the
  periodic checkpoint call in `streamIntoSegment` (`:1393`) is not in a
  try/catch, so a Room failure (or a `force()` IOException) during a
  periodic checkpoint propagates out of the worker as an unclassified
  exception. FR-010 requires the opposite: the checkpoint is treated as
  not having happened, the durable offset stays at its previous value,
  the download stops cleanly with a clear reason, resume re-downloads at
  most one interval more.
- **Decision**: wrap every `checkpointSegment` / `checkpoint` call site in
  the two streaming loops (periodic, completion, pause, error-path, and
  the clip checkpoint — which already catches `IOException` only) so a
  throw is caught at the call site; on failure the worker stops with
  outcome `Paused("CHECKPOINT_FAILED")` (segment loop) /
  `AttemptOutcome.Paused("CHECKPOINT_FAILED")` (single-stream), after
  closing the writer. The in-memory handle keeps its live offset (so
  progress reporting stays truthful about what was *attempted*), but the
  durable offset in Room is untouched — the next resume re-probes and
  continues from the last committed offset, re-downloading at most one
  interval more. The failure is reported via `StateChanged(PAUSED,
  "CHECKPOINT_FAILED")` + HealLog, never as a retryable error (retrying
  a failed checkpoint inside the same run would loop on a full or broken
  disk). The clip-checkpoint catch widens from `IOException` to
  `Exception` for the same reason (a Room throw is not an `IOException`).
- **Alternatives considered**: (a) Retry the checkpoint with backoff —
  rejected: a checkpoint fails because the disk or DB is broken; retrying
  inside the worker burns the same failure and delays the clean stop.
  (b) Treat a failed checkpoint as terminal FAILED — rejected: the
  download is resumable from its last good offset; FAILED would discard
  that. (c) Ignore the failure and keep downloading — rejected: every
  further byte would be un-checkpointed, silently widening the power-loss
  window without bound.

## Decision 11 — Segment completion stays atomic by moving the DONE mark into the checkpoint transaction

- **Finding**: FR-006 requires the segment DONE state and its final
  `downloadedBytes` to commit in a single Room transaction. Today they
  do not: `streamIntoSegment` checkpoints the final offset, then calls
  `repository.updateSegment(current.copy(downloadedBytes = downloaded,
  state = SegmentState.DONE))` as a separate write (`EngineImpl.kt:1439`).
  A kill between the two leaves the segment at its full offset but not
  DONE — which the completion gate (`all DONE + total == totalBytes`)
  treats as incomplete, so the download would re-run the segment's final
  range check and re-mark it; not corruption, but not the atomicity
  FR-006 states, and a kill at exactly that window is the edge case the
  spec calls out.
- **Decision**: add `Repository.completeSegment(downloadId, segmentId,
  downloadedBytes, now)` — one `withTransaction` that sets the segment
  row (`downloadedBytes`, `state = DONE`) and recomputes the download
  total as the segment sum (the `checkpointSegmentsTx` sum rule, reused
  — the transaction body is extracted the same way, unit-testable without
  Room). The engine's completion path calls it instead of
  checkpoint-then-update. The single-stream completion path (final fsync
  + checkpoint before verify+publish) gets the same treatment for its
  segment row where one exists. No schema change.
- **Alternatives considered**: (a) Leave the two writes — rejected:
  FR-006 is explicit and the window, though small, is exactly the
  kill-at-completion edge case. (b) Mark DONE first, then checkpoint —
  rejected: that is the forbidden reverse order (claim before durable).

## Decision 12 — Checkpoint-during-split (FR-016) holds by Room transaction serialization; prove it against real Room

- **Finding**: a checkpoint that fires while a 2.2 re-split is in flight
  must record the table before or after the split, never a mixture.
  Both operations are single `db.withTransaction` calls
  (`checkpointSegmentsTx`, `splitSegmentTx`) on the same database, and
  SQLite serializes writers — a checkpoint transaction sees either the
  pre-split or the post-split table, never a half-split one. The design
  already holds; what is missing is the proof.
- **Decision**: prove it with a concurrency test against **real Room**
  (the `JvmRoomBridge`-backed database in `:core-data` tests, not the
  `InMemoryRepository` — the in-memory fake has no transactions, so it
  cannot prove serialization). The test drives `checkpointSegments` and
  `splitSegment` concurrently from two threads with a start latch over
  many iterations and asserts `validateSplitTable` (coverage, no overlap,
  no gap) after every iteration. No production code change is needed for
  FR-016 beyond Decision 11's transaction discipline; if the test ever
  fails, the fix is a single-writer serialization in the repository, not
  in the engine.
- **Alternatives considered**: (a) A per-download `Mutex` in the engine
  around checkpoint + split — rejected: cargo-cult synchronization (the
  2.2 research Decision 4 reasoning applies — the supervisor is already
  the single actor for splits, and the checkpoint path is the only other
  writer; SQLite is the serializer). (b) Proving it against the fake —
  rejected: proves nothing about the real store.

## Decision 13 — SC-007 measurement: throughput vs a checkpoint-suppressed run, plus a write-count assertion

- **Finding**: SC-007 has two halves: (i) throughput with checkpoints
  enabled stays within 5% of the same download with checkpoints disabled;
  (ii) zero database writes outside the FR-003 triggers. There is no
  "checkpoints disabled" seam today.
- **Decision**: (i) the suppressed run sets the test engine's
  `DeviceProfile.checkpointIntervalMs = Long.MAX_VALUE` and a
  `CHECKPOINT_BYTES`-equivalent override of `Long.MAX_VALUE` via a
  constructor parameter (`checkpointBytesThreshold: Long = 4 MiB`,
  defaulting to the spec value — a testability seam, same family as the
  stall threshold), so only segment-completion checkpoints fire (one per
  segment — negligible and identical in both runs, so the comparison is
  fair). Both runs use the same 64 MiB harness file and connection count;
  the 5% bar is on measured wall time, recorded in the proof. The
  `synchronous = FULL` change (Decision 1) is *included* in the enabled
  run — SC-007 is the measurement that prices it; if FULL costs more
  than 5%, the proof says so and the bound/interval trade-off goes back
  to the owner rather than being silently absorbed. (ii) A counting
  repository wrapper in the kit records every `checkpointSegments` /
  `updateSegment` call with its trigger (periodic / completion / pause /
  error / clip); the test asserts no call occurs outside those triggers
  — in particular, no call per 8 KiB buffer write. The counter lives in
  the test kit, never in production.
- **Alternatives considered**: (a) A `checkpointsEnabled = false` flag
  that skips even completion checkpoints — rejected: a run with no
  completion checkpoint can never finish (the completion gate reads
  Room), so it is not "the same download". (b) Measuring throughput only
  — rejected: SC-007's second half (zero off-trigger writes) is the
  part that guards flash wear and the "no DB write per buffer" rule.

## Decision 14 — Zero new dependencies; no schema migration; no user-facing UI

- **Decision**: No new dependency (Room 2.8.5, OkHttp 5.4.0, coroutines
  1.11.0 already pinned; `PRAGMA quick_check` needs only
  `androidx.sqlite.db.SimpleSQLiteQuery`, already on the classpath via
  Room). No Room schema change: `completeSegment` reuses `segments` rows
  and existing `SegmentState` values; `DatabaseHealthGate` reads the
  existing database; `RecoveryReport` is an in-memory data class. No
  migration, no new columns. No user-facing screen: FR-018 is satisfied
  by the event/health channel (Decision 6); the "Self-heal activity"
  screen is Phase 2.12. The Compose UI Libraries skill was consulted:
  it governs user-facing UI, and this phase ships no user-facing screen,
  so no library component is used here — the skill's library-first rule
  is satisfied by non-use, and the debug screen gains no new control.
  UI/UX Pro Max governs design quality (no UI in this phase — nothing to
  govern); Hallmark is the pre-delivery inspection gate (sloplint +
  Floor checklist each round — applies to the debug screen only if it is
  touched; it is not).
- **Rationale**: Spec Assumptions ("zero new dependencies unless the plan
  justifies one", carried from 2.1) and constitution II (license check has
  nothing new to clear).
- **Alternatives considered**: A new `RECOVERY_FAILED` segment state —
  rejected: recovery failure is a download-level report, not a durable
  segment state, and would add a state-machine transition for nothing
  (same reasoning as 2.2 Decision 13).

## Decision 15 — What this phase does NOT change (scope guard)

- **Decision**: Unchanged: `SegmentPlanner.plan()` initial split rule;
  `ConnectionPolicy` caps; probe behaviour; per-segment retry policy
  (max 5 attempts/episode, backoff, never-retry taxonomy); stall
  watchdog (20 s production); the 128-connection path; `runSingleStream`
  resume/re-probe rules (only its checkpoint-failure handling changes,
  Decision 10); verify+publish (single pass, untouched — only the
  completion atomicity of its input, Decision 11); the `WAITING_NETWORK`
  state machine (Phase 2.11); the execution ladder (Phase 2.8);
  Supervisor / crash-loop guard / Safe Mode / journal snapshot /
  disk-full auto-resume (Phase 2.12). The `start()`-throw and crash-×3
  chaos scenarios from the feature description stay Phase 2.12; what
  2.3 proves is that its own recovery never loops (FR-013, Decision 7).
- **Rationale**: The spec's scope boundary is explicit; every other
  behaviour is a regression risk if touched. Delta testing (owner rule)
  follows the same boundary: only the suites the tasks name run.

## Open items (not hidden, to be closed by the Implement / Analyze stages)

1. **Auto-start after recovery (option B recommended, Decision 8)** —
   owner to confirm; if he picks A or C, it is a small change in `ready`,
   not a redesign.
2. **`quick_check` measured duration (Decision 4)** — recorded in the
   proof; if a realistic database takes > 2 s, the bound is re-set from
   the measurement, not from the guess.
3. **SC-007 measured cost of `synchronous = FULL` (Decisions 1, 13)** —
   recorded in the proof; if it exceeds the 5% bar, the trade-off goes
   back to the owner.
4. **SC-001 / SC-002 / SC-005 literal on-device runs** — `kill -9`,
   force-stop, swipe-away, `adb reboot`, true power-cycle stay open
   on-device rows (spec qualifications); the harness equivalents defined
   here are the gate.
5. **Bundled-driver `PRAGMA synchronous = FULL` acceptance (Decision 1)**
   — Implement verifies `execSQL` accepts it under `JvmRoomBridge`; if
   not, the callback test uses a recording fake and the proof records it.

## Sources

- Project code read 2026-11-26: `core-engine/.../EngineImpl.kt`
  (checkpoint paths `:1390`, `:1551`, `:1764`, `:1822`, write-error paths
  `:1380`/`:1759`, `ready` `:336`, `finalizePause` `:2028`,
  `CHECKPOINT_BYTES` `:2157`, `writerFactory` `:143`),
  `Recovery.kt`, `SegmentWriter.kt`, `DownloadEngine.kt`,
  `core-data/.../DownloadRepository.kt` (`checkpointSegmentsTx`,
  `splitSegmentTx`), `NeoDMDatabase.kt`, `DataModule.kt`
  (no journal/synchronous setting), `core-runtime/.../FaultHooks.kt`,
  `HealthBus.kt`, `HealLog.kt`, `DeviceProfile.kt`,
  `core-engine/.../di/EngineModule.kt`,
  `core-data/src/test/.../JvmRoomBridge.kt` (TRUNCATE journal mode),
  `core-engine/src/test/.../ResumeHarnessTest.kt` (T039 pattern),
  `EngineTestKit.kt`; docs `architecture.md` §2.4, §13, §14.1,
  `plan.md` §2.3, §2.12.
- Android Developers, "Best practices for SQLite performance"
  (developer.android.com/topic/performance/sqlite-performance-best-practices):
  Room enables WAL by default on non-low-RAM devices; WAL synchronous
  mode is `NORMAL` in AOSP for Android 9+; `FULL` fsyncs every commit.
- SQLite forum, "Switching pragma synchronous to upgrade durability"
  (sqlite.org/forum/forumpost/d1a6bc7c4c): a single `FULL` transaction
  fsyncs the WAL, making prior transactions durable across power failure.
- sqlite.work, "SQLite WAL Mode Durability: Process vs OS Crashes":
  WAL + NORMAL survives process crash, may roll back on OS crash/power
  loss; the commit record may sit in the OS buffer cache.
- SQLite PRAGMA docs (quoted in search results): `quick_check` skips
  UNIQUE/NOT-NULL/index-content verification and is "much faster than
  `integrity_check`"; clean run returns one `ok` row.
- room-flow `Maintenance.kt` (DeepWiki): `openHelper.readableDatabase.query(
  SimpleSQLiteQuery("PRAGMA integrity_check"))` — the Room raw-pragma
  pattern Decision 4 follows.
