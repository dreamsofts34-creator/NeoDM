# Beta 1.0.0-beta.1 (WebView) — device bugs

Reported by the owner on his Poco M3, 2026-12-01 ~06:56 PKT, from the Beta
1.0.0-beta.1 WebView build (24.5 MB, handed over 2026-11-30 ~20:48 PKT).
Screenshots: `workspace/user/files/315693_0_ckhe.jpg` (browser, Google search),
`315694_1_znco.jpg` (browser, blank page), `315695_2_ar0p.jpg` (Downloads, dark).

Status key: OPEN / IN PROGRESS / FIXED-unverified / VERIFIED.
Nothing is marked fixed until the owner confirms it on his phone.

## Bug 1 — Browser: not Chrome-like flow/feel; search feels like another screen; site clicks do not work; no tab management

**Status: FIXED-unverified (BROWSER lane, 2026-12-01 07:46 PKT).** Single persistent browser screen (BrowserScreen rewritten, PageOverlay deleted), new-tab handoff via `onTabAdded` (reproduced first, 3 tests, 1 failed as predicted), 1DM-style tab drawer (TabDrawer + TabStore persistence), 1DM-style media flow (top-right capture notification + download editor dialog). Proof (verified from disk): `:feature-browser` 139/139 green; `:app` 180 total / 179 passed / 0 failed / 1 skipped (pre-existing R8 leg); new tests NeoBrowserHandoffTest 7/7, NeoStateDownloadEditorTest 14/14, TabStoreTest 6/6, TabStateTest 21/21. Honest gaps: error page is a Compose overlay (not in-WebView HTML); TabStore is a cold-start snapshot (engine TabManager stays the runtime truth); no confirm dialog on tab close; BlobHook/blob: support + close-empty-tab-on-download are follow-ups; cookie reference stays null until the Phase 3.6 credential store. Owner's phone verdict still pending.

**Owner's words (2026-12-01 06:56 PKT):** "Browser bilkul b chrome jesa work
flow aur feel ni hai, search pr esa feel hota hai jese tab switch howa aur alag
screen pr gaya, site pr click kaam hi ni krte, tabs management hai hi ni. Tum 1dm
app ka flow aur architecture dekho k wo kese kaam kerta hai webview k sath phir
usi k mutabik apne project k ui ma integration kro."

### Observed (from the three screenshots)

1. **Search = different screen.** The user searched "vegamovies" from the browser
   home. The Google results render, but the whole layout changes: the home
   (logo, shortcuts, feed) disappears and a different toolbar appears (Home /
   Back / Forward / omnibox / tab count / menu). It feels like a tab switch to
   a new screen, not like typing in Chrome's omnibox.
2. **Site clicks do nothing / blank page.** After tapping a Google result, the
   page area is a completely blank white page (`315694_1_znco.jpg`, 6:52 AM,
   0.2 KB/s). The "Download media" FAB and bottom nav are still there; the
   WebView shows nothing.
3. **No tab management (from the user's perspective).** The only tab UI is the
   small number badge ("1") in the toolbar. There is no visible tab strip, no
   obvious way to see, switch, or close tabs.

### Root cause — researched in code (parent, 2026-12-01)

**1a. Two screens, not one browser.** `NeoDmApp.kt:143` hosts
`PageOverlay(state, pageContent)` whenever `state.pageUrl != null`;
`PageOverlay` (`app/.../ui/screens/Overlays.kt:62`) is a full-screen
`Column(fillMaxSize())` with its OWN toolbar (Home / Back / Forward /
`OmniboxBar(showLock = true)` / TabCount / Menu) and the WebView below it.
The browser home (`BrowserScreen.kt`) is a different composable with a
different toolbar (TopBar: Home / "N" / TabCount / Menu) plus logo, omnibox,
pills, shortcuts, feed. Searching sets `pageUrl` (`NeoState.openUrl` ->
`bridge.openOrLoadUrl`) and the home is replaced by the overlay — a hard
switch between two screens. Chrome (and 1DM) have ONE browser screen: the
omnibox stays mounted and the content area swaps between home and page.

**1b. New-tab links open in the background and the host never switches to
them.** `SystemWebViewEngine.onCreateWindow`
(`feature-browser/.../browser/SystemWebViewEngine.kt:906-924`) handles
`target=_blank` / `window.open` correctly at the engine level: it opens a new
tab with `BLANK_URL`, creates its WebView, wires the `WebViewTransport`, and
returns true — the system loads the target URL into the new tab's WebView.
BUT there is **no engine-to-host notification that a tab was created** (the
listener interface, lines ~1021-1026, has `onProgress` / `onTitle` /
`onLocationChange` / `onCanGoBack` / `onCanGoForward` / `onPageFinished` /
`onPageError` / `onCrash` / `onWebViewRecreated` / `onMediaObserved` /
`onFindResult` — no `onTabAdded`; grep for `onTab`/`TabAdded` in
`NeoBrowser.kt` + `SystemWebViewEngine.kt` returns nothing). And the host's
`onLocationChange` / `onPageFinished` (`NeoBrowser.kt:107-127`) ignore events
from any tab that is not `currentTabId`. So a link that opens a new tab loads
in the background while the UI keeps showing the old tab — the tap appears to
do nothing — and the new tab is reachable only through the tab switcher.
The blank page (screenshot 2) is the visible symptom of this broken new-tab
handoff: the new tab's WebView is shown without its URL delivered, or the
host displays a tab whose WebView was never given the URL. The exact trigger
shape (same-tab vs `target=_blank`, which link) needs reproduction with a
real link before the fix, the way Bug 5 was reproduced (E1 approach).

Supporting fragility (same area, not yet proven as the trigger):
`NeoBrowserPage` (`NeoBrowser.kt:~842`) resolves the tab with
`remember(url) { host.tabIdForUrl(url) ?: host.ensureCurrentTab(url) }`, and
`tabIdForUrl` is an EXACT string match on the engine tab's recorded URL —
during a navigation / redirect the recorded URL lags the displayed URL, so
the match fails and the fallback runs. The AndroidView factory also has a
bare-`WebView(context)` fallback (`engineWebView(tabId) ?: WebView(context)`),
a blank WebView with no URL and no client, which must never be shown.

**1c. Tab management exists in code but is undiscoverable.** `TabSwitcher`
(`Overlays.kt:171`, hosted at `NeoDmApp.kt:154`, opened by
`state.tabsOpen = true`) is real: grid of tab cards, search, grid/list
toggle, recently closed, close-all, duplicate. Its ONLY entries are the small
tab-count badge in the home TopBar (`BrowserScreen.kt`) and in the
PageOverlay toolbar — a bare number in a 44dp box, no label, no strip, no
drawer. The user never found it. Chrome shows a prominent tab button; 1DM
uses a left edge-swipe drawer (see below).

### 1DM research — DONE 2026-12-01 (research agent, public sources only)

Full report: `specs/015-webview-browser/1dm-research.md`.
Subject: 1DM: Browser & Video Download (One Download Manager, Vicky Bonick,
`idm.internet.download.manager`, v20.0, 50M+ downloads).

**Headline: 1DM's browser is a Lightning Browser fork** (open-source Android
browser by ACR Development, `acr.browser.lightning`, MPL-2.0). 1DM embeds it
and adds its own download engine, media capture, Website Grabber, ad-block
lists, password manager and start page. Lightning is a System WebView
browser: one `BrowserActivity`, a `BrowserPresenter` orchestrating a
`TabsRepository`, one WebView per tab, tabs/bookmarks in side drawers.

Verified facts that define the target flow:
- **One persistent browser screen.** One activity, one screen. Search,
  navigation, tab open/switch all happen inside it; the address bar stays
  visible; nothing "switches to a different screen".
- **Address bar:** top (default) or bottom (configurable). Padlock (tap ->
  Site settings; long-press -> Site settings), URL/search field, Download
  button (toggleable), configurable shortcuts. Bottom "Shortcut Menu strip"
  (configurable, reorderable).
- **Tabs: left navigation drawer, not a grid.** Vertical list with live
  preview thumbnails (`PreviewModel`, bitmap cached to disk after page
  load), title + favicon. Search tabs, drag-and-drop reorder, multi-select
  (refresh/close), close with optional confirmation. Swipe on the address
  bar to switch tabs. Incognito = separate activity. Tabs frozen/restored
  across sessions (`TabsRepository.freeze()` + `BundleStore` persists
  history, titles, URLs); lazy tabs load on demand. No numeric tab-count
  badge and no "recently closed" list are documented — the count lives in
  the drawer list.
- **Navigation:** plain link tap loads in the SAME tab (same WebView).
  `target=_blank` / popups open a **new tab next to the parent tab**
  (foreground/background per setting; optional "ask before opening new
  tabs" dialog). Long-press link -> context menu (open in new tab, Open
  link in download editor, Open in App, copy link, share, use link text as
  file name). Long-press Back/Forward -> URL history stack to jump several
  steps.
- **Browser -> downloads (the core journey, official FAQ verbatim):** "Use
  the inbuilt browser to open streaming website. Play music/video, the app
  will catch the link and show a notification at the right corner of
  screen. Click on the notification and select the file to download."
  Entry points: (1) capture notification at the top-right corner, (2)
  address-bar Download button, (3) injected Download button on supported
  social posts, (4) Captured links list. Capture is an active page-level
  feature ("Capture audio/video" toggle; turn it OFF to log in / solve
  captcha, then back ON). Resolution-aware: switch resolution in the player
  and 1DM captures that quality. Session sharing: log in inside the 1DM
  browser; the downloader sends the browser's cookies / referer /
  user-agent. Formats: m3u8, MP-DASH, m3u, ts->mp4, audio+video merge.
  Download editor dialog (name, folder, parts) -> Start -> row appears in
  the Downloads list. Website Grabber extracts all static files from a
  page; Batch downloader by URL pattern. Expired link refresh: "Refresh
  link in browser" -> play media again -> captured file shows an "M" mark
  -> "Update existing download link".
- **Architecture:** System WebView (Chromium). One WebView per tab
  (`TabAdapter` bridges one WebView to one `TabModel`; `WebViewFactory`
  creates WebViews; `TabsRepository` owns the list). Only the selected
  tab's WebView is shown; inactive tabs pause / freeze. `TabWebViewClient`:
  `shouldInterceptRequest` with `AdBlocker`, `onPageStarted` /
  `onPageFinished`, SSL state, HTTP auth. `TabWebChromeClient`:
  `onProgressChanged` (progress bar), `onReceivedIcon` (favicon),
  `onShowFileChooser` (file upload, incl. multiple files), geolocation.
  App size ~48 MB on Play — a full WebView browser + download manager
  fits in that size.
- **Not verified in public sources:** the exact internal capture hook
  (`shouldInterceptRequest` vs `DownloadListener` vs JS injection —
  closed source); the out-of-the-box default back-button behaviour;
  whether 1DM uses `setDownloadListener` for direct file links.

### Fix plan (follows the 1DM model — spec 016, BROWSER lane)

Spec: `specs/016-beta-browser-fix/spec.md` (§3 single screen, §4 link taps +
new-tab handoff, §5 tab drawer, §6 media flow).

1. **Single persistent browser screen.** Merge the home and the page into
   ONE browser screen: the toolbar/omnibox stays mounted; the content area
   swaps between home content (logo, shortcuts, feed) and the current tab's
   WebView. Searching navigates the current tab's WebView in place; the
   address bar always shows the current tab's URL. No `PageOverlay` as a
   separate screen. (Keep the existing Chrome-like pieces: OmniboxBar,
   Bookmarks/History, FindBar, QR scanner, shortcut editor, site info.)
2. **Link taps.** Plain tap -> same tab, same WebView. `target=_blank` /
   `window.open` -> new tab next to the parent AND the host switches to it:
   add an `onTabAdded` (engine -> host) notification, the host sets
   `currentTabId` + `pageUrl` to the new tab and syncs the tab list.
   Long-press link -> context menu (new tab, download, copy, share).
   Reproduce first with a real link (same-tab + `target=_blank`) and prove
   both paths with a tap-through test; remove the bare-`WebView(context)`
   fallback (a tab without a WebView must load its URL, never show blank).
3. **Tab management, 1DM-style.** Left edge-swipe drawer listing tabs with
   title + favicon + preview, search, drag-reorder, close, new tab; tabs
   persist across launches. Keep the tab-count badge as the drawer entry
   too, but make it prominent and labelled. (A Chrome grid switcher is the
   alternative; the drawer is cheaper and is what 1DM itself ships.)
4. **Media download flow, 1DM-style.** Play media -> catch link -> in-
   browser notification (top-right corner, not a floating button over the
   page, not a feed card) -> tap -> pick file/quality -> download editor
   dialog -> Start -> row appears in Downloads. Cookies / referer /
   user-agent travel from the WebView session into the download request.
   (The sniffer + media panel already exist; the flow and the notification
   placement change.)
5. **Verify on the owner's phone.** No live device/emulator tap test exists
   in this environment; the owner's Poco M3 is the proof for the rendered
   browser, exactly as the Beta handover stated.

### Addendum — failed loads have no error page (research 2026-12-01)
A failed load is visually identical to screenshot 2's blank page, which makes
the bug harder to tell apart from a handoff failure. `onPageError` /
`onReceivedHttpError` / SSL errors all funnel into `onPageError`
(`SystemWebViewEngine.kt:748,753,762`), and the host's handler
(`NeoBrowser.kt:147`) only resets progress and shows a toast — there is no
error-page composable anywhere in `app/` or `feature-browser/` (grep for
`onPageError|ErrorPage|error page` finds only the toast path). Add a real
in-WebView error page (URL + reason + Retry) for main-frame failures, so a
load that fails says so instead of going blank white. (The toast stays as
well; the error page is the fix.)

## Bug 2 — Downloads connection panel still shows fake data

**Status: FIXED-unverified (PANEL lane, 2026-12-01 07:27 PKT).** Implementation done (A1–A5): the panel now attributes the real aggregate speed to the ACTIVE transport's line; on a mobile-data-only phone the Mobile line is active and Wi-Fi reads "off". Proof: `:app:compileDebugKotlin` GREEN; full `:app:testDebugUnitTest` 153 tests / 1 failed (demo-mode test bug, fixed, test-only) / 1 skipped; 15/16 new `TransportAttributionTest` + all 137 pre-existing green. The fixed demo test has NOT re-run green yet — the full suite is blocked by the BROWSER lane's in-progress refactor breaking `:app` compilation; re-run once the browser lane lands compilable code. Owner's phone verdict still pending.

**Owner's words (2026-12-01 06:56 PKT):** "Connection tab abhi b fake data
show krta hai."

### Observed (screenshot `315695_2_ar0p.jpg`, Downloads, dark theme, 6:52 AM)

Dual toggle OFF. Wi-Fi chip highlighted, dotted line with animated dots from
Wi-Fi to "NeoNet", "Wi-Fi 0.0". Mobile chip dimmed, "Mobile off". Speed
"0.0 MB/s". The phone is on **4G mobile data** (status bar shows 4G, no
Wi-Fi icon) — so the panel claims Wi-Fi is the active transport and Mobile
is off, which is backwards from reality. (Speed 0.0 with no downloads
running is honest; the fake part is the transport attribution.)

### Root cause — verified in code (parent, 2026-12-01)

This is the same Bug 2 Phase A from the alpha.2 session, NOT fixed by the
Beta Settings lane. The Settings lane wired only the Dual toggle rule
(preference AND Wi-Fi AND cellular); items A3/A4/A5 were never implemented.

- `NeoViewModel.kt:183` sets `mobileSpeed = 0f` — hardcoded. The comment at
  lines 146-149 states it plainly: "`mobileSpeed`: always 0. Searched
  core-engine, core-data and ..." — no per-transport byte reporting exists
  anywhere in the engine.
- `NeoState.mobileSpeed` (`NeoState.kt:1515-1516`) sums each download's
  `mobileSpeedOf`, which is `d.mobileSpeed` — always 0 with the real engine.
- `SpeedPanel` (`DownloadsScreen.kt:94-98`) reads `wifi = state.wifiSpeed`
  (the sum of every running download's speed) and `mobile = state.mobileSpeed`
  (always 0), so the Wi-Fi line always carries all real speed and Mobile
  always reads 0/off.
- `NetworkDiagram(dual, animate)` (`NetworkDiagram.kt:54`) animates the
  Wi-Fi line whenever `animate` is true and the Mobile line only when `dual`
  is true — it has no per-lane activity input, so it cannot show which
  transport is actually in use.

### Fix plan (Bug 2 Phase A — spec 016 §7, PANEL lane)

- A1: connectivity source for BOTH transports + the active transport. The
  Settings lane's `NetworkAvailability.kt` (allNetworks scan +
  default-network callback) already has this — reuse it, do not rebuild it.
- A2: expose `wifiAvailable`, `cellularAvailable`, `activeTransport` to
  `NeoViewModel` / `NeoState`.
- A3: attribute the real aggregate speed to the ACTIVE transport's line;
  the other line reads "off".
- A4: animate ONLY the lane in use, and only while a download is running.
- A5: `NetworkDiagram` gains per-lane activity inputs.
- The Dual rule (preference AND Wi-Fi AND cellular, switch disabled with the
  reason shown) stays as the Settings lane built it. Phase B (a real
  dual-connection engine with per-transport sockets) is still a separate
  post-Alpha feature, not this bug.

## Bug 3 — Download engine does not work; nothing downloads; app never asks for storage permission

**Status: FIXED-unverified (DOWNLOAD lane, 2026-12-01).** Diagnosis + fix implemented; proof green (see below). Owner's phone verdict pending.

**Owner's words (2026-12-01 07:40 PKT):** "Ek kam aur hai download engine kaam ni kr rha kuxh b download ni hota. App storage ki permission hi ni leti, ye b 1dm se dekho aur wohi logic use kro permission k liye."

### Observed
Nothing downloads at all in the Beta build. The app never asks for storage permission.

### Root cause — diagnosed end to end (DOWNLOAD lane, 2026-12-01)
- **Storage permission is NOT the cause of the transfer failure.** The engine writes `.part` files to internal `filesDir/parts` (no permission needed) and publishes via a MediaStore insert (API 29+, no permission needed). On the owner's Poco M3 (API 29–31) the engine's whole write path needs no storage permission. The owner observed a true fact (the app never asks) that is not the blocker — the permission flow is still implemented per his instruction + the Fulguris shape.
- **Prime suspect (fixed): the roaming gate is fail-CLOSED on an unproven signal.** Both the UI start gate (`NeoState.startDownload` → toast, no row) and the engine worker gate (`runWorker` → WAITING_NETWORK/ROAMING) treated `NET_CAPABILITY_NOT_ROAMING` ABSENCE as roaming. The capability is a positive attestation ("this network is not roaming"); its absence means "not reported" — several carriers / OEM ROMs don't report it on a home network, it is absent for VPN transports and transiently during network setup. With `stopOnRoaming` default ON, any gap in that attestation blocks EVERY mobile download. Everything else in the path permits mobile data by default (wifiOnlyGlobal=false, allowMeteredGlobal=true, dualEnabled=true, no cap). Fix: `resolveRoaming` (core-engine `NetworkPolicy.kt`) — roaming blocks only on positive evidence; absence/unknown is NOT roaming. The warn-before-data dialog (default ON) remains the cellular cost guard. A positive telephony signal would need READ_PHONE_STATE (owner decision, not taken).
- **The failure was invisible by construction (fixed).** Every WAITING row rendered as "Waiting for Wi-Fi" (`DownloadsScreen.kt:220`) regardless of the real reason (ROAMING / no network / metered / portal); ERROR/FAILED rows rendered as Paused with no reason on the list (`NeoViewModel.toDlStatus`). Fix: `DownloadSummary.errorReason` (new) flows to the UI row; Waiting rows show the real wait reason (`waitReasonText`), failed rows show "Failed: <reason>" (`failureReasonText`).
- **1DM permission behavior: NOT verifiable from an authoritative public source** (official FAQ/docs not reachable; only APK-mirror listings + a 2026 roundup noting modern managers save via MediaStore without broad permission). Fulguris shape used instead (verified, `fulguris-core-architecture.md:556-557`).
- **Other path checks (all clean):** production wiring is correct (real engine + settings sync + live network source into NeoState); warn dialog exists and is hosted; queue promotion cap is ≥1 (`effectiveCap` coerces to 1); probe is plain OkHttp; publish failure already fails the row with a reason (`publishStep` → `failRow`); write-failure surfacing already proven by `EngineFaultTest` (OUT_OF_SPACE + errorReason).

### Fix implemented (DOWNLOAD lane, 2026-12-01)
- `resolveRoaming` fail-open + both derivations wired to it (`ConnectivityManagerNetworkPolicy`, `NetworkAvailabilitySource`); `evaluateNetworkPolicy` ROAMING leg untouched (still parks on a true roaming snapshot — existing `NetworkPolicyTest` legs).
- Failure surfacing: `DownloadSummary.errorReason` → `observeAll` → UI `Download.errorReason`/`isFailed`; row labels via `waitReasonText` / `failureReasonText`.
- Storage permission flow (Fulguris shape): manifest `WRITE_EXTERNAL_STORAGE` + `READ_EXTERNAL_STORAGE` with `maxSdkVersion="32"`; `StoragePermissionGate.needsRequest` (API 29–32 + not granted → request; 0/unknown and 33+ never); gate first in `startDownload`/`startCapture` (held start re-enters the gated entry on grant); rationale dialog on first denial, Settings deep-link on permanent / second denial (`NeoDmApp` launcher + dialogs, `NeoState` flow; `deviceApiLevel` is set by the host at startup, so the gate never fires in plain unit tests — see the regression note below).
- Tests: `RoamingSignalTest` 5/5 (reproduced RED first — 3 failed pre-fix on the absent/unknown legs), `StoragePermissionGateTest` 13/13 (pure gate + state-level hold/grant/denial legs), `DownloadFailureSurfacingTest` 12/12.
- **Regression caught by the full suite (fixed same day):** the first gate read `Build.VERSION.SDK_INT` directly in `NeoState` — in plain unit tests that stub is 0, so `needsRequest(0, false)` fired and held every start; `NeoStateDownloadEditorTest` went 5/14 red (editor confirm never reached the engine). Fix: the gate reads `NeoState.deviceApiLevel` (host-set at startup, 0 = unknown = never gates) and `needsRequest` is `apiLevel in 29..32`. Full `:app` suite green after the fix; the editor tests are 14/14 again.
- **Proof (verified from JUnit XMLs on disk, 2026-12-01):** `:app:testDebugUnitTest` **221 tests / 0 failures / 1 skipped** (pre-existing skip; baseline 196 after the LOGS lane + 25 new: gate 13 + surfacing 12); `:app:compileDebugKotlin` green. Core-engine, targeted classes covering the changed files (79 tests): NetworkPolicyTest 24/24, NetworkPolicyHarnessTest 13/13, EngineFaultTest 18 (9 pre-existing skips, 0 failures), RoamingSignalTest 5/5 — plus 2 failures that are NOT this lane's: EngineTest's 128-worker leg times out at 120 s (proven off the changed path — the test passes no network policy, so `resolveRoaming` never runs, and it never calls `observeAll`; the test's own comment records 104/128 peaks in single-class runs, and "Engine-lane contention timeouts" is already an open item) and ErrorHarnessTest's truncated-body leg (known expectation mismatch — download completes with the correct hash but the retry isn't recorded; needs a spec decision / VPS re-run, recorded before this lane). The full core-engine suite was started but stopped after 12 min with zero classes finished (slow harness legs); the targeted run is the delta proof per the owner's rule. No device proof — owner's Poco M3 is the proof.
- **Follow-up (not built):** SAF folder fallback — needs a Settings folder picker (LOGS lane owns Settings screens) + a DocumentFile publish path; the engine writes internal + MediaStore, so the public location is writable without it. Revisit if a publish failure ever appears in the debug logs.
- **Side benefit:** `DownloadSummary.errorReason` closes the LOGS lane's honest gap ("engine error reason not in the log yet") — the debug logs can now read the reason from the summary.

**Owner's words (2026-12-01 07:40 PKT):** "Ek kam aur hai download engine kaam ni kr rha kuxh b download ni hota. App storage ki permission hi ni leti, ye b 1dm se dekho aur wohi logic use kro permission k liye."

### Observed
Nothing downloads at all in the Beta build. The app never asks for storage permission.

### Root cause — verified in code (parent, 2026-12-01)
- The app manifest declares NO storage permission at all (no `WRITE_EXTERNAL_STORAGE`, `READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`, or `MANAGE_EXTERNAL_STORAGE`). The only runtime permission requests in the app are camera (`OnboardingHost.kt`, `QrScanner.kt`).
- Whether the missing permission is the actual cause is NOT yet proven — the download path may fail silently elsewhere (engine start, file location, error surfacing). The DOWNLOAD lane diagnoses the full path first.
- Reference: Fulguris (`fulguris-core-architecture.md:556-557`) — Tiramisu+ needs no storage permission; older Android requests `READ/WRITE_EXTERNAL_STORAGE` via `PermissionsManager` before `doDownloadStart`. The 1DM research report has NO storage-permission notes; the lane checks 1DM's public FAQ/docs for its permission behavior.

### Fix plan (spec 017 §1, DOWNLOAD lane)
Diagnose the download path end to end; implement the 1DM/Fulguris permission logic (request at download time, API-level split, denial handling + settings deep-link, SAF folder fallback); make download failures visible (row error state + toast, never silent).

## Feature — Debug logs section in Settings (owner request, 2026-12-01 07:40 PKT)

**Status: FIXED-unverified (LOGS lane, 2026-12-01 07:59 PKT).** Settings → Debug logs is live: ring buffer (last 500 lines) + rotating log file (1 MB, current + 1 backup), levels V/D/I/W/E + tag filters + search, Copy + Save as .txt (MediaStore → Downloads, share fallback) + Clear, device/app header on export (version, versionCode, Android version/API, model, ABI), URLs sanitized before logging. Proof (verified from disk): `:app` 196 tests / 0 failures / 1 skipped (pre-existing); new tests NeoLogTest 10/10 + NeoStateLogTest 6/6. Honest gaps: the engine's error *reason* is not in the log (DownloadSummary carries no error field — a failure shows as WARN "Stopped"; the reason lives on engine.observe(id)); browser-error and permission-outcome lines are API-only (one call each, for the BROWSER/DOWNLOAD lanes); export holds the buffer (last 500 lines), not the whole file. Owner's phone verdict still pending.

Owner: "Aur iss beta build ma Settings ma debug logs section add kro, taa k error ma asani ho, copy, txt save ka option b dena, aur poori debugging issi ma ho, iss se tum ko madad mile gi."

A "Debug logs" section in Settings: in-memory ring buffer + rotating log file; log levels + tag filters; device + app info header; Copy button; Save as .txt; Clear. Engine/browser/network events wired into it, so a download failure shows up there. This is the single place for debugging — it exists so the next device bug comes back with logs attached.

## Beta.2 (1.0.0-beta.2) — browser home screen is not Chrome-like; owner rejects the interface

Reported by the owner on his Poco M3, 2026-12-01 ~09:59 PKT, from Beta 1.0.0-beta.2 (handed over 09:01 PKT, link sent 09:52 PKT).
Screenshots: `workspace/user/files/315746_0_th6q.jpg` (NeoDM browser home), `315749_1_m7vl.jpg` (Chrome tab switcher — TARGET), `315748_2_qp7y.jpg` (Chrome omnibox suggestions — TARGET), `315747_3_49ty.jpg` (Chrome new tab page — TARGET).

Status: OPEN.

**Owner's words (09:59 PKT):** "Ye kya bakwas interface krdiya hai, browser kaam ni kr rha sahi. Lighting browser ka fork hi add kr lete hain ese to ye tum se ni ho paye ga. Lekin layout chrome jesa hona chahiye." Then "Esa chahiye mujy" (the three Chrome screenshots). Then (10:01 PKT): "Fork phir lga len? Qk tumara to kaam kr hi ni rha. Btao."

### Observed (NeoDM home, screenshot 315746)
1. Top bar has TWO logos (small "n" in the pill + big "N") — duplicated branding.
2. Search field text truncated ("Search NeoDM or typ...").
3. "Page grabber" + "Incognito" as big pink pills — not Chrome-like, clutter.
4. Quick-links row cut off — 5th item ("S...") half-visible at the right edge.
5. Big "neoDM" wordmark in the middle — Chrome's NTP has a Google doodle + one search box, not a giant app wordmark.
6. No Chrome-style omnibox (the top pill is a logo/search pill, not an address bar showing the URL).
7. Owner reports the browser "kaam ni kr rha sahi" — the exact functional failure is not yet specified (no failed page-load screenshot; the home screen is what he shows). Open question: which action fails (search, opening a result, new-tab link)? Reproduce all three flows.

### Target (Chrome, his three screenshots — this is the spec)
- **New tab page (315747):** Home icon, profile avatar, tab count, overflow; Google doodle logo; ONE omnibox ("Search Google or type URL", G logo + Lens icon); "AI Mode" + "Incognito" pills; shortcuts row (favicon + name, truncated names); Discover feed below (loading spinner).
- **Omnibox suggestions (315748):** typing shows "Search Google or type URL" + "Text you copied" + history items with icons (clock / favicon) and a back-arrow to fill.
- **Tab switcher (315749):** "+" new tab, tab count, grid toggle, overflow; "Search your tabs"; "(7) inactive items" group; grid of tab cards with LIVE preview (the New tab card shows the actual Google NTP), title + close X.

### Decision — REVERSED (owner direction, 2026-12-01 10:04 PKT)
Owner stopped the spec 018 rebuild ("Kaam roko pehle decide krlen") and asked: "Flugris k ui ko modify kr skte hain?" Answer: **YES — Fulguris is open source (MPL-2.0/CPAL-1.0), its UI can be fully modified** (layouts, toolbar, tab UI, colours — full control). **Decision: FORK Fulguris** — Fulguris core (proven tabs/WebView/downloads) + Chrome-like UI built on top, matching the owner's three Chrome screenshots. Spec 019. Spec 018 (rebuild our UI, no fork) is CANCELLED. Honest cost: this is a bigger job than the UI rebuild alone — the Fulguris core must be integrated first (it is Activity/View-based; our app is Compose), then the Chrome UI is built on top. But the browser core will be proven, which removes the "kaam ni kr rha" risk.

## Beta.3 (1.0.0-beta.3) — address bar empty + target=_blank opens an empty tab

Reported by the owner on his Poco M3, 2026-12-01 ~13:23 PKT, from Beta 1.0.0-beta.3 (Fulguris fork; handed over 12:56 PKT, link sent 13:09 PKT).
Screenshots: `workspace/user/files/315811_1_x0sx.jpg` (loaded Vegamovies "Series" page — empty omnibox), `workspace/user/files/315812_2_dbmp.jpg` (NTP, for reference).

Status: FIXED-unverified (spec 020, FIX lane, 2026-12-01). Proof from JUnit XMLs on disk: `:fulguris-core` 40/40, `:feature-browser` 134/134, `:app` scoped 87/87 — 0 failures. Nothing is VERIFIED until the owner confirms it on his Poco M3 (Beta.4 build, T06, parent-run).

**Owner's words (13:23 PKT):** "Sb se pehle to uper link address bar ma show hi ni hota na hi edit hota hai. Dosra ye mene site open ki, View full site button dbaya to ye redirect ki bjaye empty tab khul gya hai, ye har site k liye ho rha hai. Chrome ma ya kisi aur browser ma esa to ni hota, fix kro iss ko." Then (13:24 PKT): "Address bar hai uper wala, tum ne bookmark button aur voic assistant sb usi ma add krdiya hai in ko settings ma rakho chrome jesa bnao."

### Bug 1 — Address bar (top pill) shows no URL and cannot be edited
On a loaded page the toolbar omnibox shows no URL text and no placeholder, and tapping it does not focus or open the keyboard (screenshot 315811: the pill holds lock + star + mic + reload, middle empty).

Root cause — parent diagnosis (2026-12-01, from `OmniboxBar.kt` + `BrowserScreen.kt`): the page-variant omnibox packs FOUR icons (lock, star, mic, reload) plus the `BasicTextField` into one pill; on the phone's width the icons consume the pill and the text field gets no room — no URL text, no placeholder, and the tap lands on the pill background instead of the field, so it never focuses. (The field itself reads `state.pageUrl` and re-syncs on navigation, so the data path is fine — the layout starves it.)

Owner's fix direction (13:24 PKT): the bookmark star and the voice assistant do NOT belong in the address bar — move them to settings/menu, and make the omnibox Chrome-like (lock + URL only, editable).

**Fix (spec 020, FIX lane, 2026-12-01):** page-variant omnibox = lock + URL only (`OmniboxBar.kt` — star/mic/reload removed from the pill); bookmark + voice search moved to the overflow menu (`Overlays.kt` — "Bookmark this page" state-aware row + "Voice search" row; reload stays in the menu). RED-first proof: `OmniboxLayoutTest` failed 2/3 before the fix (URL not displayed, field never focuses at 360dp), green 3/3 after (incl. the placeholder while a popup is pending). Also fixed in-lane: `BrowserToolbar` had its own `pageUrl`-only `isPage` and showed the HOME omnibox variant on a pending tab — the screen now passes its pending-aware `isPage` in.

### Bug 2 — target=_blank / window.open opens an EMPTY tab
Repro: open a site (Vegamovies), tap its "View Full Site" button — instead of redirecting, an empty tab opens. Happens on EVERY site; Chrome and other browsers load the destination in the new tab. The `onCreateWindow` → `ResultMessageInitializer` → `newTab` plumbing exists (`FulgurisBrowserHost.kt:862`, `TabInitializer.kt:120`) but the destination URL never lands in the new tab — the tab stays `about:blank`. The lane reproduces with a real `target=_blank` link first, finds where the transport/URL is dropped, and makes the new tab load the destination and switch to it (Chrome parity). Covers `window.open` too.

**Fix (spec 020, FIX lane, 2026-12-01):** the transport was sent during tab construction while the new tab's WebView had never been hosted — so the destination was dropped. Now the transport is DEFERRED: a `ResultMessageInitializer` tab skips `initializeContent` at construction (`WebPageTab.kt` — stored in `pendingTransportInitializer`), and the host delivers it exactly once when the view is hosted (`registerView` in `FulgurisBrowserHost.kt`). While pending, the tab shows its own page, not the NTP (`NeoState.pageTabPending` + the pending-aware page gate in `BrowserScreen.kt`); the pending state clears when the URL lands, the tab is left, or it closes. `about:blank` popups (no URL supplied) still open an empty tab — correct behaviour. NeoLog BROWSER lines ("Pop-up tab N opened — destination pending" / "destination loading" / "destination still pending") let the phone's debug logs prove the handoff. RED-first proof: the transport-timing test failed before the fix (transport sent at construction, received 1 vs expected 0); `FulgurisBrowserHandoffTest` is now 12/12 (was 9), incl. deliver-exactly-once + URL-lands and the blank-popup case.
