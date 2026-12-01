# 1DM in-app browser — research report (public sources only)

Researched 2026-12-01. Subject: **1DM: Browser & Video Download** (One Download Manager,
formerly IDM), developer Vicky Bonick, package `idm.internet.download.manager`
(free) / `.plus` (paid, $3.99) / `.adm.lite` (Lite). Latest version 20.0
(Oct 2026, official changelog). 50M+ downloads, ~4.6–4.7 stars on Google Play.
YouTube downloading is NOT supported (Play ToS) — irrelevant to NeoDM.

## Headline finding

1DM's browser is **not a custom-built browser**. Its browser activities are
Lightning Browser's — the open-source Android browser by ACR Development
(`acr.browser.lightning`, MPL-2.0):

- Normal browser: `acr.browser.lightning.activity.MainActivity`
- Incognito: `acr.browser.lightning.activity.IncognitoActivity`
- Launcher: `acr.browser.lightning.activity.BrowserLauncher`

(Source: 1DM's own intent documentation in the official FAQ,
https://www.apps2sd.info/idmp/faq — "Starting 1DM browser" table.)

Lightning is a System WebView browser: one `BrowserActivity`, a `BrowserPresenter`
orchestrating a `TabsRepository`, one WebView per tab, tabs and bookmarks kept in
**side drawers** (not a Chrome-style tab grid). 1DM embeds this browser and adds
its own download engine, media capture, Website Grabber, ad-block lists,
password manager (v20.0), userscripts (v20.0) and start page on top.

This directly answers the owner's Beta complaint: in 1DM there is **one persistent
browser screen** — search and navigation happen in place, in the current tab,
with the address bar always visible. Nothing "switches to a different screen".

## 1. Browser screen structure — one persistent screen

- **One activity, one screen.** The browser is a single `MainActivity` that hosts
  the toolbar/address bar, a bottom "Shortcut Menu strip", and one WebView at a
  time. Searching, navigating, opening tabs and switching tabs all happen inside
  this one screen; the address bar stays visible while pages load. (Lightning
  architecture: `BrowserPresenter` orchestrates `BrowserActivity` +
  `TabsRepository`; DeepWiki, https://deepwiki.com/anthonycr/Lightning-Browser.)
- **Address bar position is configurable: top (default) or bottom.**
  Evidence: changelog mentions "bottom address bar mode" repeatedly
  (keyboard-fluctuation fix when the browser menu opens with the keyboard open
  in bottom address bar mode; reverse order of Tabs/Bookmark drawer when bottom
  address bar is enabled). On tablets, Back/Forward are address-bar shortcuts
  (v20.0).
- **Address bar contents (verified):** padlock (tap → Site settings; long-press
  padlock → Site settings directly), URL/search field, a **Download button**
  (can be turned off, v20.0), and address-bar shortcuts that are configurable
  (v20.0: "address bar and menu strip shortcuts can open more 1DM screens").
  The ⋮ menu opens a large cascading menu — one Play reviewer complains the
  main browser screen has "way too many options on the right-hand side" and
  "25 cascading menu Tabs".
- **Bottom "Shortcut Menu strip":** a configurable, reorderable strip of shortcut
  actions (Search, Reload all tabs, Copy all tab links, Bookmark all tabs,
  Batch download, Captured links, import cookies, Fix Cloudflare issue, etc.).
  Toasts become snackbars when the bottom strip is enabled (v17.0).
- **Drawers:** tabs live in the **left navigation drawer**; bookmarks in the
  other drawer. Both open by edge-swipe (can be disabled: "disable swipe to
  open Tab/Bookmark drawers", v15.4). No Chrome-style tab-switcher grid.
- **Start page (v20.0):** up to 40 editable, reorderable shortcuts with custom
  or website icons, "Add to Shortcuts" in the ⋮ menu, voice search, reverse
  image search across six engines, optional Google/Bing news feed, and a
  "Use simple homepage" switch for a search-only page. v18.0 added auto
  suggestions in the homepage search bar and a redesigned home page.
- **Separate top-level screens:** the downloads list is the app's home screen;
  the browser is opened from it via a floating button (long-press the floating
  button toggles Normal ↔ Incognito browser). Closing the browser returns to
  the previous screen (v20.0 fixed a bug where "Closing the browser also
  closed screens opened before it").

## 2. Tabs

- **Tab drawer (left navigation drawer), not a grid.** Tabs are a vertical list
  with **live preview thumbnails**: Lightning's `PreviewModel` generates a
  preview bitmap automatically after a page loads and caches it to disk
  (DeepWiki tab-management page). The drawer list shows title, favicon and
  preview; rows support `DiffUtil` updates.
- **Search tabs:** "Search tabs option in Browser Tab navigation drawer"
  (v18.0).
- **New tab:** from the drawer / menu / address bar; also "open Homepage in a
  new tab when close all tabs option is used" (v14.0). A Facebook video
  tutorial shows: "opens a new browser tab within 1DM, goes to Google, types
  the site, selects the result" — search happens inside the tab.
- **Close tab:** tap the close control on the drawer row; **confirmation dialog**
  on close-tab actions (v17.0, optional). "Manage open tabs option to delete
  open tabs in 1DM homescreen menu" (v18.0).
- **Reorder:** drag-and-drop reordering of tabs (v14.0).
- **Multi-select (v20.0):** select several tabs or a range, refresh selected
  tabs, optionally show when a page was loaded.
- **Swipe on address bar to switch tabs** (v12.5, Accessibility Settings).
- **Incognito:** separate activity (`IncognitoActivity`) — incognito tabs are a
  separate set from normal tabs (v20.0 fixed "normal and incognito tabs mixed
  up the search engine"). Option to "save all open tabs and restore on next
  launch in Incognito mode" (v14.0).
- **Persistence:** tabs are frozen/restored across sessions (`TabsRepository`
  `freeze()` + `BundleStore` persists WebView navigation history, titles, URLs,
  tab IDs). "Lazy tabs (Tabs which are frozen)" can be loaded on demand
  (v14.0). Option to pause JavaScript timers when a tab is switched or
  minimized (v15.4).
- **NOT verified / not found in public sources:** a numeric tab-count badge on
  the toolbar (no source mentions one — the count lives in the drawer list);
  a "recently closed tabs" list (no source mentions one; what exists is
  session restore of open tabs, not a closed-tab history).

## 3. Navigation — link taps, long-press, back/forward

- **Plain link tap:** loads in the **same tab** (same WebView). This is the
  Lightning default and the behaviour the whole UI is built around.
- **Links that open a new window (`target=_blank` / `window.open` / popups):**
  open as a **new tab placed next to the parent tab** ("New tabs opened from
  link clicks will now open next to the parent tab", v15.4). Behaviour is
  configurable: "Ask before opening new tabs" option (v14.0, hidden by
  default) and "open popup/new tabs in foreground or background" (v12.5).
  Popups can also open in a preview sheet ("popup sheet showed the button's
  image URL instead of the link" — v20.0 fix; "open initial link or current
  link in webpage Preview", v15.4).
- **Long-press on a hyperlink** opens a context menu with (verified from
  changelogs): Open link in new tab, Open link in download editor, Open in
  App, Copy link, Share, "use link text as file name" (with Open link in
  download editor), Hide element (v20.0). There is an "old method for long
  press action" fallback setting (v14.0), i.e. long-press is a custom
  implementation, not the stock WebView one.
- **Long-press on an image:** share image directly to any app, Open in App,
  save/download image, Hide element.
- **Back/Forward:** in-page WebView history navigation. **Long-press Back or
  Forward shows the URL stack** (history list) — "Added option to show url
  stack on long press of back and forward buttons in Browser" (v12.5) and
  "Added url stack on go back/forward long press in Shortcut Menu strip"
  (v15.9). Back-button press vs long-press default behaviour is configurable
  (Accessibility Settings, v12.5). The out-of-the-box default back behaviour
  is not stated in public sources (see §8).
- **Reload:** reload current tab; "reload all tabs" and "load all lazy tabs"
  are menu/strip shortcuts (v14.0).
- **Find in page, desktop site, save page:** Save page is in the menu; saved
  pages are viewed from "Saved pages" in the left navigation menu of the
  home window. Desktop/mobile user-agent is per-site (Site settings) and a
  menu option.

## 4. Browser → downloads integration (the core journey)

Media capture is the feature the whole browser exists for. The official FAQ
(https://www.apps2sd.info/idmp/faq, "Browser, audio & video") states it
verbatim:

> "Use the inbuilt browser to open streaming website. Play music/video, the
> app will catch the link and show a notification at the right corner of
> screen. Click on the notification and select the file to download."

### The four download entry points in the browser

1. **Capture notification (main path).** Play the media in the page; 1DM
   catches the stream link and shows a notification at the **right corner of
   the screen** (in-browser, top-right). Tap it → list of detected files →
   pick one → download editor dialog → Start.
2. **Address-bar Download button.** A download button in the address bar
   (toggleable, v20.0) opens the same captured-links/download flow.
3. **Injected Download button on social media.** "Download button injected in
   social media posts for supported sites", separable from the
   Capture audio/video toggle (v18.2).
4. **Captured links list.** "Captured links option in browser menu/shortcut
   menu strip (Hidden by default)" (v18.0) — a list of everything captured
   on the current page.

### Supporting capture features

- **"Capture audio/video" toggle** in the Browser menu. The FAQ's own
  login/captcha troubleshooting says to turn it OFF to log in or solve a
  captcha, then turn it back ON — i.e. capture is an active page-level
  feature, not passive.
- **Resolution awareness:** if the player offers several resolutions, switch
  to the desired one in the player and 1DM captures that quality
  ("switch to your desired resolution, the video will be captured"). If the
  player offers several sources/servers, switch source and it is captured.
  v20.0: "Faster video detection on large pages", "better video detection
  in iframes", "better media capture on sites with dynamic links", "Google
  pages are no longer scanned for audio/video".
- **Website Grabber:** extracts all static files (video, music) from a
  webpage into a list to download (Play listing). **Batch downloader:**
  download files by URL pattern with `*` wildcards (FAQ).
- **Refresh expired link:** 3-dot menu / long-press a download row → "Refresh
  link in browser" → the page opens in the browser → play the media again →
  the captured file shows an **"M" mark** at the top of its icon → tap it →
  "Update existing download link".
- **Long-press a link → "Open link in download editor"** (v12.5+).
- **Smart download (clipboard):** copy a downloadable link anywhere and 1DM
  asks whether to download it.
- **Login/session sharing:** to download private media, log in to the site
  **inside the 1DM browser** (FAQ tip 8). The downloader sends the browser's
  cookies/referer/user-agent with the request — the intent API documents
  `extra_cookies`, `extra_referer`, `extra_useragent`, and v18.0 added an
  "import cookies" option in the browser menu/shortcut strip.
- **Formats:** m3u8, MP-DASH, m3u, ts→mp4 auto-convert after download,
  separate audio+video merge (v20.0 added merging of separate audio and
  video URLs). Some sites serve separate audio/video files; before v20.0
  1DM could not merge them itself.
- **Download editor dialog:** after picking a file, the 1DM download editor
  opens (file name, folder, number of parts, "Use advance download method",
  etc.). Tap Start (FAQ Method 1: "+" → Add link → "Connect" → "Start").
  The download then appears in the 1DM home/downloads list, catalogued by
  type (music, video, document, zip, picture, torrent), with progress,
  pause/resume, and background downloading.
- **Limits:** up to 16 parts per file (free, Play listing); 1DM+ up to
  32 parts (APKPure). YouTube is explicitly NOT supported.

## 5. WebView architecture (how the pieces fit)

| Piece | What it is (verified) |
|---|---|
| Engine | **Android System WebView** (Chromium). FAQ: "Make sure 1DM … and your Webview provider (most likely System Webview or Chrome) is up to date." Lightning: "uses Android's own rendering engine (WebView/Chromium)". |
| Browser base | Lightning Browser fork (`acr.browser.lightning` activities; MPL-2.0 open source). 1DM adds its own download engine, capture, grabber, ad-block lists and settings around it. |
| Activity | One `BrowserActivity` (`MainActivity`; `IncognitoActivity` for private). `BrowserPresenter` orchestrates UI ↔ `TabsRepository` ↔ data repositories. |
| Tabs | **One WebView per tab.** `TabAdapter` bridges one Android `WebView` to one `TabModel`; `WebViewFactory` creates WebViews; `TabsRepository` holds the master tab list and `createTab/deleteTab/selectTab/freeze`. Only the selected tab's WebView is shown; inactive tabs are paused (JS timers can be paused on switch/minimise) and may be frozen/lazy, restored from `BundleStore` (history, titles, URLs). |
| Page pipeline | `TabWebViewClient`: `shouldInterceptRequest()` with `AdBlocker`, `onPageStarted/onPageFinished`, `onReceivedSslError()` (drives the padlock/SSL state), `onReceivedHttpAuthRequest()` (auth dialog). `TabWebChromeClient`: `onProgressChanged()` (progress bar), `onReceivedIcon()` (favicon cache), `onShowFileChooser()` (file upload incl. multiple files, v17.0), geolocation prompts, JS dialogs. |
| Tab previews | `PreviewModel` generates a preview bitmap after page load, cached to disk, shown in the drawer list. |
| Ad blocking | `shouldInterceptRequest` interception against hosts/filter lists ("Manage adblock hosts & filters", auto-update interval); per-site disable via "Disable Adblocker on this website"; popup blocker; third-party tracker blocking. |
| Site settings | Padlock in address bar → Site settings (or long-press padlock). Per-site: ad-block, popup handler, text size (v20.0), capture toggle, desktop UA, WebRTC blocking (v20.0), custom DNS (v20.0). |
| Cookies | Shared between browser and downloader: login in the browser to download private media; `extra_cookies`/`extra_referer`/`extra_useragent` in the intent API; "import cookies" menu option. |
| History/bookmarks | Own stores in the app (history, bookmarks, saved pages in the left nav menu); export/import of settings, bookmarks, history and download list is supported. |
| External integration | `idmdownload`/`1dmdownload` intent scheme for "Download with 1DM" links from other browsers/websites; `video_list`, `subs`, `url_list`, `url_list_delimited` extras for multi-file intents. |
| App size | ~48 MB on Play (tutorial video, Oct 2026) — a full WebView browser + download manager fits in that size. (APKPure lists 18.0 at ~109 MB download; Play size is the ~48 MB figure.) |

### Capture mechanism — what is verified vs inferred

- **Verified:** capture is triggered by *playing* the media; the app "catches the
  link" and shows the top-right notification; switching resolution/source in the
  player re-captures at the new quality; the capture toggle must be on.
- **Inference (not publicly documented, do not treat as fact):** this behaviour
  is consistent with **request-level interception** — the player requests the
  stream URL, 1DM sees the media request and offers it — rather than DOM
  scraping. 1DM's own code for capture is closed source and no public doc
  states whether it uses `shouldInterceptRequest`, a `DownloadListener`, JS
  injection, or another hook. The exact hook is **unverified**.

## 6. Step-by-step user journeys (as observed/documented)

### A. Search
1. Open 1DM → home/downloads list → tap the floating browser button
   (long-press it for Incognito). The browser opens on its start page
   (Google by default in tutorials; start page has search box + shortcuts).
2. Tap the address bar (top, or bottom if that mode is on) and type a query
   or URL. Auto-suggestions appear (v18.0).
3. Press Enter / tap a suggestion. **The same tab navigates in place** —
   the address bar stays visible, a progress indicator runs, the page loads
   in the same WebView. No screen change, no tab switch.
4. Results page: tap a result link → loads in the **same tab**.

### B. Link tap
1. On a page, tap a normal link → it loads in the **same tab**.
2. Tap a link that opens a new window (`target=_blank`, popup) → a **new tab
   opens next to the parent tab** (foreground or background per setting;
   optional "Ask before opening new tabs" dialog).
3. Long-press a link → context menu: open in new tab, open in download
   editor, Open in App, copy link, share, hide element.
4. Long-press Back/Forward → the URL history stack for that tab; pick an
   entry to jump back/forward several steps at once.

### C. Tab switch
1. Swipe from the screen edge (or tap the tabs entry) → the **left
   navigation drawer** slides open over the current page, listing open tabs
   with preview thumbnails, titles and favicons.
2. Tap a tab row → drawer closes, that tab's WebView is shown, its URL in
   the address bar. The previous tab's WebView is paused (JS timers
   optionally paused) and kept frozen in memory/restored from store.
3. Swipe the address bar left/right to move to the next/previous tab
   (accessibility option).
4. In the drawer: drag to reorder; search tabs (v18.0); multi-select to
   refresh/close several (v20.0); close a tab (confirmation dialog,
   optional); new tab button.
5. Tabs survive app restarts (frozen state restored on launch).

### D. Download from browser (video)
1. Open the browser (floating button), navigate to a streaming site, log in
   if the media is private (same browser session/cookies are reused).
2. Play the video. 1DM catches the stream link; a **notification appears at
   the top-right corner** of the browser screen.
3. Tap the notification → list of detected files (qualities as offered by
   the player; switch resolution in the player first if you want a different
   quality).
4. Tap the file you want → the **download editor dialog** opens (name,
   folder, parts, advanced method) → tap **Start**.
5. The browser stays usable; the download appears in the 1DM home/downloads
   list under Videos, with progress, pause/resume, and background completion.
   (Alternative: long-press the video link → "Open link in download editor";
   or Browser menu → Website Grabber → tick files → download.)

## 7. What this means for NeoDM (mapping to the owner's Beta complaints)

1. **"Search feels like a tab switch / goes to another screen"** → In 1DM the
   browser is ONE persistent activity. Fix = keep a single browser screen:
   the omnibox stays mounted; search navigates the *current tab's WebView in
   place*; never push a new screen/route for search results. The address bar
   must show the current tab's URL at all times.
2. **"Site clicks don't work"** → In 1DM a plain link tap loads in the same
   WebView (via `shouldOverrideUrlLoading` returning false / letting the
   WebView handle it); only `target=_blank`/popups open a new tab, placed
   next to the parent, with an optional ask-dialog. Long-press gives a full
   menu (open in new tab, download editor, copy, share). If NeoDM link taps
   do nothing, the likely culprits are the URL-override handler or the
   `WebViewClient` not delegating navigation.
3. **"No tab management"** → 1DM's model is a **drawer, not a grid**: left
   drawer listing tabs with previews + search + drag-reorder + multi-select +
   close confirmation, tabs persisted across launches. This is much cheaper
   to build than Chrome's grid switcher and matches the Lightning code 1DM
   itself ships. A tab-count badge is NOT part of 1DM's documented UI — if
   NeoDM wants one, it is a new addition, not a 1DM behaviour.
4. **Media download flow to copy:** play media → catch link → **top-right
   in-browser notification** (not a floating button over the page, not a
   feed card) → tap → pick file → download editor dialog → Start → row
   appears in Downloads. Plus: address-bar Download button, long-press link
   → "Open link in download editor", Website Grabber for whole-page
   extraction, and "Refresh link in browser" with the "M" mark for expired
   links. Cookies/referer/UA must travel from the WebView session into the
   download request, or private media will fail.

## 8. Not verified / not found in public sources

- Numeric **tab-count badge** on the toolbar — no public source mentions one.
- **"Recently closed tabs"** list — no public source mentions one (session
  restore of open tabs exists instead).
- The **exact internal capture hook** (shouldInterceptRequest vs
  DownloadListener vs JS injection) — 1DM's capture code is closed source.
- The **out-of-the-box default back-button behaviour** (configurable; default
  not stated publicly). Long-press Back/Forward → URL stack is verified.
- Whether 1DM uses `WebView.setDownloadListener` for direct file links —
  not publicly documented; observable behaviour is "direct link → download
  editor".
- The contents of the official tutorial video (YouTube `4VotpvLnTrg`) — linked
  from the Play listing, but no transcript was retrievable; only its
  existence/topic is cited.

## Sources

- Google Play, 1DM: https://play.google.com/store/apps/details?id=idm.internet.download.manager
- Google Play, 1DM+: https://play.google.com/store/apps/details?id=idm.internet.download.manager.plus
- Official FAQ (developer site): https://www.apps2sd.info/idmp/faq and
  https://www.apps2sd.info/idmp/faq?id=28
- Official changelog: https://www.apps2sd.info/idm/changelog.html
- Lightning Browser architecture (DeepWiki):
  https://deepwiki.com/anthonycr/Lightning-Browser and
  https://deepwiki.com/anthonycr/Lightning-Browser/3.3-tab-management-system
- 1DM tutorial guide: https://search.everythingbranded.com/vintage-tips/download-videos-with-1dm-your-ultimate-guide-1764797466
- AppBrain 1DM: https://www.appbrain.com/app/1dm-adblock-browser-video-torrent-downloader/idm.internet.download.manager
- APKPure 1DM+: https://apkpure.net/1dm-browser-video-download/idm.internet.download.manager.plus
- Official video tutorial (linked from Play listing; transcript not retrieved):
  https://www.youtube.com/watch?v=4VotpvLnTrg
- 1DM News Telegram (changelog announcements): https://t.me/s/news_1dm
