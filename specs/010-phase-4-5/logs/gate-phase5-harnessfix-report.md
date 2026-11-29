# Phase 5 harness fix — report

**Task:** make the enc3 slow response non-blocking (proven harness artifact:
`Thread.sleep(3_000)` on a Netty event-loop thread delayed one key fetch
per run by ~3 s and collapsed the pause leg's pause window to
milliseconds). Harness-only change — no production code touched. Verify
with ONE full `:core-engine:testDebugUnitTest` run: pause leg passes, no
key fetch delayed ~3 s (harness log), eight-connections outcome.
**Date:** 2026-11-29 ~03:37–04:20 PKT. **Baseline:** probe report
`logs/gate-phase5-probe-report.md` (attempt 1: 358 tests, 4 failed, 1
skipped; real pause leg PASSED 3.463 s; 30 s first-wait stall NOT
reproduced).

## The fix (exact)

The handler path is synchronous by design (`ScenarioHandler` is a plain
`(ctx, req) -> ServeResult`; `ScenarioEngine.dispatch` is also called
from the raw-Netty h2/tls-both adapters in non-suspend context), so
making handlers suspend would have forced `runBlocking` into the Netty
adapters — the same class of bug. Instead the delay moved into the
already-suspend response-write path (same `delay()` precedent as the
`slow` scenario's per-chunk throttle, `HarnessServer.kt:511`).

1. `harness/.../harness/ServeModel.kt` — new `ServeResult` field,
   appended last with default 0 (all existing constructions unaffected):
   `delayBeforeResponseMs: Long = 0` — "non-blocking delay before any
   response byte is sent. The Ktor adapter suspends with `delay()` — the
   event-loop thread stays free. The raw-Netty adapters (h2-only,
   tls-both) ignore this field; it is only set for responses served on
   the Ktor listeners."
2. `harness/.../harness/HarnessServer.kt` (`executeResult`, top) —
   `if (result.delayBeforeResponseMs > 0) delay(result.delayBeforeResponseMs)`
   before any response byte (headers included). `delay` was already
   imported.
3. `harness/.../harness/scenarios/ManifestScenarios.kt` — the enc3
   branch no longer sleeps: `val slow = req.path.endsWith("/enc3.ts")
   && claimSlowSlot()`; the result carries `.copy(
   delayBeforeResponseMs = if (slow) ENC3_SLOW_MS else 0)` with
   `private const val ENC3_SLOW_MS = 3_000L`. The `claimSlowSlot()` CAS
   is unchanged — one slow slot per manifest fetch, deterministic pause
   window preserved. Observable behavior identical (response 3 s late);
   only the mechanism changed (suspension instead of a blocked thread).

No `Thread.sleep` call remains in `ManifestScenarios.kt` (only comment
mentions). `SignedPlaylistScenarios.kt:120` still has its own
`Thread.sleep(SERVE_DELAY_MS)` — different scenario, out of scope, left
alone.

## Verification

- **Rebuild:** `:harness:installDist` via `sandbox/run-build-probe.sh`
  (isolated copy + Gradle home) — BUILD SUCCESSFUL in 3m 7s
  (`logs/gate-phase5-harnessfix-install.log`). Install copied over
  `~/toolchain-scratch/harness-install/`; verified fresh in the jar:
  `ServeResult.getDelayBeforeResponseMs()` present.
- **Harness:** fresh restart 22:45:10Z, health 200 before the run
  (`logs/gate-phase5-harnessfix-harness.log`).
- **Attempt 1** (rsync snapshot 22:45:28Z; full
  `:core-engine:testDebugUnitTest`, `NEODM_HARNESS_BASE_URL=
  http://127.0.0.1:18080`, `NEODM_HARNESS_FILE_SIZE=67108864`):
  **361 tests, 5 failed, 1 skipped, BUILD FAILED in 25m 12s**
  (`logs/gate-phase5-harnessfix-attempt1.log`). XMLs in
  `~/toolchain-scratch/sandbox-test-probe/core-engine/build/
  test-results/testDebugUnitTest/` (361 = 357 baseline + 4 new Lane 6
  tests). Attempt 2 NOT used: the fix is verified (below) and every
  remaining failure is either carried or lane-side — a re-run would
  prove nothing new about this fix.

## Results — the fix is verified

| Check | Result |
|---|---|
| Pause leg (harness) | **PASS, 3.194 s** (probe attempt 1: 3.463 s) |
| Short-expiry (SC-5.5) | **PASS, 2.294 s** |
| AES completes leg | **PASS, 3.138 s** |
| Eight-connections (watch) | **PASS, 1.853 s** — did NOT reproduce |
| PlaylistStateTest pause leg | PASS, 30.057 s |
| 30 s first-wait stall | Did NOT reproduce (no stall-episode probe needed) |

## Harness-log evidence — no key fetch delayed

Raw log saved at `logs/gate-phase5-harnessfix-harness-attempt1-log.json`
(2130 entries). The two AES legs (timestamps UTC):

**Leg 1 (AES completes, seq 1340–1348):**
- aes128.m3u8 38.196; enc0/1/2 38.201–38.202; key1, key2, key1 all
  38.203 (within 7 ms of the manifest — **served while the enc3 delay
  was pending, 38.201–41.201**); enc3 41.201 (3.0 s later, the planned
  delay); key2 41.203 (enc3's key, 2 ms after enc3's bytes).

**Leg 2 (pause leg, seq 1366–1376):**
- aes128.m3u8 41.727; enc0/1/2 41.735–41.736; key1, key1, key2
  41.736–41.801 (all within 74 ms); enc3 44.734 (3.0 s later); key2
  44.735; enc3 re-fetch 44.738 (resume, full speed — slow slot already
  claimed); key2 44.739.

Decisive point: in the buggy runs the delayed key was always for an
already-served early segment (probe attempt 1: enc2's key2 at +3.01 s).
Here **no key fetch for enc0/enc1/enc2 is delayed** — all six early key
fetches land within 75 ms, including three served *during* the pending
enc3 delay. The only keys after the 3 s mark are enc3's own key2,
1–2 ms after enc3's bytes (normal sequencing: the key is fetched when
enc3 is processed). The pause window stayed ~2.9 s wide in both legs
and the pause leg passed at 3.194 s. Combined with the code proof
(no `Thread.sleep` remains on the request path), the event-loop block
is gone.

## The 5 failures (exact error text)

1. **sc007** — `java.lang.AssertionError: checkpointing must cost < 5%
   (enabled median=..., suppressed median=...)` — owner-accepted
   baseline, carried.
2. **SpeedLimiter re-split (SC-5.1)** — `java.lang.IllegalStateException:
   download went COMPLETED with only 0 overlap samples (bps=[])` —
   known PARTIAL, carried.
3. **SpeedLimiter presence flip (SC-5.4)** — `kotlinx.coroutines.
   TimeoutCancellationException: Timed out waiting for 120000 ms` —
   known FAIL, carried.
4. **NetworkPolicyHarnessTest :: `portal html on the transfer request
   parks and the html is never written`** — `kotlinx.coroutines.
   TimeoutCancellationException: Timed out waiting for 180000 ms` at
   `awaitCompleted` (`NetworkPolicyHarnessTest.kt:378`, after
   `setCaptivePortal(false)`). **Not caused by this fix** (see §Portal
   below). This is the known portal-transfer resume stall manifesting.
5. **NiaToggleTest :: `no superlative intelligence claim appears in
   the source trees`** — `java.lang.AssertionError: Superlative
   intelligence claims found: core-engine/src/test/java/com/dreamsofts/
   neodm/engine/NiaToggleTest.kt contains 'most intelligent';
   ... contains 'world's first'` — **lane-side self-triggering test
   bug**: the test file contains its own banned phrases (its own
   banned-phrase list / comments) and scans itself. My harness files
   contain neither phrase (verified by grep). Lane 6 to fix its test.

1 skip: `real128ConnectionsDownloadMatchesHash` (expected).

## Portal failure — analysis (not this fix)

The test parks on the portal page (`WAITING_NETWORK`, passed), then
`setCaptivePortal(false)` and `awaitCompleted` times out at 180 s.
Harness log for the leg (seq 1192–1200, 22:59:56): probe 206 (1 B),
portal page 200 (149 B), then 7 transfer requests serving real file
bytes (~48 MiB total: 5,234,688 / 8,388,608-byte ranges) within
~200 ms — then **zero further requests for the remaining ~16 MiB**.
That is the Phase 2 follow-up's portal-transfer resume stall
("park works; resume fires; the resumed run makes zero harness
requests and never completes", top defect before Alpha).

Why it is not this fix: the portal test uses `/captive-portal/
file.bin` — the `delayBeforeResponseMs` field is 0 for every one of
its responses (only the enc3 response sets it), and `executeResult`
skips the `delay()` call entirely when the field is 0. The transfer
requests were served immediately (56.58–56.70) with no delay. The
stall is in the engine's resume path.

Why it appeared now (it passed in the probe's attempt 1): a lane
edited the engine between the two runs — `EngineImpl.kt` md5 changed
from the probe baseline (`56567c0e999949fb38f6a492591f2646` at 20:46 UTC
→ `075b845e31f6f099d8c9eaf9a91d688d` now; mtime 22:19 UTC, before my
22:45:28Z rsync). `PlaylistDownloader.kt` and
`PlaylistHarnessTest.kt` are unchanged (hashes match the baseline).
Lane 6 is on Chunk 3 (6.2+6.3, add flow — touches `EngineImpl`).
Whether the lane edit caused the stall or merely exposed the known
intermittent defect needs the portal diagnostic — that is a separate
task, not this fix.

## Files changed (exact)

- `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ServeModel.kt`
  — `ServeResult.delayBeforeResponseMs: Long = 0` (+ KDoc).
- `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessServer.kt`
  — `delay()` at the top of `executeResult`.
- `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ManifestScenarios.kt`
  — enc3 branch uses the delay field; `ENC3_SLOW_MS = 3_000L`;
  `Thread.sleep(3_000)` removed.
- No production code changed. No test file changed (no temporary probe
  was created for this task — the 30 s stall did not reproduce, so
  probe v2 was not needed). No proof/tasks/PHASES/MEMORY edits. No
  GitHub/CI. Harness stopped after the run (health 000).

## What remains

1. **Portal-transfer resume stall** (top defect before Alpha): needs
   its own diagnostic round on the engine resume path — the harness
   evidence above (7 transfer requests, ~48 MiB, then silence) is the
   starting point. Check whether Lane 6's `EngineImpl` edit
   (Chunk 2/3) is implicated.
2. **NiaToggleTest self-trigger**: Lane 6 to exclude the test file
   itself from its own source-tree scan (or move the banned-phrase
   list out of the scanned tree).
3. Carried, unchanged: sc007 (owner-accepted), SpeedLimiter re-split
   (PARTIAL) + presence flip (FAIL), eight-connections timing failure
   (watch — passed this run).

## Logs

- `logs/gate-phase5-harnessfix-install.log` — `:harness:installDist`
  BUILD SUCCESSFUL 3m 7s.
- `logs/gate-phase5-harnessfix-harness.log` — fresh harness start
  (22:45:10Z, health 200).
- `logs/gate-phase5-harnessfix-attempt1.log` — full
  `:core-engine:testDebugUnitTest`, 361 tests, 5 failed, 1 skipped,
  BUILD FAILED in 25m 12s.
- `logs/gate-phase5-harnessfix-harness-attempt1-log.json` — raw
  harness request log (2130 entries; AES legs at sequences
  1340–1348 and 1366–1376; portal leg at 1192–1200).
- This file: `logs/gate-phase5-harnessfix-report.md`.
