# Proof — Spec 025 gap: scheduler queue-save-path re-arm (UX-15 residual, hosted path)

Date: 2026-12-03. Lane: scheduler queue-save-path rearm (UX-15 residual follow-up, hosted path).
Tree: `~/workspace/project-neo` (main head 5dcac84d, 1.0.0-beta.6 build 8, CI GREEN at lane start).

## Residual gap (from proof-gap-scheduler-driver.md + proof-gap-scheduler-rearm.md)

The per-download save path was hooked in the re-arm follow-up lane
(`DownloadsListViewModel.saveSchedule`/`removeSchedule` → `rearmSchedules`
seam), but the HOSTED save path still had the same residual:
`MainActivity.kt`, `SchedulerScreen.onSave` did ONLY
`queueRepository.update(...)` — NO re-arm call. A queue schedule saved
while the service is dead and the exact-alarm grant is missing wasn't
picked up until the next service start or boot re-arm.

## Fix — one call site in the hosted save path

`app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` (only the
`SchedulerScreen.onSave` block, plus the one field + one import that
wire the call — see below):

- `onSave`: after `queueRepository.update(entity.copy(...))` persists
  the edited queue schedule, calls `runCatching {
  scheduleDriver.rearmAlarms() }`. The re-arm runs AFTER the persist —
  the re-arm reads the stored rows for the next window start, so it
  must see the save. Best-effort (`runCatching`, mirroring
  `DownloadService`'s `runCatching { scheduleDriver.* }` calls and the
  `BootHandler` seam): a throwing re-arm never breaks the save — the
  next service start or boot re-arms instead.
- `rearmAlarms()` evaluates NOTHING (proven by `ScheduleDriverTest`
  and by the two new tests below): it only arms the exact alarm when
  granted, or ensures the WorkManager 15-min periodic fallback tick
  when the grant is missing. No download starts on save.

### Access path (no lambda seam needed)

`MainActivity` is a Hilt `@AndroidEntryPoint` in `:app` — the SAME
module as `ScheduleDriver` — and `ScheduleDriver` is a `@Singleton`
binding in `AppModule.provideScheduleDriver`. So the Activity reaches
the driver directly, by the same Hilt field-injection pattern
`DownloadService` already uses (`lateinit var scheduleDriver:
ScheduleDriver`):

```kotlin
@Inject
lateinit var scheduleDriver: ScheduleDriver
```

placed next to the existing `@Inject lateinit var queueRepository`,
plus the one import `com.dreamsofts.neodm.execution.ScheduleDriver`.
No optional-lambda seam was needed here (unlike the per-download fix,
where the ViewModel lives in `:feature-downloads` and cannot hold the
`:app` driver directly). No other part of `MainActivity.kt` was
touched.

Untouched as ordered: `ScheduleDriver.kt`'s evaluation logic (only its
existing `rearmAlarms()` is called), `EngineImpl.kt`, and all
crash-lane/handoff files. No test weakened, deleted, or skipped.

## Files changed

- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` — `@Inject
  lateinit var scheduleDriver` field + import; `SchedulerScreen.onSave`
  calls `runCatching { scheduleDriver.rearmAlarms() }` after the queue
  update.
- `app/src/test/java/com/dreamsofts/neodm/execution/ScheduleDriverTest.kt` —
  2 new tests (below).
- `specs/025-1dm-logic-parity/1dm-parity.md` — UX-15 row (§29) note appended.
- `specs/025-1dm-logic-parity/proof-gap-scheduler-queue-rearm.md` — this file.

## Tests

New tests in `ScheduleDriverTest` (plain `runBlocking`, same harness as
the existing 9 — real runners over fake seams + real `ExactAlarmHost`
over a fake `AlarmSource`):

1. `aQueueScheduleSaveRearmsWithoutStartingADownload` — harness holds
   the SAVED queue row (02:00–06:00 window, no per-download schedules)
   and calls `rearmAlarms()`, the exact call the onSave block makes:
   the queue window's next start (tomorrow 02:00) is armed on the
   exact alarm, the fire holder is armed, no download resumed, no
   chunk scheduled, fallback ensured 0× / cancelled 1×.
2. `aQueueScheduleSaveRearmsToTheFallbackWhenTheGrantIsMissing` — same
   saved queue row with the grant missing: no exact alarm attempted,
   holder disarmed, the periodic fallback tick ensured 1×, no download
   resumed, no chunk scheduled. This is the hosted-path residual the
   fix closes: a queue schedule saved while the service is dead and
   the grant is missing is now picked up by the fallback tick.

### Why seam-level, stated honestly

An Activity-level test is not feasible here: `MainActivity` is a Hilt
`@AndroidEntryPoint` whose Compose `setContent` hosts the screen, and
the plain-JVM `:app` tests have no Hilt/Compose host. The tests above
model the onSave sequence exactly at the seam (persisted queue row →
`rearmAlarms()`), and the wiring itself is verified by compilation —
the `:app:testDebugUnitTest` build runs Hilt codegen over the
`MainActivity` field injection and the `AppModule` provider, so an
unresolvable binding would fail the build. The driver's own
arm-vs-fallback behaviour is already proven by the pre-existing 9
tests.

### Per-run counts (JUnit XML parsed with ElementTree, freshness verified by mtime)

All runs: `./gradlew :app:testDebugUnitTest --tests <class>
-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`.
Logs: `specs/025-1dm-logic-parity/logs/gap-scheduler-queue-rearm-test1.log`,
`specs/025-1dm-logic-parity/logs/gap-scheduler-queue-rearm-neighbours.log`.

| Run | Result | Detail |
|---|---|---|
| test1 | **BUILD SUCCESSFUL in 48s** | `ScheduleDriverTest`: **11 tests, 0 failures, 0 errors, 0 skipped** (XML `TEST-com.dreamsofts.neodm.execution.ScheduleDriverTest.xml`, mtime 2026-12-03 01:03:40, run finished 01:03:44) — 9 pre-existing + 2 new, both new tests pass. Green on attempt 1 (the first script attempt failed only on a missing `JAVA_HOME` in the shell; fixed by sourcing `ANDROID_ENV.sh` — no journal-lock contention). |
| neighbours | **BUILD SUCCESSFUL in 21s** | `UiRoutingTest` (`:app`, the suite adjacent to the `MainActivity` change): **2 tests, 0 failures** (XML mtime 2026-12-03 01:04:07). |

**Total verified this lane: 13 tests, 0 failures** (11 + 2). No test weakened, deleted, or skipped anywhere.

## Parity row

`specs/025-1dm-logic-parity/1dm-parity.md` §29, UX-15: note appended
recording the queue-save-path hook + test counts (`ScheduleDriverTest`
11/0 incl. 2 new queue-save re-arm tests + `UiRoutingTest` 2/0).
