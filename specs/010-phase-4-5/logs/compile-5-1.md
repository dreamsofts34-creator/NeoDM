# Phase 5.1 compile check (T101)

Date: 2026-11-28 (Chunk 0, 5.1).
Command (quickstart §1 targeted set — the three changed modules, main + test):

```
bash sandbox/run-build.sh \
  :core-engine:compileDebugKotlin :feature-extractor:compileDebugKotlin :app:compileDebugKotlin \
  :core-engine:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
```

## Result: BUILD SUCCESSFUL in 2m 19s (attempt 3)

- Attempt 1: FAILED — `:feature-extractor:compileDebugKotlin`:
  `Unresolved reference 'data'` at `MediaFlow.kt:3`. Cause: `:feature-extractor`
  had no `:core-data` dependency, so `com.dreamsofts.neodm.data.*` did not
  resolve. Fix (production): added `implementation(project(":core-data"))`
  to `feature-extractor/build.gradle.kts` — the extractor genuinely needs
  the data types now (`SourceType`, `TransferKind` in `MediaFlow`).
- Attempt 2: main compiles green; FAILED at
  `:feature-extractor:compileDebugUnitTestKotlin`:
  `Unresolved reference 'id'` at `MediaFlowTest.kt:105`. Cause: `CredentialRef`
  is a value class with property `alias`, not `id`. Fix (test-only):
  `context.credentialRef?.alias`.
- Attempt 3: **BUILD SUCCESSFUL** — 186 actionable tasks, 12 executed,
  174 up-to-date. Log: `logs/compile-5-1-attempt3.log`.

## What Chunk 0 landed (T097–T101)

- `EnqueueRequest` gains `transferKind: TransferKind = RANGE` +
  `segments: List<PlaylistSegmentInput>? = null` (G-1) and the new
  `PlaylistSegmentInput` boundary type (`core-engine/.../DownloadEngine.kt`).
  Landed early (in 5.1, not 5.3) so T098's media-flow test builds the
  request honestly. The enqueue BRANCH for PLAYLIST (skip probe, write
  segment rows) still lands with T114/T115 in Chunk 2 — no behaviour
  changes in this chunk; all existing callers keep the RANGE default.
- `ExtractContext` gains `credentialRef: CredentialRef? = null` (G-6).
- `ExtractorRegistry` (new): the single bound `Extractor`; first
  `supports` wins; registration is startup-only.
- `MediaFlow.buildPlaylistRequest` (new): pure conversion from a picked
  manifest + parsed segments to the PLAYLIST enqueue request.
- `ExtractorArchitectureTest` (T097): ArchUnit — no feature code calls a
  parser directly; only Extractor implementations / the registry may
  depend on `HlsParser`/`DashParser` (name-matched, so it passes
  vacuously until Chunk 1 lands the parsers).
- `MediaFlowTest` (T098): registry + fake extract shapes, PLAYLIST
  request build, credential-ref flow, first-supporting-extractor order.
  The segments in the request test are hand-built stand-ins for parsed
  output (real parsing: Chunk 1; engine side: Chunk 2).
- `NeoDMApplication` registers `ModuleDescriptor(id="feature-extractor",
  safeModeEligible=false)` + no-op starter (T099).
- `AppModule.provideExtractor` (T100): the registry; the fake extractor
  registers only under `BuildConfig.DEBUG` (a release build never
  answers a real URL with canned data).
- `feature-extractor/build.gradle.kts`: `testImplementation(libs.archunit.junit4)`,
  `testImplementation(libs.coroutines.test)`, `implementation(project(":core-data"))`.

No test suites executed (per the Chunk 0 brief — tests run once in the
Phase 5 verification gate). No schema change, no new dependency beyond
the catalogued ArchUnit/coroutines-test (both already in the catalog).

## Correction (Chunk 1, before any consumer exists)

`PlaylistSegmentInput.keyRef: CredentialRef?` was wrong: a credential-store
alias cannot represent an arbitrary HLS key URL. Replaced with
`keyUri: String?` (the key URL, fetched at segment time, held in memory
only — G-9) + `keyIvHex: String?` (32 lowercase hex chars, explicit or
media-sequence-derived IV from the parser). No consumer existed yet
(MediaFlowTest does not use the key fields), so nothing else changed.
