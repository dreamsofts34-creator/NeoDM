# NeoDM Fault-Injection Harness — Scenario List

The harness is a local JVM (Ktor + Netty) server that serves **22
deterministic download-fault scenarios** for desktop unit tests and phones
on the LAN. One run serves all scenarios concurrently; a scenario is
selected by URL path:

```text
http://<host>:<port>/<scenario-name>/file.bin
```

The clean baseline download uses `range-ok`. Only `file.bin` is served —
any other filename answers `404 {"error":"file_not_found"}` — except
`GET /redirect-chain/step2` and `GET /redirect-loop/loop`, which their
scenario handlers serve (exempt from the `file.bin`-only rule). An unknown
scenario answers `404 {"error":"unknown_scenario","known":[...]}` and never
silently falls back to clean behavior.

The served file is 10 MiB of deterministic repeating bytes (byte at offset
`i` is `i mod 256`), generated on the fly — no file on disk. Its expected
SHA-256 is computable without downloading
(`DeterministicBytes.sha256(10 MiB)`).

Every entry below states what the server does, what correct engine
behavior looks like, and which later phase uses it. The per-scenario
`serverBehavior` / `expectedEngineBehavior` / `usedByPhase` metadata in
`Scenario.kt` is the source for these entries, so code and docs cannot
drift silently (enforced by `ScenariosDocTest`: exactly 22 registered,
exactly 22 documented, both ways).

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

## slow-range

- **What the server does:** Behaves as range-ok, but only the request whose
  Range start equals the slowStart query parameter (default
  fileSize - fileSize / 4) is throttled to slowRate (default 4 MiB/s);
  every other request runs full speed. Non-numeric or negative query
  values fall back to the defaults.
- **What correct engine behavior looks like:** The slow segment is stolen by
  freed workers; the download finishes clearly faster than the single-split
  baseline with a matching hash (SC-001/SC-002).
- **Used by phase:** Phase 2.2 dynamic re-splitting (SC-001)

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

## reset-on-connect

- **What the server does:** A ranged request whose Range start is at or
  after --fault-offset (default 50% of the file) gets a TCP RST (SO_LINGER
  0) before any response byte — no status line, no headers. Requests
  before the offset (the 1-byte probe, the early segments, un-ranged
  requests) serve normally.
- **What correct engine behavior looks like:** The engine classifies the
  connect-time reset as host-limit evidence while a sibling transfers
  (FR-004), returns the segment to the planner at its durable offset, and
  consumes no retry attempt for it.
- **Used by phase:** Phase 2.4 retry policy (FR-004 evidence rule)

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

## forbidden-first-request

- **What the server does:** Every request answers 403
  {"error":"forbidden"}, including the probe.
- **What correct engine behavior looks like:** The engine treats the
  first-request 403 as AUTH_EXPIRED and enters REFRESHING_LINK; it never
  retries a 403 and never emits host-limit evidence.
- **Used by phase:** Phase 2.4 retry policy (FR-004/FR-006 evidence rule)

## forbidden-all-connections

- **What the server does:** The first request serves normally (the probe
  succeeds); every subsequent connection answers 403
  {"error":"forbidden"}.
- **What correct engine behavior looks like:** The engine treats the
  all-connections 403 as AUTH_EXPIRED and enters REFRESHING_LINK with no
  host-limit event; it never retries a 403.
- **Used by phase:** Phase 2.4 retry policy (FR-004/FR-006 evidence rule)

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

## redirect-loop

- **What the server does:** GET /redirect-loop/file.bin → 302 to the
  absolute URL of /redirect-loop/loop (same listener) → 302 back to
  /redirect-loop/file.bin, forever. Location headers are absolute URLs;
  the loop never terminates on the server side.
- **What correct engine behavior looks like:** The engine stops after at
  most 20 hops (or on the repeated URL) and fails with a clear
  too-many-redirects reason; it never follows the loop forever.
- **Used by phase:** Phase 1.1 probe (redirect limit)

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

## corrupted-byte

- **What the server does:** Serves the deterministic file with the byte
  at `size / 2` incremented by 1 (mod 256) on every request, with the
  true generation-1 `Content-Length` and strong ETag. A re-fetch sees
  the same flipped byte — the corruption is in the file, not the
  connection.
- **What correct engine behavior looks like:** The download enters
  `VERIFYING` and fails with `HASH_MISMATCH` against the true expected
  hash; the pending MediaStore entry is deleted, nothing is published,
  and the `FAILED` row is terminal (no auto-retry of the same bytes).
- **Used by phase:** Phase 2.7 checksum verification (T039)

---

## captive-portal

- **What the server does:** Answers the captive-portal sign-in page
  (200, `text/html`, no ETag / Last-Modified) where the file was
  expected. Modes via `?mode=`: `always` (default) serves the portal
  page on the first request — probe included — then the real file;
  `transfer` serves real file headers for the probe (`Range:
  bytes=0-0`) and the portal page on the first transfer request, then
  the real file; `genuine-html` serves the HTML document as the file
  itself, `Content-Type: text/html` with `Content-Disposition:
  attachment; filename="page.html"`. The portal "clears" by count —
  no control endpoint is needed.
- **What correct engine behavior looks like:** The HTML answer parks
  the download in `WAITING_NETWORK` with reason `CAPTIVE_PORTAL`,
  notifies the user, and never writes portal bytes to the `.part` file;
  once the portal clears the download resumes from its offset and the
  hash matches. A genuine `.html` download completes normally and is
  never misread as a portal.
- **Used by phase:** Phase 2.11 captive-portal detection (T066)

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

## FTP server modes (Phase 2.9)

FTP is **not** an HTTP scenario and is not counted in the 27 above: the
FTP server is a separate TCP listener on the FTP control port
(`--ftp-port`, default `18021`), started by `HarnessServer` alongside
the HTTP listeners, serving the same deterministic file (`SIZE` = the
configured file size). FTPS upgrades on the same port via explicit
`AUTH TLS`, using the run's keystore (the same certificate as the HTTPS
listeners). The command log is `GET /__harness/ftp-log` (one entry per
control command; the `PASS` argument is always `<redacted>`).

Modes, selected by the requested path:

| Path | Mode | Server behaviour |
|---|---|---|
| `/file.bin` | normal | `REST` supported; full serve. |
| `/no-rest/file.bin` | REST unsupported | `REST` is answered `502`; the engine must fall back to single-stream with a recorded reason, never pretend to resume. |
| `/drop/file.bin` | drop | The FIRST `RETR` of the run serves 50% of the requested range, then closes the data connection without the 226 reply; later `RETR`s serve fully. The engine must resume from its durable offset. |

The session mode is latched from the most recent `SIZE` path (both the
probe and the transfer sequences always issue `SIZE` before `REST`, so
the mode is known by the time `REST` arrives). `FEAT` always lists
`REST STREAM` — the probe tests the capability directly and never trusts
the advertisement. Passive mode only: `PORT` is answered `502`.

Credentials: anonymous login always succeeds. Any other user must be
`neodm` with password `neodm-ftp-test` (anything else → `530`); the
engine tests hardcode the same pair.

## Proxy servers (Phase 2.10)

The proxy front is **not** an HTTP scenario and is not counted in the
27 above: four small TCP listeners, started by `HarnessServer`
alongside the HTTP/FTP listeners, fronting the file server. Own
test-only code (raw sockets, no shipped dependency). The proxy log is
`GET /__harness/proxy-log` (one entry per proxied request / SOCKS
CONNECT: `sequence`, `listenerPort`, `kind` (`"http"` / `"socks"`),
`target`, `method`, `status`, `bytesRelayed`; a credential value is
never recorded).

| Listener | Port flag (default) | Mode |
|---|---|---|
| HTTP proxy | `--http-proxy-port` (18031) | Forwards absolute-form requests, no auth. |
| HTTP proxy 2 | `--http-proxy-port2` (18032) | A second, independent plain listener — the per-download-override leg (global on one port, override on the other; `listenerPort` tells them apart). |
| HTTP proxy auth | `--http-proxy-auth-port` (18033) | Requires `Proxy-Authorization: Basic` with user `neodm`, password `neodm-proxy-test` (anything else → `407` with `Proxy-Authenticate: Basic`); the engine tests hardcode the same pair. |
| SOCKS5 proxy | `--socks-proxy-port` (18034) | No-auth `CONNECT` relay. |

The HTTP proxy always answers `Connection: close` (no keep-alive),
so the log is 1:1 with requests. `CONNECT` tunnelling (https) is NOT
implemented — the harness proof uses cleartext `http://` URLs; a
`CONNECT` answers `501`. A target that cannot be reached answers
`502`. SOCKS entries are logged when the `CONNECT` succeeds, with
`bytesRelayed` updated live as the relay pumps (a SOCKS connection
stays open in the client's pool after the download completes, so
waiting for close would delay the entry past the test's assertion).

## Extension scenarios (registered via extraScenarios — NOT counted in the 28)

These scenarios are registered by `Main.kt` through `extraScenarios`,
never in `ScenarioRegistry.FIRST_LIST`, so `EXPECTED_COUNT` stays 28
and `ScenariosDocTest` still passes. Document them here under `###`
headings only: a `## <name>` heading matching `[a-z0-9-]+` would be
counted as a 29th documented scenario and break the test.

### cookie-gated-page

Phase 4.2 (T035), for SC-4.3. The page is the login step: `GET
/cookie-gated-page/page` answers 200 HTML with `Set-Cookie:
neodm-session=gate-ok; Path=/cookie-gated-page` and a link to the
file. `GET /cookie-gated-page/file.bin` answers 200/206 deterministic
bytes (strong ETag, `Accept-Ranges: bytes`) only when the request
carries that session cookie; without it, 403 `{"error":"forbidden",
"reason":"missing session cookie"}`. The page path is a dispatch
exemption in `ScenarioEngine` (like `/redirect-chain/step2`); the
file is served by the normal `/{scenario}/{file}` route. The session
token is a fixed harness test token, never a real credential, and the
cookie value is never written to the request log. Lane 4B appends
its media scenarios (SC-4.5, 500-image gallery) to `MediaScenarios.kt`.

### hls-manifests

Phase 5.2 (T110), for SC-5.2/SC-5.3. `GET /manifests/master.m3u8`
answers a multi-variant master (1080p/720p/480p + audio rendition).
`GET /manifests/720p.m3u8` answers a media playlist with `EXT-X-MAP`
and `EXT-X-BYTERANGE`. `GET /manifests/live.m3u8` answers a
live-style playlist (no `ENDLIST`). `GET /manifests/aes128.m3u8`
answers an AES-128 playlist with key rotation (`key1.bin` /
`key2.bin` — fixed 16-byte test constants, never secrets). `GET
/manifests/byterange.m3u8` answers a byterange playlist. Segments
(`.ts`) and `init.mp4` serve small range-aware placeholder bodies
(188-byte TS with the sync byte) — the gate checks parsing,
download, and segment accounting, not segment decoding.

### dash-manifests

Phase 5.2 (T110), for SC-5.2/SC-5.3. `GET /manifests/manifest.mpd`
answers a SegmentTemplate MPD (video v720/v480 + audio a128).
`GET /manifests/timeline.mpd` answers a SegmentTimeline/CMAF MPD.
Init (`.m4v`/`.m4a`) and media segments serve small range-aware
placeholder bodies — the gate checks parsing, download, and segment
accounting, not segment decoding.

### signed-playlist

Phase 5.5 (T131), for SC-5.5. `GET /signed-playlist/playlist.m3u8`
answers a 4-segment media playlist whose segment URLs are signed
with a short expiry (`?gen=<n>&exp=<epoch-ms>`). The first fetch
staggers the expiries (seg0/seg1 +1500 ms, seg2/seg3 +500 ms); a
re-fetch issues a 60 s expiry for every segment. Each segment request
sleeps 1000 ms, then answers 410 past its expiry or the 188-byte TS
placeholder inside it — so segments 0–1 complete and segments 2–3
expire mid-download, the extractor re-resolves the manifest, and the
engine resumes from the stopped segment. Single-use per harness
process (the generation counter is process-global); the gate restarts
the harness fresh per run.
