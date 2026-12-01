# Spec 016 — Beta browser fix (1DM model) + connection panel truthfulness

Owner's Beta bugs (Poco M3, 2026-12-01 06:56 PKT), recorded in
`specs/014-beta-fix-plan/logs/beta-device-bugs.md` (Bug 1 browser, Bug 2
connection panel). The browser fix follows the 1DM model from the research
report `specs/015-webview-browser/1dm-research.md` (1DM = Lightning Browser
fork, System WebView, one persistent screen). This spec is the fix plan; two
lanes implement it in parallel (see §8 for file ownership).

## §1 — Goal

The browser must feel like a real browser (Chrome / 1DM), not like an app
with a browser bolted on:

1. ONE persistent browser screen. Search and navigation happen in place, in
   the current tab; the omnibox stays mounted; nothing "switches to a
   different screen".
2. A link tap loads in the same tab. A `target=_blank` / popup link opens a
   new tab next to the parent AND the UI switches to it. No tap ever shows a
   blank page.
3. Tab management is visible and usable: a drawer listing tabs with title,
   favicon and preview; switch, close, new tab; tabs persist across launches.
4. Media download follows the 1DM journey: play media -> catch link ->
   in-browser notification -> pick file -> download editor -> Start -> the
   row appears in Downloads.
5. The Downloads connection panel shows the REAL active transport (Bug 2):
   on mobile data it shows the Mobile line active and Wi-Fi off — never the
   reverse.

Non-goals: a real dual-connection (multipath) engine (still a separate
post-Alpha feature — the Dual toggle stays the preference + mobile-data
permission, not a multipath switch); WebExtensions / PWA / password manager
(still not feasible on WebView, recorded in spec 015 §4, no fakes).

## §2 — The 1DM model (from `1dm-research.md`; do not re-research, build from this)

- **One activity, one screen.** The browser is a single screen hosting the
  toolbar/address bar and one WebView at a time. Search, navigation, tab
  open/switch all happen inside it. Address bar top (default) or bottom.
- **Address bar:** padlock (tap -> Site settings), URL/search field,
  Download button (toggleable), configurable shortcuts.
- **Tabs: left navigation drawer, not a grid.** Vertical list with live
  preview thumbnails (generated after page load, cached to disk), title +
  favicon. Search tabs, drag-and-drop reorder, multi-select, close with
  optional confirmation. Swipe on the address bar to switch tabs. Incognito
  is a separate set. Tabs frozen/restored across sessions (history, titles,
  URLs persisted); lazy tabs load on demand. No numeric tab-count badge and
  no "recently closed" list are part of 1DM's UI — the count lives in the
  drawer list.
- **Navigation:** plain link tap -> SAME tab (same WebView).
  `target=_blank` / popups -> NEW tab next to the parent tab
  (foreground/background per setting; optional ask-dialog). Long-press link
  -> context menu (open in new tab, Open link in download editor, Open in
  App, copy link, share). Long-press Back/Forward -> URL history stack.
- **Browser -> downloads (official FAQ, verbatim):** "Use the inbuilt
  browser to open streaming website. Play music/video, the app will catch
  the link and show a notification at the right corner of screen. Click on
  the notification and select the file to download." Entry points: capture
  notification (top-right corner), address-bar Download button, injected
  button on supported social posts, Captured links list. Capture is an
  active page-level feature ("Capture audio/video" toggle; OFF to log in /
  solve captcha, then ON). Resolution-aware: switch resolution in the
  player and 1DM captures that quality. Session sharing: the downloader
  sends the browser's cookies / referer / user-agent. Download editor
  dialog (name, folder, parts) -> Start -> row appears in Downloads.
  Website Grabber extracts all static files from a page.
- **Architecture:** System WebView (Chromium). One WebView per tab; only
  the selected tab's WebView is shown; inactive tabs pause / freeze.
  `shouldInterceptRequest` with ad-block; `onProgressChanged` (progress
  bar); `onReceivedIcon` (favicon); `onShowFileChooser` (file upload).
  ~48 MB on Play — a full WebView browser + download manager fits in that
  size.

## §3 — Single persistent browser screen (Bug 1a)

**Current (broken):** `BrowserScreen` (home: TopBar + logo + omnibox +
pills + shortcuts + feed) and `PageOverlay` (full-screen overlay with its
own toolbar: Home / Back / Forward / omnibox-lock / TabCount / Menu +
WebView) are two different composables. Searching sets `pageUrl` and the
home is replaced by the overlay — a hard switch between two screens.

**Target:** ONE browser screen. The toolbar/omnibox stays mounted at the
top; the content area below it swaps between:
- home content (logo, omnibox, Page grabber / Incognito pills, shortcuts,
  feed card) when no page is open, and
- the current tab's WebView when a page is open.

Searching navigates the CURRENT tab's WebView in place (`openOrLoadUrl`);
the address bar always shows the current tab's URL. No `PageOverlay` as a
separate screen — merge it into the browser screen (its toolbar becomes
THE toolbar; the home's TopBar and the page toolbar become one toolbar
whose buttons adapt: Home always present; Back/Forward enabled only when
the current tab can go back/forward; the omnibox is the same component in
both states, lock icon on a page, "n" mark on home).

Keep, unchanged in behaviour: `OmniboxBar` (editable in place, inline
suggestions, voice search), Bookmarks/History screens, FindBar, QR scanner,
shortcut editor, site info sheet, per-site permissions, search-engine
picker, pull-to-refresh, fullscreen video, JS dialogs, HTTP auth, file
upload, pop-ups, form resubmission. Do not rebuild from scratch; merge and
refine.

## §4 — Link taps + the new-tab handoff (Bug 1b)

**Current (broken):** `SystemWebViewEngine.onCreateWindow`
(`feature-browser/.../browser/SystemWebViewEngine.kt:906-924`) opens a new
tab with `BLANK_URL`, creates its WebView, wires the `WebViewTransport`,
and returns true — correct at the engine level. But there is NO
engine-to-host notification that a tab was created (the listener interface
has no `onTabAdded`), and the host's `onLocationChange` / `onPageFinished`
(`NeoBrowser.kt:107-127`) ignore events from any tab that is not
`currentTabId`. So a `target=_blank` link loads in the background while the
UI keeps showing the old tab — the tap appears to do nothing — and the
blank page in the owner's screenshot is the visible symptom of this broken
handoff. Supporting fragility: `NeoBrowserPage` resolves the tab with
`remember(url) { host.tabIdForUrl(url) ?: host.ensureCurrentTab(url) }`
and `tabIdForUrl` is an EXACT string match on the engine tab's recorded
URL, which lags during navigation/redirects; the AndroidView factory has a
bare-`WebView(context)` fallback (a blank WebView with no URL and no
client).

**Target:**
1. Plain link tap -> the same tab's WebView loads it (`shouldOverrideUrlLoading`
   already returns false for http/https — keep that; verify with a real link).
2. `target=_blank` / `window.open` (user gesture) -> new tab placed NEXT TO
   the parent tab AND the host switches to it: add an `onTabAdded(tabId)`
   method to the engine listener; the host sets `currentTabId` + `pageUrl`
   to the new tab, syncs the tab list, and shows the new tab's WebView.
   Unsolicited pop-ups stay blocked with the existing toast.
3. Long-press link -> context menu: open in new tab, download (opens the
   download editor for that link), copy link, share.
4. **Reproduce first** (the Bug 5 E1 approach): with a real same-tab link
   and a real `target=_blank` link, confirm the exact failure shape before
   fixing; prove both paths with a tap-through test after the fix.
5. Remove the bare-`WebView(context)` fallback: a tab without a WebView
   must load its URL (or the tab must not be shown) — a blank WebView is
   never an acceptable render.
6. `tabIdForUrl` must not depend on an exact URL string match during
   navigation: resolve by the current tab first, fall back to the URL match.

## §5 — Tab management, 1DM-style (Bug 1c)

**Current:** `TabSwitcher` (`Overlays.kt:171`, hosted at `NeoDmApp.kt:154`)
is real (grid of tab cards, search, grid/list toggle, recently closed,
close-all, duplicate), but its ONLY entries are the small tab-count badge
in the home TopBar and in the PageOverlay toolbar — a bare number in a
44dp box. The user never found it.

**Target:** a LEFT edge-swipe drawer (1DM/Lightning model) listing tabs
with title + favicon + preview thumbnail, plus: search tabs, drag-reorder,
close (with optional confirmation), new tab button, incognito badge. The
tab-count badge stays as a drawer entry too, but it is prominent and
labelled ("Tabs" with the count). Tabs persist across launches (the engine
already persists tab state — wire the drawer to the persisted list; do not
build a second store). Keep the existing recently-closed / close-all /
duplicate behaviours and surface them in the drawer. The Chrome grid
switcher is the alternative; the drawer is cheaper and is what 1DM itself
ships — build the drawer.

## §6 — Media download flow, 1DM-style (Bug 1, flow)

**Current:** a "Download media" floating button over the page + a feed
card on the home. The sniffer (`shouldInterceptRequest` -> `MediaSniffer`)
and the media panel already exist and are real.

**Target (1DM journey):** play media -> the sniffer catches the link -> an
in-browser notification appears at the TOP-RIGHT corner of the browser
screen (not a floating button over the page, not a feed card) -> tap it ->
pick the file/quality -> a download editor dialog (name, folder, parts) ->
Start -> the row appears in Downloads with progress/pause/resume. Keep the
address-bar Download button as a second entry point. Cookies / referer /
user-agent travel from the WebView session into the download request (the
engine already has real `CookieManager` cookies — use them). The feed card
on the home goes away once the notification exists (one flow, not two).

## §7 — Connection panel truthfulness, Phase A (Bug 2)

**Current (broken):** `NeoViewModel.kt:183` sets `mobileSpeed = 0f`
(hardcoded; the comment at lines 146-149 states "`mobileSpeed`: always 0"
— no per-transport byte reporting exists). `NeoState.mobileSpeed`
sums per-download mobile speed, all 0. `SpeedPanel`
(`DownloadsScreen.kt:94-98`) puts all real speed on the Wi-Fi line and
Mobile always reads 0/off. `NetworkDiagram(dual, animate)` animates the
Wi-Fi line whenever `animate` is true and the Mobile line only when `dual`
is true — no per-lane activity input. On a mobile-data-only phone the
panel claims Wi-Fi is active and Mobile is off — backwards.

**Target (Bug 2 Phase A, unchanged from the alpha.2 plan):**
- A1: reuse the Settings lane's `NetworkAvailability.kt` (allNetworks scan
  + default-network callback) — do not rebuild it.
- A2: expose `wifiAvailable`, `cellularAvailable`, `activeTransport` to
  `NeoViewModel` / `NeoState`.
- A3: attribute the real aggregate speed to the ACTIVE transport's line;
  the other line reads "off".
- A4: animate ONLY the lane in use, and only while a download is running.
- A5: `NetworkDiagram` gains per-lane activity inputs.
- The Dual rule (preference AND Wi-Fi AND cellular, switch disabled with
  the reason shown) stays exactly as the Settings lane built it. Speed
  0.0 with no downloads running is honest and stays.

## §8 — Lanes and file ownership (parallel; no conflicts)

Two lanes run in parallel. Neither uses SSH or the VPS; neither pushes to
GitHub. The parent does the VPS release build and the APK handover.

- **BROWSER lane** — §3, §4, §5, §6. Owns: `app/.../neo/NeoBrowser.kt`,
  `app/.../ui/screens/Overlays.kt`, `app/.../ui/screens/BrowserScreen.kt`,
  `app/.../ui/screens/OmniboxBar.kt`, `app/.../ui/screens/FindBar.kt`,
  `feature-browser/.../browser/SystemWebViewEngine.kt`,
  `feature-browser/.../browser/BrowserEngine.kt` (only if the interface
  needs a change for the new-tab handoff), `app/.../ui/NeoDmApp.kt`
  (browser hosting section only), `app/.../ui/model/NeoState.kt`
  (BROWSER fields only: pageUrl, tabs, tabsOpen, drawer state, capture
  notification state — NOT the speed fields), plus new files for the tab
  drawer, the capture notification, and the download editor dialog.
- **PANEL lane** — §7. Owns: `app/.../ui/screens/DownloadsScreen.kt`,
  `app/.../ui/screens/NetworkDiagram.kt`,
  `app/.../neo/NeoViewModel.kt` (speed mapping),
  `app/.../ui/model/NeoState.kt` (SPEED fields only: wifiSpeed,
  mobileSpeed, wifiAvailable, cellularAvailable, activeTransport — NOT
  the browser fields), `app/.../neo/NetworkAvailability.kt` (reuse;
  additive changes only, if the active-transport exposure needs them).
- Shared rule: `NeoState.kt` is edited by exact-text edits on disjoint
  regions only; if the two lanes' edits ever touch the same lines, the
  browser lane's edit wins and the panel lane re-applies after it.

Standing rules for both lanes (from the Beta fix plan): research first,
never guess; no fake data, no mock mode, no dead buttons; professional
English only in the app; Android-only; fix ALL errors in one batch; keep
proven fixes; one agent through to green + proof; delta testing only;
local compile green + relevant tests before reporting; final report AS the
response.

## §9 — Proof

- Browser lane: `:feature-browser:testDebugUnitTest` green (must stay
  134/134 or better) + `:app:testDebugUnitTest` green (must stay 137/137
  or better, 1 skipped R8 leg) + `:app:compileDebugKotlin` green. New
  tests: new-tab handoff (engine creates a tab -> host switches to it and
  the URL loads), same-tab link tap, tab drawer (open / switch / close /
  persist), capture notification (media observed -> notification shown;
  tap -> editor -> start enqueues a download). No live device/emulator tap
  test exists in this environment — the owner's Poco M3 is the proof for
  the rendered browser.
- Panel lane: `:app:testDebugUnitTest` green + `:app:compileDebugKotlin`
  green. New tests: transport attribution (Wi-Fi only -> Wi-Fi line
  active, Mobile off; cellular only -> Mobile line active, Wi-Fi off;
  both available -> Dual rule applies; idle -> 0.0 both, no animation).

## §10 — Honest gaps (do not fake these)

- The rendered browser cannot be proven in this VM (no device/emulator);
  compile + unit tests + the owner's phone are the proof.
- The real dual-connection (multipath) engine is still a separate
  post-Alpha feature; the Dual toggle remains the preference + mobile-data
  permission.
- MCP browser tools still refuse "browser not ready" (engine not wired to
  the MCP graph) — not this spec.
- `browser.db` history/bookmarks are still never written by production
  code; the app's own DataStore stores remain the source.
