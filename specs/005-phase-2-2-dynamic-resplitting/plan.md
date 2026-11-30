# Implementation Plan: Phase 2.2 — Dynamic Re-splitting (Work Stealing)

**Branch**: `005-phase-2-2-dynamic-resplitting` | **Date**: 2026-11-26 |
**Spec**: `specs/005-phase-2-2-dynamic-resplitting/spec.md`

**Input**: Feature specification from
`specs/005-phase-2-2-dynamic-resplitting/spec.md` — plan.md §2.2 +
architecture.md §2.2, §2.4 + review.md. Builds on Phase 2.1 (spec 004,
proven in its `proof.md`: 228 tests green, real 128-connection download).

## Summary

Give the proven Phase 2.1 parallel engine work-stealing without
redesigning it. A finished worker no longer idles: the supervisor
steals half of the largest remaining segment — including half of a
still-running slow worker's segment — and hands the second half to the
free worker. Three pure planner functions (`SegmentPlanner` in
`:core-engine`) decide the split; the victim stops itself exactly at
the split point via a volatile clip on its existing segment handle
(the single-writer rule — no external actor ever rewrites a running
worker's range); the split is recorded in one Room transaction before
the thief starts, so a crash at any point leaves a self-consistent
segment table. The supervisor's fixed `awaitAll` fan-out becomes a
completion-driven loop over an outcome `Channel`, because the worker
set is dynamic. New segments get a fresh index (`max+1`, never
renumber — live handles are keyed by index). The verification
instrument is the fault-injection harness with one new scenario,
`slow-range`, which throttles exactly one segment's connection by
exact Range-start matching. The cap is measured engine-side as the
peak live-worker count recorded in-process (the harness connections
log is cumulative and cannot prove live concurrency), and progress
events are extended to carry the live segment count and per-segment
ranges so re-splits are observable in progress reporting (FR-012).
**Verification honesty note:** SC-005's
literal "killed mid-split" cannot be timed deterministically
in-process — it is proven in two parts (Room-level
transaction-atomicity fault test + pause-after-split resume test),
with the true OS kill as an
explicitly open on-device row (research Decision 12); the spec
itself now carries this qualification, so the proof must record
SC-005a + SC-005b as proven and the literal kill as OPEN.

## Technical Context

**Language/Version**: Kotlin 2.4.21, AGP 9.5.3, KSP 2.3.12 (all pinned
in `gradle/libs.versions.toml`; no version changes in this phase)

**Primary Dependencies**: OkHttp 5.4.0, Room 2.8.5, Coroutines/Flow
1.11.0 (`Channel` + `select`/`onAwait` are already on the classpath),
Hilt 2.60.1, DataStore Preferences 1.3.0 — all unchanged. **Zero new
dependencies** (research Decision 13).

**Storage**: Room v1 (`downloads`, `segments`, `heal_log`) reused
as-is, no migration. New repository method `splitSegment()` — one
`withTransaction`: re-validate victim row, shorten it, insert the
stolen half, recompute the download total as the segment sum. No new
columns, no new `SegmentState` values. The transaction body carries a
test-only fault hook (after the victim shorten, before the insert)
so a mid-transaction failure is provable against the real Room
database (T006a).

**Testing**: JUnit 4 unit tests (pure split functions + randomized
planner simulation asserting the coverage invariant after every split),
Room/repository tests for `splitSegment` (abort + sum rules + a
Room-level mid-transaction fault test), engine
tests against the Phase 0.4 fault-injection harness (`:harness`, now
with the `slow-range` scenario) as the verification instrument — see
`quickstart.md` for the full matrix. **Delta testing only**: run the
suites the tasks name; never re-run unchanged suites. On-device checks
stay open where no phone is available (true process-kill mid-split,
LOW-tier cap with stealing).

**Target Platform**: Android only, minSdk 29, targetSdk 36, compileSdk
36 (constitution I). No iOS/desktop/web.

**Project Type**: Android native app (modular). Phase 2.2 touches
`:core-engine` (planner split functions, supervisor steal loop, victim
clip, `resplittingEnabled` test seam), `:core-data`
(`splitSegment` transaction), `:harness` (`slow-range` scenario +
registry). `:feature-downloads`, `:app`, and all other feature modules
are out of scope — no user-facing UI in this phase.

**Performance Goals**: SC-001: slow-connection harness scenario
finishes in at most 70% of the single-split baseline time (measured,
not claimed in advance); hash matches in both runs. Steals add no
threads (a steal reuses a freed worker slot) and no per-buffer DB
writes (the split is one transaction per steal; checkpoints unchanged).

**Constraints**: No variance-adaptive chunking / tail-racing / NIA
adaptive intelligence (later work, must be A/B-measured first — spec
Assumptions); no per-host learned limits (2.6); no speed limiter (2.5);
no browser/extractor/torrent/MCP; no user-facing toggle for
re-splitting (always active when range mode + free connection +
splittable segment coincide — spec Assumptions); STREAM mode never
re-splits (FR-009); worker count never exceeds the per-file cap
(FR-006) — by construction, one worker per freed slot, and measured
engine-side as the peak live-worker count (the harness connections
log is cumulative, not live concurrency).

**Scale/Scope**: One file end-to-end at 4 connections on the 64 MiB
harness file for SC-001; randomized simulation over sizes, connection
counts, and slow-worker patterns for SC-003. Segment rows per download
are bounded by `totalBytes / 1 MiB` (each split creates two ≥1 MiB
halves). No new modules.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Verdict | How this plan honours it |
|---|---|---|
| I. Android-only, native Kotlin | ✅ Pass | Kotlin + Room + OkHttp + Coroutines; minSdk 29 / targetSdk 36; no new platform, no UI |
| II. Clean-room, 100% own code | ✅ Pass | Zero new dependencies ⇒ zero new license checks; split logic is our own code; aria2/Motrix/SwiftDL cited as prior-art confirmation of the rule only, nothing copied; no YouTube/NewPipe/yt-dlp anywhere |
| III. Research first, never guess | ✅ Pass | `research.md` — 14 decisions, each sourced (project code read 2026-11-26, Motrix/SwiftDL public docs, kotlinx.coroutines API docs). The SC-005 finding is stated as a finding, not hidden |
| IV. Preview design is the law | ✅ Pass | No user-facing UI in this phase; no reskin, no new UI library |
| V. Modular architecture | ✅ Pass | Split decision pure in `:core-engine`; split record in `:core-data` (repository transaction); scenario in `:harness`; engine never imports UI; data never does network; ArchUnit test enforced. New interfaces are the module seams (`splitSegment`, planner functions) |
| VI. Engine truth | ✅ Pass | Probe still first; Room single source of truth — the split exists only once recorded in Room; fsync-before-commit per segment unchanged (victim checkpoints at the clip before reporting Split — and still reports Split if that checkpoint fails, with the T020a relaunch covering the gap); live progress stays in memory (supervisor `settledBytes` accumulator); progress events carry the live segment count and per-segment ranges (FR-012); statuses only from the engine; crash-safe resume bounds as specified (constitution VI / architecture §2.4: process-kill zero re-download, power-loss at most one checkpoint interval of 1–2 s or a few MB per active segment — asserted by T031/T006a, not cited from a non-existent Phase 2.3 design) |
| VII. Low-end first | ✅ Pass | Stealing never raises the per-file cap for the tier; no new threads (freed slots only); one Room transaction per steal, never per buffer write; LOW-tier cap check stays an open on-device row |
| VIII. Self-heal from day one | ✅ Pass | No new self-heal surface in 2.2; a failed split record relaunches the original segment from its durable offset (bounded, data-safe recovery inside the engine); worker failures report via existing HealthBus/HealLog |
| IX. Privacy and Play compliance | ✅ Pass | No new permissions; no secrets; no new data collection; nothing leaves the device |
| X. Verify before delivery | ✅ Pass | Every SC maps to a unit/simulation test, harness run (with server request logs where ranges are claimed), or an explicitly-open on-device check in `quickstart.md`; proof report is the gate; delta testing only |

**Re-check after Phase 1 design**: no new violations introduced. The
SC-005 two-part proof (research Decision 12) is a verification-design
correction forced by the untestability of kill-timing in-process, not a
constitution violation; it narrows — not widens — what is claimed, and
the spec itself now states the qualification (SC-005).

## Project Structure

### Documentation (this feature)

```text
specs/005-phase-2-2-dynamic-resplitting/
├── plan.md              # This file (/speckit-plan command output)
├── research.md          # Phase 0 output (/speckit-plan command)
├── data-model.md        # Phase 1 output (/speckit-plan command)
├── quickstart.md        # Phase 1 output (/speckit-plan command)
├── contracts/           # Phase 1 output (/speckit-plan command)
│   └── dynamic-resplitting.md
└── tasks.md             # Phase 2 output (/speckit-tasks command - NOT created by /speckit-plan)
```

### Source Code (repository root)

```text
core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── SegmentPlanner.kt        # EXTEND: splitFirstHalfBytes(), pickVictim(), validateSplitTable()
├── EngineImpl.kt            # EXTEND: victim clip on SegmentHandle, Split outcome,
                             #   completion-driven runSegmentWorkers (outcome Channel),
                             #   trySteal(), settledBytes accumulator,
                             #   peakLiveWorkers counter (SC-004 measurement),
                             #   resplittingEnabled test seam (default true)
└── DownloadEngine.kt        # EXTEND: DownloadEvent.Progress gains segmentCount +
                             #   segmentRanges (FR-012 observability)

core-engine/src/test/java/com/dreamsofts/neodm/engine/
├── SegmentPlannerTest.kt    # EXTEND: split unit tests + randomized split simulation (SC-003)
└── EngineHarnessTest.kt     # EXTEND: slow-range SC-001/SC-002/SC-004/SC-005b/SC-006 tests
                             #   (plus a fault-hook SC-005a test near EngineFaultTest)

core-data/src/main/java/com/dreamsofts/neodm/data/
├── DownloadRepository.kt    # EXTEND: splitSegment() + extracted splitSegmentTx() (testable w/o Room)
└── SegmentDao.kt            # EXTEND ONLY IF NEEDED: maxSegmentIndex query (no migration either way)

core-data/src/test/java/com/dreamsofts/neodm/data/
└── (repository tests)       # EXTEND: splitSegmentTx abort + sum rules (same pattern as T003)

harness/src/main/kotlin/com/dreamsofts/neodm/harness/
├── scenarios/FaultScenarios.kt  # EXTEND: slowRange() scenario (throttle by exact Range start)
└── ScenarioRegistry.kt          # EXTEND: register "slow-range"
```

**Structure Decision**: No new modules. The split decision lives in
`:core-engine` (architecture §2.2 assigns the planner there); the
split record lives in `:core-data` (the module that owns persistence);
the proof scenario lives in `:harness` in its existing shape. The
Phase 0 module set is unchanged.

## Implementation Phases (for the Tasks stage — dependency order)

1. **Pure logic first** (`splitFirstHalfBytes`, `pickVictim`,
   `validateSplitTable`, unit + randomized simulation tests) — no
   Android, no harness needed; SC-003 goes green before any worker
   code exists. The simulation models the engine's steal sequence
   abstractly (completion → pick → clip → record → thief) over an
   in-memory table.
2. **Persistence seam** (`splitSegment` + extracted `splitSegmentTx` +
   repository tests) — proves the abort rule (DONE victim → no-op)
   and the sum rule before the engine depends on it.
3. **Harness proof instrument** (`slow-range` scenario + registry +
   harness tests) — must be green before engine harness tests run.
   Contract: throttle iff parsed Range start == `slowStart` query
   param; `slowRate` query param, default 4 MiB/s.
4. **Engine steal loop** (victim clip in `streamIntoSegment` + `Split`
   outcome, completion-driven `runSegmentWorkers` with the outcome
   Channel, `trySteal`, `settledBytes`, `resplittingEnabled` seam) —
   the core change. Per-story order: US1 (steal from a finished
   worker's largest remaining segment) → US2 (steal from a running
   slow worker — the clip) → US3 (guards: cap, atomicity, crash
   recovery). Each story verified from JUnit XMLs before the next
   starts (the 2.1 pattern that works).
5. **Verification gate**: full `quickstart.md` matrix (SC-001–SC-006),
   then the proof report. The SC-001 baseline runs with
   `resplittingEnabled = false` on the same scenario/file; both times
   are recorded and the ratio asserted ≤ 0.70.

## Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| Victim writes past the split point (overlap) | Low if clip is per-chunk (research Decision 3) | Single-writer clip: bound computed from the volatile clip in the same iteration as the write; simulation + harness range-log assertion (no range fetched twice) catches any violation |
| Victim completes between pick and record | Certain to occur occasionally (racy by nature) | Room re-validation aborts the split (no changes); supervisor re-picks once; test covers it by construction (completions during steals happen naturally in SC-001 runs) |
| Split record fails mid-transaction (DB error) | Low | Room transaction atomicity (all-or-nothing) + supervisor relaunches the original segment from its durable offset; Room-level fault-hook test SC-005a (T006a) proves the table is unchanged and the supervisor relaunch test (T032) proves the download completes |
| Victim left RUNNING after a successful split (checkpoint at clip did not land) | Low | Supervisor relaunches a worker for the original (shortened) segment as well as the thief (T020a, tested by T020b); without it the victim's first half would have no worker |
| Thief's range also throttled (no speedup measurable) | Certain if throttle is by window | Throttle is by *exact* Range-start equality (`slow-range`, research Decision 9); thieves' ranges start at the split point, never at `slowStart`; test asserts the slow segment's initial request is the only throttled one via the request log |
| SC-001 70% bar missed on localhost (fast rate differs from the ~15 MB/s estimate) | Medium | `slowRate` is a query parameter, not code — Implement measures the fast rate first and adjusts it so the slow connection is genuinely ~1/4 speed; the bar is on the measured ratio, and the adjustment is recorded in the proof |
| Channel-based supervisor deadlocks (worker sends outcome, nobody receives) | Low | `Channel.UNLIMITED` (a finishing worker never blocks); supervisor loop is the single receiver and runs until no worker is live; pause/cancel close the loop via the existing supervisor-job cancellation + `finalizePause`/`finalizeCancel` |
| Progress dips at a steal (victim handle removed mid-run) | Certain if missed | `settledBytes` accumulator (research Decision 8); a progress-monotonicity assertion in the SC-001 test (reported total never decreases while RUNNING) |
| `segmentIndex` ordering assumption somewhere unnoticed | Low | Grep verified 2026-11-26: all `getSegments` consumers are order-independent; `validateSplitTable` sorts by `startByte`; Implement re-greps as part of the change and the Analyze gate checks it |
| Baseline flag leaks into production behaviour | Low | `resplittingEnabled` defaults `true`, is a constructor parameter only (never Settings/UI), and a test asserts the default engine has stealing enabled |

## Complexity Tracking

> No constitution violations to justify. No new modules, no new
> dependencies, no schema migration, no user-facing screens. The SC-005
> two-part verification design (research Decision 12) is written into
> the plan, `quickstart.md`, and the spec itself (SC-005 qualification),
> so there is no remaining spec deviation; it narrows — not widens —
> what is claimed.
