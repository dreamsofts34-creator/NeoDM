# Proof — CI-fix-33 Lane A: SmartResumeTest 180 s timeout (CI run 47256931873)

Lane A, 2026-12-04. No push, no CI, no SSH/VPS from this lane.
Owner rule applied: fix properly ONCE, prove it locally — the
next E2E run must not re-test this; CI is the verdict.

## 1. The CI failure (verified from the run's own artifacts)

CI run **47256931873** (push `26f43b72`, CI-fix-32 batch), job
`144786445844` (`build`), step 8 "Unit tests (incl. architecture
tests)" — verified from the job's steps via the GitHub API (step 8
`failure` 03:15:07–03:28:22 UTC; all other steps `success`/`skipped`).
Artifact `test-reports` (id `15804949165`, 1,015,959 bytes) fetched
via the lane fetch script (`cifix33-fetch-test-reports.py`,
dynamic_credentials surrogate + StripAuthRedirect) and parsed with
ElementTree (never regex).

**Totals: 272 suites, 2427 tests, 1 failure, 0 errors, 68 skipped.**
The hourly worker's tip was right — exactly one failure:

| Test | Time | Failure |
|------|------|---------|
| `com.dreamsofts.neodm.engine.SmartResumeTest` — `smart download on resumes a killed download from its durable offset` | 180.026 s | `kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 180000 ms` at `awaitStatus` (`SmartResumeTest.kt:71`), called from line 162 |

The other 3 tests in the class passed in 0.003–1.033 s. The job log
(`cifix33-job-log.txt`, fetched from the job-logs endpoint) agrees:
`:core-engine:testDebugUnitTest` — "485 tests completed, 1 failed,
67 skipped".

## 2. Root cause — PROVEN, not a CI-fix-32 regression and not general load

### 2.1 What the evidence rules out

- **Not a CI-fix-32 regression.** The same test passed in the
  previous CI run's reports in 0.132 s, and no CI-fix-32 change
  touches this test's path: the test uses `FakeSpacePreflight`
  (not the fixed `AndroidSpacePreflight`), never touches
  `EngineModule` (no `partDir.mkdirs()`), and the only engine-path
  changes (the `Accept: */*` default, the HEAD-fallback headers)
  only add request headers the fake harness ignores.
- **Not general runner load.** Every other shared suite ran at its
  normal speed in the failing run (worst ratio vs the previous run
  ~2–3× on sub-second suites); only `SmartResumeTest` blew up
  (155.7×). During its window a second test JVM
  (`:fulguris-core:testDebugUnitTest`, started 03:22:36) was running
  in parallel (Gradle `parallel=true`) — that is the scheduling
  pressure that exposed the race, not a slowdown of the download
  itself.

### 2.2 The race (traced line by line)

1. The test seeds a RUNNING row (4 MiB of 8 MiB on disk) and builds
   a second engine over the same repository.
2. Engine2's `ready` block reconciles (row RUNNING → PAUSED,
   `KILLED_RUNNING`), re-queues it (smart-download pref on) and
   promotes it — `startWorker` registers the handle in `workers`
   synchronously and launches the worker.
3. The test calls `engine2.restartModule()`, which awaits `ready`
   and then runs `runRecoveryStep()` — a **second reconcile**.
4. `Recovery.reconcileOne` rests **any** RUNNING row at PAUSED
   unconditionally — it never checked whether a live worker owns
   the row, even though the class KDoc says "a RUNNING row with no
   live worker is a crash leftover, not a running download".
5. If the worker has already transitioned the row to RUNNING when
   the second reconcile reads it, the row is rested at PAUSED
   mid-flight. The worker keeps downloading (`runParallel` only
   checks terminal status / handle flags, never PAUSED) — all bytes
   arrive — but `publishStep` does `transition(PAUSED → VERIFYING)
   ?: return`, and `PAUSED → VERIFYING` is illegal in
   `DownloadStateMachine` (`PAUSED to setOf(RUNNING, CANCELLED,
   FAILED)`), so it returns silently. The row is stranded PAUSED
   with a complete file, and `awaitStatus(COMPLETED)` burns the
   full 180 s.
6. The race window is the scheduling gap between the worker's
   launch (in `ready`) and the second reconcile (in
   `restartModule`): on an unloaded machine the test thread wins
   (reconcile sees QUEUED → no-op); on a loaded runner the worker
   thread can win. That is why the test passed locally in 1.094 s
   and in the previous CI run in 0.132 s, and timed out once here.

### 2.3 1DM research (research-first rule)

`~/workspace/research_notes/1dm/FEATURE_MAP.md` §11: 1DM's service
reconciles **once at service start** (the load/resume routine in
`DownloadService.onCreate()`) and re-queues interrupted downloads —
there is no second reconcile while a download is in flight, and a
live download is never treated as a crash leftover (1DM's live
`DownloadThread` table is the authority for "running"). The fix
implements exactly that boundary in our code: reconcile governs
only rows nobody owns. No 1DM logic was contradicted; nothing was
guessed.

## 3. The fix

### 3.1 `Recovery.reconcile(liveWorkerIds: Set<Long> = emptySet())`

`core-engine/.../engine/Recovery.kt` — rows whose id is in the set
are filtered out before the reconcile loop: never rested, never
clamped (a clamp would roll back a live worker's concurrent
checkpoints), absent from the report rather than UNCHANGED. The
default keeps every existing caller and unit test unchanged.

### 3.2 `EngineImpl.runRecoveryStep()` passes the live workers

`core-engine/.../engine/EngineImpl.kt` — `recovery.reconcile(workers.keys.toSet())`.
A worker registers its handle synchronously in `startWorker`,
before its row reaches RUNNING, so the snapshot covers every live
row; a row that becomes RUNNING after the snapshot was QUEUED at
fetch time and is never in the reconcile's row list. The Doctor's
reconcile step uses the same `runRecoveryStep`, so it is covered
too. `restartModule()` itself is unchanged — its documented
"idempotent second reconcile" claim is now true even with live
workers. `publishStep` is unchanged: with the fix, no path flips a
live worker's row to PAUSED any more (the only such path was this
reconcile).

## 4. Local proof (owner rule: FAIL old code, PASS new code)

### 4.1 New regression test — fails on the old tree, passes on the new tree

`SmartResumeTest.restart while a resumed download is running does not strand it`
— the speed cap (512 KiB/s, stored on the row before engine2
starts) stretches the RUNNING window to ~8 s so the interleaving
is deterministic, not a scheduling race: await RUNNING, call
`restartModule()` a second time while the worker is provably
mid-download, uncap, await COMPLETED.

- **Unfixed tree: FAILED** — `TimeoutCancellationException` at
  60.984 s in the COMPLETED await (`SmartResumeTest.kt:211`),
  fresh XML `.../TEST-com.dreamsofts.neodm.engine.SmartResumeTest.xml`
  (2026-12-04 04:18). This is the CI failure reproduced locally.
- **Fixed tree: PASSED** in 7.164 s (fresh XML 04:21).
- **Determinism fix (2026-12-04 05:26 UTC):** an earlier version of
  this test uncapped the download right after the second restart
  (`setDownloadSpeedLimit(id, null)`). Under full-suite load the
  test thread's uncap (row column → null) beat the worker's
  RUNNING-entry cap read, so the worker never installed the bucket
  and the test collapsed to **0.1 s** (full-suite run, 04:51 XML)
  instead of the intended ~8 s window. The uncap was removed: the
  entry read is causally after the cap write, so the window is
  deterministic in every context. **Full-suite proof: 7.248 s** in
  the clean full run (§4.3) — the throttled window is exercised in
  the suite, not just in isolation (7.385 s isolated, verify5).

### 4.2 New Recovery-level test

`RecoveryTest.reconcile skips a RUNNING row with a live worker and still rests a dead one`
— two RUNNING rows, one in `liveWorkerIds`: the dead one rests at
PAUSED with `KILLED_RUNNING` (downloadsChecked = 1); the live one
is byte-identical (status, offsets, `updatedAt`) and absent from
the report. **Passes** (0.009 s).

### 4.3 Delta verification (changed classes only)

| Check | Result |
|-------|--------|
| `SmartResumeTest` (`:core-engine`) | **5/5 pass** (was 4/4; new test §4.1 included; regression test 7.248 s in the full suite) |
| `RecoveryTest` (`:core-engine`) | **16/16 pass** (was 15/15; new test §4.2 included) |
| `CiFix31Test` (`:core-engine`, restart area) | **2/2 pass** |
| `CiFix33Test` (`:core-engine`, Lane B's tests — untouched by this lane) | **10/10 pass** |
| Full `:core-engine:testDebugUnitTest` | **497/497 pass, 0 failures, 0 errors, 67 skipped** — 48 suites, BUILD SUCCESSFUL in 7m 40s, fresh XMLs 2026-12-04 05:35 UTC (`cifix33-core-engine-full5.log`). This is the clean re-check after the sweep (§4.5). |
| `:app:assembleDebug` | Not run — no app code touched; `:core-engine` main compiles via the test runs above |
| `ci.yml` md5 | `2d120c1f5a1db367e3f529162310bd91` — **unchanged** |

### 4.4 A local flake that is NOT this bug (stated plainly)

The first local full-`:core-engine` run (04:01–04:10) failed 2
`DirectLinkStartTest` tests (60 s timeouts awaiting RUNNING) that
**passed in the failing CI run in 0.073 s / 0.146 s (9/9, 0.634 s
total)**. That run overlapped Lane B's concurrent Gradle activity
on this 1.5-shared-CPU VM (their `CiFix33Test.kt` was created
04:04 mid-run; a later invocation hit the shared-daemon journal
lock, owner PID 16775). Those two failures are VM-load artifacts,
not a product bug — they share no code path with this fix (no
`restartModule`, no reconcile) and CI proves them green. The
post-fix full-suite run (§4.3) is the clean re-check: **9/9 in
0.91 s, no failure** — and §4.5 item 3 adds a diagnostic so the
next occurrence, if any, names the stuck state.

### 4.5 The sweep — the flaky timing-test class (owner 09:35 follow-up)

The owner rule for this batch: fix the ROOT CAUSE of the whole
flaky timing-test class, not one test. Four local full-suite runs
(full1–full4) surfaced two more members of the family, both
reproduced locally 3/3 runs. All three fixes below are in the
sweep verification run (`cifix33-verify4.log`, 9 touched classes,
**144/144 pass**) and the clean full run (§4.3, **497/497**).

**1. Event-observation race (VerifyHarnessTest) — PROVEN, fixed.**
Product ordering (by design): `failRow` / `transition` write the
row FIRST, then emit the event. The test awaited FAILED via repo
polling, then asserted on a collected-events list with zero grace
period — and its collector was launched (default async start)
AFTER `enqueue`, so on a fast 1 MiB download it was never even
scheduled before the download finished (`events=[]`, full2/full3)
or the `Failed` event was still in flight when asserted (full4).
Fix, following the established CI-13 pattern already used in
`RetryHarnessTest` (subscribe before enqueue, UNDISPATCHED, 50 ms
settle): the corrupted-byte test now subscribes to `observe(1)`
before enqueue (fresh kit ⇒ first enqueue is id 1; id asserted),
the `collectEvents` helper launches UNDISPATCHED, and both event
asserts go through a new `awaitEvent` poll-with-timeout helper.
The same one-line UNDISPATCHED change was applied to every other
`engine.observe().collect` launch in `:core-engine` tests — 14
sites in `RetryHarnessTest` (7 inline + helper), `EngineHarnessTest`
(4), `SpeedLimiterHarnessTest` (1), `PlaylistStateTest` (2), plus
the `HostLimitsHarnessTest` helper. `EngineTest` and the CI-13
sites in `RetryHarnessTest` were already UNDISPATCHED. The two
`RecoveryTest` collector sites were left alone: they already wait
for subscription (polling the events list) before proceeding, so
they are deterministic by construction. Local proof: `VerifyHarnessTest`
5/5 (corrupted-byte 1.634 s, was failing 3/3 full runs);
`RetryHarnessTest` 28/28, `EngineHarnessTest` 54/54,
`SpeedLimiterHarnessTest` 15/15, `HostLimitsHarnessTest` 3/3,
`PlaylistStateTest` 9/9.

**2. FakeHarness executor leak — PROVEN, fixed.** `FakeHarness`
created its `HttpServer` with `Executors.newCachedThreadPool()`
(non-daemon, 60 s keep-alive) but `close()` only called
`server.stop(0)` — never shutting the executor down. A mid-suite
thread dump (full4, worker PID 26482, `cifix33-jstack1.txt`) showed
**147 threads, 99 of them idle `pool-*` threads** — pure
scheduler/memory pressure accumulating across ~500 harnesses per
suite run. Fix: `close()` now also shuts the executor down
(`(server.executor as? ExecutorService)?.shutdown()`), matching
`RealHarness.close()`, which already shut its client's dispatcher
down. Local proof: mid-run thread dump in the clean full run
(worker PID 4066, `cifix33-jstack2.txt`) — **66 threads, 8
`pool-*`** (the 8 are harnesses still alive at snapshot time).

**3. DirectLinkStartTest 60 s timeout — mechanism UNPROVEN,
diagnostic added.** The row never reached RUNNING within 60 s of
`enqueue` returning; passes in isolation (9/9) and in CI (9/9,
0.634 s); fails intermittently only in full-suite runs on this
loaded VM, a different test each run. Ruled out: the pressure gate
(always true in the kit), memory visibility (`InMemoryRepository`
is synchronised), emit blocking (SharedFlow `DROP_OLDEST`, never
suspends), probe hang (`enqueue` returned). What would prove it:
the new diagnostic — `awaitStatus` now catches the timeout,
re-reads the row and throws naming the stuck state
(`status/errorReason/downloaded/total/updatedAt`). Same timeout,
same fail condition, richer message only. If it flakes again, that
message names the stuck state (QUEUED vs PROBING vs
WAITING_NETWORK vs FAILED) and the investigation resumes from
there. Local proof: 9/9 in the sweep run and 9/9 in the clean full
run (0.91 s); the diagnostic itself is untestable locally because
the flake does not reproduce on demand.

**Out of sweep scope (stated plainly):** `DoctorTest`,
`MediaSnifferTest`, `CloseBrowserDeletesTabsTest` live outside
`:core-engine` (core-runtime / feature-browser / app) — not
audited; the sweep covered the same area as the CI failure
(core-engine resume/restart/worker lifecycle). `FilterEngineTest`
(the previous CI failure) is a different module/mechanism, fixed
by CI-fix-32 Lane A. `SpeedLimiterHarnessTest` is slow by design
(~180 s) and passes.

## 5. Files changed (Lane A only)

| File | Change |
|------|--------|
| `core-engine/src/main/java/com/dreamsofts/neodm/engine/Recovery.kt` | `reconcile(liveWorkerIds: Set<Long> = emptySet())` + skip filter + KDoc |
| `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` | `runRecoveryStep()` passes `workers.keys.toSet()` + KDoc note |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/SmartResumeTest.kt` | **New.** deterministic restart-while-running regression test (§4.1); uncap removed for determinism (§4.1) |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/RecoveryTest.kt` | **New.** live-worker skip test (§4.2) |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/FakeHarness.kt` | **Sweep §4.5.2.** `close()` shuts the leaked executor down |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/VerifyHarnessTest.kt` | **Sweep §4.5.1.** CI-13 subscribe-before-enqueue + `awaitEvent` + UNDISPATCHED collector |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` | **Sweep §4.5.1.** `collectEvents` + 7 inline collectors → UNDISPATCHED |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/HostLimitsHarnessTest.kt` | **Sweep §4.5.1.** `collectEvents` → UNDISPATCHED |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` | **Sweep §4.5.1.** 4 inline collectors → UNDISPATCHED |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` | **Sweep §4.5.1.** 1 inline collector → UNDISPATCHED |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/PlaylistStateTest.kt` | **Sweep §4.5.1.** 2 inline collectors → UNDISPATCHED |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/DirectLinkStartTest.kt` | **Sweep §4.5.3.** diagnostic timeout message in `awaitStatus` |
| `specs/025-1dm-logic-parity/proof-ci-fix-33-lane-a.md` | This file. |

`ci.yml` untouched. No push, no CI run, no SSH/VPS from this lane.
Lane B's files (`CiFix33Test.kt`, `StreamCap.kt`, `MediaProber.kt`,
`readErrorBodyPrefix`) were not touched.

## 6. Readiness for the batch push

**READY.** The CI failure's root cause is proven and reproduced
locally in both directions (§4.1), the fix is minimal and
1DM-aligned (§2.3, §3), the scoped tests are green, and the
**full `:core-engine` suite is 497/497 with 0 failures** (§4.3).
The sweep (§4.5) fixed the two other locally-reproduced members
of the flaky timing-test family (event-observation race,
executor leak) and instrumented the third (DirectLinkStartTest,
whose mechanism is unproven — stated explicitly, with the
identifier that would prove it). The batch may be pushed once;
CI is the final verdict, and the next E2E run (manual,
workflow_dispatch only) must not re-test this — the regression
test covers it.
