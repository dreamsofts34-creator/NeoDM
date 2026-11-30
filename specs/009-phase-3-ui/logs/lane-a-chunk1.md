# Lane A — Chunk 1 record (T001–T011: Setup + Foundational)

Date: 2026-11-27 (evening) → 2026-11-28 ~00:40 PKT. Lane A Phase B.
Spec: `specs/009-phase-3-ui/` (38 stories, 111 FRs, 112 tasks).
Rule: compile-check only, no test execution (the combined Phase 3+4
gate runs the suites once after the build).

## Status

- T001 baseline: NOT green-verified (see `baseline.md`) — two attempts
  killed by concurrent lane builds, not code errors. Standing in place:
  the Phase 2 gate's final verification (proof §12: 60/65, compiles
  green). Lesson recorded there: with five lanes sharing one sandbox,
  a baseline needs a quiet window that does not exist during parallel
  Phase B.
- T002 dependency-check: DONE (`dependency-check.md`) — Robolectric
  4.18.1, hilt-navigation-compose 1.3.0, lifecycle-viewmodel-compose
  2.10.0, ui-test-manifest BOM-managed.
- T003 navigation audit: DONE (`navigation-audit.md`).
- T007 entities + migration + database: DONE (this chunk) — see below.
- T008 EngineSettings 18 keys: DONE.
- T009 repositories + MigrationTest + fresh-create seeds: DONE.
- T006 DownloadCommands + engine Q1–Q4 + T024 publish folders: DONE.
- T004 DownloadsNav: DONE. T005 MainActivity token nav: DONE.
- T010 Hilt wiring + catalog + ModuleSetTest: DONE.
- T011 benchmark re-point: DONE.
- Chunk 1 compile: PENDING (sandbox shared with lanes B/C — see below).

## What changed (files)

### T007 finish (entities + migration, written before this record)
- `core-data/.../data/QueueEntity.kt` (+ QueueDao), `CategoryEntity.kt`
  (+ CategoryDao), `DownloadMirrorEntity.kt`, `DownloadTagEntity.kt`,
  `DownloadsFtsEntity.kt` (NEW).
- `DownloadEntity.kt`: 6 new columns (incognito, sequential,
  requiresCharging, minBatteryPct, requiresVpn, conflictPolicy).
- `Migrations.kt`: MIGRATION_3_4 extended (Phase 3 part after the
  Phases 4–5 part; no second migration, no v5); seeds Main +
  Synchronization + six categories; queueId backfill to Main by name.
- `NeoDMDatabase.kt`: 11 entities; added `queueDao()`,
  `categoryDao()`, `queueCapDao()` accessors. Version stays 4.
- FTS SQL still to verify against the generated `NeoDMDatabase_Impl`
  at the Chunk 1 compile; `4.json` to be copied into the real tree
  immediately after generation.

### T008 — EngineSettings 18 keys (data-model §1.3)
- `EngineSettings.kt`: interface + `DataStoreEngineSettings` impl +
  keys (themeMode, liteMode, niaEnabled, analyticsOptIn,
  crashReportingOptIn, appLockEnabled, hideFilenamesOnLockscreen,
  autoDeleteEnabled, autoDeleteDays=30, autoDeleteFilesOnly=true,
  conflictPolicy=RENAME, bandwidthProfilesEnabled,
  day/nightSpeedLimitBps, nightStartHour=0, nightEndHour=6,
  dohEnabled, dohEndpoint). Validation mirrors the existing style
  (themeMode allow-list, conflictPolicy allow-list, hours 0..23,
  days > 0, speed floors at MIN_SPEED_LIMIT_BPS, 0/ null = unlimited).
- `EngineTestFakes.kt` (`FakeEngineSettings`): the same 18 keys PLUS
  the 7 Phase 4 browser keys the interface already had but the fake
  did not — without them `:core-engine` test compilation was broken
  by the Phase 4 lane's interface additions. Both fixed here.
- NOT invented: `download_folder` / `default_connections` /
  `default_category` / `default_queue` / `auto_resume_on_wifi` appear
  nowhere in spec 009.

### T009 — repositories + migration test + fresh-create seeds
- NEW `QueueRepository.kt` (+ `RoomQueueRepository`): observe/get/
  insert/update/delete; delete moves downloads to Main in one
  transaction (`reassignDownloads`) and refuses built-ins with
  `IllegalStateException` (`check`, not `require`); `getMain()`;
  validation (name non-blank, maxConcurrent 1..128).
- NEW `CategoryRepository.kt` (+ `RoomCategoryRepository`): same
  shape; delete leaves rows untouched (General fallback at read
  time); targetFolder validation (relative, no leading `/`, no `..`,
  no empty segments; NOT restricted to `Download/` — Music/Movies
  are legitimate top-level targets).
- `QueueEntity` / `CategoryEntity`: `MAIN_NAME` /
  `SYNCHRONIZATION_NAME` / `GENERAL_NAME` companion constants.
- `DataModule.kt`: `@Provides` for queueDao, categoryDao,
  QueueRepository, CategoryRepository.
- **Fresh-create seeds (real gap found in T009):** the migration
  seeds queues/categories, but a fresh install never runs it — its
  tables would be EMPTY (no Main, no built-ins). Fixed by extracting
  the seed INSERTs into shared `seedPhase3ReferenceData(db)` in
  `Migrations.kt` (used by the migration AND by a new
  `phase3SeedCallback` `onCreate` in `DataModule`). One function, so
  the two paths can never drift.
- `MigrationTest.kt`: NEW test `v3 database opens as v4 with Phase 3
  seeds, backfill and new columns` — two legs (migrated v3 + fresh
  v4): seeds (2 queues, 6 categories with extensions/folders),
  queueId backfill to Main, six new columns at defaults, FTS table +
  3 triggers + mirrors/tags tables exist and accept rows, queue
  delete moves the row to Main and refuses Main. Helper `countSql`.

### T006 — DownloadCommands + engine Q1–Q4 (+ T024)
- NEW `automation/.../DownloadCommands.kt`: interface + 
  `DefaultDownloadCommands` (engine + repository + optional
  published-file deleter). `list()` = engine summaries;
  `probe/add/pause/resume/remove/startQueue/stopQueue` per contracts
  §8. `remove` pauses first, cancels, deletes the row; files only on
  `deleteFiles = true` (default keeps files); unknown id no-ops.
  `startQueue` resumes the promotion snapshot's QUEUED rows in order;
  `stopQueue` pauses RUNNING / RETRY_WAIT / WAITING_NETWORK rows of
  that queue. No settings access anywhere in `:automation`.
- NEW `automation/.../DownloadCommandsTest.kt`: 8 tests (fake engine
  + fake repository) — probe creates no row, add, remove unknown
  no-op, remove keeps/deletes files, startQueue order, stopQueue
  scope, list returns summaries.
- `automation/build.gradle.kts`: + coroutines-test (runTest).
- `DownloadEngine.kt`: `probe(url, proxyOverride?, ftpCredentialRef?)`
  + `ProxyOverride` data class; `EnqueueRequest` + queueId,
  categoryId, destination, startNow (default true); `DownloadSummary`
  + bytesPerSecond (0), categoryId, queueId.
- `DownloadStateMachine.kt`: **QUEUED → PAUSED added** (the
  "Start later" hold) + header comment. `DownloadStateMachineTest.kt`
  updated (pinned table + new hold test).
- `DownloadValidation.kt` (`:core-data`): NEW `isValidUrl(url):
  String?` (null = valid; else the reason) — schemes http/https/ftp/
  ftps, `java.net.URI` parsing (URL rejects ftps).
- `EngineImpl.kt`:
  - Q1: `probeFor`/`probeWithRetry` now take a resolved
    `ProxyConfig?` instead of a row; `proxyConfigFor` split into a
    row wrapper + a row-less core (override or global settings);
    new public `probe()` (no row, no Room, no worker; malformed URL
    throws, probe failure returns a reason, never null).
  - Q2: `startNow = false` rests PAUSED after the probe (QUEUED →
    PAUSED hold, no QUEUED event emitted); a "Later" add behind a
    captive portal rests PAUSED instead of parking (a parked row
    would auto-resume when the portal clears).
  - Q3: enqueue maps queueId/categoryId/destination from the request.
  - Q4: `WorkerHandle.lastBytesPerSecond` (volatile), written only
    in `emit()` (the single choke point) on Progress events;
    `observeAll()` merges it + categoryId + queueId.
  - `resume()`: a QUEUED row now routes through `promoteQueue`
    (cap-enforced) instead of a direct `startWorker` — a direct
    start would bypass the queue cap. Held rows (PAUSED / RETRY_WAIT
    / WAITING_*) keep the direct start. Safe: every worker end
    promotes the next queued item, so cap-held rows still start when
    a slot frees (this also makes ChunkRunner's 2.8 resume
    cap-respecting, which is the spec's intent).
  - T024: constructor gains optional `categoryRepository`
    (null = `Download/` as before); `resolvePublishFolder(row)` —
    explicit destination wins, else the category's folder, else
    `Download/` (never throws); `publishStep` passes it to
    `publish()` and records it on the row (`destination`).
- `Publisher.kt`: `publish()` + `resolveCollision()` gain
  `relativePath: String = "Download/"`; MediaStore writes
  `RELATIVE_PATH = folder` (normalized: no leading slash, one
  trailing slash) and checks collisions inside that folder;
  `normalizeRelativePath()` shared helper.
- `EngineTestFakes.kt` (`FakePublisher`): same params; the fake's
  root IS `Download/`, so the default stays flat (every pre-3.2
  assertion reading `File(publishedDir, name)` keeps passing) and
  only the part below `Download/` nests (`Documents`/`Music`/
  `Movies` subfolders).
- `DownloadRepository.kt` + `DownloadDao.kt` + `InMemoryRepository`:
  NEW `getByQueueAndStatuses(queueId, statuses)` (null queueId =
  Main; two DAO queries following the lane-B null convention).

### T004 — DownloadsNav
- NEW `feature-downloads/.../downloads/navigation/DownloadsNav.kt`:
  sealed `NeoDMDestination` (Downloads, Add, Detail(id: Long),
  Queues, Scheduler, Settings, History, Storage, Onboarding, Help,
  Browser) + `bottomTabs` + `navigateToBottomTab`
  (launchSingleTop + popUpTo + restoreState) +
  `downloadDetailDestination` (typed Long arg). Debug routes are
  deliberately NOT here.

### T005 — MainActivity token nav (full rewrite)
- 3-item token nav (Browser / Downloads / Settings): middle item a
  raised 52dp ink button (orange when active), side items icon +
  label with a `pri` underline when active. Custom Row, not
  NavigationBar (Material cannot express the raised middle button).
- Start destination Downloads. Settings tab hosts the real
  `SettingsScreen` (lane C, 3.6). Browser tab: flag on → Open-browser
  button (Phase 4.6 lands the real UI); flag off → "The browser
  arrives in Phase 4." (the tab never disappears, so the 3-item nav
  stays stable).
- Downloads tab: temporary placeholder (real list lands in Chunk 3,
  T020 — the placeholder says so, it is never a debug screen).
- Debug routes (`download`/`health`/`selfheal`) leave the release
  nav: `BuildConfig.DEBUG`-gated NavHost entries + a debug-only row
  above the bottom bar. `buildConfig = true` verified in
  `neodm.android.application.gradle.kts:52`.
- Icons: `material-icons-core` (BOM-managed) added to the catalog +
  `:app` deps (Language / Download / Settings) — library-first, no
  invented icons.

### T010 — Hilt wiring
- Catalog: robolectric 4.18.1, hilt-navigation-compose 1.3.0 (own
  version pin — independent of Dagger Hilt 2.60.1),
  lifecycle-viewmodel-compose 2.10.0 (`version.ref = lifecycle`),
  ui-test-manifest (BOM-managed, no version).
- `automation/build.gradle.kts`: hilt plugin + ksp + hilt-android.
- `feature-downloads/build.gradle.kts`: hilt plugin + ksp +
  hilt-android + `:automation` dep + lifecycle-viewmodel-compose +
  datastore-preferences (ListPreferences) + test deps (robolectric,
  compose-ui-test-junit4, ui-test-manifest, coroutines-test).
- `app/build.gradle.kts`: hilt-navigation-compose.
- NEW `automation/.../DownloadCommandsModule.kt`: Hilt module
  providing `DownloadCommands` (engine + repository + a
  ContentResolver deleter on IO). `AutomationModule` stays a plain
  object (MODULE_NAME + its test untouched) — the binding lives in
  the sibling module, not by converting it. AppModule untouched for
  this (the binding is owned by `:automation`).
- NEW `feature-downloads/.../downloads/di/ListPreferences.kt`:
  `ListBranch` (ALL/UNFINISHED/FINISHED/QUEUES), `ListSort`
  (NAME/SIZE/DATE/STATUS), `ListFilter` (ALL/ACTIVE/DONE), and
  `ListPreferences` (per-branch sort/filter in a `neodm_list_prefs`
  DataStore; defaults DATE newest-first / ALL; unknown stored values
  fall back, never crash). UI preference, NOT an engine setting.
- NEW `feature-downloads/.../downloads/di/DownloadsModule.kt`:
  provides ListPreferences.
- `ArchitectureTest.kt` (Q10, owner-delegated): `..automation..`
  removed from `featurePackages` — it is the shared command layer,
  not a feature (features depend on it per contracts §8.2). New rule
  `automationMayNotDependOnFeatures`; `coreMayNotDependOnFeaturesOrApp`
  still forbids core → automation explicitly; the engine → automation
  ban stays in its own rule (FR-046). The SC-3.8.3 comment updated:
  the unknown-id leg lives in DownloadCommandsTest now.
- `ModuleSetTest.kt`: expectedPackages + 5 — `.downloads.navigation`
  (mine), `.downloads.ui` + `.notifications` + `.onboarding` (lane C,
  were already on disk and failing the test), `.downloads.di`
  (mine). `.benchmark` deliberately excluded (separate test module,
  never on `:app`'s classpath).

### T011 — benchmark re-point
- `DownloadBenchmark.kt`: real add flow — Downloads tab (By.desc,
  the raised button has no text) → "Add download" FAB (By.desc) →
  "File URL" field → Start (poll `isEnabled`, 30 s bound; the sheet
  auto-probes on URL entry) → wait for "Done" rows, threshold
  `count + 1` (the "Done" filter tab carries the same label).
- `BaselineProfileGenerator.kt`: same re-point (drives to the File
  URL field; no download started).

## Decisions (owner-delegated, for the gate / next lanes)

1. FTS `host` column DROPPED (spec 009 data-model §1.1 lists it):
   `host` is not a `downloads` column and Room's external-content
   FTS only indexes content-entity columns. Host search still
   matches through the URL. Recorded in the `DownloadsFtsEntity`
   KDoc.
2. "Later" rests PAUSED, not QUEUED (supersedes the plan's Q2
   recommendation): `enqueue` now ends in `promoteQueue`, so a
   QUEUED "Later" row would be auto-promoted — contradicting the
   plan's own "never auto-promoted until the user starts it".
   PAUSED is the only state promotion never reads. Implemented via
   the new QUEUED → PAUSED table row.
3. `site_rules.folder` vs `folderRef` NOT renamed: the Phases 4–5
   lane's entity + migration agree on `folderRef`; lane C's T102
   reads it. Recorded in the Migrations.kt header KDoc.
4. `queueMaxConcurrent` provider LEFT NULL (handoff to lane B):
   the sync lambda cannot do a suspend Room read; wiring needs a
   cached/sync read or a signature change. Default 4 is correct for
   Main/Sync. Custom queue caps (lane B T035/T037 UI) are not
   enforced until someone wires it.
5. No unspecified indices added (e.g. no `downloads.queueId`
   index) — spec is the authority.
6. Migration-test column assertions are name-based, not order-based
   (fresh-create order ≠ migrated order; Room compares by name).
7. `destination` semantics (T024 vs lane C): the row's `destination`
   is the publish FOLDER (explicit at add, else the category folder,
   recorded at publish). Lane C's `BulkActions.fileToOpen` prefers
   `publishedUri` and only falls back to `destination` — for a
   COMPLETED row the fallback never fires, so no behaviour change.
   The real open target is `publishedUri`, not `destination`. (Also:
   FR-3.1-06 offers no destination picker in the add sheet — the
   `EnqueueRequest.destination` field is forward-looking; the sheet
   never passes it in 3.1.)
8. `stopQueue` is a momentary pause, not a latched stop: a later
   enqueue/completion may promote a QUEUED row again. A persistent
   stopped flag is a spec gap for lane B (3.4) to consider.
9. `pause()` cannot pause PROBING / REFRESHING_LINK /
   WAITING_LIMIT rows (no worker handle / status guard) — stopQueue
   leaves those; recorded, not worked around.
10. The benchmark assumes the Chunk 2 add sheet auto-probes on URL
    entry (Start enables without an extra tap). If T016 adds a
    manual probe step, the benchmark needs a probe-tap step too.
11. `DownloadsListViewModel` (T020, Chunk 3) must merge the
    repository's branch/sort rows with the commands' live summaries
    for the per-row rate — no per-row `observe(id)` flow (Q4).

## Open items for the combined gate

- Chunk 1 compile (below) + FTS SQL verification against the
  generated `NeoDMDatabase_Impl` + `4.json` into the real tree.
- ArchitectureTest `featuresMayNotDependOnOtherFeatures` now allows
  downloads → automation by design (Q10 above) — the gate should
  confirm the new `automationMayNotDependOnFeatures` rule holds.
- ModuleSetTest was already failing on disk before this chunk
  (lane C's `.ui` / `.notifications` / `.onboarding` packages were
  not in `expectedPackages`); this chunk adds all five missing ones.
- `queueMaxConcurrent` unwired (decision 4); `destination` folder
  semantics vs lane C's `fileToOpen` (decision 7); stopQueue
  latching (decision 8); PROBING pause edge (decision 9).

## Compile log

- Sandbox queue: a 20-minute watcher loop (20:14–20:34 UTC) found NO free
  window — five lanes queue back-to-back on the one shared sandbox.
- Host-build attempt (deviation, 20:35–20:45 UTC): a host build with a
  copied warm cache (~/.gradle-lane-a: modules-2 645 MB + Gradle 9.9.2
  dists) was tried to break the queue deadlock. It OOM-killed at
  20:45:18 UTC ("Gradle build daemon disappeared unexpectedly") —
  three concurrent Gradle builds (sandbox + Phase 4 lane's own host
  build `gradle-home-4b` + mine) exceeded the ~6 GB cell with -Xmx4g
  daemons + Kotlin daemons. LESSON: a host build is only safe in a
  quiet window; while other lanes build, the serialized sandbox is
  the only memory-safe route. The lane-a home is kept (warm cache) but
  no host build is run while other builds are live.
  Launcher: `specs/009-phase-3-ui/logs/lane-a-host-build.py`.
- Revised plan (slot scarcity + 5am deadline): write Chunk 2 while
  waiting, then ONE sandbox compile covering Chunk 1+2 (merging the
  plan's per-chunk compiles — the safety property is preserved: no
  task is checked off before a green compile covers it). A
  marker-gated watcher (fires only when the sandbox is free AND
  `specs/009-phase-3-ui/logs/lane-a-ready-to-compile` exists) guards
  the slot so a compile never runs against a half-written chunk.
  Chunk 3 is written while that compile runs (the sandbox rsync
  snapshots at start, so later writes cannot affect it).
- The compile itself runs with `-Dorg.gradle.jvmargs=-Xmx2g` as the
  first run-build.sh argument (lane C's trick, observed live
  21:16 UTC: their daemon runs -Xmx2g and survives while the
  -Xmx4g default OOMs). The flag overrides the gradle.properties
  jvmargs line for the daemon. Chunk 3's code is included in the
  same compile (all three chunks written by the time the watcher
  fired the second time).

## Final compile state (23:10 UTC / 04:10 PKT — NOT GREEN)

Three OOM kills, zero `e:` (compile-error) lines in any run. The
cell (~6 GB usable, 5 lanes building) cannot hold another Gradle
build; memory oscillated 236 MB–5.4 GB available all evening, and
every run died when another lane spiked mid-build.

- Run 1 (isolated, 22:10–22:26 UTC, full 10-task command): died in
  `:feature-downloads:compileDebugKotlin`. Proved: `:core-runtime`,
  `:core-data`, `:core-network`, `:core-engine` main compiles
  (build-cache hits — content-addressed, so the inputs compiled
  successfully somewhere; live-compile caveat in the gate note
  below), `:automation` main compiled live with ONE warning
  (unused expression in `DownloadCommandsModule.kt:42`, fixed after
  the run — the fix itself is uncompiled).
- Run 2 (isolated retry, 22:27–22:39 UTC, same command): died in
  `:automation:compileDebugKotlin` (recompiling the warning fix).
  Upstream modules UP-TO-DATE. No `e:` lines.
- Run 3 (isolated single-module `:automation`, 22:40–22:55 UTC):
  died in configuration (after `:build-logic:jar`), before any
  `:automation` task ran. Configuration alone takes ~10 min under
  load, so splitting by module does not help.
- Host-build attempt (20:35–20:45 UTC): OOM-killed in
  configuration too (launcher `lane-a-host-build.py`, warm cache
  `~/.gradle-lane-a` — kept, not used since).
- NEVER compiled (live or cached): `:feature-downloads` main,
  `:app` main, ALL test compiles (`:core-data` / `:core-engine` /
  `:automation` / `:feature-downloads` / `:app` test sources).
- `4.json` generated NOWHERE (real tree, shared copy, lane-a copy
  all stop at `3.json`): the Room schema export is a compile side
  effect the build cache does not restore, and no `:core-data`
  compile has executed since the v4 migration landed. Generating
  it needs a live `:core-data:compileDebugKotlin --rerun-tasks`
  run, then an immediate copy into the real tree.
- NO tasks are checked off in `tasks.md` (the rule: check off only
  after compile green — there is no green compile).
- A static review pass (22:56–23:00 UTC) found no compile errors:
  every import in the new/edited files resolves (verified
  `hilt-navigation-compose` leaks `lifecycle-viewmodel` to `:app`,
  so `getStateFlow` resolves; `DownloadSummary`/`EnqueueRequest`
  parameter orders match the tests' constructions;
  `BranchQueryBuilder`/`DownloadSort` imports added to all three
  test fakes; `getPromotionSnapshot` present in the detail test's
  object; `countSql` defined in `MigrationTest`). The review is not
  a substitute for the compile — the combined gate must run it.
- Isolated build assets (for the gate / a retry after the cell
  quiets): script `sandbox/run-build-lane-a.sh` (own copy
  `sandbox-test-lane-a` + own home `gradle-home-lane-a`, 5.5 GB
  warm, caps 2g daemon + 1g Kotlin + `--max-workers=1`);
  logs `logs/lane-a-isolated-compile.log` (run 1),
  `logs/lane-a-isolated-compile2.log` (run 2),
  `logs/lane-a-isolated-automation.log` (run 3);
  host-build launcher `logs/lane-a-host-build.py` (do not use while
  other lanes build). Retry command (same 10 tasks, incremental —
  it resumes from the banked UP-TO-DATE/FROM-CACHE state):
  `./run-build-lane-a.sh :feature-downloads:compileDebugKotlin
  :app:compileDebugKotlin :automation:compileDebugKotlin
  :core-engine:compileDebugKotlin :core-data:compileDebugKotlin
  :feature-downloads:compileDebugUnitTestKotlin
  :app:compileDebugUnitTestKotlin
  :automation:compileDebugUnitTestKotlin
  :core-engine:compileDebugUnitTestKotlin
  :core-data:compileDebugUnitTestKotlin`
  then `:core-data:compileDebugKotlin --rerun-tasks` for `4.json`.
  Launch only into a quiet window (available ≥ 3.5 GB, few live
  daemons) — the 4B lane's mitigation, confirmed here three times.
  The ready marker `logs/lane-a-ready-to-compile` was removed when
  this lane stopped waiting (the shared-sandbox watchers are all
  dead).
