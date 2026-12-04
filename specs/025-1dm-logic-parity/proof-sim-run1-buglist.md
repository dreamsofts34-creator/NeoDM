# Sim E2E Run 1 — Bug List (diagnosis, no fixes applied)

- **Run:** 47320937859, workflow `emulator-sim.yml`, head `c4a13a79` (fix batch + CI-fix-34/35/36 + probe + UA test-double fix)
- **Dispatched:** 2026-12-04 15:58 PKT (manual, after CI 47316566019 green), **completed:** 2026-12-04 ~16:30 PKT (cap 70)
- **Result:** stage1-launch PASS, S06 tab-churn PASS, **14 FAIL** (S01–S05, S07–S15), each "maestro test exited 1"
- **Crashes: 0** — `grep -c "FATAL EXCEPTION" logcat.txt` = 0 (cumulative + every per-flow slice). The app never crashed.
- **Artifact:** `~/workspace/e2e-sim-run1/` (41 MB) — `results.txt`, per-flow `logcat-S*.txt`, cumulative `logcat.txt`, `maestro/<timestamp>/<flow>/logs/maestro.log` + `screenshots/` + `screen-hierarchy/`
- **Job log:** `~/workspace/simrun1-job-log.txt` (309 KB)
- **Method:** three diagnosis lanes, each flow read from its maestro.log failure context + logcat slice + failure screenshot + screen-hierarchy + flow YAML. No fixes applied in this round.

## Tally

| Class | Flows | Count |
|---|---|---|
| APP BUG (pure) | S11, S12, S15 | 3 |
| APP BUG + FLOW DEFECT | S08, S10 | 2 |
| FLOW DEFECT (pure) | S01, S03, S04, S05, S07, S09, S13, S14 | 8 |
| INFRA + FLOW DEFECT | S02 | 1 |
| **Total failed** | | **14** |

**App-bug-involved: 5 flows. Flow-defect-involved: 11 flows. Infra-involved: 1 flow.**
Do not inflate the app-bug count: 8 of 14 failures are pure flow defects, and S02's proximate cause is an emulator resource limit.

## S01 — segmented-pause-resume → FLOW DEFECT

- **Failure:** step 022, `extendedWaitUntil visible "100Mb.dat"` after tapping Downloads, 11:07:25 → 11:09:26 (120 s timeout). `maestro.log:179` — `CommandFailed: Assertion is false: "100Mb.dat" is visible`.
- **Mechanism (proven):** failure screenshot `step-022-assertCondition-100Mb.dat.png` + hierarchy (50 nodes, dialog + status bar only, zero `100Mb.dat` nodes) show the modal **"Keep downloads running"** battery dialog covering the Downloads list. The dialog is intended UX-21 behaviour — `app/src/main/java/com/neodm/ui/screens/DownloadsScreen.kt:82-86` opens it when Downloads composes with a running download; dialog at `:749-760` (`Later` / `Don't show again` / `Open settings`). It fired because the download was still Running when the flow tapped Downloads at 11:07:21, and nothing dismisses it except its buttons.
- **Flow defect = ordering:** `S01-segmented-pause-resume.yaml:182-185` asserts `100Mb.dat` *before* the dismissal `runFlow` at `:189-193` (tap `Later`). The assert can never pass while the dialog is up, and the dismissal can never run because the flow dies at the assert.
- **Fix:** move the battery-dismiss `runFlow` to immediately after the `^Downloads$` tap, before the first `100Mb.dat` wait/assert. Audit all other flows for the same pattern.
- **Row's final state: COMPLETED.** `logcat-S01`: `Added: 100Mb.dat` 11:07:07.868, probe 206, `Started` 11:07:08.520, 25% 11:07:14.804 → 50% 11:07:17.057 → 75% 11:07:22.130, `Running → Waiting` 11:07:32.125, `Completed: 100Mb.dat` 11:07:32.845.
- **OVH 429 — recovered, not stranded:** 429 `retry-after=10` on segment requests at 11:07:09.189, 11:07:09.206, 11:07:19.359 (`logcat-S01:2105,2108,2702`). Server-side rate-limiting of 8 parallel segments. Progress continued through the 429s and the file completed. Engine handling is by design: `core-engine/.../ErrorClassifier.kt:17-18` (429 retryable, `Retry-After` honoured, capped 300 s) + `HostWaitRegistry.kt:7-14`. The `Running → Waiting` 0.7 s before `Completed` is the normal VERIFYING/PUBLISHING → Waiting UI mapping (`NeoViewModel.kt:498-503`), not a stall.

## S02 — concurrent-downloads → INFRA (emulator renderer limit) + FLOW DEFECT

- **Failure:** step 048, tap `^Start$` for mov_bbb.mp4, 11:10:54.516 → 11:11:11.620. `maestro.log:293` — `Element not found: Text matching regex: ^Start$`.
- **Mechanism (proven):** failure screenshot `step-048-tapOnElement-^Start$.png` + hierarchy show the browser on an error page — **"Couldn't load this page / ERR_INSUFFICIENT_RESOURCES"** — with no editor and no `Start` node anywhere. Logcat: `logcat-S02:3252` — `Fulguris: onReceivedError (modern): https://www.w3schools.com/html/mov_bbb.mp4 - Code: -15 - net::ERR_INSUFFICIENT_RESOURCES` at 11:10:50.069. With 3 live WebView tabs on the API 29 x86_64 emulator, Chromium could not allocate a renderer for the third tab's navigation. No low-memory kill, renderer crash, or OOM line exists in the logcat, and the app correctly shows the standard error page with Retry — **emulator resource limit (infra)**, not an app bug on current evidence. Watch-item: if it recurs on the phone it becomes an app-robustness issue; no evidence for that here.
- **Flow-defect component:** the sniffer *did* work — intercept at 11:10:49.678, `captured=true`, `sniffer: refresh tab=3 media=1 notificationVisible=true` at 11:10:50.340 — and the orange `mov_bbb.mp4` chip is visible in the screenshot. But `S02-concurrent-downloads.yaml:205-206` assumes the editor opens for a direct mp4 URL; the page errored before the DownloadListener hand-off could fire, so no editor ever appeared. The flow's own header flags the mp4-editor risk but provides no fallback.
- **Fix:** drive the sniffer-chip path (tap the `mov_bbb.mp4` chip) or use a URL that reliably fires the hand-off; do not assume the editor for a direct mp4 URL. (A `Start` button *does* exist in this UI — the editor's confirm — it simply never opened because the page load failed first.)
- **Other downloads were fine:** 100Mb.dat `Completed` 11:10:24.594; pdf.pdf `Completed` 11:10:26.535.
- **Latent timing:** both were already Done before the mp4 step, so even with an editor, pause-all would have had no live row and the `Paused` assert would fail honestly.

## S03 — pause-kill-relaunch-resume → FLOW DEFECT

- **Failure:** step 022, same `100Mb.dat` assert after tapping Downloads, 11:11:55 → 11:13:55 (120 s). `maestro.log:167` — same `Assertion is false` error.
- **Mechanism:** identical to S01 — screenshot `step-022-assertCondition-100Mb.dat.png` + hierarchy show only the battery dialog, zero `100Mb.dat` nodes. Same ordering defect: `S03-pause-kill-relaunch-resume.yaml:174-177` asserts before the dismissal `runFlow` at `:181-185`.
- **Fix:** same as S01.
- **Row's final state: COMPLETED.** `logcat-S03`: `Added` 11:11:41.719, probe 206, `Started` 11:11:42.252, 429s at 11:11:42.936/960 and 11:11:53.085, 25/50/75%, `Running → Waiting` 11:12:05.866, `Completed` 11:12:06.618. The Pause tap, `stopApp`, relaunch, and resume **never ran** — the flow died before them, so resume-after-kill is entirely untested in run 1 and nothing about pause persistence can be concluded. Latent race: file Done 11:12:06, only ~8 s after the Pause wait could have started.

## S04 — cancel-readd-duplicate-retry → FLOW DEFECT

- **Failure:** step 022, same `100Mb.dat` assert after tapping Downloads, 11:14:39 → 11:16:40 (120 s). `maestro.log:163` — same `Assertion is false` error.
- **Mechanism:** identical to S01/S03 — screenshot + hierarchy show only the battery dialog, zero `100Mb.dat` nodes. Same ordering defect: `S04-cancel-readd-duplicate-retry.yaml:177-180` asserts before the dismissal at `:181-185`.
- **Fix:** same as S01.
- **Row's final state: COMPLETED.** `logcat-S04`: `Added` 11:14:25.193, probe 206, `Started` 11:14:25.676, 429s at 11:14:26.354/575 and 11:14:36.704, 25/50/75%, `Running → Waiting` 11:14:49.227, `Completed` 11:14:49.745. Cancel / re-add / duplicate / retry never ran.

## The real omnibox placeholder (resolves S05/S07/S10)

Both strings the flows disagree about are real, in different states. `OmniboxBar.kt:387-392`:

```kotlin
if (field.text.isEmpty()) {
    Text(
        if (showLock) "Search or type a URL"
        else "Search ${state.searchEngineName()} or type URL", ...
```

`showLock = isPage` (`BrowserScreen.kt:304`), `isPage = state.pageUrl != null || state.pageTabPending` (`BrowserScreen.kt:90`). Default engine is Google (`NeoState.kt:1159-1161`).

- **Loaded page → `"Search or type a URL"`** (page variant, lock icon shown).
- **Home / new tab, no page → `"Search Google or type URL"`** (home variant).

Hierarchy proof: S10 step-042 shows the NTP node `"Search Google or type URL"`; S07's beat-1 assert of `"Search or type a URL"` **passed** at 11:19:43 (page state, after erasing the Google search URL). **Neither flow's string is simply wrong** — S05's expectation is right for a fresh new tab, S07/S10's is right only while a page is loaded and the field is empty. Every placeholder failure below is a *wrong-screen* failure, not a wrong-string failure.

## S05 — queue-scheduler-live → FLOW DEFECT

- **Failure screenshot:** `maestro/2026-12-04_111644/.../screenshots/step-032-tapOnElement-Search_Google_or_type_URL.png` — the app is still on the **Settings** screen (BROWSER section, Search engine / Google, bottom nav visible).
- **Mechanism:** The flow never left Settings. `S05-queue-scheduler-live.yaml:215-216` does `tapOn: text: "^Browser$"` after the back-presses out of the Scheduler. Maestro text selectors are case-insensitive whole-value regexes, and the tap landed at **(46, 419)** — the exact centre of the Settings screen's **`"BROWSER"` section header** (`SettingsScreen.kt:148`, `SectionTitle("BROWSER")`, bounds `[22,411][71,427]`), not the bottom-nav "Browser" item at `[30,610][77,625]`. The header is not clickable, so no navigation happened; the next command, line 218 `tapOn: "Search Google or type URL"`, then failed with "Element not found" because no omnibox exists on the Settings screen. The line-218 string itself is **correct** for a fresh new tab.
- **Fix:** lines 215-216 — disambiguate the bottom-nav tap from the section header (e.g. `index: 1`, a content-description/coordinates tap, or back-navigation instead of a text tap). **Same latent hazard at line 391** `tapOn: text: "^Downloads$"` — a `"DOWNLOADS"` section header exists in Settings. Lines 218/248/278 (`"Search Google or type URL"`) need no change.
- **What actually ran:** onboarding dismiss ✓; Settings → Queues & schedule → Scheduler ✓; the conditional `"Schedule Main"` toggle tap completed at 11:17:09 and `assertVisible: "Main"` passed. No NeoDM scheduler log lines exist in the slice, so the enablement is Maestro-visible only, not log-proven. **Queue, downloads, middle-pause, counts, and toggle-OFF never ran** — the flow died at step 032 of ~100.

## S07 — search-navigate-immediately → FLOW DEFECT

- **Failure screenshot:** `maestro/2026-12-04_111911/.../screenshots/step-026-assertCondition-Search_or_type_a_URL.png` — the app is on the **tab switcher**, one card showing the loaded example.com page. The tab is alive; the app never crashed.
- **Mechanism:** The failing assert is the **second** placeholder check, line 170 (beat 2), not line 136 — line 136 **passed** at 11:19:43. After example.com finished loading (`logcat-S07`: `11:19:45.936 page-finished tab=1 url=example.com`), the beat-2 tap `S07-search-navigate-immediately.yaml:164-166` (`tapOn: "^https://examp.*$"`, `point: "99%, 50%"`) landed at **(241, 86)** — directly on the **TabCountButton** (`'1'` at `[237,67][244,86]`), opening the switcher. Beat 1's identical-pattern tap landed at (221, 86), inside the pill, and worked — the 99% point is positionally unstable across URL lengths because the matched text node's width varies. With the switcher open, `eraseText: 64` did nothing and the line-170 assert failed.
- **Fix:** lines 164-166 (and the same pattern at 130-132, 188-190) — drop the `99%, 50%` point; a centre tap suffices because focus selects all (`OmniboxBar.kt` focus handler re-applies full selection after 150 ms). Lines 136/157/170/194 asserts are the correct page-variant string.
- **What actually ran:** Google search submitted and finished (`11:19:32.522 page-finished tab=1 url=www.google.com`), example.com loaded ✓. **Beats 2–3 (mid-load w3schools→Wikipedia navigation, typo correction) never ran.**

## S08 — background-kill-during-load → APP BUG (primary) + FLOW DEFECT (vacuous alive-check)

- **Failure screenshot:** `maestro/2026-12-04_112012/.../screenshots/step-035-assertCondition-GitHub.png` — tab switcher, one card titled **"New …"** showing the "New tab" globe placeholder. The tab is blank.
- **Mechanism (app bug):** The kill landed ~3 s after Enter (`load-started 11:20:58.744`, `page-started 11:20:59.392` for github.com; no page-finished before the kill). The session **was** saved twice in that window (`logcat-S08`: `saveState`/`saveCurrentSession - Default, 1 tabs` at 11:20:58.748 and 11:20:59.629, renames completed). On relaunch the session loaded 1 tab, but it came back blank: `11:21:04.635 I Fulguris: New tab`, `11:21:04.692 I NeoDM/browser: tab-changed tab=1 url=home`, and **no github.com load ever follows**. The switcher card title is therefore "New tab", so the line-207 assert `.*GitHub.*` fails. The save snapshots `tab.saveState()` (`TabsManager.kt:829` → `WebPageTab.saveState()`, `WebPageTab.kt:1274-1297`, persisting `TabModel(url, title, …, webViewState())`); at both save moments the github.com navigation had not committed, so no restorable github.com state existed — and the restore produced `home` rather than even the prior w3schools page, so the exact dropping step (save-time URL capture vs restore-time init, `TabsManager.kt:462` `FreezableBundleInitializer` / `tabInitializerForSpecialUrl`) still needs a targeted reproduce with the saved `TabModel.url` logged. **The killed-mid-load tab did not survive; that is the app bug.** (Note: the first-launch `E Fulguris: Unable to read bundle … SAVED_TABS.parcel … ENOENT` at 11:20:21.238 is the expected fresh-install miss, not this bug.)
- **Mechanism (flow defect):** The flow's alive-check #2 *passed anyway*: `extendedWaitUntil visible "GitHub"` + `assertVisible "GitHub"` both completed at 11:21:11.86–11:21:12.11 — on the restored **NTP**, which shows a GitHub history/top-site row (the same NTP shortcut pattern proven in S10's hierarchy), not on a loaded page. The check as written (`S08-background-kill-during-load.yaml:196-199`) cannot detect the lost tab. The flow's own header (lines 107-110) predicted exactly this failure mode but the assert can't catch it.
- **Fix (app):** make a navigation's URL restorable from the moment `loadUrl` is issued (persist target URL alongside/instead of only the committed WebView state), so a kill at any point in the load restores the tab. Prime suspects: `WebPageTab.kt:672-690` `url` getter / `:1274-1297` `saveState()`, `TabsManager.kt:462,817-829` save/restore path.
- **Fix (flow):** lines 196-199 — assert a page-unique signal instead of bare `"GitHub"` (e.g. the omnibox URL `^https://github\.com$` or a GitHub-page-only element); lines 203-207 (the `^1$` + `.*GitHub.*` card asserts) are fine once the tab actually survives.
- **What actually ran:** Interruption 1 passed — w3schools finished after the warm return (`11:20:38.736 onPageFinished … html5_video.asp`, `mov_bbb.mp4` visible). Interruption 2 is where the tab was lost.

## S09 — many-tabs-back-forward → FLOW DEFECT

- **Failure screenshot:** `maestro/2026-12-04_112135/.../screenshots/step-075-tapOnElement-Example_Domain.png` — tab switcher, count **"5"**, grid showing 4 cards (Exa… / Wiki… / Exa… / GitH…); the second row is already cut off at the screen edge. All four visible cards show loaded pages.
- **Mechanism:** All 5 tabs loaded (`logcat-S09`: page-finished for example.com, wikipedia.org, example.org, github.com, example.net) and non-monotonic switching worked (tab-changed 5→1, 1→4, 4→2; the Index-0, `.*GitHub.*`, and Wikipedia card taps all passed). The failing tap is `S09-many-tabs-back-forward.yaml:282-284` (`tapOn: "Example Domain", index: 2` = tab 5, example.net, per the header's own mapping at lines 86-87). The grid is 2 columns on a **320×640** screen, so only 4 cards fit; the 5th card is **below the fold** and absent from the visible hierarchy — Maestro reports "Element not found". The index mapping is correct; the visibility assumption is wrong.
- **Fix:** lines 282-284 (and 366-368 for the close) — scroll the switcher grid down before tapping the 3rd-row card, or reorder the taps so Index 2 is reached while visible.
- **What actually ran:** 5 tabs opened, 3 switches proven. **Back/forward chain and close-middle never ran** (they follow the failing step; the `Close tab index: 2` at line 368 has the same off-screen hazard).

## S10 — sniffer-grabber-hard → FLOW DEFECT (primary) + APP BUG (Back doesn't dismiss the Grabber)

- **Failure screenshot:** `maestro/2026-12-04_112338/.../screenshots/step-042-assertCondition-Search_or_type_a_URL.png` — the **Grabber sheet is full-screen opaque** ("Grabber", "https://example.com/", "Search by filename…", "No media found on this page yet…"). The NTP behind it is not visible at all.
- **Mechanism:** The flow's Part 2 assumes `pressKey: back` closes the Grabber (`S10-sniffer-grabber-hard.yaml:231-236`, comment states it as fact). It does not. `NeoState.handleBack()` (`NeoState.kt:2805-2816`) has **no `grabberOpen` branch** — the chain is fullscreen → sheet → menu → tabs → subPage → WebView goBack / `pageUrl = null` → Downloads. The single system Back (dispatched via `BackHandler` → `state.handleBack()`, `NeoDmApp.kt:178-191`) therefore fell through to WebView history back: the tab dropped from example.com to the NTP (`pageUrl = null`), while the Grabber overlay (`NeoDmApp.kt:263`, `if (state.grabberOpen …) GrabberScreen(…)`, a plain overlay with no BackHandler) stayed open. The next tap, lines 238-240 (`^https://examp.*$` at 99%), then matched the **Grabber sheet's own URL text** "https://example.com/" at (197, 98) — the only `https://examp*` text on screen; `eraseText: 64` did nothing, and the line-243 assert `"Search or type a URL"` failed because the placeholder is covered by the opaque sheet (and the underlying screen is now the NTP, whose placeholder is the home variant anyway).
- **Fix (flow):** line 236 — close the Grabber with its own **"Close Grabber"** button (present in the hierarchy at `[271,73][293,95]`) instead of relying on Back; lines 238-240 carry the same 99%-tap hazard as S07.
- **Fix (app):** add `grabberOpen -> grabberOpen = false` to the top of `handleBack()`'s when-chain (a user pressing Back with an open panel currently loses their page instead of closing the panel). Same latent gap exists for `pageResourcesOpen`, out of this flow's scope.
- **What actually ran — sniffer verdict:** the no-media leg **passed correctly**: example.com loaded, `logcat-S10`: `11:23:59.103 sniffer: refresh tab=1 media=0`, Grabber asserted empty, "Refresh links" re-scan still found nothing, no `mov_bbb.mp4` false positive. **The video-page sniffer leg, Grabber download leg, and direct-video (trailer.mp4) leg never ran** — the flow died at line 243, before the w3schools navigation.

## Do S08/S09 share one root cause? — NO

Both failures surface **in the tab switcher**, but the mechanisms are unrelated:

| Flow | Screen at failure | Root cause |
|---|---|---|
| S07 | Switcher (1 card, example.com loaded) | 99% omnibox tap hit the TabCountButton — accidental switcher open |
| S08 | Switcher (1 card, "New tab") | Killed-mid-load tab restores blank (app bug) |
| S09 | Switcher (5 tabs, 4 visible) | 5th card below the fold on 320×640 (flow defect) |

Three flows failing in/around the switcher, three distinct mechanisms. No shared app-side root cause.

## S11 — bookmarks-history-hard → APP BUG

- **Failure:** `assertVisible "All"` failed at 11:25:19 (maestro step 014, 17 s timeout). Flow died at `.maestro-sim/S11-bookmarks-history-hard.yaml:174` (line 175 `"+ New folder"` never reached).
- **Mechanism (source-proven):** The Bookmarks empty state renders **no folder-chips row at all**. `BrowserLibrary.kt:644-646` — `LibraryScreen` is `if (isEmpty) { <empty state> } else { LazyColumn { content() } }`. The chips row (`FolderChip("All")`, `FolderChip("+ New folder")`, `BrowserLibrary.kt:94,102`) lives inside the `content()` lambda, so it is only composed when bookmarks are non-empty. The failure screenshot `step-014-assertCondition-All.png` and its hierarchy confirm: only "Bookmarks / No bookmarks yet / Tap the star…" — no "All" node anywhere. The flow header (YAML lines 66–68) claims the row "is composed above the list even when it is empty" — that claim is false in the current source.
- **Why it matters:** a new user can never create a bookmark folder before saving a first bookmark, and the "All" filter is invisible on an empty library. (History is different by design — its header explicitly expects no chips on empty — so this is Bookmarks-specific, not a LibraryScreen-wide expectation.)
- **Fix (app):** hoist the folder-chips row out of the LazyColumn `content()` so it renders above the empty state too (in `BookmarksScreen` or via a chips slot in `LibraryScreen`). Flow-side workaround (dropping the asserts) would hide a real UX gap — do not do that instead.

## S12 — settings-hard → APP BUG (conflicting defaults)

- **Failure:** `assertVisible ".*Wi.Fi only.*"` failed at 11:25:56 (maestro step 011 — only ~28 s into the 377-step flow). Flow died at `.maestro-sim/S12-settings-hard.yaml:232`.
- **Mechanism:** The Mobile data card footer shows **"Mobile data allowed"**, not "Wi-Fi only" — confirmed in hierarchy `step-011-assertCondition-Wi.Fi_only.json` and screenshot `step-011-assertCondition-Wi.Fi_only.png` (toggle ON, "Pause on mobile data" toggle OFF). Root cause is two defaults disagreeing:
  - `NeoState.kt:808`: `var pauseOnMobile by mutableStateOf(true)` — in-memory default TRUE (what the flow header cites).
  - `EngineSettings.kt:560-561`: `wifiOnlyGlobal = dataStore.data.map { preferences[WIFI_ONLY_GLOBAL_KEY] ?: false }` — persisted default FALSE.
  - `NeoSettingsSync.kt:443-447`: the collector applies the stored value — "the stored rule wins" — so on a fresh install (S12 launched `clearState: true`, state cleared 11:25:30) the sync overwrites `true` → `false` before Settings opens, and `SettingsScreen.kt:94` renders `if (pauseOnMobile) "Wi‑Fi only" else "Mobile data allowed"`.
- The setting is **not missing**; the footer shows the other variant. (Note: the footer uses a non-breaking hyphen U+2011 in "Wi‑Fi only", but the flow regex `.*Wi.Fi only.*` would still match it — the regex is not the problem.) The `clearState` did work; the two `Unknown permission` stack traces in the S12 log head (`FOREGROUND_SERVICE_DATA_SYNC`, `RUN_USER_INITIATED_JOBS`) are Maestro failing to grant API-34+ permissions on the API-29 emulator — benign noise.
- **Fix (app):** align the two defaults — change `EngineSettings.kt:561` `?: false` → `?: true` if Wi-Fi-only is the intended fresh-install state (matches `NeoState` + the flow's source-based claim), or change `NeoState.kt:808` to `false` and update the flow to assert "Mobile data allowed" at line 232. **Secondary consequence:** the flow's whole 3-flip toggle sequence assumes pauseOnMobile TRUE as the default (YAML header lines ~102–113), so on the actual default the flip/restore logic is inverted throughout — the flow needs re-basing on whichever default is chosen, not just a one-line assert fix.
- **Open question for the owner:** which fresh-install default is intended — Wi-Fi-only ON or mobile-data-allowed?
- **Minor layout nit (not the failure cause, visible in the same screenshot):** the "Downloads" bottom-tab label is overlapped by the centered FAB.

## S13 — queues-scheduler-hard → FLOW DEFECT

- **Failure:** `assertVisible "Sim Queue B"` failed at 11:27:27 (maestro step 066). Flow died at `.maestro-sim/S13-queues-scheduler-hard.yaml:299` — the post-Rename-Cancel assert.
- **Mechanism:** "Sim Queue B" **was created and was visible** — asserted visible at 11:26:50 (maestro.log lines 255–256), after the flow's own `scrollUntilVisible` found it. After the Rename-dialog Cancel (11:27:07–11:27:09), the list scroll reset to the top: failure screenshot `step-066-assertCondition-Sim_Queue_B.png` shows Main, Synchronization, "SIM Queue A" with a scrollbar indicating more content below, and the hierarchy contains no B node (LazyColumn only composes on-screen rows). B is the 4th row, below the fold — present but off-screen. No Delete was ever tapped; Cancel dismisses without applying. The flow's own header comment at YAML lines 424–425 ("The list may have reset to the top on Back — scroll the custom rows into view before asserting them") shows the author knew about scroll-reset, but the post-Cancel asserts at lines 298–299 lack the same protection (the flow's scroll-then-assert pattern at lines 244–249 and 426–430 was not applied here).
- **Fix (flow):** insert `scrollUntilVisible: element "Sim Queue B", direction DOWN, centerElement true` before the post-Cancel assert at YAML line 299 — the pattern the flow already uses elsewhere.
- **Side note — "SIM" vs "Sim":** the stored/displayed name is literally "SIM Queue A" (screenshot + hierarchy), while the flow typed "Sim Queue A". The app stores `name.trim()` only (`QueueViewModel.kt:75`) and renders `row.queue.name` verbatim (`QueueScreen.kt:98`) — no app-side uppercasing. This is the emulator keyboard autocapitalizing "Sim" → "SIM" during `inputText`. It is **not** the failure cause (Maestro's text matching is case-insensitive here — "Sim Queue A" asserts passed against "SIM Queue A" at 11:26:37 and 11:27:09). Flow hygiene fix: use names immune to autocapitalization, or assert with explicit case-insensitive regex.

## S14 — storage-downloads-manage-hard → FLOW DEFECT

- **Failure:** `scrollUntilVisible "pdf.pdf"` failed at 11:28:58 (maestro step 044). Flow died at `.maestro-sim/S14-storage-downloads-manage-hard.yaml:270` (assert at line 275 never reached).
- **Mechanism:** Maestro text matching is a **full-node regex**. On the Storage screen the row is a single combined node `"pdf.pdf — 423.8 KiB"` (screenshot `step-044-scrollUntilVisible-pdf.pdf.png` + hierarchy prove it), so bare `"pdf.pdf"` can never match it. The flow header (YAML lines 99–103) knew the row format (`"%1$s — %2$s"`, e.g. "pdf.pdf — 423.8 KiB") but wrongly concluded "so asserting 'pdf.pdf' proves the file is listed". The download itself is **proven working in this run**: `logcat-S14…txt:1277` — `Completed: pdf.pdf` at 11:27:56; "Done" asserted twice on the Downloads list; Storage total "Downloads use 423.8 KiB" asserted. No app bug here.
- **Fix (flow):** at YAML lines 270/275 use `.*pdf\.pdf.*` or the exact combined string `"pdf.pdf — 423.8 KiB"`. (The same bare-`"pdf.pdf"` selector is correct on the Downloads list and detail screen, where the filename is its own node — only the Storage-screen asserts need the combined form.)
- **Note:** the flow's later steps (detail, remove, re-add) never ran, so that coverage is unproven — but pdf.pdf **was** left in the Downloads list as Done, which is what S15 depends on.

## S15 — help-diagnostics-return-later → APP BUG

- **Failure:** `tapOn "^Downloads$"` — `Element not found` at 11:29:28 (maestro step 006, 15 s tap timeout). Flow died at `.maestro-sim/S15-help-diagnostics-return-later.yaml:70-71`.
- **Mechanism — restored-tab reload re-triggers the download hand-off:** S14 left the browser tab sitting on `https://www.pdf995.com/samples/pdf.pdf`. S15 relaunched (`clearState: false`; app force-stopped 11:29:08.577, cold start 11:29:08.727). The logcat slice proves the chain:
  - `logcat-S15…txt:628` 11:29:11.368 — `tab-changed tab=1 url=www.pdf995.com` (tab restored)
  - `:670-671` 11:29:11.580 — `sniffer: intercept https://www.pdf995.com/samples/pdf.pdf … mainFrame=true`
  - `:686-687` 11:29:11.891/894 — `Download hand-off: …` / `Download hand-off: editor for …`
- The restored tab's reload of the direct-PDF URL fired the sniffer hand-off again and opened the **Download editor dialog** (screenshot `step-006-tapOnElement-^Downloads$.png`: "Download / pdf.pdf · application/pdf · 423 KB / Name pdf.pdf … Cancel / Start"), which covers the whole screen — the bottom nav ("Downloads") is absent from the failure hierarchy. The `extendedWaitUntil "^Downloads$"` passed at 11:29:13 (nav still in a hierarchy snapshot mid-transition) but the tap then failed for 15 s because the dialog had fully composed over it. This is a real user-facing bug, not just a test artifact: any user who kills/reopens the app while a tab sits on a direct file URL gets the Add-download editor ambushed over the home screen on launch.
- **Fix (app):** suppress the download hand-off/editor when the navigation is a restored-tab reload, and/or when the URL already has a completed download (pdf.pdf was already Done — dedup). Flow-side mitigation (dismiss the editor with Cancel if present before tapping Downloads) would only mask it.
- **Pre-existing caveat:** S15's assumed pre-kill state was already half-missing — S11's bookmarks never got created (S11 died at step 14) — but the flow died before reaching the bookmarks assert, so that is not this failure's cause.

## Battery dialog — does it explain S01/S03/S04/S14/S15?

- **S01/S03/S04: YES — all three**, same step (022), same screenshot/hierarchy signature, same ordering defect. It is a **flow defect** (dismissal placed after the assert it blocks), not an app bug: the dialog is designed UX-21 behaviour, appears once per session while a download runs, and is dismissible via `Later`.
- **S14: NO.** The conditional `runFlow when "Keep downloads running" is visible` at 11:28:08 was **SKIPPED** (maestro.log line 167) — the dialog never appeared in this flow. Failure screenshot/hierarchy show the plain Storage screen, no dialog.
- **S15: NO.** Failure screenshot/hierarchy show only the Download editor dialog — no "Keep downloads running" dialog anywhere.
- The battery dialog was proven only in S01/S03/S04; it is not a factor in S14 or S15.

## OVH 429 — does it strand the 100 MB download?

**No — it recovers.** Every 100Mb.dat completed in all four flows (S01 11:07:32.845, S02 11:10:24.594, S03 11:12:06.618, S04 11:14:49.745) despite repeated 429s with `retry-after=10`. The engine's retry-after handling worked as designed. The 429 is server-side rate-limiting (infra), not an app bug.

## Cross-cutting findings

1. **Real emulator throughput is ~4.1–4.3 MB/s, not the ~1 MB/s the flows assume.** The 100 MiB file completes in ~24 s in every flow (S01 24.3 s, S02 26.5 s, S03 24.4 s, S04 24.1 s). The flows' size arithmetic (S01 header: "~95 s in flight") is wrong by ~4×. Even after the dialog fix, the Pause/Cancel steps have only ~5–11 s of margin, and S02's pause-all has none. This is a latent race in all four download flows — re-size or re-time the pause/cancel steps for ~4.3 MB/s (options: a larger file — needs owner approval beyond the "100mb tak" allowance — pausing from the detail screen immediately after Start, or throttling segments).
2. **Omnibox placeholder is state-dependent, not a single string** (see above): loaded page → "Search or type a URL"; home/new tab → "Search Google or type URL". Flows must assert the variant matching the screen they are on.
3. **The `99%, 50%` omnibox tap point is positionally unstable** (S07, S10) — it hits the TabCountButton or the Grabber sheet's URL text depending on node width. Drop it; a centre tap suffices (focus selects all).
4. **Ambiguous bottom-nav text taps** (S05): `^Browser$` / `^Downloads$` match Settings section headers (`BROWSER` / `DOWNLOADS`) first. Disambiguate by index, content-description, or coordinates.
5. **Below-the-fold asserts** (S09, S13): LazyColumn/grid only composes on-screen rows — scroll into view before asserting (S09 switcher grid on 320×640; S13 queue list after scroll reset).
6. **Emulator WebView is 74.0.3729.185** (2019-era, `webview-version.txt`) — the sniffer runs intercept-only on this image ("Document-start scripts unsupported on this WebView — intercept-only mode", "Service-worker download bridge unsupported" in logcat). This limits what the sniffer legs can prove on the emulator; it is not an app bug.
7. **S12 layout nit** (not a failure cause): the "Downloads" bottom-tab label is overlapped by the centered FAB in the S12 failure screenshot.

## Infra (job log + cumulative logcat)

- **Disk pre-flight warning did NOT matter.** The `::error::Less than 4 GB free…` line (`simrun1-job-log.txt:2220`, 11:04:46Z) is the *echoed script source* of the `df -h /` step — the conditional never fired. The step's actual output (line 2238–2239): `/dev/root 72G 53G 20G 74% /` and `Available on /: 19464 MB` — ~19 GB free, well above the 4 GB threshold. Emulator booted fine: `sys.boot_completed=1` at 11:05:19Z, `Emulator booted.` / `Boot completed in 23049 ms` (log lines 2479–2500), with `disk-size: 2048M` userdata partition (line 2238). No ENOSPC / disk-full / userdata errors anywhere else in the 309 KB job log.
- **Step-13 exit code 1 is the script's own verdict, not infra.** `simrun1-job-log.txt:2684` — `##[error]The process '/usr/bin/sh' failed with exit code 1` at 11:29:30.505Z, immediately after the script printed its summary (`SIM E2E FAIL: 14 failure(s)`, lines 2670–2683) and exited 1 because flows failed. (The only other exit-1 in the log, line 2477 at 11:05:09, is a transient `adb: device offline` on the first boot poll while the emulator was still coming up; boot completed 10 s later — benign.)

## Phone verdict #3 — were Bugs A / B reproduced? Is the fix batch implicated?

- **Bug A (tab-load crash): NO — not reproduced.** 0 FATAL EXCEPTION in every slice and in the cumulative logcat. Tabs loaded throughout: S07 Google search finished 11:19:32 + example.com finished 11:19:45.936; S08 w3schools finished 11:20:38.736 after the warm return; S09 all 5 tabs page-finished; S10 example.com loaded with sniffer refresh media=0; S06 passed. **Caveat:** S07's actual mid-load-navigation stress (beats 2–3) never executed — it died at the beat-2 placeholder assert — so the crash hunt for rapid re-navigation is still untested, but nothing in run 1 crashed or failed to load a tab.
- **Bug B (pause-resume stuck): NO — not reproduced, and not disproven.** No flow ever reached a Pause tap: S01/S03/S04 died at the battery-dialog assert before any pause; S02's pause-all had no live row; S11–S15 contain no download pause/resume steps. Bug B is entirely untested in run 1.
- **Is the fix batch (A-1 / B-1 / B-2) implicated in ANY failure? NO.**
  - **A-1 (WebView-creation guards):** no tab-load crash occurred, so the guards were never exercised by a crash; nothing in run 1 contradicts them, and no failure traces to WebView creation/settings.
  - **B-1 (REFRESHING_LINK timeout + honest failure):** no expired-link resume occurred in run 1, so B-1 was never exercised.
  - **B-2 (pressure-gate surfacing + deferred resume):** no pause/resume occurred in run 1, so B-2 was never exercised.
  - The fix batch's target scenarios simply never ran. Run 1 neither proves nor disproves the fix batch — the failures are elsewhere (flow defects + 5 app bugs, listed below).

## Consolidated fix list for the next batch

### Flow fixes (11 flows)

| Flow | YAML lines | Fix |
|---|---|---|
| S01 | :182-185 vs :189-193 | Move battery-dismiss `runFlow` to immediately after the `^Downloads$` tap, before the `100Mb.dat` assert |
| S03 | :174-177 vs :181-185 | Same as S01 |
| S04 | :177-180 vs :181-185 | Same as S01 |
| S02 | :205-206 | Drive the sniffer-chip path for the mp4 (or a URL that reliably fires the hand-off); do not assume the editor for a direct mp4 URL |
| S05 | :215-216, :391 | Disambiguate `^Browser$` / `^Downloads$` bottom-nav taps from the `BROWSER` / `DOWNLOADS` section headers |
| S07 | :164-166 (+130-132, 188-190) | Drop the `99%, 50%` tap point; centre tap |
| S08 | :196-199 | Make the post-kill alive-check page-unique (omnibox URL `^https://github\.com$` or a GitHub-page-only element) |
| S09 | :282-284 (+366-368) | Scroll the switcher grid down before tapping the 3rd-row card |
| S10 | :236 (+238-240) | Close the Grabber via its "Close Grabber" button, not Back; drop the 99% tap |
| S13 | :299 | Insert `scrollUntilVisible "Sim Queue B"` (DOWN, centerElement) before the post-Cancel assert |
| S14 | :270, :275 | Use `.*pdf\.pdf.*` or the exact combined string `"pdf.pdf — 423.8 KiB"` on the Storage screen |

### App fixes (5 flows)

| Flow | Fix | Prime location |
|---|---|---|
| S08 | Persist a navigating tab's target URL from the moment `loadUrl` is issued, so a mid-load kill restores the tab | `WebPageTab.kt:672-690` `url` getter / `:1274-1297` `saveState()`; `TabsManager.kt:462,817-829` |
| S10 | Add a `grabberOpen -> grabberOpen = false` branch to the top of `handleBack()`'s when-chain (same latent gap for `pageResourcesOpen`) | `NeoState.kt:2805-2816` |
| S11 | Hoist the folder-chips row out of the LazyColumn `content()` so it renders above the empty state too | `BrowserLibrary.kt:94,102,644-646` |
| S12 | Align the `pauseOnMobile` / `wifiOnlyGlobal` defaults (owner decision needed: Wi-Fi-only ON → `EngineSettings.kt:561` `?: false` → `?: true`; or mobile-allowed → `NeoState.kt:808` → `false` + re-base the S12 flip sequence) | `EngineSettings.kt:560-561`, `NeoState.kt:808`, `NeoSettingsSync.kt:443-447` |
| S15 | Suppress the download hand-off/editor on a restored-tab reload, and/or when the URL already has a completed download (dedup) | Sniffer hand-off path (`logcat-S15 :670-671,686-687`) |

### Timing / suite fixes (cross-cutting)

- Re-size or re-time S01–S04 pause/cancel steps for ~4.3 MB/s real throughput (100 MiB ≈ 24 s flight, not ~95 s).
- S12: re-base the 3-flip toggle sequence on whichever `pauseOnMobile` default is chosen.

### Coverage still unproven after run 1 (never reached)

S01–S04 pause/cancel/re-add/duplicate/retry and resume-after-kill; S02 pause-all/resume-all; S05 queue/pause/counts/toggle-OFF; S07 beats 2–3; S08 kill-restore; S09 back/forward + close-middle; S10 video-page sniffer, Grabber download, direct-video detection; S12 everything past step 011; S13 everything past the Rename-Cancel assert; S14 detail/remove/re-add; S15 everything past the Downloads tap. A run-2 pass on the fixed flows is the only verdict for these.

---

# Fix batch — sim run 1 (2026-12-04, coordinator-verified)

All 5 app bugs + all 11 flow defects + the infra-adjacent flow issue, fixed in ONE batch (4 lanes, coordinator-verified from disk). Nothing pushed, no CI/E2E run, no release APK. **Verification status: lanes verified by direct `kotlinc` compilation (code) + YAML parse of every changed flow — NO test was executed in any lane session (same loopback-TCP shim block as §G/§H). The parent still runs Gradle (`:core-engine` FULL + `:fulguris-core` + `:app` scoped + `:feature-browser` + `:core-data` + `:feature-downloads` scoped + `assembleDebug`) before the push → CI → sim run 2 (cap 70).**

## App fixes (5)

### S08 — killed-mid-load tab restores blank (Lane A)
- **Root cause refined beyond the diagnosis:** the second save (triggered by `onReceivedTitle`) captured a `WebView` state bundle mid-load. That bundle holds the *uncommitted pending entry* for github.com, and `WebView.restoreState()` "succeeds" on it — so the tab comes back blank and the `TabModel.url` fallback never fires. `WebView.url` already reports the pending navigation once a load starts, so committed vs in-flight could not be told apart at save time.
- **Fix — persist the target URL with no bundle while a navigation is in flight:**
  - `fulguris-core/.../view/WebPageTab.kt:418` — new `committedUrl` field (last page that *finished* loading); `:436` `pendingNavigationTarget()` (target when `isLoading` and target ≠ committed page; blank/special/reload targets return null).
  - `WebPageTab.kt:754` — `committedUrl` starts as the frozen model's URL only when it carries a restorable bundle; a fresh tab or target-only model starts at `""`, so a kill during the *first* load also persists the target.
  - `WebPageTab.kt:1325` — `getModel()` persists `TabModel(target, …, webView = null)` when a navigation is in flight, so restore re-loads the target via the existing `loadUrlFallback`; committed state keeps its bundle. `saveState()` fallback (`:1349`, `:1353`) uses the pending target too.
  - `WebPageTab.kt:1717` — history navigation records its target in `applySettingsForHistoryIndex`.
  - `fulguris-core/.../view/WebPageClient.kt:760` — `onPageStarted` records the target (replaces the old `TODO: Could update targetUrl?`; link clicks / cache / history loads never go through `loadUrl`; redirects re-fire with the final URL). `:610` — `onPageFinished`'s fully-loaded path records `committedUrl`.
  - Restore path untouched: a null-bundle `TabModel` already reloads its URL via `FreezableBundleInitializer` → `loadUrlFallback`.
- **Tests** — new `fulguris-core/.../browser/MidLoadSessionSaveTest.kt` (5 legs: mid-load save → target + null bundle; finished load keeps committed + bundle; reload in flight keeps committed state; kill during first load persists first target; frozen tab with bundle starts committed).
- **Follow-up (not fixed):** saves written by older builds that already contain a poisoned mid-load bundle are not repaired — only new saves are clean. A restore-side guard would be a separate follow-up. History-nav recording is verified by reading only (Robolectric shadow back-forward list is empty).

### S10 — Back doesn't close the Grabber (Lane A)
- `app/.../ui/model/NeoState.kt:2812-2813` — `handleBack()` now starts `grabberOpen -> grabberOpen = false`, then `pageResourcesOpen -> pageResourcesOpen = false` (identical one-line shape — same latent gap, fixed the same way). Existing chain unchanged after.
- `app/.../ui/NeoDmApp.kt:179` — the `BackHandler(enabled=…)` mirror now includes `state.grabberOpen || state.pageResourcesOpen`, so Back reaches `handleBack()` even when the Grabber was opened from the menu on the NTP with no page loaded (otherwise the handler would be disabled and Back would exit the app).
- **Tests** — `app/.../ui/model/NeoStateBrowserTest.kt:330` (Back closes Grabber, keeps page, zero `goBack` calls, next Back drives history), `:351` (same for Page resources), `:368` (Grabber wins over fullscreen).

### S11 — folder chips on empty Bookmarks (Lane B)
- `app/.../ui/screens/BrowserLibrary.kt:622` — `LibraryScreen` gains an `aboveList: (@Composable () -> Unit)? = null` slot, invoked at `:655` after the header spacer and *before* the `if (isEmpty)` branch, so it renders above the empty state too.
- `BrowserLibrary.kt:93` — `BookmarksScreen` passes the folder-chips row (`All` + folders + `+ New folder`) as `aboveList` instead of as the first `LazyColumn` item. History passes nothing — keeps its no-chips-on-empty behaviour by design. Side effect: the chips row is now fixed above the list instead of scrolling with it.
- **Test** — `app/.../ui/screens/BrowserChromeUiTest.kt:406` `bookmarks show folder chips on an empty library (sim S11)`: asserts `All` + `+ New folder` + `No bookmarks yet` on a bare `NeoState()`, then creates a `Work` folder end to end and asserts its chip appears.

### S12 — Wi-Fi-only fresh-install default (Lane B)
- **DECISION (recorded, owner standing decision — Wi-Fi-only rule is KEPT, a 1DM feature): the intended fresh-install default is Wi-Fi-only ON.** `EngineSettings.wifiOnlyGlobal` fresh default is now `true`, matching `NeoState.pauseOnMobile` (default `true`) and the Settings footer "Wi-Fi only".
- `core-data/.../data/EngineSettings.kt:570-571` — `preferences[WIFI_ONLY_GLOBAL_KEY] ?: false` → `?: true`; interface KDoc at `:71-77` updated (was "Default false").
- Sync path checked, no change needed: `NeoSettingsSync.kt:442-447` collects `settings.wifiOnlyGlobal` and applies it — on fresh install the Flow now emits `true`, so the UI default is no longer overwritten `true → false`.
- Other consumers checked and left unchanged: `EngineImpl.kt:1637` (`private var wifiOnlyGlobal = false`) and `SettingsScreen.kt:73` (`collectAsState(initial = false)`) are transient pre-emission initials, overwritten by the Flow's first emission — not persisted defaults, did not cause S12. No test asserted the old `false` default.
- **Tests** — `feature-downloads/.../downloads/SettingsTest.kt:84` `fresh install defaults to Wi-Fi-only (sim S12)` (real DataStore, no writes); `core-data/.../data/DataModuleTest.kt:163` asserts the same in the beta-defaults test.
- **Still open (not a failure cause):** the S12 screenshot's layout nit — "Downloads" bottom-tab label overlapped by the centered FAB.

### S15 — restored-tab reload re-fires the hand-off (Lane B)
- Traced the path: single production caller of `onDownloadRequested` is `FulgurisDownloadListener.doDownloadStart`; the listener passes `referer = tab.url`, so for a restored tab sitting on a direct file URL the referer *is* the file URL. 1DM has no restore-suppression precedent (1DM re-opens refresh tabs with `DownloadInfo` attached instead) — this is a NeoDM decision. Suppression signal: the tab is already on the URL being requested — a download navigation never commits a page, so in normal browsing the tab is never already on the file URL; only a session restore puts it there.
- `feature-browser/.../browser/DownloadHandoff.kt:103-122` — pure decision `shouldSuppressHandoff(url, referer, hasCompletedDownload)` returning `HandoffSuppression` (`None` / `RestoredTabReload` when `referer == url` / `AlreadyDownloaded`).
- `app/.../neo/FulgurisBrowserHost.kt:2642-2660` — wired into `resolveDownload` right after the refresh-session check (which still wins, per CI-fix-31) and the editor-duplicate check, *before* the SW prepare (a suppressed hand-off consumes no `Prepared`); logs `restored-tab reload suppressed` / `already downloaded, suppressed`. Dedup is exact-URL match against `state.downloads` rows with `DlStatus.Done`. A genuine fresh navigation (referer = the linking page) still offers the download; the Grabber/long-press path (`openLinkDownloadEditor`) doesn't go through `resolveDownload` and is unaffected.
- Known limitation: an explicit user reload of a restored tab already sitting on a file URL is also suppressed (escape hatch: navigate away and back). Dedup only matches the exact URL (signed URLs with fresh query strings still offer).
- **Tests** — pure: `feature-browser/.../browser/DownloadHandoffTest.kt:283` (4 legs: restored reload, completed-download dedup, fresh navigation offered, restored wins over dedup). Host (real host under Robolectric): `app/.../neo/FulgurisBrowserHandoffTest.kt:617` (restored-tab reload → editor null, no engine capture), `:631` (completed-download dedup), `:646` (control — same PDF URL from a linking page → editor opens). Helper `downloadRequest` gained a `referer` parameter (default unchanged).

## Flow fixes (11 flows)

### S01 / S03 / S04 — battery dialog ordering + re-timing (Lane C)
- **Battery dismiss moved before the row assert** in all three: S01 `:186-199`, S03 `:177-188`, S04 `:187-199` — the conditional `runFlow when "Keep downloads running"` (tap `Later`) now runs immediately after the `^Downloads$` tap, before the first `100Mb.dat` wait/assert. Still conditional, skips harmlessly when the dialog doesn't appear.
- **Warn check removed from pause/cancel-critical paths only** (measured: a *skipped* Maestro conditional costs ~6.5 s, and at the ~24 s flight that sat on the pause path): S01 `:171-180`, S03 `:166-175`, S04 first check only (`:172-181`; the other 4 kept — re-add, duplicate, retry are not time-critical). Emulator is Wi-Fi and the check was skipped in every run-1 flow; if the transport ever stops being Wi-Fi, the download parks in warn-pending and the row wait fails honestly with the dialog visible. Documented in-file.
- **Headers re-timed to measured throughput ~4.1–4.3 MB/s (100 MiB ≈ 24 s, not ~95 s):** pause now lands ~16 s after Start with ~8 s margin (S01); S04's detail-Remove tap ~18 s after Start, ~5–6 s margin.

### S02 — concurrent-downloads (Lane C)
- **Sniffer-chip path for the mp4** (`:222-272`): after navigating to the mp4 URL and waiting for the `mov_bbb.mp4` chip (proven visible in run 1), a `runFlow when notVisible "^Start$"` taps the chip → waits for `Media on this page` → taps the row's `^Download$` → waits for `^Start$`; then an unconditional `tapOn "^Start$"`. Branch (b) — editor already open — skips the chip path; branches are mutually exclusive, can never double-enqueue. Grounded in source: chip = `CaptureNotification`, tap → `openCaptureNotification()` → `MediaPanel` row `Download` → `openDownloadEditor`. The direct-editor assumption was impossible for this URL anyway: curl confirms `video/mp4` with **no `Content-Disposition: attachment`**, so the WebView plays it inline and the hand-off never fires.
- **Start order reversed — 100Mb.dat started LAST** (pdf → mp4 → 100Mb). Old order put pause-all ~50 s after the 100Mb Start — past the 24 s flight. Started last, pause-all lands ~15 s after its Start, ~9 s margin. Concurrency coverage unchanged (3 rows, pause-all/resume-all act on the one live row).
- **Tab-pressure reduction** (`:280-293`): closes the pdf tab via the switcher (S06's proven pattern) before opening the 100Mb tab, so at most 2 tabs are ever live at a navigation (run 1 failed with 3: `ERR_INSUFFICIENT_RESOURCES`). Closing a tab cannot affect its download (engine-side).
- **Battery dismiss moved** before the row asserts (`:334-346`) — S02 had the same assert-first ordering defect (never exercised in run 1). Warn check removed only after the 100Mb Start (`:319-332`); pdf/mp4 checks kept.

### S05 — queue-scheduler-live (Lane C)
- `S05-queue-scheduler-live.yaml:233` — `^Browser$` tap is now a coordinate point tap (`"17%, 96%"`, nav-label centre on 320×640) — the run-1 failure (header tap at (46,419)). `:414` — `^Downloads$` likewise (`"50%, 97%"`). Why points, not `index: 1`: nav items have no content-description; `index` is scroll-dependent (Settings is a LazyColumn).
- **HELD FOR PARENT DECISION — S05 middle-pause will still fail in run 2:** the pause tap lands ~39 s after the 100Mb Start (pdf-duplicate cycle ~22 s + Downloads tap ~4 s + battery dismiss ~4 s + waits, on top of two ~6.5 s skipped warn checks) vs the ~24 s flight — the unconditional `Pause` wait will time out. Recommended fix (same as S02): start the 100Mb file **last** (pdf, pdf-duplicate, then 100Mb), so the pause lands ~12 s after its Start; the header's "middle row" framing then needs reworking (100Mb becomes the top row, but it is still the *only running row*, so the Pause tap still provably hits it). Header still cites the stale ~95 s arithmetic — the follow-up must update it with the reorder. Not done in this batch: re-timing was scoped to S01–S04 and the reorder changes S05's documented "middle one" design.

### S07 — search-navigate-immediately (Lane D)
- Dropped `point: "99%, 50%"` from **four** omnibox taps (old lines 132, 154, 166, 190 — the task named three; a fourth identical pattern at old 152-154 was dropped too). Centre tap now; focus selects all. Stale comments prescribing the right-edge tap updated. Placeholder asserts (136/157/170/194) untouched — correct page-variant string.

### S08 — background-kill-during-load (Lane D + coordinator addendum)
- Alive-check #2 now gates on the omnibox URL first (`:202-207`): `extendedWaitUntil visible "^https://github\\.com.*$"` + `assertVisible` of the same, then `assertVisible: "GitHub"` as page-content proof — now meaningful, not vacuous (the URL gate proves a loaded github.com tab, not the NTP shortcut row). `.*$` suffix so a trailing slash/path still matches. The `^1$` + `.*GitHub.*` card asserts (old :203-207) left unchanged — fine once the tab survives.
- **Coordinator addendum:** dropped the 99% point at old `:167` (w3schools omnibox tap before the kill beat) — same hazard class as S07.

### S09 — many-tabs-back-forward (Lane D + coordinator addendum)
- `scrollUntilVisible` (indexed `element` map `{text: "Example Domain", index: 2}`, DOWN, 30000, `centerElement: true`) before the index-2 tap (new `:288-293`); same for the close — `scrollUntilVisible` `{text: "Close tab", index: 2}` (new `:382-387`). Index mapping (tab 5 = example.net) unchanged.
- **Coordinator addendum:** dropped the 99% point at old `:323` (back-navigation chain omnibox tap) + corrected the comment that prescribed the right-edge tap.

### S10 — sniffer-grabber-hard (Lane D)
- Line 236 `pressKey: back` replaced with `- tapOn: "Close Grabber"` (new `:240`, hierarchy-proven at [271,73][293,95]), followed by `waitForAnimationToEnd`. Dropped the 99% point at old lines 238-240 (centre tap on `^https://examp.*$`). Sniffer assertions untouched.
- **Coordinator note:** the `pressKey: back` at `:354` (leave the Grabber after the download leg) needs NO flow change — with Lane A's app fix, Back now closes the Grabber via `handleBack()`, so that step works as the flow intends.

### S13 — queues-scheduler-hard (Lane D)
- Inserted `scrollUntilVisible: element "Sim Queue B", direction DOWN, timeout 30000, centerElement: true` + `waitForAnimationToEnd` before the post-Rename-Cancel asserts (new `:302-309`) — the pattern the flow already uses elsewhere. Queues not renamed ("SIM" vs "Sim" autocapitalization is not the failure cause; Maestro matching is case-insensitive here).

### S14 — storage-downloads-manage-hard (Lane D)
- Storage-screen scroll element and assert now use `".*pdf\\.pdf.*"` (new `:276`, `:282`) for the combined node `"pdf.pdf — 423.8 KiB"`. Header's false claim corrected. All 11 bare `"pdf.pdf"` asserts on the Downloads list/detail screen left unchanged (filename is its own node there).

### S12 flow — settings-hard (Lane D, verify only)
- **VERIFIED CONSISTENT, NO CHANGE** against the Wi-Fi-only ON default: header defaults (:101-113), line 232 asserts `.*Wi.Fi only.*` (TRUE footer), pauseOnMobile 3-flip block (:318-336, ON→OFF→ON→OFF), persistence round-trip (:811-816), restore tap (:839) + `.*Wi.Fi only.*` (:848). All other flip sequences consistent with their stated defaults. No step assumes the false default — no re-base needed.

### Bottom-nav audit (Lane C) — 5 hazardous taps fixed
Full audit of all 15 flows: **33** `^Browser$`/`^Downloads$`/`^Settings$` text taps. The other 28 are safe as text taps (they execute from Browser/Downloads/Queues screens, where only the nav item can match — no `SETTINGS` section header exists). Fixed (coordinate point taps):
| File:line | Tap | Screen at tap |
|---|---|---|
| S05:233 | `^Browser$` → `"17%, 96%"` | Settings (back from Scheduler) — the run-1 failure |
| S05:414 | `^Downloads$` → `"50%, 97%"` | Settings |
| S12:796 | `^Browser$` → `"17%, 96%"` | Settings (scrolled to ADVANCED) — latent |
| S14:300 | `^Downloads$` → `"50%, 97%"` | Settings (back from Storage) — **live bug**: header is match #0 |
| S15:456 | `^Browser$` → `"17%, 96%"` | Settings (after engine picker) — **live bug** |

### Placeholder note (recorded, no fix)
Both omnibox strings are real and state-dependent (loaded page → "Search or type a URL"; home/new tab → "Search Google or type URL", `OmniboxBar.kt:387-392`). No fix in this batch relies on a single placeholder string.

## Verification evidence (lanes + coordinator)
- **Kotlin:** Lane A compile chain `~/workspace/lane-a-compile-chain.sh` (5 steps, all exit 0, 0 errors: fulguris-main, fulguris-test, app-neostate, app-neodmapp, app-test). Lane B `~/workspace/tmp/simrun1-laneb/compile.sh` (8 steps, all exit 0, 0 errors: feature-browser, core-data, feature-downloads, app main + tests). Compilation only — no test execution in lanes.
- **YAML:** all 15 flows + `config.yaml` parse cleanly (`yaml.safe_load_all`, coordinator re-ran: ALL PARSE OK); structural read-back per changed step (battery index < row-wait, chip runFlow present, point taps at the 5 audit sites, 0 `point:` lines left in S07/S08/S10 commands).
- **Coordinator-verified markers from disk:** S08 `committedUrl :418` / `pendingNavigationTarget :436` / `getModel :1325` / `saveState :1349,1353`; `WebPageClient :610,760`; `handleBack :2812-2813`; `NeoDmApp :179`; `MidLoadSessionSaveTest.kt` + `NeoStateBrowserTest :330,351,368`; S11 `aboveList :93,622,655` + test `:406`; S12 `?: true` + `SettingsTest :84` + `DataModuleTest :160-163`; S15 `shouldSuppressHandoff :103-122` + host wiring `:2642-2660` + tests `:283,617,631,646`; S01 battery dismiss before row assert (read-back); S02 chip path + tab close; 5 point taps; S07 0 points; S08 URL gate `:202-207`; S09 scrolls `:288,382`; S10 Close Grabber `:240`; S13 scroll `:302-309`; S14 wildcard `:276,282`.
- **Scope:** only the files named above changed (flow mtimes 12:09–13:14 UTC; S11/S06 untouched — no flow changes needed there). Diagnostics fix, `ci.yml`, workflows untouched. Proven fixes from the fix batch / CI-fix-35/36 kept in the tree.

## For the parent — before sim run 2
1. **Parent decision needed: S05 middle-pause reorder** (see §S05 above) — start 100Mb last + header rework. Without it, S05 will fail honestly at the Pause wait in run 2.
2. **Parent Gradle verification:** `:core-engine` FULL + `:fulguris-core` + `:app` scoped + `:feature-browser` + `:core-data` + `:feature-downloads` scoped + `assembleDebug` (TMPDIR on roomy disk, as before). New tests to watch: `MidLoadSessionSaveTest` (5 legs), `NeoStateBrowserTest` S10 legs, `BrowserChromeUiTest` S11 leg, `SettingsTest` S12 leg, `DataModuleTest` S12 assert, `DownloadHandoffTest` (4 legs), `FulgurisBrowserHandoffTest` S15 legs.
3. Then ONE push → CI → sim run 2 (cap 70). No release APK (owner order 13:26 PKT).
