# Proof — F-SCRIPTS lane (Spec 025 scripts + injection gaps), 2026-12-03

Lane: scripts + injection gaps (A6/A12/A13/D1–D4, A3/L-5 WebRTC guard,
B2 RESOURCE_TYPE_HINTS generation, Gap 4/5/6/7). Tree head at lane start:
`5dcac84d`, 1.0.0-beta.6 build 8, CI GREEN. Do NOT push / do NOT run CI /
do NOT use SSH/VPS (parent owns those).

## 1. Re-verification (before editing)

Every gap below was re-verified open against the current tree before any
edit. Nothing in this lane's scope had already been fixed by a sibling
lane (the crash lane, F-TABS-CRASH, F-HANDOFF had landed; F-BROWSER-SETTINGS
was running in parallel — its files were not touched).

- **A6** — `AJAX_SCRIPT` wrapped `open`/`send`/`abort`/`setRequestHeader`
  only; no `overrideMimeType` string present.
- **A13** — `PatchedXHR` was a factory function returning a real XHR
  with instance-patched methods; `XMLHttpRequest.prototype.open.call(xhr, …)`
  bypassed the wrapper; `instanceof`/statics were the factory's.
- **A12** — fetch wrapper read only `init.method`, reported empty `{}`
  headers, truncated bodies by UTF-16 `String.length`
  (`substring(0, MAX_BODY)`).
- **D1** — `open()` overwrote `url` with the neutered blob URL, so
  `logXHR` and `report()` used the blob URL.
- **D2** — `send()` added a fresh `load`/`loadend` listener pair on
  every re-send (per-send `reported` closure), so a re-sent XHR
  reported twice.
- **D3** — fetch wrapper could throw synchronously (bad URL / throwing
  `Request` accessor / throwing platform `fetch`) instead of returning
  a rejected promise.
- **D4** — blob registry `put()` did `store.set` on an existing key
  without delete-first, so the entry kept its original `Map` insertion
  order (no LRU touch).
- **Gap 4** — `CosmeticFilters.applyCosmeticFilters()` had zero
  production callers (test + KDoc only); `cacheCosmeticFiltersInfo`
  was wired (pipeline step 15) but never injected.
- **Gap 5** — `MediaSniffer.observeRecord` KDoc claimed fragments
  skipped, but `classifyKind` had no fragment check — a `.ts` record
  with MEDIA hint (pipeline maps `.ts`/`.m4s` to
  `ResourceTypeHint.MEDIA`) or `video/mp2t` MIME leaked in as VIDEO.
- **Gap 6** — `JsBridge.handleM3u8Url` received `requestHeadersJson`
  but never passed it to `handleM3u8UrlInternal` (not even in the
  internal signature); `getAdditionalHeadersMapFromJavascriptJsonHeaders`
  had zero production callers. `CapturedLink.headers` already existed
  (used by probe path).
- **Gap 7** — `handleM3u8UrlInternal` step 7 gated on extension-only
  `isDownloadableOrMediaUrl(lowerUrl)` BEFORE any MIME check, so an
  extension-less URL with `video/mp4` MIME never reached MIME-aware
  `isDownloadableFile`.
- **B2** — `JsBridge.getDocumentGeneration()` returned −1 (default
  provider); `RequestPipeline` step 10 same; `resourceHintSink`
  default dropped every batch; no consumer of `reportResourceUrls`
  existed. `ResourceTypeHintWaiter` exists and is wired to the engine
  generation in `FulgurisBrowserHost.kt:323` (host file, not editable).
- **WebRTC (A3/L-5)** — per-site `blockWebRTCLeak` persisted
  (`BrowserPrefsStore.kt:136,176`, `BrowserChrome.kt:120`, host
  `DomainSettings.blockWebRTCLeak` at `FulgurisBrowserHost.kt:850`),
  `shouldApplyWebRtcLeakGuard` pure function + `WebRtcLeakGuardTest`
  existed, but no JS injection, no bridge method, no UI toggle.
  Global `webRtcEnabled` is hardcoded `true` in host prefs
  (`FulgurisBrowserHost.kt:774`).

### A14 smali confirmation (attempted read-only; A14 itself belongs to F-BROWSER-SETTINGS — no JS-default behaviour was changed here)

Smali source: `~/workspace/research_notes/1dm/apktool-out/smali/`.

- `LightningView.smali`, `initializePreferences` (method at line
  14064): `v4=0`, `v5=1` (lines ~14147–14148). JS branch
  (~14540–14685): blank/start URL (`Li/gd7` check) →
  `setJavaScriptEnabled(v5=1)` = TRUE; else per-site call
  `Li/w53;->ۦۙۚ(url,!reload)` — true → enabled, false → disabled.
- `i/w53.smali`, method `ۦۙۚ(Ljava/lang/String;Z)Z` at line 11031:
  if `!reload` is true, look up `WebsiteSettingsInfo`
  (create-if-missing); if present: `getJavascript()==1` → true,
  `==0` → false, other value → fall through to global field
  `w53.ۦۡۥ`; if reload or no info → return global `ۦۡۥ`.
- **Conclusion: DECOMPILE.md:49's claim "default off for unknown
  sites" is WRONG as stated — the default is the GLOBAL JS pref, not
  off; per-site JS is tri-state (1=on, 0=off, other=global).**
  `m9122` is a jadx-assigned name, not present literally in smali.
  This correction is surfaced to the parent / F-BROWSER-SETTINGS.

### B6 reinit decision (recorded, no code built)

1DM `reinitWebViewOnCrash` re-runs `initWebView` with same clients +
JSInterface + user-script API + URL (FEATURE_MAP §1, DECOMPILE.md:67).
NeoDM's reinit (`WebPageTab.reinitWebViewOnCrash`, `WebPageTab.kt:991`)
re-runs settings init + reload on the live WebView; document-start
install happens only in `createWebView` (line 748) and the comment
there claims the ScriptHandler persists across renderer crashes;
`onRenderProcessGone` refreezes + destroys the WebView and thaw
recreates via `createWebView`. Decision: the remaining
"user-script-API half" is K2's `UserScriptAPI` (not built; Beta.7
batch, parity row §18 line 503 "not started"); do NOT add a
dead/unwired reinstall helper. The document-start half is already
covered by install-on-create + handler persistence.

## 2. Fixes

### `fulguris-core/.../documentstart/DocumentStartScripts.kt`
- **AJAX_SCRIPT rewritten (A6/A12/A13/D1/D2/D3):** patches
  `XMLHttpRequest.prototype` (`open`/`send`/`abort`/
  `setRequestHeader`/`overrideMimeType`) instead of a factory
  constructor — platform constructor, statics, and `instanceof`
  preserved; per-instance state in expando `__ndm_xhr_state`
  (method, url, originalUrl, headers, overriddenMime, epoch,
  reportedEpoch, listenersAttached). `overrideMimeType` wrapped (A6),
  stored, used as content-type fallback in reports. Blocked XHR:
  only the URL passed to platform `open` is neutered;
  `logXHR`/reports keep `originalUrl` (D1). `load`/`loadend`
  listeners attached once per instance with per-send epoch
  (`reportedEpoch`) — exactly one report per send (D2). `trunc()`
  now byte-accurate via `TextEncoder`/`TextDecoder` (2,097,152 UTF-8
  bytes, split multi-byte sequence → U+FFFD; char-slice fallback)
  (A12). fetch: reads method + headers from a `Request` object as
  well as `init` (Headers/array/record forms, forbidden names
  excluded via `collectHeaders`), reports them; whole wrapper in
  try/catch → `Promise.reject` on sync throw (D3). KDoc updated.
- **BLOB_REGISTRY_SCRIPT `put()` (D4):** `store.delete(key)` before
  `store.set(key, entry)` (LRU touch).
- **New `WEBRTC_GUARD_SCRIPT` (A3/L-5):** included in EVERY combined
  script via `getCombined` (like the blob registry; `parts` list size
  8→9, KDoc updated). Checks
  `bridge.isWebRtcLeakProtectionEnabled(topDocUrl)`; when true,
  replaces `RTCPeerConnection` + `webkitRTCPeerConnection` +
  `mozRTCPeerConnection` with a constructor throwing
  `DOMException('RTCPeerConnection is blocked for this site.',
  'SecurityError')`. Returns immediately when gate is off. Marker
  `__ndm_webrtc_guard_installed`.

### `fulguris-core/.../documentstart/JsBridge.kt`
- New dep `webRtcEnabledProvider: () -> Boolean = { true}` (host
  pref hardcoded true today).
- New `@JavascriptInterface fun isWebRtcLeakProtectionEnabled(topDocUrl)`
  using `shouldApplyWebRtcLeakGuard(domainSettings.blockWebRTCLeak(host),
  webRtcEnabledProvider())`, never throws.
- New `@Volatile var documentGenerationTracker: DocumentGeneration?`
  and `@Volatile var resourceHintSink` (live-swappable, same pattern
  as `mediaCaptureSink`); `getDocumentGeneration()` returns tracker
  current first, else provider; `reportResourceUrls` uses the var
  sink.
- `handleM3u8Url` now passes `requestHeadersJson` into
  `handleM3u8UrlInternal` (new optional param); new
  `parseRequestHeadersJson(json)` via
  `getAdditionalHeadersMapFromJavascriptJsonHeaders` + `JSONObject`
  keys (never throws). Headers forwarded to sink calls (Gap 6).
- Gap 7: filename derived BEFORE the step-7 gate; gate is now
  extension OR `isDownloadableFile(filename, mime)` (MIME-aware
  `m7092`/`m9179`).

### `fulguris-core/.../documentstart/MediaCaptureSink.kt`
- `onPlaylistFound` and `onMediaLinkFound` gained
  `requestHeaders: Map<String, String> = emptyMap()` trailing param
  (default preserves existing callers).

### New files (`fulguris-core/.../pipeline/`)
- `DocumentGeneration.kt`: `AtomicLong(-1)`; `current`;
  `noteNewDocument()` increments (first document = 0). Per-tab,
  owned by `WebPageClient`.
- `ReportedResourceHints.kt`: `record(generation, urls, isCss)`
  (drops stale generation `< current`, negative, or empty; fragment
  stripped from keys; SCRIPT vs STYLESHEET); `hintFor(url)` (null
  unless entry generation == current); `clear()`. Constructor takes
  `currentGeneration: () -> Long`.
  - NOTE (2026-12-03 ~01:30 UTC): the F-BROWSER-SETTINGS lane added
    B5's `awaitHint` (+ `HINT_WAIT_MS`/`HINT_POLL_MS`, `notifyAll`/
    `wait` on the hints monitor) to this file while this lane was
    verifying. That addition is theirs; it compiles in the final
    tree and its 8 new tests pass (ReportedResourceHintsTest 17/0 —
    see §3). Two `:app` runs failed mid-edit on torn reads of this
    file (see §5, item 5).

### `fulguris-core/.../pipeline/RequestPipeline.kt`
- New ctor param `reportedHintFor: (String) -> ResourceTypeHint? =
  { null}` (all existing constructions use named args, so safe).
  Step 11 now consults `reportedHintFor(processedUrl)` first, then
  engine hint if ad-block on, else null — reported hints apply even
  with ad-block off. Step-10 KDoc updated (generation now live).
  - NOTE: F-BROWSER-SETTINGS also added an `awaitReportedHint`
    ctor param + step-11 await call to this file during verification
    (their B5; compiles in the final tree, RequestPipelineTest
    51/0 — see §3).

### `fulguris-core/.../view/WebPageClient.kt`
- Owns `documentGeneration` + `reportedHints` (declared before
  `val pipeline` so init order is safe) and `lastGenerationUrl`.
- Pipeline construction passes `userScriptDocumentGeneration =
  { documentGeneration.current.toInt()}` and `reportedHintFor =
  { url -> reportedHints.hintFor(url)}`.
- New `bindDocumentStartBridge()` (binds tracker + sink onto
  `webPageTab.jsBridge`, which is public-get/private-set; no-op until
  bridge exists) and `noteNewDocument(url)` (URL-guarded single bump
  per navigation: bumps generation, clears hints, binds bridge).
- `onPipelineMainFrameNavigation` calls `noteNewDocument(url)`
  (inside main-frame intercept, before document scripts run);
  `onPageStarted` also calls it (covers history/cache loads that
  skip intercept; URL guard prevents double-bump).
- Gap 4: on the fully-loaded `onPageFinished` path (after
  `settleSslStateAfterLoad`, inside the `skip`/duplicate guard), if
  `networkAdBlock.isBlockAd(url)` then
  `networkAdBlock.applyCosmeticFilters(url) { js ->
  view.evaluateJavascript(js, null)}`.

### `fulguris-core/.../adblock/NetworkAdBlock.kt` + `FilterEngineAdBlock.kt` (Gap 4 seam)
- Interface: `fun applyCosmeticFilters(pageUrl, evaluateJavascript)`
  with default no-op body.
- Adapter: new LAST ctor param `applyCosmetics: (String, (String) ->
  Unit) -> Unit = { _, _ ->}` (last on purpose — existing positional
  callers pass the first five) + override delegating to it.

### `feature-browser/.../browser/MediaSniffer.kt`
- Gap 5: `classifyKind` now returns null FIRST when
  `extensionOf(url)` is in `MediaUrlClassifier.FRAGMENT_EXTENSIONS`
  (`.ts`/`.m4s`) — no extension/MIME/hint can rescue a fragment.
  Covers `observeRecord`, `probeAndAdd`, `onMediaLinkFound`,
  `onUrlsFoundInJson`, `onExtractBody`, `grabDownloadLink`;
  `onPlaylistFound` unaffected (playlists aren't fragments).
- Gap 6: `TabCaptureSink.onPlaylistFound`/`onMediaLinkFound` accept
  `requestHeaders` and store them in `CapturedLink.headers`.

### `app/.../com/neodm/ui/screens/SiteInfoSheet.kt`
- New per-site row "Block WebRTC leaks"
  (`settings.blockWebRTCLeak`, same `onSiteSettingsChanged` seam as
  the SSL row) with explanatory caption when on. Persistence chain
  verified read-only: `onSiteSettingsChanged` →
  `domainSettings.refreshSiteSettings` + `prefsStore.set(host,
  settings)`; guard reads it via `domainSettings.blockWebRTCLeak`.

## 3. Tests

### Node smoke test (verbatim extracted JS, Node v24.22.1)
Harness: `~/workspace/fscripts-node-test.cjs` (also
`/tmp/fscripts-node-test.cjs`) — extracts `AJAX_SCRIPT`,
`BLOB_REGISTRY_SCRIPT`, `WEBRTC_GUARD_SCRIPT` verbatim from
`DocumentStartScripts.kt`, runs them in `vm` with a fake
window/XHR/fetch/bridge. **11/11 PASS:**
A13 prototype-level open/send wrapped; A6 overrideMimeType recorded
and used as content-type fallback; D1 blocked XHR (platform open
gets `blob:fake-*`, log/report keep original URL); D2 re-send reports
exactly once per send; A12 fetch `Request` method + headers reported;
D3 sync fetch throw → rejected promise; A12 body cap is 2,097,152
UTF-8 bytes, not chars; D4 blob re-put is an LRU touch; WebRTC guard
off leaves RTCPeerConnection alone; WebRTC guard on blocks
construction with SecurityError; A13 constructor identity + statics +
`instanceof` preserved.
(First run: 10/11 — D3 "failed" on a harness artifact: cross-realm
`instanceof Error` is false for vm-realm errors. Harness assertion
fixed to check the error shape; script untouched; re-run 11/11.)

### Gradle — `:fulguris-core` (run 1, attempt 1, BUILD SUCCESSFUL in 32s)
Command: `./gradlew :fulguris-core:testDebugUnitTest` with the 7 scoped
classes, `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, `--offline
--no-build-cache`. Log: `~/workspace/fscripts-core1.log`.
JUnit XML parsed with ElementTree, mtimes fresh (42 s old at parse):

| Class | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| JsBridgeTest | 41 | 0 | 0 | 0 |
| DocumentStartScriptsTest | 19 | 0 | 0 | 0 |
| RequestPipelineTest | 41 | 0 | 0 | 0 |
| DocumentGenerationTest (new) | 3 | 0 | 0 | 0 |
| ReportedResourceHintsTest (new) | 9 | 0 | 0 | 0 |
| FilterEngineAdBlockTest | 10 | 0 | 0 | 0 |
| WebRtcLeakGuardTest (neighbour) | 3 | 0 | 0 | 0 |
| **Total** | **126** | **0** | **0** | **0** |

Re-run after the sibling lane's B5 integration landed in the same
files (attempt 4, BUILD SUCCESSFUL in 34s after 3 journal-lock
retries; log `~/workspace/fscripts-core1.log`; XMLs fresh, 13 s old
at parse): **147 tests, 0 failures** — RequestPipelineTest 51/0
(+10, their step-11 await tests), ReportedResourceHintsTest 17/0
(+8, their awaitHint tests), FilterEngineAdBlockTest 13/0 (+3),
all other classes unchanged. This lane's tests still pass against
the B5-integrated tree.

### Gradle — `:feature-browser` (run 1, attempt 1, BUILD SUCCESSFUL in 17s)
`./gradlew :feature-browser:testDebugUnitTest --tests MediaSnifferTest
--tests CosmeticFiltersTest` (same daemon flags, offline). Log:
`~/workspace/fscripts-fb1.log`.

| Class | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| MediaSnifferTest | 42 | 0 | 0 | 0 |
| CosmeticFiltersTest (neighbour) | 6 | 0 | 0 | 0 |
| **Total** | **48** | **0** | **0** | **0** |

New tests: `JsBridgeTest` (+7: tracker generation, WebRTC gate combos,
headers on media-link + playlist paths, `parseRequestHeadersJson`
invalid→empty, Gap 7 extension-less `video/mp4` listed /
extension-less `application/octet-stream` dropped, live-swapped hint
sink); `DocumentStartScriptsTest` (+2: WebRTC guard markers, every-mask
0..127 guard presence; blob LRU ordering assertion added to existing
test); `RequestPipelineTest` (+2: reported hint wins over extension
hint; reported hint applies with ad-block off); `MediaSnifferTest`
(+5: `.ts` + MEDIA hint → null, `.m4s` + video MIME → null, real
media unaffected, AJAX media link + playlist carry headers).
No test was weakened, deleted, or skipped anywhere.

### Gradle — `:app` (SiteInfoSheet tests) — GREEN (run 4, attempt 1, BUILD SUCCESSFUL in 34s)
`./gradlew :app:testDebugUnitTest --tests SiteInfoSheetSslTest
--tests SiteInfoSheetWebRtcTest` (same daemon flags, offline). Log:
`~/workspace/fscripts-app1.log`. JUnit XML parsed with ElementTree,
fresh (84 s old at parse): SiteInfoSheetSslTest 3/0,
SiteInfoSheetWebRtcTest 3/0 — **6/6, 0 failures**.
- Run 1 (attempt 1): `:app` compiled, 6 tests ran, 1 failed — my new
  `SiteInfoSheetWebRtcTest.webrtc row shows the block state when the
  flag is set`: the explanatory note sits below the fold in the test
  viewport (`assertIsDisplayed` on a scrolled-out node). Production
  code was fine; the test needed `performScrollTo()` before the note
  assertion (the SSL row's note needs no scroll — it is higher up).
  Test fixed (scroll added, no production change).
- Runs 2–3 failed at `:fulguris-core:compileDebugKotlin` on
  F-BROWSER-SETTINGS' in-flight B5 edits (see §5, item 5 — resolved
  during verification; both were torn reads during their edits, not
  real breakage in the final tree).

## 4. Checklist rows (ticked 2026-12-03)

In `specs/025-1dm-logic-parity/1dm-parity.md`, annotated as
`done — 2026-12-03` (style of line 396), 11 rows:

- Line 120 (3.1 XHR wrap): A6/A12/A13/D1/D2/D3.
- Line 126 (blob LRU): D4.
- Line 134 (RESOURCE_TYPE_HINTS): B2 generation + reported-hints
  consumer; also lines 100 (step 10) and 503 (§18 generation counter).
- Line 451 (WebRTC §15): guard itself done (Batch I still owns the
  player side, line 475 stays not started).
- Line 200 (`handleM3u8Url` downloadable path (g)): Gap 5 (fragment
  guard) + Gap 7 (MIME-aware gate).
- Line 210 (`getAdditionalHeadersMapFromJavascriptJsonHeaders`):
  Gap 6 headers now carried to sink.
- Line 101 (step 11): reported hints consulted FIRST + apply with
  ad-block off (B2 half; the await half is the sibling's B5 note on
  the same row).
- Lines 283–284 (cosmetic rows): Gap 4 — **PARTIAL only**, with the
  host one-liner residual below; status changed done → partial, NOT
  marked fully done.

## 5. Residuals (NOT silently closed)

1. **Gap 4 host wiring (one line, `FulgurisBrowserHost.kt` —
   forbidden file):** `FilterEngineAdBlock` construction (line ~304)
   needs `applyCosmetics = { pageUrl, evaluate ->
   adBlock.cosmetics.applyCosmeticFilters(pageUrl, evaluate)}`. The
   client call site, seam, and adapter delegation are built and
   tested, but production injection only activates with that host
   line. Do NOT tick the cosmetic rows (parity lines 283–284) as
   fully done; annotate partial with this residual.
2. **WebRTC toggle reload (one line, same forbidden file):** host
   `onSiteSettingsChanged` only reloads on `adBlockOffChanged` /
   desktop-mode change; a WebRTC toggle change takes effect on the
   next document, not immediately. Needs `blockWebRTCLeak` added to
   the reload condition.
3. **K2 remainder:** full `UserScriptAPI` (runner, host policy,
   permission UI; parity row §18 line 503) still belongs to Batch K2;
   this lane built only the generation source + hints consumer.
4. **B5 waiter/engine-call side** belongs to F-BROWSER-SETTINGS;
   this lane's reported-hints store is consulted by the pipeline,
   not by the engine's `hintFor`.
5. **Sibling-lane interference during verification (RESOLVED,
   2026-12-03 ~01:23–01:41 UTC):** while this lane was verifying,
   F-BROWSER-SETTINGS edited `WebViewSettingsApplier.kt`,
   `WebPageTab.kt`, `RequestPipeline.kt` (added `awaitReportedHint`),
   `WebPageClient.kt` (added the `awaitReportedHint` call site), and
   `ReportedResourceHints.kt` (added B5 `awaitHint`). Two `:app`
   runs failed at `:fulguris-core:compileDebugKotlin` on their
   in-flight states (`WebViewSettingsApplier.kt:188`
   `computeHeadersMap` arity; `ReportedResourceHints.kt`
   `(hints as Object).notifyAll()`/`wait()` unresolved +
   `synchronized` R-inference cascade + `WebPageClient.kt:327`
   argument mismatch; `WebPageTab.kt:1175` `setReducedClientHints`
   unresolved). All three were torn reads during their edits, not
   real breakage: the files as read minutes later were
   self-consistent (the `WebPageTab` call had already been replaced
   by the sibling with `setUserAgentMetadataFromUa`), and the final
   tree compiles with all 147 `:fulguris-core` tests green. No file
   of theirs was touched by this lane; the only fixes made here were
   to this lane's own test (`performScrollTo`). Lesson for the
   parent: parallel lanes sharing one tree + one Gradle daemon will
   keep producing torn-read compile failures mid-edit — scoped
   re-runs after the tree settles are the remedy, not code changes.
