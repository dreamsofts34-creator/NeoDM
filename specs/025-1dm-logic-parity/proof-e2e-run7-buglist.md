# E2E run 7 — bug list (proof)

- **Run:** E2E `47256931919`, push `26f43b72` (CI-fix-32 batch), 2026-12-04 ~08:19–08:35 UTC
  (13:19–13:35 PKT); completed failure 03:35:44 UTC.
- **Artifacts:** `~/workspace/e2e-run7/` (`results.txt`, `logcat.txt`, per-flow `logcat-<flow>.txt`,
  `maestro/*.console.log` + `*.xml`, per-flow `maestro/2026-12-04_03*/<flow>/commands.json`,
  `logs/maestro.log` + `logs/crash-report.txt` + `logs/device-logcat.txt`,
  `screen-hierarchy/*.json` (failure steps only), `screenshots/*.png`,
  `screenshot-after-*.png`, `launch.png`) and `~/workspace/e2e-run7.zip`.
- **CI twin:** run `47256931873` — 1 test failing (name per coordinator; this lane did not
  inspect the CI run).
- **Workflow:** `.github/workflows/emulator-smoke.yml` (Maestro 2.13.0, `timeout-minutes: 60`).

## Summary

| Flow | Result | Root cause (one line) | Class | Severity | Fix owner |
|---|---|---|---|---|---|
| Stage 1 | PASS | — | — | — | — |
| 01 onboarding | PASS | — | — | — | — |
| 02 browse | PASS | — | — | — | — |
| 03 add-download | FAIL | **CRASH (new, app P0):** `readNBytes` `NoSuchMethodError` on API 29, 28 ms after the 403 transfer line — app died mid-download, flow left on the launcher | (a) app (crash) | P0 | App (Lane B) |
| 04 tab-survival | PASS | — | — | — | — |
| 05 search | PASS | — | — | — | — |
| 06 tabs | PASS | — | — | — | — |
| 07 bookmarks-history | FAIL | **S-13b (new, flow):** the CI-fix-32 two-swipe fix's premise is false — the first swipe landed at offset 0, not 210, so `^Ubuntu$` never existed | (b) flow | P2 | Flow (Lane C, this file) |
| 08 downloads-manage | FAIL | **CRASH (same P0):** `readNBytes` crash at 03:28:19, 46 ms after the 403 transfer line — died before reaching the Downloads list | (a) app (crash) | P0 | App (Lane B) |
| 09 download-detail | FAIL | **CRASH (same P0):** `readNBytes` crash at 03:29:33, 24 ms after the 403 transfer line — died before the detail screen | (a) app (crash) | P0 | App (Lane B) |
| 10 sniffer | PASS | — | — | — | — |
| 11 scheduler | PASS | — | — | — | — |
| 12 queues | PASS | — | — | — | — |
| 13 storage | PASS | — | — | — | — |
| 14 settings | PASS | — | — | — | — |
| 15 help-diagnostics | PASS | — | — | — | — |
| F09-403 | STILL OPEN | Probe 403 + transfer 403 on every download; the crash interrupted `logErrorResponse` before it could capture the 403 body/headers — run 8 is the identifier | (a) app | P0 | App |
| UI-8 | NOT VERIFIED | SourceForge never appeared in any run-7 screenshot (the row never scrolled) — the CI-fix-32 label-size fix has no visual proof from this run | (c) UI | P2 | App UI (run 8) |
| UI-9 | CLOSED (not an app defect) | Viewport log proves the WebView ends at the nav top (`viewHeightPx=441`); the settled donate text is still cut, but that is Wikipedia's banner geometry, not the app's viewport | (c) UI | — | — |
| UI-6 | NOT VERIFIED (unchanged) | No run-7 screenshot shows the Diagnostics heal-entry cards (flow 15's only screenshot is Debug logs) | (c) UI | P2 | App UI |

- **Crashes: 3.** `grep -c "FATAL EXCEPTION" logcat.txt` = **3** (one per download flow:
  03:22:33, 03:28:19, 03:29:33) — the zero-crashes streak from runs 1–6 is broken.
  Flow 07's slice has **0** (`logcat-07-bookmarks-history.txt`).
- **11/15 flows pass** (run 6: 13/15) — the regression is the crash, not the flows:
  the three download flows all died the same way, and flow 07 is the only genuine
  flow defect in the run.
- **Fixed since run 6 (proven):** F09's StatFs worker-killer is GONE — the transfer now
  runs (`NeoDM/transfer` lines exist in run 7; run 6 had zero) and the probe + transfer
  both log their 403. F13's dialog hoist is UNPROVEN by this run (flow 08 died before
  the Remove step — see below).
- **Not a cascade:** the crash (03/08/09) and S-13b (07) are independent causes.
  Flow 07 runs before any download flow and has no crash in its window.

## The crash — `readNBytes` `NoSuchMethodError` on API 29 (new, app P0; flows 03/08/09)

- **Failure lines:** flow 03 `Element not found: Text matching regex: ^Downloads$`
  (1m, step 21); flow 08 `Element not found: Text matching regex: ^Browser menu$`
  (59s, step 21); flow 09 `Element not found: Text matching regex: ^Downloads$`
  (58s, step 21).
- **Stack (identical all three times, from each flow's `logs/crash-report.txt`):**
  `java.lang.NoSuchMethodError: No virtual method readNBytes(I)[B in class
  Ljava/io/InputStream;` at `EngineImpl.readErrorBodyPrefix(EngineImpl.kt:5762)` ←
  `logErrorResponse(5785)` ← `downloadAttempt(6623)`. `InputStream.readNBytes(int)`
  needs API 33; the emulator is API 29. The call is CI-fix-32's own new
  error-logging code (the `logErrorResponse` body-prefix reader) — the StatFs fix it
  shipped works, but its diagnostic now kills the process on the first error
  response.
- **Timeline (all from `logcat.txt`):**

  | Flow | Probe 403 | Transfer 403 | Crash | Tap that then failed |
  |---|---|---|---|---|
  | 03 (pid 8192) | 03:22:32.260 `status=403 reason=FORBIDDEN ua=present` | 03:22:33.347 `status=403 ua=present` | 03:22:33.375 (+28 ms) | `^Downloads$` 03:23:01 |
  | 08 (pid 10645) | 03:28:18.621 `status=403 reason=FORBIDDEN ua=present` | 03:28:19.769 `status=403 ua=present` | 03:28:19.815 (+46 ms) | `^Browser menu$` 03:28:48 |
  | 09 (pid 11132) | 03:29:31.783 `status=403 reason=FORBIDDEN ua=present` | 03:29:33.143 `status=403 ua=present` | 03:29:33.167 (+24 ms) | `^Downloads$` 03:30:01 |

- **What the app showed:** all three failing-step hierarchies
  (`step-021-tapOnElement-*.json`) list only `Friday, Dec 4`, `Messages`, `Chrome`
  and the clock — the **Android launcher**. Screenshots `screenshot-after-03/08/09-….png`
  are the launcher home screen, no NeoDM UI at all. The process died mid-download
  (each flow's `Tap on "^Start$"` completed 1.4–2.4 s AFTER its crash timestamp —
  the tap was in flight when the process died; Maestro's post-tap bookkeeping
  finished after the death, then the next navigation tap found no app).
- **What did NOT happen:** no download progressed past the 403 in any flow (zero
  bytes; the crash fires on the error path before any retry/refresh can run).
  Flow 08 never reached its second download (pdf.pdf), the Downloads list, or the
  pause/resume/remove steps; flow 09 never reached the detail screen. F13's
  hoisted dialog is therefore **still unproven** — run 8 must exercise it.
- **Classification:** crash-caused, NOT flow defects. No flow change for 03/08/09:
  every step that ran before the crash behaved correctly (onboarding, omnibox,
  `1MB.zip` assert, `Start` tap, `Start`-gone asserts), and the failing taps are
  correct tests for a live app — they must keep failing this way until the app
  lane fixes the crash.
- **Fix (app):** Lane B — replace the API-33 `readNBytes` call with an API-29-safe
  read (e.g. a bounded manual read loop) in `readErrorBodyPrefix`, and audit the
  CI-fix-32 diagnostic path for other above-29 APIs.

## F09-403 — the thinkbroadband 403 (app P0; still open; run 8 is the identifier)

- **Evidence (all from `logcat.txt`, 3/3 downloads):** probe
  `status=403 reason=FORBIDDEN ua=present` AND transfer `status=403 ua=present`
  for `download.thinkbroadband.com` — the transfer now executes (CI-fix-32 StatFs
  fix verified working) and still gets 403 with a UA present.
- **What run 7 could NOT identify:** the 403's body/headers. `logErrorResponse`
  crashed in `readErrorBodyPrefix` before it could log them (see crash section).
  The exact 403 trigger therefore stays unproven — same candidates as run 6
  (missing `Accept` is now defaulted to `*/*` by CI-fix-32; the HEAD fallback now
  carries caller headers; UA-less 403s ruled out from this VM; IP block ruled out
  — the WebView's own request succeeds).
- **What run 8 will prove:** with the crash fixed, the transfer runs to completion
  (or to the refresh path) and `logErrorResponse` captures the 403 body/headers —
  that log is the identifier. No test target was swapped.
- **Fix (app):** Lane B crash fix first; then the 403 source, once run 8's transfer
  log names it.

## Flow 07 — bookmarks-history — S-13b (new, flow P2)

- **Failure line:** `Element not found: Text matching regex: ^Ubuntu$` (1m 9s),
  step 42 (commands.json index 41, the second swipe).
- **What the app showed:** failure hierarchy
  (`step-042-swipe-^Ubuntu$.json`) and screenshot (`step-042-….png`, identical to
  `screenshot-after-07-….png`): the NTP shortcut row **at rest** — Wikipedia
  [28,474][83,490], Archive, GitHub, F-Droid [244,474][286,490] — and NO Ubuntu,
  NO `Add` tile. The row never moved.
- **Timeline (flow 07, commands.json + maestro.log):**
  - Index 35: tap `^New tab$` — COMPLETED 03:27:14.776.
  - Index 36–38: `waitForAnimationToEnd` + asserts `Search Google or type URL` /
    `Incognito` — COMPLETED by 03:27:15.275.
  - Index 39: swipe LEFT on `^F-Droid$` — `Swiping LEFT from point:
    Point(x=265, y=482)`, COMPLETED 03:27:16.884 (duration 400 in commands.json).
  - Index 40: `waitForAnimationToEnd` — COMPLETED 03:27:17.094.
  - Index 41: swipe LEFT on `^Ubuntu$` — FAILED 03:27:34.343 after the 17 s
    element poll: `^Ubuntu$` was never composed.
- **Crash-adjacency ruled out:** flow 07's window is 03:26:16–03:27:41; the three
  crashes are at 03:22:33 (flow 03), 03:28:19 (flow 08), 03:29:33 (flow 09) — none
  inside it. `grep -c "FATAL EXCEPTION" logcat-07-bookmarks-history.txt` = **0**,
  and the flow has no `crash-report.txt`. The app was alive throughout (the
  failure hierarchy is the NTP, not the launcher).
- **Root cause (verified):** the CI-fix-32 two-swipe fix's premise is false. Its
  first swipe was assumed to land the row at offset 210 (the run-6 landing), with
  Ubuntu then the rightmost visible tile. Run 7's first swipe — the IDENTICAL
  gesture, timing and start point (265,482) as run 6's — landed at offset **0**:
  the row is pixel-identical to rest (F-Droid label [244,474][286,490] in both the
  rest state and the run-7 failure hierarchy; run 6's was [34,474][76,490], i.e.
  offset 210). The single-swipe landing is therefore **non-deterministic across
  runs**, and any fix that assumes a landing is fragile by construction. The
  second swipe's anchor (`^Ubuntu$`) only exists if the first swipe lands at
  210 — when it lands at 0, the element lookup itself fails and the flow dies.
- **Why the drag delivered <35px in run 7 (UNPROVEN — stated plainly):** no
  input-event trace exists in these artifacts (logcat shows only the `input`
  process starting at 03:27:15.380 and `Calling main entry
  com.android.commands.input.Input` at 03:27:15.441 — no motion-event detail).
  Two candidates, both hypotheses: (a) the `input swipe` motion stream was
  coalesced/dropped under emulator load, so the LazyRow saw only a short drag —
  the settle-snap (`BrowserScreen.kt` `LaunchedEffect`, 100 ms still then
  `scrollToItem` to the nearest tile start) then returns any drag under half a
  tile (35px) to 0; (b) the settle-snap itself fought the drag. Neither can be
  distinguished from these artifacts. What IS proven is the outcome
  (0 in run 7 vs 210 in run 6) and its consequence (the two-swipe fix is
  landing-dependent). No app change is indicated: the row, the snap and the
  `Add` tile all behave as designed — the flow asked for 280px with a gesture
  whose landing it could not guarantee.
- **Fix (flow):** Lane C — see the CI-fix-33 Lane C section below (landing-
  independent explicit start/end swipe, repeated 3x; no tile anchor).

## UI defects

- **UI-9 CLOSED (not an app defect — mechanism proven):** shot 06 still shows the
  Wikipedia donate bar's text cut mid-glyph (`Donate now` / `I already donated`
  with only the tops of the letters visible; the minimize chevron fully visible).
  The CI-fix-32 Viewport diagnostic settles the mechanism: `NeoDM/browser:
  Viewport viewHeightPx=441 inner="441/320"` for `https://www.wikipedia.org/`
  (and 444 for example.com), logged at page finish in `logcat-06-tabs.txt`
  (03:25:48.808, and again 03:26:00.451). Screen 320×640; the bottom nav's
  labels sit at y 610–628 (NTP failure hierarchy) with the nav top at ~576; the
  WebView is 441px tall starting below the toolbar (~135) → it ends at ~576,
  exactly the nav top. `view.height == window.innerHeight` (441 == 441): the
  viewport does NOT extend under the nav. Correction to the run-6 reading: the
  bar in shot 06 is settled (page finished 03:25:48, screenshot ~28 s later —
  the 0.3 s slide is long done), so the mid-slide explanation was wrong — but
  the cut is Wikipedia's own banner geometry (`bottom:-20px` peek banner), not
  the app's viewport. No app layout change. **Closed.**
- **UI-8 NOT VERIFIED in run 7 (not re-reported as a defect):** no run-7 screenshot
  or hierarchy shows the `SourceForge` label — the row never scrolled, so tiles
  5–8 never appeared. The CI-fix-32 label-size fix (10.5sp over 9 chars) has no
  visual proof from this run; run 8 must show it (the S-13b fix scrolls the row
  to `Add`, so `SourceForge` will be visible in shot 07 then).
- **UI-6 NOT VERIFIED in run 7 (not re-reported as a defect):** no run-7 screenshot
  or hierarchy shows the Diagnostics heal-entry cards — flow 15's only screenshot
  is the Debug logs screen. The flow asserts prove the entries render as text
  (`MODULE_START` visible), but the no-collision fix cannot be confirmed visually
  from these artifacts. It stays open-as-unverified; the `SelfHealActivityScreenTest`
  assertion from CI-fix-31 is the only coverage.

**Checked and clear (not defects):**

- All 16 `screenshot-after-*.png` + `launch.png` + the 3 Maestro step shots reviewed
  (19 images, all 320×640 — fine detail below ~2 px cannot be ruled out from these).
- `launch.png` onboarding step 1 (clean: Skip / Next, step 1 of 4); shots 01/07 NTP
  (row at rest, labels whole; the Discover card half-visible at the fold is a normal
  scroll fold); 02/04 example.com (clean; `https://examp…` is normal omnibox
  truncation); 05 Google results (the `B…` tab at the right edge is a scrollable tab
  row); 10 Grabber (the tall empty outline at the right is the empty-list area, as
  in run 6; `No media found on this page yet.` is the flow's end state and the flow
  passed); 11 Scheduler (day chips Mon–Thu with more off-screen is a scrollable row;
  `Data cap` toggle at the fold); 12 Queues (`Rename` fully visible; the right-edge
  outline is the list scroll indicator); 13 Storage (muted `No downloaded files yet.`
  under `Biggest files`; `Choose folder…` is the button's literal label, not a
  truncation); 14/15 Debug logs (module chip `d…` at the right edge is a scrollable
  chip row; log lines wrap cleanly); 03/08/09 launcher home screens (the crash
  evidence, not app UI).
- The `Debug: Download Health Self heal` strip on browser screens is intentional dev UI
  in this build, not reported (same as run 5/6).
- The hero omnibox placeholder truncates to `Search Googl…` on the 320px screen —
  normal field ellipsizing, same as run 6, not a defect.

## CI section

- **CI twin 47256931873 — 1 test failing** (name per coordinator; this lane did not
  inspect the CI run — E2E diagnosis only).
- **E2E trigger note (owner, 2026-12-04 08:52 PKT):** E2E no longer auto-runs on every
  push — `workflow_dispatch` only, manually dispatched after the batch is fully
  verified locally. This buglist is written for that ONE push + manual dispatch:
  nothing in it is left for run 8 to "test" except the live behaviours a local run
  cannot reproduce (the crash fix against the real emulator, the 403 source from
  the transfer log, F13's dialog, UI-8's label) — each is named explicitly below
  with its run-8 verification criterion.

## Fix batch (CI-fix-33) — pending

- Filled in when Lanes A/B report: per-bug fix (file + change + source consulted),
  local verification counts, ready-for-push confirmation.
- **Lane A (app):** the F09 403 source, once run 8's transfer log names it.
- **Lane B (app):** the `readNBytes` crash (API-29-safe read in
  `readErrorBodyPrefix` + audit of the CI-fix-32 diagnostic path for other
  above-29 APIs).
- **Lane C (flow):** S-13b — see below. No other flow file changed.
- **Not in this batch:** UI-6 visual verification needs a screenshot of the
  Diagnostics heal-entry cards (flow 15 takes none) — add one if the flow is
  touched, or verify from the unit test only and say so.

## Unproven list (state plainly, do not guess)

- Why run 7's first swipe delivered <35px of drag (gesture coalescing under load
  vs settle-snap racing the drag) — no input-event trace in the artifacts.
- The thinkbroadband 403's exact trigger — run 7's `logErrorResponse` crashed
  before capturing the body/headers; run 8's transfer log is the identifier.
- F13's hoisted dialog (flow 08 died before the Remove step) and pause/resume on
  a running row (both downloads died first in run 7, as in run 6).
- UI-8 visually (SourceForge never appeared in run 7); UI-6 visually (no heal-card
  screenshot in run 7).
- Whether the CI twin's 1 failing test reproduces after the fix batch (coordinator
  to name the test; Lane A/B to confirm).
- The S-13b swipe sequence against a real emulator — run 8 (manual dispatch after
  this batch) is the first live check; see its local-proof note below.

## CI-fix-33 — Lane C (flow) fix section

- **Scope:** `.maestro/07-bookmarks-history.yaml` only. No app code changed, no push,
  no CI run (parent runs the one push with Lanes A + B, then dispatches E2E manually).

### S-13b (flow 07) — FIXED in the flow (landing-independent swipe, no tile anchor)

- **Root cause (verified, not assumed):** the CI-fix-32 two-swipe fix assumed the
  first swipe lands the row at offset 210. Run 7 disproves it: the identical
  gesture/timing/start point (265,482) landed at **0** (failure hierarchy: row at
  rest, F-Droid [244,474][286,490]) where run 6's landed at 210 (F-Droid
  [34,474][76,490]). The landing is non-deterministic across runs, so the second
  swipe's anchor (`^Ubuntu$`) — which only exists at offset ≥ ~100 — was never
  composed and the flow died in the element lookup. The row geometry itself is
  exact and unchanged: 8 tiles × 70px, viewport x 20–300 (280px, from the run-7
  failure hierarchy: the row container is [20,410][300,490]), max scroll exactly
  280 (`BrowserScreen.kt` ShortcutRow: `maxWidth/4` tiles, no end spacer).
- **Fix (`.maestro/07-bookmarks-history.yaml`):** the two from-element swipes are
  replaced by ONE explicit start/end swipe across the row itself, repeated 3x:
  `swipe: {start: "92%, 70%", end: "8%, 70%", duration: 400}` + 
  `waitForAnimationToEnd`, three times, then `assertVisible: {text: "^Add$"}`.
  - Travel: 92%→8% of 320px = 294→26 = **268px**. A full delivery reaches 268
    and the settle-snap rounds up to 280 (offset 58 at index 3 is past the
    half-tile line: 58×2=116 > 70 → `scrollToItem(4)`). A short delivery lands at
    210 or 0 and the next repeat finishes it (from 210 the same swipe travels
    past the 280 max and clamps). Three repeats cover a double flake; if all
    three flake, the assert fails loudly — the correct signal, not a silent pass.
  - Geometry of the gesture, from the run-7 failure hierarchy (not guessed):
    y=70% (448px) is the row's vertical centre (row y 410–490, tile circles
    y 410–466); x=92% (294px) is inside the rightmost tile (F-Droid
    [230,410][300,490]); x=8% (26px) is inside the row (x 20–300). The start
    point is deliberately inside the row, not past its edge (the row ends at
    x=300 — a start at 96% would miss the row entirely and swipe the card).
  - Repeats are harmless once at max: a LEFT swipe at max scroll is a no-op
    (the row cannot scroll further; a drag never taps a tile — no tile opened
    in runs 5–7 from the equivalent gesture).
  - `scrollUntilVisible` stays unusable (centre-miss, S-8) and the from-element
    swipe stays unusable (233px max travel, ends at 10% width — short of 280
    even when it lands fully — and its landing is non-deterministic per above).
    The row's `testTag "shortcutRow"` stays unusable as a swipe anchor
    (Compose testTags are discoverable as IDs only with `testTagsAsResourceId =
    true`, which the app does not set).
- **Research consulted:** Maestro command reference (DeviceLab mirror of the
  Maestro docs, read 2026-12-04): `swipe` accepts `start`/`end` as `"x%, y%"`
  strings plus `duration` in ms, with no element anchor; `from:` + `direction`
  ends at 10%/90% of the screen (confirming the 233px cap); `repeat`/`while`
  exists in the reference but was NOT used (its stock-Maestro support on the CI
  runner is unverified — the fix uses only constructs already proven in this
  repo's CI runs: `swipe`, `waitForAnimationToEnd`, `assertVisible`). `runFlow`
  `when:` conditions accept `visible`/`notVisible` — not needed here; the
  repeats are unconditional by design (a no-op at max scroll).
- **Class:** flow defect. **App side:** none — the row, the snap and the `Add`
  tile all behave as designed; the flow asked for 280px with a gesture whose
  landing it could not guarantee.
- **Local proof (per the owner's 2026-12-04 fix-properly-once standard):**
  - YAML parse: all 15 flow YAMLs + `.maestro/config.yaml` parse clean (Python
    `yaml.safe_load_all`, multi-doc aware; flow 07 = 2 docs, 45 steps, no YAML
    errors). `ci.yml` untouched (md5 `2d120c1f5a1db367e3f529162310bd91`).
  - Line-by-line review note against the Maestro rules: `text` selectors use
    full-match regex (`^Add$` — the only text selector in the new block);
    `scrollUntilVisible` is not used (S-8 centre-miss still applies — the swipe
    is explicit start/end instead); no contentDescription collisions (no
    contentDescription selector is used); `waitForAnimationToEnd` follows every
    swipe before the next step (the settle-snap needs ~100 ms of stillness, and
    the wait polls screenshots until static); onboarding is dismissed explicitly
    at the flow's start (unchanged block); no new command type is introduced
    (`swipe` with `start`/`end`/`duration` is the documented stock form).
  - Why the fix is correct from the evidence (per-fix reason): the travel
    (268px + snap-to-280) exceeds the 280 max on a full delivery; the repeats
    make it independent of any single gesture's landing (the exact failure mode
    run 7 proved); the start point is inside the row by measured hierarchy
    bounds, so the gesture cannot miss the row the way a centre swipe would.
  - **Not reproducible locally (stated reason):** the swipe sequence needs the
    emulator (no emulator in this lane's scope; the next E2E run is manually
    dispatched after the batch). No unit test can reproduce it — it is a
    gesture-delivery property of the emulator + LazyRow, not app logic. Run 8
    is the live check: **verification criterion — shot 07 must show
    `SourceForge`, `Mozilla`, `Ubuntu`, `Add` whole, and the flow must pass.**
    That same shot also verifies UI-8 (the `SourceForge` label in full).
- **Flows 03/08/09 — NO flow change (crash-caused, proven above):** the failing
  taps are correct tests for a live app; the flows must keep failing this way
  until the app lane fixes the crash. Their pause/resume/remove/detail coverage
  stays unproven until run 8.

### Verification (Lane C)

- All 15 flow YAMLs + `.maestro/config.yaml` parse clean (Python `yaml.safe_load_all`,
  multi-doc aware: each flow = 2 docs, config = 1 doc; command counts 8–54 per flow,
  no YAML errors).
- The edited flow 07 was re-read end-to-end after editing: no stale comments
  asserting the two-swipe fix remain (the header S-13 paragraph now records the
  two-swipe fix as history and points at the S-13b block; the only remaining
  `Ubuntu` mentions are in that history); the commands are the S-13b block only
  (3× coordinate swipe + wait, then the `^Add$` assert); flows 03/08/09 are
  byte-identical to the run-7 versions (no flow workaround around the crash).
- **Ready for ONE push (with Lanes A + B) + manual E2E dispatch:** yes, for this
  lane's scope. Flow 07's fix is landing-independent by construction (268px travel
  + snap-to-280, 3 bounded repeats, no tile anchor); flows 03/08/09 are expected
  to PASS in run 8 once the crash is fixed (their pre-crash steps all passed in
  run 7) — and flow 08's dialog assert is then the F13 test, flow 09's detail
  assert the F09-transfer test. Run 8's verification criteria for this lane:
  flow 07 passes + shot 07 shows `Add` whole (which also verifies UI-8).
- **Not verified here (no live run in this lane's scope):** the S-13b swipe
  sequence against a real emulator (run 8 is the first live check); the crash fix
  (Lane B); the 403 source (run 8's transfer log); F13's dialog (flow 08 in
  run 8); UI-8/UI-6 visually.
