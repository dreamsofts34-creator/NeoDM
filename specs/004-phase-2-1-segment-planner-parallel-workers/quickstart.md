# Phase 2.1 — Quickstart (validation guide)

**Feature**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Data model**: `data-model.md`
| **Contracts**: `contracts/`

Runnable validation guide only — no implementation code. The Implement
team runs these steps; the proof report cites their output. Delta
testing only: run the suites the tasks name, never re-run unchanged
suites.

## Prerequisites

- The sandbox recipe (proven 2026-11-26, `sandbox/STATUS.md`): every JVM
  needs `-Djava.net.preferIPv4Stack=true` (`JAVA_TOOL_OPTIONS` carries
  it); refresh the truststore before every build; stop the host Gradle
  daemon first if the daemon lock blocks.
- Harness file size matters (research Decision 14): use `--file-size
  64MiB` for all 2.1 harness runs **except the T024a 128-connection run,
  which needs its own 128 MiB harness restart** (see "128 MiB harness
  restart for T024a" below) — the 10 MiB default can only form 10
  segments at the 1 MiB floor, so a "32-connection" run would silently
  run 10 workers. 64 MiB gives 32 × 2 MiB segments. A 64 MiB file caps
  real segments at 64, so no 64 MiB run can ever prove 128 real workers.
- A real phone (for the open on-device rows only — SC-006 reboot, LOW-tier
  cap check). No phone is needed for the local gate.

## Commands (all local — NEVER push to GitHub, NEVER run CI)

```bash
cd ~/workspace/project-neo

# 0. Truststore + daemon hygiene (every build session)
./sandbox/refresh-truststore.sh
./gradlew --stop

# 1. Build everything 2.1 touches
./sandbox/run-build.sh :core-data:assembleDebug :core-network:assembleDebug \
  :core-engine:assembleDebug :core-runtime:assembleDebug :app:assembleDebug \
  :harness:assemble

# 2. Unit tests — delta only: the suites the tasks name
./sandbox/run-build.sh :core-engine:testDebugUnitTest \
  :core-data:testDebugUnitTest :core-network:testDebugUnitTest

# 3. Architecture boundary test (engine never imports UI; core never imports features)
./sandbox/run-build.sh :app:testDebugUnitTest

# 4. Lint (must be 0 errors; warnings recorded, not hidden)
./sandbox/run-build.sh :app:lintDebug

# 5. Harness (instrument of verification — must be green before engine tests run)
./sandbox/run-build.sh :harness:test
```

## Harness runs (engine tests against the live harness)

Start the harness (default ports: cleartext 18080, TLS 18443, h2-only
18444, tls-both 18445 — see `contracts/harness-connection-log.md`):

```bash
./gradlew :harness:run --args="--host 0.0.0.0 --file-size 64MiB"
```

## 128 MiB harness restart for T024a (Repair round 2)

T024a is a **real** 128-connection download vs `tls-both` — it cannot run
on the 64 MiB harness above. Before running it, stop the harness and
restart it with a 128 MiB file, run only the T024a test with the matching
size env var, then restart the harness back at 64 MiB for the remaining
runs:

```bash
# 1. Stop the 64 MiB harness (Ctrl-C), then restart it at 128 MiB
./gradlew :harness:run --args="--host 0.0.0.0 --file-size 128MiB"

# 2. Run ONLY the T024a test against the restarted harness.
#    NEODM_HARNESS_FILE_SIZE is bytes and must match --file-size
#    (128 MiB = 134217728); NEODM_HARNESS_BASE_URL points at the
#    running harness, as for the other engine harness tests.
#    The tls-both URL is derived from NEODM_HARNESS_BASE_URL by the
#    T015 rule: scheme https, port = tlsBothPort from T002
#    (https://127.0.0.1:18445) — no new env var.
NEODM_HARNESS_FILE_SIZE=134217728 NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080 \
  ./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*EngineHarnessTest*128*"

# 3. Restart the harness back at 64 MiB before any other harness run
./gradlew :harness:run --args="--host 0.0.0.0 --file-size 64MiB"
```

Peak worker thread count on this run (T056): sample every 100 ms the
number of live JVM threads whose name starts with `neodm-worker` and
record the maximum sampled count; also record
`ThreadMXBean.getPeakThreadCount()` as a secondary figure.

| Check | How | Expected |
|---|---|---|
| SC-001 planner simulation | `:core-engine:testDebugUnitTest` (planner simulation suite) | Every randomized scenario: segments contiguous, non-overlapping, covering `[0, total)` exactly once, including after random failures/restarts |
| SC-002 hash at 8/16/32 | Engine harness tests, `range-ok`, 64 MiB file, connections 8 → 16 → 32 | SHA-256 matches the source at all three counts |
| SC-003a h2-only | Download at 8 and 16 vs `https://127.0.0.1:18444` (`http2-only`), as separate test methods (fresh kit per download — pooled connections would otherwise be reused) | Handshake fails per worker; `GET /__harness/connections` shows exactly N+1 distinct remote ports on listener `h2` **after the pre-enqueue sequence number** (the +1 is the probe, proven by the `RequestLog` cross-check: exactly one `Range: bytes=0-0` request; counts taken after the terminal state, no timing window); FAILED with a clear TLS reason, no retry loop |
| SC-003b tls-both | Download at 8 and 16 vs `tls-both` (18445), as separate test methods (fresh kit per download) | Every worker negotiates `http/1.1`; exactly N+1 distinct remote ports on listener `tls-both` after the pre-enqueue sequence number (same race-free counting rule as SC-003a); hash matches |
| 128-connection run (T024a) | **Separate 128 MiB harness restart** (see above): stop the 64 MiB harness, restart with `--file-size 128MiB`, run T024a with `NEODM_HARNESS_FILE_SIZE=134217728`, then restart back at 64 MiB. Download a ≥128 MiB file at 128 connections vs `tls-both` | Hash matches; record peak worker thread count for T056 by sampling live `neodm-worker*` threads every 100 ms (max sampled count) |
| SC-004 speedup | Same 64 MiB file + server: 1-connection baseline, then 8 connections | 8-connection wall-clock < 1-connection wall-clock; report the measured ratio, claim no number in advance |
| SC-005 pause→resume | Pause a parallel download mid-flight, resume | No byte range fetched twice (harness request log `range` values); final hash matches |
| SC-006 process kill | Engine restart against the same persisted Room DB + `.part` file mid-download (T039) — the local proof; true OS process kill on a phone stays open | Zero bytes re-downloaded; hash matches. Reboot row: **open, needs a phone** |
| SC-007 no-range fallback | Download from the no-range scenario | Completes in STREAM mode, one segment row, hash matches, no parallel workers started |
| FR-008 sub-2 MiB | Download a < 2 MiB file with range support | STREAM mode, one segment row, hash matches (this is FR-008, not SC-008 — SC-008 is the evidence rule) |
| Tier caps | Unit tests on `ConnectionPolicy` (all tiers × toggle on/off) + debug trigger on a LOW-tier device if available | Effective count never exceeds the tier cap; LOW default 4, LOW advanced cap 16 |
| Toggle persistence | Set the toggle in the debug trigger, restart the app, read it back | Value persists (DataStore file, not memory) |

## Harness log queries used as evidence

```bash
# Request log (range values prove no byte fetched twice — SC-005)
curl http://127.0.0.1:18080/__harness/log
# Connection log (remote ports prove N worker TCP connections + 1 probe — SC-003a/b)
curl http://127.0.0.1:18080/__harness/connections
```

## Open on-device rows (recorded as open, never passed without a phone)

- SC-006 reboot row (power-loss bound: at most one checkpoint interval
  per active segment re-downloaded).
- LOW-tier device cap check (at most 4 default workers on a LOW device).
- 1 GiB benchmark (Phase 1 row, re-run only if the engine hot path
  changed — it did not in 2.1 beyond the worker fan-out).
