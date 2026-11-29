# Follow-up fix record — `RetryHarnessTest forbidden-all-connections`

Date: 2026-11-28. One test-file change, no revert (owner order
2026-11-28 15:50: fix all at once, keep all changes in the tree).
Max 2 attempts; 1 attempt spent on the fix, 1 on the full-suite
confirmation. No proof.md / tasks.md / PHASES.md / MEMORY.md edits.
No GitHub / CI. No other modules.

## Starting point

Gate closed 2026-11-28 at 935 tests: 927 pass, 8 fail, 1 skip.
Round 13 brought `:core-engine` to 4 failures (report:
`logs/gate-round13-core-engine-report.md`): sc007 (owner-accepted),
forbidden-all-connections (flake, fix specified), re-split under a
cap (known PARTIAL SC-5.1), presence flip (known FAIL SC-5.4).

## The specified fix — applied exactly as written

Read the round-13 post-mortem first and verified the mechanism
from source before writing anything:

- `EngineImpl.enqueue()` (`EngineImpl.kt:1704`) inserts the row
  (QUEUED → PROBING) and only then calls `probeWithRetry()`; on a
  probe 403 (`isAuthExpiredReason`) it calls `enterRefreshingLink`
  inline and returns. `LinkExpired` is a live (replay=0) event, so
  it fires before `enqueue()` returns the id — a post-enqueue
  collector can never win, however long the probe is delayed. The
  `DelayedProbe` attempt proved this.
- `observe(id)` (`EngineImpl.kt:2108`) emits a synthetic
  `StateChanged` first (from the DB row), then live events.
- The row exists in the repository with status PROBING while the
  probe is gated, and `EngineTestKit` uses a fresh
  `InMemoryRepository` per kit — so the id is discoverable by
  polling `repository.getByStatus(PROBING)` with no stale-row risk.
- `probeWithRetry` (`EngineImpl.kt:5777`) does not retry a 403, so
  the gated probe is awaited exactly once.

Change (test-only, one file):
`core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`

1. `DelayedProbe` (500 ms wall-time delay) replaced by `GateProbe`:
   `probe()` suspends on a `CompletableDeferred<Unit>` gate before
   delegating.
2. The forbidden test now runs `enqueue()` in an `async` coroutine,
   polls the repository for the PROBING row to learn the id, launches
   the collector on `observe(id)`, awaits the collector's first
   (synthetic) event, then opens the probe gate — the 403 fires and
   `LinkExpired` is collected live. `assertEquals(id,
   enqueueJob.await())` pins the discovered id to the returned one.
   Added `import kotlinx.coroutines.async`; `delay` import still used
   (15 call sites elsewhere in the file).
3. No production code touched.

## Attempt 1 — `RetryHarnessTest` only: GREEN

- Fresh harness restart (200 on `/__harness/connections`), then
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864 sandbox/run-build.sh
  :core-engine:testDebugUnitTest --tests
  "com.dreamsofts.neodm.engine.RetryHarnessTest"`.
- Log: `logs/gate-forbidden-followup-attempt1.log` — **BUILD
  SUCCESSFUL in 2m 18s**, exit 0.
- Fresh XML ground truth:
  `TEST-com.dreamsofts.neodm.engine.RetryHarnessTest.xml`
  (timestamp 2026-11-28T12:48:11Z): **26 tests, 0 failures,
  0 errors, 0 skipped**.

## Attempt 2 — full `:core-engine:testDebugUnitTest`: 2 failures

- Fresh harness restart (200), then the full suite.
- Log: `logs/gate-forbidden-followup-attempt2.log` — **BUILD FAILED
  in 17m 2s**, exit 1.
- Fresh XML ground truth (all suites, 339 tests total):
  **336 pass, 2 fail, 1 skip.**

| Test | Result |
|---|---|
| `forbidden-all-connections` (RetryHarnessTest) | PASS — 26/26, 0 failures, under full-suite parallel load (XML timestamp 2026-11-28T13:01:16Z) |
| sc007 (EngineHarnessTest) | PASS this run (4.672 s) — the checkpoint-cost measurement is timing-sensitive; it passed 2 of 10 live runs in Phase 2.3, so a pass here is within its known variance, not a fix |
| SpeedLimiterHarnessTest `re-split under a cap shares one bucket` | FAIL — `download went COMPLETED with only 0 overlap samples (bps=[])` — known PARTIAL (SC-5.1), not chased |
| SpeedLimiterHarnessTest `presence flip gates the bypass` | FAIL — `TimeoutCancellationException: Timed out waiting for 120000 ms` — known FAIL (SC-5.4), not chased |

The brief expected 3 remaining failures (sc007 + the two
SpeedLimiter ones); the actual count is **2**, because sc007
passed this run. Nothing was forced to 3 — the XMLs say 2.

## Tree state (kept, no revert)

- Only `RetryHarnessTest.kt` changed (GateProbe + test rewrite +
  `async` import; `DelayedProbe` removed — only a comment still
  mentions it, as the historical record of the failed attempt).
- No production sources touched. Harness left running and alive
  (200).

## What remains

- `:core-engine`: 2 failures, both known SpeedLimiter items
  (SC-5.1 PARTIAL, SC-5.4 FAIL) — accepted/known, not chased here.
- The gate's other 6 failures from the round-12 full pass (outside
  `:core-engine`) are untouched by this round; the combined 935-test
  total was not re-run, so no new combined total is claimed.
- sc007 remains owner-accepted as a baseline (5% bar stays the
  Phase 8 target); a single passing run does not close it.
