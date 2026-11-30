# Known Issues — NeoDM (spec 012, US-8.13 / FR-835)

**Date:** 2026-11-30 | **Lane:** 8.3/8.5 (T036) | **Rule:** updated at
every release, never written once. This list names what is honestly
unproven or limited. Nothing here is a secret; a user who reads it
should not be surprised by the app.

## 1. Browser compatibility limits (Phase 4/5)

Unit + harness proof is green (`:feature-browser` 123/123 in the
Phase 6–7 gate, `specs/011-phase-6-7/proof.md`). What is **not** proven
is everything that needs a phone:

- **Web-compat table: 65 rows, all "not run".**
  `specs/010-phase-4-5/logs/web-compat-checklist.md` (T147) — the rows
  are written; none has been measured on a device.
- **50-site web-compat table:** unmeasured on a device.
- **LOW-tier 30-tab memory:** unmeasured (LOW device, 30 tabs open).
- **50k-history latency:** unmeasured.
- **Lite-mode data use:** unmeasured.
- **Default-player playback (SC-5.3 HLS/DASH, SC-5.4 remux):** the
  engine legs are green; **playback on a real device is open**
  (Phase 5 gate: SC-5.3 and SC-5.4 both PARTIAL for this reason).
- **Browser release gate 4.11** is owned by the Phase 4 spec; 8.2
  requires its pass and does not run it. Current state per
  `specs/010-phase-4-5/logs/browser-release-gate.md`: OFF, no flip.

None of the above is a defect in the code — it is unmeasured surface.
The release does not claim the browser is proven on phones until a
phone measures it.

## 2. Execution-ladder limits (Phase 2.8 / 2.0 spike)

The ladder is conservative by design. What it **cannot** do is a
limit, not a bug:

- **UIDT job** runs only when the user has just acted or the app is
  visible. It cannot start a transfer on its own later.
- **dataSync foreground service** cannot start from the background
  (Android 12+), except through an exemption (notification tap, exact
  alarm, battery-optimisation off). On Android 15 it has a 6h/24h
  budget; `onTimeout` behaviour is unmeasured (spike question 8).
- **WorkManager / JobScheduler** runs in ~10-minute slices. It is not
  a continuous download engine.
- **No "overnight exact start" and no "auto-start on reboot".** These
  promises were removed, not deferred. After reboot the app
  re-schedules the last chunk and posts a resume notification; the
  user resumes with a tap.
- **The 2.0 spike's six questions are all OPEN**
  (`specs/008/logs/spike-2-0-results-table.md`): UIDT screen-off 30+
  min; dataSync FGS timeout; WorkManager 02:00 in Doze; exact-alarm →
  FGS grant/no-grant; post-reboot; OEM killers. A measurement refines
  a conservative branch; it never resurrects a removed promise.

## 3. On-device rows still open (27)

`specs/008/logs/open-on-device-rows.md` (27 rows: 2.3 carried 4, 2.4
carried 2, spike 6, 2.8 legs 4, 2.11 radio 3, 2.13 calibration 5,
2.1/2.2 carried 3) — plus the 13 open rows recorded in
`specs/011-phase-6-7/logs/open-on-device-rows.md`. Every row is DONE
only with a device + Android version + measurement + evidence. The
owner tests on his device after the full plan is built (owner rule).

## 4. Known defects carried into the release

- **Portal-transfer resume stall — top defect before Alpha.**
  Intermittent; reproduced twice historically, did **not** reproduce
  in the Phase 6–7 gate (ResumeHarness 10/10 in both full runs).
  Mechanism unproven. The 8.1 re-proof suites (T016/T018) exercise
  the same resume path and may surface it again — if they do, it is
  reported as the known defect.
- **SpeedLimiter re-split (SC-5.1 PARTIAL) + presence flip (SC-5.4
  FAIL).** Known, carried. The arbiter work (9.2) touches the same
  bypass/burst path; if it reproduces the presence-flip, it is
  reported as the known-open defect.
- **sc007 checkpoint cost ~13–25% over the 5% bar** (Phase 2.3 proof
  §7). Owner-accepted baseline; the 5% bar is the Phase 8 hardening
  target (8.1 verdict, T017).
- **Proxy legs:** the Phase 6–7 gate's proxy failures were a test /
  harness size mismatch, not an engine defect — closed 2026-11-30
  (full `ProxyHarnessTest` 9/9 green on the VPS after the harness was
  started with `--file-size 64MiB`). Not a known issue; recorded here
  so it is not re-opened as one.

## 5. Platform notes

- **Per-app language:** English only. The locale config lists `en`
  alone; Urdu/Arabic translations do not exist (owner translation
  decision open — see `readiness-checklist.md` T041).
- **Publish is a copy, not a move.** A finished file is copied from
  the app-private `.part` file into MediaStore `Downloads/` — a large
  file needs ~2× disk space during publish, and the copy takes time.
  A free-space preflight runs before every download (`OUT_OF_SPACE`
  fails cleanly before any segment is fetched).
- **No custom SD / SAF destination.** The app publishes to
  MediaStore `Downloads/` only. A custom SD-card / SAF folder
  destination is not a feature in this build (no SAF / FileProvider
  code exists). See `readiness-checklist.md` T040.
- **16 KB page size:** the release AAB has not been checked yet
  (T037, pending on the 8.4 lane's release build). The debug APK is
  115 MB, dominated by unminified dex (~101 MB) plus ~18 MB of
  Netty QUIC desktop native libraries (macOS/Windows) that do not
  belong in an Android APK — both are release-build (R8 + packaging
  exclusion) work, not product defects.

## 6. What is NOT on this list

Anything proven green in a gate with evidence is not listed here.
Anything fixed and re-proven is removed at the release that proves
it. If an item on this list is fixed, the fix names its evidence;
"it felt fine" is not evidence.
