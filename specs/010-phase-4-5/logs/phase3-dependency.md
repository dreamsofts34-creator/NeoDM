# Phase 3 dependency state — lane 4A setup (T004)

**Date**: 2026-11-27 (Phase B, lane 4A). **Re-verified against the REAL
`specs/009-phase-3-ui`** (112 tasks) — the task text's premise ("no
`specs/009-*` dir exists") is stale; the 009 spec completed 2026-11-27.

## What 009 actually defines

- **Scope boundary** (009 `spec.md` §"The browser (Phase 4)"): "No WebView,
  no tabs, no omnibox, no sniffer, no grabber." Browser-adjacent surfaces
  in Phase 3 are intake ramps only (share intent, `ACTION_VIEW` chooser,
  clipboard prompt) + the expired-link refresh *trigger*; the refresh flow
  itself runs through the Phase 2 `LinkRefresher` contract, and the in-app
  browser that hosts it is Phase 4.
- **Browser destination** (009 T005, unchecked at GO time): rebuilds the
  bottom nav in `app/.../MainActivity.kt` as the token nav (Browser /
  Downloads / Settings, raised 52dp middle button, `pri` underline on
  active); debug routes (`health`, `selfheal`) leave the release nav.
  At GO time `MainActivity.kt` still has the **debug NavHost only**
  (`download` / `health` / `selfheal`) — 009 T005 has not landed.
- **Add-flow entry point**: 009's intake ramps show a probe card; "Start
  now" enqueues and the row appears in Downloads (009 `spec.md` SC-3.1.1).
  The enqueue call is `DownloadEngine.enqueue` — **no separate Phase 3
  add-flow API exists in code yet** (no `DownloadCommands` add-flow type
  is defined in the tree at GO time; the 009 lanes build the UI around
  the same engine seam).
- **Handoff** (009 T110, unchecked): Phase 4 browser (intake ramps +
  `LinkRefresher` host).

## What this lane builds against

- **T024** (`browser` destination): lands in the **debug NavHost** in
  `MainActivity.kt` (one route + one nav item, additive-only), behind the
  `browser_enabled` flag. When 009 T005 lands the token nav, the
  destination moves into it as a follow-up (recorded here, not done
  here — this lane does not restructure Phase 3's nav).
- **T032** (add-flow wiring): builds against `DownloadEngine.enqueue` +
  `BrowserBridge` (`addWithCookies`). No Phase 3 UI contract is consumed.
- **T031** (`BrowserBridge`): engine-side only; the Phase 3 UI calls it
  (or `enqueue` directly) once its add-flow screens exist. UI wiring is
  a recorded follow-up, not a T032 deliverable.

## Follow-ups recorded (not built here)

1. Move the `browser` destination from the debug NavHost into 009's token
   nav once T005 lands (owner: Phase 3 lane or the combined-gate
   readiness pass).
2. Wire the browser capture into 009's probe-card add-flow UI once its
   screens exist (the engine seam — `BrowserBridge.addWithCookies` — is
   ready here).
