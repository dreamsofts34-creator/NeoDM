# Round-2 fix report — `:feature-downloads:testDebugUnitTest` (79 tests)
Date: 2026-11-28. Agent: ee016d4c (round 2). Brief: max 2 attempts total,
single suite only. **Result: NOT green. Tree reverted to pre-attempt state
(verified below).** Read `gate-fd-resfix-report.md` first for rounds 0–1.

## Per-attempt results

### Attempt 1 (spent, log `gate-fd-round2-attempt1.log`, BUILD FAILED 1m 39s)
- 79 tests / **67 pass / 12 fail** (same count as round-1 attempt 2, composition changed).
- Fixture: 201-entry resource APK (181 fd + 20 compose-ui) rebuilt from the
  recipe in `gate-fd-resfix-report.md` (the /tmp/fd-aapt2/ artifacts were
  wiped mid-task — see below).
- The 7 old NotFound failures (0x7f140033 x6, 0x7f14003a x1) are GONE.
- NEW: 6x `Resources$NotFoundException` for **0x7f14005e** in AddDownloadTest
  (same 6 tests — they get one step further and hit the next missing
  string). 0x7f14005e = `androidx.compose.material3.R$string.m3c_bottom_sheet_pane_title`
  (ModalBottomSheet pane title), proven by javap of the fd stub R.jar.
  Material3 1.4.0 is the resolved version (BOM 2026.04.01 pin — verified
  from the compose-bom POM in the Gradle cache).
- NEW: AccessibilityTest now fails with AssertionError ('Add downloads' not
  displayed) instead of NotFound — it got past the resource load.
- The 5 old AssertionErrors remain unchanged.

### Attempt 2 (spent, log `gate-fd-round2-attempt2.log`, BUILD FAILED 2m 31s)
- 79 tests / **68 pass / 11 fail**.
- Fixture: 267-entry resource APK (181 fd + 20 ui + 66 m3) + 5 test fixes
  (see "Files changed" — all reverted after this attempt).
- The 6x 0x7f14005e NotFound failures are GONE. The 201→267 extension
  resolved 5 of the 7 old NotFound IDs.
- Remaining 11 failures (exact, from fresh JUnit XMLs):
  1. **6x `Resources$NotFoundException: String resource ID #0x7f140120`**
     — AddDownloadTest x6 (same 6 tests: pasteReadsTheForegroundClipboard,
     invalidUrlIsRejectedInlineWithNoRow, htmlTrapProbeShowsFailureAndAddsNothing,
     firstUrlIsExtractedFromSharedTextAndProbed, renameEnqueuesUnderTheNewName,
     textWithNoUrlShowsNoLinkFoundAndAddsNothing). All at `setSheet` (AddDownloadTest.kt:97).
  2. **DownloadDetailTest eight-connection (kt:194)** —
     `ComposeTimeoutException: Condition still not satisfied after 5000 ms`
     (my waitUntil for the segment-map node never fired).
  3. **DownloadDetailTest unknown length (kt:211)** —
     `ComposeTimeoutException` after 5000 ms (waitUntil for "4.9 KiB downloaded").
  4. **DownloadDetailTest paused (kt:222)** — `AssertionError: The component
     with Text + InputText + EditableText contains '120.6 KiB downloaded'
     is not displayed!` — NOTE: the node EXISTS (onNodeWithText found it)
     but is not displayed. My waitUntil for "PAUSED" DID fire first, so the
     row arrives and the screen recomposes; only the progress text is not
     displayed (below the fold / clipped in the Robolectric viewport is the
     prime suspect — the Card renders below the status text).
  5. **DownloadsListTest rowShowsBadgeBarMonoNumbersAndEngineStatus (kt:344)** —
     `ComposeTimeoutException` after 5000 ms (my waitUntil for "movie.mp4"
     never fired, even with an isolated prefs file + setMain Unconfined).

## Task 1 — the missing string IDs: 0x7f140120 IDENTIFIED (proven)

- Stack trace (AddDownloadTest XML): `BasicTooltipStrings.label`
  (`BasicTooltip.android.kt:24`) → `StringResources_androidKt.stringResource`
  → the ModalBottomSheet **drag-handle tooltip**. The sheet loads it after
  the pane title (0x5e) is fixed — the resource cascade is one string per
  sheet layer: scrim (0x33) → pane title (0x5e) → drag-handle tooltip (0x120).
- **0x7f140120 = `androidx.compose.foundation.R$string.tooltip_label`**
  (2132017440). Proven by byte-scan of the fd stub R.jar: it is the ONLY
  R$string class in the jar containing the int 2132017696. The earlier
  javap sweep MISSED it — the sweep's grep pattern
  (`grep -E "R\\\$string\.class$"`) silently dropped the foundation class;
  use the plain form `jar tf R.jar | grep 'R\$string'` (verified working)
  or the byte-scan.
- Foundation R$string has **3 entries** in the fd stub jar:
  `androidx_compose_foundation_autofill = 0x7f1400f3`,
  `tooltip_description = 0x7f14011f`, `tooltip_label = 0x7f140120`.
- NOT in the fd stub jar, NOT in any R.txt under sandbox-test, NOT a
  material3 string: material3 1.4.0 AAR has exactly 66 strings (all already
  in the 267 set); material3 1.5.0 AAR has 73 strings, but the 7 extra ones
  are button-group / floating-toolbar / time-picker strings — none is a
  tooltip label. The app's R.txt (140 strings) does not contain 0x120
  either. The runtime ID comes from the fd stub R.jar's foundation class.

## The complete inventory (for the next round — close the cascade in ONE shot)

The fd stub R.jar
(`feature-downloads/build/intermediates/compile_and_runtime_r_class_jar/debugUnitTest/generateDebugUnitTestStubRFile/R.jar`)
has **14 R$string classes, 294 distinct strings** (the `test` R class
duplicates the fd class — same 181 IDs, not additional):

| package | entries | in 267 .ap_? |
|---|---|---|
| com.dreamsofts.neodm.downloads | 181 | yes |
| androidx.compose.ui | 20 | yes |
| androidx.compose.material3 | 66 | yes |
| androidx.compose.foundation | 3 | NO — tooltip_label is the next failure |
| androidx.core | 8 | NO |
| androidx.media3.exoplayer | 9 | NO |
| androidx.autofill | 1 | NO |
| androidx.customview | 1 | NO |
| androidx.dynamicanimation | 1 | NO |
| androidx.legacy.coreutils | 1 | NO |
| androidx.loader | 1 | NO |
| androidx.startup | 1 | NO |
| androidx.viewpager | 1 | NO |
| **missing total** | **27** | |

Next round: javap EVERY R$string class in the stub jar (plain
`jar tf | grep 'R\$string'`), build one stable-ids file with ALL 294
entries, extract each package's string VALUES verbatim from its AAR
(`res/values/values.xml` — foundation 1.11.0, core, media3-exoplayer
1.11.1, etc., all from the Gradle cache under
`~/toolchain-scratch/sandbox/gradle-home/caches/modules-2/files-2.1/`),
compile each package's res dir with aapt2, link once with
`--stable-ids` (294 entries), wire as before. That closes the resource
cascade definitively instead of one ID per round. **Do NOT stop at
foundation** — the next loaded string after tooltip_label could be from
core/media3/etc.

## Task 2 — the 5 AssertionErrors: diagnosis updates

- **PreviewTest.kt:114 ('Pause') — test-side timing, fix applied in
  attempt 2 (reverted, re-apply next round):** `PreviewScreen.PlayerControls`
  polls `player.isPlaying` in a `LaunchedEffect` loop with `delay(500)`.
  The test clicks Play then asserts "Pause" immediately — before the next
  500 ms poll tick. Fix: `composeRule.mainClock.advanceTimeBy(600)` after
  the Play click. **Attempt 2 result: PreviewTest PASSED** (not among the
  11 failures) — this fix is proven.
- **AccessibilityTest.kt:81 ('Add downloads') — stale test expectation,
  fix applied in attempt 2 (reverted, re-apply next round):** the text
  "Add downloads" appears NOWHERE in feature-downloads sources or
  strings; `BatchAddScreen` has no title (its button is `batch_add_n` =
  "Add %1$d"). Spec FR-3.8 requires no such title. Fix: assert the
  existing label `onNodeWithText("Links, one per line")`
  (`batch_links_label`) instead. **Attempt 2 result: AccessibilityTest
  PASSED** — this fix is proven.
- **DownloadDetailTest.kt:194/211/222 — partially diagnosed:**
  - The setMain(UnconfinedTestDispatcher()) + waitUntil approach is NOT
    sufficient on its own: tests 1–2 still time out (progress-dependent
    nodes never appear), test 3 proves the ROW arrives (PAUSED found) but
    the progress text node exists-not-displayed.
  - Locale is REFUTED as a cause: test JVM locale is POSIX (decimal ".").
  - What remains: (a) why the `progress` StateFlow (from
    `commands.observeEvents` via the ViewModel) never delivers in tests
    1–2 — the FakeDetailCommands event path needs a direct check
    (does `observeEvents` emit the seeded Progress list through the VM's
    map/stateIn?); (b) why the progress text is not displayed in test 3
    — likely viewport/clipping (the detail Column is verticalScroll; the
    Card sits below the status text); try `assertExists` vs
    `assertIsDisplayed`, or scroll the node into view before asserting.
  - `formatBytes` verified correct (2 MiB→"2.0 MiB", 5000→"4.9 KiB",
    123456→"120.6 KiB").
- **DownloadsListTest.kt:344 ('movie.mp4') — NOT resolved by isolated
  prefs + waitUntil:** even with an isolated DataStore file
  ("test_list_prefs_row") and a 5 s waitUntil, the "movie.mp4" node never
  appears. The shared-prefs pollution theory alone does not explain it.
  The rows reach the ViewModel in the non-compose legs (the same fake
  passes `vm.rows.first` waits), so the gap is between the VM's `rows`
  StateFlow and the screen's `collectAsState` recomposition under
  Robolectric. Next round: diagnose the VM→screen delivery path (is the
  `stateIn(WhileSubscribed(5000))` subscription actually starting under
  the compose test? does the screen need an explicit `advanceTimeBy` /
  looper pump after setContent?).

## /tmp wipe (2026-11-28, discovered during this round)

`/tmp/fd-aapt2/` (the whole round-2 working dir) vanished mid-task —
only what was copied into the project tree survived (the 201-entry
fixture `.ap_`, the round-2 `test_config.properties`,
`logs/fd-stable-ids-extended.txt`). The harness was also DOWN (0
processes) and had to be restarted fresh. **All round-2 work was
regenerated under `~/toolchain-scratch/fd-aapt2-round2/` (survives) and
the durable files saved into `specs/009-phase-3-ui/logs/`.** Never keep
build artifacts in /tmp.

## Files changed (all REVERTED after attempt 2 — tree is back to its pre-attempt state)

- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  — replaced with the 267-entry build for attempt 2, then rebuilt as the
  201-entry version and restored. Verified: 16,107 bytes (same as the
  inherited fixture), `aapt2 dump resources` = 201 strings, key IDs
  0x7f140021 / 0x7f140033 / 0x7f14003a / 0x7f14003c present.
  (`aapt2 link` is deterministic — a rebuild of the 267-entry .ap_ was
  byte-identical, so the 201 rebuild from the same recipe/inputs is the
  same artifact.)
- `feature-downloads/src/test/resources/com/android/tools/test_config.properties`
  — 267-entry comment version for attempt 2, then rewritten verbatim to
  the inherited round-2 version (verified by re-read: identical to the
  pre-attempt read).
- `DownloadDetailTest.kt` — setMain(Unconfined) + waitUntil guards (6
  edits) — REVERTED.
- `DownloadsListTest.kt` — isolated prefs + waitUntil (2 edits) — REVERTED.
- `PreviewTest.kt` — `mainClock.advanceTimeBy(600)` (1 edit) — REVERTED
  (proven fix — re-apply next round).
- `AccessibilityTest.kt` — "Add downloads" → "Links, one per line"
  (1 edit) — REVERTED (proven fix — re-apply next round).
- No production code was ever touched. No proof.md / tasks.md / PHASES.md /
  MEMORY.md edits. No GitHub / CI.

## Files saved in logs/ (durable, survive a /tmp wipe)

- `specs/009-phase-3-ui/logs/fd-stable-ids-extended2.txt` — 267 entries
  (181 fd + 20 ui + 66 m3).
- `specs/009-phase-3-ui/logs/compose_ui_strings.xml` — 20 ui strings,
  verbatim from compose-ui 1.11.0 AAR.
- `specs/009-phase-3-ui/logs/material3_strings.xml` — 66 m3 strings,
  verbatim from material3 1.4.0 AAR.
- `specs/009-phase-3-ui/logs/fd-stable-ids-extended.txt` — 201 entries
  (pre-existing, survived).
- `specs/009-phase-3-ui/logs/test_config.properties.round5-backup` —
  round-5 config (pre-existing).
- `specs/009-phase-3-ui/logs/gate-fd-round2-attempt1.log` (BUILD FAILED
  1m 39s), `gate-fd-round2-attempt2.log` (BUILD FAILED 2m 31s),
  `gate-fd-round2-harness.log`, `gate-fd-round2-harness2.log`.
- Work dir (regenerated artifacts): `~/toolchain-scratch/fd-aapt2-round2/`
  (fd-compiled.zip, extra-compiled.zip, extra2-compiled.zip,
  fd-test-res3.ap_ [267], fd-test-res-201.ap_ [201], stable-ids files,
  ui-aar/, m3-aar/, m3-150/).

## Exact commands (attempt 2 fixture build)

```
# R.jar = sandbox-test/feature-downloads/build/intermediates/
#   compile_and_runtime_r_class_jar/debugUnitTest/generateDebugUnitTestStubRFile/R.jar
# AARs from ~/toolchain-scratch/sandbox/gradle-home/caches/modules-2/files-2.1/
#   androidx.compose.ui/ui-android/1.11.0/.../ui.aar
#   androidx.compose.material3/material3-android/1.4.0/.../material3.aar
# (values extracted with python from each AAR's res/values/values.xml)
aapt2 compile --dir feature-downloads/src/main/res -o fd-compiled.zip
aapt2 compile --dir extra-res -o extra-compiled.zip          # compose_ui_strings.xml
aapt2 compile --dir extra-res2 -o extra2-compiled.zip        # material3_strings.xml
aapt2 link -o fd-test-res.ap_ \
  --manifest <fd merged_manifest debug/processDebugManifest/AndroidManifest.xml> \
  -I ~/Android/sdk/platforms/android-36/android.jar \
  --stable-ids stable-ids-extended2.txt \
  fd-compiled.zip extra-compiled.zip extra2-compiled.zip
# verify: aapt2 dump resources fd-test-res.ap_ | grep -c string/  -> 267
#   0x7f140033 close_sheet, 0x7f14003a default_error_message,
#   0x7f14005e m3c_bottom_sheet_pane_title, 0x7f140120 NOT present
```

## What remains (next round)

1. Build the **294-entry** resource APK (all 14 R$string classes — the 27
   missing strings, values from each package's AAR). This closes the
   resource cascade; expect 0x7f140120 (foundation tooltip_label) to be
   the first of them hit.
2. Re-apply the two PROVEN test fixes (PreviewTest advanceTimeBy(600);
   AccessibilityTest "Links, one per line").
3. Diagnose DownloadDetailTest 194/211 (progress flow never delivers)
   and 222 (progress text exists-not-displayed — viewport/clipping) and
   DownloadsListTest 344 (rows never reach the screen) from the failure
   text + source — do not guess; the setMain + waitUntil + isolated-prefs
   combination was already tried and is insufficient.
4. Then `:app:testDebugUnitTest` (still blocked behind fd per protocol),
   one final full pass + proof.md + tick updates.
