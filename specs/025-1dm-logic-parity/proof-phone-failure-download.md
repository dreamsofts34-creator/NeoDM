# Proof — Phone-failure audit: SYMPTOM 3 (downloads never start, not even from a direct link)

- Lane: failure-analysis, Symptom 3 (Beta.6 phone verdict B-3, 2026-12-03 13:52 PKT, Poco M3)
- Date: 2026-12-03
- Scope: `~/workspace/project-neo`, Beta.6 (main head e0e6e84f claimed by the task; the local tree has no `.git` directory, so the head could not be verified)
- Method: failure-first trace of the direct-link path end to end in OUR code, compared against 1DM's decompiled logic (`~/workspace/research_notes/1dm/` — FEATURE_MAP.md §4–§11, §26, REPORT.md, decompiled tree). Clean-room only: no 1DM code, strings, or assets copied.
- Status: **root cause NOT found deterministically from the tree** (see §1). Two real defects were found and fixed (§3), verified green (§4). What is still unverified and the exact phone evidence needed are in §5.

## 1. Verdict: no deterministic single root cause provable from the tree

The direct-link path was traced end to end and every step is code-sound on the happy path, with a fallback or a UI surface at each gate:

| Step | Our code | Result |
|---|---|---|
| Listener | `fulguris-core/.../fulguris/download/FulgurisDownloadListener.kt` — `onDownloadStart` → `doDownloadStart` → `host.onDownloadRequested(...)`; created at WebView construction (`WebPageTab.kt` `createDownloadListener()`); host is the real `FulgurisBrowserHost` | Registered, wired |
| Hand-off | `app/.../neo/FulgurisBrowserHost.kt` `onDownloadRequested` → `hostScope.launch { resolveDownload(request) }` → SW prepare (8.5 s deadline, fail-fast) → ad-block `getDownloadResponse` → `buildDownloadInfo` → `decideSkipEditor` → editor or `directStartDownload` | Sound, **except the hand-off was unguarded outside the ad-block check** — fixed, §3 Fix 1 |
| Editor | `app/.../ui/screens/DownloadEditorDialog.kt` → `state.confirmDownloadEditor` → `EnqueueRequest` → `startCapture`; dialog composed in `NeoDmApp.kt` | Wired |
| Gates in `NeoState.startCapture` | Storage permission (API 29–32 only; launcher wired in `NeoDmApp`); roaming (`shouldBlockRoamingStart`, NeoState.kt:4107 — `isRoaming` is always false, `resolveRoaming` fail-open, dead gate); daily cap (null by default, dead); warn-before-data (`shouldWarnBeforeData`, NeoState.kt:4103 — parks in `pendingWarnCapture`; dialog IS wired in `NeoDmApp.kt` watching `warnDialogPending`) | None blocks the happy path |
| Engine | `NeoViewModel.startCapture` → `DefaultDownloadCommands.add` → `EngineImpl.enqueue` (ready await, DB healthy, URI parse, row QUEUED → PROBING, SW-drain path or `probeWithRetry` up to 5 attempts, 10 s probe timeouts) → `promoteQueue` → `startWorker` (cap coerced ≥1, pressure-gate re-trigger present) | Sound; probe client, `ConnectivityManagerNetworkPolicy`, DoH fallback all real |
| UI surfacing | `DownloadStatus.toDlStatus` maps FAILED/ERROR/CANCELLED → Paused; `errorReason` shows only on the detail screen (`DownloadDetailScreen.kt`) | See P1 finding §2 |

Conclusion: the failure must be phone-state-dependent — a probe failing on the owner's network, an uncaught exception in the previously unguarded hand-off, or a warn/storage park that never resolves on the device. No invented root cause is asserted here.

## 2. Findings

### P0-1 (FIXED) — Download hand-off unguarded outside the ad-block check
- File: `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` — `resolveDownload` (~line 2498), `resolveRefreshCapture` (~line 2709), `onOverlayVideoPlayerDownload` (~line 3005). Guard toasts now at lines 2638, 2834, 3052.
- What our code did: `resolveDownload` ran unguarded outside the ad-block check. Any exception in SW prepare / `isBlockAd` / resource-list restore / DownloadInfo build / skip decision / editor open killed the hand-off silently — no toast, no editor, no row. The user taps a direct link and nothing happens at all, which matches B-3 exactly.
- What 1DM does differently: FEATURE_MAP §9 — 1DM's hand-off toasts on a task exception (`onDownloadStartResolved` / `IDMDownloadListener$3` exception path: close Prepared + toast).
- Fix: wrapped all three functions in try/catch (CancellationException rethrown, closing an un-handed-off drain first). On Exception: close the taken SW drain unless already handed off (`handedOff` flag set immediately before `openEditor` / `directStartDownload` / refresh `onCapture` consume), log via `NeoLog.e`, toast "Could not start download" (refresh: "Could not refresh the download", plus `cancelSession` + `closeTabById` when not handed off so the engine's refresh wait ends).

### P1 (FIXED) — Premature "Download started" toast
- File: `app/src/main/java/com/neodm/ui/model/NeoState.kt` — `announceDownloadStarted()` (~line 3859; see the comment at ~3853).
- What our code did: toasted "Download started" before the async engine enqueue had run, so a probe failure left a Paused row while the user had been told it started.
- What 1DM does differently: no such toast; the list row appearing is the feedback.
- Fix: removed the toast; the function now only resets the filter to All.

### P1 (documented, NOT fixed) — FAILED probe rows look user-paused
- `DownloadStatus.toDlStatus` maps FAILED/ERROR/CANCELLED → Paused in the list, indistinguishable from a user-paused row; `errorReason` surfaces only on the detail screen. 1DM shows a failed state distinctly. Fix (future): distinct failed status in the list + surface `errorReason` inline.

### P1 (documented, NOT fixed) — Probe is synchronous at enqueue, failure is silent
- A probe failure fails the row immediately with no retry episode and no toast (only the row appears). 1DM has no enqueue-time probe gate (service retries). Worst case a failing probe parks the row in PROBING for ~2 min (5 retries, backoff to 60 s cap + 10 s timeouts). Fix (future): retry episode + toast on probe failure, or move the probe out of the enqueue path.

### P2 (documented, NOT fixed)
- `startCapture` displaces a pending warn capture silently (closes its drain, no toast).
- `resolveDownload`'s `openEditor` delay-cancel path can leak a drain (pre-existing).
- Host-gate Retry-After up to 300 s delays enqueue.

### Verified NOT blockers
Roaming gate (fail-open, `isRoaming` always false); warn dialog (wired); storage gate (declared in manifest + launcher wired; API 29–32 only); queue cap (≥1); pressure gate (has re-trigger); engine wiring (real commands / probe / policy); listener registration; editor composition; DoH fallback; probe timeouts (10 s).

## 3. Fixes landed (our own code, clean-room)

1. **P0-1 — guarded hand-off** (`FulgurisBrowserHost.kt`): try/catch around `resolveDownload`, `resolveRefreshCapture`, `onOverlayVideoPlayerDownload`; `handedOff` flag; drain close + `NeoLog.e` + user-facing toast on failure. Added `import kotlinx.coroutines.CancellationException`.
2. **P1 — premature toast removed** (`NeoState.kt` `announceDownloadStarted`): no longer claims "Download started" before the engine runs.

No test was deleted, weakened, or skipped.

## 4. Verification — scoped unit tests, GREEN

Command (fresh daemon with `TMPDIR` inherited so Robolectric natives extract under workspace tmp — see note below):

```
cd ~/workspace/project-neo && source ANDROID_ENV.sh
TMPDIR=/home/hatch/workspace/tmp JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true" \
  ./gradlew :app:testDebugUnitTest \
  --tests "com.dreamsofts.neodm.neo.FulgurisBrowserHandoffTest" \
  --tests "com.neodm.ui.model.NeoStateDownloadEditorTest" \
  -Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp
```

- Log: `specs/025-1dm-logic-parity/logs/phone-failure-download-gate9.log` — **BUILD SUCCESSFUL in 1m 28s, EXIT=0**.
- JUnit XML (parsed with ElementTree, mtime verified fresh, 4 s old at parse time):
  - `TEST-com.dreamsofts.neodm.neo.FulgurisBrowserHandoffTest.xml`: **52 tests, 0 failures, 0 errors** — includes new test `handoff failure outside the ad-block check toasts instead of vanishing (phone-failure audit)` → PASS. It installs a bridge whose scheduler throws, drives `onDownloadRequested`, and asserts no editor target, no engine captures, `toastMessage == "Could not start download"`.
  - `TEST-com.neodm.ui.model.NeoStateDownloadEditorTest.xml`: **38 tests, 0 failures, 0 errors** — includes new test `starting a download does not claim success before the engine runs (phone-failure audit)` → PASS (1 capture, `toastMessage == null`, filter == DlFilter.All).
  - **Total: 90 tests, 0 failures/errors.**

New tests live in:
- `app/src/test/java/com/dreamsofts/neodm/neo/FulgurisBrowserHandoffTest.kt` (`ManualSwScheduler.throwOnSchedule` flag, `FakeSwPlatform(throwOnSchedule)` param, `installSwBridge(..., throwOnSchedule=false)` param)
- `app/src/test/java/com/neodm/ui/model/NeoStateDownloadEditorTest.kt` (`stateWithEngine()` helper, warn off)

### Verification environment notes (for the coordinator — the test environment fought back)
- `/tmp` (512 MB tmpfs) was 100% full during this session (MX Player decompile scratch: `/tmp/mxdex-all` 295 MB + `mxdex*-out` ~100 MB + logs), so Robolectric could not extract its native runtime (`UnsatisfiedLinkError … Failed creating temp file (/tmp/libconscrypt…)`). 52/52 handoff tests failed that way in gates 2–4 — an environment failure, not a code failure. The MX scratch was NOT deleted (another lane's work). Workaround that worked: stop the shared daemon, then run with `TMPDIR=/home/hatch/workspace/tmp` so a fresh daemon inherits it and its test workers extract under workspace tmp.
- Journal-lock contention: several sibling lanes run Gradle concurrently on the shared daemon; an idle daemon holds the `journal-1` lock, so `--no-daemon` builds fail to start while any daemon lives. Remedy used: `./gradlew --stop` (with `ANDROID_ENV.sh` sourced — without it, `--stop` fails to find Java) then run immediately.
- A sibling lane's run (ux-fix-run2, 09:11) ran the same classes and failed on a Robolectric Maven-artifact fetch (`org.robolectric:android-all-instrumented`); a later sibling run (ux-fix-run3) went green. Those are NOT this lane's results; this lane's result is gate9 above.
- A service restart interrupted gate7 mid-test; gate7's log shows the test task started but no fresh XMLs were written. Gate9 is the authoritative run.

## 5. Still unverified — exact phone evidence needed

The P0-1 fix removes the silent-drop path, but the phone failure itself has not been reproduced locally. On the next Beta build, the owner should:

1. **Tap a direct download link** (the B-3 repro). Expected now: either the editor opens, or the list shows the row, or a toast "Could not start download" appears. If still NOTHING happens, the failure is outside the hand-off and the logs below decide it.
2. **Export Debug logs** (Settings → Debug logs → save as .txt) and send the file. Lines to look for:
   - `Download hand-off` / `Download hand-off failed` / `Could not start download` — proves whether the guard fired.
   - Probe/FAILED lines for the row, and the row's detail-screen `errorReason` — proves whether the engine accepted the request and the probe failed.
3. **Check on the phone**: Settings → network state (mobile data vs Wi-Fi, roaming on/off); storage permission state for NeoDM (Poco M3 is API 29/30, so the API 29–32 storage gate applies); whether the warn-before-data dialog ever appears (Settings → warn-before-data state) and what happens on confirm/cancel.
4. **Manual checks for the P1 toast fix**: start a download from the editor — no "Download started" toast should appear before the row shows in the list.

If the guard toast DOES appear on the phone, the next step is to capture the `NeoLog.e` exception that the guard logs (it names the exact failing step: SW prepare, ad-block check, resource-list restore, or DownloadInfo build).
