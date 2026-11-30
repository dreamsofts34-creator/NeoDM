# Harness scenario inventory (T002) — 2026-11-27

Verified against `harness/.../ScenarioRegistry.kt` (`FIRST_LIST`, 26 scenarios).

## Confirmed present (all nine named in T002)

| Scenario | Registry entry |
|---|---|
| `rate-limited-429` | `ErrorScenarios.rateLimited429()` |
| `unavailable-503` | `ErrorScenarios.unavailable503()` |
| `dropped-connection` | `FaultScenarios.droppedConnection()` |
| `reset-connection` | `FaultScenarios.resetConnection()` |
| `connection-limit` | `ErrorScenarios.connectionLimit()` |
| `signed-url-expiry` | `SignedUrl.signedUrlExpiry()` |
| `slow-range` | `FaultScenarios.slowRange()` |
| `forbidden-first-request` | `ErrorScenarios.forbiddenFirstRequest()` |
| `forbidden-all-connections` | `ErrorScenarios.forbiddenAllConnections()` |

Also present and relevant to this spec: `resetOnConnect`, `diskFull`,
`wifiMobileSwitch`, `slow`, `truncatedBody`, `range200`, `outOfRange416`,
`midDownloadChange`, `weakEtag`, `http2Only`, `gzipRange`, `chunked`,
`head405`, `rangeOk`, `noRange`, `redirectChain`, `redirectLoop`.

## Missing hooks this spec needs (added by the named tasks, not here)

| Hook | Needed by | Owning tasks |
|---|---|---|
| `corrupted-byte` scenario | 2.7 checksum proof | 2.7 tasks (T039+) |
| FTP/FTPS server (own test-only code) | 2.9 FTP/FTPS | 2.9 tasks (T046+) |
| Local proxy front (fronting the file server) | 2.10 proxy proof | 2.10 tasks (T055+) |
| Captive-portal scenario | 2.11 network policy | 2.11 tasks (T062+) |

No scenario was added or changed by this task; this is an inventory only.
