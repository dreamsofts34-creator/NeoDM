# 2.8 Execution ladder (T071–T081) — compile record

Date: 2026-11-27. Chunk 8 of the combined Phase 2 build (spec 008).
Rule: compile checks only — no test suite was executed. Tests were
written; they run in the combined Phase 2 gate.

## Gates (all green)

| Gate | Command (via `sandbox/run-build.sh`) | Result |
|------|--------------------------------------|--------|
| 1. Main sources | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin` | **BUILD SUCCESSFUL in 1m 17s** — `compile-2-8-main.log` (2nd run; 1st run failed, see below) |
| 2. Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin` | **BUILD SUCCESSFUL in 1m 23s** — `compile-2-8-test.log` (4th run; runs 1–3 failed, see below) |
| 3. Assemble | `:app:compileDebugUnitTestKotlin assembleDebug` | **BUILD SUCCESSFUL in 3m 40s** — `compile-2-8-assemble.log` |

No schema JSON was regenerated (no migration in 2.8), so the
rsync `--delete` lesson did not apply.

## Failures found and fixed properly (compile gate only)

1. **Main run 1 — `UidtScheduler.kt:46`, `setEstimatedNetworkBytes`.**
   The API takes **two** longs, `setEstimatedNetworkBytes(long
   downloadBytes, long uploadBytes)` (since API 28; confirmed by
   `javap` on `android-36/android.jar` and the Android reference).
   The chunk had called it with one argument. Fixed in
   `RealUidtScheduler`: `setEstimatedNetworkBytes(estimated, 0L)` —
   a download manager only downloads, so the upload figure is 0.
   The `UidtScheduler` seam keeps one parameter (download bytes).
2. **Test run 1 — Dagger `MissingBinding` (4 errors).**
   `UidtHost`, `WorkChunkHost`, `BootHandler` had `@Inject`
   constructors with test-seam parameters Dagger cannot provide
   (`Int sdkInt`, `Long stallWindowMs`, `() -> Long nowMs`,
   `CoroutineScope scope`). Fixed the way `EngineModule` does it:
   the three hosts are now provided by `@Provides` methods in
   `AppModule` (`provideUidtHost`, `provideWorkChunkHost`,
   `provideBootHandler`); the constructors keep their seams for
   tests. `ExactAlarmHost`/`FgsHost` keep `@Inject` (all params
   injectable).
3. **Test run 2 — Dagger `MissingBinding` on `Flow<ChunkWorkState>`.**
   Kotlin emits `Flow<? extends ChunkWorkState>` at the injection
   site vs `Flow<ChunkWorkState>` at the provider. Fixed with
   `@JvmSuppressWildcards` on the type usage in
   `provideWorkChunkHost`'s parameter (`Flow<@JvmSuppressWildcards
   ChunkWorkState>`). (A first attempt — the annotation on the
   parameter itself — was rejected: `WRONG_ANNOTATION_TARGET`.)
4. **Test run 3 — two test-compile errors.**
   - `ExactAlarmHostTest.kt:58`: `ExactAlarmHost` took the concrete
     `FgsHost`; the test passes a fake implementing `ExecutionHost`.
     Fixed in production code: the constructor now takes
     `ExecutionHost` (the interface) — the correct design, since the
     host fires an `ExecutionHost`.
   - `ForbiddenPermissionsTest.kt:46`: `Assert.fail()` returns
     `Unit`, so the Elvis made `projectRoot` type `Any`. Fixed with
     `throw IllegalStateException(...)` (type `Nothing`) + an
     explicit `File` annotation; the now-unused `fail` import was
     removed. A platform-type warning on `System.getProperty` was
     then fixed with `requireNotNull` (verified gone: the assemble
     log has no mention of the file).

## Warnings

- One pre-existing warning remains in `ModuleSetTest.kt:80`
  (nullable-receiver call) — not touched by this chunk, left as is.
- No warnings from any 2.8 file in the final runs.

## What was built (T071–T081)

- **T071/T072 (US-8.1):** `UidtHost` — one UIDT job (`UIDT_JOB_ID = 1`)
  for the whole engine on API 34+; first schedule without an
  estimate, re-schedule on the same id with
  `setEstimatedNetworkBytes(remaining, 0)` whenever the Room-derived
  remaining-bytes figure changes (`RoomDownloadTotalsSource`); stop
  cancels the job + finishes the `JobService` + cancels the
  notification. `DownloadJobService` (`JobService`,
  `onStartJob` registers finish callback + returns true,
  `onStopJob` → no-op `UidtJobCallbacks`, returns false),
  `UidtJobState`, `UidtProgressNotifier`/`SystemUidtProgressNotifier`
  (ongoing notification, channel `neodm_downloads`, id 2),
  `UidtScheduler` seam + `RealUidtScheduler`.
- **T073:** `HostSelector` (pure: 34+ → UIDT, 29–33 → FGS) +
  `FgsHost` (Phase 1 `ServiceExecutionHost` moved to `execution/`
  and renamed, same contract) + `DownloadService.onTimeout`
  checkpoints via the engine (pauses every RUNNING download — pause
  commits fsync + checkpoint first — then `stopSelf()`).
- **T074/T075 (US-8.2):** `WorkChunkHost` — unique work
  `neodm-download-chunk`, `Data` carries only the id array
  (`neodm_download_ids`), `NetworkType.CONNECTED`, REPLACE on
  schedule / KEEP on boot re-schedule; one-shot delayed stall check
  (budget + 2 min) + state-change re-checks, tap-to-resume exactly
  once per stall; `ChunkRunner` (resume ids, wait to budget or all
  terminal, pause every id in `finally`); `DownloadChunkWorker`
  (`CoroutineWorker`, chains the next chunk or clears the store,
  `Result.failure()` on unexpected exception — no blind retry);
  `mapStates` fold; `WorkEnqueuer` seam + `RealWorkEnqueuer`;
  `ChunkIdStore` + `EngineSettingsChunkIdStore`
  (`last_chunk_download_ids` settings key, added to the
  `EngineSettings` interface, `DataStoreEngineSettings`, and
  `FakeEngineSettings`). Dependency: `androidx.work:work-runtime:2.12.0`
  (NOT `work-runtime-ktx`).
- **T076 (US-8.3):** `ExactAlarmHost` — `SCHEDULE_EXACT_ALARM`
  only, no grant → fallback runs + no alarm set; `AlarmSource` seam
  + `RealAlarmSource` (`setExactAndAllowWhileIdle`, `RTC_WAKEUP`);
  `ExactAlarmFireHolder` (arm/fire-once/disarm);
  `ExactAlarmReceiver`; `ExactAlarmGuide` (settings-intent builders).
  `ForbiddenPermissionsTest` greps the whole source tree for the two
  forbidden request names (built by concatenation so the test file
  itself holds no literal) — verified by shell grep: no matches.
- **T077:** `AppModule` rewritten (binds for all seams, `@Provides`
  for the host selection, the three hosts, and the chunk work-states
  flow); manifest gains `RUN_USER_INITIATED_JOBS`,
  `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`,
  `DownloadJobService` (exported=false, `BIND_JOB_SERVICE`),
  `BootReceiver` (exported=true, BOOT_COMPLETED),
  `ExactAlarmReceiver` (exported=false); 6 new strings
  (`resume_channel*`, `resume_tap_to_resume_*`,
  `resume_boot_*`).
- **T078:** `Recovery.kt` — no behaviour change (verified it already
  enforces the rule: QUEUED not even fetched, RUNNING → PAUSED,
  others clamped only); pinning comment added (FR-810, contracts
  §4.6–§4.7, T048). Three tests in `RecoveryTest.kt` + `seed()`
  gained an optional `nextRetryAt` param.
- **T079:** `BootHandler` (re-schedule last chunk KEEP + resume
  notification; holds no engine reference — cannot auto-start) +
  `BootReceiver` (ignores non-`BOOT_COMPLETED`, `goAsync()`).
  `ResumeNotifier` seam + `SystemResumeNotifier` (channel
  `neodm_resume`, ids 1001/1002, tap → MainActivity,
  POST_NOTIFICATIONS-denied = silent no-op).
- **T080:** spike results table at `logs/spike-2-0-results-table.md`
  — six questions, all OPEN (device measurements stay open without
  a phone; nothing claimed), per-question conservative branch + what
  measurement would change it, removed promises restated.
- **T081:** this record + the three green gates above.

## Design decisions (owner-delegated, recorded)

1. `ExecutionHost` stays unchanged per plan.md — the probe estimate
   reaches `UidtHost` via Room observation, not a new interface
   method.
2. `WorkChunkHost`/`ExactAlarmHost` implement `ExecutionHost` with
   meaningful start/stop — this is how FR-801's "all three rungs
   behind ExecutionHost" is honoured; the engine's host binding is
   rung 1 only.
3. Boot re-schedules only previously scheduled work via persisted
   ids (never a repository scan — that would start unscheduled
   downloads).
4. `onStopJob` is a deliberate no-op returning false; the UIDT-stop
   protection is 2.3's durable checkpoints.
5. A `DownloadChunkWorker` failure is `Result.failure()`, not a
   blind retry.
6. The chunk stall check is driven by the armed delayed job + state
   transitions + boot; Phase 3.5's scheduler tick will add a
   periodic drive.

## Notes for the combined Phase 2 gate

- `UidtHostTest` asserts the UIDT job is scheduled exactly once
  (second `start()` a no-op) and that the estimate updates on a
  totals change; `WorkChunkHostTest` covers the stall notification
  (once per stall, cleared on RUNNING) and boot KEEP behaviour;
  `ChunkRunnerTest` covers the boundary pause = checkpoint;
  `BootHandlerTest` covers boot re-schedule + notification.
- The T078 engine leg uses a FUTURE `nextRetryAt` to isolate
  `resume()` from `ready()`'s 2.4 auto-start loop (which only
  starts past-due rows); the past-due row's recovery behaviour is
  pinned by the pure-recovery legs. `ready` is private in
  `EngineImpl`, so it cannot be awaited in tests.
- `UidtHostTest`'s totals fake uses `MutableStateFlow` +
  `advanceUntilIdle`; the host's collector runs on its own
  `TestScope`-provided scope in tests.
- The 2.6 chaos leg (injected stall → supervisor reduce) rides
  with the 2.12 chaos set, per the T036 split.
