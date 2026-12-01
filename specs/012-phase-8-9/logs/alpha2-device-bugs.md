# NeoDM Alpha.2 — Device Bug List + Fix Plan

Owner testing on Poco M3 (alpha.2, 1.0.0-alpha.2, dev-signed). Bugs are
noted here as they arrive, researched to root cause, and given a fix
plan. Nothing is marked fixed until the owner confirms it on his phone.

Status key: OPEN = noted, root-caused, fix planned · IN PROGRESS =
fix being built · FIXED (unverified) = built, waiting on owner phone
verdict · VERIFIED = owner confirmed fixed on device.

---

## Bug 1 — Onboarding screen: dark bar covers the headline; screen looks unfinished

- **Reported:** 2026-11-30 14:22 PKT, screenshot `315572_0_xfjv.jpg`
  (WELCOME step).
- **Owner words:** "Ye screen fix kro, abi to. Kisi kaam ki ni
  professional bnao" (fix this screen right now, it is useless, make
  it professional).
- **Observed:** a dark bar with "NeoDM" in white sits at the top of
  every screen; on onboarding it covers the "Welcome to NeoDM"
  headline completely and clips the top of the first body line
  ("NeoDM downloads files you ask for. You are…"). Below it: two
  plain paragraphs, Skip / Next, and a huge empty cream area.

### Root cause (verified in code)

1. **The dark bar is the platform ActionBar, not part of the app UI.**
   The app had NO theme at all — no `android:theme` in
   `AndroidManifest.xml`, no `themes.xml` anywhere in the project.
   Android therefore used the platform default theme, which includes
   a dark ActionBar showing the app label (`@string/app_name` =
   "NeoDM"). It renders above every Compose screen. No `TopAppBar`
   exists in the onboarding path (verified by grep); the bar is
   window decor.
2. **The onboarding layout never clears the system bars.**
   `OnboardingScreen` (`feature-downloads/.../downloads/ui/OnboardingScreen.kt`)
   is a plain `Column(fillMaxSize().padding(24.dp))` — no
   `statusBarsPadding()` / `navigationBarsPadding()`. The overlay in
   `MainActivity.kt` (line ~1028) is `fillMaxSize()` with no insets,
   so content starts at y=0, under the status bar and under the
   ActionBar.
3. **The layout is bare by design** — headline + body + buttons only,
   no hero, no page indicator, no bottom-anchored actions, so the
   lower two-thirds of the screen are empty.

### Fix plan

- **F1 (root cause — DONE 2026-11-30 14:25 PKT, in the tree, not yet
  in an APK):** `app/src/main/res/values/themes.xml` created —
  `Theme.NeoDM`, parent `android:Theme.Material.Light.NoActionBar`;
  `android:theme="@style/Theme.NeoDM"` set on `<application>` in
  `AndroidManifest.xml`. This removes the platform ActionBar from
  EVERY screen (onboarding, Downloads, Browser, Settings). The
  Compose theme (`NeoDMTheme`) still owns all colours.
- **F2 (onboarding redesign — OPEN):** rewrite `OnboardingScreen.kt`
  (same signature, same 4 steps, same copy):
  - `statusBarsPadding()` + `navigationBarsPadding()` on the root
    Column.
  - Brand header: "neoDM" wordmark (ink + orange, Geist bold).
  - WELCOME hero: dark NeoNet-style panel (28dp, ink `#15110F`) with
    an 8-segment bar — decorative illustration only, no fake
    download data.
  - Step title + body, then a `Spacer(weight = 1f)` so the action
    row sits at the bottom (no empty middle).
  - Bottom row: Skip (TextButton) · page dots (4, current = orange)
    · Next / "Get started" (orange Button).
  - PRIVACY step: NIA + crash-reporting toggles inside Group cards
    (same card style as Settings), privacy-policy link kept.
  - NOTIFICATIONS step: keep the permission button after its
    context text.
- **Verify:** compile + release build, then owner checks on his Poco
  M3: no dark bar on any screen, headline fully visible, buttons at
  the bottom, dots advance per step.

---

## Bug 2 — Downloads screen: top bar must match the theme; connection panel shows fake data

- **Reported:** 2026-11-30 14:26 PKT, screenshot `315573_1_kxtx.jpg`
  (Downloads, empty state).
- **Owner words:** "Uper status bar app theme se match hona chahiye.
  Niche connection tab ma real data show ho abhi ye fake chl rha hai.
  Yni app jis ka connection use kr rhi ho wo animate ho — yani agr
  mobile data se connection a rha hai to animation ka connection wo
  show ho, aur agr wifi hai to wifi. Aur jb wifi aur mobile data dono
  active hon to hi dual connection on ho. Real sb kuch, kuch b fake ni."
- **Observed:** the dark "NeoDM" bar at the top (same ActionBar as
  Bug 1). The Dual Connection panel shows "0.0 MB/s" total, "Wi-Fi
  0.0", "Mobile 0.0", with both lanes animated (dots moving on Wi-Fi
  and Mobile) even though nothing is downloading. The Dual toggle is
  ON by default.

### Root cause (verified in code)

**Top bar** — same as Bug 1: the platform ActionBar. Fixed by F1
above (themes.xml). The status-bar *icons* already follow the
resolved theme (T038, `MainActivity.kt` `SideEffect`); once the
ActionBar is gone the top area is the app's own cream background.

**Panel is fake in three ways** (all verified):

1. **All real speed is attributed to Wi-Fi, always.**
   `SpeedPanel` (`app/.../com/neodm/ui/screens/DownloadsScreen.kt:96-98`)
   reads `wifi = state.wifiSpeed` and `mobile = state.mobileSpeed`.
   `wifiSpeed` (`NeoState.kt:592-596`) is the sum of every running
   download's `effectiveSpeed()` — the real aggregate speed — and
   `mobileSpeed` is always **0** with the real engine:
   `NeoViewModel` sets `mobileSpeed = 0f` for every row because
   **no per-transport byte reporting exists anywhere in the engine**
   (documented in the UI v2 integration report). So on mobile data
   the Wi-Fi line shows the speed and Mobile shows 0.0 — wrong
   transport, and the user reads it as fake.
2. **Both lanes animate regardless of reality.**
   `NetworkDiagram(dual, animate)` (`.../screens/NetworkDiagram.kt:54`)
   draws moving dots on the Wi-Fi line whenever `animate` is true,
   and on the Mobile line whenever `dual` is true. `SpeedPanel`
   passes `animate = !state.liteMode` — so it animates whenever lite
   mode is off, even with zero downloads and even when only one
   transport exists. `dual` is just `state.dualEnabled`, a local-only
   UI toggle (default `true` in `NeoState.kt:244`) — it is never
   checked against the actual network.
3. **Dual can be ON when only one transport exists.** There is no
   check anywhere that both Wi-Fi and cellular are available. The
   engine's connectivity source,
   `ConnectivityManagerNetworkPolicy` (`core-engine/.../NetworkPolicy.kt`),
   tracks ONLY the default/active network
   (`registerDefaultNetworkCallback` + `activeNetwork`); its
   `ConnectivitySnapshot` knows `isWifi` / `isMetered` / `isCaptivePortal`
   / `isVpn` for the active network, but never whether Wi-Fi AND
   cellular are both up. And the engine does NOT expose that snapshot
   to the UI (no public flow; `EngineImpl` holds `networkPolicy`
   privately). No `allNetworks` scan and no per-transport socket
   exists anywhere in the tree (verified by grep).

**What "real dual" would actually need (bigger work, NOT a quick
fix):** a dual-connection engine — separate sockets bound to the
Wi-Fi network and to the cellular network
(`ConnectivityManager.requestNetwork` with `TRANSPORT_WIFI` /
`TRANSPORT_CELLULAR` + `network.socketFactory` / `bindSocket`),
with per-transport byte accounting so each lane has a real speed.
That engine does not exist today (the Dual toggle is local-only UI).
It is a new feature, not a bug fix — it needs a spec, design, and
tests before it is built.

### Fix plan

**Phase A — truthfulness (this fix round; no new engine):**

- **A1:** new connectivity source in the app (or expose the
  engine's): observe BOTH transports — Wi-Fi available and cellular
  available — via `ConnectivityManager` (`allNetworks` /
  per-transport `NetworkCallback`s), plus the active transport from
  the existing `ConnectivitySnapshot.isWifi`. Expose it to
  `NeoViewModel` / `NeoState` as `wifiAvailable`, `cellularAvailable`,
  `activeTransport` (Wi-Fi / Cellular / None).
- **A2:** Dual toggle rule (owner's rule, exact): the Dual switch is
  ON **only when Wi-Fi AND cellular are both available**. When only
  one is available the switch is forced OFF and disabled (with the
  reason shown, e.g. "Dual needs Wi-Fi + mobile data"). The toggle
  never turns itself on.
- **A3:** attribute the real aggregate speed to the ACTIVE
  transport's line: if the active network is Wi-Fi, the speed shows
  on the Wi-Fi line and Mobile shows "off"; if cellular, the speed
  shows on the Mobile line and Wi-Fi shows "off". When nothing is
  downloading, both show 0.0 (honest idle).
- **A4:** animate ONLY the lane(s) actually in use: dots move on the
  active transport's line and only while a download is running
  (`animate = hasRunningDownload && !liteMode`, and per-lane
  `dual`/mobile dots only when that lane is active). When idle, the
  diagram is static.
- **A5:** `NetworkDiagram` gains per-lane activity inputs (e.g.
  `wifiActive`, `cellularActive`) instead of one `dual` boolean that
  drives both lanes; the legend and the panel total stay consistent
  with the same values.
- **Files:** `app/.../com/neodm/ui/screens/DownloadsScreen.kt`,
  `.../screens/NetworkDiagram.kt`, `.../model/NeoState.kt`,
  `.../neo/NeoViewModel.kt`, new connectivity source (app or
  core-engine exposure — decide at build time), plus unit tests for
  the dual rule and the speed attribution.
- **Verify:** on the owner's Poco M3 — (1) on Wi-Fi only: Wi-Fi lane
  animates + shows the real speed, Mobile "off", Dual switch OFF and
  disabled; (2) on mobile data only: Mobile lane animates + shows
  the real speed, Wi-Fi "off", Dual OFF; (3) both on: Dual ON, both
  lanes live; (4) idle: 0.0 both, no animation. Screenshots per case.

**Phase B — real dual-connection engine (separate feature, after
Alpha):** per-transport sockets + per-transport byte accounting so
both lanes carry real traffic at the same time with real per-lane
speeds. Needs a spec (new feature, not a bug fix) and owner
go-ahead before it is built. Until then the panel is truthful about
the single active transport (Phase A), never fake.

---

## Bug 3 — Browser home: only UI, not a working browser; no default WebView wanted

- **Reported:** 2026-11-30 14:28 PKT, screenshot `315574_2_bk4d.jpg`
  (Browser home).
- **Owner words:** "Ye sirf ui hai fake real ma chrome jesa ni hai yani
  search bar ma click krne pr ye alag screen ma ly jata hai iss ko
  chrome jesa chlna chahiye, tabs aur buttons b fake behave kr rhe
  hain. Sb ki real implementation kro aur iss ko chrome jesa design
  kro yani. Har button usi ki trha kaam kre."
- **Refinement (14:30 PKT):** "Research krke Android ka default
  webview ni chahiye mujy balke ek working browser chahiye."
- **Observed:** Browser home looks like the preview (neoDM logo,
  search pill, Page grabber / Incognito pills, shortcut circles,
  bottom nav). Clicking the search pill leaves the home screen and
  loads a search-engine web page. The orange "N" circle in the top
  bar does nothing when tapped.

### Root cause (verified in code + web research)

**The search bar is not an omnibox.** `BrowserScreen.kt:59` —
`SearchBar(onClick = { state.openPage("search") })`. The pill is a
static row with placeholder text ("Search NeoDM or type URL"), not
an editable field. `openPage("search")` (`NeoState.kt:344-363`)
resolves to the search engine's home URL and loads it in the WebView
(`openUrl` → `bridge.openOrLoadUrl(url)`), so the tap navigates
AWAY from home to a whole web page. Chrome's omnibox instead stays
in place: tap → the address bar focuses, keyboard opens, you type,
suggestions appear inline, and the current tab navigates. There is
no editable address bar anywhere in the v2 browser UI (the old
`feature-browser/.../Omnibox.kt` is not hosted by the v2 shell).

**Dead / placeholder buttons on this screen (verified):**

- **"N" circle (top bar):** a `Box` with an "N" text and NO
  `clickable` modifier (`BrowserScreen.kt`, `TopBar`). It does
  nothing. (No action was ever assigned to it.)
- **Scan icon (inside the search pill):** calls the same
  `openPage("search")` — there is NO QR scanner in the app (only
  `zxing-core` for QR *generation* exists; documented in the UI v2
  gaps).
- **"Add" shortcut tile:** toast-only ("Add a shortcut") — no
  shortcut editor exists (documented in the UI v2 gaps).
- **Shortcut row:** the last tile ("S" / SourceForge) is cut off at
  the right edge; the row scrolls, so it is reachable, but it reads
  as unfinished.

**Real on this screen (verified, not bugs):** Home icon (goes home),
tab-count badge (opens the real tab switcher — `Overlays.kt:136`
`TabSwitcher`, real switch/close via `switchTab`/`closeTab`),
3-dot menu (opens the real menu), Page grabber (opens the real
media panel), Incognito (opens a real incognito tab), the shortcut
tiles (real URLs via `ShortcutUrls`). The feed card only appears for
real sniffer-found media.

**The engine is Android System WebView today.** `:feature-browser`
renders with `SystemWebViewEngine` (WebView + WebViewClient /
WebChromeClient, `:browser` process) and `NeoBrowser.kt` hosts an
in-process WebView reusing the same pure pieces (AdBlocker,
MediaSniffer, TabManager, IncognitoManager). The owner does not want
the default WebView — he wants a working browser engine.

**Research — the replacement engine is GeckoView (Mozilla / Firefox).**
Verified by web research 2026-11-30:

- GeckoView is Mozilla's embeddable browser engine — the same engine
  that powers Firefox for Android. Mozilla's own wiki: WebView is
  "not intended for building browsers, and many advanced Web APIs
  are disabled"; GeckoView is "designed to expose the entire power
  of the Web… suitable for building web browsers", self-contained
  (the app bundles the engine version it tested — no device-to-device
  fragmentation).
- It is NOT a drop-in replacement for WebView — it has its own APIs
  (`GeckoView`, `GeckoSession`, `GeckoRuntime`, delegates for
  navigation / content / downloads / prompts). Maven:
  `org.mozilla.geckoview:geckoview` (+ `https://maven.mozilla.org/maven2/`),
  Stable / Beta / Nightly channels following Firefox releases.
- Mozilla Android Components (`browser-engine-gecko`,
  `browser-state`, …) provide ready-made tab / download / state
  management. Reference: the Petal browser (open source, Kotlin +
  Compose) uses GeckoView 161 + Android Components 161.0b5, Android
  8.0 (API 26) to API 36 — the same API range NeoDM targets.
- **Cost the owner must know:** GeckoView adds roughly 30–50 MB
  (up to ~120 MB for arm64 after trimming, per the Capacitor
  GeckoView write-up) to the APK. NeoDM alpha.2 is ~13 MB; a
  GeckoView build would be roughly 45–130 MB. Memory steady-state
  ~160–185 MB. That is the price of a bundled engine.
- **The swap point already exists:** `:feature-browser` has a
  `BrowserEngine` interface (`BrowserEngine.kt:15` — `openTab`,
  `loadUrl`, `goBack`, `goForward`, `reload`, …) and
  `SystemWebViewEngine` is one implementation. A `GeckoViewEngine`
  can implement the same interface, so the UI and the engine stay
  decoupled. But the WebView-specific pieces must each gain a Gecko
  equivalent: navigation/content delegates, download capture
  (replaces `DownloadCapture` / `BlobDownload`), media sniffing
  (replaces the WebView-based `MediaSniffer`), ad blocking (Gecko
  content blocking or a WebExtension — replaces `AdBlocker`'s
  resource interception), incognito profiles (replaces
  `WebViewCompat.setProfile`), history/cookies (`browser.db` /
  `BrowserDb`), and the in-process WebView in `NeoBrowser.kt`.
  This is a new engine phase, not a quick fix.

### Fix plan

**Phase A — Chrome-like behaviour (build now; engine-agnostic, so it
carries over to GeckoView):**

- **A1 — Real omnibox:** replace the static search pill with an
  editable address bar on the browser home AND on the page view
  (same component): tap → focuses in place, keyboard opens, the
  current URL (or "Search NeoDM or type URL" when home) is editable;
  typing a URL loads it, other text searches with the configured
  engine (`SearchEngines.resolveInput` — already real); suggestions
  inline from history (the `browser.db` history store) and the
  shortcut list; Enter navigates the CURRENT tab, home never
  disappears to a separate "search page". The old
  `feature-browser/.../Omnibox.kt` is the starting point, restyled
  to the NeoDM tokens.
- **A2 — Every button gets its real job (or goes away):** the "N"
  circle gets a real action (opens the AI / Muse-connect panel — the
  "N" is the NeoDM mark) or is removed; the scan icon becomes a real
  QR scanner (camera + a scanner library, e.g. ML Kit Barcode
  Scanning) or is removed; "Add" becomes a real shortcut editor
  (add/remove tiles, persisted) or the tile is removed. No dead
  icon stays on screen.
- **A3 — Tabs, Chrome-style:** verify the tab switcher end to end
  (grid of real tab cards with title, close button, new-tab button;
  count badge always matches the real tab list; switching restores
  the tab's page; closing the last tab opens a fresh one). Fix the
  shortcut row's cut-off last tile (end padding so the final tile is
  fully visible).
- **A4 — Page-view toolbar:** back / forward / reload, the same
  omnibox (shows the live page URL, editable), tab count, menu —
  the same Chrome-like bar on every page, not only on home.
- **A5 — Everything missing from the alpha.2 checklist (owner
  order 2026-11-30 15:31 PKT: "Add kro jo ni hai, mujy completely
  chrome jesa chahiye sb features aur look ui ux"):**
  - Real QR scanner behind the Scan icon (camera + a scanner
    library, e.g. ML Kit Barcode Scanning) — a scanned URL opens
    in the current tab.
  - Real shortcut editor behind the "Add" tile (add / remove
    tiles, persisted — no more toast-only).
  - Bookmarks: save the current page, a Bookmarks screen (list,
    open, delete), and the menu rows for it.
  - History: a History screen (visited pages, open, delete, clear),
    and the menu rows for it. (History data lives in `browser.db`;
    the screen must read it through the browser-process bridge —
    the same constraint that hid these rows in alpha.2.)
  - Tab groups: "Add tab to new group" becomes real (create a
    group, group the tab, view grouped tabs in the switcher).
  - Find in page (search text on the current page, next / previous
    match) — a standard Chrome feature.
  - Chrome look / UI / UX: the browser's look and feel follows
    Chrome — the omnibox style, the tab switcher (grid of tab
    cards), the menu layout, and the toolbar — while keeping the
    NeoDM tokens (cream, ink, orange, Geist) so it still reads as
    NeoDM, not a Chrome clone.
- **Files:** `app/.../com/neodm/ui/screens/BrowserScreen.kt`,
  `.../screens/Overlays.kt` (TabSwitcher), `.../model/NeoState.kt`,
  `.../neo/NeoBrowser.kt` (page toolbar), `feature-browser/.../Omnibox.kt`
  (revive/restyle), plus history-backed suggestions and the QR /
  shortcut-editor pieces. Tests: omnibox resolve (URL vs search),
  tab switch/close/new, dead-button audit (every visible button has
  a wired action).
- **Verify:** on the owner's Poco M3 — tap the search pill, type,
  and the bar stays put with suggestions; every top-bar / pill /
  shortcut button does its named job; tabs switch and close like
  Chrome. Screenshots per case.

**Phase B — GeckoView engine swap (APPROVED by owner 2026-11-30 14:33
PKT — "Mujy proper browser chahiye, size ki ka koi problem ni 100mb
tak hojai to problem ni"): size budget is 100 MB. A GeckoView build
is expected at roughly 45–100 MB (arm64, after trimming); if it
lands above 100 MB, trim (channel choice, ABI / resource exclusions,
R8) and report the number to the owner — do not silently ship over
budget.**

> **SIZE FINDING (measured 2026-11-30, spec 013 build): the 100 MB
> budget is NOT achievable with GeckoView 161 — the estimate in this
> plan (45–100 MB) was wrong. MEASURED: `:app:assembleDebug`
> produced a 674,968,051-byte (~675 MB) debug APK (arm64 `.so`
> 186.7 MB + armeabi `.so` 144.0 MB + x86_64 `.so` 207.0 MB + debug
> DEX 118 MB). The release (arm64+armeabi, R8) is estimated at
> **~355–360 MB** — the `.so` files (330.7 MB, stored uncompressed;
> verified: alpha.2's `.so` have compress ratio 1.00) do not shrink
> under R8. Arm64-only would be ~215 MB. `libxul.so` alone is
> 154.8 MB (arm64) / 118.3 MB (armeabi). No trimming closes the gap.
> The owner must decide before the Beta release build: accept a
> ~200–360 MB APK, ship arm64-only (~215 MB), or reconsider the
> engine. Do NOT ship a ~356 MB APK silently. (Parent: raise this
> with the owner; the VPS release build confirms the exact number.)**

- **B1:** add the Mozilla Maven repo + `org.mozilla.geckoview:geckoview`
  (Stable channel, pinned version) and the Android Components
  pieces needed for tabs/downloads.
- **B2:** new `GeckoViewEngine : BrowserEngine` in `:feature-browser`;
  re-implement navigation, downloads, media sniffing, ad blocking,
  incognito, history/cookies on Gecko APIs; retire
  `SystemWebViewEngine` and the in-process WebView in `NeoBrowser.kt`
  (or keep WebView as a fallback behind a flag — decide at spec time).
- **B3:** full browser re-verification (every Phase A behaviour +
  the Phase 5 extractor sites + the proxy/harness legs) on the Gecko
  engine; measure the APK size and report it to the owner before
  shipping.
- **Needs:** a spec (new engine phase), the owner's go-ahead on the
  APK size (~45–130 MB vs ~13 MB today), and a version pin + update
  cadence (GeckoView follows Firefox's 4-week releases).

### Fix status (2026-11-30, spec 013 — coordinator; FIXED in the tree, unverified on device)

- **Phase A (A1–A4) DONE:** real `OmniboxBar` (home + page, editable
  in place, inline suggestions from session history + shortcuts);
  "N" opens the AI panel; scan icon = real QR scanner (CameraX + ML
  Kit); "Add" = real shortcut editor (persisted via ShortcutStore);
  TabSwitcher = real filter + grid/list toggle + real tab cards
  (no fake preview); page toolbar = Back / Forward / Reload +
  omnibox + tab count + menu; shortcut row end padding fixes the
  cut-off last tile. `:app` + `:feature-browser` compile green.
- **Phase A5 DONE (owner order 15:31 PKT):** Bookmarks screen +
  star in the omnibox/menu (BookmarkStore, persisted); History
  screen + "Clear all" (HistoryStore, persisted — the `browser.db`
  DAOs are never written by production code, verified, so the app's
  own stores are the source); tab groups (named + coloured, group
  sections in the switcher, long-press group picker); find in page
  (live search, real "3/12" count from the Gecko Finder, next /
  previous, close clears the highlight). 14 new unit tests, all
  green. Chrome look kept in NeoDM tokens.
- **Phase B DONE:** `GeckoViewEngine` (GeckoView Stable pinned
  161.0.20261118180411, all APIs verified against the real AAR) +
  `neodm-bridge` WebExtension (media observation, ad blocking,
  link harvest, cookies); WebView fully retired (SystemWebViewEngine
  deleted, `androidx.webkit` removed); Incognito = Gecko private
  sessions. `:feature-browser` tests 123/123 green.
- **CompileSdk 37.2:** GeckoView 161 requires it (AAR metadata);
  `compileSdk = 37` + `compileSdkMinor = 2` in both build-logic
  files; `platforms;android-37.2` installed manually on this VM
  (curl download — sdkmanager's JVM HTTP is broken here). **The VPS
  needs the same platform before its release build.**
- **SIZE — see the finding above:** debug APK measured 675 MB;
  release estimated ~355–360 MB (both ABIs) / ~215 MB (arm64-only).
  The 100 MB budget is NOT achievable. Owner decision needed before
  the Beta release build.
- **Verify (owner's Poco M3):** omnibox stays in place with
  suggestions; every button does its named job; QR scan opens a real
  page; shortcuts/bookmarks/history persist; tabs switch/close/group
  like Chrome; find in page shows real counts; pages render on
  Gecko (no WebView). A live GeckoView render cannot be proven in
  this VM (no device/emulator).

---

## Bug 4 — No app logo (launcher icon) and no splash screen

- **Reported:** 2026-11-30 14:45 PKT, no screenshot (owner's words).
- **Owner words:** "Research krke carefully krna, aur app ka logo b
  iss baar lgana, splash screen b" (research carefully, and this
  time put the app's logo too, and the splash screen).
- **Observed:** the app has no brand icon and no splash screen.

### Root cause (verified in code)

- **Launcher icon:** there is NO `android:icon` on the
  `<application>` tag, no `mipmap-*` folders, and no `ic_launcher`
  files anywhere in the project. The only icon in the manifest is
  `android:icon="@android:drawable/stat_sys_download"` on the
  DownloadTileService (a system download glyph, not the app icon).
  So the app currently shows Android's default robot icon in the
  launcher. The v2 UI has the "neoDM" wordmark in-app
  (`NeoLogo`), but it was never turned into a launcher icon.
- **Splash screen:** no splash anywhere — nothing in the manifest,
  no splash theme, no splash code in `MainActivity.kt`. The app
  launches straight into the UI/onboarding.
- **No logo image file was supplied for NeoDM** (the logo the owner
  supplied 2026-11-09 was for the WMA dashboard). The icon and
  splash are therefore built from the NeoDM wordmark/brand (vector),
  not from an image file. If the owner sends a NeoDM logo image,
  swap it in.

### Fix plan (added to the browser coordinator's scope — ships in the
next APK)

- **F1 — Launcher icon:** adaptive icon — foreground vector with the
  "N" / "neoDM" mark in brand orange (`#F2501B`) on ink
  (`#15110F`), background cream (`#F5F1EA`); plus the legacy icon.
  Set `android:icon` + `android:roundIcon` on `<application>` in
  `AndroidManifest.xml`. Verify the icon renders on the Poco M3
  launcher (round + square masks).
- **F2 — Splash screen:** Android 12 SplashScreen API
  (`androidx.core:core-splashscreen`), installed in `MainActivity`
  before `setContent`; brand background (cream), the NeoDM logo
  centred. Must assemble fast (under ~1.5 s, the same bar as the
  WMA splash). No fake loading bar, no extra text.
- **Verify:** cold-start the app on the owner's Poco M3 — the splash
  shows the logo, then the app opens; the launcher shows the NeoDM
  icon (not the Android robot).

### Fix status (2026-11-30 ~14:55 PKT, coordinator)

- **F1 DONE in the tree (unverified on device):** adaptive icon
  `mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_round.xml`
  (background `@color/neodm_cream`, foreground
  `drawable/ic_launcher_foreground.xml` — ink rounded tile + bold
  geometric orange "N", 108dp viewport); legacy PNGs in
  `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/` (`ic_launcher.png`
  + `ic_launcher_round.png`, PIL-rendered from the same design —
  square icon verified visually, round icon verified visually);
  `android:icon` + `android:roundIcon` set on `<application>`.
  Brand colours in `res/values/colors.xml` (mirror the Compose
  tokens). No logo image was supplied — vector wordmark; swap in a
  supplied logo later.
- **F2 DONE in the tree (unverified on device):**
  `androidx.core:core-splashscreen` 1.2.0 (verified latest/release
  on Google Maven 2026-11-30) added to the catalog + `:app`;
  `Theme.NeoDM.Splash` (parent `Theme.SplashScreen`, cream
  background, the "N" foreground as the animated icon, icon
  background cream, 1000 ms max duration, post-theme `Theme.NeoDM`)
  in `themes.xml`; set on MainActivity in the manifest;
  `installSplashScreen()` called in `MainActivity.onCreate` before
  `super.onCreate()`. No keep-on-screen condition, no delay, no
  loading bar, no extra text — it shows only for the natural
  cold-start time.
- **Verify (compile):** `:app:compileDebugKotlin` with the browser
  work (the icon/splash land in the same APK). Device proof is the
  owner's Poco M3 (launcher icon + cold-start splash).

---

## Bug 5 — Direct link pasted in Add, download never starts (download engine bug)

- **Reported:** 2026-11-30 15:44 PKT, no screenshot (owner's words).
- **Owner words:** "Ek msla aur tha, mene direct link paste krke
  download kiya lekin download start ni howa iss se mtlb download
  engine ma bugs hain ye b fix plan ma add krke iss k sb bugs dhondho
  kr fix kro aur proper error handling add kro" (one more problem — I
  pasted a direct link to download but the download never started;
  this means there are bugs in the download engine; add this to the
  fix plan too, find all its bugs and fix them, and add proper error
  handling).
- **Observed:** the owner pasted a direct link in the Add sheet and
  the download did not start — no row appeared running, and no error
  was shown to explain why.

### Root cause (verified in code — the start path's failure signal is too narrow)

The Add → start path exists and is wired:

1. The Add sheet calls `state.startDownload(state.sheetUrl)`
   (`NeoDmApp.kt:211`).
2. `NeoState.startDownload` (`NeoState.kt:895-913`) trims the URL,
   checks `isWebLink(link)` (invalid → toast "Enter a valid link"),
   rejects `example.com`, then calls `engine.start(link)` and
   navigates to Downloads.
3. `NeoViewModel.start` (`NeoViewModel.kt:84-94`) launches a coroutine
   and calls `downloadCommands.add(EnqueueRequest(url = url))`. On
   failure it shows a toast ("Could not start download").

**The gap:** the ONLY failure signal is that toast, and it fires
only if `add` THROWS. If the enqueue returns normally but the
download never runs — the probe fails, the row sits in
QUEUED / PROBING / WAITING_NETWORK, or the scheduler never picks it
up — the UI shows nothing and gives no reason. The row (if one
appears) shows the fixed "Waiting for Wi-Fi" label for every Waiting
state (UI v2 gap 9), so a stuck download reads as "not started" with
no cause. Which of these shapes the owner's link hit is NOT yet
known — it needs a reproduction, not a guess.

### Fix plan (added to the Beta fix plan, Engine lane — owner order 15:44 PKT)

- **E1 — Reproduce:** paste a direct link through the same Add path
  (harness + a real direct link) and trace enqueue → probe →
  schedule. Find every shape in which a valid link silently does
  not start (probe failure, stuck QUEUED, WAITING_NETWORK, scheduler
  never picks it up).
- **E2 — Fix every shape found** in the engine (the bug hunt covers
  the whole download engine, not just the Add path — the owner
  asked for ALL its bugs).
- **E3 — Proper error handling:** the row must show the REAL reason
  a download is not running (probe failed: why; waiting for
  network: why; queued: position), and a start failure must surface
  a message naming the cause — never a silent nothing. A failed
  start must leave a visible FAILED row with the reason (or a
  message), not an empty list.
- **Verify:** local compile green + the engine suites; a direct-link
  start test (valid link starts, bad link shows its reason); the
  owner re-tests the same paste on his Poco M3.

---

## Bug 6 — (open slot; the owner is still testing)
