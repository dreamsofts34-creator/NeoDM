# Spec 024 — proof / status (ON HOLD)

Date: 2026-12-02. Lane: spec 024 PORT lane (Fulguris default UI + 1DM behaviours).

## Status: IMPLEMENTATION ON HOLD (owner order change, 2026-12-02 13:30 PKT)

Owner: "Pehle pora 1dm khol kr rakh lo har ek feature ko reverse engineering se code ma badal lo phir planing krke apne ma lgana."
— Order is now: (1) FULL 1DM decompilation + convert every feature into a code
blueprint, (2) planning, (3) apply in NeoDM. All implementation work in this
lane STOPPED at 13:31 PKT. Nothing was deleted. The parent restarts the
implementation with the full decompilation findings and a plan.

## What is DONE

### 1. Survey — DONE (survey lane, 13:17 PKT)
- Inventory: [inventory.md](sandbox://workspace/project-neo/specs/024-fulguris-default-ui/inventory.md) (15 KB).
  Stock Fulguris browser UI = one monolithic `WebBrowserActivity` (5,889 lines),
  no native NTP (new tabs open an HTML home page in the WebView), DataBinding +
  RxJava 2 throughout, ~25 Hilt-injected fields, `WebBrowser` interface seam.
- NeoDM custom UI to replace: `BrowserScreen.kt` (798), `OmniboxBar.kt` (430),
  `TabSwitcherScreen.kt` (568), `FulgurisBrowserPage.kt` (220) + dialogs /
  find-bar / site-info; `NeoState` (3,114) partially superseded.
  `FulgurisBrowserHost.kt` (2,005) STAYS as the wiring layer.

### 2. Port decisions — RECORDED in [spec.md](sandbox://workspace/project-neo/specs/024-fulguris-default-ui/spec.md) (13:2x PKT)
Decisions are FORCED in part by the build environment (verified in
`~/.gradle/caches/modules-2/files-2.1`: NO `databinding-runtime`/`-adapters`,
NO RxJava 2/3, NO `androidx.recyclerview`, NO `com.google.android.material:material`
(Views), NO `androidx.preference`, NO `androidx.constraintlayout`, NO Timber,
NO jsoup; AppCompat IS cached 1.6.1/1.7.0; sandbox proxy cannot fetch new
artifacts — TLS MITM cert failure, see `fulguris-core/build.gradle.kts`):
- **A. DataBinding — STRIP** (runtime not cached, cannot enable). `<layout>`
  roots become plain layouts; binding refs become `findViewById`.
- **B. RxJava 2 — REWRITE to coroutines/callbacks** (not cached, cannot add).
- **C. Hilt — ADAPT at the seam.** No new Hilt modules; host constructs the
  ported Views with explicit params. Stock `WebBrowser` interface NOT ported —
  Views talk to a small `StockBrowserHost` interface implemented by
  `FulgurisBrowserHost`.
- **D. Scope cut — browser screen only.** CUT: TV cursor, reading mode, code
  editor, sessions popup, downloads bottom sheet, drag-reorder + swipe-dismiss
  (needs RecyclerView). Tabs + bookmarks drawers RE-IMPLEMENTED with
  LinearLayout + ScrollView (same drawer layout/rows, explicit close buttons).
  KEEP: toolbar, SearchView, overflow menu, find-in-page, HTML home page
  (replaces Compose NTP), incognito, PiP/fullscreen.
- **Hosting — Views-in-Compose (NOT a separate Activity).** The existing
  `FulgurisBrowserHost` already owns TabsManager/WebViewEx and the proven
  wiring (B-01 warn-gate fix, SSL, crash card, download hand-off,
  permissions, file chooser). Stock UI is ported as Views hosted via
  `AndroidView` in the existing Compose browser screen, driven by the host.
  The stock Activity itself is NOT ported; its UI components and behaviour
  are ported into the host. Bottom nav / app shell untouched.
- **Menu cut list (recorded):** KEEP 21 items (MainMenu, TabMenu, Bookmarks,
  History, Downloads, NewTab, Incognito, Settings, Exit, TabHistory, Share,
  Find, DesktopMode, DarkMode, AdBlock, AddBookmark, AddToHome, ForceReload,
  LaunchApp, DomainSettings, FullMenu). CUT 10 (Sessions, Options, Translate,
  ReaderMode, Print, Requests, Console, Cookies, Pip, Cursor).
- **Search suggestions:** do NOT port Fulguris's `SearchEngineProvider` /
  suggestion repos (RxJava + Hilt + 22 engines). Reuse NeoDM's existing
  `SearchSuggest` behind a small `StockSuggestionsAdapter` for the
  AutoCompleteTextView, so the suggest flag + engine picker keep working.
- **Home page:** do NOT port `HomePageFactory` verbatim (RxJava + Hilt +
  jsoup + Mezzanine). Reimplement as plain String.replace over the
  `homepage.html` template read from assets, written to a file, returned as
  a `file://` URL. C-01 ("G" logo) becomes moot: the stock UI has no NTP
  omnibox with a "G" text.
- **1DM behaviours (from REPORT.md, ranked):** (1) ad-blocker + popup
  blocker — HIGHEST; (2) response-aware sniffer — HIGH; (3) download path
  (LinkRefreshFlow verify + resume-after-kill) — HIGH; (4) overlay video
  player — follow-up (too big for this lane); (5) tab placement next to
  parent + blocked-popup notice — MEDIUM.

### 3. Drawables — DONE (31 files, this lane)
All read as text from the Fulguris clone and re-created in
`app/src/main/res/drawable/` with a one-line fork header
(`Forked from Fulguris (MPL-2.0 / CPAL-1.0). See NOTICE.`):
`ic_action_refresh`, `ic_action_back`, `ic_action_forward`,
`ic_home_outline`, `ic_action_plus`, `ic_menu`, `ic_more_vertical`,
`ic_action_delete`, `ic_lightning`, `ic_bookmarks`, `ic_history`,
`ic_download_outline`, `ic_incognito`, `ic_settings_outline`, `ic_share`,
`ic_find_in_page`, `ic_desktop`, `ic_dark_mode`, `ic_block`,
`ic_bookmark_add`, `ic_add_to_home_screen`, `ic_apps`, `ic_domain`,
`ic_reorder_outline`, `ic_delete_sweep`, `ic_recycling`,
`ic_restore_from_trash`, `ic_action_collapse`, `ic_action_expand`,
`address_bar_background`, `popup_menu_background`.
(32 files listed by `ls` include the pre-existing `ic_launcher_foreground.xml`.)

## What is NOT done (ON HOLD — do not resume without the parent's plan)

- **Kotlin port — NOT STARTED.** No `.kt` files written. Still to port (all
  read as text already): `SearchView`, `ImageView`, `AddressBarLayout`
  (LinearLayout-based, NOT ConstraintLayout — constraintlayout not cached),
  `LinearLayout`, `BackgroundDrawable` (inline ThemeUtils),
  `ProgressBar` + `BezierEaseInterpolator`, `TabCountView` (inline
  preferredLocale/scale), `MenuItem`/`MenuItemId`/`MenuType`,
  `MenuConfiguration` (plain SharedPreferences, NOT PreferenceManager),
  `MenuItems` (cut items → `defaultMenu=HiddenMenu` + `optional=true`),
  `MenuPopupWindow` (strip DataBinding + Hilt EntryPointAccessors + Activity
  casts → `StockBrowserHost`), `TabViewState` (Log, NOT Timber),
  `TabsDrawerView` + `TabRowView` (LinearLayout re-implementation),
  `BookmarksDrawerView` (simple list, NeoDM BookmarkStore),
  `HomePageFactory` (re-implemented, no jsoup/RxJava/Hilt),
  `StockSuggestionsAdapter`, `StockBrowserHost` interface.
- **Layouts — NOT WRITTEN.** Still to re-create in `app/src/main/res/layout/`
  (strip `<layout>`/`<data>`, strip `@{...}` binding exprs, re-package class
  names, replace AppBarLayout → LinearLayout, RecyclerView → ScrollView +
  LinearLayout, MaterialCardView → LinearLayout + background):
  `toolbar.xml`, `toolbar_content.xml`, `search.xml`,
  `search_interface.xml`, `menu_custom.xml`, `tab_drawer_view.xml`,
  `tab_list_item.xml`, `bookmark_drawer_view.xml`, `bookmark_list_item.xml`.
  Plus values: `fulguris_attrs.xml` (TabCountView + AnimatedProgressBar
  styleables, autoCompleteTitleColor/UrlColor), `fulguris_dimens.xml`
  (material_grid_* family, toolbar_height_portrait 56dp,
  progress_bar_height 2dp), `fulguris_strings.xml` (menu/toolbar strings),
  `fulguris_styles.xml` (BrowserTextMenuItem), `white` colour
  (`address_bar_background` needs `@color/white`; app theme
  `Theme.NeoDM` needs the `colorSurface`/`colorSurfaceDim`/`colorAccent`/
  `colorPrimary`/`colorControlNormal` attrs the stock Views reference).
- **Host wiring — NOT STARTED.** `FulgurisBrowserHost` (implement
  `StockBrowserHost`, drive the stock toolbar/drawer/menu/find bar, new tabs
  load the HTML home page, tab placement next to parent — 1DM #5),
  `BrowserScreen` (stock toolbar AndroidView replaces OmniboxBar; Compose NTP
  retired for new tabs), `FulgurisBrowserPage` (unchanged apart from wiring).
- **1DM features — NOT IMPLEMENTED in this lane.** Two subagents were spawned
  (ad-blocker + popup blocker; sniffer + LinkRefreshFlow) and were STOPPED
  per the hold at 13:31 PKT (both closed before finishing; verified on disk
  that NEITHER wrote any file — the `find -newermt` check shows only this
  lane's drawables + spec.md). Their briefs + the 1DM REPORT.md remain the
  input for the planned implementation.
- **1DM parity checklist (`1dm-parity.md`) — NOT WRITTEN.** (Was requested in
  the scope-expansion message, then superseded by the hold.) To be built in
  the planning phase from the decompilation blueprint, listing every 1DM
  feature from REPORT.md with status done / in-lane / follow-up.
- **Tests — NOT RUN.** No scoped tests for this lane (nothing to test yet —
  no Kotlin/layout/host changes exist). The Beta.5 test state (156 spec 023
  tests green, CI GREEN on 9e0f0afc) is untouched.
- **Removal of the superseded custom UI — NOT DONE.** `BrowserScreen.kt`,
  `OmniboxBar.kt`, `TabSwitcherScreen.kt` etc. are all still in place, as
  required (remove only after the replacement is green).

## Awaiting (parent's side)

- **`~/workspace/research_notes/1dm/DECOMPILE.md` — NOT PRESENT yet** as of
  13:31 PKT (checked). The decompilation lane (parent's, agent d2dae343) is
  still running (jadx + apktool output exists in `research_notes/1dm/`).
  The parent restarts this lane with the full decompilation findings + a plan.
- **1DM parity planning** — the owner order is now: full decompilation →
  convert every feature into a code blueprint → plan → apply. This lane
  waits for that plan.

## Hygiene (verified)

- Security gate respected throughout: Fulguris clone read as TEXT only
  (cat/read); no git/package commands inside it, no builds, no file copies
  (`cp`/rsync) from it. All 31 drawables were re-created by writing the text
  read via tool output (fork method, same as spec 019).
- No 1DM code/assets copied; nothing from the 1DM APK entered the tree.
- No engine changes, no Beta.5 APK touch, no push, no SSH/VPS.
- Nothing deleted. The custom Compose browser UI is fully intact (Beta.5
  state). The only tree changes in this lane: `spec.md` (decisions appended)
  + 31 drawables + this `proof.md`.
