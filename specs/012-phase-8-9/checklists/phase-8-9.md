# Checklist: Phase 8 Hardening + Phase 9 Torrent

**Feature**: `012-phase-8-9` | **Date**: 2026-11-27

## Phase 8 — Hardening

- [ ] CHK001 — The 5% bar is NOT relaxed anywhere in this spec (spec 006 proof §7 decision stands); the 1 GiB measurement is the verdict, the 64 MiB sc007 is reported with its spread.
- [ ] CHK002 — No checkpoint candidate lengthens the interval, drops `force()`/`synchronous = FULL`, batches across downloads, or changes bytes → force → commit order (contract §1.5).
- [ ] CHK003 — The SC-002 bound, kill-mid-download zero-re-download, and the no-fsync tripwire are re-proven after every kept candidate (FR-809–FR-811).
- [ ] CHK004 — The 2.0 spike table + all 27 carried on-device rows are the 8.2 gate input; no row added, none dropped; a row is DONE only with measurement + evidence.
- [ ] CHK005 — A spike measurement refines a conservative branch and never resurrects a removed promise ("02:00:00 exact start", "auto-start on reboot", "overnight without the user on every phone").
- [ ] CHK006 — Perf budgets are MEASURED on the reference device; a breach blocks the release; a missing measurement is a failure, never a silent pass.
- [ ] CHK007 — The permissions audit confirms the forbidden three are absent (`MANAGE_EXTERNAL_STORAGE`, AccessibilityService, executable-code download).
- [ ] CHK008 — Data safety + privacy policy cover MCP/remote traffic and (v2) torrent peer traffic; the policy wording matches the in-app note.
- [ ] CHK009 — Listing copy + screenshots contain no unauthorised-download encouragement and no infringing content; DRM exclusion + site-gate recorded.
- [ ] CHK010 — The keystore is never in the repo; a release build without the key fails loudly.
- [ ] CHK011 — Versioning follows the scheme (monotonic `versionCode`, train `versionName`); the `0.1.0-alpha` placeholder never ships.
- [ ] CHK012 — Staged rollout has named percentages + the 99.0% crash-free stop threshold from Play vitals; Safe Mode + diagnostics export verified before rollout.
- [ ] CHK013 — The readiness checklist gates every production release; one red item blocks it.
- [ ] CHK014 — 16 KB alignment verified (APK Analyzer + emulator smoke); edge-to-edge + predictive back, boot/restart, SD/SAF + FileProvider, per-app language each verified on the release build.
- [ ] CHK015 — `Pro`-gated features are behind separable flags; no billing SDK is present.

## Phase 9 — Torrent

- [ ] CHK016 — The 9.1 gate passes BEFORE any 9.2 task starts (license, repo + pin, 16 KB, size, containment, real torrent on a real device, route record).
- [ ] CHK017 — jlibtorrent MIT + libtorrent BSD-3 read from the resolved artifacts; no GPL component present.
- [ ] CHK018 — The pin is verified to exist in the declared repository at gate time; the repo is declared centrally and content-filtered to `com.frostwire`.
- [ ] CHK019 — A torrent row is a `downloads` row; no parallel download universe; no second global bucket; torrent never acquires from `SpeedLimiter` directly.
- [ ] CHK020 — The arbiter recomputes once per second; the torrent rate never falls below max(64 KiB/s, 10% of the cap) while a cap is set.
- [ ] CHK021 — Seeding defaults OFF; Wi-Fi-only is the torrent default; the feature flag defaults OFF until the gate passes.
- [ ] CHK022 — Seeding never auto-starts after reboot (T048 rule); seeding runs under the ladder (dataSync FGS) with its Play declaration.
- [ ] CHK023 — File selection is persisted (table + JSON in one transaction; the table is truth on disagreement); unselected files are never fetched.
- [ ] CHK024 — Completion publishes through the same single-pass verify+publish (SHA-256, `actualHash` recorded); the publish hash is never skipped for torrents.
- [ ] CHK025 — libtorrent resume data is a session cache in app-private storage, never a second source of truth; the piece bitmap is never persisted in Room.
- [ ] CHK026 — Torrent proof is a real torrent on a real device + unit tests against a fake session; no BitTorrent harness scenario is claimed as proof.
- [ ] CHK027 — Remote/MCP intake accepts magnet/.torrent after Phase 9 (the Phase 7 "not supported" path is updated).
- [ ] CHK028 — Release ABIs are `arm64-v8a` + `armeabi-v7a` (debug adds `x86_64`); the AAB size delta is recorded.

## Cross-cutting

- [ ] CHK029 — Every FR maps to at least one task (tasks.md FR → task table); every SC maps to at least one test task (tasks.md SC → test-task table).
- [ ] CHK030 — No task in this spec edits another spec, PHASES.md, or MEMORY.md; no code changes, no builds, no test runs, no GitHub/CI in this (docs-only) lane.
