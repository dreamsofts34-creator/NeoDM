# Phase 3 — Research

## What already exists (verified by reading the code, 2026-11-27)

**App shell (`app/src/main/java/com/dreamsofts/neodm/`, 31 Kotlin files).** `MainActivity.kt` hosts the only `NavHost` (`:81,153-185`, start destination `"download"`) with three bare string-literal routes — `"download"` → `DebugDownloadScreen`, `"health"` → `HealthScreen`, `"selfheal"` → `SelfHealActivityScreen` — and a Material3 `NavigationBar` with three `NavigationBarItem`s whose labels are hardcoded `Text("Download")` / `Text("Health")` / `Text("Self-heal")`, with no `popUpTo` / `launchSingleTop` / `restoreState`. There is no `*ViewModel*` anywhere in `app/src/main/java/`, no `LazyColumn`, no `BottomSheet`, no `WebView`, and no Settings/Browser/Add-download file. The Safe Mode banner sits above the `NavHost` (`MainActivity.kt:87-96,127-151`, 60 s ticker).

**Theme (`ui/theme/`).** `Color.kt` implements the design tokens for light + dark (`Pri 0xFFF2501B`, `Ok 0xFF1E8E5A`, `BgLight 0xFFF5F1EA`, `CardLight 0xFFFFFDF8`, dark `BgDark 0xFF12100E`, etc.); no Material purple survives. `Type.kt` bundles Geist (400–800, `res/font/geist*.ttf` + `geist.xml`) and Geist Mono (500–700, `geist_mono.xml`) with `assets/fonts/OFL-Geist.txt`; the type scale matches the tokens (displayLarge 56sp/800/−3.4, hero speed 46sp/700/−3 mono, headlineLarge 32sp/700/−1.2, body 14.5sp, mono labels 11–12sp). `Shape.kt` defines the token shapes (`extraLarge 28dp`, `HeroPanelShape 26dp`, `SearchPillShape 31dp`, `ActionPillShape 28dp`, `BottomSheetShape 28dp`) — but a grep finds no use of the four named shapes in `app/src/main/java/`; debug screens use `MaterialTheme.shapes.large` (22dp) and a hardcoded `RoundedCornerShape(12.dp)`. No shadow/motion tokens exist in code. `Theme.kt:13-18` is `NeoDMTheme(darkTheme = isSystemInDarkTheme())`; its comment promises a Light/Dark override from Settings (Phase 3) — no such call site exists yet.

**Screens: debug only.** `DebugDownloadScreen.kt` (URL field, Connections field, many-connections switch, Start/Pause/Resume/Cancel, selected-download readout with the 8-segment bar, `summaries.forEach` in a `Column` + `verticalScroll`) reads the real engine (`engine.observeAll()`, `DownloadSummary`) and states in its header comment that no user-facing list, add dialog, categories, or queues exist (Phase 3). `HealthScreen.kt` is observe-only health. `SelfHealActivityScreen.kt` (HealLog list newest-first via `healLogDao.observeRecent(100)`, Safe Mode card, DB-rebuild cards, diagnostics export to `filesDir/neodm-diagnostics-<ts>.zip`) states in its comment that it is reached from the debug bottom nav and Phase 3 owns user-facing surfacing. Status text is the raw enum name (`summary.status.name`); `DownloadStatus` has 14 states. There is no Browser, Settings, download-detail, or user downloads-list composable.

**Strings.** `app/src/main/res/values/strings.xml` holds 12 strings, all English (app name, download/resume channel names + copy). No `stringResource` usage exists anywhere in `app/src/main/java/` — all on-screen labels are hardcoded `Text("…")` in Kotlin. No non-English user-facing text exists. Notification copy is also hardcoded: `LinkExpiredNotifier` ("Link expired — tap to refresh", `neodm_link_expired`, HIGH), `CaptivePortalNotifier` ("Wi-Fi sign-in required — tap to sign in", `neodm_captive_portal`, HIGH), `RebuildNotifier` ("Database rebuilt", `neodm_rebuild`, HIGH).

**Engine surface the UI consumes.** `DownloadEngine` (`core-engine/.../engine/DownloadEngine.kt`): `enqueue(EnqueueRequest): Long`, `pause/resume/cancel(id)`, `setDownloadSpeedLimit(id, bytesPerSec?)`, `resumeIfSpaceAvailable()`, `restartModule()`, `observe(id): Flow<DownloadEvent>`, `observeAll(): Flow<List<DownloadSummary>>`. `EnqueueRequest` already carries `fileNameOverride`, `expectedHash` (32/40/64 lowercase hex), `requestedConnections`, `ftpCredentialRef`, `proxyHost/Port/CredentialRef`, `wifiOnly`, `allowMetered` (nullable = inherit). `DownloadEvent.Progress` carries `segmentCount` + `segmentRanges` (2.2). `DownloadRepository`: `observe(id)`, `observeAll()`, `getByStatus(es)`, `setSpeedLimitBytesPerSec`, `delete`, segment access. `DownloadEntity` already has `queueId` / `categoryId` (nullable, dangling — no target tables), `priority`, `destination`, `sourceType`, `publishState`, `expectedHash` / `actualHash`, `errorReason`, `retryCount`, `nextRetryAt`, `wifiOnly`, `allowMetered`, `speedLimitBytesPerSec`, proxy + FTP credential refs.

**Settings keys (`EngineSettings`, `core-data/.../EngineSettings.kt`).** `manyConnections`, `globalSpeedLimitBps` (null = unlimited, `MIN_SPEED_LIMIT_BPS = 1024`), `fullSpeedWhenAway`, `proxyHost` / `proxyPort` / `proxyCredentialRef` / `proxyType` (nullable string, `"http"`|`"socks"`), `wifiOnlyGlobal`, `allowMeteredGlobal`, `chargingOnlyDownloads`, `lastChunkDownloadIds` — each a `Flow` + a setter. Only `manyConnections` is surfaced anywhere in UI (a switch on the debug screen).

**What does NOT exist in code (verified by grep).** No `DownloadCommands` anywhere (the `:automation` module holds only `AutomationModule.kt` + its test). No `Queue`, `Scheduler`, `Category`, `ScheduleWindow`, or `DataCap` class anywhere in `core-data`, `core-engine`, `app`, or `feature-downloads`. No `categories`, `queues`, `site_rules`, `hash_index`, or `paired_devices` tables — Room is schema v3 with exactly four entities (`DownloadEntity`, `SegmentEntity`, `HealLogEntity`, `HostHistoryEntity`). No scheduler window state: `WorkChunkHost` offers `scheduleChunk(ids)`, `rescheduleAfterBoot()`, `clearPersistedChunk()`, `cancelChunk()`; `ExactAlarmHost` offers `canScheduleExactAlarms()`, `setExact(triggerAtMs)`, `cancel()`; `BootReceiver` re-schedules + posts the resume notification and never auto-starts. `HealLogDao` offers `observeRecent(100)`, `recent()`, `insertAndPrune(keep = 500)`, `count()`.

**Notifications.** Five channels are created in code, none in the manifest: `neodm_downloads` (LOW, `DownloadService.kt:96-101,113`, also re-created by `UidtProgressNotifier`), `neodm_resume` (HIGH), `neodm_link_expired`, `neodm_captive_portal`, `neodm_rebuild` (all HIGH). There is no combined-progress notification and no per-download notification with actions yet.

**Manifest (`app/src/main/AndroidManifest.xml`).** Exactly one activity (`.MainActivity`, MAIN/LAUNCHER). Services: `.service.DownloadService` (`foregroundServiceType="dataSync"`), `.execution.DownloadJobService` (`BIND_JOB_SERVICE`). Receivers: `.execution.BootReceiver` (BOOT_COMPLETED), `.execution.ExactAlarmReceiver`. Permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `RUN_USER_INITIATED_JOBS`, `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`, `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`. `allowBackup="false"`, `networkSecurityConfig` set. No `TileService`, no widget receiver, no `ACTION_SEND`/`ACTION_VIEW` intent filters for downloads exist yet.

**Version catalog (`gradle/libs.versions.toml`).** On the classpath: navigation-compose 2.9.0 (a `MainActivity.kt:47-52` comment notes the plan pin 2.10.2 needs compileSdk 37, not published — do not bump), lifecycle 2.10.0, room 2.8.5, datastore 1.3.0, work-runtime, okhttp 5.4.0, junit 4.13.2, archunit 1.5.1, `compose-ui-test-junit4`. **Not** on the classpath: Media3, Glance, Coil, Tink, `security-crypto`, biometric, WindowSizeClass. Each must be added with a license check + a version pinned from Maven Central at implement time.

**Feature modules are placeholders.** `feature-downloads/.../DownloadsFeature.kt` says "NeoHub / Home + Browse / Categories / Settings screens arrive in Phase 3 (vertical slices 3.1–3.7)". `feature-browser/.../BrowserFeature.kt` says the browser screen arrives in Phase 5. No Compose exists in any feature module. The macrobenchmark (`DownloadBenchmark.kt`, `BaselineProfileGenerator.kt`) drives the *debug* screen via UiAutomator (`By.text("Download")` → `By.text("File URL")` → `By.text("Start")`, waiting for `By.text("COMPLETED")`) and notes it is "the only download trigger that exists before Phase 3 UI".

## Decision 3.0-1 — Typed routes replace the string literals; the bottom nav becomes the token nav

The three debug routes are bare strings with no arguments, no single-top, and no state restore. Phase 3 introduces a sealed `NeoDMDestination` set in `:app` (typed routes, download id as a typed argument, `launchSingleTop` + `popUpTo` + `restoreState` on bottom-nav taps). The release bottom nav becomes the token nav — Browser / Downloads / Settings with the raised 52dp middle button. The debug routes (`health`, `selfheal`) leave the release nav; Health stays debug-only, and the Self-heal screen moves under Settings → Diagnostics as the user-facing surfacing (handoffs.md §4). The debug screens themselves are kept for debug builds (the macrobenchmark re-point in T011 must land before they are unreachable).

## Decision 3.0-3 — UI tests run under Robolectric in `src/test` (JVM)

No emulator exists in the sandbox, so no `androidTest` (instrumented) test is added in this spec. Compose UI tests run under Robolectric in the unit-test source set (`compose-ui-test-junit4`, already on the classpath, + Robolectric pinned from Maven Central at implement time, license-checked). Anything Robolectric cannot prove — TalkBack on a real device, the QS tile and Glance widget on a real device, overnight scheduler windows, the 1 GiB benchmark — stays an open on-device row in the gate (tasks.md T109), never claimed from Robolectric.

## Decision 3.0-2 — Library-first choices (verify at implement time)

Official Compose Navigation 2.9.0 (already on the classpath) is the navigation library — no Decompose/Voyager/Circuit (Android-only scope, owner decision 2026-11-26). Thumbnails and image preview use Coil 3 (verify the version from Maven Central at implement time; it is the catalog's image-loading pick). Standard components (buttons, dialogs, pickers, bottom sheets, lists) come from Composables UI first — copy the component and adapt it to the theme instead of hand-rolling one. Adaptive tablet/foldable layouts use the official `WindowSizeClass` (`androidx.compose.material3:material3-window-size-class`, verify version); Composive's responsive dimensions are used only where their API verifies against the installed version (the skill's own honest note: small/young library, ~50 stars). Blur, if needed, uses Haze (verify version). No library is added without its license check (constitution II).

## Decision 3.1-1 — Probe before any add commits, on every intake path

The engine's probe is the gate: no intake path (share, paste, VIEW, batch, pattern, widget, shortcut) creates a row before the probe returns. A failed probe shows the engine's reason and creates nothing. This is already the engine's contract (`enqueue` probes); the UI's job is to never bypass it with a direct insert.

## Decision 3.2-1 — Branches are Room queries; the list is a LazyColumn with stable keys

The list reads `DownloadRepository.observeAll()` (or a per-branch query) through a ViewModel as a `StateFlow`, rendered in a `LazyColumn` with stable keys (`download id`) and `contentType` (row vs section). No `Column` + `verticalScroll` list survives (the debug screen's pattern does not scale to 5,000 rows). Sort and filter are query parameters, not in-memory sorts.

## Decision 3.3-1 — Notifications reuse the existing channel; no new channel

The combined + per-download notifications use the existing `neodm_downloads` channel (LOW). No new notification channel is created in 3.3. The HIGH channels (`neodm_resume`, `neodm_link_expired`, `neodm_captive_portal`, `neodm_rebuild`) are reused unchanged.

## Decision 3.4-1 — Queues are seeded by the migration; the dispatcher promotes from the query

The v3→v4 migration inserts the Main + Synchronization rows and the six built-in categories. The dispatcher promotion rule is the query in FR-3.4-03; no in-memory queue list is introduced. Concurrency is enforced at promotion time, not by counting RUNNING rows after the fact.

## Decision 3.5-1 — Windows are permissions; WAITING_LIMIT wakes here

The 2.8 handoff governs: a window is a permission to run a chunk. The scheduler stores windows on the queue row and drives `WorkChunkHost.scheduleChunk` / `ExactAlarmHost.setExact` — it never calls the engine directly. This spec wakes `WAITING_LIMIT` (spec 008 left it dormant); `WAITING_NETWORK` stays the 2.11 state and is not redefined.

## Decision 3.6-1 — Keystore + Tink; EncryptedSharedPreferences is not used

The production store is a Keystore AES/GCM key wrapping a Tink AEAD keyset, with the encrypted blob in DataStore and the alias as the `CredentialRef`. `security-crypto` is deprecated (G-15) and is not added. The `proxy_type` kind selector is a Settings row only; per-download proxy inherits the global kind (chunk 6 decision — there is no per-download kind field, and this spec does not add one).

## Decision 3.7-1 — Away is screen OFF or 1 minute without interaction

The desktop 1-minute input-inactivity signal does not exist on Android. The adopted proxy is screen state (via the existing `PresenceProvider` / `AppPresenceProvider`) plus a 1-minute interaction timer in `:app`. The bypass lifts only the global cap. The UI copy states the adaptation (FR-3.7-03).

## Decision 3.8-1 — DownloadCommands is built in Phase 3, not Phase 7

Architecture §1.8 + G-25 require UI writes through `DownloadCommands`; plan 3.8 references "the layer in 7.1", but Phase 7 ships in v1.2, after this phase's Alpha. Phase 3 builds the interface + implementation in `:automation` (3.8); Phase 7 exposes the same layer over MCP/remote without rebuilding it. If Phase 7 later finds the interface insufficient, it extends it — it does not build a second one.

## Decision 3.9-1 — Crash reporting is Play vitals only; analytics stays OFF

No third-party crash/analytics SDK is added. Crash reports are opt-in through Play vitals; analytics is default OFF. This is an adopted default, owner-changeable without redesign.

## Decision 3.10-1 — History is a view + FTS4; duplicates are name+size only

History is the `downloads` rows plus a `downloads_fts` (Room FTS4) index over names and URLs. The SHA-256 `hash_index` for duplicate warnings is Phase 6.3's table and is not built here; 3.10's duplicate cleanup uses name+size only. Tags live in `download_tags` (normalized, one row per tag).

## Decision 3.11-1 — Extract libraries and the sequential planner mode

ZIP uses `java.util.zip` (stdlib). AES-ZIP uses zip4j and 7z uses Apache Commons Compress — each license-verified (Apache-2.0 expected) at implement time. RAR is not supported. Preview uses Media3 (verify version + Apache-2.0 at implement time). Sequential mode is a planner mode, not a UI-only flag: a per-download `sequential` flag constrains the planner to in-order segments (new `:core-engine` code in 3.11, not a new engine).

## Decision 3.12-1 — Clipboard is foreground-only; the widget is event-driven

There is no background clipboard read anywhere (Android 10+ forbids it; the prompt fires only on foreground with a URL on the clipboard). The Glance widget updates on download state change, coalesced to at most one update per 5 s, with no periodic refresh job. The Quick Settings tile is a `TileService` that calls `DownloadCommands`.

## Decision 3.13-1 — Themes, RTL infrastructure, English copy

AMOLED is a pure-black theme variant; Material You uses the system dynamic color scheme. All layouts use `start`/`end`; all copy moves into `strings.xml` (replacing the hardcoded `Text("…")` labels); per-app language is wired via `localeConfig` (G-36). Shipped copy stays professional English only (owner decision 2026-11-26) — Urdu/Arabic translations are not in this spec. Accessibility labels are part of every component task, not a polish pass.

## Decision 3.14-1 — Mirrors implement the 2.12 hook; conditions reuse the 2.11 policy

`download_mirrors` + a `MirrorProvider` implementation is the implementor the 2.12 stall ladder's mirror step was waiting for. "Only when" conditions and VPN-only are evaluated by the existing `NetworkPolicy` rule engine and park in `WAITING_NETWORK` with the reason named — no second policy engine is built. Pattern batches cap at 100 URLs. Backup/restore is JSON without secrets and restores as QUEUED (T048).

## What is NOT built (scope guard)

- No browser (Phase 4), no extractor (Phase 5), no NIA policy or `hash_index` (Phase 6), no MCP/remote (Phase 7), no torrent (Phase 9).
- No second downloads list, second settings store, second scheduler, second policy engine, or second credential store.
- No silent background clipboard monitoring, no AccessibilityService interception, no `MANAGE_EXTERNAL_STORAGE`, no YouTube downloader, no RAR extraction, no second host-history table, no second speed limiter, no second supervisor.
- No Urdu/Arabic string translations (English-only app copy, owner decision); no analytics SDK; no third-party crash SDK.

## Sources

- `docs/plan.md` §3.1–§3.14, §8.3 (release train), §8.5 (G-32–G-37) — Rev 3, final 2026-11-25.
- `docs/architecture.md` §1.4, §1.8, §1.9, §3, §4, §13, §14.
- `docs/features.md` — v1 / v1.0 / v1.1 rows; Extra features; UX/privacy.
- `docs/review.md` — G-04, G-06, G-11, G-13, G-15, G-25, G-32–G-37.
- `specs/008-phase-2-5-to-2-13-combined/logs/handoffs.md` §4–§6 — Phase 3 handoffs (2.12 downloads-UI surfacing, 2.8 scheduler windows, 2.5/2.10/2.11 Settings hooks).
- Code verified 2026-11-27 by reading: `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt`, `debug/DebugDownloadScreen.kt`, `debug/HealthScreen.kt`, `debug/SelfHealActivityScreen.kt`, `ui/theme/Color.kt`, `ui/theme/Shape.kt`, `ui/theme/Theme.kt`, `ui/theme/Type.kt`, `app/src/main/res/values/strings.xml`, `app/src/main/AndroidManifest.xml`, `core-engine/.../engine/DownloadEngine.kt`, `core-data/.../data/EngineSettings.kt`, `core-data/.../data/DownloadEntity.kt`, `core-data/.../data/DownloadRepository.kt`, `core-data/.../data/HealLogDao.kt`, `app/src/main/java/com/dreamsofts/neodm/execution/WorkChunkHost.kt`, `ExactAlarmHost.kt`, `BootReceiver.kt`, `feature-downloads/.../DownloadsFeature.kt`, `gradle/libs.versions.toml`, `macrobenchmark/.../DownloadBenchmark.kt`.
- Greps verified 2026-11-27: `DownloadCommands` (zero hits — does not exist yet); `class Queue|class Scheduler|class Category|ScheduleWindow|dataCap` (zero hits — no queue/scheduler model in code); `media3|glance|coil|tink|security` in `gradle/libs.versions.toml` (zero hits — none on the classpath); `@Entity` in `core-data/src/main` (exactly four entities; schema v3).
- `design-tokens.md` — the single source of truth for the look (Geist + Geist Mono, SIL OFL 1.1, bundling allowed).
- `~/workspace/custom-skills/compose-ui-libraries/SKILL.md` — library-first sources (official Compose Navigation, Coil 3, Composables UI, Composive verify-first, Haze).
