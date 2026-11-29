# Phase 5.3 compile check (T112–T122)

Date: 2026-11-28 (Chunk 2, 5.3 — playlist download).
Command (the changed modules, main + test):

```
bash sandbox/run-build.sh \
  :core-engine:compileDebugKotlin :feature-extractor:compileDebugKotlin \
  :feature-downloads:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin \
  :core-engine:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin \
  :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin \
  :harness:compileTestKotlin
```

## Result: BUILD SUCCESSFUL in 4m 15s (attempt 3)

- Attempt 1: FAILED — `:core-engine:compileDebugKotlin`: 7 errors, all in
  `PlaylistDownloader.kt`: `BufferPool` unresolved (missing import) and
  `JoinOutcome.Paused` missing a default `reason`. Fix (production):
  import `com.dreamsofts.neodm.runtime.BufferPool`; `Paused(val reason:
  String? = null)`.
- Attempt 2: FAILED — 2 failures: `:feature-extractor:compileDebugKotlin`
  `ManifestFetcher.kt:3` unresolved `okhttp3` (the module had no OkHttp
  dependency — `:core-network` declares it as `implementation`, so it
  does not leak); `:core-engine:compileDebugUnitTestKotlin`
  `PlaylistHarnessTest.kt:5` unresolved `extractor` (the test source
  set had no `:feature-extractor` dependency). Fix (build): add the
  OkHttp BOM + library to `feature-extractor/build.gradle.kts`, and
  `testImplementation(project(":feature-extractor"))` to
  `core-engine/build.gradle.kts` (the T052 datastore precedent).
- Attempt 3: **BUILD SUCCESSFUL** — 192 actionable tasks, 20 executed,
  172 up-to-date. One warning in new code (dead Elvis in
  `ManifestFetcher.kt:50` — OkHttp 5's `response.body` is non-null):
  removed, then a single-module re-run
  (`:feature-extractor:compileDebugKotlin`) **BUILD SUCCESSFUL in
  1m 9s** with the warning gone. No test suites executed (per brief —
  tests run once in the Phase 5 verification gate).

## What Chunk 2 landed (T112–T122)

- `EnqueueRequest` (T114/T119): gains `estimatedTotalBytes: Long? =
  null` (the picker's estimate, preflight only — never a shown total)
  + `liveRecording: Boolean = false` (the picker's live decision,
  written to the row at enqueue, never changed mid-download).
- `PlaylistTransport.kt` (new, T114): `PlaylistSegmentSource`
  (openSegment / fetchKey — segments + keys through the engine's
  `Transport` interface, never a second downloader) + `PlaylistHost`
  (the engine seam: throttled read, headers, pause/cancel/network-wait
  flags, noteBytes, emit, host-limit evidence) + `PlaylistOutcome`
  (AllDone / Paused / Cancelled / NetworkWait / Failed /
  EpisodeExhausted / LinkExpired).
- `PlaylistDownloader.kt` (new, T115/T116/T118/T119/T120):
  `PlaylistSegmentCodec` (newline encoding — see §Design decisions),
  the coordinator: crash reconcile (RUNNING → PENDING, DONE-without-temp
  → PENDING), 512 MiB floor preflight + low-water re-check
  (max(64 MiB, 10%) → `OUT_OF_SPACE`), semaphore parallelism
  (`hlsParallelSegments` LOW 3 / MID 6 / HIGH 8), per-segment retry
  (2.4 taxonomy, `Retry-After` honoured, 410 → LinkExpired, 429/503 →
  host-limit evidence + retry), AES-128 decrypt via
  `CipherInputStream` (key fetched per segment, memory only), the
  200-for-range slice fallback, Content-Length truncation check
  (short body → retryable `TRUNCATED`), temp deleted before each
  attempt (no stale tail bytes — `SegmentWriter.open()` does not
  truncate), durability bytes → `force()` → DAO `DONE` commit (G-12),
  progress with `totalBytes = null` + `segmentCount` (never a faked
  total), join (distinct inits first, then temps in order) + temp/row
  cleanup on COMPLETED or CANCELLED only. Cancellation is rethrown,
  never classified as a failure.
- `EngineImpl.kt` (T114/T115/T121): ctor param `playlistSegmentDao:
  PlaylistSegmentDao? = null` (resolved from `database` when null);
  `enqueuePlaylist` (validates a non-empty segment list + key-IV
  pairing, inserts the PLAYLIST row with `totalBytes = null`, writes
  the segment rows, the estimate preflight
  max(512 MiB, 3 × estimate), the "Later" PAUSED hold, then
  `promoteQueue`); the `runWorker` PLAYLIST dispatch (after the
  pressure/network gates + limiter setup, before the `isParallel`
  dispatch — the totalBytes preflight is skipped, the total is
  unknown); `runPlaylist` (outcome → finalizers, exactly like
  `runSingleStream`); `EnginePlaylistHost` + `EnginePlaylistSegmentSource`
  (inner classes — `WorkerHandle` / `throttledSource` / `emit` stay
  private; the key fetch reads at most 17 bytes, so a non-key body is
  rejected); the downloader gets the engine's injected `delayMs` (the
  test seam — never a real `delay`).
- `EngineModule.kt` (T114): `playlistSegmentDao = db.playlistSegmentDao()`.
- `EngineTestKit.kt` + `InMemoryPlaylistSegmentDao` (T112/T113):
  `var playlistSegmentDao` (default in-memory, `ConcurrentHashMap`
  keyed by (downloadId, segmentIndex)); wired into both `EngineImpl`
  constructions.
- `Extractor.kt` (T117): `extractSegments(manifest, context,
  representationId?)` with a refusing default + `ParsedManifest`;
  `Stream` gains `representationId` (the DASH representation id);
  `StreamKind` gains `MANIFEST` (an HLS variant — a playlist, not a file).
- `ManifestFetcher.kt` (new, T116): `ManifestFetcher` (fetchText, 1 MiB
  cap enforced while reading — refused, never truncated) +
  `OkHttpManifestFetcher` (probe client, page UA/Referer only; cookie
  resolution via `credentialRef` is a follow-up — see §Open points).
- `GenericManifestExtractor.kt` (new, T116/T117): claims any `http(s)`
  URL in `supports`, sniffs content in `extract` (HLS `#EXTM3U`, DASH
  `<MPD`); master → variants as MANIFEST streams; media playlist →
  the manifest + summed duration; MPD → video reps as VIDEO_ONLY
  streams (with `representationId`) + the MPD manifest; DASH resolve
  picks the video rep (or the requested id) + auto-includes the best
  audio rep after the video segments; HLS live → `isLive = true`;
  DASH live is a typed error; any `ContentProtection` → `"DRM not
  supported"`.
- `AppModule.kt` (T100): `provideExtractor` registers the generic
  extractor (probe client) after the debug fake — the fake first (its
  one test URL), the generic second (it claims every `http(s)` URL).
- `QualityPicker.kt` (new, T117): stateless composable — exactly the
  formats returned (stream rows: quality label + bandwidth; manifest
  rows: HLS/DASH + host); token radii (22dp cards, 16dp buttons),
  the host's `MaterialTheme.colorScheme`; `formatBandwidth` is
  locale-safe (`Locale.US`).
- `ExtractorViewModel.kt` (new, T117): plain `ViewModel` (factory,
  no Hilt plugin in the module): load → pick → resolve → enqueue via
  `DownloadCommands`; a live manifest becomes `LiveConfirm` (the
  record-until-stop decision) instead of enqueueing; `confirmLiveRecord`
  enqueues with `liveRecording = true`; `cancelLiveRecord` returns to
  the pick list; the preflight estimate is
  `bandwidthBps × totalDurationMs / 8000` bytes, null when unknown.
- `ExtractorScreen.kt` (new, T117): the MainActivity host — loading /
  pick / live-confirm dialog / error / enqueued (navigates once).
- `DownloadsNav.kt` (T117): `NeoDMDestination.Extractor`
  (`extractor?url={url}`, `Uri.encode` at creation).
- `MainActivity.kt` (T117): injects `Extractor`, adds the Extractor
  route (ViewModel via `ExtractorViewModelFactory`, `onDone` → detail).
- `MediaFlow.kt` (T117): `buildPlaylistRequest` gains
  `estimatedTotalBytes` + `liveRecording`.
- `feature-extractor/build.gradle.kts` (T117): the `neodm.compose`
  plugin + `lifecycle-viewmodel-compose` + `:automation` (the
  ViewModel's `DownloadCommands`) + the OkHttp BOM/library.
- `PlaylistStateTest.kt` (new, T112): 8 tests — completion + joined
  publish (totalBytes null, temps/rows deleted, each segment once);
  pause/resume re-fetch (latched in-flight segment; DONE segments
  never re-fetched); progress never carries a faked total; the live
  flag set at enqueue and unchanged; the floor preflight (no fetch);
  the estimate preflight (3× rule, both legs); empty-list rejection;
  key-without-IV rejection. Hermetic fake call factory (Range-aware,
  per-URL request counts, latch + hold seams).
- `PlaylistHarnessTest.kt` (new, T113): 3 tests, real-harness-only
  (`assumeTrue(server is RealHarness)`, the T017 precedent) — the HLS
  AES playlist (decrypt proof: published == 4 × 188-byte plaintexts;
  key fetch counts); pause/resume (log slice: enc0–2 once, enc3
  twice); the DASH template playlist (video + audio: published ==
  768 zero bytes — 2 inits + 10 segments; per-URL counts).
- `ManifestScenarios.kt` (T113): the AES segments are encrypted at
  serve time (AES-CBC/PKCS5Padding; key/IV mapping mirrors
  `aes128.m3u8` exactly — enc0/enc1 key1 + IV 1, enc2/enc3 key2 + IV
  2/3); `enc3.ts` answers slowly (3 s) on its FIRST request only,
  for the pause/resume leg; the key files are now shared constants.

## Design decisions (owner-delegated, settled in Chunk 2)

- **V4 schema frozen — newline encoding for key/IV/init-range (no
  migration):** `keyRef` carries `keyUri + "\n" + keyIvHex` (the IV is
  always present when encrypted — the parser derives a sequence IV
  when the manifest states none); `initSegmentRef` carries `url` or
  `url + "\n" + "start-end"` when a MAP BYTERANGE exists. A URI never
  contains a literal newline, so the split is unambiguous. The
  alternative (a v4→v5 migration for IV/range columns) was rejected:
  it would collide with spec 011's planned v4→v5 migration (whoever
  lands first takes v5, the other v6). If a later phase takes the v5
  slot for other reasons, the encoding can move into real columns
  without changing the downloader's behaviour.
- **Integration seam — `PlaylistDownloader` + `PlaylistHost` +
  `PlaylistSegmentSource`:** the downloader is a separate class in
  `:core-engine` (tasks.md wins over plan.md — never under
  `:feature-extractor`); it reaches the engine only through the two
  interfaces, so `WorkerHandle` / `throttledSource` / `emit` stay
  private (the host looks the handle up in `workers` by id).
- **Enqueue PLAYLIST branch (T114/T115):** validates the segment list
  + key-IV pairing; the row carries `transferKind = PLAYLIST`,
  `liveRecording`, `totalBytes = null`; the file name is the picker's
  title (or `download` for a direct engine call); segment rows are
  written before promotion; no probe, no byte-range planner.
- **Outcome mapping in `runPlaylist`:** `AllDone` → `publishStep`
  (the 2.6 completion consumer comes free); `Paused(reason)` →
  `pauseWithReason` + `finalizePause`; `Cancelled` → delete temps +
  rows + `finalizeCancel`; `NetworkWait` → `finalizeNetworkWait`;
  `Failed` → `failRow`; `EpisodeExhausted` → `handleEpisodeExhausted`;
  `LinkExpired` → `enterRefreshingLink` (the extractor slot is still
  null in this chunk — it fails `LINK_EXPIRED` honestly; Chunk 4
  wires the extractor refresh).
- **Join + remux hook:** the join concatenates distinct inits first,
  then the segment temps in order (the legitimate baseline join — TS,
  and fMP4 init + media forms a valid fragmented MP4). Chunk 3's
  `RemuxStep` will be tried before the join; on remux failure the
  concat stays as the "original container" fallback (FR-529/530).
- **T113 real-media decision:** the harness serves placeholder
  segment bodies, and `MediaExtractor`/`MediaMuxer` are Android-only
  — so no JVM harness test can prove "remux → plays". T113's harness
  test proves the JVM-provable legs (download → all segments DONE;
  the remux INPUT is byte-identical to the served segments in order,
  init first; pause/resume byte-count proof). The remux → plays leg
  is a **documented device leg (Phase 8.2)**, not faked on JVM. The
  AES leg is made real: the harness encrypts at serve time and the
  test asserts the published file equals the plaintexts.
- **Extractor mapping (decided at Chunk 2):** HLS master → variants as
  MANIFEST streams; HLS media → the manifest; DASH MPD → video reps
  as VIDEO_ONLY streams with `representationId`, the MPD as the
  manifest; the DASH pick auto-includes the best audio rep after the
  video segments; the remux (Chunk 3) groups by `initSegmentRef`. HLS
  separate audio renditions are exposed in the parser model but NOT
  separately downloaded in this chunk (known limitation — the variant
  playlist is assumed muxed).
- **QualityPicker + media flow (G-3):** the pick flows into the
  `EnqueueRequest` via `MediaFlow` BEFORE `engine.enqueue`. Only the
  MainActivity side is built in this chunk — the browser side cannot
  be wired because `BrowserActivity` is a placeholder shell and
  `MediaPanel` has no host (the T041 panel-wiring gap from lane 4B is
  still open); the `MediaPanel.onOpenExtractor` → MainActivity
  handoff lands when the browser UI host exists.
- **Mirror interaction (recorded, not built):** `failRow`'s mirror
  switch would be wrong for a PLAYLIST row (the segment list belongs
  to the original manifest, not a mirror's) — but `mirrorProvider` is
  null in this phase, so no switch can fire. When a mirror provider
  lands, PLAYLIST rows must skip the mirror switch.

## Open points (not blockers for this chunk)

1. **Segment-URL refresh after expiry (Chunk 4, 5.5):** the
   `RefreshedLink` extension (optional `segments`) + the engine's
   PLAYLIST branch in `applyRefreshedLink` — decided at Chunk 4, as
   planned. Until then a 410 on a segment fails `LINK_EXPIRED`.
2. **Continuous live re-extraction:** this chunk downloads the window
   listed at enqueue; continuous re-extraction (new segments as a
   live playlist grows) rides the 5.5 refresh mechanism. The
   `liveRecording` flag is honoured as "record the listed window".
3. **Cookie resolution via `credentialRef` (fetcher follow-up):** the
   fetcher sends UA + Referer only in this chunk; a site extractor
   that needs cookies resolves its reference through the credential
   store at extract time.
4. **The 720p playlist's byterange segments are a parser fixture, not
   a download fixture:** they name 75232-byte ranges of a 188-byte
   placeholder file, so a download of that playlist would 416. The
   T113 tests use the AES playlist (plain URLs) and the DASH template
   playlist instead.
5. **Real-media fixture (unchanged from Chunk 1):** the harness
   placeholders are never claimed as playable media; the remux →
   plays leg is a Phase 8.2 device leg.

## Files changed (Chunk 2)

- New: `core-engine/.../engine/PlaylistTransport.kt`,
  `PlaylistDownloader.kt`;
  `feature-extractor/.../extractor/ManifestFetcher.kt`,
  `GenericManifestExtractor.kt`, `QualityPicker.kt`,
  `ExtractorViewModel.kt`, `ExtractorScreen.kt`;
  `core-engine/src/test/.../engine/PlaylistStateTest.kt`,
  `PlaylistHarnessTest.kt`.
- Edited: `core-engine/.../engine/DownloadEngine.kt`
  (`EnqueueRequest` fields),
  `EngineImpl.kt` (ctor param, `enqueuePlaylist`, `runWorker`
  dispatch, `runPlaylist`, host/source inner classes),
  `di/EngineModule.kt` (DAO wiring),
  `build.gradle.kts` (test `:feature-extractor` dep);
  `core-engine/src/test/.../engine/EngineTestKit.kt`
  (`playlistSegmentDao` var + `InMemoryPlaylistSegmentDao`);
  `feature-extractor/.../extractor/Extractor.kt`
  (`extractSegments`, `ParsedManifest`, `Stream.representationId`,
  `StreamKind.MANIFEST`), `MediaFlow.kt` (estimate + live params),
  `build.gradle.kts` (compose plugin, ViewModel, `:automation`,
  OkHttp);
  `feature-downloads/.../navigation/DownloadsNav.kt`
  (`NeoDMDestination.Extractor`);
  `app/.../AppModule.kt` (generic extractor registration),
  `MainActivity.kt` (extractor injection + route);
  `harness/.../scenarios/ManifestScenarios.kt` (AES encryption at
  serve time, slow first `enc3.ts`, key constants).

## What remains

- Chunk 3 (5.4, T123–T129): `RemuxStep` + `RemuxTest` +
  `logs/remux-decision.md`.
- Chunk 4 (5.5, T130–T134): `ExtractorLinkRefresh` + T133 composite
  registration (extractor slot only — check T054's browser-slot
  state first, never drop browser wiring) + the segment-URL refresh
  decision (open point 1 above).
- Chunk 5 (5.6, T135–T141): site gates + framework + first 2–3
  site extractors + jsoup verification (T139).
- Chunk 6 (5.7, T142–T144): maintenance drill.
- Then the Phase 5 verification gate (one run + proof). No test
  suites were executed in this chunk (per brief).
