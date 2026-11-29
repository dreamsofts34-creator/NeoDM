# FINAL centralized verification run — BLOCKED (2026-11-27 ~15:18 UTC / 20:18 PKT)

## Blocker
The old gate agent **a8721a88** is STILL RUNNING (6h+; active seconds ago) and is
running builds concurrently on the shared sandbox / GRADLE_USER_HOME / harness.
Its `run-build.sh` daemon-stop kills any in-flight build of this run.

Evidence:
- My compile check, 15:15–15:17 UTC: main compile died at
  `:build-logic:compileKotlin` with "Gradle build daemon has been stopped:
  stop command received" (gate-final-compile-main.log); test compile died the
  same way (gate-final-compile-test.log); assembleDebug got SIGTERM (exit 143,
  gate-final-assemble.log). None of these is a code error.
- The sibling wrote `gate-group4-final2-compile.log` at 15:17 UTC — a build
  overlapping my compile window. Its daemon-stop is the killer.
- The harness it was using (PIDs 3280/3282, up at 15:16) is gone by 15:18 —
  it is restarting/replacing shared infra under me.

## What is needed to resume
Parent closes agent a8721a88, then tells this session to resume. Nothing in
this run's state is lost: all verification below is on disk.

## Verified before the block (no test execution yet)
- Lane B fixes on disk: `TokenBucket.refresh()` (core-network TokenBucket.kt:104)
  + SpeedLimiter bypass refresh; 429 handling in ErrorClassifier; re-split /
  mid-cap instrument fix (per lane B report).
- Lane C fix on disk: `HostHistory.recordCompletion` lastOutcome SUCCESS only
  when raiseLimit, else LIMITED (HostHistory.kt:157-160 + KDoc).
- Item (c) REFRESHING_LINK/dormantStates — ALREADY SETTLED by the gate agent:
  the `dormantStates` set is removed from production code; only two comments
  mention it (DownloadStateMachine.kt:30, DownloadStateMachineTest.kt:114).
  Header says: "Gate decision 2026-11-27: the former dormantStates set was
  removed — every member is entered now, so the set described nothing."
  To record in proof.md on resume: confirm removal.
- Item (d) heal_log §1.3 — ALREADY SETTLED by the gate agent: data-model.md
  §1.3 now says action/outcome nullable ("Gate correction 2026-11-27") and the
  column table lists `TEXT` (nullable) for both — matches HealLogEntity.kt:22,24.
  To record in proof.md on resume: confirm "correct §1.3 to nullable", no
  migration, no entity change.
- Newest pre-lane gate log: gate-engine-group4-final.log — 51 tests, 4 failed
  (T031 limit-4 + 3 SpeedLimiter). It PREDATES lanes B/C fixes; does not
  settle them.
- No suite was run in this final run; no proof.md written; no tasks checked;
  no spec/plan/research/contracts/PHASES/MEMORY edits.

## Resume plan (once the sibling is closed)
1. Compile check (main + test + assembleDebug) — expect green; if a real
   compile error appears, fix once and re-run compile once.
2. Fresh 64 MiB harness restart; run each suite ONCE: 8 unit suites
   (DataTest, MigrationTest, ProxySupportTest, ThrottledSourceTest,
   TokenBucketTest, SupervisorTest, ArchitectureTest, ModuleSetTest),
   RetryHarnessTest, EngineFaultTest, EngineHarnessTest + ResumeHarnessTest,
   group-4 (SpeedLimiter/HostLimits/Verify/HotPath).
3. Per-failure: diagnose ONCE; instrument fix or real product fix, re-run THAT
   suite once only. No whole-suite loops.
4. Settle (a) 2.4 T050–T055 + deferred-tests.md and (b) the 7 resume-area
   failures question by re-running those suites; (c)/(d) as above.
5. Write specs/008/proof.md; check off 2.4 T050–T055 in specs/007/tasks.md
   only where they pass.
