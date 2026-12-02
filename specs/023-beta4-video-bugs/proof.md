# Spec 023 — Beta.4 video bugs: proof

Date: 2026-12-02. Source: owner's Beta.4 phone video (Pixeldrain https://pixeldrain.com/u/6Z5mJ2HY, 161 s, Poco M3 4G), watched frame-by-frame (32 frames, `~/workspace/video-frames/f_001.jpg … f_032.jpg`).

Status: **all fixable bugs fixed and regression-tested green. Nothing is VERIFIED until the owner confirms on his phone** — the device-only gaps are listed at the end.

## B-01 (P0, CORE) — Downloads never start — FIXED

**Root cause (device-path bug, not the engine):** the warn-before-data gate. `warnBeforeData` defaults ON and the owner is on 4G, so every browser capture parked in `NeoState.pendingWarnCapture` — but the "Use mobile data?" dialog in `NeoDmApp` only watched `pendingWarnUrl` (the `+` Add-sheet flow). A parked browser capture had no dialog, no toast, no row, no error: Start → permission dialog → silent nothing. Twice in the video (init_480p.mp4, init_1080p.mp4), plus the movies4u "Download Now" tap.

Verified NOT the cause: the roaming gate is fail-open (`resolveRoaming` returns only positively-reported roaming); the permission gate re-enters correctly (`NeoDmApp` launcher → `onStoragePermissionResult` → `startCapture`); the engine wiring (`NeoViewModel.startCapture` → `downloadCommands.add` → list flow → `updateDownloads`) is intact.

**Fix:**
- `app/src/main/java/com/neodm/ui/model/NeoState.kt:2300` — `warnDialogPending` derived property (`pendingWarnUrl != null || pendingWarnCapture != null`).
- `app/src/main/java/com/neodm/ui/NeoDmApp.kt:330` — the dialog trigger now watches `state.warnDialogPending` instead of only `pendingWarnUrl`. `confirmWarnDownload`/`cancelWarnDownload` already handled both pendings, so no other change was needed.

**Regression tests:** `NeoStateDownloadEditorTest` — warn dialog pending for a parked browser capture, for a parked Add-sheet URL, cleared by confirm and by cancel, not pending with nothing parked.

## B-02 (P1) — SSL error strands a blank tab — FIXED

**Root cause:** a `target=_blank` ad redirect opens a tab whose URL never commits (the SSL error aborts the load). `WebPageTab.url` stays blank, `pageTabPending` stays true, and "Back to safety" (`handler.cancel()`) left a white tab with an empty omnibox. Two more defects in the same flow: the interstitial message named the PREVIOUS page's domain (`currentDomain` = movies4u.vet) while its title named the error host (rushloiters.qpon).

**Fix:**
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/FulgurisHost.kt:209` — `showSslErrorDialog` gains a `url` parameter.
- `WebPageClient.onReceivedSslError` builds the message from the error URL's host and passes the full attempted URL through; `NeoState.showSslError` keeps that URL in the omnibox while the tab has none.
- `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt:1657` — `answerSslError(false)` closes a stranded tab (`isStrandedSslTab`, line 2004: blank/about:blank URL + no back history) — back to the opener tab, or a fresh home tab when it was the only tab (`deleteTab` → `showNoTabs`). `closeCurrentTabIfEmpty`, line 658.
- Test fake updated: `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/download/FulgurisDownloadListenerTest.kt:233`.

**Regression tests:** `FulgurisBrowserHandoffTest` — SSL back-to-safety on a blank popup closes it and returns to the parent (URL kept visible while the interstitial is up); `NeoStateDownloadEditorTest` — SSL error keeps the attempted URL on a blank tab, keeps the current URL on a loaded tab; `SslStrandTest` — blank/null/about:blank without history is stranded, committed URL or back history is not.

## B-03 (P1) — video player black on play.niazil — CHROME-PARITY GAP FIXED + DIAGNOSIS ADDED

**No deterministic code cause found.** Verified NOT the cause: WebView settings (JS on, DOM storage on, `mediaPlaybackRequiresUserGesture = false`, mixed-content compat, hardware layer), the ad-blocker (59-line curated list, no video CDN), the sniffer (`onPageResource` only observes, never answers), fullscreen handling (`onShowCustomView` exists).

**Real gap found and fixed:** `SiteSettings.thirdPartyCookies` defaulted OFF — Chrome allows third-party cookies by default in normal tabs. Cross-origin embedded players (the niazitv iframe player) can fail without them.
- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserChrome.kt:53` — default `true`. Incognito still blocks (call sites in `WebPageClient`/`WebPageTab` pass `false` for incognito tabs). A per-site toggle can still turn them off.

**Diagnostic added:** the System WebView version is now in the Debug-log export header — `app/src/main/java/com/dreamsofts/neodm/logging/NeoLog.kt:65,177` (`DeviceInfo.webViewVersion`, `formatHeader` emits `WebView: <version>`) wired in `app/src/main/java/com/neodm/ui/screens/DebugLogsScreen.kt:78,82` via `WebViewCompat.getCurrentWebViewPackage`.

**Regression tests:** `SiteSettingsDefaultsTest` — third-party cookies default ON, still turn-off-able per site; `NeoLogTest` — header carries the WebView line when known, omits it when unknown.

## B-04 (P1) — browser tabs crash — FIXED (Chrome "Aw, Snap!" pattern)

**Root cause:** a renderer crash was a toast that vanished in 2 s plus a silent auto-reload; when the restore left a blank page the user saw a silent blank tab with no explanation and no recovery. Also `WebPageTab.reload()` is a no-op on a frozen (destroyed-WebView) tab, so a plain reload could never recover it.

**Fix:**
- `app/src/main/java/com/neodm/ui/model/NeoState.kt:2682` — `tabCrashed` state + `showTabCrashed` / `clearTabCrashed` / `reloadCrashedTab` (lines 2686–2702).
- `app/src/main/java/com/neodm/ui/screens/BrowserScreen.kt:767` — `CrashedTabCard` ("Aw, Snap!", crashed URL when known, Reload button), rendered at line 141 in the same slot as `PageErrorCard`.
- `FulgurisBrowserHost.onRenderProcessGone` sets the crash state for the current tab only and does NOT auto-reload; background crashes keep the spec 022 L2 behaviour (sync only, visible as suspended in the switcher). `reloadCurrent` now re-selects a frozen tab (`tabsManager.tabChanged`) instead of no-op reloading it. The card clears on navigation commit and on tab switch.

**Regression tests:** `FulgurisBrowserHandoffTest` — current-tab crash shows the crash state with the tab URL, background-tab crash shows none and does not switch tabs; `NeoStateDownloadEditorTest` — crash state shows, reload clears it and calls the bridge reload, empty URL still shows.

## B-05 (P2) — no search suggestions — DECISION: default ON (Chrome parity) — FIXED

**Decision (owner standing rule — decide myself; Chrome parity):** suggestions ON by default; the Settings toggle ("Search suggestions") still turns them off. Privacy cost (keystrokes leave the device while on) is Chrome's own default too. The sync write-back in `NeoSettingsSync` is load-guarded, so no stored `false` exists on a phone where the user never toggled it — the new default reaches the owner's phone.

**Fix (three places, so all agree):**
- `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt:728` — DataStore default `?: false` → `?: true`.
- `feature-browser/src/main/java/com/dreamsofts/neodm/browser/BrowserSettings.kt:34` — snapshot default `true`.
- `app/src/main/java/com/neodm/ui/model/NeoState.kt:626` — in-memory default `mutableStateOf(true)`.

**Regression tests:** `DataModuleTest` — default true + round-trip set false/true; `SiteSettingsDefaultsTest` — snapshot default true; `NeoStateDownloadEditorTest` — `NeoState().searchSuggestEnabled` true by default.

## B-06 (P2) — NTP shortcut icons pale pink while loading — FIXED

**Root cause:** the while-loading fallback in `BrowserScreen.kt` `ShortcutRow` used `Neo.colors.tone` (`0xFFF8E3DA`, pale peach) + `pri` orange letter — the washed-out state in frame f_013.

**Fix:** `app/src/main/java/com/neodm/ui/screens/BrowserScreen.kt:449,459` — fallback circle background → `Neo.colors.panel` (ink), letter → `Neo.colors.onPanel` (cream); a deliberate ink letter-tile in both themes. The "Add" tile is unchanged (permanent affordance, not a loading state).

**Regression tests:** `ShortcutFallbackColorsTest` — `panel` is dark ink (luminance < 0.2) and `onPanel` light (luminance > 0.7) in both themes; light `tone` stays pale so a swap back is detectable; light tokens are exactly ink `0xFF15110F` / cream `0xFFF5F1EA`. A pixel test was attempted first and dropped: `captureToImage` cannot get a draw pass under Robolectric here (the window never draws within the 2 s capture timeout, even after `waitForIdle`), so the tile colour is pinned at the token level and the actual rendering is a device-visual check for the owner.

## B-07 (C-01) — "G" logo still bold text — STILL BLOCKED, no code

Still blocked on the official Google "G" asset (owner to supply, or retry later). Do NOT hand-draw it. Fix only when the asset arrives (vector drawable, replace "G" text in `OmniboxBar.kt` home variant, update the NTP test's "G" count assertion, currently 2).

## Test results (all parsed from JUnit XML with ElementTree, 0 failures)

Environment note: the CI-fix-22 lane's Gradle daemon (PID 3664) held the Gradle journal lock during this lane. My first run spawned a second daemon and failed on the lock; I killed only my own stray daemon (PID 30925, exact PID) and reused the CI-22 daemon with its exact JVM args (`-Xmx2048m -Djava.io.tmpdir=/home/hatch/workspace/tmp`, `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true -Djava.io.tmpdir=/home/hatch/workspace/tmp`) — all runs below then succeeded.

| Run (log) | Class | Tests | Failures |
|---|---|---|---|
| `~/workspace/spec023-fb.log` | `feature-browser` `SiteSettingsDefaultsTest` | 4 | 0 |
| `~/workspace/spec023-coredata.log` | `core-data` `DataModuleTest` | 6 | 0 |
| `~/workspace/spec023-fulguris.log` | `:fulguris-core` full suite | 54 | 0 |
| `~/workspace/spec023-app2.log` | `:app` `NeoStateDownloadEditorTest` | 22 | 0 |
| `~/workspace/spec023-app2.log` | `:app` `NeoLogTest` | 12 | 0 |
| `~/workspace/spec023-app2.log` | `:app` `SslStrandTest` | 3 | 0 |
| `~/workspace/spec023-app5.log` | `:app` `FulgurisBrowserHandoffTest` | 32 | 0 |
| `~/workspace/spec023-app5.log` | `:app` `BrowserChromeUiTest` | 19 | 0 |
| `~/workspace/spec023-app5.log` | `:app` `ShortcutFallbackColorsTest` | 4 | 0 |
| **Total** | | **156** | **0** |

All runs used `--no-build-cache` with `cleanTestDebugUnitTest` (for `:app`) so the counts are fresh, not from-cache. Two test-side failures were found and fixed during verification (a swallowed `@Test` header from an edit, and a trailing-slash URL expectation in the crash test) — no production code was changed to make tests pass, and no assertion was weakened. The `BrowserChromeUiTest` count went 20 → 19 because the pixel test was dropped (harness limitation, see B-06) and replaced by the 4-test `ShortcutFallbackColorsTest`.

Not run (per the delta-testing rule): the full `:app` suite (OOMs on this VM) and any CI engine suites — no engine code was touched.

## Device-only gaps (owner must verify on his phone)

- **B-01 end-to-end:** Start on init_480p.mp4 / init_1080p.mp4 on 4G → the "Use mobile data?" dialog must appear, and after tapping it the row must appear in Downloads and the file must actually download.
- **B-03:** whether the niazitv player now plays. If still black, send a Settings → Debug logs export — it now carries the System WebView version — plus the device's System WebView version from the Play Store. The player may fail for site/device reasons (old System WebView without working MSE, stream-host requirements) that no code change here can prove.
- **B-02 / B-04:** real-device behaviour of the SSL interstitial (tab closes back to the opener) and of a renderer crash (the "Aw, Snap!" card with Reload).
- **B-05 / B-06:** suggestions appear while typing; shortcut tiles are ink while favicons load.
- **B-07 / C-01:** still blocked on the official G asset — owner supplies it, or retry later.
