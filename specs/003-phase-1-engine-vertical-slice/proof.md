# Proof — Phase 1: Core Engine Vertical Slice

**Feature**: `003-phase-1-engine-vertical-slice` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Tasks**: `tasks.md` (56/62 checked; see §6)

This is the SC-007 deliverable (T057). Every "done" below cites a test, a
harness run, or an on-device check (SC-009). Anything without such evidence
is recorded **open**, never claimed.

## 1. Verification gate (T058, T061, T062) — GREEN

All runs local via `./sandbox/run-build.sh` (never pushed to GitHub, never
ran CI — owner local-first rule). Final full gate, 2026-11-26 ~14:11 PKT:
**BUILD SUCCESSFUL in 4m 26s, EXIT=0.**

| Suite | Tests | Failures | Notes |
|---|---|---|---|
| `:harness:test` | 53 | 0 | Phase 0 baseline was 52; +1 from the new `redirect-loop` scenario (T002/T003) |
| `:core-engine:testDebugUnitTest` | 58 | 0 | Incl. EngineHarnessTest, ResumeTest, ResumeHarnessTest, EngineFaultTest, ErrorClassifierTest, ErrorHarnessTest |
| `:core-data:testDebugUnitTest` | 13 | 0 | Room v1 schema + DAO round-trips + validation |
| `:core-network:testDebugUnitTest` | 31 | 0 | ProbeTest + ProbeHarnessTest + NetworkModuleTest |
| `:core-runtime:testDebugUnitTest` | 18 | 0 | RuntimeTest + HealthTest + RuntimeModuleTest |
| `:app:testDebugUnitTest` | 19 | 0 | Incl. ArchitectureTest (FR-044/45/46 absence assertions) + HealthScreenTest |
| **Total** | **192** | **0** | 0 skipped |
| Assembles (`:app`, `:core-engine`, `:core-data`, `:core-network`, `:core-runtime`) | — | — | All BUILD SUCCESSFUL |
| `:app:lintDebug` | — | **0 errors** | 14 warnings (see §4) |

Re-verification after the two one-line close-out fixes (§3): `:app:assembleDebug
:app:testDebugUnitTest :app:lintDebug` — BUILD SUCCESSFUL in 3m 32s, app tests
19/19, lint 0 errors, 14 warnings. (T062 final delta verification.)

JUnit XMLs: `~/toolchain-scratch/sandbox-test/<module>/build/test-results/`
(latest run); logs: `/tmp/phase1-t058-final.log`, `/tmp/phase1-app-delta.log`.

## 2. Success criteria (SC-001–SC-009)

| SC | Verdict | Evidence |
|---|---|---|
| SC-001 (V2) — 100 MB+ file end to end on a real phone, hash matches | **OPEN** | No real phone available to me (owner tests on his device after the full plan). Harness-side equivalent green: `EngineHarnessTest` range-ok downloads end to end and publishes with matching hash (SHA-256 verified against the deterministic harness file). Not claimed as the on-device row. |
| SC-002 (V3) — kill mid-download, reopen, 0 bytes re-downloaded, hash matches | **OPEN** | No phone. Harness-side equivalent green: `ResumeHarnessTest` dropped/reset-connection recovery + `ResumeTest` pause-fsync/durability-ordering (fsync before Room commit). Not claimed as the on-device row. |
| SC-003 (V4) — pause→resume unchanged, no byte range fetched twice, hash matches | **DONE** | `ResumeHarnessTest` (7 tests) + `ResumeTest` (10 tests), all green; harness request-log assertions show no byte range fetched twice on unchanged-file resume. |
| SC-004 (V5) — pause→resume after file change restarts from zero, never splices, hash matches new file | **DONE** | `ResumeHarnessTest` mid-download-change (5.6 s) — restarts from zero, matches the new file. `ResumeTest` validator-mismatch / weak-etag / no-validator restarts all green. |
| SC-005 (V1) — probe matrix vs harness | **DONE** | `ProbeTest` + `ProbeHarnessTest` (core-network, 31 tests, 0 failures): range-ok, no-range, head-405, weak-etag, chunked, range-200, redirect-chain, redirect-loop (>20 hops → TOO_MANY_REDIRECTS), text/html trap, traversal Content-Disposition. |
| SC-006 (V6) — error taxonomy on harness faults | **DONE** | `ErrorClassifierTest` (13) + `ErrorHarnessTest` (8), all green: 429 honours Retry-After (cap 300 s), 404 fails at once with no retry, truncated-body never completes short (watchdog drops + re-queues from offset, finishes whole), 507 never-retry, 410 → LINK_EXPIRED with no retry. |
| SC-007 (V8) — this proof report exists, passes parent review | **DONE (this file)** | Contains test results (§1), hash matches (§2), open on-device rows (§5), 1 GiB benchmark status (§5). Parent review pending. |
| SC-008 (V7) — injected fault → FAILED/DEGRADED, app alive; descriptor registered; tier reported | **DONE** | `EngineFaultTest` (4 tests) + `HealthTest` + `HealthScreenTest`, all green. `FaultInjector` lives in the debug source set only — verified: no `FaultInjector` reference in any `src/main` tree. Engine descriptor `core-engine` registered at app start; device tier reported on the Health screen. |
| SC-009 (V9) — no unproven claims | **DONE** | This file: every "done" cites a test or harness run above; every gap is listed open in §5. |

## 3. Fixes made during verification (product code, not test weakening)

No contract, assertion, or success criterion was weakened at any point.
Two real defects were found and fixed in `EngineImpl.kt`:

1. **Worker start race (the flaky-test root cause).** `startWorker`
   launched the coroutine and *then* put its handle in the `workers` map;
   under load the worker could run first, find no handle, and return
   silently — stranding the row in `QUEUED` forever. Proven by a timeout
   diagnostic: row `QUEUED`, server log showed the probe only, no download
   request, no retries, no error. Before the fix the suite failed a
   different test on each of 3 runs (3 → 1 → 1 failures, all 60 s timeouts
   on sub-second downloads). Fix: register the handle *before* launching
   (atomic `putIfAbsent`), pass the handle to `runWorker` as a parameter,
   and remove with `remove(id, handle)` so a finished worker never drops a
   newer worker's handle. After the fix: `:core-engine:testDebugUnitTest`
   58/58 green, then the full 192-test gate green.
2. **Injectable stall-watchdog threshold (testability seam).** The 20 s
   watchdog runs on real time while retry waits are injected as instant in
   tests, so a stalled attempt's full retry sequence could outrun a test's
   60 s window. `EngineImpl` now takes `stallWatchdogThresholdMs`
   (default = production 20 s per FR-033); tests pass 2 s. Production
   behaviour is unchanged. Effect visible: `truncated-body` went from
   ~20 s to ~2 s per attempt.

Two one-line close-out fixes (re-verified, §1): removed a dead
`SDK_INT < O` check in `DownloadService` (minSdk 29; lint ObsoleteSdkInt),
and replaced the middle-dot joiner in `progressText` with parentheses
(Hallmark Floor 10, §4).

## 4. Lint (T061) and Hallmark gate (T060)

**Lint**: `:app:lintDebug` — 0 errors, 14 warnings. All 14 are pre-existing
or intentional, none hidden:
- NewerVersionAvailable ×5 / GradleDependency ×3 — newer Compose BOM
  (2026.11.01) and OkHttp BOM (5.5.1) exist; pinned versions are deliberate
  (5.5.1 / lifecycle 2.11.0 require compileSdk 37, which Google has not
  published).
- ProxyPassword ×2 — sandbox proxy credentials in local `gradle.properties`
  (not committed).
- UnusedResources ×2 — `R.font.geist` (Phase 0).
- InsecureBaseConfiguration ×1 — `network_security_config.xml` (Phase 0).
- MissingApplicationIcon ×1 (Phase 0).
- ObsoleteSdkInt — fixed during close-out (see §3); no longer present.

**Hallmark gate (T060)** — Floor checklist applied to the two debug
screens (`DebugDownloadScreen.kt`, `HealthScreen.kt`) by inspection
(sloplint.mjs lints HTML/CSS, not Kotlin, so the web linter does not apply
to Compose sources): all colours/typography through `MaterialTheme` tokens
(no literals), no animation APIs at all, no italic headings, no gradients /
nested cards / emoji, no invented metrics (bytes-only when the total is
unknown — never a fabricated percentage). One fix applied: middle-dot
joiner in `progressText` → parentheses (Floor 10). One waiver, recorded:
status text renders the raw enum name (`RUNNING`, `RETRY_WAIT`, `NO REPORT`)
in capitals — a debug readout of the contract terms, not a designed label
(Floor 9 waived for debug screens only).

**Architecture boundaries (T059)**: `ArchitectureTest` passes in the app
suite — engine never imports UI, never calls browser/extractor/torrent/MCP/
automation; scope exclusions FR-044/45/46 asserted by absence (no
multi-connection/parallel-worker code, no NIA adaptive intelligence, no
engine dependency on browser/extractor/torrent/MCP/automation packages).

## 5. Open items — NOT claimed

| Row | Task | Status |
|---|---|---|
| On-device end-to-end (V2 / SC-001) | T038 | OPEN — no phone available; owner tests on his device after the full plan |
| On-device kill test + Wi-Fi→mobile switch (V3 / SC-002) | T044 | OPEN — same reason; the Wi-Fi→mobile procedure asserts ERROR → RETRY_WAIT → RUNNING, never PAUSED (no network callbacks in Phase 1) |
| True disk-full preflight (local ENOSPC → pause `OUT_OF_SPACE`) | — | OPEN — harness `disk-full` (507) only simulates the server side; a real filled-storage check needs a phone |
| 1 GiB publish benchmark (`.part` → publish copy time + throughput) | T056 | OPEN — no phone; numbers are data for a later decision and change no Phase 1 behaviour |
| Parent review of this report | SC-007 | PENDING — Phase 2 does not open until it passes |

## 6. Task status

`tasks.md`: 59/62 checked after this file and the final delta re-run
(T057, T061, T062 checked). Unchecked: **T038, T044, T056** — the three
on-device rows above, open by design. No GitHub push and no CI run happened
at any point in this phase (owner local-first rule).
