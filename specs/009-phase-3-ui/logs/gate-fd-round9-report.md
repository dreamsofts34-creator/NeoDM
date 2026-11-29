# Round-9 fix report — `:feature-downloads:testDebugUnitTest` (81 tests)

Date: 2026-11-28. Agent: round 9. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Attempt 1: 77/81.
Attempt 2: 77/81 — the 3 remaining failures are all in
DownloadDetailTest (plus the probe test, which fails by design).
Both attempts spent. Tree reverted to its pre-attempt state
(verified below).** Read `gate-fd-round8-report.md` first
(rounds 0–8).

## Actual starting tree state (verified — round 8's revert claim was TRUE)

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

## Task 1 — re-apply in one shot (verified before attempt 1)

- 288-entry `.ap_` copied back (22,635 bytes, verified).
  `test_config.properties` comment updated to the 288 version
  (functional lines unchanged — same filename).
- PreviewTest `advanceTimeBy(600)`; AccessibilityTest split into two
  @Test methods + "Links, one per line" (linksText stays "");
  `@Config(w360dp-h1000dp)` on both classes (h1000dp — h2000dp is
  dead); List "1.0 MB/s" count fix + segments-4
  useUnmergedTree=true + List "Done" count fix; Detail
  `advanceTimeBy(1000)` pump after setContent + useUnmergedTree on
  the 6 Detail assertions. The swipe is NOT part of the re-apply
  (round 8: changed nothing). Started from the saved
  `gate-fd-round8-attempt2-DownloadDetailTest.kt`, with
  `scrollCardIntoView` + its 3 call sites removed and the round-8
  probe replaced by probe v3.

## Per-attempt results

### Attempt 1 (log `gate-fd-round9-attempt1.log`, BUILD FAILED 2m 23s)

- **81 tests / 77 pass / 4 fail / 0 errors** (fresh XMLs).
  Zero `Resources$NotFoundException` — resource cascade stays CLOSED.
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `DownloadDetailTest eight-connection` — desc "Segment map,
     2.0 MiB of 8.0 MiB downloaded" is not displayed (12.942 s).
  2. `DownloadDetailTest unknown length` — "4.9 KiB downloaded"
     is not displayed (0.537 s).
  3. `DownloadDetailTest paused` — "120.6 KiB downloaded" is not
     displayed (0.432 s).
  4. `round 9 probe v3` — fails BY DESIGN (20.935 s). Message (the
     data):
     `PROBEv3 density=1.0 display=360x1000 earlyFound=false
     earlyErr=AssertionError: desc / Reason: Expected exactly '1'
     node but could not find any node that satisfies:
     (ContentDescription = 'Segment map, 2.0 MiB of 8.0 MiB
     downloaded') / earlyMergedFound=false earlyMergedErr=
     AssertionError: descM / (same "could not find any node") /
     waited=false waitErr=ComposeTimeoutException: Condition still
     not satisfied after 20000 ms / lateFound=false lateErr=
     AssertionError: desc / (same "could not find any node") /
     late root=null win=null placed=null / file root=
     Rect.fromLTRB(44.0, 76.0, 344.0, 112.0) win=
     Rect.fromLTRB(44.0, 132.0, 344.0, 168.0) placed=true /
     status root=Rect.fromLTRB(16.0, 132.0, 24.0, 224.0) ...
     placed=true`
- **Probe v3's paradox:** the desc node was NOT FOUND at ~1 s
  after setContent (both trees, exception recorded verbatim),
  AND `waitUntil` (20 s, collection fetch) NEVER saw it — yet
  the eight-connection test's plain single fetch in the SAME run
  FINDS it after ~13 s ("is not displayed", not "could not
  find"). The early fetch + explicit `waitForIdle()` + `waitUntil`
  polling changed the flow somehow. Leading candidate recorded
  in the probe KDoc (UNPROVEN): `waitUntil`'s condition fetch
  starves the recomposer — each poll's `waitForIdle` waits for a
  frame that only advances when `waitUntil`'s loop iterates
  (circular). Do NOT reuse `waitUntil` with a fetch inside the
  condition until this is understood.

### Attempt 2 (log `gate-fd-round9-attempt2.log`, BUILD FAILED 1m 59s)

- **81 tests / 77 pass / 4 fail / 0 errors** (fresh XMLs).
  Zero `Resources$NotFoundException`.
- Changes vs attempt 1: probe v3 replaced by probe v4 (replicates
  the eight-connection flow EXACTLY — no explicit `waitForIdle`,
  no early fetch, no `waitUntil`).
- All 4 failures (exact, from fresh JUnit XMLs):
  1. `eight-connection` — desc "is not displayed" (12.798 s).
  2. `unknown length` — "4.9 KiB downloaded" is not displayed
     (0.410 s).
  3. `paused` — "120.6 KiB downloaded" is not displayed
     (0.293 s).
  4. `round 9 probe v4` — fails BY DESIGN (0.625 s). Message:
     `PROBEv4 density=1.0 display=360x1000 fetchClockMs=0
     fetchWallMs=6 descFound=false fetchErr=AssertionError: desc
     / Reason: Expected exactly '1' node but could not find any
     node that satisfies: (ContentDescription = 'Segment map,
     2.0 MiB of 8.0 MiB downloaded') / desc root=null win=null
     placed=null / mergedFound=false mergedErr=AssertionError:
     descM / (same "could not find any node") / pctFound=false
     pctErr=AssertionError: pct / Reason: Expected exactly '1'
     node but could not find any node that satisfies: (Text ...
     contains '2.0 MiB / 8.0 MiB (25%)') / pct root=null win=null
     placed=null`

## What probe v4 PROVES (the decisive finding of this round)

- **The same fetch behaves differently in two tests of the same
  run, with identical seed / event / setContent.** Probe v4's
  single unmerged `fetchSemanticsNode` returned in **6 ms**
  (fetchClockMs=0, fetchWallMs=6) with NOTHING found — not even
  the pct text. Eight-connection's single unmerged fetch (the
  `assertIsDisplayed` on the same desc node) took **~13 s** and
  FOUND the node. The only procedural differences between the
  two flows: (a) probe v4 reads `displayMetrics` via
  `ApplicationProvider` between setContent and the fetch;
  (b) probe v4 uses `fetchSemanticsNode` directly, eight-
  connection uses `assertIsDisplayed`; (c) test execution order
  (eight-connection ran first in the XML order, probe v4 second).
- **The 6 ms fetch did NOT spin.** Whatever makes the
  eight-connection fetch take ~13 s did not happen in probe v4.
  Round 8's "14 s correlates with useUnmergedTree fetches" is
  now REFUTED as a general rule — this unmerged fetch took 6 ms.
  The 13 s must come from something the `assertIsDisplayed`
  path does that the bare `fetchSemanticsNode` path does not —
  or from execution order / shared static state. **Round 10 must
  javap-verify whether `fetchSemanticsNode` calls `waitForIdle`
  at all** (round 8 claimed it does, via `fetchSemanticsNodes`
  → `getAllSemanticsNodes` → `waitForIdle` — if that claim is
  wrong, everything unifies: the bare fetch sees the
  pre-settle tree (no Card content yet), while
  `assertIsDisplayed`'s internal `waitForIdle` drives the
  settle (13 s) and then finds the node).
- **The pct text was NOT FOUND either** in probe v4 — but the
  same `Text(progressText)` IS found (fast, "not displayed") in
  unknown-length / paused. So at probe v4's fetch time (~0.6 s
  after setContent) the Card content is genuinely absent from
  the tree, while at unknown-length's fetch time (~0.4 s) the
  progress Text is present. The flows differ only in the seed /
  event (segmentRanges + known total vs no ranges + null total),
  the displayMetrics read, fetch-vs-assert, and execution order.
- **Two separate open issues, unchanged:** (a) late appearance
  of the Card content in the semantics tree (timing-dependent
  presence — the desc node and pct text are missing early);
  (b) even when found after the ~13 s settle, `isDisplayed` is
  STILL false — the bounds AFTER settle are STILL unknown,
  because neither probe fetched bounds after a successful
  settle. Probe v4 was supposed to be that fetch; it found
  nothing, so the bounds question is still open.

## Timing data (eight-connection desc fetch, by round)

- Round 6 attempt 2 (merged assert, no unmerged): 0.348 s.
- Round 7 attempt 2 (h2000dp, unmerged): 13.379 s.
- Round 8 attempt 1 (h1000dp, unmerged): 14.96 s.
- Round 8 attempt 2 (h1000dp, unmerged + swipe): 14.052 s.
- Round 9 attempt 1 (h1000dp, unmerged): 12.942 s.
- Round 9 attempt 2 (h1000dp, unmerged): 12.798 s.
- Round 9 probe v4 (h1000dp, unmerged bare fetch): 0.006 s,
  not found.
- The ~13 s is stable across rounds 7–9 for the
  `assertIsDisplayed` path only. The bare-fetch 6 ms is new.

## Exact commands / files changed (ALL REVERTED — tree is back to its pre-attempt state)

- Attempt commands: fresh harness restart before each attempt
  (logs `gate-fd-round9-harness.log`, `gate-fd-round9-harness2.log`,
  both 200), then `sandbox/run-build.sh
  :feature-downloads:testDebugUnitTest` with
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864`.
- Changed (both attempts, then reverted): `fd-test-res.ap_`
  (288-entry, restored from saved `fd-test-res-201.ap_`);
  `test_config.properties` (288 comment, rewritten verbatim to
  the round-2 version from the saved copy
  `logs/gate-fd-round7-test-config-round2.txt`);
  `PreviewTest.kt` (advanceTimeBy(600));
  `AccessibilityTest.kt` (split + "Links, one per line");
  `DownloadDetailTest.kt` (@Config h1000dp + advanceTimeBy(1000)
  pump + useUnmergedTree on 6 assertions + probe v3 in attempt 1,
  probe v4 in attempt 2 — started from the saved
  `gate-fd-round8-attempt2-DownloadDetailTest.kt`, swipe removed);
  `DownloadsListTest.kt` (@Config + "1.0 MB/s" count fix +
  segments-4 useUnmergedTree + "Done" count fix).
- Revert verified: grep for `288|w360dp|h2000dp|advanceTimeBy|
  Links, one per line|assertExists|waitForIdle|useUnmergedTree|
  round 7|round 8|round 9|performTouchInput|swipe|
  scrollCardIntoView|PROBE|fetchSemanticsNode` across all 4 test
  files returns NOTHING except the pre-existing
  `fetchSemanticsNodes()` call in `AccessibilityTest.kt:47`
  (`assertEveryClickableIsLabelled`, original code — not a
  residue); AccessibilityTest back to 3 @Test with "Add downloads"
  (1 occurrence); DetailTest back to 3 @Test; DownloadsListTest
  8 @Test; PreviewTest 5 @Test; `.ap_` 16,107 bytes / 201 strings;
  test_config is the round-2 version verbatim (diff clean).
  The AccessibilityTest revert re-merges the two split methods
  into the original single TalkBack test (two setContent calls,
  "Add downloads" assertion) — the original's known-broken shape,
  restored as it was.
- No production code touched. No proof.md / tasks.md /
  PHASES.md / MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable)

- `specs/009-phase-3-ui/logs/gate-fd-round9-attempt1.log` (BUILD
  FAILED 2m 23s — 77/81).
- `specs/009-phase-3-ui/logs/gate-fd-round9-attempt2.log` (BUILD
  FAILED 1m 59s — 77/81).
- `specs/009-phase-3-ui/logs/gate-fd-round9-harness.log`,
  `gate-fd-round9-harness2.log` (fresh harness restarts, both 200).
- `specs/009-phase-3-ui/logs/gate-fd-round9-attempt2-DownloadDetailTest.kt`
  (the attempt-2 file version, with probe v4 — re-apply from
  this, do not reconstruct). PreviewTest / AccessibilityTest /
  DownloadsListTest are unchanged from round 7's saved attempt-2
  versions.
- `specs/009-phase-3-ui/logs/gate-fd-round9-report.md` (this file).

## What remains for the next round (recommendations, not attempts)

1. Re-apply in ONE shot (all proven): 288-entry fixture,
   PreviewTest advanceTimeBy(600), AccessibilityTest split +
   "Links, one per line" (linksText stays ""), @Config on both
   classes (h1000dp), List "1.0 MB/s" count fix, segments-4
   useUnmergedTree=true, List "Done" count fix, Detail
   advanceTimeBy(1000) pumps. Start from the saved
   `gate-fd-round9-attempt2-DownloadDetailTest.kt` — do not
   reconstruct. (The swipe is NOT part of the re-apply: it
   changed nothing and the window is 1000dp.)
2. **Isolate the 6 ms vs 13 s fetch discrepancy FIRST** — it is
   now the key question, and it decides the probe design. Four
   candidate variables, test them one at a time (each as a
   probe that fails by design and reports in its message):
   (a) `fetchSemanticsNode` vs `assertIsDisplayed` — javap the
   ui-test 1.11.0 AAR: does `fetchSemanticsNode` call
   `waitForIdle` at all? If it does NOT, the bare fetch is
   simply too early and probe v5 must use the assert path (or
   an explicit `waitForIdle` before the bare fetch) to reach
   the settled tree.
   (b) The `displayMetrics` read between setContent and fetch —
   drop it from probe v5 and see if the fetch spins 13 s.
   (c) Test execution order — run the probe's fetch as the FIRST
   test of the class vs after eight-connection; record whether
   the 13 s follows the order or the test.
   (d) The segmentRanges event — run the probe with the
   unknown-length seed/event (no ranges, null total) and see
   whether the pct text is found fast, as in unknown-length.
3. Probe v5 (after the isolation): replicate the
   eight-connection flow EXACTLY, but with the assert path (or
   explicit `waitForIdle` first), then fetch `boundsInRoot` /
   `boundsInWindow` / `isPlaced` AFTER the node is found. That
   decides: empty bounds (clipping — inspect what clips the
   Card content: Surface clip? verticalScroll clip?) vs normal
   bounds in-window (then re-examine `isPlaced` ancestors / the
   Espresso root check) vs still-not-found.
4. Do NOT reuse `waitUntil` with a fetch inside the condition
   (round 9, unproven circular-starvation candidate). Do NOT
   retry swipes or taller qualifiers — both are dead (window
   360x1000 @ density 1.0). Do NOT use `performScrollTo`
   (round 3, known-bad). Do NOT use `onRoot` / `printToString`
   (do not exist in ui-test 1.11.0). Do NOT use `swipeUp`
   (does not exist — generic `swipe` only).
   `composeRule.activity` does NOT exist on
   `ComposeContentTestRule` — use `displayMetrics` from the
   application context. `SemanticsNode.layoutInfo` IS nullable
   — keep `?.isPlaced`.
5. The range labels ("0 B–1.0 MiB" / "7.0 MiB–8.0 MiB" /
   "2.0 MiB / 8.0 MiB (25%)") still need proving once the desc
   assertion passes. Budget the ~13 s unmerged first-fetch
   settle cost on the assert path.
6. No production defect was found this round.

## Gate status

- `:feature-downloads:testDebugUnitTest` NOT green: **77/81**
  (attempt 2; 80 real tests + the probe, which fails by design).
  3 Detail failures remain, all "is not displayed"; the List
  class is fully green. Best count remains 77/80 (round 7
  attempt 2, without the probe test).
- `:app:testDebugUnitTest` still blocked behind fd per protocol
  (not run). No proof.md. Tick counts unchanged: 119/264
  (009: 82/112, 010: 37/152). Harness left running and alive
  (200).
