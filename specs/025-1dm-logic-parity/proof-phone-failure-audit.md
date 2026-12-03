# Phone-failure audit — Beta.6 (md5 495e76bb) — tracker

Failure-based audit, owner correction 2026-12-03 13:58 PKT: NOT copy-paste.
Find the problems IN OUR CODE, using 1DM as the reference; match 1DM's LOGIC
in our own code. No pasted 1DM code, no base swap, no core replacement.
Three lanes (crash / download / UX), all parent-verified from disk.
Per-lane proofs: `proof-phone-failure-crash.md`, `proof-phone-failure-download.md`,
`proof-phone-failure-ux.md`.

**Counts are per-lane runs, NOT additive:** `FulgurisBrowserHandoffTest` (52) and
`NeoStateDownloadEditorTest` (38) were run by both the UX lane (inside its 175)
and the download lane (inside its 90) — same classes, different runs. Do not sum
lane totals.

## B-1 — Browser crashes on search, no tab opens

### Root cause: mechanism proven; exact throwing line NOT proven
The 04:53 fix could not have stopped this crash:
- **P0-1 — the clean-start signal could never fire.** `markCleanStartup()` ran
  only on page finish, but the home tab never finishes a page
  (`HomePageInitializer.initialize = Unit`), so `lastStartCrashed` stayed true
  forever and the restore guard dropped the current tab on *every* start.
  Fixed: `notifyTabViewInitialized()` now calls `markCleanStartup()` when
  restore completed with a live WebView or zero tabs (a failed thaw does NOT
  clear the marker).
- **P0-2 — the crash is upstream of every 04:53 guard.** No tab ever opens, so
  the intercept chain never fires. Unguarded throw points: `WebPageTab.createWebView()`
  via thaw, and the live `webView!!` in `TabsManager.onTabChanged` (an NPE there
  kills the process during startup restore). Fixed: thaw wrapped in try/catch
  with `thawFailure` recorded + partial WebView destroyed + `latentTabInitializer`
  kept for retry (`takeThawFailureDetail()`); `webView!!` replaced by null-check
  → failure dialog (1DM §12 behaviour); `notifyTabViewInitialized()` moved
  after the switch; `tabChanged` try/catch → `host.onTabCreateFailed(...)`.
- **P1-4 — persisted `-1` recent-tab indices** defeated the crash-loop drop
  (`saveCurrentSession` wrote raw `indexOf`, `-1` for unsavable tabs). Fixed:
  new pure `recentIndicesFor` (drops unmapped tabs, never persists `-1`) and
  `resolveRestoreCurrentIndex`.
- **P0-3 — prime suspect, NOT proven:** `WebPageTab.loadUrl` ran ~20 unguarded
  WebSettings/profile-header calls (incl. WebViewCompat custom-header sync 1DM
  never makes) on the first real navigation — the search URL is the first
  real-domain application of that path. Now each guarded with `runCatching`
  (fail-open) and logging. A device-specific platform throw there, a native
  WebView/renderer crash (not catchable in Kotlin), or the thaw/NPE path remain
  candidates for the exact line.
- Also: `saveState()` try/catch with minimal-bundle and bare-Bundle fallbacks;
  `refreshDetectedMedia()` posted to the main thread (was mutating Compose state
  from the WebView network thread); `AdBlockEngineHolder.start()` catch widened
  `Exception` → `Throwable` (rethrowing `CancellationException`).

### Verification (crash lane)
- `:fulguris-core` **21/21, 0 failures** — CrashRestoreDropTest 6,
  RestoreCurrentIndexTest 5, RecentIndicesForTest 3, TabCreateFailureTest 4,
  PhoneFailureThawAndLoadTest 3 (3 new tests).
- `:app` **67/67, 0 failures** — CrashLoopRearmTest 3 (incl. new "a clean start
  that never loads a page still marks the next start clean"), CrashDecisionTest 5,
  TabImportDecisionTest 5, FulgurisBrowserHostEdgeStateTest 2,
  FulgurisBrowserHandoffTest 52.
- `:feature-browser` `compileDebugKotlin` BUILD SUCCESSFUL.
- No test deleted/weakened/skipped.

### Still unverified (B-1)
- Phone verdict on a build containing these fixes (does search open a tab? is the
  crash loop gone? does the tab-creation-failure dialog ever appear?).
- Exact throwing line of the original search crash. Evidence that would prove it
  (proof §7): Debug-logs export after a crash (the new `runCatching` guards now
  log the exact failing call), logcat `AndroidRuntime` `FATAL EXCEPTION` stack
  trace, and whether search crashes from a fresh home-only start vs. after
  opening a tab another way.

## B-3 — Downloads never start, not even from a direct link

### Root cause: NOT found deterministically from the tree
The direct-link path traced end to end (listener → hand-off → editor →
`startCapture` gates → engine enqueue → worker) is code-sound on the happy path,
each step with a fallback or UI surface. No single deterministic root cause exists
in the tree. The failure must be phone-state-dependent — a probe failing on the
owner's network, an uncaught exception in the previously unguarded hand-off, or
a warn/storage park that never resolves on the device. No root cause was invented.

### Fixes landed (download lane)
- **P0 — unguarded download hand-off** (`FulgurisBrowserHost.kt`,
  `resolveDownload` ~2498, `resolveRefreshCapture` ~2709,
  `onOverlayVideoPlayerDownload` ~3005). Any exception in SW prepare / ad-block
  check / resource-list restore / DownloadInfo build / skip decision / editor open
  used to kill the hand-off **silently** — no toast, no editor, no row. That
  matches B-3 exactly. Now wrapped in try/catch (CancellationException rethrown,
  drain closed first): on failure, close the un-handed-off SW drain, log via
  `NeoLog.e` ("Download hand-off failed"), toast "Could not start download"
  (refresh: "Could not refresh the download" + `cancelSession`/`closeTabById`).
  1DM ref: FEATURE_MAP §9, exception path toasts.
- **P1 — premature "Download started" toast** (`NeoState.kt`,
  `announceDownloadStarted` ~3859). It toasted success before the async engine
  enqueue ran, so a probe failure left a Paused row after the user was told it
  started. Toast removed; filter reset only.

### Verification (download lane)
- Scoped run, log `specs/025-1dm-logic-parity/logs/phone-failure-download-gate9.log`
  — BUILD SUCCESSFUL in 1m 28s. JUnit XML parsed with ElementTree, mtime fresh.
- `FulgurisBrowserHandoffTest` **52/0** (new test "handoff failure outside the
  ad-block check toasts instead of vanishing" PASS).
- `NeoStateDownloadEditorTest` **38/0** (new test "starting a download does not
  claim success before the engine runs" PASS).
- **Total 90/0.** No test deleted/weakened/skipped.

### Documented, not fixed (B-3)
- FAILED probe rows map to Paused in the list, indistinguishable from
  user-paused; `errorReason` only on the detail screen.
- Probe is synchronous at enqueue — a probe failure fails the row immediately
  with no retry episode and no toast; worst case the row parks in PROBING ~2 min.
- P2s: warn-capture displacement is silent; `openEditor` delay-cancel path can
  leak a drain; host-gate Retry-After up to 300 s delays enqueue.

### Still unverified (B-3)
- Phone check on the next build: tap a direct link, expect editor / row /
  "Could not start download" toast. If still nothing, the **Debug-logs export**
  (Settings → Debug logs → save as .txt) settles it: look for
  `Download hand-off failed` / `Could not start download` lines, the row's
  detail-screen `errorReason`, plus network/roaming state, storage permission
  state (Poco M3 is API 29/30), and warn-before-data dialog behaviour. If the
  guard toast appears, its `NeoLog.e` line names the exact failing step.

## B-2 — UI/UX flow very bad

### Fixes landed (UX lane) — all P0
- **F-1 — Every download start and every bottom-tab switch destroyed the browser
  page.** `NeoState.go()` unconditionally set `pageUrl = null`, and every start
  called `go(Downloads)`. Returning to Browser showed the NTP; the search had to
  be redone after every download. 1DM keeps the browser underneath the downloader.
  Fixed: `go()` no longer clears `pageUrl`; starting a download no longer
  navigates — the user stays on the page with the progress row under the toolbar;
  `handleBack()` page branches now run only on the Browser tab, and the
  `BackHandler` enabled condition mirrors it.
- **F-2 — Storage-permission denial dead-ended the download** (Poco M3 = API 29/30,
  so this gate fires on every first download). Denial dropped the held start, so
  rationale "Try again" → grant → nothing started; "Open Settings" → grant →
  nothing resumed either. Fixed: denial retains the held start; only explicit
  Cancel/dismiss abandons it (new `abandonHeldStorageStart()`, which closes the SW
  drain and wipes the cookie); `MainActivity.onResume()` resumes a held start
  granted in Settings.
- **F-3 — Bulk import/batch on mobile data silently lost all but the last link.**
  The single `pendingWarnUrl` slot was overwritten per link. Fixed:
  `pendingWarnUrlQueue`; confirm starts all.
- **F-4 — Warn dialog asked about an anonymous "this download" after the editor
  had closed.** Fixed: dialog now names the single file, or the count for bulk.
- **F-5 — Blocked-download notice never rendered.** Host set the state, Settings
  toggle existed (default ON), KDoc promised a 3000 ms SnackBar — but no
  composable rendered it, so a blocked download vanished silently (looks exactly
  like "download never starts"). Fixed: `BlockedDownloadSnackbar` with Dismiss /
  Allow once, 3 s auto-dismiss per 1DM.

### Reported, not fixed (B-2)
- **P1:** app launches on Downloads instead of the browser (one-line fix, but
  contradicts the deliberate "Downloads is home" stance — needs the owner's call);
  battery prompt fires the moment the first download starts; a second capture
  while the warn dialog is up displaces the first (near-unreachable).
- **P2:** capture flow forces notification → panel → editor even for a single
  file; warn-cancel silence (matches 1DM, noted only).
- **Checked and clear:** search suggestions ON by default; warn dialog timing on
  Wi-Fi correct; omnibox loads search in current tab; page-error/SSL/crash states
  all render with next steps.

### Verification (UX lane)
- One fresh run, log `/tmp/ux-fix-run4.log` — BUILD SUCCESSFUL in 52s.
  **175/0, 0 skipped** (Browser 68, Editor 38, Storage 17, Handoff 52 — all 13
  new tests PASS by name). No test deleted/weakened/skipped.
- Files: `NeoState.kt`, `NeoDmApp.kt`, `MainActivity.kt` (+ 13 new tests across
  `NeoStateBrowserTest`, `NeoStateDownloadEditorTest`, `StoragePermissionGateTest`).

### Still unverified (B-2) — phone-only manual checks M-1–M-6 (tap-by-tap in proof)
M-1 page preservation across tab switches and download start; M-2 permission
deny→retry→grant and Settings round-trip resume; M-3 blocked-download snackbar on
a real blocked file; M-4 bulk import of 3 links on mobile data; M-5 warn dialog
naming the file; M-6 Back on Downloads not touching the hidden WebView.

## Environment obstacles (all three lanes — not code)
- `/tmp` (512 MB tmpfs) hit 100% full from MX Player decompile scratch
  (`/tmp/mxdex-all` 295 MB + `mxdex*-out`) — broke Robolectric native extraction
  for the crash and download lanes. Neither lane deleted the other lane's scratch.
  Workaround that worked: `TMPDIR=/home/hatch/workspace/tmp` (or
  `-Djava.io.tmpdir` inside `JAVA_TOOL_OPTIONS` — Linux HotSpot ignores `$TMPDIR`).
  **The MX scratch is still on disk; deleting it would free ~300 MB+. The MX lane
  is complete and its deliverable is the zip — the parent should confirm deletion.**
- Gradle journal-lock contention from three concurrent lanes; an idle daemon holds
  the `journal-1` lock. Retry-once rule applied.
- Crash lane hit a stale Kotlin incremental-cache failure, fixed by
  `rm -rf fulguris-core/build` (same failure class as the Beta.6 VPS rebuild).

## What is still unverified overall
- **Phone verdict on a build containing these fixes** — the single most important
  next step. No unit test can reproduce the phone failures (real WebView + real
  network + real device state).
- **Exact throwing line of the original search crash** — needs the owner's
  Debug-logs export after a crash, or logcat `AndroidRuntime FATAL EXCEPTION`.
- **Exact download blocker on the phone** — needs the Debug-logs export after
  tapping a direct link (look for `Download hand-off failed` / `Could not start
  download`).
- **B-2 P1 owner call:** launch on Downloads vs. browser as home.
- Nothing was pushed, no CI run, no VPS/SSH, WMA untouched. The parent does ONE
  push + ONE CI after landing green.
