# Compile record — 2.7 checksum verification + publish (T039–T045)

Chunk 4 of the Phase 2.5–2.13 combined build. Compile checks only (owner
workflow 2026-11-27): no test suite was executed.

## Gates (sandbox recipe, `sandbox/run-build.sh`)

| Gate | Command | Result |
| --- | --- | --- |
| Main | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin` | **BUILD SUCCESSFUL in 2m 14s**, exit 0 |
| Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :harness:compileTestKotlin` | **BUILD SUCCESSFUL in 1m 36s**, exit 0 |
| Assemble | `assembleDebug` | **BUILD SUCCESSFUL in 57s**, exit 0 |

Logs: `compile-2-7-main.log`, `compile-2-7-test.log`,
`compile-2-7-assemble.log` (this directory).

Note: the quickstart's three commands do not name `:harness`, but 2.7
touches harness main + test code (`Body.Flipped`, the three adapters,
`VerifyScenarios`, `ScenarioRegistry`, `ScenariosDocTest`), so
`:harness:compileKotlin` and `:harness:compileTestKotlin` were added to
gates 1 and 2. No schema JSON was regenerated (no Room change), so the
rsync `--delete` lesson did not apply.

## What was built (T039–T045)

- **T039** — `corrupted-byte` harness scenario (`VerifyScenarios.kt`,
  registered 27th in `ScenarioRegistry`, `EXPECTED_COUNT` 26 → 27,
  `SCENARIOS.md` entry) + `Body.Flipped` + `DeterministicBytes.flippedChunk`
  + the three adapters (`HarnessServer`, `H2OnlyServer`, `TlsBothServer`
  sourceChunk/bodyStart) + fake-harness branch (`flipAt` param on
  `serveRanged`) + `VerifyHarnessTest.kt` (HASH_MISMATCH leg with
  VERIFYING-event, no-publish, no-auto-retry assertions; SIZE_MISMATCH
  leg pinned through the kit's `FakePublisher` — no harness path can
  deliver a short `.part` to publishStep).
- **T040** — audit of the verify wiring: VERIFYING entered, PublishException
  → failRow with reason, pending entry deleted — all as specified. One
  real gap fixed: on publish failure the row kept `publishState =
  PENDING_ENTRY` + `publishedUri` pointing at the deleted entry
  (`failRow` only set status + errorReason); now cleared in `failRow`
  and in `finalizeCancel`. Second gap fixed: the test fake only deleted
  its output file on `PublishException` — now on any exception (the real
  `MediaStorePublisher` already had both catch arms).
- **T041** — `VerifyHarnessTest.kt` MD5/SHA-1 pass/fail legs +
  malformed-hash rejection leg (5 malformed forms).
- **T042** — `DownloadValidation.algorithmFor` / `isValidExpectedHash`
  (32/40/64-char lowercase hex → MD5/SHA-1/SHA-256, single definition
  shared by the enqueue check and the repository write path;
  `EngineImpl`'s private regex removed) + `PublishStream.copyWithHash`
  dual-digest single pass (compares the supplied algorithm's digest,
  always returns SHA-256 as `actualHash`) + `EnqueueRequest` doc update.
- **T043** — `RecoveryTest.kt`: PUBLISHING orphan with intact part
  resolved exactly once (second reconcile deletes nothing more);
  PUBLISHING orphan with damaged part rests cleanly at PAUSED with the
  entry deleted (recovery never fails a resumable download); COMPLETED
  row keeps its `actualHash` through reconcile.
- **T044** — `PublishOrphanResolution` enum (REPUBLISH / DELETE) +
  pure `resolvePublishOrphan(row, partComplete)` decision function in
  `RecoveryReport.kt`, wired into `Recovery.reconcileOne` (moved after
  clamping — the decision needs the trusted `.part` length). Behaviour
  identical in all traced cases: the status gate (VERIFYING/PUBLISHING
  only) lives inside the decision function now.

## Notes for the combined gate

- `VerifyHarnessTest` rate/size assumptions: the corrupted-byte test
  runs on the default 1 MiB fake harness and on the real harness at
  whatever `NEODM_HARNESS_FILE_SIZE` is set (flip at `size / 2` works
  for any size). The no-auto-retry leg slices the log by size (the real
  harness log accumulates across tests).
- The SIZE_MISMATCH leg is a direct-publisher test, not a harness test
  (documented in the test comment).
- The "exactly once" test asserts the second reconcile deletes no
  further entry; it still *reports* the row as republish-ready until
  the engine republishes it (documented in the test comment) — that
  re-report is not a second resolution.
