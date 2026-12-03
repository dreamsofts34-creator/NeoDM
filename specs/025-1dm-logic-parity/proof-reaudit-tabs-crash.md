# Final re-audit — Spec 025 (1DM logic parity), tabs / crash / SSL / permissions / engine (§12–§15 + §26)

Date: 2026-12-03. Lane: read-only re-audit (no edits, no builds/tests, no push, no SSH).
Tree: `~/workspace/project-neo`, main head `5dcac84d` + all gap-fix batches landed
(F-ENGINE, F-SCHEDULER + both re-arms, F-DOWNLOADS-LIST, F-APP-CHROME,
F-GRABBER-SEARCH, manifest flags, F-HANDOFF + Gap 15 hook, F-TABS-CRASH,
F-BROWSER-SETTINGS + host one-liners, F-SCRIPTS, F-RELAY, crash-fix lane).

Method: re-read FEATURE_MAP §12–§15 + §26 in full and verified EVERY "done"
row in code (never trusting row text). Sources: `1dm-parity.md` (checklist),
`proof-gap-audit.md` (first audit, 80 findings), `proof-gap-tabs-crash.md`,
`proof-crash-search-restore.md`, and the tree itself. Clean-room throughout:
1DM research used for analysis only; no 1DM code/strings/assets copied.

## 0. Counts

| Span | Rows | Verified done (code) | Partial / accepted divergence | Plan-only | Still open |
|---|---|---|---|---|---|
| §12 Tabs | 14 | 8 | 5 | 0 | 1 (exact-current row, see R4) |
| §13 Renderer crash | 11 | 9 | 2 | 0 | 0 |
| §14 SSL errors | 11 | 11 (incl. httpsEverywhere — code done, row stale, see R5) | 0 | 0 | 0 |
| §15 Permissions | 12 | 10 | 2 (1 deliberate, 1 Batch I remainder) | 0 | 0 |
| §26 Engine model | 18 | 17 | 0 | 1 (torrent, plan only) | 0 |
| **Total in span** | **66** | **55** | **9** | **1** | **1** |

"Partial / accepted" = behaviour verified in code as the recorded
equivalence/divergence (richer model, deliberate divergence pinned by test,
or a Batch I / plan-only remainder outside this span). None of the 9 is a
live behaviour gap in this span.

Checklist-count reconciliation (the task's explicit ask — **the counts do
NOT reconcile as written**, see §4/R6):
- True data-row total in `1dm-parity.md`, counted directly: **542**.
- The coverage table's own per-section numbers sum to **541**, while its
  Total row says 542 (accidentally right). Three per-section numbers are
  stale: §3 28 actual vs 29 tabled, §4 35 actual vs 34 tabled,
  §14 11 actual vs 10 tabled.
- `plan.md` batch map sums to 541 against its claimed 542; the stale batch
  is **E (34 vs §4's actual 35)**.
- The audit's "§9 40→41" claim is wrong: §9 has **40** rows and the new Gap 16
  row IS present (`1dm-parity.md:185`, `takePendingSwPreparedFor`) — the base
  must have been 39, not 40.

## 1. Per-row verdicts

### §12 Tabs (14 rows)

| Row | Verdict | Evidence |
|---|---|---|
| 9-arg `newTab(...)` signature | partial — accepted | NeoDM API differs by design; `newTabAt` + enum routing is the ported behaviour (see rows below). No behaviour gap. |
| Insert at explicit index `i3` (append if out of range) | verified done | `fulguris-core/.../browser/TabsManager.kt:649-657` `newTabAt` + `clampTabInsertIndex`; single insertion primitive. |
| New-tab placement at `indexOfCurrentTab()+1`; append only with no current tab | verified done | `app/.../neo/FulgurisBrowserHost.kt:2683-2689` (`AFTER_CURRENT_TAB`, blank → `END_OF_TAB_LIST`), `:2714` background open, `:1817` popup `AFTER_CURRENT_TAB`. |
| Some flows open at `indexOfCurrentTab()` exactly | **still open** | Row `not started`; claim "no NeoDM flow needs exact-current placement" is unverified — FEATURE_MAP names no such flows, so it cannot be confirmed or refuted from the map. See R4. |
| Tab-create failure: non-cancelable dialog (message + exception class), dismiss closes browser if zero tabs | verified done | A6/A7: `TabsManager.kt:337,372,383,1132` (restore/duplicate/import/recover/initialize wrapped via `host.onTabCreateFailed`), `:1286` `formatTabCreateFailureDetail`; `FulgurisBrowserHost.kt:1116` → `NeoState.showTabCreateFailed`; `BrowserDialogs.kt` renders detail as second line. |
| Restore: `restoreState`, `restoreLostTabs`, `restoreIncognitoSavedTabs` | partial — accepted | Restore works via `RECENT_TAB_INDICES` + `restoreTabsOnStartup` toggle; incognito tabs are never restored by design, pinned by test (`TabSessionPersistTest.kt:23` `incognito tab never persists`). |
| Last tab id keys `blotab`/`blotabig` | partial — accepted | No separate keys (grep: zero `blotab` hits in `app/`, `fulguris-core/`, `core-data/`); `RECENT_TAB_INDICES` is the equivalent single source. |
| Tab URLs as `StringPair` lists | partial — accepted | `PersistedTab` records (url + title + scroll) — richer than `StringPair`. |
| Single-tab restore reuses existing tab when URL matches | verified done | `FulgurisBrowserHost.kt:3850-3856` (lone saved home page reuses existing home tab) + `importTabStoreTabs` path. |
| Incognito URLs in `incognito_browser_tab_urls`, DELETED after restore | not started — deliberate divergence | Incognito URLs are never persisted at all (pinned by test, see above); there is no table to delete from. Accepted. |
| `restoreLostTabs` pref (default ON) | verified done | `NeoState.kt:789-790` default `true`; `SettingsScreen.kt:207-208` "Restore tabs" toggle; `NeoSettingsSync.kt:367,654` persistence. |
| `removeTab(int)` synchronized | verified done | `TabsManager.kt` `@Synchronized private fun removeTab(position: Int)`. |
| Closed-tab restore (URL + scroll/title; menu + undo SnackBar) | verified done | `FulgurisBrowserHost.kt` `recentlyClosed` / `syncRecentlyClosed()`; verified existing in first audit (spec 022 E-5). |
| `TabNumberChangedListener` equivalent | verified done | `TabsManager.kt` init `addTabNumberChangedListener`; `newTabAt` notifies listeners on every add (`:656`). |

### §13 Renderer crash (11 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Log tags `"Killed but recovered"` + `"WebViewCrash-"` | verified done | `WebPageTab.kt:1745-1750`: `FulgurisLog.tag("WebViewCrash-$id").e(...)` when crashed, `.tag("Killed but recovered").i(...)` when killed. |
| Null EWebView → return `false` | verified done | `WebPageTab.kt:1713-1723` `onRenderProcessGone`: `view == null \|\| liveView == null` → `false`, before the stale-view branch. |
| Gone-view-is-not-current: destroy silently, return `true`, no card | verified done | `WebPageTab.kt:1726-1736` (`view != liveView` → `runCatching { view.destroy() }`, return `true`). |
| Save URL + title + scroll + `isLazyLoad()` before destroy; URL fallback to `mWebViewUrl` | partial — accepted | URL + title + scroll saved via `getModel()` → `webViewState()` (`WebPageTab.kt:1187-1198`, `WebView.saveState` preserves scroll + URL); `isLazyLoad` has no NeoDM equivalent (no lazy-load concept). |
| `didCrash()` branch: killed + empty/`about:blank` → silent remove; else crash dialog | verified done | `FulgurisBrowserHost.kt:1312-1317` + `shouldSilentlyRemoveCrashedTab` (`:3839-3840`: `!crashed && (blank \|\| about:blank)`). |
| Per-tab retry tracking (`ConcurrentHashMap`, threshold 3 → no Reload) | verified done | `FulgurisBrowserHost.kt:595` `ConcurrentHashMap<Int, Int>`; `:1328-1332` count+1; `CRASH_RETRY_LIMIT = 3` (`:3831`); `canRetryAfterCrash` (`:3847`). Cleared on page finish (`:1201`). |
| On retry: remove tab id from retry map AND delete saved URLs (`delete from browser_tab_urls where tab_id = ?`) | partial — verified functionally complete for the retry path | No `TabStore` row deletion exists — but the session file IS the live restore source, and `reloadCurrent()` sets `tab.excludeFromSession = true` + `tabsManager.saveState()` **immediately** on both paths (`FulgurisBrowserHost.kt:2960-2961` frozen, `:2974-2975` live); `saveCurrentSession` filters via `shouldPersistTabInSession` (`TabsManager.kt:790`). Re-verified after F-TABS-CRASH's edits — that lane did not touch this path except to strengthen it (A1 delete). Residual nuance: a legacy `TabStore` row holding the crashed URL could re-import on a first-run migration only. |
| Dialog actions: reload / close tab / close browser (`deleteSavedTabs`) | verified done | A1: `TabsManager.kt:173-175` `deleteSavedTabs()` + `discardSavedTabs` flag; `:758-759,810` later saves delete instead of writing; `FulgurisBrowserHost.kt:1120-1129` `closeBrowser()` deletes before `finish()`. |
| One-card guard (`isCrashDialogShowing` atomic, cleared on dismiss) | verified done | `FulgurisBrowserHost.kt:604` `AtomicBoolean crashCardShowing`; `:1328` `compareAndSet`; `clearCrashCard()` (`:1338-1341`) on every dismiss path; cleared on Reload (`:2962,2976`). |
| "Aw, Snap!" `CrashedTabCard` + Reload, no auto-reload | verified done | Spec 023 B-04, kept; extended in H (Close tab / Close browser). |
| "Close browser" action in card overflow | verified done | Action exists as a card button, not an overflow menu (OUR card layout). |

### §14 SSL errors (11 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Cancel-first (`handler.cancel()` BEFORE any dialog) | verified done | `WebPageClient.kt:824` `handler.cancel()` precedes dialog build (`:852+`); remembered-ignore (`:809-813`) and one-time bypass (`:816-819`) checked before the cancel. |
| Per-tab `SslState` (type + error + URL), shown in site-info / omnibox lock | verified done | `WebPageClient.kt:223` `var sslState: SslState` (per-tab client); `:694,836,190` transitions Invalid/Valid; error reflected immediately (`:834-837`). |
| Error details via `i.x73`, message `" - "`-joined | verified done | `WebPageClient.kt:848-852` `getAllSslErrorMessageCodes` + `joinSslErrorDetails`. |
| Dialog, three outcomes: proceed / stay / "always ignore for this site" | verified done | `host.showSslErrorDialog(domain, ...)` (`WebPageClient.kt:852-861`); Proceed adds `sslBypassOnce` + reloads; Stay leaves the cancelled load dead. |
| Remembered decision → proceed without re-asking | verified done | `WebPageClient.kt:809-813` `domainSettings.ignoreSslErrors(domain)` → `handler.proceed()` first. |
| Per-site `ignoreSSLErrors` flag (explicit choice only) | verified done | Flag set only from the interstitial's "always ignore" choice; honoured on next visit (`:809`). |
| Per-site `ignoreSSLErrors` revocable from site-info sheet | verified done | `SiteInfoSheet.kt:150-166` "Ignore SSL errors" row toggles the flag off; turning off means the next SSL error asks again. |
| Per-site `getHttpsEverywhere()` flag | **verified done in code — checklist row STALE** | The pipeline DOES consult it: `WebPageClient.kt:347-348` passes `httpsEverywhereForPage = { domainSettings.httpsEverywhere(hostOf(pageUrl) ?: "") }`; `RequestPipeline` has the `httpsEverywhereForPage` step-6 hook. The row still reads "partial — 2026-12-02 (H): the accessor exists; no pipeline step consults it". See R5 — checklist fix only, no code work. |
| Stranded-tab rule (spec 023 B-02) | verified done | Kept; `SslStrandTest` green per F-TABS-CRASH proof. |
| D2: one-time bypass spent on successful load | verified done in code | `WebPageClient.kt:186-189` `settleSslStateAfterLoad` (removes bypass entry; drops stale `sslErrorUrls` entry + restores `SslState.Valid`); called from `onPageFinished` fully-loaded path only (`:553`, skip path returns early); bypass also consumed on error re-fire (`:816`); `sslErrorForCurrentLoad` flag (`:159`, set `:829`, reset on start `:642`) keeps bypassed-load entries. **No dedicated unit test** — see adjudication §3. |
| D3: `sslErrorUrls` cleaned up on resolve / tab destroy | verified done in code | `WebPageClient.kt:165-169` `clearSslErrorState()` clears `sslErrorUrls`, `sslBypassOnce`, flag; called from `WebPageTab.destroyWebView()` (guarded by `::webPageClient.isInitialized`); settle removes fixed-cert entries (`:189-190`). **No dedicated unit test** — see adjudication §3. |

### §15 Permissions (12 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Three-state per-site model (0 deny / 1 allow / 2 ask) for location, camera, mic | verified done | `FulgurisBrowserHost.kt:1520-1533` (geolocation: `resolvePermissionGrant` over session + stored) and `:1645-1660` (camera/mic via `onWebRtcPermissionRequest`); `SitePermission.CAMERA/MICROPHONE` mapped from `RESOURCE_VIDEO_CAPTURE`/`RESOURCE_AUDIO_CAPTURE` (`:1634-1640`). |
| Deny-silently + blocked message (code 7) for 0 | verified done | `FulgurisBrowserHost.kt:1525-1528` (geolocation) and `:1655-1659` (camera/mic) — `onResult(false)` + `state.toast(blockedPermissionMessage(...))`. |
| OS permission request then callback for 2 | verified done | `grantGeolocationWithoutDialog` (`:1548+`); `WebRtcPermissionsModel.requestPermission` (`WebRtcPermissionsModel.kt:53-94`) → OS flow → `grant`/`deny`. |
| Non-cancelable, non-auto-dismiss dialog (site name in title, multi-choice, +/−/neutral, persists) | partial — deliberate divergence | Dialog exists with multi-choice + persist, but it IS dismissible; dismiss = NeverAllow (`BrowserDialogs.kt:103` `onDismissRequest = { state.answerPermissionRequest(NeverAllow) }`). 1DM's is non-cancelable; NeoDM's dismiss maps to the harshest choice, so no permission is ever silently granted. Accepted. |
| Transient per-host map (session-only; 1 = deny, 2 = ask OS) | verified done | `SessionPermissionOverrides.kt` (session grants; unremembered denial recorded as session DENY — `FulgurisBrowserHost.kt:3204-3210`). |
| `onPermissionRequest` delegates after per-site gating | verified done | `WebPageChromeClient.kt:250-257` → `WebRtcPermissionsModel.requestPermission` → `host.onWebRtcPermissionRequest` (`FulgurisBrowserHost.kt:1629-1667`), which consults stored + session per-site grants; forward target is the host, not super (NeoDM architecture). |
| JS alert/confirm as dialogs (AtomicBoolean + JsResult) + queue | verified done | C1: `PendingPromptQueue<PendingJsDialog>` (`FulgurisBrowserHost.kt:553,1466-1500`); head-only display; dismiss drains via `BrowserDialogs.kt:280` `onDismissRequest = { state.answerJsDialog(null) }` → `completeHeadJsDialog`. |
| File chooser + camera capture | verified done | `WebPageChromeClient.kt` `onShowFileChooser` → `host.showFileChooser` (accept types + multiple flag forwarded); `openFileChooser` overloads. |
| WebRTC leak protection (per-site `blockWebRTCLeak`, `RTCPeerConnection` guard) | partial — in-span part done | Guard injection IS built (F-SCRIPTS: `WEBRTC_GUARD_SCRIPT` in every combined document-start script, bridge gate; per-site toggle in site-info sheet `SiteInfoSheet.kt:170+`; toggle reloads the tab — `FulgurisBrowserHost.kt` `blockWebRTCLeak` in `onSiteSettingsChanged` reload condition). The **player side** stays Batch I (checklist line 475, not started) — outside this span. |
| Per-site `getAllowOpenExternalApp()` + `getAskOpenTab()` | verified done | C2: `PendingPromptQueue<PendingAskOpenTab>` (`FulgurisBrowserHost.kt:543,1788` enqueue, `:2116-2118` answer completes head + shows next); dismiss drains via `NeoState.kt:3483-3485` `dismissOpenTabConfirm()` → `answerOpenTabConfirm(false)`. |
| P-2: permission store-key normalisation + migration | verified done | First audit (Batch H); no regression found in this re-audit's reads of the permission paths. |
| P-3: pending-request queue | verified done | `pendingPermissions` queue (`FulgurisBrowserHost.kt:1536-1538,1663-1665`) + `PendingPromptQueue` for JS/ask-open-tab (above). |

### §26 Download engine model (18 rows)

| Row | Verdict | Evidence |
|---|---|---|
| A/V split (independent audio/video finished/length + FFmpeg concat flags) | verified done | `DownloadEntity.kt:239-254` `avAudio*`/`avVideo*` fields (`avAudioAcceptRanges`, `avAudioFinished`, `avAudioLength`, `avVideo*`, `hasNoAudio`); G2 audio-leg + MediaMuxer pair-mux (first audit). |
| Per-part percents (`TreeMap<part, percent>`) | verified done | `DownloadEngine.kt:434,527` `perPartPercents: Map<Int, Float>`; `EngineImpl.kt:705` `lastPerPartPercents`; fed into `DownloadEvent.Progress`. |
| Persisted `Resume` object + `useDBResume` | verified done | `core-data/.../ResumeRecord.kt:28` (URL, ranges, validators, temp paths); `DownloadEntity.kt:265-270` `useDBResume = true`; `DownloadRepository.kt:89` read-on-resume. |
| Per-download speed limits (`downLimit`/`upLimit` + scheduler `downLimitScheduler`) | verified done | `downLimit` maps to existing `speedLimitBytesPerSec` (`DownloadEntity.kt:290-296`); enforced via `limiter.setDownloadRate` (`EngineImpl.kt:2853`); `downLimitScheduler` column (`Migrations.kt:368`) + evaluator (`DownloadScheduleEvaluator.kt:85`); `upLimit` stored for parity, not enforced (download-only engine — accepted, first audit B8). |
| Wi-Fi-only per download (`wifiOnly` / `wifiOnlyScheduler`) | verified done | `DownloadEntity.kt:68,291-298`; gate in `DownloadScheduleEvaluator.mayRunOnNetwork` (first audit). |
| `hidden` downloads (editor toggle; excluded unless "show hidden" is on) | verified done | `DownloadsListViewModel.kt:98-136` (`showHidden` StateFlow, default false, persisted `show_hidden`) + `:202-208` filter; "Show hidden" chip + "Hidden" marker (F-DOWNLOADS-LIST). |
| `systemDownload` + `systemDownloadId` | verified done | `DownloadEntity.kt:148-154`. |
| `retries` / `maxRetries` / `retriedInSession` | verified done | `DownloadEntity.kt:204-212`. |
| `fileMissing` flag | verified done | `FileMissingScanner.kt:22` (pure scan, COMPLETED rows with `publishedUri` only) + `DownloadCommands.kt:563-571` `scanMissingFiles()` sets/clears the flag; row shows "File missing" + Re-download wired to `redownload(id)`. |
| `isStream` (indeterminate UI, not 0%) | verified done | `DownloadEntity.kt:276-285`. |
| Identity fields mapped onto `DownloadEntity` | verified done | Spot-checked in code: `nameTitle`, `secureUri`, `scriptId`, `linkType`, `expandDetails` (`DownloadEntity.kt:92-120` + KDoc mapping the full set). |
| Network fields mapped onto `DownloadEntity` | verified done | G2 data-model survey (first audit) + F-HANDOFF Gap 2/17 (session cookie, page headers, captured UA, Content-Disposition now flow editor → enqueue → engine). |
| Progress/state fields mapped onto `DownloadEntity`/`DownloadSummary` | verified done | G2 survey (first audit); `percent` null-when-unknown in `DownloadSummary`. Minor unmapped fields (`left` derivable, `connectOk`/`connecting` transient, `downloadPerSize` semantics undefined, `isDeleting` purposeless) recorded in first audit B9 — no behaviour to build. |
| Segmented fields mapped onto engine state | verified done | Segment table + supervisor + connections policy (first audit G2 survey). |
| Torrent fields (`mTorrent`, `tempTrackers`) | plan only | §23, owner-deferred until after Alpha. Not a gap in this span. |
| Per-download `Scheduler` object (§11) | verified done | `DownloadScheduleEntity` + evaluator + runner; driver wired by F-SCHEDULER (service start + 60 s tick + network change + boot re-arm; both save-path re-arms landed). |
| Existing engine (segmented, resume, checkpointing) | verified done | Keep. |
| Progress events never stall a worker (DROP_OLDEST + tryEmit) | verified done | `EngineImpl.kt:1141` `events` flow `onBufferOverflow = BufferOverflow.DROP_OLDEST`; `:7518-7545` `emit()`: Progress → `events.tryEmit(id to event)` (never suspends; fields already updated so a dropped event loses nothing); non-Progress keeps suspending `emit` on the DROP_OLDEST buffer (never suspends either). All three Progress paths funnel here: segment `maybeEmit` (`:1046`, holds its mutex), single-stream read loop (`:4704`), playlist tier emitter via `host.emit` (`PlaylistDownloader.kt:813`). |

Cross-lane checks (from the audit's landed-fixes tracker, re-verified in the
current tree):
- Crash lane: fail-open guard present (`RequestPipeline.kt:175-180`
  `intercept` → `interceptUnsafe` + `catch (t: Throwable)` → log + `null`);
  `SafeMode.lastStartCrashed` present (`SafeMode.kt:81`, set `:101`);
  `dropCrashedTabOnRestore` / `dropCrashedCurrentTab` present
  (`TabsManager.kt:148,353-354,1266-1283`); host sets the flag before
  `setupTabs()` (`FulgurisBrowserHost.kt:751-755`); marker cleared on first
  page finish of the current tab only (`FulgurisBrowserHost.kt:1207-1214`).
- F-TABS-CRASH's two cross-lane one-liners in F-HANDOFF's files are still
  present: `suspendCancellableCoroutine<String?>` (`FulgurisBrowserHost.kt:2483`)
  and `ids != null && ids.isNotEmpty()` (`LinkExpiredNotifier.kt:182`).
- Crash lane's own `:app`-scoped classes ran green per
  `proof-gap-tabs-crash.md` (CrashDecisionTest 5/0, TabImportDecisionTest 5/0,
  FulgurisBrowserHostEdgeStateTest 1/0, FulgurisBrowserHandoffTest 32/0) —
  **but the JUnit XMLs can no longer be re-parsed**: only 3 XMLs remain in
  `app/build/test-results/testDebugUnitTest/` and 5 in
  `fulguris-core/build/test-results/testDebugUnitTest/`, none of them the
  crash-lane classes (known clean-wipe hazard). The green claim rests on the
  proof's at-run-time counts, not on XMLs I could re-read. Verification
  limitation, recorded here, not a code gap.

## 2. Remaining gaps

### R1 — P1 — Crash loop: a process crash AFTER the first page finish in a start has no guard
The marker/drop guard is one-shot per start. `SafeMode.onProcessStart()`
writes the marker (`NeoDMApplication.kt:74`); it is cleared exactly once, on
the first `onPageFinished` of the **current** tab
(`FulgurisBrowserHost.kt:1207-1214`), and is never re-armed on later
navigations. Meanwhile the session file DOES pick up a later navigation's
URL promptly: `onTabChangedTitle` → `syncTabsToState()` → `saveState()`
(`FulgurisBrowserHost.kt` title path) and `onPageFinished` → `onTabChanged`
→ `syncTabsToState()` (`WebPageClient.kt:613`), with the URL inside the
`WebView.saveState` bundle (`TabsManager.kt:796`). So: start N loads a page
fine (marker cleared) → user navigates to a crashing URL → title lands
(session now holds the crashing URL) → the process dies mid-load → start
N+1 reads `lastStartCrashed == false` → restores the crashing tab → crash
again. The retry-delete (`excludeFromSession` + immediate save) only covers
**renderer** crashes via the crash-card Reload path, not process crashes.
1DM evidence: FEATURE_MAP §13 step 7 — the retry path deletes the tab's
saved URLs so a crash-loop URL is never restored; NeoDM has no equivalent
for the process-crash-after-first-finish case.
Mitigating facts (why this is P1, not P0): the KNOWN trigger (intercept
throw) is now fail-open-guarded, so the loop needs a throw from another
source (see R2); and a crash **during** a restored load leaves the marker
behind, so that loop breaks after one repeat crash (next start drops the
tab). The unguarded shape is specifically: crash after a successful finish
in the same start, on a later navigation.
Fix shape (for a fix lane, not this audit): re-arm the marker on each new
main-frame navigation (clear it again on the next finish), or exclude the
tab from the session the moment a process crash is detected on a
non-first load — e.g. write the marker again in `onPageStarted` for the
current tab and clear it in `onPageFinished`, so any load-time process
death is always flagged.

### R2 — P2 — WebViewClient / WebChromeClient callbacks other than intercept have no fail-open wrapper
`WebPageClient.kt` contains only two `try {` blocks (`:463`, `:985`);
`onPageStarted` (`:627`), `onPageFinished` (`:524`), `shouldOverrideUrlLoading`
(`:889`), `onReceivedSslError` (`:796`), `onRenderProcessGone` (`:1165`) and
the `WebPageChromeClient` callbacks (`onJsAlert`/`onJsConfirm`,
`onGeolocationPermissionsShowPrompt`, `onPermissionRequest`,
`onCreateWindow`, `onShowFileChooser`) run unguarded, and there is no global
`Thread.setDefaultUncaughtExceptionHandler` in `app/` or `core-runtime/`
(zero hits). A throw in any of them on the UI thread kills the process —
and, combined with R1, can loop. This is the throw source R1 needs. The
crash lane guarded only the intercept chain (the known trigger). No
evidence any of these callbacks currently throws; this is a hardening gap,
not a live defect.

### R3 — P2 — `openPopupTab` still returns false silently on failure
`FulgurisBrowserHost.kt:1814-1818`: `runCatching { tabsManager.newTab(...) }.getOrNull() ?: return false` — no dialog, no toast, no log. The
same WebView-constructor throw that `openTab` (`:2683-2692`) and
`openTabInBackground` (`:2714-2719`) report through the A6/A7
`showTabCreateFailed(detail)` dialog is swallowed here; the WebView treats
`false` as "no window created" and the pop-up silently never opens. The
first audit did not name it; F-TABS-CRASH recorded it out-of-scope.
1DM evidence: FEATURE_MAP §12 — tab-creation failure shows the
non-cancelable error dialog; §8/§12 popup flows open the tab next to the
parent. Fix shape: route the failure through `host.onTabCreateFailed`
like the other two paths.

### R4 — P2 — §12 "some flows open at `indexOfCurrentTab()` exactly": claim unverified
Checklist row is `not started` with the note "no NeoDM flow needs
exact-current placement". FEATURE_MAP §12 states "some flows at
`indexOfCurrentTab()` exactly" but names none of them, so the claim can
neither be confirmed nor refuted from the map. Note the refresh tab opens
at `START_OF_TAB_LIST` (`FulgurisBrowserHost.kt:2548`), which is an explicit
placement choice, not exact-current. Needs either a decompile follow-up
naming the flows or an explicit accepted-divergence record. No behaviour
evidence of a wrong placement today.

### R5 — P2 (doc only) — §14 `httpsEverywhere` row is stale
Code is done (pipeline consults the flag — see §1 table), but the checklist
row still reads "partial — 2026-12-02 (H): the accessor exists; no pipeline
step consults it (Batch B follow-up)". Flip the row to `done — 2026-12-03`
(F-BROWSER-SETTINGS B2). No code work.

### R6 — P2 (doc only) — count reconciliation: coverage table + plan.md are each 1 row short of the true total
- `1dm-parity.md` true total is **542** (counted row by row, §0–§29).
- Its coverage table's per-section numbers sum to **541**: §3 29 (actual 28),
  §4 34 (actual 35), §14 10 (actual 11). The Total row says 542, which is
  right only by cancellation of the three errors.
- `plan.md` batch map sums to **541** against its claimed 542; the stale
  batch is **E — 34 vs §4's actual 35**. (The audit's "§9 40→41" claim is
  also wrong: §9 is 40 rows with the new Gap 16 row present at line 185 —
  the pre-F-HANDOFF base must have been 39.)
- Fix: correct the three coverage-table numbers (§3 → 28, §4 → 35, §14 → 11)
  and the plan.md Batch E count (34 → 35). No code work.

### R7 — P2 — Test gaps: D2/D3 have no dedicated unit tests; C2 has no direct `onCreateWindow` queue test
As honestly recorded in `proof-gap-tabs-crash.md`. The code is correct on
read (see adjudications §3) — this is regression risk, not a live defect.
`settleSslStateAfterLoad` is `internal` and unit-testable in principle if a
fake-host harness is built; the C2 test needs per-site settings through the
host's private `domainSettings`. Recommend both as a small test-only
follow-up; do not block the Beta.6 push on them.

## 3. Adjudications

### (a) D2/D3 with no dedicated unit tests — is the code actually correct?
**Verdict: yes, correct on read. The missing tests hide no defect I can find.**
- D2 trace: Proceed adds the bypass (`WebPageClient.kt:855`) and reloads;
  the reload's error re-fires and the bypass is consumed at `:816`
  (`sslBypassOnce.remove(error.url)` → `handler.proceed()`). If instead the
  reload succeeds without the error re-firing (transient error / fixed cert),
  `onPageFinished`'s fully-loaded path calls `settleSslStateAfterLoad`
  (`:553`), which removes the bypass entry (`:188`) — so a later genuine
  cert failure asks again. The `sslErrorForCurrentLoad` flag (`:159`, set on
  error `:829`, reset on start `:642`) makes the settle a no-op when an error
  fired during the load, so a bypassed load keeps its entries (the cert is
  still invalid) — the right direction. One nuance, conservative not wrong:
  the flag is per-client and is set by ANY SSL error including subresource
  errors, so a subresource error also blocks settling for that load (entries
  kept, never wrongly spent).
- D3 trace: `clearSslErrorState()` (`:165-169`) wipes `sslErrorUrls`,
  `sslBypassOnce`, and the flag; it is called from `WebPageTab.destroyWebView()`
  (guarded by `::webPageClient.isInitialized`); `settleSslStateAfterLoad`
  removes a fixed cert's entry and restores `SslState.Valid` (`:189-190`).
  Neighbour SSL tests pass (`SslErrorCodeTest` 4/0, `SslErrorDetailsTest` 3/0,
  `SslStrandTest` 3/0 per the F-TABS-CRASH proof).
- Residual risk is regression only (R7).

### (b) C2 with no direct `onCreateWindow` queue test — is the code actually correct?
**Verdict: yes, correct on read.**
- Enqueue path (`FulgurisBrowserHost.kt:1788-1790`): the confirm shows only
  when the entry becomes head (`enqueue` returns true); a second
  `window.open` waits behind it. Answer path (`:2116-2118`):
  `completeHead()` opens the tab on Allow, then shows the next head's
  confirm. Dismiss path cannot wedge the queue: `NeoState.dismissOpenTabConfirm()`
  (`NeoState.kt:3483-3485`) routes through `answerOpenTabConfirm(false)`,
  which completes the head. Queue mechanics are proven by
  `PendingPromptQueueTest` 4/0, and the C1 host test (`JsDialogQueueTest`)
  exercises the identical head/complete/show-next shape through the real
  host. A direct `onCreateWindow` test is still desirable (R7) but its
  absence hides no defect.

### (c) `openPopupTab` returns false silently — gap or acceptable?
**Verdict: a real gap, P2 (R3).** It is minor (pop-ups are the only path
affected; the failure mode needs a throwing WebView constructor), but it is
inconsistent with the A6/A7 dialog on every other tab-creation path and it
is silent — the user gets no signal at all. Not acceptable as a permanent
state; route it through `onTabCreateFailed` like `openTab` does.

### (d) The crash loop itself — trace of the owner's exact scenario
Scenario: search in the browser → tab about to load → crash → crash on
every open.
1. **The throw during the search-page load** — GUARDED. The intercept chain
   fires dozens of intercepts on a search page; any throw in any step is now
   caught by the fail-open guard (`RequestPipeline.kt:175-180` → log + `null`,
   WebView loads normally). This was the identified root cause.
2. **The restore re-loading the crashing tab on the next open** — GUARDED
   for load-time crashes. The marker survives until the first page finish
   (`SafeMode` marker file, cleared once in `FulgurisBrowserHost.onPageFinished`),
   so a crash during the restored load leaves `lastStartCrashed == true` and
   the next start drops the then-current tab (`dropCrashedCurrentTab`,
   `TabsManager.kt:1266-1283`, wired at host `:751-755`).
3. **A renderer (not process) crash** — GUARDED. `onRenderProcessGone`
   refreezes the tab, shows the crash card (one-card guard, retry threshold
   3), and Reload excludes the tab from the session file immediately
   (§1 §13 row 7).
4. **The close-browser escape hatch** — GUARDED. A1: close-browser now
   deletes the saved tabs before finishing, so the user can always break the
   loop from the card.
5. **UNGUARDED link: a process crash after the first page finish in a start
   (R1).** If the crash happens on a later navigation — after the marker was
   cleared and after the title/finish save persisted the URL — the next start
   restores the crashing URL with `lastStartCrashed == false`. The loop then
   breaks only after one repeat crash (the restored load crashes before any
   finish, leaving the marker behind, so the following start drops the tab) —
   i.e. the user sees at most one extra crash, not an infinite loop, for a
   load-time crash; but a crash that needs a successful finish first (e.g. a
   throw in an unguarded callback after the page loads, R2) can repeat every
   open. The owner's reported symptom (crash immediately on every open) is
   the load-time shape, which the marker/drop does break — but R1/R2 are the
   precise remaining holes in the chain and should be fixed before the
   "zero gaps" bar is claimed for crash handling.

### (e) §13 retry-delete completeness — re-verified after F-TABS-CRASH's edits?
**Verdict: still holds.** `reloadCurrent()` sets `excludeFromSession = true`
and calls `tabsManager.saveState()` immediately on both the frozen path
(`FulgurisBrowserHost.kt:2960-2961`) and the live-WebView path (`:2974-2975`);
`saveCurrentSession` omits excluded tabs (`TabsManager.kt:790`); retry
threshold is 3; the one-card guard is intact; killed+blank silent removal is
intact. F-TABS-CRASH did not edit this path except to add the A1 delete,
which strengthens it. The only residual is the already-recorded partial:
there is no `TabStore` row deletion — the session file is the live restore
source, so the exclusion is functionally equivalent for the retry path.

### (f) Class (c) — FEATURE_MAP logic in §12–§15/§26 with NO checklist row?
**Verdict: none with missing behaviour.** Checked each section's logic
bullets against the rows:
- §12 `newTab`'s `downloadInfo`/`bundle`/`desktopMode` params — inside the
  9-arg partial row. `TabNumberChangedListener`, `removeTab` sync, restore
  keys, closed-tab restore — all rowed.
- §13 URL fallback to `mWebViewUrl` (normalized) and scroll-position copy —
  inside the save row; implemented via `WebView.saveState` (bundle preserves
  both). Retry-map removal + URL deletion — rowed (partial, see above).
- §14 "reads the error URL and the WebView's current URL" — the current URL
  is only logged (`WebPageClient.kt:800`); the dialog uses the error URL,
  which is the behaviourally relevant one. No gap.
- §15 `showAccessBlockedMessage(7)` — inside the deny row. All six per-site
  permission getters — rowed.
- §26 every blueprint item (1)–(10) and every field group has a row; the
  unmapped minors (`left`, `connectOk`/`connecting`, `downloadPerSize`,
  `isDeleting`) were already adjudicated in the first audit (B9) as having
  no behaviour to build.
No new class-(c) item was found.

## 4. Bottom line for the parent

- **55 of 66 rows in span verified done in code; 9 are accepted partials/divergences; 1 is plan-only (torrent); 1 row is genuinely still open (R4, doc-level).**
- **Remaining gaps: R1 (P1, crash loop after first finish), R2 (P2, unguarded callbacks), R3 (P2, silent `openPopupTab` failure), R4 (P2, unverified exact-current claim), R5 + R6 (P2, doc/count fixes), R7 (P2, D2/D3 + C2 test gaps).**
- The owner's exact crash-loop scenario is guarded for its known cause and
  for load-time repeats, but **the "zero gaps" bar is NOT met in this span
  until R1 (+ its throw source R2) is fixed** — that is the one P1 left.
- Doc fixes needed regardless of code: flip the §14 `httpsEverywhere` row to
  done; correct coverage-table §3 → 28, §4 → 35, §14 → 11; correct plan.md
  Batch E 34 → 35.
