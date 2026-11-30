# Cross-phase handoffs — Phases 4–5 (gate record, T152)

Consolidated from the Phase 4–5 spec, contracts, and lane
close-out logs. Nothing is invented here.

## H-1 — Phase 7 MCP browser tools drive `BrowserEngine`
- Source: spec 010 (4.x), spec 011 (Phase 7, D7-4).
- Phase 4 delivered: `BrowserEngine` (open/navigate, download
  links/media extract) behind the `:browser` process + AIDL
  (`IBrowserService`).
- Phase 7 drives it with exactly 4 tools: `browser_open`,
  `browser_navigate`, `browser_extract_links`,
  `browser_extract_media`. No page-text read, no forms/clicking.
  The exact tool list belongs in the Phase 7 spec.

## H-2 — Phase 6.2 smart filename reads the extractor's title/metadata
- Source: spec 010 (5.x), spec 011 (Phase 6.2).
- Phase 5 delivered: the `Extractor` (HLS/DASH, playlists,
  site extractors) with title/metadata on the parsed result.
- Phase 6.2 reads that title/metadata for smart filenames. The
  extractor never writes a filename itself; 6.2 owns the naming.

## H-3 — Phase 3 Settings UI writes the §1.5 browser keys + the `browser_enabled` flag rule
- Source: spec 010 §1.5, spec 009 (3.6 Settings).
- Phase 4 delivered: the 7 browser `EngineSettings` keys
  (T013) and the `browser_enabled` flag rule — the browser
  destination in MainActivity sits behind the flag (T024).
- Phase 3's Settings UI writes those keys. The `:browser`
  process never opens DataStore (multi-process hazard); browser
  settings arrive as an IPC snapshot over the 4A channel.

## H-4 — Phase 8.2 owns the on-device release gate (4.11) + web-compat table
- Source: spec 010 (4.11), spec 012 (Phase 8.2).
- The 4.11 release gate (web-compat + perf + chaos) and the
  web-compat table run on-device in Phase 8.2. The JVM gate
  proves only the runner + table shape (T145). All rows in
  `logs/open-on-device-rows.md` (T151) are 8.2's to close.
