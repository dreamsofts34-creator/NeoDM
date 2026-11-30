# Contract: Harness Connection Log + `tls-both` Listener

**Feature**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26
**Spec**: `spec.md` SC-003 | **Research**: `research.md` (§ Decision 8)

## Problem

SC-003 demands server-side proof of N distinct TCP connections, but the
harness `RequestLog`/`LogEntry` records only method/path/range/status/
bytes — no remote port, no connection id — and `H2OnlyServer` records
nothing at TCP-accept time. A failed TLS handshake never produces a
request at all, so connection counting cannot come from the request log.

## `ConnectionLog` (`:harness`, same pattern as `RequestLog`)

```kotlin
data class ConnectionEntry(
    val sequence: Long,          // monotonic from 1, AtomicLong
    val acceptedAt: Instant,
    /** Remote (client) TCP port — distinct ports == distinct connections. */
    val remotePort: Int,
    /** Which listener accepted it: "h2" | "tls-both". */
    val listener: String,
)

class ConnectionLog {
    fun add(remotePort: Int, listener: String): ConnectionEntry
    fun snapshot(): List<ConnectionEntry>
    fun toJson(entries: List<ConnectionEntry> = snapshot()): String
}
```

- In-memory, `ConcurrentLinkedQueue`, capped like `RequestLog`
  (100,000 entries, oldest dropped first).
- Both Netty listeners record in `ChannelInitializer.initChannel`,
  **before** ALPN — so connections that die in the handshake are still
  counted. `remotePort` comes from `ch.remoteAddress() as
  InetSocketAddress` (loopback test client: distinct ephemeral ports).
- Read paths: `GET /__harness/connections` (JSON array, same style as
  `GET /__harness/log`) and the in-process `snapshot()` — same data,
  same order. No reset endpoint: tests slice by sequence number.

## `tls-both` listener (new, proposed port 18445)

- Raw-Netty TLS listener reusing the `H2OnlyServer` construction pattern
  (same pinned Netty 4.2.17.Final, same `SslContext` helper), but ALPN
  offers `[h2, http/1.1]`:
  - `h2` negotiated ⇒ existing `Http2FrameCodec` + `H2StreamHandler`
    pipeline (unchanged behaviour).
  - `http/1.1` negotiated ⇒ HTTP/1.1 pipeline serving the same
    `ScenarioEngine` dispatch (same `range-ok` behaviour as the
    cleartext/TLS listeners).
- Serves the `http2-only` scenario route (behaves as `range-ok`) so the
  SC-003b download has deterministic bytes + a precomputable SHA-256.
- Port 18445 is proposed; the Implement team confirms it is free in the
  harness port set and records the final number in `HarnessConfig`
  (must not collide with http 18080 / https 18443 / h2 18444).
- `HarnessConfig` gains the port field; `HarnessUrls` gains the
  corresponding base URL.

## SC-003 acceptance (two parts — see research Decision 8)

- **SC-003a** (h2-only, port 18444): download at 8 and 16 connections.
  Expected: handshake fails for every worker (never h2 negotiated);
  `ConnectionLog` shows exactly N+1 distinct remote ports on listener
  `h2` **after the sequence number recorded before enqueue** (the +1
  is the probe — proven by the `RequestLog` cross-check, see below);
  download ends FAILED with a clear TLS reason after one failure
  episode (no infinite retry).
- **SC-003b** (tls-both, port 18445): download at 8 and 16 connections.
  Expected: every worker negotiates `http/1.1` (assert client-side via
  `Response.protocol()`); `ConnectionLog` shows exactly N+1 distinct
  remote ports on listener `tls-both` **after the pre-enqueue
  sequence number** (same counting rule as SC-003a); SHA-256 hash matches the source.

**Counting rule (probe pollution, race-free):** the engine probes first with the
probe client on default protocols, so the probe opens one extra TCP
connection on the same listener (negotiating h2 on both listeners)
that `ConnectionLog` records before ALPN — and the probe runs INSIDE
the download flow (`EngineImpl.enqueue`: `probeWithRetry` at `:183`,
before `startWorker` at `:220`), so no timing-based snapshot can
exclude it: `EngineImpl.emit` is `events.emit` on a `MutableSharedFlow`
with `extraBufferCapacity = 256` (`EngineImpl.kt:135`), so the
post-probe `StateChanged(QUEUED)` emit at `:219` returns immediately
and `startWorker` at `:220` launches workers in the same coroutine
before any test observer can react (tests poll Room every 50 ms;
localhost accepts land in well under 50 ms) — a post-probe snapshot
reads 0, not N. Count race-free instead: record the last
`ConnectionLog` sequence number BEFORE enqueue; after the download
reaches its terminal state (FAILED for SC-003a, COMPLETED for
SC-003b), count entries with a higher sequence (and the matching
listener label) and expect exactly **N+1** distinct remote ports.
Prove the +1 is the probe via the `RequestLog` cross-check: exactly
one request carries `Range: bytes=0-0` (the probe,
`OkHttpProbeClient.RANGE_HEADER`) — worker ranges are never `0-0`
(segments are ≥ 1 MiB) and on h2-only workers make zero requests at
all. On a healthy harness the probe succeeds on the first attempt (one
0-0 request, one connection); the cross-check asserts exactly one 0-0
request, so a probe retry would be caught, not silently miscounted.
(Alternative considered and rejected: recording the negotiated ALPN
protocol in `ConnectionEntry` and counting by protocol — deterministic,
but a harness design change the N+1 + cross-check rule does not need.)

**Precondition (pool reuse):** the 8- and 16-connection downloads run as separate test methods with a fresh `EngineTestKit` per method (existing `@Before`) — a shared kit would reuse the first download's pooled probe connection (default OkHttp `ConnectionPool`, 5-minute keep-alive) and pooled worker connections, so the second download would open fewer new TCP connections and the N+1 count would fail.

**Supervisor semantics (SC-003a determinism):** the supervisor
launches all N segment workers and awaits all of them before failing
the download on a terminal failure (FR-024) — no fail-fast
cancellation of siblings — so all N handshake attempts happen and
the count is deterministic.
