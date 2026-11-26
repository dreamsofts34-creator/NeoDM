# Feature Specification: Fault-Injection Harness

**Feature Branch**: `002-fault-injection-harness`

**Created**: 2026-11-26

**Status**: Draft

**Input**: User description: "Phase 0.4 — Test harness: local fault-injection server. A JVM (Ktor) tool (clean-room own code, inspired by Mister's labserver idea) that desktop unit tests and phones on the LAN can use (cleartext HTTP + TLS/HTTP-2 variants). Scenarios (first list; later phases add more): Range ok / no-range; slow / dropped / reset connection; mid-download file change (ETag changes); weak ETag; HTTP/2-only server; gzip Content-Encoding with Range; chunked / unknown length; HEAD=405; 200 response to a Range request; 416; truncated body (EOF before Content-Length); 429+Retry-After, 503; host that returns 403/RST beyond N connections; signed URL expiring after T seconds; redirect chain (cross-host); disk-full simulation; Wi-Fi↔mobile switch (device side). Deliverables: harness tool + scenario list committed in harness/SCENARIOS.md. Verification: download a file through the harness; in the drop-connection scenario the download pauses and resumes."

**Sources**: `docs/plan.md` §0.4, `docs/architecture.md` §12 (test matrix: fault-injection harness column) and §13.7 (FaultInjector + chaos tests), `.specify/memory/constitution.md` (principles II, III, X).

## Clarifications

### Session 2026-11-26

- Q: How does a client select a scenario, and can one harness run serve several scenarios at once? → A: One run serves all scenarios concurrently; a scenario is selected by URL path, `http://<host>:<port>/<scenario-name>/<file>` (e.g. `/dropped-connection/file.bin`); the clean baseline download uses the `range-ok` scenario.
- Q: How many distinct named scenarios are in the first list, given combined items (Range ok / no-range, 429 + 503)? → A: 21 distinct named scenarios — `range-ok` and `no-range` are separate, and `rate-limited-429` and `unavailable-503` are separate; the full canonical list is in FR-004.
- Q: At what point mid-download do the drop, reset, truncation, and file-change faults fire, so tests are deterministic? → A: At a configurable byte offset, default 50% of the served file's size; the offset is a per-run CLI parameter, not a timing accident.
- Q: How do tests read the harness request log to prove which byte ranges were fetched? → A: Via a reserved HTTP endpoint `GET /__harness/log` returning a JSON array of entries (sequence number, timestamp, method, path, Range header, response status, bytes served); the `__harness` prefix is reserved and never a scenario name; in-process JVM tests use the same log API.
- Q: Do the cleartext, TLS, and HTTP/2-only variants run as one process or as separate runs? → A: One process serves all three listeners simultaneously on separate (configurable) ports, and prints all three URLs on startup; the redirect chain's cross-host hop goes between listeners (a different scheme and/or port, i.e. a different origin).

## User Scenarios & Testing *(mandatory)*

The "user" of this feature is the developer (and every later team) who must prove the download engine behaves correctly against hostile, broken, or unusual servers — without touching the public internet. There is no end-user-visible behavior in the app yet; the value is a trustworthy local server that can reproduce, on demand, every failure mode the real internet throws at a download manager.

### User Story 1 - Download a file through the harness (Priority: P1)

A developer starts the harness, points a download at it, and the file downloads completely and correctly — the downloaded file's hash matches the source file's hash.

**Why this priority**: This is the plan's verification for 0.4. If the harness cannot serve a clean download, none of its fault scenarios can be trusted.

**Independent Test**: Start the harness, download a file from it with a plain client, and compare hashes.

**Acceptance Scenarios**:

1. **Given** the harness is running, **When** a client downloads a file from it, **Then** the download completes and the downloaded file's hash matches the source file's hash.
2. **Given** the harness is running, **When** a client requests a file that does not exist, **Then** the harness answers 404 (it never serves a wrong file or an error page as if it were the file).

### User Story 2 - A dropped connection pauses, then resumes (Priority: P1)

A developer runs a download against the `dropped-connection` scenario. Mid-download the connection drops; the download pauses instead of failing or silently restarting from zero, and when the connection returns it resumes from where it stopped — no byte is downloaded twice, and the final hash matches.

**Why this priority**: This is the second half of the plan's verification for 0.4, and resume-after-drop is the core promise of the whole engine (constitution VI). If the harness cannot prove it, the engine cannot be trusted.

**Independent Test**: Download from the `dropped-connection` scenario; observe a pause (not a failure, not a restart-from-zero); resume; verify the final hash and that no byte range was fetched twice (harness request log).

**Acceptance Scenarios**:

1. **Given** a download in progress against the `dropped-connection` scenario, **When** the connection drops mid-download, **Then** the download pauses (it does not report failure and does not restart from byte 0).
2. **Given** a paused download from the `dropped-connection` scenario, **When** the connection returns, **Then** the download resumes from the paused offset and completes with a hash matching the source file.
3. **Given** the completed resumed download, **When** the developer reads the harness request log, **Then** no byte range was fetched more than once.

### User Story 3 - Every first-list scenario is selectable and behaves as documented (Priority: P1)

A developer picks any scenario from the committed scenario list and the harness behaves exactly as that scenario's documentation says — e.g. the no-range server never answers 206, the HEAD=405 server rejects HEAD with 405, the weak-ETag server sends a `W/` ETag, the 416 server rejects an out-of-range request with 416.

**Why this priority**: The scenario list is the deliverable. A scenario that is listed but does not behave as documented is worse than a missing scenario — later phases would write tests against a lie.

**Independent Test**: For each scenario in `harness/SCENARIOS.md`, run a probe/download against it and check the observed behavior against the documented behavior.

**Acceptance Scenarios**:

1. **Given** the scenario list in `harness/SCENARIOS.md`, **When** a developer runs a client against each listed scenario, **Then** the observed server behavior matches the documented behavior for every scenario.
2. **Given** a scenario, **When** the developer reads its entry in `harness/SCENARIOS.md`, **Then** the entry states what the server does, what correct engine behavior looks like, and which later phase uses it.

### User Story 4 - The same harness serves desktop tests and phones on the LAN (Priority: P2)

A developer runs the harness on a desktop for unit tests, and separately a phone on the same Wi-Fi/LAN downloads from it — the same scenarios, the same behavior, over cleartext HTTP and over TLS.

**Why this priority**: The plan requires one tool for both uses. Two different servers would drift apart and the on-device proof would stop meaning anything.

**Independent Test**: Run the harness once; download the same scenario file from a desktop client and from a phone on the LAN; both complete with matching hashes.

**Acceptance Scenarios**:

1. **Given** the harness is running on a desktop, **When** a desktop unit test downloads from it, **Then** the download works (cleartext HTTP).
2. **Given** the harness is running on a desktop, **When** a phone on the same LAN downloads from it, **Then** the download works (cleartext HTTP).
3. **Given** the harness is running with TLS enabled, **When** a client downloads from it, **Then** the download works over TLS, and the HTTP/2-only variant serves HTTP/2 only (no HTTP/1.1 fallback).
4. **Given** the harness is running, **When** a developer starts it, **Then** it prints the URLs (cleartext, TLS, and TLS HTTP/2-only) it is listening on, so no address has to be guessed.

### User Story 5 - Later phases can add scenarios without rewriting the harness (Priority: P2)

A developer adding a Phase 1–9 scenario (e.g. a new fault for the retry policy or the speed limiter) adds one scenario definition and one entry in `harness/SCENARIOS.md` — the harness core (server startup, request logging, file serving) does not change.

**Why this priority**: The plan says every phase adds scenarios. If each addition rewrites the harness, the harness becomes the bottleneck for the whole project.

**Independent Test**: Add a trivial new scenario following the documented pattern; the harness serves it with no change to the server core.

**Acceptance Scenarios**:

1. **Given** the harness, **When** a developer adds a new scenario by following the documented pattern, **Then** the harness serves the new scenario and the existing scenarios still behave as before.
2. **Given** `harness/SCENARIOS.md`, **When** a developer reads it, **Then** it explains how to add a scenario (where the definition lives, what to document).

### Edge Cases

- What happens when the harness is asked for a scenario that does not exist? It must answer with a clear error (unknown scenario), never silently fall back to the clean-download behavior — a silent fallback would make a failing test look green.
- What happens when the TLS variant is used from a phone? The phone must be able to trust the harness certificate (documented install step for the test certificate); the harness must never ask the app to silently accept an untrusted certificate in production code.
- What happens when the mid-download file-change scenario fires? The ETag changes while a download is in progress; the engine is expected to detect the change and restart (not stitch old and new bytes together). The harness must change the file content and the ETag together, atomically from the client's point of view.
- What happens when the signed URL expires mid-download (after T seconds)? The harness must reject further range requests for that URL (expired-link response), and the expiry time T must be configurable per run so tests are not timing-flaky.
- What happens when the disk-full simulation fires? It must fail writes in a way the engine can observe (a write error, not a silent truncation), and it must never actually fill the developer's real disk.
- What happens when the Wi-Fi↔mobile switch scenario is requested? It is device-side, not server-side: the harness documents it as a manual on-device procedure (which network to switch, when, what to observe) rather than pretending the server can switch the phone's network.
- What happens when a client opens more than N connections to the connection-limit host? The Nth+1 connection must get 403 or a reset, deterministically, and the count N must be configurable — a flaky limit would make the Phase 2.6 host-limit test meaningless.
- What happens when the gzip+Range scenario is requested? The server must send gzip `Content-Encoding` together with a Range response, so the engine's `Accept-Encoding: identity` on ranged requests (plan §1.4) is actually exercised.
- What happens when the harness is started twice on the same port? The second start must fail with a clear "port in use" message, not silently take over or crash.
- What happens when the truncated-body scenario fires? The server must close the connection before `Content-Length` bytes are sent (EOF early), and the client must be able to tell the file is incomplete (hash mismatch / short read), never accept it as complete.
- What happens when a client requests a `__harness` path (e.g. the log endpoint) as if it were a file? The reserved prefix is never a scenario: `GET /__harness/log` returns the request log, and any other `__harness` path answers with a clear error, never a file.
- What happens when a fault scenario is requested twice in one run? Each request replays the same deterministic fault at the same configured byte offset (default 50% of the file), so repeated runs of the same test observe the same behavior.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The harness MUST serve files over cleartext HTTP on the local machine and, in the same run, be reachable from phones on the same LAN.
- **FR-002**: The harness MUST also offer a TLS variant, and an HTTP/2-only variant that serves HTTP/2 with no HTTP/1.1 fallback. All three listeners (cleartext, TLS, TLS HTTP/2-only) MUST run in a single harness process on separate ports.
- **FR-003**: The harness MUST print, on startup, the exact URLs it is listening on (cleartext, TLS, and TLS HTTP/2-only), so clients never guess an address. All listener ports MUST be configurable per run; the Plan team chooses non-conflicting defaults.
- **FR-004**: The harness MUST implement every scenario in the first list below, each selectable by name (canonical kebab-case name, selected by URL path per FR-018), each behaving as documented in `harness/SCENARIOS.md` — 21 distinct named scenarios in total:
  1. `range-ok` — Range supported (206 with correct `Content-Range`).
  2. `no-range` — Range not supported (200 only, `Accept-Ranges: none` or absent).
  3. `slow` — slow connection (throttled bytes/second, configurable rate).
  4. `dropped-connection` — connection closed mid-body, then available again on retry.
  5. `reset-connection` — TCP RST mid-body.
  6. `mid-download-change` — content and ETag change together while a download is in progress.
  7. `weak-etag` — ETag sent as `W/"..."`.
  8. `http2-only` — HTTP/2-only server: registered as a route in `ScenarioRegistry` (behaves as `range-ok` on the cleartext and TLS listeners); on the TLS HTTP/2-only listener (port 18444) HTTP/1.1 must fail at the handshake and HTTP/2 works (FR-002).
  9. `gzip-range` — gzip `Content-Encoding` together with a Range response.
  10. `chunked` — chunked transfer / unknown length (no `Content-Length`).
  11. `head-405` — HEAD answered with 405.
  12. `range-200` — 200 response to a Range request (Range ignored).
  13. `out-of-range-416` — 416 response to an out-of-range request.
  14. `truncated-body` — connection closed before `Content-Length` bytes are sent.
  15. `rate-limited-429` — 429 with `Retry-After`.
  16. `unavailable-503` — 503.
  17. `connection-limit` — host that returns 403 or RST beyond N connections (N configurable).
  18. `signed-url-expiry` — signed URL expiring after T seconds (T configurable).
  19. `redirect-chain` — redirect chain, including a cross-host hop (between harness listeners, i.e. a different scheme and/or port). Hop 1 (`GET /redirect-chain/file.bin`) 302s to `/redirect-chain/step2`, which the `RedirectChain` handler serves (exempt from the `file.bin`-only rule) and which 302s cross-origin to `range-ok` for the final 200; chain length fixed at 3.
  20. `disk-full` — disk-full simulation (write failures, without filling any real disk).
  21. `wifi-mobile-switch` — Wi-Fi↔mobile switch, documented as a device-side manual procedure.
- **FR-005**: The harness MUST log every request it receives (sequence number, timestamp, method, path, Range header, response status, bytes served) so a test can prove which byte ranges were fetched and how many times. The log MUST be readable by tests via `GET /__harness/log` (JSON array of log entries; the `__harness` path prefix is reserved and is never a scenario name) and via the same log API for in-process JVM tests. Tests slice the log by sequence number / scenario path, so no log-reset endpoint is required.
- **FR-006**: The harness MUST serve a deterministic, known-content file for hash comparison — a test MUST be able to compute the expected hash from the source file without downloading it first. The default served file is 10 MiB of deterministic repeating bytes (byte at offset `i` is `i mod 256`), served as `file.bin` under every scenario path unless a scenario defines otherwise; the size is configurable per run. The Plan team MUST choose the slow-scenario rate jointly with this file size so a slow download finishes in tens of seconds, not minutes.
- **FR-007**: The harness MUST answer an unknown scenario name with a clear error and MUST NOT silently fall back to clean-download behavior.
- **FR-008**: The harness MUST fail to start with a clear "port in use" message when its port is already taken.
- **FR-009**: The scenario list MUST be committed as `harness/SCENARIOS.md` at the project root, and every scenario in FR-004 MUST have an entry there stating: what the server does, what correct engine behavior looks like, and which later phase uses it.
- **FR-010**: `harness/SCENARIOS.md` MUST document how to add a new scenario (where the definition lives, what to document), so later phases extend the list without changing the harness core.
- **FR-011**: The harness MUST be usable from desktop unit tests (same process or local port, start/stop programmatically) and from a phone on the LAN (reachable by LAN address) — one tool, both uses.
- **FR-012**: The harness MUST be clean-room own code: no Mister code, text, or assets copied. The `labserver` idea is inspiration only; all code, scenario descriptions and documentation are written fresh.
- **FR-013**: The harness MUST NOT be shipped in the app, MUST NOT be reachable from the app in a release build, and MUST NOT require the app to trust its test certificate — the TLS test certificate is installed explicitly for testing only.
- **FR-014**: The `dropped-connection` scenario MUST let a paused download resume from the paused offset with no byte fetched twice (verified by the harness request log) and a final hash matching the source file.
- **FR-015**: Every scenario's behavior MUST be deterministic and repeatable: the same scenario with the same parameters MUST produce the same server behavior on every run (no timing-dependent flakes; rates, counts and expiry times are parameters, not accidents). The drop, reset, truncation, and mid-download-change faults MUST fire at a configurable byte offset, defaulting to 50% of the served file's size, set as a per-run parameter.
- **FR-016**: The harness MUST live in its own top-level directory (`harness/`) at the project root, separate from the Android app modules, so it is never compiled into the app.
- **FR-017**: The harness README (or `harness/SCENARIOS.md` itself) MUST document how to start the harness, how to reach it from a phone on the LAN, and how to install the TLS test certificate on a test phone.
- **FR-018**: Scenarios MUST be selected by URL path in a single harness run: `http://<host>:<port>/<scenario-name>/<file>` (e.g. `/dropped-connection/file.bin`); one run serves all scenarios concurrently, and the clean baseline download uses the `range-ok` scenario. The `__harness` path prefix is reserved for harness endpoints (FR-005) and is never a scenario name.
- **FR-019**: Scenario parameters (slow rate, connection limit N, signed-URL expiry T, fault byte offset, served file size, listener ports) MUST be settable per run via command-line parameters, with defaults documented in `harness/SCENARIOS.md`.
- **FR-020**: The harness MUST be startable and stoppable programmatically from JVM desktop unit tests (a start/stop API in addition to its command-line entry point), per FR-011.

### Key Entities

- **Harness**: the local fault-injection server tool — starts, serves scenarios, logs requests, stops. One tool for desktop tests and LAN phones.
- **Scenario**: one named, documented server behavior (e.g. `dropped-connection`, `weak-etag`, `head-405`) with parameters (rate, N, T) and a documented expected engine behavior.
- **Request Log**: the harness's record of every request (method, path, Range, status, bytes served) — the evidence that proves which bytes were fetched and how often.
- **Source File**: the deterministic file the harness serves; its hash is the expected value every download is compared against.
- **Scenario List** (`harness/SCENARIOS.md`): the committed document that is the contract between the harness and every later phase's tests.

## Out of Scope (explicitly NOT built)

- No download engine logic (no probe, planner, workers, retry, resume) — the harness only *serves*; the engine that reacts to it is Phase 1 and later. The harness proves engine behavior; it does not implement it.
- No FTP server scenario — that arrives with the FTP transport phase (plan §2.4); the harness must only be extendable to add it later.
- No proxy scenario — that arrives with the proxy phase (plan §2.5).
- No real internet access, no real CDN behavior, no third-party service simulation beyond the documented scenarios.
- No app UI for the harness, no in-app harness screen, no harness controls inside the NeoDM app.
- No production TLS certificate, no public hosting, no authentication on the harness — it is a local test tool on a trusted LAN only.
- No Wi-Fi↔mobile switch automation — the harness cannot switch a phone's network; it documents the manual device-side procedure only.
- No new scenarios beyond the first list in FR-004 — later phases add their own (the harness must make that easy, FR-010, but this feature does not invent them).
- No performance benchmarking of the harness itself — throughput/latency budgets belong to the engine phases that use it.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A developer can start the harness and download a file through it, with the downloaded file's hash matching the source file's hash, on the first attempt.
- **SC-002**: In the `dropped-connection` scenario, a download pauses on the drop and resumes to completion with a matching hash and no byte range fetched twice (proven by the harness request log).
- **SC-003**: Every scenario in the first list (FR-004) behaves as its `harness/SCENARIOS.md` entry documents, verified by running a client against each one.
- **SC-004**: The same harness serves a desktop test client and a phone on the LAN with identical scenario behavior, over both cleartext HTTP and TLS.
- **SC-005**: A new scenario can be added by following the documented pattern without changing the harness core, and all previously existing scenarios still behave as documented afterwards.
- **SC-006**: The scenario list is committed at `harness/SCENARIOS.md` and covers all 21 first-list scenarios (FR-004) with server behavior, expected engine behavior, and the using phase for each.

## Assumptions

- The harness lives in a top-level `harness/` directory at the project root (the plan's `harness/SCENARIOS.md` path implies this), separate from the Android Gradle modules, so it is never compiled into the app. The Plan team confirms the exact layout (own Gradle module vs. standalone tool) — the spec requires only the separation and the `harness/SCENARIOS.md` path.
- The harness is a JVM tool as the plan states; the exact server library is the Plan team's choice (the plan names Ktor as the intended tool). The spec requires only the observable behavior in FR-001–FR-020, not the library.
- Scenario parameters (slow rate, connection limit N, signed-URL expiry T, listener ports) have sensible defaults chosen by the Plan team and are overridable per run via command-line parameters (FR-019); the fault byte offset defaults to 50% of the file size and the default served file is 10 MiB of repeating bytes (FR-006, FR-015). The Plan team chooses the slow rate jointly with the file size so slow downloads finish in tens of seconds.
- The TLS test certificate is self-signed and installed explicitly on test phones by the documented step (FR-017); the app's production network code never trusts it.
- The "phone on the LAN" use assumes the developer's desktop and phone share a Wi-Fi network and the desktop firewall allows the harness port; the harness documents the LAN address on startup (FR-003) but does not change firewall settings itself.
- The Wi-Fi↔mobile switch scenario is a documented manual on-device procedure (FR-004 item 21); no automation of the phone's radio is in scope.
- Disk-full simulation is a simulated write failure observed by the client/engine, not a real filled disk; the exact failure signal (error response vs. stalled/truncated body) is the Plan team's choice, documented per scenario in `harness/SCENARIOS.md`.
- The deterministic source file's content is the repeating-byte pattern in FR-006 (byte at offset `i` is `i mod 256`, default size 10 MiB); its hash is computable without downloading.
