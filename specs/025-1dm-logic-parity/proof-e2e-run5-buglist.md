# E2E run 5 — bug list (proof)

- **Run:** CI `47205591831`, push `8e8fcdb7` (CI-fix-30 batch), 2026-12-04 ~02:28–02:42 PKT.
- **Artifacts:** `~/workspace/e2e-run5/` (`results.txt`, `logcat.txt`, per-flow `logcat-<flow>.txt`,
  `maestro/*.console.log` + `*.xml`, per-flow `maestro/2026-12-03_21*/<flow>/commands.json`,
  `logs/maestro.log`, `screen-hierarchy/*.json`, `screenshots/*.png`, `screenshot-after-*.png`,
  `launch.png`).
- **CI twin:** run `47205591920` **SUCCESS** (first green CI this cycle) — no CI failure to fix; this
  batch is E2E-only.
- **Workflow:** `.github/workflows/emulator-smoke.yml` (Maestro 2.13.0, `timeout-minutes: 60`).

## Summary

| Flow | Result | Root cause (one line) | Class | Severity | Fix owner |
|---|---|---|---|---|---|
| Stage 1 | PASS | — | — | — | — |
| 01 onboarding | PASS | — | — | — | — |
| 02 browse | PASS | — | — | — | — |
| 03 add-download | FAIL | **F12 (new, app P0):** duplicate DownloadListener hand-off re-opens the editor after the download fails | (a) app | P0 | App |
| 04 tab-survival | PASS | S-5 fix works | — | — | — |
| 05 search | PASS | S-5 fix works | — | — | — |
| 06 tabs | FAIL | S-11 (new, flow + app hardening): `inputText` appends to the uncleared omnibox → mangled URL `https://https//www.wikipedia.orgexample.com/` → `ERR_NAME_NOT_RESOLVED` | (b) flow + (a) app | P2 | Flow + app |
| 07 bookmarks-history | PASS | S-8 fix works | — | — | — |
| 08 downloads-manage | FAIL | **F12** (same re-opened editor; `^Browser menu$` unreachable) | (a) app | P0 | App |
| 09 download-detail | FAIL | **F12** (same re-opened editor; `^Downloads$` unreachable) | (a) app | P0 | App |
| 10 sniffer | PASS | S-9 fix works | — | — | — |
| 11 scheduler | PASS | S-6 fix works | — | — | — |
| 12 queues | PASS | S-6 fix works | — | — | — |
| 13 storage | PASS | UI-4 fix verified | — | — | — |
| 14 settings | PASS | S-6 fix works | — | — | — |
| 15 help-diagnostics | FAIL | S-12 (new, flow): `PROBE_TRANSPORT_FAILED` assert is cross-session — `clearState` wipes HealLog every flow, and flow 15's own session never runs a probe | (b) flow | P2 | Flow |
| F09-P0 | STILL OPEN | Probe throws `NetworkOnMainThreadException` (probe runs on Main); transfer then gets `403`; zero bytes in the whole run | (a) app | P0 | App |

- **Crashes: zero.** `grep -c "FATAL EXCEPTION" logcat.txt` = **0** across all 15 flows + stage 1.
- **10/15 flows pass** (run 4: 8/15; run 3: 4/15) — steady improvement, all of it in the
  flow-script fixes landing (S-5/S-6/S-8/S-9) and the F11 fix (no "Couldn't open tab" dialog
  anywhere in run 5).
- **Fixed since run 4 (proven):** F11 (no `Couldn't open tab` dialog, no
  `WebView cannot be initialized on a thread that has no Looper` in run-5 logcat); F08b IME
  (no uppercased URL — the typed URL reaches the WebView intact in flow 06's hierarchy);
  S-5/S-6/S-8/S-9 (flows 04/05/07/10/11/12/14 pass).
- **Shared app causes (not a cascade):** F12 is one shared cause for 03/08/09 (same re-opened
  editor, same trigger); F09 is the shared download failure underneath. S-11/S-12 are
  independent per-flow causes.
- **What passed and what it proves:** stage 1 + 01/02 launch + browse; 04 tab survival;
  05 search; 07 bookmarks + history; 10 sniffer (Grabber flow); 11 Scheduler; 12 Queues;
  13 Storage (UI-4 fix verified); 14 Settings. The download hand-off still works (Added in
  03/08/09); the transfer still does not (see F09 below).

## F12 — duplicate DownloadListener hand-off re-opens the editor (new, app P0; flows 03/08/09)

- **Failure lines:** 03: `Element not found: Text matching regex: ^Downloads$`; 08:
  `Element not found: Text matching regex: ^Browser menu$`; 09: same as 03. All three
  failure-step hierarchies show the download editor dialog still open (`Download`,
  `1MB.zip · application/zip · 1.0 MB`, `Name`, `Folder`, `Cancel`, `Start`) with no
  bottom nav or toolbar reachable underneath it.
- **Timeline (identical in all three flows — flow 03, logcat-03):**
  - `21:30:59.476` `Download hand-off: https://download.thinkbroadband.com/1MB.zip`
  - `21:30:59.483` `Download hand-off: editor for …`
  - `21:31:03.628` `Added: 1MB.zip (ZIP)` (Start tapped, download enqueued)
  - `21:31:03.636` probe `NetworkOnMainThreadException` (see F09)
  - `21:31:03.726` `Started: 1MB.zip`
  - `21:31:04.166` transfer `status=403`
  - `21:31:04.207` `1MB.zip: Running → Waiting`
  - `21:31:04.763` `Download hand-off: https://download.thinkbroadband.com/1MB.zip` (SECOND time)
  - `21:31:04.767` `Download hand-off: editor for …` (editor RE-OPENED, ~0.55 s after the failure)
- **Root cause (mechanism to be proven from code by Lane A):** the WebView's
  `DownloadListener.onDownloadStart` fires a second time for the same URL shortly after the
  download fails. **Lane C refinement (verified): it is a NEW TAB, not a same-tab re-fire**
  — in all three flows the 403 is followed ~23 ms later by `Fulguris: New tab` + `loadUrl:
  https://download.thinkbroadband.com/1MB.zip` in the fresh tab, then the intercept/sniffer
  pipeline, then `Final MIME type… Downloading: 1MB.zip` → second hand-off. This rules out
  the "tab regains focus / same-tab re-fire" candidates. What app code opens that tab is
  Lane A's to pin (no Maestro command runs at that moment). What re-triggers it is NOT
  yet proven — candidates: the failure path opens a refresh/retry tab with the URL; the
  engine's failure callback re-fires the hand-off. The fix must stop the second hand-off
  from re-opening the editor: dedupe by URL while a download for it is active/recently
  failed, and/or navigate the WebView away from the file URL after the first hand-off so
  the listener cannot re-fire.
- **1DM reference:** check 1DM's DownloadListener/hand-off for dedupe (FEATURE_MAP §9,
  DECOMPILE.md) — 1DM's hand-off has NO silent gate, but whether it guards a second
  `onDownloadStart` for the same URL is the question Lane A must answer from source.
- **Fix (app):** Lane A. Until F12 is fixed, flows 03/08/09 cannot pass no matter what the
  transfer does — the re-opened editor blocks every downstream tap.

## F09 — probe on Main + transfer 403 (app P0; still open)

- **Evidence (parent-verified from logcat.txt, 3 identical occurrences in flows 03/08/09):**
  - `NeoDM/probe: host=download.thinkbroadband.com status=none reason=EXCEPTION
    exception=NetworkOnMainThreadException: null` — the probe performs network I/O on the
    Main thread. The probe never executes a real request in run 5, so the CI-fix-30
    HTTP/1.1-only probe change was never exercised.
  - `NeoDM/transfer: host=download.thinkbroadband.com status=403 ua=present` — the
    fall-through transfer (unknown size, after the probe exception) receives HTTP 403.
  - Only 3 `NeoDM/download: Added:` lines in the whole run (one per download flow);
    **zero bytes transferred**.
- **Call chain (to be pinned by Lane A):** `EngineImpl.kt:2131` calls `probeWithRetry(...)`
  inside a suspend function — find who calls that function and on which dispatcher. The
  probe does blocking OkHttp `execute()` on the calling thread, so if the caller is Main,
  the probe throws before any I/O.
- **The 403 is NOT yet explained.** Hypotheses Lane A must test (in order):
  1. The transfer client still negotiates HTTP/2 while the probe was made HTTP/1.1-only —
     the server edge may 403 HTTP/2 (check what the transfer client sends vs the probe).
  2. A request-header difference vs curl (curl gets 200 from this network): missing
     `Accept`, `Accept-Encoding`, `Range`/`If-Range` handling, or the UA string itself.
  3. The emulator's egress path (GitHub runner NAT/proxy) is 403'd by the host's bot-guard
     while this VM's IP is not — i.e. emulator-network-level, not app-level. Test: the
     same transfer against the second host (pdf995, flow 08) never ran because F12 blocked
     it; if both hosts 403, it points at the network, not the host.
  - If the 403 source cannot be proven statically, Lane A must add response-header/body
    logging so run 6 identifies it — and say so honestly instead of guessing.
- **Fix (app):** Lane A — (a) probe I/O off Main (Dispatchers.IO / engine worker thread);
  (b) the 403, once its source is known.

## Flow 06 — tabs — S-11 + app hardening (flow P2)

- **Failure line:** `Assertion is false: "Wikipedia" is visible` (1m 47s).
- **What the app showed:** failure hierarchy shows the tab on an error page:
  `The webpage at https://https//www.wikipedia.orgexample.com/ could not be loaded
  because: net::ERR_NAME_NOT_RESOLVED` — the submitted URL concatenates the Wikipedia
  URL and the previous `example.com` URL.
- **Root cause:** the S-7 fix (run 4) taps the truncated omnibox text `^https://examp.*$`,
  which focuses the field WITH the old URL still in it; the flow's next `inputText:
  "https://www.wikipedia.org"` appends instead of replacing (Maestro `inputText` does not
  clear the field). The app then submits the concatenated URL.
- **Fix (flow):** Lane B — clear the omnibox before typing (e.g. `eraseText` with enough
  characters, or select-all + delete) and assert the field text before pressing enter.
- **App hardening (Lane A):** check whether 1DM's omnibox selects all text on focus
  (standard browser behaviour — Chrome selects the whole URL on tap). If 1DM does, NeoDM
  should too; typing then replaces instead of appending, and this class of flow bug
  cannot recur.

## Flow 15 — help-diagnostics — S-12 (flow P2)

- **Failure line:** `No visible element found: "PROBE_TRANSPORT_FAILED"`.
- **What the app showed:** failure hierarchy shows the Diagnostics screen rendering
  correctly — `No rebuilds`, `Export diagnostics`, and heal entries `MODULE_START`
  (feature-extractor, feature-browser, core-engine — `START — RECOVERED`) +
  `DOCTOR_HEALTH_CHECK` (`CHECK — HEALTHY`). No `PROBE_TRANSPORT_FAILED` entry exists.
- **Root cause:** the assert is cross-session by design and can never pass. `PROBE_TRANSPORT_FAILED`
  is logged by `EngineImpl.kt:2161` in the probe fall-through path — i.e. only when a probe
  fails. But every flow launches with `clearState`, which wipes the HealLog store, so flow
  15's Diagnostics screen can only show entries from flow 15's own session — and flow 15
  never runs a probe. This is the CI-fix-30 caveat coming true, with a stronger mechanism
  than predicted: the entry cannot exist regardless of whether F09 is fixed.
- **Fix (flow):** Lane B — assert the entries flow 15's own session produces
  (`MODULE_START` / `DOCTOR_HEALTH_CHECK`), or make the probe-entry assert conditional on
  a probe having run in this session. Do NOT weaken it to "assert anything is visible" —
  the screen must still prove its heal list renders.

## UI defects

- Pending Lane C's screenshot hunt (all `screenshot-after-*.png` + per-step shots, the way
  the owner would look at his phone: overlap, glitches, gaps, spacing, clipped text).
  This section is filled in when Lane C reports.

## Fix batch (CI-fix-31) — pending

- Filled in when Lanes A/B/C report: per-bug fix (file + change + source consulted),
  local verification counts, ready-for-push confirmation.

### Lane B — flow scripts (Emulator team, 2026-12-04 ~03:30–04:00 PKT)

Scope: `.maestro/` flow YAMLs only. No app code changed, no push, no CI run, no
SSH/VPS. Ready for ONE push with Lane A.

#### S-11 — flow 06, omnibox append (P2)

- **File:** `.maestro/06-tabs.yaml` (steps + header).
- **Change:** after the S-7 tap on `^https://examp.*$`, the flow now taps at the
  field's RIGHT edge (`point: "99%, 50%"`), erases the whole field
  (`- eraseText: 64`), proves it empty (`assertVisible: "Search or type a URL"` —
  the page-variant placeholder, rendered only when the field is empty), then
  types `https://www.wikipedia.org` and asserts the exact field text before Enter
  (`assertVisible: "^https://www\\.wikipedia\\.org$"` + `assertNotVisible:
  "^https://examp.*$"`). A conditional 1-char tail guard (`runFlow when visible:
  "^/$"` → re-tap at 99% + erase again) covers the case where the cursor lands
  one glyph short of the end.
- **Why this shape (proven, not guessed):** run-5's failure hierarchy shows the
  EditText node holding the full `"https://example.com/"` with bounds
  `[122,62][218,110]`, and the submitted URL
  `https://https//www.wikipedia.orgexample.com/` proves the centre tap left the
  cursor after `"https://"` — i.e. the tap places the cursor where it lands and
  the in-code select-all (OmniboxBar.kt:348) does not survive to typing time, so
  `eraseText` (which deletes only BEFORE the cursor) must run with the cursor at
  the END. `eraseText` verified against the Maestro command reference (erases N
  chars from the focused field; default 50; `- eraseText: 5` / `characters:` map
  form). `pressKey: moveEnd` was NOT used — its support in Maestro 2.13.0 could
  not be verified from the official docs, so it stays out. The header's run-4
  "truncated node text" diagnosis was corrected: the node text is the FULL URL
  (the run-4 tap failed on the trailing slash + Maestro full-match, not
  truncation).
- **Residual risk (stated, not hidden):** the full-URL assert depends on the
  node text being the full field text when focused — proven for the unfocused
  state by the run-5 hierarchy; if run 6 shows it truncated when focused, the
  assert fails loudly at the clear step and the fix is to relax it to a prefix
  regex. The 99% tap + tail guard make a leftover tail unlikely, not impossible.

#### S-12 — flow 15, cross-session heal assert (P2)

- **File:** `.maestro/15-help-diagnostics.yaml` (steps + header).
- **Change:** the `PROBE_TRANSPORT_FAILED` scroll + asserts are replaced with the
  entries flow 15's own session logs: `MODULE_START` (assert + detail
  `.*START — RECOVERED.*`) and `DOCTOR_HEALTH_CHECK` (assert + module
  `core-runtime`), each scrolled into view with the established centerElement
  pattern. The screen still has to prove its heal list renders (event + module +
  detail nodes), not just that anything is visible. The header now records the
  trap: NEVER assert a probe entry here (clearState wipes HealLog every flow;
  flow 15 never runs a probe) and NEVER assert the empty state.
- **Source consulted:** `Supervisor.kt:217` logs `MODULE_START` per module at every
  launch; `Doctor.kt:113` logs `DOCTOR_HEALTH_CHECK` unconditionally in
  `runAtStartup()`; `SelfHealActivityScreen.kt` `HealLogRowCard` renders event,
  module and `action — outcome` as separate nodes; run-5's failure hierarchy
  showed both entries present in flow 15's own session.

#### Flows 03/08/09 hardening — F12 editor-close wait (P2)

- **Files:** `.maestro/03-direct-download.yaml` (1×), `.maestro/08-downloads-manage.yaml`
  (2× — after each Start), `.maestro/09-download-detail.yaml` (1×).
- **Change (identical at all 4 sites):** after tapping `Start`, before the
  warn-dialog block / `Downloads` / `Browser menu` tap:
  `extendedWaitUntil notVisible: "^Start$" timeout: 15000` →
  `waitForAnimationToEnd` → `assertNotVisible: "^Start$"`. No sleeps; the wait
  is bounded so a stuck or re-opened editor fails loudly at the close step.
  The settle + re-assert catches a fast re-open (run 5: ~0.55 s after the
  failure). `^Start$` is editor-only in these flows: the confirm button is
  exactly `"Start"` (DownloadEditorDialog.kt:358; `"Refresh"` only for refresh
  downloads), no `"Start"` node exists on the browser/Downloads screens
  (grep of DownloadsScreen.kt / DownloadDetailScreen.kt), and the warn dialog's
  confirm is `"Download"` — so the wait is safe whether or not the warn dialog
  appears next. This is hardening only: F12's root cause is Lane A's app fix.

#### Regression check — other flows typing into a non-empty omnibox

- Checked every `inputText` in all 15 flows: 02/03/04/05/07/09/10 type into the
  fresh home omnibox (empty, placeholder `"Search Google or type URL"`), 08's
  second download types into a fresh New-tab omnibox, 12 types a queue name
  into an empty dialog field. Flow 06 is the ONLY flow that types a URL into a
  non-empty omnibox — no other flow needed the S-11 fix.

#### Local verification

- All 15 flow YAMLs + `config.yaml` parse via `yaml.safe_load_all`: 2 docs each
  (config + steps), `config.yaml` 1 doc; step counts unchanged except the
  added steps (06: 54, 15: 54, 03: 25, 08: 49, 09: 31). No Maestro run locally
  (no KVM) — the next E2E run after the push is the verdict.
- **Lane B ready for ONE push (with Lane A).**

### Lane A — app fixes (Dev team, 2026-12-04 ~03:30–04:30 PKT)

Scope: app/engine/fulguris-core code + tests only. No flow YAMLs, no push, no CI
run, no SSH/VPS. No product behaviour changes beyond these fixes; no test
weakening, no assertion changes (two genuine test bugs found by the standalone
compiler/run were fixed in the TEST and in the queue, not weakened — see below).

#### F12 — duplicate hand-off re-opens the editor (P0, flows 03/08/09)

- **Mechanism (Lane C refinement, verified from code):** a NEW TAB, not a
  same-tab re-fire. Transfer 403 → `enterRefreshingLink` (`EngineImpl.kt:5780`)
  → `LinkRefresher.refresh()` → `BrowserRefreshCoordinator.refresh()` →
  `openReferrerPage` (`MainActivity.kt:824-827`) → `FulgurisBrowserHost.openRefreshTab()`.
  The row's referrer IS the file URL here (direct-navigation download), so the
  "referer page" is the file URL itself. Root cause of the miss:
  `openRefreshTab` used `tabsManager.newTab(...)` → `newTabAt` only inserts into
  the list, never switches current tab (`TabsManager.kt:643-683`); `resolveDownload`
  resolves the session by `currentTab()`'s id, still the OLD tab →
  `sessionForTab(oldId)` = null → the refresh capture was treated as a brand-new
  download → editor re-opened.
- **Fix (3 parts):**
  1. `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` —
     `openRefreshTab` now switches to the refresh tab via
     `tabsManager.tabChanged(tabsManager.indexOfTab(created), false, false)` in
     the Main block (the same host pattern `openTab` uses).
  2. `app/src/main/java/com/dreamsofts/neodm/neo/BrowserRefreshCoordinator.kt` —
     new `sessionForUrl(url)`: finds the session whose attachment `info.url ==
     url` on any tab; `resolveDownload` falls back to it when the tab lookup
     misses, passing `session.tabId` (not currentTab's id) to
     `resolveRefreshCapture`.
  3. Same file, `resolveDownload` — editor-open dedupe: if
     `state.downloadEditorTarget?.url == request.url`, log and return. Session
     check stays FIRST so a pending engine refresh never starves behind the
     dedupe.
- **Source consulted:** 1DM `FEATURE_MAP.md` §9.1 (no dedupe guard in 1DM's
  `onDownloadStartResolved`) and §10 (referer tab opens WITH the DownloadInfo
  attached, manual flow). 1DM has no silent-consume AUTO refresh; the
  session-guard is NeoDM's own design, so the guard fix is NeoDM's own addition,
  not a 1DM divergence.
- **Tests:** `BrowserRefreshCoordinatorTest` +3 (`sessionForUrlFindsSessionOnAnotherTab`,
  `sessionForUrlReturnsNullForUnknownUrl`,
  `sessionForUrlMatchesAttachmentUrlNotReferer`).

#### F09(a) — probe on Main (P0)

- **Chain pinned:** editor Start → `NeoState.startCapture` →
  `NeoViewModel.startCapture` → `viewModelScope.launch` (Main) →
  `DownloadCommands.add` (`automation/.../DownloadCommands.kt:289`, `=
  engine.enqueue(request)`, no dispatcher switch) → `EngineImpl.enqueue:2131` →
  `probeWithRetry` → `probeFor` → `OkHttpProbeClient.probe` → blocking
  `client.newCall(request).execute()` on Main → `NetworkOnMainThreadException`.
  `probeFor`'s direct callers (3290, 4876, 5168, 5187, 5556, 7056) are all worker
  paths already on IO; `probeWithRetry` is the choke point for the Main callers
  (enqueue + standalone `probe()` at 2374).
- **Fix:** `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` —
  in `probeWithRetry`, `withContext(ioDispatcher) { probeFor(...) }` — probe I/O
  (HTTP and FTP branches) now runs on the engine's IO dispatcher regardless of
  caller.
- **Test:** `core-engine/.../CiFix31Test.kt` (new) — probe runs on an IO-pool
  thread (`DefaultDispatcher-worker*`, not the calling thread) via
  `kit.engine.probe` with a recording fake probe.

#### F09(b) — transfer 403 (P0, source still unproven statically)

- **Hypothesis 1 (HTTP/2): DISPROVEN statically** — `DownloadHttpClient.create`
  (transfer) AND `createProbeClient` (probe) are both HTTP/1.1-only since
  CI-fix-30.
- **Hypothesis 2 (header differences vs curl): NOT reproduced from this VM** —
  curl variants against `https://download.thinkbroadband.com/1MB.zip` all got
  200/206: (A) plain curl 200; (B) OkHttp-like (no Accept, `Accept-Encoding:
  identity`, Chrome UA, HTTP/1.1) 200; (C) + `Range: bytes=0-0` 206; (D) +
  `Accept: */*` 200.
- **Remaining leading explanation is hypothesis 3 (emulator-egress bot-guard) —
  unprovable statically. No header changes made on speculation** (owner rule:
  research first, never guess).
- **Fix (diagnostics, so run 6 identifies it):**
  `core-engine/.../EngineImpl.kt` — new `readErrorBodyPrefix(conn)` (≤512 bytes,
  sanitized to printable, truncated to 300 chars) and `logErrorResponse(url,
  status, conn, bodyPrefix)` (safe header allowlist only — Server, Content-Type,
  Content-Length, Retry-After — never Set-Cookie/Authorization/WWW-Authenticate —
  plus body prefix, via `healLog.logDiagnostic("NeoDM/transfer", …)`). Called for
  every non-2xx in `downloadAttempt` (single-stream, run 5's path),
  `segmentAttempt`, and `fetchSegmentSlice`. In the segment paths the prefix is
  read ONCE right after `val status = conn.status` and shared between the log and
  the `connection_limit` evidence check (a second read would see an empty
  stream). `connectionLimitNamed` removed as now-unused; its FR-004 rationale
  moved into `readErrorBodyPrefix`'s KDoc. Precedent: the segment path already
  read 512 bytes of a 403 body for the `connection_limit` signal.
- **Test:** `CiFix31Test` — error transfer logs status/headers/body via fake
  successful probe + `disk-full` scenario (507, body `simulated_disk_full…`),
  polling recorded diagnostics with 60 s timeout and failing if the row FAILs
  first.

#### S-11 / flow-06 — omnibox select-all (P2)

- **1DM does select all:** decompiled `BrowserActivity.java:2887`,
  `expandSearchBar()` calls `this.mSearch.selectAll()` (unless a pref is set).
- **NeoDM's select-all EXISTS** (`OmniboxBar.kt`, `onFocusChanged` →
  `field.copy(selection = TextRange(0, field.text.length))`, file mtime
  2026-12-03 16:46 UTC — before run 5's push) **but did not take effect.
  Mechanism:** the tap that gains focus ALSO places the cursor where it lands on
  tap-up, after `onFocusChanged` runs — overwriting the full selection. (Lane C
  also suggested focus-already-held / dropdown-row / recomposition; the
  tap-placement override is the mechanism consistent with the evidence: the field
  was not focused before the tap — dropdown closed — so the tap hit the field,
  centre tap → cursor at offset ~8; the missing `:` in the mangled URL is a
  Maestro/adb input artefact, not app behaviour.) A plain end-append would give
  `https://example.comhttps://www.wikipedia.org`, not the observed string.
- **Fix:** `app/src/main/java/com/neodm/ui/screens/OmniboxBar.kt` — delayed
  re-select on focus gain: capture `textAtFocus`, `scope.launch { delay(150);
  if (focused && field.text == textAtFocus) field = field.copy(selection = full
  range) }`. The text-unchanged guard protects a fast typist; a second tap after
  this still places the cursor (Chrome behaviour — only the focus-gain tap
  selects all). All omniboxes go through the single `OmniboxBar` composable
  (`BrowserScreen.kt:299/375/394`); the `Overlays.kt:235` BasicTextField is the
  Add-download URL field, out of scope.
- **Test:** `BrowserChromeUiTest` + `omnibox tap then typing replaces the URL
  (S-11)` — page state (`state.pageUrl = "https://example.com/"`),
  `performClick()`, `mainClock.advanceTimeBy(200)`, `performTextInput(...)`,
  `assertTextEquals("https://www.wikipedia.org")`. Without the fix this fails
  with the mangled mid-string insert.

#### Session-write serialization (parent decision 2026-12-04)

- **Race (already named in the CI-fix-30 comment):** `TabsManager.saveCurrentSession`
  launched each write on `Dispatchers.IO` (64-thread pool); overlapping saves ran
  concurrently against the SAME temp/backup filenames (interleaved temp writes,
  racing renames) and could delete the only copy of the session file.
- **Fix:** new generic `SessionSaveQueue<T>`
  (`fulguris-core/.../browser/SessionSaveQueue.kt`): single-thread dispatcher
  (`Dispatchers.IO.limitedParallelism(1)`), ONE drain job at a time, coalescing (a
  submit while the drain runs replaces the pending submit — newest wins; a burst
  costs at most two writes; every snapshot is complete so dropping intermediates
  loses nothing), throwing writes logged never fatal, `awaitIdle()` with a
  `yield()` guard against a busy loop in the submit launch/add gap.
  `TabsManager` now holds `internal val sessionSaveQueue =
  SessionSaveQueue<Bundle>()`; `saveCurrentSession` builds the snapshot on the
  caller (Main) thread (WebView.saveState must stay there) and submits only the
  file I/O; `awaitPendingSessionSaves()` delegates to `queue.awaitIdle()`.
  Removed now-unused `iScopeThreadPool`, `activeSessionSaveJobs`, `Job` and
  `Collections` imports.
- **Real bug found while verifying (test caught it, not weakened):** the first
  `pending` slot stored only the snapshot+name, NOT the write lambda — a submit
  arriving mid-drain had its lambda discarded and the drain re-ran the FIRST
  submit's lambda against the newer snapshot (the throwing-write test logged the
  same failure twice and the good write never ran). Fixed in the product:
  `pending` is now a `PendingWrite(snapshot, name, write)` triple and the drain
  carries the pending write with its snapshot. The test's lambdas were also
  corrected to the real two-arg `write: (T, String) -> Unit` signature
  (`{ snap, _ -> ... }` — the first draft used bare `{ ... it ... }`, which does
  not compile against that signature).
- **Tests:** `SessionSaveQueueTest` (new, 4 tests: no-overlap under 32 concurrent
  submits; burst coalesces to newest; awaitIdle; throwing write does not strand
  the queue). **These 4 ran for real: 4/4 PASS** (see verification below).

#### UI-6 — Diagnostics heal-entry cards (P2)

- **Evidence:** `screenshot-after-15-help-diagnostics.png` + step-032 —
  `MODULE_STARTfeature-extrac/tor`: event and module collide with no gap, module
  wraps mid-word. Cause: `HealLogRowCard` in `SelfHealActivityScreen.kt:259` —
  event + module in a `SpaceBetween` Row with no spacing/wrap protection.
- **Research first (owner rule):** standard fix is `Modifier.weight()` +
  `maxLines` + `TextOverflow.Ellipsis` (sources: codegenes.net Compose text-in-Row
  article; Android Developers "Configure text layout").
- **Fix:** `app/src/main/java/com/dreamsofts/neodm/debug/SelfHealActivityScreen.kt` —
  Row uses `Arrangement.spacedBy(12.dp)` + `CenterVertically`; event gets
  `Modifier.weight(1f)`, `maxLines = 1`, `overflow = Ellipsis`; module gets
  `maxLines = 1`, `overflow = Ellipsis`, `softWrap = false`. Imports added:
  `Alignment`, `TextOverflow`.
- **Test:** `app/.../debug/SelfHealActivityScreenTest.kt` (new) — fake
  `HealLogDao` (interface) + `SafeMode` + fake `HealthBus` drive the real screen
  with a `MODULE_START` / `feature-extractor` entry; asserts the event and module
  nodes do not overlap (`event.right <= module.left`) and the module stays on
  one line (its bounds height < the event's).

#### UI-7 — NTP shortcut label clipped (P2)

- **Evidence:** `screenshot-after-07-bookmarks-history.png` shows first tile
  circle "S" clipped at the card's left edge, label `ourceFor…`; shot 01 renders
  whole (Wikipedia/Archive/GitHub/F-Droid). Root cause pinned from artifacts:
  `ShortcutUrls` has 7 built-ins (`NeoState.kt:561`: Wikipedia, Archive, GitHub,
  F-Droid, SourceForge, Mozilla, Ubuntu) + Add = 8 items; flow 07 does `swipe
  LEFT on element ^F-Droid$` (`commands.json` — two swipes in flow 07), revealing
  items 5–8 (SourceForge, Mozilla, Ubuntu, Add). The free-scrolling
  `Row(horizontalScroll(rememberScrollState()))` rests mid-tile (~7–13 px off),
  clipping the first visible tile.
- **Research first (owner rule):** official `rememberSnapFlingBehavior` with
  `SnapPosition.Start` for LazyRow (developer.android.com snapping API;
  composables.com reference). Compose BOM is `2026.04.01` (foundation well past
  1.7), so the API is available.
- **Fix:** `ShortcutRow` in `app/src/main/java/com/neodm/ui/screens/BrowserScreen.kt`
  converted from `Row(horizontalScroll(...))` to `LazyRow(state =
  rememberLazyListState(), flingBehavior =
  rememberSnapFlingBehavior(listState, SnapPosition.Start), modifier =
  testTag("shortcutRow"))` with `items(shortcuts, key = { (_, url) -> url })`,
  the Add tile as `item(key = "add-shortcut")`, and the 6 dp end spacer as
  `item(key = "end-spacer")`. `key(url)` + `LaunchedEffect(url)` favicon loading
  preserved inside items. Imports added: `LazyRow`, `items`,
  `rememberLazyListState`, `rememberSnapFlingBehavior`, `SnapPosition`;
  `horizontalScroll` import removed (`key` import still used at lines 576, 906).
- **Tests:** `BrowserChromeUiTest` + `shortcut row rests tile-aligned after a
  swipe (UI-7)` — two `swipeLeft()` on the `shortcutRow` node, `waitForIdle()`,
  assert SourceForge visible, then assert the leftmost visible label sits at the
  centred half-tile offset from the row's left edge within 1 px (a mid-tile rest
  shifts it left by the offset). The existing C-03 at-rest test was adapted to
  lazy composition (same assertion — no composed fifth tile may start inside the
  row — via `onAllNodesWithText`, which returns an empty list for an uncomposed
  off-screen tile instead of a node with empty bounds).

#### Local verification — PARTIAL, environment-blocked (honest status)

- **Gradle is BLOCKED in this cell — not a code problem.** Every Gradle
  invocation (4 attempts: daemon ×2, `--no-daemon`, `--info`, `--stacktrace`)
  fails identically with `Could not connect to the Gradle daemon` / `Peer did
  not prove it holds the expected connection token`. Root cause proven with a
  two-JVM socket test: localhost TCP between Java processes is intercepted in
  this cell — the client receives the sandbox's canned text (`"muse: Other TCP
  connections is turned off for this assistant. To…"`) instead of the daemon's
  handshake token. Daemon logs at 20:40/21:37 (79 KB / 356 KB) show Gradle ran
  fine on this VM earlier today; all my attempts from 22:55 UTC fail the same
  way, and three other daemons were killed at 22:56:51 — the restriction arrived
  mid-session. **The parent must run the Gradle verification in a cell where it
  works (or on CI/VPS) before the push.** Exact commands:
  `./gradlew :fulguris-core:testDebugUnitTest --tests
  "*SessionSaveQueueTest*"`, `:core-engine:testDebugUnitTest --tests
  "*CiFix31Test*"`, `:app:testDebugUnitTest --tests
  "*BrowserRefreshCoordinatorTest*" --tests "*BrowserChromeUiTest*" --tests
  "*SelfHealActivityScreenTest*"`, then `:app:assembleDebug`.
- **What WAS verified without Gradle (real execution, not a review):**
  - `SessionSaveQueue` + `SessionSaveQueueTest` compiled with the standalone
    Kotlin compiler 2.4.21 (from the Gradle cache) and **ran under JUnitCore:
    4/4 PASS** (0.159 s). This run caught the two genuine bugs above (test
    lambda signature; queue pending-write loss) — both fixed, re-run green.
  - All 12 other changed files were parsed by the same compiler: **0 syntax
    errors**; the 6,383 reported errors are all unresolved-reference /
    type-inference cascades from the missing Android/Compose classpath (expected
    without Gradle). No stale references: `connectionLimitNamed`,
    `iScopeThreadPool`, `activeSessionSaveJobs` have zero remaining references;
    no remaining `horizontalScroll` in `BrowserScreen.kt`.
  - Changed hunks re-read line by line (probe wrap, error-logging call sites,
    F12 session-first ordering + dedupe, tab switch, delayed re-select, LazyRow,
    HealLogRowCard) — all match the intended fix.
- **NOT verified here (needs Gradle):** `CiFix31Test` (2 tests),
  `BrowserRefreshCoordinatorTest` (3 new), `BrowserChromeUiTest` S-11 + UI-7 +
  adapted C-03, `SelfHealActivityScreenTest` (1 test), existing probe/engine
  tests touching the changed paths, and `:app:assembleDebug`. The S-11 test's
  sensitivity (fails without the fix) was also not proven here — the parent's
  Gradle run should confirm it.
- **Lane A is code-complete and ready for ONE push (with Lane B) once the
  parent's Gradle run above is green.** F09's 403 source is still unproven
  statically — run 6's new transfer logging is the identifier.

## Lane C verification + UI hunt (2026-12-04 ~03:30–04:00 PKT)

Independent check of the coordinator's three mechanisms against the run-5 artifacts
(`~/workspace/e2e-run5/`, source at `~/workspace/project-neo/`), plus a full
screenshot review. No code changed.

### (a) F12 — duplicate hand-off: CONFIRMED, with the mechanism narrowed

- **Second hand-off ~0.5 s after Running→Waiting in all three flows** (from the
  per-flow logcats): 03: `Running → Waiting` 21:31:04.207 → 2nd hand-off
  21:31:04.763 (**0.556 s**); 08: 21:36:06.682 → 21:36:07.206 (**0.524 s**);
  09: 21:37:08.370 → 21:37:08.902 (**0.532 s**). Identical pattern in all three.
- **Failure-step hierarchies confirm the editor is open** in all three
  (`step-018` JSONs): `Download`, `1MB.zip`, `Name`, `Folder`, `Cancel`, `Start`
  present; `Downloads` / `Browser menu` absent.
- **Refinement — it is a NEW TAB, not a re-fire in the existing tab.** In all
  three flows the 403 is followed ~23 ms later by `Fulguris: New tab` and a
  `loadUrl: https://download.thinkbroadband.com/1MB.zip` in the fresh tab
  (03: new tab 21:31:04.189, loadUrl 21:31:04.201; 08: 21:36:06.642/06.656;
  09: 21:37:08.343/08.353), then `shouldInterceptRequest` + sniffer pipeline
  for the same URL, then `Final MIME type for display: application/zip` /
  `Downloading: 1MB.zip` and the second `onDownloadStart` → hand-off. This
  rules out the buglist's "tab regains focus / same-tab re-fire" candidates:
  something in the app opens a new tab and loads the file URL again right
  after the transfer 403s. **What app code opens that tab is Lane A's to pin
  from source** (no Maestro command runs at that moment — the console log
  shows no command issued between the 403 and the new tab).
- Verdict: **CONFIRMED** — duplicate hand-off is real, editor re-open blocks
  03/08/09, timing as stated; mechanism narrowed to new-tab + URL reload.

### (b) S-11 — flow 06 mangled URL: CONFIRMED, with two corrections

- **Hierarchy confirms the loaded URL and error:** failure hierarchy
  (`step-034-assertCondition-Wikipedia.json`) shows the error page with
  `https://https//www.wikipedia.orgexample.com/` and
  `net::ERR_NAME_NOT_RESOLVED`; `Wikipedia` text absent.
- **Flow file confirms no clear step:** `.maestro/06-tabs.yaml` lines 176–179 —
  `tapOn: "^https://examp.*$"` followed immediately by
  `inputText: "https://www.wikipedia.org"`, no `eraseText`/`clearText`.
  Executed `commands.json` confirms it: only two `inputText` commands in the
  whole flow, no erase/clear anywhere.
- **Correction 1 — the yaml's premise is false in practice.** The yaml comment
  (lines 41–44) claims "Focus selects all (OmniboxBar.kt: 'Select all on
  focus…'), so inputText after the tap replaces the URL". The select-all code
  exists (`OmniboxBar.kt:338–349`, `onFocusChanged` →
  `field.copy(selection = TextRange(0, field.text.length))`) but the run-5
  result proves it did **not** take effect here — the typed text did not
  replace the field content. Why it didn't (tap landed on the history-dropdown
  row instead of the field, focus already held, selection reset by a
  recomposition) is Lane A's to pin from code. The flow fix (clear before
  typing) stands regardless; the app hardening (select-all on focus) needs to
  be verified against what actually happened, not the code comment.
- **Correction 2 — "appends" is loose wording.** A plain end-append would give
  `https://example.comhttps://www.wikipedia.org`. The observed URL
  (`https://https//www.wikipedia.orgexample.com/`) is an insertion mid-string
  that also drops a `:`. Exact cursor mechanics are not derivable from the
  artifacts; the mechanism is "typed into the uncleared field", not strictly
  "appended".
- Verdict: **CONFIRMED** in substance (uncleared field + no clear step →
  mangled URL → `ERR_NAME_NOT_RESOLVED`); **CORRECTED** on the select-all
  premise and the "appends" wording.

### (c) S-12 — flow 15 cross-session assert: CONFIRMED

- **Hierarchy confirms the screen state:** failure hierarchy
  (`step-032-scrollUntilVisible-PROBE_TRANSPORT_FAILE.json`) shows
  `MODULE_START` (feature-extractor, feature-browser, core-engine —
  `START — RECOVERED`) + `DOCTOR_HEALTH_CHECK` (`CHECK — HEALTHY`), `No
  rebuilds`, `Export diagnostics`; no `PROBE_TRANSPORT_FAILED` anywhere.
- **clearState wipes the store:** every flow launches with `clearState: true`
  (`.maestro/15-help-diagnostics.yaml:120`; same in 01/02/03). HealLog is
  Room-backed — `HealLogDao` → `heal_log` table in `neodm.db`
  (`DataModule.kt:70`, `Room.databaseBuilder(…, "neodm.db")`), and the
  Diagnostics screen reads `healLogDao.observeRecent(100)`. Maestro
  `clearState` wipes app data including that DB, so flow 15 can only show its
  own session's entries. The flow file contradicts itself here: its header
  comment (lines 62–66) claims "entries from flows 03/08/09 are on the list
  by the time this flow runs" while its own `launchApp` has `clearState: true`.
- **Flow 15's session runs no probe:** `logcat-15-help-diagnostics.txt`
  contains zero probe/transfer lines.
- **Nuance (checked, does not change the verdict):** the entry *was* written
  in the 03/08/09 sessions per the code path — the probe throws
  `NetworkOnMainThreadException`, `probeWithRetry` catches it, logs
  `PROBE_FAILED`/`EXCEPTION` (EngineImpl.kt:7520) and returns `null`, and the
  fall-through at EngineImpl.kt:2140–2161 then logs `PROBE_TRANSPORT_FAILED`
  (`probe == null` → reason defaults to `NETWORK_ERROR`). So the entry
  existed and was wiped — the cross-session mechanism is exactly as the
  buglist states. (HealLog writes go to Room only, never logcat, so
  `grep -c PROBE_TRANSPORT_FAILED logcat.txt` = 0 is expected either way and
  proves nothing on its own.)
- Verdict: **CONFIRMED** — the assert can never pass as written; flow fix
  (assert own-session entries) stands.

### UI/UX hunt — 21 screenshots reviewed

All `screenshot-after-*.png` (15) + `launch.png` + the 5 per-step screenshots
in `maestro/2026-12-03_21*/<flow>/screenshots/`. All are 320×640, so fine
detail below ~2 px cannot be ruled out from these shots; both defects below
are visible at this resolution and were confirmed by pixel measurement
(UI-7) and source (UI-6). The `Debug: Download Health Self heal` strip on
browser screens is intentional dev UI in this build, not reported.

**New defects:**

- **UI-6 (new, P2, app UI): Diagnostics heal-entry cards — event and module
  names collide and the module wraps mid-word.** `screenshot-after-15-help-diagnostics.png`
  and per-step `step-032-…-PROBE_TRANSPORT_FAILE.png`, every entry card:
  `MODULE_STARTfeature-extrac` / `tor` (feature-extractor),
  `MODULE_STARTfeature-browse` / `r` (feature-browser),
  `DOCTOR_HEALTH_CHECKcore-runti` / `me` (core-runtime) — no gap between
  event and module, module breaks mid-word onto a second line. Only
  `MODULE_START core-engine` fits on one line. Cause in source:
  `SelfHealActivityScreen.kt` `HealLogRowCard` puts event + module in a `Row`
  with `SpaceBetween` and no spacing, weight, or wrap protection. Fix owner:
  app UI code (that composable — e.g. stack module under event, or cap the
  event width with ellipsis).
- **UI-7 (new, P2, app UI): NTP first shortcut label clipped at the card's
  left edge.** `screenshot-after-07-bookmarks-history.png`, shortcuts card:
  the first tile's label renders as `ourceFor…` — the leading `S` of
  `SourceForge` is cut off at the card's left edge (pixel measurement: label
  text starts at x≈12, card edge at x≈21; label centre ≈13 px left of its
  tile centre, while the `S` circle sits ~7 px left of tile centre — the row
  is offset left, exact sub-cause for Lane A: persisted scroll offset vs
  layout). The same row in `screenshot-after-01` renders all four labels
  whole (`Wikipedia`, `Archive`, `GitHub`, `F-Droid`), so this is flow-07
  state, not the row design. Fix owner: app UI code
  (`BrowserScreen.kt` `ShortcutRow`).

**Checked and clear (not defects):**

- Editor dialog (03/08/09 + per-step shots): the `Share` / `Copy link`
  second chip row shows only its tops below `Check URL` / `Paste` / `Open`.
  Verified in source (`DownloadEditorDialog.kt` — the link-actions `FlowRow`
  holds five chips; the content `Column` is `verticalScroll`): the row is
  cut by the scroll viewport and reachable by scrolling — a normal scroll
  hint, not a clipped control. Layout otherwise clean.
- `launch.png` onboarding step 1, shots 02/04 example.com, 05 Google
  results, 06 error page (`Couldn't load this page`, centred, `Retry`
  button — clean), 10 Grabber, 11 Scheduler, 12 Queues, 13 Storage,
  14 Debug logs: no overlap, glitch, gap, spacing, or clipped text beyond
  normal scroll folds (NTP second card row, Scheduler `Data cap` toggle,
  Queues third card, Debug-logs module chip `d…` half-visible at the right
  edge of a scrollable chip row — all ordinary scrollable content).
- **UI-4 stays CLOSED** — shot 13 still shows the muted
  `No downloaded files yet.` line under `Biggest files`.
- **UI-5 still UNVERIFIED, not re-reported as a defect** — flow 09 is
  blocked by F12 in run 5 (was F11 in run 4), so the Download detail screen
  and its `0 MB / 0 MB` row were never reached again.


## Coordinator verification — final (2026-12-04, CI-fix-31)

All three lanes complete. Coordinator verification of the fix batch found
**3 test failures** (37-test scoped run); all three are now fixed and the
scoped run is green. **No CI failure this cycle** (CI 47205591920 GREEN) —
this batch is E2E-only. Tree is ready for ONE push.

### The 3 failures and their fixes

1. **C-03 (`BrowserChromeUiTest`, test-only).** `performScrollTo()` on
   `SourceForge` failed — with the LazyRow an off-screen tile is not
   composed at all, so the node does not exist to scroll to. Fix in the
   test only: scroll the lazy list to index 4 first
   (`performScrollToIndex(4)`), then assert the fifth tile is displayed
   and whole inside the row (new stronger assertion, not a weakening).
2. **UI-7 swipe (`BrowserChromeUiTest`, REAL product defect).** The row
   rested 3px off a tile boundary after two swipes. Root cause, proven by
   experiment: the snap fling only snaps after a FLING, so a slow drag +
   release leaves the row mid-tile — and a `snapshotFlow` + `debounce`
   settle-snap never fired in tests (the offset changes were coalesced
   past). Product fixes in `BrowserScreen.kt` `ShortcutRow`:
   - Removed the 6dp end spacer: it made the max scroll 286, which is not
     a tile start; without it the max scroll is exactly a tile start
     (280) and the last tile is still fully visible, flush at the row's
     right edge.
   - Settle-snap: a `LaunchedEffect` keyed on
     (`firstVisibleItemScrollOffset`, `firstVisibleItemIndex`) that, once
     the offset has been still for 100ms, snaps to the nearest tile start
     via instant `scrollToItem` (correction ≤ half a tile; an animated
     snap can stall behind the fling's own snap in tests). A snap the
     fling already landed is a no-op.
   - Test: a `waitUntil` (5s) for the snap to land before measuring, so a
     mid-snap read cannot fail the test.
3. **UI-6 (`SelfHealActivityScreenTest`, product + test).** Two layered
   causes. (a) Product: the heal-entry row used `Row` + `weight(1f)` on
   the event, which did the opposite of the intent — the event took its
   full intrinsic width and the module was squeezed to ~18px. Fixed with
   a `SubcomposeLayout` (`EventModuleRow` in `SelfHealActivityScreen.kt`)
   that measures the module first (intrinsic width, capped at 80% of the
   row so a very long module name can never push the event off the row)
   and gives the event the remainder to ellipsize. (b) Test: the old
   height proxy (`module.height < event.height`) was a false positive —
   two single-line texts have EQUAL heights. And the 60px absolute-width
   floor I first tried can never pass in Robolectric: its fonts collapse
   to ~1px/char (system font unmeasurable; even under `NeoDMTheme` the
   bundled Geist fonts did not change the measurement — the test now
   wraps the screen in `NeoDMTheme` to match production, but the
   measurement stays ~1px/char). The assertion is now font-independent:
   the module must end up wider than the event
   (`eventBounds.width < moduleBounds.width`) for these strings, which
   holds for the fixed layout in both environments and fails for the
   broken layout in both. No-overlap assertion kept.

### Final local verification (2026-12-04 ~05:20 PKT, quiet tree)

- Scoped `:app` tests, fresh log `cifix31-fix3h-app-tests.log`:
  `SelfHealActivityScreenTest` 1/0, `BrowserRefreshCoordinatorTest`
  15/0, `BrowserChromeUiTest` 21/0 — **TOTAL 37/0, BUILD SUCCESSFUL**.
- `:app:assembleDebug` **BUILD SUCCESSFUL** (log
  `cifix31-fix3-assemble.log`); debug APK fresh 2026-12-04 01:16 PKT,
  120,479,063 bytes, md5 `32abb2ca9f501d3f8169921546e9b0e3`.
- `ci.yml` md5 unchanged `2d120c1f5a1db367e3f529162310bd91`.
- All 19 workflow + Maestro YAMLs parse (multi-document aware;
  the 15 flow files are multi-doc, which `safe_load` alone rejects).
- No `strings.xml` change in this batch — no `fd-test-res.ap_`
  regeneration needed. `SessionSaveQueueTest` 4/4 and `CiFix31Test` 2/2
  still green from the earlier verification pass (unchanged since).

### Still open for E2E run 6 (not blockers for the push)

- F09's exact transport cause is still NOT isolated — run 6's new
  probe/transfer logging (`logErrorResponse`, redacted header allowlist,
  ≤300-char body prefix on every non-2xx) is the identifier.
- UI-5 still unverified (flow 09 blocked by F12 in run 5; the detail
  screen is reachable once F12's fix lands in run 6).
