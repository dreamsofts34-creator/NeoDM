# NeoDM Alpha — Device-gate checklist (owner-handled)

**Build:** dev-signed release build, due 12:00 PKT 2026-11-30 (owner order:
"Build krke release dedo baki ma khud dekh longa"). **Scope:** install the
build, run the checks below on your phone, reply DONE / OPEN per item (a
screenshot where something fails is enough). Nothing here blocks the
handover — the gate is yours, these rows just need your verdict.
Source: spec 012 tasks T039–T040, T043–T048; spike table
`specs/008-phase-2-5-to-2-13-combined/logs/spike-2-0-results-table.md`;
27 carried rows
`specs/008-phase-2-5-to-2-13-combined/logs/open-on-device-rows.md`.

## 1. Install + smoke (5 min)

- [ ] Build installs on your phone, app opens, no crash on first launch.
- [ ] Start one download — it progresses, pauses, resumes, finishes; hash matches.
- [ ] Edge-to-edge looks right on Android 15+ (content not hidden under system bars) — T038 fix.
- [ ] Per-app language (Urdu / English / Arabic) is honoured if you switch it.
- [ ] Note the install size shown on the phone (release build should be far below the 115 MB debug APK).

## 2. Boot + storage (T039, T040)

- [ ] T039 — Reboot with a download queued/paused: after reboot the queue state matches (resume notification / WorkManager re-scheduled, no foreground-service start, no auto-start).
- [ ] T040 — Set an SD card / SAF folder as destination: file publishes there, and open/share works via the app (never a raw path). Fill storage and check the error is clean, not a crash.

## 3. Spike — 6 questions (T043)

- [ ] Screen off 30+ min mid-download: does it keep going / resume cleanly?
- [ ] WorkManager at 02:00 in Doze: does the scheduled work run?
- [ ] Exact alarm → foreground-service grant / no-grant behaviour.
- [ ] Post-reboot behaviour (same as T039, record once).
- [ ] OEM background-killer behaviour on your phone (POCO): does the download survive?
- [ ] dataSync foreground-service timeout behaviour.

## 4. Carried rows — 27, in 6 groups (T044)

Mark each group DONE or OPEN; only the failing row needs detail.

- [ ] 2.3 carried (crash-safe recovery: literal kill -9 / force-stop, adb reboot + true power-cycle, LOW-tier bound, 1 GiB benchmark).
- [ ] 2.4 carried (retry / backoff / link-expiry on device).
- [ ] 2.8 execution-ladder legs on device.
- [ ] 2.11 network-policy radio rows on device.
- [ ] 2.13 low-end calibration on the reference device.
- [ ] 2.1 / 2.2 carried rows (segment planner + re-splitting on device).

## 5. Chaos — 7 scenarios (T045–T047)

No data loss, bounded recovery, matching hash in every scenario.

- [ ] Kill the worker mid-download. [ ] Corrupt the DB (Doctor rebuilds from the journal snapshot, `.part` bytes untouched, rebuild state shown). [ ] Delete / truncate a `.part` file. [ ] Disk full mid-download. [ ] Network flap mid-download. [ ] Kill the browser process. [ ] Safe Mode: only `safeModeEligible` modules run, banner shows, diagnostics export works.

## 6. Performance — reference device (T048)

Record as MEASURED (cold start, jank, install size, idle memory, 1 GiB wall time, 4-parallel-files wall time). A breach blocks the release and names the budget + measured value.

## Out of scope for this build (already decided)

- Torrent (T049–T080) — deferred to after Alpha by owner decision 2026-11-30 09:24 PKT.
- Play account type + privacy-policy live URL — still open owner decisions; they block Play submission, not this dev-signed build.
- Push to main + CI — waits for your device verdict.
