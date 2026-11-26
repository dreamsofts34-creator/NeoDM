# NeoDM Fault-Injection Harness — Scenario List

The harness is a local JVM (Ktor + Netty) server that serves **21
deterministic download-fault scenarios** for desktop unit tests and phones
on the LAN. One run serves all scenarios concurrently; a scenario is
selected by URL path:

```text
http://<host>:<port>/<scenario-name>/file.bin
```

The clean baseline download uses `range-ok`. Only `file.bin` is served —
any other filename answers `404 {"error":"file_not_found"}` — except
`GET /redirect-chain/step2`, which the redirect-chain handler serves
(exempt from the `file.bin`-only rule). An unknown scenario answers
`404 {"error":"unknown_scenario","known":[...]}` and never silently falls
back to clean behavior.

The served file is 10 MiB of deterministic repeating bytes (byte at offset
`i` is `i mod 256`), generated on the fly — no file on disk. Its expected
SHA-256 is computable without downloading
(`DeterministicBytes.sha256(10 MiB)`).

Every entry below states what the server does, what correct engine
behavior looks like, and which later phase uses it. The per-scenario
`serverBehavior` / `expectedEngineBehavior` / `usedByPhase` metadata in
`Scenario.kt` is the source for these entries, so code and docs cannot
drift silently (enforced by `ScenariosDocTest`: exactly 21 registered,
exactly 21 documented, both ways).

## Defaults

| Parameter | CLI flag | Default | Notes |
|---|---|---|---|
| Bind host | `--host` | `0.0.0.0` | `127.0.0.1` for loopback-only |
| Cleartext port | `--http-port` | `18080` | |
| TLS port | `--https-port` | `18443` | HTTP/1.1 + HTTP/2 via ALPN |
| HTTP/2-only port | `--h2-port` | `18444` | TLS, HTTP/2 only (no HTTP/1.1 fallback) |
| File size | `--file-size` | `10 MiB` | Bytes (`10485760`) or a size (`10MiB`) |
| Fault offset | `--fault-offset` | 50% of file size | Percent (`50%`) or a byte count |
| Slow rate | `--slow-rate` | `256 KiB/s` | Bytes/s for the `slow` scenario |
| Connection limit | `--connection-limit` | `2` | Max concurrent connections before 403 |
| Signed-URL TTL | `--signed-url-ttl` | `30 s` | Seconds a signed URL stays valid |
| Retry-After | `--retry-after` | `5 s` | `Retry-After` value for 429/503 |
| Keystore | `--keystore` | (generated) | Reuse a developer-supplied keystore |
| Cert PEM out | `--cert-out` | `harness-cert.pem` | Where the test cert PEM is written |

---

## range-ok

- **What the server does:** Clean baseline. Valid Range answers 206 +
  Content-Range; no Range answers 200 with the full body. Strong ETag,
  Accept-Ranges: bytes, Last-Modified.
- **What correct engine behavior looks like:** Downloads completely; the
  hash matches the generator value. Resume uses Range + If-Range.
- **Used by phase:** Phase 0.4 verification (SC-001); every phase's baseline

## no-range

- **What the server does:** Always 200 with the full body;
  Accept-Ranges: none; any Range header is ignored.
- **What correct engine behavior looks like:** The engine must not expect
  206; it downloads the whole file in one go and cannot resume by range.
- **Used by phase:** Phase 1.4 resume (range support detection)

## slow

- **What the server does:** Behaves as range-ok but throttled to
  --slow-rate (default 256 KiB/s), streamed in 8 KiB chunks — a full
  10 MiB download takes ~40 s (tens of seconds, not minutes).
- **What correct engine behavior looks like:** The download completes,
  slowly; progress and speed reporting stay truthful and the engine does
  not time out a merely slow server.
- **Used by phase:** Phase 1.4 speed reporting; Phase 2.x speed limiter

## dropped-connection

- **What the server does:** Streams to --fault-offset (default 50% of the
  file) with NO Content-Length declared, flushes, then closes the
  connection (FIN). The next request resumes normally; Range is honored.
- **What correct engine behavior looks like:** The download PAUSES on the
  drop (no failure, no restart from byte 0), resumes from the paused
  offset, completes with a matching hash, and no byte range is fetched twice.
- **Used by phase:** Phase 1.4 pause/resume (SC-002)

## reset-connection

- **What the server does:** As dropped-connection, but the connection
  closes with a TCP RST (SO_LINGER 0) at --fault-offset instead of a clean
  FIN. The next request resumes normally.
- **What correct engine behavior looks like:** The download pauses on the
  reset (it does not report a failure for a reset mid-body) and resumes
  from the paused offset.
- **Used by phase:** Phase 1.4 pause/resume (reset handling)

## mid-download-change

- **What the server does:** Generation flips 1 → 2 once a response has
  served ≥ --fault-offset bytes of generation 1. Content and ETag change
  together: generation 2 bytes are ((i + 1) mod 256) with ETag
  "<size>-2". A later Range + If-Range with the old ETag answers 200 with
  the full new generation.
- **What correct engine behavior looks like:** The engine detects the
  ETag/content change and restarts the download; it never stitches old and
  new bytes together.
- **Used by phase:** Phase 1.4 integrity (mid-download change)

## weak-etag

- **What the server does:** ETag is sent as W/"<size>-<gen>"; If-Range
  with a weak validator answers 200 with the full body. Otherwise behaves
  as range-ok.
- **What correct engine behavior looks like:** The engine must never use a
  weak ETag for resume validation; a weak If-Range means 'send the whole
  file'.
- **Used by phase:** Phase 1.4 resume (ETag validation)

## http2-only

- **What the server does:** Registered route behaving as range-ok on the
  cleartext and TLS listeners. On the TLS HTTP/2-only listener (port
  18444) HTTP/1.1 fails at the handshake; HTTP/2 works.
- **What correct engine behavior looks like:** The engine negotiates
  HTTP/2 on the h2-only listener and never falls back to HTTP/1.1 there.
- **Used by phase:** Phase 1.4 transport (HTTP/2)

## gzip-range

- **What the server does:** The entity is the gzip stream of the file:
  Content-Encoding: gzip, Range applies to the compressed bytes,
  Content-Range reflects compressed offsets. Pre-compressed once per run
  (deterministic gzip, fixed mtime).
- **What correct engine behavior looks like:** The engine sends
  Accept-Encoding: identity on ranged requests (or handles a gzipped
  range correctly); it never gunzips a partial range as if it were the
  whole file.
- **Used by phase:** Phase 1.4 probe (Accept-Encoding on ranges)

## chunked

- **What the server does:** No Content-Length; Transfer-Encoding: chunked;
  the full body is sent.
- **What correct engine behavior looks like:** The engine reads a chunked
  body to the end without a declared length and verifies the hash
  afterwards.
- **Used by phase:** Phase 1.4 transfer (unknown length)

## head-405

- **What the server does:** HEAD answers 405 + Allow: GET; GET behaves as
  range-ok.
- **What correct engine behavior looks like:** The engine must not probe
  with HEAD here; it falls back to a GET probe (or treats 405 as 'probe
  differently').
- **Used by phase:** Phase 1.4 probe (HEAD fallback)

## range-200

- **What the server does:** A Range request answers 200 with the full
  body; the Range is ignored (Accept-Ranges: bytes is still sent).
- **What correct engine behavior looks like:** The engine must detect the
  200-to-Range and treat the body as the whole file (or restart), never
  stitch a full body onto a partial one.
- **Used by phase:** Phase 1.4 resume (misbehaving servers)

## out-of-range-416

- **What the server does:** In-range requests behave as range-ok; an
  out-of-range Range answers 416 + Content-Range: bytes */<size>.
- **What correct engine behavior looks like:** The engine treats 416 as
  'the file changed or the offset is past the end' and restarts from byte
  0 (or re-probes), never looping on the same range.
- **Used by phase:** Phase 1.4 resume (stale offsets)

## truncated-body

- **What the server does:** Declares Content-Length: <full size>, then
  closes the connection after --fault-offset bytes (EOF before
  Content-Length bytes are sent).
- **What correct engine behavior looks like:** The engine detects the
  short read (fewer bytes than Content-Length) and never accepts the file
  as complete; it retries/resumes instead.
- **Used by phase:** Phase 1.4 integrity (short-read detection)

## rate-limited-429

- **What the server does:** The first request in the run answers 429 +
  Retry-After: <n> (default 5 s); later requests behave as range-ok.
- **What correct engine behavior looks like:** The engine backs off for
  Retry-After seconds and retries; it does not hammer the server or fail
  the download on a 429.
- **Used by phase:** Phase 2.x retry policy (429 handling)

## unavailable-503

- **What the server does:** The first request in the run answers 503 +
  Retry-After: 5; later requests behave as range-ok.
- **What correct engine behavior looks like:** The engine treats 503 as
  transient: it waits out Retry-After and retries instead of failing.
- **Used by phase:** Phase 2.x retry policy (503 handling)

## connection-limit

- **What the server does:** Counts concurrent connections. Connection N+1
  (default N=2) answers 403 {"error":"connection_limit"}; earlier
  connections are unaffected; the counter decrements on close.
- **What correct engine behavior looks like:** The engine respects the
  host's connection limit (at most N concurrent connections) and queues
  or retries the rest instead of failing.
- **Used by phase:** Phase 2.6 host connection limits

## signed-url-expiry

- **What the server does:** Requests without a valid signature answer 403
  {"error":"invalid_signature"}; expired URLs answer 410
  {"error":"link_expired"}; in-window requests behave as range-ok. URLs
  are issued by GET /__harness/sign and are valid --signed-url-ttl
  (default 30 s).
- **What correct engine behavior looks like:** The engine downloads inside
  the validity window; after expiry it re-issues (or re-probes for) a
  fresh signed URL instead of retrying the dead one forever.
- **Used by phase:** Phase 1.4 signed URLs (expiry handling)

Issue a signed URL first:

```bash
curl "http://localhost:18080/__harness/sign?scenario=signed-url-expiry&file=file.bin"
# -> {"url": "http://localhost:18080/signed-url-expiry/file.bin?exp=...&sig=..."}
```

## redirect-chain

- **What the server does:** GET /redirect-chain/file.bin → 302 to the
  absolute URL of /redirect-chain/step2 (same listener) → 302 to
  https://<host>:<tlsPort>/range-ok/file.bin (cross-origin hop: different
  scheme and port) → 200 with the file. Location headers are absolute
  URLs; chain length is fixed at 3.
- **What correct engine behavior looks like:** The engine follows the
  chain (including the cross-origin hop), keeps the download's identity
  across redirects, and verifies the final hash.
- **Used by phase:** Phase 1.4 redirects (cross-origin chains)

## disk-full

- **What the server does:** 507 Insufficient Storage with a plain-text
  body naming the error code simulated_disk_full and stating this is a
  simulated storage failure. No real disk is ever filled.
- **What correct engine behavior looks like:** The engine surfaces a clear
  storage-failure error to the user instead of silently truncating or
  reporting success. True on-device disk-full is tested on-device.
- **Used by phase:** Phase 1.x error surfacing (storage failures)

## wifi-mobile-switch

- **What the server does:** Serves range-ok content. The server cannot
  switch a phone's radio — see below for the manual on-device procedure
  (which network, when to switch, what to observe).
- **What correct engine behavior looks like:** The download survives the
  network switch: it pauses on the dropped Wi-Fi connection and resumes
  over mobile data from the paused offset.
- **Used by phase:** Phase 1.4 pause/resume (manual on-device check)

### Manual on-device procedure for `wifi-mobile-switch`

1. Connect the phone to the same Wi-Fi/LAN as the machine running the
   harness and start a download of
   `http://<lan-ip>:18080/wifi-mobile-switch/file.bin` in the app (or a
   test client that resumes).
2. When the download is roughly halfway, turn Wi-Fi **off** on the phone
   (mobile data stays on). The download must pause — not fail, not
   restart from zero.
3. The download resumes over mobile data from the paused offset and
   completes; the final hash matches the generator value.
4. Confirm in `GET http://<lan-ip>:18080/__harness/log` that no byte
   range was fetched twice.

---

## Request log

`GET /__harness/log` returns a JSON array of entries in sequence order
(`sequence`, `timestamp`, `method`, `path`, `range`, `status`,
`bytesServed`, `scenario`). Every request is logged, including failed and
partial responses; `bytesServed` is the bytes actually written. The `sig`
query value of signed URLs is redacted as `sig=<redacted>`. There is no
reset endpoint — tests slice by sequence number / path.

## Adding a scenario

Adding a scenario means **one `Scenario` definition plus one entry in this
file** — the harness core (server startup, request logging, file serving)
does not change:

1. Pick a canonical kebab-case name (never starting with `__harness` —
   the prefix is reserved and the registry rejects it at startup).
2. Add a factory function returning a `Scenario` (name + handler + the
   three doc strings: what the server does, what correct engine behavior
   looks like, which later phase uses it) in the fitting file under
   `harness/src/main/kotlin/com/dreamsofts/neodm/harness/scenarios/`
   (`RangeScenarios.kt`, `FaultScenarios.kt`, `ChangeScenarios.kt`,
   `ErrorScenarios.kt`, or a new file for a new family), reusing the
   shared helpers (`serveDeterministic`, `serveRanged`, `jsonError`,
   `textResult`). Per-run state (counters, generations) lives in the
   handler instance, created fresh on every harness start.
3. Register it in `ScenarioRegistry.build()` (`harness/.../ScenarioRegistry.kt`).
4. Add its `## <name>` entry to this file, using the same three doc
   strings as the `Scenario` definition.
5. Add one contract test to `ScenarioContractTest.kt` asserting the
   documented wire behavior, and run `./gradlew :harness:test` — the
   `ScenariosDocTest` fails if the registry and this file ever disagree
   about the list.

Do not change `HarnessServer`, `RequestLog`, `DeterministicBytes`, or
`ScenarioEngine` to add a scenario. If the new behavior needs a new
streaming primitive (a new `Body` kind or close mode), that is a core
change — say so in the change description instead of quietly widening the
core.
