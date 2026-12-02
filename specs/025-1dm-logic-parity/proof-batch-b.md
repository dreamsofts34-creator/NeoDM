# Spec 025 Batch B — Request pipeline: proof

Date: 2026-12-02. Lane: Batch B implementation (spec 025, 1DM logic parity).
Status: **DONE — 23 of 23 Batch B rows ticked `done — 2026-12-02` in
`1dm-parity.md` (§2, lines 90–112). No row left open, no row n/a.**

Batch B = FEATURE_MAP §2 (request pipeline, 23 rows: the `RequestPipeline`
umbrella row + steps 1–18 + `shouldOverrideUrlLoading` + lifecycle
callbacks + `onScaleChanged` + the hard ordering rule). Builds on Batch A
(DONE, 86/0) and the strip (DONE — MCP, NIA, dual-connection NOT re-added).

## Test results (scoped, delta-only; JUnit XML parsed with ElementTree, mtimes verified fresh)

| Module | Classes | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| `:fulguris-core` | RequestPipelineTest (34), ResourceTypeHintTest (8), TabResourceListTest (6), RequestContextStoreTest (6), BlockPageHtmlTest (3), ListAdBlockNetworkAdapterTest (6), ListAdBlockerTest (7), FulgurisDownloadListenerTest (7), WebViewSettingsApplierTest (31), WebPageTabHeadersTest (3) | **111** | 0 | 0 | 0 |
| **Total** | **10 classes** | **111** | **0** | **0** | **0** |

All 10 XMLs fresh (mtime 11:20:30, run 11:19:29–11:20:30). Log:
`~/workspace/batchb-tests2.log` (BUILD SUCCESSFUL in 1m, attempt 1).
Run with `cleanTestDebugUnitTest` + `--no-build-cache` and
`-Dorg.gradle.jvmargs="-Xmx2048m -Djava.io.tmpdir=/home/hatch/workspace/tmp"`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`. No full `:app`
suite (OOMs on this VM, per standing rule).

New tests written in this batch: 57 (pipeline 34, hint 8, resource list 6,
context store 6, block page 3); the other 54 are pre-existing tests in the
touched classes (adapter 6, list blocker 7, download listener 7, applier 31,
tab headers 3), all still green — Batch A does not regress.

Compile verification (all BUILD SUCCESSFUL):
- `:fulguris-core:compileDebugKotlin` — `~/workspace/batchb-compile.log`
- `:fulguris-core:compileDebugUnitTestKotlin` — `~/workspace/batchb-testcompile.log` (attempt 2, after the fake-request fix below)
- `:app:compileDebugKotlin` + `:feature-browser:compileDebugKotlin` —
  `~/workspace/batchb-compile-app2.log` (BUILD SUCCESSFUL in 1m 6s)

## Files changed

New (10, all `:fulguris-core`):
- `.../pipeline/ResourceTypeHint.kt` — enum + `fromUrl` (DOCUMENT / SCRIPT /
  STYLESHEET / IMAGE / MEDIA incl. .m3u8/.mpd/.ts/.m4s / FONT / OTHER).
- `.../pipeline/TabResourceList.kt` — `InterceptedResource` + `TabResourceList`
  (add / clear-with-snapshot / restore-from-last-after-download-confirm;
  `@Synchronized`). **This is the per-tab list Batch F's sniffer/Grabber
  reads — shape is stable and documented here:** one record per intercepted
  request (`url`, `method`, `pageUrl`, `typeHint`, `isSubdocument`,
  `isMainFrame`, `blocked`, `rule`, `response`); cleared on a new main-frame
  navigation with the previous contents snapshotted to `lastResources`.
- `.../pipeline/RequestContextStore.kt` — `RefererEntry`,
  `RequestContextStore` interface, `InMemoryRequestContextStore` (bounded
  512-entry LRU — NeoDM's own memory-safety bound, not a 1DM behaviour).
- `.../pipeline/LocalhostProcessor.kt` — `LocalhostResult`,
  `LocalhostProcessor`, `NoOpLocalhostProcessor` (NeoDM has no local server).
- `.../pipeline/XhrConsumedTracker.kt` — mark once / consume once; Batch D
  marks entries from the JsBridge.
- `.../pipeline/BlockPageHtml.kt` — pure HTML generator (cream/ink NeoDM
  theme; rule + URL always shown, HTML-escaped; "Site blocked" vs
  "Page blocked").
- `.../pipeline/MainFrameNavigationHook.kt` — interface +
  `NoOpMainFrameNavigationHook`; Batch K1 implements it (password manager).
- `.../pipeline/RequestPipeline.kt` — the 18 steps in 1DM's exact order;
  `urlSkipPage` volatile; `xhrConsumed` public val for Batch D;
  `normalizedUrlForComparison` in the companion.
- `.../adblock/NetworkAdBlock.kt` — `NetworkDecision` + `NetworkAdBlock`
  interface (the §7 engine seam Batch C replaces with the real engine).
- `.../adblock/ListAdBlockNetworkAdapter.kt` — the Batch B adapter: the
  existing hostname-list blocker behind the seam.

Modified (7):
- `fulguris-core/.../DomainSettings.kt` — + `adBlockEnabled(domain)`,
  `blockWebsite(domain)`.
- `app/.../neo/FulgurisBrowserHost.kt` — `NeoDomainSettings` implements both
  (`state.adBlock && !siteSettings(domain).adBlockerOff`;
  `siteSettings(domain).blockWebsite`).
- `fulguris-core/.../view/WebPageTab.kt` — + `resourceList`,
  `requestContext` (per-tab state lives in `:fulguris-core`, owned by the
  tab — `TabsManager.newTab` constructs tabs in-core and `:fulguris-core`
  cannot see `:feature-browser`; Batch F/G1 read the stores through the tab,
  as 1DM reads them through the view).
- `fulguris-core/.../view/WebPageClient.kt` — + `pipeline` val (declared
  BEFORE the `init` that assigns it — see the compile fix below),
  `mainFrameNavigationHook`, `shouldInterceptRequest` delegates to
  `pipeline.intercept(request, webPageTab.targetUrl.toString())`,
  `onPipelineMainFrameNavigation` does the old main-frame bookkeeping
  (targetUrl update, pageLoadStartTime, `onPageFinishedDone = false`) only
  for NEW navigations, `finishOverrideUrlLoading` fires the hook when the
  load proceeds and the request is main-frame.
- Test fakes: `WebViewSettingsApplierTest.FakeDomainSettings` +
  `FulgurisDownloadListenerTest.FakeDomainSettings` (+ `adBlockEnabled` =
  true, `blockWebsite` = false).

## Design decisions (grounded in the decompiled `LightningWebClient.shouldInterceptRequest`)

- `pageUrl` semantics (from `getWebViewUrl(false)` + `EWebView.loadUrl`
  setting `currentUrl` before `super.loadUrl`): for a main-frame request the
  effective page URL IS the destination; for a subresource it is the tab's
  `targetUrl`. The only reading under which step 6's `blockWebsite` check
  makes sense.
- `isNewMainFrameNavigation` = `isForMainFrame` AND NOT `isRedirect` AND NOT
  `onlyFragmentChanged`. Fragment-only change = same-document.
  `onlyFragmentChanged` uses 1DM's `m7050` normalisation (`m7380`:
  scheme-insensitive for http(s), `www.` stripped, authority lower-cased,
  path dot-segments resolved, query + fragment kept). Reload (identical URL)
  counts as a new navigation; redirect legs do not.
- Steps 6/13/15 use `isNewNavigation` (not just `isForMainFrame`) — the
  decompiled code uses the `m7050` flag for all three.
- Step 2 `processPageStartCallback()` = a one-shot `Runnable` from an
  `AtomicReference`, run once and cleared, Throwables swallowed.
- Step 10 is only the user-script API document generation number (-1 until
  Batch K2) — it feeds the step 11 waiter, it does not return a response.
- Step 11 hint only when ad-block is on; the async `ResourceTypeHintWaiter`
  (generation ≥ 0) is Batch C.
- Step 3 static `i.m70` check + step 5 localhost: no-op seams (undecoded
  §28.2; NeoDM has no local start page server/proxy — localhost only exists
  in `:core-network` `ProxySupport.kt` as a proxy bypass, never a browser
  remap).
- Step 1 SW probe: stub returning null until Batch E. Step 18 relay: null
  until Batch K4.
- Step 14 exact order (decompiled): blocked → own response if present →
  block page if new main-frame navigation → `notifyAndReturnBlockingResponse`
  (noopframe for subdocuments, CORS-wrapped empty `text/plain` otherwise).
- Step 16: referer recorded only when non-empty, key = processed URL.
  Step 17: GET case-insensitive, headers cached or removed when empty,
  key = processed URL. `getAdditionalHeaders(url)` (Batch G1 consumer)
  merges cached headers with extras + Accept-Language.
- Step 7: `xhrConsumed` = `isXHRConsumeAndGet` once OR localhost-processed.
- Step 9 subdocument: non-main-frame + not XHR-consumed + (Accept header
  contains `text/html` OR DOCUMENT extension hint) — best-effort; 1DM's
  `isPlatformHtmlSubDocumentRequest` internals are undecoded (§28.2).
- Step 13 skip: `blocked` param = `networkResponse?.blocked ?: false`;
  `urlSkipPage` set; answer = the skip response (see the correction below).
- `shouldOverrideUrlLoading` (§2.2): the password-manager hook fires only
  for main-frame navigations on the current WebView with a non-null manager;
  `isServerRedirectRequest` = feature-gated `request.isRedirect()` in
  try/catch.
- `onBlocked(url, rule, isMainFrame)` callback: Batch B wires it to a
  `FulgurisLog.w` in the client (diagnosable); Batch C wires the
  counter/shield (§7.5). It only fires on the notify path (blocked without
  own response), never for Batch B production blocks (they carry an own
  response or hit the block page).
- Engine seam: page ad-block off → list never consulted (1DM step 8 gate, on
  top of the list's own per-request-host exemption); blocked subresource keeps
  the list's empty 200 response; blocked main-frame carries NO own response
  so the pipeline answers with the block page (replaces the old blank white
  load). Rule name `"hostname-list"`. `getUrlSkipTarget` returns null until
  Batch C; `cacheCosmeticFiltersInfo` is a no-op until Batch C.
- `onScaleChanged` row: pre-existing fork code verified against the row —
  `prefs.textReflowEnabled`, change > 2.5%, 100 ms delay, `JsScripts.textReflow`.
- Lifecycle row: `onLoadResource` / `onPageStarted` / `onPageFinished`
  pre-existed (spec 019); Batch B's contribution is the step-6 callback
  (`onPipelineMainFrameNavigation`) re-arming them — targetUrl update,
  pageLoadStartTime, `onPageFinishedDone = false` — only for NEW navigations.

## Corrections found by testing (all fixed in-batch, no reverts)

1. **Step 13 was a 302 — wrong, and would fail open on modern Android.**
   The first implementation answered a skip with `302 + Location`. The
   step-13 test failed with `IllegalArgumentException: statusCode can't be
   in the [300, 399] range`, thrown by the REAL framework
   `WebResourceResponse.setStatusCodeAndReasonPhrase` (android-all, sdk 35):
   the framework forbids 3xx in `WebResourceResponse`. A 302 would crash the
   intercept on modern Android and fail open to the ad redirect. Re-reading
   the decompiled code showed the true mechanism: 1DM's
   `getUrlSkipResponse(target)` returns a **200 text/html page that redirects
   itself** — `<noscript><meta http-equiv="refresh" content="0;url=…">` +
   `<script>location.replace("…")</script>`, with the target encoded in both
   contexts (numeric character references in the meta URL, `\uXXXX` escapes
   in the script string). `RequestPipeline.skipResponse` / `skipPageHtml`
   now implement exactly that shape in NeoDM's own code; the step-13 test
   asserts the page (mimeType, meta refresh, `location.replace`, encoded
   target in both contexts) instead of a 302. The observable behaviour is
   unchanged from the row — the ad redirect is answered, never loaded.
   Open follow-up (not Batch B scope): 1DM also tracks skips with
   `UrlSkipHistoryMarker` (`recordUrlSkipHistoryMarker` /
   `finishPendingUrlSkipHistoryMarker` / `discardUrlSkipMarkersAfterIndex`)
   so Back from a skip target does not land on the skip page (which would
   instantly re-redirect). Without it, Back from a skip target returns to
   the skip page and re-redirects forward — a UX wart for Batch H (tabs /
   history) to wire.
2. **`WebResourceRequest` is an interface in the API 36 stub jar** (verified
   with `javap` on `android.jar` — `public interface`, no constructor), so
   `class FakeRequest : WebResourceRequest()` cannot compile
   (`NO_CONSTRUCTOR`). The fakes are now anonymous implementations via a
   `request(...)` factory function — the same pattern as the existing
   `ListAdBlockerTest.request`. No production change was needed.
3. **`emptyResponse()` is a private member of `ListAdBlocker`, not a shared
   helper** — the test's call inside the nested (non-inner) `FakeEngine`
   failed with "outer class cannot be used as receiver". It is now a
   file-private top-level `emptyResponse()` in `RequestPipelineTest.kt`,
   usable from the nested engine class and the test methods alike.
4. **Block-page XSS-ish hole:** `BlockPageHtml.forBlocked` interpolated the
   rule RAW into the reason sentence (`"…rule \"$rule\"."`), while the
   `<code>` blocks escaped it — a rule containing HTML would inject markup
   into the block page. The reason now uses `escapeHtml(rule)`; the test
   (`html in the url and rule is escaped`) covers it.
5. **Compile fix:** `WebPageClient.kt` `INITIALIZATION_BEFORE_DECLARATION` —
   the `pipeline` val was declared after the `init` that assigns it; moved
   the declaration before `init`.
6. **Wrapper lesson (not a code bug):** `run-batchb.sh` greps the WHOLE
   appended log for `Timeout waiting to lock journal cache`, so once ANY
   earlier attempt hit a journal-lock, every later failure was misclassified
   as journal-lock and retried 12 times (this burned the compile-error
   attempts and the first test-failure run). Use a FRESH log file per run;
   the authoritative run used `batchb-tests2.log`. The wrapper itself was
   not edited (shared with other lanes' copies).

## Open items / seams for later batches (all named, none silent)

- Step 1: SW probe stub returns null until Batch E installs the bridge.
- Step 3: static `i.m70` check is a hook returning null — the check itself
  is undecoded (§28.2); do not guess it.
- Step 5: localhost processor is a no-op — NeoDM has no local start page
  server/proxy.
- Step 6: `SiteSettingsResolver` lookup is exact-host only; the subdomain
  walk-up (`isUseForSubDomain` gate) is Batch J.
- Step 9: subdocument detection is best-effort (Accept + extension);
  1DM's `isPlatformHtmlSubDocumentRequest` internals are undecoded (§28.2).
- Step 10: user-script generation is -1 until Batch K2.
- Step 11: the async `ResourceTypeHintWaiter` (generation ≥ 0) is Batch C.
- Step 13: loadurl/skip RULES are Batch C's engine (`getUrlSkipTarget`
  returns null until then); the mechanism + skip page are Batch B. History
  markers (item 1 above) belong to Batch H.
- Step 15: cosmetics are a no-op until Batch C.
- Step 18: relay is null until Batch K4.
- Batch D marks `xhrConsumed` from the JsBridge; Batch F/G1 read
  `TabResourceList` / `RequestContextStore` through the tab.
- Deliberate behaviour changes (1DM parity, flag in the Beta.6 handover):
  ad redirects are now answered with the skip page (movies4u class dead);
  blocked main-frame navigations show the named block page instead of a
  blank white load.

## Notes for the parent / other lanes

- The `:app` compile was blocked mid-batch by Lane 2's in-flight
  `:core-data` edit (`DownloadRepository.kt:289`, malformed mid-edit G2
  code, mtime 10:37:52 UTC — the `upsertResumeRecord` work). NOT a Batch B
  issue, NOT touched by this lane. Re-ran after Lane 2's tree compiled
  again: `:app` + `:feature-browser` BUILD SUCCESSFUL
  (`batchb-compile-app2.log`). If `:app` ever fails again in this window,
  check whether another lane is mid-edit before assuming a Batch B
  regression.
- Shared-daemon contention with Lane 2 was heavy during this batch
  (attempts 1–4 journal-lock on the first test run). The wrapper's
  idle-wait + retry handled it; no daemon was killed by this lane.
- A runtime restart interrupted the first full test run mid-flight
  (session `proc_8d932d7ca181`, no confirmed result). Its attempt 2 had
  already written fresh XMLs (11:16:21): 111 tests, 2 failures — the two
  real failures fixed above (items 1 and 4). The authoritative run is the
  fresh-log re-run (`batchb-tests2.log`, 111/0).
- No engine download-path code touched (G1/G2). No Beta.5 APK touched. No
  custom Compose UI touched. No warn-before-data dialog touched (spec 023
  B-01). No MCP / NIA / dual-connection re-added. Batch A settings/prefs
  model untouched (including the `acceptThirdPartyCookies` fix).
