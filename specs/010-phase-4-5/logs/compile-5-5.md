# Phase 5.5 compile check (T130–T134)

Date: 2026-11-28 (Chunk 4, 5.5 — re-resolution).
Command (the changed modules, main + test):

```
bash sandbox/run-build.sh \
  :core-engine:compileDebugKotlin :feature-extractor:compileDebugKotlin \
  :harness:compileKotlin :app:compileDebugKotlin \
  :core-engine:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin \
  :harness:compileTestKotlin :app:compileDebugUnitTestKotlin
```

## Result: BUILD SUCCESSFUL in 2m 54s (attempt 3)

- Attempt 1: FAILED — two test-compile errors, main code green:
  - `ExtractorLinkRefreshTest.kt:36` — `DownloadEntity` constructed
    without `createdAt` (a required param, no default).
  - `PlaylistRefreshTest.kt` — `PlaylistSegmentInput` has no
    `isByterange` param (it is `byteRange: LongRange?`); `FakeServer`
    does not exist (the kit's server is `FakeHarness()`); `ErrorCode`
    is not in `com.dreamsofts.neodm.data` and `DownloadEntity` has no
    `errorCode` field — failures are asserted via `errorReason`
    (the existing "OUT_OF_SPACE" pattern).
- Attempt 2: FAILED — two remaining test-compile errors:
  - `ExtractorLinkRefreshTest.kt:36` — `DownloadEntity` also needs
    `updatedAt` (the compiler reports one missing param per run; the
    full required set is `url`, `fileName`, `partPath`, `createdAt`,
    `updatedAt` — verified by grep, both helpers now pass all five).
  - `PlaylistRefreshTest.kt:89` — `awaitRow` returned `Unit`: a
    `while (true)` as a `withTimeout` lambda's last expression makes
    the lambda `Unit`, so `return@withTimeout row` mismatches. Fixed
    with a variable accumulator (`found`, returned as the lambda's
    last expression).
- Attempt 3: **BUILD SUCCESSFUL** — 189 actionable tasks, 10 executed,
  179 up-to-date. The only warnings are pre-existing
  (`EngineFaultTest` unnecessary `!!` on a non-null `ResponseBody`,
  two sites — not this chunk's files). No test suites executed
  (per brief — tests run once in the Phase 5 verification gate).

All three attempts fixed every error at once per round (no
one-by-one rounds, no reverts).

## What Chunk 4 landed (T130–T134)

**T132 (extractor refresher, main)** — `ExtractorLinkRefresh.kt`
(new): the `LinkRefresher` for `EXTRACTOR` rows. A PLAYLIST row
re-resolves by re-running the extractor (`extract()` to sniff the
kind when the URL carries no `.m3u8`/`.mpd` suffix, then
`extractSegments()`); the fresh manifest URL + the fresh segment
list ride `RefreshedLink.segments`. A non-playlist row returns null
without touching the extractor; a failed manifest fetch returns
null; no internal retry (the engine enforces at-most-once-per-
expiry); the suspension is cancellable (no catch swallows
`CancellationException`).

**T133 (validator check + resume/restart, engine + wiring)** —
`EngineImpl.kt` (`applyPlaylistRefresh` + `rewritePlaylistSegments`
+ `urlPath`, written in Chunk 4's first half): the engine-side rule.
Per-index URL-path comparison (the query is the signature, the
path is the content identity) — same length + same paths → update
the expired segments' URLs, resume from the stopped segment
(DONE segments keep their temps, never re-fetched); a path
mismatch → restart that segment (PENDING + temp deleted) with
`errorReason = "REFRESHED_FILE_CHANGED"`; a different length →
whole restart + rewrite the segment table. A fresh link without
segments fails `LINK_EXPIRED`. `AppModule.provideLinkRefresher`
now fills the extractor slot (`ExtractorLinkRefresh(extractor)`);
the browser slot stays `null` until lane 4A's `BrowserBridge`
(T031) — the browser wiring is untouched.

**T130 (tests)** — the match-rule coverage is split across the two
files, because the rule needs the engine + the segment table and
the refresher needs the extractor:
- `ExtractorLinkRefreshTest.kt` (new, `:feature-extractor` tests):
  6 tests — re-resolve to the fresh list, non-playlist → null,
  failed fetch → null, suffix-less URL sniffed, DASH by suffix,
  cancellation ends the refresh.
- `PlaylistRefreshTest.kt` (new, `:core-engine` tests): 5 tests —
  match → resume from the stopped segment (request counts prove no
  full re-download), mismatch → restart with reason, shape change
  → whole restart, null fresh link → FAILED `LINK_EXPIRED` (called
  once), link without segments → FAILED `LINK_EXPIRED` (called
  once). The factory gained `expiredUrls` (410) + is now `internal`
  so this file shares it with `PlaylistStateTest`.

**T131 (harness scenario + SC-5.5 leg)** —
`SignedPlaylistScenarios.kt` (new): `/signed-playlist/playlist.m3u8`
serves a 4-segment playlist with signed segment URLs. Generation 1
staggers the expiries (seg0/seg1 +1500 ms, seg2/seg3 +500 ms); each
segment request sleeps 1000 ms before the expiry check, so seg0/seg1
serve and seg2/seg3 410 mid-download; a re-fetch issues a 60 s
expiry for every segment. Single-use per harness process (the
generation counter is process-global, like the `enc3` first-request
sleep) — the gate restarts the harness fresh per run. Registered
via `extraScenarios` in `Main.kt` (never `FIRST_LIST`,
`EXPECTED_COUNT` stays 28) + a `### signed-playlist` entry in
`harness/SCENARIOS.md`. `PlaylistHarnessTest` gains the SC-5.5 leg
(short-expiry → re-resolve → resume; the counts are the byte-count
proof: seg0/seg1 once, seg2/seg3 twice, the manifest twice) and its
setUp now wires the real `ExtractorLinkRefresh` into the kit
(dormant for the other legs — invoked only on LINK_EXPIRED).

**T134** — this log; no suite execution.

## Files changed

- `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/ExtractorLinkRefresh.kt` (new)
- `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorLinkRefreshTest.kt` (new)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`applyPlaylistRefresh`, `rewritePlaylistSegments`, `urlPath` — Chunk 4 first half)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/LinkRefresher.kt` (`RefreshedLink.segments` — Chunk 4 first half)
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistRefreshTest.kt` (new)
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistStateTest.kt` (`PlaylistCallFactory` now `internal` + `expiredUrls` 410)
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistHarnessTest.kt` (SC-5.5 leg + real refresher in setUp)
- `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/SignedPlaylistScenarios.kt` (new)
- `harness/src/main/kotlin/com/dreamsofts/neodm/harness/Main.kt` (extra scenario registration)
- `harness/SCENARIOS.md` (`### signed-playlist`)
- `app/src/main/java/com/dreamsofts/neodm/AppModule.kt` (extractor slot filled; browser slot stays null)

## Remaining

- Phase 5, Chunk 5 (5.6, T135–T141): site-extractor framework + first 2–3 sites (sites unnamed — owner question, not blocking).
- Phase 5, Chunk 6 (5.7, T142–T144): maintenance drill + checklist + version tracking.
- Phase 5 verification gate (separate agent, one run + proof).
- T145–T152 are gate-readiness per the lane plan, not this agent's.
