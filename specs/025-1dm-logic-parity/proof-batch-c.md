# Proof — Spec 025 Batch C: Ad-block engine + popup native layer

Date: 2026-12-02. Lane: Batch C (agent 7a16b7ba). Status: **DONE — 68/68 rows**
(§7: 57 + §8-native: 9 + UX-32 + UX-33).

## What was built

The real 3-engine filter compiler (base / manual / temp, OUR OWN binary
format `NDMF` v1, staging + `FileLock` + atomic rename, generation
counters — a request always uses the last completed generation), the
1DM-shaped `AdBlock` facade, the Room list store (`filter_lists.db`,
exact 1DM columns + a `licence` field), loadurl/skip as a first-class
rule type, cosmetic filters (versioned cache, async resolution, our own
injector), OUR OWN scriptlet catalog + redirect resources, and the
native popup layer (three-state per-site policy, global default BLOCK,
one-shot `DISABLE_NEW_WINDOW` veto, blocked-popup notice carrying the
popup URL). It replaces Batch B's `ListAdBlockNetworkAdapter`
(hostname-list stopgap) behind the same `NetworkAdBlock` seam — the
pipeline itself is unchanged except one line (step 12 gains `tabId`).

## Rows completed: 68/68

- §7 Ad-blocker: **57/57** — facade + 3 engines, page-state cache
  (4/tab, 64 tabs, LRU, `pageStateVersion`), generation counters,
  `badFilters` + single-thread manual executor, filter compiler
  (own binary format), the 4-overload `getNetworkResponse` +
  `getAjaxResponse` / `getDownloadResponse` / `getLoadUrlResponse` /
  `getCosmeticsFilters` / `isBlockAd` / `getUrlSkipTarget` /
  whitelist / badfilter / manual hosts / temp / `clearPageState` /
  cosmetic version, all 20 seed lists (see licence table), the Room
  list store, the migration mapping (first-install no-op — no legacy
  UUIDs exist in this tree), loadurl rules, cosmetics (cache +
  methods), the scriptlet catalog + `click2load.html` + `noop.*` +
  the catalog model, blocking responses (own response / block page),
  `notifyAndReturnBlockingResponse` (noopframe / CORS empty), the
  block page with rule name + allow-once / whitelist actions, the
  subdocument counter + shield icon, rule-name-always-shown, manual /
  temp engines + `hosts.txt`, per-site `isBlockAd`, Settings →
  Ad-blocker screens, the old hostname list replaced by the engine.
- §8-native: **9/9** — `onCreateWindow` steps (a)–(d), the one-shot
  `DISABLE_NEW_WINDOW` flag, `onCloseWindow`, per-site
  `popupHandling` + global default BLOCK, per-site
  `getOpenNewWindow()` + global pref, the blocked-popup notice
  (carries the popup URL, no auto-dismiss before the user reads it).
  Row 1 (the JS `POPUP_OVERRIDE` layer) is Batch D — untouched.
- UX-32 tracker list editor: **done** — Settings → Ad-blocker →
  Tracker list (add/remove manual hosts).
- UX-33 maintenance actions: **done** — update now (+ failures +
  last-updated), delete filter cache, reset to defaults, auto-rebuild
  hosts toggle, use-hosts-to-block toggle, manage disabled filters
  (licence shown, restricted ones need a confirm).

## Filter lists shipped (licence-verified)

Seeded in the store with their EXACT public URLs (FEATURE_MAP §7);
only the verified-compatible ones are enabled by default. The other
15 are seeded DISABLED — never bundled, never downloaded, never
compiled unless the user explicitly subscribes (the UI shows the
licence before enabling; a user-opted-in runtime fetch is the user's
own subscription choice, as in every ad-blocker).

| List | Licence (verified 2026-12-02) | Ships |
|---|---|---|
| Online Malicious URL Blocklist (URLhaus) | CC0-1.0 + MIT | ENABLED |
| Fanboy's Annoyance List | CC BY 3.0 (attribution-only) | ENABLED |
| Easylist Cookie List | CC BY 3.0 (attribution-only) | ENABLED |
| FFAdblock | MIT | ENABLED |
| NeoDM's own list (`neodm-filters.txt`, our own rules incl. the 45 old hostnames as `||host^`) | Ours | ENABLED |

## Lists left out (named gaps — NOT shipped enabled)

| List | Licence | Why |
|---|---|---|
| 1DM filters | Unknown (1DM's own list; URL does not resolve from this VM) | Unverified |
| EasyList, EasyPrivacy, Adblock Warning Removal List | Dual GPL-3.0+ / CC BY-SA 3.0+ | Copyleft (both options) |
| uBlock filters, uBlock Unbreak, uBlock Badware, uBlock Privacy, uBlock Resource abuse, uBlock Annoyances | GPL-3.0 | Copyleft |
| AdGuard Base, AdGuard Mobile Ads, AdGuard Annoyances | GPL-3.0 | Copyleft |
| Peter Lowe's list | No licence statement anywhere (policy page is only an inclusion policy) | Unverified |
| AakList | CC BY-SA 4.0 | Share-alike |
| OISD Abp Full | GPL-3.0 | Copyleft — **this corrects the plan's open-question #1 recommendation ("start with OISD"), which was wrong** |

**AdGuard scriptlets: GPL-3.0 ONLY — NOT shipped.** The
AdguardTeam/Scriptlets repo LICENSE was fetched directly (35,148
bytes): 0 mentions of "Apache", 17 of GPL. The AdGuard EULA's
dual-licence claim (GPLv3/Apache-2.0) does NOT appear in the repo's
LICENSE, so it cannot be relied on. The catalog ships **15 of OUR OWN
scriptlets** (window-open-defuser, noeval, nobab, nofab, analytics
stubs, etc.) + redirect resources (`noop.*`, VAST/VMAP stubs,
1×1/2×2/32×32/3×2 PNGs — our own bytes, verified decodable) +
`click2load.html` (our own HTML). Same catalog model
(kind/name/dialect/functionName/scriptlet/requiresTrust/dependencies/
aliases/code), never AdGuard's code.

## Files changed

### `:feature-browser` — new `com.dreamsofts.neodm.browser.adblock`
- `FilterRule.kt` — rule model + ABP parser (domain/URL/regex/hosts/
  loadurl/cosmetic/badfilter; `#$#` scriptlets + `:style(`/`:has(`
  parse to null, counted — Batch D owns injection).
- `FilterCompiler.kt` — `CompiledFilters` + binary format + staging/
  `FileLock`/atomic rename + `CompiledFilterStore` (generation /
  completedGeneration, `compileAsync` single-thread, `compileNow`).
- `FilterEngine.kt` — three engines + match order (important blocks
  beat exceptions; exception in any engine allows; first block wins
  temp→manual→base) + `getUrlSkipTarget` + `hintFor` + page-state
  cache (64 tabs, 4/tab, LRU) + whitelist + `useHostsToBlock`.
  **Fixed during testing:** `$badfilter` now disables its identical
  twin (was: only the badfilter rule itself was skipped — the twin
  kept blocking). The twin check appends `$badfilter` (`,badfilter`
  when the rule has options) and applies in the block, exception,
  and loadurl loops.
- `FilterDb.kt` — Room `FilterDb` v1 (`filter_sources` with exact
  1DM columns + `licence`, `whitelist`, `manual_filters`) + seed
  (21 rows) + migration map (EMPTY — no legacy UUIDs; first-install
  no-op). BrowserDb is never opened anywhere in the tree, so the
  store does not go there.
- `AdBlockRepository.kt` — `AdBlockStore` + `RoomAdBlockStore`.
- `FilterListSync.kt` — `FilterPrefs` + `FilterListSync` (a download
  is validated by compiling it — a 0-rule file is rejected) +
  `deleteFilterCache` / `resetToDefaults` / `rebuildHosts`.
- `CosmeticFilters.kt` — versioned cache keyed by (URL, version),
  async resolution, own `<style>` injector, reset paths.
- `ScriptletCatalog.kt` — catalog model + 15 own scriptlets +
  redirect resources (incl. VAST/VMAP XML, 2×2/32×32/3×2 PNGs).
- `NeoDmFilters.kt` + `src/main/assets/neodm-filters.txt` — our own
  list (45 hostnames as `||host^` + generic third-party patterns +
  generic cosmetic selectors; no loadurl rules bundled).
- `AdBlock.kt` — facade (1DM-shaped API) + `AdBlockController` +
  `AdBlockUiState` + `BlockResponseKind` + `AdBlockDecision`.
  `start()` seeds, restores the compiled binary or compiles from
  the bundled list, rebuilds hosts when enabled.
- `AdBlockEngineHolder.kt` — process singleton (FilterDb + store +
  prefs + HttpURLConnection fetch, 15s/30s timeouts).

### `:fulguris-core`
- NEW `adblock/FilterEngineAdBlock.kt` — the `NetworkAdBlock` impl
  (delegates to host-supplied lambdas); NEW
  `adblock/ResourceTypeHintWaiter.kt` (generation ≥ 0 else the
  extension hint — never blocks); NEW `adblock/PopupPolicy.kt`
  (`PopupHandling` 0–3, `PopupPolicy.resolve`, pure
  `PopupDecision.evaluate`); NEW `adblock/UrlHosts.kt`.
- EDITED `adblock/NetworkAdBlock.kt` — tab-id overload (default
  delegates) + `allowOnce(url)` / `whitelistSite(host)` (default
  no-ops, for the block-page actions).
- EDITED `pipeline/RequestPipeline.kt` — one line: step 12 gains
  `tabId = tabId`.
- EDITED `pipeline/BlockPageHtml.kt` — the block page carries
  "Allow once" / "Always allow this site" links
  (`neodm://adblock/allow-once?u=…` /
  `neodm://adblock/whitelist?host=…`); a per-site blocked page
  carries no ad-block actions.
- EDITED `view/WebPageClient.kt` — `shouldOverrideUrlLoading`
  intercepts `neodm://adblock/` actions (never a navigation);
  constructor takes `networkAdBlock` (was `configuredAdBlocker`).
- EDITED `view/WebPageTab.kt` — `popupInfo` +
  `recordPopupInfo`/`takePopupInfo` + `@Volatile disableNewWindow`
  one-shot flag + top-level `PopupInfo`.
- EDITED `TabsManager.kt` — `networkAdBlock` passed through.
- EDITED `view/WebPageChromeClient.kt` — `onCreateWindow` in 1DM's
  4-step order (autofill hook var, `takePopupInfo()`, consume the
  one-shot veto, `host.onCreateWindow(…)`).
- EDITED `FulgurisHost.kt` — `onCreateWindow` gains `popupUrl` /
  `disableNewWindow`.
- DELETED `ListAdBlocker.kt`, `ListAdBlockNetworkAdapter.kt` (+ their
  tests) — the hostname-list stopgap is gone. `AdBlocker` interface
  + `NoOpAdBlocker` kept.

### `:app`
- NEW `neo/AdBlockDecisionMapping.kt` — facade decision →
  `NetworkDecision` (BLOCK_PAGE → no own response; NOOP_FRAME/EMPTY
  → own responses; Redirect → catalog resource, unknown name answers
  empty, never fails open) + `noopFrameResponse`/`corsEmptyResponse`.
- NEW `ui/screens/AdBlockerSettingsScreen.kt` — Settings →
  Ad-blocker (lists with licence subtitles + restricted-licence
  confirm, manual rules, hide-element composer, tracker list,
  whitelist, bad filters, maintenance).
- EDITED `neo/FulgurisBrowserHost.kt` — builds the facade via
  `AdBlockEngineHolder` (live per-site + global gates) and the
  `NetworkAdBlock` (decide/skip/cosmetics/hint waiter + block-page
  actions: allow-once = session-only `@@url$document` temp
  exception, whitelist = persisted — both wait until the engine has
  picked the change up, then reload); `popupPolicyFor(domain)` +
  `getOpenNewWindow(domain)`; `onCreateWindow` via
  `PopupDecision.evaluate`; `refreshBlockedCount()` on tab change +
  page finish.
- EDITED `ui/model/NeoState.kt` — `SubPage.AdBlocker`,
  `adBlockController`, `currentPageBlockedCount`, `blockedPopupUrl` +
  `showBlockedPopup(domain, popupUrl)`.
- EDITED `ui/screens/SettingsScreen.kt` — "Ad-blocker" row.
- EDITED `ui/screens/SubScreens.kt` — `SubScaffold` made public.
- EDITED `NeoDmApp.kt` — routes `SubPage.AdBlocker`; the blocked-
  popup snackbar shows the popup URL line above Show / Always allow.
- EDITED `ui/screens/SiteInfoSheet.kt` — "N blocked on this page".
- EDITED `ui/screens/OmniboxBar.kt` — the shield icon (ok-green)
  next to the lock when `currentPageBlockedCount > 0`; tapping it
  opens site info.

## Design decisions (kept)

- The engine lives in `:feature-browser`, wired by `:app` through
  lambdas — `:fulguris-core` cannot see `:feature-browser`; the
  seam stays in `:fulguris-core` and the pipeline never changes.
- Loadurl syntax is NeoDM's own (`$loadurl=TARGET` on a URL
  pattern); the behaviour (skip the ad redirect, answer with the
  target) matches 1DM's.
- Popup policy: three-state `popupHandling` (0 default / 1 allow /
  2 block / 3 ask) + global default BLOCK; DEFAULT falls back to the
  old boolean `popupsAllowed` exception (existing exceptions keep
  working); `allowPopupsForSite()` sets BOTH.
- Blocked counting: the facade records every block into the page
  state (main-frame blocks too — the pipeline's `onBlocked` only
  fires on the notify path), so no double-counting.
- The hint waiter never blocks: it checks the completed generation
  and falls back to the extension hint (the intercept path runs on
  the WebView thread).
- `hostOf` collision: the host keeps importing
  `com.neodm.ui.model.hostOf`; the new fulguris-core `hostOf` is
  NOT imported there (it would break every call site with overload
  ambiguity).

## Caveats / honest notes

- Hide-element entry is a composer (site + CSS selector →
  `domain##selector` manual rule), NOT an on-page picker — the
  picker is Batch D's element picker.
- The §8 step (a) autofill hook is a public no-op `var` until
  Batch K1's PasswordAutofillManager; the call site is built.
- `getOpenNewWindow(domain)` is a query on the host (the policy
  resolver shared with `onCreateWindow`); the tab layer calls
  `onCreateWindow`, which uses the same resolver.
- The cosmetic version is set lazily on first resolution (not in
  `start()`); the tests assert it after resolving.

## Verification

Compile: `:feature-browser:compileDebugKotlin
:fulguris-core:compileDebugKotlin :app:compileDebugKotlin` —
**BUILD SUCCESSFUL** (log `~/workspace/batch-c-compile-all5.log`,
59s; one earlier failure was a `0xDA` literal missing `.toByte()`
in the new PNG byte arrays — fixed, recompiled green; two daemon
failures were environmental — a killed daemon under memory pressure
and journal-lock contention with the G2+H lane — retried once each
per the shared-daemon rule, no code change).

Scoped tests only (fresh log per run, shared 2048m daemon,
`cleanTestDebugUnitTest` + `--no-build-cache`; counts parsed from
JUnit XML with ElementTree, XML freshness checked by mtime). No full
`:app` suite (OOMs on this VM).

| Run | Classes | Tests | Failures |
|---|---|---|---|
| `:feature-browser` (1) | FilterRuleParserTest, FilterCompilerTest, FilterEngineTest, AdBlockFacadeTest, FilterListSeedTest | 49 | 0 |
| `:feature-browser` (2) | ScriptletCatalogTest, CosmeticFiltersTest | 13 | 0 |
| `:fulguris-core` (1) | PopupPolicyTest, FilterEngineAdBlockTest, ResourceTypeHintWaiterTest, BlockPageHtmlTest | 23 | 0 |
| `:fulguris-core` (2, regression) | RequestPipelineTest, FulgurisDownloadListenerTest | 41 | 0 |
| `:app` (regression) | NeoStateBrowserTest, FulgurisBrowserHostEdgeStateTest, FulgurisBrowserHandoffTest | 74 | 0 |
| **Total** | | **200** | **0** |

Test failures found and fixed during the runs (all in this lane,
one batch): `await` helper parameter order (trailing-lambda rule);
`is` checks must not start a new line; `hostOf` is scheme-agnostic
(test expectation corrected); the compiler's `$badfilter` line is a
`BadFilterMarker`, not a domain rule (test count corrected); the
`$badfilter` twin bug (implementation fix, see above); the cosmetic
version is lazy (tests resolve first); the `FulgurisDownloadListenerTest`
fake needed the 5-arg `onCreateWindow` (Batch C signature change);
the pipeline test's delegated fake needed the tab-id overload
overridden explicitly (Kotlin `by` delegation binds `this` to the
delegate).

## Behaviour changes to flag in the Beta.6 handover

- Popups are now BLOCKED by default (was: allowed) — with a notice
  offering Show / Always allow. Per-site exceptions survive.
- Blocked main-frame navigations show the block page with the rule
  name + Allow once / Always allow actions (was: blank white load
  in Batch B's pipeline; the page itself is Batch B's).
- The old ~45-hostname list is replaced by the real engine; the
  same hostnames ship as `||host^` rules in NeoDM's own list.
- The omnibox shows a green shield when the page had blocks; the
  site-info sheet shows the count.
- `getOpenNewWindow()` exists on the host; the global popup pref is
  the BLOCK default.

## Rows NOT completed: none (68/68).

## Follow-ups for later batches (not Batch C)

- Batch D: the JS layer — `POPUP_OVERRIDE` document-start script +
  `JSInterface.prepareWindowOpen` token + the on-page hide-element
  picker + scriptlet injection (`#$#` rules parse to null today).
- Batch C's step-11 follow-up is closed (the hint waiter); step 15
  is closed (cosmetics cached on main-frame navigation).
- If the owner wants EasyList / uBlock / AdGuard / OISD coverage by
  default, that needs his explicit decision to accept the licence
  consequences (or a different approach) — do not silently ship them.
