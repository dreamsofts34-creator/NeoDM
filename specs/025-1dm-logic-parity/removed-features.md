# Removed features — Spec 025 strip (2026-12-02)

Owner decision 2026-12-02 14:21–14:22 PKT: **ALL 1DM features go into
NeoDM completely** (spec 025, 489 rows), **but first remove our
previous features** — Dual connection, AI MCP / Muse-connect, NIA —
so the base (browser + engine, like 1DM) is stabilised first. These
features are re-added in the future **after planning on the new
architecture**. This file is the record the future planning uses: what
was removed, where it lived, and what the re-addition needs.

Build status after the strip: see `proof-strip.md`.

## 1. AI MCP / Muse-connect (`:mcp` module) — REMOVED

What it was: a Model Context Protocol server inside the app letting an
AI client (Muse / ChatGPT) manage downloads, queue and browser over
the local network (LAN + Cloudflare relay), with pairing (link + key +
QR), per-category permission toggles, and an audit log of AI actions.

### Removed

| What | Where it lived |
|---|---|
| `:mcp` module (whole directory, 13 main files + 9 test files) | `mcp/` — AuditLogger, BrowserTools, LanTransport, McpModule, McpServer, McpToolRegistry, MdnsAdvertiser, PairingManager, PermissionGate, RelayClient, RelayTransport, RoomAuditLogger, SettingsPermissionGate |
| Module registration | `settings.gradle.kts` (`include(":mcp")`), `app/build.gradle.kts` (`implementation(project(":mcp"))`) |
| Pairing UI | `app/.../ui/settings/MuseConnectScreen.kt` (pairing link/key/QR, connected state) |
| Audit-log UI | `app/.../ui/settings/AuditLogScreen.kt` |
| AI coordination | `app/.../neo/AiSync.kt` (collectAiState, setAiEnabled, setAutoOff, setAiPerm, generatePairing, registerScreenOffReceiver, autoOffLabel) |
| AI state in NeoState | `app/.../ui/model/NeoState.kt` — `aiEnabled`, `aiAutoOff`/`aiAutoOffMinutes`/`aiAutoOffScreenOff`, `pairingOffer`, `pairingEndpoint`, `pairingServerRunning`, `pairingStatusNote`, `pairedDevices`, `recentActivity`, `aiPermDownloads/Queue/Browser`, hooks `onAiToggle`/`onAiAutoOffChange`/`onAiPermChange`/`onGeneratePairing`/`onDisconnectDevice`/`onOpenMuseConnect`, `applyAiEnabled`, `applyAiAutoOff`, `setAiPerm`, `generatePairing`, `disconnectDevice`, types `AiActivity`, `PairedDeviceInfo`, `AiPermCategory`, `PairingOfferInfo`, `autoOffMinutesFor`, `Download.byAi` field, demo row `byAi = true` |
| AI screen | `app/.../ui/screens/SubScreens.kt` — `AiScreen` + `ToolChips()` + `LogRow()` |
| Settings "AI control" card | `app/.../ui/screens/SettingsScreen.kt` |
| Browser "N" button + "AI Mode" pill + menu "Neo AI" row | `app/.../ui/screens/BrowserScreen.kt`, `app/.../ui/screens/Overlays.kt` |
| Nav destinations | `feature-downloads/.../navigation/DownloadsNav.kt` — `MuseConnect`, `AuditLog` |
| Routes in MainActivity | `app/.../MainActivity.kt` — AuditLog + MuseConnect composables, `@Inject` fields (pairingManager, mcpServer, auditLogDao, roomAuditLogger), screen-off receiver registration + `onDestroy` unregister, AI LaunchedEffects |
| Settings AI-access section | `feature-downloads/.../ui/NiaSettings.kt` (`AiAccessSettingsSection`) + `feature-downloads/.../ui/SettingsScreen.kt` ("Connect to Muse" + "Audit log" groups, `museConnected`/`museClientName`/`onMuseConnectClick`/`onAuditLogClick` params) |
| DB tables | `core-data/.../PairedDeviceEntity.kt` + `AuditLogEntity.kt` (entity + DAO each); `NeoDMDatabase` entities + `pairedDeviceDao()`/`auditLogDao()`; `DataModule` providers; **MIGRATION_5_6 drops both tables** (`DROP TABLE IF EXISTS paired_devices` / `audit_log`) — v5 devices keep the tables, v6 does not |
| EngineSettings keys | `core-data/.../EngineSettings.kt` — `mcpEnabled`, `mcpAutoOffMinutes`, `aiPermDownloads`, `aiPermQueue`, `aiPermBrowser`, `mcpLastPairingAt` (interface + DataStore impl + keys) |
| Automation gate + command schema | `automation/.../AutomationGate.kt` (the MCP-only gate; `DownloadCommands`/`DownloadCommandsModule` KEPT — the UI's local command layer), `automation/.../CommandSchema.kt` (the 7 MCP tools' arg DTOs, `McpTool` enum, `validate`/`schemaFor`/`toEnqueueRequest`) + their tests in `DownloadCommandsTest.kt` |
| Harness scenarios | `harness/.../scenarios/RelayScenarios.kt` + registrations in `harness/.../Main.kt` |
| Tests | `app/src/test/.../ui/settings/MuseConnectScreenTest.kt`, `ModuleSetTest.kt` mcp entries (module map + package set; FR-017 now counts **nine** modules besides `:app`) |
| Strings | app `strings.xml`: `muse_connect_*` (17), `audit_log_*` (6); fd `strings.xml`: `settings_muse_connect`, `settings_muse_connected_name`, `settings_muse_not_connected`, `settings_audit_log`, `settings_audit_log_note`, `settings_ai_access`, `settings_ai_downloads`, `settings_ai_queue`, `settings_ai_browser`, `settings_ai_access_note` |

### Kept (dormant / generic)

- `SourceType.MCP` enum value (`core-data/.../DownloadStatus.kt`) — **kept
  dormant**: old rows may carry it in the DB; nothing writes it any more.
  A future re-addition reuses the value instead of inventing a new one.
- `DownloadCommands` / `DownloadCommandsModule` (`:automation`) — the UI's
  local command layer, NOT MCP-specific; still used by `:feature-downloads`
  and `:feature-extractor`.
- `LinkHealthStore` (`:core-runtime`) + the Downloads list health display
  — generic infrastructure; the UI reads an empty store (no verdicts shown).
  The list "refresh" action is the 2.4 LinkRefreshFlow, NOT MCP/NIA.
- `relay/` directory (Cloudflare relay design README) — a design doc for a
  relay that was never built; left untouched, not code. The relay
  ownership/hostname question (spec 011 FR-738) is still undecided.

### What the future re-addition needs

- Decide the relay first: ownership + hostname (FR-738, still open) —
  `RelayTransport.RELAY_BASE_URL` was null until that decision.
- Rebuild as a module on the NEW architecture (post-spec-025 engine +
  browser): pairing (Keystore+Tink credential store), MCP server + tool
  registry + permission gate + audit log (500-row ring), per-category
  toggles default OFF, Settings AI-access section, MuseConnect + AuditLog
  screens, the `mcp_last_pairing_at` setting, and the 7 tools
  (list/add/pause/resume/remove/start/stop queue) + browser tools.
- The old code is in git history (commit before the strip); re-implement
  against the new architecture, do not paste it back blindly.

## 2. NIA — Neo Intelligence Algorithm — REMOVED

What it was: in-built adaptive intelligence (deterministic algorithms +
on-device learning, no cloud, offline) — adaptive connection count
(`AdaptiveController`), adaptive speed, download suggestions
(`SuggestionEngine`), dead-link health check (`HealthCheckService` +
`HealthCheckWorker` + `HealthProbeClient`), and the Settings/onboarding
toggle. The engine now runs on **safe FIXED defaults** (the old
NIA-OFF behaviour, which already existed).

### Removed

| What | Where it lived |
|---|---|
| Adaptive controller | `core-engine/.../AdaptiveController.kt` (policy: starting 8 connections, min 1, flat-windows hold, rising-gain threshold, 5 s rate-limit back-off) + all EngineImpl wiring (maybeEmit feed, `niaEnabled`/`niaGateEnabled`, `niaDecisionReason`, adaptiveController creation/cap/liveCap, steal + relaunch gates, 429 block) — the 429 path now records a **fixed 5 s** host-gate back-off (`EngineImpl.RATE_LIMIT_BACKOFF_MS`) |
| Suggestion engine | `core-engine/.../SuggestionEngine.kt` (`Suggestion` DTO + `suggest()`); `AddDownloadViewModel` suggestion flow (`_suggestion`/`suggestion`, `_niaOn`, `niaEnabled` ctor param + factory param, suggestion seeding in `runProbe` — the probe's own name now seeds the file name, `CategoryResolver` seeds the category); `AddDownloadSheet` `suggestionReason` display + `add_suggestion_reason` string |
| Health check | `core-engine/.../HealthCheckService.kt` + `HealthCheckWorker.kt`; `core-network/.../HealthProbeClient.kt`; `EngineModule.provideHealthCheckService`; `NetworkModule.provideHealthProbeClient`; `NeoDMApplication` enqueue; `:core-engine` `work-runtime` dependency (nothing in core-engine main uses WorkManager any more — `:app` keeps its own) |
| Settings toggle | `feature-downloads/.../ui/NiaSettings.kt` (`NiaSettingsSection`) + fd SettingsScreen call; app `SettingsScreen.kt` "INTELLIGENCE" section; `OnboardingHost.kt` + `OnboardingScreen.kt` (NIA row + note in the PRIVACY step) + `onboarding_nia`/`onboarding_nia_desc` + `settings_nia`/`settings_nia_note` strings |
| EngineSettings key | `core-data/.../EngineSettings.kt` — `niaEnabled` / `NIA_ENABLED_KEY` ("nia_enabled") |
| Harness scenarios | `harness/.../scenarios/NiaScenarios.kt` (weakHost/fastHost/killedLink) + registrations in `harness/.../Main.kt` |
| Fake-harness mirrors | `core-engine/src/test/.../FakeHarness.kt` — `niaWeakActive` counter + `nia-weak-host` / `nia-fast-host` / `nia-killed-link` route branches (the `presence-flip` branch is KEPT — it serves the speed-limiter tests, not NIA) |
| Tests | `NiaAdaptiveTest.kt`, `AdaptiveControllerTest.kt`, `NiaToggleTest.kt`, `NiaHealthTest.kt`, `HealthCheckWorkerTest.kt`, `SuggestionEngineTest.kt`, `AddDownloadSuggestionTest.kt` (fd), `OnboardingTest` NIA-defaults test, `DataModuleTest` dual/NIA assertions (dual part, see §3) |

### Kept

- `LinkHealthStore` + Downloads list health display (see §1 — generic,
  reads empty now).
- The NIA design doc `docs/automation-design.md` — the design record;
  the future planning starts from it, not from deleted code.
- `core-engine/src/test/resources/filename-test-set.md` — test data read
  only by the deleted `SuggestionEngineTest`; left on disk, unused.

### What the future re-addition needs

- Re-plan on the new (post-spec-025) engine: adaptive connection policy,
  throughput observation, rate-limit handling, suggestions, dead-link
  health check — each A/B-measured in NeoDM before claiming (the NIA v2
  research report `~/workspace/research_notes/nia-beyond-idm-deep-research-20261126-0618/report.md`
  still stands as the technique reference).
- The NIA-4 decision-reason display follow-up (show the reason on the
  download detail) is MOOT — NIA is gone; revisit if NIA returns.

## 3. Dual connection (NeoNet) — REMOVED

What it was: the "download over Wi-Fi and mobile data at the same time"
feature — a NeoNet dual-connection panel UI + config + engine hooks.

**Verified: the Phase B real dual-connection engine was never built.**
`EngineImpl`'s only "dual" hit was a comment about unrelated gate
toggles. The engine effect was only via `wifiOnlyGlobal` (dual ON
cleared it). So this strip is **UI + config only** — no engine
behaviour was removed.

### Removed

| What | Where it lived |
|---|---|
| NeoNet diagram | `app/.../screens/NetworkDiagram.kt` (Downloads SpeedPanel diagram) + `feature-downloads/.../ui/DownloadsHeroPanel.kt` (`NeoNetDiagram` composable) |
| Dual panel UI | `app/.../ui/screens/DownloadsScreen.kt` — SpeedPanel "DUAL CONNECTION" header + Dual toggle row + AI row; `DownloadRow` `dual` param + " · Wi‑Fi+4G" suffix + AI badge; `Segments(d, dual)` orange-every-other-segment rule |
| Dual screen | `app/.../ui/screens/SubScreens.kt` — `DualScreen` → replaced by `MobileDataScreen` (title "Mobile data"); `DualDiagram()` deleted |
| Settings "Dual connection" card | `app/.../ui/screens/SettingsScreen.kt` → retitled "Mobile data" (footer = Wi‑Fi only / Mobile data allowed; switch = mobile-data-allowed); `dualCardFooter()` deleted |
| Add-sheet "Dual on/off" line | `app/.../ui/screens/Overlays.kt` — `AddDownloadSheet` `dualOn` param + "Dual on/off" text (demo-only "Downloads/Video · 8 connections" line kept) |
| NeoState dual state | `app/.../ui/model/NeoState.kt` — `dualEnabled`, `dualPreference`, `applyDualPreference`, `updateDualEffective`, `dualEnabledEffective`, `mobileSpeedOf`, `usesDual`, `DEMO_MOBILE_SHARE`, `Download.mobileSpeed`, `activeLanes` KEPT (the SpeedPanel legend still uses it) |
| EngineSettings key | `core-data/.../EngineSettings.kt` — `dualEnabled` / `DUAL_ENABLED_KEY` ("dual_enabled", default true) |
| Sync coupling | `app/.../neo/NeoSettingsSync.kt` — dual collector + write-back + `lastDualPreference`/`dualLoaded` state vars (the `wifiOnlyGlobal` collector stays, calling the simplified `applyPauseOnMobile`) |
| Network helpers | `app/.../neo/NetworkAvailability.kt` — `dualAvailable()` + `dualUnavailableReason()` |
| Tests | `SettingsRulesTest.kt` (5 dual tests), `TransportAttributionTest.kt` dual assertion + test name, `NeoStateLogTest.kt` (`updateDualEffective()` → `noteNetworkChange()`), `DataModuleTest.kt` dual assertions |

### Kept (real, not Dual-specific)

- `wifiOnlyGlobal` / `pauseOnMobile` — the real Wi-Fi-only rule (also a
  1DM feature); `applyPauseOnMobile` now just sets the flag.
- The DATA LIMITS group on the Mobile data screen — daily mobile-data
  cap + editor, "Warn before using data", "Stop on roaming" (the
  warn-before-data gate is the spec 023 B-01 deliberate divergence).
- The SpeedPanel aggregate speed + Wi-Fi/Mobile legend — attributed to
  the ACTIVE transport (real network state, never a guessed split).
  Header renamed "DOWNLOAD SPEED". `DownloadsHeroPanel` header likewise.
- `wifiAvailable`, `cellularAvailable`, `activeIsWifi`, `isRoaming`,
  `activeTransport`, `resolveActiveTransport`, `attributeTransportSpeed`,
  `wifiSpeed`, `mobileSpeed`, `aggregateSpeed`, `panelAnimates`,
  `shouldWarnBeforeData`, `shouldBlockRoamingStart`, `isDailyCapReached`,
  `waitReasonText` — real network state/rules.
- The 8-segment progress bar — now ink for running, mute otherwise
  (the orange-every-other-segment Dual colouring is gone).

### What the future re-addition needs

- A real multipath engine first (the Phase B engine was never built):
  per-transport byte accounting, a multipath transport, and the Dual
  rule (ON only when Wi-Fi AND cellular are both available). The old
  UI/config is in git history; re-implement the engine, then the UI.
- The daily-cap engine-side (FGS) byte counter follow-up is unaffected
  (currently UI-sampled only).

## 4. Not removed (explicitly kept)

Browser UI, download engine core (segmented downloads, pause/resume,
queue, speed limits), Grabber/media sheet, LinkRefreshFlow, Debug logs,
onboarding, every 1DM feature (spec 025).

## 5. Stale references left as-is (follow-up, not rewritten in this lane)

- `docs/architecture.md` — MCP/NIA/dual sections are now stale.
- `PHASES.md` Phase 6 row — historical record of the completed Phase 6
  work (AdaptiveController + health check); now historical, not current.
- `gate-test-heap-diag.gradle.kts` — a stale `:mcp` mention in a comment
  (VPS diagnostic file).
- `ui-v2/NeoDM_Compose/` — an old reference copy of the UI preview code
  (not compiled, not a module); still contains Dual/AI code.
- `specs/011-phase-6-7/logs/nia-toggle-test-draft.kt` — historical log draft.
- `Migrations.kt` KDoc (§5 notes) + the v4→v5 `CREATE TABLE` for
  `paired_devices`/`audit_log` — required: the migration chain must still
  create them in v4→v5 before v5→v6 drops them. The v4→v5 migration test
  keeps raw-SQL legs for those tables.
