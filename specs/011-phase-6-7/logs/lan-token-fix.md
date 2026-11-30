# LAN token fix — Stage-1 compile-proven

Date: 2026-11-29 ~12:50 UTC (17:50 PKT). Lane 7C continuation.
Owner-delegated decision 2026-11-29: the LAN endpoint enforces the
pairing token, same key as the relay.

## The gap (confirmed in code before the fix)

`McpServer.kt` KDoc: "the LAN endpoint validates no per-device
token yet — a known gap for the combined gate's pen-test run". Any
device on the Wi-Fi could call tools in categories the user had
enabled; only TLS + fingerprint + DNS-rebinding stood in the way.
The relay already checked the token per call
(`RelayTransport.authenticate` → `PairingManager.authenticate`).

## What changed

- `mcp/.../McpServer.kt`:
  - `McpServer` takes `pairing: PairingManager` (constructor).
  - New `installLanAuth()` interceptor, installed before
    `mcpStreamableHttp`: every request to `/mcp` must carry
    `X-NeoDM-Device` + `Authorization: Bearer <token>` (same
    headers as the relay's `mcp.ts`); missing/wrong → **401** with
    a JSON-RPC error body (`code -32001`, mirroring the relay)
    before any SDK handling; the message never says whether the
    device existed. The token chars are wiped after the check.
    On success the device id rides a coroutine-context element
    (`LanAuthDevice`) around `proceed()`.
  - The tool handler reads `coroutineContext[LanAuthDevice]?.deviceId
    ?: CALLER_ID_LAN` — the audit log now names the authenticated
    device instead of the generic `"lan"`.
  - KDoc updated (gap wording removed); `CALLER_ID_LAN` is now
    documented as the fallback only.
- `mcp/.../McpModule.kt`: `provideMcpServer` passes
  `pairing = pairing`.
- `mcp/.../McpServerTest.kt`:
  - `harness()` pairs a device up front (real `PairingManager`
    over the shared in-memory DAO + credential store) and every
    existing `rpc()` call now sends its device id + token.
  - `rpc()` takes `deviceId`/`token` params and tolerates
    non-JSON error bodies (runCatching) so 401 assertions don't
    trip on the error body.
  - The forged-Origin / forged-Host tests send a valid token so
    they still reach the SDK's DNS-rebinding guard (403).
  - 4 new legs: no token → 401; wrong token → 401; revoked device
    → 401; authenticated `tools/call` → 200 with the audit entry's
    `callerId == deviceId` (proves the interceptor's device id
    reaches the tool handler).
  - `FakePairedDeviceDao` moved from `PairingTest` (private) to
    `McpTestFakes.kt` (shared); `PairingTest` uses the shared fake.
- `mcp/src/main/assets/mcp-clients.md`: new "The pairing token on
  every call" subsection — headers, 401, where to find the pair,
  revoke-and-repair.

## Proof (Stage-1, compile only)

`logs/stage1-lanfix-attempt1.log`: **BUILD SUCCESSFUL in 1m 55s**
(96 tasks: 8 executed, 88 up-to-date), `:mcp:compileDebugKotlin`
+ `:mcp:compileDebugUnitTestKotlin` executed, 0 errors. Heap:
daemon 1024m / Kotlin daemon 512m
(`sandbox/run-build-lane7c-stage1.sh`).

This re-confirms the T082/T090 modules post-fix (no new task
ticks — the fix is a follow-up, not a numbered task).

## Still unproven (combined Phase 6–7 gate)

The 4 new auth legs are **compile-proven only** here — their
execution (401s, audit callerId) is the combined gate's job, where
`:mcp:testDebugUnitTest` runs. Per the brief, no test execution
was run in this Stage-1 pass.
