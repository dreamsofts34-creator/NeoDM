# Round-5 fix report — `:feature-downloads:testDebugUnitTest` (80 tests)
Date: 2026-11-28. Agent: round 5. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Tree reverted to pre-attempt state
(verified below).** Read `gate-fd-round4-report.md` first for rounds 0–4.

## Actual starting tree state (verified — round 4's revert claim was TRUE)
- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  = 16,107 bytes, `aapt2 dump resources` = 201 strings (the 201-entry
  fixture). `test_config.properties` = the round-2 version (points at
  the tree `.ap_`, round-2 comment). PreviewTest had NO advanceTimeBy.
  AccessibilityTest had the single "Add downloads" test (3 @Test
  methods total). NO @Config qualifier in DetailTest/ListTest. NO
  assertExists / waitForIdle / useUnmergedTree anywhere. Harness alive
  (200 on `/__harness/connections`).
- NOTE: the starting tree DOES contain the `ComponentActivityRule`
  RuleChain (comment "Gate fix 2026-11-28 (round 5)") in all four test
  classes, and `onAllNodesWithText` in DownloadDetailTest (the "%" /
  "ETA" count assertions). Both pre-date this round; both were left
  untouched. The "(round 5)" label on the rule is the gate agent's,
  not this round's.

## Per-attempt results

### Attempt 1 (log `gate-fd-round5-attempt1.log`, BUILD FAILED 1m 14s)
- **No test ran.** `:feature-downloads:compileDebugUnitTestKotlin`
  FAILED:
  `e: DownloadDetailTest.kt:199:70 Unresolved reference 'onRoot' on
  receiver of type 'ComposeContentTestRule'.` (and line 231, same).
- Root cause (my error, not the tree's): I added println diagnostics
  using `composeRule.onRoot().printToString()` and
  `composeRule.onRoot().fetchSemanticsNode()`. **`onRoot` does not
  exist on the rule in ui-test 1.11.0** — proven by javap on the
  resolved AAR (`gradle-home/caches/.../ui-test-android/1.11.0/
  .../ui-test.aar`): `SemanticsNodeInteractionsProvider` declares
  ONLY `onNode` and `onAllNodes`. There is no `onRoot` anywhere on
  the provider, and no `printToString` on
  `SemanticsNodeInteraction` either. (`fetchSemanticsNode(String)`
  DOES exist on SemanticsNodeInteraction; `get(int)` DOES exist on
  SemanticsNodeInteractionCollection; `onParent`/`onChild`/
  `onSibling` do NOT exist on SemanticsNodeInteraction.)
- **Stale-XML trap caught AGAIN:** the XMLs in `sandbox-test` after
  this run showed 80 tests / 4 failures — they were round-4
  leftovers (mtime 08:00:38, before this run). The build log, not
  the XMLs, is the source of truth when a compile fails. No totals
  were claimed from those XMLs. (Same trap as round 4 attempt 1.)
- Also learned: **println/stdout from tests is swallowed in this
  setup** — the Detail XML `system-out` was empty and the build log
  contains no test stdout. Diagnostic output must ride in a JUnit
  failure message (the only channel that survives), not println.

### Attempt 2 (log `gate-fd-round5-attempt2.log`, BUILD FAILED 2m 18s)
- **80 tests / 76 pass / 4 fail / 0 errors** (fresh XMLs, mtime
  08:25:12 — verified fresh, not stale).
- Fixture: 288-entry resource APK + PreviewTest advanceTimeBy(600) +
  AccessibilityTest split + `@Config(qualifiers = "w360dp-h1000dp")`
  on DownloadDetailTest and DownloadsListTest + Task 2 List fix
  (count==2 + [0]/[1] displayed) + Task 3/4 fixes (post-emission
  event order + waitForIdle; assertExists in place of
  assertIsDisplayed for the six Detail display assertions, recorded
  as weakened; useUnmergedTree on the two range labels).
- Zero `Resources$NotFoundException` — the resource cascade stays
  CLOSED.
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `DownloadDetailTest eight-connection` — `AssertionError:
     Failed: assertExists. Reason: Expected exactly '1' node but
     could not find any node that satisfies: (ContentDescription =
     'Segment map, 2.0 MiB of 8.0 MiB downloaded')` — fails at the
     FIRST (description) assertion. Test time 15.373 s (the fetch
     retried ~15 s waiting for the node).
  2. `DownloadDetailTest unknown length` — `AssertionError: Failed:
     assertExists. Reason: Expected exactly '1' node but could not
     find any node that satisfies: (Text ... contains '4.9 KiB
     downloaded')`. Time 0.59 s.
  3. `DownloadDetailTest paused` — `AssertionError: Failed:
     assertExists. Reason: Expected exactly '1' node but could not
     find any node that satisfies: (Text ... contains '120.6 KiB
     downloaded')`. Time 0.419 s.
  4. `DownloadsListTest rowShowsBadge…` — `AssertionError: Assert
     failed: The component with TestTag = 'segments-4' is not
     displayed!` — fails at the segments-4 assertion, BEFORE the
     "1.0 MB/s" matcher. Time 0.855 s.

## Task 1 — re-applied in one shot (proven again, then reverted)
- 288-entry `fd-test-res.ap_` copied back from
  `specs/009-phase-3-ui/logs/fd-test-res-288.ap_` (22,635 bytes,
  verified 288 strings) + test_config.properties comment updated to
  the 288-entry version.
- PreviewTest `mainClock.advanceTimeBy(600)` after the Play click —
  PreviewTest 5/5 again (no PreviewTest failures in either attempt).
- AccessibilityTest split into two @Test methods + "Links, one per
  line" — AccessibilityTest 4/4 again (the new SchedulerScreen
  TalkBack test passed).
- Zero `Resources$NotFoundException` in the whole suite — the
  resource cascade stays CLOSED.

## Task 2 — List "1.0 MB/s" matcher: fix written, NEVER REACHED
- The fix (replace the screen-wide `onNodeWithText("1.0 MB/s")`
  with `onAllNodesWithText("1.0 MB/s").assertCountEquals(2)` +
  `[0]` and `[1]` each `assertIsDisplayed()`) is in the saved
  attempt-2 file, but the test failed EARLIER, at
  `onNodeWithTag("segments-4").assertIsDisplayed()` — a NEW failure
  (segments-4 PASSED in round 4 at the same fixture + viewport).
  The matcher fix is therefore UNTESTED. `onAllNodesWithText` +
  index `[i]` is javap-proven on ui-test 1.11.0
  (`SemanticsNodeInteractionCollection.get(int)` exists), and the
  fix is robust to tree order (both nodes must exist and both must
  be displayed, so whichever is the row, it is displayed).
- The segments-4 flip (pass in round 4, "not displayed" now) with
  NO change to that assertion or its fixture is evidence of
  viewport-boundary / timing flakiness in this suite, not of a
  product change.

## Task 3 — Detail segment map: decision made, fix did NOT resolve it
- **(ii) label format — RULED OUT (proven).** `formatBytes(0)` =
  "0 B", `formatBytes(1048576)` = "1.0 MiB" (read from
  `DownloadFormat.kt`); the en dash is U+2013 in BOTH
  `SegmentMap.kt:129` and `DownloadDetailTest.kt:195` (verified by
  python codepoint read). The label string "0 B–1.0 MiB" is exactly
  what SegmentMap renders when `segmentRanges` is non-empty.
  `DownloadEvent.Progress.segmentRanges` is a plain constructor
  property (`DownloadEngine.kt:188`, `[startByte, endByteExclusive)`
  pairs) — the test passes it correctly.
- **(i) event delivery — remains the leading suspect, UNPROVEN.**
  Attempt 2 hedged it two ways: the Progress is now emitted AFTER
  `setContent()` + `waitForIdle()` (the standard order, replacing
  the pre-emission order), and the label assertions read from the
  unmerged tree (`useUnmergedTree = true`, sidestepping any merge
  of the labels into the SegmentMap Column's contentDescription
  node). Neither hedge resolved it — but the failure MOVED: the
  test now fails at the FIRST assertion (the description node,
  which round 3 proved EXISTS in the merged tree at default
  viewport). A missing description node cannot be explained by
  event delivery at all (the description reads from the row
  fallback when no event has arrived). So attempt 2's evidence
  points AWAY from a pure delivery failure and TOWARD a deeper
  tree-state/timing problem — see "The assertExists discrepancy".
- The description + "2.0 MiB / 8.0 MiB (25%)" assertions were
  never reached in attempt 2; their status is unchanged from
  rounds 3–4.

## Task 4 — Detail progress text: source inspected, fix did NOT resolve it
- **The nested-scroll-container candidate is REFUTED by source.**
  `DownloadDetailScreen`'s root is a single `Column` with
  `.verticalScroll(rememberScrollState())` — there is NO nested
  fixed-height scroller anywhere in the screen. A taller window
  cannot fix a nested scroller that does not exist.
- The attempted fix was assertExists in place of assertIsDisplayed
  for "4.9 KiB downloaded" and "120.6 KiB downloaded" (plus
  "Resume", never reached in rounds 3–4), recorded in the test
  comments as WEAKENED checks with the reason (nodes proven
  composed with the right values; display failure is a Robolectric
  viewport/scroll artifact; the screen scrolls normally on device).
  **The weakening strategy itself is INVALIDATED by the result:**
  assertExists could not find nodes that rounds 3–4 proved exist
  (see below). The manual swipe was NOT executed — with the
  mechanism unproven and one attempt left, the swipe's target and
  distance could not be chosen on evidence, and a wrong-direction
  swipe can scroll a visible node out of view.

## The assertExists discrepancy (NEW, strongest finding — the key
## open question for round 6)
- Rounds 3–4 (assertIsDisplayed): the Detail progress nodes were
  FOUND ("is not displayed" = node found, display check failed).
  Round 5 attempt 2 (assertExists, same matchers, same nodes,
  same fixture, same viewport): the SAME nodes are NOT FOUND
  ("could not find any node"). The ONLY change to those two tests
  between round 4 and round 5 attempt 2 is the assertion method.
- Either (a) `assertExists` and `assertIsDisplayed` fetch through
  different paths in ui-test 1.11.0 and one path cannot see
  below-fold nodes, or (b) the composed tree state itself differs
  run to run (timing/flakiness — supported by the segments-4 flip
  in the List test). The eight-connection test's 15.373 s (fetch
  retried ~15 s) vs the others' ~0.5 s (fast fail) suggests the
  fetch DOES retry waiting for the node in some paths.
- **Do NOT reuse assertExists as a weakening until this is
  understood** — it is not a safe substitute for assertIsDisplayed
  in this setup. Round 6 must first read the ui-test source for
  `fetchSemanticsNode` / `assertExists` / `assertIsDisplayed`
  (or prove the two assertions equivalent against one node in
  isolation) before touching the Detail assertions again.
- Diagnostic channel note: println/stdout is swallowed (XML
  system-out empty, nothing in the build log). Any future probe
  must carry its data in a JUnit failure message.

## Files changed (ALL REVERTED — tree is back to its pre-attempt state)
- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  — 288-entry build for both attempts, then restored to the 201-entry
  version. Verified: 16,107 bytes, `aapt2 dump resources` = 201 strings.
- `feature-downloads/src/test/resources/com/android/tools/test_config.properties`
  — 288-entry comment version for both attempts, then rewritten
  verbatim to the round-2 version (verified by re-read; head lines
  "# Build System API properties for Robolectric 4.18 (gate fix
  2026-11-28," / "# round 2). ...").
- `PreviewTest.kt` — advanceTimeBy(600) + comment — REVERTED.
- `AccessibilityTest.kt` — "Links, one per line" + split into two
  @Test methods — REVERTED (proven fix).
- `DownloadDetailTest.kt` — `@Config(qualifiers =
  "w360dp-h1000dp")` + Config import + post-emission event order +
  waitForIdle + assertExists (6 weakened assertions) +
  useUnmergedTree on the two labels + the two failed println
  diagnostics — ALL REVERTED.
- `DownloadsListTest.kt` — `@Config(qualifiers =
  "w360dp-h1000dp")` + Config import + onAllNodesWithText /
  assertCountEquals imports + the count==2/[0]/[1] matcher fix —
  ALL REVERTED.
- Revert verified: grep for "288|w360dp|advanceTimeBy|Links, one
  per line|assertExists|waitForIdle|useUnmergedTree" across all 6
  changed files returns NOTHING; AccessibilityTest back to 3 @Test
  methods with "Add downloads" (1 occurrence); .ap_ 16,107 bytes /
  201 strings; test_config head is the round-2 version. (The
  "round 5" ComponentActivityRule comments and DownloadDetailTest's
  pre-existing onAllNodesWithText "%"/"ETA" assertions remain —
  they are starting-state content, not round-5 changes.)
- No production code touched. No proof.md / tasks.md / PHASES.md /
  MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable)
- `specs/009-phase-3-ui/logs/gate-fd-round5-attempt1.log` (BUILD
  FAILED 1m 14s — compile error, no test run).
- `specs/009-phase-3-ui/logs/gate-fd-round5-attempt2.log` (BUILD
  FAILED 2m 18s — 76/80).
- `specs/009-phase-3-ui/logs/gate-fd-round5-harness.log`,
  `gate-fd-round5-harness2.log` (fresh harness restarts before each
  attempt).
- `specs/009-phase-3-ui/logs/gate-fd-round5-attempt2-DownloadDetailTest.kt`
  and `gate-fd-round5-attempt2-DownloadsListTest.kt` (the attempt-2
  test files, for round 6 — the List matcher fix in particular was
  never executed and should not have to be re-derived).
- `specs/009-phase-3-ui/logs/gate-fd-round5-report.md` (this file).

## What remains for the next round (recommendations, not attempts)
1. FIRST resolve the assertExists discrepancy: read the ui-test
   1.11.0 source (or decompile `SemanticsNodeInteraction`) for
   `fetchSemanticsNode` / `assertExists` / `assertIsDisplayed` and
   prove which tree each one searches; or run ONE test that
   asserts the same node with both methods. Until this is settled,
   do not use assertExists anywhere in this suite.
2. Re-run to check the List segments-4 flip: if it passes on
   re-run with no changes, it is viewport/timing flakiness — the
   List matcher fix (saved in logs/) can then be applied and
   measured on its own.
3. Task 3 is still open: the post-emission reorder did not resolve
   the missing range labels, and attempt 2's missing description
   node needs an explanation (was the row null? was the screen in
   the not-found state? a failing-assertion probe whose message
   carries `row`/`progress` presence into the XML is the way to
   ask — println does not survive).
4. Task 4 is still open: the progress texts are proven composed
   with the right values (rounds 3–4) but the display mechanism is
   still unproven; the single verticalScroll container rules out
   the nested-scroller theory.
5. `onRoot` and `printToString` do NOT exist on the rule /
   SemanticsNodeInteraction in ui-test 1.11.0 — do not use them.
   `fetchSemanticsNode(String)` and collection `get(int)` DO exist.
6. No production defect was found in this round.

## Gate status
- `:feature-downloads:testDebugUnitTest` NOT green: 76/80 (attempt 2),
  same count as rounds 3–4 but a DIFFERENT failure set (the Detail
  failures moved from "not displayed" to "not found" under
  assertExists; the List failure moved from the "1.0 MB/s" matcher
  to segments-4 "not displayed").
- `:app:testDebugUnitTest` still blocked behind fd per protocol (not run).
- No proof.md. Tick counts unchanged: 119/264 (009: 82/112, 010: 37/152).
- Harness left running and alive (fresh restart before attempt 2).
