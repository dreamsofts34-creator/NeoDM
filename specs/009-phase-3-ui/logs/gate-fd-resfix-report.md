# Robolectric resource fix — 2-attempt record (2026-11-28 ~05:24–05:35 UTC / 10:24–10:35 PKT)

Task: fix `:feature-downloads:testDebugUnitTest` 79 tests / 14 fail
(`Resources$NotFoundException` for library string IDs 0x7f14...), test-config /
build-config changes only, no production edits, no weakened assertions.
Baseline before attempts: 79 tests / 65 pass / 14 fail (all NotFound).

## Attempt 1 — remove hand-written test_config.properties, let AGP generate
- Removed `feature-downloads/src/test/resources/com/android/tools/test_config.properties`
  (round-5 .ap_ version; backup at `logs/test_config.properties.fd-backup`).
- Log: `logs/gate-fd-resfix1.log` — BUILD FAILED in 2m 29s.
- Result: **79 / 65 pass / 14 fail — identical failures, same 7 IDs**
  (0x7f140021 x2, 0x7f140033 x12, 0x7f14003a x2, 0x7f14003c x6,
  0x7f14009f x2, 0x7f1400d7 x2, 0x7f1400da x2).
- What AGP generated: **NOTHING**. No `unit_test_config/` dir anywhere under
  `build/intermediates/` after the run; no `test_config.properties` under
  `build/intermediates/` at all (the extracted `java_res/.../test_config.properties`
  disappeared with the source file). Confirms the :app file's comment: AGP 9.5.3
  creates no `generateDebugUnitTestConfig` task for this project. Robolectric
  fell back to its defaults, which behave exactly like the directory-mode
  attempt (same 14 failures).

## Attempt 2 — aapt2 resource APK from the library's own table + --stable-ids
- Discovery: plain `aapt2 link` of the library res alone assigns string type
  0x01 (notifications_off = 0x7f010040), but the test stub R class assigns
  string type 0x14 (notifications_off = 0x7f14009f). `--stable-ids` from the
  stub R class fixes the IDs exactly.
- Exact commands (aapt2 = `~/Android/sdk/build-tools/36.0.0/aapt2`):
  ```
  aapt2 compile --dir feature-downloads/src/main/res -o /tmp/fd-compiled.zip
  javap -constants -classpath <R.jar> 'com.dreamsofts.neodm.downloads.R$string' \
    | awk '/public static int/ {n=$4; v=$6; sub(/;/,"",v);
      printf "com.dreamsofts.neodm.downloads:string/%s = 0x%08x\n", n, v}' \
      > stable-ids.txt        # 181 entries; R.jar =
      # feature-downloads/build/intermediates/compile_and_runtime_r_class_jar/debugUnitTest/generateDebugUnitTestStubRFile/R.jar
  aapt2 link -o fd-test-res.ap_ \
    --manifest feature-downloads/build/intermediates/merged_manifest/debug/processDebugManifest/AndroidManifest.xml \
    -I ~/Android/sdk/platforms/android-36/android.jar --stable-ids stable-ids.txt /tmp/fd-compiled.zip
  ```
- Verified: `aapt2 dump resources fd-stable.ap_` shows `type string id=14`,
  181 entries, `bulk_selected_n = 0x7f140021`, `notifications_off = 0x7f14009f`.
- Wired as `src/test/resources/com/android/tools/fd-test-res.ap_` +
  new `test_config.properties` pointing `android_resource_apk` at it
  (comment records the regeneration recipe).
- Log: `logs/gate-fd-resfix2.log` — BUILD FAILED in 1m 29s.
- Result: **79 / 67 pass / 12 fail** (14 -> 12). The .ap_ resolved 5 of the 7
  NotFound IDs (0x7f140021, 0x7f14003c, 0x7f14009f, 0x7f1400d7, 0x7f1400da gone).
- Remaining 12 failures (exact file/line from gate-fd-resfix2.log):
  - 7 x `Resources$NotFoundException`:
    - `AccessibilityTest.kt:66` TalkBack completes add to download with no
      unlabeled control — String resource ID #0x7f14003a
    - `AddDownloadTest.kt:97` (setSheet) x6 — pasteReadsTheForegroundClipboard,
      invalidUrlIsRejectedInlineWithNoRow, htmlTrapProbeShowsFailureAndAddsNothing,
      firstUrlIsExtractedFromSharedTextAndProbed, renameEnqueuesUnderTheNewName,
      textWithNoUrlShowsNoLinkFoundAndAddsNothing — String resource ID #0x7f140033
  - 5 x `AssertionError` ("component ... is not displayed"):
    - `DownloadDetailTest.kt:194` eight-connection download shows eight live segments
      (Segment map, 2.0 MiB of 8.0 MiB downloaded)
    - `DownloadDetailTest.kt:211` unknown length shows bytes only, no percentage
      ('4.9 KiB downloaded')
    - `DownloadDetailTest.kt:222` paused row shows PAUSED with the durable offset
      ('120.6 KiB downloaded')
    - `DownloadsListTest.kt:344` rowShowsBadgeBarMonoNumbersAndEngineStatus ('movie.mp4')
    - `PreviewTest.kt:114` finished MP4 previews with play pause seek ('Pause')
- Key finding for the next round: **0x7f140033 and 0x7f14003a are NOT in the
  library's stub R class** (grep of the 181-entry stable-ids file: 0 hits; the
  sorted ID list jumps over those entry slots). They are gap entries in the
  full string table — strings owned by some other package/dependency that the
  `AddDownloadSheet` composition loads (setSheet renders production
  `AddDownloadSheet`; no R import in the test file). They also appear in no
  core-runtime / core-data / core-engine stub R.jar string class. Identifying
  which dependency owns entries 0x33/0x3a needs the full merged symbol list
  (`symbol_list_with_package_name/.../R.txt`), not another config guess.
  The 5 AssertionErrors are new in attempt 2 (those tests previously died
  earlier on NotFound): the screens now render but the expected nodes are not
  displayed — separate triage, not a resource-table issue on its face.

## Revert (per brief: neither attempt green -> STOP)
- Restored `feature-downloads/src/test/resources/com/android/tools/test_config.properties`
  from `logs/test_config.properties.fd-backup`; `diff` confirms byte-identical
  to the pre-attempt file (round-5 .ap_ version).
- Deleted `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  (attempt-2 fixture). Tools dir now contains only test_config.properties.
- Kept (logs only, not tree state): `logs/test_config.properties.fd-backup`
  (.ap_ version), `logs/test_config.properties.fd-dirres-version`,
  `logs/fd-stable-ids.txt`, `logs/gate-fd-resfix1.log`, `logs/gate-fd-resfix2.log`,
  `logs/gate-fd-resfix-harness.log`, `logs/gate-fd-resfix-harness2.log`.
  The built `fd-stable.ap_` / `fd-compiled.zip` / `stable-ids.txt` remain at
  `/tmp/fd-aapt2/` (ephemeral) — regenerate from the recipe above if needed.
- No production sources touched. No proof.md / tasks.md / PHASES.md / MEMORY.md edits.
  No GitHub / CI. Harness left running (fresh restart before attempt 2).
