# Sim Run 5 — Buglist & Diagnosis

- **Run:** GitHub run 47463707745, head `07296d78` (sim run 4 fix batch), workflow `emulator-sim.yml`, cap 70 min.
- **Dispatched:** 2026-12-05 06:48 PKT. **Completed FAILURE 2026-12-05 07:24:33 PKT** (~36 min).
- **Artifact:** id 15909328499, unzipped to `~/workspace/e2e-sim-run5/` (logcat slices, `maestro/*.console.log`, `results.txt`, `webview-version.txt`, screenshots).
- **Result: stage1 PASS, 5/15 PASS (S06, S08, S11, S13, S14), 10/15 FAIL. ZERO crashes** — `FATAL EXCEPTION` = 0 in all 16 slices + stage1 + cumulative `logcat.txt` (verified by all three lanes).
- **Emulator WebView:** 74.0.3729.185 (Chrome 74) — standing caveat for sniffer flows, not a cause here.
- **Diagnosis:** Emulator Testing coordinator, 3 lanes (A: S01–S05, B: S07/S09/S10, C: S12/S15 + cross-cutting). Lane notes: `~/workspace/simrun5-diag-laneA.md`, `~/workspace/simrun5-diag-laneB.md`, `~/workspace/simrun5-diag-laneC.md`.
- **Progress vs run 4:** run 4 had only S13 passing; run 5 has 5 passing. The run-4 placeholder regression is FIXED — S06/S08/S11/S14 pass again. The 10 failures are **7 distinct root causes**, not 10 separate bugs (see table).

## Result table

| Flow | Result | Failing assertion |
|---|---|---|
| stage1 | PASS | — |
| S01 segmented pause/resume | FAIL | `"Paused" is visible` |
| S02 concurrent downloads | FAIL | `"Paused" is visible` |
| S03 pause-kill-relaunch-resume | FAIL | `"Paused" is visible` |
| S04 cancel-readd-duplicate-retry | FAIL | `"100Mb.dat" is visible` (re-add leg) |
| S05 queue-scheduler-live | FAIL | `"100Mb.dat" is visible` (100 Mb start) |
| S06 tab churn alive | PASS | — |
| S07 search-navigate-immediately | FAIL | `"Search or type a URL" is visible` (beat 2) |
| S08 background-kill-during-load | PASS | — |
| S09 many-tabs-back-forward | FAIL | `"Example Domain" is visible` (after menu Forward) |
| S10 sniffer-grabber-hard | FAIL | `"^Start$" is not visible` (editor-close check) |
| S11 bookmarks-history-hard | PASS | — |
| S12 settings-hard | FAIL | `"TRACKER LIST" is visible` (seq 139, only failure in 140 commands) |
| S13 queues-scheduler-hard | PASS | — |
| S14 storage-downloads-manage-hard | PASS | — |
| S15 help-diagnostics-return-later | FAIL | `"Search DuckDuckGo or type URL" is visible` (2nd post-relaunch assert, seq 112, only failure in 113 commands) |

## Classification counts

- **App bugs: 3 root causes, 5 flows** — (1) `EngineImpl.pause()` join hang (S01/S02/S03); (2) 320 px omnibox pill collapse (S07); (3) run-3 `goForward` NTP-restore never fires on-device (S09).
- **Flow defects: 3 root causes, 3 flows** — S10 (debug-nav-row selector collision), S12 (below-fold assert, no scroll), S15 (BACK exits app from root tab).
- **Infra: 1 root cause, 2 flows** — OVH stalls fresh navigations after the run's 429 history (S04/S05).
- **Phone bugs:** (A) crash — NOT reproduced for the 5th consecutive sim run (0 crashes); the tab-load stress that could reproduce it (S07 beats 2–3 mid-load) still never executed past beat 2. (B) pause-resume — still UNPROVEN, not disproven: the pause itself failed first in S01/S02/S03, so resume was never reached.

## The headline: the Pause tap lands, the engine never answers

The run-3 Pause hoist is PROVEN working on-device. S01 logcat:

```
12-05 01:57:22.082  I NeoDM/download: Added: 100Mb.dat (DAT)
12-05 01:57:22.474  I NeoDM/download: Started: 100Mb.dat
12-05 01:57:25.407  D NeoDM/download: 100Mb.dat: 25%
12-05 01:57:33.237  I NeoDM/download: Toggle download id=1 status=Running   (NeoState.kt:3940)
12-05 01:57:33.238  I NeoDM/download: Pause requested id=1                  (NeoViewModel.kt:208)
```

After 01:57:33.238 the app process logs **nothing at all** through slice end 01:57:53 — no error, no `Stopped: … now Paused` transition, no further % milestone, no completion. Failure screenshot: row still RUNNING, `45 MB / 105 MB`, Pause button still shown. S03 has the identical pair at 02:00:46.120, same silence after. The break is now BELOW the ViewModel. Rendering is exonerated: a paused row renders exactly `"Paused"` (`DownloadsScreen.kt:395`), and the status mapping is correct (`NeoViewModel.kt:517-520`).

---

## S01 / S02 / S03 — APP BUG: `EngineImpl.pause()` blocks forever joining a supervisor that can never return

**Failing assertion (all three):** `assertVisible: "Paused"` after the row Pause tap (S01, S03) / after `More` → `Pause all` (S02).

### Root cause

`EngineImpl.pause` (`EngineImpl.kt:2550-2599`) sets `pauseRequested`, cancels the live calls, then does an **unbounded** `handle.job?.join()` (`:2594`). `handle.job` is the supervisor (`:2894`); `join()` only returns when `runWorker` returns, and `runWorker` → `runParallel` waits in a `coroutineScope` for **all** child segment workers (`:3959` channel, `:4246` receive). A segment worker can sit in exactly one non-cancellable spot with no live call to cancel: inside `HttpTransport.execute()` (`HttpTransport.kt:69-72`, blocking `call.execute()` inside `suspend fun openRange`). Coroutine cancellation cannot interrupt a blocked thread; only `Call.cancel()` can — but the call is only assigned **after** `open()` returns (`EngineImpl.kt:4675-4676`: `connection = opened; segHandle.currentCall.set(opened)`). The stall watchdog is created before `open()` but its `onStall` calls `connection?.cancel()` while `connection` is still `null` — a no-op during a header stall (`:4627`). And the download client has `readTimeout = 0` (`DownloadHttpClient.kt:50-51`) — waiting for response headers is unbounded (connect timeout 10 s bounds TCP/TLS only).

Why the worker was in `open()` at tap time — the Retry-After timing alignment (measured, not guessed):

- OVH 429s carry `Retry-After: 10`; segments back off / host-gate until ~01:57:32.9–33.1 (429s at 01:57:22.875/23.112). The pause tap lands at **01:57:33.237** — ~0.1–0.3 s after the bind expires, i.e. workers had just re-entered blocking `open()` when `pause()` ran. S03 is the same: 429s at 02:00:35.363/35.591 → bind until ~02:00:45.4–45.6 → tap at **02:00:46.120**.
- `pause()` then sets the flag, `cancelSegmentCalls` finds no live call, `job.cancel()` cannot interrupt the blocked `execute()`, `coroutineScope` waits, `join()` never returns, `finalizePause` (`:7776`) never runs, the row stays RUNNING.

**What rules out the alternatives (S01):** rendering mismatch — ruled out (`DownloadsScreen.kt:395`); tap never landed — ruled out (both probe lines); `pause()` threw — ruled out (no `Could not pause download 1` error; `NeoViewModel.kt:213-215` logs failures); `pause()` no-op'd on a wrong status — inconsistent (a no-op leaves a live worker that would keep transferring to 50%/75%/Completed; none appear). A stalled body *read* self-heals (`currentCall` IS set during reads, so cancel works and the 20 s watchdog cancels it) — only the pre-`open`-return window has no cancellation at all.

**S02 (same mechanism via pause-all):** both small files Done; 100 Mb stuck Running at 79 MB. `pauseAll` (`NeoState.kt:3989` → `NeoViewModel.pauseAll :418-426` → `QuickAccessActions.pauseAll :37-40`) calls the same `DownloadCommands.pause` → `EngineImpl.pause` → same unbounded `join()`. No probe lines exist **by design** — the pause-all path emits no NeoLog line at all, so the tap time is ESTIMATED (~01:59:50–58 from Maestro step cadence) and the hang is invisible in logcat. Last 429 at 01:59:45.029 binds the host until ~01:59:55; the outcome (row still Running at 79 MB, zero transitions, zero errors) matches no other path.

**S03:** identical to S01 (probe pair 02:00:46.120, row still Running at 49 MB). The kill/relaunch/resume half never ran — resume-after-kill is **untested** in run 5.

**Control case (S04, proves the distinction):** in S04 the first download was cancelled at 75% while actively transferring — `Remove confirmed id=1` → flow continued past the row-deletion assert, so `pause()` returned promptly there. Pause hangs ONLY when workers are stalled in `open()`, not when they are transferring.

**UNPROVEN:** the exact stuck suspension point (blocking `open()` vs another non-cancellable spot) is INFERRED from code + timing + elimination — no per-segment "opening range" log line exists to observe it directly.

### Fix (S01/S02/S03)

1. **P0 — bound `pause()`'s join** (`EngineImpl.kt:2592-2598`): wrap `handle.job?.join()` in a timeout (e.g. `withTimeout(10_000)`); on timeout, force-finalize the pause (`finalizePause` under `NonCancellable`, `:7776`) and log `Pause join timed out id=…`. A pause must never hang the UI call chain. Also add a `NeoLog` line when `pause()` starts joining, so a future hang is timestamped.
2. **P0 — make `open()` cancellable:** register the OkHttp `Call` in `segHandle.currentCall` / a per-attempt handle **before** `execute()` returns (`HttpTransport.kt:69-72`), so `cancelSegmentCalls` (`EngineImpl.kt:5879`) can interrupt a header stall; or give the download client a `callTimeout` (headers wait is currently unbounded, `DownloadHttpClient.kt:51`).
3. **P1 — watchdog gap:** once the call handle exists pre-`open`, the watchdog's `onStall` (`EngineImpl.kt:4627-4633`) must cancel that handle too (currently a no-op while `connection == null`).
4. **P1 — diagnostics:** add probe logging to the bulk path — `NeoViewModel.pauseAll` (`:418`) and `QuickAccessActions.pauseAll` (`:37`) should log `Pause-all requested ids=[…]` and per-id results, mirroring the `NeoViewModel.pause` probe (`:208`). S02 was blind without it.
5. **P2 — stagger re-opens:** after a host bind expires, N segments re-open at once into a rate-limited host; jitter/stagger the post-bind re-open so the tap-race window (bind expiry ± ~1 s) is not a thundering herd.

---

## S04 / S05 — INFRA: OVH stalls the navigation fetch (no app bug) + app diagnostics gap

**Failing assertion (both):** `assertVisible: "100Mb.dat"` — S04 at the **re-add** leg, S05 at the **Download 3 (100 Mb) start**. S05 never reached its Pause step (zero probe lines — the flow died before the Pause step, not because the tap missed).

### Evidence (identical signature in both)

S04 re-add (tab 2, 02:02:06.253–02:02:06.467), S05 tab 3 (02:04:58.278–02:04:58.486): `load-started` → `loadUrl: https://proof.ovh.net/files/100Mb.dat` → `shouldInterceptRequest - Main frame` → `view-registered` → `onProgressChanged: 10` → `onLoadResource - Main frame` → **nothing for 60+ s** (slice end). No `Server sent octet-stream`, no `Downloading:` (`FulgurisDownloadListener.kt:163`), no hand-off, no `Added:`, no `onProgressChanged: 100`, no error. Failure screenshots: browser on `https://proof.o…`, blank white page, no editor.

### Root cause

The navigation GET stalls waiting for response headers for 60+ s. The same URL fetched cleanly minutes earlier in the same session (S04 first download enqueued 02:01:33, completed its cancel leg; S05's two pdf.pdf downloads completed normally), after which the engine's segment requests were 429'd (true OVH 429s: S01=2, S02=3, S03=2, S04=3 — see cross-cutting). The emulator IP had by then made dozens of OVH range requests across S01–S04; OVH's nginx rate-limit (`429 Slow down`, `Retry-After: 10`) evidently escalates to tarpitting new connections rather than answering them. **Server-side mechanism is INFERRED** (no server log exists) — but it is the only explanation consistent with two independent identical stalls, working navigations minutes earlier, and the 429 history. App code is not in the stall path (pass-through fetch), so this leg is **not an app bug**.

**Ruled out:** enqueue/editor logic (first S04 download enqueued + editor opened fine); battery dialog (failure is the browser editor wait, before any Downloads navigation); duplicate/URL-dedupe (stall is *before* MIME sniffing — no `Server sent octet-stream`); sniffer pipeline (`.dat` is not in `MediaUrlClassifier.DOWNLOADABLE_EXTENSIONS`, so no intercept-layer difference exists between the working and stalled navigations).

**App-side gap (secondary):** the browser has **no navigation-stall diagnostics** — no log of response status, no timeout, no `onReceivedHttpError` line. Maestro burns the full 60 s wait blind.

**Untested because of these failures:** S04 duplicate/retry legs, S05 queue/scheduler assertions — no conclusions drawn.

### Fix (S04/S05)

1. **P1 — suite-side:** don't re-add the same OVH URL back-to-back after 429s in one run — wait out the throttle, use a different host/file for the re-add leg, or retry the navigation once after a stall before failing (`.maestro-sim/S04-*.yaml`, `.maestro-sim/S05-*.yaml`).
2. **P1 — app diagnostics:** log navigation response outcomes in `WebPageClient` (status / stall): emit a NeoLog line if a main-frame load sits at `onProgressChanged < 100` with no resource/error for N seconds, and log `onReceivedHttpError`/`onReceivedError` if they fire (`fulguris-core/…/WebPageClient.kt:462` area).
3. No change to cancel/re-add logic — it worked (cancel completed, row deleted, re-add navigation issued correctly). S05 is covered by the S01 engine fix (its Pause step is the same row-tap path).

---

## S07 — APP BUG: the known 320 px pill collapse (placeholder logic exonerated)

**Failing assertion:** `assertVisible: "Search or type a URL"` — **beat 2** (the first assert after example.com loads). Beat 1 passed; beat 3 never ran.

### Evidence

- example.com loaded fine (`page-finished tab=1 url=example.com` 02:08:09.978). Beat 2's tap + double erase both executed fully (erase 64 DELs at 02:08:14.065 and 02:08:16.458). The field **was empty** — the failure screenshot shows the suggestions dropdown open with blank-query history rows (history rows render only when `field.text.isBlank()`, `OmniboxBar.kt`).
- But the pill contains **only the lock + green shield icons — zero text glyphs**. Pixel measurement of `screenshot-after-S07-….png` (320×640): pill spans x=98–225 (127 px); the only dark runs inside are x=127–140 (lock) and x=182–197 (shield). No placeholder text anywhere in the pill.

### Root cause

Layout budget on the 320 dp emulator, `BrowserScreen.kt:261-310` (`BrowserToolbar`): Row padding 6 dp ×2, spacedBy 2 dp; Home 44 dp, Back 44 dp (shown iff `isPage && state.canGoBack`, `:284`), TabCount 40 dp, Menu 44 dp, omnibox `weight(1f)`. With Back present: 320 − 12 − 44 − 44 − 40 − 44 − 10 = **126 dp for the omnibox** — measured pill 127 px, exact match. Inside the pill (`OmniboxBar.kt`, start padding 14 dp / end 8 dp, spacedBy 12 dp): lock 44 dp + shield 44 dp (shown iff `currentPageBlockedCount > 0`) leave 126 − 22 − 44 − 12 − 44 − 12 = **−8 dp → the `BasicTextField` measures ~0 px wide**. The placeholder `Text` (`OmniboxBar.kt:424-431`, emitted iff `field.text.isBlank()`) has nowhere to render and no accessibility node Maestro can see.

Why beat 1 passed and beat 2 failed: after the first navigation (Google search) the WebView has one history entry → `canGoBack=false` → no Back button → pill ≈172 dp → field ≈38 dp → placeholder renders. After example.com loads (second entry) → `canGoBack=true` → Back appears → pill collapses to 126 dp → field 0 px. Confirmed by the other flows: the identical placeholder assert PASSED in S08 (`:170`, first navigation, no Back), S09 (`:341`, single-entry tab) and S10 (`:246`, single-entry tab) — all in run 5. The placeholder logic (`decorationBox`, `isBlank()`) is correct; the run-3 `isEmpty()`→`isBlank()` fix addressed a hypothesised whitespace residue, not this cause.

This is the **already-recorded open defect** from the run-3 proof doc: `OmniboxLayoutTest.kt` ("placeholder returns after tap then double erase") documents it and deliberately sets `blockedCount` to 0 (no shield) so the test does not hit the collapse. Run 5 hit it because example.com shows the shield (blocked content) on top of the Back button. A real user on a 320 dp phone also cannot see the URL or what they type in this state — this is not a flow artifact.

### Fix (S07)

1. **P0 — reclaim omnibox width** in `BrowserScreen.kt:261-310` / `OmniboxBar.kt` pill Row so the field can never measure 0 px: shrink the in-pill lock/shield `IconBtn`s (44 dp → ~32 dp) on the page variant, and/or move the shield out of the pill (e.g. into the toolbar as a separate indicator), and/or drop the Home button from the page toolbar on narrow widths (or reduce toolbar `IconBtn`s to 36 dp). Any of these must leave the field ≥ ~48 dp with Back + lock + shield all present on 320 dp.
2. **Regression test:** extend `OmniboxLayoutTest.kt` (`placeholder returns after tap then double erase to empty`) to the collapse configuration — `canGoBack = true` **and** `currentPageBlockedCount > 0` at 320 px effective width — asserting `onNodeWithText("Search or type a URL").assertIsDisplayed()` after the double erase. The current test's own comment admits it excludes exactly this configuration.
3. No flow change. Do NOT "fix" by deleting the assert — it is the only thing catching the collapse.

---

## S09 — APP BUG: run-3 `goForward` NTP-restore never fires on-device

**Failing assertion:** `assertVisible: "Example Domain"` after menu Forward from the NTP. Flow ran 155 s.

### Evidence

All five tabs loaded (example.com 02:10:05, wikipedia.org 02:10:20, example.org 02:10:34, github.com 02:10:49, example.net 02:11:02); non-monotonic switching 1→4→2→5→1 all landed. Back/forward chain: tab 1 → wikipedia.org (finished 02:11:46.560); system Back 1 → example.com (`page-started 02:11:48.385`, finished 02:11:48.442 — **Back 1 worked**). Back 2 dropped to the NTP (the NTP assert passed — otherwise the failure would name it). Then menu Forward stepped to **wikipedia.org** (`page-started tab=1 url=www.wikipedia.org 02:11:54.685`, finished 02:11:54.943) instead of restoring example.com; the 30 s wait for "Example Domain" expired on a Wikipedia page. Final screenshot: wikipedia.org, tab count still 5 — the close-middle section never ran. No `tab-changed … url=home` (NTP drop) ever logged, and no example.com forward ever happened.

### Root cause

`goForward()` (`NeoState.kt:2860-2870`, sim-run-3 S09 fix) handles exactly this: when `pageUrl == null` it reads `bridge.backForwardEntries()` and, if `index == 0`, restores `entries[0].url` (example.com) instead of stepping forward to wikipedia.org. But the restore branch never ran — the menu Forward did a raw `goForwardCurrent()` → `tab.goForward()` → wikipedia.org.

Why: `backForwardEntries()` (`app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt:3858-3867`) reads `currentView?.copyBackForwardList()` and returns `emptyList to -1` when `currentView` is null. And `currentView` is null precisely when the NTP is showing: dropping to the NTP removes the page from composition, whose `AndroidView.onRelease` calls `host.unregisterView(view, tabId)` (`FulgurisBrowserPage.kt:159`), which sets `currentView = null` (`FulgurisBrowserHost.kt:4270-4271`). Corroborating: no `view-registered` line between the NTP drop (~02:11:49–50) and `view-registered tab=1 url=www.wikipedia.org 02:11:54.700` (re-registration after the forward). So at menu-Forward time `index == -1 ≠ 0`, the guard fails, and the code falls through to the raw forward — skipping example.com, exactly the bug the run-3 fix was written to prevent.

The unit test `NeoStateBrowserTest.kt` (`forward from the NTP restores the first entry, then steps forward (sim run 3 S09)`) passes because its `FakeBridge` always returns the fake entry list — it never models `currentView == null` on the NTP. The fix is correct at the `NeoState` level; its bridge dependency is broken on-device in the one state where it matters. This is a different failure mode from the one the YAML header anticipated (forward state reset → disabled menu Forward): forward state was intact (`canGoForward` stayed true, `goForwardCurrent()` worked); the restore branch silently did not fire.

### Fix (S09)

1. **P0 — make `backForwardEntries()` independent of the hosted view** (`app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt:3858-3867`): resolve the WebView from the current tab instead of `currentView`, e.g. `val view = currentTab()?.webView ?: currentView ?: return emptyList<NavHistoryEntry>() to -1` (`currentTab()` exists at `:4157`; `tab?.webView` is already used elsewhere in the host). The tab owns its WebView across the NTP drop; only the `AndroidView` hosting is released, so the history list stays readable.
2. **Test:** extend `NeoStateBrowserTest.kt` so the fake bridge returns `emptyList to -1` while "on the NTP" (modelling `currentView == null`) — the current test cannot catch this because the fake always answers. Better still, add a host-level check that `backForwardEntries()` still returns the tab's list after `unregisterView`. Re-run S09 (and the `forward from the NTP…` unit test) after the fix.
3. No flow change.

---

## S10 — FLOW DEFECT: `tapOn "^Download$"` hit the DEBUG nav row, not the Grabber row

**Failing assertion:** `assertNotVisible: "^Start$"` — i.e. a "Start" button IS visible when the flow expects it hidden.

### Evidence

Sniffer capture and all Grabber search rounds worked: w3schools loaded, `sniffer: intercept https://www.w3schools.com/html/mov_bbb.mp4 … record=true`, `captured=true` (02:13:24.514); search "mov_bbb" → clear → no-match "zzzz_no_such_file" → clear → re-search "mov_bbb" all executed (02:13:39–02:13:50). The download-from-Grabber step was **never exercised**: no editor, no enqueue, no `mov_bbb.mp4` in Downloads; Part 3 (direct sintel trailer) never ran.

The YAML step (`.maestro-sim/S10-sniffer-grabber-hard.yaml`, "Download from the row") is `tapOn: {text: "^Download$"}` with the comment *"the row's Download button (first "^Download$" match — the multi-link bar is hidden with nothing selected)"*. That assumption is wrong in DEBUG builds. The screenshot taken immediately before the tap (`maestro/2026-12-05_021229/…/takeScreenshot/S10-grabber-search.png`) shows **two** bare-"Download" nodes at once:

1. The red debug row at the very top — `Debug: Download Health Self heal` — whose `Download` is a clickable `Text` navigating to the `"download"` route (`MainActivity.kt:1685-1715`, `DebugNavRow`; route registered at `:1532` as `DebugDownloadScreen`).
2. The Grabber row's `Download` button (`GrabberScreen.kt:498-499`, `OutlinedButton { Text("Download") }`).

`DebugNavRow` lives in the Downloads-route `Column` **above** `NeoDmApp` (`MainActivity.kt:1168-1178`), and the Grabber is composed inside `NeoDmApp` (`NeoDmApp.kt:264`), so the debug row sorts **first** in the accessibility hierarchy. Maestro tapped it → navigated to the debug `"download"` route. Then `extendedWaitUntil visible "^Start$"` passed immediately (the debug screen has its own `Start`, `DebugDownloadScreen.kt:152`), `tapOn "^Start$"` hit the debug Start (a no-op — URL field empty, button greyed), and `extendedWaitUntil notVisible "^Start$"` (15 s) timed out because the debug screen's Start is a permanent control that never disappears. The failure screenshot shows the Debug download screen ("Phase 2.1 — segmented parallel downloads", empty File URL, greyed Start/Pause/Resume). The multi-link bar is not involved: with nothing selected it is hidden, and its button reads `"Download ${selected.size} links"` (`GrabberScreen.kt:342`), which would not match `^Download$` anyway.

### Fix (S10)

1. **Flow:** disambiguate the row-Download tap in `.maestro-sim/S10-sniffer-grabber-hard.yaml` (the `tapOn: {text: "^Download$"}` step after `takeScreenshot: S10-grabber-search`): tap the second match (debug row's `Download` is index 0, the first Grabber row's is index 1 — the `"mov_bbb"` filter is applied, so 1–2 rows match; index 1 is a row button in either case):
   ```yaml
   - tapOn:
       text: "^Download$"
       index: 1
   ```
   and add a guard right after the tap proving the editor (not the debug screen) opened, e.g. `assertNotVisible: "Debug download"` before the existing `extendedWaitUntil visible "^Start$"`.
2. Optional hardening (app, low priority): give the Grabber row's Download button a stable selector (contentDescription/testTag) so flows never depend on bare-text ordering again. Not required for the fix.
3. Re-run S10 after the flow fix; expect it to reach the editor, enqueue `mov_bbb.mp4`, and continue to Part 3. Grabber-download + Part 3 remain **unproven** in run 5.

---

## S12 — FLOW DEFECT: `TRACKER LIST` below the fold, no scroll before the assert

**Failing assertion:** `assertVisible: "TRACKER LIST"` (YAML `:444`, Maestro seq 139 — the **only** failure in 140 commands, 16,909 ms — Maestro retried the full assert window).

### Evidence

The flow reached the Ad-blocker screen and deep into it: `FILTER LISTS`, `MANUAL RULES`, `.*Add a rule.*`, `HIDE ELEMENT` all asserted visible (seqs 134–138 COMPLETED). The failure-step hierarchy contains **0 occurrences** of `TRACKER LIST`; the failure screenshot shows the viewport ending mid-`HIDE ELEMENT` at y=640 (filter-list rows at top, `MANUAL RULES` + Add-a-rule mid-screen, `HIDE ELEMENT` + Site field at the bottom). The section exists unconditionally in code — `AdBlockerSettingsScreen.kt:178`: `SectionTitle("TRACKER LIST")` (no conditional gate).

### Root cause

The assert block (YAML `:440-445`) assumes that after `scrollUntilVisible: "MANUAL RULES"` with `centerElement: true`, five items — `MANUAL RULES`, `Add a rule`, `HIDE ELEMENT`, `TRACKER LIST`, `WHITELIST` — are all visible in one 320×640 viewport. They are not: each section's `Group` (textfield + Add row) is ~200 px tall, so centering `MANUAL RULES` leaves `TRACKER LIST` (and `WHITELIST`) below y=640, uncomposed (LazyColumn only composes visible items) and therefore unassertable. Same defect class as the sim-run-4 `MANUAL RULES` failure, whose scroll fix was never extended to this assert block.

### Fix (S12)

In `.maestro-sim/S12-settings-hard.yaml`, insert a scroll before each below-fold assert (the flow's own established pattern, `:434-438`), replacing `:443-445`:

```yaml
- assertVisible: "HIDE ELEMENT"
- scrollUntilVisible:
    element: "TRACKER LIST"
    direction: DOWN
    timeout: 30000
    centerElement: true
- waitForAnimationToEnd
- assertVisible: "TRACKER LIST"
- scrollUntilVisible:
    element: "WHITELIST"
    direction: DOWN
    timeout: 30000
    centerElement: true
- waitForAnimationToEnd
- assertVisible: "WHITELIST"
```

The existing next step already scrolls to `EasyList` (DOWN), so the added scrolls do not disturb the rest of the flow. **Unproven, not failed:** everything after seq 139 (licence dialog, BROWSER/APPEARANCE/RELIABILITY/ADVANCED sections, persistence round-trip) never ran.

---

## S15 — FLOW DEFECT: BACK from the Downloads root tab exits the app; engine string is correct

**Failing assertion:** `assertVisible: "Search DuckDuckGo or type URL"` — the **second** post-relaunch assert (YAML `:462`, Maestro seq 112 — the **only** failure in 113 commands).

### Evidence — the persistence proofs all passed first

| Step | Proves | Result |
|---|---|---|
| 6–7 | Pre-kill `pdf.pdf` present (S14 fixture) | COMPLETED |
| 20–21 | Self-fixture `example.com` loads | COMPLETED (`load-started tab=3 url=example.com` 02:22:50.736) |
| 23–31 | Bookmark created, asserted in Bookmarks | COMPLETED |
| 41–47 | Search engine switched to DuckDuckGo pre-kill | COMPLETED |
| 68–74 | Diagnostics entries `MODULE_START`, `DOCTOR_HEALTH_CHECK` | COMPLETED |
| 91 | Debug-logs export toast `.*Saved to Downloads/.*` | COMPLETED |
| 94 | `stopApp` kill | COMPLETED (02:23:42.628 force-stop) |
| — | Relaunch + restored tab | `page-finished tab=3 url=example.com` 02:23:46.017 |
| 100–104 | Fresh tab shows `Search DuckDuckGo or type URL` | **COMPLETED at 02:23:53 — the engine switch survived the kill** |
| 106–109 | Post-kill Downloads still shows `pdf.pdf` `Done` | COMPLETED at 02:23:55 |

Then seq 110 (`pressKey BACK`, 02:23:55) COMPLETED, seq 111 COMPLETED, seq 112 (assert, 02:23:57) FAILED. The failure-step hierarchy contains **zero NeoDM nodes** — only launcher nodes (`Saturday, Dec 5`, `53°F`, `Messages`, `Chrome`). The failure screenshot is the **Android launcher home screen**. No NeoDM activity and no crash after the BACK press.

### Root cause

The flow's comment at YAML `~456` says `# Back through the screens to the Browser home.` — it assumes `pressKey: back` from the Downloads tab navigates back to the Browser tab. It does not: **Downloads is a bottom-nav root destination, so BACK there exits the app to the launcher** (standard Android back behaviour on a root destination). The flow then asserted an in-app placeholder while the app was no longer foreground.

The engine string itself is **not** the problem: default engine is Google (`NeoState.kt:1158`, `searchEngineId = "google"`; `searchEngineName()` `:1159-1160`), placeholder is `"Search ${state.searchEngineName()} or type URL"` (`OmniboxBar.kt:426`) — so after the pre-kill switch to DuckDuckGo, `Search DuckDuckGo or type URL` is exactly right, and seq 104 **proved it did** post-relaunch. S15 is **not** collateral of S14: S14 passed and its `pdf.pdf` fixture was proven present both pre-kill and post-kill; the self-fixture bookmark was created by S15 itself (run-3 fix) and proven pre-kill.

### Fix (S15)

In `.maestro-sim/S15-help-diagnostics-return-later.yaml`, replace `:456-462` (the `# Back through the screens…` block) with an explicit bottom-nav tap — the flow's own proven pattern:

```yaml
# Return to the Browser tab via the bottom nav — pressKey: back from
# the Downloads root tab exits the app to the launcher (sim run 5).
- tapOn:
    text: "^Browser$"
- waitForAnimationToEnd
- extendedWaitUntil:
    visible: "Search DuckDuckGo or type URL"
    timeout: 30000
- assertVisible: "Search DuckDuckGo or type URL"
```

Optional app-side hardening (NOT required, not a bug per spec — flag for the parent to decide): intercept BACK on a non-Browser bottom tab to return to the Browser tab first instead of exiting.

**Unproven, not failed:** post-kill bookmark survival, Settings engine-value assert, Google restore + final placeholder assert — everything after seq 112 never ran. The bookmark fixture was proven created pre-kill and the kill preserved the download + engine setting, so survival is likely but formally unproven.

---

## Cross-cutting audit

- **FATAL EXCEPTION = 0** in all 16 slices + stage1 + cumulative `logcat.txt`. Zero crashes, verified.
- **Probe lines ("Toggle download" / "Pause requested"):** only S01 (01:57:33.237/.238) and S03 (02:00:46.120). S02/S04–S15, stage1: none (S02's pause-all path has no logging by design — see S01/S02 fix item 4).
- **OVH 429 audit — raw `grep -c "429"` is misleading.** False positives: Maestro node hashes (`AccessibilityNodeInfo@2429e`), SELinux audit IDs (`audit(0.0:429)`), timestamps (`02:03:19.429`). True OVH rate-limit lines (`NeoDM/transfer: host=proof.ovh.net status=429 … retry-after=10`, body `429 Slow down`): **S01=2, S02=3, S03=2, S04=3, S05–S15=0 — 10 total** in cumulative logcat. S12/S14/S15's big raw counts (86/486/712) are Maestro hierarchy-dump noise, unrelated to their failures.
- **WebView:** 74.0.3729.185 (Chrome 74). Logcat notes document-start scripts and SW bridge unsupported — standing caveat for sniffer flows, not a cause here.

## §Fix — consolidated fix list for the next batch

| # | Item | File + line | Priority | Fixes |
|---|---|---|---|---|
| 1 | Bound `pause()`'s `join()` with a timeout; force-finalize pause on timeout + log it | `core-engine/…/EngineImpl.kt:2592-2598` (join), `:7776` (`finalizePause`) | P0 | S01/S02/S03 |
| 2 | Make `open()` cancellable: register the OkHttp `Call` before `execute()` returns, or add a `callTimeout` (headers wait currently unbounded) | `core-engine/…/HttpTransport.kt:69-72`, `core-network/…/DownloadHttpClient.kt:50-51` | P0 | S01/S02/S03 |
| 3 | Watchdog must be able to cancel an in-flight `open()` (no-op while `connection == null`) | `core-engine/…/EngineImpl.kt:4627-4633` | P1 | S01/S02/S03 |
| 4 | Probe logging on the pause-all path | `app/…/NeoViewModel.kt:418`, `app/…/QuickAccessActions.kt:37` | P1 | S02 diagnostics |
| 5 | `pause()` join-start log line (timestamp a future hang) | `core-engine/…/EngineImpl.kt:2550` | P2 | diagnostics |
| 6 | Reclaim omnibox width so the field can never measure 0 px (shrink in-pill lock/shield, move shield out of the pill, and/or drop Home on narrow widths); field ≥ ~48 dp with Back + lock + shield on 320 dp | `app/…/BrowserScreen.kt:261-310`, `app/…/OmniboxBar.kt` | P0 | S07 |
| 7 | Regression test: `OmniboxLayoutTest` S07 test at the collapse configuration (`canGoBack=true` AND `currentPageBlockedCount>0`, 320 px effective) | `app/src/test/…/OmniboxLayoutTest.kt` | P0 | S07 |
| 8 | `backForwardEntries()` independent of the hosted view — read history from `currentTab()?.webView` | `app/…/neo/FulgurisBrowserHost.kt:3858-3867` | P0 | S09 |
| 9 | Test: fake bridge returns `emptyList to -1` on the NTP (model `currentView == null`); ideally a host-level check after `unregisterView` | `…/NeoStateBrowserTest.kt` (forward-from-NTP test) | P0 | S09 |
| 10 | S10 flow: tap `^Download$` index 1 + guard `assertNotVisible: "Debug download"` after the tap | `.maestro-sim/S10-sniffer-grabber-hard.yaml` | P1 | S10 |
| 11 | S12 flow: `scrollUntilVisible` (DOWN, `centerElement: true`) for `TRACKER LIST` before its assert and for `WHITELIST` before its assert | `.maestro-sim/S12-settings-hard.yaml:443-445` | P1 | S12 |
| 12 | S15 flow: replace `pressKey: back` with `tapOn: "^Browser$"` before the placeholder assert | `.maestro-sim/S15-help-diagnostics-return-later.yaml:456-462` | P1 | S15 |
| 13 | Log browser navigation stalls (main-frame progress stuck / no response; `onReceivedHttpError`/`onReceivedError`) | `fulguris-core/…/WebPageClient.kt:462` area | P1 | S04/S05 diagnostics |
| 14 | Suite-side: stop hammering one OVH URL across flows; retry a stalled navigation once / alternate host for re-add legs | `.maestro-sim/S04-*.yaml`, `.maestro-sim/S05-*.yaml` | P1 | S04/S05 infra |
| 15 | (Carried, not from run 5) Stall-ladder LINK_REFRESH has no timeout — worker can suspend forever awaiting a capture | `StallLadder.kt:104-110`, `LinkRefreshFlow.kt:81-93` | P1 | named in run-3 doc |

## Why the count moves slowly (pattern note for the parent)

The 10 failures are 7 root causes, and the batch rule is already "fix ALL known failures in one batch" — the count moves slowly because each run **exposes the next layer**, not because fixes are applied one-by-one:

- Run 3: 5/15 — the Pause tap never landed (hoist fix) + hand-off regression.
- Run 4: 1/15 — a placeholder regression in the run-3 fix batch blocked S06/S08/S11/S14 (fixed; all 4 pass again in run 5).
- Run 5: 5/15 — the tap now lands, which **exposed** the deeper `pause()` join hang (S01–S03, previously unreachable), the pill collapse (S07, previously masked because the flow died earlier / the test excluded the shield), the `goForward` bridge gap (S09, only observable on-device with a real NTP drop), and the OVH stall (S04/S05, only reachable once downloads got further). S10/S12/S15 are flow defects of the same class as earlier runs (ambiguous selector, below-fold assert, wrong BACK assumption) — each needs its own one-line flow fix, not a product change.

No lane fixed code, pushed, ran CI/E2E, used SSH/VPS, or built a release APK. Next: fix batch (items 1–14 above, one batch) → local verification → push → CI green → dispatch sim run 6.

## What remains UNPROVEN (do not present as fact)

- Exact stuck suspension point in S01/S02/S03 (blocking `open()` vs another non-cancellable spot) — inferred, not logged.
- OVH tarpitting as the S04/S05 mechanism — inferred from stall signature + 429 history; the stall itself is directly observed.
- S02 pause-all tap time — estimated from Maestro step cadence; the path emits no log line.
- Whether S01/S02/S03 rows were still receiving bytes after the tap — screenshots show 45/79/49 MB (below the next milestone); irrelevant to the verdict (rows still RUNNING).
- S03 resume-after-kill, S04 duplicate/retry, S05 queue/scheduler, S10 Grabber-download + Part 3, S12 post-seq-139 content, S15 post-kill bookmark survival — untested in run 5.
- Phone bug (B) — not proven or disproven by run 5; resume was never reached.
- Phone bug (A) — not reproduced in 5 sim runs (0 crashes); the mid-load stress that could reproduce it (S07 beats 2–3) still never executed past beat 2.

## §Fix addendum — fix batch DONE 2026-12-05 09:22 PKT (coordinator; 4 lanes)

No lane pushed, ran CI/E2E, used SSH/VPS, or built a release APK. No E2E dispatch — owner hold (08:03 PKT: no E2E until he reports his bugs). Coordinator verified all lane markers from disk + YAML parse; **no Gradle run yet — parent gate pending** (scoped tests + assembleDebug).

### Item 15 (carried) — VERIFIED DONE, not redone
`StallLadder.kt` already has `withTimeoutOrNull` + `linkRefreshTimeoutMs` seam (`DEFAULT_LINK_REFRESH_TIMEOUT_MS = 300_000L`, :132) + `CancellationException` rethrow, wired in `EngineImpl.kt:5447` (run-4 fix batch). Marked DONE; no code changed.

### Items 1–5 — P0 Pause join hang (Lane A)
- **1. Bound join** — `core-engine/…/EngineImpl.kt:2642-2650`: `withTimeoutOrNull(PAUSE_JOIN_TIMEOUT_MS)` (constant `:8237`, 10_000L) around `handle.job?.join()`; on timeout logs `Pause join timed out id=…` (:2647), cancels the job, calls `finalizePause(row, handle)` (idempotent; both unwind paths return `Paused()` when `pauseRequested` is set, so a late worker can never resume a paused row). 1DM research first: 1DM's pause never joins its worker at all (fire-and-forget: releases the WorkManager row, removes handler callbacks, flips to PAUSED) — the fix mirrors that semantics while keeping our FR-024 join, bounded.
- **2. `open()` cancellable** — new `core-runtime/…/OpenAttemptHandle.kt` (fun interface, one `cancel()`); `Transport.kt:68,84` optional `onAttemptStarted` on `openRange`/`openStream` (default null, existing callers unchanged); `HttpTransport.kt:90` invokes it **before** `call.execute()` (a pause racing registration still wins — OkHttp `execute()` throws at once on an already-cancelled call). `EngineImpl.kt`: `pendingCall` handle on `WorkerHandle` (:778) and `SegmentHandle` (:963); registered at the three worker open sites (`:4724`, `:5238`, `:6943,6950`), cleared on open-return (`:4745,5245,6976`) and in each `finally` (`:4865,5340,7210`); `pause()` cancels the run handle's pending call (`:2610`); `cancelSegmentCalls` cancels each segment's (`:5964`). `callTimeout` deliberately NOT used (it spans the whole call incl. the body — would kill any download outlasting it); `readTimeout` stays 0. HLS playlist/key opens (`:3410,3418,3437`) and the audio leg (`:7434`) NOT wired (different call shapes, no handle in scope) — they still benefit from the bounded join; wiring is follow-up.
- **3. Watchdog gap** — `EngineImpl.kt:4690,5227,6908`: `onStall` now cancels `pendingCall` before `connection`; stale comments (header stall "bounded by connect timeout") corrected.
- **4. Pause-all probe logging** — `QuickAccessActions.kt:48,51,52` (`Pause-all requested ids=[…]` + per-id result, per-id `runCatching` so one failure no longer swallows the rest) and `NeoViewModel.kt:427` (ids line). Note: the ids line appears twice on the ViewModel path (once per layer) — per the task wording; the More-menu and tile paths only go through `QuickAccessActions`.
- **5. Join-start log** — `EngineImpl.kt:2627`: `Pause joining worker id=…` via `healLog.logDiagnostic` (logcat-mirrored in production, no-op in tests).
- **Stagger re-opens: SKIPPED deliberately** — needs a jitter policy inside `awaitHostGate`, a behaviour change to the host-gate; items 1–3 already make the race harmless. Flag for a separate batch.
- **Tests** — new `PauseJoinHangTest.kt` (reuses `FakeCall`/`EngineTestKit.downloadClientOverride` from `RetryHarnessTest`): stuck-`execute()` + pause → returns < 9 s, ≥ 1 stuck call cancelled, row PAUSED; `execute()`-ignores-cancel + 20 s block → pause returns 5–15 s (the 10 s bound), row PAUSED and still PAUSED 12 s later. `QuickAccessTest.kt`: 2 new tests (ids + per-id lines; failing pause doesn't swallow the next id). Lane A ran both via kotlinc: **PauseJoinHangTest 2/2 OK (23.3 s), QuickAccessTest 6/6 OK**. Full production compile (116 files) + engine test-set compile exit 0. **ChaosTest started, killed by the lane after ~16 min** (thread dump showed normal progress in a retry leg — too slow on 1.5 shared CPUs, not stuck); parent to run the full Gradle suite.

### Items 6–7 — P0 320 px pill collapse (Lane B)
- **6. Reclaim** (no toolbar redesign): `Common.kt:53-70` — `IconBtn` gains `size: Dp = 44.dp` (last, defaulted; all 25 existing call sites keep 44 dp). `OmniboxBar.kt` — page variant only (`showLock`): lock + shield 44 dp → **32 dp** (:300-304, :312-319; glyph stays 22 dp), pill `spacedBy` 12 dp → **8 dp** when `showLock` (:272). `BrowserScreen.kt:267-288` — `BrowserToolbar` drops the Home button when `isPage && LocalConfiguration.current.screenWidthDp < 360` (import :40); Home stays on ≥360 dp and on the NTP top row. No `.maestro-sim` flow taps the page-toolbar Home (only S12's "Homepage" settings text). **Arithmetic (320 dp, Back + lock + shield):** toolbar fixed 192 → 146 dp (Home 44 + 1 gap reclaimed) → pill 174 dp; pill chrome 134 → 102 dp → **field = 72 dp ≥ 48 dp, 24 dp margin**. Bonus: at 360 dp the field goes 34 → 66 dp. **Residual:** with Forward also showing, pill = 128 dp → field = 26 dp — non-zero, placeholder renders truncated, below 48 dp; fixing that needs shrinking Back/Forward too, left alone per minimal-change rule.
- **7. Regression test** — `OmniboxLayoutTest.kt:115-145`: the S07 test now runs at the collapse configuration (`canGoBack = true` + `currentPageBlockedCount = 3`, :140), asserting the placeholder displays after the double erase; the old shield-exclusion comment is replaced with a comment recording the fix + the 72 dp figure.
- **Tradeoff:** lock/shield hit targets are now 32 dp (below the 44 dp guideline); glyph stays full-size 22 dp (visual unchanged), both open the same low-risk non-destructive site-info sheet. Touch targets elsewhere remain 44 dp.

### Items 8–9 — P0 goForward regression (Lane C)
- **8. `backForwardEntries()` host-independent** — `FulgurisBrowserHost.kt:3874` (only that function touched): `val view = currentTab()?.webView ?: currentView ?: return emptyList<NavHistoryEntry>() to -1` (was `currentView ?: return …`). Verified: `currentTab()` is still the tab on the NTP (`TabsManager.currentTab` nulled only on close/remove); the tab keeps a live WebView across the drop (`unregisterView` destroys a view only if no tab owns it); `goForwardCurrent()`/`goBackCurrent()` already resolve via `currentTab()` — `backForwardEntries()` was the odd one out. Null fall-through unchanged (frozen tab / thaw failure / renderer death → `currentView` fallback → old `emptyList to -1`); no new crash path (destroy paths null the view).
- **9. Tests** — new `FulgurisBrowserHostBackForwardTest.kt` (host-level, real host under Robolectric): seeds history `[example.com, wikipedia.org]` at index 0, asserts `backForwardEntries()` returns it while hosted, then `unregisterView` (models the NTP drop) and asserts the same list/index is still returned — fails pre-fix, passes post-fix; plus a no-tab test. `NeoStateBrowserTest.kt:424`: new test — fake flips to `emptyList to -1` on the NTP, asserts graceful fall-through to the raw forward (`goForwardCalls == 1`, `pageUrl` stays null); pins the fallback contract only (a fake can never catch the host bug — the host test is the primary coverage). Existing run-3 restore test untouched.
- Lane C verified shadow behaviour from Robolectric 4.18.1 bytecode (not guessed). Parent must run `:app` tests (`FulgurisBrowserHostBackForwardTest` + `NeoStateBrowserTest`).

### Items 10–12 — Flow defects (Lane D, YAML only)
- **10. S10** — `.maestro-sim/S10-sniffer-grabber-hard.yaml:327-341`: `tapOn "^Download$"` + `index: 1` (debug row is index 0, first Grabber row index 1; `"mov_bbb"` filter applied); guard `assertNotVisible: "Debug download"` right after the tap (title verified at `DebugDownloadScreen.kt:88`). Optional app hardening (stable selector on the Grabber button) skipped — not a one-line change.
- **11. S12** — `.maestro-sim/S12-settings-hard.yaml:443-461`: replaced the no-scroll assert block with the doc's pattern — `scrollUntilVisible "TRACKER LIST"` (DOWN, 30000, centerElement) + wait + assert, then the same for `"WHITELIST"`; the next step already scrolls DOWN to `EasyList`, so the rest of the flow is undisturbed.
- **12. S15** — `.maestro-sim/S15-help-diagnostics-return-later.yaml:456-464`: replaced the `pressKey: back` block with `tapOn "^Browser$"` + wait + `extendedWaitUntil` + assert; nothing else in S15 touched (persistence proofs intact; `^Browser$` from Downloads is proven safe — S04 uses it repeatedly).

### Items 13–14 — S04/S05 (Lane D)
- **13. Nav-stall diagnostics** — `WebPageClient.kt`: fields `:215-228` (`navStallIdleMs = 30_000L`, `navStallCheck`, `navStallReported`, `lastNavActivityAtMs`); activity stamp in `onLoadResource` (~`:534`); cancel in `onPageFinishedUnsafe` (~`:600`); `checkNavStall(view)` `:723-750`; armed in `onPageStartedUnsafe` (`:793-797`). A load unfinished with `view.progress < 100` and no activity for 30 s emits one `FulgurisLog.w` line (`navigation stalled: host=<host-only> progress=<n> idleMs=<n>`, host only) + one host callback; still-moving loads re-arm; finished loads cancel. `FulgurisHost.kt:435-449`: new default no-op `onNavigationStalled(tab, urlHost, progress, stalledMs)`. Deviations, both verified: `onProgressChanged` lives in `WebPageChromeClient.kt:97`, not WebPageClient — the watch reads `view.progress` directly; `onReceivedHttpError` (`:1391-1404`) and `onReceivedError` (`:889-896`) **already log** — no change needed. **Coordinator addition (closes the NeoLog gap Lane D flagged):** `FulgurisBrowserHost.kt` now overrides `onNavigationStalled` (next to `onTabCreateStage`, `:2117` area) with a one-line `NeoLog.w` (`navigation stalled tab=… host=… progress=… idleMs=…`) — NeoLog lives in the app module so fulguris-core cannot call it directly; the override mirrors the `onTabCreateStage` pattern. Coordinator-verified: `WebPageTab` imported (:101), braces/parens/brackets balance 0.
- **14. Suite-side resilience** — same-URL retry once, no host change (the re-add leg must prove re-adding the *same* 100 Mb file). Maestro `retry` (`maxRetries: 1`, ≥ 1.39.4 — the sim workflow installs latest, satisfied): `S04-cancel-readd-duplicate-retry.yaml` wraps all three OVH navigations — Download 1 (`:172-190`), re-add leg (`:262-284`), conditional-restore leg (`:451-476`, nested in the existing `runFlow when: notVisible`); `S05-queue-scheduler-live.yaml` wraps Download 3 (`:355-373`). Every retry attempt starts from a fresh new tab; the 60 s wait also waits out the `Retry-After: 10` window. Lane D note: S01–S03 also navigate to the same OVH URL and could hit the same stall class in run 6, but their run-5 failure was the pause hang — left untouched; consider the same `retry` wrap if their navigations ever stall.
- **YAML validation (coordinator, `yaml.safe_load_all`):** S10 121 steps, S12 387, S15 139, S04 157 top-level, S05 122 top-level — all parse (2 docs each). Deltas: S10 +1 guard step; S12 +4; S15 net 0; S04/S05 top-level counts drop because each navigation block collapses into one `retry` step (steps preserved nested inside).

### Scope compliance
- Out of scope untouched: deep-diagnostics batch files (`CrashHandler.kt`, `LastStageMarker.kt`, `MemoryCallbacks.kt`, `TrimMemoryLevels.kt`, `NeoLog.kt`, `NeoDMApplication.kt` callbacks, `WebPageTab.kt` stage calls) except the two explicitly allowed touches — Lane C's `backForwardEntries()` only, and the coordinator's one-line `onNavigationStalled` override next to `onTabCreateStage` (both in `FulgurisBrowserHost.kt`, outside the deep-diag regions `:1423-1481` / `:2092-2120` except the override sits adjacent to `:2117` by design, mirroring that function). Run-2 fixes and CI-fix-37 untouched. No lane edited the proof doc (this addendum is the coordinator's).
- **Files changed (22):** `EngineImpl.kt`, `Transport.kt`, `HttpTransport.kt`, `OpenAttemptHandle.kt` (new), `QuickAccessActions.kt`, `NeoViewModel.kt`, `PauseJoinHangTest.kt` (new), `QuickAccessTest.kt`, `Common.kt`, `OmniboxBar.kt`, `BrowserScreen.kt`, `OmniboxLayoutTest.kt`, `FulgurisBrowserHost.kt`, `FulgurisBrowserHostBackForwardTest.kt` (new), `NeoStateBrowserTest.kt`, `WebPageClient.kt`, `FulgurisHost.kt`, `S10/S12/S15/S04/S05` YAML (5 files).
- **Still open / not proven:** ChaosTest full-class run (lane-killed after ~16 min — parent Gradle gate); the S01–S03 HLS/audio-leg `open()` wiring (follow-up, bounded join covers the P0); stagger re-opens (deliberately skipped); the Forward-showing 26 dp field (below 48 dp, non-zero); whether the pause fix lands on-device (needs sim run 6 — **HELD by owner order until he reports his bugs**); phone bugs A/B still unproven by any sim run.
- **Parent verification addendum (2026-12-05 09:24–09:35 PKT):** `:app` scoped first run 178 tests / 1 failure — `FulgurisBrowserHostBackForwardTest.backForwardEntries with no tab returns empty and -1` failed its premise: a fresh host HAS a current tab, and closing the only tab auto-creates another (host invariant: always ≥1 tab). Parent test-only fix (2 attempts): the fall-through is now exercised through the never-navigated home tab, whose shadow history is empty with index -1 — test renamed `... with no history returns empty and -1`, **2/0 green**. Full gate: **:app scoped 178/0** (OmniboxLayoutTest 5/0, FulgurisBrowserHostBackForwardTest 2/0, NeoStateBrowserTest 76/0, QuickAccessTest 6/0 — QuickAccessTest lives in :app, not :core-engine), **:core-engine PauseJoinHangTest 2/0 + ChaosTest 21/0 FRESH** (XML mtime 04:32:14 UTC, all 3 stall-ladder legs present; the lane's 16-min kotlinc run was tooling slowness, not a slow suite — Gradle ran it in 19 s), **assembleDebug green**. **PUSHED 09:35 PKT: commit fa0e617afd64232d5a3457a5c68a53fa34ddbd8d.** CI auto-running; **NO sim run 6** (owner hold 08:03 PKT).
