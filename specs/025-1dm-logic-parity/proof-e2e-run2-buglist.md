# E2E run 2 — complete bug list

**Run:** CI "Emulator E2E test", commit `43128f1d` (CI-fix-28: disk fix + 2 deterministic tests), 2026-12-03 ~14:01–14:19 UTC (19:01–19:19 PKT). Emulator API 29, google_apis, x86_64, 1-hour timeout, debug APK. 15 Maestro flows, no fail-fast.

**Result: stage 1 PASS, flows 01–03 PASS, flows 04–15 FAIL (12 failures). Zero crashes in the whole run** (0× `FATAL EXCEPTION` in the full 8.9 MB `logcat.txt`; the 133 `AndroidRuntime` lines are benign VM lifecycle noise; chromium `Crashpad` dir errors are routine WebView first-run noise).

**Headline: 5 distinct real app bugs, 2 distinct flow-script defects, 0 emulator-only limitations.** One P0. The 12 failures are NOT a cascade — each flow failed on its own cause (proven per flow below); the shared causes (S-1 onboarding, S-3 below-fold) hit independent fresh launches, which is a shared defect, not a cascade.

## Summary table

| Flow | Result | Cause class | Severity | Fix owner |
|---|---|---|---|---|
| Stage 1 launch | PASS | — | — | — |
| 01 Launch browser | PASS* | — (*race win, see §2) | — | — |
| 02 Open website | PASS* | — | — | — |
| 03 Direct download | PASS* | — (real hand-off in logcat) | — | — |
| 04 Tab survival | FAIL | (a) S-1 onboarding pop-in; switch proven working behind overlay | P1 | App code (S-1) + flow (S-2) |
| 05 Search | FAIL | (a) S-1; search proven working | P1 | App code (S-1) + flow (S-2) |
| 06 Tabs | FAIL | (a) S-1; tab round-trip proven; back/fwd/close unproven | P1 | App code (S-1) + flow (S-2) |
| 07 Bookmarks/history | FAIL | (b) S-3 menu item below fold, no scroll | P2 | Flow script |
| 08 Downloads manage | FAIL | (a) F08: loadUrl into destroyed WebView on new tab, navigation silently dropped | **P0** | App code |
| 09 Download detail | FAIL | (a) F09: editor keyboard covers Start; tap typed "m" into Name, download never started | P1 | App code (+ flow hardening) |
| 10 Sniffer | FAIL | (a) F10: capture notification never surfaced though WebView fetched mp4 4× | P1 | App code (+ logging) |
| 11 Scheduler | FAIL | (b) S-3 below-fold row, no scroll | P2 | Flow script |
| 12 Queues | FAIL | (b) S-3 below-fold row, no scroll | P2 | Flow script |
| 13 Storage | FAIL | (b) S-1 + S-3 (overlay + below-fold row) | P2 | Flow script (+ app S-1) |
| 14 Settings | FAIL | (b) S-1 + S-3 | P2 | Flow script (+ app S-1) |
| 15 Help/Diagnostics | FAIL | (b) S-1 + S-3 | P2 | Flow script (+ app S-1) |
| UI-3 Onboarding sparse | (visual) | (a) P2 UI: content top third only, bottom ~55% empty cream | P2 | App UI code |

**Distinct bugs:** app code — S-1 (P1), S-4 (P2), F08 (P0), F09 (P1), F10 (P1), UI-3 (P2) = **6** (5 functional + 1 UI polish). Flow script — S-2 (never dismiss onboarding), S-3 (never scroll to below-fold targets) = **2** (covering flows 07, 11–15 + hardening for 04–06, 09). Emulator-only — **0**. (UI-1 "m1MB.zip" and UI-2 "Start hidden behind keyboard" are the visible symptoms of F09, not separate bugs — counted once under F09.)

**P0 list (one item):** F08 — new-tab navigation into a destroyed WebView silently drops the navigation (core browse flow; also blocks any download started from a non-first tab).

## What PASSED and what it proves

- **Stage 1 PASS** — launched, process alive, no crash, screenshot captured.
- **Flow 01 PASS** — app launches on the Browser tab, no crash. Caveat: its final screenshot *also* shows the Welcome overlay (taken 0.06–0.3 s after the last passing assert) — it proves hierarchy presence, not visible UI.
- **Flow 02 PASS** — `example.com` loads (page in hierarchy/WebView). Proves navigation works.
- **Flow 03 PASS** — direct download of `1MB.zip` from the omnibox. Logcat proves a real hand-off (`Download hand-off: https://download.thinkbroadband.com/1MB.zip`, `NeoDM/download: Added: 1MB.zip (ZIP)`). This is the B-3 hand-off working for a direct link from the first tab. Note: `Added` → `Waiting → Paused` 42–66 ms later is this build's normal enqueue state (identical in flow 08), NOT a bug and NOT the documented 1 MB race (which did not occur — the file never downloaded at all in flow 08's run, and flow 03's row behaved the same).
- **Zero crashes** — the strongest single result: the app never crashed in 15 flows + stage 1 on a real booted emulator.

## Shared root causes

### S-1 — Onboarding pops in mid-flow over live UI (a) REAL APP BUG, P1, app code (primary) + flow script (hardening)

Mechanism (`MainActivity.kt:1545`): the overlay renders when `onboardingCompleted == false && !onboardingDone`, as an opaque full-screen `Box`. The value comes from `OnboardingStore.onboardingCompleted` via `collectAsState(initial = null)` — while it is `null` (store still loading) **no overlay is shown**, so the app is fully usable; the moment the DataStore first read completes and emits `false` (fresh `clearState` install), the overlay appears over whatever the user is doing. On the slow ARM-translated x86 emulator that first read takes ~7–39 s, varying per launch — which is why early steps pass and a later step fails. Timed windows: flow 04 overlay appeared 17–35 s after launch; flow 05, 14–74 s; flow 06, 26–43 s.

Decisive corroboration: flows 01–03 "passed" only by winning the race — their final `takeScreenshot` PNGs *also* show the Welcome overlay, taken 0.06–0.3 s after their last passing assert. Flow 07's failing screenshot shows the identical overlay.

A first-run gate that can pop in over live UI after the user has started working is a genuine defect (the code's intent was "no flash of onboarding on a returning install", but the `null → false` transition creates a late pop-in on fresh installs). Not emulator-only: the race exists in code on any device; emulator slowness only stretches the window from <1 s (real phone, user sees it at launch and taps Skip) to 7–39 s.

**Fix (app):** resolve the onboarding gate before first composition — e.g. hold a splash/loading UI until `onboardingCompleted != null`, so the overlay can never pop in over live UI. **Fix (flow):** dismiss onboarding first step in every flow (tap `Skip` right after `launchApp`).

### S-2 — Flows never dismiss onboarding (b) FLOW-SCRIPT BUG, P2, flow script

No flow in the whole suite ever taps Skip/Next (grep over `.maestro/*.yaml`: zero hits), although every `clearState` launch shows onboarding by design. Maestro's `assertVisible`/`tapOn` work off the accessibility hierarchy, not pixels — the Settings list exists in the hierarchy *underneath* the overlay, so hierarchy asserts pass and taps report COMPLETED while a human sees only Welcome. Every hierarchy-based assert in run 2 (including flows 01–03's passes) must be treated as "present in the hierarchy underneath the overlay", not "visible to the user". Flow 04's `Assertion is false: "Nothing here yet" is visible` is the same trap in reverse.

**Fix (flow):** tap `Skip` after launch, wait until the overlay is gone, then proceed — in every flow.

### S-3 — Below-fold targets never scrolled to (b) FLOW-SCRIPT BUG, P2, flow script

Flows 07, 11, 12, 13, 14, 15 tap rows/items that sit below the fold on the 320×640 emulator screen without scrolling first. The targets exist in source with exactly the text the flows expect — the selectors are correct; the elements are simply not composed (LazyColumn/ScrollView only composes visible items) and Maestro's `tapOn` does not bring them into view (no scroll attempt appears in `maestro.log`; flow 14's header comment "tapOn, which scrolls to its target" is a false assumption).

**Fix (flow):** add a scroll (`scrollUntilVisible` / swipe) before tapping below-fold rows, and dismiss onboarding first so screenshots are honest. After adding dismissal, if a below-fold `tapOn` still fails, investigate Maestro scroll-to-find as a separate issue — do not assume it will work.

### S-4 — Onboarding overlay is touch-transparent (a) REAL APP BUG, P2, app code

The overlay's `Box` (`MainActivity.kt:1546–1553`, `fillMaxSize().background(...)`) has no click/pointer-input handling and does not consume touches: Maestro's taps at bottom-bar coordinates passed through and really did switch the underlying tab — and flow 03 genuinely drove the browser underneath (logcat shows the download hand-off). A real user tapping the covered bottom strip would silently switch tabs behind onboarding. It did not cause any of run 2's failures (it is what let the flows get as far as they did); it is a real defect in its own right.

**Fix (app):** make the overlay touch-modal (consume clicks).

## Per-flow sections

### Flow 04 — Page survives tab switch — FAIL, P1, app (S-1) + flow (S-2)

- **Failure line:** `[Failed] 04 - Page survives tab switch (40s) (Assertion is false: "Nothing here yet" is visible)`
- **Exact failing command:** yaml step 10 / `commands.json` seq 11 — `assertVisible: "Nothing here yet"`, started 14:05:58.288, failed 14:06:15.586 after 17.3 s of retry. (Preceding step: `tapOn "^Downloads$"` completed 14:05:57.988.)
- **What the app showed:** screenshot `step-012-assertCondition-Nothing_here_yet.png` — only the Welcome overlay. The hierarchy at that moment **does** contain the Downloads screen rendered correctly behind it: header `Downloads`, `DOWNLOAD SPEED`, `All`/`Active`/`Done` filters, and the exact text `Nothing here yet.\nTap + to add a link.` at bounds [20,347][300,389] — plus the Welcome nodes. So the bottom-tab switch to Downloads worked; the text was present but covered.
- **Maestro semantics:** `Assertion is false: "X" is visible` means the assert evaluated to false — X was **not** visible. The message describes the assertion, not the state.
- **Root cause:** S-1 onboarding pop-in. **Class (a). Severity P1** — the tab-switch itself worked; the flow's actual goal (page survives the switch *back* to Browser) was never reached, so tab survival is **unproven, not disproven**.
- **Cascade:** own cause, not poisoned. `launchApp clearState: true` completed; this flow's own preconditions succeeded — omnibox tap, `https://example.com` input, Enter, `Example Domain` asserted visible twice (14:05:55), then the Downloads tap succeeded.
- **Logcat:** 0× `FATAL EXCEPTION`; no `Welcome`/`onboard`/`NeoLog` lines — the overlay appearing is silent, a normal composition change, not an error.

### Flow 05 — Omnibox search query — FAIL, P1, app (S-1) + flow (S-2)

- **Failure line:** `[Failed] 05 - Omnibox search query (1m 20s) (Assertion is false: "example+domain" is visible)`
- **Exact failing command:** yaml step 6 / seq 7 — `extendedWaitUntil visible: "example+domain", timeout: 60000`, started 14:06:48.804, failed 14:07:49.419 after 60.6 s. The following `assertVisible "example+domain"` / `"Google"` never ran.
- **What the app showed:** screenshot `step-008-assertCondition-example+domain.png` — only the Welcome overlay. The hierarchy proves **search worked perfectly**: omnibox `EditText` text is `https://www.google.com/search?q=example+domain&sei=eHcRa5iqCK-o0PEPjoSzuA0` (literally contains `example+domain`), WebView title `example domain - Google Search`, Google logo, search box, AI Overview and real results. No Google consent/CAPTCHA wall (the flow's own anticipated risk) — results loaded fine. The assert failed only because the overlay covered the omnibox.
- **Root cause:** S-1. **Class (a). Severity P1** — the query branch of the omnibox resolver is proven working; only the assertion was blocked. This is *not* a flow-script bug: the expected string was correct and present.
- **Cascade:** own cause, not poisoned. Fresh `clearState` launch; omnibox tap (14:06:44), input `example domain`, Enter (14:06:48) all succeeded in this flow.
- **Logcat:** 0× `FATAL EXCEPTION`.

### Flow 06 — Multi-tab switch, back/forward, close — FAIL, P1, app (S-1) + flow (S-2)

- **Failure line:** `[Failed] 06 - Multi-tab switch, back/forward, close (48s) (Element not found: Text matching regex: ^2$)`
- **Exact failing command:** yaml step ~19 / seq 18 — `tapOn text: "^2$"` (**the second** tab-count tap, after switching back to tab 1), started 14:08:36.849, failed 14:08:53.886 after 17.0 s of retry.
- **What the app showed:** screenshot `step-019-tapOnElement-^2$.png` — only the Welcome overlay. Hierarchy shows the browser correctly back on tab 1 (`EditText https://example.com/`, WebView `Example Domain`, Home/Menu present) but **no `2` node at all** — consistent with Maestro's tap lookup only seeing uncovered elements once the overlay is up.
- **What worked before the failure (proves the tab model, not a tab bug):** `example.com` loaded; Menu → `New tab` opened the NTP (placeholder asserted); the **first** `^2$` tap succeeded (14:08:33.771); tapping the `Example Domain` switcher card returned to tab 1 and `Example Domain` asserted visible twice (14:08:36.7–36.8). `TabCountButton` is unconditional in source (`BrowserScreen.kt:321`, always renders `tabCountLabel(state.tabs.size)`), so its disappearance is the overlay, not a missing button.
- **Root cause:** S-1. **Class (a). Severity P1** — switcher round-trip proven working; back/forward/close steps never ran, so they are **unproven, not broken**.
- **Cascade:** own cause, not poisoned. Fresh `clearState` launch; every precondition in this flow succeeded on its own evidence.
- **Logcat:** 0× `FATAL EXCEPTION`.

### Flow 07 — Bookmarks, history, new-tab page — FAIL, P2, flow script (S-3)

- **Failure line:** `[Failed] 07 - Bookmarks, history, new-tab page (39s) (Element not found: Text matching regex: ^Bookmark this page$)`
- **Exact failing command:** step 11 (commands.json seq 10), `- tapOn: {text: "^Bookmark this page$"}`, searched 17.2 s (14:09:29.9→47.2). The preceding step, `- tapOn: {text: "^Menu$"}` (seq 9), COMPLETED.
- **What the app showed:** failure screenshot shows only the Welcome overlay. The failure **hierarchy is authoritative**: the overflow menu IS open, with items New tab, New Incognito tab, Add tab to new group, Bookmarks, History, Clear browsing data, Downloads, Page grabber, Grabber, Page resources — and then the list ends. No "Bookmark this page" anywhere (not even in Maestro's "Skipping invisible child" log lines; "Desktop site" does appear there as invisible).
- **Root cause:** (b) flow-script bug. The item exists in source (`Overlays.kt:135-148`, "Bookmark this page", spec 020) but sits **14th in a ~20-item scrollable menu** (`Column … .verticalScroll(rememberScrollState())`). On the 320×640 emulator screen only the first ~10 items fit; "Bookmark this page" (after Desktop site + Find in page) is below the fold and Maestro cannot see off-screen nodes. A real user can scroll the menu and reach it — the bookmark feature itself is not proven broken. **Fix (flow):** scroll/swipe the menu up before tapping it (or use scroll-into-view). Secondary UX note: a 20-item menu buries bookmark/share below the fold on small screens — polish, not functional.
- **Severity P2. Cascade:** own cause, not poisoned. Preconditions all succeeded in-flow: clearState launch ✓, omnibox + `https://example.com` ✓, "Example Domain" asserted twice ✓, logcat confirms `loadUrl` 14:09:24.79 and `onPageFinished … 1025ms` 14:09:25.85, Menu opened ✓.
- **Logcat:** 0 FATAL; no NeoLog errors; no bookmark lines at all (`toggleBookmarkCurrent` never ran — the tap never happened).

### Flow 08 — Downloads manage (queue, pause, resume, remove) — FAIL, P0, app code (F08)

- **Failure line:** `[Failed] 08 - Downloads manage - queue, pause, resume, remove (1m 49s) (Assertion is false: "pdf.pdf" is visible)`
- **Exact failing command:** step 21 (commands.json seq 20), `extendedWaitUntil: visible "pdf.pdf", timeout 60000` (14:10:50.0→14:11:50.4, full 60 s) — i.e. the wait for the **pdf.pdf download-editor dialog**. The flow died before ever reaching the Downloads list, pause/resume, or remove steps. Maestro semantics verified: "Assertion is false: pdf.pdf is visible" means pdf.pdf was NOT visible — the hierarchy at failure contains no `pdf.pdf` node, and logcat shows no pdf download hand-off.
- **What the app showed:** failure screenshot = Welcome overlay only. Failure hierarchy: URL `https://www.pdf995.com/samples/PDF.pdf` present (tab/omnibox state — note uppercase `PDF.pdf` vs the typed lowercase `pdf.pdf`), bottom nav Browser/Downloads/Settings, Welcome texts; no editor dialog, no PDF content.
- **Preconditions (all succeeded in-flow):** launch ✓; 1MB.zip: `loadUrl` 14:10:21.07, hand-off + editor 14:10:22.6, Start tap ✓ at (261,592), `NeoDM/download: Added: 1MB.zip (ZIP)` 14:10:26.078; Menu ✓; New tab ✓ (`Fulguris: New tab` 14:10:38.48, new WebView created, `WebView onResume: -1`); omnibox + pdf URL + Enter ✓ (`OmniboxBar submit` 14:10:48.9).
- **Root cause — (a) REAL APP BUG, P0:** at 14:10:48.920, `Fulguris: loadUrl: https://www.pdf995.com/samples/PDF.pdf` is immediately followed by **five `W cr_AwContents: Application attempted to call on a destroyed WebView`** warnings. Stack: `WebViewEx.loadUrl` (`WebViewEx.kt:375`) ← `WebPageTab.loadUrl` (`WebPageTab.kt:1782`) ← `FulgurisBrowserHost.openOrLoadUrl` (`FulgurisBrowserHost.kt:3226`) ← `NeoState.openUrl` (`NeoState.kt:2611`) ← `OmniboxBarKt.OmniboxBar$submit` (`OmniboxBar.kt:232`); plus `getUrl` on the destroyed WebView from `WebPageTab.getUrl` (`:675`) ← `toUiTab` (`:4066`) ← `syncTabsToState` (`:4097/4112/4117`). The new tab's WebView was alive at creation (14:10:38.5) but destroyed by submit time (14:10:48.9); the navigation was **silently dropped** — no page load, no `Downloading:` hand-off, no editor. No explicit destroy log line exists in the slice, so whether tab-switch teardown destroyed it or `openOrLoadUrl` targeted the wrong (old) tab's WebView needs code inspection — the proximate cause (loadUrl into a destroyed WebView) is certain.
- **Fix (app):** tab/WebView lifecycle — never `loadUrl`/`getUrl` on a destroyed WebView; ensure the current tab's WebView is alive / recreate it; surface the failure instead of silently dropping navigation.
- **Severity P0** — core browse flow: navigating in a second tab silently does nothing, which also blocks any download started from a non-first tab.
- **Cascade:** own cause, not poisoned. The flow's own 1MB download behaved identically to passing flow 03; the failure is this flow's own new-tab navigation. ClearState launch.
- **Logcat:** 0 FATAL; no NeoLog errors; the destroyed-WebView warnings are the only relevant app logging.

### Flow 09 — Download detail screen — FAIL, P1, app code (F09) + flow hardening

- **Failure line:** `[Failed] 09 - Download detail screen (51s) (Element not found: Text matching regex: ^Downloads$)`
- **Exact failing command:** step 14 (commands.json seq 13), `- tapOn: {text: "^Downloads$"}` (14:12:38.4, 17.3 s search). The preceding `- tapOn: {text: "^Start$"}` (seq 9) reported COMPLETED (14:12:27.5–30.6) — but it did not start the download.
- **What the app showed:** failure screenshot and `screenshot-after-09-download-detail.png` both show the Download editor dialog for 1MB.zip with the **soft keyboard open covering the bottom of the dialog**; the Name field reads **`m1MB.zip`**. Hierarchy: Name `EditText` focused=true, text `m1MB.zip`; `Cancel` [141,562][219,610], `Start` [227,562][296,610]; keyboard digit row at y451–464; no `Downloads` nav visible (dialog covers the screen).
- **Root cause — (a) REAL APP BUG, P1 (timing race):** the dialog auto-focuses the Name field, so the soft keyboard opens and **covers the dialog's own Cancel/Start row** (Start at y562–610 sits inside the keyboard region, ~y390–640). Maestro tapped Start's centre (261,586), but the tap landed on the keyboard and **typed "m" into the focused Name field** (`1MB.zip` → `m1MB.zip`; suggestion strip shows `m | me | my`; Maestro saw "something changed" so it reported COMPLETED). The button was never pressed: the dialog stayed open 26 s later, logcat has **no `Added: 1MB.zip` line** (vs flows 03/08 where `Added` follows the Start tap), no download started, and `^Downloads$` doesn't exist while the dialog is up. The race is proven by comparison: the identical tap worked in flow 03 (editor 14:04:59.100 → tap 14:05:01.467) and flow 08 (editor 14:10:22.623 → tap 14:10:24.482) when the keyboard hadn't opened yet; in 09 the keyboard was up by tap time (editor 14:12:24.871 → tap 14:12:27.546). (Exact key identification is inferred from the `m` insertion + suggestions — letter keys aren't text nodes in the hierarchy dump.) Note: this flow never tested the detail screen at all — Host / 1.0 MiB / Back asserts never ran.
- **Fix (app, primary):** don't auto-focus Name / don't pop the keyboard on open, or make the dialog resize/scroll above the IME. **Fix (flow, hardening):** dismiss keyboard before tapping Start. UI symptoms of this same bug: Name field showing "m1MB.zip" (wrong filename that would be saved as-is) and the Start button invisible while the keyboard is open — counted here once, not as separate bugs.
- **Severity P1** — download start from the editor is flaky/blocked whenever the keyboard wins the race; a real user can dismiss the keyboard, so not P0, but the dialog as-presented hides its own primary action.
- **Cascade:** own cause, not poisoned. All in-flow preconditions succeeded (launch, omnibox, 1MB URL, editor appeared); the failure is the in-flow Start tap missing.
- **Logcat:** 0 FATAL; no NeoLog errors; last app lines are the 14:12:24.87 editor hand-off — nothing after the Start tap, consistent with the tap never reaching the button.

### Flow 10 — Sniffer detects embedded video — FAIL, P1, app code (F10)

- **Failure line:** `[Failed] 10 - Sniffer detects embedded video (2m 24s) (Assertion is false: "mov_bbb.mp4" is visible)` — `10-sniffer.xml`, time 143.7 s.
- **Exact failing step:** YAML step 6 / Maestro seq 7 — `extendedWaitUntil: visible: "mov_bbb.mp4", timeout: 120000`. It ran 14:13:34 → 14:15:35 (121 s) and expired. The `assertVisible` after it and all Grabber steps never ran. Preconditions all passed in-flow: `launchApp` (clearState) ✓, tap omnibox ✓, `inputText` w3schools URL ✓, `pressKey enter` ✓.
- **What the app actually showed:** the failing-step screenshot shows only the Welcome dialog. But the step-008 hierarchy dump proves the page itself loaded underneath: WebView node with `HTML Video`, `HTML <video> Element`, omnibox URL `https://www.w3schools.com/html/html5_video.asp`, bottom bar intact. **No `mov_bbb.mp4` text anywhere in the hierarchy, and no `Media found` fallback either** — i.e. the capture notification was never composed. Semantics note: the message means the text *never became* visible during the 120 s wait, not that it was visible.
- **Logcat (`logcat-10-sniffer.txt`):** 0 `FATAL EXCEPTION`; the 11 `AndroidRuntime` lines are system `am`/`input` VM start/stop noise, not the app. App pid 12062 has 478 lines, no app errors (only Chromium Crashpad-dir and greylist noise). `mov_bbb.mp4` appears 8× — all Fulguris `shouldInterceptRequest - Resource` / `onLoadResource` at 14:13:36–39: **the WebView demonstrably fetched the mp4 four times**. There is **zero app-side sniffer/capture logging** (no `NeoLog`, no sniffer tag), so the exact break point in the chain cannot be isolated from this run.
- **Root cause — (a) REAL APP BUG, P1.** The detection chain in code looks complete (`WebPageClient.shouldInterceptRequest` → pipeline → `host.onPageResource` → `MediaSniffer.observeRecord`/`observe` → `onCaptured` → `refreshDetectedMedia()` → `NeoState.updateDetectedMedia` → `captureNotificationVisible` → `CaptureNotification` with label `fileNameOf(...)`), and the per-site gate defaults to allow (`DomainSettings.getCaptureResources()` returns `true`), yet for a plain `<video>` mp4 the WebView fetched, **no capture ever surfaced in 121 s** and the notification (which has no auto-dismiss timer — `captureDismissed` is only set by the X tap) was still absent at failure. Secondary flow fragility: the assert can only be satisfied by the notification — the page's own `mov_bbb.mp4` `<code>` text is not exposed in the WebView accessibility tree — but the notification is the designed signal and it never appeared, so the app side owns this. Unresolved from evidence: whether the pipeline answered the mp4 before `onPageResource`, the observe path gated it out, or the refresh/notification state never updated — needs sniffer logging to distinguish.
- **Fix (app):** sniffer capture → notification chain; add capture logging so the next run can pinpoint the link. **Severity P1** — feature broken (Batch F / 1DM-parity sniffer entry); core browse/download proven working by flows 02/03.
- **Cascade:** own cause, not poisoned — fresh clearState launch, own preconditions passed, page loaded in-flow.

### Flow 11 — Scheduler screen composes, enable a window — FAIL, P2, flow script (S-3)

- **Failure line:** `[Failed] 11 - Scheduler screen composes, enable a window (29s) (Element not found: Text matching regex: ^Queues & schedule$)` — `11-scheduler.xml`, time 29.3 s.
- **Exact failing step:** YAML step 6 / Maestro seq 7 — `tapOn: {text: "^Queues & schedule$"}`. Retried 16.7 s (14:16:03 → 14:16:20) and failed. Preconditions passed in-flow: `launchApp` ✓, tap `^Settings$` ✓ (6.4 s, hierarchy changed), `extendedWaitUntil` + `assertVisible: "DOWNLOADS"` ✓✓.
- **What the app actually showed:** failing-step screenshot is only the Welcome dialog. The step-008 hierarchy shows the Settings screen composed underneath in a scrollable `ScrollView` (bounds [0,46][320,568], viewport 320×640): visible rows are `Mobile data`, `DOWNLOADS` header (y327), `Connections per file` (366), `Speed limit` (416), `Pause on mobile data` (465), `Resume after reboot` (547–568, clipped at the bottom edge). **`Queues & schedule` is not in the hierarchy at all.**
- **Root cause — (b) FLOW-SCRIPT BUG, app is fine.** The row exists in source: `SettingsScreen.kt:141` (`LinkRow("Queues & schedule", …)`), in the DOWNLOADS section **after** `Resume after reboot`, `Clipboard capture`, `Pause on battery saver`, `Blocked download notice` — i.e. below the fold on this viewport. The flow never scrolls: `maestro.log` contains **no scroll attempt** for the tap (only `scrollable=false` in the tap log line), and the YAML has no `scroll`/`scrollUntilVisible` step before tapping a below-fold row. The Settings list is scrollable (`verticalScroll`), the row is reachable — the script just never brings it into view. Corroboration: flow 14 passes asserts on the on-screen rows then fails on this exact same tap; flow 13 fails on `^Download folder$` (the very next row after it) and flow 15 on `^Keep downloads running$` (RELIABILITY section, further down) — same below-fold pattern.
- **Fix (flow):** add a scroll (e.g. `scrollUntilVisible`) before tapping below-fold Settings rows, and dismiss onboarding (`Skip`) first so screenshots are honest. **Severity P2.** The Scheduler screen itself was never reached, so it is **unverified, not broken**.
- **Cascade:** own cause, not poisoned — logcat shows `Force stopping com.dreamsofts.neodm … clear data` at 14:15:52, fresh launch, own preconditions passed in-flow.
- **Logcat:** 0 `FATAL EXCEPTION`; 6 `AndroidRuntime` lines are system noise. Only app "errors" are the expected fresh-install `SESSIONS FileNotFoundException` at startup (no saved sessions after clear data) — benign. **Zero lines mention Queues/Scheduler/navigation: the target screen never composed.**

### Flow 12 — Queues screen composes, create a queue — FAIL, P2, flow script (S-3)

- **Failure line:** `[Failed] 12 - Queues screen composes, create a queue (29s) (Element not found: Text matching regex: ^Queues & schedule$)` — `12-queues.xml`, time 29.1 s.
- **Exact failing step:** identical to flow 11 — YAML step 6 / Maestro seq 7, `tapOn: {text: "^Queues & schedule$"}`, retried 16.9 s and failed. Preconditions passed in-flow: `launchApp` ✓, tap `^Settings$` ✓, `DOWNLOADS` wait + assert ✓✓. The `New queue` dialog, `Save`, and `E2E Test Queue` steps never ran.
- **What the app actually showed:** failing-step screenshot is only the Welcome dialog. The step-008 hierarchy is **byte-identical in content and bounds to flow 11's** (same visible rows, same `Resume after reboot` clipped at y=568, same ScrollView): `Queues & schedule` absent, below the fold.
- **Root cause — (b) FLOW-SCRIPT BUG, same as flow 11.** Same row, same below-fold position (`SettingsScreen.kt:141`), same missing scroll step, same no-scroll retry in `maestro.log`. Not an app bug: the Queues route (`MainActivity.handleNeoItemClick: "Queues & schedule" -> Queues.route`) and the row both exist; the tap simply never reached a visible element.
- **Fix (flow):** same scroll + dismiss-onboarding fix as 11. **Severity P2.** The Queues screen and queue creation are **unverified, not broken** — never composed in this run.
- **Cascade:** own cause, not poisoned — and specifically **not poisoned by flow 11**: each flow launches fresh with clearState (logcat: force-stop + clear data at 14:16:36), and both fail at the *identical shared step* with identical hierarchies. Shared root cause, not a cascade. (Flow 14 failing at the same tap independently confirms the shared step.)
- **Logcat:** 0 `FATAL EXCEPTION`; same benign fresh-install `SESSIONS FileNotFoundException` at startup; zero Queues/Scheduler/navigation lines — target screen never composed.

### Flow 13 — Storage screen composes (empty state) — FAIL, P2, flow script (S-1 + S-3)

- **Failure line:** `[Failed] 13 - Storage screen composes (empty state) (29s) (Element not found: Text matching regex: ^Download folder$)` — XML time 29.278 s.
- **Exact failing command:** yaml step 6 / `commands.json` seq 7 / Maestro step-008: `tapOn: text: "^Download folder$"`, FAILED after 16,901 ms. Preconditions all COMPLETED in its own run: `launchApp` (clearState, 2,262 ms) → `waitForAnimationToEnd` → `tapOn "^Settings$"` (6,305 ms) → `extendedWaitUntil visible "DOWNLOADS"` (143 ms) → `assertVisible "DOWNLOADS"` (246 ms).
- **What the app showed:** Welcome onboarding only (screenshot `step-008-tapOnElement-^Download_folder$.png` + `screenshot-after-13-storage.png`). The Storage screen never composed — target text "Download folder" is absent from the failure-time hierarchy.
- **Root cause — (b) FLOW-SCRIPT BUG.** The flow never dismisses first-run onboarding; the "Download folder" row is the 9th DOWNLOADS row, below the fold and uncomposed. The app is fine: the row exists verbatim in source (`SettingsScreen.kt:143`), and no Storage-screen behaviour was ever exercised, so no verdict on the Storage screen itself either way.
- **Fix (flow):** tap "Skip" (or Next through onboarding) after launch, wait until the overlay is gone, then scroll to the row before tapping. **Severity P2.**
- **Cascade:** own cause, not poisoned. Own preconditions green; identical failure mode independently reproduced in flows 11, 12, 14, 15.
- **Logcat:** 0× `FATAL EXCEPTION`; only `AndroidRuntime` shell `am`-command lines; no `NeoLog` errors; no onboarding-related lines.

### Flow 14 — Settings list composes, three sub-screens — FAIL, P2, flow script (S-1 + S-3)

- **Failure line:** `[Failed] 14 - Settings list composes, three sub-screens (29s) (Element not found: Text matching regex: ^Queues & schedule$)` — XML time 29.097 s.
- **Exact failing command:** yaml step 10 / `commands.json` seq 11 / Maestro step-012: `tapOn: text: "^Queues & schedule$"` (first sub-screen tap), FAILED after 15,995 ms. Preconditions all COMPLETED: launch (2,373 ms) → wait → `tapOn "^Settings$"` (6,197 ms) → `DOWNLOADS` wait + asserts `Mobile data`, `DOWNLOADS`, `Connections per file`, `Speed limit`, `Pause on mobile data` (all ~175–227 ms — hierarchy asserts, all pass vacuously under the overlay).
- **What the app showed:** Welcome onboarding only (screenshot `step-012-tapOnElement-^Queues_&_schedule$.png`). No Queues screen, no sub-screen reached.
- **Root cause — (b) FLOW-SCRIPT BUG.** Same shared cause: onboarding never dismissed; "Queues & schedule" is the 8th DOWNLOADS row, below the fold, absent from the failure-time hierarchy. Selector is correct per source (`SettingsScreen.kt:141`).
- **Fix (flow):** dismiss onboarding first, then scroll to the row. **Severity P2.**
- **Cascade:** own cause, not poisoned. Own preconditions green; it fails at its first below-fold tap, before any sub-screen is attempted.
- **Logcat:** 0× `FATAL EXCEPTION`; no relevant app logging.

### Flow 15 — Help and Diagnostics compose, Debug logs export — FAIL, P2, flow script (S-1 + S-3)

- **Failure line:** `[Failed] 15 - Help and Diagnostics compose, Debug logs export (29s) (Element not found: Text matching regex: ^Keep downloads running$)` — XML time 29.344 s.
- **Exact failing command:** yaml step 6 / `commands.json` seq 7 / Maestro step-008: `tapOn: text: "^Keep downloads running$"`, FAILED after 16,885 ms. Preconditions all COMPLETED: launch (2,402 ms) → wait → `tapOn "^Settings$"` (6,328 ms) → `DOWNLOADS` wait + assert.
- **What the app showed:** Welcome onboarding only (screenshot `step-008-tapOnElement-^Keep_downloads_running$.png`). Neither Help nor Diagnostics nor Debug-logs was reached; the "Save .txt" export was never attempted.
- **Root cause — (b) FLOW-SCRIPT BUG.** Same shared cause: onboarding never dismissed; "Keep downloads running" (`SettingsScreen.kt:234`) sits in a later section, furthest below the fold of the three, absent from the failure-time hierarchy. Selector is correct per source.
- **Fix (flow):** dismiss onboarding first, then scroll to the row. **Severity P2.**
- **Cascade:** own cause, not poisoned. Own preconditions green; fails at its first below-fold tap.
- **Logcat:** 0× `FATAL EXCEPTION`; no relevant app logging.

## UI/UX defects (owner order 2026-12-03 19:42 PKT — every screenshot reviewed as the owner would)

31 screenshots reviewed (launch.png + 15 `screenshot-after-*` + 15 Maestro step shots), 320×640 viewport. **14 of 16 second-half shots and all 15 first-half shots show ONLY the Welcome onboarding** — no visual verdict is possible from this run on the Downloads list, sniffer, Scheduler, Queues, Storage, Settings, or Help/Diagnostics screens (never visible in any shot). Only shot 09 shows real app UI (the Download editor dialog).

- **UI-1 + UI-2 — merged into F09 (not separate bugs):** `screenshot-after-09-download-detail.png` shows the Name field reading "m1MB.zip" (stray "m", P1 symptom) and the Start button hidden behind the open keyboard (P2 symptom) — both are the visible symptoms of the F09 keyboard race; see flow 09 above. Confirmed with a 2× zoomed crop, not guessed.
- **UI-3 — Onboarding page 1 is sparse/unfinished, P2, app UI code:** in all 29 onboarding shots, content occupies only the top third (~40% down); the bottom ~55–60% is empty cream with no illustration, no step/page indicator, although "Next" implies further pages. The screen looks sparse/unfinished on the 320×640 viewport. Fix: app UI code.
- **Clean otherwise:** onboarding title, both body paragraphs, "Skip" (bottom-left) and the orange "Next" pill (bottom-right) are fully visible, unclipped, correctly aligned in every shot; status bar fine. The shot-09 dialog is otherwise clean: title/subtitle, Folder chips (Auto/Download/Video/Music/Documents/Pictures + "Choose folder…") wrap neatly with no overlap, "Hidden" toggle aligns correctly at the right, nothing else clipped.
- **Non-defect:** the system keyboard's top-right number label "0" (above the "p" key) is half-cut at the right screen edge in shot 09 — that is the keyboard's own rendering at 320px width, not app UI; no app fix assigned.
- **Too blurry/small to judge:** none for the onboarding itself or the dialog. Real app UI for flows 01–08, 10–15 is unjudgeable in this run (hidden behind the overlay).

## Cascade verdict

**No cascade.** Every failed flow was verified against its own evidence to fail on its own cause: each launches fresh with `clearState` (logcat shows force-stop + clear data per flow) and passes its own preconditions before failing at its own step. What looks like a cascade is two **shared defects** hitting independent flows: S-1 (onboarding pop-in, flows 04–06 directly, compounding 11–15) and S-3 (below-fold rows never scrolled to, flows 07, 11–15). Flow 12 is specifically not poisoned by flow 11 (identical failure, fresh launches, byte-identical hierarchies). Flows 08, 09, 10 each have a distinct, independent app bug.

## Unproven, not broken (never reached in run 2 — needs re-running after the fixes)

- Tab survival (04's goal — switch back to Browser with the page intact).
- Back/forward/close (06 — steps never ran).
- Bookmarks/history screens (07 — menu item exists in source; feature itself unproven).
- Downloads pause/resume/remove (08 — died before reaching the list).
- Download detail screen (09 — Host / 1.0 MiB / Back asserts never ran).
- Sniffer Grabber UI (10 — notification never appeared).
- Scheduler screen (11), Queues screen + queue creation (12), Storage screen (13), Settings sub-screens (14), Help/Diagnostics + Debug-logs export (15).

## Evidence paths

- Results: `~/workspace/e2e-run2/results.txt`
- Console logs + JUnit XMLs: `~/workspace/e2e-run2/maestro/*.console.log`, `*.xml` (XMLs carry no failure detail — console logs are authoritative)
- Per-flow Maestro records: `~/workspace/e2e-run2/maestro/2026-12-03_14*/` (`commands.json`, `logs/maestro.log`, `screen-hierarchy/`, `screenshots/`)
- Screenshots: `~/workspace/e2e-run2/launch.png`, `screenshot-after-*.png`, Maestro step shots
- Logcat: `~/workspace/e2e-run2/logcat.txt` (8.9 MB, full run), `logcat-stage1.txt`, `logcat-<flow>.txt` per-flow slices
- Flow definitions: `~/workspace/project-neo/.maestro/01–15-*.yaml`, `config.yaml`

## Next steps (for the parent — fix batch assignment)

Per the owner rule (full testing → all bugs → fix in one batch → rebuild → re-test):

1. **Dev team (app code, one batch):** S-1 (gate onboarding before first composition), S-4 (make overlay touch-modal), F08 P0 (destroyed-WebView navigation), F09 P1 (editor keyboard race), F10 P1 (sniffer chain + add capture logging), UI-3 P2 (onboarding sparse layout).
2. **Emulator team (flow scripts, same batch):** S-2 (tap Skip after launch in every flow), S-3 (scroll/swipe to below-fold targets before tapping — Settings rows, overflow-menu items), F09 hardening (dismiss keyboard before tapping Start).
3. **Re-run** the full E2E suite (15 flows) after the batch; the unproven list above is the re-run's coverage check.
4. **Hardening rule (owner, 2026-12-03 19:40 PKT):** once a run is zero-bug, make emulator testing HARDER — vary the flows in different ways (different orders, paths, inputs, edge cases, repeats, back-navigation, interruptions) so no bug of any kind remains; full-app testing always.
5. **UI/UX hunting (owner, 2026-12-03 19:42 PKT):** every run also hunts UI/UX bugs in the screenshots — overlap, glitches, gaps, spacing, clipped text, anything that looks wrong — fixed alongside the functional bugs.

## Fix batch (Dev team, 2026-12-03) — sources & alignment

Owner rule (2026-12-03 19:59 PKT): fix only after research — 1DM first; if a fix is not in 1DM, research the internet (official docs / source-backed answers only); UI/UX fixes also researched on the internet. Fallback chain per fix, in order: (1) 1DM source/logic, (2) internet, (3) for UI: Uiverse / React Bits / Mobbin + Compose UI libraries skill + UI/UX Pro Max + Hallmark gates. Clean-room throughout: 1DM logic understood and reimplemented in our own code, never copy-pasted. A fix with no recorded source is not done — every fix below names its source.

### F08 — destroyed-WebView navigation (P0)

- **Fix:** `fulguris-core/.../view/WebPageTab.kt` — `url` getter never touches a destroyed view (falls back to `iTargetUrl`); `loadUrl` calls new `ensureLiveWebView()` first, which rebuilds a missing/destroyed view (`createWebView()` + `initializeContent(latentTabInitializer)` when frozen) and, on rebuild failure, sets `isLoading = false` and surfaces a toast ("Could not open the page — the tab could not be restored") instead of a silent no-op. `fulguris-core/.../view/WebViewEx.kt` — `destroy()` sets `isDestroyedView`; both `loadUrl` overrides log and return on a destroyed view. `app/.../neo/FulgurisBrowserHost.kt` — `unregisterView` destroys a view only when it is live for NO tab (the renderer-crash stale-view path is preserved). `app/.../neo/FulgurisBrowserPage.kt` — removed the harmful `DisposableEffect(tabId, generation)` that unregistered whatever view was current at dispose time (on a tab switch it destroyed the NEW tab's live WebView); `AndroidView onRelease` already unregisters exactly the owned view.
- **Root cause (proven):** the dispose effect, not `openOrLoadUrl` targeting the wrong tab. Evidence fits: no destroy log exists because `unregisterView` called platform `view.destroy()` directly inside `runCatching` with no log; flow 06's round-trip "worked" because NTP is Compose and tab 1's view was intact; flow 03 single-tab worked (no switch → no dispose).
- **1DM source consulted:** `~/workspace/research_notes/1dm/FEATURE_MAP.md` §12 Tabs (line 365) + §13 Renderer crash — onRenderProcessGone (line 383); decompiled `acr/browser/lightning/view/LightningView.java` — `destroyRendererWebView` (line 1163), `loadUrl` (line 1927, smali: `if (mWebView == null) return;`), `reinitWebViewOnCrash` (line 2260); `LightningWebClient.java` — `onRenderProcessGone`.
- **Alignment verdict: ALIGNS, no rework.** 1DM destroys a view only when it IS the tab's current view in the renderer-gone path, and a gone view that is NOT the tab's current view is destroyed silently with `return true` — the same principle as the `unregisterView` guard. **Deliberate divergence, recorded:** 1DM silently returns on a null view and does NOT recreate (`reinitWebViewOnCrash` only re-runs `initWebView` on a crash); NeoDM's `ensureLiveWebView` goes further (rebuild + toast) because run 2 proved a NeoDM tab CAN be left view-less by our Compose disposal layer — a state 1DM's architecture (all tab WebViews kept alive in a container; switching tabs never destroys background views; `isLazyLoad` only for restored tabs) cannot reach. 1DM has no equivalent of our Compose-disposal destroy.
- **Test:** `DestroyedWebViewTabTest` (fulguris-core, Robolectric, `TabFailureHandlingTest.kt`) — 4 tests: `loadUrl` on a destroyed view rebuilds and loads; `url` getter on a destroyed view returns the target; `url` getter on a view-less tab returns the target; failed rebuild surfaces the "could not be restored" message.

### S-1 — onboarding pop-in (P1)

- **Fix:** `app/.../MainActivity.kt` — `onCreate` keeps the system splash up until the onboarding gate resolves: `installSplashScreen()` + `splashScreen.setKeepOnScreenCondition { !onboardingGateResolved }`, where the flag is flipped by a Main-scope coroutine the moment `onboardingStore.onboardingCompleted.first()` emits. App UI composes underneath meanwhile, so when the splash lifts the user sees onboarding (fresh) or the app (returning) — never live UI first. No Compose splash, no delayed composition (reworked from the first draft, which held a Compose loading screen until the value arrived — the official pattern is strictly better: the browser host warms up under the splash).
- **1DM source consulted:** none exists. `FEATURE_MAP.md` grep for onboard/first-run/welcome/intro → NO equivalent section. Decompiled-tree grep (`firstlaunch|first_launch|isfirstrun|first_run|onboarding|showcase|tapTarget|welcome_screen|intro_screen`) over `~/workspace/research_notes/1dm/decompiled/classes-dex/sources/acr/browser/lightning/` → **no hits**. 1DM has no first-run/onboarding flow; fixed from first principles + Android docs.
- **Internet source:** Android Developers, "Splash screens" — "If you need to load a small amount of data, such as loading in-app settings from a local disk asynchronously, use `setKeepOnScreenCondition` to keep the splash screen on-screen until the data is ready" — https://developer.android.com/develop/ui/views/launch/splash-screen?hl=en — taken: the keep-on-screen condition pattern, verbatim in structure.
- **Test:** none added — launch-time behaviour; `MainActivity` is too heavy for a meaningful Robolectric launch test, and store-level coverage already exists (`OnboardingTest`). Verified by code inspection + the next E2E run (flows 04–06, 11–15 must never show live UI before onboarding). Honest scope, not fabricated coverage.

### S-4 — onboarding overlay touch-transparent (P2)

- **Fix:** `app/.../MainActivity.kt` — the onboarding overlay `Box` now has `.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { /* consume */ }`. Child buttons still receive taps first (child-first hit testing); taps on the empty overlay area are consumed instead of passing through to the bottom bar. The app-lock overlay was left unchanged (same shape, out of scope — follow-up, not this batch).
- **1DM source consulted:** none exists (same grep as S-1 — no first-run/onboarding flow in 1DM).
- **Internet source:** Compose input modifiers consume events by default — "`clickable` consumes `ACTION_UP` to trigger clicks, ensuring a single tap doesn't also trigger a parent's drag"; "Tapping… the `clickable` modifier consumes the event, blocking propagation" — https://www.w3tutorials.net/blog/can-jetpack-compose-input-modifiers-be-prevented-from-consuming-input-events/ (§3–§4) — taken: a no-op `clickable` on the overlay `Box` as the touch swallow.
- **Test:** none added — the overlay is inline in `MainActivity`, not extractable for a compose test without a refactor; verified by code inspection + the next E2E run (flow 04's bottom-bar tap must not switch tabs through the overlay).

### F09 — editor auto-focus / keyboard covers Start (P1)

- **Fix:** `app/.../DownloadEditorDialog.kt` — the content `Column` is now `verticalScroll(rememberScrollState()).focusRequester(editorFocus).focusable()` with `LaunchedEffect(Unit) { editorFocus.requestFocus() }`: the non-input container takes the initial focus (first in traversal order, plus the effect as a backstop), so the Name field never auto-focuses and the keyboard stays closed until the user taps a field. Content stays scrollable, so a long editor still reaches every field when the keyboard IS open (user-tapped). No `DialogProperties` / `dismissOnBackPress` change — the dialog stays dismissable on BACK.
- **1DM source consulted:** `FEATURE_MAP.md` §9 Download hand-off (line 292), esp. §9.3 The editor — `showAddDialog(DownloadInfo, isOverlay, TorrentInfo, Prepared)` (line 314); decompiled `acr/browser/lightning/view/IDMDownloadListener.java` — `requestFocusName()` calls (lines 190, 541, 837) are in sub-dialog dismiss callbacks (focus returns to Name after a child dialog closes), NEVER on editor open; `FileNameView.java` — `requestFocusName()` (line 102) is just `nameView.requestFocus()`; §9.3's "on cancel → …" implies a cancel/dismiss path exists (dialog dismissable).
- **Alignment verdict: ALIGNS, no rework.** 1DM does NOT auto-focus/pop the keyboard on editor open, and its dialog IS dismissable.
- **Internet source:** Android Developers, "Programmatically request focus" — initial focus is placed only by an explicit `FocusRequester` + `LaunchedEffect(Unit)` ("To place initial focus on a specific component when a screen first appears, trigger `requestFocus()` inside a `LaunchedEffect(Unit)`") — https://developer.android.com/develop/ui/compose/touch-input/focus/request-focus?authuser=1 — taken: focus is explicitly requested on the non-input container, never on the Name field.
- **Coordination decision (b): the Emulator team's `hideKeyboard` (BACK) steps MUST be removed from flows 03/08/09.** With no auto-focus the keyboard never opens on editor open, so the BACK step is unnecessary AND harmful (BACK with no keyboard open dismisses the AlertDialog via `onDismissRequest = { state.closeDownloadEditor() }`, and the following Start tap fails). Option (a) — making the editor non-dismissable on BACK — was rejected: it would degrade real-user UX (BACK-to-dismiss) just to accommodate a flow step that exists only to work around the bug being fixed. 1DM's dismissable editor supports (b).
- **Test:** `DownloadEditorFocusTest` (`app/src/test/.../DownloadEditorFocusTest.kt`, Robolectric + `createComposeRule`) — 1 test: editor opens with Name unfocused, Start and Cancel displayed.

### F10 — sniffer capture never surfaces (P1)

- **Fix (chain + logging):** (1) `fulguris-core/.../view/WebPageClient.kt` — `shouldInterceptRequest` logs, for media-classifiable URLs only, the pipeline answer ("passed through" / "answered") and reaching `host.onPageResource` (`FulgurisLog.i`, URL without query/fragment). (2) `app/.../neo/FulgurisBrowserHost.kt` — `onPageResource` logs the intercept (record found?, blocked?, main-frame?) and the observe result (captured?, alreadySeen?) via `NeoLog.i` (URL sanitized); `refreshDetectedMedia()` logs the media count + `notificationVisible`. (3) `feature-browser/.../browser/MediaSniffer.kt` — `addCapturedLink` logs one line per NEW capture (`FulgurisLog.i`). One line per link, no per-byte spam. (4) `onCaptured` now posts `refreshDetectedMedia()` to `hostScope` (Main) instead of calling it directly on the WebView network thread — the old direct call mutated Compose snapshot state off-main, while the same write in `onPageResource` is already posted to `hostScope` with an audit note saying it belongs on main.
- **1DM source consulted:** `FEATURE_MAP.md` §2 Request pipeline — `shouldInterceptRequest` (line 80), §5 Media detection — `JSInterface.handleM3u8Url` + intercept records (line 205), §6 Grabber + `PageResourceList` (line 227); `DECOMPILE.md` §2 step 14 + §2.1 ("If networkResponse != null: if NOT localhost-processed → `mLightningView.addResource(networkResponse)`"; "There is NO separate 'sniffer' that scans the page. Every intercepted request becomes an `i.m70` resource record via `addResource`, stored per-tab in `LightningView.resourceList`. The Grabber / PageResourceList screens read that list.").
- **Alignment verdict: model ALIGNS; our extra hops are NeoDM-only.** In 1DM a plain `<video>` mp4 is captured via the intercept record → per-tab resource list → Grabber; no 1DM-model gate would swallow it (a record is added for every non-localhost response; the per-site gate defaults true). NeoDM's Batch F design unifies intercept records into CapturedLinks → media sheet/notification — the extra hops after the record (`observeRecord` → store, refresh → `NeoState.detectedMedia`, `captureNotificationVisible` gate requiring `pageUrl != null && !captureDismissed`) are NeoDM-only and each can swallow. **Honest status: the exact run-2 break point was NOT isolated by static inspection — the chain is wired in code and the per-site gate defaults allow. The per-link logging IS the diagnostic: run 3's logcat will show exactly which link drops the mp4.** The main-thread refresh is a genuine fragility found by inspection (see internet source below), not a proven root cause — it is recorded as hardening, not as "the fix".
- **Internet source (off-main snapshot write):** Compose snapshot-state threading — background-thread mutation is fragile in practice ("When you modify a `mutableStateOf` value from a background thread without proper synchronization, Compose throws a `SnapshotStateException` with the message 'Snapshot state modification from unexpected thread'… Always use `Dispatchers.Main` when writing to Compose state") — https://bugspulse.com/blog/android-jetpack-compose-debugging-crashes ; the snapshot internals (versioned records, atomic apply) — https://blog.michaelsam94.com/compose-snapshot-state-internals/ — taken: post the `onCaptured` refresh to Main, matching the existing audit note in `onPageResource`.
- **Test:** `MediaSnifferTest.flow10RecordCapturesMovBbbAndFiresOnCaptured` (feature-browser, pure JVM) — 1 test: the exact flow-10 record (`mov_bbb.mp4`, GET, non-main-frame, page `https://www.w3schools.com/html/html5_video.asp`) captures as VIDEO/INTERCEPT and fires `onCaptured` exactly once; a repeat fetch does not fire again.

### UI-3 — onboarding page 1 sparse (P2)

- **Fix:** `feature-downloads/.../downloads/ui/OnboardingScreen.kt` — restructured to the standard value-carousel slide pattern, applied to all four steps (copy and behaviour unchanged): a hero zone (`weight(1f)`, centred) with the step's library icon in a token-tinted circle; headline + body centred; a pager-dot indicator (active dot a 22dp-wide orange pill, the rest 7dp dots) plus a "Step X of 4" count; Skip / Next pinned at the bottom. No illustration asset invented: the hero is a Material icon (library component), not a drawn illustration.
- **1DM source consulted:** no equivalent expected and none exists — the UI stays ours per the owner; fixed from the design law + first principles + internet research (below).
- **Internet sources:** (1) Appetite UI, "Mobile onboarding screen patterns" — patterns read on Mobbin: "Value carousel with skip… Welcome: one slide, three pager dots, Get started and Skip for now" (Klima 6-screen flow) — https://www.appetiteui.com/blog/mobile-onboarding-screen-patterns — taken: pager dots + Get started / Skip as the standard carousel chrome. (2) "Mobile Onboarding Screens" snippet — "each pitching one feature with an illustration, a headline, and a line of copy, with progress dots and a skip option"; slide centred, art above the headline, active dot 22px wide — https://webdevpuneet.com/ui-snippets/mobile-onboarding/ — taken: the centred slide structure + the wide-active-dot treatment. (3) xiry, "How to Design Better Onboarding" — "Offer progress indicators — for long flows, show progress bars or step counters"; "Use visual cues — people process visuals faster than text; use icons, images, animations to reduce cognitive load" — https://xiry.app/resources/how-to-design-better-onboarding — taken: dots + step count + icon as the visual cue.
- **Library check (Compose UI libraries skill):** the hero icons are `material-icons-core` (`Icons.Filled.Home / Notifications / Lock / CheckCircle`) — verified present in the installed AAR (`material-icons-core-android 1.7.8`, 58 filled icons; `Download`/`Shield` are NOT in core, so they were not used). No new dependency. Theme tokens only (`MaterialTheme.colorScheme.primary` for the active dot/badge tint) — no raw hex in the screen; decorative icon has `contentDescription = null` (Hallmark floor: no emoji as icon, no invented metric); touch targets unchanged (UI/UX Pro Max: dots are indicators, not controls).
- **Test:** none added — layout balance; verified by the next E2E run's screenshots (the onboarding shots are the verdict).

## Verification (Dev team, 2026-12-03)

- `:app:assembleDebug`: **BUILD SUCCESSFUL** — re-run on the final tree (after the `FulgurisLog` hardening below) in `/tmp/e2e-run2-fix-assemble2.log`; first run also green in 8m 28s (`/tmp/e2e-run2-fix-assemble.log`).
- Scoped tests (counts parsed from JUnit XML with ElementTree, never regex; XML freshness by mtime; fresh log per run):
  - fulguris-core `TabFailureHandlingTest.kt` (5 classes, `/tmp/e2e-run2-fix-test-core.log`): **15/15 pass, 0 failures/errors/skipped** — `DestroyedWebViewTabTest` 4/4 (new F08 tests), `PhoneFailureThawAndLoadTest` 3/3, `TabCreateFailureTest` 4/4, `WebPageTabRenderProcessGoneTest` 3/3, `DeleteSavedTabsTest` 1/1.
  - fulguris-core `WebViewCallbackGuardTest` (`/tmp/e2e-run2-fix-test-guard-sniffer.log`): **13/13 pass**.
  - feature-browser `MediaSnifferTest` (`/tmp/e2e-run2-fix-test-sniffer2.log`): **47/47 pass** — 46 pre-existing + 1 new F10 test (`flow10RecordCapturesMovBbbAndFiresOnCaptured`).
  - :app `DownloadEditorFocusTest` (`/tmp/e2e-run2-fix-test-app2.log`): **1/1 pass** (new F09 test).
  - **No test deleted, weakened, or skipped.** Two failures were found and fixed during verification, both in the new work (not in pre-existing tests): (1) the F10 capture log in `MediaSniffer.addCapturedLink` called `FulgurisLog.i`, whose `android.util.Log` call throws `RuntimeException` (stub) under plain-JVM unit tests — 13 `MediaSnifferTest` cases failed. Fixed by making `FulgurisLog` stub-safe (`fulguris-core/.../utils/FulgurisLog.kt`: every `Log.*` call wrapped in `runCatching` — a logger must never throw; on a device the calls never throw, the guard only bites under test stubs). (2) The F09 test's `onNodeWithText("Download")` matched 2 nodes (title + default folder chip) — the test selector was ambiguous, not the fix; the test now asserts on Start/Cancel display + Name unfocused.
- Full proof is the next E2E run after the parent pushes — local tests prove the guards and the logging paths, not the emulator flows.
