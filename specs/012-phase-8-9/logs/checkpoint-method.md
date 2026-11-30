# Checkpoint measurement method (Phase 8.1, T009/T010)

## T009 — 1 GiB methodology (FR-801, FR-802)

Implemented in `CheckpointCostHarnessTest.kt` + `CheckpointMicrobenchmark.kt`
(`core-engine/src/test/java/com/dreamsofts/neodm/engine/`).

- **Harness flag:** `--file-size 1GiB` (equivalently
  `NEODM_HARNESS_FILE_SIZE=1073741824`). The flag parses (`HarnessConfig.parseBytes`,
  `GIB` → 1024³); **no harness code change was needed**. The test assumes the
  1 GiB file (`assumeTrue(server.fileSize() == 1 GiB)`) so it skips — never
  fails — against a differently-sized harness.
- **Warm-up rule:** one untimed warm-up run per tuning (suppressed variant)
  before the timed runs — the first 1 GiB run pays JVM/OkHttp warm-up, which
  would otherwise swamp the comparison.
- **Run count:** 10 enabled + 10 suppressed runs per tuning, interleaved
  (enabled, suppressed, enabled, suppressed, …) so a slow drift affects both
  sides equally.
- **Median rule:** the comparison uses MEDIANS of the 10 runs per side, never
  a single run and never a mean. Sub-second noise (GC, scheduling) would
  otherwise decide it.
- **Cost formula:** cost = (enabledMedian − suppressedMedian) / suppressedMedian.
- **Spread reporting:** every cost is printed with its per-run spread
  (min/max of each variant's 10 runs). A single number without its spread is
  not a measurement.
- **Enabled variant:** checkpoint interval 2000 ms (MID tier), threshold
  4 MiB, `requestedConnections = 8`, `range-ok`. **Suppressed variant:**
  interval `Long.MAX_VALUE`, threshold `Long.MAX_VALUE` (no periodic
  checkpoint at all).
- **Validity assertions (the test's job):** the hash matches
  `server.expectedHash(1)` on every run; the enabled run's checkpoint writes
  stay bounded by the FR-003 cadence (one transaction per download tick, not
  one per segment per tick). The test does NOT assert the 5% bar — the bar is
  SC-8.3's verdict, judged in `logs/checkpoint-verdict.md` from the numbers
  printed here.
- **Microbenchmark (T008, FR-802):** `CheckpointMicrobenchmark.kt` measures
  one tick's `force()` cost and one tick's Room-commit cost separately
  (isolated, repeated 50×, medians, reported separately).
  - `force()` share: REAL SegmentWriter on a REAL temp file, real fsync —
    the honest fsync cost.
  - Room-commit share: `repository.checkpointSegments` carrying all 8
    segments (the batched form). HONEST LIMIT: the engine test kit's
    repository is the in-memory repository, not a real Room/SQLite database
    (the JVM Room bridge lives in core-data's test tree and cannot be reused
    here), so this share is the repository-layer cost, NOT the real SQLite
    commit cost. The real SQLite commit cost is the residual in the 1 GiB
    harness cost (total checkpoint cost − force share). The split's job is to
    say which share dominates — the force() number is the real one, and it is
    the share the coalesced-fsync candidate (b) targets.

## T010 — the 64 MiB sc007 leg (FR-803)

- The 64 MiB sc007 leg (`EngineHarnessTest`, "sc007 checkpointing costs less
  than five percent and writes only on checkpoint triggers") keeps running in
  the same gate, reported with its per-run spread + the noise note (2.3 proof
  §7: FULL costs ~20% at 64 MiB — the bar is missed there, owner-accepted
  baseline). It is **neither silently passed nor dropped**.
- Phase 8.1 change to sc007: its write-audit site set gains
  `"commitCheckpointSegments"` — the coordinator's batched commit reports that
  site (an EngineImpl method reference, so the stack frame keeps the name);
  the old names stay (the direct clip/completion checkpoints still use them).
  Without this, the audit would count 0 checkpoint writes through the
  coordinator path and pass vacuously.
