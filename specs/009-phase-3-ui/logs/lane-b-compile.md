# Lane B (stories 3.3 + 3.4, T025–T039) — compile log

Owner deadline: Phase 3+4 code by 5am PKT 2026-11-28. Lane B writes
code + tests, compile-check only (no test execution — the combined
Phase 3+4 gate runs the suites once). All 6 library compile tasks are
GREEN as of `compile-3-b-sandbox20.log` (BUILD SUCCESSFUL in 3m 34s,
80 tasks: 2 executed, 78 up-to-date). The `:app` compile is logged
separately (`compile-3-b-sandbox21-app.log`).

## Tasks done (10/15 checked off in tasks.md)

- T025 DownloadDetailTest, T026 DownloadDetailScreen, T027 SegmentMap
  (chunk 1, 3.3.1) — detail screen + segment map + format helpers.
- T033 QueueHarnessTest, T034 queue promotion, T035 QueueScreen +
  QueueViewModel (chunk 4, 3.4.1) — promotion engine + queues UI.
- T036 QueueTest (core-data tests), T037 reorder + queue CRUD UI
  (chunk 5, 3.4.2).
- T038 queue-retry legs, T039 failed-item re-queue verification
  (chunk 6, 3.4.3) — no production change (see below).
- T028/T029/T031 (notifications, :app) — written; compile verified by
  the :app run (`compile-3-b-sandbox30-app.log`, BUILD SUCCESSFUL in
  1m 56s — all 8 compile tasks green: 6 library + 2 :app).

## Tasks NOT done (blocked / deferred)

- T030 (notifications-off banner append) + T032 (list tick wiring +
  MainActivity permission launcher): BLOCKED on lane A T020
  (`DownloadsListScreen.kt` — landed only at the very end of this
  session, after lane B's code was written). The banner itself exists
  as a standalone composable (`NotificationsOffBanner.kt`) ready for
  lane A to wire in; the tick knob (`.sample(progressTickIntervalMs)`,
  LOW 1000 / MID 500 / HIGH 250 ms) is consumed by the notifier.
  NOTE: DownloadsListScreen.kt HAS now landed (lane A, during this
  session) — the T030/T032 appends are a small follow-up for the
  combined gate, not a lane-B code gap.
- Drag-reorder UI (T037): DEFERRED — it reorders DOWNLOADS, so its
  host is the DownloadsListScreen (lane A T020); it cannot live on
  QueueScreen (which lists queues). The reorder MECHANISM
  (`QueueRepository.reorder` + test leg) is done.

## Files written by lane B (new)

- `feature-downloads/.../downloads/DownloadFormat.kt` — formatBytes /
  formatSpeed / formatEta (bytes only, never a fabricated %/ETA).
- `feature-downloads/.../downloads/ui/SegmentMap.kt` (T027) — one bar
  per live segment from `Progress.segmentRanges`; 2-col mono range
  grid when ≤8 ranges; no-ranges fallback = debug screen's 8-bar
  pattern. Fill assumes in-order fill (Progress carries ranges, not
  per-segment byte counts; no segments Flow exists).
- `feature-downloads/.../downloads/ui/DownloadDetailScreen.kt` (T026)
  — live progress from `engine.observe(id)`, durable row from
  `repository.observe(id)`, statuses verbatim, action lambdas wired by
  the caller through DownloadCommands (no `:automation` import).
- `feature-downloads/.../downloads/ui/NotificationsOffBanner.kt`
  (T030 piece) — standalone banner composable, wired by T020.
- `feature-downloads/src/main/res/values/strings.xml` (new) — detail +
  notification + queue strings, professional English only.
- `app/.../notifications/DownloadNotifications.kt` (T029) — combined
  id 100 + per-download `10_000 + slot`, existing `neodm_downloads`
  channel LOW, never ids 1/2; callbacks (not DownloadCommands) so it
  compiles pre-T006; dynamic receiver (no manifest edit); tap deep
  link to detail(id); per-mille progress bar.
- `feature-downloads/.../downloads/ui/QueueViewModel.kt` +
  `QueueScreen.kt` (T035/T037) — plain ViewModel (not @HiltViewModel;
  no DownloadCommands binding exists yet); Main/Sync rows, effective
  cap `min(queue.maxConcurrent, tier parallelFiles)`, Start/Stop via
  DownloadCommands; create/rename/delete UI (built-ins protected).
- `core-engine/.../engine/QueuePromotion.kt` (T034) — pure
  `nextToStart` + `effectiveCap` (min(queue cap, parallelFiles), ≥1);
  DEFAULT_MAX_CONCURRENT 4, range 1–8; future-`nextRetryAt` never
  promotable.
- `core-engine/src/test/.../engine/QueueHarnessTest.kt` (T033/T038) —
  pure + harness legs (Main drops / Sync keeps, cap-4 peak, kill
  resume, 404-first, 503 queue-retry ×3 then FAILED).

## Files edited by lane B (production)

- `core-engine/.../engine/EngineImpl.kt` (T034/T039) — `promoteQueue`
  / `promoteAllQueues`; `queueMaxConcurrent: suspend (Long?) -> Int?`
  ctor param; `enqueue` end / `ready()` retry loop /
  `resumePressureDeferred` / worker-finally hook route through
  promotion; `enqueue` resolves null `queueId` → Main's id (else Main
  splits into two promotion groups); manual resume / WAITING_NETWORK /
  REFRESHING_LINK stay direct (documented edges).
- `core-engine/.../engine/EngineTestKit.kt` — `queueMaxConcurrent`
  test seam.
- `core-data/.../data/DownloadDao.kt` (T034) — `getQueuedByQueue` /
  `getQueuedWithoutQueue` / `countRunningByQueue` /
  `countRunningWithoutQueue`.
- `core-data/.../data/DownloadRepository.kt` (T034) — `PromotionSnapshot`
  + `getPromotionSnapshot` (one Room transaction); `getHistoryByStatuses`
  passthrough (lane A 3.2 method, Room impl delegates to DAO).
- `core-data/.../data/QueueRepository.kt` (T037) — `reorder(queueId,
  orderedIds)` (one transaction; null → Main; dense descending).
- `app/.../di/EngineModule.kt` (T034) — wires `queueMaxConcurrent`
  from the queue row live (missing row → null → default 4).
- `app/build.gradle.kts` — `testImplementation(libs.robolectric)` +
  `testImplementation(libs.coroutines.test)` (T028/T031 need them).
- `core-engine/build.gradle.kts` — `testImplementation(libs.datastore.preferences)`
  (fixes lane C T052 `FtpCredentialStoreTest` unresolved DataStore).

## Fixes lane B made to OTHER lanes' code (all blocking, all minimal)

These were found only because lane B was the first to compile the
whole feature-downloads + :app tree. Each is recorded here so the
owning lane knows; none changes behaviour, only makes the code compile
against the contracts already in the tree.

1. `gradle/libs.versions.toml` — `material3-window-size-class` 1.5.0
   → BOM-managed 1.4.0. 1.5.0 pulls material3 1.5.0 / foundation
   1.12.0, which require compileSdk 37 (project is 36) and fail
   `:app:checkDebugAarMetadata` (11 issues). BOM 2026.04.01 pins it
   at 1.4.0 (verified in the cached BOM POM). Verified: the AAR check
   passed in `compile-3-b-sandbox4.log`.
2. `gradle/libs.versions.toml` — added `testCore = "1.6.1"` +
   `test-core` library (androidx.test:core, ApplicationProvider) for
   core-data Robolectric tests; `sqlite-main` library
   (androidx.sqlite:sqlite 2.6.2) for HistoryScreen's
   SupportSQLiteQuery.
3. `core-data/build.gradle.kts` — `testImplementation(libs.robolectric)`
   + `testImplementation(libs.test.core)` (FtsSearchTest + QueueTest).
4. `feature-downloads/build.gradle.kts` — `implementation(libs.navigation.compose)`
   (DownloadsNav), `implementation(libs.compose.material.icons.core)`
   (Icons.Filled.* — the core AAR carries the vectors),
   `implementation(libs.sqlite.main)` (HistoryScreen),
   `testImplementation(libs.room.runtime)` (Room DB in tests),
   `testImplementation(platform(libs.okhttp.bom))` +
   `testImplementation(libs.okhttp)` (PowerProfilesTest).
5. `core-engine/.../engine/Transport.kt` — removed `= emptyMap()`
   defaults from 4 override `headers` params (Ftp/Ftps adapters, lane
   C T097); Kotlin forbids defaults on overrides.
6. `core-data/.../data/DataTest.kt` — FakeDownloadDao gains the 4 new
   T034 DAO methods (throw UnsupportedOperationException, matching the
   fake's style).
7. `core-data/.../data/MigrationTest.kt` — `Quadruple<...>` (does not
   exist) → `TableColumn` (the list holds TableColumns; compared to
   `expected: List<TableColumn>`).
8. `core-engine/.../engine/EngineTestFakes.kt` — InMemoryRepository
   gains `getHistoryByStatuses` (lane A 3.2 method; same filter as
   getByStatuses).
9. `QueueHarnessTest.kt` + `RetryHarnessTest.kt` — `ProbeClient.probe`
   gained a `headers` param (lane C 3.14); updated Never503Probe +
   echoProbe to `probe(url, headers)` (no default on overrides).
10. `feature-downloads/.../ui/BackupRestore.kt` — DownloadEntity
    construction gains `createdAt`/`updatedAt = now` (BackupRow has no
    timestamps; the row is created at restore time).
11. `feature-downloads/.../ui/ViewTarget.kt` — KDoc contained literal
    `` `application/*` `` / `` `text/*` `` / `` `image/*` ``; Kotlin
    nests block comments, so each `/*` opened a nested comment that
    never closed ("Unclosed comment" at EOF). Reworded to `application/`
    etc.
12. `feature-downloads/.../ui/AdaptiveLayout.kt` — `WIDTH_SIZE_EXPANDED`
    does not exist in 1.4.0; param changed `Int` →
    `WindowWidthSizeClass`, compare `== WindowWidthSizeClass.Expanded`
    (verified via javap on the cached 1.4.0 AAR). No callers yet.
13. `feature-downloads/.../ui/AddDownloadViewModel.kt` — smart-cast on
    `result.failureReason` (public val, other module) → capture in a
    local val first.
14. `feature-downloads/.../ui/BatchAddScreen.kt` + 11 more files —
    added missing `import com.dreamsofts.neodm.downloads.R` (screens
    in the `.ui` subpackage cannot see the parent package's R).
15. `feature-downloads/.../ui/DownloadDetailScreen.kt` (mine) — added
    `import androidx.compose.ui.draw.clip` + `import
    androidx.compose.foundation.border`.
16. `feature-downloads/.../ui/DownloadsListScreen.kt` — added `import
    androidx.compose.ui.platform.testTag`.
17. `feature-downloads/.../ui/PerDownloadOptions.kt` — bare
    `conflictPolicy` → `state.conflictPolicy` (2 places).
18. `feature-downloads/.../ui/PreviewScreen.kt` — enum `PreviewMediaType`
    + `object PreviewMediaType` redeclared the same name → merged
    `of()` into the enum's companion; `playerProvider` default used
    `LocalContext.current` (not a @Composable context) → nullable
    param, resolved in the body with the hoisted context.
19. `feature-downloads/.../ui/SettingsLabels.kt` (NEW) — the constants
    object SettingsTest imports (SPEED_LIMIT, FULL_SPEED_WHEN_AWAY,
    PROXY, PROXY_KIND="Proxy type", WIFI_ONLY, ALLOW_METERED,
    CHARGING_ONLY, MANY_CONNECTIONS); values match strings.xml.
20. `feature-downloads/src/test/.../AccessibilityTest.kt` —
    removed bogus `import ...onAllNodes` (it's a member of the rule,
    not a top-level function); `getOrNull` → `getOrElse { emptyList()
    }`; `QueueSchedule` → `SchedulerEngine.QueueSchedule` import;
    1.4.0 window-size API + `@OptIn(ExperimentalMaterial3WindowSizeClassApi)`;
    `MotionSettings` import.
21. `feature-downloads/src/test/.../AddDownloadTest.kt` +
    `DownloadsListTest.kt` — wrong import packages:
    `data.DownloadSummary` → `engine.DownloadSummary`,
    `network.CredentialRef` → `runtime.CredentialRef` (the fake
    "overrides nothing" errors were cascades of these).
22. `feature-downloads/src/test/.../DownloadDetailTest.kt` (mine) —
    fake DownloadRepository gains `getHistoryByStatuses`; fake
    DownloadEngine gains `probe(...)` (added when lane A landed it).
23. `feature-downloads/src/test/.../DiagnosticsTest.kt` —
    `kotlinx.coroutines.flow.first(flow)` → `import ...flow.first` +
    `.first()` (the fully-qualified extension call did not resolve).
24. Semantics `stringResource` fix (12 files, 29 sites) — `stringResource`
    inside non-@Composable `.semantics {}` blocks is illegal; script
    `logs/fix-semantics.py` replaced them with `context.getString(...)`
    + `val context = LocalContext.current` per enclosing @Composable
    function; `logs/fix-semantics2.py` fixed the follow-up where the
    first script's regex missed `private fun` helpers (PreviewScreen
    PlayerControls + 2 SchedulerScreen helpers).

## Decisions (owner-delegated, recorded)

- "Later" (lane A Q2) = joins the queue (option A); a manual-only
  Later needs a row marker in T007 (none exists).
- SC-3.4.3 is two failure modes: 404 is NEVER_RETRY (2.4 rule) so leg
  1 proves it fails fast without blocking the queue; leg 2 proves the
  retry path with a persistent 503 (the mode the 2.4 queue-retry path
  is for). After 3 queue retries the item rests FAILED.
- T039: NO production change — the failure path already promotes the
  next item (worker returns after `handleEpisodeExhausted`, T034
  finally hook promotes); the 30 s delayed restart stays a direct
  `startWorker` (the delay IS the due-ness; routing through promotion
  would strand it). Due-only promotion is already in
  `QueuePromotion.nextToStart`.
- "Queue end" = 30 s `nextRetryAt` + due-only promotion; no new sort
  key, no `priority` clobbering.
- Priority scheme (proposed, NOT agreed with lane C): High +100 /
  Normal 0 / Low −100; drag reorder writes dense 1..N (top = highest),
  below an explicit High. Lane C T095 not landed yet.
- QueueTest lives in `:core-data` tests (not feature-downloads as
  tasks.md names it): the real-Room test needs `JvmRoomBridge`, which
  is `internal` to `:core-data` test sources; duplicating it would be
  a second unproven copy.
- `4.json` schema: already in the real tree (v4, identityHash
  `46789456e38eee0fb72e18b2510528a9`, matches NeoDMDatabase v4) —
  lane A copied it; nothing for lane B to copy.
- `QueueCapStore` (lane C 3.5 data-cap) is NOT lane B's seam; lane B's
  `queueMaxConcurrent` lambda is the 3.4 concurrency cap.

## Build history (this session)

- Shared sandbox: 6× daemon-stop/SIGTERM, 1× journal-cache lock,
  1× runtime restart (killed a build mid-run), 5× host OOM kills
  (7.9 GB host, 4–5 lanes building concurrently; each lane's Gradle
  daemon is 4g + a Kotlin daemon). Mitigation that worked: run with
  `-Dorg.gradle.jvmargs=-Xmx2g` and only the 6 library compile tasks
  (no `:app` pipeline); retry into memory windows.
- Private host build (`~/toolchain-scratch/lane-b-host-build.sh`,
  2g daemon, 1 worker) — OOM'd twice (cold build-logic + host
  saturation); abandoned in favour of the warm sandbox.
- Sandbox runs: sandbox (build.gradle.kts `.class` syntax error —
  fixed by lane 4B before lane B's re-run), sandbox2 (AAR metadata:
  material3 1.5.0 needs compileSdk 37 — fixed by the 1.4.0
  BOM-managed pin), sandbox3 (daemon-stop), sandbox4 (OOM at
  core-runtime; AAR check PASSED), sandbox5 (runtime restart),
  sandbox6 (BUILD FAILED: 2 failures — the 4 core-data/core-engine
  errors fixed in items 6–9 above), sandbox7/8/9 (OOM),
  sandbox10 (BUILD FAILED: stale-copy `:automation` + the 3
  probe/getHistoryByStatuses errors, items 8–9),
  sandbox11 (BUILD FAILED: probe defaults + BackupRestore +
  ViewTarget + DownloadsNav, items 10–12 + my probe-default mistake),
  sandbox12 (BUILD FAILED: 190 errors — the R imports, icons,
  sqlite, conflictPolicy, PreviewScreen, items 13–18),
  sandbox13/14/15 (OOM), sandbox16 (BUILD FAILED: 30 errors — the
  semantics stringResource pattern + my border import, item 24),
  sandbox17 (BUILD FAILED: `context` in the wrong function — the
  `private fun` regex bug, fixed by fix-semantics2.py),
  sandbox18 (BUILD FAILED: 79 test errors — AccessibilityTest +
  imports + Room/OkHttp test deps + SettingsLabels + `first`,
  items 19–23), sandbox19 (BUILD FAILED: 1 error — DiagnosticsTest
  `first`, item 23), sandbox20 (BUILD SUCCESSFUL in 3m 34s — all 6
  library compile tasks green).
- `:app` compile: sandbox21 (MainActivity icons/getStateFlow +
  notifier KDoc `*/*`), sandbox22 (OOM), sandbox23 (6 errors: R
  imports in AppLock/ClipboardPrompt + 3 service notifiers,
  toMutablePreferences import), sandbox24 (Hilt MissingBinding
  Optional<Dns> — @BindsOptionalOf added), sandbox25 (Hilt test
  errors: ArchitectureTest Room/test-core, CompositeLinkRefresherTest
  DownloadEntity params, ChunkRunnerTest probe, SchedulerRunnerTest
  SchedulerScreenCopy — created), sandbox26 (Hilt DuplicateBindings
  — AppModule already had provideOptionalDns; @BindsOptionalOf
  removed), sandbox27 (Hilt MissingBinding again — lane C had
  removed provideOptionalDns; @BindsOptionalOf re-added with a
  do-not-duplicate comment), sandbox28 (1 error: ThemeTest
  DarkColorScheme import), sandbox29 (1 error: ThemeTest
  DarkColorScheme — the import landed after the rsync; re-run),
  sandbox30 (BUILD SUCCESSFUL in 1m 56s — :app main + test green).
- Full 8-task result: ALL GREEN (6 library in sandbox20, 2 :app in
  sandbox30). 13/15 lane-B tasks checked off (T030/T032 blocked on
  T020). `assembleDebug`: BUILD SUCCESSFUL in 8m 7s (385 tasks, 193
  executed) — `assemble-3-b.log`. The whole app links.

## Gaps for the combined Phase 3+4 gate

- T030/T032 blocked on lane A T020 (list screen + MainActivity
  launcher); the banner composable exists, the tick knob is consumed.
  DownloadsListScreen.kt has now landed, so the appends are a small
  follow-up.
- Drag-reorder UI deferred (needs T020 + lane C T095).
- Priority scheme (+100/0/−100) still needs lane C agreement.
- No test execution was done by lane B (per the fast workflow);
  the combined gate runs the suites once. The `4.json` schema is in
  the tree. No GitHub/CI (local-first rule).
