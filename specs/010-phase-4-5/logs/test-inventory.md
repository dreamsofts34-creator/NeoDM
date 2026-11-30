# Test-file inventory — Phases 4–5 (gate record, T150)

Every test file written across T001–T148, with the module,
@Test annotation count, and the harness env it runs in.
Static counts are from the tree at gate close; executed
counts are from the Phase 5 gate runs (see proof.md).
One `@Test` mention inside a KDoc comment in
ExtractorContractTest counts as an annotation here but is
not an executed test; the 6 ReleaseGateTest tests (T145)
were compile-checked only, never executed (per the task).

## Executed totals (final gate state)

| Module | Executed | Pass | Fail | Skip | Env |
|--------|----------|------|------|------|-----|
| core-engine | 357 | 351 | 6 | 1 | JVM + real harness |
| core-data | 59 | 59 | 0 | 0 | JVM (Room) |
| core-network | 68 | 68 | 0 | 0 | JVM |
| core-runtime | 90 | 90 | 0 | 0 | JVM |
| feature-downloads | 84 | 84 | 0 | 0 | JVM + Robolectric |
| feature-browser | 117 | 117 | 0 | 0 | JVM + Robolectric + real harness |
| feature-extractor | 74 | 74 | 0 | 0 | JVM |
| automation | 10 | 10 | 0 | 0 | JVM |
| app | 93 | 93 | 0 | 0 | JVM + Robolectric |
| harness | 69 | 69 | 0 | 0 | JVM (harness self-tests) |
| **Total** | **1021** | **1014** | **6** | **1** | |

The 1 skip is `real128ConnectionsDownloadMatchesHash` (needs a
128 MiB harness restart — expected). The 6 core-engine
failures are sc007 (owner-accepted), SpeedLimiter re-split
(SC-5.1 PARTIAL), presence flip (SC-5.4 FAIL), stored caps
(flake, 180 s timeout, passed in re-run 2), short-expiry
seg2 (SC-5.5, extractor double-fetch), AES pause stall
(SC-5.3 pause leg, undiagnosed stall — see proof.md).

## Files by module (`@Test` annotations per file)

### core-engine

| @Test | File |
|------:|------|
| 18 | `java/com/dreamsofts/neodm/engine/ChaosTest.kt` |
| 7 | `java/com/dreamsofts/neodm/engine/ConnectionPolicyTest.kt` |
| 9 | `java/com/dreamsofts/neodm/engine/DownloadStateMachineTest.kt` |
| 18 | `java/com/dreamsofts/neodm/engine/EngineFaultTest.kt` |
| 49 | `java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` |
| 11 | `java/com/dreamsofts/neodm/engine/EngineTest.kt` |
| 27 | `java/com/dreamsofts/neodm/engine/ErrorClassifierTest.kt` |
| 8 | `java/com/dreamsofts/neodm/engine/ErrorHarnessTest.kt` |
| 1 | `java/com/dreamsofts/neodm/engine/FtpCredentialStoreTest.kt` |
| 7 | `java/com/dreamsofts/neodm/engine/FtpHarnessTest.kt` |
| 3 | `java/com/dreamsofts/neodm/engine/HostLimitsHarnessTest.kt` |
| 5 | `java/com/dreamsofts/neodm/engine/HostWaitRegistryTest.kt` |
| 4 | `java/com/dreamsofts/neodm/engine/HotPathTest.kt` |
| 11 | `java/com/dreamsofts/neodm/engine/NetworkPolicyHarnessTest.kt` |
| 17 | `java/com/dreamsofts/neodm/engine/NetworkPolicyTest.kt` |
| 4 | `java/com/dreamsofts/neodm/engine/PlaylistHarnessTest.kt` |
| 5 | `java/com/dreamsofts/neodm/engine/PlaylistRefreshTest.kt` |
| 9 | `java/com/dreamsofts/neodm/engine/PlaylistStateTest.kt` |
| 14 | `java/com/dreamsofts/neodm/engine/PowerFeaturesTest.kt` |
| 9 | `java/com/dreamsofts/neodm/engine/ProxyHarnessTest.kt` |
| 5 | `java/com/dreamsofts/neodm/engine/PublishStreamTest.kt` |
| 9 | `java/com/dreamsofts/neodm/engine/QueueHarnessTest.kt` |
| 15 | `java/com/dreamsofts/neodm/engine/RecoveryTest.kt` |
| 10 | `java/com/dreamsofts/neodm/engine/ResumeHarnessTest.kt` |
| 13 | `java/com/dreamsofts/neodm/engine/ResumeTest.kt` |
| 26 | `java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` |
| 26 | `java/com/dreamsofts/neodm/engine/SegmentPlannerTest.kt` |
| 12 | `java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` |
| 5 | `java/com/dreamsofts/neodm/engine/VerifyHarnessTest.kt` |
### core-data

| @Test | File |
|------:|------|
| 4 | `java/com/dreamsofts/neodm/data/CredentialStoreTest.kt` |
| 5 | `java/com/dreamsofts/neodm/data/DataModuleTest.kt` |
| 22 | `java/com/dreamsofts/neodm/data/DataTest.kt` |
| 9 | `java/com/dreamsofts/neodm/data/DatabaseHealthGateTest.kt` |
| 5 | `java/com/dreamsofts/neodm/data/FtsSearchTest.kt` |
| 9 | `java/com/dreamsofts/neodm/data/MigrationTest.kt` |
| 5 | `java/com/dreamsofts/neodm/data/QueueTest.kt` |
### core-network

| @Test | File |
|------:|------|
| 3 | `java/com/dreamsofts/neodm/network/NetworkModuleTest.kt` |
| 8 | `java/com/dreamsofts/neodm/network/ProbeHarnessTest.kt` |
| 21 | `java/com/dreamsofts/neodm/network/ProbeTest.kt` |
| 21 | `java/com/dreamsofts/neodm/network/ProxySupportTest.kt` |
| 5 | `java/com/dreamsofts/neodm/network/RetryAfterTest.kt` |
| 3 | `java/com/dreamsofts/neodm/network/ThrottledSourceTest.kt` |
| 7 | `java/com/dreamsofts/neodm/network/TokenBucketTest.kt` |
### core-runtime

| @Test | File |
|------:|------|
| 11 | `java/com/dreamsofts/neodm/runtime/DeviceProfileTest.kt` |
| 10 | `java/com/dreamsofts/neodm/runtime/DoctorTest.kt` |
| 9 | `java/com/dreamsofts/neodm/runtime/HealLogTest.kt` |
| 6 | `java/com/dreamsofts/neodm/runtime/HealthTest.kt` |
| 9 | `java/com/dreamsofts/neodm/runtime/JournalSnapshotTest.kt` |
| 9 | `java/com/dreamsofts/neodm/runtime/PressureReactionTest.kt` |
| 2 | `java/com/dreamsofts/neodm/runtime/RuntimeModuleTest.kt` |
| 10 | `java/com/dreamsofts/neodm/runtime/RuntimeTest.kt` |
| 10 | `java/com/dreamsofts/neodm/runtime/SafeModeTest.kt` |
| 14 | `java/com/dreamsofts/neodm/runtime/SupervisorTest.kt` |
### feature-downloads

| @Test | File |
|------:|------|
| 4 | `java/com/dreamsofts/neodm/downloads/AccessibilityTest.kt` |
| 7 | `java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` |
| 3 | `java/com/dreamsofts/neodm/downloads/BatchAddTest.kt` |
| 4 | `java/com/dreamsofts/neodm/downloads/BulkActionsTest.kt` |
| 4 | `java/com/dreamsofts/neodm/downloads/CardSemanticsProbeTest.kt` |
| 3 | `java/com/dreamsofts/neodm/downloads/CategoryTest.kt` |
| 3 | `java/com/dreamsofts/neodm/downloads/DiagnosticsTest.kt` |
| 3 | `java/com/dreamsofts/neodm/downloads/DownloadDetailTest.kt` |
| 2 | `java/com/dreamsofts/neodm/downloads/DownloadsFeatureTest.kt` |
| 8 | `java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt` |
| 3 | `java/com/dreamsofts/neodm/downloads/HelpScreenTest.kt` |
| 5 | `java/com/dreamsofts/neodm/downloads/PatternMirrorTest.kt` |
| 4 | `java/com/dreamsofts/neodm/downloads/PerDownloadOptionsTest.kt` |
| 6 | `java/com/dreamsofts/neodm/downloads/PostProcessTest.kt` |
| 3 | `java/com/dreamsofts/neodm/downloads/PowerProfilesTest.kt` |
| 5 | `java/com/dreamsofts/neodm/downloads/PreviewTest.kt` |
| 9 | `java/com/dreamsofts/neodm/downloads/SchedulerTest.kt` |
| 4 | `java/com/dreamsofts/neodm/downloads/SettingsTest.kt` |
| 4 | `java/com/dreamsofts/neodm/downloads/StorageManagerTest.kt` |
### feature-browser

| @Test | File |
|------:|------|
| 13 | `java/com/dreamsofts/neodm/browser/AdBlockerTest.kt` |
| 11 | `java/com/dreamsofts/neodm/browser/BlobDownloadTest.kt` |
| 1 | `java/com/dreamsofts/neodm/browser/BrowserArchitectureTest.kt` |
| 2 | `java/com/dreamsofts/neodm/browser/BrowserFeatureTest.kt` |
| 9 | `java/com/dreamsofts/neodm/browser/DownloadCaptureTest.kt` |
| 2 | `java/com/dreamsofts/neodm/browser/HistoryPerfTest.kt` |
| 4 | `java/com/dreamsofts/neodm/browser/IncognitoTest.kt` |
| 10 | `java/com/dreamsofts/neodm/browser/LinkRefreshFlowTest.kt` |
| 15 | `java/com/dreamsofts/neodm/browser/MediaSnifferTest.kt` |
| 8 | `java/com/dreamsofts/neodm/browser/OmniboxTest.kt` |
| 6 | `java/com/dreamsofts/neodm/browser/ReleaseGateTest.kt` |
| 8 | `java/com/dreamsofts/neodm/browser/TabCapTest.kt` |
| 14 | `java/com/dreamsofts/neodm/browser/TabStateTest.kt` |
| 20 | `java/com/dreamsofts/neodm/browser/WebPlatformTest.kt` |
### feature-extractor

| @Test | File |
|------:|------|
| 8 | `java/com/dreamsofts/neodm/extractor/DashParserTest.kt` |
| 1 | `java/com/dreamsofts/neodm/extractor/ExtractorArchitectureTest.kt` |
| 4 | `java/com/dreamsofts/neodm/extractor/ExtractorContractTest.kt` |
| 2 | `java/com/dreamsofts/neodm/extractor/ExtractorFeatureTest.kt` |
| 6 | `java/com/dreamsofts/neodm/extractor/ExtractorLinkRefreshTest.kt` |
| 2 | `java/com/dreamsofts/neodm/extractor/ExtractorVersionTest.kt` |
| 11 | `java/com/dreamsofts/neodm/extractor/HlsParserTest.kt` |
| 3 | `java/com/dreamsofts/neodm/extractor/MaintenanceDrillTest.kt` |
| 5 | `java/com/dreamsofts/neodm/extractor/MediaFlowTest.kt` |
| 8 | `java/com/dreamsofts/neodm/extractor/ParserLimitsTest.kt` |
| 9 | `java/com/dreamsofts/neodm/extractor/RemuxTest.kt` |
| 15 | `java/com/dreamsofts/neodm/extractor/SiteExtractorTest.kt` |
### automation

| @Test | File |
|------:|------|
| 2 | `java/com/dreamsofts/neodm/automation/AutomationModuleTest.kt` |
| 8 | `java/com/dreamsofts/neodm/automation/DownloadCommandsTest.kt` |
### app

| @Test | File |
|------:|------|
| 1 | `java/com/dreamsofts/neodm/ApplicationIdTest.kt` |
| 14 | `java/com/dreamsofts/neodm/ArchitectureTest.kt` |
| 5 | `java/com/dreamsofts/neodm/CompositeLinkRefresherTest.kt` |
| 6 | `java/com/dreamsofts/neodm/HealthScreenTest.kt` |
| 2 | `java/com/dreamsofts/neodm/ModuleSetTest.kt` |
| 2 | `java/com/dreamsofts/neodm/execution/BootHandlerTest.kt` |
| 5 | `java/com/dreamsofts/neodm/execution/ChunkRunnerTest.kt` |
| 4 | `java/com/dreamsofts/neodm/execution/ExactAlarmHostTest.kt` |
| 1 | `java/com/dreamsofts/neodm/execution/ForbiddenPermissionsTest.kt` |
| 4 | `java/com/dreamsofts/neodm/execution/HostSelectorTest.kt` |
| 4 | `java/com/dreamsofts/neodm/execution/SchedulerRunnerTest.kt` |
| 6 | `java/com/dreamsofts/neodm/execution/UidtHostTest.kt` |
| 6 | `java/com/dreamsofts/neodm/execution/WorkChunkHostTest.kt` |
| 5 | `java/com/dreamsofts/neodm/notifications/DownloadNotificationsTest.kt` |
| 4 | `java/com/dreamsofts/neodm/onboarding/OnboardingTest.kt` |
| 6 | `java/com/dreamsofts/neodm/presence/AwayDetectionTest.kt` |
| 3 | `java/com/dreamsofts/neodm/privacy/PrivacyTest.kt` |
| 6 | `java/com/dreamsofts/neodm/quickaccess/ClipboardPromptTest.kt` |
| 4 | `java/com/dreamsofts/neodm/quickaccess/QuickAccessTest.kt` |
| 5 | `java/com/dreamsofts/neodm/theme/ThemeTest.kt` |
### harness

| @Test | File |
|------:|------|
| 3 | `kotlin/com/dreamsofts/neodm/harness/ConnectionLogTest.kt` |
| 1 | `kotlin/com/dreamsofts/neodm/harness/ExtensibilityTest.kt` |
| 18 | `kotlin/com/dreamsofts/neodm/harness/RangeSupportTest.kt` |
| 2 | `kotlin/com/dreamsofts/neodm/harness/RequestLogTest.kt` |
| 1 | `kotlin/com/dreamsofts/neodm/harness/ResumabilityTest.kt` |
| 33 | `kotlin/com/dreamsofts/neodm/harness/ScenarioContractTest.kt` |
| 1 | `kotlin/com/dreamsofts/neodm/harness/ScenariosDocTest.kt` |
| 10 | `kotlin/com/dreamsofts/neodm/harness/SlowRangeScenarioTest.kt` |
