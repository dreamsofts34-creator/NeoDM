# Hallmark + UI/UX Pro Max gate — tab switcher + omnibox (Phase 4.6, T063)

**Date**: 2026-11-28 ~00:20 PKT (lane 4B). **Scope**: `TabSwitcher.kt`,
`Omnibox.kt`, `BrowserChrome.kt`. Review is a self-review against the
Hallmark Floor (v2.0.0) + project design tokens; no screenshot render
was possible in the sandbox — visual proof is an on-device row
(Phase 8.2).

## Hallmark Floor sweep (applicable rules)

| Rule | Result |
|---|---|
| 1. Colours/fonts through tokens | PASS — all colours are `Token*` constants restated from design-tokens.md; no literal colour past the token block. |
| 9. No eyebrow / tracked capitals | FIXED — the pinned badge was `PINNED` (all-caps tag). Changed to sentence case: `Pinned`. |
| 10. No middle-dot-joined meta, no decorative status dots | FIXED — the back/forward history menu prefixed the current entry with `"● "` (decorative status dot). Current entry is now shown by colour + bold weight only. |
| 11. No card-in-card, no emoji icon | PASS — switcher cards sit directly on the screen background (not inside another card). No emoji anywhere. The `↑`/`↓` reorder controls are plain text glyph buttons, not emoji and not arrows glued to link text. |
| 8. No invented metric | PASS — no metrics, counts, or testimonials anywhere. |
| 2/3/5/6/7. Motion, italics, grid, focus, reduced-motion | PASS (vacuous) — no animations, no italics; `LazyVerticalGrid` cells use `fillMaxWidth` with ellipsized text; M3 components carry focus indication. |

## UI/UX Pro Max review (design-system conformance)

- One primary button style (filled `TokenPri`); secondary actions are text buttons. PASS.
- Radii per tokens: tab cards 22dp, omnibox pill 31dp, badge 13dp. PASS.
- Hierarchy: switcher title → grid (pinned first, groups labelled) → recently-closed; omnibox input → suggestions → engine choice. PASS.
- Omnibox: suggestions are local-only unless the user opts into search suggest (FR-435); engine choice is explicit. PASS.
- Chrome: pull-to-refresh uses M3 `PullToRefreshBox`; swipe gestures are left to the platform so they cannot conflict with page scroll (FR-441). PASS.
- Per-site controls (zoom slider, desktop/JS/ad-blocker switches) are one screen with a reset-to-defaults action. PASS.

## Fixes applied (this gate)

1. `PINNED` badge → `Pinned`.
2. Current-history `"● "` prefix removed (colour + bold instead).

## Waivers

None. No Floor rule waived.
