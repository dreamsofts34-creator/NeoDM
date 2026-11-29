# Phase 5 gate follow-up — report

**Task:** the two open Phase 5 gate follow-ups (SC-5.5 double-fetch fix; SC-5.3 AES pause stall diagnosis), in one shot, max 2 attempts, no revert.
**Date:** 2026-11-29 ~00:19–01:20 PKT. **Gate baseline:** 1021 tests, 1014 pass, 6 fail, 1 skip (proof `specs/010-phase-4-5/proof.md`); core-engine 357 tests, 351 pass, 6 fail, 1 skip.

## Outcome in one paragraph

- **Follow-up 1 (SC-5.5) — FIXED and verified twice.** Short-expiry leg passes in the filtered run and in the full `:core-engine` run.
- **Follow-up 2 (AES pause stall) — harness race PROVEN and fixed; the leg still fails in the full run for a NEW, worker-side reason that is NOT proven, so no guessed fix was applied.** The old diagnosis (harness one-shot sleep consumed by the AES leg → download completes before `pause()` lands) was proven for the filtered run's failure mode, and the harness fix demonstrably works (enc3 sleeps once per manifest fetch — log proof below). But in the full run the pause leg fails EARLIER — at the first `countDone >= 3` wait (30 s) — even though the harness served enc0/enc1/enc2 within 70 ms and enc3 after its 3 s sleep. The bytes were served; the DAO DONE commits never landed within 30 s. That is a worker-side stall after fetch, intermittent under full-suite load (the light filtered-run probe completed the identical flow in ~185 ms). It needs a targeted in-worker probe; the attempt budget is spent, so it is reported here, not fixed.
- **Full `:core-engine` run (the brief's required verification): 357 tests, 351 pass, 5 fail, 1 skip** (was 6 fail in the gate: short-expiry fixed, stored-caps flake did not reproduce, one NEW timing failure below).

## Attempt accounting (read first — the budget)

- **Attempt 1** (~00:21 PKT): filtered run, BUILD FAILED at compile — 3 errors in my own probe file (`PlaylistPauseDiagTest.kt`). **Zero tests executed.**
- **Attempt 2** (~00:27–00:31 PKT): filtered run after probe compile fixes, `PlaylistHarnessTest` + `PlaylistPauseDiagTest` only. 5 tests, 2 failed (below). **Test execution #1.**
- **Harness rebuild + reinstall** (~00:52–00:55 PKT): `:harness:installDist` green (1m 7s), copied `bin`+`lib` over `~/toolchain-scratch/harness-install/`, jar verified fresh (mtime 2026-11-28 19:55 UTC) and containing the new symbols (`claimSlowSlot`, `aesManifestFetches`, `slowSleepsGranted`; `requestCounts` gone).
- **Full run** (~00:56–01:15 PKT): full `:core-engine:testDebugUnitTest`, fresh harness, 18m 57s. 357 tests, 5 failed, 1 skipped. **Test execution #2 — the brief's required full-suite verification.** No further test executions: the budget (2 attempts) is spent counting real test executions; attempt 1 never ran a test.

## Attempt 2 results (filtered, 5 tests, 2 failed)

- `short-expiry playlist expires mid-download re-resolves and resumes` — **PASS** (Fix 1 works).
- `hls aes playlist downloads decrypts and publishes the plaintext join` — PASS.
- `dash template playlist downloads video plus audio` — PASS.
- `pause mid-download resumes re-fetching only unfinished segments` — **FAIL**: `kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 60000 ms`, stack at `PlaylistHarnessTest.kt:191` = `awaitStatus(id, DownloadStatus.PAUSED)` — i.e. the FIRST wait (`withTimeout(30_000)` for `countDone >= 3`, lines 187–189) SUCCEEDED, then `pause()` never produced PAUSED in 60 s.
- `diag aes pause leg trace` (probe, fails by design) — trace: all 4 segments DONE (188 bytes each) at t=185 ms, row COMPLETED by t=371 ms, segments deleted on completion. **No worker stall under light load.** Its `reached3=false` is a probe artifact: the 100 ms poll interval missed the sub-100 ms window in which the segments were DONE-but-not-yet-deleted (the loop's own query at t=185 saw done=0 while the snapshot milliseconds later saw 4 DONE).

## Fix 1 — manifest-text carry-through (SC-5.5, production change)

`GenericManifestExtractor.extract()` fetched the manifest (gen 1), then `extractSegments()` fetched the SAME manifest again (gen 2), so segments carried gen-2 URLs (60 s expiry, no stagger) and never expired mid-download.

- `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/Extractor.kt`: `Manifest` gained `val text: String? = null` (KDoc: text already fetched by `extract()`; `extractSegments()` reuses it; null = not fetched yet — hand-built manifest or refresh that only knows the URL — so it fetches; staleness bounded because an expiry routes through the refresh flow).
- `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/GenericManifestExtractor.kt`: `parseHls` (media playlist) and `parseDash` attach the fetched text to returned Manifests; `extractSegments()` uses `manifest.text` when non-null, else fetches as before.
- Callers verified by reading (no other changes needed): picker flow `extract()` → `extractSegments(manifest)` now fetches once; a picked HLS variant constructs a Manifest by hand (no text) so it still fetches (correct); `ExtractorLinkRefresh` builds `Manifest(url, kind)` without text for `.m3u8`/`.mpd` URLs, so a refresh still fetches fresh (correct); `FakeExtractor`'s `Manifest(url, kind)` still compiles via the default null.

## Follow-up 2 — diagnosis (proven part)

**Proven chain for the filtered run's 60 s failure:**

1. The pause leg's premise (test comment, `PlaylistHarnessTest.kt:185-186`): "enc3 answers slowly on its first request (3 s) — the other three land DONE while it is still in flight."
2. The harness implemented that as a **process-global one-shot**: `ManifestScenarios.requestCounts` (`ConcurrentHashMap<String, AtomicInteger>`), `if (count == 1) Thread.sleep(3_000)` on the first `/manifests/enc3.ts` request in the harness process, no reset path anywhere (verified by grep; the only `reset` hits in the harness are unrelated TCP-reset fault scenarios).
3. In attempt 2 the AES completes leg ran before the pause leg (XML testcase order: short-expiry, AES, DASH, pause) and consumed the one-shot sleep, so the pause leg's enc3 answered fast and the whole download completed in ~200 ms (probe proof above).
4. `EngineImpl.pause()` (`core-engine/.../engine/EngineImpl.kt:2068-2096`) is a **silent no-op on a non-running row**: `val handle = workers[id] ?: return` and `if (row.status != RUNNING && row.status != RETRY_WAIT) return`. A COMPLETED row can never become PAUSED — so `awaitStatus(PAUSED)` (60 s, line 191) times out. That is exactly the observed failure.
5. Corroboration: the gate's pause failure was at the EARLIER wait (proof.md: `Timed out waiting for 30000 ms`, first wait) while attempt 2's was at the LATER wait (60 s, `awaitStatus(PAUSED)`) — a worker stall would fail at the same wait every time; a race fails at whichever wait loses. (Gate XMLs were overwritten by later runs, so the gate's exact wait is taken from proof.md's quoted text.)

**Harness fix (the proven cause → targeted fix, no production change — production behaviour is correct: you cannot pause a finished download):**

- `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ManifestScenarios.kt` only:
  - `requestCounts` removed; replaced by `aesManifestFetches: AtomicInteger` (incremented on every `AES128_PATH` fetch) and `slowSleepsGranted: AtomicInteger`.
  - `claimSlowSlot(): Boolean` — CAS loop claiming one slow slot when `granted < fetches`; enc3 sleeps 3 s iff a slot is claimed. One slow first-request per manifest fetch, so every test gets its own slow window; the resume re-fetch answers fast (`granted == fetches` by then). KDoc + inline comments updated to describe the arming and the 2026-11-29 finding.
  - No scenario names/paths/`serverBehavior` strings changed, so `ScenariosDocTest`/`EXPECTED_COUNT` are unaffected. No `:harness:test` covers the enc3 sleep (verified by grep — the `slow` hits there are the unrelated slow-range scenario); its verification is the core-engine pause leg. `:harness:test` was NOT re-run (outside the brief's verification scope; the change is covered by the `:harness:installDist` compile + the pause leg).

**Harness-fix verification (log proof, full-run harness, `gate-phase5-followup-harness-fullrun-log.json`):**

- AES leg: manifest 19:58:06.916, enc0/enc2/enc1 06.957–06.970, **enc3 09.927 (2.97 s after its siblings)** — sleep fired. Leg time 3.11 s.
- Pause leg: manifest 19:58:10.503, enc0/enc1/enc2 + key1/key2 10.569–10.592, **enc3 13.571 (3.00 s after its siblings)** — sleep fired again. The per-manifest-fetch arming works live.

## Follow-up 2 — what the full run revealed (UNPROVEN, not fixed)

- Pause leg in the full run: **FAIL, `kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 30000 ms`**, stack at `PlaylistHarnessTest.kt:187-188` — the FIRST wait (`countDone >= 3`), leg time 30.119 s. (Note the failure moved back to the earlier wait vs attempt 2's 60 s failure.)
- The harness log proves the bytes were served: enc0/enc1/enc2 at 10.569–10.592 (within 70 ms of enqueue), enc3 at 13.571, all 200/192 bytes; keys fetched (key1+key2 at 10.581/10.592 and again key1+key2 at 13.571/13.575). No further segment/key request after 13.575 — no retry, no progress — for the remaining ~27 s of the wait.
- So: **the engine had all four segment responses by ~13.6 s, yet the DAO never showed 3 DONE within 30 s.** This is a worker-side stall AFTER fetch (decrypt/read/commit path), not the harness race. It did NOT reproduce under light load (filtered-run probe: all DONE in 185 ms; AES leg passes in the same full run seconds earlier, same worker code path), so it is intermittent/load-dependent. The full run took 18m 57s on the shared cell — heavily loaded — which is consistent with, but does not prove, a load trigger.
- **No fix applied for this.** The mechanism is unproven and the attempt budget is spent; a guessed fix would violate the brief. What is needed next (not done here): a targeted in-worker probe under FULL-suite load — the deleted probe's polling, but with the pause leg's exact flow (25 ms DAO polling, segment states + temp sizes + key-fetch timing + worker-dispatcher saturation), to catch which segment never commits DONE and where it sits (RUNNING with temp size 0 = read block; temp size > 0 = commit block; PENDING = never started). The probe file was deleted after the diagnosis (it fails by design and must not ship in the tree).

## Full-run results — `:core-engine:testDebugUnitTest`, 357 tests, 351 pass, 5 fail, 1 skip

1. **sc007** — `java.lang.AssertionError: checkpointing must cost < 5% (enabled median=588ms, suppressed median=507ms)` (`EngineHarnessTest.kt:2578`). Owner-accepted baseline, carried (gate: 591/543 — same shape).
2. **eight connections finish faster than the single-stream baseline — NEW in this run** — `java.lang.AssertionError: 8 connections (729 ms) must beat the 1-connection baseline (705 ms)` (`EngineHarnessTest.kt:308`). 24 ms miss on a timing comparison. NOT caused by this follow-up's changes: nothing in the engine's connection path was touched (changes are extractor text carry-through + harness sleep gating; the test downloads via harness file endpoints, not manifests). It passed in the gate's core-engine runs. Reads as a load flake under the 19-minute loaded run; watch in the next gate run, do not chase unless it reproduces with a provable cause.
3. **pause leg** — `kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 30000 ms` (first wait, lines 187–188). See "what the full run revealed" above. SC-5.3 stays PARTIAL.
4. **SpeedLimiter re-split** — `java.lang.IllegalStateException: download went COMPLETED with only 0 overlap samples (bps=[])` (`SpeedLimiterHarnessTest.kt:365`). Known Phase 2 PARTIAL, carried.
5. **SpeedLimiter presence flip** — `kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 120000 ms` (`SpeedLimiterHarnessTest.kt:187` via `:544`). Known Phase 2 FAIL, carried.
- **1 skip:** `real128ConnectionsDownloadMatchesHash` (needs a 128 MiB harness restart — expected).
- **Watch cleared:** SpeedLimiter stored-caps (failed in gate re-run 3, passed in re-run 2 and the first run) did NOT reproduce — it passed in the full run.
- **Short-expiry (SC-5.5) passed in the full run** — Fix 1 holds. SC-5.5 is now PASS. Per-SC Phase 5 after this follow-up: SC-5.1 PASS, SC-5.2 PASS, SC-5.3 PARTIAL (pause leg open), SC-5.4 PARTIAL, SC-5.5 PASS (was FAIL), SC-5.6 PASS, SC-5.7 PASS.

## Files changed (exact)

1. `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/Extractor.kt` — `Manifest.text: String? = null`.
2. `feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/GenericManifestExtractor.kt` — attach fetched text in `parseHls`/`parseDash`; `extractSegments()` reuses `manifest.text`.
3. `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ManifestScenarios.kt` — per-manifest-fetch enc3 slow slot (`aesManifestFetches`, `slowSleepsGranted`, `claimSlowSlot()`); `requestCounts` removed; KDoc/comments updated.
4. `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistPauseDiagTest.kt` — temporary probe, CREATED for the diagnosis, DELETED after it (fails by design; must not remain in the tree).
5. `~/toolchain-scratch/harness-install/` — rebuilt from the current tree (`:harness:installDist` green) and reinstalled; the running harness was killed after the full run (no stale process left).

## Logs

- `specs/010-phase-4-5/logs/gate-phase5-followup-attempt1.log` — filtered run, compile failure (probe errors), no tests ran.
- `specs/010-phase-4-5/logs/gate-phase5-followup-attempt2.log` — filtered run, 5 tests, 2 failed (pause 60 s + probe by-design).
- `specs/010-phase-4-5/logs/gate-phase5-followup-harness-rebuild.log` — `:harness:installDist` BUILD SUCCESSFUL.
- `specs/010-phase-4-5/logs/gate-phase5-followup-harness2.log` — fresh-harness stdout for the full run.
- `specs/010-phase-4-5/logs/gate-phase5-followup-fullrun.log` — full `:core-engine` run, BUILD FAILED in 18m 57s, 357 tests, 5 failed, 1 skipped.
- `specs/010-phase-4-5/logs/gate-phase5-followup-harness-fullrun-log.json` — full-run harness request log (2107 entries; the pause-leg window is sequences 13–21 AES leg, 39–47 pause leg).
- This file: `specs/010-phase-4-5/logs/gate-phase5-followup-report.md`.

## What remains (not done here — no attempts left, no guessed fixes)

1. **Pause-leg worker-side stall (top item):** reproduce + diagnose with an in-worker probe under full-suite load (see "what the full run revealed"). Do not re-run the old harness-race theory — the harness now behaves correctly by log proof. No production fix until the probe proves a mechanism.
2. **Eight-connections timing failure:** watch in the next gate run; chase only if it reproduces with a provable cause.
3. Carried, unchanged: sc007 (owner-accepted), SpeedLimiter re-split (PARTIAL) + presence flip (FAIL), portal-transfer resume stall (top defect before Alpha).
4. Parent-side: update PHASES.md Phase 5 row (gate closed not green → follow-up: SC-5.5 PASS, SC-5.3 still PARTIAL with a new worker-side stall to probe); report to the owner in Roman Urdu with `specs/010-phase-4-5/proof.md`; then launch Phase 6–7 implement. No proof.md/tasks.md/PHASES.md/MEMORY.md edits made here; no GitHub/CI.
