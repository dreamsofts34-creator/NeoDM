# Site gate — commons.wikimedia.org (Wikimedia Commons)

**Date**: 2026-11-28 (Phase 5.6, T135) · **Decision: SHIP** · **Extractor**: `WikimediaCommonsExtractor`

## Site

- **Host**: `commons.wikimedia.org` — Wikimedia Commons, the freely
  licensed media repository.
- **URL pattern handled**: `https://commons.wikimedia.org/wiki/File:<name>`
- **What the extractor does**: calls the public, documented MediaWiki
  API (`action=query&prop=imageinfo&iiprop=url|size|mime`, no key, no
  login) for the file named in the page URL and returns the file URL
  the API exposes, as one progressive stream. No HTML is scraped.

## ToS review

- MediaWiki API use is allowed and documented; Wikimedia's API
  etiquette asks for a descriptive User-Agent identifying the client.
  The extractor sends the app's User-Agent through the normal fetch
  seam (no browser impersonation, no spoofing). One file per
  extraction, on user request only; no bulk enumeration.

## Copyright review

- Commons media is freely licensed by repository policy (CC BY,
  CC BY-SA, public domain, and similar); every file page carries its
  licence, and the extractor does not strip or alter it — the file is
  downloaded exactly as the API serves it. The extractor only handles
  a file page the user opened; it never searches or enumerates the
  repository.

## DRM

- None. Commons serves plain media files; there is no DRM to
  circumvent and none is attempted.

## Play listing wording

- No "download any video" claim. The listing may say NeoDM can
  download freely licensed media from Wikimedia Commons. No
  DRM-circumvention wording anywhere.
