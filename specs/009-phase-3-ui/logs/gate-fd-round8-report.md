# Round-8 fix report — `:feature-downloads:testDebugUnitTest` (81 tests)

Date: 2026-11-28. Agent: round 8. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Attempt 1: 77/81.
Attempt 2: 77/81 — the 3 remaining failures are all in
DownloadDetailTest (plus the probe test, which fails by design).
Both attempts spent. Tree reverted to its pre-attempt state
(verified below).** Read `gate-fd-round7-report.md` first
(rounds 0–7).

## Actual starting tree state (verified — round 7's revert claim was TRUE)

- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  = 16,107 bytes, 201 strings (the 201-entry fixture).
  `test_config.properties` = the round-2 version (head "# Build System
  API properties for Robolectric 4.18 (gate fix 2026-11-28," / "#
  round 2)."). PreviewTest had NO advanceTimeBy. AccessibilityTest had
  the single "Add downloads" test (3 @Test methods total).
  DownloadDetailTest had 3 @Test methods. NO @Config qualifier, NO
  assertExists / waitForIdle / useUnmergedTree anywhere. Harness
  alive (200).

## Task 2 — `isDisplayed`: SETTLED (bytecode, ui-test 1.11.0)

Read from the resolved ui-test AAR
(`ui-test-android/1.11.0/.../ui-test.aar`, classes.jar):
`AssertionsKt.isDisplayed` → `AndroidAssertions_androidKt.
checkIsDisplayed(interaction, false)`. The exact check, in order:

1. Fetch exactly one node (0 → false; >1 → AssertionError
   "Expected at most 1 node").
2. `node.layoutInfo.isPlaced` must be true for the node AND for
   every ancestor (`findClosestParentNode(isNotPlaced)` — any
   unplaced ancestor → false).
3. If the root is a `ViewRootForTest`, Espresso
   `ViewMatchers.isDisplayed()` must match the root ComposeView,
   else false.
4. `isInScreenBounds(node, false)`: `clippedNodeBoundsInWindow`
   must be non-empty (width > 0 AND height > 0), and must
   INTERSECT the root view's global visible rect — partial
   intersection suffices (the boolean is `false` from
   `isDisplayed`; full containment is only required on the
   `assertIsDisplayed`-with-`true` path, which is not used here).
5. `boundsInWindow` width > 0 AND height > 0, else false.
   No transparency/alpha check anywhere in this path.

Supporting facts (same AAR + the ui AAR):

- `clippedNodeBoundsInWindow(node)` does NO clipping itself — it
  is `node.boundsInRoot` translated by the root view's location
  in the window (`getLocationInWindow`).
- `SemanticsNode.boundsInRoot` = `LayoutCoordinatesKt.
  boundsInRoot` = `findRootCoordinates().localBoundingBoxOf(
  coords, clipBounds = true)` — **clipped by every ancestor's
  clip bounds** (the verticalScroll Column clips children to the
  window). A below-fold node therefore has EMPTY boundsInRoot.
- `SemanticsNode.boundsInWindow` = the same clipped box,
  additionally intersected with the root's size rect.
- `assertExists` and `assertIsDisplayed` share the identical
  fetch path (round 6, confirmed again here); `fetchSemanticsNode`
  DOES wait for idle (via `fetchSemanticsNodes` →
  `getAllSemanticsNodes` → `AndroidTestOwner` →
  `waitForIdle`).
- `onRoot` / `printToString` do NOT exist in 1.11.0 (round 5,
  re-confirmed). `fetchSemanticsNode(String)` and collection
  `get(int)` DO exist. `performTouchInput` exists
  (`ActionsKt`); generic `swipe(start: Offset, end: Offset,
  durationMillis: Int = 300)` exists (`TouchInjectionScopeKt`);
  there is NO `swipeUp` helper in 1.11.0 — use `swipe` with
  `Offset(centerX, centerY)`. `ComposeTestRule.waitForIdle()`
  exists. `SemanticsNode.layoutInfo` is NULLABLE
  (`LayoutInfo?`) — see "My errors" below.

## Per-attempt results

### Attempt 1 (log `gate-fd-round8-attempt1.log`, BUILD FAILED 2m 3s)

- **81 tests / 77 pass / 4 fail / 0 errors** (fresh XMLs, mtime
  09:44:08 — verified fresh). Zero `Resources$NotFoundException`.
- The first run of this attempt never ran a test: compile
  failed on `Unresolved reference 'activity'` — my error, see
  below. The 2m 3s run is the corrected re-run (still attempt 1:
  no test had run yet).
- Fixture: 288-entry .ap_ + PreviewTest advanceTimeBy(600) +
  AccessibilityTest split + "Links, one per line" +
  `@Config(w360dp-h1000dp)` on both classes + List matcher fix
  ("1.0 MB/s" count, segments-4 useUnmergedTree, "Done" count)
  + Detail advanceTimeBy(1000) pump + useUnmergedTree on the 6
  Detail assertions + the NEW round-8 bounds probe (81st test).
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `DownloadDetailTest eight-connection` — desc "Segment map,
     2.0 MiB of 8.0 MiB downloaded" is not displayed (14.96 s).
  2. `DownloadDetailTest unknown length` — "4.9 KiB downloaded"
     is not displayed (0.556 s).
  3. `DownloadDetailTest paused` — "120.6 KiB downloaded" is not
     displayed (0.367 s).
  4. `round 8 probe` — failed at the FIRST fetch
     (`fetchSemanticsNode("desc")`: "could not find any node",
     0.461 s) — the probe died before reporting anything. No
     PROBE data from attempt 1.
- The List class is green again; PreviewTest 5/5,
  AccessibilityTest 4/4.

### Attempt 2 (log `gate-fd-round8-attempt2.log`, BUILD FAILED 1m 59s)

- **81 tests / 77 pass / 4 fail / 0 errors** (fresh XMLs, mtime
  09:55:44 — verified fresh). Zero `Resources$NotFoundException`.
- Changes vs attempt 1: the probe hardened (explicit
  `waitForIdle()` first; every fetch in `runCatching`, so it
  ALWAYS reports with nulls for failed fetches) + a 100px swipe
  (`scrollCardIntoView()`: `performTouchInput { swipe(...) }`
  on "file.bin") before the first failing assertion in each of
  the 3 Detail tests. (The first run of this attempt failed to
  compile — my nullability error, see below; the 1m 59s run is
  the corrected re-run.)
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `eight-connection` — desc "is not displayed" (14.052 s).
  2. `unknown length` — "4.9 KiB downloaded" is not displayed
     (0.492 s).
  3. `paused` — "120.6 KiB downloaded" is not displayed
     (0.424 s).
  4. `round 8 probe` — **DELIVERED** (0.643 s, fails by design):
     `PROBE density=1.0 display=360x1000 desc root=null win=null
     placed=null file root=Rect.fromLTRB(44.0, 76.0, 344.0,
     112.0) win=Rect.fromLTRB(44.0, 132.0, 344.0, 168.0)
     placed=true status root=Rect.fromLTRB(16.0, 132.0, 24.0,
     168.0) win=Rect.fromLTRB(16.0, 188.0, 24.0, 224.0)
     placed=true`
- **The 100px swipe changed NOTHING** — all 3 Detail failures
  are identical to attempt 1.

## What the probe PROVES (the decisive findings of this round)

1. **The qualifier WORKS and the window is 1000dp tall.**
   `density=1.0 display=360x1000` — the h1000dp qualifier DOES
   control the Robolectric display. Content is ~500dp tall, so
   it fits entirely. **Scroll-position is DEFINITIVELY DEAD**
   as the cause — not merely unproven, but contradicted by the
   window size. The qualifier-height theory (round 7) and the
   swipe theory (this round) are both dead. Do NOT retry taller
   qualifiers or swipes.
2. **The header is composed, placed, and in-window.**
   `file.bin` root=(44,76,344,112) win=(44,132,344,168)
   placed=true; status root=(16,132,24,168) win=(16,188,24,224)
   placed=true. (Note: win = root + (0,56) — the root view sits
   at y=56 in the window. The status node's 8px-wide rect is
   odd and unexplained — recorded, not interpreted.)
3. **The desc node was NOT FOUND at ~0.6 s after setContent,
   even after an explicit `waitForIdle()` and with
   `useUnmergedTree=true`.** Yet the identical fetch in
   eight-connection FINDS it after ~14 s ("is not displayed",
   not "could not find"). So the SegmentMap description node —
   and by the round-6 probe, the range labels and progress
   texts — **appear LATE in the semantics tree** (timing-
   dependent presence). Same pattern as round 6's probe
   (rowNull=false eventCached=true desc/label0/label7/pct=
   MISSING, fileName/status FOUND).
4. **Two separate open issues, not one.** (a) Late appearance:
   the nodes are missing from the tree at early fetch time.
   (b) Even when found after the ~14 s settle, `isDisplayed`
   is STILL false — the bounds AFTER settle are still unknown,
   because this probe fetched before settle. The next probe
   must fetch bounds AFTER the node exists (see round 9).

## Task 4 — the 14 s wait: ANSWERED (correlate, not mechanism)

- Round 6 attempt 2 (h1000dp, plain merged assertIsDisplayed):
  eight-connection 0.348 s.
- Round 7 attempt 2 (h2000dp, useUnmergedTree): 13.379 s.
- Round 8 attempt 1 (h1000dp, useUnmergedTree): 14.96 s.
- Round 8 attempt 2 (h1000dp, useUnmergedTree + swipe):
  14.052 s.
- **The 14 s correlates with `useUnmergedTree` fetches, NOT
  with the qualifier.** h2000dp is EXONERATED. The mechanism
  is still unproven (leading candidate: the first unmerged
  fetch's `waitForIdle` spins until the unmerged tree settles).
  Budget ~15 s per unmerged first-fetch in future rounds.

## My errors this round (owned — both cost a rebuild each, no test run lost)

1. Attempt 1, first run: `composeRule.activity` — `activity`
   exists only on `AndroidComposeTestRule`; this suite uses
   `createComposeRule()` (`ComposeContentTestRule`), which has
   no `activity`. Fixed by reading `displayMetrics` from the
   application context instead. Compile failed, no test ran.
2. Attempt 2, first run: I "fixed" `desc?.layoutInfo?.isPlaced`
   to `desc?.layoutInfo.isPlaced` by sed — WRONG:
   `SemanticsNode.layoutInfo` IS nullable (`LayoutInfo?`,
   proven by the compiler error). The original `?.isPlaced`
   was correct; my sed broke it. Reverted the sed. Compile
   failed, no test ran. (Both attempts are counted by test
   runs: attempt 1 ran once, attempt 2 ran once.)

## Exact commands / files changed (ALL REVERTED — tree is back to its pre-attempt state)

- Attempt commands: fresh harness restart before each attempt
  (logs `gate-fd-round8-harness.log`, `gate-fd-round8-harness2.log`,
  both 200), then `sandbox/run-build.sh
  :feature-downloads:testDebugUnitTest` with
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864`.
- Changed (both attempts, then reverted): `fd-test-res.ap_`
  (288-entry, restored from saved `fd-test-res-201.ap_`);
  `test_config.properties` (288-entry comment, rewritten
  verbatim to the round-2 version from the saved copy
  `logs/gate-fd-round7-test-config-round2.txt`);
  `PreviewTest.kt` (advanceTimeBy(600));
  `AccessibilityTest.kt` (split + "Links, one per line");
  `DownloadDetailTest.kt` (@Config h1000dp + advanceTimeBy(1000)
  pump + useUnmergedTree on 6 assertions + probe test +
  `scrollCardIntoView` 100px swipe in the 3 tests);
  `DownloadsListTest.kt` (@Config + "1.0 MB/s" count fix +
  segments-4 useUnmergedTree + "Done" count fix).
- Revert verified: grep for `288|w360dp|h2000dp|advanceTimeBy|
  Links, one per line|assertExists|waitForIdle|useUnmergedTree|
  round 7|round 8|performTouchInput|swipe|scrollCardIntoView|
  PROBE|fetchSemanticsNode` across all 4 test files returns
  NOTHING except the pre-existing `fetchSemanticsNodes()` call
  in `AccessibilityTest.kt:47` (`assertEveryClickableIsLabelled`,
  original code — not a residue); AccessibilityTest back to
  3 @Test with "Add downloads" (1 occurrence); DetailTest back
  to 3 @Test; DownloadsListTest 8 @Test; PreviewTest 5 @Test;
  `.ap_` 16,107 bytes / 201 strings; test_config is the round-2
  version verbatim (diff clean). Remaining "Gate fix" comments
  are round-5 (ComponentActivityRule) and round-6 (PreviewTest)
  only — both pre-existing.
- No production code touched. No proof.md / tasks.md /
  PHASES.md / MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable)

- `specs/009-phase-3-ui/logs/gate-fd-round8-attempt1.log` (BUILD
  FAILED 2m 3s — 77/81).
- `specs/009-phase-3-ui/logs/gate-fd-round8-attempt2.log` (BUILD
  FAILED 1m 59s — 77/81).
- `specs/009-phase-3-ui/logs/gate-fd-round8-harness.log`,
  `gate-fd-round8-harness2.log` (fresh harness restarts, both 200).
- `specs/009-phase-3-ui/logs/gate-fd-round8-attempt2-DownloadDetailTest.kt`
  (the attempt-2 file version, with probe + swipe + h1000dp —
  re-apply from this, do not reconstruct). DownloadsListTest /
  AccessibilityTest / PreviewTest are unchanged from round 7's
  saved attempt-2 versions.
- `specs/009-phase-3-ui/logs/gate-fd-round8-report.md` (this file).

## What remains for the next round (recommendations, not attempts)

1. Re-apply in ONE shot (all proven): 288-entry fixture,
   PreviewTest advanceTimeBy(600), AccessibilityTest split +
   "Links, one per line" (linksText stays ""), @Config on both
   classes (h1000dp), List "1.0 MB/s" count fix, segments-4
   useUnmergedTree=true, List "Done" count fix, Detail
   advanceTimeBy(1000) pumps. Start from the saved
   `gate-fd-round8-attempt2-DownloadDetailTest.kt` — do not
   reconstruct. (The swipe is NOT part of the re-apply: it
   changed nothing and the window is 1000dp.)
2. Probe v3 — the core mystery is the LATE appearance + the
   display check failing even when the node exists. The probe
   must: (a) RECORD THE FETCH EXCEPTION (distinguish "not
   found" from "found N" — this round's runCatching swallowed
   it); (b) `waitUntil` the desc node EXISTS (up to ~20 s),
   THEN fetch `boundsInRoot` / `boundsInWindow` / `isPlaced`
   + displayMetrics. That decides: empty bounds (clipping —
   inspect what clips the Card content: Surface clip?
   verticalScroll clip?) vs normal bounds in-window (then
   re-examine `isPlaced` ancestors / the Espresso root check)
   vs still-not-found (composition timing — inspect what
   defers the Card's composition).
3. Do NOT retry swipes or taller qualifiers — both are dead
   (window 360x1000 @ density 1.0; 100px swipe changed
   nothing). Do NOT use `performScrollTo` (round 3,
   known-bad). Do NOT use `onRoot` / `printToString` (do not
   exist in ui-test 1.11.0). Do NOT use `swipeUp` (does not
   exist — generic `swipe` only). `composeRule.activity`
   does NOT exist on `ComposeContentTestRule` — use
   `displayMetrics` from the application context.
   `SemanticsNode.layoutInfo` IS nullable — keep `?.isPlaced`.
4. The range labels ("0 B–1.0 MiB" / "7.0 MiB–8.0 MiB" /
   "2.0 MiB / 8.0 MiB (25%)") still need proving once the desc
   assertion passes.
5. Budget the ~14 s unmerged first-fetch settle cost (Task 4).
6. No production defect was found this round.

## Gate status

- `:feature-downloads:testDebugUnitTest` NOT green: **77/81**
  (attempt 2; 80 real tests + the probe, which fails by
  design). 3 Detail failures remain, all "is not displayed";
  the List class is fully green. Best count remains 77/80
  (round 7 attempt 2, without the probe test).
- `:app:testDebugUnitTest` still blocked behind fd per protocol
  (not run). No proof.md. Tick counts unchanged: 119/264
  (009: 82/112, 010: 37/152). Harness left running and alive
  (200).
