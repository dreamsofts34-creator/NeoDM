# Test-file inventory (SC-7.11, T098)

**Date**: 2026-11-29 (combined Phase 6–7 gate) · **Scope**: every test file in the tree across Phases 1–10 as built.
**Counts are annotation counts** (`@Test` in the file), not executed results — per T098. Executed results for this gate are in `proof.md`; the annotation totals match the executed totals exactly (1,187 + 16 relay).

## Module → story / SC map

| Module | Tests | Phase / story | Harness |
|---|---|---|---|
| `:app` | 100 | Phase 3 UI, 7.7 settings UI, ModuleSet/Architecture gates | unit (Robolectric) |
| `:core-runtime` | 90 | Phase 0–2 runtime (queue, settings, NIA host history) | unit/fake |
| `:core-data` | 63 | Phase 3.1/3.4 data (Room, queue promotion, migrations) | unit (real Room on JVM) |
| `:core-network` | 68 | Phase 1–2 network (probe, HTTP client, proxy, FTP) | unit/fake |
| `:core-engine` | 412 | Phase 1–2 engine + 6.1/6.4 NIA + 2.10 proxy + SC-003/004/007 | fake+real (harness) |
| `:feature-downloads` | 97 | Phase 3 UI (list/detail/preview, a11y) | unit (Robolectric) |
| `:feature-browser` | 123 | Phase 4 browser + 7.6 extract | unit (Robolectric) |
| `:feature-extractor` | 74 | Phase 5 extractor (HLS/DASH, sites) | unit/fake |
| `:feature-torrent` | 1 | Phase 9 placeholder (not built yet) | unit |
| `:automation` | 17 | Phase 6.0 NIA toggle gate | unit |
| `:mcp` | 73 | Phase 7 (7.2 LAN, 7.3 server, 7.4 relay, 7.5 pairing, 7.6 browser, 7.7 permissions, 7.8 audit, OAuth bridge) | fake+real |
| `:harness` | 69 | Phase 0 fault-injection harness itself (JVM) | unit (JVM, no harness) |
| `relay/` (TS) | 16 | Phase 7.4 relay + 7.9 OAuth bridge (vitest, Miniflare real Worker + DO) | node |

**Env key** (heuristic, from the file's imports — spot-checked, not hand-verified per file): `unit` = no harness (pure JVM/Robolectric); `fake` = FakeHarness/fakes only; `real` = real harness only; `fake+real` = runs against both (the harness legs `assumeTrue` out on the fake). Harness legs are the `*HarnessTest` / `Mcp*Test` files in `:core-engine` and `:mcp`.

**Totals**: 149 test files, 1,187 `@Test` annotations (+ 16 relay tests in 2 files = 1,203 checks in the tree). Per-module annotation counts match the gate's executed counts exactly (see `proof.md` §2).

## Per-file table

| File | @Test | Env |
|---|---|---|
| `app/src/test/java/com/dreamsofts/neodm/ApplicationIdTest.kt` | 1 | unit |
| `app/src/test/java/com/dreamsofts/neodm/ArchitectureTest.kt` | 14 | unit |
| `app/src/test/java/com/dreamsofts/neodm/CompositeLinkRefresherTest.kt` | 5 | unit |
| `app/src/test/java/com/dreamsofts/neodm/HealthScreenTest.kt` | 6 | unit |
| `app/src/test/java/com/dreamsofts/neodm/ModuleSetTest.kt` | 2 | unit |
| `app/src/test/java/com/dreamsofts/neodm/UiRoutingTest.kt` | 2 | fake |
| `app/src/test/java/com/dreamsofts/neodm/execution/BootHandlerTest.kt` | 2 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/ChunkRunnerTest.kt` | 5 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/ExactAlarmHostTest.kt` | 4 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/ForbiddenPermissionsTest.kt` | 1 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/HostSelectorTest.kt` | 4 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/SchedulerRunnerTest.kt` | 4 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/UidtHostTest.kt` | 6 | unit |
| `app/src/test/java/com/dreamsofts/neodm/execution/WorkChunkHostTest.kt` | 6 | unit |
| `app/src/test/java/com/dreamsofts/neodm/notifications/DownloadNotificationsTest.kt` | 5 | unit |
| `app/src/test/java/com/dreamsofts/neodm/onboarding/OnboardingTest.kt` | 4 | unit |
| `app/src/test/java/com/dreamsofts/neodm/presence/AwayDetectionTest.kt` | 6 | unit |
| `app/src/test/java/com/dreamsofts/neodm/privacy/PrivacyTest.kt` | 3 | unit |
| `app/src/test/java/com/dreamsofts/neodm/quickaccess/ClipboardPromptTest.kt` | 6 | unit |
| `app/src/test/java/com/dreamsofts/neodm/quickaccess/QuickAccessTest.kt` | 4 | unit |
| `app/src/test/java/com/dreamsofts/neodm/theme/ThemeTest.kt` | 5 | unit |
| `app/src/test/java/com/dreamsofts/neodm/ui/settings/MuseConnectScreenTest.kt` | 5 | fake |
| `automation/src/test/java/com/dreamsofts/neodm/automation/AutomationModuleTest.kt` | 2 | unit |
| `automation/src/test/java/com/dreamsofts/neodm/automation/DownloadCommandsTest.kt` | 15 | fake |
| `core-data/src/test/java/com/dreamsofts/neodm/data/CredentialStoreTest.kt` | 5 | fake |
| `core-data/src/test/java/com/dreamsofts/neodm/data/DataModuleTest.kt` | 6 | unit |
| `core-data/src/test/java/com/dreamsofts/neodm/data/DataTest.kt` | 22 | unit |
| `core-data/src/test/java/com/dreamsofts/neodm/data/DatabaseHealthGateTest.kt` | 9 | unit |
| `core-data/src/test/java/com/dreamsofts/neodm/data/FtsSearchTest.kt` | 5 | unit |
| `core-data/src/test/java/com/dreamsofts/neodm/data/MigrationTest.kt` | 11 | unit |
| `core-data/src/test/java/com/dreamsofts/neodm/data/QueueTest.kt` | 5 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/AdaptiveControllerTest.kt` | 10 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ChaosTest.kt` | 18 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ConnectionPolicyTest.kt` | 7 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/DownloadStateMachineTest.kt` | 9 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/DuplicateCheckTest.kt` | 12 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/DuplicateHarnessTest.kt` | 4 | real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineFaultTest.kt` | 18 | real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` | 49 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTest.kt` | 11 | fake |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ErrorClassifierTest.kt` | 27 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ErrorHarnessTest.kt` | 8 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/FtpCredentialStoreTest.kt` | 1 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/FtpHarnessTest.kt` | 7 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/HealthCheckWorkerTest.kt` | 6 | fake |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/HostLimitsHarnessTest.kt` | 3 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/HostWaitRegistryTest.kt` | 5 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/HotPathTest.kt` | 4 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/NetworkPolicyHarnessTest.kt` | 11 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/NetworkPolicyTest.kt` | 17 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/NiaAdaptiveTest.kt` | 8 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/NiaHealthTest.kt` | 6 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/NiaToggleTest.kt` | 4 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistHarnessTest.kt` | 4 | real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistRefreshTest.kt` | 5 | fake |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistStateTest.kt` | 9 | fake |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/PowerFeaturesTest.kt` | 14 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ProxyHarnessTest.kt` | 9 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/PublishStreamTest.kt` | 5 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/QueueHarnessTest.kt` | 9 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/RecoveryTest.kt` | 15 | fake |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeHarnessTest.kt` | 10 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeTest.kt` | 13 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` | 26 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/SegmentPlannerTest.kt` | 26 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` | 12 | fake+real |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/SuggestionEngineTest.kt` | 5 | unit |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/VerifyHarnessTest.kt` | 5 | fake+real |
| `core-network/src/test/java/com/dreamsofts/neodm/network/NetworkModuleTest.kt` | 3 | unit |
| `core-network/src/test/java/com/dreamsofts/neodm/network/ProbeHarnessTest.kt` | 8 | real |
| `core-network/src/test/java/com/dreamsofts/neodm/network/ProbeTest.kt` | 21 | unit |
| `core-network/src/test/java/com/dreamsofts/neodm/network/ProxySupportTest.kt` | 21 | fake |
| `core-network/src/test/java/com/dreamsofts/neodm/network/RetryAfterTest.kt` | 5 | unit |
| `core-network/src/test/java/com/dreamsofts/neodm/network/ThrottledSourceTest.kt` | 3 | unit |
| `core-network/src/test/java/com/dreamsofts/neodm/network/TokenBucketTest.kt` | 7 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/DeviceProfileTest.kt` | 11 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/DoctorTest.kt` | 10 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/HealLogTest.kt` | 9 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/HealthTest.kt` | 6 | fake |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/JournalSnapshotTest.kt` | 9 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/PressureReactionTest.kt` | 9 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/RuntimeModuleTest.kt` | 2 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/RuntimeTest.kt` | 10 | fake |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/SafeModeTest.kt` | 10 | unit |
| `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/SupervisorTest.kt` | 14 | fake |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/AdBlockerTest.kt` | 13 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BlobDownloadTest.kt` | 11 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BrowserArchitectureTest.kt` | 1 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/BrowserFeatureTest.kt` | 2 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/DownloadCaptureTest.kt` | 9 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/HistoryPerfTest.kt` | 2 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/IncognitoTest.kt` | 4 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/LinkRefreshFlowTest.kt` | 10 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/MediaSnifferTest.kt` | 15 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/OmniboxTest.kt` | 8 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/ReleaseGateTest.kt` | 6 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/TabCapTest.kt` | 8 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/TabStateTest.kt` | 14 | unit |
| `feature-browser/src/test/java/com/dreamsofts/neodm/browser/WebPlatformTest.kt` | 20 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AccessibilityTest.kt` | 4 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadSuggestionTest.kt` | 10 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` | 7 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/BatchAddTest.kt` | 3 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/BulkActionsTest.kt` | 4 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/CardSemanticsProbeTest.kt` | 4 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/CategoryTest.kt` | 3 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DiagnosticsTest.kt` | 3 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadDetailTest.kt` | 3 | fake |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsFeatureTest.kt` | 2 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt` | 11 | fake |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/HelpScreenTest.kt` | 3 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PatternMirrorTest.kt` | 5 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PerDownloadOptionsTest.kt` | 4 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PostProcessTest.kt` | 6 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PowerProfilesTest.kt` | 3 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PreviewTest.kt` | 5 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/SchedulerTest.kt` | 9 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/SettingsTest.kt` | 4 | unit |
| `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/StorageManagerTest.kt` | 4 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/DashParserTest.kt` | 8 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorArchitectureTest.kt` | 1 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorContractTest.kt` | 4 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorFeatureTest.kt` | 2 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorLinkRefreshTest.kt` | 6 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ExtractorVersionTest.kt` | 2 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/HlsParserTest.kt` | 11 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/MaintenanceDrillTest.kt` | 3 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/MediaFlowTest.kt` | 5 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/ParserLimitsTest.kt` | 8 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/RemuxTest.kt` | 9 | unit |
| `feature-extractor/src/test/java/com/dreamsofts/neodm/extractor/SiteExtractorTest.kt` | 15 | unit |
| `feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/TorrentPlaceholderTest.kt` | 1 | unit |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ConnectionLogTest.kt` | 3 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ExtensibilityTest.kt` | 1 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/RangeSupportTest.kt` | 18 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/RequestLogTest.kt` | 2 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ResumabilityTest.kt` | 1 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenarioContractTest.kt` | 33 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenariosDocTest.kt` | 1 | real |
| `harness/src/test/kotlin/com/dreamsofts/neodm/harness/SlowRangeScenarioTest.kt` | 10 | real |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpAuditTest.kt` | 8 | unit |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpBrowserTest.kt` | 6 | unit |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpGuideTest.kt` | 3 | unit |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpLanTest.kt` | 10 | unit |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpPermissionsTest.kt` | 7 | unit |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpRelayTest.kt` | 9 | fake |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/McpServerTest.kt` | 13 | fake |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/OAuthBridgeTest.kt` | 3 | fake |
| `mcp/src/test/java/com/dreamsofts/neodm/mcp/PairingTest.kt` | 14 | fake |
