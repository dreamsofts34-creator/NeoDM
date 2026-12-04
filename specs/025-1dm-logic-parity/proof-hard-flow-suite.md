# Hard-Flow E2E Suite — Design + Proof

**Date:** 2026-12-04 (after E2E run 8 went ZERO-BUG GREEN: 16/16 PASS, CI green, push ac3715aa).
**Owner order:** separate hard-flow testing round (hardening rule, 2026-12-03 19:40 PKT) — vary the flows in different ways (orders, paths, inputs, edge cases, repeats, back-navigation, interruptions) so no bug of any kind remains. Humanized user behavior throughout.
**Coordinator:** Emulator Testing team (4 lanes). **No push, no CI, no workflow dispatch, no SSH/VPS used.**

## 1. Design

| | Normal suite | Hard suite (this doc) |
|---|---|---|
| Flows | `.maestro/` 01–15 | `.maestro-hard/` H01–H15 |
| Config | `.maestro/config.yaml` | `.maestro-hard/config.yaml` |
| Runner | `scripts/emulator-smoke.sh` | `scripts/emulator-hard.sh` |
| Workflow | `.github/workflows/emulator-smoke.yml` (push + dispatch) | `.github/workflows/emulator-hard.yml` (`workflow_dispatch` ONLY) |
| Artifact | `emulator-e2e` | `emulator-e2e-hard` |
| Results dir | `emulator-smoke/` | `emulator-hard/` |
| Verdict | `E2E PASS/FAIL` | `HARD E2E PASS/FAIL` |

**The green 15-flow suite is untouched** (`.maestro/` mtimes Dec 3; `scripts/emulator-smoke.sh` Dec 3; `ci.yml` md5 unchanged `2d120c1f5a1db367e3f529162310bd91`). The hard suite is a separate directory + runner + workflow; nothing is shared except the toolchain pattern (disk fix, KVM, API 29, Maestro 2.13.0, 60-min cap).

**Humanized behavior modeled (the core of the round):** realistic settle waits (humans pause to read — `waitForAnimationToEnd` after each step), varied tap points (not always dead-centre — e.g. the proven 99% right-edge omnibox tap, left-of-centre NTP taps), natural exploration order (browse around before doing the task), mistakes + recovery (malformed URL corrected in place, typo domain → error card → Back, typo search corrected before submit), hesitation (scroll up/down to look before acting), rapid switching (tabs back and forth, non-monotonic order), repeats (same file twice, pause/resume twice, same screen opened 3×, toggles flipped ON→OFF→ON), back-navigation chains (deep into a screen, back out step by step, then forward again), interruptions (Home → return, kill + relaunch), and state carried across flows (a download/bookmarks/tabs created in one flow, checked in a later one — H14/H15, see §3).

**Locked test targets (kept):** example.com, Google search, thinkbroadband 1MB.zip, pdf995 pdf.pdf (433,994 bytes), W3Schools html5_video.asp + mov_bbb.mp4 (788,493 bytes). **thinkbroadband returns 403 to the emulator** (UK-only, no automated downloads — proven by run 8's captured body); hard flows assert the HAND-OFF/editor flow for it, never raw byte transfer. pdf995 is the download that actually completes (run 8: `Completed: pdf.pdf`). All download test files stay ≤ ~1 MB.

## 2. Per-flow table

| Flow | Human behavior modeled | Edge case / bug class hunted | Key assertions |
|---|---|---|---|
| H01 launch-interrupted | Interrupted mid-browse (Home), return, killed + relaunched | Session lost on background/kill; re-onboarding a returning user; crash on restored state | `Example Domain` + tab count `^1$` survive warm return and kill+relaunch |
| H02 omnibox mistakes | Malformed URL, typo domain, empty submit, typo search corrected | Mangled-URL submits (S-11 class); missing error card; Back exiting the app; empty-submit navigation | `Couldn't load this page` + `ERR_NAME_NOT_RESOLVED` cards; NTP after empty submit; corrected query `example domain` + `Google` |
| H03 download repeat | Editor Cancel then retry; same file twice; pause/resume twice | Cancel leaving a phantom row; duplicate handling; sticky pause/resume | Empty list after Cancel (`.*Nothing here yet.*`); row after Start; second Start works (no dedupe in hand-off path — source-proven) |
| H04 tab chaos | 4 tabs, rapid non-monotonic switching, back chain, close middle tab | Wrong-tab switch; destroyed WebView; back/forward desync; wrong-tab close; lying tab count | `^4$` → `^3$` → `^2$`; each tab's page intact after switches/closes |
| H05 search hard | Typo search corrected; engine switch to DuckDuckGo and back; empty submit; 62-char query | Correction leaving a tail; engine switch not taking effect; empty-submit navigation; long-query truncation | Corrected query in box; DDG results + renamed placeholder; NTP after empty submit; long query held |
| H06 bookmarks/history hard | Empty libraries first, browse 3 sites, bookmark all, reopen one, step back | Stale empty states; dropped bookmark saves; wrong title/host; missed visits; Back exiting app | `No bookmarks yet` / `No history yet` empty states, then all 3 titles+hosts listed; reopened page loads |
| H07 downloads manage hard | Queue of 3, pause/resume ×2, detail open/back ×2, remove + re-add | Queue corruption on back-to-back enqueues; wrong-row pause/resume; remove deleting wrong row; re-add refused | All 3 rows listed; `Paused` flips twice; selective removal (others stay); re-added row back |
| H08 download detail hard | Re-check failed detail 3×, Retry, inspect finished detail | Detail corruption on repeat open/back; Retry doing nothing / wrong URL; wrong completed total/host | `Host` + host asserted each open; Retry accepted (re-enqueues from scratch — source-proven, no editor); pdf total `.*423\.8 KiB.*` |
| H09 sniffer hard | Media-less page first, scroll video page, Grabber search + clear, Grabber download | False positives on media-less pages; broken Grabber empty state; broken search filter/clear; Grabber Download dead | Grabber empty string on example.com; filtered `mov_bbb.mp4` row; editor opens from Grabber; `mov_bbb.mp4` listed in Downloads |
| H10 scheduler hard | Flip switch ON→OFF→ON, day chips, second queue card, Data cap poke, back chain | Switch state corruption; day-chip save crash; second card not composing; back landing wrong | Switch responds after 3 flips; `Tue`/`Wed` chips; `Synchronization` card visible; back lands Scheduler → Queues → Settings |
| H11 queues hard | Create 2 queues back-to-back, real download, live counts, Stop/Start | Second create corrupting list; stale counts; Stop not pausing / Start crashing on live download | Both `Hard Queue` rows listed; counts move off `0 running · 0 queued`; Stop/Start respond without crash |
| H12 downloads + scheduler | Enable schedule, start download, toggle schedule OFF mid-download | Scheduler breaking once a download is active; settings round-trip losing navigation | Schedule ON + row listed; switch still responsive after download started; OFF accepted mid-download |
| H13 storage with real files | Download first, then check storage | Accounting that only works empty; biggest-files never populating; fresh files as auto-delete candidates | Total not `Downloads use 0 B`; `pdf.pdf` under Biggest files; `Auto-delete old files (0)` still 0 |
| H14 return later | Come back later, expect everything still there | Persistence that only works within one session | **STATE-DEPENDENT, `clearState: false`:** Downloads `pdf.pdf`/`Done`, Bookmarks entries, tab count still there |
| H15 kill + relaunch | App killed, relaunch, expect everything back | Memory-only state; cold-start crash on stale state; silent reset to fresh install | **STATE-DEPENDENT, `stopApp` + `clearState: false` relaunch:** home renders, `pdf.pdf`/`Done`, Bookmarks entries, no crash |

Total: **15 flows, 1011 steps** (H01 26, H02 58, H03 75, H04 128, H05 73, H06 105, H07 101, H08 90, H09 75, H10 50, H11 71, H12 56, H13 47, H14 23, H15 33).

## 3. Cross-flow state (H14/H15) — load-bearing order

`flowsOrder` is H01→H15 and **order matters**: H14 and H15 launch with `clearState: false` and assert state created by earlier hard flows (`pdf.pdf` from H03/H07/H13, bookmarks from H06, tabs from H01–H12). Running them out of order — or alone — makes them fail honestly on missing state. The runner also runs flows in this same order with one `maestro test` invocation per flow, so the no-fail-fast guarantee holds even if the config is ever removed. All other flows are independent (`launchApp` + `clearState: true`).

## 4. Runner + workflow

- **`scripts/emulator-hard.sh`** — copy-adapt of `emulator-smoke.sh`: same stage-1 launch checks (install, `am start -W`, process alive, no `FATAL EXCEPTION`, screenshot), same per-flow loop (one invocation per flow, exit code captured, `timeout 600` per flow, logcat slice + post-flow screenshot + crash re-check), same aggregated verdict. Changed: `OUT_DIR=emulator-hard`, `MAESTRO_DIR=.maestro-hard`, 15 hard flows, results prefixed `hard-flow-<name>`, verdicts `HARD E2E PASS` / `HARD E2E FAIL`. Zero references to `.maestro/` or `emulator-smoke/`.
- **`.github/workflows/emulator-hard.yml`** — copy-adapt of `emulator-smoke.yml`: name `Emulator Hard E2E test`, trigger **`workflow_dispatch` ONLY** (no `push:` trigger — owner's minutes rule), same steps (free-disk-space `android: false`, JDK 17, SDK licenses, SDK packages incl. `system-images;android-29;google_apis;x86_64`, Gradle cache, Maestro CLI 2.13.0, `:app:assembleDebug`, KVM, 4 GB pre-flight disk check, emulator-runner API 29 / `disk-size: 2048M` / `disable-animations`), script `bash scripts/emulator-hard.sh`, artifact upload `if: always()` named **`emulator-e2e-hard`**, `timeout-minutes: 60`.
- **`.maestro-hard/config.yaml`** — `executionOrder.continueOnFailure: true` + `flowsOrder` H01→H15 (order-matters comment).

**60-min budget note:** 15 hard flows with humanized waits may run long (build ~5–10 min + boot ~1–3 + stage 1 ~2 + 15 flows × ~2–4 min + artifacts ~1 = ~39–76 min warm). If run 1 exceeds the cap, trim settle waits, never coverage — same rule as the normal workflow.

## 5. Maestro correctness

- `text` FULL-matches node text (`.*...*` for substrings); `scrollUntilVisible` with `centerElement: true` + `timeout: 30000` + settle wait; unique contentDescriptions; onboarding dismissed (Skip, 90 s `extendedWaitUntil`) in every `clearState: true` flow; every flow ends with assert + `takeScreenshot`.
- **New commands — all verified against docs.maestro.dev before use, none invented:**
  - `stopApp` (bare) — H01, H15 — docs: "Stop a running app without clearing its data or state."
  - `launchApp: {stopApp: false}` (warm return) and `{clearState: false}` (explicit) — H01, H14, H15 — docs: `clearState` "If `true`, clears the app's state before launch", default false.
  - `pressKey: home` / `pressKey: back` — H01 — docs supported-keys table.
  - `eraseText: N` — H02/H03/H05 (proven in normal flow 06; docs `reference/text-input`).
  - Everything else is the proven `.maestro/` command set. The harsher `killApp` (1.37.0+, system-initiated death) was deliberately NOT used.
- **Two task premises corrected by source (documented in flow headers):** (1) H08 Retry does NOT open the editor — `MainActivity.kt:1269` wires detail `onRetry` to `redownload()` (plain re-enqueue); H08 asserts Retry is accepted instead. (2) H08 pdf total is `.*423\.8 KiB.*` (433,994 ÷ 1024 via `formatBytes`), not `.*424.*`.

## 6. Deliberately NOT covered (and why)

- **Storage nearly full** — not testable in the emulator (cannot fill the disk deterministically); skipped, stated here.
- **Long-press row menus** (Force start / Rename / Properties / Move up/down / Schedule / Redownload) — no long-press command in the verified Maestro set; undrivable.
- **Categories screen** — no shipped UI navigates to it; untestable from the UI.
- **Scheduler window actually firing** — needs clock advance; engine unit tests cover it.
- **Schedule persistence / day-chip selected state** — no visible confirmation text exists to assert.
- **SAF folder picker** ("Choose folder…") — system UI Maestro cannot drive meaningfully; granting a folder would change the download destination for the rest of the run.
- **Diagnostics "Export diagnostics" buttons** — two identical labels (share sheet vs redacted zip); cannot be told apart by text.
- **"Media on this page" bottom sheet** — same gap as normal flow 10 (page text contains the filename).
- **H07 pause/resume + pdf detail-Remove** — timing-raced (run-8 logcat: pdf.pdf goes Started → Completed in ~0.4 s); conditional blocks skip honestly when the file finishes first; the branch taken is visible in log/screenshot.
- **H07 mov_bbb.mp4** — if the WebView plays it inline instead of firing DownloadListener, the flow fails honestly at the editor wait; no workaround.
- **H11 live-counts/Stop/Start** — timing-conditional (pdf.pdf may finish before returning to Queues); skipped honestly.
- **H12 schedule effect on a running download** — timing-dependent against the 02:00–06:00 window; only composition is asserted.
- **H14/H15** — no in-progress download resume after kill (fixture is already Done); no kill-during-download; tab proof is the counter rendering, not exact count/URLs.
- **General:** no result ranking, no HLS/DASH detection, no drag reorder / rename / delete of queues, no hash rows / segment map, no tab groups / incognito / Recently-closed restore.

## 7. Coordinator verification (from disk, 2026-12-04)

| Check | Result |
|---|---|
| All 15 flow YAMLs parse (`yaml.safe_load_all`, 2 docs each, `appId: com.dreamsofts.neodm`) | **15/15 OK, 1011 steps** |
| `.maestro-hard/config.yaml` `flowsOrder` == runner `FLOWS` == files on disk (same order, same names) | **True / True** |
| Config `continueOnFailure: true` | True |
| Workflow parses; trigger `workflow_dispatch` ONLY; no `push:` trigger | **OK** |
| Workflow `timeout-minutes: 60`; artifact `emulator-e2e-hard`; script `bash scripts/emulator-hard.sh` | OK |
| Workflow disk fix: free-disk-space `android: false`, api-level 29, `disk-size: 2048M`, Maestro 2.13.0, KVM | OK |
| Runner `bash -n` | OK |
| Runner has zero references to `.maestro/` / `emulator-smoke/` | 0 (the 2 `maestro/` matches are `emulator-hard/maestro/` output paths) |
| Every flow header states human behavior + bug class + what is NOT covered | **15/15** |
| Every flow ends with assert + `takeScreenshot` | **15/15** |
| Normal suite untouched (`.maestro/` Dec 3, `emulator-smoke.sh` Dec 3, `ci.yml` md5 unchanged) | OK |

**Ready for the parent to verify + dispatch manually.** Not run on an emulator yet (no dispatch per task) — run 1 is the first live check.
