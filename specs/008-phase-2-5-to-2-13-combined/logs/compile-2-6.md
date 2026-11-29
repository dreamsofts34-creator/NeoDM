# Compile record — Phase 2.6 per-host learned limits (T031–T038)

Chunk 3 of the Phase 2.5–2.13 combined build (spec 008). Compile checks
only, per the owner workflow decision 2026-11-27. No test suite was
executed; `HostLimitsHarnessTest` and the T036 schema test run in the
combined Phase 2 verification pass.

## Results (all green)

| Command (quickstart §1) | Result | Log |
|---|---|---|
| 5-module `compileDebugKotlin` (engine, data, network, runtime, app) | BUILD SUCCESSFUL in 2m 10s, exit 0 | `compile-2-6-main.log` |
| 3-module `compileDebugUnitTestKotlin` (engine, data, network) | BUILD SUCCESSFUL in 1m 34s, exit 0 | `compile-2-6-test.log` |
| `assembleDebug` | BUILD SUCCESSFUL in 1m 21s, exit 0 | `compile-2-6-assemble.log` |

## Compile failures fixed on the way (both main-sources, first run)

1. `HostHistory.ceilingLimit()` was a plain `fun` calling the suspend
   `manyConnections()` lambda (suspend since this chunk). Made it
   `private suspend fun` — all three call sites (`startingLimit`,
   `knownLimit`, `recordCompletion`) are suspend; no other callers.
2. `EngineModule` calling `db.hostHistoryDao()` needed Room's
   `RoomDatabase` supertype on core-engine's compile classpath, but
   core-data declares `room-runtime` as `implementation`. Added
   `implementation(libs.room.runtime)` to `core-engine/build.gradle.kts`
   with a comment (no Room API is used elsewhere in core-engine).
   Also forwarded `neodm.harness.connectionLimit` to the test JVMs in
   the same file (same pattern as the existing harness properties) so
   T031 can read the real harness's `--connection-limit`.

## Test-sources failure fixed on the way (second run)

3. `HostLimitsHarnessTest.collectEvents` used `scope.launch` without
   importing `kotlinx.coroutines.launch`. One import added.

## Notes for the combined gate

- T031 adapts to the harness's configured connection limit: fake leg
  uses 4 (constructor param); real leg reads
  `NEODM_HARNESS_CONNECTION_LIMIT` / `neodm.harness.connectionLimit`
  (default 2 — the gate harness runs the default). Evidence count
  asserted is exactly (8 − limit).
- T034's restart leg shares only the DAO across two engine instances
  (new `EngineTestKit` constructor param `hostHistoryDao`).
- T036 is split (note on the task line): schema leg in
  `MigrationTest.kt` (core-data); heal-behavior leg in
  `HostLimitsHarnessTest.kt` (engine level, as writable today); the
  chaos-set leg is added with the 2.12 chaos set.
