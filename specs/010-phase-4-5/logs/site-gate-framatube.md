# Site gate — framatube.org (PeerTube / Framasoft)

**Date**: 2026-11-28 (Phase 5.6, T135) · **Decision: SHIP** · **Extractor**: `FramatubeExtractor`

## Site

- **Host**: `framatube.org` — Framasoft's public PeerTube instance
  (PeerTube is open-source, federated video software).
- **URL pattern handled**: `https://framatube.org/w/<uuid>` and the
  legacy `https://framatube.org/videos/watch/<uuid>`.
- **What the extractor does**: calls the public PeerTube API v1
  (`GET /api/v1/videos/<uuid>`, no key, no login) and lists the
  progressive files plus the HLS streaming playlist the API exposes
  for the video. No HTML is scraped; no login is used.

## ToS review

- The PeerTube API is public and documented; the instance exposes
  `fileUrl` / `streamingPlaylists` only for videos whose uploaders
  enabled download — the extractor takes exactly what the API
  returns and never probes for anything else. One video per
  extraction, on user request only. No credential use, no
  rate-limit evasion.

## Copyright review

- Framatube hosts overwhelmingly Creative-Commons licensed video
  (Framasoft is a French non-profit promoting free culture). The
  extractor only exposes what the public API returns for the video
  the user opened; it does not search, enumerate, or bulk-download
  the instance.

## DRM

- None. PeerTube has no DRM; the files are plain MP4/WebM and the
  playlist is plain HLS. Nothing is circumvented.

## Play listing wording

- No "download any video" claim. The listing may say NeoDM can
  download public PeerTube (Framatube) videos. No DRM-circumvention
  wording anywhere.

## Limitation (honest)

- Exactly one instance is handled (`framatube.org`). Other PeerTube
  instances are not matched — a direct manifest URL from any
  instance still works through the generic manifest extractor, but
  there is no per-instance discovery. Adding an instance is one
  small extractor + its own gate record.
