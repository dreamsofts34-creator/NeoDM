# 1DM → NeoDM feature parity checklist

Date: 2026-12-02 (expanded 2026-12-02 13:57 PKT after the owner's reiteration
"Line by line logic copy kro. Missing kuch na ho."). Source:
`~/workspace/research_notes/1dm/FEATURE_MAP.md` (§0–§28). Every FEATURE_MAP
item has its own row here — nothing merged away silently. Where FEATURE_MAP
lists a group (e.g. the 20 filter lists, the 77 per-site getters, the ~130
`DownloadInfo` fields), each member of the group has its own row or is
named explicitly inside its group row. Where an item does not apply to
NeoDM (e.g. an API < 19 setting on minSdk 29), the row says so explicitly
with the reason — it is never silently dropped.

Status key: `not started` | `partial` (exists — extend/replace) |
`done — keep` (already at parity, do not regress) | `plan only` |
`not built` (explicitly out of scope, with reason) |
`n/a` (does not apply to NeoDM, with reason).

Priority: P0 = stability-critical (build first), P1 = stability-adjacent,
P2 = features, P3 = plan only / polish. Batch column = the batch in
`plan.md` that builds it. Owner module/class is where the work lands
(FEATURE_MAP plug-in map).

**Coverage counts (verified by counting data rows per section after
writing):** §0: 9, §1: 38, §2: 23, §3: 29, §4: 37, §5: 25, §6: 14,
§7: 57, §8: 10, §9: 40, §10: 6, §11: 13, §12: 15, §13: 13, §14: 11,
§15: 12, §16: 22, §17: 9, §18: 9, §19: 13, §20: 7, §21: 16, §22: 11,
§23: 8, §24: 12, §25: 7, §26: 18, §27: 9, §28: 8, §29 (UX-audit additions, UX-01–UX-49): 49. **Total: 550 rows.**

Recount 2026-12-03 (doc-reconciliation lane, `proof-gap-doc-reconcile.md`): direct data-row count per section. 542 → 550 walk: +5 audit-added rows (§26 D1, §14 D2/D3, §14 revocability, §4 Gap 16 — misfiled under §9 in the audit doc), +5 post-re-audit rows (§4 SW-trigger, §4 multi-select, §12 R3, §13 R1/R2), +2 re-audit-omission rows (§21 script-mode getters, §16 long-press-seek), −1 §9 misattribution correction (Gap 16 was never a §9 row). The §3 = 28 and §27 = 10 claims in the re-audit reports are miscounts (§3 has 29 data rows, L120–L148; §27 has 9, the '10th' is the table header).

## §0 Lineage verdict (tracking — not a feature)

| Feature | Owner | Priority | Status |
|---|---|---|---|
| 1DM = original Lightning (`acr.browser.lightning`), NOT Fulguris | — (record) | — | done — confirmed (DECOMPILE.md) |
| Browser package: `acr.browser.lightning` — 335 classes (vs Fulguris `fulguris` package) | — (evidence) | — | done — confirmed |
| Main browser activity: `BrowserActivity` (abstract, `ThemableBrowserActivity` → `BrowserView` + `UIController`); `MainActivity`/`IncognitoActivity extends BrowserActivity` (vs Fulguris `WebBrowserActivity`, no `BrowserActivity`) | — (evidence) | — | done — confirmed |
| Tab view: `LightningView` (plain class, `acr.browser.lightning.view`) — no such file in Fulguris 2.1.3 | — (evidence) | — | done — confirmed |
| WebView subclass: `EWebView extends ThemedWebView` | — (evidence) | — | done — confirmed |
| Tab switcher / menus: no `TabsDrawerView`, no `MenuPopupWindow` in 1DM (both exist in Fulguris) | — (evidence) | — | done — confirmed |
| Literal strings: zero occurrences of "fulguris" or "slion" in all decompiled Java and in `res/values/strings.xml` | — (evidence) | — | done — confirmed |
| Preference layer: `acr.browser.lightning.preference` is EMPTY in 1DM (no `PreferenceManager` class file); prefs go through obfuscated `i.w53` / `i.oj7` | — (evidence) | — | done — confirmed |
| Logic maps at behaviour level, not class-for-class, onto `:fulguris-core` | — (record) | — | done — recorded in spec.md |

## §1 WebView engine settings — Batch A

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `WebViewSettingsApplier` — `applyBaseSettings(webView, incognito)` (initializeSettings table) + `applyPreferences(webView, url, reload)` (20-step initializePreferences order) | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| `applyBaseSettings`: API < 17 → `setEnableSmoothTransition(true)` | `:fulguris-core` | P0 | n/a — NeoDM minSdk 29, API < 17 never applies |
| `applyBaseSettings`: API > 16 → `setMediaPlaybackRequiresUserGesture(true)` | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyBaseSettings`: `setMixedContentMode(1)` = MIXED_CONTENT_NEVER_ALLOW, always, all tabs | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyBaseSettings`: normal tab → domStorage true, cacheMode −1 (LOAD_DEFAULT), databaseEnabled true | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyBaseSettings`: incognito → domStorage = !pref, databaseEnabled false, cacheMode 2 (LOAD_NO_CACHE) | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A8): CONFIRMED by dexdump — the pref is the global block-images pref (`cb_images`, field@b160, default false), so `domStorage = !blockImages = loadImages` is exactly 1DM; no code change |
| `applyBaseSettings`: supportZoom true, builtInZoomControls true, displayZoomControls false | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyBaseSettings`: allowContentAccess true, allowFileAccess true | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyBaseSettings`: API ≥ 16 → allowFileAccessFromFileURLs false, allowUniversalAccessFromFileURLs false | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyBaseSettings`: database path via `getPathObservable("databases")`, `setDatabasePath` only API < 19 | `:fulguris-core` | P0 | n/a — setDatabasePath API < 19 only, NeoDM minSdk 29 |
| `applyPreferences` step 1: `i.x73` WebView setup call with URL (or current URL), flags (false, true) | `:fulguris-core` | P0 | done — 2026-12-02 (best-effort: effective-URL resolution only; internals undecoded, §28.2) |
| `applyPreferences` step 2: `setSystemAutofillEnabled(pref)` | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A7): the pref is now its own `autofillEnabled` (1DM `system_autofill_enabled`, default true — a separate field from step 12's `password` pref); interface default `= savePasswordsEnabled` until the host wires a real pref (WebViewSettingsApplierTest 37/0) |
| `applyPreferences` step 3: DNT pref on → request header `DNT: 1`, else removed | `:fulguris-core` + `:feature-browser` prefs | P0 | done — 2026-12-02 |
| `applyPreferences` step 4: Save-Data pref on → `Save-Data: 1`, else removed | `:fulguris-core` + `:feature-browser` prefs | P0 | done — 2026-12-02 |
| `applyPreferences` step 5: `RequestedWithHeaderPolicy.applyGlobal(mRequestHeaders, prefs)` + `synchronize(mWebView, mRequestHeaders)` — controls the `X-Requested-With` header | `:fulguris-core` (new) | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit C3): the per-navigation pass now calls `applyForNavigation` with the effective URL (1DM calls it from `loadUrl` / `handleRequestedWithAndLoadUrl`; the kissanime/sport5 exceptions are live); `applyGlobal` stays for the pure/global paths (WebViewSettingsApplierTest 37/0) |
| `applyPreferences` step 6: `setDefaultTextEncodingName(pref or "UTF-8")` | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 7: `setColorMode(pref)` (dark/force-dark) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 8: `setGeolocationEnabled(true)` always (permission gated per-site elsewhere) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 9: API < 19 plugin state from pref (0 OFF, 1 ON_DEMAND, 2 ON) | `:fulguris-core` | P0 | n/a — API < 19 only, NeoDM minSdk 29 |
| `applyPreferences` step 10: if reload → `setUserAgent(context, pref)` | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 11: `syncChromeClientHintHeaders(mRequestHeaders, url, userAgent)` — Sec-CH-UA hints | `:fulguris-core` (new) | P0 | done — 2026-12-02 — 2026-12-03 (browser leftovers, re-audit R-7): `getClientHintPlatformValue` now checks the iPhone/iPad/iPod tokens BEFORE "Mac OS X" (a real iOS UA contains "like Mac OS X", so it previously read as macOS in `sec-ch-ua-platform`); now agrees with `platformValueFromUa` (WebViewSettingsApplierTest 37/0) |
| `applyPreferences` step 12: `setSaveFormData(pref && !incognito)` | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A7): step 12 keeps `savePasswordsEnabled` (1DM `password` pref, default true) while step 2 now reads the separate `autofillEnabled` (WebViewSettingsApplierTest 37/0) |
| `applyPreferences` step 13: JavaScript — blank/start URL → enabled TRUE, else per-site JS setting | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A14): DECOMPILE "default off" corrected by dexdump — the global fallback `cb_javascript` defaults TRUE, so NeoDM's per-site default true already matches; no code change (reload nuance — global wins over per-site on reload in 1DM — is unimplementable without a global JS pref) |
| `applyPreferences` step 14: layout — pref on → NARROW_COLUMNS, then API ≥ 19 → TEXT_AUTOSIZING (try/catch, logs on failure), else NORMAL | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 15: images — explicit URL → `setLoadsImagesAutomatically(!perSiteBlock(url))`; reload path → `!globalPref`; else per-site for current URL | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A2): `reload()` now passes `url = null` so the reload branch (global) actually fires (an explicit URL always won the per-site branch, making it dead); `loadUrl` skips its own apply on reload (WebViewSettingsApplierTest 37/0) |
| `applyPreferences` step 16: `setJavaScriptCanOpenWindowsAutomatically(true)` always | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 17: `setSupportMultipleWindows(pref)` | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A4): RECORDED DIVERGENCE — 1DM sets this from the pref directly with no guard (dexdump); NeoDM keeps the `!modifiesHeaders` guard because the fallback `loadUrl`-map path broke page history (#414/#743); on modern WebViews the pref rules, as in 1DM |
| `applyPreferences` step 18: `setUseWideViewPort(pref)`, `setLoadWithOverviewMode(pref)` | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A5 + step-18 split): the two prefs are separate now (`wideViewportEnabled`, 1DM `wideViewPort`, default `= overviewModeEnabled`; overview keeps its own pref); `WebPageClient.applyDesktopModeIfNeeded` no longer clears the viewport on page start — step 18 is the baseline writer (WebViewSettingsApplierTest 37/0) |
| `applyPreferences` step 19: text zoom — per-site `WebsiteSettingsInfo.getTextZoom()` if ≥ −1 else global pref | `:fulguris-core` | P0 | done — 2026-12-02 |
| `applyPreferences` step 20: `CookieManager.setAcceptThirdPartyCookies(webView, !prefBlockThirdParty)` — ON unless the block pref is set | `:fulguris-core` | P0 | done — 2026-12-02 |
| User agent: `setUserAgentString` + `applyUserAgentMetadata(settings, ua, meta)` | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A11): the metadata is now built FROM the tab's actual UA + desktop mode (`buildUserAgentMetadataFromUa`: Chromium version, platform, Wow64, platform version, architecture, model, bitness) instead of the hardcoded reduced hints; also applied in `setUserAgentForPreference` (UserAgentMetadataTest 7/0) |
| User agent: desktop detection — desktop mode OR per-site UA mode == 2 | `:fulguris-core` | P0 | done — 2026-12-02 |
| User agent: `isDesktopUserAgentString` — contains `Windows NT` / `Macintosh` / `X11`, or `Linux` without `Android`; `isWow64UserAgent` — contains `WOW64` | `:fulguris-core` | P0 | done — 2026-12-02 |
| User agent: per-site UA switching on navigation (desktop UA from pref, mobile UA from pref, default from `getDefaultUserAgent()`) | `:fulguris-core` | P0 | done — 2026-12-02 |
| User agent: back/forward re-applies per-site settings for the target URL (`setBackPressed`/`setForwardPressed` → `setWebViewSettingsOnBackOrForwardPress` with previous/next URL) | `:fulguris-core` | P0 | done — 2026-12-02 |
| Crash recovery: `reinitWebViewOnCrash(EWebView, url)` re-runs `initWebView` with the same clients + JSInterface + user-script API + URL, then `showTabIfCurrent(mId)` | `:fulguris-core` | P0 | done — 2026-12-02 |
| Applier runs on every tab creation AND on every reload/navigation that changes per-site settings (back/forward included) | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A1): the settings are now also applied in `WebPageTab.loadUrl` and in `WebPageClient.shouldOverrideUrlLoading` (link clicks) BEFORE the first request — 1DM applies them there, not at `onPageStarted` (which stays as the safety net) |
| Debug-logs settings snapshot (mixed-content mode, gesture flag, third-party-cookie flag, UA string) in the export header | `:app` `NeoLog` | P0 | done — 2026-12-02 |

## §2 Request pipeline (18 steps) — Batch B

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `RequestPipeline` — the 18 steps in exact order, each a named, testable function; the single place where a request is decided | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| Step 1: `ServiceWorkerDownloadBridge.interceptProbe(request)` → return if non-null (§4) | `:fulguris-core` | P0 | done — 2026-12-02 |
| Step 2: `processPageStartCallback()` | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit C4): RESOLVED BY DESIGN — 1DM's only producer is the mail/intent branch of `shouldOverrideUrlLoading` (arming a translation-settings / navigation-continuation Runnable, neither of which exists in NeoDM); A1's direct application makes a settings re-apply redundant, so the slot stays a one-shot hook with no production wiring (RequestPipelineTest 51/0, step-2 test proves one-shot semantics) |
| Step 3: static `i.m70` URL check → return if non-null (internal/asset URLs) | `:fulguris-core` | P0 | done — 2026-12-02 (seam; check itself undecoded, §28.2) — 2026-12-03 (F-BROWSER-SETTINGS, audit B4): DECODED — the check is the ad-blocker's surrogate/redirect-resource factory (known tracker/ad filenames → neutered placeholder responses); wiring it is engine work, outside this lane; the seam stays for a future engine plug-in — 2026-12-03 (B4 surrogate lane, re-audit R-1): WIRED — new `SurrogateResponses` factory maps the 30 decoded filenames to the catalog surrogates (analytics/defuser JS stubs, empty JS/CSS/media, 1×1 GIF / 2×2 / 32×32 PNGs, click2load page) and `WebPageClient` passes it as the pipeline's `staticUrlResponse` (steps 3/5); a known tracker filename is answered with its stub before the engine is consulted, a normal URL passes through untouched (SurrogateResponsesTest 11/0; RequestPipelineTest 62/0, incl. 2 new step-3 tests) |
| Step 4: current page URL; blank → return null (no processing) | `:fulguris-core` | P0 | done — 2026-12-02 |
| Step 5: `processLocalhost(url, AtomicBoolean)` (localhost remapping for the local start page / proxy) + `i.m70` check again | `:fulguris-core` | P0 | done — 2026-12-02 |
| Step 6: main-frame navigation (`isForMainFrame` + same-document check): `clearResourceList(true)` (snapshot to `resourceListLast` first); per-site `WebsiteSettingsInfo`; `getBlockWebsite() == 1` → return block-page HTML | `:fulguris-core` + `:feature-browser` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit B2): the `httpsEverywhere` flag is now consulted — a new main-frame `http:` navigation for an opted-in site is answered with the self-redirecting skip page to `https:` (note: 1DM 20.0's own accessor has no call sites — dead there; this implements the §28 design) (RequestPipelineTest 51/0) |
| Step 7: `isXHRConsumeAndGet(url, method)` marker (AJAX override already captured this request) / localhost flag | `:fulguris-core` | P0 | done — 2026-12-02 |
| Step 8: `mAdBlock.isBlockAd(pageUrl)` | `:fulguris-core` → `:feature-browser` AdBlock | P0 | done — 2026-12-02 |
| Step 9: `isPlatformHtmlSubDocumentRequest` (iframe marker) | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (browser leftovers, re-audit R-2 / audit A9): the subdocument classification is now the platform destination, not the Accept/extension approximation — `Sec-Fetch-Dest: iframe`/`frame`/`nested-document` is a subdocument, any other present destination (`empty` for fetch/XHR, `document`, …) is not, `Sec-Fetch-Mode: navigate` decides when the destination is absent, and Accept `text/html` / DOCUMENT extension remain only as the fallback when neither Fetch Metadata header is present; a blocked HTML fetch is now answered with the CORS empty `text/plain` instead of `noopframe` (RequestPipelineTest 60/0, incl. 6 new step-9 tests) |
| Step 10: user-script API document generation | `:fulguris-core` | P0 | done — 2026-12-02 | — 2026-12-03 (F-SCRIPTS, audit B2): the generation is no longer −1 — WebPageClient owns a per-tab DocumentGeneration (first document = 0, bumped once per navigation via noteNewDocument) and passes it to the pipeline + bridge (DocumentGenerationTest 3/0; JsBridgeTest 41/0) |
| Step 11: `getResourceTypeHint(url)` if ad-block on + async `ResourceTypeHintWaiter` if generation ≥ 0 | `:fulguris-core` | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit B5): the document-reported hint is now AWAITED (bounded 200 ms / 20 ms — 1DM's `DocumentResourceHints.await`) at step 11 when ad-block is on and nothing was reported yet; the engine-hint generation threading was NOT done (the waiter's generation is the engine compile generation, not the document generation — threading the document generation there would silently disable the engine hint) (RequestPipelineTest 51/0; ReportedResourceHintsTest 17/0)  — 2026-12-03 (F-SCRIPTS, audit B2): step 11 also consults the reported hints FIRST (reportedHintFor) before the engine hint, and reported hints apply even with ad-block off (RequestPipelineTest 51/0) |
| Step 12: `AdBlock.getNetworkResponse(true, tabId, pageUrl, url, false, isBlockAd, headers, mainFrame?TRUE:null, subdoc, xhrConsumed, method, hint, waiter)` | `:fulguris-core` → `:feature-browser` AdBlock | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit B5): the decide now receives the AWAITED document hint (step 11); 1DM's waiter object (`es3`, carrying generation + hint into the decide) is internal to the engine's decide and cannot be passed through the host-supplied decide lambda without a host signature change — the awaited hint is the same value it would resolve (RequestPipelineTest 51/0) |
| Step 13: main-frame + ad-block on — `AdBlock.getUrlSkipTarget(tabId, url, blocked)` (loadurl/skip rule); non-null → `urlSkipPage = url; return getUrlSkipResponse(target)` (ad redirect answered, never loaded) | `:fulguris-core` → `:feature-browser` AdBlock | P0 | done — 2026-12-03 (F-BROWSER-SETTINGS, Gap 12 + host one-liner lane): the skip is now resolved with the page the navigation came FROM (the pipeline's `pageUrl` — the source page for a link click), threaded 4-arg through pipeline → adapter (`skipTargetWithPage`) → facade, AND the host lambda is wired — `skipTargetWithPage` is live in production (3-arg `skipTarget` kept as the fallback) (RequestPipelineTest 51/0; FilterEngineAdBlockTest 13/0; AdBlockFacadeTest 12/0) |
| Step 14: response non-null — if not localhost-processed → `mLightningView.addResource(m70)` (sniffer resource list); if blocked: own response → return it; main-frame → block-page HTML (`getAdBlockMainResponse`); else `notifyAndReturnBlockingResponse(webView, rule, response)` where response = `i.m70("noopframe")` for subdocuments else CORS-wrapped empty `text/plain` | `:fulguris-core` + `:feature-browser` | P0 | done — 2026-12-02 |
| Step 15: main-frame + ad-block on → `cacheCosmeticFiltersInfo(pageUrl)` | `:fulguris-core` → `:feature-browser` AdBlock | P0 | done — 2026-12-02 |
| Step 16: referer recording — `referers.put(url, StringPair(referer, method))` | `:feature-browser` (new) | P0 | done — 2026-12-02 |
| Step 17: GET requests — cache request headers in `urlHeadersCache` (removed when empty); the download hand-off reuses the page's headers/cookies | `:feature-browser` (new) | P0 | done — 2026-12-03 (F-HANDOFF): step-17 headers/cookies are now REUSED at enqueue — the session cookie travels via a credential-store alias + the page headers via additionalHeadersJson (SwHandoffEngineTest 5/0; corrects the premature 2026-12-02 done — the cache existed but was never reused) — 2026-12-03 (downloads-leftovers lane, re-audit R-5): the alias now dies with the row — `DefaultDownloadCommands.remove` + `DownloadServiceCommandDispatcher.delete` both remove `row.cookieRef` via `CredentialStore.remove` (best-effort, never fails the delete; wired in `DownloadCommandsModule` + `DownloadService`); aliases are per-row (one UUID minted per enqueue, one row per enqueue; no path copies an alias onto another row); FTP/proxy refs untouched (user-owned shared credentials); proof-gap-downloads-leftovers.md; DownloadCommandsTest 36/0, DownloadServiceCommandTest 15/0 |
| Step 18: return `shouldRelayWebResource(...)` (VPN/proxy relay decision, or pass-through null) | `:fulguris-core` | P0 | done — 2026-12-02 (slot); 2026-12-03 (F-RELAY): the slot now has a real §3.1 producer — `WebResourceRelay.serve` via `WebPageClient` (RequestPipelineTest 54/0; proof-gap-relay.md) |
| `shouldOverrideUrlLoading` → main-frame navigation on the current WebView → `PasswordAutofillManager.createMainFrameNavigationRequest(webView, url, isServerRedirect)` | `:fulguris-core` | P0 | done — 2026-12-02 |
| `onLoadResource` / `onPageStarted` / `onPageFinished` lifecycle callbacks | `:fulguris-core` | P0 | done — 2026-12-02 |
| `onScaleChanged`: text-autosizing pref on and scale changed > 2.5% → after 100 ms set `document.body.style.width = window.innerWidth + 'px'` via JS | `:fulguris-core` | P1 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit A10): `zoomScale` now initialises to `1.0f` (was `0.0f` — the first change computed `100 / 0.0f` = infinity and always fired); no unit test (no `WebPageClient` harness exists) |
| Ordering rule (hard): SW probe MUST be step 1; ad-block engine call MUST come before resource recording — otherwise SW downloads break and blocked resources leak into the Grabber | `:fulguris-core` | P0 | done — 2026-12-02 |

## §3 Document-start scripts (7 scripts + bridge) — Batch D

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `DocumentStartScripts` engine — `installStaticDocumentStartScripts(WebView)` installs the combined script via AndroidX `DOCUMENT_START_SCRIPT`; `getCombined(b1..b7)` builds one of 128 cached combinations (bitmask: 1 AJAX, 2 POPUP, 4 WEBSOCKET, 8 VIEWPORT, 16 TEXT_SELECTION, 32 RESOURCE_TYPE_HINTS, 64 DDOS_CHECK; `AtomicReferenceArray` cache) | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| 3.1 AJAX_OVERRIDE guard: `window.__idmAjaxOverrideInstalled`, requires `XMLHttpRequest`; mode from `JSInterface.getAjaxOverrideMode(topDocUrl)` — bit 1 = capture/log, bit 4 = relay; neither bit → no install; `getTopDocumentUrl` via `JSInterface.getTopDocumentUrl(href, isTop)` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.1 XHR wrap: `open`/`send`/`abort`/`setRequestHeader`/`overrideMimeType`; tracks request headers; `logXHR(pageUrl, url, method)`; `load`/`loadend` listeners → readyState 4 + status ≠ 0 → `JSInterface.handleM3u8Url(method, requestUrl, responseURL, body, content-type, content-disposition, content-length, content-range, topDocUrl, headersJson, "XMLHttpRequest")`; body read for `text`/`json` response types | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 | — 2026-12-03 (F-SCRIPTS, audit A6/A12/A13/D1–D3): prototype-level wrap (no factory — constructor, statics and instanceof preserved), overrideMimeType wrapped + used as content-type fallback, byte-accurate 2,097,152-byte truncation via TextEncoder/TextDecoder, fetch reads Request method + headers, sync fetch throw → Promise.reject, blocked XHR neuters only the platform open (reports keep the original URL), exactly one report per send via per-send epoch (Node smoke 11/11; DocumentStartScriptsTest 19/0; JsBridgeTest 41/0) |
| 3.1 forbidden-header list (verbatim behaviour spec): `accept-charset`, `accept-encoding`, `access-control-request-*`, `connection`, `content-length`, `cookie`, `cookie2`, `date`, `dnt`, `expect`, `host`, `keep-alive`, `origin`, `referer`, `set-cookie`, `te`, `trailer`, `transfer-encoding`, `upgrade`, `via`, `proxy-*`, `sec-*` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.1 blocked XHR: `JSInterface.isAjaxConnectionAllowed(pageUrl, url, method)` false → `open()` rewritten to a blob `about:blank` URL (fresh `Blob` URL via `URL.createObjectURL`, cached) — neutered, not merely blocked | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.1 DDOS exemption: `isDDOSCheckUrl` via `JSInterface.isDDOSCheckQueryParam(pageUrl, url)` — Cloudflare challenge URLs bypass the allow check; `checkIDMDDOSEarly` (top window only) reads `window._cf_chl_opt` → `JSInterface.checkDDOSPage(url, title, true, outerHTML)` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.1 relay: `window.__idmWebResourceRelay` — relay-eligible requests go through it (`detachXHR`/`restoreXHR`/`sendXHR`/`abortXHR`/`fetch`); XHR state saved/restored across `open()` re-entry (`takeIDMXHRRequestState`/`restoreIDMXHRRequestState`; fields `__idmRequestHeaders`, `__idmAjaxLogUrl`, `__idmRelayMethod`, `__idmRelayRequestUrl`, `__idmRelayAsync`, `__idmRelayUser`, `__idmRelayPassword`, `__idmRelayEligible`) | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-03 (relay activation + host line): the transport is built (F-RELAY, see below) AND the mode now has a real setter path — per-site `SiteSettings.ajaxOverrideMode` (default 1, capture-only), persisted in `BrowserPrefsStore`, read by `DomainSettings.getAjaxOverrideMode` per the new contract; proven store → `DomainSettings` → `JsBridge`: stored 4 yields mode 4 (bit 4 set, relay object created per Node R10), unset site yields 1 (BrowserPrefsStoreTest 18/0 incl. 3 new; SiteSettingsDefaultsTest 7/0; JsBridgeTest 48/0; Node relay 15/15 + F-SCRIPTS 11/11 re-run; proof-gap-relay-activation.md). NOT done yet: the production host override is ONE line still missing in the fenced `FulgurisBrowserHost.NeoDomainSettings` — `override fun getAjaxOverrideMode(domain: String): Int = siteSettings(domain).ajaxOverrideMode` — until it lands, production still returns the interface default 1 and the relay stays inert; the host line landed 2026-12-03 (one-liner lane): `override fun getAjaxOverrideMode(domain: String): Int = siteSettings(domain).ajaxOverrideMode` in `FulgurisBrowserHost.NeoDomainSettings` (:931-932, next to `getPopupOverrideMode`), so production now returns the stored per-site mode instead of the interface default 1 — the relay is no longer inert in production. Regression test proves it from the PRODUCTION host (`FulgurisBrowserHostEdgeStateTest`: stored 4 yields 4, subdomain inherits 4, unset site yields 1; 2/0) + `BrowserPrefsStoreTest` 18/0 held (20/0 total, attempt 1 GREEN; proof-gap-relay-host-line.md). No per-site UI sets the field yet (Batch J, Beta.7); until then it is settable only via the store API. NOT K4's VPN relay — no VPN/DNS touched. F-RELAY (2026-12-03): native `WebResourceRelay` + JS transport (`window.__ndmWebResourceRelay`, detach/restore/send/abort/fetch, XHR state save/restore) wired into the document-start engine and the pipeline step 18; the relay path runs when bit 4 is set (Node smoke 15/15; WebResourceRelayTest 31/0, JsBridgeTest 48/0, DocumentStartScriptsTest 20/0, RequestPipelineTest 54/0 — 153/0 total; proof-gap-relay.md). |
| 3.1 fetch wrap: wrapped in a Promise; observes responses via wrapped `text()`/`json()`/`arrayBuffer()`/`clone()`; metadata reported immediately (setTimeout 0) if the body is never read; a read body reported once (`bodySent` flag); text responses (content-type `text/*`, `json`, `xml`, `javascript`, `mpegurl`) decoded up to 2,097,152 bytes (2 MB) via `TextDecoder` and reported; otherwise only metadata; DDOS-check URLs bypass the allow check; a disallowed fetch rejected with `TypeError("Failed to fetch")`; all reports to `JSInterface.handleM3u8Url(..., "fetch")` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.2 blob registry `window.__idm_blobs`: `Map url → {blob, metadata, removed, owners:Set}`; cap 5 entries and 50 MB total (50×1024×1024); LRU touch (delete + re-set); evicts ownerless entries when over either cap | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 | — 2026-12-03 (F-SCRIPTS, audit D4): put() now delete-before-set (true LRU touch) (Node smoke 11/11; DocumentStartScriptsTest 19/0) |
| 3.2 blob registry API: `put(url, blob[, fileInfo])`, `get(url)`, `getMetadata(url)`, `remove(url)` (marks removed), `retain(url, owner)`, `release(url, owner, remove)`; fragment (`#...`) stripped from keys | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.2 blob registry: wraps `URL.createObjectURL` (registers) and `URL.revokeObjectURL` (marks removed) | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.2 `captureBlobMetadata`: `Blob.size`/`Blob.type` via property descriptors + `File.name` → `{fileName, extension, mimeType, size, isFile}` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.3 DDOS_CHECK: top window only; challenge evidence = `window._cf_chl_opt` is an object; `#challenge-error-text` exists; `#challenge-form` is a form whose action contains `/cdn-cgi/l/chk_`; navigation `decodedBodySize > 307200` → NOT a challenge; `querySelectorAll` for `form[action*="/cdn-cgi/l/chk_"]`, `input[name="jschl_vc"]`, `script[src*="/orchestrate/"]`, `#challenge-error-text`, `noscript` (a `noscript` only counts if it contains `challenge-error-text`) | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.3 DDOS_CHECK: calls `JSInterface.checkDDOSPage(url, title, hasEvidence, outerHTML)` on `DOMContentLoaded` or immediately | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.4 POPUP_OVERRIDE: mode from `JSInterface.getPopupOverrideMode(topDocUrl)`; ≤ 0 → no install; wraps `window.open`; `JSInterface.prepareWindowOpen(pageUrl, url, features, isTop)` → token; call original `open`; finally `JSInterface.clearWindowOpen(token)` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.4 POPUP_OVERRIDE: also wraps `frame`/`iframe` contentWindows | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.5 RESOURCE_TYPE_HINTS: requires `JSInterface` + `UserScriptAPI`; `JSInterface.isResourceTypeHintsEnabled(topDocUrl)`; document generation ≥ 0; `MutationObserver` (childList, subtree, attributes `src`/`href`/`rel`) + initial query for `script[src], link[rel~="stylesheet"][href]`; reports URLs in batches of 32 via `JSInterface.reportResourceUrls(topDocUrl, generation, urls, isCss)` | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 — 2026-12-03 (F-BROWSER-SETTINGS, audit B5): the pipeline now AWAITS the report at step 11 (`ReportedResourceHints.awaitHint`, 200 ms / 20 ms — 1DM's `DocumentResourceHints.await`), so a script the fresh document is about to report is no longer missed by the first intercepts (ReportedResourceHintsTest 17/0; RequestPipelineTest 51/0)  — 2026-12-03 (F-SCRIPTS, audit B2): the generation is live — per-tab DocumentGeneration (first document = 0) bound onto the bridge by WebPageClient (bumped once per navigation), reportResourceUrls forwards to ReportedResourceHints, step 11 consults the reported hint (DocumentGenerationTest 3/0; ReportedResourceHintsTest 17/0; RequestPipelineTest 51/0; JsBridgeTest 41/0) |
| 3.5 RESOURCE_TYPE_HINTS: only http(s), ≤ 4096 chars, fragment stripped; reports script/link elements whose URL does NOT end in the expected extension (`.js`/`.mjs` for scripts, `.css` for stylesheets) | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.5 RESOURCE_TYPE_HINTS: capped at 4096 tracked elements | `:fulguris-core` (new JS, ours) | P0 | done — 2026-12-02 |
| 3.6 TEXT_SELECTION_OVERRIDE: mode from `JSInterface.getTextSelectionMode(topDocUrl)` — 1 or 2; mode 2 also allows copy/paste (capture-phase `stopImmediatePropagation` on `copy`/`paste`) | `:fulguris-core` (new JS, ours) | P1 | done — 2026-12-02 |
| 3.6 TEXT_SELECTION_OVERRIDE: injects `* {user-select: auto !important; -webkit-user-select: auto !important;}` + hidden marker input `#inject_idm_text_selection`; `MutationObserver` retries until `<head>` exists | `:fulguris-core` (new JS, ours) | P1 | done — 2026-12-02 |
| 3.7 VIEWPORT_OVERRIDE: top window only; mode from `JSInterface.getViewportMode(url)` — 1 → `minimum-scale=0.1, initial-scale=0.1, maximum-scale=10, user-scalable=yes`; 2 → `width=device-width, minimum-scale=0.1, maximum-scale=10, user-scalable=yes` | `:fulguris-core` (new JS, ours) | P1 | done — 2026-12-02 |
| 3.7 VIEWPORT_OVERRIDE: removes existing viewport metas, injects own `#inject_idm_viewport` meta, `MutationObserver` repairs it if the page re-adds one | `:fulguris-core` (new JS, ours) | P1 | done — 2026-12-02 |
| 3.8 WEB_SOCKET_OVERRIDE: requires `Proxy` + `Reflect.construct`; `JSInterface.isWebSocketOverrideEnabled(topDocUrl)`; wraps `window.WebSocket` with a `Proxy` on `construct`: converts `http:`→`ws:` / `https:`→`wss:`; validates URL (no fragment, valid subprotocols) | `:fulguris-core` (new JS, ours) | P1 | done — 2026-12-02 |
| 3.8 WEB_SOCKET_OVERRIDE: `JSInterface.isWebSocketConnectionAllowed(topDocUrl, pageUrl, wsUrl)` false → validate args, then throw `DOMException("The WebSocket connection was blocked.", "SecurityError")` | `:fulguris-core` (new JS, ours) | P1 | done — 2026-12-02 |
| `JsBridge` (`@JavascriptInterface`): `handleM3u8Url`, `logXHR`, `isAjaxConnectionAllowed`, `getAjaxOverrideMode`, `getPopupOverrideMode`, `prepareWindowOpen`/`clearWindowOpen`, `checkDDOSPage`, `isWebSocketConnectionAllowed`, `reportResourceUrls`, `getTopDocumentUrl`, `getViewportMode`, `getTextSelectionMode`, `isResourceTypeHintsEnabled`, `grabDownloadLink`, `getGenericVideoLink`, `isUrlCaptured`, `closeBlobStream`, `getAdditionalHeadersMapFromJavascriptJsonHeaders`, `executeOnService` | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| `JsBridge`: start-page bridge methods (`deliverStartPageNewsResult`, `deliverStartPageTileIconSelected/Error`, `deliverStartPageVoiceResult`, `appendStartPageNewsRequestKey`, `isStartPageImageSearchContext`, `clearStartPagePastedImage`, `getReverseImageUploadPage`) — NOT included (per §25; only reverse-image + voice wiring adopted) | `:fulguris-core` | P0 | not built — §25 decision |
| Long-press capture script (`element_long_press.js`, nonce `__IDM_LONG_PRESS_NONCE__`) — installed via `installLongPressCaptureScript` | `:fulguris-core` (new JS, ours) | P2 | done — 2026-12-02 |
| Feature-check + Debug-logs flag when the device WebView lacks `DOCUMENT_START_SCRIPT` (scripts NOT installed; features degrade to intercept-only) | `:fulguris-core` + `:app` `NeoLog` | P0 | done — 2026-12-02 |

## §4 Service-worker downloads — Batch E

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Gate: `install(WebView)` requires ALL FOUR WebView feature flags — `SERVICE_WORKER_BASIC_USAGE`, `SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST`, `WEB_MESSAGE_LISTENER`, `DOCUMENT_START_SCRIPT`; any missing → no bridge | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| Install: loads asset `service_worker_download.js`; sets a `ServiceWorkerClient` on `ServiceWorkerController` whose `shouldInterceptRequest` delegates to `interceptProbe`; adds a `WebMessageListener` named `__idmWorker_<random-uuid>` (origins `*`); injects the JS as a document-start script with placeholders `__IDM_MESSAGE_OBJECT__` / `__IDM_COMMAND_OBJECT__` replaced by the quoted names | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| Probe header + context path scheme: `PROBE_HEADER = "X-IDM-SW-" + random UUID` (per install, no dashes); `CONTEXT_PATH = "/__idm_worker_context_" + random UUID + "/"` (per install) | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| `interceptProbe(request)` (step 1 of §2): URL contains CONTEXT_PATH → serve synthetic page from `CONTEXT_PAGES` (200, `text/html`, `Cache-Control: no-store`) or `blockedProbe()` (418) if missing | `:fulguris-core` | P0 | done — 2026-12-02 |
| `interceptProbe(request)`: any header == PROBE_HEADER → `blockedProbe()`; else null | `:fulguris-core` | P0 | done — 2026-12-02 |
| `blockedProbe()` = status 418, reason "Browser download probe", empty body, `Cache-Control: no-store` | `:fulguris-core` | P0 | done — 2026-12-02 |
| Constants (exact): `CHUNK_BYTES = 32768`, `MAX_CHUNK_HEADER = 512`, `MAX_ENCODED_CHUNK = 43692`, `PREPARE_TIMEOUT_MS = 8000`, `MAX_OPEN_DOWNLOADS = 4` (contexts + downloads < 4) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `prepare(url, mime, disposition, length, callback)`: origin check (`originOf`: http/https, no userInfo, port defaulted 443/80, lowercase scheme+host); deadline now + 8000 ms; no document yet or origin differs → `prepareInContext`; else create `Prepared` | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| `Prepared` model: id UUID, 1-slot `ArrayBlockingQueue`, `closed`/`started`/`waiting` atomics, `awaitingSequence = -1`, `responseLength = -1` | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| `prepare` command payload: send `prepare` via `evaluateJavascript` to the command object — `{operation:"prepare", id, document, sequence:-1, url, header:PROBE_HEADER, binary}`; post the 8 s timeout | `:fulguris-core` | P0 | done — 2026-12-02 |
| `command(prepared, op, seq)`: `evaluateJavascript("window[<commandName>]({operation, id, document, sequence[, url, header, binary]})")`; on exception → close the prepared download (except `release`) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `receive(...)`: origin + document checks; document non-empty and ≤ 128 chars | `:fulguris-core` | P0 | done — 2026-12-02 |
| `receive` kinds `hello`/`scope`/`gone`: `hello` sets document/origin/`controlled`, changed → `cancelDocument`; `scope` → `contextOwner.onScope(scope)`; `gone` → cancelDocument + reset | `:fulguris-core` | P0 | done — 2026-12-02 |
| `receive` kind `ready`: validate — URL matches, status == 200, NOT redirected, MIME matches by prefix before `;`, disposition matches exactly, length matches `expectedLength` when > 0 — else close; set `responseLength`, remove timeout, fire callback | `:fulguris-core` | P0 | done — 2026-12-02 |
| `receive` kinds `context`/`fallback`/`error`: → close (context also: callback pending + no context owner → close + `prepareInContext`) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `receive` kind `chunk`: sequence == `awaitingSequence`, `waiting` CAS true→false, data ≤ 43692 chars, end-flag rules; offer to 1-slot queue | `:fulguris-core` | P0 | done — 2026-12-02 |
| Binary messages: `WEB_MESSAGE_ARRAY_BUFFER` present → chunks as ArrayBuffer — 4-byte BE header length (1–512, < total−4), JSON header, ≤ 32768 bytes payload; total ≤ 33284 bytes | `:fulguris-core` | P0 | done — 2026-12-02 |
| `Prepared.writeTo(OutputStream, BooleanSupplier, IntConsumer)`: refuses the main thread (logs "Stream I/O on Main", returns 0); single-start guard | `:fulguris-core` | P0 | done — 2026-12-02 |
| `Prepared.writeTo` loop: set `awaitingSequence`, `waiting=true`, post `pull`, poll queue 250 ms up to 10 s; timeout → `IOException("Browser download timed out")` | `:fulguris-core` | P0 | done — 2026-12-02 |
| `Prepared.writeTo` end: verify total == `responseLength` (if ≥ 0) and == `expectedLength` (if > 0), else `IOException("Browser download ended before the complete file arrived")` | `:fulguris-core` | P0 | done — 2026-12-02 |
| `Prepared.writeTo` decode/write: Base64-decode (flag 2) — invalid → `IOException("Invalid browser download chunk")`; chunk > 0, ≤ 32768, ≤ remaining length; write + progress callback; interrupt → `InterruptedIOException`; cancel/close → `InterruptedIOException("Browser download was cancelled or its page closed")`; `close()` in finally | `:fulguris-core` | P0 | done — 2026-12-02 |
| `DirectContext` (SW not yet controlling the document): hidden WebView (JS on, same UA as main, cacheMode 2 = LOAD_NO_CACHE, file/content access false, third-party cookies mirror main), own bridge install, `DownloadListener` (any download → close) | `:fulguris-core` (new) | P0 | done — 2026-12-02 |
| `DirectContext` WebViewClient: `onPageFinished` → bootstrap URL finished + document changed → evaluate `scope` command; `onReceivedError` → close; `onRenderProcessGone` → close + true; `shouldInterceptRequest` → `interceptProbe` or `blockedProbe`; `shouldOverrideUrlLoading` → allow only bootstrap URL | `:fulguris-core` | P0 | done — 2026-12-02 |
| `DirectContext.loadDocument(originRoot)`: bootstrap URL = origin + CONTEXT_PATH + id; `CONTEXT_PAGES` stores synthetic HTML (`<title>1DM download</title>`, meta `idm-worker-context`) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `DirectContext.onScope(scope)`: closed/preparing/document mismatch → return; empty scope, URL not starting with scope, or origin mismatch → close; bootstrap URL starts with scope → if bridge not controlled → close, else `preparing=true` + `bridge.prepare(...)`; else if not moved → move + `loadDocument(scope)`; else close; timeout = the 8 s prepare deadline | `:fulguris-core` | P0 | done — 2026-12-02 |
| `destroy()`: `cancelDocument()`, remove document-start script, remove WebMessageListener | `:fulguris-core` | P0 | done — 2026-12-02 |
| Page-side JS `service_worker_download.js` (ours, from the logic): top window only, requires `fetch` + `ReadableStream`; document id = 4 random `Uint32`s joined with `-` | `:fulguris-core` (new asset) | P0 | done — 2026-12-02 |
| Page-side JS `prepare`: ≥ 4 active or id tracked → `fallback`; URL origin must equal `location.origin` AND `href` must equal `e.url` exactly; get SW registration; active worker must equal page controller else `context`; fetch with GET, headers `{PROBE_HEADER: id}`, `credentials:"include"`, `mode:"same-origin"`, `cache:"no-store"`, `redirect:"error"`, abort signal; after fetch: controller still matches, status 200, NOT redirected, final URL == requested URL exactly, body exists — else `fallback`; reader; `Content-Length` digits-only else −1; send `ready` `{id, url, status, redirected, mime, disposition, length}` | `:fulguris-core` (new asset) | P0 | done — 2026-12-02 |
| Page-side JS `scope`: find `meta[name="idm-worker-context"]`, content must == `e.id`, else `scope:""`; send active scope | `:fulguris-core` (new asset) | P0 | done — 2026-12-02 |
| Page-side JS `pull`: entry/reader/busy/sequence checks; `busy=true`; loop: read; done → `chunk {sequence++, end:true, data:""}` + release; slices of `min(offset+32768, length)`; binary → ArrayBuffer (4-byte BE header length + JSON + raw bytes), else base64 via `btoa`; errors → `error` | `:fulguris-core` (new asset) | P0 | done — 2026-12-02 |
| Page-side JS command object: non-writable/non-configurable, dispatches `prepare`/`scope`/`pull`/`release`, ignores wrong-document messages; `hello()`: sends `hello {controlled}` on `controllerchange` + `pageshow`; `pagehide` → release all + `gone` | `:fulguris-core` (new asset) | P0 | done — 2026-12-02 |
| Failure behaviour (must match): any validation failure → close the prepared download and fall back (never a partial file, never a silent success); `writeTo` timeout or length mismatch is an `IOException` surfaced on the download row as the error reason (`DownloadSummary.errorReason`) | `:fulguris-core` + `:feature-downloads` | P0 | done — 2026-12-02: bridge behaviour done (close + fall back + exact IOException messages); surfacing on the download row as errorReason is G1's (DownloadInfo consumption) — 2026-12-03 (downloads-leftovers lane, re-audit R-7): the drain-failure cause is now recorded — both fallback branches in `EngineImpl.runServiceWorker` pass reason `SW_DRAIN_FAILED` to `restartDownload`, so the row carries it during the HTTP fallback (not a network-wait reason, so the gate-pass does not clear it; cleared at publish on success, overwritten by the HTTP reason on HTTP failure); fallback behaviour itself unchanged; proof-gap-downloads-leftovers.md; SwHandoffEngineTest 6/0 |
| `Prepared` download → `DownloadInfo` source for the engine (editor shows it like any other download, SW flag set so the ad-block check is skipped (§9.1) and the blob path is not used) | `:core-engine` | P0 | done — 2026-12-03 (F-HANDOFF plumbing + SW-trigger fix R-1): the Prepared itself is plumbed hand-off → EnqueueRequest → engine (SwPreparedDrain); the engine drains the worker's stream instead of fetching over plain HTTP (SwHandoffEngineTest 5/0; FulgurisBrowserHandoffTest 33/0; NeoStateDownloadEditorTest 29/0). TRIGGER (R-1, this lane): the first download of a worker-served URL now prepares through the bridge — `resolveDownload` + the editor-open path prepare first when the tab's bridge is installed + controlling + same-origin (8 s deadline, fail-fast); the flag is never the gate (proof-gap-sw-trigger.md; FulgurisBrowserHandoffTest 39/0, NeoStateDownloadEditorTest 31/0, MediaSnifferTest 46/0, SwHandoffEngineTest 6/0) |
| SW drain trigger (R-1 fix): the first download of a worker-served URL prepares through the bridge — `resolveDownload` + the editor-open path (`openLinkDownloadEditor`) prepare first when the tab's bridge is installed + controlling + same-origin (bounded by the 8 s prepare deadline, fail-fast when the prepare closes); a failed / timed-out prepare falls back to plain HTTP; the flag is never the gate; links are also marked SW-servable at capture time when the tab's worker can serve them | `:app` + `:feature-browser` | P0 | done — 2026-12-03 (SW-trigger fix): `prepareSwForDownload` + `isWorkerServableUrl` + capture-time `swServable` predicate (proof-gap-sw-trigger.md; FulgurisBrowserHandoffTest 39/0, NeoStateDownloadEditorTest 31/0, MediaSnifferTest 46/0) |
| SW drain trigger, multi-select residual (R-1 follow-up): the Grabber multi-select direct start (`startGrabberDownloads`) prepares per-link at enqueue time through the same `prepareSwForDownload` trigger — a worker-servable link drains through the worker (`swPrepared` + `SERVICE_WORKER` source on the request copy), a non-servable link starts over plain HTTP with no prepare attempted, a failed / timed-out prepare falls back to HTTP; prepares run sequentially (the pending-Prepared slot is single), each bounded by the 8 s prepare deadline; a request the gates drop or displace closes its drain instead of leaking the page-side stream | `:app` | P0 | done — 2026-12-03 (SW multi-select fix): `startGrabberDownloads` prepare-per-link + `NeoState` drain-close on drop/displace (proof-gap-sw-multiselect.md; FulgurisBrowserHandoffTest 46/0, NeoStateDownloadEditorTest 31/0, NeoStateBrowserTest 63/0, StoragePermissionGateTest 13/0) |
| Pending SW Prepared: take-for-URL — a Prepared for a different URL is left pending for its own capture (peek instead of take-and-drop; a discarded Prepared leaks the page-side stream) | `:app` | P1 | done — 2026-12-03 (F-HANDOFF): peekPendingSwPrepared + takePendingSwPreparedFor (FulgurisBrowserHandoffTest 33/0) |
| Debug-logs flag: SW bridge installed on current tab | `:app` `NeoLog` | P0 | done — 2026-12-02 |

## §5 Media detection (sniffer) — Batch F

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Intercept records (§2 step 14): every non-localhost response becomes a resource record via `addResource`, stored per-tab in the resource list | `:feature-browser` `MediaSniffer` | P1 | done — 2026-12-02 |
| Per-tab `ResourceList` (Room-backed for Grabber, in-memory for sheet) | `:feature-browser` (new) | P1 | done — 2026-12-02 (DEVIATION: in-memory, not Room — 1DM's own resourceList is in-memory; see proof-batch-f.md) |
| `handleM3u8Url` gate (a): `responseURL` non-empty AND per-site media capture enabled AND NOT a DDOS-check query param | `:feature-browser` `MediaCapture` (new) | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) |
| `handleM3u8Url` non-GET (b): if "temp disable capture for non-GET" is on and method non-empty → only GET proceeds | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) |
| `handleM3u8Url` small-JSON (c): MIME `text/html` / `text/plain` / `application/json` AND body is "small JSON" AND NOT a translate-API host → scan body for URLs instead (step e) and skip the direct path | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) |
| `handleM3u8Url` URL resolution (d): resolve URL absolute, lowercase, strip query for extension checks | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) |
| `handleM3u8Url` JSON scan (e): `captureUrlsFromSmallJsonResponse(resolvedUrl, topDocUrl, body, headers, isAjax, flags...)` — scans small JSON bodies for embedded URLs (dynamic links) | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) |
| `handleM3u8Url` playlist decision (f): body null OR flag OR body ≤ 10 chars OR URL ends `.m3u8`/`.mpd` OR playlist MIME OR body starts `#EXTM3U` (first 7 chars) → playlist path; else an `Extract` task on the service executor | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) |
| `handleM3u8Url` downloadable path (g): method empty or GET AND downloadable-URL check AND NOT skip flags — playlist MIME → `Connect` task with `setM3u8(body, mime)`; URL ends `.m3u8`/`.mpd` → `Connect` with `setM3u8`; else derive filename; `m9179(pageUrl, filename, mime, atomicBool)` (known media type) — flag set OR filename ends `.ts`/`.m4s` → return (fragments NOT listed; muxed later); else if `m7092(filename, mime, false, !m9157(pageUrl), length)` OR `m9179` → `Connect` task (AJAX flag, no m3u8) | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built the decision tree; Batch F wired the sink) | — 2026-12-03 (F-SCRIPTS, audit Gap 5/7): .ts/.m4s fragments are now filtered before any extension/MIME/hint check (classifyKind), and the step-7 gate is MIME-aware — an extension-less URL with a video/mp4 MIME is listed (MediaSnifferTest 42/0; JsBridgeTest 41/0) |
| Content-length parsed from the header with fallback to the last segment of `Content-Range` | `:feature-browser` | P1 | done — 2026-12-02 (Batch D parseContentLength; the probe's totalBytes is the response truth) |
| Errors never crash the capture (try/catch per call, `printStackTrace`) | `:feature-browser` | P1 | done — 2026-12-02 (Batch D try/catch + Batch F sink try/catch) |
| `Connect` task (service executor): probes the URL (HEAD/GET with the captured headers) and adds it to the captured-links list | `:feature-browser` (new) | P1 | done — 2026-12-02 (MediaProber.probe + MediaSniffer.probeAndAdd) |
| `Extract` task (service executor): parses a non-playlist body for links | `:feature-browser` (new) | P1 | done — 2026-12-02 (MediaProber.extractLinks + onExtractBody) |
| `grabDownloadLink(urls, ints, ...)` / `grabDownloadLinkSM(...)` | `:feature-browser` | P1 | done — 2026-12-02 (grabDownloadLink built; the SM overload was not in the decoded JsBridge surface — see proof-batch-f.md) |
| `getGenericVideoLink(url, ..., AtomicInteger)` | `:feature-browser` | P1 | done — 2026-12-02 |
| `getHttpUrlsFromSmallJsonResponse(json)` → Set; `getExtensions(url)` → regex | `:feature-browser` | P1 | done — 2026-12-02 |
| `isUrlCaptured(url)` | `:feature-browser` | P1 | done — 2026-12-02 |
| `closeBlobStream(id)` | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built; test in JsBridgeTest) |
| `getAdditionalHeadersMapFromJavascriptJsonHeaders(json)` | `:feature-browser` | P1 | done — 2026-12-02 (Batch D built; test in JsBridgeTest; returns a normalised JSON string, not a Map — the sink carries no headers, see proof-batch-f.md) | — 2026-12-03 (F-SCRIPTS, audit Gap 6): the sink DOES carry headers now — handleM3u8Url passes requestHeadersJson through, parseRequestHeadersJson normalises it, and CapturedLink.headers is set on both the media-link and playlist paths (JsBridgeTest 41/0; MediaSnifferTest 42/0) |
| `executeOnService(ICancelable[, boolean, boolean])` | `:feature-browser` | P1 | done — 2026-12-02 (Batch D JsBridge + Batch F sniffer; tests in both) |
| `handleBannerClick(bannerJson)` | `:feature-browser` | P1 | done — 2026-12-02 (JsBridge forwards; sniffer parses url/href/link; tests in JsBridgeTest + MediaSnifferBannerTest) |
| Per-site sniffer: `getCaptureResources()`, `getCacheIFrameUrlsEnabled()` | `:feature-browser` | P1 | done — 2026-12-02 (defaults true; MIGRATION_2_3 flips stored rows) |
| Per-site sniffer: `getAdditionalContentTypesInSniffer()`, `getAdditionalFileExtensionsInSniffer()`, `getAdditionalFileTypeAndContentTypeInSnifferStr(...)` | `:feature-browser` | P1 | done — 2026-12-02 |
| Per-site sniffer: `getAdditionalResourceSniffing()`, `getAdditionalResourceContentTypes()`, `getAdditionalResourceExtensions()` | `:feature-browser` | P1 | done — 2026-12-02 |
| Media sheet fed by all three inputs (HLS/DASH/XHR/SW media appear) | `:app` media sheet | P1 | done — 2026-12-02 (NeoMediaSheet rewired: unified store + Grabber entry + updated copy) |

## §6 Grabber + PageResourceList — Batch F

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Per-tab resource list (`List` + `resourceListLast` snapshot; `addResource` if it has an `fr5` rule context or matches the marker; `clearResourceList(true)` snapshots first; `restoreResourceListFromLastAfterDownloadConfirm`) | `:feature-browser` | P1 | done — 2026-12-02 (Batch B built TabResourceList + snapshot/restore; TabResourceListTest 6/0) |
| `GrabberRepository` over the per-tab `ResourceList` with `GrabberFilterInfo` (min/max duration, min/max size, `isFilterOk`) + `RemoteFile` model (URL, filename, size, duration, resolution, language, type, selected) | `:feature-browser` (new) | P1 | done — 2026-12-02 |
| `GrabberTask` + per-priority executor services (`getExecutorService(int)` synchronized) + `finishGrabIfIdle` + `cancelAllRequests` | `:feature-browser` (new) | P1 | done — 2026-12-02 |
| `getProviderLinkType` + `getUrlLevelBasedOnLevel` + `isValidContentType(int, String)` | `:feature-browser` | P1 | done — 2026-12-02 |
| Sort menu mapping (`getSortIdFromMenuId` / `getSortMenuIdFromId`) | `:app` Grabber screen | P1 | done — 2026-12-02 |
| Filename search with regex + resolution/language tokens | `:app` Grabber screen | P1 | done — 2026-12-03 (gap fix: `lang:xx`/`4k` tokens were dead — no producer set resolution/language; now populated from filename tokens in `refreshFromSniffer`/`add`/Facebook/MEGA + search falls back to filename; GrabberRepositoryTest 25/0, FacebookSourceTest 7/0, MegaSourceTest 7/0) |
| Multi-select + select-all | `:app` Grabber screen | P1 | done — 2026-12-02 |
| Adapter methods (`add`/`addAll`/`getExistingIndex`/`getRealValues`/`getSelectedItems`/`hasLinksForExport`/`replace`/`selectAll`/`setFullFileName`/`setSelectedCount`/`sortList`/`update`; `getSelectedItemCount` / `getSelectedItemSize`) | `:app` Grabber screen | P1 | done — 2026-12-02 |
| "Refresh links" button (re-runs the capture for the current page) | `:app` Grabber screen | P1 | done — 2026-12-02 |
| Export selected (copy links) | `:app` Grabber screen | P1 | done — 2026-12-02 |
| Per-item Download (→ §9) | `:app` Grabber screen | P1 | done — 2026-12-02 (opens the editor / extractor; the §9 hand-off itself is Batch G1) |
| Grabber screen (OUR Compose): list, multi-select, select-all, sort menu, filename search, size/duration filters, refresh links, export-selected, per-item Download | `:app` (new screen) | P1 | done — 2026-12-02 (GrabberScreen.kt) |
| PageResourceList ("all resources" plain list) | `:app` (new screen) | P2 | done — 2026-12-02 (PageResourceListScreen.kt + UX-31 byte preview) |
| Snapshot restore after download confirm (`restoreResourceListFromLastAfterDownloadConfirm`) so the entry is not lost when the intercept consumes it | `:feature-browser` | P1 | done — 2026-12-02 (Batch B built; TabResourceListTest 6/0) |

## §7 Ad-blocker — Batch C

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `AdBlock` facade (tag `1DMAdBlock`, `BLOCKED_DOMAINS_LIST_FILE_NAME = "hosts.txt"`) → `Delegate` singleton with THREE engines: `mBaseEngine`, `mManualEngine`, `mTempEngine` | `:feature-browser` (new) | P0 | done — 2026-12-02 |
| Page-state cache: max 4 states per tab, 64 tabs, LRU `LinkedHashMap` (access-order), `pageStateVersion` atomic | `:feature-browser` | P0 | done — 2026-12-02 |
| Generation counters: `baseEngineLoadGeneration` / `completedBaseEngineLoadGeneration`, `manualEngineLoadGeneration` / `completedManualEngineLoadGeneration`, `cosmeticEngineLoadVersion` — a request always uses the last completed generation | `:feature-browser` | P0 | done — 2026-12-02 |
| `badFilters` set + `manualFiltersExecutor` (single thread) | `:feature-browser` | P0 | done — 2026-12-02 |
| Filter compiler: parse the text lists into OUR OWN binary format (same idea — a compiled binary with file locking — but our own format; do not copy 1DM's binary layout, it was not decoded); staging file (`ab_parsed_filters.tmp` equivalent) using `RandomAccessFile` / `FileChannel` / `FileLock`; compile off the main thread | `:feature-browser` (new) | P0 | done — 2026-12-02 |
| Engine internals note: `i.j12`/`i.et6` (filter-engine internals) read as smali only — implement from observable behaviour; re-read smali when a gap is hit, do not guess (§28.4) | `:feature-browser` | P0 | done — 2026-12-02 |
| Request decision API: `getNetworkResponse` (4 overloads) with 1DM's exact signature shape — `getNetworkResponse(tabId, pageUrl, url, isBlockAd, headers, mainFrame, subdoc, xhrConsumed, method, hint, waiter)` → decision object (allowed / blocked + response / redirect target) | `:feature-browser` | P0 | done — 2026-12-02 |
| `getAjaxResponse` | `:feature-browser` | P0 | done — 2026-12-02 |
| `getDownloadResponse` | `:feature-browser` | P0 | done — 2026-12-02 |
| `getLoadUrlResponse` | `:feature-browser` | P0 | done — 2026-12-02 |
| `getCosmeticsFilters` | `:feature-browser` | P0 | done — 2026-12-02 |
| `isBlockAd` | `:feature-browser` | P0 | done — 2026-12-02 |
| `getUrlSkipTarget` | `:feature-browser` | P0 | done — 2026-12-02 |
| `addWhiteList` / `removeWhiteList` | `:feature-browser` | P0 | done — 2026-12-02 |
| `addBadFilterToManualEngine` | `:feature-browser` | P0 | done — 2026-12-02 |
| `addDomainToManualEngineHosts` / `removeDomainFromManualEngineHosts` | `:feature-browser` | P0 | done — 2026-12-02 |
| `addFilterToTempEngine` | `:feature-browser` | P0 | done — 2026-12-02 |
| `clearPageState` | `:feature-browser` | P0 | done — 2026-12-02 |
| `getCompletedCosmeticEngineLoadVersion` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 1: 1DM filters — `https://www.apps2sd.info/idm/filters.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 2: EasyList — `https://easylist.to/easylist/easylist.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 3: uBlock filters — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 4: AdGuard Base filter — `https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 5: EasyPrivacy — `https://easylist.to/easylist/easyprivacy.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 6: Peter Lowe's list — `https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 7: AakList — `https://raw.githubusercontent.com/reek/anti-adblock-killer/master/anti-adblock-killer-filters.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 8: Adblock Warning Removal List — `https://easylist-downloads.adblockplus.org/antiadblockfilters.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 9: uBlock Unbreak — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 10: AdGuard Mobile Ads — `https://filters.adtidy.org/extension/ublock/filters/11.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 11: uBlock Badware — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badware.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 12: uBlock Privacy — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/privacy.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 13: uBlock Resource abuse — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/resource-abuse.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 14: Online Malicious URL Blocklist — `https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-online.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 15: AdGuard Annoyances — `https://filters.adtidy.org/extension/ublock/filters/14.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 16: Fanboy's Annoyance List — `https://secure.fanboy.co.nz/fanboy-annoyance.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 17: uBlock Annoyances — `https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/annoyances-others.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 18: Easylist Cookie List — `https://secure.fanboy.co.nz/fanboy-cookiemonster.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 19: OISD Abp Full — `https://abp.oisd.nl` | `:feature-browser` | P0 | done — 2026-12-02 |
| Seed list 20: FFAdblock — `https://raw.githubusercontent.com/bogachenko/fuckfuckadblock/master/fuckfuckadblock.txt` | `:feature-browser` | P0 | done — 2026-12-02 |
| List store: Room/SQLite table with exactly 1DM's columns (`uuid`, `enabled`, `name`, `source_type`, `source_url`, `local_path`, `order_id`); list updates download in the background and recompile | `:feature-browser` (new) | P0 | done — 2026-12-02 |
| Migration (`i.hv6`): updates source URLs for legacy UUIDs — UUID21 → AdGuard Windows 13.txt, UUID23 → AdGuard Windows 1.txt, UUID24 → AdGuard 9.txt, UUID28 → uAssets quick-fixes.txt, UUID29 → AdGuard 3.txt, UUID30 → AdGuard 17.txt, UUID33 → AdGuard 4.txt, UUID34 → AdGuard 19.txt — and sets `trusted = 1`; refreshes for UUID3/4/9/10/11/12/13/15/17 | `:feature-browser` | P0 | done — 2026-12-02 |
| Loadurl / URL-skip rule as a first-class rule type (main-frame only): `getLoadUrlResponse(...)` / `getUrlSkipTarget(tabId, url, blocked)` — rules matching a URL at navigation/click time, answered with a redirect to an allowed target (`getUrlSkipResponse`) | `:feature-browser` | P0 | done — 2026-12-02 |
| Cosmetic filters: versioned cache, async resolution per page, cached by (URL, engine version), applied via injected CSS/JS (our own injector); `cacheCosmeticFiltersInfo(pageUrl)` runs on main-frame navigation (§2 step 15) | `:feature-browser` | P0 | done — 2026-12-03 (F-SCRIPTS, audit Gap 4 + host one-liner lane): cache + resolution + injection all live — WebPageClient calls applyCosmeticFilters on fully-loaded onPageFinished when ad-block is on, the adapter delegation is built, AND the host `applyCosmetics` wiring is applied at the FilterEngineAdBlock construction, so production injection is active (FilterEngineAdBlockTest 13/0; CosmeticFiltersTest 6/0; AdBlockFacadeTest 12/0) |
| Cosmetic methods: `resolveCosmeticFiltersInfoAsync(url, callback)`, `applyCosmeticFilters(webView, url)`, `retryInitialCosmeticFilters()`, `resetCosmeticFiltersInfo()` / `resetCosmeticFiltersInfoForStartedUrl(url)`; `cosmeticFilterExecutor` single thread | `:feature-browser` | P0 | done — 2026-12-03 (F-SCRIPTS, audit Gap 4 + host one-liner lane): applyCosmeticFilters has a production caller (WebPageClient onPageFinished), the adapter delegation is built/tested, AND the host one-liner wiring applyCosmetics is applied — injection is live (FilterEngineAdBlockTest 13/0; CosmeticFiltersTest 6/0) |
| AdGuard scriptlet catalog (PUBLIC resources, not APK copies — same public AdGuard filter resources 1DM bundles): `google-analytics_ga.js`, `googletagmanager_gtm.js`, `googlesyndication_adsbygoogle.js`, `doubleclick_instream_ad_status.js`, `google-ima.js`, `amazon_apstag.js`, `ampproject_v0.js`, `disqus_embed.js`, `chartbeat.js`, `outbrain-widget.js`, `scorecardresearch_beacon.js`, `monkeybroker.js`, `nobab.js`, `nofab.js`, `noeval.js`/`noeval-silent.js`, `hd-main.js`, `ligatus_angular-tag.js`, `addthis_widget.js`, `amazon_ads.js`, `html-load.js`, `popads.js`, `popads-dummy.js`, `window.open-defuser.js`; `js_resources.txt` catalog (932,063 bytes in 1DM) | `:feature-browser` | P0 | done — 2026-12-02 |
| `click2load.html` (click-to-load placeholder) | `:feature-browser` | P0 | done — 2026-12-02 |
| `noop.*` stubs (`noop.js`, `noop.txt`, `noop.css`, `noop.html`, `noop-0.1s.mp3`, `noop-0.5s.mp3`, `noop-1s.mp4`, `noopvast02/03/04.xml`, `noopvmap01.xml`, `noop-vmap1.0.xml`) + placeholder images (`1x1.gif`, `2x2.png`, `32x32.png`, `3x2.png`) | `:feature-browser` | P0 | done — 2026-12-02 |
| Catalog model `WebResource$CatalogResource` (fields `kind`, `name`, `dialect`, `functionName`, `scriptlet`, `requiresTrust`, `dependencies`, `aliases`, `code`) | `:feature-browser` | P0 | done — 2026-12-02 |
| Blocking responses: blocked + own response → return it; main-frame → block-page HTML (`getAdBlockMainResponse`) | `:fulguris-core` + `:feature-browser` | P0 | done — 2026-12-02 |
| `notifyAndReturnBlockingResponse(webView, rule, response)` — response = `i.m70("noopframe")` for subdocuments else CORS-wrapped empty `text/plain` (`Utils.getCorsWebResourceResponse(empty, false)`) | `:app` `BrowserScreen` | P0 | done — 2026-12-02 |
| Blocked main-frame → block page with the rule name and an "allow once / whitelist site" action | `:app` | P0 | done — 2026-12-02 |
| Blocked subdocument → no per-item toast (too noisy) but a counter in the site-info panel ("N blocked on this page") + the shield icon state in the omnibox | `:app` | P0 | done — 2026-12-02 |
| Rule name/ID must be shown — never a bare "blocked" | `:app` | P0 | done — 2026-12-02 |
| Manual engine = user-edited hosts/rules; temp engine = session-only rules; `hosts.txt` = blocked-domains list file | `:feature-browser` | P0 | done — 2026-12-02 |
| Per-site state via `isBlockAd(pageUrl)` on every request | `:feature-browser` | P0 | done — 2026-12-02 |
| Settings → Ad-blocker screens (OUR Compose, same function as 1DM's 8 activities: `AdblockerSourceManagementActivity`, `ManualFilterSourceActivity`, `HideElementFilterSourceActivity`, `BadFiltersManagement`, `HostsManagement`, `HostsSourceManagement`, `HostsWhitelistManagement`, `AdblockWhitelistActivity`) — list management with enable/disable per list + update-now, manual rules editor, hosts editor, whitelist editor, bad-filters list, hide-element picker entry | `:app` Settings | P0 | done — 2026-12-02 |
| Existing hostname list (`neodm-blocklist.txt`, ~45 hosts) | `:feature-browser` | P0 | done — 2026-12-02 |

## §8 Popup blocking — Batches C (native) + D (JS)

| Feature | Owner | Priority | Status |
|---|---|---|---|
| JS layer (§3.4): `POPUP_OVERRIDE` document-start script wraps `window.open` AND `frame`/`iframe` contentWindows; `JSInterface.prepareWindowOpen(pageUrl, url, features, isTop)` → token; call original `open`; finally `JSInterface.clearWindowOpen(token)` | `:fulguris-core` (Batch D) | P0 | done — 2026-12-02 |
| Native `onCreateWindow` step (a): `PasswordAutofillManager.onExternalBrowsingContextRequested(webView)` FIRST | `:fulguris-core` | P0 | done — 2026-12-02 |
| Native `onCreateWindow` step (b): `takePopupInfo()` from the `EWebView` (the token recorded by the script) | `:fulguris-core` | P0 | done — 2026-12-02 |
| Native `onCreateWindow` step (c): if `getJavascriptBooleanData(LightningView.DISABLE_NEW_WINDOW)` is true → return **false** (popup refused — no new tab, no window) | `:fulguris-core` | P0 | done — 2026-12-02 |
| Native `onCreateWindow` step (d): else `continuePopupWindow(webView, z2, message, popupInfo)` → `UIController.onCreateWindow(view, url, message, bools)` | `:fulguris-core` | P0 | done — 2026-12-02 |
| One-shot `DISABLE_NEW_WINDOW` flag (set it when the user/site policy says no popups, clear it after the decision — one-shot, not sticky) | `:fulguris-core` | P0 | done — 2026-12-02 |
| `onCloseWindow` → `mUIController.onCloseWindow(mLightningView)` (close the popup tab) | `:fulguris-core` | P0 | done — 2026-12-02 |
| Per-site `popupHandling` (allow / block / ask) + global default BLOCK | `:feature-browser` + `:app` | P0 | done — 2026-12-02 |
| Per-site `getOpenNewWindow()` + global pref | `:feature-browser` | P0 | done — 2026-12-02 |
| Blocked-popup notice (banner/chip in `BrowserScreen`: "Popup blocked — [allow once] [always allow for this site]"); must carry the popup's URL and must not auto-dismiss before the user can read it | `:app` `BrowserScreen` | P0 | done — 2026-12-03 (Gap 13 / R-3 fix; proof-gap-popup-notice.md) |

## §9 Download hand-off — Batch G1

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Entry — full form `(url, userAgent, contentDisposition, mimeType, referer, contentLength, ...)` — the `DownloadListener` form | `:feature-browser` (new) | P0 | done — 2026-12-02 (G1): DownloadInfoBuilder + host resolveDownload; DownloadHandoffTest 16/0 |
| Entry — overlay-player form `onDownloadStartOverlayVideoPlayer(url, userAgent, mime, filename)`: full form with referer from `mLightningView.getReferer(url)`, disposition `""`, length `−1`, overlay flag `true`, additional headers from `mLightningView.getAdditionalHeaders(url)` | `:feature-browser` | P0 | done — 2026-12-02 (G1): host onOverlayVideoPlayerDownload (referer + headers from requestContext, overlay flag) |
| Entry — magnet form `onMagnetDownloadStart(url, ...)`: magnet URIs → full form, overlay `false`, userAgent null | `:feature-browser` | P0 | done — 2026-12-02 (G1): host onMagnetDownloadStart → full form; honest 'torrents not available yet', no enqueue |
| Blob URLs: normalized URL starts `blob:` → `evaluateBlobMetadata(url, callback)` first (evaluates JS against the `__idm_blobs` registry, §3.2) → `lambda$onDownloadStart$4(..., BlobDownloadMetadata)`; else straight to `lambda$onDownloadStart$4(..., null)` | `:feature-browser` | P0 | done — 2026-12-03 (F-HANDOFF): the metadata is now EVALUATED in the hand-off (registry script on the tab's WebView, 3 s budget, unsafe extension refused) + applied to the info (DownloadHandoffTest 21/0; corrects the premature G1 claim — the helpers existed but were never called) |
| All entry paths try/catch → toast the error message | `:feature-browser` | P0 | done — 2026-12-02 (G1): resolveDownload try/catch → toast, never a silent drop |
| Ad-block download check: `onDownloadStartResolved` gets `downloadInfo` from `mLightningView.getDownloadInfo()` — ONLY when there is no SW `Prepared` download | `:feature-browser` | P0 | done — 2026-12-02 (G1): buildDownloadInfo uses the SW Prepared when one exists, else request + requestContext |
| Pre-vetted path: a `DownloadInfo` already exists on the view → create an `i.m70` resource with a download-flagged `fr5` context, call `restoreResourceListFromLastAfterDownloadConfirm(m70)`, and run the work DIRECTLY (ad-block check SKIPPED for pre-vetted DownloadInfos) | `:feature-browser` | P0 | done — 2026-12-03 (F-HANDOFF): the snapshot restore is now CALLED after the download is confirmed — guarded (only when the tap's navigation cleared the list), in resolveDownload + resolveRefreshCapture (TabResourceListTest 10/0; corrects the premature G1 claim — the restore existed but was never called) |
| Ad-block check AsyncTask (`IDMDownloadListener$3`): background → `mAdBlock.getDownloadResponse(true, tabId, refererOrUrl, url, isBlockAd(page))`; on success → `restoreResourceListFromLastAfterDownloadConfirm(m70)` | `:feature-browser` | P0 | done — 2026-12-02 (G1): getDownloadResponse on Dispatchers.Default |
| Blocked + pref `m9176(2)` → SnackBar (string 2131955524 formatted with 2131951674, action 2131952507, 3000 ms) — the "download blocked" notice | `:feature-browser` + `:app` | P0 | done — 2026-12-03 (F-HANDOFF): + the m9176(2) pref gate — EngineSettings.showBlockedDownloadNotice (default ON), Settings toggle, snackbar silent when OFF (NeoStateDownloadEditorTest 29/0) |
| Blocked → close the SW `Prepared` download | `:feature-browser` | P0 | done — 2026-12-02 (G1): Blocked/Redirect/exception all close the Prepared |
| Exception in the check task → close `Prepared` + toast | `:feature-browser` | P0 | done — 2026-12-02 (G1): exception → close Prepared + toast 'Could not check the download link' |
| Null or NOT blocked → run the runnable (proceed) | `:feature-browser` | P0 | done — 2026-12-02 (G1): Allowed → DownloadInfo + skip decision |
| `DownloadInfo` builder chain: `setUri`, `setReferer`, `setContentType`, `setType`, `setUserAgent`, `setLength`, `setRefererOriginal` | `:feature-browser` + `:core-data` | P0 | done — 2026-12-02 (G1): DownloadInfoBuilder chain → BrowserDownloadInfo |
| Magnet parse: `add_torrent_params.parse_magnet_uri(url, error_code)`; success (`error.value() == 0`) → `getName()`, create `Torrent`, `setHash(i.yj3.from(add_torrent_params))`, `setSequential(...)`, `setTorrent(...)`; trackers from `add_torrent_params.get_trackers()` (`string_vector`, iterated) | `:feature-browser` | P3 | not started (torrent plan only) |
| Two `showAddDialog` call sites: with SW `Prepared` (SW path) and without (normal path) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): openEditor from the SW path and the normal path (both via host.openEditor) |
| Blob/data-URI saving: `saveBlobOrDataUri(DownloadInfo, boolean, String, Prepared)`, `saveDataUri(DownloadInfo, boolean)` | `:feature-browser` + `:feature-downloads` | P0 | done — 2026-12-02 (G1): blob → onConfirmBlobDownload (spec 021 A-17 JS-bridge read); data: → BlobDownload.decodeDataUrl; G1 added the metadata helpers + retain/release |
| Blob metadata helpers: `buildBlobMetadataScript(url)`, `parseBlobMetadataResult(json)` → `BlobDownloadMetadata`, `resolveBlobContentLength(length, metadata)`, `resolveBlobMimeType(mime, metadata)`, `resolveBlobMetadataFileName(metadata, fallback)`, `isSafeBlobExtension(ext)`, `getDataUriMimeType(dataUri)`, `releaseBlobCacheEntry(url, token, remove)` | `:feature-browser` | P0 | done — 2026-12-02 (G1): DownloadHandoff — build/parseBlobMetadataScript, resolveBlob*, isSafeBlobExtension, getDataUriMimeType, retain/release scripts |
| System DownloadManager option: `applySystemDownloadManagerSelection(DownloadInfo, boolean)` + `configureSystemDownloadManagerCheckbox(CheckBox, DownloadInfo, int, boolean)` — "use Android system downloader" for eligible direct files | `:feature-downloads` | P0 | done — 2026-12-02 (G1): system-downloader checkbox in the editor → EnqueueRequest.systemDownload → row systemDownload |
| `sendBroadCast(DownloadInfo)` — broadcasts the new download (download list / service picks it up) | `:feature-browser` | P0 | done — 2026-12-02 (G1): no broadcast needed in-process — enqueue → the row appears via the engine's observeAll Flow (same effect, no fake row) |
| Skip decision: `needsSpecialHandling` = URI starts `blob:` OR `data:` OR a SW `Prepared` exists → always the dialog path | `:feature-downloads` + `:feature-browser` | P0 | done — 2026-12-02 (G1): decideSkipEditor — blob/data-URI/SW always ShowEditor |
| Skip decision: otherwise per-site `WebsiteSettingsInfo` for `downloadInfo.getRefererAnyForRefresh()` → `getSkipDownloadEditorOnBrowserDownload()`: `1` = skip, `0` = show, unset → global pref `w53.f12954` | `:feature-downloads` + `:feature-browser` | P0 | done — 2026-12-02 (G1): decideSkipEditor — per-site Room Boolean (true→skip, false→unset) → global pref skipDownloadEditorGlobal |
| Skip path: if skip → `IDMDownloadListener$13` (AsyncTask on the loading-overlay subject) — direct start, no dialog | `:feature-downloads` | P0 | done — 2026-12-02 (G1): DirectStart → state.directStartDownload (still through the warn-before-data gates) |
| Editor: filename field + folder field with history dropdown (folder history, popup with theme drawable) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): editor folder field + folder-history chips + two saved folders |
| Editor: `FolderPicker` activity (type 140, requestCode 123) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): SAF OpenDocumentTree picker (no separate activity — single-activity Compose; persistable URI permission) |
| Editor: folder toggle switching the folder between `prefs.m9133()` and `prefs.m9121(true)` and recomputing the displayed filename (`i.oj7.m7195(activity, folder, type, isHidden)`) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): primary/secondary folder chips; switching recomputes the name when the user has not edited it |
| Editor: "hidden" toggle (`downloadInfo.setHidden(z)`, disables the filename field + hides icons when hidden) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): hidden toggle; disables the filename field when hidden |
| Editor: expandable section (LinearLayout visibility toggle) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): 'More options' expandable section (parts, A/V links, referer) |
| Editor: "check URL" button (`i.oj7.m7061(activity, text, false)` → success/failure toasts) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): Check URL → probeDownloadUrl → 'Link is reachable' / 'Link could not be reached' |
| Editor: paste/open action (`i.oj7.m6924`) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): Paste (clipboard → URL field) + Open (openUrl + close) |
| Editor: share/copy action (`i.oj7.m6927(activity, uri, type, contentType, refererAny, cookies, userAgent, additionalHeadersMap, string, type==3)`) | `:feature-downloads` | P0 | done — 2026-12-03 (F-HANDOFF): Share/Copy now send the full link info (filename + URL + audio leg + referrer, never cookies/auth) via NeoState.shareEditorLink/copyEditorLink (DownloadHandoffTest 21/0; NeoStateDownloadEditorTest 29/0) |
| Editor: on dismiss for torrents — if a flag is set and the torrent file exists and is not in the DB → delete the torrent file | `:feature-downloads` | P3 | not started (torrent plan only) |
| Editor: on cancel → `idm.internet.download.manager.a.ۦۘ¨(...)` | `:feature-downloads` | P0 | done — 2026-12-02 (G1): closeDownloadEditor fires onDownloadEditorClosed → releases the retained blob |
| Editor: the start action → `idm.internet.download.manager.a.ۦۘ¢(...)` | `:feature-downloads` | P0 | done — 2026-12-03 (F-HANDOFF): Start now carries the captured session — tab UA (not the global) + Content-Disposition (listener's, engine filename fallback) + session cookie + page headers + SW drain (SwHandoffEngineTest 5/0; NeoStateDownloadEditorTest 29/0) |
| Editor: if the dialog is for a blob → evaluate JS `window.__idm_blobs.retain(uri, token)` (retain the blob while the dialog is open; release on dismiss) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): openEditor retains the blob (owner 'download-editor'); onDownloadEditorClosed releases it |
| Editor: dialog shown via `view.postDelayed(..., 10 ms)` | `:feature-downloads` | P0 | done — 2026-12-02 (G1): openEditor delay(10) before opening the editor |
| Standalone editor: `Downloader` activity (`showAddDialog(DownloadInfo, List, String, boolean)`, `onCreate`/`onNewIntent`/`onFinish`/`onFilesLoaded`) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): no separate activity — single-activity Compose; the AddDownloadSheet route is the standalone editor surface |
| Standalone editor: `DownloaderForSkipEditor` — the separate activity for the skip-editor path | `:feature-downloads` | P0 | done — 2026-12-02 (G1): no separate activity — the skip path is a direct start with no editor surface at all |
| No-silent-gate rule (hard, P0): Start → (warn dialog if mobile data + pref on) → editor (or direct start if skip) → `DownloadInfo` → engine enqueue → row visible in Downloads with a state; every step logs to `NeoLog` | `:app` + `:feature-downloads` + `:core-engine` | P0 | done — 2026-12-02 (G1): hardened — NeoLog at every step, toast on every failure, warn dialog kept, row visible via observeAll |
| Error surfacing: any exception in the hand-off → toast the message AND write the row with `DownloadSummary.errorReason` (spec 023) — never a silent nothing | `:feature-downloads` + `:core-engine` | P0 | done — 2026-12-02 (G1): Batch E partial #1 CLOSED — toast + DownloadSummary.errorReason on the row (RowUi.errorReason + 'Link expired' state) |
| Warn-before-data dialog (spec 023 B-01 fix) — KEPT (deliberate divergence from 1DM; 1DM has no such gate) | `:app` `NeoDmApp` + `NeoState` | P0 | done — keep |

## §10 Expired-link refresh — Batch G1

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `refererAnyForRefresh` stored on the download (referer → `refererOriginal` → `referer` fallback) | `:core-data` + `:core-engine` | P0 | done — 2026-12-02 (G1): DownloadHandoff.refererAnyForRefresh computed helper (referer → refererOriginal → referrer); entity already stores both, no migration |
| Expired-link detection: HTTP 403/404/410 on resume, or a stale signed URL | `:core-engine` + `:feature-downloads` | P0 | done — 2026-12-02 (G1): pre-existing engine detection (403/404/410 → LINK_EXPIRED); G1 wired the refresh around it and verified the row state |
| "Refresh link" row action: open referer in a new tab with `DownloadInfo` attached; re-capture → editor pre-filled (old folder/filename, NEW URL); confirm replaces URL on the same row and resumes it (same row, same ID — not a new download) | `:feature-downloads` + `:app` + `:feature-browser` | P0 | done — 2026-12-03 (F-1 fix lane, proof-gap-refresh-sw-drain.md): the refresh path prepares through the same `prepareSwForDownload` trigger and carries the drain through BOTH outcomes — AUTO via `CapturedDownload.swPrepared` → `RefreshedLink.swPrepared` → engine `swDrains`, MANUAL via `buildRefreshInfo` → editor (confirm hands it to the engine through `replaceUrlAndResume` + `attachSwDrain`, dismiss closes it); the attachment reports the old row's SW source; the referer tab stays open while the drain is live (`RefreshSwDrain` closes it when the drain ends — closing it at capture time destroyed the bridge and killed the stream). FulgurisBrowserHandoffTest 51/0, SwHandoffEngineTest 7/0, NeoStateDownloadEditorTest 33/0, BrowserRefreshCoordinatorTest 12/0, DownloadRefreshTest 7/0, LinkRefreshFlowTest 11/0, DownloadCommandsTest 39/0 |
| "Link expired" row state (distinct from generic failure) | `:feature-downloads` | P0 | done — 2026-12-02 (G1): RowUi.linkExpired + 'Link expired' row state + Refresh link button in the v2 list |
| Launch-intent path: an intent carrying a `DownloadInfo` list (parcelable extra) opens one tab per item at position 0 with the DownloadInfo attached (for batch refresh / boot restore) | `:app` | P0 | done — 2026-12-03 (F-HANDOFF batch plumbing + this lane's MainActivity reader hook: pendingRefreshDownloadIds state var, parseBatch in handleExpiredLinkIntent, openRefreshTabsForBatch in LaunchedEffect(pendingBrowserUrl) with the single branch kept as fallback; proof-gap-handoff-hook.md; LinkExpiredNotifierTest 5/0, BrowserRefreshCoordinatorTest 11/0, BUILD SUCCESSFUL) — 2026-12-03 (downloads-leftovers lane, re-audit R-6): `notifyBatch` now has direct tests — a batch of 3 posts ONE notification (id = first id, all ids in the tap intent), a single posts the single notification, non-`REFRESHING_LINK` rows are filtered, unknown/empty posts nothing, a second call dedups; minimal `FakeDownloadRepository` + `FakeDownloadEngine` in the test; proof-gap-downloads-leftovers.md; LinkExpiredNotifierTest 10/0 |
| `LinkRefreshFlow` end-to-end wiring verified | `:feature-browser` | P0 | done — 2026-12-02 (G1): AppModule binds browser = BrowserRefreshCoordinator; BrowserRefreshCoordinatorTest 8/0 (auto capture, cancel, tab-closed, manual session) |

## §11 Resume after kill / boot + scheduler — Batch G2

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `BOOT_COMPLETED` receiver + "smart download" pref (`idm_pref_smart_download`, default ON — resume interrupted downloads after boot/kill) | `:app` | P0 | done — 2026-12-02 (G2): BootHandler smart-resume seam + `smartDownload` pref (default ON) + Settings toggle; SmartResumeTest 4/0 |
| Reconcile-on-start (re-queue interrupted downloads with same row ID + byte count) | `:core-engine` | P0 | done — 2026-12-02 (G2): `resumeInterruptedAfterKill` re-queues KILLED_RUNNING rows PAUSED→QUEUED (same id + byte count), gated on `smartDownload`; SmartResumeTest 4/0 |
| Service `onCreate` ordering: init app → foreground setup → register receivers → load/resume routine (creates service callback, `BrowserApp.initApp`, foreground setup, creates listeners, registers two broadcast receivers via `ContextCompat.registerReceiver`) | `:app` + `:core-engine` | P0 | done — 2026-12-02 (G2): DownloadService reworked (init → foreground → receivers → load/resume via `awaitReady`); DownloadServiceIntentTest 22/0 |
| Service lifecycle: `onStartCommand`, `onTaskRemoved`, `onTrimMemory`, `onDestroy`, `onBind` | `:app` + `:core-engine` | P0 | done — 2026-12-02 (G2): onStartCommand dispatches the command protocol; onTaskRemoved + onTrimMemory pause-all + stop; onDestroy unregisters receivers |
| Service command protocol (internal enum, same semantics as 1DM's intent actions): `action_auto_download`, `action_force_download_list`, `action_download_list`, `ACTION_MERGE_FILES`, `action_pause`, `action_download`, `action_userscript_download`, `action_force_download`, `action_delete_list`, `action_torrent_apply_change`, `ACTION_REMOVE_NON_RUNNING_TORRENTS`, `ACTION_REMOVE_FILENAME_FROM_CACHE`, `ACTION_DOWNLOAD_ROW_INSERTED`, `action_system_download_complete` | `:core-engine` | P0 | done — 2026-12-02 (G2): DownloadServiceCommand (14 actions) + dispatcher; DownloadServiceCommandTest 14/0 |
| `SystemDownloadCompleteReceiver` (`android.intent.action.DOWNLOAD_COMPLETE`) | `:app` | P0 | done — 2026-12-02 (G2): system DOWNLOAD_COMPLETE receiver in the service + dispatcher resolution by systemDownloadId; DownloadServiceIntentTest 22/0 |
| Media/battery receivers: `MEDIA_MOUNTED` / `MEDIA_REMOVED` / `MEDIA_EJECT` (pause/resume downloads on the removed volume) + `BATTERY_CHANGED` (pause when the battery saver threshold is hit, if the pref is on) | `:app` + `:core-engine` | P1 | done — 2026-12-02 (G2): MEDIA_MOUNTED/REMOVED/EJECT (pause on remove, resume-if-space on mount) + BATTERY_CHANGED via PowerManager.isPowerSaveMode + `pauseOnBatterySaver` pref |
| Clipboard capture (listener `onPrimaryClipChanged` + pref, default OFF) | `:app` | P2 | done — 2026-12-02 (G2): foreground OnPrimaryClipChangedListener (register onResume, unregister onPause) + `clipboardCapture` pref (default OFF) + Settings toggle |
| Cached thread pool executor + static state: `ConcurrentHashMap` of active downloads, main-thread `Handler`, atomic flags/longs for session totals | `:core-engine` | P0 | done — 2026-12-02 (G2): NeoDM equivalent — coroutine dispatchers + `ConcurrentHashMap` worker/segment/refresh registries in EngineImpl; no literal static pool (state lives in Room + supervisor) |
| Scheduler fields (exact): `alarmClock`, `downLimit`, `enabled`, `notificationDisabled`, `retryCount`, `ringtone`, `sound`, `speedLimitEnabled`, `start`, `stop`, `vibration`, `wifi`, `wifiOff`, `wifiOn` | `:core-engine` + `:core-data` + `:feature-downloads` | P0 | done — 2026-12-02 (G2): DownloadScheduleEntity carries the exact fields; evaluator + runner + notification params |
| Scheduler behaviour: starts/stops at the set times, optionally only on Wi-Fi, with its own speed limit and retry count, can sound/vibrate/ring on completion; use `SCHEDULE_EXACT_ALARM` via `AlarmManager` | `:core-engine` + `:feature-downloads` | P0 | done — 2026-12-02 (G2): DownloadScheduleRunner (window open/close, Wi-Fi gate, per-schedule limit, completion sound/vibration) + DownloadScheduleEvaluator; RunnerTest 9/0 + EvaluatorTest 8/0 |
| Retry model: `retries` / `maxRetries` / `retriedInSession` (retry in-session vs across sessions) + `Resume` object + `useDBResume` + `useReferer` + `retry` flags | `:core-engine` + `:core-data` | P0 | done — 2026-12-02 (G2): per-download maxRetries cap in retryDelayMs + retriedInSession (cleared at engine start) + persisted Resume + useDBResume + useReferer |
| aspsine engine library (`DownloadInfo`, `DownloadManager`, `Scheduler`, `ThreadInfo`, `db`, `core/DataUsageInfo`, `WebsiteSettingsInfo`, `BannerInfo`, `StringPair`, `AdblockerListSource`, `DomainPartLimit`) — NOT ported; NeoDM's `:core-engine` stays | `:core-engine` | — | not built — §27 decision |

## §12 Tabs — Batch H

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `TabsManager.newTab(activity, position, url, isIncognito, downloadInfo, bundle, desktopMode, i3, i4)` (9-arg, synchronized): tab id = `position` if > 0 else `Utils.getNextTabId()`; creates `LightningView(tabId, i4, activity, url, isIncognito, mWClient, downloadInfo, mBrowserPresenter, bundle, desktopMode)` | `:fulguris-core` | P1 | partial — 2026-12-02 (H): newTabAt + clampTabInsertIndex added; the 9-arg Lightning signature is not ported (NeoDM TabsManager API differs) |
| Insert at explicit index `i3`: if `i3 < 0` or `i3 >= size` → append, else insert at `i3` | `:fulguris-core` | P1 | done — 2026-12-02 (H) — 2026-12-03 audit A8: `newTab(initializer, NewTabPosition)` now resolves the enum to an explicit index and inserts via `newTabAt` — one insertion path, one clamp rule; `newTabAt` is the single insertion primitive (TabsManager, TabInsertIndexTest 5/0) |
| New-tab placement: link-click / `window.open` / "open in new tab" opens at `indexOfCurrentTab() + 1` (next to the parent) — NOT appended at the end; append only when there is no current tab | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) |
| Some flows open at `indexOfCurrentTab()` exactly (not +1) | `:fulguris-core` + `:app` | P1 | n/a — FEATURE_MAP §12 names no exact-current flow: it states only that "some flows" open at `indexOfCurrentTab()` exactly, without naming any (FEATURE_MAP.md:369); the claim "no NeoDM flow needs it" is therefore unverifiable from the map. No behaviour evidence of a wrong placement exists (refresh opens at START_OF_TAB_LIST — an explicit placement choice, not exact-current). Re-open only if a decompile follow-up names the flows (re-audit R4, 2026-12-03) |
| Tab-id allocation / tab-view construction failure: non-cancelable error dialog (title 2131954984, content = error message + exception class + string 2131954742, positive 2131952149) whose dismiss listener closes the browser if zero tabs remain | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) — 2026-12-03 audit A6/A7: dialog now fires on restore/duplicate/import/recover/initialize paths (wrapped, via `host.onTabCreateFailed`) and carries the exception detail (`formatTabCreateFailureDetail`, message + class) rendered as a second dialog line (TabCreateFailureTest 4/0, NeoStateBrowserTest +1 A7 test) |
| Restore: `restoreState`, `restoreLostTabs` (when pref `f12924` is on), `restoreIncognitoSavedTabs` | `:core-data` `TabStore` + `:fulguris-core` | P1 | partial — 2026-12-02 (H): restore works via RECENT_TAB_INDICES + the restoreTabsOnStartup toggle; incognito tabs are never restored (by design, pinned by test) |
| Last tab id persisted in `SharedPreferences` under keys `blotab` (normal) / `blotabig` (incognito) — ours, same semantics: one key per mode | `:core-data` | P1 | partial — 2026-12-02 (H): restore via RECENT_TAB_INDICES (equivalent); no separate blotab/blotabig keys |
| Tab URLs stored as `StringPair` lists | `:core-data` | P1 | partial — 2026-12-02 (H): URLs persist as PersistedTab records (url + title + scroll), richer than 1DM's StringPair |
| Single-tab restore reuses the existing tab when the URL matches | `:core-data` `TabStore` + `:fulguris-core` | P1 | done — 2026-12-02 (H) |
| Incognito tab URLs live in the DB table `incognito_browser_tab_urls` (equivalent), DELETED after restore | `:core-data` | P1 | not started — deliberate divergence: incognito URLs are never persisted in NeoDM (pinned by test); there is no table to delete from |
| `restoreLostTabs` pref (default ON) | `:feature-browser` | P1 | done — 2026-12-02 (H) |
| `removeTab(int)` is synchronized | `:fulguris-core` | P1 | done — 2026-12-02 (H) |
| Closed-tab restore (full URL + scroll/title; "Reopen closed tab" menu + undo SnackBar on close) | `:core-data` + `:app` | P1 | done — 2026-12-02 (H): verified existing (spec 022 E-5); blank tabs never enter Recently closed |
| `TabNumberChangedListener` equivalent (tab count updates on every add/remove) | `:app` | P1 | done — 2026-12-02 (H): verified existing |
| Pop-up tab creation failure surfaces the tab-create failure dialog (audit R3, 2026-12-03): `openPopupTab` no longer returns false silently — a throw while creating the pop-up tab logs the failure and shows the same A6/A7 `showTabCreateFailed` dialog as `openTab`/`openTabInBackground` (message + exception class via `formatTabCreateFailureDetail`); injectable `popupTabFactory` seam for tests | `:app` | P2 | done — 2026-12-03 (PopupTabFailureTest 2/0) |

## §13 Renderer crash — Batch H

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Log tags: `"Killed but recovered"` + `"WebViewCrash-"` | `:fulguris-core` | P1 | done — 2026-12-03 (audit B4): `WebPageTab.onRenderProcessGone` logs `FulgurisLog.tag("WebViewCrash-$id").e(...)` when crashed, `FulgurisLog.tag("Killed but recovered").i(...)` when killed (WebPageTabRenderProcessGoneTest 3/0) |
| Get the tab's `EWebView`; if null → return `false` | `:fulguris-core` | P1 | done — 2026-12-03 (audit B3): `onRenderProcessGone` returns false when the view or the tab's `webView` is null, before the stale-view silent-destroy branch (WebPageTabRenderProcessGoneTest 3/0) |
| Gone-view-is-not-current branch (destroy silently, return true, no card) | `:fulguris-core` | P1 | done — 2026-12-02 (H) |
| Save URL + title + scroll positions + `isLazyLoad()` before destroying the renderer (URL = `EWebView.getCurrentOrPreviousUrl()`; empty or `about:blank` → fall back to `mWebViewUrl`, normalized; scroll positions copied into a new `HashMap`); then `destroyRendererWebView(webView)` | `:fulguris-core` | P1 | partial — 2026-12-02 (H): URL + title + scroll saved via getModel()/webViewState(); isLazyLoad has no NeoDM equivalent (no lazy-load concept) |
| `didCrash()` branch: killed (not crashed) + empty/about:blank URL → the "Killed and removed" path (silent remove); otherwise the crash dialog path | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) |
| Per-tab retry tracking (`ConcurrentHashMap<tabId, count>`, threshold 3 → no Reload, only Close) | `:fulguris-core` | P1 | done — 2026-12-02 (H) |
| On retry: background task removes the tab id from the retry map AND executes `delete from browser_tab_urls where tab_id = ?` (equivalent in `TabStore`) so a crash-loop URL is never restored | `:core-data` `TabStore` | P1 | partial — 2026-12-02 (H): the crashed tab is omitted from the session file via excludeFromSession (the session file IS the live restore source); no TabStore row deletion exists |
| Dialog actions: reload/retry, close the tab (`browserPresenter.deleteTab(mLightningView)`), close the browser (`MainActivity.deleteSavedTabs = true; browserPresenter.closeBrowser(false, !deleteSavedTabs); browserPresenter.closeOtherBrowser()`) | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) — 2026-12-03 audit A1: close-browser now deletes the saved tabs before finishing (`TabsManager.deleteSavedTabs()` + `discardSavedTabs` flag that no later save can undo; `host.closeBrowser()` calls it before `finish()`); `MainActivity` holds no tab persistence so no change was needed there (DeleteSavedTabsTest 1/0, CloseBrowserDeletesTabsTest 1/0) |
| One-card guard (`isCrashDialogShowing` atomic, cleared on dismiss) | `:app` | P1 | done — 2026-12-02 (H) |
| "Aw, Snap!" `CrashedTabCard` + Reload, no auto-reload (spec 023 B-04) | `:app` `BrowserScreen` | P1 | done — keep (spec 023 B-04); extended in H (Close tab / Close browser) |
| "Close browser" action in the card overflow | `:app` | P1 | done — 2026-12-02 (H): the action exists as a card button, not an overflow menu (OUR card layout) |
| Per-load crash marker re-arm (audit R1, 2026-12-03): the `SafeMode` marker is written once at process start AND re-armed on every new main-frame navigation of the current tab (`FulgurisBrowserHost.onPageStarted` → `SafeMode.rearmMarker()`), and cleared on every `onPageFinished` — so a process death mid-load AFTER the first page finish still flags the next start (`lastStartCrashed == true`) and the crashing URL is dropped instead of restored into a crash loop; file format and `CRASH_THRESHOLD`/Safe Mode behaviour unchanged | `:core-runtime` + `:app` | P1 | done — 2026-12-03 (SafeModeTest 16/0 incl. 3 new re-arm tests; CrashLoopRearmTest 2/0 — crash after the first finish flags the next start, rearm+finish reads clean) |
| Fail-open guards on every WebViewClient/WebChromeClient callback (audit R2, 2026-12-03): `onPageStarted`, `onPageFinished`, `shouldOverrideUrlLoading`, `onReceivedSslError`, `onRenderProcessGone`, `onJsAlert`/`onJsConfirm`/`onJsPrompt`/`onJsBeforeUnload`, `onGeolocationPermissionsShowPrompt`, `onPermissionRequest`, `onCreateWindow`, `onShowFileChooser` and the remaining overrides are wrapped in `try/catch (Throwable)` (same pattern as the intercept guard) — log + return the safe default (false/null/no-op; `onPageFinished` still runs its finish bookkeeping or explicitly skips it safely; JS dialogs fall back to WebView's own default dialog; permission/geolocation fail closed with deny); no global uncaught-exception handler | `:fulguris-core` | P2 | done — 2026-12-03 (WebViewCallbackGuardTest 11/0 — a throwing delegate in each guarded callback does not propagate) |

## §14 SSL errors — Batch H

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Cancel-first order (`handler.cancel()` BEFORE any dialog is built) | `:fulguris-core` | P1 | done — 2026-12-02 (H) |
| Per-tab `SslState` (type + error + URL), shown in site-info / omnibox lock | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) |
| Error details extracted via `i.x73` (certificate/error list); the message is built with `" - "` separators | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) |
| Dialog with three outcomes: proceed anyway (calls `handler.proceed()`), stay (leaves cancelled), and "always ignore for this site" (sets the per-site `ignoreSSLErrors` flag) | `:app` (SSL interstitial) | P1 | done — 2026-12-02 (H) |
| Remembered decision → proceed without re-asking (second `handler.proceed()` path in the dialog's lambdas) | `:app` | P1 | done — 2026-12-02 (H) |
| Per-site `ignoreSSLErrors` flag (only after explicit user choice, never by default) | `:feature-browser` | P1 | done — 2026-12-02 (H) |
| Per-site `ignoreSSLErrors` is revocable from the site-info sheet (SSL row shows the current state; turning it off clears the flag, so the next SSL error asks again instead of being ignored) | `:app` | P1 | done — 2026-12-03 |
| Per-site `getHttpsEverywhere()` flag | `:feature-browser` | P1 | done — 2026-12-03 (F-BROWSER-SETTINGS, audit B2; re-audit R5/G-4 doc correction): the pipeline DOES consult it — `WebPageClient.kt:357-359` passes `httpsEverywhereForPage = { pageUrl -> domainSettings.httpsEverywhere(hostOf(pageUrl) ?: "") }` into the pipeline (step-6 hook, `RequestPipeline.kt:219`). The 2026-12-02 "no pipeline step consults it" note is superseded. |
| Stranded-tab rule (spec 023 B-02: answer "no" closes back to opener / fresh home tab) | `:app` | P1 | done — keep (spec 023 B-02) |
| One-time SSL bypass is spent on a successful load (audit D2, 2026-12-03): a reload that succeeds without the error re-firing removes the `sslBypassOnce` entry, so a later genuine cert failure asks again instead of auto-proceeding | `:fulguris-core` | P1 | done — 2026-12-03 (`WebPageClient.settleSslStateAfterLoad` on the fully-loaded path; dedicated test SslBypassSettleTest 3/0 — bypass spent on clean finish, second error asks again) |
| `sslErrorUrls` is cleaned up when the URL's SSL state resolves / the tab closes (audit D3, 2026-12-03): a fixed cert drops the entry and restores `SslState.Valid`; tab destroy clears `sslErrorUrls`, `sslBypassOnce`, and the per-load flag | `:fulguris-core` | P1 | done — 2026-12-03 (`WebPageClient.clearSslErrorState` from `WebPageTab.destroyWebView`; dedicated test SslBypassSettleTest 3/0 — fixed-cert cleanup + destroy cleanup) |

## §15 Permissions — Batch H

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Three-state per-site model (0 deny / 1 allow / 2 ask) for location, camera, microphone | `:feature-browser` | P1 | done — 2026-12-02 (H) |
| Deny-silently + blocked message (code 7) for 0 | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H) |
| OS permission request then callback for 2 (`callback.invoke(origin, true, false)` on grant; deny → `callback.invoke(origin, false, false)` + blocked message) | `:fulguris-core` | P1 | done — 2026-12-02 (H) |
| Non-cancelable, non-auto-dismiss dialog (site name in title, multi-choice, positive/negative/neutral, persists choice) | `:app` | P1 | partial — 2026-12-02 (H): the dialog exists with multi-choice + persist; it IS dismissible (dismiss = NeverAllow) where 1DM's is non-cancelable — deliberate divergence |
| Transient per-host map (session-only overrides; value 1 = deny, 2 = ask the OS permission) | `:feature-browser` | P1 | done — 2026-12-02 (H) |
| `onPermissionRequest` delegates to super after the same per-site gating (`getCameraAccess(incognito)`, `getMicrophoneAccess(incognito)`) | `:fulguris-core` | P1 | done — 2026-12-02 (H): gating via the host consult (stored + session); the forward target is the host, not super — NeoDM architecture |
| JS alert/confirm as dialogs (AtomicBoolean + JsResult) | `:fulguris-core` + `:app` | P1 | done — 2026-12-02 (H): verified existing (spec 021 A-14) — 2026-12-03 audit C1: single-slot `pendingJsResult` replaced by `PendingPromptQueue<PendingJsDialog>` — second dialogs wait in order instead of clobbering the first (PendingPromptQueueTest 4/0, JsDialogQueueTest 1/0) |
| File chooser + camera capture (`FileChooserCameraActivity` equivalent — OUR Compose/file-picker flow) | `:app` | P1 | done — 2026-12-02 (H) |
| WebRTC leak protection (per-site `blockWebRTCLeak`, `RTCPeerConnection` guard — see §16.3) | `:fulguris-core` + `:feature-browser` | P1 | partial — 2026-12-02 (H): accessor + decision function + test done — 2026-12-03 (F-SCRIPTS, audit A3/L-5): the guard injection IS built — WEBRTC_GUARD_SCRIPT in every combined document-start script (bridge isWebRtcLeakProtectionEnabled gate; RTCPeerConnection + webkit/moz prefixes replaced with a SecurityError-throwing constructor when the per-site flag is on) + per-site "Block WebRTC leaks" toggle in the site-info sheet (Node smoke 11/11; DocumentStartScriptsTest 19/0; JsBridgeTest 41/0; SiteInfoSheetWebRtcTest 3/0). — 2026-12-03 (host one-liner lane): the toggle now reloads the tab immediately — `blockWebRTCLeak` added to the `onSiteSettingsChanged` reload condition in FulgurisBrowserHost (SiteInfoSheetWebRtcTest 3/0; SiteInfoSheetSslTest 3/0; BrowserPrefsSiteSettingsTest 4/0). The player side stays Batch I (line 475 not started) |
| Per-site `getAllowOpenExternalApp()` + `getAskOpenTab()` | `:feature-browser` | P1 | done — 2026-12-02 (H) — 2026-12-03 audit C2: single-slot `pendingAskOpenTab` replaced by `PendingPromptQueue<PendingAskOpenTab>` — second ask-open-tab requests wait in order (queue mechanics proven by PendingPromptQueueTest 4/0; direct `onCreateWindow` queue test AskOpenTabQueueTest 2/0 — allow/allow and deny/deny through the real host) |
| P-2: permission store-key normalisation + migration (spec 022 deferred) | `:feature-browser` | P1 | done — 2026-12-02 (H) |
| P-3: pending-request queue (a request arriving while another shows is queued, not dropped) | `:feature-browser` | P1 | done — 2026-12-02 (H) |

## §16 Overlay video player — Batch I

| Feature | Owner | Priority | Status |
|---|---|---|---|
| In-browser overlay player (Media3/ExoPlayer, OUR Compose overlay, NOT a separate activity) | `:feature-player` (new module — recommended) | P1 | not started |
| Aspect-ratio control (`applyAspectRatio`, `buildAspectJS`) | `:feature-player` | P1 | not started |
| Subtitles — SRT/VTT/ASS via `LoadedSubtitle`, `PendingSubtitleTrack`, bitmap-cue positioning (`bitmapCueLineFraction`/`bitmapCueTopFraction`, `applySubtitleDisplaySettings`, `applyBitmapSubtitleBottomPadding`) | `:feature-player` | P1 | not started |
| Equalizer (`applyEqEnabled`, `applyEqualizerChipState/ToggleState`) + loudness gain (`applyLoudnessGain`) | `:feature-player` | P1 | not started |
| Pinch scale (`applyPinchScale`) + visual boost (`applyVisualBoost`) | `:feature-player` | P1 | not started |
| Toolbar rows (single-line / single-column / scrollable, floating position, drag bounds, orientation-specific layout) | `:feature-player` | P1 | not started |
| Long-press labels | `:feature-player` | P1 | not started |
| Long-press seek (press-and-hold on the player seeks; per-site `getOverlayLongPressSeek()`) | `:feature-player` | P1 | not started — Batch I (re-audit G-11, 2026-12-03: FEATURE_MAP §16 names "long-press seek" in the player feature set, but the checklist had only the "Long-press labels" row + the getter inside the 12-getters row; Batch I Delivers already names it) |
| Loop (`applyLoopJavascriptResult`) | `:feature-player` | P1 | not started |
| Persisted JS values (`applyPersistedOverlayJsValues`, `applyPendingPersistedOverlayJsValues`) | `:feature-player` | P1 | not started |
| HUD theming (`applyOverlayHudTheme`) + popup text colors | `:feature-player` | P1 | not started |
| Control visibility (`areControlsActuallyVisible`) + `bringOverlayToFrontForControls` | `:feature-player` | P1 | not started |
| PiP (`maintainPipAspectRatio`, `matchVideoRefreshRate`) | `:feature-player` | P1 | not started |
| Background playback via `mediaPlayback` FGS + `MediaSession` token (`media_session_token` intent extra, `MediaSessionCompat.Token.fromToken`, notification channel) | `:feature-player` | P1 | not started |
| Completion listener (`BrowserActivity$VideoCompletionListener` equivalent — on completion: next/close/loop) | `:feature-player` | P1 | not started |
| Per-site player options: play-in-landscape, media-playback-on-minimize, media-playback-on-screen-lock, DRM handling, preview-open-allowed, disable-automatic-subtitle-capture | `:feature-player` + `:feature-browser` | P1 | not started |
| Page-side script (WebRTC leak guard + PDF `<object>` guard + accept-language caching via `JSInterface.setPageAcceptLanguage`) — ours | `:fulguris-core` | P1 | not started |
| Entry points: media sheet "Play" / B-03 fallback "Play in NeoDM player" / browser menu toggle | `:app` | P1 | not started |
| Player → download listener hand-off (`onDownloadStartOverlayVideoPlayer` equivalent: referer from tab, disposition `""`, length `−1`, overlay flag true, additional headers from tab) | `:feature-player` + `:feature-browser` | P1 | not started |
| FFmpeg muxing path (shared with §26 A/V split — one native path, no second copy) | `:core-engine` | P1 | not started (see open question) |
| Per-site player settings (12 getters): `getOverlayVideoPlayer()`, `getOverlayLongPressSeek()`, `getOverlayToolbarPosition()`, `getMaintainPipAspectRatio()`, `getMatchVideoRefreshRate()`, `getMediaPlaybackOnMinimize()`, `getMediaPlaybackOnScreenLock()`, `getPlayVideoLandscapeMode()`, `getDisableAutomaticSubtitleCaptureInBrowser()`, `getDisableDarkModeInPreviewDialog()`, `getDrmHandling()`, `getPreviewOpenAllowed()` | `:feature-player` + `:feature-browser` | P1 | not started |
| Media3 ExoPlayer 1.11.1 in the version catalog (already present) | — | — | done — keep |

## §17 Password manager + autofill — Batch K1

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `PasswordAutofillManager` (`LightningView.getPasswordAutofillManager()`) with the exact two hooks below | `:fulguris-core` | P2 | not started |
| Main-frame navigation hook: `shouldOverrideUrlLoading` → `PasswordAutofillManager.createMainFrameNavigationRequest(webView, url, isServerRedirect)` (server-redirect detection via `isServerRedirectRequest`) | `:fulguris-core` | P2 | not started |
| `onExternalBrowsingContextRequested(webView)` called FIRST in `LightningChromeClient.onCreateWindow` (before the popup decision) | `:fulguris-core` | P2 | not started |
| Page-side script (OUR OWN JS, same job: detect login forms, offer save/update, fill on navigation) — 1DM's `assets/idm_password_manager.js` (55,224 bytes) is the logic reference only | `:fulguris-core` | P2 | not started |
| Encrypted credential storage (Android Keystore + encrypted Room/DataStore, never plaintext; 1DM's exact storage was not decoded — use the platform-best-practice store) | `:feature-browser` | P2 | not started |
| Save/update prompt (per-site `passwordSaveUpdatePromptEnabled`) + master per-site `passwordManagerEnabled` toggle | `:feature-browser` + `:app` | P2 | not started |
| System autofill wiring (`setSystemAutofillEnabled(pref)`) | `:fulguris-core` | P2 | n/a — duplicates §1 step 2 (already done — 2026-12-02; F-BROWSER-SETTINGS A7 split it into its own `autofillEnabled` pref): §1 step 2 already wires `setSystemAutofillEnabled(autofillEnabled)`. Batch K1 must re-scope this row to the password-manager pref explicitly before building, or leave it struck (re-audit G-12, 2026-12-03). |
| Saved Passwords screen (list, search, delete, reveal-with-auth) — OUR Compose | `:app` | P2 | not started |
| Password manager settings screen (master toggle, per-site list — `PasswordManagerActivity` equivalent) | `:app` | P2 | not started |

## §18 Userscripts — Batch K2

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `UserScript` model with the exact field set: `id`, `enabled`, `content`, `downloadUrl`, `icon`, `author`, `license`, `homepage`, `createdAt`, `lastExecutedAt`, `executionCount`, `lastError`, `matches`, `excludes`, `includes`, `excludeMatches`, `grants`, `grantedPermissions`, `allowedHosts`, `blockedHosts`, `deniedHosts`, `connectUrls`, `addedAccess`, `allowDownloadWithoutConfirmation`, `antiFeaturesLocales`, `descriptionLocales`, `hostPolicyRevision`, `menuOptional`, `compiledRules` (transient), `name`/`namespace`/`version` (metadata block) | `:feature-userscripts` (new module — recommended) | P2 | not started |
| Supporting classes: `UserScriptWebsiteSource`, `UserScriptLog`, `Resource` + UI surfaces (`UserScriptListActivity`, `UserScriptLogActivity`, `UserScriptPermissionActivity`, `UserscriptNotificationActivity` equivalents — OUR Compose) | `:feature-userscripts` + `:app` | P2 | not started |
| Script runner: document-start injection (via the §3 engine's generation counter) + the iframe agent (scripts run in iframes too — OUR OWN iframe-agent JS) + polyfills (runner assets: `document_start_runner.js`, `polyfills.js`, `idm_iframe_agent.js` — logic reference only) | `:feature-userscripts` + `:fulguris-core` | P2 | not started |
| `LightningView.getUserScriptAPI()` accessor on the tab view; the document generation counter (§2 step 10) is the userscript API's generation | `:fulguris-core` | P2 | not started — 2026-12-03 (F-SCRIPTS, audit B2): the generation-counter half IS built (per-tab DocumentGeneration, first document = 0; DocumentGenerationTest 3/0) — the accessor + UserScriptAPI itself remain not started (Batch K2) |
| `UserScriptAPI` native bridge (the methods scripts call: download, storage, notifications, clipboard — permission-gated per host) | `:fulguris-core` | P2 | not started |
| Permission UI: per-script host allow/block/deny + grant prompts | `:app` | P2 | not started |
| Execution log (per-run entries with errors) | `:app` | P2 | not started |
| `action_userscript_download` (script download → §9 hand-off; `allowDownloadWithoutConfirmation` honoured — skip the editor when the script allows it AND the user enabled it) | `:feature-userscripts` + `:feature-browser` | P2 | not started |
| Security rule (hard): userscripts run with the page's origin + the granted permissions ONLY; a script can never touch Settings, the download engine's internals, or another tab's data; a denied host is denied even if the script's `@match` includes it | `:feature-userscripts` | P2 | not started (rule) |

## §19 Translator + reader + misc — Batch K3

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Translator: OUR OWN page-translator JS + a `TranslationBarController` equivalent (a bar in `BrowserScreen` offering translation when the page language differs, with source/target pickers) + the bottom-sheet language picker (`TranslationBottomSheet` equivalent) | `:feature-browser` + `:app` | P2 | not started |
| Translator: per-site `getPageTranslation()` + translate-API host exclusion in §5 + page accept-language caching via `JSInterface.setPageAcceptLanguage` | `:feature-browser` | P2 | not started |
| Reader mode (`ReadingActivity` equivalent as a Compose screen — article extraction → clean reading view; reuse the existing readability approach, do not invent a new extractor) | `:feature-browser` + `:app` | P2 | not started |
| Long-press capture: the long-press capture script (OUR OWN JS, nonce-guarded) + long-press menus on images/links (download image, open link, copy link, share) — wired to §9 for downloads | `:fulguris-core` + `:app` | P2 | not started |
| Per-site `getForceEnableContextMenu()` + `getForceEnableText()` | `:feature-browser` | P2 | not started |
| Hide-element picker: OUR OWN element-picker JS + a mode that lets the user tap an element to hide it (writes a hide rule to the manual ad-block engine, §7) | `:feature-browser` + `:app` | P2 | done — 2026-12-02 |
| Text viewer (`TextViewerActivity` equivalent — a plain text view for `view-source:` / text files) | `:feature-browser` + `:app` | P2 | not started |
| URL-to-app mapping (`UrlToAppMappingActivity` equivalent — a per-URL mapping table: open in external app vs in-browser) + the `getAllowOpenExternalApp()` per-site flag; external-app links need the `<queries>` manifest block (spec 022 L-3 already added it — keep) | `:feature-browser` + `:app` | P2 | not started |
| Find-in-page — verify `WebViewTextFindListener` semantics (re-run on navigation when open) | `:fulguris-core` + `:app` | P2 | done — 2026-12-03 (re-audit G-8 doc correction): the semantics ARE implemented — `NeoState.rerunFindIfOpen()` (`NeoState.kt:1722`) is called on tab switch (`FulgurisBrowserHost.kt:1198`, `onTabChanged`) and on page finish (`:1253`, `onPageFinished`); test references exist (`NeoStateBrowserTest.kt`, `BrowserEdgeStateTest.kt`). Verification tick on the existing tests, no new code. |
| Search view (`ESearchView` equivalent — OUR omnibox search UI) + `SearchActionView.Callback` | `:app` | P2 | not started |
| Menu strips: `ShortcutMenuStripSettingsActivity`, `MenuStripInfo`, `ToolbarMenuInfo` (customizable menu strip) | `:app` | P2 | not started |
| `DataUsageInfo` (data-usage tracking) | `:core-engine` + `:feature-downloads` | P2 | not started |
| Start page: NOTHING from 1DM's start page (no news feed, no tile icons, no VPAID wrapper) | — | — | not built |

## §20 VPN / custom DNS — Batch K4

| Feature | Owner | Priority | Status |
|---|---|---|---|
| `IDMVpnService extends android.net.VpnService` (foreground service, `foregroundServiceType="specialUse"`): DNS resolution per-Network, network comparison, packet/DNS helpers; lifecycle `onCreate`/`onDestroy`/`onBind`/`attachBaseContext` | `:feature-vpn` (new module, only if opted in) | P2 | not started |
| VpnService static helpers: `O(ResultReceiver, String)`, `ۦۖ�(String)→boolean`, `ۦۖ¨(byte[])→String`, `ۦۖ«(long,long)→long`, `ۦۖ¬(e83, byte[])→ArrayList`, `ۦۗ£(ci3)→String`, `ۦۗ¡(String, Network)→List`, `ۦۗ¢(String, Network)→InetAddress`, `ۦۗ¥(Network, Network)→boolean` — implement from observable behaviour (smali-only) | `:feature-vpn` | P2 | not started |
| Custom DNS (DoT/DoH server selection, `CustomDNSInfo` model) — browser-only, no VPN permission | `:feature-browser` | P2 | not started |
| `removeIdentifyingHeader` + `httpsEverywhere` per-site flags | `:feature-browser` | P2 | partial — 2026-12-03 (re-audit G-5 doc correction): the `httpsEverywhere` half IS built — per-site field exists (`BrowserChrome.kt:146`, `BrowserDb.kt:38,216`) and the pipeline consults it (`WebPageClient.kt:357-359`). The `removeIdentifyingHeader` half is NOT built per-site — it exists only as a global pref (`FulgurisCorePreferences.kt:62`; `FulgurisBrowserHost.kt:790`, default false; `WebViewSettingsApplier.kt:343,359`). Remainder (per-site `removeIdentifyingHeader`) stays in Batch K4. |
| Relay decision in §2 step 18 (route through relay when DNS/VPN on, else pass-through) | `:fulguris-core` | P2 | not started |
| Full `VpnService` (DNS resolution per-Network, VPN-based blocking) — ONLY on user opt-in (system VPN permission + in-app explanation) | `:feature-vpn` (new module, only if opted in) | P2 | not started |
| Settings → Privacy → DNS & VPN screen (DNS picker, VPN toggle + system consent flow, per-site flags) | `:app` | P2 | not started |

## §21 Per-site settings model — Batch A (minimal) + Batch J (full)

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Minimal model in Batch A (fields P0 needs: adblock, blockWebsite, blockImages, blockThirdPartyCookies, popupHandling, captureResources, skipDownloadEditor, javascript, desktopMode, useragent, textZoom, darkMode, cookies, doNotTrack, saveData, blockWebRTCLeak, ignoreSSLErrors, httpsEverywhere) | `:feature-browser` | P0 | done — 2026-12-02 |
| Blocking getters (11): `getAdblock()`, `getBlockWebsite()`, `getBlockImages()`, `getBlockThirdPartyCookiesEnabled()`, `getBlockWebRTCLeak()`, `getCosmeticFiltersEnabled()`, `getGenericCosmeticFiltersEnabled()`, `getSkipAdblockerScriptletsInCloudflareFrames()`, `getIgnoreSSLErrors()`, `getHttpsEverywhere()`, `getRemoveIdentifyingHeader()` | `:feature-browser` | P2 | not started |
| Capture/sniffer getters (10): `getCaptureResources()`, `getAdditionalResourceSniffing()`, `getAdditionalResourceContentTypes()`, `getAdditionalResourceExtensions()`, `getAdditionalContentTypesInSniffer()`, `getAdditionalFileExtensionsInSniffer()`, `getAdditionalFileTypeAndContentTypeInSnifferStr(...)`, `getCacheIFrameUrlsEnabled()`, `getExtractLinksFromHtmlPageDisabled()`, `getDisableAutomaticSubtitleCaptureInBrowser()` | `:feature-browser` | P2 | not started |
| Navigation/popups getters (19): `getPopupHandling()`, `getOpenNewWindow()`, `getAskOpenTab()`, `getAllowOpenExternalApp()`, `getNewTabBackground()`, `getDesktopMode()`, `getUseragent()`, `getUseragentText()`, `getForceZoom()`, `getUseWideViewportEnabled()`, `getOverviewModeEnabled()`, `getDoNotTrack()`, `getSaveData()`, `getJavascript()`, `getTextZoom()`, `getDarkMode()`, `getDisableDarkModeInPreviewDialog()`, `getCookies()`, `getDrmHandling()` | `:feature-browser` | P2 | not started |
| Player getters (9): `getOverlayVideoPlayer()`, `getOverlayLongPressSeek()`, `getOverlayToolbarPosition()`, `getMaintainPipAspectRatio()`, `getMatchVideoRefreshRate()`, `getMediaPlaybackOnMinimize()`, `getMediaPlaybackOnScreenLock()`, `getPlayVideoLandscapeMode()`, `getPreviewOpenAllowed()` | `:feature-browser` | P2 | not started |
| Permissions getters (3): `getLocationAccess(boolean)`, `getCameraAccess(boolean)`, `getMicrophoneAccess(boolean)` | `:feature-browser` | P2 | not started |
| Download/editor getters (10): `getSkipDownloadEditorOnBrowserDownload()`, `getSkipDownloadEditorOnBrowserDownloadImageOption()`, `getSkipDownloadEditorRowClick()`, `getSkipDownloadEditorDownloadOptionClick()`, `getUseFileNameReturnedFromServerForImageDownload()`, `getWebsiteTitleAsFileName()`, `getShowPageTitleInCapturedList()`, `getDownloadButtonAtBottom()`, `getEnableDownloadButtonInSocialMediaPostsIfSupported()`, `getReturn2IDMButtonAtBottom()` | `:feature-browser` | P2 | not started |
| Text/selection getters (4): `getForceEnableText()`, `getForceEnableContextMenu()`, `getDisableSetTimeout()`, `getBottomSheetBottomMargin()` | `:feature-browser` | P2 | not started |
| Other/identity getters (11): `getPageTranslation()`, `getPasswordManagerEnabled()`, `getPasswordSaveUpdatePromptEnabled()`, `getDomain()`, `getId()`, `getPosition()`, `isManual()`, `isSelected()`, `isUseForSubDomain()`, `isValid()`, `getFeatures()` | `:feature-browser` | P2 | not started |
| Script-mode getters (6): `getAjaxOverrideMode()`, `getPopupOverrideMode()`, `getTextSelectionMode()`, `getViewportMode()`, `isWebSocketOverrideEnabled()`, `isResourceTypeHintsEnabled()` — per-site modes for the §3 document-start scripts (FEATURE_MAP §3: "The per-site modes come from `WebsiteSettingsInfo` (§21) via the Settings UI"); no per-site control surface exists yet (constants in `DomainSettings.kt` only: ajax = 1, popup = 1, textSelection = 0, viewport = 0, websocket = false, hints = true) | `:feature-browser` | P2 | not started — Batch J (re-audit R-8, 2026-12-03: no §21 row and no batch owned these six getters) |
| Bit-packed feature store (`OneBitStore`/`FourBitStore` longs + `getFeatureValueSingleBit*` / `getFeatureValueFourBit` / setters) — implement as two `Long` columns with named bit accessors, not as 90 separate columns | `:feature-browser` | P2 | not started |
| Subdomain inheritance (`isUseForSubDomain()` — a site's settings can apply to its subdomains; lookup walks up the host: `a.b.example.com` → `b.example.com` → `example.com`, nearest record with `isUseForSubDomain() == true`) | `:feature-browser` | P2 | partial — 2026-12-03 (doc correction, re-audit R-8 cross-span + settings-misc G-1): the walk-up IS live in both paths (`BrowserPrefsStore.get` via `SiteSettingsResolver.resolve` + live browsing path `siteSettings(host)`), but the `isUseForSubDomain()` gate does not exist — the only occurrence in code is the KDoc at `SiteSettingsResolver.kt:12` ("Batch J adds the `isUseForSubDomain` gate"). A parent record therefore applies to subdomains unconditionally, where 1DM applies it only when the record opts in. Batch J owns the gate (BrowserPrefsSiteSettingsTest 4/0). |
| Every consumer reads the per-site record, never global-only (§1, §2, §5, §7, §8, §9, §14, §15, §16) | `:fulguris-core` + `:feature-browser` | P2 | partial — wire |
| Site-info panel (per-site toggles) + Website settings list + per-site detail screen — OUR Compose | `:app` | P2 | not started |
| Migration of existing NeoDM per-site data into the new table | `:core-data` | P2 | not started |
| Per-site defaults (spec 023 B-03/B-05: third-party cookies ON, search suggestions ON) | `:feature-browser` | — | done — keep |

## §22 Settings inventory (global) — Batch J

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Map 1DM's 9 fragments onto OUR Settings (General → Settings → General; Browser → Settings → Browser; Overlay → Settings → Player; Proxy → Settings → Network; Retry → Settings → Downloads → Retry; Torrent → Settings → Torrent (P3, plan only); Automation → Settings → Automation; Notification → Settings → Notifications; Advance → Settings → Advanced) | `:app` Settings | P2 | partial — extend |
| UA picker (Default / Desktop / Mobile / Custom, via a single-choice dialog) in Advanced | `:app` | P2 | not started |
| Ad-block management sub-screens under Settings → Ad-blocker (§7) | `:app` | P2 | not started |
| Website settings link in Advanced (§21) | `:app` | P2 | not started |
| Per-pref default-value + persistence tests (a stored-but-unwired pref is a bug — spec 022 S-3 lesson) | `:app` + `:feature-browser` + `:core-engine` | P2 | not started (rule) |
| `DomainPartLimitActivity` (per-domain part limits) | `:feature-browser` + `:core-engine` | P2 | not started |
| `WebsiteDownloadLimit` (per-site download limits) | `:feature-browser` + `:core-engine` | P2 | not started |
| `NotificationOptOutActivity` (notification opt-out) | `:app` | P2 | not started |
| `Archive` (archived downloads) | `:feature-downloads` | P2 | not started |
| `ColorSelection` + `CustomThemePreviewActivity` (theme colour selection — OUR theme system already exists; verify parity) | `:app` | P2 | not started |
| Global prefs cross-check: each pref in §22's list (UA choice; DNT; Save-Data; `X-Requested-With` policy; text encoding; dark mode; geolocation enabled; plugin state; JS default; layout algorithm; image loading; multiple windows; wide viewport; overview mode; text zoom; third-party cookies; search suggestions; `warnBeforeData`; `idm_pref_smart_download`; clipboard capture; scheduler defaults; speed limits; thread count; retry defaults; Wi-Fi-only; hidden downloads; folder history; system-downloader option; notification preferences; backup/restore) is owned by its section (§1/§9/§11/§24/§26) — none stored-but-unwired | `:app` + `:feature-browser` + `:core-engine` | P2 | not started |

## §23 Torrent — Batch M (PLAN ONLY)

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Engine: `com.frostwire.jlibtorrent` (SWIG bindings) + `libjlibtorrent.so` (13.4 MB, in the arm64 split APK) — vs libtorrent4j (MIT/BSD) decision (open question) | `:feature-torrent` | P3 | plan only |
| `Torrent` + `TorrentFile` models (`setHash`, `setSequential`; per-file selection/priority) | `:feature-torrent` | P3 | plan only |
| Magnet parsing with tracker extraction (`add_torrent_params.parse_magnet_uri`, trackers iterated twice in the hand-off) | `:feature-torrent` | P3 | plan only |
| Torrent engine as a `DownloadInfo` source (`DownloadInfo.setTorrent(Torrent)`, same builder chain as §9.2) | `:core-engine` | P3 | plan only |
| `TorrentDetails` (details/files/peers tabs) — OUR Compose | `:feature-downloads` | P3 | plan only |
| Torrent settings (`TorrentPreferenceFragment` equivalent — OUR Settings → Torrent) | `:app` | P3 | plan only |
| Service actions (`torrent_apply_change` / `torrent_apply_rejected` / `remove_non_running_torrents`) | `:core-engine` | P3 | plan only |
| Editor torrent-file cleanup rule (§9.3) | `:feature-downloads` | P3 | plan only |

## §24 Services, notifications, tiles, backup — Batch L

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Foreground service types in manifest (`specialUse` download, `dataSync` media-scan/backup, `mediaPlayback` player) + matching permissions | `:app` + `:core-engine` | P3 | partial — declare |
| Media scanner service (`MediaScannerService`, `dataSync` — scans completed downloads into the media store) | `:app` | P3 | not started |
| Temp-files deletion (`TempFilesDeletionService`, `specialUse` — deletes orphaned `.part`/temp files on start) | `:app` + `:core-engine` | P3 | not started |
| 4 quick-settings tiles (`IDMTileServicePrimary/Secondary/Tertiary/Quaternary`, `specialUse`, process `:IDMTileService`) + tile-settings screen (`IDMTileSettingsActivity` equivalent; `TileInfo` model) | `:app` | P3 | partial — 2026-12-03 (re-audit G-6 doc correction): 1 of 4 tiles ships — `DownloadTileService` (pause/resume-all, Phase 3.12), declared in the manifest (`AndroidManifest.xml:245`); sole file in `app/.../tile/`. Tiles 2–4 (Wi-Fi-only toggle, scheduler toggle, open NeoDM) + `TileInfo` + tile-settings screen are missing, and the existing tile is a plain `TileService` (no `:IDMTileService` process, no `specialUse` type). Batch L's scope is 3 more tiles + the adopt-or-diverge decision (G-16), not 4 tiles from scratch. |
| Backup/restore (encrypted backup file, settings + download list; `BackupRestoreActivity` + `AppActionBackupService` shape as a WorkManager job) | `:app` | P3 | not started |
| Logcat attachment in Debug-logs export (`LogcatCaptureService` equivalent — toggle, OFF by default, sanitised) | `:app` `NeoLog` | P3 | not started |
| Check-for-updates job (`CheckAppVersion` equivalent — manual, Settings → About, never silent auto-update) | `:app` | P3 | not started |
| Manifest flags: `largeHeap="true"` (verify on Poco M3 — tradeoff, not free), `hardwareAccelerated="true"`, `configChanges` with the full set on every browser activity (`keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize` — spec 022 E-1 already added the rotation set; verify it matches exactly) | `:app` | P3 | done — 2026-12-03: `configChanges` exact on both browser activities (ManifestConfigChangesTest + merged-manifest check, proof-gap-app-chrome.md); `largeHeap="true"` + `hardwareAccelerated="true"` declared on `<application>` and pinned by the new `application declares largeHeap and hardwareAccelerated exactly` test (ManifestConfigChangesTest 2/2 green, proof-gap-manifest-flags.md). largeHeap tradeoff: larger heap ceiling only raises the cap (app uses what it needs); a browser hosting WebView is exactly the case it exists for — but it can delay GC and mask leaks, so the owner's phone verdict (Poco M3) is the confirmation step. |
| Manifest flags: `networkSecurityConfig`, `allowBackup="true"`, `preserveLegacyExternalStorage="true"`, `requestLegacyExternalStorage="true"`; no `usesCleartextTraffic` on `<application>` | `:app` | P3 | partial — 2026-12-03 (re-audit G-7 doc correction): `allowBackup="false"` (`AndroidManifest.xml:107`) and `networkSecurityConfig="@xml/network_security_config"` (`:116`) ARE declared; `preserveLegacyExternalStorage` / `requestLegacyExternalStorage` are absent; `usesCleartextTraffic` is absent (correct). Batch L: the two legacy-storage flags are Android 10/11-scoped and ignored at targetSdk 36 — record them n/a with the reason rather than declaring them; the `allowBackup` target decision (keep `false` with encrypted export vs flip to `true`) is still open (plan Batch L, G-10). |
| Manifest permissions inventory (INTERNET, storage, network/wifi state, WAKE_LOCK, RECEIVE_BOOT_COMPLETED, SYSTEM_ALERT_WINDOW, FOREGROUND_SERVICE + specialUse/dataSync/mediaPlayback, SCHEDULE_EXACT_ALARM, POST_NOTIFICATIONS, QUERY_ALL_PACKAGES, PACKAGE_USAGE_STATS, CAMERA/RECORD_AUDIO/LOCATION, REQUEST_INSTALL_PACKAGES, INSTALL_SHORTCUT, AD_ID, BILLING, CHECK_LICENSE) — declare only what is used; QUERY_ALL_PACKAGES / PACKAGE_USAGE_STATS need justification | `:app` | P3 | not started |
| `IDMFirebaseMessagingService` — NOT built (no Firebase, §27) | `:app` | — | not built — §27 decision |
| Download notification (stays OUR design) | `:app` | — | done — keep |

## §25 Start page / NTP — Batch L (wiring only)

| Feature | Owner | Priority | Status |
|---|---|---|---|
| Reverse-image search wiring (`getReverseImageUploadPage` equivalent — "search by image" in the omnibox menu) | `:app` | P3 | not started |
| Voice search result delivery (omnibox voice button → same bridge shape) | `:app` | P3 | done — 2026-12-03 (gap audit L-1: already wired in Beta.6 — OmniboxBar requestVoiceSearch + MainActivity recognizer result → NeoState.onVoiceSearchResult; struck from Batch L) |
| Start-page bridge methods (7) — `deliverStartPageNewsResult`, `deliverStartPageTileIconSelected/Error`, `deliverStartPageVoiceResult`, `appendStartPageNewsRequestKey`, `isStartPageImageSearchContext`, `clearStartPagePastedImage`, `getReverseImageUploadPage` — NOT ported (only reverse-image + voice wiring adopted) | `:app` | — | not built — §25 decision |
| Start-page input handling: `StartPageInputConnection` (InputConnectionWrapper), `StartPageActionModeCallback` / `StartPageActionModeCallback2` (ActionMode wrappers) in `EWebView` — NOT ported (OUR NTP is Compose, no WebView input handling needed) | `:app` | — | not built — §25 decision |
| 1DM start-page assets: `assets/homepage.js` (59,903 bytes), `assets/ui.js` (4,073 bytes), `assets/a.json`, `assets/android_bridge.js` (10,422 bytes — VPAID ad wrapper, not browser) — NOT ported | `:app` | — | not built — §25 decision |
| 1DM start page (news feed, tile icons, VPAID wrapper) | — | — | not built |
| OUR NTP (shortcuts, omnibox, G-logo slot — C-01 still blocked on the official asset) | `:app` | — | done — keep |

## §26 Download engine model — Batch G2

| Feature | Owner | Priority | Status |
|---|---|---|---|
| A/V split: separate audio + video streams with independent finished/length counters + FFmpeg concat flags — fields `avAudioAcceptRanges`, `avAudioFinished` (AtomicLong), `avAudioLength`, `avVideoAcceptRanges`, `avVideoFinished` (AtomicLong), `avVideoLength`, `hasNoAudio`, `audioUri`, `fFmpegConcatRequired`, `fFmpegConcatRequiredForAudio`, `fFmpegConcatRequiredForVideo`; two legs, one row, mux on completion via FFmpeg | `:core-engine` + `:core-data` | P0 | done — 2026-12-02 (G2, download-only): audio leg download (ranged + stream mode) + MediaMuxer pair-mux + `conversionNeeded`/`ffmpegConcatRequired` flag for non-holdable codecs; FFmpeg concat is Batch I; AvLegTest 3/0 |
| Per-part percents: a `TreeMap<part, percent>` so the UI's 8-segment progress bar shows per-segment state, not just the aggregate | `:core-engine` + `:feature-downloads` | P0 | done — 2026-12-02 (G2): PartPercents + Progress.perPartPercents + DownloadSummary feed; PartPercentsTest 8/0 |
| Persisted `Resume` object + `useDBResume` (resume from DB record, not re-probe only) — `Resume` record (URL, byte ranges per part, ETag/Last-Modified, temp paths) | `:core-data` + `:core-engine` | P0 | done — 2026-12-02 (G2): ResumeRecord (URL, ranges, validators, temp paths) wired in the engine (write on checkpoint/pause, read on resume when the segment table is empty); ResumeStoreTest 7/0 |
| Per-download speed limits (`downLimit`/`upLimit` + scheduler `downLimitScheduler`) | `:core-engine` | P0 | done — 2026-12-02 (G2): downLimit enforced (row cap + scheduler cap via the runner/evaluator); upLimit stored for parity, not enforced (download-only engine never uploads) |
| Wi-Fi-only per download (`wifiOnly` / `wifiOnlyScheduler`) | `:core-engine` | P0 | done — 2026-12-02 (G2): per-download wifi gate in DownloadScheduleEvaluator.mayRunOnNetwork + scheduler wifi fields; EvaluatorTest 8/0 |
| `hidden` downloads (editor toggle; hidden rows excluded unless "show hidden" is on) | `:core-data` + `:feature-downloads` | P0 | done — 2026-12-03: list exclusion + "Show hidden" chip (persisted, DataStore `show_hidden`) + "Hidden" marker; hidden toggle itself was already wired (G1/G2). DownloadsListTest 28/0 (3 new hidden tests + 1 file-missing test) |
| `systemDownload` + `systemDownloadId` (system-downloader path) | `:core-engine` | P0 | done — 2026-12-02 (G2): fields + getBySystemDownloadId + dispatcher + service receiver |
| `retries` / `maxRetries` / `retriedInSession` | `:core-engine` + `:core-data` | P0 | done — 2026-12-02 (G2): cap + retriedInSession (see §11 retry model) |
| `fileMissing` flag (file deleted outside the app → "file missing" + re-download, not generic error) | `:core-data` + `:feature-downloads` | P0 | done — 2026-12-03: published-file scan (`FileMissingScanner` + `DownloadCommands.scanMissingFiles()`) sets/clears the flag; row shows "File missing" + Re-download wired to existing `redownload(id)`. FileMissingScannerTest 5/0, DownloadCommandsTest 32/0, DownloadsListTest 28/0 |
| `isStream` (no length upfront → indeterminate UI state, not 0%) | `:core-engine` + `:feature-downloads` | P0 | done — 2026-12-02 (G2): flag in DownloadEntity + DownloadSummary; stream mode (unknown length → read to EOF) in the audio leg; detail screen already shows bytes-only for unknown totals |
| Identity fields (map onto `DownloadEntity` — add missing columns): `id`, `identifier`, `key`, `uuid` (via `getUUID()`), `version`, `name`, `nameOrig`, `nameTitle`, `initialUrl`, `rawUri`, `uri`, `tempUri`, `secureUri`, `dir`, `dirIsFolder`, `jsonPath`, `scriptId`, `scriptDownloadId`, `linkType`, `specialType`, `type`, `flags`, `expandDetails` | `:core-data` | P0 | done — 2026-12-02 (G2): mapped onto DownloadEntity (data-model lane); verified in the G2 survey |
| Network fields (map onto `DownloadEntity`): `userAgent`, `referer`, `refererOriginal`, `useReferer`, `cookies`, `additionalHeaders`, `additionalFields`, `additionalFileDetails` (LinkedHashMap), `contentType`, `contentEncoding`, `user`, `pass`, `proxy`, `forceDownload` | `:core-data` | P0 | done — 2026-12-02 (G2): mapped onto DownloadEntity (data-model lane); verified in the G2 survey |
| Progress/state fields (map onto `DownloadEntity`/`DownloadSummary`): `state`, `percent` (float), `finished` (AtomicLong), `lastCompleted` (AtomicLong), `left` (AtomicLong), `length`, `tempLength`, `speed` (volatile long), `downloadPerSize`, `downloadInCurrentSession`, `activeTime`, `lastActiveTime`, `addedOn`, `created`, `completedOn`, `runtime` (double), `error`, `extraMessage`, `isDeleting`, `forceStopped`, `retry`, `fromScheduler`, `scheduled`, `moveFile`, `moved`, `oldPartsType`, `useUuidForPartsName`, `splitFileType`, `conversionNeeded` | `:core-data` + `:core-engine` | P0 | done — 2026-12-02 (G2): mapped onto DownloadEntity/DownloadSummary (data-model lane) + `percent` (null when unknown) added to DownloadSummary |
| Segmented fields (map onto engine state): `threadCount`, `threadCountUser`, `threadnum`, `totalPartsCount`, `totalPartsFinished` (AtomicInteger), `acceptRanges`, `connectOk`, `connecting`, `advanceDownloadMethod` | `:core-engine` | P0 | done — 2026-12-02 (G2): engine state (segment table + supervisor + connections policy); verified in the G2 survey |
| Torrent fields: `mTorrent` (`Torrent`), `tempTrackers` (String[]) — plan only (§23) | `:core-engine` | P3 | plan only |
| Per-download `Scheduler` object (§11) | `:core-engine` + `:core-data` | P0 | done — 2026-12-02 (G2): DownloadScheduleEntity + evaluator + runner (see §11 scheduler behaviour) |
| Existing engine (segmented, resume, checkpointing) | `:core-engine` | — | done — keep |
| Progress events never stall a worker (event-bus overflow): the `events` SharedFlow is `DROP_OLDEST` and Progress emits use `tryEmit`, so a slow (or absent) consumer can never park a segment worker inside `DownloadProgress.maybeEmit` (holding its mutex), the single-stream read loop, or the playlist tier emitter (all funnel through `EngineImpl.emit`) | `:core-engine` | P0 | done — 2026-12-03 (gap-fix): `events` flow `DROP_OLDEST` + `tryEmit` for Progress; 5 new EngineHarnessTest tests, 5/0 (2 slow-consumer tests fail pre-fix on withTimeout, pass post-fix; see proof-gap-engine-progress.md) |

## §27 What NOT to build (constraints — no rows to build, enforced across all batches)

| Constraint | Status |
|---|---|
| No Fulguris UI port (CANCELLED by the owner's 13:46 PKT decision). No `WebBrowserActivity`, no `TabsDrawerView`, no `MenuPopupWindow`, no Fulguris XML layouts. OUR UI stays. | not built — owner decision |
| No literal copy of 1DM code, strings, assets, or resources. Every blueprint is a re-implementation spec in our own words. The decompiled output stays under `~/workspace/research_notes/1dm/` for analysis only. | not built — clean-room rule |
| No 1DM branding, no 1DM strings, no 1DM assets. The NTP G-logo (spec 021 C-01) still needs the official Google asset from the owner — do not draw one. | not built — clean-room rule |
| No torrent build until the owner says go (§23 — plan only). | plan only — owner decision |
| No VPN-based blocking until the user explicitly opts in (§20 — custom DNS first). | plan only — user opt-in |
| No Firebase / remote config. 1DM references `https://idmf-20146.firebaseio.com`; NeoDM has no equivalent and must not add one. List updates come from the public list URLs (§7), not from a vendor backend. | not built — §27 decision |
| No "world's first most intelligent" copy (standing rule — NIA is ambition, not user-facing copy). | not built — standing rule |
| No mock/fake data in the real product (standing rule — the Grabber, the player, and the download list show only real captured/downloaded data). | not built — standing rule |
| Do not resurrect 1DM's or Fulguris's download stack. NeoDM's engine stays (`:core-engine`); 1DM's logic is layered onto it (§26), not swapped in. (The Ketch engine-swap question is a separate owner decision — not this lane.) | not built — §27 decision |

## §28 Still-unconfirmed items (tracking — see `plan.md` for handling)

| # | Item | Handling |
|---|---|---|
| 1 | Filter-list default on/off per list (seed `enabled` column not fully decoded) | Verify by tracing insert binds (small decompile follow-up) before Batch C ships; until then default-enable the core set (see plan.md open question 2) |
| 2 | `i.x73` setup call + exact `i.m70` static URL check — identified by call site, not fully decoded | Best-effort: implement the observable behaviour; do not chase the helper |
| 3 | Firebase (`idmf-20146.firebaseio.com`) — what is fetched at runtime | No action (NeoDM does not need it; §27) |
| 4 | jadx gaps (59 errors; `i.j12`/`i.et6` smali-only; `LightningView.initWebView` not decompiled to Java) | Re-read smali when the implementation lane hits a gap; do not guess |
| 5 | classes10/classes3 jadx runs finished | Informational — no action |
| 6 | No runtime behaviour observed (APK never installed/run) | Device verification (owner's phone) is the only runtime proof for server-dependent flows |
| 7 | Spec 022 deferred rows (D2, D4, D5, L1, L3, O1, P-2, P-3) | P-2/P-3 built in Batch H (flag to owner); D2/D4/D5/L1/L3/O1 stay deferred |
| 8 | Spec 024 port lane state (ON HOLD; 31 drawables written; Kotlin port NOT started) | Superseded by this spec (logic behind OUR UI); drawables kept as reference/assets |

## Coverage count (verified by counting data rows per section)

| Section | Rows | Batch |
|---|---|---|
| §0 Lineage verdict | 9 | spec (done) |
| §1 WebView engine settings | 38 | A |
| §2 Request pipeline | 23 | B |
| §3 Document-start scripts | 29 | D |
| §4 Service-worker downloads | 37 | E |
| §5 Media detection | 25 | F |
| §6 Grabber + PageResourceList | 14 | F |
| §7 Ad-blocker | 57 | C |
| §8 Popup blocking | 10 | C (native) + D (JS layer) |
| §9 Download hand-off | 40 | G1 |
| §10 Expired-link refresh | 6 | G1 |
| §11 Resume / boot / scheduler | 13 | G2 |
| §12 Tabs | 15 | H |
| §13 Renderer crash | 13 | H |
| §14 SSL errors | 11 | H |
| §15 Permissions | 12 | H |
| §16 Overlay video player | 22 | I |
| §17 Password manager | 9 | K1 |
| §18 Userscripts | 9 | K2 |
| §19 Translator + reader + misc | 13 | K3 |
| §20 VPN / custom DNS | 7 | K4 |
| §21 Per-site settings model | 16 | A (minimal) + J (full) |
| §22 Settings inventory | 11 | J |
| §23 Torrent | 8 | M (plan only) |
| §24 Services / tiles / backup | 12 | L |
| §25 Start page / NTP | 7 | L |
| §26 Download engine model | 18 | G2 + gap-fix 2026-12-03 |
| §27 What NOT to build | 9 | constraints (all batches) |
| §28 Still-unconfirmed | 8 | plan handling (§28 section in plan.md) |
| §29 UX-audit additions (UX-01–UX-49) | 49 | batches per row (C/D/F/G1/G2/H/J/K1/K2/K3/L) |
| **Total** | **550** | |

Traceability: FEATURE_MAP's own traceability index (end of FEATURE_MAP.md)
maps every section to its decompiled source; this checklist does not repeat
it. When an implementation lane disputes a row, re-read the FEATURE_MAP
section + the traceability index entry for that section — do not guess.

## §29 UX-audit additions (UX-01–UX-49) — from `ux-audit.md` (2026-12-02)

49 user-facing flows found by the UX audit (1DM layouts/menus/strings +
activities, read as text) that the original 489 rows did not cover. Design
stays OURS, flows are 1DM's (owner 15:30 PKT). Full behaviour + sources in
`ux-audit.md`. Open questions OQ-1 (UX-49 Dropbox), OQ-2 (UX-48 save tokens),
OQ-3 (UX-32 tracker dialog caller), OQ-4 (UX-26/27 site-specific downloaders),
OQ-5 (UX-01 bookmarks + bookmarklet security review) — see `ux-audit.md`.

### Browser chrome & flows

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-01 Bookmarks, full flow (drawer with folders; add/edit/delete; export/import; settings: folders-first, search-suggestion inclusion, bookmarklet suggestions, item width) | `:feature-browser` (store) + `:app` (bookmark drawer in `BrowserScreen`, Settings → Bookmarks) | P1 | partial — 2026-12-03 (gap audit L-2: drawer + folders + add/edit/delete + store SHIP in Beta.6 — BrowserLibrary BookmarksScreen + BookmarkStore; Batch J scope is now ONLY export/import, delete-all, the four settings, + OQ-5 bookmarklet security review) |
| UX-02 Browser history screen (list, date/name sort, filter, history-limit, delete single/all, per-row: open new/background/incognito tab, copy link, share) | `:app` (new History screen) + `:feature-browser` (history store) | P1 | done — 2026-12-02 |
| UX-03 Clear browsing data (cache / cookies / history, from browser menu) | `:app` + `:fulguris-core` (BrowserScreen overflow) | P1 | done — 2026-12-02 (already built, spec 021 A-06 — verified, not rebuilt) |
| UX-04 Save page + Saved pages (save for offline; list with view-in-browser / view-live / reading mode / share / delete / select-all) | `:app` (Saved pages screen) + `:feature-browser` (offline page store) | P2 | not started — Batch K3 |
| UX-05 Print page (system print flow) | `:app` (BrowserScreen overflow) | P2 | not started — Batch K3 |
| UX-06 Login using external browser (open current site in system browser, return) | `:app` (BrowserScreen overflow) | P2 | done — 2026-12-02 (already built — verified, 2 tests added) |
| UX-07 Add to Home screen (shortcut dialog: favicon + editable title) | `:app` (BrowserScreen overflow) | P2 | not started — Batch L |
| UX-08 Exit flows, two options (exit UI only — downloads keep running; exit UI AND stop download service) | `:app` (exit menu in BrowserScreen) | P2 | not started — Batch L |
| UX-09 Search engine picker (pick engine, search-by-image entry, suggestions toggle) | `:app` (Settings → Search) | P2 | partial — 2026-12-03 (gap audit L-3: engine picker + dialog SHIP in Beta.6 — SettingsScreen SearchEngineDialog + BrowserPrefsStore; Batch J scope is now ONLY search-by-image entry + suggestions toggle) |
| UX-10 Download progress at bottom + floating download button (two prefs) | `:app` (Downloads UI) | P3 | done — 2026-12-02 (G1): two prefs (showDownloadProgressAtBottom, showFloatingDownloadButton) + bottom aggregate bar + floating + button in the v2 list |
| UX-11 Navigation-gesture override (edge swipes, top-to-bottom, gesture height dp) | `:app` (Settings → Advanced) | P3 | done — 2026-12-02 |
| UX-12 Disabled file-picker guidance (guidance dialog when no picker app available) | `:app` (file-chooser flow) | P3 | done — 2026-12-02 |

### Download list & rows

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-13 Download-list bulk actions + sort + reorder (start/pause all, remove all, remove finished, remove leftover `.part`, sort date/name/size asc/desc, move row up/down) | `:feature-downloads` + `:app` (Downloads list) | P1 | done — 2026-12-02 (G1): start/pause all, remove all/finished, leftover .part cleanup, sort date/name/size/status/manual asc/desc, move row up/down; DownloadsListTest 24/0 |
| UX-14 Per-download row actions (force start, force recheck, copy/move/rename, export single, properties, redownload plain + with options) | `:feature-downloads` + `:app` (Downloads row menu) | P2 | done — 2026-12-02 (G1): force start, force recheck, copy/move/rename, export single, properties, redownload plain + with options, refresh link, move up/down; row menu in the v2 list |
| UX-15 Per-download scheduler (add single download to scheduler from row menu) | `:feature-downloads` + `:core-engine` (scheduler) | P2 | done — 2026-12-03 (driver wired: `ScheduleDriver` drives both runners on service start + 60 s tick + network change, exact-alarm re-arm at boot and after every evaluation, WorkManager 15-min periodic fallback when the grant is missing; `ScheduleDriverTest` 9/0 + neighbours 22/0; save-path re-arm 2026-12-03: `DownloadsListViewModel.saveSchedule`/`removeSchedule` call the `rearmSchedules` seam (`scheduleDriver.rearmAlarms()`) after the persist, so a save while the service is dead and the grant is missing arms the fallback tick immediately; `DownloadsListTest` 32/0 incl. 4 new re-arm tests + `UiRoutingTest` 2/0; queue-save-path re-arm 2026-12-03: `MainActivity` SchedulerScreen `onSave` calls `scheduleDriver.rearmAlarms()` (Hilt field injection, same module) after `queueRepository.update(...)`, best-effort, so a queue schedule saved while the service is dead and the grant is missing arms the fallback tick immediately; `ScheduleDriverTest` 11/0 incl. 2 new queue-save re-arm tests; v2 reachability 2026-12-03 (R-4 fix): the v2 `DownloadsScreen` row menu now has a "Schedule" action (13th, after "Redownload with options") opening the existing `ScheduleDialog`; save/remove go through `NeoViewModel` (`DownloadCommands.setSchedule`/`clearSchedule` + the `rearmSchedules` seam wired in `MainActivity` to `scheduleDriver.rearmAlarms()`) — the same persist + re-arm `DownloadsListViewModel.saveSchedule` performs, through the v2 screen's own engine seam instead of the unhosted ViewModel (hosting that ViewModel would have dragged `ListPreferences`/`QueueRepository`/`LinkHealthStore` into the v2 list for one dialog); `NeoViewModelScheduleTest` 7/0 + `DownloadsScreenScheduleTest` 4/0 (menu → dialog → save/remove) + neighbours `ArchitectureTest` 14/0 + `UiRoutingTest` 2/0 + `BrowserChromeUiTest` 19/0) |
| UX-16 Post-download file ops (decrypt AES file with key/IV dialog, merge split files, force-merge) | `:feature-downloads` + `:core-engine` | P2 | done — 2026-12-02 |
| UX-17 Import downloads (1DM format list, URL list with hide-duplicates + skip server check, single link) | `:feature-downloads` + `:app` (Downloads overflow) | P2 | done — 2026-12-02 (G1): import dialog (pasted links + hide-duplicates + skip-server-check) + DownloadLinkImporter (URL list + name|url 1DM format) |
| UX-18 Export download links (export list's links to file/share) | `:feature-downloads` (Downloads overflow) | P2 | done — 2026-12-02 (G1): export dialog (Copy + Share) + DownloadLinkExporter (name|url lines); exportLinks in the VM + commands |
| UX-19 Batch download (URL pattern: digit sequences, case-sensitive, discard duplicates, advance options) | `:feature-downloads` (Downloads → Batch) | P2 | done — 2026-12-02 (G1): URL pattern field in BatchAddScreen (expand via PatternExpander, max 100) + advance options (parts, speed limit, method) + import options |
| UX-20 Storage info (screen showing downloads' storage use) | `:app` + `:feature-downloads` (Settings → Downloads) | P2 | done — 2026-12-02 (G1): StorageScreen existed (Phase 3.10); G1 added the download-folder (SAF) section — choose/clear folder + persisted grant |
| UX-21 Battery-optimization prompt (guide user to exempt app, view-steps-online, don't-show-again) | `:app` (Downloads / first-run) | P1 | done — 2026-12-02 (G1): battery prompt dialog (OEM steps for the Poco M3 + open-settings + don't-show-again via batteryPromptDismissed) |
| UX-22 Folder permission (SAF) (give-folder-permission flow for download folder) | `:app` (Downloads → folder settings) | P1 | done — 2026-12-02 (G1): SAF folder row in StorageScreen + SAF picker in the editor; persistable URI permission; MediaStore folder-name scope documented |
| UX-23 A/V links chooser dialog (separate audio + video link fields — UI for §26 A/V split) | `:feature-downloads` (download editor) | P1 | done — 2026-12-02 |

### Capture / Grabber

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-24 Multi-link download (all links on page — parts, speed limit, advance method, capture-page-title) | `:feature-browser` + `:feature-downloads` (browser menu → media sheet) | P2 | done — 2026-12-02 (GrabberMultiDialog + GrabberRepository.multiLinkRequests + EnqueueRequest.speedLimitBytesPerSec) |
| UX-25 Multi-post download (media from several posts — select-all, skip existing, post title as filename, Wi-Fi-only) | `:feature-browser` + `:feature-downloads` (media sheet) | P2 | done — 2026-12-02 (multiPostRequests: skip-existing by filename, post title, Wi-Fi-only) |
| UX-26 Facebook downloader (list videos on a Facebook page, download selected — select-all, title-as-filename, Wi-Fi-only) | `:feature-browser` + `:feature-downloads` (media sheet) | P2 | done — 2026-12-02 (FacebookSource separate module; no API/login/scraping) |
| UX-27 MEGA downloader (MEGA login token entry, folder download with file picker) | `:feature-browser` + `:feature-downloads` (media sheet / add-download) | P2 | done — 2026-12-02 (G1): MegaSource module (file+folder links, no API/login/decryption) + MEGA dialog in the Grabber (token entry via MegaTokenStore + picked links → §9 hand-off); MegaSourceTest 6/0 |
| UX-28 HLS AES key management (AES keys list for encrypted HLS, update-key dialog key+IV base64) | `:feature-browser` + `:feature-downloads` (media sheet / download editor) | P1 | done — 2026-12-02 (HlsAesKeyStore DataStore + HlsKeysDialog + engine fetchKey/fetchKeyIv store-first) |
| UX-29 Grabber recursion level (recurse into same-domain pages to a chosen level) | `:feature-browser` + `:app` (Grabber screen) | P2 | done — 2026-12-02 (MediaProber.fetchPageLinks, same-domain, clamped to 3; GrabberScreen stepper) |
| UX-30 Grabber thread count (set Grabber thread count) | `:feature-browser` (Grabber screen) | P2 | done — 2026-12-02 (GrabberRepository.threadCount 1–16, resets the pools; GrabberScreen stepper) |
| UX-31 Byte preview (preview captured resource bytes, encoding choice) | `:feature-browser` + `:app` (PageResourceList row) | P3 | done — 2026-12-02 (MediaProber.fetchBytes + host.fetchResourcePreview + BytePreviewDialog UTF-8/hex/base64) |

### Ad-blocker

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-32 Tracker list editor (multi-line text dialog editing tracker domains; caller screen unconfirmed — OQ-3) | `:feature-browser` + `:app` (ad-blocker hosts/trackers editor) | P2 | done — 2026-12-02 |
| UX-33 Ad-blocker maintenance actions (delete filter cache, force-update filters, manage disabled filters, reset to defaults, auto-rebuild hosts every X days, use-hosts-to-block toggle) | `:feature-browser` + `:app` (Settings → Ad-blocker) | P2 | done — 2026-12-02 |

### DDOS / Cloudflare

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-34 Cloudflare issue dialog (challenge detected — issue dialog with live preview: small WebView + progress) | `:fulguris-core` + `:app` (BrowserScreen overlay) | P1 | done — 2026-12-02 |

### Passwords

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-35 Password-manager lock (PIN + biometric unlock, lock on pause, lock-now, change-PIN) | `:feature-browser` + `:app` (Saved Passwords screen) | P2 | not started — Batch K1 |
| UX-36 Password generator + HTTPS-only (generate password on add/edit, HTTPS-only flag per credential) | `:feature-browser` + `:app` (add/edit password dialog) | P2 | not started — Batch K1 |

### Userscripts

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-37 Userscript list bulk actions + update check (enable/disable/delete all, check for updates) | `:feature-userscripts` + `:app` (Userscripts screen) | P2 | not started — Batch K2 |

### Reader / misc

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-38 Reader text-to-speech (read article aloud from reader mode) | `:feature-browser` + `:app` (reader screen) | P2 | not started — Batch K3 |
| UX-39 Hide-element bulk review (approve/reject many hide-element rules at once) | `:feature-browser` + `:app` (hide-element screen) | P2 | not started — Batch K3 |
| UX-40 Data usage limit + session stats (MB cap, mobile data, include upload, session period start/end, reset session, current-session usage) | `:core-engine` + `:feature-downloads` + `:app` (Settings → Data usage) | P2 | not started — Batch K3 |

### Settings / theme / help

| Feature | Owner | Priority | Status |
|---|---|---|---|
| UX-41 Theme download / import / export / share / submit (theme list with those actions) | `:app` (Settings → Theme) | P2 | not started — Batch J |
| UX-42 Alternate app icons (app-icon chooser, several launcher icons) | `:app` (Settings → Appearance) | P2 | not started — Batch L |
| UX-43 Settings search (search within Settings) | `:app` (Settings) | P2 | not started — Batch J |
| UX-44 Help / FAQs / tutorial / community / About (help entries, FAQ list, video-tutorial link, community links, About dialog) | `:app` (Settings → Help / About) | P3 | not started — Batch L |
| UX-45 Background-download troubleshooter (fix background downloading / scheduler-not-working help flows, open right system settings) | `:app` (Settings → Help) | P2 | not started — Batch L |
| UX-46 Feedback / copyright (submit feedback: category, device info, screenshot; copyright-info dialog) | `:app` (Settings → Help) | P3 | not started — Batch L |
| UX-47 Clear app data & cache (in-app clearing of app's own data and cache) | `:app` (Settings → Advanced) | P3 | not started — Batch L |
| UX-48 Save tokens (save-tokens action; exact use unconfirmed, most likely site login tokens — OQ-2) | `:app` (Settings) | P2 | not started — Batch J |
| UX-49 Dropbox link (Dropbox token entry; exact use unconfirmed — backup destination or cloud source — OQ-1) | `:app` (Settings) | P2 | not started — Batch L |
