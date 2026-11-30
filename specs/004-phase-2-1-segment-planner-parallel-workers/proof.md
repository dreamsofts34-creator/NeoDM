# Phase 2.1 — Proof (segment planner + parallel workers)

Built up per chunk; completed at phase close. Each section cites the real
local evidence (Gradle runs via `sandbox/run-build.sh`, JUnit XMLs under
`~/toolchain-scratch/sandbox-test/<module>/build/test-results/`).
On-device rows are recorded OPEN, never claimed.

## US5 — Connection counts follow the device and the advanced toggle (T044–T046)

- **T044 toggle persistence — VERIFIED, no code change.** The check is the
  existing test `DataModuleTest.manyConnections defaults false and
  persists across a settings restart` (`core-data/.../DataModuleTest.kt:36`,
  T004/FR-020): a real Preferences DataStore on a temp file, defaults
  `false`, `setManyConnections(true)`, then a **second settings instance
  over the same file** reads back `true` — the value lives in the DataStore
  file, not memory. The debug trigger writes through the same
  `DataStoreEngineSettings.setManyConnections`, so this is the same
  persistence path. Run:
  `./sandbox/run-build.sh :core-data:testDebugUnitTest --tests "*DataModuleTest*"`
  → BUILD SUCCESSFUL, 3/3 pass, 0 failures (log `/tmp/phase21-t044.log`).
  No change to `DebugDownloadScreen.kt` (none implied by the task).
- **T044a enqueue-capping — VERIFIED, no new implementation.** Two new
  tests in `core-engine/.../EngineTest.kt` (US5 section), written test-first:
  `enqueue caps 64 requested connections at the 32 MID advanced ceiling`
  (MID tier, toggle on, requested 64, 64 MiB fake file → persisted segment
  table holds exactly **32** rows, all DONE, hash matches, max concurrent
  workers observed ≤ 32) and `enqueue on LOW tier with default settings
  plans at most 4 workers` (LOW tier, toggle off, requested null → exactly
  **4** segment rows, all DONE, hash matches, max concurrent workers ≤ 4).
  Both passed on the first run — the wiring is T030's work
  (`EngineImpl.kt:332–346`: `manyConnections` read once at enqueue,
  `ConnectionPolicy.effectiveConnections`, `SegmentPlanner.plan`), so no
  production change was needed; the tests are the proof T044a demands.
  Run: `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*EngineTest*"`
  → BUILD SUCCESSFUL, EngineTest 7/7 pass (log `/tmp/phase21-t044a-red.log`).
- **T045 — merged into T030** (no separate task): the tier + toggle wiring
  into the engine's effective-count path is T030's work. **OPEN, needs a
  phone:** the LOW-tier cap check on a real LOW-tier device (at most 4
  default workers) — recorded open in `quickstart.md`, never passed
  without a phone.
- **T046 US5 gate — GREEN.** `./sandbox/run-build.sh
  :core-engine:testDebugUnitTest --tests "*ConnectionPolicyTest*" --tests "*EngineTest*"`
  → BUILD SUCCESSFUL (log `/tmp/phase21-t046-gate.log`):
  ConnectionPolicyTest 7/7 + EngineTest 7/7 = **14 tests, 0 failures**.

## Foundation — persistence seam, sized client, harness instrument (T001–T017)

- **T001 baseline + T017 instrument — GREEN.** Chunk 1 verification:
  `./sandbox/run-build.sh :core-engine:testDebugUnitTest
  :core-data:testDebugUnitTest :core-network:testDebugUnitTest
  :harness:test` → **161 tests, 0 failures** (harness 56,
  engine 58, data 15, network 32). `GET /__harness/connections`
  live on the 64 MiB harness; `tls-both` serves h2 + http/1.1;
  full 64 MiB hash
  `281e519df3077b557c6b03f5da83c4e8d397219259615dd7c3308f89cae8f2a6`
  verified. One real bug found and fixed during the chunk: harness
  tests used fixed port 18445 instead of ephemeral 0 (fixed in 3
  test configs; production default stays 18445).

## US3 — The segment table never overlaps, never gaps (T018–T023)

- **SC-001 — VERIFIED.** `SegmentPlannerTest` **13/13 pass**
  (fresh T054 run, log `/tmp/phase21-t054-units.log`), including
  the 200-seeded randomized simulation: after every step the
  segment set is contiguous, non-overlapping, covering
  `[0, totalBytes)` exactly once, with `validate()` called after
  every step and no range ever double-assigned.
  `ConnectionPolicyTest` **7/7 pass** (all tiers × toggle on/off;
  requested ≤ 0 clamps to 1).

## US1 — A file downloads faster through parallel workers (T024–T034)

- **SC-002 — VERIFIED (fresh T054 run).**
  `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests
  "*EngineHarnessTest*" -Dneodm.harness.baseUrl=http://127.0.0.1:18080
  -Dneodm.harness.fileSize=67108864
  -Dneodm.harness.certPem=/workspace/harness-cert.pem`
  → BUILD SUCCESSFUL (log `/tmp/phase21-t054-harness.log`):
  `parallel download at 8 16 and 32 connections matches hash with
  exact byte ranges` PASS (3.17 s) — SHA-256 matches at 8, 16 and
  32 connections; every byte range present exactly once.
- **SC-004 — VERIFIED, measured 1.34× (fresh T054 run).**
  `eight connections finish faster than the single-stream baseline`
  PASS: **1-connection 707 ms vs 8-connection 526 ms, ratio
  1.344**. Localhost is the bottleneck (both ends on one 1.5-CPU
  cell), so the ratio is small; the direction is proven and no
  number was claimed in advance. (Chunk 3 measured 1.23× on the
  same setup: 658 ms vs 536 ms.)
- **SC-007 / FR-008 — VERIFIED (fresh T054 run).** `no-range
  server stays single-stream with one segment row` PASS; `sub-2MiB
  file with range support stays single-stream` PASS; `chunked
  unknown length stays single-stream with no segment table` PASS.
- **T024a real 128-connection download — VERIFIED (see T056).**
  128 segment rows, all DONE, SHA-256 matches, `RANGE`.
- **T027 128-worker concurrency — VERIFIED (chunk 3).** Engine
  unit test with fakes: 128 segment workers run concurrently on
  the dedicated `neodm-worker` dispatcher (not `Dispatchers.IO`),
  register-before-launch per segment via atomic `putIfAbsent`.

## US2 — N connections means N real worker TCP connections + 1 probe (T035–T037)

- **SC-003 — VERIFIED in two parts (the spec, not a deviation).**
  The HTTP/1.1-only client cannot complete a download against the
  h2-only server by design, so SC-003 is proven as SC-003a
  (negative control) + SC-003b (positive proof).
- **SC-003a — VERIFIED (fresh T054 run + gate5 log).** h2-only
  listener: 8 connections → **9 distinct remote ports**,
  16 connections → **17 distinct remote ports** (N+1, the +1 is
  the probe, proven by the `RequestLog` cross-check: exactly one
  `Range: bytes=0-0` request; workers make zero requests on
  h2-only). Download FAILED with a clear TLS reason, no retry
  loop. Fresh T054 output: `SC-003a N=8 distinct h2 ports after
  seq 97: 9 (expected 9)`; `SC-003a N=16 distinct h2 ports after
  seq 54: 17 (expected 17)`. Cold-harness gate5 also green
  (log `/tmp/phase21-sc003-gate5.log`, BUILD SUCCESSFUL 1m 13s).
- **SC-003b — VERIFIED (fresh T054 run + gate5 log).** tls-both
  listener: 8 → **9 ports**, 16 → **17 ports**; every worker
  negotiates `http/1.1` (asserted client-side via
  `Response.protocol()`); SHA-256 matches. Fresh T054 output:
  `SC-003b N=8 distinct tls-both ports after seq 4: 9 (expected
  9)`; `SC-003b N=16 distinct tls-both ports after seq 72: 17
  (expected 17)`.
- **Repair found a real product bug (chunk 4).**
  `EngineImpl.ioFailureSegment` returned `Retryable` for ALL
  `IOException`s including `SSLException`, while
  `ErrorClassifier` (never consulted in production code) said
  TLS errors are NEVER_RETRY — so each worker retried 5 times
  on handshake failure: 49 ports at N=8, 97 at N=16 (6N+1).
  Fix: both `ioFailureSegment` and `ioFailure` now map
  `ErrorClassifier.classifyException(e) == NEVER_RETRY` to
  `Terminal` (FR-024). Gate re-runs then passed 4/4 on a cold
  harness.
- **Counting rule (race-free).** `ConnectionLog` sequence
  snapshotted BEFORE enqueue; count taken AFTER the terminal
  state; N+1 expected; fresh `EngineTestKit` per test method
  (pooled probe/worker connections would otherwise be reused
  and the count would read N, not N+1). SC-003 tests pass
  `stallWatchdogThresholdMs = 10_000` because SC-003 does not
  test stalls — a cold first byte on 1.5 shared CPUs can exceed
  the 2 s test watchdog and retry-churn would inflate the count
  (seen: 25 ports, then a 120 s timeout on a cold harness).

## US4 — Pause, resume and crash recovery work per segment (T038–T043)

- **SC-005 / SC-006 (local form) — VERIFIED.** Real 64 MiB
  harness gate (log `/tmp/phase21-t038-t042-real3.log`):
  BUILD SUCCESSFUL in 2m 4s, **3/3 pass** — T038 pause→resume
  (34.9 s, no byte range fetched twice per the harness request
  log), T039 engine-restart-against-persisted-state (35.0 s,
  zero bytes re-downloaded, hash matches), T040a
  validator-mismatch restart (5.6 s, whole download restarts
  from zero, never splices, hash matches the new file).
  Full fake-harness engine run: **99 tests, 0 failures, 10
  skipped** (the 3 new tests among the skipped, proven on the
  real harness).
- **T040 trust rule — VERIFIED.** `trustedBytes =
  min(segment.downloadedBytes, max(0, file.length() -
  segment.startByte))`, clamped to segment length; missing
  `.part` ⇒ 0; `.part` shorter than a durable offset ⇒ segment
  restarts from its verified offset.
- **Known limitation, recorded honestly.** `scope.cancel()`
  cannot stop blocking OkHttp reads (the read loop only checks
  the engine's pause/cancel flags; `dispatcher.runningCalls()`
  is 0 during body streaming — a sync call leaves the dispatcher
  once headers arrive). T039 therefore simulates the kill as
  `pause()` + rollback of the row/segments to the pre-pause
  snapshot (RUNNING leftover, `.part` left long) so the fresh
  engine reconciles it. **The true OS process-kill row stays
  OPEN, needs a phone** (see Open rows below).

## US6 — A stalled or failed worker does not stall the download (T047–T052)

- **VERIFIED.** US6 gate (log `/tmp/phase21-us6-gate.log`):
  BUILD SUCCESSFUL in 59 s; **9/9 `EngineFaultTest` pass on the
  real harness** — stalled worker re-queued from its durable
  offset while healthy workers keep running; retryable failures
  retry per segment with the Phase 1 backoff (2 s doubling,
  60 s cap, ±25% jitter, max 5 attempts/episode,
  `Retry-After` honoured on 429/503 capped at 300 s); never-retry
  failures (400/401/403/404/405/410/413/415/422/451/507) fail
  at once with a clear reason and no retry. Final hashes match.
  The supervisor still awaits all sibling workers' current
  attempts before `failRow` (FR-024) — no fail-fast cancellation.
- **Known limitation (FR-024, documented not hidden).**
  Connection-limit evidence (new-connection 403/429/RST while
  existing connections run) follows the never-retry path in 2.1;
  per-host learned limits are Phase 2.6.

## Polish — full gate, validation matrix, Hallmark, thread peak (T053–T058)

- **T058 — DONE before the T053 gate.** `ArchitectureTest.kt`
  `noForbiddenPhase1Code`: removed `"MultiConnection"` and
  `"ParallelWorker"` from `forbiddenNameParts`; KDoc updated to
  list only still-forbidden later-phase vocabulary (kept:
  `WorkStealing`, `Bbr`/`Nia`/`Predictive`/`ContentAware`/
  `Thermal`/`BatteryShaping`, `Mcp`/`Torrent`/`Browser`/
  `Extractor`/`Automation`). Verified no engine class actually
  carries the removed names — the edit is a contract update.
  Proven in the gate: `noForbiddenPhase1Code` PASS.
- **T053 full build + lint gate — GREEN.**
  `./sandbox/run-build.sh :core-data:assembleDebug
  :core-network:assembleDebug :core-engine:assembleDebug
  :core-runtime:assembleDebug :app:assembleDebug
  :harness:assemble` → BUILD SUCCESSFUL in 1m 16s (log
  `/tmp/phase21-t053-assemble.log`).
  `./sandbox/run-build.sh :app:lintDebug` → exit 0, **0 errors,
  14 warnings** (log `/tmp/phase21-t053-lint.log`):
  GradleDependency 3, NewerVersionAvailable 5 (pinned Compose
  BOM 2026.04.01 / OkHttp 5.4.0 notices),
  InsecureBaseConfiguration 1, ProxyPassword 2 (sandbox
  gradle.properties), UnusedResources 2 (Geist), 
  MissingApplicationIcon 1 — all pre-existing or intentional,
  recorded not hidden.
  `./sandbox/run-build.sh :app:testDebugUnitTest` → exit 0,
  **19 tests, 0 failures** (log `/tmp/phase21-t053-apptest.log`),
  including all 10 architecture boundary tests.
- **T054 validation matrix — GREEN.** Unit/simulation suites +
  harness test in one run (log `/tmp/phase21-t054-units.log`,
  BUILD SUCCESSFUL): **engine 106 tests / 0 failures / 15
  skipped** (real-harness tests skipped on fake runs, proven
  separately below), **data 15 / 0**, **network 32 / 0**,
  **harness 56 / 0**. `SegmentPlannerTest` 13/13,
  `ConnectionPolicyTest` 7/7. Real-harness matrix rows, fresh
  run (log `/tmp/phase21-t054-harness.log`, BUILD SUCCESSFUL):
  `EngineHarnessTest` **20 tests / 0 failures / 1 skipped**
  (T024a skipped — wrong file size, expected): SC-002, SC-004
  (1.344×), SC-003a/b (9/17 ports), SC-007/FR-008 fallbacks all
  PASS. SC-005/SC-006 local rows: T038/T039/T040a gate log
  (see US4). US6 fault rows: us6-gate log (see US6). Tier caps
  + toggle persistence: ConnectionPolicyTest 7/7 +
  `DataModuleTest` (T044, log `/tmp/phase21-t044.log`).
  T024a 128-connection run on its own 128 MiB harness restart
  (see T056).
- **T055 Hallmark gate — PASS, 1 carried waiver.** Floor
  checklist applied by inspection to
  `DebugDownloadScreen.kt` (sloplint.mjs lints HTML/CSS, so the
  Floor checklist was applied to the Compose source, same as
  Phase 1): all colours/typography via MaterialTheme tokens (no
  literals — `#F2501B` appears only in a KDoc comment);
  no animation APIs; no italic headings; no gradients, nested
  cards, or emoji icons; no invented metrics (bytes-only when
  the total is unknown, percent only from a known total);
  sentence-case labels ("Debug download", "Connections (blank =
  default)", "Many connections (up to 128)"); progress text uses
  parentheses, not middle-dot joins (Phase 1 fix). **Waiver
  (carried from Phase 1):** status text renders raw enum names
  in caps (`RUNNING`, `RETRY_WAIT`, …) — a debug readout of
  contract terms, not designed labels. No fixes needed. The
  T033 additions (connections field + many-connections toggle)
  introduce no new Floor issue.
- **T056 peak worker threads — RECORDED: 128.**
  T024a real 128-connection run (128 MiB harness, tls-both):
  sampled every 100 ms, the number of live JVM threads named
  `neodm-worker*`; **maximum sampled = 128**; JVM
  `ThreadMXBean.getPeakThreadCount()` for the run = **150**
  (secondary figure — includes OkHttp, test and harness-client
  threads). Run: BUILD SUCCESSFUL, 10.3 s warm
  (log `/tmp/phase21-t024a-t056-final.log`, XML system-out:
  `T024a peak neodm-worker threads: 128`,
  `T024a JVM peak thread count: 150`). The 512-thread worst
  case (4 HIGH files × 128) stays bounded by construction;
  retune belongs to Phase 2.13, not 2.1.
  **Cold-start failure on the way (diagnosed, fixed, proven).**
  The first T024a attempt on the freshly restarted 128 MiB
  harness FAILED: 180 s `awaitStatusIn` timeout (log
  `/tmp/phase21-t024a-t056.log`, BUILD FAILED 3m 27s). Harness
  request log showed 215 requests in ~15 s, then nothing:
  128 concurrent cold TLS handshakes on 1.5 shared CPUs kept
  exceeding the 2 s test stall watchdog, workers burned their
  5 attempts and the download failed before it started.
  Fix (test-only, same pattern as SC-003): T024a passes
  `stallWatchdogThresholdMs = 10_000` — T024a does not test
  stalls, and the default 2 s still applies to every other
  test. Retry: PASS in 29.8 s (log
  `/tmp/phase21-t024a-t056-retry.log`); final warm run: PASS
  in 10.3 s with the peak figures above. The test also gained
  the `ThreadMXBean` print so T056's secondary figure is
  captured by the instrument itself.

## Totals (final T054 runs)

| Suite | Tests | Failures | Skipped |
|---|---|---|---|
| `:core-engine:testDebugUnitTest` (fake) | 106 | 0 | 15 (real-harness, proven live) |
| `:core-data:testDebugUnitTest` | 15 | 0 | 0 |
| `:core-network:testDebugUnitTest` | 32 | 0 | 0 |
| `:harness:test` | 56 | 0 | 0 |
| `:app:testDebugUnitTest` | 19 | 0 | 0 |
| **Total** | **228** | **0** | **15** |

Real-harness proofs not in the fake-run totals (all green):
`EngineHarnessTest` 20/20 live (1 skip = T024a on the wrong
file size), T024a 128-connection PASS, ResumeHarnessTest 3/3
(T038/T039/T040a), EngineFaultTest 9/9, SC-003a/b 4/4.

## Open on-device rows (never claimed)

- **SC-006 reboot row** — power-loss bound (at most one
  checkpoint interval per active segment re-downloaded).
  Needs a phone.
- **True OS process-kill row** — T039 is the engine-restart
  local form only (see US4 limitation). Needs a phone.
- **LOW-tier cap check on a real LOW-tier device** — at most 4
  default workers on a LOW device. Needs a phone.
- **1 GiB benchmark (Phase 1 row)** — not re-run in 2.1. The
  worker fan-out changed the engine hot path, so the Phase 1
  figure is stale; no 1 GiB harness run was performed in 2.1.
  Stays open for the device phase.

## Known limitations (documented, not hidden)

- Connection-limit evidence follows the never-retry path in
  2.1; per-host learned limits are Phase 2.6 (FR-024).
- No dynamic re-splitting / work-stealing — Phase 2.2 (FR-006).
- No Phase 2.1 verification depends on an unproven claim
  (SC-008 evidence rule).
