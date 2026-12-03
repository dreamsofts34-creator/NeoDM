# FINAL re-audit — NeoDM Spec 025, browser core (§1–§3), 2026-12-03

Read-only re-audit subagent (no edits, no builds/tests, no push, no
SSH/VPS). Clean-room: 1DM research notes read for analysis only; no
1DM code/strings/assets copied anywhere in this report beyond short
quoted identifiers needed as evidence.

**Scope:** FEATURE_MAP §1–§3
(`~/workspace/research_notes/1dm/FEATURE_MAP.md`) vs checklist §1–§3
(`specs/025-1dm-logic-parity/1dm-parity.md`) vs the actual tree
(main head `5dcac84d` + all gap-fix batches landed: F-ENGINE,
F-SCHEDULER + both re-arms, F-DOWNLOADS-LIST, F-APP-CHROME,
F-GRABBER-SEARCH, manifest flags, F-HANDOFF + Gap 15 hook,
F-TABS-CRASH, F-BROWSER-SETTINGS + host one-liners, F-SCRIPTS,
F-RELAY, crash-fix lane). Every "done" row was re-verified in code;
row text was never trusted. Method: read the row, read the file:line
it names, read the fix proofs
(`proof-gap-browser-settings.md`, `proof-gap-scripts.md`,
`proof-gap-browser-settings-host.md`, `proof-gap-relay.md`) only as
leads, then confirmed or refuted each claim against the tree.

## Verdict headline

**ZERO gaps is NOT proven for §1–§3. 82 of 90 rows verified done;
8 rows still open, covering 6 distinct remaining row-gaps (R-1–R-6),
plus 2 further items: R-7, an adjacent one-line defect under an
otherwise-done row, and R-8, a plan gap (per-site script modes with
no owning row). 8 remaining items in total. No P0, no P1 remains in
this span.** The first audit's §1–§3 P1s are all closed
(A1 per-site-before-first-request, A2 reload branch, A5 viewport,
A7 pref split at the seam, A11 UA metadata, B2 httpsEverywhere,
B5 hint await, C3 per-navigation XRW, Gap 12 skip page-URL, B3
walk-up live in both paths, relay transport built). What is left is
P2: two unwired seams (B4 surrogate factory, relay bit-4
activation), one unlanded heuristic fix (A9), two interface-only
pref splits, one unimplemented reload nuance, one K2-owned half
(B6), one one-line platform quirk, and one unowned plan item
(per-site script modes).

## Counts

| Section | Rows | Verified done | Still open |
|---|---|---|---|
| §1 WebView engine settings | 38 | 34 | 4 |
| §2 Request pipeline | 23 | 20 | 3 |
| §3 Document-start scripts | 29 | 28 | 1 |
| **Total §1–§3** | **90** | **82** | **8** |

Still-open rows by gap: R-1 B4 (§2 step 3); R-2 A9 (§2 step 9);
R-3 relay activation (§2 step 18 + §3 relay row — one gap, two
rows); R-4 pref splits (§1 step 2 + §1 step 18 — one gap, two
rows); R-5 A14 reload nuance (§1 step 13); R-6 B6 (§1 crash
recovery). R-7 (iOS platform quirk) sits under the §1 UA-metadata
row, which is otherwise verified done — it is counted as a
remaining item, not as a still-open row. R-8 (unowned per-site
script modes) has no row at all.

## Per-row verdict table

Status key: **done** = verified in code; **OPEN** = still-open gap
(see §Remaining gaps); **n/a** = verified not-applicable;
**not-built** = correctly not built per a recorded decision;
**divergence** = verified done with a recorded, evidenced
divergence from 1DM.

### §1 WebView engine settings (38 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `WebViewSettingsApplier` — `applyBaseSettings` + `applyPreferences` (20 steps) | done | `fulguris-core/.../view/WebViewSettingsApplier.kt` — both entry points present, steps numbered in comments |
| API < 17 `setEnableSmoothTransition(true)` | n/a | No such branch in the applier; minSdk 29 (applier KDoc states it) |
| API > 16 `setMediaPlaybackRequiresUserGesture(true)` | done | `WebViewSettingsApplier.kt: applyBaseSettings` — `setMediaPlaybackRequiresUserGesture(true)` |
| `setMixedContentMode(1)` NEVER_ALLOW, always | done | Same — `setMixedContentMode(MIXED_CONTENT_NEVER_ALLOW)` |
| Normal tab: domStorage true, cacheMode −1, databaseEnabled true | done | Same — else-branch |
| Incognito: domStorage = !pref, databaseEnabled false, cacheMode 2 | done | Same — `domStorage = !blockImagesGlobal` where `blockImagesGlobal = !prefs.loadImages`, i.e. domStorage = loadImages; dex-confirmed A8 (see adjudications) |
| supportZoom/builtInZoomControls true, displayZoomControls false | done | Same |
| allowContentAccess true, allowFileAccess true | done | Same |
| API ≥ 16 file-URL access false/false | done | Same |
| Database path `setDatabasePath` API < 19 | n/a | No such call; minSdk 29 |
| Step 1: `i.x73` setup call (effective URL) | done | `applyPreferences`: `effectiveUrl` anchors all steps; internals undecoded (§28.2) — recorded, best-effort |
| Step 2: `setSystemAutofillEnabled(pref)` | **OPEN (R-4)** | Applier reads `prefs.autofillEnabled` (`WebViewSettingsApplier.kt`), but the property exists only as the interface default `get() = savePasswordsEnabled` (`FulgurisCorePreferences.kt:86`) — no host override, no distinct pref, no UI anywhere in `app/src` (grep: zero overrides). Production still collapses step 2 into step 12's pref |
| Step 3: DNT header | done | `computeHeadersMap`: DNT `1` iff `prefs.doNotTrackEnabled` |
| Step 4: Save-Data header | done | Same — Save-Data `1` iff enabled |
| Step 5: `RequestedWithHeaderPolicy` + synchronise | done | `computeHeadersMap` calls `applyForNavigation(headers, url, ...)` (C3); `RequestedWithHeaderPolicy.kt` present with sport5/kissanime exceptions |
| Step 6: `setDefaultTextEncodingName(pref or "UTF-8")` | done | `prefs.textEncoding.ifBlank { "UTF-8" }` |
| Step 7: `setColorMode(pref)` | done | `target.applyColorMode()` |
| Step 8: `setGeolocationEnabled(true)` always | done | Literal `true` |
| Step 9: plugin state API < 19 | n/a | No such branch; minSdk 29 |
| Step 10: reload → `setUserAgent` | done | `if (reload) applyUserAgentForUrl(target, effectiveUrl)` |
| Step 11: `syncChromeClientHintHeaders` Sec-CH-UA | done | `syncChromeClientHintHeaders` present; hints gated on XRW presence — adjudicated as 1DM's own default, not a gap (see adjudications, hints P1 #15) |
| Step 12: `setSaveFormData(pref && !incognito)` | done | `prefs.savePasswordsEnabled && !isIncognito` |
| Step 13: JavaScript — blank/start TRUE, else per-site | **OPEN (R-5)** | Per-site default true matches dex-corrected A14; but the reload nuance (1DM: global pref wins over per-site on reload) is NOT implemented and is unimplementable without a global JS pref, which does not exist and has no owning row (§22 has none) |
| Step 14: layout NARROW_COLUMNS → TEXT_AUTOSIZING (try/catch) | done | Present with try/catch + `FulgurisLog.e` on failure |
| Step 15: images per-site / reload-global / current-URL | done | A2 verified: `WebPageTab.reload()` calls `applyPreferences(settingsTarget, url = null, reload = true)` (`WebPageTab.kt:1401`) and `loadUrl(url, applySettings = false)`; applier `when` matches the dex branch order |
| Step 16: `setJavaScriptCanOpenWindowsAutomatically(true)` | done | Literal `true` |
| Step 17: `setSupportMultipleWindows(pref)` | done (divergence) | `prefs.popupsEnabled && !target.modifiesHeaders` — the `!modifiesHeaders` guard is KEPT against 1DM; adjudicated acceptable (see adjudications, A4) |
| Step 18: `setUseWideViewPort(pref)`, `setLoadWithOverviewMode(pref)` | **OPEN (R-4)** | Applier reads `prefs.wideViewportEnabled`, but it exists only as the interface default `get() = overviewModeEnabled` (`FulgurisCorePreferences.kt:107`) — no host override; production still drives both from one pref. Same gap item as step 2 |
| Step 19: text zoom per-site ≥ −1 else global | done | `domainSettings.textZoom(domain)` (fallback inside) |
| Step 20: third-party cookies ON unless block pref | done | `if (isIncognito) false else domainSettings.thirdPartyCookiesEnabled(domain)` |
| UA: `setUserAgentString` + `applyUserAgentMetadata` | done | `buildUserAgentMetadataFromUa` (`utils/UserAgent.kt:61`) used at both call sites (`WebPageTab.kt:1178, 2069` via `setUserAgentMetadataFromUa`); `UserAgentMetadataTest` exists per proof |
| UA: desktop detection (mode OR per-site == 2) | done | `resolveDesktopForUrl` |
| UA: `isDesktopUserAgentString` / `isWow64UserAgent` | done | Present, exact token checks |
| UA: per-site switching on navigation | done | A1 verified: `WebPageTab.loadUrl` applies settings before `webView.loadUrl` (`WebPageTab.kt:1698`); `WebPageClient.finishOverrideUrlLoading` applies them for link clicks (`WebPageClient.kt:966+`, `applyPerSiteSettingsForNavigation(url)` before the load proceeds) |
| UA: back/forward re-apply | done | `applySettingsForHistoryIndex` (`WebPageTab.kt:1554-1573`) |
| Crash recovery: `reinitWebViewOnCrash` | **OPEN (R-6)** | `WebPageTab.reinitWebViewOnCrash` (`WebPageTab.kt:991`) re-runs settings + reload on the live WebView; clients/JSInterface/document-start scripts persist on the WebView — that half is covered. The user-script-API half is missing because `UserScriptAPI` does not exist anywhere in the tree (Batch K2, §18 "not started") |
| Applier runs on every tab creation + reload/navigation | done | `applyBaseSettings` at `WebPageTab.kt:1140` (init) and `:993` (reinit); `applyPerSiteSettingsForNavigation` from `loadUrl`, `shouldOverrideUrlLoading`, `onPageStarted` (safety net), history navigation |
| Debug-logs settings snapshot in export header | done | `FulgurisBrowserHost.kt:3475+` — snapshot builder names mixed-content mode, gesture flag, third-party-cookie flag, UA string |

### §2 Request pipeline (23 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `RequestPipeline` — 18 steps, named/testable, single choke point | done | `fulguris-core/.../pipeline/RequestPipeline.kt` — `interceptUnsafe` runs steps 1–18 in order; fail-open wrapper `intercept` (crash fix) |
| Step 1: SW `interceptProbe` first | done | Step 1 call present |
| Step 2: `processPageStartCallback()` | done | One-shot `AtomicReference` slot, `getAndSet(null)` + run, never throws; resolved by design (C4 — only 1DM producer is the mail/intent translation branch, which does not exist in NeoDM; no production wiring, hook kept) |
| Step 3: static `i.m70` URL check | **OPEN (R-1)** | Seam only: ctor param `staticUrlResponse: (String) -> WebResourceResponse? = { null }` (`RequestPipeline.kt:84`), consulted at steps 3/5 — zero production producers (grep: no `staticUrlResponse` wiring in `WebPageClient.kt` or `FulgurisBrowserHost.kt`). Decoded as the ad-block surrogate/redirect factory; unwired |
| Step 4: blank page URL → null | done | `if (effectivePageUrl.isBlank()) return null` |
| Step 5: `processLocalhost` + `i.m70` again | done | `localhostProcessor.process` + second `staticUrlResponse` call |
| Step 6: main-frame clear/block/`httpsEverywhere` | done | `clear(snapshot = true)`, `blockWebsiteForPage` → block page, B2 upgrade: `httpsEverywhereForPage` → self-redirecting skip page to `https:` (`WebPageClient.kt:347` wires it from `domainSettings.httpsEverywhere`) |
| Step 7: `isXHRConsumeAndGet` marker | done | `xhrConsumed.consumeAndGet(processedUrl, request.method)` |
| Step 8: `mAdBlock.isBlockAd(pageUrl)` | done | `networkAdBlock.isBlockAd(effectivePageUrl)` |
| Step 9: `isPlatformHtmlSubDocumentRequest` | **OPEN (R-2)** | `isSubdocumentRequest` (`RequestPipeline.kt:387`) is still the pre-audit approximation (Accept `text/html` OR `.html` extension) with the "best-effort, internals undecoded" comment; no fix in any landed proof (A9 appears in no fix-lane item list and in no proof file). Misclassifies non-XHR HTML fetches |
| Step 10: user-script API document generation | done | B2 verified: `WebPageClient` owns per-tab `DocumentGeneration` (first document = 0, `noteNewDocument` once per navigation), passed as `userScriptDocumentGeneration` (`WebPageClient.kt:334`) |
| Step 11: `getResourceTypeHint` + async waiter | done | B5 verified: `awaitReportedHint` wired (`WebPageClient.kt:341-342`, `ReportedResourceHints.awaitHint`, 200 ms / 20 ms); reported hints consulted FIRST and apply even with ad-block off (`RequestPipeline.kt` step 11). The literal waiter-generation threading was correctly NOT done — the waiter's generation is the engine compile generation (`FilterEngineAdBlock.kt:93` delegates `getResourceTypeHint` to `hintWaiter.hintFor` with `completedBaseGeneration`), a different counter; threading the document generation there would silently disable the engine hint |
| Step 12: `AdBlock.getNetworkResponse(...)` | done | Decide call present with the awaited hint; the `es3` waiter object is internal to the engine's decide and the awaited hint is the same value it would resolve (proof evidence accepted; `hintWaiter` IS passed to the adapter by the host, `FulgurisBrowserHost.kt` ~line 326) |
| Step 13: `getUrlSkipTarget` loadurl/skip | done | Gap 12 verified end to end: pipeline passes source `pageUrl` (4-arg), `FilterEngineAdBlock.skipTargetWithPage` prefers the 4-arg lambda, host wires `skipTargetWithPage = { tabId, url, pageUrl, blocked -> adBlock.getUrlSkipTarget(tabId, url, pageUrl, blocked) }` (`FulgurisBrowserHost.kt:323`), 3-arg kept as fallback |
| Step 14: resource record + blocked handling | done | `addResource` (unless localhost), own response → return, main-frame → block page, else `notifyAndReturnBlockingResponse` (`noopframe` for subdocuments, CORS empty `text/plain` otherwise) |
| Step 15: `cacheCosmeticFiltersInfo(pageUrl)` | done | Called on new main-frame navigation when ad-block on |
| Step 16: referer recording | done | `recordReferer` when non-empty |
| Step 17: GET header cache | done | `cacheHeaders` for GET; F-HANDOFF reuse verified by the audit tracker (credential-store alias + `additionalHeadersJson`) — row's 2026-12-03 note stands |
| Step 18: `shouldRelayWebResource(...)` | **OPEN (R-3)** | Transport verified built and wired: `WebResourceRelay.serve` passed as `relay` (`WebPageClient.kt:357`), `serve` + `shouldRelay` + `register` exist (`WebResourceRelay.kt:171,191,214`). But the producer is unreachable in production: the JS creates `window.__ndmWebResourceRelay` only when mode bit 4 is set (`DocumentStartScripts.kt:436-447`), and `DomainSettings.getAjaxOverrideMode` returns constant `1` — bit 4 is never set, no per-site setting or UI sets it (relay proof §caveat, confirmed in code) |
| `shouldOverrideUrlLoading` → autofill navigation hook | done | `finishOverrideUrlLoading` calls `mainFrameNavigationHook.onMainFrameNavigation(url, isServerRedirect)` |
| `onLoadResource` / `onPageStarted` / `onPageFinished` | done | All three overrides present in `WebPageClient.kt` |
| `onScaleChanged` 2.5% / 100 ms text reflow | done | A10 verified: `zoomScale = 1.0f` (`WebPageClient.kt:201`); `changeInPercent = abs(100 - 100 / zoomScale * newScale)` now computes correctly on the first change; 100 ms `postDelayed` reflow JS present. No `WebPageClient` harness test exists (admitted in proof) — code read correct, see adjudications |
| Ordering rule (hard): SW probe step 1, engine call before resource recording | done | Order in `interceptUnsafe` is 1 → 12 → 14 as specified |

### §3 Document-start scripts (29 rows)

| Row | Verdict | Evidence |
|---|---|---|
| `DocumentStartScripts` engine — 128 cached combinations, bitmask, `AtomicReferenceArray` | done | `combinedCache = AtomicReferenceArray<String?>(128)`, `getCombined(mask)` with bit order AJAX/POPUP/WEBSOCKET/VIEWPORT/TEXT_SELECTION/RESOURCE_TYPE_HINTS/DDOS_CHECK; `computeMask` all-on = 127; `DocumentStartScriptsTest` loops masks 0..127 |
| 3.1 guard: `__idmAjaxOverrideInstalled`, requires XHR, mode bits 1/4, `getTopDocumentUrl` | done | `AJAX_SCRIPT` guard present (NeoDM marker `__ndm_ajax_installed`); mode read via bridge; neither bit → no install |
| 3.1 XHR wrap: `open`/`send`/`abort`/`setRequestHeader`/`overrideMimeType`, `logXHR`, load/loadend → `handleM3u8Url` | done | A6/A12/A13/D1–D3 verified in the JS: prototype-level patch (`XMLHttpRequest.prototype`), `overrideMimeType` wrapped + content-type fallback, per-send epoch (exactly one report per send), blocked XHR neuters only the platform `open` URL while `logXHR`/reports keep `originalUrl`; Node smoke 11/11 per `proof-gap-scripts.md` (not re-run — read-only brief) |
| 3.1 forbidden-header list | done | `FORBIDDEN` list + `FORBIDDEN_PREFIXES` (`access-control-request-`, `proxy-`, `sec-`) in `AJAX_SCRIPT` — covers the spec list verbatim |
| 3.1 blocked XHR → blob `about:blank` neuter | done | Same (D1) |
| 3.1 DDOS exemption (`isDDOSCheckQueryParam`, `checkIDMDDOSEarly`, `_cf_chl_opt`) | done | Present in `AJAX_SCRIPT` (`isDdosUrl`, top-window early check) |
| 3.1 relay: `__idmWebResourceRelay`, state save/restore, 8 fields | **OPEN (R-3)** | Transport verified: `WebResourceRelay` (native) + JS transport (`__ndmWebResourceRelay`, detach/restore/send/abort/fetch, `takeNdmXhrRequestState`/`restoreNdmXhrRequestState`, 8 fields per KDoc). Same activation gap as §2 step 18 — bit 4 never set in production, so the object is never created. One gap, two rows |
| 3.1 fetch wrap: Promise, observed `text()`/`json()`/`arrayBuffer()`/`clone()`, metadata setTimeout 0, `bodySent`, 2,097,152-byte cap, `TypeError("Failed to fetch")` | done | A12/D3 verified in JS: method + headers read from `Request` or `init`, byte-accurate truncation via `TextEncoder`/`TextDecoder` (2,097,152 UTF-8 bytes), sync throw → `Promise.reject` |
| 3.2 blob registry: 5 entries / 50 MB, LRU touch, evict ownerless | done | `BLOB_REGISTRY_SCRIPT`: `touch()` = delete-before-set; caps present |
| 3.2 blob API: `put`/`get`/`getMetadata`/`remove`/`retain`/`release`, fragment stripped | done | Present in registry script (D4: `put()` now delete-before-set) |
| 3.2 wraps `createObjectURL`/`revokeObjectURL` | done | `origRevoke` wrap present; `createObjectURL` registration in script |
| 3.2 `captureBlobMetadata` → `{fileName, extension, mimeType, size, isFile}` | done | Present (`DocumentStartScripts.kt:182` — exact shape) |
| 3.3 DDOS evidence: `_cf_chl_opt`, `#challenge-error-text`, `#challenge-form` `/cdn-cgi/l/chk_`, `decodedBodySize > 307200` → not challenge, selector set, `noscript` rule | done | Present (`DocumentStartScripts.kt:1176-1200+` — `_cf_chl_opt` object check, form action, `jschl_vc`, `/orchestrate/`, 307200 constant in file KDoc + logic) |
| 3.3 `checkDDOSPage(url, title, hasEvidence, outerHTML)` on DOMContentLoaded or immediately | done | Present in DDOS script |
| 3.4 POPUP: mode ≤ 0 → no install; wraps `window.open`; `prepareWindowOpen` → token → finally `clearWindowOpen` | done | Present in `POPUP_SCRIPT` |
| 3.4 POPUP: also wraps `frame`/`iframe` contentWindows | done | `wrapOpen(frames[i].contentWindow)` (`DocumentStartScripts.kt:907`) |
| 3.5 RESOURCE_TYPE_HINTS: requires JSInterface + UserScriptAPI; `isResourceTypeHintsEnabled`; generation ≥ 0; MutationObserver + initial query; batches of 32 via `reportResourceUrls` | done | B2 verified: per-tab `DocumentGeneration` bound onto the bridge by `WebPageClient` (`bridge.documentGenerationTracker = documentGeneration`, `JsBridge.kt:145,228`); script reads `bridge.getDocumentGeneration()`, returns unless ≥ 0 (`DocumentStartScripts.kt:1095-1097`); batches of 32; `reportResourceUrls` forwards to `ReportedResourceHints`; step 11 consults reported hints first. (The "UserScriptAPI" half is K2's generation source in 1DM; NeoDM substitutes its own live `DocumentGeneration` — the script works without it. Two KDocs still say the script "stays dormant until Batch K2" — stale wording, see observations) |
| 3.5 hints: http(s) only, ≤ 4096 chars, fragment stripped, non-`.js`/`.mjs`/`.css` only | done | Present in hints script + `RESOURCE_HINT_MAX_ELEMENTS = 4096` (`DocumentStartScripts.kt:93`) |
| 3.5 hints: capped at 4096 tracked elements | done | Same constant |
| 3.6 TEXT_SELECTION: mode 1/2, mode 2 copy/paste `stopImmediatePropagation` | done | Present in `TEXT_SELECTION_SCRIPT` (mode constant 0 by default — per-site control unowned, see R-8) |
| 3.6 TEXT_SELECTION: injects `user-select: auto !important` + `#inject_idm_text_selection`, MutationObserver retries until `<head>` | done | Present |
| 3.7 VIEWPORT: mode 1/2 meta contents | done | Present in `VIEWPORT_SCRIPT` (mode constant 0 by default — per-site control unowned, see R-8) |
| 3.7 VIEWPORT: removes existing metas, injects `#inject_idm_viewport`, MutationObserver repairs | done | Present |
| 3.8 WEBSOCKET: requires `Proxy` + `Reflect.construct`; `isWebSocketOverrideEnabled`; `http:`→`ws:` / `https:`→`wss:`; URL validation | done | Present in `WEBSOCKET_SCRIPT` (default off — per-site control unowned, see R-8) |
| 3.8 WEBSOCKET: disallowed → `DOMException("The WebSocket connection was blocked.", "SecurityError")` | done | Present |
| `JsBridge` method set (21 methods) | done | All 21 present as `@JavascriptInterface` in `JsBridge.kt`: `handleM3u8Url`, `logXHR`, `isAjaxConnectionAllowed`, `getAjaxOverrideMode`, `getPopupOverrideMode`, `prepareWindowOpen`/`clearWindowOpen`, `checkDDOSPage`, `isWebSocketConnectionAllowed`, `reportResourceUrls`, `getTopDocumentUrl`, `getViewportMode`, `getTextSelectionMode`, `isResourceTypeHintsEnabled`, `grabDownloadLink`, `getGenericVideoLink`, `isUrlCaptured`, `closeBlobStream`, `getAdditionalHeadersMapFromJavascriptJsonHeaders`, `executeOnService` (plus extras: `isWebSocketOverrideEnabled`, `getDocumentGeneration`, relay methods, `isWebRtcLeakProtectionEnabled`, `isDDOSCheckQueryParam`, `handleBannerClick`) |
| `JsBridge` start-page bridge methods | not-built (correct) | Row records the §25 decision; methods absent by design |
| Long-press capture script (`element_long_press.js`, nonce) | done | `installLongPressCaptureScript` (`DocumentStartScripts.kt:1411`, nonce `__NDM_LONG_PRESS_NONCE__`); installed per tab (`WebPageTab.kt:832`) |
| Feature-check + Debug-logs flag when WebView lacks `DOCUMENT_START_SCRIPT` | done | `isDocumentStartScriptSupported()` (`DocumentStartScripts.kt:1387-1388`); unsupported → `host.onDocumentStartUnsupported()` → `NeoLog.i` "Document-start scripts unsupported on this WebView — intercept-only mode" (`FulgurisBrowserHost.kt:1855`) |

## Remaining gaps

### R-1 — B4: step-3 static `i.m70` surrogate/redirect factory unwired (P2)

- **Class:** (a) — logic in FEATURE_MAP with a checklist row, fix attempted (decoded) but not built.
- **1DM evidence:** FEATURE_MAP §2 step 3 + §7.4 (AdGuard scriptlets / `noop.*` stubs). Decoded by F-BROWSER-SETTINGS (dex, `Li/m70;.ۦۖ�`, 1982 insns): the static check maps well-known tracker/ad script filenames to neutered placeholder responses (`hd-main.js`, `addthis_widget.js`, `outbrain-widget.js`, `noop-0.5s.mp3`, `amazon_ads.js`, `monkeybroker.js`, `doubleclick_instream_ad_status.js`, `chartbeat.js`, `click2load.html`, `google-analytics_cx_api.js`, `nobab.js`, `google-analytics_inpage_linkid.js`, `ampproject_v0.js`, `noeval.js`, `ligatus_angular-tag.js`, `html-load.js`, `noop-0.1s.mp3`, `google-ima.js`, `popads.js`, `noeval-silent.js`, `1x1.gif`, `32x32.png`, `popads-dummy.js`, `googletagmanager_gtm.js`, `scorecardresearch_beacon.js`, `amazon_apstag.js`, `2x2.png`, `nofab.js`, `google-analytics_analytics.js`, `noop-1s.mp4`, …).
- **What is present:** the pipeline seam only — `staticUrlResponse` ctor param (`RequestPipeline.kt:84`), consulted at steps 3/5, default `{ null }`; the engine already supports `$redirect=` rules and `ScriptletCatalog` already holds the surrogate resources (`noopjs`/`noopcss`/`noophtml`/`noopframe`/`nooptext`/`noopxml`/`noopmp3`/`noopmp4`/`noop-0.1s.mp3`/`noop-0.5s.mp3`/`noop-1s.mp4`/VAST/VMAP, plus `google-analytics` and `googletagmanager-gtm` scriptlet stubs); the host adapter already maps decisions via `ScriptletCatalog::redirectResource`.
- **What is missing:** a producer — a filename→surrogate map for the decoded names, wired as `staticUrlResponse` in the pipeline construction in `WebPageClient.kt`. Size: small (one map + one lambda + tests; no new catalog work — the resources exist; `neodm-filters.txt` contains zero `$redirect=` rules today, so no list rule covers it either).
- **User-visible effect:** a first-party/self-hosted copy of a known ad/tracker script (or any of the decoded filenames served from a host no list blocks) loads and runs instead of being answered with a stub; a list-blocked script gets an empty `text/plain` response instead of a JS stub, so a page that depends on the script's globals throws where 1DM's stub would have defined them. Mitigated by the seeded domain blocks (`||doubleclick.net^`, `||google-analytics.com^`, `||googletagmanager.com^` in `neodm-filters.txt`) — hence P2, not P1.
- **Adjudication:** the seam is NOT sufficient for "done". A seam with no producer is the same state the audit found, only better labelled. This row stays open until a producer is wired.

### R-2 — A9: subdocument heuristic misclassifies non-XHR HTML fetches (P2)

- **Class:** (a) — audit finding, assigned to no fix lane.
- **1DM evidence:** FEATURE_MAP §2 step 9 (`isPlatformHtmlSubDocumentRequest`); internals undecoded (§28.2).
- **What is present:** `isSubdocumentRequest` (`RequestPipeline.kt:387`) — non-main-frame, not XHR-consumed, Accept contains `text/html` OR extension maps to `DOCUMENT` → subdocument, with the "best-effort approximation" comment unchanged since the audit.
- **What is missing:** the fix itself. No fix-lane item list (F-BROWSER-SETTINGS A1–A5/A7/A8/A10/A11/A14/B2–B5/C3/C4/Gap 12; F-SCRIPTS A6/A12/A13/D1–D4/B2/Gaps 4–7) includes A9, and no proof file mentions it. A fetch of an HTML document that the document-start script did not mark XHR-consumed (worker fetch, fetch before script install, prefetch-style HTML fetch) is classified as a subdocument: a blocked one is answered with `noopframe` instead of the CORS empty `text/plain`, and a non-blocked one is recorded/typed as DOCUMENT for the engine decide and the sniffer.
- **Fix shape:** the audit's own framing — distinguish platform subdocument loads from fetch/XHR HTML responses (e.g. consult the XHR/fetch marking more broadly, or the request's destination/type where the platform exposes it). Small, but it needs a design decision first (the 1DM internals are undecoded, so the "correct" test is behavioural, not a dex read).

### R-3 — Relay activation surface missing: bit 4 is never set (P2)

- **Class:** (a) — transport built, activation never built.
- **1DM evidence:** FEATURE_MAP §3.1 — mode from `JSInterface.getAjaxOverrideMode(topDocUrl)`: bit 1 = capture/log, bit 4 = relay.
- **What is present and verified:** the full transport — native `WebResourceRelay` (`shouldRelay`/`register`/`serve`, consume-once FIFO, 30 s TTL, caps), JS transport (`window.__ndmWebResourceRelay`, detach/restore/send/abort/fetch, 8-field XHR state save/restore), pipeline step-18 producer (`relay = { request -> webResourceRelay.serve(request) }`, `WebPageClient.kt:357`), bridge methods (`relayShouldRelay`/`relayRegister`/`relayAbort`).
- **What is missing:** any production path that sets bit 4. `DomainSettings.getAjaxOverrideMode(domain)` returns constant `1` (`DomainSettings.kt:89`); the JS creates the relay object only when bit 4 is set (`DocumentStartScripts.kt:436-447`). No per-site setting, no UI, no host pref sets it (relay proof caveat, confirmed in code). The relay path is therefore inert by default in production — it runs in tests only.
- **Fix shape:** a per-site AJAX-mode provider (the §21 full model, Batch J) or an explicit product decision that relay stays test-only. Until either exists, the §2 step-18 and §3 relay rows cannot be called done.

### R-4 — A7 / step-18 pref splits are interface-only; production still collapses both pairs (P2)

- **Class:** (a) — split built at the seam, host wiring never landed.
- **1DM evidence:** FEATURE_MAP §1 steps 2/12/18 (dex-confirmed by F-BROWSER-SETTINGS: step 2 reads `system_autofill_enabled` field@b15c default true; step 12 reads `password` field@b189 default true; step 18 reads `wideViewPort` field@b154 and `overViewMode` field@b15a, both default true).
- **What is present:** `FulgurisCorePreferences.autofillEnabled` (default `= savePasswordsEnabled`) and `wideViewportEnabled` (default `= overviewModeEnabled`); the applier reads them at steps 2/18; split + delegation tests exist per proof.
- **What is missing:** any host override. Grep over `app/src`, `fulguris-core/src`, `feature-browser/src` finds no implementation of either property outside the interface defaults — no DataStore key, no Settings UI, no host pref. In production, step 2 still follows save-passwords and wide-viewport still follows overview-mode. Behaviour matches 1DM's defaults (both pairs default true), so this is a configurability gap, not a behaviour gap — hence P2. Fix shape: host prefs + Settings rows (Batch J §22 territory) or an explicit decision that NeoDM keeps the collapsed prefs (in which case the rows should say so, not "done").

### R-5 — A14 reload nuance: global JS pref wins on reload in 1DM, unimplemented (P2)

- **Class:** (c) — logic in FEATURE_MAP with no owning checklist row for the fix.
- **1DM evidence:** FEATURE_MAP §1 step 13; dex-confirmed by F-BROWSER-SETTINGS and F-SCRIPTS (smali): per-site JS is tri-state (1 = on, 0 = off, other = global `cb_javascript`, default TRUE); 1DM calls the resolver with `!reload`, so on a reload the GLOBAL pref wins over the per-site row.
- **What is present:** per-site JS with default true (matches 1DM's default); the nuance is recorded in the row text.
- **What is missing:** the reload branch itself — NeoDM has no global JS pref, so there is nothing to prefer on reload. Observable only for a site with an explicit per-site JS-off row that the user reloads (1DM enables JS; NeoDM keeps it off). Fix shape: add a global JS pref (Batch J §22 has no such row — one would need to be added) and pass `!reload` into the resolver. P2 (narrow trigger, and the per-site-off case is itself an edge).

### R-6 — B6: `reinitWebViewOnCrash` user-script-API half missing (P2, owner Batch K2)

- **Class:** (a) — audit finding, deferred by design to K2.
- **1DM evidence:** FEATURE_MAP §1 crash recovery — re-init runs `initWebView` with the same clients + JSInterface + user-script API + URL, then `showTabIfCurrent(mId)`.
- **What is present:** `WebPageTab.reinitWebViewOnCrash` (`WebPageTab.kt:991`) re-runs settings + reload on the live WebView; clients, JSInterface and document-start scripts persist on the WebView object (installed at `createWebView`, `WebPageTab.kt:748-832`; renderer crash does not remove them), so that half is covered.
- **What is missing:** the user-script API itself — `UserScriptAPI` does not exist anywhere in the tree (§18 row "not started", Batch K2). Nothing to re-install until K2 builds it. This is not a §1 code fix; it is a K2 dependency. Listed here because the §1 crash-recovery row is ticked done while a named component of it is absent.

### R-7 — Applier Sec-CH-UA platform quirk: iOS UA reads as macOS (P2)

- **Class:** (a) — adjacent defect found during verification, never fixed.
- **Evidence:** `WebViewSettingsApplier.getClientHintPlatformValue` checks `"Mac OS X"` before iPhone/iPad/iPod tokens, so an iOS UA gets platform `"macOS"` in the `sec-ch-ua-platform` hint. The F-BROWSER-SETTINGS proof flagged it ("fixing it needs its own applier test change — flag for the next applier touch"); the new metadata builder (`buildUserAgentMetadataFromUa`) already checks iOS first, so the two derivations disagree. Reachable only with a custom iOS UA (NeoDM is Android-only) — hence P2. Fix shape: reorder the checks in `getClientHintPlatformValue` (iOS tokens first) + one applier test. One line + one test.

### R-8 — Per-site script-mode providers are unowned: no §21 row, no Batch J row (P2, plan gap)

- **Class:** (c) — logic in FEATURE_MAP with NO checklist row at all.
- **1DM evidence:** FEATURE_MAP §3 blueprint — "The per-site modes come from `WebsiteSettingsInfo` (§21) via the Settings UI." The six providers are `getAjaxOverrideMode`, `getPopupOverrideMode`, `getTextSelectionMode`, `getViewportMode`, `isWebSocketOverrideEnabled`, `isResourceTypeHintsEnabled`.
- **What is present:** constants in `DomainSettings.kt` (ajax = 1, popup = 1, textSelection = 0, viewport = 0, websocket = false, hints = true) and the scripts that consume them. The §21 getter inventory (checked exhaustively — 77 getters across the grouped rows) contains NONE of the six names.
- **Consequence:** there is no per-site control surface for any document-start mode, and no batch owns building one. The sharpest instance is R-3 (relay bit 4 unreachable); the others are dormant-by-default scripts (text selection, viewport, websocket) that a per-site setting could enable but nothing can. Fix shape: add the six getters to the §21 full-model rows (Batch J) or record an explicit decision that NeoDM keeps global constants.

## Adjudications

### B4 — is the seam sufficient for "done"? No.

The seam (`staticUrlResponse`, `RequestPipeline.kt:84`) is real and
tested (a test passes a stub response through it), but a seam with
no producer changes no behaviour: in production the param is always
its `{ null }` default. The engine's `$redirect` mechanism does not
substitute — it fires only on list rules, and the seeded lists carry
zero `$redirect=` rules. The missing code is small (a
filename→`ScriptletCatalog.redirectResource` map + one wiring lambda
in `WebPageClient.kt`'s pipeline construction + tests), and the
catalog already holds the resources. Verdict: **remaining gap R-1
(P2)**. The §2 step-3 row must stay open until the producer lands.

### A4 — multi-window `!modifiesHeaders` guard: acceptable recorded divergence.

Verified in code (`WebViewSettingsApplier.kt` step 17:
`prefs.popupsEnabled && !target.modifiesHeaders`) and recorded in
the checklist row + applier KDoc with the load-bearing reason: on
WebViews without the custom-header/multi-profile features the
headers ride the `loadUrl` map, and that path broke page history
(#414/#743). Dex confirms 1DM sets the pref directly with no guard,
so this is a genuine divergence — but a justified one: on modern
WebViews `requestHeaders` is cleared and the pref rules, exactly as
in 1DM. The divergence is evidenced, bounded, and documented.
**Not a gap.** (If the `loadUrl`-map path is ever removed, the
guard should go with it — one line to revisit then.)

### A10 / A1 "untested by design": is the code actually correct? Yes, on inspection.

- **A10** (`WebPageClient.kt:201,770-778`): `zoomScale` initialises
  to `1.0f`; `changeInPercent = abs(100 - 100 / zoomScale *
  newScale)` now computes the true percentage change on the first
  scale change (previously `100 / 0.0f` = infinity, always firing).
  The 2.5% threshold and 100 ms delayed reflow are as specified.
  Read correct; no defect is hiding behind the missing test.
- **A1** (`WebPageTab.kt:1698`, `WebPageClient.kt:966+`): `loadUrl`
  applies per-site settings before `webView.loadUrl` (special URLs
  excluded — they never reach the WebView); `finishOverrideUrlLoading`
  applies them for main-frame link clicks before the navigation
  proceeds, with `onPageStarted` remaining as the safety net for
  cache/history loads. The ordering matches 1DM's
  (`shouldOverrideUrlLoading` + `loadUrl` before the first request).
  Read correct.
- **Residual (test coverage only, not a behaviour gap):** no
  `WebPageTab`/`WebPageClient` harness exists, so neither fix has a
  unit test — both proofs admit this. A tab-level ordering test
  needs the same harness as A10. Flagged for the parent; not counted
  as an open behaviour row.

### Hints P1 (#15) — "Sec-CH-UA hints never sent under default prefs": 1DM's own behaviour, not a gap.

The F-BROWSER-SETTINGS dex read is accepted: 1DM's
`syncChromeClientHintHeaders` gates on XRW presence exactly as
NeoDM does, and 1DM's `applyGlobal` removes the XRW entry by
default (removal off + no configured identity) → hints gated off.
NeoDM's code matches that shape exactly
(`syncChromeClientHintHeaders` gates on XRW presence;
`applyForNavigation` with removal off + null identity leaves XRW
absent). 1DM also never sends the hints by default; they flow only
when removal is on (XRW="" present) or an identity is configured.
**Closed — no code change.** The audit's P1 #15 is withdrawn on
this evidence.

### Plan.md 1-row table-sum drift (541 vs 542): located — it is four stale counts, not one

Recounted every data row in `1dm-parity.md` by hand (pipe-line
counts per section, header + separator excluded) and recomputed
both plan tables. The true total is **543**, not 542, and both
tables are wrong in opposite directions:

- **Checklist header counts:** §4 says 34, actually **35** (the
  F-HANDOFF Gap 16 row, "Pending SW Prepared: take-for-URL", landed
  in §4's table at row 34 — but the header bump was applied to §9
  instead). §9 says 41, actually **40** (no Gap 16 row ever landed
  in §9's table; its 40 rows were counted above, lines 316–358).
  §14 says 10, actually **11** (the F-APP-CHROME revocability row,
  "Per-site `ignoreSSLErrors` is revocable from the site-info
  sheet", was added to the table but never counted in any total
  bump). Header sum corrected: 542 − 1 (§9) + 1 (§4) + 1 (§14) =
  **543**.
- **Plan batch-map table (sums to 541):** four stale batch counts:
  **E 34 → 35** (§4 is 35 rows), **G1 57 → 56** (§9 40 + §10 6 +
  UX-G1 10), **H 52 → 53** (§12 14 + §13 11 + §14 11 + §15 12 +
  UX-H 5), **G2 33 → 34** (§11 13 + §26 18 + UX-G2 3 — this is the
  one the existing note suspected; the §26 D1 audit row was never
  reflected in G2). Corrected sum: 541 − 1 + 1 + 1 + 1 = **543**.
  All other batch counts check out against the header arithmetic
  (A 39, B 23, C 68, D 31, F 46, I 21, J 30, K1 11, K2 10, K3 18,
  K4 7, L 27, M 8, §0 9, §27 9, §28 8).
- **Consequences:** the plan.md sources line ("542 rows — 489 +
  49 + 4 audit-added rows") should read **543 rows — 489 + 49 + 5
  audit-added rows** (§26 D1, §14 D2, §14 D3, §14 revocability, §4
  Gap 16 — note Gap 16 is a §4 row, not a §9 row as the audit doc
  recorded it); the coverage-audit table carries the same three
  section errors (§4 34→35, §9 41→40, §14 10→11, total 542→543);
  the coordinator's note ("one batch count is stale by 1") understates
  it — four batch counts are stale by 1 each, and the checklist
  header has three compensating errors. Both tables reconcile at
  543 after these corrections. (Section counts verified spot-wise:
  §1 38, §2 23, §3 29, §5 25, §6 14, §7 57, §8 10, §10 6, §11 13,
  §12 14, §13 11, §15 12, §16 21, §17 9, §18 9, §19 13, §20 7,
  §21 15, §22 11, §23 8, §24 12, §25 7, §26 18, §29 49 — all match
  the header; §0 9, §27 9, §28 8 are tracking counts, not data-row
  counts of their tables.)

### Class (c) — FEATURE_MAP §1–§3 logic with NO checklist row

1. **Per-site script-mode providers (R-8, P2, plan gap)** — the six
   mode getters (§3 blueprint: "The per-site modes come from
   `WebsiteSettingsInfo` (§21) via the Settings UI") appear in no
   §21 row and no batch. See R-8.
2. **`EWebView` `ScaleGestureDetector.OnScaleGestureListener` (§1
   class list)** — mentioned only as an interface the 1DM view
   implements; FEATURE_MAP specifies no behaviour for it (no
   method, no constant, no effect) and NeoDM's WebView already
   provides pinch zoom via the `supportZoom`/`builtInZoomControls`
   settings. **Not a gap** — nothing specified to build. Recorded
   here so the absence is evidenced, not silent.
3. **A14 reload nuance's global JS pref (R-5, P2)** — the fix for
   the nuance needs a global JS pref; §22 has no such row. See R-5.
4. **Step-12 waiter object (`es3`)** — not class (c): it is covered
   by the step-11/12 rows and resolved with evidence (the awaited
   hint is the same value; the waiter is internal to the engine's
   decide and IS passed to the adapter by the host). Not a gap.

## Cross-span observations (not §1–§3 gaps, flagged for the parent)

- **§21 "Subdomain inheritance" row reads done while its gate is
  missing.** The row (`1dm-parity.md:554`) was flipped to done by
  the host one-liner lane with the note "Batch J still owns the
  `isUseForSubDomain()` gate". Verified: the walk-up IS live in both
  paths (`BrowserPrefsStore.get` + host `siteSettings()` via
  `SiteSettingsResolver.resolve`), but `isUseForSubDomain` exists
  nowhere in code except a KDoc line (`SiteSettingsResolver.kt:12`
  — "Batch J adds the gate"). A parent record therefore applies to
  subdomains unconditionally, where 1DM applies it only when the
  record opts in. The B3 walk-up in my span is done; the gate is
  Batch J work. The row should arguably read partial, not done —
  parent/coordinator call.
- **Stale KDocs contradicting landed code (doc nits, no behaviour
  impact):** `DocumentStartScripts.kt` hints KDoc and
  `DomainSettings.isResourceTypeHintsEnabled` KDoc still say the
  hints script "stays dormant until Batch K2" — the generation is
  live since F-SCRIPTS (`DocumentGeneration`, first document = 0).
  `SiteSettingsResolver.kt` KDoc still says "the live lookup path
  still uses exact-host matching" — the host one-liner changed
  that. Worth a one-line cleanup each on the next touch of those
  files.

## What this re-audit did NOT do

- No builds or tests were run (read-only brief). Test counts cited
  from the fix proofs (e.g. F-SCRIPTS Node 11/11,
  `:fulguris-core` 147/0; F-BROWSER-SETTINGS 156/0) are reported,
  not re-verified; verification here is by reading the production
  code the tests cover.
- No phone/device verification — the owner's phone verdict remains
  the final gate for all of this, per standing rule.
- Out of span (§4–§29) rows were not re-audited; the §4/§9/§14 row
  counts above were verified only as far as needed to locate the
  plan drift, and the §21 gate observation is a cross-span flag,
  not a re-audit of §21.

## Files

- This proof:
  `~/workspace/project-neo/specs/025-1dm-logic-parity/proof-reaudit-browser-core.md`
