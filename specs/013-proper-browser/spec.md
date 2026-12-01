# Spec 013 — Proper Browser (Bug 3, Alpha.2 device testing)

Owner order 2026-11-30 14:33 PKT: "Mujy proper browser chahiye, size
ki ka koi problem ni 100mb tak hojai to problem ni" — a proper browser,
APK up to 100 MB is fine. Bug 3 in
`specs/012-phase-8-9/logs/alpha2-device-bugs.md` is the source record;
this spec is the build plan. Android-only. Professional English only
in the app. No fake data, no mock mode, no dead buttons.

**Scope addition (owner, 2026-11-30 14:45 PKT, Bug 4):** the same APK
also ships the launcher logo and the splash screen (Bug 4 in the bug
list — the app had NO launcher icon and NO splash screen). See §9.

**Scope addition 2 (owner, 2026-11-30 15:31 PKT, Bug 3 Phase A5):**
"Add kro jo ni hai, mujy completely chrome jesa chahiye sb features
aur look ui ux" — add everything missing; the browser must be
completely Chrome-like, all features + look/UI/UX. Adds: real QR
scanner, real shortcut editor, Bookmarks screen, History screen, tab
groups, find in page, Chrome-style look kept in NeoDM tokens. See §10.

**Build note (owner, 2026-11-30 15:34 PKT):** the next build is Beta
1.0.0-beta.1 (not alpha.3). This spec's work ships in the Beta. The
Beta fix plan (`specs/014-beta-fix-plan/plan.md`) runs 4 parallel
lanes; this spec is the Browser lane.

## 1. Goals

1. The browser home is a real browser home: an editable omnibox that
   stays in place, real suggestions, real tabs, and every visible
   button doing its named job — Chrome-like behaviour, NeoDM design.
2. The engine is Mozilla GeckoView (the Firefox engine), not Android
   System WebView. The user-visible browser and the `BrowserEngine`
   seam both run on Gecko.
3. Release APK stays at or under 100 MB (owner-approved budget).
   Measured by the parent on the VPS release build; if it lands over
   budget, trim and report the number — never silently ship over.

## 2. Engine choice (researched 2026-11-30)

- **GeckoView Stable, pinned `161.0.20261118180411`** — the latest
  stable in the Mozilla Maven metadata
  (`https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/maven-metadata.xml`,
  latest/release = 161.0.20261118180411, published 2026-11-18).
  Firefox 161 engine. `org.mozilla.geckoview:geckoview` is the stable
  channel artifact; beta/nightly are separate artifacts and are NOT
  used. Mozilla Maven repo added to `settings.gradle.kts`
  (`dependencyResolutionManagement.repositories`) — the project uses
  `RepositoriesMode.FAIL_ON_PROJECT_REPOS`, so the repo goes there,
  not in a module build file.
- **Why GeckoView:** Mozilla's own wiki — WebView is "not intended
  for building browsers, and many advanced Web APIs are disabled";
  GeckoView is "designed to expose the entire power of the Web…
  suitable for building web browsers", self-contained (the app
  bundles the engine version it tested — no device-to-device
  fragmentation). Reference implementation: the Petal browser
  (open source, Kotlin + Compose) uses GeckoView 161 + Android
  Components 161.0b5, Android 8.0 (API 26) to API 36 — the same API
  range NeoDM targets.
- **No Android Components** (`browser-engine-gecko` / `browser-state`)
  in this spec: NeoDM already owns its tab state machine
  (`TabManager`), its tab persistence (`TabRepository` / `browser.db`),
  its download capture (`DownloadCapture` / `CaptureSink`) and its
  media panel. Pulling in Mozilla's state/store would duplicate those
  and force a second tab model. GeckoView alone is the dependency.
- **Size:** GeckoView adds roughly 30–50 MB (up to ~120 MB for arm64
  after trimming, per the Capacitor GeckoView write-up). NeoDM
  alpha.2 is ~13 MB; a GeckoView build is expected at roughly
  45–100 MB. If the release APK lands above 100 MB, trim first by
  channel choice (stable is already the smallest channel), then by
  ABI/resource exclusions and R8 — and report the number plainly.

## 3. Architecture (the swap point already exists)

- **The only real browser the user sees is the main-process host.**
  Verified: `SystemWebViewEngine` is NEVER instantiated in production
  code (only its class declaration + tests). The MCP browser tools get
  `engine = null` and refuse with "browser not ready". The `:browser`
  process hosts only a placeholder `BrowserActivity`. The live browser
  is `NeoBrowserHost` (created in `MainActivity.kt:487`,
  `neoState.browserBridge = browserHost`), which drives an in-process
  WebView in `NeoBrowserPage`.
- **`GeckoViewEngine : BrowserEngine` in `:feature-browser`.** It owns
  a lazily created `GeckoRuntime` (one per process), one
  `GeckoSession` per live tab, and the delegates (navigation /
  progress / content). It reuses the pure components: `TabManager`
  (tab state machine), `TabRepository` (nullable — null in the main
  process, where `browser.db` must never be opened; wired only in the
  `:browser` process), `MediaSniffer` (classification), `AdBlocker`
  (the blocklist source), `DownloadCapture` (capture assembly),
  `WebPlatform.httpsOnlyAction` (HTTPS-only). The UI owns the
  `GeckoView`; the engine binds it via `bindView(tabId, view)` /
  `unbindView(tabId, view)` — `BrowserEngine` itself stays view-free
  (the seam is behaviour, not widgets). The host observes progress /
  title / location / nav-state through a `GeckoViewEngineListener`
  (the engine's listener, set by the host).
- **API verification (2026-11-30, against the real 161 AAR):** every
  GeckoView API used was verified with `javap` on the downloaded
  `geckoview-161.0.20261118180411.aar` (not guessed): `GeckoRuntime
  .create/getDefault/getWebExtensionController/getStorageController`,
  `GeckoSession` (`open/close/loadUri/load(Loader)/reload/goBack/
  goForward/stop/purgeHistory/restoreState/getFinder/getSettings/
  setActive/setFocused`), `GeckoSessionSettings.Builder`
  (`usePrivateMode/userAgentMode/userAgentOverride/
  useTrackingProtection/allowJavascript/suspendMediaWhenInactive`),
  delegates (`ContentDelegate.onTitleChange/onExternalResponse/
  onCrash`, `NavigationDelegate.onLocationChange/onCanGoBack/
  onCanGoForward/onLoadRequest/onNewSession`, `ProgressDelegate
  .onPageStart/onPageStop/onProgressChange/onSessionStateChange`),
  `SessionFinder.find`, `GeckoView.setSession/releaseSession`,
  `WebExtensionController.installBuiltIn/ensureBuiltIn`,
  `WebExtension.setMessageDelegate`, `MessageDelegate.onMessage/
  onConnect`, `Port.postMessage/setDelegate/disconnect`,
  `PortDelegate.onPortMessage/onDisconnect`,
  `MessageSender.session/environmentType/url`,
  `StorageController.clearData` + `ClearFlags.ALL`, `WebResponse`
  (`uri`/`headers`/`body`/`statusCode` via the `WebMessage` parent),
  `GeckoResult.accept/then/exceptionally/fromValue/allow/deny`.
  Two nullability traps found by the compiler (not by guessing):
  `ContentDelegate.onTitleChange` takes a nullable title, and
  `NavigationDelegate.onLocationChange` takes a nullable URL.
  There is NO `GeckoSession.capturePixels` and NO
  `GeckoSession.saveState()` in 161 — the tab preview is real tab
  info (not a pixel snapshot) and the suspend/restore state comes
  from `ProgressDelegate.onSessionStateChange`.
- **`NeoBrowserHost` becomes a thin adapter** over a
  `GeckoViewEngine` (main process, `tabRepository = null`): it keeps
  the `BrowserHostBridge` contract (`openTab`, `closeEngineTab`,
  `switchEngineTab`, `openOrLoadUrl`, `goBack/ForwardCurrent`,
  `reloadCurrent`, `setDesktopSite`, `clearBrowsingData`,
  `groupCurrentTab`, incognito availability) and the `NeoState`
  sync (`syncTabsToState`, `notePageLoaded`, `refreshDetectedMedia`).
  The WebView, `WebViewClient`/`WebChromeClient`, `WebViewCompat`,
  and the `WebView` download listener are deleted from it.
- **WebExtension `neodm-bridge`** (bundled in the app's assets) is the
  Gecko way to do the three things GeckoView has no native delegate
  for: (a) observing subresource requests → feeds `MediaSniffer`
  (replaces `shouldInterceptRequest` observation); (b) blocking
  ad/tracker hosts from NeoDM's own list → replaces `AdBlocker`'s
  intercept (the extension holds the host list, sent once from native
  at startup, and cancels matching requests locally — no per-request
  native round-trip); (c) link harvest (`extractLinks`) and cookie
  read (`cookiesFor`) via a content script / the `cookies` API,
  answered over native messaging with the same 10 s timeout the
  WebView version had. The extension is data + a content script,
  never executable code fetched from the network; its manifest
  (MV2 — GeckoView's built-in extension format) requests only
  `webRequest`, `webRequestBlocking`, `cookies`, and `<all_urls>`.
  **Messaging design (verified against the AAR):** each page's content
  script and the background script connect their own persistent native
  port (`browser.runtime.connectNative("neodm-bridge")`). Native
  attributes a content-script message to its tab from the port's
  sender session (`WebExtension.MessageSender.session` — the
  `GeckoSession`, a confirmed field), so no `tabs` API and no
  background-script routing is needed. `extractLinks` / `cookiesFor`
  are request/response over the port, correlated by `requestId`, with
  a timeout. The background script enforces the blocklist (with the
  per-site exemption via `details.originUrl`'s host) and answers
  cookie reads (private tabs use the `firefox-private` store).
  The extension is optional: if `installBuiltIn` fails, the browser
  still renders pages and the four behaviours degrade to empty/null.
- **Incognito = Gecko private mode.** `GeckoSessionSettings`
  `usePrivateMode(true)` per session. `IncognitoManager`'s
  androidx.webkit `Profile` machinery (`RealWebViewFeatureGate`,
  `RealIncognitoProfileStore`, `profileFor`) is deleted; the
  manager's contract (open/close session, availability, reason)
  is re-implemented on Gecko private sessions. Private mode is
  always available in GeckoView (no device capability gate), so the
  FR-406 "unsupported" path goes away — recorded, not faked.
- **Cookies:** `cookiesFor(url)` is answered by the extension's
  `cookies` API (same shape as the WebView version: the cookie header
  string for the URL, or null). Production callers today: none —
  `DownloadCapture` carries `cookieRef = null` until the Phase 3.6
  store lands, and no production code calls `cookiesFor` — so a
  missing extension answer degrades to null, exactly as today. The
  synchronous `BrowserEngine.cookiesFor` returns null (the extension
  is async); the engine exposes a suspend `cookiesForTab(tabId, url)`
  for the future 3.6 writer.
- **Downloads:** `ContentDelegate.onExternalResponse` gives a
  `WebResponse` whose `uri` is the download URL and whose `headers`
  carry Content-Type / Content-Disposition / Content-Length (both
  confirmed on the `WebMessage` parent). The body stream is NOT
  consumed — the engine probe re-downloads, the same contract as the
  WebView `DownloadListener` capture. The user agent is the Gecko
  default, or the desktop UA when desktop mode is on.
- **Tab-switch fix:** the old `NeoBrowserPage` remembered one tab id
  and loaded a switched tab's URL into the old tab's WebView. The new
  page keys the `AndroidView` by engine tab id, so switching tabs
  creates a fresh view bound to the new tab's session.
- **MCP browser tools:** unchanged — they still get `engine = null`
  and refuse "browser not ready" (the `GeckoViewEngine` lives in the
  NeoBrowserHost, which the MCP graph does not reach). Wiring them to
  the live engine is a named follow-up, not this spec.
- **Retirement (full, no flag).** `SystemWebViewEngine` is deleted
  (never instantiated in production). The in-process WebView in
  `NeoBrowser.kt` is deleted. `BrowserProcess.ensureDataDirectorySuffix`
  (WebView-only) is deleted. The `androidx.webkit` dependency is
  removed from `:app` and `:feature-browser` once nothing references
  it. `BrowserArchitectureTest` is updated: the rule becomes "no file
  references `android.webkit` anywhere; only `GeckoViewEngine` (and
  its extension bridge) reference `org.mozilla.geckoview`".
  Rationale for no flag: the owner explicitly rejected the default
  WebView; a flag would keep WebView (and its dependency) in the APK
  and double the browser surface to maintain.

## 4. Phase A — Chrome-like behaviour (engine-agnostic)

Built against `BrowserEngine` / `BrowserHostBridge`, so it carries
over to the Gecko engine unchanged.

### A1. Real omnibox (one component, home + page view)

- New `OmniboxBar` composable in the v2 UI
  (`app/.../com/neodm/ui/screens/OmniboxBar.kt`, NeoDM tokens:
  62 dp pill, card background, 31 dp radius, Geist, ink/mute text).
- Tap focuses the field IN PLACE (no navigation away), selects the
  whole URL (Chrome-like), keyboard opens. Typing a URL loads it;
  other text searches with the configured engine
  (`SearchEngines.resolveInput` — already real). Enter/Go navigates
  the CURRENT tab. Home never disappears to a separate "search page".
- Suggestions inline (a card under the bar, while focused and the
  query is non-empty), ranked by the existing pure
  `rankSuggestions` (`:feature-browser` `Omnibox.kt`): (1) the
  session's visited pages (see below), (2) the shortcut table.
  History suggestions come from the session history only — `browser.db`
  history lives in the `:browser` process and the main process must
  never open it, and production code never writes `browser.db`
  history today (verified: `HistoryDao` is only read).
- **Session history (real data):** `NeoState` keeps an in-memory list
  of visited pages (`url`, `title`, `visitedAt`, capped at 100, newest
  first). The host records every page load (`notePageLoaded`).
  It is session-only and never persisted — that is stated in the code,
  not hidden. Tapping a suggestion navigates to it.
- The home `SearchBar` pill is replaced by `OmniboxBar` (with the
  scan button). The page-view toolbar's static URL pill is replaced
  by the same `OmniboxBar` showing the live URL (editable).

### A2. Every button gets its real job or goes away

- **"N" circle (browser home top bar):** opens the AI panel
  (`state.subPage = SubPage.Ai` → `AiScreen`). The "N" is the NeoDM
  mark; the AI panel is its real destination.
- **Scan icon (inside the omnibox):** a real in-app QR scanner —
  CameraX preview + ML Kit Barcode Scanning
  (`com.google.mlkit:barcode-scanning`, pinned; CameraX
  `androidx.camera:camera-camera2/lifecycle/view`, pinned). Full-screen
  scanner overlay in `NeoDmApp` (`state.qrScannerOpen`). A scanned
  URL opens it (`resolveInput`); other text searches it. Camera
  permission is requested on first use (the `CAMERA` permission is
  already in the manifest); a denial shows an honest message, never a
  fake scan. No scanner = no icon (the icon is only rendered when
  the scanner is available).
- **"Add" shortcut tile:** a real shortcut editor. Custom shortcuts
  persist in a `:app` Preferences DataStore (`ShortcutStore`, same
  `PreferenceDataStoreFactory` pattern as `OnboardingStore`):
  name + URL, validated with `isWebLink`. The "Add" tile opens an
  editor sheet (name + URL fields, Save). Long-press a custom tile to
  remove it (with a confirm). Built-in tiles (the `ShortcutUrls`
  table) cannot be removed. The row merges built-ins + customs.
- **Tab switcher "Search your tabs":** a real filter — an editable
  field that filters the grid by tab title/URL (was a static label).
- **Tab switcher view toggle (count + grid icon):** a real grid/list
  toggle (grid cards / list rows), both showing the real tab title,
  URL, close button and incognito badge.
- **Tab card preview:** the fake page skeleton (NeoLogo + grey bars)
  is replaced by real tab info — host letter, title, URL, incognito
  badge. No fake page thumbnail is rendered (the engine's snapshot
  path is a separate feature, not invented here).

### A3. Tabs, Chrome-style (verify end to end)

- Count badge always equals `state.tabs.size` (already the case —
  `TabCount(state.tabs.size)`); switching restores the tab's page
  (`switchTab` → bridge → `pageUrl`); closing the last tab opens a
  fresh one (`closeEngineTab` → empty → `openTab`; local path
  `addTab()` when empty). Verified by the existing paths + the new
  switcher tests below.
- New-tab button, per-card close buttons, inactive card (real
  suspended count) — all already real; kept, not rebuilt.

### A4. Page-view toolbar (Chrome-like)

- `PageOverlay` toolbar becomes: Back (`state.canGoBack`),
  Forward (`state.canGoForward`), Reload, the editable `OmniboxBar`
  (live URL, lock icon for https), tab count, menu. Home stays as
  the first icon (NeoDM home is a real destination). The progress
  bar under the toolbar stays (real `pageProgress`). The media FAB
  stays (real detected-media count).

### A5. Shortcut row cut-off

- End padding on the horizontal shortcut row so the last tile
  (SourceForge) is fully visible instead of clipped at the edge.

## 5. Phase B — GeckoView engine swap

- **B1. Dependencies:** Mozilla Maven repo in `settings.gradle.kts`;
  `geckoview = "161.0.20261118180411"` pinned in
  `gradle/libs.versions.toml`; `implementation(libs.geckoview)` in
  `:feature-browser` (and in `:app` only if the host needs the View
  class on its classpath — the host uses the engine's `viewFor`,
  so `:app` should NOT need the dep; verify at build time).
  CameraX + ML Kit pins for A2 live in the same catalog.
- **B2. `GeckoViewEngine : BrowserEngine`** (`:feature-browser`):
  `openTab` / `loadUrl` / `goBack` / `goForward` / `reload` /
  `findInPage` (Gecko `Finder`) / `setDesktopMode` (user-agent
  override via `GeckoSessionSettings`; the desktop UA string is
  moved from `SystemWebViewEngine.DESKTOP_USER_AGENT` to a shared
  constant) / `suspendTab` / `closeTab` / `restoreTab` (session
  destroy/recreate + `TabManager` state; snapshot via
  `GeckoSession.capturePixels` where available) /
  `setDownloadListener` (`ContentDelegate.onExternalResponse` →
  `BrowserDownloadListener` + `CaptureSink` via
  `DownloadCapture.assembleCapture`) / `sniffedMedia` (extension
  observations → `MediaSniffer`) / `extractLinks` (extension content
  script, 10 s timeout, empty on failure — same contract as today)
  / `cookiesFor` (extension `cookies` API, null when unavailable).
  Navigation/progress/title flow through the delegates into
  `TabManager` + `TabRepository` (nullable) + a progress/title
  callback the host observes (the engine exposes
  `onProgress: (tabId, progress) -> Unit` and
  `onTitle: (tabId, title) -> Unit` hooks — the UI's live progress
  bar and tab titles depend on them).
- **B3. Extension `neodm-bridge`** (assets):
  `manifest.json` (permissions: `webRequest`,
  `webRequestBlocking`, `cookies`, `<all_urls>`), `background.js`
  (webRequest observer + blocklist, native messaging port),
  `content.js` (link harvest on demand). Installed from the bundled
  asset at runtime creation. The blocklist is sent from native once
  at startup (the `AdBlocker` host set as JSON) and re-sent when the
  toggle/list changes. The extension never fetches code and never
  sends data anywhere except the native port.
- **B4. Host swap:** `NeoBrowserHost` drives `GeckoViewEngine`
  (main process, `tabRepository = null`); `NeoBrowserPage` hosts the
  engine's `GeckoView` via `AndroidView` (`viewFor(currentTabId)`).
  `clearBrowsingData` uses `GeckoRuntime.storageController`
  (cookies/cache/storage) instead of `CookieManager`/`WebStorage`.
  HTTPS-only upgrade stays (`WebPlatform.httpsOnlyAction`) — applied
  in the navigation delegate's load-request hook.
- **B5. Retirement:** delete `SystemWebViewEngine.kt`,
  `Incognito.kt`'s WebView profile machinery (replaced by Gecko
  private sessions), `BrowserProcess.ensureDataDirectorySuffix`'s
  WebView call, the in-process WebView in `NeoBrowser.kt`, and the
  `androidx.webkit` dependency (once nothing references it). Update
  `BrowserArchitectureTest` to the new rule (Section 3). Update the
  engine tests that construct `SystemWebViewEngine` to construct
  `GeckoViewEngine` (or delete them where the WebView behaviour they
  proved has no Gecko equivalent — recorded per test, never silently
  dropped).

## 6. Files to change

| Area | Files |
|---|---|
| Spec | `specs/013-proper-browser/spec.md` (this file) |
| Build | `settings.gradle.kts` (Mozilla repo), `gradle/libs.versions.toml` (geckoview 161.0.20261118180411, camerax, mlkit pins), `feature-browser/build.gradle.kts` (geckoview), `app/build.gradle.kts` (camerax, mlkit, datastore-preferences if not present) |
| Phase A UI | `app/.../com/neodm/ui/screens/BrowserScreen.kt` (OmniboxBar use, "N" → AI, shortcut row padding), `app/.../com/neodm/ui/screens/OmniboxBar.kt` (new), `app/.../com/neodm/ui/screens/Overlays.kt` (PageOverlay toolbar, TabSwitcher search/toggle/cards), `app/.../com/neodm/ui/screens/QrScanner.kt` (new), `app/.../com/neodm/ui/screens/ShortcutEditor.kt` (new sheet), `app/.../com/neodm/ui/model/NeoState.kt` (session history, custom shortcuts, qrScannerOpen, omnibox state), `app/.../com/neodm/neo/ShortcutStore.kt` (new, DataStore), `app/.../com/neodm/ui/NeoDmApp.kt` (scanner overlay host) |
| Phase B engine | `feature-browser/.../browser/GeckoViewEngine.kt` (new), `feature-browser/.../browser/NeoDmBridge.kt` (new, extension messaging), `feature-browser/src/main/assets/neodm-bridge/*` (new extension), `feature-browser/.../browser/BrowserEngine.kt` (add `viewFor` — GeckoViewEngine only; documented as engine-specific), `app/.../com/dreamsofts/neodm/neo/NeoBrowser.kt` (host swap, WebView deleted), `feature-browser/.../browser/Incognito.kt` (Gecko private sessions), `feature-browser/.../browser/BrowserProcess.kt` (WebView call deleted) |
| Retirement | delete `feature-browser/.../browser/SystemWebViewEngine.kt`; update `BrowserArchitectureTest.kt`; remove `androidx.webkit` dep; update engine tests |
| Tests | `feature-browser/src/test/.../OmniboxTest.kt` (existing, keep green), new `GeckoViewEngineTest.kt` (fake-free JVM tests where possible — session/delegate logic via fakes; the live GeckoView is on-device only, stated), `app/src/test/.../OmniboxBarTest.kt` (resolve + suggestion ranking), `app/src/test/.../ShortcutStoreTest.kt` (DataStore, Robolectric if needed) |

## 7. Verification (delta only)

- Local compile green: `:app:compileDebugKotlin` +
  `:feature-browser:compileDebugKotlin` (minimum). No full gate.
- Run the browser-related unit tests that exist
  (`:feature-browser:testDebugUnitTest` — Omnibox, AdBlocker,
  MediaSniffer, TabState, BrowserArchitecture) and the new tests.
  A live GeckoView render is on-device only (owner's Poco M3) —
  the compile + unit tests prove the wiring, not the render.
- Release APK size is measured by the parent on the VPS build;
  the 100 MB budget is checked there. Locally, report the debug
  APK size delta and the GeckoView native-lib sizes as the
  estimate.
- Owner phone verdict (Poco M3): omnibox stays in place with
  suggestions; every button does its named job; QR scan opens a
  real page; shortcuts persist; tabs switch/close like Chrome;
  pages render on Gecko (no WebView).

## 9. Bug 4 — Launcher logo + splash screen (owner, 2026-11-30 14:45 PKT)

The app had NO launcher icon (no `android:icon`, no mipmap folders —
the launcher showed Android's default robot) and NO splash screen.
Both ship in the same APK as the browser.

- **F1 — Launcher icon:** adaptive icon
  (`mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_round.xml`):
  cream background (`#F5F1EA`) + foreground vector
  (`drawable/ic_launcher_foreground.xml`) — an ink (`#15110F`)
  rounded tile with a bold geometric orange (`#F2501B`) "N" (the
  NeoDM mark, the same "N" as the browser top bar). Legacy PNGs in
  `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/` (`ic_launcher.png` +
  `ic_launcher_round.png`, rendered from the same design). `android:icon`
  + `android:roundIcon` set on `<application>`. Brand colours in
  `res/values/colors.xml` (mirroring the Compose tokens). No logo image
  was supplied — the mark is the wordmark (vector); if the owner sends
  a logo image, swap it in. (minSdk is 29, so the adaptive icon covers
  every device; the PNGs are the legacy fallback.)
- **F2 — Splash screen:** Android 12 SplashScreen API
  (`androidx.core:core-splashscreen` 1.2.0, verified latest/release on
  Google Maven 2026-11-30). `Theme.NeoDM.Splash` (parent
  `Theme.SplashScreen`, cream background, the "N" foreground as the
  animated icon, icon background cream, 1000 ms max duration,
  post-theme `Theme.NeoDM`) set on MainActivity in the manifest;
  `installSplashScreen()` in `MainActivity.onCreate` before
  `super.onCreate()`. No keep-on-screen condition, no delay, no loading
  bar, no extra text — it shows only for the natural cold-start time
  (the <1.5 s bar is the startup time, not a timer).

## 10. Phase A5 — Everything missing (owner order 2026-11-30 15:31 PKT)

"Add kro jo ni hai, mujy completely chrome jesa chahiye sb features
aur look ui ux." The browser must be completely Chrome-like — all
features and the look/UI/UX — while keeping the NeoDM tokens (cream,
ink, orange, Geist) so it still reads as NeoDM, not a Chrome clone.

### A5.1 QR scanner + shortcut editor (already built in Phase A)
- The QR scanner (CameraX + ML Kit, `QrScanner.kt`) and the shortcut
  editor (`ShortcutEditor.kt` + `ShortcutStore`) are the A2 items;
  A5 confirms them as required, not optional. Both are wired in
  `NeoDmApp` + `MainActivity`.

### A5.2 Bookmarks
- **Store:** `:app` DataStore `BookmarkStore` (same pattern as
  `ShortcutStore`): `[{url, title, addedAt}]`, newest first.
  Deliberately NOT `browser.db`: the `BookmarkDao` lives in
  `browser.db` (the `:browser` process only) and production code
  never writes to it (verified 2026-11-30). The real browser runs in
  the main process, so the app's own store IS the bookmark store.
- **UI:** the omnibox (page variant) has a bookmark star — orange when
  the current page is saved, muted when not; tapping toggles it. The
  menu has a star RoundAction (same toggle) and a "Bookmarks" row.
  The Bookmarks screen (`BrowserLibrary.kt`) lists the saved pages
  (host letter, title, URL); tap opens the page in the current tab;
  the trash button deletes that bookmark. Empty state when none.
- **State:** `NeoState.bookmarks` + `bookmarksOpen` + `isBookmarked` +
  `addBookmarkCurrent` / `removeBookmark` / `toggleBookmarkCurrent`
  (returns true when now saved) + `onBookmarksChange` hook (the
  coordinator persists via BookmarkStore).

### A5.3 History
- **Store:** `:app` DataStore `HistoryStore` (same pattern):
  `[{url, title, visitedAt}]`, newest first, capped at 100.
  Deliberately NOT `browser.db`: the `HistoryDao` lives in
  `browser.db` and production code never writes to it (verified
  2026-11-30 — the DAO is only read by the old omnibox suggestions).
  The AIDL bridge (`IBrowserService`) has no history query and would
  return an empty list even if it did — the store is empty. The
  History screen therefore reads the app's own persistent history,
  recorded by the host on every page load (`NeoState.recordVisit`
  appends to both the session list and the persisted list). If the
  browser process ever starts writing history, the bridge is the
  integration point — not a second store.
- **UI:** the menu has a "History" row. The History screen
  (`BrowserLibrary.kt`) lists the visited pages (host letter, title,
  URL); tap opens the page; the trash button deletes that entry; a
  "Clear all" button clears the whole history. Empty state when none.
- **State:** `NeoState.history` + `historyOpen` + `setHistory` +
  `deleteHistoryEntry` + `clearHistory` + `onHistoryChange` hook
  (the coordinator persists via HistoryStore).

### A5.4 Tab groups
- **Engine:** `TabManager.setGroup(tabId, groupId)` already exists
  (the tab's `groupId`); the engine's `setGroup` is exposed through
  `BrowserHostBridge.setTabGroup`. The menu's "Add tab to new group"
  already created a group at the engine level but the group was
  invisible — no name, no colour, no way to see or change it.
- **Groups (UI):** `NeoState.tabGroups` (the group's display metadata:
  `{id, name, colorHex}` — "Group 1", "Group 2", … + a NeoDM accent
  palette, cycled). `createTabGroup()` (menu) and
  `createGroupForTab(engineTabId)` (picker) create a group and assign
  the tab; `moveTabToGroup(engineTabId, groupId?)` moves it;
  `removeTabGroup(groupId)` ungroups its tabs and drops the group.
- **UI:** the TabSwitcher shows group sections — a full-width header
  (colour dot + name + count + ungroup button) followed by that
  group's tabs, in both grid (header spans 2 columns) and list view;
  ungrouped tabs follow under an "Other tabs" header when a group
  exists. Long-pressing a tab card opens the group picker sheet
  (`GroupPicker.kt`): "New group", the existing groups (current one
  checked), "No group" (when the tab is grouped).

### A5.5 Find in page
- **Engine:** `BrowserEngine.findInPage(tabId, query)` now observes
  the Gecko `FinderResult` and reports it through a new
  `GeckoViewEngineListener.onFindResult(tabId, current, total, found)`
  (current = 1-based match, total = matches on the page, found =
  false when the query has no match). New engine methods
  `findNext(tabId)` / `findPrevious(tabId)` (re-issue the last query
  with the forward/backwards flag) / `clearFind(tabId)` (clears the
  highlight, forgets the query). The last query is kept per tab
  (`lastFindQuery`). Verified against the 161 AAR: `SessionFinder
  .find(String, int)` returns `GeckoResult<FinderResult>` with
  `found/wrapped/current/total/searchString/flags/linkUri/clientRect`,
  and the flags `FINDER_FIND_FORWARD/BACKWARDS` +
  `FINDER_DISPLAY_HIGHLIGHT_ALL` exist.
- **UI:** the menu has a "Find in page" row. The find bar
  (`FindBar.kt`) sits under the page toolbar while `state.findBarOpen`:
  a text field (live search on every keystroke), the real match count
  ("3/12", or "No results"), up/down chevrons (previous/next match),
  X (closes the bar and clears the highlight). Enter goes to the next
  match.
- **State:** `NeoState.findBarOpen/findQuery/findCurrent/findTotal/
  findFound` + `openFindBar/findInPage/findNext/findPrevious/
  closeFindBar/onFindResult`. The host delegates to the engine for the
  current tab and forwards `onFindResult` to the state.

### A5.6 Chrome look / UI / UX
- The browser's look follows Chrome — the omnibox style, the tab
  switcher (grid of tab cards), the menu layout, and the toolbar —
  while keeping the NeoDM tokens. Concrete Chrome-like elements in
  this spec: the editable omnibox with inline suggestions (A1), the
  tab switcher grid/list toggle + real tab cards (A3), the menu with
  the top action row + grouped rows (A2/A5), the page toolbar (A4),
  the find bar (A5.5), the bookmark star in the omnibox (A5.2), the
  tab-group sections in the switcher (A5.4). No Chrome branding, no
  copied Chrome assets — the NeoDM tokens and the "n" mark keep it
  NeoDM.

### A5.7 Files (new / changed for A5)
- New: `app/.../neo/BookmarkStore.kt`, `app/.../neo/HistoryStore.kt`,
  `app/.../screens/BrowserLibrary.kt` (Bookmarks + History screens),
  `app/.../screens/FindBar.kt`, `app/.../screens/GroupPicker.kt`.
- Changed: `app/.../model/NeoState.kt` (bookmarks/history/groups/find
  state + `TabGroup`), `app/.../neo/NeoBrowser.kt` (host: `setTabGroup`,
  `findInPage/findNext/findPrevious/clearFind`, `onFindResult`),
  `app/.../ui/NeoDmApp.kt` (hosts the 3 new overlays),
  `app/.../MainActivity.kt` (loads + persists BookmarkStore /
  HistoryStore), `app/.../screens/Overlays.kt` (menu rows + star,
  TabSwitcher group sections, TabCard/TabRow long-press),
  `app/.../screens/OmniboxBar.kt` (bookmark star, page variant),
  `app/.../components/Icons.kt` (Bookmark, ChevronUp, ChevronDown,
  Search), `feature-browser/.../BrowserEngine.kt` + `GeckoViewEngine.kt`
  (findNext/findPrevious/clearFind, onFindResult).

## 11. CompileSdk 37.2 (GeckoView 161 requirement, resolved 2026-11-30)

- The GeckoView 161 AAR's metadata requires `minCompileSdk=37`,
  `minCompileMinorSdk=2` (verified by reading the AAR's
  `aar-metadata.properties`), and `androidx.core:core(-ktx) 1.19.1`
  needs compileSdk 37+. The project was on compileSdk 36, so
  `:app:checkDebugAarMetadata` failed.
- **Fix:** `compileSdk = 37` + `compileSdkMinor = 2` in both
  `build-logic/.../neodm.android.application.gradle.kts` and
  `.../neodm.android.library.gradle.kts` (AGP 9.5.3 exposes
  `compileSdkMinor`). `targetSdk` stays 36 — compileSdk (what we
  compile against) and targetSdk (runtime behaviour) are independent.
- **Platform install:** `platforms;android-37.2` was NOT installed and
  the stable repository XML has no 37.x platform. `sdkmanager`
  could not fetch it — its JVM HTTP CONNECT tunneling fails in this
  VM (`NoSuchElementException` in `HttpURLConnection.doTunneling0`;
  curl through the same proxy works). Installed manually: downloaded
  `platform-37.2_r02.zip` (68 MB, HTTP 200) with curl and unzipped it
  into `~/Android/sdk/platforms/android-37.2/` (flattened the zip's
  top-level `android-37.2/` dir). Verified: `android.jar` present,
  `build.prop` shows `sdk=37`, `sdk_full=37.2`, `release=17`.
  After the install, `:app:checkDebugAarMetadata` PASSED.
- **The VPS needs the same platform.** The parent's VPS release build
  will fail the same AAR check unless `platforms;android-37.2` is
  installed there too — the VPS has direct internet (no egress
  proxy), so `sdkmanager "platforms;android-37.2"` should work there.
  Recorded here so the parent does not hit it cold.
- **Note:** `platforms;android-37` (no minor) does NOT satisfy the
  AAR — minor 2 is required. Do not "simplify" the compileSdk back
  to 36 or 37.0.

## 13. APK size — MEASURED (the 100 MB budget is not achievable)

- **Measured 2026-11-30 (debug APK, this VM):** `:app:assembleDebug`
  produced `app-debug.apk` = **674,968,051 bytes (~675 MB)**. Its
  composition (measured from the APK zip): arm64-v8a `.so` 186.7 MB,
  armeabi-v7a `.so` 144.0 MB, **x86_64 `.so` 207.0 MB** (debug only —
  the release excludes x86_64), DEX 118.0 MB (28 files, unshrunk
  debug dex), resources 2.3 MB. `libxul.so` alone: arm64 154.8 MB,
  armeabi 118.3 MB, x86_64 167.7 MB.
- **Release estimate (from the measured `.so`):** the release
  (arm64-v8a + armeabi-v7a, R8 full mode + shrinkResources) will be
  **~355–360 MB** — the `.so` files (330.7 MB, stored uncompressed;
  verified: alpha.2's `.so` have compress ratio 1.00) do not shrink
  under R8, and only the DEX (~118 MB debug → ~15–25 MB release)
  shrinks. Arm64-only would be **~215 MB**.
- **The 100 MB budget is not achievable with GeckoView 161.**
  `libxul.so` alone (155 MB arm64) exceeds the whole budget. The
  earlier estimate in this spec / the bug list (45–100 MB) was wrong
  — it came from a Capacitor write-up that quoted a compressed /
  older figure. No trimming closes the gap (channel choice, ABI
  exclusions, R8 all help only at the margins; even arm64-only is
  2× over). **The owner must decide before the Beta release build:
  accept a ~200–360 MB APK, ship arm64-only (~215 MB), or reconsider
  the engine. Do NOT ship a ~356 MB APK silently.** The parent
  raises this with the owner; the VPS release build confirms the
  exact release number.

## 14. Honest gaps (known before building)

- A live GeckoView render cannot be proven in this VM (no device /
  emulator) — compile + unit tests + the owner's phone are the proof.
- `browser.db` history/bookmarks remain `:browser`-process-only;
  the main-process omnibox suggests from the session history and
  shortcuts only. Full cross-process history suggestions need the
  browser-process bridge (a separate feature, not this spec).
- The extension's `cookies` answer and link harvest depend on the
  extension being installed; if installation fails, both degrade to
  empty/null (same as today's WebView fallbacks) and the failure is
  logged, never faked.
- GeckoView follows Firefox's 4-week releases; the pin
  `161.0.20261118180411` must be reviewed on the same quarterly
  cadence as the MCP-SDK pin (next review 2027-02-28).
- **Local environment note (2026-11-30):** the first GeckoView
  download failed — the egress proxy's TLS-intercept CA had rotated
  (the CA in the JDK cacerts, fingerprint `02:50:81:…`, no longer
  matched the proxy's current CA, fingerprint `A7:A3:68:…`), so the
  Gradle daemon rejected `dl.google.com` with a PKIX error and never
  reached `maven.mozilla.org`. Fixed by importing the proxy's current
  CA into `~/.local/jdk17/lib/security/cacerts` (alias
  `hatch-egress-ca-current`) and restarting the daemon. `maven.mozilla
  .org` and `repo.maven.apache.org` are NOT TLS-intercepted (real
  Amazon certs) — only Google hosts are. If a future dep download
  fails the same way, re-check the proxy CA fingerprint first.
- The MCP browser tools are not wired to the live engine yet
  (named follow-up, §3).
- Per-site ad-blocker exemptions ride the extension via `originUrl`;
  the exemption set is built incrementally as sites are visited
  (the DAO has no "all exempt hosts" query).
- GeckoView has no text-zoom or per-site third-party-cookie setting
  on the session — those two `site_settings` rows are read but not
  applied (recorded gap, not faked).
- No permission-prompt or file-chooser UI exists yet (no
  `PromptDelegate` / `PermissionDelegate` set) — Gecko's default is
  to deny/ignore them. A page that needs camera/mic/geolocation or
  shows `alert()` will not prompt.
