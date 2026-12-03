# Final re-audit — Spec 025 (1DM logic parity), tabs / crash / SSL / permissions / engine (§12–§15 + §26)

Date: 2026-12-03. Lane: FINAL re-audit, read-only (no edits, no builds, no
tests, no push, no CI, no SSH/VPS). Tree: `~/workspace/project-neo`, main
head `5dcac84d` (1.0.0-beta.6 build 8). Clean-room throughout: 1DM research
used for analysis only; no 1DM code/strings/assets copied.

Method: re-read FEATURE_MAP §12–§15 + §26 in full and verified EVERY row
in the span IN CODE (grep the production file, read the exact lines — row
text never trusted). Also re-read the first re-audit
(`proof-reaudit-tabs-crash.md`), the crash-fix proof
(`proof-crash-search-restore.md`), and the fix proofs for this span
(`proof-gap-tabs-crash.md`, `proof-gap-crash-harden.md`,
`proof-gap-app-chrome.md`, `proof-gap-manifest-flags.md`,
`proof-gap-engine-progress.md`), and re-verified each of their claims
against the current tree. Counts were taken by direct cell-aware row
count (separator/header rows excluded by cell analysis, not by substring).

## 0. Headline verdict: NOT zero gaps — but zero P0/P1, zero behaviour gaps vs 1DM

All seven first-audit items in this span (R1–R7) are closed in code or by
a recorded doc decision (§2). No P0 (crash / data-loss / download never
starts) and no P1 (behaviour gap vs 1DM) remains in this span. What
remains is **three P2 residuals** (§3: N1, N2, N3) plus the previously
accepted partials/divergences (§4), none of which changes user-visible
behaviour against 1DM. The owner's 100% bar is therefore not met
literally — the three P2s below are the complete list — but there is no
behaviour gap left to fix in this span.

## 1. Counts (this span)

| Span | Rows | Verified done (code) | Partial / accepted divergence | Plan-only / n/a / deliberate not-started |
|---|---|---|---|---|
| §12 Tabs | 15 | 9 | 4 | 1 n/a (R4) + 1 deliberate divergence (incognito) |
| §13 Renderer crash | 13 | 11 | 2 | 0 |
| §14 SSL errors | 11 | 11 | 0 | 0 |
| §15 Permissions | 12 | 10 | 2 | 0 |
| §26 Engine model | 18 | 17 | 0 | 1 plan-only (torrent) |
| **Total in span** | **69** | **58** | **8** | **3** |

Whole-checklist count (direct, cell-aware): **550 rows**, confirmed
section by section. The `## Coverage count` end-table (line 677) sums to
550 and matches every per-section count exactly (§3 29, §4 37, §28 8).
`plan.md` Batch E is 37, correct. One staleness remains: the header
paragraph (lines 22–26) still lists §4: 34 (actual 37), so its
per-section numbers sum to 547 against its Total row of 550 — see N3.

## 2. First-audit items R1–R7: closed or still open

### R1 — Per-load crash-marker re-arm — CLOSED IN CODE
- `SafeMode.rearmMarker()` exists (`core-runtime/.../runtime/SafeMode.kt:146`,
  same file format as `onProcessStart`, best-effort write).
- Host re-arms as the FIRST statement of `onPageStarted` for the current
  tab (`app/.../neo/FulgurisBrowserHost.kt:1203-1213`, `safeMode?.rearmMarker()`).
- Host clears unconditionally on every `onPageFinished` of the current tab
  (`FulgurisBrowserHost.kt:1223-1237`, `safeMode?.markCleanStartup()`).
- `startupMarkedClean`: zero hits in `app/`, `core-runtime/`, `fulguris-core/`
  — the one-shot flag is gone.
- Tests exist: `CrashLoopRearmTest` 2 tests (crash after first finish flags
  the next start; rearm+finish reads clean), `SafeModeTest` 16 tests incl.
  3 re-arm tests (per `proof-gap-crash-harden.md`).
- Accepted scope note (unchanged from crash-harden proof): re-arm/clear is
  current-tab-only by design; background-tab loads do not re-arm, and the
  drop guard is current-tab-only too.

### R2 — Fail-open guards on all WebView callbacks — CLOSED IN CODE (2 P2 residuals, N1/N2)
Verified programmatically, override by override, in both client files
(`failOpenCallback` defined `WebPageClient.kt:1421`, try/catch `Throwable`
→ log → safe default):
- `WebPageClient`: **20/20 overrides guarded** — `shouldInterceptRequest`
  (custom try/catch, :461), `onLoadResource` (:499), `onPageFinished`
  (custom try/catch + `failOpenPageFinished` bookkeeping, :540),
  `onPageStarted` (:686), `onReceivedClientCertRequest` (:785),
  `onReceivedHttpAuthRequest` (custom catch → `handler.cancel()`, :795),
  `onReceivedError` (:825), `onScaleChanged` (:850), `onReceivedSslError`
  (:882), `onFormResubmission` (custom catch → `dontResend.sendToTarget()`,
  :957), `shouldOverrideUrlLoading` (:993), `onRenderProcessGone` (:1277),
  `doUpdateVisitedHistory` (:1293), `onReceivedHttpError` (:1310),
  `onPageCommitVisible` (:1329), `shouldOverrideKeyEvent` (:1339),
  `onUnhandledKeyEvent` (:1350), `onReceivedLoginRequest` (:1360),
  `onSafeBrowsingHit` (custom catch → `callback?.backToSafety(true)`, :1370).
  JS-dialog defaults are false (falls back to WebView's own default dialog);
  permission/geolocation fail closed with deny.
- `WebPageChromeClient`: **22/24 overrides guarded** — `onProgressChanged`,
  `onReceivedIcon`, `onReceivedTitle`, `onReceivedTouchIconUrl`,
  `onRequestFocus`, `onJsAlert`/`onJsConfirm`/`onJsPrompt`/`onJsBeforeUnload`
  (false), `onJsTimeout` (false), `onPermissionRequest`, `onGeolocationPermissionsShowPrompt`,
  `onCreateWindow` (false), `onCloseWindow`, `onShowFileChooser` (false +
  null answer), the three `openFileChooser` overloads, `getDefaultVideoPoster`
  (null), `getVideoLoadingProgressView`, `onHideCustomView`, both
  `onShowCustomView`, `onConsoleMessage` (true). The two unguarded-direct
  overrides are `requestPermissions` / `requestResources`
  (`WebPageChromeClient.kt:261,273`) — `WebRtcPermissionsView` interface
  impls only ever called by `WebRtcPermissionsModel` from inside the
  guarded `onPermissionRequest`, so they are covered transitively
  (same residual as recorded in `proof-gap-crash-harden.md`). No global
  uncaught-exception handler (per the task's rule).
- Test: `WebViewCallbackGuardTest` 11 tests exist, incl. the SSL test
  discussed under N1.
- Residuals: N1 (SSL handler unanswered on a pre-cancel throw), N2
  (onPageStarted throw skips that load's re-arm) — §3.

### R3 — `openPopupTab` failure surfaced — CLOSED IN CODE
`FulgurisBrowserHost.kt:1852-1875`: the `tabsManager.newTab(...)` call
(AFTER_CURRENT_TAB, :1856) is in try/catch; on throw it logs
(`NeoLog.e`, message + class) and shows the same A6/A7
`showTabCreateFailed(formatTabCreateFailureDetail(e))` dialog as
`openTab`/`openTabInBackground`, then returns false. Injectable
`popupTabFactory` seam at :1846 (null = real call). Tests:
`PopupTabFailureTest` 2 tests (failing pop-up shows the dialog;
working pop-up shows none).

### R4 — Exact-current (`indexOfCurrentTab()`) claim — CLOSED AS DOC DECISION (n/a)
FEATURE_MAP §12 (`FEATURE_MAP.md:369`, re-read) states only that "some
flows" open at `indexOfCurrentTab()` exactly, and names none of them —
confirmed again in this audit. No decompile follow-up has named the
flows since the first re-audit, and no behaviour evidence of a wrong
placement exists (the refresh tab opens at `START_OF_TAB_LIST`,
`FulgurisBrowserHost.kt:2804`, an explicit placement choice, not
exact-current). The checklist row is now `n/a` with that justification
recorded (`1dm-parity.md:399`). No code can close this item without
named flows; re-open only if a decompile follow-up names them.

### R5 — `httpsEverywhere` row status — CLOSED IN CODE + ROW FIXED
Code verified: `WebPageClient.kt:357-359` passes
`httpsEverywhereForPage = { pageUrl -> domainSettings.httpsEverywhere(hostOf(pageUrl) ?: "") }`
into the pipeline; `RequestPipeline.kt:219` consults it at the step-6
hook (`if (!localhost.processed && httpsEverywhereForPage(effectivePageUrl))`).
The checklist row now reads `done — 2026-12-03` (`1dm-parity.md:441`); the
stale "no pipeline step consults it" note is gone.

### R6 — Count drift — CLOSED except one stale number (N3)
Direct cell-aware recount of `1dm-parity.md`: total **550**; per-section
counts match the line-677 end-table exactly (§3 29, §4 37, §12 15, §13 13,
§14 11, §26 18, §28 8). `plan.md` Batch E = 37, correct. The first
re-audit's R6 numbers are superseded by the doc-reconciliation lane
(`proof-gap-doc-reconcile.md`). Remaining: the header paragraph still
lists §4: 34 — see N3 (P2, doc-only).

### R7 — D2/D3 + C2 test gaps — CLOSED (tests exist)
- D2/D3: `SslBypassSettleTest` exists (`app/.../neo/SslBypassSettleTest.kt`,
  3 tests: one-time bypass spent on a successful load; fixed cert drops
  the error entry and restores Valid; tab destroy clears the SSL error
  state). Code re-verified: `settleSslStateAfterLoad`
  (`WebPageClient.kt:187-191`) called from the `onPageFinished`
  fully-loaded path (:594); `clearSslErrorState` (:165-169) called from
  `WebPageTab.destroyWebView()`.
- C2: `AskOpenTabQueueTest` exists (`app/.../neo/AskOpenTabQueueTest.kt`,
  2 tests: allow/allow and deny/deny through the real host's
  `onCreateWindow`).
- This lane ran no tests (read-only task); test outcomes are as recorded
  in `proof-gap-crash-harden.md` (SslBypassSettleTest 3/0,
  AskOpenTabQueueTest 2/0, CrashLoopRearmTest 2/0, PopupTabFailureTest 2/0,
  WebViewCallbackGuardTest 11/0). JUnit XMLs were not re-parsed (known
  clean-wipe hazard, first re-audit §1).

## 3. Still-open items (the complete list)

### N1 — P2 — `onReceivedSslError`: a throw before `handler.cancel()` leaves the SslErrorHandler unanswered (load stalls; no crash)
- Class: hardening residual (R2 remainder).
- 1DM evidence: FEATURE_MAP §14 — cancel-first, then dialog, then
  proceed-or-stay; the handler is always answered one way or the other.
- Tree evidence: `WebPageClient.kt:888` wraps the body in
  `failOpenCallback("onReceivedSslError", Unit) { onReceivedSslErrorUnsafe(...) }`;
  the unsafe body (`:891-955`) answers the handler only at three points —
  remembered-ignore `handler.proceed()` (~:906), one-time-bypass
  `handler.proceed()` (~:912), then `handler.cancel()` (~:919) before the
  dialog. A throw in either pre-cancel check (`domainSettings.ignoreSslErrors(domain)`,
  `sslBypassOnce.remove(error.url)`) returns Unit with the handler never
  touched. The guard test pins this exact behaviour:
  `WebViewCallbackGuardTest.kt:186-207` (`onReceivedSslError with a throwing
  domain settings does not propagate` asserts `wasCancelCalled() == false`
  AND `wasProceedCalled() == false`; its comment claims "the load carries
  on in its prior state" — for a main-frame SSL error with no handler
  answer, the load in fact stalls awaiting a decision). Contrast the
  sibling callbacks, which answer in their catch blocks:
  `onReceivedHttpAuthRequest` → `handler.cancel()` (:815),
  `onFormResubmission` → `dontResend.sendToTarget()` (:968),
  `onSafeBrowsingHit` → `callback?.backToSafety(true)` (:1378).
- Why P2, not P1: the throw sources are near-impossible in practice
  (in-memory `HashSet.remove` + a store lookup); no crash or data loss is
  possible, only a stalled load on a path that cannot be reached by page
  content. Fix shape (for a fix lane): catch around the
  `failOpenCallback` call in `onReceivedSslError` and `runCatching {
  handler.cancel() }` on throw, mirroring the HTTP-auth callback.

### N2 — P2 — `onPageStarted` throw before the host call skips that load's crash-marker re-arm
- Class: hardening residual (R1 remainder; already recorded in
  `proof-gap-crash-harden.md`, persists unchanged in the current tree).
- 1DM evidence: FEATURE_MAP §13 step 7 — the retry path deletes the
  crashed tab's saved URLs so a crash-loop URL is never restored; NeoDM's
  equivalent is the per-load marker + drop guard, which depends on the
  re-arm happening for every load.
- Tree evidence: `WebPageClient.kt:694-780` — `host.onPageStarted(webPageTab)`
  is the LAST statement of `onPageStartedUnsafe`; the host's re-arm
  (`FulgurisBrowserHost.kt:1213`, `safeMode?.rearmMarker()`) runs only if
  everything before it (`applyPerSiteSettingsForNavigation`,
  `applyDesktopModeIfNeeded`, SSL-state computation) returns normally.
  A throw in any of those skips the re-arm for that load, while
  `onPageFinished` (a separate callback, still guarded) clears the marker
  — so a process death mid-load after such a throw reads clean on the
  next start and restores the crashing URL. The loop then breaks after one
  repeat crash (the restored load crashes before any finish, leaving the
  marker behind), so the worst case is one extra crash, not an infinite loop.
- Why P2: needs a throw in the page-start settings path AND a process
  death in the same load; the guarded intercept chain (the known trigger)
  cannot produce it. Fix shape: re-arm in the client before the settings
  application, or move the host's `rearmMarker()` call ahead of the
  fallible work in `onPageStartedUnsafe`.

### N3 — P2 (doc only) — checklist header paragraph still lists §4: 34 (actual 37)
- Class: documentation.
- Tree evidence: `1dm-parity.md:24-26` header paragraph — `§4: 34`; direct
  cell-aware count of §4 (lines 150–191) is **37 data rows** (Gap 16 +
  SW-trigger + multi-select landed after the header was written). The
  header's per-section numbers therefore sum to 547 against its Total row
  of 550. The line-677 end-table is correct (sums to 550, §4 37) and
  `plan.md` Batch E is 37 — only the header paragraph is stale.
- Fix shape: change the header's `§4: 34` to `§4: 37`. No code work.

## 4. Per-row verdict tables

### §12 Tabs (15 rows)

| Row | Verdict | Evidence |
|---|---|---|
| 9-arg `newTab(...)` signature | partial — accepted | NeoDM API differs by design; `newTabAt` + enum routing is the ported behaviour (rows below). No behaviour gap. |
| Insert at explicit index `i3` (append if out of range) | verified done | `TabsManager.kt:649-657` `newTabAt` + `clampTabInsertIndex` (:1237); single insertion primitive; `newTab(initializer, NewTabPosition)` resolves the enum to an explicit index. |
| New-tab placement at `indexOfCurrentTab()+1`; append only with no current tab | verified done | `FulgurisBrowserHost.kt:2937` (blank → `END_OF_TAB_LIST`, else `AFTER_CURRENT_TAB`), `:2970`, `:3332`, `:1856` popup `AFTER_CURRENT_TAB`. |
| Some flows open at `indexOfCurrentTab()` exactly | n/a — R4 closed as doc decision | FEATURE_MAP names no flows (§2/R4); refresh uses explicit `START_OF_TAB_LIST` (:2804). |
| Tab-create failure: non-cancelable dialog (message + exception class), dismiss closes browser if zero tabs | verified done | `TabsManager.kt:1286` `formatTabCreateFailureDetail`; `FulgurisBrowserHost.kt:1134-1135` `onTabCreateFailed` → `state.showTabCreateFailed`; call sites at :1114, :2806, :2946, :2972, :3282, :3335, :4032 (restore/duplicate/import/recover/initialize/open paths). |
| Restore: `restoreState`, `restoreLostTabs`, `restoreIncognitoSavedTabs` | partial — accepted | Restore works via `RECENT_TAB_INDICES` + `restoreTabsOnStartup` toggle (default true, `NeoState.kt:818`); incognito tabs are never restored by design, pinned by test. |
| Last tab id keys `blotab`/`blotabig` | partial — accepted | Zero `blotab` hits in `app/`, `fulguris-core/`, `core-data/`; `RECENT_TAB_INDICES` is the equivalent single source. |
| Tab URLs as `StringPair` lists | partial — accepted | `PersistedTab` records (url + title + scroll), richer than `StringPair`. |
| Single-tab restore reuses existing tab when URL matches | verified done | `FulgurisBrowserHost.kt:4110-4125` `shouldImportPersistedTab` — a lone saved home page reuses the existing home tab instead of opening a duplicate. |
| Incognito URLs in `incognito_browser_tab_urls`, DELETED after restore | not started — deliberate divergence | Incognito URLs are never persisted at all (pinned by test); there is no table to delete from. Accepted. |
| `restoreLostTabs` pref (default ON) | verified done | `NeoState.kt:817-818` default `true`; `NeoSettingsSync.kt:367,654` persistence; Settings "Restore tabs" toggle. |
| `removeTab(int)` synchronized | verified done | `TabsManager.kt:677-678` `@Synchronized private fun removeTab(position: Int)`. |
| Closed-tab restore (URL + scroll/title; menu + undo SnackBar) | verified done | `FulgurisBrowserHost.kt:587` `recentlyClosed` deque, `syncRecentlyClosed()` (:752, :1105, :2952, :2977, :3021), `recentlyClosedTabs()` (:3250). |
| `TabNumberChangedListener` equivalent | verified done | `TabsManager.kt:653` `tabNumberListeners.forEach { it(size()) }` in `newTabAt` on every add. |
| Pop-up tab creation failure surfaces the dialog (R3) | verified done | See §2/R3. |

### §13 Renderer crash (13 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Log tags `"Killed but recovered"` + `"WebViewCrash-"` | verified done | `WebPageTab.kt:1746,1748`: `FulgurisLog.tag("WebViewCrash-$id").e(...)` when crashed, `.tag("Killed but recovered").i(...)` when killed. |
| Get the tab's `EWebView`; if null → return `false` | verified done | `WebPageTab.kt:1713-1723` `onRenderProcessGone`: `view == null \|\| liveView == null` → `false`, before the stale-view branch. |
| Gone-view-is-not-current: destroy silently, return `true`, no card | verified done | `WebPageTab.kt:1726-1736` (`view != liveView` → `runCatching { view.destroy() }`, return `true`). |
| Save URL + title + scroll + `isLazyLoad()` before destroy; URL fallback to `mWebViewUrl` | partial — accepted | URL + title + scroll saved via `getModel()` → `webViewState()` (`WebPageTab.kt:1187-1198`, `WebView.saveState` bundle preserves URL + scroll); `isLazyLoad` has no NeoDM equivalent (no lazy-load concept). Note: there is no literal `getCurrentOrPreviousUrl()` → `mWebViewUrl` fallback — Reload loads the live `tab.url` (the last committed URL), which is the safer restore direction, not a gap. |
| `didCrash()` branch: killed + empty/`about:blank` → silent remove; else crash dialog | verified done | `FulgurisBrowserHost.kt:1337` + `shouldSilentlyRemoveCrashedTab` (`:4095`: `!crashed && (blank \|\| about:blank)`). |
| Per-tab retry tracking (`ConcurrentHashMap`, threshold 3 → no Reload) | verified done | `FulgurisBrowserHost.kt:612` `ConcurrentHashMap<Int, Int> crashRetries`; `:1354-1356` count+1; `CRASH_RETRY_LIMIT = 3` (`:4087`); `canRetryAfterCrash` (`:4103`); cleared on page finish (`:1228`). |
| On retry: remove tab id from retry map AND delete saved URLs (`delete from browser_tab_urls where tab_id = ?`) | partial — functionally complete for the retry path | No `TabStore` row deletion exists — but the session file IS the live restore source, and `reloadCurrent()` sets `tab.excludeFromSession = true` + `tabsManager.saveState()` **immediately** on both paths (`FulgurisBrowserHost.kt:3216-3217` frozen, `:3230-3231` live); `saveCurrentSession` filters via `shouldPersistTabInSession`. Residual nuance (already recorded): a legacy `TabStore` row holding the crashed URL could re-import on a first-run migration only. |
| Dialog actions: reload / close tab / close browser (`deleteSavedTabs`) | verified done | `TabsManager.kt:173-175` `deleteSavedTabs()` + `discardSavedTabs` flag (:161; `:758,810` later saves delete instead of writing); `FulgurisBrowserHost.kt:1138-1144` `closeBrowser()` deletes before `finish()`. |
| One-card guard (`isCrashDialogShowing` atomic, cleared on dismiss) | verified done | `FulgurisBrowserHost.kt:621` `AtomicBoolean crashCardShowing`; `:1353` `compareAndSet`; `clearCrashCard()` (`:1364`) on every dismiss path; cleared on Reload (`:3218,3232`). |
| "Aw, Snap!" `CrashedTabCard` + Reload, no auto-reload | verified done | Spec 023 B-04, kept; `state.showTabCrashed(...)` at `:1356` with `canRetry` from the threshold. |
| "Close browser" action in the card overflow | verified done | Action exists as a card button, not an overflow menu (OUR card layout); `closeBrowser()` verified above. |
| Per-load crash marker re-arm (R1) | verified done | See §2/R1. |
| Fail-open guards on every WebView callback (R2) | verified done | See §2/R2 (residuals N1/N2). |

### §14 SSL errors (11 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Cancel-first (`handler.cancel()` BEFORE any dialog) | verified done | `WebPageClient.kt:891-955` `onReceivedSslErrorUnsafe`: remembered-ignore → `proceed()` (~:906), one-time bypass → `proceed()` (~:912), then `handler.cancel()` (~:919) before the dialog is built (:935+). |
| Per-tab `SslState` (type + error + URL), shown in site-info / omnibox lock | verified done | `WebPageClient.kt:224` `var sslState: SslState` (per-tab client); transitions Invalid/Valid (:763, :191); `host.updateSslState` on change. Model nuance (observation, not a gap): `SslState.Invalid` is a bare object (`SslState.kt`) — the error + URL live alongside in the client (`sslErrorUrls` set + dialog details), not inside the state object. The lock reflects the per-tab state and the dialog shows the details, which is the behaviour 1DM's model drives. |
| Error details via `i.x73`, message `" - "`-joined | verified done | `WebPageClient.kt:948-952` `getAllSslErrorMessageCodes` + `joinSslErrorDetails`. |
| Dialog, three outcomes: proceed / stay / "always ignore for this site" | verified done | `host.showSslErrorDialog(domain, ...)` with Proceed → `sslBypassOnce.add(error.url)` + reload; Stay leaves the cancelled load dead; always-ignore → `FulgurisBrowserHost.kt:3686` `answerSslErrorAlwaysIgnore`. |
| Remembered decision → proceed without re-asking | verified done | `WebPageClient.kt:906` `domainSettings.ignoreSslErrors(domain)` → `handler.proceed()` first. |
| Per-site `ignoreSSLErrors` flag (explicit choice only) | verified done | Set only from the interstitial's "always ignore" choice; honoured on next visit. |
| Per-site `ignoreSSLErrors` revocable from site-info sheet | verified done | `SiteInfoSheet.kt:150-166` "Ignore SSL errors" row toggles the flag off; next SSL error asks again. (`SiteInfoSheetSslTest` 3/0 per `proof-gap-app-chrome.md`.) |
| Per-site `getHttpsEverywhere()` flag | verified done | See §2/R5. |
| Stranded-tab rule (spec 023 B-02) | verified done | Kept; `SslStrandTest` exists (`app/.../neo/SslStrandTest.kt`). |
| D2: one-time bypass spent on successful load | verified done | See §2/R7. |
| D3: `sslErrorUrls` cleaned up on resolve / tab destroy | verified done | See §2/R7. |

### §15 Permissions (12 rows)

| Row | Verdict | Evidence |
|---|---|---|
| Three-state per-site model (0 deny / 1 allow / 2 ask) for location, camera, microphone | verified done | `FulgurisBrowserHost.kt:1546` (geolocation: `resolvePermissionGrant` over session + stored) and `:1671` (camera/mic via `onWebRtcPermissionRequest`); `SitePermission.CAMERA/MICROPHONE` mapped from `RESOURCE_VIDEO_CAPTURE`/`RESOURCE_AUDIO_CAPTURE`. |
| Deny-silently + blocked message (code 7) for 0 | verified done | `FulgurisBrowserHost.kt:1552` (geolocation) and `:1683` (camera/mic) — `state.toast(blockedPermissionMessage(...))`. |
| OS permission request then callback for 2 | verified done | `grantGeolocationWithoutDialog` (`:1573+`, checks `ACCESS_FINE/COARSE_LOCATION`, requests OS permission, invokes callback); `WebRtcPermissionsModel.requestPermission` for camera/mic. |
| Non-cancelable, non-auto-dismiss dialog (site name in title, multi-choice, +/−/neutral, persists) | partial — deliberate divergence | Dialog exists with multi-choice + persist, but it IS dismissible; dismiss = NeverAllow (`BrowserDialogs.kt:103` `onDismissRequest = { state.answerPermissionRequest(NeverAllow) }`). 1DM's is non-cancelable; NeoDM's dismiss maps to the harshest choice, so no permission is ever silently granted. Accepted. |
| Transient per-host map (session-only; 1 = deny, 2 = ask OS) | verified done | `SessionPermissionOverrides.kt` (session grants; unremembered denial recorded as session DENY). |
| `onPermissionRequest` delegates after per-site gating | verified done | `WebPageChromeClient.kt:282` → `WebRtcPermissionsModel.requestPermission` → `host.onWebRtcPermissionRequest` (`FulgurisBrowserHost.kt:1629-1667`), which consults stored + session per-site grants; forward target is the host, not super (NeoDM architecture). |
| JS alert/confirm as dialogs (AtomicBoolean + JsResult) + queue | verified done | `PendingPromptQueue<PendingJsDialog>` (`FulgurisBrowserHost.kt:553,1466-1500`); head-only display; dismiss drains via `BrowserDialogs.kt:280`. |
| File chooser + camera capture | verified done | `WebPageChromeClient.kt:381-396` `onShowFileChooser` forwards accept types + multiple flag to `host.showFileChooser`; `openFileChooser` overloads guarded (:369-379). |
| WebRTC leak protection (per-site `blockWebRTCLeak`, `RTCPeerConnection` guard) | partial — in-span part done | Guard injection IS built: `WEBRTC_GUARD_SCRIPT` in every combined document-start script (`DocumentStartScripts.kt:1256`, added at :1337; bridge gate `JsBridge.kt:241` `isWebRtcLeakProtectionEnabled`); per-site "Block WebRTC leaks" toggle in the site-info sheet (`SiteInfoSheet.kt:170+`); toggle reloads the tab (`FulgurisBrowserHost.kt:681` in the `onSiteSettingsChanged` reload condition). The **player side** stays Batch I (checklist §16, not started) — outside this span. |
| Per-site `getAllowOpenExternalApp()` + `getAskOpenTab()` | verified done | `PendingPromptQueue<PendingAskOpenTab>`; dismiss drains via `NeoState.dismissOpenTabConfirm()` → `answerOpenTabConfirm(false)`; `AskOpenTabQueueTest` 2/0 (see §2/R7). |
| P-2: permission store-key normalisation + migration | verified done | `SitePermissionStore.kt:34-50` normalises every key to the lowercased host (never a full origin); `BrowserDb.kt:42,73` migrations exist. First audit (Batch H) verified the migration; no regression found in this re-audit's reads of the permission paths. |
| P-3: pending-request queue | verified done | `PendingPermissionQueue` (`FulgurisBrowserHost.kt:543`; `PendingPermissionQueue.kt:37`) + `PendingPromptQueue` for JS/ask-open-tab (above). |

### §26 Download engine model (18 rows)

| Row | Verdict | Evidence |
|---|---|---|
| A/V split (independent audio/video finished/length + FFmpeg concat flags) | verified done | `DownloadEntity.kt:239-257` `avAudioAcceptRanges/Finished/Length`, `avVideoAcceptRanges/Finished/Length`, `hasNoAudio`, `ffmpegConcatRequired*`; G2 audio-leg + MediaMuxer pair-mux (first audit). |
| Per-part percents (`TreeMap<part, percent>`) | verified done | `DownloadEngine.kt:434` `perPartPercents: Map<Int, Float>`; `EngineImpl.kt:7537` `lastPerPartPercents` fed into `DownloadEvent.Progress`. |
| Persisted `Resume` object + `useDBResume` | verified done | `ResumeRecord.kt:28` (URL, ranges, validators, temp paths); `DownloadEntity.kt:265-270` `useDBResume = true`. |
| Per-download speed limits (`downLimit`/`upLimit` + scheduler `downLimitScheduler`) | verified done | `downLimit` maps to `speedLimitBytesPerSec` (`DownloadEntity.kt:54`, `:292`); enforced via `limiter.setDownloadRate` (`EngineImpl.kt:2853`); `downLimitScheduler` column + evaluator; `upLimit` stored for parity, not enforced (download-only engine — accepted, first audit B8). |
| Wi-Fi-only per download (`wifiOnly` / `wifiOnlyScheduler`) | verified done | `DownloadEntity.kt:68,291-298`; gate in `DownloadScheduleEvaluator.mayRunOnNetwork` (first audit). |
| `hidden` downloads (editor toggle; excluded unless "show hidden" is on) | verified done | `DownloadsListViewModel.kt:136-137` (`showHidden` StateFlow, default false, persisted `show_hidden`) + `:202-211` filter (`showHidden \|\| !it.hidden`). |
| `systemDownload` + `systemDownloadId` | verified done | `DownloadEntity.kt:153-154` (`systemDownload`, `systemDownloadId`). |
| `retries` / `maxRetries` / `retriedInSession` | verified done | `DownloadEntity.kt:204-212` (`maxRetries` default 5; `retries` maps to existing `retryCount`; `retriedInSession`). |
| `fileMissing` flag | verified done | `DownloadCommands.kt:205,581` `scanMissingFiles()` sets/clears the flag; row shows "File missing" + Re-download wired to `redownload(id)` (first audit + F-DOWNLOADS-LIST). |
| `isStream` (indeterminate UI, not 0%) | verified done | `DownloadEntity.kt:285` `isStream`; stream mode (unknown length → read to EOF) in the audio leg; detail screen shows bytes-only for unknown totals. |
| Identity fields mapped onto `DownloadEntity` | verified done | Spot-checked in code: `nameTitle`, `secureUri`, `scriptId`, `linkType`, `expandDetails` (`DownloadEntity.kt:92-120` + KDoc mapping the full set incl. `nameOrig`, `initialUrl`, `rawUri`, `uri`, `tempUri`, `dir`, `jsonPath`, `scriptDownloadId`, `specialType`, `type`, `flags`). |
| Network fields mapped onto `DownloadEntity` | verified done | Spot-checked: `userAgent` (:34), `refererOriginal`/`referer` (:122-135), `additionalHeadersJson`/`additionalFieldsJson` (:138-139), `contentEncoding` (:141), `forceDownload` (:145), `proxyHost`/`proxyPort`/`proxyCredentialRef` (:55-60), `cookies` → `cookieRef` (:32, KDoc :132 — never a raw cookie value in Room). G2 survey + F-HANDOFF flows (first audit). |
| Progress/state fields mapped onto `DownloadEntity`/`DownloadSummary` | verified done | G2 survey (first audit); `percent` null-when-unknown in `DownloadSummary`. B9 minors (`left` derivable, `connectOk`/`connecting` transient — KDoc `DownloadEntity.kt:221`, `downloadPerSize` semantics undefined, `isDeleting` purposeless) have no behaviour to build — adjudicated, first audit. |
| Segmented fields mapped onto engine state | verified done | Segment table + supervisor + connections policy (first audit G2 survey); `threadCount`/`threadCountUser` in `DownloadEntity.kt:213+`. |
| Torrent fields (`mTorrent`, `tempTrackers`) | plan only | §23, owner-deferred until after Alpha. Correctly not built. |
| Per-download `Scheduler` object (§11) | verified done | `DownloadScheduleEntity` + evaluator + runner; driver wired by F-SCHEDULER (service start + 60 s tick + network change + boot re-arm; both save-path re-arms landed). |
| Existing engine (segmented, resume, checkpointing) | verified done | Keep. |
| Progress events never stall a worker (DROP_OLDEST + tryEmit) | verified done | See §5. |

## 5. Crash loop end-to-end (the owner's exact scenario)

Scenario: search in the browser → tab about to load → crash → crash on
every open. Traced against the current tree:

1. **The throw during the search-page load** — GUARDED. `WebPageClient.shouldInterceptRequest`
   (`WebPageClient.kt:461-492`) wraps the pipeline call AND `host.onPageResource`
   (sniffer) in try/catch → log + null (fail-open); the pipeline guards
   itself the same way (`RequestPipeline.intercept` → `interceptUnsafe`).
   A search page fires dozens of intercepts through this chain; no throw
   in any step can kill the process now.
2. **The restore re-loading the crashing tab on the next open** — GUARDED
   for load-time crashes, and now per-load, not one-shot. The marker is
   re-armed on every new main-frame navigation of the current tab and
   cleared on every finish (R1); a crash during any load leaves
   `lastStartCrashed == true` and the next start drops the then-current
   tab (`dropCrashedCurrentTab`, `TabsManager.kt:1266-1283`, wired at
   host `:751-755`). Other tabs restore normally.
3. **A renderer (not process) crash** — GUARDED. `onRenderProcessGone`
   refreezes the tab, shows the crash card (one-card guard, retry
   threshold 3 → Close only), and Reload excludes the tab from the
   session file immediately (both paths, §4 §13 row 7).
4. **The close-browser escape hatch** — GUARDED. Close-browser deletes the
   saved tabs before finishing (A1), so the user can always break the loop
   from the card.
5. **Remaining windows (P2 only):** N2 (a throw in `onPageStarted` before
   the host call skips that one load's re-arm — worst case one extra crash,
   not a loop) and N1 (an SSL pre-cancel throw stalls one load, cannot
   crash or loop). Neither reproduces the owner's reported symptom.

## 6. Engine progress fix — still in place, limiter untouched

- `events` flow is `DROP_OLDEST` (`EngineImpl.kt:1141`,
  `onBufferOverflow = BufferOverflow.DROP_OLDEST`, buffer 256).
- `emit()` (`EngineImpl.kt:7530-7555`): Progress events use
  `events.tryEmit(id to event)` (:7547) — provably non-suspending; the
  worker-handle fields (`lastBytesPerSecond`, `lastPerPartPercents`) are
  updated BEFORE the emit, so a dropped event loses nothing. Non-Progress
  events keep the suspending `emit`, which under `DROP_OLDEST` never
  suspends either.
- All three Progress paths funnel through this one choke point: segment
  `maybeEmit` (`EngineImpl.kt:1046-1060`, emit at :1060, holds its mutex
  across the call), the single-stream read loop, and the playlist tier
  emitter via `host.emit` (`PlaylistDownloader.kt:813` per the fix proof).
- Limiter untouched: `fullSpeedWhenAwayEnabled` is read only by the
  limiter's bypass lambda (`EngineImpl.kt:1150-1160`, collected at :1268);
  `limiter.setDownloadRate` / `setGlobalRate` / `prune` calls intact
  (:1265, :2564, :2853, :2956). `fullSpeedWhenAway` was already
  exonerated by the fix proof's probes (the stall needs a live slow
  collector, not the away toggle).
- Open follow-up check (from memory: "`DownloadProgress.maybeEmit` stops
  emitting after `fullSpeedWhenAway` flips back"): **no mechanism for this
  exists in the tree.** `maybeEmit`'s gate is purely time-based
  (`now - lastEmitMs < intervalMs`, `intervalMs` fixed at construction
  from `deviceProfile.checkpointIntervalMs`, `:3595` / `:6331`); it never
  reads `fullSpeedWhenAway` or the limiter. Nothing to fix on this path;
  a phone reproducer would be needed to reopen it.

## 7. Class-(c) hunt — FEATURE_MAP logic in §12–§15/§26 with NO checklist row

**None found.** Checked every logic bullet in the span against the rows:
- §12: `newTab`'s `downloadInfo`/`bundle`/`desktopMode` params (inside the
  9-arg partial row); `TabNumberChangedListener`, `removeTab` sync, restore
  keys, closed-tab restore — all rowed. The only un-named item is the
  exact-current flows (R4 — the map itself names none).
- §13: URL fallback to `mWebViewUrl` (normalized) and scroll-position copy
  — inside the save row (see the §13 table note: implemented via live
  `tab.url` + `WebView.saveState` bundle, the safer restore direction);
  retry-map removal + URL deletion — rowed (partial, §4 §13 row 7).
- §14: "reads the error URL and the WebView's current URL" — the current
  URL is logged (`WebPageClient.kt:894` `WebView URL: ${webView.url}`); the
  dialog uses the error URL, which is the behaviourally relevant one. No gap.
- §15: `showAccessBlockedMessage(7)` — inside the deny row
  (`blockedPermissionMessage`); all six per-site permission getters —
  rowed (`getLocationAccess`/`getCameraAccess`/`getMicrophoneAccess` in the
  three-state row, `getBlockWebRTCLeak` in the WebRTC row,
  `getAllowOpenExternalApp`/`getAskOpenTab` rowed).
- §26: every blueprint item (1)–(10) and every field group has a row; the
  unmapped B9 minors were already adjudicated as having no behaviour to build.

## 8. Bottom line for the parent

- **58 of 69 rows in span verified done in code; 8 are accepted
  partials/divergences; 1 is plan-only (torrent); 1 is n/a (R4); 1 is a
  deliberate divergence (incognito never persisted).**
- **R1–R7: all closed** — R1, R2, R3, R5, R7 in code; R4 as a doc decision;
  R6 except one stale number (N3).
- **Remaining open items: N1 (P2, SSL handler unanswered on a pre-cancel
  throw — stalled load, no crash), N2 (P2, onPageStarted throw skips one
  load's re-arm — worst case one extra crash), N3 (P2, doc-only: header
  paragraph §4 = 34, actual 37).**
- The owner's exact crash-loop scenario is guarded end-to-end for its known
  cause, for load-time repeats (now per-load, not one-shot), for renderer
  crashes, and via the close-browser escape hatch. The "zero gaps" bar is
  NOT met literally until the three P2s above are fixed — but there is no
  P0/P1 and no behaviour gap vs 1DM left in this span.
- Verification limitation (read-only lane): no builds or tests were run
  here; test outcomes are cited from the fix proofs' recorded runs
  (`proof-gap-crash-harden.md`, `proof-gap-tabs-crash.md`,
  `proof-gap-engine-progress.md`, `proof-gap-app-chrome.md`,
  `proof-gap-manifest-flags.md`). JUnit XMLs were not re-parsed.
