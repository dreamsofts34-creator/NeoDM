# NeoDM Changelog

Every release gets an entry here, written in user words — what changed
for the person using the app, not what changed in the code. Never write
"bug fixes and improvements" as the whole entry.

## Project archived — 2026-12-19

NeoDM development has ended. Build 18 below is the final build. The
complete internal documentation is preserved in a private archive
repository; this repo keeps the code and public docs as they stand.

## 1.0.0-beta.6 (build 18) — 2026-12-12

The final build: streamed videos finish as proper MP4 files, and the
Downloads list got its new compact cards.

- **HLS downloads convert to MP4.** A downloaded stream is converted
  to a normal MP4 file at the end. If conversion cannot happen, the
  card honestly says "Conversion pending" and the file keeps its real
  `.ts` name instead of pretending to be an MP4.
- **New download cards.** Compact cards with pause/resume in one fixed
  place, part and segment counts, percentage, live speed, size, real
  file type, and a colour per state.

## 1.0.0-beta.6 (build 17) — 2026-12-12

- **Failed downloads resume in place.** Resuming a failed download
  continues the same row and fetches only the missing pieces instead
  of starting a duplicate.
- **Clearer video hand-off messages** when a detected video cannot be
  passed to the downloader, and steadier connection retries.

## 1.0.0-beta.6 (build 16) — 2026-12-12

- **Deep stability sweep.** A full-app review of the browser, video
  detection, and download engine, with the findings fixed in one batch.

## 1.0.0-beta.6 (build 15) — 2026-12-11

- **QR scanner removed.** It was unreliable and unused, so it is gone —
  the app is roughly half the size it was.

## 1.0.0-beta.6 (build 14) — 2026-12-11

- **Fullscreen address bar** in the browser, and Wi-Fi-only downloads
  now start correctly when Wi-Fi returns.

## 1.0.0-beta.6 (build 13) — 2026-12-11

(Build 12 was skipped.)

- **Chrome-like browser.** The browser's look, motion, and flow now
  follow Chrome's.
- **Per-part progress.** The progress bar shows each connection's
  segment, so you can see exactly how a multi-connection download is
  filling in.
- **Video downloads resolve more reliably** from pages that list
  streams.

## 1.0.0-beta.6 (build 11) — 2026-12-09

Videos in the browser can now be downloaded with NeoDM.

- **Download videos from any page.** When a page has a video, a Videos button appears — tap it, pick a quality, and the video downloads through NeoDM like any other download, with pause and resume.
- **Steadier downloads.** A stall in one connection no longer restarts the whole download, and the address bar works like Chrome's.

## 1.0.0-beta.6 (build 10) — 2026-12-08

A pause/resume fix for the bug found on the owner's phone in build 9.

- **Pause now always lands.** Tapping Pause on a multi-connection download now reliably shows Paused. Before, the pause could silently fail and the download would stay stuck on Running.
- **Pause works again after a stuck pause.** If a pause ever failed before, the next tap now pauses the download instead of doing nothing, and the download can be resumed from where it stopped.

## 1.0.0-beta.6 (build 9) — 2026-12-08

A stability + simplicity release: the browser is simpler and the download engine is steadier.

- **Simpler browser.** The new-tab page is just the logo, a search box, and four shortcuts. The toolbar is back, address bar, tab count, and menu — nothing else. The menu has eight items instead of twenty-four. Starting a download takes two taps: name, folder, Start.
- **Downloads screen, cleaned up.** No big header — just filters, search, and your downloads. The row menu has Remove, Rename, Details, Redownload, Refresh link, and Schedule.
- **Media grabber, calmer first paint.** It opens with search, the file list, and one Download button. Filters, refresh, export, and HLS keys wait behind one Advanced button.
- **Downloads no longer strand near 100%.** Pauses, restarts, and publishes that used to leave a download stuck at the end now complete, including after the app is killed mid-publish.
- **Resume works on more servers.** Out-of-range resumes restart cleanly instead of looping, and audio legs retry like video legs do.
- **Full-phone downloads fail gracefully.** If the phone runs out of space at publish time, the download pauses with a clear reason instead of failing.
## 1.0.0-alpha.1 — 2026-11-30

The first Alpha. Install the APK on your phone and try it — this is
the first build that runs end to end.

- **Downloads that resume.** Multi-connection downloads with pause,
  resume, and retry. If the app is killed or the phone restarts, a
  download picks up where it stopped instead of starting over.
- **In-app browser.** A full browser inside the app, in its own
  process so a browser crash never stops a download. Long-press a
  link or media to download it with NeoDM.
- **Media extractor.** Open a page and NeoDM finds the playable
  streams (HLS/DASH) so you can pick a quality and download it.
- **Connect Muse.** Settings → "Connect to Muse" shows a link, key,
  and QR code. Give it to Muse and it can list, add, pause, and
  resume your downloads. You choose what it may touch — every
  permission starts off — and every action it takes is written to an
  audit log you can read.
- **NIA toggle.** Settings has a "Neo Intelligence Algorithm (NIA)"
  switch. It is off by default; turn it on and the app adapts
  connections and speed to your device and network instead of using
  fixed numbers.
- **Small install.** The release build is about 13 MB (APK) thanks to
  R8 minification and resource shrinking.

Notes: this Alpha is dev-signed, not production-signed — it installs
fine on a phone, but it is not a Play Store build. Torrent support is
not in this release; it comes after Alpha.


