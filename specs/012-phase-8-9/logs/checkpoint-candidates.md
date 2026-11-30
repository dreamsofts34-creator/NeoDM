# Checkpoint candidates (Phase 8.1, T012–T014)

## What was built

`CheckpointCoordinator.kt` (`core-engine/src/main/java/com/dreamsofts/neodm/engine/`)
+ wired into both read loops in `EngineImpl.kt` (one coordinator per download
per `.part` file; `checkpointTuning: CheckpointTuning` constructor param,
default `CheckpointTuning.DEFAULT` = all three candidates on).

The coordinator turns per-segment ticks into one `force()` + one Room
transaction per download tick, carrying every active segment's offset. The
durability order (bytes → force → commit) is unchanged; a failed commit is
treated as not having happened (FR-010). `CancellationException` always
propagates. Stop/return checkpoints flush immediately (`flushNow = true`);
the periodic tick defers to the next interval/bytes-threshold flush (at most
one interval of deferral, inside the SC-002 bound).

Cumulative A/B (FR-807): baseline → (a) → (a)+(b) → (a)+(b)+(c). Each step is
a full 10+10 cost measurement at 1 GiB (T007 method). A candidate is KEPT only
if its step moves the cost down beyond the run-to-run noise (the spread printed
with each cost); otherwise it is REVERTED. The tuning flags
(`CheckpointTuning.batchCommits`, `.coalesceForce`, `.skipNoOps`) make each
step selectable.

## The three candidates

### (a) Batched Room commit (T012, FR-804)

One transaction per checkpoint tick per download, carrying every active
segment's offset — instead of one transaction per segment per tick. Implemented
via the coordinator's `pendingSegments` map + a single
`repository.checkpointSegments(downloadId, checkpoints, now)` per flush
(through the named EngineImpl method `commitCheckpointSegments`, so the sc007
write-audit stack frame keeps a meaningful site name).

### (b) Coalesced fsync (T013, FR-805)

One `force()` per `.part` file per checkpoint tick instead of one per segment
channel (segments share one file). The force still happens before any offset
commit of that tick. Implemented via the coordinator's `coalesceForce` flag:
when on, `force()` is called once per flush (in `flushLocked`, before the
commit); when off, `force()` is called per segment at record time.

### (c) No-op skip (T014, FR-806)

A segment that wrote zero bytes since its last checkpoint performs no `force()`
and no commit on that tick. Implemented via the coordinator's `skipNoOps` flag:
`checkpoint()` returns true immediately (no force, no commit, no flush trigger)
when the offset equals the last committed offset for that segment.

## A/B status — HONEST: NOT MEASURED by this lane

The 1 GiB A/B numbers **cannot** be measured by this lane (no VPS access for
subagents, no local Gradle — the parent runs the gate on the VPS). **No
candidate is claimed kept, and no number is claimed measured.** The candidates
are wired in (all-on by default) and the A/B test
(`CheckpointCostHarnessTest`, "1 GiB A-B — each candidate measured alone,
cumulative, kept only beyond noise") prints the full table when the parent runs
it. The keep-or-revert decision is the gate's, from the measured numbers — the
parent reverts any candidate that does not move the cost down beyond noise
(after the 12:00 build handover if needed; the build is the deliverable, the
verdict follows the measurements).

## Exact VPS commands for the parent (A/B measurement)

Run on the VPS (parent only), from `/root/project-neo`, after rsyncing this
lane's tree:

```sh
# 1. Start the harness with the 1 GiB file (cleartext port 18080).
#    The harness serves deterministic bytes on demand; no 1 GiB disk file.
NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080 \
NEODM_HARNESS_FILE_SIZE=1073741824 \
  ./harness/build/install/harness/bin/harness --file-size 1GiB &
# (or the equivalent start used by the gate scripts; the test reads the
#  size from NEODM_HARNESS_FILE_SIZE / -Dneodm.harness.fileSize)

# 2. Run the cost + A/B suite (both test methods in the class):
./gradlew :core-engine:testDebugUnitTest --tests \
  "com.dreamsofts.neodm.engine.CheckpointCostHarnessTest" \
  -Dorg.gradle.jvmargs="-Xmx2048m" -Djava.net.preferIPv4Stack=true

# 3. Run the microbenchmark + bound re-proof in the same gate:
./gradlew :core-engine:testDebugUnitTest --tests \
  "com.dreamsofts.neodm.engine.CheckpointMicrobenchmark" \
  --tests "com.dreamsofts.neodm.engine.CheckpointBoundHarnessTest" \
  -Dorg.gradle.jvmargs="-Xmx2048m" -Djava.net.preferIPv4Stack=true
```

What to compare (from the test output, `1GiB A/B table` + per-tuning `1GiB cost [...]` lines):
- `baseline` (no candidate) → `(a)` → `(a)+(b)` → `(a)+(b)+(c)`.
- A step is KEPT only if its cost is lower than the previous step by more
  than the run-to-run noise (the enabled-run spread printed with each cost).
- If a step does NOT move the cost down beyond noise: REVERT that candidate
  (flip its `CheckpointTuning` flag to false in the EngineImpl default, or
  remove the wiring) and record the measured non-effect in
  `logs/checkpoint-verdict.md`.
- If the final 1 GiB cost is still >5% after all three: the verdict says so
  plainly and names the next candidate (see `logs/checkpoint-verdict.md`) —
  never claim the bar met on hope.

## Forbidden moves (T015, FR-808) — guard test

`CheckpointCoordinatorTest.kt` (T015 legs) asserts: the checkpoint interval is
unchanged (LOW 3000 / MID 2000 / HIGH 1000 ms), `force()` is still called on
every non-skipped tick, and `synchronous = FULL` is still set (the PRAGMA leg
is in core-data's `DataModuleTest`; the coordinator test records the invariant
and asserts the force side). Lengthening the interval, dropping `force()`,
dropping `synchronous = FULL`, batching commits across downloads, or changing
the bytes → force → commit order are all forbidden and were NOT built.
