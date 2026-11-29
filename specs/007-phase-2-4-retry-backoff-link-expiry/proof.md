# Proof: Phase 2.4 — Retry + Backoff + Link Expiry

**Feature**: `007-phase-2-4-retry-backoff-link-expiry` | **Date**: 2026-11-27

## Baseline (T001, before any 2.4 code change)

Sandbox recipe (`sandbox/run-build.sh :core-engine:testDebugUnitTest
:core-data:testDebugUnitTest :core-network:testDebugUnitTest assembleDebug`),
run 2026-11-27. **Baseline is NOT green** — 7 pre-existing failures, all in
the resume area of `EngineHarnessTest` / `ResumeHarnessTest`, none in 2.4
code (2.4 did not exist yet):

- `:core-data:testDebugUnitTest` — **36/36 pass** (0 failures).
- `:core-network:testDebugUnitTest` — **32/32 pass** (0 failures).
- `:core-engine:testDebugUnitTest` — **166 tests: 159 passed, 7 failed,
  33 skipped**. The 7 failures:
  1. `EngineHarnessTest > deleted part file re-fetches the whole file and leaves other downloads untouched` — timeout (90 s).
  2. `EngineHarnessTest > part file longer than claimed trusts durable offsets not file length` — timeout (90 s).
  3. `EngineHarnessTest > 200 response to a ranged resume discards the partial and restarts from zero` — AssertionError (EngineHarnessTest.kt:1843).
  4. `EngineHarnessTest > truncated part file resumes only from the bytes actually on disk` — timeout (90 s).
  5. `EngineHarnessTest > 416 on resume restarts cleanly with no retry loop` — AssertionError (EngineHarnessTest.kt:1871).
  6. `EngineHarnessTest > resume without validators restarts from zero instead of splicing blindly` — AssertionError (EngineHarnessTest.kt:1916).
  7. `ResumeHarnessTest > mid-download-change restarts from zero and matches the new file` — AssertionError (ResumeHarnessTest.kt:566, caused at :533).
- `assembleDebug` did not run: the build stopped at the failed
  `:core-engine:testDebugUnitTest` task (BUILD FAILED in 7m 16s).

These 7 are pre-existing and unrelated to Phase 2.4; the 2.4 work must not
worsen them, and they are not claimed as fixed by this phase.

## Harness inventory (T002)

Already present in `harness/.../scenarios/ErrorScenarios.kt` and
`FaultScenarios.kt`: `rate-limited-429`, `unavailable-503`,
`dropped-connection`, `reset-connection`, `connection-limit`,
`signed-url-expiry`. Missing hooks added by T023: `forbidden-first-request`
and `forbidden-all-connections` (`ErrorScenarios.kt`), `reset-on-connect`
(`FaultScenarios.kt`).

## Final verification — combined Phase 2 gate (this run, 2026-11-27)

Run by the final centralized gate (session 54bab9ab) against the combined
Phase 2 tree (2.4–2.13 built, 113/113 tasks). Fresh 64 MiB harness,
`run-build.sh`, logs under
`specs/008-phase-2-5-to-2-13-combined/logs/gate-final2-*`.

- `:core-engine:testDebugUnitTest` (pure unit, 119 tests) — **119/119 pass**
  (`gate-final2-unit-engine.log`, BUILD SUCCESSFUL).
- `:core-data:testDebugUnitTest` — **41/41 pass**.
- `:core-network:testDebugUnitTest` — **68/68 pass**.
- `RetryHarnessTest` — **26/26 pass** (`gate-final2-retry-recovery.log`,
  BUILD SUCCESSFUL).
- `RecoveryTest` — **15/15 pass** (same log).
- `EngineHarnessTest` + `ResumeHarnessTest` — **59 tests, 57 pass,
  1 failed, 1 skipped** (`gate-final2-engine-resume.log`). The 1 failure
  is sc007 (the owner-accepted checkpoint-cost baseline, 2.3 proof §7);
  the 1 skip is `real128ConnectionsDownloadMatchesHash` (needs a 128 MiB
  harness restart — expected, not a failure).
- `assembleDebug` — **BUILD SUCCESSFUL** (`gate-final2-assemble.log`).

**Item (b) settled in this run:** the 7 resume-area failures from the
05:55 PKT run (deleted part, part longer than claimed, 200-to-ranged
resume, truncated part, 416 on resume, resume without validators,
mid-download-change) ALL PASS now. That run was invalid (stale harness /
mid-edit code), NOT a 2.4 regression. The same suites pass in this run.

Note on timing: the unit + retry/recovery runs above were recorded BEFORE
four small gate fixes landed (HostHistory outcome, runWorker bucket
re-read, transition targeted status write, re-split instrument — see the
008 proof). Those fixes do not touch 2.4 retry/backoff/refresh logic; the
post-fix compile gates are green (`gate-final2-fix-compile-main.log`,
`gate-final2-fix-compile-test2.log`) and the post-fix group-4 harness
re-run exercises the touched paths. No 2.4 test was re-run after the
fixes (owner order: one run, no repeated testing).

## Per-SC results (SC-001–SC-008)

- **SC-001–SC-007** (retry + backoff + link expiry, `RetryHarnessTest`):
  **PASS — 26/26.** Per-scenario results are the suite result itself
  (the suite is the SC-001–SC-007 proof set per `quickstart.md` §2);
  individual test names are not re-listed here because the suite's
  JUnit XMLs were replaced on disk by the later group-4 re-run cleanup —
  the pass is recorded from `gate-final2-retry-recovery.log`
  (BUILD SUCCESSFUL) and the fresh-XML count taken at the time (26/26).
- **SC-008** (no WebView refresh; refresh only via the injected
  `LinkRefresher`): **PASS with a noted deviation** — see below.

## SC-008 inspection (T052)

Run 2026-11-27 in this gate:

- `grep -rn "WebView" core-engine/src/main core-data/src/main
  app/src/main --include='*.kt'` → **no matches**. No WebView in the
  refresh path (or anywhere in those three main trees).
- Refresh call sites in `core-engine/src/main` (the literal T052 wording
  expected exactly one `linkRefresher?.` site — that wording predates
  2.12): there are **two** `refresher.refresh(...)` sites, both through
  the same injected `LinkRefresher` contract, never a WebView:
  1. `EngineImpl.kt:4110` (`launchRefreshAwait`) — the 2.4
     user-assisted refresh await (the SC-008 subject; called at most
     once per expiry, no background WebView).
  2. `StallLadder.kt:99` — the 2.12 stall ladder's `LINK_REFRESH` step
     (a later phase reusing the same contract; skips when no refresher
     is wired).
- So the SC-008 intent holds (no WebView, refresh only via the injected
  contract, user-assisted), and the literal "exactly one" count is
  superseded by the 2.12 reuse. Recorded as a deviation, not a failure.

## Forbidden-scope check (T054)

Run 2026-11-27 in this gate (greps over the current tree):

- **No browser or extractor `LinkRefresher` implementor**: no matches in
  `feature-browser/src/main` or `feature-extractor/src/main`. ✓
- **No silent background WebView refresh**: no `WebView` in
  `core-engine` / `core-data` / `app` main trees (only a comment in
  `feature-browser/.../BrowserFeature.kt` noting the WebView screen
  arrives in Phase 5 — a comment, not code). ✓
- **No multi-queue system**: no matches for `multi-queue` /
  `MultiQueue` in `core-engine` / `core-data` main. ✓
- **Host-history table, speed limiter (2.5), per-host learned-limits
  settling (2.6), `WAITING_NETWORK` / network callbacks (2.11),
  Supervisor/Doctor heal ladder (2.12)**: these DO exist in the current
  tree — but they were built by the later combined phases under spec 008
  (2.5, 2.6, 2.11, 2.12), NOT by the 2.4 change set (spec 007). The
  2.4 work added none of them; the check confirms 2.4 itself leaked no
  forbidden scope. The presence of these features is the later phases'
  intended scope, recorded here so the grep result is not misread as a
  2.4 leak.
- The per-run in-memory host cap (spec FR-005) is explicitly adopted by
  2.4 and is not a learned-limits table. ✓

## Deferred FR-008 handoff (T055)

The matching-download capture mechanism (file name + size + ETag → fresh
URL to the engine) is Phase 4.4/5.5 implementor work, not built or wired
in this phase. The 2.4 harness proves only the engine side (the
`LinkRefresher` contract via the test double, T035). The capture is an
open handoff for the 4.4/5.5 implementors, not a passed proof.

## Open on-device rows (not claimed passed)

- Notification tap → referrer page in the in-app browser.
- Literal expired-link flow on a real device.
- `POST_NOTIFICATIONS` denied behaviour.
