# NeoDM Fault-Injection Harness

A local JVM (Ktor + Netty) server that serves 21 deterministic
download-fault scenarios for desktop unit tests and phones on the LAN.
Clean-room own code, inspired only by the `labserver` idea — no Mister
code, text, or assets. See `SCENARIOS.md` for the full scenario list and
`specs/002-fault-injection-harness/` for the spec, plan, and HTTP contract.

## Start

```bash
./gradlew :harness:run
```

Expected startup output (ports are the defaults):

```text
NeoDM fault-injection harness
  cleartext : http://localhost:18080/  (LAN: http://192.168.1.5:18080/)
  TLS       : https://localhost:18443/ (LAN: https://192.168.1.5:18443/)
  HTTP/2-only: https://localhost:18444/
  test cert : ./harness-cert.pem  (install on test phones — see below)
```

Stop with Ctrl-C (graceful stop). If a port is taken, startup fails with a
clear message naming the listener, e.g.
`Port 18080 (cleartext) is already in use` — pick another port
(`--http-port 18081`) and retry.

Common options (all of them: `./gradlew :harness:run --args="--help"`):

| Option | Default | Meaning |
|---|---|---|
| `--host` | `0.0.0.0` | Bind host (`127.0.0.1` for loopback-only) |
| `--http-port` | `18080` | Cleartext HTTP port |
| `--https-port` | `18443` | TLS port |
| `--h2-port` | `18444` | TLS HTTP/2-only port |
| `--ftp-port` | `18021` | FTP control port (explicit FTPS via `AUTH TLS` on the same port) |
| `--file-size` | `10MiB` | Served file size |
| `--fault-offset` | `50%` | Byte offset where drop/reset/truncate/change fire |
| `--slow-rate` | `256 KiB/s` | `slow`-scenario rate |
| `--connection-limit` | `2` | Max concurrent connections before 403 |
| `--signed-url-ttl` | `30` | Signed-URL validity in seconds |
| `--retry-after` | `5` | `Retry-After` seconds for 429/503 |
| `--keystore` | (generated) | Reuse a keystore (alias `neodm-harness`, password `harness-changeit`) |
| `--cert-out` | `harness-cert.pem` | Where the test-cert PEM is written |

Try it:

```bash
curl -o /tmp/file.bin http://localhost:18080/range-ok/file.bin
curl -i http://localhost:18080/range-ok/nope.bin        # -> 404 {"error":"file_not_found"}
curl -s http://localhost:18080/__harness/log | head -c 400   # the request log
```

## Reach it from a phone on the LAN

1. Connect the phone to the same Wi-Fi as the machine running the harness.
2. Use the **LAN** URL from the startup print, e.g.
   `http://192.168.1.5:18080/range-ok/file.bin` (the `localhost` URL only
   works on the machine itself).
3. For TLS, install the test certificate on the phone first (next section).
   The desktop firewall must allow the harness ports; the harness never
   changes firewall settings itself.

## Install the TLS test certificate on a test phone

The harness generates a fresh self-signed certificate on every run
(RSA 2048, 30-day validity, SANs: `localhost`, `127.0.0.1`, the machine's
LAN IPv4 address(es), hostname) and exports it as `harness-cert.pem`
(`--cert-out` overrides the path).

- **Android:** copy `harness-cert.pem` to the phone (USB, adb, or any file
  transfer), then **Settings → Security → Encryption & credentials →
  Install a certificate → CA certificate**, pick the file, and confirm.
  The phone warns that the network may be monitored — that is expected
  for a test CA. (On some devices the path is **Settings → Security →
  More security settings → Encryption & credentials**.)
- **iOS:** not applicable — NeoDM is Android-only.

**Test certificate, testing only.** The certificate is installed
explicitly for testing. The app's production code never trusts it, and
the harness is never reachable from the app in a release build. The
keystore is generated per run and never committed (see `.gitignore`:
`*.jks`, `*.keystore`, `harness-cert.pem`).

## Module boundary — the harness is a dev tool, never part of the app

The harness lives in top-level `harness/` as the `:harness` JVM module.
**No app module may depend on `:harness`** — it is never compiled into
the app (FR-013/FR-016, constitution I). The boundary is enforced by a CI
step in `.github/workflows/ci.yml` that fails if any Android/app module
declares a dependency on `:harness`. Desktop unit tests use the
programmatic API instead:

```kotlin
val server = HarnessServer.start(HarnessConfig(httpPort = 0, httpsPort = 0, h2Port = 0))
try {
    // server.urls.httpBase, server.urls.httpsBase, server.urls.h2Base
    // server.logSnapshot()
} finally {
    server.stop()
}
```

## Tests

```bash
./gradlew :harness:test
```

One contract test per scenario (`ScenarioContractTest`), a resumability
test (`ResumabilityTest`: drop → pause → resume, log proves no byte
fetched twice), a log-API test (`RequestLogTest`), a range-parser unit
test (`RangeSupportTest`), and a registry↔`SCENARIOS.md` consistency test
(`ScenariosDocTest`). Delta testing only — nothing outside `:harness` is
re-run for this feature.

## Dependencies and licenses

| Dependency | Version | License |
|---|---|---|
| Ktor (`ktor-server-core`, `ktor-server-netty`, `ktor-network-tls-certificates`) | 3.6.0 | Apache-2.0 |
| Netty (via Ktor; direct deps for the raw-Netty h2-only listener) | 4.2.17.Final | Apache-2.0 |
| `netty-tcnative-boringssl-static` (ALPN) | follows Ktor's Netty | Apache-2.0 |
| Clikt (CLI) | 5.1.0 | Apache-2.0 |
| OkHttp (tests only) | 5.4.0 | Apache-2.0 |
| JUnit (tests only) | 4.13.2 | EPL-1.0 |

No GPL dependency; all harness code, scenario descriptions, and
documentation are written fresh (constitution II, FR-012).
