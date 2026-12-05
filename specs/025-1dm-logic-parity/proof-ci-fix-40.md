# CI-fix-40 — SmartResumeTest strand diagnosis (Lane A, diagnosis ONLY)

**Date:** 2026-12-05. **Lane A (diagnosis).** **Scope:** diagnose ONLY — no product
behaviour changed, no push, no CI/E2E run, no SSH/VPS, no release APK.
Subagents cannot run Gradle; the probe test below is kotlinc-verified
(exit 0) and the parent runs it.

**Failing test:** `SmartResumeTest > restart while a resumed download is
running does not strand it` (`SmartResumeTest.kt:197-223`). It failed on CI
twice — b4bbf3dd (run 47473007409) and b2641384 (run 47492177269) — and passes
locally (5/0 in two parent gates). b4bbf3dd changed **no** `:core-engine`
production code, so this is load-sensitive or a latent race, not a batch
regression. Lane B implements the product fix after this report; the parent
runs the probe + the failing test.

## 0. CI evidence (read from disk, not re-litigated)

### 0.1 The test XML (b2641384)

`/tmp/cifix40-reports/core-engine/build/test-results/testDebugUnitTest/TEST-com.dreamsofts.neodm.engine.SmartResumeTest.xml`:

- Suite: **5 tests, 1 failure, 0 errors, 31.156 s total.**
- Failing leg: `restart while a resumed download is running does not strand it`,
  **time=30.011 s**.
- Stack (verbatim, trimmed):
  `TimeoutCancellationException: Timed out waiting for 30000 ms`
  `at SmartResumeTest$awaitStatus$2.invokeSuspend(SmartResumeTest.kt:71)`
  `at SmartResumeTest$restart while ...$1.invokeSuspend(SmartResumeTest.kt:206)`
- **`<system-out>` is empty (length 0).** No timeline, no final status, no
  diagnostics of any kind.
- The sibling leg `smart download on resumes a killed download from its
  durable offset` **passed in 0.123 s** on the same run — the same seed,
  same repository, same engine2 construction, minus the cap and the second
  restart. The chain works end-to-end uncapped; the failure is specific to
  the capped / two-restart leg's first await.

### 0.2 The CI job log (b2641384)

`~/workspace/cifix40-ci-job-log.zip` — note: despite the name it is a
**plain-text log, not a zip** (`file` reports UTF-8 text; `unzip` fails with
"End-of-central-directory signature not found"):

- `07:17:18Z SmartResumeTest > restart while a resumed download is running does not strand it FAILED`
- `07:19:59Z 524 tests completed, 1 failed, 67 skipped`
- `07:19:59Z > Task :core-engine:testDebugUnitTest FAILED` / `BUILD FAILED in 10m 26s`
- The log carries only the headline (2 `TimeoutCancellationException`
  mentions: the failure line + the summary). No stack trace, no per-test
  timeline, no `Delayed restart` line, no HealLog line.

## 1. The wrong-await correction (CI-fix-38 Fix 5 aimed at the wrong await)

Fix 5 (`proof-ci-fix-38.md` §2.5) re-drove the **delayed restart** in
`handleEpisodeExhausted` (`EngineImpl.kt:7096-7156`) and raised the
**COMPLETED bound 60 s → 120 s** (`SmartResumeTest.kt:229`). Both target the
chain *after* the worker is RUNNING: an episode exhausts mid-transfer, the
row parks in QUEUED with `nextRetryAt = now + QUEUE_RETRY_DELAY_MS` (30 s),
and the delayed restart re-drives it.

**The failure is not on that chain.** The test ran **30.011 s total** and the
stack points at `SmartResumeTest.kt:206` — the **first**
`awaitStatus(RUNNING, 30_000)`, called immediately after the **first**
`restartModule()` (`:205`). The test never reached the second
`restartModule()` (`:221`) or the 120 s COMPLETED await (`:229`). The 120 s
bound is irrelevant to this failure, and the delayed-restart path
(`handleEpisodeExhausted`) cannot have run yet: it only fires after a worker
has been RUNNING and its episode exhausts. Fix 5's framing ("120 s bound,
delayed-restart chain") was aimed at the wrong await; do not extend it
further on this evidence.

Consequence: whatever stranded the row happened **at or before the first
RUNNING write** — in the startup chain (§3), not in the episode/retry chain.

## 2. Fix-5 observability is DEAD in tests (verified)

- `HealLog.logDiagnostic` (`core-runtime/.../HealLog.kt:60`) writes to logcat
  **only**: `val target = logcat ?: return` — with a null recorder the line is
  dropped silently.
- `EngineTestKit` (`EngineTestKit.kt:156`) declares
  `var logcatRecorder: ((String, String) -> Unit)? = null`, and
  `SmartResumeTest`'s `setUp()` builds `EngineTestKit(s)` with **no recorder**
  — so `healLog = HealLog(healLogSink, logcatRecorder)` (`:227`) has a null
  logcat sink. Every Fix-5 line (`Delayed restart id=… started=…`,
  `:7138/:7140/:7150`) and every A/B/C diagnostic (§7 of proof-ci-fix-38) is
  dropped for this test.
- `HealLog.log` (the `RECOVERY_*` / `PRESSURE_DEFERRED` / `WORKER_FAILED`
  entries) is likewise dead: the kit's `healLogSink` is null by default, and
  `log` returns early on a null sink.
- The CI job log contains **0** such lines (checked by grep), and the test
  XML `<system-out>` is empty — consistent with both sinks being null, not
  with the lines never being emitted.

**Any observability added for this failure must be test-observable:** pass a
`logcatRecorder` in the probe test (done — §8) AND print, or record
`DownloadEvent`s via `engine.observe(id)`. A logcat-only line cannot diagnose
a CI test failure.

## 3. The startup chain for engine2 (traced, step by step)

Seed (identical in both legs): a RUNNING row, 8 MiB total, 4 MiB durable
(`.part` holds the first 4 MiB), 8×1 MiB segments, first 4 DONE
(`SmartResumeTest.kt:104-147`). `transferKind` defaults to RANGE
(`DownloadEntity.kt:47`); `queueId` null (`:305`); `maxRetries` 5 (`:210`);
`useDBResume` true (`:270`). The cap is set on engine1 **before** engine2 is
built: `setDownloadSpeedLimit(id, 512*1024)` (`SmartResumeTest.kt:202`).

Engine2 construction (`buildEngine2`, `SmartResumeTest.kt:151-176`) shares
the repository, probe/download clients, `healLog`, `engineSettings`,
`deviceProfile` (MID), `workerDispatcher`, `hostHistory`, transports, FTP
probe, proxy factory. It does **not** share engine1's `SpeedLimiter`,
`workers` map, or `scope` — each engine owns its own.

### 3.1 The chain, with the silent-drop inventory

`restartModule()` (`EngineImpl.kt:6022`) = `ready.await()` + `runRecoveryStep()`.
`ready` is `scope.async(ioDispatcher)` (`:1535`) — started eagerly at
construction, on `Dispatchers.IO` (`:297`).

Inside `ready`, in order:

1. **Reconcile** — legacy inline path (no Doctor in tests: `doctor == null`,
   `journalSnapshot == null`, so `activeDoctor == null` and
   `runRecoveryStep()` runs). `Recovery.reconcile(liveWorkerIds)` (`Recovery.kt`)
   fetches RUNNING/PAUSED/VERIFYING/PUBLISHING/RETRY_WAIT/REFRESHING_LINK/
   WAITING_NETWORK rows **except** `liveWorkerIds`; QUEUED rows are never
   fetched. For our row: `.part` intact (4 MiB), segments trusted (4 MiB =
   claimed, `bytesDiscarded == 0`), no orphan → `RUNNING → PAUSED`, finding
   `KILLED_RUNNING` (the `wasCrashLeftover && updated.status == PAUSED`
   branch fires before the `VALIDATOR_MISMATCH_PENDING` branch, because the
   row has no validators but was a crash leftover). Writes use `row.copy(...)`,
   so `speedLimitBytesPerSec` survives. `runRecoveryStep()` (`:6086`) passes
   `workers.keys.toSet()` — engine2 has no workers yet, so the row is not
   excluded. **Silent-drop risk:** if the row were not RUNNING here (see §4),
   the finding would be `VALIDATOR_MISMATCH_PENDING` (PAUSED row, no
   validators, nothing discarded) instead of `KILLED_RUNNING`, and
   `killedRunningIds` would be empty — with no log reaching the test.
2. `noteStateChange(force = true)` — no-op in tests (`journalSnapshot == null`
   → immediate return, `:6223-6224`).
3. `resumeIfSpaceAvailableInternal()` (`:5954`) — iterates PAUSED rows with
   `errorReason == "OUT_OF_SPACE"`; our row's `errorReason` is null → skipped.
4. `resumeLimitParked()` (`:2080`) — no-op in tests (`queueCapStore == null`
   → immediate return).
5. `repository.clearRetriedInSession()` — wrapped in `runCatching`; in-memory,
   cannot throw here.
6. **`resumeInterruptedAfterKill(killedRunningIds)`** (`:5998`, called at
   `:1652`): returns early if the list is empty or the DB is unhealthy;
   reads `engineSettings?.smartDownload?.first()` — `FakeEngineSettings`
   defaults it to **true** (`EngineTestFakes.kt:116`, a `StateFlow`, so
   `.first()` returns at once); for each id, re-reads the row and requires
   `status == PAUSED`, then writes `QUEUED`. **Silent-drop risk:** an empty
   `killedRunningIds` (step 1 misclassified) or a non-PAUSED row leaves the
   row PAUSED with no re-drive and no test-visible log.
7. `for (id in republishIds) startWorker(id)` (`:1653`) — empty here (the row
   is not VERIFYING).
8. REFRESHING_LINK loop — empty here.
9. **`promoteAllQueues()`** (`:1675` → `:3168`): `getByStatus(QUEUED)` →
   per `queueId` (`null` = Main) `promoteQueue(null)` (`:3139`):
   `getPromotionSnapshot(null)` (`EngineTestFakes.kt:736` — in-memory filter
   `status == QUEUED && queueId == null`, `runningCount` = RUNNING rows in
   that queue = 0); `effectiveCap = min(queueCap ?: 4, parallelFiles)` =
   `min(4, 3)` = **3** (MID, `DeviceProfile.kt:51`); `liveTransfer` = 0
   (engine2 `workers` empty); `slots = 3`; `QueuePromotion.nextToStart`
   keeps the row (`nextRetryAt` null → due); re-read requires
   `status == QUEUED`, `queueId` match, `nextRetryAt` not in future →
   `startWorker(id)`. **Silent-drop risks:** `slots <= 0` (impossible here:
   runningCount 0, cap 3), a future `nextRetryAt` (null here), a re-read
   status != QUEUED (only another actor could move it — see §4), or
   `getPromotionSnapshot` throwing (in-memory; no throwing path found).
10. Network-policy collectors (`:1680s`) — **not launched**: `networkPolicy`
    is null in the kit, so the `if (networkPolicy != null)` block is skipped
    entirely; `reevaluateNetworkPolicy` never runs.
11. `reactor?.collectIn(scope)` (`:1717`) — **no-op**: `pressureReactor` is
    null in the kit.
12. Device-signals collectors — **not launched**: `deviceSignals` is null in
    the kit.

Then `ready` completes, `restartModule()` runs `runRecoveryStep()` a second
time. The second reconcile excludes the new worker: `startWorker` registers
the handle **synchronously** via `putIfAbsent` (`:3071-3101`) before launching
`runWorker` on `ioDispatcher`, so `workers.keys` already contains the id
(CI-fix-33 guard). `startWorker` returns false only on an unhealthy DB or a
`putIfAbsent` drop (logged A8 — dead in this test, §2).

### 3.2 `runWorker` up to the RUNNING write

`runWorker(id, handle)` (`:3175`), in order:

1. `repository.get(id) ?: return` — row present.
2. Terminal / VERIFYING / REFRESHING_LINK early returns — none apply (QUEUED).
3. **Pressure gate** (`:3218`): `canStartNewDownloads()` (`:1374`) — with
   `deviceSignals == null` both refusal conditions are false → **true**.
   (No thermal collector exists in this wiring to ever flip it.)
4. **Space preflight**: `FakeSpacePreflight` (`EngineTestFakes.kt:1108`) —
   `availableBytes = Long.MAX_VALUE`, `reserveSucceeds = true` → always Ok.
5. `executionHost?.start()` — null.
6. **`transition(row, PROBING)`** (`:3262`) then **`transition(row, RUNNING)`**
   (`:3265`). Both edges are legal (`DownloadStateMachine.kt`: QUEUED →
   PROBING, PROBING → RUNNING). `transition()` (`:8782`) uses the
   status-only write `repository.setStatus` (preserves the cap) and emits
   `StateChanged`. A `null` return (illegal edge) is a **silent return** —
   the worker ends, the row strands in QUEUED/PROBING, the `finally` only
   prunes the bucket, removes the handle, and promotes the queue (which
   finds nothing promotable). The only way the edge is illegal here is if
   the row's status changed between `promoteQueue`'s re-read and this read
   (§4).
7. `nextRetryAt` clear — null for our row, skipped.
8. **Network gate** (`:3300s`): `currentPolicyDecision` (`:1841`) returns
   `Allowed` when `networkPolicy == null`.
9. **Limiter install** (`:3343`):
   `limiter.setDownloadRate(id, repository.get(id)?.speedLimitBytesPerSec)` —
   a fresh row read (see §5).
10. Dispatch: `swDrains.remove(id)` is null (no drain in this test) →
    `repository.getSegments(id)` = 8 segments, `isParallel` true (RANGE, >1
    segment) → `runParallel(row, handle)`.

### 3.3 `runParallel` to the transfer

`runParallel` re-probes once per run because `durable > 0`
(`reProbeForResume` → `reProbeForResumeInner`, `:6315`): the row has no
validators, the re-probe (`range-ok`) returns a strong ETag + Last-Modified
(`FakeHarness.kt:817-818`) → adoption branch (`:6358-6370`, requires the
re-probe to provide ≥1 validator — it does) → `ReprobeDecision.Ok`. Then
`runSegmentWorkers` fans out over the 4 unfinished segments on
`workerDispatcher` (fixed 96-thread pool, MID — `EngineImpl.kt:118`);
each `segmentAttempt` opens its range and reads through
`throttledSource` (`:5323` → `:5272`). The 4 MiB remainder at the shared
512 KiB/s bucket takes ~7 s (§5), so the RUNNING window is seconds wide —
**if** the worker reaches the read loop.

### 3.4 The `ready` catch-all (latent hazard, no trigger found)

`ready` ends in `catch (e: Exception) { reportHealth(DEGRADED,
"RECOVERY_FAILED"); healLog.log(...) }` (`EngineImpl.kt:1744-1750`) — it **swallows** any exception from
steps 1–9 and still completes normally, so `restartModule()` returns and the
test proceeds to an await that can never succeed. A throw between reconcile
and `promoteAllQueues` would strand the row PAUSED/QUEUED with no re-drive
and no test-visible log (the `healLog.log` line goes to the null sink, §2).
No throwing trigger was found on this path with the in-memory fakes
(`noteStateChange` returns early; `resumeIfSpaceAvailableInternal` skips the
row; `resumeLimitParked` returns early; `clearRetriedInSession` is
`runCatching`-wrapped; `resumeInterruptedAfterKill` and `promoteAllQueues`
call only non-throwing in-memory operations on this row shape; the one
throwing call in the window, `DownloadValidation.validate` inside
`repository.update`, already ran successfully on the same row in reconcile).
Recorded as a structural hazard for Lane B to consider hardening (e.g.
re-drive or fail loudly), **not** as the diagnosed cause.

## 4. The two-engine interplay — engine1 REFUTED as an actor

Engine1 (`k().engine`) is alive on the **same** `InMemoryRepository` while
engine2 starts. The dangerous shape would be: engine1 rests the seeded
RUNNING row at PAUSED *before* engine2's reconcile sees it — then engine2's
reconcile finds a PAUSED row, reports `VALIDATOR_MISMATCH_PENDING` (not
`KILLED_RUNNING`, §3.1 step 1), `killedRunningIds` is empty, the row is never
re-queued, and the 30 s await times out with the row sitting PAUSED. The
hypothesis was tested against every live mechanism in engine1:

| Engine1 mechanism | Can it touch the seeded row? | Verdict |
|---|---|---|
| `ready` / Doctor / reconcile | Ran once at kit construction, long before seeding; Doctor runs at startup only (`:1571`); no periodic reconcile exists (no engine-level `while(true)`/timer/`delay` loop in `EngineImpl` — the `while(true)` hits are all inside transfer read loops) | No |
| Network-policy collectors (`reevaluateNetworkPolicy` parks RUNNING rows) | Not launched: `networkPolicy == null` in the kit, so the collector block is skipped; `reevaluateNetworkPolicy` never runs | No |
| Thermal / charging / battery collectors (`resumePressureDeferred`) | Not launched: `deviceSignals == null` in the kit | No |
| Queue reactor (`reactor?.collectIn`) | Null in the kit | No |
| `resumeLimitParked` / `resumeIfSpaceAvailableInternal` | Only run from `startWorker` or `ready`; engine1 starts no worker and its `ready` is long past. `resumeIfSpaceAvailableInternal` also requires `errorReason == "OUT_OF_SPACE"` (ours is null) | No |
| StallWatchdog | Per-worker only (`segmentAttempt`/`downloadAttempt` create it); engine1 has no workers | No |
| Repository observers (`observeAll`) | Read-only flow; nothing in the test collects it | No |
| `setDownloadSpeedLimit` (the one real engine1 touch) | Targeted single-column write (`EngineTestFakes.kt:817-823`); preserves status and every other field | No status effect |

**H2 (engine1 interference) is refuted.** Engine1's only writes after seeding
are the cap write (status-preserving) and nothing else. The sibling leg
passing in 0.123 s on the same run corroborates this: engine1 does not disturb
the seeded row in either leg.

## 5. The cap question — chain verified airtight; missed window refuted as primary

`setDownloadSpeedLimit(id, 512*1024)` (`EngineImpl.kt:2986`) clamps (512 KiB/s ≥
the 1 KiB/s floor) and writes the row column via
`repository.setSpeedLimitBytesPerSec` (`EngineTestFakes.kt:817` — a real
persisting copy+update). The cap survives every later write on the path:
reconcile's `row.copy(status = PAUSED)`, `resumeInterruptedAfterKill`'s
`row.copy(status = QUEUED)`, and `transition()`'s status-only
`repository.setStatus` all preserve it. The worker re-reads it **fresh** at
RUNNING entry (`:3343`) and installs the per-download bucket on **engine2's
own** limiter (`SpeedLimiter.setDownloadRate`, `SpeedLimiter.kt:48` — a new
bucket is created; `TokenBucket` starts full with capacity
`max(rate, 32 KiB)` = 512 KiB, so the first 512 KiB is a free burst and the
remaining ~3.5 MiB is throttled at 512 KiB/s). The bypass cannot fire:
`isBypassed()` requires `fullSpeedWhenAway() && !presence.isPresent` —
`FakeEngineSettings.fullSpeedWhenAway` defaults **false**
(`EngineTestFakes.kt:62`) and the default presence provider is
always-present (`:1310-1312`). Segment reads go through the **shared**
per-download bucket (`ThrottledSource`, post-acquire charging, keyed by
download id — all 4 live segments share it; `streamIntoSegment` wraps at
`:5323`). The global bucket is unlimited (`globalSpeedLimitBps` null,
`EngineTestFakes.kt:52`) but does not unbind the per-download bucket.

**Result: with the cap installed, the RUNNING window is ~7 s, and a 50 ms
poll cannot miss it.** The test comment at `SmartResumeTest.kt:208-217`
describes the *earlier* collapse (an uncap racing the worker's RUNNING-entry
cap read, shrinking the window to ~0.1 s) — that race is closed by leaving
the cap on, since the entry read is causally after the cap write. For the
missed-window hypothesis (H3) to hold, the cap must be defeated; no defeat
path was found in the chain above. H3 is therefore **refuted as the primary
mechanism** — but it stays on the table as a discriminator: it predicts final
status COMPLETED (§7), which the probe will check directly. Note the sibling
leg's 0.123 s total proves the *uncapped* transfer is ~50–100 ms, so **if**
the cap were defeated, the RUNNING window would be that short and a 50 ms
poll could plausibly miss it on phase alignment — which is exactly why the
probe samples the cap column and the server log (§8).

## 6. Ranked hypotheses

### H1 — Strand before the RUNNING write (PRIME SUSPECT)

The row never reaches RUNNING inside 30 s: it ends **QUEUED or PAUSED**
(or, less likely, PROBING), with no worker ever registered (or a worker that
returned silently pre-RUNNING). Every pre-RUNNING silent return in §3.2 is a
candidate drop point, and **none of them re-drives, logs test-visibly, or
emits an event**:

- reconcile misclassifies (PAUSED instead of KILLED_RUNNING) → never
  re-queued (§3.1 step 1);
- `resumeInterruptedAfterKill` skips (empty list / non-PAUSED row) → stays
  PAUSED (§3.1 step 6);
- `promoteQueue` skips (cap / future `nextRetryAt` / re-read mismatch) →
  stays QUEUED (§3.1 step 9);
- `startWorker` drops on `putIfAbsent` → stays QUEUED (only if a handle
  already exists — engine2 is fresh, so this needs a double promotion);
- `runWorker` returns silently pre-RUNNING: pressure gate (passes with kit
  defaults), preflight (always Ok), or `transition` returning null on an
  illegal edge (needs a concurrent status move — no actor found, §4).

**For:** the 30.011 s total with no RUNNING sighting; the cap chain being
airtight (§5) rules out the only fast-exit path; the failure is at the first
await, i.e. before any transfer code runs; a strand before RUNNING is the
only mechanism consistent with all three. **Against:** every step's
preconditions hold with kit defaults when traced statically — no single step
has a *proven* load-sensitive trigger. The trigger is therefore most likely
a scheduling interleaving the static trace cannot see (e.g. the worker
coroutine not yet scheduled when the second reconcile / promotion decisions
are read — the `workers`-map snapshot and the row-status re-reads are not
atomic with each other), or the §3.4 ready-swallow hazard firing on a
throwing path not reachable in the local trace. **This is what the probe
must discriminate** (§8): the sampler shows *where* the timeline stalls
(PAUSED = reconcile/re-queue leg; QUEUED = promotion/start leg; PROBING =
transition leg) and whether a live worker was ever registered.

### H4 — Fast fail to FAILED right after the RUNNING write

The worker writes RUNNING and then fails terminally within milliseconds,
before any 50 ms poll: a throw in the re-probe (`probeFor` throws on
`IOException` → propagates through `runParallel` → `runWorker`'s generic
catch → `WORKER_FAILED` → `failRow`), or a `ReprobeDecision.Terminal`
(`FILE_CHANGED` on a total mismatch, `LINK_EXPIRED`, `PROBE_FAILED`).
**For:** it produces exactly the observed symptom (no RUNNING sighting, 30 s
timeout) with a single fast event. **Against:** the re-probe target is a
localhost `HttpServer` (`FakeHarness.kt:455`, cached pool, freshly created
per test) answering 206 with matching totals — no failure mode is reachable
without a transport throw; a *retryable* probe failure would **not** hide
RUNNING (it cycles RUNNING → RETRY_WAIT → RUNNING via `waitForRetry`,
`:7956`, whose `delayMs` is a no-op in tests, so RUNNING slices recur every
few ms and a 50 ms poll would catch one — and the probe's event collection
would show the cycle). Only a *terminal* failure hides it, and none is
reachable on this input. Ranked second because it needs one unlikely event,
not a systematic strand.

### H3 — Missed RUNNING window (row went RUNNING → COMPLETED before any poll)

**For:** the sibling leg proves the uncapped transfer is ~50–100 ms, and a
sub-50 ms RUNNING window can fall between two 50 ms polls on phase
alignment; the test polls `RUNNING` only, never `COMPLETED`, so a completed
row looks identical to a stranded one to this await. **Against:** §5 — the
cap chain is airtight, so the window should be ~7 s, not ~50 ms; and the
phase math is against a miss even uncapped (the worker cannot finish before
the first poll: it is launched during `ready`, and the re-probe + 4 opens +
4 MiB of socket/disk I/O take longer than the ~10–25 ms from launch to first
poll). Ranked third: possible only if the cap is defeated by a mechanism the
trace missed. **Discriminator:** final status COMPLETED + segment ranges
from 4 MiB in the server log (§7/§8).

### H2 — Engine1 rests the row before engine2's reconcile (REFUTED)

See §4. No mechanism in engine1 can touch the seeded row; the dangerous
shape (PAUSED row → `VALIDATOR_MISMATCH_PENDING` instead of
`KILLED_RUNNING` → empty `killedRunningIds`) is real as a *shape* but has no
actor. Do not pursue.

### H5 — The poll itself was starved (REFUTED)

`awaitStatus` (`SmartResumeTest.kt:65-76`) polls `repository.get(id)` every
50 ms inside `withTimeout(30_000)`. The timeout fired at exactly 30.011 s,
which proves the runBlocking event loop ran on schedule (~600 iterations);
a starved poll loop could not fire its own timeout on time. The repository
read is a synchronized in-memory map get; it cannot block for 30 s.

### H6 — Worker stuck between the RUNNING write and the transfer (REFUTED)

Any stall after the RUNNING write (re-probe wait, host gate, segment-open
stall, throttle wait) leaves the row **RUNNING**, which the poll would see.
`awaitHostGate` (`:6583`) is a no-op here (per-engine registry, fresh for
engine2; and it uses the injected no-op `delayMs` anyway). A stuck worker
cannot hide a RUNNING row.

## 7. Predicted final status per hypothesis (what the probe must report)

| Hypothesis | Final status at the 30 s timeout | `downloadedBytes` | Server log | Live worker ever? | Distinguishing observable |
|---|---|---|---|---|---|
| H1 strand, reconcile/re-queue leg | PAUSED | 4 MiB | probe only (none) or nothing | never (`hasLiveWorker` false throughout) | Timeline stalls at PAUSED; no `StateChanged(QUEUED)` event; `killedRunningIds` empty (visible via the `KILLED_RUNNING` HealLog line — needs the recorder) |
| H1 strand, promotion/start leg | QUEUED | 4 MiB | none | never, or briefly true then false with no RUNNING | Timeline stalls at QUEUED; `StateChanged(QUEUED)` present, no PROBING/RUNNING after it |
| H1 strand, transition leg | PROBING (or QUEUED) | 4 MiB | none | briefly true | Timeline shows PROBING with a live worker that then vanishes |
| H4 fast fail | FAILED | 4 MiB (or partial) | re-probe only, maybe partial segment ranges | briefly true | `errorReason` set (`WORKER_FAILED` / `FILE_CHANGED` / `PROBE_FAILED` …); `WORKER_FAILED` diagnostic; `EpisodeExhausted`/`StateChanged(FAILED)` events |
| H3 missed window | COMPLETED | 8 MiB | re-probe + 4 segment ranges from 4 MiB | true, then false after completion | COMPLETED + hash-matching bytes; cap column in the timeline shows whether the cap was installed (524288) or lost (null) |
| Retry-cycle (ruled out as a hider, but observable) | RETRY_WAIT / RUNNING cycling | 4 MiB+ | repeated re-probes | true intermittently | `StateChanged(RETRY_WAIT)` + `RetryScheduled` events recurring in the event list |

## 8. Probe test (diagnosis only, in the tree)

**File:** `core-engine/src/test/java/com/dreamsofts/neodm/engine/SmartResumeProbeTest.kt`
— test `` `probe first restartModule await RUNNING timeline` `` (only test in
the file). `SmartResumeTest.kt` is **untouched**. No product code changed.

**What it does:** reproduces the *exact* failing sequence — same seed
(RUNNING row, 4 MiB durable, 8×1 MiB segments), same cap
(`setDownloadSpeedLimit(id, 512*1024)` on engine1), same `buildEngine2`,
same first `restartModule()`, same 30 s RUNNING await — but with
instrumentation, and it stops at the first leg (the original test never
reached the second restart, so neither does the probe):

- **A `logcatRecorder`** passed to `EngineTestKit` (the fix for §2): every
  HealLog diagnostic from both engines is captured into a list. This is
  what makes the Fix-5 `Delayed restart` lines and the A/B/C lines visible
  in the CI XML for the first time on this test.
- **`engine2.observe(id)` event collection** (launched before
  `restartModule`): every `StateChanged` / `EpisodeExhausted` /
  `PressureDeferred` / `RetryScheduled` / `RecoveryReport` event with a
  millisecond timestamp. Events are collected, not sampled — a fast
  RUNNING → RETRY_WAIT cycle that the sampler misses still appears here.
- **A 100 ms sampler** (repository status + `downloadedBytes` +
  `speedLimitBytesPerSec` + `hasLiveWorker(id)` on **both** engines — the
  `internal` probe at `EngineImpl.kt:1513`). The cap column proves whether
  the cap survived reconcile; the `liveW1` column re-tests H2 at runtime;
  the `liveW2` column shows whether a worker was ever registered.
- **The server request log** (ranges fetched, in order) and the **final row**
  (status, `errorReason`, `downloadedBytes`, cap).
- **Everything is printed to stdout** (one `SMART-RESUME-PROBE` block), so it
  lands in the CI test XML `<system-out>` — the exact evidence §0.1 was
  missing.
- The await is `withTimeoutOrNull(30_000)` (non-throwing) so the probe
  **always prints**, pass or fail. It asserts `sawRunning` with the **whole
  timeline embedded in the failure message**, so a CI failure is
  self-diagnosing even if stdout is lost.

**How to read the output** (decision table — see §7 for the full form):

- `final status=COMPLETED` + ranges from `bytes=4194304-` → **H3**: the cap
  was defeated; check the sampled `cap=` column (null = lost in reconcile/
  transition; 524288 = installed but not enforced — then the limiter/bucket
  is the suspect, and Lane B looks at `ThrottledSource`/`TokenBucket`, not
  at startup).
- `final status=PAUSED` + timeline stalls at PAUSED + no QUEUED event →
  **H1 reconcile/re-queue leg**: `killedRunningIds` was empty. Check the
  captured diagnostics for the `RECOVERY_*` finding line (KILLED_RUNNING vs
  VALIDATOR_MISMATCH_PENDING) — that names the misclassification.
- `final status=QUEUED` + timeline stalls at QUEUED → **H1 promotion/start
  leg**: check `liveW2` (never true = promotion never started it; briefly
  true = `startWorker` dropped or `runWorker` returned pre-RUNNING) and the
  diagnostics for a `Start dropped` (A8) line.
- `final status=FAILED` + `errorReason` → **H4**: the `WORKER_FAILED`
  diagnostic + the event list give the cause; the server log shows how far
  the re-probe / transfer got.
- `firstRunningAtMs` late (seconds after `restartModule` returned) → a
  startup **scheduling** delay under load (worker/I-O dispatcher queueing),
  not a logic strand — the fix is a longer/broader await or an
  eager-start, not a state-machine change.
- `liveW1=true` at any point → **H2 is NOT refuted after all** (engine1 did
  start a worker) — re-open §4 with the timeline as evidence.
- Probe **passes** (RUNNING seen): the timeline still discriminates — a
  first-RUNNING sighting within ~100 ms of `restartModule` returning with
  a 7 s window supports the cap working and the flake being a rare
  scheduling phase; a first sighting after seconds supports a load
  scheduling delay. Report the timeline either way.

**Compile verification (subagent, kotlinc only):** kotlinc 2.4.21
(`kotlin-compiler-embeddable-2.4.21.jar` from the Gradle cache) against the
parent's already-compiled Gradle classes — **exit 0**, warnings only
(kotlin-home stdlib notices). Script: `/tmp/cifix40-compile.sh`
(ephemeral; assembles the classpath from
`core-engine/build/intermediates/built_in_kotlinc/{debug,debugUnitTest}` +
`core-{data,network,runtime}` main classes + `android-36/android.jar` +
kotlin-stdlib / coroutines / junit / okhttp-jvm / okio-jvm / annotations
jars). The parent runs the Gradle test — this check is type-checking only
and does not execute the probe.

## 9. Parent run spec (parent runs; subagent cannot run Gradle)

Run the probe together with the original failing test, on the current tree,
twice (a race that flips between runs is itself evidence):

```
./gradlew :core-engine:testDebugUnitTest \
  --tests "com.dreamsofts.neodm.engine.SmartResumeProbeTest" \
  --tests "com.dreamsofts.neodm.engine.SmartResumeTest"
```

Then fetch the CI test XML for `SmartResumeProbeTest` and read the
`SMART-RESUME-PROBE` block from `<system-out>` (or the assertion message on
failure). Apply the §8 decision table. **Do not** implement a product fix
from the static trace alone — H1's trigger is unproven, and a fix aimed at
the wrong leg (as Fix 5 was) wastes a CI cycle. Lane B starts from the
probe's timeline.

## 10. Verified from disk vs inferred (Lane A)

**Verified from disk:** the CI XML (5 tests / 1 failure / 30.011 s /
stack at `SmartResumeTest.kt:206` / empty system-out); the CI job log
(524 tests, 1 failed, 67 skipped; BUILD FAILED in 10m 26s; the file is
plain text despite the `.zip` name); every file:line citation in §3–§5
(read from the current tree); `HealLog.logDiagnostic` dropping on a null
recorder and `HealLog.log` dropping on a null sink; the kit's null defaults
(`logcatRecorder`, `healLogSink`, `networkPolicy`, `deviceSignals`,
`pressureReactor`); `FakeEngineSettings` defaults (smartDownload true,
global cap null, fullSpeedWhenAway false, chargingOnly false);
`InMemoryRepository.setSpeedLimitBytesPerSec` persisting the cap;
`getPromotionSnapshot` / `getByStatus` filters; the state machine's
QUEUED → PROBING → RUNNING edges; the cap chain through
`SpeedLimiter`/`TokenBucket`/`ThrottledSource`; the sibling leg passing in
0.123 s on the same CI run; the probe test compiling under kotlinc 2.4.21
(exit 0).

**Inferred (marked in the text):** the H1 ranking itself — the strand is the
only mechanism consistent with all the evidence, but its exact trigger
interleaving is unproven and is what the probe exists to find; the §3.4
ready-swallow hazard has no throwing trigger on this path; the phase math
in §5/H3 is an estimate from the sibling's 0.123 s total, not a measured
RUNNING-window duration (the probe measures it). The probe's timeline is
the evidence that will convert H1 from prime suspect to proven cause (or
refute it in favour of H3/H4).

## Parent probe runs (2026-12-05 13:15–13:27 PKT)

- Probe + SmartResumeTest run **twice locally, both green**: SmartResumeTest 5/0, SmartResumeProbeTest 1/0 (run 1: 1.83 s; run 2: 1.91 s, forced with `cleanTestDebugUnitTest` after an up-to-date no-op). Local probe block: RUNNING at +209 ms, 4 segments fanned out, cap 524288 installed, all HealLog diagnostics captured (the recorder fix works).
- **Local runs do NOT discriminate** — the stall only manifests under CI load, so the probe must run where the failure happens.
- **PUSHED 13:27 PKT: commit 66163dc4a0b18fe1dbbbe9a3de09e959b47ae5de** (probe test only, no product code — CI-fix-36 precedent). CI auto-running; fetch the probe XML from the test-reports artifact (SmartResumeProbeTest `<system-out>`, `SMART-RESUME-PROBE` block) and apply the §7 decision table, then spawn Lane B (structural fix) from that output. No E2E (owner stopped it 10:13 PKT).

## PROBE RESULT — CI run 47499495974 (2026-12-05 13:50 PKT) — H4 PROVEN, ROOT CAUSE CAPTURED

- CI: **525 tests, 1 failed, 67 skipped** — the ONLY failure is the probe itself (`SmartResumeProbeTest > probe first restartModule await RUNNING timeline`, AssertionError at :189). **SmartResumeTest PASSED on this run** (the race is intermittent — the probe's instrumentation does not cause it; the same sequence fails sometimes and passes sometimes under load).
- Probe XML (`~/workspace/cifix40-probe-artifact/`, artifact 15924213596, `TEST-com.dreamsofts.neodm.engine.SmartResumeProbeTest.xml`): `final status=FAILED errorReason=WORKER_FAILED downloaded=4194304/8388608 cap=524288`. Timeline: status=FAILED from the FIRST sample at +29 ms — the row failed DURING `restartModule()` itself, before any sampler tick. Only ONE observe event: `StateChanged(status=FAILED, reason=WORKER_FAILED)` at +29 ms — no QUEUED, no PROBING, no RUNNING. Server log EMPTY (zero requests — failed before any network I/O).
- **Smoking gun (HealLog, logcatRecorder):** `NeoDM/worker | reason=WORKER_FAILED exception=NullPointerException: Parameter specified as non-null is null: method kotlin.collections.CollectionsKt___CollectionsKt.contains, parameter <this>` — a `contains()` call on a NULL collection on the restart/reconcile/resume path.
- This explains BOTH earlier CI timeouts (b4bbf3dd + b2641384): the row fails fast to FAILED in ~30 ms, so the first RUNNING await times out after 30 s. NOT a slow worker, NOT the 120 s bound, NOT Fix 5's chain — a real NPE product bug that only manifests under CI load/timing.
- Lane B must find the exact `contains` call site (search all `contains(` on the restart path: reconcile → `resumeInterruptedAfterKill` → `promoteAllQueues` → `startWorker` → `runWorker`), fix the null collection at its ROOT (initialise / guard / fix the race that leaves it null — do NOT just catch the NPE), sweep for the same shape elsewhere, and add a regression test that forces the interleaving deterministically.

## Lane B-B — sibling sweep (2026-12-05 14:13–15:00 PKT)

**Verdict: NO same-shape sibling found.** No product code changed, no
regression test added (there is nothing to fix — a test for a site that
does not exist would be theater). The tree is untouched except this
section. No kotlinc run was needed: zero files changed, so there is
nothing to type-check (the parent runs the Gradle gate on Lane A's fix).

### 0. The message-shape filter (why most sites are excluded by the message itself)

The NPE names `kotlin.collections.CollectionsKt___CollectionsKt.contains,
parameter <this>` — Kotlin's intrinsic null check at the entry of the
stdlib **extension** `fun <T> Iterable<T>.contains(element: T)`. That
pins the call site to exactly two shapes:

- **(a)** a direct `in` / `.contains(` whose receiver's **static type is
  `Iterable<T>`** (or a type variable bounded by `Iterable`); or
- **(b)** a stdlib function that internally calls `Iterable.contains` on
  one of its `Iterable` parameters — `removeAll(elements: Iterable)`,
  `retainAll(elements: Iterable)`, `minus(elements: Iterable)`,
  `intersect(other: Iterable)`, `subtract(other: Iterable)`,
  `containsAll(elements: Iterable)` — where the **argument** is null at
  runtime.

A receiver statically typed `Set` / `List` / `Collection` dispatches to
the **interface member** `contains`, and a null there throws the JVM's
`Cannot invoke "java.util.Set.contains(Object)"…` — a different message.
So every member-contains site is excluded by the message alone, and the
sweep only had to chase (a) and (b). Both inventories below came back
empty for the swept paths.

### 1. Exhaustive inventories (all verified from disk, this tree)

- **`.contains(` in main sources** (`core-engine`, `core-data`,
  `core-network`, `core-runtime`): **24 hits** — all `String.contains`
  (literals or `?.`-guarded) or Set-member calls on non-null
  inline-initialised sets (`pressureDeferredIds`, `refreshedIds`,
  `allowed[from]?.contains(to)` with a safe call). **Zero** Iterable
  receivers.
- **`in` operator in main sources** (same four modules, comments /
  `for`-loops excluded): **30 sites**, every RHS resolved to a type —
  `Set` / `List` / `String` / `IntRange` / `LongRange` / literal, or a
  null-guarded nullable (`BranchQuery` `statuses: Set<DownloadStatus>?`,
  guarded by `isNullOrEmpty()` before the filter). **Zero**
  Iterable-typed RHS.
- **Set-ops with a collection argument, all modules' main sources**:
  only 3 — `DownloadsListViewModel.branchStatuses:578`
  (`branchSet.intersect(filterSet)`), `NeoViewModel:108,117`
  (`pressureKeys - toastedPressureKeys`, `retainAll(pressureKeys)`),
  `WebRtcPermissionsModel:58` (`containsAll`, Set **member**). See §3 —
  all three are provably non-null and UI-layer, none reachable from
  `runWorker`.
- **Operator `-` on collections**: only the NeoViewModel minus above and
  `LinkHealthStore:70` (`Map.minus(key)` — single-key, no Iterable
  argument, and the store has no caller in `core-engine`). All other 70
  `ident - ident` lines are Long arithmetic.
- **`Iterable<` declarations: zero** in main + test sources of the four
  modules; zero generic `T : Iterable` bounds; zero `as Iterable` casts;
  zero `.java` files in those modules (no Java caller of
  `CollectionsKt.contains` exists); zero custom `operator fun contains`.
- **Platform-type collection sources**: `getStringSet` /
  `getStringArrayListExtra` — only `EngineSettings` folder history
  (`preferences[FOLDER_HISTORY_KEY]?.toList().orEmpty()`, null-safe) and
  `MainActivity` voice results (`matches?.firstOrNull()`), both UI-only,
  neither `contains`/`in` on a collection.

### 2. Per-path verdict table

| Path | Candidates checked | Verdict |
|---|---|---|
| `resume()` (`EngineImpl.kt:2755`) | `workers.containsKey` (Map member, `ConcurrentHashMap` field `:1218`), `refreshJobs.remove`, `resumeJobs`/`resumeAttempts` (`:1798`/`:1807`, `ConcurrentHashMap`), `clearStaleWorkerHandle`, `startWorker` — no `contains`/`in`/set-op on a collection | Clean |
| `forceStart()` (`:2853`) | Same shape as `resume()` (same map ops + `startWorker`) | Clean |
| `resumeAfterRefresh()` (`:6812`) | `transition()` + `clearStaleWorkerHandle` + `startWorker` only | Clean |
| `scheduleResume()` (`:2116`) | `resumeJobs[id]?.cancel()`, `resumeAttempts[id]`, `resumeJobs.remove(id, Job)` — Map ops only | Clean |
| `resumePressureDeferred()` (`:1411`) + `redrivePressureDeferred()` (`:1465`) | `pressureDeferredIds.toList()`/`.remove(id)` (`newKeySet` `:1350`, never reassigned), `workers.containsKey`, `promoteQueue`/`startWorker` | Clean |
| Retry path: `waitForRetry()` (`:7956`), `handleEpisodeExhausted()` (`:7096`) | `workers[id]` Map access, `currentPolicyDecision` (no `contains`/`in` in `NetworkPolicy.kt`), `startWorker`, `clearStaleWorkerHandle`; `handleProbeFailure` uses only `String.startsWith` | Clean |
| `restartDownload()` (`:7877`) | `getSegments` + `segments.associate { it.id to 0L }` (Map build, no `contains`), `updateSegment` | Clean |
| `reProbeForResume()` (`:6293`) / `reProbeForResumeInner()` (`:6315`) | `refreshedIds.contains(row.id)` (Set member, `newKeySet` `:1253`), `awaitHostGate`, `probeFor` → `transportFor` `:638` | Clean |
| `runParallel()` (`:4111`) pre-first-request | `getSegments` (List) + `sumOf`, `reProbeForResume`, `runSegmentWorkers` preamble (`filter`/`sumOf`/`Channel`/`mutableListOf`, `hostHistory.knownLimit` = DAO read, no `contains`), `SegmentPlanner.plan` (`map`/`filter`/`minWithOrNull`) — **no `contains`/`in`/set-op call site at all** | Clean |
| `runSingleStream()` (`:3816`) pre-first-request | `trustedOffset` (`minOf`), `probeFor` (first HTTP request), `refreshedIds.contains(id)` (Set member); `tryUpgradeStreamToParallel` (`:7023`): `plan`/`map`, `replaceSegments` | Clean |
| `transportFor()` (`:610–641`), esp. `:638` `scheme in it.schemes` | `Transport.schemes: Set<String>` (`Transport.kt:31`) — **member** contains, so it cannot produce the observed message. Test transports are the FTP/FTPS adapters over `setOf("ftp")`/`setOf("ftps")` literals (`EngineTestKit.kt:262`, `FtpTransport.kt:47`, `FtpsTransport.kt:46`); HTTP falls through to the singleton `httpTransport` (`setOf("http", "https")`, `HttpTransport.kt:31`). No in-tree implementation can return null | Clean |
| `Recovery.reconcile()` (`Recovery.kt:99–109`) | `it.id !in liveWorkerIds` — param `liveWorkerIds: Set<Long>` (default `emptySet()`), member contains; callers pass `workers.keys.toSet()` (`runRecoveryStep`) or the default. Per-row `try/catch` isolation; `clampSegments` uses only `minOf`/`coerceAtLeast` + Map puts | Clean |
| `promoteQueue()` (`:3139`) / `promoteAllQueues()` (`:3168`) | `workers.keys.count { … }`, `QueuePromotion.nextToStart` (`sortedWith`/`filter`/`take`/`map` — no `contains`, `QueuePromotion.kt` read whole), `queued.map { it.queueId }.distinct()` | Clean |
| `startWorker()` (`:3071`) | `workers.putIfAbsent` (`ConcurrentHashMap`), `scope.launch { runWorker }` — the launch itself is outside this lane's scope (Lane A) | Clean |
| `:core-data` — `DownloadEntity` / `SegmentEntity` / `ResumeRecord` / `ResumeStore` | **No collection-typed fields exist**: all scalars/`String?`/enums; `ResumeRecord` ranges + temp paths are JSON `String`s (`rangesJson`, `tempPathsJson`). Room therefore cannot leave a collection field null. `BranchQuery.applyInMemory` `statuses` is null-guarded; DAO `getByStatuses(List)` is called only with `listOf(…)` literals (`Recovery.kt:99`, `EngineImpl.kt:6227`); `getPartPaths(): Set<String>` (`DownloadRepository.kt:56`) | Clean |
| `:core-network` — probe/transport pre-transfer | `OkHttpProbeClient:78` `status in REDIRECT_STATUSES` (`setOf` constant `:262`), `:167` `?.contains("chunked") == true` (String, safe-called); `FtpTransport` only `Long.minus`; `ProxySupport` only `String.contains`; `TokenBucket`/`SpeedLimiter`/`HealLog` — no `contains`/`in`/set-op in code (doc-comment hits only) | Clean |
| `:core-runtime` — `Supervisor.kt` | `:199` `moduleId in it.dependsOn` — `dependsOn: List<String>` (`ModuleDescriptor.kt:11`), member contains. `:205` `failureTimesMs.removeAll { now - it > … }` — **predicate** overload (no Iterable argument, no internal `contains`); receiver is an inline-initialised `mutableListOf()` field (`Supervisor.kt:67`, `val`, never reassigned). `SafeMode:204` `it in sinceMs..nowMs` — `LongRange` | Clean |
| Test fakes on the path (`EngineTestFakes.kt`, `EngineTestKit.kt`, `FakeHarness.kt`) | `InMemoryRepository.getByStatuses/getHistoryByStatuses/getByQueueAndStatuses`: `it.status in statuses` with `statuses: List<DownloadStatus>` (non-null param, List member); `getPartPaths()` builds a fresh `toSet()`; `FakeHarness` only `',' in spec` (String) and `flipAt in start..end` (LongRange). No fake returns null for a non-null collection type | Clean |

Re-checked (not re-done) from the task's ruled-out list, all confirmed
in this tree: `pressureDeferredIds` / `refreshedIds`
(`ConcurrentHashMap.newKeySet`, inline init, never reassigned);
`DownloadStateMachine.allowed: Map<DownloadStatus, Set<DownloadStatus>> =
mapOf(…)` (`:48`) with the `:73` safe call; `networkWaitReasons =
setOf(…)` (`:1810`, literal — `:3298` `row.errorReason in …` is member
contains and a null *element* is legal for `HashSet.contains`);
`swDrains` / `resumeAttempts` / `workers` / `refreshJobs` /
`segmentHandles` / `resumeJobs` (all `ConcurrentHashMap`, inline init);
`Recovery` `!in liveWorkerIds` (above).

### 3. Same-shape patterns found OFF-path (no fix — provably safe, unreachable from `runWorker`)

These are the only (b)-family calls in the whole project, and both are
UI-layer with provably non-null arguments:

- `DownloadsListViewModel.branchStatuses:578` —
  `branchSet.intersect(filterSet)`. `intersect` internally calls
  `Iterable.contains` on its argument, so this *is* the shape in the
  abstract — but both operands are `Set<DownloadStatus>?` null-checked
  by the enclosing `when` (null → returned early; the `else` branch
  smart-casts both non-null), and every value comes from a `when` over
  enums returning null or `setOf(…)` / `NON_TERMINAL` / `TERMINAL`
  constants. No platform type, no unsafe cast, no race (local vals).
  A list-filter ViewModel; never constructed in engine tests, never
  called from `runWorker`.
- `NeoViewModel:108,117` — `pressureKeys - toastedPressureKeys`
  (`minus(elements: Iterable)` → `filterNot { it in elements }`) and
  `toastedPressureKeys.retainAll(pressureKeys)`.
  `pressureKeys` is a locally built `.toSet()`; `toastedPressureKeys`
  is a `mutableSetOf<Triple<…>>()` field (`NeoViewModel.kt:84`, `val`,
  never reassigned). Both non-null by construction. Toast logic in the
  app ViewModel; not on any restart/resume path.

For completeness, the `fulguris-core` `.contains(` hits were also
reviewed: `UrlUtils:199` `GENERIC_CONTENT_TYPES` is an `arrayOf(…)` literal
(`ArraysKt.contains`, not the shape); `WebPageClient:884,1065`
`sslErrorUrls` is an `arrayListOf<String>()` (List member);
`JsBridge:470` `ddosNotifiedUrls` is a `mutableSetOf<String>()` (Set
member). All browser-UI code, none reachable from `runWorker`.

### 4. Boundary note for Lane A (what this sweep narrows)

The throw is inside `runWorker`'s `catch (e: Exception)` — the only
`WORKER_FAILED` emitter (`EngineImpl.kt:3501–3526`) — before any HTTP
request (server log empty) and with no PROBING/RUNNING event observed, so
it sits in the pre-dispatch window Lane A owns, or in the
post-RUNNING-write pre-request sliver (network gate `:3300s`, limiter
install `:3343`). Every direct `contains`-site in that window is member
dispatch (`pressureDeferredIds.contains`, `row.errorReason in
networkWaitReasons`, `allowed[from]?.contains(to)` safe-called,
`refreshJobs`/`workers.containsKey`) — excluded by the message shape.
Since this sweep proves no (a)- or (b)-family call exists anywhere
outside that window, the prime site must be one of: (i) a stdlib call
inside the pre-dispatch window that funnels into `Iterable.contains`
through a generic helper or a library function this grep family missed;
(ii) a platform-type `Iterable` (Java/Android API) flowing into an
`in`/set-op; or (iii) the message naming the extension through a type
variable erased to `Iterable` in a dependency. Note also that in the
probe sequence the alternate entries swept in §2 (`resume()`,
`forceStart()`, `scheduleResume()`, …) were never called — only
`restartModule()` → `ready()` → reconcile → `resumeInterruptedAfterKill`
→ `promoteAllQueues` → `startWorker` → `runWorker` ran — so the
sweep's clean verdicts on those entries are by inspection, while the
startup chain itself is clean by inspection *and* by the probe's
evidence (the row reached a worker: it FAILED, it did not strand).

## Lane B-A — root cause + fix (2026-12-05 14:13–15:05 PKT)

### 0. Exact call site

`core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt:3298`
(pre-fix numbering), in `runWorker`, after the PROBING/RUNNING
transitions and the network gate, before the limiter install and the
dispatch log (`:3478`):

```kotlin
if (row.errorReason in networkWaitReasons) {
    row = row.copy(errorReason = null, updatedAt = nowMs())
    repository.update(row)
}
```

The receiver `networkWaitReasons` was **null at runtime**. The NPE's
message names the stdlib extension
`kotlin.collections.CollectionsKt___CollectionsKt.contains, parameter
<this>` — and the compiled bytecode proves why: kotlinc 2.4.21 emits
this `in` as `CollectionsKt.contains((Iterable) networkWaitReasons,
row.errorReason)` (a `checkcast` to `Iterable`, then the static
extension call), NOT the `Set.contains` member call. A null field
therefore trips the extension's own intrinsic null check, with
exactly the CI message. (This corrects Lane B-B §2, which excluded
`:3298` as "member contains" — the bytecode says otherwise.)

### 1. Why it is null under load — the `ready`-during-construction race

Kotlin runs property initializers in declaration order, and `ready`
was an **eager** async started in its own initializer:

```kotlin
// :1535 (pre-fix)
private val ready = scope.async(ioDispatcher) { /* reconcile → resume → promote → startWorker → runWorker */ }
```

`scope.async` starts eagerly: the block is dispatched to
`ioDispatcher` the moment the initializer runs — i.e. DURING
construction, while the constructing thread is still executing the
field initializers declared after it. The startup chain reads these
post-`ready` fields (pre-fix numbers):

| Field | Declared | First read on the startup path |
|---|---|---|
| `wifiOnlyGlobal` / `allowMeteredGlobal` / `stopOnRoaming` | :1765 / :1773 / :1788 | `currentPolicyDecision` (only when a `networkPolicy` is wired — null in this test, non-null in production, so the same shape exists there) |
| `resumeJobs` | :1798 | resume paths |
| `resumeAttempts` | :1807 | `runWorker` `:3302` (`resumeAttempts.remove(id)`) |
| `networkWaitReasons` | :1810 | `runWorker` `:3298` — the NPE site |

Under load the IO-dispatcher thread runs the whole chain
(reconcile → `resumeInterruptedAfterKill` → `promoteAllQueues` →
`startWorker` → `runWorker`) before the constructing thread reaches
the `:1810` initializer, so `networkWaitReasons` still holds its JVM
default (`null`) when `:3298` reads it. Locally (unloaded) the
constructor always wins the race, which is why the probe passed twice
locally and SmartResumeTest passed locally 5/0 — and why the failure
is intermittent on CI (SmartResumeTest passed on run 47499495974
while the probe failed on the same run).

Two consequences that reconcile the probe evidence: (a) the row HAD
reached RUNNING before failing — the transitions (`:3262`/`:3265`)
precede `:3298`, and my repro shows `RUNNING` at +264 ms then
`FAILED` at +365 ms. The CI probe's "no QUEUED/PROBING/RUNNING event"
is an observation artifact, not a fact: `observe(id)` first emits the
current row state, and the `events` SharedFlow has `replay = 0`, so
transitions emitted before the probe's collector subscribed are lost;
the sampler's first tick (+29 ms) came after the whole chain had
already run. (b) The dispatch log (`:3478`) and SW-drain log (`:3443`)
never ran because `:3298` precedes them; the server log is empty
because no network I/O happens before `:3298`.

### 2. Reproduction (standalone JUnit, no Gradle — subagents cannot run it)

A shadow-compiled `EngineImpl` (only change: `e.printStackTrace()`
in `runWorker`'s catch) run under CPU load reproduced the exact CI
NPE 11 times in 74 probe iterations (~15%), including one
verbatim CI-signature failure (30 s RUNNING timeout, final
`FAILED` / `WORKER_FAILED`). The captured stack:

```
java.lang.NullPointerException: Parameter specified as non-null is null:
  method kotlin.collections.CollectionsKt___CollectionsKt.contains, parameter <this>
    at kotlin.collections.CollectionsKt___CollectionsKt.contains(_Collections.kt)
    at com.dreamsofts.neodm.engine.EngineImpl.runWorker(EngineImpl.kt:3298)
    at com.dreamsofts.neodm.engine.EngineImpl$startWorker$2.invokeSuspend(EngineImpl.kt:3100)
```

### 3. Fix (root, not a field move)

`EngineImpl.kt` (`ready` declaration, now `:1559`; `Deferred` import
added; one extra closing brace for the lazy block):

```kotlin
private val ready: Deferred<Unit> by lazy {
    scope.async(ioDispatcher) { /* …unchanged body… */ }
}
```

`ready` now starts on the first `ready.await()` — always after
construction, when every field is initialized. Moving
`networkWaitReasons` above `ready` was rejected: it would only move
the crash four lines down to `resumeAttempts.remove(id)` (`:3302`,
pre-fix), and the policy flags would still be exposed whenever a
`networkPolicy` is wired. Only removing the race closes the whole
class (present fields and any future field added after `ready`).

Safety of the change: every public entry point awaits `ready` first
(`awaitReady`, `enqueue`, `pause`, `resume`, `cancel`,
`restartModule`, …), and production awaits it at startup
(`DownloadService.awaitReady`, supervisor `restartModule`), so no
caller can observe the delay; no code reads `ready` without awaiting
it (no `isCompleted` / `start()` uses). Tests likewise all
`awaitReady()` / `restartModule()` before asserting.

### 4. Regression test — deterministic, no timing luck

New file
`core-engine/src/test/java/com/dreamsofts/neodm/engine/ReadyInitRaceTest.kt`
— `constructing engine2 must not run startup before ready is awaited`.
It replays the exact probe sequence (same seed, same cap, same
second-engine restart leg) with `ioDispatcher =
Dispatchers.Unconfined`: an `async`/`launch(Unconfined)` starts
executing IMMEDIATELY on the calling thread until its first
suspension, so on the unfixed code the whole startup chain runs
INLINE inside the `EngineImpl(...)` constructor call, while
`networkWaitReasons` is still uninitialized. Two phases:

- **Phase 1 (the invariant):** right after construction, with no
  await/restart yet, the row must still be RUNNING. On unfixed code
  it is already `FAILED` / `WORKER_FAILED` — the constructor itself
  failed it.
- **Phase 2 (the leg still works):** a second engine built with the
  default dispatcher over the same repository/scope must reach
  RUNNING within 10 s. (Phase 2 cannot run on the Unconfined engine:
  its worker runs inline inside `restartModule()`, so a fast-failing
  worker can pass through RUNNING before the test thread can poll it;
  the dormant Unconfined engine's lazy `ready` was never started, so
  it cannot interfere.)

`SmartResumeProbeTest` is KEPT in the tree (diagnostic record of the
CI probe, unchanged).

### 5. Verification (kotlinc only; the parent runs Gradle)

- Fixed `EngineImpl.kt` compiles under kotlinc 2.4.21 (exit 0,
  `-module-name core_engine`, friend paths); the compiled class
  shows `ready$delegate` (`Lazy`) + `getReady()`. New test compiles
  exit 0.
- New test vs the **prebuilt (unfixed)** classes: FAILS
  deterministically in 0.79 s — `row moved to FAILED
  err=WORKER_FAILED during construction, expected:<RUNNING> but
  was:<FAILED>`.
- New test vs the **fixed** classes: PASSES 2/2.
- `SmartResumeProbeTest` vs the fixed classes: PASSES.
- `SmartResumeTest` vs the fixed classes, standalone: 2/5 fail — both
  legs that require byte transfer, both `TimeoutCancellationException`
  waiting for COMPLETED (180 s / 120 s), ZERO `WORKER_FAILED`
  mentions. Cause is the standalone sandbox, not the fix: exec-launched
  JVMs cannot open TCP to the harness server (NetCheck: plain
  `URLConnection` code=-1, OkHttp `ProtocolException: … Other TCP
  connections is turned off …`), so no transfer can ever complete
  there; the first RUNNING await (the CI failure point) passed in both
  legs. The parent's Gradle run is the arbiter for SmartResumeTest.
  Unfixed-classes comparison run (same standalone harness): the SAME
  2 legs fail the SAME way (COMPLETED timeouts 180 s / 120 s, zero
  `WORKER_FAILED`) — the failures are identical with and without the
  fix, i.e. purely the sandbox TCP block.

### 6. Ruled out (one line each)

- `.contains(` inventory across `core-engine`/`core-data`/`core-network`/`core-runtime` main sources: only `String.contains` (safe), `pressureDeferredIds.contains` (`:1507`/`:3227`, non-null `newKeySet`), `refreshedIds.contains` (non-null `newKeySet`, refresh paths never run here — server log empty), `allowed[from]?.contains(to)` (safe call, non-null map) — none is the site; the site is the `in` operator, which the compiler lowers to the stdlib extension (see §0).
- `networkWaitReasons` (`:1810`, `setOf` literal) — non-null BY CONSTRUCTION, null only via the construction race (§1); not a missing initializer.
- `swDrains` (`:1232`, non-null `ConcurrentHashMap`) / `resumeAttempts` (`:1807`, same) / `refreshJobs` / `workers` / `segmentHandles` / `resumeJobs` — all non-null concurrent maps; `resumeAttempts` would have been the NEXT crash, not this one.
- `reportHealth` / `healthBus` (`DefaultHealthBus.report` catches internally, `reportHealth` catches again) — cannot surface an NPE to `runWorker`'s catch.
- `HealLog.log` / `logDiagnostic` — both catch `Exception` internally, never throw.
- `SpeedLimiter.setDownloadRate` / `TokenBucket` — `ConcurrentHashMap.compute` + arithmetic, no `contains`.
- `FakeSpacePreflight` — pure arithmetic / Boolean field, no `contains`.
- `DownloadValidation.validate` — throws `IllegalArgumentException` only, and is not called on the in-window path (`update` runs only if `nextRetryAt != null` or the `:3298` branch is taken).
- `InMemoryRepository` `get` / `setStatus` / `update` / `getSegments` / `getPromotionSnapshot` — plain synchronized map ops; `getByStatuses` / `getHistoryByStatuses` / `getByQueueAndStatuses` (`it.status in statuses`) use a non-null `List` parameter (member contains).
- `Recovery.reconcile` (`it.id !in liveWorkerIds`, non-null `Set` param) / `clampSegments` / `partLengthOf` / `resolvePublishOrphan` — no `Iterable.contains`; reconcile exceptions are swallowed by `ready`'s catch (`RECOVERY_FAILED`), never `WORKER_FAILED`.
- `QueuePromotion.nextToStart` — sorting/filtering only, no `contains`.
- `evaluateNetworkPolicy` (`NetworkPolicy.kt:129`) — no `contains`, and not called here (`networkPolicy` is null in the kit → `currentPolicyDecision` returns `Allowed` early); `mergedSnapshot` likewise uncalled.
- `transportFor` `:638` (`scheme in it.schemes`, `Set<String>` member) — runs only in probe/transfer paths, AFTER the dispatch log that never ran.
- `removeLeftoverParts` (`file.absolutePath in live`, `Set<String>` member) — not called on this path.
- `Supervisor.removeAll` (`core-runtime`) — not called on this path.
- `EngineTestKit` / `FakeEngineSettings` flows (`.first()` on `StateFlow`s) — no `contains`; `hostHistory` only touched post-dispatch / in `failRow`.
- Lane B-B §2's exclusion of `:3298` as "member contains" — refuted by the stack trace + bytecode (§0); its §3 off-path patterns (`DownloadsListViewModel.branchStatuses`, `NeoViewModel` pressure sets, `fulguris-core` hits) were not touched — all UI-layer, unreachable from `runWorker`.

## Lane B round 2 — lazy `ready` regressed 3 startup tests; end-`init` eager fix (2026-12-05 15:01–15:20 PKT)

### 0. Why the lazy form regressed (parent gate, 2026-12-05 15:01 PKT)

`:core-engine` scoped **170 tests, 3 FAILED** — all
`TimeoutCancellationException`, all startup-path, all passed in the
fix-39 gate (12:00 PKT); the only tree change since is Lane B-A's lazy
`ready` + the new test:

1. `RecoveryTest > ready re-enters REFRESHING_LINK rows and re-emits LinkExpired once per start` (30 s timeout).
2. `EngineHarnessTest > orphaned publish entry is cleaned at startup and the download still finishes` (10 s timeout).
3. `EngineHarnessTest > mid-verifying complete download is republished at startup without re-downloading` (60 s timeout).

Everything else passed, including ReadyInitRaceTest 1/0,
SmartResumeProbeTest 1/0, SmartResumeTest 5/0, PlaylistStateTest 11/0,
ChaosTest 21/0, EngineHarnessTest 53/55.

Mechanism (parent-verified from the test code): both failing tests
rely on the engine's startup reconcile (`ready`) running EAGERLY on
construction — RecoveryTest.kt:466 builds engines directly and counts
on `ready` running at construction (its comment at :467-473 even
documents the ready-race sensitivity); EngineHarnessTest.kt:2316
expects "the fresh engine's startup reconcile cleans the orphan"
inside a `withTimeout(10_000)`. With lazy `ready`, the chain never
starts until something awaits it, and the tests' polls never trigger
it → timeout. The lazy fix trades the NPE race for a broken
eager-startup contract. Making the 3 tests await `ready` first was
rejected: that would paper over a production behaviour change
(production startup paths rely on the same eager contract).

### 1. Fix — eager async created in an end-`init` block

`EngineImpl.kt` only (plus the regression test's docs/name, §3):

- `:1565` (was `:1559`): `private val ready: Deferred<Unit> by lazy
  { scope.async(ioDispatcher) { ... } }` → plain
  `private val ready: Deferred<Unit>` (no initializer, no delegate).
  The KDoc above it keeps the race description (line numbers
  corrected: `:1810` → `:1625`, `:1807` → `:1622`, `:3298` → `:3113`,
  `:3302` → `:3117`) and its lazy justification is replaced by the
  round-2 paragraph.
- `:8687–:8904`: new `init` block placed immediately before
  `companion object` (`:8905`) — the last initializer in the class
  body — containing `ready = scope.async(ioDispatcher) { ... }` with
  the body moved VERBATIM (213 lines; indentation already matches:
  old async at 8 spaces, body at 12 — same as new). The async is
  CREATED in the end `init`, not merely assigned there: the declaration
  site holds no initializer, no lambda, no delegate.
- No other production code changed. `Deferred` import (`:74`,
  Lane B-A) kept. `awaitReady()` (`:2184`) and every public entry
  point still `ready.await()` first (unchanged); no `isCompleted` /
  `start()` uses anywhere (re-verified by grep).

Why this closes the race for the WHOLE class while preserving eager
startup: Kotlin runs property initializers and `init` blocks in
declaration order, so by the time the end `init` runs, every field is
initialized — `networkWaitReasons` (`:1625`), `resumeAttempts`
(`:1622`), the policy flags, and `directRemuxStep` (`:7901`, the
only class-level property after `:1625`; itself `by lazy`, and its
body is a pure lambda construction with no coroutine launch). Any
async work the chain spawns can therefore never read a field that
still holds its JVM default (null) — the same whole-class coverage
the lazy form gave, present fields and any future field added after
`ready`. And the timing is exactly the pre-CI-fix-40 timing: the
async is created during construction, so the startup reconcile runs
at construction, no await needed first.

Surgery note: the first move dropped the `}` closing the
`catch (e: Exception)` block (the body extraction ended at the last
body line, the healLog line, and the template re-emitted only the
async + init closes). Caught by reading the init end region before
compiling; the missing `            }` was restored. Brace count
after the fix: 1105/1105. kotlinc exit 0 (§4) is the arbiter.

### 2. No other eager async in initializers (sweep, this round)

- `scope.async` / `scope.launch` hits in `EngineImpl.kt`: every one
  is inside a function body (`redrivePressureDeferred`,
  `scheduleResume`, `startWorker`, `launchRefreshAwait`,
  `handleEpisodeExhausted`, `switchToMirror`) except `:8688` (the new
  end `init`, intended) and the ready-body launches inside it, plus
  one KDoc mention (`:1537`, comment). Zero in any property
  initializer.
- Exactly ONE `init` block in the class (the new one); zero secondary
  constructors (so the definite assignment of the `val` holds on every
  construction path).
- Zero `= scope.` property initializers; zero `.async(` / `.launch(`
  in property initializers.
- Only `by lazy` left: `directRemuxStep` (`:7901`) — pure lambda
  construction, no coroutine launch; and a lazy body runs on first
  access (post-construction) in any case. Safe.

Bytecode proof (compiled `EngineImpl.class`, `javap -c -p`):
`private final Deferred<Unit> ready;`, NO `ready$delegate` (count
0), and inside `<init>` the `BuildersKt.async$default` call is
followed by `putfield ready` at offset **855** — after
`resumeAttempts` (734), `networkWaitReasons` (808) and
`directRemuxStep$delegate` (821). The async is created after every
field it can read.

### 3. Regression test — kept, renamed, re-reasoned

`ReadyInitRaceTest.kt` (class name unchanged; the parent gate counts
it by class):

- Test renamed: `constructing engine2 must not run startup before
  ready is awaited` → `constructing engine2 must not fail the row
  before its fields are initialized`. The old name asserted the
  opposite of the new behaviour (startup DOES run during construction
  now, eagerly); the new name states the invariant that actually
  discriminates.
- Class KDoc rewritten for the end-`init` form. The discrimination
  still holds: with `Dispatchers.Unconfined` the chain runs inline
  inside the constructor call in BOTH forms — on the OLD
  (property-initializer eager) form it runs before
  `networkWaitReasons` is initialized → NPE → FAILED/WORKER_FAILED
  (Lane B-A proved this deterministically, 0.79 s); on the NEW form
  it runs after every field is initialized → past the `:3113` check
  → RUNNING.
- Phase 1 still sees RUNNING (not a mid-chain PAUSED): the inline
  path has NO real suspension point before the RUNNING write —
  reconcile rests the row at PAUSED, smart-resume re-queues it
  (StateFlow `.first()` returns its current value immediately),
  promotion starts it, and the worker writes RUNNING before its
  first real suspension (the probe HTTP call); the repository calls
  are non-suspending in-memory ops, `emit` has no collectors here.
  Verified by reading `runRecoveryStep` (`:5901`),
  `noteStateChange` (`:6038`, `journalSnapshot` null in the kit),
  `resumeIfSpaceAvailableInternal` (`:5769`, no OUT_OF_SPACE rows),
  `resumeLimitParked` (`:1895`, `queueCapStore` null in the kit),
  `resumeInterruptedAfterKill` (`:5813`, smart=true in
  `FakeEngineSettings`), `promoteAllQueues` / `promoteQueue`
  (`:2983` / `:2954`, repo reads + `startWorker`), `startWorker`
  (`:2886`, `scope.launch(ioDispatcher)` with Unconfined runs inline)
  and the `runWorker` head (`:2990`, transitions before the probe).
  `databaseHealthy` is a constructor property (`:533`, default true),
  so it is set on both forms. `engineSettings` is non-null
  `FakeEngineSettings` in the kit (`EngineTestKit.kt:67`).
- Phase 2 note updated: engine2 is NO LONGER dormant — its worker
  may still be running during Phase 2 (the end-`init` async is
  eager). The leg only asserts RUNNING observed within 10 s, and
  either worker holds the row RUNNING; the capped transfer needs
  ~8 s, so it cannot complete before the first poll ticks. (The
  two-workers-on-one-row overlap is test-only: in production there
  is one engine per repository.)

### 4. Lane B-B re-verification under the new form

Stands unchanged. The sweep's verdicts are about `contains` call
sites and collection shapes; this round changed NO production logic
— only WHEN `ready` starts (lazy → end-`init` eager). No
`contains`/`in`/set-op site was added, moved, or re-typed; the
`ready` body is byte-identical (moved verbatim). No sibling changed.

### 5. Verification (kotlinc only; the parent runs Gradle)

Script `~/workspace/cifix40b-compile.sh` (adapted from
cifix39-compile-test.sh; adds dagger/hilt/sqlite to the CP — the
first run failed only on 4 missing-`SupportSQLiteOpenHelper` errors,
fixed by adding the `sqlite` + `sqlite-framework` AARs):

- `:core-engine` main (all sources, fresh): **exit 0, 0 errors**.
- `:core-engine` tests (all sources, `-Xfriend-paths` to the fresh
  main output): **exit 0, 0 errors**.
- Bytecode checks (§2): no `ready$delegate`; `putfield ready` at
  `<init>` offset 855, after all field stores.
- Parent gate pending: `:core-engine` scoped (the 3 regressed tests
  + ReadyInitRaceTest + SmartResumeProbeTest + SmartResumeTest + the
  §8 set) + `:core-network` ProbeTest + assembleDebug, then push + CI.
  No E2E (owner stopped it 10:13 PKT).

## Parent verification — round 2 (2026-12-05 15:19–15:28 PKT)

- `:core-engine` scoped first run **170 tests, 1 FAILED** — `PlaylistStateTest > pause timeout zombie then immediate resume completes with seg1 fetched twice` (ComparisonFailure: expected `ZEROONETWO`, was `ZEROTWO` — both seg1 fetches happened but neither's bytes landed in the published file). The 3 lazy-regressed startup tests were FIXED in that run (RecoveryTest 16/0, EngineHarnessTest 55/0).
- Re-run PlaylistStateTest alone: **11/0**. Full scoped re-run (clean): **170/0** — the failure does not reproduce; same test passed in 3 prior gates (round-1, fix-39, Lane B round-1). Load-flake signature in a 14-class invocation; the end-init change touches construction timing only and is unrelated to the playlist join path. Noted here, not hidden.
- `:core-network` ProbeTest **26/0**; `assembleDebug` green.
- **PUSHED 15:28 PKT: commit 8544d5e0da31b89f75711514d5c7d4ade7433be2** (crash fix + CI-fix-38/39 + CI-fix-40 probe + NPE root-cause fix). CI auto-running; release build with advanced logs after CI green. No E2E (owner stopped it 10:13 PKT).

## CI GREEN + release build (2026-12-05 15:53–16:00 PKT)

- **CI run 47509566963 (8544d5e0) SUCCESS 15:53:57 PKT** (verified from the API). First green CI since the crash-fix batch.
- VPS release build launched 16:00 PKT (rsync verified: `ready = scope.async` at EngineImpl.kt:8688 on the VPS tree; `clean :app:assembleRelease --no-configuration-cache`, log `/root/release-build-fix40.log`).
- **VPS RELEASE BUILD DONE 16:08 PKT: BUILD SUCCESSFUL in 5m 45s; 20,281,818 bytes, md5 `b2264f78f01552d7441e376e58dd6de5`; local md5 == VPS md5.** Parent-verified: package `com.dreamsofts.neodm`, versionCode 1000008, versionName 1.0.0-beta.6, minSdk 29, apksigner Verifies (v2 true, dev-signed). **HANDED OVER 16:08 PKT** as release-alpha/neodm-beta-1.0.0-beta.6-webview.apk (commit 8544d5e0 — crash fix + CI-fix-38/39/40 + advanced logs). Post-crash steps reminded: reopen → Debug logs → Save.txt → send.
