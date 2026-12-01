# Settings lane — Beta fix plan (spec 014)

Owner order 2026-11-30 15:34–15:35 PKT. Release target 1.0.0-beta.1.
Coordinator: SETTINGS lane subagent (session 30923f9a). No SSH/VPS, no GitHub push.

## Audit — visual bugs (all fixed in one batch)

| # | Bug | File / line | Fix |
|---|-----|-------------|-----|
| V1 | Roman Urdu code comments | SettingsScreen.kt (top doc), Common.kt (mono, plainClick, TabCount, Group), Icons.kt (enum doc), NeoDmApp.kt (3), NeoState.kt (mobileSpeed comment, demoTick, openAddSheet, mobileSpeed total) | All converted to English |
| V2 | SettingRow subtitle + ValueChevron value have no maxLines/ellipsis — a long subtitle (download-folder absolute path) could wrap the row open | Common.kt SettingRow + ValueChevron | Title maxLines=1 + Ellipsis; subtitle maxLines=2 + Ellipsis; value maxLines=1 + Ellipsis |
| V3 | Dual screen Hint is stale: "Warn before using data and Stop on roaming are not connected to a setting yet." | SubScreens.kt DualScreen | Rewritten to describe the real behaviour (Dual turns on only when both transports are available) |
| V4 | AiScreen pairing key (mono 20sp + 1sp letter-spacing, 22 chars ≈ 285dp) barely fits a 360dp screen (288dp available) | SubScreens.kt AiScreen | 18sp + 0.5sp letter-spacing (≈248dp) |
| V5 | PrimaryButton text uses a `"  $text"` leading-space hack for icon spacing | Common.kt PrimaryButton | `Arrangement.spacedBy(8.dp, CenterHorizontally)` + plain text |
| V6 | Dual card footer claimed "Wi‑Fi + 4G" (a guessed network generation) and "Off · Wi‑Fi only" even when the reason was different | SettingsScreen.kt Dual card | `dualCardFooter()` — real effective state: "Wi‑Fi + mobile" / "Off · no network" / "Off · mobile only" / "Off · Wi‑Fi only" |
| V7 | "Use mobile data for" row on the Dual screen is a preview invention — no such setting exists | SubScreens.kt DualScreen | Row REMOVED (not wired) |

## Fake settings → real (all five wired)

All five now have a DataStore key in `EngineSettings` (core-data), a sync in
`NeoSettingsSync`, and a real enforcement point. Defaults match the v2 UI
defaults so existing installs keep their behaviour.

| Setting | Key (default) | Enforcement |
|---|---|---|
| `dualEnabled` | `dual_enabled` (true) | Preference + network-gated effective state (Bug 2 Phase A): ON only when preference AND Wi-Fi AND cellular are both available. Dual ON clears `wifiOnlyGlobal` (mobile allowed); Dual OFF sets it (Wi-Fi only). Dual and "Pause on mobile data" are two views of one rule, kept consistent both ways (`applyDualPreference` / `applyPauseOnMobile`). New app-level source `NetworkAvailability.kt` (allNetworks scan + default-network callback + `NET_CAPABILITY_NOT_ROAMING`). |
| `warnBeforeData` | `warn_before_data` (true) | Gate in `NeoState.startDownload`: on cellular, sets `pendingWarnUrl` and shows a confirmation dialog (hosted in NeoDmApp); confirm starts it, cancel drops it. Covers Add sheet, feed card Get, browser download listener (one gate). |
| `stopOnRoaming` | `stop_on_roaming` (true) | Start gate refuses new starts on roaming (toast); a roaming watcher in `NeoViewModel` pauses all running downloads when roaming starts (cellular only). App-layer only — engine-level roaming policy is a follow-up for the ENGINE lane. |
| `askBeforeRemove` | `ask_before_remove` (true) | UI remove asks first (`NeoState.requestRemove` + dialog in NeoDmApp + `onRemoveConfirmed` hook set by MainActivity → `downloadCommands.remove` + navigateUp). The bulk auto-delete in StorageScreen (FILES_AND_RECORDS) is NOT gated — it is a deliberate bulk action the user opted into, not a single remove. |
| Daily mobile data cap | `daily_mobile_data_cap_bytes` (null = no cap) + `daily_mobile_bytes_used` + `daily_mobile_bytes_date` | Cap editor dialog on the Dual screen (MB, empty = no cap); usage sampled from download progress while the UI is alive (tracker in `NeoSettingsSync`, resets on date change); start gate refuses new mobile starts when reached; a cap watcher in `NeoViewModel` pauses running downloads when reached (cellular only). Dual screen shows real usage ("Used X of Y today"). |

## Missing screens — decisions

- **NIA: ADDED.** An "INTELLIGENCE" section in SettingsScreen with the NIA toggle
  (wired to `EngineSettings.niaEnabled` via NeoSettingsSync; `niaEnabled` added to
  NeoState). The toggle previously lived only in onboarding. The NIA lane owns the
  automation behaviour, not this UI.
- **About: ADDED.** An "About NeoDM" row (RELIABILITY section) → new `SubPage.About`
  screen (version, build, developer Dreamsofts). No links to pages that do not
  exist yet (the privacy-policy URL is still a placeholder — not linked).
- **Storage/Data: EXISTS.** StorageScreen is already routed ("Download folder" row).
  No new screen.
- **"Use mobile data for": REMOVED** (preview invention, no such setting — see V7).

## Rules (pure, unit-tested)

`NeoState.kt` top-level internal functions (the single source of truth for each
decision; UI, sync and watchers all call them):
- `dualEnabledEffective(preference, wifiAvailable, cellularAvailable)` = pref AND wifi AND cellular.
- `shouldWarnBeforeData(warnEnabled, activeIsWifi)` = warn AND !wifi.
- `shouldBlockRoamingStart(stopOnRoaming, isRoaming)` = stop AND roaming.
- `isDailyCapReached(usedBytes, capBytes)` = cap != null AND cap > 0 AND used >= cap.
- `newMobileBytes(previousTotal, currentTotal, activeIsWifi)` = delta, only on cellular, never negative.

## Files changed

- `core-data/.../EngineSettings.kt` — 7 new keys (interface + DataStore impl + companion keys).
- `core-engine/.../EngineTestFakes.kt` — FakeEngineSettings gains the 7 members (mechanical, keeps core-engine tests compiling).
- `app/.../neo/NetworkAvailability.kt` — NEW (connectivity source + `dualAvailable()` / `dualUnavailableReason()`).
- `app/.../neo/NeoState.kt` — settings fields, `dualPreference` + effective state, `applyDualPreference` / `applyPauseOnMobile`, `requestRemove` / `confirmRemove` / `cancelRemove`, `pendingWarnUrl` + confirm/cancel, startDownload gates, `downloadedBytes` on Download, pure rules.
- `app/.../neo/NeoSettingsSync.kt` — sync for all 7 keys + NIA + dual↔wifiOnly consistency + daily-cap usage tracker.
- `app/.../com/neodm/ui/screens/SettingsScreen.kt` — INTELLIGENCE section, About row, Dual card (footer + switch), pause-on-mobile toggle, ToggleRow `enabled` param, English comments.
- `app/.../com/neodm/ui/screens/SubScreens.kt` — Dual screen (real cap editor + usage, Dual rule, stale hint fixed, "Use mobile data for" removed), Ai key font, About screen.
- `app/.../com/neodm/ui/screens/DownloadsScreen.kt` — SpeedPanel Dual toggle now flips the preference (one-line consequence of the private-set change) + disabled when dual is unavailable.
- `app/.../com/neodm/ui/components/Common.kt` — ellipsis, NeoSwitch `enabled`, PrimaryButton spacing, English comments.
- `app/.../com/neodm/ui/components/Icons.kt` — one English comment.
- `app/.../com/neodm/ui/NeoDmApp.kt` — About sub-page, warn + remove dialogs, English comments.
- `app/.../com/dreamsofts/neodm/MainActivity.kt` — network availability collection, `onRemoveConfirmed` hook, Detail onRemove → `requestRemove`.
- `app/.../com/dreamsofts/neodm/neo/NeoViewModel.kt` — `downloadedBytes` mapping + roaming / cap watchers.
- Tests: `app/.../com/neodm/ui/model/SettingsRulesTest.kt` (NEW, 10 tests) +
  `core-data/.../DataModuleTest.kt` (Beta keys defaults + round-trip).

## Honest gaps / follow-ups (not hidden)

1. **MCP remove does not check askBeforeRemove.** The `remove_downloads` MCP tool
   (`:mcp` / `:automation`) removes without asking. UI remove asks (real). The
   tool should return an error ("Removal needs confirmation in the app") when the
   setting is ON — owned by the MCP side, not this lane.
2. **Daily-cap usage is sampled while the UI is alive.** Bytes downloaded while
   the UI is destroyed (foreground service running) are not counted. An
   engine-side (FGS) byte counter is the accurate follow-up.
3. **Roaming enforcement is app-layer** (start gate + watcher). An engine-level
   roaming policy (race-free, in the network policy) is the cleaner follow-up for
   the ENGINE lane.
4. **No real dual-connection engine exists.** The Dual toggle is the preference +
   the mobile-data permission, not a multipath switch. The panel is truthful
   about the single active transport (Bug 2 Phase A); the real dual engine is a
   separate post-Alpha feature.
5. **`onRemoveConfirmed` assumes the Detail context** (it navigates up after
   removing). A list remove, if added later, needs its own hook.

## Proof (verified 2026-11-30 ~11:16 UTC / 16:16 PKT)

- `:app:compileDebugKotlin` — **BUILD SUCCESSFUL** (the test runs compile the
  whole app module; the compiled `NeoState.class` contains
  `applyDualPreference` / `applyPauseOnMobile` / `updateDualEffective` /
  `requestRemove` / `confirmRemove` / `confirmWarnDownload`, verified with the
  Temurin `javap`). One real compile defect found and fixed in the batch:
  `setDualPreference` / `setPauseOnMobile` clashed with the Kotlin property
  setters (same JVM signature) — renamed to `applyDualPreference` /
  `applyPauseOnMobile`. Note: Gradle's file-watching journal lock is held by
  the other lanes' builds most of the time; `--no-watch-fs` bypasses it
  (the lock is a VFS/journal lock, not a code problem).
- `SettingsRulesTest` — **10/10 pass** (`app/build/test-results/testDebugUnitTest/`,
  0 failures, 0 errors).
- `DataModuleTest` — **6/6 pass** (`core-data/build/test-results/testDebugUnitTest/`),
  including the new "beta settings keys read their defaults and round-trip".
- Neighbouring packages (regression check on the files touched) — all pass:
  `NeoStateBrowserTest` 8/8, `MuseConnectScreenTest` 5/5, `OnboardingTest` 4/4.
  **Total: 33 tests, 0 failures.**
- Dead-setting audit: every visible toggle/row on the Settings tab + Dual + Ai +
  About screens has a wired backend or is gone. The only removed row is
  "Use mobile data for" (preview invention). "Not set" now appears only when
  the daily cap is genuinely unset (honest). "Site permissions" is an honest
  toast (no management screen exists yet) — not a fake toggle; a real screen
  is browser-lane work, not a settings fake.
- NOT verified here: on-device behaviour (no device/emulator in this
  environment). The owner tests on his Poco M3; the Dual rule, the warn
  dialog, the roaming stop and the cap pause need his phone verdict.

## Follow-up 1 closed (parent, 2026-11-30 ~17:45 PKT): MCP remove_downloads checks askBeforeRemove

- `McpToolRegistry` gained an `askBeforeRemove: suspend () -> Boolean` constructor param (default `{ false }`, so existing callers/tests are unaffected). The `REMOVE_DOWNLOADS` branch refuses with `ToolCallException("Removal needs confirmation in the app")` when it returns true — audit-logged as FAILED by the existing `call` pipeline.
- `McpModule.provideToolRegistry` now takes `settings: EngineSettings` and passes `askBeforeRemove = { settings.askBeforeRemove.first() }` (read live per call).
- Tests (`McpPermissionsTest`, +2 legs, 9/9 green): ON refuses remove (message contains "confirmation in the app", nothing removed, other download tools still allowed); OFF lets it through (`removed == [(1L, false)]`).
- Proof: `:mcp:compileDebugKotlin` BUILD SUCCESSFUL; `:mcp:testDebugUnitTest` (McpPermissionsTest + McpBrowserTest) BUILD SUCCESSFUL, 9/9 + 6/6, 0 failures.
- Also fixed a pre-existing test-compile gap found by this run: the Browser lane added `findNext`/`findPrevious`/`clearFind` to `BrowserEngine` but `McpBrowserTest.FakeBrowserEngine` never implemented them (`:mcp:compileDebugUnitTestKotlin` failed with ABSTRACT_MEMBER_NOT_IMPLEMENTED). Added the three no-ops. The Browser lane never compiled `:mcp` tests, so this was missed.
