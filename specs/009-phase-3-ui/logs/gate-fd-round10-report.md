# Round-10 fix report — `:feature-downloads:testDebugUnitTest` (81 tests)

Date: 2026-11-28. Agent: round 10. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Attempt 1: 77/81.
Attempt 2: 77/81 — the 3 remaining failures are all in
DownloadDetailTest (plus the probe test, which fails by design).
Both attempts spent. Tree reverted to its pre-attempt state
(verified below).** Read `gate-fd-round9-report.md` first
(rounds 0–9).

## Actual starting tree state (verified — round 9's revert claim was TRUE)

- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  = 16,107 bytes, 201 strings (the 201-entry fixture).
  `test_config.properties` = the round-2 version (head "# Build System
  API properties for Robolectric 4.18 (gate fix 2026-11-28," / "#
  round 2)."). PreviewTest had NO advanceTimeBy. AccessibilityTest had
  the single "Add downloads" test (3 @Test methods total).
  DownloadDetailTest had 3 @Test methods. NO @Config qualifier, NO
  assertExists / waitForIdle / useUnmergedTree anywhere. Harness
  alive (200).
- Note: `DiagnosticsTest.kt` (Nov 27) is pre-existing and contains its
  own "PROBE_FAILED" string — it is NOT round residue; left alone.
  `AddDownloadTest.kt` has pre-existing `waitUntil` calls on
  viewmodel state — also not residue; left alone.

## Task 2(a) — the 6 ms vs 13 s discrepancy: SETTLED (javap, ui-test 1.11.0)

Question: does `fetchSemanticsNode` call `waitForIdle` at all?
Answer: **both paths execute the IDENTICAL fetch, including the
identical idle wait. Round 9's leading candidate is REFUTED.**

Bytecode evidence (classes extracted at
`~/toolchain-scratch/fd-uitest/cj`, from the resolved ui-test
1.11.0 AAR):

- `SemanticsNodeInteraction` contains ZERO occurrences of
  `waitForIdle`/`awaitIdle` in its own bytecode — the idle wait
  lives one layer down, not in the fetch methods.
- `fetchSemanticsNode(selector)` →
  `fetchOneOrThrow$default(interaction, selector, false, mask=2, null)`
  → mask bit 2 sets `isInTree = true` → `fetchOneOrThrow(selector,
  true)` → `fetchSemanticsNodes$ui_test(true, selector, true)`.
- `checkIsDisplayed` (the `assertIsDisplayed` path) →
  `fetchSemanticsNodes$ui_test$default(interaction, true, null,
  false, mask=6, null)` → mask bits fill selector=null,
  isInTree=true → `fetchSemanticsNodes$ui_test(true, null, true)`.
- `fetchSemanticsNodes$ui_test` → `TestOwnerKt.getAllSemanticsNodes(
  owner, true, useUnmergedTree-field, true, fn)` →
  `getRoots(true)` → `AndroidComposeUiTestEnvironment.waitForIdle(
  true)` → `waitForComposeRoots(registry, true)` (CountDownLatch
  await **2 s** if no roots are registered yet; 500 ms if the
  boolean were false) + `IdlingStrategy.runUntilIdle()` +
  `throwPendingException()` + `waitForNextChoreographerFrame()`.
- So round 8's claim "every fetch calls waitForIdle first" is
  CORRECT (via `getRoots`), and round 9's candidate ("the bare
  fetch skips waitForIdle") is WRONG. The 6 ms vs 13 s difference
  is a STATE difference at fetch time, not an implementation
  difference. The remaining candidates after this round are
  (b) displayMetrics read — EXONERATED below — and (c) execution
  order / first-test state — CONFIRMED below.

## The checkIsDisplayed insight — reinterprets ALL prior rounds

`AndroidAssertions_androidKt.checkIsDisplayed` bytecode: after the
fetch it does `getSelectedNodes().isEmpty()` → **return false**.
So `assertIsDisplayed` throws "is not displayed" BOTH when the
node is present-but-hidden AND when the node is ABSENT (empty
selection). **"Is not displayed" does NOT prove the node was
found.** Every round 3–9 reading of the Detail failures as "nodes
present but not displayed" is therefore UNSOUND — the node may
have been absent all along. The only counter-evidence is round 7
attempt 1's probe claim that the nodes "ARE found" via
`fetchSemanticsNode` (which DOES throw "could not find any node"
when absent) — see the discrepancy flag below.

## Per-attempt results

### Attempt 1 (log `gate-fd-round10-attempt1.log`, BUILD FAILED 2m)

- **81 tests / 77 pass / 4 fail / 0 errors** (fresh XMLs, mtime
  10:23:46). Zero `Resources$NotFoundException` — resource
  cascade stays CLOSED. XML testcase order: eight-connection,
  probe, unknown, paused.
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `DownloadDetailTest eight-connection` — desc "Segment map,
     2.0 MiB of 8.0 MiB downloaded" is not displayed (13.145 s).
  2. `round 9 probe v4 - desc bounds via eight-connection flow`
     (probe v5, fails BY DESIGN, 0.81 s). Message (the data):
     `PROBEv5 bareMs=14 bareFound=false bareErr=AssertionError:
     desc / Reason: Expected exactly '1' node but could not find
     any node that satisfies: (ContentDescription = 'Segment map,
     2.0 MiB of 8.0 MiB downloaded' (ignoreCase: false)) /
     assertMs=4 assertOutcome=not-displayed assertErr=
     AssertionError: Assert failed: The component with
     ContentDescription = 'Segment map, 2.0 MiB of 8.0 MiB
     downloaded' (ignoreCase: false) is not displayed! desc2
     root=null win=null placed=null pctFound=false pctErr=
     AssertionError: pct / Reason: Expected exactly '1' node but
     could not find any node that satisfies: (Text + InputText +
     EditableText contains '2.0 MiB / 8.0 MiB (25%)'
     (ignoreCase: false)) / pct root=null win=null placed=null`
  3. `DownloadDetailTest unknown length` — "4.9 KiB downloaded"
     is not displayed (0.456 s).
  4. `DownloadDetailTest paused` — "120.6 KiB downloaded" is not
     displayed (0.359 s).
- Probe v5 kept the probe-v4 method name on purpose (JUnit 4
  DEFAULT order is name-hash based) and dropped the
  displayMetrics read — the ONLY procedural change vs probe v4.

### Attempt 2 (log `gate-fd-round10-attempt2.log`, BUILD FAILED 1m 57s)

- **81 tests / 77 pass / 4 fail / 0 errors** (fresh XMLs).
  Zero `Resources$NotFoundException`. XML testcase order:
  probe v6, eight-connection, paused, unknown — NAME_ASCENDING
  worked; the probe ran FIRST.
- Changes vs attempt 1: probe v5 replaced by probe v6
  (`aaa round 10 probe v6 - first unmerged fetch cost and desc
  bounds`, sorts first alphabetically) + `@FixMethodOrder(
  MethodSorters.NAME_ASCENDING)` on the class. Everything else
  identical (same re-apply).
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `aaa round 10 probe v6` (fails BY DESIGN, 14.158 s).
     Message (the data):
     `PROBEv6 fileMs=79 fileFound=true fileErr=null assertMs=11
     assertOutcome=not-displayed assertErr=AssertionError:
     Assert failed: The component with ContentDescription =
     'Segment map, 2.0 MiB of 8.0 MiB downloaded' (ignoreCase:
     false) is not displayed! desc2 root=null win=null
     placed=null pctFound=false pctErr=AssertionError: pct /
     Reason: Expected exactly '1' node but could not find any
     node that satisfies: (Text + InputText + EditableText
     contains '2.0 MiB / 8.0 MiB (25%)' (ignoreCase: false)) /
     pct root=null win=null placed=null`
  2. `DownloadDetailTest eight-connection` — desc "is not
     displayed" (**0.436 s** — was 13.145 s when it ran first).
  3. `DownloadDetailTest paused` — "120.6 KiB downloaded" is not
     displayed (0.423 s).
  4. `DownloadDetailTest unknown length` — "4.9 KiB downloaded"
     is not displayed (0.372 s).

## What the probes PROVE (decisive findings)

1. **Variable (b) displayMetrics is EXONERATED.** Probe v5
   dropped the read; the bare fetch took 14 ms (vs 6 ms with
   the read in probe v4) and still found nothing. The read does
   not cause the fast fetch.
2. **The assert path does NOT inherently take 13 s.** Probe v5's
   assert took 4 ms; probe v6's assert took 11 ms. The 13 s is
   not a property of `assertIsDisplayed` vs `fetchSemanticsNode`.
3. **The ~13 s follows EXECUTION ORDER (CONFIRMED).** It moved
   with whichever test ran FIRST in the class: eight-connection
   13.145 s when first (attempt 1) → 0.436 s when second
   (attempt 2); probe v6 14.158 s when first (attempt 2). The
   remaining ~14 s in the first test is spent BEFORE the first
   fetch (probe v6's fetches total 79 + 11 ms of its 14.158 s)
   — i.e. in the first test's `setContent()` / rule setup /
   first `waitForIdle` (first composition, first choreographer
   frame), not in any fetch. Round 8's "14 s correlates with
   useUnmergedTree fetches" is now fully refuted; h2000dp was
   already exonerated in round 8. Budget ~14 s for the first
   test of the class in future rounds; it is a setup cost, not
   a test defect.
4. **The Card content is ABSENT from the semantics tree — not
   late, not hidden: absent.** In BOTH attempts, after the
   settle (including the 14 s first-test settle in attempt 2),
   the desc node and the pct text were NOT FOUND by bare
   fetches in either tree (desc2 root=null win=null placed=null;
   pctFound=false), while "file.bin" IS found (79 ms, round 8
   also found file/status with normal bounds). The range labels
   ("0 B–1.0 MiB" / "7.0 MiB–8.0 MiB") were never reached.
   The bounds-after-settle question is therefore MOOT in its
   current form — there are no bounds to fetch because the node
   is not in the tree. Timing, viewport, scroll, and
   unmerged-tree theories are all dead for the Detail nodes;
   the remaining question is structural: why is the Card
   subtree missing from the semantics tree while the header
   (same Column, same composition, row non-null) is present?
   Note the event-delivery question is also moot for the desc/pct
   TEXT: with event=null the row fallback yields the identical
   strings ("Segment map, 2.0 MiB of 8.0 MiB downloaded",
   "2.0 MiB / 8.0 MiB (25%)"), so the nodes should exist
   regardless of the event.
5. **Task 1 re-apply holds:** PreviewTest 5/5, AccessibilityTest
   4/4, List class fully green in both attempts; zero
   NotFoundException in both attempts. The 3 Detail failures
   are the entire remaining gap (80 real tests: 77 pass).

## Discrepancy flag — round 7 vs rounds 8–10

Round 7 attempt 1's probe claimed the three Detail nodes "ARE
found when fetched with useUnmergedTree=true". Probes v3, v4,
v5, v6 (rounds 9–10) ALL report the desc node NOT FOUND, in
both trees, with the fetch exception recorded verbatim — and
round 8's probe also found it missing at ~0.6 s. The weight of
evidence (4 probes, consistent not-found, plus the
checkIsDisplayed empty-selection insight above, which explains
how "is not displayed" was misread as "found") now favors
ABSENT. Round 7's probe answer should be treated as
unreliable until re-proven; do not cite it as "nodes exist".
Possible explanations (unproven): round 7's probe fetched a
different node, or read state after a different settle path.

## Exact commands / files changed (ALL REVERTED — tree is back to its pre-attempt state)

- Attempt commands: fresh harness restart before each attempt
  (logs `gate-fd-round10-harness.log`, `gate-fd-round10-harness2.log`,
  both 200), then `sandbox/run-build.sh
  :feature-downloads:testDebugUnitTest` with
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864`.
- Task 2(a) javap: classes at `~/toolchain-scratch/fd-uitest/cj`
  (extracted in round 8 from the resolved ui-test 1.11.0 AAR);
  `javap -classpath cj -c -p` on `SemanticsNodeInteraction`,
  `TestOwnerKt`, `AndroidAssertions_androidKt`, `AssertionsKt`,
  `AndroidComposeUiTestEnvironment$AndroidTestOwner`,
  `AndroidComposeUiTestEnvironment`,
  `ComposeRootRegistry_androidKt`.
- Changed (both attempts, then reverted): `fd-test-res.ap_`
  (288-entry, restored from saved `fd-test-res-201.ap_`);
  `test_config.properties` (288 comment, rewritten verbatim to
  the round-2 version from the saved copy
  `logs/gate-fd-round7-test-config-round2.txt`);
  `PreviewTest.kt` (advanceTimeBy(600));
  `AccessibilityTest.kt` (split + "Links, one per line");
  `DownloadDetailTest.kt` (@Config h1000dp + advanceTimeBy(1000)
  pump + useUnmergedTree on 6 assertions + probe v5 in attempt 1,
  probe v6 + `@FixMethodOrder(NAME_ASCENDING)` in attempt 2 —
  started from the saved
  `gate-fd-round9-attempt2-DownloadDetailTest.kt`, swipe removed);
  `DownloadsListTest.kt` (@Config + "1.0 MB/s" count fix +
  segments-4 useUnmergedTree + "Done" count fix).
- Revert verified: grep for `288|w360dp|h2000dp|advanceTimeBy|
  Links, one per line|assertExists|waitForIdle|useUnmergedTree|
  round 7|round 8|round 9|round 10|performTouchInput|swipe|
  scrollCardIntoView|PROBE|fetchSemanticsNode|FixMethodOrder|
  MethodSorters|aaa round` across all 4 test files returns
  NOTHING except the pre-existing `fetchSemanticsNodes()` call in
  `AccessibilityTest.kt:47` (`assertEveryClickableIsLabelled`,
  original code — not a residue); AccessibilityTest back to 3
  @Test with "Add downloads" (1 occurrence); DetailTest back to
  3 @Test; DownloadsListTest 8 @Test; PreviewTest 5 @Test;
  `.ap_` 16,107 bytes / 201 strings; test_config is the round-2
  version verbatim (diff clean). List asserts restored to plain
  `onNodeWithText(...).assertIsDisplayed()` ("1.0 MB/s", "Done")
  and `onNodeWithTag("segments-4").assertIsDisplayed()`; Detail
  asserts restored plain (desc multi-line call, "0 B–1.0 MiB",
  "7.0 MiB–8.0 MiB", "2.0 MiB / 8.0 MiB (25%)",
  "4.9 KiB downloaded", "120.6 KiB downloaded").
  The revert was done by exact inverse edits (no pristine copy
  exists — lane snapshots in `~/toolchain-scratch/lane-*-build`
  are mid-lane states, not the pre-gate state; the inverse was
  verified by the grep + counts above, and the AccessibilityTest
  merge was checked against the lane-b diff, which shows the
  original single-test shape).
- No production code touched. No proof.md / tasks.md /
  PHASES.md / MEMORY.md edits. No GitHub / CI. Harness left
  running and alive (200).

## Files saved in logs/ (durable)

- `specs/009-phase-3-ui/logs/gate-fd-round10-attempt1.log` (BUILD
  FAILED 2m — 77/81).
- `specs/009-phase-3-ui/logs/gate-fd-round10-attempt2.log` (BUILD
  FAILED 1m 57s — 77/81).
- `specs/009-phase-3-ui/logs/gate-fd-round10-harness.log`,
  `gate-fd-round10-harness2.log` (fresh harness restarts, both 200).
- `specs/009-phase-3-ui/logs/gate-fd-round10-attempt2-DownloadDetailTest.kt`
  (the attempt-2 file version, with probe v6 + FixMethodOrder —
  re-apply from this, do not reconstruct). PreviewTest /
  AccessibilityTest / DownloadsListTest are unchanged from round
  7's saved attempt-2 versions.
- `specs/009-phase-3-ui/logs/gate-fd-round10-report.md` (this file).

## What remains for the next round (recommendations, not attempts)

1. Re-apply in ONE shot (all proven) from the saved
   `gate-fd-round10-attempt2-DownloadDetailTest.kt` — do not
   reconstruct. (The swipe is NOT part of the re-apply: it
   changed nothing and the window is 1000dp.)
2. **The open question is now structural, not timing: why is
   the Card subtree absent from the semantics tree?** Probe v7
   should: (a) fetch ALL nodes — `onAllNodesWithText("MiB")`
   count + a node dump carried in the failure message — to
   establish exactly which Card texts exist vs not; (b) test
   whether a minimal Material3 Card renders its content into
   the tree in a scratch test (isolate Card/Surface vs plain
   Column); (c) check whether the outer `verticalScroll`
   Column or the Card's clip hides semantics (fetch the Card
   itself by a stable handle first, then its children).
   Do NOT re-probe timing, viewport, scroll, or fetch-vs-assert
   — all settled this round.
3. Do NOT reuse `waitUntil` with a fetch in the condition
   (round 9, unproven circular-starvation candidate). Do NOT
   retry swipes or taller qualifiers — both are dead (window
   360x1000 @ density 1.0). Do NOT use `performScrollTo`
   (round 3, known-bad). Do NOT use `onRoot` / `printToString`
   (do not exist in ui-test 1.11.0). Do NOT use `swipeUp`
   (does not exist — generic `swipe` only).
   `composeRule.activity` does NOT exist on
   `ComposeContentTestRule` — use `displayMetrics` from the
   application context. `SemanticsNode.layoutInfo` IS nullable
   — keep `?.isPlaced`. Remember: `checkIsDisplayed` returns
   false on an EMPTY selection — "is not displayed" never
   proves a node was found; use `fetchSemanticsNode` (throws
   "could not find any node" when absent) to prove presence.
4. The range labels ("0 B–1.0 MiB" / "7.0 MiB–8.0 MiB" /
   "2.0 MiB / 8.0 MiB (25%)") still need proving once the desc
   node exists. Budget the ~14 s first-test setup cost.
5. No production defect was found this round — but the
   Card-absent finding is now the prime suspect: if the Card
   content is genuinely missing from the tree for a production
   reason (not a test artifact), it is a real defect; if it is
   a Robolectric semantics artifact, the test needs a different
   assertion strategy. Round 11 must decide which.

## Gate status

- `:feature-downloads:testDebugUnitTest` NOT green: **77/81**
  (attempt 2; 80 real tests + the probe, which fails by design).
  3 Detail failures remain, all "is not displayed" — now known
  to mean node-absent, not node-hidden; the List class is fully
  green. Best count remains 77/80 (round 7 attempt 2, without
  the probe test).
- `:app:testDebugUnitTest` still blocked behind fd per protocol
  (not run). No proof.md. Tick counts unchanged: 119/264
  (009: 82/112, 010: 37/152). Harness left running and alive.
