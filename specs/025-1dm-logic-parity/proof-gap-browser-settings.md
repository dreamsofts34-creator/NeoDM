# Proof — F-BROWSER-SETTINGS lane (NeoDM Spec 025)

Lane: browser settings + pipeline gaps (lane-1 audit A1–A5, A7, A8, A10, A11, A14; B2–B5; C3, C4; Gap 12).
Date: 2026-12-03. No push, no CI, no SSH/VPS (per brief). Clean-room: 1DM's logic reimplemented in NeoDM's own code; no 1DM code/strings/assets copied.

## How the audit was re-verified

Every gap was re-verified against the current tree before editing, then
confirmed (or corrected) against 1DM 20.0 bytecode with
`/home/hatch/Android/sdk/build-tools/36.0.0/dexdump -d` on
`~/workspace/research_notes/1dm/1dm-20.0-base.apk` (11 dex files;
`classes.dexdump` kept at `~/workspace/tmp/classes.dexdump` for the
record). Two audit premises were WRONG and are corrected below (A8,
A14); two "missing" 1DM traces were FOUND (C3's `applyForNavigation`,
B4's `i.m70` surrogate factory); one audit P1 (hints never sent under
default prefs) is 1DM's own default behaviour, not a divergence.

Dalvik note (learned while reading): `if-nez` branches when the value
is NOT zero; `if-eqz` branches when zero. All readings below use the
corrected semantics, cross-checked against the API-level branches in
the same methods.

## Fixes (with root cause)

### A1 — per-site settings applied AFTER the first request — FIXED
Root cause: `WebPageTab.loadUrl` applied no settings; the first
application was `onPageStarted`. Link clicks never go through
`loadUrl` at all (`shouldOverrideUrlLoading` returns false and the
WebView loads directly), so their first request also ran under the
previous page's settings. 1DM applies them in `shouldOverrideUrlLoading`
(`setUserAgentAndWebViewSettingsBasedOnSiteSettings`, before the
navigation is allowed) and in `loadUrl` before the load.
Fix (WebPageTab seam — flagged per brief):
- `WebPageTab.loadUrl(aUrl, applySettings = true, onLoadComplete = null)`
  calls `applyPerSiteSettingsForNavigation(aUrl)` before
  `webView.loadUrl` (special URLs excluded; they never reach the WebView).
- `WebPageClient.finishOverrideUrlLoading` calls
  `applyPerSiteSettingsForNavigation(url)` when a main-frame navigation
  proceeds in this WebView (the link-click path).
- `onPageStarted` still re-applies as the safety net for cache/history
  loads that skip the intercept.
Tests: existing applier tests cover the apply itself; no dedicated
WebPageTab harness exists for `loadUrl` ordering (noted in §Open items).

### A2 — step-15 reload branch dead — FIXED
Root cause: `reload()` passed the tab URL to `applyPreferences`, so the
applier's explicit-URL branch always won and the reload branch
(global block-images) never fired. Bytecode (`LightningView.
initializePreferences`, offsets 0144–016f): non-empty URL param →
per-site for that URL; empty param + reload → global block-images pref;
empty param + not reload → per-site for the current URL.
Fix (WebPageTab seam): `reload()` now calls
`applyPreferences(settingsTarget, url = null, reload = true)` (the
effective URL still falls back to `target.currentUrl` for the other
steps) and passes `applySettings = false` to `loadUrl`, so the
non-reload apply inside `loadUrl` does not undo the reload branch.
Tests: `WebViewSettingsApplierTest` — the existing "reload path uses
the global image pref" test pins the applier half (url=null + reload
→ global).

### A4 — multi-window guard — RECORDED DIVERGENCE, no code change
Dex (`initializePreferences` offset 017d): 1DM sets
`setSupportMultipleWindows(pref)` directly, with NO guard. NeoDM's
`!modifiesHeaders` guard is a NeoDM-only divergence — but it is
load-bearing: on WebViews WITHOUT the custom-header / multi-profile
features the headers ride the `loadUrl` map, and that path broke page
history (#414/#743). On modern WebViews `requestHeaders` is cleared
and the pref rules, exactly as in 1DM. The guard stays; the §1
step-17 row is annotated with the divergence + rationale.

### A5 — wide viewport undone on page start — FIXED
Root cause: `WebPageClient.applyDesktopModeIfNeeded` unconditionally
set `useWideViewPort = false` first, then maybe `true` for desktop
mode; it runs in both `onPageStarted` and `onPageFinished`, after the
applier's step 18.
Fix (`WebPageClient.kt`): the unconditional `false` write is removed;
the method only ever forces `true` for desktop mode with a custom
width. Step 18 is now the baseline writer (no stale-`true` risk: step
18 resets it on every navigation). The `onPageStarted` "final writer"
comment is corrected.

### A7 — autofill + save-form-data collapsed into one pref — FIXED
Dex: step 2 reads field `Li/w53;.ۦۡ�` (field@b15c, loader key
`"system_autofill_enabled"`, default true); step 12 reads
`Li/w53;.ۦۤ۬ۗ` (field@b189, loader key `"password"`, default true).
Two distinct prefs; NeoDM drove both from `savePasswordsEnabled`.
Fix: new `FulgurisCorePreferences.autofillEnabled` with the interface
default `get() = savePasswordsEnabled` (all existing implementations
— host `NeoFulgurisPrefs`, test fakes — compile unchanged; behaviour
is identical until the host wires a real pref). Applier step 2 reads
`prefs.autofillEnabled`; step 12 keeps `prefs.savePasswordsEnabled`.
Tests: `WebViewSettingsApplierTest` — split test (autofill off,
save-form-data on) + delegation test (save-passwords off →
autofill off).

### A8 — incognito DOM-storage pref identity — VERIFIED CORRECT, no code change
The audit asked whether `f12931` is the global block-images pref.
Dex CONFIRMS it: `initializeSettings` reads `Li/w53;.ۦۢ�`
(field@b160, loader key `"cb_images"`, `<init>` default false),
xors it, stores it as `domStorageEnabled`; the same field is the
global fallback of the per-site `getBlockImages()` resolver
(`Li/w53;.ۦۖ�(String,Z)`, code address 59d760). NeoDM's
`domStorage = !blockImagesGlobal = loadImages` is exactly 1DM.
Only the applier comment was updated to cite the confirmation.

### A10 — `onScaleChanged` 2.5% threshold defeated — FIXED
Root cause: `zoomScale` was initialised to `0.0f` in
`WebPageClient.kt:192`; the first change computed
`100 / 0.0f * newScale` = infinity > 2.5%, so it always fired the
text-reflow JS.
Fix: initialise `zoomScale = 1.0f` (a WebView's default scale).
No unit test: no `WebPageClient` harness exists (it needs a live
`WebPageTab` + host); the fix is one literal, provable by the
arithmetic above. Noted in §Open items.

### A11 — `applyUserAgentMetadata` ignored the UA/metadata — FIXED
Dex (`LightningView.applyUserAgentMetadata`, code address 2acf70):
feature check (`USER_AGENT_METADATA`) → `isDesktopUserAgent(ua, meta)`
→ `buildUserAgentMetadata(ua, isDesktop, prefString)` → apply via
the WebSettings adapter; null build → return; everything in
try/catch. `buildUserAgentMetadata` parses the Chromium full version
from the UA, the major version, the greased Chrome brand list, the
platform, Wow64, platform version, architecture, model and bitness.
Fix (WebPageTab seam):
- New pure builder `buildUserAgentMetadataFromUa(ua, isDesktop)` in
  `UserAgent.kt` (same derivation; null when the Chromium version or
  the platform is blank, as in 1DM) + `WebSettings.
  setUserAgentMetadataFromUa(ua, isDesktop)` (feature-gated,
  try/catch).
- Both call sites now use it: the `settingsTarget.
  applyUserAgentMetadata()` seam AND `setUserAgentForPreference()`
  (the second reduced-hints call site found during compilation).
  The API-33 gate is gone — the feature check is the gate, as in 1DM.
- `setReducedClientHints()` is left in place (now unused by these
  two call sites; kept for callers that explicitly want reduced hints).
Tests: new `UserAgentMetadataTest` (7 tests: mobile/desktop/WOW64
metadata, null build, platform values, version padding, bitness/arch).

### A14 — JS default for unknown sites — VERIFIED CORRECT, no code change
The DECOMPILE reading ("default off") was WRONG. Dex (resolver
`Li/w53;.ۦۙۚ(String,Z)`, code address 59d850): per-site
`getJavascript()` 1 → true, 0 → false, else/unset/null → global
field `ۦۡ�` (field@b159), loaded from SharedPreferences key
`"cb_javascript"` with `<init>` default TRUE. NeoDM's per-site
default `true` matches. Verified nuance, NOT implemented: 1DM calls
the resolver with `!reload`, so on reload the GLOBAL pref wins over
the per-site row; NeoDM has no global JS pref, so there is nothing to
prefer — the per-site value (default true) is used on reload too.

### Step-18 two-prefs nuance (found during verification) — FIXED
Same class as A7: 1DM has separate wide-viewport pref `w53.ۦۡ�`
(field@b154, key `"wideViewPort"`, default true) and overview pref
`w53.ۦۡ�` (field@b15a, key `"overViewMode"`, default true); NeoDM
drove both from `overviewModeEnabled`.
Fix: new `FulgurisCorePreferences.wideViewportEnabled` with the
interface default `get() = overviewModeEnabled`; the applier reads
it for `setUseWideViewPort`, `overviewModeEnabled` keeps driving
`setLoadWithOverviewMode`. Tests: split + delegation tests in
`WebViewSettingsApplierTest`.

### Hints P1 (#15, "Sec-CH-UA never sent under default prefs") — VERIFIED 1DM BEHAVIOUR, no code change
Dex: 1DM's `syncChromeClientHintHeaders` (code address 2af958) gates
on XRW presence exactly as NeoDM does, AND 1DM's `applyGlobal`
(Map, w53) → `applyGlobal(Map, boolean, String)`: removal off +
no configured identity → the XRW entry is REMOVED from the map →
hints gated off. 1DM also never sends the hints by default; they
flow only when removal is on (XRW="" present) or an identity is
configured. NeoDM matches 1DM exactly here.

### B2 — `httpsEverywhere` pipeline consult — FIXED
Root cause: the `DomainSettings.httpsEverywhere` accessor existed;
zero production callers; the pipeline never consulted it.
Dex check: `WebsiteSettingsInfo.getHttpsEverywhere()` has NO call
sites in ANY of the 11 dex files of 1DM 20.0 — the accessor is dead
there. This fix therefore implements the FEATURE_MAP §28 design the
accessor exists for (and the `DomainSettings` KDoc's "the upgrade
step lives in the request pipeline"), going one step beyond what
1DM 20.0 actually does; the parent can drop it if strict 20.0
parity is preferred over the §28 design.
Fix: new `RequestPipeline` ctor param `httpsEverywhereForPage:
(String) -> Boolean = { false }`, wired in `WebPageClient` from
`domainSettings.httpsEverywhere(hostOf(pageUrl))`. In step 6, a new
main-frame `http:` navigation for an opted-in site is answered with
the self-redirecting skip page to the `https:` URL (scheme swap
only; `location.replace` adds no history entry; localhost-processed
URLs never upgrade; redirect legs never upgrade — `isNewNavigation`
is false for them). No host edit needed.
Tests: `RequestPipelineTest` — upgrade answers with the skip page
(engine never consulted), https untouched, opt-out untouched,
subresources untouched, `upgradeToHttps` preserves host/path/query.

### B3 — subdomain walk-up live — FIXED (store path) + HOST ONE-LINER PENDING
Root cause: `SiteSettingsResolver.resolve()` existed but the live
path `NeoDomainSettings.siteSettings(host)` (host inner class) did
exact-host lookup only. A walk-up-aware `Map` return was REJECTED:
the host's `refreshSiteSettings` does `siteSettings + (key to
settings)` and Kotlin `Map.plus` copies entries into a plain map,
silently losing walk-up after any site-settings edit.
Fix: `BrowserPrefsStore.get(host)` now returns
`SiteSettingsResolver.resolve(canonicalPermissionHost(host), all)`
(the store path — used by `siteSettingsFor(host)` and the settings
UI). The live browsing path still needs the host one-liner below
(F-HANDOFF owns the host file; the parent applies it after F-HANDOFF
lands).
Tests: `BrowserPrefsSiteSettingsTest` — walk-up test (parent row
applies to `a.b.`/`b.`; exact row wins; unrelated host gets defaults).

### B4 — static `i.m70` check unwired — DECODED, accepted gap for this lane
Dex (`Li/m70;.ۦۖ�(String)`, classes10.dex, 1982 insns): the static
check is the ad-blocker's SURROGATE/REDIRECT-resource factory — it
maps well-known tracker/ad script filenames to neutered placeholder
responses (`hd-main.js`, `addthis_widget.js`, `outbrain-widget.js`,
`noop-0.5s.mp3`, `amazon_ads.js`, `monkeybroker.js`,
`doubleclick_instream_ad_status.js`, `chartbeat.js`,
`click2load.html`, `google-analytics_cx_api.js`, `nobab.js`,
`google-analytics_inpage_linkid.js`, `ampproject_v0.js`,
`noeval.js`, `ligatus_angular-tag.js`, `html-load.js`,
`noop-0.1s.mp3`, `google-ima.js`, `popads.js`,
`noeval-silent.js`, `1x1.gif`, `32x32.png`, `popads-dummy.js`,
`googletagmanager_gtm.js`, `scorecardresearch_beacon.js`,
`amazon_apstag.js`, `2x2.png`, `nofab.js`,
`google-analytics_analytics.js`, `noop-1s.mp4`, …). Wiring it
means the filter engine must serve surrogate responses for
redirect rules — engine work, outside the settings/pipeline lane.
The pipeline seam (`staticUrlResponse`, default null) already exists
for a future engine to plug in. No code change in this lane; the §2
step-3 row is annotated.

### B5 — hint waiter never passed to step-12 — FIXED (as the document-hints await)
Dex: 1DM's waiter is `AdBlock$ResourceTypeHintWaiter`, an interface
with a single no-arg `awaitHint()`. The implementation (`Li/es3;`)
carries (client, UserScriptAPI, document generation, URL, step-11
hint); its `awaitHint()` delegates to
`LightningView.awaitResourceTypeHint(ue7, generation, url)` →
`DocumentResourceHints.await(generation, url, BooleanSupplier)`:
poll every 20 ms (`HINT_POLL_NANOS = 0x1312d00` ns) for up to 200 ms
(`0xbebc200` ns inline), returning the document-reported hint when
it appears, null when the generation goes stale (the supplier is
"the UserScriptAPI's generation != requested generation"), the
thread is interrupted, or the timeout elapses; non-http URLs and
generation < 0 return null immediately.
What the waiter awaits is the DOCUMENT-reported hint — NOT the
engine compile. That distinction killed the literal audit plan
(threading the step-10 document generation into
`ResourceTypeHintWaiter.awaitHint`): the waiter's generation is the
ENGINE's compile generation (`adBlock.engine.
completedBaseGeneration`), a different counter — passing the
document generation (0, 1, 2… per navigation) would silently disable
the engine hint after the first navigation. That threading was NOT
done; the reason is recorded here.
Fix (in my files):
- `ReportedResourceHints.awaitHint(url, generation, isStale,
  timeoutMs = 200, pollMs = 20)` — the 1DM await (wait/notify on
  the hints monitor; `record()`/`clear()` notify). http(s)-only,
  generation < 0 → null, stale-abort, timeout → null.
- `RequestPipeline` gains `awaitReportedHint: ((String, Long) ->
  ResourceTypeHint?)? = null`; step 11 consults it (ad-block on
  only, when nothing was reported yet) before the engine hint; a
  null await falls back to the engine hint. Wired in `WebPageClient`
  to `reportedHints.awaitHint(url, documentGeneration.current)
  { documentGeneration.current != generation }`.
- The step-12 waiter object itself (`es3`) is internal to the
  engine's decide; the host-supplied decide lambda cannot take a
  waiter param without a host signature change — the pipeline now
  hands the decide the awaited hint, which is the same value the
  waiter would have resolved. The exact host line for a future
  waiter-object pass is in §Host one-liners (informational).
Tests: `ReportedResourceHintsTest` — 8 new await tests (immediate
hit, timeout, mid-wait wake, stale abort, gen < 0, non-http,
older-generation entry ignored, stale-report dropped);
`RequestPipelineTest` — 3 new step-11 tests (awaited hint wins,
not consulted when ad-block off, await miss falls back to the
engine hint).

### C3 — `RequestedWithHeaderPolicy.applyForNavigation` dead code — FIXED
Root cause: the applier's per-navigation header pass called
`applyGlobal` (the global decision); `applyForNavigation` (with
the sport5/kissanime exceptions) had zero production callers. The
audit's "no 1DM trace" was WRONG: 1DM HAS it — public
`applyForNavigation(Map, String, w53)` with THREE call sites:
`LightningView.loadUrl(String)`,
`getRequestedWithHeader(String, String)`, and
`LightningWebClient.handleRequestedWithAndLoadUrl(...)` — i.e. per
NAVIGATION, while `applyGlobal(Map, w53)` is called once from
`initializePreferences` (step 5). The public version first consults
the per-site tri-state `getRemoveIdentifyingHeader()` (a Batch J
item — NeoDM passes the global flag until then) and the global
remove pref, then delegates to the private overload with the
sport5/kissanime exceptions.
Fix: the applier's instance `computeHeadersMap(url)` now calls
`applyForNavigation(headers, url, removeIdentifying, null)` with
the effective URL. The companion `computeRequestHeaders` (pure /
global paths — `fallbackPrivacyHeaders`) keeps `applyGlobal`.
Observable only for `kissanime.ru` with null identity (stripped
even when removal is off — and the hints then flow) and for
`sport5.co.*` with removal on + null identity (entry removed → hints
removed); all other hosts are unchanged.
Tests: `WebViewSettingsApplierTest` — kissanime + sport5 tests.
Open corner (not changed): the sport5 + removal-on + null-identity
outcome ("entry removed") follows NeoDM's policy object as written;
1DM's private-overload register allocation for that branch was not
fully resolved — if Batch J revisits the policy, re-check it.

### C4 — page-start callback never armed — RESOLVED BY DESIGN, no production wiring
Dex: `LightningWebClient.processPageStartCallback()` atomically
`getAndSet(null)`s the `onPageStartCallback` `AtomicReference<Runnable>`
and runs it once; it is called at the start of
`shouldInterceptRequest`. The ONLY producer is the mail/intent
branch of `shouldOverrideUrlLoading`: when a URL will be handled
externally, it arms `new Li/ds3;(client, view, url)` — a Runnable
whose two cases run `lambda$applyTranslationSettings$5` (translation
settings) or `lambda$shouldOverrideLoading$23` (a navigation
continuation). Neither exists in NeoDM (no translation feature;
mail/intent navigation is handled by the host's client), and A1's
direct application makes a settings re-apply redundant. The slot
stays as a one-shot hook for future producers; the existing
`RequestPipelineTest` step-2 test ("runs once then clears") proves
the semantics. No production wiring was added — arming it from
`loadUrl` to re-apply settings would have duplicated A1 on the
network thread (where `WebSettings` writes are unsafe).

### Gap 12 — loadurl skip passes the URL as its own page URL — FIXED (pipeline + adapter + facade) + HOST ONE-LINER PENDING
Root cause: `AdBlock.getUrlSkipTarget(tabId, url, blocked)` →
`engine.getUrlSkipTarget(url, url)`; the engine uses the page URL
for `isThirdParty(url, pageUrl)` and domain-restricted rule matching,
so third-party rules could never match (a URL is never third-party
to itself). Dex: 1DM's `AdBlock.getUrlSkipTarget(tabId, url, blocked)`
does NOT do this — it looks the tab's page state up via
`delegate.getPageState(tabId, url)` and matches skips against the
page's DOCUMENT REQUEST (the page being left).
Fix: the skip is now resolved with the page the navigation came
FROM — the pipeline's `pageUrl` parameter (the tab's URL as the
client knew it when the intercept started). For a typed URL / reload
that IS the destination (loadUrl set it first), so nothing changes
there; for a link click it is the source page — the context the skip
rules match against. (Note: `effectivePageUrl` would have been the
destination in both cases — passing it would NOT have fixed
anything; the parameter is the fix.)
- `NetworkAdBlock`: new 4-arg `getUrlSkipTarget(tabId, url, pageUrl,
  blocked)` with a default delegating to the 3-arg (fakes keep
  working); the pipeline calls the 4-arg.
- `FilterEngineAdBlock`: new optional last ctor param
  `skipTargetWithPage` (preferred when wired, else the 3-arg
  `skipTarget`); the 3-arg override now delegates to the 4-arg with
  pageUrl=url.
- `AdBlock` facade: new 4-arg `getUrlSkipTarget(tabId, url, pageUrl,
  blocked)` → `engine.getUrlSkipTarget(url, pageUrl)`; the 3-arg
  delegates to it with pageUrl=url.
- The host's `skipTarget` lambda still calls the facade's 3-arg
  form, so the fix is live as far as the host seam; the host
  one-liner below completes it.
Tests: `RequestPipelineTest` — 2 new step-13 tests (source page
recorded for a link-click-style navigation; destination for a typed
navigation); `FilterEngineAdBlockTest` — 3 new tests (page-aware
lambda preferred, 3-arg fallback, 3-arg delegates with pageUrl=url);
`AdBlockFacadeTest` — 1 new test (4-arg with a different page URL
resolves the same fixture target).

## Host one-liners (for the parent, after F-HANDOFF lands — NOT applied here)

B3 — live browsing path (`FulgurisBrowserHost.kt`, inner class
`NeoDomainSettings`, ~line 811; add the import if missing):
```kotlin
fun siteSettings(host: String): SiteSettings =
    SiteSettingsResolver.resolve(canonicalPermissionHost(host), siteSettings)
```
(replaces `siteSettings[canonicalPermissionHost(host)] ?: SiteSettings()`).

Gap 12 — skip lambda (`FulgurisBrowserHost.kt`, ~line 320):
```kotlin
skipTarget = { tabId, url, blocked -> adBlock.getUrlSkipTarget(tabId, url, blocked) },
```
becomes:
```kotlin
skipTargetWithPage = { tabId, url, pageUrl, blocked -> adBlock.getUrlSkipTarget(tabId, url, pageUrl, blocked) },
```
(keep the 3-arg `skipTarget` as the fallback; the adapter prefers
`skipTargetWithPage` when present.)

B5 (informational, NOT required): a future waiter-object pass would
need the host's `decide` lambda to accept the step-11 hint's waiter;
the pipeline already hands the decide the awaited hint, so this is
not a gap — do not change the decide signature for it.

## Files changed (production)

| File | Change |
|---|---|
| `fulguris-core/.../FulgurisCorePreferences.kt` | `autofillEnabled` (default `= savePasswordsEnabled`, A7), `wideViewportEnabled` (default `= overviewModeEnabled`, step-18) |
| `fulguris-core/.../view/WebViewSettingsApplier.kt` | step 2 `autofillEnabled`; step 18 `wideViewportEnabled`; steps 3–5 `applyForNavigation` (C3); A8/A14/A4 comments (dex confirmations + recorded divergence) |
| `fulguris-core/.../view/WebPageClient.kt` | `zoomScale = 1.0f` (A10); `applyDesktopModeIfNeeded` no longer clears the viewport (A5); pipeline wiring: `httpsEverywhereForPage` (B2), `awaitReportedHint` (B5); `finishOverrideUrlLoading` applies per-site settings for link clicks (A1) |
| `fulguris-core/.../view/WebPageTab.kt` (seam) | `loadUrl` applies per-site settings first (A1, `applySettings` flag); `reload` passes `url = null` + `applySettings = false` (A2); `applyUserAgentMetadata` + `setUserAgentForPreference` build UA-derived metadata (A11) |
| `fulguris-core/.../utils/UserAgent.kt` | `buildUserAgentMetadataFromUa` + `setUserAgentMetadataFromUa` + UA parsers (A11); `setReducedClientHints` kept (unused by the two call sites now) |
| `fulguris-core/.../pipeline/RequestPipeline.kt` | `httpsEverywhereForPage` + step-6 upgrade (B2); `awaitReportedHint` + step-11 await (B5); step 13 passes the source `pageUrl` (Gap 12); `upgradeToHttps` helper |
| `fulguris-core/.../adblock/NetworkAdBlock.kt` | 4-arg `getUrlSkipTarget` with default (Gap 12) |
| `fulguris-core/.../adblock/FilterEngineAdBlock.kt` | `skipTargetWithPage` param + 4-arg override (Gap 12) |
| `fulguris-core/.../pipeline/ReportedResourceHints.kt` | `awaitHint` (200 ms / 20 ms, B5) + `notifyAll` in `record`/`clear` |
| `feature-browser/.../adblock/AdBlock.kt` | 4-arg `getUrlSkipTarget` (Gap 12) |
| `app/.../neo/BrowserPrefsStore.kt` | `get(host)` walks up via `SiteSettingsResolver` (B3) |

## Files changed (tests)

`WebViewSettingsApplierTest` (+6), `RequestPipelineTest` (+10),
`ReportedResourceHintsTest` (+8), `FilterEngineAdBlockTest` (+3),
`UserAgentMetadataTest` (new, 7), `AdBlockFacadeTest` (+1),
`BrowserPrefsSiteSettingsTest` (+1). No test was weakened, deleted
or skipped.

## Test runs (scoped, delta-only; shared 2048m daemon)

Shared daemon flags: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`. Counts parsed
from JUnit XML with ElementTree; XML freshness verified by mtime.
Logs: `~/workspace/tmp/lane-core.log`, `lane-browser.log`,
`lane-app.log`.

| Run | Result | Counts (tests / failures / skipped) |
|---|---|---|
| `:fulguris-core:testDebugUnitTest` (7 classes) — attempt 4, green | BUILD SUCCESSFUL in 28s | 140 / 0 / 0 — WebViewSettingsApplierTest 37, RequestPipelineTest 51, ReportedResourceHintsTest 17, FilterEngineAdBlockTest 13, ResourceTypeHintWaiterTest 4, UserAgentMetadataTest 7, RequestedWithHeaderPolicyTest 11 (XMLs ~2 min old at count time) |
| `:feature-browser:testDebugUnitTest` (AdBlockFacadeTest) | BUILD SUCCESSFUL in 1m 49s | 12 / 0 / 0 |
| `:app:testDebugUnitTest` (BrowserPrefsSiteSettingsTest) | BUILD SUCCESSFUL in 1m 26s | 4 / 0 / 0 |
| **Total** | | **156 / 0 / 0** |

Fix rounds on the way (all in the same batch, no test touched):
1. Compile error — Kotlin's `Any` hides `wait/notify/notifyAll`
   (cast to `Object`); trailing lambda bound to `pollMs: Long`
   instead of `isStale` (named arg); a second
   `setReducedClientHints` call site in `setUserAgentForPreference`
   (also switched to the UA-derived metadata).
2. Test-compile error — `FakePrefs` is final (made `open`).
3. One test failure — `platformValueFromUa` checked "Mac OS X"
   before iPhone, so an iPhone UA read as macOS (order fixed: iOS
   tokens first).

## Open items / follow-ups (not mine to decide)

- Host one-liners above (B3 live path, Gap 12 skip lambda) — parent
  applies after F-HANDOFF lands.
- A10 has no unit test (no `WebPageClient` harness exists); the fix
  is one literal, provable by the `100 / 0.0f` arithmetic.
- A1's `loadUrl` ordering has no dedicated `WebPageTab` harness test
  (the applier itself is covered); a tab-level ordering test needs
  the same harness as A10.
- Adjacent quirk found, NOT changed: the applier's
  `getClientHintPlatformValue` checks "Mac OS X" before iPhone, so
  an iOS UA gets platform `"macOS"` in the Sec-CH-UA header (the new
  metadata builder checks iOS first). Only reachable with a custom
  iOS UA (NeoDM is Android-only); fixing it needs its own applier
  test change — flag for the next applier touch.
- The §21 "Subdomain inheritance" row keeps its Batch J gate
  (`isUseForSubDomain()`): this lane ships the walk-up without the
  gate, per the Batch A stub's design; Batch J still owns the gate.
- `setReducedClientHints()` is now unused by the two metadata call
  sites; left in place (a public util — remove only if nothing else
  adopts it).
