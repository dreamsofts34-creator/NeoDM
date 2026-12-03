# Proof — Spec 025 gap: scheduler save-path re-arm (UX-15 residual)

Date: 2026-12-03. Lane: scheduler save-path rearm (UX-15 residual follow-up).
Tree: `~/workspace/project-neo` (main head 5dcac84d, 1.0.0-beta.6 build 8, CI GREEN at lane start).

## Residual gap (from proof-gap-scheduler-driver.md)

A schedule created/edited while the service is dead AND the exact-alarm grant is missing was
not picked up until the next service start or boot re-arm, because nothing outside the driver
ensured the fallback tick at save time. The save path lives in the schedule editor /
`DownloadsListViewModel` (`feature-downloads/.../ui/DownloadsListViewModel.kt`).

## Fix — one call site in the save path

`DownloadsListViewModel` gained an optional `rearmSchedules: (suspend () -> Unit)? = null`
constructor param — the exact shape of the existing `BootHandler.rearmSchedules` seam
(the established DI seam in this codebase; the ViewModel lives in `:feature-downloads` and
cannot hold the `:app` `ScheduleDriver` directly, so the lambda is the bridge). The factory
(`DownloadsListViewModelFactory`) passes it through, also optional with a `null` default, so
every existing construction site compiles unchanged.

- `saveSchedule()`: after `commands.setSchedule(schedule)` persists, calls
  `rearmSchedulesBestEffort()`, then closes the dialog. The re-arm runs AFTER the persist —
  the re-arm reads the stored rows for the next window start, so it must see the save.
- `removeSchedule()`: same, after `commands.clearSchedule(downloadId)`. Removing the last
  schedule re-arms to nothing, which cancels the fallback tick (the driver's no-future-window
  branch) instead of leaving a stale periodic tick running.
- `rearmSchedulesBestEffort()` is best-effort (try/catch, mirroring `BootHandler`): a failed
  re-arm never breaks the save or leaves the dialog open — the next service start or boot
  re-arms instead.

In production the seam is wired at the factory's construction site to
`{ scheduleDriver.rearmAlarms() }` — the existing `rearmAlarms()` seam, verified in
`ScheduleDriver.kt` (`suspend fun rearmAlarms()`, mutex-guarded, evaluates NOTHING: it only
arms the exact alarm when granted, or ensures the WorkManager 15-min periodic fallback tick
when the grant is missing). No download starts on save: the re-arm never runs a runner.

Untouched as ordered: `ScheduleDriver.kt`'s evaluation logic (only its existing
`rearmAlarms()` is called), `EngineImpl.kt`, and all crash-lane-owned files. No test
weakened, deleted, or skipped.

### Production-wiring status (stated, not hidden)

The old `DownloadsListScreen` is superseded and not currently hosted (the v2 shell in
`MainActivity` / `NeoDmApp` has no schedule editor yet), so there is no live factory
construction site in the tree today — the seam is in place, defaulted to the old behaviour,
and proven by test. When the list screen is re-hosted, the construction site passes
`rearmSchedules = { scheduleDriver.rearmAlarms() }` (one factory argument; `MainActivity`
owns that site). Until then the residual gap is closed at the only save path that exists.

## Files changed

- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DownloadsListViewModel.kt` —
  optional `rearmSchedules` seam on the ViewModel + factory passthrough;
  `saveSchedule` / `removeSchedule` call `rearmSchedulesBestEffort()` after the persist.
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt` — 4 new
  tests (below); the local `viewModel()` helper takes the optional seam.
- `specs/025-1dm-logic-parity/1dm-parity.md` — UX-15 row (§29) note appended.
- `specs/025-1dm-logic-parity/proof-gap-scheduler-rearm.md` — this file.

## Tests

New tests in `DownloadsListTest` (plain `runTest` over the fake commands; the re-arm seam is a
recording lambda standing in for `scheduleDriver.rearmAlarms()` — the driver's own
arm-vs-fallback behaviour is already proven by `ScheduleDriverTest` 9/0):

1. `savingAScheduleRearmsWithoutStartingADownload` — save invokes the seam exactly once, after
   the persist (row marked scheduled); `resumeCalls` and `addCalls` are both empty (no download
   started); the dialog closes after the re-arm.
2. `removingAScheduleRearmsToo` — removal of the last schedule invokes the seam exactly once,
   row unmarked, no download started.
3. `aFailingRearmDoesNotBreakTheSave` — a throwing seam still lands the save and closes the
   dialog.
4. `factoryPassesTheRearmSeamToTheViewModel` — the factory's seam reaches the ViewModel: a save
   through a factory-built ViewModel invokes it exactly once.

### Per-run counts (JUnit XML parsed with ElementTree, freshness verified by mtime)

All runs: `./gradlew :<module>:testDebugUnitTest --tests <class>
-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`.
Logs: `specs/025-1dm-logic-parity/logs/gap-scheduler-rearm-test1.log`,
`specs/025-1dm-logic-parity/logs/gap-scheduler-rearm-neighbours.log`.

| Run | Result | Detail |
|---|---|---|
| test1 | **BUILD SUCCESSFUL in 1m 10s** | `DownloadsListTest`: **32 tests, 0 failures, 0 errors, 0 skipped** (XML `TEST-com.dreamsofts.neodm.downloads.DownloadsListTest.xml`, mtime 2026-12-03 00:35:17, run finished 00:35:18) — 28 pre-existing + 4 new, all 4 new tests pass. No journal-lock contention (green on attempt 1). |
| neighbours | **BUILD SUCCESSFUL** | `UiRoutingTest` (`:app`, the other constructor of `DownloadsListViewModel` — 4-arg call site, kept compiling by the defaulted param): **2 tests, 0 failures** (XML mtime 2026-12-03 00:36:00). |

**Total verified this lane: 34 tests, 0 failures** (32 + 2). No test weakened, deleted, or skipped anywhere.

## Parity row

`specs/025-1dm-logic-parity/1dm-parity.md` §29, UX-15: note appended recording the save-path
hook + test counts (`DownloadsListTest` 32/0 incl. 4 new re-arm tests + `UiRoutingTest` 2/0).
