# Proof — Spec 025 gap: production driver for the download scheduler (UX-15)

Date: 2026-12-03. Lane: scheduler driver (UX-15 follow-up).
Tree: `~/workspace/project-neo` (main head 5dcac84d, 1.0.0-beta.6 build 8, CI GREEN at lane start).

## Root cause (verified in code before fixing)

Per-download schedules persisted but NEVER fired. Three independent facts, all confirmed by reading the tree (no guessing):

1. `DownloadScheduleRunner.evaluate()` (`app/src/main/java/com/dreamsofts/neodm/execution/DownloadScheduleRunner.kt:69`)
   had zero production callers — only `DownloadScheduleRunnerTest.kt` and `SchedulerRunnerTest.kt`
   call it. The class was never instantiated in production: no Hilt provider, no `AppModule` binding.
   Its own KDoc (lines 30–33) states "The caller drives [evaluate] on a tick AND on network
   change" — no such caller existed: no WorkManager periodic job, no alarm, no network-change
   callback drove it.
2. The older `SchedulerRunner.evaluate()` (`SchedulerRunner.kt:47`, queue schedules) was identically
   driverless: never instantiated in production either.
3. The alarm path was doubly dead. `ExactAlarmHost.scheduleExact()` — the only call that arms the
   fire-holder whose action starts the foreground service — had NO production callers at all.
   The runners' own `AlarmSource.setExact()` calls arm the same `PendingIntent` (request code 3001,
   `ExactAlarmReceiver`) but never arm the holder, so an alarm fired through that path would reach
   `ExactAlarmReceiver` → `ExactAlarmHost.start()` → `fireHolder.fire()` → `false` (nothing armed):
   the alarm fires and nothing happens. The entity (`DownloadScheduleEntity`, all 14 1DM fields),
   the evaluator (`DownloadScheduleEvaluator.isWindowOpen`, overnight windows correct), and the
   `SchedulerEngine` window math were all complete — only the driver was missing.

Consequence: a scheduled row never auto-started or auto-paused. 1DM behaviour (FEATURE_MAP §11):
schedules start/stop at the set times, optionally only on Wi-Fi, with their own speed limit and
retry count, using `SCHEDULE_EXACT_ALARM`.

## Fix — one driver for both runners

New `ScheduleDriver` (`app/src/main/java/com/dreamsofts/neodm/execution/ScheduleDriver.kt`), the
single production caller of both runners' `evaluate()`:

- **Triggers** (all three, in `DownloadService`):
  - service start — `onCreate` (after `engine.awaitReady()`) and every `onStartCommand` re-start
    (covers the exact-alarm fire while the service is already alive);
  - periodic tick — 60 s coroutine loop while the service runs (windows are minute-granular, so an
    edge while the service runs is at most ~60 s late);
  - network change — a `ConnectivityManager.NetworkCallback` (`onAvailable` / `onLost` /
    `onCapabilitiesChanged`) → `onNetworkChanged()`, so a Wi-Fi-only window starts when Wi-Fi
    connects and pauses when it drops without waiting for the tick.
- **Boot re-arm** — `BootHandler` gained an optional `rearmSchedules` seam (wired in `AppModule` to
  `scheduleDriver.rearmAlarms()`): boot re-arms the alarm / fallback tick for the next window
  WITHOUT evaluating — boot re-schedules, it never starts a download.
- **Re-arm after every evaluation** — the driver computes the earliest next window start across
  BOTH schedule sets (pure evaluators: `DownloadScheduleEvaluator.nextWindowStart` +
  `SchedulerEngine.nextWindowStart`) and arms it. This is the authoritative arm: it runs after the
  runners inside one evaluation, so on the shared `PendingIntent` the driver's arm is the last
  writer and the effective trigger is the earliest next window start — including windows that have
  not opened yet, which the runners never arm for.
- **Serialization** — one `Mutex` guards evaluate + re-arm: the runners hold in-memory transition
  state (`openDownloads` / `openQueues`), so overlapping triggers (tick + network + start) must not
  interleave. A runner failure never blocks the other runner or the re-arm (best-effort per step,
  logged to `HealLog`).
- **Wiring** (`AppModule.provideScheduleDriver`): per-download runner reads rows from
  `repository.observeSchedules()` (own row wins over the global row, id 0) and resumes/pauses
  through `engine.resume` / `engine.pause`, speed cap through `engine.setDownloadSpeedLimit`,
  Wi-Fi via `ConnectivityManager`; queue runner reads rows from `QueueRepository` (mapped with the
  same `QueueEntity → QueueSchedule` mapping `MainActivity` uses) and schedules chunks through the
  existing `WorkChunkHost` (which implements `ChunkScheduler`). Evaluator/window logic untouched.
  `DownloadService` takes the driver by Hilt field injection, like the engine.

### Exact-alarm fallback behaviour (stated, not silent)

`ScheduleDriver.rearmLocked()` arms via `ExactAlarmHost.scheduleExact(nextStart)`:

- **Grant present** → exact alarm set, fire-holder armed with the FGS start. When it fires,
  `ExactAlarmReceiver` starts the service, which evaluates. The fallback periodic tick is
  cancelled, so the two drivers never run together.
- **Grant missing** (`SCHEDULE_EXACT_ALARM` not granted) → `scheduleExact` returns `false` and the
  `onFallback` runs: the driver ensures the inexact `ScheduleTickWorker` periodic WorkManager tick
  (`RealScheduleFallbackWork`, unique work `neodm-schedule-tick`, `ExistingPeriodicWorkPolicy.KEEP`,
  15 min — the platform minimum for periodic work). A window edge can then fire up to ~15 min late
  while the service is dead; the in-service tick + network callback still react within ~a minute
  while the service runs. The worker itself is thin glue over `driver.evaluate()` (same pattern as
  `DownloadChunkWorker`); a failed tick is `Result.failure()` with no blind retry — the next
  periodic tick or the next service start re-evaluates.
- **No future window** (no schedules, or all disabled) → no alarm, and the fallback tick is
  cancelled, so no periodic work runs with nothing to drive.

The runners' own `AlarmSource.setExact` calls are left in place (untouched, proven code): they are
redundant-but-harmless — same `PendingIntent`, same trigger time for the window that just opened,
overwritten by the driver's authoritative arm in the same evaluation.

### Known residual gap (not hidden)

A schedule created/edited while the service is dead and the grant is missing is not picked up until
the next service start (or boot re-arm), because nothing outside the driver ensures the fallback
tick at save time. The save path lives in the schedule editor / `DownloadsListViewModel` (UX lane
scope, not this lane's). Bounded: any service start (any download start, alarm fire, boot) re-arms
immediately. Follow-up: hook the schedule save path to `scheduleDriver.rearmAlarms()`.

### Scope kept

Edited only: `DownloadService` + scheduler driver wiring (`ScheduleDriver`, `ScheduleTickWorker`,
`BootHandler` re-arm seam, `AppModule` provider/binding) + tests. Untouched as ordered:
`EngineImpl.kt` (P0 engine lane owns the progress-event fix) and all crash-lane-owned files
(`FulgurisBrowserHost`, `NeoState`, `MainActivity`, `WebPageClient`, `WebPageTab`, `JsBridge`,
`DocumentStartScripts`, `RequestPipeline`, `TabsManager`, `DownloadHandoff`, `DownloadRefresh`,
`DownloadEditorDialog`, `WebViewSettingsApplier` (named `WebPageSettingsApplier` in the task brief;
the file in the tree is `fulguris-core/.../view/WebViewSettingsApplier.kt`). No test weakened,
deleted, or skipped. Evaluator/window logic untouched.

## Files changed

- `app/src/main/java/com/dreamsofts/neodm/execution/ScheduleDriver.kt` (new) — `ScheduleDriver`
  (both runners + re-arm + fallback switch + mutex), `ScheduleFallbackWork` seam, `isWifiNow`,
  `QueueEntity.toQueueSchedule()`.
- `app/src/main/java/com/dreamsofts/neodm/execution/ScheduleTickWorker.kt` (new) —
  `ScheduleTickWorker` (periodic fallback) + `RealScheduleFallbackWork`.
- `app/src/main/java/com/dreamsofts/neodm/service/DownloadService.kt` — injects `ScheduleDriver`;
  evaluates on create (after `awaitReady`) + every start command; 60 s tick loop; network
  callback; unregister + cancel in `onDestroy`.
- `app/src/main/java/com/dreamsofts/neodm/execution/BootReceiver.kt` — optional `rearmSchedules`
  seam on `BootHandler`, called best-effort in `onBoot`.
- `app/src/main/java/com/dreamsofts/neodm/AppModule.kt` — binds `ScheduleFallbackWork`,
  `provideScheduleDriver`, wires `rearmSchedules` into `provideBootHandler`.
- `app/src/test/java/com/dreamsofts/neodm/execution/ScheduleDriverTest.kt` (new) — 9 tests (below).
- `specs/025-1dm-logic-parity/1dm-parity.md` — UX-15 row ticked (see below).

## Tests

New `ScheduleDriverTest` (plain JVM, `runBlocking`; real runners over fake seams + real
`ExactAlarmHost` over a fake `AlarmSource`, so it proves the production path with no engine, alarm,
network, or WorkManager running):

1. `onServiceStart evaluates both runners` — QUEUED download resumed + queue chunk scheduled.
2. `onTick evaluates both runners`.
3. `onNetworkChanged evaluates both runners`.
4. `evaluate arms the exact alarm and the fire holder when granted` — three arms land on the shared
   `PendingIntent` (both runners + driver), all tomorrow 02:00, holder armed, FGS not started
   (fires only on alarm delivery), fallback ensured 0× / cancelled 1×.
5. `evaluate falls back to periodic work when the grant is missing` — runners still ran, no alarm
   attempted, holder disarmed, fallback ensured 1× / cancelled 0×.
6. `rearmAlarms arms the next window without evaluating - boot-safe` — no resume, no chunk, alarm
   armed, holder armed.
7. `no future window cancels the fallback tick and arms nothing`.
8. `a failing per-download runner does not block the queue runner or the re-arm`.
9. `concurrent triggers are serialized - one resume and one chunk`.

Not covered, stated honestly: the `DownloadService` wiring itself (the service is a Hilt
`@AndroidEntryPoint` — its field injection needs a Hilt test host, not a plain-JVM test). The
service's calls are the one-line `scheduleDriver.*` calls in `onCreate` / `onStartCommand` / the
tick loop / the network callback; they are verified by compilation (Hilt codegen runs in the
`:app:testDebugUnitTest` build) + code-level check, and the driver behaviour they trigger is what
the 9 tests above prove.

### Per-run counts (JUnit XML parsed with ElementTree, freshness verified by mtime)

All runs: `./gradlew :app:testDebugUnitTest --tests <class> -Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`, `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`.
Logs: `specs/025-1dm-logic-parity/logs/gap-scheduler-driver-test<N>.log`.

| Run | Result | Detail |
|---|---|---|
| test1–test9 (attempts 1–9) | startup failure, no tests | `Timeout waiting to lock journal cache (.../journal-1)` — 5 gap-fix lanes building concurrently on the shared user home; lock owner rotated (PIDs 3321, 3236, 6011, 1877, 3977). No code involved. (Attempts 4–8 were one retry loop killed by a runtime restart mid-attempt-5; the loop was restarted.) |
| test10 | BUILD FAILED in 4m 22s | First run to acquire the lock. Real failures, both in new code, both fixed in this batch: (a) `ScheduleTickWorker.kt:81` — `cancelUniquePeriodicWork` does not exist on `WorkManager` (verified against work-runtime 2.12.0 on disk; `cancelUniqueWork` is the API, as `WorkChunkHost` already uses); (b) `ScheduleDriverTest.kt:178/186/200` — nested `Harness.driver()` used the outer test class as receiver (`INACCESSIBLE_OUTER_CLASS_RECEIVER`); moved the builder to a test-class member `driver(h)`, mirroring `DownloadScheduleRunnerTest.runner()`. |
| test11 | 9 tests, 1 failed | Compilation green. 8/9 passed; `concurrent triggers are serialized` failed `expected:<1> but was:<0>` — a test bug, not production: `runBlocking` runs the body before joining `launch`ed children, so the asserts ran before either evaluation executed. Fixed by joining both launches. |
| **test12 — GREEN** | **BUILD SUCCESSFUL in 19s** | `ScheduleDriverTest`: **9 tests, 0 failures, 0 errors, 0 skipped** (XML `TEST-com.dreamsofts.neodm.execution.ScheduleDriverTest.xml`, mtime 2026-12-03 00:13:49, run finished 00:13:50). All 9 cases listed above pass. |
| neighbours (log `gap-scheduler-driver-neighbours.log`) | **BUILD SUCCESSFUL in 20s** | The four adjacent suites, re-run because the lane touched their seams (runner instantiation is new, `BootHandler` gained a param): `BootHandlerTest` 5/0, `DownloadScheduleRunnerTest` 9/0, `ExactAlarmHostTest` 4/0, `SchedulerRunnerTest` 4/0 — **22 tests, 0 failures** (XMLs mtime 00:14:18). No test weakened, deleted, or skipped anywhere. |

**Total verified this lane: 31 tests, 0 failures** (9 new + 22 neighbours). Hilt graph validity is
covered by the build itself: `:app:testDebugUnitTest` runs `hiltCollectClasses` /
`hiltAggregateDeps` and the `AppModule` provider codegen, so the `ScheduleDriver` binding
(all nine provider deps resolvable) is compile-verified.

## Verification environment notes

Runs used the shared Gradle daemon rule (`-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, scoped to the one test class, plus the four
neighbour classes in one follow-up run). The first attempts failed at Gradle startup —
`Timeout waiting to lock journal cache (.../journal-1)` — with 5 gap-fix lanes building
concurrently on the shared user home (lock owners rotated across attempts: PIDs 3321, 3236, 6011,
1877, 3977); no code change was involved, only contention. Attempt 10 was the first to acquire the
lock; attempt 12 is the green run. A side effect worth recording: while another lane's build was
compiling the shared tree with the pre-fix `ScheduleTickWorker.kt`, it surfaced the
`cancelUniquePeriodicWork` compile error — the fix was applied before that lane's next build.

## Parity row

`specs/025-1dm-logic-parity/1dm-parity.md` §29, UX-15: ticked to
"done — 2026-12-03 (driver wired: `ScheduleDriver` drives both runners on service start + 60 s
tick + network change, exact-alarm re-arm at boot and after every evaluation, WorkManager 15-min
periodic fallback when the grant is missing; `ScheduleDriverTest` 9/0 + neighbours 22/0)".
