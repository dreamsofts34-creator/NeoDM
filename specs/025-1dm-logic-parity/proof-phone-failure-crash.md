# Proof — Phone Failure, Symptom 1: Browser Crashes on Search, No Tab Opens

- **Date:** 2026-12-03 (PKT)
- **Build under analysis:** NeoDM 1.0.0-beta.6 (versionCode 1000008), tree head e0e6e84f
- **Owner report (13:52 PKT, Poco M3):** "Search karte hi crash; koi tab open nahi hota" — the browser crashes the moment he searches; no tab opens at all. The same crash then repeats on every open (crash loop).
- **Scope of this lane:** Symptom 1 only. No push to GitHub, no CI run, no VPS/SSH, WMA untouched. Clean-room fixes only — 1DM (`acr.browser.lightning`, 335 classes) used as a logic reference, never copy-pasted.
- **Related proof (prior fix, 04:53 PKT):** `proof-crash-search-restore.md` — the first crash fix (fail-open intercept chain, `SafeMode.lastStartCrashed`, `dropCrashedTabOnRestore`, `markCleanStartup()` on first page finish). That fix is in this tree and did NOT stop the phone crash. This document explains why it didn't hold, what was missed, and what was fixed here.

## 1. Why the 04:53 PKT fix didn't hold

The 04:53 fix guarded the intercept chain (`RequestPipeline.intercept`, `WebPageClient.shouldInterceptRequest`) and the crash-restore path — but the owner's crash happens **before any of those guards can run**, and in one case the guard itself was fed a permanently-wrong signal:

1. **The clean-start signal could never fire in a home-only session (P0-1).** The only clean signal was `markCleanStartup()` on page finish (`FulgurisBrowserHost.onPageFinished`, line 1269). The home tab loads NOTHING into its WebView (`HomePageInitializer.initialize = Unit`, `TabInitializer.kt:90-92` — the host shows the Compose new-tab page), so `onPageFinished` never fires for the home tab. Every start after the first therefore read `lastStartCrashed=true` and the restore guard dropped the current tab on **every** start, clean or not. The guard could not distinguish a crash from a clean start.
2. **The crash is on the tab-creation / thaw path, not the intercept path.** No tab ever opens, so the search-results page never loads and the intercept chain never fires. The throw is upstream of every fail-open guard added at 04:53: in `WebPageTab` thaw / `WebView` construction (`WebPageTab.createWebView()`, line ~699, no try/catch) reached from `TabsManager.setupTabs` → `tabChanged` → `onTabChanged` (`TabsManager.kt:999`, live `webView!!`), and in the unguarded first real navigation (`WebPageTab.loadUrl`, line 1743).
3. **The restore guard was defeated by persisted `-1` indices (P1-4).** `saveCurrentSession` wrote `savableTabs.indexOf(it)` raw; a recent tab not in the savable list indexed `-1`, persisted as the "current" index. A `-1` last index makes the crash-loop drop a no-op and `tabChanged(-1)` select nothing — no tab opens after restore.

Verified guarded (NOT the crash — re-checked this lane): `WebPageClient` — `shouldInterceptRequest` (461–497), `onPageStarted` (686–705, re-arm first), `onPageFinished` (540–684), `onLoadResource`, `doUpdateVisitedHistory`, `onReceivedError`, `onReceivedHttpError`, `onPageCommitVisible`, `shouldOverrideUrlLoading` (+ Unsafe, 1023–1143), `onRenderProcessGone`, `onScaleChanged`, `onReceivedSslError`, `onSafeBrowsingHit`, `onReceivedHttpAuthRequest`, `onFormResubmission`, JS dialogs, `onCreateWindow`, `onCloseWindow`, file chooser, `onPermissionRequest`, `onGeolocationPermissionsShowPrompt`, `onConsoleMessage`, `getDefaultVideoPoster`, `getVideoLoadingProgressView`, `onShow/HideCustomView`, `onReceivedClientCertRequest`, `onReceivedLoginRequest`, `shouldOverrideKeyEvent`, `onUnhandledKeyEvent` — all `failOpenCallback` or own try/catch. `RequestPipeline.intercept` wraps all 18 steps in try/catch → null. `WebPageChromeClient` overrides all fail-open guarded. `JsBridge.handleM3u8Url` catches `Exception`. `BundleInitializer.initialize` guards `restoreState` in try/catch. `setUserAgentMetadataFromUa` (`UserAgent.kt:158`) internally try/catch-guarded. `SearchEngines.resolveInput` / `looksLikeUrl` trivially safe. `SafeMode` plumbing sound: Hilt `@Singleton` (`RuntimeModule.kt:87`); `NeoDMApplication.onCreate` (`NeoDMApplication.kt:74`) calls `safeMode.onProcessStart()`; manifest has `android:name=".NeoDMApplication"`; `MainActivity` is `@AndroidEntryPoint` with `@Inject safeMode`.

Search path traced: omnibox submit (`OmniboxBar.kt:232` → `SearchEngines.resolveInput`) → `NeoState.openUrl` (`NeoState.kt:2589`) → `FulgurisBrowserHost.openOrLoadUrl` (`FulgurisBrowserHost.kt:3138`; current null → `openTab`, try/catch-guarded; current non-null → `current.loadUrl(url)` + `state.pageUrl = url` + `syncTabsToState()`) → `WebPageTab.loadUrl` (`WebPageTab.kt:1743`).

## 2. Findings (ranked)

### P0-1 — Startup marker never cleared in a home-only session (PROVEN)
- **Our file/line:** `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt:1269` (`onPageFinished` → `safeMode?.markCleanStartup()` — the only clean signal before this fix).
- **Our code:** the marker was cleared only when a page finished loading. The home tab never finishes a page (see §1.1), so `lastStartCrashed` stayed true forever after the first crash.
- **1DM does differently:** 1DM's crash handling is per-tab and state-based, not gated on a single page-finish signal — FEATURE_MAP §13: on retry it deletes the crashed tab's saved URLs (`delete from browser_tab_urls where tab_id =?`) and the session restore then proceeds from the surviving tabs; there is no "one page finish proves the whole process clean" choke point.
- **Fix:** `notifyTabViewInitialized()` (`FulgurisBrowserHost.kt:1104`, now at :1124) calls `safeMode?.markCleanStartup()` when the restore completed — current tab has a live WebView, or zero tabs. The live-WebView gate means a failed thaw does NOT clear the marker, so the next start still drops the broken tab.

### P0-2 — Thaw / switch unguarded: `webView!!` NPE + uncaught `createWebView()` throw (PROVEN crash vector)
- **Our file/line:** `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/browser/TabsManager.kt:999` (`onTabChanged`: `host.setTabView(aTab.webView!!, ...)`); `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebPageTab.kt:699` (`createWebView()`, no try/catch); `WebPageTab.isForeground` setter (~line 421) called `createWebView()` only when `latentTabInitializer != null`.
- **Our code:** a frozen tab's WebView is built on thaw, unguarded. If construction throws (or the thaw leaves no WebView), the throw escaped `tabChanged` → `setupTabs`, killing the process during startup restore — crash on open, no tab ever opens. `initializeTabs()` wrapped only the `newTab` calls in try/catch, not the later `tabChanged` switch.
- **1DM does differently:** FEATURE_MAP §12 — on ANY failure of tab-id allocation or view construction, 1DM shows a non-cancelable dialog (whose dismiss closes the browser only if zero tabs remain). It never lets a tab-construction failure become process death.
- **Fix:** `isForeground` setter wraps thaw (`createWebView()` + `initializeContent()`) in try/catch; on failure it records `thawFailure`, destroys the partial WebView best-effort (`autoDestruction()`), sets `webView = null`, and KEEPS `latentTabInitializer` for retry. New `takeThawFailureDetail()` (consumes once, formats via `formatTabCreateFailureDetail`). `TabsManager.setupTabs()`: `tabChanged` wrapped in try/catch → `host.onTabCreateFailed(...)`; `notifyTabViewInitialized()` moved to AFTER the switch. `onTabChanged`: null-check on `aTab.webView` after the foreground attempt → `host.onTabCreateFailed(aTab.takeThawFailureDetail())` + return, replacing `webView!!`.

### P0-3 — First real navigation ran ~20 WebSettings / profile-header calls unguarded on the main thread (PRIME SUSPECT for the search crash, NOT proven from the tree alone)
- **Our file/line:** `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebPageTab.kt:1743` (`loadUrl`, now :1779) — `applyPerSiteSettingsForNavigation` + `webView.loadUrl` ran unguarded.
- **Our code:** on the first real navigation (the search URL is the first real-domain application of this path; at startup only the home URL ran through it) `loadUrl` applied per-site settings and loaded, both unguarded, on the main thread — before `onPageStarted` could re-arm the marker and before any tab opened. The settings path includes profile custom-header sync via WebViewCompat (steps 3–5/11 of `WebViewSettingsApplier`) and Sec-CH-UA hint setup — platform calls 1DM never makes (defaults: `removeIdentifyingHeadersEnabled=false`, so the hint maps are empty at search, but the calls still execute).
- **1DM does differently:** 1DM applies per-site settings before load (`setUserAgentAndWebViewSettingsBasedOnSiteSettings` in `shouldOverrideUrlLoading` / `loadUrl`) but never makes NeoDM's profile-custom-header calls, and its load path does not depend on a single unguarded settings application to keep the process alive.
- **Fix:** `loadUrl` wraps `applyPerSiteSettingsForNavigation` and `webView?.loadUrl` each in `runCatching` + `FulgurisLog.e` (fail-open: a settings failure still loads with current settings). `saveState()` likewise: try/catch with minimal-bundle fallback (URL/title/mode, no WebView state), ultimate fallback bare Bundle with URL+title.

### P1-4 — `-1` recent-tab indices persisted, defeating the crash-loop drop (PROVEN mechanism)
- **Our file/line:** `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/browser/TabsManager.kt:812` (`saveCurrentSession`, before fix: wrote `savableTabs.indexOf(it)` raw).
- **Our code:** a recent tab not in the savable list (retried crashed tab, `excludeFromSession`) indexed `-1` and `-1` persisted as the "current" index. `finishInitialization`'s TODO comment confirms `-1`s were observed in the wild. A `-1` last index makes the drop a no-op and `tabChanged(-1)` select nothing.
- **1DM does differently:** FEATURE_MAP §13 — crashed-tab URLs are deleted from the persisted store on retry, so the restore set can never contain a dangling reference to a dropped tab.
- **Fix:** new pure generic `recentIndicesFor(savableTabs, recentTabs)` (`TabsManager.kt:1309`) drops unmapped (<0) entries instead of persisting `-1`; new pure `resolveRestoreCurrentIndex(recentIndices, tabCount)` (`TabsManager.kt:1321`) — valid last index wins; invalid/empty → last tab; 0 tabs → `-1`. `setupTabs` resolves the current index through it (`TabsManager.kt:988`).

### P1-5 — Session-save bundle building unguarded on the navigation path
- **Our file/line:** `FulgurisBrowserHost.openOrLoadUrl` → `syncTabsToState` → `saveState()` → `WebView.saveState` + favicon compress.
- **Our code:** bundle building (including `WebView.saveState` and favicon compression) ran unguarded on the navigation path, so a throw there killed the process mid-search-submit.
- **Fix:** covered by the P0-3 `saveState()` fix (§2, P0-3): try/catch with minimal-bundle fallback, ultimate bare-Bundle fallback.

### P2-6 — `refreshDetectedMedia()` ran on the WebView network thread, mutating Compose snapshot state off the main thread
- **Our file/line:** `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` — `onPageResource` called `refreshDetectedMedia()` directly.
- **Our code:** `onPageResource` runs on the WebView network thread; `refreshDetectedMedia()` mutated Compose snapshot state (`detectedMedia` / `feedMedia`) from that thread.
- **Fix:** `refreshDetectedMedia()` now posted to `hostScope.launch` (main thread).

### P2-7 — `AdBlockEngineHolder` start() caught `Exception` only
- **Our file/line:** `feature-browser/src/main/java/com/dreamsofts/neodm/browser/adblock/AdBlockEngineHolder.kt:58` (before fix: `catch (e: Exception)`).
- **Our code:** an `Error` (e.g. OOM compiling filter lists on a low-RAM device such as the Poco M3) escaping the IO coroutine hit the default uncaught handler → process death.
- **Fix:** catch widened to `Throwable`, rethrowing `CancellationException` (import added, line 7/66).

## 3. Fixes landed (all clean-room, our code only)

| File | Change |
|---|---|
| `fulguris-core/.../browser/TabsManager.kt` | `setupTabs()`: `tabChanged` try/catch → `host.onTabCreateFailed(...)`; `notifyTabViewInitialized()` moved after the switch; current index via `resolveRestoreCurrentIndex` (:988); `onTabChanged`: null-check replaces `webView!!` (:1034–1043); `saveCurrentSession`: recent indices via `recentIndicesFor` (:812); new pure `recentIndicesFor` (:1309) + `resolveRestoreCurrentIndex` (:1321) |
| `fulguris-core/.../view/WebPageTab.kt` | `isForeground` setter: thaw try/catch, `thawFailure` recorded, partial WebView destroyed best-effort, `latentTabInitializer` kept for retry; new `takeThawFailureDetail()` (:483); `loadUrl`: settings + `loadUrl` each `runCatching` (:1779); `saveState()`: try/catch, minimal-bundle fallback, bare-Bundle ultimate fallback |
| `app/.../neo/FulgurisBrowserHost.kt` | `notifyTabViewInitialized()` (:1104): `safeMode?.markCleanStartup()` when restore completed with a live WebView or zero tabs (:1124); `onPageResource`: `refreshDetectedMedia()` posted to `hostScope.launch` |
| `feature-browser/.../adblock/AdBlockEngineHolder.kt` | `adBlock.start()` catch widened `Exception` → `Throwable`, rethrowing `CancellationException` (:58, :66) |

No test deleted, weakened, or skipped. No files pushed, no CI run, no VPS/SSH, WMA untouched. Shared tracker and verdict file not edited.

## 4. Tests added

- `fulguris-core/.../browser/CrashRestoreDropTest.kt` — new `RestoreCurrentIndexTest` (5 tests: valid last wins; `-1` → last tab; out-of-range → last tab; empty → last tab; 0 tabs → `-1`) and `RecentIndicesForTest` (3 tests: order preserved; unsavable recent dropped not `-1`; all-unsavable → empty).
- `fulguris-core/.../browser/TabFailureHandlingTest.kt` — new `PhoneFailureThawAndLoadTest` (3 tests, existing `TabFailureFixture` with real `TabsManager`/`WebPageTab` under Robolectric, `FakeHost.throwOnTabWebViewCreated`): thaw that throws does not kill the restore switch (dialog recorded with "WebView constructor failed (IllegalStateException)", tab stays frozen, webView null); thaw failure retryable on next foreground; search `loadUrl` with throwing per-site settings (new `ThrowingSearchDomainSettings` delegating to `FakeDomainSettings`, throws `IllegalStateException("settings boom")` only for `www.google.com`) still loads (no throw, `tab.url` == search URL). Added import of `FreezableBundleInitializer`.
- `app/.../neo/CrashLoopRearmTest.kt` — new test `a clean start that never loads a page still marks the next start clean` (real `SafeMode` over temp dir; `awaitReady(host)`; asserts marker file gone with no page ever loaded/finished; then new `SafeMode(dir).onProcessStart()` asserts `lastStartCrashed == false`).

## 5. Verification (scoped, quiet tree)

Environment: `ANDROID_ENV.sh` sourced; `JAVA_HOME=/home/hatch/.local/jdk17` (Temurin 17.0.21.1); `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djava.io.tmpdir=/home/hatch/workspace/tmp"`; Gradle daemon args `-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`; `--no-build-cache`; ≤5 classes per run; fresh log per run; counts parsed from JUnit XML with ElementTree (never regex), XML freshness verified by mtime.

| Run | Log | Result |
|---|---|---|
| `:fulguris-core:testDebugUnitTest` — `CrashRestoreDropTest`, `RestoreCurrentIndexTest`, `RecentIndicesForTest`, `TabCreateFailureTest`, `PhoneFailureThawAndLoadTest` | `~/workspace/phonefail-fulguris8.log` | **BUILD SUCCESSFUL, 21/21, 0 failures, 0 errors** (XMLs 0.1 min old: 6 + 5 + 3 + 4 + 3) |
| `:app:testDebugUnitTest` — `CrashLoopRearmTest`, `CrashDecisionTest`, `TabImportDecisionTest`, `FulgurisBrowserHostEdgeStateTest`, `FulgurisBrowserHandoffTest` | `~/workspace/phonefail-app1.log` | **BUILD SUCCESSFUL, 67/67, 0 failures, 0 errors** (XMLs 0.1 min old: 3 + 5 + 5 + 2 + 52; the new `a clean start that never loads a page still marks the next start clean` test is among the 3 `CrashLoopRearmTest` cases and passed) |
| `:feature-browser:compileDebugKotlin` (covers `AdBlockEngineHolder` change) | `~/workspace/phonefail-featurebrowser1.log` | **BUILD SUCCESSFUL** |

### Environment obstacles hit during verification (all environmental, none in our code)
1. **Gradle journal-lock timeouts** (runs 1–2, logs `phonefail-fulguris1/2.log`): "Timeout waiting to lock journal cache … Owner PID: 12574 / 13214" — sibling lanes building concurrently. Waited 240 s, then a further 180 s for the stale daemons to exit; the lock holder was a STOPPED daemon from my own first attempt.
2. **Stale Kotlin incremental-cache failure** (run 3, `phonefail-fulguris3.log`): `compileDebugUnitTestKotlin` failed with `Incremental compilation failed: Can't write logical size to [/tmp/ClasspathChangesComputer_.../kotlin/class-attributes.tab.len]` — caused by `/tmp` being 100% full (see 3). Fixed by `rm -rf fulguris-core/build` (clean rebuild of the module only) — a cache failure, not a code error, same family as the VPS lesson in AGENTS.md.
3. **`/tmp` 100% full (512 MB tmpfs)** (runs 4–5, logs `phonefail-fulguris4/5.log`): all 21 tests failed with `UnsatisfiedLinkError: Failed creating temp file (/tmp/libconscrypt_openjdk_jni-linux-x86_64….so)` — Robolectric could not extract its native runtime. `/tmp` was filled by another lane's MX Player decompile scratch (`/tmp/mxdex-all` 295 MB, `mxdex6-out`/`mxdex2-out` 51 MB each, root-owned, no process running) — not mine to delete. The `TMPDIR` env var alone did NOT redirect the test worker: on Linux HotSpot ignores `$TMPDIR` and defaults `java.io.tmpdir` to `/tmp`.
4. **Fix that worked:** put `-Djava.io.tmpdir=/home/hatch/workspace/tmp` inside `JAVA_TOOL_OPTIONS` (read by every JVM at startup, including test workers), restart the daemon so the new env reaches the workers (SIGTERM to my own idle daemon PID 14091 only — no sibling daemon touched; a sibling lane's `--no-daemon` `:app` run, PID 16374, was waited out, not killed), then rerun. Note for other lanes: a sibling lane was already using the same `JAVA_TOOL_OPTIONS`-embedded tmpdir workaround.

## 6. Root cause — verdict

**The exact throwing line of the owner's search crash could NOT be pinned from the tree alone — no logcat and no Debug-logs export from the phone exists yet.** What is PROVEN from the tree:

- The 04:53 fix could not have stopped this crash: its clean signal (`markCleanStartup()` on page finish) never fires in a home-only session, so the crash-loop guard misfired on every start; and its fail-open guards sit downstream of the actual throw points (tab thaw / `WebView` construction / first real navigation), which were unguarded.
- Three crash vectors on the search path are now contained: (P0-2) thaw/`webView!!` NPE during restore — process death before any tab opens, matching "koi tab open nahi hota"; (P0-1) the permanently-true crash flag dropping the current tab on every start; (P0-3) the unguarded ~20-call settings path on the first real navigation, the prime suspect for the search-moment crash itself. Plus (P1-4) persisted `-1` indices defeating the restore drop.

Remaining candidates for the exact throw, if the phone still crashes after these fixes: a device-specific platform throw inside `loadUrl`'s settings path (now contained by the P0-3 fail-open, so it would surface as a degraded load, not a crash), a native WebView/renderer crash (not catchable in Kotlin), or a throw in a path this trace did not reach.

## 7. Still unverified — phone evidence that would prove it

1. **Debug-logs export after a crash** (Settings → Debug logs → save as .txt, then share the file): the `FulgurisLog.e` lines from the new `runCatching` guards (`loadUrl` settings failure, thaw failure detail) and the `onTabCreateFailed` dialog detail name the exact throwing call.
2. **Logcat around the crash** (tag `AndroidRuntime` / the app's process, `FATAL EXCEPTION` block): the stack trace names the exact throwing line — this is the single piece of evidence that would settle P0-3 vs. a native crash.
3. **Exact reproduction action:** search from the omnibox on a fresh start with only the home tab open vs. search after opening a tab another way (e.g. from a link) — distinguishes the restore/thaw path (P0-2) from the navigation path (P0-3).
4. **Phone verdict on the next build** containing these fixes: whether search now opens a tab, whether the crash loop is gone, and whether the tab-creation-failure dialog (1DM §12 behaviour) ever appears.
