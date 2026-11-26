# Data Model: Fault-Injection Harness (002-fault-injection-harness)

**Spec**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) |
**Contracts**: [contracts/http-api.md](contracts/http-api.md)

The harness has no database. These are the in-memory entities the code is
built around. Field names here are the names the implementation uses; the
wire forms (URL paths, JSON keys) are defined in `contracts/http-api.md`.

## 1. Harness (`HarnessServer`)

The running tool instance. One per process (CLI) or per test (programmatic).

| Field | Type | Notes |
|---|---|---|
| `config` | `HarnessConfig` | All per-run parameters (see §5); immutable after start |
| `listeners` | `List<Listener>` | cleartext / TLS / TLS-h2-only, each with scheme, host, port |
| `registry` | `ScenarioRegistry` | The 21 scenarios; built once per start |
| `log` | `RequestLog` | Append-only, capped (see §4) |
| `keyStore` | `KeyStore` | Generated per run or loaded from `--keystore` |
| `startedAt` | `Instant` | Start time; used by signed-URL expiry checks |

Lifecycle: `start(config): HarnessServer` → `stop()`. `stop()` is
idempotent; starting twice on the same ports fails fast with a clear
"port in use" error naming the listener (FR-008). Starting twice in one
process with different ports is allowed (tests use ephemeral ports).

## 2. Scenario

One named, documented server behavior (FR-004). The registry holds exactly
the 21 first-list scenarios; adding one is a new `Scenario` entry plus a
`SCENARIOS.md` entry (FR-010).

| Field | Type | Notes |
|---|---|---|
| `name` | `String` | Canonical kebab-case, e.g. `dropped-connection`. Never starts with `__harness` (rejected at registry build) |
| `handler` | `ScenarioHandler` | `(call, ctx) -> Unit`; owns any per-run state (counters, generation) |
| `serverBehavior` | `String` | What the server does (renders into `SCENARIOS.md`) |
| `expectedEngineBehavior` | `String` | What correct engine behavior looks like |
| `usedByPhase` | `String` | Which later phase uses it (e.g. "Phase 1.4 pause/resume") |

State transitions: a scenario handler is stateless except for the documented
per-run state:
- `rate-limited-429` / `unavailable-503`: `servedCount: Int` — first
  request gets the error status, later requests behave as `range-ok`.
- `mid-download-change`: `generation: Int` (1 → 2) — flips once, when a
  response has served ≥ fault-offset bytes of generation 1.
- `connection-limit`: `activeConnections: AtomicInteger` — incremented on
  connection open, decremented on close; request `N+1` gets 403.
- `signed-url-expiry`: no handler state; validity is in the signed token
  (HMAC over path + expiry, per-run random key).

## 3. Source File (deterministic bytes)

No stored file — a pure function of offset (FR-006).

| Field | Type | Notes |
|---|---|---|
| `size` | `Long` | Default 10 MiB (`10 * 1024 * 1024`); `--file-size` |
| `byteAt(i)` | `Byte` | `(i and 0xFF).toByte()` |
| `generation` | `Int` | 1 normally; 2 after the mid-download-change flip, where `byteAt(i) = ((i + 1) and 0xFF).toByte()` |
| `strongEtag` | `String` | `"<size>-<generation>"`, e.g. `"10485760-1"` |
| `weakEtag` | `String` | `W/"<size>-<generation>"` |
| `sha256` | `String` | Computed by streaming the generator; never requires downloading |

Validation: `size > 0`; `faultOffset` in `[0, size]` (default `size / 2`).

## 4. Request Log Entry (`LogEntry`)

One entry per HTTP request received, including `__harness` requests and
aborted/partial responses (FR-005).

| Field | JSON key | Type | Notes |
|---|---|---|---|
| `sequence` | `sequence` | `Long` | Monotonic from 1, `AtomicLong`; tests slice by this |
| `timestamp` | `timestamp` | `String` | ISO-8601 UTC (`Instant.toString()`) |
| `method` | `method` | `String` | e.g. `GET`, `HEAD` |
| `path` | `path` | `String` | Path + query, verbatim (query may carry signed tokens — the `sig` value is redacted as `sig=<redacted>` before logging) |
| `range` | `range` | `String?` | `Range` request header verbatim, or `null` |
| `status` | `status` | `Int` | Response status actually sent |
| `bytesServed` | `bytesServed` | `Long` | Body bytes actually written (partial counts count) |
| `scenario` | `scenario` | `String?` | Scenario name, or `null` for `__harness`/unknown paths |

Storage: `ConcurrentLinkedQueue<LogEntry>`, cap 100,000 entries (oldest
dropped, documented). Read paths: `GET /__harness/log` (JSON array) and
in-process `logSnapshot(): List<LogEntry>` — same data, same order.

## 5. HarnessConfig (per-run parameters, FR-019)

| Parameter | CLI flag | Default | Notes |
|---|---|---|---|
| `host` | `--host` | `0.0.0.0` | Bind host; `127.0.0.1` for loopback-only |
| `httpPort` | `--http-port` | `18080` | Cleartext listener |
| `httpsPort` | `--https-port` | `18443` | TLS listener (HTTP/1.1 + HTTP/2 via ALPN) |
| `h2Port` | `--h2-port` | `18444` | TLS HTTP/2-only listener |
| `fileSize` | `--file-size` | `10 MiB` | Bytes; accepts `10485760` or `10MiB` |
| `faultOffset` | `--fault-offset` | 50% of `fileSize` | Bytes; accepts a percent (`50%`) or byte count |
| `slowRate` | `--slow-rate` | `256 KiB/s` | Bytes/second for the `slow` scenario |
| `connectionLimit` | `--connection-limit` | `2` | Max concurrent connections before 403 |
| `signedUrlTtl` | `--signed-url-ttl` | `30 s` | Seconds a signed URL stays valid |
| `retryAfter` | `--retry-after` | `5 s` | `Retry-After` value for 429/503 |
| `keystorePath` | `--keystore` | (generated) | Reuse a keystore instead of generating |
| `certOut` | `--cert-out` | `harness-cert.pem` | Where the exported test cert PEM is written |

Validation at startup: ports 0–65535 and distinct among non-zero ports — port 0 means OS-assigned ephemeral (the actual port is read back from `server.urls`; tests use port 0, the CLI defaults are the fixed ports 18080/18443/18444); `fileSize > 0`;
`faultOffset` in `[0, fileSize]`; `slowRate > 0`;
`connectionLimit >= 1`; `signedUrlTtl > 0`; `retryAfter >= 0`.
Invalid values fail fast with a usage error, before any listener binds.

## 6. Signed URL (signed-url-expiry)

| Field | Type | Notes |
|---|---|---|
| `path` | `String` | `/signed-url-expiry/file.bin` |
| `exp` | `Long` | Epoch seconds; `now + signedUrlTtl` at issuance |
| `sig` | `String` | HMAC-SHA256 over `path + "?" + exp`, per-run random 256-bit key; hex-encoded |
| `issuedAt` | `Instant` | For logging only; never trusted for validation |

Validation on request: missing/invalid signature → `403`; `now > exp` →
`410 Gone`; valid → `range-ok` behavior. The signing key is per-run,
in-memory only, never logged (the `sig` query value is redacted in the
request log).

## 7. Relationships

```text
HarnessServer 1 ── * Listener (cleartext, TLS, TLS-h2-only)
HarnessServer 1 ── 1 ScenarioRegistry ── * Scenario (21)
HarnessServer 1 ── 1 RequestLog ── * LogEntry
Scenario * ── 1 SourceFile (shared deterministic generator; per-scenario generation)
HarnessServer 1 ── 1 HarnessConfig
HarnessServer 1 ── 1 KeyStore (TLS listeners only)
```

## 8. What is deliberately NOT modeled

- No download engine state (downloads, segments, retry budgets) — that is
  Phase 1+; the harness only serves (spec Out of Scope).
- No user accounts, no auth, no persistence — the harness is a local test
  tool on a trusted LAN; all state is per-run and in-memory.
- No `wifi-mobile-switch` server state — it is a documented manual
  procedure; its route serves `range-ok` content (research.md Decision 12).
