# Batch E proof — ServiceWorker bridge (§4, 34 rows)

Date: 2026-12-02 (lane finished ~18:39 PKT). Batch E of spec 025 (1DM logic
parity). Batches A–D and G2+H are done and verified; Batch E is the fifth
batch. The bridge lives behind the pipeline's step-1 seam (Batch B) and the
document-start install mechanism (Batch D) — it replaces neither.

## Rows

§4 in `1dm-parity.md`: **32 done, 2 partial, 0 not started.**

- **Done (32):** the 4-flag install gate; the install (listener + command
  script + router registration); the probe-header / context-path scheme
  (per-install UUIDs); `interceptProbe` (context page 200 / unknown id 418 /
  probe header 418 / else null); `blockedProbe()` (418, "Browser download
  probe", empty body, `no-store`); the exact constants (32768 / 512 / 43692 /
  8000 / 4, plus 33284 / 128 / 250 / 10000 / −1); `prepare` (origin check,
  8 s deadline, `prepareInContext` routing, `Prepared` creation);
  the `Prepared` model (UUID id, 1-slot queue, atomics, `awaitingSequence`
  −1, `responseLength` −1); the `prepare` command payload; `command()`
  (evaluateJavascript, close-on-exception except `release`); `receive`
  (origin + document checks, ≤ 128 chars); `hello` / `scope` / `gone`;
  `ready` (full validation matrix); `context` / `fallback` / `error`;
  `chunk` (sequence / waiting CAS / size / end rules); binary messages
  (4-byte BE header, ≤ 32768 payload, ≤ 33284 total); `writeTo` (main-thread
  refusal, single-start guard, pull/poll loop, 10 s chunk timeout, end
  length verification, Base64 decode, cancel/close, `close()` in finally);
  `DirectContext` (hidden WebView, JS on, same UA, `LOAD_NO_CACHE`,
  file/content access off, third-party cookies mirror main, own bridge,
  DownloadListener → close); the `DirectContext` WebViewClient (page-finished
  → `scope`, error → close, renderer-gone → close + true, intercept → probe
  or 418, override → bootstrap URL only); `loadDocument` (bootstrap URL +
  synthetic HTML); `onScope` (the full decision table); `destroy()`; the
  page-side JS (top window only, 4-`Uint32` document id, `prepare` /
  `scope` / `pull` / command object / `hello` / `gone`); the Debug-logs flag
  (`sw-bridge=<bool>` in the WebView settings snapshot).
- **Partial (2, both G1's half — see below):**
  - Failure behaviour: the *bridge* behaviour is done (any validation
    failure → close + fall back, never a partial file; `writeTo` timeout /
    length mismatch are the exact `IOException` messages). Surfacing on
    the download row as `DownloadSummary.errorReason` lands with G1's
    consumption of the stream.
  - `Prepared` → `DownloadInfo` source: the `Prepared` + the
    `SourceType.SERVICE_WORKER` flag are done; the `DownloadInfo`
    creation, the editor display, and the ad-block skip (§9.1) are G1's.

## Files

New (`:fulguris-core`, package `com.dreamsofts.neodm.fulguris.sw`):

| File | Lines | What |
|---|---|---|
| `sw/ServiceWorkerDownloadBridge.kt` | 1132 | The bridge: constants, `install`/`destroy`, `interceptProbe`/`blockedProbe`, `prepare`/`prepareInContext`/`command`/`pull`/`release`, `receive*`, `Prepared` (+ `writeTo`), `originOf`/`bareOriginOf`, `SwProbeRouter`, `SwRouterClient` |
| `sw/ServiceWorkerDownloadJs.kt` | 272 | The page-side script as a Kotlin string constant (Batch D pattern) + `withNames` |
| `sw/DirectContext.kt` | 297 | The hidden-WebView context: `start`, `loadDocument`, `onScope`, `maybeSendScope`, the sealed client, `close` |
| `src/test/.../sw/SwBridgeTestDeps.kt` | 124 | Shared fakes: `ManualScheduler`, `FakeScriptHandler`, `TestPlatform` (records every platform call), `fakeRequest`, `installedBridge` |
| `src/test/.../sw/ServiceWorkerProbeTest.kt` | 260 | Constants, install success/failure, probe matrix, 418 shape, `originOf`/`bareOriginOf`, router |
| `src/test/.../sw/ServiceWorkerPrepareTest.kt` | 470 | Prepare, 4-open budget, 8 s timeout, `ready` matrix, `hello`/`scope`/`gone`/`fallback`/`error`/`context`, chunk routing, binary parser |
| `src/test/.../sw/ServiceWorkerWriteToTest.kt` | 333 | `writeTo`: guards, text + binary happy paths, timeout, length mismatch, invalid Base64, cancel/close, wrong sequence, oversized chunk |
| `src/test/.../sw/DirectContextTest.kt` | 315 | `start`, `maybeSendScope`, the `onScope` table, prepare hand-off + timeout, the sealed client, close paths |
| `src/test/.../sw/ServiceWorkerDownloadJsTest.kt` | 121 | Markers, operation/message sets, 32 KiB chunking, base64 + binary, lifecycle hooks, placeholder substitution |
| `src/test/.../sw/ServiceWorkerPipelineStepTest.kt` | 157 | Step-1 wiring: the probe wins over the engine; null probe → engine; the real bridge as the probe; null bridge → no probe |

Modified:

| File | Change |
|---|---|
| `fulguris-core/.../view/WebPageTab.kt` | `serviceWorkerBridge` field + `installServiceWorkerBridge()` at the end of `createWebView()` (after the Batch D scripts) + destroy in `destroyWebView()` |
| `fulguris-core/.../view/WebPageClient.kt` | Pipeline `swProbe = { request -> webPageTab.serviceWorkerBridge?.interceptProbe(request) }` (reads the tab field live — the bridge installs after the client is created) |
| `fulguris-core/.../FulgurisHost.kt` | `onServiceWorkerBridgeUnsupported()` (default no-op) + `onServiceWorkerDownloadReady(prepared)` (default no-op — the seam Batch F calls and Batch G1 implements in `:app`) |
| `app/.../neo/FulgurisBrowserHost.kt` | `onServiceWorkerBridgeUnsupported()` override (Debug-log line) + `currentWebViewSettingsSnapshot()` sets `serviceWorkerBridgeInstalled` from the current tab |
| `app/.../logging/NeoLog.kt` | `WebViewSettingsSnapshot.serviceWorkerBridgeInstalled: Boolean = false` + `, sw-bridge=<bool>` appended at the END of `format()` |
| `core-data/.../data/DownloadStatus.kt` | `SourceType.SERVICE_WORKER` (name-based converter — no migration; `CompositeLinkRefresher`'s `else` branch covers it) |
| `app/.../logging/NeoLogTest.kt` | New test: the header carries `sw-bridge=true` when installed, `sw-bridge=false` by default |
| `specs/025-1dm-logic-parity/1dm-parity.md` | §4 rows ticked (32 done, 2 partial) |

## Bugs the lane found and fixed in-batch (all in §4 scope)

1. **webkit 1.18.0 removed the old names.** The pre-written bridge used
   `androidx.webkit.ServiceWorkerClient` / `ServiceWorkerController` /
   `WebMessage` / `WebMessageListener` — none exist in 1.18.0 (verified
   against the cached AAR with `javap`). Renamed to
   `ServiceWorkerClientCompat` / `ServiceWorkerControllerCompat` /
   `WebMessageCompat` / `WebViewCompat.WebMessageListener` (nested
   interface); `ScriptHandler` is an *interface* in 1.18.0 (the test fake
   dropped the `()`); `WebViewFeature` / `WebViewCompat` /
   `ScriptHandler` are unchanged.
2. **`SwCancellable` was a plain interface used as a SAM** (`SwCancellable
   { ... }`) — a compile error. Now a `fun interface`.
3. **`install()` returned true when the script was refused without
   throwing.** `addDocumentStartScript` returning null set
   `scriptHandler = null` and fell through to `isInstalled = true` — a
   bridge "installed" with no page script. Now a null handler unwinds
   (removes the listener, unregisters) and returns false. Caught by
   `ServiceWorkerProbeTest`.
4. **`receiveText` gated `hello` behind the document-match check**, so a
   hello carrying a *new* document was ignored and the document could
   never change through `receiveText`. A `hello` is the document-change
   signal itself — it is now exempt (still requires a non-empty,
   ≤ 128-char document); `receiveHello` cancels the old context.
   Caught by `ServiceWorkerPrepareTest`.
5. **`prepare()` compared `originOf(url)` (`:443`/`:80` included) against
   the hello's bare `location.origin`** — they never match for default
   ports, so the direct prepare path was dead and every prepare nested
   into a `DirectContext`. The comparison now normalizes both sides
   through `originOf`.
6. **`pollChunk` reported a mid-poll close as a timeout.** When a
   download closed while `writeTo` was polling, `pollChunk` returned
   null and `writeTo` threw `IOException("Browser download timed out")`.
   The blueprint says cancel/close → `InterruptedIOException`. `pollChunk`
   now throws the `InterruptedIOException` when it sees `closed`.
   Caught by `ServiceWorkerWriteToTest`.
7. **The bootstrap URL was built from `originOf()`** (`:443` included),
   so it never started with the worker's bare scope (`https://example.com/…`)
   and `onScope` always took the move branch. New companion
   `bareOriginOf(url)` (drops the default port, keeps a non-default one);
   `DirectContext.start()` builds the bootstrap from it.
   Caught by `DirectContextTest`.
8. **`DownloadListener` lambda had 6 parameters; the interface has 5**
   (`url, userAgent, contentDisposition, mimetype, contentLength`).
   Compile error, fixed.
9. **Test-side:** `org.json.JSONObject.toString()` escapes `/` as `\/`,
   so substring-matching a URL in a recorded command always fails — the
   prepare-command assertions now parse the payload JSON. The
   `context`-test's `preparedById("uuid1")` used the counting-uuid id
   while that fixture uses the fixed uuid (`"fixeduuid"`).

## Design decisions (carried, do not re-litigate without cause)

- The page-side JS is a **Kotlin string constant** (Batch D pattern), not
  an Android asset — the bridge needs it at install without a Context
  dependency, and tests need it without asset merging.
- Marker renames IDM → NDM (Batch D pattern): probe header `X-NDM-SW-`,
  context path `/__ndm_worker_context_<uuid>/`, listener
  `__ndmWorker_<uuid>`, command `__ndmWorkerCmd_<uuid>`, meta
  `ndm-worker-context`, title "NeoDM download". The checklist rows quote
  1DM's names; the implementation uses ours.
- **Platform calls are injectable** (`SwBridgeDeps`: `setServiceWorkerClient`,
  `add/removeWebMessageListener`, `add/removeDocumentStartScript`,
  `evaluateJavascript`, `featureSupported`, `binarySupported`,
  `isMainThread`, `mainThreadRunner`, `timeoutScheduler`, `clock`,
  `randomUuid`, `directContextFactory`). Robolectric's `WebViewCompat`
  refuses the real calls (its internal feature check fails under the
  shadow), so the tests run entirely through the fakes.
- End chunks are **always text** (a binary message must carry a non-empty
  payload — the binary parser's `headerLength < total−4` rule).
- `hello` with a changed document cancels only the `DirectContext`, not
  prepared downloads (a mid-`writeTo` download times out naturally if the
  page is gone).
- The `Prepared`'s `onClosed` hook lets the `DirectContext` destroy its
  hidden WebView when the stream ends (set by the wrapped `onReady`;
  invoked after the `release` command).
- The 3.1 relay row is **NOT** Batch E (Batch D partial — needs a native
  relay object; a follow-up batch, not K4's VPN relay). No engine
  download-path code beyond the SW hand-off seam. No MCP / NIA /
  dual-connection re-added. The warn-before-data dialog (spec 023 B-01)
  and the custom Compose UI are untouched. Beta.5 APK untouched.

## Verification (all parsed with ElementTree from the XMLs, or from the run logs)

Shared daemon rule applied throughout: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`, `JAVA_TOOL_OPTIONS=
"-Djava.net.preferIPv4Stack=true"`, fresh log per run,
`cleanTestDebugUnitTest` + `--no-build-cache` when proof matters.

| Run | Log | Result |
|---|---|---|
| `:fulguris-core` main compile | `~/workspace/batche-compile-core3.log` | BUILD SUCCESSFUL |
| `:fulguris-core` test compile | `~/workspace/batche-compile-test3.log` | BUILD SUCCESSFUL |
| SW batch A: Probe + Prepare + Js | `~/workspace/batche-test-sw1d.log` | **50 / 0** (Probe 17, Prepare 22, Js 11) |
| SW batch B: WriteTo + DirectContext + PipelineStep | `~/workspace/batche-test-sw2d.log` | **33 / 0** (WriteTo 13, DirectContext 16, PipelineStep 4) |
| Regression: RequestPipeline + JsBridge + DocumentStartScripts + FilterEngineAdBlock | `~/workspace/batche-test-regress.log` | **90 / 0** (34 + 31 + 17 + 8) |
| `:app` compile | `~/workspace/batche-compile-app3.log` | BUILD SUCCESSFUL |
| `:app` NeoLogTest | `~/workspace/batche-test-neolog2.log` | **15 / 0** (incl. the new `sw-bridge` test) |
| JS `node --check` + DOM-stub smoke | `/tmp/jscheck/sw.js`, `sw-smoke.js`, `extract-sw.py` | **PASS** (syntax + 23 smoke checks: hello, prepare→ready, pull ×3, wrong-sequence ignored, scope, 418→fallback, foreign origin→fallback, uncontrolled→context, binary ArrayBuffer shape, pagehide→gone, non-writable command object) |

**New-test total: 83 / 0 failures** (`:fulguris-core` `sw` package, 6
classes) + 1 new `:app` assertion inside NeoLogTest's 15.

### Notes on the runs

- The `--tests "com.dreamsofts.neodm.fulguris.sw.*"` wildcard did not
  pick up `PrepareTest`/`JsTest` in one invocation — the batches above
  use explicit class names, which work.
- One test run was killed mid-flight by a service restart (log
  `batche-test-sw1c.log`, test task started, no XMLs) — re-ran clean.
- Journal-lock retries (the parallel UX lane holds the shared daemon
  mid-build): waited and retried per the rule; no daemon was killed.
- The UX follow-up lane's in-flight `:app` edit once broke the `:app`
  compile (`MainActivity.kt:372` referenced `neoState.filePickerUnavailable`
  before the property existed) — that is their lane's code, not Batch E's;
  the lane fixed it itself (`NeoState.filePickerUnavailable` +
  `neoStateRef?`), and Batch E's `:app` edits were verified intact
  afterwards (grep, before the green `:app` compile + NeoLogTest run).

## What is NOT done (for the next lanes)

- **G1** owns the two partial rows: the `Prepared` → `DownloadInfo`
  hand-off (editor display, `SourceType.SERVICE_WORKER` wiring, ad-block
  skip §9.1) and surfacing a `writeTo` failure on the row as
  `errorReason`. The seam is `FulgurisHost.onServiceWorkerDownloadReady`
  (default no-op; Batch F's sniffer calls `prepare` with a callback that
  routes there).
- **Batch F** (Sniffer + Grabber, §5+§6, 46 rows) is the next Lane 1
  batch — it is the caller that drives `prepare` from a captured link.
- No on-device verification in this batch (phone verdict still needed
  for real-site SW behaviour: worker-controlled pages, third-party
  cookies, WebView-version header line, mixed-content strictness).
- `WebViewFeature.isFeatureSupported` under Robolectric returns false for
  everything — the install-failure paths are covered by the fakes, but a
  real device's flag set is only proven on-device.
