# Proof — F-TABS-CRASH lane (Spec 025, audit §12–§15 + §26)

Date: 2026-12-03. Lane: F-TABS-CRASH (tabs + crash-handling gaps A1, A6, A7, A8,
B3, B4, C1, C2, D2, D3). Tree: `~/workspace/project-neo`, main head 5dcac84d
(1.0.0-beta.6 build 8). No push, no CI, no SSH (per task).

## Re-verification (before editing — all 9 gaps confirmed OPEN)

The crash lane (proof-crash-search-restore.md) had landed fail-open
intercept guards, `SafeMode.lastStartCrashed` and drop-crashed-tab restore;
none of the 9 gaps below was fixed by it:

- **A1** — `closeBrowser()` in `FulgurisBrowserHost.kt` was just `finish()`;
  no `deleteSavedTabs` existed anywhere; `saveIfNeeded()`/sync→`saveState()`
  re-persists the crashed tab. `MainActivity.onStop` does NOT call
  `tabsManager.onStop()` (zero callers); the persistence vector is host
  `syncTabsToState()` → `tabsManager.saveState()`.
- **A6** — `initializeTabs` try/catch showed a toast
  (`host.showMessage(error_session_file_corrupted)`), not the tab-creation
  failure dialog; home-tab fallback and incognito branch unwrapped;
  `duplicateTab`, `restoreClosedTab`, `importTabStoreTabs` (host),
  `recoverClosedTab` (core) unwrapped.
- **A7** — `showTabCreateFailed()` took no detail; the dialog showed generic
  text only.
- **A8** — `newTabAt` had zero production callers (only `TabInsertIndexTest`
  tested `clampTabInsertIndex`); the checklist row was annotated
  "delivered via position enum".
- **B3** — `WebPageTab.onRenderProcessGone` returned true for null/stale view.
- **B4** — no `"Killed but recovered"` / `"WebViewCrash-"` strings anywhere.
- **C1/C2** — single slots `pendingJsResult` and `pendingAskOpenTab` (bare
  `Message`); a second request clobbers the first.
- **D2** — `sslBypassOnce` removed only in `onReceivedSslError`; a reload
  succeeding without the error re-firing leaves the entry, so a later
  genuine cert failure auto-proceeds.
- **D3** — `sslErrorUrls` append-only (add/contains only); a fixed cert still
  shows Invalid; nothing clears on tab close.

## Root causes

A1: the close-browser action had no delete semantics — `finish()` leaves the
session file on disk and the normal save path re-writes it. A6/A7: tab
creation throws (WebView constructor / restore) on paths the dialog never
reached, and the dialog carried no exception payload. A8: two insertion
primitives (`newTabAt` index-based, `newTab` enum-based) with only one wired
in. B3/B4: renderer-gone handler never distinguished "no live view" from a
real crash and never logged the 1DM tags. C1/C2: single-slot fields instead of
queues. D2/D3: one-time bypass and error-URL sets had no settle/cleanup
transition — entries were written on error and never spent or cleared.

## Fixes (all production, behaviour-preserving except the named semantics)

### `:fulguris-core`
- `browser/TabsManager.kt`
  - **A1**: public `var discardSavedTabs = false` (precedent:
    `dropCrashedTabOnRestore`); `fun deleteSavedTabs()` sets the flag +
    `deleteSessionFiles()` (current session file + legacy
    `SAVED_TABS.parcel` + TEMP/BACKUP variants); `saveState()` early-returns
    to delete instead of saving when the flag is set; the async
    `saveCurrentSession` launch aborts when the flag is set (a queued write
    cannot undo the delete).
  - **A6**: `initializeTabs` per-initializer catch now calls
    `host.onTabCreateFailed(formatTabCreateFailureDetail(ex))` (toast
    dropped); incognito branch and home-tab fallback wrapped the same way;
    `recoverClosedTab` wrapped (message shown only on success); `setupTabs`
    guarded against empty restore (`if (tabs.isNotEmpty())` before
    `tabChanged(... tabs.last() ...)` — previously threw
    `NoSuchElementException`).
  - **A8**: `newTab(initializer, NewTabPosition)` resolves the enum to an
    explicit index (BEFORE→currentIndex, AFTER→currentIndex+1, START→0,
    END→size; −1/no current tab → append) and inserts via `newTabAt` — one
    insertion path, one clamp rule. `newTabAt` KDoc updated as the single
    insertion primitive.
  - **A7**: pure `fun formatTabCreateFailureDetail(ex: Throwable): String` —
    `"$message ($classSimpleName)"`, class name alone when the message is
    blank.
- `FulgurisHost.kt` — added `fun onTabCreateFailed(detail: String?)` with a
  default impl falling back to
  `showMessage(detail ?: "The tab couldn't be created.")` (default methods
  are an established pattern in this interface).
- `view/WebPageTab.kt`
  - **B3**: `onRenderProcessGone(view, detail)` returns false when
    `view == null` or `webView == null` (no live EWebView), before the
    stale-view silent-destroy branch (still returns true).
  - **B4**: after `renderProcessCrashed = detail.didCrash()`, logs
    `FulgurisLog.tag("WebViewCrash-$id").e(...)` when crashed,
    `FulgurisLog.tag("Killed but recovered").i(...)` when killed.
  - **D3**: `destroyWebView()` calls `webPageClient.clearSslErrorState()`
    (guarded by `::webPageClient.isInitialized`).
- `view/WebPageClient.kt` (**D2/D3**)
  - New `private var sslErrorForCurrentLoad = false`; reset in
    `onPageStarted`, set true in `onReceivedSslError` (after
    `handler.cancel()`).
  - New `fun clearSslErrorState()` (clears `sslErrorUrls`, `sslBypassOnce`,
    flag). New `internal fun settleSslStateAfterLoad(url: String)`: no-op if
    an error fired during the load; otherwise removes the bypass entry for
    the URL and, if the URL was in `sslErrorUrls` and is https, removes it
    and sets `sslState = SslState.Valid`. Called from `onPageFinished` on
    the fully-loaded (non-skip) path only. Rationale: a bypassed load keeps
    its entries (the cert is still invalid); a fixed-cert revisit drops
    them. Removing the entries in `onPageStarted` was rejected as wrong —
    the error fires after start, so it would prompt-loop.
- `view/WebPageHeader.kt` (test-enabler, behaviour-preserving): the default
  title now resolves lazily — `getTitle()` resolves
  `appContext.getString(R.string.action_new_tab)` on first read and caches
  it; `setTitle`/supplied titles still win. Previously the eager lookup at
  construction killed tab creation in resource-less environments (the
  injected WebView throw in `TabCreateFailureTest` was pre-empted by a
  `NotFoundException` for the string resource — proven by a debug run, print
  removed afterwards).

### `:app`
- `neo/PendingPromptQueue.kt` (new) — generic FIFO `PendingPromptQueue<T>`
  (`enqueue` returns true when it became head, `head()`, `completeHead()`,
  `size`, `isEmpty`), mirroring `PendingPermissionQueue`; plus
  `data class PendingJsDialog(kind, url, message, defaultValue, onResult)`
  and `data class PendingAskOpenTab(resultMsg: Message, domain: String)`.
- `neo/FulgurisBrowserHost.kt`
  - **C1/C2**: `pendingJsResult` / `pendingAskOpenTab` fields replaced with
    `pendingJsDialogs` / `pendingAskOpenTabs` queues; `showJsDialog`
    enqueues + shows the head via `showHeadJsDialog()`; the answer methods
    call `completeHeadJsDialog(value)` (completes head, shows next);
    `onCreateWindow` ask-open-tab path enqueues + shows the confirm only
    for the head; `answerOpenTabConfirm` completes the head (opens on
    Allow) + shows the next head's confirm.
  - **A1**: `closeBrowser()` calls `tabsManager.deleteSavedTabs()` before
    `finish()`.
  - **A6/A7**: `override fun onTabCreateFailed(detail: String?)` forwards to
    `state.showTabCreateFailed(detail)`; `duplicateTab` wrapped (returns
    null on failure, resets `nextTabIncognito`); `restoreClosedTab` wrapped
    and the entry is removed only after successful creation (a failed
    restore keeps the entry for retry); `importTabStoreTabs` wraps per-tab,
    collects the first failure, shows the dialog once after the loop, other
    tabs still import; the existing dialog sites `showNoTabs`,
    `openRefreshTab`, `openTab`, `openTabInBackground` now pass
    `formatTabCreateFailureDetail(e/ex)`.
  - `openPopupTab` left as-is (returns false on failure, no dialog) — the
    audit did not name it; recorded here as an out-of-scope observation.
- `ui/model/NeoState.kt` — `var tabCreateFailedDetail by
  mutableStateOf<String?>(null)`; `showTabCreateFailed(detail: String? =
  null)` stores the blank-stripped detail; `dismissTabCreateFailed()` clears
  it.
- `ui/screens/BrowserDialogs.kt` — `TabCreateFailedDialog` renders
  `state.tabCreateFailedDetail` as a second smaller text line when present.

### `MainActivity.kt` — NO change (verified, not assumed)
`MainActivity` holds no tab persistence: its `onStop` only handles the app
lock. The browser lifecycle and the save vector live in the host
(`syncTabsToState()` → `tabsManager.saveState()`), so A1 is fixed entirely
in `TabsManager` + `FulgurisBrowserHost`.

## Cross-lane unblocks (F-HANDOFF's in-flight code, minimal + behaviour-neutral)

F-HANDOFF was actively editing `:app` while this lane verified; its code
blocked `:app` compilation twice. Both fixes are one-line, behaviour-neutral,
and still present in the tree at lane end (verified by grep after the green
run — `FulgurisBrowserHost.kt` mtime 00:53:23, `LinkExpiredNotifier.kt` mtime
00:57:51, both fixes intact):

1. `FulgurisBrowserHost.kt:2469` (`fetchBlobMetadata`, Gap 8): the compiler
   inferred `suspendCancellableCoroutine`'s result as `Nothing?`
   (`ARGUMENT_TYPE_MISMATCH: actual type is 'String?', but 'Nothing?' was
   expected`). Fix: explicit type argument
   `suspendCancellableCoroutine<String?>`.
2. `LinkExpiredNotifier.kt:177` (`parseBatch`, Gap 15): `ids.isNullOrEmpty()`
   does not exist for `LongArray?` (stdlib has it only for `Array<T>?` /
   `CharSequence?` / `Collection?`). Fix:
   `if (ids != null && ids.isNotEmpty()) return ids.toList()`.

F-HANDOFF owns these files; it must re-verify both lines when it lands (a
later save from its editor state could re-introduce the errors). `DownloadHandoff.kt`,
`DownloadRefresh.kt`, `DownloadEditorDialog.kt`, `EngineImpl.kt`,
`RequestPipeline.kt` were NOT edited.

## Tests

### New — `:fulguris-core` `browser/TabFailureHandlingTest.kt`
`TabCreateFailureTest` (4): detail formatting (message+class; blank-message
fallback to class); restore reports the failure to the host dialog with
detail (throwing host, `FakeHost.throwOnTabWebViewCreated`, fired inside tab
construction); restore succeeds without a dialog (1 tab).
`DeleteSavedTabsTest` (1): plants session file `SESSION_Default`,
`deleteSavedTabs()` deletes it + sets the flag, `saveState()` with
`isInitialized=true` does not rewrite it (polls 2 s past the async-write
window). `WebPageTabRenderProcessGoneTest` (3): null view → false; destroyed
tab + stale view → false (host not notified); live tab → true + host
notified. Hand-written fakes (proven `FulgurisDownloadListenerTest` pattern;
no mocking library in test deps). Fixture: `WebPageHeader.defaultFavicon`
static bitmap set in `setUp`; sessions seeded via
`sessions.setCurrentSession("Default")` so restore takes the
load-a-session-file branch (the blank-session branch reads library string
resources Robolectric cannot see).

### New — `:app`
`neo/PendingPromptQueueTest.kt` (4, plain JUnit): head semantics, second
waits, complete-in-order, dialog-entry ordering with callbacks.
`neo/JsDialogQueueTest.kt` (1, Robolectric): real `FulgurisBrowserHost(app,
state)` + `awaitReady`; two `showJsDialog` calls, first shows,
`state.answerJsDialog("")` answers the first and shows the second, both
callbacks fire in order, dialog null at end. (Test bug found and fixed in
the run: the state needs `state.browserBridge = host` — production wires
this in `MainActivity` — or answers never reach the host.)
`neo/CloseBrowserDeletesTabsTest.kt` (1, Robolectric): real host, await
ready, polls up to 10 s for the init-written session file, `host.closeBrowser()`,
asserts the file is gone immediately. Uses file existence (not a bundle
read-back) as the signal: the session bundle holds WebView state that
Robolectric cannot always unparcel, but the delete under test is a file
delete either way.
`ui/model/NeoStateBrowserTest.kt` (+1): A7 — detail stored on show, cleared
on dismiss.

### Not written (honest gap)
D2/D3 have NO dedicated unit tests: `WebPageClient` needs a real tab +
resources for `onReceivedSslError`, and seeding its private `sslErrorUrls` /
`sslBypassOnce` requires driving that path (which calls library `getString`,
invisible in fulguris-core Robolectric; `:app` tests have merged resources
but need a ~60-method fake host). Neighbour SSL tests pass instead (below);
`settleSslStateAfterLoad` is `internal` and unit-testable in principle if a
fake-host harness is built later. C2 has no direct `onCreateWindow` queue
test (`askOpenTab` needs per-site settings through the host's private
`domainSettings`); queue mechanics are proven by the generic
`PendingPromptQueueTest` + the C1 host test mirror.

## Test results (ElementTree-parsed JUnit XML, mtimes verified fresh)

- **`:fulguris-core` run 1** — log `~/workspace/gap-tabs-crash-core1.log`,
  BUILD SUCCESSFUL in 23 s, XMLs 00:48:51 UTC 2026-12-03: **36 tests, 0
  failures** — `TabCreateFailureTest` 4/0, `DeleteSavedTabsTest` 1/0,
  `WebPageTabRenderProcessGoneTest` 3/0, `TabInsertIndexTest` 5/0,
  `TabSessionPersistTest` 4/0, `CrashRestoreDropTest` 6/0,
  `SessionsManagerTest` 6/0, `SslErrorCodeTest` 4/0, `SslErrorDetailsTest`
  3/0. Run script `/tmp/tabs-crash-run-core.sh` (retry loop on
  journal-lock/daemon errors; shared daemon, no separate Gradle home).
- **`:fulguris-core` run 2 (neighbours)** — log
  `~/workspace/gap-tabs-crash-core2.log`, BUILD SUCCESSFUL in 21 s, XMLs
  00:58:20 UTC 2026-12-03: **14 tests, 0 failures** —
  `FulgurisDownloadListenerTest` 7/0, `WebPageTabHeadersTest` 3/0,
  `WebPageTabLongPressTest` 2/0, `TabModelTest` 2/0.
- **`:app`** — log `~/workspace/gap-tabs-crash-app1.log`, BUILD SUCCESSFUL
  in 42 s, XMLs 00:57:38 UTC 2026-12-03: **124 tests, 0 failures** —
  `PendingPromptQueueTest` 4/0, `JsDialogQueueTest` 1/0,
  `CloseBrowserDeletesTabsTest` 1/0, `NeoStateBrowserTest` 62/0 (61 prior +
  1 new A7 test), `FulgurisBrowserHandoffTest` 32/0, `CrashDecisionTest`
  5/0, `TabImportDecisionTest` 5/0, `FulgurisBrowserHostEdgeStateTest` 1/0,
  `SslStrandTest` 3/0, `TabStoreTest` 10/0. Run script
  `/tmp/tabs-crash-run-app.sh`. The `:app` run's first two attempts failed
  on the F-HANDOFF compile errors above (fixed, then green on attempt 3);
  the JS-queue test failed once on the missing `browserBridge` wiring in
  the test (fixed); the close-browser test failed once on bundle
  read-back (switched to file existence, then green).

**Total: 174 tests, 0 failures.** No test weakened, deleted, or skipped.
Delta-testing only (changed/new surfaces + neighbours).

## Checklist
- `1dm-parity.md` rows ticked `done — 2026-12-03`: §12 insert-at-index
  (A8), §12 tab-creation-failure dialog (A6/A7), §13 log tags (B4), §13
  null-EWebView (B3), §13 dialog actions incl. close-browser delete (A1),
  §15 JS alert/confirm queue (C1), §15 ask-open-tab queue (C2). D2/D3 had
  NO checklist rows (audit-only items) — two new §14 rows were added and
  ticked done (§14: 8 → 10 rows; total 539 → 541 rows; the coordinator
  reconciles the counts in `1dm-parity.md` + `plan.md`).
