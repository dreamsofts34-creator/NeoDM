# Proof — Crash-loop hardening (re-audit R1/R2/R3/R7), 2026-12-03

Lane: crash-loop hardening for Spec 025. Scope: `SafeMode.kt` (re-arm method
only), `FulgurisBrowserHost.kt`, `WebPageClient.kt` (+ `WebPageChromeClient.kt`),
tests, the affected checklist rows, this proof. No push, no CI, no SSH/VPS.
Clean-room: reimplemented in NeoDM's own code; no 1DM code/strings/assets.

## Root cause

The owner's symptom was a crash loop — crash immediately on every open.
The known trigger was guarded by the crash-fix lane, but the re-audit
(`proof-reaudit-tabs-crash.md`) found the hole in the crash chain:

- **R1 (P1):** the `SafeMode` marker was written once at process start and
  cleared exactly once on the first `onPageFinished` of the current tab
  (`startupMarkedClean` flag), never re-armed — yet the session file picks up
  later navigations' URLs promptly. A process death mid-load after the first
  finish left the crashing URL persisted with `lastStartCrashed == false`,
  so the next start restored it; and a crash that needs a successful finish
  first (e.g. a throw in an unguarded callback — R2) could then repeat every
  open.
- **R2 (P2):** `WebPageClient.kt` had only two `try {}` blocks;
  `onPageStarted`, `onPageFinished`, `shouldOverrideUrlLoading`,
  `onReceivedSslError`, `onRenderProcessGone`, and the `WebPageChromeClient`
  callbacks (`onJsAlert`/`onJsConfirm`, `onGeolocationPermissionsShowPrompt`,
  `onPermissionRequest`, `onCreateWindow`, `onShowFileChooser`) ran
  unguarded — a throw on the UI thread kills the process. This is the throw
  source R1 needs.
- **R3 (P2):** `openPopupTab` returned false silently
  (`runCatching…getOrNull() ?: return false`, no dialog/toast/log).
- **R7 (P2):** test gaps — no dedicated tests for D2 (SSL one-time bypass
  spent on success), D3 (`sslErrorUrls` cleanup), or a direct `onCreateWindow`
  queue test for C2. The code was verified correct on read; the tests pin it
  against regression.

## Fix

- **R1 — `core-runtime/.../runtime/SafeMode.kt`:** added `rearmMarker()` —
  best-effort rewrite of the marker file with `clockMs()` (same format as
  `onProcessStart`). File format and `CRASH_THRESHOLD`/Safe Mode behaviour
  unchanged. **`app/.../neo/FulgurisBrowserHost.kt`:** removed the
  `startupMarkedClean` field; `onPageStarted` (current tab) now calls
  `safeMode?.rearmMarker()` as its first statement; `onPageFinished`
  (current tab) now calls `safeMode?.markCleanStartup()` unconditionally.
  Any load-time process death is therefore always flagged, and a clean
  finish still reads clean.
- **R2 — `fulguris-core/.../view/WebPageClient.kt`:** added top-level
  `internal inline fun <T> failOpenCallback(name, default, block)` (try/catch
  `Throwable` → `FulgurisLog.e(t, "WebView callback $name failed open")` →
  default). Every override is guarded: four `*Unsafe` splits with untouched
  bodies (`onPageFinished` — custom try/catch; a throw still runs the finish
  bookkeeping or explicitly skips it safely via `failOpenPageFinished` —,
  `onPageStarted`, `shouldOverrideUrlLoading` default false,
  `onReceivedSslError` swallow), expression-form `= failOpenCallback(...)`
  wraps (`onReceivedClientCertRequest`, `onReceivedError`, `onLoadResource`,
  `doUpdateVisitedHistory`, `onReceivedHttpError`, `onPageCommitVisible`,
  `shouldOverrideKeyEvent` default false, `onUnhandledKeyEvent`,
  `onReceivedLoginRequest`, `onRenderProcessGone` default false),
  `onScaleChanged` Unsafe split (early `return` in the body), and custom
  catches (`onReceivedHttpAuthRequest` → `handler.cancel()`,
  `onFormResubmission` → `dontResend.sendToTarget()`,
  `onSafeBrowsingHit` → `callback?.backToSafety(true)`).
  `shouldInterceptRequest` was already fail-open guarded (unchanged).
  **`fulguris-core/.../view/WebPageChromeClient.kt`:** all overrides guarded
  the same way — JS dialogs default **false** (falls back to WebView's own
  default dialog, which answers the JsResult; returning true after a throw
  would hang the page's script), `onPermissionRequest` fails closed
  (`request.deny()`), geolocation denies `(origin, false, false)`,
  `onShowFileChooser` answers null + returns false.
  No global `Thread.setDefaultUncaughtExceptionHandler` (per-callback guards
  only, per the task).
- **R3 — `FulgurisBrowserHost.kt`:** added the `internal var popupTabFactory`
  seam (null = real `tabsManager.newTab(...)`); `openPopupTab` now logs the
  failure (`NeoLog.e`) and shows the A6/A7 `showTabCreateFailed` dialog with
  `formatTabCreateFailureDetail(e)` (message + class), like
  `openTab`/`openTabInBackground`.
- **R7 — tests:** `SslBypassSettleTest` (D2 bypass spent on clean finish,
  second error asks again; D3 fixed-cert cleanup + destroy cleanup),
  `AskOpenTabQueueTest` (C2 — allow/allow and deny/deny through the real
  host's `onCreateWindow`).
- **Fixture fix found by the tests (not a product bug):** the
  `(int, X509Certificate, String)` `SslError` constructor dereferences the
  certificate under android-all real code, so passing a null cert NPEs at
  construction (`SslCertificate.<init>` → `X509Certificate.getSubjectDN()`).
  Both the guard test and the SSL test now build the error from the public
  string constructor `SslCertificate("CN=bad.example", "CN=bad.example",
  Date(0), Date(now + 86_400_000))` + `SslError(SslError.SSL_UNTRUSTED, cert,
  url)`. Same fix applied in `SslBypassSettleTest.kt`'s `sslError()` helper.

## Test counts (all from JUnit XML parsed with ElementTree; mtime verified fresh)

| Run | Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| `:core-runtime:testDebugUnitTest` | `SafeModeTest` | 16 (13 existing + 3 new re-arm) | 0 | 0 | 0 |
| `:fulguris-core:testDebugUnitTest` | `WebViewCallbackGuardTest` | 11 | 0 | 0 | 0 |
| `:fulguris-core:testDebugUnitTest` | `TabCreateFailureTest` (neighbour) | 4 | 0 | 0 | 0 |
| `:fulguris-core:testDebugUnitTest` | `DeleteSavedTabsTest` (neighbour) | 1 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` | `CrashLoopRearmTest` (R1) | 2 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` | `PopupTabFailureTest` (R3) | 2 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` | `AskOpenTabQueueTest` (C2) | 2 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` | `SslBypassSettleTest` (D2/D3) | 3 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` | `JsDialogQueueTest` (neighbour) | 1 | 0 | 0 | 0 |
| `:app:testDebugUnitTest` | `FulgurisBrowserHandoffTest` (neighbour) | 39 | **1** | 0 | 0 |

**All lane tests pass: 16 + 11 + 2 + 2 + 2 + 3 = 36 new/changed-area tests, 0
failures**, plus 6/0 neighbour tests. The single failure in
`FulgurisBrowserHandoffTest` is NOT this lane's (see below).

Note on `SafeModeTest`: the 16/0 above is from the verified run at 02:34 UTC
(JUnit XML 3s old at count time, BUILD SUCCESSFUL). Two later re-run attempts
(02:47 and 02:50 UTC, after the other suites) failed at Gradle startup on the
journal-1 lock under sibling-lane contention and produced no new XML — an
infrastructure block, not a test result; nothing in `:core-runtime` changed
between the verified run and the attempts. No further retry: the lane rule is
wait + retry once, and sibling builds (`BrowserPrefsStoreTest`,
`DownloadsScreenScheduleTest`) were running concurrently through the window.

## Open failure — NOT this lane's (F-HANDOFF follow-up lane, out of scope)

`FulgurisBrowserHandoffTest > direct start carries the sw drain when the
editor is skipped` — `AssertionError: expected null, but was:
<DownloadEditorTarget(url=https://example.com/clip.mp4, …, isServiceWorker=true,
preparedId=uuid1, …)>` at line 547. The test sets
`state.skipDownloadEditorGlobal = true` and expects the SW-prepared download
to start directly (editor target null); the editor opened anyway.

Evidence it is not caused by this lane:

- The failing path is the SW-drain / download-editor resolution
  (`host.onDownloadRequested` → SW prepare → editor decision, the
  `globalSkipEditor = state.skipDownloadEditorGlobal` decision at
  `FulgurisBrowserHost.kt:2496`). None of this lane's edits are on that path:
  the host edits are `onPageStarted`/`onPageFinished` (~line 1200) and
  `openPopupTab` (~1814); the client edits guard WebView callbacks;
  `shouldInterceptRequest` was already guarded before this lane.
- The file is the F-HANDOFF follow-up lane's active work: it grew from 32
  tests (their proof) to 39, and was edited by that lane at 02:33–02:42 UTC
  during this lane's `:app` run — including the brand-new `installSwBridge`
  helper the failing test uses (they fixed its own compile errors —
  `serviceWorkerBridge` private setter via reflection, and a bogus
  `androidx.compose.ui.test.onAllNodes` import in `DownloadsScreenScheduleTest`
  — themselves minutes before the run; this lane did not touch either file).
- Fixing it would require touching the download/editor hand-off path, which
  this lane's scope explicitly forbids. It is left for the F-HANDOFF lane;
  the parent should route it there. It does not block this lane's verdict:
  every test in this lane's area is green.

## Residuals (known, accepted — not fixed in this lane)

- Background-tab loads do not re-arm/clear (host `onPageStarted`/
  `onPageFinished` are current-tab-only); acceptable because the drop guard
  is current-tab-only by design.
- An `onPageStarted` throw before `host.onPageStarted` leaves that one load
  un-re-armed (its `onPageFinished` still clears the marker).
- `requestPermissions`/`requestResources` (WebRtcPermissionsView impls) are
  unguarded directly — they are only called by `WebRtcPermissionsModel` from
  inside the guarded `onPermissionRequest`, so they are covered transitively.

## Checklist updates (`1dm-parity.md`)

- §12 +1 row (R3, pop-up failure dialog) → 15.
- §13 +2 rows (R1 per-load re-arm; R2 fail-open callback guards) → 13.
- §14 D2/D3 rows updated: "no dedicated unit test" notes removed, now
  `SslBypassSettleTest 3/0`.
- §15 C2 row updated: direct `onCreateWindow` queue test now
  `AskOpenTabQueueTest 2/0`.
- Coverage table: §4 34→36, §12 14→15, §13 11→13, §14 10→11, Total 542→**547**.
- **R6 fold-in note:** the re-audit's R6 numbers (§3→28, §4→35, Total 542)
  are stale against the current tree — direct row counts taken now give
  §3 = 29 and §4 = 36 (one row each landed in §3/§4 from sibling lanes
  after the re-audit; the pre-change true total was 544, not 542). The
  table now uses the directly-counted numbers: §3 stays 29, §4 → 36, and
  the table's section rows sum to 547, equal to the Total row. `plan.md`
  was not touched (Batch E count is the R6 remainder, out of scope). The
  R4 and R5 rows were not touched.

## Files changed

- `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/SafeMode.kt`
  (added `rearmMarker()`)
- `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/SafeModeTest.kt`
  (+3 tests)
- `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt`
  (R1 re-arm/clear, removed `startupMarkedClean`; R3 `popupTabFactory` +
  dialog)
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebPageClient.kt`
  (helper + all callback guards)
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebPageChromeClient.kt`
  (all callback guards)
- `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/browser/TabFailureHandlingTest.kt`
  (fixture recording fields only — additive)
- `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/browser/WebViewCallbackGuardTest.kt`
  (new, 11 tests)
- `app/src/test/java/com/dreamsofts/neodm/neo/CrashLoopRearmTest.kt`
  (new, 2 tests)
- `app/src/test/java/com/dreamsofts/neodm/neo/PopupTabFailureTest.kt`
  (new, 2 tests)
- `app/src/test/java/com/dreamsofts/neodm/neo/AskOpenTabQueueTest.kt`
  (new, 2 tests)
- `app/src/test/java/com/dreamsofts/neodm/neo/SslBypassSettleTest.kt`
  (new, 3 tests; incl. the SslCertificate-construction fix)
- `specs/025-1dm-logic-parity/1dm-parity.md` (rows + coverage table, see above)
- `specs/025-1dm-logic-parity/proof-gap-crash-harden.md` (this file)
