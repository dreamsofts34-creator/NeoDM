# Sim E2E Suite v2 — proof / design doc

**Date:** 2026-12-04 (owner order 12:19 PKT). **Status:** suite written, coordinator-verified from disk.
**NOT pushed, NOT dispatched, NOT run.** Sequence per owner: suite → parent builds APK
(incl. the diagnostics-fix lane's crash-capture) → parent dispatches sim run 1 manually.

## Why this suite exists

Run 8 went 16/16 green and the H01–H15 hard suite (1011 steps, run 1 cancelled by the
owner 12:22 PKT) still missed four things the owner named on 2026-12-04 12:19 PKT:

1. **Multithreading** — never exercised in E2E (1 MB files finish too fast to pause mid-flight).
2. **The phone tab-load crash** — app crashes loading ANY tab on the Poco M3 (API 31,
   WebView 157), even Google search; no E2E run ever reproduced it.
3. **Downloads problems** — incl. phone verdict #3 bug (B): pause → download never resumes, stuck.
4. **Full-app UI/UX** — every screen, empty states, long lists, dialogs, back-navigation.

This suite is ONE coherent suite (`.maestro-sim/`, 15 flows S01–S15), not add-ons on the
hard suite. It reuses hard-suite patterns where they fit but stands alone.

## The suite — 15 flows, 1730 top-level steps (1783 incl. nested runFlow)

| Flow | Steps | Est. typical | Human behavior modeled | Bug class hunted |
|---|---|---|---|---|
| S01 segmented pause/resume | 45 (47) | 200–300 s | Start a big download, pause it mid-flight, check Detail, resume | Segments never exercised; pause/resume stuck (phone bug B) |
| S02 concurrent downloads | 80 (84) | 220–360 s | 3 downloads at once, pause-all / resume-all from More menu | Concurrent rows corrupt; bulk pause/resume dead |
| S03 pause-kill-relaunch-resume | 42 (47) | 200–370 s | Pause, kill app, relaunch, resume | Resume-after-kill broken; paused row lost on restart |
| S04 cancel-readd-duplicate-retry | 150 (156) | 200–290 s | Cancel → re-add same URL, duplicate file, Retry on failed | Re-add refused; duplicate handling; dead Retry |
| S05 queue-scheduler-live | 112 (124) | 200–290 s | Queue of 3, pause/resume the middle one, scheduler ON mid-download | Wrong-row pause; scheduler breaking a live download |
| S06 tab churn | 64 | 180–280 s | Rapid open/close, open while another loads | Load-while-loading crash; wrong tab after churn |
| S07 search-navigate-immediately | 55 | 150–240 s | Search, navigate away the moment results appear; typo corrected | Navigation-start race; correction tail |
| S08 background-kill-during-load | 38 (40) | 150–260 s | Home mid-load → return; kill mid-load → relaunch | Mid-load background/kill corrupts tab state |
| S09 many-tabs-back-forward | 135 | 300–420 s | 5 tabs, non-monotonic switching 1-4-2-5-1, back/forward chains | Wrong-tab switch; back/forward desync; close takes neighbour |
| S10 sniffer-Grabber hard | 121 (122) | 280–400 s | Media-less page → Grabber empty; no-match search; Grabber Download; direct video URL | False positives; broken filter; dead Grabber Download; sniffer miss on direct mp4 |
| S11 bookmarks-history-hard | 161 (163) | 5–6 min | Empty libraries first, browse 3 sites, bookmark all, delete top row | Stale empty states; dropped saves; wrong-row delete |
| S12 settings-hard | 377 | 10–12 min | Every settings screen, toggles on/off/on, licence dialog Cancel, persistence round-trip | Setting not persisted; toggle corrupts state; licence dialog enables without consent |
| S13 queues-scheduler-hard | 120 (136) | 3–4 min | Create 2 queues, live counts, Stop/Start, scheduler ON→OFF→ON, day chips | Second-create corruption; stale counts; day-chip crash |
| S14 storage-downloads-manage-hard | 106 (109) | 4–5 min | Real pdf download first, then storage accounting; Detail ×2; remove + re-add | Accounting stuck at 0 B; Detail corruption on repeat open |
| S15 help-diagnostics-return-later | 124 | 4–5 min | Help/Diagnostics/Debug-logs export, kill + relaunch, everything still there | Persistence that only works in-session; diagnostics export broken |

**Load-bearing order:** S14→S15 (S15 depends on S14's completed pdf.pdf + S11's bookmarks;
S15 launches `clearState: false`). All other flows are independent
(`launchApp` + `clearState: true`, onboarding dismissed via Skip).
Every flow ends with assert + `takeScreenshot`; every flow header states human behavior +
bug class + DOES NOT PROVE + a per-screen screenshot checklist (Lane C).

## Multithreading — the locked file + justification

**Locked file (parent curl-verified, Lane A re-verified 2026-12-04):**
`https://proof.ovh.net/files/100Mb.dat` — **104,857,600 bytes (exactly 100.0 MiB)**,
`application/octet-stream`, `Accept-Ranges: bytes`, HEAD 200, Range `0-999` →
**206 Partial Content, `Content-Range: bytes 0-999/104857600`** — range support PROVEN,
which is what segmented downloads need. Used in S01, S02 (once), S03, S04, S05.

**Why 100 MiB is the minimum (arithmetic, in every flow header):**
- The engine splits only at ≥ 2 MiB (`SegmentPlanner`: `MIN_SPLIT_BYTES` = 2 MiB,
  `MIN_SEGMENT_BYTES` = 1 MiB); 100 MiB plans **8 segments (4 on LOW tier)** — genuinely
  segmented by construction. A 1 MiB file never splits.
- Throughput is unmeasured; the only measurement is run-8 logcat (pdf.pdf 433,994 B in
  ~0.4 s ≈ 1.1 MB/s). Stated assumption ~1 MB/s → **~95 s in flight**; even at 5 MB/s
  aggregate → ~19 s. Each flow needs ~4–8 s between Start and Pause. Margin ~2.5×
  pessimistic, ~12× measured. **10 MiB would give only ~2 s at 5 MB/s — inside navigation
  time — so 100 MiB is the minimum with real margin.**
- Completion waits bounded at 420 s (covers down to ~0.25 MB/s). **Sim run 1 must measure
  real emulator throughput from the detail-screen progress; size tunable after.**
- **Rule tension, recorded explicitly:** the owner's "100mb tak" allowance supersedes the
  old ~1 MB cap **FOR THIS FILE ONLY**; all other download test files stay small.

**Rejected with cause:** Tele2 100MB.zip (no response headers in 30 s, re-confirmed),
Hetzner 100MB.bin (unreachable), Google GCS ForBigger mp4s (403), thinkbroadband
100MB.zip (200 from this VM but WILL 403 from the emulator — same server policy as its
1MB.zip, proven by run 8's captured body).

**Other locked targets (unchanged):** example.com; Google search; pdf995 pdf.pdf
(433,994 bytes, downloads fine); w3schools video page + mov_bbb.mp4 (788,493 bytes —
note: bare HEAD returns 403, an Akamai HEAD-method block, not a file block; GET with
browser UA → 200, ranged GET → 206); thinkbroadband 1MB.zip (403-by-policy — flows assert
the hand-off/editor flow, never raw bytes); **small video
`https://media.w3.org/2010/05/sintel/trailer.mp4` — 4,372,373 bytes (~4.2 MB),
video/mp4, Accept-Ranges: bytes, 200 OK** (W3C official media server; Niazi Play's own
files were not obtainable — this is the equivalent public small video; S10 opens the
video URL directly so the sniffer intercepts it, detection-only, never enqueued).

**S02 mix justification:** three 100 MB files = 300 MB / 5+ min for no extra proof. One
100 MB file is the live row for pause-all/resume-all; pdf.pdf + mov_bbb.mp4 prove
3 concurrent rows and finish fast. **S05 middle-one design:** start order pdf.pdf (#1),
100Mb.dat (#2), pdf.pdf-duplicate (#3); list is newest-first, so 100Mb.dat is the middle
row in both orderings and the only row with a "Pause" action when the flow reaches the list.

## Crash-hunting design + emulator limits

**Design (Lane B):** an explicit app-alive `assertVisible` after EVERY tab load /
navigation, so a crash fails that flow loudly instead of passing silently. Stresses:
churn (S06 — open while another loads, close mid-load), immediate navigation (S07 —
navigate away on navigation-start signal only), mid-load background/kill (S08 —
`pressKey: home` mid-load → warm return; `stopApp` mid-load → relaunch), many-tabs (S09).
The runner keeps the per-flow logcat `FATAL EXCEPTION` scan (same pattern as
emulator-smoke.sh / emulator-hard.sh).

**Emulator-vs-phone gaps limiting reproduction (honest):**
1. **API 29 vs 31** — API-gated behavior already bit this app once (`readNBytes` is API 33+,
   crashed on API 29–32). Close: an API 31 `google_apis` x86_64 image lane.
2. **x86_64 vs arm64** — APK is ARM-only; the emulator runs it via ARM translation (slow,
   different memory/code paths). Close: arm64 emulator or a physical/arm device.
3. **WebView version gap** — phone runs WebView 157; the emulator's baked version **cannot
   be pinned without running the emulator** (no exact version is sourceable from the web or
   disk; the workflow pins no image revision; `google_apis` images have no Play Store so
   WebView cannot self-update; the provider is the Trichrome `WebViewGoogle.apk` baked into
   the image). The crash may be a WebView-157 regression the emulator can never reproduce.
   Close: the sim runner's stage 1 now prints `adb shell dumpsys webviewupdate` (guarded,
   saved to `emulator-sim/webview-version.txt`) — that one line closes the question on run 1;
   optionally sideload a matching WebView 157 x86_64 build onto the image.
4. **Network/egress** — emulator egress is datacenter IP space (thinkbroadband's 403 proved
   servers treat it differently); phone is residential/mobile. Only partially closable.
5. **Memory pressure** — Poco M3 is low-end; the CI emulator has generous RAM. Close: run
   the AVD with constrained RAM.
6. **HealLog blindness** — the app logs no crash line and no tab-load lines, so a phone crash
   is visible only via the runner's logcat grep + these flows' alive-checks. (The
   diagnostics-fix lane's crash-capture is being built separately; the sim APK will include it.)

## Runtime budget — honest overrun

**Method (Lane D):** `extendedWaitUntil` returns when its condition is met, so caps were
NOT summed (caps alone total ~163 min — meaningless). Expected returns assigned per wait
kind: onboarding pop-in ~35 s (observed 14–74 s), page loads ~8 s, 100 MiB completion
~90 s at the measured ~1.1 MB/s, pdf Done ~3 s, dialogs ~2 s; other commands ~0.7–1.5 s.

| | Flows | Job overhead* | Total job, typical |
|---|---|---|---|
| Re-derived model | 3296 s = 54.9 min | ~16 min | **~71 min** |
| Lanes' midpoints | ~4385 s = 73.1 min | ~16 min | **~89 min** |

\* build 5–10 + boot 1–3 + stage 1 ~1–2 + per-flow runner overhead ~5 + artifacts ~1.

**Verdict: the suite does NOT fit the owner's 50-minute target, and does NOT fit the
60-minute workflow cap on typical timing** — over target by ~19–37 min, over cap by
~9–27 min. Run 1 will measure the real number; the parent should expect a cap hit (or a
long run) and decide the structural response from the measured number, not this estimate.

**Trims specified by Lane D (89 redundant `waitForAnimationToEnd` steps — 58 directly
before an `extendedWaitUntil`, 31 before a `tapOn` immediately followed by an
`extendedWaitUntil`; ~90 s saved): NOT APPLIED — coordinator decision.** The saving is
negligible against a 9–27 min cap overrun, and the 31 before-`tapOn` cases carry genuine
tap-miss risk (the settle protects the tap itself; the following wait only protects the
assertion). Recorded here for the parent to direct if desired. **What was deliberately
NOT claimed as trims:** wait caps (the 420 s COMPLETED cap is load-bearing — ~95 MB at
0.25 MB/s needs ~380 s; cutting it would false-fail a slow run); the onboarding pop-in
(~35 s × 14 flows ≈ 8 min) is the app's DataStore read time, not a sleep; the 100 MiB
completion waits (~90 s × 3 flows) are real transfer time on an owner-locked file.

**Structural options (recorded in the workflow/runner headers, none applied):** a single
directory Maestro invocation (~4 min saved, but changes the no-fail-fast architecture);
splitting the suite; an owner cap decision.

## Runner + workflow

- `scripts/emulator-sim.sh` — copy-adapt of `emulator-hard.sh`: stage-1 launch checks
  (+ WebView version print, guarded with `|| true`), per-flow loop (one `maestro test` per
  flow, `timeout 600`, logcat slice + screenshot + FATAL EXCEPTION re-check), aggregated
  verdict **`SIM E2E PASS/FAIL`**, `OUT_DIR=emulator-sim`, zero references to `.maestro/` /
  `.maestro-hard/` / `emulator-smoke` / `emulator-hard`.
- `.github/workflows/emulator-sim.yml` — name **`Emulator Sim E2E test`**,
  **`workflow_dispatch` ONLY** (no `push:` trigger — the string appears once, line 94, in a
  comment "It does NOT run on push:"), same disk fix (`android: false`,
  `disk-size: 2048M`), KVM, API 29, Maestro 2.13.0, `timeout-minutes: 60`, artifact
  **`emulator-e2e-sim`** (also uploads `webview-version.txt`).
- `.maestro-sim/config.yaml` — `continueOnFailure: true`, `flowsOrder` S01→S15, with the
  S14→S15 load-bearing dependency noted in a comment.

## Not covered (deliberately, with reasons)

Storage-nearly-full (not testable in emulator); long-press row menus (no verified Maestro
command); Categories screen (no UI navigates to it); scheduler window firing (needs clock
advance); SAF picker; Diagnostics "Export diagnostics" ×2 (identical labels — asserted
visible only, never tapped; Maestro has no index/position selector); "Media on this page"
sheet; tab groups / incognito / Recently-closed; theme change (would recolour every later
screenshot); Default browser value + picker (system RoleManager UI); Connections dialog
"Many connections" toggle (renders only when Settings is connected to the engine);
segment map has no text to assert (segment proof is by construction + screenshot/logcat);
H07/H11 timing-raced branches skipped honestly; S03 branch B (if the engine auto-resumes
a user-paused row on relaunch, only the "Done" wait proves completion — must be reported
as auto-resumed, not manual-resume-proven); S08 kill beat (if the kill lands before the tab
URL is persisted, restore may land on the NTP and the assert fails loudly — that failure
is itself the finding).

## Corrections found while writing the sim flows (for the parent — NOT fixed here)

1. **H07/H08 (hard suite) wait for a stale "Failed" string.** They cite the superseded
   `DownloadsListScreen.kt` statusText table. The live list (`DownloadsScreen.kt`) renders
   a link-expired failed row as **"Link expired"** (checked first). S04 uses "Link expired"
   (list) + verbatim "FAILED" (detail, run-8-screenshot-proven). H07/H08 need the same fix
   before the hard suite is ever run.
2. **H09 (hard suite) has a latent bug:** after returning from the Grabber with Back, the tab
   shows a loaded page, not the NTP — tapping the "Search Google or type URL" placeholder
   there would fail. S10 fixed this (populated-field tap + fresh New Tab for the sintel load).
3. **H13's "424.0 KiB" is wrong arithmetic.** `formatSize(433994)` = 433994/1024 = 423.82 →
   `"%.1f"` → **"423.8 KiB"**. S14 asserts `.*423.8 KiB.*`.
4. **Pause-all/start-all live in the "More" overflow menu, not a bulk bar.** The
   `BulkActionsBar` ("Pause all") in `DownloadsListScreen.kt` is dead (superseded, no longer
   hosted). The live `DownloadsScreen.kt` has "Start all"/"Pause all" as `DropdownMenuItem`s.
   S02 uses More → "Pause all" / "Start all".

## Coordinator verification (from disk, no GitHub)

| Check | Result |
|---|---|
| All 15 flow YAMLs parse (`safe_load_all`, 2 docs each, `appId: com.dreamsofts.neodm`) | **15/15 OK — 1730 top-level / 1783 incl. nested runFlow** |
| Config `flowsOrder` == runner `FLOWS` == files on disk | **True / True / True**, S01→S15 |
| Config `continueOnFailure: true` | True |
| Workflow parses; trigger `workflow_dispatch` ONLY | **OK** (`on: {'workflow_dispatch': None}`; `push:` once, comment only) |
| Workflow `timeout-minutes: 60`; artifact `emulator-e2e-sim`; Maestro 2.13.0; API 29; `disk-size: 2048M`; disk fix `android: false` | OK |
| Runner `bash -n` | **Clean** |
| Runner zero references to old suites | **0** |
| Runner WebView step present + guarded; `OUT_DIR=emulator-sim`; per-flow `timeout 600`; verdict `SIM E2E PASS/FAIL` | OK |
| Every flow header states human behavior + bug class + what is NOT covered | **15/15** |
| Every flow ends with assert + `takeScreenshot` | **15/15** |
| `.maestro/` + `.maestro-hard/` untouched (no file modified after the sim task started 12:20 PKT) | **OK** |
| `ci.yml` md5 unchanged | `2d120c1f5a1db367e3f529162310bd91` ✓ |
| Locked URLs present in flows | 100Mb.dat ×12, sintel ×3, pdf995 ×11, thinkbroadband 1MB.zip ×2 (hand-off only), mov_bbb.mp4 ×2 |
| Hard E2E run 1 (47286549054) referenced as pending anywhere | **No — cancelled per owner, not referenced** |

## Files

- Flows: `.maestro-sim/S01-segmented-pause-resume.yaml` … `S15-help-diagnostics-return-later.yaml` + `config.yaml` (16 files, 252K)
- Runner: `scripts/emulator-sim.sh` · Workflow: `.github/workflows/emulator-sim.yml`
- This doc: `specs/025-1dm-logic-parity/proof-sim-suite.md`

**Ready for parent verification + manual dispatch — with the explicit caveat that sim run 1
is expected to exceed the 60-minute cap on typical timing (~71–89 min total job).**
