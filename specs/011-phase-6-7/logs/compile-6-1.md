# Chunk 1 compile gate — Foundational (spec 011 T009–T016)

Lane 6, 2026-11-29. Isolated build `sandbox/run-build-lane6.sh`
(private copy `sandbox-test-lane6`, private Gradle home
`gradle-home-lane6` seeded from `lane-b-gradle-home`; daemon caps
1280m / Kotlin daemon 640m, `--max-workers=1`).

## Main compile — BUILD SUCCESSFUL

- Command: `./sandbox/run-build-lane6.sh
  :core-engine:compileDebugKotlin :core-data:compileDebugKotlin
  :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin
  :automation:compileDebugKotlin :app:compileDebugKotlin`
- Log: `specs/011-phase-6-7/logs/chunk1-main.log`
- Result: **BUILD SUCCESSFUL in 23m 26s, 115 actionable tasks:
  89 executed, 26 from cache.** Configuration cache stored.
- One warning, pre-existing, not mine:
  `DownloadNotifications.kt:243` FlowPreview (`debounce` on a preview
  API). No errors.

## 5.json — generated, verified, committed

- `core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/5.json`
  copied from the sandbox copy immediately after the build.
- Version 4 → 5; identity hash
  `aa57c105b886ca62a271a8e0041570b3`.
- Exactly three new tables: `audit_log`, `hash_index`,
  `paired_devices`. **No existing table changed** (createSql + fields
  identical to 4.json for all 11 old tables).
- The three `MIGRATION_4_5` statements, concatenated, match Room's
  fresh-create `createSql` **exactly** (verified programmatically;
  the first check's "audit_log mismatch" was the checker's own
  2000-char slice running into the next function — the SQL itself is
  identical).

## Test compile + assemble — attempts 2–4 (the gate is compile-only)

- Command (attempts 2–3): full quickstart §1 test-compile set **as
  `testDebugUnitTest` tasks** + `assembleDebug` — WRONG task choice:
  those tasks EXECUTE the tests. The lane rule is compile-only per
  chunk; test execution belongs to the combined Phase 6–7 gate.
- Attempt 2: **BUILD FAILED in 5m 22s** — `:core-data:compileDebugUnitTestKotlin`
  failed on the T014 test I had just inserted: my python seed
  generator emitted Kotlin string literals with a missing closing
  quote before the `+` (separator was ` +` + newline + `"` instead of
  `" +` + newline + `"`). Root cause: generator bug, not a product
  defect. Fixed by regenerating the seed with the correct separator
  and re-inserting; all 16 seed constants were then verified
  programmatically to concatenate to the exact v4 SQL from 4.json
  (11 tables + 5 indices), and the FTS trigger statements were
  verified (one typo I introduced while re-typing the draft —
  `AFTER INSERT INTO` instead of `AFTER INSERT ON ... BEGIN INSERT
  INTO` — was caught and fixed before the re-run).
- Attempt 3 (same, wrong, task set): **BUILD FAILED in 2m 47s** —
  `:core-data:testDebugUnitTest` failed at execution: the 6 OLD
  MigrationTest tests threw `IllegalStateException: A migration from
  1/2/3 to 5 was required but not found` — their `.addMigrations(...)`
  lists stopped at `MIGRATION_3_4`. Fix (all at once): added
  `MIGRATION_4_5` to all 6 lists, renamed the 4 "opens as v4" tests
  to v5, bumped their 3 `user_version` assertions 4 → 5, updated the
  file KDoc (v4 → v5, chain 1→2→3→4→5). Untouched on purpose:
  `MIGRATION_3_4.endVersion` assert, `maxConcurrent == 4` assert,
  `MIGRATION_4_5.startVersion` assert. **My 2 new T014 tests PASSED
  in this run** (not in the failure list). Then the same run ended
  with a native **SIGSEGV in SQLite JNI
  (`sqlite3SrcListShiftJoinType`, exit 134)** — the test JVM died
  AFTER all results were written: the attempt-3 XMLs show **60/60
  green, 1 skip** (MigrationTest 11/11). Same flake class as the
  Phase 5 gate's core-data SIGSEGV; a test-executor shutdown crash,
  not a compile or test failure. The combined gate should watch for
  it; it does not block the compile gate.
- Attempt 4 (compile-only tasks, correct set): **BUILD FAILED in
  3m 54s** — `:automation:compileDebugUnitTestKotlin` failed with
  unresolved `CommandSchema` / `McpTool` / `AutomationGate` /
  `CommandValidationException` / `json` in `DownloadCommandsTest.kt`.
  **Root cause: an rsync race, not a code defect.** Lane 7A was
  writing its Chunk 5 (7.1) files into the shared tree at the same
  time (test edit 21:25:22 UTC, main files 21:28:24–21:28:59 UTC);
  my script's rsync ran in the 3-minute window between the test
  edit and the main files, so the sandbox copy had the test but not
  `CommandSchema.kt` / `AutomationGate.kt` / the serialization
  dependency in `automation/build.gradle.kts`.
- 7A's own builds then proved the race theory and fixed its own
  code in three attempts (all in `logs/compile-7-1*.log`):
  attempt 1 failed on `SerialDescriptor` unresolved; attempt 2
  (after 7A's fix) failed on `isOptional` + a `String` vs
  `JsonElement` mismatch at `CommandSchema.kt:175`; attempt 3 got
  through `:automation:compileDebugKotlin` + `assembleDebug` and
  failed only on 3 `put(...)` type errors in its test file
  (`DownloadCommandsTest.kt:295/303/304`). **7A's main code is
  green; only its test file is still red.** 7A attempt 4 is running
  now (started 22:03 UTC).
- The probe agent's file also broke the gate: attempt 5 (reduced
  set, still excluding `:automation`) failed on
  `:core-engine:compileDebugUnitTestKotlin` —
  `PlaylistPauseProbeTest.kt:262` called `.groupingBy` on a `Map`
  (no such extension; `groupingBy` is `Iterable`-only). One-line
  fix by Lane 6, intent-preserving:
  `ioWorkers.groupingBy { it.key.state }` →
  `ioWorkers.keys.groupingBy { it.state }`. The probe agent's own
  compile had failed on the same error; no concurrent writer
  (file untouched since 21:29 UTC). Recorded for the probe agent.

## Test compile + assemble — GREEN (reduced set, attempt 6)

- Command: compile-only tasks for every module **except**
  `:automation` + `assembleDebug` (see the `:automation` note
  below for why it is excluded).
- Log: `specs/011-phase-6-7/logs/chunk1-testcompile.log`
- Result: **BUILD SUCCESSFUL in 11m 38s, 410 actionable tasks:
  260 executed, 30 from cache, 120 up-to-date. EXIT:0.**
- This proves: all 9 other modules' test sources compile
  (including `:core-engine` with the probe fix + the
  `FakeEngineSettings` 6-key update, and `:core-data` with the
  T014 test + the 6 old-test v5 updates) and `assembleDebug`
  builds. `:core-data` test EXECUTION was also proven green in
  attempt 3's XMLs (60/60, MigrationTest 11/11 — the 2 new T014
  tests pass).
- **`:automation:compileDebugUnitTestKotlin` — PENDING, not Lane 6
  code.** Its main sources compile (proven by 7A attempt 3, which
  reached `:app` dexing); its test sources fail only on 7A's 3
  `put(...)` lines. Chunk 1 ticks T001/T003–T016 on the strength
  of the above (no Chunk 1 code lives in `:automation`); the
  `:automation` test compile is re-verified by the Chunk 2 gate
  (`compile-6-0.md` runs the full set, including it) once 7A
  attempt 4 lands green.
