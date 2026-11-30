# Round-3 fix report — `:feature-downloads:testDebugUnitTest` (79 tests)
Date: 2026-11-28. Agent: aff17c48 (round 3). Brief: max 2 attempts total,
single suite only. **Result: NOT green. Tree reverted to pre-attempt state
(verified below).** Read `gate-fd-round2-report.md` first for rounds 0–2.

## Actual starting tree state (verified — CORRECTS round 2's claim)

Round 2's report claimed the tree was "reverted to pre-attempt state" with
the 201-entry fixture. Verified at round-3 start, that claim is INACCURATE
in one respect: `test_config.properties` pointed at the 201-entry
`fd-test-res.ap_` (16,107 bytes, `aapt2 dump resources` = 201 strings) —
that part was true — but the file's header comment was the ROUND-2 version
(claiming the 201-entry build), NOT the round-5 app-`.ap_` version. The
brief's correction is confirmed: the config pointed at the 201-entry
`fd-test-res.ap_`, not the round-5 app `.ap_`. The rest of the tree matched
round 2's revert claim (test files reverted: PreviewTest without
advanceTimeBy, AccessibilityTest with "Add downloads", Detail/List tests
with direct assertIsDisplayed).

## Per-attempt results

### Attempt 1 (log `gate-fd-round3-attempt1.log`, BUILD FAILED 2m 18s)
- 79 tests / **74 pass / 5 fail** (round 2 attempt 2 was 68/79).
- Fixture: **288-entry resource APK** (see Task 1) + the two proven test
  fixes re-applied (PreviewTest advanceTimeBy(600), AccessibilityTest
  "Links, one per line").
- **0 `Resources$NotFoundException` remaining** — the resource cascade is
  CLOSED. All 6 AddDownloadTest NotFound failures (0x7f140120) are gone.
  PreviewTest PASSED. AddDownloadTest 7/7.
- Remaining 5 failures (exact, from fresh JUnit XMLs — all are
  "is not displayed", i.e. the node EXISTS in the semantics tree):
  1. `AccessibilityTest TalkBack…` — `IllegalStateException:
     ComponentActivity has already set content` at
     `AccessibilityTest.kt:85` (the SECOND `composeRule.setContent` in
     the same test method). The "Links, one per line" fix WORKED (the
     first assertion passed); the test then hit the illegal second
     setContent. See "Round-2 discrepancy" below.
  2. `DownloadDetailTest eight-connection (kt:194)` — `AssertionError:
     ContentDescription = 'Segment map, 2.0 MiB of 8.0 MiB downloaded'
     is not displayed!`
  3. `DownloadDetailTest unknown length (kt:211)` — `AssertionError:
     '4.9 KiB downloaded' is not displayed!`
  4. `DownloadDetailTest paused (kt:222)` — `AssertionError:
     '120.6 KiB downloaded' is not displayed!`
  5. `DownloadsListTest rowShowsBadge… (kt:344)` — `AssertionError:
     'movie.mp4' is not displayed!`

### Attempt 2 (log `gate-fd-round3-attempt2.log`, BUILD FAILED 2m 11s)
- 80 tests / **76 pass / 4 fail** (80th test = the new split
  SchedulerScreen TalkBack test — it PASSED).
- Fixture: same 288-entry .ap_. Fixes: AccessibilityTest split into two
  @Test methods; `performScrollTo()` before every below-fold
  `assertIsDisplayed()` in DetailTest ×3 and DownloadsListTest:344.
- Remaining 4 failures (exact, from fresh JUnit XMLs) — **the failure
  mode FLIPPED**: all four are now `performScrollTo()` failing with
  `Expected exactly '1' node but could not find any node that satisfies:
  (...)` — the nodes that EXISTED in attempt 1 are now NOT FOUND at all.
  See "The performScrollTo paradox" below.
  1. `DownloadDetailTest eight-connection` — performScrollTo on the
     segment-map content description, `DownloadDetailTest.kt:200`.
  2. `DownloadDetailTest unknown length` — performScrollTo on
     '4.9 KiB downloaded'.
  3. `DownloadDetailTest paused` — performScrollTo on
     '120.6 KiB downloaded'.
  4. `DownloadsListTest rowShowsBadge…` — performScrollTo on
     'movie.mp4', `DownloadsListTest.kt:350`.

## Task 1 — the 288-entry resource APK (built, proven, reverted per brief)

### The 294 → 288 correction
The stub R.jar
(`feature-downloads/build/intermediates/compile_and_runtime_r_class_jar/debugUnitTest/generateDebugUnitTestStubRFile/R.jar`)
lists 294 R$string entries across 14 classes, but only **288 distinct
IDs**: the name `status_bar_notification_info_overflow` (0x7f140110) is
shared by 6 library R classes (autofill, customview, dynamicanimation,
legacy-coreutils, loader, viewpager). Five of those six AARs contain NO
`res/values/values.xml` at all (only R.txt + manifest + classes.jar) —
the string is a framework reference with no AAR value. BUT
`androidx.core`'s AAR DOES define it verbatim ("999+") in its
`res/values/values.xml`, so the ID is covered: all 288 distinct IDs have
values. Nothing is omitted from the fixture.

### Inventory (all values verbatim from each package's resolved AAR)
| package | version (resolved, proven) | entries |
|---|---|---|
| com.dreamsofts.neodm.downloads | — | 181 |
| androidx.compose.ui | 1.11.0 | 20 |
| androidx.compose.material3 | 1.4.0 (BOM 2026.04.01) | 66 |
| androidx.compose.foundation | 1.11.0 | 3 |
| androidx.core | 1.18.0 | 8 |
| androidx.media3.exoplayer | 1.11.1 (catalog pin) | 9 |
| androidx.startup | 1.2.0 (startup-runtime) | 1 |
| shared framework-string name | via core value "999+" | 1 |
| **total distinct** | | **288** |

Versions proven from
`feature-downloads/build/intermediates/incremental/lintAnalyzeDebug/debug-artifact-dependencies.xml`
(core 1.18.0, foundation 1.11.0, startup-runtime 1.2.0, media3 1.11.1
catalog pin). No name collisions across all 288 names (checked in the
build script).

### Exact commands (fixture build)
```
# work dir ~/toolchain-scratch/fd-aapt2-round2/ (survives; /tmp never used)
# script: fd-build294.py (saved in logs/ as fd-build294.py)
#   - javap -constants on EVERY R$string class in the stub R.jar
#     (javap prints DECIMAL ints, no 'final' — the round-3 script's
#     first version failed on a hex regex; fixed to decimal)
#   - values extracted verbatim from each AAR's res/values/values.xml
#     (default locale only; translations not needed, test locale POSIX)
#   - emits stable-ids-288.txt + extra3-res/values/values.xml (21 strings)
AAPT2=/home/hatch/Android/sdk/build-tools/36.0.0/aapt2
$AAPT2 compile --dir feature-downloads/src/main/res -o fd-compiled.zip
$AAPT2 compile --dir extra-res -o extra-compiled.zip    # compose_ui_strings.xml (20)
$AAPT2 compile --dir extra-res2 -o extra2-compiled.zip  # material3_strings.xml (66)
$AAPT2 compile --dir extra3-res -o extra3-compiled.zip  # 21 new strings
$AAPT2 link -o fd-test-res-288.ap_ \
  --manifest ~/toolchain-scratch/sandbox-test/feature-downloads/build/intermediates/merged_manifest/debug/processDebugManifest/AndroidManifest.xml \
  -I ~/Android/sdk/platforms/android-36/android.jar \
  --stable-ids stable-ids-288.txt \
  fd-compiled.zip extra-compiled.zip extra2-compiled.zip extra3-compiled.zip
# verify: aapt2 dump resources fd-test-res-288.ap_ | grep -c string/ -> 288
#   0x7f140120 tooltip_label, 0x7f140110 status_bar_notification_info_overflow,
#   0x7f14005e m3c_bottom_sheet_pane_title, 0x7f140033 close_sheet,
#   0x7f140013 androidx_compose_foundation_autofill, 0x7f140015 androidx_startup
# wired: cp fd-test-res-288.ap_ feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_
# (22,635 bytes; 201-entry backup saved as logs/fd-test-res-201.ap_)
```

## Task 2 — the two proven test fixes (re-applied, both proven again)
- PreviewTest: `mainClock.advanceTimeBy(600)` after the Play click —
  PreviewTest 5/5 in BOTH attempts.
- AccessibilityTest: "Add downloads" → "Links, one per line" — the first
  assertion PASSED in attempt 1 (the failure moved to the second
  setContent, kt:85).

## Task 3 — the 4 flow-delivery failures: diagnosis

### What attempt 1 PROVED
All four failures are "is not displayed" with the node present in the
semantics tree. That REFUTES the round-2 "progress flow never delivers"
theory as the (sole) cause: the nodes exist, so the data arrived —
- Detail test 2/3 progress text comes from the ROW fallback
  (downloadedBytes/totalBytes), and the row IS delivered (PAUSED found
  and displayed in test 3).
- List test: other compose tests in the SAME class (killAndReopen,
  firstDownloadShowsReasonRow, doneFilter, etc.) FIND rows fine in
  attempt 2 — the VM→screen delivery path works. Only the badge test's
  row is off-screen.
The shared mechanism is **viewport/clipping**: the Detail Card sits below
the fold in Robolectric's default viewport (back button + filename row +
status text above it), and the List's first row sits below hero + banner
+ tabs + filters + bulk bar. The expected strings were verified exact
against source (SegmentMap.kt description + en-dash range labels;
formatBytes outputs) — not a string-mismatch bug.

### The performScrollTo paradox (attempt 2 — DO NOT repeat blindly)
`performScrollTo()` before the same assertions made the nodes VANISH from
the lookup: "could not find any node" at `ActionsKt.performScrollTo
(Actions.kt:80)` → `fetchSemanticsNode` → `fetchOneOrThrow`. Same
matchers, same content, same fixture as attempt 1 — only the action
changed. The node lookup itself fails, before any scrolling happens.
Mechanism UNKNOWN (possibly performScrollTo's fetch path differs from
assertIsDisplayed's in compose-ui-test 1.11.0 — e.g. tree snapshot or
unmerged-tree handling — not investigated: no attempts left). Do NOT
re-apply performScrollTo without first reading the ui-test source or
proving it works on one node in isolation.

### Round-2 discrepancy (recorded)
Round 2 reported AccessibilityTest PASSED with the same double-setContent
structure. Round 3 attempt 1 PROVES the second setContent throws
`IllegalStateException` at `AccessibilityTest.kt:85` (full stack trace in
the attempt-1 XML). Round 2's claim was most likely a stale-XML miscount
(the known trap: a failed compile leaves stale green XMLs). The split
into two @Test methods is the correct fix and is PROVEN (4/4
AccessibilityTest pass in attempt 2).

### What remains for the next round (recommendations, not attempts)
1. Re-apply, in one shot: the 288-entry fixture (logs/fd-test-res-288.ap_
   + logs/fd-stable-ids-288.txt + logs/extra3_strings.xml + build script
   logs/fd-build294.py), PreviewTest advanceTimeBy(600), AccessibilityTest
   split. Those three are proven and together move the suite 68 → 76/80.
2. For the 4 below-fold failures, try FIRST a **taller Robolectric
   viewport** (`@Config(qualifiers = "w360dp-h1000dp")` or similar on the
   two test classes) so the Card/list rows render inside the visible area
   with assertions unchanged. This attacks the proven mechanism directly.
3. Alternatives if that fails: manual swipe (`onRoot().performTouchInput
   { swipeUp() }` then assertIsDisplayed — a different scroll mechanism
   from performScrollTo); or `assertExists` for the below-fold nodes
   (WEAKENS the check — record as such if used). Investigate
   performScrollTo's fetch path from the ui-test source before retrying it.
4. Still unproven: whether the Detail event's `segmentRanges` reach the
   screen (attempt 1 failed on the description node first, so the range
   labels "0 B–1.0 MiB" were never reached). Check them with assertExists
   first — existence proves event delivery, displayed-ness is the
   separate viewport issue.
5. No production defect was found in this round. No production code was
   touched. The `test_config.properties` round-5 comment ("library R IDs
   are the final IDs") remains FALSE and is already corrected in the
   round-2 file's comment.

## Files changed (ALL REVERTED — tree is back to its pre-attempt state)
- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  — 288-entry build for both attempts, then restored to the 201-entry
  version. Verified: 16,107 bytes, `aapt2 dump resources` = 201 strings.
- `feature-downloads/src/test/resources/com/android/tools/test_config.properties`
  — 288-entry comment version for both attempts, then rewritten verbatim
  to the round-2 version (verified by re-read: identical to the
  pre-attempt read; no "round 3"/"288" text remains anywhere in the
  changed files).
- `PreviewTest.kt` — advanceTimeBy(600) (1 edit) — REVERTED (proven fix).
- `AccessibilityTest.kt` — "Links, one per line" + split into two
  @Test methods — REVERTED (proven fix; the split is the correct fix for
  the double-setContent IllegalStateException).
- `DownloadDetailTest.kt` — performScrollTo (6 calls + import + comment)
  — REVERTED (proven NOT to work here — the paradox).
- `DownloadsListTest.kt` — performScrollTo (2 calls + import + comment)
  — REVERTED (same).
- No production code touched. No proof.md / tasks.md / PHASES.md /
  MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable)
- `specs/009-phase-3-ui/logs/fd-test-res-288.ap_` (22,635 bytes, 288
  strings — ready to copy back, no rebuild needed).
- `specs/009-phase-3-ui/logs/fd-stable-ids-288.txt` (288 entries).
- `specs/009-phase-3-ui/logs/extra3_strings.xml` (21 new strings).
- `specs/009-phase-3-ui/logs/fd-test-res-201.ap_` (16,107 bytes, the
  reverted 201-entry fixture).
- `specs/009-phase-3-ui/logs/fd-build294.py` (the extraction script).
- `specs/009-phase-3-ui/logs/gate-fd-round3-attempt1.log` (BUILD FAILED
  2m 18s), `gate-fd-round3-attempt2.log` (BUILD FAILED 2m 11s),
  `gate-fd-round3-harness.log`, `gate-fd-round3-harness2.log`.
- Work dir: `~/toolchain-scratch/fd-aapt2-round2/` (fd-compiled.zip,
  extra-compiled.zip, extra2-compiled.zip, extra3-compiled.zip,
  fd-test-res-288.ap_, stable-ids-288.txt, extra3-res/, build294.py).

## Gate status
- `:feature-downloads:testDebugUnitTest` NOT green: 76/80 (attempt 2),
  best this round. 4 failures remain, all below-fold display failures
  with a known-bad workaround (performScrollTo) and a recommended next
  approach (taller viewport).
- `:app:testDebugUnitTest` still blocked behind fd per protocol (not run).
- No proof.md. Tick counts unchanged: 119/264 (009: 82/112, 010: 37/152).
- Harness left running and alive (fresh restart before attempt 2).
