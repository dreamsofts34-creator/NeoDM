# Implementation Plan: Fault-Injection Harness

**Branch**: `002-fault-injection-harness` | **Date**: 2026-11-26 | **Spec**: [spec.md](spec.md) | **Research**: [research.md](research.md)

**Input**: Feature specification from `specs/002-fault-injection-harness/spec.md`
(Phase 0.4 — local fault-injection server; plan §0.4, architecture §12/§13.7).

## Summary

Build a JVM (Ktor 3.6.0 + Netty) command-line tool in a new top-level
`harness/` directory, as a `:harness` JVM module in the root Gradle build —
never compiled into the app. One process serves three listeners (cleartext
HTTP `:18080`, TLS `:18443`, TLS HTTP/2-only `:18444`), all 21 first-list
scenarios selectable by URL path (`/<scenario-name>/file.bin`), a request
log at `GET /__harness/log`, and a programmatic start/stop API for desktop
unit tests. The served file is 10 MiB of deterministic repeating bytes
(byte `i` = `i mod 256`), generated on the fly so its hash is computable
without downloading. Two spikes come first (HTTP/2-only via Ktor config;
TCP RST via the Netty channel), each with a named fallback — see
research.md Decisions 3–4. Deliverables: the harness tool,
`harness/SCENARIOS.md` (all 21 scenarios + how to add one), `harness/README.md`
(start / LAN / phone cert install), and contract tests proving every
scenario's wire behavior, including drop → pause → resume with no byte
fetched twice. No engine logic, no app UI, no production TLS, no new
scenarios beyond the first list.

## Technical Context

**Language/Version**: Kotlin 2.4.21, JVM toolchain 17, Gradle 9.9.2 (same pins
as the 001 scaffold)

**Primary Dependencies**: Ktor 3.6.0 (`ktor-server-core`, `ktor-server-netty`,
`ktor-network-tls-certificates`) · Netty via Ktor + `netty-tcnative-boringssl-static`
(OS classifier) · Clikt 5.1.0 (CLI) · OkHttp 5.4.0 (tests only, already in catalog)
· JUnit 4.13.2 (tests). All Apache-2.0 — license check passes (constitution II).

**Storage**: None. In-memory request log (capped at 100,000 entries, oldest
dropped). No database, no files written except the exported test certificate
PEM (`harness-cert.pem`) and an optional developer-supplied keystore.

**Testing**: JVM unit tests in `:harness` (`./gradlew :harness:test` in the
existing CI workflow): one contract test per scenario (wire behavior via
OkHttp), one resumability test (drop → resume, log proves no byte twice,
hash matches), one log-API test, one registry↔`SCENARIOS.md` consistency test.
Delta testing only — nothing outside `:harness` is re-tested.

**Target Platform**: JVM 17 desktop tool (Linux/macOS/Windows dev machines);
serves Android phones on the same LAN over HTTP/TLS. The harness is **not**
an Android app component and never ships in the app (FR-013/FR-016).

**Project Type**: JVM CLI tool + library (programmatic start/stop API) as a
Gradle module in the Android project's root build.

**Performance Goals**: Negligible bar for a test tool: serve 10 MiB at line
rate on loopback except the `slow` scenario (256 KiB/s default ≈ 40 s for a
full file); handle ≥ 8 concurrent connections (connection-limit default N=2
is a scenario parameter, not a server limit); startup < 5 s including cert
generation (verified by T049).

**Constraints**: Gradle cannot run on this VM (verified: Java loopback
traffic corrupted, Java HTTPS through proxy fails) — **never run
`./gradlew` locally**; static verification only; build/test verification is
GitHub Actions CI. No mock data in tests — real server, real HTTP. No GPL
dependency; clean-room own code only (no Mister code/text/assets).
Constitution I (Android-only) applies to the app; the harness is the plan's
explicit JVM dev tool (§0.4) and lives outside all app modules.

**Scale/Scope**: ~15–20 new source files, ~10 test files, 2 docs
(`SCENARIOS.md`, `README.md`), 21 scenarios, 3 listeners, 1 log endpoint.

## Constitution Check

*GATE: passed before research; re-checked after design — no violations.*

- **I. Android-only, native Kotlin** — PASS with note: the harness is a JVM
  dev tool explicitly specified by plan §0.4 (not app code). It is Kotlin,
  lives in `harness/` outside the app modules, and is never compiled into
  the app (FR-013/FR-016; boundary enforced by module structure + no app
  module depending on `:harness`).
- **II. Clean-room** — PASS: all code written fresh; Ktor/Netty/Clikt are
  Apache-2.0; no Mister code, text, or assets; no YouTube/downloader code
  anywhere near this feature.
- **III. Research first, never guess** — PASS: every external fact in
  [research.md](research.md) is sourced; the two unverifiable-from-docs
  points are explicit SPIKEs with fallbacks, not guesses.
- **IV. Preview design is the law** — N/A: no app UI in this feature.
- **V. Modular architecture** — PASS: harness is its own module; inside it,
  scenario registry / server / log / byte-generator are separate units;
  engine never knows the harness (the harness only serves).
- **VI. Engine truth** — PASS (supports it): the harness serves truthful
  Range/ETag/`Content-Length` semantics so the engine can be proven
  against real server behavior; it invents no engine behavior.
- **VII. Low-end first** — N/A to the harness itself (desktop tool); the
  `slow` scenario exists precisely to prove the engine on slow networks.
- **VIII. Self-heal** — N/A: no app runtime component.
- **IX. Privacy and Play compliance** — PASS: test certificate is
  self-signed, generated per run, never trusted by production app code;
  harness binds LAN only on developer machines, no auth, no data leaving
  the LAN; no secrets in the repo (no committed keystore).
- **X. Verify before delivery** — PASS: contract test per scenario +
  resumability proof + quickstart manual verification; nothing is "done"
  without its evidence. Delta testing only.

## Project Structure

### Documentation (this feature)

```text
specs/002-fault-injection-harness/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/
│   └── http-api.md      # Phase 1 output (scenario URL scheme, log + sign endpoints)
└── tasks.md             # Phase 2 output (NOT created by /speckit-plan)
```

### Source Code (repository root)

```text
settings.gradle.kts                 # += include(":harness")
gradle/libs.versions.toml           # += ktor 3.6.0, clikt 5.1.0, ktor artifacts

harness/
├── build.gradle.kts                # kotlin("jvm") + application plugin; run task; tcnative classifier
├── README.md                       # start / LAN / phone cert install (FR-017)
├── SCENARIOS.md                    # all 21 scenarios + how to add one (FR-009/FR-010)
├── src/main/kotlin/com/dreamsofts/neodm/harness/
│   ├── Main.kt                     # Clikt entry point; port-in-use handling; prints URLs
│   ├── HarnessConfig.kt            # all per-run parameters + defaults (FR-019)
│   ├── HarnessServer.kt            # start/stop API (FR-020); owns 3 listeners; binds 0.0.0.0
│   ├── ScenarioRegistry.kt         # name -> ScenarioHandler; rejects __harness names; 404 unknown
│   ├── RequestLog.kt               # in-memory log, sequence numbers, JSON rendering
│   ├── DeterministicBytes.kt       # i mod 256 generator + SHA-256 without downloading
│   ├── RangeSupport.kt             # RFC 9110 single-range parse + If-Range (strong vs weak)
│   ├── Certs.kt                    # buildKeyStore cert (LAN SANs) + PEM export; --keystore reuse
│   ├── LanAddress.kt               # first non-loopback IPv4 + hostname for startup print
│   └── scenarios/
│       ├── Scenario.kt             # Scenario definition (name, handler, doc metadata)
│       ├── RangeScenarios.kt       # range-ok, no-range, range-200, out-of-range-416, weak-etag, head-405
│       ├── FaultScenarios.kt       # slow, dropped-connection, reset-connection, truncated-body
│       ├── ChangeScenarios.kt      # mid-download-change (generation flip), gzip-range, chunked
│       ├── ErrorScenarios.kt       # rate-limited-429, unavailable-503, connection-limit, disk-full
│       ├── SignedUrl.kt            # signed-url-expiry + /__harness/sign issuance/validation
│       └── RedirectChain.kt        # redirect-chain (incl. cross-listener hop)
└── src/test/kotlin/com/dreamsofts/neodm/harness/
    ├── HarnessTestBase.kt          # starts harness on ephemeral ports; OkHttp clients (http/https/h2)
    ├── ScenarioContractTest.kt     # one test per scenario: wire behavior vs SCENARIOS.md
    ├── ResumabilityTest.kt         # drop -> pause -> resume; log proves no byte twice; hash matches
    ├── RequestLogTest.kt           # /__harness/log fields + in-process API parity
    ├── RangeSupportTest.kt         # parser unit tests (incl. suffix/open-ended/If-Range)
    └── ScenariosDocTest.kt         # registry <-> SCENARIOS.md consistency (21 each, both ways)
```

**Structure Decision**: `:harness` as a JVM module inside the root Gradle
build (research.md Decision 7) — one wrapper, one version catalog, one CI
invocation; the `application` plugin provides `./gradlew :harness:run` with
no extra packaging plugin. The module is Android-free and no app module may
depend on it.

## Design

### 0. Spikes first (before any scenario code)

- **S-1 — HTTP/2-only via Ktor config** (research.md Decision 3): force the
  18444 listener's ALPN to offer only `h2`. Probe: HTTP/1.1-only TLS client
  must fail; HTTP/2 client must succeed. Fallback: raw-Netty h2-only
  listener sharing `ScenarioRegistry` + `RequestLog`.
- **S-2 — TCP RST via the Netty channel** (research.md Decision 4):
  reach the channel for one request (pipeline hook → SO_LINGER 0 → close).
  Probe: client observes `Connection reset`, log shows partial bytes.
  Fallback: abrupt close with unread data in the receive buffer (OS sends
  RST); if neither reproduces, report the gap honestly — never ship a FIN
  labeled "reset".

Both spikes are time-boxed (≤ half a day each) and their outcomes are
recorded in `research.md` (append a "Spike outcomes" section) before the
Tasks phase commits to the fallback or the primary path.

### 1. Server core

- `HarnessServer.start(config)` builds one Ktor Netty server via
  `applicationEngineEnvironment` with three connectors (cleartext 18080,
  TLS 18443, TLS-h2-only 18444; all configurable). TLS keystore comes from
  `Certs.kt` (generated per run with LAN SANs, or `--keystore`). On bind
  failure, fail fast with `Port <n> (<listener>) is already in use`.
- One routing table for all listeners. A Ktor plugin (or `onCallRespond`
  hook) appends a `LogEntry` for **every** request — including
  `__harness` endpoints and aborted/partial responses (bytes actually
  written).
- `stop()` closes all listeners and releases ports; safe to call twice.
  Programmatic API (FR-020): `HarnessServer.start(config): HarnessServer`,
  `server.stop()`, `server.urls: HarnessUrls`, `server.logSnapshot(): List<LogEntry>`.

### 2. Scenario dispatch

- Route `/{scenario}/{file}` → `ScenarioRegistry`: unknown name →
  `404 {"error":"unknown_scenario","known":[...]}` (never silent fallback,
  FR-007). `/{file}` with no scenario, and any `/__harness/*` other than
  the defined endpoints → clear 404 JSON. Only `file.bin` is served in
  this feature (any other filename → 404; the name is part of the URL
  contract, the content is always the deterministic file) — **except**
  `GET /redirect-chain/step2`, which routing dispatches to the
  `RedirectChain` handler before the `file.bin`-only rule applies
  (contracts/http-api.md §5; tasks T016/T030). `GET /__harness/log` is
  wired in the same routing task (T016) to the `RequestLog` (FR-005),
  returning the JSON array of entries in sequence order.
- Each `Scenario` = name + handler + doc metadata (server behavior,
  expected engine behavior, using phase) — the same metadata renders the
  `SCENARIOS.md` entry, so code and docs cannot drift silently (enforced
  by `ScenariosDocTest`).
- Per-scenario state (429/503 first-request counters, mid-download-change
  generation, connection-limit counter) lives in the scenario handler
  instance, reset on each harness start — deterministic per run (FR-015).

### 3. Byte serving

- `DeterministicBytes`: byte `i` = `i mod 256`; streamed in 8 KiB chunks
  from a generator (no 10 MiB allocation, no disk file). `sha256(size)`
  computes the expected hash without downloading (FR-006).
- `RangeSupport`: parse `Range`, `If-Range`; strong ETag
  `"<size>-<gen>"`; weak ETag `W/"<size>-<gen>"` ignored for `If-Range`
  (→ 200 full); out-of-range → `416` + `Content-Range: bytes */<size>`.
- Fault offset: `--fault-offset` (default 50% of file size) drives
  drop/reset/truncate/mid-download-change (FR-015).

### 4. TLS / HTTP-2

- TLS listener: `enableHttp2 = true` + tcnative BoringSSL (ALPN).
  H2-only listener: S-1 outcome. The `http2-only` scenario is BOTH a
  registered route (in `ScenarioRegistry`, behaving as `range-ok` on the
  cleartext and TLS listeners — registered in US3, tasks T032a, which is
  what makes `ScenariosDocTest` (21 each, both ways) and SC-006 provable
  at the US3 checkpoint; US4 wires only the listener, it does not register
  the scenario) AND listener behavior: on the h2-only listener HTTP/1.1
  must fail at the handshake (research.md Decision 12, item 8).
- Certificate: `buildKeyStore`, RSA 2048, 30-day validity, SANs
  `localhost`, `127.0.0.1`, LAN IPv4(s), hostname; PEM exported to
  `harness-cert.pem` (`--cert-out` overrides). Phone install documented
  in `harness/README.md` (FR-017). If the `buildKeyStore` SAN surface
  cannot be confirmed in Ktor 3.6.0, fall back to a documented `keytool`
  step (research.md Decision 5).

### 5. Endpoints (contract: contracts/http-api.md)

- `GET /<scenario>/file.bin` — the 21 scenarios (FR-004/FR-018).
- `GET /__harness/log` — JSON array of log entries (FR-005).
- `GET /__harness/sign?scenario=signed-url-expiry&file=file.bin` —
  issues a signed URL valid `--signed-url-ttl` (default 30 s).

### 6. CLI (Clikt)

Options (all with documented defaults, FR-019): `--host` (default
`0.0.0.0`), `--http-port` (18080), `--https-port` (18443),
`--h2-port` (18444), `--file-size` (10 MiB), `--fault-offset` (50%),
`--slow-rate` (256 KiB/s), `--connection-limit` (2), `--signed-url-ttl`
(30 s), `--retry-after` (5 s), `--keystore`, `--cert-out`. `--help`
lists them. Startup prints all three URLs (localhost + LAN address)
and the cert PEM path, then blocks until Ctrl-C (graceful stop).

### 7. Tests (delta only — this feature's new code)

- `ScenarioContractTest`: each scenario's wire behavior asserted against
  its `SCENARIOS.md` entry (status, headers, body bytes, Range semantics).
- `ResumabilityTest`: `dropped-connection` → client pauses (no failure, no
  restart-from-zero) → resume from paused offset → hash matches → log
  shows no byte range fetched twice (SC-002).
- `RequestLogTest` + `RangeSupportTest` + `ScenariosDocTest` (see tree).
- CI: extend the existing GitHub Actions job with
  `./gradlew :harness:test`. No local Gradle execution (VM limitation).

### 8. Risks (from research.md)

R1 h2-only via Ktor (spike S-1 + raw-Netty fallback) · R2 RST via channel
(spike S-2 + unread-data fallback) · R3 `buildKeyStore` SAN surface
(keytool fallback) · R4 Ktor 3.6.0 + Kotlin 2.4.21 + Gradle 9.9.2 (CI is
the verifier) · R5 tcnative classifier per OS · R6 port conflicts
(configurable ports + clear error) · R7 drop vs truncate wire similarity
(contract tests assert the `Content-Length` distinction:
`dropped-connection` declares none, `truncated-body` declares the full size) · R8 429/503
global counters vs parallel tests (sequential or fresh instances).

### 9. Out of scope (enforced)

No engine logic (probe/planner/workers/retry/resume) — the harness only
serves. No FTP/proxy scenarios (later phases). No app UI, no in-app
harness screen, no harness in release builds, no production cert, no
auth, no Wi-Fi/mobile automation, no scenarios beyond the first 21, no
harness performance benchmarking.

## Complexity Tracking

> No constitution violations. Nothing to justify here.

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| — (none) | — | — |

## Verification (quickstart.md)

- `./gradlew :harness:run` → three URLs printed; `curl` a `range-ok`
  download and compare SHA-256 with the generator's value (SC-001).
- Drop-connection scenario: download, observe pause, resume, hash match,
  log shows no duplicated range (SC-002).
- Probe each scenario per its `SCENARIOS.md` entry (SC-003); same run
  from a LAN phone over HTTP and TLS (SC-004); add a trivial scenario by
  the documented pattern with no core change (SC-005).
