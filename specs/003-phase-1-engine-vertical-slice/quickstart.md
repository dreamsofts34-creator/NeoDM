# Phase 1 — Quickstart (validation guide)

**Feature**: `003-phase-1-engine-vertical-slice` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Data model**: `data-model.md`
| **Contracts**: `contracts/`

This file is the runnable validation guide for Phase 1. It contains
commands and expected outcomes only — no implementation code. The
Implement team runs these steps; the proof report (1.5) cites their
output.

## Prerequisites

- The sandbox recipe (proven 2026-11-26, `sandbox/STATUS.md`): every
  JVM needs `-Djava.net.preferIPv4Stack=true` (`JAVA_TOOL_OPTIONS`
  carries it); refresh the truststore before every build; stop the
  host Gradle daemon first if the daemon lock blocks.
- A real phone on the same LAN as the harness host (for SC-001/SC-002
  and the 1 GiB benchmark). The harness serves the phone over LAN.
- ~2 GiB free on the phone for the 1 GiB benchmark (file + publish copy).

## Commands (all local — NEVER push to GitHub, NEVER run CI)

```bash
cd ~/workspace/project-neo

# 0. Truststore + daemon hygiene (every build session)
./sandbox/refresh-truststore.sh
./gradlew --stop

# 1. Build everything Phase 1 touches (first proof: KSP/Room compiles — research Decision 14)
./sandbox/run-build.sh :core-data:assembleDebug :core-network:assembleDebug \
  :core-engine:assembleDebug :core-runtime:assembleDebug :app:assembleDebug

# 2. Unit tests — delta only: the suites the tasks name
./sandbox/run-build.sh :core-network:testDebugUnitTest :core-engine:testDebugUnitTest \
  :core-data:testDebugUnitTest :core-runtime:testDebugUnitTest

# 3. Architecture boundary test (engine never imports UI; core never imports features)
./sandbox/run-build.sh :app:testDebugUnitTest

# 4. Lint (must be 0 errors; warnings recorded, not hidden)
./sandbox/run-build.sh :app:lintDebug

# 5. Harness (instrument of verification — must be green before engine tests run)
./sandbox/run-build.sh :harness:test
```

## Harness runs (engine tests against the live harness)

Start the harness (from `harness/` — see `harness/README.md` for flags;
default ports: cleartext 18080, TLS 18443, h2-only 18444):

```bash
# default 10 MiB deterministic file, all 21 scenarios
./gradlew :harness:run --args="--host 0.0.0.0"

# 1 GiB benchmark file (no fixture stored; pattern extended, hash precomputed)
./gradlew :harness:run --args="--host 0.0.0.0 --file-size 1GiB"
```

Engine tests point at `http://<lan-ip>:18080/<scenario>/file.bin`
and assert against `GET /__harness/log` (request log: no byte range
fetched twice for SC-003; resume offset for SC-002). Expected
outcomes per scenario are in `research.md` Decision 19.

## Validation scenarios (map to spec SC-001–SC-009)

| # | Check | How | Pass |
|---|---|---|---|
| V1 (SC-005) | Probe matrix | Unit + harness tests: `range-ok`, `no-range`, `head-405`, `weak-etag`, `chunked`, `range-200`, `redirect-chain`, `text/html` trap, traversal `Content-Disposition` | Every probe result matches the spec's expected result |
| V2 (SC-001) | End-to-end on a real phone | Debug trigger → 100 MB+ file from harness → appears in `Download/`, hash matches `DeterministicBytes.sha256` | File visible to Files/gallery; hash match |
| V3 (SC-002) | Kill mid-download | Kill the app mid-download, reopen, let it finish | State from Room; **0 bytes re-downloaded** after process kill; hash matches |
| V4 (SC-003) | Pause → resume unchanged | Harness `range-ok`, pause, resume | Harness log shows no byte range fetched twice; hash matches |
| V5 (SC-004) | Pause → resume after change | Harness `mid-download-change` | Restarts from zero, never splices; hash matches the *new* file |
| V6 (SC-006) | Error taxonomy | Harness `rate-limited-429` (waits ≥ `Retry-After`, capped 300 s), `unavailable-503`, 404 (fails at once, no retry), `truncated-body` (never completes short), stall >20 s (drops + re-queues from offset) | Each fault's decision + recorded reason matches research Decision 7 |
| V7 (SC-008) | Health | `FaultInjector` (debug build): fail `.part` open / DB open | Health screen shows FAILED/DEGRADED + reason; app does not crash; engine descriptor registered; tier reported |
| V8 (SC-007) | Proof report | `specs/003-phase-1-engine-vertical-slice/proof.md` (written by the Implement team at 1.5) | Contains test results, on-device run details, hash matches, 1 GiB benchmark numbers; passes parent review before Phase 2 opens |
| V9 (SC-009) | No unproven claims | Review the proof report line by line | Every "done" cites a test, a harness run, or an on-device check |

## On-device manual checks (no automation substitutes)

1. **Wi-Fi → mobile switch** (harness `wifi-mobile-switch` procedure
   in `harness/SCENARIOS.md`): download halfway → Wi-Fi off → the
   download must **not FAIL** — it surfaces as ERROR → RETRY_WAIT →
   RUNNING and resumes over mobile from the durable offset. Restated
   per spec clarification: Phase 1 has no network callbacks, so **no
   PAUSED state is asserted** — a Wi-Fi drop cannot pause in this
   phase, only retry-from-offset.
2. **Disk-full (true)**: fill the phone's storage, start a download —
   preflight must refuse with a clear out-of-space reason before any
   byte is written (the harness `disk-full` 507 only simulates the
   server side — a server 507 is a never-retry FAILED per FR-031, while
   a local device disk-full pauses with `OUT_OF_SPACE` per FR-018).
3. **1 GiB benchmark**: download the 1 GiB harness file, record
   `.part` → publish copy time + throughput, and (if feasible) the
   direct-MediaStore-FD random-write speed. Numbers go in the proof
   report; they change no behaviour.

## Known gaps (do not paper over)

- `redirect-loop` (>20 hops) has no harness scenario yet — add it
  (research Decision 2) or record the proof as unit-test-only.
- `http2-only` is **not** a Phase 1 download target (download client
  is HTTP/1.1-only by design); `connection-limit` is a Phase 2.6
  target. Neither blocks the Phase 1 gate.
- If no real phone is available, V2/V3/V8's on-device rows stay
  **open** in the proof report — the gate does not pass on emulator
  claims alone.
