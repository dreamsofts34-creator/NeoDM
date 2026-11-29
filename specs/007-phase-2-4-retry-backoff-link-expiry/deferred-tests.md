# Phase 2.4 — Deferred test state

Owner workflow change, 2026-11-27: **no testing after micro-phases.**
Testing happens only once, after the full phase is complete. This note records
the test state chunk 1 left behind so the combined Phase 2 verification pass
picks it up. **Do not re-run or investigate these failures now.**

## Last run (chunk 1 re-run, 2026-11-27 07:48 PKT)

Fresh XMLs under
`~/toolchain-scratch/sandbox-test/core-engine/build/test-results/testDebugUnitTest/`,
build log `specs/007-phase-2-4-retry-backoff-link-expiry/logs/chunk1-rerun-retry-recovery.log`
(build 15m 34s, EXIT=1 — the exit code reflects the test failures, not a
compile failure; the tree compiles green, see below).

| Suite | Tests | Failures |
|---|---|---|
| RetryHarnessTest | 26 | 10 (was 13 in the 07:13 PKT run) |
| RecoveryTest | 7 | 1 |
| HostWaitRegistryTest | 5 | 0 |
| DownloadStateMachineTest | 8 | 0 |
| ErrorClassifierTest | 24 | 0 |

Failure kinds (11 total):

- **9 timeouts** — tests waiting on a state/event that never arrived:
  8 in RetryHarnessTest (120 s / 60 s / 30 s awaits: room-row COMPLETED,
  signed-url-expiry resume, mid-download mismatch restart, while-one-waits
  post-gate COMPLETED, 429 Retry-After 10 host bind, re-split during backoff
  Phase A, queue-bound re-queue, connection-limit completion) and 1 in
  RecoveryTest (second refresh await never launched).
- **2 coverage assertions** — `assertNoByteReadTwice`, both with
  `reads must cover the whole file expected:<4194304> but was:<0>`
  (coveredEnd=0 despite the download completing with a matching hash):
  `mid-download expiry with matching fresh URL` and
  `stall drops the stalled worker`. Exact cause undiagnosed.

## Fixes already on disk (chunk 1, applied before the 07:48 re-run)

Production, `core-engine`:

1. `OkHttpProbeClient.kt` — `reasonForStatus`: `403 -> "FORBIDDEN"`
   (probe previously returned `HTTP_403`, so `isAuthExpiredReason` never fired).
2. `EngineImpl.kt` — `applyRefreshedLink` now calls new `resumeAfterRefresh`
   (REFRESHING_LINK → RUNNING via `transition()`, only if still
   REFRESHING_LINK); `runWorker` skips the RUNNING transition when already
   RUNNING (no RUNNING → RUNNING self-loop).
3. `EngineImpl.kt` — `buildRequest`: single-stream retry range now bounded to
   `bytes=<offset>-<totalBytes-1>` when satisfiable.
4. Test only, `RetryHarnessTest` stall test: segment-0 request filter now
   matches any range start inside segment 0's span [0, 2 MiB).
5. Test only, `RecoveryTest` "ready re-enters REFRESHING_LINK rows": rewritten
   without `EngineTestKit` (kit's null-refresher engine raced the test).

Temporary debug test `DebugRefreshTest.kt` was created, proved fix 1, and
deleted before the re-run.

## Unresolved from an earlier run (05:55 PKT) — NOT settled

7 failures in EngineHarnessTest / ResumeHarnessTest resume-area tests, which
were GREEN at the Phase 2.3 final gate. Their XMLs were deleted by a later
Gradle run's test-results cleanup. Whether 2.4 regressed them or that run was
invalid (stale harness / mid-edit code) is **unproven either way** — the
combined Phase 2 verification pass must re-run EngineHarnessTest +
ResumeHarnessTest against current code and settle it. Do not assert
pre-existing / unrelated without that evidence.

## Compile state (this redirect, 2026-11-27 ~07:52 PKT)

One compile-only check via `sandbox/run-build.sh`
`:core-engine :core-data :core-network :core-runtime :app :compileDebugKotlin`:
**BUILD SUCCESSFUL in 1m 5s, exit 0** (104 tasks, 7 executed, 97 up-to-date).
Log: `specs/007-phase-2-4-retry-backoff-link-expiry/logs/chunk1-compile-only.log`.
