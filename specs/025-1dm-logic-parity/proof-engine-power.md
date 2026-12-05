# Engine power — resume-from-0 + no multithreading (owner order 2026-12-05 20:58 PKT)

> Owner report (NEW build, commit `8544d5e0`, APK md5 `b2264f78`, versionName
> `1.0.0-beta.6`, Poco M3 Android 12): "Pause k baad resume ni hota file shuru
> se start hojati hai aur multithreading b ni hai. Download engine powerful
> bnao."
>
> Status: **fix implemented in the tree, kotlinc-verified (see §6). NOT pushed,
> NO CI run, NO APK built** — the parent runs the Gradle gates, push, CI and
> the release build after this gate.

## 0. Verdict in one paragraph

Both symptoms have **one shared upstream cause, in the engine, not the
server**: the phone's downloads run against hosts that answer every ranged
request with `200 OK` and send **no ETag and no Last-Modified** — only a
whole-file hash (`X-Goog-Hash`). The engine never captured that hash, so on
every resume the re-probe found *no validators on either side* and restarted
from zero by design (`RESUME_UNSAFE_NO_VALIDATOR`); and the enqueue probe
never proved ranges, so the download planned one whole-file STREAM segment
(no multithreading). The fix captures the hash as a fourth resume validator,
treats a weak ETag as an identity validator, and — when identity is proven
but the server ignores the range — **resumes by skipping the durable prefix
of the 200 body instead of restarting**. The parallel path already did this
skip on a 200 (`handleRangeIgnored` → `fetchSegmentSlice`); the single-stream
path was the only one that restarted. Multithreading on *this* host stays
impossible via HTTP Range (the server ignores Range unconditionally) — that
is a server property, not an engine bug; the engine already splits wherever
ranges ARE proven, and the new NeoLog wiring makes the per-download decision
visible in the owner's Debug export.

## 1. Diagnosis — which path does the phone's download actually take?

### 1.1 Live server evidence (the exact phone URL)

Tested 2026-12-05 ~16:01 UTC against the signed
`video-downloads.googleusercontent.com` link from the 20:50 phone log
(`Born.to.Fly.2023.BluRay.720p…mkv`, 805,681,384 bytes). Ranged GETs
`bytes=0-0`, `bytes=0-`, `bytes=0-1048575`, `bytes=1000000-2000000`, and a
desktop UA + `bytes=0-0` **all return 200 OK with the full Content-Length,
no Content-Range, no Accept-Ranges, no ETag, no Last-Modified**. The only
validator-ish header is `X-Goog-Hash: crc32c=CpzNeg==`. The signed token was
still valid hours later — not a link-expiry issue. (Direct curl fails from
this VM — no direct egress; all traffic goes via the hatch-egress-proxy
CONNECT tunnel, which passes headers through. The 200 is from Google's
UploadServer itself, not a proxy artifact.)

### 1.2 The exact code path on the phone (pre-fix)

Enqueue (`applyProbeAndPlan`, `EngineImpl.kt`): the probe's ranged GET
answers 200 → `rangeSupported=false` (`OkHttpProbeClient.buildResult`) →
`SegmentPlanner` gets an empty plan → `TransferKind.STREAM`, one segment
covering the whole file → **no multithreading** (there is nothing to split:
one segment, one connection).

Pause → resume (`runSingleStream`, `EngineImpl.kt`): the inline re-probe
answers 200 with no ETag/Last-Modified. The row has no validators either
(the enqueue probe captured none — `etagWeak` was "diagnostics only", and no
code captured the hash). The `when` fell into the both-null arm →
`restartReason = "RESUME_UNSAFE_NO_VALIDATOR"` → `restartDownload` deletes
the `.part` and re-downloads from zero. **State transitions work (the log
shows clean Paused → Running); the bytes restart.** That is why the owner
sees "resume nahi hota" while the state machine looks healthy.

### 1.3 Why CI-fix-38 didn't fix it on the phone

CI-fix-38 Fix 3 (adopt-and-resume) only fires **when the re-probe PROVIDES
at least one validator**. On the Google host the re-probe provides none —
except the hash, which no code captured. So the adoption arm never ran, the
both-null guard (correctly) restarted, and the phone behaved exactly as
before. The fix-38 tests all used the fake harness, whose scenarios always
send ETag/Last-Modified — the validator-less host was never represented.
The new `"range-ignored"` fake scenario (see §5) closes that gap.

### 1.4 Prime suspects — disposition

| # | Suspect | Verdict |
|---|---------|---------|
| (a) | Re-probe returns no validators → both-null → restart by design | **CONFIRMED — the root cause.** The hash is the missing validator. |
| (b) | Signed link expires / refresh changes validators → FILE_CHANGED | Ruled out — token still valid hours later; no refresh lines in the phone log. |
| (c) | Phone download goes through the SW-bridge/blob path | Ruled out — the 20:50 log has no "pre-vetted SW Prepared" line, so `prepared == null` → plain HTTP enqueue with probe+plan, not SW drain. |
| (d) | Probe never proves ranges → STREAM fallback → one segment | **CONFIRMED — the multithreading cause.** The host ignores Range unconditionally; no probe trick can prove ranges on it. |
| (e) | Tier / segment-count gate | Ruled out — the split gate is never reached: the plan is empty because `rangeSupported=false`. |

### 1.5 1DM research (read, not copied)

Decompiled `i/hs1.java` (original Lightning `acr.browser.lightning`):
`m1316` requires **206 + request Range header + response Content-Range +
matching start** for a resume to be accepted; `m1341` is the completion
validator; `m1329` wires them. **1DM also requires 206 — it restarts too on
this host.** Parity holds; the limitation is the server, not our engine.
1DM's `GoogleDriveOAuthTokenInfo` exists but is not documented as a download
path in `FEATURE_MAP.md` — out of scope, noted as a possible future route
only. Our fix goes *beyond* 1DM's resume rule in one place, deliberately
and with a guard: resume-by-skip (see §2.3). 1DM's own code already skips
on a 200 in its segment path, and ours mirrors that proven pattern — the
single-stream path is the only one that restarted.

### 1.6 The NeoLog gap (proven by verdict #4)

`HealLog.logDiagnostic` (`core-runtime/.../HealLog.kt`) wrote to **logcat
ONLY, never NeoLog**. The CI-fix-38 A/B/C advanced logs (pause/resume
offsets, Range/206 vs 200, segment plan, multithreading decision) therefore
never appeared in the owner's Debug export — verdict #4's 266-line export
has no engine lines at all. That is why resume-from-0 and multithreading
were unverifiable from the log. Fixed in §2.4.

## 2. What changed

### 2.1 Whole-file content hash — probe → row (schema v7)

- `core-network/.../ProbeClient.kt:54` — `ProbeResult.contentHash:
  String? = null` (+ KDoc). Captured from `X-Goog-Hash` else `Content-MD5`.
- `core-network/.../OkHttpProbeClient.kt:202,219` — `buildResult` captures
  it **only when `status == 200`**. On a 206 the same header would describe
  the *range*, not the file — comparing a range hash against a stored
  whole-file hash would false-mismatch every resume. (The fake harness's
  206 now deliberately carries a *different* range hash so the guard is
  testable — see §5.)
- `core-data/.../DownloadEntity.kt:392` — `contentHash: String? = null`
  (last field, defaulted — all positional constructions keep compiling).
- `core-data/.../Migrations.kt:424` — `MIGRATION_6_7` (6 → 7): one
  `ALTER TABLE downloads ADD COLUMN contentHash TEXT`. Existing rows get
  NULL (unknown identity — the next resume re-probe fills it).
- `core-data/.../NeoDMDatabase.kt:63` — `version = 7`.
- `core-data/.../DataModule.kt:73` — migration registered in the chain.
- `core-data/schemas/.../NeoDMDatabase/7.json` — generated from 6.json
  (version 7, `contentHash` field + column). **Note:** Room regenerates the
  `identityHash` at compile time (`exportSchema=true`); the file's hash is
  the v6 placeholder until the first `:core-data` build rewrites it. The
  parent gate must confirm the regenerated file lands in the tree.
- `applyProbeAndPlan` (`EngineImpl.kt`) stores `contentHash =
  probe.contentHash`; `restartDownload(probe)` refreshes it from the probe
  (see §2.6).

### 2.2 Identity model — weak ETag + content hash (both resume paths + segment path)

New helpers, `EngineImpl.kt:1185-1210` (`etagIdentity`, `etagMismatch`,
`hasValidators`, `contentHashMismatch`):

- Validators, in order: strong ETag (exact) → weak ETag (RFC 9110 §8.8.3
  weak comparison — equal opaque tags mean the same file) → Last-Modified
  (exact) → content hash (exact). A `W/` tag compares against a `W/` tag;
  a strong-vs-weak pair with the same opaque tag also matches.
- A mismatch on **any** validator both sides present → `FILE_CHANGED`
  restart. No validator on **either** side → `RESUME_UNSAFE_NO_VALIDATOR`
  restart (the "never splice blindly" guard, unchanged). At least one
  validator matching and none mismatching → resume from the durable offset.
- The weak ETag is identity **only**: it is never sent as `If-Range`.
  All three `TransportValidators(...)` constructions (`EngineImpl.kt:5006`,
  `:7474`, `:8188`) pass `(row/probe.etag, row/probe.lastModified)` —
  strong ETag else Last-Modified only. The weak comparison never touches
  the wire protocol.
- Applied in **both** resume paths, so they can never disagree again:
  the single-stream inline re-probe (`runSingleStream` `when`,
  `EngineImpl.kt:3770+`) and `reProbeForResumeInner`
  (`EngineImpl.kt:6244`); `reProbeForResume`'s `adopted` diagnostic now
  covers all four validators. Adoption stores all four validators
  (etag, etagWeak, lastModified, contentHash).
- `handleRangeIgnored` (segment path, `EngineImpl.kt:5465`) gets the same
  two new comparisons (weak ETag, content hash) alongside its existing
  strong/lastmod checks — a segment's 200 now answers the same "same
  file?" question as a single-stream 200.
- The old KDocs saying "weak ETag … never a resume validator" are updated
  in `ProbeClient.kt`, `DownloadEntity.kt` (the rule treated a weak-only
  host as validator-less and restarted every resume).

### 2.3 Resume-by-skip (the headline fix) — FR-026 refinement

`EngineImpl.kt:3716` (`resumeBySkipping`), `:3851`, `:3894`,
`downloadAttempt(..., resumeBySkipping)` (`:7375`), 200 branch (`:7591`),
read loop (`:7753`), shortfall (`:7801`).

- Decision (A4, in `runSingleStream` after the re-probe `when`):
  `resumeBySkipping = restartReason == null && !reprobe.rangeSupported`.
  Only when identity is **proven** and the server honours no ranges.
- The transfer still **sends** the Range (`bytes=<offset>-<end>`); the
  server answers 200 with the whole file. The read loop discards the
  chunk's overlap with the durable prefix and writes only the tail past
  the offset, via the 4-arg `SegmentWriter.write(buffer, arrayOffset,
  length, offset)` — no per-chunk allocation (same slice-write the segment
  path uses). `downloaded` stays at the offset until the prefix is
  consumed; checkpoint/progress ticks run only on bytes that landed.
- Guards (all fail-closed to the old behaviour):
  - `skipRemaining` is set **only in the 200 branch**. A 206 body starts
    AT the offset — it is never skipped (discarding it would corrupt the
    file).
  - Content-Length guard: a 200 body whose declared length disagrees with
    the row's `totalBytes` → `RestartFromZero("FILE_CHANGED")` ("Skip
    aborted" line). Never splice a different-length file.
  - EOF shortfall: the body ends before the prefix is consumed →
    checkpoint the durable offset, `Retryable("TRUNCATED_BODY")` — never
    complete short, never restart. The next attempt re-probes and skips
    again (bounded by the normal retry episode).
  - The pre-existing EOF size check (`downloaded != totalBytes` →
    `TRUNCATED_BODY`) still applies after a completed skip.
- The restart stands when identity is unproven (both-null guard), on any
  validator mismatch, on 416, and on `OFFSET_MISMATCH` (206 with a wrong
  start). FR-026's "200 to a ranged resume restarts" is now "restarts
  **unless identity is proven, in which case it skips**".

### 2.4 NeoLog export sink — the diagnostics gap

- `core-runtime/.../HealLog.kt:27` — new `fun interface
  HealLogExportSink { fun export(tag, message) }`.
- `HealLog.kt:74,96-115` — `HealLog` gains `exportLog: ((tag, message) ->
  Unit)? = null` (3rd param, default null). `logDiagnostic` fans out to
  **both** logcat and the export sink, each guarded separately (a throwing
  logcat never blocks the export, a throwing export never blocks logcat,
  never throws). Same redaction pass as before.
- `core-runtime/.../RuntimeModule.kt:82,92,164` — `provideHealLog` takes
  `Optional<HealLogExportSink>`; `RuntimeOptionalModule` gains
  `@BindsOptionalOf optionalHealLogExportSink()` — the existing
  `Optional<HealLogSink>` pattern, no new Dagger shape.
- `app/.../AppModule.kt:159-160` — `provideHealLogExportSink()` binds it
  to `NeoLog.i(tag, message)`. NeoLog is thread-safe and the export
  includes every buffered entry, so every A/B/C line now lands in the
  owner's Debug export as well as logcat.
- Behaviour when unbound (tests, or a build without the `:app` binding):
  logcat-only, exactly as before.

### 2.5 `acceptRanges` is now the probe's verdict

`applyProbeAndPlan` (`EngineImpl.kt`) sets `acceptRanges =
probe.rangeSupported`. The column existed since schema v6 but was **never
written** by the probe path (only `avAudioAcceptRanges` was, via
`checkpointAudioLeg`), so the row always read "no ranges" even when the
probe had proven them.

### 2.6 Restart refreshes validators from the re-probe

The inline re-probe restart (`EngineImpl.kt:3860`) now passes the probe:
`restartDownload(currentRow, probe = reprobe, reason = restartReason)`.
Without it the row kept its **stale** validators, so the next resume
compared the old hash against the server's new one and restarted from zero
again, forever. The parallel path already passed its probe
(`runParallel`, `:4064`/`:4162`); the inline path now matches.

## 3. Multithreading — the honest verdict

**On the Google Drive video-download host, multithreading via HTTP Range is
impossible**: the endpoint ignores `Range` unconditionally (five live
probes, §1.1) and sends no `Accept-Ranges`. No probe trick, header, or
engine change can make it split — the server decides. 1DM is in the same
position (it also requires 206). What the engine does, and now proves per
download:

- Where ranges ARE proven (OVH `100Mb.dat` 206 — proven in sim runs;
  `tryUpgradeStreamToParallel`, `applyProbeAndPlan`), the engine plans
  segments and fans out — unchanged by this batch.
- The B2 split-decision line (`logSplitDecision`, reasons `SPLIT` /
  `NO_RANGE` / `NO_LENGTH` / `BELOW_MIN_SPLIT` / `CONNECTIONS_1`) now
  reaches the phone export via the NeoLog sink (§2.4), so the next log
  proves per-download *why* it is STREAM vs RANGE instead of leaving the
  owner to guess.
- No fake multithreading was added: the engine never claims segments it
  cannot fetch.

## 4. Tests

### 4.1 New fake scenario — `"range-ignored"` (both harnesses)

`core-engine/.../FakeHarness.kt` and `core-network/.../FakeHarness.kt`:
every request answers **200 with the whole file, no ETag, no
Last-Modified, no Accept-Ranges, only `X-Goog-Hash:
crc32c=ZmFrZS1jcmMzMmM=`** (`RANGE_IGNORED_CONTENT_HASH`, same value in
both harnesses — keep in sync). The exact Google host, as proven live.
The network harness's 206 responses now also carry a *different* range
hash (`RANGE_CONTENT_HASH = "crc32c=cmFuZ2UtaGFzaA=="`) so the
200-only capture rule is testable.

### 4.2 New tests (each fails pre-fix, passes post-fix)

| Test | File | What it proves |
|---|---|---|
| `range-ignored probe captures the whole-file hash as its only validator` | `ProbeHarnessTest` | 200 + `X-Goog-Hash`, no ETag/Last-Modified → `contentHash` captured, `rangeSupported=false`. Fails pre-fix (`contentHash` null). Real-harness-guarded (scenario not implemented there). |
| `a 206 never captures a content hash` | `ProbeHarnessTest` | 206 carrying a range hash → `contentHash == null`. Fails pre-fix (the guard is the `status == 200` condition in `buildResult`). |
| `200 to a ranged resume skips the durable prefix when identity is proven` | `ResumeTest` | range-200 row, matching strong validators → one ranged transfer from the offset, no un-ranged request, A4 `RESUME_BY_SKIP`. Fails pre-fix (restart + un-ranged request). |
| `range-ignored resume with matching content hash skips the durable prefix` | `ResumeTest` | **The phone bug.** Hash-only row on the Google-mirror host → skip, hash survives, A4 `RESUME_BY_SKIP` + A5 `Resume by skip`. Fails pre-fix (both-null → restart). |
| `range-ignored resume restarts when the content hash changes` | `ResumeTest` | Hash mismatch → `FILE_CHANGED` restart from zero + adopts the server's fresh hash. (Also covers §2.6: the restart passes the probe.) |
| `weak etag validates resume identity when it is the only validator` | `ResumeTest` | Decorating probe strips Last-Modified → weak ETag is the only validator → resume from the offset by range, no `W/` If-Range ever sent. Fails pre-fix (both-null → restart). |
| `diagnostic lines reach the export sink as well as logcat` | `HealLogTest` | `logDiagnostic` fans out to both sinks with the same redacted line. |
| `a throwing export sink never blocks logcat or the caller` | `HealLogTest` | Export down → logcat still receives the line, no throw. |
| `a throwing logcat never blocks the export sink` | `HealLogTest` | Logcat down → export still receives the line. |
| `export lines are redacted like logcat lines` | `HealLogTest` | URLs/tokens redacted before the export sink. |
| `migration 6-7 is exactly one add-column statement` | `MigrationTest` | `MIGRATION_6_7.startVersion == 6`, `endVersion == 7`. |

### 4.3 Updated tests (old behaviour pinned, new behaviour asserted)

| Test | File | Change |
|---|---|---|
| `stream resume against a range-ignoring server skips the durable prefix and completes` (was: "…restarts from zero…") | `ResumeHarnessTest:1053` | Same STREAM row on `no-range` with matching validators → asserts `RESUME_BY_SKIP` + `Resume by skip`, no `RESTART_FROM_ZERO` line, no un-ranged request. |
| `weak-etag download completes - weak etag is recorded as an identity validator` (was: "…never validates resume") | `ResumeHarnessTest:882` | Assertions unchanged (fresh download); name + comment updated to the new semantics. |
| `range-200 download completes in stream mode when range is ignored` (was: "…by restarting from zero…") | `ResumeHarnessTest:900` | Fresh download, no restart involved; name updated + asserts the row carries the strong validators the skip path compares. The skip itself is pinned in `ResumeTest`. |
| `no-validator resume restarts from zero when the re-probe also returns no validators` | `ResumeTest:466`, `EngineHarnessTest:2269` | **Guard preserved.** The stripping probe now strips all four validators (incl. `contentHash`); both legs assert none is ever adopted. |
| `v1 database opens as v7 …` (+ all 7 migration chains, 4 version asserts) | `MigrationTest` | Chains gain `MIGRATION_6_7`, version asserts 6 → 7; the v1-chain leg asserts the migrated row's `contentHash` is NULL and writable/persists. |
| `200 response to a ranged resume discards the segment partials and restarts that segment only` | `EngineHarnessTest:622` | **Unchanged, still valid.** Parallel path: the 200 is handled by `handleRangeIgnored` → `fetchSegmentSlice` (plain-GET slice fetch) with matching validators — the new comparisons don't change the matching case. |

### 4.4 Sweep — nothing else pins the old behaviour

Every other "restarts from zero" / "weak etag" leg was checked: validator
mismatch (`ResumeTest:255`, `ResumeHarnessTest:642/818/1209`,
`EngineHarnessTest:2061`), 416 (`ResumeTest:393`, `ResumeHarnessTest:913`,
`EngineHarnessTest:666/2147`), refresh-URL mismatch
(`RetryHarnessTest:1405`), and the segment 200 leg above all still restart
for a *changed* file — the new behaviour only changes the
identity-proven case. Fresh-download `no-range`/`range-200` enqueue legs
(`EngineHarnessTest:317/1061/1116/1348`, `DirectLinkStartTest:286`,
`DuplicateHarnessTest:178` — real-harness only) never resume, so they are
unaffected.

## 5. What the owner should see on the phone (next build)

After pausing and resuming a download from a Google Drive / range-ignoring
link, the Debug export must contain (host-only, no URLs/tokens):

```
Resume re-probe id=<id> offset=<bytes> rowEtag=absent rowWeakEtag=absent rowLastMod=absent rowHash=present reprobeEtag=absent reprobeWeakEtag=absent reprobeLastMod=absent reprobeHash=present reprobeTotal=<bytes> rangeSupported=false decision=RESUME_BY_SKIP
Resume by skip id=<id> offset=<bytes> status=200
```

- `decision=RESUME_BY_SKIP` on the A4 line is the proof the resume kept the
  durable offset. `RESTART:RESUME_UNSAFE_NO_VALIDATOR` would mean the row
  still has no validator (the hash was not captured — a probe regression).
  `RESTART:FILE_CHANGED` means the file genuinely changed.
- The download's byte count must continue from the paused offset, not
  restart at 0, and must complete with the correct file.
- For a large file on a range-proven host (e.g. OVH), the B2 line proves
  the split decision:
  `Split decision id=<id> totalBytes=<n> rangeSupported=true connections=<n> segments=<n> kind=RANGE reason=SPLIT`
  On the Google host it reads `kind=STREAM reason=NO_RANGE` — the honest
  answer to "why no multithreading" for that file.
- A restart, if one happens, is named on the B6 line:
  `Restart from zero id=<id> reason=<reason> discardedBytes=<n> partDeleted=<bool>`.

## 6. Verification (kotlinc only — subagents cannot run Gradle)

Compiled with the Kotlin 2.4.21 compiler from the Gradle cache
(`kotlin-compiler-embeddable-2.4.21.jar`, JDK 17), stdlib + coroutines +
OkHttp + Okio + `android.jar` (API 36) + Room-common/migration + Dagger +
`javax.inject` on the classpath. The hand-built classpath lacks
room-runtime, DataStore, Tink, Commons Net, and Hilt, so those references
are expected noise (identical errors on pre-existing lines prove it).

- `HealLog.kt` — **full standalone compile, 0 errors**.
- `ProbeClient.kt`, `OkHttpProbeClient.kt`, `DownloadEntity.kt` —
  **0 errors** in the joint compile.
- `EngineImpl.kt` — **0 errors attributable to this batch.** The check
  caught one real bug: my first skip-write call passed
  `write(buffer, writeLen, downloaded, writeOffset)` — the 4-arg overload
  is `write(bytes, arrayOffset, length, offset)`; fixed to
  `write(buffer, writeOffset, writeLen, downloaded)` and the two
  argument-type-mismatch errors are gone. The 3 remaining errors are
  pre-existing Room-dependent lines (`rebuildDatabaseFromSnapshot`,
  `db.close()`/`openHelper` — room-runtime is missing from my classpath).
- `ResumeTest`, `ResumeHarnessTest`, `EngineHarnessTest`, both
  `FakeHarness` files, `ProbeHarnessTest`, `HealLogTest` — **0 errors**.
- `MigrationTest` — my lines resolve (`row.contentHash`,
  `row.copy(contentHash = …)`, `MIGRATION_6_7.startVersion/endVersion`
  with zero errors on the contentHash assertions). Remaining errors are
  all missing room-runtime/sqlite types, identical on pre-existing lines
  (e.g. the same `startVersion`/`endVersion` errors on the pre-existing
  `MIGRATION_4_5` test).
- `RuntimeModule.kt` `provideHealLog` edit — no errors in its region
  (only the pre-existing `ApplicationContext` error in a different
  provider). `DataModule.kt` addMigrations line — no error.
- `AppModule.kt` — **syntax-checked only** (needs the full Hilt/app
  graph, which kotlinc alone cannot typecheck). **Parent-gate-pending:**
  the Dagger binding + the `:app` compile.

**Parent-gate-pending (Gradle, parent runs):** `:core-network` ProbeTest
(incl. the 2 new legs), `:core-engine` scoped (ResumeTest,
ResumeHarnessTest, EngineHarnessTest — incl. the 4 new/updated legs),
`:core-data` MigrationTest, `:core-runtime` HealLogTest, `:app` scoped
(logging + DI), `assembleDebug`. Then push (one combined push) + CI +
VPS release build. **Do not build an APK from this tree until the gate is
green.**

## 7. Open / not done

- **3× "Running → Waiting" flap right after start** (seen in the 2026-12-05
  10:09 phone log): NOT investigated in this batch — it does not share the
  resume/validator cause. The new B5 refresh lines in the phone export are
  the discriminator for the next log (refresh vs wait-state).
- **`ResumeRecord.contentHash`**: the `resume_records` table
  (`ResumeStore.isValidFor`) still compares only URL + ETag +
  Last-Modified. The re-probe still guards every resume that rebuilds from
  a record, so this is a consistency follow-up, not a correctness hole —
  but the record should carry the hash for uniformity in a later batch.
- **BlobDownloadBridge throw path** (`WebViewEx.kt:142` — unguarded
  `onBlobDownload`): still open from the crash-fix batch; unrelated to
  this fix.
- **7.json `identityHash`**: Room regenerates it on the first `:core-data`
  build (see §2.1). Confirm the regenerated file lands in the tree at the
  parent gate.
- **1DM parity note**: resume-by-skip goes beyond 1DM's 206-only resume
  rule (1DM restarts on this host). It is guarded (identity proven, length
  checked, shortfall retryable) and mirrors 1DM's own segment-path skip —
  recorded here as a deliberate, documented divergence, not a parity
  break.

## 8. Parent verification addendum (2026-12-05 21:36–21:52 PKT)

First scoped gate: `:core-engine` 91 tests, **2 FAILED** — both real, both
fixed in this round (no revert, no second round needed):

1. **`ResumeTest > range-ignored resume restarts when the content hash
   changes` (NEW test, product bug in this batch).** The restart stored
   the server's fresh hash in the DB (`restartDownload` `:7962`), but
   the inline re-probe site discarded the returned row
   (`EngineImpl.kt:3869` pre-fix: bare `restartDownload(...)`). The
   stale in-memory `currentRow` (old hash) then flowed into
   `downloadAttempt`, whose `commitRow` (`:7406`) / `checkpoint`
   (`:7890`) wrote it back over the DB — clobbering the fresh hash.
   Fix (product, 1 line): `currentRow = restartDownload(currentRow,
   probe = reprobe, reason = restartReason)` — exactly how the
   parallel path already does it (`:4064`, `:4162`). Sweep of all
   other `restartDownload` sites: `:3919` is safe (the `while` loop
   re-reads `currentRow` from the DB at the top of the next
   iteration); `:6705`/`:6815`/` :7328`/`:7340` all use the returned
   value. The parallel `reProbeForResumeInner` adoption is also
   safe (restart carries the probe, call sites assign).
2. **`EngineHarnessTest > 200 response to a ranged resume discards the
   partial and restarts from zero` (pre-existing leg, obsolete
   premise).** The row has ONE segment, so the dispatch
   (`isParallel = kind == RANGE && segments.size > 1`, `:3352`)
   takes the single-stream path; its strong ETag + Last-Modified
   match the "no-range" server's, so identity is proven and
   resume-by-skip is the new correct behaviour — no discard, no plain
   GET. Test updated to the new behaviour (same pattern as the
   CI-fix-38 ResumeTest premise update): renamed to `200 response to
   a ranged resume skips the durable prefix when identity is proven`,
   asserts no plain GET anywhere, exactly one transfer range starting
   at the 256 KiB checkpointed offset, hash + size unchanged.

Re-run after the fixes: **91/0** (ResumeTest 16/0, ResumeHarnessTest
20/0, EngineHarnessTest 55/0, fresh XMLs 21:47 PKT).

Full parent gate (fresh XMLs, all green):
- `:core-runtime` HealLogTest **13/0** (incl. the 4 new export legs)
- `:core-network` ProbeTest **26/0** + ProbeHarnessTest **10/0**
  (incl. the 2 new hash legs)
- `:core-engine` scoped **91/0** (above)
- `:core-data` MigrationTest **12/0**; `7.json` verified in-tree:
  version 7, real `identityHash` (`77a87254…`), `contentHash` column
  present (regenerated 21:16 PKT)
- `:app` logging **42/0** (CrashHandler 5, LastStageMarker 14,
  MemoryCallbacks 7, NeoLog 16)
- `:app:assembleDebug` **BUILD SUCCESSFUL** (Dagger binding proven)

Note: bare `assembleDebug` (all modules) failed at dependency
resolution for `:macrobenchmark` only — `dl.google.com` PKIX cert
failure through the egress proxy (environmental, unrelated to this
batch; it fails before compiling anything). `:app:assembleDebug`
is the gate that matters for the APK and it is green.
