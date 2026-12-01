# Fulguris core architecture — reference for NeoDM (spec 016)

Source: shallow clone of `Slion/Fulguris` (`main`, cloned 2026-12-01) at `/tmp/fulguris`.
Fulguris is the active Lightning Browser fork (MPL-2.0 / CPAL-1.0), Android System WebView,
Kotlin, Hilt + RxJava. All paths below are under `app/src/main/java/fulguris/`.

## Scope note — what was actually read

Fully read: `browser/TabModel.kt`, `browser/TabsManager.kt` (~1066 lines),
`browser/WebBrowser.kt` (interface), `browser/SessionsManager.kt`, `browser/tabs/TabsDrawerView.kt`,
`browser/tabs/TabsDrawerAdapter.kt`, `browser/tabs/TabViewState.kt`, `view/WebPageTab.kt`
(~1680 lines), `view/WebPageClient.kt` (through ~line 1100 of ~1260), `view/WebPageChromeClient.kt`
(~460 lines), `view/TabInitializer.kt`, `view/SearchView.kt` (through ~line 260),
`activity/MainActivity.kt`, `activity/WebBrowserActivity.kt` (first ~600 of 5890 lines),
`search/SearchEngineProvider.kt`, `utils/UrlUtils.kt`, `download/LightningDownloadListener.kt`,
`download/DownloadHandler.java`, `adblock/AdBlocker.kt`, `adblock/AbpBlockerManager.kt`
(first ~150 of ~480 lines), `settings/preferences/DomainPreferences.kt` (first ~160 of ~505 lines).

NOT read line-by-line: the middle of `WebBrowserActivity.kt` (its `setTabView` /
`onCreateWindow` / `setupToolBar` / `setupDrawers` / `doBackAction` implementations and the
search-box wiring), `WebPageClient.kt` lines ~1101–1260, `browser/tabs/TabsAdapter.kt`,
`browser/tabs/TabViewHolder.kt`, `view/WebViewEx.kt`, `view/PullRefreshLayout.kt`,
`browser/RecentTabsModel.kt`, `search/SuggestionsAdapter.kt`, the rest of
`AbpBlockerManager.kt` / `DomainPreferences.kt`. Where a mechanism is stated for those
parts, it is derived from the interface contract plus the classes that consume it, and is
marked as such below.

## TL;DR — the shape of the browser

One activity owns everything. `MainActivity` (normal) and `IncognitoActivity` (private) are
thin subclasses of the abstract `WebBrowserActivity`, which implements the `WebBrowser`
presenter interface. A `@Singleton TabsManager` owns the tab list and drives tab lifecycle;
each tab is a `WebPageTab` holding exactly one `WebViewEx` (created lazily for frozen tabs).
The activity shows only the current tab's WebView, in one of two `PullRefreshLayout`
containers (front/back, swapped for flicker-free tab switches). Navigation, tabs,
downloads, settings and sessions are all mediated through the `WebBrowser` interface, so
the clients (`WebPageClient`, `WebPageChromeClient`, `LightningDownloadListener`) never
touch the Activity directly. Tabs and sessions persist as Android `Bundle`s written to
files (`TAB_%05d` keys, temp → backup → rename). Downloads go to Android's
`DownloadManager`, with cookies / referer / user-agent copied from the WebView.

**Five things NeoDM should steal first** (details in each section):

1. The `TabInitializer` pattern — especially `ResultMessageInitializer` for
   `target=_blank` (this is the missing `onTabAdded` notification in spec 016 §4).
2. Frozen/lazy tabs: a tab is a model + optional `Bundle`; the WebView is created only
   when the tab goes foreground, and a crashed renderer refreezes the tab instead of
   losing it.
3. `smartUrlFilter` — one canonical URL-vs-search resolver returning `Pair(url, isSearch)`.
4. The tab drawer as a `TabViewState` list (title + favicon + theme colour + frozen flag),
   drag-reorder + swipe, scroll-to-current.
5. `DomainPreferences` override/local + parent-chain shape for per-site settings.

---

## 1. App structure

### Activities

| File | Role |
|---|---|
| `activity/MainActivity.kt` | Tiny. Extends `WebBrowserActivity`, `isIncognito() = false`, `updateCookiePreference` (`CookieManager.setAcceptCookie`), `onNewIntent` panic trigger → `panicClean()`, `updateHistory` → `addItemToHistory`. |
| `activity/IncognitoActivity.kt` | Same shape, incognito mode. **Incognito is a separate activity**, not a per-tab flag. |
| `activity/WebBrowserActivity.kt` | The real browser. Abstract, `@AndroidEntryPoint`, implements `WebBrowser`, **5890 lines**. |
| `activity/ThemedBrowserActivity.kt`, `ThemedActivity.kt` | Theme plumbing. |
| `activity/SplashActivity.kt`, `IntroActivity.kt`, `SettingsActivity.kt`, `ReadingActivity.kt`, `SelectBrowserActivity.kt`, `CodeEditorActivity.kt` | Splash, first-run terms, settings, reader mode, default-browser picker, userscript editor. |

### How the browser screen is composed (`WebBrowserActivity.onCreate`, first ~600 lines read)

- **DI first**: Hilt-injected `tabsManager`, `sessionsManager`, bookmark/history repos,
  `SearchEngineProvider`, `homePageFactory`, `incognitoPageFactory`, etc.
- **Back handling**: `OnBackPressedDispatcher` callback — if the search field is editing,
  `searchView.performBackAction()`; otherwise `doBackAction()`.
- **First-run gate**: `IntroActivity` if terms not accepted.
- **`lifecycle.addObserver(tabsManager)`** — the tab manager is a lifecycle observer
  (saves state on stop).
- **Exit cleanup on first start** (issue #106 — Android gives no reliable close signal,
  so cleanup runs at next launch).
- **`DataBindingUtil.setContentView(R.layout.activity_main)`** — `ActivityMainBinding`.
- **Two tab containers**: two `PullRefreshLayout` tab containers (front/back), swapped for
  flicker-free tab animations. Only the current tab's WebView is attached at any time.
- **`DrawerLayout`** — left drawer = tabs, right drawer = bookmarks (both as
  `BottomSheetDialog`s in some configurations; dismiss resumes the cursor controller).
- **Find-in-page bindings**: a `TextWatcher` on the find field calls `currentTab.find(...)`.
- **Volley request queue** for suggestions; **cursor controller** for D-pad/keyboard.
- **Incognito notification** when in private mode.
- **`tabsManager.iWebBrowser = this`**, **`tabsManager.closedTabs = RecentTabsModel()`**.
- **`initialize(savedInstanceState)`** then `updateConfiguration` →
  `setupDrawers`, `setupTabBar`, `setupToolBar`, `setupBookmarksView`, `setupPullToRefresh`
  (delayed 500 ms).
- **CPAL attribution snackbar** for non-Slion brands ("Powered by Fulguris").

### The presenter/controller layer — `browser/WebBrowser.kt`

`WebBrowser` is the interface the activity implements and everything else talks to. It is
the single decoupling point in the core. Key methods (full interface ~293 lines):

- Tab display: `setTabView(view, wasTabAdded, previousTabClosed, goingBack)`,
  `notifyTabViewRemoved/Added/Changed/Initialized`, `onTabChanged(aTab)`,
  `onPageStarted(aTab)`, `onTabChangedUrl/Icon/Title(aTab)`, `updateTabNumber`,
  `showNoTabs`, `closeBrowser`, `closeActivity(intent)`.
- Window events: `onCreateWindow(resultMsg: Message)`, `onCloseWindow(tab)`.
- Chrome: `setAddressBarText`, `getUiColor`, `isColorMode`,
  `changeToolbarBackground(favicon, color, tabBackground)`, `onProgressChanged(tab, progress)`,
  `updateHistory(title, url)`, `updateSslState(sslState)`.
- Input: `showFileChooser(filePathCallback)`, `openFileChooser(uploadMsg)`,
  `onShowCustomView(view, callback, requestedOrientation)`, `onHideCustomView()`,
  `hideActionBar()` / `showActionBar()`.
- User actions: `newTabButtonClicked()` / `newTabButtonLongClicked()`,
  `tabClicked(position)`, `tabCloseClicked(position)`, `showCloseDialog(position)`,
  `bookmarkButtonClicked()`, `bookmarkItemClicked(entry)`, `onBackButtonPressed()` /
  `onForwardButtonPressed()` / `onHomeButtonPressed()`, `handleNewTab(newTabType, url)`,
  `executeAction(@IdRes id)`, `onSingleTapUp(aTab)`, `isIncognito()`,
  `handleBookmarksChange()` / `handleBookmarkDeleted()` / `handleDownloadDeleted()` /
  `handleHistoryChange()`.

**NeoDM mapping.** NeoDM's `NeoBrowserHost` is the same idea (host interface between engine
and UI) but it is incomplete in exactly the place that caused Beta Bug 1b: the engine has
no tab-created notification. Fulguris's contract has `onCreateWindow(resultMsg)` **and**
`notifyTabViewAdded` on the same interface — the host is always told when a tab appears.
Spec 016 §4 (`onTabAdded`) is the NeoDM equivalent; borrow the shape verbatim: the
`WebChromeClient` must not create the tab itself, it hands the `Message` to the host, and
the host creates the tab and tells the tab manager. Also borrow the rule that clients
never hold the Activity — they hold the `WebBrowser` interface.

**Differs.** Fulguris is Activity/View-based (DataBinding, `DrawerLayout`,
`BottomSheetDialog`, `RecyclerView`); NeoDM is a single-activity Compose shell. Fulguris
splits normal/incognito into two activities; NeoDM keeps one activity with per-tab
profiles (`ProfileStore`). Fulguris uses Hilt + RxJava + Volley; NeoDM uses Hilt +
Coroutines/Flow. Fulguris has no MCP, no scheduler/queue, no download engine of its own.

---

## 2. Tab management

### The tab model — `browser/TabModel.kt`

```kotlin
TabModel(url, title, desktopMode, darkMode, favicon: Bitmap,
         searchQuery, searchActive, webView: Bundle?)
```

- `toBundle()` serialises the tab (favicon as PNG, with a recycled-bitmap guard).
- `TabModelFromBundle` parses defensively (`safeGet` with fallback — a WebView `Bundle`
  may fail to restore after a WebView upgrade, so it falls back to loading the URL).
- `RecoveredTabModel` — URL + title only, no WebView state (used by binary session recovery).

### The manager — `browser/TabsManager.kt` (~1066 lines, `@Singleton`)

State:

- `tabList: ArrayList<WebPageTab>` — the tabs, in order.
- `currentTab` (private set).
- `iRecentTabs: MutableSet<WebPageTab>` — the tabs in **recent-use order** (this is what
  "switch to previous tab" and "which tab becomes current after a close" are computed from,
  not list position).
- `savedRecentTabsIndices`, `tabNumberListeners`, `isInitialized`,
  `postInitializationWorkList`.

Lifecycle:

- `initializeTabs(activity)`: `shutdown()` first, then incognito → one incognito tab, else
  `tryRestorePreviousTabs` → one `newTab` per initializer; **at least one tab (home)**.
- `loadSession(filename)`: reads a `Bundle` from storage via `readSavedStateFromDisk`
  (defensive — `keySet()` can throw `BadParcelableException`); if normal load yields
  nothing, **binary recovery** via `SessionRecovery.recoverTabsFromSession`; special URLs
  → `tabInitializerForSpecialUrl` (bookmark / downloads / start / incognito / history),
  else `FreezableBundleInitializer`.
- `restorePreviousTabs`: no current session name → default session + legacy
  `SAVED_TABS.parcel`; else `sessionsManager.fileNameFromSessionName(currentSessionName)`.
- `createRecoverySession` on failure (timestamped recovery session, reload sessions
  from disk).

Create / switch / close:

- `newTab(activity, initializer, NewTabPosition)`: positions `BEFORE_CURRENT_TAB` /
  `AFTER_CURRENT_TAB` / `START_OF_TAB_LIST` / `END_OF_TAB_LIST`; notifies tab-number
  listeners. **Max tabs enforced** by `Entitlement.maxTabCount(sponsorship)` —
  `onMaxTabReached` when exceeded. Background tabs are added to the **front** of
  `iRecentTabs`.
- `switchToTab(position)`: sets `currentTab`, moves it to the top of `iRecentTabs`.
- `doDeleteTab(index)`: if deleting the current tab, switches to the **previous recent
  tab** (`iRecentTabs` second-last); `removeTab` destroys the tab.
- `deleteTab(position)`: saves the closed tab to `closedTabs` (`RecentTabsModel`),
  handles `isNewTab` intent closing (`closeActivity`), `showNoTabs()` when none left.
- `recoverClosedTab` / `recoverAllClosedTabs` (pop from `closedTabs.bundleStack`).
- `closeAllOtherTabs` / `closeAllTabs`.
- `resumeAll` / `pauseAll` / `pauseAllExceptCurrent` (picture-in-picture).
- `onTabChanged(tab, wasTabAdded, previousTabClosed, goingBack)`: old tab
  `isForeground = false` — **`onPause` is deliberately NOT called** (WebView
  blank-after-`onPause` bug); new tab `isForeground = true` **first** (unfreezes frozen
  tabs → creates the WebView), `resumeTimers` + `onResume`,
  `iWebBrowser.setTabView(tab.webView!!, ...)`, `notifyTabViewChanged`, update SSL state.
- `switchToSession(name)`: `saveState`, set current session, `saveSessions`, `setupTabs`.
- `setupTabs`: `initializeTabs` on the main thread, `notifyTabViewInitialized`,
  `updateTabNumber`, switch to the persisted current tab (last saved recent index).

Persistence:

- `saveIfNeeded` on `onStop` (incognito is **never persisted**; the
  `restoreTabsOnStartup` pref decides save vs delete session file).
- `saveState` → `saveCurrentSession(name)`: one `Bundle` per tab with zero-padded keys
  **`TAB_%05d`**, plus a `RECENT_TAB_INDICES` int array; written **temp → backup → rename**
  on `iScopeThreadPool` (crash-safe-ish; issue #193 guard: don't save before initialized).
- Companion constants: `TAB_KEY_PREFIX = "TAB_"`,
  `FILENAME_SESSION_DEFAULT = "SAVED_TABS.parcel"` (preserved for compatibility),
  `FILENAME_TEMP_PREFIX` / `FILENAME_BACKUP_PREFIX`, `RECENT_TAB_INDICES`.

### The per-tab holder — `view/WebPageTab.kt` (~1680 lines)

One `WebPageTab` = one tab. It holds `webView: WebViewEx?`, `webPageClient: WebPageClient`,
`targetUrl: Uri`, `isNewTab` (from the launching intent).

- **Lazy WebView creation (the frozen-tab mechanism).** Frozen tabs (restored from a
  `FreezableBundleInitializer`) keep a `latentTabInitializer`; when the tab goes
  foreground, `createWebView()` + `initializeContent` run and the initializer is
  consumed. Non-frozen tabs create the WebView + initialise content immediately in the
  constructor. `isFrozen` = `latentTabInitializer?.tabModel?.webView != null`.
- `createWebView()`: inflates `R.layout.webview` as `WebViewEx`, sets
  `webChromeClient = WebPageChromeClient`, `webViewClient = webPageClient`,
  `setDownloadListener(LightningDownloadListener)` via `createDownloadListener()` (also
  registers a `BroadcastReceiver` for `DownloadManager.ACTION_DOWNLOAD_COMPLETE`,
  `RECEIVER_EXPORTED` on Tiramisu+; `destroyDownloadListener()` unregisters it — a leak
  fix for Android's 1000-receiver limit), `setFindListener(this)`, a `GestureDetector` +
  touch listener (scroll/fling show/hide the toolbar; long-press via
  `requestFocusNodeHref` + `WebViewHandler` → `longClickPage` dialog by `HitTestResult`
  type: `IMAGE_TYPE` / `SRC_IMAGE_ANCHOR_TYPE` / `SRC_ANCHOR_TYPE`;
  `cancelLongPress()` after handling, to avoid the WebView's stuck long-press state),
  `initializeSettings()` + `initializePreferences()`.
- `initializePreferences()`: DNT / Save-Data / X-Requested-With via **WebView profile
  custom headers** (`WebViewCompat.getProfile` + `CUSTOM_REQUEST_HEADERS` +
  `MULTI_PROFILE` — profile-level, so every request is covered; an empty-valued XRW
  header preempts the package-name injection). The `loadUrl`-headers map is only a
  fallback on old WebViews (re-issuing `loadUrl` with headers broke page history,
  issues #414/#743).
- `applyDarkMode()`: algorithmic darkening + force-dark strategies
  (`DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING` /
  `DARK_STRATEGY_WEB_THEME_DARKENING_ONLY`); fallback rendering modes (inverted /
  grayscale / inverted-grayscale via `ColorMatrix`).
- `initializeSettings()`: `mediaPlaybackRequiresUserGesture = false`; mixed content
  `COMPATIBILITY` (normal) vs `NEVER_ALLOW` (incognito); DOM storage + cache on unless
  incognito without full incognito; zoom, file-access rules,
  `setNeedInitialFocus(false)` (Ctrl+Tab issue #82).
- `loadUrl(url, onLoadComplete?)`: sets `isLoading = true`, `iTargetUrl`;
  `fulguris://` / `about:` special URLs → home/bookmarks/history page initializers;
  else `webView.loadUrl(url, requestHeaders)`.
- `reload(force)`: non-force → `loadUrl(url)`; force → `LOAD_NO_CACHE` temporarily,
  restored via the `onLoadComplete` callback.
- `find(text)` / `findNext()` / `findPrevious()` / `clearFind()` via `findAllAsync` /
  `findNext` / `clearMatches`; `onFindResultReceived` shows a Snackbar "x of n" /
  "no match found" (skips results while loading or not done counting).
- `goBack` / `goForward` / `goBackOrForward(steps)` set `isLoading = true` first
  (history navigation may not fire `onPageStarted` — YouTube).
- `saveState()` → `getModel().toBundle()`; `webViewState()` prefers the frozen bundle,
  else `webView.saveState(Bundle)`.
- `onPause` / `onResume` / `pauseTimers` / `resumeTimers` delegate to the WebView.
- `destroy()`: `destroyWebView()` (unregisters preference listeners + download listener,
  `webView.autoDestruction()`, nulls the reference) + disposes the network disposable.
- **`onRenderProcessGone`: refreezes the tab** (`latentTabInitializer =
  FreezableBundleInitializer(getModel())`), destroys the WebView, shows a
  "render process crashed" snackbar, triggers recreation via
  `tabChanged(indexOfTab(this))`. A crashed renderer never loses the tab.
- `url` getter: WebView URL unless null/blank/special → `iTargetUrl`.
- **`isLoading` is lifecycle-driven, NOT progress-derived** (avoids flicker / stuck stop
  button after `restoreState`).
- `loadHomePage` / `loadBookmarkPage` / `loadDownloadsPage` / `loadHistoryPage` via
  initializers with `fulguris://` URLs. `longClickPage` also handles special internal
  pages (history/bookmarks/downloads) with their own dialogs.

**How many WebViews exist.** One per tab — but only the foreground tab's WebView is
attached to the view hierarchy, and frozen (restored, never-foregrounded) tabs have **no
WebView at all** until they are selected. Background tabs keep their WebView alive but
paused (timers paused, `onPause` deliberately skipped on tab switch — see above).

**NeoDM mapping.** NeoDM already has one WebView per tab in `SystemWebViewEngine`, but
it has no frozen-tab concept and no `TabModel`/`Bundle` persistence — a tab is whatever
the host currently holds. Borrow, in order:

1. `TabModel` + `toBundle()` / `FreezableBundleInitializer` + `WebView.saveState` /
   `restoreState` with the `keySet()` guard and URL fallback — this is what makes tabs
   survive process death and renderer crashes instead of going blank (Beta Bug 1b's
   blank page is exactly the failure this guards).
2. `iRecentTabs` (recent-use order) as the source of truth for "which tab after close"
   and "switch to previous tab" — NeoDM's `TabManager` should keep this separately from
   list order.
3. `onTabChanged` ordering: set the new tab foreground **first** (unfreeze/create
   WebView), then attach; never `onPause` the old tab on switch (WebView blank bug).
4. `onRenderProcessGone` → refreeze + recreate, with a snackbar, instead of a dead tab.
5. `isLoading` lifecycle-driven, not progress-derived.
6. Session save as `TAB_%05d` + `RECENT_TAB_INDICES`, temp → backup → rename, on a
   background thread, never before initialised, never for incognito.

**Differs.** NeoDM's tabs live in Compose state (`NeoState`) and the host is
`NeoBrowserHost`; Fulguris's live in the singleton manager + Activity. NeoDM's incognito
is a per-tab profile, not a separate activity — so "never persist incognito" becomes a
per-tab flag in the save path, not an activity branch.

---

## 3. WebView handling

### `view/WebPageClient.kt` (~1260 lines, one instance per WebView)

- `shouldInterceptRequest`: **`adBlock.shouldBlock` first** (blocked → dummy response),
  tracks the `PageRequest` list, main-frame detection updates `targetUrl`, `.user.js`
  install interception, then the network engine (proxy / I2P) `handleRequest`, else null.
- `onPageStarted`: resets `onPageFinishedDone`, loads domain preferences, applies
  per-domain JS / desktop / dark mode + third-party cookies, SSL state
  (Valid / Insecure / Invalid / None), injects DOCUMENT_START userscripts.
- `onPageFinished`: guarded by `onPageFinishedDone` + `progress == 100` (YouTube calls it
  multiple times); injects **BlobHook JS** (download `blob:` URLs even after revoke) +
  nested-scroll-detect JS (pull-to-refresh suppression inside overflow elements),
  DOCUMENT_END / IDLE userscripts (IDLE delayed 3 s), desktop mode, invert-page JS,
  text-reflow JS on zoom, force-zoom viewport hack.
- `shouldOverrideUrlLoading`: **only on link taps / redirects** (not `loadUrl` / reload /
  back / forward); special / about / incognito → `shouldStopUrlLoading`; `.user.js` →
  install; `activity.intentForUrl` → per-domain `launchApp` pref (YES / NO / ASK dialog
  with "don't ask again" persistence; 1 s debounce; if launched, `stopLoading` +
  `closeCurrentTabIfEmpty`, return true); `shouldStopUrlLoading`: stops loading for
  unsupported schemes (no `ERR_UNKNOWN_URL_SCHEME` page, issue #799); re-issues `loadUrl`
  with headers only as a fallback.
- `onReceivedSslError`: per-domain `sslError` pref (YES → proceed; NO → cancel + snackbar
  with Settings action; ASK → dialog with "don't ask again" checkbox, persisted via
  `sslErrorOverride` / `sslErrorLocal`); tracks `sslErrorUrls`.
- `onReceivedHttpAuthRequest`: Material dialog (username / password).
- `onFormResubmission`: dialog (resend / don't resend).
- `onReceivedError` (deprecated, main-frame): themes the WebView error page via JS
  injection (background / foreground colours + logo as base64; a `Thread.sleep(100)`
  workaround).
- `onLoadResource`: resets counters for the main frame.
- `updateUrlIfNeeded` → `webBrowser.onTabChangedUrl`.
- `loadDomainPreferences(host)`: cached per host; `DomainPreferences(app, host)`.
- `resetLocationPermissionIfNeeded`: clears the WebView geolocation permission when the
  Android permission is missing, so the prompt re-appears.

### `view/WebPageChromeClient.kt` (~460 lines, one instance per WebView)

- `onProgressChanged` → `webBrowser.onProgressChanged` + **theme-colour extraction JS**
  after progress > 10 (when colour mode is enabled).
- `onReceivedIcon` → favicon + `FaviconModel.cacheFaviconForUrl` (disk scheduler).
- `onReceivedTitle` → title + `updateHistory`.
- `onPermissionRequest` → WebRTC permissions model dialog (or deny when WebRTC disabled).
- `onGeolocationPermissionsShowPrompt` → dialog with "don't ask again" checkbox →
  Android permission request → callback.
- **`onCreateWindow` → `webBrowser.onCreateWindow(resultMsg)` and returns true
  unconditionally** — with the code comment `TODO: surely that can't be right`. The
  activity handles window creation (see `ResultMessageInitializer` below).
- `onCloseWindow` → `webBrowser.onCloseWindow(tab)`.
- `onShowFileChooser` → `webBrowser.showFileChooser(filePathCallback)` (returns true);
  legacy `openFileChooser` overloads delegate the same way.
- `onShowCustomView` / `onHideCustomView` → fullscreen via the activity.
- JS dialogs (`onJsAlert` / `onJsConfirm` / `onJsPrompt` / `onJsBeforeUnload`) → `super`
  (default dialogs; TODO for nicer ones).
- `getDefaultVideoPoster` (filmstrip drawable 1024×1024), `getVideoLoadingProgressView`.

### The initializer pattern — `view/TabInitializer.kt`

```kotlin
interface TabInitializer {
    fun initialize(webView: WebView, headers: Map<String, String>)
    fun url(): String   // "Tab can't be initialized without a URL. That's just how browsers work: one tab, one URL."
}
```

Implementations:

- `UrlInitializer(url)` — `webView.loadUrl(url, headers)`.
- `HomePageInitializer` / `IncognitoPageInitializer` — homepage pref (`AboutHome` →
  start page, `AboutBookmarks` → bookmarks page, else URL).
- `StartPageInitializer` / `StartIncognitoPageInitializer` / `BookmarkPageInitializer` /
  `DownloadPageInitializer` / `HistoryPageInitializer` — `HtmlPageFactoryInitializer`:
  builds the HTML page on the disk scheduler, `loadUrl` on the main scheduler.
- **`ResultMessageInitializer(resultMessage: Message)`** — **the `target=_blank` mechanism**:
  sets `(resultMessage.obj as WebView.WebViewTransport).webView = webView`, then
  `sendToTarget()`. `url()` returns `""` — "We don't know our URL at this stage… That's
  ok though as we implemented a special case to handle this situation in
  `WebPageTab.initializeContent`."
- `BundleInitializer` / `FreezableBundleInitializer(tabModel)` — `webView.restoreState(bundle)`
  with the `keySet()` guard and URL fallback (see §2).
- `NoOpInitializer` — loads nothing (`Uris.FulgurisNoop`).
- `PermissionInitializer(url, activity, homePageInitializer)` — asks the user before
  loading a URL another app asked the browser to open (malicious-URL guard); loads the
  homepage on deny.

**Cookies.** Real `CookieManager` for the WebView itself; DNT / Save-Data / XRW are
profile-level custom headers (`WebViewCompat.getProfile`), not per-`loadUrl` headers
(see §2, `initializePreferences`). Downloads reuse the WebView's cookies explicitly
(§6).

**Find in page.** `WebPageTab.find/findNext/findPrevious/clearFind` wrap
`findAllAsync` / `findNext` / `clearMatches`; results arrive in
`onFindResultReceived` ("x of n" / "no match found" snackbar). The find field lives in
the activity; a `TextWatcher` feeds the current tab.

**NeoDM mapping.** This is the section spec 016 §4 is built from:

1. **Adopt `TabInitializer` + `ResultMessageInitializer`.** NeoDM's Beta Bug 1b is that
   `onCreateWindow` opens a tab the host never hears about. The fix is this exact
   pattern: `onCreateWindow` hands the `Message` to the host; the host creates the tab
   with a `ResultMessageInitializer`; the tab's WebView is attached to the transport;
   the host is notified (`onTabAdded`) and switches to it. Do **not** copy Fulguris's
   wart of returning `true` unconditionally — return true only once the tab exists.
2. `shouldOverrideUrlLoading` only for link taps/redirects, never for programmatic
   loads — NeoDM's engine should keep the same guard, or back/forward and `loadUrl`
   will double-fire.
3. `onPageFinished` guard (`onPageFinishedDone` + progress == 100) — YouTube and SPAs
   call it repeatedly; NeoDM's media-sniff / userscript injection needs the same guard.
4. BlobHook JS injection in `onPageFinished` (see §6) — the mechanism that makes
   `blob:` downloads work.
5. Per-domain prefs applied in `onPageStarted` (JS / desktop / dark / third-party
   cookies) — NeoDM's spec-015 per-site permissions should be applied at the same point.
6. SSL / HTTP-auth / form-resubmission dialogs live in the client, not the engine —
   NeoDM's `BrowserEngine` should surface these as host callbacks, not implement UI.

**Differs.** NeoDM's `SystemWebViewEngine` already implements the same client surface
(media sniff + ad block in `shouldInterceptRequest`, `setDownloadListener` capture,
`findAllAsync`/`findNext`, real `CookieManager`, incognito via `ProfileStore`). What it
lacks is the tab-creation hand-off and the initializer/frozen-tab machinery around it.

---

## 4. Address bar / omnibox

### The field — `view/SearchView.kt`

`SearchView` is an `AppCompatAutoCompleteTextView` subclass with a careful edit-state
machine:

- A tap **arms** the edition and commits it only in `onFocusChanged(true)` once focus
  is genuinely granted (avoids stranding the URL on an unfocused field when the page
  steals focus).
- **Select-all on tap**, posted to the next frame (after the framework places the cursor).
- **IME guard** dropping empty commits (leanback / TV IME).
- `isEditing` flag; **ESC / BACK two-stage exit** (keyboard first, then cancel editing).
- Directional navigation (D-pad / keyboard) focuses without editing until confirm is
  pressed.
- `PreFocusListener` / `EditListener` interfaces.

`view/AddressBarLayout.kt` is just a `ConstraintLayout` container toggling
`focusableInTouchMode`, so stray focus doesn't pop the autocomplete while scrolling
tabs in the drawer.

### URL vs search — `utils/UrlUtils.kt: smartUrlFilter`

```kotlin
fun smartUrlFilter(url: String, canBeSearch: Boolean, searchUrl: String): Pair<String, Boolean>
```

- Anything with a space goes to search (if `canBeSearch`).
- Matches `ACCEPTED_URI_SCHEMA` (`http|https|file://`, `inline|data|about|javascript|fulguris:`,
  or `.*:.*@`) → scheme forced to lowercase; spaces inside a valid `WEB_URL` are
  percent-encoded; returns `Pair(url, false)`.
- No space + `Patterns.WEB_URL` matches → `URLUtil.guessUrl(inUrl)`; returns
  `Pair(url, false)`.
- Otherwise, if `canBeSearch` → `URLUtil.composeSearchUrl(inUrl, searchUrl, "%s")`,
  returns `Pair(searchUrl, true)`; if not → `Pair("", false)`.

One function, one decision, and the caller knows from the second element whether the
input became a search. `extractUrlFromText` (first `WEB_URL` match in a string) serves
`ACTION_SEND` intents. `isSpecialUrl()` / `isBookmarkUrl()` / `isHistoryUrl()` /
`isDownloadsUrl()` / `isStartPageUrl()` / `isIncognitoPageUrl()` recognise the internal
pages (generated HTML files under `filesDir`, plus `fulguris://` / `about:` schemes).

### Engines + suggestions — `search/SearchEngineProvider.kt`

`@Reusable` provider. `provideSearchEngine()` maps the user pref to one of **22 engines**
(Custom, Google, Ask, Baidu, Bing, Brave, DuckDuckGo + NoJS/Lite variants, Ecosia, Ekoru,
Mojeek, Naver, Qwant + Lite, Searx, StartPage + Mobile, Yahoo + NoJS, Yandex).
`provideSearchSuggestions()` maps the suggestion pref to Google / DuckDuckGo / Baidu /
Naver / `NoOpSuggestionsRepository` (OkHttp + `RequestFactory`). Also
`provideAllSearchEngines()` and `mapSearchEngineToPreferenceIndex()`.

Suggestions are fetched over OkHttp/Volley into the autocomplete adapter
(`search/SuggestionsAdapter.kt`, `search/Suggestions.kt`); the activity's search box
submits through `smartUrlFilter` with the current engine's query URL.

**NeoDM mapping.** NeoDM needs exactly one `smartUrlFilter` equivalent, owned by the
browser (not the search screen), returning `(url, isSearch)` — and the search must
**navigate in the same tab, in place**, on the one persistent browser screen (spec 016
§3). Beta Bug 1a (search feels like a tab switch to a different screen) is what happens
when the omnibox lives on a different screen from the WebView. Also borrow the
edit-state discipline (arm-on-tap, commit-on-real-focus, select-all next frame) for the
Compose omnibox — the same focus-stealing race exists in Compose.

**Differs.** NeoDM's omnibox is Compose (`OmniboxBar.kt`); Fulguris's is a View subclass.
NeoDM's search-engine picker already exists (spec 015); the missing piece is the
resolver + in-place navigation, not the engine list.

---

## 5. Tab panel / drawer

### `browser/tabs/TabsDrawerView.kt`

- A vertical `RecyclerView` (`LinearLayoutManager`, **reversed when toolbars are at the
  bottom**) + `TabsDrawerAdapter` + `ItemTouchHelper(ItemDragDropSwipeHelper)` for
  **drag-reorder + swipe-to-close**.
- Action buttons: close all tabs, restore page, restore all pages, sessions — **hidden
  in incognito**.
- `displayTabs()` maps `allTabs` → `TabViewState` via the adapter, applies a scroll fix
  (`fixScrollBug`, issue #212) and **scrolls to the current tab**.
- Callbacks: `tabAdded` / `tabRemoved` / `tabChanged` / `tabsInitialized`.

### `browser/tabs/TabsDrawerAdapter.kt` (+ `TabsAdapter.kt`, `TabViewHolder.kt`)

- Inflates `R.layout.tab_list_item`.
- **Foreground tab = taller card + bold title** (and drives
  `changeToolbarBackground`); **frozen tab = italic title**; favicon themed for dark mode.

### `browser/tabs/TabViewState.kt`

```kotlin
data class TabViewState(
    id: Int, title: String, favicon: Bitmap,
    isForeground: Boolean, themeColor: Int, isFrozen: Boolean = true
)
fun WebPageTab.asTabViewState() = TabViewState(id, title, favicon, isForeground,
                                               htmlMetaThemeColor, isFrozen)
```

**Correction to the 1DM research note:** the Fulguris drawer rows are title + favicon +
theme colour + frozen state — there is **no live preview bitmap** in `TabViewState`.
Live preview thumbnails (`PreviewModel`, cached to disk) belong to 1DM's Lightning
usage, not to Fulguris's current drawer. A separate `browser/tabs/TabsDesktopView.kt` +
`TabsDesktopAdapter.kt` provides the horizontal tab-bar variant.

**NeoDM mapping.** Spec 016 §5 (1DM-style drawer) should be built on this shape, not on
NeoDM's current grid `TabSwitcher`:

1. One `TabViewState` per tab (id/title/favicon/isForeground/themeColor/isFrozen);
   the drawer is a vertical list driven by that state, not by the WebViews.
2. Drag-reorder + swipe-to-close via `ItemTouchHelper` (Compose equivalent:
   `LazyColumn` + reorderable state / swipe-to-dismiss).
3. Foreground row emphasised, frozen row de-emphasised (italic in Fulguris; NeoDM can
   use its own token treatment).
4. Scroll-to-current on open; search tabs; close-all / restore-closed / sessions
   actions in the same panel.
5. The drawer is the **only** tab-management surface — no separate grid, no hidden
   badge as the sole entry point (Beta Bug 1c: the badge was the only entry and the user
   never found it).

**Differs.** Compose vs `RecyclerView`; NeoDM's theme tokens (cream/orange) vs Fulguris's
material theme. Preview thumbnails are a 1DM feature NeoDM may add later — they are not
part of the Fulguris drawer to copy.

---

## 6. Download integration

### Capture — `download/LightningDownloadListener.kt`

One class is both a `BroadcastReceiver` and a `WebView DownloadListener`. It is attached
per tab in `WebPageTab.createWebView()`.

- `onDownloadStart(url, userAgent, contentDisposition, mimetype, contentLength)`:
  Tiramisu+ needs no storage permission; older Android requests
  `READ/WRITE_EXTERNAL_STORAGE` via `PermissionsManager` first. Then `doDownloadStart`.
  **A download link that spawns an empty tab closes it** (`closeCurrentTabIfEmpty()`).
- `doDownloadStart`:
  - Filename: `guessFileNameWithoutExtensionChange` (URL / content-disposition /
    MIME), **overridden by the filename BlobHook.js captured from the HTML5 `download`
    attribute** (`webView.blobFilenames` map — the WebView's download listener never
    receives the `download` attribute itself).
  - **`blob:` URLs**: if already pre-confirmed via the early BlobHook dialog, download
    directly; else show the confirm dialog, then `downloadBlobUrl`: set
    `window._fulgurisBlobUrl`, evaluate the injected `blobDownloadJs`, receive a base64
    data URL via `webView.onBlobDownload`, decode it and write it — **MediaStore
    (Q+) or direct file write** (older). Android's `DownloadManager` cannot resolve
    `blob:` URLs (in-memory object URLs), so this path bypasses it entirely.
  - Otherwise a **Material dialog** (MD3): icon, "Download?" title, message with
    filename / file type / size. MIME type is **detected from the extension when the
    server sends generic `application/octet-stream`** (notably for the Fulguris APK
    itself). An **extension-mismatch neutral button** ("Download as .ZIP") appears when
    the filename extension doesn't match the MIME type
    (`hasExtensionMismatch`, `UrlUtils.kt`).
  - Confirm → `downloadHandler.onDownloadStart(...)` (or
    `onDownloadStartWithFilename(...)` when the captured/corrected filename differs).
- `onReceive` (`ACTION_DOWNLOAD_COMPLETE`): matches the id against
  `downloadHandler.iDownloadId` — with the code comment
  *"TODO: what if we have multiple downloads going on? I doubt our architecture supports
  that properly for now."* — then a system notification (tap opens the downloads folder)
  + a snackbar with a "Show" action opening the downloads list. Failure → "Download
  failed" + the filename.

### Hand-off — `download/DownloadHandler.java` (`@Singleton`)

- `onDownloadStart(...)`: if the content is A/V **not** marked `attachment`, first ask
  the package manager whether a streaming viewer handles it (`ACTION_VIEW` intent) —
  if one does (and it isn't Fulguris itself), open it instead of downloading. Else
  `onDownloadStartNoStream`.
- `onDownloadStartNoStream`: SD-card check (busy / missing → dialog); `WebAddress`
  parse + `encodePath` (`[`, `]`, `|` percent-encoding); build a
  `DownloadManager.Request` with destination URI (user's download directory +
  filename), MIME from extension, `setVisibleInDownloadsUi(true)`,
  `allowScanningByMediaScanner()`, description = host; then the session hand-off —
  **`Cookie` header from `CookieManager.getInstance().getCookie(url)`,
  `Referer` = the page URL, `User-Agent` = the WebView's user agent**;
  `VISIBILITY_VISIBLE` notification. Null MIME type → `FetchUrlMimeType` HEAD request
  first (network scheduler), then enqueue. Enqueue → `iDownloadId`; a "Download
  pending" snackbar with a "Show" action opens the downloads list.
- **Recorded in the app's own database** (`DownloadsRepository.addDownloadIfNotExists`
  with a `DownloadEntry(url, filename, contentSize)`), **unless incognito**.
- `onDownloadStartWithFilename` / `onDownloadStartNoStreamWithFilename`: same flow with
  an explicit filename (captured `download` attribute or corrected extension).
- `isWriteAccessAvailable`: probes the destination by creating + deleting a file.

What Fulguris does **not** have: no `shouldInterceptRequest` media sniffing for
downloads (interception is ad-block only); no capture notification like 1DM's
top-right-corner notification; no Website Grabber; no resolution picker; no
download-editor with parts/folder choice beyond the confirm dialog.

**NeoDM mapping.** Spec 016 §6 (1DM-style media flow) should borrow the mechanisms,
not the destination:

1. **Session hand-off is the contract**: cookies + referer + user-agent must travel
   from the WebView to the downloader. In NeoDM the destination is not Android's
   `DownloadManager` but `EngineImpl.add(...)` — the same three values must be passed
   (NeoDM's engine already accepts headers; wire them from the browser's
   `setDownloadListener` + media sniff).
2. **BlobHook JS + `blobFilenames` map**: inject the hook in `onPageFinished`, capture
   the HTML5 `download` attribute, and read `blob:` URLs back out of the WebView via
   JS → base64 → save. NeoDM's engine downloads `blob:` URLs no better than
   `DownloadManager` does; this path is required for parity.
3. **The confirm dialog before enqueue** (filename / type / size, extension-mismatch
   "Download as", blob pre-confirm) — this is NeoDM's download-editor dialog in
   spec 016 §6. Confirm first, enqueue second.
4. **Close the empty tab** a download link spawns.
5. **Do NOT copy the single-`iDownloadId` completion tracking** — Fulguris itself
   flags it as broken for concurrent downloads. NeoDM's engine tracks every download
   by id; completion/failure notification must be per-download.
6. 1DM's capture notification (top-right corner, §6 of the 1DM research) is a 1DM
   addition on top of this base — Fulguris has no equivalent; spec 016 §6 adds it on
   the NeoDM side.

---

## 7. Settings / permissions / ad-block

### Per-site settings — `settings/preferences/DomainPreferences.kt`

One `SharedPreferences` file **per domain** (`name(domain)`), created on demand when a
user actually changes a setting (no longer auto-created). The resolution chain:

```
specific domain → top private domain → default ("")
```

Each setting is an **override/local pair**:

```kotlin
var javaScriptEnabledOverride by booleanPreference(..., false)
var javaScriptEnabledLocal    by booleanPreference(..., true)
val javaScriptEnabled: Boolean get() {
    val override = javaScriptEnabledOverride
    val local = javaScriptEnabledLocal
    val parentValue = parent?.javaScriptEnabled ?: local
    return if (isDefault || !override) parentValue else local
}
```

Fields (first ~160 lines; more below): `javaScriptEnabled`, `thirdPartyCookies`,
`locationEnabled`, `desktopMode`, `darkMode`, incoming-URL action (launch app YES / NO /
ASK), SSL-error override/local, and further per-domain flags in the rest of the file.
`topPrivateDomain` is computed via OkHttp's `HttpUrl.topPrivateDomain()` with a
malformed-domain fallback (issue #596). Sub-sub-domains jump straight to the top
private domain (known limitation, issue #554).

Applied in `WebPageClient.onPageStarted` via `loadDomainPreferences(host)` (cached per
host): JS, desktop mode, dark mode, third-party cookies, SSL state. Geolocation and
WebRTC permissions are asked per site with a "don't ask again" checkbox
(`WebPageChromeClient`); SSL errors are per-domain YES / NO / ASK with persistence.

Global settings live in `settings/preferences/UserPreferences.kt` (delegates:
`BooleanPreference` / `EnumPreference` / `FloatPreference` / `IntPreference` /
`StringPreference` / `NullableStringPreference` under `delegates/`), plus
`ConfigurationPreferences` / `PortraitPreferences` / `LandscapePreferences` /
`ConfigurationDefaults` for toolbar placement, and `DeveloperPreferences.kt`.

### Ad-block — `adblock/`

- `AdBlocker.kt` — the interface: `shouldBlock(request: WebResourceRequest, pageUrl: String): WebResourceResponse?`
  (the old `isAd(url)` and element-hiding `loadScript` are commented out / unused).
- `AbpBlockerManager.kt` (`@Singleton`, implements `AdBlocker`) — ABP lists via the
  **vendored YuzuBrowser engine** (`jp.hazuki.yuzubrowser.adblock`, under `jp/hazuki/`):
  one `FilterContainer` per prefix (`blockerPrefixes`), joint files cached with header
  checks (a second header at end-of-file rejects partially written files),
  `AbpListUpdater` updates lists, `AbpUserRules` holds custom rules, a
  `ThirdPartyLruCache(100)`, and an OkHttp client with a `WebkitCookieManager` cookie
  jar for fetching some filters. Lists load **only if `adBlockEnabled`** (Hilt would
  otherwise always load the blocker), on `Dispatchers.Default` via `GlobalScope`;
  after an update, joint lists are removed and reloaded. **Element (cosmetic) hiding is
  disabled / not working** (commented out in the manager).
- `AbpListUpdater.kt`, `AbpUpdateMode.kt`, `AbpUserRules.kt`, `BlockerResponse.kt`,
  `NoOpAdBlocker.kt`, `UserFilterContainer.kt`, `parser/HostsFileParser.kt`.
- Enforcement point: `WebPageClient.shouldInterceptRequest` calls
  `adBlock.shouldBlock` **first**; a blocked request gets a dummy `WebResourceResponse`.

**NeoDM mapping.**

1. Borrow the **override/local + parent-chain shape** for NeoDM's per-site permissions
   (spec 015 already has site info + per-site permissions UI — wire the same
   resolution: site → registrable domain → global default, with an explicit override
   flag per setting so "not set" falls through instead of shadowing the parent).
2. Borrow the **ad-block enforcement shape**: one `shouldBlock(request, pageUrl)` →
   dummy response, called first in `shouldInterceptRequest`. NeoDM's
   `SystemWebViewEngine` already blocks in `shouldInterceptRequest` — keep the
   interface, and load lists lazily only when enabled.
3. Do not copy the vendored Yuzu engine wholesale without a licence check — it is
   third-party code inside the Fulguris tree; NeoDM's own blocklist can implement the
   same `AdBlocker` interface.
4. Cosmetic/element hiding is a known non-working area in Fulguris — don't promise it
   in NeoDM either.

---

## 8. Sessions

### `browser/SessionsManager.kt` (`@Singleton`)

Session metadata is managed **independently of `TabsManager` initialisation state** —
it can be used from system settings without the app running.

- In-memory cache (`iSessions: ArrayList<Session>`, `iCurrentSessionName`) is the single
  source of truth; loaded eagerly in `init` from a `Bundle` file **`SESSIONS`**
  (`KEY_SESSIONS` parcelable list + `KEY_CURRENT_SESSION`).
- **Recovery**: if the sessions list is empty, `recoverSessions` scans `filesDir` for
  files starting with **`SESSION_`** and rebuilds the list from filenames.
- `fileFromSessionName(name)` → `File(filesDir, "SESSION_" + name)`;
  `sessionExists(name)`, `fileNameFromSessionName(name)`.
- `setCurrentSession(name)` (updates flags + `saveSessions()`),
  `updateCurrentSessionFlags()`, `currentSessionIndex()`, `currentSession()`,
  `session(name)`.
- `saveSessions()`: writes the bundle synchronously
  (`FileUtils.writeBundleToStorage`).
- `deleteSession(name)`: refuses the current session; deletes the file + list entry.
- `isValidSessionName(name)`: non-blank and unused.
- `renameSession(old, new)`: validates, renames the session file too
  (`FileUtils.renameBundleInStorage`), updates the current-session name if needed.
- `clearAllSavedState()`: deletes all `SESSION_*` files + the `SESSIONS` bundle —
  the **panic-clean** path.

`browser/sessions/Session.kt` (`acr.browser.lightning.browser.sessions.Session`):
name + `isCurrent` flag. `utils/SessionRecovery.kt` handles the binary recovery of tab
bundles when a session file is corrupt.

### How tabs + sessions fit together (`TabsManager`)

- `switchToSession(name)`: `saveState` (current tabs) → set current session →
  `saveSessions` → `setupTabs` (initialise from the new session file).
- `loadSession(filename)`: `readSavedStateFromDisk` → `SessionRecovery` binary fallback
  → per-tab initializer (`tabInitializerForSpecialUrl` for internal pages, else
  `FreezableBundleInitializer`).
- `saveCurrentSession(name)`: `TAB_%05d` bundles + `RECENT_TAB_INDICES`, temp → backup
  → rename on a background thread; legacy default filename `SAVED_TABS.parcel`.
- `saveIfNeeded` on stop: incognito never persisted; `restoreTabsOnStartup` decides
  save vs delete.

**NeoDM mapping.** NeoDM has no sessions concept today. Borrow the split, not the
files:

1. **Session metadata (list + current name) separate from tab state (per-tab bundles).**
   `SessionsManager` never touches WebViews; `TabsManager` never touches the session
   list file. NeoDM's `TabManager` + a small sessions store should keep the same
   boundary — this is what lets a future "work / personal" session switcher and a
   panic-clean exist without touching the engine.
2. Recovery by **scanning for `SESSION_*` files** when the index is lost — cheap,
   robust, worth copying for any on-disk tab/session store NeoDM builds.
3. Temp → backup → rename for every session write; never save before initialised;
   never persist incognito.
4. `switchToSession` ordering (save current → switch pointer → load new) is the only
   safe order.

**Differs.** NeoDM's persistence is Room/DataStore, not `Bundle` files — the mapping is
to the *shape* (metadata vs tab state, recovery scan, atomic rename), not the storage
format. Fulguris sessions are a power-user feature (named tab sets); NeoDM does not
need named sessions for the Beta — the takeaway for spec 016 is the tab-state
persistence and recovery discipline in §2, with sessions as a later, separable feature.

---

## 9. NeoDM mapping — summary table

| Fulguris piece | NeoDM piece | Borrow / differs |
|---|---|---|
| `WebBrowserActivity` + `WebBrowser` interface | `MainActivity` + `NeoBrowserHost` | Borrow the interface-as-decoupling-point; add `onCreateWindow` / `onTabAdded` to the host contract (spec 016 §4). Differs: Compose single-activity vs Activity/View. |
| `MainActivity` / `IncognitoActivity` | one activity + `ProfileStore` | Differs: incognito is a per-tab profile in NeoDM, not an activity. |
| `TabsManager` (`@Singleton`) | `TabManager` | Borrow: `iRecentTabs` order, max-tab guard, close→previous-recent, `onTabChanged` ordering, temp→backup→rename save. |
| `TabModel` + `toBundle()` | tab state in `NeoState` | Borrow: model + `Bundle` persistence with `keySet()` guard + URL fallback. |
| `WebPageTab` (lazy/frozen tabs) | `SystemWebViewEngine` per-tab WebView | Borrow: frozen tabs (no WebView until foreground), `onRenderProcessGone` → refreeze + recreate, lifecycle-driven `isLoading`. |
| `TabInitializer` / `ResultMessageInitializer` | `BrowserEngine` tab creation | **Borrow first** — this is the `target=_blank` fix. Return true only once the tab exists. |
| `WebPageClient` / `WebPageChromeClient` | `SystemWebViewEngine` clients | Borrow: `shouldOverrideUrlLoading` tap-only guard, `onPageFinished` guard, BlobHook injection, per-domain prefs in `onPageStarted`, dialogs as host callbacks. |
| `smartUrlFilter` | omnibox resolver | **Borrow first** — one `(url, isSearch)` resolver; search navigates in place on the single screen. |
| `SearchView` edit-state machine | `OmniboxBar.kt` | Borrow the focus/commit discipline (arm-on-tap, commit-on-real-focus, select-all next frame). |
| `SearchEngineProvider` (22 engines) | search-engine picker (spec 015) | Already equivalent; no change needed. |
| `TabsDrawerView` + `TabViewState` | `TabSwitcher` (grid) | **Borrow** — replace the grid with the vertical drawer (spec 016 §5); rows are title + favicon + theme colour + frozen flag (no live previews). |
| `LightningDownloadListener` + BlobHook | `setDownloadListener` + media sniff | Borrow: BlobHook + `blobFilenames`, confirm dialog, close-empty-tab, cookie/referer/UA hand-off. Differs: destination is NeoDM's engine, not `DownloadManager`. |
| `DownloadHandler` | `EngineImpl.add(...)` | Borrow the hand-off contract (cookies/referer/UA, destination, MIME-from-extension, HEAD-first when MIME unknown). Do NOT copy single-`iDownloadId` completion tracking. |
| `DomainPreferences` (override/local + parent chain) | per-site permissions (spec 015) | Borrow the resolution shape (site → registrable domain → default, explicit override flag). |
| `AbpBlockerManager` / `AdBlocker` | ad block in `shouldInterceptRequest` | Borrow the interface + lazy-load-only-if-enabled; don't copy the vendored Yuzu engine without a licence check; cosmetic hiding is non-working upstream. |
| `SessionsManager` + `SESSION_*` files | (none yet) | Borrow the split (metadata vs tab state) and the recovery-scan + atomic-rename discipline; named sessions are a later feature, not a Beta requirement. |

## 10. Licence note + known warts (do NOT copy)

- **Licence.** Fulguris is MPL-2.0 / CPAL-1.0 (per-file headers; the CPAL adds an
  attribution requirement — Fulguris itself shows a "Powered by Fulguris" snackbar for
  non-Slion brands). Reimplementing *patterns* is fine; copying *code* (including the
  vendored `jp/hazuki/` Yuzu ad-block engine) needs the licence headers and attribution
  preserved. NeoDM is a clean-room codebase — prefer reimplementation behind NeoDM's
  own interfaces.
- **`onCreateWindow` returns `true` unconditionally** (`WebPageChromeClient.kt`,
  `TODO: surely that can't be right`) — NeoDM must return true only after the tab is
  actually created.
- **Single-`iDownloadId` completion tracking** (`LightningDownloadListener.kt`, flagged
  in its own TODO) — broken for concurrent downloads; NeoDM must track per-download.
- **Element/cosmetic ad hiding is disabled / not working** upstream — don't promise it.
- **Sub-sub-domain per-site settings** jump straight to the top private domain
  (issue #554) — a known limitation, not a model to copy.
- **JS dialogs use the platform defaults** (`super`, TODO for nicer ones) — NeoDM's
  Chrome-like UI should implement its own dialogs.
- **WebView `onPause` on tab switch is deliberately skipped** (blank-WebView bug) —
  copy the *reasoning*, not the omission: pause timers, don't pause the view.
- **`GlobalScope.launch` for list loading** (`AbpBlockerManager`) and RxJava `Scheduler`
  plumbing are Fulguris-era choices; NeoDM uses Coroutines/Flow — map the mechanism,
  not the concurrency primitive.

## Appendix — file index (all under `app/src/main/java/fulguris/`)

- `activity/` — `MainActivity.kt`, `IncognitoActivity.kt`, `WebBrowserActivity.kt`
  (5890 lines), `ThemedBrowserActivity.kt`, `ThemedActivity.kt`, `SplashActivity.kt`,
  `SettingsActivity.kt`, `IntroActivity.kt`, `ReadingActivity.kt`,
  `SelectBrowserActivity.kt`, `LocaleAwareActivity.kt`, `CodeEditorActivity.kt`,
  `WebBrowserActivityInsets.kt`, `WebBrowserActivityNewIntent.kt`.
- `browser/` — `WebBrowser.kt` (interface), `TabsManager.kt`, `TabModel.kt`,
  `SessionsManager.kt`, `RecentTabsModel.kt`, `TabsView.kt`, `BookmarksView.kt`,
  `MenuConfiguration.kt` / `MenuItem.kt` / `MenuItems.kt`, `JavaScriptChoice.kt`,
  `SuggestionNumChoice.kt`, `bookmarks/` (drawer view / adapter / ViewModel),
  `cleanup/` (exit-cleanup variants), `sessions/` (`Session.kt`, adapter, popup),
  `tabs/` (`TabsAdapter.kt`, `TabsDesktopAdapter.kt`, `TabsDesktopView.kt`,
  `TabsDrawerAdapter.kt`, `TabsDrawerView.kt`, `TabViewHolder.kt`, `TabViewState.kt`).
- `view/` — `WebPageTab.kt`, `WebPageClient.kt`, `WebPageChromeClient.kt`,
  `WebViewEx.kt`, `SearchView.kt`, `AddressBarLayout.kt`, `WebPageHeader.kt`,
  `TabInitializer.kt`, `PullRefreshLayout.kt`, `ProgressBar.kt`,
  `DynamicHeightViewPager.kt`, `RenderingMode.kt`, `webrtc/`.
- `download/` — `LightningDownloadListener.kt`, `DownloadHandler.java`,
  `FetchUrlMimeType.java`, `WebAddress.java`.
- `search/` — `SearchEngineProvider.kt`, `Suggestions.kt`, `SuggestionsAdapter.kt`,
  `SuggestionViewHolder.kt`, `engine/` (22 engines), `suggestions/`
  (Google / DuckDuckGo / Baidu / Naver / NoOp / `RequestFactory`).
- `adblock/` — `AbpBlockerManager.kt`, `AbpBlocker.kt`, `AbpListUpdater.kt`,
  `AbpUpdateMode.kt`, `AbpUserRules.kt`, `AdBlocker.kt`, `BlockerResponse.kt`,
  `NoOpAdBlocker.kt`, `UserFilterContainer.kt`, `parser/HostsFileParser.kt`.
- `settings/` — `preferences/UserPreferences.kt`, `preferences/DomainPreferences.kt`,
  `preferences/ConfigurationPreferences.kt`, `preferences/ConfigurationDefaults.kt`,
  `preferences/ConfigurationCustomPreferences.kt`, `preferences/PortraitPreferences.kt`,
  `preferences/LandscapePreferences.kt`, `preferences/DeveloperPreferences.kt`,
  `preferences/delegates/` (Boolean/Enum/Float/Int/String/NullableString).
- `permissions/`, `database/` (incl. `database/downloads/DownloadsRepository.kt`),
  `di/` (Hilt), `fragment/`, `favicon/`, `html/` (page factories: home / bookmark /
  download / history / incognito), `js/` (incl. BlobHook / blob-download JS),
  `userscript/`, `network/`, `notifications/`, `ssl/`, `cursor/`, `extensions/`,
  `utils/` (`UrlUtils.kt` — `smartUrlFilter`, `SessionRecovery.kt`, `Session.kt`,
  `FileUtils.java`, `Utils.kt`, `WebUtils.kt`), `list/`, `locale/`, `device/`,
  `animation/`, `icon/`, `interpolator/`, `keyboard/`, `rx/`, plus vendored
  `jp/hazuki/` (Yuzu ad-block engine) and `okhttp3/internal/`.
