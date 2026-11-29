# Phase 2.3 — Quickstart (validation guide)

**Feature**: `006-phase-2-3-crash-safe-recovery` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Data model**: `data-model.md`
| **Contracts**: `contracts/crash-safe-recovery.md` | **Research**: `research.md`

Runnable validation guide only — no implementation code. The Implement
team runs these steps; the proof report cites their output. Delta
testing only: run the suites the tasks name, never re-run unchanged
suites.

## Prerequisites

- The sandbox recipe (proven 2026-11-26, `sandbox/STATUS.md`): every JVM
  needs `-Djava.net.preferIPv4Stack=true` (`JAVA_TOOL_OPTIONS` carries
  it); refresh the truststore before every build; stop the host Gradle
  daemon first if the daemon lock blocks.
- Harness file size: use `--file-size 64MiB` for all 2.3 harness runs
  (same as 2.1/2.2 — the 10 MiB default caps segments at 10 and hides
  multi-segment behaviour). 64 MiB gives 32 × 2 MiB segments at 32
  connections, 8 × 8 MiB at 8 connections.
- A real phone (for the open on-device rows only — literal `kill -9` /
  force-stop / swipe-away, `adb reboot`, true power-cycle). No phone is
  needed for the local gate.

## Commands (all local — NEVER push to GitHub, NEVER run CI)

```bash
cd ~/workspace/project-neo

# 0. Truststore + daemon hygiene (every build session)
./sandbox/refresh-truststore.sh
./gradlew --stop

# 1. Build everything 2.3 touches
./sandbox/run-build.sh :core-data:assembleDebug :core-network:assembleDebug \
  :core-engine:assembleDebug :core-runtime:assembleDebug :app:assembleDebug \
  :harness:assemble

# 2. Unit tests — delta only: the suites the tasks name
./sandbox/run-build.sh :core-engine:testDebugUnitTest \
  :core-data:testDebugUnitTest :core-runtime:testDebugUnitTest

# 3. Architecture boundary test (engine never imports UI; core never imports features)
./sandbox/run-build.sh :app:testDebugUnitTest

# 4. Lint (must be 0 errors; warnings recorded, not hidden)
./sandbox/run-build.sh :app:lintDebug

# 5. Harness (instrument of verification — must be green before engine tests run)
./sandbox/run-build.sh :harness:test
```

## Harness runs (engine tests against the live harness)

Start the harness (default ports: cleartext 18080, TLS 18443, h2-only
18444, tls-both 18445):

```bash
./sandbox/run-build.sh :harness:assemble
# run the harness jar with --file-size=64MiB (see :harness Main usage);
# engine tests in :core-engine start it themselves via EngineTestKit
# where noted — prefer the kit-driven runs below over manual runs.
```

## Verification matrix (SC → test → evidence)

| SC | What proves it | Evidence in proof |
|---|---|---|
| SC-001 kill = 0 bytes re-downloaded | T039-pattern engine restart (pause + rollback to pre-pause snapshot, fresh engine, same repo + `.part`), 8 connections, 64 MiB; assert from `RequestLog` that no range is fetched twice and final hash matches | Request-log range list + hash |
| SC-002 power loss ≤ 1 interval/segment | Simulated power loss (contract §10) on real build: re-requested bytes ≤ min(checkpoint interval × measured per-segment throughput, 4 MiB) + 128 KiB one-buffer slack per active segment (FR-003: interval OR 4 MiB trigger, whichever first; per-segment throughput = that segment's written bytes at kill time ÷ elapsed wall time from enqueue to kill (written, not durable — the durable count trails the live count by the uncheckpointed tail being measured)), hash matches; same test on no-fsync variant must FAIL the bound (SC-008) | Re-requested byte counts per segment, both variants |
| SC-003 `.part` delete / truncate | Delete `.part` before restart → whole file re-fetched, no other download affected, hash matches; truncate to half → only ranges beyond actual length re-fetched, hash matches | Request-log ranges + hash, per download |
| SC-004 disk-full | `disk-full` harness fault mid-download (server-side 507) + ENOSPC write fault via fault hook: durable progress preserved, `OUT_OF_SPACE` reason, resume after space continues from durable offset, hash matches | Durable offsets before/after + hash |
| SC-005 chaos, no loop | Worker kill mid-segment (fault hook), network flap (`dropped-connection` / `reset-connection` — run single-stream, `requestedConnections=1`: the scenarios drop only un-ranged requests, so the drop never fires in parallel mode — with the request log sliced to the test's own entries), publish interrupt (VERIFYING + orphan pending): no data loss, re-download within FR-005 bound, hash matches, `reconcile()` run twice → second run all-`UNCHANGED` | Hash + bound + double-run report |
| SC-006 corrupt DB | Corrupt the Room file (flip header bytes) before start: no crash, no restart loop, no `.part` delete/truncate, no download reported with unprovable progress, clear `DB_CORRUPT` reason; record the measured `quick_check` duration | Startup log + file inventory + measured ms |
| SC-007 checkpoint cost ≤ 5% | Same 64 MiB download, checkpoints enabled vs suppressed (`checkpointIntervalMs = MAX`, `checkpointBytesThreshold = MAX`): wall time within 5%; counting-repo wrapper shows zero writes outside FR-003 triggers | Both wall times + write-count log |
| SC-008 no-fsync fails | Same simulated-power-loss test as SC-002 against `fsyncEnabled = false`: variant claims bytes that are gone or re-downloads beyond the bound, while the real build passes | Variant failure output + real-build pass |

## Open on-device rows (recorded OPEN in the proof, never marked proven)

- Literal `kill -9` / force-stop / swipe-away mid-download, then resume
  (SC-001 qualification).
- `adb reboot` + true power-cycle (SC-002 qualification).
- LOW-tier checkpoint bound on a real LOW device (3 s interval — larger
  in bytes, still bounded; SC-002 edge case).
- 1 GiB benchmark not re-run in this phase (delta-testing judgment:
  throughput is measured at 64 MiB by SC-007; the `synchronous = FULL`
  change is priced there, not at 1 GiB).
