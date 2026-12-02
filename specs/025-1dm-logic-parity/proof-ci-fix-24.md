# Proof — CI fix 24 (Spec 025 Beta.6, run 46939079433)

- **CI run:** GitHub Actions 46939079433, commit `efe93b94` (the CI-fix-23 tree).
- **Step failed:** 8 "Unit tests (incl. architecture tests)"; assemble green; steps 9–11 skipped.
- **CI result:** `:core-engine` 459 tests completed, 2 failed, 67 skipped (job log `~/workspace/cifix24-job-log.txt`). The 7 CI-fix-23 failures are GONE. Exactly 2 failures remain, both in `:core-engine` — verified by the parent from the test-reports artifact (id 15640169653, extracted at `~/workspace/cifix23b-reports/`).
- **Verdict after this lane: BOTH FIXED, verified green locally twice. No 3rd failure appeared.**
- **NOT pushed, CI NOT re-run** — the parent does ONE push + ONE CI run after this lands.
- **No test was deleted, weakened, or skipped.** One test expectation was NOT changed at all (the kill test's assertions are identical; only the pref it runs under is set explicitly). One production behaviour was corrected where the engine applied a rate-limit treatment to a connection-limit signal — the reason is recorded under fix #2. The warn-before-data dialog (spec 023 B-01) is untouched. MCP / NIA / dual-connection were NOT re-added. No production behaviour outside fix #2 changed.

## The 2 failures

| # | Test (class :: method) | Failure |
|---|---|---|
| 1 | `QueueHarnessTest :: kill mid-queue returns the identical queue from the database` | `kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 120000 ms` (at `QueueHarnessTest.kt:393`, the engine-2 reconcile poll) |
| 2 | `RetryHarnessTest :: connection-limit - host-limit evidence, no retry consumed, completes within the observed cap` | `java.lang.AssertionError: no retry may be consumed for host-limit evidence, delays=[2433, 2408]` (at `RetryHarnessTest.kt:1012`) |

## Both reproduced locally BEFORE the fix (not load flakes)

- **#1** (`cifix24-q1.log`): `QueueHarnessTest` 9 tests, 1 failed — the kill test, `TimeoutCancellationException`, **121.398 s** (CI: 121.408 s). Identical signature, first try.
- **#2** (`cifix24-r1.log`): `RetryHarnessTest` 26 tests, 1 failed — the connection-limit leg, `delays=[2435, 2409]`, test time **2.771 s** (CI: delays=[2433, 2408], 2.67 s). Near-identical numbers, first try.

Both are deterministic mechanisms, not timing noise under load. Each is analysed below.

### 1. QueueHarnessTest kill — G2's smart resume overwrites the state T048 pins

- **How the failure was located:** the XML stack (`QueueHarnessTest.kt:393` + `:399`) is the SECOND `withTimeout(120_000)` — the engine-2 reconcile poll, not the first `(4, 2)` observation poll (line 330). Phase 1 passed; engine 2's startup never left all `runningIds` at PAUSED within 120 s.
- **Root cause:** Spec 025 G2 §11 added smart-download resume-after-kill (`EngineImpl.resumeInterruptedAfterKill`, gated on the `smartDownload` pref). `FakeEngineSettings` defaults the pref to **true** (`EngineTestFakes.kt:116`, "same defaults as DataStoreEngineSettings (smart download ON…)"). So engine 2's `ready` runs: reconcile (RUNNING→PAUSED) → `resumeInterruptedAfterKill` (PAUSED→QUEUED) → `promoteAllQueues()` (QUEUED→RUNNING), all sequentially in one coroutine. The all-PAUSED state the test polls for lasts microseconds — the 50 ms poll can essentially never land in it. The test passed on CI run 46924327669 by poll-phase luck and failed on 46939079433; it failed locally on the first try (121.4 s). Before G2 there was no resume step, so the rows rested PAUSED and the test passed deterministically.
- **Proof the mechanism is the resume step, not something else:** `SmartResumeTest` documents it in its own words — "Awaits engine2's ready: reconcile rests the row PAUSED, the smart-download step re-queues it, promotion starts it" (ON leg) — and its OFF leg already uses the exact pattern this fix applies: `k().engineSettings.setSmartDownload(false)` before building engine 2, then the row stays PAUSED. `ResumeHarnessTest` does not hit this because its restart leg drives an explicit `engine2.resume(id)` and awaits COMPLETED instead of asserting the post-startup resting state.
- **Fix (test — the test controls the pref that overwrites the state it asserts; assertions unchanged):** `core-engine/src/test/java/com/dreamsofts/neodm/engine/QueueHarnessTest.kt` — `k().engineSettings.setSmartDownload(false)` immediately before `buildEngine(scope2)`, with a CI-24 comment (why, the T048 vs SmartResumeTest split, and that the kit is fresh per test so the pref cannot leak). With the pref off, engine 2's reconcile rests the rows at PAUSED and they stay paused; promotion still starts the 2 QUEUED rows, and the `after` order assertion (which includes COMPLETED rows) still holds. The ON behaviour stays pinned by `SmartResumeTest`.
- **Verified:** the kill test now takes **1.435 s** (v1) / **1.494 s** (v4 repeat) instead of 121.4 s.

### 2. RetryHarnessTest connection-limit — the engine bound a connection-limit 403 with the 429 wall-clock gate

- **How the failure was located:** the two delays `[2433, 2408]` are attempt-0 retry backoffs (2000 ms ± 25% jitter = [1500, 2500]) — but a 403 can never produce a backoff through the classifier: 403 → HOST_LIMIT (sibling transferring) or AUTH_EXPIRED (refresh flow, no retry episode). So the delays are not retry backoffs at all. They are the host-gate waits.
- **Root cause (production):** the parallel supervisor's `HostLimit` branch (`EngineImpl.kt`, `SegmentOutcome.HostLimit`) records a 5 s host bind for EVERY host-limit outcome: `hostWaitRegistry.record(outcome.host, RATE_LIMIT_BACKOFF_MS)` (`RATE_LIMIT_BACKOFF_MS = 5_000L`). Every segment attempt — including the stranded-guard relaunch — calls `awaitHostGate(url)` first (`segmentAttempt`, line 4135). Sequence on a fast runner: segments 2,3 get 403 → HOST_LIMIT (correct, no retry consumed) → 5 s bind recorded at ~T0 → segments 0,1 trickle to completion in ~2.56 s (1 MiB at 8 KiB / 20 ms) → stranded guard relaunches segments 2,3 at ~T0+2.57 s → each awaits the remaining ~2.4 s of the bind → `k().delays = [2433, 2408]`. The arithmetic is exact: 5000 − 2567 = 2433, 5000 − 2592 = 2408, and the CI test time (2.67 s) matches the trickle duration. On a slow runner the trickle stretches past 5 s, the bind expires before the relaunch, and the same test passes — the test's pass/fail depended on machine speed, which is why it passed on run 46924327669 and failed on 46939079433.
- **Why the bind is wrong for a 403:** a 403 is a CONNECTION limit, not a rate limit — it clears when a connection frees (the stranded guard relaunches once the siblings finish). The 5 s bind is documented in its own comment as a 429 behaviour ("a headerless 429 binds the host for 5 s in the host gate (the 2.4 evidence rule), the same way a Retry-After does"). Applying it to 403s is a category error, and it costs up to 5 s of real resume delay in production after every connection-limit refusal. The 403 relaunch needs no bind to terminate safely: a second 403 with no siblings transferring classifies AUTH_EXPIRED (refresh flow, terminal without a refresher), so there is no relaunch loop.
- **Fix (production, one condition):** `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — the bind is now skipped when `outcome.signal == "FORBIDDEN_403"` (the signal both 403-HostLimit producers hardcode, `segmentAttempt` + `fetchSegmentSlice`). The 429/503 bind (`"RATE_LIMITED_429"`) and the reset bind (`"CONNECTION_RESET"`) are unchanged, as are the Retry-After recordings (`recordRetryAfterMs`, probe path), the learned-limit evidence (`hostHistory.recordEvidence`), the per-run cap (`observedHostLimits`), and the `HostLimitEvidence` emission. The test's assertion (`delays.isEmpty()`) is unchanged — the engine now honours the rule it states ("no backoff delay and no re-queue wait").
- **Verified:** the connection-limit leg still takes ~2.69 s (same fast trickle) but `delays` is now empty.

## Scoped verification results (all counts parsed from JUnit XML with ElementTree; XML freshness verified by mtime)

| Run | Scope | Result |
|---|---|---|
| `cifix24-q1.log` | `:core-engine` `QueueHarnessTest` — BEFORE fix #1 | 9 tests, **1 failure** (kill, 121.398 s) — reproduced |
| `cifix24-r1.log` | `:core-engine` `RetryHarnessTest` — BEFORE fix #2 | 26 tests, **1 failure** (connection-limit, delays=[2435, 2409]) — reproduced |
| `cifix24-v1.log` | `:core-engine` `QueueHarnessTest` + `RetryHarnessTest` — AFTER both fixes | **9/0 + 26/0** — BUILD SUCCESSFUL in 1m 37s (kill 1.435 s, connection-limit 2.689 s) |
| `cifix24-v2.log` | `:core-engine` neighbours: `HostLimitsHarnessTest` + `SmartResumeTest` + `ResumeHarnessTest` | **3/0 + 4/0 + 10/0, 4 skipped** — BUILD SUCCESSFUL in 48s |
| `cifix24-v3.log` | `:core-engine` neighbours: `EngineFaultTest` + `ErrorHarnessTest` (delays assertions incl. the 429 Retry-After leg) | **18/0, 9 skipped + 8/0** — BUILD SUCCESSFUL in 28s |
| `cifix24-v4.log` | `:core-engine` `QueueHarnessTest` + `RetryHarnessTest` — repeat, `--no-build-cache` | **9/0 + 26/0** — BUILD SUCCESSFUL in 1m 3s (kill 1.494 s, connection-limit 2.693 s) |

- **Totals across the 7 classes: 78 tests, 0 failures, 13 skipped.** Every skip is pre-existing and matches CI exactly (CI: `ResumeHarnessTest` 10/0/4, `EngineFaultTest` 18/0/9; all other classes 0 skipped). No skip was added.
- **No 3rd failure appeared** in any run. No test was deleted, weakened, or skipped.
- **On load:** neither fix is a timing tweak. Fix #1 removes the microsecond race window entirely (with smart resume off the rows cannot leave PAUSED except by an explicit resume). Fix #2 removes the wall-clock gate for 403s entirely (the relaunch never awaits a bind on any machine). Both are verified by two consecutive green runs at the same fast timings that failed on CI (kill ~1.5 s, connection-limit ~2.7 s) — the fast path that exposed both failures. No load proof is claimed beyond that.

## Files changed

Production (1 file):
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — the `HostLimit` branch skips the 5 s host bind for `"FORBIDDEN_403"` signals (fix #2); 429/reset bind, Retry-After recording, learned-limit evidence, per-run cap, and event emission unchanged.

Test (1 file):
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/QueueHarnessTest.kt` — the kill test sets `smartDownload(false)` before building engine 2 (fix #1); assertions unchanged.

## Notes for the parent (one push + one CI run)

- The `:core-engine` full suite was NOT run locally (459 tests; scoped runs only per the lane rules). The 7 classes above cover both fixes plus their direct neighbours (host-limit real scenario, smart resume both legs, kill/restart sibling, and every delays-assertion class). The remaining `:core-engine` classes are untouched by these two changes (the engine change is one condition in the `HostLimit` branch; the test change is inside one test method).
- Run logs left in `~/workspace` (not in the repo): `cifix24-q1.log`, `cifix24-r1.log`, `cifix24-v1.log`, `cifix24-v2.log`, `cifix24-v3.log`, `cifix24-v4.log`; CI job log `cifix24-job-log.txt`; CI reports `cifix23b-reports/` (parent-provided).
- After CI green: rebuild the Beta.6 APK from the fixed tree (same version, new md5) so the phone test covers the fixes, per the standing note.
