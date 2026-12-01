# Spec 018 — tasks (Chrome-like browser)

Status key: [ ] open / [x] done. Nothing is VERIFIED until the owner
confirms it on his Poco M3.

## §1 NTP (replaces `BrowserHomeContent`)
- [ ] T01 Top row (NTP only): Home, avatar ("N", opens Neo AI panel), tab count (number only, rounded square), overflow menu. No omnibox in the top row on the NTP.
- [ ] T02 Logo resized to Chrome's Google-logo proportions (not the 56sp giant wordmark); centred, modest top spacing.
- [ ] T03 ONE hero omnibox, placeholder "Search Google or type URL"; leading "G" mark (Google engine), trailing Lens + mic.
- [ ] T04 Pills: "AI Mode" (opens Neo AI panel) + "Incognito" (opens incognito tab). "Page grabber" REMOVED from the NTP (stays in menu + media flow).
- [ ] T05 Shortcuts with real favicons (engine `onReceivedIcon`, cached); first-letter circle only as fallback; names ellipsised; horizontal scroll; keep the "Add" tile.
- [ ] T06 Discover feed: recent history from `BrowserDb` (title + favicon + domain, newest first); loading spinner card while loading; honest empty state when no history; tap opens in the current tab.

## §2 Omnibox suggestions
- [ ] T07 Dropdown under the omnibox: search field, "Text you copied" (clipboard, only when it holds text/URL), history rows (clock/favicon icon + ↖ arrow), Google Suggest completions (debounced, Google engine only, silent on failure).
- [ ] T08 Row tap navigates the current tab in place; arrow tap fills the omnibox; dropdown dismisses on navigation / back / focus loss.

## §3 Grid tab switcher (replaces the drawer)
- [ ] T09 Delete `TabDrawer.kt` + the `ModalNavigationDrawer` in `BrowserScreen`.
- [ ] T10 Switcher header: "+" new tab, tab-count chip, grid/list toggle, overflow; "+" creates a tab and shows the NTP.
- [ ] T11 "Search your tabs" — live filter by title/URL.
- [ ] T12 Inactive items group (no navigation in 7 days → collapsed "(N) inactive items" row); add `lastUsedAt` per tab (existing tabs default to now).
- [ ] T13 Live previews: capture the tab's WebView to a bitmap on page finish + on switch-away; cache to disk keyed by tab id; card shows the cached bitmap; no preview yet → favicon + title on neutral background (never fake); closing a tab deletes its cached preview.
- [ ] T14 Switcher is a full-screen surface; back returns to the browser; selecting a card switches to that tab and closes the switcher.

## §4 Functional fixes (reproduce first)
- [ ] T15 Reproduce: omnibox submit navigates the current tab in place (no screen switch).
- [ ] T16 Reproduce: tapping a search result opens in the SAME tab.
- [ ] T17 Verify (do not re-break): `target=_blank` / `window.open` switches to the new tab (`onTabAdded` handoff, spec 016).
- [ ] T18 One omnibox per state (hero on NTP, top bar on a page); no duplicated "N"; no truncated placeholder.

## §6 Verification
- [ ] T19 New tests: NTP layout (one omnibox, no duplicate "N", pills, no Page grabber), suggestions (clipboard/history/suggest/arrow), switcher (cards, search filter, inactive group, preview cached + shown), functional flows (§4).
- [ ] T20 `:feature-browser` + `:app` green on the changed surfaces, verified from JUnit XMLs on disk. Do NOT re-run unchanged suites.
- [ ] T21 Beta.3 build on the VPS for the owner's Poco M3 (parent-run; the phone is the proof).
