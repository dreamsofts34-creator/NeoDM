# E2E run 6 — bug list (proof)

- **Run:** CI `47242905271`, push `22a52b80` (CI-fix-31 batch), 2026-12-04 ~06:32–06:49 PKT
  (01:32–01:49 UTC).
- **Artifacts:** `~/workspace/e2e-run6/` (`results.txt`, `logcat.txt`, per-flow `logcat-<flow>.txt`,
  `maestro/*.console.log` + `*.xml`, per-flow `maestro/2026-12-04_01*/<flow>/commands.json`,
  `logs/maestro.log`, `screen-hierarchy/*.json` (failure steps only), `screenshots/*.png`,
  `screenshot-after-*.png`, `launch.png`) and `~/workspace/e2e-run6.zip`.
- **CI twin:** run `47242905273` **FAILED** at "Unit tests" — exactly 1 failing test
  (`FilterEngineTest`, name per task brief; coordinator to confirm). Lane A follow-up
  (2026-12-04 ~07:24 PKT, verified by them): `FilterEngineTest` 15/15 locally with the
  sandbox Gradle workaround (`JAVA_TOOL_OPTIONS` / `GRADLE_OPTS="-Djava.net.preferIPv4Stack=true
  -Djavax.net.ssl.trustStore=$HOME/toolchain-scratch/sandbox/truststore/cacerts"`, `--no-daemon`,
  per `sandbox/STATUS.md`), `:feature-browser` 347/0 — that lane is done. The CI failure
  therefore looks environmental or already fixed, not a product regression; see CI section.
- **Workflow:** `.github/workflows/emulator-smoke.yml` (Maestro 2.13.0, `timeout-minutes: 60`).

## Summary

| Flow | Result | Root cause (one line) | Class | Severity | Fix owner |
|---|---|---|---|---|---|
| Stage 1 | PASS | — | — | — | — |
| 01 onboarding | PASS | — | — | — | — |
| 02 browse | PASS | — | — | — | — |
| 03 add-download | PASS | F12 fix works (no editor re-open) | — | — | — |
| 04 tab-survival | PASS | — | — | — | — |
| 05 search | PASS | — | — | — | — |
| 06 tabs | PASS | S-11 fix works (erase + exact-URL assert) | — | — | — |
| 07 bookmarks-history | FAIL | **S-13 (new, flow):** one swipe now rests tile-aligned at items 4–7; `Add` (8th tile) never comes into view | (b) flow | P2 | Flow |
| 08 downloads-manage | FAIL | **F13 (new, app P0):** detail-screen `Remove` tap opens no `Remove download?` dialog | (a) app | P0 | App |
| 09 download-detail | PASS | F12 fix works; detail screen reached (UI-5 verified) | — | — | — |
| 10 sniffer | PASS | — | — | — | — |
| 11 scheduler | PASS | — | — | — | — |
| 12 queues | PASS | — | — | — | — |
| 13 storage | PASS | UI-4 stays closed | — | — | — |
| 14 settings | PASS | — | — | — | — |
| 15 help-diagnostics | PASS | S-12 fix works (own-session heal entries) | — | — | — |
| F09-P0 | STILL OPEN | Probe now runs off Main, but **both** files still fail `WORKER_FAILED` with **zero bytes** — and the pdf995 probe succeeds (206) yet still fails, so the 403 is no longer the (only) story | (a) app | P0 | App |
| UI-8 | NEW | NTP `SourceForge` label ellipsizes to `SourceFor…` — only shortcut label that never shows in full | (c) UI | P2 | App UI |
| UI-9 | NEW | Website sticky bottom bars render half-hidden behind the app's bottom nav (Wikipedia Donate bar, shot 06) | (c) UI | P2 | App UI |

- **Crashes: zero.** `grep -c "FATAL EXCEPTION" logcat.txt` = **0** across all 15 flows + stage 1.
- **13/15 flows pass** (run 5: 10/15; run 4: 8/15) — the CI-fix-31 batch landed: F12 closed,
  F09(a) closed, S-11/S-12 closed, UI-7/UI-5 verified fixed.
- **Fixed since run 5 (proven):** F12 (no second `editor for` line in any flow — the refresh
  capture is now fed to the engine and the refresh tab deleted; flows 03/09 pass);
  F09(a) probe-on-Main (`NetworkOnMainThreadException` count 0; probe tids 8379/10905/11406,
  never the Main tid); S-11 (flow 06: `eraseText: 64` + tail-guard `runFlow` FIRED +
  exact assert `^https://www\.wikipedia\.org$` passed, Wikipedia loaded); S-12 (flow 15:
  `MODULE_START` + `START — RECOVERED` + `DOCTOR_HEALTH_CHECK` + `core-runtime` all
  asserted); UI-7 (row rests tile-aligned, all four labels whole — see UI section);
  UI-5 (flow 09 reached the detail screen and asserted `Host` + `1.0 MiB`; shot 09 shows
  `0 B / 1.0 MiB (0%)`).
- **Not a cascade:** 07 (flow swipe distance) and 08 (app Remove dialog) are independent
  causes. F09 is the shared download failure underneath, but it causes neither flow
  failure — 03/09 pass despite F09, and 08 fails at Remove, not at the download.
- **What passed and what it proves:** stage 1 + 01/02 launch + browse; 03 direct-download
  hand-off with the editor staying closed; 04 tab survival; 05 search; 06 tabs + omnibox
  clear; 09 download detail screen (Host, size row, Back); 10 sniffer (Grabber flow);
  11 Scheduler; 12 Queues; 13 Storage; 14 Settings; 15 Help/Diagnostics + Debug-logs
  export. The download hand-off works and the editor stays closed; the transfer still
  does not (see F09 below).

## F13 — detail-screen Remove opens no confirmation dialog (new, app P0; flow 08)

- **Failure line:** `Assertion is false: "Remove download?" is visible` (1m 44s),
  step 50 (commands.json index 49, depth 1 inside the remove `runFlow` at index 46).
- **What the app showed:** failure hierarchy (`step-050-assertCondition-Remove_download.json`)
  and screenshots (`step-047-runFlow.png`, `step-050-…png`, `screenshot-after-08-….png` —
  all three identical): the Download detail screen, `1MB.zip`, `FAILED`,
  `WORKER_FAILED`, `0 B / 1.0 MiB (0%)`, `Retry` + `Remove` buttons — and NO dialog.
- **Timeline (flow 08, commands.json):**
  - Index 44: tap `1MB.zip` → detail screen opens.
  - Index 46: remove `runFlow` runs (condition `Remove` visible = true).
  - Index 47: tap `Remove` ([131,360][173,376]) — COMPLETED, 1.7 s.
  - Index 48: `waitForAnimationToEnd`.
  - Index 49: assert `"Remove download?"` visible — FAILED after 17.2 s of waiting.
  - The download was NOT removed either: the FAILED row is still on the detail screen
    at the failure step.
- **Logcat gap (evidence gap, stated plainly):** the app (pid 10883) logged NOTHING
  between 01:41:56.606 (`Failed: pdf.pdf (WORKER_FAILED)`) and its kill at 01:43:02
  (flow 09's `clearState`) — so there is no app-side corroboration of the Remove tap
  at all, in either direction. The tap cannot be proven to have reached the button
  from these artifacts, and no tap-handler log exists to check.
- **Static wiring (checked, complete — no visible break):**
  `DownloadDetailScreen.kt:248` `OutlinedButton(onClick = onRemove)` (shown for FAILED
  rows: `status != COMPLETED && status != CANCELLED`) → `MainActivity.kt:1260-1264`
  `onRemove = { neoState.requestRemove(detailId) }` → `NeoState.kt:1008-1014`
  `requestRemove` sets `pendingRemoveId = id` when `askBeforeRemove` is true (default
  `true`, `NeoState.kt:892`) → `NeoDmApp.kt:447` renders the `AlertDialog` titled
  `"Remove download?"` when `pendingRemoveId != null`; `onRemoveConfirmed` is set in
  `MainActivity.kt:777` (`downloadCommands.remove(id)` + `navigateUp`). Note the
  `askBeforeRemove == false` branch does NOT fit either: it would remove directly with
  no dialog — but no removal happened and no navigation happened.
- **Root cause (UNPROVEN — Lane A to pin):** either the tap never reached `onRemove`,
  or `requestRemove` ran but the dialog never composed, or `askBeforeRemove` was false
  in this session AND the confirm hook did not run. Lane A must add logging on
  `requestRemove` entry / `pendingRemoveId` set / dialog composition (or reproduce
  locally) and say which it is — the static read cannot distinguish them.
- **Coverage note:** flow 08's pause/resume block was SKIPPED in run 6 (`runFlow` index 43,
  condition `Pause` visible = false) because both downloads had already FAILED by the
  time the flow reached the Downloads list. Pause/resume were therefore NOT exercised
  in run 6; whether Remove works for non-FAILED rows is also unproven.
- **Fix (app):** Lane A.

## F09 — transfer still fails, zero bytes; probe fixed, 403 reframed (app P0; still open)

- **F09(a) FIXED (proven):** the probe no longer runs on Main.
  `grep -c NetworkOnMainThreadException logcat.txt` = **0**. Probe lines carry worker
  tids (8379 / 10905 / 11406), never the Main tid (8358 / 10883 / 11385).

- **Evidence table (all from `logcat.txt`):**

  | File (flow) | Probe | Then | Result | Bytes |
  |---|---|---|---|---|
  | 1MB.zip, thinkbroadband (03) | `01:35:47.988` `status=403 reason=FORBIDDEN ua=present` | `Started` → refresh tab (`New tab` + `loadUrl: …1MB.zip`) → `Running → Waiting` → 2nd hand-off → `Refresh capture fed the engine` → `Started` | `01:35:48.873` `Failed: 1MB.zip (WORKER_FAILED)`, ~80 ms after the 2nd `Started` | 0 |
  | 1MB.zip, thinkbroadband (08) | `01:41:28.135` `status=403 reason=FORBIDDEN ua=present` | Same sequence as 03 | `01:41:29.030` `Failed: 1MB.zip (WORKER_FAILED)` | 0 |
  | pdf.pdf, pdf995 (08) | `01:41:56.554` `status=206 reason=ok ua=present` | **No `Started:` line at all** | `01:41:56.606` `Failed: pdf.pdf (WORKER_FAILED)`, 52 ms after the probe | 0 |
  | 1MB.zip, thinkbroadband (09) | `01:43:27.231` `status=403 reason=FORBIDDEN ua=present` | Same sequence as 03 | `01:43:28.193` `Failed: 1MB.zip (WORKER_FAILED)` | 0 |

  - 4 `NeoDM/download: Added:` lines in the whole run (1MB.zip ×3, pdf.pdf ×1);
    4 `Failed: … (WORKER_FAILED)`; **zero bytes transferred** — no NeoDM download-progress
    lines anywhere, and shots 03/08/09 all show `0 B / 1.0 MiB (0%)`.
  - **No `NeoDM/transfer` lines exist in `logcat.txt` at all**, and no `logErrorResponse`
    / error-body / response-header output appears either. The CI-fix-31 transfer
    diagnostics (`logErrorResponse`, redacted header allowlist, ≤300-char body prefix)
    write to HealLog (Room), not logcat — so run 6's logcat does NOT identify the 403
    source. The identifier lives in the HealLog DB, which no flow exports in these
    artifacts.
- **Reframe (the run-6 finding):** the pdf995 row breaks the "403 causes the failure"
  theory. The probe SUCCEEDS (206) and the download still fails `WORKER_FAILED` 52 ms
  later without ever starting. So the primary F09 question is now **what fails inside
  the worker before/without any transfer** — the 403 is a second, separate issue (or
  the same worker path mishandling the probe result). Lane A's hypotheses, updated:
  1. **NEW leading question:** which step throws between probe-ok and transfer-start
     (pdf.pdf never logs `Started:` — the worker fails in setup/enqueue, not in the
     HTTP exchange). What `WORKER_FAILED` maps to in the engine/worker code is Lane A's
     to pin from source + worker logging.
  2. The thinkbroadband 403 (hypothesis 3 from run 5, emulator-egress bot-guard) is
     still open and still unproven — curl from this VM gets 200/206, the emulator gets
     403 on every attempt. It now matters only for thinkbroadband; pdf995 proves a
     transfer can fail without any 403.
  3. If the worker failure turns out to be caused by the probe result being consumed
     wrongly (e.g. the 403 path and the 206 path both feeding a broken fall-through),
     one fix may close both rows — but that is a hypothesis to test, not a conclusion.
- **Fix (app):** Lane A — (a) find and fix the immediate `WORKER_FAILED` (the 52–80 ms
  failure, before any bytes); (b) the 403, once its source is known — and surface the
  CI-fix-31 transfer diagnostics where the next run can actually read them (logcat or
  the exported diagnostics), or the next run will identify nothing again.

## Flow 07 — bookmarks-history — S-13 (new, flow P2)

- **Failure line:** `Assertion is false: "^Add$" is visible` (1m 9s), step 42
  (commands.json index 41).
- **What the app showed:** failure hierarchy (`step-042-assertCondition-^Add$.json`) and
  screenshot (`step-042-….png`, identical to `screenshot-after-07-….png`): the NTP
  shortcut row after ONE swipe LEFT shows `F-Droid`, `SourceForge`, `Mozilla`, `Ubuntu`
  — all four labels whole, tile-aligned — and NO `Add` tile.
- **Root cause:** the row now rests one tile earlier than in run 5. At rest the row shows
  tiles 1–4 (Wikipedia, Archive, GitHub, F-Droid); `Add` is the **8th** tile (7 built-in
  shortcuts + Add — `NeoState.kt:561`), so one swipe must reveal tiles 5–8 for `Add` to
  be visible. In run 6 the single swipe rests tile-aligned at tiles 4–7. The flow YAML's
  premise is stale: its comment (line 152) claims "`Add` is the 5th shortcut tile", which
  was never true for the 7-shortcut row — it only passed before because the old
  free-scrolling row overshot.
- **Correction to the run-5 buglist (verified):** run 5's `commands.json` had **ONE**
  swipe (index 39), not two as the run-5 buglist states. Run 5 passed because that one
  swipe left the row resting mid-tile at items 5–8 (`SourceForge` clipped first,
  `Add` visible); run 6's UI-7 fix (LazyRow + snap fling + settle-snap) changed the
  rest position to tile-aligned at F-Droid (items 4–7), so the same gesture no longer
  reaches `Add`. This is a regression in swipe travel caused by the UI-7 fix's intended
  behaviour — the snap itself is working as designed and must NOT be reverted.
- **Fix (flow):** Lane B — add a second swipe (e.g. swipe LEFT anchored on the rightmost
  visible tile again, then assert `^Add$`), and correct the YAML comment: `Add` is the
  8th tile, four tiles fill the row, one swipe moves ~3 tiles.

## UI defects

- **UI-7 CLOSED (verified):** `screenshot-after-07-….png` + `step-042-….png` — after one
  swipe the row rests tile-aligned at F-Droid/SourceForge/Mozilla/Ubuntu with every label
  whole. The run-5 clip (`ourceFor…` cut at the card's left edge) is gone. The LazyRow +
  settle-snap fix works as designed.
- **UI-5 CLOSED (verified):** flow 09 reached the Download detail screen and asserted
  `Host`, `download.thinkbroadband.com`, `.*1\.0 MiB.*`, `^Back$`; shot 09 shows the
  `0 B / 1.0 MiB (0%)` row rendering.
- **UI-4 stays CLOSED:** shot 13 still shows the muted `No downloaded files yet.` line
  under `Biggest files`.
- **UI-6 NOT VERIFIED in run 6 (not re-reported as a defect):** no run-6 screenshot or
  hierarchy shows the Diagnostics heal-entry cards — flow 15's only screenshot is the
  Debug logs screen. The flow asserts prove the entries render as text (`MODULE_START`
  visible), but the no-collision fix cannot be confirmed visually from these artifacts.
  It stays open-as-unverified; the `SelfHealActivityScreenTest` assertion from CI-fix-31
  is the only coverage.
- **UI-8 (new, P2, app UI): NTP `SourceForge` label ellipsizes.** Shot 07 + step-042:
  the label renders as `SourceFor…` — a proper in-tile ellipsis, not a card-edge clip —
  but it is the only shortcut label that never shows in full (Wikipedia, Archive,
  GitHub, F-Droid, Mozilla, Ubuntu all fit). Fix owner: app UI code (shorten the label
  or widen the tile / shrink the label font so the full name fits).
- **UI-9 (new, P2, app UI): website sticky bottom bars render under the bottom nav.**
  Shot 06 (Wikipedia): the page's `Donate now` / `I already donated` bar is cut
  mid-glyph where the app's Browser/Downloads/Settings navigation begins — the WebView
  viewport extends behind the bottom nav, so a page-fixed bottom element is half-hidden.
  Page-dependent (only pages with sticky bottom bars); the page itself remains usable.
  Fix owner: app UI code (inset the WebView above the bottom navigation).

**Checked and clear (not defects):**

- All 16 `screenshot-after-*.png` + `launch.png` + the 3 Maestro step shots reviewed
  (19 images, all 320×640 — fine detail below ~2 px cannot be ruled out from these).
- `launch.png` onboarding step 1; shots 02/04 example.com; 05 Google results (the `B…`
  tab at the right edge is a scrollable tab row); 08/09 detail screen (layout clean:
  `FAILED` / `WORKER_FAILED` / `0 B / 1.0 MiB (0%)` / `Host` / `Retry` + `Remove`);
  10 Grabber (the tall empty outline at the right is the empty-list area; `No media
  found on this page yet.` is the flow's end state and the flow passed); 11 Scheduler
  (day chips Mon–Thu with more off-screen is a scrollable row; `Data cap` toggle at the
  fold); 12 Queues (`Rename` fully visible); 13 Storage; 14/15 Debug logs (module chip
  `d…` at the right edge is a scrollable chip row; log lines wrap cleanly). NTP second
  card row half-visible at the fold (shots 01/07) is a normal scroll fold.
- The `Debug: Download Health Self heal` strip on browser screens is intentional dev UI
  in this build, not reported (same as run 5).

## CI section

- **CI twin 47242905273 FAILED at "Unit tests"** — exactly 1 failing test:
  `FilterEngineTest` (name per task brief; the coordinator confirms the exact test).
  Lane A owns the fix.
- **Lane A follow-up (2026-12-04 ~07:24 PKT, verified by them):** `FilterEngineTest`
  15/15 locally with the sandbox Gradle workaround
  (`JAVA_TOOL_OPTIONS` / `GRADLE_OPTS="-Djava.net.preferIPv4Stack=true
  -Djavax.net.ssl.trustStore=$HOME/toolchain-scratch/sandbox/truststore/cacerts"`,
  `--no-daemon`, per `sandbox/STATUS.md` — Java→127.0.0.1 loopback is intercepted in a
  lane shell without it), `:feature-browser` 347/0. Lane A is done; the CI failure
  looks environmental or already fixed. Do not re-run CI on speculation — the next CI
  run should be the CI-fix-32 push, once.
- **Gradle note for future lanes:** a lane shell needs the sandbox workaround above
  before any Gradle invocation; without it every invocation fails with
  `Could not connect to the Gradle daemon` even though the daemon starts.

## Fix batch (CI-fix-32) — pending

- Filled in when Lanes A/B report: per-bug fix (file + change + source consulted),
  local verification counts, ready-for-push confirmation.
- **Lane A (app):** F09 — the immediate `WORKER_FAILED` (52–80 ms, before any bytes),
  with worker logging that lands in logcat; then the thinkbroadband 403 source. F13 —
  detail-screen Remove dialog (add logging on `requestRemove` / `pendingRemoveId` /
  dialog composition; say which link in the chain fails). App UI: UI-8 (SourceForge
  label), UI-9 (WebView inset above bottom nav).
- **Lane B (flow):** S-13 — second swipe in `.maestro/07-bookmarks-history.yaml` +
  correct the stale "5th tile" comment.
- **Not in this batch:** UI-6 visual verification needs a screenshot of the Diagnostics
  heal-entry cards (flow 15 takes none) — add one if the flow is touched, or verify
  from the unit test only and say so.

## Unproven list (state plainly, do not guess)

- F09's exact worker-failure mechanism (what throws 52–80 ms after start, before any
  bytes; why pdf.pdf never logs `Started:`).
- The thinkbroadband 403 source — run 6's transfer diagnostics never reached logcat.
- F13's mechanism (tap vs `requestRemove` vs dialog composition) — plus the logcat gap
  (app silent 01:41:56–01:43:02 in flow 08) means the tap has no app-side evidence.
- UI-6 visually (no screenshot of the heal-entry cards in run 6).
- Pause/resume and Remove on non-FAILED rows (never exercised — both downloads failed
  first in run 6).
- Whether the CI twin's `FilterEngineTest` failure reproduces on CI after the fix batch
  (Lane A: 15/15 locally).

## CI-fix-32 — Lane C (flow) fix section

- **Scope:** `.maestro/07-bookmarks-history.yaml` + `.maestro/08-downloads-manage.yaml`
  only. No app code changed, no push, no CI run (parent runs the one push with
  Lanes A + B).

### S-13 (flow 07) — FIXED in the flow (two swipes, not one)

- **Root cause (verified, not assumed):** three facts.
  1. The row holds **8 tiles, not 5**: seven built-ins (`ShortcutUrls`,
     `NeoState.kt:561` — Wikipedia, Archive, GitHub, F-Droid, SourceForge, Mozilla,
     Ubuntu) plus the "Add" tile. Each tile is `maxWidth/4` (70px on the 320px
     emulator), so "Add" sits **4 tiles (280px)** from rest. The flow header's old
     "Add is the 5th tile" claim was stale — it predates the 7-entry shortcut list.
     Corroboration: the run-6 logcat shows a `GitHub` label node in the tile row
     (`01:40:25.954`, bounds y 474–490, the tile-label row), and the failure
     hierarchy shows F-Droid first-visible at [34,474][76,490] — i.e. tile index 3,
     offset 210.
  2. A from-element LEFT swipe travels only from the anchor's centre to **10% of
     screen width** (Maestro source, read 2026-12-04: `Orchestra.swipeCommand` →
     `Maestro.swipe(direction, startPoint)` → `AndroidDriver.swipe(elementPoint,
     LEFT)` → `input swipe <x> <y> 32 <y> 400`). From F-Droid — the 4th tile at
     rest, centre (265,482) — that is **233px**, short of the 280px needed. The
     run-6 log confirms the geometry: `Swiping LEFT from point: Point(x=265, y=482)`.
     (The same start point in run 5 is consistent: F-Droid is the 4th tile at rest,
     not the 1st — the earlier "swipe started on Ubuntu" reading was wrong.)
  3. The CI-fix-31 snap-to-start fling then settles the row at the **nearest tile
     start (210)**, keeping the shortfall instead of recovering it. Failure
     hierarchy (`step-042-assertCondition-^Add$.json`) + screenshot: F-Droid,
     SourceForge, Mozilla, Ubuntu visible, all whole; "Add" not composed (LazyRow
     never composes it off-screen). In run 5 the same gesture reached ~280 (no snap
     fling then) and passed — the behaviour change is the CI-fix-31 snap, not the
     gesture.
- **Fix (`.maestro/07-bookmarks-history.yaml`):** a **second swipe**, anchored on
  `^Ubuntu$` — the rightmost tile once the row rests at 210 (centre (265,482)):
  it travels another 233px, past the 280 max, so the row clamps at 280 and "Add"
  is fully into view. Safe in both landing cases: if the first swipe ever lands
  at 280 directly, Ubuntu sits at x=195 and the second swipe is a no-op (row
  already at max). `scrollUntilVisible` stays unusable (centre-miss, S-8) and the
  row's `testTag` stays unusable as a swipe anchor. Header + inline comments
  corrected (stale "5th tile" claim removed).
- **Class:** flow defect. **App side:** none — the row, the snap and the "Add" tile
  all behave as designed; the flow asked for 280px with a 233px gesture.

### F13 (flow 08) — tap PROVEN correct; app-side, no flow workaround

- **Verification (this lane, from the failure hierarchy
  `step-050-assertCondition-Remove_download.json`):** the Remove tap landed
  exactly on the button. Tap point **(152,368)** sits inside the enabled clickable
  button node (`android.view.View`, bounds **[107,344][197,392]**, `clickable=true`,
  `enabled=true`) and inside its `android.widget.Button` child
  (**[107,348][197,388]**), dead-centre of the "Remove" text node
  ([131,360][173,376]). No other clickable node contains (152,368) — nothing
  overlays or intercepts the tap. The tap was aimed via a settled hierarchy
  (`maestro.log` 01:42:26.773) on the fully rendered detail screen (row tap
  completed 01:42:25.253, `waitForAnimationToEnd` completed 01:42:25.369).
- **What the tap did:** nothing observable. Maestro's post-tap hierarchy check
  logged NO "Something has changed in the UI" line (contrast the `1MB.zip` row tap
  immediately before, which did), `waitForAnimationToEnd` after the tap completed
  in ~126 ms (screen already static), and the `"Remove download?"` assert then
  polled **17.2 s** with no dialog appearing; the FAILED row was not removed either.
  Logcat adds nothing — the app logged nothing around the tap (only a Maestro
  `UiDevice` line at 01:42:25.376).
- **Conclusion:** the tap leg of F13 is now **proven correct** — this closes the
  "tap vs requestRemove vs dialog composition" fork on the tap side (the buglist's
  F13 section above says the tap "cannot be proven to have reached the button from
  these artifacts"; the failure hierarchy proves it did). What remains is
  `requestRemove` vs dialog composition — app lane to pin with logging, per the
  F13 section. **No flow workaround was applied:** the remove-path commands are
  unchanged and the dialog assert stays as the correct test for F13 — it must keep
  failing until the app lane fixes it.
- **Flow-08 change (comments only):** corrected two stale header claims — (a)
  "Remove" is shown for every status **except completed/cancelled, including
  FAILED** (Retry + Remove since the run-3 F09d fix; the old "not
  completed/failed/cancelled" wording contradicted
  `DownloadDetailScreen.kt:243-250`), so path A covers active OR failed rows
  (run 6 ran it on a FAILED row); (b) added the F13 tap-verification note above so
  no later lane "fixes" the flow around an app bug.
- **Not in this batch:** pause/resume still unproven (block skipped in run 6, both
  downloads already FAILED) — unchanged by this fix; it exercises itself once F09
  is fixed and a row stays running.

### Verification (Lane C)

- All 15 flow YAMLs + `.maestro/config.yaml` parse clean (Python `yaml.safe_load_all`,
  multi-doc aware: each flow = 2 docs, config = 1 doc; command counts 8–54 per flow,
  no YAML errors).
- Both fixed flows re-read end-to-end after editing: no stale comments asserting the
  old behaviour remain in 07 (the "5th tile" paragraph and the S-8 swipe block were
  replaced, not left beside the new text); 08's commands are byte-identical to the
  run-6 version, only header comments changed.
- **Ready for ONE push (with Lanes A + B):** yes. Flow 07's fix is deterministic by
  construction (second swipe travels past the 280 max from either first-swipe landing,
  210 or 280); flow 08's dialog assert is the correct F13 test and is expected to
  FAIL until the app lane lands F13 — that failure is the signal, not a blocker for
  the push, but the push must not be called green on flow 08 until F13 is fixed.
- **Not verified here (no live run in this lane's scope):** the two-swipe sequence
  against a real emulator — CI run 7 (the CI-fix-32 push) is the first live check.

## CI-fix-32 — Lane B (Dev team / app) fix section

### F09 — root cause PROVEN: `StatFs` on the never-created `parts/` dir (P0, worker killer)

- **Evidence (run-6 `logcat.txt`, re-verified by grep):** `NeoDM/transfer` count = **0** in the
  whole logcat; all 6 `Started:` lines are 1MB.zip; no `Started:` for pdf.pdf. Probe lines:
  thinkbroadband `status=403 reason=FORBIDDEN ua=present` at 01:35:47.988, 01:41:28.135,
  01:43:27.231; pdf995 `status=206 reason=ok ua=present` at 01:41:56.554. Failures
  `WORKER_FAILED`: 1MB.zip at 01:35:48.873, 01:41:29.030, 01:43:28.193; pdf.pdf at
  01:41:56.606 — 52 ms after its 206 probe, with no `Started:` line. The pdf.pdf window
  contains only 3 NeoDM lines for the app pid — no stack trace, no SQLite error.
- **Mechanism (traced in `EngineImpl.runWorker`):** the space preflight
  (`spacePreflight.check(partDir, totalBytes)`) runs BEFORE the QUEUED→PROBING→RUNNING
  transitions. `AndroidSpacePreflight.check` calls `android.os.StatFs(partDir.path)`.
  Android docs: `StatFs(String)` throws `IllegalArgumentException` "if the file system
  access fails" — a missing directory fails statvfs (ENOENT). The exception escapes to
  `runWorker`'s `catch (e: Exception)` → `failRow(row, "WORKER_FAILED")`, recorded only
  via `healLog.log(...)` (Room only, never logcat) — which is why the transfer diagnostic
  (`NeoDM/transfer`) and `logErrorResponse` never fired: the throw precedes the connect.
- **`partDir` is never created in production:** `File(context.filesDir, "parts")` in
  `EngineModule.provideDownloadEngine` with no `mkdirs()`; the only mkdirs is
  `SegmentWriter.open()`, which runs AFTER the preflight. Tests use `FakeSpacePreflight`
  (no StatFs) and the kit mkdirs its temp partDir — so unit tests can never catch this.
- **Why both hosts fail with one cause:** pdf.pdf probe 206 → totalBytes 424 KB
  (< 2 MB `MIN_SPLIT_BYTES`, STREAM path) → worker hits `check` → StatFs throw before
  any transition. 1MB.zip: probe 403 → refresh flow carries `contentLength=1048576`
  (server sends `Content-Length: 1048576`, curl-verified) → `restartDownload` adopts
  totalBytes=1048576 → `resumeAfterRefresh` → worker hits `check` → same throw 79 ms
  after `Started:`.
- **Why run 6 differs from run 5:** run 5's probe threw `NetworkOnMainThreadException` →
  NETWORK_ERROR fall-through stream mode (totalBytes null) → transfer attempt ran →
  `writer.open()` mkdirs created `parts/` → transfer executed and logged 403. Run 6's
  probe returned a real 403 → refresh path with no transfer before refresh → `parts/`
  never created. This also closes the buglist's "Unproven" item on F09's worker-failure
  mechanism.
- **Fix (3 parts, no behaviour change beyond the fix):**
  1. `core-engine/.../engine/di/EngineModule.kt` (`provideDownloadEngine`): `partDir.mkdirs()`
     at construction — the dir belongs to the engine.
  2. `core-engine/.../engine/SpacePreflight.kt` (`AndroidSpacePreflight`): `check` /
     `availableBytes` now mkdirs before StatFs via `availableBytesOrNull()` and catch
     `IllegalArgumentException` → `check` returns `PreflightResult.UnknownLength`
     (fail-open; the writer surfaces real I/O errors as `PART_OPEN_FAILED`),
     `availableBytes` returns `Long.MAX_VALUE`.
  3. `core-engine/.../engine/EngineImpl.kt` (`runWorker` catch): the `WORKER_FAILED` cause is
     now also mirrored to logcat via `healLog.logDiagnostic("NeoDM/worker", ...)` (redacted,
     truncated) — the HealLog-only recording is what made run 6's worker death invisible.
     This closes the buglist's "surface the transfer diagnostics where the next run can
     read them" item for worker failures.
- **Source consulted:** Android `StatFs` reference (developer.android.com — throws
  `IllegalArgumentException` on filesystem-access failure); `EngineImpl.kt` runWorker /
  preflight / catch traced line by line; `FEATURE_MAP.md` §9/§11 (1DM has no pre-transfer
  probe gate — the preflight is ours, the bug is ours).

### F09 — the 403 (separate issue; mitigated, exact mechanism still to be identified in run 7)

- **curl from this VM (2026-12-04):** plain → 200; pdf995 → 200; ranged GET + curl UA → 206;
  WebView UA → 200; ranged + WebView UA → 206; ranged + WebView UA + `Accept-Encoding:
  identity` → 206; HTTP/1.1 probe-like set → 206; no-`Accept` (OkHttp-like) + WebView UA +
  Range + identity → 206; desktop UA → 206; old Chrome 120 WebView UA → 206; pdf995
  ranged → 206. **Empty UA → 403; no UA header at all → 403.** From this VM,
  thinkbroadband 403s ONLY UA-less requests.
- **IP block ruled out (decisive):** the WebView's own request in the emulator SUCCEEDED
  (logcat 01:35:48.583: `Final MIME type for display: application/zip`, `Downloading:
  1MB.zip`) — same emulator IP, same UA family. The difference is in the engine request
  vs the WebView request. Remaining candidates: missing `Accept` (OkHttp sends none;
  WebView sends a full Accept), `Accept-Encoding: identity`, `Range: bytes=0-0`
  (run 5's transfer without Range also 403'd, so Range alone is not it), Referer/Cookie.
- **1DM research consulted:** `~/workspace/research_notes/1dm/FEATURE_MAP.md` §9/§11 —
  1DM's `DownloadInfo` builder (`setUri`, `setReferer`, `setContentType`, `setType`,
  `setUserAgent`, `setLength`, `setRefererOriginal`); hand-off reuses the page's
  headers/cookies (§2 step 17). The aspsine download-thread request construction is NOT
  in the decompiled set (only models under `decompiled/classes-dex/sources/
  com/aspsine/multithreaddownload/`).
- **Fix (2 parts, browser-like headers; no test-target change):**
  1. `core-engine/.../engine/HeaderProfiles.kt` (`headersFor`): adds `Accept: */*` when
     neither the page's stored headers nor the row/rule carry one — same precedence as the
     CI-fix-30 UA fallback; an explicit Accept is never overwritten. (Header chain
     re-verified: page `additionalHeadersJson` first, then row Referer/UA, rule UA,
     fallback browser UA from `WebSettings.getDefaultUserAgent`.)
  2. `core-network/.../network/OkHttpProbeClient.kt` (`headFallback`): the HEAD fallback
     used to build a BARE request (no UA/Referer/Accept — a UA-less HEAD to thinkbroadband
     gets 403); it now takes the caller's headers (already stripped of
     `Authorization`/`Cookie` on cross-host hops). Both call sites (transport-failure and
     405) pass `currentHeaders`.
- **Still unproven (stated plainly):** the 403's exact trigger cannot be proven from this
  VM — after the StatFs fix, run 7's transfer will execute and `logErrorResponse` will
  capture the 403 body/headers. **No test target was swapped** (owner-visible decision if
  a host ever blocks emulator IPs; current evidence points AWAY from an IP block).

### F13 — detail-screen Remove dialog can never appear (P0, root cause PROVEN, fixed)

- **Root cause:** the dialog (`NeoDmApp.kt`, `state.pendingRemoveId?.let { AlertDialog
  "Remove download?" }`) is composed ONLY inside `composable(NeoDMDestination.Downloads
  .route)` — `NeoDmApp` is hosted only in the Downloads route (`MainActivity.kt:1164–
  1170`). The Detail screen is a SEPARATE destination in the same NavHost
  (`MainActivity.kt:1232`). When Detail is showing, the Downloads composable (and the
  whole `NeoDmApp` subtree incl. the dialog) is disposed. The ONLY caller of
  `requestRemove` is the Detail screen's `onRemove` (`MainActivity.kt:1264`) — so tap
  Remove on Detail → `pendingRemoveId = id` on the shared NeoState → nothing renders
  it → no dialog, no removal. Matches run 6 exactly (Lane C: tap landed on the enabled
  button, no overlay, assert failed after 17.2 s, row not removed). The
  `NeoDmApp.kt:365–368` comment claims both confirmations "live here, above every
  screen" — intent contradicts hosting; hoisting is the intended design. (Ruled out a
  split-instance bug: the same NeoState instance is passed; `askBeforeRemove` defaults
  true; `onRemoveConfirmed` is set in `MainActivity.kt:777`.)
- **Fix (hoist, dialog itself unchanged — same copy, same buttons):**
  1. `app/.../ui/NeoDmApp.kt`: the dialog block is extracted verbatim into top-level
     `@Composable fun RemoveDownloadDialog(state: NeoState)` (same file) and removed from
     `NeoDmApp`, with a comment pointing at the hoist.
  2. `app/.../MainActivity.kt`: `RemoveDownloadDialog(neoState)` is composed at the
     Activity root, as a sibling of the NavHost's Column inside the root `Box(fillMaxSize)`
     — composed regardless of destination (Downloads list, Detail, or elsewhere).
  3. **Logging so run 7 proves the chain:** `NeoState.requestRemove` /
     `confirmRemove` / `cancelRemove` log `NeoDM/ui` lines (`Remove requested id=…
     askBeforeRemove=…`, `Remove confirmed id=…`, `Remove cancelled id=…`); the dialog
     logs `Remove dialog shown id=…` via `LaunchedEffect(pendingRemoveId)` on composition.
     This closes the buglist's F13 "say which link in the chain fails" item and the
     logcat-gap item (app silent 01:41:56–01:43:02 in flow 08).

### Flow 07 app-side verdict: flow-side, NOT app-side (no app change)

- Run-6 failure hierarchy: F-Droid, SourceForge, Mozilla, Ubuntu visible; `"Add"` not
  composed — a swipe-gesture shortfall. Lane C already fixed the flow side (S-13
  two-swipe; row holds 8 tiles: 7 built-ins + `"Add"`; max scroll 280). App side: the
  `"Add"` tile exists and becomes visible with sufficient scrolling; LazyRow
  snap-to-start (CI-fix-31 UI-7) settles at tile starts. No app bug for the assert
  itself. Flow files untouched (Lane C owns them).

### Flow 08 app-side verdict: F13 (above) is the app-side cause

- Path A (detail Remove → dialog) fails due to the hoisting bug — fixed above. Path B
  (overflow "Remove finished") is unaffected.

### UI-8 (P2) — NTP `SourceForge` label ellipsized to `SourceFor…` — FIXED

- **Confirmed visually** (screenshot-after-07): tile width = `maxWidth/4` (~70 dp at 320 dp
  emulator width); label `12.sp Medium maxLines=1 Ellipsis`; "SourceForge" (11 chars,
  ~77 dp) > 70 dp. Fits on wider phones; fails on narrow 320 dp.
- **Fix:** `app/.../ui/screens/BrowserScreen.kt` (`ShortcutRow`): names over 9 chars step
  the label down to `10.5.sp` (11 chars ≈ 67 dp < 70 dp); ellipsis stays as the fallback
  for arbitrarily long custom names. 4-tiles-per-row design kept (spec 021 C-03);
  the 12sp size is unchanged for short names. Researched standard: Material 3 tile
  labels stay legible — never below ~10sp.

### UI-9 (P2) — sticky bottom bars half-hidden behind the bottom nav — NO layout change; diagnostic added

- **What the screenshot shows:** Wikipedia's mini donate bar text straddles the bottom
  nav's top edge (~y=568/640) and is cut mid-glyph; its minimize button (dark, top-right)
  renders fully visible above the bar.
- **Why no layout change:** the page's own CSS is `.overlay-banner-mini{position:fixed;
  bottom:-500px; transition:all .3s ease}` / `.visible{bottom:-20px}` (fetched from
  www.wikipedia.org, 2026-12-04) — the banner slides up 0.3 s after appearing, and in its
  SETTLED state the text sits fully above the nav (the designed peek is height−20 px ≥
  57 px; the text occupies the top ~47 px of the banner). The cut text is therefore the
  banner caught mid-slide, not a settled layout defect. The shell provably ends the
  WebView at the nav's top edge (`NeoDmApp` in-flow `Column > Box(weight 1f) +
  BottomBar`; `AndroidView` measured with exact specs; no re-parenting, no `onMeasure`
  override in `WebViewEx`, no `LayoutParams` manipulation in `FulgurisBrowserHost` or
  fulguris-core; `SaveableStateProvider` is in-place). A speculative 72 dp bottom inset
  would risk a visible gap strip on every page if the layout is already correct, so no
  inset was shipped. Stated plainly: the viewport mechanism is UNPROVEN from static
  artifacts — the two candidate readings (mid-slide capture vs viewport-under-nav)
  cannot be distinguished from one frame.
- **Fix (diagnostic):** `app/.../neo/FulgurisBrowserHost.kt` (`onPageFinished`): logs
  `NeoDM/browser: Viewport viewHeightPx=<measured> inner=<window.innerHeight>/
  <window.innerWidth> url=<sanitized>` once per page finish (one JS eval per navigation).
  Run 7 settles it: a `viewHeightPx` well past the nav top proves the viewport really
  extends under the nav (then the inset fix lands with a measured amount); a value
  ending at the nav top proves the mid-slide reading. **Run-7 verification criterion:**
  a settled-state screenshot (≥2 s after load) must show the donate text fully visible.

### Tests added (no test weakening, no assertion changes)

- `core-engine/.../HeaderProfilesTest.kt`: `Accept defaults to star-slash-star when
  absent`; `stored page Accept is kept over the default` (2 new).
- `core-network/.../ProbeTest.kt`: `HEAD fallback carries the probe headers` — GET throws
  `IOException` → HEAD runs with the caller's UA/Referer/Accept and returns 200 +
  `Content-Length: 424` → `totalBytes=424`, no failure (1 new).
- **Not added (stated plainly):** no direct `AndroidSpacePreflight` unit test — the
  `StatFs` missing-dir throw is an Android-framework behaviour the JVM stubs do not
  reproduce (no Robolectric/mock in `core-engine` tests; the stub getter throws "Stub!"),
  and the kit uses `FakeSpacePreflight`. The mkdirs + fail-open path is verified by code
  inspection and by E2E run 7 (the actual environment where StatFs throws). No
  `strings.xml` change was needed, so no `fd-test-res.ap_` fixture regeneration.

### Verification (Lane B)

- `:core-network:testDebugUnitTest --tests "*ProbeTest*"` — **25/25, 0 failures**
  (fresh XML: `TEST-com.dreamsofts.neodm.network.ProbeTest.xml`).
- `:core-engine:testDebugUnitTest --tests "*HeaderProfilesTest*" --tests "*CiFix31Test*"` —
  **9/9, 0 failures** (`HeaderProfilesTest` 7/7 incl. the 2 new Accept tests; `CiFix31Test`
  2/2 — the worker/probe diagnostic area the `EngineImpl` catch change touches).
- `:app:assembleDebug` — **BUILD SUCCESSFUL** (3m 23s; compiles `MainActivity`,
  `NeoDmApp`, `NeoState`, `BrowserScreen`, `FulgurisBrowserHost` with all changes).
- Gradle ran with the Lane A sandbox workaround (`JAVA_TOOL_OPTIONS` / `GRADLE_OPTS`
  `-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$HOME/toolchain-scratch/
  sandbox/truststore/cacerts`, `--no-daemon`).
- **Ready for ONE push (with Lanes A + C):** yes. Changed files are confined to this
  lane's scope (engine preflight/headers/worker logging, probe client, app dialog hoist +
  logging, shortcut label, viewport diagnostic) plus the 3 new tests; no flow files
  touched, no push/CI/SSH used. Flow 08's dialog assert is expected to PASS in run 7
  once this lands (F13 fixed); flows 03/08/09 downloads are expected to transfer bytes
  (StatFs fix) — the thinkbroadband 403, if it still appears, will now be identifiable
  from `logErrorResponse` / the `NeoDM/transfer` log.
- **Not verified here (no live run in this lane's scope):** the StatFs fix against a real
  emulator (run 7 is the first live check); the 403's exact trigger (run 7's transfer
  log is the identifier); UI-9's settled state (run 7's ≥2 s screenshot + Viewport log).
