# Spec 020 — Beta.3 browser bugs (device-reported)

Source: Beta 1.0.0-beta.3 (Fulguris fork), owner on Poco M3, 2026-12-01 ~13:23 PKT. Bug record: `specs/014-beta-fix-plan/logs/beta-device-bugs.md` (Beta.3 section). Screenshots: `workspace/user/files/315811_1_x0sx.jpg`, `workspace/user/files/315812_2_dbmp.jpg`.

## Bug 1 — Address bar shows no URL, cannot be edited
On a loaded page the toolbar omnibox shows neither the URL nor the placeholder, and tapping it never focuses the field. Parent diagnosis: the page-variant omnibox packs four icons (lock, star, mic, reload) + the text field into one pill; on phone width the icons starve the field to zero room.
Owner's direction (13:24 PKT): bookmark star + voice assistant OUT of the address bar, into settings/menu; omnibox Chrome-like.

### What to build
- Page-variant omnibox = lock + URL text ONLY. The URL is visible, tappable, editable (tap → select-all → keyboard → Go navigates the same tab). No star, no mic, no reload inside the pill.
- Bookmark toggle moves to the overflow menu (Chrome's placement): a menu row "Bookmark this page" with the star, state-aware (orange when saved), same persistence via BookmarkStore.
- Voice search moves to the overflow menu too (a "Voice search" row, same recognizer flow). Nothing about the address bar keeps a mic.
- Reload: Chrome has no reload button in the omnibox either — move reload to the overflow menu as well (keep pull-to-refresh if it exists; do not add a new reload gesture).
- The NTP hero omnibox is unchanged (G mark + placeholder + mic + scan stay — Chrome's NTP has them).

## Bug 2 — target=_blank / window.open opens an empty tab
Repro: Vegamovies "View Full Site" button (target=_blank / window.open) — an empty tab opens instead of the destination. Happens on every site. The onCreateWindow → ResultMessageInitializer → newTab plumbing exists but the URL never lands in the new tab.

### What to build
- Reproduce first with a real target=_blank link (and window.open): the new tab must load the destination URL and switch to it. The WebViewTransport message must reach a live WebView; the tab must never sit at about:blank when a destination was supplied.
- If the fork's tab-creation path drops the transport (frozen/lazy tab, initializer never invoked, message sent before the WebView is ready), fix the path — do not paper over it with a delayed loadUrl guess.
- window.open with no URL (about:blank popups) still opens an empty tab — that is correct behaviour, not a bug.

## Verification
- Delta tests only (owner rule): new tests for the omnibox layout/state (URL reaches the field, focus/edit path, menu rows present + working) and for the new-tab handoff (destination URL lands in the new tab, switch happens, about:blank only when no URL was supplied). Reproduce RED first where a unit test can express the bug.
- `:fulguris-core` + `:feature-browser` + `:app` green on the changed surfaces, verified from JUnit XMLs on disk. Do NOT re-run unchanged suites.
- The phone is the proof (owner's Poco M3) — T06, parent-run Beta.4 build.

## Result (2026-12-01, FIX lane, T00–T05 done)
- Proof from JUnit XMLs on disk (BUILD SUCCESSFUL): `:fulguris-core` 40/40, `:feature-browser` 134/134, `:app` scoped 87/87 — 0 failures, 0 skipped. New tests: `OmniboxLayoutTest` 3/3, `BrowserMenuTest` 3/3, `FulgurisBrowserHandoffTest` 12/12 (was 9).
- Two real bugs found in-lane and fixed: (1) Kotlin init-order — `pendingTransportInitializer` was declared after the `init` block that assigns it (`INITIALIZATION_BEFORE_DECLARATION`); moved before `init`. (2) `BrowserToolbar` had its own `pageUrl`-only `isPage`, so a pending tab showed the HOME omnibox variant (G + mic + scan) in the toolbar; the screen now passes its pending-aware `isPage` in.

## Honest gaps — what only the owner's phone can prove
- The exact WebView-internal reason the destination dropped in Beta.3 is still unprovable without a device: static reading + Robolectric show the transport was sent while the new tab's WebView had never been hosted, and the fix makes delivery deterministic (deliver exactly once, only when hosted), but a real WebView could still drop it for another reason. The phone's debug logs are the proof: NeoLog BROWSER lines "Pop-up tab N opened — destination pending" → "Pop-up tab N destination loading" → the URL landing (or "destination still pending" if delivery failed).
- Rendered NTP/toolbar/omnibox at real phone width (360dp in tests is a layout proxy, not the owner's screen), real tap-to-focus + keyboard, real back/forward steps, live preview bitmaps, and real navigation through a Vegamovies-style target=_blank link are all phone-only. Robolectric's shadow WebView never navigates and captures no bitmaps.
- Google Suggest's network fetch is parser-tested only (`GoogleSuggestTest`), not live-tested.
- The menu rows were verified in a Robolectric window where the menu scrolls; on the phone the same rows sit below the fold of the same scrollable menu — the owner must scroll the menu to see them.

## Out of scope
- No new omnibox features (no new icons in the pill, no new gestures). No Settings-screen redesign — the menu rows are the home for bookmark/voice/reload.
- No changes to the download engine, connection panel, or debug logs.
