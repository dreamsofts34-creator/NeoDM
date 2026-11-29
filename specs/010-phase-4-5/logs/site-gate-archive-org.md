# Site gate — archive.org (Internet Archive)

**Date**: 2026-11-28 (Phase 5.6, T135) · **Decision: SHIP** · **Extractor**: `ArchiveOrgExtractor`

## Site

- **Host**: `archive.org` — the Internet Archive, a non-profit digital library.
- **URL pattern handled**: `https://archive.org/details/<identifier>` and
  `https://archive.org/download/<identifier>/...`
- **What the extractor does**: calls the public, documented metadata API
  (`https://archive.org/metadata/<identifier>`, no key, no login) and lists
  the video files the API exposes for the item, as progressive streams.
  No HTML is scraped; no page is rendered; no login is used.

## ToS review

- The Archive's terms allow accessing and downloading the content it
  serves publicly; its stated mission is universal access to knowledge.
  The extractor uses the public metadata API exactly as documented
  (a plain GET, app User-Agent), which is the same API the Archive's
  own download pages use. No rate-limit evasion, no credential use,
  no automated bulk harvesting — one item per extraction, on user
  request only.

## Copyright review

- Archive video items are overwhelmingly public-domain or
  Creative-Commons licensed; the metadata API returns each item's
  licence (`licenseurl`) with the record. The extractor only exposes
  files the public API lists for the item the user opened — it does
  not search, enumerate, or bulk-download the Archive, and it never
  touches controlled-lending (borrow-only) content, which the metadata
  API does not expose as downloadable files.
- **Limitation (honest)**: the extractor does not verify the per-file
  licence before listing; it relies on the Archive's public listing.
  The app downloads only what the user explicitly picks.

## DRM

- None. The Archive serves plain files (MP4/WebM/OGV); there is no
  DRM to circumvent and none is attempted.

## Play listing wording

- No "download any video" claim. The listing may say NeoDM can
  download public-domain / Creative Commons video from the Internet
  Archive. No YouTube, no DRM-circumvention wording anywhere.

## Bounds

- The metadata API response is subject to the extractor fetch seam's
  1 MiB cap (G-7): an item with an exceptionally large file list
  returns a typed error, never a crash and never a partial list.
- Only video files are listed (known video formats / extensions);
  originals are preferred over derivatives.
