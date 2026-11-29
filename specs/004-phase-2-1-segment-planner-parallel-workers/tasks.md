# Tasks: Phase 2.1 — Segment Planner + Parallel Workers

**Input**: Design documents from `/specs/004-phase-2-1-segment-planner-parallel-workers/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/ (segment-planner.md, engine-2.1-delta.md, harness-connection-log.md), quickstart.md

**Tests**: Tests are included because the spec mandates them (SC-001–SC-008): planner unit + randomized simulation tests, `ConnectionPolicy` unit tests, repository tests, client-sizing unit test, harness tests, engine harness tests. Tests are written FIRST and must FAIL before implementation (TDD per the template rule for test tasks).

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story. P1 stories are ordered by dependency, not spec order: US3 (planner) → US1 (engine fan-out) → US2 (N TCP connections proof). US4/US5/US6 are P2 and build on the US1 fan-out.

**Local verification only**: All builds/tests run via the sandbox recipe (`~/workspace/project-neo/sandbox/run-build.sh [task...]`, truststore refreshed before every build session, `./gradlew --stop` first if the daemon lock blocks). **NEVER push to GitHub, NEVER run CI** — owner rule: all phases 0–9 complete locally first. **Delta testing only**: run only the suites the tasks name; never re-run unchanged suites. On-device rows stay open where no phone is available (SC-006 reboot, LOW-tier cap check) — record as open, never as passed.

**Key numbers (from spec clarifications 2026-11-26 — use these, do not invent others)**: split threshold 2 MiB (`totalBytes >= 2 MiB`); minimum segment 1 MiB; remainder bytes to the last segment; checkpoint HIGH 1 s / MID 2 s / LOW 3 s + 4 MiB trigger, one batched transaction; Dispatcher `maxRequests = 512`, `maxRequestsPerHost = 128`, `ConnectionPool(128, 5, TimeUnit.MINUTES)`; defaults 8 (LOW 4), normal cap 32 (LOW 16), advanced cap 128 (MID 32, LOW 16); stall threshold 20 s; retry backoff 2 s doubling, 60 s cap, ±25% jitter, max 5 attempts/episode. Room v1 schema reused as-is — **no migration**. Zero new dependencies (FR-032).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Path Conventions

- Android multi-module project at `~/workspace/project-neo`
- Modules: `:core-engine`, `:core-data`, `:core-network`, `:core-runtime`, `:harness`, `:app`
- Harness runs use `--file-size 64MiB` (research Decision 14: the 10 MiB default can only form 10 segments at the 1 MiB floor) — **except T024a, which needs its own 128 MiB harness restart** (see T024a + `quickstart.md` "128 MiB harness restart for T024a"); a 64 MiB file caps real segments at 64, so no 64 MiB run can ever prove 128 real workers.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the Phase 1 baseline is green and the sandbox recipe works before any 2.1 code is written

- [x] T001 Verify Phase 1 baseline is green with the sandbox recipe in `~/workspace/project-neo/sandbox/STATUS.md` (run `./sandbox/refresh-truststore.sh`, `./gradlew --stop` if needed, then `./sandbox/run-build.sh :core-engine:assembleDebug :core-data:assembleDebug :core-network:assembleDebug :harness:assemble` **and** `./sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest :harness:test` — assemble-only does not prove the baseline is green; the Phase 1 unit-test suites must pass too)
- [x] T002 Confirm harness ports are free and record the final `tls-both` port (proposed 18445, must not collide with http 18080 / https 18443 / h2 18444) in `specs/004-phase-2-1-segment-planner-parallel-workers/quickstart.md` if it differs from the proposal

**Checkpoint**: Baseline green, sandbox recipe works, ports confirmed — implementation can begin

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Persistence seam, client sizing, and the harness proof instrument — all independent of the planner, all blocking the engine fan-out

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

### Tests for the persistence seam (write FIRST, must FAIL)

- [x] T003 [P] Repository test for `checkpointSegments` batched-sum rule in `core-data/src/test/java/com/dreamsofts/neodm/data/DataTest.kt` — after interleaved per-segment checkpoints, `downloads.downloadedBytes` equals the sum of all segments' `downloadedBytes` (research Decision 7, data-model invariant 4)
- [x] T004 [P] Unit test for `EngineSettings` DataStore toggle in `core-data/src/test/java/com/dreamsofts/neodm/data/DataModuleTest.kt` — default `false` when unset, persists across a settings-instance restart (FR-020)

### Persistence seam implementation

- [x] T005 Implement `EngineSettings` interface (contract `contracts/segment-planner.md`: `manyConnections: Flow<Boolean>`, `setManyConnections(enabled: Boolean)`) backed by Preferences DataStore key `"many_connections"`, file `neodm_settings`, in `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt`
- [x] T006 Provide `EngineSettings` as a Hilt `@Singleton` in `core-data/src/main/java/com/dreamsofts/neodm/data/DataModule.kt` (add `provideEngineSettings()`)
- [x] T007 Add `checkpointSegments(downloadId, checkpoints: Map<Long, Long>, now: Long)` to the `DownloadRepository` interface in `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadRepository.kt` — one batched transaction: every listed segment's `downloadedBytes` plus `downloads.downloadedBytes` (= sum of ALL segments, read inside the same transaction) and `updatedAt`; callers must have fsynced first (FR-021)
- [x] T008 Implement `checkpointSegments` with a single `db.withTransaction { … }` in `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadRepository.kt` (`RoomDownloadRepository`) and make the existing `checkpoint(downloadId, segmentId, downloadedBytes, now)` a thin delegate with a singleton map (STREAM mode = the 1-segment case)

### Client sizing

- [x] T009 [P] Unit test asserting the download client numbers in `core-network/src/test/java/com/dreamsofts/neodm/network/NetworkModuleTest.kt` — `protocols == [HTTP_1_1]`, `dispatcher.maxRequests == 512`, `dispatcher.maxRequestsPerHost == 128`, `connectionPool` max idle connections == 128 (FR-014)
- [x] T010 Size the download client once at the global maximum in `core-network/src/main/java/com/dreamsofts/neodm/network/DownloadHttpClient.kt` — `Dispatcher().apply { maxRequests = 512; maxRequestsPerHost = 128 }`, `ConnectionPool(128, 5, TimeUnit.MINUTES)`; `protocols = [HTTP_1_1]`, `retryOnConnectionFailure = false`, `followRedirects = false`, `readTimeout = 0` unchanged; `DownloadHttpClient.createProbeClient()` in the same file `DownloadHttpClient.kt` untouched (the probe-client factory lives there, not in `OkHttpProbeClient.kt`, which holds only the `OkHttpProbeClient` ProbeClient implementation class) (FR-014, FR-015)

### Harness proof instrument (must be green before engine harness tests run)

- [x] T011 [P] Harness test for `ConnectionLog` in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/` (new test file, e.g. `ConnectionLogTest.kt`) — `add()`/`snapshot()`/`toJson()` round-trip, 100,000-entry cap drops oldest first, entries carry monotonic sequence + remote port + listener label
- [x] T012 Create `ConnectionLog` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ConnectionLog.kt` per `contracts/harness-connection-log.md` (`ConnectionEntry(sequence, acceptedAt, remotePort, listener)`, in-memory `ConcurrentLinkedQueue`, cap 100,000)
- [x] T012a Wire the shared `ConnectionLog` instance: add a `connections: ConnectionLog` field to `ServeContext` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ServeModel.kt` (default `ConnectionLog()`), construct/pass the shared instance in `HarnessServer.start` (`harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessServer.kt`), and add a `connectionsSnapshot()` accessor on `HarnessServer` next to the existing `logSnapshot()` (`HarnessServer.kt:54`) — T013/T014 record into this shared instance via `context.connections` (`H2OnlyServer.start` already receives `context: ServeContext`; `TlsBothServer` reuses the same pattern)
- [x] T013 Record TCP accepts into the shared `ServeContext.connections` instance (T012a) in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/H2OnlyServer.kt` — in `ChannelInitializer.initChannel`, before ALPN, from `ch.remoteAddress() as InetSocketAddress`, listener `"h2"` (so connections that die in the handshake are still counted)
- [x] T014 Create the `tls-both` listener in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/TlsBothServer.kt` — raw-Netty TLS listener reusing the `H2OnlyServer` construction pattern (pinned Netty 4.2.17.Final, same `SslContext` helper), ALPN `[h2, http/1.1]`; `h2` ⇒ existing `Http2FrameCodec` + `H2StreamHandler` pipeline, `http/1.1` ⇒ HTTP/1.1 pipeline serving the same `ScenarioEngine` dispatch; serves the `http2-only` scenario route as `range-ok`; record accepts into the shared `ServeContext.connections` instance (T012a) with listener `"tls-both"`; port from T002
- [x] T015 Add the `tls-both` port field to `HarnessConfig` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessConfig.kt` (distinctness validation must include it alongside http/https/h2) and the base URL in `ServeModel.kt` (`HarnessUrls`, `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ServeModel.kt`); test-side URL derivation (T024a/T036): from `NEODM_HARNESS_BASE_URL` (`http://127.0.0.1:18080`), replace the scheme with `https` and the port with the `tlsBothPort` from T002 → `https://127.0.0.1:18445` — no new env var
- [x] T016 Wire `tls-both` start/stop into `HarnessServer` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessServer.kt` and add `GET /__harness/connections` (JSON array, same style as `GET /__harness/log`) as a route in `ScenarioEngine.dispatch` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioEngine.kt` (where `GET /__harness/log` lives — `HarnessServer` only forwards paths to `ScenarioEngine`, it owns no routes)
- [x] T017 Verify the harness instrument: `./sandbox/run-build.sh :harness:test` green, then start the harness with `--file-size 64MiB` and confirm `GET /__harness/connections` responds (curl `http://127.0.0.1:18080/__harness/connections`)

**Checkpoint**: Foundation ready — `checkpointSegments` + `EngineSettings` + sized HTTP/1.1 client + `ConnectionLog`/`tls-both` harness all green; user story implementation can now begin

---

## Phase 3: User Story 3 - The segment table never overlaps, never gaps (Priority: P1)

**Goal**: Pure-Kotlin `SegmentPlanner` + `ConnectionPolicy` with unit and randomized simulation tests proving the coverage invariant (SC-001) — green before any worker code exists

**Independent Test**: Randomized simulation over file sizes, connection counts, worker speeds, failures, pauses — after every step the segment set is contiguous, non-overlapping, and covers `[0, totalBytes)` exactly once

### Tests for User Story 3 (write FIRST, must FAIL)

- [x] T018 [US3] Planner unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SegmentPlannerTest.kt` — exact split rule: first N−1 segments exactly `floor(totalBytes / N)` bytes, last takes the remainder; `plan` returns `emptyList()` (never a 1-segment table) when `totalBytes < 2 MiB`; effective count `min(requested, floor(totalBytes / 1 MiB))`; **effective connections == 1 ⇒ `plan()` returns `emptyList()` (STREAM), never a 1-segment table** (FR-009); `IllegalArgumentException` for `totalBytes <= 0` or `requestedConnections < 1`; `validate` false for an empty list when `totalBytes >= 2 MiB` and **`validate` true for an empty list when `totalBytes < 2 MiB`** (the STREAM case); **`validate` is scoped to RANGE plans via the `expectedStream` parameter (contract `segment-planner.md`, Repair round 2): `validate(emptyList(), totalBytes >= 2 MiB, expectedStream = true)` is TRUE (effective == 1 STREAM is valid), `validate(emptyList(), totalBytes >= 2 MiB)` / `expectedStream = false` is FALSE (missing table = bug), and `validate(nonEmpty, …, expectedStream = true)` is FALSE**; stored `endByte` convention `endByteExclusive - 1` (data-model.md note, spec FR-003). Sequential with T019 (same file — no [P]).
- [x] T019 [US3] Randomized planner simulation tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SegmentPlannerTest.kt` — sequential with T018 (same file — no [P]) — random file sizes, connection counts, worker speeds, worker failures/restarts, pauses; assert `SegmentPlanner.validate()` after every step, **passing `expectedStream = true` for any simulated scenario whose effective connection count is 1 (requested == 1, or the 1 MiB floor caps it at 1) and `expectedStream = false` otherwise** — a correct STREAM plan must not fail validation; and that no range is ever assigned to two workers at once (SC-001, spec acceptance scenarios 1–2)
- [x] T020 [P] [US3] `ConnectionPolicy` unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ConnectionPolicyTest.kt` — all tiers × toggle on/off × requested (null ⇒ tier default 8 / LOW 4; normal ceiling 32 / LOW 16; advanced ceiling 128 HIGH / 32 MID / 16 LOW; tier cap always wins; result always ≥ 1; **requested == 0 and requested < 0 (e.g. −5) clamp to 1, never throw — FR-019 / contract `segment-planner.md`, Repair round 2**)

### Implementation for User Story 3

- [x] T021 [P] [US3] Implement `SegmentPlanner` (pure Kotlin, no Android/network/UI imports) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/SegmentPlanner.kt` per `contracts/segment-planner.md` — `PlannedSegment(segmentIndex, startByte, endByteExclusive)`, `MIN_SEGMENT_BYTES = 1 MiB`, `MIN_SPLIT_BYTES = 2 MiB`, `plan(totalBytes, requestedConnections)`, `validate(segments, totalBytes, expectedStream: Boolean = false)` (scoped to RANGE plans — Repair round 2) (FR-001–FR-003, FR-008, FR-009)
- [x] T022 [P] [US3] Implement `ConnectionPolicy` (pure Kotlin) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ConnectionPolicy.kt` per `contracts/segment-planner.md` — constants `DEFAULT_CONNECTIONS = 8`, `DEFAULT_CONNECTIONS_LOW = 4`, `NORMAL_MAX_CONNECTIONS = 32`, `NORMAL_MAX_CONNECTIONS_LOW = 16`, `ADVANCED_MAX_CONNECTIONS_HIGH = 128`, `ADVANCED_MAX_CONNECTIONS_MID = 32`, `ADVANCED_MAX_CONNECTIONS_LOW = 16`; `effectiveConnections(requested, manyConnections, tier)` with `DeviceTier` from `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/DeviceProfile.kt`; **requested <= 0 clamps to 1, never throws** (FR-019, Repair round 2) (FR-017–FR-019)
- [x] T023 [US3] Run the planner suites: `./sandbox/run-build.sh :core-engine:testDebugUnitTest` (planner + policy suites only, delta) — SC-001 green

**Checkpoint**: US3 complete — planner + policy proven by unit and simulation tests; the engine fan-out can now consume them

---

## Phase 4: User Story 1 - A file downloads faster through parallel workers (Priority: P1) 🎯 MVP

**Goal**: `EngineImpl` runs N parallel workers per download, each fetching one segment via ranged `GET` into the shared `.part` file, finishing faster than the Phase 1 single-stream baseline with a matching hash (SC-002, SC-004)

**Independent Test**: Against the harness, download the same 64 MiB file at 1 connection (Phase 1 baseline), then at 8, 16 and 32 connections; compare wall-clock time and verify SHA-256 matches at every count

### Tests for User Story 1 (write FIRST, must FAIL)

- [x] T024 [US1] Engine harness test for parallel download + hash at 8/16/32 in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — `range-ok` scenario, 64 MiB file, connections 8 → 16 → 32; SHA-256 matches the source at all three counts; every byte range present exactly once (SC-002, spec acceptance scenarios 1–3). Sequential with T024a/T025/T026/T027a (same file — no [P]).
- [x] T025 [US1] Engine harness test for the 1-vs-8 speedup in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — same 64 MiB file + server, 1-connection baseline then 8 connections; 8-connection wall-clock < 1-connection wall-clock; record the measured ratio, claim no number in advance (SC-004). Sequential with T024/T024a/T026/T027a (same file — no [P]).
- [x] T026 [US1] Engine harness test for single-stream fallbacks in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — no-range server ⇒ STREAM mode, one segment row, hash matches, no parallel workers started (SC-007); < 2 MiB file with range support ⇒ STREAM mode, one segment row, hash matches (**FR-008**, not SC-008 — SC-008 is the evidence rule); unknown/chunked length ⇒ STREAM mode, no segment table built. Sequential with T024/T024a/T025/T027a (same file — no [P]).
- [x] T024a [US1] Engine harness test `real128ConnectionsDownloadMatchesHash` for a real 128-connection download in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — `range-ok` scenario, **≥128 MiB file** (at the 1 MiB floor a 64 MiB file caps real segments at 64, so 128 real workers need ≥128 MiB), 128 connections; SHA-256 matches; **serving path (Repair round 2 — decided: REAL harness, vs `tls-both`, not a FakeHarness): stop the 64 MiB harness, restart it with `--file-size 128MiB` (see `quickstart.md` "128 MiB harness restart for T024a"), run this test with `NEODM_HARNESS_FILE_SIZE=134217728` set alongside `NEODM_HARNESS_BASE_URL` so the test's expected size matches the restarted harness, then restart the harness back at `--file-size 64MiB` for the remaining runs; the `tls-both` URL is derived from `NEODM_HARNESS_BASE_URL` by the T015 rule (scheme `https`, port = `tlsBothPort` from T002)**; record peak worker thread count for T056 **by the T056 mechanism (sample `neodm-worker*` threads every 100 ms during the run, record the max)**. Sequential with T024/T025/T026/T027a (same file — no [P]). (Test method name contains `128` so the quickstart `--tests "*EngineHarnessTest*128*"` filter selects it.)
- [x] T027 [US1] Engine unit test for 128-worker concurrency in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTest.kt` — 128 segment workers actually run concurrently on the dedicated worker dispatcher (research Decision 6: `Dispatchers.IO` 64-thread ceiling would halve it). **Uses fakes, not a real 128-segment file** (on a 64 MiB file the 1 MiB floor caps real segments at 64) — the real 128-connection download is T024a. Also asserts the FR-013 race fix per segment: each segment handle is registered via atomic `putIfAbsent` **before** its worker is launched (handle passed as a parameter), and `remove(key, handle)` never drops a newer handle for the same segment key.
- [x] T027a [US1] Engine harness test for FR-012 (200-restart + 416) in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — (a) a ranged request that receives a 200 response discards that segment's partial bytes and restarts **that segment only** from zero (never splices), the other segments keep their durable bytes, and the final hash matches; (b) a 416 response is handled with a clear reason (re-probe / restart), not a retry loop. Sequential with T024/T025/T026/T024a (same file — no [P]).

### Implementation for User Story 1

- [x] T028 [US1] Add `requestedConnections: Int? = null` to `EnqueueRequest` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadEngine.kt` (contract `contracts/engine-2.1-delta.md` §1; all existing call sites keep working via the default) (depends on T021, T022)
- [x] T029 [US1] Add the dedicated worker dispatcher to the DI graph in `core-engine/src/main/java/com/dreamsofts/neodm/engine/di/EngineModule.kt` — injected `workerDispatcher` (dedicated cached pool, `neodm-worker` threads), NOT `Dispatchers.IO`; inject `EngineSettings` (T006) (depends on T027's design)
- [x] T030 [US1] Generalize `EngineImpl` to a supervisor + per-segment workers in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — one supervisor `Job` per download in the existing `workers` map (register-before-launch preserved); one `SegmentHandle` per segment in a new `ConcurrentHashMap<SegmentKey(downloadId, segmentIndex), SegmentHandle>` (register-before-launch per segment via atomic `putIfAbsent`, handle passed as a parameter, `remove(key, handle)` so a finished worker never drops a newer handle — the Phase 1 race fix, FR-013); the supervisor launches all N segment workers and awaits all of them before failing the download on a terminal failure — no fail-fast cancellation of siblings (FR-024, SC-003a determinism); segment workers run on the injected `workerDispatcher`; one shared `SegmentWriter`/`FileChannel` per download (positional writes are thread-safe); effective count from `ConnectionPolicy.effectiveConnections(requested, manyConnections, tier)` — **the `manyConnections` Flow is read ONCE AT ENQUEUE TIME (take the Flow's current value when the download is enqueued; a later toggle change does not resize a running download) and passed to `effectiveConnections`, with `DeviceProfile.tier` from the injected profile** (this is the T045 wiring, merged here — Repair round 2, no separate T045 task); plan via `SegmentPlanner.plan()` and persist the table in the Room `segments` table (no sidecar file, FR-004); `transferKind = RANGE` for planned downloads, `STREAM` for fallbacks (recorded, not silent); `.part` created and space-reserved via Phase 1 preflight + `StorageManager.allocateBytes` before any worker starts (FR-016); a worker that finishes early idles — NO dynamic re-splitting / work-stealing (FR-006, Phase 2.2)
- [x] T031 [US1] Generalize the Phase 1 `downloadAttempt` to a per-segment attempt in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — each worker fetches exactly one segment via ranged `GET` with `Range: bytes=<start>-<endByteExclusive-1>` where `start = segment.startByte + segment.downloadedBytes` (research Decision 11) (equivalently `<start>-<stored endByte>`: the stored Room `endByte` is inclusive, the planner's `endByteExclusive` is exclusive — do NOT subtract 1 from the stored inclusive value) and `Accept-Encoding: identity` (FR-010); writes only inside its own segment's range at the correct offset (FR-011); sends `If-Range` with the stored strong ETag (or Last-Modified fallback); a 200 response to a ranged request discards the partial segment and restarts that segment from zero (never splice); a 416 is handled with a clear reason (re-probe / restart), not a retry loop (FR-012)
- [x] T032 [US1] Apply per-segment fsync-before-commit + throttled batched checkpoints in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — segment bytes → `FileChannel.force(false)` → only then commit via `checkpointSegments` (T007/T008); checkpoint on segment completion plus throttled periodic flush (LOW 3 s / MID 2 s / HIGH 1 s from `DeviceProfile.checkpointIntervalMs` in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/DeviceProfile.kt`, plus once 4 MiB downloaded since the last checkpoint, whichever comes first) in one batched transaction — NOT on every buffer write; live progress kept in memory (FR-021, FR-022)
- [x] T032a [US1] Conflate progress events to checkpoint cadence in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — `DownloadEvent.Progress` is emitted at most at the checkpoint cadence (LOW 3 s / MID 2 s / HIGH 1 s, FR-022), never per buffer write; add a unit test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTest.kt` asserting no progress event is emitted between checkpoints during a fast in-memory transfer (plan.md Performance Goals — previously a plan-only item with no task).
- [x] T033 [US1] Extend the debug trigger with a connection-count field + many-connections toggle in `app/src/main/java/com/dreamsofts/neodm/debug/DebugDownloadScreen.kt` — drives `EnqueueRequest.requestedConnections` and `EngineSettings.setManyConnections` (debug/test trigger only; NO user-facing Settings UI, FR-020/FR-030); reuse existing `NeoDMTheme` + `design-tokens.md`, no reskin
- [x] T034 [US1] Run the US1 gate: `./sandbox/run-build.sh :core-engine:assembleDebug :core-data:assembleDebug :core-network:assembleDebug :app:assembleDebug` then `:core-engine:testDebugUnitTest` (engine suites, delta) and the harness runs for SC-002/SC-004/SC-007/FR-008 per `quickstart.md` (64 MiB file) — all green, hashes match, measured 8-vs-1 speedup recorded. **T024a is NOT part of this 64 MiB gate run: it runs separately on its own 128 MiB harness restart per its task (Repair round 2).**

**Checkpoint**: US1 complete — MVP: parallel downloads work end-to-end with matching hashes and a measured speedup; fallbacks stay single-stream

---

## Phase 5: User Story 2 - N connections means N real worker TCP connections (+ 1 probe) (Priority: P1)

**Goal**: Prove from server logs that an N-connection download opens N distinct worker TCP connections (+ 1 probe connection) — the HTTP/1.1-only client never multiplexes onto one connection (SC-003, two-part proof per research Decision 8)

**Independent Test**: Download at N connections against the harness HTTP/2-only server and the `tls-both` listener; count distinct TCP connections in the server `ConnectionLog` (distinct remote ports); the count must equal N+1 (N worker connections + 1 probe connection, race-free rule)

### Tests for User Story 2 (write FIRST, must FAIL)

- [x] T035 [US2] Engine harness test SC-003a (h2-only negative control) in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — downloads at 8 and 16 vs `https://127.0.0.1:18444` (`http2-only`); **the 8- and 16-connection downloads run as SEPARATE test methods (one download per method; fresh `EngineTestKit` per method via the existing `@Before`, so the probe client and the download client both start with empty connection pools — a shared kit would reuse the first download's pooled probe connection (HTTP/2, default OkHttp `ConnectionPool`, 5-minute keep-alive) and pooled worker connections, so the second download would open fewer new TCP connections and the N+1 count would fail)**; expected: handshake fails per worker, `GET /__harness/connections` shows exactly **N+1 distinct remote ports on listener `h2` after the `ConnectionLog` sequence number recorded BEFORE ENQUEUE — count after the download reaches FAILED: the +1 is the probe, proven by the `RequestLog` cross-check (exactly one request with `Range: bytes=0-0`, `OkHttpProbeClient.RANGE_HEADER`; workers make zero requests on h2-only)**. Race-free by construction: no timing-based snapshot — a post-probe snapshot cannot work because `EngineImpl.emit` is a buffered `SharedFlow` emit (`EngineImpl.kt:135`) that returns immediately and `startWorker` (`:220`) launches workers before any test observer reacts (see `contracts/harness-connection-log.md` Counting rule). Relies on the supervisor awaiting all N workers before `failRow` (FR-024/T030) — no fail-fast sibling cancellation — so all N handshake attempts happen. Sequential with T036 (same file — no [P]).
- [x] T036 [US2] Engine harness test SC-003b (tls-both positive proof) in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` — downloads at 8 and 16 vs `tls-both` (URL derived from `NEODM_HARNESS_BASE_URL` by the T015 rule: scheme `https`, port = `tlsBothPort` from T002); **the 8- and 16-connection downloads run as SEPARATE test methods (same fresh-kit rule as T035 — a shared kit would reuse pooled probe and worker connections, so the second download would open fewer new TCP connections and the N+1 count would fail)**; expected: every worker negotiates `http/1.1` (assert client-side via `Response.protocol()`), `GET /__harness/connections` shows exactly **N+1 distinct remote ports on listener `tls-both` after the `ConnectionLog` sequence number recorded BEFORE ENQUEUE — count after the download reaches COMPLETED: the +1 is the probe, proven by the `RequestLog` cross-check (exactly one request with `Range: bytes=0-0`; worker ranges are never `0-0`, segments are ≥ 1 MiB)**. Same race-free counting rule as T035. SHA-256 hash matches. Sequential with T035 (same file — no [P]).

### Implementation for User Story 2

- [x] T037 [US2] Run the SC-003 gate per `quickstart.md` — SC-003a and SC-003b harness runs green; record the distinct-connection counts from the server logs as evidence in the proof report (depends on T010, T013–T017, T030–T032; no new production code expected — if the count does not equal N+1, Phase 2.1 does NOT pass and the failure is reported, not worked around)

**Checkpoint**: US2 complete — N TCP connections proven from server logs at 8 and 16; the HTTP/1.1-only client is verified, not assumed

---

## Phase 6: User Story 4 - Pause, resume and crash recovery work per segment (Priority: P2)

**Goal**: Pause/resume/kill/reboot lose no durable work per segment; each segment resumes from its own durable offset (SC-005, SC-006 local rows)

**Independent Test**: Pause → resume a parallel download (no byte range fetched twice, from the harness request log); kill the app mid-download and reopen (zero bytes re-downloaded); per-segment durable offsets in the stored record

### Tests for User Story 4 (write FIRST, must FAIL)

- [x] T038 [US4] Engine harness test for pause → resume in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeHarnessTest.kt` — pause a parallel download mid-flight, resume; no byte range fetched twice (harness request log `range` values); final hash matches (SC-005). Sequential with T039/T040a (same file — no [P]).
- [x] T039 [US4] Engine-restart-against-persisted-state test (the local form of the process-kill row) in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeHarnessTest.kt` — **mechanism:** stop the `EngineImpl` instance mid-download (no process is killed — a JVM unit test cannot kill "the app process" and reopen it), create a fresh `EngineImpl` against the **same Room DB and the same `.part` file**, let `Recovery` reconcile; zero bytes re-downloaded; hash matches (SC-006, process-kill row, local form). The true OS process-kill run on a phone stays an open on-device row in the proof report, never reported as passed. Sequential with T038/T040a (same file — no [P]).
- [x] T040 [US4] Engine unit test for the per-segment trust rule in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeTest.kt` — `trustedBytes = min(segment.downloadedBytes, max(0, file.length() - segment.startByte))` clamped to segment length; missing `.part` ⇒ 0 for every segment; `.part` shorter than a durable offset ⇒ segment restarts from its verified offset. Different file from T038/T039 — may run in parallel with them.
- [x] T040a [US4] Engine harness test for the FR-026 validator-mismatch restart in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeHarnessTest.kt` — pause a parallel download, change the server file (new ETag/Last-Modified), resume; the re-probe finds the validator mismatch and the **whole download restarts from zero** with a clear "file changed" reason (never splice, no segment keeps durable bytes from the old file); final hash matches the new file. Sequential with T038/T039 (same file — no [P]).

### Implementation for User Story 4

- [x] T041 [US4] Generalize `Recovery` to per-segment recovery in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Recovery.kt` — on app start read RUNNING/PAUSED records from Room, check `.part` size and validators per segment, resume each segment from its durable offset via the trust rule (T040); clamp iterates all segments and recomputes the download total as their sum; RUNNING → PAUSED and VERIFYING/PUBLISHING publish-recovery rules unchanged (FR-023, contract `engine-2.1-delta.md` §6)
- [x] T042 [US4] Wire per-segment pause/resume in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — pause saves every segment's durable offset (checkpoint first); resume re-probes and compares validators, on mismatch restarts the whole download from zero with a clear "file changed" reason (never splice); resuming one segment never re-downloads another segment's durable bytes (FR-026)
- [x] T043 [US4] Run the US4 gate: `./sandbox/run-build.sh :core-engine:testDebugUnitTest` (resume suites, delta) + SC-005/SC-006 harness runs per `quickstart.md` (T039 is the engine-restart local form of the process-kill row) — green; record the SC-006 reboot row **and the true OS process-kill row** as **open, needs a phone** in the proof report (never passed without a phone)

**Checkpoint**: US4 complete — per-segment pause/resume/crash recovery proven locally; reboot row recorded open

---

## Phase 7: User Story 5 - Connection counts follow the device and the advanced toggle (Priority: P2)

**Goal**: Effective connection count defaults to 8 (LOW 4), caps at 32 normally (LOW 16) and 128 only with the toggle on HIGH — tier cap always wins, toggle persists (FR-017–FR-020)

**Independent Test**: Read the effective connection count for a download on each device tier with the toggle off and on; assert it never exceeds the tier cap and the normal/advanced ceilings; start a download on a LOW-tier device and assert at most the LOW-tier default workers run

### Tests for User Story 5 (write FIRST, must FAIL)

- [x] T044 [US5] Toggle-persistence verification (manual verification checklist — **not** work in a production source file): per `quickstart.md`, set the toggle in the debug trigger, restart the app, read it back; value persists (DataStore file, not memory). Record the result in the proof report (`proof.md`); no code change in `DebugDownloadScreen.kt` is implied by this task.
- [x] T044a [US5] Engine test that the effective-count policy is actually applied at enqueue (Repair round 2 — the T020 pure-policy test alone does not prove the engine uses it): engine unit test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTest.kt` with an injected `DeviceProfile` — enqueue with `requestedConnections = 64` on a MID-tier profile (toggle on) and assert the download plans **at most 32 segments / 32 workers**; enqueue on a LOW-tier profile with default settings and assert **at most 4 workers** run (LOW default); assert the segment count in the persisted Room `segments` table matches the capped effective count in both cases. Different file from T044 (manual checklist) — may run in parallel with it.

### Implementation for User Story 5

**T045 — merged into T030 (Repair round 2):** the tier + toggle wiring into the engine's effective-count path is T030's work, not a second task — T030 now states the enqueue-time read of `EngineSettings.manyConnections` explicitly. There is no separate T045 implementation task; the LOW-tier cap check on a LOW-tier device stays **open, needs a phone** in the proof report if no LOW device is available.

- [x] T046 [US5] Run the US5 gate: `:core-engine:testDebugUnitTest` (`ConnectionPolicyTest` + the T044a engine enqueue-capping test, delta) green + T044 persistence verification recorded in the proof report

**Checkpoint**: US5 complete — connection counts follow tier + toggle, toggle persists

---

## Phase 8: User Story 6 - A stalled or failed worker does not stall the download (Priority: P2)

**Goal**: A stalled or failed worker has its unfinished segment re-queued from its durable offset under the Phase 1 error taxonomy and retry policy, while healthy workers keep running (FR-024, FR-025)

**Independent Test**: Stall one worker's connection (>20 s, no bytes) while others proceed — the stalled segment is re-queued from its offset and the download completes with a matching hash; drop one worker's connection with a retryable error — it retries with backoff while the other workers continue

### Tests for User Story 6 (write FIRST, must FAIL)

- [x] T047 [US6] Engine harness test for a stalled worker in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineFaultTest.kt` — stall one worker's connection (no bytes for >20 s, injectable watchdog threshold as in Phase 1) while others proceed; the stalled segment is re-queued from its durable offset, other workers keep running, final hash matches; the stall re-queue counts as one retry attempt for that segment's episode. Sequential with T048/T049 (same file — no [P]).
- [x] T048 [US6] Engine harness test for a retryable worker failure in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineFaultTest.kt` — drop one worker's connection (timeout/reset/429/5xx except 507); the segment retries with the Phase 1 backoff (2 s doubling, 60 s cap, ±25% jitter, max 5 attempts per episode, `Retry-After` honoured on 429/503 capped at 300 s) without restarting the whole download; final hash matches. Sequential with T047/T049 (same file — no [P]).
- [x] T049 [US6] Engine harness test for a never-retry worker failure in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineFaultTest.kt` — worker fails with 400/401/403/404/405/410/413/415/422/451/507; the download fails at once with a clear reason and no retry; document the known limitation that connection-limit evidence (new-connection 403/429/RST while existing connections run) follows this never-retry path in 2.1 — per-host learned limits are Phase 2.6 (FR-024). Sequential with T047/T048 (same file — no [P]).

### Implementation for User Story 6

- [x] T050 [US6] Apply the per-segment StallWatchdog in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — one `StallWatchdog` per segment worker (20 s default, injectable threshold as in Phase 1, see `core-engine/src/main/java/com/dreamsofts/neodm/engine/StallWatchdog.kt`); on stall, drop that worker's connection and re-queue its unfinished segment from its durable offset while healthy workers keep running (FR-025)
- [x] T051 [US6] Apply the Phase 1 error taxonomy + retry policy per segment in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` — reuse `ErrorClassifier` (`core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt`) per segment with the per-segment in-memory attempts counter on `SegmentHandle`; retryable failures retry per segment, never-retry failures fail the download at once **in the sense of no retry episode — the supervisor still awaits all sibling workers' current attempts before `failRow` (FR-024/T030), it does not cancel them mid-attempt**; connection-limit evidence is NOT classified or acted on here (Phase 2.6) (FR-024)
- [x] T052 [US6] Run the US6 gate: `./sandbox/run-build.sh :core-engine:testDebugUnitTest` (fault suites, delta) + the stall/retry harness runs per `quickstart.md` — green, hashes match

**Checkpoint**: US6 complete — per-worker stall/retry proven; healthy workers unaffected by one dead connection

---

## Phase 9: Polish & Cross-Cutting Concerns

**Purpose**: Full verification gate, proof report, and quality gates — no new behavior

- [x] T058 [US2] Update the Phase 1 absence test for the vocabulary 2.1 legitimizes in `app/src/test/java/com/dreamsofts/neodm/ArchitectureTest.kt` (`noForbiddenPhase1Code`): remove `"MultiConnection"` and `"ParallelWorker"` from `forbiddenNameParts` (2.1 builds parallel workers by design, FR-010) and update the KDoc to list only still-forbidden later-phase vocabulary — keep `WorkStealing` (Phase 2.2), `Bbr`/`Nia`/`Predictive`/`ContentAware`/`Thermal`/`BatteryShaping` (Phase 6), `Mcp`/`Torrent`/`Browser`/`Extractor`/`Automation` (later phases). Must complete before the T053 gate runs (the gate runs `:app:testDebugUnitTest`, which includes this test).
- [x] T053 Run the full build + lint gate: `./sandbox/run-build.sh :core-data:assembleDebug :core-network:assembleDebug :core-engine:assembleDebug :core-runtime:assembleDebug :app:assembleDebug :harness:assemble` then `./sandbox/run-build.sh :app:lintDebug` (0 errors; warnings recorded, not hidden) and `./sandbox/run-build.sh :app:testDebugUnitTest` (architecture boundary test: engine never imports UI, core never imports features)
- [x] T054 Run the full `quickstart.md` validation matrix (SC-001–SC-008) — unit/simulation suites, harness runs at 8/16/32, SC-003a/b connection counts from server logs, SC-004 measured speedup ratio, SC-005 pause/resume, SC-006 process-kill (engine-restart local form; true process kill open), SC-007/FR-008 fallbacks, tier-cap + toggle-persistence checks, **and the T024a 128-connection run on its own 128 MiB harness restart (not on the 64 MiB harness)**
- [x] T055 [P] Hallmark pre-delivery inspection gate on the extended debug trigger in `app/src/main/java/com/dreamsofts/neodm/debug/DebugDownloadScreen.kt` — run the Hallmark sloplint + Floor checklist; fix or waive with a recorded reason (debug screen only; no user-facing UI ships in this phase)
- [x] T056 [P] Record the 128-connection run's peak worker thread count in the proof report — scoped to the **T024a real 128-connection harness run** (≥128 MiB file), not to the T027 unit test with fakes (research open item 3; 512-thread worst case — 4 HIGH files × 128 — is bounded by construction and retune belongs to Phase 2.13, not 2.1). **Measurement method (Repair round 2):** during the T024a run, sample every 100 ms the number of live JVM threads whose name starts with `neodm-worker` (the worker dispatcher's thread factory, T029) and record the maximum sampled count as the peak worker thread count; also record the JVM `ThreadMXBean.getPeakThreadCount()` for the run as a secondary figure. The sampled `neodm-worker` peak is the reported number — a plain JVM peak would count unrelated threads.
- [x] T057 Write the proof report at `specs/004-phase-2-1-segment-planner-parallel-workers/proof.md` — every "done" statement cites a unit/simulation test, a harness run (with server logs where connection counts are claimed), or an explicitly-open on-device check (SC-006 reboot row, LOW-tier cap check, 1 GiB benchmark only if the engine hot path changed); the SC-003 two-part proof (research Decision 8, now written into spec.md SC-003/US2 by Repair round 1) is stated as a finding; no Phase 2.1 verification depends on an unproven claim (SC-008)

**Checkpoint**: Phase 2.1 gate green — proof report written, all SC-001–SC-008 either proven or explicitly open

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies — can start immediately
- **Foundational (Phase 2)**: Depends on Setup completion — BLOCKS all user stories
- **User Stories (Phases 3–8)**: All depend on Foundational (Phase 2) completion
  - Within P1, dependency order is US3 → US1 → US2 (US1 consumes the planner; US2 consumes the fan-out + harness instrument)
  - US4, US5, US6 depend on the US1 fan-out (Phase 4) and can then proceed in parallel (if staffed) or sequentially in priority order
- **Polish (Phase 9)**: Depends on all user stories being complete

### User Story Dependencies

- **User Story 3 (P1)**: Can start after Foundational (Phase 2) — no dependencies on other stories; blocks US1
- **User Story 1 (P1)**: Depends on US3 (planner + policy) and Foundational — the MVP
- **User Story 2 (P1)**: Depends on US1 (fan-out) + Foundational (harness instrument, client sizing)
- **User Story 4 (P2)**: Depends on US1 (fan-out) — recovery generalizes per segment
- **User Story 5 (P2)**: Depends on US1 (debug trigger + effective-count path) — policy itself proven in US3
- **User Story 6 (P2)**: Depends on US1 (fan-out) — watchdog/retry applied per segment

### Within Each User Story

- Tests (if included) MUST be written and FAIL before implementation
- Models before services
- Services before endpoints
- Core implementation before integration
- Story complete before moving to next priority

### Parallel Opportunities

- All Setup tasks marked [P] can run in parallel
- Foundational test tasks T003/T004/T009/T011 (different files) can run in parallel
- Foundational implementation tasks T005/T006 (different files, T006 depends on T005's interface — run T005 first), T010, T012–T016 (harness files, T012 before T013/T014, T015 before T016) — parallelize within those constraints
- US3 test tasks T018/T019 (same file `SegmentPlannerTest.kt` — sequential) vs T020 (different file — parallel); T021/T022 (different files) can run in parallel
- US1 test tasks T024/T024a/T025/T026/T027a (same file `EngineHarnessTest.kt` — sequential within that file); T027/T032a tests are in a different file (`EngineTest.kt`) and can run in parallel with them
- US4 test tasks T038/T039/T040a (same file `ResumeHarnessTest.kt` — sequential) vs T040 (different file — parallel)
- US6 test tasks T047/T048/T049 (same file `EngineFaultTest.kt` — sequential)
- Once the US1 fan-out is done, US4/US5/US6 can be worked on in parallel by different team members
- Polish tasks T055/T056 can run in parallel with T053/T054

---

## Parallel Example: User Story 3

```bash
# Launch the User Story 3 tests together (T018/T019 share one file, so they run
# sequentially; T020 is a different file and runs in parallel with them):
Task: "Planner unit tests, then randomized planner simulation tests, in core-engine/src/test/java/com/dreamsofts/neodm/engine/SegmentPlannerTest.kt"
Task: "ConnectionPolicy unit tests in core-engine/src/test/java/com/dreamsofts/neodm/engine/ConnectionPolicyTest.kt"

# Launch both pure-logic implementations together:
Task: "Implement SegmentPlanner in core-engine/src/main/java/com/dreamsofts/neodm/engine/SegmentPlanner.kt"
Task: "Implement ConnectionPolicy in core-engine/src/main/java/com/dreamsofts/neodm/engine/ConnectionPolicy.kt"
```

## Parallel Example: User Story 1

```bash
# Launch the independent test tasks together (T027 is a different file from the
# EngineHarnessTest.kt tasks T024/T024a/T025/T026/T027a, which run sequentially):
Task: "Engine harness tests for parallel download + hash at 8/16/32 in core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt"
Task: "Engine unit test for 128-worker concurrency in core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineTest.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1: Setup
2. Complete Phase 2: Foundational (CRITICAL — blocks all stories)
3. Complete Phase 3: User Story 3 (planner — US1's dependency)
4. Complete Phase 4: User Story 1
5. **STOP and VALIDATE**: Test User Story 1 independently (SC-002/SC-004/SC-007/FR-008)
6. Deploy/demo if ready

### Incremental Delivery

1. Complete Setup + Foundational → Foundation ready
2. Add User Story 3 → Test independently (SC-001)
3. Add User Story 1 → Test independently → MVP: parallel downloads with matching hashes + measured speedup
4. Add User Story 2 → Test independently (SC-003a/b from server logs)
5. Add User Story 4 → Test independently (SC-005/SC-006 local rows)
6. Add User Story 5 → Test independently (tier caps + toggle persistence)
7. Add User Story 6 → Test independently (per-worker stall/retry)
8. Each story adds value without breaking previous stories

### Parallel Team Strategy

With multiple developers:

1. Team completes Setup + Foundational together
2. Once Foundational is done:
   - Developer A: User Story 3 → User Story 1 → User Story 2
   - Developer B: User Story 4
   - Developer C: User Story 5 + User Story 6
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
- **Split implement per user story** (Phase 1 lesson): ~57 tasks + slow Gradle builds do not fit one agent call — implement one story phase per call
- **No GitHub push, no CI** in this phase (owner local-first rule); all verification is local via the sandbox recipe
- **On-device rows stay open**: SC-006 reboot, LOW-tier cap check — recorded as open in `proof.md`, never reported as passed
- **Known limitation (FR-024)**: connection-limit evidence (new-connection 403/429/RST while existing connections run) follows the never-retry path in 2.1; per-host learned limits are Phase 2.6 — documented, not a 2.1 pass criterion
- **Spec deviation — closed by Repair round 1 (2026-11-26)**: SC-003 is proven in two parts (SC-003a h2-only negative control + SC-003b tls-both positive proof) because the HTTP/1.1-only client cannot complete a download against the h2-only server by design; the two-part form is now written into spec.md (SC-003 + User Story 2), so it is the spec, not a deviation
