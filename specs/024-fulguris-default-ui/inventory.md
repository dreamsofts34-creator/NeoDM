# Spec 024 — Fulguris default UI: survey inventory

Date: 2026-12-02. Source: Fulguris v2.1.3 (commit `4bd2882`) at
`~/workspace/research_notes/fulguris/` — read as TEXT only (security gate:
never run/build/test/import/copy from the clone; no git or package commands
inside it). NeoDM side checked against the local tree (`:fulguris-core`
46 files, app module).

## 1. What the stock browser screen IS

Fulguris's default browser UI is **one monolithic Activity**,
`activity/WebBrowserActivity.kt` (5,889 lines, ~253 functions), with
`MainActivity` (57 lines, non-incognito) and `IncognitoActivity` as thin
subclasses. It implements the `browser/WebBrowser.kt` interface (292 lines)
that the engine core (`TabsManager`, `WebPageTab`, `WebViewEx`) calls back
into. There is no separate browser Fragment — the Activity IS the screen.

Layout: `res/layout/activity_main.xml` — a `CoordinatorLayout` holding a
`DrawerLayout` (left drawer = bookmarks, right drawer = tabs), whose content
is a vertical `LinearLayout`: `toolbar` include → page container
(`search_interface` find-in-page bar + `web_view_frame` with TWO
`PullRefreshLayout` tab containers + `emptyTabsView` + `touch_tab_switcher`
FABs) → optional vertical tab bars left/right. A TV cursor overlay sits on
top. `res/layout/toolbar.xml` = tab-bar container + toolbar row +
`ProgressBar`. `res/layout/toolbar_content.xml` = the toolbar row itself:
address-bar include + reload + back + forward + home + `TabCountView` +
more button.

The address bar is NOT a native NTP/omnibox: `res/layout/search.xml` holds a
`fulguris.view.SearchView` (an `AppCompatAutoCompleteTextView` subclass, 381
lines — the focus/edit model, suggestions dropdown, D-pad + touch handling)
plus an SSL status icon. New tabs open Fulguris's HTML home page
(`html/homepage/HomePageFactory`) inside the WebView, not a native screen.

## 2. UI file inventory (browser screen only)

| File (fulguris/) | Lines | Role | DataBinding | RxJava | Hilt | In :fulguris-core already? |
|---|---|---|---|---|---|---|
| `activity/WebBrowserActivity.kt` | 5,889 | THE browser screen: toolbar, tabs, menus, dialogs, drawers, find-in-page, fullscreen, PiP, cursor, SSL, suggestions, file chooser, downloads sheet | YES | YES | YES (`@AndroidEntryPoint`) | NO |
| `activity/MainActivity.kt` | 57 | Non-incognito subclass (cookies, history, Ctrl+Shift+P) | no | YES (Completable) | YES | NO |
| `activity/IncognitoActivity.kt` | — | Incognito subclass | — | — | YES | NO |
| `activity/ThemedBrowserActivity.kt` | 82 | Theme base | — | — | YES | NO |
| `activity/WebBrowserActivityInsets.kt` | — | Window-insets split-out | — | — | — | NO |
| `activity/WebBrowserActivityNewIntent.kt` | — | New-intent split-out | — | — | — | NO |
| `browser/WebBrowser.kt` | 292 | Interface the core calls back into (setTabView, SSL, menus, tabs, fullscreen…) | no | no | no | NO (NeoDM has `FulgurisHost` instead) |
| `browser/TabsView.kt` | 32 | Tab-list view interface | no | no | no | NO |
| `browser/tabs/TabsDrawerView.kt` | 134 | Drawer tab list (RecyclerView + binding) | YES (`TabDrawerViewBinding`) | no | no | NO |
| `browser/tabs/TabsDesktopView.kt` | 114 | Desktop/vertical tab list | YES | no | no | NO |
| `browser/tabs/TabsAdapter.kt` | 90 | Recycler adapter (drag-reorder, swipe-dismiss) | no | no | no | NO |
| `browser/tabs/TabViewHolder.kt` | 71 | Tab row holder | no | no | no | NO |
| `browser/tabs/TabViewState.kt` | 48 | Tab row state | no | no | no | NO |
| `view/SearchView.kt` | 381 | Address field (AutoCompleteTextView; focus/edit model, IME guard, 800 ms orphan net) | no | no | no | NO |
| `view/AddressBarLayout.kt` | 74 | Address-bar container (touch-mode focusable toggle) | no | no | no | NO |
| `view/ProgressBar.kt` | 218 | Toolbar progress bar | no | no | no | NO |
| `view/PullRefreshLayout.kt` | 146 | Pull-to-refresh tab container | no | no | no | NO |
| `view/LinearLayout.kt` | 37 | Toolbar layout helper | no | no | no | NO |
| `view/BackgroundDrawable.kt` | 55 | Toolbar background | no | no | no | NO |
| `icon/TabCountView.kt` | 122 | Tabs button with count badge | no | no | no | NO |
| `browser/MenuPopupWindow.kt` | 668 | Overflow menu (PopupWindow; main / webpage / full menus) | YES (`MenuCustomBinding`) | no | via `EntryPointAccessors` | NO |
| `browser/MenuItems.kt` | 367 | Menu item catalogue (`getMainMenu` / `getTabMenu`) | no | no | no | NO |
| `browser/MenuConfiguration.kt` | 102 | Menu config | no | no | no | NO |
| `browser/MenuItem.kt` | 55 | Menu item model | no | no | no | NO |
| `browser/MenuItemId.kt` | 64 | Menu item ids | no | no | no | NO |
| `browser/MenuType.kt` | 11 | Menu type enum | no | no | no | NO |
| `dialog/BrowserDialog.kt` | 334 | Dialog helpers (lists, tabs, edit-text, custom) | no | YES | no | NO |
| `dialog/LightningDialogBuilder.kt` | 475 | Dialog builder (bookmarks, sessions, new-tab) | no | YES | YES | NO |
| `dialog/DialogItem.kt` | 24 | Dialog row | no | no | no | NO |
| `dialog/DialogTab.kt` | 48 | Dialog tab row | no | no | no | NO |
| `browser/bookmarks/BookmarksDrawerView.kt` | — | Bookmarks drawer | YES | — | — | NO |
| `browser/sessions/SessionsPopupWindow.kt` | — | Sessions popup | YES | — | — | NO |
| `search/SearchEngineProvider.kt` | 154 | Search engine (Google/DuckDuckGo/Bing…) | no | no | no | NO |
| `search/SuggestionsAdapter.kt` | 258 | Suggestions dropdown adapter | no | no | no | NO |
| `search/Suggestions.kt` | 26 | Suggestions model | no | no | no | NO |
| `search/suggestions/*` | — | Google/Duck/Baidu/Naver/NoOp suggestion repos + `RequestFactory` | no | — | — | NO |
| `view/TabInitializer.kt` | 325 | Tab initializers (URL / home / bookmark / history / downloads / incognito pages) | no | YES (Rx) | YES (`@Reusable`) | YES (core has its own copy) |
| `cursor/*` | — | Android TV on-screen cursor (self-contained package) | no | no | no | NO — phone out of scope |

Already in `:fulguris-core` (46 files, spec 019) and NOT re-ported:
`TabsManager`, `SessionsManager`, `RecentTabsModel`, `TabModel`,
`WebViewEx`, `WebPageTab`, `WebPageClient`, `WebPageChromeClient`,
`WebPageHeader`, `TabInitializer`, ad-blocker, favicon, `FulgurisHost`,
`FulgurisCorePreferences`, utils. The core has NO UI widgets and NO
resources beyond `ic_web.xml` + a small `colors.xml`/`strings.xml`.

## 3. Layouts + resources the browser screen needs

Layouts (all `<layout>` DataBinding roots unless noted):
`activity_main.xml`, `toolbar.xml`, `toolbar_content.xml`, `search.xml`,
`search_interface.xml` (find-in-page), `tab_drawer_view.xml`,
`tab_desktop_view.xml`, `tab_list_item.xml`,
`tab_list_item_horizontal.xml`, `dialog_tabs.xml`, `dialog_tab_list.xml`,
`touch_tab_switcher.xml`, `toolbar_button.xml`, `menu_custom.xml`,
`bookmark_drawer_view.xml`, `bookmark_list_item.xml`,
`dialog_edit_bookmark.xml`, `fragment_downloads.xml` (stock downloads
bottom sheet), `session_list.xml`, `session_list_item.xml`,
`fragment_settings_page_history.xml`.

Drawables (toolbar/search/drawer): `ic_action_back`, `ic_action_forward`,
`ic_action_refresh`, `ic_home_outline`, `ic_more_vertical`, `ic_lightning`
(more button), `ic_action_plus`, `ic_tab_group_outline`,
`ic_delete_sweep`, `ic_restore_from_trash`, `ic_recycling`,
`address_bar_background`, `ic_lightning_large` (empty-tabs logo).
Plus `fulguris.cursor` icon `ic_arrow_selector_tool_fill` (TV only).

Dimens: `toolbar_height_portrait`, `vertical_tab_width`,
`progress_bar_height`, `material_grid_*` family.
Strings (sample from the Activity): `action_reload/back/forward`,
`home`, `tabs`, `action_menu`, `downloads`, `close_all_tabs`,
`close_tab`, `dialog_title_close_browser`, `message_welcome`,
`notify_tab_closed`, `max_tabs`, `title_file_chooser`,
`message_link_copied`, `cursor_on/off` (TV). The browser menu itself is
a `PopupWindow`, NOT an options menu (`res/menu/` holds only
`code_editor.xml` and `reading.xml`).

## 4. What the stock UI depends on (coupling)

- **Hilt DI everywhere**: the Activity injects `BookmarkRepository`,
  `HistoryRepository`, `SearchEngineProvider`, `TabsManager`,
  `SessionsManager`, three RxJava `Scheduler`s (disk/database/main),
  five HTML page factories + four page initializers, `LightningDialogBuilder`,
  `ExitCleanup`, `AbpUserRules`, per-config `SharedPreferences`
  (portrait/landscape — Fulguris keeps SEPARATE settings per orientation
  config, see `settings/Config.kt`), `MainHandler`.
- **Settings**: `settings/preferences/UserPreferences.kt` (SharedPreferences)
  — the Activity reads ~35 keys (cookies, colour mode, toolbar label,
  tab animations, cursor prefs, `homepageInNewTab`, `searchInNewTab`,
  `bookmarksAndTabsSwapped`, `lockedDrawers`, …). NeoDM's settings live in
  DataStore (`EngineSettings`, `BrowserSettings`, `NeoSettingsSync`) — a
  mapping layer is needed, NOT a SharedPreferences port.
- **History/bookmarks**: Fulguris Room repos (`database/bookmark`,
  `database/history`); NeoDM has DataStore stores (`BookmarkStore`,
  `HistoryStore`, `ShortcutStore`, `TabStore`). The stock UI's bookmark
  drawer / history page expect the Room repos.
- **Search**: `SearchEngineProvider` + suggestion repos (Google/Duck/Baidu/
  Naver) over plain HTTP; NeoDM has `NeoState.searchUrl` (Google default)
  + the spec 023 suggest flag (default ON).
- **Downloads (stock)**: `download/LightningDownloadListener.kt`,
  `download/DownloadHandler.java`, `download/FetchUrlMimeType.java`,
  `database/downloads/*` (Room) + `fragment_downloads.xml` bottom sheet +
  `WebViewEx.BlobDownloadBridge` (`onBlobDownloadProgress`). NeoDM does
  NOT use this: its hand-off is `FulgurisDownloadListener` (core, rewired
  in spec 019) → media sniffer → download editor → NeoDM engine. The port
  must keep NeoDM's hand-off and NOT resurrect Fulguris's Room downloads.
- **New-tab pages**: HTML factories (`HomePageFactory`,
  `BookmarkPageFactory`, `HistoryPageFactory`, `DownloadPageFactory`,
  `IncognitoPageFactory`) render inside the WebView — the stock UI has NO
  native NTP. NeoDM's NTP (shortcuts + recent pages) is custom Compose.

## 5. NeoDM custom browser UI it replaces

| File | Lines | Role |
|---|---|---|
| `app/.../com/neodm/ui/screens/BrowserScreen.kt` | 798 | Browser chrome: toolbar, NTP, page container, crash card, SSL card, find bar host |
| `app/.../com/neodm/ui/screens/OmniboxBar.kt` | 430 | Omnibox (home + page variants, suggestions, voice/QR) |
| `app/.../com/neodm/ui/screens/TabSwitcherScreen.kt` | 568 | Grid tab switcher with live previews |
| `app/.../com/dreamsofts/neodm/neo/FulgurisBrowserPage.kt` | 220 | WebView host (`AndroidView`) + `NeoMediaSheet` |
| `app/.../com/neodm/ui/screens/BrowserDialogs.kt` | — | Browser dialogs (SSL, close-tab…) |
| `app/.../com/neodm/ui/screens/FindBar.kt` | — | Find-in-page bar |
| `app/.../com/neodm/ui/screens/SiteInfoSheet.kt` | — | Site info sheet |
| `app/.../com/neodm/ui/model/NeoState.kt` | 3,114 | App state — browser fields (tabs, omnibox, suggestions, crash, SSL…) partially superseded |

STAYS (wiring layer, not UI): `neo/FulgurisBrowserHost.kt` (2,005 lines —
implements the core `FulgurisHost`, owns TabsManager/WebViewEx, download
capture, SSL/crash/permissions), `neo/NeoViewModel.kt`,
`neo/NeoSettingsSync.kt`, `neo/BrowserPrefsStore.kt`,
`neo/TabStore.kt`, `neo/HistoryStore.kt`, `neo/BookmarkStore.kt`,
`neo/ShortcutStore.kt`. STAYS (other tabs): Downloads screen, Settings,
download engine, `NeoDmApp` bottom nav.

## 6. Port decision factors (NOT decided — on hold for 1DM findings)

The stock UI cannot be lifted verbatim without three dependency decisions:

A. **DataBinding** — used by the Activity + `MenuPopupWindow` +
`TabsDrawerView` + `TabsDesktopView` + `BookmarksDrawerView` +
`SessionsPopupWindow` (all layouts are `<layout>` roots). NeoDM has NO
DataBinding (Hilt 2.60.1 via KSP is present; RxJava is ABSENT).
Options: (i) enable DataBinding in the app module and keep the stock
bindings; (ii) strip DataBinding and inflate the same layouts with
`findViewById`/view binding or plain Views. (i) is the smallest change
to stock behaviour; (ii) avoids a new build feature in the app module.

B. **RxJava 2** — used by the Activity, `MainActivity`, `BrowserDialog`,
`LightningDialogBuilder`, `TabInitializer` (schedulers injected via Hilt).
NeoDM is coroutines/Flow throughout. Options: (i) add RxJava 2 + RxKotlin
deps and keep the stock reactive code; (ii) rewrite the Rx call sites to
coroutines. The Rx surface in the UI layer is small (schedulers +
`subscribeBy` in initializers/dialogs), but the Activity's `Completable`
chains would need care.

C. **Hilt graph** — the Activity's ~25 injected fields assume Fulguris's
Hilt modules (`di/` — schedulers, prefs, repos, factories). NeoDM has its
own Hilt graph (`AppModule`). The port needs either Hilt modules that
provide the Fulguris pieces (repos/factories/schedulers) or constructor
wiring that replaces injection with NeoDM's existing providers. The
`WebBrowser` interface vs NeoDM's `FulgurisHost` is the same seam: the
stock Activity implements `WebBrowser`; NeoDM's host implements
`FulgurisHost`. One of them has to adapt to the other.

D. **Scope cut** — browser screen ONLY per the spec. The stock Activity
also owns bookmarks drawer, sessions popup, downloads bottom sheet,
history page, reading/code-editor activities, and the TV cursor. Those
stay NeoDM's (or out of scope) unless the browser screen cannot function
without them; the inventory above marks which files are browser-screen
vs adjacent. The bookmarks drawer and sessions popup are the two most
coupled (both DataBinding + Room repos).

## 7. What is BLOCKED on the 1DM findings

Per the parent's 13:16 PKT update, the port (step 2) is ON HOLD until the
parallel 1DM reverse-engineering lane reports
(`~/workspace/research_notes/1dm/REPORT.md`). The port must incorporate
the 1DM logic/features that matter — NOT just a straight Fulguris UI copy:

- **Download interception** — how 1DM catches a download from a page
  (redirect chains, `Content-Disposition`, blob/MSE players) vs Fulguris's
  `LightningDownloadListener` + NeoDM's media sniffer. If 1DM's interception
  is stronger, the port's download wiring must follow 1DM, not stock.
- **Redirect / SSL handling** — how 1DM treats ad redirects and bad certs
  (the spec 023 B-02 flow). The stock UI's SSL interstitial + stranded-tab
  behaviour may need to change to match.
- **Video players** — how 1DM plays embedded players (spec 023 B-03 black
  player). Third-party cookies (fixed in Beta.5) may not be the whole story.
- **Tab stability** — what 1DM does on renderer death (spec 023 B-04).
  The stock UI has no crash card; NeoDM added `CrashedTabCard` in Beta.5.
  The port must keep a crash surface at least as good.

Until that report lands, NO port decision (A/B/C/D above) is made and NO
port code is written. The survey (this file) is the complete step-1
deliverable. Next: parent forwards the 1DM report → port plan → build.
