# Proof — Gap 13: blocked-popup notice auto-dismiss + single-slot transport (re-audit R-3), 2026-12-03

Lane: Gap 13 fix for Spec 025. Scope: `NeoDmApp.kt` (notice),
`FulgurisBrowserHost.kt` (popup transport region only),
`NeoState.kt` (notice state), `PendingPromptQueue.kt` (queue item),
tests, the §8 checklist row, this proof. No push, no CI, no SSH/VPS.
Clean-room: reimplemented in NeoDM's own code; no 1DM code/strings/assets.

## Root cause

Verified in code by the re-audit (`proof-reaudit-capture-downloads.md`,
R-3), and confirmed again in this lane before editing:

- **Auto-dismiss:** `NeoDmApp.kt:118-124` ran
  `LaunchedEffect(state.blockedPopupKey) { if (state.blockedPopupDomain
  != null) { delay(8000); state.dismissBlockedPopup() } }` — the
  comment itself admitted "dropping it drops the held pop-up". After
  8 s the notice vanished and the held `Message` was dropped with it,
  so a user who had not read the notice yet could never open the
  blocked pop-up. 1DM holds the notice until the user acts.
- **Single-slot transport:** `FulgurisBrowserHost.kt:501` held one
  `pendingBlockedPopup: Pair<Message, String>?` — a second blocked
  pop-up overwrote the first's held `Message`, and the first tab
  could never open. 1DM queues multiple blocked pop-ups.
- **No user dismiss:** the 8 s timer was the notice's ONLY dismiss
  path — the snackbar offered Show / Always allow but no Dismiss, so
  removing the timer alone would have left a notice the user could
  never clear without acting on the pop-up.

## Fix

- **`NeoDmApp.kt`:** the blocked-popup `LaunchedEffect` (delay 8000
  + dismiss) is deleted entirely. The toast (1800 ms) and "Tab
  closed — Undo" (5000 ms) auto-dismiss timers are untouched. A
  comment records that the notice is persistent and leaves only on
  Show / Always allow / Dismiss. `BlockedPopupSnackbar` gains a
  **Dismiss** button (`state.dismissBlockedPopup()`) and, when more
  pop-ups are queued, a count line ("1 more pop-up blocked" /
  "N more pop-ups blocked").
- **`FulgurisBrowserHost.kt` (popup region only):** the single slot
  is replaced by `PendingPromptQueue<PendingBlockedPopup>` (FIFO,
  same queue shape as the C2 ask-open-tab queue). The block site
  enqueues and shows the head's notice; `showBlockedPopup()`,
  `allowPopupsForSite()` and `dismissBlockedPopup()` complete the
  head and surface the next queued pop-up via the new
  `showNextBlockedPopupNotice()` helper (head's domain + URL, count
  = queue size − 1). `openPopupTab` itself and the SafeMode marker
  code are untouched (crash-hardening lane's R3 dialog intact).
- **`PendingPromptQueue.kt`:** new `PendingBlockedPopup(resultMsg,
  domain, popupUrl)` data class next to `PendingAskOpenTab`.
- **`NeoState.kt`:** `blockedPopupKey` (only used by the deleted
  timer) is removed; new `blockedPopupQueuedCount` state and
  `showBlockedPopup(domain, popupUrl, queuedCount = 0)` carry the
  head + count. Show / Always allow / Dismiss clear domain, URL
  and count, then call the bridge (which surfaces the next queued
  pop-up, if any). The `BrowserBridge.dismissBlockedPopup` KDoc now
  says "the snackbar's Dismiss" instead of "the snackbar's
  auto-dismiss".

## Tests (all from JUnit XML parsed with ElementTree; mtimes verified fresh)

| Run (log) | Class | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| gap13-run2.log | `com.neodm.ui.screens.BlockedPopupNoticeTest` (new) | 3 | 0 | 0 | 0 |
| gap13-run3.log | `com.dreamsofts.neodm.neo.FulgurisBrowserHandoffTest` | 46 | 0 | 0 | 0 |
| gap13-run3.log | `com.neodm.ui.model.NeoStateBrowserTest` | 63 | 0 | 0 | 0 |
| gap13-run3.log | `com.dreamsofts.neodm.neo.PopupTabFailureTest` (guard) | 2 | 0 | 0 | 0 |
| **Total** | | **114** | **0** | **0** | **0** |

New tests:

- `BlockedPopupNoticeTest` (Compose, `NeoDmApp` under Robolectric):
  "blocked pop-up notice does not auto-dismiss after 8 seconds" —
  fake clock (`mainClock.autoAdvance = false`), advance 30 000 ms
  past the old 8 s timer, notice still displayed, then Dismiss
  clears it (state assert + node assert); "shows the queued count"
  (2 → "2 more pop-ups blocked"); "shows the singular count"
  (1 → "1 more pop-up blocked").
- `FulgurisBrowserHandoffTest`: "two blocked pop-ups queue FIFO and
  acting on one surfaces the next" (2 blocks → queue size 2, count 1;
  Show opens the first and surfaces the second; Show again opens the
  second, notice clears); "dismissing a blocked pop-up surfaces the
  next queued one" (Dismiss drops the head without opening a tab;
  second surfaces; second Dismiss clears, no tab opened).
- `NeoStateBrowserTest`: "blocked pop-up notice carries the queued
  count and clears it on action" (count set/read, cleared on
  Dismiss / Show / Always allow; bridge calls recorded).

Neighbouring guard: the existing B-09 test in
`FulgurisBrowserHandoffTest` ("blocked pop-up offers Show and Always
allow, then opens freely") and `PopupTabFailureTest` (R3 dialog)
both pass unchanged.

## Notes

- Test-run friction (not a product issue): runs 1–1b hit the shared
  Gradle journal-1 lock held by a sibling lane's live daemon
  (PID 26516, not stale — left alone); the lane runner retried and
  got through. The first `BlockedPopupNoticeTest` run failed only
  on the trailing Dismiss assert: the click had cleared
  `state.blockedPopupDomain` (diagnostic assert passed) but the
  frozen test clock meant the removal never recomposed — the test
  now pumps the clock (`advanceTimeBy(100)`) after the click before
  asserting on the tree. Production is unaffected (real frame clock).
- The §8 checklist row already read "done — 2026-12-02", which the
  re-audit showed was false in code. The row is corrected to the
  real verification date and this proof (see below).

## Checklist

- §8 blocked-popup notice row (line 314): flipped to
  `done — 2026-12-03 (Gap 13 / R-3 fix; proof-gap-popup-notice.md)`.
