# Spec 025 Batch A — Foundation: proof

Date: 2026-12-02. Lane: Batch A implementation (spec 025, 1DM logic parity).
Status: **DONE — 36 of 39 Batch A rows ticked `done — 2026-12-02` in
`1dm-parity.md`; the other 3 are `n/a` with reason (API < 17 / < 19
branches — NeoDM minSdk 29, no dead branches written).**

Batch A = FEATURE_MAP §1 (WebView settings, 38 rows) + §21-min (minimal
per-site preferences model, 1 row, 18 P0 fields).

## Test results (scoped, delta-only; JUnit XML parsed with ElementTree, mtimes verified fresh)

| Module | Classes | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| `:fulguris-core` | WebViewSettingsApplierTest (31), RequestedWithHeaderPolicyTest (11), WebPageTabHeadersTest (3), WebPageTabLongPressTest (2), FulgurisDownloadListenerTest (7) | **54** | 0 | 0 | 0 |
| `:feature-browser` | SiteSettingsDefaultsTest (6), SiteSettingsResolverTest (7), SiteSettingsMigrationTest (2) | **15** | 0 | 0 | 0 |
| `:app` | BrowserPrefsSiteSettingsTest (3), NeoLogTest (14) | **17** | 0 | 0 | 0 |
| **Total** | **10 classes** | **86** | **0** | **0** | **0** |

Logs: `~/workspace/batcha-fulguris.log` (BUILD SUCCESSFUL),
`~/workspace/batcha-featurebrowser.log` (BUILD SUCCESSFUL),
`~/workspace/batcha-app.log` (BUILD SUCCESSFUL). All runs with
`--no-build-cache` and `-Dorg.gradle.jvmargs="-Xmx2048m
-Djava.io.tmpdir=/home/hatch/workspace/tmp"`, `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`.
No full `:app` suite (OOMs on this VM, per standing rule).

New tests written in this batch: 57 (applier 31, XRW policy 11,
resolver 7, migration 2, defaults +2, prefs round-trip +2, NeoLog +2);
the other 29 are pre-existing tests in the touched classes, all still green.

Room v2 schema verified: `feature-browser/schemas/.../BrowserDb/2.json`
(version 2, `site_settings` 19 columns — 6 old + all 13 new, cookies
default `'1'`, the rest `'0'`), matching `MIGRATION_1_2` exactly.

## Files changed

New (7):
- `fulguris-core/.../view/WebViewSettingsApplier.kt` — `WebSettingsTarget`
  interface + `WebViewSettingsApplier` (base table + 20-step `applyPreferences`,
  UA switch, client hints, XRW policy wiring).
- `fulguris-core/.../view/RequestedWithHeaderPolicy.kt` — clean-room
  `X-Requested-With` policy (`applyGlobal`, `applyForNavigation` with the
  sport5.co.* / kissanime.ru exceptions).
- `feature-browser/.../browser/SiteSettingsResolver.kt` — pure subdomain
  walk-up resolver (stub: live lookup still exact-host; the
  `isUseForSubDomain` gate is Batch J).
- `fulguris-core/src/test/.../view/WebViewSettingsApplierTest.kt` (31 tests).
- `fulguris-core/src/test/.../view/RequestedWithHeaderPolicyTest.kt` (11 tests).
- `feature-browser/src/test/.../SiteSettingsResolverTest.kt` (7 tests).
- `feature-browser/src/test/.../SiteSettingsMigrationTest.kt` (2 tests —
  v1 DDL + row, runs `MIGRATION_1_2_STATEMENTS` via BundledSQLiteDriver).
- `fulguris-core/src/test/resources/robolectric.properties` — `sdk=35` pin
  (see "Robolectric SDK" below).

Modified (10):
- `fulguris-core/.../view/WebPageTab.kt` — `settingsApplier` +
  `RealWebSettingsTarget` (live-WebView adapter); `initializeSettings()` →
  applier + `settings.setNeedInitialFocus(false)`; `initializePreferences()`
  → applier (reload=false) + Safe Browsing + layer type; new
  `applyPerSiteSettingsForNavigation(url)` and `reinitWebViewOnCrash(url)`;
  `reload()` re-runs applier (reload=true); `goBack`/`goForward`/
  `goBackOrForward` re-apply settings for the target history URL;
  `reapplyRequestHeaders()` → applier header map; `fallbackPrivacyHeaders`
  delegates to the applier (Save-Data `"1"`); `desktopMode`/`darkMode`
  field assignments moved before `createWebView()` (setters no-op without
  a WebView — fixes creation-time UA/hint staleness); `setSystemAutofillEnabled`
  implemented as autofill importance + `AutofillManager.cancel()` on off
  (1DM's `EWebView.setSystemAutofillEnabled`).
- `fulguris-core/.../view/WebPageClient.kt` — `onPageStarted` reordered:
  darkMode/desktopMode fields first, then
  `applyPerSiteSettingsForNavigation(url)`, then `applyDesktopModeIfNeeded`
  last (fixes the stale-desktopMode read in the viewport hack).
- `fulguris-core/.../DomainSettings.kt` — added `blockImages(domain)`,
  `userAgentMode(domain)`; `setDomainOverride` extended with
  `blockImages`, `useragent`.
- `feature-browser/.../BrowserChrome.kt` — `SiteSettings` gains the 13
  §21-min fields (other 5 of the 18 map onto existing fields);
  `RoomSiteSettingsStore` maps all 13 both ways.
- `feature-browser/.../BrowserDb.kt` — `SiteSettingEntity` gains the 13
  columns, `MIGRATION_1_2_STATEMENTS` (13 ALTERs) + `MIGRATION_1_2`,
  version 1→2.
- `app/.../neo/BrowserPrefsStore.kt` — DataStore JSON load/save extended
  with the 13 fields (`optBoolean`/`optInt` — old rows parse fine).
- `app/.../neo/FulgurisBrowserHost.kt` — `NeoDomainSettings`: per-site
  `darkMode` wired (`row.darkMode || app dark theme`); `blockImages` /
  `userAgentMode` overrides; `setDomainOverride` merge rewritten as
  `base.copy(...)` (fixes the old constructor form silently dropping
  `popupsAllowed` and the §21 fields); `currentWebViewSettingsSnapshot()`
  + `NeoLog.webViewSettingsProvider` in `init`; `reloadCurrent()` live-
  WebView crash branch via `reinitWebViewOnCrash`.
- `app/.../logging/NeoLog.kt` — `WebViewSettingsSnapshot` +
  `webViewSettingsProvider` + header line in `formatHeader`.
- Test updates: `WebPageTabHeadersTest.kt` (Save-Data `"on"` → `"1"`),
  `FulgurisDownloadListenerTest.kt` (`FakeDomainSettings`: new interface
  methods), `SiteSettingsDefaultsTest.kt` (+2), `BrowserPrefsSiteSettingsTest.kt`
  (+2 incl. a raw old-format JSON row), `NeoLogTest.kt` (+2 snapshot cases).

## Deliberate behaviour changes (1DM parity — flag to the owner)

1. Mixed content: NEVER_ALLOW for ALL tabs (was COMPATIBILITY for normal tabs).
2. Media gesture: `true` (was `false` — stops autoplay without a tap).
3. Save-Data header value `"1"` (was `"on"` — 1DM's value).
4. `blockNetworkImage` removed — images-off now means
   `loadsImagesAutomatically(false)`, not blocking network images entirely.
5. Incognito domStorage = `prefs.loadImages` (drops the
   `Capabilities.FULL_INCOGNITO` branch; same result on the owner's phone
   with defaults).
6. Geolocation setting now `true` always incl. incognito (step 8; the
   permission prompt remains the gate — Batch H §15 owns the prompt gating).
7. `setJavaScriptCanOpenWindowsAutomatically(true)` always (step 16).
8. `useWideViewPort` now set from the overview pref in step 18 (page-start
   desktop logic still overrides it after, so the final state is unchanged).
9. `setDomainOverride` merge now preserves all fields (fixes silent drop
   of `popupsAllowed`).
10. Step 1 (`i.x73`) implemented as effective-URL resolution only
    (internals undecoded, §28.2) — row marked best-effort.
11. Client-hint brand list uses the fixed conventional form (1DM
    greases/shuffles per version — undecoded tables).
12. Subdomain lookup is a stub only (live path still exact-host;
    `isUseForSubDomain` gate is Batch J).
13. `reinitWebViewOnCrash`'s live-WebView branch in `reloadCurrent` is
    defensive (unreachable today — crashes always refreeze); the real crash
    recovery remains refreeze → thaw → `createWebView` (which runs the applier).

## Grounding notes

- **f12931 identity:** the same field is used for incognito domStorage
  (`!f12931`) AND the step-15 reload path (`!f12931` = loads-images-
  automatically); the only identity under which both uses are sane is the
  global block-images pref (default false) — so incognito domStorage =
  `prefs.loadImages`, reload images = `prefs.loadImages`. (DECOMPILE.md's
  "storage pref" label for it is a guess, not verified.)
- **Step 2 (`setSystemAutofillEnabled`):** 1DM's `EWebView` method is
  `setImportantForAutofill(AUTO / NO_EXCLUDE_DESCENDANTS)` + `AutofillManager.cancel()`
  on off — re-implemented exactly that way in the target (API 26+, minSdk 29).
- **Client-hint platform order** verified against decompiled 1DM:
  Windows NT → Macintosh/Mac OS X → Android → iPhone/iPad/iPod → Linux/X11
  → fallback Android. Consequence (kept, 1DM-faithful): a real iPhone UA
  (contains "like Mac OS X") reports `"macOS"`; the test asserts that plus
  the bare-token `"iOS"` cases.
- **Strip-lane fix confirmed (do NOT revert):** `FulgurisBrowserHost.kt:1757`
  (`currentWebViewSettingsSnapshot`) originally called
  `CookieManager.getInstance().getAcceptThirdPartyCookies(view)` — that
  method does not exist on android-36 (verified by the strip lane with
  `javap`; the getter is `acceptThirdPartyCookies`). The strip lane fixed
  it to `acceptThirdPartyCookies(view)` in a try/catch defaulting to `true`;
  behaviour is identical to the intent. Confirmed present in the tree;
  no `getAcceptThirdPartyCookies` remains anywhere.
- **Owner scope change (2026-12-02 14:21–14:22 PKT) checked:** no Batch A
  parity row, FEATURE_MAP §1/§21-min item, or changed file references
  MCP, NIA, or dual-connection (grep-verified). Batch A builds no
  dependency on any stripped feature. The strip itself (Lane 2, done)
  does not touch Batch A files except the one CookieManager fix above.
- **Robolectric SDK:** `:fulguris-core` had no `robolectric.properties`,
  so its tests ran on Robolectric's default SDK, whose android-all lacks
  `View.setImportantForAutofill` (API 26) — all 7
  `FulgurisDownloadListenerTest` tests died with `NoSuchMethodError` on
  tab creation. Fix: `fulguris-core/src/test/resources/robolectric.properties`
  with `sdk=35`, the same pin `:app` and `:feature-downloads` already use
  (targetSdk 36 needs Java 21 under Robolectric 4.18; toolchain is JDK 17).
  Also: `WebViewSettingsApplierTest` now runs under Robolectric — the
  autosizing-failure path logs via `FulgurisLog` → `android.util.Log`,
  which is only mocked under Robolectric.
- **Compile fixes found by the gate (all in-batch, no reverts):**
  `setNeedInitialFocus` lives on `WebSettings`, not `WebView`;
  missing `assertNull` import in the policy test; the platform-test
  iPhone expectation corrected to 1DM's check order (above).
- **Shared-daemon contention (Lane 2 running in parallel):** a Gradle
  client cannot start while another lane's daemon is running a build
  (journal-1 lock held exclusively during builds). Used the shared
  2048m daemon args throughout (`-Xmx2048m
  -Djava.io.tmpdir=/home/hatch/workspace/tmp` — same as the strip
  lane); waited for idle windows and retried on journal-lock failures
  only (`~/workspace/run-batcha.sh`). No daemon was killed. One exec
  service restart mid-build (daemons died with it; the build was
  re-launched).

## What Batch A does NOT cover (later batches)

- Request pipeline (§2, Batch B), ad-blocker/popup native (§7/§8, C),
  document-start scripts (§3/§8-JS, D), SW bridge (§4, E), sniffer +
  Grabber (§5/§6, F), download hand-off + refresh (§9/§10, G1),
  resume/boot/scheduler + engine model (§11/§26, G2), tabs/crash/SSL/
  permissions (§12–§15, H), and everything in Beta.7 (I–L) + torrent (M,
  plan only). The engine's download path was not touched.
- The warn-before-data dialog (spec 023 B-01 fix) is kept — deliberate
  divergence, untouched by this batch.
- Phone verdict is still the only proof for on-device behaviour
  (mixed-content strictness, media-gesture, third-party cookies on real
  sites, WebView-version header line).
