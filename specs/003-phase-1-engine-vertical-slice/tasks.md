---

description: "Task list template for feature implementation"
---

# Tasks: Phase 1 — Core Engine Vertical Slice

**Input**: Design documents from `/specs/003-phase-1-engine-vertical-slice/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Tests are included — the spec's success criteria (SC-001–SC-009) explicitly require test/harness/on-device evidence for every claim, and quickstart.md names the suites. Delta testing only: run only the suites the tasks name; never re-run unchanged suites.

**Traceability**: the full FR/SC → task map lives in `spec.md` ("Traceability (FR/SC → tasks)") — every FR (including the scope exclusions FR-044–FR-046, asserted by absence in T059/T062) and every SC (including SC-007, delivered by T056–T057) is carried by a named task.

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Path Conventions

- Android multi-module project at repository root: `core-network/`, `core-data/`, `core-engine/`, `core-runtime/`, `app/`, `harness/`
- Kotlin sources: `<module>/src/main/java/com/dreamsofts/neodm/<pkg>/`
- Unit tests: `<module>/src/test/java/com/dreamsofts/neodm/<pkg>/`
- All builds/tests run locally via the sandbox recipe ONLY (never push to GitHub, never run CI): `./sandbox/refresh-truststore.sh`, `./gradlew --stop` if the daemon lock blocks, then `./sandbox/run-build.sh <task...>` from `~/workspace/project-neo`
- Zero new dependencies (plan Decision 18): every task reuses the pinned version catalog (`gradle/libs.versions.toml`); any new dependency is out of scope

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Prove the verification instrument is green and the starting point is known before any Phase 1 code is written

- [x] T001 Verify the Phase 0.4 fault-injection harness is green before engine work starts by running `./sandbox/run-build.sh :harness:test` from `~/workspace/project-neo` (must pass; the Phase 0 baseline was 52/52 — record the actual passing count in the handoff. If it fails, stop and fix the harness first — it is the verification instrument for this phase)
- [x] T002 [P] Add the missing `redirect-loop` harness scenario (research Decision 2, plan §1.1) in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RedirectLoop.kt` (one Scenario definition: a redirect chain that loops / exceeds 20 hops) and register it in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [x] T003 [P] Add the `redirect-loop` entry to `harness/SCENARIOS.md` (one doc entry, per harness rules) so `ScenariosDocTest` stays green
- [x] T004 [P] Confirm the starting point: read the Phase 0 placeholder shells `core-network/src/main/java/com/dreamsofts/neodm/network/NetworkModule.kt`, `core-data/src/main/java/com/dreamsofts/neodm/data/DataModule.kt`, `core-engine/src/main/java/com/dreamsofts/neodm/engine/Engine.kt`, `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/RuntimeModule.kt` and `gradle/libs.versions.toml`, and record in the task handoff that Kotlin 2.4.21 / AGP 9.5.3 / KSP 2.3.12 / OkHttp 5.4.0 / Room 2.8.5 / Hilt 2.60.1 are pinned with zero new dependencies needed

**Checkpoint**: Harness green at the Phase 0 baseline (52/52), then green again including the new `redirect-loop` scenario after T002–T003 (record the new count — the suite grows by the scenario's tests, so no fixed total is asserted here); starting point confirmed — implementation can begin

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Room v1 schema (single source of truth), the pure-Kotlin state machine, and the `:core-runtime` observation skeleton — everything the engine depends on. No user story work can begin until this phase is complete.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

### Data model — Room v1 (`:core-data`, data-model.md, FR-011, FR-014)

- [x] T005 Create `DownloadEntity` in `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadEntity.kt` per data-model.md `downloads` table (all columns: url, finalUrl, referrer, cookieRef, userAgent, fileName, mimeType, totalBytes `Long?` 64-bit, etag strong-only, etagWeak diagnostics-only, lastModified, transferKind RANGE/STREAM, transport HTTP, status, priority default 0, categoryId/queueId/destination null in Phase 1, partPath, publishedUri, publishState NONE/PENDING_ENTRY/DONE, expectedHash validated `^[0-9a-f]{64}$` when non-null, actualHash, errorReason code-only, retryCount, nextRetryAt, downloadedBytes committed-only-after-fsync, sourceType DIRECT, createdAt/updatedAt; indices on `status` and `createdAt`)
- [x] T006 [P] Create `SegmentEntity` in `core-data/src/main/java/com/dreamsofts/neodm/data/SegmentEntity.kt` per data-model.md `segments` table (downloadId FK → downloads.id CASCADE delete, segmentIndex 0, startByte 0, endByte `totalBytes - 1` when known else null, downloadedBytes committed-only-after-fsync, state PENDING/RUNNING/DONE/FAILED; exactly one segment per download in Phase 1)
- [x] T007 [P] Create `HealLogEntity` in `core-data/src/main/java/com/dreamsofts/neodm/data/HealLogEntity.kt` per data-model.md `heal_log` table (ts, module, event, action, outcome; ring buffer newest 500 rows; no URLs/tokens/cookies in any column — redaction is a write-path rule)
- [x] T008 Create DAOs in `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadDao.kt`, `core-data/src/main/java/com/dreamsofts/neodm/data/SegmentDao.kt`, `core-data/src/main/java/com/dreamsofts/neodm/data/HealLogDao.kt` (Flow + suspend queries; HealLogDao deletes rows beyond the newest 500 on insert; checkpoint writes update `downloads.downloadedBytes` + `segments.downloadedBytes` in one Room transaction)
- [x] T009 Create `NeoDMDatabase` in `core-data/src/main/java/com/dreamsofts/neodm/data/NeoDMDatabase.kt` (RoomDatabase schema v1, first real schema, no migration, `exportSchema = true`, schema JSON committed under `core-data/schemas/`, entities downloads/segments/heal_log)
- [x] T010 Create `DownloadRepository` in `core-data/src/main/java/com/dreamsofts/neodm/data/DownloadRepository.kt` (repositories over the DAOs, Flow + suspend, single source of truth for download state; no sidecar state file — FR-014)
- [x] T011 Replace the placeholder object in `core-data/src/main/java/com/dreamsofts/neodm/data/DataModule.kt` (the Phase 0 placeholder verified on disk by T004 — there is no `di/` sub-path) with Hilt bindings for the database, DAOs, and repositories; the placeholder object is deleted/replaced by this task, not left beside the real bindings
- [x] T012 Verify the first KSP/Room build compiles (research Decision 14 — a failure here is a Phase 1 blocker, not an end-of-phase surprise) by running `./sandbox/run-build.sh :core-data:assembleDebug` from `~/workspace/project-neo` (must succeed; treat any KSP failure as blocking before continuing to T013)

### State machine (`:core-engine`, data-model.md, FR-012–FR-013)

- [x] T013 Create the pure-Kotlin transition table in `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadStateMachine.kt` (all 14 states QUEUED, PROBING, RUNNING, PAUSED, WAITING_NETWORK, WAITING_LIMIT, REFRESHING_LINK, ERROR, RETRY_WAIT, VERIFYING, PUBLISHING, COMPLETED, FAILED, CANCELLED; exact transition table from data-model.md including the dormant WAITING_*/REFRESHING_LINK rows; every status change also updates `updatedAt`; invalid transitions are rejected, never silently accepted)
- [x] T014 [P] Write state-machine unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/DownloadStateMachineTest.kt` (every valid pair allowed, every invalid pair rejected, dormant states exist in the table; verify with `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*DownloadStateMachineTest*"`)

### Runtime skeleton (`:core-runtime`, contracts/health.md, FR-039)

- [x] T015 Create the runtime skeleton in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/ModuleDescriptor.kt`, `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/ModuleRegistry.kt`, `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/HealthBus.kt` (`StateFlow<Map<String, HealthReport>>`, report for an unknown module id is ignored and logged, reporting never throws), `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/DeviceProfile.kt` (LOW/MID/HIGH tier from `isLowRamDevice()`/memoryClass/total RAM/CPU cores; checkpoint interval LOW 3000 ms / MID 2000 ms / HIGH 1000–2000 ms; tier only in Phase 1), `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/HealLog.kt` (redacted ring-buffer writer), and wire them by replacing the placeholder object in `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/RuntimeModule.kt` (the Phase 0 placeholder verified on disk by T004 — there is no `di/` sub-path; the placeholder object is deleted/replaced by this task) — observe-only, no Supervisor/Doctor/Safe Mode (FR-041)
- [x] T016 [P] Write runtime unit tests in `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/RuntimeTest.kt` (tier mapping, HealthBus report/observe, HealLog ring bound of 500; verify with `./sandbox/run-build.sh :core-runtime:testDebugUnitTest --tests "*RuntimeTest*"`)

### Foundational verification

- [x] T017 Write data-layer tests in `core-data/src/test/java/com/dreamsofts/neodm/data/DataTest.kt` (Room schema v1 export exists under `core-data/schemas/`, DAO round-trips for downloads/segments/heal_log, write validation: `totalBytes >= 0` when non-null, expectedHash `^[0-9a-f]{64}$`, fileName non-empty with no `/` or `\`, `downloadedBytes <= totalBytes` when known; verify with `./sandbox/run-build.sh :core-data:testDebugUnitTest --tests "*DataTest*"`)

**Checkpoint**: Foundation ready — `:core-data` compiles (KSP proven), state machine + runtime skeleton tested; user story implementation can now begin

---

## Phase 3: User Story 1 - Probe a URL and learn the truth about it (Priority: P1) 🎯 MVP

**Goal**: The probe discovers real size, proven range support, safe-resume validators, and a safe file name — GET Range 0-0 first, never trusting HEAD alone (FR-001–FR-010, FR-029)

**Independent Test**: Run the probe against harness scenarios (range-supporting, no-range, HEAD=405, weak-ETag, chunked/unknown-length, redirect chain incl. cross-host, `text/html` trap, path-traversal `Content-Disposition`) and check each probe result against the documented expected result (spec US-1, quickstart V1 / SC-005)

### Tests for User Story 1

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [x] T018 [P] [US1] Write probe unit tests in `core-network/src/test/java/com/dreamsofts/neodm/network/ProbeTest.kt` covering `ContentDisposition` RFC 5987 parsing (`filename*=` charset + percent-decoding, `filename=` fallback, missing name → URL last segment → `download` fallback), `FileNameSanitizer` (traversal `../`, absolute paths, separators, control chars, reserved names, 255 UTF-8 byte cap preserving the extension, UTF-8 boundary), redirect-loop >20 hops → `TOO_MANY_REDIRECTS`, cross-host credential stripping, `text/html` trap flag, and ≥4 GiB sizes exact as `Long` — verify they FAIL before T019–T022 exist, then pass with `./sandbox/run-build.sh :core-network:testDebugUnitTest --tests "*ProbeTest*"`

### Implementation for User Story 1

- [x] T019 [P] [US1] Create `ProbeClient` interface + `ProbeResult`/`RedirectHop` value types in `core-network/src/main/java/com/dreamsofts/neodm/network/ProbeClient.kt` per `contracts/probe.md` (probe never throws for HTTP-level outcomes — failures are in `ProbeResult.failureReason`)
- [x] T020 [P] [US1] Create the RFC 5987 `Content-Disposition` parser (pure Kotlin) in `core-network/src/main/java/com/dreamsofts/neodm/network/ContentDisposition.kt` (`filename*=` charset + percent-decoding, `filename=` fallback)
- [x] T021 [P] [US1] Create the file-name sanitizer in `core-network/src/main/java/com/dreamsofts/neodm/network/FileNameSanitizer.kt` (remove `../`, absolute paths, separators, control chars, reserved names; cap at 255 UTF-8 bytes truncating the base name while preserving the extension; a server-supplied name is never used directly as a path — FR-006). Pure sanitization only: the sanitizer ships **no** collision helper — collision resolution is the Publisher's job at publish time (T031, FR-006/FR-019)
- [x] T022 [US1] Implement `OkHttpProbeClient` in `core-network/src/main/java/com/dreamsofts/neodm/network/OkHttpProbeClient.kt` (GET + `Range: bytes=0-0` + `Accept-Encoding: identity` first, HEAD only as fallback, body never read beyond the first byte; manual redirect loop max 20 hops with trail recorded, 21st hop or repeated URL → `TOO_MANY_REDIRECTS`, cross-host hops drop Authorization/Cookie; size from `Content-Range: bytes 0-0/TOTAL` on 206, 200 to ranged GET → `rangeSupported = false` stream mode with size from `Content-Length` when present else null; strong ETag → `etag`, `W/` ETag → `etagWeak` only, Last-Modified verbatim; `Content-Type: text/html` → `isTrap = true`; self-signed/invalid TLS → `TLS_ERROR` with the default `X509TrustManager`, no custom trust manager; probe connect/read timeout 10 s)
- [x] T023 [US1] Create the HTTP/1.1-only download client factory in `core-network/src/main/java/com/dreamsofts/neodm/network/DownloadHttpClient.kt` (`protocols = [HTTP_1_1]` only, no OkHttp retry — the engine owns retry; `Accept-Encoding: identity` on every ranged request, FR-022)
- [x] T024 [US1] Replace the placeholder object in `core-network/src/main/java/com/dreamsofts/neodm/network/NetworkModule.kt` (the Phase 0 placeholder verified on disk by T004 — there is no `di/` sub-path) with Hilt bindings for the two OkHttp clients (probe client with default protocols, download client HTTP/1.1-only); the placeholder object is deleted/replaced by this task, not left beside the real bindings
- [x] T025 [US1] Write harness-backed probe tests in `core-network/src/test/java/com/dreamsofts/neodm/network/ProbeHarnessTest.kt` asserting the probe against live harness scenarios `range-ok`, `no-range`, `head-405`, `weak-etag`, `chunked`, `range-200`, `redirect-chain`, and the new `redirect-loop` (each result matches spec US-1's expected result; harness must be running per quickstart.md); verify with `./sandbox/run-build.sh :core-network:testDebugUnitTest --tests "*ProbeHarnessTest*"`
- [x] T026 [US1] Verify the probe module builds and its suites pass with `./sandbox/run-build.sh :core-network:assembleDebug :core-network:testDebugUnitTest` (quickstart V1 / SC-005 green)

---

## Phase 4: User Story 2 - One file downloads end to end and appears in Downloads (Priority: P1) 🎯 MVP

**Goal**: A 100 MB+ file downloads through one HTTP/1.1 connection into a private `.part` file, verifies, and publishes into the public `Download/` folder where other apps can see it (FR-016–FR-023)

**Independent Test**: On a real phone, download a 100 MB+ file from the harness (or a known-good server), kill the app mid-download, reopen it, let it finish, and check the published file in `Download/` with a matching hash (spec US-2, quickstart V2/V3 / SC-001/SC-002)

### Implementation for User Story 2

- [x] T027 [US2] Create the engine public surface in `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadEngine.kt` per `contracts/download-engine.md` (`enqueue`/`pause`/`resume`/`cancel`, `observe(id)` / `observeAll()` Flows, `EnqueueRequest` with optional 64-char lowercase hex SHA-256 `expectedHash`, `DownloadEvent` StateChanged/Progress/Completed/Failed — `totalBytes == null` shows bytes only, never a fabricated percentage; engine never imports UI, never calls the browser/extractor)
- [x] T028 [P] [US2] Create the injected contracts (interfaces only, no implementors in Phase 1) in `core-engine/src/main/java/com/dreamsofts/neodm/engine/LinkRefresher.kt` (`refresh(downloadId): String?`, nullable injection — null means a 410/expired link fails `LINK_EXPIRED`) and `core-engine/src/main/java/com/dreamsofts/neodm/engine/ExecutionHost.kt` (`start()`/`stop()`; Phase 1 binding is the dataSync foreground service)
- [x] T029 [US2] Create `SegmentWriter` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/SegmentWriter.kt` (positional `FileChannel` writes at the correct offset; durability ordering FR-035: bytes → `FileChannel.force(false)` (fsync) → only then the Room `downloadedBytes` commit; the reverse order must not occur)
- [x] T030 [US2] Create `SpacePreflight` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/SpacePreflight.kt` (StatFs + `StorageManager.allocateBytes` reservation covering file size + publish copy ≈ 2× the file; insufficient space → download does not start, clear out-of-space reason; unknown-length downloads skip the size-based preflight and a disk-full mid-download pauses with a clear out-of-space reason instead of failing — FR-018)
- [x] T031 [US2] Create `Publisher` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Publisher.kt` (single-pass verify + publish, research Decision 11: read the `.part` file while computing streaming SHA-256 and simultaneously writing to a MediaStore `Download/` entry created with `IS_PENDING`; pass criterion per FR-019 — expected hash supplied → SHA-256 must equal it, none supplied → bytes copied must equal the declared size (or a clean copy when the size is unknown); on hash match finalize the entry (COMPLETED), on mismatch delete the entry and FAIL with a clear reason; `.part` kept until publishing is verified; **the Publisher is the single owner of whole-file SHA-256 verification and of collision resolution** — name collision → `name (1).ext` against the actual `Download/` contents and the final name written back to the record)
- [x] T032 [US2] Implement the single-connection worker in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (`enqueue` probes first — failed probe (trap, too many redirects, TLS error) creates no RUNNING download, row is FAILED with the probe's reason, malformed URL → `IllegalArgumentException` before any I/O; one HTTP/1.1 connection, `Accept-Encoding: identity`; progress events conflated to checkpoint cadence, never per buffer write; `pause` returns only after the offset is fsynced and the Room checkpoint is committed; pausing a non-RUNNING download is a no-op; `cancel` stops the worker, deletes the `.part` and any pending MediaStore entry, row becomes CANCELLED)
- [x] T033 [US2] Create `Recovery` in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Recovery.kt` (startup reconcile: RUNNING rows re-read from Room and treated as PAUSED until `.part` + validators are checked; VERIFYING/PUBLISHING rows go through the publish-recovery rule — resume/complete the publish or clean up the leftover pending entry, never a visible half-file, never a double publish; orphan pending public entries cleaned up on startup; `.part` trust rule: trusted bytes = `min(file.length(), downloadedBytes)`, clamp down and re-download the difference; RETRY_WAIT rows keep `nextRetryAt`)
- [x] T034 [US2] Wire the engine in `core-engine/src/main/java/com/dreamsofts/neodm/engine/di/EngineModule.kt` (Hilt: `DownloadEngine` → `EngineImpl`, nullable `LinkRefresher`, `ExecutionHost` binding) and delete/replace the Phase 0 placeholder object in `core-engine/src/main/java/com/dreamsofts/neodm/engine/Engine.kt` (verified on disk by T004) so no placeholder shell remains beside the real wiring
- [x] T035 [US2] Create the minimal dataSync foreground service in `app/src/main/java/com/dreamsofts/neodm/service/DownloadService.kt` (started from the debug activity; implements `onTimeout` → checkpoint + clean stop for the Android 15 dataSync 6 h cap) and declare it with `FOREGROUND_SERVICE_DATA_SYNC` in `app/src/main/AndroidManifest.xml` (FR-021)
- [x] T036 [US2] Create the debug download trigger screen in `app/src/main/java/com/dreamsofts/neodm/debug/DebugDownloadScreen.kt` (URL text field + Start / Pause / Resume / Cancel controls + live status/progress readout; existing `NeoDMTheme` + `design-tokens.md` cream/ink/`#F2501B`, Geist, 8-segment progress — no new UI library, no user-facing screens beyond this trigger and the Health screen, FR-043)
- [x] T037 [US2] Write engine harness tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` against live harness scenarios `range-ok`, `slow` (256 KiB/s must complete — slow ≠ stall), `gzip-range` (`Accept-Encoding: identity` proven), `chunked` (stream mode, bytes progress, no %), `truncated-body` (short read never completes — FR-019 size check); verify with `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*EngineHarnessTest*"`
- [ ] T038 [US2] Run the on-device end-to-end check (quickstart V2 / SC-001): debug trigger → 100 MB+ file from the harness on a real phone → file appears in `Download/` visible to Files/gallery, hash matches `DeterministicBytes.sha256`; record the run (device, file, hash, harness log) for the proof report — if no real phone is available, record the row **open** in proof.md, never claim it on emulator evidence

---

## Phase 5: User Story 3 - Pause and resume without re-downloading or corrupting (Priority: P1)

**Goal**: Resume continues from the saved offset when server and file are unchanged, and restarts cleanly (never splicing two versions) when the file changed (FR-024–FR-028, FR-030, FR-034–FR-038)

**Independent Test**: Against the harness: pause → resume on an unchanged file (hash matches, no byte range fetched twice per `/__harness/log`); pause → resume after the harness changes the file mid-download (ETag changes) — restarts from zero, final hash matches the new file; out-of-range offset → clean 416 handling (spec US-3, quickstart V4/V5 / SC-003/SC-004)

### Implementation for User Story 3

- [x] T039 [US3] Implement safe resume in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (resume re-probes and compares ETag/Last-Modified before any byte is written; on validator mismatch refuse to splice and restart from zero with reason `FILE_CHANGED` — FR-025/FR-030; resume sends `Range` + `If-Range` using the strong ETag when available, otherwise Last-Modified; if neither validator exists resume is reported unsafe and the download restarts with reason `RESUME_UNSAFE_NO_VALIDATOR` — FR-028; `resume` on a COMPLETED/FAILED/CANCELLED row is a no-op)
- [x] T040 [US3] Implement 200/416 resume handling in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (206 → check the `Content-Range` start offset against the saved offset before writing continues; 200 to a ranged resume → discard the partial file and restart from zero — FR-026; 416 → clear reason (re-probe / restart), no retry loop, no crash — FR-027)
- [x] T041 [US3] Implement tier-cadence checkpointing in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` using `DeviceProfile` from `:core-runtime` (checkpoints on segment completion plus throttled periodic flush — at most every 3 s LOW / 2 s MID / 1–2 s HIGH or every few MB, one batched Room transaction, never per buffer write — FR-036; live progress in memory only, the stored record holds checkpointed progress). Whole-file SHA-256 verification is **not** restated here — the Publisher owns it (T031, FR-019/FR-038); this task only calls it.

### Tests for User Story 3

- [x] T042 [P] [US3] Write resume unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeTest.kt` (validator-match resume path, validator-mismatch restart, 200-to-range restart, 416 handling, no-validator restart, durability ordering force-before-commit, checkpoint cadence by tier; verify with `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*ResumeTest*"`)
- [x] T043 [US3] Write harness-backed resume tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ResumeHarnessTest.kt` against live harness scenarios `dropped-connection`, `reset-connection`, `mid-download-change` (ETag flip → restart, never splice), `weak-etag` (weak ETag never validates resume), `range-200`, `out-of-range-416` (assert the harness request log `/__harness/log` shows no byte range fetched twice on unchanged-file resume); verify with `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*ResumeHarnessTest*"`
- [ ] T044 [US3] Run the on-device kill test (quickstart V3 / SC-002): kill the app mid-download on a real phone, reopen, let it finish — state from Room, **0 bytes re-downloaded** after process kill, hash matches; plus the manual Wi-Fi → mobile switch check (harness `wifi-mobile-switch` procedure: download halfway → Wi-Fi off → the download must **not FAIL** — it surfaces as ERROR → RETRY_WAIT → RUNNING and resumes over mobile from the durable offset. Restated per spec clarification: Phase 1 has no network callbacks, so **no PAUSED state is asserted** — a Wi-Fi drop cannot pause in this phase, only retry-from-offset); record both runs for the proof report — if no real phone is available, record the rows **open** in proof.md

---

## Phase 6: User Story 4 - Failures are classified, retried only when retrying is sane (Priority: P2)

**Goal**: Timeouts, 5xx and 429 are retried with backoff honouring `Retry-After`; 404 and the other never-retry classes fail at once with a clear reason; a stalled connection is dropped and its work re-queued from its offset (FR-031–FR-033)

**Independent Test**: Against the harness: 429 + `Retry-After`, 503, connection drop, truncated body, and 404 scenarios — observe the retry/wait/fail decision and the recorded reason for each (spec US-4, quickstart V6 / SC-006)

### Implementation for User Story 4

- [x] T045 [US4] Create the error taxonomy in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt` (retryable: timeouts, resets, 408, 429, 5xx except 507; never-retry: 400/401/403/404/405/410/413/415/422/451/507 — exactly the FR-031 lists as confirmed by Analyze repair round 1, 2026-11-26; never-retry surfaces its reason with no retry; 410 with no `LinkRefresher` → FAILED `LINK_EXPIRED`; local device disk-full (ENOSPC) is a pause with `OUT_OF_SPACE` per FR-018, not a taxonomy class — it must not be classified as server 507)
- [x] T046 [US4] Implement the retry policy in `core-engine/src/main/java/com/dreamsofts/neodm/engine/ErrorClassifier.kt` (same file as T045: `Retry-After` honoured on 429 **and** 503, capped at 300 s; other retryable failures use exponential backoff starting at 2 s, doubling each attempt, capped at 60 s, with ±25% jitter; at most 5 retry attempts per failure episode — a stall re-queue counts as one attempt — then the download goes FAILED with the recorded reason, no infinite loop; failed downloads wait before retrying via `nextRetryAt`, never a tight loop — FR-031/FR-032; engine follows ERROR → RETRY_WAIT → RUNNING, never the dormant WAITING_NETWORK path)
- [x] T047 [US4] Create the stall watchdog in `core-engine/src/main/java/com/dreamsofts/neodm/engine/StallWatchdog.kt` (no bytes received for more than 20 s on an open connection → drop the connection and re-queue the unfinished work from its offset — FR-033; a slow 256 KiB/s connection must NOT trip it)
- [x] T048 [US4] Wire taxonomy + retry + watchdog into the worker in `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (classify every failure, record `errorReason` + `retryCount` + `nextRetryAt` on the Room row, honour the 5-attempt cap; a test asserts the engine works with a null `LinkRefresher`)

### Tests for User Story 4

- [x] T049 [P] [US4] Write taxonomy/retry unit tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ErrorClassifierTest.kt` (every status code's class — including 408 retryable and 410/507 never-retry per FR-031, `Retry-After` cap 300 s, backoff 2 s → 60 s with ±25% jitter, 5-attempt cap, stall threshold 20 s; verify with `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*ErrorClassifierTest*"`)
- [x] T050 [US4] Write harness-backed error tests in `core-engine/src/test/java/com/dreamsofts/neodm/engine/ErrorHarnessTest.kt` against live harness scenarios `rate-limited-429` (waits ≥ `Retry-After`, capped 300 s), `unavailable-503`, `dropped-connection` (stall re-queue from offset), `truncated-body`, `disk-full` (507 → never-retry), `signed-url-expiry` (410 → FAILED `LINK_EXPIRED`, no retry), and a 404 case (fails at once, no retry); verify with `./sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*ErrorHarnessTest*"`

---

## Phase 7: User Story 5 - The engine reports its health and survives its own faults (Priority: P2)

**Goal**: Health (OK/DEGRADED/FAILED) is visible on the debug Health screen; an injected engine fault is reported on the health channel and does not crash the app — observation only, no repair (FR-039–FR-042)

**Independent Test**: Force an exception inside the engine (e.g. make the `.part` file unopenable), observe FAILED/DEGRADED on the health channel, confirm the app does not crash; check the engine's module descriptor is registered (spec US-5, quickstart V7 / SC-008)

### Implementation for User Story 5

- [x] T051 [US5] Register module descriptors at app start in `app/src/main/java/com/dreamsofts/neodm/NeoDMApplication.kt` (engine descriptor `core-engine`, `safeModeEligible = true`, recovery policy declared but not enforced — Phase 2.12 owns enforcement; descriptor registered before the first download can start)
- [x] T052 [US5] Report engine health from `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (OK while running normally; a `.part`/database-open failure or worker exception reports FAILED/DEGRADED + reason on the `HealthBus` and must NOT crash the app — FR-040; reporting health never throws; health events also written to the `heal_log` ring buffer with redaction)
- [x] T053 [US5] Create debug-only fault-injection hooks in `core-runtime/src/debug/java/com/dreamsofts/neodm/runtime/FaultInjector.kt` (debug source set ONLY: fail `.part` open, fail DB open, throw inside the worker — the three hooks SC-008 drives; release builds contain no injector code)
- [x] T054 [US5] Create the debug Health screen in `app/src/main/java/com/dreamsofts/neodm/debug/HealthScreen.kt` (reads `HealthBus.observe()`, shows each registered module + health + reason and the device tier; existing `NeoDMTheme` + tokens) and host both debug screens in the NavHost in `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt` (official Compose Navigation, Navigation-Compose 2.10.2)

### Tests for User Story 5

- [x] T055 [P] [US5] Write health tests in `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/HealthTest.kt` and `app/src/test/java/com/dreamsofts/neodm/HealthScreenTest.kt` (injected fault → FAILED/DEGRADED + reason, app alive; engine descriptor registered; tier reported; release source set contains no `FaultInjector` reference — verify by inspection at review; verify unit tests with `./sandbox/run-build.sh :core-runtime:testDebugUnitTest :app:testDebugUnitTest`)

---

## Phase 8: User Story 6 - The proof gate: evidence, not claims (Priority: P1)

**Goal**: One proof report lets a reviewer see, from test results, harness logs, on-device runs and hash matches, that the whole slice works — Phase 2 does not open until this gate passes (FR-023, SC-001–SC-009)

**Independent Test**: The proof report exists, cites the test/harness/on-device evidence listed in SC-001–SC-008, and passes parent review

- [ ] T056 [US6] Run the 1 GiB publish benchmark (FR-023, quickstart manual check 3): start the harness with `./gradlew :harness:run --args="--host 0.0.0.0 --file-size 1GiB"` (1 GiB deterministic stream, hash precomputed from the pattern — no 1 GiB fixture stored on phone or host), download it on a real phone, record the `.part` → publish copy time + throughput and, if feasible, the direct-MediaStore-FD random-write speed comparison; the numbers are data for a later decision and change no Phase 1 behavior
- [x] T057 [US6] Write the proof report in `specs/003-phase-1-engine-vertical-slice/proof.md` (test results, on-device run details, file-hash matches for the vertical slice, 1 GiB benchmark numbers from T056, quickstart V1–V9 rows; every "done" statement cites a test, a harness run, or an on-device check — SC-009; gaps recorded as open, never claimed: no-phone rows, `redirect-loop` if it slipped to unit-test-only, true disk-full preflight if untested on-device) — this task is the SC-007 deliverable
- [x] T058 [US6] Verify the gate: run the full delta verification `./sandbox/run-build.sh :core-data:assembleDebug :core-network:assembleDebug :core-engine:assembleDebug :core-runtime:assembleDebug :app:assembleDebug`, `./sandbox/run-build.sh :core-network:testDebugUnitTest :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-runtime:testDebugUnitTest :app:testDebugUnitTest`, `./sandbox/run-build.sh :app:lintDebug` (0 errors), and `./sandbox/run-build.sh :harness:test` (green before engine tests) — record all outputs in proof.md; Phase 2 does not open until the parent review of proof.md passes

---

## Phase 9: Polish & Cross-Cutting Concerns

**Purpose**: Module boundaries, lint, design gates, and the final delta verification pass

- [x] T059 Update/extend the architecture boundary test in `app/src/test/java/com/dreamsofts/neodm/ArchitectureTest.kt` (engine never imports UI; `:core-network` never writes the DB; `:core-data` never does network; engine never calls browser/extractor; verify with `./sandbox/run-build.sh :app:testDebugUnitTest --tests "*ArchitectureTest*"`). The same test asserts the scope exclusions FR-044/FR-045/FR-046 by absence: no multi-connection/parallel-worker code, no NIA toggle or adaptive-intelligence code (no BBR pacing, no per-host predictive profiles, no content-aware priority, no thermal/battery shaping), and no dependency from the engine on browser/extractor/torrent/MCP/automation packages
- [x] T060 Run the Hallmark pre-delivery inspection gate (sloplint + Floor checklist) on the two debug screens `app/src/main/java/com/dreamsofts/neodm/debug/DebugDownloadScreen.kt` and `app/src/main/java/com/dreamsofts/neodm/debug/HealthScreen.kt` (Hallmark is the inspection gate, never the design authority; UI/UX Pro Max governs polish; record the result in proof.md — do not chase linter scores at the product's expense)
- [x] T061 Run lint with `./sandbox/run-build.sh :app:lintDebug` (must be 0 errors; warnings recorded in proof.md, not hidden)
- [x] T062 Final delta verification: re-run only the suites named by the tasks that changed in this phase (per the owner's delta-testing rule) plus `:harness:test`; confirm no GitHub push and no CI run happened at any point in this phase (owner local-first rule: all phases 0–9 complete locally first)

---

## Dependencies & Story Completion Order

```
Setup (T001–T004)
  └─> Foundational (T005–T017): Room v1 + state machine + runtime skeleton
        ├─> US1 Probe (T018–T026) ──────────────┐
        │      (probe correctness is the          │
        │       foundation for everything)       │
        ├─> US2 End-to-end (T027–T038) ─────────┤ depends on US1 (enqueue probes first)
        │      (vertical slice; MVP together     │
        │       with US1)                        │
        ├─> US3 Pause/resume (T039–T044) ───────┤ depends on US2 (worker + Recovery)
        ├─> US4 Taxonomy/retry (T045–T050) ─────┤ depends on US2 (worker wiring); independent of US3
        ├─> US5 Health (T051–T055) ─────────────┤ depends on Foundational (HealthBus) + US2 (engine reporting)
        └─> US6 Proof gate (T056–T058) ─────────┘ depends on ALL stories (no new code)
              └─> Polish (T059–T062)
```

Story order follows spec priority (US1/US2/US3/US6 = P1, US4/US5 = P2). US3 and US4 are independent of each other (both build on US2's worker) and may run in parallel once US2 is done; US5 needs only the Foundational runtime skeleton plus the US2 engine to report from.

## Parallel Execution Examples

**Foundational (after T012 KSP proof)** — different files, no dependencies between them:
- T006 `SegmentEntity.kt` + T007 `HealLogEntity.kt` + T016 runtime unit tests can run in parallel with T013 state machine (T014 tests depend on T013)

**US1 (after T019–T021 interfaces/types exist)**:
- T020 `ContentDisposition.kt` + T021 `FileNameSanitizer.kt` in parallel; T022 `OkHttpProbeClient.kt` depends on both

**US3 vs US4 (after US2 done)**:
- US3 lane (T039–T044) and US4 lane (T045–T050) touch different files (`EngineImpl.kt` resume paths vs `ErrorClassifier.kt`/`StallWatchdog.kt`) — run in parallel, then merge at T048's worker wiring (T048 is in US4; if US3 lands first, re-verify `EngineImpl.kt` compiles with both lanes' changes before T058)

## Implementation Strategy

1. **MVP first**: US1 (probe) + US2 (end-to-end) is the minimum provable slice — one file probed, downloaded, published, hash-matched. Ship nothing else until that is green on the harness.
2. **KSP first**: `:core-data` compiles (T012) before any engine work — the first Room build in this project is the known blocker risk.
3. **Incremental delivery**: US3 (resume) → US4 (taxonomy) → US5 (health) each land on the proven US2 worker; US6 (proof) writes no code and gates Phase 2.
4. **Scope guard**: No multi-connection, no NIA adaptive intelligence, no browser/extractor/torrent/MCP, no user-facing screens beyond the two debug screens, no Supervisor/Doctor/Safe Mode (FR-041–FR-046). Anything in that list found during implementation is a scope violation to flag, not to build.
5. **Verification discipline**: every task names its verification (sandbox Gradle command, harness scenario, or on-device check); on-device rows with no phone stay **open** in proof.md — the gate never passes on emulator claims.
