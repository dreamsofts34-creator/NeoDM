# Proof — Spec 025 STRIP (Dual connection + AI MCP / Muse-connect + NIA removed)

Date: 2026-12-02 ~15:17 PKT. Lane 2 (strip → G2 → H). Owner order 2026-12-02
14:21–14:22 PKT: remove our previous features first, stabilise the base
(browser + engine, like 1DM), re-add them later after planning on the new
architecture. Full removal inventory:
[`removed-features.md`](removed-features.md).

## What was removed

- **`:mcp` module (AI MCP / Muse-connect)** — whole module directory,
  `settings.gradle.kts` entry, `:app` dependency, Settings AI-access
  section, relay pairing UI (`MuseConnectScreen`), audit-log UI
  (`AuditLogScreen`), `AiSync` hooks, `PairedDeviceEntity` /
  `AuditLogEntity` + DAOs, MCP engine-settings keys, all wiring in
  `:app` / `:core-data` / `:core-engine` / `:automation` / `:harness`.
  Room schema v6 fresh-create has no `paired_devices` / `audit_log`
  tables; `MIGRATION_5_6` drops them.
- **NIA (Neo Intelligence Algorithm)** — Settings toggle, `NiaAdaptive`
  + adaptive-speed logic + `AdaptiveController` / `SuggestionEngine` /
  health-check pieces, all NIA tests. The engine now always runs the
  safe FIXED defaults (the former NIA-OFF path).
- **Dual connection** — NeoNet dual-connection panel UI + config + hooks.
  Verified: the Phase B real dual-connection engine was never built
  (`EngineImpl` had no dual logic), so this is UI + config only.
  `wifiOnlyGlobal` / `pauseOnMobile` KEPT (real Wi-Fi-only rule, also a
  1DM feature). SpeedPanel / HeroPanel aggregate speed + Wi-Fi/Mobile
  legend KEPT, headers renamed "DOWNLOAD SPEED".

Kept (NOT removed): browser UI, download engine core (segmented,
pause/resume, queue, speed limits), Grabber/media sheet,
LinkRefreshFlow, Debug logs, onboarding, all 1DM features.
`SourceType.MCP` kept dormant; `DownloadCommands` kept (UI-local layer);
`LinkHealthStore` kept (generic); `AutomationModule` shell kept;
`relay/` design doc untouched.

## Fixes found while proving the strip (all in the strip's scope)

1. **MigrationTest chain to v6** — the G2 data work bumped Room to v6
   and added `MIGRATION_5_6`, but `MigrationTest` still built databases
   with migrations only to v5 ("migration from X to 6 was required but
   not found"). All seven `addMigrations` call sites now include
   `MIGRATION_5_6`; version assertions 5 → 6; tests renamed
   "opens as v5" → "opens as v6". The v4 test is rewritten:
   "migrates to v6 with rows intact, hash_index usable, and the MCP
   tables dropped" — it asserts `paired_devices` / `audit_log` are
   ABSENT (sqlite_master check) instead of writable.
   `CredentialStoreTest` rewritten to `DownloadEntity(authCredentialRef)`
   (required params `partPath`, `createdAt`, `updatedAt` added).
2. **Lane 1 Batch A compile fix** (`FulgurisBrowserHost.kt:1757`,
   `currentWebViewSettingsSnapshot`, Batch A §1): Lane 1 wrote
   `CookieManager.getInstance().getAcceptThirdPartyCookies(view)` —
   that method does not exist (verified against android-36
   `android.jar` with `javap`: the getter is `acceptThirdPartyCookies`).
   The first compiler error (`CANNOT_INFER_PARAMETER_TYPE 'R'`) was a
   misleading resolution attempt; the try/catch rewrite exposed the
   real "Unresolved reference". Fixed to
   `acceptThirdPartyCookies(view)` in a try/catch defaulting to `true`.
   Behaviour identical to the intent. Lane 1 to confirm; the line is
   theirs, the fix is one method name.
3. **Stale imports in `SubScreens.kt`** — `toImageBitmap` (lived in the
   deleted `MuseConnectScreen.kt`) and `AiPermCategory` (enum deleted
   in part 3): both imports removed (unused).
4. **Cancelled spec 024 drawables broke `:app` resource linking** —
   `address_bar_background.xml` (`@color/white`, never defined) and
   `popup_menu_background.xml` (`?attr/colorSurface` /
   `?attr/colorSurfaceDim`, Material Views attrs the app does not
   have), written 13:30 PKT by the cancelled port lane, unreferenced
   by any layout/code. Moved (not deleted) to
   `specs/024-fulguris-default-ui/drawables-reference/` with a README
   explaining why, so the reference survives outside the compiled
   `res/` tree.
5. **`ModuleSetTest`** — expected package list dropped
   `com.dreamsofts.neodm.ui.settings`: the package is empty after the
   strip (its last two screens deleted), so the classpath scan no
   longer finds it.
6. **`DEMO_MOBILE_SHARE` restored (over-deletion correction)** — part 3
   removed it as Dual, but it is the DEMO preview's own visualization
   (mobile line shows 38% of a running row's rate so both legend
   lines animate; demo-only, production data is never split).
   Restored as a demo-only const with an explicit KDoc, and the
   `mobileSpeed` demo branch restored with it. `TransportAttributionTest`
   "demo mode keeps the preview's own per-row split" passes again.

## Build results (this VM, shared Gradle daemon — see note)

- Library compile: **BUILD SUCCESSFUL** in 4m 31s —
  `:core-data :core-engine :core-network :automation :feature-downloads`
  `compileDebugKotlin` (only pre-existing warnings: Tink deprecations,
  `LocalClipboardManager` deprecation, ExperimentalCoroutinesApi opt-ins).
- `:app:compileDebugKotlin`: **BUILD SUCCESSFUL** in 1m 2s.
- `:app` resource linking now succeeds (fix 4 above).

Daemon note (deviation from the lane's 1024m rule, recorded): two lanes
sharing one Gradle user home with different JVM args cannot build in
parallel — an idle daemon holds the journal-1 lock and a second daemon
with different args fails at startup. The strip ran on the shared
2048m daemon (`-Xmx2048m -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
Lane 1's daemon args). One daemon total uses less RAM than two; the
heap is 2048m, not 1024m. A journal-lock failure mid-session was fixed
by waiting for the stale daemons to exit (lock free) and retrying once.

## Scoped test results (JUnit XML parsed with ElementTree, fresh mtimes)

| Module | Classes | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| `:core-data` | MigrationTest, DataModuleTest, CredentialStoreTest | 22 | 0 | 0 | 0 |
| `:core-engine` | RecoveryTest, SpeedLimiterHarnessTest, EngineFaultTest, EngineHarnessTest, EngineTest | 106 | 0 | 0 | 30 |
| `:automation` | DownloadCommandsTest, AutomationModuleTest | 10 | 0 | 0 | 0 |
| `:feature-downloads` | AddDownloadTest, SettingsTest | 11 | 0 | 0 | 0 |
| `:app` | ModuleSetTest, OnboardingTest, SettingsRulesTest, TransportAttributionTest, NeoStateLogTest | 32 | 0 | 0 | 0 |
| **Total** | | **181** | **0** | **0** | **30** |

The 30 `:core-engine` skips are pre-existing harness-test skips
(environment-gated scenarios), not strip-related; 0 failures.
XML mtimes: core-data 09:55, core-engine 10:00, automation 10:00,
feature-downloads 10:01, app 10:17 (all 2026-12-02 UTC). No full `:app`
suite run (OOM rule); scoped batches only.

Final full-tree sweep after the fixes: CLEAN — no remaining
`NiaAdaptive` / `niaEnabled` / `dualEnabled` / `MuseConnect` /
`AuditLogScreen` / `AiSync` / `DualScreen` / `AiScreen` / `NeoNet` /
`NiaSettings` / `SuggestionEngine` / `pairedDevice` / `auditLogDao` /
`mcpServer` / `PairingManager` references in code, except the
intentional `ModuleSetTest` comment naming the deleted screens and the
historical `Migrations.kt` v4→v5 notes. `mcp/` directory gone;
no `:mcp` in `settings.gradle.kts`.

## Status

**STRIP DONE.** Build green (libraries + `:app` compile + resources),
181 scoped tests / 0 failures. Next: G2 (engine model on the clean
engine), then H. `proof-batch-a.md` did not exist when last checked
(Lane 1 still on Batch A).
