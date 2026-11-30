# Phase 5 pause-stall probe — report

**Task:** diagnose the AES pause stall (`PlaylistHarnessTest` pause leg) with an
in-worker probe under full-suite load; fix ONLY if the diagnosis proves a
cause; max 2 attempts; no guessed fixes.
**Date:** 2026-11-29 ~01:28–03:35 PKT. **Gate baseline:** 1021 tests, 1014 pass,
6 fail, 1 skip (proof `specs/010-phase-4-5/proof.md`); follow-up full run:
357 tests, 351 pass, 5 fail, 1 skip (short-expiry fixed; pause leg failed at
the FIRST wait, 30 s).

## Outcome in one paragraph

- **Attempt 1 (full `:core-engine` run, 358 tests incl. the probe): 351 pass
  (reported as 358 tests, 4 failed, 1 skipped — the count below is from the
  run output: sc007, probe, SpeedLimiter re-split, SpeedLimiter presence
  flip). The real pause leg PASSED (3.463 s). The probe's first wait
  SUCCEEDED (countDone=3 at t=3091 ms) — the first-wait stall did NOT
  reproduce. The probe then failed at `awaitStatus(PAUSED)` (60 s): the row
  went COMPLETED before `pause()` landed — the pause window had collapsed.**
- **Attempt 2 (full run) was killed externally (SIGTERM) at ~6.5 min, before
  the playlist classes ran. It produced no playlist results (sc007 had
  already failed when the kill landed). The XMLs on disk are attempt 1's
  (mtime 21:22 UTC). No third run was made — the 2-attempt budget is spent.**
- **Proven:** (1) the harness key-fetch delay — exactly one key fetch per
  run is delayed ~3 s, ending exactly when enc3's response arrives
  (harness `Thread.sleep(3_000)` blocks a Netty event-loop thread; a key
  request landing on that thread waits out the sleep). (2) The pause-window
  collapse — when the delay hits, 3 DONE land at ~3.1 s, right when enc3's
  response also arrives, so the 4th segment's body is already read and the
  pause window is milliseconds wide. (3) A v1 probe defect — the stack
  filter looked only for `neodm-worker-*` threads, but the engine worker
  runs on `Dispatchers.IO` (`EngineImpl.startWorker`, `:2284`), so the
  attempt-1 captures found zero threads.
- **NOT proven:** the follow-up run's 30 s first-wait stall (countDone < 3
  for the full 30 s although the harness served everything by ~13.6 s). It
  did not reproduce in attempt 1. Leading hypothesis (unproven):
  `Dispatchers.IO` pool exhaustion from leaked blocked threads of earlier
  tests in the suite — see §"What remains". No production fix was applied
  (none is proven); the recommended fix is harness-only (non-blocking
  sleep), specified in §"Recommended next step".

## Attempt accounting

- **Compile checks (not test executions):** probe v1 compiled green
  (`gate-phase5-probe-compile.log`, BUILD FAILED only on the lanes' then-
  broken `FakeEngineSettings` — MCP members missing; the lane fixed it
  mid-check; re-run `gate-phase5-probe-compile2.log` BUILD SUCCESSFUL
  3m 08s). Probe v2 compile was blocked twice by the lanes' in-flight
  `CommandSchema.kt` (12 errors → 2 errors → healed; `compile3/4/5.log`);
  `compile5.log` BUILD SUCCESSFUL 4m 15s. **No probe file error in any
  compile log.**
- **Attempt 1** (~21:00–21:22 UTC, 21m 16s): full `:core-engine:
  testDebugUnitTest`, fresh harness (restart 21:00:31Z, health 200),
  358 tests (357 + probe), **4 failed, 1 skipped**: sc007 (owner-accepted),
  probe (pause race, see below), SpeedLimiter re-split (known PARTIAL),
  SpeedLimiter presence flip (known FAIL). 1 skip:
  `real128ConnectionsDownloadMatchesHash` (expected). The real pause leg
  PASSED (3.463 s). Eight-connections did NOT reproduce.
- **Attempt 2** (~22:17–22:24 UTC): full run, fresh harness (restart
  22:16:38Z; first health check at 8 s returned 000 — JVM still starting
  under Lane 6's concurrent compile — 200 on retry). Killed by SIGTERM
  (exitSignal 15, `failureKind: subprocess.sigterm`, 392 s in) while the
  test task was running — only sc007 had been reported failed when the
  kill landed. No Gradle/test/harness process survived; the harness is
  down (health 000). The killer is unknown from the evidence (no OOM:
  oomKills 0; not a test failure). No playlist result from attempt 2.
- **No further test executions.** The probe test file was DELETED from the
  real tree after the diagnosis (it fails by design in the pause-race case
  and must not ship). `sandbox/run-build-probe.sh` + `gradle-home-probe` +
  `sandbox-test-probe` remain as scratch for a re-run.

## Attempt 1 — the probe trace (the decisive evidence)

Probe XML system-out (attempt 1, v1 probe):

```
PROBE-TRACE download=1 reached3=true elapsed=3091ms
t=0ms done=0 [s0=RUNNING:0 s1=RUNNING:0 s2=RUNNING:188 s3=RUNNING:0] row=RUNNING
t=108ms done=2 [s0=DONE:188 s1=RUNNING:0 s2=DONE:188 s3=RUNNING:0] row=RUNNING
--- stacks t=2066ms workers=0 states={} ---
t=3091ms done=3 [s0=DONE:188 s1=DONE:188 s2=DONE:188 s3=RUNNING:188] row=RUNNING
--- stacks t=3091ms workers=0 states={} ---
PROBE-HARNESS /__harness/log:200:412120; /manifests/aes128.m3u8:200:291;
  /manifests/enc1.ts:200:192; /manifests/enc0.ts:200:192; /manifests/enc2.ts:200:192;
  /manifests/key2.bin:200:16; /manifests/key1.bin:200:16; /manifests/enc3.ts:200:192;
  /manifests/key2.bin:200:16; /manifests/key1.bin:200:16
PROBE-FINAL done=3 [...] row=COMPLETED
```

Failure: `TimeoutCancellationException: Timed out waiting for 60000 ms` at
`awaitStatus(PAUSED)` (`PlaylistPauseProbeTest.kt:175`, v1) — the row was
already COMPLETED before `pause()` was called (PROBE-FINAL, printed before
`pause()`, already shows COMPLETED).

What the trace proves:

1. **First wait SUCCEEDS under full-suite load.** countDone=3 at t=3091 ms.
   s0/s2 DONE by 108 ms; s1 DONE only at ~3091 ms — its key fetch was the
   delayed one (second key1 in the harness slice comes after enc3).
2. **The pause window collapses.** At t=3091 ms, when the 3rd DONE lands,
   s3's temp is ALREADY 188 bytes — its body is fully read; only the DONE
   commit + join + publish remain. The download completes within
   milliseconds of the 3rd DONE. The v1 probe then delayed `pause()` further
   with its own post-loop stack capture + prints (the capture ran before
   `pause()`), so the row was COMPLETED before `pause()` executed and
   `pause()` — correctly — no-op'd on a COMPLETED row
   (`EngineImpl.pause()`: `workers[id] ?: return`, non-RUNNING returns).
   The v1 probe's own instrumentation widened the loss; the real leg calls
   `pause()` immediately after its wait loop and has no such delay.
3. **The stack captures are EMPTY (v1 defect).** `workers=0` at both
   captures: the filter matched `neodm-worker-*` threads, but the engine
   worker runs on `Dispatchers.IO` (`EngineImpl.kt:228` `ioDispatcher =
   Dispatchers.IO`; `:2284` `scope.launch(ioDispatcher) { runWorker(...) }`).
   The playlist asyncs run on `DefaultDispatcher-worker-*` threads. v2 fixed
   the filter (IO pool + `neodm-worker-*` + engine-frame catch-all) and moved
   all captures/prints to AFTER the pause, capturing stacks only during a
   stall episode (no state change > 2 s) — but v2 never ran (attempt 2 was
   killed before the playlist classes).

## The harness key-fetch delay (PROVEN)

Three AES legs in attempt 1's harness log
(`gate-phase5-probe-harness-attempt1-log.json`, 2131 entries):

| Leg | Manifest | Keys before enc3 | enc3 | Keys after enc3 | Outcome |
|---|---|---|---|---|---|
| AES completes | 21:11:41.990 | key1 42.007, key1 42.007 | 45.004 | key2 45.006, key2 45.007 | PASS 3.232 s |
| Real pause leg | 21:11:46.213 | key1 46.221, key2 46.223, key1 46.223 | 49.223 (+ re-fetch 49.228) | key2 49.224, key2 49.229 | PASS 3.463 s |
| Probe | 21:11:49.617 | key2 49.628, key1 49.693 | 52.623 | key2 52.625, key1 52.692 | pause race lost |

- The delayed key fetch is always exactly ~3 s (the sleep duration) and
  always ends within ~70 ms of enc3's response. Which segment is hit is
  random per run (AES leg: enc2's key2; probe: s1's key1; real pause leg:
  none — all keys immediate, so 3 DONE landed at ~46.3 s and the pause had
  a ~2.9 s window).
- Mechanism: `ManifestScenarios.handle()` does `Thread.sleep(3_000)` inline
  in the enc3 request handler (`ManifestScenarios.kt:121-122`). Ktor/Netty
  runs handlers on event-loop threads; the sleep blocks one event-loop
  thread for 3 s, and a key request assigned to that thread waits out the
  sleep. (The harness log timestamp is the response-completion time —
  `H2OnlyServer`/`HarnessServer` log after the response is written — so a
  delayed log entry is a delayed serve, not just a delayed log line.)
- This is a HARNESS artifact, not an engine bug: the engine issues the key
  fetch promptly; the harness doesn't answer for 3 s. But it collapses the
  pause window, which is what makes the leg flaky: with no delay the window
  is ~2.9 s; with the delay it is milliseconds.
- Cross-check: the same pattern appears in the follow-up run's log (AES leg:
  both key2 fetches at +2.97 s; pause leg: one key1 at +3.07 s).

## The follow-up run's 30 s first-wait stall (NOT proven, NOT reproduced)

The follow-up full run's pause leg failed at the FIRST wait
(`withTimeout(30_000)`, `countDone >= 3`, leg time 30.119 s) although the
harness served enc0/1/2 within 70 ms of enqueue, enc3 at +3.0 s, and the
keys (one key1 at +3.07 s). Under the key-delay mechanism alone, countDone
should have reached 3 by ~13.6 s — so that run had an ADDITIONAL stall
after the key fetches (all four segments' DONE commits frozen for ~27 s,
with no retries/progress in the harness log). Attempt 1 did NOT reproduce
it: the probe's first wait succeeded at 3.091 s and the real leg passed at
3.463 s.

Leading hypothesis (UNPROVEN — no thread dump from that run exists): the
engine worker runs on the process-shared `Dispatchers.IO` pool (default 64
threads), shared by every engine test in the suite JVM. If an earlier test
leaked blocked IO threads (e.g., a worker parked in a socket read with no
read timeout), the pool could be exhausted when the pause leg runs, and the
segment asyncs — already past `openSegment`, parked in `fetchKey`/read/
commit — would never be scheduled. For: the stall froze ALL FOUR asyncs
simultaneously after their responses arrived; the test thread itself stayed
alive (the 30 s timeout fired on wall time). Against: no dump exists; the
stall is intermittent (1 reproduction in 2 full runs); the same tests ran
before the leg in attempt 1 without stalling it.

## What was NOT changed

- No production code was changed. No test file was changed except the
  temporary probe (created, then deleted). No proof/tasks/PHASES/MEMORY
  edits. No GitHub/CI. The harness install was NOT rebuilt (the
  claimSlowSlot build from the follow-up is current). The harness was
  stopped after attempt 2's kill (health 000).

## Recommended next step (not done — budget spent)

1. **Harness-only fix (proven cause, test infrastructure — no production
   change):** make the enc3 slow response non-blocking — schedule the 3 s
   delay on a timer/executor and return the response from the scheduled
   task instead of `Thread.sleep(3_000)` on the event-loop thread
   (`ManifestScenarios.kt:121-122`). Then key fetches are never delayed,
   the three fast segments commit DONE at ~100–200 ms, and the pause
   window stays ~2.9 s wide in every run. Verify with a full
   `:core-engine` run (the pause leg + probe v2, whose file was deleted —
   recreate it from this report's v2 description, or re-run the leg alone
   in the full suite; the v2 probe's stall-episode stack capture is the
   instrument for the 30 s stall if it reproduces).
2. **If the 30 s first-wait stall reproduces:** the v2 probe's
   stall-episode captures (IO-pool threads by state + engine-frame stacks)
   will show whether the IO pool is exhausted and where the workers sit.
   Do not apply a production fix until that probe proves a mechanism.
3. Carried, unchanged: sc007 (owner-accepted), SpeedLimiter re-split
   (PARTIAL) + presence flip (FAIL), portal-transfer resume stall (top
   defect before Alpha), eight-connections timing failure (watch).

## Logs

- `logs/gate-phase5-probe-compile.log` — v1 compile check (lane's
  FakeEngineSettings failure, then green on re-run in `compile2.log`).
- `logs/gate-phase5-probe-compile3/4/5.log` — v2 compile checks (lane's
  CommandSchema.kt 12 → 2 errors → green).
- `logs/gate-phase5-probe-harness.log`, `harness2.log`, `harness3.log` —
  harness starts (attempt 1 / attempt 1 fresh / attempt 2 fresh).
- `logs/gate-phase5-probe-attempt1.log` — full run, 358 tests, 4 failed,
  1 skipped, BUILD FAILED in 21m 16s.
- `logs/gate-phase5-probe-attempt2.log` — full run, KILLED by SIGTERM at
  ~6.5 min (only sc007 reported failed before the kill).
- `logs/gate-phase5-probe-harness-attempt1-log.json` — attempt-1 harness
  request log (2131 entries; AES legs at sequences 1323–1331, 1349–1359,
  1362–1370).
- `logs/gate-phase5-probe-baseline-hashes.txt` — key-file md5 baseline
  (20:46 UTC); EngineImpl/PlaylistDownloader/PlaylistHarnessTest hashes
  were unchanged at every later check (no lane edits to the playlist path
  during the probe).
- `sandbox/run-build-probe.sh` — isolated build script (own sandbox copy +
  private Gradle home, caps 1280m/640m, `--max-workers=1`).
- This file: `logs/gate-phase5-probe-report.md`.
