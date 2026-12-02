# DownloadDetailTest fix — proof (Spec 025, Beta.6 gate blocker)

## What failed

2 tests in `:feature-downloads` `DownloadDetailTest` (the only 2 failures in
the module; everything else was green):

- `unknown length shows bytes only, no percentage` — AssertionError at
  `DownloadDetailTest.kt:235`
- `paused row shows PAUSED with the durable offset` — AssertionError at
  `DownloadDetailTest.kt:246`

Both failed on the same assertion shape: the progress `Text` node
(`"4.9 KiB downloaded"` / `"120.6 KiB downloaded"`) was "not displayed".
Pre-existing since the Nov 28 gate (`specs/011-phase-6-7/logs/
gate-detail-isolated.log`: same 2 tests, same AssertionError, 3 tests /
2 failed in isolation). NOT caused by G2 (the G2+H lane's claim is
correct), and NOT a screen bug.

## Diagnosis (proven, not guessed)

The screen code, `formatBytes`, and the strings are all correct — the
rendered text is wrong because **Robolectric resolves `stringResource`
to the wrong strings at runtime**. A temporary diagnostic test (since
removed) dumped the unmerged semantics tree and the runtime resolution:

- Progress `Text` node read `"4.9 KiB Back"` — not `"4.9 KiB downloaded"`.
- `context.getString()` for every `detail_*` string, runtime vs source:

  | R field | resolves to at runtime | correct value |
  |---|---|---|
  | `detail_back` | `Pop-Up Window` (Compose `default_popup_window_title`) | `Back` |
  | `detail_downloaded` | `Back` | `downloaded` |
  | `detail_expected_hash` | `downloaded` | `Expected hash` |
  | `detail_host` | `Expected hash` | `Host` |
  | `detail_not_found` | `Host` | `Download not found` |
  | `detail_pause` | `Download not found` | `Pause` |
  | `detail_remove` | `Pause` | `Remove` |
  | `detail_resume` | `Remove` | `Resume` |
  | `detail_verified_hash` | `Resume` | `Verified hash` |
  | `add_cancel` | `Cancel` (correct — before the shift point) | `Cancel` |
  | `common_cancel` | `Close sheet` (Compose `close_sheet`) | `Cancel` |

  Every string alphabetically after `add_suggestion_reason` resolves one
  slot too low. `add_cancel` (before it) is correct.

## Root cause

The checked-in Robolectric fixture
`feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
(Dec 1 21:18, 24,347 bytes, 309 strings) is **stale by exactly one
string**: it contains `add_suggestion_reason` at `0x7f140018`, but that
string was removed from `strings.xml` (only its comment remains under
"Phase 6.2 (T026)"; zero code references anywhere in the tree). It also
lacks `queue_scheduler` (added to `strings.xml` since). The current R
class (stub R.jar, Dec 2 09:47) was generated without
`add_suggestion_reason`, so `detail_back` is `0x7f140043` in the R class
but the stale `.ap_` has `default_popup_window_title` at `0x7f140043`
and `detail_back` at `0x7f140044`. Robolectric loads the stale `.ap_`,
so every string ID after the removed entry resolves one slot too low.

Why it looked flaky: the fixture is a checked-in binary — it only goes
stale when `strings.xml` changes (add/remove a string). It passed at
15:17 PKT on Dec 2 because the then-current `.ap_` still matched the
then-current R class; the Dec 2 09:40 `strings.xml` edit (which removed
`add_suggestion_reason` / added `queue_scheduler`) broke the alignment,
and no test run after that re-ran the fixture regeneration. A full
`clean` does NOT fix it (verified: full `:feature-downloads:clean` +
isolated run still failed 2/3) — the build merely copies the checked-in
file (`extractDebugUnitTestJavaRes`); AGP does not regenerate it.

## Fix (one batch, no test or screen change)

Regenerated the fixture from the CURRENT resource set, following the
proven round-3 recipe (`specs/009-phase-3-ui/logs/
gate-fd-round3-report.md`, `gate-fd-resfix-report.md`):

- Script: `~/toolchain-scratch/fd-aapt2-20261202/rebuild-fd-test-res.sh`
  (also `gen-stable-ids-full.py` in the same dir).
- `stable-ids`: generated fresh from the CURRENT stub R.jar — javap on
  **every** `R$string` class in the jar (13 classes: library + Compose,
  Material3, ExoPlayer, core, startup, …), 294 distinct names.
  **Pinning only the library's 187 strings was NOT enough** — the first
  regeneration (library-only stable-ids) fixed `DownloadDetailTest` but
  broke `AddDownloadTest` (6 failures: `Resources$NotFoundException`
  for `close_sheet`, whose ID aapt2 had auto-assigned instead of the
  Compose R class's `0x7f14003a`). The full stable-ids pins the
  dependency strings too; that fixed both.
- `aapt2 compile` the library res + the three extra dirs (Compose UI
  20, Material3 66, extra3 dep strings 21 — all verified collision-free
  against the current library strings), then `aapt2 link` with
  `--stable-ids stable-ids-full.txt`.
- New fixture: 23,223 bytes, **294 strings**, md5
  `3e328ad47bcba3a7b956a24b818a057e`.
- Verified with `aapt2 dump`: **0 mismatched library IDs** (all 187
  library strings at exactly the R class's IDs);
  `detail_back = 0x7f140043`, `detail_downloaded = 0x7f140044`,
  `close_sheet = 0x7f14003a`; `add_suggestion_reason` ABSENT,
  `queue_scheduler` PRESENT at `0x7f1400eb` (matches R).
- Wired in as `feature-downloads/src/test/resources/com/android/tools/
  fd-test-res.ap_` (same path, new bytes).
- Stale fixture preserved for the record:
  `specs/025-1dm-logic-parity/logs/fd-test-res-309-stale.ap_`
  (24,347 bytes, md5 `9e452e3625a67c6fbbbb8106492658e4`); fresh stable-ids
  beside it as `stable-ids-294.txt`.

Files changed (only these two):

- `feature-downloads/src/test/resources/com/android/tools/fd-test-res.ap_`
  — regenerated fixture (binary).
- `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadDetailTest.kt`
  — NO net change: a temporary diagnostic test (`zz diagnostic dump
  unknown total tree` + `onRoot`/`printToString` imports) was added to
  dump the semantics tree and runtime string mapping, then fully removed
  (verified: no `DIAG`/`zz diagnostic`/`onRoot`/`printToString` remnants;
  exactly the original 3 `@Test` methods). No assertion was weakened,
  no screen code was touched, no test expectation was changed.

## Verification (both green, shared 2048m daemon, fresh log per run)

| Run | Log | Result |
|---|---|---|
| Isolated `DownloadDetailTest` | `~/workspace/dd-fix-verify5.log` | **3 tests, 0 failures** (all 3 pass, incl. both previously failing) |
| Full `:feature-downloads` module | `~/workspace/dd-fix-verify6.log` | **95 tests, 0 failures, 0 errors, 0 skipped** (20 XML files, newest mtime 12:48 PKT) |

Counts parsed from JUnit XML with ElementTree (freshness checked by
mtime). Intermediate runs for the record: `dd-fix-repro1.log` (isolated,
3/2 — reproduced), `dd-fix-diag3/4/5.log` (diagnostic, tree + mapping),
`dd-fix-clean1.log` (full clean, still 2 failed — proves not a stale
intermediate), `dd-fix-noapk1.log` (fixture deleted, 4/4 failed — proves
the build does NOT regenerate it), `dd-fix-verify1/3.log` (isolated
green), `dd-fix-verify2.log` (full module with library-only stable-ids:
95 tests, 6 failed — all `AddDownloadTest`, dep-string IDs unpinned),
`dd-fix-verify4.log` (full module with full stable-ids: 95/0).

## Durable rule (for the next lane that touches strings)

**Whenever `feature-downloads/src/main/res/values/strings.xml` changes
(add or remove a string), regenerate the fixture** with
`~/toolchain-scratch/fd-aapt2-20261202/rebuild-fd-test-res.sh`
(it re-reads the current stub R.jar, so it tracks the R class) and
verify with `aapt2 dump` that the library IDs match the R class (0
mismatches) before running the module tests. Otherwise the tests will
silently resolve the wrong strings and fail on assertions that look
like screen bugs. The fixture is a checked-in binary; the build will
not fix it for you.
