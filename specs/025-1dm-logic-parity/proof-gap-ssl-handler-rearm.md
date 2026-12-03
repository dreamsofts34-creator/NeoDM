# Proof — N1 + N2 residuals (final re-audit tabs-crash)

Fix lane for the two P2 residuals in `proof-final-reaudit-tabs-crash.md` §3
(N1, N2). Both are implemented as specified; neither was left open.
No checklist row was flipped (these are residuals, not rows — this
proof is the record). No push to GitHub, no CI run, no SSH/VPS use.
`SafeMode.kt` untouched (file format and threshold behaviour unchanged);
`onPageFinished` clearing and the crash-card paths untouched.

Tree: `~/workspace/project-neo`, main head `5dcac84d`,
version `1.0.0-beta.6` build 8. Clean-room rule honoured: no 1DM
code/strings/assets copied.

## N1 — `onReceivedSslError`: a throw in a pre-cancel check left the `SslErrorHandler` unanswered

### Root cause
`WebPageClient.onReceivedSslErrorUnsafe` answered the handler only at
three points — remembered-ignore `handler.proceed()`, one-time-bypass
`handler.proceed()`, then `handler.cancel()` before the dialog. Both
pre-cancel checks (`domainSettings.ignoreSslErrors(domain)` and
`sslBypassOnce.remove(error.url)`) ran BEFORE `handler.cancel()` was
reached, so a throw in either returned via the outer `failOpenCallback`
with the handler never touched: the load stalled awaiting a decision.
The sibling callbacks already answer in their catch blocks
(`onReceivedHttpAuthRequest` → `handler.cancel()`,
`onFormResubmission` → `dontResend.sendToTarget()`,
`onSafeBrowsingHit` → `callback?.backToSafety(true)`); SSL was the
odd one out.

### Fix
`fulguris-core/.../view/WebPageClient.kt` (`onReceivedSslErrorUnsafe`,
guard section now :927-945): the two pre-cancel checks are wrapped in
try/catch; on throw the handler is answered with `runCatching {
handler.cancel() }` (best-effort, never throws) and the function
returns — no dialog is shown, the load dies instead of stalling.
Post-cancel code (`getAllSslErrorMessageCodes`, dialog building) is
unchanged: it already runs after `cancel()`. The stale comment on the
`onReceivedSslError` override ("the load carries on in whatever state
the handler left it") was corrected to match. This also covers a throw
from `handler.proceed()` itself (the catch then cancels).

### Test-expectation correction (NOT a weakening — read this)
The existing `WebViewCallbackGuardTest.kt:186-207`
(`onReceivedSslError with throwing domain settings does not
propagate`) pinned the buggy behaviour:

- BEFORE (buggy behaviour pinned):
  `assertFalse(shadowOf(handler).wasCancelCalled())` AND
  `assertFalse(shadowOf(handler).wasProceedCalled())`, with the comment
  "the load carries on in its prior state" — for a main-frame SSL error
  with no handler answer, the load in fact stalls awaiting a decision.
- AFTER (fixed behaviour):
  `assertTrue(shadowOf(handler).wasCancelCalled())`,
  `assertFalse(shadowOf(handler).wasProceedCalled())`,
  `assertTrue(fixture.host.sslErrorResults.isEmpty())` (no dialog).

The expectation changed because the behaviour changed (unanswered →
answered with `cancel()`). The test still asserts no throw escapes, no
`proceed()`, and no dialog — strictly more is now asserted (the handler
IS answered), not less.

### New tests (`WebViewCallbackGuardTest.kt`)
- `onReceivedSslError with a throwing one-time bypass set answers
  cancel` (:233): the client's private `sslBypassOnce` is swapped
  (via `ReflectionHelpers.setField`) for a `MutableSet` whose `remove`
  throws, with a non-throwing `DomainSettings` — handler cancelled,
  `proceed()` not called, no dialog. (The real set is an in-memory
  `HashSet`, so the throw can only be driven by swapping the field;
  no production seam was added for this.)
- The corrected existing test above covers throwing
  `domainSettings.ignoreSslErrors` → handler cancelled, no stall.

## N2 — a throw in `onPageStarted` before the host call skipped that load's re-arm

### Root cause
`host.onPageStarted(webPageTab)` was the LAST statement of
`onPageStartedUnsafe` (`WebPageClient.kt:779` before this fix); the
SafeMode re-arm lives in the host's `onPageStarted`
(`FulgurisBrowserHost.kt:1213`, `safeMode?.rearmMarker()`). Everything
above it (`noteNewDocument`, `updateUrlIfNeeded`, `toUri`,
`applyPerSiteSettingsForNavigation`, `applyDesktopModeIfNeeded`, SSL
state computation) could throw first, skipping that load's re-arm —
while `onPageFinished` (a separate callback) would still clear the
marker, so a process death mid-load read clean on the next start and
restored the crashing URL (worst case one extra crash, not a loop).

### Fix — smallest seam, full call NOT reordered
- `fulguris-core/.../FulgurisHost.kt:123`: new default method
  `fun rearmCrashMarker(tab: WebPageTab) = Unit` — re-arms ONLY the
  crash-loop marker. Default no-op, so existing hosts/fakes compile
  unchanged.
- `app/.../neo/FulgurisBrowserHost.kt:1203`: override re-arms for the
  current tab only (`if (tab == currentTab()) safeMode?.rearmMarker()`),
  and `onPageStarted` (:1223) now calls `rearmCrashMarker(tab)` instead
  of `safeMode?.rearmMarker()` directly — one source for the re-arm,
  behaviour identical.
- `fulguris-core/.../view/WebPageClient.kt:705`: `onPageStartedUnsafe`
  calls `runCatching { host.rearmCrashMarker(webPageTab) }` as its
  FIRST statement, before any fallible work (failure logged, never
  aborts the start). The full `host.onPageStarted(webPageTab)` call
  stays last where it is — it depends on state set up above.
- Double re-arm is harmless: `SafeMode.rearmMarker()` is idempotent
  (rewrites the same marker file, itself `runCatching`-guarded), so
  the early call and the full-call re-arm write the same file twice.

### New test (`WebViewCallbackGuardTest.kt:256`)
- `onPageStarted with a throwing step still re-arms the crash
  marker`: a tab whose `DomainSettings.darkMode` throws for
  `example.com` (the throwing step inside `onPageStartedUnsafe`'s
  per-site settings application) — after `client.onPageStarted(...)`,
  `fixture.host.crashMarkerRearms == listOf(tab)` (re-arm happened
  first) AND `fixture.host.pageStartedTabs.isEmpty()` (the full host
  call was never reached). The fake host records rearms via a new
  `crashMarkerRearms` list + `rearmCrashMarker` override in the
  shared `TabFailureFixture.FakeHost`
  (`TabFailureHandlingTest.kt:120,152` — fixture only, no production
  change).

## Files changed
| File | Change |
|---|---|
| `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/view/WebPageClient.kt` | N1: try/catch around the pre-cancel checks in `onReceivedSslErrorUnsafe`, `cancel()` in the catch; comment fix on the override. N2: `host.rearmCrashMarker(...)` first in `onPageStartedUnsafe`. |
| `fulguris-core/src/main/java/com/dreamsofts/neodm/fulguris/FulgurisHost.kt` | N2: new default method `rearmCrashMarker(tab)` (:123). |
| `app/src/main/java/com/dreamsofts/neodm/neo/FulgurisBrowserHost.kt` | N2: `rearmCrashMarker` override (:1203); `onPageStarted` calls it (:1223). |
| `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/browser/WebViewCallbackGuardTest.kt` | N1: SSL expectation corrected (see above); new bypass-throw test (:233). N2: new re-arm test (:256). |
| `fulguris-core/src/test/java/com/dreamsofts/neodm/fulguris/browser/TabFailureHandlingTest.kt` | N2: `FakeHost.crashMarkerRearms` + `rearmCrashMarker` override (fixture only). |

Not touched: `SafeMode.kt`, `onPageFinished`, crash-card paths, the
refresh-fix lane's regions, the plan-staleness lane's files.

## Test runs (delta only; ElementTree parse, fresh mtimes)
Shared daemon rule used for all runs:
`-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`. No test weakened,
deleted, or skipped (except the N1 expectation correction above, which
is a behaviour-fix correction, not a weakening).

| Run | Log | Class(es) | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|---|
| 1 | `/tmp/ssl-rearm-run1.log` | `WebViewCallbackGuardTest` (`:fulguris-core:testDebugUnitTest`, BUILD SUCCESSFUL) | 13 | 0 | 0 | 0 |
| 2 | `/tmp/ssl-rearm-run2.log` | `TabCreateFailureTest` (4) + `DeleteSavedTabsTest` (1) + `WebPageTabRenderProcessGoneTest` (3) — fixture classes sharing the edited `FakeHost` (`:fulguris-core:testDebugUnitTest`, BUILD SUCCESSFUL) | 8 | 0 | 0 | 0 |
| 3 | `/tmp/ssl-rearm-run3.log` | `CrashLoopRearmTest` (`:app:testDebugUnitTest`, BUILD SUCCESSFUL, 213 tasks) — the app host's re-arm path | 2 | 0 | 0 | 0 |

**Total: 23 tests, 0 failures, 0 errors, 0 skipped.** XML mtimes
verified fresh (seconds old) at parse time for each run; counts taken
from each run's own XMLs right after it passed (the `cleanTest` wipe
hazard noted — run 1's 13-test count was recorded before runs 2–3).

Run 1 detail (13 tests): all 11 pre-existing guard tests pass
(including the corrected SSL test and the untouched `onPageStarted
with throwing domain settings` test) plus the 2 new tests
(bypass-throw SSL, re-arm-on-throwing-start). The reflection field
swap for `sslBypassOnce` worked under Robolectric/JDK 17 — no
production seam was needed for it.
