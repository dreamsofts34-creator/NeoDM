# Tasks: Phase 8 Hardening + Phase 9 Torrent

**Input**: Design documents from `/specs/012-phase-8-9/` (spec.md, plan.md, research.md, data-model.md, contracts/phase-8-9.md, quickstart.md)

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Tests are included — the spec's success criteria (SC-8.1–SC-8.13, SC-9.1–SC-9.9) explicitly require harness/device proof in the combined gate, and quickstart.md §2 names the suites. Tests are written first per user story and must FAIL before implementation where they cover new behaviour — **but they are NOT executed during this build**: each test task is compile-checked only (`compileDebugUnitTestKotlin`), and execution waits for the combined 8–9 verification pass (one gate + one proof for 8–9, owner workflow decision 2026-11-27, same as spec 008). A test task is done when the test code compiles and would fail against the unimplemented code by inspection (assertions reference behaviour that does not exist yet).

**Organization**: Tasks are grouped by micro-phase, then by user story, to enable independent implementation and testing of each story.

**Execution order rule (binding)**: Within each user story, tasks execute in **section order, not ID order** — the "Tests for User Story N" subsection is written first (tests MUST FAIL before implementation, compile-checked only), then the "Implementation for User Story N" subsection. Task IDs are stable labels for traceability only; a higher ID never means "do this later" when the task sits in an earlier section. Micro-phase order (8.1 → 8.4 → 8.3 → 8.5 → 8.2 → 9.1 → 9.2) governs across micro-phases — note 8.4 (release config) runs before 8.2 (the on-device gate judges the release build from 8.4), 8.2 runs last in Phase 8 (it needs phones + the release build), and **9.2 does not start until the 9.1 gate passes (T049–T054 all green)**.

**Project rules (non-negotiable)**: Android only (Kotlin + Jetpack Compose, Material 3, official Compose Navigation first). Research first, never guess — source every external fact. Library-first UI: torrent screens use the design tokens; no reskin. Test only what changed or is new (delta testing) — in this build that means compile checks only; the suites run once, in the combined gate. Report honestly what was verified and what was not. **Local verification only**: every JVM needs `-Djava.net.preferIPv4Stack=true` (JAVA_TOOL_OPTIONS carries it); refresh the truststore before every build (`~/workspace/project-neo/sandbox/refresh-truststore.sh`); stop the host Gradle daemon first (`./gradlew --stop`) if the daemon lock blocks; run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]`. **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first. The perf CI job is defined as a file only.

**Carried-forward numbers (do not re-decide)**: checkpoint bound = interval × per-segment throughput + 128 KiB slack; checkpoint intervals LOW 3000 / MID 2000 / HIGH 1000 ms; checkpoint bytes threshold 4 MiB; `PRAGMA synchronous = FULL`; 5% checkpoint-cost bar (2.3 proof §7); crash-free stop threshold 99.0%; arbiter cadence 1 s; torrent minimum guaranteed share max(64 KiB/s, 10% of global cap); seeding caps ratio 1.0 / time 60 min; release ABIs `arm64-v8a` + `armeabi-v7a`; versionCode = major × 1,000,000 + minor × 10,000 + patch × 100 + build.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[P] per shared file**: At most one task appending to a given file keeps `[P]`; the other tasks appending to that same file run sequentially after it (they would otherwise merge-conflict). Shared files in this spec: `EngineImpl.kt` (8.1 checkpoint wiring), `DownloadEntity.kt` + `Migrations.kt` (one migration — sequential by design), `EngineSettings.kt` (8.4/9.2 keys), `SpeedLimiter.kt` (9.2 arbiter handover).
- **[Story]**: Which user story this task belongs to (e.g., US-8.1, US-9.4)
- Include exact file paths in descriptions

## Path Conventions

- Engine: `core-engine/src/main/java/com/dreamsofts/neodm/engine/`
- Network: `core-network/src/main/java/com/dreamsofts/neodm/network/`
- Runtime: `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/`
- Data: `core-data/src/main/java/com/dreamsofts/neodm/data/`
- Torrent: `feature-torrent/src/main/java/com/dreamsofts/neodm/torrent/`
- App: `app/src/main/java/com/dreamsofts/neodm/`
- Harness: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/`
- Benchmark: `macrobenchmark/src/main/java/com/dreamsofts/neodm/benchmark/`
- Tests: `core-engine/src/test/java/com/dreamsofts/neodm/engine/`, `core-data/src/test/java/com/dreamsofts/neodm/data/`, `core-network/src/test/java/com/dreamsofts/neodm/network/`, `core-runtime/src/test/java/com/dreamsofts/neodm/runtime/`, `feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the baseline is green and the measurement tools this spec needs exist before any code changes.

- [x] T001 Verify baseline green via the sandbox recipe (`~/workspace/project-neo/sandbox/refresh-truststore.sh`, then `~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :feature-torrent:compileDebugKotlin :app:compileDebugKotlin assembleDebug`) and record the baseline result in `specs/012-phase-8-9/logs/baseline.md` (create `logs/`; compile checks only — no suite execution, per the workflow rule)
- [x] T002 [P] Confirm the harness serves a configurable file size (`--file-size 1GiB` for the checkpoint measurement) and record the 1 GiB disk/time requirement for the gate environment in `logs/baseline.md`; confirm `:macrobenchmark` + `perf-budgets.md` + `scripts/perf/check_budgets.py` exist and are the 2.13 versions (no rebuild here)
- [x] T003 [P] Confirm the 2.0 spike table (`specs/008/logs/spike-2-0-results-table.md`) and the 27 open rows (`specs/008/logs/open-on-device-rows.md`) are the gate input for 8.2 — copy neither file; reference them from the 8.2 tasks
- [x] T004 [P] Dependency check: confirm NO jlibtorrent/libtorrent/NDK/signing/R8 config exists in the project yet (grep the version catalog, `settings.gradle.kts`, build-logic, manifests) and record the result in `logs/dependency-check.md` — the 9.1 gate adds the first torrent dependency, 8.4 adds the first signing/R8 config
- [x] T005 [P] Confirm the checkpoint code sites the 8.1 work touches: `EngineImpl.checkpointSegment` (`EngineImpl.kt:3452`), the two read-loop tick sites (`:3185`, `:4613`), `SegmentWriter.force()` (`SegmentWriter.kt:68`), `CHECKPOINT_BYTES = 4 MiB` (`EngineImpl.kt:5198`), `PRAGMA synchronous = FULL` (`DataModule.kt:41-43`) — record line numbers in `logs/baseline.md` (they move as code changes; the record is a starting point, not a contract)
- [x] T006 [P] Confirm the torrent placeholder state: `:feature-torrent` ships no production classes (`TorrentPlaceholderTest` green by construction — compile-checked only here), `TransferKind.TORRENT` exists, `Transport` has no `TORRENT` value yet — record in `logs/baseline.md`

---

## Phase 2: 8.1 Checkpoint hardening (the 5% bar)

**Purpose**: Measure the cost honestly at 1 GiB, then optimise it without weakening durability. Order is binding: measure (T007–T010) before any optimisation (T011–T017); re-proof (T018–T020) after every kept candidate.

### US-8.1 — Measure honestly (FR-801, FR-802, FR-803)

**Tests for US-8.1**

- [x] T007 [P] [US-8.1] Write `CheckpointCostHarnessTest.kt` (`core-engine/src/test/java/com/dreamsofts/neodm/engine/`): 1 GiB harness file, warm harness, 10 enabled runs + 10 suppressed runs, medians; cost = (enabled − suppressed) / suppressed; the test reports the run-to-run spread and asserts nothing yet about the bar (the bar is SC-8.3's verdict, not this test's) — compile-checked only
- [x] T008 [P] [US-8.1] Write the checkpoint-path microbenchmark (`CheckpointMicrobenchmark.kt`, same test dir): one tick's `force()` cost and one tick's Room-commit cost measured separately (isolated, repeated, median); asserts the two shares are reported separately — compile-checked only

**Implementation for US-8.1**

- [x] T009 [US-8.1] Wire the 1 GiB measurement into the harness run (flag value `--file-size 1GiB`, no harness code change unless the flag rejects the size — if it does, fix the flag parsing and say so); record the methodology (warm-up rule, run count, median rule) in `logs/checkpoint-method.md`
- [x] T010 [US-8.1] Keep the 64 MiB sc007 leg running in the same gate: record that its result is reported with its per-run spread + the noise note (2.3 proof §7) and is neither silently passed nor dropped — the reporting rule lives in `logs/checkpoint-method.md`, not in a code change

### US-8.2 — Optimise without weakening (FR-804, FR-805, FR-806, FR-807, FR-808)

**Tests for US-8.2**

- [x] T011 [P] [US-8.2] Write `CheckpointCoordinatorTest.kt` (`core-engine/src/test/java/com/dreamsofts/neodm/engine/`): per-download tick coordinator — one `force()` per file per tick, one Room transaction per tick carrying every active segment's offset, per-segment ordering (offset committed only after the force covering its bytes), no-op segments skipped; each candidate leg asserts its own behaviour and fails against the uncoordinated code — compile-checked only

**Implementation for US-8.2 (one candidate at a time, A/B-measured, keep-or-revert)**

- [x] T012 [US-8.2] Candidate (a) batched Room commit: add `CheckpointCoordinator.kt` (`core-engine/src/main/java/com/dreamsofts/neodm/engine/`) + wire it into both read loops (`EngineImpl.kt:3185`, `:4613` tick sites) so one transaction per tick per download carries every active segment's offset; A/B-measure at 1 GiB (T007 method); keep only if the cost moves down beyond the run-to-run noise, otherwise revert the wiring and record the measured non-effect in `logs/checkpoint-candidates.md`
- [x] T013 [US-8.2] Candidate (b) coalesced fsync: extend the coordinator so one `force()` per `.part` file per tick replaces one per segment channel (segments share one file — `writerFactory(partFile)` at `EngineImpl.kt:2242`, `:4373`); the force still happens before any offset commit of that tick; A/B-measure at 1 GiB; keep-or-revert by the same rule; record in `logs/checkpoint-candidates.md`
- [x] T014 [US-8.2] Candidate (c) no-op skip: a segment that wrote zero bytes since its last checkpoint performs no `force()` and no commit on that tick; A/B-measure at 1 GiB; keep-or-revert by the same rule; record in `logs/checkpoint-candidates.md`
- [x] T015 [US-8.2] Forbidden-moves guard: add a test leg (in `CheckpointCoordinatorTest.kt`) asserting the checkpoint interval is unchanged (tier values LOW 3000 / MID 2000 / HIGH 1000 ms), `force()` is still called on every non-skipped tick, and `synchronous = FULL` is still set — a future change that lengthens the interval or drops the force fails this test by construction

### US-8.3 — The 5% bar at 1 GiB (FR-809, FR-810, FR-811, FR-812)

**Tests for US-8.3**

- [x] T016 [P] [US-8.3] Write `CheckpointBoundHarnessTest.kt` (`core-engine/src/test/java/com/dreamsofts/neodm/engine/`): SC-002 bound re-proof after optimisation (re-requested ≤ interval × measured per-segment throughput + 128 KiB slack), kill-mid-download zero-re-download proof, no-fsync variant still fails the bound — compile-checked only; the suite runs in the combined gate

**Implementation for US-8.3**

- [x] T017 [US-8.3] After the kept candidates, record the 1 GiB verdict in `logs/checkpoint-verdict.md`: kept vs reverted candidates with their measured costs, the final 1 GiB cost (10-run medians), and the 64 MiB sc007 result with its spread — the optimisation is auditable; if the 1 GiB cost is still above 5%, the verdict says so plainly and names the next candidate to try (do not claim the bar is met)
- [ ] T018 [US-8.3] Re-prove the durability bound after the kept candidates (SC-002, kill-mid-download, no-fsync tripwire — T016's suite, run in the combined gate, not here); if any re-proof fails, revert the last kept candidate and re-measure — durability outranks the bar, always
- [x] T019 [P] [US-8.3] Update `perf-budgets.md` ONLY if a checkpoint number belongs there — it does not (the checkpoint cost is a gate measurement, not a shipped budget); record this non-change in `logs/checkpoint-verdict.md` so a later reader does not "fix" it by adding a spurious budget row
- [ ] T020 [US-8.3] Close the 2.3 proof §7 open item in the combined-gate proof (not here): the gate proof states the final 1 GiB cost, the kept/reverted candidates, and whether the 5% bar is met — this task is a pointer, marked done when the gate proof carries it

---

## Phase 3: 8.4 Release pipeline (US-8.10–US-8.12)

**Purpose**: Signed, versioned, small release builds + staged rollout + crash visibility. Runs in parallel with Phase 2 (different files).

### US-8.10 — Signed, versioned, small (FR-825, FR-826, FR-827, FR-828)

**Tests for US-8.10**

- [x] T021 [P] [US-8.10] Write `ReleaseBuildTest.kt` (`app/src/test/java/com/dreamsofts/neodm/`): versionCode monotonic + matches the scheme (major × 1,000,000 + minor × 10,000 + patch × 100 + build), versionName matches the train name (never the `0.1.0-alpha` placeholder on a release build), R8 mapping file exists per release — compile-checked only

**Implementation for US-8.10**

- [x] T022 [US-8.10] Signing: add `signingConfigs` to the build-logic application plugin (release key from the environment/CI secret — NEVER in the repo); a release build without the key fails loudly (never silently signs debug); record the key-handling rule (where the key lives, who holds it, rotation) in `logs/release-config.md`
- [x] T023 [US-8.10] Versioning: replace the placeholder (`versionCode = 1`, `versionName = "0.1.0-alpha"`) with the scheme from research Decision 8.4-1; the first real version is assigned at the Alpha gate (this task defines the scheme + the plumbing, not the number)
- [x] T024 [US-8.10] R8 full mode: enable `isMinifyEnabled = true` + `isShrinkResources = true` for the release build type with rules that keep the app working (Hilt, Room, kotlinx.serialization, OkHttp, WorkManager keep-rules); verify end-to-end on the reference device in the gate (downloads, resume, publish); retain the mapping file per release

### US-8.11 — Staged and stoppable (FR-829, FR-830, FR-831)

- [x] T025 [P] [US-8.11] Changelog: add the per-release changelog file + the rule that it is written in user words (no "bug fixes and improvements" as the whole entry); the first changelog is written at the Alpha gate
- [x] T026 [P] [US-8.11] Rollout runbook: write `logs/rollout-runbook.md` — staged percentages, the 99.0% crash-free-sessions stop threshold with its Play vitals source, who stops the rollout, and the rollback steps (halt rollout → assess → fix or revert)
- [x] T027 [US-8.11] Pre-rollout verification: Safe Mode + diagnostics export are verified working on the release build before any rollout (the gate runs this; this task wires the check into the readiness checklist, T035)

### US-8.12 — Crashes are seen (FR-832)

- [x] T028 [US-8.12] Crash/ANR reporting: confirm Play vitals is the crash record from the first beta (plan §3.9); record the crash-free-sessions quoting rule (quoted from the record, never estimated) in `logs/release-config.md`; if Play vitals is not the tool, the gate records the chosen tool and why
- [x] T029 [P] [US-8.11] MCP-SDK pin review: review the MCP-SDK pin in the version catalog at the release (plan §8.3 — the SDK moves fast, quarterly upgrade budget); record the pinned version, the latest stable version, and whether an upgrade is due in `logs/release-config.md`; an unreviewed pin never ships — if an upgrade is due, it is a release decision (upgrade now or record the deferral with its reason), never a silent skip

---

## Phase 4: 8.3 Play distribution (US-8.8–US-8.9)

**Purpose**: The Play pack — audit, declarations, listing/IP. Docs + review; runs in parallel with Phases 2–3.

### US-8.8 — No permission or declaration is a surprise (FR-820, FR-821, FR-822)

- [x] T030 [P] [US-8.8] Permissions audit: produce `logs/play-permissions-audit.md` — every permission + FGS type with its justification; confirm `MANAGE_EXTERNAL_STORAGE`, AccessibilityService, and executable-code download are absent (the 2.8 `ForbiddenPermissionsTest` pattern — grep the whole tree — is extended to the audit, not replaced)
- [x] T031 [P] [US-8.8] Data safety form: draft the form declaring every data type the app collects, shares, or sends, including MCP/remote traffic and (v2) torrent peer traffic; the form is reviewed against the audit (T030) — a data type the app touches that the form misses is a defect
- [x] T032 [P] [US-8.8] Privacy policy: write the policy in plain words stating what leaves the device (MCP/remote reads file names; torrent peers see the info-hash), in the same words as the in-app note; the policy and the in-app note are reviewed together for matching wording

### US-8.9 — The listing cannot get the app banned (FR-823, FR-824)

- [x] T033 [P] [US-8.9] Listing/IP review: produce `logs/play-listing-review.md` — listing copy + screenshots reviewed against Play's unauthorised-download and IP rules; DRM exclusion and the site-gate (plan §5.6) recorded; no phrase encouraging downloading from a site without authorisation
- [x] T034 [P] [US-8.9] Open questions: any Play-policy question with no clear answer is recorded in `logs/play-listing-review.md` as an open question for the owner — never silently resolved in the listing's favour

---

## Phase 5: 8.5 Final readiness checklist (US-8.13–US-8.14)

**Purpose**: The checklist that gates every production release + the platform details.

### US-8.13 — Nothing ships until the checklist is green (FR-834, FR-835)

- [x] T035 [P] [US-8.13] Write the readiness checklist (`logs/readiness-checklist.md`, from plan §8.5): quality gates (5) pass; chaos + perf + browser gates pass; Play declarations complete; signed release build run on the reference device; rollback plan ready; known-issues list updated — one red item blocks the release; each item names its evidence
- [x] T036 [P] [US-8.13] Known-issues list: write/update `logs/known-issues.md` naming the browser-compat limits and the execution ladder's limits honestly (plan §8.5); the list is updated at every release, not written once

### US-8.14 — Platform details checked (FR-836–FR-841)

- [ ] T037 [P] [US-8.14] 16 KB alignment: APK Analyzer check on the release AAB (every native library 16 KB-aligned) + 16 KB emulator smoke test; record the outputs in `logs/readiness-checklist.md`
- [x] T038 [P] [US-8.14] Edge-to-edge + predictive back: verify insets + back-gesture on the Compose screens (browser, dialogs) on Android 15+; record in `logs/readiness-checklist.md`
- [ ] T039 [P] [US-8.14] Boot/restart: verify the queue state after reboot matches the ladder (resume notification / WorkManager re-schedule, no FGS start, no auto-start); record in `logs/readiness-checklist.md`
- [ ] T040 [P] [US-8.14] Storage destination: verify SD card / SAF folder publish + open/share via `FileProvider`/MediaStore URI (never a raw path), with a clean error when space runs out; record in `logs/readiness-checklist.md`
- [x] T041 [P] [US-8.14] Per-app language: verify `localeConfig` (Urdu/English/Arabic, RTL where it applies) is honoured; record in `logs/readiness-checklist.md`
- [x] T042 [P] [US-8.14] Monetisation-ready hooks: grep that `Pro`-gated features sit behind separable feature flags and no billing SDK is present (G-37); record in `logs/readiness-checklist.md`

---

## Phase 6: 8.2 On-device release gate (US-8.4–US-8.7)

**Purpose**: The spike + the 27 carried rows + chaos + perf calibration, all on real phones. Runs LAST in Phase 8 (it judges the release build from Phase 3). Needs phones — if no phone is available, rows stay OPEN with the blocker named (FR-814); the release does not ship on unmeasured rows.

### US-8.4 — The 2.0 spike, measured (FR-813)

- [ ] T043 [US-8.4] Run the six spike questions on Android 14/15/16 (UIDT screen-off 30+ min; dataSync FGS timeout; WorkManager 02:00 in Doze; exact-alarm → FGS grant/no-grant; post-reboot; OEM killers) and fill `specs/008/logs/spike-2-0-results-table.md` — device, Android version, measurement, log/evidence per row; a measurement refines a conservative branch and never resurrects a removed promise. (On-device; this task is done when the table is filled or the row is marked OPEN with its blocker.)

### US-8.5 — Carried rows closed or kept open honestly (FR-814)

- [ ] T044 [US-8.5] Run the 27 carried rows (`specs/008/logs/open-on-device-rows.md`: 2.3 carried, 2.4 carried, 2.8 legs, 2.11 radio rows, 2.13 calibration, 2.1/2.2 carried) on phones and mark each DONE with evidence or OPEN with the blocker named. (On-device.)

### US-8.6 — Chaos on the real device (FR-815, FR-816, FR-817)

- [ ] T045 [US-8.6] Run the chaos suite on the device (architecture §13.7: worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, browser-process kill, module `start()` throw): no data loss, bounded recovery, matching hash in every scenario; record per-scenario results in `logs/device-chaos.md`
- [ ] T046 [P] [US-8.6] Corrupt-DB rebuild on the device: Doctor rebuilds from the journal snapshot with `.part` bytes untouched; the rebuild state is surfaced to the user; record in `logs/device-chaos.md`
- [ ] T047 [P] [US-8.6] Safe Mode on the device: only `safeModeEligible` modules run, banner shows, diagnostics export works; record in `logs/device-chaos.md`

### US-8.7 — Reference-device performance judge (FR-818, FR-819)

- [ ] T048 [US-8.7] Run `:macrobenchmark:connectedCheck` on the reference device (≈2 GB RAM, A53-class, 720p) with the Baseline Profile applied; record cold start, jank, install size, idle memory, 1 GiB wall time, 4-parallel-files wall time as MEASURED in `perf-budgets.md` (closing the TBD rows); a breach blocks the release and names the budget + measured value (`check_budgets.py`)

---

## Phase 7: 9.1 Decision gate (US-9.1)

**Purpose**: Decide the torrent engine on evidence. **9.2 does not start until T049–T054 all pass.** Docs + verification only — no torrent code ships in this phase.

### US-9.1 — The decision, written down with proof (FR-901–FR-906)

- [ ] T049 [P] [US-9.1] License check: read the license texts from the *resolved* jlibtorrent artifacts (MIT) + libtorrent (BSD-3); record the attribution text that ships in the app in `logs/torrent-gate.md`; any GPL component found fails the gate outright
- [ ] T050 [P] [US-9.1] Repository + pin: declare the FrostWire Maven repository centrally in `settings.gradle.kts` (`dependencyResolutionManagement`, content-filtered to `com.frostwire` — `FAIL_ON_PROJECT_REPOS` forbids per-project repos); resolve the exact pin from the repository and record it in `logs/torrent-gate.md` (candidates 2.0.12.9 RC_2_0 / 2.1.2.1 RC_2_1 — the gate resolves, the spec does not pin); if the version is gone, pick the newest verified version and record it
- [ ] T051 [P] [US-9.1] 16 KB verification: APK Analyzer alignment output on the pinned artifact's 64-bit `.so` files + 16 KB emulator smoke test; record in `logs/torrent-gate.md`; a failure fails the gate
- [ ] T052 [US-9.1] Spike: one real torrent downloads on a real device (public-domain torrent — e.g. a Linux ISO or the project's own test torrent, never copyrighted content) with matching piece hashes; record the torrent used, the device, and the AAB size delta in `logs/torrent-gate.md`
- [ ] T053 [US-9.1] Crash containment: trigger a native crash during the spike and record whether it is contained to the torrent session (app process survives) or the containment gap is a gate failure; if a crash cannot be triggered, run the containment test that proves it — a test that only describes the design is not proof
- [ ] T054 [US-9.1] Route record: write the decision in `logs/torrent-gate.md` — chosen route (JNI/libtorrent) and why the others were rejected (Rust core: second toolchain, breaks "all Kotlin"; defer: only if the spike fails). **Gate verdict: PASS opens Phase 8's 9.2; FAIL stops torrent work and the failure reason is recorded for the owner.**

---

## Phase 8: 9.2 Torrent implementation (US-9.2–US-9.8)

**Purpose**: The torrent engine, only after the 9.1 gate passes. One Room migration (v3 → v4) lands here.

### US-9.2 — A torrent is a download like any other (FR-907, FR-908, FR-910, FR-911, FR-912)

**Tests for US-9.2**

- [ ] T055 [P] [US-9.2] Write `TorrentEngineTest.kt` (`feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`): TorrentEngine against a fake session — intake (magnet/.torrent/URL), state mapping to `DownloadEvent`, pause/resume from resume data (zero pieces re-downloaded), completion → publish path; each leg fails against the empty placeholder — compile-checked only
- [ ] T056 [P] [US-9.2] Write the Room migration test (`MigrationTest.kt`, `core-data/src/test/java/com/dreamsofts/neodm/data/`): v3 → v4 migrates with existing rows intact (torrent columns default correctly; `torrentWifiOnly = 1` on old rows is harmless — old rows are not torrents, `torrentInfoHash` is NULL); `torrent_files` FK cascade deletes with its download; schema `4.json` matches the migrated schema — compile-checked only

**Implementation for US-9.2**

- [ ] T057 [US-9.2] Data model: `Transport` gains `TORRENT` (`core-data/.../DownloadStatus.kt` — verify the Room TEXT converter handles the new value); `DownloadEntity` gains the seven torrent columns (data-model.md §1.1); new table `torrent_files` (data-model.md §1.2); `Migration(3, 4)` registered in `DataModule`; schema `4.json` regenerated + committed
- [ ] T058 [US-9.2] `TorrentEngine` (`feature-torrent/.../TorrentEngine.kt`): the isolated module speaks the core-engine event model (`DownloadEvent`); a torrent row is a `downloads` row (`transferKind = TORRENT`, `transport = TORRENT`); wire the engine into `EngineImpl` behind the same queue/scheduler/states as HTTP (no parallel download universe); add `implementation(project(":core-engine"))`, `:core-data`, and `:core-runtime` to `feature-torrent/build.gradle.kts`; register the `ModuleDescriptor` (T076) as part of the wiring
- [ ] T059 [US-9.2] Intake: `TorrentIntake.kt` — magnet / `.torrent` / torrent-URL intake; the torrent-URL fetch obeys the Wi-Fi-only flag; magnet metadata fetch obeys the same flag; the file-selection flow opens before a torrent starts; depends on the settings keys from T075 — implement those keys first (the intake reads `torrent_enabled` + `torrent_wifi_only_global`)
- [ ] T060 [US-9.2] Session + resume: `TorrentSession.kt` (one libtorrent session per app process, handles keyed by download id, alert pump batched at 1 s) + `TorrentResumeStore.kt` (resume data in app-private storage — a session cache, never a second truth; lost resume data means re-verify from `.part`, never a lost row)
- [ ] T061 [US-9.2] Publish: a completed torrent goes through the same single-pass verify+publish (`publishStep`, SHA-256, `actualHash` recorded) into MediaStore — no forked publish path, no skipped hash
- [ ] T062 [US-9.2] Remote/MCP intake: update the remote contract so magnet/.torrent are accepted after Phase 9 (the Phase 7 "not supported" path is updated, not left to contradict the feature)

### US-9.3 — File selection (FR-909)

**Tests for US-9.3**

- [ ] T063 [P] [US-9.3] Write `TorrentFileSelectionTest.kt` (`feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`): subset selection persists (table + JSON snapshot in one transaction; the table is truth on disagreement), unselected files are never fetched, selection survives restart — compile-checked only

**Implementation for US-9.3**

- [ ] T064 [US-9.3] File picker: `TorrentFilePickerScreen.kt` (`app/src/main/java/com/dreamsofts/neodm/`, design tokens) — file list with name + size, all selected by default, subset selectable; the selection write updates `torrent_files.selected` + the JSON snapshot in one transaction

### US-9.4 — One global cap (FR-913, FR-914, FR-915)

**Tests for US-9.4**

- [ ] T065 [P] [US-9.4] Write `ArbiterTest.kt` (`core-runtime/src/test/java/com/dreamsofts/neodm/runtime/`): arbiter math against a fake HTTP rate + fake torrent load — combined rate within ±10% of the cap; torrent keeps max(64 KiB/s, 10% of cap) under HTTP saturation; limit follows HTTP changes within ~1 s; bypass lifts both; no second global bucket (grep-backed: torrent never acquires from `SpeedLimiter`) — compile-checked only

**Implementation for US-9.4**

- [ ] T066 [US-9.4] `RateArbiter.kt` (`core-runtime/.../RateArbiter.kt`): the single global bucket (2.5 token-bucket math); HTTP `SpeedLimiter`'s global bucket hands over to it (or is replaced by it); torrent rate = global budget − measured HTTP actual, recomputed once per second, floored at the guaranteed share; the full-speed-when-away bypass works through the arbiter for both transports; depends on the settings key `torrent_min_guaranteed_bps` from T075 — implement that key first (the module graph already allows it: `:core-network` depends on `:core-runtime`)
- [ ] T067 [US-9.4] Wire the arbiter into `SpeedLimiter` (`core-network/.../SpeedLimiter.kt`) and the torrent session (`TorrentSession.kt` — `download_rate_limit` set from the arbiter); delete the `TorrentPlaceholderTest` (the module no longer ships empty) and replace it with the real module tests

### US-9.5 — Peers, trackers, pieces (FR-916)

**Tests for US-9.5**

- [ ] T068 [P] [US-9.5] Write `TorrentDetailTest.kt` (`feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`): detail values come from the fake session (peer count, tracker status, piece map fill as pieces complete); a peerless session states "no peers" plainly — compile-checked only

**Implementation for US-9.5**

- [ ] T069 [US-9.5] Detail screen: `TorrentDetailScreen.kt` (`app/src/main/java/com/dreamsofts/neodm/`, design tokens) — peers, tracker status, piece map from the session, updating as the download progresses

### US-9.6 — Seeding is the user's choice (FR-917, FR-918)

**Tests for US-9.6**

- [ ] T070 [P] [US-9.6] Write `TorrentSeedingTest.kt` (`feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`): seeding OFF by default (zero upload traffic); ratio cap stops seeding at the ratio; time cap stops seeding at the time; metered stop unless explicitly allowed; no auto-start after reboot (the no-auto-start rule — spec 006) — compile-checked only

**Implementation for US-9.6**

- [ ] T071 [US-9.6] Seeding: `TorrentSeeding.kt` — opt-in seeding with ratio cap (default 1.0) + time cap (default 60 min), both user-changeable; metered stop; seeding runs under the execution ladder (dataSync FGS) with its Play declaration; the user is told a long seed is a long foreground service

### US-9.7 — Wi-Fi-only (FR-919)

**Tests for US-9.7**

- [ ] T072 [P] [US-9.7] Write `TorrentWifiTest.kt` (`feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`): torrent on mobile data waits in `WAITING_NETWORK` (metered reason) and downloads nothing, including the metadata fetch; allowing mobile data runs it — compile-checked only

**Implementation for US-9.7**

- [ ] T073 [US-9.7] Wi-Fi-only wiring: `torrentWifiOnly` (row, default 1) OR `torrent_wifi_only_global` (default true) gates torrent start + metadata fetch through the 2.11 network-policy path (`WAITING_NETWORK` with the metered reason); per-torrent allow overrides the global

### US-9.8 — Behind a flag (FR-920, FR-921)

**Tests for US-9.8**

- [ ] T074 [P] [US-9.8] Write `TorrentFlagTest.kt` (`feature-torrent/src/test/java/com/dreamsofts/neodm/torrent/`): flag OFF → intake returns the clear "not supported yet" state and no libtorrent session is created; flag ON (post-gate) → the full flow works — compile-checked only

**Implementation for US-9.8**

- [ ] T075 [US-9.8] Flag + settings keys: `EngineSettings` gains `torrent_enabled` (default false), `torrent_wifi_only_global` (true), `torrent_seed_enabled` (false), `torrent_seed_ratio_limit` (1.0), `torrent_seed_time_limit_min` (60), `torrent_min_guaranteed_bps` (64 KiB/s) — engine reads the Flow, only the UI writes; no MCP/remote access to these keys
- [ ] T076 [US-9.8] Module descriptor: `TorrentModuleDescriptor.kt` (`core-runtime/.../`) — `:feature-torrent` registers with the Supervisor (`safeModeEligible = false`, like browser/automation/extractor); a native crash is contained to the torrent session with a HealLog entry; the Doctor's corrupt-DB path does not touch torrent resume data
- [ ] T077 [US-9.8] ABI filter: release ABIs `arm64-v8a` + `armeabi-v7a` (debug adds `x86_64` for the emulator); record the AAB size delta in `logs/torrent-gate.md`

---

## Phase 9: Combined-gate readiness (T078–T080)

**Purpose**: The gate can run the day the build finishes — quickstart completeness, test inventory, handoffs.

- [ ] T078 [P] Quickstart §2–§3 completeness check: every SC names its suite or on-device run; every suite names its file; the 1 GiB harness recipe, the torrent device-run recipe, and the fresh-harness rule are correct — fix the quickstart where it is wrong
- [ ] T079 [P] Test-file inventory (`logs/test-inventory.md`): every test file written in this spec, with phase, SCs, and env (unit / fake / real harness / on-device); counts are annotation counts, not executed results — nothing has run
- [ ] T080 [P] Handoffs record (`logs/handoffs.md`): Phase 8 → release train (Alpha gate assigns the first real version); Phase 9 → Phase 3 torrent UI surfacing (Settings toggles for the six new keys, file picker + detail screens are the in-app surfaces); Phase 9 → Phase 7 remote (magnet/.torrent intake accepted); browser web-compat gate 4.11 is owned by the Phase 4 spec — 8.2 requires its pass, it does not run it; nothing invented — consolidate the per-task notes

---

## FR → task coverage

| FR | Task(s) |
|---|---|
| FR-801, FR-802, FR-803 | T007–T010 |
| FR-804, FR-805, FR-806, FR-807 | T011–T014 |
| FR-808 | T015 |
| FR-809, FR-810, FR-811 | T016, T018 |
| FR-812 | T017, T020 |
| FR-813 | T043 |
| FR-814 | T044 |
| FR-815, FR-816, FR-817 | T045–T047 |
| FR-818, FR-819 | T048 |
| FR-820, FR-821, FR-822 | T030–T032 |
| FR-823, FR-824 | T033–T034 |
| FR-825, FR-826, FR-827 | T021–T024 |
| FR-828 | T024, T048 |
| FR-829, FR-830, FR-831 | T025–T027 |
| FR-832 | T028 |
| FR-833 | T029 |
| FR-834, FR-835 | T035–T036 |
| FR-836–FR-841 | T037–T042 |
| FR-901–FR-906 | T049–T054 |
| FR-907, FR-908, FR-910, FR-911, FR-912 | T055–T062 |
| FR-909 | T063–T064 |
| FR-913, FR-914, FR-915 | T065–T067 |
| FR-916 | T068–T069 |
| FR-917, FR-918 | T070–T071 |
| FR-919 | T072–T073 |
| FR-920, FR-921 | T074–T077 |

## SC → test-task coverage

| SC | Test task(s) | Proof |
|---|---|---|
| SC-8.1 | T007, T008 | 1 GiB cost + microbenchmark |
| SC-8.2 | T011–T014 | Per-candidate A/B |
| SC-8.3 | T017 | 1 GiB ≤5% verdict |
| SC-8.4 | T016 | Bound + kill + no-fsync re-proof |
| SC-8.5 | T043 | Spike table filled |
| SC-8.6 | T044 | 27-row table |
| SC-8.7 | T045–T047 | Device chaos record |
| SC-8.8 | T048 | Macrobenchmark + budgets |
| SC-8.9 | T030–T034 | Play pack (documents) |
| SC-8.10 | T021–T024 | Release build + size |
| SC-8.11 | T025–T029 | Runbook + crash record + MCP-SDK pin review |
| SC-8.12 | T035–T036 | Checklist green |
| SC-8.13 | T037–T042 | Platform checks |
| SC-9.1 | T049–T054 | Gate record |
| SC-9.2 | T055–T062 | Engine test + device torrent |
| SC-9.3 | T063–T064 | Selection test |
| SC-9.4 | T065–T067 | Arbiter test |
| SC-9.5 | T068–T069 | Detail test |
| SC-9.6 | T070–T071 | Seeding test |
| SC-9.7 | T072–T073 | Wi-Fi test |
| SC-9.8 | T074–T077 | Flag test + ABI record |
| SC-9.9 | T062 | Remote contract test |
