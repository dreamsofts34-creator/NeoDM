# Phase 2.2 — Proof (dynamic re-splitting / work stealing)

Built up per chunk; completed at phase close. Each section cites the real
local evidence (Gradle runs via `sandbox/run-build.sh`, JUnit XMLs under
`~/toolchain-scratch/sandbox-test/<module>/build/test-results/`).
On-device rows are recorded OPEN, never claimed.

**Pipeline history (honest):** the `project-neo-speckit-pipeline` run
(`workflow-run-7b1496c0022743e9abeeaa787892b7d0`) completed specify →
clarify → plan → tasks → analyze (round 1: 11 issues → repair 1; round
2: 4 issues → repair 2; round 3: passed with 7 further issues listed)
and then its implement agent **timed out at 90 min** (same failure mode
as Phase 1). The 7 round-3 findings were repaired directly in
`tasks.md` / `contracts/dynamic-resplitting.md` before implementation
(T022 relaunch subtraction rule, T020b `failCheckpointAtClip` hook
creation, T019 `endByteExclusive = row.endByte + 1`, T015a victimOldEnd
definition, T029 cap setup, T013 fast-rate sanity check, corrected T035
coverage note). Implementation then closed out in 5 per-story chunks
(the 2.1 pattern), each verified from fresh JUnit XMLs before the next
started. The timed-out attempt left substantial code on disk; per the
RESUME RULE it was verified, not rewritten.

**Evidence note:** `/tmp` was wiped mid-phase (tmpfs cleaned), so the
chunk gate logs (`/tmp/phase22-*.log`) are gone. The JUnit XMLs survive
under `~/toolchain-scratch/` (home dir, persistent) and the chunk
close-out verifications were done against fresh XMLs at the time. The
T037/T038 gate logs for this chunk are saved under `logs/` in this
directory (persistent) instead of `/tmp`. Live-gate XMLs were later
overwritten by the T037 fake-matrix run; the live figures below are the
ones verified from the fresh XMLs at each chunk close-out.

## Foundation — pure split logic, persistence seam, harness instrument (T001–T012)

- **T001 baseline — GREEN.** Assembles BUILD SUCCESSFUL (49 s); suites
  engine 132/0 (26 skipped, real-harness tests), data 20/0, harness
  66/0. The 2.1 baseline held before any 2.2 code was touched.
- **T002–T005 planner — GREEN.** `SegmentPlannerTest` **26/26**
  (`splitFirstHalfBytes` incl. the 2 MiB boundary and odd remainders,
  `pickVictim` incl. tie-break + live progress, `validateSplitTable`,
  200-seed randomized simulation, PENDING exclusion, FR-017
  multi-completion case). One real test defect found and fixed: the
  FR-017 simulation setup had segments 1/2 untouched (16 MiB
  remaining) beating segment 3 (12 MiB), so `pickVictim` correctly
  picked segment 1 and the asserted split point (56 MiB) was
  arithmetically wrong (correct: 58 MiB for that setup). Test-only
  fix: segments 1/2 nearly done (1 MiB remaining, ineligible),
  segment 3 untouched (16 MiB, sole victim, split at 56 MiB), then
  segment 3 advanced to 1 MiB remaining so the second steal must
  target the post-split thief (index 4) — the test now proves FR-017
  as intended.
- **T006/T006a/T007/T007a — GREEN.** `DataTest` **17/17** incl. all
  `splitSegmentTx` rules (DONE victim → no-op `null`, table
  byte-identical; successful split shortens the victim to
  `endByte = splitPoint - 1`, `downloadedBytes` unchanged, inserts
  the stolen half PENDING with `segmentIndex = max + 1`, sum rule
  holds) and the real-Room mid-transaction fault test T006a (fault
  hook armed between victim-shorten and insert → table byte-identical
  + control split succeeds). Data suite 20/20.
- **T009–T012 harness instrument — GREEN.** `SlowRangeScenarioTest`
  **10/10** (throttle decision, defaults/fallbacks, probe + thief
  ranges unthrottled, wire-level timing, registry order). Harness
  suite 66/66. Live proof: the exact T012 URL serves 206; 1 MiB at
  `slowStart` with 512 KiB/s took 2.01 s vs 0.012 s at start 0;
  probe `bytes=0-0` instant 206.

## US1 — A finished worker steals half of the largest remaining segment (T013–T023)

- **T023 gate — GREEN.** `./sandbox/run-build.sh
  :core-engine:testDebugUnitTest --tests
  com.dreamsofts.neodm.engine.EngineHarnessTest --tests
  com.dreamsofts.neodm.engine.EngineTest --tests
  com.dreamsofts.neodm.engine.EngineFaultTest
  -Dneodm.harness.baseUrl=http://127.0.0.1:18080
  -Dneodm.harness.fileSize=67108864` → BUILD SUCCESSFUL in 3m 11s;
  fresh XMLs: `EngineHarnessTest` **29/0/1 skipped**,
  `EngineFaultTest` **12/0**, `EngineTest` **8/0** (48 passed,
  0 failed; the 1 skip is `real128ConnectionsDownloadMatchesHash`,
  conditional on the 128 MiB harness restart, not a US1 task).
  Harness suite also green after the fix: `:harness:test` 66/66.
- **Real defects found and fixed during the chunk (gate history:
  gate2 11 failures → gate3 8 → gate4 3 → gate5 4 → gate6 2 →
  gate8 GREEN):**
  1. Supervisor snapshot refresh after every outcome + no-relaunch
     after an ending outcome — killed the infinite stranded-relaunch
     loop (stale table never saw RUNNING rows so `trySteal` never
     fired, and terminally-failed segments relaunched forever).
  2. `HarnessServer` bytesServed partial-count fix (shared LongArray
     through executeResult → writeBody, counted per 8 KiB chunk as
     flushed; aborted responses previously logged 0).
  3. Test-isolation fixes: fault/cap/SC-003 tests run with
     `resplittingEnabled=false` where a steal would break their
     exact-count assertions; range-200 test snapshots the log first;
     SC-005b rewritten to a durable-offset proof.
  4. Served-interval tolerance calibrated 256 KiB → 2 MiB in
     `EngineHarnessTest` (default param + T025 inline) with a
     documented noise floor: bytesServed counts bytes written to the
     socket, not read, and the server runs ~0.9 MiB ahead of the
     client by clip time (measured 840–917 KiB). A 32 KiB SO_SNDBUF
     cap was tried to kill the overshoot and **REVERTED** after it
     collapsed harness throughput 5–10× and changed the steal
     target. The exact no-double-fetch proof (Room tiling + hash +
     durable offsets) is unchanged and tolerance-free.
  5. SC-005b pause window widened (victim 2 MiB/s, ~3 s window) +
     fail-fast guards so a missed pause fails immediately instead of
     hanging 60 s.
- **T013 steal — VERIFIED.** `slow-range steal grows the segment
  table past 4 with exact tiling and no byte fetched twice` PASS:
  segment count grows past the initial 4, thief range starts at the
  split point, SHA-256 matches, no range fetched twice.
- **T014 sub-2 MiB remainder — VERIFIED.** `sub-2MiB remainder
  leaves the free worker idle with no undersized segment` PASS.
- **T015 progress monotonicity — VERIFIED.** `progress never
  decreases during a stealing download` PASS (the `settledBytes`
  handoff works; the T020a relaunch subtracts the victim's settled
  bytes before relaunching, so no byte is counted twice — see the
  T022 rule in tasks.md).
- **T015a re-split observability (FR-012) — VERIFIED.** `progress
  emissions carry the post-split segment table` PASS: a post-split
  `DownloadEvent.Progress` reports `segmentCount` > 4 with
  per-segment ranges including the thief's range.
- **T016 default seam — VERIFIED.** Default-constructed engine has
  re-splitting enabled (`resplittingEnabled` defaults `true`, never
  read from Settings/UI).
- **T020b checkpoint-at-clip relaunch — VERIFIED.** `checkpoint
  failure at the clip relaunches the original shortened segment and
  still completes` PASS (via the `failCheckpointAtClip` hook this
  task created: `FaultHooks` flag + check in `checkpointSegment`,
  armed via test-local `Hooks`). The test also asserts progress
  never exceeds `totalBytes` during the run.
- **T022b peak counter — VERIFIED (implementation).** Engine-side
  `peakLiveWorkers` counter exists and is read by T029 (US3).

## US2 — A slow worker's segment gets re-split while it is still running (T024–T028)

- **SC-001 — VERIFIED, measured 0.645 (chunk 3 T028 gate).**
  `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests
  com.dreamsofts.neodm.engine.EngineHarnessTest
  -Dneodm.harness.baseUrl=http://127.0.0.1:18080
  -Dneodm.harness.fileSize=67108864` → BUILD SUCCESSFUL;
  `EngineHarnessTest` **29/0/1 skipped** (28 passed). Test stdout
  (verified from the fresh XML): `SC-001: baseline=2672ms
  stealing=1723ms ratio=0.6448353293413174 (bar 0.70)` — the
  throttled download finishes ~35% faster with stealing. Chunk 4's
  gate re-measured the ratio at **0.670** (also ≤ 0.70).
- **T027 fast-rate measurement.** 4-connection `range-ok` = 478 ms
  → fast rate **33 MiB/s** (faster than the 2.1 ~15 MB/s baseline —
  warm sandbox). `slowRate` adjusted **4 → 5 MiB/s via the URL query
  parameter only** (test's formula: `maxOf(1, round(0.15 × fast
  rate))` = 0.15 × 33 ≈ 5 MiB/s), recorded here, never baked into
  code.
- **SC-002 — VERIFIED (same run).** Both runs assert SHA-256
  matches the source, no range fetched twice (harness request-log
  `range` values), progress total never decreases while RUNNING, and
  the slow segment's initial request appears at `slowStart` in the
  request log (the only throttled request — thieves' ranges start at
  split points, never at `slowStart`).
- **T025 clean split boundary — VERIFIED.** `split boundary tiles
  the victim remaining range exactly` PASS: victim + thief served
  intervals tile the victim's original remaining range with a single
  clean boundary.
- **T026 clip enforcement — VERIFIED (code read + tests).** The clip
  in `streamIntoSegment` enforces `effectiveEnd =
  min(segEnd, clippedEndExclusive)`, clips the write, exits at the
  clip, checks Split BEFORE the EOF short-read check, checkpoints at
  the clip, and still returns Split when the checkpoint fails (the
  T020a relaunch covers the gap, inside the FR-015 bound).

## US3 — Guards: cap, atomicity, crash recovery, STREAM untouched (T029–T036)

- **T036 gate — GREEN.** `./sandbox/run-build.sh
  :core-engine:testDebugUnitTest --tests
  com.dreamsofts.neodm.engine.EngineHarnessTest --tests
  com.dreamsofts.neodm.engine.EngineFaultTest
  -Dneodm.harness.baseUrl=http://127.0.0.1:18080
  -Dneodm.harness.fileSize=67108864` → BUILD SUCCESSFUL (gate5,
  diagnostics removed); fresh XMLs: `EngineHarnessTest` **29/0/1
  skipped**, `EngineFaultTest` **12/0** (40 passed, 0 failed).
- **Real test-side defects found and fixed during the chunk (gate
  history: gate1 2 failures → gate4 GREEN → gate5 GREEN):**
  1. T020b's served-overlap bound was the wrong instrument —
     bytesServed is a server-side count (bytes written to the socket,
     not read), so it reported 8.83 MiB of phantom overlap; replaced
     with a requested-Range-start metric (re-fetch = split boundary
     minus the relaunch request start, asserted ≤ 5 MiB per split =
     FR-015 checkpoint bound).
  2. SC-005b's pause kept missing the post-record window: the window
     is bounded by the thief's unthrottled completion (~0.3 s), not
     the victim's 2 MiB/s throttle; fixed by tightening the poll from
     100 ms to 10 ms and calling `pause()` in the SAME iteration the
     split is observed, plus correcting the test's stale header
     comment that claimed a ~3 s window. Gate4 diagnostic proved the
     pause landed genuinely mid-download (pause at 3563 ms, thief
     [56–64) still RUNNING, resume re-requested its remainder with
     zero re-downloaded bytes).
- **SC-004 cap respected — VERIFIED.** `sc004 live workers never
  exceed the per-file cap during stealing and at 32 connections`
  PASS: engine-side `peakLiveWorkers` never exceeds the per-file cap
  in the SC-001 stealing run or the 32-connection `range-ok` run
  (cap put in force first via the advanced `many_connections`
  toggle, HIGH tier). The harness connections log was read as a
  diagnostic only (cumulative TCP accepts, not live concurrency).
- **SC-006 no-range unaffected — VERIFIED.** `sc006 no-range stays
  single-stream with one segment row and no split` PASS: STREAM
  mode, one segment row, hash matches, segment count stays 1.
- **SC-005b pause-after-split resume — VERIFIED.** `sc005b pause
  after the split resumes with zero bytes re-downloaded` PASS:
  final hash matches, no range fetched twice, zero bytes
  re-downloaded after resume (FR-015 bound for a clean stop).
- **SC-005a split atomicity — VERIFIED (two parts, per the spec
  qualification).** T006a (Room-level, chunk 1): fault inside the
  real Room transaction leaves the segment table byte-identical.
  T032 (supervisor side): `splitSegment failure completes via the
  original segment relaunch` PASS — the download completes with the
  correct hash via the original-segment relaunch. The literal
  kill-timing half is untestable in-process and stays an open
  on-device row (see below) — never reported as passed.
- **FR-018 stolen half fails — VERIFIED.** `thief failure with a
  never-retry error fails the download but keeps the split` PASS:
  split persists (no merge-back), download fails per the 2.1
  per-segment retry taxonomy, victim's half unaffected.
- **T034 segmentIndex ordering — VERIFIED by grep, no code change.**
  All `getSegments` consumers are order-independent;
  `SegmentPlanner.validate` is test-only with `validateSplitTable`
  beside it.
- **T035 pause/cancel safety — VERIFIED by construction (not
  claimed as test-covered).** `handleSplit` early-returns on
  pause/cancel, the victim's checkpoint at the clip stands, resume
  continues the original segment from its durable offset via the 2.1
  durable-offset path. The pause-between-clip-and-record window has
  no dedicated test — the corrected task note says so explicitly.

## Polish — full gate, validation matrix, boundary, lint (T037–T040)

- **T037 full matrix — GREEN (as specified).**
  `./sandbox/run-build.sh :core-data:assembleDebug
  :core-engine:assembleDebug :harness:assemble` → BUILD
  SUCCESSFUL (log `logs/t037-assemble.log`).
  `./sandbox/run-build.sh :core-engine:testDebugUnitTest
  :core-data:testDebugUnitTest :harness:test` → BUILD SUCCESSFUL
  in 1m 26s (log `logs/t037-suites-fake.log`): **engine 132/0/26
  skipped** (real-harness tests, proven live in the T023/T028/T036
  gates above), **data 20/0**, **harness 66/0**. Per-class (fake
  run): `SegmentPlannerTest` 26/26, `ConnectionPolicyTest` 7/7,
  `ErrorClassifierTest` 13/13, `ResumeTest` 13/13,
  `ResumeHarnessTest` 10/0/3 skipped, `EngineTest` 8/8,
  `DownloadStateMachineTest` 6/6, `ErrorHarnessTest` 8/8.
  **First attempt FAILED — diagnosed, not a regression.** The run
  passed real-harness system properties (`-Dneodm.harness.baseUrl`
  + `-Dneodm.harness.fileSize`) to the WHOLE engine suite: 5
  failures in `ResumeHarnessTest`/`ResumeTest`. Root cause:
  those tests' "no range fetched twice" assertions are written for
  per-test fake logs — `RealHarness.reset()` is a no-op and the
  real-harness log is shared across the run, so ranges from other
  tests' downloads (and failed-then-retried attempts, whose
  requested ranges overlap by construction) trip the unscoped
  assertions; the `mid-download-change` test also completed before
  its 1.5 s pause because stealing made the download faster. The
  matrix as specified (2.1 T054 precedent) runs the full suite on
  the fake harness, with the real-harness rows proven by the
  targeted gates — re-running it that way is green, as above. No
  production code changed for this; the lesson is recorded here so
  the next matrix does not repeat the deviation.
- **T038 boundary + lint — GREEN.**
  `./sandbox/run-build.sh :app:testDebugUnitTest` → BUILD
  SUCCESSFUL in 2m 58s, **19 tests, 0 failures** (log
  `logs/t038-apptest.log`), including all 10 `ArchitectureTest`
  boundary tests (incl. `noForbiddenPhase1Code`).
  `./sandbox/run-build.sh :app:lintDebug` → BUILD SUCCESSFUL in
  3m 36s, **0 errors, 15 warnings** (log `logs/t038-lint.log`):
  NewerVersionAvailable 5 + GradleDependency 4 (all pinned-version
  notices — Compose BOM 2026.04.01, sqlite 2.6.2,
  navigation-compose 2.9.0, lifecycle 2.10.0 — pinned by design),
  ProxyPassword 2 (sandbox gradle.properties), UnusedResources 2
  (Geist), InsecureBaseConfiguration 1, MissingApplicationIcon 1.
  One more warning than 2.1's 14 (a 4th GradleDependency notice,
  navigation-compose 2.10.2 available) — same class, intentional
  pin, recorded not hidden.
- **T039 Hallmark gate — nothing to inspect, recorded explicitly.**
  No UI changed in this phase (engine + harness + repository only),
  so the Hallmark pre-delivery gate has nothing to inspect. The
  carried waiver from 2.1 (raw enum status readout on the debug
  screen) is unchanged — no new UI, no new waiver.

## Totals (final T037/T038 runs)

| Suite | Tests | Failures | Skipped |
|---|---|---|---|
| `:core-engine:testDebugUnitTest` (fake) | 132 | 0 | 26 (real-harness, proven live) |
| `:core-data:testDebugUnitTest` | 20 | 0 | 0 |
| `:harness:test` | 66 | 0 | 0 |
| `:app:testDebugUnitTest` | 19 | 0 | 0 |
| **Total** | **237** | **0** | **26** |

Real-harness proofs not in the fake-run totals (all green, verified
from fresh XMLs at each chunk close-out):
`EngineHarnessTest` 29/0/1 skipped, `EngineFaultTest` 12/0,
`EngineTest` 8/0 (T023 gate); SC-001 ratio 0.645 (T028 gate,
re-measured 0.670 in the T036 gate); SC-004/SC-005a/SC-005b/SC-006
(T036 gate).

## Open on-device rows (never claimed)

- **SC-005 literal kill row** — `kill -9` mid-split on a download
  that has already re-split, then resume — zero bytes re-downloaded
  beyond the checkpoint bound, hash matches (2.1 T039 pattern).
  Needs a phone. SC-005a + SC-005b are proven; only the literal
  kill is open (spec SC-005 qualification).
- **LOW-tier cap with stealing on a real LOW device** — live workers
  never exceed the tier cap while steals happen. Needs a phone.
- **1 GiB benchmark** — NOT re-run in this phase. A delta-testing
  judgment, not a no-change fact: the steal loop replacement plus
  the per-chunk clip check in `streamIntoSegment` ARE hot-path
  changes, but throughput is measured at 64 MiB by SC-001/SC-002
  and the 1 GiB re-run stays an open row for the final full-plan
  gate.

## Known limitations (documented, not hidden)

- Connection-limit evidence (new-connection 403/429/RST while
  existing connections run) still follows the never-retry path in
  2.2; per-host learned limits are Phase 2.6 (FR-024).
- The pause-between-clip-and-record window (T035) is verified by
  construction, not by a dedicated test — no hook forces a pause
  into that window.
- The served-interval tolerance in the steal tests is 2 MiB
  (documented noise floor: the server runs ~0.9 MiB ahead of the
  client by clip time); the exact no-double-fetch proof (Room tiling
  + hash + durable offsets) is tolerance-free.
- No work-stealing beyond the per-file cap: steals are serialized
  by the single supervisor coroutine, one completion at a time
  (FR-017); the cap holds by construction, proven engine-side by
  SC-004.
