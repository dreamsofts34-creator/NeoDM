# Implementation Plan: Phase 2.4 — Retry + Backoff + Link Expiry

**Branch**: `007-phase-2-4-retry-backoff-link-expiry` | **Date**: 2026-11-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/007-phase-2-4-retry-backoff-link-expiry/spec.md`

## Summary

Phase 2.4 turns retry from a single-connection rule into a
multi-worker policy and settles what a 403 means and what happens when
a link expires. The work is three mechanisms on top of the Phase 1–2.3
engine, not a rewrite: (1) a **403 evidence rule** — a 403/429/RST on a
new connection while a sibling transfers is host-limit evidence (an
event, no retry consumed, segment returns to the planner, per-run
in-memory concurrency cap), while a first-request or all-connections
403 is auth/expired; (2) a **single link-refresh contract** —
`LinkRefresher.refresh(download): RefreshedLink?` in `:core-engine`,
proven by a harness test double, with the download parked in
`REFRESHING_LINK` (slot released, no timeout while the app is alive)
and validator-checked resume from the durable offset; (3) a
**queue-level re-try** — an exhausted episode (5 attempts) re-queues the
download as QUEUED with `nextRetryAt ≥ 30 s` and a persisted
`queueRetryCount` (schema v1 → v2), bounded at 3 re-tries, with FAILED
on the 4th episode exhaustion.
A host-wide `Retry-After` registry binds every worker and every
download to that host. No queue engine exists yet (Phase 3.4), so
"end of the queue" is QUEUED + `nextRetryAt` + a delayed restart —
full cap-based fairness is a stated 3.4 limitation, not a 2.4 claim.

## Technical Context

**Language/Version**: Kotlin 1.9+ (JVM 17 toolchain, Temurin 17.0.21.1), Jetpack Compose / Room / Coroutines/Flow / OkHttp / Hilt

**Primary Dependencies**: `:core-engine` (engine), `:core-data` (Room), `:core-network` (OkHttp probe/download clients, `RetryAfter`), `:harness` (scenario server), `:app` (link-expired notification observer only). Zero new dependencies.

**Storage**: Room `downloads` table, schema v1 → v2 (one column: `queueRetryCount INTEGER NOT NULL DEFAULT 0`, `Migration(1, 2)`). `.part` files unchanged. No host-history table (Phase 2.6). Host not-before map and per-run host-limit cap are in-memory only.

**Testing**: JVM unit tests (`:core-engine:testDebugUnitTest`, `:core-data:testDebugUnitTest`, `:core-network:testDebugUnitTest`) + harness-backed engine tests (`EngineHarnessTest` / new `RetryHarnessTest`) against the `:harness` scenario server. `EngineTestKit` seams reused: recorded `delayMs` (timing asserted from records, never wall time), injectable stall threshold (2 s in tests), injectable `LinkRefresher` test double, in-memory repository. Delta testing only — run the suites named in `quickstart.md`, not unchanged suites.

**Target Platform**: Android only, minSdk 29, targetSdk 36. Engine code is pure Kotlin + Android Room; the notification observer lives in `:app`.

**Project Type**: Android native app (multi-module Gradle: `:app`, `:core-runtime`, `:core-data`, `:core-network`, `:core-engine`, `:feature-*`, `:automation`, `:harness`).

**Performance Goals**: No tight retry loop by construction (every retry passes a recorded delay); host-limit cap never opens a replacement connection while siblings run; `REFRESHING_LINK` wait consumes no network, no slot, no polling; checkpoint bound from 2.3 unchanged (zero re-download beyond it).

**Constraints**: Android-only; library-first UI (no new screen in this phase — only the link-expired notification); engine never knows UI (constitution V); Room is the single source of truth (VI); zero visible defects is a standing bar but this phase adds no UI surface beyond the notification; no silent background WebView refresh, ever; never push to GitHub, never run CI (owner rule: all phases 0–9 complete locally first).

**Scale/Scope**: 5 user stories (P1 ×3, P2 ×2, P3 ×1), 20 functional requirements (FR-001–FR-020), 8 success criteria (SC-001–SC-008). Files touched: ~10 engine/data/network files, 3 new harness scenarios, 1 new `:app` notifier, tests. No module added, no module boundary moved.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Android-only, native Kotlin | Kotlin + Compose/Material 3, minSdk 29 / targetSdk 36; no iOS/desktop/web surface | PASS |
| II. Clean-room, 100% our own code | No new dependency; no Mister code/text copied; no YouTube downloader touched | PASS |
| III. Research first, never guess | `research.md`: every external fact sourced (RFC 9110 §10.2.3, Kotlin cancellation, Room migrations); the 3-re-try bound and the "actively transferring" definition are the spec's adopted defaults, decided on their own merit | PASS |
| IV. Preview design is the law | No new screen; the only new user-visible surface is a notification with minimal professional English copy | PASS |
| V. Modular architecture | `LinkRefresher` stays in `:core-engine`, injected; engine never knows UI; notification observer lives in `:app`; no boundary crossed | PASS |
| VI. Engine truth | Room single source of truth (`queueRetryCount` persisted, `retryCount`/`nextRetryAt`/`errorReason` already persisted); statuses show only what the engine reports; probe-before-download and validator-safe resume reused unchanged | PASS |
| VII. Low-end first | Evidence rule and host cap work with whatever workers exist (single-worker → auth/expired path); no new per-worker cost (one `Long` per host, one `Int` per run) | PASS |
| VIII. Self-heal from day one | Bounded healing: retry budget bounded at both levels (5/episode, 3 queue-level); no infinite loop by construction; `REFRESHING_LINK` recovery re-enters the wait on restart | PASS |
| IX. Privacy and Play compliance | No secrets involved; no new permissions except the existing notification flow (`POST_NOTIFICATIONS` best-effort, never a crash) | PASS |
| X. Verify before delivery | `quickstart.md` names the harness scenarios per SC; delta testing only; SC-008 by inspection grep; on-device rows (tap-through, literal expired-link flow) stay explicitly open | PASS |

**Re-check after Phase 1 design**: no gate failed. The per-run
in-memory host-limit cap (research Decision 9) is no longer a
boundary judgment inviting a gate decision: spec FR-005 now
explicitly adopts it as a 2.4 mechanism (in-memory, per-run,
unpersisted, no learning, no adaptive starting count), with the
spec-literal fallback (relaunch after siblings finish → 403
misrouted to `REFRESHING_LINK`, failing SC-002) recorded as
rejected. The cap writes no table, learns nothing across downloads,
and adapts no starting count, so it is not Phase 2.6 scope.

## Project Structure

### Documentation (this feature)

```text
specs/007-phase-2-4-retry-backoff-link-expiry/
├── plan.md              # This file (/speckit-plan command output)
├── research.md          # Phase 0 output (/speckit-plan command)
├── data-model.md        # Phase 1 output (/speckit-plan command)
├── quickstart.md        # Phase 1 output (/speckit-plan command)
├── contracts/           # Phase 1 output (/speckit-plan command)
│   └── retry-backoff-link-expiry.md
└── tasks.md             # Phase 2 output (/speckit-tasks command - NOT created by /speckit-plan)
```

### Source Code (repository root)

```text
core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── ErrorClassifier.kt        # classifyWithEvidence(), isReset(), EpisodeExhausted plumbing
├── HostWaitRegistry.kt       # NEW: per-host Retry-After not-before map (FR-013)
├── LinkRefresher.kt          # CHANGED: refresh(download): RefreshedLink? + RefreshedLink
├── DownloadEngine.kt         # NEW DownloadEvent variants (RetryScheduled, EpisodeExhausted,
│                             #   LinkExpired, LinkRefreshed, HostLimitEvidence)
├── DownloadStateMachine.kt   # REFRESHING_LINK leaves dormantStates; no table change
├── EngineImpl.kt             # evidence check at 3 failure sites; REFRESHING_LINK flow;
│                             #   queue-level re-try; per-run host-limit cap; host gate pre-request
├── StallWatchdog.kt          # stall re-queue counts as one retry attempt (T012)
├── SegmentPlanner.kt         # backoff segments never steal candidates; thief inherits
│                             #   victim's attempt count (T014)
├── Recovery.kt               # REFRESHING_LINK rows in reconcile list (clamp only)
└── di/EngineModule.kt        # unchanged wiring (Optional<LinkRefresher> already exists)

core-data/src/main/java/com/dreamsofts/neodm/data/
├── DownloadEntity.kt         # NEW: queueRetryCount: Int = 0
├── NeoDMDatabase.kt          # version 1 → 2
├── DataModule.kt             # register Migration(1, 2)
└── Migrations.kt             # NEW: MIGRATION_1_2 (ALTER TABLE … ADD COLUMN … DEFAULT 0)
core-data/schemas/             # regenerated schema JSON for v2 (committed)

core-network/src/main/java/com/dreamsofts/neodm/network/
└── RetryAfter.kt             # unchanged (parse already unjittered, capped at 300 s)

harness/src/main/kotlin/com/dreamsofts/neodm/harness/
└── scenarios/
    ├── ErrorScenarios.kt     # NEW: forbidden-first-request, forbidden-all-connections
    └── FaultScenarios.kt     # NEW: reset-on-connect hook (or documented fake-Call.Factory fallback)

app/src/main/java/com/dreamsofts/neodm/
└── service/LinkExpiredNotifier.kt  # NEW: observes DownloadEvent.LinkExpired, posts notification
                                    #   (channel neodm_link_expired, IMPORTANCE_HIGH, tap carries referrer)

core-engine/src/test/java/com/dreamsofts/neodm/engine/
├── ErrorClassifierTest.kt    # evidence classification incl. tie-break
├── HostWaitRegistryTest.kt   # NEW
├── DownloadStateMachineTest.kt # REFRESHING_LINK transitions (T009)
├── RetryHarnessTest.kt       # NEW: SC-001–SC-007 harness scenarios
├── RecoveryTest.kt           # REFRESHING_LINK rows
└── EngineTestKit.kt          # linkRefresher test double shape updated to new signature
core-data/src/test/java/com/dreamsofts/neodm/data/
└── MigrationTest.kt          # NEW: migration 1→2 preserves rows, queueRetryCount = 0 (T037)
```

**Structure Decision**: No new module. The work lands in the
existing `:core-engine` / `:core-data` / `:core-network` /
`:harness` / `:app` modules along their existing dependency arrows
(features → core, never the reverse); the engine gains one small
pure-Kotlin class (`HostWaitRegistry`) and one contract value type
(`RefreshedLink`).

## Implementation Phases (for the Tasks stage — dependency order)

### Phase A — Pure pieces first (no engine wiring)

1. `ErrorClassifier.classifyWithEvidence` + `isReset` (contract §2),
   with unit tests for all five outcomes and the tie-break.
2. `HostWaitRegistry` (contract §5) with unit tests.
3. `LinkRefresher` contract change + `RefreshedLink` (contract §3);
   update `EngineTestKit` and existing callers to compile against
   the new signature (call sites are deleted in Phase C, so this
   step is signature-only).
4. New `DownloadEvent` variants (data-model §5).

### Phase B — Persisted state

5. `DownloadEntity.queueRetryCount`, `NeoDMDatabase` v2,
   `MIGRATION_1_2`, registration in `DataModule`, regenerated
   schema JSON, migration test (existing v1 rows open as v2 with
   `queueRetryCount = 0`).

### Phase C — Engine wiring (in dependency order)

6. `attemptBeganMs` on `SegmentHandle`/`WorkerHandle`; host gate
   (`HostWaitRegistry.waitUntil`) checked before every new request
   (probe, re-probe, segment attempt, slice fetch, single-stream).
7. Evidence check at the three failure sites
   (`segmentAttempt`, `fetchSegmentSlice`, `downloadAttempt`) +
   probe path (`AUTH_EXPIRED` by definition); `HOST_LIMIT` outcome
   → segment PENDING + `HostLimitEvidence` + per-run cap (research
   Decision 9); `AUTH_EXPIRED` → §3 flow.
8. `EpisodeExhausted` outcomes (segment / parallel / single-stream)
   + supervisor `awaitAll` handling + queue-level re-try handler
   (Decision 7): QUEUED + `nextRetryAt = now + 30 s` +
   `queueRetryCount + 1` + delayed restart guarded by
   still-QUEUED-with-same-`nextRetryAt`; 4th episode exhaustion
   (`queueRetryCount == 3`) → FAILED. Initial enqueue probe
   exhaustion → FAILED (spec FR-011 carve-out); resume re-probe
   exhaustion → queue end.
   Pause discards the episode (`retryCount` → 0); split inherits
   the victim's attempt count; restart seeds attempts from the row
   `retryCount`.
9. `REFRESHING_LINK` flow (research Decision 6): supervisor-level
   transition + `LinkExpired` event + slot release + engine-scope
   refresh await (`refreshJobs` map, cancelled from `cancel(id)`)
   + validator check + resume/restart/FAILED branches + single
   refresher call (no loop). Delete the two inline refresh call
   sites. `Recovery` gains `REFRESHING_LINK` rows; `ready`
   re-enters the wait and re-emits `LinkExpired` once per start.
10. `retryCount`/`nextRetryAt`/`errorReason` writes audited at every
    new transition (FR-014); `RetryScheduled` /
    `EpisodeExhausted` / `LinkRefreshed` emissions added.

### Phase D — App surface + harness

11. `:app` `LinkExpiredNotifier` (research Decision 12): observe
    events, post on `neodm_link_expired` (`IMPORTANCE_HIGH`), tap
    `PendingIntent` carries the referrer URL; `POST_NOTIFICATIONS`
    denied → silent no-op, never a crash.
12. Harness hooks: `forbidden-first-request`,
    `forbidden-all-connections`, `reset-on-connect` (research
    Decisions 3, 14).

### Phase E — Verification (delta only)

13. Unit suites (`:core-engine`, `:core-data`, `:core-network`
    debug unit tests) + `RetryHarnessTest` (SC-001–SC-007 per
    `quickstart.md` §2) + `assembleDebug` via the sandbox recipe
    (truststore refresh, `./gradlew --stop` if the daemon lock
    blocks, `sandbox/run-build.sh`).
14. SC-008 inspection grep (no `WebView`; exactly one refresh call
    site) recorded in `proof.md`; open on-device rows listed, not
    claimed.

## Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Tail misroute: host-limited segment relaunched after siblings finish gets 403 with no siblings transferring → wrongly sent to refresh | SC-002 fails on `connection-limit` | Per-run in-memory cap (Decision 9); harness test proves the tail completes |
| `REFRESHING_LINK` await strands the row if a future implementor blocks non-cancellably | Row waits forever despite user cancel | Contract requires cancellable suspension; test double proves cancel ends the wait; `refreshJobs` map gives `cancel(id)` a handle |
| Queue fairness unprovable without a concurrency cap | Spec FR-011 / SC-004 no longer claim cap-based fairness ("other queued downloads run before it") | Stated limitation: 2.4 proves delay + ordering field + fresh downloads starting during the wait; cap-based fairness is a 3.4 row (research Decision 7) |
| RST heuristic false positive | A non-reset IOException misread as reset | Only gates the evidence rule when siblings transfer; unit-tested with synthetic exceptions; harness `reset-on-connect` hook proves the real path |
| Same-ms tie in `lastByteAtMs > attemptBeganMs` | Host limit misread as expired link | Fails safe toward refresh (documented); the cost is one user-assisted refresh, not a dead-URL loop |
| Migration 1→2 on a device with a v1 database | Crash loop on first launch if wrong | Explicit `Migration` (one-line `ALTER TABLE … DEFAULT 0`), migration test, regenerated schema JSON committed; never destructive fallback |
| Initial enqueue probe exhaustion | Ambiguity: queue-level re-try or FAILED? | Decided in spec FR-011 (and research Decision 8): FAILED (nothing downloaded, no progress to protect); resume re-probe exhaustion goes to the queue end |
| `Retry-After` HTTP-date form and clock skew | Wait computed from a wrong clock | Existing `RetryAfter.parse` already handles both forms and caps at 300 s; delay-seconds is immune to skew and is the form the harness uses |

## Complexity Tracking

> Fill ONLY if Constitution Check has violations that must be justified

| Violation | Why Needed | Simpler Alternative Rejected Because |
|---|---|---|
| Per-run host-limit cap in the supervisor (looks like 2.6 settling) | Without it, FR-004's "no replacement connection while siblings run" is false at the tail and SC-002 fails. Spec FR-005 now explicitly adopts the cap as a 2.4 mechanism, so this is a recorded design decision, not an unresolved boundary judgment | Relaunch-after-siblings misroutes a healthy download to `REFRESHING_LINK`; the cap is in-memory, per-run, unpersisted — it is not 2.6's table/learning/adaptive-start (research Decision 9) |
| `LinkRefresher` signature change (breaking) | The Phase 1 `String?` shape cannot carry validators, so FR-009's match rule is unimplementable on it | Re-probing for validators doubles requests and cannot distinguish mismatch from probe failure (research Decision 5) |
| No other complexity added | — | — |
