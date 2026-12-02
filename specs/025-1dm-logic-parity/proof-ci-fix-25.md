# Proof — CI-fix-25: DataTest splitSegmentTx fault test (returning failure)

**Date:** 2026-12-03 ~02:30 PKT
**CI run:** GitHub Actions 46949331133, commit `d8e6634` (CI-fix-24 tree), step 8 "Unit tests" FAILED.
**Run totals:** 576 tests, 1 failure, 1 skipped (`:app` 465/465 + `:automation` 32/32 green;
`:core-data` 79, 1 failure; other modules up-to-date/cached, did not re-run).
**Scope:** test infrastructure only — `core-data/src/test/java/com/dreamsofts/neodm/data/JvmRoomBridge.kt`
+ a permanent regression test. No production code changed. No test weakened, deleted, or skipped.
No push, no CI run (parent does ONE push + ONE CI run after this lands green).

## 1. The failing test

- **Class:** `com.dreamsofts.neodm.data.DataTest`
- **Method:** `splitSegmentTx fault inside the real Room transaction leaves the table byte-identical`
  (`DataTest.kt:517`, assertion at line 587)
- **Full failure message (from the CI test-reports artifact 15643073459, extracted at
  `~/workspace/cifix24b-reports/`):**

```
java.lang.AssertionError: victim row unchanged after a mid-transaction fault
expected:<[SegmentEntity(id=1, downloadId=1, segmentIndex=0, startByte=0, endByte=999,
  downloadedBytes=400, state=RUNNING),
  SegmentEntity(id=2, downloadId=1, segmentIndex=1, startByte=1000, endByte=1999,
  downloadedBytes=0, state=PENDING),
  SegmentEntity(id=3, downloadId=1, segmentIndex=2, startByte=2000, endByte=2999,
  downloadedBytes=100, state=RUNNING)]>
but was:<[SegmentEntity(id=1, downloadId=1, segmentIndex=0, startByte=0, endByte=999,
  downloadedBytes=400, state=RUNNING),
  SegmentEntity(id=2, downloadId=1, segmentIndex=1, startByte=1000, endByte=1999,
  downloadedBytes=0, state=PENDING)]>
```

The victim row is unchanged (the faulted split correctly did not commit its shorten) but a row is
**missing** from the after-fault list: seg3 (id=3, the last insert) is gone. This is the same
signature as CI-fix-23 flake #7 — the after-fault list missing seg3 — not a new failure mode.

The test seeds a download + 3 segments via `repository.insert` / `insertSegment`, reads
`beforeSegments` (3 rows), calls `repository.splitSegment` with
`FaultHooks.failSplitAfterVictimShorten = true` (throws
`IllegalStateException("injected: split fault after victim shorten")` after the victim shorten,
inside the transaction), then asserts the table is byte-identical. File-backed DB (temp file, not
`:memory:`), `JournalMode.TRUNCATE`, `allowMainThreadQueries()`.

## 2. Why the CI-fix-23 fix did not hold

CI-fix-23 (proof: `proof-ci-fix-23.md`) diagnosed a two-paths-one-sqlite3-handle race — the legacy
`withTransaction` path and the pool (`PassthroughConnection`) path stepping statements on one shared
sqlite3 handle with no common lock; a diagnostic run even crashed the test JVM with SIGSEGV in
`sqlite3DbMallocRawNN` — and fixed it test-only with a `SynchronizedConnection` in
`JvmRoomBridge.kt`, serializing every native call on one per-connection monitor. It passed 5
consecutive local runs (79/0 each) and then failed again on CI with the same signature.

It did not hold because **it fixed only half the race**. Serializing individual native calls
prevents two threads from stepping statements concurrently (the SIGSEGV), but it does **not**
stop two logical transactions from sharing one native transaction and one transaction stack.
Room 2.8.5 in compat mode drives the one shared `SQLiteConnection` through two paths on different
threads, and both paths call the same `BundledDriverDatabase.beginLocked` / `endTransaction`:

- the legacy `withTransaction` path (transaction executor, `limitedParallelism(1)`), and
- the pool path (`PassthroughConnection.useConnection` — the DAO reads inside `withTransaction`
  and the InvalidationTracker refresh, on `arch_disk_io` threads).

The bridge's `txStack` (ArrayDeque of levels) + `txFailed` are shared global state with **no thread
ownership**. A refresh transaction and a test transaction can nest levels on each other; a failed
level in one poisons the shared `txFailed`, and the other one's end then ROLLBACKs the whole native
transaction — including the first one's already-visible writes. CI-fix-23's monitor never addressed
this because the interleaving happens at transaction level, not at statement-step level: each
individual call is correctly serialized, the *sequence* is still wrong.

## 3. Root cause (proven, not theorised)

Decompiled Room 2.8.5 + sqlite 2.6.2 from the Gradle cache (jadx 1.5.2) and verified the ground
truths: `withTransaction` runs its block on a `limitedParallelism(1)` transaction executor;
`PassthroughConnection.transaction()` issues raw `BEGIN …` / `END TRANSACTION` / `ROLLBACK
TRANSACTION` unconditionally, even for nested calls; `PassthroughConnectionPool.useConnection`
reuses one confined connection per call over ONE lazy shared `SQLiteConnection`;
`InvalidationTracker.refreshVersionsAsync()` launches a coroutine named "Room Invalidation Tracker
Refresh" on the `arch_disk_io` dispatcher. Combined with the transaction context's
`limitedParallelism(1)`, all begins/ends of one logical transaction happen on the same thread.

Reproduction: 8 isolated full-suite runs were all green (the race needs the refresh to interleave
with the fault window — ~2% per iteration). A 150-iteration amplifier of the exact fault scenario
(temp test, fresh temp DB per iteration) **reproduced the failure 3 times in 150 iterations
(~2% per-iteration rate)**: iteration 4 = the exact CI signature (seg3 missing after fault);
iterations 14, 15 = `expected:<500> but was:<400>` (control split total without seg3 — same root
cause, seg3 already gone). Run log: `~/workspace/cifix25-repro-amp1.log` (50s, BUILD FAILED).

A temporary diagnostic build of the bridge (every begin/end logged with thread, stack size, native
state, `txFailed`, caller — 975 DIAG lines, extracted to `/tmp/cifix25-diag.txt`) captured the
mechanism for iteration 4's DB (`db@2103202862`):

```
arch_disk_io_3 @Room Invalidation Tracker Refresh#48  BEGIN-NATIVE + BEGIN   (stack 0→1)
   — the refresh OWNS the native transaction
Test worker                                           BEGIN                   (stack 1→2)
   — the test thread's insert (seg3) NESTS on the refresh's transaction; never independently committed
Test worker                                           END                     (stack 2→1, levelOk=true)
arch_disk_io_0 @coroutine#49                          BEGIN IMMEDIATE         (stack 1→2)
arch_disk_io_0 @coroutine#49                          BEGIN DEFERRED          (stack 2→3)
arch_disk_io_0 @coroutine#49                          END                     (stack 3→2, levelOk=true)
arch_disk_io_0 @coroutine#49                          END                     (stack 2→1, levelOk=false)
   — the fault threw; the split's outer level ends unsuccessfully, poisoning shared txFailed=true
arch_disk_io_3 @Room Invalidation Tracker Refresh#48  END                     (stack 1→0, levelOk=true)
   → END-OUTER levelOk=true commit=false → ROLLBACK
   — the refresh's end rolls back the WHOLE native transaction, including seg3's insert
```

Victim seg1/seg2 were inserted in earlier committed transactions, so they survive unchanged —
exactly the CI signature (3 rows expected, 2 found, victim unchanged). The same mechanism also
explains CI-fix-23's QueueTest manifestation (expected `[3, 2, 1]`, got `[2, 1]` — last insert
missing). The diagnostic patch was reverted before the fix landed; the DIAG trace above is the
record.

## 4. The fix

**File:** `core-data/src/test/java/com/dreamsofts/neodm/data/JvmRoomBridge.kt` — test infrastructure
only. The `SynchronizedConnection` from CI-fix-23 is **kept** (it is still needed for statement
stepping); this fix adds the missing transaction-level serialization on top of it.

`BundledDriverDatabase` now tracks the owning thread of the current outermost transaction
(`txOwner: Thread?`, set when the stack goes 0→1, cleared when it empties):

- `beginLocked`: after the stale-stack reconciliation, if the stack is non-empty and the current
  thread is not `txOwner`, **wait** (`(lock as java.lang.Object).wait()` in a loop) until the
  stack empties — i.e. until the open transaction ends — instead of nesting on it. A begin on
  the owning thread is a nested level and proceeds without waiting.
- `endTransaction`: when the stack empties, clear `txOwner` and `notifyAll()`.
- `close()`: clear `txOwner` and `notifyAll()` (so a waiter cannot hang on a closed DB).
- The stale-stack reconciliation clear also clears `txOwner`.
- Header KDoc documents the rule ("One transaction at a time") alongside the CI-fix-23
  "One monitor for two paths" bullet.

**Why this cannot deadlock:** each logical transaction runs on ONE thread (transaction context is
`limitedParallelism(1)`; a pool `transaction()` brackets one suspend call with no dispatcher switch
inside), so a begin on a different thread while a transaction is open is always a *concurrent*
transaction, never a nested level of the open one. The waiter holds nothing the owner needs
(`wait()` releases the bridge lock while waiting), and the owner always ends on its own. A nested
begin on the owning thread never waits.

**Expected post-fix trace:** refresh begins → insert's begin waits → refresh ends (COMMITs its own
log DELETE) → insert proceeds and COMMITs seg3 → split proceeds, faults, ROLLBACKs only the victim
shorten → after-read 3 rows.

## 5. Regression guard

The amplifier is kept as a permanent test, renamed and documented (not the temp file):
`core-data/src/test/java/com/dreamsofts/neodm/data/SplitSegmentTxRaceTest.kt` — runs the exact
DataTest split-fault scenario 150× in one JVM, fresh temp DB per iteration, fails fast after 3
failures. Pre-fix it fails ~2% of iterations (3 in 150); post-fix it is green. If it ever fails
again, the bridge transaction serialization regressed — see `JvmRoomBridge` (`txOwner`) and this
proof.

## 6. Scoped test results (exact counts, parsed from JUnit XML with ElementTree)

All runs use the shared 2048m daemon (`-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`), `--no-build-cache`, fresh log per run,
`cleanTestDebugUnitTest` before each run (so every run actually executes — `--no-build-cache`
alone does NOT defeat Gradle up-to-date checks; 7 of the first 8 "runs" in this lane were
UP-TO-DATE no-ops).

| Run | Log | Result |
|---|---|---|
| Amplifier pre-fix (150 iterations) | `~/workspace/cifix25-repro-amp1.log` | **BUILD FAILED — 3 failures** (iterations 4, 14, 15; iteration 4 = exact CI signature) |
| Amplifier post-fix #1 | `~/workspace/cifix25-amp-fix1.log` | BUILD SUCCESSFUL — 150 iterations, 0 failures |
| Amplifier post-fix #2 | `~/workspace/cifix25-amp-fix2.log` | BUILD SUCCESSFUL — 150 iterations, 0 failures |
| Amplifier post-fix #3 | `~/workspace/cifix25-amp-fix3.log` | BUILD SUCCESSFUL — 150 iterations, 0 failures |
| Full `:core-data` #1 | `~/workspace/cifix25-full-fix1.log` | BUILD SUCCESSFUL |
| Full `:core-data` #2 | `~/workspace/cifix25-full-fix2.log` | BUILD SUCCESSFUL |
| Full `:core-data` #3 | `~/workspace/cifix25-full-fix3.log` | BUILD SUCCESSFUL |
| Full `:core-data` #4 | `~/workspace/cifix25-full-fix4.log` | BUILD SUCCESSFUL |
| Full `:core-data` #5 | `~/workspace/cifix25-full-fix5.log` | BUILD SUCCESSFUL — XML total **80 tests, 0 failures, 0 errors, 0 skipped** |
| Full `:core-data` FINAL (renamed regression test) | `~/workspace/cifix25-full-final.log` | BUILD SUCCESSFUL — XML total **80 tests, 0 failures** (DataTest 22/0 incl. the fault test; `SplitSegmentTxRaceTest` 1/0, "150 iterations, 0 failures") |
| Neighbour `:feature-browser` (uses the same bridge in HistoryPerfTest) | `~/workspace/cifix25-fb1.log` | BUILD SUCCESSFUL — XML total **318 tests, 0 failures, 0 errors, 0 skipped** |

Total post-fix evidence: 6 full `:core-data` runs × 80 tests (each including the 150-iteration race
test) + 3 standalone amplifier runs = **480 tests + 1,200 race iterations, 0 failures**. The
pre-fix 8 isolated full-suite runs were also green — the race only shows under the amplifier or on
CI load, which is why the loop guard is kept permanently.

## 7. What was NOT changed

- No production code touched. No test weakened, deleted, or skipped (the fault test is unchanged;
  the suite grew 79 → 80 tests by the added regression guard).
- `SynchronizedConnection` kept as-is. The warn-before-data dialog, Beta.6 APK, Batches A–H, and
  the CI-fix-23/24 fixes are untouched. MCP / NIA / dual-connection not re-added.
- Temporary files reverted/deleted from the tree before landing: the diagnostic bridge patch
  (restored from `JvmRoomBridge.kt.orig`, backup deleted), the temp amplifier
  (`Cifix25ReproTest.kt` — renamed to the permanent `SplitSegmentTxRaceTest.kt`).
  Diagnostic script `~/workspace/cifix25-bridge-diag.py` and run logs `~/workspace/cifix25-*.log`
  live outside the repo.

## 8. Honest CI caveat

Local green is not a CI proof: the race is timing-dependent (~2% per fault-scenario iteration
locally) and CI runs under different load. What is proven locally is the mechanism (DIAG trace),
the reproduction (3/150 pre-fix), and the fix holding across 1,200 post-fix iterations plus 6
consecutive full suites. The permanent 150-iteration guard runs on every CI invocation, so if the
race ever returns, CI will catch it in `:core-data` itself instead of as a one-off flake.
