# Round-7 fix report — `:feature-downloads:testDebugUnitTest` (80 tests)
Date: 2026-11-28. Agent: round 7. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Attempt 1: 76/80. Attempt 2:
77/80 — the List class is now FULLY GREEN; the 3 remaining failures
are all in DownloadDetailTest. Both attempts spent. Tree reverted to
its pre-attempt state (verified below).** Read
`gate-fd-round6-report.md` first (rounds 0–6).

## Actual starting tree state (verified — round 6's revert claim was TRUE)
- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  = 16,107 bytes, 201 strings (the 201-entry fixture).
  `test_config.properties` = the round-2 version (head "# Build System
  API properties for Robolectric 4.18 (gate fix 2026-11-28," / "#
  round 2)."). PreviewTest had NO advanceTimeBy. AccessibilityTest had
  the single "Add downloads" test (3 @Test methods total).
  DownloadDetailTest had 3 @Test methods. NO @Config qualifier, NO
  assertExists / waitForIdle / useUnmergedTree anywhere. Harness DOWN
  at round start (curl 000) — restarted fresh before attempt 1 (200).
- NOTE: the starting tree DOES contain the `ComponentActivityRule`
  RuleChain in all four test classes, and `onAllNodesWithText` in
  DownloadDetailTest (the "%" / "ETA" count assertions). Both pre-date
  this round; both were left untouched.

## Per-attempt results

### Attempt 1 (log `gate-fd-round7-attempt1.log`, BUILD FAILED 2m 15s)
- **80 tests / 76 pass / 4 fail / 0 errors** (fresh XMLs, mtime
  09:26:08 — verified fresh). Zero `Resources$NotFoundException` —
  the resource cascade stays CLOSED.
- Fixture: 288-entry .ap_ + PreviewTest advanceTimeBy(600) +
  AccessibilityTest split + "Links, one per line" + `@Config
  (qualifiers = "w360dp-h1000dp")` on DetailTest/ListTest + List
  matcher fix (count==2 + [0]/[1] displayed) + Detail
  advanceTimeBy(1000) pump in the shared setContent() helper +
  useUnmergedTree=true on the 6 Detail assertions (desc + 3 range
  labels + "4.9 KiB downloaded" + "120.6 KiB downloaded") +
  segments-4 useUnmergedTree=true.
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `DownloadDetailTest eight-connection` — `AssertionError: Assert
     failed: The component with ContentDescription = 'Segment map,
     2.0 MiB of 8.0 MiB downloaded' (ignoreCase: false) is not
     displayed!` — fails at the FIRST assertion; the range labels
     were never reached.
  2. `DownloadDetailTest unknown length` — `AssertionError: Assert
     failed: ... '4.9 KiB downloaded' (ignoreCase: false) is not
     displayed!`
  3. `DownloadDetailTest paused` — `AssertionError: Assert failed:
     ... '120.6 KiB downloaded' (ignoreCase: false) is not
     displayed!`
  4. `DownloadsListTest rowShowsBadge…` — `AssertionError: Failed to
     perform checkIsDisplayed check: Expected at most 1 node but
     found 2 nodes that satisfy (Text + InputText + EditableText
     contains 'Done' (ignoreCase: false))` — the test got PAST the
     "1.0 MB/s" matcher AND past segments-4 (both fixes held) and
     failed only at "Done", which was never reached before.
- **Task 3 probe answer (attempt 1):** the three Detail nodes ARE
  found when fetched with useUnmergedTree=true — the failure is
  "is not displayed", NOT "could not find any node". So the nodes
  exist in the tree; the display check fails. This rules OUT
  merged-tree absence as the cause of the display failure (the
  round-6 segments-4 mechanism does NOT explain the Detail nodes).
  The "Done" failure is a NEW, separate List defect: "Done" is the
  DONE filter tab (`DownloadsListScreen.kt:287`) AND the finished
  row's status (`:477`).

### Attempt 2 (log `gate-fd-round7-attempt2.log`, BUILD FAILED 2m 5s)
- **80 tests / 77 pass / 3 fail / 0 errors** (fresh XMLs, mtime
  09:30:16 — verified fresh). Zero `Resources$NotFoundException`.
- Changes vs attempt 1: `@Config` on DownloadDetailTest h1000dp →
  **h2000dp**; List "Done" count fix (`onAllNodesWithText("Done")
  .assertCountEquals(2)` + [0]/[1] displayed). Everything else
  identical.
- All 3 failures (exact, from fresh JUnit XMLs) — ALL in
  DownloadDetailTest, SAME three as attempt 1, unchanged by h2000dp:
  1. `eight-connection` — desc "is not displayed!" (13.379 s).
  2. `unknown length` — "4.9 KiB downloaded" "is not displayed!"
     (0.457 s).
  3. `paused` — "120.6 KiB downloaded" "is not displayed!"
     (0.582 s).
- **The List class is FULLY GREEN in attempt 2** — the "Done"
  count fix and the segments-4 useUnmergedTree fix both hold.
- **The h2000dp qualifier changed NOTHING for Detail.** The
  qualifier-height theory is DEAD: h1000dp → h2000dp, identical 3
  failures, identical messages. Either the @Config qualifier does
  not control the compose test window height at all, or the display
  failure is not about window height. Do NOT retry taller
  qualifiers.

## Task-by-task outcome
- **Task 1 (re-apply):** proven again — PreviewTest 5/5,
  AccessibilityTest 4/4 (split + "Links, one per line"), zero
  NotFoundException in both attempts.
- **Task 2 (segments-4):** FIXED and PROVEN GREEN in attempt 2 —
  `onNodeWithTag("segments-4", useUnmergedTree =
  true).assertIsDisplayed()` holds; the List class passes whole.
  Do NOT re-apply the round-6 assertExists weakening.
- **Task 3 (Detail):** NOT solved. Proven this round: (i) the
  nodes exist (unmerged fetch finds them); (ii) the display check
  still fails at h1000dp AND h2000dp; (iii) the SegmentMap Column's
  `.semantics { contentDescription }` is confirmed in source
  (`SegmentMap.kt`, Column modifier) but is NOT the merge culprit
  for the display failure — the fetch succeeds, the display check
  does not. The range labels ("0 B–1.0 MiB", "7.0 MiB–8.0 MiB",
  "2.0 MiB / 8.0 MiB (25%)") were never reached in either attempt
  (the desc assertion fails first), so event delivery of the
  segmentRanges to the screen remains UNPROVEN. No production
  defect was found in this round.
- **Unexplained timing datum:** the eight-connection test took
  **13.379 s** in attempt 2, vs **0.348 s** in round 6 attempt 2
  with the same advanceTimeBy(1000) pump. Differences: h2000dp vs
  h1000dp, and useUnmergedTree=true on the assertions (vs plain
  assertIsDisplayed in round 6). The long idle wait is back and
  its cause is unknown — flag for round 8, do not guess.

## Exact commands / files changed (ALL REVERTED — tree is back to its pre-attempt state)
- Attempt commands: fresh harness restart before each attempt
  (logs `gate-fd-round7-harness.log`, `gate-fd-round7-harness2.log`,
  both 200), then `sandbox/run-build.sh
  :feature-downloads:testDebugUnitTest` with
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864`.
- Changed (both attempts, then reverted): `fd-test-res.ap_`
  (288-entry build, restored from saved `fd-test-res-201.ap_`);
  `test_config.properties` (288-entry comment, rewritten verbatim
  to the round-2 version from the saved copy
  `logs/gate-fd-round7-test-config-round2.txt`); `PreviewTest.kt`
  (advanceTimeBy(600) + comment); `AccessibilityTest.kt` (split +
  "Links, one per line"); `DownloadDetailTest.kt` (@Config +
  Config import + advanceTimeBy(1000) pump in setContent() +
  useUnmergedTree on 6 assertions); `DownloadsListTest.kt`
  (@Config + Config import + onAllNodesWithText / assertCountEquals
  imports + "1.0 MB/s" count fix + segments-4 useUnmergedTree +
  "Done" count fix in attempt 2).
- Revert verified: grep for "288|w360dp|h2000dp|advanceTimeBy|
  Links, one per line|assertExists|waitForIdle|useUnmergedTree|
  round 7" across all 6 changed files returns NOTHING;
  AccessibilityTest back to 3 @Test with "Add downloads" (1
  occurrence); DetailTest back to 3 @Test; `.ap_` 16,107 bytes /
  201 strings; test_config head is the round-2 version;
  DownloadsListTest assertions back to the originals (:348/349/351).
  (One revert check mid-sequence briefly showed stale residue
  because it ran concurrently with the last edit — the re-run after
  all edits completed is clean; the concurrent read is not evidence
  of a bad revert.)
- No production code touched. No proof.md / tasks.md / PHASES.md /
  MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable)
- `specs/009-phase-3-ui/logs/gate-fd-round7-attempt1.log` (BUILD
  FAILED 2m 15s — 76/80).
- `specs/009-phase-3-ui/logs/gate-fd-round7-attempt2.log` (BUILD
  FAILED 2m 5s — 77/80).
- `specs/009-phase-3-ui/logs/gate-fd-round7-harness.log`,
  `gate-fd-round7-harness2.log` (fresh harness restarts, both 200).
- `specs/009-phase-3-ui/logs/gate-fd-round7-test-config-round2.txt`
  (verbatim round-2 test_config.properties, for exact reverts).
- `specs/009-phase-3-ui/logs/gate-fd-round7-attempt2-DownloadDetailTest.kt`,
  `gate-fd-round7-attempt2-DownloadsListTest.kt`,
  `gate-fd-round7-attempt2-AccessibilityTest.kt`,
  `gate-fd-round7-attempt2-PreviewTest.kt` (the attempt-2 file
  versions, recovered from the sandbox-test rsync copy — re-apply
  from these, do not reconstruct).
- `specs/009-phase-3-ui/logs/gate-fd-round7-report.md` (this file).

## What remains for the next round (recommendations, not attempts)
1. Re-apply in ONE shot (all proven, now including the two List
   fixes proven GREEN in attempt 2): 288-entry fixture,
   PreviewTest advanceTimeBy(600), AccessibilityTest split +
   "Links, one per line" (linksText stays ""), @Config on both
   classes (h1000dp is enough for List; Detail's qualifier value
   no longer matters — see 2), List "1.0 MB/s" count fix,
   segments-4 useUnmergedTree=true, List "Done" count fix, Detail
   advanceTimeBy(1000) pumps. Start from the saved
   `gate-fd-round7-attempt2-*.kt` files in logs/ (Detail's
   @Config there is h2000dp — harmless, but the value is
   unproven either way).
2. Detail display: STOP guessing at viewport height — h2000dp
   changed nothing. FIRST read the implementation of
   `SemanticsNode.isDisplayed` (androidx.compose.ui, resolved ui
   AAR, javap) and learn exactly what it checks (bounds
   intersection? clipping? transparency?). The next diagnosis must
   start from that implementation, not from another qualifier.
3. If the implementation says the check is bounds-based, try a
   calibrated manual swipe via `performTouchInput` on a VISIBLE
   node (e.g. the "file.bin" filename Text) to scroll the Card
   into view, then assert — if the swipe makes the nodes
   displayed, it is scroll-position; if not, fetch the nodes'
   boundsInRoot via `fetchSemanticsNode` into a JUnit failure
   message (println does not survive). Do NOT use `performScrollTo`
   (round 3, known-bad). Do NOT use `onRoot`/`printToString`
   (do not exist in ui-test 1.11.0).
4. Investigate the 13.379 s eight-connection time (round 6: 0.348 s
   with the same pump) — the long idle wait is back; find whether
   the h2000dp qualifier or the unmerged fetch causes it.
5. The range labels still need proving once the desc assertion
   passes: "0 B–1.0 MiB" / "7.0 MiB–8.0 MiB" / "2.0 MiB /
   8.0 MiB (25%)" were never reached in this round.
6. Task 1 (assertExists vs assertIsDisplayed) stays settled
   (round 6, bytecode): identical fetch path; "not displayed"
   conflates absent-from-merged-tree with present-but-hidden —
   attempt 1 proved the Detail nodes are the present-but-hidden
   case (found via unmerged tree, display check fails).

## Gate status
- `:feature-downloads:testDebugUnitTest` NOT green: **77/80**
  (attempt 2), best count yet (76 in rounds 3–6). List class
  fully green; 3 Detail failures remain, all "is not displayed"
  with the nodes proven present.
- `:app:testDebugUnitTest` still blocked behind fd per protocol
  (not run). No proof.md. Tick counts unchanged: 119/264
  (009: 82/112, 010: 37/152). Harness left running and alive
  (200 on `/__harness/connections`, fresh restart before
  attempt 2).
