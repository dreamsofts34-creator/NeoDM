# Test inventory — Phase 3+4 combined gate (spec 009, T108)

Static counts are `@Test` annotations in the real tree, counted
2026-11-28 03:44 UTC (114 files, 929 annotations — the 929 includes
one `@Test` mention inside a KDoc comment in ExtractorContractTest;
executed counts below are the authority). Executed counts are from
fresh JUnit XMLs only (mtime >= the run's start cutoff); a failed
compile leaves stale green XMLs, so stale files are excluded.

## Round 3 (2026-11-28 ~03:13–03:31 UTC, cutoff 03:13:11 UTC)

| Module | Test files | @Test (static) | Executed | Passed | Failed | Skipped |
|---|---|---|---|---|---|---|
| :app | 20 | 92 | 0 — NEVER RAN | — | — | — |
| :feature-downloads | 18 | 78 | 0 — NEVER RAN | — | — | — |
| :core-data | 7 | 59 | 59 | 56 | 3 | 0 |
| :core-engine | 26 | 339 | 339 | 331 | 7 | 1 |
| :core-network | 7 | 68 | 68 | 68 | 0 | 0 |
| :core-runtime | 10 | 90 | 90 | 90 | 0 | 0 |
| :automation | 2 | 10 | 10 | 10 | 0 | 0 |
| :feature-browser | 13 | 117 | 117 | 110 | 7 | 0 |
| :feature-extractor | 2 | 6 | 3 | 2 | 1 | 0 |
| :harness | 8 | 69 | 69 | 69 | 0 | 0 |
| **Total** | **114** | **929** | **755** | **736** | **18** | **1** |

Why :app and :feature-downloads never ran in round 3:
`:feature-downloads:compileDebugKotlin` failed on
`DiagnosticsScreen.kt:19:34 Unresolved reference 'HealLogEntry'` —
no such type exists; the real type is `HealLogEntity`. `:app`
depends on `:feature-downloads`, so its suite never started either.
Fixed after round 3 (type corrected to `HealLogEntity`); both suites
run in round 4.

Why :feature-extractor executed only 3 of 6 static annotations:
`ExtractorContractTest` failed class initialization
(`unimplementedExtractorViolatesTheContract` was a non-void test
method), so its 3 methods never ran; only the 2
`ExtractorFeatureTest` methods + the `initializationError` entry
executed. Fixed after round 3; re-run in round 4.

Round-3 failures (18): see `proof.md` §3 — sc007 (owner-accepted),
PowerFeaturesTest referer, QueueHarnessTest nextToStart (spec gap),
ResumeHarnessTest engine-restart leg, RetryHarnessTest
EpisodeExhausted leg, SpeedLimiter x2 (carried), LinkRefreshFlowTest
x7, ExtractorContractTest initializationError, CredentialStoreTest
lost-key, FtsSearchTest index-rebuild, MigrationTest trigger count.

## Round 4 (2026-11-28, cutoff 03:41:53 UTC)

Targeted re-run of the fixed classes + the two never-run suites
(`:app` and `:feature-downloads` full; `:core-data` CredentialStore /
FtsSearch / Migration; `:core-engine` PowerFeatures / Resume /
Retry; `:feature-browser` LinkRefreshFlow; `:feature-extractor`
ExtractorContract). Log: `gate-round4-units.log`. Results to be
filled here when the run completes. (Rounds 5–11 are recorded in the
per-round gate logs, not in this file; the final full pass below is
the authoritative count.)

## Final full pass (round 12, 2026-11-28 ~11:15–11:38 PKT)

One `--continue` invocation of all ten suites, fresh harness restart,
`NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080
NEODM_HARNESS_FILE_SIZE=67108864`. Log: `logs/gate-final-units.log`
(**BUILD FAILED in 22m 34s**). Static counts re-counted 2026-11-28
12:36 UTC: 114 files, 935 `@Test` annotations (feature-downloads is
19 files / 84 now — `CardSemanticsProbeTest.kt` added in round 12).
Executed counts from fresh JUnit XMLs.

| Module | Test files | @Test (static) | Executed | Passed | Failed | Skipped |
|---|---|---|---|---|---|---|
| :app | 20 | 93 | 93 | 93 | 0 | 0 |
| :feature-downloads | 19 | 84 | 84 | 84 | 0 | 0 |
| :core-data | 7 | 59 | 59 | 59 | 0 | 0 |
| :core-engine | 26 | 339 | 339 | 331 | 8 | 1 |
| :core-network | 7 | 68 | 68 | 68 | 0 | 0 |
| :core-runtime | 10 | 90 | 90 | 90 | 0 | 0 |
| :automation | 2 | 10 | 10 | 10 | 0 | 0 |
| :feature-browser | 13 | 117 | 117 | 117 | 0 | 0 |
| :feature-extractor | 2 | 6 | 6 | 6 | 0 | 0 |
| :harness | 8 | 69 | 69 | 69 | 0 | 0 |
| **Total** | **114** | **935** | **935** | **927** | **8** | **1** |

All 8 failures in `:core-engine`: sc007 (owner-accepted), 2×
QueueHarnessTest, 3× RetryHarnessTest, 2× SpeedLimiterHarnessTest
(known). `:harness:test` showed UP-TO-DATE in the log (cached green);
its 69/69 are the fresh XMLs on disk. See `proof.md` §3 and
`logs/gate-fd-round12-report.md` + `logs/gate-round13-core-engine-report.md`.

## `:core-engine` fix attempts (round 13)

- Diagnostic (filtered QueueHarnessTest + RetryHarnessTest):
  RetryHarnessTest 26/26, QueueHarnessTest 8/9 (kill flake only).
  Log: `logs/gate-core-engine-diag.log`.
- Attempt 1 (full suite): 339 executed, 334 passed, 5 failed, 1
  skipped (kill/slow backfire, sc007, 8-connections collateral,
  re-split, presence-flip). Log: `logs/gate-core-engine-rerun.log`.
- Attempt 2 (full suite): 339 executed, 335 passed, 4 failed, 1
  skipped (sc007, forbidden-all-connections flake, re-split,
  presence-flip). Log: `logs/gate-core-engine-rerun2.log`.
- Attempts exhausted (max 2 per module). The forbidden fix is
  specified in `logs/gate-round13-core-engine-report.md` for a
  follow-up round.

## Per-file inventory (current tree, 2026-11-28 12:36 UTC)

Method: one row per `*Test.kt` under `src/test`. Env is mechanical:
Robolectric UI = imports Robolectric/compose-test; real harness =
`*HarnessTest` (runs against the real harness when
`NEODM_HARNESS_BASE_URL` is set, else the fake); fake harness =
references `FakeHarness`/`ScenarioServer` without the HarnessTest
name; unit = everything else. SCs are the `SC-x.y` identifiers cited
inside the file (blank = the file cites none; its micro-phase/SC
mapping lives in `tasks.md`, not in the file). Counts: 114 files,
935 `@Test`.

| Module | File | Env | SCs cited |
|---|---|---|---|
| :app | ApplicationIdTest.kt | unit | — |
| :app | ArchitectureTest.kt | Robolectric UI | SC-3.8.3 |
| :app | CompositeLinkRefresherTest.kt | unit | — |
| :app | HealthScreenTest.kt | unit | SC-008 |
| :app | ModuleSetTest.kt | unit | — |
| :app | BootHandlerTest.kt | unit | — |
| :app | ChunkRunnerTest.kt | unit | — |
| :app | ExactAlarmHostTest.kt | unit | — |
| :app | ForbiddenPermissionsTest.kt | unit | SC-8.3 |
| :app | HostSelectorTest.kt | unit | — |
| :app | SchedulerRunnerTest.kt | unit | SC-3.5.3 |
| :app | UidtHostTest.kt | unit | — |
| :app | WorkChunkHostTest.kt | unit | — |
| :app | DownloadNotificationsTest.kt | Robolectric UI | SC-3.3.2 |
| :app | OnboardingTest.kt | Robolectric UI | SC-3.9.1 |
| :app | AwayDetectionTest.kt | unit | SC-3.7.1 |
| :app | PrivacyTest.kt | unit | SC-3.13.3 |
| :app | ClipboardPromptTest.kt | Robolectric UI | SC-3.12.1 |
| :app | QuickAccessTest.kt | unit | SC-3.12.2 |
| :app | ThemeTest.kt | Robolectric UI | SC-3.13.1 |
| :feature-downloads | AccessibilityTest.kt | Robolectric UI | SC-3.13.2 |
| :feature-downloads | AddDownloadTest.kt | Robolectric UI | SC-3.1.1 |
| :feature-downloads | BatchAddTest.kt | unit | SC-3.8.1 |
| :feature-downloads | BulkActionsTest.kt | Robolectric UI | SC-3.8.2 |
| :feature-downloads | CardSemanticsProbeTest.kt | Robolectric UI | — (round-12 regression test for formatBytes) |
| :feature-downloads | CategoryTest.kt | unit | SC-3.2.2 |
| :feature-downloads | DiagnosticsTest.kt | Robolectric UI | SC-3.9.3 |
| :feature-downloads | DownloadDetailTest.kt | Robolectric UI | SC-3.3.1 |
| :feature-downloads | DownloadsFeatureTest.kt | unit | — |
| :feature-downloads | DownloadsListTest.kt | Robolectric UI | SC-3.2.1, SC-3.3.3 |
| :feature-downloads | HelpScreenTest.kt | unit | SC-3.9.2 |
| :feature-downloads | PatternMirrorTest.kt | unit | — |
| :feature-downloads | PerDownloadOptionsTest.kt | unit | SC-3.6.3 |
| :feature-downloads | PostProcessTest.kt | unit | SC-3.11.1 |
| :feature-downloads | PowerProfilesTest.kt | unit | — |
| :feature-downloads | PreviewTest.kt | Robolectric UI | SC-3.11.2 |
| :feature-downloads | SchedulerTest.kt | unit | SC-3.5.1, SC-3.5.2 |
| :feature-downloads | SettingsTest.kt | unit | SC-3.6.1 |
| :feature-downloads | StorageManagerTest.kt | unit | SC-3.10.2 |
| :core-data | CredentialStoreTest.kt | unit | SC-3.6.2 |
| :core-data | DataModuleTest.kt | unit | — |
| :core-data | DataTest.kt | unit | SC-005 |
| :core-data | DatabaseHealthGateTest.kt | unit | — |
| :core-data | FtsSearchTest.kt | Robolectric UI | SC-3.10.1 |
| :core-data | MigrationTest.kt | unit | — |
| :core-data | QueueTest.kt | Robolectric UI | SC-3.4.2 |
| :core-engine | ChaosTest.kt | fake harness | SC-12.1, SC-12.2, SC-12.4 |
| :core-engine | ConnectionPolicyTest.kt | unit | — |
| :core-engine | DownloadStateMachineTest.kt | unit | — |
| :core-engine | EngineFaultTest.kt | fake harness | SC-008, SC-12.1 |
| :core-engine | EngineHarnessTest.kt | real harness | SC-001–SC-004 (et al.) |
| :core-engine | EngineTest.kt | fake harness | — |
| :core-engine | ErrorClassifierTest.kt | unit | — |
| :core-engine | ErrorHarnessTest.kt | real harness | SC-006 |
| :core-engine | FtpCredentialStoreTest.kt | fake harness | — |
| :core-engine | FtpHarnessTest.kt | real harness | — |
| :core-engine | HostLimitsHarnessTest.kt | real harness | SC-6.1 |
| :core-engine | HostWaitRegistryTest.kt | unit | — |
| :core-engine | HotPathTest.kt | fake harness | SC-13.2 |
| :core-engine | NetworkPolicyHarnessTest.kt | real harness | — |
| :core-engine | NetworkPolicyTest.kt | unit | — |
| :core-engine | PowerFeaturesTest.kt | fake harness | — |
| :core-engine | ProxyHarnessTest.kt | real harness | — |
| :core-engine | PublishStreamTest.kt | unit | — |
| :core-engine | QueueHarnessTest.kt | real harness | SC-3.4.1, SC-3.4.3 |
| :core-engine | RecoveryTest.kt | unit | — |
| :core-engine | ResumeHarnessTest.kt | real harness | SC-001, SC-003–SC-005 |
| :core-engine | ResumeTest.kt | fake harness | — |
| :core-engine | RetryHarnessTest.kt | real harness | SC-001, SC-007, SC-008, SC-12.1 |
| :core-engine | SegmentPlannerTest.kt | unit | SC-001, SC-003 |
| :core-engine | SpeedLimiterHarnessTest.kt | real harness | — |
| :core-engine | VerifyHarnessTest.kt | real harness | SC-7.1, SC-7.2 |
| :core-network | NetworkModuleTest.kt | unit | — |
| :core-network | ProbeHarnessTest.kt | real harness | SC-005 |
| :core-network | ProbeTest.kt | unit | — |
| :core-network | ProxySupportTest.kt | unit | — |
| :core-network | RetryAfterTest.kt | unit | — |
| :core-network | ThrottledSourceTest.kt | unit | — |
| :core-network | TokenBucketTest.kt | unit | — |
| :core-runtime | DeviceProfileTest.kt | unit | SC-13.1 |
| :core-runtime | DoctorTest.kt | unit | SC-12.2 |
| :core-runtime | HealLogTest.kt | unit | SC-12.5 |
| :core-runtime | HealthTest.kt | unit | SC-008 |
| :core-runtime | JournalSnapshotTest.kt | unit | SC-12.2 |
| :core-runtime | PressureReactionTest.kt | unit | SC-13.3 |
| :core-runtime | RuntimeModuleTest.kt | unit | — |
| :core-runtime | RuntimeTest.kt | unit | — |
| :core-runtime | SafeModeTest.kt | unit | SC-12.3 |
| :core-runtime | SupervisorTest.kt | unit | — |
| :automation | AutomationModuleTest.kt | unit | — |
| :automation | DownloadCommandsTest.kt | unit | — |
| :feature-browser | AdBlockerTest.kt | unit | — |
| :feature-browser | BlobDownloadTest.kt | unit | — |
| :feature-browser | BrowserArchitectureTest.kt | unit | — |
| :feature-browser | BrowserFeatureTest.kt | unit | — |
| :feature-browser | DownloadCaptureTest.kt | unit | — |
| :feature-browser | HistoryPerfTest.kt | unit | SC-4.9 |
| :feature-browser | IncognitoTest.kt | unit | — |
| :feature-browser | LinkRefreshFlowTest.kt | unit | — |
| :feature-browser | MediaSnifferTest.kt | unit | — |
| :feature-browser | OmniboxTest.kt | unit | — |
| :feature-browser | TabCapTest.kt | unit | — |
| :feature-browser | TabStateTest.kt | unit | — |
| :feature-browser | WebPlatformTest.kt | unit | — |
| :feature-extractor | ExtractorContractTest.kt | unit | — |
| :feature-extractor | ExtractorFeatureTest.kt | unit | — |
| :harness | ConnectionLogTest.kt | unit | SC-003 |
| :harness | ExtensibilityTest.kt | unit | SC-005 |
| :harness | RangeSupportTest.kt | unit | — |
| :harness | RequestLogTest.kt | unit | — |
| :harness | ResumabilityTest.kt | unit | SC-002 |
| :harness | ScenarioContractTest.kt | unit | — |
| :harness | ScenariosDocTest.kt | unit | SC-006 |
| :harness | SlowRangeScenarioTest.kt | unit | — |
