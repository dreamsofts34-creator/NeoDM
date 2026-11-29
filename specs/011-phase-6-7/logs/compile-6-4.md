# Chunk 4 — 6.4 health check — compile gate (T040–T045)

Gate: quickstart.md §1 set (all main + test compiles + `assembleDebug`),
run via the lane-6 isolated script (`sandbox/run-build-lane6.sh`,
private sandbox copy + gradle-home-lane6, daemon 1280m / Kotlin 640m,
`--max-workers=1`). One Gradle build at a time on this cell. The 6.4
code rode the same combined gate as 6.1 (attempt 5 below); the
`:feature-downloads` test compile is NOT in the combined command, so
it was run as a separate invocation (attempts FD-1/FD-2).

## Attempt history

- **Attempt 5** (`logs/chunk4-gate-6-1-attempt5.log`, shared with 6.1):
  **BUILD SUCCESSFUL in 5m 2s, 439 actionable tasks, GATE_EXIT:0.**
  All main compiles green (`:core-engine` incl. `HealthCheckService` +
  `HealthCheckWorker`, `:core-network` incl. `HealthProbeClient`,
  `:core-runtime` incl. `LinkHealthStore`, `:app` incl.
  `NeoDMApplication` enqueue + `MainActivity` wiring,
  `:feature-downloads` incl. ViewModel/Screen edits, `:harness`);
  all test compiles green except `:feature-downloads` (not in the
  command); `assembleDebug` green, no dex OOM. The known pre-existing
  `:app:compileDebugUnitTestKotlin` failure on Lane 7B's
  `MuseConnectScreenTest.kt` (compile-6-3.md) did NOT recur — only a
  deprecation warning at :39; 7B has since fixed it.
- **FD-1** (`logs/chunk4-gate-6-4-fd-tests.log`, BUILD FAILED 1m 16s):
  `:feature-downloads:compileDebugUnitTestKotlin` —
  `DownloadsListTest.kt:6:33 Unresolved reference 'assertDoesNotExist'`.
  `assertDoesNotExist` is a member function on the node interaction,
  not a top-level function — no import exists (Lane 7B's
  `MuseConnectScreenTest` calls it with no import). **Fix:** removed
  the bad import line; the three call sites are unchanged.
- **FD-2** (`logs/chunk4-gate-6-4-fd-tests-attempt2.log`):
  **BUILD SUCCESSFUL in 1m 11s, 84 actionable tasks, GATE_EXIT:0.**
  The three new T044 Compose tests compile (only pre-existing warnings
  at :80/:93/:108 — `createComposeRule` deprecation + opt-in on
  pre-existing lines).

## Verdict

**6.4 compiles green.** Worker periodic + Wi-Fi-only, probe is a
ranged GET, single-use URLs never probed, refresh offered never
automatic. The combined Phase 6–7 gate runs the tests
(`NiaHealthTest`, `HealthCheckWorkerTest`, the three
`DownloadsListTest` T044 legs); they are written, NOT executed, per
the gate rule.

## Warnings noted (pre-existing, not mine — left alone)

- `DownloadsListViewModel.kt:114/:143/:146` — ExperimentalCoroutinesApi
  opt-in warnings on `flatMapLatest` (pre-existing lines; my `rows`
  combine at :123–141 warns nothing).
- `DownloadsListScreen.kt:157` — `TabRow` deprecation (pre-existing).

## Judgement calls (owner-delegated, recorded)

- **T044 location:** task text says UI in `app/.../ui/`, but the real
  list screen lives in `:feature-downloads` — implemented there
  (`DownloadsListViewModel` + `DownloadsListScreen`); `MainActivity`
  only injects the store.
- **Store shape:** `LinkHealthStore` is an in-memory `StateFlow` store
  in `:core-runtime` (HealthBus precedent) — worker writes, list UI
  reads; verdicts are NOT a Room table.
- **Health opt-in:** NIA toggle (FR-602: NIA ON ⇒ 6.1–6.4 active);
  the worker no-ops when OFF (`Skipped`, zero probes).
- **Single-use exclusion:** param rule is the whole exclusion — no
  "host flagged single-use" source exists in the tree.
  `expiryScore` = 25 per param (`expires`/`signature`/`token`/`auth`),
  cap 100, warns only (FR-644). 403 is deliberately UNKNOWN (ambiguous;
  the engine's 2.4 LINK_EXPIRED settles a 403 on a real attempt).
- **Refresh:** offered, never automatic. DEAD carries
  `refreshAvailable`; the UI refresh calls `commands.resume(id)` →
  the engine's 2.4 refresh-await via `LinkRefresher`. The service never
  calls the refresher (FR-649).
- **Worker constraints:** 6h periodic + `Constraints(NetworkType.UNMETERED)`
  (Wi-Fi-only; Doze-deferrable by construction; no battery constraint —
  FR-641 names only network type). `doWork`/enqueue verified in the
  combined gate, not unit tests (no Hilt app / work-testing in tree).

## What T040–T045 covers

- `HealthProbeClient.kt` (`:core-network`, T042): `GET Range:
  bytes=0-0` only, never HEAD; manual redirects max 5 (no credentials
  sent); body closed after headers; returns
  `HealthProbeResult(status, etag, lastModified, error)`; never throws
  (malformed URL / IO error → status null); `Dispatchers.IO`;
  `followRedirects(false)` client (`@ProbeOkHttp`); provided in
  `NetworkModule`.
- `LinkHealthStore.kt` (`:core-runtime`, T042): in-memory
  `StateFlow<Map<Long, LinkHealth>>` + per-id flows;
  `LinkHealthVerdict` HEALTHY/DEAD/UNKNOWN/NOT_CHECKED;
  `refreshAvailable` = verdict == DEAD; provided in `RuntimeModule`
  as `@Singleton`.
- `HealthCheckService.kt` (`:core-engine`, T041/T043): ctor
  `(repository, probeClient, store, engineSettings, nowMs)`; provided
  in `EngineModule` companion (not `@Inject`, clock stays an explicit
  seam). `runCheck()`: NIA OFF → `Skipped`; else
  `getByStatuses([QUEUED, PAUSED])`; single-use → NOT_CHECKED with
  reason "not checked — single-use link (expiry score N)"; `verdictFor`:
  2xx HEALTHY, 404/410 DEAD, else UNKNOWN.
- `HealthCheckWorker.kt` (`:core-engine`, T043): CoroutineWorker,
  plain ctor, Hilt `@EntryPoint` (DownloadChunkWorker pattern);
  `WORK_NAME = "health-check"`, 6h periodic, `buildRequest()` +
  `enqueue()` (`enqueueUniquePeriodicWork(KEEP)`); `doWork` maps via
  test-visible `resultFor()` (Checked → success with
  probed/dead/not_checked counts; Skipped → success with `skipped`);
  exceptions → `Result.failure()`. Enqueued once in
  `NeoDMApplication.onCreate` after `rebuildNotifier.start()`;
  `work-runtime` added as `implementation(libs.work.runtime)` in
  `core-engine/build.gradle.kts`.
- UI (T044): `DownloadsListViewModel` gains required
  `linkHealthStore` ctor param; `RowUi.health`; `rows` combines
  `branchRows + commands.list() + linkHealthStore.observeAll()`;
  `refresh(id)` = `viewModelScope.launch { commands.resume(id) }`;
  `DownloadsListScreen.DownloadRow` gains `onRefresh`; health line
  under status text (testTag `"health-indicator"`): HEALTHY shows
  nothing; DEAD shows reason in `colorScheme.error` + "Refresh"
  `TextButton`; UNKNOWN/NOT_CHECKED show reason in
  `onSurfaceVariant`. `MainActivity` injects the store.
- Tests: `NiaHealthTest.kt` (T040 — killed-link DEAD + refresh offered,
  live HEALTHY, single-use never probed, unreachable UNKNOWN,
  never-opted-in zero probes, paused-only checked; request-log GET/Range
  assertions); `HealthCheckWorkerTest.kt` (T041 — buildRequest 6h/
  UNMETERED/periodic, `resultFor` output data, verdict mapping, budget
  recording, single-use + expiry score); `DownloadsListTest.kt` (T044 —
  three new Compose legs: DEAD shows warning + Refresh taps through to
  `commands.resume(1)` via a new `resumeCalls` recording in
  `FakeListCommands`; NOT_CHECKED shows reason, no Refresh; HEALTHY
  shows no indicator). Call sites updated for the new required ctor
  param: `DownloadsListTest` helper (default fresh store) + two direct
  constructions, `UiRoutingTest.kt:103`.
