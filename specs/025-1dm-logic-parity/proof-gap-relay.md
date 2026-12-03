# Proof — Gap 11 / lane-1 B1: §3.1 relay transport (F-RELAY)

Date: 2026-12-03. Lane: F-RELAY. Spec: 025 (1DM-logic parity), checklist
`1dm-parity.md` line 124 (the §3.1 relay row) — was `partial — 2026-12-02`,
now `done`. Line 108 (step-18 row) keeps its 2026-12-02 done — the slot
existed; it now has a real §3.1 producer. Line 536 (K4's VPN/DNS relay
decision) stays `not started` — untouched, by design.

## Root cause

The mode bit was recognised and the install gate honoured bit 4, but the
transport itself did not exist:

- No `__idmWebResourceRelay` / `__ndmWebResourceRelay` / `detachXHR` /
  `sendXHR` / `WebResourceRelay` anywhere in the tree (re-verified
  2026-12-03 before editing).
- `DomainSettings.getAjaxOverrideMode` returns constant `1` (bit 1 =
  capture only); bit 4 is never set in production.
- `RequestPipeline` step 18's `relay` lambda defaulted to null and
  `WebPageClient` passed none; `JsBridge` had no relay methods.
- `DocumentStartScripts.kt` KDoc: "the relay is Batch K4 — until then bit 4
  alone falls back to capture-only".

So the relay path was never taken. This lane builds it. This is NOT K4's
VPN relay: nothing here routes through a VPN or touches DNS.

## What was built (Design B — intercept delivery)

The relay object is pure JS in the AJAX script (a WebView bridge cannot
pass a JS XHR object to native code, so `window.__ndmWebResourceRelay`
cannot be a `@JavascriptInterface` object); it calls string-based
`JsBridge` methods. The native side is a new Kotlin `WebResourceRelay`
in `:fulguris-core`. Response delivery is via the pipeline's step-18
intercept (not shadow accessors / `evaluateJavascript` body round-trip):
the JS registers the job, the platform send/fetch still runs as the
trigger, and step 18 answers it locally with the relay's natively-fetched
response — no traffic leaves the device for the trigger request. This
satisfies "wired into the request pipeline".

### New files

- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/documentstart/WebResourceRelay.kt`
  — `RelayJob` + `RelayResponse` data classes + `WebResourceRelay(fetcher,
  cookieFor, cookieSink, clock)` with `shouldRelay`, `register`,
  `serve(request)`, `abort`, `pendingCount`, and the default fetcher
  (`HttpURLConnection`, redirects followed by hand). Defaults use
  `CookieManager`; tests inject fakes.
- `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/documentstart/WebResourceRelayTest.kt`
  — Robolectric, 31 tests (see counts below).

### Edited files

- `JsBridge.kt` — `@Volatile var webResourceRelay: WebResourceRelay? = null`
  (same pattern as `documentGenerationTracker`; null until the client
  binds it) + `@JavascriptInterface` methods `relayShouldRelay(url)`,
  `relayRegister(url, method, headersJson, body, sendCookies, redirectMode)`
  (parses headers via the existing `parseRequestHeadersJson`,
  `body.ifEmpty { null }`, method upper-cased), `relayAbort(url, method)`;
  all never throw into the page.
- `DocumentStartScripts.kt` — `AJAX_SCRIPT` KDoc rewritten (relay now
  built; divergences listed). JS: helpers `normalizeMethod` /
  `absoluteUrl` / `isNetworkUrl` / `isSameOrigin` / `isRelayRequest`;
  `stateFor` initial object gained the relay fields; the relay block
  after `stateFor` (`var relay = null; if ((mode & 4) !== 0) { relay =
  createRelay(); window.__ndmWebResourceRelay = relay; }`);
  `createRelay()` (`shouldRelay` / `detachXHR` / `restoreXHR` (JS no-op,
  documented) / `abortDetachedXHR` / `sendXHR` / `abortXHR` /
  `fetchRelay`); `RELAY_STATE_FIELDS` (8 fields); `takeNdmXhrRequestState`
  / `restoreNdmXhrRequestState`. `proto.open` rewritten (relay
  eligibility, allow check gated on bit 1 + not relay-eligible, neuter
  only when blocked, take-before-mutate, throw path restores + aborts the
  new handle, success path aborts the old handle, no synthetic
  readystatechange). `proto.send`: relay registration before the platform
  send (decline clears eligibility; platform-send throw cancels the
  just-registered job). `proto.abort`: relay abort first, platform abort
  always. `fetchImpl`: absolute URL + relay eligibility, allow check
  gated on bit 1 + not relay-eligible, relay.fetch registration with
  body/mode/credentials/redirect extraction (`no-cors` declined,
  `sendCookies` = credentials ≠ omit && (include || same-origin)).
- `WebPageClient.kt` — `val webResourceRelay = WebResourceRelay()` before
  `documentGeneration`; pipeline construction gained `relay = { request ->
  webResourceRelay.serve(request) }`; `bindDocumentStartBridge()` gained
  `bridge.webResourceRelay = webResourceRelay`.
- `RequestPipeline.kt` — KDoc only (class KDoc step 18, `relay`
  ctor-param KDoc, step-18 call-site comment). The slot already existed;
  no logic change.

### Test files edited

- `JsBridgeTest.kt` — 7 new tests in a "F-RELAY" section.
- `DocumentStartScriptsTest.kt` — 1 new marker test (relay markers
  present, no `VPN`/`vpn` in the script).
- `RequestPipelineTest.kt` — 3 new step-18 tests with a real
  `WebResourceRelay` wired as the pipeline's relay lambda.

## Relay constants (pinned in code + tests)

`JOB_TTL_MS = 30_000`; `MAX_PENDING_PER_KEY = 8`; `MAX_PENDING_TOTAL = 64`;
`MAX_REDIRECTS = 20`; `CONNECT_TIMEOUT_MS = 15_000`;
`READ_TIMEOUT_MS = 30_000`; `MAX_BODY_BYTES = 64 MiB` (over-cap bodies
decline, platform fetches); fetch redirect modes `follow`/`error`/`manual`.
The fetcher follows redirects by hand (303 or 301/302+POST → GET + drop
body unless HEAD; 307/308 keep method+body; 300/304/305 → decline).
Auth/Cookie headers stripped on cross-origin redirect legs. `Set-Cookie`
goes to `CookieManager` via a sink (never the headers map — comma-joining
corrupts Expires dates); `Transfer-Encoding` stripped; `Content-Length`
overwritten with the real body size. Jobs keyed by (upper-cased method,
fragment-stripped URL), FIFO per key, consume-once, stale jobs dropped.

## Documented divergences from 1DM (recorded in code, not silent)

- The platform send/fetch still runs after registration (1DM skips it —
  its native side drives the XHR; NeoDM has no native XHR driver). The
  page cannot observe the difference.
- `logXHR` still runs for relayed requests (1DM skips it) — the platform
  request exists and must be marked XHR-consumed for pipeline steps
  7/9/12.
- The relay never bypasses the ad-block engine call (step 12); a blocked
  relayed request is still blocked. 1DM's relayed requests never reach
  its pipeline.
- `responseURL` on a redirect is the requested URL, not the final one
  (`WebResourceResponse` cannot express it; `RelayResponse.finalUrl` is
  recorded for diagnostics/tests only). Status/headers/body are the final
  response's.
- `fetch` with `mode: 'no-cors'` is never relayed (an opaque response must
  stay opaque).
- Only string request bodies relayed (FormData/Blob/ArrayBuffer/stream
  decline → platform proceeds); only `SUPPORTED_METHODS` = GET, POST,
  HEAD, PUT, DELETE, OPTIONS, TRACE (`PATCH` and exotic verbs decline —
  `HttpURLConnection` cannot send them). A declined registration is
  invisible to the page.
- `setRequestHeader` InvalidStateError guard (`__idmRelaySendStarted`)
  NOT built — no native XHR takeover exists; the platform enforces the
  state. `overrideMimeType` already records `overriddenMime` (F-SCRIPTS
  A6) — no change.
- Capture-flush in `open()` (1DM captures a completed-but-unreported
  previous response on re-open) deliberately NOT added — capture timing,
  not relay; NeoDM's epoch-gated per-instance listeners already prevent
  double-report. Out of scope.
- `take/restore` does NOT remove/re-add load/loadend listeners — NeoDM's
  listeners are per-instance and epoch-gated (D2), so re-open is safe
  without surgery; take/restore covers only the 8 state fields + relay
  handle.

## No engine seam — `EngineImpl.kt` untouched

Read `proof-gap-engine-progress.md` first (F-ENGINE: progress stall fixed
with `DROP_OLDEST` + `tryEmit` at `EngineImpl.emit`; do NOT touch that
choke point). The relay fetch is plain `HttpURLConnection` in
`:fulguris-core`, the response is served through the pipeline intercept,
and progress events are untouched — no engine-side seam is needed.
`EngineImpl.kt` was not modified.

## Verification

### Node smoke test — 15/15 (new harness, `~/workspace/frelay-node-test.cjs`)

Extracts `AJAX_SCRIPT` verbatim from `DocumentStartScripts.kt`
(`~/workspace/frelay-extract.py`) and runs it in a `vm` sandbox with a
real `URL` constructor, `location`/`document.baseURI`, a FakeXHR and a
relay-capable bridge fake. Checks: R1 mode 1 → no relay object, XHR
never registers; R2 mode 5 → relay object exists, `shouldRelay`
consults the bridge; R3 `open()` sets the 6 relay fields on the XHR
state; R4 `send()` registers the job (url/method/headers/body/
sendCookies/'follow') AND still runs the platform send, `logXHR` with
the original URL; R5 non-string body declines the relay and clears
eligibility; R6 throwing platform `open()` restores the previous state
and aborts the new handle; R7 successful re-open aborts the previous
relay handle; R8 `abort()` cancels the relay job and runs the platform
abort; R9 fetch registers the job and still runs the platform fetch;
R9b mode 1 fetch never registers; R9c `no-cors` never registers; R9d
`Request` object registers with its url/method; R10 mode 4 (relay-only)
installs and never neuters; R11 blob URL never relay-eligible; R12
cross-origin XHR without `withCredentials` registers `sendCookies`
false (true with it).

### F-SCRIPTS regression — 11/11 (`~/workspace/fscripts-node-test.cjs`)

Re-run against the freshly extracted script after the relay edit. One
real regression was caught and fixed in this lane: the first relay
version computed network-ness from the *resolved* URL only, so when
`new URL(...)` threw (the old harness's fake `URL` + no `baseURI`) the
allow check was silently skipped and a blocked XHR was not neutered
(D1 failed). Fix: network-ness is now computed from the resolved URL
with the raw page string as fallback, so the allow check never depends
on resolution succeeding. After the fix: 15/15 relay + 11/11 F-SCRIPTS.

### Gradle scoped runs — 153/0

`:fulguris-core:testDebugUnitTest` (scoped to the 4 affected test
classes only; `--offline --no-build-cache`; shared 2048m daemon +
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`; fresh log
`~/workspace/frelay-core1.log`; retry loop on the journal lock — no
contention hit this run). Final run `BUILD SUCCESSFUL`, JUnit XML parsed
with ElementTree, mtimes 5 s old:

| Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `WebResourceRelayTest` (new) | 31 | 0 | 0 | 0 |
| `JsBridgeTest` | 48 | 0 | 0 | 0 |
| `DocumentStartScriptsTest` | 20 | 0 | 0 | 0 |
| `RequestPipelineTest` | 54 | 0 | 0 | 0 |
| **Total** | **153** | **0** | **0** | **0** |

`WebResourceRelayTest` covers: `shouldRelay` (http/https vs
blob/data/about/ftp/blank/garbage), register (valid/blank/non-network/
PATCH, method normalisation, per-key cap 8, total cap 64), serve with a
fake fetcher (null with no job, 200 response fields, consume-once, stale
job dropped, wrong method/URL ignored, fetcher decline/throw → null,
3xx → null, `Set-Cookie` → sink + excluded from headers,
`Transfer-Encoding` stripped + `Content-Length` overwritten, header
merge with page headers winning, session cookie on/off, existing Cookie
preserved, 404 body delivered), abort (pending drop, unknown key no-op),
the real fetcher via a JDK `HttpServer` (GET, redirect follow, POST
echo, 304 decline, redirect-mode-error decline, cookie sent, over-cap
`Content-Length` decline), abort-disconnects-in-flight, constants.
`RequestPipelineTest` adds: a relay-marked request is served by the
relay after the engine decide + resource recording; an unmarked request
passes through; a declined relay job passes through. (The existing test
`order blocked resource is recorded but never reaches the relay` still
pins that blocked requests never reach the relay.)

Three compile/test failures were fixed in this lane, all in one batch,
no test weakened/deleted/skipped:

1. `WebResourceRelay.kt:144` — `::fetchViaHttp` as a constructor default
   argument touches `this` before init (`INSTANCE_ACCESS_BEFORE_SUPER_CALL`).
   Fix: the constructor takes a nullable `fetcher` (null = default) and a
   property initializer resolves it to `::fetchViaHttp`.
2. `WebResourceRelayTest.kt:432,471` — `base` referenced inside its own
   initializer (`val base = startServer { ... $base ... }`). Fix:
   `startServer` now passes the base URL into the handler
   `(exchange, base) -> Unit`.
3. `WebResourceRelayTest` "real fetch serves a GET with body and headers"
   — `served.responseHeaders["X-Test"]` was null: the JDK canonicalises
   the server's `X-Test` to `X-test` in `headerFields` (verified with a
   standalone JVM check; `getHeaderField` is case-insensitive and returns
   it). Production behaviour is unaffected (the WebView treats header
   names case-insensitively); the test now looks the header up
   case-insensitively.

No `:app` run: no `:app` files touched, no API signatures changed (only
additive members), scoped runs per the task.

## Caveats (honest)

- `WebPageClient`'s binding (`bridge.webResourceRelay = webResourceRelay`,
  pipeline `relay = { ... }`) has no unit-test harness — same caveat
  F-SCRIPTS recorded. The wiring is proven by the `JsBridgeTest` +
  `RequestPipelineTest` seams plus the Node harness; the production
  binding itself is a two-line assignment.
- `DomainSettings.getAjaxOverrideMode` still returns constant `1`, so the
  relay path is inert by default in production — it runs when bit 4 is
  set via a future per-site setting or in tests. No production UI sets
  bit 4 yet; that is a product decision, not this lane's scope.
- `responseURL` on a redirect is the requested URL, not the final one
  (see divergences).
- Node harness is the JS proof; there is no WebView in this environment.
