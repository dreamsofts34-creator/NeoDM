# Lane A implementation plan — Phase 3 Setup + Foundational + 3.1 + 3.2

- **Lane:** A (Setup + Foundational + stories 3.1 + 3.2) — tasks **T001–T024** (24 tasks)
- **Spec:** `specs/009-phase-3-ui/` (spec.md 38 stories / 111 FRs, tasks.md 112 tasks)
- **Date:** 2026-11-27 (Phase A prep; written read-only, no production/test code touched)
- **Status:** Phase A COMPLETE — waiting for parent GO before any Phase B implementation.
- **Rules for Phase B:** compile checks only per chunk (no test execution, no gates per chunk);
  testing happens ONCE after the full Phase 3+4 build (combined gate). Logs under
  `specs/009-phase-3-ui/logs/`, never `/tmp`. Regenerated schema JSON copied into the real tree
  immediately. Check off MY tasks (T001–T024) only after compile green. Do NOT edit
  spec/plan/research/contracts/proof/PHASES.md/MEMORY.md. No GitHub/CI. Do NOT touch other
  lanes' stories (lane B: 3.3 + 3.4; lane C: 3.5 onwards).

## 1. Verified code state (read-only, 2026-11-27)

All of the following was verified by reading the current tree — nothing below is assumed.

- **MainActivity** (`app/.../MainActivity.kt`, 189 lines): `NeoDMTheme` + `Scaffold`, `NavHost`
  with 3 STRING routes (`"download"`, `"health"`, `"selfheal"`), bottom nav with HARDCODED
  labels (`"Downloads"`, `"Health"`, `"Self heal"`), `icon = {}`, NO `launchSingleTop` /
  `popUpTo` / `restoreState`. Safe Mode banner + 60 s ticker. Debug screens only; no
  ViewModel in `:app`; no real Downloads screen yet. Manifest: one activity, DownloadService
  (dataSync), DownloadJobService, BootReceiver, ExactAlarmReceiver; `POST_NOTIFICATIONS`;
  NO `ACTION_SEND` / `ACTION_VIEW` filters, no TileService, no widget receiver.
- **`DownloadEngine`** (`core-engine/.../engine/DownloadEngine.kt`): `enqueue`, `pause`, `resume`,
  `cancel`, `setDownloadSpeedLimit`, `resumeIfSpaceAvailable`, `restartModule`, `observe(id)`,
  `observeAll()`. **NO standalone `probe()` method. NO `remove()` method. NO
  `startQueue`/`stopQueue`.** `EnqueueRequest`: url, fileNameOverride, expectedHash,
  requestedConnections, ftpCredentialRef, proxyHost/Port/CredentialRef, wifiOnly, allowMetered.
  **Missing from `EnqueueRequest`:** queueId, categoryId, destination, referrer, userAgent,
  cookieRef, startNow (see Q2/Q3).
- **`EngineImpl.enqueue`** (`EngineImpl.kt:1410`): inserts the row FIRST (QUEUED), then PROBING,
  then probes (`probeWithRetry` → private `probeFor`, which handles proxy config + FTP vs HTTP
  + `ProbeClient`/`FtpProbeClient`). On probe failure the row is left FAILED (or parked
  WAITING_NETWORK for captive portal, or REFRESHING_LINK for auth-expired). On success it calls
  `startWorker(id)` immediately. **This contradicts FR-3.1-02/03 ("probe before any row is
  created; no row on probe failure") and makes "Later" impossible without a change (see Q1/Q2).**
- **`ProbeResult`** (`core-network/.../network/ProbeClient.kt`): finalUrl, redirectTrail,
  totalBytes (null = unknown), rangeSupported (206 + valid Content-Range only), etag/etagWeak,
  lastModified, fileName (sanitized), mimeType, isTrap, failureReason, retryAfterMs. Has
  everything the probe card needs. `ProbeClient.probe(url)` never throws for HTTP outcomes.
- **`DownloadSummary`** (`DownloadEngine.kt:144`, built at `EngineImpl.kt:1674` from row fields
  only): id, fileName, status, downloadedBytes, totalBytes. **NO speed, NO categoryId, NO
  queueId** (see Q4).
- **`DownloadRepository`** (`core-data/.../data/DownloadRepository.kt`): observe(id), get(id),
  observeAll() (`createdAt DESC`), getByStatus, getByStatuses, insert, update, delete,
  setSpeedLimitBytesPerSec, segment ops. **NO branch queries, NO sort variants, NO search**
  (see T019/T020).
- **`DownloadEntity`** already has: queueId, categoryId, priority, destination, referrer,
  cookieRef, userAgent, mimeType, expectedHash, actualHash, speedLimitBytesPerSec, proxy*,
  wifiOnly, allowMetered. Row supports 3.1/3.2 needs; only the request + enqueue path lack them.
- **`NeoDMDatabase` v3** (`core-data/.../data/NeoDMDatabase.kt`): 4 entities (downloads,
  segments, heal_log, host_history), `exportSchema = true`, schemas `1/2/3.json` committed.
  `MIGRATION_2_3` pattern in `Migrations.kt`. **NO Category/Queue/SiteRule/Mirror/Tag/FTS
  entities exist yet** — T007 creates them.
- **`Publisher`** (`core-engine/.../engine/Publisher.kt:200`): hardcodes
  `RELATIVE_PATH = "Download/"`. Knows nothing about categories (see Q6).
- **`EngineSettings`** (`core-data/.../data/EngineSettings.kt`): established pattern — one
  `Flow` + one setter per DataStore key. Existing keys incl. `global_speed_limit_bps`,
  `full_speed_when_away`, `proxy_*`, `proxy_type`, `wifi_only_global`, `allow_metered_global`,
  `chargingOnlyDownloads`, `manyConnections`, `last_chunk_download_ids`.
- **`AutomationModule`** (`automation/.../AutomationModule.kt`): a PLAIN `object` placeholder,
  NOT a Hilt `@Module`. `:automation` build has NO hilt plugin, NO ksp(hilt-compiler) (see Q10).
  `DownloadsFeature` (`feature-downloads/.../DownloadsFeature.kt`): plain object placeholder.
- **`AppModule`** (`app/.../AppModule.kt`, 143 lines): Hilt module with `@Binds` + `@Provides`
  (ExecutionHost rung-1, UIDT, chunk host, boot handler, presence). This is where T010 binds
  DownloadCommands + ViewModel deps.
- **Versions catalog** (`gradle/libs.versions.toml`): navigation 2.9.0, lifecycle 2.10.0, hilt
  2.60.1, room 2.8.5, compose BOM 2026.04.01, junit 4.13.2, `compose-ui-test-junit4` present
  (currently only in `:app` androidTest). **NOT in the catalog:** robolectric, hilt-navigation-
  compose, lifecycle-viewmodel-compose, coil, media3, glance, tink, biometric, WindowSizeClass.
- **`feature-downloads/build.gradle.kts`:** plugins neodm.android.library + neodm.compose;
  deps `:core-engine`, `:core-data`, `:core-runtime`; test only junit. **NO `:automation`
  dependency, NO hilt plugin, NO robolectric, NO compose-ui-test.**
- **Macrobenchmark** (`macrobenchmark/.../DownloadBenchmark.kt`, `BaselineProfileGenerator.kt`):
  both drive the DEBUG screen via UiAutomator text anchors `"Download"` → `"File URL"` →
  `"Start"` → `"COMPLETED"` (see Q8).
- **Theme tokens** (`app/.../ui/theme/Color.kt`): Pri `#F2501B`, Ok `#1E8E5A`, OnAccent,
  Bg/Card/Ink/Mute/Line/PriTint/Tone/Tone2/Panel light + dark variants, Light/DarkColorScheme.
  `NeoDMTheme` exists. **No strings exist yet for Phase 3** (`strings.xml` has only app/service/
  resume strings) — all Phase 3 copy is new, professional English only.
- **Tests:** `feature-downloads/src/test/` has only `DownloadsFeatureTest.kt`. `app/src/test/`
  has ArchitectureTest, ModuleSetTest, HealthScreenTest, execution/* tests.
- **`DownloadValidation`** (`core-data/.../DownloadValidation.kt`): `algorithmFor` /
  `isValidExpectedHash` / `validate(entity)` / `validate(segment)`. **NO URL validator**
  (see Q3).

## 2. Implementation order (dependency order) + files per story

Work in this order. Within a story, tests are written as part of building (executed in the
combined gate, not per chunk). Compile check after each chunk via
`~/workspace/project-neo/sandbox/run-build.sh` (read `~/AGENTS.md` quoting trap first).

### Chunk 0 — Setup (T001–T003)

| Task | Files |
|---|---|
| T001 baseline (compile only, NO suite execution) | NEW `specs/009-phase-3-ui/logs/baseline.md`. Command: `refresh-truststore.sh`, then `run-build.sh :feature-downloads:compileDebugKotlin :app:compileDebugKotlin :automation:compileDebugKotlin :core-engine:compileDebugKotlin :core-data:compileDebugKotlin assembleDebug` |
| T002 UI-test path | NEW `specs/009-phase-3-ui/logs/dependency-check.md`. Pin **Robolectric 4.18.1** (latest stable, 2026-11-19, MIT — verified from Maven Central 2026-11-27; fallback 4.17 if 4.18.1 fails to resolve in the sandbox). Add catalog entries: `robolectric = "4.18.1"`, `androidx-hilt-navigation-compose = "1.3.0"` (verified present on Google Maven metadata, June 2026 audit; fallback 1.2.0), `lifecycle-viewmodel-compose` version.ref `lifecycle` (2.10.0). `compose-ui-test-junit4` already on classpath (verified in catalog + app androidTest). No instrumented `androidTest` added — no emulator in the sandbox. |
| T003 navigation + theme audit | NEW `specs/009-phase-3-ui/logs/navigation-audit.md`. Audit from §1 above: hardcoded labels in MainActivity, `left`/`right` layout usages, debug-only route references. 3.0/3.13 tasks work from this list. |

### Chunk 1 — Foundational (T004–T011)

Order matters: T006 (DownloadCommands) before T013/T014/T016/T020 (they call it); T007
(migration) before T009 (migration test) and before T013/T016/T020/T023 (they read
queues/categories); T004/T005 before T011 (benchmark re-point needs the real routes).

| Task | Files |
|---|---|
| T004 navigation | NEW `feature-downloads/.../downloads/navigation/DownloadsNav.kt` — sealed `NeoDMDestination` route set with typed args (Downloads list, detail(id), add, queues, scheduler, settings, history, storage, onboarding, help); `launchSingleTop` + `popUpTo` + `restoreState` on bottom-nav taps (research Decision 3.0-1). |
| T005 bottom nav | EDIT `app/.../MainActivity.kt` — rebuild as token nav (Browser / Downloads / Settings, raised 52dp middle button, `pri` underline on active) per design-tokens.md. Debug routes (`health`, `selfheal`) LEAVE the release nav (kept reachable in debug builds only). |
| T006 DownloadCommands | NEW `automation/.../automation/DownloadCommands.kt` — interface + implementation: `list/add/pause/resume/remove/startQueue/stopQueue` per contracts §8 (writes through engine + repositories; reads from repositories; NO settings access; `startQueue`/`stopQueue` have NO engine method — implement via queue promotion control, contracts §8.2). NEW `automation/.../automation/DownloadCommandsTest.kt` (no settings access; unknown id no-ops). Includes `probe(...)` per Q1. See Q5/Q10. |
| T007 migration v3→v4 | EDIT `core-data/.../data/Migrations.kt` (add `MIGRATION_3_4`), EDIT `NeoDMDatabase.kt` (version 3→4, add entities), NEW entity classes: `QueueEntity`, `CategoryEntity`, `SiteRuleEntity`, `DownloadMirrorEntity`, `DownloadTagEntity`, FTS entity (`downloads_fts`, FTS4, external content `downloads`). Tables/columns exactly per data-model.md §1.1–§1.2: `queues` (incl. schedule + cap columns), `categories` (extensions, targetFolder, isBuiltIn), `site_rules`, `download_mirrors`, `download_tags`, `downloads_fts`; `downloads` gains `incognito`, `sequential`, `requiresCharging`, `minBatteryPct`, `requiresVpn`, `conflictPolicy` (DEFAULT 'RENAME'). Seeds: Main + Synchronization queues; six categories (General `` → `Download`; Compressed `zip,rar,7z,tar,gz` → `Download/Compressed`; Documents `pdf,doc,docx,txt,epub` → `Download/Documents`; Music `mp3,flac,ogg,m4a` → `Music`; Programs `apk,exe,msi` → `Download/Programs`; Video `mp4,mkv,webm,mov` → `Movies`). `queueId` NULL → backfilled to Main. Regenerate schema JSON `4.json` + commit immediately (rsync `--delete` wipes it from the sandbox copy otherwise). |
| T008 EngineSettings keys | EDIT `core-data/.../data/EngineSettings.kt` — add keys per data-model.md §1.3 + tasks.md T008: `theme_mode`, `lite_mode`, `nia_enabled`, `analytics_opt_in`, `crash_reporting_opt_in`, `app_lock_enabled`, `hide_filenames_on_lockscreen`, `auto_delete_*`, `conflict_policy`, `bandwidth_profiles_*`, `night_*`, `doh_*` with stated defaults. NOTE: `download_folder` / `default_connections` / `default_category` / `default_queue` / `auto_resume_on_wifi` appear NOWHERE in spec 009 (verified by grep) — do NOT invent them. Defaults are: queue = Main (seeded), category = General (read-time fallback), connections = engine policy (8 / LOW 4). |
| T009 migration test + repos | EDIT `core-data/.../data/MigrationTest.kt` (v3→v4 preserves rows, seeds Main/Sync + six categories, backfills `queueId`, FTS table exists). NEW `core-data/.../data/QueueRepository.kt`, NEW `CategoryRepository.kt` (+ DAOs). FTS/tag/mirror DAOs arrive with their stories (3.10/3.11) — but their TABLES + entities must exist from T007 or Room schema validation fails. |
| T010 Hilt wiring | EDIT `app/.../AppModule.kt` (bind DownloadCommands + ViewModel deps). NEW feature-downloads DI module (e.g. `feature-downloads/.../downloads/di/DownloadsModule.kt`) — decide exact path at T010. EDIT `feature-downloads/build.gradle.kts` (add hilt plugin + ksp(hilt-compiler) + `:automation` dep + `lifecycle-viewmodel-compose` + test deps robolectric/compose-ui-test). EDIT `app/build.gradle.kts` (add `hilt-navigation-compose` for `hiltViewModel()` call sites). One ViewModel per screen, `StateFlow`, lifecycle-aware collection. |
| T011 benchmark re-point | EDIT `macrobenchmark/.../DownloadBenchmark.kt` + `BaselineProfileGenerator.kt` — drive the real add flow (typed add route + Start button) instead of the debug screen. See Q8 (text anchors must match the real UI strings exactly). |

### Chunk 2 — Story 3.1 add-download flows (T012–T018)

| Task | Files |
|---|---|
| T012 tests (US-3.1.1) | NEW `feature-downloads/.../downloads/AddDownloadTest.kt` — first URL extracted from shared text; shared text with no URL shows "no link found", creates no row; probe card shows name/size/Resumable; HTML-trap probe shows failure, creates no row (SC-3.1.1). Needs a `FakeDownloadCommands` in the test tree (UI tests cannot use core-engine test fakes — different module). |
| T013 share intent (US-3.1.1) | NEW `feature-downloads/.../downloads/ui/AddDownloadSheet.kt` (share-intent handling) + EDIT `app/.../AndroidManifest.xml` (`ACTION_SEND` text/plain + `*/*` filter). URL extraction per FR-3.1-01 (first http/https/ftp/ftps URL); probe-before-row per contracts §1.1 — depends on Q1 resolution. |
| T014 probe card (US-3.1.1) | EDIT `AddDownloadSheet.kt` — probe card (name, size / "unknown size", `Resumable`, category, queue, Start now / Later) per design-tokens.md (add sheet: grab handle, link field + Paste, probe card, orange Start button). Depends on Q1 + Q2. |
| T015 tests (US-3.1.2) | EDIT `AddDownloadTest.kt` — Paste reads clipboard in foreground; invalid URL rejected inline with no row; rename enqueues under the new name (SC-3.1.2). |
| T016 add sheet fields (US-3.1.2) | EDIT `AddDownloadSheet.kt` — link field + Paste button + file-info dialog (name editable/sanitized, size, category, queue, Start now / Later) per FR-3.1-04/05/06. Needs Q2/Q3 (EnqueueRequest extension). |
| T017 tests (US-3.1.3) | EDIT `AddDownloadTest.kt` — `.zip` VIEW offers NeoDM and adds via probe card; ordinary `https://` web navigation does NOT offer NeoDM (SC-3.1.3). |
| T018 VIEW filters (US-3.1.3) | EDIT `app/.../AndroidManifest.xml` — scoped `ACTION_VIEW` filters (downloadable MIME types + extensions only, never `text/html` navigation) per FR-3.1-07/08 + contracts §1.3. |

### Chunk 3 — Story 3.2 download list + categories (T019–T024)

| Task | Files |
|---|---|
| T019 tests (US-3.2.1) | NEW `feature-downloads/.../downloads/DownloadsListTest.kt` — branches All/Unfinished/Finished/Queues as Room queries; filter tabs All/Active/Done; sort name/size/date/status persisted per branch; row shows ext badge + 8-segment bar + mono downloaded/total + engine status; kill/reopen returns identical list (SC-3.2.1). "Kill/reopen returns identical list" is a Room-persistence assertion, not a live-process test. |
| T020 list screen (US-3.2.1) | NEW `feature-downloads/.../downloads/ui/DownloadsListScreen.kt` + NEW `DownloadsListViewModel.kt` — `LazyColumn`, stable keys + `contentType`, branches, filter tabs, sort, per contracts §2.1/2.2 + research Decision 3.2-1 (token row, no invented stage). Needs NEW Room queries (branch/sort) — add to `DownloadDao`/`DownloadRepository` (one-shot suspend queries; branch = status-set query, never an in-memory list, FR-3.2-01). Sort choice persists per branch (DataStore key — add to EngineSettings in this chunk, or a small `ListPreferences` in feature-downloads; decide at T020, record it). Depends on Q4 (row speed). |
| T021 hero panel (US-3.2.1) | NEW `feature-downloads/.../downloads/ui/DownloadsHeroPanel.kt` — dark hero panel, `DUAL CONNECTION` header, NeoNet diagram, big mono speed, per-network split, per design-tokens.md. Speed source: engine progress events (same source as Q4); per-network split reads the active networks — if the engine does not expose per-network bytes yet, the panel shows the aggregate speed + the NeoNet diagram without inventing a split (no fake data, ever). |
| T022 tests (US-3.2.2) | NEW `feature-downloads/.../downloads/CategoryTest.kt` — six built-ins by extension; custom category create/rename/delete; `.mp4` → Video folder, `.zip` → Compressed; deleted category falls back to General without moving files (SC-3.2.2). |
| T023 categories (US-3.2.2) | NEW `feature-downloads/.../downloads/CategoryResolver.kt` (extension/MIME → category, General fallback) + NEW `feature-downloads/.../downloads/ui/CategoriesScreen.kt` (custom create/rename/delete) per FR-3.2-05/06/07. Resolver is pure + JVM-testable; it reads the seeded/ custom categories via CategoryRepository. |
| T024 publish folders (US-3.2.2) | EDIT `core-engine/.../engine/Publisher.kt` + `DownloadEntity.destination` write path — row records the final folder; publish targets the category folder per FR-3.2-07. See Q6. |

## 3. Contract questions (decide in Phase B; owner-delegated — best option, recorded here)

**Q1 — Standalone probe (BLOCKS T013/T014/T016).** FR-3.1-02/03 + contracts §1.1 require
probe-before-row with NO row on probe failure. `enqueue` inserts the row first and leaves a
FAILED row on probe failure (`EngineImpl.kt:1446` + `:1488`). The private `probeFor` already
handles proxy + FTP/HTTP selection but takes a ROW for its proxy/credential config.
RECOMMENDATION: add `suspend fun probe(url, proxyOverride?, ftpCredentialRef?): ProbeResult`
to `DownloadEngine` (reusing `probeFor` with the request's proxy/credential instead of a row),
exposed to the UI as `DownloadCommands.probe(...)` — UI never touches the engine directly
(contracts §8.2). The probe card calls it; Start then calls `add` (which re-probes inside
enqueue as today — the double probe is the engine's existing behaviour and stays). Do NOT use
enqueue-then-delete: it contradicts "no row is created" and leaves FAILED rows behind.

**Q2 — Start now / Later (BLOCKS T014/T016).** `enqueue` calls `startWorker(id)` immediately
on a successful probe, so there is no "enqueue without starting" path. RECOMMENDATION: add
`startNow: Boolean = true` to `EnqueueRequest`; when false, enqueue stops after
`applyProbeAndPlan` (row rests QUEUED) and does NOT call `startWorker`. Default `true`
preserves all Phase 2 behaviour. COORDINATION with lane B (3.4, T034): the queue dispatcher
promotion is what later starts a QUEUED row — T013/T016 must be re-checked when T034 lands,
and if T034 replaces enqueue's immediate `startWorker` with promotion, the `startNow` flag
stays as the "Later" switch (false = never auto-promoted until the user starts it).

**Q3 — EnqueueRequest gaps (BLOCKS T016 + lane C T054).** Row already has queueId, categoryId,
destination, referrer, userAgent, cookieRef; `EnqueueRequest` does not. RECOMMENDATION: extend
`EnqueueRequest` with `queueId: Long?`, `categoryId: Long?`, `destination: String?`,
`referrer: String?`, `userAgent: String?`, `cookieRef: String?` (all nullable, default null)
and map them in `enqueue()`; validate in `DownloadValidation` (proxy both-or-neither rule
already lives there). URL validation for the add sheet (FR-3.1-05: no scheme / unsupported
scheme / blank rejected inline): add a pure `DownloadValidation.isValidUrl(url): String?`
(reason or null) in `:core-data` so the sheet and `DownloadCommands.add` share one rule —
currently NO URL validator exists anywhere. Schemes allowed: http/https/ftp/ftps (same set as
FR-3.1-01 extraction).

**Q4 — List-row speed + category/queue in summaries (BLOCKS T020/FR-3.2-04).**
`DownloadSummary` is built from row fields only (no speed). FR-3.2-04 requires the row to show
the engine-reported speed. RECOMMENDATION: extend `DownloadSummary` with
`bytesPerSecond: Long` (0 when idle) + `categoryId: Long?` + `queueId: Long?`, merged in
`EngineImpl.observeAll()` from the live `WorkerHandle`/last-Progress per id (engine already
emits `Progress.bytesPerSecond`). Do NOT have the ViewModel open one `observe(id)` flow per
visible row. If merging proves invasive, fallback is a single engine-side
`observeProgress(id)` per VISIBLE row only — record the choice in the chunk log.

**Q5 — `DownloadCommands.remove` (T006).** No engine `remove()` exists; `cancel()` only sets
CANCELLED. RECOMMENDATION: `remove(id)` = `engine.cancel(id)` + `repository.delete(id)` +
delete the `.part` file (+ published file only when the caller explicitly asks for file
deletion — default remove deletes the record and the part, not a published file; the
delete-completed-files rule belongs to 3.10, not 3.1/3.2). Unknown id no-ops (T006 test).

**Q6 — Category publish folders (T024).** `Publisher` hardcodes `Download/` and never sees the
category. RECOMMENDATION: at publish time resolve the row's `categoryId` → `CategoryEntity.
targetFolder` (via CategoryRepository, injected into the publish path) and use it as the
MediaStore `RELATIVE_PATH`; store the final folder on `DownloadEntity.destination` at publish
(the row "records the final folder", FR-3.2-07). `categoryId` NULL → General → `Download`.
Deleted category → General fallback (T022 pins this) without moving already-published files.
Category `targetFolder` values are trusted seed/custom data, never user-typed paths at publish
time — validate at category create/edit (no `..`, no absolute path).

**Q7 — Hilt deps for ViewModels (T010).** `hiltViewModel()` needs `androidx.hilt:
hilt-navigation-compose` 1.3.0 (see §2 Chunk 0); `:automation` and `:feature-downloads` need
the hilt plugin + ksp(hilt-compiler) to host `@Module` / `@HiltViewModel`. Verify resolution
in the sandbox at T010 compile; if 1.3.0 fails, fall back to 1.2.0 and record it.

**Q8 — Benchmark text anchors (T011).** `DownloadBenchmark`/`BaselineProfileGenerator` match
on UiAutomator text `"Download"` / `"File URL"` / `"Start"` / `"COMPLETED"`. The real add sheet
and list must use EXACTLY these strings for the benchmarked elements (Start button text
`"Start"`; list status text for a completed row must be `"COMPLETED"` where the benchmark
counts it — if the token row shows "Done" per FR-3.2-04, update the benchmark to count the
token text instead and record the change; do NOT put debug text in the real UI to satisfy the
benchmark).

**Q9 — T008 key list.** tasks.md T008 lists `theme_mode, lite_mode, nia_enabled,
analytics_opt_in, crash_reporting_opt_in, app_lock_enabled, hide_filenames_on_lockscreen,
auto_delete_*, conflict_policy, bandwidth_profiles_*, night_*, doh_*`. Implement data-model.md
§1.3's table as the authority; tasks.md's list is the checklist. Any key in §1.3 missing from
tasks.md (or vice versa) gets recorded in the T008 chunk log, not silently dropped.

**Q10 — `AutomationModule` is a plain object (T006/T010).** Convert it into a Hilt `@Module`
(or add a sibling `DownloadCommandsModule` in `:automation` and leave the placeholder object
untouched). Whichever is chosen, `ModuleSetTest`/`ArchitectureTest` expectations must be
re-checked at the combined gate (they enumerate modules/packages) — compile alone will not
catch a stale expectation.

**Q11 — v4 entities for later stories (T007).** `site_rules` (3.14), `download_mirrors` (3.14),
`download_tags` + `downloads_fts` (3.10) tables are created NOW in the v4 migration, but
their DAOs/repositories arrive with their stories. Their ENTITY classes must still be created
in T007 and listed in `NeoDMDatabase` v4, otherwise Room schema validation fails. No
destructive fallback, ever.

**Q12 — Shared-file collisions (lane discipline).** Shared files in this spec:
`MainActivity.kt` (3.0/3.3/3.12/3.13 wiring), `DownloadEntity.kt` + `Migrations.kt` (one
migration — sequential by design), `EngineSettings.kt` (3.6/3.9/3.10/3.13/3.14 keys),
`Theme.kt` (3.13), `DownloadCommands.kt` (3.8.3 foundation + 3.8 bulk use). Lane A owns
`MainActivity.kt` (T005), `Migrations.kt`/`DownloadEntity.kt` (T007 — `destination` write
path in T024), `EngineSettings.kt` (T008), `DownloadCommands.kt` (T006). Lanes B/C must NOT
edit these; if their story needs a change here, it goes through the parent, not a direct edit.

## 4. Phase B chunk order + compile commands

1. Chunk 0 (T001–T003) → 2. Chunk 1 (T004–T011, in the order listed) → 3. Chunk 2 (T012–T018)
   → 4. Chunk 3 (T019–T024). One compile check per chunk; check off that chunk's tasks only
   after its compile is green.
2. Compile command per chunk (from the project root, after `refresh-truststore.sh`):
   `run-build.sh :feature-downloads:compileDebugKotlin :app:compileDebugKotlin
   :automation:compileDebugKotlin :core-engine:compileDebugKotlin :core-data:compileDebugKotlin
   :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
   :automation:compileDebugUnitTestKotlin :core-engine:compileDebugUnitTestKotlin
   :core-data:compileDebugUnitTestKotlin assembleDebug`
   (test-source compile included — writing test files IS building; test EXECUTION stays in the
   combined gate.)
3. Logs: `specs/009-phase-3-ui/logs/lane-a-chunk<N>-compile.log` + a short
   `lane-a-chunk<N>.md` record (what changed, decisions taken, Q-resolutions, open items for
   the gate). Never `/tmp`.
4. Schema JSON: after T007, copy `core-data/schemas/.../4.json` into the real tree immediately
   (rsync `--delete` wipes it from the sandbox copy on the next run).
5. DO NOT run the Phase 2 gate's shared sandbox builds concurrently — if the gate's final
   re-run is still using `run-build.sh`, wait; concurrent builds on the shared
   `GRADLE_USER_HOME`/sandbox collide (daemon-stop kills the in-flight build).

## 5. Handoff to lanes B/C (contracts they build against)

- `DownloadCommands` (T006) is the ONLY write path the UI uses: `list/add/pause/resume/remove/
  startQueue/stopQueue` + `probe(...)` (Q1). Lanes B/C call it; they do not touch the engine
  or repositories directly for UI writes.
- Navigation: `NeoDMDestination` sealed routes (T004) — lanes B/C add their destinations
  (detail, queues, scheduler, settings, history, storage, onboarding, help) to the same sealed
  set; they do NOT invent a second nav graph.
- Room v4 (T007): `queues` + `categories` tables + seeds exist after Chunk 1; lanes B/C read
  them via `QueueRepository`/`CategoryRepository` (T009).
- List-row contract (T020): token row = ext badge + file name + 8-segment bar + mono
  downloaded/total + engine-reported status; NO invented stage, NO mock data, ever.
- Design tokens (`design-tokens.md`) are law: cream `#F5F1EA` / card `#FFFDF8` / ink
  `#15110F` / pri `#F2501B` / ok `#1E8E5A`; Geist + Geist Mono; 28dp cards, 31dp search pill,
  22dp tab cards, 8-segment progress, mono numbers, dark hero panel. Professional English
  only in-app. Library-first UI (compose-ui-libraries skill); Hallmark + UI/UX Pro Max are the
  pre-delivery gates, never the design authority.

## 6. Open items for the combined gate (not Phase B work)

- All T012/T015/T017/T019/T022 test files are WRITTEN in Phase B, EXECUTED in the combined
  gate (Robolectric 4.18.1 + compose-ui-test-junit4, JVM, no emulator).
- `ModuleSetTest` / `ArchitectureTest` expectations vs the new packages/modules (Q10).
- On-device rows: share-intent on a real device, ACTION_VIEW claiming behaviour, kill/reopen
  list identity on a real phone, 1 GiB list performance — owner tests on his device after the
  full plan (per standing rule; never send an APK before then).
- 2.4 T050–T055 + Phase 2 gate close is the parent's / verification agent's work, not Lane A.
