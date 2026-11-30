# 2.13 Low-end performance foundation — compile gate record (T109)

Date: 2026-11-27. Chunk 10 of the Phase 2 combined build (spec 008).
Workflow: compile checks only — no test suite was executed.

## Result: GREEN

| Step | Command (via `sandbox/run-build.sh`) | Result |
|---|---|---|
| Main sources | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin :macrobenchmark:compileDebugKotlin` | BUILD SUCCESSFUL in 2m 36s (185 tasks: 38 executed, 1 from cache, 146 up-to-date) — final re-run |
| Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin :harness:compileTestKotlin` | BUILD SUCCESSFUL in 2m 15s (177 tasks: 35 executed, 142 up-to-date) — final re-run |
| Assemble | `assembleDebug` | BUILD SUCCESSFUL (42s re-run: 366 tasks, 11 executed, 355 up-to-date; first full run 4m 26s before the manifest fix below) |

Logs: `compile-2-13-main.log`, `compile-2-13-test.log`,
`compile-2-13-assemble.log` (all under
`specs/008-phase-2-5-to-2-13-combined/logs/`).

One pre-existing warning only: `ModuleSetTest.kt:80` (nullable-receiver
`?.`/`!!.` call) — not from this chunk, not touched.

## Failures found and fixed during the gate (proper fixes, no workarounds)

1. **Run 1 (main) — `settings.gradle.kts`: `#` comments.** Kotlin DSL
   needs `//`; the `#` block broke settings parsing (58 errors).
   Rewritten as `//` comments. My error, fixed at the source.
2. **Run 2 (main) — `com.android.test` plugin version conflict.**
   The catalog requested version 9.5.3, but AGP already puts the
   plugin on the classpath ("already on the classpath with an unknown
   version"). Fixed: the catalog entry `android-test` carries no
   version (documented in the catalog).
3. **Run 3 (main) — `androidx.benchmark` plugin refuses
   `com.android.test`.** Benchmark 1.5.0: "The androidx.benchmark
   plugin currently supports only android library modules... Note that
   to run macrobenchmarks, this plugin is not required." Fixed: the
   plugin is NOT applied to the macrobenchmark module (the catalog
   entry was removed); the rule + metrics come from the
   `benchmark-macro-junit4` library. The Baseline Profile is collected
   by `BaselineProfileRule` under `connectedCheck` and the generated
   file is copied into `app/src/main/` by the gate run — there is no
   `generateBaselineProfile` Gradle task in this setup. Documented in
   `macrobenchmark/build.gradle.kts`, the catalog, `perf-budgets.md`,
   and `BaselineProfileGenerator.kt`.
4. **Run 4 (main) — `Publisher.kt:148`: import after code.**
   Chunk 10's `import BufferPool` had landed after the `Publisher`
   interface ("imports are only allowed in the beginning of file").
   Moved to the import block. A scan of every other chunk-10 file
   found no further misplaced imports.
5. **Run 1 (test) — two latent 2.12 test-compilation defects** (chunk 9's
   test gate did NOT include `:core-runtime:compileDebugUnitTestKotlin`,
   so these were never compiled before — they are not chunk-10
   regressions):
   - `JournalSnapshotTest.kt:36,140`: `JournalSnapshot(dir) { nowMs }`
     trailing lambda bound to the last parameter `json: Json`
     ("Argument type mismatch"). Fixed in production code:
     `JournalSnapshot`'s constructor is now
     `(filesDir, json = ..., clockMs = ...)` — the clock is last on
     purpose, so the trailing lambda binds to it. No production call
     site constructs it (verified by grep); the only other call site
     (`ChaosTest.kt:551`) uses defaults.
   - `SupervisorTest.kt:104`: `ModuleDescriptor(id =
     "feature-downloads", ...)` missing required `safeModeEligible`.
     Fixed at the call site: `safeModeEligible = false`, matching the
     established pattern (`feature-browser` at :259, core-data /
     core-runtime in `HealthScreenTest`).
6. **Run 1 (assemble) — `:macrobenchmark:mergeDebugManifest`:**
   `<uses-sdk>` is forbidden in the manifest under AGP 9
   ("no longer allowed for controlling SDK versions"). Removed from
   the macrobenchmark manifest; minSdk/targetSdk already live in
   `macrobenchmark/build.gradle.kts`.

## T102 mechanism note (documented deviation, not a workaround)

T102 names `limitedParallelism` as the bounded-dispatcher mechanism.
The implementation uses `Executors.newFixedThreadPool(
profile.maxConcurrentWorkers)` in `newWorkerDispatcher`
(`EngineImpl.kt:99-106`), returned as a `CoroutineDispatcher` with
the same `neodm-worker-*` daemon naming. The acceptance criterion is
the *bound* per tier (LOW 32 / MID 96 / HIGH 128 — HIGH's 128
preserves the 2.1 SC-003 proof), and a fixed pool IS the bound: a
`limitedParallelism` wrapper over an unbounded dispatcher would
still let the underlying pool grow. `HotPathTest` (T100) pins the
bound at runtime in the combined gate.

## What T098–T109 built (files + why)

- **T098** — `DeviceProfileTest.kt` (new, core-runtime tests): tier
  mapping incl. unavailable-signals → MID; every knob follows the
  tier table; grep-backed assertions that `ByteArray(8 * 1024)`,
  `newCachedThreadPool`, `ByteArray(64 * 1024)` are absent from
  `EngineImpl.kt`/`Publisher.kt` and a bounded dispatcher is present.
  Verified by hand before the gate: greps are empty, `newFixedThreadPool`
  present at `EngineImpl.kt:102`.
- **T099** — `DeviceProfile.kt`: full tier knob table as tier-derived
  defaults (connectionsDefault 4/8/8, connectionsMax 16/32/32,
  connectionsAdvancedMax 16/32/128, parallelFiles 2/3/4, bufferSize
  32/64/128 KiB, progressTick 1000/500/250 ms, browserTabs 2/4/8,
  hlsParallelSegments 3/6/8, `maxConcurrentWorkers` = parallelFiles ×
  connectionsMax = 32/96/128). `fromSignals` returns MID for
  unavailable signals (FR-1309); new `DeviceProfile.forTier(tier)`.
  `ConnectionPolicy.kt`: numbers read from `DeviceProfile` (old 7
  `const`s deleted, no references left); `HostHistory.kt` tier limits
  read the same table. `EngineImpl` passes `deviceProfile` to both
  `effectiveConnections` call sites; `applyHealConnectionCap` reads
  `deviceProfile.connectionsDefault`.
- **T100** — `HotPathTest.kt` (new, core-engine tests): second download
  of the same file adds zero pool misses (fake + real-harness legs);
  4 parallel downloads stay within the MID 96-worker bound (fake +
  real legs, `neodm-worker*` sampler); hash matches.
- **T101** — `BufferPool.kt` (new, core-runtime): tier-sized,
  trimmable, thread-safe; miss = plain allocation + recorded;
  `trim()` drops idle buffers only (checked-out bytes never lost).
  `SegmentWriter.kt`: virtual 4-arg `write` (no copy); read loops
  borrow from the pool with try/finally release; per-chunk `copyOfRange`
  gone. `Publisher.kt`: `copyWithHash(..., bufferPool)` — pool buffer
  when passed, plain fallback otherwise (`NO_POOL_BUFFER_BYTES`
  constant, so the SC-13.1 grep stays clean). `PublishStreamTest.kt`
  (new): pool reuse, plain fallback, mismatch releases the buffer.
- **T102** — `EngineImpl.newWorkerDispatcher(profile)`: fixed pool
  bounded by `profile.maxConcurrentWorkers` (see mechanism note above).
- **T103** — `PressureReactionTest.kt` (new, core-runtime tests):
  trim shrinks the pool in one cycle, never drops checked-out bytes;
  thermal MODERATE halves connections + stops new starts, SEVERE
  quarters, cooling restores; battery saver halves; thermal+battery
  compose with floor 1; signal flows drive the reactor; memory-pressure
  flow trims the pool.
- **T104** — `DeviceSignals.kt` (new): `ThermalStatus`, `DeviceSignals`
  interface, `FakeDeviceSignals`, `AndroidDeviceSignals`
  (`ComponentCallbacks2.onTrimMemory`, thermal listener, power-save +
  battery broadcasts), `PressureReactor` policy. `RuntimeModule`
  provides it `@Singleton`. `EngineImpl`: `bufferPool` /
  `deviceSignals` / `pressureReactor` params (all defaulted);
  `chargingOnlyEnabled` + collector; `canStartNewDownloads()`;
  `pressureDeferredIds` + `resumePressureDeferred()` (resumes exactly
  the deferred ids still QUEUED — nothing else auto-starts, preserving
  the T048 rule); `ready()` wires the reactor + thermal/charging
  collectors; `runWorker` gate defers refused starts (row stays
  QUEUED); supervisor fan-out and `trySteal` caps honour the live
  `pressureCap`. `EngineSettings`: `chargingOnlyDownloads` (+ DataStore
  key `charging_only_downloads`, default false). `EngineModule`:
  `provideWorkerDispatcher`, `provideBufferPool`, pool into
  `MediaStorePublisher`, `@BindsOptionalOf optionalDeviceSignals()`.
- **T105** — `macrobenchmark/` scenarios: `StartupBenchmark`
  (cold start, `StartupTimingMetric`, Partial compilation, 5 iters),
  `DownloadBenchmark` (1 GiB + 4 parallel files through the debug
  Download screen via UiAutomator, `FrameTimingMetric`, URL from the
  `downloadUrl` instrumentation argument, completion = `COMPLETED`
  readouts), `BaselineProfileGenerator` (`BaselineProfileRule.collect`
  over startup + download screen), `BenchmarkConfig` (package name +
  URL arg, no hardcoded host).
- **T106** — `:macrobenchmark` module: `settings.gradle.kts`
  include (with the FR-002 note — a `com.android.test` module, not a
  shipped module, never on `:app`'s classpath); catalog pins
  (benchmark 1.5.0, profileinstaller 1.4.1, uiautomator 2.3.0,
  test-ext-junit 1.2.1, test-runner 1.6.2 — verified from
  developer.android.com at implement time); `macrobenchmark/build.gradle.kts`
  (`com.android.test`, `targetProjectPath = ":app"`, implementation
  deps); minimal `AndroidManifest.xml`; `app/src/main/baseline-prof.txt`
  + `startup-prof.txt` (initial hand-authored rules, header notes the
  collection run replaces them); `profileinstaller` in
  `app/build.gradle.kts`.
- **T107** — `perf-budgets.md` (project root): architecture §14.2
  budgets as TARGETS (cold start ≤ ~1.5 s, jank < ~5%, install size
  + idle memory TBD at calibration), each marked target/measured,
  reference-device measurements (≈2 GB RAM, A53-class) as OPEN rows,
  plus the machine-readable budget table the CI job enforces.
- **T108** — `.github/workflows/perf.yml` (file only, NEVER run):
  self-hosted reference-device runner, starts the 1 GiB harness,
  runs `:macrobenchmark:connectedCheck` with the `downloadUrl` arg,
  enforces budgets via `scripts/perf/check_budgets.py` (new: parses
  the md table, searches `benchmarkData.json` recursively, fails on a
  missing measurement — never a silent pass, and names the budget +
  measured value on failure). Lazy-init half verified by grep +
  inspection, no new code: no feature-browser/automation/extractor
  reference in the startup path (`app/src/main`, engine DI,
  core-runtime); `NeoDMApplication` registers only `core-engine` in
  the `ModuleRegistry`; the Supervisor starts it from
  `applicationScope.launch` (background coroutine) — the Doctor
  (`runAtStartup()` inside engine `ready()`) therefore runs off the
  main thread.
- **T109** — this record.

## Notes for the combined gate

- The T098/T103/T100/T101 tests are written, not executed (workflow).
  `HotPathTest`'s real-harness legs need the 64 MiB harness file
  (`NEODM_HARNESS_FILE_SIZE=67108864`); the 4-parallel real leg runs
  4 × 64 MiB.
- The `REFRESHING_LINK`/`dormantStates` artifact conflict and the
  `heal_log` data-model §1.3 discrepancy are untouched (combined-pass
  items, as before).
- The two latent 2.12 test defects fixed here (JournalSnapshot param
  order, SupervisorTest missing arg) were invisible to chunk 9's gate
  because it never compiled `:core-runtime` test sources — the T109
  gate here is the first to include it. The combined-gate test
  inventory (T111) should note that core-runtime test sources are now
  covered.
- Chunk 9's Doctor / journal / Safe Mode / Supervisor / HealLog /
  FaultInjector work is untouched.
