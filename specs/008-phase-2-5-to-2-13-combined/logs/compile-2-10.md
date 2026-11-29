# 2.10 Proxy support — compile gate record (T061)

Date: 2026-11-27. Chunk 6 of the Phase 2 combined build (spec 008).
Workflow: compile checks only — no test suite was executed. Test files
were written now and execute in the combined Phase 2 gate.

## Result: GREEN

| Step | Command (via `sandbox/run-build.sh`) | Result |
|---|---|---|
| Main sources | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin` | BUILD SUCCESSFUL in 1m 46s (95 tasks: 17 executed, 78 up-to-date) |
| Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :harness:compileTestKotlin` | BUILD SUCCESSFUL in 1m 28s (59 tasks: 4 executed, 55 up-to-date) |
| Assemble | `assembleDebug` | BUILD SUCCESSFUL in 1m 31s (332 tasks: 28 executed, 304 up-to-date) |

Logs: `compile-2-10-main.log`, `compile-2-10-test.log`, `compile-2-10-assemble.log`
(all under `specs/008-phase-2-5-to-2-13-combined/logs/`).

## Failures found and fixed during the gate (proper fixes, no workarounds)

1. **Run 1 — `ProxyScenarios.kt`**: `UnknownHostException` used in the
   SOCKS target-connect catch without an import. Fixed by adding the
   import (the only error in the run — every other module compiled).
2. **Run 2 — Commons Net `SocketClient` has `setSocketFactory` but no
   getter** (verified with `javap` against the resolved 3.12.0 jar: the
   field `_socketFactory_` is protected, `getSocketFactory` does not
   exist). Kotlin synthesises a property only from a getter (or a
   getter+setter pair), so `client.socketFactory = factory` does not
   compile. Both sites now call `client.setSocketFactory(factory)`
   explicitly (`FtpTransport.applySocketFactory`,
   `FtpProbeClient.probe`); the catch blocks already used the
   constructor param (`socketFactory != null`), not the client.
3. **Run 3 — test files written against remembered signatures, not the
   real ones** (all in the two new test files; main sources were green):
   - `CredentialRef` / `CredentialStore` / `InMemoryCredentialStore`
     live in `com.dreamsofts.neodm.data`, not
     `com.dreamsofts.neodm.data.settings` (verified against
     `core-data/.../data/CredentialRef.kt` and `FtpHarnessTest`).
   - `DownloadStatus` lives in `com.dreamsofts.neodm.data`, not
     `com.dreamsofts.neodm.engine` (verified against
     `FtpHarnessTest`).
   - `ProxyConfig.credentialRef` has **no default value** — every
     3-arg construction gained an explicit 4th arg (`null` or the
     ref).
   - `SocksProxySocketFactory` takes `(proxyHost: String, proxyPort:
     Int)`, not an `InetSocketAddress`.
   - `JUnit Assert.fail(String)` returns `Unit`, not `Nothing`, so
     the `else -> fail(...)` branch made the ATYP `when` infer `Any`
     for the address. Now `else -> error(...)`.
   - `store.put` is on `InMemoryCredentialStore`, not on the
     `CredentialStore` interface — the one test that declared the
     variable as the interface type now uses the concrete type.

## Spec gaps decided in-chunk (owner-delegated "decide the best option")

Recorded in code comments and in the chunk report; none silently
resolved:

1. **No proxy-kind field anywhere.** Settings store only host/port/ref
   and the row stores only host/port/ref, yet T055 requires proving
   both an HTTP and a SOCKS proxy. Decision: new `EngineSettings`
   key `proxy_type` (`String?`, `"http"` | `"socks"`, null = `"http"`,
   setter validates); a per-download override changes only
   host/port/ref and inherits the global kind. Phase 3's Settings UI
   must expose the kind selector.
2. **Loopback-bypass scope.** The bypass covers the `localhost`
   hostname (case-insensitive, optional trailing dot) and `::1`
   only — NOT the `127.0.0.1` literal, or the harness proxy legs
   (the file server is addressed by IP literal) could never work.
   A local server addressed by IP literal goes through the proxy;
   by name it bypasses. Pinned in `ProxySupportTest`.
3. **OkHttp API corrections, verified by `javap` against the
   resolved OkHttp 5.4.0 jar:** there is NO `nonProxyHosts` method
   on `OkHttpClient.Builder` — the bypass is a custom
   `ProxySelector` instead. For a SOCKS proxy OkHttp creates
   `new Socket(proxy)` itself and does NOT consult a configured
   `SocketFactory` — so SOCKS-for-HTTP goes through the same
   selector (OkHttp's native SOCKS handling); the SOCKS
   `SocketFactory` goes to Commons Net for FTP (FR-1002, where it
   IS the mechanism).

## Test-only wiring fix found while writing the tests

`EngineTestKit` built its `ProxyClientFactory` without the
`ftpSslContext` the direct FTPS adapter receives, so an FTPS
download via a SOCKS proxy would have trusted only the default
roots (no harness test cert) and failed the TLS handshake. The kit
now passes `ftpSslContext` to the factory (test-only file).

## Notes for the combined gate

- `ProxyHarnessTest` is real-harness-only (`assumeTrue(server is
  RealHarness)`), following the `FtpHarnessTest` pattern. It needs
  a 64 MiB harness file (`NEODM_HARNESS_FILE_SIZE=67108864`); the
  legs assert on log attribution and hashes, not absolute counts,
  except where the count itself is the assertion (wrong-credentials
  leg: exactly 2 proxy attempts, both 407).
- The wrong-credentials leg depends on the authenticator refusing a
  second 407 challenge (the request already carries
  `Proxy-Authorization`) and on the probe failing the row before
  any worker starts.
- The HTTP-proxy leg asserts exact equality between the file-server
  log count and the proxy-log count for the scenario; a resplit
  steal adds one entry to BOTH logs, so the equality holds under
  stealing too.
- SOCKS byte sums are asserted after `awaitStatus(COMPLETED)`:
  relayed bytes are counted before the engine reads them, so by
  COMPLETED the sum covers the file (probe's 1 byte adds +1).
- The harness now binds four extra ports by default (18031–18034);
  the gate environment must leave them free (they are part of
  `HarnessConfig.validate()`'s distinct-ports check).
