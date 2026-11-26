# Tasks: Fault-Injection Harness

**Input**: Design documents from `/specs/002-fault-injection-harness/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/http-api.md, quickstart.md

**Tests**: Tests ARE requested — plan §7 requires one contract test per scenario, a resumability test, a log-API test, a range-parser unit test, and a registry↔`SCENARIOS.md` consistency test, all in `:harness` (`./gradlew :harness:test` in CI). Test tasks are written first within each story phase.

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

**Hard rules for the Implement team** (from the project brief, non-negotiable):
- Android only applies to the app; the harness is the plan's explicit JVM dev tool (plan §0.4) living in top-level `harness/`, never compiled into the app (FR-013/FR-016). No app module may depend on `:harness`.
- Research first, never guess — source every external fact; the two spikes (S-1, S-2) are explicit, time-boxed, and recorded before scenario code commits to a path.
- Library-first UI does not apply here (no app UI in this feature); UI/UX Pro Max / Hallmark gates do not apply to this CLI tool.
- **Gradle cannot run on this VM** (verified: Java loopback traffic corrupted, Java HTTPS through proxy fails) — **never run `./gradlew` locally**; verify statically only (files exist, syntax reviewed, version pins consistent) and leave build/test verification to GitHub Actions CI. Report `buildOk` honestly as false when no build ran.
- Delta testing only — nothing outside `:harness` is re-tested for this feature.
- No mock data in tests — real server, real HTTP. Clean-room own code only (no Mister code/text/assets).

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Path Conventions

- Repo root: `/home/hatch/workspace/project-neo`
- Harness module: `harness/` (top-level, own Gradle module `:harness`)
- Harness sources: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/`
- Harness tests: `harness/src/test/kotlin/com/dreamsofts/neodm/harness/`
- Docs: `harness/SCENARIOS.md`, `harness/README.md`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Register the `:harness` JVM module in the root Gradle build with pinned dependencies

- [X] T001 Add `include(":harness")` to `settings.gradle.kts` (after the existing `include(":app")` / feature-module lines)
- [X] T002 [P] Add version pins and library entries to `gradle/libs.versions.toml`: Ktor 3.6.0 (`ktor-server-core`, `ktor-server-netty`, `ktor-network-tls-certificates`), `netty-tcnative-boringssl-static` with OS-detected classifier but NO version pin — its version follows Ktor's Netty transitively (research.md Decision 7); pin its version explicitly only if CI shows a mismatch, Clikt 5.1.0 (OkHttp 5.5.1 and JUnit 4.13.2 already in the catalog — reuse them, do not re-pin)
- [X] T003 [P] Create `harness/build.gradle.kts` with `kotlin("jvm")` + `application` plugins, JVM toolchain 17, Kotlin 2.4.21 / Gradle 9.9.2 pins matching the 001 scaffold, a `run` task, main dependencies (Ktor, Netty tcnative with no version pin — version follows Ktor's Netty transitively, per T002 — Clikt) and test dependencies (OkHttp, JUnit 4)
- [X] T004 [P] Create the `harness/` directory skeleton: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/` and `harness/src/test/kotlin/com/dreamsofts/neodm/harness/`

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Spikes with named fallbacks, then the shared core every scenario depends on (bytes, ranges, log, config, registry)

**⚠️ CRITICAL**: No user story work can begin until this phase is complete. The spikes (T005, T006) come first and their outcomes are recorded before any scenario code commits to a path.

- [X] T005 Spike S-1 — HTTP/2-only via Ktor config: force the h2-only listener's ALPN to offer only `h2`; probe that an HTTP/1.1-only TLS client fails and an HTTP/2 client succeeds; record the outcome in `specs/002-fault-injection-harness/research.md` under a new "Spike outcomes" section (time-box ≤ half a day; fallback if it fails: raw-Netty h2-only listener sharing `ScenarioRegistry` + `RequestLog`)
- [X] T006 Spike S-2 — TCP RST via the Netty channel: reach the channel for one request (pipeline hook → SO_LINGER 0 → close); probe that the client observes `Connection reset` and the log shows partial bytes; record the outcome in `specs/002-fault-injection-harness/research.md` under "Spike outcomes" (time-box ≤ half a day; fallback: abrupt close with unread data in the receive buffer so the OS sends RST; if neither reproduces, report the gap honestly — never ship a FIN labeled "reset")
- [X] T007 [P] Implement deterministic byte generator in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/DeterministicBytes.kt`: byte at offset `i` is `(i and 0xFF).toByte()`, streamed in 8 KiB chunks (no 10 MiB allocation, no disk file); `sha256(size)` computes the expected hash without downloading (FR-006); generation 2 uses `((i + 1) and 0xFF).toByte()` for the mid-download-change flip (data-model.md §3)
- [X] T008 [P] Implement RFC 9110 single-range parsing in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/RangeSupport.kt`: parse `Range` (incl. suffix and open-ended forms) and `If-Range`; strong ETag `"<size>-<generation>"`, weak ETag `W/"<size>-<generation>"` ignored for `If-Range` (→ 200 full); out-of-range → 416 + `Content-Range: bytes */<size>`
- [X] T009 [P] Implement in-memory request log in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/RequestLog.kt`: `ConcurrentLinkedQueue<LogEntry>`, cap 100,000 entries (oldest dropped), monotonic `sequence` from 1 (`AtomicLong`), JSON rendering of entries (`sequence`, `timestamp` ISO-8601 UTC, `method`, `path`, `range` or null, `status`, `bytesServed`, `scenario` or null); redact the `sig` query value in `path` as `sig=<redacted>` (data-model.md §4)
- [X] T010 [P] Implement per-run parameters in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessConfig.kt`: `host` (`0.0.0.0`), `httpPort` (18080), `httpsPort` (18443), `h2Port` (18444), `fileSize` (10 MiB, accepts `10485760` or `10MiB`), `faultOffset` (50% of fileSize, accepts percent or byte count), `slowRate` (256 KiB/s), `connectionLimit` (2), `signedUrlTtl` (30 s), `retryAfter` (5 s), `keystorePath` (generated), `certOut` (`harness-cert.pem`); startup validation — ports 0–65535 and distinct among non-zero ports (port 0 = OS-assigned ephemeral, for tests — the actual port is read back from `server.urls`; the CLI defaults are the fixed ports 18080/18443/18444), `fileSize > 0`, `faultOffset` in `[0, fileSize]`, `slowRate > 0`, `connectionLimit >= 1`, `signedUrlTtl > 0`, `retryAfter >= 0` — invalid values fail fast with a usage error before any listener binds (data-model.md §5, FR-019)
- [X] T011 [P] Implement scenario definition and registry in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/Scenario.kt` and `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`: `Scenario` = name + handler + doc metadata (`serverBehavior`, `expectedEngineBehavior`, `usedByPhase`); registry maps name → handler, rejects any name starting with `__harness` at build time (fail fast), and answers an unknown name with `404 {"error":"unknown_scenario","known":[...]}` — never a silent fallback to clean behavior (FR-007, FR-018)
- [X] T012 [P] Write range-parser unit tests in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/RangeSupportTest.kt`: suffix ranges, open-ended ranges, `If-Range` with strong vs weak vs stale ETag, out-of-range → 416 (must FAIL before T008 exists, pass after)

**Checkpoint**: Foundation ready — spikes recorded, bytes/ranges/log/config/registry exist and unit-tested; user story implementation can now begin

---

## Phase 3: User Story 1 — Download a file through the harness (Priority: P1) 🎯 MVP

**Goal**: A developer starts the harness, downloads a file from it over cleartext HTTP, and the hash matches the source file; a missing file answers 404 (FR-001, FR-006, SC-001)

**Independent Test**: Start the harness, `curl` a file from `range-ok`, compare SHA-256 with the generator's value; request a missing file and an unknown scenario and confirm both 404 with JSON errors (quickstart.md §1–2)

### Tests for User Story 1

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [X] T013 [P] [US1] Create test base in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/HarnessTestBase.kt`: starts the harness on ephemeral ports (port 0 for each listener — OS-assigned, per T010; the actual ports are read back from `server.urls`), provides OkHttp clients (cleartext HTTP; TLS/h2 clients added in US4, T035), and stops the harness after each test
- [X] T014 [P] [US1] Add `range-ok` contract tests to `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenarioContractTest.kt`: full download hash matches `DeterministicBytes.sha256(10 MiB)`; valid `Range: bytes=0-99` → 206 + `Content-Range: bytes 0-99/10485760`; missing file → 404 `{"error":"file_not_found"}`; unknown scenario → 404 `{"error":"unknown_scenario"}` (contracts/http-api.md §1, §6)

### Implementation for User Story 1

- [X] T015 [US1] Implement `HarnessServer` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessServer.kt`: `start(config): HarnessServer` builds one Ktor Netty server via `applicationEngineEnvironment` with the cleartext connector (default 18080, bind `0.0.0.0`); on bind failure fail fast with `Port <n> (<listener>) is already in use` (FR-008); `stop()` closes listeners and releases ports and is safe to call twice; expose `server.urls: HarnessUrls` and `server.logSnapshot(): List<LogEntry>` for the programmatic API (FR-020). TLS/h2 connectors are wired in US4 (T038), not here.
- [X] T016 [US1] Implement routing in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessServer.kt` (same file): route `/{scenario}/{file}` through `ScenarioRegistry`; `/{file}` with no scenario and any `/__harness/*` other than the defined endpoints → clear 404 JSON; only `file.bin` is served — any other filename → 404 `{"error":"file_not_found"}` — **except** `GET /redirect-chain/step2`, which is dispatched to the `RedirectChain` handler (T030) and is exempt from the `file.bin`-only rule (contracts/http-api.md §5); wire `GET /__harness/log` to the `RequestLog` built in T009 — it returns `200` with the JSON array of log entries in sequence order (data-model.md §4, contracts/http-api.md §2), with `sig` values redacted; a Ktor plugin (or `onCallRespond` hook) appends a `LogEntry` for every request, including `__harness` endpoints and aborted/partial responses with bytes actually written (contracts/http-api.md §1, §4)
- [X] T017 [US1] Implement the `range-ok` scenario handler in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RangeScenarios.kt`: clean baseline — valid Range → 206 + `Content-Range`, otherwise 200 full body; common headers `Accept-Ranges: bytes`, strong `ETag: "<size>-<generation>"`, `Last-Modified` (harness start time, HTTP-date), `Content-Type: application/octet-stream` (research.md Decision 12 item 1); register `range-ok` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T018 [US1] Implement the Clikt entry point in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/Main.kt`: all CLI options from `HarnessConfig` with documented defaults (plan §6), `--help` lists them, startup prints the cleartext URL (localhost + LAN address; TLS/h2 URLs added in US4, T038), then blocks until Ctrl-C with a graceful stop
- [ ] T019 [US1] Verify SC-001 on a dev machine or in CI (never `./gradlew` on this VM): `./gradlew :harness:run`, `curl` a `range-ok` download, SHA-256 matches the generator value, 404 checks from T014 pass (quickstart.md §1–2)

**Checkpoint**: At this point, User Story 1 should be fully functional and testable independently — the harness serves a clean, hash-verified download

---

## Phase 4: User Story 2 — A dropped connection pauses, then resumes (Priority: P1)

**Goal**: A download against `dropped-connection` pauses on the drop (no failure, no restart-from-zero), resumes from the paused offset, completes with a matching hash, and no byte range was fetched twice (FR-014, SC-002)

**Independent Test**: Download from the `dropped-connection` scenario; observe a pause (not a failure, not a restart-from-zero); resume; verify the final hash and that no byte range was fetched twice (harness request log) — quickstart.md §3, or `curl -C -` as the resume client

### Tests for User Story 2

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [X] T020 [P] [US2] Write the resumability test in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ResumabilityTest.kt`: download from `dropped-connection`, observe the pause, resume from the paused offset (no restart from byte 0), final hash matches the source file, and the request log proves no byte range was fetched twice (log `Range` values tile the file with no overlap)

### Implementation for User Story 2

- [X] T021 [US2] Implement the `dropped-connection` scenario in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/FaultScenarios.kt`: stream to `--fault-offset` (default 50% of file size) with NO `Content-Length` header declared — unlike `truncated-body`, which declares the full `Content-Length` (research.md Decision 4 / R7) — flush, close the connection (FIN); the next request resumes normally with `Range` honored (research.md Decision 12 item 4). The fault offset comes from `HarnessConfig.faultOffset`, never from timing.
- [X] T022 [US2] Register `dropped-connection` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt` and add its entry to `harness/SCENARIOS.md` stating what the server does, what correct engine behavior looks like (pause, resume from offset, no byte twice), and which later phase uses it (Phase 1.4 pause/resume)

**Checkpoint**: At this point, User Stories 1 AND 2 should both work independently — clean download and drop → pause → resume are both proven

---

## Phase 5: User Story 3 — Every first-list scenario is selectable and behaves as documented (Priority: P1)

**Goal**: All 21 scenarios in FR-004 are implemented, each behaving exactly as its `harness/SCENARIOS.md` entry documents, with a contract test per scenario and a registry↔doc consistency test (FR-004, FR-009, SC-003, SC-006)

**Independent Test**: For each scenario in `harness/SCENARIOS.md`, run a probe/download against it and check the observed behavior against the documented behavior (quickstart.md §4; full matrix is `./gradlew :harness:test` → `ScenarioContractTest`)

### Tests for User Story 3

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [X] T023 [P] [US3] Add one contract test per remaining scenario to `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenarioContractTest.kt`, asserting the documented wire behavior from research.md Decision 12: `no-range` (200, `Accept-Ranges: none`, Range ignored), `slow` (throttled, completes), `reset-connection` (client observes reset, log shows partial bytes — per spike S-2 outcome), `mid-download-change` (ETag flips with content at the fault offset), `weak-etag` (`W/"..."` ETag; `If-Range` with it → 200 full), `http2-only` (registered route in US3, T032a: range-ok behavior on the cleartext/TLS listeners — asserts the route exists and serves the file; listener-level h2-only behavior is tested in US4, T035), `gzip-range` (`Content-Encoding: gzip` with a Range response on compressed bytes), `chunked` (no `Content-Length`, `Transfer-Encoding: chunked`), `head-405` (HEAD → 405 + `Allow: GET`; GET is range-ok), `range-200` (Range → 200 full), `out-of-range-416` (out-of-range → 416 + `Content-Range: bytes */<size>`), `truncated-body` (`Content-Length: <full size>` declared but connection closes at the fault offset — assert the `Content-Length` distinction from `dropped-connection`, which declares no `Content-Length`, per research.md Decision 4 / R7), `rate-limited-429` (first request 429 + `Retry-After: 5`, later requests range-ok), `unavailable-503` (first request 503 + `Retry-After: 5`, later requests range-ok), `connection-limit` (connection N+1 → 403 JSON `connection_limit`; earlier connections unaffected), `signed-url-expiry` (unsigned → 403, expired → 410, in-window → range-ok), `redirect-chain` (302 to the absolute URL of step2 on the same listener → 302 cross-origin → 200, absolute `Location` headers, chain length 3), `disk-full` (507 with a plain-text simulated-storage-failure body naming the error code `simulated_disk_full`, no real disk filled), `wifi-mobile-switch` (serves range-ok content). Test-isolation note (research.md R8): the 429/503 first-request counters are per-run global state, so these contract tests must run sequentially or use fresh harness instances — do not run them in parallel against one shared harness.
- [X] T024 [P] [US3] Write the consistency test in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenariosDocTest.kt`: every scenario registered in `ScenarioRegistry` has a `SCENARIOS.md` entry and vice versa — exactly 21 each, both ways

### Implementation for User Story 3

- [X] T025 [US3] Implement the remaining range scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RangeScenarios.kt`: `no-range` (always 200 full body, `Accept-Ranges: none`, Range ignored), `range-200` (Range request → 200 full body), `out-of-range-416` (in-range behaves as range-ok; out-of-range → 416 + `Content-Range: bytes */<size>`), `weak-etag` (ETag `W/"<size>-<gen>"`; `If-Range` with it → 200 full; otherwise range-ok), `head-405` (HEAD → 405 + `Allow: GET`; GET behaves as range-ok); register all five scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T026 [US3] Implement the remaining fault scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/FaultScenarios.kt`: `slow` (range-ok behavior throttled to `--slow-rate`, default 256 KiB/s, 8 KiB chunks — chosen jointly with the 10 MiB file so a full slow download finishes in tens of seconds), `reset-connection` (as `dropped-connection` but close with RST per the S-2 spike outcome recorded in research.md), `truncated-body` (`Content-Length: <full size>` then close after fault-offset bytes, EOF early); register all three scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T027 [US3] Implement change/chunked scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ChangeScenarios.kt`: `mid-download-change` (generation flips 1 → 2 once a response has served ≥ fault-offset bytes of generation 1; content and ETag change together), `gzip-range` (entity is the gzip stream of the file — `Content-Encoding: gzip`, Range applies to compressed bytes, `Content-Range` reflects compressed offsets; pre-compress once per run, deterministic gzip with fixed mtime), `chunked` (no `Content-Length`, `Transfer-Encoding: chunked`, full body); register all three scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T028 [US3] Implement error scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ErrorScenarios.kt`: `rate-limited-429` (first request in the run → 429 + `Retry-After: <n>` default 5 s; later requests behave as range-ok), `unavailable-503` (first request → 503 + `Retry-After: 5`; later requests range-ok), `connection-limit` (count concurrent connections with `AtomicInteger`; connection N+1, default N=2, → 403 with JSON `{"error":"connection_limit"}`; earlier connections unaffected; counter decrements on close), `disk-full` (507 Insufficient Storage with a plain-text body naming the error code `simulated_disk_full` and stating this is a simulated storage failure — a server cannot fail a client's disk writes; no real disk is ever filled; `SCENARIOS.md` says so plainly); register all four scenarios in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T029 [US3] Implement signed URLs in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/SignedUrl.kt`: `GET /__harness/sign?scenario=signed-url-expiry&file=file.bin` issues `{"url": "...?exp=<epoch>&sig=<token>"}` valid `--signed-url-ttl` (default 30 s), bound to the listener it was issued for; token is HMAC-SHA256 over `path + "?" + exp` with a per-run random 256-bit key, never logged; the `signed-url-expiry` handler validates on use — missing/invalid signature → 403 `{"error":"invalid_signature"}`, expired → 410 `{"error":"link_expired"}`, valid → range-ok behavior; unknown scenario → 400, missing `file` → 400 (contracts/http-api.md §3, data-model.md §6); register `signed-url-expiry` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T030 [US3] Implement the redirect chain in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RedirectChain.kt`: `GET /redirect-chain/file.bin` → 302 to the absolute URL `http://<host>:<port>/redirect-chain/step2` (same listener — same scheme, host, and port) → 302 to `https://<host>:<tlsPort>/range-ok/file.bin` (cross-origin hop: different scheme and port) → 200 with the file; `Location` headers are absolute URLs; chain length fixed at 3 (contracts/http-api.md §5). The `RedirectChain` handler serves BOTH `/redirect-chain/file.bin` (hop 1) and `/redirect-chain/step2` (hop 2); the step2 path is exempt from the `file.bin`-only routing rule in T016 — routing dispatches `/redirect-chain/step2` to this handler before applying that rule, so hop 1's target never 404s. Register `redirect-chain` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T031 [US3] Write the log-API test in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/RequestLogTest.kt`: `GET /__harness/log` returns a JSON array in sequence order with all fields from data-model.md §4 (`sequence`, `timestamp`, `method`, `path`, `range`, `status`, `bytesServed`, `scenario`); in-process `logSnapshot()` returns the same data in the same order; `sig` values are redacted; every request is logged including failed/partial ones (FR-005)
- [X] T032 [US3] Implement `wifi-mobile-switch` as documentation-only in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RangeScenarios.kt` (or its own handler in the same file): `/wifi-mobile-switch/file.bin` serves range-ok content so a download can be in flight while the tester switches networks; the server cannot switch a phone's radio — the `SCENARIOS.md` entry is the manual on-device procedure (which network, when to switch, what to observe); register `wifi-mobile-switch` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
- [X] T032a [US3] Register `http2-only` in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt` with the range-ok handler (research.md Decision 12 item 8) — the route T023/T024 assert. Registration lives in US3 (with the other scenario handlers), NOT in US4: the US3 checkpoint (all 21 scenarios registered, T024's exactly-21-each consistency test) must pass before US4 starts. US4 (T038) wires only the TLS HTTP/2-only listener; it does not register the scenario.
- [X] T033 [US3] Complete `harness/SCENARIOS.md`: all 21 scenarios each with what the server does, what correct engine behavior looks like, and which later phase uses it (FR-009); the per-scenario `serverBehavior` / `expectedEngineBehavior` / `usedByPhase` metadata in `Scenario.kt` (T011) is the source for these entries so code and docs cannot drift silently; include the defaults table for all per-run parameters (FR-019)
- [ ] T034 [US3] Verify SC-003 and SC-006 on a dev machine or in CI (never `./gradlew` on this VM): probe each scenario per its `SCENARIOS.md` entry (quickstart.md §4) and confirm the list covers all 21 scenarios

**Checkpoint**: All user stories 1–3 work — every scenario behaves as documented and is proven by its contract test

---

## Phase 6: User Story 4 — The same harness serves desktop tests and phones on the LAN (Priority: P2)

**Goal**: One process serves cleartext, TLS, and TLS HTTP/2-only listeners simultaneously on separate configurable ports, prints all three URLs on startup, and a phone on the LAN downloads the same scenarios with identical behavior (FR-002, FR-003, FR-011, FR-017, SC-004)

**Independent Test**: Run the harness once; download the same scenario file from a desktop client and from a phone on the LAN; both complete with matching hashes, over cleartext HTTP and over TLS (quickstart.md §5)

### Tests for User Story 4

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [X] T035 [P] [US4] Extend `harness/src/test/kotlin/com/dreamsofts/neodm/harness/HarnessTestBase.kt` (T013) with TLS and HTTP/2 OkHttp clients — a TLS client trusting only the harness's exported test certificate (test-only trust — never in app code), an HTTP/2 client (`protocols = [HTTP_2]`), and an HTTP/1.1-only client (`protocols = [HTTP_1_1]`) — and add TLS and HTTP/2 tests to `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenarioContractTest.kt` (or a dedicated section of it): TLS download over the 18443 listener completes with a hash matching the clean hash; on the h2-only listener (18444) an HTTP/2 client succeeds and an HTTP/1.1-only client fails at the handshake (no HTTP/1.1 fallback), per the S-1 spike outcome (research.md Decision 3; the OkHttp HTTP/2 test shape is research.md Decision 13)

### Implementation for User Story 4

- [X] T036 [US4] Implement certificates in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/Certs.kt`: `buildKeyStore` cert, RSA 2048, 30-day validity, SANs `localhost`, `127.0.0.1`, LAN IPv4(s), hostname; PEM exported to `harness-cert.pem` (`--cert-out` overrides); `--keystore` reuses a developer-supplied keystore instead of generating; if the `buildKeyStore` SAN surface cannot be confirmed in Ktor 3.6.0, fall back to a documented `keytool` step (research.md Decision 5, R3). No keystore is ever committed to the repo.
- [X] T037 [US4] Implement LAN address discovery in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/LanAddress.kt`: first non-loopback IPv4 address + hostname, for the startup print and the TLS certificate SANs
- [X] T038 [US4] Wire the TLS and HTTP/2-only listeners in `harness/src/main/kotlin/com/dreamsofts/neodm/harness/HarnessServer.kt`: TLS listener (default 18443, `enableHttp2 = true` + tcnative BoringSSL for ALPN) and TLS HTTP/2-only listener (default 18444, per the S-1 spike outcome — raw-Netty fallback if the spike failed); all three listeners run in the single harness process on separate configurable ports; one routing table serves all listeners; do NOT register `http2-only` here — it is already registered in US3 (T032a) with the range-ok handler, and the h2-only listener serves that registered route. The scenario is a registered route AND listener behavior: on the h2-only listener HTTP/1.1 fails at the handshake. Also update `harness/src/main/kotlin/com/dreamsofts/neodm/harness/Main.kt` (T018) to print all three URLs on startup (cleartext, TLS, and TLS HTTP/2-only — localhost + LAN address) plus the cert PEM path (FR-003; verified by T040)
- [X] T039 [US4] Write `harness/README.md`: how to start the harness, how to reach it from a phone on the LAN (LAN URL from the startup print), and how to install the TLS test certificate on a test phone (FR-017); state plainly that the test certificate is installed explicitly for testing only and the app's production code never trusts it (FR-013); include the module-boundary note (plan.md Decision 7): no app module may depend on `:harness` — the harness is a dev tool that is never compiled into the app (FR-013/FR-016)
- [ ] T040 [US4] Verify SC-004 on a dev machine + a phone on the same LAN (manual, quickstart.md §5): desktop and phone downloads of the same scenario produce identical bytes/hashes over HTTP and TLS; HTTP/2 client works on the h2-only listener and an HTTP/1.1-only client fails; startup prints all three URLs (localhost + LAN) and the cert PEM path

**Checkpoint**: The same harness run serves desktop tests and LAN phones over cleartext, TLS, and HTTP/2-only

---

## Phase 7: User Story 5 — Later phases can add scenarios without rewriting the harness (Priority: P2)

**Goal**: Adding a scenario means one `Scenario` definition plus one `SCENARIOS.md` entry — the harness core (server startup, request logging, file serving) does not change (FR-010, SC-005)

**Independent Test**: Add a trivial new scenario following the documented pattern; the harness serves it with no change to the server core (quickstart.md §6)

### Tests for User Story 5

- [X] T041 [P] [US5] Write an extensibility test in `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenariosDocTest.kt` (or a new `harness/src/test/kotlin/com/dreamsofts/neodm/harness/ExtensibilityTest.kt`): register a trivial new scenario through the documented pattern (one `Scenario` entry, no change to `HarnessServer`, `RequestLog`, or `DeterministicBytes`), confirm the harness serves it, and confirm all 21 existing scenarios still behave as documented afterwards

### Implementation for User Story 5

- [X] T042 [US5] Document the extension pattern in `harness/SCENARIOS.md` ("Adding a scenario" section): where the definition lives (`ScenarioRegistry` / the scenario files), what to document (server behavior, expected engine behavior, using phase), and that the core does not change (FR-010)
- [ ] T043 [US5] Verify SC-005 on a dev machine or in CI: add a trivial scenario by the documented pattern, rebuild, confirm the new scenario serves while all 21 existing ones still pass `./gradlew :harness:test` (quickstart.md §6); remove the trivial scenario afterwards so the shipped registry stays at exactly 21

**Checkpoint**: The harness is extensible — a new scenario is a definition plus a doc entry, not a core change

---

## Phase 8: Polish & Cross-Cutting Concerns

**Purpose**: CI wiring, boundary enforcement, license check, and end-to-end quickstart validation

- [X] T044 [P] Extend the existing GitHub Actions job in `.github/workflows/ci.yml` with `./gradlew :harness:test` (extend the 001 CI job — do not create a second workflow) and upload the `:harness` test reports alongside the existing ones (plan §7)
- [X] T045 [P] Enforce the app/harness boundary: add a check (CI step or build assertion) that fails if any Android/app module declares a dependency on `:harness`, proving the harness is never compiled into the app (FR-013, FR-016; constitution I)
- [X] T046 [P] License and clean-room check: confirm Ktor 3.6.0, Netty/tcnative, and Clikt 5.1.0 are Apache-2.0 (no GPL dependency) and that all harness code, scenario descriptions, and documentation are written fresh with no Mister code, text, or assets (constitution II, FR-012)
- [ ] T047 Run the full quickstart validation in `specs/002-fault-injection-harness/quickstart.md` (§1–7) end-to-end on a dev machine or in CI and record the results; every scenario probe, the TLS/h2 checks, the LAN-phone check, and the add-a-scenario check must pass (SC-001–SC-006)
- [ ] T048 Final delta verification in CI (never `./gradlew` on this VM): `./gradlew :harness:test` green; confirm nothing outside `:harness` was re-tested for this feature; report `buildOk` honestly — false if no build ran, with the CI run as the evidence when it did
- [ ] T049 [P] Verify the plan's performance goals (plan Technical Context): harness startup < 5 s including certificate generation, and the harness serving ≥ 8 concurrent connections (the connection-limit default N=2 is a scenario parameter, not a server limit); record the measured startup time and concurrent-connection count alongside the T047/T048 verification evidence

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies — can start immediately
- **Foundational (Phase 2)**: Depends on Setup completion — BLOCKS all user stories. Spikes T005/T006 come before any scenario code.
- **User Stories (Phases 3–7)**: All depend on Foundational phase completion
  - US1 (P1) → US2 (P1) → US3 (P1) in priority order; US2 builds on US1's server core, US3 builds on US1/US2's scenario files and registry
  - US4 (P2) extends the server with TLS/h2 listeners; US5 (P2) depends on the registry and `SCENARIOS.md` being complete
  - US2–US5 all start only after US1's server core (T015/T016) is done — none of them can start on Foundational alone, because each extends US1's `HarnessServer` (T015 defers TLS/h2 wiring to T038; T018 defers TLS/h2 URL printing to US4)
  - US4 and US5 can proceed in parallel with US2–US3 once US1's server core (T015/T016) is done (different files, no shared edits except `HarnessServer.kt` wiring vs `SCENARIOS.md` docs — coordinate that pair; T038 wires listeners only and does not touch `ScenarioRegistry.kt`, since `http2-only` is registered in US3, T032a)
- **Polish (Phase 8)**: Depends on all desired user stories being complete

### User Story Dependencies

- **User Story 1 (P1)**: Can start after Foundational (Phase 2) — no dependencies on other stories
- **User Story 2 (P1)**: Can start after Foundational (Phase 2) AND US1's server core (T015/T016) — builds on US1's `HarnessServer` and `FaultScenarios.kt` pattern; independently testable via `ResumabilityTest`
- **User Story 3 (P1)**: Can start after Foundational (Phase 2) AND US1's server core (T015/T016) — builds on US1's routing/registry and US2's scenario files; independently testable via `ScenarioContractTest`
- **User Story 4 (P2)**: Can start after Foundational (Phase 2) AND US1's server core (T015/T016) — extends US1's `HarnessServer` with TLS/h2 listeners; independently testable via its TLS/h2 contract tests
- **User Story 5 (P2)**: Can start after Foundational (Phase 2) AND US1's server core (T015/T016) — depends on the registry (T011) and `SCENARIOS.md` (T033; coordinate the `SCENARIOS.md` edit with US3); independently testable via the extensibility test

### Within Each User Story

- Tests (if included) MUST be written and FAIL before implementation
- Models/entities (bytes, ranges, log, config) before scenario handlers
- Scenario handlers before registry wiring and docs
- Story complete before moving to next priority

### Parallel Opportunities

- All Setup tasks marked [P] can run in parallel (T002, T003, T004 — different files)
- All Foundational tasks marked [P] can run in parallel within Phase 2 (T007–T012 — different files; T005/T006 spikes are independent of each other)
- Once US1's server core (T015/T016) is done, US4 and US5 can start in parallel with US2–US3 work (different files, except the `HarnessServer.kt`/`SCENARIOS.md` pair noted above)
- All tests for a user story marked [P] can run in parallel (T013/T014, T023/T024, T031 with T023)
- Scenario files within US3 (T025–T030) touch different files and can run in parallel once the test tasks exist — except they all register into `ScenarioRegistry.kt`, so registry edits must be sequenced last

---

## Parallel Example: User Story 3

```bash
# Launch all tests for User Story 3 together:
Task: "Add one contract test per remaining scenario to harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenarioContractTest.kt"
Task: "Write the consistency test in harness/src/test/kotlin/com/dreamsofts/neodm/harness/ScenariosDocTest.kt"
Task: "Write the log-API test in harness/src/test/kotlin/com/dreamsofts/neodm/harness/RequestLogTest.kt"

# Launch all scenario implementations for User Story 3 together (different files):
Task: "Implement the remaining range scenarios in harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RangeScenarios.kt"
Task: "Implement the remaining fault scenarios in harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/FaultScenarios.kt"
Task: "Implement change/chunked scenarios in harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ChangeScenarios.kt"
Task: "Implement error scenarios in harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/ErrorScenarios.kt"
Task: "Implement signed URLs in harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/SignedUrl.kt"
Task: "Implement the redirect chain in harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/RedirectChain.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1: Setup
2. Complete Phase 2: Foundational (CRITICAL — blocks all stories; spikes first)
3. Complete Phase 3: User Story 1
4. **STOP and VALIDATE**: Test User Story 1 independently (clean download + hash match, SC-001)
5. Demo if ready

### Incremental Delivery

1. Complete Setup + Foundational → Foundation ready
2. Add User Story 1 → Test independently → Deploy/Demo (MVP!)
3. Add User Story 2 → Test independently → Deploy/Demo (drop → pause → resume proven, SC-002)
4. Add User Story 3 → Test independently → Deploy/Demo (all 21 scenarios proven, SC-003/SC-006)
5. Add User Story 4 → Test independently → Deploy/Demo (LAN + TLS + h2-only, SC-004)
6. Add User Story 5 → Test independently → Deploy/Demo (extensibility proven, SC-005)
7. Each story adds value without breaking previous stories

### Parallel Team Strategy

With multiple developers:

1. Team completes Setup + Foundational together
2. Once Foundational is done:
   - Developer A: User Story 1, then User Story 2
   - Developer B: User Story 3 (scenario files in parallel — see Parallel Example)
   - Developer C: User Story 4 (TLS/h2) and User Story 5 (extensibility docs) — once US1's server core (T015/T016) is done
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
- No `.specify/extensions.yml` exists in the project root, so no pre/post execution hooks apply to this task generation
- No Gradle command in this file runs on this VM — every `./gradlew` step is a dev-machine or CI step; static verification only here
