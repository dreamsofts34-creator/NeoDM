# 2.11 Network policy — compile gate record (T070)

Date: 2026-11-27. Chunk 7 of the Phase 2 combined build (spec 008).
Workflow: compile checks only — no test suite was executed. Test files
were written now and execute in the combined Phase 2 gate.

## Result: GREEN

| Step | Command (via `sandbox/run-build.sh`) | Result |
|---|---|---|
| Main sources | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin` | BUILD SUCCESSFUL in 1m 34s (95 tasks: 12 executed, 83 up-to-date) |
| Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :harness:compileTestKotlin` | Run 1 FAILED (2 errors, both fixed properly — see below); run 2 BUILD SUCCESSFUL in 1m 32s (59 tasks: 2 executed, 57 up-to-date) |
| Assemble | `assembleDebug` | BUILD SUCCESSFUL in 1m (322 tasks: 23 executed, 299 up-to-date) |

Logs: `compile-2-11-main.log`, `compile-2-11-test.log`,
`compile-2-11-assemble.log` (all under
`specs/008-phase-2-5-to-2-13-combined/logs/`). The saved logs are the
re-run captures (all three re-runs exit 0, mostly up-to-date,
19 s / 17 s / 20 s); the timings above are the first runs.

## Failures found and fixed during the gate (proper fixes, no workarounds)

1. **Run 1 — `EngineTestFakes.kt:125`**: `Unresolved reference
   'StateFlow'` — the `FakeNetworkPolicy` added this chunk uses
   `StateFlow` but the file only imported `MutableStateFlow`. Fixed
   by adding the import (the only error in that file).
2. **Run 1 — `NetworkPolicyHarnessTest.kt:127`**: `Return type
   mismatch: expected 'Long', actual 'Unit'` — `awaitRowAtLeast`
   declared a `Long` return but its `withTimeout` lambda body is a
   `while (true)` loop (type `Unit`); the labeled
   `return@withTimeout` inside does not change the inferred lambda
   type. Fixed by dropping the return value (every caller ignores
   it — it only awaits) and returning `Unit`.

The two warnings in the test run are pre-existing in
`EngineFaultTest.kt` (unnecessary `!!` on `ResponseBody`, lines 789
and 868) — not this chunk's files, not touched.

## Spec gaps decided in-chunk (owner-delegated "decide the best option")

Recorded in code comments and in the chunk report; none silently
resolved:

1. **Probe-trap supersession (T067, contracts §7.5).** The enqueue
   probe's `HTML_TRAP` failure (FAILED) is superseded for non-HTML
   files: an HTML probe answer where a binary file was expected is a
   captive portal, so the download now parks in `WAITING_NETWORK`
   with `CAPTIVE_PORTAL` (via PROBING → RUNNING → WAITING_NETWORK —
   the table has no PROBING → WAITING_NETWORK row) instead of
   failing fast. A genuine HTML download keeps the old `HTML_TRAP`
   failure. This is a deliberate behaviour change, recorded at the
   call site and in the chunk report.
2. **No unprobed-resume branch in `runWorker`.** The design sketch
   assumed a row could reach a worker without a probe; verified in
   code, `enqueue` always probes synchronously before the first
   `startWorker`, and every other `startWorker` call site (ready
   republish/QUEUED loops, resume, refresh-resume, scheduled resume)
   only ever starts rows that were probed at enqueue — so `finalUrl`
   is always set when a worker runs. No dead code was added for the
   unreachable state; the invariant is documented at the gate.
3. **No per-download setter APIs.** No 2.11 task names a setter for
   the row's `wifiOnly` / `allowMetered` flags. The flags are set at
   enqueue (`EnqueueRequest.wifiOnly` / `allowMetered`) and the
   runWorker gate honours them; the Phase 3 UI writes the row via
   the repository and calls `resume()`, and a global-rule change
   re-evaluates a parked row without any call. If Phase 3 needs a
   live setter, it is a small addition on this seam.
4. **RETRY_WAIT rows park via `waitForRetry`, not via re-evaluation.**
   `reevaluateNetworkPolicy` deliberately skips RETRY_WAIT rows
   (no table edge RETRY_WAIT → WAITING_NETWORK). A RETRY_WAIT row
   whose network became disallowed waits out its delay, then parks
   from the RUNNING write in `waitForRetry`'s post-delay check —
   the legal path is RETRY_WAIT → RUNNING → WAITING_NETWORK. The
   pre-check parks before the RETRY_WAIT write when the policy
   already disallows at entry.
5. **Resume-attempt counting.** `resumeAttempts` grows only when a
   scheduled resume actually fires (after its delay), never when a
   job is cancelled before firing — a flapping network must not
   inflate the backoff. Reset on a gate-pass (transfer starts), on
   pause, and on cancel.

## Notes for the combined gate

- `NetworkPolicyHarnessTest` uses a 100 ms checkpoint cadence
  (`DeviceProfile(MID, 100)` passed to the kit): the mid-download
  legs flip the network after the first durable byte, and on the
  1 MiB fake file the transfer finishes in ~0.5 s — with the kit's
  2 s default no checkpoint would ever land before completion and
  the flip could never catch the download running. The cadence is a
  test-only tuning of when offsets commit, not of the policy logic.
- Mid-download legs use the `slow` scenario on the fake (256 KiB/s
  per connection, ~0.5 s in flight for 1 MiB) and `range-ok` with
  10 ms polling on the real harness (64 MiB takes seconds in
  flight there).
- Resume delays are asserted from the kit's recorded `delays`
  (each resume's recorded delay must be the 2.4 backoff number,
  2 s ±25% jitter, and the three delays in the loss test must
  differ — the jitter is the anti-herd stagger). Wall-time
  staggering is a production property of the same `delayMs` path.
- The park checkpoints in-flight bytes first, so the T062
  "offsets intact" assertion is `parked >= before` per download
  (never decreases) plus frozen over 300 ms — not equality.
- The Wi-Fi→mobile "no further bytes" proof is the frozen durable
  offset, NOT the request log: both harnesses log an entry when its
  response ENDS, so the cancelled connection's entry lands after
  the flip on either harness.
- `captive-portal` counters are per harness start (closure state,
  same pattern as `rateLimited429`): the `always` mode is used by
  exactly one test, `transfer` by exactly one test,
  `genuine-html` has no counter. The fake resets them in
  `reset()`; the real harness needs a fresh start per suite run
  (existing harness discipline — no reset endpoint).
- The portal `transfer` leg asserts the `.part` never contains the
  portal marker text ("Wi-Fi sign-in"); the final hash match is
  the proof no portal byte polluted the file.
- The metered "flags survive a restart" leg is a
  `Recovery.reconcile()` assertion (the row keeps its flags, status,
  and reason through reconcile): a second live engine over the same
  repository was deliberately NOT constructed — two engines would
  both start workers for the same id (the `workers` map is
  per-engine) and corrupt the `.part`.
- `NetworkPolicyTest` proves the pure rule matrix (precedence,
  per-download override, meteredness-from-snapshot); the harness
  tests prove the wiring (entry/exit, resume, notification trigger).
- The harness now binds the captive-portal scenario as the 28th
  (`EXPECTED_COUNT` 27 → 28); `ScenariosDocTest` and `SCENARIOS.md`
  updated with it. Chunk 6's note still holds: ports 18031–18034
  must stay free in any gate.
