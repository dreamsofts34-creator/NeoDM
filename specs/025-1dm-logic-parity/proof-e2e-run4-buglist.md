# E2E run 4 — bug list (proof)

- **Run:** CI `47160231823`, push `1c87a1dc` (CI-fix-29 batch), 2026-12-03 ~17:24–17:38 PKT.
- **Artifacts:** `~/workspace/e2e-run4/` (`results.txt`, `logcat.txt`, per-flow `logcat-<flow>.txt`,
  `maestro/*.console.log` + `*.xml`, per-flow `maestro/2026-12-03_17*/<flow>/commands.json`,
  `screenshot-after-*.png`, `launch.png`).
- **CI twin:** run `47160231721` FAILED at "Unit tests" — exactly 1 failing test (see §CI below).
- **Workflow:** `.github/workflows/emulator-smoke.yml` (Maestro 2.13.0, `timeout-minutes: 60`).

## Summary

| Flow | Result | Root cause (one line) | Class | Severity | Fix owner |
|---|---|---|---|---|---|
| Stage 1 | PASS | — | — | — | — |
| 01 onboarding | PASS | — | — | — | — |
| 02 browse | PASS | — | — | — | — |
| 03 add-download | FAIL | **F11 (new, app P0):** "Couldn't open tab" dialog — refresh flow builds a WebView on a thread with no Looper | (a) app | P0 | App |
| 04 tab-survival | PASS | S-5 fix works | — | — | — |
| 05 search | PASS | S-5 fix works; Google results render | — | — | — |
| 06 tabs | FAIL | S-7 (new, flow): omnibox shows truncated `https://examp…` — full-URL tap never matches | (b) flow | P2 | Flow |
| 07 bookmarks-history | FAIL | S-8 (new, flow): `scrollUntilVisible "Add" LEFT` timed out — wrong direction / wrong scroll ancestor | (b) flow | P2 | Flow |
| 08 downloads-manage | FAIL | **F11** (same dialog; download itself reached `Added → Started → Failed LINK_EXPIRED`) | (a) app | P0 | App |
| 09 download-detail | FAIL | **F11** (same dialog) | (a) app | P0 | App |
| 10 sniffer | FAIL | S-9 (new, flow + app hardening): `^Menu$` tap hit the PAGE's own Menu button (exact-match collision, same as run 3) — app menu never opened, Grabber scroll timed out | (b) flow + (a) app | P2 | Flow + app |
| 11 scheduler | PASS | S-6 fix works | — | — | — |
| 12 queues | PASS | S-6 fix works; E2E Test Queue created | — | — | — |
| 13 storage | PASS | UI-4 fix verified (`No downloaded files yet.`) | — | — | — |
| 14 settings | PASS | S-6 fix works; Debug logs screen renders | — | — | — |
| 15 help-diagnostics | FAIL | S-10 (new, flow): `"No self-heal activity yet."` assert is stale — heal entries now exist (CI-fix-29 logging) | (b) flow | P2 | Flow |
| UI-4 | CLOSED | Storage `Biggest files` empty state now a muted line (shot 13) | — | — | — |
| UI-5 | UNVERIFIED | `0 MB / 0 MB` row — flow 09 blocked by F11, detail screen never reached | — | — | — |
| F09-P0 | STILL OPEN | Probe still `NETWORK_ERROR`; transfer now fails `LINK_EXPIRED` (was `NETWORK_ERROR`); **zero bytes transferred in the whole run** | (a) app | P0 | App |

- **Crashes: zero.** `grep -c "FATAL EXCEPTION" logcat.txt` = **0** across all 15 flows + stage 1.
- **Fixed since run 3 (proven):** F08 destroyed-WebView (**0** `destroyed WebView` warnings in the
  whole run-4 logcat), F10 sniffer (capture pill `↓ mov_bbb.mp4` visible in shot 10; chain logging
  present), S-1/S-2 onboarding (Skip dismissal worked in every flow), S-5/S-6 (flows 04/05/11/12/14
  pass), UI-3 onboarding (closed in run 3), UI-4 (verified in shot 13).
- **Shared flow defects (not a cascade):** S-7, S-8, S-9, S-10 are independent per-flow causes.
  F11 is one shared app cause for 03/08/09 (same dialog, same trigger), which is a shared defect,
  not a cascade.
- **What passed and what it proves:** stage 1 + 01/02 launch + browse; 04 tab survival (S-5 fix);
  05 search with real Google results (shot 05); 11 Scheduler window; 12 Queues + queue creation;
  13 Storage; 14 Settings + Debug logs screen. The download hand-off still works (Added in
  03/08/09); the transfer still does not (see F09 below).

## CI failure (run 47160231721) — exactly 1 failing test

- **Test:** `CloseBrowserDeletesTabsTest.closeBrowser deletes the saved session file`
  (`CloseBrowserDeletesTabsTest.kt:60`) — `AssertionError: the init must have written a session
  file to delete`. Job log: `579 tests completed, 1 failed, 1 skipped`; only
  `:app:testDebugUnitTest` FAILED; `:automation`, `:core-data`, `:core-engine` test tasks passed.
- **Mechanism (proven from source):** the test awaits `host.tabsReady`, then polls up to 10 s for
  the session file. The file is written only by `TabsManager.saveState()` →
  `saveCurrentSession()` → `iScopeThreadPool.launch { … }` (Dispatchers.IO, fire-and-forget temp
  write + rename) — and `saveState()` is gated on `isInitialized` and reached only via
  `saveIfNeeded()` (tab-change path). The 10 s poll ran the full 10 s (test time 10.359 s): the
  write never landed in that window on CI. The test passed on push `88ab00f0`'s CI and locally in
  CI-fix-29's `:app` run (579/0) — same test, same code path — so this is a **timing race, not a
  behaviour regression** from the CI-fix-29 batch. No CI-fix-29 change touches the session-save
  path (EngineImpl, OmniboxBar, TabSwitcherScreen, DownloadDetailScreen, StorageScreen,
  DownloadsScreen, MediaSnifferTest, DirectLinkStartTest, DownloadDetailTest, fixture regen).
- **Fix (test determinism, not a timeout raise):** make the test await the real save completion
  (drive `saveState()` / await the write signal) instead of polling the file on a wall clock.
  Do not weaken the assertion, do not `@Ignore`.
- **Exact mechanism (proven 2026-12-03, CI-fix-30 Lane A — instrumented reproduction, not the
  "slow write" guess):** the init launches `saveState()` **twice** (the restore switch's
  `syncTabsToState` plus a second one ~50 ms later, when a second `syncTabsToState` sees a
  changed snapshot — the title-change path `onTabChangedTitle` is the only post-init sync whose
  input changes without a tab operation), and each `saveState()` → `saveCurrentSession()`
  launches an **independent, unserialized, fire-and-forget** `Dispatchers.IO` write over the
  SAME files (`TEMP_SESSION_Default`, `BACKUP_SESSION_Default`, `SESSION_Default`) with the
  same sequence (write temp → delete backup → rename session→backup → rename temp→session →
  delete backup). Under Robolectric the two triggering Main-looper tasks are separated by
  virtual-time delays but execute back-to-back in real time, so the two IO blocks overlap — and
  the overlap is **destructive**: the second block renames the only good session file to backup,
  the first block then deletes that backup as its "cleanup", and the second block's temp→session
  is a no-op because the first block already consumed the temp. End state: no session file, no
  temp, no backup. The failing run's trace proves it (both IO blocks ran to END, file absent);
  the test then polled 10 s for a file nothing would ever re-write. **Ruled out:** IO starvation
  (Dispatchers.IO/Default probes run in ~5 ms), a slow write (a driven `saveState()` lands the
  file in ~55 ms), the save never being called (the dedup snapshot IS recorded and the trace
  shows two `saveState()` calls with `isInitialized=true`), a bundle-build failure
  (`WebPageTab.saveState()` is fully guarded and the IO-block START proves the bundle built).
  Reproduction: the original test failed **3/5 locally** in the real tree (same assertion, line
  60) and 1/5 in the verification copy.
- **1DM / Fulguris source (research-first):** 1DM 20.0 has NO equivalent to copy — its decompiled
  `TabsManager.saveState()` (`acr/browser/lightning/activity/TabsManager.java:967`) is an empty
  no-op; 1DM persists tabs in SQLite (`browser_tab_urls` / `incognito_browser_tab_urls`, last tab
  id in SharedPreferences `blotab` / `blotabig` — `FEATURE_MAP.md` §11), not via an async
  session-file write, so there is no 1DM save-completion signal. Fulguris (the lineage NeoDM's
  `TabsManager` derives from) has the same fire-and-forget `iScopeThreadPool.launch` with no
  signal (`research_notes/fulguris/.../TabsManager.kt:650`). The deterministic await is
  therefore a NeoDM-side test hook, not 1DM parity.
- **Fix (CI-fix-30 Lane A, this batch):** `TabsManager` tracks launched save jobs
  (`activeSessionSaveJobs`, add on launch + `invokeOnCompletion` remove) and exposes
  `awaitPendingSessionSaves()` (joins in-flight jobs until none remain); `FulgurisBrowserHost`
  exposes a test-only `awaitSessionFileSaved()` — quiescence, then a fresh `saveState()` driven
  here, then quiescence again (a fresh save launched while an init save is still running could
  race it the same way). The test awaits it under `withTimeout(10_000)` instead of polling the
  file; the 10 s is now a failure timeout, not a poll. No behaviour change (the write sequence
  is untouched — tracking is observability only), no assertion weakening, no `@Ignore`.
  Verification (scratch copy `~/toolchain-scratch/laneA-verify`, frozen tree + copy-only KDoc
  neutralisation — see the Lane B blocker below): fixed test **5/5 passes** (test times 11.7,
  9.4, 9.5, 8.8, 9.6 s) vs 3/5 failing before the fix; full `:app` suite **580 tests, 0
  failures, 0 errors, 1 skipped** (the skip is the pre-existing `ReleaseBuildTest
  .r8MappingFileExistsPerRelease`). The fix was NOT re-verified in the real tree because the
  real tree does not compile while Lane B's KDoc bug is open — re-run there once it is fixed.
- **Product race flagged for follow-up (NOT fixed in this lane — it is a behaviour change):**
  two overlapping session writes can lose the session file on a real device too (any two
  overlapping saves — rapid tab switch + title change, or a save racing `onStop`'s
  `saveIfNeeded`). Serializing the writes (a Mutex around the write sequence, or coalescing
  overlapping saves) is a Lane B / product decision, not part of this test-determinism fix.
- **Lane B blocker noted (not mine — flagging for the parent):** while verifying, the shared
  tree did not compile: `core-runtime/.../BrowserUserAgentProvider.kt` (Lane B's new F09 file)
  has `` `Java/*` `` and `` `Dalvik/*` `` inside a KDoc comment — Kotlin block comments nest,
  so each `/*` opens a nested comment and the single `*/` closes only the innermost one:
  "Unclosed comment" at EOF (line 20:1). Verification ran in a scratch copy with only that
  comment neutralised in the copy; the real file needs Lane B's fix.
- **CI coverage gap (flagged, not fixed here):** the CI `testDebugUnitTest` invocation executed
  only `:app`, `:automation`, `:core-data`, `:core-engine`. The `:feature-browser`,
  `:feature-downloads`, `:fulguris-core`, `:core-network`, `:core-runtime`, `:feature-extractor`,
  `:feature-torrent` test tasks never appear in the job log (nor their XMLs in the artifact).
  A local `--dry-run` proves all 11 tasks ARE in the graph, so their absence in CI is a
  CI-scheduling artifact, not a build-config fact — cause not established from the log, do not
  guess. Consequence: this CI run is a partial verdict (already-known caveat). The fix batch
  verifies the unrun modules locally; `ci.yml` is untouched by this batch (md5
  `2d120c1f5a1db367e3f529162310bd91`) — a CI-scope follow-up is a parent decision.

## F11 — "Couldn't open tab" dialog (new, app P0) — flows 03/08/09

- **Failure line:** `[Failed] 03 … (Element not found: Text matching regex: ^Downloads$)` (same
  shape in 09); 08 fails on `^Menu$`. The tap target exists — the screen is covered by a modal
  dialog (shots 03/08/09, identical).
- **What the app showed:** non-cancelable `AlertDialog` "Couldn't open tab / The tab couldn't be
  created. Try again, or close the browser. / WebView cannot be initialized on a thread that has
  no Looper. (RuntimeException)" — `TabCreateFailedDialog` (`BrowserDialogs.kt:146`), shown when
  `NeoState.tabCreateFailed` is set (`NeoState.kt:3652`).
- **Root cause (proven from code + logcat timeline):**
  1. The download fails `LINK_EXPIRED` (see F09 below) → the engine enters the refresh flow
     (`enterRefreshingLink`) → `openRefreshTab(refererUrl, info)`
     (`FulgurisBrowserHost.kt:3009`) → `tabsManager.newTab(...)`.
  2. The refresh flow runs on the **engine worker thread** (no Looper). `newTab` constructs a
     `WebView` → `RuntimeException: WebView cannot be initialized on a thread that has no Looper`
     → caught at line 3009 → `state.showTabCreateFailed(...)` → the dialog.
  3. The dialog is non-cancelable (`onDismissRequest = {}`) and its only button is Close — every
     later tap in the flow hits the dialog, so 03/08/09 fail on their next tap.
  4. Timeline fits: flow 03 logcat shows `Added 17:26:49.349 → Started 17:26:49.454 →
     Running → Waiting 17:26:50.000 → Failed LINK_EXPIRED 17:26:50.231`; the dialog is up in the
     end-of-flow screenshot. The exception itself is NOT in logcat (the catch sites log nothing
     except the pop-up path at line 1931) — the dialog detail is the only record.
- **Why run 3 didn't show it:** in run 3 the probe failure FAILED the row at the probe
  (`NETWORK_ERROR`, no transfer, no refresh). CI-fix-29's fall-through lets the transfer start,
  which reaches the refresh flow for the first time — F11 is a **regression surface exposed by
  the CI-fix-29 fix**, not a run-3 miss.
- **Fix (app):** tab creation from engine callbacks must happen on the Main thread (post the
  `openRefreshTab` / `newTab` call to the host's Main scope — 1DM's tab operations run on the UI
  thread; verify against 1DM's refresh flow first, then Android docs). The dialog itself stays
  (it is the 1DM failure surface) — the throw must not happen. Also log the tab-creation failure
  to logcat (the silent catch is why run 4 could not prove the call site from the artifact).
- **Test:** new test that drives the refresh path (or `openRefreshTab`) off the Main thread and
  asserts no `tabCreateFailed` is set and the tab is created (Robolectric + Main dispatcher).

## F09-P0 — download transfer still fails (app P0) — zero bytes in run 4

- **What changed vs run 3:** probe still fails `NETWORK_ERROR` (fall-through still engages —
  `healLog PROBE_TRANSPORT_FAILED` entries exist; flow 15 proves the heal log is non-empty). The
  transfer now STARTS (`Added → Started → Running → Waiting`, ~0.8 s) but fails
  `LINK_EXPIRED` in all three download flows (03/08/09 — identical 4-line sequences, 12
  `NeoDM/download` lines total, no progress lines anywhere). **Zero bytes transferred.**
- **Mechanism (proven from code + curl):**
  - `LINK_EXPIRED` = HTTP 410 (`ErrorClassifier.kt:106`) or 403-with-AUTH_EXPIRED-evidence on the
    single-stream attempt (`EngineImpl.kt` ~6502: `403 → LinkExpired` by definition for a
    single-stream worker; `410 → LinkExpired`). The refresh flow then fails (F11 above) →
    terminal `LINK_EXPIRED`.
  - **curl, verified 2026-12-03:** `download.thinkbroadband.com/1MB.zip` returns 200 (HEAD, any
    browser/curl UA), 206 (ranged GET, curl/okhttp UA), **403 for no User-Agent, `Java/*`,
    `Dalvik/*`**. The server rejects UA-less/non-browser clients with 403.
  - The row DOES carry a UA per code (`NeoState.confirmDownloadEditor`: `userAgent =
    target.userAgent ?: browserUserAgent`; `HeaderProfiles.kt:74-76` sends the row's UA; the
    probe sends `GET + Range: bytes=0-0` with the row's headers). So the 403 hypothesis (missing
    UA) is **not proven** — the transfer's actual request headers are not recorded anywhere in
    the artifact (no request logging; healLog is Room-only, never logcat).
  - The probe's `NETWORK_ERROR` is an **exception, not an HTTP status** (both GET and HEAD threw
    `IOException`, `OkHttpProbeClient`). The probe client uses default protocols (HTTP/2 +
    HTTP/1.1) while the download client is HTTP/1.1-only (`DownloadHttpClient.kt`) and reaches
    the server (it got a response). The exact probe exception class/message is **not in the
    artifact** — healLog writes only to Room.
- **Honest status: the exact transport cause is STILL NOT isolated.** Two open questions for the
  fix lane (do not guess — instrument and prove):
  1. What status did the transfer's GET return (403 vs 410), and what UA/headers did it carry?
     Add redacted request/response logging (status + UA presence, never URLs/cookies) so run 5
     proves it from logcat.
  2. What exception does the probe throw? Log the probe exception class/message (redacted) to
     logcat via the existing heal path, and align the probe client with the download client's
     proven-working config (HTTP/1.1-only, same timeouts) — 1DM has no probe gate
     (`FEATURE_MAP.md` §9.2/§11), so the probe design itself is NeoDM-only; the fix is
     engineering, not 1DM parity.
  - **Not the cause (ruled out):** the server is reachable (WebView fetches the file; curl 200);
    the hand-off is sound; the fall-through works as designed.
- **Test:** unit test asserting the built probe/transfer request carries a browser UA even when
  the row's UA is null (fallback to the WebView UA); test that a 403 single-stream attempt does
  not terminal-fail before the refresh flow can run on the Main thread (with F11 fixed).

## Shared flow defects (new in run 4)

### S-7 — omnibox URL text is truncated (flow defect, flow 06)

- **Failure line:** `Element not found: Text matching regex: https://example.com` (cmd 30, after
  `Example Domain` asserted visible at cmd 29).
- **What the app showed:** shot 06 — example.com loaded, 2 tabs (the CI-fix-29 `Add new tab`
  rename worked: no 3rd tab), omnibox shows `https://examp…` (truncated node text). The full URL
  can never match the truncated node.
- **Fix (flow):** tap/assert the omnibox by a stable selector (contentDescription / testTag /
  wildcard on the visible text) — never the full URL string.

### S-8 — `scrollUntilVisible "Add" LEFT` timed out (flow defect, flow 07)

- **Failure line:** `No visible element found: "Add"` — `scrollUntilVisible` LEFT, 10 s timeout
  (cmd 39).
- **What the app showed:** shot 07 — NTP shortcut row: Wikipedia, Archive, GitHub, F-Droid (4
  tiles fill the row); the 5th tile `Add` starts exactly at the right edge, fully hidden.
- **Root cause:** the row IS horizontally scrollable (`BrowserScreen.kt:469`:
  `Row(Modifier.horizontalScroll(rememberScrollState()).testTag("shortcutRow"))`) and the `Add`
  tile IS composed (eager `Row`, not `LazyRow`) — so the scroll direction/ancestor was wrong,
  not the tile missing. Candidates, in order: (a) direction semantics — to reveal right-side
  content the scroll must travel RIGHT, not LEFT; (b) Maestro scrolled the outer vertical NTP
  scroll instead of the horizontal row. Fix by scrolling the row itself (direction RIGHT per
  Maestro docs, or a swipe on the `shortcutRow` testTag) and verify from the Maestro docs, not
  by trying directions at random.

### S-9 — `^Menu$` tap hit the page's own Menu button (flow + app hardening, flow 10)

- **Failure line:** `No visible element found: "Grabber"` — `scrollUntilVisible` DOWN, 10 s
  (cmd 15). The `^Menu$` tap at cmd 13 completed but opened nothing.
- **What the app showed:** shot 10 — the W3Schools page with its own nav expanded (Plus /
  Practice / Campus / All our Services) and the sniffer pill `↓ mov_bbb.mp4` visible (F10 fix
  confirmed visually). The app menu never opened.
- **Root cause:** the app's ⋮ button has contentDescription exactly `"Menu"`
  (`BrowserScreen.kt:251/301`) and the W3Schools page has its own `Menu` button — Maestro
  matches contentDescription as node text, so the anchored `^Menu$` (CI-fix-29) still collides
  exactly. The run-3 mechanism ("Menu tap hitting the page's own Menu button") was NOT fixed by
  anchoring; the collision is exact-match, not substring.
- **Fix:** app — rename the app menu button's description to `"Browser menu"` (both
  `BrowserScreen.kt` occurrences; `TabSwitcherScreen.kt:168` is a different screen, leave it);
  flow — tap `"Browser menu"` and assert the menu opened before scrolling to `Grabber`
  (`Overlays.kt:121`, item `"Grabber"` exists).

### S-10 — stale empty-state assert (flow defect, flow 15)

- **Failure line:** `Assertion is false: "No self-heal activity yet." is visible` (cmd 29).
  Cmds 27–28 (`"Every healing step the app took, newest first."`, `"Self-heal activity"`)
  passed.
- **What the app showed:** shot 15 — Diagnostics screen renders (`No rebuilds`, Export
  diagnostics, Self-heal activity section, `What self-heal cannot fix`). The empty-state line
  is absent because heal entries now exist — CI-fix-29's `healLog` logging (`PROBE_TRANSPORT_FAILED`
  for the three failed downloads) populates the list. The flow asserts the empty state
  unconditionally.
- **Fix (flow):** assert the entries list is visible (scroll to it; assert a known entry shape)
  instead of the empty state. No app change.

## Flow 08 — downloads-manage — (a) app P0 (F11) + (b) none

- **Failure line:** `Element not found: Text matching regex: ^Menu$` (cmd 17, after the editor).
- **What the app showed:** shot 08 — the same F11 dialog. The download itself went
  `Added → Started → Running → Waiting → Failed LINK_EXPIRED` (same as 03/09).
- **Root cause:** F11 (dialog covers the screen). The run-3 F08b IME issue is gone (the
  `pdf.pdf` URL went through un-uppercased — the download was Added). No flow change needed
  beyond re-verifying after the F11 fix.

## Flow 09 — download-detail — (a) app P0 (F11)

- **Failure line:** `Element not found: Text matching regex: ^Downloads$` (cmd 17).
- **What the app showed:** shot 09 — the same F11 dialog. Detail screen never reached, so
  UI-5 (`0 MB / 0 MB`) and the FAILED Retry/Remove (CI-fix-29) are **unverified this run**.
- **Root cause:** F11. No flow change needed beyond re-verifying after the fix.

## UI defects

- **UI-4 CLOSED** — Storage `Biggest files` now shows the muted `No downloaded files yet.` line
  (shot 13). The screen is otherwise clean.
- **UI-5 UNVERIFIED** — flow 09 blocked by F11; the `0 MB / 0 MB` row fix cannot be judged
  until the detail screen is reachable.
- **UI-3 CLOSED** (run 3) — onboarding carousel; shot 01 NTP is clean.
- **No new UI defects** in the passing-flow screenshots (01/02/04/05/11/12/14): no overlap,
  glitch, gap, spacing or clipped text beyond normal scroll folds (second NTP tile row and
  Scheduler day chips cut at the fold, as expected for scrollable content).
- **Shot 14 note:** Debug logs screen renders (`All / V D I W E`, module chips, Search logs,
  Copy / Save.txt / Clear, live log lines) — and its first lines state `Service-worker download
  bridge unsupported on this WebView — SW downloads fall back to the normal path`
  (informational, pre-existing).

## What passed and what it proves

- **Stage 1 + 01/02:** launch, Browser home, example.com load.
- **04:** tab survival (S-5 fix); **05:** search with real Google results (shot 05).
- **11:** Scheduler window composes; **12:** Queues + `E2E Test Queue` creation (shot 12);
  **13:** Storage; **14:** Settings + Debug logs.
- **Behind the failures, proven working:** download hand-off (Added in 03/08/09), sniffer
  capture pill (shot 10), tab switcher round-trip with correct tab count (shot 06), NTP tiles
  (shot 07).

## Unproven, not broken (needs re-running after the fixes)

Download detail screen + Retry/Remove (09), UI-5 row display (09), Grabber UI (10), NTP `Add`
tile + shortcut editor (07), omnibox URL tap (06), Debug-logs export toast (15), transfer of a
real file on any host (03/08/09 — the F09 verdict), engine transfer on thinkbroadband specifically.

## Fix-batch assignment (for the parent)

1. **Lane A — Testing team (CI test, one fix):** CloseBrowserDeletesTabsTest race — make the
   session-file assertion deterministic (await the real save completion); no timeout raises, no
   weakening, no `@Ignore`.
2. **Lane B — Dev team (app code, one batch):** F11 (P0 — refresh-tab creation onto the Main
   thread + log tab-creation failures); F09 transport (P0 — probe client HTTP/1.1-only
   alignment, UA guarantee on probe/transfer requests, redacted request/response logging so
   run 5 proves the exact status); Menu description rename to `"Browser menu"`.
3. **Lane C — Emulator team (flow scripts, same batch):** S-7 (06 omnibox selector), S-8 (07
   Add-tile scroll — row itself, direction RIGHT per Maestro docs), S-9 (10 tap `"Browser menu"`,
   assert menu open, then scroll to Grabber), S-10 (15 assert the entries list, not the empty
   state). 03/08/09 need no flow change (F11 fix unblocks them).
4. **Re-run** the full 15-flow suite after the batch; the unproven list above is the re-run's
   coverage check. F09's exact transport cause is the run-5 verdict (logging is part of the fix).
5. **CI-scope note for the parent:** feature-module test tasks did not execute in CI run
   47160231721 (see §CI above) — the batch verifies them locally; whether `ci.yml` should name
   them explicitly is a parent decision, not part of this batch.

## CI-fix-30 Lane C — flow fixes (this batch, 2026-12-03 ~23:30 PKT)

Scope: `.maestro/` flow YAMLs only. No app code changed, no push, no CI run, no SSH/VPS.
Changed files: `06-tabs.yaml`, `07-bookmarks-history.yaml`, `08-downloads-manage.yaml`,
`10-sniffer.yaml`, `15-help-diagnostics.yaml` (+ this doc). `03`/`09` verified unchanged
(see below). `ci.yml` untouched (md5 `2d120c1f5a1db367e3f529162310bd91`, same as recorded
above). All 15 flow YAMLs + `config.yaml` parse (2 docs each, `appId` + command list);
`emulator-smoke.yml` parses, `timeout-minutes: 60`; `scripts/emulator-smoke.sh`
`bash -n` clean. No emulator on this VM (no KVM) — the next E2E run is the proof.

### S-7 — flow 06, omnibox tap

- **File:** `.maestro/06-tabs.yaml` (command + header).
- **Change:** `- tapOn: "https://example.com"` → `- tapOn: { text: "^https://examp.*$" }`.
- **Source:** `OmniboxBar.kt` (the page-variant field is a `BasicTextField` with NO testTag and
  NO contentDescription; the only labelled neighbour, lock / `"Site info"`, opens the site-info
  sheet, not the field — so the visible-text wildcard is the only stable selector) +
  run-4 evidence (`commands.json` cmd 30 FAILED on `https://example.com`; shot 06 shows the node
  text truncated to `https://examp…`). The regex is unique on screen: page body text never
  contains `https://examp`.

### S-8 — flow 07, `Add` tile scroll

- **File:** `.maestro/07-bookmarks-history.yaml` (command + header).
- **Change:** `scrollUntilVisible { element: "Add", direction: LEFT }` →
  `swipe { from: { text: "^F-Droid$" }, direction: LEFT }` + `waitForAnimationToEnd`,
  then the existing `assertVisible: "^Add$"`.
- **Sources (Maestro docs, docs.maestro.dev):**
  - `reference/commands-available/scrolluntilvisible.md` — "How it works": the command
    "swipes from the center of the screen"; direction names where the hidden content is.
  - `examples/recipes/custom-scrolling-for-screen-fragments.md` — the native command "swipe[s] up
    from the center of the screen"; "it fails in apps where only a specific part of the screen is
    scrollable, such as … a small side-scrolling widget"; "If the center of your screen isn't
    scrollable, the native command will simply tap a static element repeatedly."
  - `reference/commands-available/swipe.md` — `from:` is "an element selector to use as the
    starting point for the swipe" (start = element centre); direction table: LEFT starts at 90%
    width and ends at 10% width (finger direction); "Prefer element selectors … over
    screen-absolute start / end coordinates."
  - `reference/selectors/core-selectors.md` — "Android Compose: Use `Modifier.semantics {
    testTagsAsResourceId = true }` to ensure your test tags are discoverable as IDs."
- **Why neither literal option from the task works as written:** (a) direction alone cannot fix
  it — `scrollUntilVisible` (even RIGHT) swipes from screen centre (50% height), but shot 07
  proves the shortcut row sits at ~73% height, so the gesture misses the horizontal row and lands
  on the static NTP header / vertical scroller; (b) `swipe … from: { id: "shortcutRow" }` is
  unusable — the app sets no `testTagsAsResourceId` anywhere (grep: zero hits), so the testTag is
  not discoverable as an `id:`. The chosen swipe anchors on the rightmost visible tile
  (`"F-Droid"`, centre ≈87% width, inside the row) with finger-direction LEFT, so the row content
  moves left and the right-side `Add` tile comes into view. One swipe travels ~77% of screen
  width; the row needs ~25% to reveal the 5th tile.

### S-9 — flow 10, `^Menu$` collision (+ rename ripple to 06/07/08)

- **Files:** `.maestro/10-sniffer.yaml` (command + header), plus `06-tabs.yaml`, `07-bookmarks-history.yaml`,
  `08-downloads-manage.yaml` (same one-line change + header).
- **Change:** every toolbar-menu tap `^Menu$` → `^Browser menu$` (7 commands total: 06×1, 07×4,
  08×1, 10×1). Flow 10 additionally asserts the app menu opened before scrolling:
  `assertVisible: "^New tab$"` after the menu tap, then the unchanged `scrollUntilVisible`
  `Grabber` DOWN.
- **Source:** `BrowserScreen.kt:251/301` (Lane B renames the description to exactly `"Browser menu"`
  in this batch) + `Overlays.kt:121` (`MenuItem "Grabber"` exists) + run-4 evidence (`commands.json`
  cmd 13 `^Menu$` COMPLETED on the page's button, cmd 15 Grabber scroll FAILED; shot 10 shows the
  W3Schools nav expanded).
- **Ripple (found by grep, not in the task):** the rename removes the `"Menu"` description from the
  browser toolbar everywhere, so flows 06/07/08 — which tap the same button on example.com / NTP /
  the downloads flow — would break on `^Menu$` after Lane B's change. They are updated in this
  batch. `TabSwitcherScreen.kt:168` (`"Menu"`, a different screen) is untouched per the proof doc,
  and no flow taps it.

### S-10 — flow 15, stale empty-state assert

- **File:** `.maestro/15-help-diagnostics.yaml` (commands + header).
- **Change:** `- assertVisible: "No self-heal activity yet."` → scroll the entries list into view
  and assert an entry row: `scrollUntilVisible { element: "PROBE_TRANSPORT_FAILED", direction:
  DOWN, timeout: 30000, centerElement: true }` + `assertVisible: "PROBE_TRANSPORT_FAILED"` +
  `assertVisible: "core-engine"`. Order matters: the rest-position asserts (`"Export diagnostics"`,
  `"What self-heal cannot fix"`) run FIRST, then the downward scroll — scrolling first would push
  them off-screen.
- **Source:** `SelfHealActivityScreen.kt` (`HealLogRowCard` renders `entry.event` + `entry.module` +
  date + detail; the empty text renders only when `entries.isEmpty()`) +
  `EngineImpl.kt:2123` (`healLog.log("core-engine", "PROBE_TRANSPORT_FAILED", "FALLTHROUGH_STREAM",
  …)` — one entry per download flow, so flows 03/08/09 populate the list before flow 15 runs) +
  run-4 evidence: the text `"No self-heal activity yet."` appears NOWHERE in `logcat-15` or the
  full `logcat.txt` (not even as a composed-but-invisible hierarchy node) — the node was absent,
  i.e. entries existed; the failure was not a below-the-fold artefact.
- **Run-5 caveat (flagged, not fixed here):** the entry assert assumes a heal event fired in an
  earlier flow. If Lane B's F09 fix makes the probe succeed AND transfers go clean, no
  `PROBE_TRANSPORT_FAILED` entry will exist and this assert will fail on a legitimately empty list.
  The run-5 verdict decides; the fallback then is a conditional branch (entries if present, else
  the empty state), not an unconditional empty-state assert.

### 03 / 08 / 09 re-checked (no other staleness)

- **03:** no `^Menu$`, no loaded-URL omnibox tap, no stale asserts — editor / `^Start$` /
  `^Downloads$` / warn-dialog conditional / battery-prompt conditional all still match source.
  No change.
- **09:** no `^Menu$`, no loaded-URL omnibox tap; detail asserts (`"1MB.zip"`, `"Host"`,
  `"download.thinkbroadband.com"`, `".*1\\.0 MiB.*"`, `"^Back$"`) still match
  `DownloadDetailScreen.kt` / `DownloadFormat.kt`. No change.
- **08:** no flow change beyond the `^Menu$` → `^Browser menu$` rename ripple above (its cmd-17
  Menu tap opens "New tab" for download 2; F11 is the only other blocker and Lane B owns it).

### Merge dependency (parent attention)

- Flows 06/07/08/10 tap `"Browser menu"`, which does NOT exist in the current app build — they
  will fail against it until Lane B's `BrowserScreen.kt:251/301` rename lands. The flow batch and
  the app batch must go in the SAME push; do not push Lane C alone.

## CI-fix-30 Lane B — app fixes (this batch, 2026-12-04 ~01:20 PKT)

All three run-4 app bugs fixed in one batch in `~/workspace/project-neo`.
No push, no CI, no SSH/VPS by this lane. No product behaviour change beyond
the fixes below; no test weakened, no assertion changed — except two
compile-forced test edits noted under F09 (construction syntax only,
assertions untouched) and one test-design fix (wrong harness scenario name).

### F11 — refresh tab creation on the Main thread (P0, flows 03/08/09)

- **Fix:** `app/.../neo/FulgurisBrowserHost.kt` — `openRefreshTab` is now
  `suspend fun`; tab creation runs inside
  `withContext(Dispatchers.Main.immediate)` on the host's Main scope, so
  `tabsManager.newTab(...)` can never execute on the engine worker thread
  (no Looper) again. The previously silent catch now logs
  `NeoLog.e(LogTags.BROWSER, "Refresh tab creation failed: ...")` before
  showing the dialog; the same `NeoLog.e` was added to the other
  previously silent tab-create catches (`showNoTabs`, `openTab`,
  `openTabInBackground`, `restoreClosedTab`, `duplicateTab`; pop-up and
  import sites already logged).
- **Callers:** `app/.../neo/BrowserRefreshCoordinator.kt` —
  `openReferrerPage` is now `suspend (DownloadEntity, BrowserDownloadInfo)
  -> String?`; `openRefreshTabsForBatch` / `openRefreshTabManually` now
  `suspend`. Existing callers already run in coroutine scopes
  (`MainActivity` `uiScope.launch`, `NeoViewModel.refreshLinkManually`
  `viewModelScope.launch`); the `MainActivity:824` lambda infers suspend
  automatically — no changes needed there.
- **Source consulted:** 1DM refresh threading
  (`~/workspace/research_notes/1dm/FEATURE_MAP.md` §10 — 1DM opens the
  refresh tab via `TabsManager.newTab(activity, ...)` from `BrowserActivity`,
  i.e. the UI thread) + Android docs (`developer.android.com/develop/ui/views/layout/webapps/webview`:
  WebView constructors and most instance methods must run on the UI thread;
  dispatch with `runOnUiThread()` / `Dispatchers.Main`).
- **Tests:** new `app/.../neo/RefreshTabMainThreadTest.kt` — drives
  `host.openRefreshTab` from a plain worker thread (no Looper) via
  `runBlocking`, pumps the Main looper, asserts the tab id is non-null,
  `state.tabCreateFailed` is false, `tabCreateFailedDetail` is null, and
  `host.engineWebView(tabId)` is non-null. `BrowserRefreshCoordinatorTest`
  (5 tests wrapped in `runTest`) and `FulgurisBrowserHandoffTest.hostWithRefresh`
  (manual branch wrapped in `runBlocking`) updated mechanically — suspend
  API only, assertions unchanged.
- **Local verification:** `:app:testDebugUnitTest` 580 tests / 0 failures /
  0 errors / 1 skipped — incl. `RefreshTabMainThreadTest` 1/0,
  `BrowserRefreshCoordinatorTest` 12/0, `FulgurisBrowserHandoffTest` 52/0,
  `PopupTabFailureTest` 2/0.

### F09 — transport (P0, zero bytes in run 4): probe alignment + UA guarantee + redacted logging

All three sub-fixes (the row's UA was never proven missing, so the fix
verifies rather than assumes — see tests):

- **(a) Probe client aligned with the download client.**
  `core-network/.../DownloadHttpClient.kt` — `createProbeClient` is now
  `.protocols(listOf(Protocol.HTTP_1_1))` (the download client is
  HTTP/1.1-only and reaches the server; the probe used default protocols
  incl. HTTP/2 and threw). `NetworkModule.kt` comments updated to match.
  Source: OkHttp docs + the run-4 curl evidence in this doc (thinkbroadband
  403s non-browser UAs, 200/206 for browser/curl/okhttp UA); 1DM has no
  probe gate (`FEATURE_MAP.md` §9.2/§11), so this is NeoDM-only engineering.
- **(b) Browser UA guaranteed on probe/transfer.**
  New `core-runtime/.../BrowserUserAgentProvider.kt` (`fun interface`,
  `userAgent(): String?`). `core-engine/.../HeaderProfiles.kt` —
  `headersFor` gains `fallbackUserAgent: String? = null`; precedence is
  row UA → rule `uaProfile` → stored page UA (kept, case-insensitive) →
  fallback; existing behaviour unchanged when a row/rule UA exists.
  `core-engine/.../EngineImpl.kt` — new ctor param
  `browserUserAgentProvider: BrowserUserAgentProvider? = null`; `headersFor`
  passes `runCatching { browserUserAgentProvider?.userAgent() }.getOrNull()`
  as the fallback. `core-engine/.../di/EngineModule.kt` —
  `@BindsOptionalOf optionalBrowserUserAgentProvider()`; `provideDownloadEngine`
  takes `Optional<BrowserUserAgentProvider>` and passes it to `EngineImpl`
  and the mirror-probe headers lambda. `app/.../browser/AppBrowserUserAgentProvider.kt`
  (new, `@Singleton`) caches `WebSettings.getDefaultUserAgent(context)`
  lazily (Android docs state no UI-thread requirement for that call, unlike
  `setDefaultZoom`), falling back to
  `FulgurisBrowserHost.DESKTOP_USER_AGENT`; bound in `app/.../AppModule.kt`.
- **(c) Redacted request/response logging.**
  `core-runtime/.../HealLog.kt` — new optional ctor param
  `logcat: ((tag: String, message: String) -> Unit)? = null` plus
  `logDiagnostic(tag, message)` (redact second pass, never throws, no-op
  in tests); `RuntimeModule.provideHealLog` wires
  `logcat = { tag, message -> Log.i(tag, message) }`.
  `core-network/.../ProbeClient.kt` — `ProbeResult.httpStatus: Int? = null`
  (last param, defaulted). `core-network/.../OkHttpProbeClient.kt` —
  `buildResult` sets `httpStatus`; `failureResult` carries it at every
  response-received site (redirect-no-Location, 21st hop, immediate loop,
  HEAD non-2xx, non-2xx); transport/TLS/proxy failures stay null.
  `core-engine/.../EngineImpl.kt` — `probeFor` logs
  `NeoDM/probe host=<host> status=<status|none> reason=<reason|ok>
  ua=<present|absent>` (host only, never URL); `probeWithRetry`'s catch logs
  the exception class/message (the exact datum missing from run 4);
  `downloadAttempt` (single-stream) logs `NeoDM/transfer host=… status=…
  ua=…` on open and on `IOException`, with the headers built inside the
  inner `try` so a headers failure keeps the old `ioFailure` routing.
- **Test edits forced by the API change (assertions untouched):**
  `core-runtime/.../HealLogTest.kt` — two `HealLog { … }` trailing-lambda
  constructions no longer compile now that `HealLog` has a second defaulted
  ctor param (SAM inference binds the lambda to the wrong parameter);
  changed to explicit `HealLog(sink = HealLogSink { … })`. Same lambdas,
  same assertions.
- **Test-design fix (this lane's own new test):** the new
  `probe carries the browser UA when the row has none` test first used
  `srv().url("ua-fallback")` — the fake harness 404s unknown scenarios, so
  the transfer could never complete and the test burned its 120 s
  `awaitStatus` timeout. Fixed to `srv().url("range-ok")` (a served
  scenario); no production code changed for this.
- **Tests:** new `core-engine/.../HeaderProfilesTest.kt` (5 tests — null row
  UA → browser fallback; no fallback → no UA key; row UA wins; rule UA
  wins; stored page UA kept over fallback). `core-network/.../ProbeTest.kt`
  (+3 — 206 records `httpStatus=206`; 403 records 403 + `FORBIDDEN`;
  transport IOException → null status + `NETWORK_ERROR`).
  `core-network/.../NetworkModuleTest.kt` (+1 — probe client is HTTP/1.1-only).
  `core-engine/.../RetryHarnessTest.kt` (+2 — 403 single-stream transfer
  enters REFRESHING_LINK and calls the refresher; probe carries the browser
  UA when the row has none). `EngineTestKit` passes the provider through.
- **Local verification:** `:core-network:testDebugUnitTest` 72/0;
  `:core-runtime:testDebugUnitTest` 96/0; `:core-engine:testDebugUnitTest`
  481 tests / 3 failures / 67 skipped — the 3 failures are pre-existing
  tests that all pass in isolation on this tree and fail only under the
  full-suite load on this VM (see note below); `:app:testDebugUnitTest`
  580/0 (1 skipped).

### Menu description collision (P2, app hardening for flow 10)

- **Fix:** `app/.../ui/screens/BrowserScreen.kt:251` and `:301` —
  contentDescription `"Menu"` → `"Browser menu"` (exact string Lane C
  taps). `TabSwitcherScreen.kt:168` untouched (different screen). No test
  referenced `"Menu"`.
- **Local verification:** covered by the `:app:testDebugUnitTest` 580/0 run
  above; `:app:assembleDebug` BUILD SUCCESSFUL (2m 45s).

### Environment notes (verification, not product)

- Gradle daemon connections failed repeatedly until the lane adopted Lane A's
  flags (`JAVA_TOOL_OPTIONS` / `GRADLE_OPTS =
  -Djava.net.preferIPv4Stack=true`): fresh daemons started but the client
  failed the daemon token handshake (`Peer did not prove it holds the
  expected connection token`) against stale registry entries. With the IPv4
  flags, daemon connection works.
- `~/.gradle/caches/9.9.2/fileHashes/fileHashes.bin` went corrupt (a killed
  run mid-write); deleted while no Gradle process was running (after a VM
  restart cleared all daemons) and the cache rebuilt itself.
- Full-suite flakes (all pass targeted, all pre-existing tests, none touched
  by this lane's production changes): `RetryHarnessTest.forbidden-all-connections`
  (LinkExpired event lost in the collector-cancel race — the row reached
  REFRESHING_LINK/LINK_EXPIRED but the event flow was cancelled before
  delivery under load; passed 28/0 in the targeted class run),
  `SmartResumeTest` (180 s timeout under load; passes 4/0 targeted),
  `SpeedLimiterHarnessTest.global cap` (measured 8.97 MiB/s vs 8 MiB/s cap,
  ratio 1.121 vs 0.90–1.10 band — throughput measurement under CPU
  contention; passes 15/0 targeted, 1 skipped). The full `:core-engine`
  run executed under load averages up to 9.6 with ~550 MB free RAM and
  parallel lanes testing.
- `ci.yml` untouched (md5 `2d120c1f5a1db367e3f529162310bd91`, re-verified).
  Workflow + flow YAMLs parse. No `strings.xml` change, so no
  `fd-test-res.ap_` fixture regeneration was needed.

### Merge dependency (parent attention)

- Flows 06/07/08/10 tap `"Browser menu"` (Lane C's batch, same push) —
  this lane's rename supplies it. The app batch and the flow batch must go
  in the SAME push; do not push Lane B alone.
