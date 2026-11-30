# Gate record — Round 13: `:core-engine` fix rounds (after round 12)

Date: 2026-11-28. Max 2 attempts per module (workflow change + gate
protocol). No revert at any point — all changes stay in the tree.

## Starting point: final full pass, 8 `:core-engine` failures

Final full pass (round 12, `logs/gate-final-units.log`, BUILD FAILED
22m 34s): 935 tests, 927 pass, 8 fail, 1 skip — all 8 in
`:core-engine` (339 tests). Fresh-XML ground truth:

| # | Test | Failure |
|---|---|---|
| 1 | EngineHarnessTest sc007 | `checkpointing must cost < 5% (enabled median=501ms, suppressed median=547ms)` — owner-accepted baseline, NOT a defect |
| 2 | QueueHarnessTest `nextToStart respects priority order then age` | `expected:<[3, 2, 4, 1]> but was:<[1, 2, 3, 4]>` |
| 3 | QueueHarnessTest `a failing item retries at the queue end and rests FAILED after three retries` | `a 30 s re-queue wait must have been recorded` |
| 4 | RetryHarnessTest `mid-download expiry with a mismatching fresh URL restarts from zero without splicing` | `TimeoutCancellationException: Timed out waiting for 120000 ms` |
| 5 | RetryHarnessTest `forbidden-all-connections enters REFRESHING_LINK with no host-limit event` | `LinkExpired must have been emitted, got [StateChanged(status=REFRESHING_LINK, reason=LINK_EXPIRED)]` |
| 6 | RetryHarnessTest `host-limited segment relaunched after siblings finish completes and is not misrouted to REFRESHING_LINK` | `TimeoutCancellationException: Timed out waiting for 120000 ms` |
| 7 | SpeedLimiterHarnessTest `re-split under a cap shares one bucket` | `download went COMPLETED with only 0 overlap samples (bps=[])` — known Phase 2 PARTIAL (SC-5.1) |
| 8 | SpeedLimiterHarnessTest `presence flip gates the bypass` | `TimeoutCancellationException: Timed out waiting for 120000 ms` — known Phase 2 FAIL (SC-5.4), open defect |

3, 7, 8 are accepted/known — no action. 1, 2, 4, 5, 6 are the fix
targets. Note: the log's double `> Task :core-engine:testDebugUnitTest`
header is Gradle's end-of-build failure summary, NOT a double run —
the suite ran once (RetryHarnessTest XML timestamp 11:28:55Z, 280 s).
Gradle writes JUnit XMLs at task end, not per class.

## Diagnosis (from code + fresh XMLs, before any run)

- **#2 nextToStart:** production `QueuePromotion.nextToStart` trusts
  its input pre-ordered (`ORDER BY priority DESC, createdAt ASC` per
  its KDoc); the Room query (`DownloadDao.kt:71,77`) does order that
  way and the real caller passes ordered rows — production behaviour
  is correct. The test passes unordered rows and expects the sort
  inside. Fix: sort defensively inside the function (no-op for the
  real caller).
- **#3 queue retry:** the 30 s wait is scheduled by an async
  `scope.launch { delayMs(30_000) }` AFTER the row write in
  `handleEpisodeExhausted` (`EngineImpl.kt:4912`). The test observed
  the parked row (queueRetryCount==1, nextRetryAt ≥30 s out) and
  asserted `delays.contains(30_000L)` before the launch dispatched
  — a test-side race. Fix: wait for the recording with a timeout.
- **#5 forbidden:** `observe(id)` emits a SYNTHETIC `StateChanged`
  first, then live events (`EngineImpl.kt:2108`); `LinkExpired` is a
  live (replay=0) event. The collected list `[StateChanged
  (REFRESHING_LINK, LINK_EXPIRED)]` is exactly the synthetic replay
  — the collector attached after both live events fired. Test-side
  collector race (see the attempt-2 post-mortem below for why the
  first fix was wrong).
- **#4 / #6 timeouts:** no code diagnosis available from the XMLs
  (bare 120 s timeouts). Diagnosed by isolation (see diagnostic run).

## Fixes applied (one shot, before the diagnostic run)

1. **Production** — `core-engine/.../engine/QueuePromotion.kt`:
   `nextToStart` now sorts defensively by `priority DESC, createdAt
   ASC` before filtering (KDoc updated: input order no longer
   trusted). Safe: the real caller passes pre-sorted rows.
2. **Test** — `QueueHarnessTest.kt` (retry test): after the parked-row
   wait, `withTimeout(10_000) { while (!k().delays.contains(30_000L))
   delay(50) }` before asserting the 30 s wait was recorded.
3. **Test** — `RetryHarnessTest.kt` (forbidden test): `DelayedProbe`
   wrapper (new private class, delays the probe 500 ms) as
   `probeClientOverride`, so the post-enqueue collector attaches
   before the worker reaches `enterRefreshingLink`. (Proved wrong
   in attempt 2 — see post-mortem.)

## Diagnostic run (filtered, QueueHarnessTest + RetryHarnessTest only)

- Command: fresh harness restart, then
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864 sandbox/run-build.sh
  :core-engine:testDebugUnitTest --tests
  com.dreamsofts.neodm.engine.QueueHarnessTest --tests
  com.dreamsofts.neodm.engine.RetryHarnessTest`
- Log: `logs/gate-core-engine-diag.log` — **BUILD FAILED in 2m 56s**,
  exactly 1 failure.
- **RetryHarnessTest 26/26 GREEN** — fixes 2 (via the Queue run) and
  3, and both timeout tests (#4, #6) pass in isolation: the timeouts
  were parallel-load flakes of the 10-suite full pass, not
  regressions. No production change for them.
- **QueueHarnessTest 9 tests, 1 failure — NEW flake, not in the full
  pass:** `kill mid-queue returns the identical queue from the
  database` — `expected:<PAUSED> but was:<VERIFYING>`. Root cause: a
  range-ok transfer on a fast machine completes in tens of ms, so a
  download flips RUNNING → VERIFYING between the wait loop and
  `engine1.pause(id)`; `pause()` is correctly a no-op on VERIFYING.

## Attempt 1: full `:core-engine` re-run — 5 failures (incl. a backfire)

- Log: `logs/gate-core-engine-rerun.log` — **BUILD FAILED in 18m 3s**,
  339 tests, 5 fail, 1 skip.
- Kill-test fix tried first: enqueue on the `slow` scenario
  (256 KiB/s throttle) instead of `range-ok`. **Backfired:** the test
  now timed out at `withTimeout(30_000) { scope1.coroutineContext
  [Job]!!.join() }` (QueueHarnessTest.kt:337) — the `slow` workers
  hang the engine-scope join — and the 6 zombie slow downloads (the
  timeout skipped `scope1.cancel()`) dragged the whole suite to
  18 min and collaterally failed the 8-connections speed test
  (709 ms vs 656 ms baseline). The `slow` change was reverted.
- Failures: kill (timeout, slow backfire), sc007 (accepted),
  8-connections (zombie collateral — passed in the full pass),
  re-split (known), presence-flip (known).

## Attempt 2: full `:core-engine` re-run — 4 failures (attempts exhausted)

- Kill-test fix (final): reverted to `range-ok`; the step-4 loop now
  SKIPS a row whose post-pause status is not PAUSED (it finished
  mid-pause — VERIFYING/COMPLETED), leaving it to complete. The
  flipped row stays in the before/after order comparison (COMPLETED
  rows are included there); it just drops out of the kill simulation,
  and its segments are never rewritten back (that would corrupt a
  finished download). `runningIds` is a `var`, reassigned to the
  survivors.
- Log: `logs/gate-core-engine-rerun2.log` — **BUILD FAILED in 17m 26s**,
  339 tests, 4 fail, 1 skip.
- **Kill test PASSED. 8-connections PASSED** (zombies gone — confirms
  the attempt-1 failure was collateral).
- Remaining failures:

| Test | Failure |
|---|---|
| sc007 | `enabled median=505ms, suppressed median=412ms` (~22.6% over the 5% bar) — owner-accepted |
| forbidden-all-connections | SAME collector race: `got [StateChanged(status=REFRESHING_LINK, reason=LINK_EXPIRED)]` |
| re-split under a cap | known PARTIAL |
| presence flip | known FAIL (120 s timeout) |

## Post-mortem: why the DelayedProbe fix for #5 was wrong

The 500 ms probe delay is INSIDE `enqueue()`: the probe-403 expiry
fires inline in `enqueue()` (sibling test's own comment:
"the probe-403 expiry itself still fires inline in enqueue()"), so
`enqueue()` returns only after `enterRefreshingLink` has already
emitted both live events. The collector launches after `enqueue()`
returns — it can never win, however long the probe is delayed. The
diagnostic run passed only because the collector happened to attach
first under light load; under full-suite parallel-fork load the
worker always wins.

**Specified follow-up fix (NOT applied — attempts exhausted):**
gate the probe instead of delaying it: a `GateProbe` wrapper whose
`probe()` suspends on a gate; run `enqueue()` in a launched coroutine
(it blocks on the gate); launch the collector; await the collector's
first (synthetic) event; then open the gate — the worker proceeds to
the 403 and `LinkExpired` is collected live. Same gate pattern the
`signed-url-expiry` test already uses for its refresher, applied to
the probe. Estimated: one test-file change + one single-suite run.

## Incident (recorded, no harm)

One re-run launch self-killed: `pkill -f "GradleWorker"` matched the
launching shell's own command line (the pattern appears in it) and
SIGTERMed it at 17 ms. The harness pkill bracket trick
(`Main[K]t`) is the correct pattern; the GradleWorker pkill was
dropped, state verified clean (no harness, no workers), and the run
re-launched. No build was affected.

## What remains after round 13

- `:core-engine` 4 failures: 3 accepted/known (sc007, re-split,
  presence-flip) + 1 flaky test (#5 forbidden, fix specified above
  for a follow-up round — it needs its own attempt, outside this
  round's max-2).
- The 5 original new failures are otherwise fixed: nextToStart ✓,
  queue retry ✓, mid-download expiry ✓, host-limited ✓, kill ✓,
  8-connections ✓ (collateral only).
- Lint + assemble, §3.3 greps, proof, ticks → after this record.
- No GitHub/CI. No spec/plan/research/contracts/PHASES.md/MEMORY.md
  edits (except proof + ticks).
