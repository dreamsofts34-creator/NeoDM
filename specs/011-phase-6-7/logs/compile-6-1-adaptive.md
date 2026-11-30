# Chunk 4 — 6.1 AdaptiveController — compile gate (T034–T039)

> Name note: the task text names this record `compile-6-1.md`, but
> that file is already Chunk 1's compile record (Foundational,
> T009–T016). This record lives at `compile-6-1-adaptive.md` so the
> Chunk 1 proof is not overwritten. The 6.4 record is
> `compile-6-4.md` (per the task text for T045).

Gate: quickstart.md §1 set (all main + test compiles + `assembleDebug`),
run via the lane-6 isolated script (`sandbox/run-build-lane6.sh`,
private sandbox copy + gradle-home-lane6, daemon 1280m / Kotlin 640m,
`--max-workers=1`). One Gradle build at a time on this cell.

## Attempt history

- **Attempt 1** (`logs/chunk4-gate-6-1.log`, BUILD FAILED 1m 34s):
  `:core-engine:compileDebugKotlin` — `EngineImpl.kt:4244 Unresolved
  reference 'controller'`. The `maybeEmit` call lives inside
  `streamIntoSegment`, not `segmentAttempt`. **Fix:** threaded the
  controller through `streamIntoSegment` (signature + both call sites).
- **Attempt 2** (`logs/chunk4-gate-6-1-attempt2.log`, BUILD FAILED 1m 42s):
  `EngineImpl.kt:4461 Unresolved reference 'controller'`. The second
  `streamIntoSegment` call site is inside `fetchSegmentSlice`, a
  different function. **Fix:** threaded the controller through
  `fetchSegmentSlice` (signature + its call site).
- **Attempt 3** (`logs/chunk4-gate-6-1-attempt3.log`, BUILD FAILED 1m 46s):
  `EngineImpl.kt:4344 Unresolved reference 'controller'`. The
  `fetchSegmentSlice` call site is inside `handleRangeIgnored`, another
  function. **Fix:** threaded the controller through
  `handleRangeIgnored` (signature + both call sites at :3909/:3998).
  After the fix, every call site of `runSegment` / `segmentAttempt` /
  `streamIntoSegment` / `fetchSegmentSlice` / `handleRangeIgnored` /
  `maybeEmit` was re-verified as threaded.
- **Attempt 4** (`logs/chunk4-gate-6-1-attempt4.log`, BUILD FAILED 3m 28s):
  All main compiles green (`:core-engine`, `:core-data`,
  `:core-network`, `:core-runtime`, `:automation`, `:mcp`, `:app`,
  `:harness`). Only failure: `:core-engine:compileDebugUnitTestKotlin`
  — `NiaAdaptiveTest.kt:110 Suspend function 'setNiaEnabled' can only
  be called from a coroutine`. **Fix:** `NiaAdaptiveTest.start()` made
  `suspend fun`; `NiaHealthTest.setUp()` wraps `setNiaEnabled(true)` in
  `runBlocking` (the opted-out leg overrides to false inside its own
  `runBlocking`).
- **Attempt 5** (`logs/chunk4-gate-6-1-attempt5.log`):
  **BUILD SUCCESSFUL in 5m 2s, 439 actionable tasks, GATE_EXIT:0.**
  All main + test compiles green, `assembleDebug` green, no dex OOM.
  (Attempt 5 also carries the 6.4 code — see `compile-6-4.md`; this
  record covers the 6.1 side.)

## Verdict

**6.1 compiles green.** Controller pure + tested, planner hooked via
the engine's per-run cap, `host_history` untouched by 6.1 (the
controller writes nothing to it — the A/B test diffs the row
before/after). The combined Phase 6–7 gate runs the tests
(`NiaAdaptiveTest`, `AdaptiveControllerTest`); they are written, NOT
executed, per the gate rule.

## Judgement calls (owner-delegated, recorded)

- **T037 hook point:** `SegmentPlanner.kt` itself was NOT edited — it
  is a pure object called before the run/controller exists. The
  controller is created once per run in `runSegmentWorkers` (when
  `niaEnabled`) and its live count joins the initial cap and the
  `trySteal` / relaunch `effectiveCap` minOf terms. The plan §2 itself
  says "apply decisions through the engine's per-run cap".
- **T038 registration:** tasks.md says "register them and bump the
  registry count", but `ScenariosDocTest` asserts the registry and
  SCENARIOS.md list exactly the same 28 scenarios
  (`EXPECTED_COUNT = 28`), and the plan §2 says "register via
  `Main.kt:133` `extra` pattern". Followed the plan: `NiaScenarios`
  registered in `Main.kt` `extraScenarios` (FR-010 documented
  extension pattern, same as Media/Manifest/SignedPlaylist);
  `EXPECTED_COUNT` stays 28.
- **Headerless 429:** when no Retry-After was recorded, the 429 branch
  records the 5 s default (`DEFAULT_RATE_LIMIT_BACKOFF_MS`) into
  `hostWaitRegistry`, so the host gate (`awaitHostGate`) enforces "no
  new connection until back-off expires". The supervisor does NOT zero
  the cap or block relaunches — a zero cap with no live workers would
  deadlock it on `results.receive()`. This extends FR-013.
- **Fast-host A/B time bound:** the 2× bound applies to the fake's
  256 MiB file only; the real leg (64 MiB gate file) asserts completion
  + hash + zero evidence and records times without asserting a ratio.

## What T034–T039 covers

- `AdaptiveController.kt` (`:core-engine`): pure policy, no I/O/Room/
  Android; ctor `(startingCount, ceiling, nowMs)`; `@Volatile`
  `currentConnections`, `windowThroughput`, `flatWindows`,
  `backoffUntilMs`, `lastDecisionReason`; `Decision` sealed interface
  (Added/Held/Reduced/WarmingUp). Window = mean of last 2 samples; rising
  (>= 5%) adds exactly 1 per window up to ceiling; 2 consecutive flat
  windows latch hold; 429 → count −1 (floor 1) + back-off (default 5 s);
  throughput alone never lowers the count. `@Synchronized` methods.
- `EngineImpl.kt` hook: controller per run when `niaEnabled`; initial
  cap, `trySteal` + relaunch caps, 429 feed + default back-off into the
  host gate; throughput fed via `maybeEmit(..., controller)` threaded
  through `launchWorker → runSegment → segmentAttempt →
  streamIntoSegment` and `segmentAttempt → handleRangeIgnored →
  fetchSegmentSlice → streamIntoSegment` (all `controller:
  AdaptiveController? = null` defaults; NIA OFF = null, exact pre-6.1
  behaviour).
- `NiaScenarios.kt` (`:harness`): `nia-weak-host` (limit 4, 5th+ → 429
  + `Retry-After: 1`, first four throttled 4 MiB/s), `nia-fast-host`
  (per-connection 16 MiB/s throttle — per-connection fairness so the
  aggregate scales with count), `nia-killed-link` (every request 404
  — 404 chosen deliberately: 403 is ambiguous and maps to UNKNOWN,
  never false DEAD). Registered in `Main.kt` `extraScenarios`; fake
  mirrors in `FakeHarness.serveScenario` + own `niaWeakActive` counter
  (separate from `concurrentRequests`, so NIA legs never disturb the
  `connection-limit` T024 assertions).
- Tests: `AdaptiveControllerTest.kt` (T035, pure policy, fake clock);
  `NiaAdaptiveTest.kt` (T034, A/B + contract legs — weak-host evidence
  exactly 4 adaptive vs exactly 28 fixed-32, peak == 8; row settles at
  limit 4; clean fast run 8 → 9; pre-seeded limit-4 caps adaptive at
  peak ≤ 4, zero evidence; slow-but-clean 8 → 9; NIA OFF peak == 32).
