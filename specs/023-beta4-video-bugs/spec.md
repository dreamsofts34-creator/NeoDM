# Spec 023 — Beta.4 device bugs (owner video, 2026-12-02 11:15–11:17 PKT)

Source: owner screen recording, 161 s, 720x1280, Poco M3 (4G mobile data).
Video: ~/workspace/beta4-bugs-video.mp4 (Pixeldrain 6Z5mJ2HY, 66 MB).
Frames: ~/workspace/video-frames/f_001.jpg … f_032.jpg (1 per 5 s).

Owner verdict: "kuch b kaam ni kr rha" — nothing works; "Download to hota hi ni kuch b" — no download happens at all; "Ye crash b hota hai browser tabs ma" — browser tabs crash too; "chrome jesa stable kaam ni kr rha" — not as stable as Chrome.

## Bug list (from frames)

### B-01 (P0, CORE): Downloads never start — Start tapped, Downloads stays empty
- Flow: play.niazil video page → media sniffer pill → "Media on this page" sheet → Download on init_480p.mp4 (f_021) → Download dialog (f_023: Name/Folder Video/Parts Auto, Start) → permission dialog (f_024) → Downloads screen (f_025, f_026): "Nothing here yet." STILL EMPTY.
- Repeated with init_1080p.mp4 (f_031 dialog → f_032 Downloads STILL EMPTY).
- Also: movies4u "Download Now" (f_008) never produced a download either (f_012 Downloads empty).
- The download is confirmed in the dialog but never enqueued/shown. Diagnose the full path: media-sheet Download → dialog Start → permission → engine.enqueue → UI row. Check: permission gate (does DON'T ALLOW silently drop it? does ALLOW still not enqueue?), network-policy gates on mobile data (roaming gate was fixed fail-open in spec 017 — verify it is actually open on this build; check for any other gate: Wi-Fi-only default, mobile-data policy), the browser→engine hand-off (does Start actually call enqueue?), and whether the row is inserted but the UI doesn't observe it. Use Settings → Debug logs on device if the owner provides them; otherwise reproduce from code + the exact URLs in the video (play.niazitv.pk, init_480p.mp4/init_1080p.mp4).
- NOTE: the engine passes 1466 tests on CI. This is a device-path bug, not an engine-algorithm bug. Do NOT rewrite the engine. Find the broken link in the device path.

### B-02 (P1): movies4u "Download Now" opens ad redirect in a new tab → SSL error → blank tab
- f_008 → f_009: tapping Download Now opened a NEW tab (count 1→2) to rushloiters.qpon with "Your connection is not private" NET::ERR_CERT_AUTHORITY_INVALID. SSL page shows "SSL error on movies4u.vet: The certificate authority is not trusted." + "Proceed anyway (unsafe)".
- f_010: the new tab is BLANK white — omnibox shows warning triangle + "Search or type a URL" (no URL). The tab lost the page entirely.
- Expected (Chrome): the redirect is handled; the tab doesn't end up blank; the user isn't stranded. Fix: the new-tab/redirect handling must not leave a blank tab; the SSL interstitial must keep the URL visible; if the redirect is an ad, it should not hijack the download flow.

### B-03 (P1): Video player black/empty on play.niazil
- f_028: the video player area is a black box — no video, no poster, no controls. The page loaded (Source 1/2, Embed Code, Download button visible) but the player never renders.
- f_018: player showed 0:00–0:00; f_019: MAKKITV.COM logo placeholder. The video never plays.
- Investigate: is this an MSE/blob player the System WebView can't render, a missing WebView setting, or the player failing to load? Chrome plays these. Fix or clearly surface the failure.

### B-04 (P1): Browser tabs crash (owner-reported)
- Owner: "Ye crash b hota hai browser tabs ma." No crash dialog is visible in the 32 frames, but f_010's blank tab (after the SSL page) may be a renderer crash (the tab lost its page). Investigate: tab renderer crash handling — does a dead renderer leave a blank tab with no URL and no recovery? Chrome shows "Aw, Snap!" with reload. The browser must surface a crash + offer reload, never a silent blank tab.

### B-05 (P2): Search suggestions don't appear when typing
- f_004: typing "movi" shows only "Text you copied" (clipboard) — NO Google search suggestions. f_015: same.
- Root: the search-suggest flag defaults OFF (spec 022 S-3 wired it, default OFF for privacy). Chrome shows suggestions by default. The user expects them.
- Fix: decide the best default per the owner's standing rule (he wants Chrome parity — suggestions should appear). If the flag stays OFF by default, the toggle must be discoverable; if it goes ON by default, the Settings toggle must still let him turn it off. Record the decision.

### B-06 (P2): NTP shortcut icons pale/loading
- f_013: shortcut icons (W, A, G, F) render as pale pink placeholder letters before favicons load; f_014: coloured once loaded. The pale state looks unfinished.
- Fix: a proper loading placeholder (neutral, not pale-pink) or render favicons faster; never show the washed-out state.

### B-07 (P2, KNOWN-BLOCKED): "G" logo still bold text (C-01)
- f_003, f_013, f_015, f_027: the NTP omnibox still shows bold text "G", not the real Google "G" logo. C-01 is BLOCKED on the official asset (owner to supply). Do NOT hand-draw it. Carry the blocker; fix only when the asset arrives.

## Out of scope (do NOT build)
- Ketch/Fetch ready-made engine swap (owner chose fix-first on 2026-12-02 11:39 PKT; Ketch evaluation deferred, not dropped).
- Torrent (deferred by owner until after Alpha).
- The 8 spec 022 deferred rows (D2, D4, D5, L1, L3, O1, P-2, P-3).

## Fixes (spec 023 lane, 2026-12-02)

### B-01 (P0) — root cause: the warn-before-data dialog never watched browser captures
- `NeoState.startCapture` parks a mobile-data browser capture in `pendingWarnCapture` (warn defaults ON, owner on 4G) — but `NeoDmApp` showed the "Use mobile data?" dialog ONLY for `pendingWarnUrl` (the `+` Add-sheet flow). The capture hold had no dialog, no toast, no row, no error: Start → permission → silent nothing. Roaming gate verified fail-open (`resolveRoaming` returns only positive evidence); permission gate re-enters correctly; engine wiring (`NeoViewModel.startCapture` → `downloadCommands.add` → list flow → `updateDownloads`) verified intact.
- Fix: `NeoState.warnDialogPending` (`pendingWarnUrl != null || pendingWarnCapture != null`); the dialog in `NeoDmApp` watches it. `confirmWarnDownload`/`cancelWarnDownload` already handled both.
- Regression: `NeoStateDownloadEditorTest` — warn dialog pending for a parked browser capture + parked Add-sheet URL.

### B-02 (P1) — root cause: "Back to safety" stranded a URL-less new tab
- A `target=_blank` ad redirect opens a tab whose URL never commits (SSL error aborts the load); `WebPageTab.url` stays blank, `pageTabPending` stays true, and `handler.cancel()` leaves a white tab with an empty omnibox. Two more defects in the same flow: the interstitial message named the PREVIOUS page's domain (`currentDomain` = movies4u.vet) while its title named the error host (rushloiters.qpon).
- Fix: (1) `WebPageClient.onReceivedSslError` builds the message from the error URL's host and passes the full attempted URL through (`FulgurisHost.showSslErrorDialog` gains `url`); `NeoState.showSslError` keeps that URL in the omnibox while the tab has none. (2) `FulgurisBrowserHost.answerSslError(false)` closes a stranded tab (`isStrandedSslTab`: blank/about:blank URL + no back history) — back to the opener tab, or a fresh home tab when it was the only tab (`deleteTab` → `showNoTabs`).
- Regression: `FulgurisBrowserHandoffTest` — SSL back-to-safety on a blank popup closes it and returns to the parent; `NeoStateDownloadEditorTest` — SSL error keeps the attempted URL on a blank tab; `isStrandedSslTab` unit tests.

### B-03 (P1) — video player black: no deterministic code cause found; Chrome-parity gap fixed + diagnosability added
- Verified NOT the cause: WebView settings (JS on, DOM storage on, `mediaPlaybackRequiresUserGesture=false`, mixed-content compat, hardware layer), the ad-blocker (59-line curated list, no video CDN), the sniffer (`onPageResource` only observes, never answers), fullscreen handling (`onShowCustomView` exists).
- Real Chrome-parity gap found: `SiteSettings.thirdPartyCookies` defaulted OFF — Chrome allows third-party cookies by default in normal tabs. Cross-origin embedded players (the niazitv iframe player) can fail without them. Fix: default ON; incognito still blocks (call sites in `WebPageClient`/`WebPageTab` pass false for incognito tabs). A per-site toggle can still turn them off.
- Remaining device-only gap: the specific player may still fail for site/device reasons (old System WebView without working MSE, stream host requirements). Added the System WebView version to the Debug-log export header (`NeoLog.DeviceInfo.webViewVersion`, wired in `DebugLogsScreen`) so the owner can confirm his WebView build. B-01's fix also unblocks the working path: the direct mp4s from the media sheet now actually download.
- Regression: `SiteSettings` default test (feature-browser); `NeoLogTest` — header carries the WebView line when present.

### B-04 (P1) — root cause: a renderer crash was a vanishing toast + silent auto-reload
- `onRenderProcessGone` toasted "The page crashed" (gone in 2 s) and auto-re-selected the tab; when the restore left a blank page the user saw a silent blank tab with no explanation and no recovery. Also `WebPageTab.reload()` is a no-op on a frozen (destroyed-WebView) tab, so a plain reload could never recover it.
- Fix: Chrome's "Aw, Snap!" — `NeoState.tabCrashed` + `CrashedTabCard` (persistent, with Reload); the host sets it for the current tab only (background crashes keep the spec 022 L2 behaviour: sync only, visible as suspended in the switcher). Reload clears the state and goes through `reloadCurrent`, which now re-selects a frozen tab (`tabsManager.tabChanged`) instead of no-op reloading it. The card clears on navigation commit (`onPageStarted`/`onTabChangedUrl`) and on tab switch.
- Regression: `FulgurisBrowserHandoffTest` — current-tab crash shows the crash state, background crash shows none; `NeoStateDownloadEditorTest` — reload clears the crash state and calls the bridge reload.

### B-05 (P2) — decision: search suggestions default ON (Chrome parity)
- Owner wants Chrome parity; Chrome shows suggestions by default. The privacy cost (keystrokes leave the device) is Chrome's own default too, and the Settings toggle ("Search suggestions") still turns it off. The write-back in `NeoSettingsSync` is load-guarded, so no stored `false` exists on a phone where the user never toggled it — the new default reaches the owner's phone.
- Fix: default `true` in `EngineSettings` (DataStore), `BrowserSettingsSnapshot`, and `NeoState` (pre-sync initial state).
- Regression: `DataModuleTest` defaults test; `NeoState` default assertion.

### B-06 (P2) — root cause: the loading fallback used the pale-peach `tone` token
- The shortcut fallback circle was `Neo.colors.tone` (`0xFFF8E3DA`, pale peach) with a `pri` orange letter — washed-out while favicons loaded.
- Fix: fallback is now a deliberate ink tile (`panel` bg + `onPanel` letter) in both themes.
- Regression: `BrowserChromeUiTest` — NTP shortcut fallback tiles render the ink tile while favicons are absent.

### B-07 (C-01) — still BLOCKED on the official Google "G" asset
- No change. Do NOT hand-draw it. Carried: owner supplies the asset, or retry later.

## Verification
- Scoped tests only (no full :app suite — OOM rule). Every fix gets a regression test.
- The CORE bug (B-01) must be proven by code path + a test that reproduces the exact failure (dialog Start → row appears). Device proof is the owner's phone verdict — nothing is VERIFIED until he confirms on his phone.
- No push, no SSH/VPS (parent handles push + Beta.5 build).
