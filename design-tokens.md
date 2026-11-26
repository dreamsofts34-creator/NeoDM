# NeoDM — Design Tokens

Extracted verbatim from the UI preview (`ui-preview/NeoDM_UI_Preview/index.html`).
This file is the single source of truth for the app's look. The Compose theme
(Phase 0.3 scaffold) implements these tokens — no invented colors, radii or
type sizes.

## Color — Light

| Token | Value | Use |
|---|---|---|
| `bg` | `#F5F1EA` | App background (warm cream) |
| `card` | `#FFFDF8` | Cards, sheets, search bar |
| `ink` | `#15110F` | Primary text, dark panel, raised nav button |
| `mute` | `#7C7468` | Secondary text |
| `line` | `#E4DDD0` | Borders, dividers |
| `pri` | `#F2501B` | Primary accent (vivid orange-red) |
| `pri-t` | `#FCE4DA` | Primary tint (badges, AI tag) |
| `ok` | `#1E8E5A` | Done / success |
| `pan` | `#15110F` | Dark hero panel (speed / NeoNet) |
| `pant` | `#F5F1EA` | Text on dark panel |
| `tone` | `#F8E3DA` | Browser gradient top, shortcut circles |
| `tone2` | `#F1CDBF` | Pills (Page grabber / Incognito) |

## Color — Dark

| Token | Value |
|---|---|
| `bg` | `#12100E` |
| `card` | `#1D1915` |
| `ink` | `#F5F1EA` |
| `mute` | `#A0978A` |
| `line` | `#322C25` |
| `pri-t` | `#3E2217` |
| `tone` | `#2B1E19` |
| `tone2` | `#43291F` |
| `pan` | `#2A241E` |
| `pri`, `ok` | unchanged (`#F2501B`, `#1E8E5A`) |

Theme follows system (Auto) with Light / Dark override in Settings.

## Typography

- **Sans — Geist** (weights 400–800). Headings tight tracking:
  `h1` 32sp / 700 / −1.2 letter-spacing; logo 56sp / 800 / −3.4 (with `DM`
  in `pri`); section titles 25sp / 500 / −0.8.
- **Mono — Geist Mono** (weights 500–700). All numbers and metadata:
  speed 46sp / 700 / −3 (`MB/s` label 14sp); meta rows 11.5sp / 500;
  tags, codes and panel labels 11–12sp.
- Body text 14.5sp, secondary 12.5–13.5sp.
- **License (verified 2026-11-26): Geist + Geist Mono are SIL OFL 1.1 — bundling
  in the app is allowed.** Ship the TTFs (from `vercel/geist-font`) with the
  OFL license file beside them. Compose: use static weights
  (Regular/Medium/SemiBold/Bold) — variable fonts are risky on older devices.

## Shape

- Cards / panels: **28dp** (`card`, hero panel 26dp, feed 28dp)
- Search pill: **31dp**; action pills: **28dp**
- Buttons: 16dp; ext badge 13dp; icon buttons 14dp; switches 14dp
- Bottom sheet: 28dp top corners; tab switcher cards 22dp
- Borders: 1dp `line`; ext badge 1.5dp `ink` (muted when paused/done)
- Shadows: soft — `0 1px 0 rgba(ink,.04), 0 8px 24px rgba(ink,.06)` light;
  `0 8px 24px rgba(0,0,0,.4)` dark

## Components (from the preview — implement as-is, polished)

- **Browser home:** centered `neoDM` logo, search pill, two pills
  (Page grabber / Incognito), shortcut circles, feed card with media thumb
  + `Get` button.
- **Downloads hero panel (dark):** `DUAL CONNECTION` header with toggle,
  NeoNet diagram (Wi-Fi + Mobile lanes merging), big mono speed,
  per-network split, AI-live strip when AI control is on.
- **Download row:** ext badge (e.g. MP4), name (+ `AI` tag when AI-added),
  **8-segment progress bar** (completed segments in `pri` when dual),
  mono meta `downloaded / total` + status (`MB/s · Wi-Fi+4G`, Paused,
  `Waiting for Wi-Fi`, Done in green).
- **Filter tabs:** All / Active / Done, underline `pri` on active.
- **Feature cards (Settings):** `ONLY IN NEODM` eyebrow tag with orange dot,
  title + switch, one-line copy, footer row. (Minimal professional English.)
- **Settings groups:** rounded 22dp card, rows with icon + title + value/switch.
- **Bottom nav:** 3 items (Browser / Downloads / Settings); middle item is a
  raised 52dp ink button (orange when active).
- **Add download sheet:** grab handle, link field + Paste, probe card
  (ext badge, name, size, `Resumable`), orange Start button.
- **Tab switcher:** 2-column grid, dark tab cards with mini preview,
  inactive-items row, search field.
- **AI control sub-page:** toggle, QR pairing box + one-time code,
  endpoint row, auto-off segmented control, tool chips
  (`list_downloads`, `add_download`, …), recent activity log.

## Motion

- Screen enter: 0.22s ease, translateY 4dp + fade. Sheet: 0.3s
  cubic-bezier(.2,.8,.2,1). Progress bars: 0.9–1s linear width.
- Respect `prefers-reduced-motion` / system animator-off: no decorative
  motion when the user disables animations (Lite mode toggle in Settings).

## Copy rules

- Minimal professional English in UI labels. No extra explanation lines.
- Statuses are truthful: show only what the engine reports.
