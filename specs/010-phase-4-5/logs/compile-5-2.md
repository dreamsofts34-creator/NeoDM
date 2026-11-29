# Phase 5.2 compile check (T111)

Date: 2026-11-28 (Chunk 1, 5.2).
Command (the changed modules, main + test):

```
bash sandbox/run-build.sh \
  :core-engine:compileDebugKotlin :feature-extractor:compileDebugKotlin :harness:compileKotlin \
  :core-engine:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :harness:compileTestKotlin
```

## Result: BUILD SUCCESSFUL in 1m 18s (attempt 2)

- Attempt 1: FAILED — `:feature-extractor:compileDebugKotlin`:
  `HlsParser.kt:190` argument type mismatch (`Long?` where `Long`
  was expected). Cause: a MAP `BYTERANGE` without an offset left the
  offset null. Fix (production): per the HLS spec a MAP byterange
  without an offset starts at the beginning of the file (`offset ?: 0L`).
- Attempt 2: **BUILD SUCCESSFUL** — 73 actionable tasks, 4 executed,
  69 up-to-date. Log: `logs/compile-5-2-attempt2.log`.

## What Chunk 1 landed (T102–T111)

- Fixtures (T102): 11 recorded manifests under
  `feature-extractor/src/test/resources/manifests/` — HLS master,
  media-720p (MAP + BYTERANGE), live (no ENDLIST), AES-128 (key
  rotation), byterange, DASH SegmentTemplate, DASH SegmentTimeline /
  CMAF, HLS malformed, DASH malformed, HLS DRM (SAMPLE-AES), DASH
  DRM (Widevine ContentProtection).
- `ParseResult.kt` (new): the shared typed parse result — `Ok` /
  `Err(reason)`; a parser never throws for a bad input. DRM is `Err`
  with reason exactly `"DRM not supported"`.
- `HlsParser.kt` (T106/T108/T109): master → variants (+ audio
  renditions); media → segments with MAP init (+ range), BYTERANGE
  (explicit offset or per-URI continuation), AES-128 key rotation
  (explicit `IV=` or media-sequence-derived IV as 32 hex chars);
  live → `isLive = true`; DRM → `"DRM not supported"`; malformed →
  typed error; bounds (1 MiB text, 10,000 segments). Stateless object.
  `HlsSegment.toPlaylistInput()` is the engine-boundary conversion (G-2).
- `DashParser.kt` (T107/T108/T109): SegmentTemplate (number-based
  and SegmentTimeline incl. `r = -1` to the period end) + CMAF/fMP4
  init + media segments; `BaseURL` chain resolution; `$Number$` /
  `$Number%05d$` / `$Time$` / `$$` substitution; ISO 8601 durations.
  Live DASH (`type="dynamic"`) is a typed error — a DASH live
  manifest has no finite segment list, so the FR-511 decision cannot
  be made from it (HLS live is the record-until-stop path). Any
  `ContentProtection` → `"DRM not supported"`. `SegmentList`
  addressing → typed error. XXE hardening (no DOCTYPE, no external
  entities). `DashRepresentation.toPlaylistInputs()` is the
  engine-boundary conversion (G-2).
- Tests (T103/T104/T105): `HlsParserTest` (10 tests), `DashParserTest`
  (8 tests), `ParserLimitsTest` (8 tests) — all compile-green; they
  RUN once in the Phase 5 verification gate, per the brief.
- `ManifestScenarios.kt` (T110): `hls-manifests` + `dash-manifests`
  EXTRA scenarios, registered via `extraScenarios` in `Main.kt`
  (`EXPECTED_COUNT` stays 28); documented under `###` in
  `harness/SCENARIOS.md`. Manifests use relative URLs; segments /
  keys / inits serve small range-aware placeholder bodies.
- Correction carried from Chunk 0 (see `compile-5-1.md`): the
  `PlaylistSegmentInput` key field is `keyUri: String?` + `keyIvHex:
  String?` (a key URL, not a credential-store alias) and the init
  segment gained `initSegmentByteRange: LongRange?` (MAP BYTERANGE).

## Open points for Chunk 2 (not blockers for this chunk)

- **Real-media question (T113):** the harness serves placeholder
  segment bodies (188-byte TS sync pattern; zeroed init/fMP4). The
  gate's "download → remux → plays" leg needs VALID media bytes —
  either a committed minimal media fixture the harness serves, or a
  generated one. Chunk 2 decides; the placeholders are never claimed
  as playable media.
- **Extractor mapping (GenericManifestExtractor, Chunk 2):** how a
  parsed master/manifest maps to `ExtractResult` (variants as
  pickable streams, media playlist as a manifest, DASH video
  representations as quality picks with audio auto-included) is
  decided when the extractor implementation lands — the parsers
  only return their models.
