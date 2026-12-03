# FINAL re-audit — NeoDM Spec 025, browser core (§1–§3), 2026-12-03

Read-only FINAL re-audit lane (no edits, no builds, no tests, no push,
no CI, no SSH/VPS). Clean-room: 1DM research notes read for analysis
only; no 1DM code/strings/assets copied anywhere in this report beyond
short quoted identifiers needed as evidence.

**Scope:** FEATURE_MAP §1–§3
(`~/workspace/research_notes/1dm/FEATURE_MAP.md`) vs checklist §1–§3
(`specs/025-1dm-logic-parity/1dm-parity.md`) vs the actual tree
(main head `5dcac84d` per the task brief, version 1.0.0-beta.6 build 8).
Method: read every §1–§3 row, re-verified the first audit's 8 open
items (R-1–R-8 in `proof-reaudit-browser-core.md`) directly in
production code, spot-checked the 82 previously-verified-done rows
for regressions from later lanes (named checks below — the first
audit's per-row evidence stands where no later lane touched the
code), and hunted class-(c) misses (FEATURE_MAP §1–§3 logic with no
checklist row). Row text was never trusted; every verdict below
names the file:line that proves it.

## Verdict headline

**ZERO GAPS is NOT proven for §1–§3. 86 of 90 rows verified done
(including 3 n/a, 1 correctly-not-built, 1 recorded divergence);
4 rows still open, covering 3 distinct remaining row-gaps (R-4, R-5,
R-6), plus 1 remaining plan gap (R-8, now partial: 1 of 6 modes
closed). 4 remaining items in total. No P0, no P1 remains in this
span.** The first audit's §1–§3 P1s are all closed, and of its 8
open items, 4 are now closed in code (R-1 B4 surrogate factory,
R-2 A9 subdocument heuristic, R-3 relay activation, R-7 iOS
platform quirk). What is left is P2: two interface-only pref
splits (R-4), one unimplemented reload nuance (R-5), one K2-owned
half (R-6), and five unowned per-site script modes (R-8).

## Counts

| Section | Rows (direct count) | Verified done | Still open |
|---|---|---|---|
| §1 WebView engine settings | 38 | 34 | 4 |
| §2 Request pipeline | 23 | 23 | 0 |
| §3 Document-start scripts | 29 | 29 (28 done + 1 correctly not-built) | 0 |
| **Total §1–§3** | **90** | **86** | **4** |

Row counts re-verified by direct count in this pass: §1 = 38,
§2 = 23, §3 = 29 data rows (§3 lines 120–148 inclusive). The
checklist header's 550-row total is consistent with these section
counts; no miscount found, so counts are not re-litigated further.

Still-open rows by gap: R-4 §1 step 2 + §1 step 18 (one gap, two
rows); R-5 §1 step 13; R-6 §1 crash recovery. R-8 (per-site script
modes) has no owning row; its ajax mode is now closed, the other
five modes remain open.

## First audit's 8 open items — explicit close/open verdicts

| Item | Verdict | Evidence |
|---|---|---|
| R-1 B4 surrogate factory | **CLOSED in code** | `SurrogateResponses.kt` exists (30-filename map); wired as the pipeline's producer at `WebPageClient.kt:340` (`staticUrlResponse = { url -> SurrogateResponses.responseFor(url) }`); pipeline consults it at steps 3/5 (`RequestPipeline.kt:191,202`). The seam now has a producer. |
| R-2 A9 subdocument heuristic | **CLOSED in code** | `RequestPipeline.kt:424` `isSubdocumentRequest` now decides by platform destination first: `Sec-Fetch-Dest: iframe`/`frame`/`nested-document` → subdocument, any other present destination (`empty`, `document`, …) → not, `Sec-Fetch-Mode: navigate` when the destination is absent, Accept/extension only as the legacy fallback. Constants `HEADER_SEC_FETCH_DEST` / `HEADER_SEC_FETCH_MODE` at `:563+`. |
| R-3 relay activation | **CLOSED in code** | Host override landed at `FulgurisBrowserHost.kt:931-932`: `override fun getAjaxOverrideMode(domain: String): Int = siteSettings(domain).ajaxOverrideMode`. Backing field `SiteSettings.ajaxOverrideMode: Int = 1` (`BrowserChrome.kt:107`), round-tripped in `BrowserPrefsStore` (`:128`, `:177`). Transport verified still wired: `WebPageClient.kt:258` (`webResourceRelay`), `:285` (bridge binding), `:367` (pipeline step-18 `relay = { request -> webResourceRelay.serve(request) }`); JS creates `window.__ndmWebResourceRelay` only when bit 4 is set (`DocumentStartScripts.kt:445-447`). Remaining: no per-site UI sets the field yet (Batch J, Beta.7) — settable only via the store API; that is the recorded Batch J scope, not a gap in this span. |
| R-4 A7 / step-18 pref splits | **STILL OPEN** | See §Remaining gaps. |
| R-5 A14 reload nuance | **STILL OPEN** | See §Remaining gaps. |
| R-6 B6 user-script-API half | **STILL OPEN** | See §Remaining gaps. |
| R-7 iOS platform quirk | **CLOSED in code** | `WebViewSettingsApplier.kt:458-459`: the iPhone/iPad/iPod check now comes BEFORE the Macintosh/Mac OS X check in `getClientHintPlatformValue`, with a comment citing the fix; agrees with `platformValueFromUa` (`UserAgent.kt`), which already checks iOS first. |
| R-8 per-site script-mode providers | **PARTIALLY CLOSED** | ajax mode closed (stored field + host override + regression test, see R-3). Popup mode was already closed (stored `SiteSettings.popupHandling`, host override at `FulgurisBrowserHost.kt:921-922`). The other five modes remain open — see §Remaining gaps. |

## Per-row verdict table

Status key: **done** = verified in code; **OPEN** = still-open gap
(see §Remaining gaps); **n/a** = verified not-applicable;
**not-built** = correctly not built per a recorded decision;
**divergence** = verified done with a recorded, evidenced
divergence from 1DM.

### §1 WebView engine settings (38 rows) — 34 done, 4 open

| Row | Verdict | Evidence |
|---|---|---|
| `WebViewSettingsApplier` — `applyBaseSettings` + `applyPreferences` (20 steps) | done | Both entry points present in `WebViewSettingsApplier.kt`, steps numbered in comments; steps 2/18 read the (still interface-only) split prefs — see R-4 |
| API < 17 `setEnableSmoothTransition(true)` | n/a | No such branch; minSdk 29 |
| API > 16 `setMediaPlaybackRequiresUserGesture(true)` | done | `WebViewSettingsApplier.kt:121` — literal `true` |
| `setMixedContentMode(1)` NEVER_ALLOW, always | done | `WebViewSettingsApplier.kt:124` — `MIXED_CONTENT_NEVER_ALLOW` |
| Normal tab: domStorage true, cacheMode −1, databaseEnabled true | done | `applyBaseSettings` else-branch (first-audit evidence stands; no later lane touched it) |
| Incognito: domStorage = !pref, databaseEnabled false, cacheMode 2 | done | `domStorage = !blockImagesGlobal` = loadImages; dex-confirmed A8 |
| supportZoom/builtInZoomControls true, displayZoomControls false | done | `applyBaseSettings` (unchanged since first audit) |
| allowContentAccess true, allowFileAccess true | done | `applyBaseSettings` (unchanged) |
| API ≥ 16 file-URL access false/false | done | `applyBaseSettings` (unchanged) |
| Database path `setDatabasePath` API < 19 | n/a | No such call; minSdk 29 |
| Step 1: `i.x73` setup call (effective URL) | done | `effectiveUrl` anchors all steps; internals undecoded (§28.2) — recorded best-effort |
| Step 2: `setSystemAutofillEnabled(pref)` | **OPEN (R-4)** | Applier reads `prefs.autofillEnabled`, but it exists only as the interface default `get() = savePasswordsEnabled` (`FulgurisCorePreferences.kt:86`); grep over `app/src`, `fulguris-core/src`, `feature-browser/src`, `core-data/src` finds zero overrides; host `NeoFulgurisPrefs` (`FulgurisBrowserHost.kt:771+`) overrides `savePasswordsEnabled = true` but NOT `autofillEnabled` |
| Step 3: DNT header | done | `WebViewSettingsApplier.kt:353` — DNT `1` iff `prefs.doNotTrackEnabled` |
| Step 4: Save-Data header | done | `HEADER_SAVEDATA` (`:367`); value `1` per KDoc (`:101`) |
| Step 5: `RequestedWithHeaderPolicy` + synchronise | done | `WebViewSettingsApplier.kt:356` — `applyForNavigation` per navigation (C3) |
| Step 6: `setDefaultTextEncodingName(pref or "UTF-8")` | done | `WebViewSettingsApplier.kt:192` — `prefs.textEncoding.ifBlank { "UTF-8" }` |
| Step 7: `setColorMode(pref)` | done | `WebViewSettingsApplier.kt:196` — `applyColorMode()` |
| Step 8: `setGeolocationEnabled(true)` always | done | `WebViewSettingsApplier.kt:201` — literal `true` |
| Step 9: plugin state API < 19 | n/a | No such branch; minSdk 29 |
| Step 10: reload → `setUserAgent` | done | `applyPreferences` reload branch (first-audit evidence stands) |
| Step 11: `syncChromeClientHintHeaders` Sec-CH-UA | done | `WebViewSettingsApplier.kt:221` call present; R-7 fix verified above — the platform derivation now agrees with `platformValueFromUa` |
| Step 12: `setSaveFormData(pref && !incognito)` | done | `WebViewSettingsApplier.kt:227` — `prefs.savePasswordsEnabled && !isIncognito` |
| Step 13: JavaScript — blank/start TRUE, else per-site | **OPEN (R-5)** | Per-site default true matches dex-corrected A14; the reload nuance (global pref wins over per-site on reload) is NOT implemented — applier comment at `:232-240` says so explicitly ("Nuance, NOT implemented: … NeoDM has no global JS pref") |
| Step 14: layout NARROW_COLUMNS → TEXT_AUTOSIZING (try/catch) | done | `WebViewSettingsApplier.kt:248-258` — present with try/catch + `FulgurisLog.e` |
| Step 15: images per-site / reload-global / current-URL | done | `WebPageTab.kt:1401` — `reload()` passes `url = null, reload = true`; A2 verified |
| Step 16: `setJavaScriptCanOpenWindowsAutomatically(true)` | done | `WebViewSettingsApplier.kt:273` — literal `true` |
| Step 17: `setSupportMultipleWindows(pref)` | done (divergence) | `WebViewSettingsApplier.kt:285` — `prefs.popupsEnabled && !target.modifiesHeaders`; recorded divergence, adjudicated acceptable in the first audit (history #414/#743); unchanged |
| Step 18: `setUseWideViewPort(pref)`, `setLoadWithOverviewMode(pref)` | **OPEN (R-4)** | Applier reads `prefs.wideViewportEnabled` (`:296`), but it exists only as the interface default `get() = overviewModeEnabled` (`FulgurisCorePreferences.kt:107`); zero overrides anywhere (same grep as step 2); host overrides `overviewModeEnabled = true` only. Production still drives both from one pref |
| Step 19: text zoom per-site ≥ −1 else global | done | `domainSettings.textZoom(domain)` with fallback inside; host override at `FulgurisBrowserHost.kt:934-935` |
| Step 20: third-party cookies ON unless block pref | done | `WebViewSettingsApplier.kt:308` — `setAcceptThirdPartyCookies(...)`; debug snapshot reads it (`FulgurisBrowserHost.kt:3748`) |
| UA: `setUserAgentString` + `applyUserAgentMetadata` | done | `buildUserAgentMetadataFromUa` (`UserAgent.kt:61`) used at both call sites (`WebPageTab.kt:1178, 2069`) |
| UA: desktop detection (mode OR per-site == 2) | done | `resolveDesktopForUrl` (unchanged since first audit) |
| UA: `isDesktopUserAgentString` / `isWow64UserAgent` | done | Present, exact token checks (unchanged) |
| UA: per-site switching on navigation | done | Re-verified: `WebPageTab.kt:1698` (`loadUrl` applies before `webView.loadUrl` when `applySettings`), `WebPageClient.kt:750` and `:1096` (`applyPerSiteSettingsForNavigation` on the link-click / pipeline paths) |
| UA: back/forward re-apply | done | `WebPageTab.kt:1525,1540` → `applySettingsForHistoryIndex` (`:1554-1558` calls `applyPerSiteSettingsForNavigation(targetUrl)`) |
| Crash recovery: `reinitWebViewOnCrash` | **OPEN (R-6)** | `WebPageTab.kt:991-997` re-runs settings + reload on the live WebView; clients/JSInterface/document-start scripts persist on the WebView — that half is covered. The user-script-API half is missing because `UserScriptAPI` does not exist anywhere in the tree (only a KDoc mention in `DocumentGeneration.kt:26` — Batch K2, §18 "not started") |
| Applier runs on every tab creation + reload/navigation | done | `applyBaseSettings` at tab init/reinit; `applyPerSiteSettingsForNavigation` from `loadUrl` (`WebPageTab.kt:1698`), `shouldOverrideUrlLoading` (`WebPageClient.kt:750`), `onPageStarted` safety net, history navigation (`:1558`) |
| Debug-logs settings snapshot in export header | done | `FulgurisBrowserHost.kt:3733-3748` — snapshot builder names mixed-content mode and the third-party-cookie flag (plus gesture flag and UA string per first audit) |

### §2 Request pipeline (23 rows) — 23 done, 0 open

| Row | Verdict | Evidence |
|---|---|---|
| `RequestPipeline` — 18 steps, named/testable, single choke point | done | `RequestPipeline.kt` — `interceptUnsafe` runs steps 1–18 in order (step comments verified `:2-154` in this pass); fail-open wrapper `intercept` (crash fix) |
| Step 1: SW `interceptProbe` first | done | Step-1 comment + call at the top of `interceptUnsafe` |
| Step 2: `processPageStartCallback()` | done | One-shot `AtomicReference` (`RequestPipeline.kt:140`, `set` at `:156`, `getAndSet(null)?.invoke()` at `:346`); resolved by design (C4 — only 1DM producer is the mail/intent translation branch, which does not exist in NeoDM); no production wiring, hook kept |
| Step 3: static `i.m70` URL check | done | **R-1 CLOSED** — producer wired (`WebPageClient.kt:340`); consulted at `RequestPipeline.kt:191` (step 3) and `:202` (step 5) |
| Step 4: blank page URL → null | done | `if (effectivePageUrl.isBlank()) return null` (first-audit evidence stands) |
| Step 5: `processLocalhost` + `i.m70` again | done | `localhostProcessor.process` + second `staticUrlResponse` call (`RequestPipeline.kt:202`) |
| Step 6: main-frame clear/block/`httpsEverywhere` | done | `clear(snapshot = true)`, `blockWebsiteForPage` → block page (`RequestPipeline.kt:209`, producer at `WebPageClient.kt:323`), `httpsEverywhereForPage` wired (`WebPageClient.kt:357`) |
| Step 7: `isXHRConsumeAndGet` marker | done | `xhrConsumed.consumeAndGet(processedUrl, request.method)` (`RequestPipeline.kt:224`) |
| Step 8: `mAdBlock.isBlockAd(pageUrl)` | done | `networkAdBlock.isBlockAd(effectivePageUrl)` (`RequestPipeline.kt:227`) |
| Step 9: `isPlatformHtmlSubDocumentRequest` | done | **R-2 CLOSED** — destination-based classification (`RequestPipeline.kt:424+`); see R-2 verdict above |
| Step 10: user-script API document generation | done | `WebPageClient.kt:261` owns per-tab `DocumentGeneration` (first document = 0); passed as `userScriptDocumentGeneration` (`:344`); bumped once per navigation via `noteNewDocument` (`:303-306`, called at `:406` and `:724`) |
| Step 11: `getResourceTypeHint` + async waiter | done | `awaitReportedHint` wired (`WebPageClient.kt:351-352`, `ReportedResourceHints.awaitHint`, 200 ms / 20 ms); reported hints consulted FIRST via `reportedHintFor` (`:345`) and apply even with ad-block off. The literal waiter-generation threading was correctly NOT done (engine compile generation ≠ document generation) |
| Step 12: `AdBlock.getNetworkResponse(...)` | done | Decide call present with the awaited hint; `hintWaiter` passed to the adapter by the host |
| Step 13: `getUrlSkipTarget` loadurl/skip | done | Host lambda live: `skipTargetWithPage = { tabId, url, pageUrl, blocked -> adBlock.getUrlSkipTarget(tabId, url, pageUrl, blocked) }` (`FulgurisBrowserHost.kt:336`); 3-arg kept as fallback |
| Step 14: resource record + blocked handling | done | `resourceList.addResource` (`RequestPipeline.kt:291`), own response → return, main-frame → block page, else `notifyAndReturnBlockingResponse` (`:317`, `:511`) |
| Step 15: `cacheCosmeticFiltersInfo(pageUrl)` | done | Called on new main-frame navigation when ad-block on (`RequestPipeline.kt:326`) |
| Step 16: referer recording | done | `requestContext.recordReferer(...)` (`RequestPipeline.kt:331`) |
| Step 17: GET header cache | done | `requestContext.cacheHeaders(...)` (`RequestPipeline.kt:335`); F-HANDOFF reuse (credential-store alias + `additionalHeadersJson`) stands per the checklist note |
| Step 18: `shouldRelayWebResource(...)` | done | **R-3 CLOSED** — real producer: `relay = { request -> webResourceRelay.serve(request) }` (`WebPageClient.kt:367`); relay object creatable in production once a site's stored mode carries bit 4 (host override at `FulgurisBrowserHost.kt:931`) |
| `shouldOverrideUrlLoading` → autofill navigation hook | done | `WebPageClient.kt:1102` — `mainFrameNavigationHook.onMainFrameNavigation(url, isServerRedirect)`; hook field at `:385` |
| `onLoadResource` / `onPageStarted` / `onPageFinished` | done | All three overrides present in `WebPageClient.kt` (unchanged) |
| `onScaleChanged` 2.5% / 100 ms text reflow | done | `zoomScale = 1.0f` (`WebPageClient.kt:202`); `changeInPercent = abs(100 - 100 / zoomScale * newScale)` (`:862`); 100 ms delayed reflow present |
| Ordering rule (hard): SW probe step 1, engine call before resource recording | done | Order in `interceptUnsafe` is 1 → 12 → 14 as specified (verified from the step comments in this pass) |

### §3 Document-start scripts (29 rows) — 29 done, 0 open

| Row | Verdict | Evidence |
|---|---|---|
| `DocumentStartScripts` engine — 128 cached combinations, bitmask, `AtomicReferenceArray` | done | `combinedCache = AtomicReferenceArray<String?>(128)` (`DocumentStartScripts.kt:1322`); `getCombined(mask)` with the 7-bit order; `DocumentStartScriptsTest` loops masks 0..127 (first-audit evidence stands; no later lane touched the engine) |
| 3.1 guard: `__idmAjaxOverrideInstalled`, requires XHR, mode bits 1/4, `getTopDocumentUrl` | done | `AJAX_SCRIPT` guard present; install skipped unless bit 1 or 4 set (`DocumentStartScripts.kt:311`: `if ((mode & 1) === 0 && (mode & 4) === 0) return;`) |
| 3.1 XHR wrap: `open`/`send`/`abort`/`setRequestHeader`/`overrideMimeType`, `logXHR`, load/loadend → `handleM3u8Url` | done | Prototype-level patch, `overrideMimeType` wrapped + content-type fallback, per-send epoch (F-SCRIPTS A6/A12/A13/D1–D3; Node smoke 11/11 re-run green after the relay edit per `proof-gap-relay.md`) |
| 3.1 forbidden-header list | done | `FORBIDDEN` list + `FORBIDDEN_PREFIXES` in `AJAX_SCRIPT` — covers the spec list verbatim (unchanged) |
| 3.1 blocked XHR → blob `about:blank` neuter | done | Same (D1 — neuters only the platform `open` URL; reports keep the original URL) |
| 3.1 DDOS exemption (`isDDOSCheckQueryParam`, `checkIDMDDOSEarly`, `_cf_chl_opt`) | done | Present in `AJAX_SCRIPT` (unchanged since first audit) |
| 3.1 relay: `__idmWebResourceRelay`, state save/restore, 8 fields | done | **R-3 CLOSED** — transport (`WebResourceRelay` + JS `window.__ndmWebResourceRelay`, detach/restore/send/abort/fetch, `takeNdmXhrRequestState`/`restoreNdmXhrRequestState`) AND activation (host override returns the stored per-site mode; JS gate at `DocumentStartScripts.kt:445-447`) |
| 3.1 fetch wrap: Promise, observed `text()`/`json()`/`arrayBuffer()`/`clone()`, metadata setTimeout 0, `bodySent`, 2,097,152-byte cap, `TypeError("Failed to fetch")` | done | Byte-accurate cap present (`DocumentStartScripts.kt:313`: `MAX_BODY = 2097152`); F-SCRIPTS A12/D3 verified (Node 11/11 re-run after relay edit) |
| 3.2 blob registry: 5 entries / 50 MB, LRU touch, evict ownerless | done | `BLOB_REGISTRY_MAX_ENTRIES = 5` (`DocumentStartScripts.kt:102`); 50 MB cap + delete-before-set LRU touch (D4) |
| 3.2 blob API: `put`/`get`/`getMetadata`/`remove`/`retain`/`release`, fragment stripped | done | Present in registry script (unchanged) |
| 3.2 wraps `createObjectURL`/`revokeObjectURL` | done | Wraps present in registry script (unchanged) |
| 3.2 `captureBlobMetadata` → `{fileName, extension, mimeType, size, isFile}` | done | Present (`DocumentStartScripts.kt:182` — exact shape) |
| 3.3 DDOS evidence: `_cf_chl_opt`, `#challenge-error-text`, `#challenge-form` `/cdn-cgi/l/chk_`, `decodedBodySize > 307200` → not challenge, selector set, `noscript` rule | done | 307,200 constant present (`DocumentStartScripts.kt:1217`: `if (bodySize > 307200) return;`); evidence selectors present (first-audit evidence stands) |
| 3.3 `checkDDOSPage(url, title, hasEvidence, outerHTML)` on DOMContentLoaded or immediately | done | Present in DDOS script (unchanged) |
| 3.4 POPUP: mode ≤ 0 → no install; wraps `window.open`; `prepareWindowOpen` → token → finally `clearWindowOpen` | done | Present in `POPUP_SCRIPT` (unchanged) |
| 3.4 POPUP: also wraps `frame`/`iframe` contentWindows | done | `wrapOpen(frames[i].contentWindow)` (unchanged) |
| 3.5 RESOURCE_TYPE_HINTS: requires JSInterface + UserScriptAPI; `isResourceTypeHintsEnabled`; generation ≥ 0; MutationObserver + initial query; batches of 32 via `reportResourceUrls` | done | Re-verified in this pass: script reads `bridge.getDocumentGeneration()`, returns unless ≥ 0 (`DocumentStartScripts.kt:1094-1097`); `MAX_ELEMENTS = 4096`, `BATCH = 32` (`:1098-1099`); per-tab `DocumentGeneration` bound onto the bridge by `WebPageClient` (`WebPageClient.kt:284`); `reportResourceUrls` forwards to `ReportedResourceHints`; step 11 consults reported hints first. (The "UserScriptAPI" half is K2's generation source in 1DM; NeoDM substitutes its own live `DocumentGeneration` — the script works without it. Two KDocs still say the script "stays dormant until Batch K2" — stale wording, see §Observations) |
| 3.5 hints: http(s) only, ≤ 4096 chars, fragment stripped, non-`.js`/`.mjs`/`.css` only | done | Present in hints script + `RESOURCE_HINT_MAX_ELEMENTS = 4096` (`DocumentStartScripts.kt:93`) |
| 3.5 hints: capped at 4096 tracked elements | done | Same constant |
| 3.6 TEXT_SELECTION: mode 1/2, mode 2 copy/paste `stopImmediatePropagation` | done | Present in `TEXT_SELECTION_SCRIPT` (mode constant 0 by default — per-site control unowned, see R-8) |
| 3.6 TEXT_SELECTION: injects `* {user-select: auto !important; -webkit-user-select: auto !important;}` + `#inject_idm_text_selection`, MutationObserver retries until `<head>` | done | Present (unchanged) |
| 3.7 VIEWPORT: mode 1/2 meta contents | done | Present in `VIEWPORT_SCRIPT` (mode constant 0 by default — per-site control unowned, see R-8) |
| 3.7 VIEWPORT: removes existing metas, injects `#inject_idm_viewport`, MutationObserver repairs | done | Present (unchanged) |
| 3.8 WEBSOCKET: requires `Proxy` + `Reflect.construct`; `isWebSocketOverrideEnabled`; `http:`→`ws:` / `https:`→`wss:`; URL validation | done | Present in `WEBSOCKET_SCRIPT` (default off — per-site control unowned, see R-8) |
| 3.8 WEBSOCKET: disallowed → `DOMException("The WebSocket connection was blocked.", "SecurityError")` | done | Present (unchanged) |
| `JsBridge` method set (21 methods) | done | 32 `@JavascriptInterface` annotations in `JsBridge.kt`; all 21 named methods present (grep count 21/21 in this pass: `handleM3u8Url`, `logXHR`, `isAjaxConnectionAllowed`, `getAjaxOverrideMode`, `getPopupOverrideMode`, `prepareWindowOpen`/`clearWindowOpen`, `checkDDOSPage`, `isWebSocketConnectionAllowed`, `reportResourceUrls`, `getTopDocumentUrl`, `getViewportMode`, `getTextSelectionMode`, `isResourceTypeHintsEnabled`, `grabDownloadLink`, `getGenericVideoLink`, `isUrlCaptured`, `closeBlobStream`, `getAdditionalHeadersMapFromJavascriptJsonHeaders`, `executeOnService`, plus `isWebSocketOverrideEnabled`) |
| `JsBridge` start-page bridge methods | not-built (correct) | Row records the §25 decision; methods absent by design |
| Long-press capture script (`element_long_press.js`, nonce `__IDM_LONG_PRESS_NONCE__`) | done | `installLongPressCaptureScript` (`DocumentStartScripts.kt:1411`, nonce `__NDM_LONG_PRESS_NONCE__` at `:1299`); installed per tab (`WebPageTab.kt:832` per first audit) |
| Feature-check + Debug-logs flag when WebView lacks `DOCUMENT_START_SCRIPT` | done | `isDocumentStartScriptSupported()` (`DocumentStartScripts.kt:1387-1388`); unsupported → `host.onDocumentStartUnsupported()` → `NeoLog.i` "Document-start scripts unsupported on this WebView — intercept-only mode" (`FulgurisBrowserHost.kt:1855` per first audit) |

## Remaining gaps

### R-4 — A7 / step-18 pref splits are interface-only; production still collapses both pairs (P2)

- **Class:** (a) — split built at the seam, host wiring never landed.
- **1DM evidence:** FEATURE_MAP §1 steps 2/12/18 (dex-confirmed by F-BROWSER-SETTINGS: step 2 reads `system_autofill_enabled` field@b15c default true; step 12 reads `password` field@b189 default true; step 18 reads `wideViewPort` field@b154 and `overViewMode` field@b15a, both default true).
- **What is present:** `FulgurisCorePreferences.autofillEnabled` (default `= savePasswordsEnabled`, `:86`) and `wideViewportEnabled` (default `= overviewModeEnabled`, `:107`); the applier reads them at steps 2/18; split + delegation tests exist per proof.
- **What is missing (re-verified in this pass):** any host override. Grep over `app/src`, `fulguris-core/src`, `feature-browser/src`, `core-data/src` finds no implementation of either property outside the interface defaults. The host's `NeoFulgurisPrefs` (`FulgurisBrowserHost.kt:771+`) overrides `savePasswordsEnabled = true` and `overviewModeEnabled = true` but NOT `autofillEnabled` or `wideViewportEnabled`. No DataStore key, no Settings UI, no host pref. In production, step 2 still follows save-passwords and wide-viewport still follows overview-mode. Behaviour matches 1DM's defaults (both pairs default true), so this is a configurability gap, not a behaviour gap — hence P2. Fix shape: host prefs + Settings rows (Batch J §22 territory) or an explicit decision that NeoDM keeps the collapsed prefs (in which case the rows should say so, not "done").

### R-5 — A14 reload nuance: global JS pref wins on reload in 1DM, unimplemented (P2)

- **Class:** (c) — logic in FEATURE_MAP with no owning checklist row for the fix.
- **1DM evidence:** FEATURE_MAP §1 step 13; dex-confirmed by F-BROWSER-SETTINGS and F-SCRIPTS (smali): per-site JS is tri-state (1 = on, 0 = off, other = global `cb_javascript`, default TRUE); 1DM calls the resolver with `!reload`, so on a reload the GLOBAL pref wins over the per-site row.
- **What is present:** per-site JS with default true (matches 1DM's default); the nuance is recorded in the row text and in the applier comment.
- **What is missing (re-verified in this pass):** the reload branch itself. `SiteSettings.javaScriptEnabled` is per-site only (`BrowserChrome.kt:56`, `BrowserPrefsStore.kt:112,168`, host override at `FulgurisBrowserHost.kt:854`); no global JS pref exists anywhere in the tree. The applier (`WebViewSettingsApplier.kt:232-240`) states it plainly: "Nuance, NOT implemented: 1DM calls the resolver with `!reload`, so on a reload the global pref wins over the per-site row; NeoDM has no global JS pref, so there is nothing to prefer — the per-site value (default true) is used on reload too." Observable only for a site with an explicit per-site JS-off row that the user reloads (1DM enables JS; NeoDM keeps it off). Fix shape: add a global JS pref (Batch J §22 has no such row — one would need to be added) and pass `!reload` into the resolver. P2 (narrow trigger, and the per-site-off case is itself an edge).

### R-6 — B6: `reinitWebViewOnCrash` user-script-API half missing (P2, owner Batch K2)

- **Class:** (a) — audit finding, deferred by design to K2.
- **1DM evidence:** FEATURE_MAP §1 crash recovery — re-init runs `initWebView` with the same clients + JSInterface + user-script API + URL, then `showTabIfCurrent(mId)`.
- **What is present (re-verified in this pass):** `WebPageTab.reinitWebViewOnCrash` (`WebPageTab.kt:991-997`) re-runs settings + reload on the live WebView; clients, JSInterface and document-start scripts persist on the WebView object (installed at `createWebView`), so that half is covered.
- **What is missing:** the user-script API itself — `UserScriptAPI` does not exist anywhere in the tree (the only occurrence is a KDoc mention in `DocumentGeneration.kt:26`: "Batch K2 still owns `getUserScriptAPI()`"). Nothing to re-install until K2 builds it (§18 row "not started", Batch K2, Beta.7). This is not a §1 code fix; it is a K2 dependency. Listed here because the §1 crash-recovery row is ticked done while a named component of it is absent.

### R-8 — Per-site script-mode providers are unowned: no §21 row, no Batch J row (P2, plan gap — now partial)

- **Class:** (c) — logic in FEATURE_MAP with NO checklist row at all.
- **1DM evidence:** FEATURE_MAP §3 blueprint — "The per-site modes come from `WebsiteSettingsInfo` (§21) via the Settings UI." The six providers are `getAjaxOverrideMode`, `getPopupOverrideMode`, `getTextSelectionMode`, `getViewportMode`, `isWebSocketOverrideEnabled`, `isResourceTypeHintsEnabled`.
- **What is present (re-verified in this pass):** constants in `DomainSettings.kt` (ajax = 1, popup = 1, textSelection = 0, viewport = 0, websocket = false, hints = true) and the scripts that consume them. The §21 getter inventory contains NONE of the six names.
- **What changed since the first audit:** ajax mode is now CLOSED — stored field `SiteSettings.ajaxOverrideMode` (`BrowserChrome.kt:107`), DataStore round-trip, host override (`FulgurisBrowserHost.kt:931`), regression test in `FulgurisBrowserHostEdgeStateTest`. Popup mode was already closed (stored `SiteSettings.popupHandling`, host override at `FulgurisBrowserHost.kt:921-922`).
- **What remains open:** the other five modes have no stored field, no host override, and no UI: `getTextSelectionMode` (`DomainSettings.kt:137`, constant 0), `getViewportMode` (`:148`, constant 0), `isWebSocketOverrideEnabled` (`:159`, constant false), `isResourceTypeHintsEnabled` (`:170`, constant true) — and `getPopupOverrideMode`'s stored backing exists but its mode is derived from the popup-allowed check, not a dedicated per-site mode field. There is no per-site control surface for any document-start mode except ajax, and no batch owns building one. The scripts are dormant-by-default (text selection, viewport, websocket) that a per-site setting could enable but nothing can. Fix shape: add the five remaining getters to the §21 full-model rows (Batch J) or record an explicit decision that NeoDM keeps global constants (ajax + popup as the stored exceptions).

## Class-(c) hunt — FEATURE_MAP §1–§3 logic with NO checklist row

1. **Per-site script-mode providers (R-8, P2, plan gap, now partial)** — see above. Ajax closed; five modes still unowned.
2. **A14 reload nuance's global JS pref (R-5, P2)** — the fix for the nuance needs a global JS pref; §22 has no such row. See above.
3. **`EWebView` `ScaleGestureDetector.OnScaleGestureListener` (§1 class list)** — mentioned only as an interface the 1DM view implements; FEATURE_MAP specifies no behaviour for it (no method, no constant, no effect) and NeoDM's WebView already provides pinch zoom via the `supportZoom`/`builtInZoomControls` settings. **Not a gap** — nothing specified to build. Recorded here so the absence is evidenced, not silent.
4. **`EWebView` inner classes `StartPageInputConnection` / `StartPageActionModeCallback(2)` (§1 class list)** — same adjudication as (3): named only as inner classes of the 1DM view, with no behaviour, method, constant, or effect specified anywhere in FEATURE_MAP. NeoDM's start page is its own UI; there is no specified input-connection or action-mode behaviour to port. **Not a gap.**
5. **Step-12 waiter object (`es3`)** — not class (c): covered by the step-11/12 rows and resolved with evidence (the awaited hint is the same value; the waiter is internal to the engine's decide and IS passed to the adapter by the host). Not a gap.
6. **Step-2 `processPageStartCallback` producer** — not class (c): covered by the step-2 row and resolved by design (C4 — the only 1DM producer is the mail/intent translation branch, which does not exist in NeoDM; A1's direct application makes a settings re-apply redundant). Not a gap.
7. **Step-11 hint-waiter generation threading** — not class (c): covered by the step-11 row; correctly NOT done (the waiter's generation is the engine compile generation, not the document generation — threading the document generation there would silently disable the engine hint). Not a gap.
8. **Step-17 `!modifiesHeaders` guard (A4)** — not class (c): covered by the step-17 row as a recorded, evidenced divergence (load-bearing for page history #414/#743; on modern WebViews the pref rules, as in 1DM). Not a gap.

No other FEATURE_MAP §1–§3 logic was found without a checklist row. In particular, every 1DM step, constant, and script behaviour in §1 (20-step `initializePreferences`, UA metadata, crash recovery), §2 (18-step pipeline, `shouldOverrideUrlLoading` hook, `onScaleChanged`), and §3 (7 scripts, blob registry, DDOS check, popup, hints, text selection, viewport, websocket, `JsBridge` method set, long-press script, feature check) maps to a row in §1–§3 of the checklist.

## Adjudications carried forward (unchanged from the first audit)

- **A4 multi-window guard:** acceptable recorded divergence (see §1 step-17 row). Not a gap.
- **Hints P1 (#15):** withdrawn — 1DM's own default behaviour, not a divergence. NeoDM matches it exactly. Closed.
- **B2 `httpsEverywhere`:** implemented per the §28 design (1DM 20.0's own accessor has no call sites — dead there). Not a gap; parent call if strict 20.0 parity is preferred.
- **Step-1 `i.x73` internals undecoded (§28.2):** recorded best-effort (effective-URL resolution). Not a gap in this span.
- **A10 / A1 "untested by design":** code read correct on inspection (`zoomScale = 1.0f`, `loadUrl` ordering); the missing `WebPageTab`/`WebPageClient` harness is test-coverage-only, not a behaviour gap. Not counted as an open row. (The wiring lambda for B4 has the same harness caveat — covered indirectly by the pipeline tests wiring the real factory.)

## Observations (not §1–§3 gaps, flagged for the parent)

- **Stale KDocs contradicting landed code (doc nits, no behaviour impact):** `DocumentStartScripts.kt:1072` and `DomainSettings.kt:168` still say the hints script "stays dormant until Batch K2" / "method returns -1 and the script installs but stays dormant" — the generation is live since F-SCRIPTS (`DocumentGeneration`, first document = 0). `SiteSettingsResolver.kt:15` still says "the live lookup path still uses exact-host matching" — the host one-liner changed that. Worth a one-line cleanup each on the next touch of those files.
- **`RequestPipeline.kt`'s `staticUrlResponse` KDoc still says "(null until decoded, §28.2)"** — stale now that the check is decoded and has a producer (flagged in `proof-gap-b4-surrogate.md`). One-line KDoc cleanup on the next touch.
- **§21 "Subdomain inheritance" row reads done while its gate is missing** (first-audit cross-span observation, unchanged): the walk-up IS live in both paths, but `isUseForSubDomain` exists nowhere in code except a KDoc line. A parent record therefore applies to subdomains unconditionally, where 1DM applies it only when the record opts in. Batch J work; the row should arguably read partial, not done — parent/coordinator call.

## What this re-audit did NOT do

- No builds or tests were run (read-only brief). Test counts cited from the fix proofs (e.g. F-SCRIPTS Node 11/11, F-RELAY Node 15/15, `RequestPipelineTest` 62/0, `WebViewSettingsApplierTest` 37/0) are reported, not re-verified; verification here is by reading the production code the tests cover.
- No phone/device verification — the owner's phone verdict remains the final gate for all of this, per standing rule.
- Out-of-span (§4–§29) rows were not re-audited; the §21 gate observation above is a cross-span flag, not a re-audit of §21.
- Git head could not be confirmed from this session (`git log` returned no output); the head `5dcac84d` is taken from the task brief.

## Files

- This proof:
  `~/workspace/project-neo/specs/025-1dm-logic-parity/proof-final-reaudit-browser-core.md`
