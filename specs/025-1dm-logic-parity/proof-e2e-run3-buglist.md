# E2E run 3 — bug list (proof)

- **Run:** CI `47138073539`, push `88ab00f0` (run-2 fix batch), 2026-12-03 ~15:30–15:50 PKT.
- **Artifacts:** `~/workspace/e2e-run3/` (`results.txt`, `logcat.txt`, per-flow `logcat-<flow>.txt`,
  `maestro/*.console.log` + `*.xml`, per-flow `maestro/2026-12-03_15*/<flow>/commands.json`,
  `logs/maestro.log`, `screen-hierarchy/*.json`, `screenshots/*.png`, `screenshot-after-*.png`,
  `launch.png`).
- **Workflow:** `.github/workflows/emulator-smoke.yml` (Maestro 2.13.0, `timeout-minutes: 60`).

## Summary

| Flow | Result | Root cause (one line) | Class | Severity | Fix owner |
|---|---|---|---|---|---|
| Stage 1 | PASS | — | — | — | — |
| 01 onboarding | PASS | — | — | — | — |
| 02 browse-tabs | PASS | — | — | — | — |
| 03 add-download | PASS * | — (*row is `FAILED / NETWORK_ERROR` underneath — see F09-P0) | — | — | — |
| 04 tab-survival | FAIL | S-5: `"Nothing here yet"` is a substring of the 2-line empty-state node | (b) flow | P2 | Flow |
| 05 search | FAIL | S-5 + regex: `"example+domain"` is a substring, and `+` is a quantifier, not a literal | (b) flow | P2 | Flow |
| 06 tabs | FAIL | Ambiguous `"New tab"` tap hit the switcher `+` button → tab count `3`, not `2` | (b) flow + (a) app hardening | P2 | Flow + app |
| 07 bookmarks-history | FAIL | NTP `Add` tile is the 5th tile — hidden off-screen right by design | (b) flow | P2 | Flow |
| 08 downloads-manage | FAIL | **F08b (new, app P1):** omnibox IME uppercased `pdf.pdf` → `PDF.pdf`; server is case-sensitive, no download | (a) app | P1 | App |
| 09 download-detail | FAIL | **F09-P0 (app):** engine probe fails `NETWORK_ERROR`; zero bytes transferred in the whole run | (a) app | P0 | App |
| 10 sniffer | FAIL | **F10 VERDICT: FIXED** — new logging proves the whole chain; remaining failure is the Menu tap hitting the page's own `Menu` button | (b) flow | P2 | Flow |
| 11 scheduler | FAIL | S-6: `scrollUntilVisible` left a 6 px sliver; tap hit the Downloads bottom tab | (b) flow | P2 | Flow |
| 12 queues | FAIL | S-6 (same sliver tap) + latent S-5: `"0 running"` is a substring of `"0 running · 0 queued"` | (b) flow | P2 | Flow |
| 13 storage | PASS | — | — | — | — |
| 14 settings | FAIL | S-6 (same sliver tap) | (b) flow | P2 | Flow |
| 15 help-diagnostics | FAIL | S-6: scroll timed out on an 11 px sliver + latent S-5 asserts (`"Diagnostics"`, `"No rebuilds"`, `"NeoDM cannot keep itself alive"`, toast) | (b) flow | P2 | Flow |
| UI-4 | visual | Storage `Biggest files` empty section renders as a large void | (a) app | P2 | App |
| UI-5 | visual | List row shows `0 MB / 0 MB` for an unknown total | (a) app | P2 | App |
| F09d | found via 09 | FAILED download is a dead end: no Retry/Remove in detail, list Play silently no-ops | (a) app | P2 | App |
| DlLog | found via 09 | Transition log maps `FAILED → Paused` (`Waiting → Paused` for a failure) | (a) app | P3 | App |

- **Crashes: zero.** `grep -c "FATAL EXCEPTION" logcat.txt` = **0** across all 15 flows + stage 1.
- **Shared flow defects (not a cascade):** **S-5** full-match text selectors (flows 04, 05, 09; latent in
  12, 15), **S-6** edge-sliver scrolling (flows 11, 12, 14, 15). **S-1/S-2 are fixed** (onboarding
  dismissal worked in every flow; see §"What passed").
- **What passed and what it proves:** S-1 splash hold + S-2 Skip dismissal; flow 13 Storage (S-3
  scroll fix worked); flow 07 bookmarks + history screens; flow 10 sniffer notification (**F10
  closed**); flow 08 new-tab navigation (**F08 destroyed-WebView fixed**); flows 02/03/05 browse +
  search + direct-download hand-off.
- **Flow 03 is a false pass for "downloads work":** it asserts only that the row appears. The row it
  created is `FAILED / NETWORK_ERROR` (same as flow 09). Transfer success is unproven by every
  passing flow.

## Shared defects

### S-5 — Maestro `text` must match the WHOLE node text (flow defect, affects 04, 05, 09; latent 12, 15)

Maestro `text` is a regex that must match the **entire** node text; a substring only matches when
wrapped in `.*...*`. Verified by web research 2026-12-03:

- TestingBot Maestro course (reviewed 2026-11 against Maestro CLI 2.12.1):
  `https://testingbot.com/resources/courses/maestro/selectors-and-commands`
- DeepWiki maestro-docs selectors:
  `https://deepwiki.com/mobile-dev-inc/maestro-docs/3.2-selectors` — "To match text within an
  element, use `.*` wildcards".

Every passing assert in run 3 is an exact-node-text match; every failing substring assert failed
while the text was present and visible. The flow authors' `^...$` anchoring habit from run 2 assumed
substring matching — that assumption was wrong.

### S-6 — `scrollUntilVisible` stops on a sliver; the tap then misses the row (flow defect, 11, 12, 14, 15)

`scrollUntilVisible` (visibilityPercentage 100, `centerElement: false`) stops as soon as any part of
the row enters the viewport. The Settings screen's bottom nav starts at y=568, so a row scrolled to
the viewport's bottom edge can be a 6–11 px sliver — the tap centre then lands on the bottom-nav
Downloads tab (or the scroll itself never finds the row). Fix everywhere: `centerElement: true` +
`timeout: 30000` + `waitForAnimationToEnd` after the scroll, before tapping.

## Flow 04 — tab-survival — (b) flow, P2

- **Failure line:** `Assertion is false: "Nothing here yet" is visible` (seq14, 17.3 s retry).
- **What the app showed:** failure hierarchy + screenshot show the Downloads screen correctly
  rendered with the exact node `Nothing here yet.\nTap + to add a link.` at bounds `[20,347][300,389]`,
  fully visible. The screen works; the assert is a substring (S-5).
- **Root cause:** S-5. The empty-state text is one node with two lines
  (`DownloadsScreen.kt:104`); `"Nothing here yet"` can never full-match it.
- **Fix (flow):** assert `.*Nothing here yet.*` (or the full two-line text, escaped).
- **Unproven:** tab survival back to Browser (steps after the assert never ran).

## Flow 05 — search — (b) flow, P2

- **Failure line:** `Assertion is false: "example+domain" is visible` (seq10, 60.6 s).
- **What the app showed:** hierarchy proves search worked — omnibox `EditText` text is
  `https://www.google.com/search?q=example+domain&sei=...`, WebView title
  `example domain - Google Search`, Google logo, search box, AI Overview and real results; no
  consent/CAPTCHA wall.
- **Root cause:** the assert is wrong twice — (a) `example+domain` is a substring (S-5), and
  (b) `+` is a regex quantifier, so the pattern means `exampledomain` and can never match the
  literal `example+domain`. The omnibox field is also narrow (bounds `[174,62][222,110]`, ~48 px),
  so the `example+domain` portion is not in the visible text region.
- **Fix (flow):** wait/assert on the Google page's own search-box node, exact text
  `"example domain"` (bounds `[14,186][232,225]`), then `"Google"`. Also correct the flow header
  comment: search suggestions default **ON** (`NeoState.kt:847` `searchSuggestEnabled = true`), not
  OFF — run 3 submitted fine with suggestions on.
- **Unproven:** nothing — search itself is proven working.

## Flow 06 — tabs — (b) flow + (a) app hardening, P2

- **Failure line:** `Element not found: Text matching regex: ^2$` (seq26, 17.0 s).
- **What the app showed:** failure hierarchy + screenshot show the NTP with tab-count badge **`3`**,
  not `2`.
- **Root cause:** `FulgurisLog.i("New tab")` (`TabsManager.kt:650`, `newTabAt`) fired 3× at 15:39:41
  (startup tab), 15:39:59 (Menu → New tab, seq13), 15:40:10 (seq23). Seq23 is
  `tapOn: {text: "^New tab$"}` — ANCHORED, verified in `commands.json` — and it STILL hit the
  tab switcher's **+ IconButton**, because Maestro matches a contentDescription as the node's
  text and the button's description is exactly `"New tab"` (`TabSwitcherScreen.kt:148`). Anchoring
  cannot disambiguate an exact-match collision; the NTP tab card (card title line 436 and body
  line 513 both show `"New tab"`) was the intended target. The tab model itself works: switcher
  round-trip to tab 1 proven (seq16–20).
- **Fix (flow):** none needed — the selector was already anchored. Header comment updated to
  record the collision.
- **Fix (app, hardening):** rename the + button description to `"Add new tab"` so no two
  tappable elements share the same label.
- **Unproven:** back/forward/close.

## Flow 07 — bookmarks-history — (b) flow, P2

- **Failure line:** `Assertion is false: "^Add$" is visible` (seq39, 17.0 s).
- **What the app showed:** NTP shortcut row shows Wikipedia / Archive / GitHub / F-Droid; no `Add`
  node exists.
- **Root cause:** source (`BrowserScreen.kt`, `ShortcutRow`, ~line 452): `itemWidth = maxWidth / 4`,
  horizontally scrollable `Row`; four tiles exactly fill the row, the 5th tile (`Add`) starts exactly
  at the right edge, fully hidden at rest (spec 021 C-03, deliberate). The assert never scrolled.
- **Fix (flow):** `scrollUntilVisible` element `"Add"` direction `LEFT` before asserting `^Add$`.
- **Proven by this flow:** Bookmarks screen + History screen both render (title + host asserted).

## Flow 08 — downloads-manage — (a) app P1 (new bug F08b); F08 VERIFIED FIXED

- **Failure line:** `Assertion is false: "pdf.pdf" is visible` (seq24, 60.6 s).
- **What the app showed:** `logcat-08-downloads-manage.txt`: `loadUrl:
  https://www.pdf995.com/samples/PDF.pdf` at 15:42:52.960 succeeded on the new tab, page finished
  (`onPageFinished … 1419ms`, title `pdf 995: create PDF documents easily for free`), **zero
  destroyed-WebView warnings**. F08 (destroyed-WebView navigation) is **fixed**.
- **Root cause (F08b):** the URL reaching `loadUrl` is **uppercase `PDF.pdf`** although the flow
  typed lowercase `pdf.pdf`. The server is case-sensitive — proven by `browser.open` on 2026-12-03:
  lowercase `https://www.pdf995.com/samples/pdf.pdf` returns the real PDF document (347 lines of
  extracted PDF content); uppercase `.../PDF.pdf` returns the pdf995 homepage HTML (52 lines, nav
  links, `ThinkMatch` banner), so no download hand-off could occur. No app code uppercases URLs
  (only extension/MIME uppercasing in `NeoState.kt:4027,4045`). Mechanism: the IME auto-capitalized
  the acronym `pdf` → `PDF` while typing. App defect: `OmniboxBar.kt:321` sets only
  `keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go)` on the `BasicTextField` (line 312)
  — no `keyboardType`, no `capitalization`, no `autoCorrect` setting, so defaults
  (`KeyboardType.Text`, sentence capitalization, auto-correct on) let the IME mutate URLs.
- **Fix (app):** `KeyboardOptions(keyboardType = KeyboardType.Uri, capitalization =
  KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go)`.
  Sources: Compose `KeyboardOptions` API docs
  (`https://composables.com/jetpack-compose/androidx.compose.foundation/foundation/classes/KeyboardOptions/api`;
  `autoCorrectEnabled` applies to `KeyboardType.Uri`) and Android Developers "Configure text
  fields" (`https://developer.android.com/develop/ui/compose/text/user-input?textfield=state-based`).
  1DM check: `SearchView.java:66` sets `editorInfo.imeOptions |= 16777216`
  (IME_FLAG_NO_EXTRACT_UI); no explicit no-autocorrect flag found in decompiled 1DM search views —
  this fix is from the Android docs, not 1DM.
- **Fix (flow, hardening):** anchor the Menu tap to `^Menu$` (it worked unanchored here, but flow 10
  proves the risk).
- **Note:** flow 08's first download (1MB.zip) also went Added → Paused — same F09-P0 as flow 09.
- **Unproven:** pdf.pdf second download + pause/resume/remove.

## Flow 09 — download-detail — (a) app P0 (F09) + (b) flow

- **Failure line:** `Assertion is false: "1.0 MiB" is visible` (seq27, 16.7 s).
- **What the app showed:** detail screen (hierarchy + screenshot): `FAILED` / `NETWORK_ERROR`,
  `0 B downloaded`, `0 B/s`, `Host` / `download.thinkbroadband.com`; no size text. Flow asserts
  `Host` and `download.thinkbroadband.com` passed; `1.0 MiB` failed.
- **Whole-run evidence:** the full `logcat.txt` contains only 6 `NeoDM/download` lines — 3×
  `Added: 1MB.zip (ZIP)` + 3× `1MB.zip: Waiting → Paused` (flows 03, 08, 09). **No download ever
  progressed, no bytes, no `Downloading` state, no completion.**
- **Mechanism (from code):** `confirmDownloadEditor` builds `EnqueueRequest` without setting
  `startNow` → default `true` (`DownloadEngine.kt:251`). Engine enqueue (`EngineImpl.kt`
  ~2040–2170): row inserted `QUEUED` → `PROBING` → `probeWithRetry` → on probe failure
  (`probe == null || probe.failureReason != null`, lines 2096–2116) the row is set `FAILED` with
  reason `NETWORK_ERROR`. `totalBytes` is set only by `applyProbeAndPlan` after a successful probe,
  so `FAILED` + null total (detail shows `0 B downloaded`, no total) proves the probe failed; a
  worker failure after a successful probe would have shown a known total
  (`0 B / 1.0 MiB (0%)`). No `Started` (`Waiting → Running`) log line exists, so the worker never
  started.
- **Exact transport cause NOT isolated:** `probeWithRetry` (`EngineImpl.kt:7397–7430`) catches all
  exceptions from `probeFor` and returns null (lines 7411–7412) with no logging; `OkHttpProbeClient`
  returns `NETWORK_ERROR` only when both GET and HEAD throw `IOException`, without logging the
  exception. Probe retries: `NETWORK_ERROR` retryable, `MAX_ATTEMPTS_PER_EPISODE = 5`, backoff
  initial 2000 ms (`ErrorClassifier.kt:52–56, 243–248`); connect timeout 10 s
  (`DownloadHttpClient.kt:45,62`). No engine probe of any other host succeeded in this run, so
  engine-global vs host-specific failure cannot be distinguished from run-3 evidence.
- **1DM alignment:** 1DM has **no pre-transfer probe gate** — its engine
  (`com.aspsine.multithreaddownload`, `FEATURE_MAP.md` §9.2/§11) builds `DownloadInfo` with length
  from the listener (or `-1` when unknown) and starts the transfer directly, retrying per its retry
  model (`retries`/`maxRetries`/`retriedInSession`). NeoDM's probe is a NeoDM-only choke point.
- **Fix (app):**
  1. Log probe failures with cause — one line per attempt in `probeWithRetry` and in the
     `OkHttpProbeClient` GET/HEAD `IOException` catches (exception class + message + host, URL
     sanitized; engine uses its injected `healLog` — the engine's established logging channel,
     redaction built in — since core-engine has no logcat logger dependency).
  2. 1DM-aligned fall-through: a transport-only probe failure (null probe or `NETWORK_ERROR`
     after retries) proceeds to a transfer attempt with unknown size (stream mode) instead of
     `FAILED` — `applyProbeAndPlan` already handles `totalBytes == null` / `rangeSupported == false`
     by planning zero segments (`EngineImpl.kt:6145–6150`). Definitive failures keep existing
     paths: 404 → `failRow`, 403 → refresh, trap → park.
  3. Verify/add logging on the transfer/segment failure path if missing (so run 4 can diagnose a
     transfer-side failure the same way).
- **Fix (flow):** assert `.*1\.0 MiB.*` (partial match, escaped dot) instead of `"1.0 MiB"` — after
  the probe fix the detail shows `0 B / 1.0 MiB (0%)`, whose full node text never equals `1.0 MiB`.
- **Unproven:** download detail size/progress — needs a working transfer (run 4).

### Related defects found via flow 09

- **F09d — FAILED download is a dead end (app, P2).** Detail screen shows **no actions for
  FAILED** (`DownloadDetailScreen.kt` ~lines 226–240): Resume button only for `PAUSED`, Remove
  button only when status is not `COMPLETED`/`FAILED`/`CANCELLED`. A failed download cannot be
  retried or removed from its own screen. List row Play button silently no-ops on failed rows:
  `DownloadsScreen.kt:115` wires it to `state.toggleDownload(d.id)`; `NeoState.kt:3870–3884` calls
  `engine.resume(id)` for non-running rows; `EngineImpl.kt:2397–2406` `resume()` is a no-op on
  terminal rows (`FAILED`/`COMPLETED`/`CANCELLED` — "a retry after FAILED is a fresh enqueue").
  Retry path exists: `NeoViewModel.kt:273` `redownload(id)` (fresh enqueue, same URL/name).
  Fix: detail screen FAILED → Retry (wired to `redownload`) + Remove; `toggleDownload`: failed
  row → `redownload` instead of `resume`.
- **DlLog — transition log mislabels failures (app, P3).** `NeoViewModel.kt:467–470` maps
  `ERROR, FAILED, CANCELLED -> DlStatus.Paused` (`DlStatus` enum, `NeoState.kt:27`, has no Failed
  variant), so the log says `Waiting → Paused` for a failure — this misled run-2 analysis into
  calling it "normal enqueue state". The list row itself is honest (screenshot-after-03 shows
  `Failed: Network error` + `0 MB / 0 MB` + play button), because the row renders `isFailed` /
  `errorReason` directly (`DownloadsScreen.kt:381–397`). Fix: in `logDownloadTransitions`
  (`NeoState.kt:3790–3850`), when a row is failed, log `Failed: <name> (<reason>)` instead of
  `→ Paused` (uses existing `d.isFailed` / `d.errorReason`; do not change the `DlStatus` enum).
- **UI-5 — row shows `0 MB / 0 MB` for unknown total (app, P2 polish).** `DownloadsScreen.kt`:
  `formatSize(sizeMb * progress/100) + " / " + formatSize(sizeMb)`; `sizeMb == 0` when total
  unknown. Fix: show `—` for an unknown total (`0 MB / —`).

## Flow 10 — sniffer — F10 VERDICT: FIXED (app) + (b) flow, P2

- **Failure line:** `Element not found: Text matching regex: ^Grabber$` (seq15, 17.6 s).
- **F10 verdict — FIXED, with the exact evidence.** The new per-link sniffer logging proves the whole
  chain works (from `logcat-10-sniffer.txt`, 2026-12-03 15:45:59):
  - `shouldInterceptRequest - Resource - https://www.w3schools.com/html/mov_bbb.mp4`
  - `sniffer: pipeline passed through …` → `reaching host.onPageResource …`
  - `sniffer: intercept … tab=1 record=true blocked=false mainFrame=false`
  - `sniffer: captured … kind=VIDEO origin=INTERCEPT tab=1` (`MediaSniffer.addCapturedLink`)
  - `sniffer: observe … captured=true alreadySeen=false` (second fetch: `alreadySeen=true`, dedup works)
  - `sniffer: refresh tab=1 media=1 notificationVisible=true` (twice; again 15:46:04)
  - Flow seq10/11 `mov_bbb.mp4` asserts PASSED (811 ms); the notification pill is visible in the
    hierarchy (`[182,146][268,163]`) and in `screenshot-after-10-sniffer.png`.
- **Remaining failure is purely the Menu tap:** seq13 `tapOn: "Menu"` (unanchored) hit the
  **w3schools page's own Menu button** — proven by `maestro.log` line 120: `Tapping on element: …
  text=Menu … bounds=[75,124][119,164] … class=android.widget.Button` (the WebView button). The
  app toolbar overflow is at `[281,74][303,96]` with `accessibilityText=Menu` (cf. flow 08 log line
  146). The app menu never opened, so `^Grabber$` was not found; screenshot-after-10 shows the
  w3schools menu open (Tutorials/References/Exercises).
- **Fix (flow):** anchor to `^Menu$` + add `scrollUntilVisible` for `"Grabber"` DOWN before tapping
  (Grabber is 9th in the ~20-item menu; run-2 hierarchy). Grabber-screen asserts (`"Grabber"`,
  `"Search by filename…"`, `"mov_bbb.mp4"`, `"^Download$"`) are exact-node texts and should pass
  once the menu opens.
- **Unproven:** Grabber UI itself.

## Flows 11 / 12 / 14 — (b) flow, P2 (shared cause S-6)

- **Failure lines:** all `Assertion is false: "New queue" is visible` (30.3–30.4 s each).
- **What the app showed (flow 11):** `maestro.log` line 119: `Tapping on element: … text=Queues &
  schedule … bounds=[71,562][198,568] … Bounds(x=71, y=562, width=127, height=6)` — the row was a
  **6 px sliver** at the Settings ScrollView viewport bottom edge (viewport ends y=568; bottom nav
  starts there). Tap centre (134,565) selected the Downloads tab. Failure hierarchy + screenshot
  show the Downloads empty screen, not Queues; `logcat-11-scheduler.txt` has zero NeoDM lines after
  startup (no navigation happened).
- **The Queues screen itself is fine:** `"New queue"` exists (`R.string.queue_create = "New queue"`,
  `feature-downloads/src/main/res/values/strings.xml:25`, used as the `OutlinedButton` text in
  `QueueScreen.kt:70–75`); route exists (`MainActivity.kt:1345` `composable(Queues.route)`, `1629`
  `"Queues & schedule" -> navController.navigate(Queues.route)`). Queues/Scheduler screens are
  **unverified, not broken**.
- **Fix (flow):** S-6 treatment for all Settings-row scrolls (11/12/14/15): `centerElement: true` +
  timeout 30000 + `waitForAnimationToEnd` after the scroll before tapping. Flow 12's second scroll
  (`"E2E Test Queue"`) and flow 14's later scrolls (`"Search engine"`, `"Debug logs"`, re-scroll
  after Back) need the same treatment.
- **Latent flow-12 defect (S-5):** `"0 running"` is a substring — the queue row shows
  `queue_counts` = `"%1$d running · %2$d queued"` → `"0 running · 0 queued"`. Fix: assert the full
  string `"0 running · 0 queued"`.
- **Unproven:** Scheduler screen + window enable (11), Queues screen + queue creation (12), Settings
  sub-screens (14).

## Flow 15 — help-diagnostics — (b) flow, P2

- **Failure line:** `No visible element found: "Keep downloads running"` (`scrollUntilVisible`, 11.6 s).
- **What the app showed:** `scrollUntilVisible` retried 5× over 11.6 s, each time `Element not found`,
  then FAILED — yet the failure hierarchy contains the node at `[71,557][235,568]` (11 px sliver) and
  `screenshot-after-15-help-diagnostics.png` shows the row half-covered by the bottom-nav Downloads
  pill. The row exists in source (`SettingsScreen.kt:234`, 1st RELIABILITY row; followed by Self-heal
  activity, About NeoDM, Debug logs, ADVANCED section).
- **Fix (flow):** S-6 treatment (centerElement + longer timeout + settle wait) for the
  `"Keep downloads running"`, `"Self-heal activity"` and `"Debug logs"` scrolls.
- **Latent flow-15 defects (S-5 / wrong expected text), fix in the same batch:**
  - `"NeoDM cannot keep itself alive"` is a substring — the node text is the full sentence
    `"NeoDM cannot keep itself alive — Android may still stop downloads on some devices. These steps
    reduce that."` (`help_honest_limit`). Fix: `.*NeoDM cannot keep itself alive.*`.
  - `"Diagnostics"` has no exact node on the Diagnostics screen — the screen title is
    `"Self-heal activity"` and the export card title is `"Diagnostics export"`. Fix: assert
    `"Diagnostics export"`.
  - `"No rebuilds"` does not exist on screen at all — it is a line in the Diagnostics **export
    file** (`Diagnostics.kt:64`); the screen shows rebuild cards or nothing when empty (no
    empty-state text). Fix: replace with an assert on the real subtitle
    `"Every healing step the app took, newest first."`.
  - Toast wait `"Saved to Downloads/"` is a substring of
    `"Saved to Downloads/neodm-logs-<timestamp>.txt"` (`DebugLogsScreen.kt:146`). Fix:
    `.*Saved to Downloads/.*`. (The toast is in-app via `state.toast`, so Maestro can see it while
    visible — 1800 ms — but this is still unproven; run 4 is the verdict.)
- **Unproven:** Help/Diagnostics + Debug-logs export.

## UI/UX defects (screenshots reviewed)

- **UI-3 onboarding sparse — CLOSED.** `launch.png` shows the run-2 fix working: hero icon in tinted
  circle, centred headline + body, pager dots (active = wide orange pill) + `Step 1 of 4`, Skip/Next
  pinned at bottom. Layout is balanced and professional.
- **UI-4 (new, app P2 polish) — Storage "Biggest files" empty section.**
  `screenshot-after-13-storage.png` shows the `Biggest files` heading followed by a large empty void
  and then the `Auto-delete old files (0)` pill at the bottom — no empty-state text. Cause:
  `StorageScreen.kt:116–137` renders a `LazyColumn(Modifier.weight(1f))` that takes all remaining
  space and renders zero items when empty. Fix: show a muted `No downloaded files yet.` line when
  the list is empty (hardcoded in code, same pattern as `DownloadsScreen.kt:104`'s empty state — no
  `strings.xml` change, so no test-fixture regeneration is needed).
- **UI-5 — row `0 MB / 0 MB`** for unknown total (see flow 09 related defects).
- **Not defects:** `Debug: Download / Health / Self heal` bar in every shot (debug-build only); NTP
  Discover card clipped by bottom nav and example.com page content under the nav (scrollable
  content, normal); pdf995 homepage broken-image glyph (website content); w3schools notification
  pill overlapping page header (normal overlay); Settings rows half under the nav mid-scroll
  (flow 15 shot — list can scroll further); system keyboard top-right number label half-cut at
  320 px (keyboard's own rendering, run 2).
- **Open question resolved, not a failure:** `screenshot-after-15-help-diagnostics.png` shows the
  `Search suggestions` toggle **ON**, while flow 05's header comment says network suggestions are
  OFF by default. Code wins: default is ON (`NeoState.kt:847`). Flow comment corrected in this batch.

## Cascade verdict

**No cascade.** Every failed flow launches fresh with `clearState` and fails on its own evidence.
Shared defects (not a cascade): S-5 full-match text selectors (flows 04, 05, 09; latent 12, 15),
S-6 edge-sliver scrolling (flows 11, 12, 14, 15), S-1/S-2 now fixed.

## Unproven, not broken (needs run 4 after fixes)

Tab survival (04 goal), back/forward/close (06), NTP `Add` tile (07), pdf.pdf second download +
pause/resume/remove (08), download detail size/progress (09 — needs a working transfer), Grabber UI
(10), Scheduler screen + window enable (11), Queues screen + queue creation (12), Settings
sub-screens (14), Help/Diagnostics + Debug-logs export (15). Engine transfer on **any** host is
unproven — no successful probe/transfer happened in run 3.

## Next steps

1. Fix batch (below) → local delta verification → **ONE push** → CI + E2E run 4.
2. Run 4 must prove: a transfer actually completes (bytes > 0, `1.0 MiB` detail), Grabber UI, queue
   creation, Scheduler enable, Settings sub-screens, Debug-logs export toast.
3. If run 4 still shows `NETWORK_ERROR` on the transfer after the probe fall-through, the new
   probe/transfer logging isolates whether it is the emulator network, the host, or the engine.

## Fix batch (CI-fix-29, this lane)

### App fixes

| # | Bug | File + change | Source consulted |
|---|---|---|---|
| A1 | F09-P0 probe gate | `EngineImpl.kt`: probe transport failure (null probe / `NETWORK_ERROR` after retries) falls through to a transfer attempt with unknown size (synthesised probe: `totalBytes=null`, `rangeSupported=false`); `probeWithRetry` + probe-failure branch log the cause via injected `healLog` (host + reason + exception class/message; URLs redacted by `HealLog.redact`). 404 → `failRow`, 403 → refresh, trap → park unchanged. | 1DM: no probe gate — `com.aspsine.multithreaddownload` starts the transfer with length `-1` when unknown (`FEATURE_MAP.md` §9.2/§11); fall-through reimplements that behaviour in own code, never copied. |
| A2 | F08b omnibox IME | `OmniboxBar.kt:321`: `KeyboardOptions(keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go)`. | Android Developers "Configure text fields" + Compose `KeyboardOptions` API docs (links in flow 08). 1DM `SearchView.java:66` checked — no autocorrect flag there. |
| A3 | Flow 06 hardening | `TabSwitcherScreen.kt:148`: `+` button contentDescription `"New tab"` → `"Add new tab"`. | 1DM n/a (own UI label collision). |
| A4 | F09d dead end | `DownloadDetailScreen.kt`: FAILED → Retry button (new `onRetry` param, wired at `MainActivity.kt:1246` to `redownload`) + Remove button (gate changed to hide only for COMPLETED/CANCELLED). `NeoState.toggleDownload`: failed row → `redownload` instead of `engine.resume` (which no-ops on terminal rows). | 1DM: retry-after-failure is a fresh enqueue (`FEATURE_MAP.md` §9/§11, `retries` model); `redownload` already exists in own code (`NeoViewModel.kt:273`). |
| A5 | DlLog mislabel | `NeoState.kt` `logDownloadTransitions`: failed row logs `Failed: <name> (<reason>)` instead of `→ Paused`. | Own code (`d.isFailed` / `d.errorReason` already rendered by the row). |
| A6 | UI-4 empty state | `StorageScreen.kt`: when `biggest` is empty (and no duplicates), show muted `No downloaded files yet.` under the `Biggest files` heading instead of an empty weight-1f list. | Internet UI/UX: empty states always carry copy (UI/UX Pro Max + Hallmark gates applied at review). |
| A7 | UI-5 unknown total | `DownloadsScreen.kt` row: unknown total (`sizeMb <= 0`) renders `0 MB / —` instead of `0 MB / 0 MB`. | Own code (`formatSize`, `NeoState.kt:4030`). |

### Flow fixes

| Flow | Change |
|---|---|
| 04 | Assert `.*Nothing here yet.*`. |
| 05 | Wait/assert `"example domain"` (Google search-box node) + `"Google"`; correct header comment (suggestions default ON). |
| 06 | No selector change (already anchored `^New tab$`); header comment records the contentDescription collision; app rename (A3) resolves it. |
| 07 | `scrollUntilVisible` `"Add"` direction `LEFT` before asserting `^Add$`. |
| 08 | Anchor Menu tap to `^Menu$` (and `New tab` to `^New tab$`); note omnibox fix in header. |
| 09 | Assert `.*1\.0 MiB.*`. |
| 10 | Anchor Menu tap to `^Menu$`; `scrollUntilVisible` `"Grabber"` DOWN before tapping it. |
| 11 | `Queues & schedule` scroll: `centerElement: true`, timeout 30000, `waitForAnimationToEnd` before tap. |
| 12 | Same S-6 treatment for both scrolls; `"0 running"` → `"0 running · 0 queued"`. |
| 14 | Same S-6 treatment for all scrolls (`Queues & schedule` ×2, `Search engine`, `Debug logs`). |
| 15 | Same S-6 treatment for all three scrolls; `"NeoDM cannot keep itself alive"` → `.*NeoDM cannot keep itself alive.*`; `"Diagnostics"` → `"Diagnostics export"`; `"No rebuilds"` → `"Every healing step the app took, newest first."`; toast wait → `.*Saved to Downloads/.*`. |

### Tests added (delta only)

- core-engine: probe transport failure (null probe / `NETWORK_ERROR` fake) → row proceeds to transfer
  with unknown size, not FAILED; probe 404 → FAILED (existing behaviour, guard).
- feature-downloads: `DownloadDetailTest` FAILED-row shows Retry + Remove.
- Omnibox keyboard options: no compose-test seam reads `keyboardOptions` from semantics — E2E
  run 4 is the real proof (typed `pdf.pdf` must stay lowercase in `loadUrl`).

### Fixture-regen lesson (recorded 2026-12-03, this lane)

Adding `detail_retry` to `feature-downloads/.../strings.xml` required regenerating
`fd-test-res.ap_` — and the documented script alone is NOT sufficient:
`rebuild-fd-test-res.sh` regenerates `stable-ids.txt` from the current R.jar but links with the
STALE `stable-ids-full.txt` (Dec 2), so the new string got auto-assigned `0x7f140000` and
`detail_verified_hash` kept the new string's R ID (one-slot shift — the exact failure mode the
AGENTS.md rule warns about). The correct order is: (1) build the tests once so the R.jar contains
the new string, (2) run `gen-stable-ids-full.py` (regenerates `stable-ids-full.txt`, 311 entries),
(3) run `rebuild-fd-test-res.sh`, (4) copy the `.ap_` into
`feature-downloads/src/test/resources/com/android/tools/`, (5) verify with `aapt2 dump` — this lane:
0 mismatches across all 204 library strings. The new test failed on the stale fixture first (line
282), then passed after the regen — the fixture really does gate the test.
