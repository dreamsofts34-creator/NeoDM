# Implementation Plan: Phase 2.1 — Segment Planner + Parallel Workers

**Branch**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26 |
**Spec**: `specs/004-phase-2-1-segment-planner-parallel-workers/spec.md`

**Input**: Feature specification from
`specs/004-phase-2-1-segment-planner-parallel-workers/spec.md` — plan.md
§2.1 + architecture.md §1.3, §2.2–§2.4, §3, §14.1 + review.md G-01, G-02.
Builds on Phase 1 (spec 003, proven in its `proof.md`).

## Summary

Generalize the proven Phase 1 single-stream engine to N parallel workers
without redesigning it. A new pure-Kotlin `SegmentPlanner` (`:core-engine`)
splits a range-supported file ≥ 2 MiB into at most N segments (1 MiB
minimum each, remainder to the last segment) and stores the table in the
existing Room `segments` table — no schema migration. `EngineImpl` gains
one supervisor Job per download plus one handle per segment (the Phase 1
register-before-launch race fix, applied per segment), each segment
worker running a generalized Phase 1 `downloadAttempt` (ranged `GET` +
`If-Range`, fsync-before-commit, per-segment stall watchdog and retry
episode) on a dedicated worker dispatcher. The download client stays
HTTP/1.1-only and is sized once at the global maximum
(Dispatcher 512/128, pool 128 idle) so it is never rebuilt when the tier
or the "many connections" toggle (new Preferences DataStore setting,
debug-trigger-driven only) changes. The verify+publish path is untouched.
The headline verification risk is SC-003: the HTTP/1.1-only client
cannot complete a download against the h2-only server by design (ALPN
`no_application_protocol`), and the harness currently logs no connection
data — so SC-003 is proven in two parts (negative control on the h2-only
listener + positive proof on a new `tls-both` listener with a new
harness `ConnectionLog`). See research Decision 8. **Supervisor
semantics (SC-003a determinism):** the supervisor launches all N
segment workers and awaits all of them before failing the download on
a terminal failure — no fail-fast cancellation of siblings (FR-024) —
so all N handshake attempts happen and the connection count is
deterministic. **Connection counting (race-free):** `EngineImpl` probes first with
the probe client, so the probe opens one extra TCP connection on the
same listener — and the probe runs inside the download flow, so no
timing-based snapshot can exclude it (`emit` on a buffered
`SharedFlow` returns immediately; workers launch in the same
coroutine before any test observer reacts). Counts in T035/T036 are
therefore taken race-free: snapshot the `ConnectionLog` sequence
BEFORE enqueue, count after the terminal state, expect exactly N+1
distinct remote ports, and prove the +1 is the probe via the
`RequestLog` cross-check (exactly one `Range: bytes=0-0` request).
Precondition: the 8- and 16-connection downloads run as separate test
methods with a fresh `EngineTestKit` per method — a shared kit would
reuse pooled connections and break the N+1 count (T035/T036).

## Technical Context

**Language/Version**: Kotlin 2.4.21, AGP 9.5.3, KSP 2.3.12 (all pinned
in `gradle/libs.versions.toml`; no version changes in this phase)

**Primary Dependencies**: OkHttp 5.4.0 (download HTTP/1.1-only + probe,
unchanged clients except Dispatcher/pool sizing), Room 2.8.5 (v1 schema
reused as-is, no migration), Coroutines/Flow 1.11.0, Hilt 2.60.1,
DataStore Preferences 1.3.0 (already catalogued, first use in this
phase — the `many_connections` toggle). **Zero new dependencies**
(FR-032, research Decision 15).

**Storage**: Room v1 (`downloads`, `segments`, `heal_log`) — the
`segments` table is the single source of truth (FR-004); no sidecar
file. New: Preferences DataStore file `neodm_settings` (one boolean).
App-private `.part` files; publish via MediaStore unchanged (FR-027).

**Testing**: JUnit 4 unit tests (planner + `ConnectionPolicy` pure logic,
randomized planner simulation tests asserting the coverage invariant
after every step), Room + repository tests for `checkpointSegments`,
engine tests against the Phase 0.4 fault-injection harness (`:harness`,
now with `ConnectionLog` + `tls-both` listener) as the verification
instrument — see `quickstart.md` for the full matrix. **Delta testing
only**: run the suites the tasks name; never re-run unchanged suites.
On-device checks stay open where no phone is available (SC-006 reboot,
LOW-tier cap).

**Target Platform**: Android only, minSdk 29, targetSdk 36, compileSdk
36 (constitution I). No iOS/desktop/web.

**Project Type**: Android native app (modular). Phase 2.1 touches
`:core-engine` (planner, policy, worker fan-out, recovery), `:core-data`
(`EngineSettings`, `checkpointSegments`), `:core-network` (client
sizing), `:harness` (`ConnectionLog`, `tls-both` listener), `:app`
(debug trigger extension only). `:feature-downloads` and all other
feature modules are out of scope.

**Performance Goals**: 8-connection download faster than the Phase 1
single-stream baseline on the same file/server (SC-004, measured ratio,
no claimed number); checkpoints throttled (LOW 3 s / MID 2 s / HIGH 1 s
+ 4 MiB trigger, one batched transaction, never per buffer write);
progress events conflated to checkpoint cadence; process-kill costs 0
re-downloaded bytes, power-loss at most one checkpoint interval per
active segment; no per-buffer DB writes; one shared `FileChannel` per
download (positional writes are thread-safe).

**Constraints**: No dynamic re-splitting / work-stealing (Phase 2.2);
no per-host learned limits (2.6 — connection-limit failures follow the
never-retry path here); no speed limiter (2.5); no NIA adaptive
intelligence (fixed counts only, FR-031); no browser/extractor/torrent/
MCP/automation; no user-facing screens beyond the debug trigger
(FR-030); `Dispatchers.IO` (64-thread ceiling) cannot host 128 blocking
workers — a dedicated worker dispatcher is required (research
Decision 6).

**Scale/Scope**: One file end-to-end at 8/16/32 connections (64 MiB
harness file); up to 128 workers per file on HIGH + toggle; up to 4
parallel files on HIGH (512 workers worst case, bounded by
construction). No new modules.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Verdict | How this plan honours it |
|---|---|---|
| I. Android-only, native Kotlin | ✅ Pass | Kotlin + Compose (debug screen only) + Room + OkHttp + Hilt; minSdk 29 / targetSdk 36; official Compose Navigation for debug screens; Material 3 + project tokens |
| II. Clean-room, 100% own code | ✅ Pass | Zero new dependencies ⇒ zero new license checks; planner/workers are our own code; no Mister code/text; no YouTube/NewPipe/yt-dlp anywhere |
| III. Research first, never guess | ✅ Pass | `research.md` — 15 decisions, each sourced (OkHttp Dispatcher/ConnectionPool source + docs, `FileChannel` Javadoc, RFC 7301 ALPN, Android DataStore docs, harness + Phase 1 code read 2026-11-26). The SC-003 finding is stated as a finding, not hidden |
| IV. Preview design is the law | ✅ Pass | No user-facing UI in this phase; debug trigger extension reuses existing `NeoDMTheme` + `design-tokens.md`; no reskin, no new UI library |
| V. Modular architecture | ✅ Pass | Planner in `:core-engine`; settings in `:core-data`; client sizing in `:core-network`; engine never imports UI; `:core-network` never writes DB; `:core-data` never does network; ArchUnit test enforced. New interfaces (`SegmentPlanner`, `ConnectionPolicy`, `EngineSettings`) are the module seams |
| VI. Engine truth | ✅ Pass | Probe still first (GET Range 0-0); Room single source of truth; fsync-before-commit per segment; HTTP/1.1 download client (never negotiates h2 — proven by SC-003a); statuses only from the engine; crash-safe resume bounds as specified |
| VII. Low-end first | ✅ Pass | Tier caps enforced by pure `ConnectionPolicy` (LOW default 4, cap 16 — toggle cannot override); checkpoint cadence by tier; no per-buffer writes; 128-connection thread cost named as an open item for Phase 2.13, not hidden |
| VIII. Self-heal from day one | ✅ Pass | No new self-heal surface in 2.1 (Phase 2.12 owns it); recovery generalizes the Phase 1 reconcile per segment; health reporting unchanged; worker failures report via existing HealthBus/HealLog |
| IX. Privacy and Play compliance | ✅ Pass | No new permissions; no secrets (the toggle is a plain boolean in DataStore, not a credential); no `MANAGE_EXTERNAL_STORAGE`; no clipboard/background tricks |
| X. Verify before delivery | ✅ Pass | Every SC maps to a unit/simulation test, harness run (with server connection logs where counts are claimed), or an explicitly-open on-device check in `quickstart.md`; proof report is the gate; delta testing only |

**Re-check after Phase 1 design**: no new violations introduced. The
SC-003 two-part proof (research Decision 8) was a verification-design
correction forced by the harness's own documented behaviour, not a
constitution violation; Repair round 1 (2026-11-26) has now written
the two-part form into spec.md (SC-003 + User Story 2), so it is no
longer a spec deviation — it is the spec.

## Project Structure

### Documentation (this feature)

```text
specs/004-phase-2-1-segment-planner-parallel-workers/
├── plan.md              # This file (/speckit-plan command output)
├── research.md          # Phase 0 output (/speckit-plan command)
├── data-model.md        # Phase 1 output (/speckit-plan command)
├── quickstart.md        # Phase 1 output (/speckit-plan command)
├── contracts/           # Phase 1 output (/speckit-plan command)
│   ├── segment-planner.md
│   ├── engine-2.1-delta.md
│   └── harness-connection-log.md
└── tasks.md             # Phase 2 output (/speckit-tasks command - NOT created by /speckit-plan)
```

### Source Code (repository root)

```text
core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── SegmentPlanner.kt        # NEW: pure planner + validate() (Decision 1)
├── ConnectionPolicy.kt      # NEW: pure effective-count function (Decision 2)
├── EngineImpl.kt            # EXTEND: supervisor + per-segment handles/workers
├── Recovery.kt              # EXTEND: per-segment trust rule / clamp
└── di/EngineModule.kt       # EXTEND: inject workerDispatcher + EngineSettings

core-engine/src/test/java/com/dreamsofts/neodm/engine/
├── SegmentPlannerTest.kt    # NEW: unit + randomized simulation tests (SC-001)
├── ConnectionPolicyTest.kt  # NEW: all tiers × toggle × requested
└── EngineTest.kt etc.       # EXTEND: parallel-worker harness tests (SC-002/004/005/006/007)

core-data/src/main/java/com/dreamsofts/neodm/data/
├── EngineSettings.kt        # NEW: DataStore-backed toggle (Decision 9)
├── DownloadRepository.kt    # EXTEND: checkpointSegments()
└── DataModule.kt            # EXTEND: provideEngineSettings()

core-network/src/main/java/com/dreamsofts/neodm/network/
└── DownloadHttpClient.kt    # EXTEND: Dispatcher 512/128 + pool 128 idle (Decision 3)

harness/src/main/kotlin/com/dreamsofts/neodm/harness/
├── ConnectionLog.kt         # NEW: accepted-TCP-connection log (Decision 8b)
├── H2OnlyServer.kt          # EXTEND: record accepts into ConnectionLog
├── TlsBothServer.kt         # NEW: ALPN [h2, http/1.1] listener, port 18445
├── HarnessConfig.kt         # EXTEND: tlsBothPort
├── HarnessServer.kt         # EXTEND: start/stop tls-both; construct shared ConnectionLog in start()
├── ScenarioEngine.kt        # EXTEND: GET /__harness/connections route (dispatch owns all routes)
└── ServeModel.kt            # EXTEND: tlsBothBase URL + ServeContext.connections field

app/src/main/java/com/dreamsofts/neodm/debug/
└── DebugDownloadScreen.kt   # EXTEND: connection-count field + many-connections toggle
```

**Structure Decision**: No new modules. The planner lives in
`:core-engine` (architecture §1 assigns it there); the setting lives in
`:core-data` (the module that owns persistence); the harness gains one
listener and one log in its existing shape. The Phase 0 module set is
unchanged.

## Implementation Phases (for the Tasks stage — dependency order)

1. **Pure logic first** (`SegmentPlanner`, `ConnectionPolicy`, unit +
   randomized simulation tests) — no Android, no harness needed; SC-001
   goes green before any worker code exists.
2. **Persistence seam** (`EngineSettings` DataStore + `checkpointSegments`
   + repository tests) — proves the batched sum rule before the engine
   depends on it.
3. **Client sizing** (`DownloadHttpClient` Dispatcher/pool) + a unit test
   asserting the numbers and `protocols == [HTTP_1_1]`.
4. **Harness proof instrument** (`ConnectionLog`, accept-time recording
   in `H2OnlyServer`, new `tls-both` listener, `GET /__harness/connections`)
   + harness tests — must be green before engine harness tests run.
5. **Engine fan-out** (`EngineImpl` supervisor + segment handles +
   generalized `downloadAttempt` + dedicated worker dispatcher +
   per-segment watchdogs + `Recovery` generalization) — the core change.
6. **Debug trigger** (connection-count field + toggle) + Health screen
   unchanged.
7. **Verification gate**: full `quickstart.md` matrix (SC-001–SC-008),
   then the proof report. The 128-connection harness run (T024a,
   ≥128 MiB file) runs on its own harness restart at `--file-size 128MiB`
   with `NEODM_HARNESS_FILE_SIZE=134217728` for the test run (Repair
   round 2 — the 64 MiB harness caps real segments at 64, so T024a has
   an explicit serving path and is excluded from the 64 MiB gate runs);
   it records peak worker thread count (research open item 3) by
   sampling live `neodm-worker*` threads every 100 ms during the run
   and recording the maximum sampled count (`ThreadMXBean` peak as a
   secondary figure). T056 is scoped to that run.

## Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| SC-003 literal wording unachievable (h2-only handshake fails by design) | Certain (proven) | Two-part proof (research Decision 8), now written into spec.md SC-003/US2 by Repair round 1; never report the h2-only run as a "download" |
| `Dispatchers.IO` 64-thread ceiling silently halves 128-worker downloads | Certain if missed | Dedicated worker dispatcher (research Decision 6); a test asserts 128 workers actually run concurrently |
| Single-segment `checkpoint()` corrupting the download total with N segments | Certain if missed | `checkpointSegments` with in-transaction sum (research Decision 7); repository test asserts total == sum after interleaved checkpoints |
| `FileChannel.force()` contention across N workers | Low | `force()` is a superset flush and channels are thread-safe; checkpoint cadence is throttled, so concurrent forces are rare; watch for it in the 32-connection harness run |
| 512-thread worst case (4 HIGH files × 128) | Low (default is 8) | Cached pool grows on demand; peak thread count recorded in proof; retune belongs to Phase 2.13, not 2.1 |
| Host rejects connections above a small limit (403 on 5th connection) | Medium (real hosts do this) | Documented limitation, not a 2.1 pass criterion (FR-024): download fails per never-retry taxonomy; per-host learned limits are Phase 2.6 |
| `endByte` stored convention (`totalBytes - 1` inclusive) misread as exclusive | Medium | Data-model.md states the convention explicitly and spec FR-003 now states it too; planner tests assert against the stored form |

## Complexity Tracking

> No constitution violations to justify. No new modules, no new
> dependencies, no schema migration, no user-facing screens. The SC-003
> two-part verification design (research Decision 8) is now written
> into the spec, so there is no remaining spec deviation; it narrows —
> not widens — what is claimed.
