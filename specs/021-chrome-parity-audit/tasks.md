# Spec 021 — Chrome-parity audit: fix tasks

Audit only — nothing here is built yet. Do NOT tick a task until its fix is in the tree AND its regression test is green. Fix in wave order (P0 first). Spec 020's lane owns the omnibox layout (Bug 1) and the `target=_blank` empty-tab fix (Bug 2) — do not touch those files for this spec.

## Wave 1 — P0: blocks use / privacy (fix first)

- [x] A-01 — System Back navigates WebView history: in `NeoDmApp.kt` BackHandler, call `state.goBack()` when the current tab `canGoBack()` before falling through to `pageUrl = null`; record the NTP-Back decision (Downloads tab vs exit app) explicitly
- [x] A-02 — Incognito history leak: gate `onPageFinished` (`FulgurisBrowserHost.kt:581`) and `updateHistory` (`:621`) on `tab.isIncognito`; add regression test (incognito visit leaves no entry in `history`/`visitedPages`); also stop recording incognito downloads in download history
- [x] A-03 — Text selection dead: in `WebPageTab.kt` long-press path, do not `cancelLongPress()` for plain-text hit types — let the WebView select text + show the floating toolbar; re-run the cursor context-menu regression test (`test_cursor_context_menu_repeated_long_press_touch_stays_clean`); verify on phone
- [x] A-04 — Desktop site reloads the page: after `setDesktopSite` (`FulgurisBrowserHost.kt:1031`) sets `desktopMode`, reload the tab; same for the per-site desktop switch (`:272-283`); regression test (toggle → reload issued with desktop UA)
- [x] A-05 — HTTP 404/500 renders the site's own page: stop calling `onPageError` from `onReceivedHttpError` (`WebPageClient.kt:874`); keep the error card only for transport/DNS failures; regression tests (404 body visible, no `pageError`; dead host → card appears)

## Wave 2 — P1: wrong vs Chrome

- [x] A-06 — Clear browsing data dialog: time-range dropdown + per-category checkboxes + confirm; wire history (incl. `HistoryStore` + `visitedPages`), cookies, cache separately; no silent wipe
- [x] A-07 — SSL interstitial: replace the dialog with a full-page interstitial (heading + site + `NET::ERR_` code + Advanced → Proceed once); remove "Remember my choice" entirely
- [x] A-08 — Incognito indicator: dark incognito NTP ("You've gone Incognito" + explanation); incognito icon in the toolbar while an incognito tab is current; badge incognito cards in the switcher
- [x] A-09 — Tab groups UI: `combinedClickable` on switcher cards (tap = switch, long-press = tab menu: Duplicate / Move to group / Close via `GroupPicker.kt`); render groups in the switcher; wire `moveTab` or delete it
- [x] A-10 — File chooser honours `accept` + `multiple`: plumb `fileChooserParams` through the host into `NeoState.onFileChooserRequest`; `MainActivity` launches the single picker with real accept types when `multiple == false`
- [x] A-11 — Menu "Desktop site" shows a checked state bound to `state.desktopSite`; audit the other menu toggle rows for the same omission
- [x] A-12 — Remove the duplicate "Downloads" row from the overflow menu (`Overlays.kt`)
- [x] A-13 — Error card maps codes: friendly message + canonical `ERR_` code + Details (raw description); keep Retry
- [x] A-14 — JS dialogs: route `onJsAlert`/`Confirm`/`Prompt`/`BeforeUnload` through the host to the themed `BrowserJsDialog`, OR delete the dead `BrowserJsDialog`/`showJsDialog`/`answerJs*` code — do not leave both
- [x] A-15 — Close-all tabs UI: "Close all tabs" in the switcher menu (+ "Close all Incognito tabs" when any incognito tab is open), wired to the existing `closeAllTabs`
- [x] A-16 — Per-site text size applies live: set the current tab's `webView.settings.textZoom` immediately on change, no reload
- [x] A-17 — Blob downloads stream in chunks (no whole-file base64 decode in RAM) + live progress UI fed by `onBlobDownloadProgress`; size guard with a user-visible message instead of an OOM; verify with a ≥200 MB blob
- [x] A-18 — Tab-close Undo: "Tab closed" snackbar with Undo (calls `restoreClosedTab`); keep Recently closed as the long-lived path

## Wave 3 — P2: missing features

- [x] B-01 — History: search field (title/URL) + grouping by day; raise the persisted cap above 100 (e.g. 1000 / 90 days) while keeping the omnibox working set small
- [x] B-02 — Bookmarks: rename + edit URL; folders (create, move into, list by folder)
- [x] B-03 — Recently closed full list (all 25) from History or the switcher, with per-entry restore
- [x] B-04 — "Default browser" row in Settings (system role/default-apps picker; shows current default state)
- [x] B-05 — Global site-permissions list in Settings (sites with stored grants, per-site revoke/reset)
- [x] B-06 — Missing Settings → Browser rows, each wired (no dead toggles): Homepage, Data saver, DNT, GPC, Safe Browsing, global text scaling
- [x] B-07 — Long-press menu additions: "Copy link text", "Search image with Google Lens", "Open link in new tab in group"
- [x] B-08 — Add to home screen: use the tab's favicon (fall back to launcher icon only when absent); editable shortcut name prefilled with the page title
- [x] B-09 — Blocked pop-up infobar/snackbar: "Pop-up blocked" with "Show" (once) and "Always allow for this site"
- [x] B-10 — Per-engine network suggestions (DDG / Bing / Brave / Ecosia endpoints) behind the same suggest call, or document the limitation in the engine picker
- [x] B-11 — In-browser download progress (download bubble or progress notification) fed by blob progress + engine progress; tap opens Downloads
- [x] B-12 — Duplicate tab copies back/forward history (with A-09's tab menu as its UI entry point)
- [x] B-13 — Ad-block toggle applies live: re-apply to the current tab + reload; regression test
- [x] B-14 — Tab count badge caps at "99", shows ":D" at 100+

## Wave 4 — P3: polish

- [ ] C-01 — NTP omnibox uses the multicolour Google "G" logo asset (engine = Google)
- [x] C-02 — Pull-to-refresh: owner decision — keep as a NeoDM feature (scoped so it does not swallow pages' own pull-to-refresh; decouple `isRefreshing` from page-load progress) or drop to match Chrome
- [x] C-03 — NTP shortcuts row: verify no half-visible item at rest on the phone; fix scrolling/snapping if needed

## Verify on device (Poco M3 — the phone is the only proof)

- [ ] V-01 — Omnibox dropdown closes when the page is tapped (hand to the spec 020 lane — they own the omnibox)
- [ ] V-02 — Shortcuts row scrolls cleanly (see C-03)
- [ ] V-03 — Clipboard row ("Text you copied") appears when the clipboard holds text and fills the field on tap
- [ ] V-04 — Toolbar lock icon shows secure vs "Not secure" correctly on HTTPS vs HTTP pages

## Done when

- [x] All Wave 1 + Wave 2 tasks ticked with regression tests green (delta tests only — unchanged surfaces are not re-run) — verified 2026-12-01 16:02 PKT: :app scoped 116/116, :fulguris-core 20/20, :feature-browser 134/134, 0 failures
- [ ] Beta.4 build on VPS (parent-run) with the owner's phone verdict on the P0 items
