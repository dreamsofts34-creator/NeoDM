# Compile gate — 2.5 speed limiter (T030)

**Date:** 2026-11-27 | **Spec:** `008-phase-2-5-to-2-13-combined` | **Tasks:** T004, T006, T014, T016–T030

All three quickstart §1 commands pass (sandbox recipe, `run-build.sh`):

| Command | Result | Log |
|---|---|---|
| `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin` | BUILD SUCCESSFUL in 2m 1s, 94 tasks (17 executed), exit 0 | `compile-2-5-main.log` |
| `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin` | BUILD SUCCESSFUL in 1m 26s, 56 tasks (4 executed), exit 0 | `compile-2-5-test.log` |
| `assembleDebug` | BUILD SUCCESSFUL in 1m 33s, 332 tasks (22 executed), exit 0 | `compile-2-5-assemble.log` |

## What the gate covered

- Production code: `ThrottledSource` wiring at both read sites, the
  `SpeedLimiter` lifecycle (runWorker apply + finally prune), the
  `setDownloadSpeedLimit` API + targeted repository write, the
  `EngineSettings` observers, the three watchdog liveness inputs,
  `AppPresenceProvider` + Hilt bindings, `EngineTestKit`
  `presenceProvider` seam.
- Test code (compile-checked only, NOT executed — the combined gate
  runs them): `TokenBucketTest`, `ThrottledSourceTest`,
  `SpeedLimiterHarnessTest` (12 tests), `MigrationTest` v2→v3,
  `DataTest.FakeDownloadDao` (new DAO member).

## Fixes during the gate (compile-only, no behaviour change)

1. `DataTest.FakeDownloadDao` did not implement the new
   `DownloadDao.setSpeedLimitBytesPerSec` — added the member throwing
   `UnsupportedOperationException`, like the other unused members.
2. `SpeedLimiterHarnessTest.awaitRowAtLeast`: the `withTimeout` lambda
   ended in a `while (true)` of type `Unit`, mismatching the expected
   `Pair<Long, Long>` — restructured to a nullable-result loop whose
   tail is the `Pair`.

**Verdict:** GREEN — 2.6 may start. No test suite was executed in this chunk (owner workflow: testing once, after the full Phase 2 build).
