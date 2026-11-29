# Open on-device rows — Phase 3 (gate record, T109)

Everything in this file is OPEN after the combined Phase 3+4 JVM gate.
None of it is proven by the sandbox: the JVM gate proves logic, SQL,
and harness behaviour; only a phone proves what a phone does. The
owner tests on his device after the full plan (owner rule).

Reference device for every row below: a low-end Android phone,
≈2 GB RAM, A53-class SoC (the 2.0 spike's reference class), Android
14 (API 34) unless the row says otherwise. "Why a phone" is stated
per row — a row is DONE only with a measurement + evidence on that
device, never with a sandbox argument.

## Phase 3 rows

### 1. Overnight scheduler windows (SC-3.5.1, SC-3.5.3)
- Needs: the reference device, left overnight with the app in the
  background, battery optimisation ON (the default OEM state).
- Why a phone: WorkManager chunks and exact alarms are deferred,
  batched, or dropped by Doze/App Standby and by OEM task killers
  (the Help page's OEM steps exist because of this). The JVM gate
  proves the window evaluator and the chunk/alarm calls; it cannot
  prove the OS actually runs them at 02:00.
- Evidence needed: a window 02:00–06:00 runs its chunks (or the
  honest "could not run" notice appears); at 06:00 running
  downloads pause at a checkpoint.

### 2. TalkBack on a real device (SC-3.13.2)
- Needs: the reference device with TalkBack on, Android 14.
- Why a phone: Robolectric compose tests assert nodes exist and are
  displayed; they cannot prove focus order, traversal, or that a
  spoken announcement matches the control. Only TalkBack proves the
  add → download → complete flow end to end with no unlabeled
  control.
- Evidence needed: the full flow completed by touch exploration +
  TalkBack, no unlabeled control found.

### 3. QS tile + Glance widget on a real device (SC-3.12.2)
- Needs: the reference device, Android 14 (tile) + a launcher that
  hosts Glance widgets.
- Why a phone: the tile service and the widget update through the
  system; Robolectric cannot host a QS tile or a real Glance
  surface. The gate proves the tile's pause/resume logic and the
  widget's per-GlanceId state in unit tests only.
- Evidence needed: tile tap pauses all running downloads and flips
  to "Resume all"; the widget shows the active download's progress
  within 5 s of a state change with no timer wake.

### 4. Reference-device calibration — SC-3.3.3 (notification tick)
- Needs: the reference device, 4 active downloads, MID tier.
- Why a phone: the JVM gate proves the engine emits progress at
  most once per tier tick (LOW 1 Hz / MID 2 Hz / HIGH 2–4 Hz) and
  the list is a conflated StateFlow; jank under the 5% budget is a
  frame-timing property of a real display + real GPU, not of the
  JVM. The harness numbers are proven in the gate; the device
  numbers stay open.
- Evidence needed: 4 active downloads update the list at most twice
  a second on MID, jank under the 5% budget (frame-time histogram).

### 5. Reference-device calibration — SC-3.10.1 (FTS + scroll)
- Needs: the reference device, 5,000 seeded rows.
- Why a phone: the JVM gate proves the FTS MATCH query returns the
  exact rows; "<200 ms" and "scrolls without jank" are device
  properties (SQLite on flash, list recycling on a real GPU).
- Evidence needed: searching "report" returns in under 200 ms on
  the device; scrolling the result shows no jank over the 5%
  budget; a tag filter returns exactly the tagged rows.

### 6. Reference-device calibration — SC-3.5.2 (data-cap accounting)
- Needs: the reference device, cap 200 MB / 5 h, 3×100 MB files.
- Why a phone: the gate proves the cap transaction counts bytes the
  engine actually wrote and that WAITING_LIMIT is entered/exited;
  the wall-clock behaviour (bytes actually written per period on a
  real radio, period rollover while the app is backgrounded) needs
  the phone.
- Evidence needed: the second file pauses at 200 MB total with
  WAITING_LIMIT shown; next period it resumes from its durable
  offset and completes.

## Carried rows (from spec 008, still open)

### 7. 2.0 spike measurements (spec 008 T080)
- Six questions, all OPEN (device measurements): the spike table at
  `specs/008-phase-2-5-to-2-13-combined/logs/spike-2-0-results-table.md`
  records the conservative branch taken per question. The scheduler
  (3.5) and the execution ladder (2.8) run on the conservative
  branches until a phone measures them.

### 8. 1 GiB benchmark
- Needs: the reference device, a 1 GiB file, Wi-Fi.
- Why a phone: the sandbox proves correctness and hash match at
  64 MiB; sustained throughput, thermal throttling, and the LOW-tier
  connection cap at 1 GiB are device properties. Not re-run under
  delta-testing judgment — this row is the one place it is measured.
- Evidence needed: 1 GiB download completes with matching hash;
  peak live workers and wall time recorded per tier.

### 9. LOW-tier checkpoint bound on a real LOW device (from 2.3)
- Needs: a real LOW-tier device (≤2 GB RAM class).
- Why a phone: the sandbox bound (re-requested ≤ interval ×
  throughput + 128 KiB per segment) is proven at 64 MiB; the LOW
  tier's 3 s checkpoint interval against real flash latency is a
  device measurement.
- Evidence needed: kill mid-download, re-requested bytes within the
  bound, hash matches.

### 10. True kill -9 / force-stop / swipe-away + adb reboot + true power-cycle (from 2.1–2.3)
- Needs: the reference device, `adb` + a real power cycle.
- Why a phone: the sandbox simulates process death (pause +
  rollback to the pre-pause snapshot); only a real kill proves the
  durable-offset promise (zero re-downloaded bytes after kill, at
  most one checkpoint interval after power loss).
- Evidence needed: kill -9 mid-download → zero re-downloaded bytes,
  hash matches; reboot/power-cycle → within the bound, no lost rows.

## Phase 4 rows (combined gate — WebView is never proven by the JVM gate)

Spec 010 quickstart §3: these stay OPEN here and are proven on-device
in the Phase 8.2 on-device release gate (spec 010
`logs/open-on-device-rows.md` after T151 records them in full).

### 11. In-app browser rendering + navigation on a real device (4.1–4.4)
- Needs: the reference device, real sites.
- Why a phone: the JVM gate proves the browser engine wiring and the
  tab model; only a phone proves pages render, navigation works, and
  the in-app browser behaves on a real WebView.

### 12. Media extraction on real pages (4.5)
- Needs: the reference device, real pages.
- Why a phone: the links/media the extractor finds must match what
  the user sees on the page; the sandbox proves the extractor logic
  against canned HTML, not real pages.

### 13. 4.11 release gate: web-compat + perf + chaos, on-device
- Needs: the reference device.
- Why a phone: the JVM gate only checks the release-gate runner +
  table shape (T145); the compat/perf/chaos measurements run on-device.

## Carried rows — full enumeration (spec 008, 27 rows)

Full detail (device, Android version, measurement) lives in
`specs/008-phase-2-5-to-2-13-combined/logs/open-on-device-rows.md`;
the table below is the checklist so the device pass can tick all 27
off in one place. Rows 7–10 above group them; this table enumerates
them with spec 008's numbering kept stable.

| # | Row | Needs |
|---|---|---|
| 1 | Literal `kill -9` / force-stop / swipe-away mid-download, then resume | Any Android phone, `adb` |
| 2 | `adb reboot` + true power-cycle, then recovery | Phone + `adb` |
| 3 | LOW-tier checkpoint bound on a real LOW device (3 s interval) | Real LOW device |
| 4 | 1 GiB benchmark (not re-run since 2.1; 64 MiB measured by SC-007) | Phone, 1 GiB harness file |
| 5 | Notification tap-through to the referrer page (link-expired flow) | Phone + in-app browser (Phase 4.4) |
| 6 | Literal expired-link flow on a real device | Phone, a link that expires mid-download |
| 7 | 2.0 spike: UIDT job, screen off 30+ min — keeps transferring? | Android 14 / 15 / 16 |
| 8 | 2.0 spike: dataSync FGS timeout / `onTimeout` — budget ends the service? | Android 15 (budget is 15+) |
| 9 | 2.0 spike: WorkManager at 02:00 in Doze — runs, defers, or refuses? | Android 14 / 15 / 16 |
| 10 | 2.0 spike: `SCHEDULE_EXACT_ALARM` → FGS start, with and without the grant | Android 14 / 15 / 16 |
| 11 | 2.0 spike: post-reboot behaviour — queue survives, anything auto-starts? | Android 14 / 15 / 16 |
| 12 | 2.0 spike: OEM battery killers — vendor power managers stop allowed work? | Android 14 / 15 / 16, per OEM |
| 13 | UIDT long download, screen off (SC-8.1) | Android 14/15/16, long download |
| 14 | FGS timeout simulation — `onTimeout` checkpoints and stops cleanly (SC-8.1) | Android 15 |
| 15 | Reboot queue recovery (SC-8.4) | Android 14/15/16 |
| 16 | Scheduled-window outcome (SC-8.2) | Android 14/15/16 |
| 17 | Wi-Fi → mobile switch mid-download on a real radio | Phone with Wi-Fi + mobile data |
| 18 | Wi-Fi off/on mid-download | Phone |
| 19 | Captive-portal sign-in on a real portal | Phone + real captive portal |
| 20 | Tier-knob calibration on the reference device | ≈2 GB RAM, A53-class phone |
| 21 | Cold start → first frame ≤ ~1.5 s (`StartupBenchmark`) | Reference device |
| 22 | Jank < ~5% on a 500-item list + 4 active downloads | Reference device |
| 23 | AAB install size (TBD at calibration) | Reference device |
| 24 | Idle main-process memory (TBD at calibration) | Reference device |
| 25 | LOW-tier connection cap with stealing on a real LOW device (2.2) | Real LOW device |
| 26 | True kill -9 mid-split, then resume (2.2) | Phone + `adb` |
| 27 | Real 128-connection download on a real device (2.1 T039 context) | Phone + 128 MiB harness file |

## What is NOT an on-device row

- The 3 open sandbox defects (sc007 checkpoint-cost baseline,
  SpeedLimiter re-split + presence-flip) are **combined-gate** items —
  settled by re-running suites on this machine, not by a phone.
- The Phase 2 portal-transfer resume stall (top defect before Alpha) is
  a **production fix + sandbox verification** item, not a device row.
