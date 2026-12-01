# Spec 021 — Chrome-parity audit of the NeoDM browser

- **Date:** 2026-12-01
- **Status:** AUDIT ONLY — read-only analysis, nothing built, no task ticked
- **Author:** AUDIT lane (subagent, depth 1)
- **Scope:** the whole browser, A to Z, vs Chrome on Android — every flow the owner can touch on his phone
- **Boundary with spec 020:** the two Beta.3 device bugs (Bug 1 — omnibox empty/uneditable; Bug 2 — `target=_blank` opens an empty tab) are owned by the spec 020 FIX lane running in parallel. They are NOT re-listed here as findings; this audit only references them where another finding touches the same code.
- **Boundary with spec 019:** known spec-019 limits are referenced, not re-litigated (cookies travel as an opaque `CredentialRef` only, so login-protected downloads 403; `searchSuggestEnabled` is not consulted; tab-preview capture is our own bitmap cache). The Discover feed = recent history is an owner-accepted honest substitute for Chrome's Discover news feed — not a finding.

## Method

1. Read the browser code (read-only): `FulgurisBrowserHost.kt` (1601 lines, full API map + key sections), `NeoState.kt` (2413 lines, browser sections), `WebPageTab.kt` (long-press, zoom, desktop-mode setter), `WebPageClient.kt` (error paths), `WebPageChromeClient.kt` (JS dialogs, permissions, `onCreateWindow`), `FulgurisDownloadListener.kt` (full), `BrowserScreen.kt`, `OmniboxBar.kt` (dropdown condition only), `TabSwitcherScreen.kt`, `Overlays.kt`, `BrowserDialogs.kt`, `FindBar.kt`, `SiteInfoSheet.kt`, `BrowserLibrary.kt`, `GroupPicker.kt`, `BrowserChrome.kt` (pull-to-refresh), `BrowserDb.kt`/`BrowserSettings.kt` (snapshot), `MainActivity.kt` (file chooser, voice search), `NeoDmApp.kt` (BackHandler), `SettingsScreen.kt` (BROWSER section).
2. Compared each flow against Chrome on Android: web research (sources cited per finding) + the owner's three Chrome target screenshots (`315747_3_49ty.jpg` NTP, `315748_2_qp7y.jpg` omnibox suggestions, `315749_1_m7vl.jpg` tab switcher) + Chrome Help behaviour.
3. Every finding names: severity, Chrome's behaviour (+ source), our behaviour (file + line), root cause, concrete fix plan.

## Severity key

- **P0 — Blocks use / privacy:** the owner hits it in normal use, or it breaks a privacy promise. Fix first.
- **P1 — Wrong vs Chrome:** owner-noticeable wrong behaviour or a dead/misleading control.
- **P2 — Missing:** a Chrome feature that is absent (owner will ask for it sooner or later).
- **P3 — Polish:** cosmetic deviation from Chrome.

## Counts

- P0: **5** (A-01 – A-05)
- P1: **13** (A-06 – A-18)
- P2: **14** (B-01 – B-14)
- P3: **3** (C-01 – C-03)
- **Total findings: 35**
- Verify-on-device items: **4** (V-01 – V-04, not counted as findings — code reading could not settle them)
- Parity-OK (checked, matches Chrome): listed at the end so the fix lane does not re-litigate them.

---

# P0 — Blocks use / privacy

## A-01 — System Back never navigates page history; it drops to the NTP

- **Severity:** P0 — blocks use. The single most-used navigation gesture in any browser is broken.
- **Chrome:** the Android system Back button / edge swipe loads the previous URL in the tab's history. "Chrome uses Android's system Back action to move to the previous page in the active tab's history" (sekin.in). "Either action tells Chrome to load the previous URL in the tab, the same result as tapping the in-menu arrow" (browserhow.com). Only when the tab is at its first entry does Back close the tab / leave Chrome.
- **Ours:** `NeoDmApp.kt:141` — the `BackHandler` on a page does `state.pageUrl = null` (drops to the NTP) without ever calling `state.goBack()`. The toolbar Back button (`BrowserScreen.kt:176-180`) does call `state.goBack()`, so the engine can go back — the system gesture just never asks it to. Net effect: one Back press loses the page entirely (the tab is still open, but the user is dumped on the NTP and must re-find the page).
- **Root cause:** the BackHandler chain was written app-first (fullscreen → sheet → menu → tabs → subPage → `pageUrl = null` → Downloads tab) and never wired the WebView history step in.
- **Fix plan:** in the BackHandler, before `pageUrl = null`: if the current tab `canGoBack`, call `state.goBack()` and consume the press. At the tab's first entry (cannot go back), fall through to the existing chain. Decide explicitly (owner decision, record it): at the NTP, Back currently goes to the Downloads tab; Chrome exits the app from the NTP — keep the app chain or match Chrome, but make it deliberate, not accidental.

## A-02 — Incognito visits ARE recorded in history (privacy leak)

- **Severity:** P0 — privacy. Incognito's one promise is "not saved on this device".
- **Chrome:** "pages visited while using Incognito mode are never stored in browsing history" and "all Incognito tabs remain completely separate from the regular browsing history" (activatesecurity.com). "Browsing history: No [saved]" in incognito (thedroidguy.com).
- **Ours:** two recording paths, neither checks whether the tab is incognito:
  1. `FulgurisBrowserHost.kt:581` `onPageFinished` → `state.recordVisit(url, tab.title…)` — guarded only by `!url.isHomeUri() && !url.isIncognitoUri()`, i.e. it excludes the incognito NTP page itself, but a real site loaded in an incognito tab passes the check.
  2. `FulgurisBrowserHost.kt:621` `updateHistory(title, url)` (called from `WebPageChromeClient.kt:134` `onReceivedTitle`) — same URL-only guard.
  `NeoState.kt:781` `recordVisit` has no incognito parameter at all, so the visit lands in `visitedPages`, the persisted `HistoryStore` (via `onHistoryChange`), the History screen, the Discover feed, and omnibox suggestions. An incognito visit to any site is visible to anyone who opens History afterwards.
- **Root cause:** the incognito guard was written against the URL (the `fulguris://incognito` page) instead of the tab (`tab.isIncognito`). The host never passes the tab's incognito state to the history paths.
- **Fix plan:** gate both paths on `tab.isIncognito` (skip `recordVisit` and `updateHistory` for incognito tabs; also skip the `onHistoryChange` persistence for them). Add a regression test: open an incognito tab, load a URL, assert `history`/`visitedPages` contain no entry for it. Related sub-item: downloads started from an incognito tab are recorded in the Downloads screen permanently — Chrome keeps the file but does not keep it in download history after the session; match that (mark incognito downloads so they are not listed in download history, or purge them when the last incognito tab closes).

## A-03 — Long-press on plain text does nothing (text selection is dead)

- **Severity:** P0 — blocks use. Selecting/copying text is a basic browser function.
- **Chrome:** long-press on text selects the word and shows the floating action bar (Copy, Share, Select all, Web search).
- **Ours:** `WebPageTab.kt ~1340` `onLongPress` calls `webView?.cancelLongPress()` on EVERY long-press, then `longClickPage` (`~1192`) only shows a menu for `IMAGE_TYPE`, `SRC_IMAGE_ANCHOR_TYPE`, `SRC_ANCHOR_TYPE` — for plain text (`UNKNOWN_TYPE`) it does nothing, and the WebView's native long-press (which is what triggers text selection) has already been cancelled. Long-pressing a paragraph selects nothing, copies nothing, shows nothing. The `cancelLongPress()` exists for a real reason (comment: the renderer's stuck long-press state after repeated presses breaks all touch input until reload — regression test `test_cursor_context_menu_repeated_long_press_touch_stays_clean`), so it cannot simply be deleted.
- **Root cause:** the core intercepts the long-press for its custom link/image menu and cancels the WebView's own handling unconditionally, with no fallback path for text.
- **Fix plan:** in `longClickPage`, handle the text case: when the hit-test type is not a link/image, do NOT cancel the native long-press — instead let the WebView perform text selection (call `webView?.requestFocusNodeHref` result handling only for link/image types; for other types, skip `cancelLongPress()` and let the platform selection + floating toolbar appear). Verify the stuck-touch regression does not return (re-run the cursor context-menu regression test). Verify on the owner's phone: long-press a paragraph → word selected + Copy/Share bar appears.

## A-04 — "Desktop site" toggle changes the UA but never reloads, so the page stays mobile

- **Severity:** P0 — the toggle looks functional and does nothing visible.
- **Chrome:** toggling "Desktop site" reloads the page with the desktop user agent; the page re-renders as its desktop layout.
- **Ours:** `FulgurisBrowserHost.kt:1031-1035` `setDesktopSite` only does `tab.desktopMode = enabled`; the setter (`WebPageTab.kt:261-270`) only swaps `settings.userAgentString`. No reload is issued anywhere in the path (`NeoState.kt:1623` `toggleDesktopSite` → bridge → setter). The server already served mobile HTML; changing the UA string after the fact changes nothing on screen until the user manually reloads — and nothing tells them to.
- **Root cause:** the setter was treated as the whole toggle; the reload step Chrome performs was never added.
- **Fix plan:** after setting `desktopMode`, call `tab.reload(...)` (same as `reloadCurrent`, `FulgurisBrowserHost.kt:1027`). Apply to both entry points (overflow-menu toggle and the per-site desktop-mode switch in the site-info sheet, `FulgurisBrowserHost.kt:272-283`, which also only flips the flag). Regression test: toggle desktop on a page, assert a reload was issued with the desktop UA.

## A-05 — HTTP 404/500 shows our error card and hides the site's own error page

- **Severity:** P0 — wrong vs Chrome, owner-noticeable on every dead link.
- **Chrome:** for an HTTP error (404, 500, …) Chrome renders the server's own response body — the site's custom 404 page. A browser error page appears only for transport failures (no network, DNS failure), and then with the specific `ERR_` code.
- **Ours:** `WebPageClient.kt:874-890` `onReceivedHttpError` calls `host.onPageError(tab, url, "HTTP ${statusCode}")` for ANY main-frame HTTP status ≥ 400. `NeoState.kt:1992` `showPageError` sets `pageError`, and `BrowserScreen.kt:96` draws `PageErrorCard` (`:447`) as an overlay on top of the page content — covering the site's own 404 page with "Couldn't load this page / HTTP 404" and a Retry button. The comment in the code ("without this a 404 would show nothing at all") is wrong: the WebView renders the server's 404 body by itself.
- **Root cause:** `onReceivedHttpError` was added to cover the (correct) observation that the deprecated `onReceivedError` never fires on modern Android — but it over-corrected by treating an HTTP status as a failed load.
- **Fix plan:** do NOT call `onPageError` for HTTP status errors; let the WebView render the server body. Keep the card only for `onReceivedError` (transport/DNS failures, `WebPageClient.kt:467-483`, main-frame only). Regression test: load a URL that returns 404 with a body → assert no `pageError` is set and the body is visible; load a non-existent host → assert the card appears.

---

# P1 — Wrong vs Chrome

## A-06 — "Clear browsing data" wipes everything in one tap, no dialog / time range / confirmation — and leaves History untouched

- **Severity:** P1 — destructive, one mis-tap from losing all logins; and half the job is not done.
- **Chrome:** a dialog with a time range (Last 15 minutes / Last hour / Last 24 hours / Last 7 days / Last 4 weeks / All time) and checkboxes per category (Browsing history, Cookies and site data, Cached images and files, …) plus a confirm button (cloudinfra.net; ecorpit.com). Clearing history also removes NTP shortcuts and address-bar predictions for those sites.
- **Ours:** `FulgurisBrowserHost.kt:994` `clearBrowsingData` + `NeoState.kt:1600` — one menu tap immediately wipes cookies + cache + storage + form data + WebView history + client certs, with no dialog, no time range, no confirmation. And it does NOT clear the app's `HistoryStore` — the History screen list remains after the wipe, so the user thinks clearing failed (or their history survives a "clear").
- **Root cause:** the menu action was wired straight to the destructive call; the app-side history store was never included in the clear path.
- **Fix plan:** build a "Clear browsing data" dialog (time-range dropdown + checkboxes: Browsing history / Cookies and site data / Cached images and files, defaulting to Chrome's defaults) with a confirm step; wire each checked category to the matching clear (history → also clear `HistoryStore` + `visitedPages` + omnibox history source; cookies → cookie manager + storage; cache → WebView cache). Never clear without the dialog.

## A-07 — SSL error is a dismissible dialog with "Remember my choice" instead of a full-page interstitial

- **Severity:** P1 — wrong vs Chrome, and the "remember" option is a security-relevant difference.
- **Chrome:** a full-page interstitial — "Your connection is not private", the site name, and the error code in small capitals (`NET::ERR_CERT_AUTHORITY_INVALID`, `NET::ERR_CERT_DATE_INVALID`, …) under the message; "Advanced" reveals "Proceed to [site] (unsafe)". Chrome never offers to remember an SSL bypass (ssldragon.com; support.google.com).
- **Ours:** `WebPageClient.kt:560` `onReceivedSslError` → a dialog (`BrowserDialogs.kt`, "Remember my choice for this site" at lines 340 and 419). A dialog can be dismissed without reading it, it shows no `NET::ERR_` code, and "remember" persists a certificate bypass for the site — the one thing Chrome deliberately refuses to do.
- **Root cause:** the fork kept Fulguris's dialog-shaped SSL handling instead of Chrome's interstitial shape.
- **Fix plan:** replace the dialog with a full-page interstitial (same overlay slot as `PageErrorCard`, `BrowserScreen.kt:96`): heading, site name, the `NET::ERR_` code for the failure, "Advanced" → "Proceed anyway (unsafe)" + "Back to safety". Drop the "Remember my choice" option entirely; a bypass, if taken, applies to that one load only and is never persisted. (The interstitial can reuse the existing SSL-proceed plumbing; only the presentation and the persistence change.)

## A-08 — No incognito indicator anywhere (the incognito tab looks identical to a normal tab)

- **Severity:** P1 — the user cannot tell they are incognito; combined with A-02 this is how the leak goes unnoticed.
- **Chrome:** an incognito tab is unmistakable — dark NTP with "You've gone Incognito" + explanation, incognito icon in the toolbar, incognito tabs grouped separately in the switcher (thedroidguy.com; activatesecurity.com).
- **Ours:** `BrowserScreen.kt:225-259` — the NTP is the same cream NTP regardless of tab; the toolbar shows the same tab-count badge; `TabSwitcherScreen.kt` shows no incognito badge on incognito cards. Nothing in the UI reflects `BrowserTab.isIncognito` (which exists and is plumbed).
- **Root cause:** the incognito state was wired at the engine level (separate profile, `Incognito.kt`) but never surfaced in any Compose screen.
- **Fix plan:** (1) incognito NTP variant: dark background + Ghost icon + "You've gone Incognito" + one-line explanation (history/cookies not saved); (2) toolbar: show the incognito icon instead of/instead of the tab count while an incognito tab is current; (3) switcher: badge incognito cards (Ghost icon + dark tint). All three read the existing `isIncognito` flag.

## A-09 — Tab groups are created but unreachable and invisible (GroupPicker is dead UI)

- **Severity:** P1 — a shipped feature that cannot be used.
- **Chrome:** long-press a tab card → menu (Close, Duplicate, Group, …); grouped tabs show with a group header/colour in the switcher.
- **Ours:** `NeoState.kt:955` `groupPickerOpen` is never set to `true` anywhere (only set `false` at `:994`); `TabSwitcherScreen.kt` cards have only `clickable`, no long-press/`combinedClickable`, so `GroupPicker.kt` (which the KDoc says opens on long-press of a tab card) can never open. `tabGroups` (`NeoState.kt:952-1023`) is only consumed by the dead picker, so a group created via the menu's "Add tab to new group" is invisible in the switcher. `NeoState.moveTab` (drag-reorder) likewise has no UI.
- **Root cause:** the switcher was built without the long-press gesture; the picker was written against a gesture that was never added.
- **Fix plan:** add `combinedClickable` to tab cards (tap = switch, long-press = open the tab menu: Duplicate / Move to group / Close — reusing `GroupPicker.kt`); render groups in the switcher (group header + grouped cards); wire `moveTab` to a drag handle or drop the dead function. Regression test: long-press a card → picker opens; move a tab to a group → group renders.

## A-10 — File chooser ignores the page's `accept` types and always offers multi-pick

- **Severity:** P1 — wrong vs Chrome; a page asking for `image/*` gets a generic picker, and a single-file input gets a multi picker.
- **Chrome:** the picker honours `accept` (e.g. `image/*`, `.pdf`) and `multiple` from the `<input type=file>`.
- **Ours:** `FulgurisBrowserHost.kt:831-835` `showFileChooser` — the comment admits it: "The core does not forward the page's accept types / multiple flag — request a multi-pick (a single pick still works)"; it always invokes `state.onFileChooserRequest?.invoke(true, emptyArray())`. `MainActivity.kt:637` then launches the multi picker with `arrayOf("*/*")` always. Two levels drop the information: the core never forwards it, and the Activity never uses what it is given.
- **Root cause:** the `WebChromeClient.onShowFileChooser` parameters (`fileChooserParams.acceptTypes`, `fileChooserParams.mode`) are not plumbed through `FulgurisHost.showFileChooser` / `NeoState.onFileChooserRequest`.
- **Fix plan:** plumb `acceptTypes` + `multiple` from `onShowFileChooser` through the host into `NeoState.onFileChooserRequest`, and in `MainActivity` launch the single picker with the real accept types when `multiple == false`, the multi picker with the real types when `multiple == true`. Regression test with a page that has `<input type=file accept="image/*">` and one with `multiple`.

## A-11 — Menu "Desktop site" has no checked state

- **Severity:** P1 — the user cannot tell whether desktop mode is on.
- **Chrome:** the overflow menu's "Desktop site" row shows a checkbox reflecting the current state.
- **Ours:** `Overlays.kt` `BrowserMenu` — "Desktop site" is a plain row; `state.desktopSite` exists (`NeoState.kt:1623`) but the menu never reads it.
- **Root cause:** the menu item was written without binding the state it toggles.
- **Fix plan:** bind the row to `state.desktopSite` (checked indicator, Chrome-style). Same pass: check the other toggle rows in the menu for the same omission.

## A-12 — The overflow menu has TWO "Downloads" rows

- **Severity:** P1 — polish-level duplication, but it is in the menu the owner opens constantly.
- **Chrome:** one Downloads entry.
- **Ours:** `Overlays.kt` `BrowserMenu` contains both a `RoundAction` "Downloads" and a `MenuItem` "Downloads".
- **Root cause:** the menu was assembled from two sources (spec 016 round actions + spec 019 menu items) without de-duplication.
- **Fix plan:** keep one Downloads row (the MenuItem, matching Chrome's menu); remove the duplicate.

## A-13 — Error card shows a raw reason string, no `ERR_` code, no friendly message, no Details

- **Severity:** P1 — the card is unhelpful; the owner cannot tell a DNS failure from no-network.
- **Chrome:** the error page names the problem in plain language AND prints the code (`ERR_NAME_NOT_RESOLVED`, `ERR_INTERNET_DISCONNECTED`, …) with a "Details" expander.
- **Ours:** `WebPageClient.kt:467-483` passes `error?.description?.toString()` straight through (`"net::ERR_NAME_NOT_RESOLVED"` as the whole reason), and `PageErrorCard` (`BrowserScreen.kt:447`) prints it verbatim. No friendly message, no code extraction, no Details.
- **Root cause:** the WebView `WebResourceError.description` was treated as display text.
- **Fix plan:** map `errorCode`/`description` to a friendly message + the canonical `ERR_` code (map the common codes: `ERR_INTERNET_DISCONNECTED`, `ERR_NAME_NOT_RESOLVED`, `ERR_CONNECTION_TIMED_OUT`, `ERR_CONNECTION_REFUSED`, `ERR_SSL_*` → the SSL interstitial, A-07); show message + code + "Details" with the raw description; keep Retry.

## A-14 — JS dialogs are WebView system dialogs; the app's own JS dialog is dead code

- **Severity:** P1 — inconsistent UI (a system dialog in the middle of a themed browser) + dead code that looks live.
- **Chrome:** `alert()`/`confirm()`/`prompt()` show Chrome-styled dialogs with the page origin.
- **Ours:** `WebPageChromeClient.kt:159-189` `onJsAlert`/`onJsConfirm`/`onJsPrompt`/`onJsBeforeUnload` all `return super` (WebView system default). `NeoState.kt:1255` `showJsDialog` exists and `BrowserDialogs.kt` has a themed `BrowserJsDialog`, but nothing in the codebase ever calls `showJsDialog` — the core never routes JS dialogs to the host, so the bridge's `answerJs*` methods are no-ops (spec 019 already notes this).
- **Root cause:** the forked chrome client was left on the WebView default; the app-side dialog was built against a routing that was never added.
- **Fix plan:** either route the four JS callbacks through the host to `state.showJsDialog` + the themed `BrowserJsDialog` (preferred — one consistent UI), or delete the dead `BrowserJsDialog`/`showJsDialog`/`answerJs*` code and accept the system dialogs deliberately. Do not leave both.

## A-15 — "Close all tabs" exists in code but has no UI entry

- **Severity:** P1 — a Chrome switcher staple is missing; the only way to close many tabs is one by one.
- **Chrome:** the tab switcher's menu has "Close all tabs" (and "Close all Incognito tabs" while incognito).
- **Ours:** `NeoState.kt:1094` `closeAllTabs` → `FulgurisBrowserHost.kt:1065` `closeAllTabs` both exist and work, but a grep for callers finds none — no menu item, no switcher action calls them. `TabSwitcherScreen.kt` has no close-all affordance at all.
- **Root cause:** the function was written for the bridge without a UI caller.
- **Fix plan:** add "Close all tabs" to the switcher menu (and "Close all Incognito tabs" when any incognito tab is open); route to the existing functions. Note: closing all tabs currently captures each into Recently closed (cap 25, `FulgurisBrowserHost.kt:1515-1534`) — keep that, and pair it with A-18's undo snackbar.

## A-16 — Per-site text size only applies on the NEXT load, not immediately

- **Severity:** P1 — the +/- control appears to do nothing.
- **Chrome:** text scaling in site settings applies live to the current page.
- **Ours:** `FulgurisBrowserHost.kt:272-283` `onSiteSettingsChanged` — the comment says it: "The tab re-reads its domain settings on the next load; desktop mode applies immediately (UA swap)". The text-size value is persisted (`BrowserPrefsStore.kt:109`) and `WebPageTab.kt:651` applies it at tab creation (`settings.textZoom = prefs.browserTextSize + 50`), but changing it for the current site does nothing until the next navigation.
- **Root cause:** the live-apply step for `textZoom` was never added (only desktop mode got the immediate path, and that one is itself broken — A-04).
- **Fix plan:** on a text-size change, apply `webView.settings.textZoom` to the current tab immediately (no reload needed for text zoom — WebView re-lays out). Regression test: change text size → assert the live tab's `textZoom` changed without a reload.

## A-17 — Blob downloads buffer the whole file in memory as base64 (OOM risk) and show no progress

- **Severity:** P1 — a large video blob download can crash the app; and the user sees nothing until it either finishes or dies.
- **Chrome:** downloads stream to disk with a progress indicator.
- **Ours:** `FulgurisDownloadListener.kt:189-228` `saveBlobDataUrl` reads the blob out of the page as a base64 data URL, `Base64.decode`s the whole thing into one byte array, then writes it to MediaStore. A multi-hundred-MB video blob means a multi-hundred-MB base64 string + a decoded byte array in RAM on a 2–4 GB phone. `FulgurisBrowserHost.kt:650` `onBlobDownloadProgress` has no progress UI — only a completion toast.
- **Root cause:** the blob hand-off was implemented as "read whole blob, then write" (simplest correct shape for small files), with no streaming path and no progress surface.
- **Fix plan:** stream the blob in chunks (read the data URL / blob in slices via the JS bridge, or hand the blob URL to the engine's downloader where the scheme allows) instead of one giant decode; show a determinate progress UI (download bubble / notification with percent, reusing `onBlobDownloadProgress`) while it runs; cap the in-memory path with a size guard that falls back to a user-visible "too large to save this way" message rather than an OOM. Verify with a ≥200 MB blob on the owner's class of device.

## A-18 — No "Tab closed — Undo" snackbar

- **Severity:** P1 — one mis-tap loses a tab with no quick recovery (the switcher's Recently closed section is two taps away).
- **Chrome:** closing a tab shows a snackbar "Tab closed" with Undo.
- **Ours:** `FulgurisBrowserHost.kt:1515-1534` `deleteTabAt` captures the tab into Recently closed (non-incognito, cap 25) and deletes it — no transient Undo is offered anywhere.
- **Root cause:** the recovery path was built (Recently closed) but the transient Undo was never added.
- **Fix plan:** after a tab close, show a snackbar "Tab closed" with an Undo action that calls the existing `restoreClosedTab` for that entry; auto-dismiss after a few seconds. Keep Recently closed as the longer-lived recovery path.

---

# P2 — Missing

## B-01 — History has no search, no date grouping, and is capped at 100 entries

- **Severity:** P2 — missing.
- **Chrome:** History has a search field and groups entries by day; it keeps ~90 days of history.
- **Ours:** `BrowserLibrary.kt` — flat newest-first list, no search field, no date headers. `NeoState.kt:417` `MAX_VISITED_PAGES = 100` — the whole history (in-memory `visitedPages` and the persisted store, `:772-792`) is capped at 100 entries, so anything older than the last 100 visits is gone.
- **Root cause:** the History screen was built as a minimal list; the cap was set for the omnibox's needs, not for a history archive.
- **Fix plan:** add a search field to the History screen (filter by title/URL); group by day ("Today", "Yesterday", date); raise the persisted cap (e.g. 1000 entries / 90 days) while keeping the omnibox's in-memory working set small.

## B-02 — Bookmarks have no rename/edit and no folders

- **Severity:** P2 — missing.
- **Chrome:** bookmarks can be renamed, edited (URL), moved between folders, and organised in folders.
- **Ours:** `BrowserLibrary.kt` — the Bookmarks screen only opens and deletes (trash). `BookmarkStore` has no rename/edit/folder concept.
- **Fix plan:** add rename (edit title) + edit URL on a bookmark (long-press or an edit affordance); add folders (at least one level: create folder, move bookmark into a folder, list by folder). Keep the existing add/delete behaviour.

## B-03 — Recently closed shows only the 5 most recent, with no full list

- **Severity:** P2 — missing.
- **Chrome:** History → "Recently closed" lists all recently closed tabs.
- **Ours:** the host keeps 25 (`FulgurisBrowserHost.kt:458` `MAX_RECENTLY_CLOSED = 25`, `:1515-1534`) but `TabSwitcherScreen.kt` shows only the 5 most recent; there is no full list anywhere.
- **Fix plan:** add a "Recently closed" full list (from the History screen or the switcher, showing all 25) with restore per entry.

## B-04 — No "Set as default browser" setting

- **Severity:** P2 — missing.
- **Chrome:** Settings has "Default browser" (opens the system default-browser picker).
- **Ours:** a grep for "default browser" / `RoleManager` / `ACTION_MANAGE_DEFAULT_APPS` across `app/src/main/java` finds nothing.
- **Fix plan:** add a Settings → Browser → "Default browser" row that opens the system role/default-apps picker (`RoleManager` on API 29+ / `Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS`) and shows whether NeoDM is currently the default.

## B-05 — No global site-permissions list in Settings

- **Severity:** P2 — missing.
- **Chrome:** Settings → Site settings lists every site with granted/blocked permissions, editable per site.
- **Ours:** `SettingsScreen.kt` BROWSER section — the "Site permissions" row only shows a toast ("managed per site in the browser"). Per-site permissions exist (site-info sheet, `SiteInfoSheet.kt`, 4 permissions cycling Ask→Allow→Block) but there is no way to review or revoke them all in one place.
- **Fix plan:** add a Settings → "Site permissions" screen listing sites with stored permission grants (from `SitePermissionStore`) with per-site revoke/reset.

## B-06 — Settings → Browser is missing Homepage, Data saver, DNT/GPC/Safe Browsing, and global text scaling

- **Severity:** P2 — missing (several exist as snapshot fields with no UI).
- **Chrome:** Settings has Homepage, Data Saver / Lite mode, "Do Not Track", Safe Browsing, and Accessibility → Text scaling.
- **Ours:** `SettingsScreen.kt:140-165` BROWSER section has only Search engine, Ad & tracker blocker, HTTPS-only mode, Site permissions (toast). `BrowserSettings.kt` snapshot already carries `dataSaverEnabled`, `dntEnabled`, `gpcEnabled`, `safeBrowsingEnabled` — all with no UI. `FulgurisBrowserHost.kt:325` hardcodes `browserTextSize = 50` (100%) with no global setting (only the per-site +/- in the site-info sheet, which itself needs a reload — A-16).
- **Fix plan:** add the missing rows and wire them to the existing snapshot fields (Data saver → `Save-Data` header, already in the core; DNT/GPC → request headers; Safe Browsing → WebView safe-browsing setting; Homepage → the NTP/home URL used by `loadHomePage`; global text scaling → `browserTextSize`). Do not add a row without wiring it — a dead toggle is worse than a missing one (see the Beta fix plan's "fake settings" history).

## B-07 — Long-press link/image menu is missing Chrome's items

- **Severity:** P2 — missing.
- **Chrome:** long-press a link offers "Open in new tab", "Open in new tab in group", "Copy link address", "Copy link text", "Download link", "Share link"; long-press an image offers "Search image with Google Lens", "Download image", "Open image in new tab", "Copy image link", "Share image".
- **Ours:** `NeoState.kt:1747-1885` — link menu: new tab / download / copy / share / incognito; image menu: new tab / download / copy URL / share. Missing: "Copy link text", "Search image with Google Lens", "Open link in new tab in group".
- **Fix plan:** add the three missing items ("Copy link text" needs the anchor text from `requestFocusNodeHref`'s `title` field, which is already fetched; "Search image with Google Lens" opens a Lens search for the image URL; "Open link in new tab in group" reuses the tab-group plumbing from A-09).

## B-08 — "Add to home screen" uses the app launcher icon and offers no name editing

- **Severity:** P2 — missing.
- **Chrome:** Add to Home screen creates a shortcut with the site's own icon (favicon / manifest icon) and an editable name.
- **Ours:** `FulgurisBrowserHost.kt:1130` `addToHomeScreen` — uses `R.mipmap.ic_launcher` (the NeoDM icon) and no name editing.
- **Fix plan:** use the tab's favicon (already received via `onReceivedIcon`, `WebPageChromeClient.kt:97`) as the shortcut icon (fall back to the launcher icon only when there is no favicon); let the user edit the shortcut name before adding (prefilled with the page title).

## B-09 — Blocked pop-up is a toast with no recourse

- **Severity:** P2 — missing.
- **Chrome:** a blocked pop-up shows an infobar: "Pop-up blocked" with "Always show" / allow-once actions.
- **Ours:** `FulgurisBrowserHost.kt:862` `onCreateWindow` returns `false` + a toast "Pop-up blocked" when `!isUserGesture`. No way to allow the pop-up, even once. (The user-gesture path — Bug 2 of spec 020 — is owned by the spec 020 lane; this finding is only about the blocked case.)
- **Fix plan:** replace the toast with an infobar/snackbar "Pop-up blocked" with actions "Show" (open the blocked URL once) and "Always allow for this site" (persist a per-site pop-up exception in site settings).

## B-10 — Non-Google search engines get no network suggestions

- **Severity:** P2 — missing.
- **Chrome:** the omnibox fetches suggestions from whichever engine is the default.
- **Ours:** `NeoState.kt:803` `omniboxSuggestions` — Google Suggest only when the engine is Google; DuckDuckGo/Bing/Brave/Ecosia get history/bookmark suggestions only. (Spec 019 notes this as deliberate; it is still a parity gap for anyone who switches engine.)
- **Fix plan:** add per-engine suggestion endpoints (DDG `ac.duckduckgo.com`, Bing `api.bing.com/osjson.aspx`, Brave `search.brave.com/api/suggest`, Ecosia) behind the same suggest call, or document the limitation in the engine picker. Prefer the endpoints — a picker that silently degrades suggestions is a trap.

## B-11 — No in-browser download progress (only a toast, then the Downloads screen)

- **Severity:** P2 — missing.
- **Chrome:** a download bubble / notification shows live progress, and the download appears in the downloads list with progress.
- **Ours:** a browser download shows a toast at start and at completion; `FulgurisBrowserHost.kt:650` `onBlobDownloadProgress` has no progress UI; the only progress surface is the Downloads screen (which the user must navigate to). The editor dialog (1DM shape, owner-approved) is the pre-download step, not a progress surface.
- **Fix plan:** show a download progress indicator in the browser (a download bubble anchored to the toolbar, or a progress notification) fed by `onBlobDownloadProgress` for blobs and by the engine's progress for normal downloads; tapping it opens the Downloads screen.

## B-12 — Duplicate tab loads the URL fresh; its history is not copied

- **Severity:** P2 — missing (spec 019 known liveness limit, user-visible).
- **Chrome:** duplicating a tab copies the tab with its back/forward history.
- **Ours:** `FulgurisBrowserHost.kt:1081` `duplicateTab` loads the URL fresh in a new tab; the back/forward history is not duplicated.
- **Fix plan:** copy the source tab's `WebBackForwardList` (via `WebView.saveState`/`restoreState` on a cloned state, or `copyBackForwardList`) into the new tab so Back works in the duplicate. (Only reachable from the UI once A-09's tab long-press menu exists — implement together with it.)

## B-13 — Ad-block toggle applies only to tabs created after the toggle

- **Severity:** P2 — wrong vs Chrome (spec 019 known limit, user-visible).
- **Chrome:** toggling the ad blocker applies immediately to the current tab (it reloads with the new setting).
- **Ours:** the core captures the `AdBlocker` at tab creation, so flipping the toggle does nothing to the open tab until it is closed and re-opened.
- **Fix plan:** on toggle, re-apply the blocker to the current tab and reload it (same reload step as A-04). Regression test: toggle on a loaded page → assert the tab reloads with blocking active.

## B-14 — Tab count badge shows the raw number past 99 (Chrome shows ":D")

- **Severity:** P2 — cosmetic parity, trivial.
- **Chrome:** the tab counter shows the number up to 99, then ":D" (smiley) for 100+.
- **Ours:** `BrowserScreen.kt:149,197` `TabCountButton` shows the raw count at any size.
- **Fix plan:** cap the badge text at "99", show ":D" at 100+.

---

# P3 — Polish

## C-01 — The NTP "G" is bold text, not the colourful Google G logo

- **Severity:** P3 — polish.
- **Chrome:** the omnibox on the NTP shows the multicolour Google "G" (owner's screenshot `315747_3_49ty.jpg`).
- **Ours:** a bold text "G" (spec 019).
- **Fix plan:** use the multicolour G asset in the NTP omnibox (and in the page omnibox when the engine is Google). Asset rule: use the real Google "G" logo asset (library/brand asset), do not draw a look-alike.

## C-02 — Pull-to-refresh is not a Chrome Android behaviour and can fight pages that have their own

- **Severity:** P3 — polish / deviation.
- **Chrome:** Android Chrome has no pull-to-refresh; the page scrolls, and pages with their own pull-to-refresh (X, Gmail web, …) own the gesture.
- **Ours:** `BrowserChrome.kt:139-156` `BrowserPullToRefresh` wraps every page; `FulgurisBrowserPage.kt` passes `isRefreshing = pageProgress in (0,1)`, so the spinner also shows during any page load. The M3 `PullToRefreshBox` consumes the pull gesture at scroll-top, so a page's own pull-to-refresh never fires.
- **Fix plan:** decide deliberately (owner call): keep it as a NeoDM feature, or drop it to match Chrome. If kept, scope it so it does not swallow the gesture on pages that implement their own pull-to-refresh, and do not tie `isRefreshing` to page-load progress (a loading spinner is not a refresh spinner).

## C-03 — NTP shortcuts row: verify the 5th item is not cut off (Beta.2 complaint)

- **Severity:** P3 — polish, needs a phone check.
- **Chrome:** the NTP shortcuts row scrolls horizontally; no item is half-visible at rest.
- **Ours:** spec 019 rebuilt the NTP with shortcuts + real favicons; the row's scroll behaviour was not re-verified in this audit (Beta.2's complaint #4 was exactly a half-visible 5th item, "S…"). Code reading of `BrowserScreen.kt:230-475` did not settle it.
- **Fix plan:** verify on the owner's phone (or in the preview): scroll the shortcuts row; if an item is half-visible at rest, make the row snap/scroll cleanly and show a full count. Fold the verdict into V-02 if it needs the device.

---

# Verify on device (not findings — code reading could not settle them)

- **V-01 — Omnibox dropdown dismiss on page tap.** `OmniboxBar.kt:186` shows the dropdown while the field is focused; `FulgurisBrowserHost.onSingleTapUp` is a no-op ("nothing to dismiss yet"). Whether tapping the WebView clears Compose focus and closes the dropdown is not settled by reading. Verify on phone: open the dropdown, tap the page — the dropdown must close. (Spec 020 lane owns the omnibox; hand this check to them.)
- **V-02 — Shortcuts row scroll (see C-03).**
- **V-03 — Clipboard row.** The omnibox "Text you copied" row (Chrome screenshot `315748_2_qp7y.jpg`) should appear only when the clipboard holds text, and tapping it fills the field. Verify it appears and fills correctly; if it never appears, that is a B-class gap.
- **V-04 — Lock icon vs HTTP.** The toolbar lock must show the secure state for HTTPS and the "Not secure" state for HTTP, driven by `siteInfoIsSecure`. Verify visually on an HTTP page.

---

# Verified parity-OK (checked — matches Chrome; do not re-litigate)

- Tab count effectively uncapped (`maxTabCount = 10000`, toast unreachable in practice).
- Closing the last tab auto-opens a fresh home tab (`showNoTabs`) — matches Chrome's NTP-on-last-close.
- New tab goes to the end of the list; `target=_blank` goes after its parent (`FulgurisBrowserHost.kt:913`) — Chrome's placement (the empty-tab half of Bug 2 is spec 020's fix).
- `restoreClosedTab` restores with history (frozen state).
- `recordVisit` dedupes by URL; history skips home/incognito NTP URIs.
- Pinch-to-zoom works, on-screen zoom controls hidden (`WebPageTab.kt:787-789`).
- QR scan resolves input and opens it (`QrScanner.kt:118-121`); voice search submits (`NeoState.kt:1408-1412`).
- Toolbar Back/Forward buttons appear only when the tab can move (`BrowserScreen.kt:172-180`) — Chrome 150 added the same toolbar back button.
- File chooser single/multi wiring exists in `MainActivity.kt:637` (the `accept` values are what is dropped — A-10).
- Download editor dialog flow (1DM shape) is owner-approved; not a Chrome gap.
- Discover feed = recent history is an owner-accepted honest substitute for Chrome's Discover news feed.
- NTP "AI Mode" + "Incognito" pills match the owner's Chrome screenshot (`315747_3_49ty.jpg`) — they are in his Chrome, so they are the target.
- `onCreateWindow` user-gesture path exists (`FulgurisBrowserHost.kt:862`, `TabInitializer.kt:120`) — the empty-tab symptom is spec 020 Bug 2.

---

# Recommended fix order (for the fix lane)

1. **Wave 1 — P0 (A-01 – A-05):** Back navigation, incognito leak, text selection, desktop-site reload, HTTP-error card. These are the five the owner will hit first on his phone.
2. **Wave 2 — P1 (A-06 – A-18):** clear-data dialog, SSL interstitial, incognito indicator, tab groups UI, file chooser, menu states/duplication, error-code mapping, JS dialogs, close-all, live text size, blob streaming + progress, undo snackbar.
3. **Wave 3 — P2 (B-01 – B-14):** history search/grouping/cap, bookmark edit/folders, recently-closed full list, default browser, site-permissions list, missing Settings rows, long-press menu items, home-screen shortcut, pop-up infobar, per-engine suggestions, download progress, duplicate-with-history, live ad-block, ":D" badge.
4. **Wave 4 — P3 (C-01 – C-03):** G logo, pull-to-refresh decision, shortcuts row.
5. **Device verification (V-01 – V-04)** alongside the Beta.4 build on the owner's Poco M3 — the phone is the only proof for the rendered NTP/omnibox/switcher and for the gesture-level items.

---

# Fix log — Wave 1 (FIX-021 lane, 2026-12-01)

All five P0 findings fixed, regression-tested, tasks ticked. Proof (JUnit XMLs on disk): `:app` NeoStateBrowserTest **13/13** (5 new: A-01 ×4, A-02 ×1), FulgurisBrowserHandoffTest **14/14** (A-04, A-05 rewritten, A-02 positive control); `:fulguris-core` WebPageTabLongPressTest **2/2** (A-03). 0 failures, 0 skipped.

- **A-01** — `NeoState.handleBack()` extracted from the `NeoDmApp.kt` BackHandler (same branch order, same `enabled` condition); the composable now delegates to it. NTP-Back decision recorded in the function: Back from the NTP goes to the Downloads tab (NeoDM is a download manager; Downloads is the app's home — Chrome exits from its NTP, but here the owner would lose the app).
- **A-02** — `recordVisit(url, title, incognito)` returns early for incognito (no entry in `visitedPages`, persisted `history`, or `HistoryStore`); the host's `onPageFinished` and `updateHistory` both gate on `tab.isIncognito`.
- **A-03** — `WebPageTab.onLongPress` reads the hit-test type first; only link/image types are intercepted for the custom menu. Pure decision function `WebPageTab.shouldInterceptLongPress` added for unit testing.
- **A-04** — `FulgurisBrowserHost.setDesktopSite` calls `tab.reload()` after the UA swap; same reload in `onSiteSettingsChanged` when the desktop flag changes.
- **A-05** — `WebPageClient.onReceivedHttpError` no longer calls `host.onPageError`; the WebView renders the server's own 404/500 body. The error card stays only for transport/DNS failures (`onReceivedError`, main frame). The old handoff test that asserted a 404 raises the card was rewritten to the new behaviour; a transport-error leg was added via a test-only `android.webkit.TestWebResourceError` (the real `WebResourceError` constructor is package-private, so the fake must live in the `android.webkit` package).

## Honest gaps (Wave 1)

- **A-02 downloads sub-item — NOT done.** Incognito-started downloads are not filtered from download history: `EnqueueRequest` (core-engine) carries no incognito flag, the engine assigns IDs asynchronously, and the UI `Download` model carries no URL/origin, so there is no clean app-layer way to identify incognito downloads. Needs an engine change (an `incognito` flag on EnqueueRequest → DownloadSummary → Download, then filter in `updateDownloads` when no incognito tab is open). Chrome keeps the downloaded *files* but drops them from the download *list* — the file part we already match; the list part is the open gap.
- **A-02 host-level incognito test — not feasible under Robolectric.** `IncognitoManager` gates on `WebViewFeature.isFeatureSupported(MULTI_PROFILE)`, which is false on the JVM, so `host.openTab(url, incognito=true)` returns a dummy tab. Proof is the state-level test (`recordVisit` incognito) + the positive control (`host.onPageFinished` on a normal tab records) + code review of the two gates. A real incognito tab needs a device/emulator with multi-profile WebView.
- **A-03 device-level long-press regression — no test file in the tree.** The audit referenced `test_cursor_context_menu_repeated_long_press_touch_stays_clean`; no such test exists in the tree, so it was referenced only in a comment in `WebPageTab.kt`. The pure-function test proves the decision; the gesture itself (repeated long-press, touch staying clean) is phone-only (V-01/V-02 territory).
- **A-04/A-05 test limits (Robolectric):** the client's `onPageFinished` skips under Robolectric (shadow WebView progress is never 100), so the A-02 positive control drives `host.onPageFinished` directly; `commitLoad` does not move `tab.url` (it prefers the WebView's loaded URL), so the A-04 reload proof is `isLoading` (settled via `stopLoading()`, re-armed by the reload) plus the desktop UA string. The real reload on the phone is V-01 territory.
- **A-01 is state-level only.** `handleBack()` is unit-tested; the composable `BackHandler` wiring (enabled condition, actual system-Back dispatch) is not covered by a Compose test and needs the phone.

- Back navigation: browserhow.com "Navigate Forward and Backward in Chrome on Android"; sekin.in "Chrome on Android: How to Go Back and Forward" (system Back = previous page in tab history; forward via the overflow menu).
- Incognito: activatesecurity.com "Clear Browsing History on Android" (incognito pages never stored; tabs separate from regular history); thedroidguy.com "How To Use Incognito Mode" (history/cookies not saved; dark window + indicator; downloads persist as files).
- SSL interstitial: ssldragon.com "Your Connection Is Not Private" (full-page interstitial, `NET::ERR_` code in small capitals, Advanced → "Proceed to [site] (unsafe)"); support.google.com Chrome Community thread 237130071.
- Clear browsing data: cloudinfra.net "Clear Google Chrome Cache And Cookie Information"; ecorpit.com "How to clear cache in Chrome" (time range Last 15 min … All time; checkboxes per category; confirm step); browserhow.com "Clear Browsing and Site Data in Chrome on Android".
- Tab groups / long-press tab menu, pop-up infobar, error-page `ERR_` codes, file-chooser `accept`/`multiple`, download bubble, history search + date grouping, bookmark folders/edit, default-browser setting, per-engine suggestions, ":D" tab counter: Chrome's documented/stable behaviour as shown in the owner's three Chrome screenshots and Chrome Help; no separate web source fetched for these — they are Chrome's long-standing stable behaviours, and each fix plan names the exact UI to match.

---

# Fix log — Wave 2 (FIX-021 lane, 2026-12-01)

All thirteen P1 findings fixed, regression-tested, tasks ticked. Proof at Wave 2 end (JUnit XMLs on disk): `:app` NeoStateBrowserTest **25/25**, FulgurisBrowserHandoffTest **23/23**, NeoStateDownloadEditorTest **13/13**, BrowserMenuTest **3/3**, TabSwitcherLogicTest **4/4**; `:fulguris-core` FulgurisDownloadListenerTest **6/6**, BlobSaveTest **4/4**, SslErrorCodeTest **4/4**. 0 failures, 0 skipped.

- **A-06** — "Clear browsing data" dialog in Chrome's shape: `NeoState.ClearDataRange` (Last 15 min / Last hour / Last 24 hours / Last 7 days / Last 4 weeks / All time) + `requestClearBrowsingData()` (menu action — never clears directly) + `confirmClearBrowsingData(range, history, cookies, cache)`. History clears for the selected range only (entries carry `visitedAt`); cookies/cache clear completely — Android WebView has no time-filtered clear for them, and the dialog says so. Bridge method changed to `clearBrowsingData(history, cookies, cache): Boolean`; host impl is per-category (cookies → CookieManager + WebStorage + client certs; cache → per-tab clearCache + clearFormData; history → per-tab clearHistory).
- **A-07** — SSL error is a full-page interstitial, not a dismissible dialog; "Remember my choice" dropped entirely; a bypass applies to that one load only and is never persisted. `WebPageClient.onReceivedSslError` rewritten (per-domain override check removed; calls `host.showSslErrorDialog(domain, code, message) { proceed -> … }`); pure `sslErrorCode(primaryError)` maps to `NET::ERR_CERT_*`; `SslErrorInterstitial` composable in the same overlay slot as `PageErrorCard` ("Your connection is not private", site, code, message, "Advanced" → "Proceed anyway (unsafe)" + "Back to safety"). `BrowserSslErrorDialog` deleted. `DomainSettings.sslError` + the stored `siteSslError` map left in place but no longer consulted or written by the SSL path.
- **A-08** — Incognito indicator in three places, all reading `BrowserTab.isIncognito`: (1) incognito NTP variant — dark panel + Ghost icon + "You've gone Incognito" + one-line explanation + hero omnibox only (no shortcuts/Discover feed — both history-derived, must not leak, A-02); (2) toolbar `TabCountButton` shows the Ghost instead of the number while an incognito tab is current; (3) switcher `TabCard` dark with a Ghost badge. New derived `NeoState.currentBrowserTab`.
- **A-09** — Tab groups reachable + visible. `NeoState.openGroupPicker(engineTabId)`; `TabCard` + `TabRow` use `combinedClickable` (tap = switch, long-press = picker); `GroupPickerSheet` gained "Close tab" (New group / existing groups / No group / Duplicate tab / Close tab); switcher renders group sections (full-span `GroupHeader`: colour dot + name + count + collapse chevron + Trash "Remove group"; grouped cards under it; collapsible per group; ungrouped active tabs below; tabs whose group no longer exists count as ungrouped, never lost). **Decision: `moveTab`/`reorderTab` DROPPED as dead** — the drawer it served is gone (spec 019); drag-reorder in the grid is a future feature, not a silent dead function. Engine-level reorder still lives in core `TabManager.moveTab` (tested by core TabStateTest).
- **A-10** — File chooser plumbs `acceptTypes` + `multiple`. Core `FulgurisHost.showFileChooser(filePathCallback, acceptTypes, multiple)`; `WebPageChromeClient.onShowFileChooser` forwards `fileChooserParams.acceptTypes` and `mode == MODE_OPEN_MULTIPLE`; host invokes `state.onFileChooserRequest(multiple, acceptTypes)`; MainActivity launches both pickers with the real accept types.
- **A-11** — `MenuItem` in `Overlays.kt` gained an optional `checked: Boolean?` (trailing check when true); "Desktop site" row bound to `state.desktopSite`. Other menu toggle rows audited: only Desktop site was missing state.
- **A-12** — Removed the duplicate RoundAction "Downloads" from the menu's top quick-action row (kept the MenuItem "Downloads", matching Chrome's menu).
- **A-13** — Error card shows friendly message + canonical `ERR_` code + Details. `PageErrorInfo` is now `(url, code, friendly, details)`; pure mapper `pageErrorFor(url, errorCode, description)` (code from the WebView description `net::ERR_…` when present, else mapped from the `WebViewClient` error code); `FulgurisHost.onPageError` signature changed to `(tab, url, errorCode, description)`; host toasts the friendly message; `PageErrorCard` shows friendly + code + "Details" expander with the raw description + Retry.
- **A-14** — JS dialogs routed to the themed dialog (the audit's preferred option). Core `FulgurisHost.showJsDialog(kind, url, message, defaultValue, onResult)`; `WebPageChromeClient` routes all four callbacks (`onJsAlert`/`onJsConfirm`/`onJsPrompt`/`onJsBeforeUnload`, each returning true and answering the JsResult from the callback; beforeunload is confirm-shaped with Chrome's "Leave this site? Changes you made may not be saved." fallback). `BrowserJsDialog` was already rendered in `NeoDmApp` — it was live UI fed by nothing; now it is fed.
- **A-15** — "Close all tabs" in the switcher menu + "Close all Incognito tabs" when any incognito tab is open. New `closeAllIncognitoTabs()` on `BrowserHostBridge` + `NeoState` + host impl (deletes incognito tabs from the end; never recorded in Recently closed; deletes the incognito profile when the last incognito tab goes). `TabSwitcherScreen` header Dots now opens a local `DropdownMenu` (it used to open the browser menu over the switcher, which shows page actions).
- **A-16** — Per-site text size now applies live AND on navigation. Added `fun textZoom(domain: String): Int` to core `DomainSettings`; host impl returns the per-site value or the global default; `WebPageClient.onPageStarted` applies it; `host.onSiteSettingsChanged` live-applies `tab.webView?.settings?.textZoom` (no reload) and was restructured to **apply synchronously first, persist after** (the apply used to sit inside the `hostScope.launch`, so a slow DataStore write delayed the visible change — this also fixed a flaky test). **Key discovery: the per-site textZoom was stored but never applied anywhere** — the audit's "applies it at tab creation" was only the global value.
- **A-17** — Blob downloads stream + progress + size guard. Core `saveBlobDataUrl` rewritten — `writeBlobDataUrl(dataUrl, out, maxBytes, onProgress)` streams via a `java.util.Base64` decoder stream in 64 KB chunks (pure JVM — `android.util.Base64InputStream` is NOT mocked on the JVM unit-test runtime); progress fires when percent changes; sealed `BlobSaveResult.Saved(bytesWritten)` / `TooLarge(estimatedBytes)` (nothing written when over guard). `MAX_BLOB_BYTES = 100 MB` decoded. JS guard in `JsScripts.blobDownload.readBlob` refuses blobs over 100 MB before reading; `BlobDownloadBridge.onTooLarge()` clears the callback + posts `host.onBlobDownloadFailed()` + "This file is too large to save from the browser (over 100 MB)". `FulgurisHost.onBlobDownloadProgress(percent, phase)` (phase "Downloading"/"Saving" so the bar doesn't jump back to 0 between halves); `NeoState.blobDownloadProgress`; `BlobDownloadProgressRow` under the toolbar.
- **A-18** — "Tab closed — Undo" snackbar. `NeoState.ClosedTabUndo(tab)` + `tabClosedUndo` + `tabClosedUndoKey` + `undoCloseTab()` (bridge → `restoreClosedTab(engineTabId)`; no bridge → re-add locally) + `clearTabClosedUndo()`. `closeTab(id)` sets the undo after closing (single-tab closes only; incognito tabs never recorded → no undo; close-all has no snackbar — Recently closed is its path). `TabClosedUndoSnackbar` in `NeoDmApp` ("Tab closed" + orange "Undo"); auto-dismiss after 5 s (toast stays 1800 ms).

## Honest gaps (Wave 2)

- **A-06:** cookies/cache cannot be time-filtered (Android WebView API limit) — the dialog says so; history is the only range-filtered category.
- **A-07:** a real `JsResult` cannot be built in a test (package-private constructor, final confirm/cancel, no Robolectric shadow) — handoff tests pass `result = null`; the actual confirm()/cancel() on the page's JsResult is only provable on a device. (Listed here for A-14; same constraint class.)
- **A-14:** same as above — routing is tested, the real JsResult call is phone-only.
- **A-17:** a ≥200 MB blob on the owner's class of device is still phone-only proof; the 100 MB guard is the safety net, not the design.
- **A-08/A-09/A-15/A-18:** the Compose rows/badges/snackbar are tested; the gesture-level behaviour (long-press timing, snackbar swipe-away) is phone-only.

---

# Fix log — Wave 3 (FIX-021 lane, 2026-12-01)

All fourteen P2 findings fixed, regression-tested, tasks ticked. Proof (final counts, JUnit XMLs on disk — see the final verification below): `:app` NeoStateBrowserTest **35/35**, FulgurisBrowserHandoffTest **28/28**, BrowserChromeUiTest **19/19**, SearchSuggestTest **7/7**, HistoryGroupingTest **3/3**, BookmarkStoreTest **3/3**, BrowserPrefsSiteSettingsTest **1/1**, NeoStateDownloadEditorTest **13/13**, BrowserMenuTest **3/3**, TabSwitcherLogicTest **4/4**; `:fulguris-core` FulgurisDownloadListenerTest **7/7**, BlobSaveTest **4/4**, SslErrorCodeTest **4/4**, WebPageTabHeadersTest **3/3**, WebPageTabLongPressTest **2/2**. 0 failures, 0 skipped.

- **B-01** — History search + day grouping + raised cap. `MAX_VISITED_PAGES = 100` stays as the session/omnibox working set; new `MAX_HISTORY_ENTRIES = 1000` + `HISTORY_RETENTION_MS = 90 days` for the persisted archive. `recordVisit` caps `history` at 1000 and prunes entries older than 90 days; `setHistory` prunes on load (and invokes `onHistoryChange` if anything was pruned, so the store is cleaned on the next save). `HistoryStore.MAX_ENTRIES` 100 → 1000. `HistoryScreen`: search field (title/URL) + day groups ("Today", "Yesterday", `d MMM yyyy`, device locale/timezone) + "No results for \"x\"" state. Pure `historyDayLabel` / `filterHistory` / `groupHistoryByDay`.
- **B-02** — Bookmarks rename/edit URL + folders. `Bookmark` gains `folderId: String? = null` (old JSON without the key parses as null — backward compatible); new `BookmarkFolder(id, name, createdAt)`; `BookmarkStore` persists folders under `bookmark_folders_json`. `NeoState`: `renameBookmark` / `editBookmarkUrl` (false on blank/unknown/duplicate) / `createBookmarkFolder` (null on blank) / `moveBookmarkToFolder` / `deleteBookmarkFolder` (its bookmarks become ungrouped). UI: folder chips row (All + folders + "+ New folder") + `BookmarkEditDialog` (Title + URL + folder chips incl. "No folder", duplicate-URL error line, Delete) + `NewBookmarkFolderDialog`; `LibraryRow` gained optional `onEdit`; new `NeoIcon.Edit`.
- **B-03** — Recently closed full list. `RecentlyClosedSection` no longer `.take(5)` — shows ALL entries the host kept (up to 25) with per-entry restore; header now shows the count ("Recently closed (N)").
- **B-04** — "Default browser" Settings row. (1) Manifest — general http/https VIEW + BROWSABLE intent filter on MainActivity (the role requires it; the old filter only claimed downloadable types). (2) `handleQuickAccessIntent` ACTION_VIEW: a non-downloadable http/https URL now routes to `pendingBrowserUrl` (opens in a browser tab); downloadable targets keep the ViewTarget gate → Add sheet. (3) `NeoState.isDefaultBrowser: Boolean?` (null = not checked) + `setDefaultBrowser` + `onRequestDefaultBrowser` + `requestDefaultBrowser()`. (4) MainActivity: `defaultBrowserLauncher` (StartActivityForResult → `refreshDefaultBrowser()`), `refreshDefaultBrowser()` (`RoleManager.isRoleHeld(ROLE_BROWSER)` — `getRoleHolders` is unresolved in this build), called in `onResume()` and setContent; `neoStateRef` field (setContent-local `neoState` is not reachable from activity-level code). (5) SettingsScreen BROWSER section: "Default browser" row at the top (Globe icon; "NeoDM is your default browser" / "Not set as default" / "—").
- **B-05** — Global site-permissions list in Settings. `NeoState.allSitePermissions` + `loadAllSitePermissions(all)` (NOT `setAllSitePermissions` — that name clashes with the property's generated setter, a platform declaration clash found at compile time) + `sitesWithDecisions()` (hosts whose grants are not all ASK) + `resetSitePermissions(host)` + `resetAllSitePermissions()`. Host pushes the map after `loadAll(prefsStore)` and inside `onSitePermissionChanged`. New `SitePermissionsScreen.kt` (per-host card + Reset + the 4 permission rows, tap cycles Ask→Allow→Deny→Ask; empty state). Settings "Site permissions" row now opens the screen (was a toast).
- **B-06** — Missing Settings → Browser rows, each wired (no dead toggles): Homepage, Data saver, DNT, GPC, Safe Browsing, global text scaling. `EngineSettings` gained `dntEnabled` (false), `gpcEnabled` (false), `safeBrowsingEnabled` (true), `browserTextSize` (50, coerced 0–150), `homepageUrl` (null = New Tab page; blank clears). `NeoState`: `dataSaver`/`dntEnabled`/`gpcEnabled`/`safeBrowsing`/`textScale`/`homepageUrl` + `onBrowserSettingsChanged: ((reload: Boolean) -> Unit)?` + `applyDataSaver`/`applyDnt`/`applyGpc` (hook(true) = reload) / `applySafeBrowsing`/`applyTextScale` (hook(false) = in place); each a no-op when unchanged; `setHomepageUrl` (blank→null; bare domain gains `https://`); `goHome()` loads the custom homepage when set. `NeoSettingsSync`: load + save collectors for all six. Core: `FulgurisCorePreferences` gained `gpcEnabled` + `safeBrowsingEnabled`; `WebPageTab` header block extracted into public `reapplyRequestHeaders()` (DNT/Save-Data/GPC + pure companion `fallbackPrivacyHeaders`) + public `reapplySafeBrowsing()` (`WebSettingsCompat.setSafeBrowsingEnabled`, feature-guarded). Host `NeoFulgurisPrefs` reads live from state; `onBrowserSettingsChanged` handler re-applies to the current tab (headers + safe browsing + text zoom when no stored per-site row — `NeoDomainSettings.hasSiteTextZoom`) + reloads when the hook says so. SettingsScreen BROWSER group now: Default browser, Search engine, Homepage, Text size, Data saver, Do Not Track, Global Privacy Control, Safe Browsing, Ad & tracker blocker, HTTPS-only mode, Site permissions. New `HomepageDialog` + `TextSizeDialog` (slider 50–200% in 10% steps).
- **B-07** — Long-press menu additions: "Copy link text", "Search image with Google Lens", "Open link in new tab in group". Core `FulgurisHost.showLongPressMenu(linkUrl, imageUrl, linkText: String? = null)`; `WebPageTab.longClickPage` now passes the anchor text (already fetched by `WebViewHandler.handleMessage`, previously discarded) for link/image-anchor types. Host → `state.showLinkMenu(linkUrl, linkText)` / `state.showImageMenu(imageUrl, linkUrl)`. `NeoState`: `linkMenuText` + `copyLinkText()` (via `onCopyLink`; no-op when null) + `openLinkInNewTabInGroup()` (opens the tab via the bridge, then `openGroupPicker` — A-09 plumbing) + `searchImageWithLens()` (`https://lens.google.com/uploadbyurl?url=<encoded>` in the current tab). Link menu gains "Open in new tab in group" + "Copy link text" (only when text exists); image menu gains "Search image with Google Lens".
- **B-08** — Add to home screen: tab's favicon as the shortcut icon (launcher icon only when absent); editable shortcut name prefilled with the page title. Core `WebPageHeader.hasCustomFavicon` (false at init, true in `setFavicon`, false in `resetFavicon`) + `WebPageTab.hasFavicon` (`tab.favicon` alone is useless — it always returns a non-null bitmap, the default icon when the page sent none). Bridge `addToHomeScreen(name: String)` (was no-arg). `NeoState.addToHomeScreen()` now OPENS the dialog (prefill: current tab title, else host, else URL; toasts when no page is open) + `confirmAddToHomeScreen(name)` + `cancelAddToHomeScreen()`. Host: icon = `IconCompat.createWithBitmap(tab.favicon)` when `tab.hasFavicon`, else `IconCompat.createWithResource(R.mipmap.ic_launcher)`. `AddToHomeScreenDialog` in `BrowserDialogs.kt`, rendered in NeoDmApp.
- **B-09** — Blocked pop-up infobar/snackbar: "Pop-up blocked" with "Show" (once) and "Always allow for this site" (per-site pop-up exception in site settings). `SiteSettings` + `popupsAllowed: Boolean = false`; `BrowserPrefsStore` load/save; `SiteInfoSheet` "Pop-ups" toggle row. State `blockedPopupDomain` + `blockedPopupKey` + `showBlockedPopup` / `showBlockedPopupOnce` / `allowBlockedPopupForSite` / `dismissBlockedPopup`; bridge `showBlockedPopup()` / `allowPopupsForSite()` / `dismissBlockedPopup()`. Host: `pendingBlockedPopup: Pair<Message, String>?` (the transport can only be sent once); `onCreateWindow` reworked — non-gesture + stored exception → open directly; non-gesture + blank domain → old toast + false; otherwise hold the message + `state.showBlockedPopup(domain)` + return false. Gesture path and the held pop-up share `openPopupTab(resultMsg)`. `BlockedPopupSnackbar` in NeoDmApp ("Pop-up blocked · <domain>" + "Show" + "Always allow"; auto-dismiss after 8 s → `dismissBlockedPopup()` drops the held pop-up). **Real bug found in testing:** the pop-up's source domain must come from the OPENER tab, not `currentTab()` — after a pop-up opens, the current tab IS the blank pop-up, so the second block from the opener resolved to a blank domain and fell through to the toast path. Fix: `FulgurisHost.onCreateWindow(tab, resultMsg, isUserGesture)` — the tab is threaded through from `WebPageChromeClient.onCreateWindow`; the host reads `opener.url`.
- **B-10** — Per-engine network suggestions: DDG, Bing, Brave, Ecosia endpoints behind the same suggest call. `GoogleSuggest` generalised into `SearchSuggest` (one parser for the shared OpenSearch shape `["query", ["s1", …]]` + a tolerated Brave-API object fallback `{"results": [{"query": …}]}`; per-engine `suggestUrl(engineId, query)`; `fetch(engineId, query)`; unknown engine → no fetch). Endpoints verified by web search 2026-12-01: Google `suggestqueries.google.com/complete/search?client=chrome&q=`; DDG `duckduckgo.com/ac/?q=&type=list` (the audit named `ac.duckduckgo.com`; the confirmed host is `duckduckgo.com/ac/`); Bing `api.bing.com/osjson.aspx?query=&mkt=en-US` (the `qsonhs.aspx` variant is JSONP — not used); Brave `search.brave.com/api/suggest?q=` (keyless browser endpoint; the documented API `api.search.brave.com/res/v1/suggest/search` requires an API key — NOT used); Ecosia `ac.ecosia.org/autocomplete?q=&type=list`. `OmniboxBar` fetches for any engine with an endpoint (was Google-only); `GoogleSuggest` kept as a thin delegating object. New `SearchSuggestTest` (7/7: per-engine URLs, URL-encoding, parser, Brave object shape, malformed input).
- **B-11** — In-browser download progress: a progress row under the toolbar (same slot as the A-17 blob row), fed by the engine's `state.downloads`. New `NeoIcon.Download` (feather `download` path); derived `NeoState.activeDownload` (first `DlStatus.Running` in the DATE-sorted list = most recently started) + `activeDownloadCount`; `ActiveDownloadProgressRow` (Download icon + "Downloading {name}" + percent + thin bar; "· N downloading" when more than one is running; tapping it opens Downloads — Chrome's download bubble in NeoDM's row shape). Waiting/Paused/Done downloads show no row.
- **B-12** — Duplicate tab copies back/forward history. `FulgurisBrowserHost.duplicateTab` keeps `UrlInitializer(url)` (the copy's URL/title are right immediately) and then copies the source tab's history via `WebView.saveState(Bundle)` → `copy.webView.restoreState(Bundle)` (a failed copy never breaks the duplicate — the copy still opens with its correct current page). Group + profile carry over as before. Handoff test guards the duplicate flow (same URL, same group, new engine id, +1 tab).
- **B-13** — Ad-block toggle applies live. The audit's "captures the AdBlocker at tab creation" was wrong about the mechanism — `ListAdBlocker.shouldBlock` reads `enabled()` and `isSiteExempt(host)` per request, so the flag IS live; what was missing was the reload (an already-loaded page doesn't re-fetch). `NeoState.applyAdBlock(enabled)` (B-06 pattern: no-op when unchanged; invokes `onBrowserSettingsChanged(true)` = reload); Settings row now calls it instead of a raw assignment. The per-site exemption had the same gap: `host.onSiteSettingsChanged` now reloads when `adBlockerOff` changes (read before the refresh; one reload covers a simultaneous desktop-UA change). Host KDoc corrected.
- **B-14** — Tab count badge caps at "99", ":D" at 100+. Pure `tabCountLabel(count)` in `BrowserScreen.kt`; `TabCountButton` uses it (the Ghost branch for incognito is untouched).

## Honest gaps (Wave 3)

- **B-04:** the role dialog offering NeoDM, setting it as default, and a link tap in another app opening NeoDM's browser tab are phone-only proof (`RoleManager` + intent resolution need the device).
- **B-06:** `searchSuggestEnabled` (EngineSettings, default false — "no keystroke leaves the device unless the user opts in") is DEAD: nothing in the app reads it, and the omnibox fetches the current engine's suggestions regardless. Wiring the opt-in (state field + sync + Settings toggle) is a separate fix — it was out of B-06's scope (missing rows, not the suggest opt-in) and B-10's scope (endpoints, not the opt-in gate). Flagged, not fixed.
- **B-07:** the sheet rows themselves have no Compose test (`LinkMenuSheet`/`ImageMenuSheet` are private to NeoDmApp) — phone-verifiable.
- **B-08:** the actual `createWithBitmap` vs `createWithResource` branch in the host is phone-only proof (`ShortcutManagerCompat.isRequestPinShortcutSupported` is false under Robolectric, so the host returns before building the icon).
- **B-10:** the live fetch against each engine's endpoint is not unit-tested (it yields an empty list on any failure by construction); only the URL mapping + parser are pinned. A real keystroke on the phone proves each engine returns completions.
- **B-12:** the back/forward list copy itself is phone-only proof. Robolectric's shadow WebView keeps no history list (verified with a throwaway probe: two `loadUrl`s → `copyBackForwardList().size == 0`, `canGoBack() == false`, `restoreState()` returns null) — `saveState`/`restoreState` are no-ops on the JVM. The handoff test guards the duplicate flow the copy rides on; the copy working on a real WebView is the phone's to prove (Back in the duplicate must walk the source tab's history).
- **B-13:** "blocking active" after the reload is the `enabled()` lambda reading `state.adBlock` — the reload is tested end-to-end (global + per-site); the blocker actually dropping an ad request on the phone is V-territory (needs a page with a known blocked host).

---

# Fix log — Wave 4 (FIX-021 lane, 2026-12-01)

Two of three P3 findings fixed; C-01 is BLOCKED (see gaps). Proof (JUnit XMLs on disk): `:app` FulgurisBrowserHandoffTest **28/28** (C-02), BrowserChromeUiTest **19/19** (C-03). 0 failures, 0 skipped.

- **C-02 — Pull-to-refresh: KEEP (lane decision, per standing rules).** The spinner was coupled to page-load progress (`isRefreshing = pageProgress in (0, 1)`) — it showed on EVERY page load, even a plain navigation. Fixed with a dedicated `NeoState.isPullRefreshing` flag: set only by a pull gesture (`FulgurisBrowserPage` onRefresh sets it, then reloads), cleared by the host when the load finishes (`onProgressChanged` progress 100) or errors (`onPageError`). The gesture itself stays scoped by nested scroll: `PullToRefreshBox` only sees overscroll the WebView does not consume, so a page with its own touch-based pull-to-refresh consumes the gesture first and the wrapper never fires. Dropping it to match Chrome was considered and rejected: Chrome parity forbids being *less* than Chrome, not having more, and PTR is a real reload gesture whose only defect was the spinner coupling (now fixed); the menu reload stays as the fallback. Residual risk (a page using native-overscroll-based PTR could still be hijacked) is recorded as phone-verifiable, not a blocker.
- **C-03 — NTP shortcuts row: no half-visible item at rest.** Root cause: 7 built-ins + Add at 24% width each — the 5th tile ("SourceForge", "S…") started at 96% of the row and showed as a sliver (Beta.2 complaint). Fix: the scrollable Row spans the card edge to edge (the Box's side padding only offsets it — the Row takes the full `maxWidth`, proven by a bounds probe: row 26..294 while the card is 268 wide), so four tiles at exactly `maxWidth / 4` fill it and the 5th starts at the row's right edge, fully hidden at rest; it scrolls in whole. The tile's own circle is centred with ~5dp margins, so edge-to-edge tiles still read as padded. Test: the 5th tile has no on-screen bounds at rest (or starts at/past the row's right edge), the first four are displayed, and scrolling brings the 5th in whole. (Compose-test notes: this Compose version has no `isDisplayed()` matcher factory and no `onRoot()` — the check uses `fetchSemanticsNode().boundsInRoot` against the row's tagged bounds; `onNode(isRoot())` exists, `onRoot()` does not.)

## Honest gaps (Wave 4)

- **C-01 — NOT DONE (blocked).** The NTP omnibox still shows the bold text "G" for the Google engine. The task requires the REAL multicolour Google "G" brand asset, no look-alike — and the only route to it (fetching the official SVG from `upload.wikimedia.org/wikipedia/commons/c/c1/Google_%22G%22_logo.svg`) timed out in `browser.open` on 2026-12-01, and the fetch must not be retried (tool directive). No Google "G" asset exists anywhere in the local tree (checked: `app/src/main/res/drawable/` holds only `ic_launcher_foreground.xml`; no brand colours in the tree). Do NOT hand-draw the G from memory — that would be exactly the look-alike the task forbids. Next step for the parent: retry the fetch later, or have the owner supply the official asset; then ship it as a vector drawable and replace the "G" text in `OmniboxBar.kt` (home variant) + update the NTP test's `"G"` count assertion (currently 2: omnibox + GitHub shortcut tile).
- **C-02:** the residual native-overscroll PTR case (above) and a pull on a page whose reload hangs (spinner until the load finishes/errors) are phone-only proof.
- **C-03:** the 1 px rounding edge — on a device width that doesn't divide evenly by 4, the 5th tile could start 1 px inside the row; that sliver is transparent (the tile column has no background), so it is invisible in practice. Phone-verifiable on the owner's Poco M3.

## Wave 2 + Wave 3 + Wave 4 — what the phone still has to prove (summary)

- Beta.4 on the Poco M3: the P0 flows (Back through history, incognito leaving no history, long-press on plain text, desktop toggle reload, the site's own 404 page), the P1 flows (clear-data dialog ranges, SSL interstitial, incognito indicators, tab groups, file chooser types, JS dialogs, close-all-incognito, per-site text size live, blob 100 MB guard, tab-closed Undo), and the P2/P3 flows (history search/grouping, bookmark folders, default-browser role, site-permissions list, the six Browser settings rows, long-press menu additions, Add-to-home-screen favicon icon, blocked-pop-up snackbar, per-engine suggestions, download progress row, duplicate Back history, ad-block reload, ":D" counter, pull-to-refresh spinner, shortcuts row at rest).
- Device-verification items V-01–V-04 stay OPEN (only the owner's phone can verify them).
- C-01 needs the real Google "G" asset before it can be fixed.
