# Portal-transfer resume stall — diagnostic report

**Agent:** portal diagnostic (9b8f0a55) · **Date:** 2026-11-29 (runs 2026-11-28 23:35Z – 2026-11-29 00:57Z)
**Verdict: mechanism UNPROVEN. The stall did NOT reproduce in either a filtered run
(3/3 pass) or a full `:core-engine` run (real leg PASSED in 2.418 s; probe 3/3 under
load). No production fix applied — none is proven. No guessed fix.**

## 1. The defect (recap)

After a portal park + resume, the transfer never resumes — zero further harness
requests, download never completes. First found in the Phase 2 follow-up
(008 proof §12.3 failure 2); reproduced with fresh evidence in the Phase 5
harness-fix run (attempt 1, full `:core-engine`):
`NetworkPolicyHarnessTest` — `portal html on the transfer request parks and the
html is never written` — 180 s timeout at `awaitCompleted` after
`setCaptivePortal(false)`. Harness log showed 7 transfer requests serving
~48 MiB, then zero further requests for the remaining ~16 MiB.

## 2. Open question from the brief — ANSWERED: the lane edit did NOT cause it

The probe-baseline `EngineImpl.kt` (md5 `56567c0e…`, rsync snapshot 2026-11-28
15:35Z) vs current (md5 `0a2d89cf…`, stable since 2026-11-28 23:35Z):
**66 added lines, 0 removed lines — purely additive.** The additions are:
- Lane 6 Chunk 2 (T018, NIA gate): `niaEnabled` volatile field +
  `niaGateEnabled` accessor + a `scope.launch { engineSettings.niaEnabled.collect … }`
  observer in `ready`.
- Lane 6 Chunk 3 (T031, hash index): `hashIndexDao` constructor param (nullable,
  default null) + the completion-time hash-index write in the publish path.
- Two imports.

Nothing in the resume/park path changed (`scheduleResume`,
`reevaluateNetworkPolicy`, `parkForNetwork`, `finalizeNetworkWait`,
`startWorker`, `runWorker`, `runParallel`, `runSegmentWorkers`,
`segmentAttempt`, `reProbeForResume` are all byte-identical to the baseline).
The lane edit merely exposed the known intermittent defect, which predates Lane 6
(first found 2026-11-27). The stall is intermittent, not lane-caused.

## 3. What the stalled run's harness log actually shows (re-analysis)

File: `specs/010-phase-4-5/logs/gate-phase5-harnessfix-harness-attempt1-log.json`
(2130 entries, seq 1–2130, complete). The stalled transfer leg (22:59:56):

| seq | time | request | status | served |
|-----|------|---------|--------|--------|
| 1190 | 56.500 | probe `bytes=0-0` | 206 | 1 |
| 1191 | 56.513 | no-Range GET | 200 | 149 (portal page) |
| 1192 | 56.538 | probe `bytes=0-0` | 206 | 1 |
| 1193 | 56.555 | seg0 `bytes=0-8388607` | 200 | 149 (portal page) |
| 1194–1200 | 56.582–56.707 | 7 sibling segments | 206 | 48,234,496 total (~48 MiB) |

Then **zero requests for 180 s**. No resume re-probe, no transfer requests. The
resumed run never issued a request — the stall is in the resume dispatch (or the
resumed worker died before its first request), not in the transfer itself.

Two observations that refine the old picture:
- The park happened with 4 segments fully served (8 MiB each) and 3 cut off
  mid-transfer (5,234,688 each) — the supervisor cancelled the siblings when the
  portal outcome arrived, exactly as designed.
- The no-Range GET (1191) and second probe (1192) before the fan-out appear
  IDENTICALLY in the passing run (see §6) — they are part of the normal
  transfer-leg flow, not the stall. Their exact origin (a `downloadAttempt`
  with offset 0 → `openStream`, i.e. a single-stream attempt, followed by a
  re-probe) was not fully traced; it is a side oddity, not the discriminator.

## 4. Attempt 1 — filtered diagnostic run (probe test, 3 iterations)

Probe: temporary `PortalResumeProbeTest.kt` (deleted after diagnosis, §8).
Replicates the transfer leg 3× (fresh kit + harness reset per iteration) and
traces every 250 ms after the clear (25 ms for the first 2 s): row status /
reason / bytes, segment states, live engine workers, pending resume jobs,
live segment handles, recorded `delayMs` values (reflection on private
`workers` / `resumeJobs` / `segmentHandles`).

### Attempt 1 timeline (three sub-attempts, one filtered run)
- **1a:** BUILD FAILED at compile — lane-side breakage: `OkHttpPartialHashFetcher`
  imported `com.dreamsofts.neodm.engine.PartialHashFetcher`, which `:core-network`
  cannot see (no such dependency — correct layering). Root cause: Lane 6 had
  two `PartialHashFetcher` interfaces (runtime returning `String?`, engine
  returning `ByteArray?`). The lane fixed it itself at 23:46Z (unified on the
  runtime interface, `ByteArray?`; `DuplicateCheck` now takes the runtime
  interface). Not my fix; not my scope.
- **1b:** BUILD FAILED — my probe test had a compile error (local `snap()`
  called suspend repository functions without `suspend`). Fixed (one keyword).
- **1c:** **BUILD SUCCESSFUL in 7m 24s. Probe 1/1 PASS in 12.423 s — all 3
  iterations COMPLETED.** Log: `specs/010-phase-4-5/logs/gate-portal-attempt1c.log`.
  Harness log: `gate-portal-harness-attempt1c-log.json` (49 entries).
  Rsync snapshot 2026-11-28T23:55:42Z, EngineImpl md5 `0a2d89cf…`.

### Attempt 1c trace (essence)
Every iteration parked at bytes=0, 8 segments PENDING:0, workers=0,
resumeJobs=0, segHandles=0. After the clear the resume fired and the download
completed (13/10/12 segments incl. resplits). t0ms samples: iter1 workers=1 +
resumeJobs=1 (resume job in flight, new worker already registered); iter2
already RUNNING with workers=1, segHandles=1; iter3 still WAITING_NETWORK with
workers=0 (resume not yet scheduled at t=0) — all completed. Delays recorded:
iter1 `[2084, 1705]` (resume backoff + one segment-level retry), iter2 `[2332]`,
iter3 `[2076]`.

Harness log (iter1): probe → seg4 gets portal page (200/149) → 7 siblings
serve ~18 MiB then cut off → **resume re-probe at +0.8 s** → resumed transfers
complete the file. The resume path works end-to-end in the filtered run.

## 5. Attempt 2 — full `:core-engine` run (killed by a runtime restart)

- Launched 2026-11-29T00:14:09Z (rsync snapshot, EngineImpl md5 `0a2d89cf…`,
  fresh harness, health 200). Log: `gate-portal-attempt2.log`.
- **Killed ~00:22Z by a runtime restart (infrastructure, not a test outcome)** —
  no Gradle/build/test process survived, harness down, log ends mid-test with
  two Lane 6 failures visible (`DuplicateCheckTest.emptyFileUsesCheapChecksOnly`,
  `DuplicateHarnessTest.rangeUnsupportedServerAttemptsNoRangedRequest`).
  No usable result; the run is recorded as incomplete, not as a pass or fail.
- Re-run as attempt 2b (completion of the killed attempt 2, same tree — verified
  no `.kt` changed between the two rsyncs, same md5 `0a2d89cf…`). This is not a
  third attempt: attempt 2 never produced a result.

## 6. Attempt 2b — full `:core-engine` run (COMPLETED)

- Launched 2026-11-29T00:25:10Z, fresh harness (health 200). Log:
  `specs/010-phase-4-5/logs/gate-portal-attempt2b.log`. Harness log:
  `gate-portal-harness-attempt2b-log.json` (2210 entries).
- **BUILD FAILED in 32m 16s. 383 tests: 372 pass, 10 fail, 1 skip.**
- **The portal-transfer leg PASSED: `NetworkPolicyHarnessTest` 11/11, the
  transfer leg in 2.418 s** (vs 180 s timeout in the harness-fix run).
  **Probe 3/3 under full-suite load in 4.511 s.**
- Harness log, transfer leg (group 1, 00:43:16, 23 entries): probe → no-Range
  portal (1228) → probe (1229) → seg3 portal (1230) → 7 siblings ~48 MiB
  (1231–1237) → **resume re-probe (1238) 110 ms later** → resumed transfers
  complete (1239–1249). The pre-park sequence is BYTE-IDENTICAL in shape to
  the stalled run (§3); the divergence is purely that the resume's re-probe
  arrived here and never arrived there.
- Probe trace (full run): all 3 iterations COMPLETED. Parked state identical
  to the filtered run (bytes=0, 8× PENDING:0, workers=0, resumeJobs=0).
  Delays recorded: exactly 1 per iteration (`[2361]`, `[1624]`, `[1591]` —
  the resume backoff only). No transient workers==1 was caught at the park
  in any iteration (25 ms sampling for the first 2 s).

### The 10 failures in attempt 2b (for the record — none is the portal leg)
1. `DuplicateCheckTest.emptyFileUsesCheapChecksOnly` — Lane 6 (expected
   NO_MATCH, got SAME_NAME_SIZE).
2. `DuplicateHarnessTest.rangeUnsupportedServerAttemptsNoRangedRequest` — Lane 6
   (expected SAME_NAME_SIZE, got SAME_URL). Same failure as killed attempt 2.
3. `NiaToggleTest.nia OFF mid-download falls back to fixed defaults without
   failing` — Lane 6 (expected 2 connections after the OFF flip, got 9). Note:
   a DIFFERENT test in the same file from the NiaToggleTest self-trigger bug
   (test scanning its own file) that Lane 6 was already told about.
4. `PlaylistRefreshTest.a different segment count restarts the whole download` —
   Phase 5, 60 s timeout. Was green in the Phase 5 gate; not diagnosed here
   (out of scope — needs a lane/owner look; possibly flaky under load or
   broken by a lane edit).
5. `RetryHarnessTest.expired single-stream link follows the REFRESHING_LINK
   flow` — Phase 2.4, 120 s timeout. Was 26/26 green; same caveat as (4).
6. `SpeedLimiterHarnessTest.re-split under a cap shares one bucket` — known
   SC-5.1 PARTIAL (0 overlap samples).
7. `SpeedLimiterHarnessTest.presence flip gates the bypass` — known SC-5.4 FAIL
   (120 s timeout).
8.–10. `SuggestionEngineTest` ×3 (`noCategoriesMeansNoCategorySuggestion`,
   `contentDispositionBeatsUrlAndTitleIsNeverInvented`,
   `messyFilenameSetPassesAtNinetyPercent`) — Lane 6 filename-suggestion logic.
1 skip: `real128ConnectionsDownloadMatchesHash` (expected).

## 7. Mechanism analysis — what is proven, refuted, and still open

### PROVEN — the stall's shape (from the two harness logs)
- Park works (WAITING_NETWORK + CAPTIVE_PORTAL + clean `.part`); the resume
  fires in the passing run (re-probe 110 ms after the last sibling request)
  and never fires in the stalled run (zero requests for 180 s). The defect is
  a resume that never starts, not a transfer that stalls mid-flight.

### PROVEN — the one-shot portal semantics (harness, not engine)
`NetworkScenarios.kt` `captivePortal()`: `transferPortalServed` is closure
state created once per **harness start** (`ScenarioRegistry.build`); `reset()`
does NOT re-arm it. The portal page is served exactly ONCE per harness
lifetime, to the first non-probe transfer request. Consequence for the probe:
only filtered-run iteration 1 exercised the true transfer-path park; all other
probe iterations (filtered 2–3, full-run 1–3) parked via the ENTRY GATE only
(the worker's `currentPolicyDecision` saw snapshot portal=true and parked
before any transfer). The real transfer leg (group 1) is the true test — and
it passed.

### PROVEN — a related stall shape was already fixed (2026-11-28, Phase 3+4 gate)
`parkForNetwork` (EngineImpl.kt ~:1570, "Gate fix 2026-11-28"): a park that
lands while the current snapshot ALREADY allows schedules its own
`scheduleResume`. The case that proved it: the resume's transfer got the
one-shot portal page and re-parked AFTER the test had cleared the portal; the
single scheduleResume from the clear had already fired, and nothing else could
fire again. The fix is in the current tree and covers that shape. **It does
NOT cover the harness-fix shape** (park landed while snapshot=Wait, so the
fix's condition is false; the clear's scheduleResume is the only trigger —
and in the stalled run it evidently never produced a request).

### REFUTED — putIfAbsent / stale-handle race
The hypothesis that the resume fires while the parking worker still holds the
handle, so `startWorker`'s `putIfAbsent` no-ops and the resume is lost.
Refuted twice: (a) code — `finalizeNetworkWait` calls `workers.remove` as the
next synchronous statement after `parkForNetwork` returns, and `parkForNetwork`'s
`emit` is a non-suspending buffered SharedFlow emit, so no other coroutine can
be dispatched between the park write and the remove; (b) trace — workers==0 at
every parked snapshot and at every t0ms sample in all 6 probe iterations.
(The supervisor-outcome hole of this class was already closed by follow-up
fix 5, SC-11.3: a cancelled sibling's `async` converts CancellationException
into the flagged outcome and sends it NonCancellable.)

### REFUTED — other candidates (by code reading)
- **WAITING_NETWORK → RUNNING illegal transition:** legal (`DownloadStateMachine.kt:61`).
- **Host gate (`awaitHostGate` in `reProbeForResume`):** only delays when a
  Retry-After was recorded for the host; the portal scenario sends none.
- **Pressure gate (`canStartNewDownloads`):** `reactor` and `deviceSignals`
  are null in the portal test, so it always returns true. (Side note:
  `resumePressureDeferred` only resumes rows still QUEUED — a WAITING_NETWORK
  row pressure-deferred would never resume that way — but the gate cannot
  trigger in this test.)
- **Stale merged snapshot:** `reevaluateNetworkPolicy` re-reads
  `mergedSnapshot()` (`networkPolicy.snapshot.value`, always latest) per
  emission; StateFlow replays the latest value, so no emission is lost.
- **Supervisor stuck awaiting outcomes:** fix 5 + the NonCancellable outcome
  send close it; and the park DID land in the stalled run (the test observed
  WAITING_NETWORK), so the supervisor returned.

### OPEN — why the clear's scheduleResume produced no request in the stalled run
No mechanism is proven. Remaining candidates, all unproven and without
evidence in the current tree/logs:
- A resume job scheduled by the clear and then cancelled with no re-trigger
  (e.g. a late `parkForNetwork` from the parking worker's unwind cancelling
  `resumeJobs[id]` — but the late park sees status WAITING_NETWORK and returns
  before the cancel line; the ordering was not observed).
- A silent early return in `startWorker` (`databaseHealthy == false`) — would
  strand the row with no error and no retry; no evidence the health gate ever
  fired, and no widespread start failures in that run argue against it.
- Dispatcher starvation of the snapshot collector / resume job under
  full-suite load for the full 180 s — implausible on its own (180 s is far
  beyond any scheduling delay), unless combined with one of the above.

## 8. Files changed

- **Temporary probe test** (created for diagnosis, **deleted** after):
  `core-engine/src/test/java/com/dreamsofts/neodm/engine/PortalResumeProbeTest.kt`
  — 3-iteration portal leg with a 25 ms / 250 ms trace (row + segments +
  workers + resumeJobs + segmentHandles + recorded delays). No production code
  changed. No spec/plan/research/contracts/proof/tasks/PHASES.md/MEMORY.md edits.
  No GitHub/CI.
- **Logs written:**
  - `specs/010-phase-4-5/logs/gate-portal-diag-report.md` (this file)
  - `specs/010-phase-4-5/logs/gate-portal-attempt1.log` (lane compile break)
  - `specs/010-phase-4-5/logs/gate-portal-attempt1b.log` (probe suspend bug)
  - `specs/010-phase-4-5/logs/gate-portal-attempt1c.log` (filtered run, PASS)
  - `specs/010-phase-4-5/logs/gate-portal-attempt2.log` (killed by restart)
  - `specs/010-phase-4-5/logs/gate-portal-attempt2b.log` (full run, 383 tests)
  - `specs/010-phase-4-5/logs/gate-portal-harness-attempt1c-log.json` (49 entries)
  - `specs/010-phase-4-5/logs/gate-portal-harness-attempt2b-log.json` (2210 entries)
  - `specs/010-phase-4-5/logs/gate-portal-rsync-snapshot.txt` (last rsync
    2026-11-29T00:25:10Z, EngineImpl md5 `0a2d89cfa41c00889fc9947b479e6aba`)
  - `specs/010-phase-4-5/logs/gate-portal-harness.log`, `gate-portal-harness2.log`,
    `gate-portal-harness2b.log` (harness stdout)

## 9. Per-attempt results

| Attempt | Run | Result |
|---------|-----|--------|
| 1a | filtered probe | BUILD FAILED (compile) — lane `PartialHashFetcher` breakage, fixed by the lane itself 23:46Z |
| 1b | filtered probe | BUILD FAILED (compile) — my probe `suspend` bug, fixed |
| 1c | filtered probe | **BUILD SUCCESSFUL, probe 1/1 PASS, 12.4 s, 3/3 iterations COMPLETED** |
| 2 | full `:core-engine` | **Killed by runtime restart ~00:22Z, no result** (2 lane failures visible before the kill) |
| 2b | full `:core-engine` (re-run of 2, same tree) | **BUILD FAILED 32m 16s, 383 tests / 372 pass / 10 fail / 1 skip. Portal leg PASS (2.418 s). Probe 3/3 under load.** |

## 10. What remains

1. **The portal-transfer resume stall is UNPROVEN, not fixed.** It reproduced
   twice historically (Phase 2 follow-up; Phase 5 harness-fix run) and did not
   reproduce in 6 probe iterations + 2 full-run legs run here. It stays the top
   defect before Alpha, carried as a known intermittent.
2. **Next diagnostic step (not done — budget spent):** a probe that forces the
   race the gate-fix comment describes — a resume whose transfer hits the
   one-shot portal page and re-parks after the clear — run in a FULL suite
   (the shape the 2026-11-28 fix claims to close; worth one confirming run),
   plus, if the stall reproduces, an in-worker capture of `resumeJobs` /
   `workers` / `databaseHealthy` at the moment the clear fires (the v2
   stall-episode instrument from the Phase 5 pause-stall probe, adapted to
   the resume dispatch). Do not guess a fix before that evidence exists.
3. **Lane 6 owns the 6 non-portal failures in attempt 2b** (DuplicateCheck ×2,
   NiaToggleTest OFF-flip, SuggestionEngineTest ×3) and should be told the
   full run is red on their tests.
4. **Two Phase 2/5 regressions-or-flakes to watch:** `RetryHarnessTest`
   REFRESHING_LINK flow (120 s timeout; was 26/26) and `PlaylistRefreshTest`
   segment-count restart (60 s timeout; was green in the Phase 5 gate). Both
   need one confirming re-run before being called regressions.
5. **Side oddity (not the stall):** the no-Range GET + second probe before the
   segment fan-out in the transfer leg (harness-fix 1191–1192, attempt 2b
   1228–1229, identical in both runs). Worth one look at what issues the
   plain GET (`downloadAttempt` offset 0 → `openStream`) before the parallel
   fan-out — it is part of the normal flow, but it is unexplained.
