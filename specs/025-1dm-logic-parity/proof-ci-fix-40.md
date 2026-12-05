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
