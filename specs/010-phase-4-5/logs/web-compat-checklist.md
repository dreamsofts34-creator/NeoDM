# Web-compat checklist — Phases 4–5 (gate record, T147)

Per FR-454: the top ~50 sites + video sites + Google/Microsoft OAuth
logins + file upload + payment-redirect flows + PDF, as a committed
pass/fail table, re-run on every regression. Per FR-455: sites that
do not work on WebView go into the "known issues" list below — never
silently broken.

**Status: NOT RUN.** This table is FILLED by the on-device run
(Phase 8.2), not by this task. No row below has been tested; every
result cell says `not run` until the phone run fills it. Do not
fill a row from a guess, a desktop browser, or the JVM gate —
WebView behaviour is proven on a phone only.

How a row is judged (on-device): open the site in the NeoDM
browser, wait for load, scroll, tap the primary action, and note
pass/fail + what broke. `pass` = loads, renders, and the primary
action works. `fail` = does not load, renders broken, or the
primary action fails — with the failure named in the Notes column
and the site added to "known issues" below.

## Top sites (general web)

| # | Site | Result | Notes |
|---|------|--------|-------|
| 1 | google.com | not run | |
| 2 | youtube.com | not run | see also Video sites |
| 3 | facebook.com | not run | |
| 4 | instagram.com | not run | |
| 5 | x.com | not run | |
| 6 | wikipedia.org | not run | |
| 7 | amazon.com | not run | |
| 8 | reddit.com | not run | |
| 9 | linkedin.com | not run | |
| 10 | github.com | not run | |
| 11 | stackoverflow.com | not run | |
| 12 | bing.com | not run | |
| 13 | yahoo.com | not run | |
| 14 | duckduckgo.com | not run | |
| 15 | openai.com | not run | |
| 16 | chatgpt.com | not run | login flow — see OAuth section |
| 17 | microsoft.com | not run | |
| 18 | apple.com | not run | |
| 19 | netflix.com | not run | see also Video sites |
| 20 | twitch.tv | not run | see also Video sites |
| 21 | pinterest.com | not run | |
| 22 | tumblr.com | not run | |
| 23 | quora.com | not run | |
| 24 | medium.com | not run | |
| 25 | wordpress.com | not run | |
| 26 | blogger.com | not run | |
| 27 | ebay.com | not run | |
| 28 | aliexpress.com | not run | |
| 29 | etsy.com | not run | |
| 30 | walmart.com | not run | |
| 31 | target.com | not run | |
| 32 | bbc.com | not run | |
| 33 | cnn.com | not run | |
| 34 | nytimes.com | not run | paywall — load + article view |
| 35 | theguardian.com | not run | |
| 36 | weather.com | not run | |
| 37 | accuweather.com | not run | |
| 38 | maps.google.com | not run | |
| 39 | drive.google.com | not run | |
| 40 | docs.google.com | not run | |
| 41 | sheets.google.com | not run | |
| 42 | slides.google.com | not run | |
| 43 | gmail.com | not run | |
| 44 | outlook.com | not run | see also OAuth section |
| 45 | dropbox.com | not run | |
| 46 | zoom.us | not run | |
| 47 | teams.microsoft.com | not run | |
| 48 | slack.com | not run | |
| 49 | notion.so | not run | |
| 50 | figma.com | not run | heavy canvas app — load only |

## Video sites

| # | Site | Result | Notes |
|---|------|--------|-------|
| 51 | youtube.com/watch | not run | playback in page |
| 52 | vimeo.com | not run | playback in page |
| 53 | dailymotion.com | not run | playback in page |
| 54 | twitch.tv (live) | not run | live playback |
| 55 | netflix.com (browse) | not run | browse only — playback is DRM, expect known-issue |
| 56 | archive.org/details | not run | public video playback |

## Logins (OAuth)

| # | Flow | Result | Notes |
|---|------|--------|-------|
| 57 | Google sign-in (accounts.google.com) | not run | sign in, stay signed in across a restart |
| 58 | Microsoft sign-in (login.microsoftonline.com) | not run | sign in, stay signed in across a restart |
| 59 | GitHub sign-in (github.com/login) | not run | |
| 60 | Facebook sign-in | not run | |

## Flows

| # | Flow | Result | Notes |
|---|------|--------|-------|
| 61 | File upload (input type=file) | not run | pick a file from Downloads, submit |
| 62 | File download (a PDF link) | not run | must offer the NeoDM download, not a dead tap |
| 63 | Payment redirect (checkout → 3-D Secure → return) | not run | test on a sandbox checkout; never a real charge |
| 64 | PDF in page (a .pdf URL) | not run | renders or offers download |
| 65 | Print / share from page | not run | |

## Known issues (FR-455)

Sites that do not work on WebView go here — never silently broken.
Empty until the on-device run fills it.

| Site | What breaks | First seen (gate) |
|------|-------------|-------------------|
| — | — | — |
