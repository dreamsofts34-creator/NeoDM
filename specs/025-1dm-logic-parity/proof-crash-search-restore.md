# Crash fix — search-load crash + startup crash loop (spec 025 §13)

**Build:** 1.0.0-beta.6 (build 8, commit `5dcac84d`, md5
`d945660fbba220d68e0c92db75191191`). **Not pushed, CI not run** — the
parent does ONE push + ONE CI run after this lane lands green.

## The failure (owner's words, Poco M3, 04:16 PKT)

He searched in the browser; the tab was about to load and the app
crashed. Now the app crashes immediately on every open — a crash
loop. The app is unusable.

## Root cause 1 — the search-load crash: the intercept chain had no fail-open guard

The request path for a search load is:

```
omnibox submit → SearchEngines.resolveInput → NeoState.openUrl
  → FulgurisBrowserHost.openOrLoadUrl → WebPageTab.loadUrl
  → WebView.loadUrl(https://www.google.com/search?q=…)
  → WebPageClient.shouldInterceptRequest (main frame + dozens of
    subresources, on the WebView's network threads)
    → RequestPipeline.intercept (18 steps: SW probe, page-start
      callback, static check, localhost, main-frame navigation,
      XHR marker, isBlockAd, subdocument, user-script gen,
      resource-type hint, ENGINE CALL, loadurl/skip, resource
      recording, blocked handling, cosmetics, referer, header
      cache, relay)
    → host.onPageResource (Batch F media sniffer)
```

`WebPageClient.shouldInterceptRequest`
(`fulguris-core/.../view/WebPageClient.kt`) called
`pipeline.intercept(...)` and `host.onPageResource(...)` with **no
try/catch anywhere in the chain**. On the WebView's network threads
an uncaught throw kills the whole app process — and a Google search
page fires the main-frame intercept plus dozens of subresource
intercepts through this Beta.6-new chain (real 3-engine ad-block
`decide`, the hint waiter over all compiled rules, the SW probe, the
sniffer), so one throwing step is a crash on the first load.

What was audited (all of it, by reading — no guessing):
- `RequestPipeline.intercept` — only step 2 (page-start callback)
  swallowed its own errors; the other 17 steps propagated.
- `FilterEngineAdBlock.decide` → `AdBlock.getNetworkResponse` →
  `FilterEngine.decide` → rule matching (`UrlPatternRule` lazy
  regex, `RegexRule.containsMatchIn`, `hostOf`/`isThirdParty`
  string ops), `noteBlocked` (synchronized), `toNetworkDecision`
  (null-checked redirect resource), `getUrlSkipTarget`,
  `cacheCosmeticFiltersInfo` (background executor) — each piece is
  individually guarded or string-safe, but the CHAIN had no
  top-level guard, so any future bad rule / bad list / bad hook in
  any step is a process death.
- `TabResourceList` and `InMemoryRequestContextStore` are
  `@Synchronized` (no concurrent-modification crash).
- `AdBlockEngineHolder.start()` is already try/catch guarded
  (CI-fix-23); `WebPageTab.createWebView` / `initializeSettings` /
  `installDocumentStartScripts` return null / no-op on unsupported
  WebViews; the warn-before-data gate is download-only and does not
  sit on the navigation path.
- The exact throwing line cannot be pinned from the tree alone
  without the owner's logcat (the Debug-logs export would show it).
  The fix removes the whole class: **no throw in the intercept
  chain can kill the process again, whatever it is.**

### Fix 1 (production)

- `RequestPipeline.intercept` now wraps the 18 steps
  (`interceptUnsafe`) in try/catch(Throwable) → logs
  (`FulgurisLog.e`) and returns null — the WebView loads the
  request normally (fail-open). Same rule 1DM applies to its
  page-start callback, extended to the whole chain.
- `WebPageClient.shouldInterceptRequest` wraps the pipeline call
  AND `host.onPageResource` (sniffer) the same way → null on any
  throw. Two layers: the pipeline guards itself, the client guards
  the sniffer too.

## Root cause 2 — the crash loop: the session restore re-loaded the crashing tab, with no guard

The loop mechanism, proven from the code:

1. `openOrLoadUrl` calls `current.loadUrl(url)` and then
   `syncTabsToState()` → `TabsManager.saveState()` → the session
   file (`SESSION_<name>`) is rewritten **with the search URL in
   it** — before the load even finishes.
2. On the next launch `TabsManager.setupTabs()` →
   `initializeTabs()` → `tryRestorePreviousTabs()` restores the
   session and `tabChanged(last-recent-index)` switches to the
   crashing tab → `onTabChanged` → `isForeground = true` →
   WebView created → the URL loads again → same crash → repeat
   forever.
3. Nothing stopped it:
   - **1DM's fix was missing.** 1DM deletes the crashed tab's
     saved URLs on retry (`delete from browser_tab_urls where
     tab_id = ?`, DECOMPILE.md §8.2 step 7). NeoDM's equivalent,
     `WebPageTab.excludeFromSession`, is set ONLY on the crash-card
     Retry paths (`FulgurisBrowserHost` reload, both sites) — the
     owner's crash never went through the card (the process died
     on the first load), so the flag was never set and the tab
     stayed persisted. Worse, the retry paths relied on the NEXT
     incidental `saveState()` to persist the exclusion — but
     `syncTabsToState()` dedupes on the (url, title, incognito)
     snapshot, which does not carry the flag, so the exclusion
     could sit un-saved until some other tab change forced a save.
   - **`SafeMode.markCleanStartup()` was never called in
     production code** (only in `SafeModeTest`). The "starting"
     marker was written at every process start and never deleted,
     so EVERY start recorded a "crash" — and even when Safe Mode
     engaged after 3 starts it is only a banner + module gating:
     the in-process browser still opens and still restores tabs.
     Safe Mode never was a crash-loop guard for the browser.
   - The core session file is the ONLY restore vector:
     `TabStore`'s tab list is never written in production (only
     `saveClosed` + `save(emptyList())` — its own class KDoc says
     it is read once on first run and then never written again),
     so the guard belongs in `TabsManager`, not `TabStore`.
   - The restore itself IS guarded against a corrupt file
     (`tryRestorePreviousTabs` catches Throwable → recovery
     session; `readSavedStateFromDisk` guards
     `BadParcelableException`; `finishInitialization` catches the
     recent-indices rebuild) — the loop is not a corrupt file, it
     is a healthy restore of a crashing URL.

### Fix 2 (production) — the startup crash-loop guard, following 1DM §13

- `SafeMode.lastStartCrashed` (`core-runtime/.../runtime/SafeMode.kt`,
  `@Volatile`, set by `onProcessStart()`): true when the previous
  start left its marker behind.
- `TabsManager.dropCrashedTabOnRestore` + pure
  `dropCrashedCurrentTab(initializers, recentIndices)`:
  on a crash-flagged start, `initializeTabs()` drops the tab at
  `savedRecentTabsIndices.last()` (the tab that was current when
  the process died — the prime crash suspect) from the restore
  and re-indexes the recent list, so `setupTabs()` switches to
  the previous tab (or the home tab when nothing is left). The
  other tabs restore normally. One-shot: the flag is consumed by
  `initializeTabs()` (a session switch re-reads the file and must
  restore everything). An empty/invalid current index (-1, out of
  range) changes nothing.
- `FulgurisBrowserHost` takes `safeMode: SafeMode?` (injected by
  `MainActivity`, null in tests) and sets the flag before
  `setupTabs()`; on the first page finish it calls
  `safeMode.markCleanStartup()` once — a start is clean once its
  first page loads. Until then the marker survives by design: a
  crash during the restored load leaves it behind, and the next
  start drops the tab. (Trade-off, recorded: a start whose browser
  never loads a page — e.g. opened straight to Downloads via a
  deep link — keeps its marker, so the next start drops the
  current tab once. The browser is the default tab, so this is
  rare, and the cost is one dropped tab, not a loop.)
- **1DM step 5, made immediate:** both crash-card Retry paths now
  call `tabsManager.saveState()` right after setting
  `excludeFromSession = true`, so the session file is rewritten
  WITHOUT the tab at once — the exclusion no longer waits for an
  incidental save.

## What 1DM does that was missed (DECOMPILE.md §8.2 + FEATURE_MAP §13)

- On retry, delete the crashed tab's saved URLs (background task
  + `delete from browser_tab_urls where tab_id = ?`) — NeoDM had
  the flag but not the immediate delete; now both.
- Retry tracking per tab (`ConcurrentHashMap`, threshold 3 → no
  Reload, only Close) — already in NeoDM (`crashRetries`,
  `CRASH_RETRY_LIMIT = 3`); kept.
- One-card guard (`isCrashDialogShowing` AtomicBoolean) — already
  in NeoDM (`crashCardShowing`); kept.
- Gone-view-not-current → destroy silently, return true;
  killed+blank → silent remove; crashed → card with URL/title/
  scroll saved — already in NeoDM; kept.
- **Not built (out of scope for this lane):** the crash card's
  "close browser" action (`MainActivity.deleteSavedTabs = true`).
  The guard above makes it unnecessary for the loop.

## Files changed (production)

- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/pipeline/RequestPipeline.kt`
  — `intercept` fail-open guard (`interceptUnsafe` holds the steps).
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebPageClient.kt`
  — `shouldInterceptRequest` fail-open guard (pipeline + sniffer).
- `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/SafeMode.kt`
  — `lastStartCrashed` flag.
- `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/browser/TabsManager.kt`
  — `dropCrashedTabOnRestore` flag, drop wiring in
  `initializeTabs()`, pure `dropCrashedCurrentTab`.
- `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt`
  — `safeMode` param, flag set before `setupTabs()`,
  `markCleanStartup()` on first page finish, immediate
  `saveState()` on both retry paths.
- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt`
  — passes `safeMode` to the host.

## Files changed (tests)

- `fulguris-core/.../pipeline/RequestPipelineTest.kt` — 5 new
  fail-open tests (throwing engine decision, throwing hint
  waiter, throwing SW probe, throwing block-website check,
  throwing blocked-notice hook → all return null), incl. the
  real Google search URL as the main-frame request.
- `fulguris-core/.../browser/CrashRestoreDropTest.kt` (new) — 6
  tests for `dropCrashedCurrentTab` (drop last-recent, drop only
  tab, indices above decrement, empty recent, -1, out of range).
- `core-runtime/.../runtime/SafeModeTest.kt` — 3 new
  `lastStartCrashed` tests (false on first start, true after a
  crash, false again after a clean start).

## Test results (ElementTree-parsed XML, fresh log per run, `--no-build-cache`)

- `:fulguris-core` scoped (`RequestPipelineTest` +
  `CrashRestoreDropTest` + neighbour `TabSessionPersistTest`),
  log `~/workspace/crashfix-fulguris1.log`, BUILD SUCCESSFUL in
  2m 51s: **RequestPipelineTest 39/0** (34 before + 5 new),
  **CrashRestoreDropTest 6/0** (new), **TabSessionPersistTest
  4/0** — 49 tests, 0 failures.
- `:core-runtime` scoped (`SafeModeTest`), log
  `~/workspace/crashfix-runtime1.log`, BUILD SUCCESSFUL:
  **SafeModeTest 13/0** (10 before + 3 new).
- `:app` scoped (`CrashDecisionTest` + `TabImportDecisionTest` +
  `FulgurisBrowserHostEdgeStateTest` +
  `FulgurisBrowserHandoffTest`), logs
  `~/workspace/crashfix-app1.log` (interrupted by a runtime
  restart mid-build — no test XMLs were written, nothing ran),
  `~/workspace/crashfix-app2.log`, `~/workspace/crashfix-app3.log`,
  `~/workspace/crashfix-app4.log`,
  `~/workspace/crashfix-appcompile.log`,
  `~/workspace/crashfix-appcompile2.log`: **BLOCKED, not green.**
  Six attempts, all failing before any test ran:
  - app2 reached `:app:compileDebugUnitTestKotlin` and failed
    with 19 errors in 3 PRE-EXISTING test files this lane never
    touched (`ScheduleDriverTest` — `ScheduleDriver` /
    `ScheduleFallbackWork` / `evaluate` unresolved;
    `QuickAccessTest` + `UiRoutingTest` — `scanMissingFiles`
    overrides nothing). These files compiled green on CI at
    `5dcac84d`, and `scanMissingFiles` IS declared in production
    (`automation/.../DownloadCommands.kt:204`), so the errors are
    a stale/broken incremental-compile classpath after the
    runtime restart (run 2 reused the configuration cache with
    189 up-to-date tasks), not real source errors. A clean
    `rm -rf app/build` was done to eliminate the stale state.
  - app3, app4, appcompile, appcompile2 (incl. `--no-daemon` and
    a 4-minute wait + retry) all failed at daemon startup with
    the shared-daemon journal lock: "Timeout waiting to lock
    journal cache (.../journal-1). It is currently in use by
    another process." 3–5 Gradle daemons are live the whole time
    — sibling lanes (the deep gap-audit fix batches) are building
    concurrently and editing the tree (e.g. `ScheduleDriver.kt`
    mtime 23:32 UTC, `DownloadService.kt`, `AppModule.kt`,
    `BootReceiver.kt`, `ScheduleTickWorker.kt`,
    `SiteInfoSheet.kt`, `GrabberRepository.kt`,
    `FacebookSource.kt`, `MegaSource.kt` all modified after this
    lane started). The :app production compile (`:app:compileDebugKotlin`,
    which covers this lane's `FulgurisBrowserHost` + `MainActivity`
    edits) therefore has NO local compile verdict yet — it is
    compile-sound by inspection (new `safeMode` param is last
    with a default, so all existing `FulgurisBrowserHost(context,
    state)` callers are unaffected; `SafeMode` import already
    present in `MainActivity`, added to the host; every member
    used — `lastStartCrashed`, `markCleanStartup()`,
    `tabsManager.saveState()`, `dropCrashedTabOnRestore` — is
    public and exists), but that is inspection, not a compile.
    **The parent must re-run the :app scoped tests + production
    compile on a quiet tree/daemon before pushing** — or let the
    ONE CI run judge it (CI was green on the same test files at
    `5dcac84d`).

## Honest caveats

- The exact throwing line of the owner's search-load crash cannot
  be proven from the tree without his logcat. The intercept guard
  removes the whole failure class, and the restore guard breaks
  the loop even if the URL still throws on load (the tab is
  dropped, the app opens). If the owner can export Debug logs
  (Settings → Debug logs) after a crash, the logged
  "failed open" line names the exact step for a follow-up fix.
- No `WebPageClient`-level test: it needs a full `FulgurisHost`
  fake (59 methods, only one exists — private to
  `FulgurisDownloadListenerTest`). The pipeline tests pin the
  same fail-open contract at the choke point; the client's guard
  is the same pattern one level up (and also covers the sniffer
  hook). Noted, not hidden.
- The UX-15 scheduler-driver gap is untouched (separate item).
- **The :app module has no local compile/test verdict yet** (see
  the :app section above: Gradle journal-lock contention from
  sibling lanes + one stale-incremental test-compile failure in
  pre-existing files). The lane's production changes in
  `:fulguris-core` and `:core-runtime` are compiled + tested
  green; the `:app` wiring (`FulgurisBrowserHost` +
  `MainActivity`) is compile-sound by inspection only. The parent
  must verify `:app` on a quiet tree before the push, or let the
  single CI run judge it. **Do not treat this lane as fully green
  until that :app check passes.**
