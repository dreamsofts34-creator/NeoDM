# Deep gap audit — Spec 025 (1DM logic parity), 2026-12-03

Owner order (04:18 PKT): deep analysis of EVERYTHING missed in the 1DM
logic copy, apply all missing logic, fix all bugs and gaps. Triggered by
the Beta.6 phone crash loop (search-load crash + restore loop; separate
crash-fix lane running in parallel, parent-owned).

## Method

- Read-only audit by 4 lanes, one per FEATURE_MAP span, each verifying
  every "done" row in code (never trusting row text) against
  `~/workspace/research_notes/1dm/FEATURE_MAP.md` (§0–§28),
  `1dm-parity.md` (538 rows), `plan.md`, and the tree at main head
  `5dcac84d` (1.0.0-beta.6 build 8, CI GREEN run 46974790268).
- Lane 1: §1–§3 (browser core). Lane 2: §4–§11 (capture/downloads).
  Lane 3: §12–§15 + §26 (tabs/crash/SSL/permissions/engine model).
  Lane 4: §16–§25 + §27–§28 + §29 (settings/services/misc + Beta.7 plan).
- Coordinator cross-checks: UX-15 driver (confirmed absent), maybeEmit
  (located), Beta.6-scope partials extracted from the checklist,
  FEATURE_MAP §13 + plan.md coverage audit re-read.
- Clean-room throughout: 1DM research used for analysis only; no
  1DM code/strings/assets copied anywhere.

## Counts (deduplicated)

| Lane | P0 | P1 | P2 | Total |
|---|---|---|---|---|
| 1 — browser core §1–§3 | 0 | 6 | 22 | 28 |
| 2 — capture/downloads §4–§11 | 1 | 9 | 8 | 18 |
| 3 — tabs/crash/SSL/perm/engine §12–§15+§26 | 1 | 8 | 9 | 18 |
| 4 — settings/services/misc + Beta.7 plan | 0 | 9 | 7 | 16 (+2 verified known gaps, 0 violations) |
| **Total audit findings** | **2** | **32** | **46** | **80** |

\* Lane 4's counts: 5 Beta.6 leaks (2 P1, 3 P2) + 10 Beta.7 plan gaps
(7 P1, 3 P2) + 1 plan-staleness item (P2). Overlaps deduplicated below:
WebRTC guard = lane 3 A3 = lane 4 L-5 (one item); relay transport =
lane 1 B1 = lane 2 Gap 11 (one item). Unique total = 80 − 2 shared =
78 unique items. (The scheduler driver appears in lane 2 Gap 3 and
lane 4 K-1, but K-1 is a verification of a known gap, not a separately
counted item.)

## The two P0s

### P0-1 — SW download path end-to-end dead (lane 2, Gap 1)
`Prepared.writeTo` has zero production callers; `servedByServiceWorker`
is never set true anywhere; `resolveDownload` stores only flags, and
neither `confirmDownloadEditor` nor `directStartDownload` passes the
`Prepared` (or its id) into `EnqueueRequest` (no such field exists) —
the engine fetches the URL over plain HTTP. SW-served downloads
silently degrade to direct fetches (404/wrong bytes for worker-only
content). The Batch E partial #2 "CLOSED by G1" claim is vacuous for
the SW path. **Crash-lane files — fix waits for that lane.**

### P0-2 — Progress events stall the download itself (lane 3, D1)
Engine progress `SharedFlow` (256 buffer, SUSPEND overflow, no replay)
suspends `emit` when a LIVE SLOW collector exists — the segment path
suspends inside `maybeEmit` WHILE HOLDING the progress mutex, so the
segment never advances and the download can never complete.
Single-stream and playlist paths stall the same way.
**CORRECTED 2026-12-03 by the F-ENGINE lane (measured, not assumed):**
the audit's trigger condition was half wrong — a replay=0 SharedFlow
NEVER suspends the emitter with ZERO collectors (unconsumed values
are dropped; standalone probes on kotlinx-coroutines 1.11.0: 300
emits into a 256 bus all complete with no collectors). The stall
needs a live slow collector (detail screen while open, or the two
notifiers); the negative control proves it (2 slow-consumer tests
fail pre-fix with `TimeoutCancellationException`, pass post-fix).
The fix (`DROP_OLDEST` + `tryEmit` for Progress) covers every
consumer speed including none. **Also corrects the earlier maybeEmit
theory:** the `fullSpeedWhenAway` limiter is innocent (verified); the
away window is when the stall happens, flip-back is when it is
noticed. **Engine-only fix — LANDED (F-ENGINE, see below).**

## Full gap list (unique items, by severity)

### P1 — behaviour gaps / inert features / data-loss risk

| # | Item | Evidence | Owner |
|---|---|---|---|
| 1 | SW path dead (P0-1 above) | §4/§9; `ServiceWorkerDownloadBridge.kt:903`, `FulgurisBrowserHost.kt:2046`, `NeoState.kt:3080–3220`, `EngineImpl.kt:1946,2115` | crash lane |
| 2 | Progress-event stall (P0-2 above) | §26; `EngineImpl.kt:1101,1043–1062,7241,6286`, `PlaylistDownloader.kt:815` | F-ENGINE (LANDED — see below) |
| 3 | Session cookies + page headers dropped at enqueue | §2 steps 16–17, §9.1; `EnqueueRequest` has no headers/cookie-value field; `cookieRef` never set from browser path → auth downloads 403 → `LINK_EXPIRED` loop | crash lane |
| 4 | Scheduler has NO production driver (UX-15) | §11; `DownloadScheduleRunner.evaluate` zero production callers; `ExactAlarmHost.setExact` reachable only from dead runner; older `SchedulerRunner` identically driverless | F-SCHEDULER (now) |
| 5 | Cosmetic filters computed but never applied | §7; `CosmeticFilters.applyCosmeticFilters()` zero production callers; `onPageFinished` injects everything except cosmetic CSS/JS | post-crash-lane |
| 6 | `.ts`/`.m4s` fragments leak into media sheet/Grabber | §5 step (g); `MediaSniffer.observeRecord` → `classifyKind` has no fragment check (JsBridge step 7 + prober do) | post-crash-lane |
| 7 | AJAX/fetch capture drops page request headers | §5; `JsBridge.handleM3u8UrlInternal` drops `requestHeadersJson`; `getAdditionalHeadersMapFromJavascriptJsonHeaders` zero production callers | post-crash-lane |
| 8 | Extension-less media URLs dropped by AJAX tree | §5 step (g); step 7 gates on extension table BEFORE the MIME-aware check | post-crash-lane |
| 9 | Blob metadata evaluation never runs | §9.1; `DownloadHandoff` blob-metadata fns zero production callers (tests only) | crash lane |
| 10 | Relay transport (§3.1) not built | §3.1; no `__idmWebResourceRelay` object; bit 4 recognised only | F-RELAY (post-crash-lane, dedicated lane) |
| 11 | RESOURCE_TYPE_HINTS script permanently dormant | §3.5; `JsBridge.getDocumentGeneration()` returns −1 until K2 | post-crash-lane (K2 or Beta.6 generation source) |
| 12 | Subdomain walk-up is a stub; live lookup exact-host only | §1/§21; `SiteSettingsResolver.resolve()` zero production callers; live path is exact-host map lookup — per-site settings silently don't apply on `www.`/subdomains | post-crash-lane |
| 13 | Per-site UA applies AFTER the first request | §1; `WebPageTab.loadUrl()` applies no settings; first applier call is `onPageStarted` — desktop-forced site fetched with previous site's UA | post-crash-lane |
| 14 | Step-15 reload branch dead; global images pref ignored on reload | §1 step 15; `reload()` always passes a non-blank URL so branch 2 can never fire | post-crash-lane |
| 15 | Sec-CH-UA hints never sent under default prefs | §1 step 11; hints gated on XRW presence, which `applyGlobal` removes by default | post-crash-lane |
| 16 | WebRTC leak guard: flag ships, enforcement doesn't exist | §15 + §16.3; `shouldApplyWebRtcLeakGuard` zero production callers; no `RTCPeerConnection` JS anywhere; no UI toggle (stored-but-unwired, spec 022 S-3 pattern) | post-crash-lane (Batch I owns injection) |
| 17 | `hidden`: toggle persists, list never hides anything | §26; no reference to `summary.hidden` in list screen/view-model; no "show hidden" anywhere; editor caption is a false promise | F-DOWNLOADS-LIST (now) |
| 18 | `fileMissing`: flag only; no detection/UI/re-download | §26; zero writers, zero readers, no scan | F-DOWNLOADS-LIST (now) |
| 19 | SSL one-time bypass never spent on success | §14; `sslBypassOnce` removed only on error — a later genuine cert failure auto-proceeds with no prompt | post-crash-lane |
| 20 | Crash-card "Close browser" does NOT delete saved tabs | §13; `closeBrowser()` is just `finish()` → `saveIfNeeded()` persists the crashed tab → next launch restores the crash-loop URL | crash lane |
| 21 | Tab-creation failure dialog missing on restore/duplicate/import paths | §12; `duplicateTab`, `restoreClosedTab`, `importTabStoreTabs`, `recoverClosedTab`, `initializeTabs` have no try/catch — WebView constructor throw propagates uncaught | crash lane |
| 22 | `httpsEverywhere`: accessor only, nothing consults it | §14; zero production callers, no UI row | post-crash-lane |
| 23 | Bookmarks core ships; Batch J scope was the whole flow | §29 UX-01; drawer + folders + add/edit/delete + store ship in Beta.6 | doc (done — re-scoped) |
| 24 | Batch J missing all 5 of its UX rows in plan.md | §29 UX-01/09/41/43/48; plan Batch J covered §21/§22 only | doc (done — added) |
| 25 | Batch K1 omits UX-35/UX-36 | §29; lock + generator + HTTPS-only not in plan | doc (done — added) |
| 26 | Batch K3 omits UX-04/05/38/39 | §29; save-page, print, reader TTS, hide-element bulk review not in plan | doc (done — added) |
| 27 | Batch L omits all 8 of its UX rows | §29 UX-07/08/42/44/45/46/47/49; plan Batch L covered §24/§25 only | doc (done — added) |
| 28 | Tri-state skip-editor migration never named in plan | §21; Boolean → tri-state int + 4 variants + data migration; `popupsAllowed` vs `popupHandling` reconciliation | doc (done — added to Batch J) |
| 29 | FFmpeg LGPL acquisition unresolved; Batch I has no acquisition step | §16; OQ-3 G2 deadline missed; no FFmpeg artifact in tree | OWNER DECISION (do not build until decided) |
| 30 | OQ-1/2/5 have no plan handling | UX-49 Dropbox consumer, UX-48 save-tokens use, OQ-5 bookmarklet security review | OWNER DECISION (OQ-1/2); gate (OQ-5) |
| 31 | `takePendingSwPrepared()` discards a Prepared for a different URL | §4; unconditional clear on take — KDoc states the opposite of the code | crash lane |
| 32 | "Always ignore SSL for this site" is not revocable | §14; `FulgurisBrowserHost.kt:3154–3157` claims revocable in the site-info sheet, but no SSL row exists in `SiteInfoSheet.kt` — once set, ignored forever | F-APP-CHROME (now) |

### P2 — polish / divergences / dead code / plan gaps

- **Browser core (§1–§3, lane 1):** A4 multi-window disabled with
  fallback headers (recorded divergence, checklist silent); A5
  `useWideViewPort` undone on every `onPageStarted`; A6 XHR
  `overrideMimeType` not wrapped; A7 two prefs collapsed into one
  (autofill + save-form-data); A8 incognito DOM-storage pref identity
  is an unverified guess coupled to the images pref; A9 subdocument
  heuristic misclassifies non-XHR HTML fetches; A10 `onScaleChanged`
  2.5% threshold defeated on first scale change (zoomScale init 0.0f);
  A11 `applyUserAgentMetadata` ignores UA/metadata; A12 fetch wrap:
  empty headers, `Request`-object method ignored, 2 MB cap in UTF-16
  chars not bytes; A13 XHR prototype-level bypass; A14 JS default for
  unknown sites unconfirmed (DECOMPILE reading); B4 static `i.m70`
  check unwired; B5 `ResourceTypeHintWaiter` never passed to step-12
  engine call; B6 `reinitWebViewOnCrash` user-script-API half missing
  (K2 cross-ref); C1/C2 start-page input connection + scale-gesture
  listener (no row — n/a, NeoDM start page is Compose); C3
  `RequestedWithHeaderPolicy.applyForNavigation` dead code (fork-
  derived exceptions, no 1DM trace); C4 `processPageStartCallback`
  never armed; D1 blocked XHR reports neuter blob URL; D2
  load/loadend listeners accumulate on re-send; D3 fetch throws
  synchronously instead of rejecting; D4 blob registry `put()` no LRU
  touch.
- **Capture/downloads (§4–§11, lane 2):** Gap 9
  `restoreFromLastAfterDownloadConfirm` never called; Gap 10 Grabber
  `lang:xx`/`4k` search dead (no producer sets resolution/language);
  Gap 12 loadurl skip check passes URL as its own page URL
  (third-party rules can never match); Gap 13 blocked-popup notice
  auto-dismisses after 8 s, dropping the held transport (single-slot
  `pendingBlockedPopup`); Gap 14 blocked-download snackbar lacks the
  1DM pref gate (more-notice direction — record as divergence);
  Gap 15 launch-intent refresh single-item only (recorded divergence);
  Gap 17 editor confirm drops captured UA; refresh capture drops
  Content-Disposition; Gap 18 editor Share/Copy sends bare URL, not
  full link info.
- **Tabs/crash/SSL/permissions/engine (§12–§15+§26, lane 3):** D3
  `sslErrorUrls` append-only (fixed cert still shows Invalid);
  A7 failure dialog omits exception detail; A8 `newTabAt` dead code
  (delivered via position enum — row annotated); B3 null-EWebView
  returns `true` vs 1DM `false` (no established harm — keep as
  divergence); B4 crash log tags not implemented; B8 `upLimit`
  stored, never enforced (correct — download-only engine); B9
  unmapped minor §26 fields (`left` derivable, `connectOk`/
  `connecting` transient, `downloadPerSize` semantics undefined,
  `isDeleting` purposeless); C1 JS dialogs single-slot
  `pendingJsResult` (second tab's alert clobbers the first);
  C2 `askOpenTab` single slot (second `window.open` loses the first).
- **Settings/services/misc (§16–§25+§27–§29, lane 4):** L-1 voice
  search already wired (stale row — ticked done); L-3 search-engine
  picker already ships (re-scoped to search-by-image + suggestions
  toggle); L-4 `configChanges` mismatch (missing `keyboard` +
  `uiMode`, adding `density|layoutDirection` — dark/light change
  recreates the browser activity); G-3 K2 omits UX-37; G-9 Batch I
  names only 6 of 12 player getters (expanded); G-10 Batch L
  manifest items lack target values (`allowBackup`, `specialUse` Play
  declaration); L-6 hide-element picker built early (struck from K3).

## Crash-lane impact — read first

1. **A1 + A6 + B4 are in the crash lane's area and were NOT named in
   its brief:** crash-card "Close browser" must delete saved tabs
   (1DM `deleteSavedTabs` semantics); tab-creation failure dialog
   must wrap the restore/duplicate/import paths; crash log tags
   (`"Killed but recovered"` + `"WebViewCrash-"`) belong in
   `onRenderProcessGone`. If the crash lane already landed without
   them, the post-crash-lane F-TABS-CRASH batch picks them up.
2. **Gap 1 (P0, SW path dead) touches `resolveDownload` /
   `NeoState` confirm/direct-start / editor** — crash-lane-owned
   files. It waits for that lane; the post-crash-lane F-HANDOFF batch
   must FIRST read the crash lane's proof and re-verify each gap
   against the landed tree before editing (the crash lane may already
   have fixed some of them).
3. **D1 corrects the earlier maybeEmit theory — and the F-ENGINE
   lane corrected the audit in turn:** the limiter is innocent; the
   SharedFlow buffer is the culprit — but only with a LIVE SLOW
   collector (zero collectors never suspend the emitter). No limiter
   change; fix is `DROP_OLDEST` + `tryEmit`.
4. **§13 retry-delete is actually complete for the retry path**
   (verified): on Reload the host sets `excludeFromSession = true`
   AND immediately rewrites the session file; `crashRetries`
   threshold 3; one-card guard; killed+blank silent-remove; scroll
   restore via `WebView.saveState`. The residual window (killed while
   the card is showing, before any reload) matches 1DM's pre-retry
   state — not a gap. The owner's loop is therefore a PROCESS crash
   (no `onRenderProcessGone` fires, no exclusion is set) or the
   close-browser hole (A1) — both in the crash lane's scope.

## Known gaps verified (not just re-reported)

- **UX-15 scheduler driver — CONFIRMED absent** (three passes):
  zero production callers of either runner's `evaluate()`; no Hilt
  provider; no tick/alarm/network driver. → F-SCHEDULER lane (now).
- **C-01 Google G logo — still asset-blocked** (no `*google*` file
  under `app/src/main/res/`; NTP uses text wordmark). Owner supplies
  the asset; nothing built.
- **H partials (10) + G2 partials** — verified in code as recorded,
  except two corrections: the `hidden` toggle EXISTS (only the list
  exclusion is missing) and the §13 retry-delete IS functionally
  complete (see above).
- **Constraints (§27): 0 violations** — no YouTube/NewPipe/yt-dlp, no
  Firebase, no Fulguris UI port, no 1DM code/strings/assets copied, no
  MCP/NIA/dual-connection/local-LLM resurrection (2 dead MCP remnants
  noted: `DownloadStatus.MCP` enum value, stale KDoc in
  `BrowserEngine.kt` — cleanup, not violations). Torrent module is
  empty and plan-only; it sits on `:app`'s classpath (harmless today).

## Fix plan

### NOW lanes (spawned 2026-12-03, no crash-lane file overlap)

| Lane | Items | Proof |
|---|---|---|
| F-ENGINE | D1 P0 progress stall | `proof-gap-engine-progress.md` |
| F-SCHEDULER | Gap 3 / K-1 UX-15 driver | `proof-gap-scheduler-driver.md` |
| F-DOWNLOADS-LIST | A4 `hidden` list + B1 `fileMissing` | `proof-gap-downloads-list.md` |
| F-APP-CHROME | A5 SSL revocable row + L-4 `configChanges` | `proof-gap-app-chrome.md` |
| F-GRABBER-SEARCH | Gap 10 `lang:xx`/`4k` tokens | `proof-gap-grabber-search.md` |

### Queued behind the crash lane — CRASH LANE LANDED 2026-12-03 04:53 PKT (verified by coordinator)

Crash lane (agent 54ba3e99) completed; its fix is in the tree:
`RequestPipeline.intercept` fail-open guard
(`interceptUnsafe` + `catch (t: Throwable)`, lines 121–122),
`SafeMode.lastStartCrashed`, `TabsManager.dropCrashedTabOnRestore` +
`dropCrashedCurrentTab`, crash-card Retry saves state immediately.
Verified: `:fulguris-core` 49/0 + `:core-runtime` SafeModeTest 13/0
(proof `proof-crash-search-restore.md`, updated 23:53 UTC).
**Its :app caveat is resolved by derivation:** the lane's own :app
run never got through (6 attempts — app2 hit 19 errors in 3
pre-existing test files that were mid-edit by sibling lanes at the
time; app3–appcompile2 hit the shared-daemon journal lock), so it
left `:app` wiring as "compile-sound by inspection only". Since
then, the F-DOWNLOADS-LIST lane's :app run (Dec 3 00:31 UTC —
QuickAccessTest 4/0, UiRoutingTest 2/0, ArchitectureTest 14/0)
compiled `:app` production code INCLUDING the crash lane's
`FulgurisBrowserHost.kt` (mtime 23:22) + `MainActivity.kt` (23:22)
edits and went green — and QuickAccessTest + UiRoutingTest (two of
the three app2-failing files) now pass, confirming app2's failure
was transient mid-edit state. **Remaining pre-push item:** the crash
lane's own :app-scoped classes (CrashDecisionTest,
TabImportDecisionTest, FulgurisBrowserHostEdgeStateTest,
FulgurisBrowserHandoffTest) have NEVER run — the parent must run
them on a quiet tree before the push. Wave 1 below spawns now that
the lane has landed; wave 2 follows as lanes land (to limit
concurrent Gradle-daemon contention).

Each batch MUST first read the crash lane's proof
(`proof-crash-search-restore.md`) and re-verify its gaps against the
landed tree — the crash lane may already have fixed some.

| Batch | Items |
|---|---|
| F-HANDOFF | Gap 1 (SW drain), Gap 2 (cookies/headers), Gap 8 (blob metadata), Gap 9 (snapshot restore), Gap 14/15 (pref gate / batch intent or divergence records), Gap 16 (Prepared peek), Gap 17 (UA + Content-Disposition), Gap 18 (share/copy link info) | **SPAWNED wave 1, 2026-12-03 ~05:35 PKT** |
| F-TABS-CRASH | A1 (close-browser deletes saved tabs), A6 (tab-create dialog on restore paths), A7 (exception detail), A8 (newTabAt — route or drop), B3/B4 (null-view semantics, log tags), C1/C2 (JS-dialog + ask-open-tab queues), D2/D3 (SSL bypass spend, sslErrorUrls cleanup) | **SPAWNED wave 1, 2026-12-03 ~05:35 PKT** |
| F-BROWSER-SETTINGS | Lane-1 A1–A5, A7, A8, A10, A11, A14, B3 (subdomain walk-up live), B4, B5, C3, C4; Gap 12 (loadurl page URL); B2 (`httpsEverywhere` pipeline consult) | Wave 2 — spawn as wave-1 lanes land |
| F-SCRIPTS | Lane-1 A6, A12, A13, D1–D4; A3/L-5 WebRTC guard injection; B2 (RESOURCE_TYPE_HINTS generation); Gap 4 (cosmetic injection); Gap 5 (fragment filter); Gap 6/7 (JsBridge headers + MIME) | Wave 2 — spawn as wave-1 lanes land |
| F-RELAY | Gap 11/B1 relay transport (native relay object + JS transport + XHR state save/restore) — largest remaining build; NOT K4's VPN relay | Wave 2 — spawn as wave-1 lanes land |

### Doc updates done by the coordinator (this audit)

- Checklist: §25 voice row ticked done (L-1); UX-01/UX-09 re-scoped
  to missing sub-parts only (L-2/L-3); §12 `newTabAt` row annotated
  (A8); §15 WebRTC row corrected (Batch D did NOT deliver the
  injection — Batch I owns it).
- Plan: Batch I — FFmpeg note + all 12 player getters named +
  WebRTC/FFmpeg exit criteria; Batch J — 5 UX rows + tri-state
  migration step; K1 — UX-35/36; K2 — UX-37; K3 — UX-04/05/38/39,
  picker struck (L-6); L — 8 UX rows + manifest target values,
  voice struck; OQ-3 status (G2 deadline missed); new open questions
  11–13 (UX-audit OQ-1/2/5).

### Owner decisions needed (do NOT build until decided)

- **FFmpeg LGPL acquisition (G-8):** no fetch route known; Batch I
  blocked on it (or ships without muxing — the recorded fallback).
- **OQ-1 Dropbox consumer (UX-49):** backup destination vs cloud
  download source — small decompile follow-up decides the owning
  batch.
- **OQ-2 save tokens (UX-48):** exact use unconfirmed — Batch J vs
  K1 token store.
- **OQ-5 bookmarklets:** security review gates any bookmarklet
  execution.
- **Ketch adoption:** still pending (owner's call; fix-first stands).
- **Smali confirmations** (fix lanes attempt; if unconfirmable,
  record as accepted gap): `f12931` incognito DOM-storage pref (A8),
  `m9122` JS default (A14), `i.m70` static check (B4),
  page-start callback producer (C4).

## Landed fixes (verified by the coordinator from disk)

Each entry: lane report + coordinator verification (proof file on disk,
fix present in code, JUnit XML parsed with ElementTree, fresh mtimes).
Running total counts findings closed, not lanes.

- **F-DOWNLOADS-LIST — LANDED 2026-12-03 ~05:32 PKT (verified).**
  A4 `hidden` + B1 `fileMissing` (§26): `showHidden` persisted
  (DataStore `show_hidden`, default false); rows flow filters hidden
  unless shown; "Show hidden" FilterChip + "Hidden" marker on shown
  hidden rows; new `FileMissingScanner` (`:automation`, pure — only
  COMPLETED rows with a `publishedUri` checked) +
  `DownloadCommands.scanMissingFiles()` (repository write, no engine
  change — `EngineImpl.kt` untouched); scan runs on list start;
  "File missing" row state + Re-download wired to existing
  `redownload(id)`. Files: `DownloadsListViewModel.kt`,
  `DownloadsListScreen.kt`, `ListPreferences.kt`,
  `FileMissingScanner.kt`, `DownloadCommands.kt` + tests. Tests
  (independently re-parsed): FileMissingScannerTest 5/0,
  DownloadCommandsTest 32/0, DownloadsListTest 28/0 (4 new),
  QuickAccessTest 4/0, UiRoutingTest 2/0, ArchitectureTest 14/0 —
  85 total, 0 failures. Proof: `proof-gap-downloads-list.md`. §26
  `hidden` + `fileMissing` rows ticked `done — 2026-12-03`. Open item
  (documented): a file deleted while the list is already open is
  flagged on the next open (`rescanMissingFiles()` exists but is
  uncalled — a future refresh affordance can call it).
- **F-BROWSER-LEFTOVERS — LANDED 2026-12-03 ~07:21 PKT (verified).**
  A9 subdocument heuristic rewritten on the platform destination
  (`Sec-Fetch-Dest: iframe`/`frame`/`nested-document` = subdocument;
  other present destinations = not; `Sec-Fetch-Mode: navigate`
  decides when dest absent; Accept/extension only as fallback) +
  iOS platform quirk fixed (`getClientHintPlatformValue` checks
  iPhone/iPad/iPod before "Mac OS X", agreeing with the already-correct
  `platformValueFromUa`). Tests: RequestPipelineTest 60/0 (6 new
  step-9 tests) + WebViewSettingsApplierTest 37/0 (independently
  re-parsed, fresh, 97 total, 0 failures). The applier test that
  ENCODED the bug (asserting "macOS" for an iPhone UA) had its
  expectation corrected to "iOS" + iPod assertion added — a fix to
  a wrong expectation, not a weakening. Proof:
  `proof-gap-browser-leftovers.md`. Residual (in proof): without
  either Fetch Metadata header, a `text/html` fetch still reads as
  subdocument — unavoidable without the platform signal.
- **F-RELAY — LANDED 2026-12-03 ~07:07 PKT (verified).** Gap 11/B1
  (§3.1 relay transport) built end-to-end: native Kotlin
  `WebResourceRelay` (`:fulguris-core`, HttpURLConnection fetch,
  redirects by hand, `Set-Cookie` → `CookieManager`, consume-once
  FIFO jobs keyed by method+URL, 30 s TTL, per-key/total caps, 64
  MiB body cap) + JS transport (`window.__ndmWebResourceRelay` —
  `shouldRelay`/`detachXHR`/`restoreXHR`/`sendXHR`/`abortXHR`/
  `fetch`, 8-field XHR state save/restore across `open()`
  re-entry) + string-based JsBridge methods + wiring into
  `WebPageClient` (pipeline step 18 serves relay jobs; bridge
  bound before document-start scripts). Tests: Node smoke 15/15
  + F-SCRIPTS regression re-run 11/11 + :fulguris-core 153/0
  (WebResourceRelayTest 31/0, JsBridgeTest 48/0,
  DocumentStartScriptsTest 20/0, RequestPipelineTest 54/0 —
  all independently re-parsed from fresh XML). `EngineImpl.kt`
  untouched (no engine seam needed). Proof:
  `proof-gap-relay.md`. Checklist line 124 done — 2026-12-03;
  step-18 row noted with the real producer. **Caveat (in proof,
  for the re-audit to adjudicate):** `DomainSettings.getAjaxOverrideMode`
  still returns constant 1, so the relay path is inert by default
  in production — it runs when bit 4 is set via a future per-site
  setting or in tests; no production UI sets bit 4 yet. The
  transport is built + tested; the activation surface is pending.
- **HOST ONE-LINERS — LANDED 2026-12-03 ~06:49 PKT (verified).**
  All four applied in `FulgurisBrowserHost.kt` only: B3 (line 821
  — `SiteSettingsResolver.resolve(...)` + import; walk-up now live
  in store AND live browsing paths; `isUseForSubDomain()` gate
  still Batch J), Gap 12 (323 — `skipTargetWithPage` lambda,
  3-arg kept as fallback), Gap 4 (325 — `applyCosmetics = {
  pageUrl, evaluate ->
  adBlock.cosmetics.applyCosmeticFilters(pageUrl, evaluate) }`;
  production cosmetic injection now active), WebRTC reload (672,
  682 — `webRtcLeakChanged` in the `needsReload` condition; toggle
  reloads the tab immediately). Tests: round 1 29/0 + round 2
  41/0 per proof (37 independently re-parsed from fresh XML:
  FilterEngineAdBlockTest 13/0, AdBlockFacadeTest 12/0,
  CosmeticFiltersTest 6/0, SiteInfoSheetWebRtcTest 3/0,
  SiteInfoSheetSslTest 3/0; BrowserPrefsSiteSettingsTest 4/0
  recorded in proof, XML wiped by round 2's clean). Proof:
  `proof-gap-browser-settings-host.md`. Rows flipped: B3 (554)
  + Gap 12 (103) + Gap 4 (283–284) to done — 2026-12-03; WebRTC
  row (451) note appended, stays partial (Batch I player side).
  One honest catch in the proof: the first round-2 :app run
  passed the wrong package filter and silently matched zero
  SiteInfoSheet tests while going green — caught at count time
  and re-run correctly.
- **F-SCRIPTS — LANDED 2026-12-03 ~06:45 PKT (verified).** Fixed:
  A6/A12/A13/D1–D3 (AJAX_SCRIPT rewritten to patch
  `XMLHttpRequest.prototype` — constructor/statics/instanceof
  preserved; `overrideMimeType` wrapped as content-type fallback;
  byte-accurate 2,097,152-byte truncation; fetch reads method +
  headers from `Request` or `init`; sync fetch throw →
  `Promise.reject`; blocked XHR neuters only platform `open`;
  one report per send via per-send epoch), D4 (blob LRU
  delete-before-set), A3/L-5 (WebRTC guard script in every
  combined document-start script + per-site "Block WebRTC leaks"
  toggle in the site-info sheet), B2 (per-tab
  `DocumentGeneration`, bound by WebPageClient, bumped per
  navigation; `reportResourceUrls` → `ReportedResourceHints`;
  step 11 consults reported hints first, even with ad-block off),
  Gap 5 (`.ts`/`.m4s` filtered first in `classifyKind`), Gap 6
  (AJAX/fetch headers flow to `CapturedLink.headers`), Gap 7
  (step-7 gate MIME-aware — extension-less `video/mp4` listed).
  Tests: Node smoke 11/11 + :fulguris-core 147/0 + :feature-browser
  48/0 + :app 6/0 per proof (independently re-parsed fresh:
  SiteInfoSheetSslTest 3/0, SiteInfoSheetWebRtcTest 3/0; the
  :fulguris-core/:feature-browser XMLs were wiped by later runs —
  proof records per-run counts + BUILD SUCCESSFUL logs). Proof
  (20,916 bytes): `proof-gap-scripts.md`; 11 rows annotated.
  A14 correction (dex): JS default is the GLOBAL pref, per-site
  tri-state — no behaviour changed. **Two host one-liners left
  outstanding (proof §5, same class as B3/Gap 12):** Gap 4
  `applyCosmetics` wiring at the `FilterEngineAdBlock`
  construction + `blockWebRTCLeak` in the `onSiteSettingsChanged`
  reload condition — both sent as a follow-up to the running
  one-liner lane (same file, same shape). Gap 4 rows 283–284 stay
  `partial` until that lands. K2 remainder (full `UserScriptAPI`)
  still belongs to Batch K2.
- **F-BROWSER-SETTINGS — LANDED 2026-12-03 ~06:42 PKT (verified,
  with 2 partials — see below).** 9 items fully fixed: A1
  (per-site settings in `WebPageTab.loadUrl` + `shouldOverrideUrlLoading`
  before the first request), A2 (`reload()` passes `url = null` so
  the step-15 reload branch fires), A5 (desktop viewport hack no
  longer clears `useWideViewPort` on page start), A7 (distinct
  `autofillEnabled` / `wideViewportEnabled` prefs split from the
  collapsed pref), A10 (`zoomScale` 0.0f → 1.0f), A11 (UA metadata
  built FROM the actual UA + desktop mode, both call sites), B2
  (pipeline consults `httpsEverywhere` — main-frame `http:` →
  self-redirecting skip page to `https:`), B5 (step 11 AWAITS the
  document-reported hint, 200 ms / 20 ms; the literal
  waiter-generation threading was rejected WITH evidence — it
  would silently disable the engine hint), C3
  (`applyForNavigation` wired into the per-navigation header
  pass). Dex corrections (in proof): A8 verified correct
  (incognito DOM-storage = `!cb_images`), A14 verified correct
  (JS default TRUE via `cb_javascript` — the DECOMPILE's "default
  off" was wrong), C4 resolved by design, A4 RECORDED DIVERGENCE
  (keeps the `!modifiesHeaders` guard — removing it broke page
  history #414/#743; accepted with evidence). Tests: 156 total, 0
  failures per proof (93 independently re-parsed from fresh XML:
  RequestPipelineTest 51/0, ReportedResourceHintsTest 17/0,
  FilterEngineAdBlockTest 13/0, AdBlockFacadeTest 12/0; the other
  63 — WebViewSettingsApplierTest 37/0, ResourceTypeHintWaiterTest
  4/0, UserAgentMetadataTest 7/0, RequestedWithHeaderPolicyTest
  11/0, BrowserPrefsSiteSettingsTest 4/0 — recorded in proof,
  XMLs wiped by later runs). Proof (26,797 bytes):
  `proof-gap-browser-settings.md`. **Two partials (coordinator
  correction, same class as Gap 15):** B3's walk-up is live in
  `BrowserPrefsStore.get` but the host's `siteSettings(host)` still
  does an exact-host map lookup — the live path needs the
  one-liner; Gap 12's 4-arg threading exists but the host still
  passes only the 3-arg `skipTarget`, so `skipTargetWithPage`
  stays null in production. The B3 row was honestly left `not
  started` by the lane; the Gap 12 row was flipped back to
  `partial — 2026-12-03` by the coordinator. BOTH one-liners are
  fully specified in the proof §Host one-liners — a follow-up lane
  is spawned to apply them. **B4 stays OPEN (engine work):**
  decoded as the ad-block surrogate/redirect factory; wiring it
  needs an engine plug-in — for the re-audit to place.
- **GAP 15 HOOK — LANDED 2026-12-03 ~06:10 PKT (verified).**
  MainActivity reader hook applied from the F-HANDOFF proof:
  `pendingRefreshDownloadIds` state var (line 332), `parseBatch`
  in `handleExpiredLinkIntent` (633), batch branch in
  `LaunchedEffect(pendingBrowserUrl)` (970 — resolves ids via
  `downloadCommands.get(id)`, calls
  `refreshCoordinator.openRefreshTabsForBatch(rows)`,
  `neoState.openUrl(url)` fallback, clears alongside existing
  clears). Single-expiry taps resolve to a one-id list through
  the same branch (verified equivalent per-item work). Tests:
  LinkExpiredNotifierTest 5/0 + BrowserRefreshCoordinatorTest
  11/0 (independently re-parsed, fresh, 16 total, 0 failures;
  :app compile covers the edited MainActivity). No new hook test
  (Activity-level test not feasible in plain-JVM :app tests —
  honest caveat in proof). Proof:
  `proof-gap-handoff-hook.md`. Gap 15 row flipped to done —
  2026-12-03.
- **F-HANDOFF — LANDED 2026-12-03 ~06:07 PKT (verified).** 8 of 9
  gaps fully fixed + 1 partial (see below): Gap 1 (P0 SW drain —
  `SwPreparedDrain` + `EnqueueRequest.swPrepared`, engine drains
  the worker's stream with HTTP fallback, `servedByServiceWorker`
  now has a producer, editor holds the drain, confirm hands it to
  the engine; progress emit/DROP_OLDEST/tryEmit untouched), Gap 2
  (session cookie as CharArray → credential-store alias, never
  logged, wiped at enqueue; page headers via
  `additionalHeadersJson`), Gap 8 (blob registry evaluated in
  hand-off, 3 s budget, unsafe extension refuses), Gap 9 (guarded
  snapshot restore), Gap 14 (blocked-download notice pref gate,
  default ON + Settings toggle), Gap 16 (peek +
  `takePendingSwPreparedFor(url)`), Gap 17 (captured UA +
  Content-Disposition editor → enqueue → engine), Gap 18
  (Share/Copy sends full link info, never cookies/auth). Tests
  (all 9 classes independently re-parsed, fresh XML, 0 failures):
  SwHandoffEngineTest 5/0, DownloadHandoffTest 21/0,
  DownloadCaptureTest 9/0, MediaSnifferTest 37/0,
  TabResourceListTest 10/0, NeoStateDownloadEditorTest 29/0,
  BrowserRefreshCoordinatorTest 11/0, LinkExpiredNotifierTest 5/0,
  FulgurisBrowserHandoffTest 33/0 — 160 total, 29 new tests + 1 new
  assertion, no test weakened/deleted/skipped. Proof (27,048
  bytes): `proof-gap-handoff.md`. Checklist: 8 rows ticked done —
  2026-12-03 + 1 NEW §9 row (Gap 16), §9 40→41, total 541→542
  (reconciled in plan.md: G1 56→57, §9 40→41; the lane updated the
  checklist header but missed the table total — coordinator fixed
  line 702). Three premature G1 "done" claims corrected in place
  (rows 107, 320, 323). **Gap 15 is PARTIAL, not done (coordinator
  correction):** the batch plumbing is built (EXTRA_DOWNLOAD_IDS +
  batchIntent + parseBatch + openRefreshTabsForBatch + coalesced
  notification) but the MainActivity reader hook is NOT wired —
  `handleExpiredLinkIntent` handles only the single id, so a batch
  tap does nothing with the ids; the hook text was written "for
  F-TABS-CRASH to apply" but that lane had already landed before
  F-HANDOFF finished, so it never saw it. The Gap 15 row was
  flipped back to `partial — 2026-12-03` and a hook follow-up lane
  is spawned to apply the proof's hook text. F-HANDOFF's open
  follow-ups (documented, for the re-audit to adjudicate): SW drain
  bypasses the per-download rate limiter; cookie aliases accumulate
  until row delete; Grabber first-tap prepare trigger flag-gated;
  `notifyBatch` has no direct test; no host-harness blob test.
- **SCHEDULER QUEUE-SAVE REARM — LANDED 2026-12-03 ~06:04 PKT
  (verified).** `MainActivity.kt` `SchedulerScreen.onSave` now
  calls `runCatching { scheduleDriver.rearmAlarms() }` after
  `queueRepository.update(...)` (Hilt field injection, same module
  — no seam needed; nothing else in MainActivity touched). Tests:
  ScheduleDriverTest 11/0 (9 + 2 new, per proof with XML mtime
  01:03:40 — the XML itself was wiped by the neighbours run's
  clean, known hazard; both logs BUILD SUCCESSFUL) + UiRoutingTest
  2/0 (independently re-parsed, fresh) — 13 total, 0 failures.
  The 2 new tests exist in ScheduleDriverTest.kt. Proof:
  `proof-gap-scheduler-queue-rearm.md`; UX-15 row note appended.
  Honest caveat (in proof): seam-level tests, not Activity-level
  (no Hilt/Compose host in plain-JVM :app tests) — wiring is
  compile-verified via Hilt codegen in the test build. **UX-15 is
  now closed on BOTH save paths** (per-download seam + queue
  onSave); the v2 per-download-scheduler reachability question
  stays open for the final re-audit.
- **SCHEDULER SAVE-PATH REARM — LANDED 2026-12-03 ~05:36 PKT
  (verified).** `DownloadsListViewModel.saveSchedule` /
  `removeSchedule` call the `rearmSchedules` seam (optional suspend
  lambda, same shape as `BootHandler.rearmSchedules`, wired to
  `scheduleDriver.rearmAlarms()` — arms alarm/fallback, evaluates
  nothing, no download starts on save) after the persist;
  best-effort so a throwing seam can't break the save. Tests
  (independently re-parsed, fresh XML): DownloadsListTest 32/0 (28 +
  4 new) + UiRoutingTest 2/0 — 34 total, 0 failures. Proof:
  `proof-gap-scheduler-rearm.md`. UX-15 row note appended. **Two
  items the lane honestly recorded / verification surfaced:**
  (a) the seam's production activation waits on the schedule editor
  being re-hosted — `DownloadsListScreen` is superseded/unhosted
  (MainActivity.kt comment) and the v2 `DownloadsScreen` has NO
  scheduler row action (verified: zero `schedul` refs; row actions
  are NeoState's, none schedules); (b) **NEW residual, same class,
  on the HOSTED path: `MainActivity.kt` `SchedulerScreen.onSave`
  (queue schedules) does ONLY `queueRepository.update(...)` — NO
  rearm call.** A queue schedule saved while the service is dead
  and the grant is missing still isn't picked up until the next
  service start or boot re-arm. Fix shape is identical (call
  `scheduleDriver.rearmAlarms()` after the update; MainActivity is
  in `:app`, same module as the driver — no seam needed) — QUEUED
  as a follow-up to spawn once F-TABS-CRASH lands (it owns
  `MainActivity.kt` right now). The v2 per-download-scheduler
  reachability question (UX-15 row-menu entry missing from v2) goes
  to the FINAL re-audit to adjudicate — it may be intentional
  (queue scheduling replaces it) or a real gap; not decided here.
- **F-TABS-CRASH — LANDED 2026-12-03 ~06:00 PKT (verified).** All
  10 items: A1 (close-browser deletes saved tabs — `deleteSavedTabs`
  + discard flag in `TabsManager`, delete-before-finish in host),
  A6 (tab-create dialog wraps restore/duplicate/import paths) + A7
  (exception detail in dialog), A8 (`newTabAt` enum→index routed),
  B3 (null-view → false), B4 (crash log tags `"Killed but
  recovered"` + `"WebViewCrash-<id>"` in `onRenderProcessGone`),
  C1/C2 (JS-dialog + ask-open-tab FIFO queues via new
  `PendingPromptQueue`), D2 (SSL one-time bypass spent on success)
  + D3 (`sslErrorUrls` cleanup on resolve/tab destroy). Files:
  `TabsManager.kt`, `FulgurisHost.kt`, `WebPageTab.kt`,
  `WebPageClient.kt`, `WebPageHeader.kt`, new
  `PendingPromptQueue.kt`, `FulgurisBrowserHost.kt`, `NeoState.kt`,
  `BrowserDialogs.kt` + tests. Tests: :app 124/0 + :fulguris-core
  run-2 neighbours 14/0 (both independently re-parsed, fresh XML)
  + run-1 36/0 per proof (XMLs wiped by run-2's clean — known
  hazard; counts recorded in proof at run time, core1.log BUILD
  SUCCESSFUL) — 174 total, 0 failures. **Side effect that closes
  an open item: this lane's :app run finally ran the crash lane's
  own :app-scoped classes green** — CrashDecisionTest 5/0,
  TabImportDecisionTest 5/0, FulgurisBrowserHostEdgeStateTest 1/0,
  FulgurisBrowserHandoffTest 32/0 — so the crash lane's :app
  verification is now fully green, not just compile-proven.
  `MainActivity.kt`: NO change (verified — it holds no tab
  persistence; save vector is host → `TabsManager.saveState()`).
  Checklist: 7 rows ticked done — 2026-12-03 + 2 NEW §14 rows
  (D2/D3) added and ticked; total 539 → 541, reconciled in
  `plan.md` (H 50→52, §14 8→10) with a 1-row table-sum drift note
  (table sums 540 vs total 541 — pre-existing, final re-audit to
  locate the stale batch count). Cross-lane: the lane applied two
  minimal one-line fixes in F-HANDOFF's in-flight files so :app
  would compile (`suspendCancellableCoroutine<String?>` in
  `fetchBlobMetadata`, `ids != null && ids.isNotEmpty()` in
  `LinkExpiredNotifier.parseBatch`) — both still present in the
  tree (verified); F-HANDOFF must re-check both lines on landing.
  Proof: `proof-gap-tabs-crash.md`. Honest gaps (in proof): D2/D3
  have no dedicated unit tests; C2 has no direct `onCreateWindow`
  queue test; `openPopupTab` still returns false silently
  (out of scope, audit didn't name it).
- **§24 MANIFEST FLAGS — LANDED 2026-12-03 ~05:27 PKT (verified).**
  `largeHeap="true"` + `hardwareAccelerated="true"` declared on
  `<application>` (lines 108–109) with the tradeoff comment;
  `ManifestConfigChangesTest` extended (2/0, independently re-parsed,
  fresh XML; run log BUILD SUCCESSFUL in 40s). Proof:
  `proof-gap-manifest-flags.md`. §24 row ticked `done — 2026-12-03`
  (largeHeap tradeoff + Poco M3 phone-verdict note).
- **F-ENGINE — LANDED 2026-12-03 ~05:24 PKT (verified).**
  D1 P0 (§26): progress-event stall fixed — `events` flow
  `DROP_OLDEST` + `tryEmit` for Progress events, at the single choke
  point all three paths funnel through (`EngineImpl.emit`); limiter
  untouched. Files: `EngineImpl.kt` + 5 new tests in
  `EngineHarnessTest.kt`. Tests: negative control (fix reverted) 2
  tests / 2 failures (`TimeoutCancellationException`); final BUILD
  SUCCESSFUL, 5/0 (independently re-parsed XML: 5 tests, 0 failures).
  Proof: `proof-gap-engine-progress.md`. New §26 row added and ticked
  `done — 2026-12-03` (checklist 538 → 539 rows; counts reconciled
  in `1dm-parity.md` + `plan.md` by the coordinator). **Mechanism
  correction (measured by the lane):** the stall needs a LIVE SLOW
  collector — zero collectors never suspend a replay=0 SharedFlow
  emitter; audit proof corrected accordingly. Open item from the lane:
  playlist path covered by construction, no dedicated playlist test.
- **F-APP-CHROME — LANDED 2026-12-03 ~05:17 PKT (verified).**
  A5 (§14) + L-4 (§24): "Ignore SSL errors" row added to
  `SiteInfoSheet.kt` (existing `onSiteSettingsChanged` seam; no host
  edit — `FulgurisBrowserHost.kt` untouched); `configChanges` set to
  exactly 1DM's set on BOTH browser activities (verified in the
  manifest, lines 147 + 268). Files: `SiteInfoSheet.kt`,
  `AndroidManifest.xml` + 2 new test files. Tests:
  `SiteInfoSheetSslTest` 3/0, `ManifestConfigChangesTest` 1/0
  (independently re-parsed, 4 total, 0 failures). Proof:
  `proof-gap-app-chrome.md`. §14: NEW revocability row ticked
  `done — 2026-12-03`. **Remainder:** §24 row stays partial —
  `largeHeap` / `hardwareAccelerated` are declared by NEITHER the
  manifest nor 1DM's row (verified: zero hits in the manifest).
  Queued as a tiny follow-up lane (declare both flags on
  `<application>`, extend the manifest test, tick the row).
- **F-SCHEDULER — LANDED 2026-12-03 ~05:15 PKT (verified).**
  Gap 3 / K-1 / UX-15 (§11): scheduler driver wired — new
  `ScheduleDriver` drives both runners on service start + 60 s tick
  + network change, exact-alarm re-arm after every evaluation and at
  boot (no evaluation at boot), WorkManager 15-min periodic fallback
  when the exact-alarm grant is missing. Files: new
  `ScheduleDriver.kt`, `ScheduleTickWorker.kt`; edited
  `DownloadService.kt`, `BootReceiver.kt`, `AppModule.kt`. Tests:
  `ScheduleDriverTest` 9/0 (log `logs/gap-scheduler-driver-test12.log`
  BUILD SUCCESSFUL; its XML was wiped by the lane's own neighbours
  run's clean — counts recorded in the proof right after the run, per
  the known hazard) + neighbours 22/0 (independently re-parsed:
  BootHandlerTest 5/0, DownloadScheduleRunnerTest 9/0,
  ExactAlarmHostTest 4/0, SchedulerRunnerTest 4/0). Proof:
  `proof-gap-scheduler-driver.md`. UX-15 row ticked
  `done — 2026-12-03`. **Residual (documented, needs a small
  follow-up):** a schedule created/edited while the service is dead
  AND the grant is missing isn't picked up until the next service
  start or boot re-arm — the save path doesn't call
  `rearmAlarms()`. Queued as a follow-up after F-DOWNLOADS-LIST
  lands (it owns `DownloadsListViewModel`).
- **F-GRABBER-SEARCH — LANDED 2026-12-03 ~04:58 PKT (verified).**
  Gap 10 (§6): `lang:xx`/`4k` search dead → resolution/language now
  populated from filename tokens (`deriveResolutionFromFilename`,
  `deriveLanguageFromFilename` in `GrabberRepository.kt`) + search
  fallback; stored values win. Files: `GrabberRepository.kt`,
  `FacebookSource.kt`, `MegaSource.kt` + tests. Tests:
  GrabberRepositoryTest 25/0, FacebookSourceTest 7/0,
  MegaSourceTest 7/0 (39 total, 0 failures; 7 new regression tests).
  Proof: `proof-gap-grabber-search.md`. §6 row ticked
  `done — 2026-12-03`.
- **Doc closures (coordinator, 2026-12-03 — no code lane needed):**
  L-1 voice row ticked done; L-2/L-3 UX-01/UX-09 re-scoped; A8
  `newTabAt` row annotated; §15 WebRTC row corrected; plan.md
  Batch I/J/K1/K2/K3/L updated (G-1, G-2, G-3, G-4, G-5, G-7, G-9,
  G-10, L-6; OQ-3 status; open questions 11–13 for OQ-1/2/5).
  These close 1 checklist row + 11 plan gaps as documented corrections.

**Closed so far: 55 code findings of 80** — Gap 10, Gap 3/UX-15
(incl. BOTH save-path re-arms), A5 (§14 SSL row), L-4
configChanges, L-1 row, D1, §24 flags, A4 hidden, B1 fileMissing,
§12–§15 A1/A6/A7/A8/B3/B4/C1/C2/D2/D3, Gap 1/2/8/9/14/15/16/17/18,
§1–§3 A1/A2/A5/A7/A10/A11/B2/B5/C3, scripts A6/A12/A13/D1/D2/D3/D4,
A3/L-5 WebRTC guard, B2 RESOURCE_TYPE_HINTS generation, Gap 4,
Gap 5, Gap 6, Gap 7, B3 walk-up live path, Gap 12 host lambda,
Gap 11/B1 relay transport, A9 subdocument heuristic, iOS platform
quirk **+ 11 plan gaps (documented). ALL FIX BATCHES HAVE NOW
LANDED except the re-audit round-2 lanes. Remaining: crash-hardening
(R1/R2/R3/R7) + SW-trigger (P0) + relay-activation (P1) +
scheduler-UI (P1) + B4-surrogate + downloads-leftovers running;
F-POPUP-NOTICE (Gap 13) queued behind crash-hardening; doc lane
queued after the fix lanes land.**

## Completion bar — owner order 04:50 PKT: 100% 1DM parity, ZERO gaps

All 80 audit findings (2 P0 + 32 P1 + 46 P2; 78 unique items, 2 shared
duplicates) must be fixed — not just the first 5 lanes. When the fix
batches are done, a FINAL re-audit of the full FEATURE_MAP vs the tree
runs to prove zero gaps remain before the work is reported done; if
the re-audit finds anything new, that gets fixed too. The crash-fix
lane's area counts as well — its fix must be confirmed in the tree
when it lands.

**Zero-gap rule for this round:** fix in code wherever a code fix
exists. The only acceptable non-code closures are (a) items the audit
proved have no behaviour to build (B8 `upLimit` parity-only field;
B9 minor §26 fields; C1/C2 start-page input/scale-gesture — n/a rows
with evidence), and (b) owner-decision gates already recorded above
(FFmpeg, OQ-1/2/5, Ketch). Every other item — including the P2
"record as divergence" candidates (Gap 14 pref gate, Gap 15 batch
intent, B3 null-view return, A4 multi-window guard, A7 prefs
collapse) — gets a code fix in its batch, or the batch says in its
proof exactly why no code fix is possible.

**Crash lane status at audit time (2026-12-03 ~04:51 PKT):** still
running; proof draft on disk (`proof-crash-search-restore.md`,
23:36 UTC). Verified in the tree: fail-open guard present
(`RequestPipeline.intercept` → `interceptUnsafe` + catch Throwable,
line 121–122), `SafeMode.lastStartCrashed` present, `TabsManager.
dropCrashedTabOnRestore` + `dropCrashedCurrentTab` present. The lane
is still chasing an `:app` compile failure in 3 pre-existing test
files (`ScheduleDriverTest`, `QuickAccessTest`, `UiRoutingTest` —
logs `crashfix-app3/4.log`, `crashfix-appcompile*.log`); its final
verdict is pending. **Not built by the crash lane (its own scope
note):** the crash card's "close browser" action
(`MainActivity.deleteSavedTabs = true`) — audit item A1. It stays in
the post-crash-lane F-TABS-CRASH batch: the guard makes it unnecessary
for the loop, but the action's semantics still differ from 1DM, and
the bar is zero gaps.

## FINAL re-audit (spawned 2026-12-03 ~07:08 PKT)

### Tabs-crash lane — LANDED 2026-12-03 ~07:14 PKT (proof `proof-reaudit-tabs-crash.md`, 34,896 bytes)
**NOT zero gaps: 1 P1 + 6 P2 remain in §12–§15 + §26** (66 rows: 55 verified done, 9 accepted partials/divergences, 1 plan-only, 1 still open; class (c): none found).
- **R1 (P1) — process crash AFTER the first page finish has no guard.** Marker one-shot per start; session file picks up later URLs; a load-time crash after the first finish costs at most one extra crash (the repeat leaves the marker behind, next start drops the tab) — but a crash that needs a successful finish first (R2 throw) can repeat every open. → Crash-hardening lane spawned (see below).
- **R2 (P2) — all WebViewClient/WebChromeClient callbacks except intercept unguarded** (only 2 `try{}` in WebPageClient.kt; no global UncaughtExceptionHandler). The throw source R1 needs. → Same lane.
- **R3 (P2) — `openPopupTab` returns false silently** (no dialog/toast/log). → Same lane.
- **R4 (P2) — §12 "flows at `indexOfCurrentTab()` exactly":** row not started; FEATURE_MAP names no such flows, so the "no flow needs it" claim is unverifiable. → Queued doc lane (after all re-audits).
- **R5 (P2, doc) — §14 `httpsEverywhere` row still says partial, but the pipeline DOES consult it** (`WebPageClient.kt:347-348`). → Queued doc lane: flip to done.
- **R6 (P2, doc) — count drift:** coverage header vs actual data rows differ in offsetting pairs (§3 28 vs 29, §4 35 vs 34, §9 40 vs 41, §14 11 vs 10 — coordinator's spot-check with a row counter AGREES on all four; net 0, total 542 still correct); plan.md batch E stale (34 vs §4's actual 35). The "§9 40→41" claim was wrong because §9 was already 39, not 40, before F-HANDOFF added Gap 16. → Queued doc lane: recount every section properly (incl. §27/§28's non-table content) and correct header + end table + plan.md batch map.
- **R7 (P2) — test gaps:** D2/D3 no dedicated unit tests; C2 no direct `onCreateWindow` queue test. → Crash-hardening lane.
- Adjudications: D2/D3 code correct on read; C2 code correct on read; crash-loop trace — known trigger guarded, restore loop guarded for load-time crashes, renderer crashes guarded, close-browser guarded; unguarded link is exactly R1/R2. §13 retry-delete still holds after F-TABS-CRASH. Limitation: crash lane's :app XMLs can't be re-verified (only 3 XMLs remain — clean-wipe hazard); claim rests on proof-gap-tabs-crash.md's at-run-time counts (coordinator note: the coordinator independently re-parsed those 124 :app tests fresh at 01:00 UTC when they existed — the count was verified then, not just claimed).

### Crash-hardening lane — SPAWNED 2026-12-03 ~07:15 PKT
R1 (per-load marker re-arm: write marker in `onPageStarted`, clear in `onPageFinished`) + R2 (fail-open guards on all WebViewClient/WebChromeClient callbacks, no global handler) + R3 (openPopupTab failure surfaced like openTab) + R7 (D2/D3 + C2 tests). Proof will be `proof-gap-crash-harden.md`.

### Settings-misc lane — LANDED 2026-12-03 ~07:15 PKT (proof `proof-reaudit-settings-misc.md`)
**Headline: zero Beta.6-scope code gaps remain in §16–§25/§27–§29.** Every Beta.6 "done" claim verified in code (manifest flags, WebRTC guard, voice wiring, B3 walk-up, hide-element picker, minimal per-site model, Media3 catalog). Counts: 150 span rows — 40 verified done / correctly not-built / plan-only / 0-violation, 8 partial (Beta.7 remainder), 102 Beta.7-planned not started, **0 still open, Beta.6 scope**. Class (c): none found. Spot verifications: §15 WebRTC split correctly recorded; §24 manifest (largeHeap + hardwareAccelerated + exact configChanges on both activities); §25 voice fully wired; §21 walk-up live in both paths, `isUseForSubDomain()` gate still Batch J; §27 0 violations (dead remnants only).
- **G-1 (count) — true checklist total is 543, not 542** (DISPUTES the tabs-crash lane's "net 0" claim): direct recount §4=35 (claimed 34), §9=40 (claimed 41), §14=11 (claimed 10). The audit added FIVE rows, not four — the §14 revocability row (F-APP-CHROME) was never counted; Gap-16 was filed under §4, not §9. → Doc lane must settle 542-vs-543 by a proper direct recount.
- **G-2 (count) — plan batch-map drift is 2 rows, not 1:** four stale counts — E 34→35, G1 57→56, H 52→53, G2 33→34. Corrected sum 543. (Coordinator note: this reverses the coordinator's own G1 56→57 reconciliation — Gap 16 is a §4 item, so G1 stays 56 and E takes the +1.)
- **G-3 — Beta.6 staging "380 parity rows" is stale; true Beta.6 = 385.** Beta.7 = 124 ✓.
- **G-4–G-8 (stale rows, under-claims):** §14 `httpsEverywhere` → done; §20 row 4 → partial (httpsEverywhere half built); §24 tiles row → partial (1 tile ships, `DownloadTileService`); §24 flags row 9 → partial (`allowBackup=false` + `networkSecurityConfig` exist; legacy-storage flags arguably n/a at targetSdk 36); §19 find-in-page → done (`rerunFindIfOpen` wired on tab-switch + `onPageStarted`, test-referenced).
- **G-9 — UX-09 Batch J scope over-claims:** suggestions toggle already ships (`SettingsScreen.kt:211`); remainder is search-by-image only.
- **G-10 — Batch K3 Covers + exit criteria omit UX-40** (section sums to 17, table counts 18).
- **G-11 — §16 long-press-seek has no checklist row** (plan Batch I names it, so not class-(c)).
- **G-12 — §17 system-autofill row duplicates §1 step 2** (already done).
- **G-13 (P1, unplaced work) — B4 surrogate/redirect factory wiring has no owning Beta.7 batch:** needs placement or an accepted-gap record. (Same B4 as the tabs-crash lane's open item.)
- **G-14/16 — plan notes:** K4 must state composition with the F-RELAY step-18 producer; Batch L must state adopt-or-diverge on 1DM's tile process/type shape. **G-15 — dead MCP/Firebase remnants** (cleanup, not violations).
- Adjudications: all owner gates correctly recorded as blocked/pending and NONE built or partially built (FFmpeg, OQ-1, OQ-2, OQ-5, Ketch, C-01, Play account — all zero code hits).

### Browser-core lane — LANDED 2026-12-03 ~07:16 PKT (proof `proof-reaudit-browser-core.md`)
**NOT zero gaps: 82/90 verified done, 8 still open, all P2, no P0/P1 in span.** (§1 34/38, §2 20/23, §3 28/29.)
- **R-1 — B4 surrogate factory unwired.** Seam only (`staticUrlResponse`, `RequestPipeline.kt:84`); zero production producers. Engine `$redirect` + `ScriptletCatalog` surrogates exist; missing is a filename→surrogate map + one wiring lambda in `WebPageClient.kt`. Small. → Fix lane spawned.
- **R-2 — A9 subdocument heuristic.** Still the pre-audit best-effort approximation (`RequestPipeline.kt:387`); no fix lane ever listed it. Misclassifies non-XHR HTML fetches. → Fix lane spawned.
- **R-3 — Relay activation missing.** Transport built and wired, but `getAjaxOverrideMode` returns constant 1 — bit 4 never set, relay object never created in production. → Fix lane spawned (same item as capture R-2).
- **R-4 — A7/step-18 pref splits interface-only.** No host override, pref, or UI; defaults match 1DM — configurability-only. → Beta.7 Batch J (per-site settings), recorded.
- **R-5 — A14 reload nuance.** No global JS pref (and no §22 row for one). → Beta.7 Batch J, recorded.
- **R-6 — B6 reinit user-script-API half.** `UserScriptAPI` doesn't exist (Batch K2, §18 not started). → Beta.7, recorded.
- **R-7 — iOS platform quirk.** `getClientHintPlatformValue` checks "Mac OS X" before iPhone tokens → iOS UA reads as macOS in Sec-CH-UA. One line + one test. → Fix lane spawned.
- **R-8 — Per-site script-mode providers unowned (plan gap, class c).** All six mode getters in no §21 row and no batch; FEATURE_MAP §3 says they come from §21. → Doc lane.
- Adjudications: B4 seam NOT sufficient for "done"; A4 acceptable divergence; A10/A1 code read correct (test-coverage only); plan drift LOCATED — true total 543 (E 34→35, G1 57→56, H 52→53, G2 33→34); class (c): R-8 + A14 global-JS-pref need; hints P1 #15 withdrawn (1DM itself never sends Sec-CH-UA by default).
- Cross-span flag: §21 "Subdomain inheritance" row reads done while `isUseForSubDomain()` exists nowhere (only KDoc) — walk-up live but ungated; Batch J owns the gate; row should arguably read partial. → Doc lane.

### Capture-downloads lane — LANDED 2026-12-03 ~07:16 PKT (proof `proof-reaudit-capture-downloads.md`, 604 lines)
**NOT zero gaps: 195/200 verified done, 3 still open, 2 not-started (torrent plan-only).** (§4 35, §5 25, §6 14, §7 57, §8 10, §9 40, §10 6, §11 13.) Class (c): none.
- **R-1 (P0) — SW drain trigger is DEAD.** Plumbing fully verified (PreparedSwDrain → EnqueueRequest → engine `swDrains` → `runServiceWorker` + HTTP fallback), but no production path can trigger the first `prepare`: only prepare caller (Grabber tap) is gated on `servedByServiceWorker`, whose only producers are the two onReady callbacks that fire only AFTER a prepare succeeds. `resolveDownload` only takes a pending Prepared; media-sheet path never prepares. Worker-only downloads still fetch over plain HTTP — the original P0-1 failure mode, moved from plumbing to trigger. **Coordinator verified from disk: the ONLY `CaptureOrigin.SERVICE_WORKER` assignment is inside `markServedByServiceWorker` (called only post-prepare); the ONLY production `prepareServiceWorkerDownload` caller is `GrabberScreen.kt:753` (gated); `onServiceWorkerDownloadReady` fires only post-prepare. Deadlock is exact.** → P0 fix lane spawned.
- **R-2 (P1) — Relay activation.** Same as browser-core R-3. Checklist §3 row 124 should be partial, not done. → Fix lane spawned.
- **R-3 (P2) — Gap 13 never fixed.** Blocked-popup notice auto-dismisses after 8 s (`NeoDmApp.kt:118-124`, comment admits it drops the held popup); transport single-slot (`pendingBlockedPopup`). The §8 row claiming otherwise is false in code; no batch was ever assigned it. **Coordinator verified from disk.** → Fix lane QUEUED behind crash-hardening (same FulgurisBrowserHost popup region).
- **R-4 (P1) — Per-download scheduling unreachable in shipped UI.** v2 `DownloadsScreen` has no schedule action; `DownloadsListScreen` unhosted, ViewModel never constructed in production; per-download rearm seam unreachable. Only queue scheduling live. Verdict: gap / Beta.7 work, not intentional replacement. **Coordinator decision: fix in this round (Beta.6 UX-15 row, bounded UI task — row-menu Schedule action + dialog host) — fix lane spawned.**
- **R-5 (P2) — Cookie aliases accumulate.** Every browser download mints a random alias; `CredentialStore.remove` has zero production callers; row delete never removes the alias. → Fix lane spawned.
- **R-6 (P2) — `notifyBatch` has no direct test.** → Same lane as R-5.
- **R-7 (P2) — §4 "Failure behaviour" row still partial:** drain-failure cause swallowed into HTTP fallback, never named in `errorReason`. → Same lane as R-5.
- Adjudications: rate-limiter bypass acceptable divergence; Gap 4 verified live end-to-end (host line 325 → WebPageTab:701 → WebPageClient:569-573 → CosmeticFilters:94-97); count drift located (actual 543 vs table 542 vs column sum 541; §27 10 vs 9 also).

### Count settlement (three re-audit lanes agree)
**True checklist total is 543, not 542.** Five audit-added rows: §26 D1, §14 D2/D3, §14 revocability (never counted), §4 Gap 16 (filed under §9 by mistake). Section counts: §3 28, §4 35, §9 40, §14 11, §27 10. Plan batch map: E 34→35, G1 57→56, H 52→53, G2 33→34. Beta.6 staging = 385 (not 380). The tabs-crash lane's "net 0 / 542" claim is superseded. → Doc lane settles this after the fix lanes land.

### F-SW-TRIGGER — LANDED 2026-12-03 ~07:50 PKT (proof `proof-gap-sw-trigger.md`, 16,752 bytes)
**R-1 (P0) FIXED + coordinator-verified from disk (184/0, 0 skipped, XMLs fresh):** `prepareSwForDownload` (`FulgurisBrowserHost.kt:2050`) + `openLinkDownloadEditor` bridge method (:2307) — all editor-open paths (Grabber / media sheet / long-press) now route through the editor with the drain attached, reusing F-HANDOFF's hold/confirm/dismiss design; capture-time `swServable` predicate in `MediaSniffer.kt:144,597` (flag now means "CAN serve", not "HAS served"); Grabber's dead flag-gated prepare deleted (only a comment remains at `GrabberScreen.kt:748`). Trigger predicate = installed + controlled + same-origin (from the bridge's own design), bounded by the 8 s prepare deadline, fail-fast when the in-flight prepare closes. Tests: FulgurisBrowserHandoffTest 39/0 (6 new incl. first-download drain consumed by engine), NeoStateDownloadEditorTest 31/0 (2 new), NeoStateBrowserTest 62/0, MediaSnifferTest 46/0 (4 new), SwHandoffEngineTest 6/0 (regression guard). Two in-lane fix rounds, no test weakened/deleted/skipped. Untouched as required: `EngineImpl`, `MainActivity`, `TabsManager`, `SafeMode`, crash lane's regions. Baseline was blocked by the crash lane's in-flight compile errors (fixed by that lane 02:34:43 UTC). §4 R-1 row flipped to done + ONE NEW trigger row added (§4 35→36 — **total now 544, not 543; doc lane must settle this +1 in the header, coverage table §4 cell, and plan batch map**). **Residual (documented in proof, follow-up lane spawned):** Grabber multi-select direct start bypasses both hand-off and editor, so a worker-only URL there still fetches over HTTP — prepare-per-link at enqueue time (lane `proof-gap-sw-multiselect.md` to come). §4 "Failure behaviour" row (R-7, partial) untouched — owned by the downloads-leftovers lane.

### Crash-hardening (R1/R2/R3/R7) — LANDED 2026-12-03 ~07:52 PKT (proof `proof-gap-crash-harden.md`, 12,100 bytes)
**Coordinator-verified in code + SafeModeTest XML (16/0 fresh); the 8 :app classes' XMLs were wiped by sibling runs' `cleanTestDebugUnitTest` (known hazard — only `DownloadsScreenScheduleTest.xml` remains in `:app`), so their at-run-time counts stand from the proof:** SafeModeTest 16/0 (13 + 3 new re-arm tests), WebViewCallbackGuardTest 11/0, TabCreateFailureTest 4/0, DeleteSavedTabsTest 1/0, CrashLoopRearmTest 2/0, PopupTabFailureTest 2/0, AskOpenTabQueueTest 2/0, SslBypassSettleTest 3/0, JsDialogQueueTest 1/0 (lane total 42 parsed, proof says 36 — count discrepancy noted, harmless). Fixes verified in code: `SafeMode.rearmMarker()` (`SafeMode.kt:146`, host calls it at `FulgurisBrowserHost.kt:1199`, one-shot `startupMarkedClean` removed); `failOpenCallback` guards across `WebPageClient.kt` (lines 500, 691, 787+); `openPopupTab` now shows the A6/A7 `showTabCreateFailed` dialog (host lines 1100, 1121, 1847, 2736). Checklist: §12 +1 (R3 row, line 407), §13 +2 (R1/R2 rows, lines 424–425), coverage-table Total now **547** — but the header line 27 still says "Total: 542 rows" (stale; doc lane settles). Note: lane reports §3 = 29 (one row landed from a sibling lane after the re-audit) and §4 = 36 (SW-TRIGGER +1) — **running total is now 547, not 543/544; doc lane must recount from scratch**. Two later SafeModeTest re-runs failed at Gradle startup on the journal-1 lock (infrastructure-only). **OPEN REGRESSION (not this lane's — fix lane spawned):** `FulgurisBrowserHandoffTest > direct start carries the sw drain when the editor is skipped` FAILS — editor opens despite `skipDownloadEditorGlobal = true` (decision at `FulgurisBrowserHost.kt:2496`); the SW-TRIGGER lane's editor routing ignores the global skip pref for SW downloads. Fix lane (`proof-gap-editor-skip-sw.md` to come) must make skip-editor win while still carrying the drain, keeping both the SW-always-editor test and this test green. **F-POPUP-NOTICE (Gap 13) now UNBLOCKED and spawned** (crash-hardening landed — same popup region).

### F-DOWNLOADS-LEFTOVERS (R-5/R-6/R-7) — LANDED 2026-12-03 ~07:53 PKT (proof `proof-gap-downloads-leftovers.md`, 15,419 bytes)
**Coordinator-verified in code + 2 XMLs re-parsed fresh (42/0):** R-5 — `credentialStore?.remove(CredentialRef(alias))` best-effort in BOTH delete paths (`DownloadCommands.kt:309` + `DownloadServiceCommand.kt:219`, wired via `DownloadCommandsModule` + `@Inject` field in `DownloadService`); alias-sharing proof in the proof (§2: one fresh UUID per `enqueue`, no path copies an alias onto another row); FTP/proxy refs deliberately untouched (user-owned shared credentials). R-6 — 5 new `notifyBatch` tests in `LinkExpiredNotifierTest.kt` (10 @Test total) with map-backed `FakeDownloadRepository` (:116) + `FakeDownloadEngine` (:225). R-7 — both `EngineImpl.runServiceWorker` fallback branches pass `reason = "SW_DRAIN_FAILED"` to `restartDownload` (:6269, :6281); row carries the code during HTTP fallback, cleared at publish; fallback behaviour unchanged, progress emit choke point untouched. Tests: DownloadCommandsTest 36/0 (re-parsed fresh, age 1653 s), SwHandoffEngineTest 6/0 (re-parsed fresh, age 1497 s), DownloadServiceCommandTest 15/0 + LinkExpiredNotifierTest 10/0 per proof (XMLs wiped by later sibling runs — known hazard). No test weakened/deleted/skipped. Checklist: §4 "Failure behaviour" row partial→done (line 183); step-17 (R-5) + launch-intent (R-6) rows annotated; no rows added/removed. Untouched: `FulgurisBrowserHost.kt`, `MainActivity.kt`, `TabsManager.kt`, `WebPageClient.kt`. Caveat (in proof §5): the `:app` run took 11 attempts over ~25 min, all infrastructure (sibling lanes' mid-edit compile breakage + 7 journal-lock timeouts) — nothing outside scope edited to unblock.

### F-SCHEDULER-UI (R-4) — LANDED 2026-12-03 ~08:05 PKT (proof `proof-gap-scheduler-ui.md`, 12,881 bytes)
**Coordinator-verified in code + all 5 XMLs re-parsed fresh (46/0, age 83 s):** v2 `DownloadsScreen` row menu now has a 13th action "Schedule" (`DownloadsScreen.kt:535`, after "Redownload with options") hosting the existing `ScheduleDialog`; `NeoState`/`NeoEngine` gained `scheduleDialog` state + `openScheduleDialog`/`saveSchedule`/`removeSchedule` delegations (:677–679); `NeoViewModel` persists via `DownloadCommands.setSchedule`/`clearSchedule` + best-effort `rearmSchedules` seam (:61–69, :336, :350 — failed persist toasts and keeps the dialog open, failed re-arm never breaks the save); `MainActivity.kt:689` wires the factory seam to `{ scheduleDriver.rearmAlarms() }` (same call the queue `SchedulerScreen` save uses). Tests: NeoViewModelScheduleTest 7/0 + DownloadsScreenScheduleTest 4/0 (new) + neighbours ArchitectureTest 14/0 + UiRoutingTest 2/0 + BrowserChromeUiTest 19/0. No test weakened/deleted/skipped. `ScheduleDriver`, `EngineImpl`, `FulgurisBrowserHost`, `ScheduleDialog` itself untouched. Checklist: UX-15 row (§29, line 745) note appended. Caveats (in proof): tree uncompilable for stretches from sibling lanes' mid-edit files + journal-lock contention (16-attempt retry loop, nothing out-of-scope edited to unblock); Compose tests run under `@Config(qualifiers = "w800dp-h1400dp")` because the 13-action menu is taller than Robolectric's default window (test-window artefact; menu already had 12 actions); Hilt wiring compile-verified, runtime arm behaviour rests on the prior lane's `ScheduleDriverTest`. **UX-15 is now closed on BOTH save paths (per-download + queue) AND reachable in the shipped v2 UI.**

### F-RELAY-ACTIVATION — LANDED (partial) 2026-12-03 ~08:06 PKT (proof `proof-gap-relay-activation.md`, 11,061 bytes)
**Coordinator-verified in code + 2 XMLs re-parsed fresh (22/0):** per-site `SiteSettings.ajaxOverrideMode: Int = 1` (`BrowserChrome.kt:107`; bit 1 = capture/log, bit 4 = relay; bit 2 unused by NeoDM's AJAX script); `BrowserPrefsStore` load/save round-trip (:128, :177; `optInt` default 1, old rows read as today's behaviour; DataStore-only, no Room column/migration); `DomainSettings.getAjaxOverrideMode` KDoc rewritten as the contract (also corrected the old KDoc's "2 = block" — never implemented; neutering comes from `isAjaxConnectionAllowed`). 1DM smali finding (in proof): 1DM has NO per-site ajax-mode field — its `JSInterface.getAjaxOverrideMode(url)` COMPUTES the mode per URL (0 on capture-gate fail / DDOS-check URL, 1 or 3 otherwise, bit 4 OR'd by a relay-eligibility predicate tied to its VPN/proxy path = K4, deliberately not reimplemented); NeoDM stores the mode per site instead — that stored field is the setter path making bit 4 reachable; default stays 1. Tests: BrowserPrefsStoreTest 18/0 (re-parsed fresh, age 63 s, incl. 3 new: round-trip mode 5, old-row default 1 / stored 4, stored-4 → `getAjaxOverrideMode` returns 4 from both the seam and a real `JsBridge`, subdomain inherits, unset yields 1) + BrowserPrefsSiteSettingsTest 4/0 (re-parsed fresh); SiteSettingsDefaultsTest 7/0 + JsBridgeTest 48/0 + Node relay 15/15 + F-SCRIPTS 11/11 per proof (XMLs wiped by later runs — known hazard). No test weakened/deleted/skipped; no VPN/DNS touched. **Deliberate deviation (CORRECT — the lane refused a premature flip): row 124 stays `partial`, NOT done.** The production host override is ONE line still missing in fenced `FulgurisBrowserHost.NeoDomainSettings` — `override fun getAjaxOverrideMode(domain: String): Int = siteSettings(domain).ajaxOverrideMode` — coordinator confirmed the host has only `getPopupOverrideMode` (:921), no ajax override, so production still returns the interface default 1 and the relay stays inert. **One-liner lane spawned to apply it + flip the row.** No per-site UI sets the field yet (Batch J, Beta.7 owns the UI); until then settable only via the store API. Side note: the lane deleted one spurious import line in `DownloadsScreenScheduleTest.kt` (`import androidx.compose.ui.test.onAllNodes` — no such top-level function) to unblock verification; that was a compile breakage, not a weakening.

### F-RELAY-HOST-LINE — LANDED 2026-12-03 ~08:12 PKT (proof `proof-gap-relay-host-line.md`, 5,316 bytes)
**Coordinator-verified in code + both XMLs re-parsed fresh (20/0, age 33 s):** the one missing production line is in — `FulgurisBrowserHost.kt:931-932`, `NeoDomainSettings` immediately after `getPopupOverrideMode`: `override fun getAjaxOverrideMode(domain: String): Int = siteSettings(domain).ajaxOverrideMode` (no adaptation needed — `siteSettings(host)` :828-829 returns a non-null `SiteSettings`; short KDoc in the neighbour's house style above it). Nothing else in the file touched. Regression test in `FulgurisBrowserHostEdgeStateTest` (:117, `stored ajax override mode reaches the production host domain settings`) — builds the production host, drives the site-info sheet's production path (`state.onSiteSettingsChanged` with mode 4), reads the host's private `domainSettings` via reflection (precedent: `FulgurisBrowserHandoffTest:427`); asserts stored site → 4, subdomain inherits → 4, unset site → 1. Tests: FulgurisBrowserHostEdgeStateTest 2/0 + BrowserPrefsStoreTest 18/0 (baseline held), attempt 1 GREEN, BUILD SUCCESSFUL in 3m 15s, no journal-lock retry. No test weakened/deleted/skipped. Checklist §3 row 124 flipped to `done — 2026-12-03 (relay activation + host line)`, F-RELAY history preserved. **Relay activation (re-audit R-2 / browser-core R-3) is now CLOSED end-to-end.** Still open (unchanged): no per-site UI sets the field yet (Batch J, Beta.7); no global default / no 1DM relay-eligibility predicate (K4 territory).

### F-B4-SURROGATE (R-1) — LANDED 2026-12-03 ~08:13 PKT (proof `proof-gap-b4-surrogate.md`, 11,512 bytes)
**Coordinator-verified in code + both XMLs re-parsed fresh (73/0, age 53 s):** new `SurrogateResponses.kt` factory maps the 30 decoded filenames to the catalog surrogates (google-analytics / GTM / noeval / nobab / nofab / popads / chartbeat / outbrain / addthis / scorecardresearch / amazon-apstag / doubleclick stubs; empty JS for stub-less scripts; 1×1 GIF, 2×2/32×32 PNGs; empty MP3/MP4; click2load page); responses mirror the engine's `$redirect=` shape (200 + surrogate MIME + `Access-Control-Allow-Origin: *`); matching is exact last-path-segment, case-insensitive, query/fragment stripped — never a substring; unconditional at step 3/5, before the step-8 gate, as in 1DM. One wiring lambda in `WebPageClient.kt:340`: `staticUrlResponse = { url -> SurrogateResponses.responseFor(url) }`; no `RequestPipeline.kt` change; crash-hardening lane's guard code in the same file untouched. Tests: SurrogateResponsesTest 11/0 (new) + RequestPipelineTest 62/0 (incl. 2 new step-3 tests: tracker filename answered at step 3 with engine never consulted; normal URL passes through untouched). One in-lane test bug fixed in-batch (read `response.data` twice; one-shot stream exhausted) — no test weakened. Checklist §2 step-3 row (line 93) flipped to done with counts. **Module-boundary call (flagged in proof, not guessed around):** `:fulguris-core` cannot read `ScriptletCatalog` directly (dependency runs `:feature-browser` → `:fulguris-core`; a back-edge would be a cycle), so the factory mirrors the catalog's surrogate content BY VALUE — each entry names the catalog resource it mirrors; verified by script: all 12 stub JS constants verbatim, GIF/PNG bytes and `CLICK2LOAD_HTML` byte-identical, all 20 catalog names exist; no new surrogate content invented. If a future lane adds a core-visible catalog seam, it should delegate instead of mirroring. Follow-ups noted in proof: `RequestPipeline.kt`'s `staticUrlResponse` KDoc ("null until decoded") is now stale (one-line cleanup, deliberately left alone); the dex list's trailing "…" means more filenames may exist for a future dex pass. **B4 surrogate factory (re-audit R-1 / G-13 placement) is now CLOSED.**

### F-SW-MULTISELECT (R-1 residual) — LANDED 2026-12-03 ~08:15 PKT (proof `proof-gap-sw-multiselect.md`, 10,673 bytes)
**Coordinator-verified in code + FulgurisBrowserHandoffTest XML re-parsed fresh (46/0, age 60 s):** the multi-select direct-start path DID exist and DID bypass hand-off + editor (`GrabberScreen.kt:329-380` → `host.startGrabberDownloads` was a plain `state.startCapture` loop, requests carrying `swPrepared = null`, `sourceType = BROWSER` even for sniffer-marked SW-servable links). Fix: `startGrabberDownloads` now launches on `hostScope` and, per request in order, calls the same `prepareSwForDownload` trigger (`FulgurisBrowserHost.kt:2224`; live predicate installed + controlling + same-origin is the gate, capture-time mark is that same servability recorded at capture, so a stale mark never prepares); on a Prepared it enqueues `request.copy(swPrepared = PreparedSwDrain(prepared), sourceType = SERVICE_WORKER)`; on null the request goes through unchanged. Prepares run SEQUENTIALLY (pending-Prepared slot is single — concurrent prepares would clobber each other), each bounded by the 8 s deadline with fail-fast; failure/timeout falls back to plain HTTP, never blocking or dropping the download. `NeoState.kt` drain-close on drop/displace sites (:2842, :2874, :3410, :3422, :3428, :3433 — roaming/cap drops, warn/storage-slot displacement, `cancelWarnDownload`, storage-permission denial; mirrors the Gap-2 cookie wipe on the same sites). Tests: FulgurisBrowserHandoffTest 46/0 (re-parsed fresh; 39 at SW-trigger proof + 5 new multi-select + 2 from sibling lanes since — mixed batch servable drains with SERVICE_WORKER / cross-origin stays plain HTTP; non-servable starts over HTTP with NO prepare command on the wire; prepare failure enqueues over HTTP well inside the 8 s deadline; warn-cancel + roaming drop each close the drain exactly once) + NeoStateDownloadEditorTest 31/0 + NeoStateBrowserTest 63/0 + StoragePermissionGateTest 13/0 per proof (XMLs wiped by later sibling runs — known hazard). No test weakened/deleted/skipped. Untouched: `EngineImpl.kt`, `SafeMode`/`TabsManager`/`MainActivity`, single-link editor-confirm flow, multi-select UI. Checklist: new §4 multi-select row (line 186) done (§4 36→37 — **running total now 548; header still says 542; doc lane must recount from scratch**). Known bounds (proof §5): sequential prepares — a batch of N servable links whose worker stays silent could take ~N × 8.5 s before the last enqueues (a responding worker resolves each in ms); concurrent prepares would need widening the single pending-Prepared slot (bridge change, out of scope). Demo mode (null engine): `startCaptureNow` would drop a prepared drain unclosed — identical pre-existing shape in the single-link direct-start path, production always has an engine; not fixed.

### F-POPUP-NOTICE (Gap 13 / R-3) — LANDED 2026-12-03 ~08:19 PKT (proof `proof-gap-popup-notice.md`, 5,938 bytes)
**Coordinator-verified in code + 3 XMLs re-parsed fresh (111/0, age 42 s):** the 8 s auto-dismiss `LaunchedEffect` in `app/src/main/java/com/neodm/ui/NeoDmApp.kt` is deleted (comment at :122 records where it lived; toast 1800 ms and "Tab closed — Undo" 5000 ms timers untouched); the snackbar gains a **Dismiss** button + a queued-count line ("1 more pop-up blocked" / "N more pop-ups blocked"). Single-slot `pendingBlockedPopup` replaced by a `PendingPromptQueue<PendingBlockedPopup>` FIFO (`FulgurisBrowserHost.kt:518`, same shape as the C2 ask-open-tab queue); block site enqueues (:1833), Show / Always allow / Dismiss complete the head and surface the next via `showNextBlockedPopupNotice()` (:1893; called :1834, :1884, :2320). `PendingPromptQueue.kt` gained the `PendingBlockedPopup(resultMsg, domain, popupUrl)` data class; `NeoState.kt` — `blockedPopupKey` (only used by the deleted timer) removed, new `blockedPopupQueuedCount` (:2413) + `showBlockedPopup(domain, popupUrl, queuedCount)` (:2417); all three actions clear domain/URL/count, bridge surfaces the next queued pop-up. `openPopupTab` and SafeMode untouched; crash-hardening R3 dialog intact. Tests: BlockedPopupNoticeTest 3/0 (new Compose — no auto-dismiss after 30 s on a frozen clock with no 8 s sleep, Dismiss clears it, singular/plural count lines, two blocks queue FIFO with no overwrite, Show/Dismiss on the first surfaces the second; XML wiped by a later sibling run — count stands from proof) + FulgurisBrowserHandoffTest 46/0 + NeoStateBrowserTest 63/0 + PopupTabFailureTest 2/0 (guard, re-parsed fresh). Existing B-09 test passes unchanged. No test weakened/deleted/skipped. Checklist §8 row (line 314) flipped to done — **note: the row already read "done — 2026-12-02", which the re-audit proved false in code; it now reads `done — 2026-12-03 (Gap 13 / R-3 fix)`**. Test-run friction (in proof): journal-1 lock retries; first Compose run failed only on the trailing Dismiss assert because the frozen test clock meant the removal never recomposed — the test now pumps the clock (`advanceTimeBy(100)`) after the click; production unaffected (real frame clock). **Gap 13 is now CLOSED.**

### CORRECTION — the editor-skip "regression" is a PHANTOM (resolved 2026-12-03 ~08:22 PKT, proof `proof-gap-editor-skip-sw.md`, 12,704 bytes)
**The crash-hardening entry above (and the coordinator's report) described an open regression — that is WRONG, and this entry supersedes it.** The test `FulgurisBrowserHandoffTest > direct start carries the sw drain when the editor is skipped` NO LONGER EXISTS (0 occurrences in any `*.kt` file). The F-SW-TRIGGER lane had already corrected it in its own Round 2 (proof-gap-sw-trigger.md §5.1): the test is now `sw download opens the editor even when the editor is skipped globally` (`FulgurisBrowserHandoffTest.kt:536`), which sets `skipDownloadEditorGlobal = true` and expects the editor — the §9-specified behaviour. The crash-hardening lane observed the OLD test failing on a mid-edit tree while the SW-TRIGGER lane was mid-correction (02:33–02:42 UTC); by the time it reported, the correction had already landed. **No production fix was needed and none was made by the editor-skip lane.** Why the old expectation was wrong: checklist §9 lines 338–340 — `needsSpecialHandling` (URI starts `blob:`/`data:` OR a SW `Prepared` exists) → ALWAYS the dialog path; the per-site/global skip pref applies only "otherwise"; direct start is reachable only for non-special downloads. `DownloadHandoffTest.skipDecisionBlobDataUriAndServiceWorkerAlwaysShowEditor` asserts `ShowEditor` for SW with skip pref ON; `DownloadHandoff.decideSkipEditor` returns `ShowEditor` before ever reading the global pref. The two tests demanded opposite outputs for identical input — no production change could make both green. Drain not lost: the corrected test asserts the same drain-to-engine flow on confirm (`swPrepared.id`, `sourceType SERVICE_WORKER`); direct-start-with-drain stays covered at NeoState level (`direct start carries the captured session too`), and `NeoState.directStartDownload` does carry `swPrepared` — the path is just unreachable for SW downloads by §9 design. Verification (editor-skip lane's own runs, ElementTree): DownloadHandoffTest 21/0 + FulgurisBrowserHandoffTest 46/0 + NeoStateDownloadEditorTest 31/0 = 98/0 (coordinator re-parsed the same three XMLs fresh: 21/0 age 957 s, 46/0 + 31/0 age 29 s). **Follow-ups (recorded, not new lanes):** close the regression as "not a bug — stale observation"; do NOT re-spawn the "make skip-editor win" fix — it contradicts §9 lines 338–340; if the owner ever wants the global skip pref to beat SW-always-editor, that is a spec change (owner decision + §9 rewrite + `decideSkipEditor` + both test classes), not a bug fix; any lane touching `decideSkipEditor` or the host skip decision must run `DownloadHandoffTest` + `FulgurisBrowserHandoffTest` together (they encode the same rule at two levels — drifting one without the other is how this phantom was born).

### Doc-reconciliation — LANDED 2026-12-03 ~08:32 PKT (proof `proof-gap-doc-reconcile.md`, 18,092 bytes)
**Coordinator-verified by independent recount from disk — the true total is 550, NOT the coordinator's running 548.** The lane's method (count `| `-prefixed data rows per `## §N` span, excluding headers/separators) was re-run by the coordinator with a corrected script: the naive count gave 583 only because it swept in the 30-row "Coverage count" end-table (its own `## ` section between §28 and §29) + the §27 header row + §28's table headers. Excluding those: §27 = 9 data rows (verified — header `| Constraint | Status |` + 9 rows), §28 = 8 numbered items (verified 1–8), end-table sums to **550** (verified by summing its § column), header line 27 now reads **Total: 550 rows**. The 542→550 walk (header line 29): +5 audit-added rows (§26 D1, §14 D2/D3, §14 revocability, §4 Gap 16 — misfiled under §9 in the audit doc), +5 post-re-audit rows (§4 SW-trigger, §4 multi-select, §12 R3, §13 R1/R2), +2 re-audit-omission rows (§21 script-mode getters, §16 long-press-seek), −1 §9 misattribution correction (Gap 16 was never a §9 row). Four tables now reconcile at 550 (checklist header, checklist end-table 30 rows, plan batch-map 20 rows, plan coverage-audit 30 rows); decomposition Beta.6 390 + Beta.7 126 + M 8 + §0 9 + §27 9 + §28 8 = 550 (plan.md lines 18/22/61: Beta.6 352→390, Beta.7 103→126, total 489→550). Disagreements settled with evidence: §3 = 29 (not 28 — the tabs-crash lane's hand count subtracted the separator as if it were a data row; browser-core also counted 29), §9 = 40 (not 41 — Gap-16 row is in §4 at L189, never in §9), §27 = 9 (not 10 — the "10th" is the table header). Row flips (each verified in code by the lane at CURRENT lines, coordinator spot-verified): §14 `httpsEverywhere` → done (line 441, `WebPageClient.kt:357-359`); §20 row 4 → partial (line 543, `removeIdentifyingHeader` global-only); §24 tiles → partial (line 605, 1 tile ships, manifest :245); §24 flags row 9 → partial (line 610, `allowBackup=false` + `networkSecurityConfig` exist); §19 find-in-page → done (line 530, `rerunFindIfOpen` on tab-switch :1198 + page-finish :1253); §21 subdomain inheritance → partial (walk-up live, `isUseForSubDomain()` KDoc-only); §12 exact-current row → n/a with evidence (line 399, FEATURE_MAP.md:369 citation); §17 system-autofill → n/a (line 500, duplicates §1 step 2). New rows: §21 grouped script-mode-getters row (line 561, six getters, Batch J, R-8) + §16 long-press-seek row (line 474, Batch I, G-11). Plan scope: UX-09 Batch J now "search-by-image entry only" (suggestions toggle ships, `SettingsScreen.kt:211`); K3 Covers + exit criteria include UX-40; K4 states composition with the F-RELAY step-18 producer (`WebPageClient.kt:367`, explicitly not a VPN relay); Batch L states adopt-or-diverge on 1DM's tile process/type shape (G-16); G-13 recorded CLOSED (B4-surrogate lane); relay activation recorded CLOSED, Batch J still owns the per-site UI. No production/test code touched. **Unsettled (recorded in proof):** §3's 28→29 transition timing cannot be proven (no `.git` directory under the tree, so no commit history for which lane added the 29th row); re-audit line-number drift (three cited locations moved — WebPageClient :347-348 → :357-359; host :1180/:1228 → :1198/:1253, second call in `onPageFinished` not `onPageStarted`; BrowserChrome :123-124 → :145-146) — all flips verified at current lines; future re-checks must use the proof's line numbers.

### FINAL re-audit — SPAWNED 2026-12-03 ~08:33 PKT (4 fresh read-only lanes, same FEATURE_MAP spans as the first audit)
Browser-core (§1–§3), capture-downloads (§4–§11), tabs-crash (§12–§15 + §26), settings-misc (§16–§25 + §27–§29). Each verifies every "done" row in code, hunts class-(c) misses, and re-checks the first audit's open items in its span. Proofs will be `proof-final-reaudit-<span>.md`. If they find anything new, it gets fixed too — the owner bar is zero gaps.

### FINAL re-audit — browser-core (§1–§3) — LANDED 2026-12-03 ~08:36 PKT (proof `proof-final-reaudit-browser-core.md`, 35,599 bytes)
**Headline: NOT zero gaps — 4 items remain, all P2, no P0/P1.** Counts verified by the lane (no miscount found — §1=38, §2=23, §3=29, total 90): 86 rows verified done (incl. 3 n/a, 1 correctly-not-built, 1 recorded divergence), 4 rows still open. First audit's 8 open items: CLOSED in code — R-1 B4 surrogate factory (`SurrogateResponses.kt` wired at `WebPageClient.kt:340`), R-2 A9 subdocument heuristic (`RequestPipeline.kt:424`, Sec-Fetch-Dest first), R-3 relay activation (host override `FulgurisBrowserHost.kt:931-932`, transport at `WebPageClient.kt:258/285/367`), R-7 iOS platform quirk (`WebViewSettingsApplier.kt:458-459`); STILL OPEN — R-4 pref splits, R-5 reload nuance, R-6 UserScriptAPI half; PARTIALLY CLOSED — R-8 (ajax closed, popup already closed, other five modes interface constants). Remaining gaps (all P2, coordinator spot-verified in code): R-4 — `autofillEnabled`/`wideViewportEnabled` exist only as interface defaults, ZERO overrides anywhere (grep empty); behaviour matches 1DM's defaults (true/true), configurability-only. R-5 — reload nuance unimplemented, applier comment `WebViewSettingsApplier.kt:232-240` says so explicitly (no global JS pref). R-6 — `UserScriptAPI` exists nowhere (only a KDoc mention, `DocumentGeneration.kt:26`); K2-owned, Beta.7. Class-(c) hunt: none (EWebView ScaleGestureDetector / StartPageInputConnection inner classes specify no FEATURE_MAP behaviour — adjudicated not gaps). **Coordinator adjudication (2 lane claims CORRECTED):** (1) The lane says the §21 "Subdomain inheritance" row "still reads done" — WRONG. It reads **partial** (checklist line 563, flipped by the doc lane, citing the walk-up-live-but-ungated evidence + Batch J ownership). (2) The lane says R-8's five modes have "no §21 row, no Batch J row" — WRONG on both. The §21 grouped row exists (checklist line 561, six getters, "not started — Batch J") AND plan.md line 454 explicitly states Batch J owns "the six §21 script-mode getters (re-audit R-8)". R-8 as a *plan gap* is therefore CLOSED; the code work is Beta.7 Batch J, owned and recorded. **Net for Beta.6 scope: this span IS zero-gap.** The 4 remaining items are all Beta.7-planned work with owning batches (J: R-4, R-5, R-8 code; K2: R-6) — not Beta.6 gaps. Doc nits recorded (no behaviour impact): stale "stays dormant until Batch K2" KDocs (`DocumentStartScripts.kt:1072`, `DomainSettings.kt:168`), stale "exact-host matching" KDoc (`SiteSettingsResolver.kt:15`), stale `staticUrlResponse` "(null until decoded)" KDoc — candidates for a trivial cleanup sweep, not behaviour gaps.

### FINAL re-audit — settings-misc (§16–§25 + §27–§29) — LANDED 2026-12-03 ~08:37 PKT (proof `proof-final-reaudit-settings-misc.md`, 52,055 bytes)
**Headline: NOT zero gaps — but zero Beta.6-scope code gaps, zero class-(c) misses.** Span counts (152 rows: §16–§25 114 + §27–§28 17 + §29 Beta.7 21): 41 verified done / correctly not-built / plan-only / n/a / 0-violation · 10 partial (remainder Beta.7) · 101 Beta.7 not-started · **0 still open in Beta.6 scope**. Every "done" row verified in code. Counts — G-1/G-2 settlement HOLDS at 550 (lane's direct recount: §3 = 29, §28 = 8, total 550; its first script run said 549 — its own header filter wrongly excluded one §3 data row, corrected and documented in the proof). Batch map sums to 550; staging Beta.6 = 390, Beta.7 = 126, both verified by arithmetic. G-1–G-16: CLOSED — G-1, G-2, G-3, G-4, G-6, G-7, G-9, G-10, G-11, G-13 (B4-surrogate lane), G-14 (K4 composition sentence), G-16 (Batch L adopt-or-diverge sentence). HALF-CLOSED — G-5, G-8, G-12 (checklist rows flipped correctly, matching `plan.md` batch text never updated — see F-1/F-2/F-4). OPEN as cleanup only — G-15: all four MCP/Firebase remnants still present (coordinator verified: `DownloadStatus.MCP` enum value at `core-data/.../DownloadStatus.kt:61`; Firebase TODO at `TabsManager.kt:489`); still not violations, still non-gate. **New findings F-1–F-5, all class (d) P2 doc/plan staleness, no code work — coordinator verified each in `plan.md`:** F-1 — Batch K1 still lists system-autofill wiring as a deliverable (:509) though §17 row 7 is now n/a; F-2 — Batch K3 still lists find-in-page verification + search-view build (:578-579) though the row is done and OmniboxBar ships; F-3 — Batch I exit criteria still claim Batch I owns the WebRTC guard injection (:428) though F-SCRIPTS built it (`DocumentStartScripts.kt:1256`, `:1337`); F-4 — K4 lists both per-site flags as to-build (:596) without noting the `httpsEverywhere` half already ships (`WebPageClient.kt:357-359`); F-5 — zero hits for A7/A14/`autofillEnabled`/`savePasswords`/global-JS in `plan.md` (grep count 0), though both live in checklist §1 rows. **Beta.7 plan completeness:** every Beta.7 row owned (I 22 · J 31 · K1 11 · K2 10 · K3 18 · K4 7 · L 27 = 126; all 21 Beta.7 UX rows owned, none double-owned); K4/F-RELAY composition ✓, L tile adopt-or-diverge ✓, J relay-mode UI + tri-state migration + `isUseForSubDomain` gate ✓, Batch I FFmpeg pre-start requirement ✓; only A7/A14 missing (F-5). Torrent (Batch M) plan-only verified: `feature-torrent/` has no production source (manifest + placeholder test only); zero `jlibtorrent`/`libtorrent`/`parse_magnet` hits; plan gates on the owner's go-ahead. Class-(c) hunt: none (including `FolderPicker`, which has its own §9 row, done via SAF). **Follow-up spawned:** docs-only lane to fix F-1–F-5 in `plan.md` (proof `proof-gap-plan-staleness.md` to come). G-15 stays recorded non-gate cleanup — removing an unused enum value + KDoc + reference strings is code work with regression risk for zero behaviour gain; not a gate.

### FINAL re-audit — capture-downloads (§4–§11) — LANDED 2026-12-03 ~08:37 PKT (proof `proof-final-reaudit-capture-downloads.md`, 45,492 bytes, 599 lines)
**Headline: NOT zero gaps — one still-open item (F-1, P1).** Span: 202 rows (§4 37, §5 25, §6 14, §7 57, §8 10, §9 40, §10 6, §11 13 — direct count; +2 vs the first audit's 200 from the two new §4 rows). **198 verified done, 1 partial, 3 correctly not-built/plan-only** (2 torrent, owner-deferred; 1 aspsine library, §27 decision). All 7 first-audit open items (R-1–R-7) CLOSED in code: R-1 SW trigger (`prepareSwForDownload` at `FulgurisBrowserHost.kt:2080`, called from all three production sites — `resolveDownload` :2485, `openLinkDownloadEditor` :2384, `startGrabberDownloads` :2224; media sheet / long-press / Grabber per-item all route through the editor-open path); R-2 relay (host override :931-932; residual: no per-site UI sets the field yet — Batch J, Beta.7); R-3 popup notice (8 s auto-dismiss gone, Dismiss button added, FIFO `PendingPromptQueue` :518); R-4 per-download scheduling (v2 "Schedule" action `DownloadsScreen.kt:535`, `NeoViewModel` save/remove with re-arm, factory wired `MainActivity.kt:689`; driver + boot re-arm + queue re-arm all verified live); R-5 cookie aliases (both delete paths remove the alias — `DownloadCommands.kt:309`, `DownloadServiceCommand.kt:219`); R-6 notifyBatch tests (5 direct tests, `LinkExpiredNotifierTest.kt:276-331`); R-7 drain-failure cause (both `runServiceWorker` fallback branches pass `SW_DRAIN_FAILED` — `EngineImpl.kt:6269,6281`; reason survives the gate-pass). §9 skip rule verified agreeing (`decideSkipEditor` returns ShowEditor first for blob/data-URI/SW; host passes `isServiceWorker = prepared != null`) — the editor-skip-sw proof is correct that the old test encoded the wrong expectation. **New finding F-1 (P1, still open) — coordinator-verified in code:** SW drain missing on the REFRESH path. `resolveRefreshCapture` (`:2593`) receives a `prepared` but only ever CLOSES it (error path, blocked path, after `coordinator.onCapture`) — never attaches it; the `CapturedDownload` carries no `swPrepared`; AUTO feeds the engine without a drain; the manual editor is built from `DownloadRefresh.buildRefreshInfo(info, captured)` with no Prepared; nothing ever CALLS `prepareSwForDownload` for the refreshed URL (only call sites :2224/:2384/:2485); the refresh attachment hardcodes `isServiceWorker = false` (`BrowserRefreshCoordinator.kt:103`) and `preparedId = null` (`:106`). A worker-served refreshed link resumes over HTTP and fails for worker-only content. **Fix lane spawned** (proof `proof-gap-refresh-sw-drain.md` to come). The §10 "Refresh link" row (line 369) was flipped by the coordinator from done to `partial — 2026-12-03 (final re-audit F-1)` (the fix lane flips it back to done only if green). F-2 (P2, latent): `onOverlayVideoPlayerDownload` (`:2831-2872`) never prepares, but has ZERO production callers today (§16 not hosted) — fix when the overlay player lands (Beta.7 Batch I), not a Beta.6 gap. Class-(c): none. Doc nits: the SW page-side JS is embedded Kotlin (`ServiceWorkerDownloadJs.kt`), not an asset file as the §4 row wording says (behaviour identical); the checklist header §4 cell read "§4: 34" (true §4 is 37) — **coordinator corrected it to 37 in the header line** (single occurrence, line 24) while landing this entry.

### Plan-staleness follow-up (F-1–F-5) — LANDED 2026-12-03 ~08:38 PKT (proof `proof-gap-plan-staleness.md`, 7,810 bytes)
**Coordinator-verified in `plan.md` (docs-only, no code touched):** F-1 — K1 system-autofill wiring struck as a deliverable (:518; duplicates §1 step 2, G-12; K1 builds only the password-manager pref explicitly, distinct from §1 step 2's `autofillEnabled` — the A7 split from step 12's `savePasswordsEnabled`; also carries the F-5 K1 sentence). F-2 — K3 find-in-page → verify existing implementation + tick, search view → verify-and-tick only, `OmniboxBar` already ships, no second build (:596). F-3 — Batch I exit criteria corrected (:431; WebRTC guard injection already built by F-SCRIPTS, `DocumentStartScripts.kt:1256`/`:1337`; Batch I owns only the player page-side script). F-4 — K4 annotated (:614; `httpsEverywhere` half already ships, per-site field + pipeline consult; K4 builds only per-site `removeIdentifyingHeader`). F-5 — Batch J gained the open-question bullet (:473/475; add a global JS pref `cb_javascript` default true, or record per-site-only behaviour as an accepted divergence — NO decision invented, recorded open with both options). No checklist row status changed, no batch counts or ownership changed (550-row batch map and Beta.6 390 / Beta.7 126 staging unaffected). G-15 dead-code remnants untouched as instructed. One unsettled item (in proof): the Batch J global-JS-pref decision itself, genuinely open by design.

### FINAL re-audit — tabs-crash (§12–§15 + §26) — LANDED 2026-12-03 ~08:39 PKT (proof `proof-final-reaudit-tabs-crash.md`, 36,367 bytes)
**Headline: NOT zero gaps — but zero P0/P1, zero behaviour gaps vs 1DM.** All seven first-audit items (R1–R7) closed in code or by recorded doc decision. Per-row tallies (69 rows in span): §12: 9 done / 4 partial / 1 n/a / 1 deliberate divergence · §13: 11 done / 2 partial · §14: 11 done · §15: 10 done / 2 partial · §26: 17 done / 1 plan-only (torrent). **Total: 58 verified done, 8 accepted partials, 3 non-done-by-design.** R1 CLOSED — `SafeMode.rearmMarker()` (`SafeMode.kt:146`); host re-arms as first statement of `onPageStarted` for the current tab (`FulgurisBrowserHost.kt:1213`) and clears unconditionally on every `onPageFinished` (`:1237`); `startupMarkedClean` has zero hits anywhere. R2 CLOSED — verified override-by-override: **20/20** `WebPageClient` overrides guarded (`failOpenCallback` at `WebPageClient.kt:1421`; HTTP-auth/form-resubmission/Safe-Browsing answer their handlers in catch); **22/24** `WebPageChromeClient` overrides guarded — the 2 exceptions (`requestPermissions`/`requestResources`) are only called from inside guarded `onPermissionRequest` (transitive coverage). No global uncaught-exception handler. R3 CLOSED — `openPopupTab` (`FulgurisBrowserHost.kt:1852`) catches, logs, shows the A6/A7 dialog via `popupTabFactory` seam; `PopupTabFailureTest` 2 tests exist. R4 CLOSED as doc decision (n/a) — FEATURE_MAP §12 (`FEATURE_MAP.md:369`) names no exact-current flows; refresh uses explicit `START_OF_TAB_LIST`. R5 CLOSED — pipeline consults `httpsEverywhere` (`WebPageClient.kt:357-359` → `RequestPipeline.kt:219`); row reads done. R6 CLOSED except N3 (see below) — direct cell-aware recount: true total 550, end-table (line 677) sums to 550, per-section counts match (§3 29, §4 37); `plan.md` Batch E = 37. R7 CLOSED — `SslBypassSettleTest` 3 tests + `AskOpenTabQueueTest` 2 tests exist (real host, `onCreateWindow`). Crash loop end-to-end guarded: intercept throw fail-open; restore guarded per-load via marker + `dropCrashedCurrentTab`; renderer crash guarded (card, retry threshold 3, immediate session exclusion on both reload paths); close-browser escape deletes saved tabs first. Engine progress fix in place: `DROP_OLDEST` (`EngineImpl.kt:1141`) + `tryEmit` for Progress (`:7547`); all three paths funnel through `emit()`; limiter untouched. Class-(c): none. **Still-open items (all P2) — coordinator-verified in code:** N1 (new, code) — `onReceivedSslError`: a throw in either pre-cancel check (`domainSettings.ignoreSslErrors(domain)`, `sslBypassOnce.remove(error.url)` — both before `handler.cancel()` in `onReceivedSslErrorUnsafe` `:891`) leaves the `SslErrorHandler` unanswered (load stalls, no crash); the guard test (`WebViewCallbackGuardTest.kt:186-207`) pins `wasCancelCalled()==false && wasProceedCalled()==false` — i.e. it encodes the current buggy behaviour. Fix shape: catch around the guard → `handler.cancel()`, mirroring the HTTP-auth callback. **Micro fix lane spawned (N1+N2).** N2 (known residual, persists) — a throw in `onPageStarted` before the host call skips that load's re-arm (`host.onPageStarted` is the LAST statement of `onPageStartedUnsafe`, `:779`; everything above it can throw first); worst case one extra crash, not a loop. Fix shape: re-arm before the throwing code (minimal host seam). **Same micro fix lane.** N3 (doc-only) — **STALE, already closed by the coordinator: the header paragraph line 24 now reads "§4: 37" (fixed while landing the capture-downloads entry); the numbers sum to 550. No action.** **maybeEmit correction (coordinator-verified in code):** the MEMORY.md open item "DownloadProgress.maybeEmit stops emitting after fullSpeedWhenAway flips back — UI progress would freeze" has NO mechanism in the tree — `maybeEmit` (`EngineImpl.kt:1046-1063`) gates purely on time (`now - lastEmitMs < intervalMs`) + `mutex.tryLock()` and never reads `fullSpeedWhenAwayEnabled` or the limiter (`fullSpeedWhenAwayEnabled` :1150, collected :1268, used only by the limiter). Follow-up CLOSED as "no mechanism found" unless the owner reproduces it on-device with logs. Limitation (lane): read-only, no builds/tests run; test outcomes cited from fix proofs' recorded runs; JUnit XMLs not re-parsed.

### N1+N2 micro fix (final re-audit residuals) — LANDED 2026-12-03 ~08:48 PKT (proof `proof-gap-ssl-handler-rearm.md`, 9,078 bytes)
**Coordinator-verified in code + 4 XMLs re-parsed fresh (10/0):** N1 — the two pre-cancel checks in `onReceivedSslErrorUnsafe` (`WebPageClient.kt:927-945`) are now wrapped in try/catch; on throw the handler is answered with `runCatching { handler.cancel() }` and the function returns with no dialog (mirroring `onReceivedHttpAuthRequest`); post-cancel dialog code untouched; stale override comment corrected. N2 — smallest seam, full call NOT reordered: new default interface method `FulgurisHost.rearmCrashMarker(tab)` (`FulgurisHost.kt:123`, default no-op so existing hosts/fakes compile unchanged); `FulgurisBrowserHost` overrides it (current-tab-only `safeMode?.rearmMarker()`, :1203) and `onPageStarted` now calls it (:1223, behaviour identical); `onPageStartedUnsafe` calls it FIRST (:705-706, `runCatching`, failure logged) before any fallible work. Double re-arm is harmless (`rearmMarker()` idempotent). `SafeMode.kt`, `onPageFinished`, crash-card paths untouched. **Test-expectation correction (NOT a weakening, verified in the test file):** `WebViewCallbackGuardTest`'s SSL test pinned the buggy behaviour — the old expectation is kept as a comment at :207 (`wasCancelCalled() == false && wasProceedCalled() == false`), and lines 216/250 now assert `wasCancelCalled()` is true (plus `proceed()` not called, no dialog). Strictly more is asserted now; the expectation changed because the behaviour changed (unanswered → answered with `cancel()`). New tests: throwing `sslBypassOnce.remove` (ReflectionHelpers field swap, no production seam needed) → handler cancelled; throwing step in `onPageStartedUnsafe` (throwing `darkMode`) → `crashMarkerRearms == [tab]` while `pageStartedTabs` is empty. Tests: WebViewCallbackGuardTest 13/0 (11 pre-existing + 2 new, per proof — XML wiped by a later sibling run, count stands from proof) + fixture classes TabCreateFailureTest 4/0 + DeleteSavedTabsTest 1/0 + WebPageTabRenderProcessGoneTest 3/0 (re-parsed fresh, age 257 s) + CrashLoopRearmTest 2/0 (re-parsed fresh, age 46 s) = 23/0 total, 0 failures/errors/skipped. No checklist row flipped (residuals, not rows — the proof is the record). **Both final re-audit P2 code residuals are now CLOSED. Remaining open work: the refresh SW-drain fix lane (F-1, P1) only.**

### F-1 refresh SW-drain fix — LANDED 2026-12-03 ~08:56 PKT (proof `proof-gap-refresh-sw-drain.md`, 15,228 bytes)
**Coordinator-verified in code + 7 XMLs re-parsed fresh (77/0):** the refresh path now prepares — `prepareSwForDownload` called at `FulgurisBrowserHost.kt:2671` inside `resolveRefreshCapture` (`incomingPrepared ?: prepareSwForDownload(...)`, same installed + controlled + same-origin trigger, 8 s deadline, fail-fast, HTTP fallback). All four production call sites now exist (:2235 multi-select, :2395 editor-open, :2498 resolveDownload, :2671 refresh). AUTO: `CapturedDownload.swPrepared` → `BrowserLinkRefresher.mapEvent` → `RefreshedLink.swPrepared` → engine `swDrains[id]` in `applyRefreshedLink` (`EngineImpl.kt:5819`, both match-resume and mismatch-restart branches); drain failure still falls back to HTTP. MANUAL: both `DownloadRefresh.buildRefreshInfo` overloads carry the drain; the editor holds it (dismiss closes, confirm records `lastConfirmedSwPreparedId` before closing and hands it to the engine via `replaceUrlAndResume` → new `DownloadEngine.attachSwDrain` seam — `DownloadEngine.kt:49`, `EngineImpl.kt:2504`, called from `DownloadCommands.kt:629`). Row is read first in `DefaultDownloadCommands`, so a drain is never stored for a gone row. Attachment: `isServiceWorker = download.sourceType == SourceType.SERVICE_WORKER` (`BrowserRefreshCoordinator.kt:111`, no longer hardcoded false); `preparedId` stays null (no live Prepared exists at open time — documented, the live one attaches at capture time). Close-on-error/blocked preserved (check exception, blocked/redirect, unconsumed captures still close the Prepared exactly once). **Second bug found by the new tests, fixed in production (not by weakening tests):** the first version passed the drain but 3 host tests failed on an unexpected `release` — closing the referer tab destroys the tab's bridge (`WebPageTab.destroy()` → `ServiceWorkerDownloadBridge.destroy()` closes every active Prepared), which would have killed the drain before the engine used it. Fix: new `RefreshSwDrain` decorator (`FulgurisBrowserHost.kt:2612`, used :2722) whose `close()` releases the stream AND closes the referer tab (posted to Main); the immediate tab close in `resolveRefreshCapture` is now skipped only when a drain is carried. Plain refreshes still close the tab at once. Playlist rows can't use a drain (segment coordinator runs first), so the drain is closed there instead of stranded — documented limitation, refresh still completes over HTTP. Tests: DownloadRefreshTest 7/0 + LinkRefreshFlowTest 11/0 (re-parsed fresh, age 498 s) + DownloadCommandsTest 39/0 + SwHandoffEngineTest 7/0 (incl. new AUTO drain test: unreachable fresh URL + drain → COMPLETED with the drain's bytes) + QuickAccessTest 4/0 + UiRoutingTest 2/0 + NeoViewModelScheduleTest 7/0 (re-parsed fresh, age 56 s) + FulgurisBrowserHandoffTest 51/0 (46 baseline + 5 new F-1 tests) + NeoStateDownloadEditorTest 33/0 + BrowserRefreshCoordinatorTest 12/0 (per proof — XMLs wiped by the later N1/N2 lane's :app run, counts stand from proof). 15 new tests total. Untouched: single-link/multi-select/media-sheet/long-press paths, engine progress emit, SafeMode, TabsManager, MainActivity, crash-lane regions, refresh UI. Checklist §10 "Refresh link" row (line 369) flipped `partial` → `done — 2026-12-03 (F-1 fix lane)`; §4 header verified already correct ("§4: 37 / Total: 550") and left unchanged. Known limitations (proof §6): worker-served playlist refreshes can't drain (closed, HTTP fallback); a paused/long-queued drain keeps its referer tab open until the drain ends; AUTO match-branch refresh re-downloads the full file through the worker (HTTP resume is impossible for worker-only content). **F-1 is CLOSED. This was the last Beta.6-scope code gap from the final re-audit.**

### FINAL VERDICT — Beta.6 scope: ZERO GAPS (2026-12-03 ~08:56 PKT)
All 4 final re-audit lanes landed (proofs `proof-final-reaudit-browser-core.md`, `proof-final-reaudit-capture-downloads.md`, `proof-final-reaudit-tabs-crash.md`, `proof-final-reaudit-settings-misc.md`); every finding they raised in Beta.6 scope is now fixed in code and verified green, or adjudicated as a phantom / stale observation / Beta.7-owned / accepted divergence / owner gate. Checklist: **550 rows** (Beta.6 390, Beta.7 126, M 8 plan-only, §0 9, §27 9, §28 8), header + end table + plan batch map all reconcile at 550. Original audit: 80 findings (2 P0, 32 P1, 46 P2) — all closed. Crash-fix lane's area confirmed in the tree (final re-audit tabs-crash: crash loop guarded end-to-end). What remains is NOT Beta.6 scope: Beta.7 batches I–L (126 rows, every row owned, plan complete except the Batch J global-JS-pref decision, recorded open); accepted partials/divergences (listed in the checklist rows themselves, e.g. A4 multi-window guard, rate-limiter bypass on the SW drain, demo-mode drain shape); owner gates (FFmpeg LGPL acquisition, OQ-1 Dropbox consumer, OQ-2 save tokens, OQ-5 bookmarklets, Ketch engine decision, C-01 Google G logo asset, Play account type, production signing); non-gate cleanup G-15 (dead MCP/Firebase remnants); latent F-2 (overlay-player download path, zero production callers until Batch I hosts the player); known bounds (sequential multi-select prepares ~N × 8.5 s worst case on a silent worker; paused/long-queued drain keeps its referer tab open; AUTO match-branch refresh re-downloads the full file through the worker; playlist refresh can't drain). Next steps are the parent's: push + CI + rebuild the Beta.6 APK from the fixed tree + phone verdict — none of that is in this coordinator's scope (no push/CI/SSH per task).
