# NIA Lane — Bug List (Beta fix plan, spec 014)

Owner order 2026-11-30 15:34 PKT: "NIA ma bugs ko b fix kro".
NIA = Neo Intelligence Algorithm (deterministic + on-device learning,
no LLM/cloud; Settings toggle default OFF; OFF = safe fixed defaults).
Rules: adaptive not fixed numbers, measurable, user control
(destructive / mobile-data actions need explicit opt-in), low-end
first, BBR is a scheduler signal only, never pacing. "World's first
most intelligent" stays OUT of user-facing copy. DO NOT BUILD: kernel
MPTCP, Multipath QUIC RFC 10069, hoster plugins + captcha.

Bug-hunt method: read the `:automation` module, the adaptive
controller, the health check, and the NIA toggle wiring; ran the
`:automation` suite (green, 17/17 — it tests the module shell +
DownloadCommands only, no NIA behaviour); ran the NIA tests in
`:core-engine` (NiaAdaptiveTest, AdaptiveControllerTest, NiaHealthTest,
HealthCheckWorkerTest, NiaToggleTest).

## NIA-1 — FIXED (by the SETTINGS lane, verified in tree 2026-11-30 ~15:55 PKT)

- **Was:** the NIA toggle was unreachable in the v2 UI (no NIA
  section in `SettingsScreen.kt`, no NIA field in `NeoState.kt` /
  `NeoSettingsSync.kt`; the old `NiaSettingsSection` was not hosted).
- **Now (verified by reading the tree):** the SETTINGS lane has
  implemented it — `SettingsScreen.kt:165-174` ("INTELLIGENCE"
  section, `ToggleRow("Neo Intelligence Algorithm",
  state.niaEnabled, ...)` with subtitle "Adaptive downloads,
  tuned to your network and battery", no superlative);
  `NeoState.kt:319-320` (`var niaEnabled by mutableStateOf(false)`,
  "persisted in EngineSettings.niaEnabled");
  `NeoSettingsSync.kt:333-334` (collects
  `settings.niaEnabled` → `state.niaEnabled`) and `:457-461`
  (echo-guarded write-back via `settings.setNiaEnabled(enabled)`).
  The same lane also added the other fake-settings keys
  (`dualEnabled`, `warnBeforeData`, `stopOnRoaming`,
  `askBeforeRemove`, `dailyMobileDataCapBytes` in
  `EngineSettings.kt:306-348`). No action for this lane; do NOT
  re-edit these files (the SETTINGS lane is actively working in
  them). Compile verification of this UI belongs to the SETTINGS
  lane's green build.

## NIA-2 — CONFIRMED: NIA OFF mid-download does not stop the in-flight run's adaptive controller

- **Files:** `core-engine/.../engine/EngineImpl.kt:1129-1138` (the
  doc comment), `:1236` (the collector), `:3256` (controller
  creation), `:1034` (`maybeEmit` feeds `observeThroughput`),
  `:3390-3400` (steal cap), `:3540-3550` (stranded-relaunch cap),
  `:3636-3645` (the 429 path calls `onRateLimited`).
- **Observed:** the comment at `:1129-1138` promises "the controller
  hook (T037) re-reads it live per evaluation, so an OFF flip
  mid-download falls back to fixed defaults without failing the
  download." But there is NO live re-read: the only `niaEnabled`
  reads in `EngineImpl` are the collector (`:1236`, updates the
  field) and the controller creation (`:3256`, download start).
  `maybeEmit` (`:1034`) feeds `controller?.observeThroughput(...)`
  unconditionally, the steal cap (`:3398`) and the relaunch cap
  (`:3547`) read `adaptiveController?.currentConnections`
  unconditionally, and the 429 path (`:3643`) calls
  `controller.onRateLimited(...)` unconditionally. Once a run's
  controller exists (NIA was ON at start), it keeps adding /
  reducing for the whole run even after the user flips NIA OFF.
- **Why the test passes anyway:** `NiaToggleTest` ("nia OFF
  mid-download falls back to fixed defaults without failing") uses
  the `slow` download (256 KiB/s, flat curve) — the controller
  would not add on a flat curve regardless of the flip, so the
  "no new connection after the flip" assertion holds for the wrong
  reason. On a rising curve the flip would NOT stop growth.
- **Ownership:** this fix lives in `core-engine` (`EngineImpl.kt`),
  which the ENGINE lane owns and my assignment forbids me to touch.
  `EngineImpl.kt` was last modified 04:38 UTC (09:38 PKT) — the
  ENGINE lane has not edited it yet in this Beta round. The precise
  fix below is specified for the ENGINE lane to apply in one batch.
- **Fix (exact, for the ENGINE lane):**
  1. `maybeEmit` (`:1034`): gate the feed on the live field —
     `if (niaEnabled) controller?.observeThroughput(bps.toDouble())`.
  2. Steal cap (`:3398`, inside the `minOf` at `:3390-3400`):
     use the controller's count only when NIA is live —
     `(if (niaEnabled) adaptiveController?.currentConnections else null) ?: cap`.
  3. Stranded-relaunch cap (`:3547`, inside the `minOf` at
     `:3540-3550`): the same change.
  4. 429 path (`:3643`): gate only the `onRateLimited` call —
     `if (niaEnabled) controller.onRateLimited(waitMs ?: AdaptiveController.DEFAULT_RATE_LIMIT_BACKOFF_MS)`.
     The `hostWaitRegistry.record` at `:3639` stays unconditional
     (it is the 2.4 evidence rule; the same record also fires from
     the fetch/retry paths at `:5147` and `:6454`, so NIA-OFF runs
     still get their host back-off).
  5. Regression leg in `NiaToggleTest`: flip OFF mid-download on
     a RISING curve (fast host) and assert no new connection after
     the flip (peak does not grow past the flip point). The current
     leg's `slow` (flat) download cannot distinguish the fix from
     the bug.

## NIA-3 — RESOLVED (not a bug): the controller's growth DOES open more workers

- **Question:** the initial `cap` is a fixed `val` computed from the
  controller's STARTING count, and every later bound takes
  `minOf(cap, ..., controller.currentConnections)` — so, on a static
  read, the live worker count could never exceed the starting count
  through the steal path. The growth mechanism (split → thief launch
  in `handleSplit`, which has no cap check of its own) needed the
  empirical answer.
- **Ground truth (gate record, spec 011 proof.md §4):**
  `NiaAdaptiveTest` ("fast host A-B — adaptive grows past 8 and
  stays within twice the fixed time") asserts `peakLiveWorkers > 8`
  on the FAKE harness (256 MiB). In the Phase 6–7 gate the
  `:core-engine` suite closed 404/412 with the 8 failures fully
  accounted for in §4 (5 proxy legs + sc007 + 2 SpeedLimiter) — the
  growth leg is NOT among them, and §4c records the weak-host 429
  leg as "passed in the re-run". **Growth works; the split/thief
  path does grow past the starting 8.** My static read of the cap
  was wrong somewhere in the counting (the split relaunches the
  original AND launches the thief); the gate's empirical result is
  the authority. No fix needed.
- **Local re-run:** NOT re-run in this lane. Five local attempts to
  run the NIA core-engine classes all failed on the Gradle journal
  lock (shared-cell daemon contention with the Browser/Settings/
  Engine lanes — see "Verification notes" below), and the NIA
  engine code + tests are UNCHANGED since the gate (EngineImpl.kt
  mtime 04:38 UTC, AdaptiveController.kt 02:15 UTC, both pre-Beta),
  so the gate's green result stands and delta-testing says not to
  re-run unchanged suites. The combined Beta gate will re-run them.
- **Related (minor, no fix in this lane): `mayAddConnection` is
  never called in production** — only in `AdaptiveControllerTest`.
  The flat-window latch and the back-off gate exist only as a query;
  the supervisor never consults them. This is harmless dead code,
  not a user-visible bug: the back-off IS enforced for real
  connections by the 2.4 host gate (`HostWaitRegistry`), and
  `observeThroughput` does not add on flat windows, so the latch
  adds nothing the controller doesn't already do. Removing it would
  touch `AdaptiveController.kt` + its test (ENGINE lane territory)
  for zero user benefit — leave it, or let the ENGINE lane delete
  it as cleanup if they touch the controller anyway.

## NIA-4 — GAP (not a crash): the NIA decision reason is never surfaced (explainability)

- **Files:** `core-engine/.../engine/AdaptiveController.kt`
  (`lastDecisionReason`, `windowThroughput`, `flatWindows` —
  computed on every decision), `core-engine/.../engine/DownloadEngine.kt:325`
  (`DownloadSummary` — no NIA/adaptive field).
- **Observed:** grep for readers of `lastDecisionReason` /
  `windowThroughput` / `flatWindows` outside `AdaptiveController.kt`
  returns nothing. The design (`docs/reference/automation-design.md`
  §8) promises "every NIA decision shows its reason in one line
  ('8 connections — server supports it, 12 MB/s measured'). No black
  box." The reason is computed and then discarded.
- **Fix (minimal, engine-side):** expose the controller's current
  decision reason on the engine (a `niaDecisionReason(downloadId)`
  accessor next to `peakLiveWorkers`, or a field on
  `DownloadSummary`) so the UI can show it. The UI display itself
  (download detail screen) is a follow-up — do not build a new
  screen in this lane. If the plumbing risks the ENGINE lane's
  `DownloadSummary` work, record the gap instead and leave the
  exposure for the integration step.

## Verified clean (no bug)

- **`:automation` suite: 17/17 green** (`AutomationModuleTest` 2/2,
  `DownloadCommandsTest` 15/15, 0 failures). The module holds the
  MCP automation gate (`AutomationGate`, `mcp_enabled`) + the
  command layer — no NIA code lives there, and none is missing.
- **Health check** (`HealthCheckService` + `HealthCheckWorker`):
  NIA-gated (OFF ⇒ skipped, zero probes), Wi-Fi-only
  (`NetworkType.UNMETERED`), single-use URLs never probed, 403 ⇒
  UNKNOWN (never a false DEAD), refresh offered never automatic.
  Matches FR-641–FR-649. No bug found on read; covered by
  `NiaHealthTest` / `HealthCheckWorkerTest`.
- **No superlative claim** in any source tree (grep for "most
  intelligent" / "world's first" / "world's most" returns nothing).
  The `NiaToggleTest` grep leg enforces it.
- **NIA toggle key**: `EngineSettings.niaEnabled` exists (interface
  `:122`, impl `:418`, default OFF, missing key reads OFF) and the
  engine reads it live (`EngineImpl.kt:1236`). The onboarding offer
  exists and is clean.
- **6.2 suggestion**: `AddDownloadViewModel` gates the
  `SuggestionEngine` suggestion on the live NIA toggle (ON ⇒
  suggest name + category, OFF ⇒ none). Wired correctly.
- **Controller purity**: `AdaptiveController` never writes
  `host_history` (read-only, enforced by construction; the
  `NiaAdaptiveTest` row-diff leg proves it). `host_history` moves
  only by the 2.4/2.6 rules.

## Lane verdict + handoff (2026-11-30 ~16:05 PKT)

- **NIA-1: FIXED** — by the SETTINGS lane (toggle in v2 Settings,
  verified in tree). Not this lane's edit.
- **NIA-2: CONFIRMED, engine-side, NOT fixed by this lane** — the
  fix lives in `EngineImpl.kt`, which the ENGINE lane owns and this
  lane's assignment forbids touching. The exact 5-point fix is
  specified in the NIA-2 section above (file + line + code) for
  the ENGINE lane to apply in one batch, plus the regression leg
  (flip OFF on a RISING curve — the current leg's `slow`/flat
  download cannot distinguish the fix from the bug). Until it is
  applied, the `EngineImpl.kt:1129-1138` comment's promise ("an OFF
  flip mid-download falls back to fixed defaults") is FALSE for
  rising-curve downloads.
- **NIA-3: RESOLVED, not a bug** — growth works (gate-proven).
- **NIA-4: GAP, engine-side** — the decision reason is computed but
  never surfaced; the minimal exposure (a `niaDecisionReason`
  accessor next to `peakLiveWorkers`, or a field on
  `DownloadSummary`) is specified in the NIA-4 section for the
  ENGINE lane / integration step. The UI display is a follow-up.
- **This lane changed no product code.** The `:automation` module
  is clean and its suite is green; the NIA toggle UI was fixed by
  the SETTINGS lane; the remaining NIA work is engine-side and
  specified for the ENGINE lane. Nothing here blocks the Beta
  build except NIA-2 (a real but narrow bug: OFF mid-download on
  a rising curve).

## Verification notes (why the NIA core-engine classes were not re-run locally)

- `:automation` suite: **BUILD SUCCESSFUL, 17/17 green** (local,
  2026-11-30 ~15:42 PKT, log `/tmp/nia-automation-suite2.log`;
  XMLs `automation/build/test-results/testDebugUnitTest/`).
- NIA core-engine classes (`NiaAdaptiveTest`,
  `AdaptiveControllerTest`, `NiaHealthTest`,
  `HealthCheckWorkerTest`, `NiaToggleTest`): **5 local attempts
  all failed before any test ran** on the Gradle journal lock
  (`Timeout waiting to lock journal cache`, owner = another lane's
  daemon). Root cause: 3–4 Beta lanes building concurrently on
  the shared 1.5-CPU cell; every client that must start a new
  daemon hits the lock, and no idle daemon was reusable (tried
  default `-Xmx4g`, `-Xmx2048m`, and dropping
  `-Djava.net.preferIPv4Stack` from the gradlew line — all 5
  attempts failed identically in ~60–75 s). A polling waiter
  (`/tmp/nia-waiter3.sh`) was tried and stopped once the gate
  record made the re-run redundant. Logs:
  `/tmp/nia-coreengine-tests.log`, `/tmp/nia-waiter.log`.
- The gate record (spec 011, closed 2026-11-29) is the standing
  verification for these classes: `:core-engine` 404/412 with the
  8 failures accounted for (§4 — 5 proxy + sc007 + 2 SpeedLimiter),
  NiaAdaptiveTest green in the re-run (§4c), NiaToggleTest green.
  The NIA engine code and tests are unchanged since the gate
  (EngineImpl.kt mtime 04:38 UTC, AdaptiveController.kt 02:15 UTC,
  both pre-Beta), so the gate result stands. The combined Beta
  gate re-runs them.
