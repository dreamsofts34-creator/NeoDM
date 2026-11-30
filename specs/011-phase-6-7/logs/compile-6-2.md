# Chunk 3 — 6.2 smart name/folder suggestion — compile gate (T027)

Gate: quickstart.md §1 set (all main + test compiles + `assembleDebug`),
run via the lane-6 isolated script (`sandbox/run-build-lane6.sh`,
private sandbox copy + gradle-home-lane6, daemon 1280m / Kotlin 640m,
`--max-workers=1`). One Gradle build at a time on this cell; every
attempt below was solo except where noted.

## Attempt history

- **Attempt 1 — TDD fail-first** (`logs/chunk3-tests-fail-first.log`,
  EXIT:1, intended): all errors are `Unresolved reference` for
  `SuggestionEngine` / `DuplicateCheck` / `DownloadLookup` /
  `PartialHashFetcher` / `DuplicateVerdict` / `niaEnabled` /
  `duplicateCheck` — the types did not exist yet. No other errors.
- **Attempt 2** (`logs/chunk3-gate-attempt2.log`, BUILD FAILED 6m 55s):
  `:core-network:compileDebugKotlin` — `OkHttpPartialHashFetcher.kt`
  imports `com.dreamsofts.neodm.engine.PartialHashFetcher`, which
  `:core-network` cannot see (`:core-network` → `:core-engine` is a
  forbidden direction; the same class of violation 7A hit in its
  attempt 3). **Fix (all at once):** the interface moved to
  `:core-runtime` (`core-runtime/.../runtime/PartialHashFetcher.kt`,
  contract `ByteArray?` — the raw SHA-256 digest, hex-encoded by the
  caller — matching the real `DuplicateCheck` code, not the summary's
  `String?` reconstruction); `DuplicateCheck.kt` lost its local
  definition; the fetcher + both test fakes import it from runtime.
  Also fixed in the same round: `SuggestionEngine`'s
  `CategoryResolver` import (`:feature-downloads` — same violation in
  the other direction); the extension→category rule is now mirrored
  inside the engine (`resolveByExtension`, KDoc notes the mirror, the
  T022 test pins it against the seeded list).
- **Attempt 3** (`logs/chunk3-gate-attempt3.log`, killed by me at the
  build-logic stage): started while 7A attempt 4 + the portal probe
  were already running (three concurrent builds, 662 MB available) —
  killed under the one-build-at-a-time rule before any compile ran.
- **Attempt 4** (`logs/chunk3-gate-attempt4.log`, BUILD FAILED 5m 58s):
  `:app:compileDebugKotlin` — `Cannot access 'androidx.room.RoomDatabase'`
  at `AppModule.kt:241` (`provideDuplicateCheck` takes
  `NeoDMDatabase`). **Fix:** `implementation(libs.room.runtime)` added
  to `app/build.gradle.kts` — core-data declares room-runtime as
  `implementation`, so it is not inherited (the exact T105 OkHttp
  precedent in the same file, and the `:core-engine` precedent).
  All 8 library test compiles EXECUTED green in this run (no status
  suffix in the log); only `:app` main failed.
- **Attempt 5** (`logs/chunk3-gate-attempt5.log`, BUILD FAILED 9m 51s):
  `:app:compileDebugKotlin` PASSED (the Room fix). The only failure is
  `:app:compileDebugUnitTestKotlin` — `MuseConnectScreenTest.kt`
  (Lane 7B's T063 test, NOT Chunk 3 code): line 82, a non-inner
  `Harness` class uses the outer test's `composeRule` as receiver;
  line 146, `pairedDevices()` (suspend) is called inside
  `waitUntil`'s non-suspend predicate. The 8 library test compiles
  are UP-TO-DATE (proven executed in attempt 4). This build ran
  concurrently with 7A attempt 5 for its first minutes (7A started
  00:11 UTC, one minute after mine); both survived — no SIGTERM.
- **Assemble-only** (`logs/chunk3-assemble.log`): reached
  `:app:packageDebug`, then the Gradle daemon disappeared — the OOM
  killer took it (session `oomKills:1`) while 7B's build + the probe's
  full `:core-engine` suite were also live. Not a code error.
- **Assemble2, solo** (`logs/chunk3-assemble2.log`):
  **BUILD SUCCESSFUL in 2m 31s, 419 actionable tasks: 142 executed,
  15 from cache, 262 up-to-date, EXIT:0.** APK
  `app/build/outputs/apk/debug/app-debug.apk`, 104,312,809 bytes
  (fresh, Nov 29 01:08 UTC). The watcher waited for the cell to go
  quiet (probe suite + 7B + 7A attempt 8 all finished first).

## Verdict

**6.2 compiles green.** All main compiles green, all test compiles
green except `:app:compileDebugUnitTestKotlin`, which fails ONLY on
Lane 7B's `MuseConnectScreenTest.kt` (2 errors, file last edited
23:15 UTC, 7B owns it — the fix is `inner class Harness` + a
`runBlocking` wrap in the `waitUntil` predicate; left for 7B, per the
Chunk 1 precedent — no Chunk 3 code lives in `:app` tests). The
combined Phase 6–7 gate re-verifies the full set. `assembleDebug`
BUILD SUCCESSFUL (solo re-run).

## Portal diagnostic 2b fixes (2026-11-29, after the gate)

The probe's 2b full run (383 tests, 10 fail) failed 3 of this
story's tests; all three are fixed and verified (see below).

1. **`urlSegment` single-segment bug** (`SuggestionEngine.kt`):
   `path.trim('/').substringAfterLast('/', "")` returns `""` when the
   path is a single segment — `substringAfterLast` yields the
   missing-delimiter value when no `/` remains — so every
   single-segment URL (`/Show.S01E02…mkv`, `/get`, …) fell through
   to the host fallback (`dl example.net`). One-line fix: drop the
   missing-delimiter value (`substringAfterLast('/')` returns the
   string itself when absent). This was the root cause of the set's
   41/56 pass rate and both unit-leg failures.
2. **Host-before-title order** (`deriveName`): the host fallback ran
   before the page title, so `https://example.com/` + title
   "Some Page" returned the host. The host is now the LAST resort
   (after the title) — the set row `https://example.com/` with no
   title still expects the host name, so the reorder is safe for
   the set.
3. **NiaToggleTest self-scan** — verified, NO change: the exclusion
   (`if (file.name == "NiaToggleTest.kt") return@forEach`) is in the
   tree and the leg PASSED in the 2b run (it scans itself only via
   the `"world's first " + "most intelligent"` arm's literal).

**Verification** (`logs/2b-fix-verify-pure2.log`): `SuggestionEngineTest`
5/5 + `DuplicateCheckTest` 12/12, BUILD SUCCESSFUL 1m 32s, fresh
JUnit XMLs. The set leg enforces ≥90% (≥51/56) and passed.

## What T027 covers

- `SuggestionEngine.kt` (pure, `:core-engine`) + `SuggestionEngineTest.kt`
  (55-row set, bar ≥90%) + the `filename-test-set.md` test resource.
- `AddDownloadViewModel` suggestion seeding (NIA-gated) + factory/MainActivity
  wiring (`engineSettings.niaEnabled`).
- `AddDownloadSheet` suggestion-reason line + strings.
- T006 folder-column correction (real seeded categories) is in the
  tree (done this session, before the gate).
