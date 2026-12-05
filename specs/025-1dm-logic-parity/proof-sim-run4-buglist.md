# NeoDM Sim Run 4 — Buglist & Diagnosis

- **Run:** GitHub run **47446422107**, head **`3ad53376`** (the sim run 3 fix batch), completed **FAILURE 2026-12-05 04:45 PKT** (~21 min, cap 70).
- **Artifact:** `~/workspace/e2e-sim-run4/` (results.txt, `maestro/*.console.log` + `*.xml`, `logcat-*.txt` slices, `screenshot-after-*.png`).
- **Result:** stage1 PASS, **S13 PASS only — 14/15 flows FAIL** (run 3: 5/15 pass; run 4 is a REGRESSION, not progress).
- **Crashes:** **0** — cumulative `logcat.txt` has 0 `FATAL EXCEPTION` lines; all 15 slices also 0. (The only crash-like line is Maestro's own instrumentation crashing in S01 *after* the flow had already failed.)
- **Diagnosis by:** Emulator Testing coordinator + 2 lanes. Lane notes: `~/workspace/simrun4-diag-laneA.md` (per-flow evidence), `~/workspace/simrun4-diag-laneB-research.md` (Maestro/Compose visibility mechanism, with source URLs).
- **Scope:** diagnosis only — no code fixed, no push, no CI/E2E run, no SSH/VPS, no release APK.

## Headline

**One single regression kills 12 of the 14 failures, and it was introduced by the run-3 fix batch itself.** The run-3 S07 fix moved the omnibox placeholder `Text` out of `BasicTextField`'s `decorationBox` into a sibling `Text` behind the field (`OmniboxBar.kt:333-334`). That fixed the Compose-layer recomposition problem (the S07 test passes locally) but made the placeholder **invisible to Maestro and to screen readers**: Compose's accessibility layer *prunes* a semantics node whose bounds are fully covered by a later-drawn sibling with important semantics — and the transparent `BasicTextField` (declared after the `Text`, `fillMaxWidth()`, same `Box`) covers the placeholder 100%. The screenshot proves pixels; Maestro proves accessibility-tree membership. The two disagree by design.

**The run-3 Pause fix is UNPROVEN by run 4** — no flow ever reached a download (0 `Added:` lines in all 15 slices, 0 `Toggle download` / `Pause requested` probe lines), so the Pause hoist was never exercised.

**S12 is an independent flow defect** (missing scroll before a below-fold assert). **S15 is pure collateral** of S14's failure (it needs S14's completed `pdf.pdf`).

## Per-flow failure table

Times are the Maestro XML `testcase time`. Failure text is verbatim from the console log / XML `<failure>`. "First omnibox line" = first reference to `"Search Google or type URL"` in the flow's `.maestro-sim/*.yaml`.

| Flow | Result | Time | Failing assertion / error (verbatim) | First omnibox line in yaml | Download reached? | Pause tap? |
|---|---|---|---|---|---|---|
| S01 segmented-pause-resume | FAIL | 48.6 s | `Element not found: Text matching regex: Search Google or type URL` | `:147` tapOn | No | No |
| S02 concurrent-downloads | FAIL | 25.7 s | same | `:172` tapOn | No | No |
| S03 pause-kill-relaunch-resume | FAIL | 25.8 s | same | `:146` tapOn | No | No |
| S04 cancel-readd-duplicate-retry | FAIL | 25.4 s | same | `:165` tapOn | No | No |
| S05 queue-scheduler-live | FAIL | 43.7 s | same | `:259` tapOn (after schedule enable + queue creation, :197–246) | No | No |
| S06 tab-churn-alive | FAIL | 25.7 s | same | `:115` tapOn | No | No |
| S07 search-navigate-immediately | FAIL | 25.1 s | same | `:122` tapOn | No | No |
| S08 background-kill-during-load | FAIL | 25.4 s | same | `:140` tapOn | No | No |
| S09 many-tabs-back-forward | FAIL | 26.0 s | same | `:185` tapOn | No | No |
| S10 sniffer-grabber-hard | FAIL | 25.7 s | same | `:170` tapOn | No | No |
| S11 bookmarks-history-hard | FAIL | 40.8 s | same | `:193` tapOn (after empty-Bookmarks asserts, :165–184) | No | No |
| S12 settings-hard | FAIL | 121.2 s | `Assertion is false: "MANUAL RULES" is visible` | — none (0 occurrences in yaml) | No (n/a) | No (n/a) |
| S13 queues-scheduler-hard | **PASS** | 118.6 s | — | — none | No (UI-only flow) | No (n/a) |
| S14 storage-downloads-manage-hard | FAIL | 25.5 s | `Element not found: Text matching regex: Search Google or type URL` | `:174` tapOn (before pdf.pdf download, `:176`) | No | No |
| S15 help-diagnostics-return-later | FAIL | 38.2 s | `Assertion is false: "pdf.pdf" is visible` | `:265` assert (never reached; failed at `:239`) | No | No |

Notes: the 12 omnibox failures are all the same error text; times cluster at ~25 s (one Maestro timeout) except S01 (48.6 s), S05 (43.7 s) and S11 (40.8 s), which did prior work before the first omnibox interaction. S05 and S11 prove the point: both did real work first (schedule enable + queue creation; empty-Bookmarks asserts) and then died at the first omnibox tap — one gate, not per-flow bugs. Console logs are terse (5 lines each); the failing step is identified by matching the error to the flow yaml's first omnibox interaction. Every logcat slice contains exactly 6 `NeoDM/` lines, all session-start — the app emits no download/progress/pause log lines at all in run 4 (unlike run 3, where S01's logcat had an `Added:` line + `100Mb.dat` loadUrl/intercept).

## Bug 1 (P0, APP BUG — regression from the run-3 fix batch): omnibox placeholder pruned from the accessibility tree

### The failure

12 flows (S01–S11 + S14) fail at their first omnibox interaction with `Element not found: Text matching regex: Search Google or type URL`. Each flow's first step after launch/onboarding-dismiss is `tapOn: "Search Google or type URL"` — the NTP hero omnibox placeholder. In run 3 the identical flows found the identical text (5 flows passed, S01 reached a download).

### What actually changed (verified from the commit)

Commit `3ad53376` (16 files, verified via the GitHub API) changed `OmniboxBar.kt` +105/−78. The placeholder moved:

- **Run 3 (head `548edaed`, verified by fetching the file at that ref):** placeholder `Text` lived inside `BasicTextField`'s `decorationBox = { inner -> if (field.text.isEmpty()) { Text(...) } inner() }` — a *descendant* of the field.
- **Run 4 (head `3ad53376`, current tree `OmniboxBar.kt:333-334`):** placeholder `Text` is a *sibling* behind the field inside `Box(Modifier.weight(1f))` — `Text(...)` declared first, `BasicTextField(..., Modifier.fillMaxWidth(), ...)` declared second, so the field draws on top. The field's background is transparent, so the placeholder is visually visible.

The NTP state path is sound (verified from source): fresh NTP → `isPage = false` (`BrowserScreen.kt:90`, `pageUrl == null`), hero omnibox is `OmniboxBar(state)` with `showLock = false` (`BrowserScreen.kt:402`), so the placeholder is `"Search ${state.searchEngineName()} or type URL"` = `"Search Google or type URL"` (`NeoState.kt:1159`, default engine id `"google"`). The field is blank on the NTP (`field` initialises from `state.pageUrl.orEmpty()`, `OmniboxBar.kt:196`), so the `if (field.text.isBlank())` gate (`:333`) is satisfied. No focus gate on the placeholder (the focus-state alternative is ruled out from source).

### Root cause: Compose occlusion pruning (mechanism — high confidence, ~80%; decisive confirmation still owed, see below)

Compose's own accessibility implementation notes document **pruning**: a semantics node is removed from the accessibility tree when *"every pixel of the node bounds is covered by visible nodes with important semantics that are above it in placement order or z-order."* The occlusion test is **geometric (bounds-based)** — the only graphics property Compose accessibility considers is `alpha = 0f` on the node *itself*. A `BasicTextField` with a transparent background, declared after the `Text` in the same `Box` with `fillMaxWidth()`, still fully covers the placeholder's bounds, so the `Text` node is pruned: no `AccessibilityNodeInfo` ever exists for it. Maestro/UiAutomator only see the accessibility tree, never pixels — hence "Element not found" while the screenshot shows the text.

Sources (full list + URLs in Lane B's file): Compose a11y implementation notes (pruning section, android.googlesource.com), `SemanticsOwner.forEachUncoveredSemanticsNode` API ("nodes … that aren't completely covered by siblings drawn on top of them"), Maestro docs (Compose = semantics-tree inspection; results filtered for visibility), UiAutomator dump code skipping `!isVisibleToUser()` children.

This mechanism exactly predicts the before/after difference: inside `decorationBox` the placeholder is a descendant of the field (merged into / exposed under the field node, not a covered sibling) → found; as a sibling behind the field → pruned → not found.

### What the screenshots prove — and what they do NOT prove

- `screenshot-after-S01.png` shows the NTP with the placeholder **rendered** ("Search Googl…" with ellipsis) in the hero pill, next to the G mark, mic and scan icons. The node exists in the composition and has non-zero width. Screenshots are 320×640 px — the emulator display is 320 px wide, the same effective width as the Robolectric harness.
- **The visible truncation is NOT the cause of the Maestro miss.** Maestro matches against the accessibility node's full text property, not the rendered/ellipsized pixels. Run 3 is the control experiment: the same 320 px viewport, the same truncated rendering, the same exact-text flow selector — and the flows FOUND the text, because the node was in the accessibility tree (decorationBox). Truncation is visual only; it cannot explain a total miss. (Whether Compose `Text` carries its full string in semantics when ellipsized is UNPROVEN at source level, but run 3 empirically proves the truncated rendering is matchable when the node exists.)
- **The 320 px pill collapse (run-3 open item) is a different defect and is NOT the cause here.** On the NTP the hero bar has no Back/lock/shield, so the pill is ~114 dp and the placeholder renders. The toolbar-variant collapse (pill → 0 px with Back + lock + shield at 320 px) remains open for the next batch / UI lane; it did not cause any run-4 failure.

### Accessibility impact (real product defect, not just a test issue)

Occlusion pruning affects screen readers exactly as it affects Maestro: **TalkBack users also cannot reach the NTP placeholder** in the run-4 build. The run-3 fix traded a Compose recomposition problem for an accessibility regression. Any fix must restore the placeholder to the accessibility tree, not merely give the flows a different selector.

### Test gap (why this shipped uncaught)

`OmniboxLayoutTest.kt` has 4 tests, **all page-variant** (placeholder `"Search or type a URL"`, `showLock = true`). **Nothing covers the NTP variant** (placeholder `"Search Google or type URL"`, `showLock = false`). The S07 test proves the placeholder returns after double-erase in the page variant only. The NTP variant — the one every sim flow taps first — had zero coverage, so the regression shipped with a green local gate.

### Confirmation still owed (UNPROVEN — the decisive experiment)

The pruning mechanism is documented and predicts all observations, but it is not yet *proven* on this app's tree. Decisive test (no code change needed): `uiautomator dump` / Maestro Studio hierarchy on the failing NTP screen — search for `"Search Google or type URL"`. **Absent entirely → pruning confirmed. Present as a node → pruning refuted** (pivot to Maestro matching/visibility: whole-text regex, `enabled`/`visible` filters, focus state). The same dump on the previous build should show the text under the field node.

A temporary probe test has been written for the parent to run (subagents cannot run Gradle): `app/src/test/java/com/neodm/ui/screens/OmniboxNtpProbeTest.kt` — renders the NTP variant (`NeoState()` fresh, `pageUrl == null`), prints the merged + unmerged semantics trees and the placeholder node's bounds, then asserts it is displayed. **Expected outcome under the pruning hypothesis: the probe PASSES** (the node exists in the Compose semantics tree; pruning happens at the accessibility projection, which Robolectric does not apply) — a pass confirms the node exists at the Compose layer and the loss is at the accessibility layer. A FAIL would mean the mechanism is different (node absent / zero bounds in composition). **Delete the probe file after the run.**

### Fix (Bug 1)

**Primary (recommended): put the placeholder back inside `decorationBox`** — the framework-blessed pattern (`TextFieldDecorator` exists precisely so decorations such as placeholders are part of the field) and the previously working arrangement. `OmniboxBar.kt:333-344`: move the `if (field.text.isBlank()) { Text(...) }` block back into a `decorationBox = { inner -> …; inner() }` parameter on the `BasicTextField`, and remove the sibling `Box` wrapper.

**Then prove both bugs are fixed by one revert:** re-run `OmniboxLayoutTest` (all 4 tests, incl. the S07 double-erase test) — if it passes, the decorationBox non-recomposition hypothesis from run 3 was wrong (or the re-apply guard / erase-aware fix already covers it) and the revert fixes both S07 and run 4. **If the S07 test FAILS on the reverted tree**, the decorationBox recomposition problem is real and the fix lane must solve both constraints at once (placeholder recomposes when the field empties AND stays in the accessibility tree) — e.g. a `decorationBox` that reads the field state through a snapshot-stable path, or keying the decoration content on `field.text` — and must prove it with the S07 test + a new NTP-variant test before pushing. Do NOT ship a revert that re-breaks S07.

**Do NOT "fix" it by adding a `testTag` to the covered sibling `Text`.** A pruned node has no `AccessibilityNodeInfo` at all, so there is nothing for the tag to attach to in Maestro's view.

**Flow-side hardening (secondary, after the app fix):** prefer `id:` selectors for the omnibox field (tag the `BasicTextField` + `testTagsAsResourceId = true` at the root) and use `.*Search Google or type URL.*` regexes where text selection remains, since Maestro text selectors must match the whole node text. **But no flow change is needed for the 12 flows if the decorationBox revert works** — run 3 proved the exact-text selectors match the decorationBox arrangement.

**New tests (required with the fix):** an NTP-variant test in `OmniboxLayoutTest.kt` — fresh `NeoState()` (no tabs, `pageUrl == null`), assert `onNodeWithText("Search Google or type URL").assertIsDisplayed()`. This is the test that would have caught the regression.

## Bug 2 (S12 — FLOW DEFECT, independent): "MANUAL RULES" asserted without scrolling

- **Failure:** `S12-settings-hard.yaml:431` — `assertVisible: "MANUAL RULES"` (flow ran 121.2 s; the only flow besides S13 to run past ~50 s).
- **Evidence:** the flow contains **zero** references to the omnibox placeholder — the Bug 1 blocker cannot be the cause. The Ad-blocker screen **did** open: `extendedWaitUntil: visible: "FILTER LISTS"` (`:426-428`) passed, `assertVisible: "Ad-blocker"` (`:429`) and `"FILTER LISTS"` (`:430`) passed. `screenshot-after-S12.png` shows the screen rendering correctly (FILTER LISTS + 1DM filters, EasyList, uBlock, AdGuard, EasyPrivacy, Peter Lowe's, list continuing below the fold). Source: `AdBlockerSettingsScreen.kt:66` `SectionTitle("FILTER LISTS")`, `:97` `SectionTitle("MANUAL RULES")` — the section exists and renders unconditionally when the controller is non-null (lists rendered, so it was non-null). MANUAL RULES sits below a 7+-row filter list + licence note, i.e. **below the fold** on this 320×640 viewport. The flow asserted it (and the following `.*Add a rule.*`, `HIDE ELEMENT`, `TRACKER LIST`, `WHITELIST` asserts at `:432-436`) **without any `scrollUntilVisible` first** — the pattern it uses everywhere else in the same file (e.g. `:418-421` scrolls to `Ad-blocker` before tapping it).
- **Classification:** flow defect, not an app bug. Whether MANUAL RULES renders correctly after scrolling is **UNPROVEN** by run-4 evidence (no scroll was attempted).
- **Fix:** insert before `:431` a `scrollUntilVisible: element: "MANUAL RULES", direction: DOWN, timeout: 30000, centerElement: true` + `waitForAnimationToEnd`. The four following asserts are in the same section block; if any still fails below the fold in run 5, add scrolls for those too. (This step was never exercised before — in run 3, S12 failed earlier at the settings-toggles assert block, so the run-3 fix is what let the flow reach the Ad-blocker screen.)

## S15 — PURE COLLATERAL of S14 (no independent failure)

- **Failure:** `S15-help-diagnostics-return-later.yaml:239` — `assertVisible: "pdf.pdf"` (after `extendedWaitUntil` at `:237`), at the pre-kill sanity check.
- **Evidence:** the check needs S14's completed `pdf.pdf` (S15 header `:42-44`: "it needs the completed pdf.pdf from S14"; "the S14→S15 order is LOAD-BEARING"). S14 died at 25.5 s on its first omnibox tap (`S14-...yaml:174`), the step immediately before `inputText: "https://www.pdf995.com/samples/pdf.pdf"` (`:176`) — no download ever started. `screenshot-after-S15.png` confirms an empty Downloads list ("Nothing here yet. Tap + to add a link."). Logcat-S15: 0 `Added:`. S15's own omnibox assert (`:265`, after opening a new tab) was never reached.
- **Fix:** none — re-run after S14 passes. S15's later legs (bookmark fixture, kill/relaunch persistence, diagnostics) remain **UNPROVEN**.

## Pause fix — UNPROVEN (never exercised)

- `Toggle download` (`NeoState.kt:3940` probe) — 0 lines in every slice and cumulative. `Pause requested` (`NeoViewModel.kt:208` probe) — 0 lines everywhere. `Added:` (download enqueued) — 0 lines everywhere (run 3 had one in S01). No flow reached a download row, so no Pause tap was possible.
- **The run-3 Pause hoist is neither proven nor disproven by run 4.** Any claim about Pause working or failing in run 4 would be a guess. Run 5 is the discriminator — but only if Bug 1 is fixed so flows reach a download.
- **Phone bugs (verdict #3) status unchanged:** Bug A (tab-load crash) — not reproduced in any sim run (0 crashes in 4 runs; caveat: S07's mid-load stress beats never executed). Bug B (pause → never resumes) — still open, still unproven in the emulator. Both still need phone evidence once a build with the diagnostics fix reaches the owner's phone (release only when he asks — 13:26 PKT order).

## What run 4 proves / does not prove

- **Proves:** (a) the sibling-placeholder arrangement is unfindable by Maestro on the NTP — a regression vs run 3; (b) S13's queues/scheduler UI passes end-to-end (118.6 s) without the omnibox; (c) Settings navigation and toggles work up to the Ad-blocker screen; (d) zero app crashes across all 15 flows.
- **Does not prove:** Pause/resume (never reached), any download path, sniffer/Grabber, bookmarks/history population, S12's later legs, or anything in S15 past `:239`. S13's PASS does not prove any download path (UI-only flow, zero downloads).

## §Fix — concrete fix list for the next batch

| # | Item | Type | Fix (file + line) | Verification |
|---|---|---|---|---|
| 1 | Omnibox placeholder pruned (12 flows) | **App bug, P0** | `OmniboxBar.kt:333-344`: move the placeholder `Text` back into `BasicTextField`'s `decorationBox`; remove the sibling `Box` wrapper. Re-run `OmniboxLayoutTest` (all 4) — if the S07 test fails on the reverted tree, solve both constraints at once (see Bug 1 fix text) instead of shipping a revert that re-breaks S07. Add an NTP-variant test (`"Search Google or type URL"` displayed on a fresh `NeoState()`) to `OmniboxLayoutTest.kt`. | S07 test green + new NTP test green locally; sim run 5 flows reach downloads (S01 `Added:` line returns) |
| 2 | S12 MANUAL RULES below the fold | Flow defect | `.maestro-sim/S12-settings-hard.yaml`: insert `scrollUntilVisible: "MANUAL RULES"` (DOWN, 30000, centerElement) + `waitForAnimationToEnd` before `:431` | Run 5: S12 passes the Ad-blocker assert block |
| 3 | S15 pdf.pdf missing | Collateral | None — re-run after S14 passes (S14→S15 order is load-bearing) | Run 5: S15 passes its `:239` pre-kill check |
| 4 | NTP probe test (temporary) | Diagnosis | Parent: run `OmniboxNtpProbeTest` (written at `app/src/test/java/com/neodm/ui/screens/OmniboxNtpProbeTest.kt`), read the merged/unmerged tree + placeholder bounds from the XML `system-out`, then **delete the file**. Expected under the pruning hypothesis: probe PASSES (node exists in semantics; loss is at the accessibility projection). | Probe output in the run-5 verification record |
| 5 | Confirm pruning by dump (optional, no code) | Diagnosis | `uiautomator dump` on the failing NTP screen (current build): `"Search Google or type URL"` absent → pruning confirmed; present → refute and pivot to Maestro matching/visibility | Dump result recorded before the fix batch if done |

## Open items carried forward (not fixed in this batch)

- **Stall-ladder LINK_REFRESH has no timeout** (run-3 named defect): `StallLadder.run` step 3 + `BrowserLinkRefresher.refresh()` wait forever for a capture — same stranded-forever shape as B-1. Next batch.
- **320 px toolbar pill collapse** (run-3 open item): omnibox pill measures 0 px when Back + lock + shield all show at 320 px effective (proven by the parent's Robolectric probe: field bounds 0,0,0,0). NOT the cause of any run-4 failure (NTP hero bar has no such chrome) — still open for the UI lane.
- **Omnibox dropdown full-width Popup + toolbar-Row inflation ~274 px** (run-3 Lane B open items, UI lane).
- **S10 MEGA FlowRow wrap edge; DownloadsScreen.kt:91 FAB padding nit** (run-3 open items).
- **Phone verdict #3's 3 unanswered diagnosis questions** (asked 2026-12-04 12:21 PKT, still unanswered).
- **CI-fix-37 NOT implicated** in any run-4 failure. **All run-2 fixes HELD** (S08/S11/S14's run-2 fixes were never reached in run 4, so they are unproven here, not broken — S13's pass and S12's progress past the run-3 failure point are consistent with them holding).

## §Fix — batch record (Development coordinator, 2026-12-05 05:15 PKT)

All four §Fix items done in ONE batch, two lanes in parallel (Lane A: omnibox, Lane B: stall-ladder) + coordinator-owned S12 YAML fix. No push, no CI/E2E run, no SSH/VPS, no release APK. Subagents cannot run Gradle — verification is kotlinc-only where available; the parent runs all Gradle tests next (the gate the batch must pass before push: `:app` scoped incl. OmniboxLayoutTest 5 tests, `:core-engine` incl. ChaosTest 3 new legs, assembleDebug).

### 1. P0 app bug — omnibox placeholder back into decorationBox (Lane A)

- **What:** `app/src/main/java/com/neodm/ui/screens/OmniboxBar.kt` — the sibling `Box(Modifier.weight(1f))` wrapper is removed (:333-341 deleted); `BasicTextField` is now a direct child of the pill `Row` with `Modifier.weight(1f)` (:363, replacing `fillMaxWidth()`); the placeholder `Text` moved back inside `decorationBox = { inner -> ...; inner() }` (:422-432), gated on `field.text.isBlank()`. `focusRequester` + `onFocusChanged` (incl. the 150 ms select-all re-apply + erase-aware guard) are byte-identical. The run-3 S07 comment block (:318-340) is rewritten to record the revert and why.
- **Why:** the run-3 sibling arrangement was pruned from the accessibility tree — the transparent `BasicTextField` covering the placeholder 100% left no `AccessibilityNodeInfo`, so Maestro/UiAutomator (and TalkBack) could not find "Search Google or type URL" on the NTP even though it rendered. Inside `decorationBox` the placeholder is part of the field's own semantics, so it is exposed, not a covered sibling. This matches the idiom already used in `BrowserLibrary.kt:192` and `Overlays.kt:241`.
- **Both-constraints verdict (plain revert, NO forcing mechanism):** Lane A reasoned (a) the `decorationBox` lambda reads `field.text`, a snapshot `State`, so its recomposition scope is subscribed to it — when the field empties, the bar recomposes (it also reads `field.text` for `historyRows`/`dropdownOpen`) and the field recomposes with it, re-invoking `decorationBox`; there is no framework mechanism by which the outer scope recomposes while the decoration lambda stays stale. (b) The run-3 evidence is fully explained by the gate change alone: history rows render on `isBlank()`, the run-3 placeholder was gated on `isEmpty()` — a whitespace residue produces exactly the observed symptom. The revert keeps the `isBlank()` gate. (c) The run-3 hypothesis was never tested at unit level — the S07 unit test was written against the sibling tree. The parent-run `OmniboxLayoutTest` is the discriminator: if S07 fails on the reverted tree, the recomposition problem is real and a forcing mechanism is warranted then. Any forcing mechanism now would be speculative and risky (`key()`-ing the field is forbidden — focus/selection loss).
- **Test:** `app/src/test/java/com/neodm/ui/screens/OmniboxLayoutTest.kt:95-112` — new NTP-variant test `ntp omnibox shows the search-engine placeholder on a fresh state (sim run 4)`: fresh `NeoState()` (no tabs, `pageUrl == null` → NTP, hero `OmniboxBar` with `showLock=false`), asserts `onNodeWithText("Search Google or type URL").assertIsDisplayed()`. Grounding: `NeoState` defaults `searchEngineId = "google"` (`NeoState.kt:1156`). All 4 existing tests byte-identical.
- **Verification:** `kotlinc` is NOT installed on this VM, so Lane A could not run a compiler check — verified by re-reading edited regions (brace/paren balance 0/0 in the test file; `OmniboxBar.kt` +1 brace is pre-existing, the string literal `"{"` at :104; `decorationBox` signature + `Modifier.weight(1f)` match codebase idiom; zero remaining sibling `Box(Modifier.weight(1f))`). Coordinator verified from disk: `decorationBox` at :422, `weight(1f)` at :363, no `Box(Modifier.weight` remains, NTP test at :96. **NOT verified without Gradle:** `OmniboxLayoutTest` execution — especially the S07 discriminator (placeholder returns after tap + double-erase on the reverted tree?) and the new NTP test. Parent to run.

### 2. Flow defect — S12 MANUAL RULES scroll (coordinator)

- **What:** `.maestro-sim/S12-settings-hard.yaml` — `scrollUntilVisible: element "MANUAL RULES", direction DOWN, timeout 30000, centerElement: true` + `waitForAnimationToEnd` inserted before the `:431` assert (now :440), with an explanatory comment (:431-434).
- **Why:** the section is real (`AdBlockerSettingsScreen.kt:97`) but sits below a 7+-row filter list + licence note, below the fold on the 320x640 viewport; run 4 asserted it without scrolling. The following asserts (`.*Add a rule.*`, HIDE ELEMENT, TRACKER LIST, WHITELIST) are in the same section block — if any still fails below the fold in run 5, add scrolls for those too.
- **Verification:** `yaml.safe_load_all` PASS — 383 steps (was 381, +2 inserted steps).

### 3. S15 — no fix (collateral)

- Untouched, per the diagnosis. Re-run after S14 passes (S14→S15 order is load-bearing).

### 4. Named defect from run 3 — stall-ladder LINK_REFRESH timeout (Lane B)

- **What:** `core-engine/src/main/java/com/dreamsofts/neodm/engine/StallLadder.kt` — new trailing constructor param `linkRefreshTimeoutMs: Long = DEFAULT_LINK_REFRESH_TIMEOUT_MS` (:119), companion `const val DEFAULT_LINK_REFRESH_TIMEOUT_MS = 300_000L` (:132, the ladder's own constant — deliberately not a reference to the engine's, so the pure coordinator doesn't depend on the engine — but equal to `EngineImpl.DEFAULT_REFRESH_TIMEOUT_MS`). Step 3 (:150-191) now awaits `withTimeoutOrNull(linkRefreshTimeoutMs) { refresher.refresh(download) }`. KDoc (:42-58) documents the bound, the value, and that parent cancellation still propagates. `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt:5447` — `runStallLadder` passes `linkRefreshTimeoutMs = refreshTimeoutMs` (the same constructor param B-1's `launchRefreshAwait` uses); KDoc (:5409-5413) notes the bound. This is the only construction site (:3606 single-stream and :4489 segment both call `runStallLadder`). `BrowserLinkRefresher.refresh()` untouched — the refresher is shared with the B-1 path (already bounded by `launchRefreshAwait`) and its contract (suspend until capture/tab-close/cancel) stays intact; the bound lives at the ladder call site, mirroring B-1.
- **Why:** the ladder's step 3 waited on a capture/tab-close with no timeout of its own, so a refresh that never resolves suspended the worker forever (same stranded-forever shape B-1 fixed for the `REFRESHING_LINK` await). On timeout the step fails honestly: HealLog diagnostic `id=<id> reason=REFRESH_TIMEOUT timeoutMs=<ms>` (B-1 wording, for run-5 logcat proof) + the LINK_REFRESH line records `FAILED: REFRESH_TIMEOUT`, then the ladder continues to mirror → `Failed("STALL_UNRECOVERED")`.
- **Timeout vs prompt-null distinction:** `withTimeoutOrNull` returns null BOTH on its own timeout AND when the refresher itself returns null. A `refreshReturned` flag (set in `.also {}` after `refresh()` returns) distinguishes them — a prompt null fails the step with a plain `FAILED` line, only a real timeout is logged as `REFRESH_TIMEOUT`.
- **Parent-cancellation correction (important — the task brief's reasoning was incomplete):** `withTimeoutOrNull` alone does NOT preserve the interrupt path through this `runStep`, because it rethrows an external `CancellationException` into `runStep`'s `catch (e: Exception)` — and `CancellationException` IS an `Exception` subclass on the JVM, so it would have been swallowed into a `FAILED` step and the ladder would keep healing a download the user paused/cancelled. Lane B added `catch (e: CancellationException) { throw e }` before the `Exception` catch (`StallLadder.kt:233-234`). This also protects the other steps (recycle/reduce/mirror) from swallowing a parent cancel, and matches the `LinkRefresher` contract (must be cancellable, no swallowing of `CancellationException`). On the ladder's own timeout, `withTimeoutOrNull` cancels the refresher's suspend internally, so the production refresher unwinds via its `finally` exactly as under B-1's `withTimeout`. User pause/cancel path unchanged.
- **Tests:** `core-engine/src/test/java/com/dreamsofts/neodm/engine/ChaosTest.kt:323-410` (new `// ---- Sim run 4 fix ----` section, same style/scope as existing legs — `runBlocking`, `RecordingSink`, `sampleRow`): (a) `:326` refresher suspends forever + 200 ms timeout → `Failed("STALL_UNRECOVERED")`, wall time < 5,000 ms, LINK_REFRESH line `FAILED: REFRESH_TIMEOUT`, plus `MIRROR_SKIPPED` + `STALL_FAILED`; `applyRefreshedLink` is a tripwire `error(...)` so it must never run after a timeout. (b) `:357` refresher returns a fresh link after 100 ms inside a 5,000 ms timeout → `Recovered(LINK_REFRESH)`, no `REFRESH_TIMEOUT` line. (c) `:385` ladder runs in an `async` job, `cancel()` mid-refresh → `CancellationException` propagates out of `run()` (asserted via `fail(...)` if it returns); no LINK_REFRESH `FAILED` line, no `STALL_FAILED` line. Imports added: `:21` `CancellationException`, `:25` `async`, `:36` `Assert.fail`. Existing legs use named args only, so the defaulted trailing param leaves them compiling unchanged.
- **Verification:** `kotlinc` is not on PATH, so Lane B used the project's own Kotlin 2.4.21 embedded compiler jar from the Gradle cache + JDK 17, with coroutines 1.11.0 (the version in `libs.versions.toml`). **Compiled the real, edited `StallLadder.kt` — exit 0** (only `kotlin-home` warnings) — against stubs matching the real signatures of `DownloadEntity`, `HealLog`, `LinkRefresher`/`RefreshedLink` plus the real `MirrorProvider.kt`. Then **ran a 4-scenario harness against that compiled class — all 14 checks PASS**, including: timeout case returned `Failed("STALL_UNRECOVERED")` in **223 ms** for a 200 ms timeout with the exact log sequence `RECYCLE FAILED → REDUCE FAILED → DIAG NeoDM/refresh REFRESH_TIMEOUT → LINK_REFRESH FAILED: REFRESH_TIMEOUT timeoutMs=200 → MIRROR_SKIPPED → STALL_FAILED`; happy path recovered; parent cancel propagated with no FAILED lines; a refresher returning null promptly is `Failed` with plain `FAILED`, not mislogged as `REFRESH_TIMEOUT`. Brace/paren/bracket balance 0/0/0 in all three edited files (raw count showed a pre-existing imbalance inside string literals in `EngineImpl.kt` only). Coordinator verified from disk: `DEFAULT_LINK_REFRESH_TIMEOUT_MS = 300_000L` at :132, `linkRefreshTimeoutMs = refreshTimeoutMs` at `EngineImpl.kt:5447`, the 3 test names at `ChaosTest.kt:326/:357/:385`. **NOT verified without Gradle:** full-module compilation of `EngineImpl.kt` and `ChaosTest.kt` (verified only by re-reading edited regions + import/balance checks) and the actual `:core-engine` test run. Parent to run.

### Temporary probe file

- The NTP probe test `OmniboxNtpProbeTest.kt` (parent ran it: PASSED 1/0, log `~/workspace/simfix5-probe.log`) was **deleted by the coordinator** before the lanes started. Nothing else temporary remains.

### Out of scope, untouched

- 320 px toolbar pill collapse (UI lane), Omnibox dropdown Popup + toolbar inflation, S10 MEGA edge, DownloadsScreen FAB padding nit. Run-2 fixes and CI-fix-37 untouched. `BrowserLinkRefresher` / `LinkRefreshFlow.kt` untouched. `PlaylistRefreshTest.kt` untouched.

### Files changed (6)

- `app/src/main/java/com/neodm/ui/screens/OmniboxBar.kt` (placeholder back into decorationBox)
- `app/src/test/java/com/neodm/ui/screens/OmniboxLayoutTest.kt` (NTP-variant test)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/StallLadder.kt` (LINK_REFRESH timeout + CancellationException rethrow)
- `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` (wire `refreshTimeoutMs` into the ladder)
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/ChaosTest.kt` (3 regression legs)
- `.maestro-sim/S12-settings-hard.yaml` (scroll before MANUAL RULES assert)
