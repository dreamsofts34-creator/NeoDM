# Hallmark + UI/UX Pro Max gate — media panel (Phase 4.3, T041)

**Date**: 2026-11-28 ~00:20 PKT (lane 4B). **Scope**: `MediaPanel.kt`
(the "Media on this page" bottom sheet). Review is a self-review against
the Hallmark Floor (v2.0.0) + project design tokens; no screenshot render
was possible in the sandbox (no device/emulator) — visual proof is an
on-device row (Phase 8.2).

**Note**: wiring the panel into the browser UI (4A's T024 host) is still
pending lane 4A — this gate covers the panel composable as written, not
the wired screen.

## Hallmark Floor sweep (applicable rules)

| Rule | Result |
|---|---|
| 1. Colours/fonts through tokens | PASS — all colours are `Token*` constants restated from design-tokens.md; no literal colour past the token block. No custom font-family (system default; Geist bundling is an app-level decision). |
| 9. No eyebrow / tracked capitals | FIXED — kind badges were `VIDEO`/`AUDIO`/`PLAYLIST` (all-caps tags). Changed to sentence case: `Video` / `Audio` / `Playlist`. |
| 10. No middle-dot-joined meta, no decorative status dots | FIXED — MIME + size were joined with `" · "`. Now two separate lines (MIME line, size line). No status dots anywhere. |
| 11. No card-in-card, no emoji icon | FIXED — entries were `Surface` cards inside the sheet (a card inside a card). Entries are now flat list rows with a `HorizontalDivider` between them. No emoji anywhere. |
| 8. No invented metric | PASS — size shows `"Size unknown"` when unknown; nothing is faked. |
| 2/3/5/6/7. Motion, italics, grid, focus, reduced-motion | PASS (vacuous) — no animations, no italics; M3 components carry focus indication; content is visible with no scripting concept on Android. |

## UI/UX Pro Max review (design-system conformance)

- One primary button style (filled `TokenPri`); playlist entries use a single outlined secondary style. PASS.
- Radii per tokens: sheet (M3 default), badge 13dp, buttons 16dp (M3 default). PASS.
- Hierarchy: title → limits note → entries (type badge + source + name + MIME + size + action). PASS.
- Honest empty states: blob/MSE-only page states "nothing observable" + reason + extractor suggestion (FR-419); empty page states "No media found". PASS.
- Limits stated in-sheet (FR-417). PASS.
- Routing via callbacks only (D-4B-11); the panel never enqueues or navigates. PASS.

## Fixes applied (this gate)

1. Badge labels to sentence case.
2. MIME/size split into separate lines (no middle-dot join).
3. Entry cards → flat divider-separated rows.

## Waivers

None. No Floor rule waived.
