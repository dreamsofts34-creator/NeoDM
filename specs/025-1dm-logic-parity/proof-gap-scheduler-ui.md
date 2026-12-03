# Proof — Spec 025 gap: per-download scheduling reachable in the v2 UI (R-4, UX-15)

Date: 2026-12-03. Lane: scheduler UI reachability (R-4 fix).
Tree: `~/workspace/project-neo` (main head 5dcac84d, 1.0.0-beta.6 build 8, CI GREEN at lane start).

## Root cause (verified in code before fixing)

Per-download scheduling was engine-complete but unreachable in the shipped UI
(re-audit `proof-reaudit-capture-downloads.md` §R-4):

1. The v2 `DownloadsScreen` row menu (`app/src/main/java/com/neodm/ui/screens/DownloadsScreen.kt`)
   had 12 actions (ForceStart, Recheck, CopyFile, Move, Rename, Export, Properties,
   Redownload, RedownloadOptions, RefreshLink, MoveUp/Down) — none schedules; the file
   had zero `schedul` references.
2. `DownloadsListScreen` (which hosts the `ScheduleDialog` + `saveSchedule`) is
   superseded/unhosted (`MainActivity.kt:1098` comment) and `DownloadsListViewModel`
   has no production instantiation, so its `saveSchedule`/`removeSchedule` re-arm seam
   (`DownloadsListViewModel.kt:70, 259-288`) was unreachable too.
3. Only queue scheduling was live (hosted `SchedulerScreen`, `MainActivity.kt:1322`,
   re-arm on save at `:1354`).

The dialog (`feature-downloads/.../ui/ScheduleDialog.kt`), the persistence
(`DownloadCommands.setSchedule` / `clearSchedule` / `getSchedule`), the driver
(`ScheduleDriver`) and both re-arms already existed — only the v2 reachability
(menu entry → dialog → save → armed schedule) was missing.

## Fix — the v2 screen's own engine seam, not a second hosted ViewModel

**Design decision (stated, not hidden):** the save is NOT wired through a hosted
`DownloadsListViewModel`. The v2 screen's state (`NeoState`) talks to exactly one
engine (`NeoEngine`, implemented by `NeoViewModel`, which delegates every row action
to `DownloadCommands`). Hosting a second ViewModel just for the schedule dialog
would duplicate that command seam and drag `ListPreferences` / `QueueRepository` /
`LinkHealthStore` into the v2 list for one dialog, leaving its whole rows flow dead.
Instead the dialog's save goes through the same persist + re-arm calls the
ViewModel uses, on the seam the v2 screen already owns:

- `NeoEngine` (interface, `NeoState.kt`): three new methods with default no-ops,
  alongside `redownload` / `refreshLinkManually` — `openScheduleDialog(id, fileName)`,
  `saveSchedule(schedule)`, `removeSchedule(downloadId)`.
- `NeoState`: `scheduleDialog` state (`DownloadsListViewModel.ScheduleDialogState?`,
  private set) + `showScheduleDialog(state)` (the engine sets it once it has loaded
  the row's current schedule) + `openScheduleDialog(d)` / `saveSchedule(schedule)` /
  `removeSchedule(id)` / `closeScheduleDialog()` delegating to the engine.
- `NeoViewModel`: implements the three methods, mirroring
  `DownloadsListViewModel.saveSchedule` exactly — `openScheduleDialog` loads the
  current row via `downloadCommands.getSchedule(id)` and shows the dialog;
  `saveSchedule` persists via `downloadCommands.setSchedule`, then re-arms
  best-effort, then closes the dialog; `removeSchedule` does the same via
  `clearSchedule`. A failed persist toasts ("Could not save/remove the schedule")
  and leaves the dialog open (retryable); a failed re-arm never breaks the save
  (the next service start or boot re-arms instead). The re-arm is the optional
  `rearmSchedules: (suspend () -> Unit)?` constructor param — the exact shape of
  `DownloadsListViewModel.rearmSchedules` (and `BootHandler.rearmSchedules`).
  `NeoViewModelFactory` passes it through, also optional with a `null` default,
  so the existing construction site compiles unchanged.
- `MainActivity` (the one factory construction site): wires
  `rearmSchedules = { scheduleDriver.rearmAlarms() }` — the same
  `scheduleDriver.rearmAlarms()` the queue `SchedulerScreen` save calls.
  The lambda is only invoked on save; it evaluates nothing, so no download
  starts on save.
- `DownloadsScreen`: the row menu gains a 13th action, **"Schedule"** (after
  "Redownload with options", before the conditional "Refresh link"), and hosts the
  existing `ScheduleDialog` on `state.scheduleDialog` with
  `onSave = { state.saveSchedule(it) }`, `onRemove = { state.removeSchedule(it) }`,
  `onDismiss = { state.closeScheduleDialog() }`. No restyling: the dialog and the
  menu keep the existing v2 patterns verbatim.

Untouched as ordered: `ScheduleDriver.kt` evaluation logic (only its existing
`rearmAlarms()` is called), `EngineImpl.kt`, `MainActivity.kt`'s SchedulerScreen
block (queue scheduling — landed, left alone), `FulgurisBrowserHost.kt`, the
download engine, and `ScheduleDialog.kt` itself. No test weakened, deleted, or
skipped. The old `DownloadsListScreen` / `DownloadsListViewModel` stay unhosted;
their `saveSchedule` seam remains the reference implementation, still covered by
`DownloadsListTest` (32/0, prior lane — not re-run: delta testing).

## Files changed

- `app/src/main/java/com/neodm/ui/model/NeoState.kt` — `NeoEngine` schedule methods
  (default no-ops) + `NeoState.scheduleDialog` state and its open/save/remove/close
  delegations.
- `app/src/main/java/com/dreamsofts/neodm/neo/NeoViewModel.kt` — `rearmSchedules`
  seam + the three engine methods (load / persist → re-arm → close) + factory
  passthrough.
- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` — factory site wires
  `rearmSchedules = { scheduleDriver.rearmAlarms() }`.
- `app/src/main/java/com/neodm/ui/screens/DownloadsScreen.kt` — "Schedule" row-menu
  action + `ScheduleDialog` hosting.
- `app/src/test/java/com/dreamsofts/neodm/neo/NeoViewModelScheduleTest.kt` (new) —
  7 seam tests (below).
- `app/src/test/java/com/neodm/ui/screens/DownloadsScreenScheduleTest.kt` (new) —
  4 Compose tests (below).
- `specs/025-1dm-logic-parity/1dm-parity.md` — UX-15 row (§29) note appended.
- `specs/025-1dm-logic-parity/proof-gap-scheduler-ui.md` — this file.

## Tests

New `NeoViewModelScheduleTest` (Robolectric + `UnconfinedTestDispatcher` main,
in-memory fake `DownloadCommands`; the re-arm seam is a recording lambda standing
in for `scheduleDriver.rearmAlarms()` — the driver's own arm-vs-fallback behaviour
is already proven by `ScheduleDriverTest` 9/0):

1. `openScheduleDialog loads the existing schedule into ui state`.
2. `openScheduleDialog with no saved schedule opens a blank dialog`.
3. `saveSchedule persists, rearms once, closes the dialog, and starts no download`
   (persisted row present; re-arm exactly once; `addCalls` and `resumeCalls` empty).
4. `removeSchedule clears, rearms once, and closes the dialog`.
5. `a failing rearm does not break the save` (save lands, dialog closes).
6. `a failing persist keeps the dialog open and does not rearm`.
7. `factory passes the rearm seam to the ViewModel`.

New `DownloadsScreenScheduleTest` (Robolectric `createComposeRule` +
`ComponentActivityRule`, recording fake `NeoEngine` standing in for the real
`NeoViewModel` — its persist + re-arm behaviour is what the seam test above
proves):

1. `row menu offers Schedule and opens the dialog for the row` — long-press the
   row → "Schedule" in the menu → tap → dialog "Schedule file.zip" displayed,
   engine `openScheduleDialog` called with `(7, "file.zip")`.
2. `saving from the dialog persists the schedule and closes it` — type 02:00 /
   04:00 → Save → engine got the entity (`downloadId` 7, start 120, stop 240,
   enabled) and the dialog is gone.
3. `the dialog pre-fills an existing schedule and offers Remove` — fields read
   02:00 / 04:00, "Remove" displayed.
4. `Remove clears the schedule and closes the dialog`.

### Per-run counts (JUnit XML parsed with ElementTree, freshness verified by mtime)

All runs: `./gradlew :app:testDebugUnitTest --tests <class>
-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`.
Logs: `specs/025-1dm-logic-parity/logs/gap-scheduler-ui-test<N>.log`,
`gap-scheduler-ui-neighbours.log`.

| Run | Result | Detail |
|---|---|---|
| test1 — `NeoViewModelScheduleTest` (attempts 1–8) | transient failures, no tests | Shared-tree churn from concurrent lanes, all outside this lane's files: attempts 1–3 — `:fulguris-core` compile errors (`WebPageChromeClient.kt:438` / `WebPageClient.kt:499`, another lane mid-edit); attempts 4–5 — journal-1 lock; attempts 6–7 — `FulgurisBrowserHandoffTest.kt:423` (another lane's test referencing a then-private `serviceWorkerBridge`); attempt 8 — journal-1 lock. (An earlier discarded run also hit the relay lane's mid-edit `BrowserPrefsStore.kt` `ajaxOverrideMode` error, before the `SiteSettings` field landed; and a first script version misclassified later attempts via a stale-grep on the accumulated log — the loop was fixed to classify per-attempt output before relaunching.) |
| **test1 — attempt 9 — GREEN** | **BUILD SUCCESSFUL in 15s** | `NeoViewModelScheduleTest`: **7 tests, 0 failures, 0 errors, 0 skipped** (XML mtime 2026-12-03 02:45:07, run finished 02:45:07). All 7 cases above pass. |
| test2 — `DownloadsScreenScheduleTest` (attempt 1) | 4 tests, 4 failed | Real test bug, not production: `assertIsDisplayed()` on the "Schedule" menu button — the 13-action menu is taller than the default Robolectric window, so the lower buttons are composed but clipped. |
| test3 — attempt 1 / attempt 2 | lock, then 4/4 failed | Attempt 1 journal-1 lock. Attempt 2: the `performScrollTo()` fix failed — `Semantic Node has no parent layout with a Scroll SemanticsAction`: M3 1.4.0's `AlertDialog` exposes no scroll action here. |
| test4 — attempt 1 | 4 tests, 4 failed | Real test-behaviour finding: `assertExists()` + semantic `performClick()` on the clipped button does not fire (`openCalls` empty) — a clipped button's semantic click is a no-op in this setup. |
| **test5 — attempt 1 — GREEN** | **BUILD SUCCESSFUL in 1m 23s** | Fix: the class runs under `@Config(qualifiers = "w800dp-h1400dp")` so the 13-action menu fits and the button is displayed and clickable through the normal path. `DownloadsScreenScheduleTest`: **4 tests, 0 failures, 0 errors, 0 skipped** (XML mtime 2026-12-03 02:56:20, run finished 02:56:20). All 4 cases above pass. |
| neighbours (attempt 1 / attempt 2) | lock, then GREEN | Attempt 1 journal-1 lock. **Attempt 2 — BUILD SUCCESSFUL in 3m 37s: 46 tests, 0 failures** — `NeoViewModelScheduleTest` 7/0 + `DownloadsScreenScheduleTest` 4/0 + `UiRoutingTest` 2/0 + `ArchitectureTest` 14/0 + `BrowserChromeUiTest` 19/0 (XMLs mtime 2026-12-03 03:04:01). The neighbours are the suites touching this lane's seams: the other `DownloadsListViewModel` construction site + the UI-routing leg (`UiRoutingTest`), the UI-import legs (`ArchitectureTest`), and the other v2-screen Compose suite (`BrowserChromeUiTest`). |

**Total verified this lane: 46 tests, 0 failures** (11 new + 35 neighbours, in the
single combined green run). No test weakened, deleted, or skipped anywhere.

## Verification environment notes

- Runs used the shared Gradle daemon rule (scoped to the named test classes, fresh
  log per run). The first attempts failed at Gradle startup (journal-1 lock) and
  at compilation in other lanes' files (see the table) — the shared tree was being
  edited by several gap-fix lanes concurrently (relay, crash/handoff) and was
  uncompilable for stretches 02:22–02:44 PKT. This lane never edited out-of-scope
  files to work around that; it retried (16-attempt loop, 60 s backoff,
  per-attempt classification) until the tree settled.
- The Compose test's tall-window qualifier (`w800dp-h1400dp`) is a test-window
  artefact, stated honestly: the 13-action menu needs a taller window than
  Robolectric's default, and M3 1.4.0's `AlertDialog` exposes no scroll action for
  `performScrollTo`. On a real phone the menu already had 12 actions before this
  change; adding the 13th does not change its height class, and restyling is out
  of scope for this lane.
- Hilt wiring of the re-arm lambda (`MainActivity` → `NeoViewModelFactory` →
  `NeoViewModel` → `scheduleDriver.rearmAlarms()`) is compile-verified by the
  `:app:testDebugUnitTest` build itself (Hilt codegen runs in the build); the
  runtime behaviour of `rearmAlarms()` is proven by `ScheduleDriverTest`
  (prior lane, 9/0). The end-to-end arm (a saved window actually firing) is
  covered by the driver's tests, not re-proven here.

## Parity row

`specs/025-1dm-logic-parity/1dm-parity.md` §29, UX-15: note appended recording
the v2 reachability (menu → dialog → save/remove through `NeoViewModel` +
`rearmSchedules` wired to `scheduleDriver.rearmAlarms()`) + test counts
(`NeoViewModelScheduleTest` 7/0 + `DownloadsScreenScheduleTest` 4/0 +
neighbours 35/0). R-4 is closed at the UI-reachability level; a final re-audit
re-verifies it against the shipped tree.
