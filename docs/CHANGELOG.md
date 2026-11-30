# NeoDM Changelog

Every release gets an entry here, written in user words — what changed
for the person using the app, not what changed in the code. Never write
"bug fixes and improvements" as the whole entry.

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

## Unreleased

- (Next entry written at the next release gate.)
