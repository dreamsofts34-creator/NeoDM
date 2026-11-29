# Implementation Plan: Phase 2.3 — Crash-Safe State + Recovery

**Branch**: `006-phase-2-3-crash-safe-recovery` | **Date**: 2026-11-26 |
**Spec**: `specs/006-phase-2-3-crash-safe-recovery/spec.md`

**Input**: Feature specification from
`specs/006-phase-2-3-crash-safe-recovery/spec.md` — plan.md §2.3 +
architecture.md §2.4, §13, §14.1 + review.md. Builds on Phase 1
(spec 003, durability ordering + validator-safe resume + publish
recovery), Phase 2.1 (spec 004, per-segment durability + checkpoint
numbers), and Phase 2.2 (spec 005, segment table as single source of
truth + split atomicity).

## Summary

Phase 2.3 makes crash-safety — until now a per-worker rule — a verified
property of the whole engine. Most of the machinery already exists
(`SegmentWriter.force()` → `checkpointSegments`, `Recovery.reconcile()`,
validator-safe resume, orphan-publish cleanup); this phase hardens it,
proves it, and closes the gaps reading the code turned up. The headline
gap is a real one: **Room runs WAL + `synchronous = NORMAL` by default
on non-low-RAM devices, so a checkpoint commit survives a process kill
but can roll back on power loss** — the FR-005 one-interval bound does
not hold under the current database configuration. The fix is one PRAGMA
(`synchronous = FULL` on every connection via a `RoomDatabase.Callback`),
priced by SC-007. Around it: atomic segment completion
(`completeSegment` transaction), checkpoint-first disk-full handling,
clean-stop checkpoint failures, a structured `RecoveryReport` on the
existing event/health channel, per-download-isolated idempotent recovery,
a `DatabaseHealthGate` (`PRAGMA quick_check`, 2 s bound) with fail-safe
mode (detect + fail safe only — rebuild is Phase 2.12), and the test-only
no-fsync variant plus a kit-level simulated-power-loss instrument that
prove the ordering rule is load-bearing. No schema migration, no new
dependencies, no user-facing screen. **Verification honesty note:**
the literal `kill -9` / force-stop / swipe-away, `adb reboot`, and true
power-cycle runs stay open on-device rows; the harness equivalents
defined in `research.md` Decision 3 and `quickstart.md` are the gate.

**Assumption carried (owner to confirm):** after recovery, a crashed
RUNNING download rests at PAUSED, resumable by tap/scheduler (spec
option B, research Decision 8) — matching the existing
`Recovery.reconcile()` RUNNING → PAUSED mapping and architecture §13.
No auto-start is built in this phase.

## Technical Context

**Language/Version**: Kotlin 2.4.21, AGP 9.5.3, KSP 2.3.12 (all pinned
in `gradle/libs.versions.toml`; no version changes in this phase)

**Primary Dependencies**: OkHttp 5.4.0, Room 2.8.5, Coroutines/Flow
1.11.0, Hilt 2.60.1, DataStore Preferences 1.3.0 — all unchanged.
**Zero new dependencies** (research Decision 14).

**Storage**: Room v1 (`downloads`, `segments`, `heal_log`) reused as-is,
no migration. Configuration change only: `PRAGMA synchronous = FULL`
via `RoomDatabase.Callback.onOpen` in `DataModule`. New repository
method `completeSegment()` — one `withTransaction` (segment DONE + final
`downloadedBytes` + download total as segment sum), body extracted as an
internal function like `checkpointSegmentsTx` / `splitSegmentTx`. New
`:core-data` type `DatabaseHealthGate` (quick_check + 2 s timeout). No
new columns, no new `DownloadStatus` / `SegmentState` values. New
error-reason codes only: `DB_CORRUPT`, `DB_CHECK_TIMEOUT`,
`CHECKPOINT_FAILED`.

**Testing**: JUnit 4 unit tests (transaction-body rules, gate behaviour,
recovery idempotency, ordering), Room/repository tests against the real
`JvmRoomBridge`-backed database (split/checkpoint serialization,
`synchronous = FULL` callback, corrupt-file handling), engine tests
against the Phase 0.4 fault-injection harness (`:harness`) as the
verification instrument — see `quickstart.md` for the full matrix.
**Delta testing only**: run the suites the tasks name; never re-run
unchanged suites. On-device checks stay open where no phone is available
(literal kill, reboot, power-cycle, LOW-tier bound).

**Target Platform**: Android only, minSdk 29, targetSdk 36, compileSdk
36 (constitution I). No iOS/desktop/web.

**Project Type**: Android native app (modular). Phase 2.3 touches
`:core-data` (FULL pragma callback, `completeSegment`, health gate),
`:core-engine` (`Recovery` report + isolation + PAUSED clamping,
checkpoint-failure and disk-full paths, `fsyncEnabled` / completion
seams, `RecoveryReport` event), `:core-runtime` (no new type — `FaultHooks`
unchanged; `HealthBus`/`HealLog` are the reporting channels), and the
engine test kit + `:harness` usage (simulated power loss lives in the
kit, not the harness — research Decision 3). `:feature-downloads`,
`:app` (except the boundary test + lint), and all other feature modules
are out of scope — no user-facing UI in this phase.

**Performance Goals**: SC-007: with checkpoints enabled, measured
download throughput in the harness stays within 5% of the same download
with checkpoints suppressed, and instrumentation shows zero database
writes outside the FR-003 triggers (no per-buffer writes). The
`synchronous = FULL` cost is inside the enabled run and priced there.

**Constraints**: Checkpoint numbers are carried forward, not re-decided
(LOW 3 s / MID 2 s / HIGH 1 s, + 4 MiB flush, one batched transaction —
spec 004 FR-022). Durability ordering bytes → `force(false)` → Room
commit, never reversed. Room is the single source of truth; no sidecar,
manifest, temp-file, or journal file holding download state (FR-001 —
verified by grep 2026-11-26, re-verified by a task). The honest promise
in user-facing copy only: process-kill = zero re-downloaded bytes;
power-loss = at most one checkpoint interval × active segments; "zero in
every case" must never appear. No Supervisor / Doctor-beyond-recovery /
crash-loop guard / Safe Mode / HealLog screen / journal snapshot /
disk-full auto-resume / `WAITING_NETWORK` / execution ladder (later
phases — spec Scope boundary).

**Scale/Scope**: One file end-to-end at 8 connections on the 64 MiB
harness file for the SC-001/SC-002 runs; corrupt-DB and chaos runs
against the same file. Segment rows per download bounded by
`totalBytes / 1 MiB`. No new modules.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Verdict | How this plan honours it |
|---|---|---|
| I. Android-only, native Kotlin | ✅ Pass | Kotlin + Room + OkHttp + Coroutines; minSdk 29 / targetSdk 36; no new platform, no UI |
| II. Clean-room, 100% own code | ✅ Pass | Zero new dependencies ⇒ zero new license checks; `PRAGMA synchronous = FULL` and `quick_check` are SQLite's own documented pragmas, not copied code; no YouTube/NewPipe/yt-dlp anywhere |
| III. Research first, never guess | ✅ Pass | `research.md` — 15 decisions, each sourced (project code read 2026-11-26, Android SQLite performance docs, SQLite forum/docs, room-flow pattern). The WAL+NORMAL finding, the disk-full gap, and the non-atomic completion are stated as findings, not hidden |
| IV. Preview design is the law | ✅ Pass | No user-facing UI in this phase; no reskin, no new UI library (Compose UI Libraries skill consulted — nothing to apply to) |
| V. Modular architecture | ✅ Pass | Health gate lives in `:core-data` (owns Room); recovery reporting lives in `:core-engine`; engine never touches `openHelper` directly; data never does network; ArchUnit test enforced. New interfaces are the module seams (`completeSegment`, `DatabaseHealthGate.check`, `RecoveryReport`) |
| VI. Engine truth | ✅ Pass | Probe still first; Room single source of truth — the FULL pragma is what makes the committed offset *true* across power loss, not just across process kill; fsync-before-commit unchanged and now proven load-bearing by SC-008; live progress stays in memory; statuses only from the engine (`DB_CORRUPT` / `CHECKPOINT_FAILED` are reported reasons, never invented stages); crash-safe resume bounds as specified |
| VII. Low-end first | ✅ Pass | Checkpoint cadence unchanged per tier (LOW 3 s); FULL fsync is one per batched checkpoint, priced by SC-007; LOW-tier bound stays an open on-device row; no new threads, no per-buffer DB writes |
| VIII. Self-heal from day one | ✅ Pass | Recovery is bounded, idempotent, per-download isolated, and visible (report + HealLog + HealthBus); the gate fails safe and never deletes user data; Supervisor / Safe Mode / journal snapshot stay Phase 2.12 by explicit scope, not by omission — the plan names them as not-built |
| IX. Privacy and Play compliance | ✅ Pass | No new permissions; no secrets; recovery findings carry ids/byte counts only, never URLs (HealLog redaction is the backstop); nothing leaves the device |
| X. Verify before delivery | ✅ Pass | Every SC maps to a unit/Room test, harness run (with server request logs where ranges are claimed), or an explicitly-open on-device check in `quickstart.md`; proof report is the gate; delta testing only |

**Re-check after Phase 1 design**: no new violations introduced. The
two spec qualifications carried into the plan (SC-001/SC-002/SC-005
proven in parts, literal on-device runs OPEN) narrow — not widen —
what is claimed, and the spec itself states them.

## Project Structure

### Documentation (this feature)

```text
specs/006-phase-2-3-crash-safe-recovery/
├── plan.md              # This file (/speckit-plan command output)
├── research.md          # Phase 0 output (/speckit-plan command)
├── data-model.md        # Phase 1 output (/speckit-plan command)
├── quickstart.md        # Phase 1 output (/speckit-plan command)
├── contracts/           # Phase 1 output (/speckit-plan command)
│   └── crash-safe-recovery.md
└── tasks.md             # Phase 2 output (/speckit-tasks command - NOT created by /speckit-plan)
```

### Source Code (repository root)

```text
core-data/src/main/java/com/dreamsofts/neodm/data/
├── DataModule.kt            # EXTEND: RoomDatabase.Callback.onOpen sets
                             #   PRAGMA synchronous = FULL (contract §1.2)
├── DownloadRepository.kt    # EXTEND: completeSegment() + extracted
                             #   completeSegmentTx() (contract §3)
└── DatabaseHealthGate.kt    # NEW: check(db): DatabaseHealth via
                             #   PRAGMA quick_check + 2 s timeout (contract §7)

core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── Recovery.kt              # EXTEND: return RecoveryReport; per-download
                             #   try/catch isolation; clamp PAUSED + RETRY_WAIT
                             #   rows too; findings per download (contract §6)
├── RecoveryReport.kt        # NEW: RecoveryReport + RecoveryFinding +
                             #   RecoveryFindingKind (data-model.md)
├── EngineImpl.kt            # EXTEND: ready runs health gate before
                             #   reconcile + fail-safe flag; checkpoint-failure
                             #   clean stop (§4); disk-full checkpoint-first
                             #   (§5); fsyncEnabled + checkpointBytesThreshold
                             #   constructor seams (§9); completion via
                             #   completeSegment (§3); emit RecoveryReport
                             #   event + HealLog + HealthBus (§8)
├── SegmentWriter.kt         # EXTEND: fsyncEnabled flag; force() no-op
                             #   when false (contract §1.3, §9.1)
└── DownloadEngine.kt        # EXTEND: DownloadEvent.RecoveryReport(report)
└── di/EngineModule.kt       # EXTEND: wire DatabaseHealthGate + Recovery;
                             #   production engine uses fsyncEnabled default

core-engine/src/test/java/com/dreamsofts/neodm/engine/
├── EngineTestKit.kt         # EXTEND: SimulatedPowerLoss helper (recording
                             #   writer forced offsets, contract §10);
                             #   counting-repo wrapper for SC-007 write audit
├── RecoveryTest.kt          # NEW: idempotency (double-run), per-download
                             #   isolation, PAUSED clamping, report contents
├── EngineHarnessTest.kt     # EXTEND: SC-001/SC-002/SC-003/SC-005 chaos
                             #   + SC-008 no-fsync variant tests
└── (checkpoint/disk-full tests) # NEW or EXTEND EngineFaultTest:
                             #   FR-010 checkpoint failure, FR-015 disk-full
                             #   checkpoint-first, SC-007 throughput + writes

core-data/src/test/java/com/dreamsofts/neodm/data/
└── (repository/gate tests)  # EXTEND: completeSegmentTx rules; checkpoint/
                             #   split serialization vs real Room (FR-016);
                             #   DatabaseHealthGate healthy/corrupt/timeout;
                             #   FULL callback executes the PRAGMA

harness/                     # UNCHANGED (no new scenario — simulated power
                             #   loss is kit-level, research Decision 3)
```

**Structure Decision**: No new modules. The durability configuration
lives in `:core-data` (owns Room); the recovery flow lives in
`:core-engine` (owns the engine lifecycle); the proof instrument lives
in the engine test kit (client-side by necessity — the server cannot
discard client-side bytes). The Phase 0 module set is unchanged.

## Implementation Phases (for the Tasks stage — dependency order)

1. **Pure logic + repository first** (`completeSegmentTx` + extracted
   body, `DatabaseHealthGate` pure mapping, `RecoveryReport` types,
   unit tests) — no harness needed; FR-006/FR-012 rules go green before
   any engine code exists.
2. **Database configuration** (`synchronous = FULL` callback in
   `DataModule` + callback test) — the foundation Decision 1 stands on;
   SC-007 later prices it.
3. **Engine hardening** (checkpoint-failure clean stop, disk-full
   checkpoint-first, completion via `completeSegment`, `fsyncEnabled` +
   `checkpointBytesThreshold` seams) — the worker-path changes, each
   with its fault test before the next starts (the 2.1/2.2 per-story
   pattern that works).
4. **Recovery hardening** (`Recovery` report + isolation + PAUSED
   clamping, health gate wired into `ready`, fail-safe mode, report
   emission) — per-story order: US1 (kill = 0 bytes) → US3 (reconcile)
   → US5 (corrupt DB) → US4 (chaos). Each story verified from JUnit
   XMLs before the next starts.
5. **Proof instruments** (kit `SimulatedPowerLoss`, counting-repo
   wrapper, no-fsync variant wiring) — must be green before the SC-002 /
   SC-007 / SC-008 harness tests run.
6. **Verification gate**: full `quickstart.md` matrix (SC-001–SC-008),
   then the proof report. The SC-002 real-build run and the SC-008
   variant run use the same simulated-power-loss test; the variant must
   fail it.

## Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| `synchronous = FULL` costs more than the SC-007 5% bar | Low–Medium (one fsync per batched checkpoint at 1–3 s cadence is cheap, but unmeasured on this stack) | SC-007 measures it explicitly with FULL in the enabled run; if it fails, the proof reports the measured cost and the trade-off goes to the owner — never silently absorbed or reverted without a decision |
| Bundled test driver rejects `PRAGMA synchronous = FULL` via `execSQL` | Low | Implement verifies first; fallback is a recording-fake callback test + the gap recorded in the proof (research Decision 1 verification note) |
| `quick_check` exceeds 2 s on a large real database | Low (tables are tiny; `heal_log` capped at 500 rows) | Bound is measured in SC-006 with a realistic row count and re-set from the measurement if needed; timeout fails safe, never hangs startup |
| Simulated power loss zeroes bytes the real OS would have kept | Certain by design (worst case) | Correct direction for a bound: the test asserts ≤ 1 interval under the worst case; the literal power-cycle stays an open on-device row |
| Checkpoint-failure catch hides a real bug (e.g. a programming error in the transaction body) | Low | Catch is at the call site for `force()`/commit failures only in effect; the failure is reported with `CHECKPOINT_FAILED` + HealLog, so it is visible, not swallowed; unit tests assert the stop, not silence |
| Recovery double-run test flakes on wall-clock `updatedAt` | Low | Report comparison ignores `updatedAt`/timestamps; byte-identical assertion covers segment tables only |
| `completeSegment` changes the completion gate timing (DONE now commits with the offset) | Low | Completion gate reads Room the same way; existing 2.1/2.2 completion tests are the regression net and run as delta suites |
| Fail-safe flag blocks legitimate reads (UI shows nothing) | Low | Flag gates only mutating engine entry points (`enqueue`/`resume`/`startWorker`/`pause`); observation flows are untouched; test asserts the flag's exact surface |
| No-fsync seam leaks into production | Low | Constructor-only flag, never Settings/UI; `EngineModule` uses the default; a test asserts the production wiring (research Decision 2) |

## Complexity Tracking

> No constitution violations to justify. No new modules, no new
> dependencies, no schema migration, no user-facing screens. The
> SC-001/SC-002/SC-005 two-part proofs (harness equivalent proven,
> literal on-device run OPEN) are written into the plan,
> `quickstart.md`, and the spec itself (SC qualifications), so there is
> no remaining spec deviation; they narrow — not widen — what is
> claimed. The `synchronous = FULL` change is a configuration fix for a
> real gap the research found (research Decision 1), not a spec
> deviation: it is what makes FR-005 true as written.
