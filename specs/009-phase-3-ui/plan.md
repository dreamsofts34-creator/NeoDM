# Implementation Plan: Phase 3 — App Shell, Downloads UI, Queues, Scheduler

**Branch**: `009-phase-3-ui` | **Date**: 2026-11-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/009-phase-3-ui/spec.md`

## Summary

This plan turns the proven Phase 2 engine into a usable app in one combined pass — fourteen micro-phases, one spec, implement in per-user-story chunks with compile checks only, and a single verification gate + proof after the full phase (owner workflow decision 2026-11-27; fast workflow, 24h deadline). The work is surfaces over the engine, not a rewrite: (1) **typed navigation + the token bottom nav** (Browser / Downloads / Settings, raised middle button) replacing the debug string routes; (2) **add flows** — share intent, paste sheet, VIEW chooser, all probe-first; (3) **the downloads list** — branches, filters, sort, categories with their own folders, over Room queries; (4) **detail + notifications** — live segment map, combined + per-download notifications, in-context permission; (5) **queues** — Main/Sync/custom, database-query dispatch, concurrency caps; (6) **scheduler** — windows as permissions on the 2.8 ladder, data caps waking `WAITING_LIMIT`, exact-alarm opt-in; (7) **settings** — every 2.5/2.10/2.11 hook surfaced, plus the Keystore+Tink credential store; (8) **full speed when away** — the Android screen-off / no-interaction proxy; (9) **batch + bulk** through the new `DownloadCommands` layer in `:automation`; (10) **onboarding** — disclaimer, permission context, NIA offer, battery guide; (11) **history + storage** — FTS4 search, tags, space manager, opt-in auto-delete; (12) **post-processing + preview** — checksum, extract (no RAR), Media3 preview, sequential planner mode; (13) **quick-access** — share target, foreground clipboard prompt, QS tile, shortcuts, Glance widget; (14) **personalization + privacy** — themes, RTL-safe i18n infrastructure (English copy), TalkBack, adaptive layouts, biometric lock, incognito; (15) **power features** — priority, conflicts, headers, per-site credentials, pattern batch, mirrors (implementing the 2.12 hook), site rules, conditions, VPN-only, profiles, DoH, backup. One Room migration (v3 → v4) carries all persisted changes at once. Release slicing (Alpha = 3.1–3.10; v1.0 = 3.11–3.13; v1.1 = 3.14, plan §8.3) is a release concern, not a build gate — the build order below is dependency order.

## Technical Context

**Language/Version**: Kotlin (JVM 17 toolchain, Temurin 17.0.21.1), Jetpack Compose / Material 3 / Room / Coroutines/Flow / OkHttp / Hilt

**Primary Dependencies**: `:feature-downloads` (list, detail, add flows, queue/scheduler/settings UI), `:app` (navigation, theme, onboarding, notifications, tile, widget, shortcuts), `:automation` (`DownloadCommands`), `:core-engine` (queue promotion, sequential planner mode, `NetworkPolicy` reuse, mirror provider), `:core-data` (Room v3 → v4: `queues`, `categories`, `site_rules`, `download_mirrors`, `download_tags`, `downloads_fts`, row columns, `EngineSettings` keys), `:core-network` (DoH resolver, proxy/header wiring reuse), `:core-runtime` (presence + interaction timer, HealLog kinds), `:harness` (request-log proofs for headers/mirrors; no new scenarios unless a story needs one), `:macrobenchmark` (re-pointed to the real UI). New shipped dependencies (each license-checked + version pinned from Maven Central at implement time): Tink (`com.google.crypto.tink:tink-android`, Apache-2.0) for 3.6; Media3 (`androidx.media3:media3-exoplayer`, Apache-2.0) for 3.11; Glance (`androidx.glance:glance-appwidget`, Apache-2.0) for 3.12; Coil 3 (`io.coil-kt.coil3:coil-compose`, Apache-2.0) for thumbnails/preview; zip4j (Apache-2.0) for AES-ZIP and Apache Commons Compress (Apache-2.0) for 7z in 3.11; `androidx.biometric:biometric` (Apache-2.0) for 3.13; `material3-window-size-class` (Apache-2.0) for 3.13 adaptive layouts. Zero other new dependencies; Composables UI components are copy-paste (no dependency); Composive is used only where its API verifies.

**Storage**: Room schema v3 → v4, one migration `Migration(3, 4)`: new tables `queues`, `categories`, `site_rules`, `download_mirrors`, `download_tags`, `downloads_fts` (FTS4, external content); `downloads` gains `incognito`, `sequential`, `requiresCharging`, `minBatteryPct`, `requiresVpn`, `conflictPolicy` (all with defaults; `queueId` NULL backfilled to Main; `categoryId` NULL reads as General); seeds Main + Synchronization queues and the six built-in categories. `EngineSettings` gains the keys in data-model §1.3. `.part` files, `segments`, `host_history`, `heal_log` untouched.

**Testing**: Tests are written first per user story (tests MUST FAIL before implementation where they cover new behaviour) and compile-checked only (`compileDebugUnitTestKotlin` / `compileDebugKotlin`) during the build — **no unit/harness/UI suite is executed per micro-phase** (owner workflow decision). The suites run once, in the combined Phase 3 verification pass: `:feature-downloads` + `:app` + `:automation` + `:core-engine` + `:core-data` debug unit tests, Compose UI tests (`compose-ui-test-junit4`, already on the classpath) for the add → complete flow, harness-backed tests for headers/mirrors/proxy behaviour, + `assembleDebug`. `EngineTestKit` seams reused; UI tests use fake repositories + a fake engine where the story allows, and the real harness where the story needs the network. Delta testing only — the combined gate runs the suites named in `quickstart.md`, not unchanged suites.

**Target Platform**: Android only, minSdk 29, targetSdk 36. All UI is Compose + Material 3 adapted to the NeoDM tokens; navigation is official Compose Navigation 2.9.0 (already on the classpath — the 2.10.2 pin needs compileSdk 37, not published; do not bump).

**Project Type**: Android native app (multi-module Gradle: `:app`, `:core-runtime`, `:core-data`, `:core-network`, `:core-engine`, `:feature-*`, `:automation`, `:harness`, `:macrobenchmark`).

**Performance Goals**: List pages (never full-table loads); progress conflated per tier tick; segment map drawn only while visible; thumbnails loaded at target size via Coil; extraction streams (never whole-file in RAM); widget updates event-driven and coalesced (5 s); no per-frame DB read; FTS search under 200 ms at 5,000 rows on the reference device.

**Constraints**: Android-only; library-first UI (Composables UI first, Coil 3, official Navigation, WindowSizeClass; Composive verify-first); design tokens are the law — no reskin; professional English copy only in the app (owner decision); Settings copy minimal, no extra labels; engine never knows UI (constitution V); Room is the single source of truth (VI); no silent background clipboard read, ever; no auto-start except through a ladder rung (T048); no credential value in Room/logs/errors/backups/exports; never push to GitHub, never run CI (owner rule: all phases 0–9 complete locally first).

**Scale/Scope**: 14 micro-phases, 37 user stories (3.1 ×3, 3.2 ×2, 3.3 ×3, 3.4 ×3, 3.5 ×3, 3.6 ×3, 3.7 ×1, 3.8 ×3, 3.9 ×2, 3.10 ×2, 3.11 ×2, 3.12 ×2, 3.13 ×3, 3.14 ×5), 110 functional requirements (FR-3.1-01–FR-3.14-15), 37 success criteria (SC-3.1.1–SC-3.14.5). Files touched: ~60 new/changed files across `:feature-downloads`, `:app`, `:automation`, `:core-engine`, `:core-data`, `:core-runtime`, `:core-network`; 1 new module surface (none — no new module); tests per story. No module boundary moved except `DownloadCommands` living in `:automation` (Decision 3.8-1) and the sequential planner mode inside `:core-engine` (Decision 3.11-1).

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Android-only, native Kotlin | Kotlin + Compose/Material 3, minSdk 29 / targetSdk 36; official Compose Navigation 2.9.0; no iOS/desktop/web surface | PASS |
| II. Clean-room, 100% our own code | Tink, Media3, Glance, Coil 3, zip4j, Commons Compress, biometric, window-size-class — all Apache-2.0, license-checked at implement time; no Mister code/text copied; no YouTube downloader touched; no RAR (license/size); no GPL component | PASS |
| III. Research first, never guess | `research.md`: every "already exists" claim verified by reading the code 2026-11-27 (file:line cited); every external fact sourced or marked "verify at implement time"; adopted defaults named as adopted, owner-changeable | PASS |
| IV. Preview design is the law | All screens use `design-tokens.md` (Geist + Geist Mono, warm cream, `#F2501B`, 28dp cards, 8-segment bars, mono numbers, dark hero panel); the existing `ui/theme/` (Color/Type/Shape) is the base; no reskin; the token bottom nav replaces the debug nav | PASS |
| V. Modular architecture | Screens live in `:feature-downloads`; `:app` is glue (navigation, theme, notifications, tile, widget); UI writes go through `DownloadCommands` in `:automation`, reads through repositories; engine never knows UI; no boundary crossed except the two recorded decisions (3.8-1, 3.11-1) | PASS |
| VI. Engine truth | Room single source of truth (v4 migration, FTS is an index, never a second truth); statuses show only what the engine reports; probe-before-add on every intake; crash-safe resume reused unchanged; `WAITING_LIMIT` wakes with the 2.4/2.8 rules intact | PASS |
| VII. Low-end first | Paged lists, tier-ticked progress, Coil target-size thumbnails, streaming extraction, coalesced widget updates, FTS under 200 ms at 5,000 rows; budgets from `perf-budgets.md` still enforced (no new budget is claimed as measured) | PASS |
| VIII. Self-heal from day one | Downloads screen surfaces Doctor rebuilds from the HealLog (handoffs.md §4); scheduler windows fail honestly; mirror failures are HealLog entries; honest limits stated (Doze, OEM killers, force-stop) in the Help page | PASS |
| IX. Privacy and Play compliance | Secrets behind Keystore+Tink, never plain; no `MANAGE_EXTERNAL_STORAGE`, no silent clipboard watch, no AccessibilityService; `SCHEDULE_EXACT_ALARM` only, never `USE_EXACT_ALARM`; no direct battery-optimization request; analytics OFF, crash opt-in (Play vitals only); incognito excluded from history/FTS; no ads in the download path | PASS |
| X. Verify before delivery | `quickstart.md` names the combined-gate suites per SC; no per-micro-phase gate (owner workflow decision) — the gate runs once, after the full phase, with test names attributing failures to their micro-phase; on-device rows (UIDT/FGS, reboot, Wi-Fi switching, overnight windows, TalkBack on a real device, 2.0 spike) stay explicitly open | PASS |

**Re-check after Phase 1 design**: no gate failed. Two boundary judgments are recorded as explicit spec decisions, not unresolved: (1) `DownloadCommands` is built in Phase 3, not Phase 7 (research Decision 3.8-1) — Phase 7 exposes the same layer, it does not build a second one; (2) sequential mode is a planner mode inside `:core-engine` (research Decision 3.11-1) — the engine change is confined to segment order, no other engine behaviour moves.

## Project Structure

### Documentation (this feature)

```text
specs/009-phase-3-ui/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   └── phase-3-ui.md
├── checklists/
│   ├── requirements.md
│   └── phase-3-ui.md
└── tasks.md             # Phase 2 output
```

### Source Code (repository root)

```text
feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/
├── navigation/DownloadsNav.kt      # NEW (3.0): typed destinations (list/detail/add/queues/settings)
├── ui/DownloadsListScreen.kt       # NEW (3.2): branches, filters, sort, token rows (LazyColumn)
├── ui/DownloadDetailScreen.kt      # NEW (3.3): segment map, speed, ETA, host, hash
├── ui/AddDownloadSheet.kt          # NEW (3.1): link field + Paste + probe card + Start/Later
├── ui/QueueScreen.kt               # NEW (3.4): Main/Sync/custom, concurrency, reorder
├── ui/SchedulerScreen.kt           # NEW (3.5): windows, data cap, exact-alarm guide
├── ui/BatchAddScreen.kt            # NEW (3.8): link list, probe progress, failures
├── ui/HistoryScreen.kt             # NEW (3.10): FTS search, filters, tags
├── ui/StorageScreen.kt             # NEW (3.10): space analysis, cleanup, auto-delete
├── ui/PostProcessScreen.kt         # NEW (3.11): verify, extract, move/rename rules
├── ui/PreviewScreen.kt             # NEW (3.11): Media3 preview, zip contents, sequential
├── ui/PowerScreen.kt               # NEW (3.14): priority, conflicts, headers, mirrors, rules
├── ui/SettingsScreen.kt            # NEW (3.6/3.13): all settings groups + theme + privacy
├── ui/OnboardingScreen.kt          # NEW (3.9): 4-step first run + NIA offer
├── ui/HelpScreen.kt                # NEW (3.9): battery guide, honest limits
├── viewmodel/*.kt                  # NEW: one ViewModel per screen (StateFlow, lifecycle-aware)
├── CategoryResolver.kt             # NEW (3.2): extension/MIME → category
├── QueueDispatcher.kt              # NEW (3.4): promotion from the queue query
├── SchedulerEngine.kt              # NEW (3.5): window + cap evaluation (pure)
├── PatternExpander.kt              # NEW (3.14): [01-20] expansion, 100 cap
├── MirrorProviderImpl.kt           # NEW (3.14): implements the 2.12 MirrorProvider hook
└── ...                             # DownloadsFeature.kt placeholder replaced by the real screens

automation/src/main/java/com/dreamsofts/neodm/automation/
├── DownloadCommands.kt             # NEW (3.8): interface + implementation (no settings access)
└── AutomationModule.kt             # CHANGED: binds DownloadCommands

core-data/src/main/java/com/dreamsofts/neodm/data/
├── QueueEntity.kt / CategoryEntity.kt / SiteRuleEntity.kt   # NEW (3.4/3.2/3.14)
├── MirrorEntity.kt / TagEntity.kt                           # NEW (3.14/3.10)
├── NeoDMDatabase.kt              # CHANGED: version 3 → 4 (+ FTS table)
├── Migrations.kt                 # CHANGED: MIGRATION_3_4 (tables + columns + seeds)
├── EngineSettings.kt             # CHANGED: theme/lite/NIA/analytics/lock/storage/conflict/profile/DoH keys
└── FtsDao.kt                     # NEW (3.10): FTS search + rebuild

core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── SegmentPlanner.kt             # CHANGED (3.11): sequential mode (in-order segments)
├── NetworkPolicy.kt              # CHANGED (3.14): CHARGING_REQUIRED/BATTERY_LOW/THERMAL_LIMIT/VPN_REQUIRED reasons
├── MirrorProvider.kt             # CHANGED (3.14): the 2.12 hook gains its implementor (in :feature-downloads)
└── QueuePromotion.kt             # NEW (3.4): promotion rule (query + cap)

core-network/src/main/java/com/dreamsofts/neodm/network/
├── DohResolver.kt                # NEW (3.14): opt-in DoH (no hard-coded endpoint)
└── ...                           # header injection reuse for 3.14 custom headers

core-runtime/src/main/java/com/dreamsofts/neodm/runtime/
├── PresenceProvider.kt           # CHANGED (3.7): interaction timer (away signal)
└── HealLog.kt                    # CHANGED: new event kinds (window/cap/mirror/rebuild/batch)

app/src/main/java/com/dreamsofts/neodm/
├── MainActivity.kt               # CHANGED (3.0): typed NavHost, token bottom nav, theme override
├── ui/theme/Theme.kt             # CHANGED (3.13): theme override call site (Light/Dark/AMOLED/Material You)
├── notifications/DownloadNotifications.kt  # NEW (3.3): combined + per-download, actions, deep links
├── onboarding/OnboardingHost.kt  # NEW (3.9): first-run flow
├── tile/DownloadTileService.kt   # NEW (3.12): QS tile (pause/resume all)
├── widget/DownloadsWidget.kt     # NEW (3.12): Glance widget (event-driven, coalesced)
├── shortcuts/                    # NEW (3.12): Add download / Pause all deep links
└── ...                           # debug screens stay for debug builds; release nav no longer references them

macrobenchmark/                   # CHANGED (T011): DownloadBenchmark drives the real add flow, not the debug screen
```

**Structure Decision**: No existing module boundary is moved. Two additions only: `DownloadCommands` in `:automation` (the plan's 3.8 requirement — the UI needs a write path before Phase 7 exists) and the sequential planner mode inside `:core-engine` (the plan's 3.11 requirement — segment order is a planner input, not a UI concern). The debug screens are not deleted; they leave the release navigation and stay reachable in debug builds.

## Implementation Phases (for the Tasks stage — dependency order)

### Phase A — Foundations (no user story work can begin until this is complete)

1. Typed navigation + token bottom nav (3.0): sealed destinations, typed args, `launchSingleTop` + `popUpTo` + `restoreState`; release nav = Browser / Downloads / Settings; debug routes leave release nav. Theme override call site + `strings.xml` migration start (all new copy in resources; hardcoded labels moved as touched).
2. `DownloadCommands` in `:automation` (3.8.3): interface + implementation + architecture tests (no UI direct engine/Room writes; no settings access).
3. Room v3 → v4 migration (data-model §1): tables + columns + seeds + `MIGRATION_3_4` + regenerated schema JSON + migration test. `EngineSettings` new keys (data-model §1.3).
4. Hilt wiring for the new ViewModels + repositories + `DownloadCommands` in `:app` / `:feature-downloads`.

### Phase B — Alpha slice 1: intake, list, detail, notifications (3.1, 3.2, 3.3)

5. **3.1**: share-intent handling, add sheet + Paste + probe card, VIEW chooser filters, invalid-URL rejection.
6. **3.2**: downloads list (LazyColumn, branches, filters, sort, token rows), categories + custom categories + publish folders.
7. **3.3**: detail screen (segment map, speed, ETA, host, hash), combined + per-download notifications with actions + deep links, in-context `POST_NOTIFICATIONS`, tier-ticked progress.

### Phase C — Alpha slice 2: queues, scheduler, settings, away (3.4, 3.5, 3.6, 3.7)

8. **3.4**: Main/Sync/custom queues, dispatcher promotion from the query, concurrency enforcement, reorder, safe delete, failed-item retry-to-end.
9. **3.5**: scheduler UI (windows, days, caps), window evaluation + ladder driving, `WAITING_LIMIT` wake, exact-alarm guide + fallback.
10. **3.6**: Settings screens for all 2.5/2.10/2.11 hooks (+ `proxy_type` selector), Keystore+Tink credential store, per-download options.
11. **3.7**: away detection (screen + 1-minute interaction timer) + global-cap bypass behind the default-OFF toggle.

### Phase D — Alpha slice 3: batch, onboarding, history (3.8.1/3.8.2, 3.9, 3.10)

12. **3.8**: batch add (capped probes, failure listing), bulk actions + on-complete (through `DownloadCommands`).
13. **3.9**: onboarding flow (≤4 steps, NIA offer, Play-vitals opt-in), battery guide + Help page.
14. **3.10**: history search (FTS4, tags, filters, paging), storage manager + opt-in auto-delete.

### Phase E — v1.0 slice: post-processing, quick-access, personalization (3.11, 3.12, 3.13)

15. **3.11**: checksum verify, extract (ZIP/AES-ZIP/7z, no RAR), move/rename rules, Media3 preview, zip listing, sequential planner mode.
16. **3.12**: share target, foreground clipboard prompt, QS tile, shortcuts, Glance widget (event-driven).
17. **3.13**: themes (Light/Dark/AMOLED/Material You), RTL-safe layouts + `strings.xml` + `localeConfig`, TalkBack labels, adaptive layouts, biometric lock, lock-screen privacy, incognito exclusion.

### Phase F — v1.1 slice: power features (3.14)

18. **3.14**: priority + per-queue concurrency + conflict policy, custom headers/UA/profiles, per-site credentials, `cookies.txt` import, pattern batch (100 cap), mirrors (2.12 hook implementor), site rules, conditions + VPN-only, bandwidth profiles, DoH, backup/restore.

### Phase G — Compile gates (per micro-phase, compile only)

19. After each micro-phase's chunks: `compileDebugKotlin` + `compileDebugUnitTestKotlin` + `assembleDebug` via the sandbox recipe must pass before the next micro-phase starts. No suite is executed; no proof is written. A compile failure stops the line — the next micro-phase does not start on a red build.

### Phase H — Combined verification (later pass, not this spec's tasks)

20. One gate + one proof for Phase 3: the suites in `quickstart.md` §2, the SC greps in §3, `assembleDebug`, and the proof report. Test names attribute failures to their micro-phase. On-device rows are listed open, never claimed.

## Risks

| Risk | Impact | Mitigation |
|---|---|---|
| A screen bypasses `DownloadCommands` and writes the engine/Room directly | Two write paths; Phase 7 inherits a mess | Architecture test (no UI import of engine/Room writes) runs in the gate; the pattern is enforced from Phase A |
| Queue promotion races the cap (two promotions at once) | More than `maxConcurrent` RUNNING | Promotion is a single Room transaction (read cap + promote); the SC-3.4.1 sampling proof covers it |
| Scheduler window opens in Doze and nothing runs | User expects overnight work that never happens | Honest notice at next foreground (FR-3.5-02); the 2.0 spike rows stay open; no promise is made |
| FTS index drifts from `downloads` | Search shows stale/missing rows | Index writes happen in the same transaction as row writes; a rebuild action exists; the gate seeds 5,000 rows and diffs |
| Credential store key loss (reinstall / invalidation) | Saved FTP/proxy credentials stop working | Fail-safe reasons (`FTP_CREDENTIAL_UNAVAILABLE`), Settings offers re-entry; never a crash |
| Tink/Media3/Glance/Coil version drift | A pinned version does not exist or breaks the build | Versions pinned from Maven Central at implement time with a license check each; the spec names the library, not the version, where unverified |
| TalkBack/RTL regressions land late | Accessibility is a polish afterthought | Labels + `start`/`end` are part of every component task; the UI tests include a TalkBack-path leg and an RTL screenshot leg |
| Macrobenchmark still drives the debug screen | Benchmarks measure a screen users never see | T011 re-points `DownloadBenchmark` to the real add flow before the debug screen leaves release nav |
| Sequential mode costs speed and users blame the engine | Perceived regression on healthy hosts | Opt-in per download with the cost stated in one line; default OFF |

## Complexity Tracking

> Fill ONLY if Constitution Check has violations that must be justified

| Violation | Why Needed | Simpler Alternative Rejected Because |
|---|---|---|
| One v3 → v4 migration for fourteen micro-phases (instead of one migration per phase) | The combined spec builds 3.1–3.14 together; fourteen migrations for one build would be churn with no benefit — the migration is still explicit, tested, and committed | Per-phase migrations would force fourteen schema versions for one release train step; the single migration is the direct consequence of the owner's combined-build decision |
| `DownloadCommands` built in Phase 3, not Phase 7 | The UI needs a write path before Phase 7 exists (v1.2); waiting would leave every Phase 3 write bypassing the architecture | Building it in Phase 7 would force Phase 3 to write directly to the engine/Room and then migrate — two write paths and a rewrite |
| Sequential mode touches `:core-engine` inside a UI phase | Segment order is a planner input; only the planner can serve segments in order | A UI-only "sequential" flag would be a lie — the planner would still re-split; the engine change is confined to segment order |
| No other complexity added | — | — |
