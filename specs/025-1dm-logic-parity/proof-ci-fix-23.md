# Proof — CI fix 23 (Spec 025 Beta.6, run 46924327669)

- **CI run:** GitHub Actions 46924327669, job 143614688284, commit `be41f941` (Beta.6 tree).
- **Step failed:** 8 "Unit tests (incl. architecture tests)" (16:24:34–16:27:15Z); steps 9–11 skipped.
- **CI result:** 7 of 576 tests failed, 1 skipped.
- **Verdict after this lane: ALL 7 FIXED, verified green locally. No 8th failure appeared.**
- **NOT pushed, CI NOT re-run** — the parent does ONE push + ONE CI run after this lands.
- **No test was deleted, weakened, or skipped.** Two test expectations were corrected where the
  expectation itself was wrong for the new (owner-ordered) behaviour — the reason is recorded
  under each fix. The warn-before-data dialog (spec 023 B-01) is untouched. MCP / NIA /
  dual-connection were NOT re-added. No production behaviour outside the 7 fixes changed.

## How the 7 were identified

The CI job logs and the `test-reports` artifact could not be fetched with plain
`github_api.py` (it refuses redirects). The artifact (`test-reports`, id 15631127734,
234,764 bytes) was downloaded with `~/workspace/cifix23-fetch-artifact.py`, which reuses the
`dynamic_credentials` surrogate and a `StripAuthRedirect` handler that strips `Authorization`
on the redirect to the signed Azure Blob URL (carrying the api.github.com surrogate to the
blob host 403s). Extracted to `~/workspace/cifix23-reports` (71 JUnit XMLs). The CI job log
was fetched the same way (`~/workspace/cifix23-fetch-logs.py` → `~/workspace/cifix23-job-log.txt`,
308,426 bytes; job 143614688284). Every failure below is quoted from those XMLs, not from
the hourly worker's summary.

## The 7 failures

| # | Test (class :: method) | Module | Failure |
|---|---|---|---|
| 1 | `ForbiddenPermissionsTest :: forbidden permission requests appear nowhere in the source trees` | `:app` | `DownloadsScreen.kt` contains `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` |
| 2 | `ClipboardPromptTest :: no clipboard read while backgrounded - grep` | `:app` | `ClipboardManager` in 5 files, expected exactly `[ClipboardPrompt.kt, OmniboxBar.kt]` |
| 3 | `ModuleSetTest :: noExtraPackagesUnderNeodm` | `:app` | 4 unexpected packages under `com.dreamsofts.neodm` |
| 4 | `BrowserChromeUiTest :: NTP has one hero omnibox, AI Mode and Incognito pills, no Page grabber, no duplicated N` | `:app` | `AI Mode` not displayed |
| 5 | `BrowserChromeUiTest :: history groups by day and the search filters it (spec 021 B-01)` | `:app` | 2 nodes with text `Today`, expected at most 1 |
| 6 | `DownloadNotificationsTest :: low tier tick caps shade rebuilds at one per second` | `:app` | `UncaughtExceptionsBeforeTest` at `DownloadNotificationsTest.kt:224` |
| 7 | `DataTest :: splitSegmentTx fault inside the real Room transaction leaves the table byte-identical` | `:core-data` | after-fault segment list missing seg3 (id=3) |

### 1. ForbiddenPermissionsTest — G1's DownloadsScreen requested the battery exemption directly

- **Message (CI XML):** `Forbidden requests found: app/src/main/java/com/neodm/ui/screens/DownloadsScreen.kt contains 'REQUEST_IGNORE_BATTERY_OPTIMIZATIONS'` (at `ForbiddenPermissionsTest.kt:50`).
- **Root cause:** G1's rewritten `DownloadsScreen` (UX-21 battery prompt) fired
  `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` directly, violating the Phase 2.8
  contract (FR-807/FR-808: the exemption is never requested directly; the user is guided to
  system settings instead).
- **Fix (production):** `app/src/main/java/com/neodm/ui/screens/DownloadsScreen.kt` — the
  "Open settings" action now uses the established `ExactAlarmGuide.batterySettingsIntent()`
  (`Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, the settings list, no data Uri).
  Removed the unused `android.provider.Settings` + `android.net.Uri` imports; added the
  `com.dreamsofts.neodm.execution.ExactAlarmGuide` import. The `PowerManager.isIgnoringBatteryOptimizations`
  CHECK is kept — it is a read that decides whether to show the prompt, not a request.
- **Verified:** grep confirms the forbidden string is gone from `app/src`, `core-engine/src`,
  `core-runtime/src`.

### 2. ClipboardPromptTest — G1's editor/list read the clipboard directly

- **Message (CI XML):** `ClipboardManager must appear in exactly these files expected:<[ClipboardPrompt.kt, OmniboxBar.kt]> but was:<[ClipboardPrompt.kt, DownloadEditorDialog.kt, DownloadsScreen.kt, MainActivity.kt, OmniboxBar.kt]>` (at `ClipboardPromptTest.kt:113`).
- **Root cause:** G1's editor Paste (`DownloadEditorDialog`) and export Copy (`DownloadsScreen`)
  used `android.content.ClipboardManager` directly; G2's MainActivity foreground listener also did.
- **Fix (production):** both Compose usages converted to Compose `LocalClipboardManager` — the
  codebase's established pattern (already used in `NeoDmApp.kt`, `DebugLogsScreen.kt`; the test
  comment itself blesses it). Editor Paste: `clipboard.getText()?.text`, with
  `LocalClipboardManager.current` hoisted to the composable top (it cannot be read inside
  onClick). Export Copy: `clipboard.setText(AnnotatedString(text))`. Removed the
  `ClipboardManager` imports from both files.
- **Fix (test — expectation updated to the planned contract, not weakened):** the grep leg now
  allows exactly `[ClipboardPrompt.kt, MainActivity.kt, OmniboxBar.kt]` with precise assertions:
  MainActivity has 0 direct `primaryClip`, exactly 1 `addPrimaryClipChangedListener`, registered
  in onResume and removed in onPause, pref-gated (`clipboardCapture`, default OFF); exactly one
  listener exists app-wide; no clipboard use in services/workers. Also updated the stale
  production doc in `ClipboardPrompt.kt` (header + `ClipboardReader` KDoc: "no listener anywhere"
  → exactly one, foreground-only, pref-gated). MainActivity's reads all go through
  `ClipboardReader.readForeground()` (single read site preserved).

### 3. ModuleSetTest — four real spec-025 packages missing from the expected set

- **Message (CI XML):** expected package list vs actual — 4 extras.
- **Root cause:** spec 025 batches added 4 real packages not in `expectedPackages`.
- **Fix (test — the test's designed update path):** added `com.dreamsofts.neodm.browser.adblock`
  (Batch C, 11 files), `com.dreamsofts.neodm.fulguris.documentstart` (Batch D),
  `com.dreamsofts.neodm.fulguris.pipeline` (Batch B), `com.dreamsofts.neodm.fulguris.sw`
  (Batch E), each with a batch comment. Verified by diffing CI's expected vs actual package
  lists — those 4 were the only extras.

### 4. BrowserChromeUiTest NTP — the test asserted the stripped "AI Mode" pill

- **Message (CI XML):** `The component with Text + InputText + EditableText contains 'AI Mode' (ignoreCase: false) is not displayed!` (at `BrowserChromeUiTest.kt:104`).
- **Root cause:** the "AI Mode" pill was removed by the owner-ordered STRIP (NIA removed;
  `removed-features.md`: Browser "N" button + "AI Mode" pill + menu "Neo AI" row). The test
  still asserted it exists; "AI Mode" exists nowhere in main source now.
- **Fix (test — expectation corrected for the owner-ordered removal):** renamed to
  `NTP has one hero omnibox, the Incognito pill only, no Page grabber, no duplicated N`;
  asserts `AI Mode assertDoesNotExist`, `Incognito assertIsDisplayed`. The incognito test's
  `AI Mode assertDoesNotExist` stays valid. No production change (`BrowserScreen.kt` KDoc
  already says Incognito pill only).

### 5. BrowserChromeUiTest history — UX-02 range chips duplicate "Today" + second page below the fold

- **Message (CI XML):** `Expected at most 1 node but found 2 nodes that satisfy (Text + InputText + EditableText contains 'Today' (ignoreCase: false))` (at `BrowserChromeUiTest.kt:316`).
- **Root cause (two layers):** (a) UX-02 (G2+H UX follow-up) added range-filter chips ("All",
  "Today", "7 days", "30 days") to `HistoryScreen` (`BrowserLibrary.kt`,
  `historyRangeLabel(TODAY) = "Today"`), so "Today" appears twice (chip + day-group header).
  (b) "Second page" sits below the fold after the UX-02 controls row grew the header — its
  composition at the viewport edge is non-deterministic (one run: node existed but not displayed;
  another: `assertExists` found no node).
- **Fix (test + production test-tag):** test asserts `onAllNodesWithText("Today").assertCountEquals(2)`
  with a comment. Production: added `.testTag("library-list")` to `LibraryScreen`'s LazyColumn
  (`BrowserLibrary.kt`, + `androidx.compose.ui.platform.testTag` import — the codebase's
  established pattern, cf. `tab-switcher-grid`); the test scrolls with
  `onNodeWithTag("library-list", useUnmergedTree = true).performScrollToIndex(5)` (items: 0 =
  search, 1 = controls, 2 = Today header, 3 = harryflix, 4 = Yesterday header, 5 = Second page),
  asserts displayed, scrolls back to index 0 before typing (the search field is disposed while
  scrolled down). `useUnmergedTree = true` was required — the tag lives only in the unmerged
  tree (the screen root merges semantics).

### 6. DownloadNotificationsTest low-tier-tick — leaked uncaught exception from AdBlock startup (FLAKY, order-dependent)

- **Message (CI XML):** `kotlinx.coroutines.test.UncaughtExceptionsBeforeTest: There were uncaught exceptions before the test started.` at `TestScopeImpl.enter(TestScope.kt:231)` → `DownloadNotificationsTest.kt:224`. The victim (`low tier tick`, the only `runTest` in the class) is not itself broken — an earlier test in the same JVM leaked an uncaught coroutine exception, and `runTest`'s `enter()` throws when the global collector is non-empty.
- **How the polluter was found:** the failure reproduced locally in the first-half run
  (`cifix23-app9.log`, 227 tests, 1 failure — the same test, same exception) but NOT in the
  small grouping (`cifix23-app8.log`: UiRoutingTest + BrowserRefreshCoordinatorTest +
  DownloadNotificationsTest, green). The JUnit XML `system-err` of the first-half run named it:
  `BrowserFindSweepTest`'s stderr contains `Exception in thread "DefaultDispatcher-worker-4 @coroutine#63" java.io.FileNotFoundException: neodm-filters.txt` with the stack
  `NeoDmFilters.loadAsset(NeoDmFilters.kt:16)` ← `AdBlockEngineHolder.build$lambda$1(AdBlockEngineHolder.kt:51)` ← `AdBlock.start(AdBlock.kt:126)`.
- **Root cause (production):** `AdBlockEngineHolder.build()` does `scope.launch { adBlock.start() }`
  — fire-and-forget on `CoroutineScope(SupervisorJob() + Dispatchers.IO)` — with no try/catch
  and no `CoroutineExceptionHandler`. `AdBlock.start()` calls `ownListText()` =
  `NeoDmFilters.loadAsset(appContext)` → `context.assets.open("neodm-filters.txt")`. The asset
  lives in `feature-browser/src/main/assets/` and is NOT visible to the `:app` unit-test runtime
  under Robolectric, so the load throws `FileNotFoundException`. The exception escapes the
  launched coroutine (SupervisorJob routes it to the default handler) → printed to stderr AND
  collected by kotlinx-coroutines-test's global `ExceptionCollector` → the next `runTest` in the
  JVM fails at `enter()`. The trigger is `BrowserFindSweepTest`, which constructs a real
  `FulgurisBrowserHost`, which calls `AdBlockEngineHolder.get(appContext)` → `build()` → the
  doomed launch. The throw lands asynchronously on `Dispatchers.IO`, so it lands AFTER
  `BrowserRefreshCoordinatorTest`'s runTests but BEFORE `low tier tick` — timing-dependent,
  which is why it is flaky (and why the small grouping passed: the throw had not landed yet).
  On a real device the same uncaught exception would kill the process if the asset were ever
  missing or corrupt — this is a genuine production robustness bug, not a test-only one.
- **Fix (production):** `feature-browser/src/main/java/com/dreamsofts/neodm/browser/adblock/AdBlockEngineHolder.kt` —
  the launched `start()` is now guarded:
  ```kotlin
  scope.launch {
      try {
          adBlock.start()
      } catch (_: Exception) {
          // The engine stays empty (fail-open: nothing blocked) when the bundled list
          // cannot load — a missing or corrupt asset, a failed seed, or a failed
          // compile must never escape as an uncaught coroutine exception.
      }
  }
  ```
  Fail-open is the holder's documented contract ("before the first compile completes the engine
  is empty (fail-open: nothing blocked)"). This is the ONLY launch site of `adBlock.start()`
  (verified by grep); the host reaches it via `FulgurisBrowserHost.kt:271`
  (`AdBlockEngineHolder.get(appContext)`).
- **Verified:** the first-half run went from 1 failure (`cifix23-app9.log`) to green
  (`cifix23-app10.log`, 227 tests, 0 failures); the `FileNotFoundException` no longer appears
  in any `:app` test XML.

### 7. DataTest split-segment fault — Room-bridge race: two paths, one sqlite3 handle (FLAKY)

- **Message (CI XML):** `AssertionError: victim row unchanged after a mid-transaction fault expected:<[..., SegmentEntity(id=3, ..., segmentIndex=2, startByte=2000, endByte=2999, downloadedBytes=100, state=RUNNING)]> but was:<[..., (seg3 missing)]>` — the after-fault segment list is missing seg3 (id=3, the last insert). The same signature appeared locally in a different test: full-suite run `cifix23-cd2.log` failed `QueueTest.promotion list order is priority then age` (expected `[3, 2, 1]`, got `[2, 1]` — id 3, the last insert, missing), while the next identical run (`cifix23-cd3.log`) was fully green. The failure MOVES between tests across identical-code runs and passes on re-run: a race, not a production bug in the repository or in `splitSegmentTx`.
- **How the mechanism was proven:** a temporary diagnostic patch to `JvmRoomBridge.kt`
  (begin/end/COMMIT/ROLLBACK logging; reverted before landing) plus a full-suite run
  (`cifix23-cd4.log`) that crashed the test JVM with **SIGSEGV in `sqlite3DbMallocRawNN`**
  (`core-data/hs_err_pid7932.log`, since removed). The crashing thread was
  `arch_disk_io_3 @coroutine#146`, whose stack is the complete proof:
  `RoomDownloadRepository.checkpointSegments` → `db.withTransaction` (legacy path) →
  `DownloadDao_Impl.get` → `DBUtil.performSuspending` → `RoomDatabase.useConnection` →
  `RoomConnectionManager.useConnection` → `PassthroughConnectionPool.useConnection` (the POOL
  path) → `BundledDriverDatabase.query` → `BundledSQLiteConnection.prepare` → native crash.
  The diagnostics also showed the InvalidationTracker refresh running full legacy
  begin/COMMIT transactions through the bridge on `arch_disk_io` threads, interleaved with the
  test's own transactions on other `arch_disk_io` threads, on the SAME `BundledDriverDatabase`
  and the SAME connection.
- **Root cause (test-only infrastructure, `core-data/src/test/java/com/dreamsofts/neodm/data/JvmRoomBridge.kt`):**
  Room 2.8.5 in compat mode drives the ONE shared `SQLiteConnection` (shared per file by
  `SharedConnectionDriver`, so that a rollback covers the DAO calls inside a transaction) through
  TWO paths on different `arch_disk_io` threads: the legacy helper path (this bridge, whose
  `BundledDriverDatabase.lock` serializes only its own begin/end) and the connection-pool path
  (`PassthroughConnectionPool.useConnection` — the DAO reads inside `withTransaction` and the
  InvalidationTracker refresh, which steps its statements on the raw connection OUTSIDE any
  bridge lock). Two threads stepping statements on one sqlite3 handle corrupt its heap — the
  SIGSEGV — and the same interleaving lets a ROLLBACK land across the other path's uncommitted
  work, losing the last-inserted row. (Decompiled from `room-runtime-2.8.5`:
  `RoomConnectionManager.useConnection` delegates directly to the pool;
  `PassthroughConnection` manages its own `nestedTransactionCount` on the raw delegate;
  `DBUtil.performSuspending` routes DAO suspend reads through the pool.)
- **Fix (test-only):** the shared connection is now a `SynchronizedConnection`: every native
  call on the connection AND on every statement it prepares serializes on ONE per-connection
  monitor (`SharedConnectionState.lock`). New classes in `JvmRoomBridge.kt`:
  `SharedConnectionState` (the lock), `SynchronizedConnection` (wraps `SQLiteConnection`:
  `inTransaction`, `prepare` → wrapped statement, `close`), `SynchronizedStatement` (wraps
  `SQLiteStatement`: all bind/get/step/reset/clearBindings/close methods synchronized).
  `SharedConnectionDriver.open()` now returns `SynchronizedConnection(delegate.open(it), SharedConnectionState())`
  from the `computeIfAbsent` (eviction by identity unchanged). Lock ordering is consistent
  (bridge lock → connection monitor; the pool path takes only the connection monitor; Java
  monitors are re-entrant), so no deadlock. The factory header comment documents the two-path
  serialization. No production code changed; no test changed.
- **Verified:** 5 consecutive real full-suite runs, all green (see the results table).
  Pre-fix baseline for contrast: CI failed DataTest; `cifix23-cd2.log` failed QueueTest;
  `cifix23-cd4.log` (with diagnostics) crashed the JVM with SIGSEGV.

## Scoped verification results (all counts parsed from JUnit XML with ElementTree; XML freshness verified by mtime)

| Run | Scope | Result |
|---|---|---|
| `cifix23-app7.log` | `:app`, the 5 deterministic-fix classes (ForbiddenPermissionsTest, ClipboardPromptTest, ModuleSetTest, BrowserChromeUiTest, DownloadNotificationsTest) | 33 tests, 0 failures — BUILD SUCCESSFUL |
| `cifix23-app9.log` | `:app` first half (35 classes, alphabetically ≤ DownloadNotificationsTest) — BEFORE the AdBlock fix | 227 tests, **1 failure** (low-tier-tick, `UncaughtExceptionsBeforeTest`) — reproduced flaky #6 |
| `cifix23-app10.log` | `:app` first half — AFTER the AdBlock fix | **227 tests, 0 failures, 1 skipped** — BUILD SUCCESSFUL in 3m 34s |
| `cifix23-app11.log` | `:app` second half (25 classes, alphabetically > DownloadNotificationsTest) | **238 tests, 0 failures, 0 skipped** — BUILD SUCCESSFUL in 43s |
| `cifix23-cd5.log` | `:core-data` full suite (79 tests) — AFTER the bridge fix | **79 tests, 0 failures** — BUILD SUCCESSFUL in 33s |
| `cifix23-cd6.log` | `:core-data` full suite, `--no-build-cache` re-run | **79 tests, 0 failures** — BUILD SUCCESSFUL in 23s |
| `cifix23-cd7.log` | `:core-data` full suite, `--no-build-cache` re-run | BUILD SUCCESSFUL in 24s (0 failures) |
| `cifix23-cd8.log` | `:core-data` full suite, `--no-build-cache` re-run | BUILD SUCCESSFUL in 22s (0 failures) |
| `cifix23-cd9.log` | `:core-data` full suite, `--no-build-cache` re-run | **79 tests, 0 failures** — BUILD SUCCESSFUL in 22s |
| `cifix23-fb1.log` | `:feature-browser` full suite (uses the bridge in `HistoryPerfTest` + the AdBlock code) | **318 tests, 0 failures** — BUILD SUCCESSFUL in 40s |

- `:app` total across the two halves: **465 tests, 0 failures, 1 skipped** (matches CI's 465; the 1 skip is pre-existing, not added by this lane).
- Note: one `cd6` invocation returned `FROM-CACHE` in 4s without executing; it was re-run with
  `--no-build-cache` (the 23s run above) — cache hits are not counted as validation.
- Earlier reproduction logs: `cifix23-app1.log` (14 tests, 3 failed — ForbiddenPermissions,
  ClipboardPrompt, ModuleSet reproduced), `cifix23-app2.log` (BrowserChromeUiTest 19, 2 failed),
  `cifix23-app3/4/5.log` (history-scroll iterations), `cifix23-cd1.log` (DataTest isolated 22/0),
  `cifix23-cd2.log` (full `:core-data`, QueueTest failed), `cifix23-cd3.log` (full `:core-data`, green).

## Files changed

Production (2 files):
- `app/src/main/java/com/neodm/ui/screens/DownloadsScreen.kt` — battery action now opens the system settings list instead of requesting the exemption directly (fix #1); clipboard export Copy via `LocalClipboardManager` (fix #2).
- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/adblock/AdBlockEngineHolder.kt` — launched `adBlock.start()` guarded so a failed engine build can never escape as an uncaught coroutine exception (fix #6).

Test-only (4 files):
- `core-data/src/test/java/com/dreamsofts/neodm/data/JvmRoomBridge.kt` — `SynchronizedConnection` / `SynchronizedStatement` / `SharedConnectionState`; `SharedConnectionDriver.open()` wraps the shared connection; header comment documents the two-path serialization (fix #7).
- `app/src/test/java/com/dreamsofts/neodm/quickaccess/ClipboardPromptTest.kt` — grep leg updated to the planned contract (fix #2).
- `app/src/test/java/com/dreamsofts/neodm/ModuleSetTest.kt` — 4 spec-025 packages added to the expected set (fix #3).
- `app/src/test/java/com/neodm/ui/screens/BrowserChromeUiTest.kt` — NTP expectation corrected for the stripped AI Mode pill; history "Today" count 2; `library-list` scroll (fixes #4, #5).

Production (test-tag only, 1 file):
- `app/src/main/java/com/dreamsofts/neodm/browser/BrowserLibrary.kt` — `.testTag("library-list")` on the `LibraryScreen` LazyColumn (fix #5).

Production (clipboard, 1 file):
- `app/src/main/java/com/neodm/ui/screens/DownloadEditorDialog.kt` — editor Paste via `LocalClipboardManager` (fix #2).

Also changed (docs in test-only code, no behaviour):
- `app/src/main/java/com/dreamsofts/neodm/quickaccess/ClipboardPrompt.kt` — header + `ClipboardReader` KDoc updated to the one-listener, foreground-only, pref-gated contract (fix #2).

## Notes for the parent (one push + one CI run)

- The diagnostic patch (`cifix23-bridge-diag.py`) was REVERTED — `JvmRoomBridge.kt` contains only
  the fix; `git diff` on that file shows the wrapper classes, not the diagnostics. The crash log
  `core-data/hs_err_pid7932.log` was deleted (build artifact, not source).
- The `:app` suite was verified in two halves (227 + 238 = 465) because the full suite OOMs on
  this VM; the halves together cover every `:app` test class.
- The two flaky failures are timing-dependent; the 5× green `:core-data` runs and the reproduced-then-fixed
  `:app` first half are the evidence, not a single green run.
- Helper scripts left in `~/workspace` (not in the repo): `cifix23-fetch-artifact.py`,
  `cifix23-fetch-logs.py`, `cifix23-bridge-diag.py` (the diagnostic patch script, already reverted
  from the tree), `cifix23-test-reports.zip`, `cifix23-reports/`, and the `cifix23-*.log` run logs.
