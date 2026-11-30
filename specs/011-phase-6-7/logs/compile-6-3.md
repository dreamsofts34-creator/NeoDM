# Chunk 3 — 6.3 duplicate warning — compile gate (T033)

Gate: quickstart.md §1 set (all main + test compiles + `assembleDebug`),
run via the lane-6 isolated script (`sandbox/run-build-lane6.sh`,
private sandbox copy + gradle-home-lane6, daemon 1280m / Kotlin 640m,
`--max-workers=1`). One Gradle build at a time on this cell. The
gate is shared with T027 (6.2) — the same runs prove both stories;
this log records the 6.3 side (the full attempt history is in
`logs/compile-6-2.md`).

## Attempt history (6.3-relevant)

- **Attempt 2** (`logs/chunk3-gate-attempt2.log`, BUILD FAILED 6m 55s):
  `:core-network:compileDebugKotlin` — the `PartialHashFetcher`
  interface lived in `:core-engine` while its implementation lives in
  `:core-network` (forbidden direction). **Fix (all at once):** the
  interface moved to `:core-runtime`
  (`core-runtime/.../runtime/PartialHashFetcher.kt`, `ByteArray?` —
  the raw SHA-256 digest, hex-encoded by `DuplicateCheck`); the
  fetcher + the `DuplicateCheckTest` / `AddDownloadSuggestionTest`
  fakes import it from runtime.
- **Attempt 4** (`logs/chunk3-gate-attempt4.log`, BUILD FAILED 5m 58s):
  `:app:compileDebugKotlin` — `RoomDatabase` not on `:app`'s classpath
  (`provideDuplicateCheck` takes `NeoDMDatabase`). **Fix:**
  `implementation(libs.room.runtime)` in `app/build.gradle.kts`
  (T105 precedent). All 8 library test compiles EXECUTED green in
  this run.
- **Attempt 5** (`logs/chunk3-gate-attempt5.log`, BUILD FAILED 9m 51s):
  `:app:compileDebugKotlin` PASSED. Only failure:
  `:app:compileDebugUnitTestKotlin` on Lane 7B's
  `MuseConnectScreenTest.kt` (2 errors, not Chunk 3 code — see
  compile-6-2.md for the exact lines + the fix 7B needs). The 8
  library test compiles are UP-TO-DATE (executed in attempt 4).
- **Assemble2, solo** (`logs/chunk3-assemble2.log`):
  **BUILD SUCCESSFUL in 2m 31s, 419 actionable tasks, EXIT:0.** APK
  104,312,809 bytes. (The first assemble-only attempt died at
  `:app:packageDebug` when the OOM killer took the daemon under
  three concurrent builds — environmental, not code.)

## Additional fix in the gate (mine, test-only)

Attempt 2 also failed on `:core-data:compileDebugUnitTestKotlin` —
`DataTest.FakeDownloadDao` did not implement the two new DAO methods
(`getByUrl`, `getByNameAndSize`). Fixed in the same round: both
overrides added (throwing, like the other unused members — only the
checkpoint path is real in that fake). A grep confirmed it is the
only `DownloadDao` fake in the tree (`BulkActionsTest` uses the real
DAO).

## Verdict

**6.3 compiles green.** All main compiles green, all test compiles
green except `:app:compileDebugUnitTestKotlin`, which fails ONLY on
Lane 7B's file (left for 7B, per the Chunk 1 precedent — no Chunk 3
code lives in `:app` tests). The combined Phase 6–7 gate re-verifies
the full set. `assembleDebug` BUILD SUCCESSFUL (solo re-run).

## Portal diagnostic 2b fixes (2026-11-29, after the gate)

The probe's 2b full run (383 tests, 10 fail) failed 2 of this
story's tests; both are fixed and verified (see below). The other 2b
failures in the run (PlaylistRefresh + RetryHarness timeouts,
SpeedLimiter ×2) are NOT this story's — untouched.

1. **`emptyFileUsesCheapChecksOnly` — production fix**
   (`DuplicateCheck.checkCheap`): a 0-byte size is not a signal —
   every empty file is 0 bytes, so name+size(0) warned for any
   same-named empty file from anywhere. The name+size leg now
   requires `totalBytes > 0` (only the URL leg applies to empty
   files); the partial stage already returned NotSupported for
   ≤ 0. KDoc updated to match. The test's expectation (different
   URL + 0 bytes → NO_MATCH) is the spec here.
2. **`rangeUnsupportedServerAttemptsNoRangedRequest` — test fix**
   (`DuplicateHarnessTest`): the original row was seeded with the
   SAME URL under test, so the cheap check correctly returned
   SAME_URL (URL leg first) instead of the intended SAME_NAME_SIZE.
   The row is now seeded at a different URL (`range-ok`) with the
   same name+size, so the leg exercises the name+size fallback;
   the partial stage still attempts zero ranged requests
   (NotSupported, log slices equal).

**Verification** (`logs/2b-fix-verify-pure2.log` +
`logs/2b-fix-verify-harness.log`): `DuplicateCheckTest` 12/12
(pure, BUILD SUCCESSFUL 1m 32s) + `DuplicateHarnessTest` 4/4
(real harness, fresh restart, BUILD SUCCESSFUL 1m 33s), 0 skipped
— the harness legs RAN, not `assumeTrue`-skipped. Fresh JUnit XMLs
in `sandbox-test-lane6`.

## What T033 covers

- `DuplicateCheck.kt` (+ `RoomDownloadLookup.kt`) in `:core-engine`,
  `OkHttpPartialHashFetcher.kt` in `:core-network`,
  `PartialHashFetcher.kt` in `:core-runtime`.
- `DownloadDao.getByUrl` / `getByNameAndSize`; `Publisher.copyWithHashes`
  (partial hash in the same single pass) + `PublishResult.partialHash`;
  `DownloadEvent.DuplicateDetected`; `EngineImpl` publish-step
  `hash_index` write + `DuplicateDetected` emit; `EngineModule`
  `hashIndexDao` wiring; `RoomDownloadRepository.delete` prunes
  `hash_index`.
- `AddDownloadViewModel` cheap-check → warning → partial-hash state
  machine (`start` / `confirmDuplicate` / `dismissDuplicate`);
  `AddDownloadSheet` duplicate-warning dialog (G-23 scope line) +
  strings; `AppModule.provideDuplicateCheck`; MainActivity factory
  wiring (`duplicateCheck` injected).
- Tests: `DuplicateCheckTest.kt` (12-case matrix),
  `DuplicateHarnessTest.kt` (real-harness legs incl. the
  `no-range` zero-`Range:` leg and the documented partial-hash
  sampling-window limit), `AddDownloadSuggestionTest.kt` (sheet
  state machine). Written, NOT executed (gate rule — the combined
  Phase 6–7 gate runs them).
