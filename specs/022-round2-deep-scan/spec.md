# Spec 022 — Deep analysis round 2 (different methods)

Owner order (2026-12-01 13:48 PKT): after the spec 020 fixes land, run a SECOND deep-analysis round using DIFFERENT methods from round 1, fix what it finds, then build the APK (Beta.4).

Round 1 (spec 021) methods — DO NOT repeat these as the primary method: manual code reading, Chrome web research, Fulguris source comparison. Round 1 found 35 findings (5 P0, 13 P1, 14 P2, 3 P3).

## Round 2 methods (all four, in order)
1. **Static analysis** — Android Lint + detekt on the browser modules (`:app` browser UI, `:fulguris-core`, `:feature-browser`). Automated: real code defects (leaks, wrong API use, missing null-safety, unused/dead code, performance). Record each finding with the lint rule + file + line.
2. **Behavioral test sweep** — Robolectric tests that DRIVE each browser flow end-to-end (navigation, tabs, omnibox, downloads, find, history, bookmarks, incognito, error pages, long-press, site info) and record what FAILS. Dynamic proof, not reading. New tests live in the test tree; the sweep result is a pass/fail table per flow.
3. **Edge-state review** — states round 1 did not systematically cover: rotation / config change, process death + restore, low memory, offline / slow network, permission denied, empty history/bookmarks, first-run (no data). For each state, what breaks or looks wrong?
4. **Round 1 verification** — re-check each of the 35 round-1 findings against the FIXED code (spec 020 landed): still present / already fixed / false positive. Do not re-list fixed ones; carry the still-present ones (especially Wave 1 P0) into the round 2 fix list.

## This lane: scan, then fix, in one pass
Runs ONLY after the spec 021 fixes land AND the gate is final + CI is green (owner order 2026-12-01 13:50 PKT: fix the 35 spec 021 bugs first, gate final + CI green, THEN round 2). It scans the fixed, CI-green code, so there is no file conflict with the spec 020 / spec 021 fix lanes. The lane runs all four methods, writes the findings into this spec, fixes them in one batch, and proves the fixes with delta tests. The Beta.4 build (R2-F3) is parent-run, not this lane's.

## Verification
- Delta tests only (owner rule). New tests for the behavioral sweep stay in the tree.
- `:fulguris-core` + `:feature-browser` + `:app` green on the changed surfaces, verified from JUnit XMLs on disk. Lint/detekt reports on disk. Do NOT re-run unchanged suites.
- The phone is the proof (owner's Poco M3) — Beta.4, parent-run.

## Findings (all four methods, 2026-12-02)

Status key: FIXED-unverified = in the tree, green in scoped tests, phone proof pending (Beta.4). C-01 stays blocked (owner supplies the official Google G asset).

### R2-1 — Static analysis (Lint + detekt)

Lint runs (logs `~/workspace/r22-lint-fb.log`, `r22-lint-fc.log`, `r22-lint-app.log`): `:feature-browser` 0 errors / 12 warnings; `:fulguris-core` 1 error / 53 warnings; `:app` 3 errors / 195 warnings / 16 hints. detekt 1.23.8 (config `detekt.yml`, reports `detekt-report.xml/.txt`, log `~/workspace/r22-detekt.log`): 105 weighted issues, mostly complexity noise (not actioned).

| ID | Sev | Rule / file:line | Finding | Fix |
|----|-----|------------------|---------|-----|
| L-1 | P1 | NewApi `NeoState.kt:2430` | `URLEncoder.encode(url, Charsets.UTF_8)` needs API 33 — crashes on the owner's API 29–31 phone on "Search image with Google Lens" | String `"UTF-8"` overload |
| L-2 | P1 | ThreadConstraint `WebPageClient.kt:534` (fulguris `view/`) | Dead deprecated `onReceivedError` calls `evaluateJavascript` off the UI thread + `Thread.sleep(100)`; never runs on minSdk 29 | Delete the override |
| L-3 | P1 | QueryPermissionsNeeded `IntentUtils.kt:171/:309`, `WebPageClient.kt:716` | No `<queries>` in any manifest — `queryIntentActivities` returns empty on API 30+, external-app links never offer their app | Add `<queries>` (VIEW: http/https/tel/mailto/sms/geo/market) |
| L-4 | P2 | UnsafeOptInUsageError `QrScanner.kt:202` | `imageProxy.image` needs `@OptIn(ExperimentalGetImage)` | Annotate `analyze()` |
| L-5 | P2 | FlowOperatorInvokedInComposition `MainActivity.kt:1164` | `.map{}` inside `composable(Storage.route)` re-collects every recomposition | `remember(downloadRepository){...map{...}}` then `collectAsState()` |
| L-6 | P2 | DefaultLocale `TabsManager.kt:685` | `String.format("%05d", index)` without locale | `Locale.US` |
| L-7 | P3 | AppLinkWarning `AndroidManifest.xml:127` | Download intent-filter (VIEW + BROWSABLE + https-by-extension) looks like an App Link | `android:autoVerify="false"` on that filter |
| L-8 | P3 | PrintStackTrace `IntentUtils.kt:123` | `exception.printStackTrace()` bypasses the app log | `FulgurisLog.w` |
| L-9 | P3 | SwallowedException `UrlUtils.kt:304/307` | `parseContentDisposition` catches and returns null with no log (contract stays) | Log lines in both catches |
| L-10 | P3 | RequiresFeature `Incognito.kt` ×10, `WebPageTab.kt:699/749/751`, `FulgurisBrowserHost.kt:652` | False positives — every call site is gated (`isFeatureSupported` / `isIncognitoAvailable` / `bindIncognitoProfile`) or `runCatching`-guarded | Suppress with justification |

Not actionable (recorded, no change): TrustAllX (commons-net 3.12.0 jar, third-party); GradleDependency ×11 (deliberate pins); UseKtx / UseTomlInstead / ObsoleteSdkInt / UseRequiresApi (cosmetic); UnusedResources ×115 (none browser-related — no bulk delete); IntentFilterUniqueDataAttributes ×16 (filters work as-is); ScopedStorage (WRITE_EXTERNAL_STORAGE already maxSdkVersion 32); ExportedService DownloadTileService (system-bound QS tile, must be exported); cleartext base-config (FR-007 deliberate — http:// links must work); detekt complexity noise (LongMethod / LargeClass / TooManyFunctions on Compose screens + NeoState/FulgurisBrowserHost — no behaviour gain from refactoring); TooGenericExceptionCaught in forked code (behaviour-change risk — only the SwallowedException/PrintStackTrace instances above are touched).

### R2-2 — Behavioral test sweep

New tests (all stay in the tree): `BrowserFlowSweepTest` (4), `BrowserFindSweepTest` (3), `OmniboxLockSweepTest` (2), `BrowserMenuTest` +3 (A-11/A-12). First run (`~/workspace/r22-sweep.log`): **15 tests, 3 failed** — exactly the two real bugs below. The rest pass.

| Flow | Result | Evidence |
|------|--------|----------|
| Navigation | PASS | Existing handoff tests green at the spec 021 gate |
| Tabs | PASS | Existing tests green at the gate |
| Omnibox | **FAIL** (S-2) + GAP (S-3) | See below |
| Downloads | GAP (S-4) | See below |
| Find | **FAIL** (S-1) | See below |
| History / Bookmarks / Incognito (state) / Error pages / Long-press / Site info | PASS | Existing tests green at the gate |

| ID | Sev | Finding | Proof | Fix |
|----|-----|---------|-------|-----|
| S-1 | P2 | Find goes stale on navigation: counts from the old page ("3 of 12") stay on screen after the page commits or the tab switches | `BrowserFindSweepTest` 2 FAIL (`expected:<0> but was:<3>`) | `NeoState.rerunFindIfOpen()` (reset counts + re-run query) called from host `onPageFinished` + `onTabChanged` — Chrome re-applies find per tab on commit; the bar stays open |
| S-2 | P1 | V-04 (from R2-4): toolbar lock is STATIC — `OmniboxBar.kt:244-249` renders `NeoIcon.Lock` whenever `showLock`, no scheme branch; HTTP shows the identical lock as HTTPS | `OmniboxLockSweepTest` 1 FAIL (no "Not secure" node on http) | Branch on `state.pageUrl` scheme: https → Lock "Site info", http → warning triangle "Not secure" (new `NeoIcon.AlertTriangle`, feather path, same style as the file's other feather shapes); `siteInfoIsSecure` stays the sheet's copy |
| S-3 | P1 | B-06 (from R2-4): `searchSuggestEnabled` still unwired — flag exists in `EngineSettings` (`core-data` `:268,728`, default `false`, setter exists) + `BrowserSettings` snapshot, but ZERO references in `app/src/main/java`; `OmniboxBar.kt:206` calls `SearchSuggest.fetch` unconditionally — keystrokes leave the device by default | Code trace (grep + read); no pre-fix test seam exists (the flag has no app-side field yet) | NeoState field (default OFF) + `NeoSettingsSync` collect/write-back (nia pattern) + Settings toggle + gate in `OmniboxBar` LaunchedEffect + Compose test (flag OFF → no network fetch) |
| S-4 | P0-adj | A-02 sub-item (from R2-4): incognito-started downloads listed permanently in download history. The engine column EXISTS (`DownloadEntity.incognito`, schema v4, FR-3.13-09; DAO history query already filters `incognito = 0`) but is NEVER set: `EnqueueRequest` has no incognito field, `EngineImpl` has zero `incognito` references, `DownloadSummary`/`Download` carry no flag | Code trace (entity + DAO + `EngineImpl.enqueue` + `NeoViewModel.toUiDownload`) | `EnqueueRequest.incognito` → entity at `EngineImpl.enqueue` (+ playlist path) → `DownloadSummary.incognito` → `Download.incognito` → `confirmDownloadEditor`/`startCapture` pass `currentBrowserTab?.isIncognito` → `updateDownloads` hides incognito rows while no incognito tab is open (Chrome: they download and recover, they just never enter history) |

Pinned PASS by the new tests: A-11 Desktop-site check on/off (`BrowserMenuTest`, `MenuItem checked` renders the Check icon), A-12 exactly one Downloads row, B-14 `tabCountLabel` (plain count <100, Chrome's `:D` at 100+).

### R2-3 — Edge-state review

Sub-lane delivered 3 test files (`BrowserEdgeStateTest`, `FulgurisBrowserHostEdgeStateTest`, `TabManagerEdgeStateTest`); the lane verified each leg by running it and fixed the harness where the probe itself was broken (second `setContent` throws in this harness — rotation is now `activity.recreate()` + `setContent` on the fresh instance; `createAndroidComposeRule` for the `activity` handle; re-fetch the omnibox node after focus recomposes it; `performScrollTo` for below-fold rows). The sub-lane's FULL table arrived 2026-12-02 (delivered late, after R2-F1 was applied) — the rows below are the verified ones from its test files + this lane's code verification; the additional rows were triaged into R2-F1b (small batch) or deferred with cause (see below).

| ID | Sev | State | Finding | Proof | Fix |
|----|-----|-------|---------|-------|-----|
| E-1 | P1 | Rotation (R1) | Rotation destroys the browser host: `MainActivity.kt:639` holds it in plain `remember { FulgurisBrowserHost(...) }` and the manifest declares no `configChanges` — every rotation destroys all WebViews and reloads every tab | Code trace (host creation + manifest grep) | `android:configChanges="orientation\|screenSize\|screenLayout\|keyboardHidden\|smallestScreenSize\|density\|layoutDirection"` on MainActivity (Chrome's approach — browsers must not destroy WebViews on rotation); the state fixes below stay as defence-in-depth for process death |
| E-2 | P1 | Rotation (R5) | Omnibox typed text lost on rotation — the field lives in plain `remember` (`OmniboxBar.kt:190`) | `BrowserEdgeStateTest` FAIL (post-rotate assert; pre-rotate typing now works) | `rememberSaveable(saver = TextFieldValue.Saver)` |
| E-3 | P2 | Rotation (R6) | SSL interstitial "Advanced" expander lost on rotation — plain `remember` (`BrowserScreen.kt:648`) | `BrowserEdgeStateTest` FAIL (post-rotate row gone; pre-rotate expand works) | `rememberSaveable` for `advancedOpen`; same for `PageErrorCard.detailsOpen` (same shape, adjacent) |
| E-4 | P2 | Permission denied (P-1) | "Never allow" is forgotten: `answerPermissionRequest(allow=false, remember=true)` answers the page and returns before persisting anything, so the site re-prompts on every visit and the stored-DENY auto-deny can never fire | `FulgurisBrowserHostEdgeStateTest` FAIL (`expected:<DENY> but was:<null>`) | Call `persistWebRtcGrant(origin, permissions, remember, allow=false)` in the `!allow` branch (it already maps `allow=false` → `PermissionGrant.DENY`) |
| E-5 | P2 | Process death (D3) | Recently closed tabs lost on process death — the closed stack is in-memory only (`TabManager.closedStack`, host `recentlyClosed`); `restoreAll`'s own doc admits closed tabs are not restored ("closing deletes the row") | `TabManagerEdgeStateTest` FAIL (`expected:<[id]> but was:<[]>`) + `FulgurisBrowserHost` has no closed-list persistence | `TabStore` gains a closed-tabs JSON list; host saves on every close/restore and loads at startup into `recentlyClosed` + state; `TabManager.restoreClosedAll(states)` is the engine seam (the sub-lane's test called `restoreAll(tabs.tabs)` — impossible as written, the closed tab is not in the live list — the test is corrected to the `restoreClosedAll` seam) |

Pins passing: find-bar query survives rotation (lives in NeoState, which survives — `neoViewModel.ui`); live tabs restore with scroll + form state.

### R2-3 full table — additional rows (sub-lane, delivered 2026-12-02) and their disposition

| ID | Sev | State | Disposition |
|----|-----|-------|-------------|
| R1 | P1 | Rotation destroys host | **MOOTED by E-1** — `configChanges` means the Activity is no longer recreated on rotation; the host, its TabsManager and every WebView survive. No code. |
| R2 | P1 | Pending dialog callbacks lost on rotation | **MOOTED by E-1** — same reason; the host's `pending*` callbacks are never cleared by a rotation now. |
| R3 | P1 | Activity result vars lost on rotation | **MOOTED by E-1** — same reason; the launcher callbacks keep their lambdas. |
| R4 | P1 | Fullscreen breaks on rotation | **MOOTED by E-1** — same reason; `fullscreenActive` + the custom view survive. |
| D1 | P1 | Session save deduped on tab list only — switching tabs saves nothing, restart reopens the previously-current tab | **FIXED in R2-F1b** — the dedup in `syncTabsToState` now also covers the current tab id (`lastSavedCurrentTabId`); a switch triggers `saveState()`, which writes the recent indices. No dedicated test (the dedup is private; the mechanism — `saveState` writing recent indices — is covered by the core's `SessionsManagerTest`); HandoffTest 29/0 stays green. |
| D2 | P1 | WebView bundle only re-snapshotted on URL/title change — scroll/form state stale after death | **DEFERRED** — needs a snapshot trigger (scroll/form-change hook into `webViewState()`); a wrong trigger re-saves on every scroll and costs battery/IO. Needs a spec, not a one-liner. |
| D4 | P1 | Tab groups vanish on death (no group field in the persisted session) | **DEFERRED** — live tabs persist ONLY via the core's `TabsManager.saveState()` session file (`TabStore.save()` is only ever called with `emptyList()` after import); adding a group field is a core session-format change + migration for old session files. |
| D5 | P2 | `lastUsedAt` in-memory only — every tab looks just-used after death | **DEFERRED** — same reason as D4 (core session-format change). |
| L1 | P1 | Background tabs keep live WebViews forever; no `onTrimMemory` | **DEFERRED** — background-tab discard under pressure is an architecture change (freeze/restore lifecycle, discard policy per tier); needs a spec + owner go-ahead on the visible behaviour. |
| L2 | P1 | Background tab's renderer crash yanks the user to it | **FIXED in R2-F1b** — `onRenderProcessGone` returns early for a non-current tab (after a `syncTabsToState()` so the switcher shows its suspended flag); the tab is recreated when the user switches to it. Pinned by `FulgurisBrowserHandoffTest` "background tab renderer crash does not switch away from the current tab" (29/0). |
| L3 | P1 | Renderer crash auto-reloads with no count/backoff — crash loop | **DEFERRED** — needs a per-tab crash counter + "Aw, Snap!" state instead of auto-reload; a behaviour change the owner should see (spec + go-ahead). |
| O1 | P2 | Stalled load leaves the progress bar stuck, no timeout | **DEFERRED** — needs a load watchdog + `ERR_TIMED_OUT` routing; a timer that must not fire on legitimately slow loads (threshold decision). |
| P-2 | P2 | Grants stored under full origin, looked up by host — invisible to per-site revoke; geolocation never enters the store | **DEFERRED** — needs a store-key normalization decision (host vs origin) + migration for existing grants (old origin keys would orphan). The Site-permissions screen's own reset works (it passes the stored origin key); only the site-info sheet's host lookup misses. |
| P-3 | P2 | Single-slot pending WebRTC fields — two simultaneous requests clobber | **DEFERRED** — needs a per-request pending queue instead of single-slot fields; a structural change to the permission flow. |

States checked clean (sub-lane, code-verified): offline error card + Retry; omnibox suggestions degrade to history-only (3 s timeouts); HTTP 404/500 shows the site page; file-chooser cancel → empty list; "don't ask again" → clean `decision(false)` + toast; JS/HTTP-auth dismiss answers cancel; all empty states (bookmarks/history/downloads/site-permissions/zero-tab switcher/Discover/Recently-closed hidden when empty); first-run (onboarding gates on the store, no session → home tab).

### R2-4 — Round 1 verification (all 35 spec 021 findings vs fixed code)

**33 of 35 FIXED in code with regression tests. C-01 still blocked (no brand asset in tree — out of scope for this lane). No P0 still present. No false positives.** Still-present items carried into the fix list above: A-02 sub-item (→ S-4), B-06 (→ S-3), V-04 (→ S-2). Missing regression tests added by this lane: A-11/A-12 (`BrowserMenuTest` +3, passing), B-14 (`BrowserFlowSweepTest`, passing). One root-cause correction: B-13's audit mechanism claim was wrong (`ListAdBlocker.shouldBlock` reads the flag per request; only the reload was missing) — the fix is correct and in. Honest gaps still open (device-only): V-01 undecidable from code; A-03/A-04/A-05/B-08/B-10/B-12/B-13/C-02/C-03 phone-only.

## R2-F1 fix order (one batch)

P1 first: L-1 (URLEncoder), S-2 (V-04 lock), S-3 (B-06 suggest gate), L-3 (`<queries>`), L-2 (dead onReceivedError), E-1 (configChanges). Then P2: S-1 (find re-run), S-4 (A-02 incognito downloads), E-2/E-3 (rotation state), E-4 (deny persist), E-5 (recently-closed persist), L-4 (QrScanner), L-5 (MainActivity Flow), L-6 (DefaultLocale). Then P3: L-7 (autoVerify), L-8/L-9 (logging), L-10 (RequiresFeature suppressions). Regression tests added with the fixes they pin (B-06 gate test, find `rerunFindIfOpen` state test, A-02 filter test, E-5 TabStore round-trip test).

Two follow-on fixes found during R2-F2 verification (same batch, no new scope):
- **E-2b (OmniboxBar, rotation):** `rememberSaveable` alone did not save the typed query — `LaunchedEffect(state.pageUrl)` re-fired on the post-rotate composition and reset the field to the URL. Fix: a `rememberSaveable lastSyncedUrl` — a navigation (new URL) always wins; a re-composition with the SAME URL (restore) must not clobber typed text.
- **Gate-test harness fix (OmniboxSuggestGateTest, test-only):** `waitForIdle()` does not advance a suspended `delay(250)` (the UI is idle while the coroutine waits), so the ON leg saw zero fetches. Fix: `mainClock.advanceTimeBy(300)` before `waitForIdle()`. No product change.

### R2-F1b — small batch from the late R2-3 full table (2026-12-02)

R1–R4 mooted by E-1 (configChanges). Fixed: **D1** (session-save dedup covers the current tab — `lastSavedCurrentTabId` in `syncTabsToState`) and **L2** (`onRenderProcessGone` returns early for a non-current tab, after a `syncTabsToState()` so the switcher shows its suspended flag; L2 pinned by a new HandoffTest leg). Deferred with cause (not silently dropped — see the R2-3 table above): D2 (snapshot trigger design), D4 + D5 (core session-format change + migration), L1 (tab-discard architecture), L3 (crash counter + "Aw, Snap!" behaviour), O1 (watchdog threshold), P-2 (store-key normalization + migration), P-3 (pending-request queue). Also fixed in R2-F1b's verification pass: the QrScanner opt-in second pass (`@Suppress` — see the lint note below) and the UrlUtils/TabsManager detekt logging (exception message in the log call, so `ex` is used).

**Rotation-test rule (proven by a probe, 2026-12-02):** `rememberSaveable` auto-keys include the enclosing `setContent` lambda's source location. A rotation test that writes the `setContent` lambda twice inline (pre- and post-rotate) gets DIFFERENT keys for the two compositions, so nothing restores — a false failure. The content MUST be set through a single helper (one lambda site, e.g. `setBrowserContent(state)`), which is exactly how the real app does it (one `setContent` call site in MainActivity). A minimal probe (`SaveableProbeTest`, deleted after proving this) failed in both shapes (root and child composable) while the identical flow through a single helper passed. Do not "fix" this by hoisting rotation state into NeoState — the product code is correct.

## R2-F2 verification (2026-12-02, scoped runs, ElementTree XML parse)

- `:feature-browser` full suite: **136 tests, 0 failures** (`r22-f2-fb.log`).
- `:fulguris-core` full suite: **54 tests, 0 failures** (`r22-f2-fc.log`).
- `:core-engine` `EngineTest` only: **12 tests, 0 failures** — includes the new S-4 incognito enqueue test (`r22-f2-engine.log`). Plus `EngineHarnessTest` **49/0** (`r22-f2-harness.log`) — the CI-54/CI-2 awaitReady fixes stay green after the EngineImpl enqueue/summary changes.
- `:app` Batch A (sweep/gate/menu): **20 tests, 1 failure at first, then 0** — FindSweep 3/3, FlowSweep 7/7, Menu 6/6, LockSweep 2/2, SuggestGate 2/2 after the harness fix (`r22-f2-appA.log`, `r22-f2-gate.log`). The 3 previously-failing sweep legs (find x2, http lock x1) are now green.
- `:app` BrowserEdgeStateTest alone: **3/3, 0 failures** (`r22-f2-edge-alone.log`) — rotation legs green after E-2b.
- `:app` Batch B (NeoStateBrowserTest, TabStoreTest, FulgurisBrowserHandoffTest, FulgurisBrowserHostEdgeStateTest): **NeoStateBrowserTest 37/0, TabStoreTest 10/0, HandoffTest 29/0 (incl. the new L2 test), HostEdgeStateTest 1/1** — all green (`r22-f2-appB2.log` for the first two, `r22-f2-f1b2.log` for HandoffTest, `r22-f2-hostedge3.log` for HostEdge). The P-1 test needed a second harness fix: the persist is async twice over (hostScope/Main launch + DataStore IO), so the test polls the store (looper idle + real-time delay, 5 s timeout) instead of a single read.
- Lint on the changed files: **:fulguris-core 10 errors, 49 warnings** (`r22-f2-lint-fc.log`) — the 10 are pre-existing `ThreadConstraint` false positives in forked `TabsManager` (all callers run on Main; present at the CI-green commit; `abortOnError = false` so lint stays green — the R2-1 "1 error" was an undercount from a cached 39 s run). My changes fixed the 1 real error (dead `onReceivedError`) + the DefaultLocale warning + 3 RequiresFeature warnings. **:feature-browser 0 errors, 2 warnings** (`r22-f2-lint-fb.log`, the 2 are the third-party TrustAllX509TrustManager jar). **:app 0 errors, 193 warnings, 16 hints** (`r22-f2-lint-app2.log`) — all 3 R2-1 errors fixed (NewApi, UnsafeOptInUsageError, FlowOperator). The QrScanner fix needed a second pass: `ExperimentalGetImage` is a plain marker, not `@RequiresOptIn`, so `@OptIn` has no effect and marking the API experimental would cascade through its callers — the fix is `@Suppress("UnsafeOptInUsageError")` on `analyze()` with cause.
- Detekt on the 19 changed production files: **actionable rules (SwallowedException / PrintStackTrace / ImplicitDefaultLocale) all zero** (`detekt-report-f2c.txt`; the UrlUtils ×2 and TabsManager:231 SwallowedExceptions needed the exception's message in the log call — a bare `FulgurisLog.d(...)` leaves `ex` unused, which detekt still flags). The remaining ~150 weighted issues are the known pre-existing complexity noise (LongMethod/LargeClass/TooGenericExceptionCaught in EngineImpl/NeoState/host) — not refactored, per the R2-1 decision.

**Incident during verification:** the first full `:app` scoped run (10 classes, `r22-f2-app2.log`) HUNG — its test-worker JVM died after the first class (memory: only 142 MB free; daemon ~2.9 GB + Kotlin daemon ~1.6 GB + worker) and the Gradle daemon parked waiting for a worker that never reported back; killed by PID (exit 143) after 12+ min with no progress. The same starvation recurred twice more (Batch B, host-edge single run): once the daemon fails to fork the worker it never recovers in that build — the client hangs and the daemon goes idle in `awaitExpiration`. Lesson: run `:app` tests in SMALL batches (<=5 classes, ideally 1–2 heavy classes) from a CLEAN slate (zero JVMs, ~2 GB free — kill stale Gradle/Kotlin daemons by exact PID first). Never `pkill -f` with a pattern present in your own command line — it SIGTERMs your own exec (happened twice in this lane; use exact PIDs). The hang cost no code — the runs were re-split into small batches.
