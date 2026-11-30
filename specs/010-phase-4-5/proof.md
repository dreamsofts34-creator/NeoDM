# Phase 5 verification gate — proof (spec 010, Phases 4–5)

**Gate verdict: NOT GREEN.** 1021 tests executed, 1014 pass, 6 fail,
1 skip. Phase 5 implement is complete and the gate closed the
Phase 5 work except for the 6 failures below — 3 are carried known
items, 3 are Phase 5 items with exact causes recorded (one is a
follow-up design fix, one an undiagnosed stall, one a flake to
watch). No suite was re-run beyond the attempt budget; what remains
is recorded here, not hidden.

## Per-module counts (fresh JUnit XMLs only)

| Module | Executed | Pass | Fail | Skip | Run |
|--------|----------|------|------|------|-----|
| core-engine | 357 | 351 | 6 | 1 | re-run 3 (final) |
| core-data | 59 | 59 | 0 | 0 | re-run 2 |
| core-network | 68 | 68 | 0 | 0 | first full run |
| core-runtime | 90 | 90 | 0 | 0 | first full run |
| feature-downloads | 84 | 84 | 0 | 0 | first full run |
| feature-browser | 117 | 117 | 0 | 0 | first full run |
| feature-extractor | 74 | 74 | 0 | 0 | re-run 3 (final) |
| automation | 10 | 10 | 0 | 0 | first full run |
| app | 93 | 93 | 0 | 0 | interrupted re-run |
| harness | 69 | 69 | 0 | 0 | first full run |
| **Total** | **1021** | **1014** | **6** | **1** | |

The 1 skip is `real128ConnectionsDownloadMatchesHash` (needs a
128 MiB harness restart — expected). Static annotation count is
1027 across 138 test files; the 6 unexecuted annotations are the
ReleaseGateTest tests (T145, compile-checked only per the task).
Compile set green at gate start (`logs/gate-compile-1/2/3.log`).

Run history: first full run 2026-11-28 16:39 UTC — 983 tests,
25 fail, 2 skip, core-data incomplete (SIGSEGV). Re-run 1
(interrupted by a runtime restart mid core-engine; no exit marker)
— app 93/93, feature-extractor 74/1, core-data 30/59 partial,
core-engine 0. Re-run 2 — core-engine 357/7, core-data 59/59,
feature-extractor 74/1. Re-run 3 (final, fresh harness) —
core-engine 357/6, feature-extractor 74/74. No green suite was
re-run.

## The 6 remaining failures (exact text + cause)

1. **sc007** — `EngineHarnessTest`: `checkpointing must cost < 5%
   (enabled median=591ms, suppressed median=543ms)`.
   Owner-accepted baseline (Phase 2.3 decision; 5% bar stays a
   Phase 8 target). Carried, not a defect.
2. **Short-expiry (SC-5.5)** — `PlaylistHarnessTest`: `seg2 fetched
   once expired + once fresh expected:<2> but was:<1>`.
   **Cause (proven from the harness log + code):**
   `GenericManifestExtractor.extract()` fetches the manifest
   (generation 1), then `extractSegments()` fetches the SAME
   manifest again (generation 2) to parse the segments — so the
   parsed segments carry gen-2 URLs (60 s expiry, no stagger) and
   never expire mid-download. The scenario's gen-1 stagger is
   consumed by the second fetch. Log proof: the segment URLs
   carry `?gen=2&exp=...` and each segment was fetched once;
   the manifest was fetched twice before the download.
   **Follow-up:** reuse the fetched manifest text between
   `extract()` and `extractSegments()` (one fetch, not two) so
   the segments carry gen-1 URLs. SC-5.5 is FAIL until then.
3. **AES pause stall (SC-5.3 pause leg)** — `PlaylistHarnessTest`:
   `Timed out waiting for 30000 ms` (waiting for 3 segments DONE).
   **Cause: undiagnosed.** Harness-log proof: all 4 segments +
   both keys were fetched once within ~10 ms of enqueue
   (18:53:30.958–30.966 UTC), then nothing — no retry, no
   progress, no completion for 30 s. The identical AES completes
   leg PASSES in the same run, so the fetch/decrypt/join path
   works; the stall is specific to the pause test's run and
   needs a targeted diagnostic probe (same method as the
   `.buffer()` diagnosis below), not a guessed fix.
   SC-5.3 is PARTIAL (pause leg open; playback on-device open).
4. **SpeedLimiter re-split (SC-5.1)** — `SpeedLimiterHarnessTest`:
   `download went COMPLETED with only 0 overlap samples (bps=[])`.
   Known Phase 2 PARTIAL, carried.
5. **SpeedLimiter presence flip (SC-5.4)** — `SpeedLimiterHarnessTest`:
   `Timed out waiting for 120000 ms`. Known Phase 2 FAIL, carried.
6. **SpeedLimiter stored caps** — `SpeedLimiterHarnessTest`:
   `Timed out waiting for 180000 ms`. **New in re-run 3; passed
   in re-run 2 and in the first full run.** No code change in
   this gate touches the byte-range/cap path, so this reads as
   a flake under parallel load, not a proven regression — but
   it is recorded, not dismissed: watch it in the next gate run.

## Production bugs found + fixed in this gate

1. **Playlist `.buffer()` — every playlist segment Truncated
   (REAL bug, all 9 playlist timeouts).**
   `PlaylistDownloader.streamToTemp` called `.buffer()` on the
   `BufferedSource` returned by `host.throttled(...)`. On a value
   statically typed `BufferedSource`, `.buffer()` resolves to the
   MEMBER `BufferedSource.buffer()`, which returns the source's
   internal (empty) `okio.Buffer` — not the source itself. Every
   segment read hit EOF at once (readTotal 0 != Content-Length
   → TRUNCATED on every attempt, retrying forever). Proved by a
   counting-stream probe (24 requests, 0 bytes read) + an
   in-loop probe (`iterations=1 firstRead=-1 readTotal=0
   expectedLength=13`, `throttledClass=okio.Buffer`). Fix: drop
   the `.buffer()` — `host.throttled` already returns a
   BufferedSource. The `.buffer()` extension only wraps a plain
   Source; the other two call sites (`EngineImpl` 2665/3950)
   are correct because their receivers are plain Sources.
2. **Encrypted-length check — every AES segment Truncated forever
   (REAL bug).** `fetchSegmentOnce` compared the bytes read from
   the DECRYPTED stream against the Content-Length, which is the
   CIPHERTEXT length (192-byte ciphertext → 188-byte plaintext in
   the harness AES leg). Every encrypted segment failed the check
   and retried forever (harness log: enc0–enc3 + key1/key2
   fetched dozens of times). Fix: skip the length check when
   decrypting; the decrypt (padding) + publish hash are the
   integrity proof for encrypted segments.
3. **Wikimedia extractor — no page ever matched (REAL bug).**
   `WikimediaCommonsExtractor` filtered pages with
   `objectOrNull("imageinfo")`, but `imageinfo` is a JSON array —
   no page ever matched, every lookup errored "file not found".
   Fix: `arrayOrNull("imageinfo")` (the chunk-5 fix only changed
   the later read, not the filter).
4. **Harness dispatcher — Phase 5 routes unreachable (REAL bug,
   harness dev-tool).** `ManifestScenarios`/`SignedPlaylistScenarios`
   were registered in `Main.kt` but `ScenarioEngine.dispatch`
   only served `/<name>/file.bin` — every `/manifests/*` and
   `/signed-playlist/*` request 404'd. Fix: prefix routes for
   both (precedent: `/cookie-gated-page/page`). Also: the
   `harness-install` snapshot predated the Phase 5 scenarios
   (only `MediaScenarios.class` in the jar) — rebuilt from the
   current tree twice (`:harness:installDist` + copy) and the
   rebuild step is now in quickstart §2. Lesson recorded: verify
   `unzip -l harness.jar | grep -i Scenarios` before any gate.

## Test-only fixes in this gate

- `MediaFlowTest`: title "Test Video" → "Test video", stream URL
  `test-video/720p.mp4` → `test-video-720p.mp4`, manifest URL
  `test-video/master.m3u8` → `test-video.m3u8`, duration 120_000
  → 60_000 — all aligned to `FakeExtractor`, the documented shape.
  (One assertion per run surfaced because JUnit stops at the first
  failure in a method; all four are fixed in one batch now.)
- `PlaylistStateTest` pause leg: expected join `"ZERONETWO"` →
  `"ZEROONETWO"` (test typo — dropped the "O" of "ONE"; the
  engine's join was correct).
- `PlaylistHarnessTest.requestCounts`: strip the query string
  before grouping (the harness log records `pathWithQuery`, so
  a signed segment counted as 0).
- `ModuleSetTest`: added `com.dreamsofts.neodm.extractor.sites`
  to the expected package set.
- `ExtractorArchitectureTest`: excluded test classes by name —
  `DO_NOT_INCLUDE_TESTS` does not recognise Android's
  `debugUnitTest` output layout, so parser unit tests counted
  as 18 "feature code calls a parser" violations.

## Per-SC results (Phase 5)

- **SC-5.1** — PASS (contract tests + media flow + arch test green).
- **SC-5.2** — PASS (Hls/Dash parsers + limits green).
- **SC-5.3** — PARTIAL (HLS download + DASH + AES completes green;
  harness pause leg stalls — see failure 3; playback on-device open).
- **SC-5.4** — PARTIAL (remux planner + fallback green; playback
  on-device open).
- **SC-5.5** — FAIL (extractor double-fetch mints gen-2 URLs —
  see failure 2).
- **SC-5.6** — PASS (site extractors + drill + site-gate records).
- **SC-5.7** — PASS (maintenance drill + versions tracked).

Phase 4 SCs (all 15): carried proven from the combined Phase 3+4
gate and re-confirmed here — `:feature-browser` 117/117 in the
first full run. No Phase 4 regression in this gate.

## T145–T152 (gate readiness) — 8/8 done

- T145 — `ReleaseGateTest.kt` written (runner + pass/fail table
  shape, 6 tests) and compile-checked (BUILD SUCCESSFUL,
  `logs/gate-compile-releasegate.log`). Runs on-device in 8.2.
- T146 — `browser_enabled` flag: implementation already exists
  (`EngineSettings.browserEnabled` + `setBrowserEnabled` +
  MainActivity gating, OFF by default); verified in code, `:app`
  93/93 green.
- T147 — `logs/web-compat-checklist.md` written (65 rows, all
  `not run` — filled by the on-device run).
- T148 — `logs/browser-release-gate.md` written (flip rule +
  current state: OFF, no flip).
- T149 — quickstart §2–§3 fixed (harness-install rebuild step,
  full 10-suite list, 5.5 leg correction).
- T150 — `logs/test-inventory.md` written (138 files, 1027
  annotations, executed totals above).
- T151 — `logs/open-on-device-rows.md` header updated to the
  Phase 5 gate outcome (all rows still open).
- T152 — `logs/handoffs.md` verified complete (H-1–H-4, nothing
  invented).

Spec 010 tasks: **93/152** (was 85/152).

## On-device rows (stay OPEN)

All WebView behaviour (SC-4.1, 4.2, 4.8–4.15), the 50-site
web-compat table, LOW-tier 30-tab memory, 50k-history latency,
lite-mode data, default-player playback (SC-5.3, SC-5.4) — see
`logs/open-on-device-rows.md`. The owner tests on his device
after the full plan (owner rule).

## Carried known items (do not chase in this gate)

sc007 (owner-accepted), SpeedLimiter re-split (SC-5.1 PARTIAL) +
presence flip (SC-5.4 FAIL), portal-transfer resume stall (top
defect before Alpha, Phase 2 follow-up). `core-data` SIGSEGV
crashed the first full run's suite (21/59); the re-run completed
59/59 green.

## Log index

- `logs/gate-compile-1/2/3.log` — compile set green at gate start.
- `logs/gate-units.log` — first full run (BUILD FAILED 24m 33s).
- `logs/gate-rerun-units.log` — re-run 1, interrupted by a runtime
  restart (no exit marker; partial results in §Run history).
- `logs/gate-rerun2-units.log` — re-run 2 (BUILD FAILED 20m).
- `logs/gate-rerun3-units.log` — re-run 3, final (BUILD FAILED 22m 18s).
- `logs/gate-diag-playlist*.log` — the `.buffer()` diagnosis probes.
- `logs/gate-harness-rebuild.log`, `gate-harness-rebuild2.log` —
  harness install rebuilds (installDist).
- `logs/gate-harness2/3/4/5/6.log` — harness starts.
- `logs/gate-compile-releasegate.log` — T145 compile check.
- `logs/test-inventory-raw.txt` — static @Test counts per file.
- `logs/lane-5-plan.md`, `logs/compile-5-*.md` — implement records.

## Follow-up (2026-11-29, after gate close)

Full record: `logs/gate-phase5-followup-report.md`. Agent `0f3054c5` (completed 01:23 PKT).

**Follow-up 1 — SC-5.5 FIXED, verified twice.** The double-fetch is fixed: `GenericManifestExtractor.extractSegments()` now reuses the manifest text fetched by `extract()` (`Manifest.text`, `Extractor.kt:139`; reuse at `GenericManifestExtractor.kt:148`) instead of fetching the manifest a second time. Short-expiry leg passes in the filtered run AND in the full `:core-engine` run. **SC-5.5 is now PASS.**

**Follow-up 2 — AES pause stall (SC-5.3 pause leg): harness race PROVEN and fixed, leg still fails in the full run for a NEW worker-side reason — no guessed fix applied.** Proven: the leg's premise ("enc3 slow on first request, 3 s") was a process-global one-shot (`ManifestScenarios.requestCounts`, no reset); the AES leg ran first and consumed it, so the pause leg's download completed in ~200 ms, and `EngineImpl.pause()` is a silent no-op on a non-running row, so a COMPLETED row can never become PAUSED. Harness fix (per-manifest-fetch slow slot via `claimSlowSlot()` CAS) verified live by the full-run harness log: AES leg enc3 served 2.97 s after its siblings, pause leg enc3 at 3.00 s. New finding: the pause leg still fails at the first 30 s wait — the harness served enc0/1/2 within 70 ms of enqueue and enc3 at +3.0 s, all 200/192 B, keys fetched, nothing further for ~27 s; the engine had all four segment responses by ~13.6 s, but the DAO never showed 3 DONE within 30 s. That is a worker-side stall after fetch (decrypt/read/commit path), intermittent under full-suite load. Mechanism unproven. Next step: an in-worker probe under full-suite load (25 ms DAO polling, segment states + temp sizes + key-fetch timing + dispatcher saturation). **SC-5.3 stays PARTIAL.**

**Full `:core-engine` re-run after the follow-ups: 357 tests, 351 pass, 5 fail, 1 skip** (gate was 6 fail: short-expiry fixed, stored-caps flake did not reproduce — watch cleared — one NEW timing failure). Failures: sc007 (owner-accepted); **eight connections — NEW** — `8 connections (729 ms) must beat the 1-connection baseline (705 ms)`, 24 ms timing miss, reads as a load flake, watch in the next gate run; pause leg (new worker-side stall, above); SpeedLimiter re-split (PARTIAL, carried); SpeedLimiter presence flip (FAIL, carried). 1 skip: `real128ConnectionsDownloadMatchesHash` (expected).

Files changed by the follow-up: `Extractor.kt` (`Manifest.text`), `GenericManifestExtractor.kt` (text reuse), `ManifestScenarios.kt` (per-manifest-fetch slow slot, `requestCounts` removed). Probe test `PlaylistPauseDiagTest.kt` was created for diagnosis and deleted afterwards. Harness install rebuilt from the tree and reinstalled; harness stopped after the full run.

Follow-up logs: `logs/gate-phase5-followup-attempt1.log` (compile failure of the agent's own probe, zero tests), `gate-phase5-followup-attempt2.log` (filtered PlaylistHarnessTest + probe, 5 tests / 2 failed), `gate-phase5-followup-harness-rebuild.log`, `gate-phase5-followup-fullrun.log` (18m 57s), `gate-phase5-followup-harness-fullrun-log.json`.

## Updated per-SC results (Phase 5, after follow-up)

SC-5.1 PASS · SC-5.2 PASS · SC-5.3 PARTIAL (pause leg open — worker-side stall to probe) · SC-5.4 PARTIAL (playback on-device open) · SC-5.5 PASS · SC-5.6 PASS · SC-5.7 PASS.

## Probe — pause stall (2026-11-29, after the follow-up)

Full record: `logs/gate-phase5-probe-report.md`. Agent `a5443c5a` (completed 03:35 PKT).

**Verdict: the follow-up run's 30 s first-wait stall is NOT proven and did NOT reproduce.** What IS proven is a different, adjacent mechanism: the harness's own `Thread.sleep(3_000)` blocks a Netty event-loop thread, delaying exactly one key fetch per run by ~3 s and collapsing the pause window to milliseconds — which is what makes the leg flaky. **No production fix was applied; none is proven.**

**Proven — harness key-fetch delay:** attempt 1's harness log (2131 entries), three AES legs: exactly one key fetch per run is delayed ~3 s, always ending within ~70 ms of enc3's response (AES leg: enc2's key2 delayed to +3.01 s; probe: s1's key1 to +3.00 s; real pause leg: no key delayed). Mechanism: `ManifestScenarios.handle()` does `Thread.sleep(3_000)` inline in the enc3 handler (`ManifestScenarios.kt:121-122`); Ktor/Netty runs handlers on event-loop threads, so a key request landing on that thread waits out the sleep. Harness artifact, not an engine bug — but it collapses the pause window: with no delay the window is ~2.9 s; with the delay it is milliseconds.

**Proven — pause-window collapse (attempt 1 probe trace):** the probe's first wait SUCCEEDED (countDone=3 at t=3091 ms), then failed at `awaitStatus(PAUSED)` (60 s): at t=3091 ms s3's temp was already 188 B — body fully read, only the DONE commit remained — and the row was COMPLETED before `pause()` was called. `pause()` correctly no-ops on a COMPLETED row. The real leg calls `pause()` immediately and PASSED in the same run (3.463 s).

**Proven — v1 probe stack-filter defect:** captures found `workers=0` because the filter matched only `neodm-worker-*` threads, but the engine worker runs on `Dispatchers.IO` (`EngineImpl.kt:228`, `:2284`). v2 fixed the filter and moved captures after the pause — but v2 never ran.

**30 s first-wait stall — NOT proven, NOT reproduced.** Attempt 1 did not reproduce it (probe first wait OK at 3.091 s; real leg passed at 3.463 s). Leading hypothesis, UNPROVEN: `Dispatchers.IO` pool exhaustion from leaked blocked threads of earlier tests. No thread dump from that run exists.

**Attempt 1 — full `:core-engine`, 21m 16s: 358 tests (357 + probe), 4 failed, 1 skipped** (sc007 owner-accepted; probe — fails by design; SpeedLimiter re-split PARTIAL; presence flip FAIL). Real pause leg PASSED. Eight-connections did NOT reproduce. **Attempt 2 — killed externally** (SIGTERM, exitSignal 15, 392 s in, ~6.5 min; killer unknown, no OOM): no playlist results, no third run (budget spent). The temporary probe test was deleted from the real tree after diagnosis.

**Remaining:** harness-only fix (proven cause, no production change) — make the enc3 slow response non-blocking (schedule the 3 s delay on a timer/executor, return the response from the scheduled task; `claimSlowSlot()` CAS stays so the slow slot still fires once per manifest fetch). Then key fetches are never delayed and the pause window stays ~2.9 s wide. Verify with a full `:core-engine` run; if the 30 s stall reproduces, the v2 stall-episode stack capture (design in the probe report) is the instrument for it. **SC-5.3 stays PARTIAL until the leg passes in a full run.**

Probe logs: `logs/gate-phase5-probe-{compile,compile2,compile3,compile4,compile5,attempt1,attempt2,harness,harness2,harness3}.log`, `logs/gate-phase5-probe-harness-attempt1-log.json`, `logs/gate-phase5-probe-baseline-hashes.txt`, `sandbox/run-build-probe.sh` (isolated build script, kept as scratch for a re-run).

## Harness fix — enc3 non-blocking delay (2026-11-29, after the probe)

Full record: `logs/gate-phase5-harnessfix-report.md`. Agent `9785c89a` (completed 04:18 PKT).

**The fix (harness-only — no production change):** the handler path is synchronous by design (`ScenarioHandler` is a plain function; making handlers suspend would have forced `runBlocking` into the Netty adapters — the same class of bug), so the delay moved into the already-suspend response-write path: `ServeModel.kt:153` new `ServeResult.delayBeforeResponseMs: Long = 0`; `HarnessServer.kt:431` `delay(...)` at the top of `executeResult`, before any response byte; `ManifestScenarios.kt:130` the enc3 branch carries `.copy(delayBeforeResponseMs = if (slow) ENC3_SLOW_MS else 0)` (`ENC3_SLOW_MS = 3_000L`). The `claimSlowSlot()` CAS is unchanged — one slow slot per manifest fetch. No `Thread.sleep` call remains in the file (one mention left, in a comment). `SignedPlaylistScenarios.kt:120` keeps its own sleep (different scenario, out of scope).

**Verification — attempt 1 (attempt 2 not used):** `:harness:installDist` BUILD SUCCESSFUL 3m 7s; fresh harness restart, health 200. Full `:core-engine:testDebugUnitTest` (rsync snapshot 22:45:28Z, fresh 64 MiB harness): **361 tests, 5 failed, 1 skipped, BUILD FAILED in 25m 12s** (361 = 357 baseline + 4 new Lane 6 tests). **Pause leg PASSED, 3.194 s. Short-expiry (SC-5.5) PASSED, 2.294 s. AES completes PASSED, 3.138 s. Eight-connections PASSED, 1.853 s (did not reproduce). PlaylistStateTest pause leg PASSED, 30.057 s. The 30 s first-wait stall did NOT reproduce** — probe v2 was not needed.

**Harness-log evidence — no key fetch delayed:** raw log saved (`gate-phase5-harnessfix-harness-attempt1-log.json`, 2130 entries). Both AES legs: every key fetch for enc0/enc1/enc2 lands within 75 ms of the manifest — including three served *during* the pending enc3 delay. The only keys after the 3 s mark are enc3's own key2, 1–2 ms after enc3's bytes. In the buggy runs the delayed key was always for an already-served early segment (enc2's key2 at +3.01 s); that signature is gone. The pause window stayed ~2.9 s wide in both legs.

**The 5 failures:** sc007 (owner-accepted); SpeedLimiter re-split (PARTIAL, carried); SpeedLimiter presence flip (FAIL, carried); **NetworkPolicyHarnessTest — `portal html on the transfer request parks and the html is never written`** — timeout 180 s at `awaitCompleted` after `setCaptivePortal(false)` — NOT caused by this fix (the portal test uses `/captive-portal/file.bin`, delay field 0 for every response; its transfer requests were served immediately). Harness log shows 7 transfer requests serving ~48 MiB, then zero further requests for the remaining ~16 MiB — **the known portal-transfer resume stall (top defect before Alpha) reproduced with fresh evidence**; a lane edited `EngineImpl.kt` between the probe's run and this run (md5 changed from the probe baseline `56567c0e…` to `075b845e…`; `PlaylistDownloader.kt`/`PlaylistHarnessTest.kt` unchanged) — whether the lane edit caused it or exposed the known intermittent defect needs the portal diagnostic (separate task, launched); **NiaToggleTest — `no superlative intelligence claim appears in the source trees`** — lane-side self-triggering test bug: the test file contains its own banned phrases ("most intelligent", "world's first") and scans itself — Lane 6 to exclude its own test file from the scan. 1 skip: `real128ConnectionsDownloadMatchesHash` (expected).

**SC-5.3 update:** the pause leg now PASSES in a full run (3.194 s) and the PlaylistStateTest pause leg passes (30.057 s). SC-5.3 stays PARTIAL only because playback on-device is still open (Phase 8.2).

## Portal-transfer resume stall — diagnostic (2026-11-29)

Full record: `logs/gate-portal-diag-report.md` (18,080 bytes). Agent `9b8f0a55` (completed 06:11 PKT).

**Verdict: mechanism UNPROVEN. The stall did NOT reproduce.** No production fix applied — none is proven. No guessed fix.

**The lane edit did NOT cause the stall.** Diff of `EngineImpl.kt` probe-baseline (md5 `56567c0e…`) vs current (`0a2d89cf…`): **66 added lines, 0 removed** — only the Lane 6 NIA gate (T018) and hash-index write (T031), both additive, neither touching the resume/park path. The defect predates Lane 6.

**The stall's shape, proven from the two harness logs:** park works; in the passing run the resume's re-probe arrives 110 ms after the last sibling request and the download completes in 2.4 s; in the stalled run zero requests follow the park for 180 s. The pre-park sequences are identical (probe → no-Range portal page → probe → seg portal page → 7 siblings, ~48 MiB). The defect is a resume that never starts.

**A related stall shape was already fixed (2026-11-28, Phase 3+4 gate):** `parkForNetwork` now schedules its own resume when the snapshot already allows — the case where the resumed transfer hits the one-shot portal page and re-parks after the clear. That fix is in the tree; it does **not** cover the harness-fix shape (park landed while snapshot=Wait).

**Refuted by code + trace:** the putIfAbsent/stale-handle race (`workers.remove` is the next synchronous statement after the park write; the SharedFlow emit doesn't suspend — no coroutine can interleave; trace shows workers==0 at every parked snapshot in all 6 probe iterations); the host gate (no Retry-After involved); the pressure gate (null signals in this test); a stale merged snapshot (StateFlow replays latest); a supervisor stuck awaiting outcomes (fix 5 + NonCancellable send; and the park did land).

**Proven harness fact that changes the probe's meaning:** the `transfer` one-shot portal counter is closure state per harness start — `reset()` never re-arms it. Only filtered-run iteration 1 ever saw a real transfer-path park; all other probe iterations parked via the entry gate only. The real transfer leg is the true test — and it passed.

**Per-attempt results:** 1a/1b compile failures only (lane's `PartialHashFetcher` breakage — lane fixed it itself 23:46Z — then the probe's missing `suspend`, fixed); 1c (filtered) **BUILD SUCCESSFUL — probe 1/1 PASS, 12.4 s, 3/3 iterations COMPLETED**; 2 (full `:core-engine`) **killed by a runtime restart ~00:22Z, no result** (2 lane failures visible before the kill); 2b (full, re-run of 2, same tree) **BUILD FAILED 32m 16s — 383 tests, 372 pass, 10 fail, 1 skip. Portal leg PASSED in 2.418 s; probe 3/3 under full-suite load.**

**The 10 failures in 2b:** 6 Lane 6 (DuplicateCheck ×2, NiaToggleTest OFF-flip, SuggestionEngineTest ×3), PlaylistRefreshTest (60 s timeout), RetryHarnessTest REFRESHING_LINK flow (120 s timeout — was 26/26), SpeedLimiter re-split (known PARTIAL) + presence flip (known FAIL). None is the portal leg. RetryHarnessTest and PlaylistRefreshTest timeouts need one confirming re-run before being called regressions.

**What remains:** the stall stays the top defect before Alpha, carried as a known intermittent — reproduced twice historically, not reproduced here in 6 probe iterations + 2 full-run legs. Next diagnostic step (budget spent): a probe forcing the gate-fix shape (resume transfer hits the one-shot portal, re-parks after the clear) in a FULL suite, plus, if it reproduces, an in-worker capture of `resumeJobs`/`workers`/`databaseHealthy` at the moment the clear fires. Do not guess a fix before that evidence. Side oddity (not the stall): the no-Range GET + second probe before the segment fan-out (identical in stalled and passing runs) is unexplained and worth one look.

Logs: `logs/gate-portal-attempt1/1b/1c/2/2b.log`, `logs/gate-portal-harness-attempt1c-log.json` (49 entries), `logs/gate-portal-harness-attempt2b-log.json` (2210 entries), rsync snapshot file. The temporary probe test was deleted after diagnosis. No production code changed.
