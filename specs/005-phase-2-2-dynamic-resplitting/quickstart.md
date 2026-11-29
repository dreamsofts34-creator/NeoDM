# Phase 2.2 — Quickstart (validation guide)

**Feature**: `005-phase-2-2-dynamic-resplitting` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Data model**: `data-model.md`
| **Contracts**: `contracts/dynamic-resplitting.md`

Runnable validation guide only — no implementation code. The Implement
team runs these steps; the proof report cites their output. Delta
testing only: run the suites the tasks name, never re-run unchanged
suites.

## Prerequisites

- The sandbox recipe (proven 2026-11-26, `sandbox/STATUS.md`): every JVM
  needs `-Djava.net.preferIPv4Stack=true` (`JAVA_TOOL_OPTIONS` carries
  it); refresh the truststore before every build; stop the host Gradle
  daemon first if the daemon lock blocks.
- Harness file size: use `--file-size 64MiB` for all 2.2 harness runs
  (same as 2.1 — the 10 MiB default can only form 10 segments at the
  1 MiB floor). SC-001 uses 4 connections → 16 MiB segments.
- A real phone (for the open on-device rows only — true process-kill
  mid-split, LOW-tier cap with stealing). No phone is needed for the
  local gate.

## Commands (all local — NEVER push to GitHub, NEVER run CI)

```bash
cd ~/workspace/project-neo

# 0. Truststore + daemon hygiene (every build session)
./sandbox/refresh-truststore.sh
./gradlew --stop

# 1. Build everything 2.2 touches
./sandbox/run-build.sh :core-data:assembleDebug :core-engine:assembleDebug \
  :harness:assemble

# 2. Unit tests — delta only: the suites the tasks name
./sandbox/run-build.sh :core-engine:testDebugUnitTest \
  :core-data:testDebugUnitTest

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
./gradlew :harness:run --args="--host 0.0.0.0 --file-size 64MiB"
```

SC-001 scenario URL (64 MiB file, 4 connections, last segment slow):

```
http://127.0.0.1:18080/slow-range/file.bin?slowStart=50331648&slowRate=4194304
```

(`slowStart` = 48 MiB = the 4th segment's start at 4-way split;
`slowRate` = 4 MiB/s ≈ 1/4 of the ~15 MB/s per-connection localhost
rate measured in 2.1's SC-004. If the Implement stage measures a
materially different fast rate, it adjusts `slowRate` via the query
parameter so the slow connection is genuinely ~1/4 speed, and records
the adjustment in the proof — the rate is a test parameter, not code.)

| Check | How | Expected |
|---|---|---|
| SC-001 slow-connection speedup | Same 64 MiB file + `slow-range` scenario, 4 connections: timed run with re-splitting enabled vs timed baseline with `resplittingEnabled = false` (separate test methods, fresh `EngineTestKit` per run — pooled connections would otherwise be reused, 2.1 T035/T036 precedent). Report both wall-clock times | `timeWithStealing <= 0.70 * timeBaseline`; record the actual ratio, claim no number in advance |
| SC-002 hash, slow scenario | The SC-001 stealing run | SHA-256 matches the source; no range fetched twice (harness request-log `range` values — reuse the `assertNoRangeFetchedTwice` pattern from `ResumeHarnessTest`); progress total never decreases while RUNNING |
| SC-003 randomized simulation | `:core-engine:testDebugUnitTest` (planner split-simulation suite) | Every randomized scenario (sizes, connection counts, slow-worker patterns): after every split the table is contiguous, non-overlapping, covering `[0, total)` exactly once (`validateSplitTable`), zero violations |
| SC-004 cap respected | The SC-001 stealing run + a 32-connection `range-ok` run with stealing enabled | Engine-side peak live-worker count (`peakLiveWorkers`, T022b) never exceeds the per-file cap in either run. The harness `GET /__harness/connections` log is cumulative (each thief opens a new connection), so it must NOT be used for this assertion — read it as a diagnostic only |
| SC-005a split atomicity | Room-level fault test (T006a) + engine fault test (T032) | T006a: fault hook inside the real Room transaction (after victim shorten, before insert) leaves the segment table byte-identical. T032: supervisor throw-handling relaunches the original segment and the download completes with the correct hash. A test double throwing before any write proves only throw-handling, not atomicity — it does not satisfy SC-005a |
| SC-005b pause-after-split resume | `slow-range` run: poll Room until the segment count exceeds the initial 4 (a split recorded), pause, resume | Final hash matches; no range fetched twice; zero bytes re-downloaded after resume (FR-015 bound for a clean stop, measured from the request log) |
| SC-006 no-range unaffected | Download from the no-range scenario with stealing enabled (default) | Completes in STREAM mode, one segment row, hash matches, no split ever attempted (segment count stays 1) |
| US1 steal from finished worker | `slow-range`, 4 connections, 64 MiB file, last segment throttled (`slowStart=50331648`) — unevenness is deterministic here: the three fast segments finish first while the slow segment still has ~12 MiB remaining, so it is the largest remaining segment when a worker frees up. (Do NOT use `range-ok` with 4 equal segments: all workers finish together and no steal is observable.) | Free worker takes the second half of the largest remaining segment (segment count grows past 4); hash matches |
| US3 sub-2 MiB remainder | A download whose largest remaining segment is < 2 MiB when a worker frees up | Free worker stays idle; no undersized segment created; download completes correctly |
| FR-003 odd remainder | Unit test on `splitFirstHalfBytes` with odd inputs | First half = floor(remaining / 2), second half takes the extra byte |
| FR-012 re-split observability | `slow-range` stealing run, collecting `DownloadEvent.Progress` emissions (T015a) | At least one post-split emission reports `segmentCount` > 4 and per-segment ranges including the thief's range — the re-split is visible in progress reporting, not only in the Room table |
| FR-015 checkpoint bound | T031 (pause-resume) + T006a/T032 (failed split) | Bound is constitution VI / architecture §2.4: process-kill zero re-download; power-loss at most one checkpoint interval (1–2 s or a few MB) per active segment. T031 asserts zero re-download after a clean pause-resume; the failed-split path re-downloads at most the clip-to-durable gap. There is no "Phase 2.3 design" bound |
| FR-016 tie-break | Unit test on `pickVictim` with tied remainders | Lowest Room `id` wins, deterministically |
| FR-017 simultaneous frees | Planner simulation multi-completion case (T003) | Two completions processed in sequence: the second steal re-evaluates the largest remaining segment against the post-split table; table still validates after both splits |
| FR-018 stolen half fails | Fault-injection: the thief's connection fails (never-retry class) | Split persists (no merge-back); download fails per the 2.1 per-segment retry taxonomy; the victim's half is unaffected |
| `slow-range` contract | `:harness:test` | Request with Range start == `slowStart` is throttled; any other Range start is not; probe range is not; bad query values fall back to defaults |
| Split tx rules | `:core-data:testDebugUnitTest` (`splitSegmentTx`) | DONE victim → no-op (null); sum rule holds after a split; victim end / new row ranges exact |

## Harness log queries used as evidence

```bash
# Request log (range values prove no byte fetched twice — SC-002/SC-005b)
curl http://127.0.0.1:18080/__harness/log
# Connection log (diagnostic only — cumulative TCP accepts, NOT live
# concurrency; SC-004 is proven engine-side via peakLiveWorkers)
curl http://127.0.0.1:18080/__harness/connections
```

## Open on-device rows (recorded as open, never passed without a phone)

- SC-005 true process kill: `kill -9` mid-download on a download
  that has already re-split, then resume — zero bytes re-downloaded
  beyond the checkpoint bound, hash matches (2.1 T039 pattern).
- LOW-tier cap with stealing: on a LOW device, live workers never
  exceed the tier cap while steals happen.
- 1 GiB benchmark: not re-run in this phase — a delta-testing
  judgment, not a no-change fact: the steal loop replacement plus the
  per-chunk clip check in `streamIntoSegment` ARE hot-path changes,
  but throughput is measured at 64 MiB by SC-001/SC-002, so the 1 GiB
  re-run stays an open row for the final full-plan gate.
