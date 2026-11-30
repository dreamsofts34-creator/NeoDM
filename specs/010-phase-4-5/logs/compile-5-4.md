# Phase 5.4 compile check (T123–T129)

Date: 2026-11-28 (Chunk 3, 5.4 — remux).
Command (the changed modules, main + test):

```
bash sandbox/run-build.sh \
  :core-engine:compileDebugKotlin :feature-extractor:compileDebugKotlin \
  :feature-downloads:compileDebugKotlin :app:compileDebugKotlin \
  :core-engine:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin \
  :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
```

## Result: BUILD SUCCESSFUL in 2m 33s (attempt 2)

- Attempt 1: FAILED — `:feature-extractor:compileDebugUnitTestKotlin`:
  `RemuxTest.kt:66` unresolved `KeptOriginal`. Cause: a typo in the
  opus test — `RemuxPlan.KeptOriginal` (the *result* variant) instead
  of `RemuxPlan.KeepOriginal` (the *plan* variant). Fix (test-only):
  one identifier.
- Attempt 2: **BUILD SUCCESSFUL** — 189 actionable tasks, 14 executed,
  175 up-to-date. The only warning is pre-existing
  (`DownloadDetailTest` Compose-rule deprecation). No test suites
  executed (per brief — tests run once in the Phase 5 verification
  gate).

## What Chunk 3 landed (T123–T129)

- `RemuxStep.kt` (new, T124–T127): `RemuxTrack` (MIME + video flag),
  `RemuxPlan` (`Remux(selected)` / `KeepOriginal(reason)`),
  `RemuxPlanner` (pure Kotlin — the MP4 codec rule: H.264 `video/avc`,
  HEVC `video/hevc`, AAC `audio/mp4a-latm` holdable, nothing else; an
  unholdable video/audio track refuses the WHOLE remux with the codec
  named — never a partial remux; non-audio/video tracks are ignored),
  `RemuxResult` (`Remuxed` / `KeptOriginal(reason)` / `NeedsSpace`),
  `RemuxStep` (the executor: `MediaExtractor` → `MediaMuxer`,
  framework APIs only — FR-533, no ffmpeg/yt-dlp/native library).
  The executor: reads the tracks, plans, adds them to the muxer
  (video first, then audio), copies samples track by track, stops the
  muxer, and moves the temp (`.part.remux`) over the `.part` only on
  success — same directory, so the rename is atomic; a copy +
  delete is the fallback. Any failure (unsupported container,
  codec, timestamp, B-frame, …) deletes the temp and keeps the
  original `.part` untouched (FR-530 — never an empty or corrupt
  file). Track-to-index matching consumes each candidate once, in
  order, so two tracks sharing one MIME never collapse onto one
  extractor index. Space is re-checked before starting (the preflight
  covers ~3× at enqueue; space may have shrunk) — `NeedsSpace`
  pauses, never fails. On the JVM the framework is a stub —
  `setDataSource` throws — and the step degrades to
  `KeptOriginal("UNSUPPORTED_CONTAINER: …")`, so the playlist tests
  prove the fallback path without a device.
- `DownloadEngine.kt` (T126/T127): `DownloadEvent.Remuxing` (the
  remux started — the UI state) + `DownloadEvent.RemuxFinished(remuxed,
  reason)` (the observable record of the outcome).
- `PlaylistDownloader.kt` (T124–T127): ctor param `remuxStep:
  RemuxStep? = null` (null = the joined file publishes as-is);
  `remuxJoined` runs after the join — emits `Remuxing`, runs the
  step, maps `Remuxed` / `KeptOriginal` → `AllDone(remuxed, reason)`
  and `NeedsSpace` → `Paused("OUT_OF_SPACE")` (a resume re-runs the
  join, idempotent, + the remux). `PlaylistOutcome.AllDone` is now a
  data class carrying `remuxed` + `remuxReason` (defaults keep the
  no-remux path unchanged).
- `EngineImpl.kt` (T124/T127): `playlistDownloader()` wires
  `RemuxStep { dir -> spacePreflight.availableBytes(dir) }` (the same
  source as the enqueue preflight); `runPlaylist` emits
  `RemuxFinished` before `publishStep`, so the "remuxing…" state
  resolves to its result.
- `DownloadDetailScreen.kt` (T127): renders "Remuxing…" (mono
  12.5sp, like the status line) while the last event is `Remuxing` —
  an event-derived line, not an invented status: the row's status
  stays RUNNING underneath (FR-3.3-03).
- `RemuxTest.kt` (new, T123): 9 planner tests — video+audio join in
  order; HEVC+AAC holdable; MP3 / Opus / VP9 refuse with the codec
  named; an unholdable track blocks a partial remux; no media tracks
  → `NO_MEDIA_TRACKS`; subtitles ignored; multiple video tracks all
  selected in order.
- `PlaylistStateTest.kt` (T123, executor leg): `remux falls back to
  the original container on JVM and reports the reason` — asserts the
  `Remuxing` + `RemuxFinished(remuxed = false,
  reason = "UNSUPPORTED_CONTAINER: …")` events and that the published
  file is the original join.
- `logs/remux-decision.md` (new, T128): the FR-532 record — no custom
  TS→MP4 remuxer is built in Phase 5; the trigger (gate evidence of
  `MediaMuxer` too narrow on a real device, with the event + the kept
  file), what does NOT trigger it (JVM stub, unholdable codec,
  malformed input, anecdote without evidence), and the evidence the
  gate must show. Status: OPEN, no gate evidence yet.

## Design decisions (owner-delegated, settled in Chunk 3)

- **Planner vs executor split:** the codec rule lives in a pure
  `RemuxPlanner` (JVM-testable); only the executor touches
  `android.media`. The task text names the test file `RemuxTest` in
  `:feature-extractor` tests — followed exactly (it imports the
  planner from `:core-engine`, which the module already depends on).
- **Remux placement:** the step runs inside the downloader, after the
  join and before the publish — the publish stays the one single-pass
  verify+publish path (FR-526, contracts §10.8). The join is the
  honest fallback the step returns to, not a second publish path.
- **Outcome vs failure:** a kept original is a SUCCESS (the download
  completes with the original container); only `NeedsSpace` pauses.
  The reason is carried in `AllDone` + emitted as `RemuxFinished` —
  the event stream is the observability contract; the detail screen
  renders the `Remuxing` state (the T127 requirement) and the
  `RemuxFinished` reason is recorded for the gate / future UI (it is
  immediately superseded by `Completed` on screen, so it is not
  rendered there).
- **T113 interaction (verified by design, not by running):** the
  harness tests' published-file assertions still hold — on the JVM
  the step degrades to `KeptOriginal` (stub), so the published file
  is the joined segments, byte-identical to the served segments.
  On a real device the same tests would remux real media; the
  placeholder bodies are not real media, so the device leg stays
  Phase 8.2.

## Files changed (Chunk 3)

- New: `core-engine/.../engine/RemuxStep.kt`;
  `feature-extractor/src/test/.../extractor/RemuxTest.kt`;
  `specs/010-phase-4-5/logs/remux-decision.md`.
- Edited: `core-engine/.../engine/DownloadEngine.kt` (two events),
  `PlaylistDownloader.kt` (remux wiring + `AllDone`),
  `EngineImpl.kt` (step wiring + `RemuxFinished` emit);
  `feature-downloads/.../ui/DownloadDetailScreen.kt`
  ("Remuxing…" line);
  `core-engine/src/test/.../engine/PlaylistStateTest.kt`
  (fallback test).

## What remains

- Chunk 4 (5.5, T130–T134): `ExtractorLinkRefresh` + T133 composite
  registration (extractor slot only — check T054's browser-slot
  state first, never drop browser wiring) + the segment-URL refresh
  decision (open point 1 in `logs/compile-5-3.md`).
- Chunk 5 (5.6, T135–T141): site gates + framework + first 2–3
  site extractors + jsoup verification (T139).
- Chunk 6 (5.7, T142–T144): maintenance drill.
- Then the Phase 5 verification gate (one run + proof). No test
  suites were executed in this chunk (per brief).
