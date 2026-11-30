# 2.9 FTP/FTPS — compile gate record (T054)

Date: 2026-11-27. Chunk 5 of the Phase 2 combined build (spec 008).
Workflow: compile checks only — no test suite was executed.

## Result: GREEN

| Step | Command (via `sandbox/run-build.sh`) | Result |
|---|---|---|
| Main sources | `:core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin` | BUILD SUCCESSFUL in 1m 56s (95 tasks: 21 executed, 74 up-to-date) |
| Test sources | `:core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :harness:compileTestKotlin` | BUILD SUCCESSFUL in 2m 19s (69 tasks: 12 executed, 57 up-to-date) |
| Assemble | `assembleDebug` | BUILD SUCCESSFUL in 4m 1s (332 tasks: 204 executed, 25 from cache, 103 up-to-date) |

Logs: `compile-2-9-main.log`, `compile-2-9-test.log`, `compile-2-9-assemble.log`
(all under `specs/008-phase-2-5-to-2-13-combined/logs/`).

## Failures found and fixed during the gate (proper fixes, no workarounds)

1. **Run 1 — `FtpScenarios.kt`**: `socket.getInputStream` / `getOutputStream`
   written without `()` in the session reader/writer setup (2 sites).
   Fixed by adding the call parentheses.
2. **Run 2 — Commons Net API mismatches** (verified against the resolved
   3.12.0 jar with `javap`, not guessed):
   - `FTPClient.setRestartOffset(long)` returns **void** — it only records
     the offset in a field and never talks to the server (the `REST` is
     sent lazily inside `retrieveFileStream`, where a rejection only makes
     it return null). `REST` is now sent **explicitly** via `sendCommand`
     and its reply code checked in `FtpTransport.open()`, the probe, and
     `supportsRange` — a rejection becomes `RestUnsupportedException`
     (single-stream fallback, FR-903) instead of an indistinguishable
     null stream. The offset field is deliberately left at zero so the
     client does not re-send `REST` before `RETR`.
   - `FTPSClient.execAUTH(String)` returns **int** (234 on success) —
     now checked with `FTPReply.isPositiveCompletion`.
   - `FTPSClient.execPBSZ(long)` / `execPROT(String)` return **void** and
     throw `SSLException` on a non-200 reply — now called as statements
     inside the existing `IOException → FtpsTlsException` mapping.
   - `FTPClient.dataTimeout` is a `Duration`-typed property in 3.12.0 —
     now set via the explicit `setDataTimeout(0)` int overload.
   - `Transport.supportsRange` is now `suspend` (interface, both
     adapters, `HttpTransport`, `FtpTransport`): the FTP check opens a
     control connection and logs in, which resolves credentials
     (suspend). The engine never calls it; the probe does the REST test.
   - `FtpTransport.connectAndLogin` is now `internal open` (was
     `protected open`): its parameter type `FtpUrl` is internal, and a
     protected function in a public class may not expose an internal
     type. `FtpsTransport`'s override inherits the visibility.
3. **Leak fixed before the gate**: `FtpTransport.open()` returned
   `FtpErrorConnection` on login refusal and on a null `RETR` stream
   without disconnecting the client — both sites now call
   `disconnectQuietly(client)` first (the error connection does not own
   the client).

## Dependency evidence (T048)

- Pinned `commons-net:commons-net:3.12.0` (`gradle/libs.versions.toml`).
  3.12.0 is the newest (and only) 3.12.x release; 3.13.0 (2026-03-15)
  exists but is outside the contract's 3.12.x pin (FR-905 / §5.5) —
  upgrading would need a contract amendment, not a silent substitution.
- License proven from the resolved POM in the Gradle cache
  (`.../commons-net/3.12.0/.../commons-net-3.12.0.pom`, version 3.12.0):
  Apache License 2.0 (ASF header, https://www.apache.org/licenses/LICENSE-2.0).
- API surface verified with `javap` on the resolved 3.12.0 jar (see
  failure 2 above): `FTPSClient(boolean, SSLContext)`, `execAUTH`,
  `execPBSZ`, `execPROT`, `setRestartOffset`, `retrieveFileStream`,
  `completePendingCommand`, `sendCommand`, `replyCode`, `setSoTimeout`,
  `setDataTimeout(int)`, `enterLocalPassiveMode` all exist as used.

## Scope notes

- `FtpHarnessTest.kt` (7 tests: T046 ×3, T050 ×2, T052 ×2) is written
  and compiles; it is **not executed** in this chunk (workflow rule) —
  it runs in the combined Phase 2 gate.
- No schema change in 2.9; no schema JSON was regenerated.
- `SCENARIOS.md` header prose still says "22 scenarios" while the
  registry holds 27 — pre-existing staleness, untouched (out of scope).
