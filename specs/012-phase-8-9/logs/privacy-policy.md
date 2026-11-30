# Privacy Policy — NeoDM (Neo Download Manager)

**Status:** DRAFT — ready to host. **The live URL is not set yet:** the
in-app link currently points at the placeholder
`https://dreamsofts.example/privacy` (owner decision OQ-4). Replace the
placeholder with the real URL before release; the policy text below does
not change with the URL.

**Last updated:** 2026-11-30 | **Applies to:** NeoDM for Android,
Alpha / v1.0 (torrent is v2 — see §5).

---

## What NeoDM is

NeoDM is a download manager for Android. It downloads files from links
you give it, in an in-app browser, and from a small set of supported
sites. It has no account and no sign-in.

## What stays on your device

Your download history, queue, settings, and browser history are stored
on your device only (in the app's private storage). They are never
uploaded to Dreamsofts. There is no Dreamsofts server that holds your
data, so there is nothing server-side to delete — clearing the app's
data in-app or in system settings removes it.

## What leaves your device

Only four things leave your device, and only in the ways described
here:

1. **The file you asked to download.** When you add a link, NeoDM
   sends a request (the link and the byte range it needs) to the host
   serving that file. That is the download itself. The host sees the
   request, as any download does.

2. **File names and addresses Muse reads go to the AI service.** If
   you connect Muse (the "Connect with Muse" feature, v1.2), Muse can
   list, add, pause, and resume your downloads. To do that, the file
   names and addresses Muse reads go to the AI service. This only
   happens if you connect it yourself — it is off by default, and you
   can disconnect it at any time. Muse cannot change your settings.

3. **What a website asks for in the in-app browser.** If you visit a
   website in NeoDM's browser and that site asks for your camera,
   microphone, or location, the site only gets it if you allow it, for
   that site. NeoDM itself never records audio, takes photos, or reads
   your location.

4. **Crash reports go to Google Play.** If the app crashes, the crash
   report goes to Google Play (Play vitals), where Dreamsofts reads it
   to fix bugs. No crash data is sent to Dreamsofts directly, and no
   crash-reporting SDK inside the app collects anything.

## What NeoDM never collects

NeoDM never asks for your name, email, address, or phone number. It
never reads your messages, contacts, calendar, or health data. It reads
no device identifier and no advertising ID. It shows no ads and has no
analytics.

## Downloads from supported sites only

NeoDM's extractor works with a small set of supported sites that host
freely licensed media (archive.org, Wikimedia Commons, Framatube).
NeoDM does not promise downloads from any site, does not download
DRM-protected content, and does not circumvent DRM. YouTube downloading
is not part of NeoDM.

## Torrent (v2 — not in this release)

When torrent support ships (v2, off by default), peers in a torrent
swarm will see the torrent info-hash and your IP address — that is how
BitTorrent works. Seeding (uploading after a download finishes) is off
by default. This policy will be updated at the v2 release; the Alpha /
v1.0 build collects and shares no torrent data.

## Children

NeoDM is not directed at children and collects no data from children.

## Changes

If this policy changes, the new version will be posted at the same URL
and the "Last updated" date above will change.

## Contact

Dreamsofts — the studio behind NeoDM. (Contact address to be added
with the real policy URL, OQ-4.)

---

## In-app wording match (FR-822)

The in-app note (`audit_log_privacy`, Settings → Audit log) reads:

> "File names and addresses Muse reads go to the AI service."

The policy uses the same sentence verbatim in §"What leaves your
device" item 2, so the policy and the in-app note say the same thing in
the same words. Reviewed together 2026-11-30.
