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
