# Play Listing / IP Review — NeoDM (spec 012, US-8.9 / FR-823, FR-824)

**Date:** 2026-11-30 | **Lane:** 8.3/8.5 (T033, T034) | **Status:** REVIEWED
draft — not yet submitted. No listing copy existed in the repo; the copy
below is drafted here and reviewed in the same document.

## 1. Listing copy (draft)

**Title (30 chars max):** `NeoDM — Neo Download Manager` (28 chars)

**Short description (80 chars max):**
`Fast, private downloads with resume, queue and an in-app browser.` (65 chars)

**Full description (4000 chars max):**

> NeoDM is a fast, private download manager for Android.
>
> Download files with resume that survives app restarts and reboots.
> Queue downloads, schedule them, and cap speed per download or
> globally. Downloads run in the background with a persistent
> notification, and finished files publish to your Downloads folder.
>
> The built-in browser lets you browse and save files without leaving
> the app. The extractor works with a small set of supported sites
> that host freely licensed media: archive.org, Wikimedia Commons,
> and Framatube.
>
> Your history, queue, and settings stay on your device. There is no
> account and no sign-in. NeoDM shows no ads in the download path.
>
> Features:
> - Resume after pause, restart, or reboot
> - Queue and scheduler with per-download speed limits
> - Wi-Fi-only mode and metered-data guard
> - In-app browser with per-site permissions
> - Supported-site extractor (archive.org, Wikimedia Commons, Framatube)
> - Self-heal and diagnostics if something goes wrong
>
> NeoDM downloads only what you ask it to, from the link you give it
> or from its supported sites. It does not download DRM-protected
> content and does not circumvent DRM.

**Category:** Tools
**Content rating:** Everyone (to be confirmed by the rating
questionnaire — see open question 2 in §4).
**Contains ads:** No. **In-app purchases:** No (v1.0).

## 2. Review against Play's rules

| Rule | Check | Result |
|---|---|---|
| No unauthorised-download encouragement | The copy never says "download from any site", "download any video", or anything that promises downloads from a site without authorisation. It names the three supported sites and says "only what you ask it to, from the link you give it or from its supported sites". | PASS |
| No infringing content | No copyrighted title, logo, or media is named or shown. The three supported sites host freely licensed media. | PASS |
| No YouTube downloading | YouTube is not named anywhere in the copy, and the app has no YouTube downloader (owner decision 2026-11-22). | PASS |
| DRM exclusion | The copy states "It does not download DRM-protected content and does not circumvent DRM." The app has no DRM-circumvention code. | PASS — recorded |
| Site-gate | Extraction is gated to the three supported sites (archive.org, commons.wikimedia.org, framatube.org — `feature-extractor/.../sites/`, one extractor per host, each with a site-gate record in `specs/010-phase-4-5/logs/`). Any other host gets no extraction; the browser can still navigate, but extraction is not promised. | PASS — recorded |
| No deceptive claims | "Resume that survives reboots" is the checkpoint design's promise (≤ one interval × active segments re-downloaded; the literal power-cycle row is still open on-device — see `known-issues.md`). The copy does not claim zero re-download; it claims resume works, which the engine proves. | PASS, with the known-issues caveat |
| No "free" / "best" superlatives | None used. No "world's first" / "most intelligent" claim (NIA ambition wording is never used in user-facing copy). | PASS |

## 3. Screenshots (to be captured — none exist yet)

Screenshots must be captured from the release build and must show:

- The app's own UI only (Downloads list, Add sheet, queue, browser).
- Lawful content only: a download from one of the three supported
  sites (e.g. a public-domain archive.org item), never copyrighted
  media, never a YouTube page, never DRM-protected content.
- No personal data (no real file names from the owner's device, no
  real URLs beyond the supported sites).

Screenshot capture is a release-build task (8.4 lane / Alpha gate), not
a document task. Do not ship a listing with placeholder or
stock screenshots.

## 4. Open questions for the owner (FR-824 — never resolved in the listing's favour)

1. **Play account type (OQ-1, open since 2026-11-26).** Personal vs
   organisation — blocks the listing submission itself (the account the
   beta track, Play vitals, and signing identity live under) and the
   Alpha 14-day closed-test clock. Owner decision needed.
2. **Content rating and the in-app browser.** The browser can navigate
   to any site the user types. Does the rating questionnaire treat that
   as user-generated web content, and does it raise the rating above
   Everyone? No clear answer in the spec — the questionnaire must be
   answered honestly at submission; do not assume Everyone until it is.
3. **`specialUse` FGS for the v1.2 MCP server.** The MCP server ships
   app-open only with no `specialUse` FGS (Phase 7 follow-up). When it
   ships, does Play require a `specialUse` declaration for the server?
   The audit (`play-permissions-audit.md` §4) records it as not
   declared now; the question stays open for v1.2.
4. **Downloading APK files.** The manifest's `VIEW` filter claims
   `.apk` as a downloadable file type (the app downloads the file; it
   does not install packages and requests no install permission). Does
   Play want any additional declaration for an app that can download
   APK files? No clear answer — ask at submission; do not add install
   capability to answer it.
5. **FGS demo video.** Play requires a demo video for the `dataSync`
   declaration. Capture from the release build (a background download
   with the persistent notification). Needed before submission.

## 5. Verdict

The listing copy passes FR-823's review: no unauthorised-download
encouragement, no infringing content, DRM exclusion and the site-gate
recorded. The listing cannot be submitted until open question 1 (Play
account type) is decided and the screenshots + FGS video are captured
from the release build.
