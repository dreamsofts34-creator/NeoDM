# Refresh-path SW drain (final re-audit F-1, P1) — fix + proof

Date: 2026-12-03. Fix lane for NeoDM Spec 025, final re-audit finding
F-1 (`proof-final-reaudit-capture-downloads.md` §4). Clean-room: 1DM's
logic reimplemented in NeoDM's own code; no 1DM code/strings/assets
copied. No push, no CI, no SSH/VPS. Tree: `~/workspace/project-neo`,
main head `5dcac84d` (1.0.0-beta.6 build 8).

## §1. Root cause (verified in code before fixing)

The refresh path was the ONE download path with no SW prepare:

1. `resolveRefreshCapture` (`FulgurisBrowserHost.kt:2593`, pre-fix)
   never called `prepareSwForDownload`. It received a
   `prepared: ServiceWorkerDownloadBridge.Prepared?` only to close
   it — on the check-exception path, the blocked path, and after
   `coordinator.onCapture`. The `CapturedDownload` it built carried
   no `swPrepared`; the AUTO path fed the engine without a drain;
   the manual editor was built from
   `DownloadRefresh.buildRefreshInfo(info, captured)` with no
   Prepared. The call at `:2471` passed
   `takePendingSwPreparedFor(request.url)` (a leftover, if any) —
   and nothing ever CALLS `prepareSwForDownload` for the refreshed
   URL (its only call sites were `:2224` multi-select, `:2384`
   editor-open, `:2485` resolveDownload).
2. The refresh attachment hardcoded `isServiceWorker = false`
   (`BrowserRefreshCoordinator.kt:103`) and `preparedId = null`
   (`:106`).
3. Result: a worker-served refreshed link resumed over HTTP and
   failed for worker-only content, on both the auto and manual
   refresh paths.

## §2. The fix — and the second bug it exposed (tab lifetime)

The fix gives the refresh path the same trigger, then carries the
Prepared through both outcomes:

- `resolveRefreshCapture` prepares first: a leftover Prepared for
  the URL wins, else the same `prepareSwForDownload` trigger
  (installed + controlled + same-origin gate, 8 s deadline,
  fail-fast, HTTP fallback on failure/timeout — never blocks or
  drops the refresh). It runs against the refresh tab: the session
  was found by `currentTab()`'s id, so `prepareSwForDownload`'s
  `currentTab()` IS the tab that re-captured.
- The drain rides `CapturedDownload.swPrepared` (new field):
  - AUTO: `BrowserLinkRefresher.mapEvent` passes it into
    `RefreshedLink.swPrepared` (new field); `applyRefreshedLink`
    stores it in `swDrains[id]` before the validator decision, so
    both the match-resume and the mismatch-restart branches resume
    through `runWorker`, which takes the drain first. A drain
    failure falls back to HTTP in `runServiceWorker` (unchanged).
  - MANUAL: both `DownloadRefresh.buildRefreshInfo` overloads
    carry it (`.setServiceWorker` / `.setPreparedId` /
    `.setSwPrepared`); the editor holds it (editor-holds-drain —
    `openEditor` → `editorSwPrepared`, dismiss closes it, confirm
    records `lastConfirmedSwPreparedId` BEFORE closing the editor,
    exactly like `confirmDownloadEditor`). The confirm threads it
    through `NeoEngine.replaceUrlAndResume` →
    `NeoViewModel` → `DownloadCommands.replaceUrlAndResume` →
    `DownloadEngine.attachSwDrain` (new seam, default no-op) →
    `swDrains[id]`, then resumes. The commands layer reads the row
    FIRST, so a drain is never stored for a row that no longer
    exists (a false return leaves the drain with `NeoState`, which
    closes it).
- `attachmentFor` now reports the OLD row's truth:
  `isServiceWorker = download.sourceType == SERVICE_WORKER`.
  `preparedId` stays null — no live Prepared exists when the tab
  opens; the hand-off attaches the live Prepared at capture time.
- Close-on-error/blocked is kept: check exception, blocked /
  redirected, and a capture no session consumed still close the
  Prepared, exactly once. A carried Prepared is never closed by
  the host.

### The tab-lifetime bug (found by the new tests, fixed in this lane)

The first version of this fix passed the drain but the three
success-path host tests failed on "no `release`": closing the
referer tab destroys the tab's bridge
(`WebPageTab.destroy()` → `destroyWebView()` →
`serviceWorkerBridge?.destroy()` →
`ServiceWorkerDownloadBridge.destroy()`, which closes every
active Prepared) — and `resolveRefreshCapture` closed the tab
right after the capture. The drain's chunks are pulled through
the referer tab's page (the worker's fetch + the page-side pull
loop), so the tab must live exactly as long as the drain. This
was a REAL production bug in the naive fix, not a test artifact:
an AUTO refresh would have drained a closed stream, fallen back
to HTTP, and failed for worker-only content anyway.

Fix: `RefreshSwDrain` (new, private in `FulgurisBrowserHost.kt`)
— a `SwPreparedDrain` decorator whose `close()` releases the
stream AND closes the referer tab (posted to `hostScope`, Main —
the engine calls `close()` from a worker thread and tab teardown
touches UI state). The engine closes the drain when its run ends
(success, failure, cancel — `runServiceWorker`'s finally,
`cancel()` for a never-started drain) and the editor closes it
on dismiss, so the tab closes on every terminal state, exactly
once (both halves are idempotent). `resolveRefreshCapture` now
skips its immediate `closeTabById` when a drain is carried, on
both the AUTO and MANUAL branches; a plain refresh still closes
the tab at once, as before.

### Playlist guard (both paths)

A playlist row cannot use a drain — `runPlaylist` runs before
the drain take in `runWorker`, so a stored drain would strand in
`swDrains` until a cancel. `applyRefreshedLink` and
`DefaultDownloadCommands.replaceUrlAndResume` both close the
drain for a playlist row instead of storing it; the refresh
still completes over HTTP. (A worker-only playlist manifest is
still an open limitation — the segment fetch path, not the
single-file drain path.)

### Discard-path closes (engine)

`launchRefreshAwait` closes `fresh.swPrepared` when the row is
gone or no longer `REFRESHING_LINK` (a fresh link arriving for a
cancelled download) — the engine never stored it, so nobody else
would close it.

## §3. Files changed

| File | Change |
|---|---|
| `app/.../neo/FulgurisBrowserHost.kt` | `RefreshSwDrain` (new); `resolveRefreshCapture` prepares via the trigger, carries the drain in the capture, closes the tab only when no drain is carried; stale "preparing here would be pure waste" comment in `resolveDownload` corrected |
| `app/.../neo/BrowserRefreshCoordinator.kt` | `attachmentFor`: `isServiceWorker` from the old row's `sourceType`; `preparedId` stays null with the reason documented |
| `app/.../model/NeoState.kt` | `NeoEngine.replaceUrlAndResume` gains `swPrepared: SwPreparedDrain? = null`; `confirmRefreshDownloadEditor` records `lastConfirmedSwPreparedId` before closing the editor, passes the drain, closes it when the engine is absent or the confirm fails |
| `app/.../neo/NeoViewModel.kt` | `replaceUrlAndResume` override passes the drain through |
| `automation/.../DownloadCommands.kt` | Interface + `DefaultDownloadCommands.replaceUrlAndResume` gain the drain param; row read first, then attach (non-playlist) or close (playlist), then resume |
| `core-engine/.../DownloadEngine.kt` | `attachSwDrain(id, drain)` (default no-op) |
| `core-engine/.../EngineImpl.kt` | `attachSwDrain` override (`swDrains[id] = drain`); discard-path closes in `launchRefreshAwait`; drain store (+ playlist close) in `applyRefreshedLink` |
| `core-engine/.../LinkRefresher.kt` | `RefreshedLink.swPrepared: SwPreparedDrain? = null` |
| `feature-browser/.../LinkRefreshFlow.kt` | `CapturedDownload.swPrepared`; `mapEvent` passes it through |
| `feature-browser/.../DownloadRefresh.kt` | Both `buildRefreshInfo` overloads carry the drain |
| `app/src/test/.../FulgurisBrowserHandoffTest.kt` | §F-1 tests (+5), `FakeEngine.replaceUrlAndResume` recording |
| `app/src/test/.../NeoStateDownloadEditorTest.kt` | Refresh-confirm tests (+2), `FakeEngine.replaceUrlAndResume` recording, `FakeDrain` close counting |
| `app/src/test/.../BrowserRefreshCoordinatorTest.kt` | Attachment SW-mark test (+1) |
| `app/src/test/.../QuickAccessTest.kt`, `UiRoutingTest.kt`, `NeoViewModelScheduleTest.kt` | Mechanical signature update of the `DownloadCommands` fake (`swPrepared` param, still returns false) — no behaviour change |
| `core-engine/.../SwHandoffEngineTest.kt` | AUTO refresh drain test (+1) |
| `feature-browser/.../DownloadRefreshTest.kt` | Drain-carry tests (+3) |
| `feature-browser/.../LinkRefreshFlowTest.kt` | Drain passthrough test (+1) |
| `automation/.../DownloadCommandsTest.kt` | Attach / gone-row / playlist tests (+3), `FakeDownloadEngine.attachSwDrain` recording |
| `specs/025-1dm-logic-parity/1dm-parity.md` | §10 "Refresh link" row → done (see §5) |
| `specs/025-1dm-logic-parity/proof-gap-refresh-sw-drain.md` | This file |

### What did NOT change

- Single-link / multi-select / media-sheet / long-press paths
  (`resolveDownload`'s prepare call is untouched — one stale
  comment corrected), `EngineImpl.kt` progress emit /
  `DROP_OLDEST` / `tryEmit`, `SafeMode`, `TabsManager`,
  `MainActivity`, `WebPageClient` / `RequestPipeline` (crash
  lane), the refresh UI itself.

## §4. Verification (test counts)

Runs (shared daemon rule: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, scoped runs
only, counts parsed from JUnit XML with ElementTree, XML freshness
by mtime; fresh log per run). No test was weakened, deleted, or
skipped.

| # | Run (log) | Result |
|---|---|---|
| 1 | `:feature-browser:testDebugUnitTest --tests DownloadRefreshTest, LinkRefreshFlowTest` (`/tmp/f1-run1-feature-browser.log`) | PASS: **DownloadRefreshTest 7/0, LinkRefreshFlowTest 11/0** (XMLs ≤ 3 s old) |
| 2 | `:automation:testDebugUnitTest --tests DownloadCommandsTest` (`/tmp/f1-run2-automation.log`) | PASS: **DownloadCommandsTest 39/0** (XML 0 s old) |
| 3 | `:core-engine:testDebugUnitTest --tests SwHandoffEngineTest` (`/tmp/f1-run3-engine.log`) | PASS: **SwHandoffEngineTest 7/0** (XML 1 s old) |
| 4 | `:app:testDebugUnitTest --tests FulgurisBrowserHandoffTest, NeoStateDownloadEditorTest, BrowserRefreshCoordinatorTest` (`/tmp/f1-run4-app.log`) | **FAIL (3 failures)** — the tab-lifetime bug (§2): the three success-path refresh tests saw a `release` — the referer tab close destroyed the bridge and killed the drain. No test changed; production fixed instead (see §4.1) |
| 5 | Same `:app` run as #4 (`/tmp/f1-run5-app.log`) | PASS: **FulgurisBrowserHandoffTest 51/0, NeoStateDownloadEditorTest 33/0, BrowserRefreshCoordinatorTest 12/0** (XMLs 6 s old) |
| 6 | `:app:testDebugUnitTest --tests QuickAccessTest, UiRoutingTest, NeoViewModelScheduleTest` (`/tmp/f1-run6-app-fakes.log`) | PASS: **QuickAccessTest 4/0, UiRoutingTest 2/0, NeoViewModelScheduleTest 7/0** (XMLs 2 s old) |

New tests added in this lane (15):

- `FulgurisBrowserHandoffTest` (+5, 46 → 51): AUTO refresh of a
  worker-served URL drains through the worker (Prepared consumed
  by the engine via `RefreshedLink.swPrepared`, no editor, no
  release; tab stays open while the drain is live, drain close
  closes the tab); manual editor carries the drain and confirm
  hands it to the engine (replace + resume with the drain id,
  `lastConfirmedSwPreparedId` recorded, no release, tab still
  open); manual dismiss closes the drain (release for the prepared
  id) and the tab; non-servable refreshed link unchanged (no
  prepare attempted, plain HTTP, tab closes at once); failed
  prepare falls back to HTTP and the refresh still completes
  (well inside the 8 s deadline).
- `SwHandoffEngineTest` (+1, 6 → 7): AUTO refresh drains —
  probe 410s (`LINK_EXPIRED`), refresher answers an unreachable
  fresh URL (port 1) plus the drain; COMPLETED row with the
  drain's bytes, drain runs exactly once, closed after the run.
- `DownloadRefreshTest` (+3, 4 → 7): both `buildRefreshInfo`
  overloads carry the drain (SW flag + id + drain); no drain
  stays plain HTTP.
- `LinkRefreshFlowTest` (+1, 10 → 11): `mapEvent` passes the
  drain into the `RefreshedLink`.
- `BrowserRefreshCoordinatorTest` (+1, 11 → 12): `attachmentFor`
  marks an SW-served row, plain row stays false, `preparedId`
  null in both.
- `NeoStateDownloadEditorTest` (+2, 31 → 33): refresh confirm
  hands the drain to the engine and records its id (no close);
  a failing confirm closes the drain.
- `DownloadCommandsTest` (+3, 36 → 39): `replaceUrlAndResume`
  attaches the drain before resuming; gone row never attaches
  (false, no resume, drain left with the caller); playlist row
  closes the drain instead of stranding it (resume still runs).

Guard: `FulgurisBrowserHandoffTest` re-run 51/0 (baseline 46/0
+ 5 new F-1 tests, 0 failures).

## §4.1 Fix round inside the lane (no test weakened, none deleted/skipped)

- Round 1: the three success-path host tests failed on the
  `none { "release" }` assertion (run 4, 51 tests / 3 failures).
  Root cause was production, not the tests: `closeTabById`
  after the capture destroyed the tab's bridge, which closes
  every active Prepared (`ServiceWorkerDownloadBridge.destroy()`).
  Fixed in PRODUCTION only (`RefreshSwDrain` + deferred tab
  close, §2); the tests were EXTENDED, not weakened — they now
  also assert the tab lifetime (stays open while the drain is
  live, closes when the drain ends; plain refresh still closes
  at once). Run 5 went green with no test change to the
  assertions that failed.

## §5. Checklist updates

`specs/025-1dm-logic-parity/1dm-parity.md` §10:

- Row "\"Refresh link\" row action: open referer in a new tab
  with `DownloadInfo` attached; re-capture → editor pre-filled
  (old folder/filename, NEW URL); confirm replaces URL on the same
  row and resumes it (same row, same ID — not a new download)"
  (line 369): `partial — 2026-12-03 (final re-audit F-1)` →
  **`done — 2026-12-03`** with this proof + the test counts in
  §4 (FulgurisBrowserHandoffTest 51/0, SwHandoffEngineTest 7/0,
  NeoStateDownloadEditorTest 33/0, BrowserRefreshCoordinatorTest
  12/0, DownloadRefreshTest 7/0, LinkRefreshFlowTest 11/0,
  DownloadCommandsTest 39/0).

§4 header check (task instruction): the coverage header already
reads "§4: 37 / Total: 550" (verified this lane) — correct, left
unchanged.

## §6. Known limitations (not gaps)

- A worker-served PLAYLIST refresh cannot drain (the segment
  coordinator runs before the drain take); the drain is closed
  and the refresh completes over HTTP. Same limitation as the
  pre-existing single-file drain design, documented at both
  close sites.
- A paused / long-queued refresh drain keeps its referer tab
  open until the drain ends (success, failure, or cancel) — the
  tab is the stream's only source. A resume after the drain is
  gone falls back to HTTP (the established Gap-1 pattern).
- `runServiceWorker` truncates the `.part` and writes the full
  drained file from zero: a match-branch AUTO refresh re-downloads
  the whole file through the worker instead of resuming at the
  durable offset (an HTTP resume is impossible for worker-only
  content; the bytes are correct and the row keeps its id).
