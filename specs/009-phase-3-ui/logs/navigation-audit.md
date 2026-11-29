# Navigation + theme audit (Phase 3, T003)

- **Date:** 2026-11-27 (Phase A prep, read-only audit — no code changed)
- **Source of truth:** `design-tokens.md` + the current tree (`MainActivity.kt`,
  `app/.../ui/theme/*`, `app/src/main/AndroidManifest.xml`).
- **Purpose:** the 3.0 / 3.13 tasks work from this list.

## 1. Hardcoded labels (MainActivity.kt bottom nav)

| Location | Current | Token / required |
|---|---|---|
| `MainActivity.kt` bottom nav item 1 | label `"Download"` (singular) | `Downloads` — list screen title; middle raised 52dp button, `pri` underline on active |
| `MainActivity.kt` bottom nav item 2 | label `"Health"` | Debug-only — leaves the release nav; reachable in debug builds only |
| `MainActivity.kt` bottom nav item 3 | label `"Self heal"` | Debug-only — leaves the release nav; the screen moves under Settings → Diagnostics (3.9.3) |
| All three items | `icon = {}` (empty) | Token nav: Browser / Downloads / Settings with real icons; middle item raised 52dp ink button (orange when active) |

## 2. `left` / `right` layout usages

- None in `MainActivity.kt` or the theme files (checked 2026-11-27).
- The debug screens (`app/.../debug/`) use `padding(horizontal = ...)` /
  `Modifier.padding` only — no `left`/`right` gravity or alignment.
- Gate grep (quickstart §3.3) re-checks the whole `feature-downloads` +
  `app` trees for `Gravity.LEFT` / `Gravity.RIGHT` / `alignment.*left` /
  `alignment.*right` — the 3.13 migration (T087) owns any hit it finds.

## 3. Debug-only route references

| Route (string literal) | Where | Fate in Phase 3 |
|---|---|---|
| `"download"` | `MainActivity.kt` NavHost + bottom nav | Replaced by the typed `NeoDMDestination.Downloads` route (T004/T005) |
| `"health"` | `MainActivity.kt` NavHost + bottom nav | Debug-only; leaves the release nav (kept reachable in debug builds only) |
| `"selfheal"` | `MainActivity.kt` NavHost + bottom nav | Debug-only; leaves the release nav; the screen body moves under Settings → Diagnostics (T068a) |

- No `launchSingleTop` / `popUpTo` / `restoreState` on any bottom-nav tap
  today — T004/T005 add them (research Decision 3.0-1).
- No other NavHost exists in the app; no deep links exist yet (notification
  deep links arrive in 3.3, T029; shortcuts in 3.12, T084).

## 4. Theme state (audit, not a change)

- `Color.kt` already implements the design-tokens.md slots (light + dark,
  `Pri #F2501B`, `Ok #1E8E5A`, panel tokens). `NeoDMTheme` follows the
  system; the Light/Dark/AMOLED/Material You override arrives in 3.13
  (T086) — nothing to fix here.
- `strings.xml` has only app/service/resume strings — all Phase 3 copy is
  new, professional English only (T049 owns the copy review).
- Manifest: one activity, no `ACTION_SEND` / `ACTION_VIEW` filters, no
  TileService, no widget receiver — T013/T018/T083/T084 add them.
