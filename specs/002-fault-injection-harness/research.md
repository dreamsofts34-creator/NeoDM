# Research: Fault-Injection Harness (002-fault-injection-harness)

**Date**: 2026-11-26 | **Spec**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md)

All external facts below were sourced on 2026-11-26 (web search + Ktor docs).
Nothing in this file is guessed. Where an API detail could not be confirmed
from documentation alone, it is marked **SPIKE** — to be settled by a small
experiment in the implementation phase before the code that depends on it is
written.

## Decision 1 — Server framework: Ktor 3.6.0, Netty engine

- **Decision**: Ktor `3.6.0` (latest stable, released 2026-09-17) with the
  `ktor-server-netty` engine. Kotlin 2.4.21, JVM toolchain 17 (same as the
  app scaffold, specs/001).
- **Rationale**: The plan (§0.4) names Ktor as the intended tool. Netty is
  the only Ktor server engine with HTTP/2 support (Ktor docs, "Server
  engines": Netty ✅ HTTP/2, Jetty ✅, Tomcat ✅, **CIO ✖️**), so CIO is
  ruled out by FR-002/FR-004 item 8. Netty also gives the low-level channel
  access the reset/truncation scenarios need (Decision 4). Ktor 3.6.0 adds
  h2c + HTTP/2-over-TLS on one server (`enableH2c` + `enableHttp2`), which
  matches the three-listener shape.
- **Alternatives considered**:
  - *Jetty engine* — also HTTP/2-capable with simpler ALPN, but no
    channel-level control story for RST and a second engine idiom in a
    codebase that already plans Ktor/Netty for `:automation` (plan §7).
    Rejected.
  - *Raw Netty (no Ktor)* — full socket control, but every HTTP nicety
    (routing, Range parsing, TLS, logging) would be hand-rolled. Rejected;
    raw Netty is kept only as a fallback for the h2-only listener (Decision 3).
  - *CIO engine* — no HTTP/2. Rejected by FR-002.
- **Sources**: ktor.io "What's new in Ktor 3.6.0" (released 2026-09-17);
  ktor.io "Server engines" (HTTP/2 support table); ktor.io "HTTP/2".

## Decision 2 — Three listeners in one process

- **Decision**: One `embeddedServer(Netty, applicationEngineEnvironment { })`
  with three connectors: cleartext HTTP, TLS (HTTP/1.1 + HTTP/2 via ALPN),
  TLS HTTP/2-only. All scenario routes are registered once; routing
  branches on `call.request.local.port` only where a scenario is
  listener-specific (the h2-only listener's HTTP/1.1 rejection is a
  transport property, not a route).
- **Rationale**: FR-002 requires one process, three listeners, separate
  ports. Ktor's `applicationEngineEnvironment` supports multiple connectors
  in one server (documented "Multiple connectors" pattern). One routing
  table = one scenario implementation serving desktop tests and LAN phones
  identically (FR-011, User Story 4).
- **Defaults** (FR-003, chosen to avoid the usual dev-server ports 8080 /
  8443): cleartext `18080`, TLS `18443`, TLS HTTP/2-only `18444`. All
  configurable per run (FR-019). Bind host `0.0.0.0` by default so LAN
  phones can reach it (FR-001); `--host 127.0.0.1` narrows to loopback.
- **Startup output** (FR-003): print all three URLs, with the machine's LAN
  IPv4 address (from `NetworkInterface`, first non-loopback IPv4) as well as
  `localhost`, e.g. `http://192.168.1.5:18080/`. Port-in-use (FR-008): catch
  the bind failure and exit with `Port <n> is already in use` naming the
  listener; exit code non-zero. Ktor/Netty surfaces bind failure as an
  exception at `start()` — the CLI wraps it, it is not left as a stack
  trace.
- **Sources**: ktor.io "Server engines" (embeddedServer / multiple
  connectors); Ktor "Configuration" API docs.

## Decision 3 — HTTP/2-only listener (highest risk — SPIKE S-1)

- **Decision**: First attempt — a dedicated `sslConnector` on port 18444
  with `enableHttp2 = true` on a Netty engine whose ALPN offers **only
  `h2`**. Ktor's stock `sslConnector` + `enableHttp2` negotiates HTTP/2
  *when the client offers it* but still falls back to HTTP/1.1 when the
  client offers only `http/1.1` — that is **not** HTTP/2-only (FR-002:
  "no HTTP/1.1 fallback").
- **Rationale**: In Netty, true HTTP/2-only is an `ApplicationProtocolConfig`
  listing only `ApplicationProtocolNames.HTTP_2` (Baeldung "HTTP/2 in
  Netty": SslContext built with only `HTTP_2` "will only support HTTP/2").
  Ktor's `sslConnector` takes a `KeyStore`, not a Netty `SslContext`, so
  whether Ktor exposes the ALPN protocol list is **unverified from docs**.
- **SPIKE S-1 (do first, ≤ half a day)**: try to force h2-only through
  Ktor Netty configuration (`configureBootstrap` / pipeline hooks /
  `NettyApplicationEngine.Configuration` options). Acceptance probe: an
  HTTP/1.1-only TLS client (OkHttp with `protocols = [HTTP_1_1]`) to port
  18444 must fail the handshake/connection; an HTTP/2 client must succeed.
- **Fallback if the spike fails**: implement the h2-only listener as a
  small raw-Netty server (Netty `Http2FrameCodec` + `Http2MultiplexHandler`,
  ALPN `h2`-only) that shares the **same** `ScenarioRegistry` and
  `RequestLog` as the Ktor server — same scenario behavior, different
  transport. This is a contained fallback, not a redesign: scenario logic
  stays in one place; only the h2-only transport is bespoke. The fallback
  must be decided by the spike, not discovered mid-implementation.
- **ALPN dependency**: Netty needs `netty-tcnative-boringssl-static`
  (Ktor "HTTP/2" docs) with an OS classifier (`linux-x86_64`,
  `osx-x86_64`, `windows-x86_64`) selected in `harness/build.gradle.kts`
  from `System.getProperty("os.name")` — exactly the pattern in the Ktor
  docs. JDK 17 has built-in ALPN, but Ktor documents tcnative as the
  Netty path; include it.
- **Sources**: ktor.io "HTTP/2" (tcnative + classifier pattern, h2c flags);
  Baeldung "HTTP/2 in Netty" (h2-only `ApplicationProtocolConfig`).

## Decision 4 — Mid-body faults: dropped / reset / truncated (SPIKE S-2)

- **Decision**: `dropped-connection` and `truncated-body` are done inside
  Ktor as early closes, but they differ in declared `Content-Length` —
  that distinction is the contract (R7). `dropped-connection`: stream the
  body with NO `Content-Length` header declared, flush the bytes up to the
  fault offset, then close the connection (FIN); the client sees EOF with
  no declared length, and the next request resumes normally (retryable).
  `truncated-body`: declare the FULL `Content-Length` (`<full size>`),
  stream only up to the fault offset, then close — the client sees EOF
  before `Content-Length` bytes and must detect incompleteness. Both yield
  a clean FIN mid-body; only `truncated-body` declares a length it does
  not fulfil.
- **Rationale**: These two need only an early close, which Ktor streaming
  responses support.
- **`reset-connection` needs a real TCP RST**, which Ktor has **no public
  API** for. A RST requires `SO_LINGER 0` + close on the socket
  (`SocketChannelConfig.setSoLinger(0)` — Netty API). The Netty channel is
  reachable only through Ktor internals (`NettyApplicationRequest` holds a
  `ChannelHandlerContext`; the `Streamlord` project documents reaching into
  the engine for exactly this kind of cut, noting "no API Ktor has does"
  it). So:
- **SPIKE S-2 (do first, ≤ half a day)**: find a supported-enough way to
  reach the channel for one request — candidates in order: (a) Ktor Netty
  `configureBootstrap` pipeline hook that records `ChannelHandlerContext`
  per call (attribute-keyed, as in the KTOR-2187 community pattern);
  (b) cast `call.request` to `NettyApplicationRequest` (internal API —
  version-fragile, pin Ktor and add a regression test); (c) reflection as a
  last resort. Acceptance probe: OkHttp client observes
  `java.net.SocketException: Connection reset` (not a clean EOF) and the
  harness log shows the partial byte count.
- **Fallback if the spike fails**: keep the scenario but implement it as
  an abrupt close with unread data in the socket receive buffer (closing a
  TCP socket with unread received data causes the OS to send RST) — a
  documented, deterministic socket-level behavior, verified by the same
  probe. If even that is not reproducible, the scenario ships as
  "abrupt close" and the gap is reported honestly to the owner — a silent
  FIN labeled "reset" is never acceptable (FR-004 item 5 must behave as
  documented).
- **Sources**: Netty `SocketChannelConfig` API (`setSoLinger`); Ktor API
  docs (`NettyApplicationRequest`, `NettyApplicationResponse`);
  streamlord.sobernetics.no (engine reach-in precedent).

## Decision 5 — TLS test certificate: runtime-generated, LAN-capable

- **Decision**: Generate the keystore at harness startup with Ktor's
  `buildKeyStore { certificate("neodm-harness") { ... } }`
  (`ktor-network-tls-certificates`), RSA 2048, validity 30 days, SANs =
  `localhost`, `127.0.0.1`, the machine's LAN IPv4 address(es), and the
  machine hostname. Export the certificate as PEM (`harness-cert.pem` in
  the working directory, `--cert-out` to change it) for the documented
  phone-install step (FR-017). A `--keystore <path>` option reuses a
  developer-supplied keystore instead.
- **Rationale**: Ktor's older `generateCertificate()` is **unsuitable**:
  its own API docs state the cert is "Only localhost and 127.0.0.1",
  3-day validity, 1024-bit key — a phone on the LAN would reject it and
  it expires in 3 days. The `buildKeyStore` builder API (current Ktor
  "SSL and certificates" docs) is the supported replacement. Never a
  committed keystore with a private key in the repo; never a production
  certificate; the app never trusts it (FR-013).
- **Unverified detail**: the exact `buildKeyStore` DSL surface for SANs /
  validity in Ktor 3.6.0 (`certificate(alias) { domains / ... }`) — confirm
  against the 3.6.0 API docs during implementation; if the DSL cannot set
  SANs, fall back to generating the keystore with JDK `keytool` invoked by
  a Gradle task / documented manual step (Ktor docs give the exact
  `keytool -genkeypair ... -ext SAN=...` form). Either way the *behavior*
  (LAN-trusted cert + exported PEM) is the contract.
- **Sources**: ktor.io "SSL and certificates in Ktor Server"
  (`buildKeyStore`, `saveToFile`); api.ktor.io `generateCertificate`
  (localhost-only, 3 days, 1024-bit — explicitly "Only for testing").

## Decision 6 — CLI parsing: Clikt 5.1.0

- **Decision**: Clikt `5.1.0` (`com.github.ajalt.clikt:clikt`), Apache-2.0.
- **Rationale**: Actively maintained, type-safe, POSIX-compliant, `--help`
  for free; community consensus is Clikt over `kotlinx-cli` (less active).
  The harness has ~10 options (FR-019) — a hand-rolled argv parser would
  be a bug farm; Clikt is the standard Kotlin choice.
- **Alternatives considered**: `kotlinx-cli` (JetBrains, quieter
  maintenance — rejected); hand-rolled parsing (rejected); picocli
  (annotation/reflection-based, unidiomatic for Kotlin — rejected).
- **Sources**: clikt docs (ajalt.github.io/clikt); Clikt 5.0 upgrade notes.

## Decision 7 — Build shape: `:harness` JVM module inside the root build

- **Decision**: `include(":harness")` in root `settings.gradle.kts`; a
  plain JVM module (`kotlin("jvm")` 2.4.21 + `application` plugin) using
  the shared version catalog and the root Gradle 9.9.2 wrapper. It is
  **not** an Android module, has no Android plugin, and no app module may
  depend on it (add an ArchUnit rule to `:app` tests or a catalog-level
  check; at minimum document the boundary in `harness/README.md`).
- **Rationale**: FR-016 requires only separation + the `harness/` path.
  One build = one wrapper, one catalog, one CI invocation
  (`./gradlew :harness:test :harness:run`); a standalone nested build
  would duplicate wrapper/catalog and drift. The `application` plugin
  gives `./gradlew :harness:run` and an installable distribution with no
  extra (shadow/fat-jar) plugin.
- **Alternatives considered**: standalone Gradle build under `harness/`
  with its own wrapper/catalog — rejected (drift, double CI setup);
  a separate repo — rejected (scenarios must evolve with the phases in
  this repo).
- **Version-catalog additions** (all pinned, license-checked):
  `ktor = "3.6.0"`, `clikt = "5.1.0"`, plus Ktor artifacts
  `ktor-server-core`, `ktor-server-netty`, `ktor-network-tls-certificates`,
  `netty-tcnative-boringssl-static` (version follows Ktor's Netty —
  resolved transitively; pin explicitly only if CI shows a mismatch).
  Ktor/Netty/Clikt are all Apache-2.0 (constitution II — permissive).
- **Compatibility risk (verify in CI, not locally)**: Ktor 3.6.0 + Kotlin
  2.4.21 + Gradle 9.9.2 + JDK 17. Ktor 3.6.0 was built against Kotlin
  2.2.x; using a newer Kotlin compiler is the normal direction, but the
  combination is **unverified until CI runs** — Gradle cannot run on this
  VM (verified VM limitation), so no local build is attempted.
- **Sources**: project `gradle/libs.versions.toml`, `settings.gradle.kts`
  (Phase 0.3 scaffold); Ktor 3.6.0 release notes.

## Decision 8 — Deterministic source file: generated, never stored

- **Decision**: No file on disk. Bytes are generated on the fly:
  byte at offset `i` is `(i and 0xFF).toByte()` (FR-006). Default size
  10 MiB, `--file-size` configurable. Expected SHA-256 is computed by the
  same generator without downloading (`DeterministicBytes.sha256(size)`),
  shared by harness tests and usable by engine tests later.
- **Rationale**: 10 MiB of repeating bytes compresses/stores trivially,
  but generating avoids a committed binary blob, makes any size free, and
  makes the hash computable offline — exactly what FR-006 asks.
- **Slow rate (FR-006 joint choice)**: default `--slow-rate 256 KiB/s`.
  10 MiB at 256 KiB/s ≈ 40 s — "tens of seconds, not minutes" as the spec
  requires. A ranged partial download is proportionally faster.
  Chunked streaming: emit in 8 KiB chunks with a per-chunk delay
  (`chunkBytes / rate`).

## Decision 9 — Scenario dispatch: registry, not a switch in the router

- **Decision**: `ScenarioRegistry`: `Map<String, ScenarioHandler>` built
  from a list of `Scenario` definitions (name, handler, doc metadata).
  The Ktor route is one line: `/{scenario}/{file}` → registry lookup →
  404-with-clear-error for unknown names (FR-007: JSON
  `{"error":"unknown_scenario", ...}` + list of known names; never a
  silent fallback to `range-ok`). Adding a scenario (FR-010, User Story 5)
  = one `Scenario` entry + one `SCENARIOS.md` entry; the router, server
  startup, logging and file serving do not change.
- **Rationale**: User Story 5 / FR-010 demand extension without core
  changes. A registry is the smallest structure that delivers it, and it
  makes the contract test "every registered scenario has a SCENARIOS.md
  entry and vice versa" writable.
- **Reserved prefix**: `/__harness/*` is routed before scenarios
  (FR-005/FR-018): `GET /__harness/log`, `GET /__harness/sign`, anything
  else under `/__harness/` → 404 JSON `unknown_harness_endpoint`.
  Scenario names may never start with `__harness` (registry rejects at
  startup).

## Decision 10 — Request log: in-memory, hand-rolled JSON

- **Decision**: `RequestLog`: `ConcurrentLinkedQueue<LogEntry>` + an
  `AtomicLong` sequence counter; entries appended by a Ktor plugin /
  `onCallRespond` hook for every request including `__harness` ones and
  including failed/partial responses (bytes actually written, from the
  response pipeline). `GET /__harness/log` returns a JSON array; the
  in-process API exposes the same list (`HarnessServer.logSnapshot()`).
  Cap: 100,000 entries, oldest dropped first (documented; a long soak run
  must not grow memory unboundedly). No reset endpoint (spec: tests slice
  by sequence number).
- **Rationale**: FR-005's fields are fixed and small; hand-rolled JSON
  encoding (with proper string escaping) avoids adding
  kotlinx-serialization + its version pin for one endpoint. The log is
  the evidence for SC-002 (no byte fetched twice) — it must record the
  `Range` header verbatim and bytes served, even for aborted responses.
- **Alternatives considered**: kotlinx-serialization + ContentNegotiation
  (heavier dep for one endpoint — rejected); file-backed log (unneeded
  complexity, tests read HTTP — rejected).

## Decision 11 — Range / ETag semantics: hand-rolled, RFC 9110

- **Decision**: Implement single-range parsing (`bytes=<start>-<end>`,
  suffix ranges, open-ended) and `If-Range` handling by hand in
  `RangeSupport`, with unit tests. Ktor's `PartialContent` plugin is
  **not** used: the scenarios need per-scenario deviations (ignore Range,
  416, weak ETag) that a generic plugin would fight.
- **Rationale**: Range correctness is the harness's core truth (engine
  resume depends on it). A ~100-line parser with tests is more trustworthy
  than bending a plugin. Semantics: strong ETag `"<size>-<gen>"`;
  `If-Range` with a weak validator is ignored (→ 200 full body, per
  RFC 9110 §13.1.2 — weak validators must not be used for range
  requests); out-of-range → `416` with `Content-Range: bytes */<size>`.
- **Mid-download-change (FR-004 item 6)**: generation counter per run.
  Gen 1 bytes + ETag `"<size>-1"` until the first response has served ≥
  fault-offset bytes; then the generation flips **atomically** to gen 2
  (different byte pattern — e.g. `((i + 1) and 0xFF)`, + ETag
  `"<size>-2"`). A later `Range` + `If-Range: "<size>-1"` gets `200`
  (full gen-2 body) — the engine must detect the change and restart, never
  stitch. Deterministic: the flip happens at the offset, not on a timer.

## Decision 12 — Per-scenario behavior contract (the "what the server does")

These are the decisions the Implement team codes against; each is also the
`SCENARIOS.md` entry (FR-009). Defaults are per-run CLI parameters
(FR-019).

| # | Scenario | Server behavior (decided) |
|---|---|---|
| 1 | `range-ok` | Clean baseline. `206` + `Content-Range` for valid Range; `200` full otherwise. Strong ETag, `Accept-Ranges: bytes`, `Last-Modified`. |
| 2 | `no-range` | Always `200` full body; `Accept-Ranges: none`; Range header ignored. |
| 3 | `slow` | As `range-ok` but throttled to `--slow-rate` (default 256 KiB/s), 8 KiB chunks. |
| 4 | `dropped-connection` | Stream to `--fault-offset` (default 50% of file), with NO `Content-Length` declared, flush, close connection (FIN). Next request resumes normally (Range honored). |
| 5 | `reset-connection` | As #4 but close with RST (SO_LINGER 0) — see Decision 4 / SPIKE S-2. |
| 6 | `mid-download-change` | Generation flip at fault offset (Decision 11). |
| 7 | `weak-etag` | ETag `W/"<size>-<gen>"`; `If-Range` with it → `200` full. Otherwise range-ok. |
| 8 | `http2-only` | Registered as a route in `ScenarioRegistry` (behaves as `range-ok`) and served on all listeners, but the **h2-only listener** (port 18444) is the point: HTTP/1.1 there must fail at handshake; HTTP/2 works. On cleartext/TLS it behaves as `range-ok`. Registration happens in US3 (tasks T032a), so the US3 registry↔doc consistency test (21 each, both ways) can pass at the US3 checkpoint; US4 wires only the h2-only listener. |
| 9 | `gzip-range` | The entity is the **gzip stream** of the file: `Content-Encoding: gzip`, Range applies to the compressed bytes, `Content-Range` reflects compressed offsets. Pre-compress once per run (deterministic bytes → deterministic gzip with fixed mtime). Exists to catch engines that don't send `Accept-Encoding: identity` on ranged requests (plan §1.4). |
| 10 | `chunked` | No `Content-Length`; `Transfer-Encoding: chunked`; full body. |
| 11 | `head-405` | `HEAD` → `405` (+ `Allow: GET`); `GET` behaves as `range-ok`. |
| 12 | `range-200` | Range request → `200` full body, Range ignored. |
| 13 | `out-of-range-416` | In-range request behaves as `range-ok`; out-of-range Range → `416` + `Content-Range: bytes */<size>`. |
| 14 | `truncated-body` | `Content-Length: <full size>`, close after fault-offset bytes (EOF early). |
| 15 | `rate-limited-429` | **First** request in the run → `429` + `Retry-After: <n>` (default 5 s); later requests behave as `range-ok`. Deterministic retry test. |
| 16 | `unavailable-503` | **First** request in the run → `503` (+ `Retry-After: 5`); later requests `range-ok`. |
| 17 | `connection-limit` | Count concurrent connections (AtomicInteger). Connection `N+1` (default N=2) → `403` with JSON error; earlier connections unaffected. Counter decrements on close. |
| 18 | `signed-url-expiry` | `GET /__harness/sign?scenario=signed-url-expiry&file=file.bin` issues `{"url": "...?exp=<epoch>&sig=<token>"}` valid `--signed-url-ttl` (default 30 s from issue). Requests after expiry → `410 Gone`. Requests without a valid signature → `403`. In-window requests behave as `range-ok`. Token = HMAC-SHA256 over path+exp with a per-run random key (never logged). |
| 19 | `redirect-chain` | `GET /redirect-chain/file.bin` → `302` to `/redirect-chain/step2` (same listener) → `302` to `https://<host>:<tlsPort>/range-ok/file.bin` (cross-origin hop) → `200`. Chain length fixed at 3. The `RedirectChain` handler serves BOTH `/redirect-chain/file.bin` (hop 1) and `/redirect-chain/step2` (hop 2); the step2 path is exempt from the `file.bin`-only routing rule (contracts/http-api.md §5) — routing dispatches it to the handler before that rule applies, so hop 1's target never 404s. |
| 20 | `disk-full` | `507 Insufficient Storage` (RFC 4918) with a plain-text body stating this is a simulated storage failure. **Rationale**: a server cannot fail a client's disk writes; the observable signal is a storage-failure status. True on-device disk-full is tested on-device (plan §8.2), and `SCENARIOS.md` says so plainly. No real disk is ever filled. |
| 21 | `wifi-mobile-switch` | **Documentation-only scenario**: `/wifi-mobile-switch/file.bin` serves `range-ok` content (so a download can be in flight while the tester switches networks); the `SCENARIOS.md` entry is the manual on-device procedure (which network, when to switch, what to observe). The server cannot switch a phone's radio — the spec's edge case says exactly this. |

## Decision 13 — Testing: contract tests per scenario, OkHttp client

- **Decision**: JVM unit tests in `:harness` (`src/test`), JUnit 4
  (project standard), OkHttp 5.5.1 client (already in the catalog — the
  same stack the engine uses). One contract test per scenario asserting
  the documented wire behavior; one resumability test (drop → resume,
  log proves no byte fetched twice, hash matches); one log-API test;
  one registry↔`SCENARIOS.md` consistency test (every registered scenario
  documented and vice versa).
- **Rationale**: Delta testing only (constitution X): these tests cover
  only what this feature adds. HTTP/2 tests use an OkHttp client with
  `protocols = [HTTP_2]` (positive) and `[HTTP_1_1]` (negative, h2-only
  port). TLS tests use an OkHttp client trusting the harness's exported
  cert (test-only trust — never in app code).
- **CI**: `./gradlew :harness:test` runs in the existing GitHub Actions
  workflow (extend the 001 CI job, don't create a second workflow).
  No local Gradle run on this VM (verified limitation).

## Open items / risks

| # | Risk | Impact | Mitigation |
|---|---|---|---|
| R1 | h2-only may not be expressible via Ktor config (Decision 3) | FR-002 fails as written | SPIKE S-1 first; raw-Netty fallback sharing registry+log |
| R2 | RST needs engine internals (Decision 4) | `reset-connection` unprovable | SPIKE S-2 first; unread-data RST fallback; honest gap report if both fail |
| R3 | `buildKeyStore` DSL SANs/validity surface in Ktor 3.6.0 unverified | TLS cert may be localhost-only | Confirm in 3.6.0 API docs during implementation; `keytool` fallback |
| R4 | Ktor 3.6.0 + Kotlin 2.4.21 + Gradle 9.9.2 unproven together | CI build break | Pin versions; CI is the verifier; no local build claimed |
| R5 | `netty-tcnative-boringssl-static` classifier on CI/dev OSes | ALPN fails on some OS | OS-detected classifier per Ktor docs; CI runs Linux x86_64 |
| R6 | Ports 18080/18443/18444 taken on a dev machine | Startup failure | All ports configurable; FR-008 clear error message |
| R7 | `dropped-connection` vs `truncated-body` look identical on the wire to a naive client | Test confusion | They differ in declared `Content-Length`: `dropped-connection` declares none, `truncated-body` declares the full size — contract tests assert the distinction |
| R8 | 429/503 "first request then clean" counters are per-run global state | Parallel tests interfere | Counters are per-scenario, documented; contract tests run scenarios sequentially or use fresh harness instances per test class |

## Spike outcomes (Implement Team, 2026-11-26)

Both spikes were time-boxed and decided from the Ktor 3.6.0 / Netty
4.2.17 API documentation, NOT by a live probe: **no live probe could run
on this VM** — Gradle cannot run here (verified VM limitation: Java
loopback traffic is corrupted, Java HTTPS through the proxy fails), so
`./gradlew :harness:test` never executed locally. The live probes are
deferred to GitHub Actions CI, where the contract tests for
`reset-connection` (T023) and the h2-only listener (T035) are the
acceptance probes. Nothing below is claimed as probed until CI runs it.

### S-1 — HTTP/2-only via Ktor config: PRIMARY PATH NOT VIABLE, FALLBACK ADOPTED

- **Finding (from docs, api.ktor.io `NettyApplicationEngine.Configuration`)**:
  `enableHttp2` is an **engine-global** flag ("If set to `true`, enables
  HTTP/2 protocol for Netty engine"); `sslConnector` /
  `EngineSSLConnectorConfig` expose no per-connector ALPN protocol list,
  and there is no Ktor API to offer only `h2` on one listener while the
  TLS listener offers `h2` + `http/1.1`. Ktor's stock `sslConnector` +
  `enableHttp2` therefore cannot express "HTTP/2-only, no HTTP/1.1
  fallback" for port 18444 alone. The primary path fails on API grounds,
  before any code was written against it.
- **Decision**: the named fallback is adopted — the h2-only listener is a
  small raw-Netty server (`harness/.../H2OnlyServer.kt`) sharing the same
  `ScenarioRegistry` + `RequestLog` as the Ktor server. Its ALPN is
  `ApplicationProtocolConfig(Protocol.ALPN, SelectorFailureBehavior.NO_ADVERTISE,
  SelectedListenerFailureBehavior.FATAL_ALERT, "h2")` (Baeldung "HTTP/2 in
  Netty": an ALPN config listing only `HTTP_2` "will only support HTTP/2"),
  so a client offering only `http/1.1` fails at the handshake and an
  HTTP/2 client succeeds. Direct Netty deps are pinned to 4.2.17.Final —
  the exact Netty Ktor 3.6.0 bundles (verified against the
  ktor-server-netty-jvm 3.6.0 POM on mvnrepository.com) — so the fallback
  cannot drift from Ktor's Netty.
- **CI probe (T035)**: HTTP/2 OkHttp client succeeds on the 18444
  listener; HTTP/1.1-only OkHttp client fails at the handshake. If the
  probe fails, the gap is reported honestly — the listener is never
  relabeled as h2-only while it accepts HTTP/1.1.

### S-2 — TCP RST via the Netty channel: REFLECTIVE PATH IMPLEMENTED, PROBE DEFERRED TO CI

- **Finding (from docs)**: Ktor exposes no public API to send a TCP RST;
  the only mechanism is Netty-level (`SocketChannelConfig.setSoLinger(0)`
  + close). Ktor's `NettyApplicationRequest` / `NettyApplicationCall`
  carry the Netty `ChannelHandlerContext`, reachable only through
  engine internals.
- **Decision**: `reset-connection` is implemented via `ChannelAccess`
  (`harness/.../ChannelAccess.kt`), which reaches the Netty `Channel`
  reflectively (getter/field `context` on the Ktor call/request, then
  `ChannelHandlerContext.channel()`), sets `SO_LINGER 0` via reflection,
  and closes the channel — no compile-time dependency on Ktor internals,
  so a Ktor upgrade cannot break the harness build, only the runtime RST
  path. If the channel cannot be reached at runtime, the handler falls
  back to a plain close and logs a warning to stderr.
- **CI probe (T023 `reset-connection` contract test)**: the OkHttp client
  must observe `Connection reset` (an `IOException` on read) and the log
  must show partial bytes. If the probe shows a clean FIN instead of a
  RST, the scenario is reported as an honest gap — **never shipped as a
  FIN labeled "reset"** — and the unread-receive-buffer fallback is tried
  next. The abrupt-close-with-unread-data fallback was NOT implemented:
  for a GET request there is no unread received data to trigger the OS
  RST, so it cannot reproduce a reset for this scenario shape.

### R3 closed during implementation (buildKeyStore SAN surface)

- Verified against api.ktor.io (ktor-network-tls-certificates 3.3.x):
  `CertificateBuilder` exposes `daysValid: Long`, `domains: List<String>`,
  `ipAddresses: List<String>`, `keySizeInBits: Int`, `password: String`
  (required) and `hash: HashAlgorithm` (required,
  `io.ktor.network.tls.extensions.HashAlgorithm.SHA256`). The `keytool`
  fallback is NOT needed: `Certs.kt` sets SANs via `domains` +
  `ipAddresses`, RSA 2048, 30-day validity. (If Ktor 3.6.0 changed this
  surface, CI is the verifier.)

## Sources

- ktor.io, "What's new in Ktor 3.6.0" — https://ktor.io/docs/whats-new-360.html
- ktor.io, "HTTP/2" — https://ktor.io/docs/server-http2.html
- ktor.io, "Server engines" — https://ktor.io/docs/server-engines.html
- ktor.io, "SSL and certificates in Ktor Server" — https://ktor.io/docs/server-ssl.html
- api.ktor.io, `generateCertificate` — localhost/127.0.0.1 only, 3-day validity, 1024-bit
- api.ktor.io, Netty `Configuration` — `enableHttp2` / `enableH2c`
- Baeldung, "HTTP/2 in Netty" — https://www.baeldung.com/netty-http2 (h2-only `ApplicationProtocolConfig`)
- Netty API, `SocketChannelConfig.setSoLinger` (RST mechanism)
- Clikt docs — https://ajalt.github.io/clikt/ (Clikt 5.1.0)
- Project: `docs/plan.md` §0.4, `docs/architecture.md` §12, §13.7,
  `specs/001-project-scaffolding/plan.md` + `research.md` (toolchain pins)
