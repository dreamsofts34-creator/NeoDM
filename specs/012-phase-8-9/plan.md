# Implementation Plan: Phase 8 Hardening + Phase 9 Torrent (v2)

**Branch**: `012-phase-8-9` | **Date**: 2026-11-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/012-phase-8-9/spec.md`

## Summary

This plan finishes the product for release and then adds torrent — in that order, and torrent only after its decision gate passes. Phase 8 has two halves: (1) **checkpoint hardening** — measure the 5% bar honestly at 1 GiB, then apply three measured optimisation candidates (batched Room commit, coalesced fsync, no-op skip) that never touch the durability ordering; and (2) **the release** — the 2.0 spike and all 27 carried on-device rows run as the release gate on real phones, the chaos suite and perf budgets are proven on the reference device, Play declarations + listing/IP are packed, signed release builds with a real versioning scheme + R8 + staged rollout + rollback, and a final readiness checklist that blocks any red item. Phase 9 is gated: **9.1 decides** (license, repo + pin, 16 KB, size, crash isolation, real torrent on a real device) and **9.2 builds** only if the gate passes — `TorrentEngine` in the isolated `:feature-torrent` module, magnet/.torrent/URL intake with file selection, the single global-bucket arbiter shared with HTTP, peers/trackers/pieces, seeding OFF by default with caps, Wi-Fi-only behind a flag, and the whole feature behind a flag that stays OFF until the gate passes. One Room migration (v3 → v4) carries the torrent row changes; the checkpoint work needs no migration.

## Technical Context

**Language/Version**: Kotlin (JVM 17 toolchain, Temurin 17.0.21.1), Jetpack Compose / Room / Coroutines/Flow / OkHttp / Hilt

**Primary Dependencies**: `:core-engine` (checkpoint path, arbiter wiring, torrent row states), `:core-data` (Room v3 → v4 migration, `torrent_files`, torrent settings keys), `:core-network` (`SpeedLimiter` global-bucket handover to the arbiter), `:core-runtime` (DeviceProfile, Supervisor/Doctor reuse, arbiter ownership), `:feature-torrent` (TorrentEngine, jlibtorrent — NEW dependency, gate-decided), `:app` (signing/versioning/R8 config, release gate runs, torrent UI surfaces, seeding FGS), `:harness` (1 GiB file serving for the checkpoint measurement; a torrent test harness is NOT built — see Decision 9.2-5), `:macrobenchmark` (reference-device measurement, existing). New shipped dependencies: **jlibtorrent only** (MIT bindings + BSD-3 libtorrent, gate-decided pin; FrostWire Maven repo, NOT Maven Central — research Decision 9.1-2). Zero other new dependencies.

**Storage**: Room schema v3 → v4, one migration `Migration(3, 4)`: `downloads` gains torrent columns (data-model.md §1.1); new table `torrent_files` (§1.2); `Transport` gains `TORRENT` (enum value, no migration — verify the converter at implement time). libtorrent resume data lives in app-private storage owned by `:feature-torrent`, never in Room. Journal snapshot, HealLog, host_history unchanged.

**Testing**: Tests are written first per user story (tests MUST FAIL before implementation where they cover new behaviour) and compile-checked only during the build — **no unit/harness suite is executed per micro-phase** (owner workflow decision, same as spec 008). The suites run once, in the combined 8–9 verification gate: `:core-engine` + `:core-data` + `:core-network` + `:feature-torrent` debug unit tests + harness-backed checkpoint tests (`CheckpointCostHarnessTest`, 1 GiB) + torrent tests against a real torrent on a real device (the harness cannot serve BitTorrent — research Decision 9.2-5) + `assembleRelease` + Macrobenchmark on the reference device. On-device rows run on phones per quickstart.md §3. Delta testing only — the gate runs the suites named in quickstart.md, not unchanged suites.

**Target Platform**: Android only, minSdk 29, targetSdk 36. Torrent native libraries: 64-bit `.so` must be 16 KB-aligned (Play, G-32); release ABIs `arm64-v8a` + `armeabi-v7a`.

**Project Type**: Android native app (multi-module Gradle: `:app`, `:core-runtime`, `:core-data`, `:core-network`, `:core-engine`, `:feature-*`, `:automation`, `:harness`, `:macrobenchmark`).

**Performance Goals**: 1 GiB checkpoint cost ≤5% (10-run medians); SC-002 durability bound unchanged; arbiter recompute 1 s; torrent rate follows within ~1 s; no per-piece JNI call per byte (batch session alerts); hot path allocates nothing per chunk (pooled buffers, unchanged).

**Constraints**: Android-only; library-first UI (torrent screens use design tokens; no reskin); engine never knows UI (constitution V); Room is the single source of truth (VI) — libtorrent resume data is a session cache, never a second truth; no auto-start except through a ladder rung (spec 006 T048); no credential value in Room/logs/errors; never push to GitHub, never run CI (owner rule: all phases 0–9 complete locally first); the perf CI job is a file only, never run; the release keystore is never in the repo.

**Scale/Scope**: 2 phases, 22 user stories (8.1–8.14, 9.1–9.8), 62 functional requirements (FR-801–FR-841, FR-901–FR-921), 22 success criteria (SC-8.1–SC-8.13, SC-9.1–SC-9.9). Files touched: ~15 engine/data/network/runtime files, `:feature-torrent` filled in (was an empty placeholder), `:app` release config + torrent UI, `:macrobenchmark` reuse, 1 migration. No module boundary moved except the arbiter handover and the `Transport.TORRENT` value.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Android-only, native Kotlin | Kotlin + Compose/Material 3, minSdk 29 / targetSdk 36; no iOS/desktop/web surface; jlibtorrent is a JNI binding, not a second language in app code — the Kotlin surface is the only app code | PASS |
| II. Clean-room, 100% our own code | jlibtorrent MIT + libtorrent BSD-3, both permissive, license-checked at the 9.1 gate with attribution text; no Mister code/text copied; no YouTube downloader touched; no GPL anywhere (the gate fails on any GPL component) | PASS |
| III. Research first, never guess | `research.md`: every external fact sourced (jlibtorrent version/license/repo/16 KB from FrostWire upstream, 2026-11-27; checkpoint cost structure from the actual `EngineImpl`/`SegmentWriter` code; no NDK, no signing config, no release buildType — all verified by grep); adopted defaults are named as adopted, with the reasoning and the owner-changeable note each | PASS |
| IV. Preview design is the law | Torrent screens (intake, file selection, detail) use the design tokens; no reskin; release artifacts (listing, screenshots) show the app's own UI | PASS |
| V. Modular architecture | `TorrentEngine` in `:feature-torrent` behind the core-engine event model; arbiter in `:core-runtime`, wiring in `:core-engine`; signing/versioning in build-logic + `:app`; engine never knows UI; no boundary crossed; the 9.1 gate is a decision point, not a module | PASS |
| VI. Engine truth | Room single source of truth (v4 migration, `torrent_files`); libtorrent resume data is a session cache, never a second truth; statuses show only what the engine/session reports (peers, trackers, pieces); checkpoint ordering bytes → force → commit is never changed | PASS |
| VII. Low-end first | Checkpoint optimisation is measured on the reference device; tier knobs unchanged; torrent defaults are low-end-safe (Wi-Fi-only, no seeding, ABI filter keeps the AAB small); arbiter update cadence 1 s, not a hot loop | PASS |
| VIII. Self-heal from day one | Torrent module registers a `ModuleDescriptor` (safeModeEligible=false, like browser/automation/extractor); a native crash is contained to the torrent session with a HealLog entry; Doctor/Supervisor/Safe Mode reused unchanged; seeding never auto-starts | PASS |
| IX. Privacy and Play compliance | No secrets in logs; torrent peer traffic + info-hash exposure declared in Data safety + privacy policy; seeding OFF by default; Wi-Fi-only default; no billing SDK; no ads in the download path; keystore never in the repo; 16 KB alignment verified | PASS |
| X. Verify before delivery | `quickstart.md` names the combined-gate suites per SC; no per-micro-phase gate (owner workflow) — the gate runs once, after the full build, with test names attributing failures to their phase; on-device rows (spike, 27 carried rows, chaos, perf) stay explicitly open until a phone measures them | PASS |

**Re-check after Phase 1 design**: no gate failed. Two boundary judgments are recorded as explicit spec decisions, not unresolved: (1) the checkpoint candidates never lengthen the interval or drop `force()`/`synchronous = FULL` (research Decision 8.1-3) — the durability bound is a hard constraint, not a tuning knob; (2) the torrent test strategy has no BitTorrent harness (research Decision 9.2-5) — torrent proof is a real torrent on a real device plus unit tests against a fake session, never a fake protocol.

## Project Structure

### Documentation (this feature)

```text
specs/012-phase-8-9/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   └── phase-8-9.md
├── checklists/
│   ├── requirements.md
│   └── phase-8-9.md
└── tasks.md             # Phase 2 output
```

### Source Code (repository root)

```text
core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── EngineImpl.kt             # CHANGED (8.1): checkpoint coordinator (batched commit, coalesced force, no-op skip)
├── CheckpointCoordinator.kt  # NEW (8.1): per-download tick coordinator (one force + one txn per tick)
└── TorrentEngine.kt          # NEW (9.2): TorrentEngine interface — same event model as DownloadEngine

core-data/src/main/java/com/dreamsofts/neodm/data/
├── DownloadStatus.kt         # CHANGED (9.2): Transport gains TORRENT
├── DownloadEntity.kt         # CHANGED (9.2): torrent columns
├── TorrentFileEntity.kt      # NEW (9.2): torrent_files table
├── Migrations.kt             # CHANGED (9.2): Migration(3, 4)
└── EngineSettings.kt         # CHANGED (8.4/9.2): torrent keys + seeding keys

core-network/src/main/java/com/dreamsofts/neodm/network/
└── SpeedLimiter.kt           # CHANGED (9.2): global bucket hands over to the arbiter

core-runtime/src/main/java/com/dreamsofts/neodm/runtime/
├── RateArbiter.kt            # NEW (9.2): single global-bucket arbiter (HTTP + torrent)
└── TorrentModuleDescriptor.kt # NEW (9.2): ModuleDescriptor for :feature-torrent

feature-torrent/src/main/java/com/dreamsofts/neodm/torrent/
├── TorrentSession.kt         # NEW (9.2): libtorrent session wrapper (alerts batched, 1 s)
├── TorrentIntake.kt          # NEW (9.2): magnet/.torrent/URL intake + file selection
├── TorrentResumeStore.kt     # NEW (9.2): resume data in app-private storage
└── TorrentSeeding.kt         # NEW (9.2): seeding caps + metered stop + ladder FGS

app/src/main/java/com/dreamsofts/neodm/
├── TorrentDetailScreen.kt    # NEW (9.2): peers/trackers/pieces (design tokens)
├── TorrentFilePickerScreen.kt # NEW (9.2): file selection
└── ... release config in build-logic (signing, versioning, R8) — 8.4

harness/                       # CHANGED (8.1): 1 GiB file serving for CheckpointCostHarnessTest
macrobenchmark/                # REUSED (8.2): reference-device measurement (existing module)
```

## Implementation phases (dependency order)

- **A — Checkpoint measurement (8.1, US-8.1):** 1 GiB methodology + microbenchmark. No code change to the checkpoint path yet — measure first.
- **B — Checkpoint optimisation (8.1, US-8.2–US-8.3):** candidates one at a time, each A/B-measured, keep-or-revert; SC-002 + kill + no-fsync re-proof after each kept candidate.
- **C — Release config (8.4, US-8.10–US-8.12):** signing, versioning, R8, changelog, rollout runbook, crash reporting. (Can run in parallel with A–B: different files.)
- **D — Play pack (8.3, US-8.8–US-8.9) + readiness checklist (8.5, US-8.13–US-8.14):** audit, declarations, listing/IP, checklist, platform checks. (Can run in parallel with A–C: docs + release-build checks.)
- **E — On-device gate (8.2, US-8.4–US-8.7):** spike rows, 27 carried rows, chaos on device, perf calibration. Needs phones; runs last in Phase 8 (it judges the release build from C).
- **F — Torrent decision gate (9.1, US-9.1):** license, repo + pin, 16 KB, size, spike torrent on a real device, route record. **9.2 does not start until F passes.**
- **G — Torrent engine (9.2, US-9.2–US-9.8):** TorrentEngine, intake + selection, arbiter, detail UI, seeding, Wi-Fi-only, flag. Data-model migration v3 → v4 lands here (torrent columns + `torrent_files`).

## Risks

- **Checkpoint optimisation regresses durability.** Mitigation: the bound is re-proven after every kept candidate (FR-809–FR-811); the no-fsync variant stays as the ordering tripwire; forbidden moves are never measured.
- **1 GiB measurement is still noisy on the shared cell.** Mitigation: 10-run medians + spread reported; the microbenchmark attributes cost independently of wall time; the reference-device measurement is the second opinion.
- **No phone for the 8.2 gate.** Mitigation: rows stay OPEN with the blocker named (FR-814); the release does not ship on unmeasured rows — the gate is honest, not optimistic.
- **jlibtorrent pin does not exist in the repo at gate time.** Mitigation: the gate verifies the pin from the repository (FR-902); if the version is gone, the gate picks the newest verified version and records it — the pin is a gate output, not a spec input.
- **Native crash takes down the app process.** Mitigation: containment is a gate criterion (FR-905); if containment fails, the gate fails and 9.2 does not start.
- **Play rejects the listing or a declaration.** Mitigation: the listing/IP review (FR-823–FR-824) happens before submission; open questions go to the owner, never into the listing's favour.
