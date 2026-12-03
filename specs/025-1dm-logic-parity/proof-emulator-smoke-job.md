# Emulator smoke-test job — proof

Owner decisions (2026-12-03 17:43 PKT): x86 emulator accepted; CORE
FIRST — the app must run, websites must open, downloads must work,
multithreading must work; battery optimization is a separate later
problem. This job exists to catch launch/navigation crashes (like the
2026-12-03 NavHost "browser" crash) BEFORE an APK reaches the owner.

## Files created

- `.github/workflows/emulator-smoke.yml` — NEW workflow (separate
  file; `ci.yml` untouched, mtime 06:50 UTC predates this work).
- `scripts/emulator-smoke.sh` — NEW smoke script (executable, `bash -n`
  clean), called from the workflow's `script:` step.
- This proof doc.

## Workflow design

Triggers: push to `main` + `workflow_dispatch` (manual). No
`pull_request` trigger in v1 — keep the emulator cost to main pushes
until the job proves itself.

Job `emulator-smoke` (ubuntu-latest, timeout 60 min):
1. Checkout (`actions/checkout@v5`) — same as ci.yml.
2. JDK 17 Temurin (`actions/setup-java@v5`) — same as ci.yml.
3. Accept SDK licenses + sdkmanager install — same pattern as ci.yml
   (no `setup-android`: v3 targets the obsolete `tools` package and
   fails). Installs `platforms;android-36`, `build-tools;36.0.0`,
   `platform-tools`, plus `emulator` and
   `system-images;android-29;google_apis;x86_64` (explicit — no hidden
   downloads inside the emulator action).
4. Gradle cache — same key pattern as ci.yml.
5. `:app:assembleDebug` — debug APK is faster; the launch-crash class
   is build-type independent (a bad start destination crashes either).
6. Enable KVM via udev rule (verified pattern — GitHub-hosted
   ubuntu-latest exposes `/dev/kvm`).
7. `reactivecircus/android-emulator-runner@v2`: api-level **29**
   (oldest supported, closest to the owner's Poco M3, API 29–31),
   target `google_apis`, arch `x86_64`, `disable-animations: true`,
   headless flags `-no-window -gpu swiftshader_indirect -no-snapshot
   -noaudio -no-boot-anim`, then runs `bash scripts/emulator-smoke.sh`.
8. Upload artifacts (`if: always()`): `emulator-smoke/launch.png` +
   `emulator-smoke/logcat.txt` — on success the screenshot shows what
   launch looked like; on failure the logcat names the crash.

## What the smoke script checks (one line each)

1. The debug APK exists at `app/build/outputs/apk/debug/app-debug.apk`.
2. The emulator finished booting (bounded 120 s wait; the runner
   already waits, this is a safety net).
3. `adb install -r -g` succeeds (`-g` grants runtime permissions so
   no permission dialog can block the launch — v1 is launch-only).
4. `adb shell am start -W -n com.dreamsofts.neodm/.MainActivity`
   launches the app (launcher activity verified from
   `app/src/main/AndroidManifest.xml`: `.MainActivity`, MAIN/LAUNCHER).
5. After a 20 s settle, `adb shell pidof com.dreamsofts.neodm` is
   alive.
6. Logcat has NO `FATAL EXCEPTION` for our package in this launch.
7. A screenshot is captured to `emulator-smoke/launch.png`.
8. Soft check only (warn, never fail): our activity is the foreground
   one.

Exit code: 0 + `SMOKE PASS` on success, 1 + `SMOKE FAIL: <reason>`
on any failure — the workflow step fails loudly. On failure the
script still captures logcat + screenshot before exiting.

## What it would have caught

The 2026-12-03 launch crash. The logcat for it reads:

```
E/AndroidRuntime: FATAL EXCEPTION: main
E/AndroidRuntime: Process: com.dreamsofts.neodm, PID: <pid>
E/AndroidRuntime: java.lang.IllegalArgumentException: navigation destination browser is not a direct child of this NavGraph
```

The script's check 6 (`grep -A3 "FATAL EXCEPTION"` piped to a
package match — the `Process: com.dreamsofts.neodm` line sits one
line below `FATAL EXCEPTION`) matches this, and check 5 (process
dead after launch) would have failed even if the logcat pattern
missed. Unit tests never saw it: no test composes the real NavHost.

## Expected runtime (estimate — first real run measures it)

- Gradle build (warm cache): ~5–10 min; cold cache longer.
- Emulator boot with KVM: ~1–3 min.
- Install + settle + checks: ~2 min (ARM translation slows the
  first launch; the 20 s settle accounts for it).
- Total warm: ~10–15 min. Timeout is 60 min.

## ARM-translation note (honest)

Our APK ships ARM libs only (arm64-v8a + armeabi-v7a, no x86_64).
On the x86_64 emulator it runs via ARM translation — slower, but
fine for a launch smoke test. NO x86_64 APK build in v1 (out of
scope). If launch ever gets too slow to be meaningful, building an
x86_64 test APK is the next step, not more emulator tuning.

## v2 addendum (2026-12-03, Lane B) — full E2E, no fail-fast

Owner rule (17:50 PKT, also in AGENTS.md): NEVER fix-one-bug-and-retest.
The job runs the FULL suite in one run, collects ALL failures, and the
parent gets ONE complete bug list per run.

Files changed (v2):
- `.github/workflows/emulator-smoke.yml` — v2 (workflow renamed
  "Emulator E2E test"; job id `emulator-smoke`, timeout 60 min, kept).
  Adds: "Install Maestro CLI" step (documented method
  `curl -Ls https://get.maestro.mobile.dev | bash`, pinned
  `MAESTRO_VERSION=2.13.0` — latest per the official changelog,
  2026-11-30; `~/.maestro/bin` exported AND appended to `$GITHUB_PATH`,
  `maestro --version` verified in-step) before the build so a tooling
  failure fails cheaply; "Prepare artifact directory" step (guarantees
  the `if: always()` upload has files even if the emulator step never
  starts); upload paths extended to `results.txt`, per-flow logcat
  slices, post-flow screenshots, `emulator-smoke/maestro/`; artifact
  renamed `emulator-e2e`. Stage 1, debug APK, KVM, API 29, ci.yml
  conventions all kept.
- `scripts/emulator-smoke.sh` — v2 (executable, `bash -n` clean).
  Stage 1 kept (install, launch, pidof, FATAL EXCEPTION check,
  screenshot) but non-fatal: a stage-1 failure is recorded and stage 2
  still runs. Stage 2 runs each flow as its own `maestro test <file>`
  invocation (`--format junit --output <flow>.xml
  --test-output-dir emulator-smoke/maestro`), 10-min `timeout` per
  flow, exit code captured, loop always continues. Per flow: own
  logcat slice, own post-flow screenshot, FATAL EXCEPTION re-check
  (a crash after Maestro's last assertion still fails the flow).
  Final `E2E PASS` / `E2E FAIL: <n> failure(s): <list>` + exit code.
  Only early exits: no APK / emulator never booted (nothing could run).
- `.maestro/config.yaml` — NEW (Lane A action): pins the rule
  explicitly — `executionOrder.continueOnFailure: true`,
  `flowsOrder: [01-launch-browser, 02-open-website,
  03-direct-download, 04-tab-survival]`. Verified from the official
  docs that `continueOnFailure` defaults to `true` and that NO
  `--continue-on-failure` CLI flag exists upstream (third-party
  wrappers only — never add it to the workflow call). The config is
  belt-and-braces: the script's per-flow loop is the guarantee that
  holds for any Maestro version, with or without this file.

Maestro is invoked INSIDE scripts/emulator-smoke.sh, not as its own
workflow step: the emulator exists only inside the emulator-runner
step, so a later step could not reach adb at all; keeping it in the
script also keeps the no-fail-fast capture + per-flow logcat slicing +
aggregated verdict in one `bash -n`-checkable place, and keeps the
YAML thin (ci.yml convention: logic in scripts).

Debugging captures: logcat cleared before stage 1 and before EVERY
flow, dumped after each, appended to cumulative `logcat.txt` (full
run), plus per-flow `logcat-<flow>.txt` slices; Maestro
`--test-output-dir` holds JUnit XMLs, per-step screenshots
(`takeScreenshot`), commands.json, logs; final `adb logcat -d`
append covers anything after the last flow. Dump lives inside the
script (only place adb exists) + workflow upload `if: always()`.

Dry-run logic test (stub adb/maestro, /tmp — no emulator on this VM):
fail path — flow 03 fails, flow 04 still runs and passes,
`E2E FAIL: 1 failure(s): flow-03-direct-download`, exit 1, all 5
results lines + slices + screenshots written. Pass path — all pass,
`E2E PASS`, exit 0. Both verdict paths verified; the first real CI
run remains unverified by design.

Expected runtime (estimate): build 5–10 min + boot 1–3 + stage 1
~2 + 4 flows ~2–4 min each under ARM translation + artifacts ~1 =
~18–30 min warm, inside the 60-min timeout.

## What v2 still does NOT cover

- v2 now covers the WebView/search/download flow (flows 02–04) and
  tab survival — the v1 gaps are closed except the ones below.
- No real device (Poco M3), no mobile data, no battery or
  performance measurement, no WebView rendering fidelity, no
  multithreading-under-load / 1 GiB test (engine harness tests cover
  segmentation; this job proves hand-off + enqueue only).
- No blob/data-URI downloads, no resume-after-kill, no warm-start /
  restored-session test, no back-button navigation, no multi-tab
  behaviour. Battery optimization stays a separate later problem
  per the owner's priority.
- The warn-before-data dialog appearing on a real cellular
  connection is not proven by this job (the emulator's network
  type is unverified; the flow handles both cases).

## Verification done locally (this lane)

- Workflow YAML parses (`yaml.safe_load`): v1 name was `Emulator
  smoke test`, one job `emulator-smoke`; v2 renamed it `Emulator
  E2E test` (same job id). ci.yml parses unchanged (one job
  `build`) and its mtime predates this work — untouched.
- `bash -n scripts/emulator-smoke.sh` clean; script is executable.
- Launcher component verified from the manifest
  (`com.dreamsofts.neodm/.MainActivity`); applicationId verified
  from `build-logic/.../neodm.android.application.gradle.kts`
  (`com.dreamsofts.neodm`).
- The script was NOT run end-to-end locally: this VM has no
  emulator system image installed and no KVM (same as the VPS —
  checked 2026-12-03 17:28 PKT). A local run would need a ~1 GB
  image download and would boot without acceleration.

## What remains unverified

- The first real CI run of the new workflow (the parent runs it
  after push — it validates the KVM step, the system-image install,
  the emulator boot, the ARM-translated install/launch, and the
  actual runtime). The parent pushes this after the crash-fix
  rebuild is delivered; it must NOT ride along silently — its first
  run is the verdict.
- Whether 20 s settle is enough under ARM translation on the
  runner (if the job flakes on settle timing, raise the settle, do
  not weaken the crash check).

## v3 addendum (2026-12-03, coordinator synthesis) — EVERY function, small files only

Owner scope expansion (17:55 PKT, also in AGENTS.md/MEMORY.md):
test EVERY function of the whole app, not just browse + download;
download test files must be SMALL (~1 MB max) — never big files
(too slow to complete). Owner rule (17:50 PKT) still stands: NEVER
fix-one-bug-and-retest — the job runs the FULL suite in one run,
collects ALL failures, one complete bug list per run; the parent
fixes ALL of them in one batch before rebuilding and re-testing.

### Final locked list — websites + files (all re-verified by the coordinator)

| # | Target | Size | Why / evidence |
|---|---|---|---|
| 1 | https://example.com | tiny HTML | Page load + tab flows. 200, body contains "Example Domain". Deterministic, always up. |
| 2 | https://www.google.com/search?q=example+domain | — | Search flow 05. NOT asserted via results-page text (Google bot-guards non-browser clients — curl shows an interstitial, zero result text). Asserted via the native omnibox URL text instead (source: `SearchEngines.searchUrl()` builds `google.com/search?q=$encoded`; `OmniboxBar` re-syncs the field to the full URL). |
| 3 | https://download.thinkbroadband.com/1MB.zip | 1,048,576 (exactly 1 MiB) | Download file 1 (flows 03/08/09). 200, application/zip, Accept-Ranges, ranged GET 206. REPLACES 5MB.zip (5,242,880 bytes — over the new cap). Same already-proven host. |
| 4 | https://www.pdf995.com/samples/pdf.pdf | 433,994 (~424 KB) | Download file 2 (flow 08 second download, queue test). 200, application/pdf, ranged GET 206. REPLACES the W3C dummy.pdf (404, re-confirmed twice). |
| 5 | https://www.w3schools.com/html/html5_video.asp | 246,264 HTML | Sniffer page (flow 10). 200 with a browser UA (bare curl gets 403 — WebView sends a real Chrome UA). Two literal `<video>` elements sourcing `mov_bbb.mp4`. Assert AT LEAST ONE result containing `mov_bbb.mp4`, never an exact count of 1 (same mp4 embedded twice; sniffer may report twice or dedupe). |
| 6 | https://www.w3schools.com/html/mov_bbb.mp4 | 788,493 | Embedded video the sniffer must detect. 200 with browser UA + Referer, video/mp4, ranged GET 206. |

DROPPED with cause: `speed.hetzner.de/1MB.bin` — unreachable from
this network (curl exit 52, twice; also Hetzner 10MB.bin before it).
`www.w3.org/.../dummy.pdf` — 404. MDN `flower.mp4` (1,128,375
bytes) — exists but OVER the 1 MiB cap; not a download target
(`flower.webm`, 554,058 bytes, is the under-cap media on that host
if a small video download is ever needed). Fallback sniffer page if
W3Schools fails on the first live run:
`interactive-examples.mdn.mozilla.net/pages/tabbed/video.html`
(JS-rendered player, weaker — the `<video>` is escaped source in
`<pre><code>`, the player renders into an iframe).

### Full flow list (15 — one line each)

1. `01-launch-browser` — cold launch, app opens on the Browser tab, no crash.
2. `02-open-website` — omnibox navigation to example.com, page loads.
3. `03-direct-download` — omnibox to 1MB.zip → editor Start → `1MB.zip` row in Downloads (B-3 hand-off).
4. `04-tab-survival` — page survives a Downloads ↔ Browser switch (go() regression).
5. `05-search` — omnibox query `example domain` → Google search URL in the omnibox.
6. `06-tabs` — second tab opens, tabs switch via the grid switcher, Back/Forward move WebView history, closing one tab leaves the other's page.
7. `07-bookmarks-history` — bookmark a page + listed in Bookmarks, visit listed in History, new tab shows the NTP.
8. `08-downloads-manage` — queue of two (1MB.zip + pdf.pdf), pause → `Paused` → resume, remove deletes only that row.
9. `09-download-detail` — row tap opens the detail screen (file name, host, progress total).
10. `10-sniffer` — capture notification shows `mov_bbb.mp4` on the W3Schools video page; Grabber lists it with a Download action.
11. `11-scheduler` — Scheduler composes; Main queue window can be enabled with no download.
12. `12-queues` — Queues composes; a new queue ("E2E Test Queue") can be created end to end.
13. `13-storage` — Storage composes in its empty state (0 B, default folder, auto-delete 0).
14. `14-settings` — Settings list composes; three sub-screens open (Queues, Search-engine picker, Debug logs).
15. `15-help-diagnostics` — Help + Diagnostics compose; Debug logs "Save .txt" export produces the "Saved to Downloads/…" toast.

Every flow is independent (own `launchApp` + `clearState`), ends
with an assert + `takeScreenshot`, and states the no-fail-fast rule
in its header. Maestro choice + justification, debugging captures,
and the no-fail-fast mechanism are in the v2 addendum above (unchanged
in v3 — the script's per-flow loop + `.maestro/config.yaml`
`executionOrder.continueOnFailure: true` + `flowsOrder` now list all
15). Workflow timeout 60 → **90 min** (build 5–10 + boot 1–3 +
stage 1 ~2 + 15 flows × 2–4 under ARM translation + artifacts ~1 =
~39–76 min warm; 90 covers the warm worst case + headroom).

### Left out — with the reason (nothing silently skipped)

- **Categories screen**: the route exists but NO shipped UI navigates
  to it (only a debug nav row offers Download / Health / Self heal);
  rows render no category or queue-position text, so no
  category/queue-order assert is possible. (Lane E)
- **Long-press row menu** (Force start / Rename / Properties / Move
  up-down / Schedule / Redownload): `onLongClick` opens it; the
  allowed Maestro command set has no long-press. (Lane E)
- **"Media on this page" bottom sheet**: opens only from tapping the
  capture notification, not drivable by text (the W3Schools page's
  own tutorial text also contains `mov_bbb.mp4`); the Grabber (same
  `detectedMedia` list) is proven instead. (Lane E)
- **Back/Forward history menu**: long-press on Back/Forward — no
  Maestro long-press command. (Lane D)
- **Scheduler firing**: needs a clock advance; no confirmation text
  exists on enable; persistence is covered by SchedulerEngine /
  ScheduleDriver unit tests. (Lane F)
- **Queue Start/Stop, cap number, reorder/rename/delete**: act on
  real downloads or are device-tier-dependent (cap LOW 4 / MID-HIGH
  8). (Lane F)
- **Storage "Choose folder…"**: opens the system SAF picker — never
  tapped. **Help "Open battery settings"**: leaves the app — never
  tapped. **Diagnostics "Export diagnostics"**: two buttons share one
  label (one opens the share sheet, one writes a private zip) —
  indistinguishable by text, neither tapped. (Lane F)
- **Voice search / QR scan / Share / Print / Open-in-external-browser /
  tab groups / incognito / Recently-closed / bookmark edit-delete-folders /
  history search-clear-all / persistence across restart**: need mic,
  camera, system UI, or out-of-scope state. (Lane D)
- **Flow 05 does not prove results rendered or ranking** — asserts pass
  on the search URL + a Google page; a consent/CAPTCHA wall would still
  pass; the screenshot is the human check. (Lane D)
- **Pause/resume race**: a 1 MB file can finish before the Pause tap;
  flow 08's pause block is conditional (`when: visible`) and adapts
  (finished case → `Remove finished` path) rather than failing — if
  skipped, pause/resume is unproven by that run, and the header says
  so. `Remove finished` removes ALL finished rows, so path B does not
  assert pdf.pdf survives. (Lane E)
- **Detail Pause/Resume/Remove presence**: timing-dependent (buttons
  exist only while active; `Remove` hidden once COMPLETED) — not
  asserted in 09; Remove is covered in 08. Detail status/speed are
  live engine values — screenshot only. (Lane E)
- **No separate "Cancel" label exists** — detail `Remove` while running
  IS the cancel path. (Lane E)
- **Emulator network type unverified** (Wi-Fi vs Ethernet on API 29);
  the warn-dialog flow handles both cases; the dialog appearing on a
  real cellular connection is not proven by this job. (Lane C)
- **W3Schools in the emulator unverified** — page + mp4 verified only
  with a browser UA via curl; whether the emulator WebView passes the
  bot-guard and whether the sniffer fires must be confirmed on the
  first live run (MDN fallback page above). (Lane C)

### What remains unverified (first real CI run after push)

- The first real v3 CI run (KVM, system-image install, emulator boot,
  ARM-translated install/launch, real Maestro 2.13.0 install, all 15
  flows, actual total runtime vs the 90-min bound).
- Whether Maestro's text matching sees WebView page text ("Example
  Domain") through the accessibility tree; whether tapping the
  placeholder focuses the omnibox and `pressKey: enter` submits it;
  whether the editor/warn dialogs appear exactly as sourced; whether
  the 20 s settle suffices under ARM translation.
- The parent pushes this after the crash-fix rebuild is delivered; its
  first run is the verdict — it must NOT ride along silently.

### Coordinator verification (2026-12-03, this lane)

- All 15 flow YAMLs + `.maestro/config.yaml` + both workflow YAMLs
  parse (`yaml.safe_load_all`); `config.yaml` `flowsOrder` equals the
  15-flow list exactly; `continueOnFailure: true`.
- Workflow: name `Emulator E2E test`, one job `emulator-smoke`,
  timeout 90. Script: `bash -n` clean, executable, `FLOWS` lists all
  15, zero remaining "4 Maestro flows" references (two stale v2
  strings fixed by the coordinator: header Stage 2 list + PASS echo).
- `ci.yml` untouched: md5 `2d120c1f5a1db367e3f529162310bd91`, mtime
  2026-11-30 06:50, exactly one job `build`.
- URLs re-verified by the coordinator (curl): example.com 200;
  1MB.zip 200 / 1,048,576 bytes; pdf.pdf 200 / 433,994 bytes;
  W3Schools page 200 / 246,264 bytes with browser UA, `mov_bbb.mp4`
  3× in HTML; mov_bbb.mp4 200 / 788,493 bytes with UA + Referer.
  The 3 remaining "5MB" strings in `.maestro/` are header comments
  documenting the swap, not live asserts or URLs.
- Maestro latest release tag is `cli-2.13.0` (GitHub API) — matches
  the pinned `MAESTRO_VERSION=2.13.0`. `--format junit`, `--output`,
  `--test-output-dir` confirmed as real `maestro test` options.
- Launcher re-confirmed from source: `.MainActivity`,
  applicationId `com.dreamsofts.neodm`.
- Nothing pushed, no CI run, no SSH/VPS, no app code touched.

## Run 1 — disk failure, no flows ran (2026-12-03, CI run 47112077526)

Verdict: INFRASTRUCTURE failure, not an app failure. ZERO flows ran;
no app bug was found or missed.

Evidence (`~/workspace/e2e-run1-logs.zip` — plain text, not a zip;
`~/workspace/e2e-run1/results.txt` + `logcat.txt`):

- `2026-12-03T13:12:39.3819436Z FATAL | Not enough space to create
  userdata partition. Available: 5633.95 MB at
  /home/runner/.android/avd/test.avd, need 7372.80 MB.` (log line
  1920). The emulator never booted: the default ~6 GB userdata
  partition needed 7372.80 MB and only 5633.95 MB was free — a
  1738.85 MB (~1.74 GB) shortfall.
- adb then polled `device 'emulator-5554' not found` until the boot
  timeout; `results.txt` still reads "emulator step did not run" and
  `logcat.txt` is 0 bytes — the script never started.
- CI run 47112077521 failed separately (2 flaky timing tests) — a
  different lane's job, not this one.

### What changed to fix it (workflow only, no app/test code)

`.github/workflows/emulator-smoke.yml` only (`scripts/emulator-smoke.sh`
needed no change — it never ran):

1. **Free disk BEFORE the emulator step** — new step `Free disk space
   (run-1 fix)` right after Checkout (before JDK / SDK / Gradle
   consume disk), using `jlumbroso/free-disk-space@main` with:
   `android: false`, `dotnet: true`, `haskell: true`,
   `large-packages: false`, `docker-images: true`,
   `preinstalled-runtimes: false`, `swap-storage: false`.
   What it removes: /usr/share/dotnet (.NET), /opt/ghc +
   /usr/local/.ghcup (Haskell), pre-pulled Docker images. What it
   deliberately does NOT remove, and why: `android: false` — the
   default `true` deletes `/usr/local/lib/android`, which IS
   $ANDROID_HOME (this job installs SDK packages into it);
   `preinstalled-runtimes: false` — keeps the runner tool cache
   setup-java installs Temurin 17 into; `swap-storage: false` — the
   action warns swap removal can kill jobs under memory pressure
   with no error naming the action; `large-packages: false` — it
   would also remove libgl1-mesa-dri (host GL stack) and the
   dotnet + haskell + docker freeing is already ample once the
   partition shrinks. The JDK, the Android SDK packages this job
   installs, and the Gradle cache are all untouched. Full per-item
   rationale is in the workflow comments.
2. **Shrink the userdata partition** — `disk-size: 2048M` on the
   `reactivecircus/android-emulator-runner@v2` step. Mechanism
   verified against the action's README (Configurations table,
   2026-12-03): `disk-size` is the action's documented input —
   "Disk size, or partition size to use for this AVD. Either in
   bytes or KB, MB or GB, when denoted with K, M or G. - e.g.
   `2048M`" — and the action writes it as
   `disk.dataPartition.size` in the AVD's config.ini at creation
   time. 2048M is the README's own example value; it cuts the boot
   requirement by ~5.3 GB versus run 1 and is ample (APK ~20 MB,
   flows download only ~1 MB test files). No `emulator-options`
   flag for this exists, and the AVD does not exist until this step
   creates it, so hand-editing config.ini is not the route —
   `disk-size` is the supported one.
3. **Pre-emulator guard** — new step `Check free disk before
   emulator` (after `Prepare artifact directory`, before the
   emulator step): prints `df -h /` and fails fast with a clear
   error if under 4 GB free (2 GB partition need ~3.3 GB incl.
   overhead, scaled from run 1, plus headroom) instead of
   repeating run 1's FATAL + boot-timeout adb polling.

Unchanged, as required: API 29, google_apis, x86_64, debug APK,
no-fail-fast (all 15 flows), 15 flows. `timeout-minutes` verified
still **60** (owner order 2026-12-03 18:23 PKT) — the v3 addendum
above saying "90" is stale; the value in the tree is 60 and was
not touched.

### Verification done locally (this lane)

- Workflow YAML parses (`yaml.safe_load`): one job
  `emulator-smoke`, `timeout-minutes: 60`, `disk-size: 2048M`
  present, free-disk + guard steps present.
- `bash -n scripts/emulator-smoke.sh` clean (script untouched).
- `ci.yml` untouched: md5 `2d120c1f5a1db367e3f529162310bd91`
  (unchanged).
- No push, no CI run, no SSH/VPS, no app code touched.

### What remains unverified — the first real E2E run after push

The first real CI + E2E run after the parent pushes is still the
verdict: it proves the free-disk step actually frees enough on a
live runner, the 2 GB partition boots, and all 15 flows run for
the first time. Nothing in run 1 tested the app — the app's first
real E2E verdict is still pending.
