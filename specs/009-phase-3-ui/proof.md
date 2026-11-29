# Proof — Combined Phase 3+4 verification gate (specs 009 + 010)

Date: 2026-11-28. Gate agent rounds 12–13. One final full pass
(22m 34s) + two `:core-engine` fix attempts + lint/assemble + §3.3
negative greps. No GitHub, no CI (local-first rule).

## Verdict: NOT GREEN — 4 open items, all in `:core-engine`, all Phase 2 areas

The gate is red on 4 `:core-engine` tests. Everything else — all
other 9 suites, lint, assemble, negative greps — is green. No Phase 3
or Phase 4 SC is failed by the 4 open items: they are sc007
(checkpoint cost, Phase 2), a link-expiry event race (Phase 2.4),
and two SpeedLimiter legs (Phase 2.5/2.2). The Phase 3/4 code is
proven as far as the sandbox can prove it; the gate cannot be called
green while those 4 stand, so this proof records them open instead of
hiding them.

## 1. Final full pass (round 12, 2026-11-28 ~11:15–11:38 PKT)

One `--continue` invocation of all ten suites, fresh harness restart,
`NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
NEODM_HARNESS_FILE_SIZE=67108864`. Log:
`specs/009-phase-3-ui/logs/gate-final-units.log`. **BUILD FAILED in
22m 34s. 935 tests: 927 passed, 8 failed, 1 skipped** (fresh JUnit
XMLs; static recount 114 files / 935 `@Test`).

| Module | Executed | Passed | Failed | Skipped |
|---|---|---|---|---|
| :core-engine | 339 | 331 | 8 | 1 |
| :core-data | 59 | 59 | 0 | 0 |
| :core-network | 68 | 68 | 0 | 0 |
| :core-runtime | 90 | 90 | 0 | 0 |
| :feature-downloads | 84 | 84 | 0 | 0 |
| :feature-browser | 117 | 117 | 0 | 0 |
| :feature-extractor | 6 | 6 | 0 | 0 |
| :automation | 10 | 10 | 0 | 0 |
| :app | 93 | 93 | 0 | 0 |
| :harness | 69 | 69 | 0 | 0 |
| **Total** | **935** | **927** | **8** | **1** |

`:harness:test` showed UP-TO-DATE in the log (cached green); its
69/69 are the fresh XMLs on disk.

### Round 12 single-suite results (before the full pass)

- `:feature-downloads:testDebugUnitTest` attempt 1: **84/84 GREEN**,
  BUILD SUCCESSFUL 2m 24s (`logs/gate-fd-round12-attempt1.log`).
- `:app:testDebugUnitTest` attempts 1–2 FAILED, attempt 3: **93/93
  GREEN**, BUILD SUCCESSFUL 2m 59s
  (`logs/gate-app-round12-attempt3.log`). Full record:
  `logs/gate-fd-round12-report.md`.

### Round 13 `:core-engine` fix attempts (max 2 per module — exhausted)

Full record: `logs/gate-round13-core-engine-report.md`.

- Diagnostic (filtered QueueHarnessTest + RetryHarnessTest):
  RetryHarnessTest 26/26, QueueHarnessTest 8/9 (kill flake only).
  The two RetryHarnessTest 120 s timeouts from the full pass do NOT
  reproduce in isolation — parallel-load flakes, not regressions.
- Attempt 1 (full suite): 339 executed, 334 passed, **5 failed**
  (kill/`slow` backfire, sc007, 8-connections collateral, re-split,
  presence-flip). 18m 3s.
- Attempt 2 (full suite): 339 executed, 335 passed, **4 failed**
  (sc007, forbidden-all-connections flake, re-split, presence-flip).
  17m 26s. Kill test and 8-connections both pass here.

Net: 5 of the full pass's 8 fixed (nextToStart, queue retry,
mid-download expiry, host-limited relaunch, kill-mid-queue,
8-connections collateral). 4 remain (§4).

## 2. Lint + assemble (quickstart §3.2 step 3)

- Command: `sandbox/run-build.sh :app:lintDebug assembleDebug`.
- Log: `logs/gate-lint-assemble.log` — **BUILD SUCCESSFUL in 8m 5s**.
  APK: `app-debug.apk`, 92,660,474 bytes.
- First lint run: **2 error-severity issues + 174 warnings** (the
  build still succeeded — `abortOnError = false` in the build-logic
  convention plugins). Both errors were manifest issues from Phase
  4.7 (T074): `ACCESS_FINE_LOCATION` without
  `ACCESS_COARSE_LOCATION` (CoarseFineLocation), and `CAMERA`
  without a `<uses-feature android:required="false"/>` tag
  (PermissionImpliesUnsupportedChromeOsHardware).
- Fix (2 manifest lines, zero behaviour change on phones):
  added `ACCESS_COARSE_LOCATION` + `<uses-feature
  android:name="android.hardware.camera" android:required="false"/>`
  in `app/src/main/AndroidManifest.xml`.
- Lint re-run (`:app:lintDebug` only, log
  `logs/gate-lint-rerun.log`): **0 errors** (warnings unchanged at
  174 — see §4).

## 3. Per-SC results

Verdict key: **PROVEN** = covering suite green in the final full
pass (sandbox). **PROVEN\*** = sandbox-proven, with a device leg
still open (see `logs/open-on-device-rows.md`). **OPEN** = failed or
unproven in the gate.

### Phase 3 (spec 009) — all 38 SCs sandbox-proven

| Micro-phase | SCs | Verdict | Covering evidence (final full pass) |
|---|---|---|---|
| 3.1 Add / share / VIEW | SC-3.1.1, SC-3.1.2, SC-3.1.3 | PROVEN | :feature-downloads 84/84 (AddDownloadTest, AccessibilityTest); :app 93/93 (ClipboardPromptTest, manifest filters) |
| 3.2 List / categories | SC-3.2.1, SC-3.2.2 | PROVEN | :feature-downloads 84/84 (DownloadsListTest, CategoryTest); :core-data 59/59 (QueueTest) |
| 3.3 Detail / notifications / tick | SC-3.3.1, SC-3.3.2, SC-3.3.3 | PROVEN\* (3.3.3 device leg open) | :feature-downloads 84/84 (DownloadDetailTest, DownloadsListTest); :app 93/93 (DownloadNotificationsTest); T030/T032 verified in tree |
| 3.4 Queues / promotion | SC-3.4.1, SC-3.4.2, SC-3.4.3 | PROVEN | :core-engine QueueHarnessTest 9/9 in attempt 2 (nextToStart, kill, retry legs); :core-data 59/59 (QueueTest) |
| 3.5 Scheduler / caps | SC-3.5.1, SC-3.5.2, SC-3.5.3 | PROVEN\* (overnight windows + cap accounting device legs open) | :feature-downloads 84/84 (SchedulerTest); :app 93/93 (SchedulerRunnerTest, ChunkRunnerTest, ExactAlarmHostTest) |
| 3.6 Settings / credentials | SC-3.6.1, SC-3.6.2, SC-3.6.3 | PROVEN | :feature-downloads 84/84 (SettingsTest, PerDownloadOptionsTest); :core-data 59/59 (CredentialStoreTest); §3.3 greps clean (no credential in Room/log) |
| 3.7 Away detection | SC-3.7.1 | PROVEN | :app 93/93 (AwayDetectionTest) |
| 3.8 Commands / bulk / architecture | SC-3.8.1, SC-3.8.2, SC-3.8.3 | PROVEN | :automation 10/10 (DownloadCommandsTest); :feature-downloads 84/84 (BatchAddTest, BulkActionsTest); :app 93/93 (ArchitectureTest); §3.3 grep clean (no UI→engine/Room import) |
| 3.9 Onboarding / help / diagnostics | SC-3.9.1, SC-3.9.2, SC-3.9.3 | PROVEN | :app 93/93 (OnboardingTest); :feature-downloads 84/84 (HelpScreenTest, DiagnosticsTest) |
| 3.10 Search / storage | SC-3.10.1, SC-3.10.2 | PROVEN\* (3.10.1 device leg open) | :core-data 59/59 (FtsSearchTest); :feature-downloads 84/84 (StorageManagerTest) |
| 3.11 Post-process / preview | SC-3.11.1, SC-3.11.2 | PROVEN | :feature-downloads 84/84 (PostProcessTest, PreviewTest) |
| 3.12 Quick access / clipboard | SC-3.12.1, SC-3.12.2 | PROVEN\* (QS tile + widget device leg open) | :app 93/93 (ClipboardPromptTest, QuickAccessTest); §3.3 grep verified foreground-only clipboard |
| 3.13 Theme / a11y / privacy | SC-3.13.1, SC-3.13.2, SC-3.13.3 | PROVEN\* (TalkBack device leg open) | :app 93/93 (ThemeTest, PrivacyTest); :feature-downloads 84/84 (AccessibilityTest) |
| 3.14 Power / DoH / profiles | SC-3.14.1–SC-3.14.5 | PROVEN | :core-runtime 90/90; :core-engine PowerFeaturesTest (in 335/339); :feature-downloads 84/84 (PowerProfilesTest); §3.3 grep clean (no battery-opt request) |

### Phase 4 (spec 010) — all 15 SCs sandbox-proven

| Micro-phase | SCs | Verdict | Covering evidence (final full pass) |
|---|---|---|---|
| 4.1–4.4 Browser core / tabs / navigation / refresh | SC-4.1, SC-4.2, SC-4.3, SC-4.4 | PROVEN\* (WebView behaviour device leg open, Phase 8.2) | :feature-browser 117/117 (TabStateTest, TabCapTest, OmniboxTest, LinkRefreshFlowTest, WebPlatformTest, DownloadCaptureTest, BlobDownloadTest) |
| 4.5 Media extraction | SC-4.5 | PROVEN\* (real-page device leg open) | :feature-browser 117/117 (MediaSnifferTest) |
| 4.6–4.8 History / incognito / permissions | SC-4.6, SC-4.7, SC-4.8 | PROVEN | :feature-browser 117/117 (HistoryPerfTest, IncognitoTest); manifest permission fix (§2) |
| 4.9–4.11 Perf / compat / release gate | SC-4.9, SC-4.10, SC-4.11 | PROVEN\* (4.11 on-device leg open) | :feature-browser 117/117 (HistoryPerfTest); lint+assemble green (§2) |
| 4.12–4.15 Ads / platform / architecture | SC-4.12, SC-4.13, SC-4.14, SC-4.15 | PROVEN | :feature-browser 117/117 (AdBlockerTest, BrowserArchitectureTest, BrowserFeatureTest); :core-engine 335/339 |

Phase 5 (SC-5.1–SC-5.7) is prep plans only — no code, no SCs
claimed here.

### Production bug found and fixed in the gate (round 12)

`formatBytes` labelled every size one unit too high (1 MiB → "1.0
GiB") in 5 copies. Fixed in `DownloadFormat.kt:10`,
`DebugDownloadScreen.kt:299`, `DownloadNotifications.kt:381`,
`MediaPanel.kt:211`, `StorageScreen.kt:138`. Regression test:
`CardSemanticsProbeTest.kt` (4 tests, green). Full record:
`logs/gate-fd-round12-report.md`.

## 4. Open items (nothing hidden)

| # | Item | Status | Evidence / next step |
|---|---|---|---|
| 1 | sc007 checkpoint cost < 5% | OPEN, owner-accepted baseline | Attempt 2: enabled median 505 ms, suppressed 412 ms (~22.6% over). Accepted as the baseline in Phase 2; the 5% bar stays a Phase 8 hardening target. No action. |
| 2 | RetryHarnessTest `forbidden-all-connections` — `LinkExpired` event race | OPEN, flaky test (fix specified) | Passed in the diagnostic run, failed in both full-suite runs. Root cause: the probe-403 expiry fires inline in `enqueue()`, so a post-enqueue collector can never reliably catch the live event; the 500 ms probe delay cannot fix it. Specified fix: gate the probe (`GateProbe`), enqueue in a launched coroutine, subscribe first, then open the gate. Needs its own follow-up round (attempts exhausted). |
| 3 | SpeedLimiterHarnessTest `re-split under a cap shares one bucket` | OPEN, known Phase 2 PARTIAL (SC-5.1) | `download went COMPLETED with only 0 overlap samples (bps=[])` — instrument sensitivity, unchanged since Phase 2. |
| 4 | SpeedLimiterHarnessTest `presence flip gates the bypass` | OPEN, known Phase 2 FAIL (SC-5.4) | 120 s timeout, unchanged since Phase 2. The portal-transfer resume stall is the top defect before Alpha; presence-flip is its known-open neighbour. |
| 5 | Lint warnings (174) | OPEN, non-blocking | `abortOnError = false`; 0 errors after the manifest fix. Warnings are dominated by `InlinedApi` (e.g. `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`, API 31 vs minSdk 29) and similar. Triage belongs to a cleanup pass, not this gate. |
| 6 | Phase 2 portal-transfer resume stall | OPEN, top defect before Alpha | Park works, resume fires, zero requests, never completes. Production fix + sandbox verification still owed (not a gate item — recorded here because Alpha depends on it). |

## 5. On-device rows (never claimed from the sandbox)

`logs/open-on-device-rows.md` (T109): 27 carried rows from spec 008
+ Phase 3 rows (overnight windows, TalkBack, QS tile + widget,
SC-3.3.3 / SC-3.10.1 / SC-3.5.2 reference-device calibration) +
Phase 4 rows (WebView behaviour, real-page extraction, 4.11 release
gate — Phase 8.2). A row is DONE only with a measurement + evidence
on a phone.

## 6. Handoffs + test inventory + quickstart verification

- Cross-phase handoffs: `logs/handoffs.md` (T110) — Phase 4 browser
  (composite LinkRefresher bound with both slots null — browser slot
  waits on `BrowserBridge` T031, extractor slot on Phase 5 T133),
  Phase 5 extractor (no stream resolution in 3.11 preview), Phase 6
  NIA (`nia_enabled`, `hash_index`, `host_history` read-only), Phase
  7 MCP (`DownloadCommands` over MCP, no rebuild; relay ownership
  decision still open, FR-738), Phase 9 torrent (008 arbiter handoff
  stands).
- Test inventory: `logs/test-inventory.md` (T108) — per-module counts
  for the final full pass + per-file inventory (114 files, 935
  `@Test`).
- Quickstart §2–§3 verified (T107): §3.2 step 1 omitted the Phase 4
  suites — fixed in `quickstart.md` to the 10-suite command actually
  run; step-2 filters (`*PowerFeaturesTest*`, `*FtsSearchTest*`)
  verified to exist; §3.1 harness recipe matches the runs; §3.3
  negative greps all clean (2 clipboard hits verified
  foreground-only; credential hits are the ZIP password prompt,
  redaction, and exclusion lists — no stored/logged secret).

## 7. Tasks ticked

- Spec 009 lane A T001–T024 ticked: covered by green runs in the
  final full pass (:feature-downloads 84/84, :app 93/93, :core-data
  59/59, :automation 10/10, :core-runtime 90/90). The gate overall
  stays red on §4 items, none of which touch lane A code — all four
  are Phase 2 areas (sc007, link-expiry, SpeedLimiter ×2), not spec
  009 tasks.
- Spec 009 T030/T032 ticked (verified DONE in tree, round 12).
- Spec 009 T107–T110 ticked (this proof's §6 + logs).
- Spec 009 total: 82 + 30 = **112/112 checkboxes**. The checkbox
  count is complete AND the gate verdict (§0) is still "not green":
  both are true at once — every spec 009 task is done, while the
  combined gate's `:core-engine` suite carries 4 open items from
  Phase 2 (§4). The checkboxes record task completion; this proof
  records the gate verdict. Neither hides the other.
- Spec 010: no ticks in this round (Phase 4 code was already
  ticked 37/152 by its lanes; the gate does not tick Phase 5 tasks).

## 8. Logs index

- `logs/gate-fd-round12-report.md` — round 12 record (fd + :app +
  full pass).
- `logs/gate-round13-core-engine-report.md` — round 13 record
  (:core-engine diagnosis + 2 attempts + forbidden post-mortem).
- `logs/gate-final-units.log` — final full pass (22m 34s).
- `logs/gate-core-engine-diag.log`, `logs/gate-core-engine-rerun.log`,
  `logs/gate-core-engine-rerun2.log` — round-13 runs.
- `logs/gate-lint-assemble.log` (BUILD SUCCESSFUL 8m 5s),
  `logs/gate-lint-rerun.log` (:app:lintDebug re-run, 0 errors).
- `logs/test-inventory.md`, `logs/open-on-device-rows.md`,
  `logs/handoffs.md`.

## 9. Follow-up — forbidden-all-connections flake FIXED (2026-11-28 ~18:08 PKT)

- The specified fix from the round-13 post-mortem was applied exactly: `DelayedProbe` replaced by `GateProbe` (probe suspends on a `CompletableDeferred` gate); `enqueue()` runs in an `async` coroutine; the id is learned by polling `repository.getByStatus(PROBING)`; the collector subscribes and its first synthetic event is awaited; then the gate opens and `LinkExpired` is collected live. One test-file change only (`RetryHarnessTest.kt`); no production code touched.
- Attempt 1 (`RetryHarnessTest` only): **26/26 GREEN**, BUILD SUCCESSFUL 2m 18s.
- Attempt 2 (full `:core-engine:testDebugUnitTest`): **339 tests: 336 pass, 2 fail, 1 skip**. `forbidden-all-connections` PASSED under full-suite parallel load. sc007 PASSED this run (4.672 s) — timing-sensitive, within known variance from Phase 2.3 (2 passes / 8 fails across 10 live runs), NOT a fix; sc007 stays owner-accepted as a baseline.
- **`:core-engine` now stands at 2 failures**, both known SpeedLimiter items: re-split under a cap (SC-5.1 PARTIAL) and presence flip (SC-5.4 FAIL). No new combined 935-test total is claimed — the combined total was not re-run.
- §4's open-item count is therefore 2 (both SpeedLimiter), not 4; §0's verdict "not green" still stands on those 2. Record: `logs/gate-forbidden-followup-report.md`.
