# Round-11 fix report — `:feature-downloads:testDebugUnitTest` (85 tests)

Date: 2026-11-28. Agent: round 11. Brief: max 2 attempts total,
single suite only. **Result: NOT green. Attempt 1: compile FAILED,
no test ran. Attempt 2: 85 tests / 80 pass / 5 fail.** Both attempts
spent. Tree reverted to its pre-attempt state (verified below).
Read `gate-fd-round10-report.md` first (rounds 0–10).

## Actual starting tree state (verified — round 10's revert claim was TRUE)

- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  = 16,107 bytes, 201 strings (the 201-entry fixture).
  `test_config.properties` = the round-2 version (diff clean vs
  `logs/gate-fd-round7-test-config-round2.txt`). PreviewTest had NO
  advanceTimeBy. AccessibilityTest had the single "Add downloads"
  test (3 @Test). DownloadDetailTest had 3 @Test. NO @Config, NO
  assertExists/waitForIdle/useUnmergedTree anywhere. Harness alive
  (200).
- Note: `DiagnosticsTest.kt` (Nov 27) is pre-existing and contains
  its own "PROBE_FAILED" string — it is NOT round residue; left
  alone. `AddDownloadTest.kt` has pre-existing `waitUntil` calls on
  viewmodel state — also not residue; left alone.

## THE DECISIVE FINDING — a REAL production bug (Task 2/3)

**`formatBytes` labels every size one unit too high.**
`feature-downloads/.../downloads/DownloadFormat.kt:8`:

```kotlin
internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()   // value starts in BYTES, unit = 0
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return "%.1f %s".format(value, units[unit])
}
```

Trace for 1 MiB (1,048,576 bytes): value 1048576.0 → /1024 = 1024.0
(unit 1) → /1024 = 1.0 (unit 2) → `units[2]` = **"GiB"** → "1.0 GiB".
The list starts at "KiB" but the value starts in bytes, so after the
first division the value is in KiB while the label is units[1] =
"MiB" — every size ≥ 1 KiB is labelled one unit too high (KiB→MiB,
MiB→GiB, GiB→TiB). The correct list is
`listOf("B", "KiB", "MiB", "GiB", "TiB")` (the `< 1024` early return
means "B" is never used as a label; it only fixes the indexing).

**Proof (probe v7, attempt 2, fresh XMLs):** the node dump shows
ALL 21 Text nodes present — including all 8 range labels, the pct
and the speed — but with GiB labels: "0 B–1.0 GiB", "1.0 GiB–2.0
GiB", …, "7.0 GiB–8.0 GiB", "2.0 GiB / 8.0 GiB (25%)", "1.0 GiB/s";
`mibMerged=0`, `mibUnmerged=0` (no node anywhere contains "MiB").
The contentDescription node also exists:
`allCdUnmerged=3` includes "Segment map, 2.0 GiB of 8.0 GiB
downloaded". "Host"/"example.com"/"Back"/"file.bin"/"RUNNING" all
found. **The Card subtree was never absent — the tests were looking
for MiB strings the production code never renders.** This RETIRES
the round 7–10 "Card absent" theory: rounds 8–10's probes searched
for MiB strings, so "not found" was a string mismatch, not an
absent subtree. (Round 7's probe claim that the nodes "ARE found"
remains unexplained — it fetched by contentDescription with the
MiB string, which cannot have matched; treat it as unreliable, as
round 10 already flagged.)

**Consequence for the 3 Detail failures** (all three are the same
bug, not three defects):
1. eight-connection — expects "Segment map, 2.0 MiB of 8.0 MiB
   downloaded" / "0 B–1.0 MiB" / "7.0 MiB–8.0 MiB" /
   "2.0 MiB / 8.0 MiB (25%)"; actual renders GiB throughout.
2. unknown length — expects "4.9 KiB downloaded"; actual renders
   "4.9 MiB downloaded" (5000 bytes → 4.9, unit 1 → "MiB").
3. paused — expects "120.6 KiB downloaded"; actual renders
   "120.6 MiB downloaded" (123456 bytes → 120.6, unit 1 → "MiB").

**The fix (NOT applied — both attempts spent; see round 12):**
one line in `DownloadFormat.kt:10`:
`listOf("KiB", "MiB", "GiB", "TiB")` →
`listOf("B", "KiB", "MiB", "GiB", "TiB")`.
Post-fix expectations (hand-traced): 2 MiB → "2.0 MiB", 8 MiB →
"8.0 MiB", 1 MiB → "1.0 MiB", 5000 B → "4.9 KiB", 123456 B →
"120.6 KiB", 0 B → "0 B" (unchanged). All three Detail tests plus
the scratch SegmentMap test then assert the strings the code
actually renders.

**The SAME off-by-one exists in four other copies** (identical
code, verified by reading — NOT proven by a test run; same fix):
- `app/.../debug/DebugDownloadScreen.kt:297` (the original — the
  downloads KDoc says it "mirrors" this one; the mirror faithfully
  copied the bug).
- `app/.../notifications/DownloadNotifications.kt:379`
  (`formatSpeed` at :392 uses it — notification speeds/sizes are
  also labelled one unit high; user-visible).
- `feature-browser/.../browser/MediaPanel.kt:208` (same pattern,
  `arrayOf` instead of `listOf`).
- `feature-downloads/.../ui/StorageScreen.kt:136` (private
  `formatSize`, `listOf("KiB", "MiB", "GiB")` — same off-by-one).
Blast radius of the DownloadFormat.kt fix: only `SegmentMap.kt`
and `DownloadDetailScreen.kt` import
`com.dreamsofts.neodm.downloads.formatBytes` (grep-verified); no
test anywhere asserts a buggy formatted value (grep for "GiB"/"MiB"
in test sources: only the correct Detail expectations + comments);
the List screen uses a different (decimal MB/GB) formatter and is
unaffected — it is green now and stays green.

## Per-attempt results

### Attempt 1 (log `gate-fd-round11-attempt1.log`, BUILD FAILED 1m 12s)
- **No test ran — compile failed** (`:feature-downloads:
  compileDebugUnitTestKotlin` FAILED). Errors (my errors, owned):
  1. `Unresolved reference 'fetchSemanticsNodes'` (import line 8)
     — `fetchSemanticsNodes()` is a MEMBER of
     `SemanticsNodeInteractionsCollection`, not a top-level
     function; no import exists. Fixed by dropping the import.
  2. `Unresolved reference 'getOrNull'` on `SemanticsConfiguration`
     (probe v7 `nodeText`) — `SemanticsConfiguration.getOrNull`
     does NOT exist in ui-test 1.11.0. (Corroborated: the
     pre-existing `AccessibilityTest.kt:50` comment already says
     "SemanticsConfiguration has no getOrNull".) Fixed with the
     get-operator in try/catch.
- The XMLs after this run were round-10 leftovers (81/4, probe v6)
  — the build log, not the XMLs, is truth when compile fails
  (stale-XML trap, caught again).

### Attempt 2 (log `gate-fd-round11-attempt2.log`, BUILD FAILED 2m 2s)
- **85 tests / 80 pass / 5 fail / 0 errors** (fresh XMLs).
  85 = 80 real fd tests + probe v7 (fails by design) + 4 scratch
  tests. Zero `Resources$NotFoundException` — resource cascade
  stays CLOSED. Failures (exact, from fresh JUnit XMLs):
  1. `CardSemanticsProbeTest segmentMap alone renders desc and
     labels` (0.155 s) — desc "Segment map, 2.0 MiB of 8.0 MiB
     downloaded" is not displayed (same GiB mismatch; the
     SegmentMap renders, the string differs).
  2. `DownloadDetailTest aaa round 11 probe v7` (13.855 s, fails BY
     DESIGN — the message IS the data): `PROBEv7 mibMerged=0 |
     mibUnmerged=0 | allTextMerged=21 … [full dump] |
     allCdUnmerged=3 … | hostFound=true hostErr=null
     backFound=true`. Full dump in the XML (see §decisive above).
  3. `DownloadDetailTest eight-connection` (0.547 s) — desc is not
     displayed (GiB mismatch).
  4. `DownloadDetailTest unknown length` (0.618 s) — "4.9 KiB
     downloaded" is not displayed (actual "4.9 MiB downloaded").
  5. `DownloadDetailTest paused` (0.356 s) — "120.6 KiB
     downloaded" is not displayed (actual "120.6 MiB downloaded").
- **Task 1 re-apply holds:** PreviewTest 5/5, AccessibilityTest
  4/4, List class fully green; zero NotFoundException.
- **Task 2(b) scratch results — Card EXONERATED:** plain Column
  ✓, Material3 Card ✓, Card inside verticalScroll Column ✓ —
  all three render their marker text into the tree. Only the
  SegmentMap test fails, on the MiB/GiB string. Card/Surface does
  not hide semantics; verticalScroll does not hide semantics.
- Probe v7 ran FIRST (13.855 s — the ~14 s first-test setup cost,
  consistent with round 10's execution-order finding);
  eight-connection second took 0.547 s.

## Exact commands / files changed (ALL REVERTED — tree is back to its pre-attempt state)

- Attempt commands: fresh harness restart before each attempt
  (logs `gate-fd-round11-harness.log`, `gate-fd-round11-harness2.log`,
  both 200), then `sandbox/run-build.sh
  :feature-downloads:testDebugUnitTest` with
  `NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
  NEODM_HARNESS_FILE_SIZE=67108864`.
- Changed (both attempts, then reverted): `fd-test-res.ap_`
  (288-entry, restored from saved `fd-test-res-201.ap_`);
  `test_config.properties` (288 comment, rewritten verbatim to
  round-2 from `logs/gate-fd-round7-test-config-round2.txt`);
  `PreviewTest.kt` (advanceTimeBy(600));
  `AccessibilityTest.kt` (split + "Links, one per line");
  `DownloadDetailTest.kt` (@Config h1000dp + advanceTimeBy(1000)
  pump + useUnmergedTree on 6 assertions + probe v7, started from
  saved `gate-fd-round10-attempt2-DownloadDetailTest.kt`, swipe
  removed); `DownloadsListTest.kt` (@Config + "1.0 MB/s" count fix +
  segments-4 useUnmergedTree + "Done" count fix);
  `CardSemanticsProbeTest.kt` (NEW scratch file, deleted on revert).
- **Revert verified:** grep for `288|w360dp|h2000dp|advanceTimeBy|
  Links, one per line|assertExists|waitForIdle|useUnmergedTree|
  round 7|round 8|round 9|round 10|round 11|performTouchInput|
  swipe|PROBE|fetchSemanticsNode|FixMethodOrder|MethodSorters`
  across all test files returns NOTHING except the pre-existing
  `fetchSemanticsNodes()` call in `AccessibilityTest.kt:47`
  (original code) and the pre-existing "PROBE_FAILED" string in
  `DiagnosticsTest.kt:121` (Nov 27, original code); AccessibilityTest
  back to 3 @Test with "Add downloads" (1×, merged per the lane-b
  shape, full QueueSchedule list kept); DetailTest back to 3 @Test;
  DownloadsListTest 8 @Test; PreviewTest 5 @Test; `.ap_` 16,107
  bytes / 201 strings; test_config round-2 verbatim (diff clean).
  The Detail diff vs the lane-c snapshot shows only post-snapshot
  lane work (RuleChain/ComponentActivityRule baseline,
  setNextRetryAt, rowFlow/eventFlow params) — no gate residue.
  No production code touched. No proof.md / tasks.md / PHASES.md /
  MEMORY.md edits. No GitHub / CI. Harness left running and alive
  (200).

## Files saved in logs/ (durable)

- `specs/009-phase-3-ui/logs/gate-fd-round11-attempt1.log` (BUILD
  FAILED 1m 12s — compile, no test ran).
- `specs/009-phase-3-ui/logs/gate-fd-round11-attempt2.log` (BUILD
  FAILED 2m 2s — 85 tests / 5 fail).
- `specs/009-phase-3-ui/logs/gate-fd-round11-harness.log`,
  `gate-fd-round11-harness2.log` (fresh harness restarts, both 200).
- `specs/009-phase-3-ui/logs/gate-fd-round11-attempt2-DownloadDetailTest.kt`
  (attempt-2 file, with probe v7 — re-apply from this, do not
  reconstruct; probe v7 is the evidence, not part of the fix).
- `specs/009-phase-3-ui/logs/gate-fd-round11-CardSemanticsProbeTest.kt`
  (scratch file — the SegmentMap test in it PASSES post-fix and is
  a ready regression test for formatBytes; round 12 decides
  whether to keep it as a real test file).
- `specs/009-phase-3-ui/logs/gate-fd-round11-report.md` (this file).

## What remains for round 12 (the fix is one line — do NOT re-probe)

1. Apply the production fix FIRST, before any test change:
   `feature-downloads/.../downloads/DownloadFormat.kt:10`:
   `listOf("KiB", "MiB", "GiB", "TiB")` →
   `listOf("B", "KiB", "MiB", "GiB", "TiB")`.
   Recommend the same one-line fix in the other four copies
   (DebugDownloadScreen.kt:299, DownloadNotifications.kt:381,
   MediaPanel.kt:211, StorageScreen.kt:138) — same bug, same fix;
   note they are NOT proven by a test run, only by code inspection
   + the proven mechanism. Do NOT "fix" the List screen's decimal
   formatter — it is a different formatter, its tests pass, and it
   is out of scope.
2. Re-apply in ONE shot (all proven) from the saved
   `gate-fd-round11-attempt2-DownloadDetailTest.kt` — do not
   reconstruct. (The probe v7 inside it is evidence; round 12 may
   drop it once the fix is in, since the 3 Detail tests themselves
   then prove the strings.) Expected: **80/80, fd green** — the 3
   Detail failures resolve; the scratch SegmentMap test also passes
   if kept.
3. Do NOT re-probe timing, viewport, scroll, fetch-vs-assert, or
   Card semantics — ALL settled (Card exonerated, scroll dead,
   viewport dead, fetch paths identical, ~14 s is first-test setup
   cost). Do NOT use `waitUntil` with a fetch in the condition;
   no swipes/taller qualifiers (dead); no `performScrollTo`
   (round 3); no `onRoot`/`printToString` (don't exist); no
   `swipeUp` (doesn't exist); `composeRule.activity` doesn't exist
   on `ComposeContentTestRule`; `layoutInfo` IS nullable — keep
   `?.isPlaced`. Remember: `fetchSemanticsNodes()` is a MEMBER of
   the collection (no import); `SemanticsConfiguration.getOrNull`
   does NOT exist in ui-test 1.11.0 (use the get-operator in
   try/catch). `checkIsDisplayed` returns false on an EMPTY
   selection — "is not displayed" never proves a node was found.
4. Range labels ("0 B–1.0 MiB" / "7.0 MiB–8.0 MiB" /
   "2.0 MiB / 8.0 MiB (25%)") are proven present by the probe v7
   dump (as GiB strings); post-fix they render as the MiB strings
   the tests assert — no separate range-label work remains.
5. No other production defect was found this round. The formatBytes
   bug is user-visible (Detail screen sizes/speeds, notification
   sizes/speeds, browser media sizes, storage sizes all labelled
   one unit too high) — it is worth fixing everywhere, not just for
   the gate.

## Gate status

- `:feature-downloads:testDebugUnitTest` NOT green: **80/85**
  (attempt 2; 80 real tests + probe v7 by design + 4 scratch).
  Real-test count: **77/80** — the same 3 Detail failures, now
  with a proven production cause and a one-line fix. List class
  fully green. Best count remains 77/80 (round 7 attempt 2).
- `:app:testDebugUnitTest` still blocked behind fd per protocol
  (not run). No proof.md. Tick counts unchanged: 119/264
  (009: 82/112, 010: 37/152). Harness left running and alive.
