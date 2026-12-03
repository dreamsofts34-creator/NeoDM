# CI-fix-27 — RetryHarnessTest room-row test, Leg 2 refresh race

CI run 47087018418 (push ef8c6be2, Browser-home change) FAILED on exactly
ONE test out of 2388 (0 errors, 68 skipped). The Browser-home change was
proven safe in CI (NeoStateBrowserTest 69/0, BrowserChromeUiTest 19/0).
The single failure is unrelated to that change.

## Failing test

`:core-engine` —
`com.dreamsofts.neodm.engine.RetryHarnessTest` —
"room row matches engine state after every step of a retry episode and a
refresh episode" (Leg 2, refresh episode, assertion at line 1849):

```
LinkRefreshed must have been emitted, got [StateChanged(status=RUNNING,
reason=REFRESHED_FILE_CHANGED), Progress(downloadedBytes=1048576,
totalBytes=1048576, ...), StateChanged(status=VERIFYING, reason=null),
StateChanged(status=PUBLISHING, reason=null), Completed(...)]
```

## Root cause — TEST-ONLY race, not a product race

The collector subscribed AFTER the refresh had already finished. The
collected list's first event is the synthetic
`StateChanged(RUNNING, REFRESHED_FILE_CHANGED)` — the state `observe()`
reads from the row at subscription time — which proves the collector
attached only once the download was already resumed and running.

The exact mechanism, step by step:

1. `observe(id)` (`EngineImpl.kt:2579`) is a cold flow: it first does a
   suspending Room read, emits a synthetic
   `StateChanged(row.status, row.errorReason)`, and only then subscribes
   to the `events` SharedFlow — which is **replay=0**
   (`extraBufferCapacity = 256, DROP_OLDEST`, EngineImpl.kt:1139).
   `LinkRefreshed` is a one-shot event on that flow: any collector that
   subscribes after the emit never sees it.
2. Leg 2's refresher is gated (`LinkRefresher { gate.await() }`), and
   `launchRefreshAwait` calls the refresher, then `applyRefreshedLink`
   emits `LinkRefreshed` and resumes — so `LinkRefreshed` fires strictly
   after `gate.complete(...)`.
3. Leg 2 launched its collector with the DEFAULT start mode, AFTER
   enqueue, and completed the gate immediately after the parked-row
   assertions — with NO wait for the collector to attach. Under CI load
   the collector coroutine was still unscheduled when the gate released;
   the 1 MiB file then resumed and completed in milliseconds, and
   `LinkRefreshed` fired before the subscription landed.
4. Leg 2 was the ONE leg that never got the treatment the same file
   already applies everywhere else for this exact race:
   - Leg 1 (retry): `launch(start = UNDISPATCHED)` + 50 ms settle BEFORE
     enqueue — "Gate fix 2026-11-28 (round 4)".
   - Leg 3 (exhaustion): same UNDISPATCHED + settle — "round 3".
   - T035 (standalone refresh test): gated refresher + attach-wait
     `while (collected.isEmpty()) delay(50)` before `gate.complete(Unit)`
     — "gate round 3: the collected list started with
     StateChanged(RUNNING), i.e. the collector attached after the
     restart".

Why this is test-only, not a product race: NO production code consumes
`LinkRefreshed` — zero matches in `app/`, `feature-downloads/`,
`automation/`, `core-runtime/`. The production observers of
`engine.observe(id)` are the download detail screen (reads only
`Progress` for live bytes and `Remuxing`; status comes from the durable
**row**) and `CaptivePortalNotifier` (reads only `StateChanged` with
`WAITING_NETWORK` + `CAPTIVE_PORTAL`, and re-checks the row). A
late-subscribing production observer misses the one-shot event but reads
the correct current state from the synthetic `StateChanged` + the row —
the durable fact (fresh URL, RUNNING, `REFRESHED_FILE_CHANGED`) lives on
the row, which is what the UI shows. Adding replay to the events flow
product-side would change the contract for every consumer and reintroduce
staleness (a late subscriber getting a stale `LinkRefreshed`) for zero
production benefit — not done.

## Fix (test harness only, no product code touched)

`core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`,
Leg 2 of the room-row test — the T035 pattern, applied to the leg that
lacked it:

1. Collector launch changed to `launch(start = CoroutineStart.UNDISPATCHED)`
   (same as Legs 1/3 — starts executing immediately, one fewer scheduling
   hop under load).
2. Attach-wait added after the parked-row assertions and BEFORE
   `gate.complete(...)`:
   ```kotlin
   withTimeout(30_000) {
       while (collected.isEmpty()) delay(50)
   }
   ```

This makes the race IMPOSSIBLE, not rarer — it is a guarantee, not a
longer timeout: `observe()` emits its synthetic `StateChanged` from the
row read and subscribes to the event flow with no suspension point in
between, so a non-empty `collected` proves the subscription has landed.
And the refresher (blocked on `gate.await()`) cannot return — so
`LinkRefreshed` cannot be emitted — until the gate completes, which now
happens only after attachment is proven. The row exists by then (enqueue
already created it; the test just read it as `parked`), so the synthetic
event is guaranteed to arrive and the wait always terminates.

Nothing weakened: no assertion deleted, no test skipped/disabled, no
timeout raised as the fix (the 30 s `withTimeout` is the same bound T035
already uses, and it guards the wait, not the race). No proven fix
touched (128-workers bound, FR-1304 UNDISPATCHED collectors + holdMs=500,
CheckpointCoordinator `noteCommitted`, startup-reconcile `awaitReady`,
presence-flip FakeHarness scenario).

## Verification (local, quiet tree)

Scoped run: full `RetryHarnessTest` class, twice (the race is
load-sensitive). JUnit XML parsed with ElementTree, mtime verified fresh.

- Run 1 — log `~/workspace/cifix27-run1.log`, BUILD SUCCESSFUL:
  **26 tests, 0 failures, 0 errors, 0 skipped** (XML mtime 11:01:41).
- Run 2 — log `~/workspace/cifix27-run2.log` (forced re-run via
  `cleanTestDebugUnitTest`; a first attempt came back up-to-date and was
  discarded, not counted), BUILD SUCCESSFUL:
  **26 tests, 0 failures, 0 errors, 0 skipped** (XML mtime 11:02:43).

The previously failing test ("room row matches engine state after every
step of a retry episode and a refresh episode") passes in both runs, and
all neighbouring refresh/retry tests in the same class pass (they are
inside the same 26-test class total).

## What remains unverified

- CI run on the push after this fix (parent does ONE push + ONE CI) —
  the definitive verdict; a single local machine cannot reproduce CI
  load exactly.
- The phone build / phone verdict (unchanged by this fix — the fix is
  test-harness-only; no product code changed, so the APK is unaffected).
