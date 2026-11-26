# Quickstart: Fault-Injection Harness (002-fault-injection-harness)

**Spec**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) |
**Contract**: [contracts/http-api.md](contracts/http-api.md)

How to prove this feature works end-to-end. No Gradle command below runs
on this VM (verified limitation: Gradle cannot run here) — run them on a
dev machine or in CI.

## Prerequisites

- JDK 17, the project checked out, GitHub Actions CI green for
  `:harness` (or a dev machine where `./gradlew` works).
- For the phone checks: a phone on the same Wi-Fi/LAN as the machine
  running the harness.

## 1. Start the harness

```bash
./gradlew :harness:run
```

Expected startup output (ports are the defaults; yours may differ):

```text
NeoDM fault-injection harness
  cleartext : http://localhost:18080/  (LAN: http://192.168.1.5:18080/)
  TLS       : https://localhost:18443/ (LAN: https://192.168.1.5:18443/)
  HTTP/2-only: https://localhost:18444/
  test cert : ./harness-cert.pem  (install on test phones — see harness/README.md)
```

If a port is taken, startup fails with a clear message naming the listener,
e.g. `Port 18080 (cleartext) is already in use` — pick another port with
`--http-port 18081` and retry.

## 2. Clean download + hash match (SC-001)

```bash
curl -o /tmp/file.bin http://localhost:18080/range-ok/file.bin
sha256sum /tmp/file.bin
```

Expected: the download completes and the SHA-256 matches the value
computed by the `DeterministicBytes.sha256(10 MiB)` helper. (The harness
does not print the hash at startup — it prints the listener URLs and the
cert PEM path, see §1 — so the helper is the only expected-hash source.) A 404 for a missing file:

```bash
curl -i http://localhost:18080/range-ok/nope.bin   # -> 404 {"error":"file_not_found"}
curl -i http://localhost:18080/no-such-scenario/file.bin  # -> 404 {"error":"unknown_scenario"}
```

## 3. Drop → pause → resume (SC-002)

With a client that resumes (the engine from Phase 1.4, or `curl -C -`):

```bash
curl -C - -o /tmp/resumed.bin http://localhost:18080/dropped-connection/file.bin
```

Expected: the first attempt stops mid-file; the resumed attempt completes;
`sha256sum /tmp/resumed.bin` matches the clean hash. Then prove no byte was
fetched twice:

```bash
curl -s http://localhost:18080/__harness/log | python3 -c \
  "import json,sys; print([(e['range'], e['bytesServed']) for e in json.load(sys.stdin) if 'dropped-connection' in e['path']])"
```

Expected: the logged `Range` values tile the file with no overlap.

## 4. Spot-check scenarios (SC-003)

```bash
curl -s -D - -o /dev/null -H "Range: bytes=0-99" http://localhost:18080/range-ok/file.bin
# -> 206, Content-Range: bytes 0-99/10485760

curl -s -D - -o /dev/null -H "Range: bytes=0-99" http://localhost:18080/no-range/file.bin
# -> 200 (Range ignored), Accept-Ranges: none

curl -s -I http://localhost:18080/head-405/file.bin
# -> 405

curl -s -D - -o /dev/null -H "Range: bytes=99999999-" http://localhost:18080/out-of-range-416/file.bin
# -> 416, Content-Range: bytes */10485760

curl -s http://localhost:18080/__harness/sign?scenario=signed-url-expiry\&file=file.bin
# -> {"url": "...?exp=...&sig=..."} ; fetch it within 30 s -> 200; after expiry -> 410
```

The full per-scenario matrix is `./gradlew :harness:test`
(`ScenarioContractTest`) — every scenario asserted against its
`harness/SCENARIOS.md` entry.

## 5. TLS + HTTP/2-only + LAN phone (SC-004)

```bash
# TLS (trust the exported test cert just for this check):
curl --cacert harness-cert.pem https://localhost:18443/range-ok/file.bin -o /tmp/tls.bin
sha256sum /tmp/tls.bin   # matches the clean hash

# HTTP/2-only listener: HTTP/2 client works, HTTP/1.1-only client must fail:
curl --cacert harness-cert.pem --http2 https://localhost:18444/range-ok/file.bin -o /tmp/h2.bin
curl --cacert harness-cert.pem --http1.1 https://localhost:18444/range-ok/file.bin
# -> connection/handshake failure (no HTTP/1.1 fallback)
```

Phone: open the LAN URL from the startup output in the phone's browser or
a test client (e.g. `http://192.168.1.5:18080/range-ok/file.bin`); for TLS,
install `harness-cert.pem` on the phone first (steps in
`harness/README.md`). Desktop and phone downloads of the same scenario must
produce identical bytes/hashes.

## 6. Add a scenario without touching the core (SC-005)

Follow `harness/SCENARIOS.md` ("Adding a scenario"): add one `Scenario`
entry + one doc entry, rebuild, and confirm the new scenario serves while
all 21 existing ones still pass `./gradlew :harness:test`.

## 7. Automated verification

```bash
./gradlew :harness:test
```

Expected: all tests green — `ScenarioContractTest` (21 scenarios),
`ResumabilityTest` (SC-002), `RequestLogTest`, `RangeSupportTest`,
`ScenariosDocTest` (registry ↔ `SCENARIOS.md` consistency). This is the
only suite this feature runs (delta testing); nothing outside `:harness`
is re-run for this feature.
