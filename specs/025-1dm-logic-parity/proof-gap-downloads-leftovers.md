# Proof — Spec 025 downloads leftovers (re-audit R-5 / R-6 / R-7)

Fix lane, 2026-12-03 (~07:20–07:55 PKT). Tree `~/workspace/project-neo`.
No push to GitHub, no CI run, no SSH/VPS (per task scope). Clean-room:
1DM research notes read for analysis only; no 1DM code/strings/assets
copied anywhere.

Source of the gaps: FINAL re-audit
(`proof-reaudit-capture-downloads.md` §4, R-5/R-6/R-7). Each gap was
re-verified in code before fixing (see §1). No test was weakened,
deleted, or skipped. Delta testing only: the four affected test
classes, nothing else.

## §1. Root causes (verified in code before fixing)

### R-5 — Cookie aliases accumulate (P2, hygiene leak)

- `EngineImpl.enqueue` (`core-engine/.../EngineImpl.kt:1939-1954`) mints
  a fresh `browser-cookie-<uuid>` alias in the credential store on
  every browser download carrying a session cookie (playlist path too,
  via `playlistCookieRef`, `:1980` → `:2241`); only the alias lands on
  the row (`cookieRef`, `:2029` / `:2241`).
- `CredentialStore.remove` existed (`core-runtime/.../CredentialRef.kt:34`)
  with **zero production callers** (only `CredentialStoreTest`).
- Row deletion (`DefaultDownloadCommands.remove`,
  `automation/.../DownloadCommands.kt:282-293` pre-fix) paused,
  cancelled, deleted the Room row and optionally the file — never
  removed the alias. The second production delete path,
  `DownloadServiceCommandDispatcher.delete`
  (`core-engine/.../DownloadServiceCommand.kt:201` pre-fix,
  `ACTION_DELETE_LIST`), did the same. Consequence: unbounded
  Keystore growth, session cookies outliving their downloads.

### R-6 — `notifyBatch` has no direct test (P2, test gap)

- `LinkExpiredNotifier.notifyBatch`
  (`app/.../service/LinkExpiredNotifier.kt:92-118`) — REFRESHING_LINK
  filter, dedup key `(id to updatedAt)`, single-vs-batch title,
  notification id = first id, `canPostNotifications` gate.
- `LinkExpiredNotifierTest` (5 tests) covered only `parseBatch` /
  intent shape; nothing posted a notification or exercised
  `notifyBatch`. No `DownloadRepository` fake existed in `:app`
  tests. A bug here silently drops the batch notification — the user
  never learns links expired.

### R-7 — §4 "Failure behaviour" row still partial (P2, diagnostic)

- `EngineImpl.runServiceWorker` (`EngineImpl.kt:6203+` pre-fix) — any
  drain failure (timeout, truncation, invalid chunk, page closed)
  reset the part and fell back to HTTP via `restartDownload(...)`
  with no reason, so `errorReason` was cleared and the drain
  `IOException`'s cause was never recorded on the row. If the HTTP
  fallback then failed, `errorReason` named the HTTP failure, not
  the SW failure. The fallback itself IS the specified behaviour
  ("close the prepared download and fall back"), so this is
  diagnostic only — the residual the checklist row honestly kept as
  `partial — 2026-12-02`.

## §2. Fixes

### R-5 — remove the alias with the row (both delete paths)

- `DefaultDownloadCommands` takes an optional
  `credentialStore: CredentialStore? = null` (trailing, default null
  — all existing call sites compile unchanged). `remove()` now, after
  `repository.delete(id)`, removes `row.cookieRef` via
  `credentialStore?.remove(CredentialRef(alias))`, best-effort inside
  `runCatching` — a store failure never fails the remove. `removeFinished`
  is covered automatically (it calls `remove` per row).
- `DownloadServiceCommandDispatcher` takes the same optional param;
  its `delete()` reads the row first (`repository.get(id)`), then
  removes the alias best-effort after the delete.
- Wiring: `DownloadCommandsModule.provideDownloadCommands` now takes
  `credentialStore: CredentialStore` (provided by `DataModule` in
  `SingletonComponent`) and passes it through;
  `DownloadService` gains an `@Inject lateinit var credentialStore`
  and passes it to its dispatcher.

**Why removal on delete is safe — the alias-sharing proof.**
An alias can be shared by two live rows only if some path writes one
alias onto two rows. Exhaustive check of every `cookieRef` write in
main sources:

- Row-column writes: exactly two — `EngineImpl:2029` (file enqueue)
  and `:2241` (playlist enqueue). Each writes the alias minted once
  per `enqueue` call (`:1944`, `UUID.randomUUID()`), and each enqueue
  call performs exactly one `repository.insert` (`:1984`, `:2217`).
  A playlist writes ONE row (its segments go to `playlist_segments`,
  which carries no cookie ref).
- The journal-restore path (`:5373`) rebuilds its row without
  `cookieRef` (defaults null) — it restores the same row id, never a
  second row.
- Caller-supplied refs: `PerDownloadOptions.cookieAlias` is typed by
  the user in the add sheet, never prefilled from a row (redownload
  opens the sheet with the URL only); `DownloadCapture.assembleCapture`
  has no production callers; both redownload paths
  (`NeoViewModel.redownload`, `DownloadsListViewModel.redownload`)
  build a fresh `EnqueueRequest(url, fileNameOverride)` with no
  cookie ref. `replaceUrlAndResume` keeps the SAME row. No
  `copy(cookieRef = ...)` exists anywhere.
- Therefore at most one live row references a given
  `browser-cookie-<uuid>` alias, and removing it on that row's delete
  cannot break another row.
- Deliberately NOT removed: the row's FTP / proxy credential refs —
  those are user-owned shared credentials, not per-row aliases.

### R-6 — direct `notifyBatch` tests (+ minimal fake)

- `LinkExpiredNotifierTest` gains a minimal `FakeDownloadRepository`
  (map-backed `get()`; every other method fails loudly with
  "not used by notifyBatch tests") and a `FakeDownloadEngine`
  (all calls fail loudly; the flows are empty — `notifyBatch` never
  touches the engine). Five new tests, all Robolectric
  (`ShadowNotificationManager`; POST_NOTIFICATIONS granted via
  UiAutomation, the same path `DownloadNotificationsTest` uses, with
  the `ContextWrapper` reporting `com.dreamsofts.neodm` — the test SDK
  is 35, so the permission gate runs):
  1. batch of 3 → exactly ONE notification, id = first id, title
     "3 links expired", text "Tap to refresh"; the tap intent carries
     all 3 ids (`parseBatch` == `[7, 8, 9]`) with the first as the
     legacy single extras.
  2. single → the single notification (title = file name, text
     "Link expired — tap to refresh").
  3. mixed statuses → only the `REFRESHING_LINK` row is notified.
  4. unknown ids / empty batch → no notification.
  5. dedup → a second call for the same expiry posts nothing
     (still 1 notification; no notification id 8).

### R-7 — record the drain-failure cause in `errorReason`

- Both fallback branches in `runServiceWorker` now pass
  `reason = "SW_DRAIN_FAILED"` to `restartDownload` (the
  `InterruptedIOException` page-closed branch and the generic
  `Exception` timeout/truncation/invalid-chunk branch). The fallback
  behaviour itself is unchanged (reset part, clear stale total,
  return `false` → HTTP path); the progress `emit` / `DROP_OLDEST` /
  `tryEmit` choke point from `proof-gap-engine-progress.md` was not
  touched.
- Lifecycle of the code (why this is safe and non-stale):
  `errorReason` holds a machine-readable code only
  (`DownloadEntity` KDoc) — `SW_DRAIN_FAILED` follows the existing
  code convention (`LINK_EXPIRED`, `CAP_SPENT`, ...). It is NOT in
  `networkWaitReasons`, so the worker-start gate-pass does not clear
  it during the fallback. A completed fallback clears it at publish
  (`errorReason = null` on COMPLETED). An HTTP failure overwrites it
  with the HTTP reason (existing `failRow` behaviour — the drain
  cause then lives only in the test-visible window, which is the
  specified diagnostic).
- New test in `SwHandoffEngineTest`: failing drain + `server.url("slow")`
  (1 MiB @ 256 KiB/s, so the fallback transfer lasts seconds) — polls
  the row every 50 ms (30 s timeout) for
  `errorReason == "SW_DRAIN_FAILED"`, then awaits COMPLETED and asserts
  the code is cleared (`assertNull`). A terminal-row assertion alone
  could never catch it (completion clears the code), which is why the
  test polls during the fallback.

## §3. Per-run test counts (JUnit XML parsed with ElementTree, never regex)

All runs: shared daemon `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, XML freshness
verified by mtime after each run. Scoped runs only (the four affected
test classes).

| Run | Log | Result |
|---|---|---|
| automation run1 — `DownloadCommandsTest` | `/tmp/dl-leftovers-automation-run1.log` | **Infra fail, no tests ran**: journal-lock timeout (another lane's daemon held `~/.gradle/caches/journal-1`) |
| automation run2 — `DownloadCommandsTest` | `/tmp/dl-leftovers-automation-run2.log` | **BUILD SUCCESSFUL in 19 s — XML (mtime 2026-12-03 02:26:19 UTC): 36 tests, 0 failures, 0 errors, 0 skipped, 0.804 s** (32 pre-existing + 4 new R-5 tests, all listed in §4) |
| engine run1 — `SwHandoffEngineTest` + `DownloadServiceCommandTest` | `/tmp/dl-leftovers-engine-run1.log` | **BUILD SUCCESSFUL in 45 s — XML (mtime 2026-12-03 02:27:10 UTC): SwHandoffEngineTest 6 tests, 0 failures, 0 errors, 0 skipped, 7.157 s; DownloadServiceCommandTest 15 tests, 0 failures, 0 errors, 0 skipped, 0.367 s** (first attempt; 5 + 1 new R-7 test, 14 + 1 new R-5 test) |
| app attempts 1–5 — `LinkExpiredNotifierTest` | `/tmp/dl-leftovers-app-run1..5.log` | **All infra-failed, no tests ran** (see §5 — a concurrent lane's in-flight `:fulguris-core` edits broke compilation, then journal-lock timeouts) |
| app retry 1–2 — `LinkExpiredNotifierTest` | `/tmp/dl-leftovers-app-retry1..2.log` | **Infra fail**: journal-lock timeouts (owner PID 3245) |
| app retry 3 — `LinkExpiredNotifierTest` | `/tmp/dl-leftovers-app-retry3.log` | **BUILD FAILED in 12 s — compile, not my code**: `:app:compileDebugUnitTestKotlin` failed on two OTHER lanes' test files (`FulgurisBrowserHandoffTest.kt:423` — `serviceWorkerBridge` private in `WebPageTab`; `DownloadsScreenScheduleTest.kt:8` — unresolved `onAllNodes`); no error in any file this lane touched. Main `:app:compileDebugKotlin` was UP-TO-DATE and the compiled `DownloadService.class` (02:25:39) is newer than the edited source (02:23:04), so the `DownloadService` wiring change compiles. |
| app retryB 1–3 — `LinkExpiredNotifierTest` | `/tmp/dl-leftovers-app-retryB1..3.log` | **Infra fail**: journal-lock timeouts (all three) |
| app retryC 1 — `LinkExpiredNotifierTest` | `/tmp/dl-leftovers-app-retryC1.log` | **Infra fail**: journal-lock timeout (1 m 13 s) |
| **app retryC 2 — `LinkExpiredNotifierTest`** | **`/tmp/dl-leftovers-app-retryC2.log`** | **BUILD SUCCESSFUL in 51 s — XML (mtime 2026-12-03 02:51:22 UTC): 10 tests, 0 failures, 0 errors, 0 skipped, 14.71 s** (5 pre-existing intent tests + 5 new `notifyBatch` tests) |

Negative controls: none run by reverting the fix. The new tests are
discriminating by construction, verified by code inspection:
`SW_DRAIN_FAILED` exists nowhere in the tree except the two new
`restartDownload` call sites and the new test (grep-verified), and
pre-fix `restartDownload` was called with no reason (→ `errorReason`
cleared), so the R-7 poll could never observe the code pre-fix;
pre-fix `remove` never touched the credential store, so the R-5
`assertNull(store.resolve(...))` assertions could never pass pre-fix.

## §4. New tests (all green, in the counts above)

- `DownloadCommandsTest` (4): `remove deletes the row's
  session-cookie alias from the credential store`; `remove with no
  cookie alias leaves other aliases alone`; `remove without a store
  still deletes the row`; `removeFinished deletes the cookie aliases
  of the finished rows`.
- `DownloadServiceCommandTest` (1): `delete list removes the rows
  session-cookie aliases`.
- `LinkExpiredNotifierTest` (5): `notifyBatch posts one notification
  for a batch of expired links`; `notifyBatch for a single expired
  link posts the single notification`; `notifyBatch skips rows that
  are not refreshing their link`; `notifyBatch posts nothing for
  unknown ids or an empty batch`; `notifyBatch dedups - a second call
  for the same expiry posts nothing`.
- `SwHandoffEngineTest` (1): `sw drain failure names SW_DRAIN_FAILED
  on the row while the http fallback runs`.

## §5. What the `:app` verification delay was (for the coordinator)

The `:app` run took 11 attempts over ~25 minutes, all infra, none
caused by this lane:

1. Attempts 1–5: `:fulguris-core:compileDebugKotlin` failed — a
   concurrent lane was mid-edit on `WebPageChromeClient.kt`
   (modified 02:28:22, return-type mismatch at `:438`) and
   `WebPageClient.kt` (modified 02:27:30, `onLoadResource` return
   type at `:499`). Both files are outside this lane's scope
   (`WebPageClient.kt` explicitly forbidden). The lane fixed its
   errors at 02:34:43 (sizes changed, compile passed after).
2. Retry 3 got past main compilation and failed on two OTHER lanes'
   test files (see §3) — again outside this lane's scope; the lane
   owners fixed them during 02:39–02:47 (both files re-edited).
3. Seven attempts died on the shared-Gradle journal lock (owner PID
   3245, another lane's daemon building continuously); each was
   retried per the shared-daemon rule (same 2048 m heap + same tmpdir,
   no separate Gradle home). RetryC 2 finally got the lock and went
   green.

No file outside this lane's scope was edited to unblock anything.

## §6. Files changed

- `automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommands.kt` —
  optional `credentialStore` param + alias removal in `remove()`.
- `automation/src/main/java/com/dreamsofts/neodm/automation/DownloadCommandsModule.kt` —
  passes the store into `DefaultDownloadCommands`.
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/DownloadServiceCommand.kt` —
  optional `credentialStore` param + alias removal in `delete()`.
- `app/src/main/java/com/dreamsofts/neodm/service/DownloadService.kt` —
  `@Inject credentialStore` + passes it to the dispatcher.
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` —
  `reason = "SW_DRAIN_FAILED"` in both `runServiceWorker` fallback
  branches (+ comments). Nothing else in the engine touched.
- `automation/src/test/java/com/dreamsofts/neodm/automation/DownloadCommandsTest.kt` —
  4 new R-5 tests.
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/DownloadServiceCommandTest.kt` —
  1 new R-5 test + `cookieRef` param on `seed()`.
- `app/src/test/java/com/dreamsofts/neodm/service/LinkExpiredNotifierTest.kt` —
  minimal `FakeDownloadRepository` + `FakeDownloadEngine`, 5 new R-6 tests.
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/SwHandoffEngineTest.kt` —
  1 new R-7 test.
- `specs/025-1dm-logic-parity/1dm-parity.md` — §4 "Failure behaviour"
  row `partial — 2026-12-02` → `done — 2026-12-03` (R-7); step-17
  row + launch-intent row annotated with the R-5 / R-6 fixes and
  counts. No row added or removed (counts unchanged).
- This proof file: `specs/025-1dm-logic-parity/proof-gap-downloads-leftovers.md`.

## §7. Not touched (scope check)

`FulgurisBrowserHost.kt`, `MainActivity.kt`, `TabsManager.kt`,
`WebPageClient.kt` — untouched. The engine progress `emit` /
`DROP_OLDEST` / `tryEmit` choke point — untouched. No push, no CI,
no SSH/VPS.
