# Spec 019 — Fulguris fork (proven browser core + Chrome-like UI)

**Goal:** the NeoDM browser runs on Fulguris's proven browser core and
looks like Chrome — the owner's three Chrome screenshots are the UI
spec. The fork replaces our unproven browser core; the Chrome UI is
built on top of it in Compose.

**Decision (owner, 2026-12-01 10:04 PKT):** FORK Fulguris. The owner
stopped the spec 018 rebuild ("Kaam roko pehle decide krlen") and
asked whether Fulguris's UI can be modified — YES, it is open source
(MPL-2.0 / CPAL-1.0), full control over layouts, toolbar, tabs and
colours. Spec 018 (rebuild our UI, no fork) is CANCELLED.

**References:**
- Owner's Chrome screenshots (the UI target):
  `workspace/user/files/315747_3_49ty.jpg` (NTP),
  `315748_2_qp7y.jpg` (omnibox suggestions),
  `315749_1_m7vl.jpg` (tab switcher).
  Rejected Beta.2 home: `315746_0_th6q.jpg`.
- Fulguris source (read-only study copy, NOT yet in the project):
  `~/workspace/research_notes/fulguris/` — clone of
  Slion/Fulguris at Release **v2.1.3** (commit 4bd2882), 352 Kotlin
  files under `app/src/main/java/fulguris/`.
- Core-architecture report: `specs/016-beta-browser-fix/fulguris-core-architecture.md`.
- Fulguris house rules (read): `research_notes/fulguris/AGENTS.md`
  (Kotlin + Gradle + Hilt + RxJava + DataBinding; repro-first;
  device tests under `scripts/tests/`).
- Spec 018 (`specs/018-chrome-browser/spec.md`) — the Chrome UI
  design (NTP, omnibox suggestions, grid switcher). Spec 019
  reuses that UI design and swaps the engine core underneath it.

## §0 Security gate — OWNER GO-AHEAD REQUIRED (T00)

The fetched Fulguris source tripped an execution-risk check: the
content can run code during ordinary processing (build scripts,
Gradle plugins, hooks). Therefore:

- **No Fulguris file is copied into the project, and nothing of
  it is built, until the owner explicitly approves in chat.**
- Reading the source (plain file viewing) to write this spec is
  allowed and is all that has happened so far.
- The owner must say in plain words to go ahead with copying the
  forked core into the project. Until then, spec 019 stays a
  plan — no integration work runs.

## §1 What we fork (the core)

Read from the v2.1.3 source (package `fulguris.*`):

1. **`TabsManager`** (`browser/TabsManager.kt`, ~1066 lines) —
   `@Singleton`, `@Inject`, holds all `WebPageTab`s, tracks the
   current tab, creates/deletes/restores/switches tabs and
   sessions. Its constructor dependencies come with it:
   `Application`, `SearchEngineProvider`, the page initializers
   (`HomePage`, `IncognitoPage`, `BookmarkPage`, `HistoryPage`,
   `DownloadPage`, `NoOp`, `Tab`), `UserPreferences` (the subset
   the core reads), `SessionsManager`, `SslState`.
2. **`WebPageTab` + `WebViewEx`** (`view/WebViewEx.kt`, 321 lines;
   `view/WebPageTab.*`) — `WebViewEx` is a `WebView` subclass
   (nested-scroll detection, `lateinit var proxy: WebPageTab`).
   The WebView is a View, so Compose hosts it via `AndroidView`
   (as our current engine does).
3. **Download hand-off** — `LightningDownloadListener.kt`,
   `download/DownloadHandler.java`, `js/BlobDownload.kt`
   (blob: capture). The hand-off is **rewired to NeoDM's engine**
   (`addDownload`) instead of Android's DownloadManager.
   Cookies / referer / user-agent travel from the WebView session
   into the download request (the 1DM/Fulguris shape).
4. **Ad-block** (`adblock/` + `database/adblock/`) — the
   `shouldInterceptRequest` lists the core already uses.
5. **Favicon** (`favicon/`) — the NTP shortcuts and the switcher
   need real favicons, not first-letter circles.

## §2 What we do NOT fork

- The whole `WebBrowserActivity` (and its insets/new-intent
  splits) — we keep our Compose app, our bottom nav
  (Browser / Downloads / Settings) and our single persistent
  browser screen. Fulguris's Activity is not embedded.
- Fulguris's settings UI, its NTP/start page, its tab drawer,
  its download UI (we keep our Downloads screen + NeoDM engine),
  its history/bookmark databases (our `BrowserDb` already holds
  history; reuse it — do not import Fulguris's databases unless
  the core requires them).
- The TV cursor component (`cursor/`, `CursorController`) — TV
  only, not needed on the owner's phone.
- Fulguris's device-test suite (`scripts/tests/`) and its
  `scripts/tools/` build tooling — we do not run them (they need
  adb devices we do not have, and the security gate covers
  running foreign scripts).

## §3 Integration shape

1. A new Gradle module **`:fulguris-core`** holds the forked core
   classes, re-packaged under `com.dreamsofts.neodm.fulguris`
   (so the fork is marked and cannot clash with Fulguris's own
   package). Only the classes in §1 (plus the smallest set of
   helpers they need) are copied — not the whole 352-file app.
2. **Hilt:** `TabsManager` is already `@Singleton @Inject`; our
   app already uses Hilt, so the module provides it through a
   Hilt module. The core's dependencies (initializers,
   `UserPreferences` subset, `SessionsManager`,
   `SearchEngineProvider`) are forked alongside or adapted to
   our equivalents — whichever is smaller; the lane records the
   choice per dependency in the spec's implementation notes.
3. **RxJava / DataBinding:** Fulguris uses both. The forked core
   must not drag them in: the lane strips RxJava/DataBinding
   usage from the forked classes (replace with coroutines/Flow,
   as our codebase already does) or, if a class cannot be
   stripped cheaply, leaves it out and re-implements that piece.
   No new RxJava/DataBinding dependency is added to the app.
4. **License / attribution:** keep the MPL-2.0 (and CPAL-1.0
   where it applies) header on every forked file; add a
   `NOTICE` + the `LICENSE-MPL-2.0` / `LICENSE-CPAL-1.0` files
   to `:fulguris-core`; credit "Based on Fulguris
   (Slion/Fulguris), MPL-2.0 / CPAL-1.0" in the app's About
   screen. This is a legal requirement of the licences, not
   optional.
5. **Our current engine is replaced, not kept alongside:**
   `SystemWebViewEngine` / `NeoBrowser` (spec 015/016) are
   removed once the Fulguris core drives the browser. One
   engine, not two. The old engine's tests are retired with it
   (their coverage moves to the new core's tests).

## §4 Chrome-like UI on top (Compose) — spec 018's UI, new core

The UI is spec 018 §1–§3, unchanged in design, now driven by the
Fulguris core instead of our engine:

1. **NTP:** top row (Home, avatar "N" opening the Neo AI panel,
   tab-count number only, menu — no omnibox in the top row);
   modest neoDM wordmark (Chrome-logo proportions, not the 56sp
   giant); ONE hero omnibox, placeholder "Search Google or type
   URL"; pills "AI Mode" (opens Neo AI panel) + "Incognito";
   "Page grabber" REMOVED from the NTP; shortcuts with REAL
   favicons (fallback first-letter circle only when unknown);
   Discover feed = recent history from `BrowserDb` with a
   loading spinner and an honest empty state (never fake).
2. **Omnibox suggestions:** dropdown with "Text you copied"
   (clipboard), history rows (clock/favicon + ↖ arrow to fill),
   Google Suggest completions (debounced, silent on failure).
   Row tap navigates the current tab in place.
3. **Grid tab switcher with live previews:** replaces the drawer
   (already deleted in spec 018's plan). Header ("+" new tab,
   count chip, grid/list toggle, overflow), "Search your tabs",
   inactive-items group (no navigation in 7 days, `lastUsedAt`
   per tab), 2-column grid of cards with live preview bitmaps.
   **Fulguris has NO live previews** (1DM does, via a bitmap
   cached to disk after page load) — so preview capture is our
   own: capture the tab's `WebViewEx` to a bitmap on page finish
   + on switch-away, cache to disk keyed by tab id; no preview
   yet → favicon + title on a neutral background, never fake.
4. **Functional flows** (reproduce first): omnibox submit
   navigates the current tab in place; search-result tap opens
   the SAME tab; `target=_blank` switches to the new tab;
   one omnibox per state; no duplicated "N".

## §5 What stays (our side)

- The NeoDM download engine, the Downloads screen, Settings
  (including the Debug logs section), the media-capture flow
  (top-right notification + editor dialog), the failed-load
  error page, the find bar, the QR scanner, site info, the
  search-engine picker, the app's bottom nav, the NeoDM theme
  (cream / ink / orange — Chrome's layout, our colours).

## §6 Verification (delta-only, owner's rule)

- New tests, by surface: the forked core's integration (tab
  create/switch/close, freeze/restore, download hand-off to
  our engine), the Chrome UI (NTP layout, suggestions,
  switcher + previews), the functional flows (§4.4).
- Do NOT re-run unchanged suites (panel, download, logs).
- Proof: `:fulguris-core` + `:feature-browser` + `:app` green
  on the changed surfaces, verified from JUnit XMLs on disk.
- Then a Beta build on the VPS for the owner's Poco M3 — the
  phone is the proof for the rendered browser.

## Implementation notes — fork set (recorded 2026-12-01)

Source: Slion/Fulguris Release v2.1.3 (commit 4bd2882), read-only
study copy at `~/workspace/research_notes/fulguris/`. Only `.kt` /
`.java` sources were copied, by reading them as text and writing
re-packaged versions; no build scripts, Gradle files, hooks or
binaries. Every forked file keeps its MPL-2.0 / CPAL-1.0 header.

### Forked (verbatim apart from package, imports, Timber → FulgurisLog)
`Capabilities`, `constant/Constants`, `ssl/SslState`,
`view/NewTabPosition`, `view/LayerType`, `view/RenderingMode`,
`browser/sessions/Session`, `browser/RecentTabsModel`,
`browser/SessionsManager`, `browser/TabModel`,
`view/TabInitializer` (home/incognito factories are NoOp — the
host shows the Compose NTP), `utils/UrlUtils`,
`adblock/AdBlocker`, `adblock/NoOpAdBlocker`,
`view/WebPageHeader`, `view/webrtc/WebRtcPermissionsModel`,
`view/webrtc/WebRtcPermissionsView`,
`extensions/PermissionRequestExtensions`,
`utils/SessionRecovery`, `favicon/UriExtensions`,
`extensions/AnyExtensions`, `extensions/CloseableExtensions`,
`extensions/BitmapExtensions`, `utils/Color`,
`extensions/ContextExtensions`.

### Adapted (same behaviour, reworked for the host / coroutines / no RxJava)
- `browser/TabsManager` — host via `FulgurisHost` (no Activity,
  no `SearchEngineProvider`, no `Component` lifecycle base);
  `maxTabCount` replaces `Entitlement`/`Sponsorship`.
- `view/WebPageTab` — host passed in; theme-color, console
  tracking, network hint and toolbar hide-on-scroll dropped.
- `view/WebViewEx` — JS bridges report to the host (no dialogs /
  snackbars / Activity casts); plain programmatic constructor.
- `view/WebPageClient`, `view/WebPageChromeClient` — prompts,
  auth, SSL, geolocation, WebRTC, file chooser, fullscreen and
  windows all go through `FulgurisHost`.
- `utils/IntentUtils` — Context-based, no Activity extensions.
- `utils/UserAgent` — from `UserPreferencesExtensions.kt`
  (engine-version + reduced client hints only; the UA-choice
  switch lives in the host's prefs).
- `utils/FileUtils`, `utils/DrawableUtils` — Kotlin ports of the
  parts the core uses (bundle IO, letter images); crash-log
  helpers not carried over. `extensions/ViewExtensions` —
  `removeFromParent()` only.
- `download/FulgurisDownloadListener` — Fulguris's mechanisms,
  NeoDM's destinations (host hand-off, no DownloadManager).
- `favicon/FaviconModel` — RxJava → coroutines; no Palette
  (dominant colour via a manual downscale + histogram).
- `js/JsScripts` — the 6 page JS files embedded byte-exact as
  Kotlin raw strings (generated by `/tmp/gen_js_scripts.py`).

### New (ours, no Fulguris original)
`FulgurisHost` (replaces the 292-line Activity-shaped
`WebBrowser`), `FulgurisCorePreferences`, `DomainSettings`,
`download/BrowserDownloadRequest`, `view/LongPressAction`,
`browser/TabPreviewStore` (live previews — Fulguris has none),
`utils/FulgurisLog` (Timber replacement), `adblock/ListAdBlocker`
(label-walk blocking over NeoDM's own host list).

### Deliberately NOT forked
`Entitlement`/`Sponsorship` (no paid tier), the HTML home-page
factories, the vendored Yuzu ad-block engine (`jp/hazuki/`),
userscripts, the proxy/network engine, the Android TV cursor,
`ThemeColor.js` (toolbar theme-color adaptation dropped),
`onCreateWindow` returning true unconditionally (the wart is
NOT copied — `FulgurisHost.onCreateWindow` returns Boolean).

### NeoDM adaptations to the fork (per-tab incognito)
Fulguris's incognito was a GLOBAL mode (the whole Activity was
incognito or not); NeoDM's is PER TAB. Three `TabsManager`
changes follow from that (2026-12-01):
- `saveIfNeeded()` no longer returns early when the host reports
  incognito — that would lose the normal tabs whenever an
  incognito tab is current.
- `saveCurrentSession()` persists only non-incognito tabs
  (re-indexed sequentially); incognito URLs never reach disk.
- `deleteTab()` adds to Recently closed only for non-incognito
  tabs; closing an incognito tab leaves nothing recoverable.
`host.isIncognito()` therefore means "the NEXT tab created is
incognito" (one-shot request from the host, or the current tab
being incognito for a `target=_blank` spawn) — not "the app is
in incognito mode". At launch it is always false, so session
restore runs normally.

### Test-environment notes (2026-12-01)
- Core tests green: `:fulguris-core:testDebugUnitTest` — 40 tests,
  0 failures, 0 skipped (UrlUtils 15, ListAdBlocker 7,
  SessionsManager 6, DownloadListener 6, FaviconModel 4, TabModel 2).
- Robolectric 4.18.1 cannot see this library module's resources
  under AGP 9.5.3 (no merged manifest / resource APK is handed to
  it), so two small injectables exist for tests: `WebPageHeader`
  takes an optional `newTabTitle`, `WebPageTab` forwards it, and
  `FaviconModel.bookmarkColors` is settable (production loads both
  from resources; the static `WebPageHeader.defaultFavicon` is
  seedable the same way). `@Config(manifest=...)` was tried and
  does not resolve (Robolectric looks the manifest up on the
  classpath, not the filesystem).
- Real product fix found by the tests: `FulgurisDownloadListener`
  no longer asks `CookieManager` about non-HTTP URLs (blob URLs
  carry no cookies; the lookup can throw on some WebViews).
- `SessionsManager` creates no default session on fresh storage
  (the tab layer creates it on first save), and
  `isValidSessionName` rejects blank names and duplicates only —
  no character validation (inherited Fulguris behaviour).

### Host implementation notes — `FulgurisBrowserHost` (2026-12-01)
The `:app` host (`app/.../neo/FulgurisBrowserHost.kt`, replaces
`NeoBrowserHost`) implements `FulgurisHost` + `BrowserHostBridge` and
drives `TabsManager` instead of `SystemWebViewEngine`. The page is
`FulgurisBrowserPage.kt` (same `key(tabId, generation)` AndroidView
pattern, `BrowserPullToRefresh` reused, `NeoMediaSheet` moved verbatim).
- **Hilt deviation (T04):** `TabsManager` is NOT wired via Hilt. The
  tree's established pattern is direct construction in the host (the
  old host built the engine directly; no Hilt module provides it),
  and host↔manager is circular (`lateinit var host` set after
  construction — the same circle Fulguris solved with a global).
  `TabsManager` + `FaviconModel` + `SessionsManager` + `ListAdBlocker`
  are constructed directly in the host; no Hilt module.
- **Tab identity:** Fulguris `WebPageTab.id: Int` ↔ UI
  `engineTabId = id.toString()`. `setTabView` syncs pageUrl (blank
  URL = a `target=_blank` that has not committed yet — pageUrl is left
  alone, so the old page stays until the load lands), desktop mode
  (restored per tab on switch — an improvement over the old host,
  which reset it), canGoBack/Forward, UA; it captures the previous
  tab's preview (switch-away) and bumps `viewGeneration` when the
  same tab gets a new view object (renderer crash).
- **Persistence:** the core's session files (`SESSIONS` +
  `SESSION_<name>`) are the persistence; `TabStore` is read ONCE on
  first run (only when no Fulguris session exists) and cleared
  afterwards — the Beta.2 tabs import as `UrlInitializer` tabs (in
  reverse, because `AFTER_CURRENT_TAB` inserts after the current
  tab), incognito/profile + groupId carried over.
- **Recently closed is host-owned** (the core's stack has no tab
  ids): the host captures each tab's `Bundle` before deleting it, so
  restore-by-id is exact; capped at 25; incognito tabs never recorded.
- **Groups are host-owned** (`tab id -> groupId` map): the Fulguris
  core has no group field, so grouping is UI-side metadata until the
  core gains one.
- **Domain settings:** synchronous interface, suspend DataStore — the
  host keeps an in-memory cache (loaded at startup, refreshed on
  every write). New `site_launch_app` + `site_ssl_error` JSON maps in
  `BrowserPrefsStore`. `darkMode` = app theme (no per-site dark
  setting exists); `domStorageEnabled` = true always.
- **`TabsManager.moveTab(from, to)`** added to the core (the bridge's
  drag-reorder has no core API); the recent-tab indices are recomputed
  at the next save, so reordering cannot stale them.
- **JS dialogs keep the WebView default (system) behaviour** — the
  forked chrome client does not route them to the host, so the
  bridge's `answerJs*` methods are no-ops. This matches Chrome's own
  dialogs.
- **Session-restore race:** `initializeTabs()` calls `shutdown()`,
  which destroys any tab created before it — so the page shows a
  spinner until `tabsReady` (`ensureCurrentTab` returns -1 before
  init), and the host opens no tab before `setupTabs()` completes.
- **Download hand-off (T05):** `onDownloadRequested` → the editor
  with the request's filename/MIME/size (never `fileNameOf(url)` —
  the Content-Disposition filename survives) + `isBlob` /
  `correctedFileName`; confirm enqueues with referrer/page UA/
  sourceType=BROWSER (cookieRef stays null — the Phase 3.6 gap);
  blobs confirm via `onConfirmBlobDownload` → the tab's download
  listener reads the bytes (MediaStore) → toast "Saved <name>".
  The editor hides Folder/Parts for blobs and offers the corrected
  name as a chip. The Downloads-screen row for a blob is still a
  known gap (the engine has no completed-file registration).
- **Known liveness limits:** ad-block toggling applies to tabs
  created after the toggle (the core's client captures the AdBlocker
  at tab creation); a duplicated tab loads its URL fresh (history is
  not duplicated — the core has no duplicate API); remembered
  camera/mic grants are enforced by the core's in-memory model
  within the session (the prefsStore record is what the site-info
  sheet shows).
- **WebRTC / geolocation answers** go through the stored per-site
  grant first (a remembered ALLOW/DENY decides without asking);
  otherwise the dialog asks, and the Android runtime permission must
  also allow it before the page is granted. Geolocation clears a
  stored WebView grant when the Android permission is missing, so
  the prompt fires again instead of failing silently.
- **Tests:** `:fulguris-core` 40/40, `:feature-browser` 134/134
  (incl. the updated `BrowserArchitectureTest` — the webkit boundary
  is now `:fulguris-core` + `IncognitoManager` only),
  `FulgurisBrowserHandoffTest` replaces `NeoBrowserHandoffTest`
  (same legs, via the parent tab's `WebPageChromeClient`;
  the load is committed through `shouldInterceptRequest` +
  `onPageStarted`/`onPageFinished`, and a session-restore leg proves
  a frozen tab restores its WebView on foreground).
- **Test-environment note:** the full `:app:testDebugUnitTest` run
  dies on this VM when the Gradle daemon is OOM-killed (daemon
  disappeared, no test failure) — run the changed classes scoped
  (`--tests FulgurisBrowserHandoffTest, NeoStateBrowserTest,
  NeoStateDownloadEditorTest`) instead of the whole suite.
- **Two real bugs the handoff test found (fixed 2026-12-01):**
  (1) `WebPageTab.applyDarkMode` crashed tab creation: the
  `WebViewFeature.isFeatureSupported(ALGORITHMIC_DARKENING)` guard
  lies under Robolectric SDK 35 (returns true, the call throws
  `UnsupportedOperationException`) and can lie on an old device
  WebView too. Every WebSettingsCompat dark-mode call in
  `applyDarkMode` is now `runCatching`-guarded (darkening is
  best-effort theming and must never kill a tab); `setReducedClientHints`
  was already guarded. (2) Two hosts on one process crashed with
  `IllegalStateException: There are multiple DataStores active for
  the same file` — `BrowserPrefsStore`/`TabStore` built a fresh
  DataStore per construction, so Activity recreation (a second host
  while the first host's DataStore is still active) would crash on
  device too. Both stores now hold one DataStore per file for the
  whole process (companion-object cache keyed by the file path, so
  tests with their own files dirs still get their own DataStore).
  Same latent hazard exists in the other per-Activity stores
  (BookmarkStore, HistoryStore, ShortcutStore) — pre-existing, not
  caused by the fork, left for a later lane.
- **Test facts the restore leg pins down:** a restored tab is a new
  `WebPageTab` with a fresh id (the id is NOT persisted in the
  session — identity across a restore is by URL); a restored home
  tab is live at once (its initializer is not freezable), the
  current tab is live, other restored tabs are frozen until
  foregrounded.
- **Scoped `:app` result 2026-12-01:** `FulgurisBrowserHandoffTest`
  8/8 + `NeoStateBrowserTest` + `NeoStateDownloadEditorTest` = **30
  tests / 0 failures / 0 skipped**. T12 partial (core-integration
  half), T13 done for the host-swap surfaces.

## Chrome UI notes (spec 018 §1–§3, built 2026-12-01 — T08–T12 DONE)

- **NTP (`BrowserScreen.kt` reworked):** top row is Home + avatar
  "N" (Neo AI panel) + tab-count square (number only) + menu — no
  omnibox in the top row; modest 34sp logo; ONE hero omnibox
  (placeholder "Search Google or type URL"); pills "AI Mode"
  (`SubPage.Ai`) + "Incognito"; "Page grabber" REMOVED from the NTP
  (still in the overflow menu, `Overlays.kt:129`, and in the
  media-capture flow). The page toolbar keeps Home + Back/Forward +
  omnibox (lock) + tab-count + menu; the "N" is gone from the page
  toolbar (menu's "Neo AI" row only). The tab-count button is shared
  (`TabCountButton`, rounded square, number only).
- **Omnibox (`OmniboxBar.kt` reworked):** leading mark is "G" for
  Google (bold text, no circle — the old "n" duplicated the NTP
  avatar's "N"); other engines get the engine initial in the primary
  circle. Placeholder "Search <Engine> or type URL". Dropdown
  (Chrome's order): clipboard row ("Text you copied" + eye icon,
  read on focus, tap fills the field), history/shortcut rows (clock/
  star icon, ↖ arrow fills the query, row tap navigates the current
  tab), Google Suggest completions (`GoogleSuggest` object:
  `suggestqueries.google.com/complete/search?client=chrome`,
  250 ms debounce, Google engine only, any failure → no rows).
  With an empty query the history section shows the 5 most recent
  pages. `searchSuggestEnabled` (EngineSettings) is NOT consulted —
  it has no UI sync and defaults false, so gating on it would hide
  Suggest forever.
- **Shortcuts + Discover feed:** tiles show the real favicon via
  `NeoState.urlFavicons` (resolved lazily through the host's
  `FaviconModel` — `FulgurisBrowserHost.faviconForUrl`, wired in
  `MainActivity` as the `onRequestUrlFavicon` hook); the
  first-letter circle is only the while-loading fallback. Discover
  reads `state.history` (persisted); while `!historyLoaded` the card
  shows Chrome's spinner; empty history → honest "No recent pages
  yet". `NeoState.historyLoaded` is set by `setHistory`.
- **Grid switcher (new `TabSwitcherScreen.kt`, `TabDrawer.kt`
  DELETED to trash `20261201-065543-8b2ec0b137e44d99a13edc27a311d169`,
  expires 2026-12-31):** full-screen surface (back closes it via
  NeoDmApp's existing BackHandler); header "+" (new tab + NTP),
  count chip + grid/list toggle, menu; "Search your tabs" filters
  live; inactive group = not shown in 7 days (`BrowserTab.lastUsedAt`,
  stamped by the host in `setTabView`; 0 = never shown = just-used),
  collapsible; 2-column cards with the live preview from
  `state.tabThumbnails` (the host now publishes captures there via
  `publishPreview` on page finish + switch-away; a 0-size WebView
  captures nothing) or favicon + title on a neutral background —
  never a fake screenshot; current tab has the orange border.
  The drawer's **Recently closed** section moved into the switcher
  (below the grid, 5 most recent, tap restores + closes) — the
  menu's "Recently closed" row opens this screen now. Pure helpers
  `isInactiveTab` / `partitionTabs` / `filterTabs` are top-level and
  unit-tested.
- **Icons added to `NeoIcon`:** `Eye` + `ArrowUpLeft` (feather
  shapes, same hand-drawn path style as the enum — no new asset dep).
- **A–Z check (2026-12-01, code-level + tests):** navigation,
  tabs, omnibox, downloads capture + hand-off, find in page, QR
  scanner, site info, history, bookmarks, error page, incognito,
  back/forward — all route through the unchanged host/bridge paths
  (the UI rework touched only the presentation layer); the
  host-swap legs cover `target=_blank`, popup block, session
  restore/freeze, 404 page error, close/restore, `lastUsedAt`.
  Not provable under Robolectric (shadow WebView never navigates):
  real back/forward history steps, `find` result counting, and live
  preview bitmaps (0-size WebView captures nothing) — those need the
  owner's phone (T14).
- **Test facts the UI tests pin down:** `NeoState()` pre-seeds three
  demo tabs (ids 1–3) — test states must `tabs.clear()` first or
  lazy keys collide; a lazy grid does not compose off-screen items,
  so `performScrollTo` cannot find them — scroll by index
  (`performScrollToIndex` on a `testTag`ged grid) first; Google
  Suggest parsing needs the Robolectric runner (Android's `org.json`
  is a stub on the plain JVM); the dropdown's history row and the
  Discover feed row share the same title node — assert via
  `onAllNodesWithText(...)[0]` (dropdown first in tree order).
- **Scoped `:app` result 2026-12-01 (final): 78 tests / 0 failures /
  0 skipped** — `FulgurisBrowserHandoffTest` 9, `NeoStateBrowserTest`
  8, `NeoStateDownloadEditorTest` 14, `BrowserChromeUiTest` 4,
  `GoogleSuggestTest` 4, `TabSwitcherLogicTest` 4,
  `StoragePermissionGateTest` 13, `NeoStateLogTest` 6,
  `TransportAttributionTest` 16. `:fulguris-core` 40/40,
  `:feature-browser` 134/134. T08–T13 DONE; only T14 (Beta build on
  the VPS, parent-run) remains.
