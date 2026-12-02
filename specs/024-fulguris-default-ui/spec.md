# Spec 024 — Fulguris default UI (owner decision, 2026-12-02 13:15 PKT)

Owner: "1dm jesa b ni hai browser. Halanke hum wohi use kr rhe hain, mere khayal ma tumare ui ma problems hain. Esa kro k apne ui k bgair default browser ka ui hi rakh kr dekho. Yani flugris ka default."

Owner's diagnosis: the browser doesn't feel like 1DM even though the underlying engine is the same (System WebView / Fulguris core). The problems are in OUR custom Chrome-like UI, not the engine. Instruction: drop our custom UI and use Fulguris's DEFAULT browser UI as-is, and see.

## CANCELLED — UI port superseded by owner architecture decision (2026-12-02 13:46 PKT)

Owner: "Ui hamara hi hoga lekin pichla logic poora 1dm ka hoga ok. Browser to 1dm b flugris hi use krta hai."

**The Fulguris default-UI port is CANCELLED.** UI stays OURS (NeoDM's own Chrome-like UI); backend LOGIC becomes fully 1DM's (from reverse engineering). The survey (inventory.md), port decisions, and 31 drawables remain on disk as reference, but no UI port will be built. The decompilation lane is verifying whether 1DM actually uses Fulguris (package traces) — that decides how directly 1DM's logic maps onto `:fulguris-core`.

## Goal (original, superseded)

Replace NeoDM's custom Chrome-like browser UI (NTP, omnibox, grid tab switcher, BrowserScreen chrome, menus) with Fulguris's stock default browser UI, wired to the existing `:fulguris-core` engine and NeoDM's download hand-off.

## Scope

- The BROWSER screen only: Fulguris's default toolbar / address bar / tabs UI / menus / navigation — the stock Fulguris browsing experience.
- Keep NeoDM's Downloads screen, Settings, and download engine untouched. The download hand-off (browser → engine) must keep working exactly as in Beta.5 (B-01 fix intact).
- NeoDM's app shell (bottom nav: Browser / Downloads / Settings) stays; only the Browser tab's content becomes the Fulguris default UI.

## Method (security gate — NON-NEGOTIABLE)

- Fulguris source lives at `~/workspace/research_notes/fulguris/` (v2.1.3, commit 4bd2882). **Read-only viewing ONLY. NEVER run/build/test/import/copy from it, no git or package commands inside it.**
- Fork method (same as spec 019): read `.kt`/`.java` source AS TEXT and write re-packaged versions into the NeoDM tree (package `com.dreamsofts.neodm.fulguris`, MPL-2.0/CPAL-1.0 headers). XML resources (layouts, drawables, strings, menus) are read as text and re-created in NeoDM's res/ the same way — never copied as files.
- Fulguris's UI uses Android Views + DataBinding + RxJava (both were stripped in the spec 019 core fork). The lane must decide: re-add the needed pieces OR rewrite the DataBinding/RxJava parts in plain Views/Compose — and record the decision with the reason. Prefer the smallest change that keeps the stock UI behaviour.

## Steps

1. SURVEY: list the Fulguris UI files that make up the default browser screen (Activity/Fragment, toolbar, tabs, menus, dialogs) + their resource deps + their DataBinding/RxJava usage. Write the inventory to `specs/024-fulguris-default-ui/inventory.md`.
2. PORT: bring the browser screen UI over (re-packaged, headers, NOTICE), replacing our custom Compose browser chrome. Wire it to `:fulguris-core` (TabsManager, WebViewEx) and to NeoDM's download hand-off (media sniffer → download editor → engine) and to the existing Settings toggles where they affect the browser (search engine, suggestions, ad-blocker).
3. REMOVE (after the port works): the superseded custom browser UI (NTP, omnibox, grid switcher) — only after the Fulguris UI is proven in the build. Do NOT delete anything before the replacement is green.
4. VERIFY: scoped tests only (no full :app suite — OOM rule). Regression tests for the wiring (download hand-off, tab open/close, SSL interstitial, crash card behaviour as the stock UI provides it). Device proof is the owner's phone verdict — nothing is VERIFIED until he confirms it feels right.

## Out of scope (do NOT build)

- Any engine change (the engine is NOT the problem per the owner).
- Ketch/Fetch engine swap (deferred, owner chose fix-first).
- Torrent (deferred until after Alpha).
- The 8 spec 022 deferred rows (D2, D4, D5, L1, L3, O1, P-2, P-3).
- C-01 "G" logo (still blocked on the official asset — the stock Fulguris UI does not use it either).

## Port decisions (recorded 2026-12-02, spec 024 lane — owner rule: decide yourself)

Decisions are FORCED in part by the build environment: the Gradle cache holds
NO `androidx.databinding:databinding-runtime`/`-adapters`, NO RxJava 2/3, NO
`androidx.recyclerview` (verified in `~/.gradle/caches/modules-2/files-2.1`;
the sandbox proxy cannot fetch new artifacts — TLS MITM cert failure, see
`fulguris-core/build.gradle.kts`). AppCompat IS cached (1.6.1/1.7.0).

- **A. DataBinding — STRIP.** Do NOT enable it (runtime not cached, cannot
  fetch). Convert the stock `<layout>` roots to plain layouts and replace
  binding references with `findViewById`. Confined to the ported Views
  (TabsDrawerView, MenuPopupWindow, TabsDesktopView, BookmarksDrawerView).
- **B. RxJava 2 — REWRITE to coroutines/callbacks.** Do NOT add it (not
  cached, cannot fetch). The Rx surface in the ported UI is small
  (BrowserDialog, LightningDialogBuilder, TabInitializer); dialog results
  map cleanly to callbacks / `suspendCancellableCoroutine`. NeoDM is
  coroutines/Flow throughout.
- **C. Hilt — ADAPT at the seam.** Do NOT port Fulguris's DI graph and do
  NOT add Hilt modules for the UI. The host (`FulgurisBrowserHost`)
  constructs the ported Views with explicit params (TabsManager, stores,
  settings). The stock `WebBrowser` interface is NOT ported — the Views
  talk to a small `StockBrowserHost` interface (tab model, open/close/
  select tab, menu actions, bookmark/history access) implemented by the
  host. This keeps the seam narrow and avoids Fulguris's ~25-field
  injection graph.
- **D. Scope cut — browser screen only.** CUT: TV cursor (phone-only),
  reading mode, code editor, sessions popup, downloads bottom sheet
  (NeoDM Downloads screen owns downloads), drag-reorder + swipe-dismiss
  on tabs (needs RecyclerView/ItemTouchHelper — not available). The tabs
  drawer and bookmarks drawer are RE-IMPLEMENTED with LinearLayout +
  ScrollView (same drawer layout, same tab/bookmark rows, explicit close
  buttons) because RecyclerView is not in the cache. KEEP: toolbar,
  SearchView address bar, overflow menu, find-in-page, HTML home page
  (replaces the Compose NTP), incognito, PiP/fullscreen.
- **Hosting — Views-in-Compose (NOT a separate Activity).** NeoDM is a
  single-Activity Compose app; the existing `FulgurisBrowserHost` already
  owns TabsManager/WebViewEx and the proven wiring (B-01 warn-gate fix,
  SSL, crash card, download hand-off, permissions, file chooser). The
  stock UI is ported as Views hosted via `AndroidView` in the existing
  Compose browser screen, driven by the host. The stock Activity itself
  is NOT ported; its UI components and behaviour are ported into the
  host. The visible result is the stock Fulguris chrome (toolbar,
  SearchView, tabs drawer, overflow menu, HTML home page) instead of the
  custom Compose chrome, and the bottom nav / app shell are untouched.

## Notes

- Beta.5 (1.0.0-beta.5) is already handed over and CI is GREEN on commit 9e0f0afc. This spec is the NEXT build (Beta.6). Do NOT touch the Beta.5 APK.
- No push, no SSH/VPS (parent handles push + build).
