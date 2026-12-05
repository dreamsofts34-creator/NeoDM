# CI-fix-39 — EngineHarnessTest no-validator leg: the missed round-2 sibling

## 0. Failing test (CI evidence)

- **CI run 47488742971, commit d8f37835, job 145576370931** — job log
  `~/workspace/cifix39-ci-job-log.zip` (verified from the correct job log):
  `:core-engine` **523 tests, 1 failed, 67 skipped**.
- The one failure:
  `EngineHarnessTest > resume without validators restarts from zero instead of splicing blindly`
  — `AssertionError at EngineHarnessTest.kt:2197`.

## 1. Root cause — the missed sibling of ResumeTest's round-2 leg

The test asserted the **pre-Fix-3** behaviour: a paused row with no stored
validators must restart from zero (a plain GET, never `bytes=262144-`).
Round-2 Fix 3 (proof-ci-fix-38.md §11.3) changed exactly this in
`runSingleStream` — the resume re-probe now **adopts** fresh validators and
resumes from `trustedOffset`. The test's server (`range-ok`) always returns
a strong ETag + Last-Modified (FakeHarness.kt:817-818), so the re-probe
provides validators, the engine adopts them and resumes from 262144 — and
both old assertions fail (a `bytes=262144-` request IS sent; no plain GET
follows).

This is the **sibling of the ResumeTest leg that round 2 already fixed**
(`no-validator resume restarts instead of splicing blindly` → adopt leg
:308 + both-null leg :351). Round 2's sweep missed it because the sweep
searched the ResumeTest/ResumeHarnessTest family, not the
`EngineHarnessTest` `insertCraftedRow(noValidators = true)` call site.
Same treatment as ResumeTest :308/:351, applied here — no product code
changed; the production behaviour is the intended Bug B fix.

## 2. Fix — `EngineHarnessTest.kt` only (test-only)

- **Adopt leg** — the old leg is replaced by
  `` `no-validator resume adopts the re-probe validators and continues from the saved offset` ``
  (:2203 KDoc, :2217): same setup as the old leg (PAUSED, one RUNNING
  segment, 256 KiB durable, `range-ok`, tag `t020d`, `noValidators = true`),
  now asserts COMPLETED + gen-1 hash + full size, **adopted**
  `row.etag`/`lastModified` non-null, **no** `range == null` request in the
  tag-filtered log (the raw entries, not a mapNotNull'd list — dropping the
  nulls first would make the no-restart check vacuous; the round-2 lesson
  from ResumeTest), and exactly one non-probe transfer range starting at
  262144 (the `0-0` re-probe filtered out). The 1 MiB fake file is below
  the 2 MiB split floor, so no parallel upgrade fires — this pins the
  single-stream re-probe itself. Tag `t020d` is unique to this leg, so no
  `logBefore` slice is needed.
- **Both-null leg (guard kept)** —
  `` `no-validator resume restarts from zero when the re-probe also returns no validators` ``
  (:2255 KDoc, :2269): mirrors ResumeTest :351 in this class's idiom — a
  decorating `ProbeClient` delegates to the real `OkHttpProbeClient` but
  strips `etag`/`etagWeak`/`lastModified` from every probe result; the row
  is seeded in a local `EngineTestKit(server, probeClientOverride =
  strippingProbe)` and resumed via `withFreshEngine(targetKit =
  stripKit)` + `awaitStatusOn`. Asserts COMPLETED + gen-1 hash + full
  size, a `range == null` request in the sliced log (the restart), and
  that the final row still carries **no** validators. Tag `t020e` is
  unique to this leg.
- **`insertCraftedRow` gains `targetKit: EngineTestKit = kit`** (:1704;
  body uses `targetKit.engine.awaitReady()` / `targetKit.repository` /
  `targetKit.partDir` at :1713/:1741/:1745/:1749). Default keeps all
  existing callers unchanged; only the both-null leg passes a local kit.
- **Imports** (:11-12, :34): `com.dreamsofts.neodm.network.OkHttpProbeClient`,
  `com.dreamsofts.neodm.network.ProbeClient`, `okhttp3.OkHttpClient`.
- **Files changed (1):** `EngineHarnessTest.kt`. No production code touched.

## 3. Sweep — every other "restarts from zero" hit classified

Searched the whole test tree for `noValidators`, `RESUME_UNSAFE_NO_VALIDATOR`,
`"restarts from zero"`, `"splicing blindly"`, and `range == null` resume-path
assertions. Every hit other than the failing leg is a **different case** and
is left untouched:

| Location | Case | Why it is not a sibling |
|---|---|---|
| `ResumeHarnessTest.kt:818` | row HAS validators, server flipped ETag | FILE_CHANGED restart — validators disagree |
| `ResumeHarnessTest.kt:1032` | range-ignoring server | RANGE_IGNORED restart — server returns 200 to Range |
| `ResumeHarnessTest.kt:1201` | refreshed link, validators CHANGED | restart on changed validators |
| `ResumeTest.kt:266` (`validator-mismatch`) | row claims gen-2, server gen-1 | FILE_CHANGED restart |
| `ResumeTest.kt:330` (adopt leg) | new behaviour | asserts NO `range == null` — the Fix-3 side |
| `ResumeTest.kt:378` (both-null leg) | re-probe also validator-less | the kept guard — already correct |
| `RetryHarnessTest.kt:1405` | mid-download expiry, mismatching fresh URL | restart on refresh mismatch |
| `harness/ResumabilityTest.kt:36` | dropped connection | comment: "never restarts from zero: it stops mid-file" |
| `ResumeStoreTest.kt` (`isValidFor`) | snapshot-validity predicate | unit test of the predicate, not the resume path |
| `EngineHarnessTest.kt:2102` | mid-download-change | validator mismatch — FILE_CHANGED restart |
| `EngineHarnessTest.kt:2142` | 200 response to a ranged resume | no-range server — restart is correct |
| `EngineHarnessTest.kt:2223` | **the failing leg** | **fixed in §2** |

`"splicing blindly"` / `"unsafe resume"` appear nowhere else except
`ResumeTest.kt:376` (the kept both-null guard) and the fixed leg.

## 4. Verification

- **kotlinc compile (this batch):** the full `:core-engine` test source set
  compiles — **exit 0, zero errors** (`~/workspace/cifix39-compile-test.sh`,
  log `/tmp/cifix39/test.log`). The script was rebuilt from the CI-fix-34
  pattern because `/tmp/b1` was wiped on a runtime restart; two traps found
  while rebuilding it and recorded here so the next lane does not repeat
  them: (1) the compiler JVM itself needs kotlin-stdlib + coroutines +
  script-runtime on its launch classpath, not just the embeddable jar;
  (2) Gradle `transforms/` jars are often **metadata-only** (the
  coroutines-core-jvm 1.11.0 transforms jar contains 3 files, no classes;
  the annotation 1.0.1 transforms jar is an empty zip) — always use the
  `modules-2` jars. Missing `kotlinx-coroutines-test` initially produced
  56 errors in `CheckpointCoordinatorTest`/`HeaderProfilesTest` (`runTest`
  unresolved); adding `kotlinx-coroutines-test-jvm-1.11.0` cleared them —
  none of the 56 were in `EngineHarnessTest`.
- **Parent gate pending:** `:core-engine` scoped
  (EngineHarnessTest + ResumeTest + ResumeHarnessTest + the CI-fix-38 §8
  set) + `:core-network` ProbeTest + assembleDebug, then push + CI.
  **No E2E** — owner stopped it entirely; he tests himself on his phone.

## 5. Left open / not proven

- Whether the adopt leg passes under CI load (parent Gradle gate decides).
- The `BlobDownloadBridge` throw path and `JsBridge` `Error`-class caveat
  from the crash-fix batch are separate follow-ups, untouched here.

## Parent verification (2026-12-05 12:00–12:05 PKT)

- `:core-engine` scoped **168/0** (EngineHarnessTest 55/0 — adopt + both-null legs pass; full §8 set + ChaosTest 21/0).
- `:core-network` ProbeTest **26/0** (up-to-date from the round-2 gate; CI-fix-39 changed no production code, so the result stands).
- `assembleDebug` up-to-date (stands — production tree unchanged since the 11:23 build).
- **PUSHED 12:05 PKT: commit b2641384e41827bd7aea73b2c39fa98db8027be1.** CI auto-running; release build with advanced logs after CI green. No E2E (owner stopped it 10:13 PKT).
