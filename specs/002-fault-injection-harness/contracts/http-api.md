# Contract: Harness HTTP API

**Spec**: [../spec.md](../spec.md) | **Plan**: [../plan.md](../plan.md) |
**Data model**: [../data-model.md](../data-model.md)

This is the harness's entire external interface: scenario URLs, the request
log, and signed-URL issuance. It is the contract the contract tests assert
and the engine tests (Phase 1+) code against. Base URL is whichever listener
the client uses: cleartext `http://<host>:18080`, TLS
`https://<host>:18443`, TLS HTTP/2-only `https://<host>:18444` (ports are
the defaults; all configurable — the harness prints the actual URLs on
startup, FR-003).

## 1. Scenario download — `GET /<scenario>/file.bin`

- **Path**: `/<scenario-name>/file.bin`, e.g.
  `http://localhost:18080/dropped-connection/file.bin`.
- **One run serves all scenarios concurrently** (FR-018); the clean
  baseline is the `range-ok` scenario.
- **File**: only `file.bin` exists in this feature. Any other filename →
  `404 {"error":"file_not_found"}`. The single exception is
  `GET /redirect-chain/step2` (see §5): it is served by the
  `RedirectChain` handler and is exempt from the `file.bin`-only rule —
  routing dispatches it before that rule applies.
- **Unknown scenario** → `404` with a clear error, never a silent
  fallback to clean behavior (FR-007):
  ```json
  {"error": "unknown_scenario", "scenario": "nope", "known": ["range-ok", "no-range", "..."]}
  ```
- **Common response headers** (where the scenario does not override them):
  `Accept-Ranges: bytes`, `ETag: "<size>-<generation>"` (strong),
  `Last-Modified: <harness start time, HTTP-date>`,
  `Content-Type: application/octet-stream`.
- **Range**: standard single-range semantics (RFC 9110). Valid Range →
  `206` + `Content-Range: bytes <start>-<end>/<size>`. No Range →
  `200` full body. Out-of-range → `416` + `Content-Range: bytes */<size>`.
  `If-Range` with a strong ETag matching the current generation → ranged
  response; with a weak ETag or a stale generation → `200` full body.
- **Per-scenario behavior**: exactly the table in
  [research.md](../research.md) Decision 12 (21 scenarios). The authoritative
  human-readable form is `harness/SCENARIOS.md` (FR-009); this contract and
  that document must agree — enforced by `ScenariosDocTest`.

## 2. Request log — `GET /__harness/log`

- **Response**: `200`, `Content-Type: application/json`, a JSON array of
  entries in sequence order:
  ```json
  [
    {
      "sequence": 1,
      "timestamp": "2026-11-26T06:00:00.123Z",
      "method": "GET",
      "path": "/dropped-connection/file.bin",
      "range": "bytes=5242880-",
      "status": 200,
      "bytesServed": 5242880,
      "scenario": "dropped-connection"
    }
  ]
  ```
- **Fields**: see [data-model.md](../data-model.md) §4. `range` is `null`
  when the request had no `Range` header; `scenario` is `null` for
  `__harness` and unknown paths. The `sig` query value of signed URLs is
  redacted in `path` (`sig=<redacted>`).
- **Semantics**: every request is logged, including failed and partial
  responses; `bytesServed` is the bytes actually written. Tests slice by
  `sequence` / `path` — there is no reset endpoint (spec decision).
- **Errors**: none defined — the endpoint always returns `200` with an
  array (possibly empty).

## 3. Signed-URL issuance — `GET /__harness/sign`

- **Request**: `GET /__harness/sign?scenario=signed-url-expiry&file=file.bin`
- **Response**: `200`, `Content-Type: application/json`:
  ```json
  {"url": "http://localhost:18080/signed-url-expiry/file.bin?exp=1730000000&sig=ab12..."}
  ```
  The URL is valid for `signedUrlTtl` seconds (default 30 s) from issuance
  and is bound to the listener it was issued for (same scheme/host/port as
  the `sign` request).
- **Validation on use** (by the `signed-url-expiry` scenario handler):
  missing/invalid signature → `403 {"error":"invalid_signature"}`;
  expired → `410 {"error":"link_expired"}`; valid → normal `range-ok`
  behavior.
- **Errors**: unknown `scenario` → `400 {"error":"unknown_scenario"}`;
  missing `file` → `400 {"error":"missing_file"}`.

## 4. Reserved prefix — `/__harness/*`

- `__harness` is never a scenario name. Any `/__harness/<other>` path →
  `404 {"error":"unknown_harness_endpoint"}`.
- Scenario names are validated at startup: a name starting with
  `__harness` fails the harness start (fail fast, not at request time).

## 5. Redirect chain — `GET /redirect-chain/file.bin` and `GET /redirect-chain/step2`

- Hop 1: `GET /redirect-chain/file.bin` → `302` to the absolute URL `http://<host>:<port>/redirect-chain/step2` (same listener — same scheme, host, and port as the request).
- Hop 2: `GET /redirect-chain/step2` → `302` to `https://<host>:<tlsPort>/range-ok/file.bin`
  (cross-origin hop: different scheme and port).
- Hop 3: `200` with the file (range-ok behavior).
- `Location` headers are absolute URLs. Chain length is fixed at 3.
- **Exemption**: `/redirect-chain/step2` is served by the `RedirectChain`
  handler even though its final path segment is not `file.bin` — it is
  exempt from the `file.bin`-only rule in §1. Routing dispatches
  `/redirect-chain/step2` to that handler before the rule applies, so hop
  1's target never answers `404 file_not_found`. No other non-`file.bin`
  filename is served.

## 6. Error contract (general)

- All harness errors are JSON: `{"error": "<code>", ...}` with a
  human-readable `message` field where useful. Error codes:
  `unknown_scenario`, `file_not_found`, `unknown_harness_endpoint`,
  `invalid_signature`, `link_expired`, `connection_limit`
  (403 body for the `connection-limit` scenario),
  `simulated_disk_full` (507 body for the `disk-full` scenario — the plain-text 507 body names this code).
- The harness never serves an error page as if it were the file
  (spec User Story 1, acceptance 2): error responses have
  `Content-Type: application/json` (or `text/plain` for the 507) and never
  `application/octet-stream`.

## 7. Versioning

- The API is unversioned in this feature: the harness and the engine tests
  that use it evolve in the same repo. If a later phase changes any wire
  behavior, it updates this contract, `SCENARIOS.md`, and the contract
  tests in the same change — a wire change without a contract update is a
  failed review.
