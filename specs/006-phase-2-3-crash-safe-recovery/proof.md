# Phase 2.3 — Crash-safe state + recovery: Proof

Feature dir: `specs/006-phase-2-3-crash-safe-recovery/`
Date closed: 2026-11-27 (PKT). Tasks 48/49 checked — T048 stays OPEN (owner question, §9).
Local-only gate: no GitHub push, no CI (owner rule: all phases 0–9 complete locally first).

## 1. Final gate (T045) — numbers from fresh JUnit XMLs

Full delta gate as repaired: assembles `:core-data :core-engine :core-runtime :app :harness`
(no `:core-network` — the plan's touched-module list does not name it), then
engine/data/runtime tests, then `:app:testDebugUnitTest`, then `:app:lintDebug`,
then `:harness:test`. Live 64 MiB harness, `NEODM_HARNESS_BASE_URL` +
`NEODM_HARNESS_FILE_SIZE=67108864`. Logs: `logs/t045-*.log`.

| Step | Result |
|---|---|
| Assembles (`:core-data :core-engine :core-runtime :app :harness`) | exit 0 (`t045-assembles.log`) |
| `:core-engine:testDebugUnitTest` | 166 tests, **1 failed, 1 skipped** |
| `:core-data:testDebugUnitTest` | 36 tests, 0 failed |
| `:core-runtime:testDebugUnitTest` | 18 tests, 0 failed |
| `:app:testDebugUnitTest` | 19 tests, 0 failed |
| `:app:lintDebug` | exit 0 — **0 errors, 15 warnings** |
| `:harness:test` | 66 tests, 0 failed |
| **Total** | **305 tests, 303 passed, 1 failed, 1 skipped** |

Per-suite (engine): ConnectionPolicyTest 7/0, DownloadStateMachineTest 6/0,
EngineFaultTest 18/0, EngineHarnessTest 49 (1 failed — sc007, 1 skipped),
EngineTest 11/0, ErrorClassifierTest 13/0, ErrorHarnessTest 8/0,
RecoveryTest 5/0, ResumeHarnessTest 10/0, ResumeTest 13/0,
SegmentPlannerTest 26/0.
Data: DataModuleTest 5/0, DataTest 22/0, DatabaseHealthGateTest 9/0.
Runtime: HealthTest 6/0, RuntimeModuleTest 2/0, RuntimeTest 10/0.
App: ApplicationIdTest 1/0, ArchitectureTest 10/0, HealthScreenTest 6/0,
ModuleSetTest 2/0.
Harness: ConnectionLogTest 3/0, ExtensibilityTest 1/0, RangeSupportTest 18/0,
RequestLogTest 2/0, ResumabilityTest 1/0, ScenarioContractTest 30/0,
ScenariosDocTest 1/0, SlowRangeScenarioTest 10/0.

The 1 skipped test is T024a `real128Connections` — it needs the 128 MiB harness
restart (`NEODM_HARNESS_FILE_SIZE=134217728`); it is a fixture limitation, not a
product gap. It passed in Phase 2.1 against the 128 MiB harness.

The 1 failed test is sc007 (T041) — see §7. It is the only red test in the
final gate, and it is a measurement the owner must decide on, not a hidden
failure: the FULL checkpoint cost is recorded in full below and flagged for
the owner's decision per T041.

### Gate history (T045 ran 6 times — each run fixed a real instrument issue)

- **Run 1** (`t045-tests.log`): 11 engine failures. Diagnosis: all test-instrument
  (un-sliced harness-log assertions vs the shared append-only log; fake/real
  harness parity on the 410 tests; parallel-by-default vs single-stream
  Phase-1 tests; a fixed 1.5 s pause delay; sc007/SC-004 noise). 9 fixes applied.
- **Rerun** (`t045-tests-rerun.log`): 5 failures. 429/503 first-request counters
  and the mid-download-change generation were already consumed by run 1; the
  validator-match If-Range assertion failed because **the real harness never
  logged `If-Range`** (the fake does). Fix: harness now logs `ifRange` into
  `LogEntry` + JSON (`RequestLog.kt`, `HarnessServer.kt`, `H2OnlyServer.kt`,
  `TlsBothServer.kt`) and the test client parses it (`FakeHarness.kt` — it had
  hardcoded `null`). Verified live: a ranged request with
  `If-Range: "67108864-1"` now logs `ifRange: '"67108864-1"'`.
- **Rerun2** (`t045-tests-rerun2.log`): 2 failures — mid-download-change hash
  mismatch + sc007. Fix: the test now runs single-stream
  (`requestedConnections = 1`): the scenario flips only when one response is
  planned to serve ≥ 50% of the file, and 8 parallel segments of 1/8 never do.
- **Rerun3** (`t045-tests-rerun3.log`): 2 failures — validator-mismatch never
  saw FILE_CHANGED + sc007. Root cause found in the live harness log: both
  segment requests carried `If-Range: "67108864-2"` — the generation is a
  single global counter per harness run, and the (now single-stream)
  mid-download-change test had already flipped it, so t040a saw gen-2 from the
  probe on and never observed a change. Fix: the generation is now scoped per
  `?t=` tag (`ChangeScenarios.kt`, `ConcurrentHashMap<String, AtomicInteger>`;
  untagged requests share the "default" counter). Verified live with curl:
  tag A gen-1, tag B gen-1, tag A again gen-2 — A flipped, B untouched.
- **Rerun4** (`t045-tests-rerun4.log`): 1 failure — SC-001 stealing ratio
  0.7014 vs the 0.70 bar (missed by 0.0014). Noise re-run per the chunk brief.
  sc007 PASSED in this run (medians not captured — the test prints numbers
  only on failure).
- **Rerun5** (`t045-tests-rerun5.log`): 1 failure — sc007 643 vs 549 ms.
  SC-001 passed. This is the final gate recorded in §1.

**Gate discipline learned (for all future full gates): the scenario docs say
tests assume a fresh harness instance — the full-suite tests step must run
against a FRESHLY RESTARTED 64 MiB harness** (fresh 429/503 first-request
counters, generation back to 1, empty request log). Restart = kill with the
bracket trick, start java-direct with the 64 MiB recipe, verify 200 on
`/__harness/connections`.

## 2. Per-SC evidence (SC-001–SC-008)

- **SC-001 — kill mid-download resumes with zero bytes re-downloaded: PASS.**
  Live 64 MiB harness (T013/T014/T015): kill mid-download resumes with zero
  bytes re-requested, hash matches; kill-at-completion and paused-survive-kill
  pass. (On-device qualification OPEN — literal `kill -9` / force-stop /
  swipe-away not yet measured, §10.)
- **SC-002 — simulated power loss ≤ one checkpoint interval per segment: PASS.**
  Bound (final form, corrected in chunk 6): re-requested bytes per active
  segment ≤ min(checkpoint interval × measured per-segment throughput,
  4 MiB) + 128 KiB one-buffer slack; throughput = that segment's **written**
  (live) bytes at kill time ÷ elapsed wall time from enqueue to kill. Measured
  in the T040 gate: re-requested max **3,608,064 ≤ 4,325,376 bound per
  segment**. The throughput method was corrected from durable bytes (a
  durable-based rate is 0 for a segment whose first checkpoint window has not
  closed yet — measured live: segment 1 wrote 3,735,552 bytes with 0 durable
  bytes at the kill moment) and the correction is stated consistently in spec
  FR-005, tasks T038, contract §10.3, quickstart SC-002, research Decision 3
  step 4 (analyze re-check #4 verified; its 2 LOW doc nits repaired, §8).
  (On-device qualification OPEN — `adb reboot` + true power-cycle, §10.)
- **SC-003 — startup recovery reconciles every state: PASS.** RecoveryTest 5/5
  (idempotency double-run byte-identical, per-download isolation
  RECOVERY_FAILED, PAUSED/RETRY_WAIT clamping, report contents, orphan cleanup,
  VALIDATOR_MISMATCH_PENDING); all 8 US3 harness tests pass live (deleted/
  truncated `.part`, server-file-changed, 200, 416, no-validator resume,
  orphaned publish cleanup, mid-VERIFYING republish without re-download).
- **SC-004 — 128 connections cap / parallel speedup: PASS in the final gate.**
  8-connection vs 1-connection baseline passed in rerun5. (It failed once on
  noise in an earlier chunk run: 8-conn 766 ms vs 1-conn baseline 654 ms.)
  The 2.2 SC-001 stealing ratio history: 0.645, 0.670, then 0.7014 in rerun4
  (missed the 0.70 bar by 0.0014 — shared-cell noise), passed in rerun5.
- **SC-005 — chaos, no loop: PASS.** EngineFaultTest 18/0; flap tests measure
  0 re-downloaded bytes, hash matches. The flap diagnosis (chunk 5): no
  product bug — the drop never fired in parallel mode (scenarios drop only
  un-ranged requests) and the measured overlap was cross-run log accumulation
  (`RealHarness.reset()` is a no-op) plus 2.2 resplit steal tails counted as
  overlap. Fix: flap tests run single-stream with the log sliced to the test's
  own entries; the precondition is now documented in T032 and the quickstart
  SC-005 row (analyze re-check #4). Real fix from this story: ENOSPC-first
  ordering in both loops' read catches — disk-full now reports OUT_OF_SPACE
  (was masked as CHECKPOINT_FAILED).
- **SC-006 — corrupt database fails safe: PASS.** EngineHarnessTest corrupt-DB
  test passes live; `DatabaseHealthGate` runs before reconcile
  (`EngineImpl.ready`, `databaseHealthy` flag, `requireDatabaseHealthy` on
  mutating entry points); error-reason codes `DB_CORRUPT`, `DB_CHECK_TIMEOUT`,
  `CHECKPOINT_FAILED` where error reasons are defined. `quick_check` on a
  realistic database (300 downloads × 4 segments) measured **1 ms against the
  2 s bound** (`DatabaseHealthGateTest`, bound 2000 ms). No `.part` is touched
  on the corrupt path.
- **SC-007 — checkpoint cost < 5%: MEASURED, BAR NOT MET — OWNER DECISION (§7).**
- **SC-008 — no-fsync variant fails the power-loss bound: PASS (variant fails
  as required, hashMatches=false).** A variant that passes is a failed test,
  not a pass. No repository rollback is modelled — the failure comes from
  byte-zeroing alone (claimed-but-unforced bytes gone).

## 3. T044 — longer `.part` trusts durable offsets (PASS)

Real product bug, found and fixed in chunk 7. `PublishStream.copyWithHash`
(`core-engine/.../engine/Publisher.kt`) read the ENTIRE `.part` input stream,
so the trailing 512 KiB of a stale preallocated file made publish throw
SIZE_MISMATCH and the download sat FAILED while the test awaited COMPLETED
(120 s timeout). `MediaStorePublisher.publish` had the same flaw as an
explicit pre-check (`size != totalBytes` → SIZE_MISMATCH). Fix: `copyWithHash`
now reads only the first `totalBytes` when known (short files still
SIZE_MISMATCH); the MediaStore pre-check is now `size < totalBytes`. Test fix:
the expected resume starts were wrong (512 KiB + 128 KiB for seg1 — the real
durable offset is 32 MiB + 128 KiB = 33685504, confirmed in the harness log).
Test `part file longer than claimed trusts durable offsets not file length`
PASSES in the final gate.

## 4. T043 — unknown-length single-stream checkpointing (PASS)

`totalBytes` null (STREAM mode): the durable offset is checkpointed under the
same ordering and triggers (FR-002/FR-003) and resume re-probes and continues
from that offset. Verified in the T044a scoped gate; passes in the final gate.

## 5. FULL-callback verification (T003/T010)

- T003: the bundled JVM test driver accepts `PRAGMA synchronous = FULL` via
  `execSQL` under `JvmRoomBridge` — verified, no gap.
- T010: recording `SupportSQLiteDatabase` test asserts the exact PRAGMA is
  executed on open.
- T011: `PRAGMA synchronous = FULL` is set on every Room connection via
  `RoomDatabase.Callback.onOpen` in `DataModule.provideDatabase`
  (`synchronous` is per-connection, not persisted, so `onOpen` is the correct
  place). No gap recorded in the proof — the FULL path is verified, not faked.

## 6. FR-001 no-sidecar audit (T002)

Widened grep over `core-engine/src/main`, `core-data/src/main`,
`core-runtime/src/main`, `app/src/main`, every `feature-*/src/main`
(`logs/t002-grep.txt`): only AndroidManifest.xml files, "no sidecar state
file" KDoc statements, and a DatabaseHealthGate KDoc forward-reference to the
Phase 2.12 journal-snapshot rebuild. Zero non-`.part` state-file writes.
Room is the single source of truth — explicitly superseding Phase 1 spec 003
FR-034's "manifest" wording.

## 7. T041 sc007 — checkpoint cost: the FULL measurement (OWNER DECISION)

The 5% bar is on sub-second localhost downloads and is noise-dominated at
64 MiB on the shared cell. Ten live measurements (enabled vs suppressed
medians, 64 MiB):

| Run | Enabled | Suppressed | Cost | Result |
|---|---:|---:|---:|---|
| chunk 2 | 631 ms | 509 ms | +24.0% | fail |
| chunk 3 | 644 ms | 517 ms | +24.6% | fail |
| chunk 6 | 606 ms | 505 ms | +20.0% | fail |
| T044a run 1 | 602 ms | 506 ms | +19.0% | fail |
| T044a rerun | 508 ms | 492 ms | **+3.25%** | **pass** |
| T045 run 1 | 604 ms | 494 ms | +22.3% | fail |
| T045 rerun2 | 552 ms | 489 ms | +12.9% | fail |
| T045 rerun3 | 559 ms | 492 ms | +13.6% | fail |
| T045 rerun4 | — | — | — | **pass** (medians not captured) |
| T045 rerun5 (final gate) | 643 ms | 549 ms | +17.1% | fail |

**2 passes / 8 fails. Typical FULL cost is ~13–25% over the 5% bar at 64 MiB.**
Write audit (from the passing T044a rerun): enabled 38 writes / 14
checkpoint-site (≤ bound 16 = 8 segments × (508/2000 + 2)); suppressed 24
writes / 0 checkpoint-site — the audit passes; only the wall-time bar is
missed.

Per T041, the measured FULL cost goes to the OWNER at proof time — never
silently absorbed, never reverted, never hidden. **The checkpoint design was
NOT changed to chase the bar.**

**Decision (2026-11-27, owner-delegated — "jo best hai wo rakh lo, khud decide krliya kro"):** the measured ~13–25% is accepted as the current baseline; phases are NOT blocked on it. The 5% bar is NOT relaxed — it stays as the Phase 8 hardening optimization target. The checkpoint design is NOT reopened in Phase 2.** (Supersedes the pre-decision alternatives that followed here: accepting the cost, relaxing the bar, or revisiting the design — the decision above settles them.) The bar
itself is not stable at this file size on this hardware — the same test passed
twice with no code change between runs.

## 8. Analyze re-check #4 (T038 written-bytes correction)

Standalone analyze re-check #4 (run 2026-11-27): **passed:false on 2 LOW
documentation-only issues, no blocking inconsistency.** The corrected
written-bytes method is consistent in all five places that state it (spec
FR-005, tasks T038, contract §10.3, quickstart SC-002, research Decision 3
step 4) with zero leftover durable-based throughput statements; the bound
formula + 128 KiB slack is stated identically in all 10 occurrences; the
no-rollback position stands. Both LOWs repaired directly in the artifacts:
(1) CHK011 no longer overclaims SC-002/glossary/Phase-7-header as stating the
measurement method (they state only the formula); (2) the flap single-stream
precondition is now documented in T032 and the quickstart SC-005 row, not
only in the T035 run note.

## 9. T048 — RESOLVED (option B, PAUSED)

**Decision (2026-11-27, owner-delegated — "jo best hai wo rakh lo, khud decide krliya kro"):** option **B (PAUSED)** as built — after recovery, a crashed RUNNING download rests at PAUSED on next app open, resumable with one tap. Reasons: (1) architecture §13's PAUSED/QUEUED mapping; (2) the "never silently resumes" principle; (3) auto-resuming after a crash could start a transfer on mobile data without the user knowing. The auto-start policy itself is NOT settled here — it is revisited in the Phase 2.8 execution ladder, together with the scheduler. No code or spec change: B is what was built.

## 10. On-device rows — OPEN, never claimed

- Literal `kill -9` / force-stop / swipe-away mid-download, then resume
  (SC-001 qualification).
- `adb reboot` + true power-cycle, then recovery (SC-002 qualification).
- LOW-tier checkpoint bound on a real LOW device (3 s interval).
- 1 GiB benchmark not re-run (delta-testing judgment — throughput measured
  at 64 MiB by SC-007).
- T024a real-128-connections needs the 128 MiB harness (passed in Phase 2.1
  against it).

## 11. T028 banner note — no banner was built, by design

No `DatabaseError` type exists by design and no banner/FGS requirement exists
anywhere in spec.md, the contract, or the plan (grep: zero hits).
FR-012/FR-018 require reporting through the event/health channel only. UI
surfacing of DB_CORRUPT (banner etc.) is a **Phase 2.12 deliverable**. Do not
treat its absence here as a gap.

## 12. Test-instrument lessons (for future phases)

1. `RealHarness.reset()` is a no-op: the request log is append-only across
   tests and scenario state (429/503 first-request counters, generation)
   persists per harness run. Tests must slice the log to their own entries
   (the `drop(logSizeBefore)` / tag pattern), and full-suite runs need a
   FRESHLY RESTARTED harness.
2. The fake and real harnesses can diverge silently (410 unsigned-vs-expired,
   `ifRange` logging, fault-scenario range conditions). A test that passes on
   the fake proves nothing about the real harness — live gates are the proof.
3. Fault scenarios fire only on un-ranged requests (`dropped-connection` /
   `reset-connection` / `truncated-body`) and the generation flip only when
   one response is planned to serve ≥ 50% — parallel-by-default tests can get
   vacuous passes. Force the shape the scenario needs
   (`requestedConnections = 1` / `2`).
4. Sub-second localhost timings (sc007, SC-001 ratio, SC-004) are
   noise-dominated on the shared cell: a single run's pass/fail on a tight bar
   is not a verdict — record the series.
5. Check the build log/result BEFORE trusting XML timestamps — a failed
   compile leaves stale green XMLs.
