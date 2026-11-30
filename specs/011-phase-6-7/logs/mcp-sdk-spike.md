# MCP SDK spike — T002 (FR-722)

**Date**: 2026-11-29 (spike run ~01:33–01:45 PKT) | **Verdict: PASS — pin `io.modelcontextprotocol:kotlin-sdk-server-jvm:0.16.0`** | **Quarterly review**: re-check the pin every quarter (pre-1.0 SDK); next review 2027-02-28.

## What was proven (runtime, not docs-only)

Throwaway JVM project at `~/toolchain-scratch/mcp-spike/` (Gradle 8.14.3, JDK 17,
Kotlin 2.4.21, Ktor CIO 3.6.0, kotlinx-serialization-json 1.9.0 declared):
`compileKotlin` BUILD SUCCESSFUL (1m 11s), `installDist` BUILD SUCCESSFUL (32s),
server started on `127.0.0.1:18099`, live curl checks all passed:

| Check | Result |
|---|---|
| `initialize` (protocolVersion `2025-11-25`) | HTTP 200, `Mcp-Session-Id` issued, `serverInfo` mcp-spike 0.1.0, `capabilities.tools.listChanged: true` |
| `notifications/initialized` | HTTP 202 |
| `tools/list` | Both tools listed with correct schemas (`ping`: `{"type":"object"}`; `echo`: `properties.text` string, `required: ["text"]`) |
| `tools/call ping` | `{"text":"pong","type":"text"}` |
| `tools/call echo {"text":"hello spike"}` | `{"text":"You said: hello spike","type":"text"}` |
| Forged `Host: evil.example` | **HTTP 403** (DNS-rebinding protection works) |
| Forged `Origin: https://evil.example` | **HTTP 403** (Origin validation works) |

## API surface confirmed against the 0.16.0 tag source

- `Application.mcpStreamableHttp(path = "/mcp", enableDnsRebindingProtection = true,
  allowedHosts, allowedOrigins, eventStore, sseHeartbeatConfig,
  sessionIdleTimeout = 30 min, maxSessions = 10_000, block: RoutingContext.() -> Server)`
  (`KtorServer.kt:549-597`). Mounts GET/POST/DELETE at `/mcp`; simple request/response
  pairs return JSON (`enableJsonResponse = true`); session expires after idle timeout
  (404), new sessions beyond `maxSessions` refused with 503.
- **The SDK validates BOTH `Host` and `Origin`** (`KtorServer.kt:505-521` KDoc):
  `allowedHosts` defaults to `localhost`, `127.0.0.1`, `[::1]`; `allowedOrigins`
  compared by hostname only (scheme/port ignored); requests without an `Origin`
  header are allowed. **Nuance for the LAN server: with custom `allowedHosts`,
  `allowedOrigins = null` SKIPS origin validation** — so when the LAN server binds a
  LAN address with a custom host list, `allowedOrigins` must be passed explicitly
  (same host list), or the Origin check is silently off. FR-729 maps onto these two
  parameters; the app's own auto-off timer (30 min default) is separate from the
  SDK's `sessionIdleTimeout`.
- `Server(Implementation(name, version), ServerOptions(ServerCapabilities(
  tools = ServerCapabilities.Tools(listChanged = true)))) { addTool(...) }`
  (official docs, `kotlin.sdk.modelcontextprotocol.io`). `addTool(name, description,
  inputSchema: ToolSchema = ToolSchema(), ..., handler: suspend ClientConnection.(CallToolRequest) -> CallToolResult)`.
  The server factory lambda runs once per session.
- The SDK does NOT bring a Ktor engine transitively — the engine (`ktor-server-cio`)
  plus `ktor-server-content-negotiation` and `ktor-server-sse` (installed by
  `mcpStreamableHttp` itself) must be declared separately. SSE transport is
  deprecated in the SDK — Streamable HTTP only, per contract §8.1.

## Version skew findings (do NOT silently bump — parent/catalog decision)

1. **kotlinx-serialization 1.9.0 → 1.11.0 (CONFIRMED by resolution).** The SDK is
   built against serialization **1.11.0** (its own `gradle/libs.versions.toml` at
   tag 0.16.0: `serialization = "1.11.0"`). The spike declared 1.9.0 (project pin);
   Gradle resolved the whole graph to **1.11.0** (1.9.0 evicted, `(c)` markers in
   `spike-resolve.log`). Adopting the SDK therefore lifts the project's
   kotlinx-serialization from 1.9.0 to 1.11.0. The journal snapshot (spec 008,
   2.12) depends on serialization JSON — its 1.9.0 usage must be proven compatible
   with 1.11.0 at the T056/T061 compile gate, not assumed. If 1.11.0 breaks the
   journal, the catalog decision (pin 1.11.0 project-wide vs. force 1.9.0 for the
   journal module) belongs to the parent.
2. **Ktor 3.5.2 → 3.6.0 (no conflict).** The SDK is built against Ktor 3.5.2; the
   project pins 3.6.0; Gradle lifts the SDK's Ktor deps to 3.6.0 (`3.5.2 -> 3.6.0`).
   No action needed.
3. **Kotlin 2.4.21 / coroutines 1.11.0: exact match** (SDK built against both).
   No skew.
4. The SDK's transitive deps that ride along: `kotlin-logging 8.0.4`, `kaml 0.79.0`,
   `kotlinx-io 0.9.1`, `kotlinx-datetime 0.8.0-0.6.x-compat`, `ktor-server-auth`,
   `ktor-server-csrf`, `ktor-server-sessions` (pulled by `ktor-server-core` paths).
   None is a new licence risk (all Apache-2.0/MIT per their POMs — verify at T056
   from the resolved POMs if the gate requires it).

## What this spike does NOT prove (recorded honestly)

- **Android-target runtime is NOT proven here.** The spike ran on the JVM only.
  DEX/R8 survival, Hilt/KSP interaction, and the `:app` debug build are proven at
  the T056/T061 compile gate (`assembleDebug` with `:mcp` included), not by this
  spike. If the SDK fails on Android there, the fallback is the hand-rolled
  JSON-RPC over Ktor CIO (contract §8.2) — do not silently proceed past a failed
  Android build.
- No pairing, permission gate, audit log, relay, or browser tool was exercised —
  those are Chunk 6–8 work, not the spike.

## Decision

**Pin `io.modelcontextprotocol:kotlin-sdk-server-jvm:0.16.0` (MIT, Anthropic) +
Ktor CIO 3.6.0. No hand-rolled fallback needed.** T056 proceeds with the SDK.
Catalog entries to add at T056: `mcp-sdk = "0.16.0"` version ref +
`kotlin-sdk-server-jvm` library entry (plus `ktor-server-cio`,
`ktor-server-content-negotiation`, `ktor-server-sse` library entries if not already
present). The serialization 1.9.0 → 1.11.0 lift is recorded above for the parent.

## Spike artefacts (throwaway, not in the real tree)

- `~/toolchain-scratch/mcp-spike/` — `settings.gradle.kts`, `build.gradle.kts`,
  `src/main/kotlin/Main.kt`, `spike-resolve.log` (BUILD SUCCESSFUL 1m 42s),
  `spike-compile.log` (BUILD SUCCESSFUL 1m 11s), `spike-run.log`.
- Private Gradle home `~/toolchain-scratch/mcp-spike-gradle-home/` (own cache;
  shared home untouched). Spike server killed after the checks (port 18099 closed).
