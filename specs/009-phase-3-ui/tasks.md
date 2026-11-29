# Tasks: Phase 3 — App Shell, Downloads UI, Queues, Scheduler

**Input**: Design documents from `/specs/009-phase-3-ui/` (spec.md, plan.md, research.md, data-model.md, contracts/phase-3-ui.md, quickstart.md)

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Tests are included — the spec's success criteria (SC-3.1.1–SC-3.14.5) explicitly require proof in the combined gate, and quickstart.md §2 names the suites. Tests are written first per user story and must FAIL before implementation where they cover new behaviour — **but they are NOT executed during this build**: each test task is compile-checked only (`compileDebugUnitTestKotlin`), and execution waits for the combined Phase 3 verification pass (one gate + one proof for Phase 3, owner workflow decision 2026-11-27). A test task is done when the test code compiles and would fail against the unimplemented code by inspection (assertions reference behaviour that does not exist yet). **UI tests run under Robolectric in `src/test` (JVM)** — `compose-ui-test-junit4` (already on the classpath) + Robolectric (version pinned from Maven Central at implement time); no emulator exists in the sandbox, so no `androidTest` (instrumented) test is added in this spec. On-device UI rows (TalkBack on a real device, overnight windows, QS tile on a real device) stay open rows in the gate, never claimed from Robolectric.

**Organization**: Tasks are grouped by micro-phase, then by user story, to enable independent implementation and testing of each story.

**Execution order rule (binding)**: Within each user story, tasks execute in **section order, not ID order** — the "Tests for User Story N" subsection is written first (tests MUST FAIL before implementation, compile-checked only), then the "Implementation for User Story N" subsection. Task IDs are stable labels for traceability only; a higher ID never means "do this later" when the task sits in an earlier section. Micro-phase order (3.0 foundations → 3.1 → 3.2 → 3.3 → 3.4 → 3.5 → 3.6 → 3.7 → 3.8 → 3.9 → 3.10 → 3.11 → 3.12 → 3.13 → 3.14) still governs across micro-phases, per Dependencies & Execution Order below — note 3.8.3 (`DownloadCommands`) is built in the foundations (Phase A), not in 3.8, because every later micro-phase writes through it; 3.5 runs after 3.4 (windows attach to queues); 3.14 runs last (it consumes the credential store, the mirror hook, and the policy engine).

**Project rules (non-negotiable)**: Android only (Kotlin + Jetpack Compose, Material 3, official Compose Navigation 2.9.0 first). Research first, never guess — source every external fact. Library-first UI: Composables UI components first, Coil 3 for images, WindowSizeClass for adaptive layouts, Composive verify-first; never invent a component a library provides. Design tokens are the law — no reskin. Professional English copy only in the app; Settings copy minimal, no extra labels. Test only what changed or is new (delta testing) — in this build that means compile checks only; the suites run once, in the combined gate. Report honestly what was verified and what was not. **Local verification only**: every JVM needs `-Djava.net.preferIPv4Stack=true` (JAVA_TOOL_OPTIONS carries it); refresh the truststore before every build (`~/workspace/project-neo/sandbox/refresh-truststore.sh`); stop the host Gradle daemon first (`./gradlew --stop`) if the daemon lock blocks; run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]`. **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first.

**Carried-forward numbers (do not re-decide)**: queue concurrency default 4 (range 1–8); failed item re-queues at queue end, `nextRetryAt` ≥ 30 s, at most 3 queue-level retries; throttle wait slices ≤ 100 ms; presence = screen ON + app foreground; full-speed-when-away default OFF; learned-limit steps −1/+1 (2.6 — no Phase 3 writer touches them); breaker ≥3 failures/10 min, 10-minute cooldown; Safe Mode ≥3 crashes/10 min; journal snapshot throttle 5 minutes; heal_log cap 500 rows; data-cap suggestion 200 MB / 5 h (not an imposed value); batch probe concurrency 4; pattern batch cap 100 URLs; widget update coalescing 5 s; FTS search under 200 ms at 5,000 rows; progress tick LOW 1 Hz / MID 2 Hz / HIGH 2–4 Hz. **Phase 3 adopted numbers (do not re-decide)**: away = screen OFF or 1 minute without interaction; onboarding ≤ 4 steps, once; auto-delete default OFF, 30 days, files-only default; conflict default RENAME; night profile 00:00–06:00; notification action ack ≤ 100 ms.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[P] per shared file**: At most one task appending to a given file keeps `[P]`; the other tasks appending to that same file run sequentially after it (they would otherwise merge-conflict). Shared files in this spec: `MainActivity.kt` (3.0/3.3/3.12/3.13 wiring), `DownloadEntity.kt` + `Migrations.kt` (one migration — sequential by design), `EngineSettings.kt` (3.6/3.9/3.10/3.13/3.14 keys), `Theme.kt` (3.13), `DownloadCommands.kt` (3.8.3 foundation + 3.8 bulk use).
- **[Story]**: Which user story this task belongs to (e.g., US-3.1.1, US-3.14.5)
- Include exact file paths in descriptions

## Path Conventions

- Feature downloads: `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/`
- App: `app/src/main/java/com/dreamsofts/neodm/`
- Automation: `automation/src/main/java/com/dreamsofts/neodm/automation/`
- Engine: `core-engine/src/main/java/com/dreamsofts/neodm/engine/`
- Data: `core-data/src/main/java/com/dreamsofts/neodm/data/`
- Network: `core-network/src/main/java/com/dreamsofts/neodm/network/`
- Runtime: `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/`
- Tests: `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/`, `app/src/test/java/com/dreamsofts/neodm/`, `automation/src/test/java/com/dreamsofts/neodm/automation/`, `core-engine/src/test/java/com/dreamsofts/neodm/engine/`, `core-data/src/test/java/com/dreamsofts/neodm/data/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the baseline is green and the UI test infrastructure this spec needs exists before any code changes.

- [x] T001 Verify baseline green via the sandbox recipe (`~/workspace/project-neo/sandbox/refresh-truststore.sh`, then `~/workspace/project-neo/sandbox/run-build.sh :feature-downloads:compileDebugKotlin :app:compileDebugKotlin :automation:compileDebugKotlin :core-engine:compileDebugKotlin :core-data:compileDebugKotlin assembleDebug`) and record the baseline result in `specs/009-phase-3-ui/logs/baseline.md` (create `logs/`; compile checks only — no suite execution, per the workflow rule)
- [x] T002 [P] Confirm the UI-test path: `compose-ui-test-junit4` is on the classpath (verified in research) and pin a Robolectric version from Maven Central for JVM Compose UI tests; record the version + license in `specs/009-phase-3-ui/logs/dependency-check.md` (no instrumented `androidTest` is added in this spec — no emulator exists in the sandbox)
- [x] T003 [P] Audit the current navigation + theme against `design-tokens.md`: list every hardcoded label, every `left`/`right` layout usage, and every debug-only route reference in `specs/009-phase-3-ui/logs/navigation-audit.md` — the 3.0/3.13 tasks work from this list

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Pure foundations every micro-phase depends on — typed navigation, the command layer, the v3→v4 migration, settings keys, DI wiring. No user story work can begin until this phase is complete.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete.

- [x] T004 Implement the sealed `NeoDMDestination` route set with typed arguments in `feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/navigation/DownloadsNav.kt` per research Decision 3.0-1 (routes: Downloads list, detail(id), add, queues, scheduler, settings, history, storage, onboarding, help; `launchSingleTop` + `popUpTo` + `restoreState` on bottom-nav taps)
- [x] T005 [P] Rebuild the bottom nav in `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` as the token nav (Browser / Downloads / Settings, raised 52dp middle button, `pri` underline on active) per `design-tokens.md`; debug routes (`health`, `selfheal`) leave the release nav (kept reachable in debug builds only)
- [x] T006 Implement `DownloadCommands` (interface + implementation: `list/add/pause/resume/remove/startQueue/stopQueue`) in `automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommands.kt` per contracts §8 (writes through engine + repositories; reads from repositories; no settings access; `startQueue`/`stopQueue` have no engine method — implement via queue promotion control, see contracts §8.2) + the architecture test in `automation/src/test/java/com/dreamsofts/neodm/automation/DownloadCommandsTest.kt` (no settings access; unknown id no-ops)
- [x] T007 Implement the Room v3 → v4 migration in `core-data/src/main/java/com/dreamsofts/neodm/data/Migrations.kt` per `data-model.md` §1 (tables `queues`, `categories`, `site_rules`, `download_mirrors`, `download_tags`, `downloads_fts`; `downloads` new columns; seeds Main + Synchronization + six categories; `queueId` NULL backfilled to Main) + `NeoDMDatabase` version 3 → 4 + regenerated schema JSON (committed)
- [x] T008 [P] Add the `EngineSettings` new keys in `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt` per `data-model.md` §1.3 (`theme_mode`, `lite_mode`, `nia_enabled`, `analytics_opt_in`, `crash_reporting_opt_in`, `app_lock_enabled`, `hide_filenames_on_lockscreen`, `auto_delete_*`, `conflict_policy`, `bandwidth_profiles_*`, `night_*`, `doh_*`) with the stated defaults
- [x] T009 [P] Add the migration test in `core-data/src/test/java/com/dreamsofts/neodm/data/MigrationTest.kt` (v3 → v4 preserves rows, seeds Main/Sync + six categories, backfills `queueId`, FTS table exists) + the `queues`/`categories` DAO + repository methods in `core-data/src/main/java/com/dreamsofts/neodm/data/QueueRepository.kt` and `CategoryRepository.kt`
- [x] T010 [P] Wire Hilt for the new ViewModels + repositories + `DownloadCommands` in `app/src/main/java/com/dreamsofts/neodm/AppModule.kt` and `feature-downloads` DI (one ViewModel per screen, `StateFlow`, lifecycle-aware collection)
- [x] T011 [P] Re-point `macrobenchmark/.../DownloadBenchmark.kt` + `BaselineProfileGenerator.kt` to the real add flow (typed add route + Start button) per research §"What already exists" — the debug screen must not be the benchmarked trigger once it leaves release nav

---

## 3.1 — Add-download flows

### Tests for User Story 3.1.1 (share intent)

- [x] T012 [P] [US-3.1.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` covering: first URL extracted from shared text; shared text with no URL shows "no link found" and creates no row; probe card shows name/size/Resumable; HTML-trap probe shows the failure and creates no row (SC-3.1.1)

### Implementation for User Story 3.1.1

- [x] T013 [US-3.1.1] Implement share-intent handling (`ACTION_SEND` text/plain + `*/*`) in `feature-downloads/.../ui/AddDownloadSheet.kt` + the intent filter in `app/src/main/AndroidManifest.xml` (URL extraction per FR-3.1-01; probe-before-row per contracts §1.1)
- [x] T014 [US-3.1.1] Implement the probe card (name, size/"unknown size", `Resumable`, category, queue, Start now / Later) in `feature-downloads/.../ui/AddDownloadSheet.kt` per `design-tokens.md` (add sheet: grab handle, link field + Paste, probe card, orange Start button)

### Tests for User Story 3.1.2 (paste/add dialog)

- [x] T015 [P] [US-3.1.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` covering: Paste reads the clipboard in the foreground; invalid URL rejected inline with no row; rename enqueues under the new name (SC-3.1.2)

### Implementation for User Story 3.1.2

- [x] T016 [US-3.1.2] Implement the add sheet link field + Paste button + file-info dialog (name editable/sanitized, size, category, queue, Start now / Later) in `feature-downloads/.../ui/AddDownloadSheet.kt` per FR-3.1-04/05/06

### Tests for User Story 3.1.3 (VIEW chooser)

- [x] T017 [P] [US-3.1.3] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AddDownloadTest.kt` covering: `.zip` VIEW offers NeoDM and adds via the probe card; ordinary `https://` web navigation does not offer NeoDM (SC-3.1.3)

### Implementation for User Story 3.1.3

- [x] T018 [US-3.1.3] Add the scoped `ACTION_VIEW` intent filters (downloadable MIME types + extensions only, never `text/html` navigation) in `app/src/main/AndroidManifest.xml` per FR-3.1-07/08 + contracts §1.3

---

## 3.2 — Download list + categories

### Tests for User Story 3.2.1 (list)

- [x] T019 [P] [US-3.2.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadsListTest.kt` covering: branches All/Unfinished/Finished/Queues as Room queries; filter tabs All/Active/Done; sort name/size/date/status persisted per branch; row shows ext badge + 8-segment bar + mono downloaded/total + engine status; kill/reopen returns the identical list (SC-3.2.1)

### Implementation for User Story 3.2.1

- [x] T020 [US-3.2.1] Implement the downloads list screen (`LazyColumn`, stable keys + `contentType`, branches, filter tabs, sort) in `feature-downloads/.../ui/DownloadsListScreen.kt` + `DownloadsListViewModel.kt` per contracts §2.1/2.2 and research Decision 3.2-1 (token row, no invented stage)
- [x] T021 [US-3.2.1] Implement the Downloads hero panel (dark, `DUAL CONNECTION` header, NeoNet diagram, big mono speed, per-network split) in `feature-downloads/.../ui/DownloadsHeroPanel.kt` per `design-tokens.md`

### Tests for User Story 3.2.2 (categories)

- [x] T022 [P] [US-3.2.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/CategoryTest.kt` covering: six built-ins by extension; custom category create/rename/delete; `.mp4` → Video folder, `.zip` → Compressed; deleted category falls back to General without moving files (SC-3.2.2)

### Implementation for User Story 3.2.2

- [x] T023 [US-3.2.2] Implement `CategoryResolver` (extension/MIME → category, General fallback) in `feature-downloads/.../CategoryResolver.kt` + the Categories screen (custom create/rename/delete) in `feature-downloads/.../ui/CategoriesScreen.kt` per FR-3.2-05/06/07
- [x] T024 [US-3.2.2] Wire category publish folders (row records the final folder; publish targets the category folder) in `core-engine/.../engine/Publisher.kt` + `DownloadEntity.destination` write path per FR-3.2-07

---

## 3.3 — Details, notifications, progress

### Tests for User Story 3.3.1 (detail screen)

- [x] T025 [P] [US-3.3.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DownloadDetailTest.kt` covering: 8-connection download shows 8 live segments from `Progress.segmentRanges`; unknown length shows bytes only, no percentage; pause shows PAUSED with the durable offset (SC-3.3.1)

### Implementation for User Story 3.3.1

- [x] T026 [US-3.3.1] Implement the detail screen (segment map drawn only while visible, speed, ETA, host, expected hash, `actualHash`) in `feature-downloads/.../ui/DownloadDetailScreen.kt` per contracts §3.1
- [x] T027 [US-3.3.1] Implement the segment-map composable (8-segment bars + per-segment ranges, drawn only when the detail screen is visible) in `feature-downloads/.../ui/SegmentMap.kt` per FR-3.3-02 (never drawn for list rows)

### Tests for User Story 3.3.2 (notifications)

- [x] T028 [P] [US-3.3.2] Add tests in `app/src/test/java/com/dreamsofts/neodm/notifications/DownloadNotificationsTest.kt` covering: 1 combined + N per-download notifications on `neodm_downloads`; Pause/Cancel actions act through `DownloadCommands` within 100 ms; tap deep-links to the detail screen (SC-3.3.2)

### Implementation for User Story 3.3.2

- [x] T029 [US-3.3.2] Implement combined + per-download notifications with Pause/Cancel actions + deep links in `app/src/main/java/com/dreamsofts/neodm/notifications/DownloadNotifications.kt` per contracts §3.2/3.3 (no new channel)
- [x] T030 [US-3.3.2] Implement the "notifications off" banner (one light banner + settings link, shown when permission is denied) in `feature-downloads/.../ui/DownloadsListScreen.kt` per FR-3.3-08

### Tests for User Story 3.3.3 (permission + throttling)

- [x] T031 [P] [US-3.3.3] Add tests in `app/src/test/java/com/dreamsofts/neodm/notifications/DownloadNotificationsTest.kt` covering: `POST_NOTIFICATIONS` asked once in context at first download; deny still completes the download; progress updates obey the tier tick (SC-3.3.3)

### Implementation for User Story 3.3.3

- [x] T032 [US-3.3.3] Implement the in-context permission request at first download + the tier-ticked progress pipeline (LOW 1 Hz / MID 2 Hz / HIGH 2–4 Hz, conflated `StateFlow`) in `feature-downloads/.../ui/DownloadsListScreen.kt` + `core-runtime/.../runtime/DeviceProfile.kt` tick wiring per contracts §3.4/3.5

---

## 3.4 — Queue system

### Tests for User Story 3.4.1 (Main/Sync queues)

- [x] T033 [P] [US-3.4.1] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/QueueHarnessTest.kt` covering: Main drops finished items, Sync keeps them; 10 items at concurrency 4 never exceed 4 RUNNING (sampled); kill -9 mid-queue returns the identical queue from the DB (SC-3.4.1)

### Implementation for User Story 3.4.1

- [x] T034 [US-3.4.1] Implement queue promotion from the query (`status = QUEUED AND queueId = ? ORDER BY priority DESC, createdAt ASC`, single-transaction promotion enforcing `maxConcurrent`) in `core-engine/.../engine/QueuePromotion.kt` + the supervisor wiring in `core-engine/.../engine/EngineImpl.kt` per contracts §4.1/4.2
- [x] T035 [US-3.4.1] Implement the Queues screen (Main/Sync rows, concurrency display, per-queue Start/Stop) in `feature-downloads/.../ui/QueueScreen.kt` per FR-3.4-01/02

### Tests for User Story 3.4.2 (custom queues + order)

- [x] T036 [P] [US-3.4.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/QueueTest.kt` covering: custom queue create/rename/delete; list order respected at promotion; deleting a queue moves its items to Main without deleting downloads (SC-3.4.2)

### Implementation for User Story 3.4.2

- [x] T037 [US-3.4.2] Implement custom queue CRUD + reorder (drag/reorder + priority) + safe delete (items → Main in one transaction) in `feature-downloads/.../ui/QueueScreen.kt` + `core-data/.../data/QueueRepository.kt` per FR-3.4-04/05/06 and contracts §4.3

### Tests for User Story 3.4.3 (failed retry)

- [x] T038 [P] [US-3.4.3] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/QueueHarnessTest.kt` covering: a 404 item first in a 3-item queue lets the other two run first; the failed item retries after ≥30 s; after 3 retries it rests FAILED (SC-3.4.3)

### Implementation for User Story 3.4.3

- [x] T039 [US-3.4.3] Implement failed-item re-queue at queue end (`nextRetryAt` ≥ 30 s, at most 3 queue-level retries, then FAILED with reason) in `core-engine/.../engine/EngineImpl.kt` (queue-level retry path, the 2.4 rule) per FR-3.4-07/08 and contracts §4.4

---

## 3.5 — Scheduler

### Tests for User Story 3.5.1 (windows)

- [x] T040 [P] [US-3.5.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/SchedulerTest.kt` covering: window opens → chunk runs or honest "could not run" notice; window closes → checkpoint + pause, no mid-segment kill; window evaluation is pure (no engine call) (SC-3.5.1)

### Implementation for User Story 3.5.1

- [x] T041 [US-3.5.1] Implement the pure window evaluator (`nextWindowStart`, `isWindowOpen`) in `feature-downloads/.../SchedulerEngine.kt` + the scheduler screen (start/stop, once/daily, ticked days) in `feature-downloads/.../ui/SchedulerScreen.kt` per contracts §5.1/5.2
- [x] T042 [US-3.5.1] Wire window open/close to the ladder (`WorkChunkHost.scheduleChunk` / `ExactAlarmHost.setExact` / `cancelChunk`, window-close checkpoint + pause) in `app/src/main/java/com/dreamsofts/neodm/execution/SchedulerRunner.kt` per FR-3.5-02/03 and contracts §5.3 (scheduler never calls the engine directly)

### Tests for User Story 3.5.2 (data cap)

- [x] T043 [P] [US-3.5.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/SchedulerTest.kt` covering: cap 200 MB / 5 h pauses the second file at 200 MB total with `WAITING_LIMIT` shown; next period auto-resumes from the durable offset; accounting counts bytes actually written (SC-3.5.2)

### Implementation for User Story 3.5.2

- [x] T044 [US-3.5.2] Implement the data cap (per-queue N MB / H hours, default OFF, suggestion 200/5; `WAITING_LIMIT` entry/exit; period accounting in the checkpoint transaction) in `core-engine/.../engine/EngineImpl.kt` + `feature-downloads/.../ui/SchedulerScreen.kt` per FR-3.5-04/05/06 and contracts §5.4 (this wakes `WAITING_LIMIT` — spec 008 left it dormant)

### Tests for User Story 3.5.3 (exact alarm)

- [x] T045 [P] [US-3.5.3] Add tests in `app/src/test/java/com/dreamsofts/neodm/execution/SchedulerRunnerTest.kt` covering: grant denied → window still runs via chunks (or notifies); the schedule screen promises a window, never "02:00:00" (SC-3.5.3)

### Implementation for User Story 3.5.3

- [x] T046 [US-3.5.3] Implement the exact-alarm guide (in-app guide → system settings, grant check before any `setExact` attempt) in `app/src/main/java/com/dreamsofts/neodm/execution/ExactAlarmGuide.kt` (reuse the 2.8 guide) + the honest-precision copy on the scheduler screen per FR-3.5-07/08 and contracts §5.5

---

## 3.6 — Settings + per-download options

### Tests for User Story 3.6.1 (Settings screens)

- [x] T047 [P] [US-3.6.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/SettingsTest.kt` covering: 500 KiB/s global cap throttles a running download within 1 s; flipping Wi-Fi-only parks a mobile-data download in `WAITING_NETWORK`; every write survives a restart; Settings copy has no extra labels (SC-3.6.1)

### Implementation for User Story 3.6.1

- [x] T048 [US-3.6.1] Implement the Settings screens (speed cap, full-speed-when-away, proxy + `proxy_type` kind selector, Wi-Fi-only, metered, charging-only, many-connections — all writing through `EngineSettings` setters, engine reacts live) in `feature-downloads/.../ui/SettingsScreen.kt` per FR-3.6-01/02/03 and contracts §6.1
- [x] T049 [US-3.6.1] Apply the Settings copy rule (minimal professional English, no extra labels/comment lines) across every Settings screen in this phase + the `strings.xml` entries, verified by review in `specs/009-phase-3-ui/logs/settings-copy-review.md` per FR-3.6-04

### Tests for User Story 3.6.2 (credential store)

- [x] T050 [P] [US-3.6.2] Add tests in `core-data/src/test/java/com/dreamsofts/neodm/data/CredentialStoreTest.kt` covering: Keystore+Tink round-trip (store → resolve); no credential value in Room rows, logs, or diagnostics export (greps); lost key fails safe with `FTP_CREDENTIAL_UNAVAILABLE`, never a crash (SC-3.6.2)

### Implementation for User Story 3.6.2

- [x] T051 [US-3.6.2] Implement the production `KeystoreTinkCredentialStore` (Keystore AES/GCM key + Tink AEAD, encrypted blob in DataStore, alias as `CredentialRef`) in `core-data/.../data/KeystoreTinkCredentialStore.kt` + add Tink to the version catalog (license-checked, version pinned from Maven Central) per FR-3.6-05/06/07 and contracts §6.2/6.3; the in-memory provider stays test-only
- [x] T052 [US-3.6.2] Wire the production store into `DataModule` / `EngineModule` (FTP + proxy `resolve` paths) and prove an FTP download authenticates through it in `core-engine/src/test/java/com/dreamsofts/neodm/engine/FtpCredentialStoreTest.kt` per FR-3.6-06

### Tests for User Story 3.6.3 (per-download options)

- [x] T053 [P] [US-3.6.3] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PerDownloadOptionsTest.kt` covering: per-download cap 1 MiB/s under a 500 KiB/s global cap runs at 500 KiB/s; per-download proxy wins for that download; options persist after kill -9; malformed checksum rejected at add time (SC-3.6.3)

### Implementation for User Story 3.6.3

- [x] T054 [US-3.6.3] Implement per-download options at add time (folder, name, category, expected checksum validated 32/40/64 hex, Referer, User-Agent, Cookie as `CredentialRef`) in `feature-downloads/.../ui/AddDownloadSheet.kt` + `EnqueueRequest` wiring per FR-3.6-08/09/10 and contracts §6.4

---

## 3.7 — "Full speed when away"

### Tests for User Story 3.7.1 (away detection)

- [x] T055 [P] [US-3.7.1] Add tests in `app/src/test/java/com/dreamsofts/neodm/presence/AwayDetectionTest.kt` covering: screen OFF = away; 1 minute without interaction = away; 10 seconds off = not away; toggle OFF = cap never lifts; per-download cap still binds when away (SC-3.7.1)

### Implementation for User Story 3.7.1

- [x] T056 [US-3.7.1] Implement the interaction timer in `AppPresenceProvider` (`core-runtime/.../runtime/PresenceProvider.kt` + `app/.../presence/AppPresenceProvider.kt`) + the bypass wiring (global cap only, toggle-gated, presence-gated) in `core-network/.../network/SpeedLimiter.kt` per FR-3.7-01/02 and contracts §7
- [x] T057 [US-3.7.1] Implement the honest-adaptation copy ("Full speed when away — screen off or no interaction for 1 minute") on the Settings screen per FR-3.7-03

---

## 3.8 — Batch add + bulk actions + on-complete

### Tests for User Story 3.8.1 (batch add)

- [x] T058 [P] [US-3.8.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/BatchAddTest.kt` covering: 100 links → 100 probed (4 at a time), failures listed with reasons, none blocking the batch; the list stays responsive during probing (SC-3.8.1)

### Implementation for User Story 3.8.1

- [x] T059 [US-3.8.1] Implement the batch-add screen (link list paste/import, probe progress probed/total, per-link failure listing, queue-cap respected) in `feature-downloads/.../ui/BatchAddScreen.kt` per FR-3.8-01/02/03 and contracts §8.1

### Tests for User Story 3.8.2 (bulk + on-complete)

- [x] T060 [P] [US-3.8.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/BulkActionsTest.kt` covering: select 10 → Pause all pauses all 10 (DB confirms); Remove all with "keep files" leaves files; on-complete "open file" opens the finished file (SC-3.8.2)

### Implementation for User Story 3.8.2

- [x] T061 [US-3.8.2] Implement bulk actions (Start all / Pause all / Remove all, multi-select or whole branch, confirmation naming the count) + on-complete actions (notify, open file) in `feature-downloads/.../ui/DownloadsListScreen.kt` + `DownloadCommands` calls per FR-3.8-04/05/06 and contracts §8.4

### Tests for User Story 3.8.3 (command layer)

- [x] T062 [P] [US-3.8.3] Add the architecture test in `app/src/test/java/com/dreamsofts/neodm/ArchitectureTest.kt` covering: no UI file imports engine or Room write paths directly; no settings access exists in `:automation` (grep); unknown id no-ops (SC-3.8.3)

### Implementation for User Story 3.8.3

- [x] T063 [US-3.8.3] Migrate every UI write path built in 3.1–3.7 to `DownloadCommands` (audit + move; direct engine/Room writes removed) + record the audit in `specs/009-phase-3-ui/logs/commands-migration.md` per FR-3.8-07/08/09 and contracts §8.2/8.3

---

## 3.9 — Onboarding

### Tests for User Story 3.9.1 (onboarding flow)

- [x] T064 [P] [US-3.9.1] Add tests in `app/src/test/java/com/dreamsofts/neodm/onboarding/OnboardingTest.kt` covering: fresh install shows the flow once (≤4 steps); skipping still reaches Downloads; NIA stays OFF unless the user turns it on; no permission asked before its context (SC-3.9.1)

### Implementation for User Story 3.9.1

- [x] T065 [US-3.9.1] Implement the onboarding flow (copyright/user-responsibility note, notification-permission context, privacy-policy link, NIA offer default OFF, crash opt-in Play vitals only, analytics OFF) in `app/.../onboarding/OnboardingHost.kt` + `feature-downloads/.../ui/OnboardingScreen.kt` per FR-3.9-01/02/03 and contracts §9.1/9.2/9.3
- [x] T066 [US-3.9.1] Implement the first-run gate (show once, never repeat; skip path) in `app/src/main/java/com/dreamsofts/neodm/NeoDMApplication.kt` + `MainActivity.kt` per FR-3.9-01

### Tests for User Story 3.9.2 (battery guide)

- [x] T067 [P] [US-3.9.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/HelpScreenTest.kt` covering: Help page lists OEM steps for the test device; the system-settings row opens the battery-optimization screen; no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` request exists (grep) (SC-3.9.2)

### Implementation for User Story 3.9.2

- [x] T068 [US-3.9.2] Implement Settings → "Help: downloads stop" (OEM-wise battery guide, intent to the system screen, honest limits) in `feature-downloads/.../ui/HelpScreen.kt` per FR-3.9-04/05 and contracts §9.4

### Tests for User Story 3.9.3 (diagnostics surfacing)

- [x] T067a [P] [US-3.9.3] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/DiagnosticsTest.kt` covering: after a corrupt-DB rebuild the Diagnostics screen shows "Database rebuilt — N downloads restored" and the list is intact; no rebuild → "No rebuilds"; the diagnostics export contains no secret (grep) (SC-3.9.3)

### Implementation for User Story 3.9.3

- [x] T068a [US-3.9.3] Implement Settings → Diagnostics (latest rebuild state from the Doctor/HealLog, HealLog summary newest first, diagnostics export; the debug `SelfHealActivityScreen` is reused as the screen body, moved under Settings, and stays out of release bottom nav) in `feature-downloads/.../ui/DiagnosticsScreen.kt` per FR-3.9-06 and contracts §9.5 — this consumes the 2.12 handoff (spec 008 `logs/handoffs.md` §4)

---

## 3.10 — History, search, filters, storage manager

### Tests for User Story 3.10.1 (history search)

- [x] T069 [P] [US-3.10.1] Add tests in `core-data/src/test/java/com/dreamsofts/neodm/data/FtsSearchTest.kt` covering: 5,000 seeded rows, "report" returns in under 200 ms (harness-measured) and scrolls paged; tag filter returns exactly the tagged rows; index rebuild from truth matches (SC-3.10.1)

### Implementation for User Story 3.10.1

- [x] T070 [US-3.10.1] Implement the FTS index (`downloads_fts`, Room FTS4, same-transaction index writes + rebuild action) + `FtsDao` in `core-data/.../data/FtsDao.kt` per FR-3.10-02 and contracts §10.1/10.2
- [x] T071 [US-3.10.1] Implement the history screen (FTS search, filters by name/type/site/date/size/status, tags from `download_tags`, paged results) in `feature-downloads/.../ui/HistoryScreen.kt` per FR-3.10-01/03

### Tests for User Story 3.10.2 (storage manager)

- [x] T072 [P] [US-3.10.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/StorageManagerTest.kt` covering: 5 biggest files listed correctly; auto-delete (30 days, files-only) deletes only completed files older than 30 days and keeps rows; a running download is never listed as cleanable (SC-3.10.2)

### Implementation for User Story 3.10.2

- [x] T073 [US-3.10.2] Implement the storage manager (space analysis from MediaStore + Room, biggest/oldest/duplicates-by-name+size, opt-in auto-delete with files-only/files+records choice shown every run) in `feature-downloads/.../ui/StorageScreen.kt` per FR-3.10-04/05/06 and contracts §10.3/10.4

---

## 3.11 — Post-processing + preview

### Tests for User Story 3.11.1 (post-processing)

- [x] T074 [P] [US-3.11.1] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PostProcessTest.kt` covering: 500 MB zip extracts with progress to the target folder; corrupt zip errors clearly with the original intact; password zip without a password asks once then errors; `.rar` offers "open with" (SC-3.11.1)

### Implementation for User Story 3.11.1

- [x] T075 [US-3.11.1] Implement post-processing (checksum verify, extract, auto-move/rename rules as bounded background jobs with progress) in `feature-downloads/.../ui/PostProcessScreen.kt` + `feature-downloads/.../ArchiveExtractor.kt` per FR-3.11-01/02/03 and contracts §11.1/11.2/11.3 (ZIP stdlib, AES-ZIP zip4j, 7z Commons Compress — each license-checked at implement time; RAR not supported; path-traversal entries refused)
- [x] T076 [US-3.11.1] Add zip4j + Apache Commons Compress to the version catalog (license-checked, versions pinned from Maven Central) per FR-3.11-02

### Tests for User Story 3.11.2 (preview + sequential)

- [x] T077 [P] [US-3.11.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PreviewTest.kt` covering: finished MP4 previews with play/pause/seek; 50%-downloaded MP4 in sequential mode plays from the start while downloading; preview of VERIFYING/PUBLISHING is blocked; preview never reads a `.part` (SC-3.11.2)

### Implementation for User Story 3.11.2

- [x] T078 [US-3.11.2] Implement preview (Media3 image/audio/video, zip contents listing) in `feature-downloads/.../ui/PreviewScreen.kt` + add Media3 to the version catalog (license-checked, version pinned) per FR-3.11-04/06 and contracts §11.4
- [x] T079 [US-3.11.2] Implement sequential mode (per-download `sequential` flag; planner serves segments in order) in `core-engine/.../engine/SegmentPlanner.kt` + the opt-in toggle with the one-line speed-cost note per FR-3.11-05 and contracts §11.5 (research Decision 3.11-1)

---

## 3.12 — Quick-access surfaces

### Tests for User Story 3.12.1 (share-target + clipboard)

- [x] T080 [P] [US-3.12.1] Add tests in `app/src/test/java/com/dreamsofts/neodm/quickaccess/ClipboardPromptTest.kt` covering: copy URL → foreground → prompt offers exactly that URL; dismiss → no repeat for that URL; no clipboard read while backgrounded (grep) (SC-3.12.1)

### Implementation for User Story 3.12.1

- [x] T081 [US-3.12.1] Implement the share target ("Add to NeoDM", same probe-then-add flow as 3.1.1) + the foreground clipboard prompt (one line, dismiss never repeats for that URL) in `app/src/main/java/com/dreamsofts/neodm/quickaccess/ClipboardPrompt.kt` + manifest filters per FR-3.12-01/02/03 and contracts §12.1 (no background read anywhere)

### Tests for User Story 3.12.2 (tile + shortcuts + widget)

- [x] T082 [P] [US-3.12.2] Add tests in `app/src/test/java/com/dreamsofts/neodm/quickaccess/QuickAccessTest.kt` covering: tile tap pauses all running downloads and flips to "Resume all"; widget shows the active download's progress within 5 s of a state change with no timer wake (SC-3.12.2)

### Implementation for User Story 3.12.2

- [x] T083 [US-3.12.2] Implement the Quick Settings tile (`TileService`, pause/resume all through `DownloadCommands`, label reflects real state) in `app/src/main/java/com/dreamsofts/neodm/tile/DownloadTileService.kt` + manifest entry per FR-3.12-04 and contracts §12.2
- [x] T084 [US-3.12.2] Implement app shortcuts (Add download, Pause all — deep links into real flows) + the Glance widget (event-driven, coalesced ≤1 update/5 s, no periodic job) in `app/src/main/java/com/dreamsofts/neodm/widget/DownloadsWidget.kt` + add Glance to the version catalog (license-checked, version pinned) per FR-3.12-05/06 and contracts §12.3/12.4

---

## 3.13 — Personalization, accessibility, privacy

### Tests for User Story 3.13.1 (themes + i18n)

- [x] T085 [P] [US-3.13.1] Add tests in `app/src/test/java/com/dreamsofts/neodm/theme/ThemeTest.kt` covering: AMOLED shows pure-black background; Material You follows the wallpaper scheme; RTL locale mirrors list + bottom nav without clipped text; no hardcoded `left`/`right` layout remains (grep) (SC-3.13.1)

### Implementation for User Story 3.13.1

- [x] T086 [US-3.13.1] Implement themes (Light / Dark / AMOLED pure-black / Material You dynamic color, Settings choice, applies without restart) + the theme override call site in `app/.../ui/theme/Theme.kt` per FR-3.13-01/03 and contracts §13.1
- [x] T087 [US-3.13.1] Migrate all layouts to `start`/`end`, move all copy into `strings.xml`, wire per-app language (`localeConfig`) per FR-3.13-02 and contracts §13.2 (shipped copy stays professional English only — no Urdu/Arabic translations in this spec)

### Tests for User Story 3.13.2 (a11y + adaptive)

- [x] T088 [P] [US-3.13.2] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/AccessibilityTest.kt` covering: TalkBack completes add → download → complete with no unlabeled control; 840dp-wide window shows list+detail side by side; animator-off disables decorative motion (SC-3.13.2)

### Implementation for User Story 3.13.2

- [x] T089 [US-3.13.2] Add accessibility labels to every interactive element (content descriptions on icons, progress announced as text) across all Phase 3 screens per FR-3.13-04 and contracts §13.3 (labels are part of each component task, verified here)
- [x] T090 [US-3.13.2] Implement adaptive layouts via `WindowSizeClass` (list+detail side by side on large widths; phone layout unchanged) + respect animator-off / Lite-mode toggle per FR-3.13-05/06 and contracts §13.4

### Tests for User Story 3.13.3 (lock + privacy)

- [x] T091 [P] [US-3.13.3] Add tests in `app/src/test/java/com/dreamsofts/neodm/privacy/PrivacyTest.kt` covering: app-lock on → background + foreground asks for biometric; lock-screen toggle on → no filename on the lock screen; incognito download completes and appears nowhere in history or search (SC-3.13.3)

### Implementation for User Story 3.13.3

- [x] T092 [US-3.13.3] Implement biometric app-lock (opt-in, locks on background, device credential to unlock) + lock-screen privacy toggle (title "NeoDM download running", channel `VISIBILITY_PRIVATE`) in `app/src/main/java/com/dreamsofts/neodm/privacy/AppLock.kt` + add `androidx.biometric` to the version catalog (license-checked, version pinned) per FR-3.13-07/08 and contracts §13.5
- [x] T093 [US-3.13.3] Implement incognito exclusion (row `incognito` flag honoured by every history/recents/FTS query) in `core-data/.../data/DownloadRepository.kt` + `FtsDao.kt` per FR-3.13-09 and contracts §13.5

---

## 3.14 — Power features

### Tests for User Story 3.14.1 (priority + conflicts)

- [x] T094 [P] [US-3.14.1] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/PowerFeaturesTest.kt` covering: High-priority item jumps the queue; queue capped at 2 never runs 3; Skip with an existing file leaves FAILED/`FILE_EXISTS` and the file untouched (SC-3.14.1)

### Implementation for User Story 3.14.1

- [x] T095 [US-3.14.1] Implement per-download priority (queue order `priority DESC, createdAt ASC`, reorder at once), per-queue concurrency (1–8, enforced at promotion), and file-conflict policy (Rename default / Overwrite / Skip → FAILED/`FILE_EXISTS`) in `core-engine/.../engine/QueuePromotion.kt` + `feature-downloads/.../ui/PowerScreen.kt` per FR-3.14-01/02/03 and contracts §14.1

### Tests for User Story 3.14.2 (headers + credentials)

- [x] T096 [P] [US-3.14.2] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/PowerFeaturesTest.kt` covering: custom Referer sent on probe + every segment request (harness request-log proof); wrong site credential fails fast with the auth reason; `cookies.txt` with 1 bad line reports line 3 and imports 2 (SC-3.14.2)

### Implementation for User Story 3.14.2

- [x] T097 [US-3.14.2] Implement custom headers / Referer / User-Agent profiles (stored as a reference, sent on every request incl. retries) + per-site HTTP Basic/Digest credentials through the 3.6 store + `cookies.txt` (Netscape) import with per-line error reporting in `core-network/.../network/HeaderProfiles.kt` + `feature-downloads/.../ui/PowerScreen.kt` per FR-3.14-04/05/06 and contracts §14.2

### Tests for User Story 3.14.3 (pattern + mirrors)

- [x] T098 [P] [US-3.14.3] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PatternMirrorTest.kt` covering: `file[01-20].jpg` creates exactly 20 rows; a 150-URL pattern is rejected with the count; a 404 primary completes from its mirror with a matching hash (SC-3.14.3)

### Implementation for User Story 3.14.3

- [x] T099 [US-3.14.3] Implement the pattern expander (`[01-20]` ranges, zero-padded, 100 cap, reject-with-count past 100) in `feature-downloads/.../PatternExpander.kt` + batch-add wiring per FR-3.14-07 and contracts §14.3
- [x] T100 [US-3.14.3] Implement `MirrorProviderImpl` (`download_mirrors`, ordered; try next mirror on primary failure only when validators match; mismatch skipped with HealLog entry) in `feature-downloads/.../MirrorProviderImpl.kt` + the engine wiring in `core-engine/.../engine/EngineImpl.kt` per FR-3.14-08/09 and contracts §14.4 (this implements the 2.12 mirror hook)

### Tests for User Story 3.14.4 (site rules + conditions + VPN)

- [x] T101 [P] [US-3.14.4] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/PowerFeaturesTest.kt` covering: a Never site never auto-captures; charging-required parks with `CHARGING_REQUIRED` and resumes on plug-in; VPN-only with the VPN off parks everything with `VPN_REQUIRED` (SC-3.14.4)

### Implementation for User Story 3.14.4

- [x] T102 [US-3.14.4] Implement per-site rules (`site_rules`: capture mode, folder, UA profile, max connections, extra-headers reference — evaluated at add time, shown on the row) in `feature-downloads/.../ui/PowerScreen.kt` + `core-data/.../data/SiteRuleRepository.kt` per FR-3.14-10 and contracts §14.5
- [x] T103 [US-3.14.4] Implement "only when" conditions + VPN-only in the 2.11 policy engine (new `WAITING_NETWORK` reasons `CHARGING_REQUIRED` / `BATTERY_LOW` / `THERMAL_LIMIT` / `VPN_REQUIRED`; staggered-backoff resume) in `core-engine/.../engine/NetworkPolicy.kt` per FR-3.14-11/12 and contracts §14.5 (no second policy engine)

### Tests for User Story 3.14.5 (profiles + DoH + backup)

- [x] T104 [P] [US-3.14.5] Add tests in `feature-downloads/src/test/java/com/dreamsofts/neodm/downloads/PowerProfilesTest.kt` covering: night profile lifts the cap at midnight and restores it at 06:00; DoH on resolves through the chosen endpoint; a backup restored on a fresh install re-creates rows as QUEUED with no secret in the export (grep) (SC-3.14.5)

### Implementation for User Story 3.14.5

- [x] T105 [US-3.14.5] Implement bandwidth profiles (day/night, time-window settings change, current profile on the Downloads hero) + opt-in DoH (`DohResolver`, no hard-coded endpoint) in `core-network/.../network/DohResolver.kt` + `feature-downloads/.../ui/SettingsScreen.kt` per FR-3.14-13/14 and contracts §14.6
- [x] T106 [US-3.14.5] Implement settings + list backup/restore (JSON without secrets; restore re-enqueues as QUEUED, never auto-starts — T048; skipped rows reported with reasons) in `feature-downloads/.../BackupRestore.kt` per FR-3.14-15 and contracts §14.7

---

## Combined-gate readiness

- [x] T107 [P] Verify `quickstart.md` §2–§3 against SC-3.1.1–SC-3.14.5; fix any stale suite name, harness pointer, or grep (the gate runs from this file)
- [x] T108 [P] Write the test-file inventory (`logs/test-inventory.md`): every test file written in this spec with its micro-phase, SCs, and harness env (unit / Robolectric UI / fake / real harness)
- [x] T109 [P] Record the open on-device rows (`logs/open-on-device-rows.md`): overnight windows, TalkBack on a real device, QS tile + widget on a real device, 2.0 spike measurements (carried), 1 GiB benchmark (carried), reference-device calibration for SC-3.3.3 / SC-3.10.1 — each with the device/Android version it needs and why a phone is required
- [x] T110 [P] Record the cross-phase handoffs (`logs/handoffs.md`): Phase 4 browser (intake ramps + `LinkRefresher` host), Phase 5 extractor (no stream resolution in 3.11 preview), Phase 6 (NIA reads `nia_enabled`; 6.3 builds `hash_index`; 6.1 reads `host_history` only), Phase 7 (exposes `DownloadCommands` over MCP/remote, no rebuild), Phase 9 (torrent joins the same list/queues/scheduler — the arbiter handoff from spec 008 still stands)

---

## Dependencies & Execution Order

- Foundations (T004–T011) first: navigation, `DownloadCommands`, migration, settings keys, DI, benchmark re-point. No story work starts before T007's migration compiles (every story reads the v4 schema).
- 3.1 → 3.2 → 3.3 (intake → list → detail/notifications) → 3.4 (queues) → 3.5 (scheduler, needs queues) → 3.6 (settings + store) → 3.7 (away, needs the limiter + presence) → 3.8 (batch/bulk, needs `DownloadCommands` + queues) → 3.9 (onboarding) → 3.10 (history/storage, needs the v4 tables) → 3.11 (post-processing/preview, needs Media3 + the planner) → 3.12 (quick-access, needs `DownloadCommands`) → 3.13 (themes/a11y/privacy, touches every screen — last among the UI slices so it reviews finished screens) → 3.14 (power, consumes the store, the mirror hook, and the policy engine).
- T063 (migrate all UI writes to `DownloadCommands`) runs after 3.1–3.7 are built and before 3.9 starts, so later stories write through the layer from the beginning.
- The combined gate (T107–T110 readiness, then the gate itself) runs once, after all 108 build tasks.

## FR → task coverage

Every FR in spec.md maps to at least one implementation task (test tasks prove it; the gate executes it). Spot-checkable mapping (full mapping is the story grouping above):

| FR range | Covering tasks |
|---|---|
| FR-3.1-01–08 | T012–T018 |
| FR-3.2-01–07 | T019–T024 |
| FR-3.3-01–09 | T025–T032 |
| FR-3.4-01–08 | T033–T039 |
| FR-3.5-01–08 | T040–T046 |
| FR-3.6-01–10 | T047–T054 |
| FR-3.7-01–03 | T055–T057 |
| FR-3.8-01–09 | T006 (commands), T058–T063 |
| FR-3.9-01–06 | T064–T068, T067a, T068a |
| FR-3.10-01–06 | T069–T073 |
| FR-3.11-01–06 | T074–T079 |
| FR-3.12-01–06 | T080–T084 |
| FR-3.13-01–10 | T085–T093 |
| FR-3.14-01–15 | T094–T106 |

## SC → test-task coverage

| SC | Test task(s) |
|---|---|
| SC-3.1.1 / 3.1.2 / 3.1.3 | T012 / T015 / T017 |
| SC-3.2.1 / 3.2.2 | T019 / T022 |
| SC-3.3.1 / 3.3.2 / 3.3.3 | T025 / T028 / T031 |
| SC-3.4.1 / 3.4.2 / 3.4.3 | T033 / T036 / T038 |
| SC-3.5.1 / 3.5.2 / 3.5.3 | T040 / T043 / T045 |
| SC-3.6.1 / 3.6.2 / 3.6.3 | T047 / T050 / T053 |
| SC-3.7.1 | T055 |
| SC-3.8.1 / 3.8.2 / 3.8.3 | T058 / T060 / T062 |
| SC-3.9.1 / 3.9.2 / 3.9.3 | T064 / T067 / T067a |
| SC-3.10.1 / 3.10.2 | T069 / T072 |
| SC-3.11.1 / 3.11.2 | T074 / T077 |
| SC-3.12.1 / 3.12.2 | T080 / T082 |
| SC-3.13.1 / 3.13.2 / 3.13.3 | T085 / T088 / T091 |
| SC-3.14.1–3.14.5 | T094 / T096 / T098 / T101 / T104 |
