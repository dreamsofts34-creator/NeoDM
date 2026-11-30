# 2.12 Self-heal core — compile gate record (T097)

Date: 2026-11-27. Chunk 9 of the Phase 2 combined build (spec 008).
Workflow: compile checks only — no test suite was executed.

## Result: GREEN

| Step | Command (via `sandbox/run-build.sh`) | Result |
|---|---|---|
| Main sources | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin` | BUILD SUCCESSFUL in 1m 52s (95 tasks: 23 executed, 72 up-to-date) — final re-run after the late fixes below |
| Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin :harness:compileTestKotlin` | BUILD SUCCESSFUL in 1m 41s (174 tasks: 12 executed, 162 up-to-date) — final re-run |
| Assemble | `assembleDebug` | BUILD SUCCESSFUL in 51s (322 tasks: 19 executed, 303 up-to-date) — final re-run |

First green run before the late fixes: main 3m 8s, test 1m 53s
(after one fix round), assemble 3m 37s. The re-run numbers above are
the record of the final tree.

Logs: `compile-2-12-main.log`, `compile-2-12-test.log`, `compile-2-12-assemble.log`
(all under `specs/008-phase-2-5-to-2-13-combined/logs/`).

The test gate includes `:app:compileDebugUnitTestKotlin` (the 2.9
gate did not) because this chunk touches the app module's main
sources (MainActivity, NeoDMApplication, new screen + notifier).

## Failures found and fixed during the gate (proper fixes, no workarounds)

1. **Run 1 (main) — `EngineImpl.kt`: `DeviceTier` used but not
   imported** (`applyHealConnectionCap` references `DeviceTier.LOW`).
   The first main-gate run was killed before it could fail on this
   (the missing import was found by inspection while it ran) and the
   import was added; the re-run passed. One-line fix, no behaviour
   change.
2. **Run 1 (test) — `ChaosTest.kt:465`: `EngineImpl` construction
   missing required parameters** (`linkRefresher`, `executionHost`,
   `faultHooks` have no defaults — the kit passes them explicitly).
   Fixed by passing all three as `null` in the direct `engine2`
   construction (the unrecoverable-rebuild leg). No behaviour change.
3. **Late fixes (after the first green run, gates re-run):**
   - T095's "DB corrupt" hook did not exist as its own flag
     (`failDbOpen` only fails a worker's DB access; the Doctor's
     corrupt path had no injection). Added `FaultHooks.corruptDb`
     (wired into `buildDoctor`'s health check, added to
     `FaultInjector` + the test `MutableHooks`) with a `ChaosTest`
     leg driving the real `buildDoctor` wiring to fail-safe.
   - T089 names `ModuleRegistry.kt` for the Safe Mode gating: added
     `ModuleRegistry.eligible(safeMode)` (default interface method)
     and made `Supervisor.startEligibleModules` use it.

## Bugs found while writing the tests (fixed in this chunk, not the gate)

1. **`SafeMode.maybeExitAfterCleanRun` could never return true.**
   It counted crashes in `[enteredAt, now]` inclusive — but the
   crash that *triggers* Safe Mode is recorded at the exact entry
   instant, so it always counted and the 10-clean-minutes exit was
   unreachable forever (only `exitByUser()` worked). Fixed to count
   crashes strictly after entry (`crashesSince(enteredAt + 1, now)`).
   Pinned by `SafeModeTest` ("ten clean minutes exit safe mode" +
   "a crash after entry restarts the clean clock").
2. **`Recovery.clampSegments` left a DONE segment DONE when its bytes
   were clamped away.** A `.part` truncated after segments completed
   clamped the segment's `downloadedBytes` to 0 but kept state DONE —
   and the engine's resume only runs non-DONE segments, so the damaged
   range was never re-fetched (hole → HASH_MISMATCH at publish instead
   of a heal). Fixed: a DONE segment whose trusted bytes fall short of
   its length is reopened to PENDING in `clampSegments` (only damaged
   segments reopen; intact DONE segments stay DONE). Pinned by the new
   `RecoveryTest` leg + the `ChaosTest` truncated-part leg.
3. **`SelfHealActivityScreen` filtered rebuilds by outcome starting
   `"REBUILT"`, but the Doctor logs `"RECOVERED: N restored"`.**
   Fixed the filter to `"RECOVERED"` (matches `Doctor.runAtStartup`).

## T085 coverage note

The orphan-`IS_PENDING` leg ("resolved exactly once") is proven by
chunk 4's T043 legs in `RecoveryTest.kt` (PUBLISHING orphan + intact
`.part` resolved exactly once; second `reconcile()` deletes nothing
more) — the same `Recovery.reconcile()` the engine's restart calls.
It is not duplicated in `ChaosTest`; the other four T085 legs live
there at engine level (fake-Doctor rebuild, `corruptDb`-hook rebuild,
`.part` deleted/truncated, RUNNING-with-no-worker).

## Notes for the combined gate

- `ChaosTest` is harness-agnostic (fake by default, real when
  `NEODM_HARNESS_BASE_URL` is set); every size is read from the row /
  `srv().fileSize()`, never assumed. The disk-full legs throttle to
  2 MiB/s so the mid-file pause lands deterministically.
- The `REFRESHING_LINK`/`dormantStates` artifact conflict and the
  `heal_log` data-model §1.3 discrepancy are untouched (combined-pass
  items, as before).
- kotlinx.serialization license: Apache-2.0, verified from the
  resolved POM — see `serialization-license-check.md`.
