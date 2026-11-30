# Tasks: Phase 2.4 — Retry + Backoff + Link Expiry

**Input**: Design documents from `/specs/007-phase-2-4-retry-backoff-link-expiry/` (spec.md, plan.md, research.md, data-model.md, contracts/retry-backoff-link-expiry.md, quickstart.md)

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Tests are included — the spec's success criteria (SC-001–SC-007) explicitly require harness proof, and quickstart.md §1–§2 names the suites. Tests are written first and must FAIL before implementation where they cover new behaviour.

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

**Execution order rule (binding)**: Within each user story, tasks execute in **section order, not ID order** — the "Tests for User Story N" subsection is written first (tests MUST FAIL before implementation), then the "Implementation for User Story N" subsection. Task IDs are stable labels for traceability only (e.g. T041 is the US4 test even though its number is higher than the US4 implementation tasks T036–T040); a higher ID never means "do this later" when the task sits in an earlier section. Phase order (Setup → Foundational → user stories → Polish) still governs across phases, per Dependencies & Execution Order below.

**Project rules (non-negotiable)**: Android only (Kotlin + Jetpack Compose, Material 3, official Compose Navigation first). Research first, never guess — source every external fact. Library-first UI: no new screen in this phase (only the link-expired notification). Test only what changed or is new (delta testing). Report honestly what was verified and what was not. **Local verification only**: every JVM needs `-Djava.net.preferIPv4Stack=true` (JAVA_TOOL_OPTIONS carries it); refresh the truststore before every build (`~/workspace/project-neo/sandbox/refresh-truststore.sh`); stop the host Gradle daemon first (`./gradlew --stop`) if the daemon lock blocks; run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]`. **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first.

**Carried-forward numbers (do not re-decide)**: retryable = timeouts, resets, 408, 429, 5xx except 507; never-retry = 400/401/403/404/405/410/413/415/422/451/507 (403 re-read through the FR-004/FR-006 evidence rule); `Retry-After` honoured on 429 and 503, capped at 300 s; exponential backoff 2 s doubling, capped at 60 s, ±25% jitter on backoff only (never shortens a `Retry-After` wait); at most 5 attempts per episode; stall threshold 20 s; queue-level re-try `nextRetryAt` ≥ 30 s; at most 3 queue-level re-tries (exactly 3 re-queues; FAILED on the 4th episode exhaustion, when `queueRetryCount == 3`).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[P] per shared file**: At most one task appending to a given file keeps `[P]`; the other tasks appending to that same file run sequentially after it (they would otherwise merge-conflict). `RetryHarnessTest.kt` is the shared file in this phase — only T016 keeps `[P]` for it; T017, T024, T035, T041, T042, T046, T048, T056–T059 append to it sequentially (T035 and T042 never carried `[P]`).
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Path Conventions

- Engine: `core-engine/src/main/java/com/dreamsofts/neodm/engine/`
- Data: `core-data/src/main/java/com/dreamsofts/neodm/data/`
- Network: `core-network/src/main/java/com/dreamsofts/neodm/network/`
- Harness: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/`
- App: `app/src/main/java/com/dreamsofts/neodm/service/`
- Tests: `core-engine/src/test/java/com/dreamsofts/neodm/engine/`, `core-data/src/test/java/com/dreamsofts/neodm/data/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the baseline is green and the harness hooks this phase needs exist before any code changes.

- [x] T001 Verify baseline green via the sandbox recipe (`~/workspace/project-neo/sandbox/refresh-truststore.sh`, then `~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest assembleDebug`) and record the baseline result in `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md`
- [x] T002 [P] Confirm which harness scenarios already exist in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ErrorScenarios.kt` and `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/FaultScenarios.kt` (`rate-limited-429`, `unavailable-503`, `dropped-connection`, `reset-connection`, `connection-limit`, `signed-url-expiry`) and list the missing hooks (`forbidden-first-request`, `forbidden-all-connections`, `reset-on-connect`) that T023 must add

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Pure, engine-unwired pieces every user story depends on — classifier, host-wait registry, refresh contract, events. No engine wiring here.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete.

- [x] T003 Implement `ErrorClassifier.classifyWithEvidence()` plus `isReset()` and the evidence outcome type (`HOST_LIMIT` / `AUTH_EXPIRED` / `RETRYABLE` / `NEVER_RETRY`) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt` per `contracts/retry-backoff-link-expiry.md` §2 (HOST_LIMIT iff a sibling's `lastByteAtMs > attemptBeganMs`; first request or no sibling transferring → AUTH_EXPIRED **for 403/410 only**; a 429 or RST with no sibling transferring → RETRYABLE, normal retryable backoff per FR-001 with no refresh flow; 410 always AUTH_EXPIRED; RST detected by case-insensitive "connection reset" message heuristic; same-ms tie fails safe toward AUTH_EXPIRED)
- [x] T004 [P] Add evidence-classification unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ErrorClassifierTest.kt` covering all five outcomes (HOST_LIMIT, AUTH_EXPIRED first-request 403, AUTH_EXPIRED all-connections 403, AUTH_EXPIRED single-worker 403, RETRYABLE 429/RST with no sibling transferring — normal retryable backoff, no refresh flow), the same-ms tie-break, 410 always AUTH_EXPIRED, and the RST heuristic with synthetic exceptions
- [x] T005 [P] Create `HostWaitRegistry` (in-memory per-host `Retry-After` not-before map: `record(host, waitMs)` stores `max(existing, now + waitMs)`, `waitUntil(host)` returns the value or null, host key lower-cased URL host, never persisted) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/HostWaitRegistry.kt` with unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/HostWaitRegistryTest.kt` (record/max/gate)
- [x] T006 Change the `LinkRefresher` contract in `core-engine/src/main/java/com/dreamsofts/neodm/engine/LinkRefresher.kt` to `suspend fun refresh(download: DownloadEntity): RefreshedLink?` and add the `RefreshedLink` data class (`url: String`, `fileName: String?`, `totalBytes: Long?`, `etag: String?`) per `data-model.md` §3–§4 (suspension must be cancellable, must not swallow `CancellationException`; engine calls it at most once per expiry)
- [x] T007 Update the `LinkRefresher` test double in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTestKit.kt` and all existing callers in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` to compile against the new signature (signature-only change; the two inline refresh call sites are deleted in T031, not here)
- [x] T008 [P] Add the five new `DownloadEvent` variants in `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadEngine.kt` per `data-model.md` §5 (`RetryScheduled(reason, attempt, nextRetryAtMs)`, `EpisodeExhausted(reason, queueRetryCount)`, `LinkExpired(referrer, fileName, totalBytes, etag)`, `LinkRefreshed(newUrl, resumedFromOffsetBytes)`, `HostLimitEvidence(host, signal, timestampMs)` with signals `FORBIDDEN_403` / `RATE_LIMITED_429` / `CONNECTION_RESET`)
- [x] T009 [P] Add unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/DownloadStateMachineTest.kt` asserting the already-allowed transitions `RUNNING → REFRESHING_LINK → RUNNING / FAILED / CANCELLED` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadStateMachine.kt` (no transition-table change; `REFRESHING_LINK` stays in `dormantStates`; delayed restart goes `QUEUED → PROBING → RUNNING` through the existing `runWorker` entry path)
- [x] T010 [P] Verify `RetryAfter.parse` in `core-network/src/main/java/com/dreamsofts/neodm/network/RetryAfter.kt` is unjittered and capped at 300 s with unit tests in the new `core-network/src/test/java/com/dreamsofts/neodm/network/RetryAfterTest.kt` (decimal-seconds and HTTP-date forms, over-long value capped at 300 s, unparseable header returns null and never crashes)

**Checkpoint**: Foundation ready — pure pieces compile and their unit tests pass; user story implementation can now begin.

---

## Phase 3: User Story 1 — Transient failures retry per segment with backoff; healthy workers unaffected (Priority: P1) 🎯 MVP

**Goal**: A worker's retryable failure retries only that segment from its durable offset with the carried-forward backoff; healthy workers continue; stalls, pauses, and re-splits preserve the retry budget; single-stream downloads retry the same way.

**Independent Test**: Against the harness: drop one worker's connection with a retryable error while others proceed; stall one worker (>20 s with no bytes); return 429 with `Retry-After` to one worker. Assert per scenario: the affected segment retries with the carried-forward backoff (2 s doubling, 60 s cap, ±25% jitter), resumes from its durable offset (zero bytes re-requested beyond the 2.3 checkpoint bound), the download completes, and the final hash matches.

### Tests for User Story 1

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [x] T016 [P] [US1] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` for `rate-limited-429` (default `Retry-After: 5`), `unavailable-503`, and `dropped-connection` / `reset-connection`: segment retries after the recorded delay, healthy workers continue, zero bytes re-requested beyond the 2.3 checkpoint bound, final hash matches (timing asserted from recorded `EngineTestKit` delays and the harness request log, never wall time)
- [x] T017 [US1] Add harness stall test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`: worker stalled with no bytes (injectable stall threshold, 2 s in tests) has its connection dropped, its segment re-queued from its durable offset, the stall counts as one retry attempt, healthy workers keep running
- [x] T056 [US1] Add harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` for spec FR-015 / US1 acceptance scenario 3: a worker failing with a never-retry status (404) starts no retry episode and the download fails only after its siblings finish their in-flight attempts (the 2.1 `awaitAll` semantics — no fail-fast, siblings are not cut off mid-attempt), with the recorded reason
- [x] T057 [US1] Add harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` for spec FR-019 (pause during backoff): user pause cancels an in-flight backoff, the download goes PAUSED, the interrupted episode's `retryCount` is discarded (reset to 0), and resuming starts a fresh episode
- [x] T058 [US1] Add harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` for spec FR-018 (re-split during backoff): a segment in retry backoff is never a steal candidate, the split thief inherits the victim's attempt count, and a split never resets a retry budget
- [x] T059 [US1] Add harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` for spec FR-016 (single-stream retry): a single-stream (STREAM) failure retries from its durable offset after re-probe under the same FR-001 backoff, and an expired single-stream link follows the same `REFRESHING_LINK` flow

### Implementation for User Story 1

- [x] T011 [US1] Audit and fix every segment retry path in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`segmentAttempt`, `fetchSegmentSlice`, `downloadAttempt`) so no retry happens without a recorded delay (`delayMs`) — a tight retry loop must be impossible by construction
- [x] T012 [US1] Ensure a stalled worker's re-queue counts as one retry attempt for that segment's episode in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` and `core-engine/src/main/java/com/dreamsofts/neodm/engine/StallWatchdog.kt` (carried from spec 004 FR-025: no bytes for more than 20 s → connection dropped, segment re-queued from its durable offset)
- [x] T013 [US1] Implement pause-cancels-backoff in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: user pause cancels any in-flight backoff, download goes PAUSED, the interrupted episode's `retryCount` is discarded (reset to 0), resuming starts a fresh episode
- [x] T014 [US1] Preserve the retry budget across re-splits in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` and `core-engine/src/main/java/com/dreamsofts/neodm/engine/SegmentPlanner.kt`: a segment in retry backoff is never a steal candidate (only segments with a live RUNNING worker are eligible), the split thief inherits the victim's attempt count, a split never resets a retry budget
- [x] T015 [US1] Apply retry to single-stream (STREAM) downloads in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: a single-stream failure retries from its durable offset after re-probe under the same FR-001 backoff

**Checkpoint**: At this point, User Story 1 should be fully functional and testable independently (MVP).

---

## Phase 4: User Story 2 — A 403 means one thing only after the evidence is checked (Priority: P1)

**Goal**: A 403/429/RST on a new connection while a sibling transfers is host-limit evidence (event only, no retry consumed, segment returns to the planner, no replacement connection while siblings run); a first-request or all-connections 403 is auth/expired and goes down the refresh path.

**Independent Test**: Against the harness: (a) host that accepts N connections then returns 403/429/RST on the (N+1)-th while the first N transfer — assert the download does not fail, no retry episode is consumed, the segment returns to the planner at its durable offset, no replacement connection to that host is opened while siblings run, and a host-limit evidence event is emitted; (b) host that returns 403 on the first request — assert the download enters `REFRESHING_LINK`, not a retry loop; (c) host that returns 403 on all connections mid-download — assert the same refresh path, not a host-limit event.

### Tests for User Story 2

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [x] T023 [P] [US2] Add harness hooks `forbidden-first-request` and `forbidden-all-connections` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ErrorScenarios.kt` and `reset-on-connect` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/FaultScenarios.kt` (or document the fake-`Call.Factory` fallback if the hook cannot be added)
- [x] T024 [US2] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`: `connection-limit` (limit 2, 4-segment download) — no failure, no retry attempt consumed, `HostLimitEvidence` emitted, download completes with matching hash, never more than 2 concurrent connections after the evidence is emitted; `forbidden-first-request` → enters `REFRESHING_LINK`; `forbidden-all-connections` → same refresh path with no host-limit event
- [x] T025 [US2] Add harness tail-case test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`: a host-limited segment relaunched after its siblings finish completes with a matching hash and is not misrouted to `REFRESHING_LINK` (proves the per-run cap from T021)

### Implementation for User Story 2

- [x] T018 [US2] Add `attemptBeganMs` (`@Volatile var`, set just before `call.execute()` for every attempt) to `SegmentHandle` and `WorkerHandle` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (a sibling counts as actively transferring iff `lastByteAtMs > attemptBeganMs`)
- [x] T019 [US2] Wire the evidence check at the three failure sites in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`segmentAttempt`, `fetchSegmentSlice`, `downloadAttempt`) using `ErrorClassifier.classifyWithEvidence()` from T003
- [x] T020 [US2] Route the probe path in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` so a 403 on the very first request (probe or first worker) is `AUTH_EXPIRED` by definition — no evidence check, no retry episode, straight to the §3 refresh flow
- [x] T021 [US2] Implement the `HOST_LIMIT` outcome in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: affected segment returns to the planner as PENDING at its durable offset, no retry attempt consumed, `HostLimitEvidence` event emitted, and the per-run in-memory cap set (`observedHostLimit` = live transferring workers at that moment; supervisor launch gate becomes `liveWorkers >= min(plannedCap, observedHostLimit ?: plannedCap)`; dies with the run, never persisted, never shared across downloads) — spec FR-005 explicitly adopts this cap as a 2.4 mechanism, it is not Phase 2.6 scope
- [x] T022 [US2] Ensure a 410 is always `AUTH_EXPIRED` (link expired), never `HOST_LIMIT`, in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt` and `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`

**Checkpoint**: At this point, User Stories 1 AND 2 should both work independently — the two sides of the 403 evidence rule are proven apart, not just asserted.

---

## Phase 5: User Story 3 — An expired link is refreshed with the user's help and resumes from its offset (Priority: P1)

**Goal**: An expired link parks the download in `REFRESHING_LINK` (slot released, no timeout while the app is alive), emits the link-expired event, and — via the single injected `LinkRefresher` contract proven by a harness test double — resumes from the durable offset on matching validators, restarts from zero on mismatch, or fails cleanly with `LINK_EXPIRED` on a failed refresh. The matching-download capture mechanism (spec FR-008) is deferred to the Phase 4.4/5.5 implementors; in this phase the test double supplies the fresh URL directly and no task wires the capture — the handoff is recorded in `proof.md` by T055.

**Independent Test**: Against the harness, with a test-double `LinkRefresher`: (a) short-expiry signed link expires mid-download → assert the download enters `REFRESHING_LINK`, a link-expired event is emitted with the referrer, and the test double returns a fresh URL with matching validators → resume from the durable offset, zero bytes re-requested, hash matches; (b) same, but the fresh URL's validators differ → assert restart from zero, no splicing, hash matches the new file; (c) test double returns null (or no implementor is registered) → assert the download goes FAILED with a clear `LINK_EXPIRED` reason and no retry loop.

### Tests for User Story 3

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [x] T033 [P] [US3] Add `REFRESHING_LINK` recovery tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RecoveryTest.kt`: `REFRESHING_LINK` rows are clamped to trusted offsets with status untouched, and `ready` re-enters the wait and re-emits `LinkExpired` once per start
- [x] T035 [US3] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` with a test-double `LinkRefresher`: `signed-url-expiry` (short `--signed-url-ttl`) with a matching fresh URL → resume from durable offset, zero bytes re-downloaded, hash matches; mismatching fresh URL → restart from zero, no splicing, hash matches the new file; null refresh / no implementor → FAILED with clear `LINK_EXPIRED`, no retry loop; and, while one download waits in `REFRESHING_LINK`, assert another queued download starts (spec FR-012 slot release — the waiting download holds no queue run slot). The test double stands in for the deferred matching-download capture (spec FR-008): it supplies the fresh URL directly; no capture wiring is built or tested here

### Implementation for User Story 3

- [x] T026 [US3] Implement the supervisor-level `REFRESHING_LINK` transition in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: persist the row with `errorReason = LINK_EXPIRED`, emit `DownloadEvent.LinkExpired` carrying referrer, file name, total size, and ETag, end the worker job and release the queue run slot
- [x] T027 [US3] Implement the engine-scope refresh await in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (a `refreshJobs` map giving `cancel(id)` a handle; the await is cancelled on user cancel; the refresher is called at most once per expiry — a failed refresh is never retried by looping the call; no fixed timeout while the app is alive)
- [x] T028 [US3] Implement the validator check in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: every supplied `RefreshedLink` validator must equal the stored value (file name, size, ETag); a null validator is "not observed" and is skipped, never a match or mismatch; all supplied validators match → re-probe the fresh URL and resume from the durable offset, emitting `LinkRefreshed(newUrl, resumedFromOffsetBytes)`; any supplied validator differs → discard the `.part`, restart from zero with reason `REFRESHED_FILE_CHANGED`, never splice, emitting `LinkRefreshed(newUrl, 0)`; the validator-safe resume rules from spec 006 FR-009 (200-to-ranged discards the partial file; 416 handled, never a loop; no strong validator means resume is unsafe) apply unchanged on the refreshed link
- [x] T029 [US3] Implement the failed-refresh branches in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: refresher returns null, or no implementor is registered, or the refreshed URL itself fails with 403 on first use → download goes FAILED with a clear `LINK_EXPIRED` reason; the engine must not retry the dead URL and must not loop the refresher
- [x] T030 [US3] Handle cancel-while-refreshing in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: user cancel while in `REFRESHING_LINK` → CANCELLED cleanly with no partial publish, and a refreshed link arriving for an already-cancelled download is discarded
- [x] T031 [US3] Delete the two inline refresh call sites in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` so the supervisor-level flow from T026–T027 is the exactly-one refresh call site (verified by the SC-008 grep in T052)
- [x] T032 [US3] Add `REFRESHING_LINK` rows to `Recovery.reconcile()` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Recovery.kt` (clamp segments to trusted offsets as for PAUSED / RETRY_WAIT, status untouched) and make `EngineImpl.ready` re-enter the refresh wait for those rows (re-emit `LinkExpired` once, re-await the refresher); `RETRY_WAIT` rows keep status + `nextRetryAt` and resume the wait from the stored `nextRetryAt` with the episode seeded from the row `retryCount`
- [x] T034 [P] [US3] Create the link-expired notifier in `app/src/main/java/com/dreamsofts/neodm/service/LinkExpiredNotifier.kt`: observe `DownloadEvent.LinkExpired` and post a notification ("Link expired — tap to refresh", minimal professional English) on channel `neodm_link_expired` with `IMPORTANCE_HIGH`; the tap `PendingIntent` carries the stored referrer URL for the Phase 4.4 handler; `POST_NOTIFICATIONS` denied → silent no-op, never a crash

**Checkpoint**: At this point, User Stories 1, 2, AND 3 should all work independently.

---

## Phase 6: User Story 4 — An exhausted episode goes to the end of the queue and tries again later (Priority: P2)

**Goal**: An exhausted episode (5 attempts) re-queues the download at the end of its queue with `nextRetryAt` ≥ 30 s and a persisted `queueRetryCount`, bounded at exactly 3 queue-level re-tries (FAILED on the 4th episode exhaustion), then FAILED. While it waits it holds no run slot, so a fresh download enqueued during the wait starts immediately. Cap-based fairness ("other queued downloads run before it" under a concurrency cap) is a Phase 3.4 row and is NOT proven here — no queue engine or concurrency cap exists yet, so T041 asserts only the delay, the ordering field, and the fresh-download start.

**Independent Test**: Against the harness: server that fails every request with 503 for a fixed window, then recovers. Assert: the download exhausts its episode, is re-queued at the end with `nextRetryAt` at least 30 s after the failure, a fresh download enqueued during the wait starts immediately, and on re-try (fresh episode) it completes with a matching hash. Separately, against a server that never recovers, assert the download reaches FAILED after exactly 3 queue-level re-tries (FAILED on the 4th episode exhaustion) with the recorded reason, and never cycles beyond that bound. Cap-based fairness is NOT asserted — it is a Phase 3.4 row.

### Tests for User Story 4

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [x] T037 [P] [US4] Add Room migration test in the new `core-data/src/test/java/com/dreamsofts/neodm/data/MigrationTest.kt`: a v1 database opens as v2 with `queueRetryCount = 0` on every pre-existing row
- [x] T041 [US4] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`: 503 window then recovery — episode exhausts, re-queued at end with `nextRetryAt` ≥ 30 s out, a fresh download enqueued during the wait starts immediately (proves the delay, the ordering field, and the fresh-download start — the only fairness facts provable without a queue engine; cap-based "other queued downloads run first" is a Phase 3.4 row and is NOT asserted), re-try with a fresh episode completes with matching hash; never-recovering server — FAILED after exactly 3 queue-level re-tries (FAILED on the 4th episode exhaustion), never cycles beyond the bound
- [x] T042 [US4] Add harness test proving the queue-level bound survives a restart: `queueRetryCount` is persisted in the Room `downloads` row (not memory-only), so a crash cannot reset the 3-re-try bound, in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` (it needs the harness engine lifecycle to kill and restart the engine against the same Room database)

### Implementation for User Story 4

- [x] T036 [US4] Add `queueRetryCount: Int = 0` (`@ColumnInfo(defaultValue = "0")`) to `DownloadEntity` in `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadEntity.kt`; bump `NeoDMDatabase` version 1 → 2 in `core-data/src/main/java/com/dreamsofts/neodm/data/NeoDMDatabase.kt`; add `MIGRATION_1_2` (`ALTER TABLE downloads ADD COLUMN queueRetryCount INTEGER NOT NULL DEFAULT 0`) in `core-data/src/main/java/com/dreamsofts/neodm/data/Migrations.kt` (new file); register it in `DataModule.provideDatabase` via `.addMigrations(...)` in `core-data/src/main/java/com/dreamsofts/neodm/data/DataModule.kt`; commit the regenerated schema JSON under `core-data/schemas/`; no destructive fallback; no host-history table is written in this phase (FR-005)
- [x] T038 [US4] Implement the `EpisodeExhausted(reason)` outcome (distinct from never-retry `Terminal(reason)`) for segment, parallel, and single-stream paths plus supervisor `awaitAll` handling in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: no fail-fast, siblings are not cut off mid-attempt; exhaustion of the initial enqueue probe still fails the download (nothing downloaded, no progress to protect — spec FR-011 carve-out); exhaustion of a resume re-probe goes to the queue end
- [x] T039 [US4] Implement the queue-level re-try handler in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: on episode exhaustion with `queueRetryCount < 3`, status `QUEUED`, `nextRetryAt = now + 30_000 ms`, `queueRetryCount + 1`, `retryCount` reset to 0 (fresh episode), `errorReason` kept; a delayed restart (engine scope, injected `delayMs`) calls `startWorker` after `nextRetryAt` only if the row is still QUEUED with that same `nextRetryAt`; on episode exhaustion with `queueRetryCount == 3` (the 4th episode exhaustion overall, after exactly 3 queue-level re-tries) the download goes FAILED with the recorded reason and stops cycling
- [x] T040 [US4] Reset `queueRetryCount` to 0 on success (COMPLETED) and on a manual retry (fresh `enqueue`) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`; a user `resume()` on a QUEUED re-try row bypasses the wait but does not reset `queueRetryCount`; a QUEUED row with a past `nextRetryAt` (process died mid-wait) is startable by `resume()` or a later engine start, not auto-started by recovery

**Checkpoint**: At this point, User Stories 1–4 should all work independently. Limitation to record honestly: no queue engine exists yet (Phase 3.4), so "end of the queue" is QUEUED + `nextRetryAt` + a delayed restart — full cap-based fairness is a stated 3.4 limitation, not a 2.4 claim (plan research Decision 7).

---

## Phase 7: User Story 5 — A server that says "wait" is obeyed by every connection to that host (Priority: P2)

**Goal**: A `Retry-After` received on 429 or 503 binds every worker to that host and every other download to that host — no new request to that host starts before the interval elapses (capped at 300 s).

**Independent Test**: Against the harness: server returns 429 + `Retry-After: 10` to one worker while siblings run. Assert from the request log that no request to that host is made before the 10 s elapse (within jitter), the affected segment retries after the interval, and the download completes with a matching hash. Repeat with a `Retry-After` larger than 300 s and assert the wait is capped at 300 s.

### Tests for User Story 5

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [x] T046 [US5] Add harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`: 429 + `Retry-After: 10` to one worker while siblings run — no request to that host before 10 s elapse (prove from the request log, across all downloads to that host), retry after the interval, hash matches; `rate-limited-429` with `--retry-after 600` — wait capped at 300 s (assert from recorded delays)

### Implementation for User Story 5

- [x] T043 [US5] Enforce the host gate in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: `HostWaitRegistry.waitUntil(host)` is consulted before every new request to that host (enqueue probe, resume re-probe, segment attempt, slice fetch, single-stream attempt); in-flight requests are never cancelled
- [x] T044 [US5] Record `Retry-After` on 429 and 503 into `HostWaitRegistry` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (host key lower-cased URL host, `record` keeps the max); an unparseable `Retry-After` is treated as absent — standard exponential backoff governs, never a crash, never an infinite wait; a 429 without `Retry-After` uses standard backoff and sets no host-wide wait
- [x] T045 [US5] Verify and unit-test that jitter never shortens a `Retry-After` wait in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt` (and `core-network/src/main/java/com/dreamsofts/neodm/network/RetryAfter.kt`): the wait is at least the requested interval (capped at 300 s); jitter, if applied, may only extend it

**Checkpoint**: At this point, User Stories 1–5 should all work independently.

---

## Phase 8: User Story 6 — Retry state is visible and honest — nothing retries silently (Priority: P3)

**Goal**: While a download retries, waits, or refreshes its link, its persisted state (`RETRY_WAIT` with `nextRetryAt`, `REFRESHING_LINK` with `LINK_EXPIRED`, `retryCount`, `queueRetryCount`, `errorReason`) matches the engine's actual state at every step, and every transition emits an event through the existing event/health channel.

**Independent Test**: Harness run through a retry episode and a refresh episode; read back the Room row and the emitted events after each step. Assert: status, `retryCount`, `nextRetryAt`, and `errorReason` match the engine's actual state at every step; every transition (retry scheduled, episode exhausted, link expired, refreshed, host-limit evidence) emits an event; no status is ever shown that the engine did not report.

### Tests for User Story 6

- [x] T048 [US6] Add a Room read-back test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt`: after each step of a retry episode and a refresh episode, the Room row's status, `retryCount`, `queueRetryCount`, `nextRetryAt`, and `errorReason` match the engine's actual state, and every retry, exhaustion, expiry, refresh, and host-limit event was emitted through the existing event/health channel

### Implementation for User Story 6

- [x] T047 [US6] Audit `retryCount` / `nextRetryAt` / `errorReason` / `queueRetryCount` writes at every new transition in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (FR-014: `retryCount` = attempts used in the episode, `nextRetryAt` = `now + waitMs` in `RETRY_WAIT` / `null` in `REFRESHING_LINK` / `now + 30_000` on queue-level re-queue, `errorReason` = machine-readable code only) and add `RetryScheduled` / `EpisodeExhausted` / `LinkRefreshed` emissions at the decision points where they are missing
- [x] T049 [US6] Verify no status is shown that the engine did not report: `StateChanged` carries only engine-reported statuses (`RETRY_WAIT`, `REFRESHING_LINK`, `QUEUED`, `RUNNING`, `FAILED`, never a guessed stage) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` and `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadStateMachine.kt`

**Checkpoint**: All user stories should now be independently functional.

---

## Phase 9: Polish & Cross-Cutting Concerns

**Purpose**: Delta verification of the whole phase, the SC-008 inspection, and the proof record. No new behaviour.

- [x] T050 Run the delta unit suites via the sandbox recipe (`~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest`) and record pass/fail in `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md`
- [x] T051 Run the harness proof suites via the sandbox recipe (`~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest` covering `core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt` for SC-001–SC-007 per `quickstart.md` §2) and record per-scenario results in `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md`
- [x] T052 Run the SC-008 inspection grep from `quickstart.md` §3 (`grep -rn "WebView" core-engine/src/main core-data/src/main app/src/main --include='*.kt'` expecting no match; `grep -rn "linkRefresher?." core-engine/src/main --include='*.kt'` expecting exactly one refresh call site) and record the output in `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md`
- [x] T053 Run `~/workspace/project-neo/sandbox/run-build.sh assembleDebug` via the sandbox recipe, write the final `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md` (buildOk, testsPassed per suite, per-SC results SC-001–SC-008), and list the open on-device rows without claiming them passed (notification tap → referrer page in the in-app browser, literal expired-link flow on a real device, `POST_NOTIFICATIONS` denied behaviour)
- [x] T054 Verify no forbidden scope leaked into the build: no host-history table, no speed limiter (2.5), no per-host learned-limits settling (2.6) — the per-run in-memory cap is explicitly adopted by spec FR-005 and is not in this list — no `WAITING_NETWORK` / network callbacks (2.11), no Supervisor/Doctor heal ladder (2.12), no multi-queue system (3.x), no browser or extractor `LinkRefresher` implementor (4.4/5.5), no silent background WebView refresh — record the check in `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md`
- [x] T055 Record the deferred FR-008 handoff in `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md`: the matching-download capture mechanism (file name + size + ETag → fresh URL to the engine) is Phase 4.4/5.5 implementor work, not built or wired in this phase; the 2.4 harness proves only the engine side (the `LinkRefresher` contract via the test double, T035), and the capture is an open handoff for the 4.4/5.5 implementors, not a passed proof

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies — can start immediately
- **Foundational (Phase 2)**: Depends on Setup completion — BLOCKS all user stories
- **User Stories (Phases 3–8)**: All depend on Foundational phase completion
  - User stories can then proceed in parallel (if staffed)
  - Or sequentially in priority order (P1 → P2 → P3)
- **Polish (Phase 9)**: Depends on all desired user stories being complete

### User Story Dependencies

- **User Story 1 (P1)**: Can start after Foundational (Phase 2) — no dependencies on other stories
- **User Story 2 (P1)**: Can start after Foundational (Phase 2) — its `AUTH_EXPIRED` outcome routes into the US3 refresh flow (T026), so US3 must exist before T024's forbidden-request harness tests can pass end to end
- **User Story 3 (P1)**: Can start after Foundational (Phase 2) — depends on T019/T020 classification outcomes for its entry points; independently testable with the test-double refresher
- **User Story 4 (P2)**: Can start after Foundational (Phase 2) — builds on the US1 episode budget (5 attempts) and the US2/US3 failure paths that produce `EpisodeExhausted`
- **User Story 5 (P2)**: Can start after Foundational (Phase 2) — wires the `HostWaitRegistry` from T005 into the US1 retry paths
- **User Story 6 (P3)**: Depends on US1–US5 transitions existing — audit only, no new behaviour

### Within Each User Story

- Tests (if included) MUST be written and FAIL before implementation
- Execution order inside a story is section order, not ID order: the story's Tests subsection first, then its Implementation subsection (see the Execution order rule at the top of this file); IDs are stable traceability labels only
- Models before services
- Services before endpoints
- Core implementation before integration
- Story complete before moving to next priority

### Parallel Opportunities

- All Setup tasks marked [P] can run in parallel
- All Foundational tasks marked [P] can run in parallel (within Phase 2)
- Once Foundational phase completes, all user stories can start in parallel (if team capacity allows)
- All tests for a user story marked [P] can run in parallel
- Different user stories can be worked on in parallel by different team members

---

## Parallel Example: User Story 3

```bash
# Launch all tests for User Story 3 together:
Task: "Add REFRESHING_LINK recovery tests in core-engine/src/test/java/com/dreamsofts/neodm/engine/RecoveryTest.kt"
Task: "Add harness tests in core-engine/src/test/java/com/dreamsofts/neodm/engine/RetryHarnessTest.kt with a test-double LinkRefresher"

# Launch implementation for User Story 3 together (different files):
Task: "Create the link-expired notifier in app/src/main/java/com/dreamsofts/neodm/service/LinkExpiredNotifier.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1: Setup
2. Complete Phase 2: Foundational (CRITICAL — blocks all stories)
3. Complete Phase 3: User Story 1
4. **STOP and VALIDATE**: Test User Story 1 independently
5. Deploy/demo if ready

### Incremental Delivery

1. Complete Setup + Foundational → Foundation ready
2. Add User Story 1 → Test independently → Deploy/Demo (MVP!)
3. Add User Story 2 → Test independently → Deploy/Demo
4. Add User Story 3 → Test independently → Deploy/Demo
5. Add User Story 4 → Test independently → Deploy/Demo
6. Add User Story 5 → Test independently → Deploy/Demo
7. Add User Story 6 → Test independently → Deploy/Demo
8. Each story adds value without breaking previous stories

### Parallel Team Strategy

With multiple developers:

1. Team completes Setup + Foundational together
2. Once Foundational is done:
   - Developer A: User Story 1
   - Developer B: User Story 2
   - Developer C: User Story 3
3. Stories complete and integrate independently

---

## Notes

- [P] tasks = different files, no dependencies
- [Story] label maps task to specific user story for traceability
- Each user story should be independently completable and testable
- Verify tests fail before implementing
- Commit after each task or logical group
- Stop at any checkpoint to validate story independently
- Avoid: vague tasks, same file conflicts, cross-story dependencies that break independence
- **Scope guard**: no production `LinkRefresher` implementor ships in this phase (browser 4.4, extractor 5.5); no host-history table (2.6); no silent background WebView refresh, ever; never push to GitHub, never run CI
- **Honesty note**: the real user-facing flow (notification tap → referrer page in the in-app browser → next matching download captured) cannot be proven in the harness — the in-app browser is Phase 4.4 and no phone is available — so the harness proves the engine contract and the event payload, and the full tap-through flow stays an explicitly open on-device row (T053)
