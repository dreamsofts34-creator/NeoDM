# 2.0 Spike — results table (template)

Date: 2026-11-27. Phase 2.8 (T080, US-8.4, contracts §4.9).

The 2.0 spike measures the six execution-ladder questions on a real
phone. **All measurements are OPEN** — there is no phone in the build
environment, and no row below is a measurement. The ladder is designed
from the documented platform rules (review.md G-04/G-05 sources:
developer.android.com UIDT, FGS restrictions, FGS timeout, Android 16
behaviour changes); where a rule can only be settled by a device
measurement, the ladder takes the conservative branch, and this table
records — per question — which branch that is and which measurement
would change it (research Decision 2.8-1).

## How to run the spike (when a phone is available)

Throwaway app (or the NeoDM debug build) + the fault-injection
harness: one long download per question, device screen off where the
question says so, Android 14, 15, and 16. Record the device model,
the Android version, the measurement, and the log/evidence for every
row. A row is DONE only with a measurement + evidence attached; "it
felt fine" is not a measurement.

## Results

| # | Question | Device model | Android version | Measurement | Log / evidence | Status |
|---|----------|--------------|-----------------|-------------|----------------|--------|
| 1 | UIDT job, screen off 30+ min: does a user-initiated job keep transferring with the screen off, or does the system stop it? | — | 14 / 15 / 16 | Bytes transferred over 30+ min screen-off; whether the job survived to completion | JobScheduler dumps + transfer log | OPEN |
| 2 | dataSync FGS timeout / `onTimeout`: does the 6h/24h budget end the service, and does `onTimeout` run before the kill? | — | 15 (budget is Android 15+) | Time to `onTimeout`; whether the pause-checkpoint completed before the service stopped | Service lifecycle log + Room offsets before/after | OPEN |
| 3 | WorkManager at 02:00 in Doze: does a scheduled window run, defer, or refuse — and what does the user get told? | — | 14 / 15 / 16 | Window outcome (ran / deferred / refused), delay to first run, notification shown | WorkManager diagnostics + notification log | OPEN |
| 4 | `SCHEDULE_EXACT_ALARM` → FGS start: does an alarm fire start the foreground service from the exemption, with and without the grant? | — | 14 / 15 / 16 | FGS started from the alarm (grant) / fallback taken (no grant) | Alarm + service lifecycle log | OPEN |
| 5 | Post-reboot behaviour: does the queue survive, does WorkManager re-schedule, and does anything auto-start? | — | 14 / 15 / 16 | Rows + offsets after reboot; WorkManager state; whether any download started before a user tap | Room dump + WorkManager diagnostics | OPEN |
| 6 | OEM battery killers: do vendor power managers (background restrictions, app killers) stop background work the platform allows? | — | 14 / 15 / 16 | Which OEM behaviours stopped a chunk / killed the process; whether tap-to-resume recovered it | Device logs + vendor settings state | OPEN |

## Conservative branch per question (until the measurement lands)

| # | Conservative branch the ladder takes now | Measurement that would change it |
|---|-------------------------------------------|----------------------------------|
| 1 | Assume a UIDT job MAY be stopped with the screen off: the ladder never promises overnight UIDT completion; background chunks + tap-to-resume stay the fallback, and the progress notification stays the user's Stop. | A 30+ min screen-off run completing on all three Android versions would let the ladder promise UIDT for long user-visible downloads. |
| 2 | Assume the 6h budget IS enforced: `onTimeout` pauses every RUNNING download (checkpoint first) and stops cleanly; the engine never assumes the budget does not exist. | A run showing the budget is not enforced on a given version would only relax logging — the pause-on-timeout stays, because a budget that exists on one version must be honoured on all. |
| 3 | Assume Doze defers or refuses the window: a scheduled window is described as a window, never as an exact start time ("02:00:00 sharp" is a removed promise); a refused chunk posts tap-to-resume instead of silence. | A 02:00 Doze run that starts on time on all three versions would let the scheduler describe windows more precisely — never as an exact-time promise. |
| 4 | Assume the FGS start from an alarm may be denied without the grant: without the grant no exact start is attempted and the window falls back to chunks / tap-to-resume. | A grant/no-grant pair of runs confirming the exemption would confirm the rung as built; a denial WITH the grant would send the rung back to design. |
| 5 | Assume nothing survives except Room and WorkManager's persisted queue: boot re-schedules the last chunk and posts a resume notification; boot and recovery never auto-start a download. | A reboot run showing WorkManager does NOT persist the chunk would move the re-schedule into the app's own persisted schedule (Phase 3.5); a run showing an auto-start would be a defect, not a design change. |
| 6 | Assume OEM killers stop background work the platform allows: tap-to-resume + the settings guide are the recovery path, and no background promise is made for affected devices. | Per-OEM measurements would let the guide name the exact vendor setting to change; they would never remove the tap-to-resume fallback. |

## Removed promises (do not re-add without a measurement)

"02:00:00 exact start", "auto-start on reboot", "overnight without
the user on every phone" — removed by 2.8 (plan §2.8, contracts §4.8).
A spike measurement can refine a branch above; it cannot resurrect a
removed promise.
