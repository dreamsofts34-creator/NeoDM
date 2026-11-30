# Gate record — Round 12: `:feature-downloads` + `:app` + final full pass

Date: 2026-11-28. Fix agent round 12 (workflow change 15:50 PKT: no
revert cycles; production fix + all proven test fixes in one shot;
continue through `:app` and one final full pass, then proof).

## Starting tree state (verified, not trusted)

- Tree reverted to the 201-entry `.ap_` state before the round; the
  288-entry fixture was restored from
  `specs/009-phase-3-ui/logs/fd-test-res-288.ap_` (copy back, no rebuild).
- `DiagnosticsTest.kt` (Nov 27, pre-existing, own `PROBE_FAILED`
  string) and `AddDownloadTest.kt` (pre-existing `waitUntil` on
  viewmodel state) left alone — neither is round residue.
- Round 11 record read first:
  `specs/009-phase-3-ui/logs/gate-fd-round11-report.md`.

## Decisive finding (round 11, confirmed round 12): real production bug

`formatBytes` labelled every size one unit too high. Trace: 1 MiB →
`"1.0 GiB"`; 5000 B → `"4.9 MiB"`. Probe v7's node dump proved the Card
subtree was never absent (all 21 Text nodes, all 8 range labels, pct,
speed present, `mibMerged=0`, `mibUnmerged=0`, desc node EXISTS) — the
tests looked for MiB strings the production code never renders. The
round 7–10 "Card absent" theory is retired; Card is exonerated.

## Task 1 — production fix (KEPT in the tree)

`listOf("KiB","MiB","GiB","TiB")` → `listOf("B","KiB","MiB","GiB","TiB")`
(value starts in bytes, the list started at "KiB"), in 5 files:

| File | Line | Change |
|---|---|---|
| `feature-downloads/.../downloads/DownloadFormat.kt` | 10 | `listOf("KiB","MiB","GiB","TiB")` → `listOf("B","KiB","MiB","GiB","TiB")` |
| `app/.../debug/DebugDownloadScreen.kt` | 299 | same one-line fix |
| `app/.../notifications/DownloadNotifications.kt` | 381 | same one-line fix |
| `feature-browser/.../browser/MediaPanel.kt` | 211 | `arrayOf(...)` same fix |
| `feature-downloads/.../ui/StorageScreen.kt` | 138 | `listOf("B","KiB","MiB","GiB")` (already had "B"; same off-by-one family, fixed to the full list) |

The List screen's decimal formatter was NOT touched (different
formatter, tests pass, out of scope).

## Task 2 — test-side re-apply (one shot, from the saved attempt-2 files)

- 288-entry `fd-test-res.ap_` + matching `test_config.properties`
  (288 comment).
- PreviewTest `mainClock.advanceTimeBy(600)` after the Play click.
- AccessibilityTest split into two `@Test` + assert "Links, one per
  line" (`batch_links_label`; "Add downloads" appears nowhere in
  feature-downloads — not reintroduced).
- `@Config(qualifiers="w360dp-h1000dp")` on DownloadDetailTest +
  DownloadsListTest (h1000dp; h2000dp dead).
- List "1.0 MB/s" count fix + segments-4 `useUnmergedTree=true` +
  List "Done" count fix.
- Detail `advanceTimeBy(1000)` pumps after setContent +
  `useUnmergedTree=true` on the 6 Detail assertions.
- Saved scratch `CardSemanticsProbeTest.kt` included as a regression
  test for formatBytes.
- The swipe was NOT re-applied (changed nothing).

## Attempt results

### `:feature-downloads:testDebugUnitTest` — attempt 1: GREEN 84/84

- Command: fresh harness restart, then
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864 sandbox/run-build.sh
  :feature-downloads:testDebugUnitTest`
- Log: `logs/gate-fd-round12-attempt1.log` — **BUILD SUCCESSFUL in
  2m 24s**, fresh XMLs, 0 NotFound, 84/84 (80 base + 4 scratch).
- No second attempt needed.

### `:app:testDebugUnitTest` — attempts 1–2 FAILED, attempt 3: GREEN 93/93

- Round-7 stale list re-diagnosed from fresh logs (not trusted):
  DownloadNotificationsTest pause/cancel, low-tier tick
  `UncompletedCoroutinesError`, ThemeTest RTL + Material You.
- Fixes (all test-side, kept in the tree):
  1. Pause/cancel: broadcast delivers via the main looper queue —
     `shadowOf(Looper.getMainLooper()).idle()` after each
     `sendBroadcast` (the suppressed `UnExecutedRunnablesException`
     was the proof); ack bound relaxed 100 ms → 1000 ms (141 ms
     measured was Robolectric `idle()` overhead, not dispatch delay).
  2. Low-tier tick: `bind()` returns the collector Job; the test
     ignored it, `runTest` waits for TestScope children (60 s
     timeout) and the sampler over an infinite SharedFlow never
     completes — fix captures `bindJob`, `cancel()` + `runCurrent()`
     in finally; `close()` never owned the bind job.
  3. RTL: `HistoryScreen` never renders "History" (no such string);
     its visible text is "Search history" (`history_search_hint`);
     also the test called `setContent` 3× (second throws "has already
     set content") — split into two `@Test`, Row leg renders RTL +
     LTR rows in ONE setContent and compares `onAllNodesWithText("First")`
     [0] vs [1] bounds.
  4. Material You: `ColorScheme` has NO equals/hashCode in material3
     1.4.0 (javap-proven, only `toString`), so whole-object
     `assertEquals` is referential and can never pass — fix compares
     `toString()` (all 48 roles exactly). Production
     `ThemeSchemes.resolve` correctly returns
     `dynamicDarkColorScheme(context)`.
- Logs: `logs/gate-app-round12-attempt1.log` (BUILD FAILED 5m 15s),
  `logs/gate-app-round12-attempt2.log` (BUILD FAILED 3m 30s),
  `logs/gate-app-round12-attempt3.log` — **BUILD SUCCESSFUL in 2m 59s**,
  fresh XMLs, 93/93.

### Final full pass — BUILD FAILED in 22m 34s (1 invocation, `--continue`)

- Command: fresh harness restart, then
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864 sandbox/run-build.sh --continue
  :core-engine:testDebugUnitTest :core-data:testDebugUnitTest
  :core-network:testDebugUnitTest :core-runtime:testDebugUnitTest
  :feature-downloads:testDebugUnitTest :feature-browser:testDebugUnitTest
  :feature-extractor:testDebugUnitTest :automation:testDebugUnitTest
  :app:testDebugUnitTest :harness:test`
- Log: `logs/gate-final-units.log` (harness:
  `logs/gate-final-harness.log`).
- **935 tests total: 927 passed, 8 failed, 1 skipped** (fresh XMLs):

| Module | Tests | Pass | Fail |
|---|---|---|---|
| core-engine | 339 | 331 | 8 |
| core-data | 59 | 59 | 0 |
| core-network | 68 | 68 | 0 |
| core-runtime | 90 | 90 | 0 |
| feature-downloads | 84 | 84 | 0 |
| feature-browser | 117 | 117 | 0 |
| feature-extractor | 6 | 6 | 0 |
| automation | 10 | 10 | 0 |
| app | 93 | 93 | 0 |
| harness | 69 | 69 | 0 |

- All 8 failures in `:core-engine` (see round-13 record
  `logs/gate-round13-core-engine-report.md` for diagnosis + fix
  attempts): sc007 (owner-accepted), 2× QueueHarnessTest,
  3× RetryHarnessTest, 2× SpeedLimiterHarnessTest (known).
- `:harness:test` showed UP-TO-DATE in the log (cached green from an
  earlier run, 69/69 in XMLs).

## T030 / T032 — verified DONE in the tree (2026-11-28)

- T030: banner wired at `DownloadsListScreen.kt:143`
  (`showOffBanner` branch + settings link; stale KDoc "not landed yet"
  fixed).
- T032: in-context permission request wired (NotificationReasonRow +
  `permissionLauncher`, gated on first download); tier tick LOW 1000 /
  MID 500 / HIGH 250 ms in `DeviceProfile.kt`, consumed in
  `EngineImpl.kt:2838` (conflated emit interval) and `:5270`
  (progress emit gate).

## What remains after round 12

- `:core-engine` 8 failures → round 13 (separate record).
- Lint + assemble (`:app:lintDebug assembleDebug`) + §3.3 negative
  greps → run after the core-engine rounds, before the proof.
- Proof (`specs/009-phase-3-ui/proof.md`) + pointer note in
  `specs/010-phase-4-5/` + tasks.md ticks (lane A T001–T024,
  T030/T032, T107–T110) → after the core-engine rounds.
- No GitHub/CI (local-first rule). No spec/plan/research/contracts/
  PHASES.md/MEMORY.md edits (except proof + ticks).
