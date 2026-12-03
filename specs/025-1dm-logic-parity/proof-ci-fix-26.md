# CI-fix-26 — F-1 stale test fakes (run 47031883900) — proof

## CI failure (verified from API)
- Run **47031883900** (push aad8fd86), status `completed`, conclusion `failure`,
  updated 2026-12-03T04:16:50Z = **09:16:50 PKT**. Single job `build`, failure.
- **Zero test failures.** The `Unit tests` step failed at **test-code compile** —
  no test executed. Production code was never implicated.

## Root cause (proven locally, not guessed)
- The F-1 fix (final re-audit, §10) added a 5th parameter to
  `DownloadCommands.replaceUrlAndResume` — `swPrepared: SwPreparedDrain? = null`
  (`automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommands.kt:223`).
  The drain is the service-worker drain for a worker-served refreshed link.
- The F-1 lane updated the `:app` test fakes (QuickAccessTest, UiRoutingTest,
  FulgurisBrowserHandoffTest, NeoViewModelScheduleTest) but **missed the two
  `:feature-downloads` fakes**, which still overrode the old 4-param signature.
- Local reproduction before the fix (`:feature-downloads:compileDebugUnitTestKotlin`,
  log `~/workspace/cifix26-compile1.log`, EXIT=1):
  - `AddDownloadTest.kt:286` — `FakeDownloadCommands` does not implement abstract member
  - `AddDownloadTest.kt:340` — `replaceUrlAndResume` overrides nothing
  - `DownloadsListTest.kt:1067` — `FakeListCommands` does not implement abstract member
  - `DownloadsListTest.kt:1169` — `replaceUrlAndResume` overrides nothing

## Fix (test code only — 2 files, 2 lines each)
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt`
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt`
- Each: added `import com.dreamsofts.neodm.engine.SwPreparedDrain` and changed the
  fake override to the 5-param form:
  `override suspend fun replaceUrlAndResume(id: Long, newUrl: String, fileName: String, folder: String?, swPrepared: SwPreparedDrain?): Boolean = false`
- No production code touched. No test deleted / weakened / skipped.
- Tree-wide sweep after the fix: no other stale 4-param `replaceUrlAndResume`
  override remains anywhere in the tree (grep, empty result).

## Verification (parent-run, quiet tree, fresh logs + XMLs)
- Scoped run (`cifix26-test1.log`): `:feature-downloads:testDebugUnitTest`
  `--tests AddDownloadTest --tests DownloadsListTest` → **BUILD SUCCESSFUL in 51s**.
  - AddDownloadTest: **7 tests / 0 failures** (XML mtime 04:54 UTC)
  - DownloadsListTest: **32 tests / 0 failures** (XML mtime 04:54 UTC)
- Full module run (`cifix26-full1.log`): `:feature-downloads:testDebugUnitTest`
  → **BUILD SUCCESSFUL in 56s**, module total **126 tests / 0 failures / 0 errors / 0 skipped**.

## Next
- Push (push script) → ONE CI run → if green, rebuild Beta.6 APK (same version,
  new md5) + phone verdict.
