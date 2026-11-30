# Tasks: Phase 2.5–2.13 Combined — Full Engine

**Input**: Design documents from `/specs/008-phase-2-5-to-2-13-combined/` (spec.md, plan.md, research.md, data-model.md, contracts/phase-2-5-to-2-13.md, quickstart.md)

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Tests are included — the spec's success criteria (SC-5.1–SC-13.4) explicitly require harness proof in the combined gate, and quickstart.md §2 names the suites. Tests are written first per user story and must FAIL before implementation where they cover new behaviour — **but they are NOT executed during this build**: each test task is compile-checked only (`compileDebugUnitTestKotlin`), and execution waits for the combined Phase 2 verification pass (one gate + one proof for 2.4–2.13, owner workflow decision 2026-11-27). A test task is done when the test code compiles and would fail against the unimplemented code by inspection (assertions reference behaviour that does not exist yet).

**Organization**: Tasks are grouped by micro-phase, then by user story, to enable independent implementation and testing of each story.

**Execution order rule (binding)**: Within each user story, tasks execute in **section order, not ID order** — the "Tests for User Story N" subsection is written first (tests MUST FAIL before implementation, compile-checked only), then the "Implementation for User Story N" subsection. Task IDs are stable labels for traceability only; a higher ID never means "do this later" when the task sits in an earlier section. Micro-phase order (2.5 → 2.6 → 2.7 → 2.9 → 2.10 → 2.11 → 2.8 → 2.12 → 2.13) still governs across micro-phases, per Dependencies & Execution Order below — note 2.8 runs after 2.11 (its background chunks consume the network policy) and 2.12 runs after 2.8/2.11 (its ladder and Doctor consume the ladder and the wait states).

**Project rules (non-negotiable)**: Android only (Kotlin + Jetpack Compose, Material 3, official Compose Navigation first). Research first, never guess — source every external fact. Library-first UI: one new screen in this spec (2.12 diagnostics) and nothing else. Test only what changed or is new (delta testing) — in this build that means compile checks only; the suites run once, in the combined gate. Report honestly what was verified and what was not. **Local verification only**: every JVM needs `-Djava.net.preferIPv4Stack=true` (JAVA_TOOL_OPTIONS carries it); refresh the truststore before every build (`~/workspace/project-neo/sandbox/refresh-truststore.sh`); stop the host Gradle daemon first (`./gradlew --stop`) if the daemon lock blocks; run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]`. **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first. The perf CI job (2.13) is defined as a file only.

**Carried-forward numbers (do not re-decide)**: retryable = timeouts, resets, 408, 429, 5xx except 507; never-retry = 400/401/403/404/405/410/413/415/422/451/507 (403 re-read through the 2.4 evidence rule); `Retry-After` honoured on 429 and 503, capped at 300 s; exponential backoff 2 s doubling, capped at 60 s, ±25% jitter on backoff only (never shortens a `Retry-After` wait); at most 5 attempts per episode; stall threshold 20 s; queue-level re-try `nextRetryAt` ≥ 30 s; at most 3 queue-level re-tries. **2.5–2.13 adopted numbers (do not re-decide)**: bucket capacity = max(rate, 32 KiB); minimum cap 1 KiB/s (below clamps, 0/null = unlimited); throttle wait slices ≤ 100 ms; presence = screen ON + app foreground; full-speed-when-away default OFF; learned-limit steps −1/+1 (floor 1, ceiling = tier max or 128 with many-connections); EWMA newest-sample weight 25%; disk-full auto-resume margin = max(64 MiB, 10% of remaining); breaker ≥3 failures/10 min, 10-minute cooldown; Safe Mode ≥3 crashes/10 min, exit after 10 clean minutes or user action; journal snapshot throttle 5 minutes; heal_log cap 500 rows.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[P] per shared file**: At most one task appending to a given file keeps `[P]`; the other tasks appending to that same file run sequentially after it (they would otherwise merge-conflict). Shared files in this spec: `EngineImpl.kt` (2.5/2.6/2.7/2.11/2.12/2.13 wiring), `DownloadEntity.kt` + `Migrations.kt` (one migration — sequential by design), `EngineSettings.kt` (2.5/2.10/2.11 keys), `SpeedLimiterHarnessTest.kt` (2.5 stories), `ChaosTest.kt` (2.12 stories).
- **[Story]**: Which user story this task belongs to (e.g., US-5.1, US-12.3)
- Include exact file paths in descriptions

## Path Conventions

- Engine: `core-engine/src/main/java/com/dreamsofts/neodm/engine/`
- Network: `core-network/src/main/java/com/dreamsofts/neodm/network/`
- Runtime: `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/`
- Data: `core-data/src/main/java/com/dreamsofts/neodm/data/`
- Harness: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/`
- App: `app/src/main/java/com/dreamsofts/neodm/`
- Benchmark: `macrobenchmark/src/main/java/com/dreamsofts/neodm/benchmark/`
- Tests: `core-engine/src/test/java/com/dreamsofts/neodm/engine/`, `core-data/src/test/java/com/dreamsofts/neodm/data/`, `core-network/src/test/java/com/dreamsofts/neodm/network/`, `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the baseline is green and the harness hooks this combined spec needs exist before any code changes.

- [x] T001 Verify baseline green via the sandbox recipe (`~/workspace/project-neo/sandbox/refresh-truststore.sh`, then `~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin assembleDebug`) and record the baseline result in `specs/008-phase-2-5-to-2-13-combined/logs/baseline.md` (create `logs/`; compile checks only — no suite execution, per the workflow rule)
- [x] T002 [P] Confirm which harness scenarios already exist (`rate-limited-429`, `unavailable-503`, `dropped-connection`, `reset-connection`, `connection-limit`, `signed-url-expiry`, `slow-range`, `forbidden-first-request`, `forbidden-all-connections`) and list the missing hooks this spec needs (`corrupted-byte`, FTP/FTPS server, local proxy front, captive-portal) that the 2.7/2.9/2.10/2.11 tasks must add

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Pure, engine-unwired pieces every micro-phase depends on — token bucket, host history, credential reference, presence. No engine wiring here.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete.

- [x] T003 Implement `TokenBucket` (capacity = max(rate, 32 KiB), `Double` fractional balance, `System.nanoTime` refill, FIFO wait queue, live rate swap keeping existing tokens) in `core-network/src/main/java/com/dreamsofts/neodm/network/TokenBucket.kt` per `contracts/phase-2-5-to-2-13.md` §1.4–§1.6
- [x] T004 [P] Add unit tests in `core-network/src/test/java/com/dreamsofts/neodm/network/TokenBucketTest.kt` covering refill math (rate × elapsed), capacity rule (max(rate, 32 KiB)), FIFO ordering (a later waiter never overtakes an earlier one), and live rate change (tokens kept, capacity recomputed)
- [x] T005 Implement `ThrottledSource` (`ForwardingSource`, post-acquire wait for bytes actually read, ≤100 ms slices, pause/cancel check each slice, `throttleWaitAtMs` update each slice) in `core-network/src/main/java/com/dreamsofts/neodm/network/ThrottledSource.kt` per contracts §1.3/§1.5/§1.7
- [x] T006 [P] Add unit tests in `core-network/src/test/java/com/dreamsofts/neodm/network/ThrottledSourceTest.kt` covering post-acquire accounting (short read charges only delivered bytes), slice/cancel behaviour (a cancelled wait returns within ~100 ms), and the heartbeat (every slice advances the shared timestamp)
- [x] T007 Implement `SpeedLimiter` (global bucket + per-download bucket registry keyed by download id, pruned when a download leaves RUNNING; presence read per acquire) in `core-network/src/main/java/com/dreamsofts/neodm/network/SpeedLimiter.kt` per `data-model.md` §2.2
- [x] T008 [P] Add the `host_history` Room entity + DAO in `core-data/src/main/java/com/dreamsofts/neodm/data/HostHistoryEntity.kt` per `data-model.md` §1.2 (host PK lower-cased, learnedConnectionLimit, avgThroughput, lastOutcome, updatedAt) — table creation lands in T013's migration; this task is the entity/DAO only
- [x] T009 [P] Add `CredentialRef` value type + `CredentialStore` interface + the in-memory test provider in `core-data/src/main/java/com/dreamsofts/neodm/data/CredentialRef.kt` per `data-model.md` §2.8 (opaque alias only; `resolve` never logs the value; production store is Phase 3.6)
- [x] T010 [P] Add the `PresenceProvider` interface in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/PresenceProvider.kt` per `data-model.md` §2.7 (`isPresent: StateFlow<Boolean>`; default present when no provider is registered)
- [x] T011 [P] Implement `HostHistory` read/write + EWMA throughput (newest sample 25%, unthrottled segments only) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/HostHistory.kt` per contracts §2.2/§2.4 (evidence −1 floor 1; completion +1 ceiling tier max / 128 with many-connections)
- [x] T012 [P] Verify the Okio `ForwardingSource` API on the classpath (Okio 3.17.0, OkHttp BOM 5.4.0) and the Apache Commons Net 3.12.x + WorkManager coordinates from Maven Central, and record the pinned versions + license check results in `specs/008-phase-2-5-to-2-13-combined/logs/dependency-check.md` (Commons Net Apache-2.0, `androidx.work:work-runtime-ktx` Apache-2.0; if a coordinate differs from research.md, record the actual version — do not silently substitute)

**Checkpoint**: Foundation ready — pure pieces compile (compile check only) and their unit-test code is written; user story implementation can now begin.

---

## Phase 3: Persisted State (One Migration)

**Purpose**: The single v2 → v3 migration carrying all nine micro-phases' row changes, plus the settings keys. Sequential by design — one migration, one author.

- [x] T013 Add the seven `downloads` columns (NOTE: `heal_log` already exists since schema v1 — NOT re-created; data-model §1.3's "new table" premise is wrong. Entity unchanged, migration does not touch it.) (`speedLimitBytesPerSec`, `proxyHost`, `proxyPort`, `proxyCredentialRef`, `ftpCredentialRef`, `wifiOnly` DEFAULT 0, `allowMetered` nullable — NULL = inherit the global rule, no default), the `host_history` + `heal_log` tables, `Transport.FTP`/`Transport.FTPS` enum values, `NeoDMDatabase` v2 → v3, `MIGRATION_2_3`, registration in `DataModule`, and the regenerated schema JSON (v3 — plus the missing v2 JSON) in `core-data/src/main/java/com/dreamsofts/neodm/data/` per `data-model.md` §1 (no destructive fallback; `proxyHost`/`proxyPort` are both NULL or both set, enforced at write time)
- [x] T014 Add the migration test in `core-data/src/test/java/com/dreamsofts/neodm/data/MigrationTest.kt` asserting existing v2 rows open as v3 with the new columns at their defaults, `host_history` + `heal_log` exist empty, and no row is lost (written now; executed in the combined gate — compile-check only)
- [x] T015 Add the `EngineSettings` keys in `core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt` per `data-model.md` §1.5 (`global_speed_limit_bps`, `full_speed_when_away` default false, `proxy_host`/`proxy_port`/`proxy_credential_ref`, `wifi_only_global` default false, `allow_metered_global` default true) with the DataStore implementation (values < 1024 clamp to 1024; 0 stored as null for the cap)

**Checkpoint**: Schema v3 compiles; the migration test code is written; micro-phase wiring can now begin.

---

## Phase 4: Micro-phase 2.5 — Speed limiter

**Goal**: Per-download + global token-bucket caps enforced at the two read sites, live cap changes, full-speed-when-away behind a default-OFF toggle, and a throttled download that never looks stalled.

**Independent Test**: Against the harness (fast server, 64 MiB file): per-download cap within ±10%; global cap shared by two downloads (sum within ±10%, neither starves); mid-download cap change takes effect from the next read; minimum cap (1 KiB/s) completes with zero stall events; presence flip (present → capped, away → full speed, present again → capped). All executed in the combined gate.

### Tests for User Story 5.1 — One download obeys its own cap

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

- [x] T016 [P] [US-5.1] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` for a per-download cap (two caps, 64 MiB file each): measured effective rate within ±10% of the cap, final hash matches; and the unlimited path (no caps set) runs at full speed within noise of the unthrottled baseline (timing measured from wall time over the transfer, never from progress events)
- [x] T017 [US-5.1] Add a harness test in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` for re-split under a cap (2.2 interaction): thief + victim share the one per-download bucket, measured rate stays within ±10% of the cap, hash matches

### Implementation for User Story 5.1

- [x] T018 [US-5.1] Wrap the response `Source` in a `ThrottledSource` at both read sites in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (ranged loop `:1652`, single-stream loop `:2592`; per-download bucket from `SpeedLimiter`, global bucket shared) per contracts §1.2 — the probe path is not wrapped
- [x] T019 [US-5.1] Wire the per-download bucket lifecycle in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: bucket created on first throttled read, pruned when the download leaves RUNNING (terminal, pause, cancel) so no bucket leaks past its download

### Tests for User Story 5.2 — The global cap binds all downloads together

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T020 [P] [US-5.2] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` for the global cap: two concurrent downloads under one global cap — combined rate within ±10% of the cap, both complete with matching hashes, neither starves; and the min rule — a per-download cap below the global cap binds (effective rate = the smaller)

### Implementation for User Story 5.2

- [x] T021 [US-5.2] Wire the global bucket into the read path in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: every throttled read acquires from the per-download bucket AND the global bucket (effective rate = min); the FIFO wait queue (T003) is the starvation guard — no additional fairness mechanism

### Tests for User Story 5.3 — A cap changed mid-download takes effect at once

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T022 [P] [US-5.3] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` for a mid-download cap change: start at cap X, change to Y mid-download — post-change rate within ±10% of Y, no restart, no re-probe, no re-downloaded bytes, hash matches; and cap removal (set to unlimited) accelerates to full speed without restarting; and the stored cap read back after the change matches the new value

### Implementation for User Story 5.3

- [x] T023 [US-5.3] Observe the `EngineSettings` global-cap Flow in the engine (`core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` + `di/EngineModule.kt`) and swap the bucket rates live (existing tokens kept, capacity recomputed) so the next acquire uses the new rate; add the engine API to set a per-download cap (row write + bucket rate swap) per contracts §1.8

### Tests for User Story 5.4 — Full speed when away

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T024 [P] [US-5.4] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` with a test-controlled presence source: cap set + presence present → capped; presence away → full speed; presence present again → capped; toggle OFF (default) + presence away → still capped; toggle value survives a restart (settings read-back)

### Implementation for User Story 5.4

- [x] T025 [US-5.4] Implement `AppPresenceProvider` (screen broadcast + process lifecycle → `isPresent`) in `app/src/main/java/com/dreamsofts/neodm/presence/AppPresenceProvider.kt` and wire it in `app/src/main/java/com/dreamsofts/neodm/AppModule.kt`; wire the bypass in `SpeedLimiter` (away + toggle on → both buckets bypassed; no provider registered → present) per contracts §1.9

### Tests for User Story 5.5 — A throttled download never looks stalled

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T026 [P] [US-5.5] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt` for the minimum cap (1 KiB/s): download completes with zero stall events and a matching hash; and pause/cancel during a throttle wait lands within ~100 ms + scheduling with the durable offset intact

### Implementation for User Story 5.5

- [x] T027 [US-5.5] Add `throttleWaitAtMs` (`@Volatile var`) to `SegmentHandle`/`WorkerHandle` and change the three watchdog call sites in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`:1526`, `:1846`, `:2527`) to pass `max(lastByteAtMs, throttleWaitAtMs)` as the liveness input per contracts §1.7; no change to `StallWatchdog` itself (its input is already a lambda)

### Tests for User Story 5.6 — Throttling is honest and leaves torrent alone

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T028 [P] [US-5.6] Add read-back tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/SpeedLimiterHarnessTest.kt`: after every cap change the persisted row + settings values equal the enforced caps; and a test asserting throttled segments are excluded from `avgThroughput` (2.6 row inspection — written here, executed in the combined gate alongside US-6.3)

### Implementation for User Story 5.6

- [x] T029 [US-5.6] Audit that no bucket reference exists in `:feature-torrent` (grep; record the clean result in the task's evidence note) and record the Phase 9 arbiter handoff (global cap is HTTP-only until the arbiter exists) in `specs/008-phase-2-5-to-2-13-combined/logs/phase9-arbiter-handoff.md`; expose the throttled flag on the download for 2.6's `avgThroughput` exclusion (FR-514)

### 2.5 Compile gate (compile only — no suite execution)

- [x] T030 Run the compile gate via the sandbox recipe (`quickstart.md` §1: `compileDebugKotlin` + `compileDebugUnitTestKotlin` + `assembleDebug`) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-5.md`. A failure stops the line — 2.6 does not start on a red build.

**Checkpoint**: Micro-phase 2.5 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 5: Micro-phase 2.6 — Per-host learned limits

**Goal**: The one `host_history` table, written only from 2.4's evidence rule and from completed downloads, read by the next download's starting count — and later by 6.1.

**Independent Test**: Against the harness (host that 403s above 4 connections): engine settles at 4, completes with a matching hash, no error shown, row records limit 4; a new download to that host starts at 4; a healthy host's limit rises +1 per completed download to the ceiling. All executed in the combined gate.

### Tests for User Story 6.1 — A host that refuses extra connections is learned

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T031 [P] [US-6.1] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/HostLimitsHarnessTest.kt` for the `connection-limit` scenario (limit 4): engine settles at 4 connections, download completes with a matching hash, no error is shown, `host_history` records `learnedConnectionLimit = 4`; and a second download to the same host starts at 4 (it does not re-probe with 8 and get refused again)

### Implementation for User Story 6.1

- [x] T032 [US-6.1] Wire the learned limit into the supervisor launch gate in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: a download to a host opens at most the learned limit's concurrent connections (unknown host → tier default LOW 4 / MID-HIGH 8); the 2.4 per-run in-memory cap still governs the running download — the running download is never re-planned mid-flight
- [x] T033 [US-6.1] Wire the evidence consumer in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: on a `HostLimitEvidence` event the learned limit decreases by exactly 1 (floor 1) and the row is written with `lastOutcome = LIMITED` — no other event writes the limit

### Tests for User Story 6.2 — A healthy host earns its connections back

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T034 [P] [US-6.2] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/HostLimitsHarnessTest.kt`: seed a host row at limit 2 on a now-healthy host — the limit rises by 1 per completed download and stops at the ceiling (tier max, or 128 with many-connections on); rows survive a restart (Room read-back after a simulated restart)

### Implementation for User Story 6.2

- [x] T035 [US-6.2] Wire the completion consumer in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt`: on a completed download the learned limit increases by exactly 1 (ceiling per T033's rule) and `avgThroughput` is updated from unthrottled segments only (EWMA, newest sample 25%); a failed download raises nothing

### Tests for User Story 6.3 — The learned table is the one table

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T036 [P] [US-6.3] Add schema tests in `core-data/src/test/java/com/dreamsofts/neodm/data/MigrationTest.kt` asserting exactly one `host_history` table exists with the columns from `data-model.md` §1.2, and a test asserting a heal-driven connection reduction emits no host-limit evidence and changes no learned limit (2.12 interaction — written here, executed in the combined gate alongside the chaos set). **Split as built:** the schema leg is in `MigrationTest.kt` (exact columns vs the v3 schema JSON, migration + fresh-create legs); the heal-behavior leg lives in `HostLimitsHarnessTest.kt` (engine level — core-data tests cannot import core-engine, circular dependency, and no heal API exists until 2.12), asserting the currently-testable invariant (healthy-host completion: no `HostLimitEvidence`, limit moves by exactly the completion +1); the chaos-set leg (injected stall → supervisor reduce → same assertions) is added with the 2.12 chaos set.

### Implementation for User Story 6.3

- [x] T037 [US-6.3] Record the 6.1 handoff in `specs/008-phase-2-5-to-2-13-combined/logs/phase6-1-host-history-handoff.md`: the table 6.1 reads, the columns it may use (`learnedConnectionLimit`, `avgThroughput`, `lastOutcome`, `updatedAt`), and the rule that 6.1 adds only the live marginal-gain controller and no table of its own

### 2.6 Compile gate (compile only — no suite execution)

- [x] T038 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-6.md`. A failure stops the line — 2.7 does not start on a red build.

**Checkpoint**: Micro-phase 2.6 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 6: Micro-phase 2.7 — Checksum verification + publish

**Goal**: The existing single-pass verify+publish proven by a corrupted-byte scenario, MD5/SHA-1 compatibility, `actualHash` persistence, and the PUBLISHING-crash recovery definition the Doctor runs.

**Independent Test**: Against the harness (corrupted-byte scenario, expected SHA-256 supplied): download enters `VERIFYING`, fails with `HASH_MISMATCH`, pending entry deleted, nothing published; MD5/SHA-1 correct pass and incorrect fail; kill during `PUBLISHING` resolves exactly once on recovery. All executed in the combined gate.

### Tests for User Story 7.1 — A corrupted download fails verification

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T039 [P] [US-7.1] Add the corrupted-byte harness scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/` (server flips one byte mid-file; the scenario serves the corrupted bytes while the enqueue carries the true expected hash) and harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/VerifyHarnessTest.kt`: download enters `VERIFYING`, fails with `HASH_MISMATCH`, pending entry deleted, nothing published; and a no-expected-hash download with a short file fails `SIZE_MISMATCH`; and a verification failure never auto-retries the same bytes (FAILED row terminal, fresh enqueue only)

### Implementation for User Story 7.1

- [x] T040 [US-7.1] Audit the verify wiring in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`publishStep`): assert `VERIFYING` is entered, `PublishException` (`HASH_MISMATCH`/`SIZE_MISMATCH`) routes to `failRow` with the reason, and the pending entry is deleted on failure — fix any gap found; no rewrite of `Publisher.copyWithHash` (it already throws correctly)

### Tests for User Story 7.2 — MD5 and SHA-1 work for compatibility

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T041 [P] [US-7.2] Add unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/VerifyHarnessTest.kt` (or a `HashAlgorithmTest.kt` if the validation lives outside the harness test): MD5 correct passes, MD5 incorrect fails `HASH_MISMATCH`; SHA-1 correct passes, SHA-1 incorrect fails; malformed hashes (wrong length, non-hex) are rejected at enqueue with a clear error

### Implementation for User Story 7.2

- [x] T042 [US-7.2] Extend the enqueue-time expected-hash validation in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`:537-539`, currently 64-char hex SHA-256 only) to accept 32-hex (MD5), 40-hex (SHA-1), and 64-hex (SHA-256) by algorithm, and extend `Publisher.copyWithHash` to compare against the supplied algorithm's digest while always persisting the computed SHA-256 as `actualHash`

### Tests for User Story 7.3 — A crash during publish recovers cleanly

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T043 [P] [US-7.3] Add recovery tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RecoveryTest.kt`: a `PUBLISHING` row with a recorded pending entry and an intact `.part` republishes exactly once on recovery; with a damaged `.part` the entry is deleted and the row fails cleanly; a completed download's row always carries `actualHash`

### Implementation for User Story 7.3

- [x] T044 [US-7.3] Define the PUBLISHING-crash row states for the Doctor in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Recovery.kt` (republish-if-intact / delete-if-damaged, exactly once) per `data-model.md` §5 — the Doctor itself runs the resolution in 2.12; this task defines the states and the exactly-once rule, nothing else

### 2.7 Compile gate (compile only — no suite execution)

- [x] T045 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-7.md`. A failure stops the line — 2.9 does not start on a red build.

**Checkpoint**: Micro-phase 2.7 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 7: Micro-phase 2.9 — FTP / FTPS

**Goal**: FTP/FTPS behind one `Transport` interface, with the planner, workers, retry, checkpoint, and recovery untouched by transport.

**Independent Test**: Against the harness FTP server: multi-connection FTP download + hash match; resume from durable offset after a drop; `REST`-unsupported server falls back to single-stream; FTPS explicit TLS with `PROT P`, credentials never in cleartext; untrusted certificate fails clearly. All executed in the combined gate.

### Tests for User Story 9.1 — An FTP file downloads in segments and resumes

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T046 [P] [US-9.1] Add the minimal FTP server scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/FtpScenarios.kt` (own test-only code: `USER`/`PASS`, `REST`/`RETR`, `PASV`, `SIZE`, `FEAT`; FTPS via the harness's existing runtime TLS certificate generation) and harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/FtpHarnessTest.kt`: multi-connection FTP download + hash match; drop mid-download and resume from the durable offset (same segment table and checkpoint rules as HTTP); `REST`-unsupported server falls back to single-stream with a recorded reason

### Implementation for User Story 9.1

- [x] T047 [US-9.1] Add the `Transport` interface in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Transport.kt` per `data-model.md` §2.9 (`openRange`, `openStream`, `supportsRange`) and move the existing HTTP path behind it as `HttpTransport` (no behaviour change — the planner/workers call the interface and never branch on transport)
- [x] T048 [US-9.1] Add the Commons Net 3.12.x dependency (pinned version + license check from T012) and implement `FtpTransport` (`FTPClient`, passive mode only, `REST`+`RETR` per segment connection) in `core-network/src/main/java/com/dreamsofts/neodm/network/FtpTransport.kt` per contracts §5.2–§5.3; wire the transport selection in `EngineImpl` (URL scheme `ftp://` → FTP, `http(s)://` → HTTP)
- [x] T049 [US-9.1] Map FTP failures to the 2.4 taxonomy in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt` (or the transport adapter): timeout/reset → retryable; 530 auth → never-retry `FTP_AUTH_FAILED`; `REST` unsupported → the single-stream fallback, not an error

### Tests for User Story 9.2 — FTPS encrypts the transfer

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T050 [P] [US-9.2] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/FtpHarnessTest.kt` for FTPS: `AUTH TLS` happens before login, `PROT P` is on for the data channel, credentials never appear in cleartext on the wire, file completes with a matching hash; and an untrusted certificate fails with a clear TLS error (never silently accepted); and passive mode is used (no active-mode attempt)

### Implementation for User Story 9.2

- [x] T051 [US-9.2] Implement `FtpsTransport` (`FTPSClient(false)` = explicit TLS, `PROT P`, platform trust store) in `core-network/src/main/java/com/dreamsofts/neodm/network/FtpsTransport.kt` per contracts §5.4; implicit FTPS (port 990) is never attempted

### Tests for User Story 9.3 — FTP credentials are safe and the failure is clear

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T052 [P] [US-9.3] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/FtpHarnessTest.kt`: enqueue an FTP download with credentials via the in-memory test provider — assert no credential value appears in Room, in any log, or in any error string (grep-backed assertion); wrong password fails with a clear auth reason and is never retried in a loop

### Implementation for User Story 9.3

- [x] T053 [US-9.3] Wire `CredentialRef` through the FTP transports (`ftpCredentialRef` from the row → `CredentialStore.resolve` at connect time, value held only for the login call and cleared after) per contracts §5.6 — the value is never stored, never logged, never placed in an error string

### 2.9 Compile gate (compile only — no suite execution)

- [x] T054 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-9.md`. A failure stops the line — 2.10 does not start on a red build.

**Checkpoint**: Micro-phase 2.9 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 8: Micro-phase 2.10 — Proxy support

**Goal**: HTTP/SOCKS proxying for HTTP and FTP, global + per-download, credentials as references, never silently direct.

**Independent Test**: Against a local proxy in front of the harness: every HTTP request appears in the proxy log, file completes with a matching hash; SOCKS proven the same way; wrong credentials fail `PROXY_AUTH_FAILED` with no retry; FTP through the SOCKS proxy completes; FTP with an HTTP-only proxy fails clearly. All executed in the combined gate.

### Tests for User Story 10.1 — Downloads go through the configured proxy

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T055 [P] [US-10.1] Add the local-proxy scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ProxyScenarios.kt` (a small proxy fronting the file server, with a request log) and harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ProxyHarnessTest.kt`: global HTTP proxy — every request for the download appears in the proxy log, file completes with a matching hash; global SOCKS proxy — same proof; per-download override — that download uses its own proxy while others use the global one; loopback bypasses the proxy

### Implementation for User Story 10.1

- [x] T056 [US-10.1] Wire proxying in `core-network/src/main/java/com/dreamsofts/neodm/network/NetworkModule.kt`: OkHttp `proxy` + `proxyAuthenticator` for HTTP (download + probe clients), SOCKS via a supplied `SocketFactory`; global config from `EngineSettings`, per-download override from the row (`proxyHost`/`proxyPort` — per-download wins); loopback bypass via `nonProxyHosts`

### Tests for User Story 10.2 — Proxy credentials stay secret and failures are clear

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T057 [P] [US-10.2] Add tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ProxyHarnessTest.kt`: proxy with credentials via the in-memory test provider — no credential value in any log or stored row; wrong credentials → 407 → `PROXY_AUTH_FAILED`, never retried; unreachable proxy → clear proxy-unreachable reason, never a silent direct fallback

### Implementation for User Story 10.2

- [x] T058 [US-10.2] Wire `CredentialRef` through the proxy authenticator (`proxyCredentialRef` from settings/row → `CredentialStore.resolve` per challenge, value cleared after) and map 407 to `PROXY_AUTH_FAILED` (never-retry) in `core-network/src/main/java/com/dreamsofts/neodm/network/NetworkModule.kt` per contracts §6.4–§6.5

### Tests for User Story 10.3 — FTP goes through the proxy too

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T059 [P] [US-10.3] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ProxyHarnessTest.kt`: FTP through the SOCKS proxy completes with a matching hash; FTP with an HTTP-only proxy fails with a clear reason (never silently direct)

### Implementation for User Story 10.3

- [x] T060 [US-10.3] Wire the SOCKS `SocketFactory` into the FTP transports (`FTPClient.setSocketFactory` / `FTPSClient`) in `core-network/src/main/java/com/dreamsofts/neodm/network/FtpTransport.kt` and `FtpsTransport.kt`, and reject the HTTP-only-proxy + FTP combination with a clear reason before connecting per contracts §6.2

### 2.10 Compile gate (compile only — no suite execution)

- [x] T061 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-10.md`. A failure stops the line — 2.11 does not start on a red build.

**Checkpoint**: Micro-phase 2.10 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 9: Micro-phase 2.11 — Network policy

**Goal**: `WAITING_NETWORK` wakes for loss, disallowance, and captive portals; staggered backoff resume; Wi-Fi-only and metered rules global + per-download.

**Independent Test**: Harness with a fake connectivity source (enter/exit `WAITING_NETWORK`, resume delay honoured, no thundering herd) + on-device rows (Wi-Fi off/on, Wi-Fi → mobile switch, captive-portal sign-in). All executed in the combined gate (harness) or listed open (on-device).

### Tests for User Story 11.1 — Losing the network parks downloads

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T062 [P] [US-11.1] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/NetworkPolicyHarnessTest.kt` with a fake connectivity source: network lost mid-download → every affected download moves to `WAITING_NETWORK` with durable offsets intact, none fails; network returns → resume from offsets after the staggered backoff delay (request-log timing proves no thundering herd); user pause during the wait moves the download to PAUSED

### Implementation for User Story 11.1

- [x] T063 [US-11.1] Implement the `NetworkPolicy` observer (`ConnectivityManager.NetworkCallback`, one registration, behind an interface with a test fake) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/NetworkPolicy.kt` and wire the `WAITING_NETWORK` entry/exit in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` per contracts §7.1–§7.3 (resume delay reuses the 2.4 backoff numbers; recovery leaves `WAITING_NETWORK` rows waiting, FR-1108)

### Tests for User Story 11.2 — Wi-Fi-only means Wi-Fi only

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T064 [P] [US-11.2] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/NetworkPolicyHarnessTest.kt` with the fake connectivity source: Wi-Fi-only download + mobile data only → waits in `WAITING_NETWORK` with reason `WIFI_ONLY`, never starts; Wi-Fi → mobile switch mid-download → stops within one progress tick, no further bytes on mobile; Wi-Fi return → auto-resumes from the offset

### Implementation for User Story 11.2

- [x] T065 [US-11.2] Implement the Wi-Fi-only rule evaluation in `core-engine/src/main/java/com/dreamsofts/neodm/engine/NetworkPolicy.kt` (global `wifi_only_global` + per-download `wifiOnly`; metered/unmetered from `NetworkCapabilities`) and wire the mid-download switch stop in `EngineImpl.kt` per contracts §7.4 — the wait state is `WAITING_NETWORK` with reason `WIFI_ONLY`

### Tests for User Story 11.3 — A captive portal is recognised

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T066 [P] [US-11.3] Add the captive-portal harness scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/NetworkScenarios.kt` (portal answers HTML for a file URL) and harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/NetworkPolicyHarnessTest.kt`: HTML answer → `WAITING_NETWORK` with reason `CAPTIVE_PORTAL`, user notified, HTML never written to the `.part` file; portal clears → resume from offset; a genuine `.html` download is not misread as a portal

### Implementation for User Story 11.3

- [x] T067 [US-11.3] Implement captive-portal detection in the probe/download path in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (HTML/`text/html` answer where a non-HTML file was expected → `WAITING_NETWORK` + `CAPTIVE_PORTAL` + notification; exempt when the expected file is HTML by extension/MIME from the probe) per contracts §7.5

### Tests for User Story 11.4 — Metered rules are honoured per download

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T068 [P] [US-11.4] Add harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/NetworkPolicyHarnessTest.kt` with the fake connectivity source: metered network + disallowed download → waits; unmetered → runs; flags survive a restart; every network change re-evaluates every download (no download left running on a network its rule forbids)

### Implementation for User Story 11.4

- [x] T069 [US-11.4] Implement the metered rule evaluation in `core-engine/src/main/java/com/dreamsofts/neodm/engine/NetworkPolicy.kt` (global `allow_metered_global` + per-download `allowMetered`; per-download overrides the global rule only where set) and wire the re-evaluation-on-change loop in `EngineImpl.kt` per contracts §7.4–§7.5

### 2.11 Compile gate (compile only — no suite execution)

- [x] T070 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-11.md`. A failure stops the line — 2.8 does not start on a red build.

**Checkpoint**: Micro-phase 2.11 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 10: Micro-phase 2.8 — Execution ladder

**Goal**: One UIDT job / dataSync FGS for user-visible work, WorkManager chunks or tap-to-resume for background, exact-alarm only with the user's grant — and the T048 auto-start policy settled.

**Independent Test**: Harness proves the engine-side contracts (one UIDT job, chunk boundaries with checkpoints, alarm wiring with a fake alarm source, no auto-start by recovery); on-device rows (UIDT long download, FGS timeout, reboot recovery, scheduled-window outcome on Android 14/15/16) stay open. All executed in the combined gate (harness) or listed open (on-device).

### Tests for User Story 8.1 — A download started by the user keeps running

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T071 [P] [US-8.1] Add unit tests in `app/src/test/java/com/dreamsofts/neodm/execution/` (new test dir) for the `ExecutionHost` implementations: exactly one UIDT job is submitted for the whole engine (a second submit is a no-op / rejected, never a second job); `setEstimatedNetworkBytes` is called after the probe; a UIDT Stop ends the engine with a checkpoint (no `onStopJob` dependency — assert the code path does not read `onStopJob` for UIDT)

### Implementation for User Story 8.1

- [x] T072 [US-8.1] Implement `UidtHost` (API 34+, one job for the whole engine, `RUN_USER_INITIATED_JOBS`, progress notification) in `app/src/main/java/com/dreamsofts/neodm/execution/UidtHost.kt` behind `ExecutionHost`, and `FgsHost` (dataSync FGS, API 29–33) in `app/src/main/java/com/dreamsofts/neodm/execution/FgsHost.kt` with `onTimeout` checkpoint + clean stop (Android 15 6h/24h budget) per contracts §4.1–§4.3
- [x] T073 [US-8.1] Wire the host selection in `app/src/main/java/com/dreamsofts/neodm/AppModule.kt` / `service/DownloadService.kt` (UIDT on API 34+, dataSync FGS on API 29–33; the FGS timeout path checkpoints via the engine, never assumes the budget does not exist)

### Tests for User Story 8.2 — A scheduled window runs what the platform allows

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T074 [P] [US-8.2] Add unit tests in `app/src/test/java/com/dreamsofts/neodm/execution/` for `WorkChunkHost`: work stops at the chunk boundary with a checkpoint; a later chunk resumes from it; a refused chunk (Doze/quota) produces a tap-to-resume notification, never silence; `WorkManager` `Data` carries only download IDs (assert no record is ever put in `Data`)

### Implementation for User Story 8.2

- [x] T075 [US-8.2] Add the `androidx.work:work-runtime-ktx` dependency (pinned version + license check from T012) and implement `WorkChunkHost` (WorkManager chunks ~10 min, checkpoint at every boundary, network-constrained) in `app/src/main/java/com/dreamsofts/neodm/execution/WorkChunkHost.kt` per contracts §4.1/§4.5; implement the tap-to-resume notification (tap = exemption → rung 1) in the same area — NOTE (chunk 8): the task text says `work-runtime-ktx`, but T012 verified that artifact is EMPTY since 2.9.0; implemented as `androidx.work:work-runtime:2.12.0` (Apache-2.0), per the chunk-1 dependency check and the chunk brief.

### Tests for User Story 8.3 — The user may allow exact alarms, and only then

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T076 [P] [US-8.3] Add unit tests in `app/src/test/java/com/dreamsofts/neodm/execution/` for `ExactAlarmHost` with a fake alarm source: alarm fires with the grant → FGS start allowed; without the grant → no exact start is attempted (falls back to chunks / tap-to-resume); and a grep-backed test asserting `USE_EXACT_ALARM` and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` appear nowhere in the build

### Implementation for User Story 8.3

- [x] T077 [US-8.3] Implement `ExactAlarmHost` (`SCHEDULE_EXACT_ALARM` only, alarm fire → FGS start from the exemption) in `app/src/main/java/com/dreamsofts/neodm/execution/ExactAlarmHost.kt` plus the in-app guide to the system settings screen (battery-optimization exemption is never requested directly) per contracts §4.5

### Tests for User Story 8.4 — Reboot and crash never lose the queue

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T078 [P] [US-8.4] Add recovery tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/RecoveryTest.kt`: after a simulated reboot, every row and durable offset survives, nothing auto-starts, and a resume tap starts the queue; a crashed RUNNING row rests at PAUSED (T048); a QUEUED row with a past `nextRetryAt` is startable by `resume()` but never auto-started by recovery

### Implementation for User Story 8.4

- [x] T079 [US-8.4] Implement `BootReceiver` in `app/src/main/java/com/dreamsofts/neodm/execution/BootReceiver.kt` (re-schedule WorkManager + post a resume notification; never start a download) and enforce the no-auto-start rule in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Recovery.kt` (recovery leaves QUEUED/PAUSED rows as they are) per contracts §4.6–§4.7
- [x] T080 [US-8.4] Write the 2.0 spike results table (template) in `specs/008-phase-2-5-to-2-13-combined/logs/spike-2-0-results-table.md`: the six spike questions (UIDT screen-off 30+ min; dataSync FGS timeout/`onTimeout`; WorkManager at 02:00 in Doze; `SCHEDULE_EXACT_ALARM` → FGS; post-reboot; OEM battery killers) with device model + Android version + log columns, all marked OPEN — and record, per question, which ladder branch the conservative choice takes until the measurement lands (contracts §4.9)

### 2.8 Compile gate (compile only — no suite execution)

- [x] T081 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-8.md`. A failure stops the line — 2.12 does not start on a red build.

**Checkpoint**: Micro-phase 2.8 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 11: Micro-phase 2.12 — Self-heal core

**Goal**: Supervisor + breaker, stall ladder, startup Doctor, journal-snapshot rebuild, crash-loop guard + Safe Mode, disk-full auto-resume, HealLog + diagnostics — bounded, visible, honest about its limits.

**Independent Test**: Chaos set (worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw, crash ×3) with no data loss, bounded recovery, matching final hashes; Safe Mode entry/exit; disk-full auto-resume; diagnostics export redaction. All executed in the combined gate.

### Tests for User Story 12.1 — A stalled worker is healed step by step

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T082 [P] [US-12.1] Add chaos tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ChaosTest.kt` (new file — only T082 keeps `[P]` for it; later ChaosTest tasks append sequentially) for the stall ladder: stall injected via `FaultHooks` — steps run in order (recycle → reduce → refresh → mirror-hook → FAILED), each within budget, a step that succeeds stops the ladder, every step and outcome appears in the HealLog

### Implementation for User Story 12.1

- [x] T083 [US-12.1] Implement the stall ladder in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (hook into the existing stall detection): recycle connection → reduce connections for that host → `LinkRefresher` → `MirrorProvider` hook (no implementor — skipped with a HealLog entry) → FAILED with the recorded reason; one attempt per step per stall episode; a throwing step is recorded as failed and the ladder moves on per contracts §8.2–§8.3/§8.11
- [x] T084 [US-12.1] Add the `MirrorProvider` interface (no implementor) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/` per `data-model.md` §2.9 — the step exists as a hook only; it is never faked as a recovery

### Tests for User Story 12.2 — Startup finds and fixes what is broken

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T085 [US-12.2] Add chaos tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ChaosTest.kt` (append sequentially): corrupt DB → rebuilt from journal snapshot + `.part` scan + re-probe, user told, no restart loop; `.part` deleted/truncated → only the affected part re-downloaded; orphan `IS_PENDING` → resolved exactly once; RUNNING with no worker → moved back to PAUSED/QUEUED; unrecoverable rebuild → FAILED `DB_CORRUPT`, nothing deleted

### Implementation for User Story 12.2

- [x] T086 [US-12.2] Implement the `Doctor` in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/Doctor.kt` (quick-check via existing `DatabaseHealthGate` → state invariants → DB↔`.part`↔MediaStore reconcile → orphan `IS_PENDING` resolution → stuck-state repair; time-budgeted, UI never blocked, large repairs in the background) per contracts §8.4
- [x] T087 [US-12.2] Implement the journal snapshot (`JournalSnapshot.kt`: atomic temp+rename JSON write on state change + at most every 5 min, `kotlinx.serialization`, no secrets) and the rebuild path in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/JournalSnapshot.kt` + `Doctor.kt` per contracts §8.5 (rebuild fails safe — `DB_CORRUPT`, nothing deleted, user told, no restart loop)

### Tests for User Story 12.3 — A crash loop drops into Safe Mode

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T088 [US-12.3] Add tests in `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/SafeModeTest.kt` (new file): simulate ≥3 startup crashes in the 10-minute window → next start enters Safe Mode with only `safeModeEligible` modules running, banner shows, diagnostics export works; 10 clean minutes (or user action) exits Safe Mode

### Implementation for User Story 12.3

- [x] T089 [US-12.3] Implement the crash-loop guard + Safe Mode in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/SafeMode.kt` (marker file written at process start, deleted on clean startup; ≥3 crashes/10 min → Safe Mode; exit on 10 clean minutes or user action) and wire the module gating in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/ModuleRegistry.kt` (only `safeModeEligible` modules start) per contracts §8.6

### Tests for User Story 12.4 — A full disk pauses cleanly and resumes

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T090 [US-12.4] Add chaos tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ChaosTest.kt` (append sequentially): disk-full injected mid-download → `OUT_OF_SPACE` pause; space freed (≥ remaining + max(64 MiB, 10%)) → auto-resume from the durable offset with a matching hash; space still short → stays paused with the same reason

### Implementation for User Story 12.4

- [x] T091 [US-12.4] Implement disk-full auto-resume in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (check on engine start + explicit `resumeIfSpaceAvailable()` called from app start; margin = max(64 MiB, 10% of remaining); never a background poll) per contracts §8.7

### Tests for User Story 12.5 — Healing is visible and its limits are honest

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T092 [US-12.5] Add tests in `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/HealLogTest.kt` (new file): every heal in the chaos set appears in the HealLog with module, failure, action, and outcome; a diagnostics export contains no secret (grep-backed assertion over the exported zip: no credential, token, cookie, or query-token); the honest-limits note is present on the Self-heal activity screen

### Implementation for User Story 12.5

- [x] T093 [US-12.5] Move `HealLog` to the Room-backed ring buffer (`heal_log` table, 500-row cap, redaction at write time) in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/HealLog.kt` + `core-data/src/main/java/com/dreamsofts/neodm/data/HealLogEntity.kt` per `data-model.md` §1.3
- [x] T094 [US-12.5] Build the "Self-heal activity" screen in `app/src/main/java/com/dreamsofts/neodm/ui/debug/SelfHealActivityScreen.kt` (HealLog list newest-first + diagnostics export action + honest-limits note + corrupt-DB rebuild surfacing per FR-1209) using the design tokens; no other screen in this spec
- [x] T095 [US-12.5] Extend `FaultHooks` in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/FaultHooks.kt` with worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, and module `start()` throw hooks for the chaos set per contracts §8.10
- [x] T096 [US-12.5] Implement the `Supervisor` (module restart + backoff + breaker: ≥3 failures/10 min → OPEN, 10-minute cooldown → HALF-OPEN one try, user retry anytime) in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/Supervisor.kt` over the `ModuleDescriptor` registry per contracts §8.1

### 2.12 Compile gate (compile only — no suite execution)

- [x] T097 Run the compile gate via the sandbox recipe (`quickstart.md` §1) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-12.md`. A failure stops the line — 2.13 does not start on a red build.

**Checkpoint**: Micro-phase 2.12 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 12: Micro-phase 2.13 — Low-end performance foundation

**Goal**: Tier knobs in `DeviceProfile`, pooled buffers, bounded dispatchers, tiered progress, pressure/thermal/battery reactions, Baseline/Startup Profiles, Macrobenchmark harness, and `perf-budgets.md` as targets.

**Independent Test**: Unit + harness (tier mapping, knob conformance, hot-path allocation, bounded threads, fake-signal reactions) + Macrobenchmark harness runs and reports. Reference-device numbers stay open rows. All executed in the combined gate (harness) or listed open (on-device).

### Tests for User Story 13.1 — The device tier decides the knobs

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T098 [P] [US-13.1] Add unit tests in `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/DeviceProfileTest.kt` (new file): tier mapping from signals (low-RAM / memory class / RAM / cores; unavailable signals → MID) and every knob follows the tier table (connections, buffer, tick, checkpoint); and a test asserting no knob in the engine reads a hardcoded constant where a tier knob exists (grep-backed assertion over the read loops + dispatcher)

### Implementation for User Story 13.1

- [x] T099 [US-13.1] Extend `DeviceProfile` with the tier knob table in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/DeviceProfile.kt` (connections LOW 4/16, MID/HIGH 8/32, 128 advanced; buffers 32/64/128 KiB; tick 1 Hz / 2 Hz / 2–4 Hz; checkpoint 3 s / 2 s / 1–2 s) per contracts §9.1 — 2.1's proven connection numbers do not change; wire the knobs into the engine (connection defaults, checkpoint interval) so no call site reads a hardcoded constant

### Tests for User Story 13.2 — The hot path allocates nothing, workers are bounded

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T100 [P] [US-13.2] Add measurement tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/` (new `HotPathTest.kt`): a harness download allocates nothing per chunk on the hot path (pooled buffers reused); worker thread count stays within the tier bound under many concurrent downloads; final hash matches

### Implementation for User Story 13.2

- [x] T101 [US-13.2] Implement `BufferPool` (tier-sized, trimmable, pool-miss falls back to a plain allocation for that read and records the pressure) in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/BufferPool.kt` and switch the engine read loops + `Publisher.copyWithHash` to pooled buffers per contracts §9.2
- [x] T102 [US-13.2] Replace the unbounded cached thread pool in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`newWorkerDispatcher`, `:63`) with a bounded dispatcher (`limitedParallelism` per tier) per contracts §9.3

### Tests for User Story 13.3 — Pressure, heat, and battery saver degrade gracefully

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T103 [P] [US-13.3] Add fake-signal tests in `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/` (new `PressureReactionTest.kt`): memory pressure → pools shrink within one trim cycle; thermal ≥ moderate → connections reduce and new starts stop; battery saver on → concurrency drops; no download loses bytes in any reaction

### Implementation for User Story 13.3

- [x] T104 [US-13.3] Wire the reactions in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/` + `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`onTrimMemory` → pool/cache shrink; thermal API ≥ moderate → reduce connections + refuse new starts until cool; battery saver → concurrency drop + charging-only option honoured) per contracts §9.5 — no reaction loses downloaded bytes

### Tests for User Story 13.4 — Startup is fast, the install is small, budgets written down

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only)**

- [x] T105 [P] [US-13.4] Add the Macrobenchmark scenarios in `macrobenchmark/src/main/java/com/dreamsofts/neodm/benchmark/` (new module — see T106): startup + 1 GB download + 4 parallel files for the reference profile; assert the harness runs and reports (numbers stay open rows without a device)

### Implementation for User Story 13.4

- [x] T106 [US-13.4] Create the `:macrobenchmark` module (Macrobenchmark Gradle plugin, depends on `:app`) with the benchmark scenarios from T105, and set up Baseline Profile + Startup Profile (`baseline-prof.txt`, profile rules) packaged with the app per contracts §9.6
- [x] T107 [US-13.4] Write `perf-budgets.md` at `~/workspace/project-neo/perf-budgets.md` with the architecture §14.2 budgets as targets (cold start ≤ ~1.5 s, jank < ~5%, install size, idle memory) — each marked target or measured, never a target presented as a measurement — with the reference-device measurements (≈2 GB RAM, A53-class) listed as open rows per contracts §9.7
- [x] T108 [US-13.4] Define the perf CI job file (`.github/workflows/perf.yml` — file only, never run) that fails the build when a budget is exceeded, naming the budget and the measured value, per contracts §9.8; and wire lazy module init (browser/automation/extractor unloaded until needed; Hilt graph light; Doctor in the background) per contracts §9.9

### 2.13 Compile gate (compile only — no suite execution)

- [x] T109 Run the compile gate via the sandbox recipe (`quickstart.md` §1, plus `:macrobenchmark:compileDebugKotlin`) and record the pass in `specs/008-phase-2-5-to-2-13-combined/logs/compile-2-13.md`. A failure stops the line — the build is not complete on a red build.

**Checkpoint**: Micro-phase 2.13 is built and compiles; its tests exist and are compile-checked; verification waits for the combined gate.

---

## Phase 13: Combined-gate readiness (no execution — handoff only)

**Purpose**: Hand the combined verification pass everything it needs, without running it. This phase writes no proof and runs no suite.

- [x] T110 Verify the combined-gate command list in `quickstart.md` §2–§3 is complete against the spec's SC-5.1–SC-13.4 (every SC names its suite or grep; every suite names its file) and fix any gap found in `quickstart.md` itself
- [x] T111 Verify every test file named in `tasks.md` exists and compiles (the `compileDebugUnitTestKotlin` gate from T109 covers this — record the file inventory in `specs/008-phase-2-5-to-2-13-combined/logs/test-inventory.md`: file → micro-phase → SCs covered)
- [x] T112 Record the open on-device rows in `specs/008-phase-2-5-to-2-13-combined/logs/open-on-device-rows.md` (UIDT/FGS, reboot, Wi-Fi switching, captive portal, 2.0 spike measurements, 2.13 reference-device calibration, 1 GiB benchmark — each with the Android versions / device it needs) so the combined gate lists them open instead of claiming them
- [x] T113 Record the cross-phase handoffs in `specs/008-phase-2-5-to-2-13-combined/logs/handoffs.md`: Phase 9 arbiter (2.5), Phase 6.1 host-history reuse (2.6), Phase 3.6 credential store (2.9/2.10), Phase 3 downloads-UI surfacing for corrupt-DB rebuilds (2.12), Phase 3.5 scheduler windows on the ladder (2.8), Phase 3 Settings UI for the new hooks (2.5/2.10/2.11)

**Checkpoint**: The build is complete (all micro-phases compile); the combined verification pass can start from `quickstart.md` §2 with nothing missing.

---

## Dependencies & Execution Order

```
Phase 1: Setup (T001–T002)
    ↓
Phase 2: Foundational — pure pieces (T003–T012)
    ↓
Phase 3: Persisted state — one migration v2 → v3 (T013–T015)
    ↓
Phase 4: 2.5 Speed limiter (T016–T030)
    ↓
Phase 5: 2.6 Per-host learned limits (T031–T038)
    ↓
Phase 6: 2.7 Checksum verification + publish (T039–T045)
    ↓
Phase 7: 2.9 FTP / FTPS (T046–T054)
    ↓
Phase 8: 2.10 Proxy support (T055–T061)
    ↓
Phase 9: 2.11 Network policy (T062–T070)
    ↓
Phase 10: 2.8 Execution ladder (T071–T081)
    ↓
Phase 11: 2.12 Self-heal core (T082–T097)
    ↓
Phase 12: 2.13 Low-end performance foundation (T098–T109)
    ↓
Phase 13: Combined-gate readiness (T110–T113)
    ↓
[Later, separate pass] Combined Phase 2 verification gate + proof (2.4–2.13)
```

**Order notes**: 2.8 runs after 2.11 because its background chunks consume the network policy (a chunk must not run on a network the policy forbids). 2.12 runs after 2.8 and 2.11 because its ladder consumes the link-refresh step and its Doctor consumes the wait states and the ladder. 2.13 runs last because its knobs and pools touch every earlier micro-phase's code paths (read loops, dispatcher, progress) — calibrating them before the code exists would be guesswork. 2.9 runs before 2.10 because proxying FTP needs the FTP transport to exist. The 2.0 spike is not a task phase: its measurements stay open rows (T080 records the table template); 2.8's ladder is designed from the documented platform rules.

## Task counts

| Micro-phase | Tasks | Stories |
|---|---|---|
| Setup + Foundational + Persisted state | T001–T015 (15) | — |
| 2.5 Speed limiter | T016–T030 (15) | US-5.1–US-5.6 |
| 2.6 Per-host learned limits | T031–T038 (8) | US-6.1–US-6.3 |
| 2.7 Checksum verification + publish | T039–T045 (7) | US-7.1–US-7.3 |
| 2.9 FTP / FTPS | T046–T054 (9) | US-9.1–US-9.3 |
| 2.10 Proxy support | T055–T061 (7) | US-10.1–US-10.3 |
| 2.11 Network policy | T062–T070 (9) | US-11.1–US-11.4 |
| 2.8 Execution ladder | T071–T081 (11) | US-8.1–US-8.4 |
| 2.12 Self-heal core | T082–T097 (16) | US-12.1–US-12.5 |
| 2.13 Low-end performance foundation | T098–T109 (12) | US-13.1–US-13.4 |
| Combined-gate readiness | T110–T113 (4) | — |
| **Total** | **113 tasks, all unchecked** | **35 stories** |

---

## Coverage — every FR has a task, every SC has a test task

Built for the analyze coverage check (spec §1 → tasks). A task listed under an FR implements or tests that FR; a task listed under an SC is the test task that proves it in the combined gate. The nine scope FRs (one per micro-phase, all "MUST NOT build") are enforced by `checklists/requirements.md` + the negative greps in `quickstart.md` §3 and are verified at the micro-phase compile gate listed. Foundational tasks T001–T015 carry the shared schema and pure pieces every FR depends on; they are not repeated per FR below.

### FR → tasks

| FR | Tasks |
|---|---|
| FR-501 | T017, T018 |
| FR-502 | T017, T018 |
| FR-503 | T018 |
| FR-504 | T020 |
| FR-505 | T021 |
| FR-506 | T022 |
| FR-507 | T023 |
| FR-508 | T024 |
| FR-509 | T024, T025 |
| FR-510 | T025 |
| FR-511 | T026 |
| FR-512 | T027 |
| FR-513 | T028 |
| FR-514 | T029 |
| FR-515 (scope) | T030 + checklists + quickstart §3 |
| FR-601 | T031, T032 |
| FR-602 | T031, T032 |
| FR-603 | T033 |
| FR-604 | T034, T035 |
| FR-605 | T034, T035 |
| FR-606 | T036, T037 |
| FR-607 | T036, T037 |
| FR-608 (scope) | T038 + checklists + quickstart §3 |
| FR-701 | T039, T040 |
| FR-702 | T041, T042 |
| FR-703 | T043, T044 |
| FR-704 | T042 |
| FR-705 | T042 |
| FR-706 | T044 |
| FR-707 | T039 |
| FR-708 (scope) | T045 + checklists + quickstart §3 |
| FR-801 | T071, T072 |
| FR-802 | T071, T072, T073 |
| FR-803 | T072, T073 |
| FR-804 | T071, T072 |
| FR-805 | T074, T075 |
| FR-806 | T074, T075 |
| FR-807 | T076, T077 |
| FR-808 | T076, T077 |
| FR-809 | T078, T079 |
| FR-810 | T078, T079 |
| FR-811 | T079 |
| FR-812 (scope) | T081 + checklists + quickstart §3 |
| FR-901 | T046, T047 |
| FR-902 | T046, T048 |
| FR-903 | T046, T049 |
| FR-904 | T050, T051 |
| FR-905 | T050, T051 |
| FR-906 | T050, T051 |
| FR-907 | T052, T053 |
| FR-908 | T052, T053 |
| FR-909 (scope) | T054 + checklists + quickstart §3 |
| FR-1001 | T055, T056 |
| FR-1002 | T055, T056 |
| FR-1003 | T055, T056 |
| FR-1004 | T057, T058 |
| FR-1005 | T057, T058 |
| FR-1006 | T059, T060 |
| FR-1007 (scope) | T061 + checklists + quickstart §3 |
| FR-1101 | T062, T063 |
| FR-1102 | T062, T063 |
| FR-1103 | T064, T065 |
| FR-1104 | T068, T069 |
| FR-1105 | T066, T067 |
| FR-1106 | T066, T067 |
| FR-1107 | T066, T067 |
| FR-1108 | T062, T063 |
| FR-1109 (scope) | T070 + checklists + quickstart §3 |
| FR-1201 | T082, T083 |
| FR-1202 | T083, T096 |
| FR-1203 | T085, T086 |
| FR-1204 | T085, T086, T087 |
| FR-1205 | T085, T086, T087 |
| FR-1206 | T085, T086 |
| FR-1207 | T088, T089 |
| FR-1208 | T090, T091 |
| FR-1209 | T092, T094 |
| FR-1210 | T092, T093 |
| FR-1211 | T092, T094, T095 |
| FR-1212 (scope) | T097 + checklists + quickstart §3 |
| FR-1301 | T098, T099 |
| FR-1302 | T098, T099 |
| FR-1303 | T100, T101 |
| FR-1304 | T100, T102 |
| FR-1305 | T103, T104 |
| FR-1306 | T103, T104 |
| FR-1307 | T103, T104 |
| FR-1308 | T105, T106, T107 |
| FR-1309 | T107 |
| FR-1310 (scope) | T109 + checklists + quickstart §3 |

### SC → test tasks

| SC | Test task(s) |
|---|---|
| SC-5.1 | T017 |
| SC-5.2 | T020 |
| SC-5.3 | T021 |
| SC-5.4 | T022 |
| SC-5.5 | T024 |
| SC-5.6 | T017, T029 |
| SC-6.1 | T031 |
| SC-6.2 | T034 |
| SC-6.3 | T036 |
| SC-7.1 | T039 |
| SC-7.2 | T041 |
| SC-7.3 | T043 |
| SC-8.1 | T071 |
| SC-8.2 | T074 |
| SC-8.3 | T076 |
| SC-8.4 | T078 |
| SC-9.1 | T046 |
| SC-9.2 | T050 |
| SC-9.3 | T052 |
| SC-10.1 | T055 |
| SC-10.2 | T057 |
| SC-10.3 | T059 |
| SC-11.1 | T062 |
| SC-11.2 | T064 |
| SC-11.3 | T066 |
| SC-11.4 | T068 |
| SC-12.1 | T082 |
| SC-12.2 | T085 |
| SC-12.3 | T088 |
| SC-12.4 | T090 |
| SC-12.5 | T092 |
| SC-13.1 | T098 |
| SC-13.2 | T100 |
| SC-13.3 | T103 |
| SC-13.4 | T105 |

### Analyze history

- **Round 1 (2026-11-27)**: 3 findings — (1) HIGH: `allowMetered` NOT NULL DEFAULT 1 made FR-1104's "only where set" unreachable (global rule dead); fixed to nullable with NULL = inherit, in spec FR-1104, contracts §7.4, data-model §1.1, plan Technical Context, tasks T013, and recorded as research Decision 2.11-3. (2) MEDIUM: plan.md Scale/Scope counts wrong — 94 FRs (actual 90) and 33 SCs (actual 35); fixed. (3) MEDIUM: no FR/SC → task traceability in tasks.md; fixed with the coverage tables above. T-number audit: T001–T113, no gaps, no duplicates, 0 checked.
- **Round 2 (2026-11-27, re-check)**: 1 finding — plan.md Technical Context still pointed at "research Decision 2.11-2" for the nullable `allowMetered` rule; fixed to Decision 2.11-3. Verified clean: all 90 FRs present in tasks.md (only FR-004/FR-013 absent — they are spec 007 cross-references, not 008 FRs), all 35 SCs present, every contracts § reference and every data-model § reference resolves, no `[NEEDS CLARIFICATION]` markers, no stale normative `allowMetered` default (remaining "DEFAULT 1" hits are rationale/history text describing the superseded design, plus the global `allow_metered_global` default-true settings key, which is correct), task-count table sums to 113. **Analyze passes with 0 open issues.**
