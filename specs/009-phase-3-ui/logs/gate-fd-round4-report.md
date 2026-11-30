# Round-4 fix report — `:feature-downloads:testDebugUnitTest` (80 tests)
Date: 2026-11-28. Agent: round 4. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Tree reverted to pre-attempt state
(verified below).** Read `gate-fd-round3-report.md` first for rounds 0–3.

## Actual starting tree state (verified — round 3's revert claim was TRUE)
- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  = 16,107 bytes, `aapt2 dump resources` = 201 strings (the 201-entry
  fixture). `test_config.properties` = the round-2 version (points at
  the tree `.ap_`, round-2 comment). PreviewTest had NO advanceTimeBy.
  AccessibilityTest had the single "Add downloads" test (3 @Test
  methods total). NO performScrollTo in DetailTest/ListTest. Harness
  alive (200 on `/__harness/connections`).

## Per-attempt results

### Attempt 1 (log `gate-fd-round4-attempt1.log`, BUILD FAILED 1m 23s)
- **No test ran.** `:feature-downloads:compileDebugUnitTestKotlin`
  FAILED: `e: DownloadDetailTest.kt:5:33 Unresolved reference
  'assertExists'.`
- Root cause (my error, not the tree's): I imported
  `androidx.compose.ui.test.assertExists`, which does not exist.
  **Proven by javap on the resolved ui-test 1.11.0 AAR**
  (`gradle-home/caches/.../ui-test-android/1.11.0/.../ui-test.aar`):
  `SemanticsNodeInteraction.assertExists(String)` is a MEMBER function
  (plus `assertExists$default`); `AssertionsKt` has `assertIsDisplayed`
  as a top-level function but NO `assertExists`. No import is needed.
- **Stale-XML trap caught:** the XMLs in `sandbox-test` after this
  run still showed 80 tests / 4 failures with performScrollTo messages
  — they were round-3 leftovers (mtime 07:48:50, before this run).
  The build log, not the XMLs, is the source of truth when a compile
  fails. No totals were claimed from those XMLs.

### Attempt 2 (log `gate-fd-round4-attempt2.log`, BUILD FAILED 2m 11s)
- **80 tests / 76 pass / 4 fail / 0 errors** (fresh XMLs, mtime
  08:00:38 — verified fresh, not stale).
- Fixture: 288-entry resource APK + PreviewTest advanceTimeBy(600) +
  AccessibilityTest split + `@Config(qualifiers = "w360dp-h1000dp")`
  on DownloadDetailTest and DownloadsListTest + assertExists probes
  for the two range labels in the eight-connection test.
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `DownloadDetailTest eight-connection` — `AssertionError:
     Failed: assertExists. Reason: Expected exactly '1' node but
     could not find any node that satisfies: (Text ... contains
     '0 B–1.0 MiB')` — fails at the NEW probe, before the segment-map
     description assertion. Test time 14.247 s (vs ~0.3 s for the
     others — the lookup waited).
  2. `DownloadDetailTest unknown length` — `AssertionError: Assert
     failed: The component with Text ... contains '4.9 KiB downloaded'
     is not displayed!`
  3. `DownloadDetailTest paused` — `AssertionError: Assert failed:
     The component with Text ... contains '120.6 KiB downloaded'
     is not displayed!`
  4. `DownloadsListTest rowShowsBadge…` — `AssertionError: Failed to
     perform checkIsDisplayed check: Expected at most 1 node but
     found 2 nodes that satisfy (Text ... contains '1.0 MB/s')`.

## Task 1 — re-applied in one shot (proven again)
- 288-entry `fd-test-res.ap_` copied back from
  `specs/009-phase-3-ui/logs/fd-test-res-288.ap_` (22,635 bytes,
  verified 288 strings) + test_config.properties comment updated to
  the 288-entry version.
- PreviewTest `mainClock.advanceTimeBy(600)` after the Play click —
  PreviewTest 5/5 again.
- AccessibilityTest split into two @Test methods + "Links, one per
  line" — AccessibilityTest 4/4 again (the new SchedulerScreen
  TalkBack test passed).
- Zero `Resources$NotFoundException` in the whole suite — the
  resource cascade stays CLOSED.

## Task 2 — the 4 below-fold failures: what attempt 2 PROVED

### (a) The segmentRanges do NOT reach the screen (new, strongest finding)
The assertExists probe for "0 B–1.0 MiB" FAILED: the node does not
exist in the semantics tree at all — even at h1000dp. This REFUTES
the pure-viewport theory for the Detail segment map: it is not that
the node is below the fold; the node is absent. Two candidate causes,
UNPROVEN which:
- (i) the Progress event's `segmentRanges` never reach
  `DownloadDetailScreen` (the test emits into a `MutableSharedFlow`
  with `replay = 1` BEFORE `setContent()`; delivery through
  `engine.observe(id)` is unproven in this path), or
- (ii) the ranges render but with different label text than
  "0 B–1.0 MiB" (a label-format mismatch — the node exists under a
  different string). Round 3 verified the strings against source,
  but the screen's actual rendering was never observed.
The description assertion ("Segment map, 2.0 MiB of 8.0 MiB
downloaded") and the "2.0 MiB / 8.0 MiB (25%)" assertion were never
reached — they still stand untested.

### (b) The taller viewport DID fix the List row (new)
The List test got PAST "movie.mp4" (its round-3 failure point) and
past "MP4", "953.7 MB / 1.9 GB", "Downloading" — the first row IS
now displayed at h1000dp. It then failed on "1.0 MB/s" finding
**2 nodes**: the hero panel's aggregate speed AND the row's speed
show the same text (only one download is running, so aggregate ==
row). This is a test-matcher ambiguity, not a product defect: the
row's speed needs a disambiguating matcher (e.g. match within the
row via its tag, or `onAllNodesWithText("1.0 MB/s")` + index).
The viewport fix works for the List; only the matcher needs work.

### (c) The Detail progress text is STILL not displayed at h1000dp
"4.9 KiB downloaded" and "120.6 KiB downloaded" still fail "is not
displayed" — the nodes exist (round 3) but stay outside the visible
bounds even in the taller viewport. Mechanism UNPROVEN: the Detail
screen's content may sit in a nested scroll container with its own
height limit, or the content above the progress text may exceed
1000dp, or the qualifier may not grow the compose window the way it
grew the List's. (The List evidence proves the qualifier DOES take
effect in this setup, so "qualifier ignored" is unlikely — but the
Detail screen's layout was not inspected.)

### What was NOT tried (no attempts left)
- Manual swipe (`onRoot().performTouchInput { swipeUp() }`) then
  assert — a different scroll mechanism from performScrollTo.
- assertExists as a substitute for the two Detail progress-text
  assertIsDisplayed calls (would WEAKEN the check — must be
  recorded as such if ever used).
- Reading the ui-test source for the performScrollTo paradox.
- Inspecting `DownloadDetailScreen` / `SegmentMap` to decide
  between causes (i) and (ii) above.

## Files changed (ALL REVERTED — tree is back to its pre-attempt state)
- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  — 288-entry build for both attempts, then restored to the 201-entry
  version. Verified: 16,107 bytes, `aapt2 dump resources` = 201 strings.
- `feature-downloads/src/test/resources/com/android/tools/test_config.properties`
  — 288-entry comment version for both attempts, then rewritten
  verbatim to the round-2 version (verified by re-read; no "round 3",
  "round 4" or "288" text remains in any changed file).
- `PreviewTest.kt` — advanceTimeBy(600) (1 edit + comment) — REVERTED.
- `AccessibilityTest.kt` — "Links, one per line" + split into two
  @Test methods — REVERTED (proven fix).
- `DownloadDetailTest.kt` — `@Config(qualifiers = "w360dp-h1000dp")`
  + Config import + assertExists probes (2 calls + comment) —
  REVERTED. (The bogus `assertExists` import from attempt 1 was
  removed in the attempt-2 fix; the revert removes the calls too.)
- `DownloadsListTest.kt` — `@Config(qualifiers = "w360dp-h1000dp")`
  + Config import — REVERTED.
- Revert verified: grep for "288|round 4|w360dp|advanceTimeBy|
  Links, one per line|assertExists|round 3" across all 6 changed
  files returns NOTHING; AccessibilityTest back to 3 @Test methods
  with "Add downloads" at line 81 (the original line).
- No production code touched. No proof.md / tasks.md / PHASES.md /
  MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable)
- `specs/009-phase-3-ui/logs/gate-fd-round4-attempt1.log` (BUILD
  FAILED 1m 23s — compile error, no test run).
- `specs/009-phase-3-ui/logs/gate-fd-round4-attempt2.log` (BUILD
  FAILED 2m 11s — 76/80).
- `specs/009-phase-3-ui/logs/gate-fd-round4-harness.log`,
  `gate-fd-round4-harness2.log` (fresh harness restarts before each
  attempt).
- `specs/009-phase-3-ui/logs/gate-fd-round4-report.md` (this file).

## What remains for the next round (recommendations, not attempts)
1. Re-apply, in one shot: the 288-entry fixture, PreviewTest
   advanceTimeBy(600), AccessibilityTest split, and the
   `@Config(qualifiers = "w360dp-h1000dp")` on DownloadsListTest
   (proven to fix the List row). Those together move the suite to
   79/80 with only the List "1.0 MB/s" matcher left.
2. List "1.0 MB/s": disambiguate the matcher (row-scoped, not
   screen-wide) — hero aggregate vs row speed.
3. Detail segment map: decide between (i) event delivery and (ii)
   label format by inspecting `DownloadDetailScreen`/`SegmentMap`
   and, if needed, a probe that dumps the composed semantics tree
   (or asserts the SegmentMap node itself exists) before touching
   assertions.
4. Detail progress text: inspect the Detail screen's scroll
   container — if it is a nested scrollable with a fixed height, a
   taller window cannot fix it; manual swipe or a different
   assertion strategy is needed.
5. `assertExists` needs NO import — it is a member of
   `SemanticsNodeInteraction` (javap-proven on ui-test 1.11.0).
6. No production defect was found in this round.

## Gate status
- `:feature-downloads:testDebugUnitTest` NOT green: 76/80 (attempt 2),
  same count as round 3 attempt 2 but a DIFFERENT failure set (the
  List failure moved from "movie.mp4 not displayed" to the duplicate
  "1.0 MB/s"; the Detail eight-connection failure moved from the
  description "not displayed" to the assertExists "node not found").
- `:app:testDebugUnitTest` still blocked behind fd per protocol (not run).
- No proof.md. Tick counts unchanged: 119/264 (009: 82/112, 010: 37/152).
- Harness left running and alive (fresh restart before attempt 2).
