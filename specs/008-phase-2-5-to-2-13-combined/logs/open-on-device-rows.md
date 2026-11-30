# Open on-device rows — Phase 2.4–2.13 (spec 008, T112)

Date: 2026-11-27. Every on-device row left OPEN across 2.4–2.13, collected
in one place so the combined Phase 2 verification gate lists them **open
instead of claiming them**. Nothing here is proven by the harness; the
harness proves the engine contract, and a phone proves the row.

**Owner rule:** the owner tests on his device after the full plan is
built. There is no phone in the build environment. A row is DONE only
with a measurement + evidence attached; "it felt fine" is not a
measurement.

## Carried from 2.3 (spec 006 proof §10 — still open)

| # | Row | Needs | Why a phone |
|---|---|---|---|
| 1 | Literal `kill -9` / force-stop / swipe-away mid-download, then resume (SC-001 qualification) | Any Android phone, `adb` | The sandbox can only simulate a kill (pause + rollback); only the OS can really kill the process mid-write. |
| 2 | `adb reboot` + true power-cycle, then recovery (SC-002 qualification) | Phone + `adb` | Power loss is the bound the checkpoint design promises (≤ one interval × active segments); only a real power cut proves it. |
| 3 | LOW-tier checkpoint bound on a real LOW device (3 s interval) | Real LOW device | The bound is per-segment throughput × interval; throughput on a real low-end device is unmeasured. |
| 4 | 1 GiB benchmark (not re-run since 2.1; 64 MiB measured by SC-007) | Phone, 1 GiB harness file | Delta-testing judgment deferred it; the full-plan device pass is where it lands. |

## Carried from 2.4 (spec 007 spec.md SC-003 / Assumptions)

| # | Row | Needs | Why a phone |
|---|---|---|---|
| 5 | Notification tap-through to the referrer page (link-expired flow) | Phone + in-app browser | The in-app browser is Phase 4.4; the harness proves the engine contract and the event payload only. |
| 6 | Literal expired-link flow on a real device | Phone, a link that expires mid-download | Same as 5 — the full user-facing flow, not the engine event. |

## 2.0 spike — execution-ladder measurements (spec 008 T080, `logs/spike-2-0-results-table.md`)

All six rows OPEN. Device: Android 14, 15, and 16 (each row is measured
per version where stated). The ladder takes the conservative branch until
a measurement lands; a measurement refines a branch but can never
resurrect a removed promise ("02:00:00 exact start", "auto-start on
reboot", "overnight without the user on every phone").

| # | Question | Android | Measurement |
|---|---|---|---|
| 7 | UIDT job, screen off 30+ min: does a user-initiated job keep transferring, or does the system stop it? | 14 / 15 / 16 | Bytes over 30+ min screen-off; job survived to completion or not. |
| 8 | dataSync FGS timeout / `onTimeout`: does the 6h/24h budget end the service, and does `onTimeout` run before the kill? | 15 (budget is Android 15+) | Time to `onTimeout`; whether the pause-checkpoint completed before the service stopped. |
| 9 | WorkManager at 02:00 in Doze: does a scheduled window run, defer, or refuse — and what does the user get told? | 14 / 15 / 16 | Window outcome (ran / deferred / refused), delay to first run, notification shown. |
| 10 | `SCHEDULE_EXACT_ALARM` → FGS start: does an alarm fire start the foreground service from the exemption, with and without the grant? | 14 / 15 / 16 | FGS started from the alarm (grant) / fallback taken (no grant). |
| 11 | Post-reboot behaviour: does the queue survive, does WorkManager re-schedule, and does anything auto-start? | 14 / 15 / 16 | Rows + offsets after reboot; WorkManager state; whether any download started before a user tap (an auto-start would be a defect, not a design change). |
| 12 | OEM battery killers: do vendor power managers stop background work the platform allows? | 14 / 15 / 16, per OEM | Which OEM behaviours stopped a chunk / killed the process; whether tap-to-resume recovered it. |

## 2.8 Execution ladder (spec 008 SC-8.1–SC-8.4 — on-device legs)

| # | Row | Needs | Why a phone |
|---|---|---|---|
| 13 | UIDT long download, screen off (SC-8.1) | Android 14/15/16, long download | Same measurement as spike row 7; the harness leg proves one UIDT job is submitted, the phone proves it survives. |
| 14 | FGS timeout simulation (SC-8.1 — `onTimeout` checkpoints and stops cleanly) | Android 15 | Same measurement as spike row 8. |
| 15 | Reboot queue recovery (SC-8.4) | Android 14/15/16 | Same measurement as spike row 11 (harness proves the simulated reboot; the phone proves the real one). |
| 16 | Scheduled-window outcome (SC-8.2) | Android 14/15/16 | Same measurement as spike row 9. |

## 2.11 Network policy (spec 008 SC-11.2–SC-11.3 — on-device legs)

| # | Row | Needs | Why a phone |
|---|---|---|---|
| 17 | Wi-Fi → mobile switch mid-download on a real radio | Phone with Wi-Fi + mobile data | The harness proves the policy with a fake connectivity source; only a real radio switch proves the stop lands within one progress tick on device. |
| 18 | Wi-Fi off/on mid-download | Phone | Same — real radio state change, not a fake callback. |
| 19 | Captive-portal sign-in on a real portal | Phone + a real captive portal (hotel/airport Wi-Fi) | The harness portal answers canned HTML; a real portal's redirect/certificate behaviour is unproven. |

## 2.13 Low-end performance — reference-device calibration (spec 008, `perf-budgets.md`)

Reference device: ≈2 GB RAM, A53-class quad-core, 720p. Every budget
below is a **TARGET (uncalibrated)** until this phone measures it.

| # | Row | Needs | Why a phone |
|---|---|---|---|
| 20 | Tier-knob calibration on the reference device | ≈2 GB RAM, A53-class phone | The tier table's starting values are 2.1's proven connection numbers; calibration changes one table, not ten call sites — but only a measurement can set it. |
| 21 | Cold start → first frame ≤ ~1.5 s (`StartupBenchmark`, `timeToInitialDisplayMs`) | Reference device | Macrobenchmark numbers on the reference device are open without a phone. |
| 22 | Jank < ~5% on a 500-item list + 4 active downloads | Reference device | Same. |
| 23 | AAB install size (TBD at calibration — no number in architecture §14.2) | Reference device | Same. |
| 24 | Idle main-process memory (TBD at calibration) | Reference device | Same. |

## 2.1/2.2 carried rows (still open, same device pass)

| # | Row | Needs |
|---|---|---|
| 25 | LOW-tier connection cap with stealing on a real LOW device (2.2) | Real LOW device |
| 26 | True kill -9 mid-split, then resume (2.2) | Phone + `adb` (same family as row 1, during a resplit) |
| 27 | Real 128-connection download on a real device (2.1 T039 context) | Phone + 128 MiB harness file |

## What is NOT an on-device row

- The 2.4 deferred verification (T050–T055, RetryHarnessTest 10 failures,
  RecoveryTest 1 failure, the 7 resume-area failures question) is a
  **combined-gate** item, not an on-device row — it is settled by re-running
  suites against current code, on this machine.
- The `REFRESHING_LINK`/`dormantStates` conflict and the `heal_log`
  data-model §1.3 discrepancy are **artifact** items for the combined
  gate, not device rows.
