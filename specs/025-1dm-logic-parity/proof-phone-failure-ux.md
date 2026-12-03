# Phone-failure UX audit — proof (Symptom 2: "UI/UX flow very bad")

Date: 2026-12-03. Lane: failure-analysis, Symptom 2 (owner verdict 13:52 PKT,
Poco M3). Scope: flows (a) app start → browser home → search → tab → page
load, (b) link tap → editor → list → progress → completion, (c) warn /
permission / error states. Reference: `ux-audit.md` (49 UX rows),
`1dm-parity.md` §29, `~/workspace/research_notes/1dm/FEATURE_MAP.md`,
decompiled 1DM tree (read as text, analysis only).

Owner correction (13:58 PKT) honoured throughout: 1DM is the reference for
LOGIC/FLOW, never a source to copy. No 1DM code, strings, layouts or assets
were pasted. Our visual design (cream/ink/orange, Geist, Chrome-like
screens) is unchanged — only flows changed, to 1DM's.

## Method

Walked each flow in OUR tree end to end (screen → state → host → engine)
and compared each step against 1DM's flow:

- App start: `MainActivity.kt` (NavHost start destination, `onResume`),
  `NeoDmApp.kt` (shell, bottom bar, dialogs, snackbars), `NeoState.kt`
  (all flow state), `BrowserScreen.kt`, `OmniboxBar.kt`,
  `DownloadEditorDialog.kt`, `DownloadsScreen.kt`,
  `FulgurisBrowserHost.kt` (tab/page wiring), `FulgurisBrowserPage.kt`
  (WebView hosting), `StoragePermissionGate.kt`,
  `NetworkAvailability.kt`.
- 1DM side: FEATURE_MAP §0 (MainActivity IS the browser —
  `BrowserActivity`, `MainActivity extends BrowserActivity`), §9
  (hand-off order, skip-editor decision, blocked-download SnackBar
  3000 ms with action, "no silent gate" rule), §12 (tabs), §5/§6
  (capture → media sheet → editor).

## Findings

### P0 — fixed in this lane

**F-1 — Every download start (and every bottom-tab switch) destroyed the
browser page.** `NeoState.go()` unconditionally set `pageUrl = null`
(`NeoState.kt`, old `go()`), and `showDownloads()` called `go(Downloads)`
on every start. Returning to Browser showed the NTP, not the page — the
search had to be redone after every download. 1DM: the browser is the
main activity and the downloader is a separate activity on top of it;
starting a download never touches the browser underneath, and returning
shows the same page. The host's current tab still held the page
(`FulgurisBrowserHost.setTabView` / `onTabChanged` keep `pageUrl` in
sync; `FulgurisBrowserPage` only unregisters the view on dispose, never
destroys it) — only the UI state was lost.
Fix: `go()` no longer clears `pageUrl` (it belongs to the current tab;
switching tabs is not navigation); `showDownloads()` replaced by
`resetFilterForNewDownload()`-style announce with NO navigation — the
user stays where they are, progress shows in the browser's
`ActiveDownloadProgressRow` (tap → Downloads, as spec 021 B-11 already
built); `handleBack()` page branches now run only on the Browser tab, so
Back on Downloads never drives the hidden WebView; the `BackHandler`
`enabled` condition in `NeoDmApp.kt` mirrors it (otherwise Back on
Downloads would stop exiting the app while doing nothing).

**F-2 — Storage-permission denial dead-ended the download (Poco M3 =
API 29/30, so this gate fires on every first download).**
`onStoragePermissionResult(denied)` dropped the held start
(`pendingStorageUrl = null`, capture drain closed). The rationale
dialog's "Try again" then re-asked the permission and, on grant, started
nothing — the user had to redo the whole capture/editor flow. The
"Open Settings" path was a second dead end: granting in Settings never
resumed anything (no result callback for the Settings round-trip).
1DM's flow has no such trap: a held download survives the permission
round-trip. Fix: denial RETAINS the held start; only an explicit abandon
drops it (new `abandonHeldStorageStart()` — closes the drain, wipes the
session cookie, toasts "Download cancelled"); rationale Cancel/dismiss
and Settings Cancel/dismiss call abandon; "Open Settings" hides the
dialogs but keeps the held start; `MainActivity.onResume()` re-enters
the grant result when a start is held and the permission is now
granted.

**F-3 — Bulk import / batch download on mobile data silently lost all
but the last link.** `startDownload()`'s warn branch overwrote the
single `pendingWarnUrl` slot per link (`ImportLinksDialog` /
`BatchDownloadDialog` loop `startDownload` per link); confirming started
only the last link. Fix: `pendingWarnUrlQueue` overflow — the first link
stays the head, further links queue; `confirmWarnDownload()` starts head
+ queue; `cancelWarnDownload()` clears both. The warn dialog now names
the count for bulk ("These N downloads…").

**F-4 — The warn dialog asked about an anonymous "this download".**
The editor had already closed when the dialog appeared, so the user
could no longer see which file it meant. Fix: `pendingWarnFileName` /
`pendingWarnCount`; the dialog names the single file
("“clip.mp4” will use your mobile data allowance") or the count for bulk.

**F-5 — The blocked-download notice never rendered.** `showBlockedDownload`
was called from the host (4 call sites in `FulgurisBrowserHost.kt`),
the state held `blockedDownloadUrl` / `blockedDownloadRule` /
`blockedDownloadKey`, the Settings toggle existed (default ON), and the
KDoc promised "the 3000 ms SnackBar with action" — but NO composable
rendered it. A blocked download vanished silently, which looks exactly
like "download never starts". 1DM: SnackBar 3000 ms with action
(FEATURE_MAP §9). Fix: `BlockedDownloadSnackbar` in the bottom slot of
`NeoDmApp.kt` (Download blocked + URL + rule + Dismiss / Allow once),
auto-dismiss after 3 s via `LaunchedEffect(blockedDownloadKey)`
(1DM's timing; the held pop-up stays persistent per Gap 13 — the
blocked download holds nothing, so the 3 s rule applies).

### P1 — reported, not fixed in this lane

**P1-1 — App launches on Downloads, not the browser.** `NeoState`
defaults `navTab = Downloads` and the NavHost start destination is the
Downloads route. 1DM opens straight into the browser (FEATURE_MAP §0).
Every launch costs the owner a tap to reach search. Fix sketch: default
`navTab = Browser`. NOT changed here: it contradicts the deliberate
"Downloads is the app's home, not the browser" stance recorded in
`handleBack`'s KDoc — needs the owner's call, not a lane decision.

**P1-2 — Battery-optimization prompt fires the moment the first
download starts.** `DownloadsScreen`'s `LaunchedEffect` pops
`BatteryPromptDialog` as soon as any download runs and the app is not
whitelisted (Poco M3 / Xiaomi will trigger this). It used to stack on
the download-start yank (F-1); with F-1 fixed it can only appear while
the user is already looking at Downloads, so the interruption is now
bounded. 1DM has the same prompt (UX-21) but from menu/first-run, not
mid-download. Fix sketch: defer until the first download completes or
the user opens Settings → Help; keep once-per-session.

**P1-3 — A second browser capture while the warn dialog is up
displaces the first.** `startCapture()`'s warn branch closes the
previous pending capture's drain and replaces it. Near-unreachable in
practice (the warn AlertDialog blocks taps on the page behind it), but
the code path exists. Fix sketch: a `pendingWarnCaptureQueue`
symmetric to the URL queue in F-3.

### P2 — reported, not fixed

**P2-1 — Capture flow is 3 taps for a single file** (notification →
media panel → editor). 1DM's direct-download hand-off goes straight to
the editor (FEATURE_MAP §9); the panel is for choosing among several.
Ours forces the panel even when exactly one file was detected. Fix
sketch: when `detectedMedia.size == 1`, the notification tap opens the
editor for that item directly.

**P2-2 — Cancel on the warn dialog is silent** (no toast, no row).
Matches 1DM (cancel = drop), so this is noted, not a divergence. No fix.

### Checked and clear (not findings)

- Search suggestions: ON by default (`BrowserSettings.searchSuggestEnabled
  = true`, test `search suggestions default on`). The Beta.4 "no search
  suggestions" is not a flow divergence; the suggest fetch yields no
  rows (never an error row) on any failure, by design.
- Warn dialog on Wi-Fi at startup: NOT a bug — `NetworkAvailabilitySource`
  reads synchronously in `init`, so `activeIsWifi` is correct before the
  first download can be started.
- Omnibox submit → `openOrLoadUrl` loads in the CURRENT tab (1DM's
  behaviour); search-URL resolution, clipboard row, history rows and
  the dropdown are Chrome-shaped and wired.
- Error states render: page-error card with Retry, SSL interstitial,
  "Aw, Snap!" crash card, tab-create-failed dialog — all present with
  next steps.
- `goHome()` clearing `pageUrl` is intentional (Home = NTP), and the
  tab switcher restores the page via `setTabView` — untouched.

## Fixes landed (files)

- `app/src/main/java/com/neodm/ui/model/NeoState.kt`
  - `go()` (line ~2571): no longer clears `pageUrl`.
  - `handleBack()` (line ~2797): page branches gated on
    `navTab == NavTab.Browser`.
  - `announceDownloadStarted()` → filter-reset only, no navigation,
    no toast (see note below on the merged sibling change).
  - `pendingWarnUrlQueue` (line ~933) + `pendingWarnCount` /
    `pendingWarnFileName` + queueing confirm/cancel.
  - `onStoragePermissionResult()` (line ~2920): denial retains the
    held start; `abandonHeldStorageStart()` (line ~2964) is the only
    drop path; `cancelStoragePermission()` is hide-only now.
- `app/src/main/java/com/neodm/ui/NeoDmApp.kt`
  - `BackHandler` `enabled` mirrors the Browser-only page branch.
  - Warn dialog names the file / bulk count.
  - Rationale + Settings dialogs: Cancel/dismiss → abandon; "Open
    Settings" → hide-only.
  - `BlockedDownloadSnackbar` (line ~587) + 3 s `LaunchedEffect` on
    `blockedDownloadKey` + bottom-slot branch.
- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt`
  - `onResume()` (line ~511): held storage start + permission now
    granted → re-enter the grant result (Settings round-trip resume).
- Tests (new, 13 — all passing, see below):
  - `NeoStateBrowserTest`: page preserved across tab switches; start
    stays in browser; Back on Downloads doesn't drive the hidden
    WebView; blocked-download notice + Allow once; notice silent when off.
  - `NeoStateDownloadEditorTest`: warn queue confirms all 3; warn
    cancel clears the queue; dialog names the single file; no single
    name for bulk.
  - `StoragePermissionGateTest`: deny → Try again → grant resumes the
    held URL start; deny retains the held capture; abandon drops the
    held start + closes its drain; cancel-for-Settings keeps the held
    start.

Merged concurrent change (sibling phone-failure-audit lane, NOT mine):
the same `announceDownloadStarted()` had its "Download started" toast
removed in the tree while this lane ran — the toast claimed success
before the async enqueue ran. My first run caught the conflict (their
test `starting a download does not claim success before the engine runs`
failed on my kept toast); I aligned to their rule (row appearing is the
feedback, no toast) and my browser test asserts `toastMessage == null`.
No test was deleted, weakened or skipped.

## Verification

Scoped unit tests, quiet tree, per instructions
(`ANDROID_ENV.sh`, `JAVA_TOOL_OPTIONS` with IPv4 + tmpdir — see note,
Gradle `-Xmx2048m`, fresh log per run, JUnit XML counted with
ElementTree, freshness by mtime):

| Run | Classes | Result |
|---|---|---|
| run 2 (`/tmp/ux-fix-run2.log`) | NeoStateBrowserTest 68, NeoStateDownloadEditorTest 38, StoragePermissionGateTest 17 | 123/0 (FulgurisBrowserHandoffTest aborted at class setup — Robolectric artifact fetch, see note) |
| run 3 (`/tmp/ux-fix-run3.log`) | FulgurisBrowserHandoffTest | 52/0, BUILD SUCCESSFUL |
| run 4 (`/tmp/ux-fix-run4.log`) | all four classes, one run | **175/0, 0 skipped, BUILD SUCCESSFUL** — all 13 new tests PASS by name |

Note on runs 2–3: the Handoff class first failed ONLY at class setup
(`Failed to fetch maven artifact org.robolectric:android-all-instrumented`)
because `/tmp` (512 MB tmpfs, 87% full — dominated by another lane's
MX-Player dex artifacts, not deleted) had no room for the ~100 MB
artifact. Fixed for the run by routing the test JVM's tmpdir to
`~/workspace/tmp` via `JAVA_TOOL_OPTIONS`
(`-Djava.io.tmpdir=/home/hatch/workspace/tmp` — the Gradle-daemon
`-Djava.io.tmpdir` does NOT reach forked test JVMs). This is a run
environment quirk, not a code issue; a future full-gate run on this VM
should use the same `JAVA_TOOL_OPTIONS` tmpdir override.

No push, no CI, no VPS/SSH, no WMA touched. Tracker and verdict files
NOT edited (coordinator synthesises those).

## Still unverified — phone-only manual checks for the owner

All of these need the real phone (WebView + system permission dialogs +
real network); unit tests cannot reproduce them.

- **M-1 (F-1):** Open the app → Browser → search "test file" → open a
  result page → tap Downloads → tap Browser. Expect: the same result
  page, not the home page. Then, on a page, long-press a direct link →
  Download → Start. Expect: you STAY on the page; the progress row
  appears under the toolbar; tapping it opens Downloads.
- **M-2 (F-2):** Fresh install (or revoke storage permission) on the
  Poco M3 → start any download → DENY the permission → "Try again" →
  ALLOW. Expect: the download starts (a row appears). Then revoke
  again → start → DENY twice → "Open Settings" → allow in Settings →
  back to the app. Expect: the download starts without tapping
  anything again.
- **M-3 (F-5):** Open a page whose download the ad-blocker blocks
  (e.g. an ad-served file). Expect: a "Download blocked" bar at the
  bottom with the URL + rule + "Allow once"; tapping "Allow once"
  opens the editor; otherwise it vanishes after ~3 s.
- **M-4 (F-3):** On mobile data (warn ON), Downloads → overflow →
  Import links → paste 3 links → Import. Expect: ONE dialog saying
  "These 3 downloads will use your mobile data allowance" → Download.
  Expect: all 3 rows appear (previously only the last did).
- **M-5 (F-4):** On mobile data, download one file from the browser.
  Expect: the warn dialog names the file ("“clip.mp4” will use…").
- **M-6 (F-1):** On a page, tap Downloads, then press system Back.
  Expect: nothing navigates behind the scenes (Back either exits the
  app from Downloads or returns to Downloads from Settings); the page
  is intact when you return to Browser.

## Residual risks / notes for the coordinator

- A storage-held SW capture retained across a long Settings round-trip
  can go stale (the worker's 8 s prepare / drain budget); on grant the
  engine will then fail the row visibly (timeout → Failed with a
  reason) instead of silently losing it. The common path (rationale
  retry, seconds) is fresh.
- `announceDownloadStarted()` is now a misnomer (it resets the filter
  only); left named as-is to avoid churning the sibling lane's
  references — rename in a tidy-up if desired.
- P1-1 (launch on Downloads vs Browser) is a product call for the
  owner, not a lane decision; the one-line change is in the findings.
