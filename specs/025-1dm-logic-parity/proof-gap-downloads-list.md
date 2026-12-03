# Proof — Spec 025 gap fix: downloads list `hidden` + `fileMissing`

Lane: downloads-list gap fix, 2026-12-03. Tree `~/workspace/project-neo`
(main head 5dcac84d, 1.0.0-beta.6 build 8, CI GREEN before this lane).
No push to GitHub, no CI run, no SSH/VPS in this lane. Clean-room:
reimplemented in NeoDM's own code; no 1DM code, strings, or assets copied.

## Root cause

**Gap A — `hidden` (P1).** The editor toggle existed and persisted
(`DownloadEditorDialog.kt:89`, `:214`; `EngineImpl.kt:1954`
`hidden = request.hidden`), but nothing ever read the flag in the list:
no reference to `summary.hidden` / `row.hidden` in
`DownloadsListScreen.kt` / `DownloadsListViewModel.kt`, and no
"show hidden" string anywhere in `app/` or `feature-downloads/`.
Hidden rows displayed normally and could never be un-hidden from the
list — the editor caption ("Hidden downloads don't show in the list")
was a false promise. 1DM (FEATURE_MAP §26): hidden rows are excluded
from the list unless "show hidden" is on.

**Gap B — `fileMissing` (P1).** The flag existed in `DownloadEntity.kt:283`,
`DownloadSummary` (`DownloadEngine.kt:447`), and `EngineImpl.kt:2469`
passthrough — with ZERO writers (nothing ever set it true), ZERO readers
in `app/` or `feature-downloads/`, and no scan of published files. A generic
`redownload(id)` existed in `DownloadsListViewModel.kt:430` but was not
connected to any file-missing state. 1DM (FEATURE_MAP §26): row shows
"file missing" + re-download action.

## Fix

### Gap A — hidden rows excluded by default, "Show hidden" toggle in the list
- `DownloadsListViewModel.kt`: new persisted `showHidden` state
  (`ListPreferences.showHidden()` / `setShowHidden()`, DataStore key
  `show_hidden`, global across branches, default false). The `rows`
  flow filters `entities.filter { showHidden || !it.hidden }` where
  rows are built from entities + live summaries — the branch Room
  query itself is untouched (its status set is the branch; hidden is
  a display preference, not a branch). Bulk actions read `rows`, so
  they never act on a hidden row while it is hidden. `RowUi` gains
  `hidden: Boolean`.
- `DownloadsListScreen.kt`: a "Show hidden" `FilterChip`
  (testTag `show-hidden-chip`) under the filter/sort row. A shown
  hidden row carries a small "Hidden" marker (testTag
  `hidden-indicator`) so it can be told apart and found again — the
  row opens its detail/editor, where the toggle un-hides it.
- `DownloadEditorDialog.kt` NOT edited (crash-lane-owned).

### Gap B — file-missing scan + row state + re-download
- New pure scanner `automation/.../FileMissingScanner.kt`: given
  COMPLETED rows + a `fileExists(uri)` check, returns the ids to flag
  missing and the ids to recover (flagged row whose file is back).
  Only COMPLETED rows with a `publishedUri` are checked; rows already
  in the right state are left alone (no pointless row rewrites).
  It lives in `:automation` (not `feature-downloads`) because its only
  caller, `DefaultDownloadCommands`, lives there and layering forbids
  `:automation` depending on `:feature-downloads`.
- `DownloadCommands.scanMissingFiles(): Int` (new) — implemented in
  `DefaultDownloadCommands` with the existing repository +
  `PublishedFileOps.queryPublished` APIs: scans COMPLETED rows, sets /
  clears `fileMissing` via `repository.update`, returns the newly
  flagged count. Without published-file access it is a no-op
  returning 0 (never guesses from a failed lookup). **No engine
  change was needed** — setting the flag is a repository write, which
  the command layer already owns; `EngineImpl.kt` NOT edited.
- `DownloadsListViewModel.kt`: runs the scan once when the list
  starts (`init`, failure-swallowed so a scan error never breaks the
  list) and exposes `rescanMissingFiles()` for on-demand re-scans.
  `RowUi` gains `fileMissing: Boolean` (`entity.fileMissing ||
  summary?.fileMissing == true`).
- `DownloadsListScreen.kt`: a file-missing row shows "File missing"
  in the error colour (testTag `file-missing-indicator`) with a
  "Re-download" button wired to the existing `redownload(id)`
  (same URL, same name, fresh row).
- No crash-lane-owned file edited. One interface addition required
  one-line `scanMissingFiles()` stubs in the four existing
  `DownloadCommands` test fakes (`DownloadsListTest.FakeListCommands`,
  `AddDownloadTest.FakeDownloadCommands`,
  `QuickAccessTest.FakeCommands`, `UiRoutingTest.RecordingCommands`)
  — test-only compilation fallout, no behaviour change.

## Files changed
- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DownloadsListViewModel.kt`
- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DownloadsListScreen.kt`
- `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/di/ListPreferences.kt` (showHidden persistence)
- `automation/src/main/java/com/dreamsofts/neodm/automation/FileMissingScanner.kt` (new)
- `automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommands.kt` (`scanMissingFiles()`)
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt` (4 new tests)
- `automation/src/test/java/com/dreamsofts/neodm/automation/FileMissingScannerTest.kt` (new, 5 tests)
- `automation/src/test/java/com/dreamsofts/neodm/automation/DownloadCommandsTest.kt` (2 new tests)
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` (fake stub)
- `app/src/test/java/com/dreamsofts/neodm/quickaccess/QuickAccessTest.kt` (fake stub)
- `app/src/test/java/com/dreamsofts/neodm/UiRoutingTest.kt` (fake stub)

## Test runs (scoped, ≤5 classes each; counts parsed from JUnit XML with ElementTree, mtime-checked fresh)

| Run | Command | Result |
|---|---|---|
| 1 | `:automation:testDebugUnitTest --tests FileMissingScannerTest --tests DownloadCommandsTest` | FileMissingScannerTest **5/0**, DownloadCommandsTest **32/0** (30 pre-existing + 2 new) — BUILD SUCCESSFUL |
| 2 | `:feature-downloads:testDebugUnitTest --tests DownloadsListTest` | **28/0** — BUILD SUCCESSFUL. New tests, all passing: `hiddenRowsExcludedByDefaultAndShownWithTheToggle`, `showHiddenPersistsAcrossViewModels`, `fileMissingRowShowsStateAndRedownloadWorks`, `hiddenRowShowsHiddenMarkerWhenShown` |
| 3 | `:app:testDebugUnitTest --tests QuickAccessTest --tests UiRoutingTest --tests ArchitectureTest` | **BUILD SUCCESSFUL** — QuickAccessTest **4/0**, UiRoutingTest **2/0**, ArchitectureTest **14/0** (fresh XML, mtime-checked). The two one-line `scanMissingFiles()` fake stubs compile and the architecture greps pass with the new code |

All runs used the shared-daemon flags
(`-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, `--offline`).
No test was weakened, deleted, or skipped. Delta-testing only: only the
changed/new classes were run.

### Run 3 — resolved (was blocked, now green)
The first `:app` attempt failed in `:app:compileDebugKotlin` at
`app/src/main/java/com/dreamsofts/neodm/execution/ScheduleTickWorker.kt:81` —
`Unresolved reference 'cancelUniquePeriodicWork'` on `WorkManager`.
That file is owned by the concurrent scheduler lane (mtime
2026-12-02 23:32 UTC, after this lane started; this lane never touched
`:app` main source), so it could not be caused by this lane. The
scheduler lane fixed it at 00:07:36 UTC (now `cancelUniqueWork` with
a comment noting there is no `cancelUniquePeriodicWork`). After that
fix, five further attempts failed only on the shared Gradle
journal-lock timeout while a concurrent lane's build held it; the
sixth attempt (2m 45s) went green — see the table above.

### Contention notes
- The shared Gradle journal lock (`journal-1`) timed out repeatedly
  while 5 lanes built concurrently; the successful runs landed in
  quieter windows (one attempt each for runs 1–2 after 3 lock
  failures). The VM also restarted once mid-run (00:00 UTC), killing
  one in-flight list-test run with no partial state; it was re-run
  cleanly afterwards.

## Parity rows ticked
`specs/025-1dm-logic-parity/1dm-parity.md` §26:
- `hidden` downloads → **done — 2026-12-03**: list exclusion +
  "Show hidden" toggle + "Hidden" marker; hidden toggle itself was
  already wired (G1/G2).
- `fileMissing` flag → **done — 2026-12-03**: published-file scan
  sets/clears the flag; row shows "File missing" + Re-download wired
  to the existing `redownload(id)`.

## Open / follow-up
- The scan runs on list start; there is no pull-to-refresh in the
  list screen, so a file deleted while the list is already open is
  flagged on the next list open (or via `rescanMissingFiles()`,
  currently uncalled from UI — a future refresh affordance can call
  it).
