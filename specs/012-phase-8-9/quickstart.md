# Quickstart: Phase 8 Hardening + Phase 9 Torrent

**Feature**: `012-phase-8-9` | **Spec**: `spec.md` | **Plan**: `plan.md` | **Contracts**: `contracts/phase-8-9.md`

## 1. Setup

```sh
# Truststore + sandbox recipe (same as every phase — see ~/AGENTS.md for the run-build.sh quoting trap)
~/workspace/project-neo/sandbox/refresh-truststore.sh
cd ~/workspace/project-neo
./sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :feature-torrent:compileDebugKotlin :app:compileDebugKotlin assembleDebug
```

- Every JVM needs `-Djava.net.preferIPv4Stack=true` (`JAVA_TOOL_OPTIONS` carries it to the Gradle client JVM too).
- Baseline: record the pre-change compile result in `logs/baseline.md` (T001) before any code change.
- **No test suite is executed during the build** (owner workflow, same as spec 008): test tasks are compile-checked only. Suites run once, in the combined 8–9 verification gate (§2). A test task is done when the test code compiles and would fail against the unimplemented code by inspection.
- **Never push to GitHub, never run CI** — owner rule: all phases 0–9 complete locally first. The perf CI job is a file only.

## 2. Verification gate (ONE gate + ONE proof for 8–9, after the full build)

Live gates need a freshly restarted harness + `NEODM_HARNESS_BASE_URL` + `NEODM_HARNESS_FILE_SIZE`. Harness start (from `~/workspace/project-neo`, `JAVA_HOME=$HOME/.local/jdk17`, `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`): `~/toolchain-scratch/harness-install/bin/harness --host 0.0.0.0 --file-size 1GiB` for the checkpoint measurement (SC-8.1–SC-8.3), `--file-size 64MiB` for the other suites. Listeners HTTP 18080, HTTPS 18443, h2-only 18444, tls-both 18445; proxy ports 18031–18034 must stay free. Kill with `pkill -f "com.dreamsofts.neodm.harness.Main[K]t"`. The real harness has no reset endpoint — restart it fresh before full-suite runs.

| SC | Suite / proof |
|---|---|
| SC-8.1–SC-8.3 (checkpoint cost) | `CheckpointCostHarnessTest` (1 GiB, 10-run medians) + checkpoint-path microbenchmark + 64 MiB sc007 re-run (reported with spread) |
| SC-8.4 (bound re-proof) | `CheckpointBoundHarnessTest` (SC-002 re-proof) + kill-mid-download suite + no-fsync variant (must still fail the bound) |
| SC-8.5 (spike) | On-device runs per `specs/008/logs/spike-2-0-results-table.md` (Android 14/15/16) |
| SC-8.6 (27 rows) | On-device runs per `specs/008/logs/open-on-device-rows.md` (each DONE with evidence or OPEN with blocker) |
| SC-8.7 (chaos on device) | On-device chaos suite (architecture §13.7) + corrupt-DB rebuild + Safe Mode |
| SC-8.8 (perf budgets) | `:macrobenchmark:connectedCheck` on the reference device + `scripts/perf/check_budgets.py` against `perf-budgets.md` |
| SC-8.9 (Play pack) | Audit report + Data safety + privacy policy + listing/IP review (documents, not a suite) |
| SC-8.10 (release build) | `assembleRelease` + install + end-to-end run on the reference device + APK Analyzer size report + R8 mapping retained |
| SC-8.11 (rollout/crash) | Rollout runbook dry run + crash reporting live from the first beta (Play vitals) |
| SC-8.12–SC-8.13 (readiness/platform) | Readiness checklist with evidence per item; 16 KB emulator smoke; edge-to-edge/back, boot/restart, SD/SAF, per-app language checks on the release build |
| SC-9.1 (torrent gate) | Gate record (licenses from resolved artifacts, pin resolved, APK Analyzer 16 KB, spike torrent on a real device, size delta, route record) |
| SC-9.2–SC-9.3 (torrent engine) | `TorrentEngineTest` (fake session) + real torrent on a real device (magnet/.torrent/URL, pause/resume zero re-download, file selection, publish) |
| SC-9.4 (arbiter) | `ArbiterHarnessTest` (HTTP + torrent load under one cap) + bypass legs |
| SC-9.5–SC-9.8 (detail/seeding/Wi-Fi/flag) | `TorrentDetailTest` + `TorrentSeedingTest` + `TorrentWifiTest` + flag OFF/ON legs (fake session + device where a radio is needed) |
| SC-9.9 (remote intake) | Remote contract test: magnet/.torrent accepted after Phase 9 |

**On-device rows are not provable by the harness.** A row is DONE only with a measurement + evidence attached; "it felt fine" is not a measurement. The gate proof lists every row as DONE or OPEN.

## 3. On-device runs (what needs a phone)

- Reference device: ≈2 GB RAM, A53-class quad-core, 720p. Gate Android versions: minSdk 29 + Android 12/13/14/15/16 (17 when a device exists). Record device model + Android version per row.
- Spike rows (6) + carried rows (27) + chaos + perf calibration: see `specs/008/logs/spike-2-0-results-table.md` and `specs/008/logs/open-on-device-rows.md`.
- Torrent spike + gate torrent: a real torrent on a real device — a public-domain torrent (e.g. a Linux ISO or the project's own test torrent), never copyrighted content. Record the torrent used, the device, and the hash match.
- Owner rule: the owner tests on his device after the full plan is built. Never ask him to install/test intermediate builds; never send an APK for phone testing until the full plan is built.

## 4. Release-gate evidence (what the proof attaches)

- `logs/baseline.md` (T001), gate logs under `logs/` (never `/tmp`), the 1 GiB cost table + microbenchmark numbers, the spike table (filled), the 27-row table (DONE/OPEN), the Play pack, the readiness checklist, the 9.1 gate record, the torrent device-run record.
- JUnit XMLs live under `~/toolchain-scratch/sandbox-test/<module>/build/test-results/`: Android modules use `testDebugUnitTest/`; JVM `:harness` uses `test/`. Check the build log first — a failed compile leaves stale green XMLs.
