# Spec 018 — Chrome-like browser (NTP, omnibox suggestions, grid tab switcher)

**Goal:** the NeoDM browser looks and works like Chrome — the owner's three
Chrome screenshots are the spec. No fork.

**Decision (owner direction, 2026-12-01 10:01 PKT):** the owner asked
"Fork phir lga len?" (add the Lightning fork?). **NO fork.** Lightning
itself is unmaintained since v5.1.0 (2019); its maintained fork Fulguris
(v2.1.1, Oct 2026) does NOT have Chrome's UI — its toolbar/drawer layout
is not Chrome-like — so the Chrome NTP / omnibox / tab switcher would
still have to be built custom. The engine is already the same System
WebView Chrome and Fulguris use; what is broken is our UI/host layer,
not the engine. Forking adds an Activity-based app to integrate (weeks,
high risk) without changing what the owner sees. If the rebuilt browser
still does not work on his phone, THEN we fork Fulguris's core.

**Reference (owner's screenshots, the target):**
- `workspace/user/files/315747_3_49ty.jpg` — Chrome new tab page (NTP).
- `workspace/user/files/315748_2_qp7y.jpg` — Chrome omnibox suggestions.
- `workspace/user/files/315749_1_m7vl.jpg` — Chrome tab switcher.
- `workspace/user/files/315746_0_th6q.jpg` — NeoDM Beta.2 home (the
  rejected interface; the "before").

**Current state (Beta.2, spec 016):** one persistent browser screen
(`BrowserScreen.kt`), `SystemWebViewEngine` (System WebView),
`TabDrawer.kt` (left edge-swipe drawer, 316 lines), `OmniboxBar`
(used twice: toolbar + hero search box), `ShortcutRow` (first-letter
circles), `Pill("Page grabber")` + `Pill("Incognito")` on the home.
Search engine default is Google
(`NeoState.searchUrl`, `https://www.google.com/search?q=%s`, with a
picker for DuckDuckGo/Bing). History lives in `BrowserDb`
(`feature-browser`). Favicons arrive via the engine
(`onReceivedIcon`).

## §1 Chrome new tab page (replaces `BrowserHomeContent`)

The NTP matches the Chrome screenshot (315747), in the NeoDM theme
(cream bg, ink text, orange primary) — Chrome's layout, our colours.

1. **Top row (NTP only, no omnibox here):** Home icon, profile avatar,
   tab count, overflow menu. The avatar is a circle with "N" (NeoDM);
   tapping it opens the Neo AI panel (`SubPage.Ai`) — it keeps the
   current "N" button's function but in Chrome's avatar position, so
   the toolbar no longer carries a second "N" next to the omnibox.
   The tab count is Chrome's: a rounded square with the number only
   (no "Tabs" label, no grid icon). Tapping it opens the grid
   switcher (§3).
2. **Logo:** a modest neoDM wordmark, sized to Chrome's Google-logo
   proportions on the NTP — NOT the current 56sp giant wordmark with
   64dp top padding (`BrowserHomeContent` lines ~260). Centred, with
   modest top spacing.
3. **ONE omnibox, the hero:** the same `OmniboxBar`, centred, with
   the placeholder **"Search Google or type URL"** (the default
   engine is Google, so this is Chrome's exact placeholder — the
   current "Search NeoDM or typ..." is truncated and off-brand).
   Leading icon: the Google "G" when the engine is Google (the
   engine picker decides the mark); trailing: Lens/camera icon
   (opens the QR scanner, as now) + mic (voice search, as now).
4. **Pills: "AI Mode" + "Incognito"** (Chrome's pair). "AI Mode"
   opens the Neo AI panel (`SubPage.Ai`) — a real action, labelled
   to match Chrome's layout. "Incognito" opens an incognito tab (as
   now). **"Page grabber" is REMOVED from the NTP** — Chrome has no
   such pill; the grabber stays in the overflow menu and in the
   media-capture flow (spec 016 §6).
5. **Shortcuts row:** real favicons, not first-letter circles. Use
   the page favicon from the engine (`onReceivedIcon`, cached);
   fall back to the first-letter circle only when no favicon is
   known. Names truncated with ellipsis (Chrome shows
   "Yandex — f…", "India4Movi…"). The row scrolls horizontally;
   a partially visible trailing item is Chrome's own behaviour
   (his Chrome screenshot shows "Movie…" cut off too) — it is
   fine as long as it scrolls. Keep the "Add" tile.
6. **Discover feed:** below the shortcuts, a real feed — the most
   recent history pages from `BrowserDb` (title + favicon +
   domain), newest first. While it loads, show Chrome's loading
   spinner card (his screenshot 315747 shows exactly that). When
   there is no history, show an honest empty state ("No recent
   pages yet") — never a fake/mocked feed. Tapping an item opens
   it in the current tab.

## §2 Omnibox suggestions (screenshot 315748)

When the omnibox is focused / the user types, a dropdown appears
under it (same width as the omnibox, card background), in this
order:

1. The search field itself (top, with the typed text).
2. **"Text you copied"** — the clipboard, read when the omnibox
   gains focus, shown only when it holds text or a URL (with the
   eye icon, as in Chrome). Tapping it fills the omnibox.
3. **History items** — most recent pages from `BrowserDb`, each
   with its icon (clock for a history entry, favicon when known)
   and a back-arrow (↖) on the right; tapping the row navigates,
   tapping the arrow fills the query into the omnibox.
4. **Search suggestions** — Google Suggest
   (`suggestqueries.google.com`) completions for the typed query
   (only when the engine is Google and the query is non-empty;
   debounced; a failed fetch shows nothing, never an error row).

Tapping a row navigates the CURRENT tab in place (no screen
switch). The dropdown dismisses on navigation, on back, and when
the omnibox loses focus.

## §3 Grid tab switcher with live previews (replaces the drawer)

`TabDrawer.kt` (316 lines) and the `ModalNavigationDrawer` in
`BrowserScreen` are **deleted**. The switcher is Chrome's grid
(screenshot 315749):

1. **Header:** "+" (new tab), tab-count chip, grid/list toggle,
   overflow menu. "+" creates a tab and shows the NTP.
2. **"Search your tabs"** field — filters the grid live by title
   or URL.
3. **Inactive items group:** tabs with no navigation in the last
   7 days collapse into an "(N) inactive items" row
   ("Unused or duplicate tabs and groups", as in Chrome). This
   needs a `lastUsedAt` per tab (add to the tab record; existing
   tabs default to now).
4. **Grid of tab cards (2 columns):** each card shows a **live
   preview bitmap** on top and the title + close X in the header.
   Preview mechanism (1DM's shape — `PreviewModel`, bitmap cached
   to disk after page load; Fulguris has NO live previews, so
   nothing to borrow there): capture the tab's WebView to a
   bitmap on page finish and when switching away from the tab;
   cache the bitmap to disk keyed by tab id; the card shows the
   cached bitmap. If no preview exists yet, show the page's
   favicon + title on a neutral background — never a fake
   screenshot. The card for the current tab shows its live
   preview. Closing a tab removes its cached preview.
5. The switcher is a full-screen surface (not a drawer, not an
   overlay over the browser). Back closes it and returns to the
   browser. Selecting a card switches to that tab and closes the
   switcher.

## §4 Functional fixes (the "kaam ni kr rha" part)

Reproduce first, then fix — the 016 handoff-test shape. The flows
the owner uses:

1. Typing a query in the omnibox and submitting navigates the
   CURRENT tab in place. No screen switch, no second search box.
2. Tapping a search result opens it in the SAME tab.
3. Tapping a link that opens a new tab (`target=_blank` /
   `window.open`) switches to that tab (the 016 `onTabAdded`
   handoff — verify it still works after the UI rebuild; do not
   re-break it).
4. The toolbar omnibox and the hero omnibox are the SAME
   component in one place per state: on the NTP the omnibox is
   the hero (the top row has no omnibox); on a page the omnibox
   is the top bar (address bar). Never two search fields on
   screen at once.
5. The truncated placeholder is gone (§1.3). The duplicated "N"
   is gone (§1.1).

## §5 What stays

- The single persistent browser screen (spec 016 §3) — the
  toolbar/omnibox stays mounted; the content swaps between home
  and page. No `PageOverlay` revival.
- `SystemWebViewEngine` (System WebView), the tab model, the
  media-capture flow (top-right notification + editor dialog,
  spec 016 §6), the failed-load error page, the find bar, the QR
  scanner, site info, the search-engine picker.
- The app's bottom nav (Browser / Downloads / Settings) — that
  is the app's structure, not Chrome's; it stays.
- The NeoDM theme (cream, ink, orange) — Chrome's layout, our
  colours. No Google branding beyond the "G" mark in the
  omnibox (which reflects the Google search engine) and the
  "Search Google or type URL" placeholder.

## §6 Verification (delta-only, owner's rule)

- New tests, by surface: NTP layout (no duplicate "N", one
  omnibox, pills are AI Mode + Incognito, no Page grabber),
  omnibox suggestions (clipboard row, history rows, suggest
  rows, arrow fills), grid switcher (cards render, search
  filters, inactive group, preview bitmap cached + shown),
  functional flows (§4, reproduced first).
- Do NOT re-run unchanged suites (panel, download, logs).
- Proof: `:feature-browser` + `:app` green on the changed
  surfaces, verified from JUnit XMLs on disk.
- Then a Beta.3 build on the VPS for the owner's Poco M3 — the
  phone is the proof for the rendered browser.
