# Contract: Phase 8 Hardening + Phase 9 Torrent

**Feature**: `012-phase-8-9` | **Spec**: `spec.md` | **Plan**: `plan.md`

Normative rules for the implement team. Where this contract and the spec disagree, the spec wins and the disagreement is a defect to report, not a choice to make silently.

## §1. Checkpoint hardening (8.1)

1.1. A checkpoint is one `force()` + one Room commit of a segment's durable offset. The durability order is bytes → force → commit, always, for every segment, on every tick. No candidate changes it.
1.2. Measurement: 1 GiB harness file, warm harness, 10 enabled + 10 suppressed runs, medians; the reported cost carries the run-to-run spread. The 64 MiB sc007 runs in the same gate and is reported with its spread and the noise note.
1.3. Microbenchmark: one tick's `force()` cost and one tick's Room-commit cost are measured separately and reported separately.
1.4. Candidates, each alone, keep-or-revert by the 1 GiB A/B: (a) batched Room commit — one transaction per tick per download; (b) coalesced fsync — one `force()` per `.part` file per tick; (c) no-op skip — zero bytes since last checkpoint means no force/commit that tick.
1.5. Forbidden (never measured, never built): lengthening the checkpoint interval; dropping `force()`; dropping `PRAGMA synchronous = FULL`; batching commits across downloads; changing the bytes → force → commit order.
1.6. After every kept candidate: SC-002 bound re-proven; kill-mid-download = zero re-downloaded bytes; no-fsync variant still fails the bound.
1.7. Verdict: 1 GiB cost ≤5% (10-run medians). The proof names kept vs reverted candidates with measured costs.

## §2. On-device release gate (8.2)

2.1. The gate checklist is exactly the 2.0 spike's six questions + the 27 carried rows (spec 008 T112). No row added, none dropped.
2.2. A row is DONE only with device + Android version + measurement + evidence attached. A row that cannot run is OPEN with the blocker named — never claimed, never silently dropped.
2.3. Chaos on device: every §13.7 scenario ends with no data loss, bounded recovery, matching hash.
2.4. Perf budgets are MEASURED on the reference device (≈2 GB RAM, A53-class, 720p) with the Baseline Profile applied; a breach blocks the release and names the budget + measured value; a missing measurement is a failure, never a silent pass.
2.5. A spike measurement refines a conservative branch; it never resurrects a removed promise ("02:00:00 exact start", "auto-start on reboot", "overnight without the user on every phone").

## §3. Play distribution (8.3)

3.1. The audit report lists every permission and FGS type with its justification. `MANAGE_EXTERNAL_STORAGE`, AccessibilityService, and executable-code download are absent.
3.2. The Data safety form declares everything the app collects, shares, or sends — including MCP/remote traffic and (v2) torrent peer traffic.
3.3. The privacy policy states in plain words what leaves the device, in the same words as the in-app note.
3.4. Listing copy, screenshots, and the IP policy contain no unauthorised-download encouragement and no infringing content; DRM exclusion and the site-gate are recorded.
3.5. An unanswered Play-policy question is recorded as an open question for the owner, never resolved in the listing's favour.

## §4. Release pipeline (8.4)

4.1. Release builds are signed with the release key; the keystore is never in the repo; a build without the key fails loudly.
4.2. Versioning: `versionCode` = major × 1,000,000 + minor × 10,000 + patch × 100 + build, monotonic; `versionName` = the train name. The `0.1.0-alpha` placeholder never ships.
4.3. R8 full mode; the mapping file is retained per release; the release build works end-to-end on the reference device.
4.4. Changelog in user words per release. Staged rollout with named percentages; rollout stops below 99.0% crash-free sessions (Play vitals).
4.5. Safe Mode + diagnostics export verified on the release build before the rollout starts. Crash reporting live from the first beta; crash-free sessions quoted from the record.

## §5. Readiness (8.5)

5.1. The plan §8.5 checklist gates every production release; one red item blocks it.
5.2. Known-issues list names browser-compat limits and execution-ladder limits honestly.
5.3. Every native library in the release AAB is 16 KB-aligned (APK Analyzer) + 16 KB emulator smoke passes.
5.4. Edge-to-edge + predictive back verified on Android 15+; boot/restart matches the ladder (no FGS start, no auto-start); SD/SAF publish + FileProvider open/share verified; per-app language honoured; `Pro` flags separable with no billing SDK present.

## §6. Torrent decision gate (9.1)

6.1. The gate record names: jlibtorrent license (MIT) + libtorrent license (BSD-3) read from the resolved artifacts, with the attribution text that ships; no GPL component present.
6.2. The pin is verified to exist in the declared repository at gate time; the repository is declared centrally and content-filtered to `com.frostwire`.
6.3. The 64-bit native libraries are verified 16 KB-aligned; a failure fails the gate.
6.4. One real torrent completes on a real device with matching piece hashes; the AAB size delta is recorded.
6.5. A native crash is contained to the torrent session or the containment gap is a gate failure.
6.6. The gate record states the chosen route and why the others were rejected. **9.2 does not start until this gate passes.**

## §7. Torrent engine (9.2)

7.1. `TorrentEngine` lives in `:feature-torrent` and speaks the core-engine event model. A torrent row is a `downloads` row (`transferKind = TORRENT`, `transport = TORRENT`). No parallel download universe.
7.2. Intake: magnet / `.torrent` / torrent-URL; file-selection flow before start; the URL fetch obeys the Wi-Fi-only flag.
7.3. File selection is per-file, persisted (`torrent_files` + JSON snapshot in one transaction; the table is truth on disagreement); unselected files are never fetched; selection survives restart.
7.4. Pause/resume uses libtorrent resume data; zero pieces re-downloaded on resume.
7.5. Completion publishes through the same single-pass verify+publish (SHA-256, `actualHash` recorded).
7.6. Remote/MCP intake accepts magnet/.torrent after Phase 9 (the Phase 7 "not supported" path is updated).
7.7. The arbiter owns the single global bucket; the HTTP global bucket hands over to it; never two global buckets; torrent never acquires from `SpeedLimiter` directly.
7.8. Torrent rate = global budget − measured HTTP actual, recomputed once per second, floored at max(64 KiB/s, 10% of the cap) while a cap is set.
7.9. Full-speed-when-away bypass works through the arbiter for both transports.
7.10. Peers, tracker status, and piece map come from the session; a peerless torrent says so plainly.
7.11. Seeding defaults OFF; opt-in caps (ratio 1.0, time 60 min, user-changeable); seeding stops on metered networks unless explicitly allowed; seeding never auto-starts after reboot; seeding runs under the ladder (dataSync FGS) with its Play declaration.
7.12. Torrents are Wi-Fi-only by default (global + per-torrent); on mobile data they wait in `WAITING_NETWORK` (metered reason) and download nothing, including metadata fetch.
7.13. The feature flag (`torrent_enabled`, default OFF) gates intake + engine start; flag OFF means clear "not supported yet" state and no libtorrent session.
7.14. Release ABIs are `arm64-v8a` + `armeabi-v7a` (debug adds `x86_64`); the AAB size delta is recorded.
7.15. Forbidden: a second global bucket; torrent acquiring from `SpeedLimiter`; a second torrent state table; persisting the piece bitmap in Room; skipping the publish hash for torrents; a BitTorrent harness scenario as "proof" (proof is a real torrent on a real device + unit tests against a fake session).
