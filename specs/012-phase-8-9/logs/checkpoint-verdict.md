# Checkpoint verdict (Phase 8.1, T017/T019)

## Status — PENDING the parent's VPS measurements

The 1 GiB A/B numbers are **not yet measured** (this lane has no VPS access
and no local Gradle; the parent runs the gate on the VPS). This doc records
the verdict structure and what is already decided; the measured numbers and
the keep/revert calls are filled in by the gate run. **Nothing here claims a
candidate kept or the 5% bar met.**

## T017 — 1 GiB verdict (to be filled by the gate)

| Step | Tuning | 1 GiB cost (10-run medians) | Enabled-run spread | Verdict |
|---|---|---|---|---|
| baseline | ALL_OFF | _pending_ | _pending_ | — |
| (a) batched Room commit | batchCommits only | _pending_ | _pending_ | keep / revert |
| (a)+(b) coalesced fsync | + coalesceForce | _pending_ | _pending_ | keep / revert |
| (a)+(b)+(c) no-op skip | + skipNoOps (DEFAULT) | _pending_ | _pending_ | keep / revert |

- **Final 1 GiB cost:** _pending_ (10-run medians, from
  `CheckpointCostHarnessTest`).
- **64 MiB sc007 result:** _pending_ (reported with its per-run spread +
  the noise note, 2.3 proof §7; neither silently passed nor dropped).
- **5% bar (SC-8.3):** _pending_. If the final 1 GiB cost is still >5% after
  all three candidates, the verdict says so plainly and names the next
  candidate — never claim the bar met on hope.

### Next candidate if the bar is still missed after all three

The most likely next candidate is **reducing the number of `force()` calls
further by coalescing across the checkpoint-bytes threshold** — i.e. letting
the bytes-threshold flush cover more segments before forcing (still one force
per tick, but fewer ticks that force when the download is fast). This is a
suggestion for the gate agent, not a built change: it must be A/B-measured
the same way (FR-807) and must not lengthen the interval or drop `force()`
(FR-808 forbids both). If the microbenchmark shows the Room-commit share
dominating instead, the next candidate is a **single shared transaction
across the segment completion saves** (still per-download, never across
downloads — FR-808 forbids cross-download batching).

## T019 — perf-budgets.md NON-change (recorded)

`perf-budgets.md` is **NOT** updated. The checkpoint cost is a gate
measurement, not a shipped budget — there is no checkpoint number that belongs
in the shipped budgets. This non-change is recorded here so a later reader
does not "fix" it by adding a spurious budget row.

## 1 GiB run — DIAGNOSIS (2026-11-30 ~12:49 PKT, read-only agent)

Run finished: BUILD FAILED in 19m 31s, CHECKPOINT_1GIB_EXIT:1. All 6 tests failed.
- CheckpointBoundHarnessTest 3/3: each burned its full 180 s timeout in awaitStatus
  (CheckpointBoundHarnessTest.kt:64 <- runBoundScenario:188) waiting for the RESUMED
  ~1008 MiB to reach COMPLETED. Phase 1 (past 16 MiB, >=2 forces, 120 s budget) DID
  complete — the engine downloads initially; the resumed bulk never finished in ~175 s.
- CheckpointCostHarnessTest 2/2: each burned its full 300 s timeout in awaitStatus
  (CheckpointCostHarnessTest.kt:86 <- runThroughputVariant:147 <- measureCost:169).
  Line 169 is the WARM-UP with checkpoints SUPPRESSED (interval + bytes-threshold both
  Long.MAX_VALUE) — both tests died on the very first 1 GiB download with checkpoints
  effectively OFF. Single most important fact: this is NOT a checkpoint problem.
- CheckpointMicrobenchmark 1/1: failed in 0.08 s on a wrong premise — assertion
  "force() must dominate the tick" (line 115) is false on this VPS disk. Real numbers
  printed: force() median 0.7 us, Room-commit median 1.5 us, tick total 2.1 us,
  force share 31.8%. The numbers are valid; the assertion is wrong.

A/B numbers: DO NOT EXIST (0 hits for "1GiB cost"/"1GiB A/B" in the log). The
1GiB A/B table was never printed. checkpoint-verdict.md table stays PENDING.

Root cause (best-evidenced): the 1 GiB download itself does not complete within the
timeouts on this VPS — a throughput/scale problem in the download path, not the
checkpoint code. Evidence: warm-up (checkpoints OFF) timed out identically; the
checkpoint tick is ~2 us (even 150 ticks is ~300 us, six orders below a 300 s
timeout); the download works at small scale (16 MiB phase 1, 64 MiB gate green,
proxy 9/9 green on this VPS). The test design assumed "a few seconds per 1 GiB
run" (baseline.md T002); in reality a single 1 GiB run needs >300 s (>3.4 MB/s
effective). Leading hypothesis (unproven): CPU contention on the 2-vCPU VPS
(harness generating ~1B deterministic bytes on the fly + test worker
downloading/writing/hashing). Cannot distinguish: (a) very slow, (b) stalled
outright, (c) bytes done but FAILED (e.g. hash mismatch) instead of COMPLETED —
awaitStatus only watches for COMPLETED and the XML system-out is empty.

VERDICT per candidate — ALL UNMEASURED, do not revert, do not flip any
CheckpointTuning flag on this run: (a) batched Room commit UNMEASURED; (b) coalesced
fsync UNMEASURED (the microbenchmark weakens its motivation on this machine —
force() is 0.7 us — but that is not a measurement of the candidate, so it stays
UNMEASURED, not "revert"); (c) no-op skip UNMEASURED. The 5% bar (SC-8.3) is
unjudged. T018/T020 cannot close in the combined-gate proof from this run.

Next step (do NOT just raise the timeout and re-run the 80-run A/B — at 300 s+/run
that is 6+ hours): (1) instrument awaitStatus in both harness tests to log
row.status + downloadedBytes every ~10 s; (2) measure ONE 1 GiB warm-up run with a
generous timeout (1800 s) and read the logged speed + wall time; (3) decide from
that measurement (if it completes in 30–60 s, set A/B timeouts to ~3x and re-run;
if it never completes, profile CPU and fix the throughput bottleneck first).
Separately fix the microbenchmark premise (line 115: replace "force() must dominate"
with an assertion on the measured shares, e.g. report both, assert both > 0).

## Instrumentation DONE (2026-11-30 ~13:57 PKT, parent)

awaitStatus in BOTH CheckpointBoundHarnessTest.kt and CheckpointCostHarnessTest.kt
now logs progress every 10 s to test stdout:
`[awaitStatus] id=.. elapsed=..s status=.. downloaded=.. MiB rate=.. MiB/s`
(rate = bytes gained since the last log line). This is the missing evidence
from the failed run: the next 1 GiB run will show whether bytes flow, at what
speed, and in which phase it stalls — instead of burning a timeout in silence.
Compile check (:core-engine:compileDebugUnitTestKotlin) running locally to
verify the edit; the single 1 GiB warm-up run (1800 s timeout) still waits
for a quiet VPS window (owner testing alpha.2 APK now; a rebuild may be
needed). No CheckpointTuning flag was changed.

Compile check GREEN (2026-11-30 ~14:00 PKT): :core-engine:compileDebugUnitTestKotlin
BUILD SUCCESSFUL in 2m 32s (local). The instrumentation is in the tree.
The single 1 GiB warm-up run (1800 s timeout) waits for a quiet VPS window —
owner is testing the alpha.2 APK now and a rebuild may be needed, and the
run must not share the VPS with a rebuild (2 vCPU / 4 GB).
